package com.ankita.companion

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Hard security boundary for Accessibility-based UI automation.
 * Strictly blocks interaction with password fields, OTP/CAPTCHA inputs,
 * payment/UPI/banking apps, and system permission grant dialogs.
 */
object AccessibilityActionGuard {

    private val BLOCKED_PACKAGE_TOKENS = listOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.amazon.mShop.android.shopping",
        "com.sbi.",
        "com.csam.icici",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.msf.kbank.mobile", // Kotak
        "com.bank",
        "banking",
        "wallet",
        "payment",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.systemui" // Protect lock screen & biometric sheets
    )

    private val SENSITIVE_LABEL_TOKENS = listOf(
        "password",
        "passcode",
        "pin code",
        "enter pin",
        "upi pin",
        "otp",
        "one time password",
        "verification code",
        "cvv",
        "card number",
        "captcha",
        "confirm payment",
        "pay now",
        "send money",
        "transfer money",
        "authorize payment",
        "biometric",
        "fingerprint"
    )

    fun isPackageBlocked(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase() ?: return false
        if (pkg.isEmpty()) return false
        return BLOCKED_PACKAGE_TOKENS.any { token -> pkg.contains(token) }
    }

    fun isSensitiveLabel(label: String?): Boolean {
        val lower = label?.trim()?.lowercase() ?: return false
        if (lower.isEmpty()) return false
        return SENSITIVE_LABEL_TOKENS.any { token -> lower.contains(token) }
    }

    /**
     * Checks whether typing into [node] is permitted.
     * Never writes into password fields or sensitive OTP/PIN/payment fields.
     */
    fun canTypeIntoNode(activePackage: String?, node: AccessibilityNodeInfo): Pair<Boolean, String> {
        if (isPackageBlocked(activePackage)) {
            return Pair(false, "Blocked for security: sensitive or system app ($activePackage).")
        }
        if (node.isPassword) {
            return Pair(false, "Blocked for security: cannot type into password fields.")
        }
        val hint = "${node.hintText ?: ""} ${node.contentDescription ?: ""} ${node.viewIdResourceName ?: ""}"
        if (isSensitiveLabel(hint)) {
            return Pair(false, "Blocked for security: OTP, PIN, or payment field detected.")
        }
        return Pair(true, "ok")
    }

    /**
     * Checks whether clicking a node matching [label] is permitted.
     */
    fun canClickLabel(activePackage: String?, label: String, node: AccessibilityNodeInfo?): Pair<Boolean, String> {
        if (isPackageBlocked(activePackage)) {
            return Pair(false, "Blocked for security: protected banking, payment, or permission screen.")
        }
        if (node?.isPassword == true) {
            return Pair(false, "Blocked for security: password control.")
        }
        val combined = "$label ${node?.contentDescription ?: ""}"
        if (isSensitiveLabel(combined)) {
            return Pair(false, "Blocked for security: sensitive payment/OTP/password button.")
        }
        return Pair(true, "ok")
    }
}
