package com.ankita.companion

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankita.companion.ui.AnkitaApiClientHolder
import com.ankita.companion.ui.AnkitaChatControllerHolder
import com.ankita.companion.ui.AnkitaChatScreen
import com.ankita.companion.ui.AnkitaColors
import com.ankita.companion.ui.AnkitaDestination
import com.ankita.companion.ui.AnkitaHealthStatePolicy
import com.ankita.companion.ui.AnkitaLayoutPolicy
import com.ankita.companion.ui.AnkitaNavigationState
import com.ankita.companion.ui.AnkitaOrb
import com.ankita.companion.ui.AnkitaOrbState
import com.ankita.companion.ui.AnkitaShellStatus
import com.ankita.companion.ui.AnkitaTheme
import com.ankita.companion.ui.BackendHealthUiState
import com.ankita.companion.ui.ControlSection
import com.ankita.companion.ui.RevokeExecutionOutcome
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AmoledBg = AnkitaColors.Background
private val SurfaceCard = AnkitaColors.Card
private val SurfaceSubtle = AnkitaColors.SurfaceSubtle
private val BorderHairline = AnkitaColors.BorderHairline
private val CyanAccent = AnkitaColors.Cyan
private val PurpleAccent = AnkitaColors.Purple
private val TextPrimary = AnkitaColors.TextPrimary
private val TextSecondary = AnkitaColors.TextSecondary
private val SuccessGreen = AnkitaColors.Green
private val WarnAmber = AnkitaColors.Amber

/**
 * Process-scoped holder so Activity recreation/rotation on tablets never cancels
 * an active bridge polling loop or spawns duplicate concurrent pollers.
 * Holds zero Activity Context references.
 */
private object BridgeClientHolder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val client = CompanionBridgeClient(scope)
}

private enum class RevokePhase {
    IDLE,
    IN_PROGRESS,
    COMPLETED,
    FAILED
}

private data class RevokeUiSnapshot(
    val phase: RevokePhase = RevokePhase.IDLE,
    val revision: Long = 0L,
    val credsCleared: Boolean = false,
    val chatCleared: Boolean = false,
    val message: String? = null
)

/**
 * Process-scoped coordinator so asynchronous Revoke Phase 2 survives Activity recreation,
 * tablet rotation, and split-screen resizing (cannot guarantee completion after OS process kill).
 *
 * Reuses [AnkitaChatControllerHolder]'s single authoritative shared revoke gate and holds
 * zero Activity Context references.
 */
