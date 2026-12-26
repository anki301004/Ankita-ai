package com.ankita.studentaiassistant;

import android.Manifest;
import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

/**
 * Foreground microphone wake-word standby service.
 *
 * Isolation guarantees (Phase F):
 * - Exclusively owns WakeWordEngine and AudioFocusController.
 * - Does NOT own, show, or hide FloatingOverlayService.
 * - Stopping WakeWordService NEVER hides an independently running overlay.
 * - Android 14/15 safety: verifies RECORD_AUDIO runtime permission BEFORE calling
 *   startForeground(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE).
 * - Honesty guarantee: detectionOperational is ALWAYS false until a real offline
 *   ONNX Runtime / Sherpa-ONNX keyword inference adapter is bundled and active.
 */
public class WakeWordService extends Service {

    public static final String CHANNEL_ID = "ankita_wake_word_channel";
    public static final int NOTIFICATION_ID = 4102;

    public static final String ACTION_START = "com.ankita.studentaiassistant.WAKE_START";
    public static final String ACTION_STOP = "com.ankita.studentaiassistant.WAKE_STOP";

    public static final String EXTRA_WAKE_WORD_TRIGGER = "ankita_wake_word_trigger";
    public static final String EXTRA_WAKE_SOURCE = "ankita_wake_source";

    public interface OperationCallback {
        void onResult(boolean ok, String errorCode, String message);
    }

    private static volatile WakeWordService activeInstance = null;
    private static volatile boolean running = false;
    private static volatile boolean muted = false;
    private static volatile boolean paused = false;
    private static volatile String statusMessage = "Stopped";
    private static volatile String lastError = null;
    private static volatile String engineState = WakeWordEngine.State.DISABLED.name();
    private static volatile boolean modelInstalled = false;
    // Honest flag: LocalPcm WakeWordEngine currently does not include ONNX/Sherpa JNI inference.
    private static volatile boolean detectionOperational = false;

    private static final Object CALLBACK_LOCK = new Object();
    private static OperationCallback pendingStartCallback = null;
    private static OperationCallback pendingStopCallback = null;

    private WakeWordEngine wakeEngine;
    private AudioFocusController audioFocusController;

    public static boolean isRunning() {
        return running;
    }

    public static boolean isMuted() {
        return muted;
    }

    public static boolean isPaused() {
        return paused;
    }

    public static String getStatusMessage() {
        return statusMessage;
    }

    public static String getLastError() {
        return lastError;
    }

    public static String getEngineState() {
        return engineState;
    }

    public static boolean isModelInstalled() {
        return modelInstalled;
    }

    public static boolean isDetectionOperational() {
        return running && modelInstalled && detectionOperational;
    }

