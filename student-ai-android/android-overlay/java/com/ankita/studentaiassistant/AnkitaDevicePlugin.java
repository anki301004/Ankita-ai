package com.ankita.studentaiassistant;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Capacitor native device plugin inside com.ankita.studentaiassistant.
 *
 * Phase F separation:
 * - FloatingOverlayService owns overlay visibility and never requires RECORD_AUDIO.
 * - WakeWordService exclusively owns microphone standby and never owns or hides the overlay.
 * - Operations resolve ok=true ONLY after the target service confirms acceptance/completion
 *   (bounded timeout avoids hanging calls if Android blocks or delays service startup).
 */
@CapacitorPlugin(name = "AnkitaDevice")
public class AnkitaDevicePlugin extends Plugin {

    private static final long SERVICE_ACK_TIMEOUT_MS = 1800L;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private JSObject buildStatusObject() {
        Context context = getContext();
        JSObject obj = new JSObject();
        obj.put("platform", "android");
        obj.put("sdkInt", Build.VERSION.SDK_INT);
        obj.put("accessibilityEnabled", GestureAccessibilityService.isConnected());
        obj.put("activePackage", GestureAccessibilityService.getActivePackageName());

        boolean canOverlay = FloatingOverlayService.canDrawOverlay(context);
        obj.put("overlayPermissionGranted", canOverlay);
        obj.put("overlayServiceRunning", FloatingOverlayService.isServiceRunning());
        obj.put("overlayVisible", FloatingOverlayService.isOverlayVisible());
        obj.put("overlayExpanded", FloatingOverlayService.isOverlayExpanded());
        obj.put("overlayStatusMessage", FloatingOverlayService.getStatusMessage());
        obj.put("overlayLastError", FloatingOverlayService.getLastError());

        boolean hasMic = WakeWordService.hasRecordAudioPermission(context);
        obj.put("recordAudioGranted", hasMic);
        obj.put("wakeServiceRunning", WakeWordService.isRunning());
        obj.put("wakeEngineState", WakeWordService.getEngineState());
        obj.put("wakeModelInstalled", WakeWordService.isModelInstalled());
        obj.put("wakeDetectionOperational", WakeWordService.isDetectionOperational());
        obj.put("wakeStatusMessage", WakeWordService.getStatusMessage());
        obj.put("wakeLastError", WakeWordService.getLastError());

        obj.put("muted", FloatingOverlayService.isServiceRunning() ? FloatingOverlayService.isMuted() : WakeWordService.isMuted());
        obj.put("paused", FloatingOverlayService.isServiceRunning() ? FloatingOverlayService.isPaused() : WakeWordService.isPaused());

        boolean ignoringBattery = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && context != null) {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                ignoringBattery = pm.isIgnoringBatteryOptimizations(context.getPackageName());
            }
        }
        obj.put("batteryOptimizationIgnored", ignoringBattery);
        return obj;
    }

    private void resolveOnce(
        PluginCall call,
        AtomicBoolean settled,
        boolean ok,
        String errorCode,
        String message
    ) {
        if (!settled.compareAndSet(false, true)) {
            return;
        }
        mainHandler.post(() -> {
            JSObject res = buildStatusObject();
            res.put("ok", ok);
            res.put("errorCode", errorCode != null ? errorCode : (ok ? "NONE" : "ERROR"));
            res.put("message", message != null ? message : "");
            call.resolve(res);
        });
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        call.resolve(buildStatusObject());
    }

    @PluginMethod
    public void getDeviceTelemetry(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        try {
            JSONObject telemetry = GestureAccessibilityService.getDeviceTelemetryStatic(context);
            call.resolve(JSObject.fromJSONObject(telemetry));
        } catch (Exception e) {
            call.reject("Telemetry error: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void executeAction(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        String rawAction = call.getString("action", "");
        String action = rawAction == null ? "" : rawAction.trim().toLowerCase(Locale.ROOT);
        String text = call.getString("text", "");
        Float x = call.getFloat("x");
        Float y = call.getFloat("y");
        Float endX = call.getFloat("endX");
        Float endY = call.getFloat("endY");
        Integer durationMs = call.getInt("durationMs");
        long safeDuration = durationMs != null ? durationMs.longValue() : 0L;

        GestureAccessibilityService.ActionOutcome outcome;

        if ("flashlight".equals(action) || "set_flashlight".equals(action) || "torch".equals(action)) {
            outcome = GestureAccessibilityService.setFlashlightStatic(context, text);
            resolveOutcome(call, outcome);
            return;
        }
        if ("set_volume".equals(action) || "volume".equals(action)) {
            outcome = GestureAccessibilityService.adjustDeviceVolumeStatic(context, text);
            resolveOutcome(call, outcome);
            return;
        }
        if ("open_settings".equals(action)) {
            outcome = GestureAccessibilityService.openSettingsPanelStatic(context, text);
            resolveOutcome(call, outcome);
            return;
        }
        if ("open_app".equals(action)) {
            outcome = GestureAccessibilityService.openAppByNameStatic(context, text);
            resolveOutcome(call, outcome);
            return;
        }
        if ("open_url".equals(action) || "open_uri".equals(action)) {
            outcome = GestureAccessibilityService.openUriStatic(context, text);
            resolveOutcome(call, outcome);
            return;
        }
        if ("set_native_alarm".equals(action)) {
            String[] parts = (text == null ? "" : text).split("\\|", 2);
            outcome = GestureAccessibilityService.setNativeAlarmStatic(
                context,
                parts.length > 0 ? parts[0] : "",
                parts.length > 1 ? parts[1] : ""
            );
            resolveOutcome(call, outcome);
            return;
        }
        if ("set_native_timer".equals(action)) {
            String[] parts = (text == null ? "" : text).split("\\|", 2);
            int sec = 60;
            try {
                sec = Integer.parseInt(parts[0].trim());
            } catch (Exception ignored) {
            }
            outcome = GestureAccessibilityService.setNativeTimerStatic(
                context,
                sec,
                parts.length > 1 ? parts[1] : ""
            );
            resolveOutcome(call, outcome);
            return;
        }

        GestureAccessibilityService svc = GestureAccessibilityService.getInstance();
        if (svc == null || !GestureAccessibilityService.isConnected()) {
            resolveOutcome(
                call,
                new GestureAccessibilityService.ActionOutcome(
                    false,
                    "ACCESSIBILITY_DISABLED",
                    "Enable ANKITA Accessibility Service in Settings -> Permissions for screen gestures and cross-app actions."
                )
            );
            return;
        }

        switch (action) {
            case "tap":
                outcome = (x == null || y == null)
                    ? new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing tap coordinates.")
                    : svc.tapNormalized(x, y, safeDuration > 0 ? safeDuration : 80L);
                break;
            case "long_press":
                outcome = (x == null || y == null)
                    ? new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing long press coordinates.")
                    : svc.longPressNormalized(x, y, safeDuration > 0 ? safeDuration : 650L);
                break;
            case "swipe":
                outcome = (x == null || y == null || endX == null || endY == null)
                    ? new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing swipe coordinates.")
                    : svc.swipeNormalized(x, y, endX, endY, safeDuration > 0 ? safeDuration : 320L);
                break;
            case "scroll_down":
                outcome = svc.scrollDown();
                break;
            case "scroll_up":
                outcome = svc.scrollUp();
                break;
            case "click_text":
                outcome = svc.clickNodeByText(text);
                break;
            case "type_text":
                outcome = svc.typeText(text, false);
                break;
            case "search":
                outcome = svc.typeText(text, true);
                break;
            case "press_back":
                outcome = svc.performBack();
                break;
            case "press_home":
                outcome = svc.performHome();
                break;
            case "press_recents":
                outcome = svc.performRecents();
                break;
            case "open_notifications":
                outcome = svc.openNotificationsShade();
                break;
            case "open_quick_settings":
                outcome = svc.openQuickSettingsShade();
                break;
            case "take_screenshot":
                outcome = svc.takeDeviceScreenshot();
                break;
            case "lock_screen":
                outcome = svc.lockDeviceScreen();
                break;
            default:
                outcome = new GestureAccessibilityService.ActionOutcome(
                    false,
                    "UNSUPPORTED_ACTION",
                    "Unsupported native action: " + rawAction
                );
                break;
        }
        resolveOutcome(call, outcome);
    }

    private void resolveOutcome(PluginCall call, GestureAccessibilityService.ActionOutcome outcome) {
        JSObject res = new JSObject();
        res.put("ok", outcome.ok);
        res.put("errorCode", outcome.errorCode);
        res.put("message", outcome.message);
        call.resolve(res);
    }

    @PluginMethod
    public void openAccessibilitySettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject res = new JSObject();
            res.put("opened", true);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not open Accessibility settings: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void openOverlaySettings(PluginCall call) {
        try {
            Context context = getContext();
            Intent intent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                ? new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.getPackageName()))
                : new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            JSObject res = new JSObject();
            res.put("opened", true);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not open Overlay settings: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void openBatteryOptimizationSettings(PluginCall call) {
        try {
            Context context = getContext();
            Intent intent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                ? new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                : new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            JSObject res = new JSObject();
            res.put("opened", true);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Could not open Battery optimization settings: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void startWakeWordService(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        if (!WakeWordService.hasRecordAudioPermission(context)) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("errorCode", "MIC_PERMISSION_DENIED");
            res.put("message", "Grant Microphone permission first before starting Background Wake Word.");
            call.resolve(res);
            return;
        }
        if (WakeWordService.isRunning()) {
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("errorCode", "NONE");
            res.put("message", WakeWordService.getStatusMessage());
            call.resolve(res);
            return;
        }

        AtomicBoolean settled = new AtomicBoolean(false);
        Runnable timeoutTask = () -> resolveOnce(
            call,
            settled,
            false,
            "START_TIMEOUT",
            "Wake-word service did not confirm startup in time."
        );
        WakeWordService.setPendingStartCallback((ok, errorCode, message) -> {
            mainHandler.removeCallbacks(timeoutTask);
            resolveOnce(call, settled, ok, errorCode, message);
        });
        mainHandler.postDelayed(timeoutTask, SERVICE_ACK_TIMEOUT_MS);

        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_START);
            ContextCompat.startForegroundService(context, intent);
        } catch (Exception e) {
            mainHandler.removeCallbacks(timeoutTask);
            WakeWordService.setPendingStartCallback(null);
            resolveOnce(call, settled, false, "FOREGROUND_START_FAILED", "Could not start wake-word service: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void stopWakeWordService(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        if (!WakeWordService.isRunning()) {
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("errorCode", "NONE");
            res.put("message", "Wake-word service is already stopped.");
            call.resolve(res);
            return;
        }

        AtomicBoolean settled = new AtomicBoolean(false);
        Runnable timeoutTask = () -> resolveOnce(
            call,
            settled,
            false,
            "STOP_TIMEOUT",
            "Wake-word service did not confirm shutdown in time."
        );
        WakeWordService.setPendingStopCallback((ok, errorCode, message) -> {
            mainHandler.removeCallbacks(timeoutTask);
            resolveOnce(call, settled, ok, errorCode, message);
        });
        mainHandler.postDelayed(timeoutTask, SERVICE_ACK_TIMEOUT_MS);

        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_STOP);
            context.startService(intent);
        } catch (Exception e) {
            mainHandler.removeCallbacks(timeoutTask);
            WakeWordService.setPendingStopCallback(null);
            resolveOnce(call, settled, false, "STOP_FAILED", "Could not stop wake-word service: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void showOverlay(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        // Strictly check SYSTEM_ALERT_WINDOW only — NEVER require RECORD_AUDIO.
        if (!FloatingOverlayService.canDrawOverlay(context)) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("errorCode", "OVERLAY_PERMISSION_DENIED");
            res.put("message", "Grant Display over other apps permission first.");
            call.resolve(res);
            return;
        }
        if (FloatingOverlayService.isServiceRunning() && FloatingOverlayService.isOverlayVisible()) {
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("errorCode", "NONE");
            res.put("message", "Floating ANKITA voice orb is already visible.");
            call.resolve(res);
            return;
        }

        AtomicBoolean settled = new AtomicBoolean(false);
        Runnable timeoutTask = () -> resolveOnce(
            call,
            settled,
            false,
            "START_TIMEOUT",
            "Floating overlay service did not confirm orb attachment in time."
        );
        FloatingOverlayService.setPendingShowCallback((ok, errorCode, message) -> {
            mainHandler.removeCallbacks(timeoutTask);
            resolveOnce(call, settled, ok, errorCode, message);
        });
        mainHandler.postDelayed(timeoutTask, SERVICE_ACK_TIMEOUT_MS);

        try {
            Intent intent = new Intent(context, FloatingOverlayService.class);
            intent.setAction(FloatingOverlayService.ACTION_SHOW);
            ContextCompat.startForegroundService(context, intent);
        } catch (Exception e) {
            mainHandler.removeCallbacks(timeoutTask);
            FloatingOverlayService.setPendingShowCallback(null);
            resolveOnce(call, settled, false, "FOREGROUND_START_FAILED", "Could not show floating orb: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void hideOverlay(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        if (!FloatingOverlayService.isServiceRunning() && !FloatingOverlayService.isOverlayVisible()) {
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("errorCode", "NONE");
            res.put("message", "Floating ANKITA voice orb is already hidden.");
            call.resolve(res);
            return;
        }

        AtomicBoolean settled = new AtomicBoolean(false);
        Runnable timeoutTask = () -> resolveOnce(
            call,
            settled,
            false,
            "HIDE_TIMEOUT",
            "Floating overlay service did not confirm hide in time."
        );
        FloatingOverlayService.setPendingHideCallback((ok, errorCode, message) -> {
            mainHandler.removeCallbacks(timeoutTask);
            resolveOnce(call, settled, ok, errorCode, message);
        });
        mainHandler.postDelayed(timeoutTask, SERVICE_ACK_TIMEOUT_MS);

        try {
            Intent intent = new Intent(context, FloatingOverlayService.class);
            intent.setAction(FloatingOverlayService.ACTION_HIDE);
            context.startService(intent);
        } catch (Exception e) {
            mainHandler.removeCallbacks(timeoutTask);
            FloatingOverlayService.setPendingHideCallback(null);
            resolveOnce(call, settled, false, "HIDE_FAILED", "Could not hide floating orb: " + safeMsg(e));
        }
    }

    @PluginMethod
    public void getVoiceOverlayState(PluginCall call) {
        call.resolve(buildStatusObject());
    }

    @PluginMethod
    public void controlVoiceOverlay(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        String command = call.getString("command", "");
        if ("show".equals(command)) {
            showOverlay(call);
            return;
        }
        if ("hide".equals(command)) {
            hideOverlay(call);
            return;
        }

        String action;
        if ("toggle_mute".equals(command)) {
            action = FloatingOverlayService.ACTION_TOGGLE_MUTE;
        } else if ("toggle_pause".equals(command)) {
            action = FloatingOverlayService.ACTION_TOGGLE_PAUSE;
        } else if ("expand".equals(command)) {
            action = FloatingOverlayService.ACTION_EXPAND;
        } else if ("collapse".equals(command)) {
            action = FloatingOverlayService.ACTION_COLLAPSE;
        } else {
            call.reject("Unsupported overlay command: " + command);
            return;
        }

        if (!FloatingOverlayService.isServiceRunning()) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("errorCode", "OVERLAY_NOT_RUNNING");
            res.put("message", "Floating overlay is not currently active.");
            call.resolve(res);
            return;
        }

        try {
            Intent intent = new Intent(context, FloatingOverlayService.class);
            intent.setAction(action);
            context.startService(intent);
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("errorCode", "NONE");
            call.resolve(res);
        } catch (Exception e) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("errorCode", "CONTROL_FAILED");
            res.put("message", "Could not send overlay command: " + safeMsg(e));
            call.resolve(res);
        }
    }

    private static String safeMsg(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
