package com.ankita.companion

import android.app.Application
import android.content.Context
import com.ankita.companion.ui.AnkitaApiClientHolder
import com.ankita.companion.ui.AnkitaChatControllerHolder

/**
 * Process-scoped Application host for the unified ANKITA AI Android app (`:app`).
 *
 * Owns:
 * - Token-fenced registration of [VoiceControlHost] with `:companion` ([VoiceControlHostRegistry]).
 * - Clean lifecycle decoupling from `MainActivity` recreation/rotation.
 */
class AnkitaApplication : Application() {

    private var voiceHostToken: Long = -1L

    override fun onCreate() {
        super.onCreate()
        voiceHostToken = VoiceControlHostRegistry.register(AppVoiceControlHost())
    }

    override fun onTerminate() {
        val token = voiceHostToken
        if (token >= 0L) {
            VoiceControlHostRegistry.beginShutdown(token)
            VoiceControlHostRegistry.unregister(token)
            voiceHostToken = -1L
        }
        AnkitaChatControllerHolder.shutdown()
        AnkitaApiClientHolder.shutdown()
        super.onTerminate()
    }

    private class AppVoiceControlHost : VoiceControlHost {
        override fun isVoiceServiceRunning(): Boolean = WakeWordService.isRunning.value

        override fun getVoiceStateSnapshot(context: Context): VoiceHostStateSnapshot {
            val snap = LiveVoiceStateStore.snapshot.value
            return VoiceHostStateSnapshot(
                state = snap.state.name,
                sessionActive = snap.sessionActive,
                muted = snap.muted,
                paused = snap.paused,
                overlayVisible = snap.overlayVisible,
                overlayExpanded = snap.overlayExpanded,
                overlayPermission = PermissionManager.canDrawOverlays(context),
                activeProvider = snap.activeProvider,
                statusDetail = snap.statusDetail,
                lastUserText = snap.lastUserText,
                lastAssistantText = snap.lastAssistantText,
                historyCount = snap.historyCount,
                errorMessage = snap.errorMessage
            )
        }

        override fun handleVoiceControl(context: Context, command: String, lang: String): ActionResult {
            return when (command) {
                "start" -> {
                    val gate = AutomationControlState.checkExecutionAllowed("voice_start")
                    if (!gate.ok) {
                        gate
                    } else {
                        val ok = WakeWordService.startLiveSession(context, lang)
                        ActionResult(
                            ok,
                            if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED,
                            if (ok) "Live overlay session started" else "Microphone permission required"
                        )
                    }
                }
                "mute" -> {
                    val currentlyMuted = LiveVoiceStateStore.snapshot.value.muted
                    val gate = if (currentlyMuted) AutomationControlState.checkExecutionAllowed("voice_unmute") else null
                    if (gate != null && !gate.ok) {
                        gate
                    } else {
                        WakeWordService.toggleMute(context)
                        ActionResult(true, AutomationErrorCode.NONE, if (currentlyMuted) "Unmute requested" else "Mute requested")
                    }
                }
                "pause" -> {
                    val currentlyPaused = LiveVoiceStateStore.snapshot.value.paused
                    val gate = if (currentlyPaused) AutomationControlState.checkExecutionAllowed("voice_resume") else null
                    if (gate != null && !gate.ok) {
                        gate
                    } else {
                        WakeWordService.togglePause(context)
                        ActionResult(true, AutomationErrorCode.NONE, if (currentlyPaused) "Resume requested" else "Pause requested")
                    }
                }
                "stop" -> {
                    WakeWordService.cancelSpeech(context)
                    ActionResult(true, AutomationErrorCode.NONE, "Stopped AI speech")
                }
                "overlay_show" -> {
                    if (AutomationControlState.isEmergencyStopped()) {
                        ActionResult(false, AutomationErrorCode.SECURITY_BLOCKED, "Overlay blocked by Emergency Stop.")
                    } else {
                        WakeWordService.showOverlay(context)
                        ActionResult(true, AutomationErrorCode.NONE, "Overlay show requested")
                    }
                }
                "overlay_hide" -> {
                    WakeWordService.hideOverlay(context)
                    ActionResult(true, AutomationErrorCode.NONE, "Overlay hidden")
                }
                "end" -> {
                    WakeWordService.stop(context)
                    ActionResult(true, AutomationErrorCode.NONE, "Live overlay session ended")
                }
                else -> ActionResult(false, AutomationErrorCode.INVALID_INPUT, "Unknown voice command: $command")
            }
        }
    }
}
