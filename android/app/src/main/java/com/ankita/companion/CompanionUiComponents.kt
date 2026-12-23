package com.ankita.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val DashboardAmoledBg = Color(0xFF05070D)
internal val DashboardSurfaceCard = Color(0xFF0B101B)
internal val DashboardSurfaceSubtle = Color(0xFF121A2B)
internal val DashboardBorderHairline = Color(0xFF1E2940)
internal val DashboardCyan = Color(0xFF22D3EE)
internal val DashboardPurple = Color(0xFFA855F7)
internal val DashboardTextPrimary = Color(0xFFEDF2FA)
internal val DashboardTextSecondary = Color(0xFF94A3B8)
internal val DashboardSuccess = Color(0xFF10B981)
internal val DashboardAmber = Color(0xFFF59E0B)
internal val DashboardDanger = Color(0xFFEF4444)
internal val DashboardDangerText = Color(0xFFF87171)

@Composable
internal fun ResponsiveDashboardPair(
    isWideScreen: Boolean,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit
) {
    if (isWideScreen) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(modifier = Modifier.weight(1f)) { first() }
            Box(modifier = Modifier.weight(1f)) { second() }
        }
    } else {
        first()
        second()
    }
}

@Composable
internal fun DashboardCard(
    title: String,
    borderColor: Color = DashboardBorderHairline,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DashboardSurfaceCard),
        border = BorderStroke(1.dp, borderColor),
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
                    color = DashboardTextPrimary
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
internal fun LiveActivityIndicatorBanner(
    controlState: AutomationControlSnapshot,
    liveVoice: LiveVoiceSnapshot,
    wakeRunning: Boolean
) {
    val micActive = (liveVoice.sessionActive && !liveVoice.muted && !liveVoice.paused) || wakeRunning
    val showBanner = controlState.emergencyStopped ||
        controlState.paused ||
        micActive ||
        liveVoice.overlayVisible

    if (!showBanner) return

    val (bgColor, borderColor, dotColor, label) = when {
        controlState.emergencyStopped -> Quad(
            DashboardDanger.copy(alpha = 0.14f),
            DashboardDanger.copy(alpha = 0.65f),
            DashboardDanger,
            "EMERGENCY STOP ACTIVE — All automation blocked. Tap Resume in Security Center to re-enable."
        )
        controlState.paused -> Quad(
            DashboardAmber.copy(alpha = 0.14f),
            DashboardAmber.copy(alpha = 0.6f),
            DashboardAmber,
            "Automation Paused — Status & diagnostics stay online; device actions are blocked."
        )
        micActive -> Quad(
            DashboardCyan.copy(alpha = 0.12f),
            DashboardCyan.copy(alpha = 0.55f),
            DashboardCyan,
            buildString {
                append("Microphone Active")
                if (liveVoice.sessionActive) append(" · Live Overlay: ${liveVoice.state.name}")
                else if (wakeRunning) append(" · Local Standby On")
                if (liveVoice.overlayVisible) append(" · Bubble Visible")
            }
        )
        else -> Quad(
            DashboardPurple.copy(alpha = 0.12f),
            DashboardPurple.copy(alpha = 0.5f),
            DashboardPurple,
            "Floating Bubble Visible (${liveVoice.state.name})"
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = when {
                controlState.emergencyStopped -> Icons.Default.StopCircle
                controlState.paused -> Icons.Default.PauseCircle
                else -> Icons.Default.Mic
            },
            contentDescription = null,
            tint = dotColor,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (controlState.emergencyStopped) DashboardDangerText else DashboardTextPrimary,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(borderColor)
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
internal fun SecurityCenterCard(
    controlState: AutomationControlSnapshot,
    encryptedAtRest: Boolean,
    encryptionStatus: String,
    deviceId: String,
    onTogglePause: (Boolean) -> Unit,
    onEmergencyStop: () -> Unit,
    onResumeFromEmergencyStop: () -> Unit,
    onRevokeAndClear: () -> Unit
) {
    var showRevokeDialog by remember { mutableStateOf(false) }

    val cardBorder = when {
        controlState.emergencyStopped -> DashboardDanger.copy(alpha = 0.7f)
        controlState.paused -> DashboardAmber.copy(alpha = 0.55f)
        else -> DashboardBorderHairline
    }

    DashboardCard(
        title = "Security Center & Safety Controls",
        borderColor = cardBorder,
        trailing = {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = if (controlState.emergencyStopped) DashboardDanger else DashboardCyan,
                modifier = Modifier.size(18.dp)
            )
        }
    ) {
        // Storage & Device Identity status
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(DashboardSurfaceSubtle)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = if (encryptedAtRest) DashboardSuccess else DashboardAmber,
                modifier = Modifier.size(16.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = encryptionStatus,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (encryptedAtRest) DashboardSuccess else DashboardAmber
                )
                Text(
                    text = "Device ID: ${PairingCredentialUtils.maskDeviceId(deviceId)} · Local credentials never logged",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = DashboardTextSecondary
                )
            }
        }

        // Pause All Automation switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Pause All Automation",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = DashboardTextPrimary
                )
                Text(
                    text = if (controlState.paused) {
                        "Paused — local and remote actions are blocked."
                    } else {
                        "Blocks device actions while keeping diagnostics online."
                    },
                    fontSize = 11.sp,
                    color = if (controlState.paused) DashboardAmber else DashboardTextSecondary
                )
            }
            Switch(
                checked = controlState.paused,
                enabled = !controlState.emergencyStopped,
                onCheckedChange = onTogglePause,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = DashboardAmoledBg,
                    checkedTrackColor = DashboardAmber
                )
            )
        }

        // Emergency Stop / Explicit Resume button
        if (controlState.emergencyStopped) {
            Button(
                onClick = onResumeFromEmergencyStop,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DashboardSuccess,
                    contentColor = DashboardAmoledBg
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Resume After Emergency Stop", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            }
        } else {
            Button(
                onClick = onEmergencyStop,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DashboardDanger,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Emergency Stop", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }

        // Revoke Connection & Clear Local Data
        OutlinedButton(
            onClick = { showRevokeDialog = true },
            border = BorderStroke(1.dp, DashboardDanger.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                Icons.Default.DeleteForever,
                contentDescription = null,
                tint = DashboardDangerText,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Revoke Connection & Clear Local Data",
                color = DashboardDangerText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    if (showRevokeDialog) {
        AlertDialog(
            onDismissRequest = { showRevokeDialog = false },
            containerColor = DashboardSurfaceCard,
            title = {
                Text(
                    "Revoke & Clear Local Data?",
                    color = DashboardTextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    "This disconnects the bridge, stops active voice sessions, cancels pending confirmations, deletes your encrypted pairing URL/code, and clears local logs and history.",
                    color = DashboardTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRevokeDialog = false
                        onRevokeAndClear()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DashboardDanger,
                        contentColor = Color.White
                    )
                ) {
                    Text("Revoke & Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRevokeDialog = false }) {
                    Text("Cancel", color = DashboardTextSecondary)
                }
            }
        )
    }
}

@Composable
internal fun DeviceHealthCard(
    health: DeviceHealthSnapshot,
    onRefresh: () -> Unit
) {
    DashboardCard(
        title = "Device Health",
        trailing = {
            IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "Refresh device health",
                    tint = DashboardCyan,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val batteryPct = health.batteryPercent
            HealthStatTile(
                label = "Battery",
                value = batteryPct?.let {
                    "$it%${if (health.isCharging) " ⚡" else ""}"
                } ?: "N/A",
                sub = health.temperatureC?.let { "${it}°C" } ?: "—",
                accent = when {
                    batteryPct == null -> DashboardTextSecondary
                    batteryPct <= 20 && !health.isCharging -> DashboardDangerText
                    health.isCharging -> DashboardSuccess
                    else -> DashboardCyan
                },
                modifier = Modifier.weight(1f)
            )
            HealthStatTile(
                label = "Network",
                value = health.networkStatus,
                sub = "API ${health.sdkInt}",
                accent = if (health.networkStatus == "Offline") DashboardAmber else DashboardSuccess,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HealthStatTile(
                label = "RAM Used",
                value = if (health.ramUsedGb != null && health.ramTotalGb != null) {
                    "${health.ramUsedGb}/${health.ramTotalGb} GB"
                } else "Unavailable",
                sub = health.model.take(18),
                accent = DashboardPurple,
                modifier = Modifier.weight(1f)
            )
            HealthStatTile(
                label = "Storage Free",
                value = if (health.storageFreeGb != null && health.storageTotalGb != null) {
                    "${health.storageFreeGb}/${health.storageTotalGb} GB"
                } else "Unavailable",
                sub = "Android ${health.androidRelease}",
                accent = DashboardCyan,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = "App v${health.appVersion} · Screen ${health.screenResolution}\n" +
                "Services: Accessibility ${if (health.accessibilityBound) "ON" else "OFF"} · " +
                "Local Bridge ${if (health.localBridgeRunning) "ON" else "OFF"} · " +
                "Voice ${if (health.voiceServiceRunning) "ON" else "OFF"}",
            fontSize = 10.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = DashboardTextSecondary
        )
    }
}

@Composable
private fun HealthStatTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(DashboardSurfaceSubtle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(text = label, fontSize = 10.sp, color = DashboardTextSecondary)
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = accent
        )
        Text(text = sub, fontSize = 10.sp, color = DashboardTextSecondary)
    }
}

@Composable
internal fun PermissionDashboardCard(
    permSnapshot: PermissionSnapshot,
    onOpenOverlaySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit
) {
    DashboardCard(title = "Permission Center (API ${permSnapshot.sdkInt})") {
        PermissionRow(
            name = "Microphone",
            granted = permSnapshot.recordAudioGranted,
            rationale = "Needed only when you start Voice or Live Overlay."
        )
        PermissionRow(
            name = "Notifications",
            granted = permSnapshot.postNotificationsGranted,
            rationale = "Shows visible indicator while voice session is active."
        )
        PermissionRow(
            name = "Accessibility",
            granted = permSnapshot.accessibilityBound,
            statusOverride = if (!permSnapshot.accessibilityBound && permSnapshot.accessibilityEnabled) {
                "Toggle OFF/ON"
            } else null,
            rationale = "Required for user-requested taps, scrolls, and local bridge."
        )
        PermissionRow(
            name = "Floating Overlay",
            granted = permSnapshot.overlayGranted,
            rationale = "Displays the draggable ANKITA bubble over other apps."
        )
        PermissionRow(
            name = "Battery Unrestricted",
            granted = permSnapshot.ignoringBatteryOptimizations,
            rationale = "Prevents HyperOS / Android from killing active voice."
        )
        PermissionRow(
            name = "Notification Reader",
            granted = permSnapshot.notificationListenerGranted,
            statusOverride = if (!permSnapshot.notificationListenerGranted) "Optional · Off" else null,
            rationale = "Reserved for opt-in notification summaries (Phase 6)."
        )

        Spacer(Modifier.height(2.dp))
        Text(
            text = permSnapshot.foregroundServiceNotice,
            fontSize = 11.sp,
            color = DashboardAmber
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onOpenOverlaySettings,
                border = BorderStroke(1.dp, DashboardCyan.copy(alpha = 0.5f)),
                modifier = Modifier.weight(1f)
            ) { Text("Overlay", color = DashboardCyan, fontSize = 11.sp) }
            OutlinedButton(
                onClick = onOpenBatterySettings,
                border = BorderStroke(1.dp, DashboardBorderHairline),
                modifier = Modifier.weight(1f)
            ) { Text("Battery", color = DashboardTextPrimary, fontSize = 11.sp) }
            OutlinedButton(
                onClick = onOpenAppInfo,
                border = BorderStroke(1.dp, DashboardBorderHairline),
                modifier = Modifier.weight(1f)
            ) { Text("App Info", color = DashboardTextPrimary, fontSize = 11.sp) }
        }
        OutlinedButton(
            onClick = onOpenNotificationListenerSettings,
            border = BorderStroke(1.dp, DashboardBorderHairline),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Notification Access Settings (Optional)", color = DashboardTextSecondary, fontSize = 11.sp) }
    }
}

@Composable
private fun PermissionRow(
    name: String,
    granted: Boolean,
    rationale: String,
    statusOverride: String? = null
) {
    val badgeText = statusOverride ?: if (granted) "Granted" else "Off"
    val badgeColor = when {
        granted -> DashboardSuccess
        statusOverride?.contains("Optional") == true -> DashboardTextSecondary
        else -> DashboardAmber
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(DashboardSurfaceSubtle)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(badgeColor)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = DashboardTextPrimary)
            Text(text = rationale, fontSize = 10.sp, color = DashboardTextSecondary)
        }
        Text(
            text = badgeText,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = badgeColor
        )
    }
}

@Composable
internal fun ConnectionDiagnosticsPanel(
    diagnostics: BridgeDiagnostics,
    storedPairCode: String,
    localBridgeRunning: Boolean,
    localBrowserConnected: Boolean
) {
    val lastOkLabel = remember(diagnostics.lastSuccessAtMs) {
        if (diagnostics.lastSuccessAtMs > 0L) {
            SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(diagnostics.lastSuccessAtMs))
        } else {
            "Never"
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(DashboardSurfaceSubtle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = "Connection Diagnostics",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = DashboardCyan
        )
        Text(
            text = "Local: ${if (localBridgeRunning) "Listening (127.0.0.1:8765)" else "Stopped"} · Browser: ${if (localBrowserConnected) "Active" else "Idle"}\n" +
                "Host: ${diagnostics.baseUrlHost} · Pair: ${PairingCredentialUtils.maskPairCode(storedPairCode)}\n" +
                "Last HTTP: ${diagnostics.lastHttpCode?.toString() ?: "—"} · Last OK: $lastOkLabel · Retries: ${diagnostics.retryAttempt}\n" +
                "Commands: ${diagnostics.commandsExecuted} ok · ${diagnostics.commandsRejected} blocked/err" +
                if (diagnostics.lastError.isNotBlank()) "\nLast error: ${diagnostics.lastError}" else "",
            fontSize = 10.sp,
            lineHeight = 15.sp,
            fontFamily = FontFamily.Monospace,
            color = DashboardTextSecondary
        )
    }
}
