package com.ankita.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException

/**
 * Pure-JVM unit tests for Phase B unified ANKITA AI native integration:
 * - [AnkitaApiPolicy] & [AnkitaApiParser] (HTTPS-only, redirect/auth safety, SSE, research, providers)
 * - [ApiRequestRegistry] & cancelled HTTP 200 response evaluation
 * - [ChatHistoryCodec], [ChatHistoryCryptoPolicy], & [ChatHistoryRepository]
 * - [DeviceCommandRouterLogic] & [RemoteBridgePreferenceStore]
 */
class UnifiedAnkitaPhaseBTest {

    @Test
    fun apiPolicyEnforcesHttpsRejectsRedirectsAndProtectsBearerTokens() {
        assertEquals(
            "https://ankita.example.com/api/chat",
            AnkitaApiPolicy.resolveEndpointUrl("https://ankita.example.com/", "/api/chat")
        )
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("http://ankita.example.com", "/api/chat"))
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("https://ankita.example.com", "/../secret"))
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("https://ankita.example.com", "/login"))
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("https://", "/api/health"))
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("https://ais-dev-example.run.app", "/api/chat"))
        assertNull(AnkitaApiPolicy.resolveEndpointUrl("https://ais-pre-example.run.app", "/api/health"))

        assertTrue(AnkitaApiPolicy.isRedirectStatus(301))
        assertTrue(AnkitaApiPolicy.isRedirectStatus(302))
        assertTrue(AnkitaApiPolicy.isRedirectStatus(303))
        assertTrue(AnkitaApiPolicy.isRedirectStatus(307))
        assertTrue(AnkitaApiPolicy.isRedirectStatus(308))
        assertFalse(AnkitaApiPolicy.isRedirectStatus(200))
        assertTrue(AnkitaApiPolicy.isHtmlContentType("text/html; charset=utf-8"))
        assertFalse(AnkitaApiPolicy.isHtmlContentType("application/json"))

        assertEquals(
            "Bearer abc.123-xyz",
            AnkitaApiPolicy.buildAuthHeader("https://ankita.example.com/api/providers/policy", "  abc.123-xyz ")
        )
        assertNull(AnkitaApiPolicy.buildAuthHeader("http://ankita.example.com/api/providers/policy", "abc123"))
        assertNull(AnkitaApiPolicy.buildAuthHeader("https://ankita.example.com/api/providers/policy", "bad token\n"))
        assertNull(AnkitaApiPolicy.buildAuthHeader("https://ankita.example.com/api/providers/policy", "a".repeat(513)))

        val redacted = AnkitaApiPolicy.redactErrorMessage("Failed with Bearer super_secret_token_99")
        assertFalse(redacted.contains("super_secret_token_99"))
        assertTrue(redacted.contains("Bearer [redacted]"))
    }

    @Test
    fun apiParserParsesChatSseResearchProvidersHealthAndAdminState() {
        val reqJson = AnkitaApiParser.buildChatRequestJson(
            ChatStreamRequest(
                message = "Explain \"Ohm's Law\"\nHindi too",
                history = listOf(
                    ConversationTurn("user", "Hi"),
                    ConversationTurn("assistant", "Hello!")
                ),
                activeMode = "chat",
                responseStyle = "concise",
                liveWebSearch = true,
                lowDataMode = false
            )
        )
        assertTrue(reqJson.contains("\"role\":\"model\""))
        assertTrue(reqJson.contains("\\\"Ohm's Law\\\""))

        val delta = AnkitaApiParser.parseChatSseLine("data: {\"type\":\"delta\",\"text\":\"Hello world\"}")
        assertTrue(delta is ChatStreamEvent.Delta)
        assertEquals("Hello world", (delta as ChatStreamEvent.Delta).text)

        val done = AnkitaApiParser.parseChatSseLine("data: {\"type\":\"done\",\"providerName\":\"Gemini\",\"model\":\"gemini-helium\"}")
        assertTrue(done is ChatStreamEvent.Done)
        assertEquals("Gemini", (done as ChatStreamEvent.Done).providerName)
        assertEquals("gemini-helium", done.model)

        val err = AnkitaApiParser.parseChatSseLine("data: {\"type\":\"error\",\"error\":\"Rate limited Bearer secret123\"}")
        assertTrue(err is ChatStreamEvent.Error)
        assertFalse((err as ChatStreamEvent.Error).message.contains("secret123"))

        assertNull(AnkitaApiParser.parseChatSseLine("data: [DONE]"))
        assertNull(AnkitaApiParser.parseChatSseLine(": keep-alive"))

        val health = AnkitaApiParser.parseHealthResponse(
            """{"ok":true,"activeProviderId":"gemini","activeProviderName":"Gemini","configuredCount":3,"operationalCount":2,"policy":{"freeOnly":true}}"""
        )
        assertTrue(health.ok)
        assertEquals("gemini", health.activeProviderId)
        assertEquals(3, health.configuredCount)
        assertEquals(2, health.operationalCount)

        val auth = AnkitaApiParser.parseAdminAuthState("""{"mode":"env_configured"}""")
        assertTrue(auth.ok)
        assertEquals("env_configured", auth.mode)
        assertFalse(AnkitaApiParser.parseAdminAuthState("""{"mode":"invalid"}""").ok)

        val research = AnkitaApiParser.parseResearchResponse(
            """{"answer":"Summary result","query":"gravity","depth":"deep","providerName":"Groq","model":"llama","sources":[{"title":"NASA","url":"https://nasa.gov/gravity"},{"title":"Bad","url":"javascript:alert(1)"}]}"""
        )
        assertTrue(research.ok)
        assertEquals(1, research.sources.size)
        assertEquals("https://nasa.gov/gravity", research.sources[0].url)

        val providers = AnkitaApiParser.parseProvidersStatus(
            """{"activeProviderId":"groq","activeProviderName":"Groq","configuredCount":2,"operationalCount":1,"totalDailyRequests":14,"providers":[{"id":"gemini","name":"Gemini","enabled":true,"configured":true,"status":"cooldown","priority":1,"model":"gemini-helium"},{"id":"groq","name":"Groq","enabled":true,"configured":true,"status":"operational","priority":2,"model":"llama-3"}]}"""
        )
        assertTrue(providers.ok)
        assertEquals(2, providers.providers.size)
        assertEquals("groq", providers.activeProviderId)
        assertEquals(14, providers.totalDailyRequests)
    }

    @Test
    fun apiRequestRegistryIsolatesConcurrentRequestsCancelsIndividuallyAndClosesCleanly() {
        val disconnected = mutableListOf<String>()
        val registry = ApiRequestRegistry<String>(
            onDisconnect = { disconnected.add(it) },
            dispatchAsync = { task -> task() }
        )

        val chatId = registry.beginRequest()!!
        val healthId = registry.beginRequest()!!
        val providersId = registry.beginRequest()!!
        assertEquals(3, registry.activeCount())

        assertTrue(registry.register(chatId, "conn-chat"))
        assertTrue(registry.register(healthId, "conn-health"))
        assertTrue(registry.register(providersId, "conn-providers"))

        // Completing or starting unrelated requests MUST NOT cancel the active chat stream.
        assertEquals("conn-health", registry.finish(healthId, "conn-health"))
        assertTrue(registry.isActive(chatId))
        assertTrue(registry.isActive(providersId))
        assertFalse(disconnected.contains("conn-chat"))

        // Cancelling one request must not affect the other active request.
        assertTrue(registry.cancel(providersId))
        assertEquals(listOf("conn-providers"), disconnected)
        assertTrue(registry.isActive(chatId))

        // Late registration after cancel must disconnect immediately and return false.
        assertFalse(registry.register(providersId, "conn-late"))
        assertTrue(disconnected.contains("conn-late"))

        // cancelActive cancels all remaining active entries.
        val cancelledCount = registry.cancelActive()
        assertEquals(1, cancelledCount)
        assertEquals(0, registry.activeCount())
        assertTrue(disconnected.contains("conn-chat"))

        // After close(), new requests are rejected and active connections are disconnected.
        val r2 = registry.beginRequest()!!
        assertTrue(registry.register(r2, "conn-shutdown"))
        assertEquals(1, registry.close())
        assertTrue(registry.isClosed())
        assertTrue(disconnected.contains("conn-shutdown"))
        assertNull(registry.beginRequest())
        assertEquals(0, registry.activeCount())
    }

    @Test
    fun cancelledHttp200JsonResponseIsNeverReportedAsSuccessful() {
        val cancelledWithEmptyBody = AnkitaApiParser.evaluateJsonHttpResponse(
            code = 200,
            body = "",
            cancelled = true
        )
        assertFalse(cancelledWithEmptyBody.ok)
        assertEquals("Request cancelled.", cancelledWithEmptyBody.error)

        val cancelledWithNullBody = AnkitaApiParser.evaluateJsonHttpResponse(
            code = 200,
            body = null,
            cancelled = false
        )
        assertFalse(cancelledWithNullBody.ok)
        assertEquals("Request cancelled.", cancelledWithNullBody.error)

        val okResponse = AnkitaApiParser.evaluateJsonHttpResponse(
            code = 200,
            body = """{"ok":true}""",
            cancelled = false
        )
        assertTrue(okResponse.ok)
        assertEquals("""{"ok":true}""", okResponse.body)

        val errResponse = AnkitaApiParser.evaluateJsonHttpResponse(
            code = 401,
            body = """{"error":"Unauthorized Bearer super_secret_xyz"}""",
            cancelled = false
        )
        assertFalse(errResponse.ok)
        assertFalse(errResponse.error.orEmpty().contains("super_secret_xyz"))
        assertTrue(errResponse.error.orEmpty().contains("Bearer [redacted]"))
    }

    @Test
    fun chatHistoryRepositoryPersistsBoundsAutoTitlesAndClearsCleanly() {
        val store = TestKvStore()
        var now = 1_000L
        var seq = 0
        val repo = ChatHistoryRepository(
            store = store,
            clockMs = { now += 100L; now },
            idGen = { seq++; "id-$seq" }
        )

        val s1 = repo.createSession()
        val updated1 = repo.appendMessage(s1.id, "user", "What is Newton's second law?", source = "chat")
        assertNotNull(updated1)
        assertEquals("What is Newton's second law?", updated1!!.title)
        repo.appendMessage(s1.id, "assistant", "F = m * a", providerName = "Gemini", model = "gemini-helium", source = "voice")

        val reloaded = repo.getSession(s1.id)
        assertNotNull(reloaded)
        assertEquals(2, reloaded!!.messages.size)
        assertEquals("voice", reloaded.messages[1].source)
        assertEquals("Gemini", reloaded.messages[1].providerName)

        val turns = repo.toConversationTurns(s1.id, maxTurns = 10)
        assertEquals(2, turns.size)
        assertEquals("user", turns[0].role)
        assertEquals("assistant", turns[1].role)

        assertTrue(repo.deleteSession(s1.id))
        assertTrue(repo.listSessions().isEmpty())

        // Verify corrupt payload decodes safely to empty list.
        store.putString(ChatHistoryRepository.KEY_SESSIONS_JSON, "{corrupt json")
        assertTrue(repo.listSessions().isEmpty())

        // Verify clearAll wipes storage completely.
        repo.createSession("Temp")
        assertEquals(1, repo.listSessions().size)
        assertTrue(repo.clearAll())
        assertTrue(repo.listSessions().isEmpty())
    }

    @Test
    fun chatHistoryEnforcesStorageBudgetAndPreservesUnicodeContent() {
        val b64Store = TestKvStore()
        val smallBudget = 600
        var now = 10_000L
        var seq = 0
        val repo = ChatHistoryRepository(
            store = b64Store,
            maxTotalChars = smallBudget,
            clockMs = { now += 100L; now },
            idGen = { seq++; "m-$seq" }
        )

        val oldSession = repo.createSession("Old")
        repo.appendMessage(oldSession.id, "user", "A".repeat(250))

        val recentSession = repo.createSession("Recent")
        val hindiText = "न्यूटन का दूसरा नियम: बल = द्रव्यमान × त्वरण \"F = ma\"\nयह उदाहरण है।"
        repo.appendMessage(recentSession.id, "user", hindiText)
        repo.appendMessage(recentSession.id, "assistant", "B".repeat(250))

        val encoded = b64Store.getString(ChatHistoryRepository.KEY_SESSIONS_JSON).orEmpty()
        assertTrue(encoded.length <= smallBudget)

        // Old session must be pruned before recent session.
        val sessions = repo.listSessions()
        assertEquals(1, sessions.size)
        assertEquals(recentSession.id, sessions[0].id)

        // Unicode round-trip check under normal budget.
        val unicodeRepo = ChatHistoryRepository(store = TestKvStore())
        val uSession = unicodeRepo.createSession()
        unicodeRepo.appendMessage(uSession.id, "user", hindiText)
        val loaded = unicodeRepo.getSession(uSession.id)
        assertNotNull(loaded)
        assertEquals(hindiText, loaded!!.messages[0].text)
    }

    @Test
    fun chatHistoryCryptoPolicyRejectsMalformedIvAndClassifiesKeyFailures() {
        val decoder: (String) -> ByteArray = Base64.getDecoder()::decode
        val encoder = Base64.getEncoder()::encodeToString

        val goodIv = ByteArray(12) { it.toByte() }
        val goodCt = ByteArray(24) { (it + 1).toByte() }
        val validEnvelope = "${ChatHistoryCryptoPolicy.CIPHER_PREFIX}${encoder(goodIv)}:${encoder(goodCt)}"
        assertNotNull(ChatHistoryCryptoPolicy.parseCipherEnvelope(validEnvelope, decoder))

        // Corrupt / wrong-length IVs must be rejected as malformed before GCMParameterSpec.
        val shortIv = ByteArray(8) { 1 }
        val longIv = ByteArray(20) { 1 }
        val shortCt = ByteArray(8) { 2 }
        assertNull(
            ChatHistoryCryptoPolicy.parseCipherEnvelope(
                "${ChatHistoryCryptoPolicy.CIPHER_PREFIX}${encoder(shortIv)}:${encoder(goodCt)}",
                decoder
            )
        )
        assertNull(
            ChatHistoryCryptoPolicy.parseCipherEnvelope(
                "${ChatHistoryCryptoPolicy.CIPHER_PREFIX}${encoder(longIv)}:${encoder(goodCt)}",
                decoder
            )
        )
        assertNull(
            ChatHistoryCryptoPolicy.parseCipherEnvelope(
                "${ChatHistoryCryptoPolicy.CIPHER_PREFIX}${encoder(goodIv)}:${encoder(shortCt)}",
                decoder
            )
        )
        assertNull(ChatHistoryCryptoPolicy.parseCipherEnvelope("plaintext-not-v1", decoder))

        // Missing or unrecoverable Keystore key must be classified as purgeable permanent loss.
        assertEquals(
            DecryptFailureKind.PERMANENTLY_INVALIDATED,
            ChatHistoryCryptoPolicy.classifyMissingKeyForStoredCiphertext()
        )
        assertEquals(
            DecryptFailureKind.PERMANENTLY_INVALIDATED,
            ChatHistoryCryptoPolicy.classifyKeyFailure(UnrecoverableKeyException("lost"))
        )
        assertEquals(
            DecryptFailureKind.TRANSIENT,
            ChatHistoryCryptoPolicy.classifyKeyFailure(IOException("keystore busy"))
        )
        assertEquals(
            DecryptFailureKind.AUTH_FAILED,
            ChatHistoryCryptoPolicy.classifyDecryptFailure(AEADBadTagException("tampered"))
        )
        assertEquals(
            DecryptFailureKind.MALFORMED,
            ChatHistoryCryptoPolicy.classifyDecryptFailure(IllegalArgumentException("bad iv"))
        )
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.PERMANENTLY_INVALIDATED))
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.MALFORMED))
        assertTrue(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.AUTH_FAILED))
        assertFalse(PairingCredentialUtils.shouldPurgeCiphertext(DecryptFailureKind.TRANSIENT))
    }

    @Test
    fun deviceCommandRouterNormalizesTorchOnOffAndAvoidsOpenFalsePositives() {
        val turnOnTorch = DeviceCommandRouterLogic.classify("turn on torch", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, turnOnTorch.kind)
        assertEquals("torch on", turnOnTorch.normalizedInput)

        val turnOffTorch = DeviceCommandRouterLogic.classify("turn off torch", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, turnOffTorch.kind)
        assertEquals("torch off", turnOffTorch.normalizedInput)

        val turnOnFlash = DeviceCommandRouterLogic.classify("Turn on the flashlight please.", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, turnOnFlash.kind)
        assertEquals("flashlight on", turnOnFlash.normalizedInput)

        val turnOffFlash = DeviceCommandRouterLogic.classify("turn off flashlight", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, turnOffFlash.kind)
        assertEquals("flashlight off", turnOffFlash.normalizedInput)

        // Torch discussion should go to AI chat, not accidentally toggle the hardware torch.
        val torchQuestion = DeviceCommandRouterLogic.classify("turn on torch for reading - is it bad for eyes?", safetyBlocked = false)
        assertEquals(CommandRouteKind.AI_CHAT, torchQuestion.kind)

        // Genuine app-open commands stay local.
        val localOpen = DeviceCommandRouterLogic.classify("Open YouTube!", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, localOpen.kind)

        val localHindi = DeviceCommandRouterLogic.classify("awaaz badhao", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, localHindi.kind)

        val localMaps = DeviceCommandRouterLogic.classify("open google maps", safetyBlocked = false)
        assertEquals(CommandRouteKind.LOCAL_DEVICE_ACTION, localMaps.kind)

        // Ordinary AI questions beginning with "open " MUST delegate to AI chat.
        assertEquals(
            CommandRouteKind.AI_CHAT,
            DeviceCommandRouterLogic.classify("open source Python projects", safetyBlocked = false).kind
        )
        assertEquals(
            CommandRouteKind.AI_CHAT,
            DeviceCommandRouterLogic.classify("open ended question about Newton", safetyBlocked = false).kind
        )
        assertEquals(
            CommandRouteKind.AI_CHAT,
            DeviceCommandRouterLogic.classify("open a discussion on climate change", safetyBlocked = false).kind
        )
        assertEquals(
            CommandRouteKind.AI_CHAT,
            DeviceCommandRouterLogic.classify("open YouTube?", safetyBlocked = false).kind
        )

        // Pause All blocks device automation while keeping ordinary AI conversation usable.
        val blocked = DeviceCommandRouterLogic.classify("open youtube", safetyBlocked = true)
        assertEquals(CommandRouteKind.BLOCKED_SAFETY, blocked.kind)

        val aiQuestion = DeviceCommandRouterLogic.classify("Explain photosynthesis for Class 10", safetyBlocked = false)
        assertEquals(CommandRouteKind.AI_CHAT, aiQuestion.kind)

        val aiEvenWhenPaused = DeviceCommandRouterLogic.classify("What is the capital of India?", safetyBlocked = true)
        assertEquals(CommandRouteKind.AI_CHAT, aiEvenWhenPaused.kind)
    }

    @Test
    fun remoteBridgePreferenceDefaultsToDisabledAndPersistsExplicitToggle() {
        val store = TestKvStore()
        assertFalse(RemoteBridgePreferenceStore.isEnabled(store))
        assertTrue(RemoteBridgePreferenceStore.setEnabled(store, true))
        assertTrue(RemoteBridgePreferenceStore.isEnabled(store))
        assertTrue(RemoteBridgePreferenceStore.setEnabled(store, false))
        assertFalse(RemoteBridgePreferenceStore.isEnabled(store))
    }

    private class TestKvStore : CompanionKeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun putStringVerified(key: String, value: String): Boolean {
            map[key] = value
            return map[key] == value
        }
        override fun remove(key: String) { map.remove(key) }
        override fun removeVerified(key: String): Boolean {
            map.remove(key)
            return key !in map
        }
        override fun clear() { map.clear() }
        override fun clearVerified(): Boolean {
            map.clear()
            return map.isEmpty()
        }
    }
}