private object RevokeCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inFlight = AtomicBoolean(false)
    private val _state = MutableStateFlow(RevokeUiSnapshot())
    val state: StateFlow<RevokeUiSnapshot> = _state.asStateFlow()

    private fun redactOrFallback(raw: String?, fallback: String): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallback
        return AnkitaApiPolicy.redactErrorMessage(trimmed).ifBlank { fallback }
    }

    /**
     * Executes synchronous Phase 1 cleanup on Main and launches fail-closed Phase 2 cleanup
     * on the process-scoped coroutine. Returns `false` if a revoke is already in flight.
     */
    fun launchRevoke(context: Context, onPhase1Main: () -> Unit): Boolean {
        if (!inFlight.compareAndSet(false, true)) {
            GestureAccessibilityService.emitLog("⚠ Data reset is already in progress")
            return false
        }

        val appContext = context.applicationContext
        val nextRev = _state.value.revision + 1L
        _state.value = RevokeUiSnapshot(
            phase = RevokePhase.IN_PROGRESS,
            revision = nextRev,
            credsCleared = false,
            chatCleared = false,
            message = "Revoking credentials and clearing local data..."
        )

        // Phase 1 (Main, synchronous, non-blocking): immediately close the shared fail-closed
        // revoke gate and clear active sessions/buffers/logs before launching Phase 2.
        onPhase1Main()

        scope.launch {
            try {
                // Step 1: Revoke & clear pairing credentials off-main. Guarded so an unexpected
                // exception never skips the required encrypted chat-history clearing attempt.
                var credsExceptionMsg: String? = null
                val revokeResult = try {
                    withContext(Dispatchers.IO) {
                        SecureDeviceStore.revokeAndClear(appContext)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    credsExceptionMsg = redactOrFallback(t.message, "unexpected credential store error")
                    null
                }
                val credsCleared = revokeResult?.ok == true

                // Step 2: Drain in-flight chat writes and clear persistent encrypted history under
                // the single authoritative shared revoke gate in AnkitaChatControllerHolder.
                val chatOutcome = try {
                    AnkitaChatControllerHolder.executeRevoke {
                        ChatHistoryStore.clearAll(appContext)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    RevokeExecutionOutcome.Failed<Boolean>(
                        error = t,
                        gateState = AnkitaChatControllerHolder.revokeGateState()
                    )
                }

                if (chatOutcome is RevokeExecutionOutcome.Superseded) {
                    val msg = "Data reset was superseded — retry required to confirm completion."
                    _state.value = RevokeUiSnapshot(
                        phase = RevokePhase.FAILED,
                        revision = nextRev,
                        credsCleared = credsCleared,
                        chatCleared = false,
                        message = msg
                    )
                    GestureAccessibilityService.emitLog("⚠ [PARTIAL_REVOKE] $msg")
                    return@launch
                }

                val chatCleared = chatOutcome is RevokeExecutionOutcome.Completed &&
                    chatOutcome.historyCleared &&
                    chatOutcome.gateReopened

                if (credsCleared && chatCleared) {
                    _state.value = RevokeUiSnapshot(
                        phase = RevokePhase.COMPLETED,
                        revision = nextRev,
                        credsCleared = true,
                        chatCleared = true,
                        message = "Connection revoked and local data cleared"
                    )
                    GestureAccessibilityService.emitLog("⚠ Connection revoked and local data cleared")
                } else {
                    val failures = buildList {
                        if (!credsCleared) {
                            val detail = credsExceptionMsg ?: redactOrFallback(
                                revokeResult?.errorMessage,
                                "unexpected credential store error"
                            )
                            add("Credential revoke failed ($detail)")
                        }
                        if (!chatCleared) {
                            val chatDetail = when (chatOutcome) {
                                is RevokeExecutionOutcome.Failed -> redactOrFallback(
                                    chatOutcome.error.message,
                                    "unexpected chat store error"
                                )
                                else -> "chat history could not be cleared"
                            }
                            add("Chat history reset failed ($chatDetail)")
                        }
                    }
                    val message = "${failures.joinToString("; ")} — retry required."
                    _state.value = RevokeUiSnapshot(
                        phase = RevokePhase.FAILED,
                        revision = nextRev,
                        credsCleared = credsCleared,
                        chatCleared = chatCleared,
                        message = message
                    )
                    GestureAccessibilityService.emitLog("⚠ [PARTIAL_REVOKE] $message")
                }
            } finally {
                inFlight.set(false)
            }
        }
        return true
    }

    /**
     * Marks a completed revoke snapshot as applied so rotating after subsequent re-pairing
     * never overwrites newly saved in-memory credentials. Failed snapshots remain sticky
     * until a subsequent revoke attempt replaces them.
     */
    fun acknowledgeCompleted(revision: Long) {
        val current = _state.value
        if (current.revision == revision && current.phase == RevokePhase.COMPLETED) {
            _state.value = RevokeUiSnapshot(revision = current.revision)
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AnkitaTheme {
                GestureCompanionScreen()
            }
        }
    }

    // Process-scoped clients (AnkitaApiClientHolder / VoiceControlHost) are owned by AnkitaApplication.
}

@Composable
private fun GestureCompanionScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var isSettingEnabled by remember {
        mutableStateOf(AccessibilityStatusHelper.isServiceEnabled(context))
    }
    val isConnected by GestureAccessibilityService.isConnected.collectAsState()
    val screenSize by GestureAccessibilityService.screenSizePx.collectAsState()
    val wakeRunning by WakeWordService.isRunning.collectAsState()
    val wakeEngineState by WakeWordService.engineState.collectAsState()
    val wakeModelInstalled by WakeWordService.modelInstalled.collectAsState()
    val wakeStatus by WakeWordService.status.collectAsState()
    val wakeLastHeard by WakeWordService.lastHeard.collectAsState()
    val wakeLastReply by WakeWordService.lastReply.collectAsState()
    val wakeDiagnostics by WakeWordService.diagnostics.collectAsState()
    val liveVoice by LiveVoiceStateStore.snapshot.collectAsState()
    val pendingConfirmations by ActionConfirmationManager.pending.collectAsState()
    val automationHistory by AutomationHistoryManager.records.collectAsState()
    var permSnapshot by remember { mutableStateOf(PermissionManager.snapshot(context)) }
    var voiceSettings by remember { mutableStateOf(VoicePreferences.load(context)) }
    var showVoiceSettings by remember { mutableStateOf(false) }
    var voiceSettingsFeedback by remember { mutableStateOf<String?>(null) }
    var historyFeedback by remember { mutableStateOf<String?>(null) }
    var pendingPttAction by remember { mutableStateOf(false) }
    var pendingLiveOverlayAction by remember { mutableStateOf(false) }

    val wakePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permSnapshot = PermissionManager.snapshot(context)
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            PermissionManager.hasRecordAudio(context)
        if (micGranted) {
            val pendingAction = when {
                pendingLiveOverlayAction -> "voice_start"
                pendingPttAction -> "listen_command"
                else -> "wake_standby"
            }
            val gate = AutomationControlState.checkExecutionAllowed(pendingAction)
            val wasLive = pendingLiveOverlayAction
            val wasPtt = pendingPttAction
            pendingLiveOverlayAction = false
            pendingPttAction = false
            if (!gate.ok) {
                GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            } else if (wasLive) {
                WakeWordService.startLiveSession(context, voiceSettings.recognitionLanguage.bcp47Tag)
            } else if (wasPtt) {
                WakeWordService.listenSingleCommand(context, voiceSettings.recognitionLanguage.bcp47Tag)
            } else {
                WakeWordService.start(context)
            }
        } else {
            pendingPttAction = false
            pendingLiveOverlayAction = false
        }
    }
    val activePackage by GestureAccessibilityService.activePackageName.collectAsState()
    val logs by GestureAccessibilityService.gestureLogs.collectAsState()

    // Delay switch so users can switch apps or move away before a test gesture fires
    var delayBeforeRun by remember { mutableStateOf(false) }
    var countdownText by remember { mutableStateOf<String?>(null) }

    // Default coordinate inputs centered to the real device screen
    var tapX by remember(screenSize) { mutableStateOf((screenSize.first / 2).toString()) }
    var tapY by remember(screenSize) { mutableStateOf((screenSize.second / 2).toString()) }

    var startX by remember(screenSize) { mutableStateOf((screenSize.first / 2).toString()) }
    var startY by remember(screenSize) { mutableStateOf((screenSize.second * 0.72f).toInt().toString()) }
    var endX by remember(screenSize) { mutableStateOf((screenSize.first / 2).toString()) }
    var endY by remember(screenSize) { mutableStateOf((screenSize.second * 0.28f).toInt().toString()) }
    var durationMs by remember { mutableStateOf("350") }

    var testPadTaps by remember { mutableIntStateOf(0) }

    // Secure Keystore-backed credentials (migrates existing ankita_companion_prefs automatically)
    var storedCreds by remember(context) { mutableStateOf(SecureDeviceStore.load(context)) }
    val controlState by AutomationControlState.state.collectAsState()
    var deviceHealth by remember(context) { mutableStateOf(DeviceHealthProvider.readSnapshot(context)) }

    val apiClient = remember(context) { AnkitaApiClientHolder.get(context) }
    val chatController = remember(context) { AnkitaChatControllerHolder.get(context) }
    val chatUiState by chatController.uiState.collectAsStateWithLifecycle()
    val chatPersistenceNotice by chatController.persistenceNotice.collectAsStateWithLifecycle()
    val revokeSnapshot by RevokeCoordinator.state.collectAsStateWithLifecycle()
    var navState by remember { mutableStateOf(AnkitaNavigationState()) }
    var savedSessionCount by remember { mutableIntStateOf(0) }
    var remoteBridgeFeedback by remember { mutableStateOf<String?>(null) }

    val bridgeClient = remember { BridgeClientHolder.client }
    val bridgeRunning by bridgeClient.isRunning.collectAsState()
    val bridgeConnState by bridgeClient.connectionState.collectAsState()
    val bridgeStatus by bridgeClient.statusText.collectAsState()
    val bridgeDiagnostics by bridgeClient.diagnostics.collectAsState()
    var bridgeUrl by remember {
        mutableStateOf(storedCreds.bridgeUrl.ifBlank { "https://" })
    }
    var bridgePairCode by remember { mutableStateOf(storedCreds.pairCode) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingNotice by remember { mutableStateOf<String?>(null) }
    var remoteBridgeEnabled by remember(context) { mutableStateOf(RemoteBridgeSettings.isEnabled(context)) }
    var quickActionText by remember { mutableStateOf("") }
    var isResumed by remember { mutableStateOf(true) }
    var localBridgeRunning by remember { mutableStateOf(LocalBridgeServer.isRunning()) }
    var localBrowserConnected by remember { mutableStateOf(LocalBridgeServer.isBrowserConnected()) }
    val activity = context as? ComponentActivity

    var shellStatus by remember {
        mutableStateOf(
            AnkitaShellStatus(
                remoteBridgeEnabled = remoteBridgeEnabled,
                savedSessionCount = savedSessionCount,
                healthState = BackendHealthUiState.NOT_CONFIGURED
            )
        )
    }

    LaunchedEffect(remoteBridgeEnabled, savedSessionCount) {
        shellStatus = shellStatus.copy(
            remoteBridgeEnabled = remoteBridgeEnabled,
            savedSessionCount = savedSessionCount
        )
    }

    // Resolve backend URL and run live GET /api/health probe strictly off the main thread.
    LaunchedEffect(isResumed, storedCreds.bridgeUrl, controlState.emergencyStopped) {
        if (!isResumed) return@LaunchedEffect
        val resolvedBaseUrl = withContext(Dispatchers.IO) {
            apiClient.resolveBaseUrl()
        }
        if (resolvedBaseUrl.isNullOrBlank()) {
            shellStatus = AnkitaHealthStatePolicy.applyHealthToShell(
                current = shellStatus,
                configuredBaseUrl = null,
                checking = false,
                health = null
            )
            return@LaunchedEffect
        }
        if (controlState.emergencyStopped) {
            // Respect Emergency Stop: avoid outbound health probes while halted.
            shellStatus = AnkitaHealthStatePolicy.applyHealthToShell(
                current = shellStatus,
                configuredBaseUrl = resolvedBaseUrl,
                checking = false,
                health = null
            )
            return@LaunchedEffect
        }
        shellStatus = AnkitaHealthStatePolicy.applyHealthToShell(
            current = shellStatus,
            configuredBaseUrl = resolvedBaseUrl,
            checking = true,
            health = null
        )
        val health = withContext(Dispatchers.IO) {
            try {
                apiClient.fetchHealth()
            } catch (_: Exception) {
                null
            }
        }
        shellStatus = AnkitaHealthStatePolicy.applyHealthToShell(
            current = shellStatus,
            configuredBaseUrl = resolvedBaseUrl,
            checking = false,
            health = health
        )
    }

    LaunchedEffect(shellStatus.healthState, chatController) {
        chatController.refreshHealthState(shellStatus.healthState)
    }

    LaunchedEffect(chatUiState.sessions.size, chatUiState.historyLoaded) {
        if (chatUiState.historyLoaded) {
            savedSessionCount = chatUiState.sessions.size
        }
    }

    LaunchedEffect(navState.selectedDestination, navState.selectedControlSection) {
        scrollState.scrollTo(0)
    }

    LaunchedEffect(isResumed, storedCreds.deviceId, chatController) {
        if (isResumed) {
            chatController.loadHistory()
        }
    }

    LaunchedEffect(revokeSnapshot.revision, revokeSnapshot.phase) {
        when (revokeSnapshot.phase) {
            RevokePhase.IDLE -> Unit
            RevokePhase.IN_PROGRESS -> {
                pairingNotice = revokeSnapshot.message
                pairingError = null
            }
            RevokePhase.COMPLETED -> {
                savedSessionCount = 0
                storedCreds = PairingCredentialUtils.emptyRevokedState(SecureDeviceStore.getEncryptionStatus())
                pairingError = null
                pairingNotice = null
                bridgeUrl = "https://"
                bridgePairCode = ""
                deviceHealth = DeviceHealthProvider.readSnapshot(context)
                RevokeCoordinator.acknowledgeCompleted(revokeSnapshot.revision)
            }
            RevokePhase.FAILED -> {
                val safeMessage = revokeSnapshot.message ?: "Partial revoke failure — retry required."
                if (revokeSnapshot.chatCleared) {
                    savedSessionCount = 0
                }
                if (revokeSnapshot.credsCleared) {
                    // Credentials are already wiped on disk: never leave stale credentials in memory/UI.
                    storedCreds = PairingCredentialUtils.emptyRevokedState(safeMessage)
                    bridgeUrl = "https://"
                    bridgePairCode = ""
                } else {
                    storedCreds = storedCreds.copy(
                        encryptedAtRest = false,
                        encryptionStatus = safeMessage
                    )
                }
                pairingNotice = null
                pairingError = safeMessage
                deviceHealth = DeviceHealthProvider.readSnapshot(context)
            }
        }
    }

    DisposableEffect(bridgeClient, activity) {
        onDispose {
            // Preserve the bridge across screen rotation / split-screen resizing on tablets.
            if (activity != null && activity.isFinishing && !activity.isChangingConfigurations) {
                bridgeClient.stop()
            }
        }
    }

    LaunchedEffect(isResumed) {
        while (isResumed) {
            localBridgeRunning = LocalBridgeServer.isRunning()
            localBrowserConnected = LocalBridgeServer.isBrowserConnected()
            delay(2_000L)
        }
    }

    // Refresh service, permission & device health state every time user returns from Android Settings
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isResumed = true
                    isSettingEnabled = AccessibilityStatusHelper.isServiceEnabled(context)
                    permSnapshot = PermissionManager.snapshot(context)
                    voiceSettings = VoicePreferences.load(context)
                    deviceHealth = DeviceHealthProvider.readSnapshot(context)
                    localBridgeRunning = LocalBridgeServer.isRunning()
                    localBrowserConnected = LocalBridgeServer.isBrowserConnected()
                    ActionConfirmationManager.pruneExpired()
                    remoteBridgeEnabled = RemoteBridgeSettings.isEnabled(context)
                    if (remoteBridgeEnabled) {
                        bridgeClient.ensureConnectedIfConfigured()
                    } else {
                        bridgeClient.stop(silent = true)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isResumed = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun togglePauseAll(paused: Boolean) {
        AutomationControlState.setPaused(paused)
        if (paused) {
            WakeWordService.forcePauseForPauseAll(context)
        }
        GestureAccessibilityService.emitLog(
            if (paused) "⚠ All automation paused by user (AI chat remains available)"
            else "✓ Automation resumed by user"
        )
        AutomationHistoryManager.record(
            action = if (paused) "pause_all" else "resume_all",
            source = "user",
            summary = if (paused) "Paused all automation" else "Resumed automation",
            status = AutomationStatus.EXECUTED
        )
    }

    fun resumeFromEmergencyStop() {
        AutomationControlState.clearEmergencyStop()
        GestureAccessibilityService.emitLog("✓ Emergency Stop cleared by user")
        AutomationHistoryManager.record(
            action = "emergency_resume",
            source = "user",
            summary = "Explicitly resumed after Emergency Stop",
            status = AutomationStatus.EXECUTED
        )
    }

    fun triggerEmergencyStopAll() {
        AutomationControlState.triggerEmergencyStop("Emergency Stop activated by user")
        AnkitaChatControllerHolder.cancelForEmergencyStop()
        WakeWordService.forceStopForEmergencyStop(context)
        bridgeClient.stop(silent = false)
        val cancelled = ActionConfirmationManager.cancelAll("Cancelled by Emergency Stop")
        GestureAccessibilityService.emitLog(
            "⚠ [SECURITY_BLOCKED] Emergency Stop active — API requests, voice & bridge halted" +
                if (cancelled > 0) " ($cancelled confirmation(s) cancelled)" else ""
        )
        AutomationHistoryManager.record(
            action = "emergency_stop",
            source = "user",
            summary = "Emergency Stop activated — all automation and active requests halted",
            status = AutomationStatus.BLOCKED_SECURITY
        )
        deviceHealth = DeviceHealthProvider.readSnapshot(context)
    }

    fun revokeAndClearAll() {
        RevokeCoordinator.launchRevoke(context) {
            // Phase 1 (Main, synchronous, non-blocking): immediately close shared fail-closed
            // revoke gate and cancel active sessions/buffers/logs before async IO clearing starts.
            AnkitaApiClientHolder.clearAdminSession()
            AnkitaChatControllerHolder.resetForRevoke()
            WakeWordService.clearVoiceBuffersForRevoke(context)
            bridgeClient.revoke()
            ActionConfirmationManager.cancelAll("Cancelled on connection revoke")
            AutomationHistoryManager.clear()
            GestureAccessibilityService.clearLogs()
            AutomationControlState.resetForRevoke()
        }
    }

    fun runDeviceControl(actionLabel: String, block: (GestureAccessibilityService) -> Unit) {
        val result = DefaultCompanionDeviceGateway.runIfBound(actionLabel, block)
        if (!result.ok && result is CompanionActionResult.ServiceDisconnected) {
            GestureAccessibilityService.emitLog("✕ ${result.reason}")
        }
    }

    fun runWithOptionalDelay(actionLabel: String, block: (GestureAccessibilityService) -> Unit) {
        val gate = AutomationControlState.checkExecutionAllowed(actionLabel)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            return
        }
        if (!isConnected || !AccessibilityServiceRegistry.isBound()) {
            GestureAccessibilityService.emitLog(
                "✕ Cannot run $actionLabel: Accessibility Service is not connected."
            )
            return
        }
        if (!delayBeforeRun) {
            runDeviceControl(actionLabel, block)
            return
        }
        scope.launch {
            for (sec in 2 downTo 1) {
                if (AutomationControlState.isExecutionBlocked()) {
                    countdownText = null
                    GestureAccessibilityService.emitLog("⚠ $actionLabel cancelled (paused/stopped)")
                    return@launch
                }
                countdownText = "Running $actionLabel in ${sec}s..."
                delay(1000L)
            }
            countdownText = null
            if (!AutomationControlState.isExecutionBlocked()) {
                runDeviceControl(actionLabel, block)
            }
        }
    }

    val automationEnabled = isSettingEnabled && isConnected && !controlState.isExecutionBlocked

    val serviceActive = isSettingEnabled && isConnected
    val configuredServerHost = remember(storedCreds.bridgeUrl) {
        if (AnkitaApiPolicy.normalizeAndValidateHttpsBaseUrl(storedCreds.bridgeUrl) != null) {
            PairingCredentialUtils.extractHost(storedCreds.bridgeUrl)
        } else {
            null
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTabletWide = AnkitaLayoutPolicy.isTabletWide(maxWidth.value)

        Scaffold(
            containerColor = AmoledBg,
            bottomBar = {
                if (!isTabletWide) {
                    AnkitaCompactBottomBar(
                        selectedDestination = navState.selectedDestination,
                        onSelect = { navState = navState.navigateTo(it) }
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isTabletWide) {
                    AnkitaTabletNavigationRail(
                        selectedDestination = navState.selectedDestination,
                        onSelect = { navState = navState.navigateTo(it) }
                    )
                    VerticalDivider(color = BorderHairline)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                ) {
                    AnkitaGlobalHeaderBar(
                        isTabletWide = isTabletWide,
                        navState = navState,
                        appVersion = deviceHealth.appVersion,
                        controlState = controlState,
                        onTogglePause = { togglePauseAll(!controlState.paused) },
                        onEmergencyStop = { triggerEmergencyStopAll() },
                        onResumeFromEmergencyStop = { resumeFromEmergencyStop() },
                        onSelectControlSection = { section ->
                            navState = navState.navigateToControl(section)
                        }
                    )
                    HorizontalDivider(color = AnkitaColors.Teal.copy(alpha = 0.55f))

                    // Visible Microphone / Capture / Safety Banner across all destinations
                    val showLiveBanner = controlState.emergencyStopped ||
                        controlState.paused ||
                        (liveVoice.sessionActive && !liveVoice.muted && !liveVoice.paused) ||
                        wakeRunning ||
                        liveVoice.overlayVisible
                    val showPendingBanner = pendingConfirmations.isNotEmpty() &&
                        !(navState.selectedDestination == AnkitaDestination.CONTROL &&
                            navState.selectedControlSection == ControlSection.COMPANION)
                    if (showLiveBanner || showPendingBanner) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = if (isTabletWide) 24.dp else 16.dp,
                                    vertical = 8.dp
                                ),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LiveActivityIndicatorBanner(
                                controlState = controlState,
                                liveVoice = liveVoice,
                                wakeRunning = wakeRunning
                            )

                            // Surface pending confirmations anywhere so safety approvals are never missed
                            if (showPendingBanner) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                                    border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.7f)),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${pendingConfirmations.size} action confirmation(s) pending",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = WarnAmber,
                                            modifier = Modifier.weight(1f)
                                        )
                                        OutlinedButton(
                                            onClick = { navState = navState.navigateToControl(ControlSection.COMPANION) },
                                            border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.7f)),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text("Review", color = WarnAmber, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (navState.selectedDestination == AnkitaDestination.CHAT) {
                        // Dedicated bounded viewport so LazyColumn + pinned composer avoid verticalScroll nesting.
                        AnkitaChatScreen(
                            state = chatUiState,
                            persistenceNotice = chatPersistenceNotice,
                            controlState = controlState,
                            defaultProviderName = shellStatus.activeProviderName,
                            configuredServerHost = configuredServerHost,
                            isTabletWide = isTabletWide,
                            onDraftChange = { chatController.updateDraft(it) },
                            onSend = { chatController.sendMessage() },
                            onSendPrompt = { prompt, style -> chatController.sendPrompt(prompt, style) },
                            onStopGeneration = { chatController.stopGeneration() },
                            onRetryLastError = { chatController.retryLastError() },
                            onClearError = { chatController.clearError() },
                            onResponseStyleChange = { chatController.setResponseStyle(it) },
                            onLiveWebSearchChange = { chatController.setLiveWebSearch(it) },
                            onLowDataModeChange = { chatController.setLowDataMode(it) },
                            onNewChat = { chatController.startNewChat() },
                            onSelectSession = { chatController.selectSession(it) },
                            onDeleteSession = { chatController.deleteSession(it) },
                            onShowHistoryOnCompactChange = { chatController.setShowHistoryPaneOnCompact(it) },
                            onOpenApiSettings = { navState = navState.navigateToControl(ControlSection.API_SETTINGS) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(scrollState)
                                .padding(
                                    horizontal = if (isTabletWide) 24.dp else 16.dp,
                                    vertical = 16.dp
                                ),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                        when (navState.selectedDestination) {
                            AnkitaDestination.HOME -> {
                                // Phase 1 Security Center + Device Health (side-by-side on tablets)
                                ResponsiveDashboardPair(
                                    isWideScreen = isTabletWide,
                                    first = {
                                        SecurityCenterCard(
                                            controlState = controlState,
                                            encryptedAtRest = storedCreds.encryptedAtRest,
                                            encryptionStatus = storedCreds.encryptionStatus,
                                            deviceId = storedCreds.deviceId,
                                            onTogglePause = { paused -> togglePauseAll(paused) },
                                            onEmergencyStop = { triggerEmergencyStopAll() },
                                            onResumeFromEmergencyStop = { resumeFromEmergencyStop() },
                                            onRevokeAndClear = { revokeAndClearAll() }
                                        )
                                    },
                                    second = {
                                        DeviceHealthCard(
                                            health = deviceHealth,
                                            onRefresh = {
                                                deviceHealth = DeviceHealthProvider.readSnapshot(context)
                                                permSnapshot = PermissionManager.snapshot(context)
                                            }
                                        )
                                    }
                                )

                                // Unified Workspace Overview & Quick Launch
                                SectionCard(title = "Unified Workspace") {
                                    Text(
                                        text = buildString {
                                            append("HTTPS backend: ")
                                            append(configuredServerHost ?: "Not configured")
                                            if (configuredServerHost != null) {
                                                append(" (${shellStatus.healthState.label})")
                                            }
                                            shellStatus.activeProviderName?.takeIf { it.isNotBlank() }?.let {
                                                append(" · Provider: $it")
                                            }
                                            append(" · Saved chats: ${shellStatus.savedSessionCount}")
                                            append(" · Remote bridge: ")
                                            append(if (shellStatus.remoteBridgeEnabled) "Enabled (opt-in)" else "Off (default)")
                                        },
                                        fontSize = 12.sp,
                                        color = TextSecondary
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { navState = navState.navigateTo(AnkitaDestination.CHAT) },
                                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Chat", color = CyanAccent, fontSize = 12.sp)
                                        }
                                        OutlinedButton(
                                            onClick = { navState = navState.navigateTo(AnkitaDestination.VOICE) },
                                            border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Voice", color = PurpleAccent, fontSize = 12.sp)
                                        }
                                        OutlinedButton(
                                            onClick = { navState = navState.navigateTo(AnkitaDestination.RESEARCH) },
                                            border = BorderStroke(1.dp, BorderHairline),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Research", color = TextPrimary, fontSize = 12.sp)
                                        }
                                        OutlinedButton(
                                            onClick = { navState = navState.navigateToControl(ControlSection.COMPANION) },
                                            border = BorderStroke(1.dp, BorderHairline),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Control", color = TextPrimary, fontSize = 12.sp)
                                        }
                                    }
                                }

                                // 1. Live Service Status Card
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                                    border = BorderStroke(
                                        1.dp,
                                        if (serviceActive) SuccessGreen.copy(alpha = 0.6f) else WarnAmber.copy(alpha = 0.5f)
                                    ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (serviceActive) SuccessGreen.copy(alpha = 0.16f)
                                    else WarnAmber.copy(alpha = 0.16f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (serviceActive) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = if (serviceActive) SuccessGreen else WarnAmber
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    serviceActive -> "Service Enabled & Connected"
                                    isSettingEnabled -> "Enabled (waiting for system bind)"
                                    else -> "Accessibility Service Disabled"
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary
                            )
                            Text(
                                text = "Screen: ${screenSize.first}×${screenSize.second}px" +
                                    (activePackage?.let { " · Active: $it" } ?: ""),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = TextSecondary
                            )
                            if (isSettingEnabled && !isConnected) {
                                Text(
                                    text = "Fix: In Accessibility Settings, toggle ANKITA AI Device Control OFF and back ON. On MIUI / HyperOS, set Battery Saver to No restrictions.",
                                    fontSize = 11.sp,
                                    color = WarnAmber,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { AccessibilityStatusHelper.openAccessibilitySettings(context) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = AmoledBg
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (serviceActive) "Open Accessibility Settings" else "Enable in Accessibility Settings",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
                            }

                            AnkitaDestination.CHAT -> Unit // Rendered in dedicated bounded viewport above

                            AnkitaDestination.VOICE -> {
            // Voice & Wake Word ("Hey ANKITA") Honest Local Standby Card
            SectionCard(title = "Voice & Wake Word (\"Hey ANKITA\")") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                wakeRunning && wakeModelInstalled -> "● Local Standby Active"
                                wakeRunning -> "◐ Service Ready (Awaiting ONNX Model)"
                                else -> "○ Standby Off"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                wakeRunning && wakeModelInstalled -> SuccessGreen
                                wakeRunning -> WarnAmber
                                else -> TextSecondary
                            }
                        )
                        Text(
                            text = wakeStatus,
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = wakeRunning,
                        enabled = !controlState.emergencyStopped || wakeRunning,
                        onCheckedChange = { shouldEnable ->
                            if (shouldEnable) {
                                val perms = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                                if (PermissionManager.hasRecordAudio(context)) {
                                    WakeWordService.start(context)
                                } else {
                                    pendingPttAction = false
                                    wakePermissionLauncher.launch(perms.toTypedArray())
                                }
                            } else {
                                WakeWordService.stop(context)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = AmoledBg,
                            checkedTrackColor = CyanAccent
                        )
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val gate = AutomationControlState.checkExecutionAllowed("listen_command")
                            if (!gate.ok) {
                                GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
                            } else if (PermissionManager.hasRecordAudio(context)) {
                                WakeWordService.listenSingleCommand(context, voiceSettings.recognitionLanguage.bcp47Tag)
                            } else {
                                pendingPttAction = true
                                wakePermissionLauncher.launch(
                                    buildList {
                                        add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                )
                            }
                        },
                        enabled = !controlState.isExecutionBlocked,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = AmoledBg
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Talk Now", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { triggerEmergencyStopAll() },
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Emergency Stop", color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                }
                if (wakeLastHeard.isNotBlank()) {
                    Text(
                        text = "Last heard: \"$wakeLastHeard\"",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CyanAccent
                    )
                }
                if (wakeLastReply.isNotBlank()) {
                    Text(
                        text = "Reply: $wakeLastReply",
                        fontSize = 11.sp,
                        color = TextPrimary
                    )
                }
                Text(
                    text = "Engine: ${wakeEngineState.name}. Zero cloud audio upload, zero fake SpeechRecognizer wake loop. Use Talk Now for Hindi/Hinglish/English commands (say \"Ruko\", \"Stop\", or \"Cancel\" to halt).",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
            }

            // Stage 2D: Live Voice Intelligence Dashboard & Voice Settings
            LiveVoiceStatusCard(
                isWideScreen = isTabletWide,
                liveVoice = liveVoice,
                settings = voiceSettings,
                diagnostics = wakeDiagnostics,
                micGranted = permSnapshot.recordAudioGranted,
                wakeRunning = wakeRunning,
                controlState = controlState,
                historyFeedback = historyFeedback,
                settingsExpanded = showVoiceSettings,
                onStartListening = {
                    val gate = AutomationControlState.checkExecutionAllowed("listen_command")
                    if (!gate.ok) {
                        GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
                    } else if (PermissionManager.hasRecordAudio(context)) {
                        historyFeedback = null
                        WakeWordService.listenSingleCommand(context, voiceSettings.recognitionLanguage.bcp47Tag)
                    } else {
                        pendingPttAction = true
                        wakePermissionLauncher.launch(
                            buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                        )
                    }
                },
                onStopListening = { WakeWordService.stopListening(context) },
                onToggleMute = { WakeWordService.toggleMute(context) },
                onTogglePause = { WakeWordService.togglePause(context) },
                onEndSession = { WakeWordService.stop(context) },
                onClearHistory = {
                    WakeWordService.clearVoiceHistory()
                    historyFeedback = "Voice history cleared (in-memory only)."
                    GestureAccessibilityService.emitLog("✓ Cleared in-memory voice conversation history")
                },
                onToggleSettings = { showVoiceSettings = !showVoiceSettings }
            )

            if (showVoiceSettings) {
                VoiceSettingsCard(
                    settings = voiceSettings,
                    diagnostics = wakeDiagnostics,
                    liveVoice = liveVoice,
                    micGranted = permSnapshot.recordAudioGranted,
                    feedbackMessage = voiceSettingsFeedback,
                    onSaveSettings = { next ->
                        val normalized = VoiceDashboardHelper.validateAndNormalize(next)
                        val saved = VoicePreferences.save(context, normalized)
                        if (saved) {
                            voiceSettings = normalized
                            WakeWordService.applyVoiceSettingsNow()
                            voiceSettingsFeedback = "Saved: ${normalized.recognitionLanguage.displayLabel} · ${normalized.voiceName} · ${VoiceDashboardHelper.formatMultiplierLabel(normalized.speechRate)}"
                        } else {
                            voiceSettingsFeedback = "Failed to save voice settings — storage write failed."
                        }
                    },
                    onResetDefaults = {
                        val resetOk = VoicePreferences.reset(context)
                        if (resetOk) {
                            voiceSettings = VoicePreferences.load(context)
                            WakeWordService.applyVoiceSettingsNow()
                            voiceSettingsFeedback = "Voice settings reset to defaults."
                        } else {
                            voiceSettingsFeedback = "Failed to reset voice settings."
                        }
                    }
                )
            }

            // Gemini Live-Style Background Voice Overlay Card
            SectionCard(title = "Gemini Live Background Voice Overlay") {
                val stateColor = when (liveVoice.state) {
                    LiveVoiceState.LISTENING -> CyanAccent
                    LiveVoiceState.SPEAKING -> PurpleAccent
                    LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING -> WarnAmber
                    LiveVoiceState.ERROR -> Color(0xFFF87171)
                    LiveVoiceState.MUTED, LiveVoiceState.PAUSED -> TextSecondary
                    else -> TextSecondary
                }
                Text(
                    text = "● ${liveVoice.state.name} · ${liveVoice.statusDetail}" +
                        if (liveVoice.activeProvider.isNotBlank()) " (${liveVoice.activeProvider})" else "",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = stateColor
                )
                if (liveVoice.lastUserText.isNotBlank() || liveVoice.lastAssistantText.isNotBlank()) {
                    Text(
                        text = buildString {
                            if (liveVoice.lastUserText.isNotBlank()) append("You: ${liveVoice.lastUserText}")
                            if (liveVoice.lastAssistantText.isNotBlank()) {
                                if (isNotEmpty()) append("\n")
                                append("ANKITA: ${liveVoice.lastAssistantText}")
                            }
                        },
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
                Text(
                    text = if (permSnapshot.overlayGranted) {
                        "Floating orb ready over Chrome, WhatsApp, YouTube, and Home screen. Turn count: ${liveVoice.historyCount}."
                    } else {
                        "Grant Display Over Other Apps permission to show the draggable ANKITA floating orb (voice still works via persistent notification without it)."
                    },
                    fontSize = 11.sp,
                    color = if (permSnapshot.overlayGranted) SuccessGreen else WarnAmber
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (liveVoice.sessionActive) {
                                WakeWordService.stop(context)
                            } else {
                                val gate = AutomationControlState.checkExecutionAllowed("voice_start")
                                if (!gate.ok) {
                                    GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
                                } else if (PermissionManager.hasRecordAudio(context)) {
                                    WakeWordService.startLiveSession(context, voiceSettings.recognitionLanguage.bcp47Tag)
                                } else {
                                    pendingLiveOverlayAction = true
                                    wakePermissionLauncher.launch(
                                        buildList {
                                            add(Manifest.permission.RECORD_AUDIO)
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                add(Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                        }.toTypedArray()
                                    )
                                }
                            }
                        },
                        enabled = !controlState.isExecutionBlocked || liveVoice.sessionActive,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (liveVoice.sessionActive) Color(0xFFEF4444) else PurpleAccent,
                            contentColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Text(
                            text = if (liveVoice.sessionActive) "End Live Overlay" else "Start Live Overlay",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    OutlinedButton(
                        onClick = { PermissionManager.openOverlaySettings(context) },
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (permSnapshot.overlayGranted) "Overlay OK" else "Allow Overlay",
                            color = CyanAccent,
                            fontSize = 11.sp
                        )
                    }
                }
                if (liveVoice.sessionActive) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { WakeWordService.toggleMute(context) },
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (liveVoice.muted) "Unmute" else "Mute", color = TextPrimary, fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = { WakeWordService.togglePause(context) },
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (liveVoice.paused) "Resume" else "Pause", color = TextPrimary, fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = { WakeWordService.cancelSpeech(context) },
                            border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.6f)),
                            modifier = Modifier.weight(1f)
                        ) { Text("Stop", color = WarnAmber, fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = {
                                if (liveVoice.overlayVisible) WakeWordService.hideOverlay(context)
                                else WakeWordService.showOverlay(context)
                            },
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (liveVoice.overlayVisible) "Hide" else "Bubble", color = CyanAccent, fontSize = 11.sp) }
                    }
                }
            }
                            }

                            AnkitaDestination.RESEARCH -> {
                                PlaceholderFeatureCard(
                                    title = "Web Search & Deep Research",
                                    badge = "Phase C3",
                                    description = "The research interface with citations and instant student lookups is scheduled for Phase C3. All backend API methods are already extended in AnkitaApiClient.",
                                    details = listOf(
                                        "Deep research: POST /api/research/deep",
                                        "Quick lookups: GET /api/free/wiki, /api/free/define, /api/free/weather",
                                        "HTTPS backend: ${configuredServerHost ?: "Configure in Control → API Settings"}"
                                    ),
                                    actionLabel = "Open API Settings",
                                    onAction = { navState = navState.navigateToControl(ControlSection.API_SETTINGS) }
                                )
                            }

                            AnkitaDestination.CONTROL -> {
                                ControlSectionSelector(
                                    selected = navState.selectedControlSection,
                                    onSelect = { navState = navState.navigateToControl(it) }
                                )

                                when (navState.selectedControlSection) {
                                    ControlSection.PROVIDERS -> {
                                        PlaceholderFeatureCard(
                                            title = "AI Providers & Automatic Failover",
                                            badge = "Phase C4",
                                            description = "Provider priority management, key rotation, health tests, and OpenRouter free-model verification are scheduled for Phase C4. No API keys are ever embedded in this APK.",
                                            details = listOf(
                                                "Supported server-side providers: Gemini, Groq, OpenRouter, Cloudflare",
                                                "Admin methods wired in AnkitaApiClient (in-memory Bearer session only)",
                                                "HTTPS backend: ${configuredServerHost ?: "Configure in Control → API Settings"}"
                                            ),
                                            actionLabel = "Open API Settings",
                                            onAction = { navState = navState.navigateToControl(ControlSection.API_SETTINGS) }
                                        )
                                    }

                                    ControlSection.COMPANION -> {
            // Pending Action Confirmations (only shown when irreversible actions await approval)
            if (pendingConfirmations.isNotEmpty()) {
                SectionCard(title = "Confirm Action (${pendingConfirmations.size})") {
                    pendingConfirmations.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceSubtle)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(text = item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text(text = item.details, fontSize = 11.sp, color = TextSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val gate = AutomationControlState.checkExecutionAllowed(item.action)
                                        if (!gate.ok) {
                                            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
                                        } else {
                                            val (ok, msg) = ActionConfirmationManager.approve(item.id)
                                            if (!ok) {
                                                GestureAccessibilityService.emitLog("⚠ Confirmation blocked: $msg")
                                            }
                                        }
                                    },
                                    enabled = !controlState.isExecutionBlocked,
                                    colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen, contentColor = AmoledBg),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Approve", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                OutlinedButton(
                                    onClick = { ActionConfirmationManager.deny(item.id) },
                                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Deny", color = Color(0xFFF87171), fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }

            CompanionControlsSection(
                automationEnabled = automationEnabled,
                quickActionText = quickActionText,
                onQuickActionTextChange = { quickActionText = it },
                delayBeforeRun = delayBeforeRun,
                onDelayBeforeRunChange = { delayBeforeRun = it },
                countdownText = countdownText,
                tapX = tapX,
                onTapXChange = { tapX = it },
                tapY = tapY,
                onTapYChange = { tapY = it },
                startX = startX,
                onStartXChange = { startX = it },
                startY = startY,
                onStartYChange = { startY = it },
                endX = endX,
                onEndXChange = { endX = it },
                endY = endY,
                onEndYChange = { endY = it },
                durationMs = durationMs,
                onDurationMsChange = { durationMs = it },
                testPadTaps = testPadTaps,
                onIncrementTestPadTaps = { testPadTaps++ },
                logs = logs,
                automationHistory = automationHistory,
                onRunDeviceControl = { label, block -> runDeviceControl(label, block) },
                onRunWithOptionalDelay = { label, block -> runWithOptionalDelay(label, block) }
            )
                                    }

                                    ControlSection.SETTINGS -> {
            // Phase 1 Permission Center with clear per-permission rationale
            PermissionDashboardCard(
                permSnapshot = permSnapshot,
                onOpenOverlaySettings = { PermissionManager.openOverlaySettings(context) },
                onOpenBatterySettings = { PermissionManager.openBatteryOptimizationSettings(context) },
                onOpenAppInfo = { PermissionManager.openAppDetailsSettings(context) },
                onOpenNotificationListenerSettings = { PermissionManager.openNotificationListenerSettings(context) }
            )

            // Optional Remote Browser-to-Tablet Bridge (Disabled by default)
            SectionCard(title = "Optional Remote Bridge") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (remoteBridgeEnabled) "Remote Bridge Enabled" else "Remote Bridge Disabled (Recommended)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (remoteBridgeEnabled) WarnAmber else SuccessGreen
                        )
                        Text(
                            text = "Optional browser-to-tablet control. Not required for normal on-device AI chat, voice, or device control.",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = remoteBridgeEnabled,
                        onCheckedChange = { shouldEnable ->
                            val saved = RemoteBridgeSettings.setEnabled(context, shouldEnable)
                            if (saved) {
                                remoteBridgeEnabled = shouldEnable
                                remoteBridgeFeedback = if (shouldEnable) {
                                    "Remote bridge enabled. Configure pairing under Control → API Settings."
                                } else {
                                    "Remote bridge disabled and stopped."
                                }
                                if (shouldEnable) {
                                    bridgeClient.ensureConnectedIfConfigured()
                                } else {
                                    bridgeClient.stop(silent = true)
                                }
                            } else {
                                remoteBridgeFeedback = "Could not persist remote bridge preference."
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = AmoledBg,
                            checkedTrackColor = WarnAmber
                        )
                    )
                }
                remoteBridgeFeedback?.let { note ->
                    Text(text = note, fontSize = 11.sp, color = CyanAccent)
                }
            }

            // 7. Security & Caveats Note
            SectionCard(title = "Android Security & Caveats") {
                Text(
                    text = "• Manual consent required: Android never allows apps to enable an AccessibilityService silently.\n" +
                        "• Android 13+ sideloading: If the toggle is greyed out as \"Restricted setting\", open App Info → ⋮ → Allow restricted settings.\n" +
                        "• Restricted surfaces: Gestures cannot interact with lock screens, FLAG_SECURE banking/password windows, permission dialogs, or protected SystemUI areas.\n" +
                        "• Overlays & conflicts: System overlays or active touch interactions can cause onCancelled().",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = TextSecondary
                )
            }
                                    }

                                    ControlSection.API_SETTINGS -> {
            // Live Voice Bridge Pairing Card (Direct on-device + optional public remote URL)
            SectionCard(title = "Pair with Ankita Talk Live") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceSubtle)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (serviceActive) {
                                "● Direct Phone Mode Ready (127.0.0.1:8765)"
                            } else {
                                "○ Direct Phone Mode waiting for Accessibility bind"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (serviceActive) SuccessGreen else WarnAmber
                        )
                        Text(
                            text = "Open Ankita in Chrome on this same phone — it connects automatically with zero URL needed!",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                }
                val bridgeBadgeText = when (bridgeConnState) {
                    BridgeConnectionState.CONNECTED -> "Connected"
                    BridgeConnectionState.RECONNECTING -> "Reconnecting"
                    BridgeConnectionState.DISCONNECTED -> "Disconnected"
                }
                val bridgeBadgeColor = when (bridgeConnState) {
                    BridgeConnectionState.CONNECTED -> SuccessGreen
                    BridgeConnectionState.RECONNECTING -> WarnAmber
                    BridgeConnectionState.DISCONNECTED -> TextSecondary
                }
                Text(
                    text = "Remote Bridge [$bridgeBadgeText]: $bridgeStatus",
                    fontSize = 12.sp,
                    color = bridgeBadgeColor
                )
                OutlinedTextField(
                    value = bridgeUrl,
                    onValueChange = {
                        bridgeUrl = it
                        pairingError = null
                    },
                    label = { Text("Public Backend URL (optional, no AI Studio login)", fontSize = 11.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = BorderHairline,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedLabelColor = CyanAccent,
                        unfocusedLabelColor = TextSecondary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = bridgePairCode,
                    onValueChange = {
                        bridgePairCode = it.uppercase().take(12)
                        pairingError = null
                    },
                    label = { Text("Pair Code (from Talk Live)", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = BorderHairline,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedLabelColor = CyanAccent,
                        unfocusedLabelColor = TextSecondary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (PairingCredentialUtils.isPreviewRedirectHost(bridgeUrl)) {
                    Text(
                        text = "Note: AI Studio preview URLs redirect Android clients to login. Use Direct Phone Mode (127.0.0.1:8765) on this device or a published public URL.",
                        fontSize = 11.sp,
                        color = WarnAmber
                    )
                }
                pairingError?.let { err ->
                    Text(
                        text = err,
                        fontSize = 11.sp,
                        color = Color(0xFFF87171)
                    )
                }
                pairingNotice?.let { note ->
                    Text(
                        text = note,
                        fontSize = 11.sp,
                        color = CyanAccent
                    )
                }
                ConnectionDiagnosticsPanel(
                    diagnostics = bridgeDiagnostics,
                    storedPairCode = bridgePairCode,
                    localBridgeRunning = localBridgeRunning,
                    localBrowserConnected = localBrowserConnected
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (bridgeRunning) {
                                bridgeClient.stop()
                            } else {
                                val saveResult = SecureDeviceStore.savePairing(context, bridgeUrl, bridgePairCode)
                                if (saveResult.ok) {
                                    pairingError = null
                                    pairingNotice = null
                                    storedCreds = saveResult.credentials
                                    bridgeUrl = saveResult.credentials.bridgeUrl.ifBlank { "https://" }
                                    bridgePairCode = saveResult.credentials.pairCode
                                    val bridgeEnabled = RemoteBridgeSettings.isEnabled(context)
                                    remoteBridgeEnabled = bridgeEnabled
                                    if (bridgeEnabled) {
                                        bridgeClient.start(bridgeUrl, bridgePairCode)
                                    } else {
                                        bridgeClient.stop(silent = true)
                                        pairingNotice = "Server URL saved. Remote browser-to-tablet bridge is optional and disabled by default."
                                    }
                                } else {
                                    pairingNotice = null
                                    pairingError = saveResult.errorMessage ?: "Could not save pairing credentials."
                                }
                            }
                        },
                        enabled = !controlState.emergencyStopped || bridgeRunning,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (bridgeRunning) Color(0xFFEF4444) else PurpleAccent,
                            contentColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        Text(
                            text = if (bridgeRunning) "Disconnect Bridge" else "Connect Bridge",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val bridgeEnabled = RemoteBridgeSettings.isEnabled(context)
                            remoteBridgeEnabled = bridgeEnabled
                            if (bridgeEnabled) {
                                pairingNotice = null
                                bridgeClient.reconnectNow()
                            } else {
                                bridgeClient.stop(silent = true)
                                pairingNotice = "Remote browser-to-tablet bridge is disabled by default."
                            }
                        },
                        enabled = !controlState.emergencyStopped && bridgePairCode.length >= 4 && remoteBridgeEnabled,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Reconnect", color = CyanAccent, fontSize = 12.sp)
                    }
                }
            }

            PlaceholderFeatureCard(
                title = "Admin Session & Server Key Safety",
                badge = "Phase C4",
                description = "Admin password sign-in and server-side provider key management will appear here in Phase C4. Admin Bearer tokens stay in memory only and are cleared on sign-out, Revoke, or shutdown.",
                details = listOf(
                    "No provider API keys are persisted inside the APK",
                    "Remote bridge toggle is in Control → Safety & Settings (off by default)"
                )
            )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompanionControlsSection(
    automationEnabled: Boolean,
    quickActionText: String,
    onQuickActionTextChange: (String) -> Unit,
    delayBeforeRun: Boolean,
    onDelayBeforeRunChange: (Boolean) -> Unit,
    countdownText: String?,
    tapX: String,
    onTapXChange: (String) -> Unit,
    tapY: String,
    onTapYChange: (String) -> Unit,
    startX: String,
    onStartXChange: (String) -> Unit,
    startY: String,
    onStartYChange: (String) -> Unit,
    endX: String,
    onEndXChange: (String) -> Unit,
    endY: String,
    onEndYChange: (String) -> Unit,
    durationMs: String,
    onDurationMsChange: (String) -> Unit,
    testPadTaps: Int,
    onIncrementTestPadTaps: () -> Unit,
    logs: List<String>,
    automationHistory: List<AutomationRecord>,
    onRunDeviceControl: (String, (GestureAccessibilityService) -> Unit) -> Unit,
    onRunWithOptionalDelay: (String, (GestureAccessibilityService) -> Unit) -> Unit
) {
    // Native Device Hardware Controls Card
    SectionCard(title = "Device Controls") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onRunDeviceControl("set_flashlight") { it.setFlashlight("toggle") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Torch", color = CyanAccent, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("set_volume") { it.adjustDeviceVolume("down") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Vol -", color = TextPrimary, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("set_volume") { it.adjustDeviceVolume("up") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Vol +", color = TextPrimary, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("set_volume") { it.adjustDeviceVolume("mute") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Mute", color = TextPrimary, fontSize = 12.sp) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onRunDeviceControl("open_notifications") { it.openNotificationsShade() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Alerts", color = TextPrimary, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("open_quick_settings") { it.openQuickSettingsShade() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Quick Set.", color = TextPrimary, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("take_screenshot") { it.takeDeviceScreenshot() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Shot", color = PurpleAccent, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { onRunDeviceControl("lock_screen") { it.lockDeviceScreen() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Lock", color = Color(0xFFEF4444), fontSize = 11.sp) }
                }
            }

            // Quick Write / Search / Click-by-Text Tester
            SectionCard(title = "Write, Search & Tap by Text") {
                OutlinedTextField(
                    value = quickActionText,
                    onValueChange = onQuickActionTextChange,
                    label = { Text("Text, search query, or button label", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = BorderHairline,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedLabelColor = CyanAccent,
                        unfocusedLabelColor = TextSecondary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onRunWithOptionalDelay("typeText") { it.typeText(quickActionText, submitSearch = false) }
                        },
                        enabled = automationEnabled && quickActionText.isNotBlank(),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Write", color = TextPrimary) }
                    OutlinedButton(
                        onClick = {
                            onRunWithOptionalDelay("search") { it.searchOnScreen(quickActionText) }
                        },
                        enabled = automationEnabled && quickActionText.isNotBlank(),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Search", color = CyanAccent) }
                    OutlinedButton(
                        onClick = {
                            onRunWithOptionalDelay("clickText") { it.clickNodeByText(quickActionText) }
                        },
                        enabled = automationEnabled && quickActionText.isNotBlank(),
                        border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Tap Text", color = PurpleAccent) }
                }
            }

            // Delay Toggle + Countdown
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                border = BorderStroke(1.dp, BorderHairline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "2-Second Dispatch Delay",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextPrimary
                        )
                        Text(
                            text = countdownText ?: "Lets you switch apps before a gesture fires.",
                            fontSize = 12.sp,
                            color = if (countdownText != null) CyanAccent else TextSecondary
                        )
                    }
                    Switch(
                        checked = delayBeforeRun,
                        onCheckedChange = onDelayBeforeRunChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = AmoledBg, checkedTrackColor = CyanAccent)
                    )
                }
            }

            // 2. Quick Scroll & Global Navigation Triggers
            SectionCard(title = "Quick Scroll & Navigation") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onRunWithOptionalDelay("scrollDown") { it.scrollDown() } },
                        enabled = automationEnabled,
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceSubtle, contentColor = CyanAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scroll Down")
                    }
                    Button(
                        onClick = { onRunWithOptionalDelay("scrollUp") { it.scrollUp() } },
                        enabled = automationEnabled,
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceSubtle, contentColor = CyanAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scroll Up")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onRunWithOptionalDelay("Back") { it.performBack() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Back", color = TextPrimary) }
                    OutlinedButton(
                        onClick = { onRunWithOptionalDelay("Home") { it.performHome() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Home", color = TextPrimary) }
                    OutlinedButton(
                        onClick = { onRunWithOptionalDelay("Recents") { it.performRecents() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Recents", color = TextPrimary) }
                }
            }

            // 3. Coordinate Tap Tester
            SectionCard(title = "Tap & Long Press (px)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NumberField("X", tapX, onTapXChange, Modifier.weight(1f))
                    NumberField("Y", tapY, onTapYChange, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val x = tapX.toFloatOrNull() ?: return@Button
                            val y = tapY.toFloatOrNull() ?: return@Button
                            onRunWithOptionalDelay("tap") { it.tap(x, y) }
                        },
                        enabled = automationEnabled,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = AmoledBg),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Tap", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            val x = tapX.toFloatOrNull() ?: return@OutlinedButton
                            val y = tapY.toFloatOrNull() ?: return@OutlinedButton
                            onRunWithOptionalDelay("longPress") { it.longPress(x, y) }
                        },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Long Press", color = PurpleAccent)
                    }
                }
            }

            // 4. Custom Swipe Tester
            SectionCard(title = "Custom Swipe (px & ms)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NumberField("Start X", startX, onStartXChange, Modifier.weight(1f))
                    NumberField("Start Y", startY, onStartYChange, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NumberField("End X", endX, onEndXChange, Modifier.weight(1f))
                    NumberField("End Y", endY, onEndYChange, Modifier.weight(1f))
                }
                NumberField("Duration (ms)", durationMs, onDurationMsChange, Modifier.fillMaxWidth())
                Button(
                    onClick = {
                        val sx = startX.toFloatOrNull() ?: return@Button
                        val sy = startY.toFloatOrNull() ?: return@Button
                        val ex = endX.toFloatOrNull() ?: return@Button
                        val ey = endY.toFloatOrNull() ?: return@Button
                        val dur = durationMs.toLongOrNull() ?: 350L
                        onRunWithOptionalDelay("swipe") { it.swipe(sx, sy, ex, ey, dur) }
                    },
                    enabled = automationEnabled,
                    colors = ButtonDefaults.buttonColors(containerColor = PurpleAccent, contentColor = TextPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Swipe, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Dispatch Swipe", fontWeight = FontWeight.SemiBold)
                }
            }

            // 5. Built-in Tap & Scroll Verification Pad
            SectionCard(title = "Built-in Test Target") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SurfaceSubtle)
                        .clickable { onIncrementTestPadTaps() },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Tap Counter: $testPadTaps",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = CyanAccent
                        )
                        Text(
                            text = "Aim a tap gesture here or tap manually to verify.",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Text(
                    text = "Scrollable check items below let you visually confirm Scroll Down & Scroll Up:",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 1..6) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(SurfaceSubtle)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = "Scroll Target Row #$i",
                                fontSize = 13.sp,
                                color = TextPrimary
                            )
                        }
                    }
                }
            }

            // 6. Real GestureResultCallback Log
            SectionCard(
                title = "Dispatch Result Log (${logs.size})",
                trailing = {
                    if (logs.isNotEmpty()) {
                        IconButton(onClick = { GestureAccessibilityService.clearLogs() }) {
                            Icon(Icons.Default.Delete, contentDescription = "Clear logs", tint = TextSecondary)
                        }
                    }
                }
            ) {
                if (logs.isEmpty()) {
                    Text(
                        text = "No gesture events yet. Enable the service and trigger a test above.",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        logs.forEach { entry ->
                            Text(
                                text = entry,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    entry.contains("✓") -> SuccessGreen
                                    entry.contains("✕") -> Color(0xFFF87171)
                                    entry.contains("⚠") -> WarnAmber
                                    else -> TextSecondary
                                }
                            )
                        }
                    }
                }
            }

            // Action Audit History (zero passwords/OTPs stored)
            SectionCard(
                title = "Action History (${automationHistory.size})",
                trailing = {
                    if (automationHistory.isNotEmpty()) {
                        IconButton(onClick = { AutomationHistoryManager.clear() }) {
                            Icon(Icons.Default.Delete, contentDescription = "Clear history", tint = TextSecondary)
                        }
                    }
                }
            ) {
                if (automationHistory.isEmpty()) {
                    Text(
                        text = "No phone actions recorded yet.",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        automationHistory.take(15).forEach { entry ->
                            Text(
                                text = "${entry.timeLabel} [${entry.status.name}] ${entry.summary}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = when (entry.status) {
                                    AutomationStatus.EXECUTED, AutomationStatus.APPROVED -> SuccessGreen
                                    AutomationStatus.BLOCKED_SECURITY -> WarnAmber
                                    AutomationStatus.FAILED, AutomationStatus.DENIED -> Color(0xFFF87171)
                                    AutomationStatus.PENDING_CONFIRMATION -> CyanAccent
                                }
                            )
                        }
                    }
                }
            }

}

