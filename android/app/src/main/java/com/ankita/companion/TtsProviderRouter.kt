package com.ankita.companion

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class TtsBackendUsed {
    NONE,
    CLOUD,
    NATIVE,
    BLOCKED,
    CANCELLED
}

data class TtsSpeakRequest(
    val text: String,
    val preferredLang: String? = null,
    val turnId: Long = 0L,
    val flushQueue: Boolean = true,
    val settings: VoiceSettings = VoiceSettings(),
    val style: String? = null
)

data class TtsDispatchResult(
    val ok: Boolean,
    val backendUsed: TtsBackendUsed,
    val fallbackReason: String? = null,
    val errorKind: CloudTtsErrorKind = CloudTtsErrorKind.NONE,
    val turnId: Long = 0L
)

/**
 * Pure-JVM interfaces so [TtsProviderRouter] can be verified thoroughly without Android stubs.
 */
interface CloudTtsSynthesizer {
    fun synthesize(
        text: String,
        voiceName: String,
        style: String?,
        isCancelled: () -> Boolean
    ): CloudTtsResult

    fun cancelAndClear()
}

interface CloudAudioPlayer {
    fun play(
        audio: CloudTtsResult.Audio,
        speechRate: Float,
        pitch: Float,
        isCancelled: () -> Boolean,
        onStarted: () -> Unit,
        onFinished: (Boolean, String?) -> Unit
    )

    fun stopAndClear()
}

interface NativeTtsSpeaker {
    fun speak(
        text: String,
        preferredLang: String?,
        speechRate: Float,
        pitch: Float,
        flushQueue: Boolean,
        isStale: () -> Boolean,
        onStarted: () -> Unit,
        onFinished: (Boolean, String?) -> Unit
    ): Boolean

    fun stop()

    fun isHindiVoiceAvailable(): Boolean
}

interface TtsSafetyGate {
    fun checkAllowed(actionName: String): ActionResult
    fun isBlocked(): Boolean
}

/**
 * Two-tier TTS router coordinating Cloud TTS (`POST /api/tts`) with automatic
 * Android native `TextToSpeech` fallback.
 *
 * Guarantees:
 * - Emergency Stop and Pause All block every new TTS operation (both cloud and native).
 * - Stale turn IDs or cancelled epochs never play audio or fire stale completion callbacks.
 * - Quota/browser fallback responses optionally apply a bounded cooldown so subsequent
 *   sentences fall back immediately to native TTS without extra HTTP latency.
 * - Audio buffers are wiped on Stop, Emergency Stop, Revoke, and stale turn rejection.
 */
