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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Persistent Android 12+ foreground voice & Gemini Live-style background overlay service.
 *
 * KEY GUARANTEES:
 * - Single foreground service instance owning microphone, AudioFocus, floating overlay, and AI turn loop.
 * - Preserves full Wake Word honesty: never runs a fake SpeechRecognizer wake-word loop.
 * - Continuous Gemini Live-style mode ONLY runs when the user explicitly starts a live session.
 * - Uses existing ANKITA /api/chat backend (zero API keys in APK, full multi-provider failover).
 * - Handles Mute/Unmute, Pause/Resume, barge-in Stop/Ruko, phone/VoIP calls, headsets,
 *   network drop/recovery, permission revocation, and complete resource release on End.
 */
class WakeWordService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor()

    private var running = false
    private var liveSessionActive = false
    private var isMuted = false
    private var isPaused = false
    private var pausedBySystemInterruption = false
    private var networkAvailable = true
    private var networkCallbackRegistered = false
    private var activeSpeechLang = "en-IN"
    private var autoListenRunnable: Runnable? = null

    private lateinit var wakeEngine: LocalPcmWakeWordEngine
    private lateinit var ttsManager: TextToSpeechManager
    private lateinit var speechManager: SpeechRecognitionManager
    private lateinit var audioFocusController: AudioFocusController
    private lateinit var aiClient: AnkitaVoiceAiClient
    private lateinit var overlayController: FloatingVoiceOverlayController
    private var connectivityManager: ConnectivityManager? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkAvailable = true
            mainHandler.post {
                if (liveSessionActive && LiveVoiceStateStore.snapshot.value.state == LiveVoiceState.RECONNECTING) {
                    if (AutomationControlState.isExecutionBlocked()) {
                        if (AutomationControlState.isEmergencyStopped()) endLiveSessionAndStop()
                        return@post
                    }
                    syncLiveState(LiveVoiceState.LISTENING, "Network restored — listening")
                    if (!isMuted && !isPaused) scheduleNextListen(350L)
                }
            }
        }

        override fun onLost(network: Network) {
            networkAvailable = false
            mainHandler.post {
                if (liveSessionActive && !isPaused) {
                    syncLiveState(LiveVoiceState.RECONNECTING, "Network lost — waiting to reconnect")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        wakeEngine = LocalPcmWakeWordEngine(this, LocalPcmWakeWordEngine.PREFERRED_WAKE_PHRASE)
        aiClient = AnkitaVoiceAiClient(this)
        audioFocusController = AudioFocusController(this) { kind ->
            handleAudioInterruption(kind)
        }
        overlayController = FloatingVoiceOverlayController(
            context = this,
            onToggleMute = { toggleMuteInternal() },
            onTogglePause = { togglePauseInternal() },
            onStopSpeech = { interruptSpeechInternal() },
            onOpenApp = { openMainApp() },
            onEndConversation = { endLiveSessionAndStop() }
        )
        ttsManager = TextToSpeechManager(this) { speaking ->
            if (speaking) {
                wakeEngine.setPaused(true)
                VoiceSessionManager.markTtsStarted()
                if (liveSessionActive) {
                    syncLiveState(LiveVoiceState.SPEAKING, "Speaking...")
                }
            } else {
                VoiceSessionManager.markTtsEnded(resumeStandby = running)
                wakeEngine.setPaused(false)
                if (liveSessionActive && !isPaused && !isMuted && !pausedBySystemInterruption && !AutomationControlState.isExecutionBlocked()) {
                    syncLiveState(LiveVoiceState.LISTENING, "Listening...")
                    scheduleNextListen(550L)
                } else if (liveSessionActive && AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                }
            }
        }
        speechManager = SpeechRecognitionManager(
            context = this,
            onReady = {
                wakeEngine.setPaused(true)
                VoiceSessionManager.setState(VoiceSessionState.LISTENING_COMMAND)
                if (liveSessionActive) {
                    syncLiveState(LiveVoiceState.LISTENING, "Listening...")
                } else {
                    _status.value = "Listening for command (Hindi / Hinglish / English)..."
                    updateNotification("Listening for your command...")
                }
            },
            onPartial = { partial ->
                _lastHeard.value = partial
                val intent = LiveVoiceStateStore.classifyVoiceIntent(partial)
                if (intent == VoiceControlIntent.STOP_SPEECH) {
                    interruptSpeechInternal()
                }
            },
            onResult = { transcript ->
                LiveVoiceStateStore.setAudioLevel(0f)
                handleExplicitCommand(transcript)
            },
            onError = { message, fatalPermission ->
                LiveVoiceStateStore.setAudioLevel(0f)
                if (fatalPermission) {
                    if (liveSessionActive) {
                        syncLiveState(LiveVoiceState.ERROR, error = message)
                    }
                    VoiceSessionManager.setState(VoiceSessionState.ERROR, message)
                    _status.value = message
                    endLiveSessionAndStop()
                } else if (liveSessionActive && !isMuted && !isPaused && !pausedBySystemInterruption && !AutomationControlState.isExecutionBlocked()) {
                    // Gently continue turn-based listening after silence/no-match while session stays active.
                    syncLiveState(LiveVoiceState.LISTENING, message)
                    scheduleNextListen(950L)
                } else if (liveSessionActive && AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                } else {
                    VoiceSessionManager.setState(VoiceSessionState.ERROR, message)
                    _status.value = message
                    wakeEngine.setPaused(false)
                    updateNotification(message)
                }
            },
            onRmsLevel = { level ->
                LiveVoiceStateStore.setAudioLevel(level)
                overlayController.render(LiveVoiceStateStore.snapshot.value)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_END_SESSION -> {
                endLiveSessionAndStop()
                return START_NOT_STICKY
            }
            ACTION_START_LIVE_SESSION -> {
                val gate = AutomationControlState.checkExecutionAllowed("voice_start")
                if (!gate.ok) {
                    if (AutomationControlState.isEmergencyStopped()) {
                        endLiveSessionAndStop()
                    } else if (!running) {
                        stopSelf()
                    }
                    _status.value = gate.message
                    LiveVoiceStateStore.update {
                        it.copy(
                            state = LiveVoiceState.ERROR,
                            sessionActive = false,
                            statusDetail = gate.message,
                            errorMessage = gate.message
                        )
                    }
                    return START_NOT_STICKY
                }
                if (!PermissionManager.hasRecordAudio(this)) {
                    syncLiveState(LiveVoiceState.ERROR, error = "Microphone permission required.")
                    _status.value = "Microphone permission required."
                    return START_NOT_STICKY
                }
                if (!ensureForegroundStarted()) return START_NOT_STICKY
                activeSpeechLang = intent.getStringExtra(EXTRA_LANG) ?: "en-IN"
                startLiveSessionInternal()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                if (liveSessionActive) toggleMuteInternal()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                if (liveSessionActive) togglePauseInternal()
                return START_NOT_STICKY
            }
            ACTION_INTERRUPT_SPEECH, ACTION_CANCEL_SPEECH -> {
                interruptSpeechInternal()
                return START_NOT_STICKY
            }
            ACTION_SHOW_OVERLAY -> {
                if (AutomationControlState.isEmergencyStopped()) {
                    overlayController.hide()
                    _status.value = "Overlay blocked by Emergency Stop."
                    return START_NOT_STICKY
                }
                if (overlayController.canDrawOverlay()) {
                    overlayController.show()
                    overlayController.render(LiveVoiceStateStore.snapshot.value)
                }
                return START_NOT_STICKY
            }
            ACTION_HIDE_OVERLAY -> {
                overlayController.hide()
                return START_NOT_STICKY
            }
            ACTION_LISTEN_COMMAND -> {
                val gate = AutomationControlState.checkExecutionAllowed("listen_command")
                if (!gate.ok) {
                    if (AutomationControlState.isEmergencyStopped()) {
                        endLiveSessionAndStop()
                    } else if (!running) {
                        stopSelf()
                    }
                    _status.value = gate.message
                    return START_NOT_STICKY
                }
                if (!PermissionManager.hasRecordAudio(this)) {
                    _status.value = "Microphone permission required."
                    return START_NOT_STICKY
                }
                if (!ensureForegroundStarted()) return START_NOT_STICKY
                running = true
                _isRunning.value = true
                ttsManager.stop()
                val lang = intent.getStringExtra(EXTRA_LANG) ?: "en-IN"
                activeSpeechLang = lang
                speechManager.startSingleCommand(languageTag = lang, preferOffline = false)
                return START_NOT_STICKY
            }
        }

        val standbyGate = AutomationControlState.checkExecutionAllowed("wake_standby")
        if (!standbyGate.ok) {
            if (AutomationControlState.isEmergencyStopped()) {
                endLiveSessionAndStop()
            } else if (!running) {
                stopSelf()
            }
            _status.value = standbyGate.message
            return START_NOT_STICKY
        }

        if (!PermissionManager.hasRecordAudio(this)) {
            _status.value = "Microphone permission denied. Grant Microphone access first."
            _engineState.value = WakeEngineState.PERMISSION_DENIED
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            if (!ensureForegroundStarted()) return START_NOT_STICKY
            running = true
            _isRunning.value = true
            VoiceSessionManager.setState(VoiceSessionState.STANDBY)
            wakeEngine.start(
                onDetected = { _ ->
                    if (AutomationControlState.isExecutionBlocked()) {
                        if (AutomationControlState.isEmergencyStopped()) {
                            mainHandler.post { endLiveSessionAndStop() }
                        }
                        return@start
                    }
                    ttsManager.stop()
                    speechManager.startSingleCommand(languageTag = activeSpeechLang, preferOffline = false)
                },
                onStatus = { st ->
                    _engineState.value = st.state
                    _modelInstalled.value = st.modelInstalled
                    _status.value = st.message
                    if (!liveSessionActive) {
                        updateNotification(
                            if (st.modelInstalled) "Local standby for \"${st.wakePhrase}\""
                            else "Standby ready (add hey_ankita.onnx or tap Start Live)"
                        )
                    }
                }
            )
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelAutoListen()
        unregisterNetworkObserver()
        aiClient.cancelActiveRequest()
        aiExecutor.shutdownNow()
        audioFocusController.release()
        overlayController.hide()
        wakeEngine.stop()
        speechManager.stopAndDestroy()
        ttsManager.shutdown()
        running = false
        liveSessionActive = false
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Stopped"
        VoiceSessionManager.setState(VoiceSessionState.IDLE)
        LiveVoiceStateStore.resetSession()
        super.onDestroy()
    }

    private fun startLiveSessionInternal() {
        if (liveSessionActive && !isPaused) {
            if (overlayController.canDrawOverlay()) overlayController.show()
            overlayController.render(LiveVoiceStateStore.snapshot.value)
            return
        }
        running = true
        _isRunning.value = true
        liveSessionActive = true
        isMuted = false
        isPaused = false
        pausedBySystemInterruption = false
        networkAvailable = isNetworkCurrentlyAvailable()

        syncLiveState(LiveVoiceState.CONNECTING, "Starting background voice session...")
        registerNetworkObserver()

        if (audioFocusController.isInCall()) {
            pausedBySystemInterruption = true
            syncLiveState(LiveVoiceState.PAUSED, "Call in progress — paused safely")
        } else {
            audioFocusController.requestSessionFocus()
        }

        if (overlayController.canDrawOverlay()) {
            overlayController.show()
        } else {
            _status.value = "Voice active in background (grant Overlay permission for floating bubble)."
        }

        if (!pausedBySystemInterruption) {
            if (networkAvailable) {
                syncLiveState(LiveVoiceState.LISTENING, "Listening...")
                scheduleNextListen(220L)
            } else {
                syncLiveState(LiveVoiceState.RECONNECTING, "Waiting for network (local phone commands ready)")
                scheduleNextListen(400L)
            }
        }
    }

    private fun toggleMuteInternal() {
        val targetMuted = !isMuted
        cancelAutoListen()
        if (targetMuted) {
            isMuted = true
            speechManager.stopAndDestroy()
            LiveVoiceStateStore.setAudioLevel(0f)
            LiveVoiceStateStore.update { it.copy(muted = true) }
            syncLiveState(LiveVoiceState.MUTED, "Microphone muted")
        } else {
            val gate = AutomationControlState.checkExecutionAllowed("voice_unmute")
            if (!gate.ok) {
                isMuted = true
                if (AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                    _status.value = gate.message
                } else {
                    LiveVoiceStateStore.update { it.copy(muted = true) }
                    syncLiveState(LiveVoiceState.PAUSED, gate.message)
                }
                return
            }
            isMuted = false
            LiveVoiceStateStore.update { it.copy(muted = false) }
            if (!isPaused && !pausedBySystemInterruption) {
                syncLiveState(LiveVoiceState.LISTENING, "Listening...")
                scheduleNextListen(200L)
            }
        }
    }

    private fun togglePauseInternal() {
        val targetPaused = !isPaused
        pausedBySystemInterruption = false
        cancelAutoListen()
        if (targetPaused) {
            isPaused = true
            aiClient.cancelActiveRequest()
            LiveVoiceStateStore.nextTurnId()
            ttsManager.stop()
            speechManager.stopAndDestroy()
            LiveVoiceStateStore.setAudioLevel(0f)
            LiveVoiceStateStore.update { it.copy(paused = true) }
            syncLiveState(LiveVoiceState.PAUSED, "Conversation paused")
        } else {
            val gate = AutomationControlState.checkExecutionAllowed("voice_resume")
            if (!gate.ok) {
                isPaused = true
                if (AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                    _status.value = gate.message
                } else {
                    LiveVoiceStateStore.update { it.copy(paused = true) }
                    syncLiveState(LiveVoiceState.PAUSED, gate.message)
                }
                return
            }
            isPaused = false
            LiveVoiceStateStore.update { it.copy(paused = false) }
            if (isMuted) {
                syncLiveState(LiveVoiceState.MUTED, "Microphone muted")
            } else {
                audioFocusController.requestSessionFocus()
                syncLiveState(LiveVoiceState.LISTENING, "Resumed — listening...")
                scheduleNextListen(250L)
            }
        }
    }

    private fun interruptSpeechInternal() {
        cancelAutoListen()
        aiClient.cancelActiveRequest()
        LiveVoiceStateStore.nextTurnId()
        ttsManager.stop()
        speechManager.stopAndDestroy()
        LiveVoiceStateStore.setAudioLevel(0f)
        if (AutomationControlState.isExecutionBlocked()) {
            val gate = AutomationControlState.checkExecutionAllowed("voice_interrupt")
            if (AutomationControlState.isEmergencyStopped()) {
                endLiveSessionAndStop()
                _status.value = gate.message
            } else {
                syncLiveState(LiveVoiceState.PAUSED, gate.message)
            }
            return
        }
        if (liveSessionActive && !isPaused && !isMuted && !pausedBySystemInterruption) {
            syncLiveState(LiveVoiceState.INTERRUPTED, "Stopped — listening")
            scheduleNextListen(220L)
        } else if (liveSessionActive) {
            syncLiveState(if (isPaused) LiveVoiceState.PAUSED else LiveVoiceState.MUTED)
        } else {
            VoiceSessionManager.setState(if (running) VoiceSessionState.STANDBY else VoiceSessionState.IDLE)
            _status.value = if (running) "Speech cancelled — standby ready." else "Stopped"
        }
    }

    private fun handleAudioInterruption(kind: AudioInterruptionKind) {
        if (!liveSessionActive) return
        mainHandler.post {
            when (kind) {
                AudioInterruptionKind.CALL_STARTED,
                AudioInterruptionKind.FOCUS_LOST -> {
                    pausedBySystemInterruption = true
                    cancelAutoListen()
                    aiClient.cancelActiveRequest()
                    LiveVoiceStateStore.nextTurnId()
                    ttsManager.stop()
                    speechManager.stopAndDestroy()
                    syncLiveState(LiveVoiceState.PAUSED, "Paused for call or other audio")
                }
                AudioInterruptionKind.FOCUS_LOST_TRANSIENT,
                AudioInterruptionKind.AUDIO_BECOMING_NOISY -> {
                    if (ttsManager.isSpeaking()) ttsManager.stop()
                    pausedBySystemInterruption = true
                    cancelAutoListen()
                    syncLiveState(LiveVoiceState.PAUSED, "Paused due to audio interruption")
                }
                AudioInterruptionKind.FOCUS_DUCK -> {
                    // Transient duck — stop speaking over navigation/alert audio briefly.
                    if (ttsManager.isSpeaking()) ttsManager.stop()
                }
                AudioInterruptionKind.CALL_ENDED,
                AudioInterruptionKind.FOCUS_GAINED -> {
                    if (AutomationControlState.isExecutionBlocked()) {
                        if (AutomationControlState.isEmergencyStopped()) endLiveSessionAndStop()
                        return@post
                    }
                    if (pausedBySystemInterruption && !isPaused && !isMuted) {
                        pausedBySystemInterruption = false
                        syncLiveState(LiveVoiceState.LISTENING, "Audio focus restored — listening")
                        scheduleNextListen(450L)
                    }
                }
                AudioInterruptionKind.HEADSET_CONNECTED -> {
                    _status.value = "Headset connected"
                    updateNotification("ANKITA AI is active (Headset)")
                }
                AudioInterruptionKind.HEADSET_DISCONNECTED -> {
                    if (ttsManager.isSpeaking()) ttsManager.stop()
                    _status.value = "Headset disconnected"
                }
            }
        }
    }

    private fun handleExplicitCommand(transcript: String) {
        _lastHeard.value = transcript
        VoiceSessionManager.recordTranscript(transcript)

        val intent = LiveVoiceStateStore.classifyVoiceIntent(transcript)
        if (AutomationControlState.isExecutionBlocked() &&
            !AutomationControlState.isVoiceIntentAllowedWhenBlocked(intent)
        ) {
            val gate = AutomationControlState.checkExecutionAllowed("voice_command")
            if (AutomationControlState.isEmergencyStopped()) {
                endLiveSessionAndStop()
                _status.value = gate.message
                LiveVoiceStateStore.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        sessionActive = false,
                        statusDetail = gate.message,
                        errorMessage = gate.message
                    )
                }
            } else {
                syncLiveState(LiveVoiceState.PAUSED, gate.message)
            }
            return
        }

        when (intent) {
            VoiceControlIntent.END_SESSION -> {
                if (AutomationControlState.isExecutionBlocked()) {
                    endLiveSessionAndStop()
                } else {
                    ttsManager.speak("Okay, ending our voice session.", "en-IN")
                    mainHandler.postDelayed({ endLiveSessionAndStop() }, 900L)
                }
                return
            }
            VoiceControlIntent.PAUSE -> {
                if (!isPaused) togglePauseInternal()
                return
            }
            VoiceControlIntent.RESUME -> {
                if (isPaused) togglePauseInternal()
                return
            }
            VoiceControlIntent.STOP_SPEECH -> {
                interruptSpeechInternal()
                _lastReply.value = "Okay."
                VoiceSessionManager.recordReply("Okay.")
                return
            }
            VoiceControlIntent.NONE -> Unit
        }

        // 1. Check instant local Android device commands first (torch, volume, open apps, back/home, alarms)
        val (localOk, localReply) = AndroidActionManager.executeSafeDeviceCommand(
            context = this,
            rawCommand = transcript,
            source = if (liveSessionActive) "live_overlay" else "voice_ptt"
        )

        if (localOk) {
            LiveVoiceStateStore.appendHistory("user", transcript)
            LiveVoiceStateStore.appendHistory("assistant", localReply)
            _lastReply.value = localReply
            VoiceSessionManager.recordReply(localReply)
            _status.value = localReply
            updateNotification(localReply.take(80))
            if (!isMuted && !isPaused) {
                ttsManager.speak(localReply, VoiceSessionManager.detectLanguageTag(localReply))
            }
            return
        }

        // 2. Ask configured ANKITA AI backend (/api/chat — zero keys in APK, full multi-provider failover)
        val turnId = LiveVoiceStateStore.nextTurnId()
        LiveVoiceStateStore.appendHistory("user", transcript)
        LiveVoiceStateStore.update { it.copy(turnId = turnId) }
        syncLiveState(LiveVoiceState.THINKING, "Thinking...")

        val historySnapshot = LiveVoiceStateStore.getHistorySnapshot()
        aiExecutor.execute {
            val reply = aiClient.ask(
                userMessage = transcript,
                history = historySnapshot,
                isCancelled = { LiveVoiceStateStore.currentTurnId() != turnId }
            )
            mainHandler.post {
                if (LiveVoiceStateStore.currentTurnId() != turnId) return@post
                if (!running) return@post
                if (AutomationControlState.isExecutionBlocked()) {
                    if (AutomationControlState.isEmergencyStopped()) endLiveSessionAndStop()
                    return@post
                }

                if (reply.ok && reply.text.isNotBlank()) {
                    LiveVoiceStateStore.update {
                        it.copy(activeProvider = reply.providerName.ifBlank { it.activeProvider })
                    }
                    LiveVoiceStateStore.appendHistory("assistant", reply.text)
                    _lastReply.value = reply.text
                    VoiceSessionManager.recordReply(reply.text)
                    _status.value = reply.text
                    ttsManager.speak(reply.text, VoiceSessionManager.detectLanguageTag(reply.text))
                } else if (reply.text.isNotBlank()) {
                    _lastReply.value = reply.text
                    _status.value = reply.text
                    val nextState = if (reply.errorCode == AutomationErrorCode.BRIDGE_DISCONNECTED) {
                        LiveVoiceState.RECONNECTING
                    } else {
                        LiveVoiceState.ERROR
                    }
                    syncLiveState(nextState, reply.text, if (nextState == LiveVoiceState.ERROR) reply.text else null)
                    if (liveSessionActive && !isPaused && !isMuted) {
                        ttsManager.speak(reply.text, "en-IN")
                    }
                }
            }
        }
    }

    private fun scheduleNextListen(delayMs: Long) {
        cancelAutoListen()
        if (!liveSessionActive || isMuted || isPaused || pausedBySystemInterruption) return
        val runnable = Runnable {
            if (!liveSessionActive || isMuted || isPaused || pausedBySystemInterruption) return@Runnable
            if (AutomationControlState.isExecutionBlocked()) {
                if (AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                }
                return@Runnable
            }
            if (!PermissionManager.hasRecordAudio(this)) {
                syncLiveState(LiveVoiceState.ERROR, error = "Microphone permission was revoked.")
                endLiveSessionAndStop()
                return@Runnable
            }
            if (ttsManager.isSpeaking()) {
                scheduleNextListen(350L)
                return@Runnable
            }
            if (audioFocusController.isInCall()) {
                pausedBySystemInterruption = true
                syncLiveState(LiveVoiceState.PAUSED, "Paused for call")
                return@Runnable
            }
            speechManager.startSingleCommand(languageTag = activeSpeechLang, preferOffline = false)
        }
        autoListenRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelAutoListen() {
        autoListenRunnable?.let { mainHandler.removeCallbacks(it) }
        autoListenRunnable = null
    }

    private fun syncLiveState(state: LiveVoiceState, detail: String? = null, error: String? = null) {
        LiveVoiceStateStore.setState(state, detail, error)
        val snap = LiveVoiceStateStore.snapshot.value
        _status.value = snap.statusDetail
        overlayController.render(snap)
        updateNotification("ANKITA AI — ${snap.statusDetail}")
    }

    private fun openMainApp() {
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        try {
            startActivity(launch)
        } catch (_: Exception) {
        }
    }

    private fun endLiveSessionAndStop() {
        cancelAutoListen()
        liveSessionActive = false
        running = false
        isMuted = false
        isPaused = false
        pausedBySystemInterruption = false
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Conversation ended"

        aiClient.cancelActiveRequest()
        LiveVoiceStateStore.resetSession()
        unregisterNetworkObserver()
        audioFocusController.release()
        overlayController.hide()
        wakeEngine.stop()
        speechManager.stopAndDestroy()
        ttsManager.stop()
        VoiceSessionManager.setState(VoiceSessionState.IDLE)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun isNetworkCurrentlyAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun registerNetworkObserver() {
        if (networkCallbackRegistered) return
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager?.registerNetworkCallback(req, networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkObserver() {
        if (!networkCallbackRegistered) return
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        networkCallbackRegistered = false
    }

    private fun ensureForegroundStarted(): Boolean {
        val notification = buildNotification("ANKITA AI is active")
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: SecurityException) {
            syncLiveState(LiveVoiceState.ERROR, error = "Android blocked microphone foreground service (check permission/state).")
            _engineState.value = WakeEngineState.ERROR
            stopSelf()
            false
        } catch (e: Exception) {
            val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                "Start ANKITA while the app is open on screen (Android 12+ restriction)."
            } else {
                "Could not start voice service: ${e.message ?: "error"}"
            }
            syncLiveState(LiveVoiceState.ERROR, error = msg)
            _engineState.value = WakeEngineState.ERROR
            stopSelf()
            false
        }
    }

    private fun updateNotification(subtitle: String) {
        if (!running) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(subtitle))
    }

    private fun buildNotification(subtitle: String): Notification {
        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mutePending = PendingIntent.getService(
            this,
            3,
            Intent(this, WakeWordService::class.java).apply { action = ACTION_TOGGLE_MUTE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val endPending = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordService::class.java).apply { action = ACTION_END_SESSION },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ANKITA AI is active")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_lock_silent_mode_off,
                if (isMuted) "Unmute" else "Mute",
                mutePending
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End", endPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ANKITA Live Voice & Overlay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent indicator while your ANKITA AI voice session is active."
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
        const val ACTION_END_SESSION = "com.ankita.companion.action.END_LIVE_SESSION"
        const val ACTION_START_LIVE_SESSION = "com.ankita.companion.action.START_LIVE_SESSION"
        const val ACTION_TOGGLE_MUTE = "com.ankita.companion.action.TOGGLE_MUTE"
        const val ACTION_TOGGLE_PAUSE = "com.ankita.companion.action.TOGGLE_PAUSE"
        const val ACTION_INTERRUPT_SPEECH = "com.ankita.companion.action.INTERRUPT_SPEECH"
        const val ACTION_CANCEL_SPEECH = "com.ankita.companion.action.CANCEL_SPEECH"
        const val ACTION_SHOW_OVERLAY = "com.ankita.companion.action.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.ankita.companion.action.HIDE_OVERLAY"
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

        fun start(context: Context): Boolean = dispatchForegroundAction(context, null)

        fun startLiveSession(context: Context, languageTag: String = "en-IN"): Boolean {
            if (!PermissionManager.hasRecordAudio(context)) {
                LiveVoiceStateStore.setState(LiveVoiceState.ERROR, error = "Microphone permission required.")
                return false
            }
            return dispatchForegroundAction(context, ACTION_START_LIVE_SESSION, languageTag)
        }

        fun listenSingleCommand(context: Context, languageTag: String = "en-IN"): Boolean {
            if (!PermissionManager.hasRecordAudio(context)) {
                _status.value = "Microphone permission required."
                return false
            }
            return dispatchForegroundAction(context, ACTION_LISTEN_COMMAND, languageTag)
        }

        fun toggleMute(context: Context) = sendSimpleAction(context, ACTION_TOGGLE_MUTE)
        fun togglePause(context: Context) = sendSimpleAction(context, ACTION_TOGGLE_PAUSE)
        fun cancelSpeech(context: Context) = sendSimpleAction(context, ACTION_INTERRUPT_SPEECH)
        fun showOverlay(context: Context) {
            if (AutomationControlState.isEmergencyStopped()) {
                _status.value = "Overlay blocked by Emergency Stop."
                return
            }
            sendSimpleAction(context, ACTION_SHOW_OVERLAY)
        }
        fun hideOverlay(context: Context) = sendSimpleAction(context, ACTION_HIDE_OVERLAY)
        fun stop(context: Context) = sendSimpleAction(context, ACTION_END_SESSION)

        private fun dispatchForegroundAction(context: Context, action: String?, lang: String? = null): Boolean {
            val gate = AutomationControlState.checkExecutionAllowed(action ?: "wake_standby")
            if (!gate.ok) {
                _status.value = gate.message
                return false
            }
            if (!PermissionManager.hasRecordAudio(context)) {
                _status.value = "Microphone permission required."
                _engineState.value = WakeEngineState.PERMISSION_DENIED
                return false
            }
            return try {
                val intent = Intent(context, WakeWordService::class.java).apply {
                    if (action != null) this.action = action
                    if (lang != null) putExtra(EXTRA_LANG, lang)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                _status.value = "Cannot start voice service: ${e.message ?: "error"}"
                _engineState.value = WakeEngineState.ERROR
                false
            }
        }

        private fun sendSimpleAction(context: Context, action: String) {
            try {
                context.startService(Intent(context, WakeWordService::class.java).apply { this.action = action })
            } catch (_: Exception) {
            }
        }
    }
}
