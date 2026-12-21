package com.ankita.companion

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Modular, native-first Android Phone Control Action Manager.
 *
 * Design principles:
 * 1. Prefer official Android Intents / APIs first before Accessibility UI gestures.
 * 2. Reuse [GestureAccessibilityService] for UI/hardware actions (never duplicate AccessibilityService).
 * 3. Gate irreversible actions (calls, messages, locks) behind [ActionConfirmationManager].
 * 4. Log every executed/blocked/pending action in [AutomationHistoryManager].
 */
object AndroidActionManager {

    fun openMapsNavigation(context: Context, destination: String, source: String = "voice"): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("navigate_maps")
        if (!gate.ok) {
            AutomationHistoryManager.record("navigate_maps", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val clean = destination.trim()
        if (clean.isEmpty()) return Pair(false, "No destination provided.")
        val encoded = Uri.encode(clean)
        val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val geoFallback = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            if (navIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(navIntent)
            } else {
                context.startActivity(geoFallback)
            }
            val msg = "Opened Maps navigation for \"$clean\""
            AutomationHistoryManager.record("navigate_maps", source, msg, AutomationStatus.EXECUTED)
            Pair(true, msg)
        } catch (e: Exception) {
            val msg = "Could not open Maps: ${e.message ?: "error"}"
            AutomationHistoryManager.record("navigate_maps", source, msg, AutomationStatus.FAILED)
            Pair(false, msg)
        }
    }

