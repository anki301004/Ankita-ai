package com.ankita.studentaiassistant;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Internal AccessibilityService for ANKITA Student AI Assistant.
 * Performs authorized taps, swipes, scrolling, safe click/type/search, global navigation,
 * system controls, app launching, allowlisted URI opens, and hardware telemetry.
 *
 * Strictly protected by AccessibilityActionGuard (blocks passwords, OTP, banking/payment apps,
 * and system permission grant dialogs). Never logs typed text or screen contents.
 */
public class GestureAccessibilityService extends AccessibilityService {

    private static final String TAG = "AnkitaGestureService";
    private static final long DEFAULT_TAP_DURATION_MS = 80L;
    private static final long DEFAULT_SWIPE_DURATION_MS = 320L;
    private static final long DEFAULT_SCROLL_DURATION_MS = 380L;
    private static final long MAX_GESTURE_DURATION_MS = 5000L;
    private static final int MAX_TREE_NODES_PER_SCAN = 260;

    private static final Set<String> ALLOWED_URI_SCHEMES = new HashSet<>(
        Arrays.asList("http", "https", "mailto", "tel", "sms")
    );

    private static volatile WeakReference<GestureAccessibilityService> serviceRef = null;
    private static volatile boolean connected = false;
    private static volatile String activePackageName = null;
    private static volatile boolean flashlightEnabled = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static final class ActionOutcome {
        public final boolean ok;
        public final String errorCode;
        public final String message;

        public ActionOutcome(boolean ok, String errorCode, String message) {
            this.ok = ok;
            this.errorCode = errorCode;
            this.message = message;
        }
    }

    public static GestureAccessibilityService getInstance() {
        WeakReference<GestureAccessibilityService> ref = serviceRef;
        return ref != null ? ref.get() : null;
    }

    public static boolean isConnected() {
        return connected && getInstance() != null;
    }

