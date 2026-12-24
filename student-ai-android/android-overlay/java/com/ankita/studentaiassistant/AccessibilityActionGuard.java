package com.ankita.studentaiassistant;

import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Locale;

/**
 * Hard security boundary for Accessibility-based UI automation.
 * Strictly blocks interaction with password fields, OTP/CAPTCHA inputs,
 * payment/UPI/banking apps, and system permission grant dialogs.
 */
public final class AccessibilityActionGuard {

    private static final String[] BLOCKED_PACKAGE_TOKENS = new String[] {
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
    };

    private static final String[] SENSITIVE_LABEL_TOKENS = new String[] {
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
    };

    private AccessibilityActionGuard() {}

    public static final class GuardDecision {
        public final boolean allowed;
        public final String reason;

        public GuardDecision(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }
    }

    public static boolean isPackageBlocked(String packageName) {
        if (packageName == null) {
            return false;
        }
        String pkg = packageName.trim().toLowerCase(Locale.ROOT);
        if (pkg.isEmpty()) {
            return false;
        }
        for (String token : BLOCKED_PACKAGE_TOKENS) {
            if (pkg.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSensitiveLabel(String label) {
        if (label == null) {
            return false;
        }
        String lower = label.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return false;
        }
        for (String token : SENSITIVE_LABEL_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public static GuardDecision canTypeIntoNode(String activePackage, AccessibilityNodeInfo node) {
        if (isPackageBlocked(activePackage)) {
            return new GuardDecision(false, "Blocked for security: sensitive or system app (" + activePackage + ").");
        }
        if (node != null && node.isPassword()) {
            return new GuardDecision(false, "Blocked for security: cannot type into password fields.");
        }
        StringBuilder sb = new StringBuilder();
        if (node != null) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && node.getHintText() != null) {
                sb.append(node.getHintText()).append(' ');
            }
            if (node.getContentDescription() != null) {
                sb.append(node.getContentDescription()).append(' ');
            }
            if (node.getViewIdResourceName() != null) {
                sb.append(node.getViewIdResourceName());
            }
        }
        if (isSensitiveLabel(sb.toString())) {
            return new GuardDecision(false, "Blocked for security: OTP, PIN, or payment field detected.");
        }
        return new GuardDecision(true, "ok");
    }

    public static GuardDecision canClickLabel(String activePackage, String label, AccessibilityNodeInfo node) {
        if (isPackageBlocked(activePackage)) {
            return new GuardDecision(false, "Blocked for security: protected banking, payment, or permission screen.");
        }
        if (node != null && node.isPassword()) {
            return new GuardDecision(false, "Blocked for security: password control.");
        }
        String combined = (label == null ? "" : label) + " " +
            (node != null && node.getContentDescription() != null ? node.getContentDescription() : "");
        if (isSensitiveLabel(combined)) {
            return new GuardDecision(false, "Blocked for security: sensitive payment/OTP/password button.");
        }
        return new GuardDecision(true, "ok");
    }
}
