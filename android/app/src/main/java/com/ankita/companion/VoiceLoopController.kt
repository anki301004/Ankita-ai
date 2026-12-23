package com.ankita.companion

import java.util.concurrent.atomic.AtomicLong

/**
 * Source of a barge-in / speech interruption request.
 */
enum class BargeInTrigger {
    USER_BUTTON,
    HEADSET_BUTTON,
    PARTIAL_STOP_INTENT,
    AUDIO_INTERRUPTION
}

/**
 * Outcome returned by [SafeBargeInCoordinator.evaluate].
 */
data class BargeInDecision(
    val allowed: Boolean,
    val reason: String,
    val resumeListenDelayMs: Long = 0L
)

/**
 * Pure-JVM barge-in guard preventing uncontrolled speaker-to-mic feedback loops.
 *
 * Honesty guarantee:
 * - Does NOT claim full-duplex hardware AEC unless the caller explicitly proves
 *   `hardwareAecAvailable == true`. When AEC is unavailable (the standard case for
 *   Android `SpeechRecognizer`), automatic speaker-overlap listening is NOT enabled;
 *   only explicit user button, headset button, system audio interruption, or explicit
 *   stop-word intents are permitted, plus a short debounce and post-TTS echo guard.
 */
class SafeBargeInCoordinator(
    private val minDebounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val postInterruptDelayMs: Long = DEFAULT_POST_INTERRUPT_DELAY_MS
) {
    private val lock = Any()
    private var lastInterruptAtMs: Long = -1L

    fun evaluate(
        trigger: BargeInTrigger,
        bargeInMode: VoiceBargeInMode,
        hardwareAecAvailable: Boolean = false,
        echoGuardActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): BargeInDecision {
        synchronized(lock) {
            // Debounce rapid duplicate triggers (e.g. partial transcript repeating "stop").
            if (lastInterruptAtMs >= 0L && nowMs - lastInterruptAtMs in 0 until minDebounceMs) {
                return BargeInDecision(false, "Debounced duplicate interruption")
            }

            val allowed = when (trigger) {
                BargeInTrigger.USER_BUTTON,
                BargeInTrigger.AUDIO_INTERRUPTION -> true

                BargeInTrigger.HEADSET_BUTTON -> {
                    bargeInMode == VoiceBargeInMode.BUTTON_AND_HEADSET ||
                        bargeInMode == VoiceBargeInMode.HANDS_FREE_AEC
                }

                BargeInTrigger.PARTIAL_STOP_INTENT -> {
                    if (echoGuardActive && !hardwareAecAvailable) {
                        false
                    } else {
                        bargeInMode == VoiceBargeInMode.BUTTON_AND_HEADSET ||
                            bargeInMode == VoiceBargeInMode.HANDS_FREE_AEC
                    }
                }
            }

            if (!allowed) {
                val reason = when {
                    echoGuardActive && !hardwareAecAvailable ->
                        "Suppressed during post-TTS echo guard (no hardware AEC)"
                    bargeInMode == VoiceBargeInMode.BUTTON_ONLY ->
                        "Barge-in restricted to button only by user preference"
                    else -> "Barge-in trigger ignored by policy"
                }
                return BargeInDecision(false, reason)
            }

            lastInterruptAtMs = nowMs
            return BargeInDecision(
                allowed = true,
                reason = "Interrupted by ${trigger.name}",
                resumeListenDelayMs = postInterruptDelayMs
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            lastInterruptAtMs = -1L
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 220L
        const val DEFAULT_POST_INTERRUPT_DELAY_MS = 280L
        const val DEFAULT_POST_TTS_LISTEN_DELAY_MS = 950L
    }
}

/**
 * Pure-JVM action emitted by [ContinuousVoiceLoopStateMachine].
 */
sealed class VoiceLoopAction {
    data class ScheduleListen(val delayMs: Long, val detail: String) : VoiceLoopAction()
    data class EnterState(val state: LiveVoiceState, val detail: String) : VoiceLoopAction()
    data class AutoSleep(val reason: String) : VoiceLoopAction()
    data class StopService(val reason: String) : VoiceLoopAction()
    data class InterruptAndListen(val newTurnId: Long, val delayMs: Long, val reason: String) : VoiceLoopAction()
    data class StopAndClear(val newTurnId: Long, val clearBuffers: Boolean, val reason: String) : VoiceLoopAction()
    data class Ignored(val reason: String) : VoiceLoopAction()
}

/**
 * Pure-JVM state machine driving the controlled continuous voice cycle:
 *
 *   LISTENING -> THINKING -> SPEAKING -> LISTENING
 *
 * Guarantees:
 * - Strictly enforces [VoiceTurnPolicy] backoff, max consecutive silence/errors, and idle auto-sleep.
 * - Never keeps the mic active when paused, muted, stopped, auto-sleeping, or blocked by safety gate.
 * - Uses monotonic turn-ID fencing so stale AI or TTS callbacks are always rejected.
 */
class ContinuousVoiceLoopStateMachine(
    private val turnPolicy: VoiceTurnPolicy,
    private val safetyBlockedProvider: () -> Boolean = { false },
    private val postTtsListenDelayMs: Long = SafeBargeInCoordinator.DEFAULT_POST_TTS_LISTEN_DELAY_MS,
    private val initialTurnId: Long = 0L
) {
    private val lock = Any()
    private val turnIdGen = AtomicLong(initialTurnId)

    @Volatile
    private var currentState: LiveVoiceState = LiveVoiceState.IDLE
    @Volatile
    private var sessionActive: Boolean = false
    @Volatile
    private var muted: Boolean = false
    @Volatile
    private var paused: Boolean = false
    @Volatile
    private var lastCompletedTurnId: Long = -1L

    fun state(): LiveVoiceState = currentState
    fun isSessionActive(): Boolean = sessionActive
    fun currentTurnId(): Long = turnIdGen.get()
    fun isCurrentTurn(turnId: Long): Boolean = turnIdGen.get() == turnId

    fun startSession(nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            if (safetyBlockedProvider()) {
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Blocked by safety control")
            }
            turnPolicy.reset(nowMs)
            sessionActive = true
            muted = false
            paused = false
            lastCompletedTurnId = -1L
            currentState = LiveVoiceState.LISTENING
            return VoiceLoopAction.ScheduleListen(220L, "Listening...")
        }
    }

    fun onUserTranscript(transcript: String, nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            if (!sessionActive || paused || muted || safetyBlockedProvider()) {
                return VoiceLoopAction.Ignored("Session inactive, paused, muted, or blocked")
            }
            if (transcript.isBlank()) {
                return VoiceLoopAction.Ignored("Blank transcript")
            }
            turnPolicy.recordUserSpeech(nowMs)
            turnIdGen.incrementAndGet()
            currentState = LiveVoiceState.THINKING
            return VoiceLoopAction.EnterState(LiveVoiceState.THINKING, "Thinking...")
        }
    }

    fun onFirstSentenceReady(turnId: Long, nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            if (!sessionActive || paused || muted || safetyBlockedProvider()) {
                return VoiceLoopAction.Ignored("Session inactive, paused, muted, or blocked")
            }
            if (turnIdGen.get() != turnId) {
                return VoiceLoopAction.Ignored("Stale turn $turnId rejected before speaking")
            }
            turnPolicy.recordAssistantReply(nowMs)
            currentState = LiveVoiceState.SPEAKING
            return VoiceLoopAction.EnterState(LiveVoiceState.SPEAKING, "Speaking...")
        }
    }

    fun onTtsCompleted(turnId: Long, nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            if (turnIdGen.get() != turnId) {
                return VoiceLoopAction.Ignored("Stale TTS completion rejected for turn $turnId")
            }
            if (lastCompletedTurnId == turnId) {
                return VoiceLoopAction.Ignored("Duplicate TTS completion ignored for turn $turnId")
            }
            lastCompletedTurnId = turnId

            if (safetyBlockedProvider()) {
                sessionActive = false
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Blocked by safety control")
            }
            if (!sessionActive) {
                return VoiceLoopAction.Ignored("Session ended")
            }
            if (paused) {
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.EnterState(LiveVoiceState.PAUSED, "Conversation paused")
            }
            if (muted) {
                currentState = LiveVoiceState.MUTED
                return VoiceLoopAction.EnterState(LiveVoiceState.MUTED, "Microphone muted")
            }
            if (turnPolicy.shouldAutoSleepForIdle(nowMs)) {
                paused = true
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.AutoSleep("Idle timeout reached — tap Resume to continue")
            }
            currentState = LiveVoiceState.LISTENING
            return VoiceLoopAction.ScheduleListen(postTtsListenDelayMs, "Listening...")
        }
    }

    fun onRecognitionError(
        message: String,
        fatalPermission: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): VoiceLoopAction {
        synchronized(lock) {
            if (safetyBlockedProvider()) {
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Blocked by safety control")
            }
            if (!sessionActive || paused || muted) {
                return VoiceLoopAction.Ignored("Session not listening")
            }
            return when (val decision = turnPolicy.onRecognitionError(message, fatalPermission, nowMs)) {
                is VoiceTurnDecision.Retry -> {
                    currentState = LiveVoiceState.LISTENING
                    VoiceLoopAction.ScheduleListen(decision.delayMs, describeRetryReason(decision.kind))
                }
                is VoiceTurnDecision.AutoSleep -> {
                    paused = true
                    currentState = LiveVoiceState.PAUSED
                    VoiceLoopAction.AutoSleep(decision.reason)
                }
                is VoiceTurnDecision.StopFatal -> {
                    sessionActive = false
                    currentState = LiveVoiceState.ERROR
                    VoiceLoopAction.StopService(decision.reason)
                }
            }
        }
    }

    fun onBargeIn(delayMs: Long = SafeBargeInCoordinator.DEFAULT_POST_INTERRUPT_DELAY_MS): VoiceLoopAction {
        synchronized(lock) {
            val newTurn = turnIdGen.incrementAndGet()
            if (safetyBlockedProvider()) {
                paused = true
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.StopAndClear(newTurn, clearBuffers = true, reason = "Blocked by safety control")
            }
            if (!sessionActive || paused || muted) {
                return VoiceLoopAction.Ignored("Interrupted while not actively conversing")
            }
            currentState = LiveVoiceState.INTERRUPTED
            return VoiceLoopAction.InterruptAndListen(newTurn, delayMs, "Stopped — listening")
        }
    }

    fun onSetMuted(targetMuted: Boolean, nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            muted = targetMuted
            if (targetMuted) {
                currentState = LiveVoiceState.MUTED
                return VoiceLoopAction.EnterState(LiveVoiceState.MUTED, "Microphone muted")
            }
            if (safetyBlockedProvider()) {
                muted = true
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Blocked by safety control")
            }
            turnPolicy.reset(nowMs)
            return if (paused) {
                currentState = LiveVoiceState.PAUSED
                VoiceLoopAction.EnterState(LiveVoiceState.PAUSED, "Conversation paused")
            } else {
                currentState = LiveVoiceState.LISTENING
                VoiceLoopAction.ScheduleListen(200L, "Listening...")
            }
        }
    }

    fun onSetPaused(targetPaused: Boolean, nowMs: Long = System.currentTimeMillis()): VoiceLoopAction {
        synchronized(lock) {
            if (targetPaused) {
                paused = true
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = false, reason = "Conversation paused")
            }
            if (safetyBlockedProvider()) {
                paused = true
                currentState = LiveVoiceState.PAUSED
                return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Blocked by safety control")
            }
            paused = false
            turnPolicy.reset(nowMs)
            return if (muted) {
                currentState = LiveVoiceState.MUTED
                VoiceLoopAction.EnterState(LiveVoiceState.MUTED, "Microphone muted")
            } else {
                currentState = LiveVoiceState.LISTENING
                VoiceLoopAction.ScheduleListen(250L, "Resumed — listening...")
            }
        }
    }

    fun onEmergencyStop(): VoiceLoopAction {
        synchronized(lock) {
            sessionActive = false
            paused = true
            muted = false
            currentState = LiveVoiceState.PAUSED
            return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Emergency Stop active")
        }
    }

    fun onRevoke(): VoiceLoopAction {
        synchronized(lock) {
            sessionActive = false
            paused = false
            muted = false
            lastCompletedTurnId = -1L
            currentState = LiveVoiceState.ENDED
            return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = true, reason = "Connection revoked")
        }
    }

    fun onEndSession(): VoiceLoopAction {
        synchronized(lock) {
            sessionActive = false
            paused = false
            muted = false
            currentState = LiveVoiceState.ENDED
            return VoiceLoopAction.StopAndClear(turnIdGen.incrementAndGet(), clearBuffers = false, reason = "Conversation ended")
        }
    }

    data class StartListeningTransition(
        val allowSingleCommand: Boolean,
        val resumedLiveSession: Boolean,
        val nextPaused: Boolean,
        val shouldRequestAudioFocus: Boolean,
        val shouldScheduleFollowUpListen: Boolean,
        val fallbackAction: VoiceLoopAction? = null
    )

    /**
     * Resolves the state transition when the user explicitly triggers Start Listening
     * (`ACTION_LISTEN_COMMAND`). Resumes a paused live session in place without scheduling
     * a duplicate `scheduleNextListen` loop alongside the immediate command listen.
     */
    fun resolveStartListeningAction(
        wasPaused: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): StartListeningTransition {
        synchronized(lock) {
            if (safetyBlockedProvider()) {
                paused = true
                currentState = LiveVoiceState.PAUSED
                return StartListeningTransition(
                    allowSingleCommand = false,
                    resumedLiveSession = false,
                    nextPaused = true,
                    shouldRequestAudioFocus = false,
                    shouldScheduleFollowUpListen = false,
                    fallbackAction = VoiceLoopAction.StopAndClear(
                        turnIdGen.incrementAndGet(),
                        clearBuffers = true,
                        reason = "Blocked by safety control"
                    )
                )
            }
            if (!sessionActive) {
                return StartListeningTransition(
                    allowSingleCommand = true,
                    resumedLiveSession = false,
                    nextPaused = false,
                    shouldRequestAudioFocus = false,
                    shouldScheduleFollowUpListen = false
                )
            }
            if (wasPaused || paused) {
                val action = onSetPaused(false, nowMs)
                if (action is VoiceLoopAction.StopAndClear) {
                    return StartListeningTransition(
                        allowSingleCommand = false,
                        resumedLiveSession = false,
                        nextPaused = true,
                        shouldRequestAudioFocus = false,
                        shouldScheduleFollowUpListen = false,
                        fallbackAction = action
                    )
                }
                return StartListeningTransition(
                    allowSingleCommand = !muted,
                    resumedLiveSession = true,
                    nextPaused = false,
                    shouldRequestAudioFocus = !muted,
                    shouldScheduleFollowUpListen = false,
                    fallbackAction = if (muted) action else null
                )
            }
            currentState = if (muted) LiveVoiceState.MUTED else LiveVoiceState.LISTENING
            return StartListeningTransition(
                allowSingleCommand = !muted,
                resumedLiveSession = false,
                nextPaused = false,
                shouldRequestAudioFocus = false,
                shouldScheduleFollowUpListen = false,
                fallbackAction = if (muted) {
                    VoiceLoopAction.EnterState(LiveVoiceState.MUTED, "Microphone muted")
                } else {
                    null
                }
            )
        }
    }

    /**
     * Synchronizes an external monotonic turn ID (such as `LiveVoiceStateStore.currentTurnId()`).
     */
    fun syncExternalTurnId(turnId: Long) {
        synchronized(lock) {
            while (true) {
                val cur = turnIdGen.get()
                if (turnId <= cur || turnIdGen.compareAndSet(cur, turnId)) break
            }
        }
    }

    private fun describeRetryReason(kind: VoiceTurnErrorKind): String = when (kind) {
        VoiceTurnErrorKind.SILENCE_OR_NO_MATCH -> "No speech heard — retrying..."
        VoiceTurnErrorKind.RECOGNIZER_BUSY -> "Speech recognizer busy — retrying..."
        VoiceTurnErrorKind.NETWORK_ERROR -> "Network issue — retrying..."
        VoiceTurnErrorKind.AUDIO_ERROR -> "Microphone busy — retrying..."
        VoiceTurnErrorKind.PERMISSION_FATAL -> "Microphone permission required."
        VoiceTurnErrorKind.UNKNOWN -> "Listening again..."
    }
}