    public static String getActivePackageName() {
        return activePackageName;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        serviceRef = new WeakReference<>(this);
        connected = true;
        int[] sz = getScreenSizePx();
        Log.i(TAG, "GestureAccessibilityService connected (" + sz[0] + "x" + sz[1] + "px)");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        // Track only the foreground package name locally (never inspect/log text or passwords).
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && pkg.length() > 0) {
                activePackageName = pkg.toString();
            }
        }
    }

    @Override
    public void onInterrupt() {
        Log.w(TAG, "GestureAccessibilityService interrupted by system.");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        clearRef();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        clearRef();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void clearRef() {
        serviceRef = null;
        connected = false;
    }

    public int[] getScreenSizePx() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            return new int[] { 1080, 2400 };
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            return new int[] { Math.max(1, bounds.width()), Math.max(1, bounds.height()) };
        }
        DisplayMetrics dm = new DisplayMetrics();
        fillLegacyRealMetrics(wm, dm);
        return new int[] { Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels) };
    }

    @SuppressWarnings("deprecation")
    private void fillLegacyRealMetrics(WindowManager wm, DisplayMetrics dm) {
        wm.getDefaultDisplay().getRealMetrics(dm);
    }

    private float clampFloat(float val, float min, float max) {
        if (val < min) return min;
        if (val > max) return max;
        return val;
    }

    private long clampLong(long val, long min, long max) {
        if (val < min) return min;
        if (val > max) return max;
        return val;
    }

    public ActionOutcome tap(float x, float y, long durationMs) {
        if (Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(y) || Float.isInfinite(y)) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid tap coordinates.");
        }
        int[] sz = getScreenSizePx();
        float sx = clampFloat(x, 0f, sz[0] - 1f);
        float sy = clampFloat(y, 0f, sz[1] - 1f);
        Path path = new Path();
        path.moveTo(sx, sy);
        return dispatchSingleStroke("tap", path, clampLong(durationMs, 1L, MAX_GESTURE_DURATION_MS));
    }

    public ActionOutcome tapNormalized(float nx, float ny, long durationMs) {
        int[] sz = getScreenSizePx();
        return tap(
            clampFloat(nx, 0f, 1f) * (sz[0] - 1f),
            clampFloat(ny, 0f, 1f) * (sz[1] - 1f),
            durationMs
        );
    }

    public ActionOutcome longPressNormalized(float nx, float ny, long durationMs) {
        return tapNormalized(nx, ny, clampLong(durationMs > 0 ? durationMs : 650L, 400L, MAX_GESTURE_DURATION_MS));
    }

    public ActionOutcome swipe(float startX, float startY, float endX, float endY, long durationMs) {
        if (Float.isNaN(startX) || Float.isInfinite(startX)
            || Float.isNaN(startY) || Float.isInfinite(startY)
            || Float.isNaN(endX) || Float.isInfinite(endX)
            || Float.isNaN(endY) || Float.isInfinite(endY)) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid swipe coordinates.");
        }
        int[] sz = getScreenSizePx();
        float sx = clampFloat(startX, 0f, sz[0] - 1f);
        float sy = clampFloat(startY, 0f, sz[1] - 1f);
        float ex = clampFloat(endX, 0f, sz[0] - 1f);
        float ey = clampFloat(endY, 0f, sz[1] - 1f);
        Path path = new Path();
        path.moveTo(sx, sy);
        path.lineTo(ex, ey);
        return dispatchSingleStroke("swipe", path, clampLong(durationMs, 10L, MAX_GESTURE_DURATION_MS));
    }

    public ActionOutcome swipeNormalized(float startNx, float startNy, float endNx, float endNy, long durationMs) {
        int[] sz = getScreenSizePx();
        return swipe(
            clampFloat(startNx, 0f, 1f) * (sz[0] - 1f),
            clampFloat(startNy, 0f, 1f) * (sz[1] - 1f),
            clampFloat(endNx, 0f, 1f) * (sz[0] - 1f),
            clampFloat(endNy, 0f, 1f) * (sz[1] - 1f),
            durationMs > 0 ? durationMs : DEFAULT_SWIPE_DURATION_MS
        );
    }

    public ActionOutcome scrollDown() {
        int[] sz = getScreenSizePx();
        float x = sz[0] * 0.5f;
        return swipe(x, sz[1] * 0.75f, x, sz[1] * 0.25f, DEFAULT_SCROLL_DURATION_MS);
    }

    public ActionOutcome scrollUp() {
        int[] sz = getScreenSizePx();
        float x = sz[0] * 0.5f;
        return swipe(x, sz[1] * 0.25f, x, sz[1] * 0.75f, DEFAULT_SCROLL_DURATION_MS);
    }

    private ActionOutcome dispatchSingleStroke(String label, Path path, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return new ActionOutcome(false, "UNSUPPORTED_API", "Gesture dispatch requires Android 7.0+.");
        }
        try {
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, durationMs);
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();
            boolean accepted = dispatchGesture(gesture, null, mainHandler);
            if (!accepted) {
                return new ActionOutcome(false, "ACTION_REJECTED", "Android rejected " + label + " gesture.");
            }
            return new ActionOutcome(true, "NONE", "Dispatched " + label + " gesture.");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Gesture failed: " + safeMsg(e));
        }
    }

    public ActionOutcome clickNodeByText(String label) {
        String target = label == null ? "" : label.trim();
        if (target.isEmpty()) {
            return new ActionOutcome(false, "INVALID_INPUT", "Empty button label.");
        }
        String initialPkg = currentActivePackage();
        AccessibilityActionGuard.GuardDecision initialCheck =
            AccessibilityActionGuard.canClickLabel(initialPkg, target, null);
        if (!initialCheck.allowed) {
            return new ActionOutcome(false, "SECURITY_BLOCKED", initialCheck.reason);
        }

        List<AccessibilityNodeInfo> roots = collectWindowRoots();
        if (roots.isEmpty()) {
            return new ActionOutcome(false, "NO_ACTIVE_WINDOW", "No active accessibility window available.");
        }

        for (AccessibilityNodeInfo root : roots) {
            String rootPkg = safeGetPackageName(root);
            if (rootPkg == null) {
                rootPkg = initialPkg;
            }
            AccessibilityActionGuard.GuardDecision pkgCheck =
                AccessibilityActionGuard.canClickLabel(rootPkg, target, null);
            if (!pkgCheck.allowed) {
                return new ActionOutcome(false, "SECURITY_BLOCKED", pkgCheck.reason);
            }

            AccessibilityNodeInfo hit = findBestClickableMatch(root, target);
            if (hit != null) {
                AccessibilityActionGuard.GuardDecision nodeCheck =
                    AccessibilityActionGuard.canClickLabel(rootPkg, target, hit);
                if (!nodeCheck.allowed) {
                    return new ActionOutcome(false, "SECURITY_BLOCKED", nodeCheck.reason);
                }
                return tryClickNodeOrAncestor(hit, rootPkg, target);
            }
        }
        return new ActionOutcome(false, "ELEMENT_NOT_FOUND", "Could not find clickable item matching \"" + target + "\".");
    }

    public ActionOutcome typeText(String text, boolean submitSearch) {
        if (text == null) {
            text = "";
        }
        List<AccessibilityNodeInfo> roots = collectWindowRoots();
        if (roots.isEmpty()) {
            return new ActionOutcome(false, "NO_ACTIVE_WINDOW", "No active window available.");
        }

        AccessibilityNodeInfo field = null;
        String fieldPkg = activePackageName;
        for (AccessibilityNodeInfo root : roots) {
            String pkg = safeGetPackageName(root);
            AccessibilityNodeInfo focused = null;
            try {
                AccessibilityNodeInfo cand = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (cand != null && cand.isEditable() && cand.isEnabled()) {
                    focused = cand;
                }
            } catch (Exception ignored) {
            }
            AccessibilityNodeInfo candidate = (focused != null) ? focused : findFirstEditableNode(root);
            if (candidate != null) {
                field = candidate;
                if (pkg != null) {
                    fieldPkg = pkg;
                }
                break;
            }
        }

        if (field == null) {
            return new ActionOutcome(false, "ELEMENT_NOT_FOUND", "No focused or editable text field found on screen.");
        }

        AccessibilityActionGuard.GuardDecision check;
        try {
            check = AccessibilityActionGuard.canTypeIntoNode(fieldPkg, field);
        } catch (Exception e) {
            return new ActionOutcome(false, "SECURITY_BLOCKED", "Blocked for security: stale or protected input field.");
        }
        if (!check.allowed) {
            return new ActionOutcome(false, "SECURITY_BLOCKED", check.reason);
        }

        try {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (!ok) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ankita_input", text));
                    ok = field.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                }
            }
            if (ok && submitSearch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            }
            if (ok) {
                return new ActionOutcome(
                    true,
                    "NONE",
                    submitSearch ? "Typed and searched (length " + text.length() + ")." : "Typed text (length " + text.length() + ")."
                );
            }
            return new ActionOutcome(false, "ACTION_REJECTED", "Could not insert text into field.");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Text field became unavailable: " + safeMsg(e));
        }
    }

    public ActionOutcome performBack() {
        boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Pressed Back." : "Back action rejected.");
    }

    public ActionOutcome performHome() {
        boolean ok = performGlobalAction(GLOBAL_ACTION_HOME);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Went Home." : "Home action rejected.");
    }

    public ActionOutcome performRecents() {
        boolean ok = performGlobalAction(GLOBAL_ACTION_RECENTS);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Opened Recents." : "Recents action rejected.");
    }

    public ActionOutcome openNotificationsShade() {
        boolean ok = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Opened notifications." : "Notifications action rejected.");
    }

    public ActionOutcome openQuickSettingsShade() {
        boolean ok = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Opened Quick Settings." : "Quick Settings action rejected.");
    }

    public ActionOutcome lockDeviceScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return new ActionOutcome(false, "UNSUPPORTED_API", "Lock screen requires Android 9+.");
        }
        boolean ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Screen locked." : "Lock screen rejected by Android.");
    }

    public ActionOutcome takeDeviceScreenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return new ActionOutcome(false, "UNSUPPORTED_API", "Screenshot requires Android 9+.");
        }
        boolean ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
        return new ActionOutcome(ok, ok ? "NONE" : "ACTION_REJECTED", ok ? "Screenshot captured." : "Screenshot rejected by Android.");
    }

    public static ActionOutcome setFlashlightStatic(Context context, String mode) {
        String normalized = mode == null ? "toggle" : mode.trim().toLowerCase(Locale.ROOT);
        boolean target;
        if ("on".equals(normalized) || "true".equals(normalized) || "enable".equals(normalized)) {
            target = true;
        } else if ("off".equals(normalized) || "false".equals(normalized) || "disable".equals(normalized)) {
            target = false;
        } else {
            target = !flashlightEnabled;
        }
        try {
            CameraManager camMgr = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (camMgr == null) {
                return new ActionOutcome(false, "UNSUPPORTED_HARDWARE", "CameraManager unavailable.");
            }
            String chosenId = null;
            for (String id : camMgr.getCameraIdList()) {
                CameraCharacteristics chars = camMgr.getCameraCharacteristics(id);
                Boolean hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    chosenId = id;
                    break;
                }
            }
            if (chosenId == null) {
                for (String id : camMgr.getCameraIdList()) {
                    CameraCharacteristics chars = camMgr.getCameraCharacteristics(id);
                    if (Boolean.TRUE.equals(chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                        chosenId = id;
                        break;
                    }
                }
            }
            if (chosenId == null) {
                return new ActionOutcome(false, "UNSUPPORTED_HARDWARE", "No flashlight available on this device.");
            }
            camMgr.setTorchMode(chosenId, target);
            flashlightEnabled = target;
            return new ActionOutcome(true, "NONE", target ? "Flashlight turned ON." : "Flashlight turned OFF.");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Flashlight failed: " + safeMsg(e));
        }
    }

    public static ActionOutcome adjustDeviceVolumeStatic(Context context, String action) {
        String key = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return new ActionOutcome(false, "UNSUPPORTED_HARDWARE", "AudioManager unavailable.");
            }
            int flags = AudioManager.FLAG_SHOW_UI;
            if ("up".equals(key) || "raise".equals(key) || "increase".equals(key)) {
                am.adjustVolume(AudioManager.ADJUST_RAISE, flags);
                return new ActionOutcome(true, "NONE", "Volume turned up.");
            } else if ("down".equals(key) || "lower".equals(key) || "decrease".equals(key)) {
                am.adjustVolume(AudioManager.ADJUST_LOWER, flags);
                return new ActionOutcome(true, "NONE", "Volume turned down.");
            } else if ("mute".equals(key) || "silent".equals(key)) {
                am.adjustVolume(AudioManager.ADJUST_MUTE, flags);
                return new ActionOutcome(true, "NONE", "Volume muted.");
            } else if ("unmute".equals(key)) {
                am.adjustVolume(AudioManager.ADJUST_UNMUTE, flags);
                return new ActionOutcome(true, "NONE", "Volume unmuted.");
            }
            return new ActionOutcome(false, "INVALID_INPUT", "Unsupported volume action: " + action);
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Volume control failed: " + safeMsg(e));
        }
    }

    public static ActionOutcome openSettingsPanelStatic(Context context, String panel) {
        String key = panel == null ? "" : panel.trim().toLowerCase(Locale.ROOT);
        String action = Settings.ACTION_SETTINGS;
        String label = "System Settings";
        if ("wifi".equals(key) || "wi-fi".equals(key) || "internet".equals(key)) {
            action = Settings.ACTION_WIFI_SETTINGS;
            label = "Wi-Fi Settings";
        } else if ("bluetooth".equals(key) || "bt".equals(key)) {
            action = Settings.ACTION_BLUETOOTH_SETTINGS;
            label = "Bluetooth Settings";
        } else if ("display".equals(key) || "brightness".equals(key) || "screen".equals(key)) {
            action = Settings.ACTION_DISPLAY_SETTINGS;
            label = "Display Settings";
        } else if ("sound".equals(key) || "volume".equals(key) || "audio".equals(key)) {
            action = Settings.ACTION_SOUND_SETTINGS;
            label = "Sound Settings";
        } else if ("battery".equals(key) || "power".equals(key)) {
            action = Settings.ACTION_BATTERY_SAVER_SETTINGS;
            label = "Battery Settings";
        } else if ("apps".equals(key) || "applications".equals(key)) {
            action = Settings.ACTION_APPLICATION_SETTINGS;
            label = "Apps Settings";
        } else if ("notifications".equals(key) || "notification".equals(key)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                action = Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS;
                label = "Notification Settings";
            }
        } else if ("location".equals(key) || "gps".equals(key)) {
            action = Settings.ACTION_LOCATION_SOURCE_SETTINGS;
            label = "Location Settings";
        } else if ("accessibility".equals(key)) {
            action = Settings.ACTION_ACCESSIBILITY_SETTINGS;
            label = "Accessibility Settings";
        } else if ("storage".equals(key) || "space".equals(key)) {
            action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS;
            label = "Storage Settings";
        }
        try {
            Intent intent = new Intent(action);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return new ActionOutcome(true, "NONE", "Opened " + label + ".");
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_SETTINGS);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
                return new ActionOutcome(true, "NONE", "Opened System Settings.");
            } catch (Exception ex) {
                return new ActionOutcome(false, "ACTION_REJECTED", "Could not open " + label + ".");
            }
        }
    }

    public static ActionOutcome openAppByNameStatic(Context context, String query) {
        String target = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (target.isEmpty()) {
            return new ActionOutcome(false, "INVALID_INPUT", "Empty app name.");
        }
        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN);
        launcher.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> candidates;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                candidates = pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0));
            } else {
                candidates = queryLauncherLegacy(pm, launcher);
            }
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Could not query installed apps.");
        }

        ResolveInfo match = null;
        for (ResolveInfo info : candidates) {
            String label = String.valueOf(info.loadLabel(pm)).trim().toLowerCase(Locale.ROOT);
            String pkg = info.activityInfo.packageName.toLowerCase(Locale.ROOT);
            if (label.equals(target) || pkg.equals(target)) {
                match = info;
                break;
            }
        }
        if (match == null) {
            for (ResolveInfo info : candidates) {
                String label = String.valueOf(info.loadLabel(pm)).trim().toLowerCase(Locale.ROOT);
                String pkg = info.activityInfo.packageName.toLowerCase(Locale.ROOT);
                if (label.contains(target) || pkg.contains(target)) {
                    match = info;
                    break;
                }
            }
        }
        if (match == null) {
            return new ActionOutcome(false, "ELEMENT_NOT_FOUND", "App not installed or not visible: \"" + query + "\".");
        }
        String appLabel = String.valueOf(match.loadLabel(pm));
        Intent launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName);
        if (launchIntent == null) {
            return new ActionOutcome(false, "ACTION_REJECTED", "No launch intent for " + appLabel + ".");
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(launchIntent);
            return new ActionOutcome(true, "NONE", "Opened " + appLabel + ".");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Failed to launch " + appLabel + ".");
        }
    }

    @SuppressWarnings("deprecation")
    private static List<ResolveInfo> queryLauncherLegacy(PackageManager pm, Intent launcher) {
        return pm.queryIntentActivities(launcher, 0);
    }

    public static ActionOutcome openUriStatic(Context context, String rawUrl) {
        String trimmed = rawUrl == null ? "" : rawUrl.trim();
        if (trimmed.isEmpty()) {
            return new ActionOutcome(false, "INVALID_INPUT", "Empty URL.");
        }
        Uri parsed;
        try {
            parsed = Uri.parse(trimmed);
        } catch (Exception e) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid URL.");
        }
        String scheme = parsed.getScheme() != null ? parsed.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!ALLOWED_URI_SCHEMES.contains(scheme)) {
            return new ActionOutcome(false, "SECURITY_BLOCKED", "Unsupported URL scheme: " + scheme);
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, parsed);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return new ActionOutcome(true, "NONE", "Opened " + scheme + " link.");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Could not open link.");
        }
    }

    public static ActionOutcome setNativeAlarmStatic(Context context, String timeHHMM, String label) {
        if (timeHHMM == null) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid alarm time.");
        }
        String[] parts = timeHHMM.trim().split(":");
        int hour;
        int minute = 0;
        try {
            hour = Integer.parseInt(parts[0]);
            if (parts.length > 1) {
                minute = Integer.parseInt(parts[1]);
            }
        } catch (Exception e) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid time (use HH:MM).");
        }
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return new ActionOutcome(false, "INVALID_INPUT", "Invalid time range.");
        }
        try {
            Intent intent = new Intent(AlarmClock.ACTION_SET_ALARM);
            intent.putExtra(AlarmClock.EXTRA_HOUR, hour);
            intent.putExtra(AlarmClock.EXTRA_MINUTES, minute);
            if (label != null && !label.trim().isEmpty()) {
                intent.putExtra(AlarmClock.EXTRA_MESSAGE, label.trim().substring(0, Math.min(60, label.trim().length())));
            }
            intent.putExtra(AlarmClock.EXTRA_SKIP_UI, false);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return new ActionOutcome(true, "NONE", String.format(Locale.ROOT, "Opened Clock to set alarm for %02d:%02d.", hour, minute));
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Could not set alarm: " + safeMsg(e));
        }
    }

    public static ActionOutcome setNativeTimerStatic(Context context, int seconds, String label) {
        int safeSec = Math.max(1, Math.min(86400, seconds));
        try {
            Intent intent = new Intent(AlarmClock.ACTION_SET_TIMER);
            intent.putExtra(AlarmClock.EXTRA_LENGTH, safeSec);
            if (label != null && !label.trim().isEmpty()) {
                intent.putExtra(AlarmClock.EXTRA_MESSAGE, label.trim().substring(0, Math.min(60, label.trim().length())));
            }
            intent.putExtra(AlarmClock.EXTRA_SKIP_UI, false);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return new ActionOutcome(true, "NONE", "Opened Clock timer for " + safeSec + "s.");
        } catch (Exception e) {
            return new ActionOutcome(false, "ACTION_REJECTED", "Could not start timer: " + safeMsg(e));
        }
    }

    public static JSONObject getDeviceTelemetryStatic(Context context) {
        JSONObject out = new JSONObject();
        try {
            Intent batteryIntent = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int level = batteryIntent != null ? batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;
            int scale = batteryIntent != null ? batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1) : -1;
            int batteryPct = (level >= 0 && scale > 0) ? (int) ((level * 100f) / scale) : -1;
            int status = batteryIntent != null ? batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) : -1;
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
            int tempTenths = batteryIntent != null ? batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) : -1;
            double tempC = tempTenths > 0 ? tempTenths / 10.0 : -1.0;

            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(memInfo);
            }
            double totalRamGb = memInfo.totalMem > 0 ? memInfo.totalMem / 1073741824.0 : 0.0;
            double availRamGb = memInfo.availMem > 0 ? memInfo.availMem / 1073741824.0 : 0.0;
            double usedRamGb = Math.max(0.0, totalRamGb - availRamGb);

            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            double totalStorageGb = (stat.getBlockCountLong() * stat.getBlockSizeLong()) / 1073741824.0;
            double freeStorageGb = (stat.getAvailableBlocksLong() * stat.getBlockSizeLong()) / 1073741824.0;

            String networkLabel = resolveNetworkLabel(context);
            DisplayMetrics dm = context.getResources().getDisplayMetrics();

            out.put("ok", true);
            out.put("source", "android_native");
            out.put("model", (Build.MANUFACTURER + " " + Build.MODEL).trim());
            out.put("androidVersion", Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "");
            out.put("batteryPercent", batteryPct >= 0 ? batteryPct : JSONObject.NULL);
            out.put("charging", charging);
            out.put("temperatureC", tempC > 0 ? Math.round(tempC * 10.0) / 10.0 : JSONObject.NULL);
            out.put("ramTotalGb", Math.round(totalRamGb * 10.0) / 10.0);
            out.put("ramUsedGb", Math.round(usedRamGb * 10.0) / 10.0);
            out.put("storageTotalGb", Math.round(totalStorageGb * 10.0) / 10.0);
            out.put("storageFreeGb", Math.round(freeStorageGb * 10.0) / 10.0);
            out.put("network", networkLabel);
            out.put("activePackage", activePackageName != null ? activePackageName : JSONObject.NULL);
            out.put("screen", dm.widthPixels + "x" + dm.heightPixels);
            out.put("flashlightOn", flashlightEnabled);
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static String resolveNetworkLabel(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return "Unknown";
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return "Offline";
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) {
                return "Offline";
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile Data";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            return "Connected";
        } catch (Exception ignored) {
            return "Unknown";
        }
    }

    private String currentActivePackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            String pkg = safeGetPackageName(root);
            if (pkg != null) {
                return pkg;
            }
        } catch (Exception ignored) {
        }
        return activePackageName;
    }

    private List<AccessibilityNodeInfo> collectWindowRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) {
                try {
                    active.refresh();
                } catch (Exception ignored) {
                }
                roots.add(active);
            }
        } catch (Exception ignored) {
        }
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    AccessibilityNodeInfo winRoot = null;
                    try {
                        winRoot = win.getRoot();
                    } catch (Exception ignored) {
                    }
                    if (winRoot == null || roots.contains(winRoot)) {
                        continue;
                    }
                    try {
                        winRoot.refresh();
                    } catch (Exception ignored) {
                    }
                    roots.add(winRoot);
                }
            }
        } catch (Exception ignored) {
        }
        return roots;
    }

    private AccessibilityNodeInfo findBestClickableMatch(AccessibilityNodeInfo root, String target) {
        AccessibilityNodeInfo bestNode = null;
        int bestScore = 0;
        int scanned = 0;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);

        while (!queue.isEmpty() && scanned < MAX_TREE_NODES_PER_SCAN) {
            AccessibilityNodeInfo node = queue.removeFirst();
            scanned++;
            try {
                if (!node.isVisibleToUser()) {
                    continue;
                }
                String textStr = node.getText() != null ? node.getText().toString() : null;
                String descStr = node.getContentDescription() != null ? node.getContentDescription().toString() : null;
                int score = matchScore(textStr, descStr, target);
                if (score > bestScore) {
                    bestNode = node;
                    bestScore = score;
                    if (score == 2 && node.isClickable() && node.isEnabled()) {
                        return bestNode;
                    }
                }
                int count = node.getChildCount();
                for (int i = 0; i < count; i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return bestNode;
    }

    private static int matchScore(String text, String desc, String target) {
        String normTarget = normalizeText(target);
        if (normTarget.isEmpty()) {
            return 0;
        }
        String normText = normalizeText(text);
        String normDesc = normalizeText(desc);
        if (normText.equals(normTarget) || normDesc.equals(normTarget)) {
            return 2;
        }
        if ((!normText.isEmpty() && normText.contains(normTarget))
            || (!normDesc.isEmpty() && normDesc.contains(normTarget))) {
            return 1;
        }
        return 0;
    }

    private static String normalizeText(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private ActionOutcome tryClickNodeOrAncestor(AccessibilityNodeInfo node, String activePkg, String target) {
        AccessibilityNodeInfo current = node;
        int depth = 0;
        while (current != null && depth < 6) {
            try {
                AccessibilityActionGuard.GuardDecision check =
                    AccessibilityActionGuard.canClickLabel(activePkg, target, current);
                if (!check.allowed) {
                    return new ActionOutcome(false, "SECURITY_BLOCKED", check.reason);
                }
                if (current.isClickable() && current.isEnabled()) {
                    boolean ok = current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    return new ActionOutcome(
                        ok,
                        ok ? "NONE" : "ACTION_REJECTED",
                        ok ? "Clicked \"" + target + "\"." : "Click rejected by view for \"" + target + "\"."
                    );
                }
                current = current.getParent();
            } catch (Exception e) {
                return new ActionOutcome(false, "ACTION_REJECTED", "Node became stale while clicking \"" + target + "\".");
            }
            depth++;
        }
        return new ActionOutcome(false, "ELEMENT_NOT_FOUND", "Found \"" + target + "\" text, but no clickable container.");
    }

    private AccessibilityNodeInfo findFirstEditableNode(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int scanned = 0;
        while (!queue.isEmpty() && scanned < MAX_TREE_NODES_PER_SCAN) {
            AccessibilityNodeInfo node = queue.removeFirst();
            scanned++;
            try {
                if (node.isEditable() && node.isEnabled() && node.isVisibleToUser()) {
                    return node;
                }
                int count = node.getChildCount();
                for (int i = 0; i < count; i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String safeGetPackageName(AccessibilityNodeInfo node) {
        try {
            if (node != null && node.getPackageName() != null) {
                String pkg = node.getPackageName().toString();
                if (!pkg.trim().isEmpty()) {
                    return pkg;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String safeMsg(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
