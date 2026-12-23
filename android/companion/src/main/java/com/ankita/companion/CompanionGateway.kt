package com.ankita.companion

import android.content.Context
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Explicit lifecycle state of the bound [GestureAccessibilityService].
 */
enum class CompanionConnectionState {
    DISCONNECTED,
    CONNECTED,
    INTERRUPTED
}

/**
 * Shared voice control intent contract consumed by both `:companion` safety gating
 * ([AutomationControlState]) and `:app` voice services.
 */
enum class VoiceControlIntent {
    NONE,
    STOP_SPEECH,
    PAUSE,
    RESUME,
    END_SESSION
}

/**
 * Fail-closed result contract returned across the `:app` <-> `:companion` boundary.
 */
sealed class CompanionActionResult {
    data class Executed(val message: String, val diagnostics: String? = null) : CompanionActionResult()
    data class BlockedBySafety(val reason: String) : CompanionActionResult()
    data class PermissionRequired(val permission: String, val reason: String) : CompanionActionResult()
    data class ServiceDisconnected(val reason: String) : CompanionActionResult()
    data class ServiceStale(val reason: String) : CompanionActionResult()
    data class HostUnavailable(val reason: String) : CompanionActionResult()
    data class InvalidInput(val reason: String) : CompanionActionResult()
    data class Rejected(val errorCode: AutomationErrorCode, val reason: String) : CompanionActionResult()

    val ok: Boolean
        get() = this is Executed

    fun messageOrReason(): String = when (this) {
        is Executed -> message
        is BlockedBySafety -> reason
        is PermissionRequired -> reason
        is ServiceDisconnected -> reason
        is ServiceStale -> reason
        is HostUnavailable -> reason
        is InvalidInput -> reason
        is Rejected -> reason
    }
}

/**
 * Immutable read-only status snapshot exposed by `:companion` to `:app`.
 */
data class CompanionStatusSnapshot(
    val accessibilityEnabledInSettings: Boolean,
    val serviceBound: Boolean,
    val connectionState: CompanionConnectionState,
    val screenSizePx: Pair<Int, Int>,
    val activePackageName: String?,
    val bridgeRunning: Boolean
)

/**
 * Epoch-fenced lifecycle registry for the framework-created [GestureAccessibilityService].
 *
 * Prevents callers from capturing or invoking stale/unbound service instances across
 * unbind, OEM kill/restart, or deferred confirmation approval flows.
 */
object AccessibilityServiceRegistry {

    private data class BoundSession(
        val epoch: Long,
        val serviceRef: WeakReference<GestureAccessibilityService>,
        val active: AtomicBoolean
    )

    private val epochCounter = AtomicLong(0L)
    private val activeSession = AtomicReference<BoundSession?>(null)
    private val connectionState = AtomicReference(CompanionConnectionState.DISCONNECTED)

    fun onServiceConnected(service: GestureAccessibilityService): Long {
        val prev = activeSession.getAndSet(null)
        prev?.active?.set(false)
        val epoch = epochCounter.incrementAndGet()
        val session = BoundSession(
            epoch = epoch,
            serviceRef = WeakReference(service),
            active = AtomicBoolean(true)
        )
        activeSession.set(session)
        connectionState.set(CompanionConnectionState.CONNECTED)
        return epoch
    }

    fun onServiceInterrupted() {
        val current = activeSession.get()
        if (current != null && current.active.get()) {
            connectionState.set(CompanionConnectionState.INTERRUPTED)
        }
    }

    fun onServiceDisconnected(service: GestureAccessibilityService) {
        val current = activeSession.get() ?: return
        val currentSvc = current.serviceRef.get()
        if (currentSvc === service || currentSvc == null) {
            current.active.set(false)
            activeSession.compareAndSet(current, null)
            connectionState.set(CompanionConnectionState.DISCONNECTED)
        }
    }

    fun currentConnectionState(): CompanionConnectionState =
        if (isBound()) connectionState.get() else CompanionConnectionState.DISCONNECTED

    fun isBound(): Boolean {
        val session = activeSession.get() ?: return false
        return session.active.get() && session.serviceRef.get() != null
    }

    fun currentEpoch(): Long = activeSession.get()?.takeIf { it.active.get() }?.epoch ?: -1L