    fun openShareSheet(context: Context, text: String, title: String = "Share with", source: String = "voice"): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("share_text")
        if (!gate.ok) {
            AutomationHistoryManager.record("share_text", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val clean = text.trim()
        if (clean.isEmpty()) return Pair(false, "Nothing to share.")
        return try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, clean)
            }
            val chooser = Intent.createChooser(send, title).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            val msg = "Opened Android Share Sheet"
            AutomationHistoryManager.record("share_text", source, msg, AutomationStatus.EXECUTED)
            Pair(true, msg)
        } catch (e: Exception) {
            val msg = "Could not open Share Sheet: ${e.message ?: "error"}"
            AutomationHistoryManager.record("share_text", source, msg, AutomationStatus.FAILED)
            Pair(false, msg)
        }
    }

    /**
     * Prepares a phone call using ACTION_DIAL (opens dialer, never places a call silently)
     * AND requires explicit user confirmation in [ActionConfirmationManager].
     */
    fun requestCallConfirmation(context: Context, phoneNumber: String, label: String = "", source: String = "voice"): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("prepare_call")
        if (!gate.ok) {
            AutomationHistoryManager.record("prepare_call", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val cleanDigits = phoneNumber.replace(Regex("[^0-9+]"), "")
        if (cleanDigits.length < 3) return Pair(false, "Invalid phone number.")
        val display = if (label.isNotBlank()) "$label ($cleanDigits)" else cleanDigits
        ActionConfirmationManager.enqueue(
            action = "prepare_call",
            title = "Open dialer for $display",
            details = "Tap Approve to open the Android dialer ready to call $display.",
            source = source
        ) {
            try {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanDigits")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(dialIntent)
                Pair(true, "Opened dialer for $display")
            } catch (e: Exception) {
                Pair(false, "Could not open dialer: ${e.message ?: "error"}")
            }
        }
        return Pair(true, "Confirmation requested to call $display. Please tap Approve.")
    }

    /**
     * Prepares an SMS message using ACTION_SENDTO (`smsto:`) AND requires explicit user confirmation.
     * Never sends messages silently without user approval.
     */
    fun requestMessageConfirmation(
        context: Context,
        phoneNumber: String,
        body: String,
        source: String = "voice"
    ): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("prepare_message")
        if (!gate.ok) {
            AutomationHistoryManager.record("prepare_message", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val cleanDigits = phoneNumber.replace(Regex("[^0-9+]"), "")
        if (cleanDigits.length < 3) return Pair(false, "Invalid recipient number.")
        ActionConfirmationManager.enqueue(
            action = "prepare_message",
            title = "Prepare message to $cleanDigits",
            details = "Tap Approve to open your SMS app with this draft (you press Send).",
            source = source
        ) {
            try {
                val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$cleanDigits")).apply {
                    putExtra("sms_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(smsIntent)
                Pair(true, "Opened SMS draft for $cleanDigits")
            } catch (e: Exception) {
                Pair(false, "Could not open SMS app: ${e.message ?: "error"}")
            }
        }
        return Pair(true, "Confirmation requested to prepare message to $cleanDigits.")
    }

    fun requestLockScreenConfirmation(source: String = "voice"): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("lock_screen")
        if (!gate.ok) {
            AutomationHistoryManager.record("lock_screen", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val svc = GestureAccessibilityService.instance
            ?: return Pair(false, "Enable Accessibility first.")
        ActionConfirmationManager.enqueue(
            action = "lock_screen",
            title = "Lock device screen",
            details = "Tap Approve to lock this device immediately.",
            source = source
        ) {
            svc.lockDeviceScreen()
        }
        return Pair(true, "Confirmation requested to lock screen.")
    }

    fun executeSafeDeviceCommand(
        context: Context,
        rawCommand: String,
        source: String = "voice"
    ): Pair<Boolean, String> {
        val gate = AutomationControlState.checkExecutionAllowed("device_command")
        if (!gate.ok) {
            AutomationHistoryManager.record("device_command", source, gate.message, AutomationStatus.BLOCKED_SECURITY)
            return Pair(false, gate.message)
        }
        val lower = rawCommand.trim().lowercase()
        val svc = GestureAccessibilityService.instance

        val result: Pair<Boolean, String> = when {
            lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light on") ->
                svc?.setFlashlight("on") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light off") ->
                svc?.setFlashlight("off") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("torch") || lower.contains("flashlight") ->
                svc?.setFlashlight("toggle") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("volume up") || lower.contains("louder") || lower.contains("awaaz badhao") ->
                svc?.adjustDeviceVolume("up") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("volume down") || lower.contains("quieter") || lower.contains("awaaz kam") ->
                svc?.adjustDeviceVolume("down") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("mute") || lower.contains("silent") ->
                svc?.adjustDeviceVolume("mute") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("battery") || lower.contains("device status") -> {
                if (svc != null) {
                    val info = svc.getDeviceTelemetry()
                    val pct = info.optInt("batteryPercent", -1)
                    val ram = info.optDouble("ramUsedGb", 0.0)
                    val totalRam = info.optDouble("ramTotalGb", 0.0)
                    if (pct >= 0) Pair(true, "Battery is $pct percent. RAM used $ram of $totalRam gigabytes.")
                    else Pair(true, "Device status read.")
                } else {
                    Pair(false, "Enable Accessibility to read battery and status.")
                }
            }
            lower.contains("scroll down") || lower.contains("neeche scroll") ->
                if (svc != null) { svc.scrollDown(); Pair(true, "Scrolled down.") } else Pair(false, "Enable Accessibility first.")
            lower.contains("scroll up") || lower.contains("upar scroll") ->
                if (svc != null) { svc.scrollUp(); Pair(true, "Scrolled up.") } else Pair(false, "Enable Accessibility first.")
            lower == "back" || lower.contains("go back") || lower.contains("peeche jao") ->
                if (svc != null) { svc.performBack(); Pair(true, "Going back.") } else Pair(false, "Enable Accessibility first.")
            lower == "home" || lower.contains("go home") ->
                if (svc != null) { svc.performHome(); Pair(true, "Going home.") } else Pair(false, "Enable Accessibility first.")
            lower.contains("recents") || lower.contains("recent apps") ->
                if (svc != null) { svc.performRecents(); Pair(true, "Opened recent apps.") } else Pair(false, "Enable Accessibility first.")
            lower.contains("notification") ->
                if (svc != null) { svc.openNotificationsShade(); Pair(true, "Opened notifications.") } else Pair(false, "Enable Accessibility first.")
            lower.contains("quick settings") ->
                if (svc != null) { svc.openQuickSettingsShade(); Pair(true, "Opened quick settings.") } else Pair(false, "Enable Accessibility first.")
            lower.contains("screenshot") ->
                svc?.takeDeviceScreenshot() ?: Pair(false, "Enable Accessibility first.")
            lower.contains("lock screen") || lower.contains("lock phone") ->
                return requestLockScreenConfirmation(source)
            lower.contains("wifi") || lower.contains("wi-fi") ->
                svc?.openSettingsPanel("wifi") ?: Pair(false, "Enable Accessibility first.")
            lower.contains("bluetooth") ->
                svc?.openSettingsPanel("bluetooth") ?: Pair(false, "Enable Accessibility first.")
            lower.startsWith("navigate to ") ->
                return openMapsNavigation(context, rawCommand.substring(12).trim(), source)
            lower.startsWith("open ") || lower.startsWith("kholo ") -> {
                val appName = rawCommand.substringAfter(' ').trim()
                if (svc != null && appName.isNotEmpty()) svc.openAppByName(appName)
                else Pair(false, "Enable Accessibility to open apps.")
            }
            else -> Pair(false, "Unrecognized local command.")
        }

        AutomationHistoryManager.record(
            action = "device_command",
            source = source,
            summary = result.second,
            status = if (result.first) AutomationStatus.EXECUTED else AutomationStatus.FAILED
        )
        return result
    }
}
