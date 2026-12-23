package com.ankita.companion

import com.ankita.companion.ui.AnkitaDestination
import com.ankita.companion.ui.AnkitaLayoutPolicy
import com.ankita.companion.ui.AnkitaNavigationState
import com.ankita.companion.ui.ControlSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase C1:
 * - SSE `sources` citation parsing and URL sanitization
 * - Provider mutation / quick-search JSON builders and parsers
 * - Path-segment safety and secret/API-key redaction
 * - Typed-enum navigation routing, tablet breakpoint, and safety policy
 * - ApiRequestRegistry isolation, cancellation, and shutdown guarantees
 */
class UnifiedAnkitaPhaseCTest {

    @Test
    fun parseChatSseLine_parsesSourcesEventWithSnippetsAndDescriptions() {
        val line =
            """data: {"type":"sources","sources":[{"title":"NCERT Physics","url":"https://ncert.nic.in/textbook","snippet":"Official chapter summary"},{"title":"MDN Docs","url":"http://developer.mozilla.org/en-US/docs","description":"Reference article"},{"title":"Bad JS","url":"javascript:alert(1)","snippet":"Should drop"}]}"""

        val event = AnkitaApiParser.parseChatSseLine(line)
        assertTrue(event is ChatStreamEvent.Sources)
        val sources = (event as ChatStreamEvent.Sources).sources
        assertEquals(2, sources.size)
        assertEquals("NCERT Physics", sources[0].title)
        assertEquals("https://ncert.nic.in/textbook", sources[0].url)
        assertEquals("Official chapter summary", sources[0].snippet)
        assertEquals("MDN Docs", sources[1].title)
        assertEquals("http://developer.mozilla.org/en-US/docs", sources[1].url)
        assertEquals("Reference article", sources[1].snippet)
    }

    @Test
    fun parseChatSseLine_coexistsWithDeltaDoneAndErrorEvents() {
        val delta = AnkitaApiParser.parseChatSseLine("""data: {"type":"delta","text":"Hello "}""")
        assertEquals(ChatStreamEvent.Delta("Hello "), delta)

        val sources = AnkitaApiParser.parseChatSseLine(
            """data: {"type":"sources","sources":[{"title":"Example","url":"https://example.com/page"}]}"""
        )
        assertTrue(sources is ChatStreamEvent.Sources)
        assertEquals(1, (sources as ChatStreamEvent.Sources).sources.size)

        val done = AnkitaApiParser.parseChatSseLine(
            """data: {"type":"done","providerName":"Gemini","model":"gemini-2.5-flash"}"""
        )
        assertEquals(ChatStreamEvent.Done("Gemini", "gemini-2.5-flash"), done)

        val err = AnkitaApiParser.parseChatSseLine(
            """data: {"type":"error","error":"Failed with Bearer secretToken123 and AIzaSyD1234567890abcdef"}"""
        )
        assertTrue(err is ChatStreamEvent.Error)
        val errMsg = (err as ChatStreamEvent.Error).message
        assertFalse(errMsg.contains("secretToken123"))
        assertFalse(errMsg.contains("AIzaSyD1234567890abcdef"))
        assertTrue(errMsg.contains("[redacted]"))
        assertTrue(errMsg.contains("[redacted-key]"))

        assertNull(AnkitaApiParser.parseChatSseLine("data: [DONE]"))
        assertNull(AnkitaApiParser.parseChatSseLine("event: ping"))
        assertNull(AnkitaApiParser.parseChatSseLine("""data: {"type":"sources","sources":[]}"""))
    }

