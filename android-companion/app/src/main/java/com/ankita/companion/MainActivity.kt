package com.ankita.companion

import android.Manifest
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val AmoledBg = Color(0xFF05070D)
private val SurfaceCard = Color(0xFF0B101B)
private val SurfaceSubtle = Color(0xFF121A2B)
private val BorderHairline = Color(0xFF1E2940)
private val CyanAccent = Color(0xFF22D3EE)
private val PurpleAccent = Color(0xFFA855F7)
private val TextPrimary = Color(0xFFEDF2FA)
private val TextSecondary = Color(0xFF94A3B8)
private val SuccessGreen = Color(0xFF10B981)
private val WarnAmber = Color(0xFFF59E0B)

private val AnkitaDarkColors = darkColorScheme(
    primary = CyanAccent,
    onPrimary = AmoledBg,
    secondary = PurpleAccent,
    background = AmoledBg,
    surface = SurfaceCard,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    outline = BorderHairline
)

/**
 * Process-scoped holder so Activity recreation/rotation on tablets never cancels
 * an active bridge polling loop or spawns duplicate concurrent pollers.
 * Holds zero Activity Context references.
 */
private object BridgeClientHolder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val client = CompanionBridgeClient(scope)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = AnkitaDarkColors) {
                GestureCompanionScreen()
            }
        }
    }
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

    fun triggerEmergencyStopAll() {
        AutomationControlState.triggerEmergencyStop("Emergency Stop activated by user")
        WakeWordService.forceStopForEmergencyStop(context)
        bridgeClient.stop(silent = false)
        val cancelled = ActionConfirmationManager.cancelAll("Cancelled by Emergency Stop")
        GestureAccessibilityService.emitLog(
            "⚠ [SECURITY_BLOCKED] Emergency Stop active — voice & bridge halted" +
                if (cancelled > 0) " ($cancelled confirmation(s) cancelled)" else ""
        )
        AutomationHistoryManager.record(
            action = "emergency_stop",
            source = "user",
            summary = "Emergency Stop activated — all automation blocked",
            status = AutomationStatus.BLOCKED_SECURITY
        )
        deviceHealth = DeviceHealthProvider.readSnapshot(context)
    }

    fun revokeAndClearAll() {
        WakeWordService.clearVoiceBuffersForRevoke(context)
        bridgeClient.revoke()
        ActionConfirmationManager.cancelAll("Cancelled on connection revoke")
        val revokeResult = SecureDeviceStore.revokeAndClear(context)
        val chatCleared = ChatHistoryStore.clearAll(context)
        AutomationHistoryManager.clear()
        GestureAccessibilityService.clearLogs()
        AutomationControlState.resetForRevoke()
        if (revokeResult.ok && chatCleared) {
            storedCreds = PairingCredentialUtils.emptyRevokedState(SecureDeviceStore.getEncryptionStatus())
            pairingError = null
            pairingNotice = null
            bridgeUrl = "https://"
            bridgePairCode = ""
            GestureAccessibilityService.emitLog("⚠ Connection revoked and local data cleared")
        } else {
            val message = when {
                !revokeResult.ok -> revokeResult.errorMessage ?: "Partial revoke failure — retry required."
                else -> "Chat history could not be cleared — retry required."
            }
            storedCreds = storedCreds.copy(
                encryptedAtRest = false,
                encryptionStatus = message
            )
            pairingError = message
            GestureAccessibilityService.emitLog("⚠ [PARTIAL_REVOKE] $message")
        }
        deviceHealth = DeviceHealthProvider.readSnapshot(context)
    }

    fun runDeviceControl(actionLabel: String, block: (GestureAccessibilityService) -> Unit) {
        val gate = AutomationControlState.checkExecutionAllowed(actionLabel)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            return
        }
        val service = GestureAccessibilityService.instance
        if (service == null || !isConnected) {
            GestureAccessibilityService.emitLog(
                "✕ Cannot run $actionLabel: Accessibility Service is not connected."
            )
            return
        }
        block(service)
    }

    fun runWithOptionalDelay(actionLabel: String, block: (GestureAccessibilityService) -> Unit) {
        val gate = AutomationControlState.checkExecutionAllowed(actionLabel)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            return
        }
        val service = GestureAccessibilityService.instance
        if (service == null || !isConnected) {
            GestureAccessibilityService.emitLog(
                "✕ Cannot run $actionLabel: Accessibility Service is not connected."
            )
            return
        }
        if (!delayBeforeRun) {
            block(service)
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
                GestureAccessibilityService.instance?.let(block)
            }
        }
    }

    val automationEnabled = isSettingEnabled && isConnected && !controlState.isExecutionBlocked

    Scaffold(
        containerColor = AmoledBg
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isTabletWide = maxWidth >= 720.dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = if (isTabletWide) 24.dp else 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "ANKITA AI",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = "Unified Android AI Assistant · Chat, Live Voice & Device Control",
                            fontSize = 13.sp,
                            color = TextSecondary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceSubtle)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "v${deviceHealth.appVersion}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = CyanAccent
                        )
                    }
                }

                // Visible Microphone / Capture / Safety Banner
                LiveActivityIndicatorBanner(
                    controlState = controlState,
                    liveVoice = liveVoice,
                    wakeRunning = wakeRunning
                )

                // Phase 1 Security Center + Device Health (side-by-side on tablets)
                ResponsiveDashboardPair(
                    isWideScreen = isTabletWide,
                    first = {
                        SecurityCenterCard(
                            controlState = controlState,
                            encryptedAtRest = storedCreds.encryptedAtRest,
                            encryptionStatus = storedCreds.encryptionStatus,
                            deviceId = storedCreds.deviceId,
                            onTogglePause = { paused ->
                                AutomationControlState.setPaused(paused)
                                if (paused) {
                                    WakeWordService.forcePauseForPauseAll(context)
                                }
                                GestureAccessibilityService.emitLog(
                                    if (paused) "⚠ All automation paused by user"
                                    else "✓ Automation resumed by user"
                                )
                                AutomationHistoryManager.record(
                                    action = if (paused) "pause_all" else "resume_all",
                                    source = "user",
                                    summary = if (paused) "Paused all automation" else "Resumed automation",
                                    status = AutomationStatus.EXECUTED
                                )
                            },
                            onEmergencyStop = { triggerEmergencyStopAll() },
                            onResumeFromEmergencyStop = {
                                AutomationControlState.clearEmergencyStop()
                                GestureAccessibilityService.emitLog("✓ Emergency Stop cleared by user")
                                AutomationHistoryManager.record(
                                    action = "emergency_resume",
                                    source = "user",
                                    summary = "Explicitly resumed after Emergency Stop",
                                    status = AutomationStatus.EXECUTED
                                )
                            },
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

            // 1. Live Service Status Card
            val serviceActive = isSettingEnabled && isConnected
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

            // Phase 1 Permission Center with clear per-permission rationale
            PermissionDashboardCard(
                permSnapshot = permSnapshot,
                onOpenOverlaySettings = { PermissionManager.openOverlaySettings(context) },
                onOpenBatterySettings = { PermissionManager.openBatteryOptimizationSettings(context) },
                onOpenAppInfo = { PermissionManager.openAppDetailsSettings(context) },
                onOpenNotificationListenerSettings = { PermissionManager.openNotificationListenerSettings(context) }
            )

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

            // Native Device Hardware Controls Card
            SectionCard(title = "Device Controls") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { runDeviceControl("set_flashlight") { it.setFlashlight("toggle") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Torch", color = CyanAccent, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("set_volume") { it.adjustDeviceVolume("down") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Vol -", color = TextPrimary, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("set_volume") { it.adjustDeviceVolume("up") } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Vol +", color = TextPrimary, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("set_volume") { it.adjustDeviceVolume("mute") } },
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
                        onClick = { runDeviceControl("open_notifications") { it.openNotificationsShade() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Alerts", color = TextPrimary, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("open_quick_settings") { it.openQuickSettingsShade() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Quick Set.", color = TextPrimary, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("take_screenshot") { it.takeDeviceScreenshot() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Shot", color = PurpleAccent, fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { runDeviceControl("lock_screen") { it.lockDeviceScreen() } },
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
                    onValueChange = { quickActionText = it },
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
                            runWithOptionalDelay("typeText") { it.typeText(quickActionText, submitSearch = false) }
                        },
                        enabled = automationEnabled && quickActionText.isNotBlank(),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Write", color = TextPrimary) }
                    OutlinedButton(
                        onClick = {
                            runWithOptionalDelay("search") { it.searchOnScreen(quickActionText) }
                        },
                        enabled = automationEnabled && quickActionText.isNotBlank(),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f)
                    ) { Text("Search", color = CyanAccent) }
                    OutlinedButton(
                        onClick = {
                            runWithOptionalDelay("clickText") { it.clickNodeByText(quickActionText) }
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
                        onCheckedChange = { delayBeforeRun = it },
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
                        onClick = { runWithOptionalDelay("scrollDown") { it.scrollDown() } },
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
                        onClick = { runWithOptionalDelay("scrollUp") { it.scrollUp() } },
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
                        onClick = { runWithOptionalDelay("Back") { it.performBack() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Back", color = TextPrimary) }
                    OutlinedButton(
                        onClick = { runWithOptionalDelay("Home") { it.performHome() } },
                        enabled = automationEnabled,
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.weight(1f)
                    ) { Text("Home", color = TextPrimary) }
                    OutlinedButton(
                        onClick = { runWithOptionalDelay("Recents") { it.performRecents() } },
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
                    NumberField("X", tapX, { tapX = it }, Modifier.weight(1f))
                    NumberField("Y", tapY, { tapY = it }, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val x = tapX.toFloatOrNull() ?: return@Button
                            val y = tapY.toFloatOrNull() ?: return@Button
                            runWithOptionalDelay("tap") { it.tap(x, y) }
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
                            runWithOptionalDelay("longPress") { it.longPress(x, y) }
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
                    NumberField("Start X", startX, { startX = it }, Modifier.weight(1f))
                    NumberField("Start Y", startY, { startY = it }, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NumberField("End X", endX, { endX = it }, Modifier.weight(1f))
                    NumberField("End Y", endY, { endY = it }, Modifier.weight(1f))
                }
                NumberField("Duration (ms)", durationMs, { durationMs = it }, Modifier.fillMaxWidth())
                Button(
                    onClick = {
                        val sx = startX.toFloatOrNull() ?: return@Button
                        val sy = startY.toFloatOrNull() ?: return@Button
                        val ex = endX.toFloatOrNull() ?: return@Button
                        val ey = endY.toFloatOrNull() ?: return@Button
                        val dur = durationMs.toLongOrNull() ?: 350L
                        runWithOptionalDelay("swipe") { it.swipe(sx, sy, ex, ey, dur) }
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
                        .clickable { testPadTaps++ },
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

            Spacer(Modifier.height(12.dp))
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
