package com.ankita.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests (no Robolectric / emulator required).
 * Covers core Hindi/Hinglish/English stop commands, language detection,
 * wake phrase constant, and Accessibility security boundary checks.
 */
class AnkitaCompanionLogicTest {

    @Test
    fun preferredWakePhraseIsHeyAnkita() {
        assertEquals("Hey ANKITA", LocalPcmWakeWordEngine.PREFERRED_WAKE_PHRASE)
    }

    @Test
    fun voiceStopCommandsMatchHindiHinglishEnglish() {
        val stopPhrases = listOf(
            "stop",
            "Stop!",
            "Ruko",
            "Hey Ankita ruko",
            "cancel",
            "bas karo",
            "chup",
            "band karo",
            "never mind",
            "रुको",
            "बस",
            "बंद करो",
            "रद्द करो"
        )
        for (phrase in stopPhrases) {
            assertTrue("Expected stop match for: $phrase", VoiceSessionManager.isStopCommand(phrase))
        }
    }

    @Test
    fun voiceStopCommandsDoNotMatchNormalQuestions() {
        val normalPhrases = listOf(
            "explain what stop signs mean",
            "how do I cancel a train ticket",
            "tell me about bus stop near Gaya",
            "what is Ohm's law"
        )
        for (phrase in normalPhrases) {
            assertFalse("Unexpected stop match for: $phrase", VoiceSessionManager.isStopCommand(phrase))
        }
    }

    @Test
    fun detectLanguageTagSwitchesBetweenHindiAndEnglish() {
        assertEquals("hi-IN", VoiceSessionManager.detectLanguageTag("न्यूटन का पहला नियम बताओ"))
        assertEquals("en-IN", VoiceSessionManager.detectLanguageTag("Ankita torch on karo"))
        assertEquals("en-IN", VoiceSessionManager.detectLanguageTag("Explain gravity simply"))
    }

    @Test
    fun securityGuardBlocksBankingPaymentAndPermissionPackages() {
        assertTrue(AccessibilityActionGuard.isPackageBlocked("com.google.android.apps.nbu.paisa.user"))
        assertTrue(AccessibilityActionGuard.isPackageBlocked("com.phonepe.app"))
        assertTrue(AccessibilityActionGuard.isPackageBlocked("net.one97.paytm"))
        assertTrue(AccessibilityActionGuard.isPackageBlocked("in.org.npci.upiapp"))
        assertTrue(AccessibilityActionGuard.isPackageBlocked("com.google.android.permissioncontroller"))
        assertTrue(AccessibilityActionGuard.isPackageBlocked("com.android.systemui"))
        assertFalse(AccessibilityActionGuard.isPackageBlocked("com.google.android.youtube"))
        assertFalse(AccessibilityActionGuard.isPackageBlocked("com.android.chrome"))
    }

    @Test
    fun securityGuardBlocksSensitivePasswordOtpAndPaymentLabels() {
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("Enter UPI PIN"))
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("One time password"))
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("Enter OTP"))
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("Confirm payment"))
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("Password"))
        assertTrue(AccessibilityActionGuard.isSensitiveLabel("CAPTCHA"))
        assertFalse(AccessibilityActionGuard.isSensitiveLabel("Search YouTube"))
        assertFalse(AccessibilityActionGuard.isSensitiveLabel("Play next video"))
    }
}
