package com.ankita.companion

/**
 * Pure-JVM error classification for active speech recognition turns.
 */
enum class VoiceTurnErrorKind {
    SILENCE_OR_NO_MATCH,
    RECOGNIZER_BUSY,
    AUDIO_ERROR,
    NETWORK_ERROR,
    PERMISSION_FATAL,
    UNKNOWN
}

/**
 * Bounded turn-loop decision preventing runaway microphone retry loops and battery drain.
 */
sealed class VoiceTurnDecision {
    data class Retry(
        val delayMs: Long,
        val kind: VoiceTurnErrorKind,
        val attempt: Int,
        val consecutiveSilence: Int
    ) : VoiceTurnDecision()

    data class AutoSleep(
        val reason: String,
        val kind: VoiceTurnErrorKind,
        val consecutiveSilence: Int,
        val idleElapsedMs: Long
    ) : VoiceTurnDecision()

    data class StopFatal(
        val reason: String,
        val kind: VoiceTurnErrorKind
    ) : VoiceTurnDecision()
}

data class VoiceTurnPolicyConfig(
    val baseRetryMs: Long = 900L,
    val maxRetryMs: Long = 12_000L,
    val maxConsecutiveSilenceTurns: Int = 4,
    val maxConsecutiveErrors: Int = 5,
    val idleTimeoutMs: Long = 60_000L
) {
    fun normalized(): VoiceTurnPolicyConfig {
        val safeBase = baseRetryMs.coerceIn(250L, 10_000L)
        val safeMax = maxRetryMs.coerceIn(safeBase, 30_000L)
        return copy(
            baseRetryMs = safeBase,
            maxRetryMs = safeMax,
            maxConsecutiveSilenceTurns = maxConsecutiveSilenceTurns.coerceIn(1, 20),
            maxConsecutiveErrors = maxConsecutiveErrors.coerceIn(1, 20),
            idleTimeoutMs = idleTimeoutMs.coerceIn(15_000L, 600_000L)
        )
    }
}

/**
 * Thread-safe, pure-JVM continuous voice turn policy:
 * - Classifies speech recognition errors cleanly.
 * - Computes bounded exponential retry backoff (no fixed 950ms infinite spin).
 * - Tracks consecutive silence/no-match turns and elapsed idle time.
 * - Requests idle auto-sleep when silence, error, or idle timeout limits are reached.
 */
