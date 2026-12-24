package com.ankita.studentaiassistant;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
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

/**
 * Capacitor native device plugin replacing the standalone Companion App bridge.
 * Registered directly inside com.ankita.studentaiassistant.MainActivity.
 */
@CapacitorPlugin(name = "AnkitaDevice")
public class AnkitaDevicePlugin extends Plugin {

    private JSObject buildStatusObject() {
        Context context = getContext();
        JSObject obj = new JSObject();
        obj.put("platform", "android");
        obj.put("sdkInt", Build.VERSION.SDK_INT);
        obj.put("accessibilityEnabled", GestureAccessibilityService.isConnected());
        obj.put("activePackage", GestureAccessibilityService.getActivePackageName());
        boolean canOverlay = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && context != null) {
            canOverlay = Settings.canDrawOverlays(context);
        }
        obj.put("overlayPermissionGranted", canOverlay);
        obj.put("overlayVisible", WakeWordService.isOverlayVisible());
        obj.put("overlayExpanded", WakeWordService.isOverlayExpanded());
        obj.put("wakeServiceRunning", WakeWordService.isRunning());
        obj.put("wakeEngineState", WakeWordService.getEngineState());
        obj.put("wakeModelInstalled", WakeWordService.isModelInstalled());
        obj.put("wakeStatusMessage", WakeWordService.getStatusMessage());
        obj.put("muted", WakeWordService.isMuted());
        obj.put("paused", WakeWordService.isPaused());
        obj.put("recordAudioGranted", context != null && WakeWordService.hasRecordAudioPermission(context));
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

        // 1. Hardware / public Intent actions that do not strictly require AccessibilityService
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

        // 2. Actions requiring the internal GestureAccessibilityService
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
                if (x == null || y == null) {
                    outcome = new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing tap coordinates.");
                } else {
                    outcome = svc.tapNormalized(x, y, safeDuration > 0 ? safeDuration : 80L);
                }
                break;
            case "long_press":
                if (x == null || y == null) {
                    outcome = new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing long press coordinates.");
                } else {
                    outcome = svc.longPressNormalized(x, y, safeDuration > 0 ? safeDuration : 650L);
                }
                break;
            case "swipe":
                if (x == null || y == null || endX == null || endY == null) {
                    outcome = new GestureAccessibilityService.ActionOutcome(false, "INVALID_INPUT", "Missing swipe coordinates.");
                } else {
                    outcome = svc.swipeNormalized(x, y, endX, endY, safeDuration > 0 ? safeDuration : 320L);
                }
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
            Intent intent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                intent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + context.getPackageName())
                );
            } else {
                intent = new Intent(Settings.ACTION_SETTINGS);
            }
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
            Intent intent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            } else {
                intent = new Intent(Settings.ACTION_SETTINGS);
            }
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
            res.put("message", "Grant Microphone permission first before enabling Background Wake Word.");
            call.resolve(res);
            return;
        }
        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_START);
            ContextCompat.startForegroundService(context, intent);
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("message", "Started ANKITA background voice service.");
            call.resolve(res);
        } catch (Exception e) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("message", "Could not start voice service: " + safeMsg(e));
            call.resolve(res);
        }
    }

    @PluginMethod
    public void stopWakeWordService(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_STOP);
            context.startService(intent);
        } catch (Exception ignored) {
        }
        JSObject res = buildStatusObject();
        res.put("ok", true);
        res.put("message", "Stopped ANKITA background voice service.");
        call.resolve(res);
    }

    @PluginMethod
    public void showOverlay(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("message", "Grant Display over other apps permission first.");
            call.resolve(res);
            return;
        }
        if (!WakeWordService.hasRecordAudioPermission(context)) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("message", "Grant Microphone permission first before starting the floating voice orb.");
            call.resolve(res);
            return;
        }
        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_SHOW_OVERLAY);
            ContextCompat.startForegroundService(context, intent);
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("message", "Showing floating ANKITA voice orb.");
            call.resolve(res);
        } catch (Exception e) {
            JSObject res = buildStatusObject();
            res.put("ok", false);
            res.put("message", "Could not show floating orb: " + safeMsg(e));
            call.resolve(res);
        }
    }

    @PluginMethod
    public void hideOverlay(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Context unavailable");
            return;
        }
        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(WakeWordService.ACTION_HIDE_OVERLAY);
            context.startService(intent);
        } catch (Exception ignored) {
        }
        JSObject res = buildStatusObject();
        res.put("ok", true);
        res.put("message", "Hidden floating ANKITA voice orb.");
        call.resolve(res);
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
        String action;
        if ("toggle_mute".equals(command)) {
            action = WakeWordService.ACTION_TOGGLE_MUTE;
        } else if ("toggle_pause".equals(command)) {
            action = WakeWordService.ACTION_TOGGLE_PAUSE;
        } else if ("expand".equals(command)) {
            action = WakeWordService.ACTION_EXPAND_OVERLAY;
        } else if ("collapse".equals(command)) {
            action = WakeWordService.ACTION_COLLAPSE_OVERLAY;
        } else if ("hide".equals(command)) {
            action = WakeWordService.ACTION_HIDE_OVERLAY;
        } else if ("show".equals(command)) {
            showOverlay(call);
            return;
        } else {
            call.reject("Unsupported overlay command: " + command);
            return;
        }
        try {
            Intent intent = new Intent(context, WakeWordService.class);
            intent.setAction(action);
            context.startService(intent);
        } catch (Exception ignored) {
        }
        JSObject res = buildStatusObject();
        res.put("ok", true);
        call.resolve(res);
    }

    private static String safeMsg(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