    public static boolean hasRecordAudioPermission(Context context) {
        if (context == null) {
            return false;
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED;
    }

    public static void setPendingStartCallback(OperationCallback cb) {
        synchronized (CALLBACK_LOCK) {
            pendingStartCallback = cb;
        }
    }

    public static void setPendingStopCallback(OperationCallback cb) {
        synchronized (CALLBACK_LOCK) {
            pendingStopCallback = cb;
        }
    }

    private static void completePendingStart(boolean ok, String errorCode, String message) {
        OperationCallback cb;
        synchronized (CALLBACK_LOCK) {
            cb = pendingStartCallback;
            pendingStartCallback = null;
        }
        if (cb != null) {
            cb.onResult(ok, errorCode, message);
        }
    }

    private static void completePendingStop(boolean ok, String errorCode, String message) {
        OperationCallback cb;
        synchronized (CALLBACK_LOCK) {
            cb = pendingStopCallback;
            pendingStopCallback = null;
        }
        if (cb != null) {
            cb.onResult(ok, errorCode, message);
        }
    }

    /**
     * Safe no-op sync invoked by FloatingOverlayService when mute/pause is toggled from the orb.
     * NEVER starts WakeWordService if it is not already running.
     */
    public static void applyExternalMutePauseIfRunning(boolean nextMuted, boolean nextPaused) {
        WakeWordService svc = activeInstance;
        if (svc == null || !running) {
            return;
        }
        muted = nextMuted;
        paused = nextPaused;
        if (svc.wakeEngine != null) {
            svc.wakeEngine.setPaused(nextMuted || nextPaused);
        }
        if (nextMuted) {
            statusMessage = "Microphone muted";
        } else if (nextPaused) {
            statusMessage = "Standby paused";
        } else {
            statusMessage = modelInstalled
                ? "Model file detected (inference adapter pending)"
                : "Standby awaiting offline wake-word model";
        }
        svc.notifyOverlayIfRunning();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        createNotificationChannel();

        wakeEngine = new WakeWordEngine(this, WakeWordEngine.PREFERRED_WAKE_PHRASE);
        modelInstalled = wakeEngine.isModelInstalled();
        detectionOperational = false;

        audioFocusController = new AudioFocusController(this, kind -> {
            if (kind == AudioFocusController.InterruptionKind.CALL_STARTED
                || kind == AudioFocusController.InterruptionKind.FOCUS_LOST) {
                paused = true;
                if (wakeEngine != null) {
                    wakeEngine.setPaused(true);
                }
                statusMessage = "Paused for call or other audio";
                notifyOverlayIfRunning();
            } else if (kind == AudioFocusController.InterruptionKind.FOCUS_GAINED) {
                if (!muted && running && wakeEngine != null) {
                    paused = false;
                    wakeEngine.setPaused(false);
                    statusMessage = modelInstalled
                        ? "Model file detected (inference adapter pending)"
                        : "Standby awaiting offline wake-word model";
                    notifyOverlayIfRunning();
                }
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            stopWakeOnly();
            return START_NOT_STICKY;
        }

        // For API 34+ microphone foreground service safety, RECORD_AUDIO MUST be granted
        // BEFORE startForeground() is invoked.
        if (!hasRecordAudioPermission(this)) {
            engineState = WakeWordEngine.State.PERMISSION_DENIED.name();
            lastError = "Microphone permission is required before starting the background wake-word service.";
            statusMessage = lastError;
            running = false;
            detectionOperational = false;
            completePendingStart(false, "MIC_PERMISSION_DENIED", lastError);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!ensureForegroundStarted()) {
            completePendingStart(false, "FOREGROUND_START_FAILED", lastError != null ? lastError : "Could not start wake-word service.");
            stopSelf();
            return START_NOT_STICKY;
        }

        startStandbyInternal();
        return START_NOT_STICKY;
    }

    private void startStandbyInternal() {
        if (running) {
            completePendingStart(true, "NONE", statusMessage);
            notifyOverlayIfRunning();
            return;
        }
        running = true;
        muted = false;
        paused = false;
        lastError = null;
        detectionOperational = false;

        if (audioFocusController != null) {
            audioFocusController.requestSessionFocus();
        }

        wakeEngine.start(
            confidence -> {
                if (muted || paused) {
                    return;
                }
                launchMainActivity("wake_word");
            },
            st -> {
                engineState = st.state.name();
                modelInstalled = st.modelInstalled;
                // Keep detectionOperational false until real ONNX/Sherpa keyword inference is wired.
                detectionOperational = false;
                statusMessage = st.message;
                updateNotification(
                    st.modelInstalled
                        ? "Standby (model detected, inference pending)"
                        : "Standby awaiting offline wake-word model"
                );
                notifyOverlayIfRunning();
                MainActivity.emitWebEvent(
                    "ankita-device-status-changed",
                    "{\"wakeServiceRunning\":" + running + ",\"wakeEngineState\":\"" + engineState + "\"}"
                );
            }
        );

        completePendingStart(true, "NONE", statusMessage);
    }

    private void notifyOverlayIfRunning() {
        if (!FloatingOverlayService.isServiceRunning()) {
            return;
        }
        FloatingVoiceOverlayController.OverlayState st;
        if (muted) {
            st = FloatingVoiceOverlayController.OverlayState.MUTED;
        } else if (paused) {
            st = FloatingVoiceOverlayController.OverlayState.PAUSED;
        } else if (WakeWordEngine.State.PERMISSION_DENIED.name().equals(engineState)
            || WakeWordEngine.State.ERROR.name().equals(engineState)) {
            st = FloatingVoiceOverlayController.OverlayState.ERROR;
        } else if (running && isDetectionOperational()) {
            st = FloatingVoiceOverlayController.OverlayState.LISTENING;
        } else {
            st = FloatingVoiceOverlayController.OverlayState.IDLE;
        }
        FloatingOverlayService.updateWakeStatusIfRunning(st, statusMessage, muted, paused);
    }

    private void launchMainActivity(String source) {
        Intent launch = new Intent(this, MainActivity.class);
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        );
        launch.putExtra(EXTRA_WAKE_WORD_TRIGGER, true);
        launch.putExtra(EXTRA_WAKE_SOURCE, source);
        try {
            startActivity(launch);
        } catch (Exception ignored) {
        }
        MainActivity.emitWebEvent("ankita-wake-word", "{\"source\":\"" + source + "\"}");
    }

    private boolean ensureForegroundStarted() {
        Notification notification = buildNotification("ANKITA microphone standby");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                );
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            return true;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e instanceof ForegroundServiceStartNotAllowedException) {
                lastError = "Android blocked background microphone service start. Open ANKITA and try again.";
            } else {
                lastError = "Could not start foreground wake-word service: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            statusMessage = lastError;
            engineState = WakeWordEngine.State.ERROR.name();
            running = false;
            return false;
        }
    }

    private void stopWakeOnly() {
        running = false;
        muted = false;
        paused = false;
        detectionOperational = false;
        if (wakeEngine != null) {
            wakeEngine.stop();
        }
        if (audioFocusController != null) {
            audioFocusController.release();
        }
        engineState = WakeWordEngine.State.DISABLED.name();
        statusMessage = "Stopped";
        // Intentionally do NOT hide FloatingOverlayService; only reset its wake display text if running.
        FloatingOverlayService.clearWakeStatusIfRunning();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForegroundLegacy();
            }
        } catch (Exception ignored) {
        }
        completePendingStop(true, "NONE", "Stopped ANKITA wake-word standby service.");
        MainActivity.emitWebEvent(
            "ankita-device-status-changed",
            "{\"wakeServiceRunning\":false,\"wakeEngineState\":\"DISABLED\"}"
        );
        stopSelf();
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundLegacy() {
        stopForeground(true);
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        running = false;
        detectionOperational = false;
        if (wakeEngine != null) {
            wakeEngine.stop();
        }
        if (audioFocusController != null) {
            audioFocusController.release();
        }
        engineState = WakeWordEngine.State.DISABLED.name();
        statusMessage = "Stopped";
        FloatingOverlayService.clearWakeStatusIfRunning();
        completePendingStop(true, "NONE", "Stopped ANKITA wake-word standby service.");
        completePendingStart(false, "SERVICE_DESTROYED", "Wake-word service stopped before initialization completed.");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "ANKITA Background Wake Word Standby",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Keeps local microphone wake-word standby active (no overlay ownership, no cloud audio uploads).");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent stopIntent = new Intent(this, WakeWordService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ANKITA Wake-Word Standby")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build();
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(text));
            }
        } catch (Exception ignored) {
        }
    }
}