    /**
     * Executes [block] against the live bound [GestureAccessibilityService] only if the
     * service is currently connected and active. Fails closed on disconnect or stale epoch.
     */
    fun withActiveService(
        disconnectedMessage: String = "Enable Accessibility first.",
        block: (service: GestureAccessibilityService, isStillCurrent: () -> Boolean) -> CompanionActionResult
    ): CompanionActionResult {
        val session = activeSession.get()
            ?: return CompanionActionResult.ServiceDisconnected(disconnectedMessage)
        if (!session.active.get()) {
            return CompanionActionResult.ServiceDisconnected(disconnectedMessage)
        }
        val service = session.serviceRef.get()
            ?: return CompanionActionResult.ServiceDisconnected(disconnectedMessage)
        val isStillCurrent = {
            activeSession.get() === session && session.active.get() && session.serviceRef.get() === service
        }
        if (!isStillCurrent()) {
            return CompanionActionResult.ServiceStale("Accessibility service disconnected before action started.")
        }
        return try {
            block(service, isStillCurrent)
        } catch (e: IllegalStateException) {
            CompanionActionResult.ServiceStale("Accessibility service became unavailable: ${e.message ?: "unbound"}")
        } catch (e: SecurityException) {
            CompanionActionResult.BlockedBySafety("Android blocked accessibility action: ${e.message ?: "security exception"}")
        }
    }
}

/**
 * Pure snapshot of the `:app` voice runtime surfaced to `:companion` without reverse imports.
 */
data class VoiceHostStateSnapshot(
    val state: String,
    val sessionActive: Boolean,
    val muted: Boolean,
    val paused: Boolean,
    val overlayVisible: Boolean,
    val overlayExpanded: Boolean,
    val overlayPermission: Boolean,
    val activeProvider: String,
    val statusDetail: String,
    val lastUserText: String,
    val lastAssistantText: String,
    val historyCount: Int,
    val errorMessage: String?
)

/**
 * Host lifecycle contract implemented by `:app` (`AnkitaApplication`) and registered
 * into [VoiceControlHostRegistry] so optional loopback requests never import `:app` services.
 */
interface VoiceControlHost {
    fun getVoiceStateSnapshot(context: Context): VoiceHostStateSnapshot?
    fun handleVoiceControl(context: Context, command: String, lang: String): ActionResult
    fun isVoiceServiceRunning(): Boolean = false
}

enum class VoiceControlHostLifecycleState {
    UNREGISTERED,
    ACTIVE,
    SHUTTING_DOWN
}

/**
 * Token-fenced registry managing `:app`'s [VoiceControlHost] lifecycle.
 * Always fails closed before registration, during shutdown, or when unavailable.
 */
object VoiceControlHostRegistry {

    private data class RegisteredHost(val token: Long, val host: VoiceControlHost)

    private val tokenCounter = AtomicLong(0L)
    private val lifecycleState = AtomicReference(VoiceControlHostLifecycleState.UNREGISTERED)
    private val activeHost = AtomicReference<RegisteredHost?>(null)

    fun register(host: VoiceControlHost): Long {
        val token = tokenCounter.incrementAndGet()
        activeHost.set(RegisteredHost(token = token, host = host))
        lifecycleState.set(VoiceControlHostLifecycleState.ACTIVE)
        return token
    }

    fun beginShutdown(token: Long): Boolean {
        val current = activeHost.get() ?: return false
        if (current.token != token) return false
        lifecycleState.set(VoiceControlHostLifecycleState.SHUTTING_DOWN)
        activeHost.compareAndSet(current, null)
        return true
    }

    fun unregister(token: Long): Boolean {
        val current = activeHost.get()
        if (current != null && current.token != token) return false
        activeHost.compareAndSet(current, null)
        lifecycleState.set(VoiceControlHostLifecycleState.UNREGISTERED)
        return true
    }

    fun currentState(): VoiceControlHostLifecycleState = lifecycleState.get()

    fun getSnapshotOrNull(context: Context): VoiceHostStateSnapshot? {
        if (lifecycleState.get() != VoiceControlHostLifecycleState.ACTIVE) return null
        val entry = activeHost.get() ?: return null
        return try {
            entry.host.getVoiceStateSnapshot(context.applicationContext)
        } catch (_: Exception) {
            null
        }
    }

    fun isVoiceServiceRunning(): Boolean {
        if (lifecycleState.get() != VoiceControlHostLifecycleState.ACTIVE) return false
        val entry = activeHost.get() ?: return false
        return try {
            entry.host.isVoiceServiceRunning()
        } catch (_: Exception) {
            false
        }
    }

