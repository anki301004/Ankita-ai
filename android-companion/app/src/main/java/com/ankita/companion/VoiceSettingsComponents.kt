package com.ankita.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Curated voice metadata mirroring the existing backend `/api/voices` catalog.
 */
data class VoiceOption(
    val id: String,
    val label: String
)

/**
 * Real-time summary displayed in the Live Voice Dashboard card (zero hardcoded fake status).
 */
data class VoiceDashboardStatus(
    val stateLabel: String,
    val recognitionLanguageLabel: String,
    val ttsProviderLabel: String,
    val hindiVoiceLabel: String,
    val micPermissionLabel: String,
    val sessionStatusLabel: String,
    val autoSleepLabel: String,
    val controlGateLabel: String,
    val fallbackDetail: String?
)

/**
 * Pure-JVM helpers for validating [VoiceSettings], formatting UI labels,
 * and computing honest dashboard status & control-enablement states.
 */
object VoiceDashboardHelper {
    val CURATED_VOICE_OPTIONS: List<VoiceOption> = listOf(
        VoiceOption("Kore", "Kore · Warm"),
        VoiceOption("Zephyr", "Zephyr · Bright"),
        VoiceOption("Aoede", "Aoede · Calm"),
        VoiceOption("Leda", "Leda · Soft"),
        VoiceOption("Puck", "Puck · Lively"),
        VoiceOption("Charon", "Charon · Deep"),
        VoiceOption("Fenrir", "Fenrir · Bold"),
        VoiceOption("Orus", "Orus · Steady")
    )

    val IDLE_TIMEOUT_OPTIONS_MS: List<Long> = listOf(
        15_000L,
        30_000L,
        60_000L,
        120_000L,
        300_000L,
        600_000L
    )

    fun formatIdleTimeoutLabel(ms: Long): String = when {
        ms < 60_000L -> "${(ms / 1_000L).coerceAtLeast(1L)}s"
        ms % 60_000L == 0L -> "${ms / 60_000L} min"
        else -> "${ms / 1_000L}s"
    }

    fun formatMultiplierLabel(value: Float): String =
        String.format(Locale.US, "%.2fx", value).replace(".00x", ".0x")

    fun snapStep(raw: Float, step: Float = 0.05f): Float =
        ((raw / step).roundToInt() * step)

    fun validateAndNormalize(settings: VoiceSettings): VoiceSettings =
        VoiceSettings(
            recognitionLanguage = settings.recognitionLanguage,
            ttsMode = settings.ttsMode,
            voiceName = VoicePreferencesStore.sanitizeVoiceName(settings.voiceName),
            speechRate = VoicePreferencesStore.clampSpeechRate(snapStep(settings.speechRate)),
            pitch = VoicePreferencesStore.clampPitch(snapStep(settings.pitch)),
            bargeInMode = settings.bargeInMode,
            idleTimeoutMs = VoicePreferencesStore.clampIdleTimeoutMs(settings.idleTimeoutMs)
        )

    fun canStartListening(controlState: AutomationControlSnapshot): Boolean =
        !controlState.isExecutionBlocked

    fun canUnmuteOrResume(controlState: AutomationControlSnapshot): Boolean =
        !controlState.isExecutionBlocked

    fun buildStatusSummary(
        liveVoice: LiveVoiceSnapshot,
        settings: VoiceSettings,
        diagnostics: VoiceRuntimeDiagnostics,
        micGranted: Boolean,
        wakeRunning: Boolean,
        controlState: AutomationControlSnapshot
    ): VoiceDashboardStatus {
        val provider = when {
            controlState.emergencyStopped -> "Blocked (Emergency Stop)"
            diagnostics.inQuotaCooldown -> "Local Fallback (Quota Cooldown)"
            settings.ttsMode == VoiceTtsMode.LOCAL_ONLY -> "On-Device Only (${diagnostics.currentTtsProvider})"
            diagnostics.currentTtsProvider.isNotBlank() && diagnostics.currentTtsProvider != "Idle" ->
                diagnostics.currentTtsProvider
            else -> settings.ttsMode.displayLabel
        }

        val sessionStatus = when {
            controlState.emergencyStopped -> "Blocked by Emergency Stop"
            controlState.paused -> "Paused All active"
            diagnostics.autoSleeping -> "Auto-Sleeping"
            liveVoice.sessionActive -> "Active (${liveVoice.state.name})"
            wakeRunning -> "Standby Service Running"
            else -> "Inactive"
        }

        val autoSleepLabel = if (diagnostics.autoSleeping) {
            "Auto-Sleeping (Tap Resume)"
        } else {
            "After ${formatIdleTimeoutLabel(settings.idleTimeoutMs)} idle"
        }

        val gateLabel = when {
            controlState.emergencyStopped -> "EMERGENCY STOP"
            controlState.paused -> "PAUSED ALL"
            else -> "READY"
        }

        return VoiceDashboardStatus(
            stateLabel = liveVoice.state.name,
            recognitionLanguageLabel = settings.recognitionLanguage.displayLabel,
            ttsProviderLabel = provider,
            hindiVoiceLabel = diagnostics.hindiVoiceStatus,
            micPermissionLabel = if (micGranted) "Granted" else "Permission Required",
            sessionStatusLabel = sessionStatus,
            autoSleepLabel = autoSleepLabel,
            controlGateLabel = gateLabel,
            fallbackDetail = diagnostics.fallbackReason
        )
    }

