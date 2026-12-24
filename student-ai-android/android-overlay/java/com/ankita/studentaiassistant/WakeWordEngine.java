package com.ankita.studentaiassistant;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;

import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-cost offline local 16kHz mono PCM wake-word standby engine.
 *
 * Honesty guarantees:
 * - Never uploads microphone audio to any cloud API.
 * - Never uses SpeechRecognizer as a fake always-on wake-word loop.
 * - Never fakes a wake-word detection when no local keyword model is installed.
 *
 * Supported future drop-in models (Apache-2.0 / MIT):
 * - files/models/hey_ankita.onnx (openWakeWord)
 * - files/models/sherpa-kws/tokens.txt (Sherpa-ONNX KWS)
 */
public final class WakeWordEngine {

    public static final String PREFERRED_WAKE_PHRASE = "Hey ANKITA";
    public static final int SAMPLE_RATE_HZ = 16000;
    public static final int FRAME_SIZE_SAMPLES = 1280; // 80ms frame @ 16kHz

    public enum State {
        DISABLED,
        PERMISSION_DENIED,
        STANDBY_AWAITING_MODEL,
        LISTENING_LOCAL_PCM,
        PAUSED,
        ERROR
    }

    public static final class Status {
        public final State state;
        public final String wakePhrase;
        public final String engineName;
        public final boolean modelInstalled;
        public final String modelPath;
        public final float rmsLevel;
        public final String message;

        public Status(
            State state,
            String wakePhrase,
            String engineName,
            boolean modelInstalled,
            String modelPath,
            float rmsLevel,
            String message
        ) {
            this.state = state;
            this.wakePhrase = wakePhrase;
            this.engineName = engineName;
            this.modelInstalled = modelInstalled;
            this.modelPath = modelPath;
            this.rmsLevel = rmsLevel;
            this.message = message;
        }
    }

    public interface DetectionListener {
        void onDetected(float confidence);
    }

    public interface StatusListener {
        void onStatus(Status status);
    }

    private final Context appContext;
    private final String wakePhrase;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private Thread workerThread;
    private AudioRecord audioRecord;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;

    public WakeWordEngine(Context context, String wakePhrase) {
        this.appContext = context.getApplicationContext();
        this.wakePhrase = (wakePhrase == null || wakePhrase.trim().isEmpty())
            ? PREFERRED_WAKE_PHRASE
            : wakePhrase.trim();
    }

    public File resolveModelFile() {
        File modelsDir = new File(appContext.getFilesDir(), "models");
        File onnxFile = new File(modelsDir, "hey_ankita.onnx");
        if (onnxFile.exists() && onnxFile.length() > 1024L) {
            return onnxFile;
        }
        return new File(modelsDir, "sherpa-kws/tokens.txt");
    }

    public boolean isModelInstalled() {
        return resolveModelFile().exists();
    }

    public boolean isRunning() {
        return running.get();
    }

    @SuppressLint("MissingPermission")
    public void start(DetectionListener onDetected, StatusListener onStatus) {
        if (running.getAndSet(true)) {
            return;
        }

        File modelFile = resolveModelFile();
        boolean modelPresent = modelFile.exists();

        boolean hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED;

        if (!hasMic) {
            running.set(false);
            onStatus.onStatus(new Status(
                State.PERMISSION_DENIED,
                wakePhrase,
                "Local PCM Standby (Apache-2.0 ONNX Ready)",
                modelPresent,
                modelFile.getAbsolutePath(),
                0f,
                "Microphone permission is required for local wake-word standby."
            ));
            return;
        }

        // Honest reporting: do not spin up a wasteful mic loop or fake detection without a keyword model.
        if (!modelPresent) {
            onStatus.onStatus(new Status(
                State.STANDBY_AWAITING_MODEL,
                wakePhrase,
                "Local PCM Standby (openWakeWord / Sherpa-ONNX Ready)",
                false,
                modelFile.getAbsolutePath(),
                0f,
                "Ready for offline \"" + wakePhrase + "\" model. Add free Apache-2.0 hey_ankita.onnx to files/models/ (use floating orb or Talk Live meanwhile)."
            ));
            return;
        }

        int minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBuf < FRAME_SIZE_SAMPLES * 4) {
            minBuf = FRAME_SIZE_SAMPLES * 4;
        }

