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
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent Android 12+ foreground voice & Gemini Live-style background overlay service.
 *
 * Stage 2C integrates the single unified voice pipeline:
 * - [TtsProviderRouter] wiring [CloudTtsClient] (`POST /api/tts`, zero keys, in-memory) with
 *   [TextToSpeechManager] (`hi-IN` / `en-IN` native fallback, coordinated with [AudioFocusController]).
 * - [SentenceStreamDispatcher] connected to `/api/chat` SSE for early sentence-by-sentence speech
 *   without silently truncating AI responses.
 * - [VoicePreferences] actively controlling provider mode, recognition language, voice name,
 *   speech rate, pitch, barge-in mode, and idle auto-sleep timeout.
 * - [SafeBargeInCoordinator] for turn-fenced, feedback-safe interruption (no false AEC claims).
 * - [ContinuousVoiceLoopStateMachine] + [VoiceTurnPolicy] for bounded LISTENING -> THINKING ->
 *   SPEAKING -> LISTENING cycling with exponential retry backoff and idle auto-sleep.
 * - Synchronous safety hooks for Emergency Stop, Pause All, and Revoke buffer clearing.
 */
/**
 * Honest real-time diagnostics exposed by [WakeWordService] to the companion dashboard.
 * Never reports fake or hardcoded operational claims.
 */
data class VoiceRuntimeDiagnostics(
    val currentTtsProvider: String = "Idle",
    val hindiVoiceStatus: String = "Not initialized yet",
    val autoSleeping: Boolean = false,
    val fallbackReason: String? = null,
    val inQuotaCooldown: Boolean = false
)

