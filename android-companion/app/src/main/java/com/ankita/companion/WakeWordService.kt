package com.ankita.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.regex.Pattern

/**
 * Persistent foreground microphone service that listens in the background for
 * "Ankita" / "Hey Ankita" / "Hay Ankita" / "अंकिता", executes native Android
 * commands immediately, and speaks replies aloud using Android TextToSpeech.
 */
class WakeWordService : Service(), TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null

    private var running = false
    private var isSpeaking = false
    private var armedForCommand = false
    private var lastTriggerMs = 0L

    private val armTimeoutRunnable = Runnable {
        armedForCommand = false
        _status.value = "Listening in background for \"Ankita\"..."
    }

    private val restartListenRunnable = Runnable {
        if (running && !isSpeaking) {
            startListeningInternal()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(this, this)
        acquirePartialWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        if (!running) {
            running = true
            _isRunning.value = true
            _status.value = "Listening in background for \"Ankita\"..."
            startForegroundSafely()
            mainHandler.postDelayed({ startListeningInternal() }, 250L)
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("en", "IN"))
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.US)
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                }

                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        isSpeaking = false
                        if (running) {
                            scheduleRestart(350L)
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post {
                        isSpeaking = false
                        if (running) {
                            scheduleRestart(500L)
                        }
                    }
                }
            })
            ttsReady = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        armedForCommand = false
        isSpeaking = false
        _isRunning.value = false
        _status.value = "Stopped"
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        releaseWakeLock()
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        running = false
        _isRunning.value = false
        _status.value = "Stopped"
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundSafely() {
        val notification = buildNotification("Listening for \"Ankita\" or \"Hey Ankita\"")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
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
            .setContentTitle("Ankita Voice Assistant")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Turn Off", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ankita Background Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Ankita listening in background for 'Ankita' or 'Hey Ankita'."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun startListeningInternal() {
        if (!running || isSpeaking) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            _status.value = "Speech recognition unavailable on this device"
            return
        }

        mainHandler.post {
            try {
                destroyRecognizer()
                val rec = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer = rec
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (armedForCommand) {
                            _status.value = "Armed — speak your command..."
                        } else {
                            _status.value = "Listening in background for \"Ankita\"..."
                        }
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onError(error: Int) {
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 300L
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 900L
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                _status.value = "Microphone permission needed"
                                running = false
                                _isRunning.value = false
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                                return
                            }
                            else -> 700L
                        }
                        if (running && !isSpeaking) {
                            scheduleRestart(delay)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull()?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            handleTranscript(text)
                        } else if (running && !isSpeaking) {
                            scheduleRestart(300L)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        // Only act on final results to avoid false mid-sentence triggers
                    }
                })

                val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                rec.startListening(recIntent)
            } catch (_: Exception) {
                if (running && !isSpeaking) scheduleRestart(1200L)
            }
        }
    }

    private fun destroyRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartListenRunnable)
        mainHandler.postDelayed(restartListenRunnable, delayMs)
    }

    private fun handleTranscript(transcript: String) {
        val now = System.currentTimeMillis()
        if (armedForCommand) {
            mainHandler.removeCallbacks(armTimeoutRunnable)
            armedForCommand = false
            val wake = matchWake(transcript)
            val cmd = if (wake != null) wake.ifBlank { transcript } else transcript
            if (cmd.isNotBlank()) {
                executeCommand(cmd)
            } else {
                scheduleRestart(350L)
            }
            return
        }

        val commandAfterWake = matchWake(transcript)
        if (commandAfterWake == null) {
            scheduleRestart(280L)
            return
        }

        if (now - lastTriggerMs < 1500L) {
            scheduleRestart(400L)
            return
        }
        lastTriggerMs = now
        vibrateShort()

        if (commandAfterWake.isBlank()) {
            // Bare "Ankita" / "Hey Ankita" — confirm and listen for follow-up command
            armedForCommand = true
            _lastHeard.value = transcript
            _status.value = "Yes! Speak your command..."
            mainHandler.removeCallbacks(armTimeoutRunnable)
            mainHandler.postDelayed(armTimeoutRunnable, 8000L)
            speak("Yes, I am listening.")
        } else {
            executeCommand(commandAfterWake)
        }
    }

    private fun matchWake(raw: String): String? {
        val m = WAKE_PATTERN.matcher(raw.trim())
        if (!m.find()) return null
        val after = raw.trim().substring(m.end()).trim(' ', ',', '.', ':', ';', '!', '?')
        return after
    }

    private fun executeCommand(command: String) {
        _lastHeard.value = command
        val lower = command.lowercase(Locale.ROOT).trim()
        val svc = GestureAccessibilityService.instance

        val reply = when {
            lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light on") -> {
                if (svc != null) svc.setFlashlight("on").second else "Enable Accessibility first."
            }
            lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light off") -> {
                if (svc != null) svc.setFlashlight("off").second else "Enable Accessibility first."
            }
            lower.contains("torch") || lower.contains("flashlight") -> {
                if (svc != null) svc.setFlashlight("toggle").second else "Enable Accessibility first."
            }
            lower.contains("volume up") || lower.contains("louder") -> {
                if (svc != null) svc.adjustDeviceVolume("up").second else "Enable Accessibility first."
            }
            lower.contains("volume down") || lower.contains("quieter") -> {
                if (svc != null) svc.adjustDeviceVolume("down").second else "Enable Accessibility first."
            }
            lower.contains("mute") -> {
                if (svc != null) svc.adjustDeviceVolume("mute").second else "Enable Accessibility first."
            }
            lower.contains("battery") || lower.contains("device status") -> {
                if (svc != null) {
                    val info = svc.getDeviceTelemetry()
                    val pct = info.optInt("batteryPercent", -1)
                    val ram = info.optDouble("ramUsedGb", 0.0)
                    val totalRam = info.optDouble("ramTotalGb", 0.0)
                    if (pct >= 0) "Battery is $pct percent. RAM used $ram of $totalRam gigabytes."
                    else "Device status read."
                } else {
                    "Enable Accessibility to read battery and status."
                }
            }
            lower.contains("scroll down") -> {
                if (svc != null) { svc.scrollDown(); "Scrolled down." } else "Enable Accessibility first."
            }
            lower.contains("scroll up") -> {
                if (svc != null) { svc.scrollUp(); "Scrolled up." } else "Enable Accessibility first."
            }
            lower == "back" || lower.contains("go back") -> {
                if (svc != null) { svc.performBack(); "Going back." } else "Enable Accessibility first."
            }
            lower == "home" || lower.contains("go home") -> {
                if (svc != null) { svc.performHome(); "Going home." } else "Enable Accessibility first."
            }
            lower.contains("recents") || lower.contains("recent apps") -> {
                if (svc != null) { svc.performRecents(); "Opened recent apps." } else "Enable Accessibility first."
            }
            lower.contains("notification") -> {
                if (svc != null) { svc.openNotificationsShade(); "Opened notifications." } else "Enable Accessibility first."
            }
            lower.contains("quick settings") -> {
                if (svc != null) { svc.openQuickSettingsShade(); "Opened quick settings." } else "Enable Accessibility first."
            }
            lower.contains("screenshot") -> {
                if (svc != null) svc.takeDeviceScreenshot().second else "Enable Accessibility first."
            }
            lower.contains("lock screen") || lower.contains("lock phone") -> {
                if (svc != null) svc.lockDeviceScreen().second else "Enable Accessibility first."
            }
            lower.contains("wifi") || lower.contains("wi-fi") -> {
                if (svc != null) svc.openSettingsPanel("wifi").second else "Enable Accessibility first."
            }
            lower.contains("bluetooth") -> {
                if (svc != null) svc.openSettingsPanel("bluetooth").second else "Enable Accessibility first."
            }
            lower.contains("timer") -> {
                val mins = extractFirstInt(lower)
                if (svc != null && mins != null) {
                    svc.setNativeTimer(mins * 60, "Ankita Timer").second
                } else {
                    "Say a number of minutes for the timer."
                }
            }
            lower.startsWith("open ") -> {
                val appName = command.substring(5).trim()
                if (svc != null && appName.isNotEmpty()) {
                    svc.openAppByName(appName).second
                } else {
                    "Enable Accessibility to open apps."
                }
            }
            else -> {
                // Bring Ankita Companion forward for visibility and acknowledge aloud
                val launch = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_WAKE_COMMAND, command)
                }
                startActivity(launch)
                "Got it: $command"
            }
        }

        _lastReply.value = reply
        _status.value = reply
        speak(reply)
    }

    private fun extractFirstInt(text: String): Int? {
        val m = Pattern.compile("(\\d+)").matcher(text)
        return if (m.find()) m.group(1)?.toIntOrNull() else null
    }

    private fun speak(text: String) {
        if (!ttsReady || tts == null) {
            scheduleRestart(900L)
            return
        }
        destroyRecognizer()
        isSpeaking = true
        val params = Bundle()
        val id = "ankita_${System.currentTimeMillis()}"
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        // Safety fallback in case UtteranceProgressListener.onDone is skipped
        mainHandler.postDelayed({
            if (isSpeaking) {
                isSpeaking = false
                if (running) scheduleRestart(400L)
            }
        }, (text.length * 90L).coerceIn(2500L, 12000L))
    }

    private fun vibrateShort() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(55L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(55L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    private fun acquirePartialWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AnkitaCompanion::WakeWordLock")
                .apply {
                    setReferenceCounted(false)
                    acquire(60 * 60 * 1000L) // Refreshable 1-hour lock
                }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    companion object {
        const val CHANNEL_ID = "ankita_wake_channel"
        const val NOTIFICATION_ID = 8766
        const val ACTION_STOP = "com.ankita.companion.action.STOP_WAKE_WORD"
        const val EXTRA_WAKE_COMMAND = "com.ankita.companion.extra.WAKE_COMMAND"

        private val WAKE_PATTERN: Pattern = Pattern.compile(
            "(?:^|[\\s,.!?])((?:hey|hay|hi|hello|ok|okay|oye|suno|sun|namaste|हे|हाय|हेलो|ओके|सुनो|अरे)\\s+)?(ankita|ankeeta|ankitha|an\\s+kita|ankit\\s*a|अंकिता|अंकित\\s*आ)(?:[\\s,.:;!?-]+|$)",
            Pattern.CASE_INSENSITIVE
        )

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _status = MutableStateFlow("Stopped")
        val status: StateFlow<String> = _status.asStateFlow()

        private val _lastHeard = MutableStateFlow("")
        val lastHeard: StateFlow<String> = _lastHeard.asStateFlow()

        private val _lastReply = MutableStateFlow("")
        val lastReply: StateFlow<String> = _lastReply.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WakeWordService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