        AudioRecord record;
        try {
            record = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            );
        } catch (Exception e) {
            running.set(false);
            onStatus.onStatus(new Status(
                State.ERROR,
                wakePhrase,
                "Local PCM Standby",
                true,
                modelFile.getAbsolutePath(),
                0f,
                "Failed to open local AudioRecord: " + (e.getMessage() != null ? e.getMessage() : "error")
            ));
            return;
        }

        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            running.set(false);
            onStatus.onStatus(new Status(
                State.ERROR,
                wakePhrase,
                "Local PCM Standby",
                true,
                modelFile.getAbsolutePath(),
                0f,
                "AudioRecord failed to initialize (microphone busy or denied)."
            ));
            return;
        }

        audioRecord = record;
        attachHardwareAudioEffects(record.getAudioSessionId());
        record.startRecording();

        workerThread = new Thread(() -> {
            short[] pcmBuffer = new short[FRAME_SIZE_SAMPLES];
            long lastEmitMs = 0L;

            while (running.get()) {
                if (paused.get()) {
                    try {
                        Thread.sleep(80L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }

                int read;
                try {
                    read = record.read(pcmBuffer, 0, pcmBuffer.length);
                } catch (Exception ignored) {
                    read = -1;
                }
                if (read <= 0) {
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }

                float rms = computeNormalizedRms(pcmBuffer, read);
                long now = System.currentTimeMillis();
                if (now - lastEmitMs > 400L) {
                    lastEmitMs = now;
                    onStatus.onStatus(new Status(
                        State.LISTENING_LOCAL_PCM,
                        wakePhrase,
                        "Local PCM Gate (ONNX Runtime Adapter Pending)",
                        true,
                        modelFile.getAbsolutePath(),
                        rms,
                        "Model file detected. Attach Sherpa-ONNX / ONNX Runtime dependency to run live \"" + wakePhrase + "\" inference locally."
                    ));
                }
                // Deliberately does NOT fire onDetected(rms) based on volume alone —
                // real keyword inference requires ONNX Runtime / Sherpa-ONNX JNI scoring.
            }
        }, "AnkitaLocalWakePcm");
        workerThread.setDaemon(true);
        workerThread.setPriority(Thread.MIN_PRIORITY + 1);
        workerThread.start();
    }

    public void setPaused(boolean paused) {
        this.paused.set(paused);
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void stop() {
        running.set(false);
        paused.set(false);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        if (aec != null) {
            try {
                aec.release();
            } catch (Exception ignored) {
            }
            aec = null;
        }
        if (ns != null) {
            try {
                ns.release();
            } catch (Exception ignored) {
            }
            ns = null;
        }
        if (audioRecord != null) {
            try {
                audioRecord.stop();
            } catch (Exception ignored) {
            }
            try {
                audioRecord.release();
            } catch (Exception ignored) {
            }
            audioRecord = null;
        }
    }

    private void attachHardwareAudioEffects(int sessionId) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler created = AcousticEchoCanceler.create(sessionId);
                if (created != null) {
                    created.setEnabled(true);
                    aec = created;
                }
            }
        } catch (Exception ignored) {
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor created = NoiseSuppressor.create(sessionId);
                if (created != null) {
                    created.setEnabled(true);
                    ns = created;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private float computeNormalizedRms(short[] samples, int count) {
        if (count <= 0) {
            return 0f;
        }
        double sumSq = 0.0;
        for (int i = 0; i < count; i++) {
            double norm = samples[i] / 32768.0;
            sumSq += norm * norm;
        }
        float val = (float) (Math.sqrt(sumSq / count) * 4.0);
        if (val < 0f) return 0f;
        if (val > 1f) return 1f;
        return val;
    }
}
