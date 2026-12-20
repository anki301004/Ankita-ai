package com.ankita.companion

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityManager

/**
 * Helper utilities to reliably verify whether [GestureAccessibilityService]
 * is enabled in Android System Settings and launch the Accessibility settings page.
 */
object AccessibilityStatusHelper {

    /**
     * Returns true if the service is enabled in Settings.Secure OR actively bound in [AccessibilityManager].
     */
    fun isServiceEnabled(context: Context): Boolean {
        val expectedComponent = ComponentName(context, GestureAccessibilityService::class.java)
        val expectedFlattened = expectedComponent.flattenToString()

        // Check 1: Active services reported by AccessibilityManager
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabledServices = am?.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ).orEmpty()
        val foundInManager = enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == context.packageName &&
                serviceInfo.name == GestureAccessibilityService::class.java.name
        }
        if (foundInManager) return true

        // Check 2: Fallback check in Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val settingValue = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(settingValue)
        while (splitter.hasNext()) {
            val component = splitter.next()
            if (component.equals(expectedFlattened, ignoreCase = true) ||
                component.equals(expectedComponent.flattenToShortString(), ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Opens Android's Accessibility Settings screen so the user can manually grant access.
     */
    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
