package com.ankita.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
}
