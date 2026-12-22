package com.ankita.companion

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM helpers for native TextToSpeech locale resolution and error mapping.
 */
object TextToSpeechHelper {
    fun resolveLocaleTag(text: String, hint: String?): String {
        val cleanedHint = hint.orEmpty().trim()
        if (cleanedHint.isNotEmpty() && !cleanedHint.equals("auto", ignoreCase = true)) {
            return when {
                cleanedHint.startsWith("hi", ignoreCase = true) -> "hi-IN"
                cleanedHint.startsWith("en", ignoreCase = true) -> "en-IN"
                else -> cleanedHint
            }
        }
        return VoiceSessionManager.detectLanguageTag(text)
    }

    fun describeErrorCode(errorCode: Int): String = when (errorCode) {
        TextToSpeech.ERROR_SYNTHESIS -> "Speech synthesis failed (ERROR_SYNTHESIS)."
        TextToSpeech.ERROR_SERVICE -> "TTS service error (ERROR_SERVICE)."
        TextToSpeech.ERROR_OUTPUT -> "Audio output error (ERROR_OUTPUT)."
        TextToSpeech.ERROR_NETWORK -> "TTS network error (ERROR_NETWORK)."
        TextToSpeech.ERROR_NETWORK_TIMEOUT -> "TTS network timeout (ERROR_NETWORK_TIMEOUT)."
        TextToSpeech.ERROR_INVALID_REQUEST -> "Invalid TTS request (ERROR_INVALID_REQUEST)."
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> "TTS voice data not installed yet (ERROR_NOT_INSTALLED_YET)."
        else -> "TTS error (code $errorCode)."
    }
}

/**
 * Device-native Android TextToSpeech manager (zero cost, works offline with installed voice packs).
 *
 * Stage 2B upgrades:
 * - Coordinates with [AudioFocusController] when supplied (never prematurely tears down service receivers).
 * - Supports Hindi (`hi-IN`) and Indian English (`en-IN`) with explicit Hindi voice availability checks.
 * - Handles API 21+ `onError(utteranceId, errorCode)` utterance callbacks and init failures.
 * - Supports clamped speech rate, pitch, optional local voice selection, and `QUEUE_ADD` sentence queueing.
 * - Fences utterance IDs so stale callbacks from stopped/flushed utterances are rejected.
 * - Enforces [AutomationControlState] admission checks on every speak trigger.
 */
