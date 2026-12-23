package com.ankita.companion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

enum class WakeEngineState {
    DISABLED,
    PERMISSION_DENIED,
    STANDBY_AWAITING_MODEL,
    LISTENING_LOCAL_PCM,
    PAUSED_FOR_TTS,
    ERROR
}

data class WakeEngineStatus(
    val state: WakeEngineState,
    val wakePhrase: String,
    val engineName: String,
    val modelInstalled: Boolean,
    val modelPath: String,
    val rmsLevel: Float,
    val message: String
)

/**
 * Pluggable offline, zero-cost wake-word engine interface for "Hey ANKITA".
 *
 * Supported future zero-cost drop-in models (Apache-2.0 / MIT, NO paid SDKs):
 * 1. openWakeWord (Apache-2.0): custom ONNX keyword model -> hey_ankita.onnx
 * 2. Sherpa-ONNX Keyword Spotter (Apache-2.0): multilingual KWS model -> keywords.txt ("Hey ANKITA")
 *
 * HONESTY GUARANTEE:
 * - Never uploads microphone audio to any cloud API.
 * - Never uses Android SpeechRecognizer as a fake always-on wake-word loop.
 * - Never fakes a wake-word detection when no local keyword model is installed.
 */
interface WakeWordEngine {
    fun start(onDetected: (confidence: Float) -> Unit, onStatus: (WakeEngineStatus) -> Unit)
    fun setPaused(paused: Boolean)
    fun stop()
}

/**
 * Zero-cost local 16kHz mono PCM standby engine.
 * Captures frames strictly in RAM with low CPU using Android's AudioRecord + AEC/NS,
 * computes RMS voice-activity energy, and checks whether a local Apache-2.0 ONNX
 * keyword model file exists in app storage (`files/models/hey_ankita.onnx` or `files/models/sherpa-kws/`).
 *
 * When the model file is NOT yet installed, it transparently reports [WakeEngineState.STANDBY_AWAITING_MODEL]
 * and does NOT falsely claim "Hey ANKITA" keyword detection is active.
 */
class LocalPcmWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = PREFERRED_WAKE_PHRASE
) : WakeWordEngine {

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    fun resolveModelFile(): File {
        val modelsDir = File(context.filesDir, "models")
        val onnxFile = File(modelsDir, "hey_ankita.onnx")
        if (onnxFile.exists() && onnxFile.length() > 1024L) return onnxFile
        return File(modelsDir, "sherpa-kws/tokens.txt")
    }

    fun isModelInstalled(): Boolean = resolveModelFile().exists()

    @SuppressLint("MissingPermission")
    override fun start(onDetected: (confidence: Float) -> Unit, onStatus: (WakeEngineStatus) -> Unit) {
        if (running.getAndSet(true)) return

        val modelFile = resolveModelFile()
        val modelPresent = modelFile.exists()

        if (!PermissionManager.hasRecordAudio(context)) {
            running.set(false)
            onStatus(
                WakeEngineStatus(
                    state = WakeEngineState.PERMISSION_DENIED,
                    wakePhrase = wakePhrase,
                    engineName = "Local PCM Standby (Apache-2.0 ONNX Ready)",
                    modelInstalled = modelPresent,
                    modelPath = modelFile.absolutePath,
                    rmsLevel = 0f,
                    message = "Microphone permission is required for local wake-word standby."
                )
            )
            return
        }

        // Honest reporting: do not spin up a wasteful mic loop or fake detection without a keyword model.
        if (!modelPresent) {
            onStatus(
                WakeEngineStatus(
                    state = WakeEngineState.STANDBY_AWAITING_MODEL,
                    wakePhrase = wakePhrase,
                    engineName = "Local PCM Standby (openWakeWord / Sherpa-ONNX Ready)",
                    modelInstalled = false,
                    modelPath = modelFile.absolutePath,
                    rmsLevel = 0f,
                    message = "Ready for offline \"$wakePhrase\" model. Add free Apache-2.0 hey_ankita.onnx to files/models/ (use Talk Now button meanwhile — no fake SpeechRecognizer loop)."
                )
            )
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SIZE_SAMPLES * 4)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
        } catch (e: Exception) {
            running.set(false)
            onStatus(
                WakeEngineStatus(
                    state = WakeEngineState.ERROR,
                    wakePhrase = wakePhrase,
                    engineName = "Local PCM Standby",
                    modelInstalled = true,
                    modelPath = modelFile.absolutePath,
                    rmsLevel = 0f,
                    message = "Failed to open local AudioRecord: ${e.message ?: "error"}"
                )
            )
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            running.set(false)
            onStatus(
                WakeEngineStatus(
                    state = WakeEngineState.ERROR,
                    wakePhrase = wakePhrase,
                    engineName = "Local PCM Standby",
                    modelInstalled = true,
                    modelPath = modelFile.absolutePath,
                    rmsLevel = 0f,
                    message = "AudioRecord failed to initialize (mic busy or denied)."
                )
            )
            return
        }

        audioRecord = record
        attachHardwareAudioEffects(record.audioSessionId)
        record.startRecording()

        workerThread = Thread({
            val pcmBuffer = ShortArray(FRAME_SIZE_SAMPLES)
            var lastStatusEmitMs = 0L

            while (running.get()) {
                if (paused.get() || VoiceSessionManager.isMicSuppressedByEchoGuard()) {
                    try {
                        Thread.sleep(80L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                val read = try {
                    record.read(pcmBuffer, 0, pcmBuffer.size)
                } catch (_: Exception) {
                    -1
                }
                if (read <= 0) {
                    try {
                        Thread.sleep(20L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                val rms = computeNormalizedRms(pcmBuffer, read)
                val now = System.currentTimeMillis()
                if (now - lastStatusEmitMs > 400L) {
                    lastStatusEmitMs = now
                    onStatus(
                        WakeEngineStatus(
                            state = WakeEngineState.LISTENING_LOCAL_PCM,
                            wakePhrase = wakePhrase,
                            engineName = "Local PCM Gate (ONNX Runtime Adapter Pending)",
                            modelInstalled = true,
                            modelPath = modelFile.absolutePath,
                            rmsLevel = rms,
                            message = "Model file detected. Attach Sherpa-ONNX / ONNX Runtime dependency to run live \"$wakePhrase\" inference locally."
                        )
                    )
                }
                // Deliberately does NOT fire onDetected(rms) based on volume alone —
                // real keyword inference requires ONNX Runtime / Sherpa-ONNX JNI scoring.
            }
        }, "AnkitaLocalWakePcm").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
            start()
        }
    }

    override fun setPaused(paused: Boolean) {
        this.paused.set(paused)
    }

    override fun stop() {
        running.set(false)
        paused.set(false)
        workerThread?.interrupt()
        workerThread = null
        try {
            aec?.release()
        } catch (_: Exception) {
        }
        aec = null
        try {
            ns?.release()
        } catch (_: Exception) {
        }
        ns = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun attachHardwareAudioEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
    }

    private fun computeNormalizedRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
        }
        return (sqrt(sumSq / count) * 4.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val PREFERRED_WAKE_PHRASE = "Hey ANKITA"
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SIZE_SAMPLES = 1280 // 80ms frame @ 16kHz (standard for openWakeWord)
    }
}
