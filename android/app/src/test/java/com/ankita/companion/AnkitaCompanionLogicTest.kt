package com.ankita.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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

    @Test
    fun automationControlStatePauseResumeAndEmergencyStopRequireExplicitReset() {
        AutomationControlState.resetForRevoke()
        assertTrue(AutomationControlState.checkExecutionAllowed("tap").ok)

        AutomationControlState.setPaused(true, nowMs = 1_000L)
        assertTrue(AutomationControlState.isPaused())
        assertFalse(AutomationControlState.isEmergencyStopped())
        val pausedRes = AutomationControlState.checkExecutionAllowed("tap")
        assertFalse(pausedRes.ok)
        assertEquals(AutomationErrorCode.SECURITY_BLOCKED, pausedRes.errorCode)

        AutomationControlState.setPaused(false, nowMs = 2_000L)
        assertTrue(AutomationControlState.checkExecutionAllowed("tap").ok)

        AutomationControlState.triggerEmergencyStop("User emergency stop", nowMs = 3_000L)
        assertTrue(AutomationControlState.isEmergencyStopped())
        assertTrue(AutomationControlState.isExecutionBlocked())
        val stoppedRes = AutomationControlState.checkExecutionAllowed("scroll_down")
        assertFalse(stoppedRes.ok)
        assertEquals(AutomationErrorCode.SECURITY_BLOCKED, stoppedRes.errorCode)

        // Unpausing alone MUST NOT clear Emergency Stop
        AutomationControlState.setPaused(false, nowMs = 4_000L)
        assertTrue(AutomationControlState.isEmergencyStopped())
        assertFalse(AutomationControlState.checkExecutionAllowed("tap").ok)

        // Explicit resume clears Emergency Stop
        AutomationControlState.clearEmergencyStop(nowMs = 5_000L)
        assertFalse(AutomationControlState.isEmergencyStopped())
        assertFalse(AutomationControlState.isPaused())
        assertTrue(AutomationControlState.checkExecutionAllowed("tap").ok)
    }

    @Test
    fun pairingCredentialValidationNormalizationAndMasking() {
        assertEquals(
            "https://ankita.example.com",
            PairingCredentialUtils.normalizeBridgeUrl("  https://ankita.example.com/api/bridge/poll?pairCode=ABC123  ")
        )
        assertEquals("", PairingCredentialUtils.normalizeBridgeUrl("https://"))
        assertTrue(PairingCredentialUtils.isValidBridgeUrl("https://ankita.example.com"))
        assertTrue(PairingCredentialUtils.isValidBridgeUrl("http://127.0.0.1:8765"))
        assertFalse(PairingCredentialUtils.isValidBridgeUrl("https://"))
        assertFalse(PairingCredentialUtils.isValidBridgeUrl("ftp://ankita.example.com"))
        assertFalse(PairingCredentialUtils.isValidBridgeUrl("not-a-url"))

        assertEquals("ankita.example.com", PairingCredentialUtils.extractHost("https://ankita.example.com/api/chat"))
        assertTrue(PairingCredentialUtils.isPreviewRedirectHost("https://ais-dev-abc.asia-southeast1.run.app"))
        assertTrue(PairingCredentialUtils.isPreviewRedirectHost("https://ais-pre-abc.asia-southeast1.run.app"))
        assertFalse(PairingCredentialUtils.isPreviewRedirectHost("https://ankita.example.com"))

        assertEquals("ANK482", PairingCredentialUtils.normalizePairCode("  ank482 "))
        assertTrue(PairingCredentialUtils.isValidPairCode("ANK482"))
        assertFalse(PairingCredentialUtils.isValidPairCode("A1"))
        assertFalse(PairingCredentialUtils.isValidPairCode("BAD-CODE!"))

        assertEquals("••••82", PairingCredentialUtils.maskPairCode("ANK482"))
        assertFalse(PairingCredentialUtils.maskPairCode("ANK482").contains("ANK4"))
        assertEquals("Not paired", PairingCredentialUtils.maskPairCode(""))
        assertEquals("ank_…99ab", PairingCredentialUtils.maskDeviceId("ank_1234567899ab"))
    }

    @Test
    fun credentialMigrationPreservesSettingsAndRemovesPlaintextAfterEncryptedWrite() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com/api/bridge/poll?x=1",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ank742"
            )
        )
        val encrypted = InMemoryKvStore()

        val migrated = PairingCredentialUtils.migrateAndLoad(
            legacyStore = legacy,
            encryptedStore = encrypted,
            deviceIdFactory = { "ank_testdevice01" },
            defaultLabel = "Redmi Pad 2 Pro"
        )

        assertTrue(migrated)
        assertEquals("https://ankita.example.com", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("ANK742", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        assertEquals("ank_testdevice01", encrypted.getString(SecureDeviceStore.KEY_DEVICE_ID))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))

        // Revoke clears both encrypted and legacy stores cleanly
        legacy.putString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE, "LEFTOVER")
        PairingCredentialUtils.revokeAndClear(legacy, encrypted)
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_DEVICE_ID))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun failedEncryptedWriteRetainsLegacyCredentialsSafely() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK999"
            )
        )
        val failingStore = InMemoryKvStore(failWrites = true)

        val migrated = PairingCredentialUtils.migrateAndLoad(legacy, failingStore)
        assertFalse(migrated)
        assertEquals("https://ankita.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("ANK999", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun confirmationCancelAllClearsPendingAndRecordsDeniedHistory() {
        AutomationHistoryManager.clear()
        ActionConfirmationManager.cancelAll("Test cleanup")

        ActionConfirmationManager.enqueue(
            action = "prepare_call",
            title = "Call Mom",
            details = "Confirm call",
            source = "local_bridge",
            onApprove = { Pair(true, "Called") }
        )
        assertEquals(1, ActionConfirmationManager.pending.value.size)

        val cancelled = ActionConfirmationManager.cancelAll("Cancelled by Emergency Stop")
        assertEquals(1, cancelled)
        assertEquals(0, ActionConfirmationManager.pending.value.size)
        assertTrue(AutomationHistoryManager.records.value.any { it.status == AutomationStatus.DENIED })
    }

    @Test
    fun bridgeDiagnosticsDefaultsAreNonSensitive() {
        val diag = BridgeDiagnostics()
        assertEquals("Not configured", diag.baseUrlHost)
        assertEquals(null, diag.lastHttpCode)
        assertEquals(0L, diag.lastSuccessAtMs)
        assertEquals("", diag.lastError)
        assertEquals(0, diag.retryAttempt)
        assertEquals(0, diag.commandsExecuted)
        assertEquals(0, diag.commandsRejected)
    }

    @Test
    fun emergencyStopBlocksAllVoiceListenStandbyAndDeviceActions() {
        AutomationControlState.resetForRevoke()
        AutomationControlState.triggerEmergencyStop("Audit test stop", nowMs = 10_000L)

        assertTrue(AutomationControlState.isEmergencyStopped())
        assertTrue(AutomationControlState.isExecutionBlocked())
        val gatedActions = listOf("voice_start", "listen_command", "wake_standby", "set_flashlight", "set_volume", "lock_screen", "take_screenshot")
        for (action in gatedActions) {
            val res = AutomationControlState.checkExecutionAllowed(action)
            assertFalse("Expected Emergency Stop to block $action", res.ok)
            assertEquals(AutomationErrorCode.SECURITY_BLOCKED, res.errorCode)
        }
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun pauseAllBlocksVoiceStartAndDeviceActionsWithoutTriggeringEmergencyStop() {
        AutomationControlState.resetForRevoke()
        AutomationControlState.setPaused(true, nowMs = 11_000L)

        assertTrue(AutomationControlState.isPaused())
        assertFalse(AutomationControlState.isEmergencyStopped())
        assertFalse(AutomationControlState.checkExecutionAllowed("voice_start").ok)
        assertFalse(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertFalse(AutomationControlState.checkExecutionAllowed("wake_standby").ok)
        assertFalse(AutomationControlState.checkExecutionAllowed("set_flashlight").ok)

        AutomationControlState.setPaused(false, nowMs = 12_000L)
        assertTrue(AutomationControlState.checkExecutionAllowed("voice_start").ok)
    }

    @Test
    fun savePairingSafeRetainsLegacyAndExistingEncryptedValuesOnFailure() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://legacy.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "LEG123"
            )
        )
        val encrypted = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://existing.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "EXS456",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_existing01",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            ),
            failWrites = true
        )

        val failResult = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = encrypted,
            rawBridgeUrl = "https://new.example.com",
            rawPairCode = "NEW789"
        )
        assertFalse(failResult.ok)
        assertTrue(!failResult.errorMessage.isNullOrBlank())
        // Existing encrypted credentials remain intact
        assertEquals("https://existing.example.com", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("EXS456", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        // Legacy plaintext credentials remain intact when encrypted write failed
        assertEquals("https://legacy.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("LEG123", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))

        // Blank inputs must never silently wipe existing valid pairing info
        val workingEncrypted = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://existing.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "EXS456"
            )
        )
        val blankResult = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = workingEncrypted,
            rawBridgeUrl = "https://",
            rawPairCode = "   "
        )
        assertFalse(blankResult.ok)
        assertEquals("https://existing.example.com", workingEncrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("EXS456", workingEncrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun migrationNeverOverwritesExistingEncryptedCredentialsWithStaleLegacyValues() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://stale.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "OLD111"
            )
        )
        val encrypted = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://current.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "NEW222",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_keepid01",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            )
        )

        val migrated = PairingCredentialUtils.migrateAndLoad(legacy, encrypted)
        assertFalse(migrated)
        assertEquals("https://current.example.com", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("NEW222", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun decryptFailurePurgePolicyRetainsCiphertextOnTransientErrorsOnly() {
        assertFalse(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.NONE))
        assertFalse(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.TRANSIENT))
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.MALFORMED))
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.AUTH_FAILED))
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.PERMANENTLY_INVALIDATED))
    }

    @Test
    fun sanitizeErrorMessageRedactsPairCodesTokensAndSecrets() {
        val raw = "ConnectException: https://ankita.example.com/api/bridge/poll?pairCode=ANK742&token=secretTok&api_key=XYZ999&secret=abc"
        val scrubbed = PairingCredentialUtils.sanitizeErrorMessage(raw)
        assertFalse("pairCode leaked in: $scrubbed", scrubbed.contains("ANK742"))
        assertFalse("token leaked in: $scrubbed", scrubbed.contains("secretTok"))
        assertFalse("api_key leaked in: $scrubbed", scrubbed.contains("XYZ999"))
        assertFalse("secret leaked in: $scrubbed", scrubbed.contains("=abc"))
        assertTrue(scrubbed.contains("pairCode=[REDACTED]"))

        val bearerScrubbed = PairingCredentialUtils.sanitizeErrorMessage("Auth failed: Bearer eyJhbGciOiJIUzI1NiJ9.payload")
        assertFalse(bearerScrubbed.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(bearerScrubbed.contains("Bearer [REDACTED]"))

        assertEquals("HTML received instead of JSON", PairingCredentialUtils.sanitizeErrorMessage("Value <!DOCTYPE html> of type java.lang.String"))
        assertEquals("network error", PairingCredentialUtils.sanitizeErrorMessage("   "))
    }

    @Test
    fun revokeClearsStoresWithoutRegeneratingDeviceIdentity() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK742"
            )
        )
        val encrypted = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK742",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_device999",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            )
        )

        PairingCredentialUtils.revokeAndClear(legacy, encrypted)
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_DEVICE_ID))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_DEVICE_LABEL))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals(null, legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))

        val revokedUi = PairingCredentialUtils.emptyRevokedState("Credentials revoked (re-pairing required)")
        assertEquals("", revokedUi.deviceId)
        assertEquals("", revokedUi.deviceLabel)
        assertEquals("", revokedUi.bridgeUrl)
        assertEquals("", revokedUi.pairCode)
    }

    @Test
    fun keystoreAliasPolicyPreservesExistingAliasOnTransientFailure() {
        var generated = false
        var deleted = false
        val lookup = object : KeystoreLookup {
            override fun containsAlias(): Boolean = true
            override fun getExistingKey(): Any? = throw IllegalStateException("Transient IPC failure")
            override fun generateNewKey(): Any {
                generated = true
                return "NEW_KEY"
            }
            override fun deleteAlias() {
                deleted = true
            }
        }

        var threwTransient = false
        try {
            KeystoreAliasPolicy.resolveKey(lookup)
        } catch (_: KeystoreTransientException) {
            threwTransient = true
        }
        assertTrue("Expected KeystoreTransientException", threwTransient)
        assertFalse("Must NEVER overwrite existing alias on transient failure", generated)
        assertFalse("Must NEVER delete existing alias on transient failure", deleted)
    }

    @Test
    fun keystoreAliasPolicyGeneratesOnlyWhenAbsentOrPropagatesPermanentInvalidation() {
        var generated = 0
        val absentLookup = object : KeystoreLookup {
            override fun containsAlias(): Boolean = false
            override fun getExistingKey(): Any? = null
            override fun generateNewKey(): Any {
                generated++
                return "GENERATED_KEY"
            }
            override fun deleteAlias() {}
        }

        var blockedOnAbsent = false
        try {
            KeystoreAliasPolicy.resolveKey(absentLookup, allowRegenerateOnAbsent = false)
        } catch (_: KeystoreTransientException) {
            blockedOnAbsent = true
        }
        assertTrue(blockedOnAbsent)
        assertEquals(0, generated)

        assertEquals("GENERATED_KEY", KeystoreAliasPolicy.resolveKey(absentLookup, allowRegenerateOnAbsent = true))
        assertEquals(1, generated)

        class FakeInvalidatedException : RuntimeException("permanently invalidated")
        val invalidatedLookup = object : KeystoreLookup {
            override fun containsAlias(): Boolean = true
            override fun getExistingKey(): Any? = throw FakeInvalidatedException()
            override fun generateNewKey(): Any {
                generated++
                return "SHOULD_NOT_RUN"
            }
            override fun deleteAlias() {}
        }
        var propagatedInvalidation = false
        try {
            KeystoreAliasPolicy.resolveKey(
                lookup = invalidatedLookup,
                isPermanentInvalidation = { it is FakeInvalidatedException }
            )
        } catch (_: FakeInvalidatedException) {
            propagatedInvalidation = true
        }
        assertTrue(propagatedInvalidation)
        assertEquals(1, generated)
    }

    @Test
    fun failedCommitIsReportedByVerifiedStoreMethods() {
        val store = InMemoryKvStore(
            data = mutableMapOf("k1" to "v1", "k2" to "v2"),
            failPutKeys = setOf("k_fail"),
            failRemoveKeys = setOf("k1"),
            failClear = true
        )
        assertFalse(store.putStringVerified("k_fail", "new"))
        assertEquals(null, store.getString("k_fail"))
        assertFalse(store.removeVerified("k1"))
        assertEquals("v1", store.getString("k1"))
        assertFalse(store.clearVerified())
        assertEquals("v2", store.getString("k2"))
    }

    @Test
    fun failedRevokeDoesNotReportCompleteSuccess() {
        val legacy = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK742"
            ),
            failRemoveKeys = setOf(SecureDeviceStore.KEY_BRIDGE_URL)
        )
        val encrypted = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK742"
            ),
            failClear = true
        )

        val result = PairingCredentialUtils.revokeAndClearVerified(
            legacyStore = legacy,
            encryptedStore = encrypted,
            deleteKeystoreAlias = { false }
        )
        assertFalse(result.ok)
        assertFalse(result.encryptedCleared)
        assertFalse(result.legacyCleared)
        assertFalse(result.keystoreDeleted)
        assertTrue(!result.errorMessage.isNullOrBlank())
    }

    @Test
    fun partialPairingSaveRollsBackUrlAndRetainsLegacyKeys() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://legacy.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "LEG123"
            )
        )
        val encrypted = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://old.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "OLD456",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_keep01",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            ),
            failPutKeys = setOf(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE)
        )

        val res = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = encrypted,
            rawBridgeUrl = "https://new.example.com",
            rawPairCode = "NEW789"
        )
        assertFalse(res.ok)
        // URL write MUST be rolled back to the previous valid value
        assertEquals("https://old.example.com", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("OLD456", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        // Neither legacy plaintext key may be deleted on partial failure
        assertEquals("https://legacy.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("LEG123", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun wakeWordVoiceIntentPolicyBlocksNonStopCommandsWhenBlocked() {
        assertTrue(AutomationControlState.isVoiceIntentAllowedWhenBlocked(VoiceControlIntent.END_SESSION))
        assertTrue(AutomationControlState.isVoiceIntentAllowedWhenBlocked(VoiceControlIntent.STOP_SPEECH))
        assertTrue(AutomationControlState.isVoiceIntentAllowedWhenBlocked(VoiceControlIntent.PAUSE))
        assertFalse(AutomationControlState.isVoiceIntentAllowedWhenBlocked(VoiceControlIntent.RESUME))
        assertFalse(AutomationControlState.isVoiceIntentAllowedWhenBlocked(VoiceControlIntent.NONE))
    }

    @Test
    fun actionConfirmationApproveBlocksDuringPauseAndPreservesPendingItem() {
        AutomationControlState.resetForRevoke()
        ActionConfirmationManager.cancelAll("test reset")
        val executed = AtomicBoolean(false)

        val item = ActionConfirmationManager.enqueue(
            action = "prepare_call",
            title = "Call Tutor",
            details = "Confirm phone call",
            source = "voice_ptt",
            onApprove = {
                executed.set(true)
                Pair(true, "Called")
            }
        )

        AutomationControlState.setPaused(true, nowMs = 20_000L)
        val pausedAttempt = ActionConfirmationManager.approve(item.id)
        assertFalse(pausedAttempt.first)
        assertFalse(executed.get())
        // Pending confirmation must stay intact while paused
        assertEquals(1, ActionConfirmationManager.pending.value.size)

        AutomationControlState.setPaused(false, nowMs = 21_000L)
        val okAttempt = ActionConfirmationManager.approve(item.id)
        assertTrue(okAttempt.first)
        assertTrue(executed.get())
        assertEquals(0, ActionConfirmationManager.pending.value.size)
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun actionConfirmationApproveBlockedByEmergencyStopAndCannotExecute() {
        AutomationControlState.resetForRevoke()
        ActionConfirmationManager.cancelAll("test reset")
        val executed = AtomicBoolean(false)

        val item = ActionConfirmationManager.enqueue(
            action = "lock_screen",
            title = "Lock Tablet",
            details = "Confirm screen lock",
            source = "local_bridge",
            onApprove = {
                executed.set(true)
                Pair(true, "Locked")
            }
        )

        AutomationControlState.triggerEmergencyStop("test stop", nowMs = 30_000L)
        val blocked = ActionConfirmationManager.approve(item.id)
        assertFalse(blocked.first)
        assertFalse(executed.get())
        ActionConfirmationManager.cancelAll("cleanup")
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun emergencyStopRacingWithConfirmationApprovalNeverExecutesAfterStop() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(50) { round ->
                AutomationControlState.resetForRevoke()
                ActionConfirmationManager.cancelAll("race reset")
                val callbackInvoked = AtomicBoolean(false)
                val approveResult = java.util.concurrent.atomic.AtomicReference<Pair<Boolean, String>?>(null)
                val stopOutcome = java.util.concurrent.atomic.AtomicReference<EmergencyStopOutcome?>(null)
                val startGate = CountDownLatch(1)
                val doneGate = CountDownLatch(2)

                val item = ActionConfirmationManager.enqueue(
                    action = "prepare_sms",
                    title = "Send SMS $round",
                    details = "Race check",
                    source = "local_bridge",
                    onApprove = {
                        callbackInvoked.set(true)
                        Pair(true, "sent")
                    }
                )

                pool.execute {
                    startGate.await()
                    approveResult.set(ActionConfirmationManager.approve(item.id))
                    doneGate.countDown()
                }
                pool.execute {
                    startGate.await()
                    stopOutcome.set(AutomationControlState.triggerEmergencyStop("race stop"))
                    ActionConfirmationManager.cancelAll("race stop")
                    doneGate.countDown()
                }
                startGate.countDown()
                assertTrue(doneGate.await(5, TimeUnit.SECONDS))

                val res = approveResult.get()!!
                assertTrue("Emergency Stop must remain active on round $round", AutomationControlState.isEmergencyStopped())
                assertEquals("All in-flight permits must be released on round $round", 0, AutomationControlState.activeExecutions())
                assertEquals("No pending confirmations may remain on round $round", 0, ActionConfirmationManager.pending.value.size)
                assertTrue("Stop outcome must be recorded on round $round", stopOutcome.get() != null)
                if (!res.first) {
                    assertFalse("Callback must NEVER execute when approval was rejected on round $round", callbackInvoked.get())
                } else {
                    assertTrue("Approved result must correspond to an admitted callback on round $round", callbackInvoked.get())
                }
            }
        } finally {
            pool.shutdownNow()
            ActionConfirmationManager.cancelAll("cleanup")
            AutomationControlState.resetForRevoke()
        }
    }

    @Test
    fun concurrentConfirmationUpdatesDoNotLoseEntriesOrThrow() {
        AutomationControlState.resetForRevoke()
        ActionConfirmationManager.cancelAll("concurrency reset")
        val pool = Executors.newFixedThreadPool(4)
        val errors = AtomicInteger(0)
        val executedCount = AtomicInteger(0)
        val latch = CountDownLatch(4)
        val totalPerWorker = 40

        try {
            for (worker in 0 until 4) {
                pool.execute {
                    try {
                        for (i in 0 until totalPerWorker) {
                            val item = ActionConfirmationManager.enqueue(
                                action = "action_${worker}_$i",
                                title = "Item $worker-$i",
                                details = "Concurrency check",
                                source = "test",
                                onApprove = {
                                    executedCount.incrementAndGet()
                                    Pair(true, "ok")
                                }
                            )
                            when (i % 3) {
                                0 -> ActionConfirmationManager.approve(item.id)
                                1 -> ActionConfirmationManager.deny(item.id)
                                else -> Unit
                            }
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, errors.get())
            val remaining = ActionConfirmationManager.pending.value.size
            val cancelled = ActionConfirmationManager.cancelAll("final drain")
            assertEquals(remaining, cancelled)
            assertEquals(0, ActionConfirmationManager.pending.value.size)
            assertTrue(executedCount.get() > 0)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun deviceIdentityIsNotRegeneratedAfterRevokeUntilExplicitRepairing() {
        val legacy = InMemoryKvStore()
        val encrypted = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://ankita.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "ANK742",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_original1",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            )
        )

        val revokeRes = PairingCredentialUtils.revokeAndClearVerified(legacy, encrypted)
        assertTrue(revokeRes.ok)
        assertTrue(PairingCredentialUtils.isRevokedState(legacy, encrypted))

        // Subsequent migrateAndLoad MUST NOT regenerate device_id or device_label
        val migrated = PairingCredentialUtils.migrateAndLoad(
            legacyStore = legacy,
            encryptedStore = encrypted,
            deviceIdFactory = { "ank_should_not_exist" }
        )
        assertFalse(migrated)
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_DEVICE_ID))
        assertEquals(null, encrypted.getString(SecureDeviceStore.KEY_DEVICE_LABEL))

        // Explicit re-pairing clears revoked marker and creates fresh identity
        val repaired = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = encrypted,
            rawBridgeUrl = "https://ankita.example.com",
            rawPairCode = "NEW123",
            deviceIdFactory = { "ank_repaired01" }
        )
        assertTrue(repaired.ok)
        assertFalse(PairingCredentialUtils.isRevokedState(legacy, encrypted))
        assertEquals("ank_repaired01", encrypted.getString(SecureDeviceStore.KEY_DEVICE_ID))
    }

    @Test
    fun sanitizeErrorMessageRedactsUrlEncodedParamsAndBearerTokens() {
        val encoded = "ConnectException: https://ankita.example.com/poll?pairCode%3DANK742%26token%3DsecretTok%26api_key%3DXYZ999"
        val scrubbed = PairingCredentialUtils.sanitizeErrorMessage(encoded)
        assertFalse("URL-encoded pairCode leaked: $scrubbed", scrubbed.contains("ANK742"))
        assertFalse("URL-encoded token leaked: $scrubbed", scrubbed.contains("secretTok"))
        assertFalse("URL-encoded api_key leaked: $scrubbed", scrubbed.contains("XYZ999"))
        assertTrue(scrubbed.contains("pairCode%3D[REDACTED]"))

        val bearerEncoded = PairingCredentialUtils.sanitizeErrorMessage("Authorization: Bearer%20eyJhbGciOiJIUzI1NiJ9.payload")
        assertFalse("URL-encoded Bearer leaked: $bearerEncoded", bearerEncoded.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(bearerEncoded.contains("Bearer [REDACTED]"))
    }

    @Test
    fun automationHistoryManagerConcurrentRecordsPreserveValidTimestamps() {
        AutomationHistoryManager.clear()
        val threads = 8
        val perThread = 10
        val pool = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        val errors = AtomicInteger(0)
        val timePattern = Regex("""^\d{2}:\d{2}:\d{2}$""")

        try {
            for (t in 0 until threads) {
                pool.execute {
                    try {
                        startGate.await()
                        for (i in 0 until perThread) {
                            val rec = AutomationHistoryManager.record(
                                action = "action_${t}_$i",
                                source = "concurrency_test",
                                summary = "Entry $t-$i",
                                status = AutomationStatus.EXECUTED
                            )
                            assertTrue("Invalid timestamp format: ${rec.timeLabel}", timePattern.matches(rec.timeLabel))
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
            assertEquals(0, errors.get())
            val records = AutomationHistoryManager.records.value
            assertEquals(80, records.size)
            for (rec in records) {
                assertTrue("Corrupt stored timestamp: ${rec.timeLabel}", timePattern.matches(rec.timeLabel))
                assertTrue(rec.summary.startsWith("Entry "))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun emergencyStopWinningBeforeApprovalBlocksCallbackDeterministically() {
        AutomationControlState.resetForRevoke()
        ActionConfirmationManager.cancelAll("det reset")
        val callbackInvoked = AtomicBoolean(false)
        val stopCompleted = CountDownLatch(1)
        val approveCompleted = CountDownLatch(1)
        val approveResult = java.util.concurrent.atomic.AtomicReference<Pair<Boolean, String>?>(null)
        val pool = Executors.newFixedThreadPool(2)

        try {
            val item = ActionConfirmationManager.enqueue(
                action = "prepare_call",
                title = "Call Check",
                details = "Deterministic stop-first check",
                source = "local_bridge",
                onApprove = {
                    callbackInvoked.set(true)
                    Pair(true, "called")
                }
            )

            pool.execute {
                val outcome = AutomationControlState.triggerEmergencyStop("stop wins")
                assertEquals(0, outcome.activeExecutionsAtStop)
                stopCompleted.countDown()
            }
            pool.execute {
                stopCompleted.await(5, TimeUnit.SECONDS)
                approveResult.set(ActionConfirmationManager.approve(item.id))
                approveCompleted.countDown()
            }

            assertTrue(approveCompleted.await(5, TimeUnit.SECONDS))
            assertFalse("Emergency Stop won — approval must fail", approveResult.get()!!.first)
            assertFalse("Callback must NEVER run after Emergency Stop won", callbackInvoked.get())
            assertFalse(AutomationControlState.tryBeginExecution("direct_check").allowed)
            assertEquals(0, AutomationControlState.activeExecutions())
        } finally {
            pool.shutdownNow()
            ActionConfirmationManager.cancelAll("cleanup")
            AutomationControlState.resetForRevoke()
        }
    }

    @Test
    fun callbackAlreadyAdmittedBeforeEmergencyStopCompletesWithoutDeadlock() {
        AutomationControlState.resetForRevoke()
        ActionConfirmationManager.cancelAll("mid-flight reset")
        val callbackEntered = CountDownLatch(1)
        val stopFinished = CountDownLatch(1)
        val approveFinished = CountDownLatch(1)
        val approveResult = java.util.concurrent.atomic.AtomicReference<Pair<Boolean, String>?>(null)
        val stopOutcome = java.util.concurrent.atomic.AtomicReference<EmergencyStopOutcome?>(null)
        val cancelledCount = AtomicInteger(-1)
        val pool = Executors.newFixedThreadPool(2)

        try {
            val runningItem = ActionConfirmationManager.enqueue(
                action = "prepare_message",
                title = "In-Flight Draft",
                details = "Starts before stop",
                source = "voice_ptt",
                onApprove = {
                    callbackEntered.countDown()
                    val stopArrived = stopFinished.await(5, TimeUnit.SECONDS)
                    Pair(stopArrived, if (stopArrived) "completed_after_admit" else "timed_out")
                }
            )
            ActionConfirmationManager.enqueue(
                action = "lock_screen",
                title = "Queued Item",
                details = "Must be cancelled by Emergency Stop",
                source = "local_bridge",
                onApprove = { Pair(false, "must_not_run") }
            )

            pool.execute {
                approveResult.set(ActionConfirmationManager.approve(runningItem.id))
                approveFinished.countDown()
            }
            pool.execute {
                assertTrue("Callback did not enter", callbackEntered.await(5, TimeUnit.SECONDS))
                assertEquals(1, AutomationControlState.activeExecutions())
                stopOutcome.set(AutomationControlState.triggerEmergencyStop("mid-flight stop"))
                cancelledCount.set(ActionConfirmationManager.cancelAll("mid-flight stop"))
                stopFinished.countDown()
            }

            assertTrue("Possible deadlock detected!", approveFinished.await(5, TimeUnit.SECONDS))
            assertTrue(approveResult.get()!!.first)
            assertEquals("completed_after_admit", approveResult.get()!!.second)
            assertEquals(1, stopOutcome.get()!!.activeExecutionsAtStop)
            assertEquals(1, cancelledCount.get())
            assertTrue(AutomationControlState.isEmergencyStopped())
            assertEquals(0, AutomationControlState.activeExecutions())
            assertEquals(0, ActionConfirmationManager.pending.value.size)
        } finally {
            pool.shutdownNow()
            ActionConfirmationManager.cancelAll("cleanup")
            AutomationControlState.resetForRevoke()
        }
    }

    @Test
    fun savePairingSafeUrlWriteFailureRetainsPreviousAndLegacyCredentials() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://legacy.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "LEG123"
            )
        )
        val encrypted = InMemoryKvStore(
            data = mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://old.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "OLD456",
                SecureDeviceStore.KEY_DEVICE_ID to "ank_keep02",
                SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
            ),
            failPutKeys = setOf(SecureDeviceStore.KEY_BRIDGE_URL)
        )

        val res = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = encrypted,
            rawBridgeUrl = "https://new.example.com",
            rawPairCode = "NEW789"
        )
        assertFalse(res.ok)
        assertTrue(res.errorMessage!!.contains("retained", ignoreCase = true))
        assertEquals("https://old.example.com", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("OLD456", encrypted.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        assertEquals("https://legacy.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("LEG123", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun savePairingSafeRollbackFailureReportsInconsistentStateHonestly() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://legacy.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "LEG123"
            )
        )
        val urlPutAttempts = AtomicInteger(0)
        val storeData = mutableMapOf(
            SecureDeviceStore.KEY_BRIDGE_URL to "https://old.example.com",
            SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "OLD456",
            SecureDeviceStore.KEY_DEVICE_ID to "ank_keep03",
            SecureDeviceStore.KEY_DEVICE_LABEL to "Redmi Pad 2 Pro"
        )
        val scriptedEncrypted = object : CompanionKeyValueStore {
            override fun getString(key: String): String? = storeData[key]
            override fun putString(key: String, value: String) {
                putStringVerified(key, value)
            }
            override fun putStringVerified(key: String, value: String): Boolean {
                if (key == SecureDeviceStore.KEY_BRIDGE_URL) {
                    val attempt = urlPutAttempts.incrementAndGet()
                    if (attempt == 1) {
                        storeData[key] = value
                        return true
                    }
                    // Fail rollback attempt on URL
                    return false
                }
                if (key == SecureDeviceStore.KEY_BRIDGE_PAIR_CODE) {
                    // Fail pair code write so rollback is triggered
                    return false
                }
                storeData[key] = value
                return true
            }
            override fun remove(key: String) {
                storeData.remove(key)
            }
            override fun clear() {
                storeData.clear()
            }
        }

        val res = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = scriptedEncrypted,
            rawBridgeUrl = "https://new.example.com",
            rawPairCode = "NEW789"
        )
        assertFalse(res.ok)
        assertEquals(2, urlPutAttempts.get())
        assertTrue("Must warn about inconsistent state: ${res.errorMessage}", res.errorMessage!!.contains("inconsistent", ignoreCase = true))
        assertFalse("Must NOT falsely claim retained: ${res.errorMessage}", res.errorMessage!!.contains("retained", ignoreCase = true))
        // Legacy plaintext keys must remain intact
        assertEquals("https://legacy.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("LEG123", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
        // Observed credentials reflect actual store state rather than stale cached values
        assertEquals("https://new.example.com", res.credentials.bridgeUrl)
        assertEquals("OLD456", res.credentials.pairCode)
    }

    @Test
    fun savePairingSafeReadBackVerificationFailureRollsBackAndReportsHonestly() {
        val legacy = InMemoryKvStore(
            mutableMapOf(
                SecureDeviceStore.KEY_BRIDGE_URL to "https://legacy.example.com",
                SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "LEG123"
            )
        )
        val storeData = mutableMapOf(
            SecureDeviceStore.KEY_BRIDGE_URL to "https://old.example.com",
            SecureDeviceStore.KEY_BRIDGE_PAIR_CODE to "OLD456"
        )
        var corruptReadOnce = true
        val flakyReadStore = object : CompanionKeyValueStore {
            override fun getString(key: String): String? {
                if (key == SecureDeviceStore.KEY_BRIDGE_PAIR_CODE && corruptReadOnce && storeData[key] == "NEW789") {
                    corruptReadOnce = false
                    return "CORRUPT"
                }
                return storeData[key]
            }
            override fun putString(key: String, value: String) {
                storeData[key] = value
            }
            override fun putStringVerified(key: String, value: String): Boolean {
                storeData[key] = value
                return true
            }
            override fun remove(key: String) {
                storeData.remove(key)
            }
            override fun clear() {
                storeData.clear()
            }
        }

        val res = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = flakyReadStore,
            rawBridgeUrl = "https://new.example.com",
            rawPairCode = "NEW789"
        )
        assertFalse(res.ok)
        assertTrue(res.errorMessage!!.contains("retained", ignoreCase = true))
        assertEquals("https://old.example.com", storeData[SecureDeviceStore.KEY_BRIDGE_URL])
        assertEquals("OLD456", storeData[SecureDeviceStore.KEY_BRIDGE_PAIR_CODE])
        assertEquals("https://legacy.example.com", legacy.getString(SecureDeviceStore.KEY_BRIDGE_URL))
        assertEquals("LEG123", legacy.getString(SecureDeviceStore.KEY_BRIDGE_PAIR_CODE))
    }

    @Test
    fun savePairingSafeReportsFailureWhenRevokedMarkerCannotBeCleared() {
        val legacy = InMemoryKvStore(
            data = mutableMapOf(SecureDeviceStore.KEY_REVOKED to "true"),
            failRemoveKeys = setOf(SecureDeviceStore.KEY_REVOKED)
        )
        val encrypted = InMemoryKvStore()

        val res = PairingCredentialUtils.savePairingSafe(
            legacyStore = legacy,
            encryptedStore = encrypted,
            rawBridgeUrl = "https://ankita.example.com",
            rawPairCode = "NEW123"
        )
        assertFalse(res.ok)
        assertTrue("Expected revoked marker error, got: ${res.errorMessage}", res.errorMessage!!.contains("revoked", ignoreCase = true))
    }

    @Test
    fun voiceRequestCoordinatorCancelsAsynchronouslyAndFencesStaleTurns() {
        val callerThread = Thread.currentThread().id
        val disconnectThreadId = java.util.concurrent.atomic.AtomicLong(-1L)
        val disconnected = java.util.Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val coordinator = VoiceRequestCoordinator<String>(
                onDisconnect = { res ->
                    disconnectThreadId.set(Thread.currentThread().id)
                    disconnected.add(res)
                    latch.countDown()
                },
                dispatchAsync = { task -> executor.execute(task) }
            )

            val gen1 = coordinator.beginRequest()
            assertTrue(coordinator.register(gen1, "conn-1"))
            assertTrue(coordinator.cancelActive())
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue("Disconnect must not run on caller thread", disconnectThreadId.get() != callerThread)
            assertEquals(listOf("conn-1"), disconnected)

            val gen2 = coordinator.beginRequest()
            assertFalse("Stale generation must be rejected", coordinator.isCurrent(gen1))
            assertFalse("Stale register must fail", coordinator.register(gen1, "stale-conn"))
            assertTrue("New generation must register cleanly", coordinator.register(gen2, "conn-2"))
            assertFalse("Stale clear must not clear active turn", coordinator.clear(gen1, "conn-2"))
            assertTrue("Matching clear must succeed", coordinator.clear(gen2, "conn-2"))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun voiceRequestCoordinatorReplacesOlderResourceAndDisconnectsOnce() {
        val disconnected = java.util.Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val coordinator = VoiceRequestCoordinator<String>(
                onDisconnect = { res ->
                    disconnected.add(res)
                    latch.countDown()
                },
                dispatchAsync = { task -> executor.execute(task) }
            )
            val gen1 = coordinator.beginRequest()
            assertTrue(coordinator.register(gen1, "old-conn"))
            val gen2 = coordinator.beginRequest()
            assertTrue(coordinator.register(gen2, "new-conn"))

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("old-conn"), disconnected)
            assertTrue(coordinator.clear(gen2, "new-conn"))
            assertFalse(coordinator.cancelActive())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun voiceTurnPolicyClassifiesAllRecognitionErrors() {
        assertEquals(VoiceTurnErrorKind.PERMISSION_FATAL, VoiceTurnPolicy.classifyError("anything", fatalPermission = true))
        assertEquals(VoiceTurnErrorKind.PERMISSION_FATAL, VoiceTurnPolicy.classifyError("Microphone permission denied.", false))
        assertEquals(VoiceTurnErrorKind.SILENCE_OR_NO_MATCH, VoiceTurnPolicy.classifyError("No speech heard.", false))
        assertEquals(VoiceTurnErrorKind.SILENCE_OR_NO_MATCH, VoiceTurnPolicy.classifyError("No speech matched.", false))
        assertEquals(VoiceTurnErrorKind.RECOGNIZER_BUSY, VoiceTurnPolicy.classifyError("Speech recognizer is busy.", false))
        assertEquals(VoiceTurnErrorKind.NETWORK_ERROR, VoiceTurnPolicy.classifyError("Speech recognition network unavailable", false))
        assertEquals(VoiceTurnErrorKind.AUDIO_ERROR, VoiceTurnPolicy.classifyError("Audio recording error.", false))
        assertEquals(VoiceTurnErrorKind.UNKNOWN, VoiceTurnPolicy.classifyError("Speech error (code 99).", false))
    }

    @Test
    fun voiceTurnPolicyAppliesExponentialBackoffAndCapsAtMax() {
        val policy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(
                baseRetryMs = 500L,
                maxRetryMs = 3_000L,
                maxConsecutiveSilenceTurns = 10,
                maxConsecutiveErrors = 10,
                idleTimeoutMs = 120_000L
            ),
            initialNowMs = 1_000L
        )

        val d1 = policy.onRecognitionError("No speech heard.", false, nowMs = 2_000L) as VoiceTurnDecision.Retry
        val d2 = policy.onRecognitionError("No speech heard.", false, nowMs = 4_000L) as VoiceTurnDecision.Retry
        val d3 = policy.onRecognitionError("No speech heard.", false, nowMs = 8_000L) as VoiceTurnDecision.Retry
        val d4 = policy.onRecognitionError("No speech heard.", false, nowMs = 12_000L) as VoiceTurnDecision.Retry

        assertEquals(500L, d1.delayMs)
        assertEquals(1_000L, d2.delayMs)
        assertEquals(2_000L, d3.delayMs)
        assertEquals(3_000L, d4.delayMs)
        assertEquals(4, policy.consecutiveSilenceCount())

        policy.recordUserSpeech(nowMs = 15_000L)
        assertEquals(0, policy.consecutiveSilenceCount())
        assertEquals(0, policy.retryAttemptCount())
        assertEquals(0, policy.consecutiveErrorCount())
        val afterSpeech = policy.onRecognitionError("No speech matched.", false, nowMs = 16_000L) as VoiceTurnDecision.Retry
        assertEquals(500L, afterSpeech.delayMs)
    }

    @Test
    fun voiceTurnPolicyAutoSleepsOnConsecutiveSilenceOrErrorsOrIdleTimeout() {
        val silencePolicy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(maxConsecutiveSilenceTurns = 3, idleTimeoutMs = 60_000L),
            initialNowMs = 0L
        )
        assertTrue(silencePolicy.onRecognitionError("No speech heard.", false, 1_000L) is VoiceTurnDecision.Retry)
        assertTrue(silencePolicy.onRecognitionError("No speech heard.", false, 2_000L) is VoiceTurnDecision.Retry)
        val silenceSleep = silencePolicy.onRecognitionError("No speech heard.", false, 3_000L)
        assertTrue(silenceSleep is VoiceTurnDecision.AutoSleep)

        val errPolicy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(maxConsecutiveErrors = 2, idleTimeoutMs = 60_000L),
            initialNowMs = 0L
        )
        assertTrue(errPolicy.onRecognitionError("Network unavailable", false, 1_000L) is VoiceTurnDecision.Retry)
        val errSleep = errPolicy.onRecognitionError("Network unavailable", false, 2_000L)
        assertTrue(errSleep is VoiceTurnDecision.AutoSleep)

        val idlePolicy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(maxConsecutiveSilenceTurns = 10, idleTimeoutMs = 15_000L),
            initialNowMs = 10_000L
        )
        assertFalse(idlePolicy.shouldAutoSleepForIdle(24_999L))
        assertTrue(idlePolicy.shouldAutoSleepForIdle(25_000L))
        assertTrue(idlePolicy.onRecognitionError("No speech heard.", false, 26_000L) is VoiceTurnDecision.AutoSleep)

        val fatal = idlePolicy.onRecognitionError("Microphone permission denied.", true, 26_500L)
        assertTrue(fatal is VoiceTurnDecision.StopFatal)
    }

    @Test
    fun voiceTurnPolicyNormalizesOutOfBoundsConfigAndResetsCleanly() {
        val policy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(
                baseRetryMs = 10L,
                maxRetryMs = 5L,
                maxConsecutiveSilenceTurns = 0,
                maxConsecutiveErrors = 99,
                idleTimeoutMs = 1_000L
            ),
            initialNowMs = 5_000L
        )
        val cfg = policy.getConfig()
        assertEquals(250L, cfg.baseRetryMs)
        assertEquals(250L, cfg.maxRetryMs)
        assertEquals(1, cfg.maxConsecutiveSilenceTurns)
        assertEquals(20, cfg.maxConsecutiveErrors)
        assertEquals(15_000L, cfg.idleTimeoutMs)

        policy.onRecognitionError("Network error", false, nowMs = 6_000L)
        assertEquals(1, policy.consecutiveErrorCount())
        policy.reset(nowMs = 10_000L)
        assertEquals(0, policy.consecutiveErrorCount())
        assertEquals(0L, policy.idleElapsedMs(nowMs = 10_000L))
    }

    @Test
    fun voicePreferencesPersistsLoadsAndClampsInvalidValues() {
        val store = InMemoryKvStore()
        val saved = VoicePreferencesStore.save(
            store,
            VoiceSettings(
                recognitionLanguage = VoiceRecognitionLanguage.HINDI_IN,
                ttsMode = VoiceTtsMode.LOCAL_ONLY,
                voiceName = "Puck_IN-1",
                speechRate = 5.0f,
                pitch = 0.1f,
                bargeInMode = VoiceBargeInMode.BUTTON_ONLY,
                idleTimeoutMs = 999_999L
            )
        )
        assertTrue(saved)

        val loaded = VoicePreferencesStore.load(store)
        assertEquals(VoiceRecognitionLanguage.HINDI_IN, loaded.recognitionLanguage)
        assertEquals(VoiceTtsMode.LOCAL_ONLY, loaded.ttsMode)
        assertEquals("Puck_IN-1", loaded.voiceName)
        assertEquals(VoicePreferencesStore.MAX_SPEECH_RATE, loaded.speechRate, 0.001f)
        assertEquals(VoicePreferencesStore.MIN_PITCH, loaded.pitch, 0.001f)
        assertEquals(VoiceBargeInMode.BUTTON_ONLY, loaded.bargeInMode)
        assertEquals(VoicePreferencesStore.MAX_IDLE_TIMEOUT_MS, loaded.idleTimeoutMs)

        // Corrupt/unsafe raw entries fall back safely
        val corrupt = InMemoryKvStore(
            mutableMapOf(
                VoicePreferencesStore.KEY_RECOGNITION_LANG to "unknown",
                VoicePreferencesStore.KEY_TTS_MODE to "invalid",
                VoicePreferencesStore.KEY_VOICE_NAME to "bad voice!;<script>",
                VoicePreferencesStore.KEY_SPEECH_RATE to "NaN",
                VoicePreferencesStore.KEY_PITCH to "Infinity",
                VoicePreferencesStore.KEY_BARGE_IN_MODE to "bogus",
                VoicePreferencesStore.KEY_IDLE_TIMEOUT_MS to "not-a-number"
            )
        )
        val fallback = VoicePreferencesStore.load(corrupt)
        assertEquals(VoiceRecognitionLanguage.AUTO, fallback.recognitionLanguage)
        assertEquals(VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK, fallback.ttsMode)
        assertEquals(VoicePreferencesStore.DEFAULT_VOICE_NAME, fallback.voiceName)
        assertEquals(VoicePreferencesStore.DEFAULT_SPEECH_RATE, fallback.speechRate, 0.001f)
        assertEquals(VoicePreferencesStore.DEFAULT_PITCH, fallback.pitch, 0.001f)
        assertEquals(VoiceBargeInMode.BUTTON_AND_HEADSET, fallback.bargeInMode)
        assertEquals(VoicePreferencesStore.DEFAULT_IDLE_TIMEOUT_MS, fallback.idleTimeoutMs)
    }

    @Test
    fun voicePreferencesReportsFailedSaveAndResolvesAutoLanguage() {
        val failing = InMemoryKvStore(failPutKeys = setOf(VoicePreferencesStore.KEY_VOICE_NAME))
        assertFalse(VoicePreferencesStore.save(failing, VoiceSettings(voiceName = "Kore")))

        val working = InMemoryKvStore()
        assertTrue(VoicePreferencesStore.save(working, VoiceSettings(recognitionLanguage = VoiceRecognitionLanguage.HINDI_IN)))
        assertTrue(VoicePreferencesStore.reset(working))
        assertEquals(VoiceRecognitionLanguage.AUTO, VoicePreferencesStore.load(working).recognitionLanguage)

        assertEquals("hi-IN", VoicePreferencesStore.resolveEffectiveLanguageTag(VoiceRecognitionLanguage.HINDI_IN, "en-US"))
        assertEquals("en-IN", VoicePreferencesStore.resolveEffectiveLanguageTag(VoiceRecognitionLanguage.ENGLISH_IN, "hi-IN"))
        assertEquals("hi-IN", VoicePreferencesStore.resolveEffectiveLanguageTag(VoiceRecognitionLanguage.AUTO, "hi-IN"))
        assertEquals("en-IN", VoicePreferencesStore.resolveEffectiveLanguageTag(VoiceRecognitionLanguage.AUTO, null))
    }

    @Test
    fun voiceAdmissionBlocksBothPauseAllAndEmergencyStopForTalkAndLiveActions() {
        AutomationControlState.resetForRevoke()
        assertTrue(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertTrue(AutomationControlState.checkExecutionAllowed("voice_start").ok)

        AutomationControlState.setPaused(true, nowMs = 50_000L)
        assertFalse(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertFalse(AutomationControlState.checkExecutionAllowed("voice_start").ok)

        AutomationControlState.setPaused(false, nowMs = 51_000L)
        assertTrue(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertTrue(AutomationControlState.checkExecutionAllowed("voice_start").ok)

        AutomationControlState.triggerEmergencyStop("Stage 2A test", nowMs = 52_000L)
        assertFalse(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertFalse(AutomationControlState.checkExecutionAllowed("voice_start").ok)

        AutomationControlState.clearEmergencyStop(nowMs = 53_000L)
        assertTrue(AutomationControlState.checkExecutionAllowed("listen_command").ok)
        assertTrue(AutomationControlState.checkExecutionAllowed("voice_start").ok)
    }

    @Test
    fun cloudTtsProtocolBuildsValidRequestAndRejectsInvalidResponses() {
        val reqJson = CloudTtsProtocol.buildRequestJson("Hello \"Ankita\"\nनमस्ते", "bad voice!")
        assertTrue(reqJson.contains("\"voiceName\":\"Kore\""))
        assertTrue(reqJson.contains("\\\"Ankita\\\""))
        assertTrue(reqJson.contains("\\nनमस्ते"))

        assertEquals(
            "https://example.com/api/tts",
            CloudTtsProtocol.resolveEndpointUrl("https://example.com/")
        )
        assertNull(CloudTtsProtocol.resolveEndpointUrl("https://"))
        assertNull(CloudTtsProtocol.resolveEndpointUrl("ftp://example.com"))

        val fakeWav = ByteArray(64).apply {
            this[0] = 'R'.code.toByte(); this[1] = 'I'.code.toByte(); this[2] = 'F'.code.toByte(); this[3] = 'F'.code.toByte()
            this[8] = 'W'.code.toByte(); this[9] = 'A'.code.toByte(); this[10] = 'V'.code.toByte(); this[11] = 'E'.code.toByte()
        }
        val b64Wav = java.util.Base64.getEncoder().encodeToString(fakeWav)
        val okJson = """{"audioBase64":"$b64Wav","mimeType":"audio/wav","voice":"Puck"}"""
        val parsed = CloudTtsProtocol.parseHttpResponse(200, "application/json; charset=utf-8", okJson)
        assertTrue(parsed is CloudTtsResult.Audio)
        val audio = parsed as CloudTtsResult.Audio
        assertEquals("audio/wav", audio.mimeType)
        assertEquals("Puck", audio.voice)
        assertEquals(64, audio.bytes.size)
        audio.wipe()
        assertTrue(audio.bytes.all { it == 0.toByte() })

        // Reject redirects
        val redir = CloudTtsProtocol.parseHttpResponse(302, "application/json", "{}") as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.REDIRECT_REJECTED, redir.kind)

        // Reject HTML content type and HTML body
        val htmlCt = CloudTtsProtocol.parseHttpResponse(200, "text/html", "<html>login</html>") as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.HTML_RESPONSE, htmlCt.kind)
        val htmlBody = CloudTtsProtocol.parseHttpResponse(200, "application/json", "<!DOCTYPE html><html></html>") as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.HTML_RESPONSE, htmlBody.kind)

        // Reject non-JSON Content-Type
        val badCt = CloudTtsProtocol.parseHttpResponse(200, "text/plain", okJson) as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.INVALID_CONTENT_TYPE, badCt.kind)

        // Reject spoofed HTML payload inside Base64 claiming to be audio/wav
        val spoofB64 = java.util.Base64.getEncoder().encodeToString("<!DOCTYPE html><html>nope</html>".toByteArray())
        val spoofRes = CloudTtsProtocol.parseHttpResponse(
            200,
            "application/json",
            """{"audioBase64":"$spoofB64","mimeType":"audio/wav"}"""
        ) as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.AUDIO_DECODE_ERROR, spoofRes.kind)
    }

    @Test
    fun cloudTtsFetchEngineHandlesSuccessFallbackHttpErrorAndTimeout() {
        val fakeWav = ByteArray(48).apply {
            this[0] = 'R'.code.toByte(); this[1] = 'I'.code.toByte(); this[2] = 'F'.code.toByte(); this[3] = 'F'.code.toByte()
            this[8] = 'W'.code.toByte(); this[9] = 'A'.code.toByte(); this[10] = 'V'.code.toByte(); this[11] = 'E'.code.toByte()
        }
        val wavB64 = java.util.Base64.getEncoder().encodeToString(fakeWav)

        val okEngine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> CloudTtsHttpResponse(200, "application/json", """{"audioBase64":"$wavB64","mimeType":"audio/wav","voice":"Kore"}""") }
        )
        assertTrue(okEngine.synthesize("Hello", "Kore") { false } is CloudTtsResult.Audio)

        val browserFallbackEngine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> CloudTtsHttpResponse(200, "application/json", """{"fallback":"browser","voice":"Kore"}""") }
        )
        val fb = browserFallbackEngine.synthesize("Hello", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.BROWSER_FALLBACK, fb.kind)

        val http500Engine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> CloudTtsHttpResponse(500, "application/json", """{"error":"Server exploded"}""") }
        )
        val err500 = http500Engine.synthesize("Hello", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.HTTP_ERROR, err500.kind)
        assertEquals(500, err500.httpCode)

        val http429Engine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> CloudTtsHttpResponse(429, "application/json", """{"error":"Quota exceeded"}""") }
        )
        val err429 = http429Engine.synthesize("Hello", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.QUOTA_EXCEEDED, err429.kind)

        val timeoutEngine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> throw java.net.SocketTimeoutException("read timed out") }
        )
        val errTimeout = timeoutEngine.synthesize("Hello", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.TIMEOUT, errTimeout.kind)

        val missingUrlEngine = CloudTtsFetchEngine(
            baseUrlProvider = { "" },
            executePost = { _, _, _ -> error("Should not call network") }
        )
        val errUrl = missingUrlEngine.synthesize("Hello", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.MISSING_BASE_URL, errUrl.kind)
    }

    @Test
    fun cloudTtsFetchEngineWipesAndRejectsOnSafetyBlockAndCancellation() {
        var safetyBlocked = true
        val blockedEngine = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> error("Must not hit network when safety-blocked") },
            isSafetyBlocked = { safetyBlocked }
        )
        val blocked = blockedEngine.synthesize("Hi", "Kore") { false } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.BLOCKED_BY_SAFETY, blocked.kind)

        safetyBlocked = false
        val cancelledBefore = blockedEngine.synthesize("Hi", "Kore") { true } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.CANCELLED, cancelledBefore.kind)

        val cancelledDuring = CloudTtsFetchEngine(
            baseUrlProvider = { "https://ankita.example.com" },
            executePost = { _, _, _ -> CloudTtsHttpResponse(200, "application/json", """{"fallback":"browser"}""") }
        )
        var calls = 0
        val res = cancelledDuring.synthesize("Hi", "Kore") {
            calls++
            calls >= 2
        } as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.CANCELLED, res.kind)

        val bigB64 = "A".repeat(200)
        val tooLarge = CloudTtsProtocol.parseHttpResponse(
            200,
            "application/json",
            """{"audioBase64":"$bigB64","mimeType":"audio/pcm"}""",
            maxAudioBytes = 32
        ) as CloudTtsResult.Fallback
        assertEquals(CloudTtsErrorKind.PAYLOAD_TOO_LARGE, tooLarge.kind)
    }

    @Test
    fun ttsProviderRouterUsesCloudWhenHealthyAndFallsBackToLocalOnErrors() {
        var nowMs = 1_000L
        var cloudCalls = 0
        var nativeCalls = 0
        var nextCloudResult: CloudTtsResult = CloudTtsResult.Audio(ByteArray(44), "audio/wav", "Kore")
        val openGate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = ActionResult(true, AutomationErrorCode.NONE, "Allowed")
            override fun isBlocked() = false
        }
        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult {
                    cloudCalls++
                    return nextCloudResult
                }
                override fun cancelAndClear() {}
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {
                    onStarted()
                    audio.wipe()
                    onFinished(true, null)
                }
                override fun stopAndClear() {}
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean {
                    nativeCalls++
                    onStarted()
                    onFinished(true, null)
                    return true
                }
                override fun stop() {}
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = openGate,
            clockMs = { nowMs },
            quotaCooldownMs = 10_000L
        )

        // 1. Cloud succeeds
        val okRes = router.speakBlocking(TtsSpeakRequest("Hello"))
        assertTrue(okRes.ok)
        assertEquals(TtsBackendUsed.CLOUD, okRes.backendUsed)
        assertEquals(1, cloudCalls)
        assertEquals(0, nativeCalls)

        // 2. HTTP error triggers immediate local fallback
        nextCloudResult = CloudTtsResult.Fallback(CloudTtsErrorKind.HTTP_ERROR, "HTTP 502", 502)
        val httpFb = router.speakBlocking(TtsSpeakRequest("Fallback test"))
        assertTrue(httpFb.ok)
        assertEquals(TtsBackendUsed.NATIVE, httpFb.backendUsed)
        assertEquals(CloudTtsErrorKind.HTTP_ERROR, httpFb.errorKind)
        assertEquals(1, nativeCalls)

        // 3. Browser fallback triggers cooldown so next sentence skips cloud
        nextCloudResult = CloudTtsResult.Fallback(CloudTtsErrorKind.BROWSER_FALLBACK, "browser", 200)
        val browserFb = router.speakBlocking(TtsSpeakRequest("Quota hit"))
        assertEquals(TtsBackendUsed.NATIVE, browserFb.backendUsed)
        assertTrue(router.isCloudInQuotaCooldown(nowMs))
        val cloudCallsBeforeCooldown = cloudCalls
        val cooldownFb = router.speakBlocking(TtsSpeakRequest("Still cooling down"))
        assertEquals(TtsBackendUsed.NATIVE, cooldownFb.backendUsed)
        assertEquals(cloudCallsBeforeCooldown, cloudCalls)

        // 4. After cooldown expires, cloud is tried again
        nowMs += 11_000L
        assertFalse(router.isCloudInQuotaCooldown(nowMs))
        nextCloudResult = CloudTtsResult.Audio(ByteArray(44), "audio/wav", "Kore")
        val recovered = router.speakBlocking(TtsSpeakRequest("Back on cloud"))
        assertEquals(TtsBackendUsed.CLOUD, recovered.backendUsed)

        // 5. LOCAL_ONLY skips cloud completely
        val beforeLocalOnly = cloudCalls
        val localOnlyRes = router.speakBlocking(
            TtsSpeakRequest("Local only", settings = VoiceSettings(ttsMode = VoiceTtsMode.LOCAL_ONLY))
        )
        assertEquals(TtsBackendUsed.NATIVE, localOnlyRes.backendUsed)
        assertEquals(beforeLocalOnly, cloudCalls)
    }

    @Test
    fun ttsProviderRouterBlocksExecutionOnPauseAllAndEmergencyStopAndWipesBuffers() {
        var cloudCancelled = 0
        var playerCleared = 0
        var nativeStopped = 0
        var nativeSpoke = 0
        val audioBuf = ByteArray(16) { 0x5A }

        val gate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = AutomationControlState.checkExecutionAllowed(actionName)
            override fun isBlocked() = AutomationControlState.isExecutionBlocked()
        }

        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult =
                    CloudTtsResult.Audio(audioBuf, "audio/wav", "Kore")
                override fun cancelAndClear() { cloudCancelled++ }
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {
                    onFinished(true, null)
                }
                override fun stopAndClear() { playerCleared++; audioBuf.fill(0) }
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean {
                    nativeSpoke++
                    return true
                }
                override fun stop() { nativeStopped++ }
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = gate
        )

        AutomationControlState.resetForRevoke()
        AutomationControlState.setPaused(true, nowMs = 60_000L)
        val pausedRes = router.speakBlocking(TtsSpeakRequest("Should be blocked"))
        assertFalse(pausedRes.ok)
        assertEquals(TtsBackendUsed.BLOCKED, pausedRes.backendUsed)
        assertEquals(0, nativeSpoke)

        AutomationControlState.triggerEmergencyStop("Stage 2B test", nowMs = 61_000L)
        router.cancelForEmergencyStop()
        val stoppedRes = router.speakBlocking(TtsSpeakRequest("Still blocked"))
        assertEquals(TtsBackendUsed.BLOCKED, stoppedRes.backendUsed)
        assertTrue(cloudCancelled >= 1)
        assertTrue(playerCleared >= 1)
        assertTrue(nativeStopped >= 1)
        assertTrue(audioBuf.all { it == 0.toByte() })

        router.clearForRevoke()
        assertFalse(router.isCloudInQuotaCooldown())
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun ttsProviderRouterClampsSpeechRatePitchAndRejectsStaleTurnCallbacks() {
        var activeTurn = 5L
        var capturedCloudRate = 0f
        var capturedCloudPitch = 0f
        var capturedNativeRate = 0f
        var capturedNativePitch = 0f
        var capturedNativeLang: String? = null
        var speakingEvents = 0
        val staleAudio = ByteArray(16) { 0x33 }

        val openGate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = ActionResult(true, AutomationErrorCode.NONE, "Allowed")
            override fun isBlocked() = false
        }

        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult {
                    // Simulate turn advancing mid-fetch for turn 5.
                    return if (text == "stale-mid-fetch") {
                        activeTurn = 6L
                        CloudTtsResult.Audio(staleAudio, "audio/wav", "Kore")
                    } else {
                        CloudTtsResult.Audio(ByteArray(16), "audio/wav", "Kore")
                    }
                }
                override fun cancelAndClear() {}
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {
                    capturedCloudRate = speechRate
                    capturedCloudPitch = pitch
                    onStarted()
                    onFinished(true, null)
                }
                override fun stopAndClear() {}
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean {
                    capturedNativeLang = preferredLang
                    capturedNativeRate = speechRate
                    capturedNativePitch = pitch
                    return true
                }
                override fun stop() {}
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = openGate,
            currentTurnIdProvider = { activeTurn },
            onSpeakingChanged = { speakingEvents++ }
        )

        // Clamped rate & pitch passed to cloud player
        val cloudRes = router.speakBlocking(
            TtsSpeakRequest(
                text = "Clamped",
                turnId = 5L,
                settings = VoiceSettings(speechRate = 9.0f, pitch = 0.01f)
            )
        )
        assertEquals(TtsBackendUsed.CLOUD, cloudRes.backendUsed)
        assertEquals(VoicePreferencesStore.MAX_SPEECH_RATE, capturedCloudRate, 0.001f)
        assertEquals(VoicePreferencesStore.MIN_PITCH, capturedCloudPitch, 0.001f)

        // Stale turn rejected after cloud fetch and buffer wiped
        val staleRes = router.speakBlocking(TtsSpeakRequest(text = "stale-mid-fetch", turnId = 5L))
        assertFalse(staleRes.ok)
        assertEquals(TtsBackendUsed.CANCELLED, staleRes.backendUsed)
        assertTrue(staleAudio.all { it == 0.toByte() })

        // Earlier turnId rejected before even hitting cloud
        val speakingBefore = speakingEvents
        val olderRes = router.speakBlocking(TtsSpeakRequest(text = "old", turnId = 4L))
        assertEquals(TtsBackendUsed.CANCELLED, olderRes.backendUsed)
        assertEquals(speakingBefore, speakingEvents)

        // Native local-only receives clamped rate/pitch and hi-IN for Devanagari
        val hindiRes = router.speakBlocking(
            TtsSpeakRequest(
                text = "नमस्ते अंकिता",
                turnId = 6L,
                settings = VoiceSettings(
                    ttsMode = VoiceTtsMode.LOCAL_ONLY,
                    speechRate = Float.NaN,
                    pitch = 99f
                )
            )
        )
        assertEquals(TtsBackendUsed.NATIVE, hindiRes.backendUsed)
        assertEquals("hi-IN", capturedNativeLang)
        assertEquals(VoicePreferencesStore.DEFAULT_SPEECH_RATE, capturedNativeRate, 0.001f)
        assertEquals(VoicePreferencesStore.MAX_PITCH, capturedNativePitch, 0.001f)
    }

    @Test
    fun sentenceStreamDispatcherHandlesEnglishHindiDandaAndPartialBoundaries() {
        val chunks = mutableListOf<SentenceChunk>()
        val dispatcher = SentenceStreamDispatcher(
            turnId = 10L,
            isCancelled = { false },
            onSentence = { chunks.add(it) }
        )

        dispatcher.append("Dr. Sharma saw 3.14")
        assertTrue("Must not split mid-sentence or decimal", chunks.isEmpty())
        dispatcher.append(" meters. ")
        assertEquals(1, chunks.size)
        assertEquals("Dr. Sharma saw 3.14 meters.", chunks[0].text)
        assertEquals("en-IN", chunks[0].languageTag)

        dispatcher.append("नमस्ते दोस्त। ")
        assertEquals(2, chunks.size)
        assertEquals("नमस्ते दोस्त।", chunks[1].text)
        assertEquals("hi-IN", chunks[1].languageTag)

        dispatcher.append("दूसरा वाक्य॥")
        assertEquals(3, chunks.size)
        assertEquals("दूसरा वाक्य॥", chunks[2].text)

        dispatcher.append("Final partial line")
        dispatcher.flush()
        assertEquals(4, chunks.size)
        assertEquals("Final partial line", chunks[3].text)
        assertTrue(chunks[3].isFinal)

        // Ensure long replies (> 600 chars) are never silently truncated.
        val longChunks = mutableListOf<SentenceChunk>()
        val longDispatcher = SentenceStreamDispatcher(
            turnId = 11L,
            isCancelled = { false },
            onSentence = { longChunks.add(it) },
            maxChunkChars = 120
        )
        val longText = (1..100).joinToString(" ") { "segment$it" }
        longDispatcher.append(longText)
        longDispatcher.flush()
        val combined = longChunks.joinToString(" ") { it.text }
        assertTrue("Expected full text > 600 chars, got ${combined.length}", combined.length > 600)
        assertTrue(combined.contains("segment1") && combined.contains("segment100"))
    }

    @Test
    fun sentenceStreamDispatcherRejectsCallbacksWhenCancelled() {
        var cancelled = false
        val emitted = mutableListOf<SentenceChunk>()
        val dispatcher = SentenceStreamDispatcher(
            turnId = 20L,
            isCancelled = { cancelled },
            onSentence = { emitted.add(it) }
        )
        dispatcher.append("First sentence. ")
        assertEquals(1, emitted.size)
        cancelled = true
        dispatcher.append("Second sentence. ")
        dispatcher.flush()
        assertEquals("Cancelled dispatcher must emit nothing more", 1, emitted.size)
    }

    @Test
    fun textToSpeechHelperResolvesHindiAndEnglishLocales() {
        assertEquals("hi-IN", TextToSpeechHelper.resolveLocaleTag("Hello", "hi-IN"))
        assertEquals("en-IN", TextToSpeechHelper.resolveLocaleTag("नमस्ते", "en-US"))
        assertEquals("hi-IN", TextToSpeechHelper.resolveLocaleTag("नमस्ते अंकिता", "auto"))
        assertEquals("en-IN", TextToSpeechHelper.resolveLocaleTag("Hello Ankita", null))
    }

    @Test
    fun bargeInCoordinatorEnforcesButtonHeadsetAndEchoGuardPolicies() {
        val coord = SafeBargeInCoordinator(minDebounceMs = 200L, postInterruptDelayMs = 280L)

        // Button always allowed
        val btn = coord.evaluate(BargeInTrigger.USER_BUTTON, VoiceBargeInMode.BUTTON_ONLY, nowMs = 1_000L)
        assertTrue(btn.allowed)
        assertEquals(280L, btn.resumeListenDelayMs)

        // Debounce rapid duplicate
        val dup = coord.evaluate(BargeInTrigger.USER_BUTTON, VoiceBargeInMode.BUTTON_ONLY, nowMs = 1_100L)
        assertFalse(dup.allowed)

        // BUTTON_ONLY rejects headset and partial stop-intent
        assertFalse(coord.evaluate(BargeInTrigger.HEADSET_BUTTON, VoiceBargeInMode.BUTTON_ONLY, nowMs = 2_000L).allowed)
        assertFalse(coord.evaluate(BargeInTrigger.PARTIAL_STOP_INTENT, VoiceBargeInMode.BUTTON_ONLY, nowMs = 2_500L).allowed)

        // BUTTON_AND_HEADSET allows stop intent when echo guard is inactive, blocks when echo guard is active without AEC
        assertTrue(
            coord.evaluate(
                BargeInTrigger.PARTIAL_STOP_INTENT,
                VoiceBargeInMode.BUTTON_AND_HEADSET,
                hardwareAecAvailable = false,
                echoGuardActive = false,
                nowMs = 3_000L
            ).allowed
        )
        assertFalse(
            coord.evaluate(
                BargeInTrigger.PARTIAL_STOP_INTENT,
                VoiceBargeInMode.BUTTON_AND_HEADSET,
                hardwareAecAvailable = false,
                echoGuardActive = true,
                nowMs = 3_500L
            ).allowed
        )

        // HANDS_FREE_AEC without hardware AEC still respects echo guard honestly
        assertFalse(
            coord.evaluate(
                BargeInTrigger.PARTIAL_STOP_INTENT,
                VoiceBargeInMode.HANDS_FREE_AEC,
                hardwareAecAvailable = false,
                echoGuardActive = true,
                nowMs = 4_000L
            ).allowed
        )

        // System audio interruption is always allowed
        assertTrue(coord.evaluate(BargeInTrigger.AUDIO_INTERRUPTION, VoiceBargeInMode.BUTTON_ONLY, nowMs = 4_500L).allowed)
    }

    @Test
    fun continuousVoiceLoopTransitionsListeningThinkingSpeakingListening() {
        val policy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(idleTimeoutMs = 60_000L),
            initialNowMs = 1_000L
        )
        val loop = ContinuousVoiceLoopStateMachine(
            turnPolicy = policy,
            safetyBlockedProvider = { false },
            postTtsListenDelayMs = 950L
        )

        val start = loop.startSession(nowMs = 1_000L)
        assertTrue(start is VoiceLoopAction.ScheduleListen)
        assertEquals(LiveVoiceState.LISTENING, loop.state())

        val think = loop.onUserTranscript("What is Ohm's law?", nowMs = 2_000L)
        assertTrue(think is VoiceLoopAction.EnterState)
        assertEquals(LiveVoiceState.THINKING, loop.state())
        val turnId = loop.currentTurnId()

        // Stale turn rejected before speaking
        assertTrue(loop.onFirstSentenceReady(turnId - 1L, nowMs = 2_500L) is VoiceLoopAction.Ignored)

        val speak = loop.onFirstSentenceReady(turnId, nowMs = 2_600L)
        assertTrue(speak is VoiceLoopAction.EnterState)
        assertEquals(LiveVoiceState.SPEAKING, loop.state())

        // Stale TTS completion rejected
        assertTrue(loop.onTtsCompleted(turnId - 1L, nowMs = 3_000L) is VoiceLoopAction.Ignored)

        // Valid TTS completion loops back to LISTENING after anti-echo delay
        val listenAgain = loop.onTtsCompleted(turnId, nowMs = 4_000L) as VoiceLoopAction.ScheduleListen
        assertEquals(950L, listenAgain.delayMs)
        assertEquals(LiveVoiceState.LISTENING, loop.state())

        // Duplicate completion callback for same turn ignored
        assertTrue(loop.onTtsCompleted(turnId, nowMs = 4_100L) is VoiceLoopAction.Ignored)
    }

    @Test
    fun continuousVoiceLoopAppliesBackoffAndAutoSleepsOnSilenceAndIdle() {
        val policy = VoiceTurnPolicy(
            initialConfig = VoiceTurnPolicyConfig(
                baseRetryMs = 500L,
                maxRetryMs = 2_000L,
                maxConsecutiveSilenceTurns = 3,
                idleTimeoutMs = 15_000L
            ),
            initialNowMs = 0L
        )
        val loop = ContinuousVoiceLoopStateMachine(turnPolicy = policy)
        loop.startSession(nowMs = 0L)

        val r1 = loop.onRecognitionError("No speech heard.", false, nowMs = 1_000L) as VoiceLoopAction.ScheduleListen
        val r2 = loop.onRecognitionError("No speech heard.", false, nowMs = 2_000L) as VoiceLoopAction.ScheduleListen
        val sleep = loop.onRecognitionError("No speech heard.", false, nowMs = 3_000L)
        assertEquals(500L, r1.delayMs)
        assertTrue(r1.detail.isNotBlank())
        assertEquals(1_000L, r2.delayMs)
        assertTrue(r2.detail.isNotBlank())
        assertTrue(sleep is VoiceLoopAction.AutoSleep)
        assertEquals(LiveVoiceState.PAUSED, loop.state())

        // Resume and test idle auto-sleep after TTS completes past idle timeout
        loop.onSetPaused(false, nowMs = 10_000L)
        loop.onUserTranscript("Hello", nowMs = 10_500L)
        val tid = loop.currentTurnId()
        loop.onFirstSentenceReady(tid, nowMs = 11_000L)
        val idleSleep = loop.onTtsCompleted(tid, nowMs = 30_000L)
        assertTrue(idleSleep is VoiceLoopAction.AutoSleep)
        assertEquals(LiveVoiceState.PAUSED, loop.state())

        // Resume and verify fatal permission stops service
        loop.onSetPaused(false, nowMs = 31_000L)
        val fatal = loop.onRecognitionError("Microphone permission denied.", true, nowMs = 32_000L)
        assertTrue(fatal is VoiceLoopAction.StopService)
        assertFalse(loop.isSessionActive())
    }

    @Test
    fun continuousVoiceLoopStopsMicOnPauseAllEmergencyStopAndRevoke() {
        var blocked = false
        val loop = ContinuousVoiceLoopStateMachine(
            turnPolicy = VoiceTurnPolicy(initialNowMs = 0L),
            safetyBlockedProvider = { blocked }
        )
        loop.startSession(nowMs = 0L)

        val paused = loop.onSetPaused(true, nowMs = 1_000L) as VoiceLoopAction.StopAndClear
        // Normal pause stops & wipes active playback via ttsRouter.stop() while preserving Cloud TTS quota cooldown.
        assertFalse(paused.clearBuffers)
        assertEquals(LiveVoiceState.PAUSED, loop.state())

        blocked = true
        val blockedResume = loop.onSetPaused(false, nowMs = 2_000L)
        assertTrue(blockedResume is VoiceLoopAction.StopAndClear)
        assertEquals(LiveVoiceState.PAUSED, loop.state())

        val eStop = loop.onEmergencyStop() as VoiceLoopAction.StopAndClear
        assertTrue(eStop.clearBuffers)
        assertFalse(loop.isSessionActive())

        val revoked = loop.onRevoke() as VoiceLoopAction.StopAndClear
        assertTrue(revoked.clearBuffers)
        assertEquals(LiveVoiceState.ENDED, loop.state())
    }

    @Test
    fun continuousVoiceLoopBargeInAdvancesTurnAndRejectsStaleAiAndTts() {
        val loop = ContinuousVoiceLoopStateMachine(turnPolicy = VoiceTurnPolicy(initialNowMs = 0L))
        loop.startSession(nowMs = 0L)
        loop.onUserTranscript("Explain gravity in detail", nowMs = 500L)
        val oldTurn = loop.currentTurnId()
        loop.onFirstSentenceReady(oldTurn, nowMs = 1_000L)

        val barge = loop.onBargeIn(delayMs = 280L) as VoiceLoopAction.InterruptAndListen
        assertTrue(barge.newTurnId > oldTurn)
        assertEquals(280L, barge.delayMs)
        assertEquals(LiveVoiceState.INTERRUPTED, loop.state())

        // Old AI sentence and old TTS completion MUST be rejected
        assertTrue(loop.onFirstSentenceReady(oldTurn, nowMs = 1_200L) is VoiceLoopAction.Ignored)
        assertTrue(loop.onTtsCompleted(oldTurn, nowMs = 1_300L) is VoiceLoopAction.Ignored)

        // New user turn proceeds normally
        assertTrue(loop.onUserTranscript("Stop, tell me the time", nowMs = 1_600L) is VoiceLoopAction.EnterState)
        assertEquals(LiveVoiceState.THINKING, loop.state())
    }

    @Test
    fun sentenceStreamingDispatchesFirstSentenceEarlyAndKeepsFullResponse() {
        val emitted = mutableListOf<SentenceChunk>()
        val dispatcher = SentenceStreamDispatcher(
            turnId = 77L,
            isCancelled = { false },
            onSentence = { emitted.add(it) }
        )

        dispatcher.append("First sentence is ready right now. ")
        // Sentence 1 MUST dispatch before sentence 2 even arrives!
        assertEquals(1, emitted.size)
        assertEquals("First sentence is ready right now.", emitted[0].text)
        assertEquals(0, emitted[0].index)

        dispatcher.append("दूसरा वाक्य हिंदी में है। ")
        assertEquals(2, emitted.size)
        assertEquals("hi-IN", emitted[1].languageTag)

        val tail = (1..90).joinToString(" ") { "item$it" }
        dispatcher.append(tail)
        dispatcher.flush()
        val full = emitted.joinToString(" ") { it.text }
        assertTrue("Full streamed response must never truncate at 600 chars", full.length > 600)
        assertTrue(full.contains("item1") && full.contains("item90"))
        assertTrue(emitted.last().isFinal)
    }

    @Test
    fun ttsRouterLocalFallbackAfterCloudFailureAndEmergencyStopDuringCloudPlayback() {
        var nativeFallbackCount = 0
        val cloudBuf = ByteArray(32) { 0x42 }
        AutomationControlState.resetForRevoke()

        val gate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = AutomationControlState.checkExecutionAllowed(actionName)
            override fun isBlocked() = AutomationControlState.isExecutionBlocked()
        }

        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult =
                    if (text == "fail-cloud") {
                        CloudTtsResult.Fallback(CloudTtsErrorKind.NETWORK_ERROR, "offline")
                    } else {
                        CloudTtsResult.Audio(cloudBuf, "audio/wav", "Kore")
                    }
                override fun cancelAndClear() { cloudBuf.fill(0) }
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {
                    onStarted()
                    // Emergency Stop triggers mid-playback!
                    AutomationControlState.triggerEmergencyStop("Mid-cloud-playback", nowMs = 70_000L)
                    audio.wipe()
                    onFinished(false, "Stopped by Emergency Stop")
                }
                override fun stopAndClear() { cloudBuf.fill(0) }
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean {
                    nativeFallbackCount++
                    return true
                }
                override fun stop() {}
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = gate
        )

        // 1. Cloud failure falls back to native TTS
        val fb = router.speakBlocking(TtsSpeakRequest("fail-cloud"))
        assertEquals(TtsBackendUsed.NATIVE, fb.backendUsed)
        assertEquals(1, nativeFallbackCount)

        // 2. Emergency Stop during cloud playback aborts, wipes buffer, and NEVER falls back to native
        val eStopRes = router.speakBlocking(TtsSpeakRequest("trigger-estop-mid-play"))
        assertFalse(eStopRes.ok)
        assertEquals(TtsBackendUsed.BLOCKED, eStopRes.backendUsed)
        assertEquals(1, nativeFallbackCount)
        assertTrue(cloudBuf.all { it == 0.toByte() })
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun ttsRouterPauseAllDuringSpeechBlocksSubsequentSentencesAndClearsBuffers() {
        var cloudCleared = false
        val secondBuf = ByteArray(16) { 0x7F }
        AutomationControlState.resetForRevoke()

        val gate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = AutomationControlState.checkExecutionAllowed(actionName)
            override fun isBlocked() = AutomationControlState.isExecutionBlocked()
        }

        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult =
                    CloudTtsResult.Audio(secondBuf, "audio/wav", "Kore")
                override fun cancelAndClear() { cloudCleared = true; secondBuf.fill(0) }
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {
                    onFinished(true, null)
                }
                override fun stopAndClear() { cloudCleared = true; secondBuf.fill(0) }
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean = true
                override fun stop() {}
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = gate
        )

        assertTrue(router.speakBlocking(TtsSpeakRequest("Sentence 1")).ok)
        AutomationControlState.setPaused(true, nowMs = 80_000L)
        router.stop()
        assertTrue(cloudCleared)
        assertTrue(secondBuf.all { it == 0.toByte() })

        val s2 = router.speakBlocking(TtsSpeakRequest("Sentence 2"))
        assertFalse(s2.ok)
        assertEquals(TtsBackendUsed.BLOCKED, s2.backendUsed)
        AutomationControlState.resetForRevoke()
    }

    @Test
    fun revokeFlowClearsVoiceBuffersQuotaCooldownAndSessionState() {
        var nowMs = 1_000L
        var cloudCancelled = 0
        var playerCleared = 0
        var nativeStopped = 0
        val cachedAudio = ByteArray(24) { 0x11 }

        val openGate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String) = ActionResult(true, AutomationErrorCode.NONE, "Allowed")
            override fun isBlocked() = false
        }

        val router = TtsProviderRouter(
            cloudSynthesizer = object : CloudTtsSynthesizer {
                override fun synthesize(text: String, voiceName: String, style: String?, isCancelled: () -> Boolean): CloudTtsResult =
                    CloudTtsResult.Fallback(CloudTtsErrorKind.QUOTA_EXCEEDED, "429", 429)
                override fun cancelAndClear() { cloudCancelled++; cachedAudio.fill(0) }
            },
            cloudPlayer = object : CloudAudioPlayer {
                override fun play(audio: CloudTtsResult.Audio, speechRate: Float, pitch: Float, isCancelled: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit) {}
                override fun stopAndClear() { playerCleared++; cachedAudio.fill(0) }
            },
            nativeSpeaker = object : NativeTtsSpeaker {
                override fun speak(text: String, preferredLang: String?, speechRate: Float, pitch: Float, flushQueue: Boolean, isStale: () -> Boolean, onStarted: () -> Unit, onFinished: (Boolean, String?) -> Unit): Boolean = true
                override fun stop() { nativeStopped++ }
                override fun isHindiVoiceAvailable() = true
            },
            safetyGate = openGate,
            clockMs = { nowMs },
            quotaCooldownMs = 30_000L
        )

        // Trigger quota cooldown and populate session state
        router.speakBlocking(TtsSpeakRequest("Quota hit"))
        assertTrue(router.isCloudInQuotaCooldown(nowMs))
        LiveVoiceStateStore.appendHistory("user", "Secret question")
        VoiceSessionManager.recordTranscript("Secret question")
        VoiceSessionManager.recordReply("Secret reply")

        // Execute revoke cleanup
        router.clearForRevoke()
        LiveVoiceStateStore.clearHistory()
        LiveVoiceStateStore.resetSession()
        VoiceSessionManager.clearForRevoke()

        assertTrue(cloudCancelled >= 1)
        assertTrue(playerCleared >= 1)
        assertTrue(nativeStopped >= 1)
        assertTrue(cachedAudio.all { it == 0.toByte() })
        assertFalse(router.isCloudInQuotaCooldown(nowMs))
        assertEquals(0, LiveVoiceStateStore.getHistorySnapshot().size)
        assertEquals("", VoiceSessionManager.lastTranscript.value)
        assertEquals("", VoiceSessionManager.lastReply.value)
        assertEquals(VoiceSessionState.IDLE, VoiceSessionManager.state.value)
    }

    @Test
    fun voiceDashboardHelperNormalizesSettingsAndFormatsLabels() {
        val raw = VoiceSettings(
            recognitionLanguage = VoiceRecognitionLanguage.HINDI_IN,
            ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK,
            voiceName = "invalid voice!?",
            speechRate = 2.9f,
            pitch = 0.2f,
            bargeInMode = VoiceBargeInMode.HANDS_FREE_AEC,
            idleTimeoutMs = 5_000L
        )
        val normalized = VoiceDashboardHelper.validateAndNormalize(raw)
        assertEquals(VoiceRecognitionLanguage.HINDI_IN, normalized.recognitionLanguage)
        assertEquals(VoicePreferencesStore.DEFAULT_VOICE_NAME, normalized.voiceName)
        assertEquals(VoicePreferencesStore.MAX_SPEECH_RATE, normalized.speechRate, 0.001f)
        assertEquals(VoicePreferencesStore.MIN_PITCH, normalized.pitch, 0.001f)
        assertEquals(VoiceBargeInMode.HANDS_FREE_AEC, normalized.bargeInMode)
        assertEquals(VoicePreferencesStore.MIN_IDLE_TIMEOUT_MS, normalized.idleTimeoutMs)

        assertEquals("15s", VoiceDashboardHelper.formatIdleTimeoutLabel(15_000L))
        assertEquals("1 min", VoiceDashboardHelper.formatIdleTimeoutLabel(60_000L))
        assertEquals("5 min", VoiceDashboardHelper.formatIdleTimeoutLabel(300_000L))
        assertEquals("1.0x", VoiceDashboardHelper.formatMultiplierLabel(1.0f))
        assertEquals("1.25x", VoiceDashboardHelper.formatMultiplierLabel(1.25f))
    }

    @Test
    fun voiceDashboardHelperReportsHonestStatusAndQuotaCooldown() {
        val openGate = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        val settings = VoiceSettings(
            recognitionLanguage = VoiceRecognitionLanguage.AUTO,
            ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK,
            idleTimeoutMs = 60_000L
        )
        val diagCooldown = VoiceRuntimeDiagnostics(
            currentTtsProvider = "On-Device TTS",
            hindiVoiceStatus = "Available (hi-IN)",
            autoSleeping = false,
            fallbackReason = "Cloud TTS quota exceeded",
            inQuotaCooldown = true
        )

        for (st in listOf(
            LiveVoiceState.IDLE,
            LiveVoiceState.LISTENING,
            LiveVoiceState.THINKING,
            LiveVoiceState.SPEAKING,
            LiveVoiceState.MUTED,
            LiveVoiceState.PAUSED,
            LiveVoiceState.INTERRUPTED,
            LiveVoiceState.RECONNECTING,
            LiveVoiceState.ENDED,
            LiveVoiceState.ERROR
        )) {
            val summary = VoiceDashboardHelper.buildStatusSummary(
                liveVoice = LiveVoiceSnapshot(state = st, sessionActive = LiveVoiceStateStore.isActiveState(st)),
                settings = settings,
                diagnostics = diagCooldown,
                micGranted = false,
                wakeRunning = false,
                controlState = openGate
            )
            assertEquals(st.name, summary.stateLabel)
            assertEquals("Local Fallback (Quota Cooldown)", summary.ttsProviderLabel)
            assertEquals("Available (hi-IN)", summary.hindiVoiceLabel)
            assertEquals("Permission Required", summary.micPermissionLabel)
            assertEquals("Cloud TTS quota exceeded", summary.fallbackDetail)
            assertEquals("READY", summary.controlGateLabel)
        }
    }

    @Test
    fun voiceDashboardHelperEnforcesEmergencyStopAndPauseAllControls() {
        val activeVoice = LiveVoiceSnapshot(state = LiveVoiceState.LISTENING, sessionActive = true)
        val settings = VoiceSettings()
        val diag = VoiceRuntimeDiagnostics(currentTtsProvider = "Cloud TTS")

        val normal = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        assertTrue(VoiceDashboardHelper.canStartListening(normal))
        assertTrue(VoiceDashboardHelper.canUnmuteOrResume(normal))

        val paused = AutomationControlSnapshot(paused = true, emergencyStopped = false)
        assertFalse(VoiceDashboardHelper.canStartListening(paused))
        assertFalse(VoiceDashboardHelper.canUnmuteOrResume(paused))
        assertEquals(
            "PAUSED ALL",
            VoiceDashboardHelper.buildStatusSummary(activeVoice, settings, diag, true, true, paused).controlGateLabel
        )

        val emergency = AutomationControlSnapshot(paused = true, emergencyStopped = true)
        assertFalse(VoiceDashboardHelper.canStartListening(emergency))
        assertFalse(VoiceDashboardHelper.canUnmuteOrResume(emergency))
        val eSummary = VoiceDashboardHelper.buildStatusSummary(activeVoice, settings, diag, true, true, emergency)
        assertEquals("EMERGENCY STOP", eSummary.controlGateLabel)
        assertEquals("Blocked (Emergency Stop)", eSummary.ttsProviderLabel)
        assertEquals("Blocked by Emergency Stop", eSummary.sessionStatusLabel)
    }

    @Test
    fun voicePreferencesPersistsAllStage2DSettingsEndToEnd() {
        val store = InMemoryKvStore()
        val chosen = VoiceDashboardHelper.validateAndNormalize(
            VoiceSettings(
                recognitionLanguage = VoiceRecognitionLanguage.ENGLISH_IN,
                ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK,
                voiceName = "Aoede",
                speechRate = 1.25f,
                pitch = 0.95f,
                bargeInMode = VoiceBargeInMode.BUTTON_AND_HEADSET,
                idleTimeoutMs = 120_000L
            )
        )
        assertTrue(VoicePreferencesStore.save(store, chosen))
        val reloaded = VoicePreferencesStore.load(store)
        assertEquals(chosen, reloaded)

        assertTrue(VoicePreferencesStore.reset(store))
        assertEquals(VoiceSettings(), VoicePreferencesStore.load(store))
    }

    @Test
    fun clearVoiceHistoryClearsConversationAndTranscriptWithoutBlockingRevoke() {
        LiveVoiceStateStore.appendHistory("user", "What is photosynthesis?")
        LiveVoiceStateStore.appendHistory("assistant", "It is how plants convert light into energy.")
        VoiceSessionManager.recordTranscript("What is photosynthesis?")
        VoiceSessionManager.recordReply("It is how plants convert light into energy.")
        assertTrue(LiveVoiceStateStore.getHistorySnapshot().isNotEmpty())

        // Exercise the exact production clearing helper used by WakeWordService.clearVoiceHistory()
        VoiceDashboardHelper.clearInMemoryVoiceHistory()

        assertEquals(0, LiveVoiceStateStore.getHistorySnapshot().size)
        assertEquals(0, LiveVoiceStateStore.snapshot.value.historyCount)
        assertEquals("", LiveVoiceStateStore.snapshot.value.lastUserText)
        assertEquals("", LiveVoiceStateStore.snapshot.value.lastAssistantText)
        assertEquals("", VoiceSessionManager.lastTranscript.value)
        assertEquals("", VoiceSessionManager.lastReply.value)

        // Revoke remains cleanly functional afterward
        VoiceSessionManager.clearForRevoke()
        assertEquals(VoiceSessionState.IDLE, VoiceSessionManager.state.value)
    }

    @Test
    fun voiceDashboardHelperTreatsLocalOnlyAndAutoSleepCorrectly() {
        val summary = VoiceDashboardHelper.buildStatusSummary(
            liveVoice = LiveVoiceSnapshot(state = LiveVoiceState.PAUSED, sessionActive = true, paused = true),
            settings = VoiceSettings(ttsMode = VoiceTtsMode.LOCAL_ONLY, idleTimeoutMs = 30_000L),
            diagnostics = VoiceRuntimeDiagnostics(
                currentTtsProvider = "On-Device TTS",
                hindiVoiceStatus = "Missing pack (fallback en-IN)",
                autoSleeping = true,
                fallbackReason = null,
                inQuotaCooldown = false
            ),
            micGranted = true,
            wakeRunning = true,
            controlState = AutomationControlSnapshot()
        )
        assertEquals("On-Device Only (On-Device TTS)", summary.ttsProviderLabel)
        assertEquals("Auto-Sleeping", summary.sessionStatusLabel)
        assertEquals("Auto-Sleeping (Tap Resume)", summary.autoSleepLabel)
        assertEquals("Missing pack (fallback en-IN)", summary.hindiVoiceLabel)
    }

    @Test
    fun pcmExecutorRejectionWipesAudioAndCompletesExactlyOnce() {
        val executor = Executors.newSingleThreadExecutor()
        executor.shutdownNow()
        val audioBytes = byteArrayOf(12, 34, 56, 78, -5, 99)
        val callbackCount = AtomicInteger(0)
        val finishedOk = AtomicBoolean(true)
        val finishedErr = AtomicReference<String?>(null)
        val cleanupRan = AtomicBoolean(false)
        val doneLatch = CountDownLatch(1)

        val tracker = CloudPlaybackCompletionTracker { ok, err ->
            callbackCount.incrementAndGet()
            finishedOk.set(ok)
            finishedErr.set(err)
            doneLatch.countDown()
        }

        val accepted = submitPcmPlaybackTask(
            executor = executor,
            audioBytes = audioBytes,
            tracker = tracker,
            onRejectedCleanup = { cleanupRan.set(true) }
        ) {
            throw AssertionError("Task must not run on a shut-down executor")
        }

        assertFalse(accepted)
        assertTrue(doneLatch.await(1, TimeUnit.SECONDS))
        assertTrue(cleanupRan.get())
        assertTrue(audioBytes.all { it == 0.toByte() })
        assertEquals(1, callbackCount.get())
        assertFalse(finishedOk.get())
        assertTrue(finishedErr.get().orEmpty().contains("shutting down", ignoreCase = true))

        // Calling completion again must be a no-op (exactly-once guarantee).
        tracker.completeOnce(true, null)
        assertEquals(1, callbackCount.get())
    }

    @Test
    fun cloudPlaybackCancelReleasesCallbackOnceAndIsReentrantSafe() {
        val coordinator = CloudPlaybackCancelCoordinator()
        val callbackCount = AtomicInteger(0)
        val lastOk = AtomicBoolean(true)
        val lastErr = AtomicReference<String?>(null)
        val doneLatch = CountDownLatch(1)

        val epoch = coordinator.beginEpoch()
        val tracker = CloudPlaybackCompletionTracker { ok, err ->
            callbackCount.incrementAndGet()
            lastOk.set(ok)
            lastErr.set(err)
            // Re-entrant cancel inside callback must neither deadlock nor double-fire.
            coordinator.cancelActive("Re-entrant cancel")
            doneLatch.countDown()
        }
        assertTrue(coordinator.register(epoch, tracker))

        coordinator.cancelActive("Cloud TTS playback cancelled")

        assertTrue(doneLatch.await(1, TimeUnit.SECONDS))
        assertEquals(1, callbackCount.get())
        assertFalse(lastOk.get())
        assertEquals("Cloud TTS playback cancelled", lastErr.get())

        // Subsequent completion or cancel calls must not invoke the callback again.
        tracker.completeOnce(true, null)
        coordinator.cancelActive("Second cancel")
        assertEquals(1, callbackCount.get())
    }

    @Test
    fun orderlyExecutorShutdownRunsQueuedDisconnectTaskWithoutDropping() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-cancel-orderly").apply { isDaemon = true }
        }
        val disconnectExecuted = AtomicBoolean(false)
        val gate = CountDownLatch(1)
        executor.execute {
            gate.await(200, TimeUnit.MILLISECONDS)
        }
        executor.execute {
            disconnectExecuted.set(true)
        }
        gate.countDown()

        val terminated = shutdownExecutorOrderly(executor, awaitTimeoutMs = 500L, allowAwait = true)
        assertTrue(terminated)
        assertTrue(disconnectExecuted.get())
        assertTrue(executor.isTerminated)

        // Non-blocking main-thread mode must still let queued disconnect execute.
        val mainModeExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-cancel-main-mode").apply { isDaemon = true }
        }
        val asyncDone = CountDownLatch(1)
        mainModeExecutor.execute {
            Thread.sleep(30)
            asyncDone.countDown()
        }
        shutdownExecutorOrderly(mainModeExecutor, awaitTimeoutMs = 500L, allowAwait = false)
        assertTrue(asyncDone.await(1, TimeUnit.SECONDS))
        assertTrue(mainModeExecutor.isShutdown)
    }

    @Test
    fun pausePreservesCloudQuotaCooldownWhileEmergencyStopAndRevokeClearIt() {
        val nowMs = AtomicLong(1_000L)
        val cloudCalls = AtomicInteger(0)
        val nativeCalls = AtomicInteger(0)
        val cloudResult: CloudTtsResult = CloudTtsResult.Fallback(
            kind = CloudTtsErrorKind.QUOTA_EXCEEDED,
            reason = "Daily cloud quota exceeded"
        )
        val synth = object : CloudTtsSynthesizer {
            override fun synthesize(
                text: String,
                voiceName: String,
                style: String?,
                isCancelled: () -> Boolean
            ): CloudTtsResult {
                cloudCalls.incrementAndGet()
                return cloudResult
            }

            override fun cancelAndClear() = Unit
        }
        val player = object : CloudAudioPlayer {
            override fun play(
                audio: CloudTtsResult.Audio,
                speechRate: Float,
                pitch: Float,
                isCancelled: () -> Boolean,
                onStarted: () -> Unit,
                onFinished: (Boolean, String?) -> Unit
            ) = onFinished(true, null)

            override fun stopAndClear() = Unit
        }
        val native = object : NativeTtsSpeaker {
            override fun speak(
                text: String,
                preferredLang: String?,
                speechRate: Float,
                pitch: Float,
                flushQueue: Boolean,
                isStale: () -> Boolean,
                onStarted: () -> Unit,
                onFinished: (Boolean, String?) -> Unit
            ): Boolean {
                nativeCalls.incrementAndGet()
                onFinished(true, null)
                return true
            }

            override fun stop() = Unit
            override fun isHindiVoiceAvailable(): Boolean = true
        }
        val gate = object : TtsSafetyGate {
            override fun checkAllowed(actionName: String): ActionResult = ActionResult(ok = true, message = "ok")
            override fun isBlocked(): Boolean = false
        }
        val router = TtsProviderRouter(
            cloudSynthesizer = synth,
            cloudPlayer = player,
            nativeSpeaker = native,
            safetyGate = gate,
            clockMs = { nowMs.get() },
            quotaCooldownMs = 30_000L
        )
        val loop = ContinuousVoiceLoopStateMachine(turnPolicy = VoiceTurnPolicy(initialNowMs = nowMs.get()))
        loop.startSession(nowMs.get())

        // Trigger quota cooldown.
        val first = router.speakBlocking(TtsSpeakRequest(text = "Hello", settings = VoiceSettings(ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK)))
        assertEquals(TtsBackendUsed.NATIVE, first.backendUsed)
        assertTrue(router.isCloudInQuotaCooldown())
        assertEquals(1, cloudCalls.get())

        // Normal Pause preserves cooldown.
        val pauseAction = loop.onSetPaused(true, nowMs.get()) as VoiceLoopAction.StopAndClear
        assertFalse(pauseAction.clearBuffers)
        router.stop()
        assertTrue(router.isCloudInQuotaCooldown())

        // Resume also preserves cooldown so cloud is not re-hit immediately.
        loop.onSetPaused(false, nowMs.addAndGet(2_000L))
        assertTrue(router.isCloudInQuotaCooldown())
        val second = router.speakBlocking(TtsSpeakRequest(text = "Again", settings = VoiceSettings(ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK)))
        assertEquals(TtsBackendUsed.NATIVE, second.backendUsed)
        assertEquals(1, cloudCalls.get())
        assertEquals(2, nativeCalls.get())

        // Emergency Stop clears cooldown.
        val eStop = loop.onEmergencyStop() as VoiceLoopAction.StopAndClear
        assertTrue(eStop.clearBuffers)
        router.cancelForEmergencyStop()
        assertFalse(router.isCloudInQuotaCooldown())

        // Re-enter cooldown and verify Revoke clears it.
        loop.startSession(nowMs.addAndGet(1_000L))
        router.speakBlocking(TtsSpeakRequest(text = "Retry", settings = VoiceSettings(ttsMode = VoiceTtsMode.CLOUD_WITH_LOCAL_FALLBACK)))
        assertTrue(router.isCloudInQuotaCooldown())
        val revoked = loop.onRevoke() as VoiceLoopAction.StopAndClear
        assertTrue(revoked.clearBuffers)
        router.clearForRevoke()
        assertFalse(router.isCloudInQuotaCooldown())
    }

    @Test
    fun stopListeningThenStartListeningResumesLiveSessionWithoutDuplicateLoop() {
        var blocked = false
        val loop = ContinuousVoiceLoopStateMachine(
            turnPolicy = VoiceTurnPolicy(initialNowMs = 0L),
            safetyBlockedProvider = { blocked }
        )
        loop.startSession(nowMs = 0L)

        // Stop Listening pauses without scheduling another listen loop.
        val stopAction = loop.onSetPaused(true, nowMs = 500L)
        assertTrue(stopAction is VoiceLoopAction.StopAndClear)
        assertFalse((stopAction as VoiceLoopAction.StopAndClear).clearBuffers)
        assertEquals(LiveVoiceState.PAUSED, loop.state())

        // Start Listening resumes the existing live session without scheduling a duplicate loop.
        val resumeTransition = loop.resolveStartListeningAction(wasPaused = true, nowMs = 1_000L)
        assertTrue(resumeTransition.allowSingleCommand)
        assertTrue(resumeTransition.resumedLiveSession)
        assertFalse(resumeTransition.nextPaused)
        assertTrue(resumeTransition.shouldRequestAudioFocus)
        assertFalse(resumeTransition.shouldScheduleFollowUpListen)
        assertEquals(LiveVoiceState.LISTENING, loop.state())

        // After the response completes, continuous listening resumes normally.
        loop.onUserTranscript("What is water?", nowMs = 1_500L)
        val turnId = loop.currentTurnId()
        loop.onFirstSentenceReady(turnId, nowMs = 2_000L)
        val afterReply = loop.onTtsCompleted(turnId, nowMs = 4_000L)
        assertTrue(afterReply is VoiceLoopAction.ScheduleListen)

        // Starting while already actively listening does not mark resumed or duplicate-schedule.
        val activeTransition = loop.resolveStartListeningAction(wasPaused = false, nowMs = 4_500L)
        assertTrue(activeTransition.allowSingleCommand)
        assertFalse(activeTransition.resumedLiveSession)
        assertFalse(activeTransition.shouldScheduleFollowUpListen)

        // Muted session unpauses paused flag without allowing mic capture.
        loop.onSetPaused(true, nowMs = 5_000L)
        loop.onSetMuted(true, nowMs = 5_100L)
        val mutedTransition = loop.resolveStartListeningAction(wasPaused = true, nowMs = 5_200L)
        assertFalse(mutedTransition.allowSingleCommand)
        assertTrue(mutedTransition.resumedLiveSession)
        assertFalse(mutedTransition.nextPaused)
        assertEquals(LiveVoiceState.MUTED, loop.state())

        // Safety block always overrides Start Listening.
        loop.onSetMuted(false, nowMs = 5_300L)
        loop.onSetPaused(true, nowMs = 5_400L)
        blocked = true
        val blockedTransition = loop.resolveStartListeningAction(wasPaused = true, nowMs = 5_500L)
        assertFalse(blockedTransition.allowSingleCommand)
        assertTrue(blockedTransition.nextPaused)
        assertTrue(blockedTransition.fallbackAction is VoiceLoopAction.StopAndClear)
        assertEquals(LiveVoiceState.PAUSED, loop.state())
    }

    @Test
    fun voicePreferencesBatchStoreWritesAllSettingsAtomicallyAndVerifiesReadback() {
        val batchStore = BatchInMemoryKvStore()
        val desired = VoiceSettings(
            recognitionLanguage = VoiceRecognitionLanguage.HINDI_IN,
            ttsMode = VoiceTtsMode.LOCAL_ONLY,
            voiceName = "Aoede",
            speechRate = 1.15f,
            pitch = 0.95f,
            bargeInMode = VoiceBargeInMode.BUTTON_ONLY,
            idleTimeoutMs = 45_000L
        )
        assertTrue(VoicePreferencesStore.save(batchStore, desired))
        assertEquals(1, batchStore.batchWriteCalls)
        assertEquals(0, batchStore.singleWriteCalls)
        assertEquals(7, batchStore.lastBatchSize)
        assertEquals(desired, VoicePreferencesStore.load(batchStore))

        // Failed commit returns false safely.
        val failingCommitStore = BatchInMemoryKvStore(failBatchCommit = true)
        assertFalse(VoicePreferencesStore.save(failingCommitStore, desired))
        assertEquals(1, failingCommitStore.batchWriteCalls)

        // Read-back mismatch returns false safely even if commit reports true.
        val mismatchStore = BatchInMemoryKvStore(corruptReadbackKey = VoicePreferencesStore.KEY_VOICE_NAME)
        assertFalse(VoicePreferencesStore.save(mismatchStore, desired))
        assertEquals(1, mismatchStore.batchWriteCalls)
    }

    @Test
    fun continuousVoiceLoopFormatsRetryReasonForAllRetryableErrorKinds() {
        val cases = listOf(
            "No speech detected" to "No speech heard — retrying...",
            "Speech recognizer busy" to "Speech recognizer busy — retrying...",
            "Network timeout occurred" to "Network issue — retrying...",
            "Audio recording error" to "Microphone busy — retrying...",
            "Unexpected glitch" to "Listening again..."
        )
        for ((errorMessage, expectedDetail) in cases) {
            val loop = ContinuousVoiceLoopStateMachine(turnPolicy = VoiceTurnPolicy(initialNowMs = 0L))
            loop.startSession(nowMs = 0L)
            val action = loop.onRecognitionError(errorMessage, fatalPermission = false, nowMs = 500L)
            assertTrue("Expected retry for '$errorMessage'", action is VoiceLoopAction.ScheduleListen)
            assertEquals(expectedDetail, (action as VoiceLoopAction.ScheduleListen).detail)
        }
    }


    /*
     * Behaviors requiring Android instrumented tests (androidTest on emulator/device):
     * 1. AndroidKeyStore AES-256-GCM key generation, encrypt/decrypt round-trip, and IV uniqueness.
     * 2. Real KeyStore alias preservation when getKey() throws a transient KeyStoreException.
     * 3. KeyPermanentlyInvalidatedException handling & invalidation status persistence across load().
     * 4. AEADBadTagException tampering detection and synchronous commit() removal on disk.
     * 5. SharedPreferences synchronous commit() durability across immediate process kill.
     * 6. WakeWordService START_NOT_STICKY, notification/intent blocking, and voice command blocking under Emergency Stop.
     * 7. AndroidActionManager real Intent blocking (Maps, Share, Call, SMS, Lock) under Pause All / Emergency Stop.
     * 8. Activity rotation preserving BridgeClientHolder without duplicate HTTP poll loops.
     */

    private class InMemoryKvStore(
        private val data: MutableMap<String, String> = mutableMapOf(),
        private val failWrites: Boolean = false,
        private val failPutKeys: Set<String> = emptySet(),
        private val failRemoveKeys: Set<String> = emptySet(),
        private val failClear: Boolean = false
    ) : CompanionKeyValueStore {
        override fun getString(key: String): String? = data[key]
        override fun putString(key: String, value: String) {
            if (!failWrites && key !in failPutKeys) data[key] = value
        }
        override fun putStringVerified(key: String, value: String): Boolean {
            if (failWrites || key in failPutKeys) return false
            data[key] = value
            return data[key] == value
        }
        override fun remove(key: String) {
            if (key !in failRemoveKeys) data.remove(key)
        }
        override fun removeVerified(key: String): Boolean {
            if (key in failRemoveKeys) return false
            data.remove(key)
            return key !in data
        }
        override fun clear() {
            if (!failClear) data.clear()
        }
        override fun clearVerified(): Boolean {
            if (failClear) return false
            data.clear()
            return data.isEmpty()
        }
    }

    private class BatchInMemoryKvStore(
        private val data: MutableMap<String, String> = mutableMapOf(),
        private val failBatchCommit: Boolean = false,
        private val corruptReadbackKey: String? = null
    ) : BatchCompanionKeyValueStore {
        var batchWriteCalls = 0
        var singleWriteCalls = 0
        var lastBatchSize = 0

        override fun getString(key: String): String? = data[key]
        override fun putString(key: String, value: String) {
            singleWriteCalls++
            data[key] = value
        }
        override fun putStringVerified(key: String, value: String): Boolean {
            singleWriteCalls++
            data[key] = value
            return data[key] == value
        }
        override fun putAllVerified(entries: Map<String, String>): Boolean {
            batchWriteCalls++
            lastBatchSize = entries.size
            if (failBatchCommit) return false
            entries.forEach { (k, v) ->
                data[k] = if (k == corruptReadbackKey) "corrupted" else v
            }
            return entries.all { (k, v) -> data[k] == v }
        }
        override fun remove(key: String) {
            data.remove(key)
        }
        override fun removeVerified(key: String): Boolean {
            data.remove(key)
            return key !in data
        }
        override fun clear() {
            data.clear()
        }
        override fun clearVerified(): Boolean {
            data.clear()
            return data.isEmpty()
        }
    }
}
