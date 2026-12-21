package com.ankita.companion

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Honest Android 12+ foreground voice & wake-word standby service.
 *
 * KEY DESIGN & HONESTY GUARANTEES:
 * - Does NOT run Android SpeechRecognizer in a fake always-on wake-word loop.
 * - Uses [LocalPcmWakeWordEngine] (zero-cost, offline, Apache-2.0 openWakeWord / Sherpa-ONNX ready)
 *   which transparently reports when the "Hey ANKITA" ONNX model file is missing.
 * - Supports explicit user-initiated single commands via [ACTION_LISTEN_COMMAND] (Hindi/Hinglish/English)
 *   using [SpeechRecognitionManager], [TextToSpeechManager], and [AndroidActionManager].
 * - Enforces Android 14+ (API 34+) RECORD_AUDIO check before starting microphone foreground service.
 * - Never uploads standby microphone audio to any cloud AI provider.
 */
class WakeWordService : Service() {

    private var running = false
    private lateinit var wakeEngine: LocalPcmWakeWordEngine
    private lateinit var ttsManager: TextToSpeechManager
    private lateinit var speechManager: SpeechRecognitionManager

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        wakeEngine = LocalPcmWakeWordEngine(this, LocalPcmWakeWordEngine.PREFERRED_WAKE_PHRASE)
        ttsManager = TextToSpeechManager(this) { speaking ->
            if (speaking) {
                wakeEngine.setPaused(true)
                VoiceSessionManager.markTtsStarted()
            } else {
                VoiceSessionManager.markTtsEnded(resumeStandby = running)
                wakeEngine.setPaused(false)
            }
        }
        speechManager = SpeechRecognitionManager(
            context = this,
            onReady = {
                wakeEngine.setPaused(true)
                VoiceSessionManager.setState(VoiceSessionState.LISTENING_COMMAND)
                _status.value = "Listening for command (Hindi / Hinglish / English)..."
                updateNotification("Listening for your command...")
            },
            onPartial = { partial ->
                _lastHeard.value = partial
                if (VoiceSessionManager.isStopCommand(partial)) {
                    speechManager.stopAndDestroy()
                    ttsManager.stop()
                    VoiceSessionManager.setState(
                        if (running) VoiceSessionState.STANDBY else VoiceSessionState.IDLE
                    )
                    _status.value = "Stopped."
                    updateNotification("Standby — tap Talk Now or Stop")
                }
            },
            onResult = { transcript ->
                handleExplicitCommand(transcript)
            },
            onError = { message, fatalPermission ->
                VoiceSessionManager.setState(VoiceSessionState.ERROR, message)
                _status.value = message
                if (fatalPermission) {
                    stopSelfCleanly()
                } else {
                    wakeEngine.setPaused(false)
                    updateNotification(message)
                }
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_SPEECH -> {
                ttsManager.stop()
                speechManager.stopAndDestroy()
                VoiceSessionManager.setState(
                    if (running) VoiceSessionState.STANDBY else VoiceSessionState.IDLE
                )
                _status.value = if (running) "Speech cancelled — standby ready." else "Stopped"
                return if (running) START_STICKY else START_NOT_STICKY
            }
            ACTION_LISTEN_COMMAND -> {
                if (!PermissionManager.hasRecordAudio(this)) {
                    _status.value = "Microphone permission required."
                    return START_NOT_STICKY
                }
                if (!ensureForegroundStarted()) {
                    return START_NOT_STICKY
                }
                running = true
                _isRunning.value = true
                ttsManager.stop()
                val lang = intent.getStringExtra(EXTRA_LANG) ?: "en-IN"
                speechManager.startSingleCommand(languageTag = lang, preferOffline = false)
                return START_STICKY
            }
        }

        if (!PermissionManager.hasRecordAudio(this)) {
            _status.value = "Microphone permission denied. Grant Microphone access first."
            _engineState.value = WakeEngineState.PERMISSION_DENIED
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            if (!ensureForegroundStarted()) {
                return START_NOT_STICKY
            }
            running = true
            _isRunning.value = true
            VoiceSessionManager.setState(VoiceSessionState.STANDBY)
            wakeEngine.start(
                onDetected = { _ ->
                    // Real inference adapter callback (only fires when genuine ONNX model scores above threshold)
                    ttsManager.stop()
                    speechManager.startSingleCommand(languageTag = "en-IN", preferOffline = false)
                },
                onStatus = { st ->
                    _engineState.value = st.state
                    _modelInstalled.value = st.modelInstalled
                    _status.value = st.message
                    updateNotification(
                        if (st.modelInstalled) "Local standby for \"${st.wakePhrase}\""
                        else "Standby ready (add hey_ankita.onnx or tap Talk Now)"
                    )
                }
            )
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Stopped"
        VoiceSessionManager.setState(VoiceSessionState.IDLE)
        wakeEngine.stop()
        speechManager.stopAndDestroy()
        ttsManager.shutdown()
        super.onDestroy()
    }

    private fun handleExplicitCommand(transcript: String) {
        _lastHeard.value = transcript
        VoiceSessionManager.recordTranscript(transcript)

        if (VoiceSessionManager.isStopCommand(transcript)) {
            ttsManager.stop()
            _lastReply.value = "Okay."
            VoiceSessionManager.recordReply("Okay.")
            _status.value = "Stopped."
            wakeEngine.setPaused(false)
            return
        }

        val (ok, reply) = AndroidActionManager.executeSafeDeviceCommand(
            context = this,
            rawCommand = transcript,
            source = "voice_ptt"
        )

        val finalReply = if (ok) {
            reply
        } else {
            // Forward unrecognized natural-language questions to Ankita Companion UI
            val launch = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_WAKE_COMMAND, transcript)
            }
            try {
                startActivity(launch)
            } catch (_: Exception) {
            }
            reply.ifBlank { "Heard: $transcript" }
        }

