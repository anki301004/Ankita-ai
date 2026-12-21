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

    @Test
    fun reconnectBackoffGrowsBoundedAndResets() {
        val backoff = ReconnectBackoff(baseMs = 1_000L, maxMs = 4_000L)
        assertEquals(1_000L, backoff.nextDelayMs())
        assertEquals(2_000L, backoff.nextDelayMs())
        assertEquals(4_000L, backoff.nextDelayMs())
        assertEquals(4_000L, backoff.nextDelayMs())
        backoff.reset()
        assertEquals(0, backoff.attemptCount())
        assertEquals(1_000L, backoff.nextDelayMs())
    }

    @Test
    fun commandDeduplicatorBlocksDuplicatesInsideWindowAndExpires() {
        val dedup = CommandDeduplicator(windowMs = 5_000L, maxEntries = 8)
        assertTrue(dedup.shouldExecute("cmd-1", nowMs = 1_000L))
        assertFalse(dedup.shouldExecute("cmd-1", nowMs = 2_500L))
        assertTrue(dedup.shouldExecute("cmd-2", nowMs = 3_000L))
        assertTrue(dedup.shouldExecute("cmd-1", nowMs = 6_500L))
    }

    @Test
    fun missingElementCooldownPreventsRepeatedSearchForNonexistentText() {
        val cooldown = MissingElementCooldown(cooldownMs = 3_500L)
        assertFalse(cooldown.isInCooldown("com.google.android.youtube", "songserrkkkjh", nowMs = 1_000L))
        cooldown.recordMiss("com.google.android.youtube", "songserrkkkjh", nowMs = 1_000L)
        assertTrue(cooldown.isInCooldown("com.google.android.youtube", "  SONGSERRKKKJH ", nowMs = 2_000L))
        assertFalse(cooldown.isInCooldown("com.android.chrome", "songserrkkkjh", nowMs = 2_000L))
        assertFalse(cooldown.isInCooldown("com.google.android.youtube", "songserrkkkjh", nowMs = 5_000L))
    }

    @Test
    fun elementMatcherChecksTextAndContentDescriptionSafely() {
        assertEquals(2, BridgeElementMatcher.matchScore("Search", null, "search"))
        assertEquals(2, BridgeElementMatcher.matchScore(null, "Play video", "play video"))
        assertEquals(1, BridgeElementMatcher.matchScore("Scroll Target Row #3", null, "target row"))
        assertEquals(1, BridgeElementMatcher.matchScore(null, "Open Wi-Fi Settings button", "wi-fi"))
        assertEquals(0, BridgeElementMatcher.matchScore("Home", "Shorts", "songserrkkkjh"))
        assertEquals(0, BridgeElementMatcher.matchScore(null, null, "   "))
    }

    @Test
    fun actionResultFormatsStructuredErrorDiagnostics() {
        val notFound = ActionResult(false, AutomationErrorCode.ELEMENT_NOT_FOUND, "Could not find \"songserrkkkjh\"", "pkg=youtube")
        assertTrue(notFound.formatLogLine().contains("[ELEMENT_NOT_FOUND]"))
        val blocked = ActionResult(false, AutomationErrorCode.SECURITY_BLOCKED, "Blocked banking screen")
        assertTrue(blocked.formatLogLine().startsWith("⚠ [SECURITY_BLOCKED]"))
        val timedOut = ActionResult(false, AutomationErrorCode.TIMEOUT, "Timed out")
        assertTrue(timedOut.formatLogLine().contains("[TIMEOUT]"))
        val disconnected = ActionResult(false, AutomationErrorCode.BRIDGE_DISCONNECTED, "Bridge disconnected")
        assertTrue(disconnected.formatLogLine().contains("[BRIDGE_DISCONNECTED]"))
    }

    @Test
    fun liveVoiceIntentClassifierHandlesStopPauseResumeAndEnd() {
        assertEquals(VoiceControlIntent.STOP_SPEECH, LiveVoiceStateStore.classifyVoiceIntent("Ruko"))
        assertEquals(VoiceControlIntent.STOP_SPEECH, LiveVoiceStateStore.classifyVoiceIntent("stop"))
        assertEquals(VoiceControlIntent.PAUSE, LiveVoiceStateStore.classifyVoiceIntent("pause conversation"))
        assertEquals(VoiceControlIntent.PAUSE, LiveVoiceStateStore.classifyVoiceIntent("thoda ruko"))
        assertEquals(VoiceControlIntent.RESUME, LiveVoiceStateStore.classifyVoiceIntent("continue"))
        assertEquals(VoiceControlIntent.RESUME, LiveVoiceStateStore.classifyVoiceIntent("आगे बढ़ो"))
        assertEquals(VoiceControlIntent.END_SESSION, LiveVoiceStateStore.classifyVoiceIntent("end conversation"))
        assertEquals(VoiceControlIntent.END_SESSION, LiveVoiceStateStore.classifyVoiceIntent("bye ankita"))
        assertEquals(VoiceControlIntent.NONE, LiveVoiceStateStore.classifyVoiceIntent("explain photosynthesis in Hindi"))
    }

    @Test
    fun liveVoiceStateStoreDeduplicatesAndCapsHistory() {
        LiveVoiceStateStore.clearHistory()
        LiveVoiceStateStore.appendHistory("user", "Hello Ankita")
        LiveVoiceStateStore.appendHistory("user", "Hello Ankita")
        assertEquals(1, LiveVoiceStateStore.getHistorySnapshot().size)
        for (i in 1..15) {
            LiveVoiceStateStore.appendHistory(if (i % 2 == 0) "assistant" else "user", "Turn $i")
        }
        assertEquals(LiveVoiceStateStore.MAX_HISTORY_TURNS, LiveVoiceStateStore.getHistorySnapshot().size)
        LiveVoiceStateStore.resetSession()
        assertEquals(LiveVoiceState.ENDED, LiveVoiceStateStore.snapshot.value.state)
        assertFalse(LiveVoiceStateStore.snapshot.value.sessionActive)
    }

    @Test
    fun bubbleEdgeSnapClampsToNearestHorizontalEdgeAndSafeVerticalBounds() {
        val leftSnap = LiveVoiceStateStore.snapBubblePosition(
            currentX = 120,
            currentY = -50,
            bubbleSizePx = 120,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            marginPx = 24,
            topSafePx = 100,
            bottomSafePx = 140
        )
        assertEquals(24, leftSnap.first)
        assertEquals(100, leftSnap.second)

        val rightSnap = LiveVoiceStateStore.snapBubblePosition(
            currentX = 820,
            currentY = 2600,
            bubbleSizePx = 120,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            marginPx = 24,
            topSafePx = 100,
            bottomSafePx = 140
        )
        assertEquals(936, rightSnap.first)
        assertEquals(2140, rightSnap.second)
    }
}