class VoiceTurnPolicy(
    initialConfig: VoiceTurnPolicyConfig = VoiceTurnPolicyConfig(),
    initialNowMs: Long = System.currentTimeMillis()
) {
    private val lock = Any()
    private var config: VoiceTurnPolicyConfig = initialConfig.normalized()
    private var retryAttempt: Int = 0
    private var consecutiveSilenceTurns: Int = 0
    private var consecutiveErrors: Int = 0
    private var lastActivityMs: Long = initialNowMs

    fun updateConfig(newConfig: VoiceTurnPolicyConfig) {
        synchronized(lock) {
            config = newConfig.normalized()
        }
    }

    fun getConfig(): VoiceTurnPolicyConfig = synchronized(lock) { config }

    fun retryAttemptCount(): Int = synchronized(lock) { retryAttempt }
    fun consecutiveSilenceCount(): Int = synchronized(lock) { consecutiveSilenceTurns }
    fun consecutiveErrorCount(): Int = synchronized(lock) { consecutiveErrors }

    fun idleElapsedMs(nowMs: Long = System.currentTimeMillis()): Long = synchronized(lock) {
        (nowMs - lastActivityMs).coerceAtLeast(0L)
    }

    fun recordUserSpeech(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            retryAttempt = 0
            consecutiveSilenceTurns = 0
            consecutiveErrors = 0
            lastActivityMs = nowMs
        }
    }

    fun recordAssistantReply(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            retryAttempt = 0
            consecutiveErrors = 0
            lastActivityMs = nowMs
        }
    }

    fun shouldAutoSleepForIdle(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        (nowMs - lastActivityMs).coerceAtLeast(0L) >= config.idleTimeoutMs
    }

    fun reset(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            retryAttempt = 0
            consecutiveSilenceTurns = 0
            consecutiveErrors = 0
            lastActivityMs = nowMs
        }
    }

    fun onRecognitionError(
        errorMessage: String?,
        fatalPermission: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): VoiceTurnDecision {
        val kind = classifyError(errorMessage, fatalPermission)
        return onRecognitionError(kind, errorMessage.orEmpty(), nowMs)
    }

    fun onRecognitionError(
        kind: VoiceTurnErrorKind,
        errorMessage: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): VoiceTurnDecision {
        synchronized(lock) {
            val idleMs = (nowMs - lastActivityMs).coerceAtLeast(0L)

            if (kind == VoiceTurnErrorKind.PERMISSION_FATAL) {
                return VoiceTurnDecision.StopFatal(
                    reason = errorMessage.ifBlank { "Microphone permission required." },
                    kind = kind
                )
            }

            if (kind == VoiceTurnErrorKind.SILENCE_OR_NO_MATCH) {
                consecutiveSilenceTurns++
                retryAttempt++
                if (idleMs >= config.idleTimeoutMs) {
                    return VoiceTurnDecision.AutoSleep(
                        reason = "Voice session paused after ${idleMs / 1000}s of inactivity.",
                        kind = kind,
                        consecutiveSilence = consecutiveSilenceTurns,
                        idleElapsedMs = idleMs
                    )
                }
                if (consecutiveSilenceTurns >= config.maxConsecutiveSilenceTurns) {
                    return VoiceTurnDecision.AutoSleep(
                        reason = "No speech heard for $consecutiveSilenceTurns turns — resting to save battery.",
                        kind = kind,
                        consecutiveSilence = consecutiveSilenceTurns,
                        idleElapsedMs = idleMs
                    )
                }
                return VoiceTurnDecision.Retry(
                    delayMs = computeBackoffMsLocked(kind, retryAttempt),
                    kind = kind,
                    attempt = retryAttempt,
                    consecutiveSilence = consecutiveSilenceTurns
                )
            }

            consecutiveErrors++
            retryAttempt++
            if (idleMs >= config.idleTimeoutMs) {
                return VoiceTurnDecision.AutoSleep(
                    reason = "Voice session paused after ${idleMs / 1000}s of inactivity.",
                    kind = kind,
                    consecutiveSilence = consecutiveSilenceTurns,
                    idleElapsedMs = idleMs
                )
            }
            if (consecutiveErrors >= config.maxConsecutiveErrors) {
                val reason = when (kind) {
                    VoiceTurnErrorKind.NETWORK_ERROR ->
                        "Speech network unavailable — pausing auto-listen to save battery."
                    VoiceTurnErrorKind.AUDIO_ERROR ->
                        "Microphone unavailable — pausing auto-listen."
                    VoiceTurnErrorKind.RECOGNIZER_BUSY ->
                        "Speech recognizer stayed busy — pausing auto-listen."
                    else ->
                        "Repeated speech errors — pausing auto-listen to save battery."
                }
                return VoiceTurnDecision.AutoSleep(
                    reason = reason,
                    kind = kind,
                    consecutiveSilence = consecutiveSilenceTurns,
                    idleElapsedMs = idleMs
                )
            }

            return VoiceTurnDecision.Retry(
                delayMs = computeBackoffMsLocked(kind, retryAttempt),
                kind = kind,
                attempt = retryAttempt,
                consecutiveSilence = consecutiveSilenceTurns
            )
        }
    }

    private fun computeBackoffMsLocked(kind: VoiceTurnErrorKind, attempt: Int): Long {
        val base = when (kind) {
            VoiceTurnErrorKind.RECOGNIZER_BUSY -> (config.baseRetryMs * 2L).coerceAtMost(config.maxRetryMs)
            VoiceTurnErrorKind.NETWORK_ERROR -> (config.baseRetryMs * 2L).coerceAtMost(config.maxRetryMs)
            VoiceTurnErrorKind.AUDIO_ERROR -> (config.baseRetryMs * 2L).coerceAtMost(config.maxRetryMs)
            else -> config.baseRetryMs
        }
        val shift = (attempt - 1).coerceIn(0, 6)
        val scaled = base * (1L shl shift)
        return scaled.coerceAtMost(config.maxRetryMs)
    }

    companion object {
        fun classifyError(message: String?, fatalPermission: Boolean): VoiceTurnErrorKind {
            if (fatalPermission) return VoiceTurnErrorKind.PERMISSION_FATAL
            val lower = message.orEmpty().lowercase()
            return when {
                lower.contains("permission") -> VoiceTurnErrorKind.PERMISSION_FATAL
                lower.contains("no speech") ||
                    lower.contains("no match") ||
                    lower.contains("didn't catch") ||
                    lower.contains("silence") -> VoiceTurnErrorKind.SILENCE_OR_NO_MATCH
                lower.contains("busy") -> VoiceTurnErrorKind.RECOGNIZER_BUSY
                lower.contains("network") ||
                    lower.contains("timeout") ||
                    lower.contains("offline") ||
                    lower.contains("connect") -> VoiceTurnErrorKind.NETWORK_ERROR
                lower.contains("audio") ||
                    lower.contains("recording") ||
                    lower.contains("mic") -> VoiceTurnErrorKind.AUDIO_ERROR
                else -> VoiceTurnErrorKind.UNKNOWN
            }
        }
    }
}
