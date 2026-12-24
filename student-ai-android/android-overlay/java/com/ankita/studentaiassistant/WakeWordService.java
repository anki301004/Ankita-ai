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
 * Lean foreground microphone wake-word standby & floating voice orb service.
 *
 * The React/Vite WebView already owns chat, /api/live voice streaming, TTS, and API Manager.
 * This service hosts only native Android capabilities:
 * - LocalPcm WakeWordEngine (honest model-pending status; zero cloud uploads)
 * - AudioFocusController
 * - FloatingVoiceOverlayController (SYSTEM_ALERT_WINDOW)
 *
 * Android 14/15 safety: verifies RECORD_AUDIO runtime permission BEFORE calling
 * startForeground(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE).
 */
public class WakeWordService extends Service {

    public static final String CHANNEL_ID = "ankita_wake_word_channel";
    public static final int NOTIFICATION_ID = 4102;

    public static final String ACTION_START = "com.ankita.studentaiassistant.WAKE_START";
    public static final String ACTION_STOP = "com.ankita.studentaiassistant.WAKE_STOP";
    public static final String ACTION_SHOW_OVERLAY = "com.ankita.studentaiassistant.OVERLAY_SHOW";
    public static final String ACTION_HIDE_OVERLAY = "com.ankita.studentaiassistant.OVERLAY_HIDE";
    public static final String ACTION_TOGGLE_MUTE = "com.ankita.studentaiassistant.OVERLAY_TOGGLE_MUTE";
    public static final String ACTION_TOGGLE_PAUSE = "com.ankita.studentaiassistant.OVERLAY_TOGGLE_PAUSE";
    public static final String ACTION_EXPAND_OVERLAY = "com.ankita.studentaiassistant.OVERLAY_EXPAND";
    public static final String ACTION_COLLAPSE_OVERLAY = "com.ankita.studentaiassistant.OVERLAY_COLLAPSE";

    public static final String EXTRA_WAKE_WORD_TRIGGER = "ankita_wake_word_trigger";
    public static final String EXTRA_WAKE_SOURCE = "ankita_wake_source";

    private static volatile WakeWordService activeInstance = null;
    private static volatile boolean running = false;
    private static volatile boolean muted = false;
    private static volatile boolean paused = false;
    private static volatile boolean overlayVisible = false;
    private static volatile boolean overlayExpanded = false;
    private static volatile String statusMessage = "Stopped";
    private static volatile String engineState = WakeWordEngine.State.DISABLED.name();
    private static volatile boolean modelInstalled = false;

    private WakeWordEngine wakeEngine;
    private AudioFocusController audioFocusController;
    private FloatingVoiceOverlayController overlayController;

    public static boolean isRunning() {
        return running;
    }

    public static boolean isMuted() {
        return muted;
    }

    public static boolean isPaused() {
        return paused;
    }

    public static boolean isOverlayVisible() {
        return overlayVisible;
    }

    public static boolean isOverlayExpanded() {
        return overlayExpanded;
    }

    public static String getStatusMessage() {
        return statusMessage;
    }

    public static String getEngineState() {
        return engineState;
    }

    public static boolean isModelInstalled() {
        return modelInstalled;
    }

