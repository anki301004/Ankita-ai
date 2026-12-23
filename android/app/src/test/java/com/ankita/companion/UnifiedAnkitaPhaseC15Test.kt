package com.ankita.companion

import com.ankita.companion.ui.AnkitaHealthStatePolicy
import com.ankita.companion.ui.AnkitaShellStatus
import com.ankita.companion.ui.BackendHealthUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused Phase C1.5 tests covering SSE provider selection events
 * and off-main-thread backend health state transitions.
 */
class UnifiedAnkitaPhaseC15Test {

    @Test
    fun parseChatSseLine_parsesProviderSelectedEventWithIdNameModelAndAttempt() {
        val line =
            """data: {"type":"provider","providerId":"groq-free","providerName":"Groq","model":"llama-3.3-70b-versatile","attempt":2}"""
        val evt = AnkitaApiParser.parseChatSseLine(line)
        assertTrue(evt is ChatStreamEvent.ProviderSelected)
        val provider = evt as ChatStreamEvent.ProviderSelected
        assertEquals("groq-free", provider.providerId)
        assertEquals("Groq", provider.providerName)
        assertEquals("llama-3.3-70b-versatile", provider.model)
        assertEquals(2, provider.attempt)
    }

    @Test
    fun parseChatSseLine_defaultsInvalidAttemptAndIgnoresEmptyProviderEvent() {
        val lowAttempt =
            """data: {"type":"provider","providerId":"gemini-primary","providerName":"Gemini","model":"gemini-helium","attempt":0}"""
        val parsed = AnkitaApiParser.parseChatSseLine(lowAttempt) as ChatStreamEvent.ProviderSelected
        assertEquals(1, parsed.attempt)

        val missingAttempt =
            """data: {"type":"provider","providerName":"OpenRouter","model":"openrouter/free"}"""
        val parsedMissing = AnkitaApiParser.parseChatSseLine(missingAttempt) as ChatStreamEvent.ProviderSelected
        assertEquals(1, parsedMissing.attempt)
        assertEquals("", parsedMissing.providerId)

        val empty = """data: {"type":"provider","providerId":"","providerName":"","model":"","attempt":1}"""
        assertNull(AnkitaApiParser.parseChatSseLine(empty))
    }

    @Test
    fun parseChatSseLine_coexistsProviderSelectedWithDeltaSourcesDoneAndError() {
        val events = listOf(
            """data: {"type":"provider","providerId":"gemini","providerName":"Gemini","model":"gemini-helium","attempt":1}""",
            """data: {"type":"delta","text":"Hello"}""",
            """data: {"type":"sources","sources":[{"title":"Docs","url":"https://example.com/docs"}]}""",
            """data: {"type":"done","providerName":"Gemini","model":"gemini-helium"}""",
            """data: {"type":"error","error":"Bearer secret-token-123 failed"}"""
        ).map { AnkitaApiParser.parseChatSseLine(it) }

        assertTrue(events[0] is ChatStreamEvent.ProviderSelected)
        assertTrue(events[1] is ChatStreamEvent.Delta)
        assertTrue(events[2] is ChatStreamEvent.Sources)
        assertTrue(events[3] is ChatStreamEvent.Done)
        assertTrue(events[4] is ChatStreamEvent.Error)
        assertFalse((events[4] as ChatStreamEvent.Error).message.contains("secret-token-123"))
    }

    @Test
    fun healthStatePolicy_transitionsBetweenNotConfiguredCheckingOnlineAndOffline() {
        val initial = AnkitaShellStatus(savedSessionCount = 4, remoteBridgeEnabled = false)

        val unconfigured = AnkitaHealthStatePolicy.applyHealthToShell(
            current = initial,
            configuredBaseUrl = null,
            checking = true,
            health = ServerHealthStatus(ok = true, activeProviderName = "Gemini")
        )
        assertEquals(BackendHealthUiState.NOT_CONFIGURED, unconfigured.healthState)
        assertFalse(unconfigured.backendOnline)
        assertNull(unconfigured.activeProviderName)
        assertEquals(4, unconfigured.savedSessionCount)

        val checking = AnkitaHealthStatePolicy.applyHealthToShell(
            current = unconfigured,
            configuredBaseUrl = "https://ankita.example.com",
            checking = true,
            health = null
        )
        assertEquals(BackendHealthUiState.CHECKING, checking.healthState)
        assertFalse(checking.backendOnline)
        assertNull(checking.activeProviderName)

        val online = AnkitaHealthStatePolicy.applyHealthToShell(
            current = checking,
            configuredBaseUrl = "https://ankita.example.com",
            checking = false,
            health = ServerHealthStatus(
                ok = true,
                activeProviderId = "gemini",
                activeProviderName = "Gemini"
            )
        )
        assertEquals(BackendHealthUiState.ONLINE, online.healthState)
        assertTrue(online.backendOnline)
        assertEquals("Gemini", online.activeProviderName)
        assertFalse(online.remoteBridgeEnabled)

        val offline = AnkitaHealthStatePolicy.applyHealthToShell(
            current = online,
            configuredBaseUrl = "https://ankita.example.com",
            checking = false,
            health = ServerHealthStatus(ok = false, error = "Timeout")
        )
        assertEquals(BackendHealthUiState.OFFLINE, offline.healthState)
        assertFalse(offline.backendOnline)
        assertNull(offline.activeProviderName)
    }

    @Test
    fun healthStatePolicy_treatsBlankBaseUrlAndNullResultSafely() {
        assertEquals(
            BackendHealthUiState.NOT_CONFIGURED,
            AnkitaHealthStatePolicy.resolve(configuredBaseUrl = "   ", checking = false, health = null)
        )
        assertEquals(
            BackendHealthUiState.OFFLINE,
            AnkitaHealthStatePolicy.resolve(
                configuredBaseUrl = "https://ankita.example.com",
                checking = false,
                health = null
            )
        )
    }
}