    /**
     * Clears in-memory conversation history, last heard transcript, and last spoken reply
     * across shared state stores without touching disk or credentials.
     */
    fun clearInMemoryVoiceHistory() {
        LiveVoiceStateStore.clearHistory()
        LiveVoiceStateStore.update { it.copy(lastUserText = "", lastAssistantText = "") }
        VoiceSessionManager.recordTranscript("")
        VoiceSessionManager.recordReply("")
    }
}

@Composable
internal fun LiveVoiceStatusCard(
    isWideScreen: Boolean,
    liveVoice: LiveVoiceSnapshot,
    settings: VoiceSettings,
    diagnostics: VoiceRuntimeDiagnostics,
    micGranted: Boolean,
    wakeRunning: Boolean,
    controlState: AutomationControlSnapshot,
    historyFeedback: String?,
    settingsExpanded: Boolean,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onToggleMute: () -> Unit,
    onTogglePause: () -> Unit,
    onEndSession: () -> Unit,
    onClearHistory: () -> Unit,
    onToggleSettings: () -> Unit
) {
    var showClearDialog by remember { mutableStateOf(false) }
    val summary = VoiceDashboardHelper.buildStatusSummary(
        liveVoice = liveVoice,
        settings = settings,
        diagnostics = diagnostics,
        micGranted = micGranted,
        wakeRunning = wakeRunning,
        controlState = controlState
    )

    val stateColor = when (liveVoice.state) {
        LiveVoiceState.LISTENING -> DashboardCyan
        LiveVoiceState.SPEAKING -> DashboardPurple
        LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING -> DashboardAmber
        LiveVoiceState.ERROR -> DashboardDangerText
        LiveVoiceState.INTERRUPTED -> DashboardAmber
        LiveVoiceState.MUTED, LiveVoiceState.PAUSED, LiveVoiceState.ENDED, LiveVoiceState.IDLE -> DashboardTextSecondary
    }

    val isSpeakingOrListening = liveVoice.state == LiveVoiceState.LISTENING ||
        liveVoice.state == LiveVoiceState.SPEAKING ||
        liveVoice.state == LiveVoiceState.THINKING

    DashboardCard(
        title = "Live Voice Intelligence & Controls",
        borderColor = when {
            controlState.emergencyStopped -> DashboardDanger.copy(alpha = 0.65f)
            liveVoice.state == LiveVoiceState.ERROR -> DashboardDanger.copy(alpha = 0.55f)
            liveVoice.sessionActive -> DashboardCyan.copy(alpha = 0.5f)
            else -> DashboardBorderHairline
        },
        trailing = {
            Text(
                text = "● ${summary.stateLabel}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = stateColor,
                modifier = Modifier.semantics {
                    contentDescription = "Voice session state is ${summary.stateLabel}"
                }
            )
        }
    ) {
        Text(
            text = liveVoice.statusDetail,
            fontSize = 12.sp,
            color = if (liveVoice.state == LiveVoiceState.ERROR) DashboardDangerText else DashboardTextPrimary
        )

        // Responsive telemetry grid (real values only)
        if (isWideScreen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VoiceStatusTile("Recognition Language", summary.recognitionLanguageLabel, DashboardCyan)
                    VoiceStatusTile("TTS Provider", summary.ttsProviderLabel, if (diagnostics.inQuotaCooldown) DashboardAmber else DashboardPurple)
                    VoiceStatusTile("Hindi Voice (hi-IN)", summary.hindiVoiceLabel, if (summary.hindiVoiceLabel.startsWith("Available")) DashboardSuccess else DashboardTextSecondary)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VoiceStatusTile("Microphone Permission", summary.micPermissionLabel, if (micGranted) DashboardSuccess else DashboardDangerText)
                    VoiceStatusTile("Voice Session", summary.sessionStatusLabel, if (controlState.isExecutionBlocked) DashboardAmber else DashboardTextPrimary)
                    VoiceStatusTile("Auto-Sleep", summary.autoSleepLabel, if (diagnostics.autoSleeping) DashboardAmber else DashboardTextSecondary)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                VoiceStatusTile("Recognition Language", summary.recognitionLanguageLabel, DashboardCyan)
                VoiceStatusTile("TTS Provider", summary.ttsProviderLabel, if (diagnostics.inQuotaCooldown) DashboardAmber else DashboardPurple)
                VoiceStatusTile("Hindi Voice (hi-IN)", summary.hindiVoiceLabel, if (summary.hindiVoiceLabel.startsWith("Available")) DashboardSuccess else DashboardTextSecondary)
                VoiceStatusTile("Microphone Permission", summary.micPermissionLabel, if (micGranted) DashboardSuccess else DashboardDangerText)
                VoiceStatusTile("Voice Session", summary.sessionStatusLabel, if (controlState.isExecutionBlocked) DashboardAmber else DashboardTextPrimary)
                VoiceStatusTile("Auto-Sleep", summary.autoSleepLabel, if (diagnostics.autoSleeping) DashboardAmber else DashboardTextSecondary)
            }
        }

        if (!summary.fallbackDetail.isNullOrBlank()) {
            Text(
                text = "TTS Note: ${summary.fallbackDetail}",
                fontSize = 11.sp,
                color = DashboardAmber
            )
        }
        if (!liveVoice.errorMessage.isNullOrBlank()) {
            Text(
                text = "Error: ${liveVoice.errorMessage}",
                fontSize = 11.sp,
                color = DashboardDangerText
            )
        }
        if (!micGranted) {
            Text(
                text = "Microphone permission is required for listening. Tap Start Listening to grant access.",
                fontSize = 11.sp,
                color = DashboardAmber
            )
        }
        if (historyFeedback != null) {
            Text(
                text = historyFeedback,
                fontSize = 11.sp,
                color = DashboardSuccess
            )
        }

        // Primary controls row: Start Listening | Stop Listening
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onStartListening,
                enabled = VoiceDashboardHelper.canStartListening(controlState),
                colors = ButtonDefaults.buttonColors(
                    containerColor = DashboardCyan,
                    contentColor = DashboardAmoledBg
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .semantics { contentDescription = "Start listening for voice command" }
            ) {
                Text("Start Listening", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onStopListening,
                enabled = isSpeakingOrListening || liveVoice.sessionActive || wakeRunning,
                border = BorderStroke(1.dp, DashboardAmber.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .semantics { contentDescription = "Stop listening and interrupt current speech" }
            ) {
                Text("Stop Listening", fontSize = 12.sp, color = DashboardAmber)
            }
        }

        // Secondary controls row: Mute/Unmute | Pause/Resume | End Session
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onToggleMute,
                enabled = liveVoice.sessionActive && (!liveVoice.muted || VoiceDashboardHelper.canUnmuteOrResume(controlState)),
                border = BorderStroke(1.dp, DashboardBorderHairline),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .semantics {
                        contentDescription = if (liveVoice.muted) "Unmute microphone" else "Mute microphone"
                    }
            ) {
                Text(
                    text = if (liveVoice.muted) "Unmute" else "Mute",
                    fontSize = 11.sp,
                    color = DashboardTextPrimary
                )
            }
            OutlinedButton(
                onClick = onTogglePause,
                enabled = liveVoice.sessionActive && (!liveVoice.paused || VoiceDashboardHelper.canUnmuteOrResume(controlState)),
                border = BorderStroke(1.dp, DashboardBorderHairline),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .semantics {
                        contentDescription = if (liveVoice.paused) "Resume voice session" else "Pause voice session"
                    }
            ) {
                Text(
                    text = if (liveVoice.paused) "Resume" else "Pause",
                    fontSize = 11.sp,
                    color = DashboardTextPrimary
                )
            }
            OutlinedButton(
                onClick = onEndSession,
                enabled = liveVoice.sessionActive || wakeRunning,
                border = BorderStroke(1.dp, DashboardDanger.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .semantics { contentDescription = "End voice session" }
            ) {
                Text("End Session", fontSize = 11.sp, color = DashboardDangerText)
            }
        }

        // Utility row: Clear Voice History | Open/Hide Voice Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { showClearDialog = true },
                border = BorderStroke(1.dp, DashboardBorderHairline),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .semantics { contentDescription = "Clear in-memory voice conversation history" }
            ) {
                Text("Clear History (${liveVoice.historyCount})", fontSize = 11.sp, color = DashboardTextSecondary)
            }
            OutlinedButton(
                onClick = onToggleSettings,
                border = BorderStroke(1.dp, DashboardPurple.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .semantics {
                        contentDescription = if (settingsExpanded) "Hide voice settings" else "Open voice settings"
                    }
            ) {
                Text(
                    text = if (settingsExpanded) "Hide Settings" else "Voice Settings",
                    fontSize = 11.sp,
                    color = DashboardPurple
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = DashboardSurfaceCard,
            title = { Text("Clear Voice History?", color = DashboardTextPrimary) },
            text = {
                Text(
                    "Clears the in-memory voice conversation history, last heard transcript, and last spoken reply. Raw microphone and spoken audio are never stored on disk.",
                    color = DashboardTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearDialog = false
                    onClearHistory()
                }) {
                    Text("Clear", color = DashboardDangerText, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel", color = DashboardTextSecondary)
                }
            }
        )
    }
}

