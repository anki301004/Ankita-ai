package com.ankita.companion

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Snapshot of official Android permissions & OS readiness for ANKITA on Android 12+ (API 31–35).
 */
data class PermissionSnapshot(
    val sdkInt: Int,
    val recordAudioGranted: Boolean,
    val postNotificationsGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val accessibilityBound: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val notificationListenerGranted: Boolean,
    val overlayGranted: Boolean,
    val canStartMicForegroundService: Boolean,
    val foregroundServiceNotice: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sdkInt", sdkInt)
        put("recordAudioGranted", recordAudioGranted)
        put("postNotificationsGranted", postNotificationsGranted)
        put("accessibilityEnabled", accessibilityEnabled)
        put("accessibilityBound", accessibilityBound)
        put("ignoringBatteryOptimizations", ignoringBatteryOptimizations)
        put("notificationListenerGranted", notificationListenerGranted)
        put("overlayGranted", overlayGranted)
        put("canStartMicForegroundService", canStartMicForegroundService)
        put("foregroundServiceNotice", foregroundServiceNotice)
    }
}

/**
 * Central permission checker and safe Settings-page launcher for ANKITA.
 * Never attempts to bypass Android consent dialogs or restricted settings.
 */
object PermissionManager {

    fun hasRecordAudio(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Checks whether the user has explicitly granted Notification Listener access in Settings.
     * Required before any future notification-reading feature runs.
     */
    fun isNotificationListenerGranted(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val pkgPrefix = "${context.packageName}/"
        return flat.split(':').any { entry ->
            entry.startsWith(pkgPrefix, ignoreCase = true) ||
                ComponentName.unflattenFromString(entry)?.packageName == context.packageName
        }
    }

    fun canDrawOverlays(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true

    fun snapshot(context: Context): PermissionSnapshot {
        val mic = hasRecordAudio(context)
        val notif = hasPostNotifications(context)
        val a11yEnabled = AccessibilityStatusHelper.isServiceEnabled(context)
        val a11yBound = GestureAccessibilityService.isConnected.value
        val batteryFree = isIgnoringBatteryOptimizations(context)
        val notifListener = isNotificationListenerGranted(context)
        val overlay = canDrawOverlays(context)

        val notice = when {
            !mic -> "Microphone permission required before starting background voice session."
            !overlay -> "Grant Overlay permission to display the floating ANKITA voice bubble over other apps."
            !batteryFree -> "Battery optimization is active. On Redmi Pad / HyperOS, set Battery saver to 'No restrictions' for reliable background voice."
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                "Android 14+ microphone foreground service must be started from foreground app visibility."
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                "Android 12+ foreground service rules apply; keep notification visible while active."
            else -> "Ready."
        }

        return PermissionSnapshot(
            sdkInt = Build.VERSION.SDK_INT,
            recordAudioGranted = mic,
            postNotificationsGranted = notif,
            accessibilityEnabled = a11yEnabled,
            accessibilityBound = a11yBound,
            ignoringBatteryOptimizations = batteryFree,
            notificationListenerGranted = notifListener,
            overlayGranted = overlay,
            canStartMicForegroundService = mic,
            foregroundServiceNotice = notice
        )
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /**
     * Opens the official Battery Optimization settings list (Play-safe, requires no special permission).
     */
    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetailsSettings(context)
        }
    }

    fun openOverlaySettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetailsSettings(context)
        }
    }

    fun openNotificationListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