private fun destinationIcon(destination: AnkitaDestination): ImageVector = when (destination) {
    AnkitaDestination.HOME -> Icons.Default.Home
    AnkitaDestination.CHAT -> Icons.Default.ChatBubbleOutline
    AnkitaDestination.VOICE -> Icons.Default.Mic
    AnkitaDestination.RESEARCH -> Icons.Default.Search
    AnkitaDestination.CONTROL -> Icons.Default.Tune
}

@Composable
private fun AnkitaTabletNavigationRail(
    selectedDestination: AnkitaDestination,
    onSelect: (AnkitaDestination) -> Unit
) {
    NavigationRail(
        containerColor = SurfaceCard,
        contentColor = TextPrimary
    ) {
        Spacer(Modifier.height(12.dp))
        AnkitaDestination.primaryDestinations.forEach { dest ->
            val selected = selectedDestination == dest
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(dest) },
                icon = {
                    Icon(
                        imageVector = destinationIcon(dest),
                        contentDescription = dest.label
                    )
                },
                label = {
                    Text(
                        text = dest.label,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = AmoledBg,
                    selectedTextColor = CyanAccent,
                    indicatorColor = CyanAccent,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary
                )
            )
        }
    }
}

@Composable
private fun AnkitaCompactBottomBar(
    selectedDestination: AnkitaDestination,
    onSelect: (AnkitaDestination) -> Unit
) {
    NavigationBar(
        containerColor = SurfaceCard,
        contentColor = TextPrimary
    ) {
        AnkitaDestination.primaryDestinations.forEach { dest ->
            val selected = selectedDestination == dest
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(dest) },
                icon = {
                    Icon(
                        imageVector = destinationIcon(dest),
                        contentDescription = dest.label
                    )
                },
                label = {
                    Text(
                        text = dest.label,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AmoledBg,
                    selectedTextColor = CyanAccent,
                    indicatorColor = CyanAccent,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary
                )
            )
        }
    }
}