class TtsProviderRouter(
    private val cloudSynthesizer: CloudTtsSynthesizer,
    private val cloudPlayer: CloudAudioPlayer,
    private val nativeSpeaker: NativeTtsSpeaker,
    private val safetyGate: TtsSafetyGate,
    private val currentTurnIdProvider: () -> Long = { 0L },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val quotaCooldownMs: Long = DEFAULT_QUOTA_COOLDOWN_MS,
    private val playbackAwaitTimeoutMs: Long = DEFAULT_PLAYBACK_AWAIT_TIMEOUT_MS,
    private val onSpeakingChanged: (Boolean) -> Unit = {}
) {
    private val routerEpoch = AtomicLong(0L)
    private val cloudCooldownUntilMs = AtomicLong(0L)

    fun isCloudInQuotaCooldown(nowMs: Long = clockMs()): Boolean =
        nowMs < cloudCooldownUntilMs.get()

    fun clearQuotaCooldown() {
        cloudCooldownUntilMs.set(0L)
    }

    fun currentEpoch(): Long = routerEpoch.get()

    fun isStale(turnId: Long, epoch: Long): Boolean {
        if (routerEpoch.get() != epoch) return true
        val activeTurn = currentTurnIdProvider()
        return turnId > 0L && activeTurn != turnId
    }

    fun stop() {
        routerEpoch.incrementAndGet()
        cloudSynthesizer.cancelAndClear()
        cloudPlayer.stopAndClear()
        nativeSpeaker.stop()
        onSpeakingChanged(false)
    }

    fun cancelForEmergencyStop() {
        clearQuotaCooldown()
        stop()
    }

    fun clearForRevoke() {
        clearQuotaCooldown()
        stop()
    }

    /**
     * Resolves speech rate, pitch, and target language tag using [VoiceSettings].
     */
    fun resolveTargetLanguage(text: String, preferredLang: String?, settings: VoiceSettings): String {
        val detected = preferredLang?.takeIf { it.isNotBlank() }
            ?: VoiceSessionManager.detectLanguageTag(text)
        return VoicePreferencesStore.resolveEffectiveLanguageTag(settings.recognitionLanguage, detected)
    }

    /**
     * Blocking two-tier TTS execution (always call on a background thread in Android).
     * Never silently swallows Stop/Emergency Stop; falls back to native TTS on cloud errors.
     */
    fun speakBlocking(request: TtsSpeakRequest): TtsDispatchResult {
        val clean = request.text.trim()
        if (clean.isEmpty()) {
            return TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.NONE,
                fallbackReason = "Empty text",
                errorKind = CloudTtsErrorKind.INVALID_PAYLOAD,
                turnId = request.turnId
            )
        }

        val initialGate = safetyGate.checkAllowed("tts_speak")
        if (!initialGate.ok) {
            cloudPlayer.stopAndClear()
            nativeSpeaker.stop()
            return TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.BLOCKED,
                fallbackReason = initialGate.message,
                errorKind = CloudTtsErrorKind.BLOCKED_BY_SAFETY,
                turnId = request.turnId
            )
        }

        val epoch = routerEpoch.get()
        if (isStale(request.turnId, epoch)) {
            return TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.CANCELLED,
                fallbackReason = "Stale turn rejected before TTS",
                errorKind = CloudTtsErrorKind.CANCELLED,
                turnId = request.turnId
            )
        }

        val safeRate = VoicePreferencesStore.clampSpeechRate(request.settings.speechRate)
        val safePitch = VoicePreferencesStore.clampPitch(request.settings.pitch)
        val safeVoice = VoicePreferencesStore.sanitizeVoiceName(request.settings.voiceName)
        val targetLang = resolveTargetLanguage(clean, request.preferredLang, request.settings)

        fun aborted(): Boolean = isStale(request.turnId, epoch) || safetyGate.isBlocked()

        var fallbackReason: String? = null
        var fallbackKind: CloudTtsErrorKind = CloudTtsErrorKind.NONE

        val shouldTryCloud = request.settings.ttsMode == VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK &&
            !isCloudInQuotaCooldown()

        if (request.settings.ttsMode == VoiceTtsMode.LOCAL_ONLY) {
            fallbackKind = CloudTtsErrorKind.DISABLED_BY_POLICY
            fallbackReason = "Cloud TTS disabled by user preference (On-Device Only)."
        } else if (isCloudInQuotaCooldown()) {
            fallbackKind = CloudTtsErrorKind.QUOTA_EXCEEDED
            fallbackReason = "Cloud TTS in temporary quota cooldown; using local voice."
        }

        if (shouldTryCloud) {
            val cloudResult = cloudSynthesizer.synthesize(
                text = clean,
                voiceName = safeVoice,
                style = request.style,
                isCancelled = ::aborted
            )

            if (isStale(request.turnId, epoch)) {
                if (cloudResult is CloudTtsResult.Audio) cloudResult.wipe()
                return TtsDispatchResult(
                    ok = false,
                    backendUsed = TtsBackendUsed.CANCELLED,
                    fallbackReason = "Stale turn rejected after Cloud TTS fetch",
                    errorKind = CloudTtsErrorKind.CANCELLED,
                    turnId = request.turnId
                )
            }

            if (safetyGate.isBlocked()) {
                if (cloudResult is CloudTtsResult.Audio) cloudResult.wipe()
                val blockedGate = safetyGate.checkAllowed("tts_play")
                return TtsDispatchResult(
                    ok = false,
                    backendUsed = TtsBackendUsed.BLOCKED,
                    fallbackReason = blockedGate.message,
                    errorKind = CloudTtsErrorKind.BLOCKED_BY_SAFETY,
                    turnId = request.turnId
                )
            }

            when (cloudResult) {
                is CloudTtsResult.Audio -> {
                    val doneLatch = CountDownLatch(1)
                    val okRef = AtomicBoolean(false)
                    val errRef = AtomicReference<String?>(null)

                    cloudPlayer.play(
                        audio = cloudResult,
                        speechRate = safeRate,
                        pitch = safePitch,
                        isCancelled = ::aborted,
                        onStarted = {
                            if (!aborted()) onSpeakingChanged(true)
                        },
                        onFinished = { ok, err ->
                            okRef.set(ok)
                            errRef.set(err)
                            onSpeakingChanged(false)
                            doneLatch.countDown()
                        }
                    )

                    val completedInTime = try {
                        doneLatch.await(playbackAwaitTimeoutMs, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        cloudPlayer.stopAndClear()
                        onSpeakingChanged(false)
                        return TtsDispatchResult(
                            ok = false,
                            backendUsed = TtsBackendUsed.CANCELLED,
                            fallbackReason = "Cloud TTS playback interrupted",
                            errorKind = CloudTtsErrorKind.CANCELLED,
                            turnId = request.turnId
                        )
                    }

                    if (!completedInTime) {
                        cloudPlayer.stopAndClear()
                        onSpeakingChanged(false)
                        fallbackKind = CloudTtsErrorKind.TIMEOUT
                        fallbackReason = "Cloud audio playback timed out."
                    } else if (isStale(request.turnId, epoch)) {
                        return TtsDispatchResult(
                            ok = false,
                            backendUsed = TtsBackendUsed.CANCELLED,
                            fallbackReason = "Stale turn rejected during playback",
                            errorKind = CloudTtsErrorKind.CANCELLED,
                            turnId = request.turnId
                        )
                    } else if (safetyGate.isBlocked()) {
                        return TtsDispatchResult(
                            ok = false,
                            backendUsed = TtsBackendUsed.BLOCKED,
                            fallbackReason = safetyGate.checkAllowed("tts_play").message,
                            errorKind = CloudTtsErrorKind.BLOCKED_BY_SAFETY,
                            turnId = request.turnId
                        )
                    } else if (okRef.get()) {
                        return TtsDispatchResult(
                            ok = true,
                            backendUsed = TtsBackendUsed.CLOUD,
                            turnId = request.turnId
                        )
                    } else {
                        fallbackKind = CloudTtsErrorKind.AUDIO_DECODE_ERROR
                        fallbackReason = errRef.get() ?: "Cloud audio playback failed."
                    }
                }

                is CloudTtsResult.Fallback -> {
                    if (cloudResult.kind == CloudTtsErrorKind.CANCELLED) {
                        return TtsDispatchResult(
                            ok = false,
                            backendUsed = TtsBackendUsed.CANCELLED,
                            fallbackReason = cloudResult.reason,
                            errorKind = CloudTtsErrorKind.CANCELLED,
                            turnId = request.turnId
                        )
                    }
                    if (cloudResult.kind == CloudTtsErrorKind.BLOCKED_BY_SAFETY) {
                        return TtsDispatchResult(
                            ok = false,
                            backendUsed = TtsBackendUsed.BLOCKED,
                            fallbackReason = cloudResult.reason,
                            errorKind = CloudTtsErrorKind.BLOCKED_BY_SAFETY,
                            turnId = request.turnId
                        )
                    }
                    if (cloudResult.kind == CloudTtsErrorKind.QUOTA_EXCEEDED ||
                        cloudResult.kind == CloudTtsErrorKind.BROWSER_FALLBACK
                    ) {
                        if (quotaCooldownMs > 0L) {
                            cloudCooldownUntilMs.set(clockMs() + quotaCooldownMs)
                        }
                    }
                    fallbackKind = cloudResult.kind
                    fallbackReason = cloudResult.reason
                }
            }
        }

        // Re-verify safety & turn fencing before native fallback.
        val nativeGate = safetyGate.checkAllowed("native_tts_fallback")
        if (!nativeGate.ok) {
            nativeSpeaker.stop()
            return TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.BLOCKED,
                fallbackReason = nativeGate.message,
                errorKind = CloudTtsErrorKind.BLOCKED_BY_SAFETY,
                turnId = request.turnId
            )
        }
        if (isStale(request.turnId, epoch)) {
            return TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.CANCELLED,
                fallbackReason = "Stale turn rejected before native fallback",
                errorKind = CloudTtsErrorKind.CANCELLED,
                turnId = request.turnId
            )
        }

        val nativeStarted = nativeSpeaker.speak(
            text = clean,
            preferredLang = targetLang,
            speechRate = safeRate,
            pitch = safePitch,
            flushQueue = request.flushQueue,
            isStale = ::aborted,
            onStarted = {
                if (!aborted()) onSpeakingChanged(true)
            },
            onFinished = { _, _ ->
                if (!isStale(request.turnId, epoch)) {
                    onSpeakingChanged(false)
                }
            }
        )

        return if (nativeStarted) {
            TtsDispatchResult(
                ok = true,
                backendUsed = TtsBackendUsed.NATIVE,
                fallbackReason = fallbackReason,
                errorKind = fallbackKind,
                turnId = request.turnId
            )
        } else {
            TtsDispatchResult(
                ok = false,
                backendUsed = TtsBackendUsed.NATIVE,
                fallbackReason = fallbackReason ?: "Native TTS unavailable.",
                errorKind = fallbackKind,
                turnId = request.turnId
            )
        }
    }

    companion object {
        const val DEFAULT_QUOTA_COOLDOWN_MS = 30_000L
        const val DEFAULT_PLAYBACK_AWAIT_TIMEOUT_MS = 25_000L

        fun createDefault(
            context: Context,
            cloudTtsClient: CloudTtsClient,
            nativeTtsManager: TextToSpeechManager,
            onSpeakingChanged: (Boolean) -> Unit = {}
        ): TtsProviderRouter {
            val safetyGate = object : TtsSafetyGate {
                override fun checkAllowed(actionName: String): ActionResult =
                    AutomationControlState.checkExecutionAllowed(actionName)

                override fun isBlocked(): Boolean =
                    AutomationControlState.isExecutionBlocked()
            }

            val nativeAdapter = object : NativeTtsSpeaker {
                override fun speak(
                    text: String,
                    preferredLang: String?,
                    speechRate: Float,
                    pitch: Float,
                    flushQueue: Boolean,
                    isStale: () -> Boolean,
                    onStarted: () -> Unit,
                    onFinished: (Boolean, String?) -> Unit
                ): Boolean {
                    if (isStale()) return false
                    return nativeTtsManager.speak(
                        text = text,
                        preferredLang = preferredLang,
                        speechRate = speechRate,
                        pitch = pitch,
                        flushQueue = flushQueue,
                        onComplete = { ok, err ->
                            if (!isStale()) onFinished(ok, err)
                        }
                    ).also { started ->
                        if (started && !isStale()) onStarted()
                    }
                }

                override fun stop() = nativeTtsManager.stop()
                override fun isHindiVoiceAvailable(): Boolean = nativeTtsManager.isHindiVoiceAvailable()
            }

            return TtsProviderRouter(
                cloudSynthesizer = cloudTtsClient,
                cloudPlayer = cloudTtsClient,
                nativeSpeaker = nativeAdapter,
                safetyGate = safetyGate,
                currentTurnIdProvider = { LiveVoiceStateStore.currentTurnId() },
                onSpeakingChanged = onSpeakingChanged
            )
        }
    }
}
