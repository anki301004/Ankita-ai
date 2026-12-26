package com.ankita.studentaiassistant;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;

import androidx.core.app.NotificationCompat;

/**
 * Dedicated foreground service exclusively responsible for the Floating Voice Overlay orb.
 *
 * Isolation guarantees:
 * - Does NOT check, request, or require RECORD_AUDIO permission.
 * - Does NOT declare or start FOREGROUND_SERVICE_TYPE_MICROPHONE.
 * - Does NOT create WakeWordEngine or AudioFocusController.
 * - Does NOT start or stop WakeWordService (safe no-op sync only if WakeWordService is already running).
 * - Reports real outcome via OperationCallback after window attachment/removal completes.
 */
public class FloatingOverlayService extends Service {

    public static final String CHANNEL_ID = "ankita_floating_overlay_channel";
    public static final int NOTIFICATION_ID = 4103;

    public static final String ACTION_SHOW = "com.ankita.studentaiassistant.OVERLAY_SHOW";
    public static final String ACTION_HIDE = "com.ankita.studentaiassistant.OVERLAY_HIDE";
    public static final String ACTION_EXPAND = "com.ankita.studentaiassistant.OVERLAY_EXPAND";
    public static final String ACTION_COLLAPSE = "com.ankita.studentaiassistant.OVERLAY_COLLAPSE";
    public static final String ACTION_TOGGLE_MUTE = "com.ankita.studentaiassistant.OVERLAY_TOGGLE_MUTE";
    public static final String ACTION_TOGGLE_PAUSE = "com.ankita.studentaiassistant.OVERLAY_TOGGLE_PAUSE";

    public interface OperationCallback {
        void onResult(boolean ok, String errorCode, String message);
    }

    private static volatile FloatingOverlayService activeInstance = null;
    private static volatile boolean serviceRunning = false;
    private static volatile boolean overlayVisible = false;
    private static volatile boolean overlayExpanded = false;
    private static volatile boolean muted = false;
    private static volatile boolean paused = false;
    private static volatile String statusMessage = "Hidden";
    private static volatile String lastError = null;
    private static volatile FloatingVoiceOverlayController.OverlayState externalState =
        FloatingVoiceOverlayController.OverlayState.IDLE;
    private static volatile String externalDetail = null;

    private static final Object CALLBACK_LOCK = new Object();
    private static OperationCallback pendingShowCallback = null;
    private static OperationCallback pendingHideCallback = null;

    private FloatingVoiceOverlayController overlayController;

    public static boolean isServiceRunning() {
        return serviceRunning;
    }

    public static boolean isOverlayVisible() {
        return overlayVisible;
    }

    public static boolean isOverlayExpanded() {
        return overlayExpanded;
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

    public static boolean canDrawOverlay(Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(context);
        }
        return true;
    }

    public static void setPendingShowCallback(OperationCallback cb) {
        synchronized (CALLBACK_LOCK) {
            pendingShowCallback = cb;
        }
    }

    public static void setPendingHideCallback(OperationCallback cb) {
        synchronized (CALLBACK_LOCK) {
            pendingHideCallback = cb;
        }
    }

    private static void completePendingShow(boolean ok, String errorCode, String message) {
        OperationCallback cb;
        synchronized (CALLBACK_LOCK) {
            cb = pendingShowCallback;
            pendingShowCallback = null;
        }
        if (cb != null) {
            cb.onResult(ok, errorCode, message);
        }
    }

    private static boolean failPendingShowIfWaiting(String errorCode, String message) {
        OperationCallback cb;
        synchronized (CALLBACK_LOCK) {
            cb = pendingShowCallback;
            if (cb == null) {
                return false;
            }
            pendingShowCallback = null;
        }
        cb.onResult(false, errorCode, message);
        return true;
    }

    private static void completePendingHide(boolean ok, String errorCode, String message) {
        OperationCallback cb;
        synchronized (CALLBACK_LOCK) {
            cb = pendingHideCallback;
            pendingHideCallback = null;
        }
        if (cb != null) {
            cb.onResult(ok, errorCode, message);
        }
    }

