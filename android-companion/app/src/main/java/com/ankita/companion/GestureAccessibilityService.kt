package com.ankita.companion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONObject
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Result returned for every dispatched gesture attempt.
 */
sealed class GestureDispatchStatus {
    data class Completed(val label: String) : GestureDispatchStatus()
    data class Cancelled(val label: String) : GestureDispatchStatus()
    data class Rejected(val label: String, val reason: String) : GestureDispatchStatus()
}

/**
 * Custom AccessibilityService capable of executing programmatic touch, swipe,
 * and scroll gestures using [GestureDescription] and [Path].
 *
 * Security & Lifecycle Notes:
 * - Only the Android OS can bind to this service (enforced by BIND_ACCESSIBILITY_SERVICE).
 * - Gestures require `android:canPerformGestures="true"` in accessibility_service_config.xml.
 * - Always call helper methods through [instance] and verify service connectivity first.
 */
class GestureAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceRef = WeakReference(this)
        _isConnected.value = true
        val (w, h) = getScreenSizePx()
        _screenSizePx.value = Pair(w, h)
        LocalBridgeServer.start(this)
        Log.i(TAG, "GestureAccessibilityService connected. Screen: ${w}x${h}px")
        emitLog("Service connected (${w}×${h}px)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // Track only the foreground package name locally (never log text/password contents).
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                _activePackageName.value = pkg
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "GestureAccessibilityService interrupted by system.")
        emitLog("Service interrupted by system")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearServiceReference()
        Log.i(TAG, "GestureAccessibilityService unbound.")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearServiceReference()
        mainHandler.removeCallbacksAndMessages(null)
        Log.i(TAG, "GestureAccessibilityService destroyed.")
        super.onDestroy()
    }

    private fun clearServiceReference() {
        LocalBridgeServer.stop()
        serviceRef = null
        _isConnected.value = false
    }

    /**
     * Returns current display width and height in physical pixels.
     */
    fun getScreenSizePx(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Pair(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
        }
    }

    /**
     * Performs a single tap at absolute screen coordinates (x, y) in pixels.
     */
    fun tap(
        x: Float,
        y: Float,
        durationMs: Long = DEFAULT_TAP_DURATION_MS,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        if (!x.isFinite() || !y.isFinite()) {
            val status = GestureDispatchStatus.Rejected("tap", "Invalid non-finite coordinates")
            notifyResult(status, onResult)
            return false
        }
        val (safeX, safeY) = clampPoint(x, y)
        val safeDuration = durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
        val path = Path().apply {
            moveTo(safeX, safeY)
        }
        return dispatchSingleStroke(
            label = "tap(${safeX.toInt()}, ${safeY.toInt()})",
            path = path,
            durationMs = safeDuration,
            onResult = onResult
        )
    }

    /**
     * Performs a long press at absolute screen coordinates (x, y) in pixels.
     */
    fun longPress(
        x: Float,
        y: Float,
        durationMs: Long = 650L,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        return tap(x, y, durationMs.coerceIn(400L, MAX_GESTURE_DURATION_MS), onResult)
    }

    /**
     * Performs a tap using normalized screen coordinates in range [0f, 1f].
     */
    fun tapNormalized(
        nx: Float,
        ny: Float,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        val (w, h) = getScreenSizePx()
        return tap(
            x = nx.coerceIn(0f, 1f) * (w - 1),
            y = ny.coerceIn(0f, 1f) * (h - 1),
            onResult = onResult
        )
    }

    /**
     * Performs a linear swipe from (startX, startY) to (endX, endY) over [durationMs].
     */
    fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = DEFAULT_SWIPE_DURATION_MS,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite()) {
            val status = GestureDispatchStatus.Rejected("swipe", "Invalid non-finite coordinates")
            notifyResult(status, onResult)
            return false
        }
        val (sx, sy) = clampPoint(startX, startY)
        val (ex, ey) = clampPoint(endX, endY)
        val safeDuration = durationMs.coerceIn(10L, MAX_GESTURE_DURATION_MS)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        return dispatchSingleStroke(
            label = "swipe(${sx.toInt()},${sy.toInt()} -> ${ex.toInt()},${ey.toInt()}, ${safeDuration}ms)",
            path = path,
            durationMs = safeDuration,
            onResult = onResult
        )
    }

    /**
     * Scrolls down (reveals content further below) by swiping from 75% to 25% of screen height.
     */
    fun scrollDown(
        durationMs: Long = DEFAULT_SCROLL_DURATION_MS,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        val (w, h) = getScreenSizePx()
        val x = w * 0.5f
        val startY = h * 0.75f
        val endY = h * 0.25f
        return swipe(x, startY, x, endY, durationMs, onResult)
    }

    /**
     * Scrolls up (reveals content higher above) by swiping from 25% to 75% of screen height.
     */
    fun scrollUp(
        durationMs: Long = DEFAULT_SCROLL_DURATION_MS,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        val (w, h) = getScreenSizePx()
        val x = w * 0.5f
        val startY = h * 0.25f
        val endY = h * 0.75f
        return swipe(x, startY, x, endY, durationMs, onResult)
    }

    /**
     * Performs a swipe using normalized screen coordinates in range [0f, 1f].
     */
    fun swipeNormalized(
        startNx: Float,
        startNy: Float,
        endNx: Float,
        endNy: Float,
        durationMs: Long = DEFAULT_SWIPE_DURATION_MS,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        val (w, h) = getScreenSizePx()
        return swipe(
            startX = startNx.coerceIn(0f, 1f) * (w - 1),
            startY = startNy.coerceIn(0f, 1f) * (h - 1),
            endX = endNx.coerceIn(0f, 1f) * (w - 1),
            endY = endNy.coerceIn(0f, 1f) * (h - 1),
            durationMs = durationMs,
            onResult = onResult
        )
    }

    /**
     * Performs a long press using normalized screen coordinates in range [0f, 1f].
     */
    fun longPressNormalized(
        nx: Float,
        ny: Float,
        durationMs: Long = 650L,
        onResult: ((GestureDispatchStatus) -> Unit)? = null
    ): Boolean {
        val (w, h) = getScreenSizePx()
        return longPress(
            x = nx.coerceIn(0f, 1f) * (w - 1),
            y = ny.coerceIn(0f, 1f) * (h - 1),
            durationMs = durationMs,
            onResult = onResult
        )
    }

    /**
     * Clicks a visible on-screen button or item matching [label] (case-insensitive substring fallback).
     * Hard-blocked on password, OTP, payment/banking, and system permission screens via [AccessibilityActionGuard].
     */
    fun clickNodeByText(label: String): Pair<Boolean, String> {
        val target = label.trim()
        if (target.isEmpty()) return Pair(false, "Empty button label")
        val pkg = _activePackageName.value
        val (labelAllowed, labelReason) = AccessibilityActionGuard.canClickLabel(pkg, target, null)
        if (!labelAllowed) {
            emitLog("⚠ $labelReason")
            AutomationHistoryManager.record("click_text", "accessibility", labelReason, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, labelReason)
        }
        val root = rootInActiveWindow ?: return Pair(false, "No active window root available")
        val matches = root.findAccessibilityNodeInfosByText(target)
        for (node in matches) {
            val (nodeAllowed, nodeReason) = AccessibilityActionGuard.canClickLabel(pkg, target, node)
            if (!nodeAllowed) {
                emitLog("⚠ $nodeReason")
                AutomationHistoryManager.record("click_text", "accessibility", nodeReason, AutomationStatus.BLOCKED_SECURITY)
                return Pair(false, nodeReason)
            }
            var current: AccessibilityNodeInfo? = node
            var depth = 0
            while (current != null && depth < 5) {
                if (current.isClickable && current.isEnabled) {
                    val ok = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    emitLog(if (ok) "✓ Clicked \"$target\"" else "✕ Failed click \"$target\"")
                    AutomationHistoryManager.record(
                        "click_text",
                        "accessibility",
                        if (ok) "Clicked \"$target\"" else "Click rejected by view",
                        if (ok) AutomationStatus.EXECUTED else AutomationStatus.FAILED
                    )
                    return Pair(ok, if (ok) "Clicked \"$target\"" else "Click rejected by view")
                }
                current = current.parent
                depth++
            }
        }
        emitLog("✕ Could not find clickable item matching \"$target\"")
        return Pair(false, "No clickable item found matching \"$target\"")
    }

    /**
     * Writes [text] into the currently focused or first editable field on screen.
     * Optionally submits the IME search/enter action on Android 11+ (API 30+).
     * Hard-blocked on password, OTP, PIN, CAPTCHA, and banking/payment screens via [AccessibilityActionGuard].
     */
    fun typeText(text: String, submitSearch: Boolean = false): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return Pair(false, "No active window root available")
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.isEditable }
            ?: findFirstEditableNode(root)
            ?: return Pair(false, "No focused or editable text field found on screen")

        val pkg = _activePackageName.value
        val (allowed, reason) = AccessibilityActionGuard.canTypeIntoNode(pkg, field)
        if (!allowed) {
            emitLog("⚠ $reason")
            AutomationHistoryManager.record("type_text", "accessibility", reason, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, reason)
        }

        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        // Fallback: clipboard paste if ACTION_SET_TEXT isn't accepted by a custom input
        if (!ok) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("ankita_input", text))
            ok = field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

        if (ok && submitSearch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        val summary = when {
            ok && submitSearch -> "Typed & searched (text length ${text.length})"
            ok -> "Typed text (length ${text.length})"
            else -> "Could not insert text into field"
        }
        emitLog(if (ok) "✓ $summary" else "✕ $summary")
        AutomationHistoryManager.record(
            if (submitSearch) "search" else "type_text",
            "accessibility",
            summary,
            if (ok) AutomationStatus.EXECUTED else AutomationStatus.FAILED
        )
        return Pair(ok, summary)
    }

    /**
     * Searches on screen by typing [query] into the active/first editable search field and pressing IME Enter.
     */
    fun searchOnScreen(query: String): Pair<Boolean, String> =
        typeText(query, submitSearch = true)

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isEnabled && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    /**
     * Optional system navigation helpers (permitted global actions).
     */
    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    /**
     * Opens a specific Android Settings panel (safe public Settings.ACTION_* intents).
     */
    fun openSettingsPanel(panel: String): Pair<Boolean, String> {
        val key = panel.trim().lowercase()
        val (action, label) = when (key) {
            "wifi", "wi-fi", "internet" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi Settings"
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth Settings"
            "display", "brightness", "screen" -> Settings.ACTION_DISPLAY_SETTINGS to "Display Settings"
            "sound", "volume", "audio" -> Settings.ACTION_SOUND_SETTINGS to "Sound Settings"
            "battery", "power" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery Settings"
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS to "Apps Settings"
            "notifications", "notification" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS to "Notification Settings"
                } else {
                    Settings.ACTION_SETTINGS to "System Settings"
                }
            }
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Location Settings"
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS to "Accessibility Settings"
            "storage", "space" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "Storage Settings"
            else -> Settings.ACTION_SETTINGS to "System Settings"
        }
        return try {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            startActivity(intent)
            emitLog("✓ Opened $label")
            Pair(true, "Opened $label")
        } catch (e: Exception) {
            val fallback = try {
                startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                emitLog("✓ Opened System Settings (fallback)")
                Pair(true, "Opened System Settings")
            } catch (_: Exception) {
                emitLog("✕ Failed to open $label")
                Pair(false, "Could not open $label: ${e.message ?: "error"}")
            }
            fallback
        }
    }

    /**
     * Launches an installed app by visible app label or package name substring.
     */
    fun openAppByName(query: String): Pair<Boolean, String> {
        val target = query.trim().lowercase()
        if (target.isEmpty()) return Pair(false, "Empty app name")
        val pm = packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val candidates = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, android.content.pm.PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        } catch (e: Exception) {
            emitLog("✕ App query failed: ${e.message}")
            return Pair(false, "Could not query installed apps")
        }

        val exact = candidates.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().trim().lowercase()
            label == target || info.activityInfo.packageName.lowercase() == target
        }
        val match = exact ?: candidates.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().trim().lowercase()
            label.contains(target) || info.activityInfo.packageName.lowercase().contains(target)
        } ?: return run {
            emitLog("✕ App not found: \"$query\"")
            Pair(false, "App not installed or not visible: \"$query\"")
        }

        val appLabel = match.loadLabel(pm).toString()
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return Pair(false, "No launch intent for $appLabel")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launchIntent)
            emitLog("✓ Opened app: $appLabel")
            Pair(true, "Opened $appLabel")
        } catch (e: Exception) {
            emitLog("✕ Failed to open $appLabel")
            Pair(false, "Failed to launch $appLabel: ${e.message ?: "error"}")
        }
    }

    /**
     * Safely opens web/communication URIs (http, https, mailto, tel, sms only).
     */
    fun openUri(rawUrl: String): Pair<Boolean, String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return Pair(false, "Empty URL")
        val parsed = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return Pair(false, "Invalid URL")
        }
        val scheme = parsed.scheme?.lowercase() ?: return Pair(false, "Missing URL scheme")
        if (scheme !in setOf("http", "https", "mailto", "tel", "sms")) {
            emitLog("✕ Blocked unsupported URI scheme: $scheme")
            return Pair(false, "Unsupported URL scheme: $scheme")
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            emitLog("✓ Opened link ($scheme)")
            Pair(true, "Opened $trimmed")
        } catch (e: Exception) {
            emitLog("✕ Failed to open link")
            Pair(false, "Could not open link: ${e.message ?: "no handler app"}")
        }
    }

    /**
     * Collects real hardware telemetry from Android APIs (never simulated values).
     */
    fun getDeviceTelemetry(): JSONObject {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempC = if (tempTenths > 0) tempTenths / 10.0 else -1.0

        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamGb = if (memInfo.totalMem > 0) memInfo.totalMem / 1_073_741_824.0 else 0.0
        val availRamGb = if (memInfo.availMem > 0) memInfo.availMem / 1_073_741_824.0 else 0.0
        val usedRamGb = (totalRamGb - availRamGb).coerceAtLeast(0.0)

        val stat = StatFs(Environment.getDataDirectory().path)
        val totalStorageGb = (stat.blockCountLong * stat.blockSizeLong) / 1_073_741_824.0
        val freeStorageGb = (stat.availableBlocksLong * stat.blockSizeLong) / 1_073_741_824.0

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networkLabel = try {
            val active = cm?.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Connected"
            }
        } catch (_: Exception) {
            "Unknown"
        }

        val (w, h) = getScreenSizePx()
        return JSONObject().apply {
            put("ok", true)
            put("source", "android_native")
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("androidVersion", Build.VERSION.RELEASE ?: "")
            put("batteryPercent", if (batteryPercent >= 0) batteryPercent else JSONObject.NULL)
            put("charging", isCharging)
            put("temperatureC", if (tempC > 0) Math.round(tempC * 10.0) / 10.0 else JSONObject.NULL)
            put("ramTotalGb", Math.round(totalRamGb * 10.0) / 10.0)
            put("ramUsedGb", Math.round(usedRamGb * 10.0) / 10.0)
            put("storageTotalGb", Math.round(totalStorageGb * 10.0) / 10.0)
            put("storageFreeGb", Math.round(freeStorageGb * 10.0) / 10.0)
            put("network", networkLabel)
            put("activePackage", _activePackageName.value ?: JSONObject.NULL)
            put("screen", "${w}x${h}")
            put("flashlightOn", flashlightEnabled)
        }
    }

    /**
     * Turns the rear flashlight/torch on, off, or toggles it using CameraManager.
     */
    fun setFlashlight(mode: String): Pair<Boolean, String> {
        val targetState = when (mode.trim().lowercase()) {
            "on", "true", "enable" -> true
            "off", "false", "disable" -> false
            else -> !flashlightEnabled
        }
        return try {
            val camMgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = camMgr.cameraIdList.firstOrNull { id ->
                val chars = camMgr.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facingBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && facingBack
            } ?: camMgr.cameraIdList.firstOrNull { id ->
                camMgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return Pair(false, "No flashlight available on this device")

            camMgr.setTorchMode(cameraId, targetState)
            flashlightEnabled = targetState
            val msg = if (targetState) "Flashlight turned ON" else "Flashlight turned OFF"
            emitLog("✓ $msg")
            Pair(true, msg)
        } catch (e: Exception) {
            emitLog("✕ Flashlight error: ${e.message}")
            Pair(false, "Flashlight failed: ${e.message ?: "error"}")
        }
    }

    /**
     * Adjusts device volume cleanly via AudioManager (up, down, mute, unmute).
     */
    fun adjustDeviceVolume(action: String): Pair<Boolean, String> {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val flags = AudioManager.FLAG_SHOW_UI
            val msg = when (action.trim().lowercase()) {
                "up", "raise", "increase" -> {
                    am.adjustVolume(AudioManager.ADJUST_RAISE, flags)
                    "Volume turned up"
                }
                "down", "lower", "decrease" -> {
                    am.adjustVolume(AudioManager.ADJUST_LOWER, flags)
                    "Volume turned down"
                }
                "mute", "silent" -> {
                    am.adjustVolume(AudioManager.ADJUST_MUTE, flags)
                    "Volume muted"
                }
                "unmute" -> {
                    am.adjustVolume(AudioManager.ADJUST_UNMUTE, flags)
                    "Volume unmuted"
                }
                else -> return Pair(false, "Unsupported volume action: $action")
            }
            emitLog("✓ $msg")
            Pair(true, msg)
        } catch (e: Exception) {
            Pair(false, "Volume control failed: ${e.message ?: "error"}")
        }
    }

    fun openNotificationsShade(): Boolean {
        val ok = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        emitLog(if (ok) "✓ Opened notifications" else "✕ Notifications action failed")
        return ok
    }

    fun openQuickSettingsShade(): Boolean {
        val ok = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        emitLog(if (ok) "✓ Opened Quick Settings" else "✕ Quick Settings action failed")
        return ok
    }

    fun lockDeviceScreen(): Pair<Boolean, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            emitLog(if (ok) "✓ Locked screen" else "✕ Lock screen rejected")
            Pair(ok, if (ok) "Screen locked" else "Lock screen rejected by Android")
        } else {
            Pair(false, "Lock screen requires Android 9+")
        }
    }

    fun takeDeviceScreenshot(): Pair<Boolean, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            emitLog(if (ok) "✓ Screenshot captured" else "✕ Screenshot rejected")
            Pair(ok, if (ok) "Screenshot captured" else "Screenshot rejected by Android")
        } else {
            Pair(false, "Screenshot requires Android 9+")
        }
    }

    /**
     * Creates a real alarm in the phone's default Clock app (timeHHMM like "07:30").
     */
    fun setNativeAlarm(timeHHMM: String, label: String): Pair<Boolean, String> {
        val parts = timeHHMM.trim().split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return Pair(false, "Invalid time (use HH:MM)")
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return Pair(false, "Invalid time range")
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            emitLog("✓ Set alarm for %02d:%02d".format(hour, minute))
            Pair(true, "Opened Clock to set alarm for %02d:%02d".format(hour, minute))
        } catch (e: Exception) {
            Pair(false, "Could not set alarm: ${e.message ?: "error"}")
        }
    }

    /**
     * Starts a real countdown timer in the phone's default Clock app.
     */
    fun setNativeTimer(seconds: Int, label: String): Pair<Boolean, String> {
        val safeSec = seconds.coerceIn(1, 86_400)
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, safeSec)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            emitLog("✓ Started ${safeSec}s timer")
            Pair(true, "Opened Clock timer for ${safeSec}s")
        } catch (e: Exception) {
            Pair(false, "Could not start timer: ${e.message ?: "error"}")
        }
    }

    private fun clampPoint(x: Float, y: Float): PointFCompat {
        val (w, h) = getScreenSizePx()
        val clampedX = x.coerceIn(0f, (w - 1).toFloat())
        val clampedY = y.coerceIn(0f, (h - 1).toFloat())
        return PointFCompat(clampedX, clampedY)
    }

    private fun dispatchSingleStroke(
        label: String,
        path: Path,
        durationMs: Long,
        onResult: ((GestureDispatchStatus) -> Unit)?
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            notifyResult(
                GestureDispatchStatus.Rejected(label, "Gesture dispatch requires Android 7.0+"),
                onResult
            )
            return false
        }

        val stroke = try {
            GestureDescription.StrokeDescription(path, 0L, durationMs)
        } catch (e: IllegalArgumentException) {
            notifyResult(
                GestureDispatchStatus.Rejected(label, e.message ?: "Invalid stroke parameters"),
                onResult
            )
            return false
        }

        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                super.onCompleted(gestureDescription)
                notifyResult(GestureDispatchStatus.Completed(label), onResult)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                super.onCancelled(gestureDescription)
                notifyResult(GestureDispatchStatus.Cancelled(label), onResult)
            }
        }

        return try {
            val accepted = dispatchGesture(gesture, callback, mainHandler)
            if (!accepted) {
                notifyResult(
                    GestureDispatchStatus.Rejected(
                        label,
                        "System rejected gesture (check canPerformGestures, overlays, or lock state)"
                    ),
                    onResult
                )
            }
            accepted
        } catch (e: SecurityException) {
            notifyResult(
                GestureDispatchStatus.Rejected(label, "SecurityException: ${e.message}"),
                onResult
            )
            false
        } catch (e: IllegalStateException) {
            notifyResult(
                GestureDispatchStatus.Rejected(label, "Service not ready: ${e.message}"),
                onResult
            )
            false
        }
    }

    private fun notifyResult(
        status: GestureDispatchStatus,
        onResult: ((GestureDispatchStatus) -> Unit)?
    ) {
        val message = when (status) {
            is GestureDispatchStatus.Completed -> "✓ Completed: ${status.label}"
            is GestureDispatchStatus.Cancelled -> "⚠ Cancelled: ${status.label}"
            is GestureDispatchStatus.Rejected -> "✕ Rejected: ${status.label} (${status.reason})"
        }
        Log.d(TAG, message)
        emitLog(message)
        mainHandler.post {
            onResult?.invoke(status)
        }
    }

    private data class PointFCompat(val x: Float, val y: Float)

    companion object {
        private const val TAG = "GestureA11yService"
        private const val DEFAULT_TAP_DURATION_MS = 60L
        private const val DEFAULT_SWIPE_DURATION_MS = 350L
        private const val DEFAULT_SCROLL_DURATION_MS = 400L
        private const val MAX_GESTURE_DURATION_MS = 60_000L
        private const val MAX_LOG_ENTRIES = 25

        @Volatile
        private var serviceRef: WeakReference<GestureAccessibilityService>? = null

        @Volatile
        private var flashlightEnabled = false

        val instance: GestureAccessibilityService?
            get() = serviceRef?.get()

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _screenSizePx = MutableStateFlow(Pair(1080, 2400))
        val screenSizePx: StateFlow<Pair<Int, Int>> = _screenSizePx.asStateFlow()

        private val _activePackageName = MutableStateFlow<String?>(null)
        val activePackageName: StateFlow<String?> = _activePackageName.asStateFlow()

        private val _gestureLogs = MutableStateFlow<List<String>>(emptyList())
        val gestureLogs: StateFlow<List<String>> = _gestureLogs.asStateFlow()

        fun emitLog(entry: String) {
            val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            val line = "[$timestamp] $entry"
            _gestureLogs.value = (listOf(line) + _gestureLogs.value).take(MAX_LOG_ENTRIES)
        }

        fun clearLogs() {
            _gestureLogs.value = emptyList()
        }
    }
}