class WakeWordService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-ai-turn").apply { isDaemon = true }
    }
    private val ttsExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-tts-dispatch").apply { isDaemon = true }
    }

    private val voiceTurnPolicy = VoiceTurnPolicy()
    private val loopController = ContinuousVoiceLoopStateMachine(
        turnPolicy = voiceTurnPolicy,
        safetyBlockedProvider = { AutomationControlState.isExecutionBlocked() }
    )
    private val bargeInCoordinator = SafeBargeInCoordinator()

    private val activeTurnIdRef = AtomicLong(0L)
    private val activeTurnStreamDone = AtomicBoolean(true)
    private val activeTurnSpeakingCount = AtomicInteger(0)
    private val nativeFallbackTurnId = AtomicLong(-1L)
    private val routerSpeakingFlag = AtomicBoolean(false)
    private val nativeSpeakingFlag = AtomicBoolean(false)
    private val lastEmittedSpeaking = AtomicBoolean(false)

    @Volatile
    private var currentVoiceSettings: VoiceSettings = VoiceSettings()
    @Volatile
    private var running = false
    @Volatile
    private var liveSessionActive = false
    @Volatile
    private var isMuted = false
    @Volatile
    private var isPaused = false
    @Volatile
    private var pausedBySystemInterruption = false
    @Volatile
    private var networkAvailable = true
    private var networkCallbackRegistered = false
    private var activeSpeechLang = "en-IN"
    private var autoListenRunnable: Runnable? = null

    private lateinit var wakeEngine: LocalPcmWakeWordEngine
    private lateinit var ttsManager: TextToSpeechManager
    private lateinit var cloudTtsClient: CloudTtsClient
    private lateinit var ttsRouter: TtsProviderRouter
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
        activeInstance = this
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
            onStopSpeech = { interruptSpeechInternal(BargeInTrigger.USER_BUTTON) },
            onOpenApp = { openMainApp() },
            onEndConversation = { endLiveSessionAndStop() }
        )
        ttsManager = TextToSpeechManager(
            context = this,
            onSpeakingChanged = { speaking ->
                nativeSpeakingFlag.set(speaking)
                updateCombinedSpeakingState()
            },
            audioFocusController = audioFocusController,
            onInitResult = { ok, err ->
                val hiLabel = when {
                    !ok -> "Unavailable (${err ?: "init failed"})"
                    ttsManager.isHindiVoiceAvailable() -> "Available (hi-IN)"
                    else -> "Missing pack (fallback en-IN)"
                }
                _diagnostics.update { it.copy(hindiVoiceStatus = hiLabel) }
            },
            onTtsError = { message, _ ->
                if (running) {
                    _status.value = message
                    _diagnostics.update { it.copy(fallbackReason = message) }
                }
            }
        )
        cloudTtsClient = CloudTtsClient(this)
        ttsRouter = TtsProviderRouter.createDefault(
            context = this,
            cloudTtsClient = cloudTtsClient,
            nativeTtsManager = ttsManager,
            onSpeakingChanged = { speaking ->
                routerSpeakingFlag.set(speaking)
                updateCombinedSpeakingState()
            }
        )
        reloadVoiceSettings()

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
                    val decision = bargeInCoordinator.evaluate(
                        trigger = BargeInTrigger.PARTIAL_STOP_INTENT,
                        bargeInMode = currentVoiceSettings.bargeInMode,
                        hardwareAecAvailable = false,
                        echoGuardActive = VoiceSessionManager.isMicSuppressedByEchoGuard()
                    )
                    if (decision.allowed) {
                        interruptSpeechInternal(BargeInTrigger.PARTIAL_STOP_INTENT, alreadyApproved = true)
                    }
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
                    val action = loopController.onRecognitionError(message, fatalPermission = false)
                    applyLoopAction(action)
                } else if (liveSessionActive && AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                } else {
                    VoiceSessionManager.setState(VoiceSessionState.ERROR, message)
                    _status.value = message
                    if (!isAnyTtsSpeaking() && !isPaused && !AutomationControlState.isExecutionBlocked()) {
                        wakeEngine.setPaused(false)
                    }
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
                val settings = reloadVoiceSettings()
                val requestedLang = intent.getStringExtra(EXTRA_LANG)
                activeSpeechLang = resolveRecognitionLang(settings, requestedLang)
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
            ACTION_STOP_LISTENING -> {
                stopListeningInternal()
                return START_NOT_STICKY
            }
            ACTION_INTERRUPT_SPEECH, ACTION_CANCEL_SPEECH -> {
                interruptSpeechInternal(BargeInTrigger.USER_BUTTON)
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
                cancelAutoListen()
                cancelActiveSpeechAndAi()
                val settings = reloadVoiceSettings()
                val requestedLang = intent.getStringExtra(EXTRA_LANG)
                activeSpeechLang = resolveRecognitionLang(settings, requestedLang)
                val transition = loopController.resolveStartListeningAction(
                    wasPaused = isPaused || pausedBySystemInterruption || LiveVoiceStateStore.snapshot.value.paused
                )
                if (!transition.allowSingleCommand) {
                    isPaused = transition.nextPaused
                    LiveVoiceStateStore.update { it.copy(paused = transition.nextPaused) }
                    transition.fallbackAction?.let { applyLoopAction(it) }
                    return START_NOT_STICKY
                }
                if (transition.resumedLiveSession) {
                    pausedBySystemInterruption = false
                    isPaused = false
                    LiveVoiceStateStore.update { it.copy(paused = false) }
                    _diagnostics.update { it.copy(autoSleeping = false) }
                    if (transition.shouldRequestAudioFocus) {
                        audioFocusController.requestSessionFocus()
                    }
                    syncLiveState(LiveVoiceState.LISTENING, "Listening...")
                }
                speechManager.startSingleCommand(languageTag = activeSpeechLang, preferOffline = false)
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
            reloadVoiceSettings()
            running = true
            _isRunning.value = true
            VoiceSessionManager.setState(VoiceSessionState.STANDBY)
            wakeEngine.start(
                onDetected = { _ ->
                    if (AutomationControlState.isExecutionBlocked() || isAnyTtsSpeaking() || VoiceSessionManager.isMicSuppressedByEchoGuard()) {
                        if (AutomationControlState.isEmergencyStopped()) {
                            mainHandler.post { endLiveSessionAndStop() }
                        }
                        return@start
                    }
                    cancelActiveSpeechAndAi()
                    val settings = reloadVoiceSettings()
                    activeSpeechLang = resolveRecognitionLang(settings, activeSpeechLang)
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
        running = false
        liveSessionActive = false
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        activeTurnIdRef.set(LiveVoiceStateStore.nextTurnId())
        if (activeInstance === this) activeInstance = null
        cancelAutoListen()
        unregisterNetworkObserver()
        // Stop accepting new AI/TTS work before tearing down dependent clients/executors.
        aiExecutor.shutdownNow()
        ttsExecutor.shutdownNow()
        aiClient.cancelActiveRequest()
        ttsRouter.clearForRevoke()
        aiClient.shutdown()
        cloudTtsClient.shutdown()
        audioFocusController.release()
        overlayController.hide()
        wakeEngine.stop()
        speechManager.stopAndDestroy()
        ttsManager.shutdown()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Stopped"
        VoiceSessionManager.setState(VoiceSessionState.IDLE)
        LiveVoiceStateStore.resetSession()
        super.onDestroy()
    }

    private fun reloadVoiceSettings(): VoiceSettings {
        val loaded = VoicePreferences.load(this)
        currentVoiceSettings = loaded
        voiceTurnPolicy.updateConfig(
            voiceTurnPolicy.getConfig().copy(idleTimeoutMs = loaded.idleTimeoutMs)
        )
        ttsManager.setSpeechRate(loaded.speechRate)
        ttsManager.setPitch(loaded.pitch)
        ttsManager.setPreferredVoiceName(loaded.voiceName)
        return loaded
    }

    private fun resolveRecognitionLang(settings: VoiceSettings, hintTag: String?): String =
        VoicePreferencesStore.resolveEffectiveLanguageTag(settings.recognitionLanguage, hintTag)

    private fun resolveUtteranceLang(text: String, settings: VoiceSettings): String {
        val detected = VoiceSessionManager.detectLanguageTag(text)
        return VoicePreferencesStore.resolveEffectiveLanguageTag(settings.recognitionLanguage, detected)
    }

    private fun isAnyTtsSpeaking(): Boolean =
        routerSpeakingFlag.get() || nativeSpeakingFlag.get() || ttsManager.isSpeaking()

    private fun updateCombinedSpeakingState() {
        mainHandler.post {
            val nowSpeaking = isAnyTtsSpeaking()
            val prev = lastEmittedSpeaking.getAndSet(nowSpeaking)
            if (nowSpeaking == prev) return@post

            if (nowSpeaking) {
                wakeEngine.setPaused(true)
                speechManager.stopAndDestroy()
                VoiceSessionManager.markTtsStarted()
                if (liveSessionActive) {
                    syncLiveState(LiveVoiceState.SPEAKING, "Speaking...")
                }
            } else {
                VoiceSessionManager.markTtsEnded(resumeStandby = running)
                if (!isPaused && !isMuted && !pausedBySystemInterruption && !AutomationControlState.isExecutionBlocked()) {
                    wakeEngine.setPaused(false)
                }
                if (liveSessionActive && AutomationControlState.isEmergencyStopped()) {
                    endLiveSessionAndStop()
                } else {
                    maybeCompleteTurnSpeech(activeTurnIdRef.get())
                }
            }
        }
    }

    private fun cancelActiveSpeechAndAi(): Long {
        val newTurnId = LiveVoiceStateStore.nextTurnId()
        activeTurnIdRef.set(newTurnId)
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        loopController.syncExternalTurnId(newTurnId)
        aiClient.cancelActiveRequest()
        ttsRouter.stop()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        VoiceSessionManager.markTtsEnded(resumeStandby = running)
        return newTurnId
    }

    private fun emergencyStopImmediate() {
        cancelAutoListen()
        liveSessionActive = false
        running = false
        isPaused = true
        isMuted = false
        pausedBySystemInterruption = false
        val newTurn = LiveVoiceStateStore.nextTurnId()
        activeTurnIdRef.set(newTurn)
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        loopController.onEmergencyStop()
        loopController.syncExternalTurnId(newTurn)

        if (::aiClient.isInitialized) aiClient.cancelActiveRequest()
        if (::ttsRouter.isInitialized) ttsRouter.cancelForEmergencyStop()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        if (::wakeEngine.isInitialized) wakeEngine.stop()
        if (::speechManager.isInitialized) speechManager.stopAndDestroy()
        if (::overlayController.isInitialized) overlayController.hide()
        if (::audioFocusController.isInitialized) audioFocusController.release()

        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Blocked by Emergency Stop."
        LiveVoiceStateStore.update {
            it.copy(
                state = LiveVoiceState.PAUSED,
                sessionActive = false,
                paused = true,
                statusDetail = "Blocked by Emergency Stop."
            )
        }
        mainHandler.post {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } catch (_: Exception) {
            }
        }
    }

    private fun pauseForPauseAllImmediate() {
        cancelAutoListen()
        isPaused = true
        val newTurn = LiveVoiceStateStore.nextTurnId()
        activeTurnIdRef.set(newTurn)
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        loopController.onSetPaused(true)
        loopController.syncExternalTurnId(newTurn)

        if (::aiClient.isInitialized) aiClient.cancelActiveRequest()
        if (::ttsRouter.isInitialized) ttsRouter.stop()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        if (::wakeEngine.isInitialized) wakeEngine.setPaused(true)
        if (::speechManager.isInitialized) speechManager.stopAndDestroy()
        LiveVoiceStateStore.setAudioLevel(0f)
        LiveVoiceStateStore.update { it.copy(paused = true) }
        if (liveSessionActive) {
            syncLiveState(LiveVoiceState.PAUSED, "All automation is paused by user.")
        } else {
            _status.value = "All automation is paused by user."
        }
    }

    private fun revokeClearImmediate() {
        cancelAutoListen()
        liveSessionActive = false
        running = false
        isPaused = false
        isMuted = false
        pausedBySystemInterruption = false
        val newTurn = LiveVoiceStateStore.nextTurnId()
        activeTurnIdRef.set(newTurn)
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        loopController.onRevoke()
        loopController.syncExternalTurnId(newTurn)
        bargeInCoordinator.reset()

        if (::aiClient.isInitialized) aiClient.cancelActiveRequest()
        if (::ttsRouter.isInitialized) ttsRouter.clearForRevoke()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        if (::wakeEngine.isInitialized) wakeEngine.stop()
        if (::speechManager.isInitialized) speechManager.stopAndDestroy()
        if (::overlayController.isInitialized) overlayController.hide()
        if (::audioFocusController.isInitialized) audioFocusController.release()

        LiveVoiceStateStore.clearHistory()
        LiveVoiceStateStore.resetSession()
        VoiceSessionManager.clearForRevoke()
        _lastHeard.value = ""
        _lastReply.value = ""
        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Connection revoked — voice buffers cleared"
        mainHandler.post {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } catch (_: Exception) {
            }
        }
    }

    private fun startLiveSessionInternal() {
        reloadVoiceSettings()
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
        loopController.startSession()
        bargeInCoordinator.reset()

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
            wakeEngine.setPaused(true)
            LiveVoiceStateStore.setAudioLevel(0f)
            LiveVoiceStateStore.update { it.copy(muted = true) }
            applyLoopAction(loopController.onSetMuted(true))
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
                applyLoopAction(loopController.onSetMuted(false))
            }
        }
    }

    private fun togglePauseInternal() {
        val targetPaused = !isPaused
        pausedBySystemInterruption = false
        cancelAutoListen()
        if (targetPaused) {
            isPaused = true
            cancelActiveSpeechAndAi()
            speechManager.stopAndDestroy()
            wakeEngine.setPaused(true)
            LiveVoiceStateStore.setAudioLevel(0f)
            LiveVoiceStateStore.update { it.copy(paused = true) }
            applyLoopAction(loopController.onSetPaused(true))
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
            reloadVoiceSettings()
            isPaused = false
            LiveVoiceStateStore.update { it.copy(paused = false) }
            if (isMuted) {
                syncLiveState(LiveVoiceState.MUTED, "Microphone muted")
            } else {
                audioFocusController.requestSessionFocus()
                applyLoopAction(loopController.onSetPaused(false))
            }
        }
    }

    private fun interruptSpeechInternal(trigger: BargeInTrigger, alreadyApproved: Boolean = false) {
        if (!alreadyApproved) {
            val decision = bargeInCoordinator.evaluate(
                trigger = trigger,
                bargeInMode = currentVoiceSettings.bargeInMode,
                hardwareAecAvailable = false,
                echoGuardActive = VoiceSessionManager.isMicSuppressedByEchoGuard()
            )
            if (!decision.allowed) return
        }

        cancelAutoListen()
        val newTurn = cancelActiveSpeechAndAi()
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

        val action = loopController.onBargeIn()
        loopController.syncExternalTurnId(newTurn)
        if (liveSessionActive && !isPaused && !isMuted && !pausedBySystemInterruption) {
            applyLoopAction(action)
        } else if (liveSessionActive) {
            syncLiveState(if (isPaused) LiveVoiceState.PAUSED else LiveVoiceState.MUTED)
        } else {
            VoiceSessionManager.setState(if (running) VoiceSessionState.STANDBY else VoiceSessionState.IDLE)
            _status.value = if (running) "Speech cancelled — standby ready." else "Stopped"
        }
    }

    /**
     * Stops active listening and current speech WITHOUT scheduling another listen cycle.
     * Used by the dashboard "Stop Listening" button (distinct from barge-in/interrupt).
     */
    private fun stopListeningInternal() {
        cancelAutoListen()
        cancelActiveSpeechAndAi()
        if (::speechManager.isInitialized) speechManager.stopAndDestroy()
        if (::wakeEngine.isInitialized) wakeEngine.setPaused(true)
        LiveVoiceStateStore.setAudioLevel(0f)
        if (liveSessionActive) {
            isPaused = true
            LiveVoiceStateStore.update { it.copy(paused = true) }
            applyLoopAction(loopController.onSetPaused(true))
            syncLiveState(LiveVoiceState.PAUSED, "Stopped listening — tap Start Listening or Resume")
        } else {
            VoiceSessionManager.setState(if (running) VoiceSessionState.STANDBY else VoiceSessionState.IDLE)
            _status.value = "Stopped listening"
        }
    }

    private fun handleAudioInterruption(kind: AudioInterruptionKind) {
        if (!liveSessionActive && !isAnyTtsSpeaking()) return
        mainHandler.post {
            when (kind) {
                AudioInterruptionKind.CALL_STARTED,
                AudioInterruptionKind.FOCUS_LOST -> {
                    pausedBySystemInterruption = true
                    cancelAutoListen()
                    cancelActiveSpeechAndAi()
                    speechManager.stopAndDestroy()
                    wakeEngine.setPaused(true)
                    if (liveSessionActive) {
                        syncLiveState(LiveVoiceState.PAUSED, "Paused for call or other audio")
                    }
                }
                AudioInterruptionKind.FOCUS_LOST_TRANSIENT,
                AudioInterruptionKind.AUDIO_BECOMING_NOISY -> {
                    cancelActiveSpeechAndAi()
                    pausedBySystemInterruption = true
                    cancelAutoListen()
                    speechManager.stopAndDestroy()
                    wakeEngine.setPaused(true)
                    if (liveSessionActive) {
                        syncLiveState(LiveVoiceState.PAUSED, "Paused due to audio interruption")
                    }
                }
                AudioInterruptionKind.FOCUS_DUCK -> {
                    // Transient duck — stop speaking over navigation/alert audio cleanly.
                    if (isAnyTtsSpeaking()) cancelActiveSpeechAndAi()
                }
                AudioInterruptionKind.CALL_ENDED,
                AudioInterruptionKind.FOCUS_GAINED -> {
                    if (AutomationControlState.isExecutionBlocked()) {
                        if (AutomationControlState.isEmergencyStopped()) endLiveSessionAndStop()
                        return@post
                    }
                    if (pausedBySystemInterruption && !isPaused && !isMuted && liveSessionActive) {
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
                    if (isAnyTtsSpeaking()) cancelActiveSpeechAndAi()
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
                    val settings = reloadVoiceSettings()
                    val byeTurn = cancelActiveSpeechAndAi()
                    activeTurnStreamDone.set(true)
                    dispatchTurnSpeech(byeTurn, "Okay, ending our voice session.", "en-IN", settings, flushQueue = true)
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
                interruptSpeechInternal(BargeInTrigger.PARTIAL_STOP_INTENT, alreadyApproved = true)
                _lastReply.value = "Okay."
                VoiceSessionManager.recordReply("Okay.")
                return
            }
            VoiceControlIntent.NONE -> Unit
        }

        val settings = reloadVoiceSettings()
        activeSpeechLang = resolveRecognitionLang(settings, activeSpeechLang)
        voiceTurnPolicy.recordUserSpeech()

        // 1. Instant local Android device commands first (torch, volume, open apps, back/home, alarms).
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
                val localTurnId = LiveVoiceStateStore.nextTurnId()
                activeTurnIdRef.set(localTurnId)
                activeTurnStreamDone.set(true)
                nativeFallbackTurnId.set(-1L)
                loopController.syncExternalTurnId(localTurnId)
                loopController.onFirstSentenceReady(localTurnId)
                dispatchTurnSpeech(
                    turnId = localTurnId,
                    text = localReply,
                    preferredLang = resolveUtteranceLang(localReply, settings),
                    settings = settings,
                    flushQueue = true
                )
            }
            return
        }

        // 2. Ask ANKITA AI backend (/api/chat SSE — zero keys, full multi-provider failover,
        //    sentence-based streaming into TtsProviderRouter with zero silent truncation).
        val turnId = LiveVoiceStateStore.nextTurnId()
        activeTurnIdRef.set(turnId)
        activeTurnStreamDone.set(false)
        activeTurnSpeakingCount.set(0)
        nativeFallbackTurnId.set(-1L)
        loopController.onUserTranscript(transcript)
        loopController.syncExternalTurnId(turnId)
        LiveVoiceStateStore.appendHistory("user", transcript)
        LiveVoiceStateStore.update { it.copy(turnId = turnId) }
        syncLiveState(LiveVoiceState.THINKING, "Thinking...")

        val historySnapshot = LiveVoiceStateStore.getHistorySnapshot()
        var streamedAnySentence = false

        aiExecutor.execute {
            val reply = aiClient.ask(
                userMessage = transcript,
                history = historySnapshot,
                isCancelled = {
                    LiveVoiceStateStore.currentTurnId() != turnId ||
                        !running ||
                        AutomationControlState.isExecutionBlocked()
                },
                onSentence = onSentence@{ chunk ->
                    if (LiveVoiceStateStore.currentTurnId() != turnId) return@onSentence
                    if (!running || isPaused || isMuted || pausedBySystemInterruption) return@onSentence
                    if (AutomationControlState.isExecutionBlocked()) return@onSentence

                    streamedAnySentence = true
                    val isFirst = chunk.index == 0
                    if (isFirst) {
                        mainHandler.post {
                            if (LiveVoiceStateStore.currentTurnId() != turnId) return@post
                            if (AutomationControlState.isExecutionBlocked()) return@post
                            applyLoopAction(loopController.onFirstSentenceReady(turnId))
                        }
                    }
                    dispatchTurnSpeech(
                        turnId = turnId,
                        text = chunk.text,
                        preferredLang = resolveUtteranceLang(chunk.text, settings),
                        settings = settings,
                        flushQueue = isFirst
                    )
                }
            )

            mainHandler.post {
                if (LiveVoiceStateStore.currentTurnId() != turnId) return@post
                if (!running) return@post
                if (AutomationControlState.isExecutionBlocked()) {
                    if (AutomationControlState.isEmergencyStopped()) endLiveSessionAndStop()
                    return@post
                }

                activeTurnStreamDone.set(true)
                if (reply.ok && reply.text.isNotBlank()) {
                    voiceTurnPolicy.recordAssistantReply()
                    LiveVoiceStateStore.update {
                        it.copy(activeProvider = reply.providerName.ifBlank { it.activeProvider })
                    }
                    LiveVoiceStateStore.appendHistory("assistant", reply.text)
                    _lastReply.value = reply.text
                    VoiceSessionManager.recordReply(reply.text)
                    _status.value = reply.text

                    if (!streamedAnySentence && !isPaused && !isMuted && !pausedBySystemInterruption) {
                        applyLoopAction(loopController.onFirstSentenceReady(turnId))
                        dispatchTurnSpeech(
                            turnId = turnId,
                            text = reply.text,
                            preferredLang = resolveUtteranceLang(reply.text, settings),
                            settings = settings,
                            flushQueue = true
                        )
                    } else {
                        maybeCompleteTurnSpeech(turnId)
                    }
                } else if (reply.text.isNotBlank()) {
                    _lastReply.value = reply.text
                    _status.value = reply.text
                    val nextState = if (reply.errorCode == AutomationErrorCode.BRIDGE_DISCONNECTED) {
                        LiveVoiceState.RECONNECTING
                    } else {
                        LiveVoiceState.ERROR
                    }
                    syncLiveState(nextState, reply.text, if (nextState == LiveVoiceState.ERROR) reply.text else null)
                    if (liveSessionActive && !isPaused && !isMuted && !pausedBySystemInterruption) {
                        dispatchTurnSpeech(
                            turnId = turnId,
                            text = reply.text,
                            preferredLang = resolveUtteranceLang(reply.text, settings),
                            settings = settings,
                            flushQueue = true
                        )
                    } else {
                        maybeCompleteTurnSpeech(turnId)
                    }
                } else {
                    maybeCompleteTurnSpeech(turnId)
                }
            }
        }
    }

    private fun dispatchTurnSpeech(
        turnId: Long,
        text: String,
        preferredLang: String?,
        settings: VoiceSettings,
        flushQueue: Boolean
    ) {
        if (text.isBlank()) return
        if (!running || LiveVoiceStateStore.currentTurnId() != turnId || AutomationControlState.isExecutionBlocked()) return

        activeTurnSpeakingCount.incrementAndGet()
        try {
            ttsExecutor.execute {
                try {
                    if (LiveVoiceStateStore.currentTurnId() != turnId) return@execute
                    if (!running || AutomationControlState.isExecutionBlocked()) return@execute

                    // Keep a consistent voice for the entire turn once cloud falls back to native TTS,
                    // preventing MediaPlayer from overlapping queued Android TextToSpeech utterances.
                    val effectiveSettings = if (nativeFallbackTurnId.get() == turnId) {
                        settings.copy(ttsMode = VoiceTtsMode.LOCAL_ONLY)
                    } else {
                        settings
                    }

                    val result = ttsRouter.speakBlocking(
                        TtsSpeakRequest(
                            text = text,
                            preferredLang = preferredLang,
                            turnId = turnId,
                            flushQueue = flushQueue,
                            settings = effectiveSettings
                        )
                    )
                    val inCooldown = ttsRouter.isCloudInQuotaCooldown()
                    _diagnostics.update { current ->
                        val providerLabel = when (result.backendUsed) {
                            TtsBackendUsed.CLOUD -> "Cloud TTS"
                            TtsBackendUsed.NATIVE -> "On-Device TTS"
                            TtsBackendUsed.BLOCKED -> "Blocked by Safety"
                            TtsBackendUsed.CANCELLED -> current.currentTtsProvider
                            TtsBackendUsed.NONE -> "Idle"
                        }
                        current.copy(
                            currentTtsProvider = providerLabel,
                            fallbackReason = result.fallbackReason,
                            inQuotaCooldown = inCooldown
                        )
                    }
                    if (result.backendUsed == TtsBackendUsed.NATIVE &&
                        result.errorKind != CloudTtsErrorKind.DISABLED_BY_POLICY
                    ) {
                        nativeFallbackTurnId.compareAndSet(-1L, turnId)
                    }
                } catch (_: Exception) {
                    // Prevent shutdown races or unexpected TTS exceptions from escaping the worker thread.
                } finally {
                    activeTurnSpeakingCount.decrementAndGet()
                    mainHandler.post { maybeCompleteTurnSpeech(turnId) }
                }
            }
        } catch (_: Exception) {
            activeTurnSpeakingCount.decrementAndGet()
        }
    }

    private fun maybeCompleteTurnSpeech(turnId: Long) {
        if (turnId <= 0L) return
        if (activeTurnIdRef.get() != turnId || LiveVoiceStateStore.currentTurnId() != turnId) return
        if (!activeTurnStreamDone.get()) return
        if (activeTurnSpeakingCount.get() > 0) return
        if (isAnyTtsSpeaking()) return
        if (!liveSessionActive) return

        val action = loopController.onTtsCompleted(turnId)
        applyLoopAction(action)
    }

    private fun applyLoopAction(action: VoiceLoopAction) {
        when (action) {
            is VoiceLoopAction.ScheduleListen -> {
                if (liveSessionActive && !isPaused && !isMuted && !pausedBySystemInterruption && !AutomationControlState.isExecutionBlocked()) {
                    _diagnostics.update { it.copy(autoSleeping = false) }
                    syncLiveState(LiveVoiceState.LISTENING, action.detail)
                    scheduleNextListen(action.delayMs)
                }
            }
            is VoiceLoopAction.EnterState -> {
                if (liveSessionActive) syncLiveState(action.state, action.detail)
            }
            is VoiceLoopAction.AutoSleep -> {
                cancelAutoListen()
                isPaused = true
                speechManager.stopAndDestroy()
                wakeEngine.setPaused(true)
                LiveVoiceStateStore.setAudioLevel(0f)
                LiveVoiceStateStore.update { it.copy(paused = true) }
                _diagnostics.update { it.copy(autoSleeping = true) }
                syncLiveState(LiveVoiceState.PAUSED, action.reason)
            }
            is VoiceLoopAction.StopService -> {
                syncLiveState(LiveVoiceState.ERROR, error = action.reason)
                endLiveSessionAndStop()
            }
            is VoiceLoopAction.InterruptAndListen -> {
                syncLiveState(LiveVoiceState.INTERRUPTED, action.reason)
                scheduleNextListen(action.delayMs)
            }
            is VoiceLoopAction.StopAndClear -> {
                cancelAutoListen()
                aiClient.cancelActiveRequest()
                if (action.clearBuffers) ttsRouter.clearForRevoke() else ttsRouter.stop()
                speechManager.stopAndDestroy()
                if (liveSessionActive) syncLiveState(LiveVoiceState.PAUSED, action.reason)
            }
            is VoiceLoopAction.Ignored -> Unit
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
            if (isAnyTtsSpeaking()) {
                scheduleNextListen(350L)
                return@Runnable
            }
            if (voiceTurnPolicy.shouldAutoSleepForIdle()) {
                applyLoopAction(VoiceLoopAction.AutoSleep("Idle timeout reached — tap Resume to continue"))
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
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(150L))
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
        activeTurnStreamDone.set(true)
        nativeFallbackTurnId.set(-1L)
        loopController.onEndSession()
        bargeInCoordinator.reset()

        _isRunning.value = false
        _engineState.value = WakeEngineState.DISABLED
        _status.value = "Conversation ended"

        aiClient.cancelActiveRequest()
        ttsRouter.stop()
        routerSpeakingFlag.set(false)
        nativeSpeakingFlag.set(false)
        lastEmittedSpeaking.set(false)
        LiveVoiceStateStore.resetSession()
        unregisterNetworkObserver()
        audioFocusController.release()
        overlayController.hide()
        wakeEngine.stop()
        speechManager.stopAndDestroy()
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
        const val ACTION_STOP_LISTENING = "com.ankita.companion.action.STOP_LISTENING"
        const val ACTION_INTERRUPT_SPEECH = "com.ankita.companion.action.INTERRUPT_SPEECH"
        const val ACTION_CANCEL_SPEECH = "com.ankita.companion.action.CANCEL_SPEECH"
        const val ACTION_SHOW_OVERLAY = "com.ankita.companion.action.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.ankita.companion.action.HIDE_OVERLAY"
        const val ACTION_LISTEN_COMMAND = "com.ankita.companion.action.LISTEN_COMMAND"
        const val EXTRA_WAKE_COMMAND = "com.ankita.companion.extra.WAKE_COMMAND"
        const val EXTRA_LANG = "com.ankita.companion.extra.LANG"

        @Volatile
        private var activeInstance: WakeWordService? = null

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

        private val _diagnostics = MutableStateFlow(VoiceRuntimeDiagnostics())
        val diagnostics: StateFlow<VoiceRuntimeDiagnostics> = _diagnostics.asStateFlow()

        fun applyVoiceSettingsNow() {
            activeInstance?.reloadVoiceSettings()
        }

        fun clearVoiceHistory() {
            VoiceDashboardHelper.clearInMemoryVoiceHistory()
            _lastHeard.value = ""
            _lastReply.value = ""
        }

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
        fun stopListening(context: Context) = sendSimpleAction(context, ACTION_STOP_LISTENING)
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

        /**
         * Synchronously halts active AI/Cloud/Native TTS and wipes audio buffers
         * immediately when Emergency Stop is triggered.
         */
        fun forceStopForEmergencyStop(context: Context) {
            activeInstance?.emergencyStopImmediate()
            if (_isRunning.value) {
                sendSimpleAction(context, ACTION_END_SESSION)
            }
        }

        /**
         * Synchronously stops active speech and pauses microphone capture when Pause All activates.
         */
        fun forcePauseForPauseAll(context: Context) {
            activeInstance?.pauseForPauseAllImmediate()
            if (_isRunning.value) {
                sendSimpleAction(context, ACTION_INTERRUPT_SPEECH)
            }
        }

        /**
         * Synchronously cancels Cloud/Native TTS, zero-fills audio buffers, resets quota cooldown,
         * and clears conversation/transcript state during Revoke & Clear Local Data.
         */
        fun clearVoiceBuffersForRevoke(context: Context) {
            val instance = activeInstance
            if (instance != null) {
                instance.revokeClearImmediate()
            } else {
                LiveVoiceStateStore.clearHistory()
                LiveVoiceStateStore.resetSession()
                VoiceSessionManager.clearForRevoke()
                _lastHeard.value = ""
                _lastReply.value = ""
                _status.value = "Connection revoked — voice buffers cleared"
            }
            _diagnostics.update { VoiceRuntimeDiagnostics() }
            if (_isRunning.value) {
                sendSimpleAction(context, ACTION_END_SESSION)
            }
        }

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
