package com.ankita.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class AutomationControlSnapshot(
    val paused: Boolean = false,
    val emergencyStopped: Boolean = false,
    val reason: String = "Active",
    val updatedAtMs: Long = 0L
) {
    val isExecutionBlocked: Boolean
        get() = paused || emergencyStopped
}

/**
 * Outcome returned when Emergency Stop transitions state.
 * [activeExecutionsAtStop] reports how many actions had already crossed the admission
 * boundary before Emergency Stop won the lock (already-running external Android
 * intents/actions cannot always be undone).
 */
data class EmergencyStopOutcome(
    val stopEpoch: Long,
    val activeExecutionsAtStop: Int
)

/**
 * Admission token issued under [AutomationControlState]'s state lock.
 *
 * Linearization guarantee:
 * - Either [AutomationControlState.triggerEmergencyStop] acquires the lock first,
 *   in which case [allowed] is `false` and the callback MUST NOT be invoked; OR
 * - [AutomationControlState.tryBeginExecution] acquires the lock first, in which
 *   case the action is legitimately admitted into execution before Emergency Stop
 *   activates, and [close] decrements the in-flight counter without deadlocking.
 */
class ExecutionPermit internal constructor(
    val allowed: Boolean,
    val gateResult: ActionResult,
    val admittedAtStopEpoch: Long,
    private val releaseFn: (() -> Unit)?
) : AutoCloseable {
    private val released = AtomicBoolean(false)

    override fun close() {
        if (released.compareAndSet(false, true)) {
            releaseFn?.invoke()
        }
    }
}

/**
 * Thread-safe global control gate shared across MainActivity, LocalBridgeServer,
 * CompanionBridgeClient, WakeWordService, AndroidActionManager, and ActionConfirmationManager.
 *
 * Lock ordering rule:
 * - Callers holding [ActionConfirmationManager]'s queue lock may acquire this object's
 *   lock via [tryBeginExecution]. This object NEVER calls back into any other manager
 *   or invokes external callbacks while holding [lock], preventing deadlocks.
 */
object AutomationControlState {
    private val lock = Any()
    private val inFlightExecutions = AtomicInteger(0)
    private var emergencyStopEpoch: Long = 0L
    private val _state = MutableStateFlow(AutomationControlSnapshot())
    val state: StateFlow<AutomationControlSnapshot> = _state.asStateFlow()

    fun isPaused(): Boolean = _state.value.paused
    fun isEmergencyStopped(): Boolean = _state.value.emergencyStopped
    fun isExecutionBlocked(): Boolean = _state.value.isExecutionBlocked
    fun activeExecutions(): Int = inFlightExecutions.get()
    fun currentStopEpoch(): Long = synchronized(lock) { emergencyStopEpoch }

    /**
     * Checks whether a new automation/device action is allowed to run right now.
     * Status, diagnostics, and permission endpoints MUST bypass this gate.
     */
    fun checkExecutionAllowed(actionName: String = "action"): ActionResult {
        return evaluateSnapshot(_state.value, actionName)
    }

    private fun evaluateSnapshot(snap: AutomationControlSnapshot, actionName: String): ActionResult {
        if (snap.emergencyStopped) {
            return ActionResult(
                ok = false,
                errorCode = AutomationErrorCode.SECURITY_BLOCKED,
                message = "Blocked by Emergency Stop. Tap Resume in Security Center to re-enable.",
                diagnostics = "action=$actionName, state=emergency_stopped"
            )
        }
        if (snap.paused) {
            return ActionResult(
                ok = false,
                errorCode = AutomationErrorCode.SECURITY_BLOCKED,
                message = "All automation is paused by user.",
                diagnostics = "action=$actionName, state=paused"
            )
        }
        return ActionResult(ok = true, errorCode = AutomationErrorCode.NONE, message = "Allowed")
    }

    /**
     * Atomically checks the safety gate under [lock] and reserves an in-flight execution
     * slot before returning. This defines the exact serialization boundary with
     * [triggerEmergencyStop]: once Emergency Stop acquires [lock], no new permit can be
     * issued until [clearEmergencyStop] is explicitly called.
     */
    fun tryBeginExecution(actionName: String = "action"): ExecutionPermit {
        synchronized(lock) {
            val gate = evaluateSnapshot(_state.value, actionName)
            if (!gate.ok) {
                return ExecutionPermit(
                    allowed = false,
                    gateResult = gate,
                    admittedAtStopEpoch = emergencyStopEpoch,
                    releaseFn = null
                )
            }
            inFlightExecutions.incrementAndGet()
            val epoch = emergencyStopEpoch
            return ExecutionPermit(
                allowed = true,
                gateResult = gate,
                admittedAtStopEpoch = epoch,
                releaseFn = { inFlightExecutions.decrementAndGet() }
            )
        }
    }

    /**
     * Safe stop/cleanup/pause voice intents remain allowed even when automation is paused or stopped;
     * resume, device commands, and AI automation turns are blocked.
     */
    fun isVoiceIntentAllowedWhenBlocked(intent: VoiceControlIntent): Boolean = when (intent) {
        VoiceControlIntent.END_SESSION,
        VoiceControlIntent.STOP_SPEECH,
        VoiceControlIntent.PAUSE -> true
        VoiceControlIntent.RESUME,
        VoiceControlIntent.NONE -> false
    }

    fun setPaused(paused: Boolean, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val current = _state.value
            if (current.emergencyStopped && !paused) {
                // Unpausing alone must NOT clear an active Emergency Stop.
                _state.value = current.copy(paused = false, updatedAtMs = nowMs)
                return
            }
            _state.value = current.copy(
                paused = paused,
                reason = when {
                    current.emergencyStopped -> "Emergency Stop active"
                    paused -> "Paused by user"
                    else -> "Active"
                },
                updatedAtMs = nowMs
            )
        }
    }

    fun triggerEmergencyStop(
        reason: String = "Emergency Stop activated by user",
        nowMs: Long = System.currentTimeMillis()
    ): EmergencyStopOutcome {
        synchronized(lock) {
            emergencyStopEpoch++
            _state.value = AutomationControlSnapshot(
                paused = true,
                emergencyStopped = true,
                reason = reason.take(120),
                updatedAtMs = nowMs
            )
            return EmergencyStopOutcome(
                stopEpoch = emergencyStopEpoch,
                activeExecutionsAtStop = inFlightExecutions.get()
            )
        }
    }

    /**
     * Explicit user action required to resume after Emergency Stop.
     */
    fun clearEmergencyStop(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            _state.value = AutomationControlSnapshot(
                paused = false,
                emergencyStopped = false,
                reason = "Resumed by user",
                updatedAtMs = nowMs
            )
        }
    }

    /**
     * Reset helper for tests or full local revoke.
     */
    fun resetForRevoke(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            _state.value = AutomationControlSnapshot(
                paused = false,
                emergencyStopped = false,
                reason = "Connection revoked",
                updatedAtMs = nowMs
            )
        }
    }
}