    fun dispatchControl(context: Context, command: String, lang: String): ActionResult {
        return when (lifecycleState.get()) {
            VoiceControlHostLifecycleState.UNREGISTERED ->
                ActionResult(false, AutomationErrorCode.BRIDGE_DISCONNECTED, "Voice host is not registered.")
            VoiceControlHostLifecycleState.SHUTTING_DOWN ->
                ActionResult(false, AutomationErrorCode.BRIDGE_DISCONNECTED, "Voice host is shutting down.")
            VoiceControlHostLifecycleState.ACTIVE -> {
                val entry = activeHost.get()
                    ?: return ActionResult(false, AutomationErrorCode.BRIDGE_DISCONNECTED, "Voice host is unavailable.")
                try {
                    entry.host.handleVoiceControl(context.applicationContext, command, lang)
                } catch (e: Exception) {
                    ActionResult(
                        false,
                        AutomationErrorCode.BRIDGE_DISCONNECTED,
                        "Voice host error: ${e.message ?: "unavailable"}"
                    )
                }
            }
        }
    }
}

/**
 * Typed in-process API boundary exposed by `:companion` to the `:app` host.
 */
interface CompanionDeviceGateway {
    fun getStatusSnapshot(context: Context): CompanionStatusSnapshot
    fun executeSafeCommand(context: Context, rawCommand: String, source: String = "voice"): CompanionActionResult
    fun requestLockScreenConfirmation(source: String = "voice"): CompanionActionResult
    fun readTelemetry(): JSONObject?
    fun runIfBound(actionLabel: String, block: (GestureAccessibilityService) -> Unit): CompanionActionResult
}

object DefaultCompanionDeviceGateway : CompanionDeviceGateway {

    override fun getStatusSnapshot(context: Context): CompanionStatusSnapshot = CompanionStatusSnapshot(
        accessibilityEnabledInSettings = AccessibilityStatusHelper.isServiceEnabled(context),
        serviceBound = AccessibilityServiceRegistry.isBound(),
        connectionState = AccessibilityServiceRegistry.currentConnectionState(),
        screenSizePx = GestureAccessibilityService.screenSizePx.value,
        activePackageName = GestureAccessibilityService.activePackageName.value,
        bridgeRunning = LocalBridgeServer.isRunning()
    )

    override fun executeSafeCommand(
        context: Context,
        rawCommand: String,
        source: String
    ): CompanionActionResult {
        val gate = AutomationControlState.checkExecutionAllowed("device_command")
        if (!gate.ok) {
            return CompanionActionResult.BlockedBySafety(gate.message)
        }
        val (ok, message) = AndroidActionManager.executeSafeDeviceCommand(
            context = context,
            rawCommand = rawCommand,
            source = source
        )
        return if (ok) {
            CompanionActionResult.Executed(message)
        } else {
            if (!AccessibilityServiceRegistry.isBound() && message.contains("Accessibility", ignoreCase = true)) {
                CompanionActionResult.ServiceDisconnected(message)
            } else {
                CompanionActionResult.Rejected(AutomationErrorCode.ACTION_REJECTED, message)
            }
        }
    }

    override fun requestLockScreenConfirmation(source: String): CompanionActionResult {
        val (ok, message) = AndroidActionManager.requestLockScreenConfirmation(source)
        return if (ok) {
            CompanionActionResult.Executed(message)
        } else {
            if (!AccessibilityServiceRegistry.isBound()) {
                CompanionActionResult.ServiceDisconnected(message)
            } else {
                CompanionActionResult.BlockedBySafety(message)
            }
        }
    }

    override fun readTelemetry(): JSONObject? {
        var snapshot: JSONObject? = null
        val res = AccessibilityServiceRegistry.withActiveService { service, _ ->
            snapshot = service.getDeviceTelemetry()
            CompanionActionResult.Executed("ok")
        }
        return if (res.ok) snapshot else null
    }

    override fun runIfBound(
        actionLabel: String,
        block: (GestureAccessibilityService) -> Unit
    ): CompanionActionResult {
        val gate = AutomationControlState.checkExecutionAllowed(actionLabel)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            return CompanionActionResult.BlockedBySafety(gate.message)
        }
        return AccessibilityServiceRegistry.withActiveService(
            disconnectedMessage = "Cannot run $actionLabel: Accessibility Service is not connected."
        ) { service, isStillCurrent ->
            if (!isStillCurrent()) {
                return@withActiveService CompanionActionResult.ServiceStale(
                    "Accessibility Service disconnected before $actionLabel ran."
                )
            }
            block(service)
            CompanionActionResult.Executed(actionLabel)
        }
    }
}