@Composable
private fun AnkitaGlobalHeaderBar(
    isTabletWide: Boolean,
    navState: AnkitaNavigationState,
    appVersion: String,
    controlState: AutomationControlSnapshot,
    onTogglePause: () -> Unit,
    onEmergencyStop: () -> Unit,
    onResumeFromEmergencyStop: () -> Unit,
    onSelectControlSection: (ControlSection) -> Unit
) {
    var overflowExpanded by remember { mutableStateOf(false) }
    val safetyLabel = AnkitaLayoutPolicy.safetyBadgeLabel(controlState)
    val safetyColor = when {
        controlState.emergencyStopped -> AnkitaColors.Red
        controlState.paused -> WarnAmber
        else -> SuccessGreen
    }
    val orbState = when {
        controlState.emergencyStopped -> AnkitaOrbState.STOPPED
        controlState.paused -> AnkitaOrbState.PAUSED
        else -> AnkitaOrbState.IDLE
    }
    val subtitleText = if (navState.selectedDestination == AnkitaDestination.CONTROL) {
        "${navState.selectedDestination.subtitle} · ${navState.selectedControlSection.label}"
    } else {
        navState.selectedDestination.subtitle
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceCard)
            .padding(horizontal = if (isTabletWide) 24.dp else 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AnkitaOrb(
                    size = if (isTabletWide) 38.dp else 32.dp,
                    state = orbState,
                    contentDescription = "ANKITA AI"
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "ANKITA AI",
                            fontSize = if (isTabletWide) 20.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(safetyColor.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = safetyLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = safetyColor,
                                maxLines = 1
                            )
                        }
                    }
                    Text(
                        text = subtitleText,
                        fontSize = 11.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(SurfaceSubtle)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "v$appVersion",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CyanAccent
                    )
                }
                if (!isTabletWide) {
                    Box {
                        IconButton(onClick = { overflowExpanded = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Control sections",
                                tint = TextPrimary
                            )
                        }
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false },
                            containerColor = SurfaceCard
                        ) {
                            ControlSection.entries.forEach { section ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = section.label,
                                            color = if (navState.selectedDestination == AnkitaDestination.CONTROL &&
                                                navState.selectedControlSection == section
                                            ) CyanAccent else TextPrimary,
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        onSelectControlSection(section)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Persistent global safety controls reachable across every destination
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (controlState.emergencyStopped) {
                Button(
                    onClick = onResumeFromEmergencyStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SuccessGreen,
                        contentColor = AmoledBg
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Resume from Stop", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            } else {
                OutlinedButton(
                    onClick = onTogglePause,
                    border = BorderStroke(1.dp, if (controlState.paused) SuccessGreen.copy(alpha = 0.7f) else WarnAmber.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (controlState.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = null,
                        tint = if (controlState.paused) SuccessGreen else WarnAmber,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (controlState.paused) "Resume Automation" else "Pause All",
                        color = if (controlState.paused) SuccessGreen else WarnAmber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
                Button(
                    onClick = onEmergencyStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AnkitaColors.Red,
                        contentColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Emergency Stop", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ControlSectionSelector(
    selected: ControlSection,
    onSelect: (ControlSection) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ControlSection.entries.forEach { section ->
            val active = selected == section
            if (active) {
                Button(
                    onClick = { onSelect(section) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanAccent,
                        contentColor = AmoledBg
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(section.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            } else {
                OutlinedButton(
                    onClick = { onSelect(section) },
                    border = BorderStroke(1.dp, BorderHairline),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(section.label, color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PlaceholderFeatureCard(
    title: String,
    badge: String,
    description: String,
    details: List<String> = emptyList(),
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    SectionCard(
        title = title,
        trailing = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PurpleAccent.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badge,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = PurpleAccent
                )
            }
        }
    ) {
        Text(
            text = description,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = TextSecondary
        )
        if (details.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceSubtle)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                details.forEach { line ->
                    Text(
                        text = "• $line",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextPrimary
                    )
                }
            }
        }
        if (actionLabel != null && onAction != null) {
            OutlinedButton(
                onClick = onAction,
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(actionLabel, color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderHairline),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = { next ->
            if (next.isEmpty() || next.all { it.isDigit() || it == '.' }) {
                onValueChange(next)
            }
        },
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = CyanAccent,
            unfocusedBorderColor = BorderHairline,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedLabelColor = CyanAccent,
            unfocusedLabelColor = TextSecondary
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    )
}