@Composable
internal fun VoiceSettingsCard(
    settings: VoiceSettings,
    diagnostics: VoiceRuntimeDiagnostics,
    liveVoice: LiveVoiceSnapshot,
    micGranted: Boolean,
    feedbackMessage: String?,
    onSaveSettings: (VoiceSettings) -> Unit,
    onResetDefaults: () -> Unit
) {
    DashboardCard(
        title = "Voice Settings (Saved Locally)",
        borderColor = DashboardPurple.copy(alpha = 0.45f)
    ) {
        // 1. Recognition Language
        SettingSectionLabel("Recognition Language")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VoiceRecognitionLanguage.entries.forEach { lang ->
                val shortLabel = when (lang) {
                    VoiceRecognitionLanguage.AUTO -> "Auto"
                    VoiceRecognitionLanguage.ENGLISH_IN -> "English"
                    VoiceRecognitionLanguage.HINDI_IN -> "Hindi"
                }
                SelectableOptionButton(
                    label = shortLabel,
                    selected = settings.recognitionLanguage == lang,
                    accentColor = DashboardCyan,
                    description = "Set recognition language to ${lang.displayLabel}",
                    onClick = { onSaveSettings(settings.copy(recognitionLanguage = lang)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. TTS Provider Mode
        SettingSectionLabel("TTS Provider")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VoiceTtsMode.entries.forEach { mode ->
                val shortLabel = when (mode) {
                    VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK -> "Cloud + Fallback"
                    VoiceTtsMode.LOCAL_ONLY -> "Local Only"
                }
                SelectableOptionButton(
                    label = shortLabel,
                    selected = settings.ttsMode == mode,
                    accentColor = DashboardPurple,
                    description = "Set TTS provider mode to ${mode.displayLabel}",
                    onClick = { onSaveSettings(settings.copy(ttsMode = mode)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 3. Curated Voice Selection (matching backend /api/voices)
        SettingSectionLabel("Cloud Voice (Selected: ${settings.voiceName})")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VoiceDashboardHelper.CURATED_VOICE_OPTIONS.chunked(4).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowOptions.forEach { option ->
                        SelectableOptionButton(
                            label = option.id,
                            selected = settings.voiceName == option.id,
                            accentColor = DashboardCyan,
                            description = "Select voice ${option.label}",
                            onClick = { onSaveSettings(settings.copy(voiceName = option.id)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 4. Speech Rate Slider (draft state avoids disk commits on every drag frame)
        var draftRate by remember(settings.speechRate) { mutableStateOf(settings.speechRate) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingSectionLabel("Speech Rate")
            Text(
                text = VoiceDashboardHelper.formatMultiplierLabel(draftRate),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = DashboardCyan
            )
        }
        Slider(
            value = draftRate,
            onValueChange = { next ->
                draftRate = VoicePreferencesStore.clampSpeechRate(VoiceDashboardHelper.snapStep(next))
            },
            onValueChangeFinished = {
                onSaveSettings(settings.copy(speechRate = draftRate))
            },
            valueRange = VoicePreferencesStore.MIN_SPEECH_RATE..VoicePreferencesStore.MAX_SPEECH_RATE,
            colors = SliderDefaults.colors(
                thumbColor = DashboardCyan,
                activeTrackColor = DashboardCyan,
                inactiveTrackColor = DashboardBorderHairline
            ),
            modifier = Modifier.semantics { contentDescription = "Adjust speech rate" }
        )

        // 5. Speech Pitch Slider (draft state avoids disk commits on every drag frame)
        var draftPitch by remember(settings.pitch) { mutableStateOf(settings.pitch) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingSectionLabel("Speech Pitch")
            Text(
                text = VoiceDashboardHelper.formatMultiplierLabel(draftPitch),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = DashboardPurple
            )
        }
        Slider(
            value = draftPitch,
            onValueChange = { next ->
                draftPitch = VoicePreferencesStore.clampPitch(VoiceDashboardHelper.snapStep(next))
            },
            onValueChangeFinished = {
                onSaveSettings(settings.copy(pitch = draftPitch))
            },
            valueRange = VoicePreferencesStore.MIN_PITCH..VoicePreferencesStore.MAX_PITCH,
            colors = SliderDefaults.colors(
                thumbColor = DashboardPurple,
                activeTrackColor = DashboardPurple,
                inactiveTrackColor = DashboardBorderHairline
            ),
            modifier = Modifier.semantics { contentDescription = "Adjust speech pitch" }
        )

        // 6. Barge-In Mode
        SettingSectionLabel("Barge-In Interruption Mode")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VoiceBargeInMode.entries.forEach { mode ->
                val shortLabel = when (mode) {
                    VoiceBargeInMode.BUTTON_AND_HEADSET -> "Btn + Headset"
                    VoiceBargeInMode.BUTTON_ONLY -> "Button Only"
                    VoiceBargeInMode.HANDS_FREE_AEC -> "Hands-Free*"
                }
                SelectableOptionButton(
                    label = shortLabel,
                    selected = settings.bargeInMode == mode,
                    accentColor = DashboardCyan,
                    description = "Set barge-in mode to ${mode.displayLabel}",
                    onClick = { onSaveSettings(settings.copy(bargeInMode = mode)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (settings.bargeInMode == VoiceBargeInMode.HANDS_FREE_AEC) {
            Text(
                text = "*Hardware echo cancellation is not guaranteed on Android SpeechRecognizer; post-TTS echo guard stays active.",
                fontSize = 10.sp,
                color = DashboardAmber
            )
        }

        // 7. Idle Auto-Sleep Timeout
        SettingSectionLabel("Idle Auto-Sleep Timeout")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            VoiceDashboardHelper.IDLE_TIMEOUT_OPTIONS_MS.forEach { timeoutMs ->
                SelectableOptionButton(
                    label = VoiceDashboardHelper.formatIdleTimeoutLabel(timeoutMs),
                    selected = settings.idleTimeoutMs == timeoutMs,
                    accentColor = DashboardPurple,
                    description = "Set idle auto-sleep timeout to ${VoiceDashboardHelper.formatIdleTimeoutLabel(timeoutMs)}",
                    onClick = { onSaveSettings(settings.copy(idleTimeoutMs = timeoutMs)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Honest runtime status footer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(DashboardSurfaceSubtle)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text("TTS Provider: ${diagnostics.currentTtsProvider}", fontSize = 11.sp, color = DashboardTextSecondary)
            Text("Hindi Voice: ${diagnostics.hindiVoiceStatus}", fontSize = 11.sp, color = DashboardTextSecondary)
            Text(
                "Mic: ${if (micGranted) "Granted" else "Permission missing"} · Session: ${liveVoice.state.name}",
                fontSize = 11.sp,
                color = DashboardTextSecondary
            )
        }

        if (feedbackMessage != null) {
            Text(
                text = feedbackMessage,
                fontSize = 11.sp,
                color = if (feedbackMessage.startsWith("Failed")) DashboardDangerText else DashboardSuccess
            )
        }

        OutlinedButton(
            onClick = onResetDefaults,
            border = BorderStroke(1.dp, DashboardBorderHairline),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .semantics { contentDescription = "Reset voice settings to defaults" }
        ) {
            Text("Reset Voice Settings to Defaults", fontSize = 11.sp, color = DashboardTextSecondary)
        }
    }
}

@Composable
private fun SettingSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = DashboardTextSecondary
    )
}

@Composable
private fun SelectableOptionButton(
    label: String,
    selected: Boolean,
    accentColor: Color,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, if (selected) accentColor else DashboardBorderHairline),
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) accentColor.copy(alpha = 0.16f) else Color.Transparent,
            contentColor = if (selected) accentColor else DashboardTextSecondary
        ),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        modifier = modifier
            .heightIn(min = 40.dp)
            .semantics { contentDescription = description }
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
private fun VoiceStatusTile(
    label: String,
    value: String,
    valueColor: Color
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(DashboardSurfaceSubtle)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(text = label, fontSize = 10.sp, color = DashboardTextSecondary)
        Text(text = value, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}
