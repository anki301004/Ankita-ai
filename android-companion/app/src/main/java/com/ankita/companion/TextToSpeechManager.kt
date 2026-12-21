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

/**
 * Device-native Android TextToSpeech manager (zero cost, works offline with installed voice packs).
 * Automatically switches between Hindi (hi-IN) and Indian English (en-IN) and manages AudioFocus.
 */
class TextToSpeechManager(
    context: Context,
    private val onSpeakingChanged: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var tts: TextToSpeech? = null
    private var ready = false
    private var speaking = false
    private var focusRequest: AudioFocusRequest? = null
    private var safetyTimeoutRunnable: Runnable? = null

    init {
        tts = TextToSpeech(appContext, this)
    }

    fun isReady(): Boolean = ready
    fun isSpeaking(): Boolean = speaking

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }
        tts?.setLanguage(Locale("en", "IN"))
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    speaking = true
                    onSpeakingChanged(true)
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post { finishSpeaking() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post { finishSpeaking() }
            }
        })
        ready = true
    }

    fun speak(text: String, preferredLang: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (!ready || tts == null) {
            mainHandler.post { onSpeakingChanged(false) }
            return
        }

        val locale = resolveLocale(clean, preferredLang)
        try {
            val res = tts?.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale("en", "IN"))
            }
        } catch (_: Exception) {
        }

        requestTransientFocus()
        cancelSafetyTimeout()
        speaking = true
        onSpeakingChanged(true)

        val params = Bundle()
        val id = "ankita_tts_${System.currentTimeMillis()}"
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, params, id)

        val timeoutMs = (clean.length * 90L).coerceIn(2500L, 18000L)
        safetyTimeoutRunnable = Runnable {
            if (speaking) finishSpeaking()
        }.also { mainHandler.postDelayed(it, timeoutMs) }
    }

    fun stop() {
        cancelSafetyTimeout()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        if (speaking) {
            finishSpeaking()
        } else {
            abandonFocus()
        }
    }

    fun shutdown() {
        cancelSafetyTimeout()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ready = false
        speaking = false
        abandonFocus()
    }

    private fun finishSpeaking() {
        cancelSafetyTimeout()
        speaking = false
        abandonFocus()
        onSpeakingChanged(false)
    }

    private fun cancelSafetyTimeout() {
        safetyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        safetyTimeoutRunnable = null
    }

    private fun resolveLocale(text: String, hint: String?): Locale {
        if (!hint.isNullOrBlank()) {
            val parts = hint.split('-', '_')
            return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
        }
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari) Locale("hi", "IN") else Locale("en", "IN")
    }

    private fun requestTransientFocus() {
        val am = audioManager ?: return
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
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }
}