    public static boolean hasRecordAudioPermission(Context context) {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        createNotificationChannel();

        wakeEngine = new WakeWordEngine(this, WakeWordEngine.PREFERRED_WAKE_PHRASE);
        modelInstalled = wakeEngine.isModelInstalled();

        audioFocusController = new AudioFocusController(this, kind -> {
            if (kind == AudioFocusController.InterruptionKind.CALL_STARTED
                || kind == AudioFocusController.InterruptionKind.FOCUS_LOST) {
                paused = true;
                if (wakeEngine != null) {
                    wakeEngine.setPaused(true);
                }
                statusMessage = "Paused for call or other audio";
                renderOverlay();
            } else if (kind == AudioFocusController.InterruptionKind.FOCUS_GAINED) {
                if (!muted && running && wakeEngine != null) {
                    paused = false;
                    wakeEngine.setPaused(false);
                    statusMessage = "Standby active";
                    renderOverlay();
                }
            }
        });

        overlayController = new FloatingVoiceOverlayController(this, new FloatingVoiceOverlayController.Callbacks() {
            @Override
            public void onToggleMute() {
                toggleMuteInternal();
            }

            @Override
            public void onTogglePause() {
                togglePauseInternal();
            }

            @Override
            public void onOpenApp() {
                launchMainActivity(false, "overlay_open");
            }

            @Override
            public void onTriggerWake() {
                launchMainActivity(true, "overlay_talk");
            }

            @Override
            public void onHideOverlay() {
                if (overlayController != null) {
                    overlayController.hide();
                }
                if (!running) {
                    stopSelf();
                }
            }

            @Override
            public void onVisibilityChanged(boolean visible, boolean expanded) {
                overlayVisible = visible;
                overlayExpanded = expanded;
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }
        if (ACTION_HIDE_OVERLAY.equals(action)) {
            if (overlayController != null) {
                overlayController.hide();
            }
            if (!running) {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE_MUTE.equals(action)) {
            toggleMuteInternal();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE_PAUSE.equals(action)) {
            togglePauseInternal();
            return START_NOT_STICKY;
        }
        if (ACTION_EXPAND_OVERLAY.equals(action)) {
            if (overlayController != null) {
                overlayController.expandPanel();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_COLLAPSE_OVERLAY.equals(action)) {
            if (overlayController != null) {
                overlayController.collapsePanel();
            }
            return START_NOT_STICKY;
        }

        // For API 34+ microphone foreground service safety, RECORD_AUDIO MUST be granted
        // BEFORE startForeground() is invoked.
        if (!hasRecordAudioPermission(this)) {
            engineState = WakeWordEngine.State.PERMISSION_DENIED.name();
            statusMessage = "Microphone permission is required before starting the background voice service.";
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!ensureForegroundStarted()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_SHOW_OVERLAY.equals(action)) {
            if (overlayController != null && overlayController.canDrawOverlay()) {
                overlayController.show();
                renderOverlay();
            } else {
                statusMessage = "Grant Display over other apps permission to show the floating orb.";
            }
            return START_NOT_STICKY;
        }

        startStandbyInternal();
        return START_NOT_STICKY;
    }

    private void startStandbyInternal() {
        if (running) {
            renderOverlay();
            return;
        }
        running = true;
        muted = false;
        paused = false;

        if (overlayController != null && overlayController.canDrawOverlay()) {
            overlayController.show();
        }
        if (audioFocusController != null) {
            audioFocusController.requestSessionFocus();
        }

        wakeEngine.start(
            confidence -> {
                if (muted || paused) {
                    return;
                }
                launchMainActivity(true, "wake_word");
            },
            st -> {
                engineState = st.state.name();
                modelInstalled = st.modelInstalled;
                statusMessage = st.message;
                updateNotification(
                    st.modelInstalled
                        ? "Local standby for \"" + st.wakePhrase + "\""
                        : "Standby ready (floating orb active)"
                );
                renderOverlay();
            }
        );
    }

    private void toggleMuteInternal() {
        muted = !muted;
        if (wakeEngine != null) {
            wakeEngine.setPaused(muted || paused);
        }
        statusMessage = muted ? "Microphone muted" : "Standby ready";
        renderOverlay();
        MainActivity.emitWebEvent("ankita-overlay-state", "{\"muted\":" + muted + ",\"paused\":" + paused + "}");
    }

    private void togglePauseInternal() {
        paused = !paused;
        if (wakeEngine != null) {
            wakeEngine.setPaused(muted || paused);
        }
        statusMessage = paused ? "Standby paused" : "Standby ready";
        renderOverlay();
        MainActivity.emitWebEvent("ankita-overlay-state", "{\"muted\":" + muted + ",\"paused\":" + paused + "}");
    }

    private void renderOverlay() {
        if (overlayController == null) {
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
        } else if (running) {
            st = FloatingVoiceOverlayController.OverlayState.LISTENING;
        } else {
            st = FloatingVoiceOverlayController.OverlayState.IDLE;
        }
        overlayController.render(new FloatingVoiceOverlayController.Snapshot(
            st,
            statusMessage,
            muted,
            paused,
            0f,
            overlayVisible,
            overlayExpanded
        ));
    }

    private void launchMainActivity(boolean triggerWake, String source) {
        Intent launch = new Intent(this, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (triggerWake) {
            launch.putExtra(EXTRA_WAKE_WORD_TRIGGER, true);
            launch.putExtra(EXTRA_WAKE_SOURCE, source);
        }
        try {
            startActivity(launch);
        } catch (Exception ignored) {
        }
        if (triggerWake) {
            MainActivity.emitWebEvent("ankita-wake-word", "{\"source\":\"" + source + "\"}");
        }
    }

    private boolean ensureForegroundStarted() {
        Notification notification = buildNotification("ANKITA Student AI standby ready");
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
                statusMessage = "Android blocked background service start. Open ANKITA to start standby.";
            } else {
                statusMessage = "Could not start foreground voice service: " + (e.getMessage() != null ? e.getMessage() : "error");
            }
            engineState = WakeWordEngine.State.ERROR.name();
            return false;
        }
    }

    private void stopEverything() {
        running = false;
        muted = false;
        paused = false;
        if (wakeEngine != null) {
            wakeEngine.stop();
        }
        if (audioFocusController != null) {
            audioFocusController.release();
        }
        if (overlayController != null) {
            overlayController.hide();
        }
        engineState = WakeWordEngine.State.DISABLED.name();
        statusMessage = "Stopped";
        try {
            stopForeground(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? STOP_FOREGROUND_REMOVE : true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        running = false;
        if (wakeEngine != null) {
            wakeEngine.stop();
        }
        if (audioFocusController != null) {
            audioFocusController.release();
        }
        if (overlayController != null) {
            overlayController.hide();
        }
        engineState = WakeWordEngine.State.DISABLED.name();
        statusMessage = "Stopped";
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
                "ANKITA Background Voice Standby",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Keeps local wake-word standby and floating voice orb responsive.");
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
            .setContentTitle("ANKITA Student AI Assistant")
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