    /**
     * Safe cross-service visual update called by WakeWordService when it changes state.
     * Strictly a no-op if FloatingOverlayService is not currently running.
     */
    public static void updateWakeStatusIfRunning(
        FloatingVoiceOverlayController.OverlayState state,
        String detail,
        boolean nextMuted,
        boolean nextPaused
    ) {
        externalState = state != null ? state : FloatingVoiceOverlayController.OverlayState.IDLE;
        externalDetail = detail;
        muted = nextMuted;
        paused = nextPaused;
        FloatingOverlayService svc = activeInstance;
        if (svc != null && serviceRunning) {
            svc.renderCurrentSnapshot();
        }
    }

    public static void clearWakeStatusIfRunning() {
        externalState = FloatingVoiceOverlayController.OverlayState.IDLE;
        externalDetail = null;
        FloatingOverlayService svc = activeInstance;
        if (svc != null && serviceRunning) {
            svc.renderCurrentSnapshot();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        createNotificationChannel();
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
                hideAndStop();
            }

            @Override
            public void onVisibilityChanged(boolean visible, boolean expanded) {
                boolean wasVisible = overlayVisible;
                overlayVisible = visible;
                overlayExpanded = expanded;
                if (visible) {
                    lastError = null;
                    statusMessage = expanded ? "Expanded" : "Visible";
                    if (!wasVisible) {
                        completePendingShow(true, "NONE", "Floating ANKITA voice orb is visible.");
                    }
                } else {
                    if (serviceRunning) {
                        statusMessage = "Hidden";
                    }
                    if (!wasVisible && failPendingShowIfWaiting(
                        "OVERLAY_ATTACH_FAILED",
                        "Android rejected adding the floating overlay window."
                    )) {
                        lastError = "Android rejected adding the floating overlay window.";
                        statusMessage = lastError;
                    }
                }
                MainActivity.emitWebEvent(
                    "ankita-device-status-changed",
                    "{\"overlayVisible\":" + visible + ",\"overlayExpanded\":" + expanded + "}"
                );
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_SHOW;

        if (ACTION_HIDE.equals(action)) {
            hideAndStop();
            return START_NOT_STICKY;
        }

        if (ACTION_EXPAND.equals(action)) {
            if (serviceRunning && overlayVisible && overlayController != null) {
                overlayController.expandPanel();
            }
            return START_NOT_STICKY;
        }

        if (ACTION_COLLAPSE.equals(action)) {
            if (serviceRunning && overlayVisible && overlayController != null) {
                overlayController.collapsePanel();
            }
            return START_NOT_STICKY;
        }

        if (ACTION_TOGGLE_MUTE.equals(action)) {
            if (serviceRunning) {
                toggleMuteInternal();
            }
            return START_NOT_STICKY;
        }

        if (ACTION_TOGGLE_PAUSE.equals(action)) {
            if (serviceRunning) {
                togglePauseInternal();
            }
            return START_NOT_STICKY;
        }

        // ACTION_SHOW: verify SYSTEM_ALERT_WINDOW only (never RECORD_AUDIO).
        if (!canDrawOverlay(this)) {
            lastError = "Display over other apps permission is required.";
            statusMessage = lastError;
            overlayVisible = false;
            overlayExpanded = false;
            serviceRunning = false;
            completePendingShow(false, "OVERLAY_PERMISSION_DENIED", lastError);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!ensureForegroundStarted()) {
            completePendingShow(false, "FOREGROUND_START_FAILED", lastError != null ? lastError : "Could not start overlay service.");
            stopSelf();
            return START_NOT_STICKY;
        }

        serviceRunning = true;
        lastError = null;
        if (overlayVisible && overlayController != null) {
            renderCurrentSnapshot();
            statusMessage = overlayExpanded ? "Expanded" : "Visible";
            completePendingShow(true, "NONE", "Floating ANKITA voice orb is already visible.");
        } else if (overlayController != null) {
            statusMessage = "Showing";
            overlayController.show();
            renderCurrentSnapshot();
        } else {
            lastError = "Overlay controller unavailable.";
            statusMessage = lastError;
            completePendingShow(false, "OVERLAY_UNAVAILABLE", lastError);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void toggleMuteInternal() {
        muted = !muted;
        WakeWordService.applyExternalMutePauseIfRunning(muted, paused);
        renderCurrentSnapshot();
        MainActivity.emitWebEvent(
            "ankita-overlay-state",
            "{\"muted\":" + muted + ",\"paused\":" + paused + "}"
        );
        MainActivity.emitWebEvent(
            "ankita-device-status-changed",
            "{\"muted\":" + muted + ",\"paused\":" + paused + "}"
        );
    }

    private void togglePauseInternal() {
        paused = !paused;
        WakeWordService.applyExternalMutePauseIfRunning(muted, paused);
        renderCurrentSnapshot();
        MainActivity.emitWebEvent(
            "ankita-overlay-state",
            "{\"muted\":" + muted + ",\"paused\":" + paused + "}"
        );
        MainActivity.emitWebEvent(
            "ankita-device-status-changed",
            "{\"muted\":" + muted + ",\"paused\":" + paused + "}"
        );
    }

    private void renderCurrentSnapshot() {
        if (overlayController == null) {
            return;
        }
        FloatingVoiceOverlayController.OverlayState st;
        String detail;
        if (muted) {
            st = FloatingVoiceOverlayController.OverlayState.MUTED;
            detail = "Muted";
        } else if (paused) {
            st = FloatingVoiceOverlayController.OverlayState.PAUSED;
            detail = "Paused";
        } else if (WakeWordService.isRunning()) {
            st = externalState != null ? externalState : FloatingVoiceOverlayController.OverlayState.IDLE;
            detail = externalDetail != null ? externalDetail : WakeWordService.getStatusMessage();
        } else {
            st = FloatingVoiceOverlayController.OverlayState.IDLE;
            detail = "Tap orb for quick actions";
        }
        overlayController.render(new FloatingVoiceOverlayController.Snapshot(
            st,
            detail,
            muted,
            paused,
            0f,
            overlayVisible,
            overlayExpanded
        ));
    }

    private void launchMainActivity(boolean triggerWake, String source) {
        Intent launch = new Intent(this, MainActivity.class);
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        );
        if (triggerWake) {
            launch.putExtra(WakeWordService.EXTRA_WAKE_WORD_TRIGGER, true);
            launch.putExtra(WakeWordService.EXTRA_WAKE_SOURCE, source);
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
        Notification notification = buildNotification("Floating shortcut orb active");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                );
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            return true;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e instanceof ForegroundServiceStartNotAllowedException) {
                lastError = "Android blocked background overlay start. Open ANKITA and try again.";
            } else {
                lastError = "Could not start floating overlay service: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            statusMessage = lastError;
            serviceRunning = false;
            return false;
        }
    }

    private void hideAndStop() {
        if (overlayController != null) {
            overlayController.hide();
        }
        overlayVisible = false;
        overlayExpanded = false;
        serviceRunning = false;
        statusMessage = "Hidden";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForegroundLegacy();
            }
        } catch (Exception ignored) {
        }
        completePendingHide(true, "NONE", "Hidden floating ANKITA voice orb.");
        MainActivity.emitWebEvent(
            "ankita-device-status-changed",
            "{\"overlayVisible\":false,\"overlayExpanded\":false,\"overlayServiceRunning\":false}"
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
        if (overlayController != null) {
            overlayController.hide();
        }
        overlayVisible = false;
        overlayExpanded = false;
        serviceRunning = false;
        statusMessage = "Hidden";
        completePendingHide(true, "NONE", "Floating ANKITA voice orb stopped.");
        completePendingShow(false, "SERVICE_DESTROYED", "Floating overlay service stopped before showing orb.");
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
                "ANKITA Floating Shortcut Orb",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Keeps the optional floating ANKITA shortcut orb available over other apps.");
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
        PendingIntent openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags);

        Intent hideIntent = new Intent(this, FloatingOverlayService.class);
        hideIntent.setAction(ACTION_HIDE);
        PendingIntent hidePi = PendingIntent.getService(this, 11, hideIntent, piFlags);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("ANKITA Floating Orb")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Hide", hidePi)
            .build();
    }
}
