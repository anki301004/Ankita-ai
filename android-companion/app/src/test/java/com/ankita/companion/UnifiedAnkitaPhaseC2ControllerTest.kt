package com.ankita.companion

import com.ankita.companion.ui.AnkitaChatController
import com.ankita.companion.ui.AnkitaChatPolicy
import com.ankita.companion.ui.BackendHealthUiState
import com.ankita.companion.ui.ChatBackendGateway
import com.ankita.companion.ui.ChatGenerationPhase
import com.ankita.companion.ui.ChatHistoryGateway
import com.ankita.companion.ui.ChatMessageRole
import com.ankita.companion.ui.ChatResponseStyle
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 tests for [AnkitaChatController] (zero Android stubs, zero network,
 * zero new Gradle dependencies).
 */
class UnifiedAnkitaPhaseC2ControllerTest {

    private class ExecutorCoroutineDispatcher(
        private val executor: ExecutorService
    ) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (!executor.isShutdown) {
                executor.execute(block)
            }
        }
    }

    private class TestHarness(
        deltaFlushIntervalMs: Long = 55L,
        initialControl: AutomationControlSnapshot = AutomationControlSnapshot()
    ) {
        val mainExecutor: ExecutorService = Executors.newSingleThreadExecutor()
        val ioExecutor: ExecutorService = Executors.newCachedThreadPool()
        val scope = CoroutineScope(SupervisorJob() + ExecutorCoroutineDispatcher(mainExecutor))
        val ioDispatcher = ExecutorCoroutineDispatcher(ioExecutor)
        val clock = AtomicLong(1_700_000_000_000L)
        private val idSeq = AtomicInteger(0)

        val backend = FakeBackendGateway()
        val history = FakeHistoryGateway(clock)
        val controlFlow = MutableStateFlow(initialControl)
        val historyCounts = CopyOnWriteArrayList<Int>()

        val controller = AnkitaChatController(
            scope = scope,
            backend = backend,
            history = history,
            controlStateFlow = controlFlow,
            ioDispatcher = ioDispatcher,
            deltaFlushIntervalMs = deltaFlushIntervalMs,
            clockMs = { clock.get() },
            idGenerator = { "id-${idSeq.incrementAndGet()}" },
            onHistoryCountChanged = { historyCounts.add(it) }
        )

        fun close() {
            controller.shutdown()
            scope.coroutineContext[Job]?.cancel()
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    private class FakeBackendGateway : ChatBackendGateway {
        @Volatile
        var baseUrl: String? = "https://ankita.example.com"
        val cancelChatCalls = AtomicInteger(0)
        val recordedRequests = CopyOnWriteArrayList<ChatStreamRequest>()

        @Volatile
        var streamHandler: (
            request: ChatStreamRequest,
            isCancelled: () -> Boolean,
            onDelta: (String) -> Unit,
            onSources: (List<ResearchSource>) -> Unit,
            onProviderSelected: (ChatStreamEvent.ProviderSelected) -> Unit
        ) -> ChatStreamResult = { _, _, onDelta, _, _ ->
            onDelta("Hello ")
            onDelta("world")
            ChatStreamResult(
                ok = true,
                fullText = "Hello world",
                providerName = "Groq",
                model = "llama-3.3-70b"
            )
        }

        override fun resolveBaseUrl(): String? = baseUrl

        override fun cancelActiveChat(): Boolean {
            cancelChatCalls.incrementAndGet()
            return true
        }

        override fun streamChat(
            request: ChatStreamRequest,
            isCancelled: () -> Boolean,
            onDelta: (String) -> Unit,
            onSources: (List<ResearchSource>) -> Unit,
            onProviderSelected: (ChatStreamEvent.ProviderSelected) -> Unit
        ): ChatStreamResult {
            recordedRequests.add(request)
            return streamHandler(request, isCancelled, onDelta, onSources, onProviderSelected)
        }
    }

    private class FakeHistoryGateway(
        private val clock: AtomicLong
    ) : ChatHistoryGateway {
        private val lock = Any()
        private val seq = AtomicInteger(0)
        private val sessions = LinkedHashMap<String, ChatSession>()

        @Volatile
        var failList: Boolean = false
        @Volatile
        var failCreate: Boolean = false
        @Volatile
        var failAppendUser: Boolean = false
        @Volatile
        var failAppendAssistant: Boolean = false
        @Volatile
        var failDelete: Boolean = false

        val appendUserCalls = AtomicInteger(0)
        val appendAssistantCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)

        fun seedSession(session: ChatSession) = synchronized(lock) {
            sessions[session.id] = session
        }

        override fun listSessions(): List<ChatSession> {
            if (failList) throw RuntimeException("Keystore read error")
            return synchronized(lock) {
                sessions.values.toList()
            }
        }

        override fun getSession(sessionId: String): ChatSession? {
            if (failList) throw RuntimeException("Keystore read error")
            return synchronized(lock) { sessions[sessionId] }
        }

        override fun createSession(title: String): ChatSession {
            if (failCreate) throw RuntimeException("Keystore create error")
            return synchronized(lock) {
                val now = clock.incrementAndGet()
                val created = ChatSession(
                    id = "sess-${seq.incrementAndGet()}",
                    title = AnkitaChatPolicy.deriveSessionTitle(title),
                    createdAtMs = now,
                    updatedAtMs = now,
                    messages = emptyList()
                )
                sessions[created.id] = created
                created
            }
        }

        override fun appendMessage(
            sessionId: String,
            role: String,
            text: String,
            providerName: String,
            model: String,
            source: String
        ): ChatSession? {
            if (role == "assistant") {
                appendAssistantCalls.incrementAndGet()
                if (failAppendAssistant) return null
            } else {
                appendUserCalls.incrementAndGet()
                if (failAppendUser) return null
            }
            return synchronized(lock) {
                val now = clock.incrementAndGet()
                val msg = ChatMessage(
                    id = "msg-${seq.incrementAndGet()}",
                    role = role,
                    text = text.trim(),
                    timestampMs = now,
                    providerName = providerName,
                    model = model,
                    source = source
                )
                val existing = sessions[sessionId]
                val updated = if (existing != null) {
                    existing.copy(
                        title = if (existing.messages.isEmpty() && role == "user") {
                            AnkitaChatPolicy.deriveSessionTitle(text)
                        } else {
                            existing.title
                        },
                        updatedAtMs = now,
                        messages = existing.messages + msg
                    )
                } else {
                    ChatSession(
                        id = sessionId,
                        title = if (role == "user") AnkitaChatPolicy.deriveSessionTitle(text) else "New chat",
                        createdAtMs = now,
                        updatedAtMs = now,
                        messages = listOf(msg)
                    )
                }
                sessions[sessionId] = updated
                updated
            }
        }

        override fun deleteSession(sessionId: String): Boolean {
            deleteCalls.incrementAndGet()
            if (failDelete) return false
            return synchronized(lock) {
                sessions.remove(sessionId) != null
            }
        }

        override fun clearAll(): Boolean = synchronized(lock) {
            sessions.clear()
            true
        }
    }

    private fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not reached within ${timeoutMs}ms", predicate())
    }

    @Test
    fun loadHistory_sortsDescendingAndReportsCount() {
        val harness = TestHarness()
        try {
            harness.history.seedSession(
                ChatSession(id = "old", title = "Older chat", createdAtMs = 10L, updatedAtMs = 100L)
            )
            harness.history.seedSession(
                ChatSession(id = "new", title = "Newer chat", createdAtMs = 20L, updatedAtMs = 500L)
            )

            harness.controller.loadHistory()
            awaitUntil { harness.controller.uiState.value.historyLoaded }

            val state = harness.controller.uiState.value
            assertEquals(listOf("new", "old"), state.sessions.map { it.id })
            assertEquals(2, harness.historyCounts.lastOrNull())
            assertNull(harness.controller.persistenceNotice.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun sendMessage_createsSessionPersistsBothTurnsAndExcludesDuplicateHistory() {
        val harness = TestHarness()
        try {
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.updateDraft("Explain Kotlin flows simply")
            harness.controller.setResponseStyle(ChatResponseStyle.CONCISE)
            harness.controller.sendMessage()

            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }

            val state = harness.controller.uiState.value
            assertNotNull(state.activeSessionId)
            assertEquals("Explain Kotlin flows simply", state.activeSessionTitle)
            assertEquals("", state.composer.draftText)
            assertEquals(2, state.messages.size)
            assertEquals(ChatMessageRole.USER, state.messages[0].role)
            assertEquals("Explain Kotlin flows simply", state.messages[0].text)
            assertEquals(ChatMessageRole.ASSISTANT, state.messages[1].role)
            assertEquals("Hello world", state.messages[1].text)
            assertEquals("Groq", state.messages[1].providerName)
            assertEquals("llama-3.3-70b", state.messages[1].model)
            assertFalse(state.messages[1].isStreaming)

            assertEquals(1, harness.history.appendUserCalls.get())
            assertEquals(1, harness.history.appendAssistantCalls.get())
            val req = harness.backend.recordedRequests.single()
            assertEquals("Explain Kotlin flows simply", req.message)
            assertEquals("concise", req.responseStyle)
            assertTrue("First prompt must not be duplicated in request history", req.history.isEmpty())

            // Follow-up message includes only the previous 2 completed turns, not itself.
            harness.controller.sendPrompt("Give one example")
            awaitUntil { harness.backend.recordedRequests.size == 2 && !harness.controller.uiState.value.isGenerating }
            val followUpReq = harness.backend.recordedRequests[1]
            assertEquals(2, followUpReq.history.size)
            assertEquals("user", followUpReq.history[0].role)
            assertEquals("assistant", followUpReq.history[1].role)
            assertEquals(2, harness.history.appendUserCalls.get())
            assertEquals(2, harness.history.appendAssistantCalls.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun streaming_coalescesRapidDeltasAndFlushesFirstTokenAndFinalText() {
        val harness = TestHarness(deltaFlushIntervalMs = 120L)
        try {
            val streamRelease = CountDownLatch(1)
            val rapidDone = CountDownLatch(1)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                onDelta("A")
                onDelta("B")
                onDelta("C")
                onDelta("D")
                rapidDone.countDown()
                streamRelease.await(2, TimeUnit.SECONDS)
                onDelta("E")
                ChatStreamResult(
                    ok = true,
                    fullText = "ABCDE",
                    providerName = "Gemini",
                    model = "gemini-2.5-flash"
                )
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Stream test")

            assertTrue(rapidDone.await(2, TimeUnit.SECONDS))
            awaitUntil {
                harness.controller.uiState.value.messages.lastOrNull()?.text?.isNotEmpty() == true
            }
            // First token flushes immediately; B/C/D remain coalesced briefly inside the 120 ms window.
            val midText = harness.controller.uiState.value.messages.last().text
            assertEquals("A", midText)

            // Wait for coalesced flush before releasing final completion.
            awaitUntil(timeoutMs = 1_500L) {
                harness.controller.uiState.value.messages.lastOrNull()?.text == "ABCD"
            }

            streamRelease.countDown()
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            assertEquals("ABCDE", harness.controller.uiState.value.messages.last().text)
        } finally {
            harness.close()
        }
    }

    @Test
    fun providerSelectionAndFailover_usesFinalResultAuthority() {
        val harness = TestHarness()
        try {
            harness.backend.streamHandler = { _, _, onDelta, _, onProviderSelected ->
                onProviderSelected(
                    ChatStreamEvent.ProviderSelected("groq", "Groq", "llama-old", attempt = 1)
                )
                onProviderSelected(
                    ChatStreamEvent.ProviderSelected("gemini", "Gemini", "gemini-2.5-flash", attempt = 2)
                )
                onDelta("Recovered reply")
                ChatStreamResult(
                    ok = true,
                    fullText = "Recovered reply",
                    providerName = "OpenRouter",
                    model = "final-model"
                )
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Test failover")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }

            val state = harness.controller.uiState.value
            assertEquals("OpenRouter", state.activeProvider?.providerName)
            assertEquals("final-model", state.activeProvider?.model)
            assertEquals("OpenRouter", state.messages.last().providerName)
            assertEquals("final-model", state.messages.last().model)
        } finally {
            harness.close()
        }
    }

    @Test
    fun citations_allowValidHttpAndHttpsBlockUnsafeAndRestoreInMemory() {
        val harness = TestHarness()
        try {
            val mixedSources = listOf(
                ResearchSource("Secure Docs", "https://developer.android.com/jetpack", "Jetpack docs"),
                ResearchSource("Valid HTTP", "http://example.org/info", "Plain HTTP allowed by policy"),
                ResearchSource("Duplicate HTTPS", "https://developer.android.com/jetpack", "Duplicate"),
                ResearchSource("XSS", "javascript:alert(1)", "Must be dropped"),
                ResearchSource("File", "file:///etc/passwd", "Must be dropped"),
                ResearchSource("Data", "data:text/html,hi", "Must be dropped")
            )
            harness.backend.streamHandler = { _, _, onDelta, onSources, _ ->
                onSources(mixedSources)
                onDelta("Answer with sources")
                ChatStreamResult(
                    ok = true,
                    fullText = "Answer with sources",
                    providerName = "Gemini",
                    model = "gemini-2.5-flash",
                    sources = mixedSources
                )
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Show sources")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }

            val sessionId = harness.controller.uiState.value.activeSessionId!!
            val citations = harness.controller.uiState.value.messages.last().citations
            assertEquals(
                listOf("https://developer.android.com/jetpack", "http://example.org/info"),
                citations.map { it.url }
            )

            // Switch to new chat and back: citations are restored from bounded in-memory cache.
            harness.controller.startNewChat()
            assertTrue(harness.controller.uiState.value.messages.isEmpty())
            harness.controller.selectSession(sessionId)
            awaitUntil { harness.controller.uiState.value.activeSessionId == sessionId }
            val restoredCitations = harness.controller.uiState.value.messages.last().citations
            assertEquals(2, restoredCitations.size)
            assertEquals("http://example.org/info", restoredCitations[1].url)
        } finally {
            harness.close()
        }
    }

    @Test
    fun stopGeneration_cancelsStreamKeepsPartialInMemoryAndRejectsStaleCallbacks() {
        val harness = TestHarness(deltaFlushIntervalMs = 0L)
        try {
            val started = CountDownLatch(1)
            val allowLateEvent = CountDownLatch(1)
            val lateEventFinished = CountDownLatch(1)

            harness.backend.streamHandler = { _, isCancelled, onDelta, onSources, onProviderSelected ->
                onDelta("Partial reply")
                started.countDown()
                allowLateEvent.await(2, TimeUnit.SECONDS)
                // Simulate stale provider/delta/source callbacks arriving after user stopped.
                onProviderSelected(ChatStreamEvent.ProviderSelected("stale", "StaleProvider", "stale-model", 9))
                onDelta(" STALE_TAIL")
                onSources(listOf(ResearchSource("Stale", "https://stale.example.com")))
                lateEventFinished.countDown()
                assertTrue(isCancelled())
                ChatStreamResult(ok = false, fullText = "Partial reply STALE_TAIL", errorMessage = "Cancelled")
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Long answer")
            assertTrue(started.await(2, TimeUnit.SECONDS))
            awaitUntil { harness.controller.uiState.value.messages.lastOrNull()?.text == "Partial reply" }

            harness.controller.stopGeneration()
            assertEquals(1, harness.backend.cancelChatCalls.get())
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.CANCELLED }

            allowLateEvent.countDown()
            assertTrue(lateEventFinished.await(2, TimeUnit.SECONDS))
            Thread.sleep(50L)

            val state = harness.controller.uiState.value
            val assistantMsg = state.messages.last()
            assertEquals("Partial reply", assistantMsg.text)
            assertFalse(assistantMsg.isStreaming)
            assertTrue(assistantMsg.citations.isEmpty())
            assertNull(state.activeProvider)
            // Partial output must NOT be persisted as a completed assistant message.
            assertEquals(1, harness.history.appendUserCalls.get())
            assertEquals(0, harness.history.appendAssistantCalls.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun errorRedactionAndRetry_retriesWithoutDuplicateUserMessage() {
        val harness = TestHarness()
        try {
            val attempts = AtomicInteger(0)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                if (attempts.incrementAndGet() == 1) {
                    ChatStreamResult(
                        ok = false,
                        fullText = "",
                        errorMessage = "Upstream failed with key sk-1234567890abcdefghijklmnop"
                    )
                } else {
                    onDelta("Retry succeeded")
                    ChatStreamResult(
                        ok = true,
                        fullText = "Retry succeeded",
                        providerName = "Groq",
                        model = "llama-3.3-70b"
                    )
                }
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Check retry")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.ERROR }

            val errState = harness.controller.uiState.value
            assertNotNull(errState.error)
            assertFalse(errState.error!!.message.contains("sk-1234567890"))
            assertTrue(errState.error!!.retryable)
            assertEquals(1, harness.history.appendUserCalls.get())

            harness.controller.retryLastError()
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }

            val recovered = harness.controller.uiState.value
            assertEquals(2, recovered.messages.size)
            assertEquals("Check retry", recovered.messages[0].text)
            assertEquals("Retry succeeded", recovered.messages[1].text)
            // User prompt was reused — zero duplicate user message in UI, history, or request history.
            assertEquals(1, harness.history.appendUserCalls.get())
            assertEquals(1, harness.history.appendAssistantCalls.get())
            assertTrue(harness.backend.recordedRequests[1].history.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun pausedAllowsChat_whileEmergencyStopBlocksAndCancelsActiveStream() {
        val harness = TestHarness(
            initialControl = AutomationControlSnapshot(paused = true, emergencyStopped = false, reason = "Paused")
        )
        try {
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Allowed while paused")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            assertEquals("Hello world", harness.controller.uiState.value.messages.last().text)

            val started = CountDownLatch(1)
            val unblock = CountDownLatch(1)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                onDelta("Streaming...")
                started.countDown()
                unblock.await(2, TimeUnit.SECONDS)
                ChatStreamResult(ok = false, fullText = "Streaming...", errorMessage = "Cancelled")
            }

            harness.controller.sendPrompt("Will be stopped")
            assertTrue(started.await(2, TimeUnit.SECONDS))

            harness.controlFlow.value = AutomationControlSnapshot(
                paused = true,
                emergencyStopped = true,
                reason = "Emergency Stop activated by user"
            )
            awaitUntil { harness.controller.uiState.value.error?.isEmergencyBlocked == true }
            unblock.countDown()

            val stopped = harness.controller.uiState.value
            assertTrue(harness.backend.cancelChatCalls.get() >= 1)
            assertFalse(stopped.isGenerating)
            assertTrue(stopped.error!!.isEmergencyBlocked)
            assertFalse(stopped.error!!.retryable)

            // Retry and new send must both remain blocked during Emergency Stop.
            val reqCountBefore = harness.backend.recordedRequests.size
            harness.controller.retryLastError()
            harness.controller.sendPrompt("Blocked prompt")
            Thread.sleep(50L)
            assertEquals(reqCountBefore, harness.backend.recordedRequests.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun selectSessionMidStream_cancelsActiveTurnAndPreventsBleed() {
        val harness = TestHarness(deltaFlushIntervalMs = 0L)
        try {
            val otherSession = ChatSession(
                id = "other",
                title = "Other chat",
                createdAtMs = 1L,
                updatedAtMs = 2L,
                messages = listOf(ChatMessage("m1", "user", "Existing message", 2L))
            )
            harness.history.seedSession(otherSession)

            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val lateDone = CountDownLatch(1)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                onDelta("First")
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                onDelta(" BLEED_ATTEMPT")
                lateDone.countDown()
                ChatStreamResult(ok = true, fullText = "First BLEED_ATTEMPT")
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Start in session A")
            assertTrue(started.await(2, TimeUnit.SECONDS))

            harness.controller.selectSession("other")
            awaitUntil { harness.controller.uiState.value.activeSessionId == "other" }

            release.countDown()
            assertTrue(lateDone.await(2, TimeUnit.SECONDS))
            Thread.sleep(50L)

            val state = harness.controller.uiState.value
            assertEquals("other", state.activeSessionId)
            assertEquals(1, state.messages.size)
            assertEquals("Existing message", state.messages[0].text)
            assertEquals(1, harness.backend.cancelChatCalls.get())
            assertFalse(state.isGenerating)
        } finally {
            harness.close()
        }
    }

    @Test
    fun deleteSessionMidStream_cancelsStreamAndClearsActiveState() {
        val harness = TestHarness(deltaFlushIntervalMs = 0L)
        try {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                onDelta("Working")
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                ChatStreamResult(ok = false, fullText = "Working", errorMessage = "Cancelled")
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Delete me")
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val activeId = harness.controller.uiState.value.activeSessionId!!

            harness.controller.deleteSession(activeId)
            awaitUntil { harness.controller.uiState.value.activeSessionId == null }
            release.countDown()

            val state = harness.controller.uiState.value
            assertNull(state.activeSessionId)
            assertTrue(state.messages.isEmpty())
            assertTrue(state.sessions.none { it.id == activeId })
            assertEquals(1, harness.backend.cancelChatCalls.get())
            assertEquals(1, harness.history.deleteCalls.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun persistenceFailure_keepsLiveChatAndReportsNonFatalNotice() {
        val harness = TestHarness()
        try {
            harness.history.failAppendAssistant = true
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Keep going if save fails")

            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }

            val state = harness.controller.uiState.value
            assertEquals("Hello world", state.messages.last().text)
            assertNotNull(harness.controller.persistenceNotice.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun resetForRevoke_cancelsStreamAndClearsAllInMemoryState() {
        val harness = TestHarness(deltaFlushIntervalMs = 0L)
        try {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.backend.streamHandler = { _, _, onDelta, onSources, _ ->
                onSources(listOf(ResearchSource("Ref", "https://example.com")))
                onDelta("Secret text")
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                ChatStreamResult(ok = false, fullText = "Secret text", errorMessage = "Cancelled")
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.updateDraft("Draft before revoke")
            harness.controller.sendPrompt("Active before revoke")
            assertTrue(started.await(2, TimeUnit.SECONDS))

            harness.controller.resetForRevoke()
            release.countDown()
            Thread.sleep(50L)

            val state = harness.controller.uiState.value
            assertEquals(1, harness.backend.cancelChatCalls.get())
            assertTrue(state.sessions.isEmpty())
            assertNull(state.activeSessionId)
            assertTrue(state.messages.isEmpty())
            assertEquals("", state.composer.draftText)
            assertNull(state.activeProvider)
            assertNull(state.error)
            assertFalse(state.historyLoaded)
            assertEquals(BackendHealthUiState.NOT_CONFIGURED, state.healthState)
            assertEquals(0, harness.historyCounts.lastOrNull())
        } finally {
            harness.close()
        }
    }
}