class TextToSpeechManager(
    context: Context,
    private val onSpeakingChanged: (Boolean) -> Unit,
    private val audioFocusController: AudioFocusController? = null,
    private val onInitResult: ((Boolean, String?) -> Unit)? = null,
    private val onTtsError: ((String, Int) -> Unit)? = null
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val utteranceSeq = AtomicLong(0L)
    private val activeEpoch = AtomicLong(0L)
    private val completionCallbacks = ConcurrentHashMap<String, (Boolean, String?) -> Unit>()
    private val utteranceEpochs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    @Volatile
    private var speaking = false
    @Volatile
    private var hindiAvailable = false
    @Volatile
    private var lastInitError: String? = null
    @Volatile
    private var currentSpeechRate: Float = VoicePreferencesStore.DEFAULT_SPEECH_RATE
    @Volatile
    private var currentPitch: Float = VoicePreferencesStore.DEFAULT_PITCH
    @Volatile
    private var preferredLocalVoiceName: String? = null

    private var activeUtteranceId: String? = null
    private var focusRequest: AudioFocusRequest? = null
    private var safetyTimeoutRunnable: Runnable? = null

    init {
        try {
            tts = TextToSpeech(appContext, this)
        } catch (e: Exception) {
            ready = false
            lastInitError = "Failed to initialize Android TTS: ${e.message ?: "error"}"
            mainHandler.post { onInitResult?.invoke(false, lastInitError) }
        }
    }

    fun isReady(): Boolean = ready
    fun isSpeaking(): Boolean = speaking
    fun isHindiVoiceAvailable(): Boolean = hindiAvailable
    fun getLastInitError(): String? = lastInitError

    fun isLanguageAvailable(locale: Locale): Boolean {
        val engine = tts ?: return false
        if (!ready) return false
        return try {
            val status = engine.isLanguageAvailable(locale)
            status >= TextToSpeech.LANG_AVAILABLE
        } catch (_: Exception) {
            false
        }
    }

    fun setSpeechRate(rate: Float) {
        currentSpeechRate = VoicePreferencesStore.clampSpeechRate(rate)
        try {
            tts?.setSpeechRate(currentSpeechRate)
        } catch (_: Exception) {
        }
    }

    fun setPitch(pitch: Float) {
        currentPitch = VoicePreferencesStore.clampPitch(pitch)
        try {
            tts?.setPitch(currentPitch)
        } catch (_: Exception) {
        }
    }

    fun setPreferredVoiceName(voiceName: String?) {
        preferredLocalVoiceName = voiceName?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            hindiAvailable = false
            lastInitError = "Android TTS initialization failed (status=$status)."
            mainHandler.post { onInitResult?.invoke(false, lastInitError) }
            return
        }

        val engine = tts
        if (engine == null) {
            ready = false
            lastInitError = "Android TTS engine unavailable after init."
            mainHandler.post { onInitResult?.invoke(false, lastInitError) }
            return
        }

        try {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            val enRes = engine.setLanguage(Locale("en", "IN"))
            if (enRes == TextToSpeech.LANG_MISSING_DATA || enRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.ENGLISH)
            }
            hindiAvailable = try {
                engine.isLanguageAvailable(Locale("hi", "IN")) >= TextToSpeech.LANG_AVAILABLE
            } catch (_: Exception) {
                false
            }
            engine.setSpeechRate(currentSpeechRate)
            engine.setPitch(currentPitch)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    mainHandler.post {
                        if (!isCurrentUtterance(utteranceId)) return@post
                        if (AutomationControlState.isExecutionBlocked()) {
                            stop()
                            return@post
                        }
                        activeUtteranceId = utteranceId
                        speaking = true
                        onSpeakingChanged(true)
                    }
                }

                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        handleUtteranceComplete(utteranceId, ok = true, errorMessage = null, errorCode = TextToSpeech.SUCCESS)
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    val msg = TextToSpeechHelper.describeErrorCode(errorCode)
                    mainHandler.post {
                        handleUtteranceComplete(utteranceId, ok = false, errorMessage = msg, errorCode = errorCode)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val msg = "Speech synthesis error."
                    mainHandler.post {
                        handleUtteranceComplete(utteranceId, ok = false, errorMessage = msg, errorCode = TextToSpeech.ERROR)
                    }
                }
            })
            ready = true
            lastInitError = null
            mainHandler.post { onInitResult?.invoke(true, null) }
        } catch (e: Exception) {
            ready = false
            lastInitError = "Android TTS setup error: ${e.message ?: "error"}"
            mainHandler.post { onInitResult?.invoke(false, lastInitError) }
        }
    }

    /**
     * Backward-compatible entry point preserved for existing callers.
     */
    fun speak(text: String, preferredLang: String? = null) {
        speak(
            text = text,
            preferredLang = preferredLang,
            speechRate = currentSpeechRate,
            pitch = currentPitch,
            flushQueue = true,
            onComplete = null
        )
    }

    /**
     * Full Stage 2B speech dispatch supporting clamped rate/pitch, `QUEUE_ADD` sentence
     * streaming, safety admission checks, AudioFocus coordination, and completion callbacks.
     */
    fun speak(
        text: String,
        preferredLang: String? = null,
        speechRate: Float = currentSpeechRate,
        pitch: Float = currentPitch,
        flushQueue: Boolean = true,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onComplete?.invoke(false, "Empty text")
            return false
        }

        val gate = AutomationControlState.checkExecutionAllowed("native_tts_speak")
        if (!gate.ok) {
            stop()
            onComplete?.invoke(false, gate.message)
            return false
        }

        val engine = tts
        if (!ready || engine == null) {
            val err = lastInitError ?: "Android TTS is not ready."
            mainHandler.post { onSpeakingChanged(false) }
            onComplete?.invoke(false, err)
            return false
        }

        if (audioFocusController != null && audioFocusController.isInCall()) {
            onComplete?.invoke(false, "Audio paused during active call.")
            return false
        }

        val safeRate = VoicePreferencesStore.clampSpeechRate(speechRate)
        val safePitch = VoicePreferencesStore.clampPitch(pitch)
        currentSpeechRate = safeRate
        currentPitch = safePitch

        val langTag = TextToSpeechHelper.resolveLocaleTag(clean, preferredLang)
        val locale = toLocale(langTag)
        try {
            val res = engine.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (locale.language.equals("hi", ignoreCase = true)) {
                    hindiAvailable = false
                }
                val fallbackRes = engine.setLanguage(Locale("en", "IN"))
                if (fallbackRes == TextToSpeech.LANG_MISSING_DATA || fallbackRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.ENGLISH)
                }
            } else if (locale.language.equals("hi", ignoreCase = true)) {
                hindiAvailable = true
            }
            applyMatchingLocalVoice(engine, locale, preferredLocalVoiceName)
            engine.setSpeechRate(safeRate)
            engine.setPitch(safePitch)
        } catch (_: Exception) {
        }

        if (flushQueue) {
            clearPendingUtterances("Flushed by newer utterance")
        }
        val epoch = activeEpoch.get()
        val id = "ankita_tts_${utteranceSeq.incrementAndGet()}"
        utteranceEpochs[id] = epoch
        if (onComplete != null) {
            completionCallbacks[id] = onComplete
        }

        acquireFocusForSpeech()
        cancelSafetyTimeout()
        activeUtteranceId = id
        speaking = true
        mainHandler.post {
            if (isCurrentUtterance(id)) onSpeakingChanged(true)
        }

        val queueMode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val params = Bundle()
        val enqueueStatus = try {
            engine.speak(clean, queueMode, params, id)
        } catch (e: Exception) {
            handleUtteranceComplete(id, ok = false, errorMessage = "TTS speak error: ${e.message ?: "error"}", errorCode = TextToSpeech.ERROR)
            return false
        }

        if (enqueueStatus == TextToSpeech.ERROR) {
            handleUtteranceComplete(id, ok = false, errorMessage = "Android TTS failed to enqueue utterance.", errorCode = TextToSpeech.ERROR)
            return false
        }

        val timeoutMs = ((clean.length * 95L) / safeRate).toLong().coerceIn(3_000L, 45_000L)
        safetyTimeoutRunnable = Runnable {
            if (speaking && activeUtteranceId == id) {
                handleUtteranceComplete(id, ok = false, errorMessage = "TTS utterance timed out.", errorCode = TextToSpeech.ERROR_NETWORK_TIMEOUT)
            }
        }.also { mainHandler.postDelayed(it, timeoutMs) }
        return true
    }

    fun stop() {
        activeEpoch.incrementAndGet()
        cancelSafetyTimeout()
        clearPendingUtterances("Stopped")
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        val wasSpeaking = speaking
        speaking = false
        activeUtteranceId = null
        releaseSelfManagedFocus()
        if (wasSpeaking) {
            mainHandler.post { onSpeakingChanged(false) }
        }
    }

    fun shutdown() {
        activeEpoch.incrementAndGet()
        cancelSafetyTimeout()
        clearPendingUtterances("Shutdown")
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ready = false
        speaking = false
        hindiAvailable = false
        activeUtteranceId = null
        releaseSelfManagedFocus()
    }

    private fun isCurrentUtterance(utteranceId: String?): Boolean {
        if (utteranceId.isNullOrBlank()) return false
        val epoch = utteranceEpochs[utteranceId] ?: return false
        return epoch == activeEpoch.get()
    }

    private fun handleUtteranceComplete(
        utteranceId: String?,
        ok: Boolean,
        errorMessage: String?,
        errorCode: Int
    ) {
        val id = utteranceId ?: return
        val epoch = utteranceEpochs.remove(id)
        val callback = completionCallbacks.remove(id)
        if (epoch == null || epoch != activeEpoch.get()) {
            // Stale utterance callback from a flushed/stopped turn — ignore completely.
            return
        }

        if (!ok && errorMessage != null) {
            onTtsError?.invoke(errorMessage, errorCode)
        }
        callback?.invoke(ok, errorMessage)

        if (activeUtteranceId == id || utteranceEpochs.isEmpty()) {
            finishSpeaking()
        }
    }

    private fun clearPendingUtterances(reason: String) {
        val pending = completionCallbacks.values.toList()
        completionCallbacks.clear()
        utteranceEpochs.clear()
        pending.forEach { cb -> cb(false, reason) }
    }

    private fun finishSpeaking() {
        cancelSafetyTimeout()
        activeUtteranceId = null
        speaking = false
        releaseSelfManagedFocus()
        onSpeakingChanged(false)
    }

    private fun cancelSafetyTimeout() {
        safetyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        safetyTimeoutRunnable = null
    }

    private fun toLocale(tag: String): Locale {
        val parts = tag.split('-', '_')
        return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
    }

    private fun applyMatchingLocalVoice(engine: TextToSpeech, locale: Locale, voiceHint: String?) {
        val hint = voiceHint?.takeIf { it.isNotBlank() } ?: return
        try {
            val voices = engine.voices ?: return
            val match = voices.firstOrNull { v ->
                v.locale?.language.equals(locale.language, ignoreCase = true) &&
                    v.name.equals(hint, ignoreCase = true)
            }
            if (match != null) {
                engine.voice = match
            }
        } catch (_: Exception) {
        }
    }

    private fun acquireFocusForSpeech() {
        if (audioFocusController != null) {
            // Reuse owner's AudioFocusController without creating a competing AudioFocusRequest.
            audioFocusController.requestSessionFocus()
            return
        }
        requestSelfManagedTransientFocus()
    }

    private fun requestSelfManagedTransientFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseSelfManagedFocus() {
        // Never call audioFocusController.release() here — the owning service manages receiver lifecycle.
        if (audioFocusController != null) return
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }
}