    @Test
    fun sanitizeCitationUrl_acceptsHttpHttpsAndRejectsUnsafeSchemesAndMalformedUrls() {
        assertEquals(
            "https://en.wikipedia.org/wiki/Quantum_mechanics",
            AnkitaApiPolicy.sanitizeCitationUrl("  https://en.wikipedia.org/wiki/Quantum_mechanics  ")
        )
        assertEquals(
            "http://example.org/info",
            AnkitaApiPolicy.sanitizeCitationUrl("http://example.org/info")
        )
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("javascript:alert(1)"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("data:text/html,<h1>x</h1>"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("file:///etc/passwd"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("ftp://example.com/file"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("https:///missing-host"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("https://example.com/with space"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("https://example.com/line\r\nbreak"))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl("https://example.com/" + "a".repeat(2040)))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl(""))
        assertNull(AnkitaApiPolicy.sanitizeCitationUrl(null))
    }

    @Test
    fun parseSourcesArray_defaultsBlankTitleToUrlAndCapsAt16Entries() {
        val items = (1..20).joinToString(",") { idx ->
            """{"title":"${if (idx == 1) "" else "Source $idx"}","url":"https://example.com/$idx"}"""
        }
        val json = """{"sources":[$items]}"""
        val parsed = AnkitaApiParser.parseSourcesArray(json)
        assertEquals(16, parsed.size)
        assertEquals("https://example.com/1", parsed[0].title)
        assertEquals("https://example.com/1", parsed[0].url)
        assertEquals("Source 16", parsed[15].title)
    }

    @Test
    fun providerRequestSerializers_produceValidEscapedJson() {
        val policyJson = AnkitaApiParser.buildPolicyRequestJson(
            ProviderPolicyRequest(
                freeOnly = true,
                password = "pass\"word",
                confirmDisableFreeOnly = false,
                reason = "Keep free tier"
            )
        )
        assertTrue(policyJson.contains("\"freeOnly\":true"))
        assertTrue(policyJson.contains("\"password\":\"pass\\\"word\""))
        assertTrue(policyJson.contains("\"confirmDisableFreeOnly\":false"))
        assertTrue(policyJson.contains("\"reason\":\"Keep free tier\""))

        val reorderJson = AnkitaApiParser.buildReorderRequestJson(listOf("gemini", " ", "groq", "openrouter"))
        assertEquals("""{"orderedIds":["gemini","groq","openrouter"]}""", reorderJson)

        val updateJson = AnkitaApiParser.buildProviderUpdateJson(
            ProviderUpdateRequest(
                enabled = true,
                priority = 2,
                model = "llama-3.3-70b-versatile",
                models = listOf("llama-3.3-70b-versatile", "mixtral-8x7b-32768")
            )
        )
        assertTrue(updateJson.contains("\"enabled\":true"))
        assertTrue(updateJson.contains("\"priority\":2"))
        assertTrue(updateJson.contains("\"model\":\"llama-3.3-70b-versatile\""))
        assertTrue(updateJson.contains("\"models\":[\"llama-3.3-70b-versatile\",\"mixtral-8x7b-32768\"]"))

        val addJson = AnkitaApiParser.buildAddProviderJson(
            AddProviderRequest(
                templateId = "groq",
                name = "Groq Free",
                model = "llama-3.3-70b-versatile",
                apiKey = "gsk_test_only",
                priority = 1,
                enabled = true,
                freeConfirmed = true
            )
        )
        assertTrue(addJson.contains("\"templateId\":\"groq\""))
        assertTrue(addJson.contains("\"name\":\"Groq Free\""))
        assertTrue(addJson.contains("\"freeConfirmed\":true"))

        val addKeyJson = AnkitaApiParser.buildAddProviderKeyJson("Backup Key", "k123")
        assertEquals("""{"label":"Backup Key","apiKey":"k123"}""", addKeyJson)

        val updateKeyJson = AnkitaApiParser.buildUpdateProviderKeyJson(label = "Primary", enabled = false, apiKey = null)
        assertEquals("""{"label":"Primary","enabled":false}""", updateKeyJson)

        assertEquals("""{"keyId":"key-1"}""", AnkitaApiParser.buildTestProviderJson("key-1"))
        assertEquals("""{}""", AnkitaApiParser.buildTestProviderJson(null))
    }

    @Test
    fun encodePathSegment_acceptsSafeIdsAndRejectsTraversalOrControlChars() {
        assertEquals("openrouter", AnkitaApiPolicy.encodePathSegment("openrouter"))
        assertEquals("key%20one", AnkitaApiPolicy.encodePathSegment(" key one "))
        assertNull(AnkitaApiPolicy.encodePathSegment(""))
        assertNull(AnkitaApiPolicy.encodePathSegment("   "))
        assertNull(AnkitaApiPolicy.encodePathSegment("."))
        assertNull(AnkitaApiPolicy.encodePathSegment(".."))
        assertNull(AnkitaApiPolicy.encodePathSegment("a/b"))
        assertNull(AnkitaApiPolicy.encodePathSegment("a\\b"))
        assertNull(AnkitaApiPolicy.encodePathSegment("id\r\nheader"))
        assertNull(AnkitaApiPolicy.encodePathSegment("id\u0000null"))
        assertNull(AnkitaApiPolicy.encodePathSegment("x".repeat(129)))
    }

    @Test
    fun redactErrorMessage_scrubsApiKeysAndBearerTokens() {
        val raw =
            "Error Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig " +
                "google=AIzaSyA1B2C3D4E5F6G7H8I9 " +
                "groq=gsk_1234567890abcdef1234 " +
                "or=sk-or-v1-1234567890abcdef " +
                "openai=sk-1234567890abcdefghij"
        val redacted = AnkitaApiPolicy.redactErrorMessage(raw)

        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(redacted.contains("AIzaSyA1B2C3D4E5F6G7H8I9"))
        assertFalse(redacted.contains("gsk_1234567890abcdef1234"))
        assertFalse(redacted.contains("sk-or-v1-1234567890abcdef"))
        assertFalse(redacted.contains("sk-1234567890abcdefghij"))
        assertTrue(redacted.contains("Bearer [redacted]"))
        assertTrue(redacted.contains("[redacted-key]"))
    }

    @Test
    fun parseProviderMutationTestAndOpenRouterResponses_extractSnapshotsAndErrors() {
        val snapshotFragment =
            """{"activeProviderId":"gemini","activeProviderName":"Gemini","configuredCount":2,"operationalCount":2,"freeOnly":true,"providers":[{"id":"gemini","name":"Gemini","enabled":true,"configured":true,"status":"operational","priority":1,"model":"gemini-2.5-flash"}]}"""

        val mutation = AnkitaApiParser.parseProviderMutationResponse("""{"ok":true,"snapshot":$snapshotFragment}""")
        assertTrue(mutation.ok)
        assertNotNull(mutation.snapshot)
        assertEquals("gemini", mutation.snapshot?.activeProviderId)
        assertEquals(1, mutation.snapshot?.providers?.size)
        assertNull(mutation.error)

        val testResult = AnkitaApiParser.parseProviderTestResponse(
            """{"ok":true,"latencyMs":342,"message":"Connected cleanly","status":"operational","model":"gemini-2.5-flash","snapshot":$snapshotFragment}"""
        )
        assertTrue(testResult.ok)
        assertEquals(342, testResult.latencyMs)
        assertEquals("Connected cleanly", testResult.message)
        assertEquals("operational", testResult.status)
        assertEquals("gemini-2.5-flash", testResult.model)
        assertNotNull(testResult.snapshot)

        val verifyResult = AnkitaApiParser.parseOpenRouterVerifyResponse(
            """{"verified":["meta-llama/llama-3.3-70b-instruct:free","google/gemma-2-9b-it:free"],"blockedCount":1,"snapshot":$snapshotFragment}"""
        )
        assertTrue(verifyResult.ok)
        assertEquals(2, verifyResult.verifiedModels.size)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", verifyResult.verifiedModels[0])
        assertEquals(1, verifyResult.blockedCount)
        assertNotNull(verifyResult.snapshot)

        val mutationErr = AnkitaApiParser.parseProviderMutationResponse(
            """{"error":"Invalid key gsk_supersecretkey999999"}"""
        )
        assertFalse(mutationErr.ok)
        assertFalse(mutationErr.error.orEmpty().contains("gsk_supersecretkey999999"))
        assertTrue(mutationErr.error.orEmpty().contains("[redacted-key]"))
    }

    @Test
    fun parseQuickSearchResponses_wikiDictionaryAndWeather() {
        val wiki = AnkitaApiParser.parseWikiSummaryResponse(
            """{"title":"Photosynthesis","description":"Biological process","extract":"Plants convert light energy into chemical energy.","lang":"en","url":"https://en.wikipedia.org/wiki/Photosynthesis"}"""
        )
        assertTrue(wiki.ok)
        assertEquals("Photosynthesis", wiki.title)
        assertEquals("en", wiki.lang)
        assertEquals("https://en.wikipedia.org/wiki/Photosynthesis", wiki.url)

        val wikiBadUrl = AnkitaApiParser.parseWikiSummaryResponse(
            """{"title":"Test","extract":"Summary text","url":"javascript:alert(1)"}"""
        )
        assertTrue(wikiBadUrl.ok)
        assertNull(wikiBadUrl.url)

        val dict = AnkitaApiParser.parseDictionaryResponse(
            """{"word":"entropy","phonetic":"/ˈɛntrəpi/","meanings":[{"partOfSpeech":"noun","definitions":[{"definition":"A measure of disorder.","example":"Entropy increases."}],"synonyms":["disorder","randomness"]}],"sourceUrl":"https://api.dictionaryapi.dev"}"""
        )
        assertTrue(dict.ok)
        assertEquals("entropy", dict.word)
        assertEquals("/ˈɛntrəpi/", dict.phonetic)
        assertEquals(1, dict.meanings.size)
        assertEquals("noun", dict.meanings[0].partOfSpeech)
        assertEquals("A measure of disorder.", dict.meanings[0].definitions[0].definition)
        assertEquals(listOf("disorder", "randomness"), dict.meanings[0].synonyms)

        val weather = AnkitaApiParser.parseWeatherResponse(
            """{"location":"Gaya, India","temperatureC":31.5,"feelsLikeC":34.0,"humidity":58,"windKmh":11.2,"condition":"Partly Cloudy","maxC":35.0,"minC":23.4,"rainChance":20,"sourceUrl":"https://open-meteo.com"}"""
        )
        assertTrue(weather.ok)
        assertEquals("Gaya, India", weather.location)
        assertEquals(31.5, weather.temperatureC)
        assertEquals(34.0, weather.feelsLikeC)
        assertEquals(58.0, weather.humidity)
        assertEquals(11.2, weather.windKmh)
        assertEquals("Partly Cloudy", weather.condition)
        assertEquals(35.0, weather.maxC)
        assertEquals(23.4, weather.minC)
        assertEquals(20.0, weather.rainChance)

        val weatherErr = AnkitaApiParser.parseWeatherResponse("""{"error":"City not found"}""")
        assertFalse(weatherErr.ok)
        assertEquals("City not found", weatherErr.error)
    }

    @Test
    fun navigationDestinations_mapRoutesParentsAndStateTransitions() {
        assertEquals(
            listOf(
                AnkitaDestination.HOME,
                AnkitaDestination.CHAT,
                AnkitaDestination.VOICE,
                AnkitaDestination.RESEARCH,
                AnkitaDestination.CONTROL
            ),
            AnkitaDestination.primaryDestinations
        )
        assertEquals(AnkitaDestination.HOME, AnkitaDestination.fromRoute("home"))
        assertEquals(AnkitaDestination.CHAT, AnkitaDestination.fromRoute("CHAT"))
        assertEquals(AnkitaDestination.VOICE, AnkitaDestination.fromRoute(" voice "))
        assertEquals(AnkitaDestination.RESEARCH, AnkitaDestination.fromRoute("research"))
        assertEquals(AnkitaDestination.CONTROL, AnkitaDestination.fromRoute("control"))
        assertEquals(AnkitaDestination.HOME, AnkitaDestination.fromRoute("unknown"))
        assertEquals(AnkitaDestination.HOME, AnkitaDestination.fromRoute(null))

        assertEquals(ControlSection.PROVIDERS, ControlSection.fromRoute("control/providers"))
        assertEquals(ControlSection.API_SETTINGS, ControlSection.fromRoute("control/api"))
        assertEquals(ControlSection.COMPANION, ControlSection.fromRoute("control/companion"))
        assertEquals(ControlSection.SETTINGS, ControlSection.fromRoute("control/settings"))
        assertEquals(ControlSection.COMPANION, ControlSection.fromRoute("invalid"))

        ControlSection.entries.forEach { section ->
            assertEquals(AnkitaDestination.CONTROL, AnkitaLayoutPolicy.parentOf(section))
        }

        val initial = AnkitaNavigationState()
        assertEquals(AnkitaDestination.HOME, initial.selectedDestination)
        assertEquals(ControlSection.COMPANION, initial.selectedControlSection)

        val onResearch = initial.navigateTo(AnkitaDestination.RESEARCH)
        assertEquals(AnkitaDestination.RESEARCH, onResearch.selectedDestination)

        val onProviders = onResearch.navigateToControl(ControlSection.PROVIDERS)
        assertEquals(AnkitaDestination.CONTROL, onProviders.selectedDestination)
        assertEquals(ControlSection.PROVIDERS, onProviders.selectedControlSection)

        val backHome = onProviders.navigateTo(AnkitaDestination.HOME)
        assertEquals(AnkitaDestination.HOME, backHome.selectedDestination)
        assertEquals(ControlSection.PROVIDERS, backHome.selectedControlSection)
    }

    @Test
    fun layoutPolicy_enforcesTabletBreakpointAt720Dp() {
        assertEquals(720, AnkitaLayoutPolicy.TABLET_BREAKPOINT_DP)
        assertFalse(AnkitaLayoutPolicy.isTabletWide(360))
        assertFalse(AnkitaLayoutPolicy.isTabletWide(719))
        assertTrue(AnkitaLayoutPolicy.isTabletWide(720))
        assertTrue(AnkitaLayoutPolicy.isTabletWide(1280))

        assertFalse(AnkitaLayoutPolicy.isTabletWide(719.9f))
        assertTrue(AnkitaLayoutPolicy.isTabletWide(720.0f))
    }

    @Test
    fun safetyPolicy_distinguishesPauseAllFromEmergencyStop() {
        val active = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        assertEquals("ACTIVE", AnkitaLayoutPolicy.safetyBadgeLabel(active))
        assertTrue(AnkitaLayoutPolicy.canUseAiChat(active))
        assertTrue(AnkitaLayoutPolicy.canRunDeviceAutomation(active))

        val paused = AutomationControlSnapshot(paused = true, emergencyStopped = false)
        assertEquals("PAUSED", AnkitaLayoutPolicy.safetyBadgeLabel(paused))
        assertTrue(AnkitaLayoutPolicy.canUseAiChat(paused))
        assertFalse(AnkitaLayoutPolicy.canRunDeviceAutomation(paused))

        val emergency = AutomationControlSnapshot(paused = false, emergencyStopped = true)
        assertEquals("EMERGENCY STOP", AnkitaLayoutPolicy.safetyBadgeLabel(emergency))
        assertFalse(AnkitaLayoutPolicy.canUseAiChat(emergency))
        assertFalse(AnkitaLayoutPolicy.canRunDeviceAutomation(emergency))
    }

    @Test
    fun apiRequestRegistry_cancelsActiveRequestsIndependentlyAndClosesCleanly() {
        val disconnected = mutableListOf<String>()
        val registry = ApiRequestRegistry<String>(
            onDisconnect = { disconnected.add(it) },
            dispatchAsync = { it() }
        )

        val chatId = registry.beginRequest()
        val healthId = registry.beginRequest()
        assertNotNull(chatId)
        assertNotNull(healthId)
        assertTrue(registry.register(chatId!!, "sse-chat"))
        assertTrue(registry.register(healthId!!, "get-health"))
        assertEquals(2, registry.activeCount())

        // Finishing or cancelling health request must leave active chat stream untouched.
        assertTrue(registry.cancel(healthId))
        assertEquals(listOf("get-health"), disconnected)
        assertTrue(registry.isActive(chatId))
        assertEquals(1, registry.activeCount())

        // Global cancelActive clears remaining requests (used by Emergency Stop).
        assertEquals(1, registry.cancelActive())
        assertEquals(listOf("get-health", "sse-chat"), disconnected)
        assertEquals(0, registry.activeCount())

        // Close rejects future requests (used by shutdown).
        assertEquals(0, registry.close())
        assertTrue(registry.isClosed())
        assertNull(registry.beginRequest())
    }
}