        _lastReply.value = finalReply
        VoiceSessionManager.recordReply(finalReply)
        _status.value = finalReply
        updateNotification(finalReply.take(80))
        ttsManager.speak(finalReply, VoiceSessionManager.detectLanguageTag(finalReply))
    }

    private fun ensureForegroundStarted(): Boolean {
        val notification = buildNotification("Initializing ANKITA voice standby...")
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            _status.value = "Android blocked microphone foreground service (permission/state restriction)."
            _engineState.value = WakeEngineState.ERROR
            stopSelf()
            false
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                _status.value = "Start ANKITA while the app is open on screen (Android 12+ restriction)."
            } else {
                _status.value = "Could not start voice service: ${e.message ?: "error"}"
            }
            _engineState.value = WakeEngineState.ERROR
            stopSelf()
            false
        }
    }

    private fun stopSelfCleanly() {
        running = false
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Stopped"
        VoiceSessionManager.setState(VoiceSessionState.IDLE)
        wakeEngine.stop()
        speechManager.stopAndDestroy()
        ttsManager.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(subtitle: String) {
        if (!running) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(subtitle))
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val listenIntent = Intent(this, WakeWordService::class.java).apply {
            action = ACTION_LISTEN_COMMAND
        }
        val listenPending = PendingIntent.getService(
            this,
            2,
            listenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WakeWordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ANKITA Voice Assistant")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_btn_speak_now, "Talk Now", listenPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ANKITA Voice & Wake Word Standby",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows microphone status when ANKITA voice standby is enabled by the user."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "ankita_wake_channel"
        const val NOTIFICATION_ID = 8766
        const val ACTION_STOP = "com.ankita.companion.action.STOP_WAKE_WORD"
        const val ACTION_CANCEL_SPEECH = "com.ankita.companion.action.CANCEL_SPEECH"
        const val ACTION_LISTEN_COMMAND = "com.ankita.companion.action.LISTEN_COMMAND"
        const val EXTRA_WAKE_COMMAND = "com.ankita.companion.extra.WAKE_COMMAND"
        const val EXTRA_LANG = "com.ankita.companion.extra.LANG"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _engineState = MutableStateFlow(WakeEngineState.DISABLED)
        val engineState: StateFlow<WakeEngineState> = _engineState.asStateFlow()

        private val _modelInstalled = MutableStateFlow(false)
        val modelInstalled: StateFlow<Boolean> = _modelInstalled.asStateFlow()

        private val _status = MutableStateFlow("Stopped")
        val status: StateFlow<String> = _status.asStateFlow()

        private val _lastHeard = MutableStateFlow("")
        val lastHeard: StateFlow<String> = _lastHeard.asStateFlow()

        private val _lastReply = MutableStateFlow("")
        val lastReply: StateFlow<String> = _lastReply.asStateFlow()

        fun start(context: Context): Boolean {
            if (!PermissionManager.hasRecordAudio(context)) {
                _status.value = "Microphone permission required."
                _engineState.value = WakeEngineState.PERMISSION_DENIED
                return false
            }
            return try {
                val intent = Intent(context, WakeWordService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                _status.value = "Cannot start foreground service: ${e.message ?: "error"}"
                _engineState.value = WakeEngineState.ERROR
                false
            }
        }

        fun listenSingleCommand(context: Context, languageTag: String = "en-IN"): Boolean {
            if (!PermissionManager.hasRecordAudio(context)) {
                _status.value = "Microphone permission required."
                return false
            }
            return try {
                val intent = Intent(context, WakeWordService::class.java).apply {
                    action = ACTION_LISTEN_COMMAND
                    putExtra(EXTRA_LANG, languageTag)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                _status.value = "Could not start voice command: ${e.message ?: "error"}"
                false
            }
        }

        fun cancelSpeech(context: Context) {
            try {
                val intent = Intent(context, WakeWordService::class.java).apply {
                    action = ACTION_CANCEL_SPEECH
                }
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, WakeWordService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            } catch (_: Exception) {
            }
        }
    }
}
