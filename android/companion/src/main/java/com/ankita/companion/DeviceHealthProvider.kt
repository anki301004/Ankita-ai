package com.ankita.companion

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import kotlin.math.round

data class DeviceHealthSnapshot(
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val appVersion: String,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val temperatureC: Double?,
    val ramUsedGb: Double?,
    val ramTotalGb: Double?,
    val storageFreeGb: Double?,
    val storageTotalGb: Double?,
    val networkStatus: String,
    val screenResolution: String,
    val accessibilityBound: Boolean,
    val localBridgeRunning: Boolean,
    val voiceServiceRunning: Boolean
)

/**
 * Read-only device health reader using only standard supported Android APIs.
 * Works even when AccessibilityService is disabled and requests zero extra permissions.
 */
object DeviceHealthProvider {

    fun readSnapshot(context: Context): DeviceHealthSnapshot {
        val appCtx = context.applicationContext

        val batteryIntent = try {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else null
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempC = if (tempTenths > 0) round(tempTenths.toDouble()) / 10.0 else null

        val (ramUsedGb, ramTotalGb) = try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val mem = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mem)
                val total = if (mem.totalMem > 0) round((mem.totalMem / 1_073_741_824.0) * 10.0) / 10.0 else null
                val avail = if (mem.availMem >= 0) mem.availMem / 1_073_741_824.0 else 0.0
                val used = if (total != null) {
                    round(((mem.totalMem / 1_073_741_824.0) - avail).coerceAtLeast(0.0) * 10.0) / 10.0
                } else null
                used to total
            } else {
                null to null
            }
        } catch (_: Exception) {
            null to null
        }

        val (storageFreeGb, storageTotalGb) = try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val total = round(((stat.blockCountLong * stat.blockSizeLong) / 1_073_741_824.0) * 10.0) / 10.0
            val free = round(((stat.availableBlocksLong * stat.blockSizeLong) / 1_073_741_824.0) * 10.0) / 10.0
            free to total
        } catch (_: Exception) {
            null to null
        }

        val networkStatus = try {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Connected"
            }
        } catch (_: Exception) {
            "Unavailable"
        }

        val dm = appCtx.resources?.displayMetrics
        val resolution = if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
            "${dm.widthPixels}×${dm.heightPixels}px"
        } else {
            "Unavailable"
        }

        val appVersion = try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.packageManager.getPackageInfo(
                    appCtx.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            }
            pkgInfo.versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }

        val model = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
            .ifBlank { "Android Device" }

        return DeviceHealthSnapshot(
            model = model,
            androidRelease = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            appVersion = appVersion,
            batteryPercent = batteryPct,
            isCharging = charging,
            temperatureC = tempC,
            ramUsedGb = ramUsedGb,
            ramTotalGb = ramTotalGb,
            storageFreeGb = storageFreeGb,
            storageTotalGb = storageTotalGb,
            networkStatus = networkStatus,
            screenResolution = resolution,
            accessibilityBound = GestureAccessibilityService.isConnected.value,
            localBridgeRunning = LocalBridgeServer.isRunning(),
            voiceServiceRunning = VoiceControlHostRegistry.isVoiceServiceRunning()
        )
    }
}
