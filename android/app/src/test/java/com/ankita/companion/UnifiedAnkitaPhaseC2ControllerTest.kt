package com.ankita.companion

import com.ankita.companion.ui.AnkitaChatController
import com.ankita.companion.ui.AnkitaChatPolicy
import com.ankita.companion.ui.AnkitaRevokeGate
import com.ankita.companion.ui.BackendHealthUiState
import com.ankita.companion.ui.ChatBackendGateway
import com.ankita.companion.ui.ChatGenerationPhase
import com.ankita.companion.ui.ChatHistoryGateway
import com.ankita.companion.ui.ChatMessageRole
import com.ankita.companion.ui.ChatResponseStyle
import com.ankita.companion.ui.RevokeExecutionOutcome
import com.ankita.companion.ui.RevokeGateState
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
        initialControl: AutomationControlSnapshot = AutomationControlSnapshot(),
        val revokeGate: AnkitaRevokeGate = AnkitaRevokeGate()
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
            onHistoryCountChanged = { historyCounts.add(it) },
            revokeGate = revokeGate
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

        val listCalls = AtomicInteger(0)
        val getCalls = AtomicInteger(0)
        val appendUserCalls = AtomicInteger(0)
        val appendAssistantCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)
        val createCalls = AtomicInteger(0)

        @Volatile
        var onCreateSession: ((String) -> Unit)? = null
        @Volatile
        var onAppendMessage: ((role: String, text: String) -> Unit)? = null
        @Volatile
        var onDeleteSession: ((String) -> Unit)? = null

        fun seedSession(session: ChatSession) = synchronized(lock) {
            sessions[session.id] = session
        }

        override fun listSessions(): List<ChatSession> {
            listCalls.incrementAndGet()
            if (failList) throw RuntimeException("Keystore read error")
            return synchronized(lock) {
                sessions.values.toList()
            }
        }

        override fun getSession(sessionId: String): ChatSession? {
            getCalls.incrementAndGet()
            if (failList) throw RuntimeException("Keystore read error")
            return synchronized(lock) { sessions[sessionId] }
        }

        override fun createSession(title: String): ChatSession {
            createCalls.incrementAndGet()
            onCreateSession?.invoke(title)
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
            onAppendMessage?.invoke(role, text)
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
            onDeleteSession?.invoke(sessionId)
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

    @Test
    fun revokeAndAwaitWrites_waitsForInFlightAppendMessageAndPreventsSubsequentWrites() {
        val harness = TestHarness()
        try {
            val enteredAppend = CountDownLatch(1)
            val releaseAppend = CountDownLatch(1)
            val clearStarted = AtomicInteger(0)
            harness.history.onAppendMessage = { role, _ ->
                if (role == "user") {
                    enteredAppend.countDown()
                    releaseAppend.await(2, TimeUnit.SECONDS)
                }
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("In-flight user write")
            assertTrue(enteredAppend.await(2, TimeUnit.SECONDS))

            val outcomeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val drained = CountDownLatch(1)
            harness.scope.launch {
                val outcome = harness.controller.executeRevoke {
                    clearStarted.incrementAndGet()
                    harness.history.clearAll()
                }
                outcomeRef.set(outcome)
                drained.countDown()
            }

            // Must still be suspended while the in-flight user appendMessage holds historyWriteMutex.
            assertFalse("executeRevoke must wait for active write", drained.await(120, TimeUnit.MILLISECONDS))
            assertEquals("clearAll must not start until active write exits", 0, clearStarted.get())
            assertFalse(harness.controller.isRevokeGateOpen())

            releaseAppend.countDown()
            assertTrue("executeRevoke must resume after write and clear finish", drained.await(2, TimeUnit.SECONDS))
            val outcome = outcomeRef.get()
            assertTrue(outcome is RevokeExecutionOutcome.Completed<*>)
            assertTrue((outcome as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertTrue(harness.controller.isRevokeGateOpen())
            Thread.sleep(50L)

            assertTrue("No stale write may repopulate history after revoke clear", harness.history.listSessions().isEmpty())
            assertEquals(0, harness.history.appendAssistantCalls.get())
            assertEquals(0, harness.backend.recordedRequests.size)
            assertNull(harness.controller.uiState.value.activeSessionId)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeAndAwaitWrites_waitsForInFlightCreateSessionAndPreventsFollowUpUserWrite() {
        val harness = TestHarness()
        try {
            val enteredCreate = CountDownLatch(1)
            val releaseCreate = CountDownLatch(1)
            val clearStarted = AtomicInteger(0)
            harness.history.onCreateSession = {
                enteredCreate.countDown()
                releaseCreate.await(2, TimeUnit.SECONDS)
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("In-flight create session")
            assertTrue(enteredCreate.await(2, TimeUnit.SECONDS))

            val outcomeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val drained = CountDownLatch(1)
            harness.scope.launch {
                val outcome = harness.controller.executeRevoke {
                    clearStarted.incrementAndGet()
                    harness.history.clearAll()
                }
                outcomeRef.set(outcome)
                drained.countDown()
            }

            assertFalse("executeRevoke must wait for in-flight createSession", drained.await(120, TimeUnit.MILLISECONDS))
            assertEquals(0, clearStarted.get())

            releaseCreate.countDown()
            assertTrue(drained.await(2, TimeUnit.SECONDS))
            val outcome = outcomeRef.get()
            assertTrue(outcome is RevokeExecutionOutcome.Completed<*>)
            assertTrue((outcome as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            Thread.sleep(50L)

            assertEquals(0, harness.history.appendUserCalls.get())
            assertEquals(0, harness.history.appendAssistantCalls.get())
            assertTrue(harness.history.listSessions().isEmpty())
            assertEquals(0, harness.backend.recordedRequests.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeAndAwaitWrites_waitsForInFlightDeleteSessionAndPreventsStaleState() {
        val harness = TestHarness()
        try {
            harness.history.seedSession(
                ChatSession(id = "s1", title = "Delete target", createdAtMs = 1L, updatedAtMs = 10L)
            )
            harness.history.seedSession(
                ChatSession(id = "s2", title = "Other session", createdAtMs = 2L, updatedAtMs = 20L)
            )

            val enteredDelete = CountDownLatch(1)
            val releaseDelete = CountDownLatch(1)
            val clearStarted = AtomicInteger(0)
            harness.history.onDeleteSession = { id ->
                if (id == "s1") {
                    enteredDelete.countDown()
                    releaseDelete.await(2, TimeUnit.SECONDS)
                }
            }

            harness.controller.deleteSession("s1")
            assertTrue(enteredDelete.await(2, TimeUnit.SECONDS))

            val outcomeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val drained = CountDownLatch(1)
            harness.scope.launch {
                val outcome = harness.controller.executeRevoke {
                    clearStarted.incrementAndGet()
                    harness.history.clearAll()
                }
                outcomeRef.set(outcome)
                drained.countDown()
            }

            assertFalse("executeRevoke must wait for in-flight deleteSession", drained.await(120, TimeUnit.MILLISECONDS))
            assertEquals(0, clearStarted.get())

            releaseDelete.countDown()
            assertTrue(drained.await(2, TimeUnit.SECONDS))
            val outcome = outcomeRef.get()
            assertTrue(outcome is RevokeExecutionOutcome.Completed<*>)
            assertTrue((outcome as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            Thread.sleep(50L)

            val state = harness.controller.uiState.value
            assertTrue("Storage must remain empty after revoke drain + clearAll", harness.history.listSessions().isEmpty())
            assertTrue("Stale delete completion must not repopulate sessions UI", state.sessions.isEmpty())
            assertFalse(state.historyLoaded)
            assertNull(harness.controller.persistenceNotice.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun normalPersistence_continuesWorkingAfterSessionSwitchStopRetryAndRevoke() {
        val harness = TestHarness(deltaFlushIntervalMs = 0L)
        try {
            val attempts = AtomicInteger(0)
            harness.backend.streamHandler = { _, _, onDelta, _, _ ->
                when (attempts.incrementAndGet()) {
                    1 -> {
                        onDelta("First answer")
                        ChatStreamResult(ok = true, fullText = "First answer", providerName = "Groq", model = "m1")
                    }
                    2 -> ChatStreamResult(ok = false, fullText = "", errorMessage = "Temporary glitch")
                    else -> {
                        onDelta("Recovered answer")
                        ChatStreamResult(ok = true, fullText = "Recovered answer", providerName = "Gemini", model = "m2")
                    }
                }
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Initial question")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val firstSessionId = harness.controller.uiState.value.activeSessionId!!

            // Switch away to a new session, fail once, retry cleanly, confirm persistence.
            harness.controller.startNewChat()
            harness.controller.sendPrompt("Second session question")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.ERROR }
            harness.controller.retryLastError()
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val secondSessionId = harness.controller.uiState.value.activeSessionId!!
            assertEquals(2, harness.history.listSessions().size)

            // Switch back to first session cleanly.
            harness.controller.selectSession(firstSessionId)
            awaitUntil { harness.controller.uiState.value.activeSessionId == firstSessionId }
            assertEquals(2, harness.controller.uiState.value.messages.size)
            assertTrue(secondSessionId != firstSessionId)

            // Execute full revoke + clearAll through the gate, then verify a fresh turn persists normally.
            val outcomeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val drained = CountDownLatch(1)
            harness.scope.launch {
                val outcome = harness.controller.executeRevoke { harness.history.clearAll() }
                outcomeRef.set(outcome)
                drained.countDown()
            }
            assertTrue(drained.await(2, TimeUnit.SECONDS))
            val outcome = outcomeRef.get()
            assertTrue(outcome is RevokeExecutionOutcome.Completed<*>)
            assertTrue((outcome as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertTrue(harness.history.listSessions().isEmpty())

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Fresh post-revoke chat")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val storedAfterRevoke = harness.history.listSessions()
            assertEquals(1, storedAfterRevoke.size)
            assertEquals(2, storedAfterRevoke[0].messages.size)
            assertEquals("Fresh post-revoke chat", storedAfterRevoke[0].messages[0].text)
            assertEquals("Recovered answer", storedAfterRevoke[0].messages[1].text)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_atomicAdmission_blocksSendMessagePromptRetryAndHistoryOpsOnRace() {
        val sharedGate = AnkitaRevokeGate()
        val harness = TestHarness(revokeGate = sharedGate)
        try {
            harness.backend.streamHandler = { _, _, _, _, _ ->
                ChatStreamResult(ok = false, fullText = "", errorMessage = "Temporary upstream error")
            }
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Initial retryable turn")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.ERROR }
            val sessionId = harness.controller.uiState.value.activeSessionId!!
            assertTrue(harness.controller.uiState.value.error!!.retryable)
            harness.controller.updateDraft("Draft while gate closes")

            // Close the gate directly to simulate Holder.beginRevoke() racing ahead of UI calls
            // while error is still retryable and draft is still populated.
            sharedGate.beginRevoke()
            assertFalse(harness.controller.isRevokeGateOpen())
            assertEquals(RevokeGateState.DRAINING_AND_CLEARING, harness.controller.revokeGateState())

            val reqsBefore = harness.backend.recordedRequests.size
            val createsBefore = harness.history.createCalls.get()
            val userAppendsBefore = harness.history.appendUserCalls.get()
            val assistantAppendsBefore = harness.history.appendAssistantCalls.get()
            val deletesBefore = harness.history.deleteCalls.get()
            val listsBefore = harness.history.listCalls.get()
            val getsBefore = harness.history.getCalls.get()

            harness.controller.sendMessage()
            harness.controller.sendPrompt("Blocked direct prompt")
            harness.controller.retryLastError()
            harness.controller.loadHistory()
            harness.controller.selectSession(sessionId)
            harness.controller.deleteSession(sessionId)
            Thread.sleep(60L)

            assertEquals(reqsBefore, harness.backend.recordedRequests.size)
            assertEquals(createsBefore, harness.history.createCalls.get())
            assertEquals(userAppendsBefore, harness.history.appendUserCalls.get())
            assertEquals(assistantAppendsBefore, harness.history.appendAssistantCalls.get())
            assertEquals(deletesBefore, harness.history.deleteCalls.get())
            assertEquals(listsBefore, harness.history.listCalls.get())
            assertEquals(getsBefore, harness.history.getCalls.get())
            assertNotNull(harness.controller.persistenceNotice.value)
            assertFalse(harness.controller.uiState.value.error!!.retryable)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_overlappingRevoke_preventsDelayedFirstClearFromDeletingNewHistory() {
        val harness = TestHarness()
        try {
            harness.history.seedSession(
                ChatSession(id = "pre", title = "Pre-revoke chat", createdAtMs = 1L, updatedAtMs = 10L)
            )
            val firstClearStarted = CountDownLatch(1)
            val releaseFirstClear = CountDownLatch(1)
            val secondClearStarted = CountDownLatch(1)
            val releaseSecondClear = CountDownLatch(1)

            val r1Outcome = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val r2Outcome = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val r1Done = CountDownLatch(1)
            val r2Done = CountDownLatch(1)

            harness.scope.launch {
                val res = harness.controller.executeRevoke {
                    firstClearStarted.countDown()
                    releaseFirstClear.await(2, TimeUnit.SECONDS)
                    harness.history.clearAll()
                }
                r1Outcome.set(res)
                r1Done.countDown()
            }
            assertTrue(firstClearStarted.await(2, TimeUnit.SECONDS))

            // Start overlapping R2 while R1 is still executing its synchronous clear.
            harness.scope.launch {
                val res = harness.controller.executeRevoke {
                    secondClearStarted.countDown()
                    releaseSecondClear.await(2, TimeUnit.SECONDS)
                    harness.history.clearAll()
                }
                r2Outcome.set(res)
                r2Done.countDown()
            }

            assertFalse("R2 clear must serialize behind R1", secondClearStarted.await(120, TimeUnit.MILLISECONDS))
            harness.controller.sendPrompt("Rejected during R1")
            assertEquals(0, harness.backend.recordedRequests.size)

            releaseFirstClear.countDown()
            assertTrue(r1Done.await(2, TimeUnit.SECONDS))
            assertTrue(r1Outcome.get() is RevokeExecutionOutcome.Superseded)

            // Wait for R2 to enter its clear; gate MUST remain closed between R1 and R2.
            assertTrue(secondClearStarted.await(2, TimeUnit.SECONDS))
            assertFalse(harness.controller.isRevokeGateOpen())
            harness.controller.sendPrompt("Rejected between R1 and R2")
            assertEquals(0, harness.backend.recordedRequests.size)

            releaseSecondClear.countDown()
            assertTrue(r2Done.await(2, TimeUnit.SECONDS))
            val completed = r2Outcome.get()
            assertTrue(completed is RevokeExecutionOutcome.Completed<*>)
            assertTrue((completed as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertTrue(harness.controller.isRevokeGateOpen())

            // New chat written after R2 must persist untouched.
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("After both revokes")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val stored = harness.history.listSessions()
            assertEquals(1, stored.size)
            assertEquals(2, stored[0].messages.size)
            assertEquals("After both revokes", stored[0].messages[0].text)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_newChatPersistsAfterSuccessfulRevokeAndClear() {
        val harness = TestHarness()
        try {
            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Before revoke")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val oldSessionId = harness.controller.uiState.value.activeSessionId!!
            assertEquals(1, harness.history.listSessions().size)

            val outcomeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val done = CountDownLatch(1)
            harness.scope.launch {
                outcomeRef.set(harness.controller.executeRevoke { harness.history.clearAll() })
                done.countDown()
            }
            assertTrue(done.await(2, TimeUnit.SECONDS))
            val outcome = outcomeRef.get()
            assertTrue(outcome is RevokeExecutionOutcome.Completed<*>)
            val completed = outcome as RevokeExecutionOutcome.Completed<Boolean>
            assertTrue(completed.historyCleared)
            assertTrue(completed.gateReopened)
            assertTrue(harness.controller.isRevokeGateOpen())
            assertTrue(harness.history.listSessions().isEmpty())

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Post-revoke fresh prompt")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            val stored = harness.history.listSessions()
            assertEquals(1, stored.size)
            assertTrue(stored[0].id != oldSessionId)
            assertEquals(2, stored[0].messages.size)
            assertEquals("Post-revoke fresh prompt", stored[0].messages[0].text)
            assertEquals("Hello world", stored[0].messages[1].text)
            assertNull(harness.controller.persistenceNotice.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_cancelledDuringDrain_keepsGateClosedAndAllowsRetry() {
        val harness = TestHarness()
        try {
            val enteredAppend = CountDownLatch(1)
            val releaseAppend = CountDownLatch(1)
            val clearCalls = AtomicInteger(0)
            harness.history.onAppendMessage = { role, _ ->
                if (role == "user") {
                    enteredAppend.countDown()
                    releaseAppend.await(2, TimeUnit.SECONDS)
                }
            }

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Hold write lock")
            assertTrue(enteredAppend.await(2, TimeUnit.SECONDS))

            val revokeJob = harness.scope.launch {
                harness.controller.executeRevoke {
                    clearCalls.incrementAndGet()
                    harness.history.clearAll()
                }
            }
            Thread.sleep(100L)
            assertFalse(harness.controller.isRevokeGateOpen())

            revokeJob.cancel()
            releaseAppend.countDown()
            awaitUntil { revokeJob.isCompleted }

            assertEquals("Cancelled drain must not invoke clearPersistentData", 0, clearCalls.get())
            assertFalse(harness.controller.isRevokeGateOpen())
            assertEquals(RevokeGateState.DRAINING_AND_CLEARING, harness.controller.revokeGateState())

            harness.controller.sendPrompt("Must stay blocked")
            Thread.sleep(40L)
            assertEquals(0, harness.backend.recordedRequests.size)

            // Retry must succeed and reopen the gate.
            val retryRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val retryDone = CountDownLatch(1)
            harness.scope.launch {
                retryRef.set(
                    harness.controller.executeRevoke {
                        clearCalls.incrementAndGet()
                        harness.history.clearAll()
                    }
                )
                retryDone.countDown()
            }
            assertTrue(retryDone.await(2, TimeUnit.SECONDS))
            val retryOutcome = retryRef.get()
            assertTrue(retryOutcome is RevokeExecutionOutcome.Completed<*>)
            assertTrue((retryOutcome as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertEquals(1, clearCalls.get())
            assertTrue(harness.controller.isRevokeGateOpen())
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_cancelledDuringPersistentClear_holdsMutexUntilExitAndFailsClosed() {
        val sharedGate = AnkitaRevokeGate()
        val harness = TestHarness(revokeGate = sharedGate)
        try {
            val clearStarted = CountDownLatch(1)
            val releaseClear = CountDownLatch(1)
            val clearExited = AtomicBoolean(false)

            val revokeJob = harness.scope.launch {
                harness.controller.executeRevoke {
                    clearStarted.countDown()
                    releaseClear.await(2, TimeUnit.SECONDS)
                    clearExited.set(true)
                    harness.history.clearAll()
                }
            }
            assertTrue(clearStarted.await(2, TimeUnit.SECONDS))

            // Cancel while synchronous clear is actively executing.
            revokeJob.cancel()

            // Probe historyWriteMutex without minting a new revoke token: it must stay blocked
            // until the synchronous clear actually exits.
            val probeFinished = CountDownLatch(1)
            harness.scope.launch {
                sharedGate.withWriteFence(
                    ioDispatcher = harness.ioDispatcher,
                    expectedEpoch = sharedGate.currentEpoch(),
                    isStillValid = { true }
                ) {
                    Unit
                }
                probeFinished.countDown()
            }

            assertFalse(
                "historyWriteMutex must remain held until synchronous clear exits",
                probeFinished.await(120, TimeUnit.MILLISECONDS)
            )

            releaseClear.countDown()
            awaitUntil { revokeJob.isCompleted }
            assertTrue(clearExited.get())
            assertTrue(probeFinished.await(2, TimeUnit.SECONDS))

            assertFalse(harness.controller.isRevokeGateOpen())
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())

            harness.controller.sendPrompt("Blocked after cancelled clear")
            Thread.sleep(40L)
            assertEquals(0, harness.backend.recordedRequests.size)

            // Subsequent retry clears and reopens the gate.
            val retryDone = CountDownLatch(1)
            val retryRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            harness.scope.launch {
                retryRef.set(harness.controller.executeRevoke { harness.history.clearAll() })
                retryDone.countDown()
            }
            assertTrue(retryDone.await(2, TimeUnit.SECONDS))
            assertTrue((retryRef.get() as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertTrue(harness.controller.isRevokeGateOpen())
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_clearFailureBooleanOrException_locksInFailedRetryRequiredUntilRetrySucceeds() {
        val harness = TestHarness()
        try {
            // Case 1: clear returns false.
            val falseRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val falseDone = CountDownLatch(1)
            harness.scope.launch {
                falseRef.set(harness.controller.executeRevoke { false })
                falseDone.countDown()
            }
            assertTrue(falseDone.await(2, TimeUnit.SECONDS))
            val falseOutcome = falseRef.get() as RevokeExecutionOutcome.Completed<Boolean>
            assertFalse(falseOutcome.historyCleared)
            assertFalse(falseOutcome.gateReopened)
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())
            harness.controller.sendPrompt("Blocked after false clear")
            assertEquals(0, harness.backend.recordedRequests.size)

            // Case 2: clear throws an exception.
            val errRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val errDone = CountDownLatch(1)
            harness.scope.launch {
                errRef.set(
                    harness.controller.executeRevoke<Boolean>(
                        clearPersistentData = { throw RuntimeException("disk full") },
                        isHistoryCleared = { it }
                    )
                )
                errDone.countDown()
            }
            assertTrue(errDone.await(2, TimeUnit.SECONDS))
            val errOutcome = errRef.get() as RevokeExecutionOutcome.Failed<*>
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, errOutcome.gateState)
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())
            harness.controller.sendPrompt("Blocked after throwing clear")
            assertEquals(0, harness.backend.recordedRequests.size)

            // Case 3: isHistoryCleared predicate throws an exception.
            val predRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val predDone = CountDownLatch(1)
            harness.scope.launch {
                predRef.set(
                    harness.controller.executeRevoke(
                        clearPersistentData = { true },
                        isHistoryCleared = { throw IllegalStateException("verify boom") }
                    )
                )
                predDone.countDown()
            }
            assertTrue(predDone.await(2, TimeUnit.SECONDS))
            assertTrue(predRef.get() is RevokeExecutionOutcome.Failed<*>)
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())

            // Case 4: retry succeeds and unlocks chat persistence.
            val okRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val okDone = CountDownLatch(1)
            harness.scope.launch {
                okRef.set(harness.controller.executeRevoke { harness.history.clearAll() })
                okDone.countDown()
            }
            assertTrue(okDone.await(2, TimeUnit.SECONDS))
            assertTrue((okRef.get() as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertEquals(RevokeGateState.OPEN, harness.controller.revokeGateState())

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Chat after recovery")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            assertEquals(1, harness.history.listSessions().size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_supersededRevoke_skipsStaleClearAndCompletion() {
        val harness = TestHarness()
        try {
            val r1Started = CountDownLatch(1)
            val r1Release = CountDownLatch(1)
            val executedClears = CopyOnWriteArrayList<String>()

            val r1Outcome = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val r2Outcome = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val r3Outcome = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)
            val allDone = CountDownLatch(3)

            harness.scope.launch {
                r1Outcome.set(
                    harness.controller.executeRevoke {
                        executedClears.add("R1")
                        r1Started.countDown()
                        r1Release.await(2, TimeUnit.SECONDS)
                        harness.history.clearAll()
                    }
                )
                allDone.countDown()
            }
            assertTrue(r1Started.await(2, TimeUnit.SECONDS))

            harness.scope.launch {
                r2Outcome.set(
                    harness.controller.executeRevoke {
                        executedClears.add("R2")
                        harness.history.clearAll()
                    }
                )
                allDone.countDown()
            }
            Thread.sleep(60L)

            harness.scope.launch {
                r3Outcome.set(
                    harness.controller.executeRevoke {
                        executedClears.add("R3")
                        harness.history.clearAll()
                    }
                )
                allDone.countDown()
            }
            Thread.sleep(60L)

            r1Release.countDown()
            assertTrue(allDone.await(3, TimeUnit.SECONDS))

            assertTrue(r1Outcome.get() is RevokeExecutionOutcome.Superseded)
            assertTrue(r2Outcome.get() is RevokeExecutionOutcome.Superseded)
            assertTrue(r3Outcome.get() is RevokeExecutionOutcome.Completed<*>)
            assertTrue((r3Outcome.get() as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertFalse("Superseded R2 must skip clearPersistentData", executedClears.contains("R2"))
            assertEquals(listOf("R1", "R3"), executedClears.toList())
            assertTrue(harness.controller.isRevokeGateOpen())
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_controllerConstructedMidRevoke_startsClosedOnSharedGate() {
        val sharedGate = AnkitaRevokeGate()
        val ticket = sharedGate.beginRevoke()
        val harness = TestHarness(revokeGate = sharedGate)
        try {
            assertFalse(harness.controller.isRevokeGateOpen())
            assertEquals(RevokeGateState.DRAINING_AND_CLEARING, harness.controller.revokeGateState())

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.loadHistory()
            harness.controller.sendPrompt("Blocked on recreated controller")
            Thread.sleep(50L)

            assertEquals(0, harness.backend.recordedRequests.size)
            assertEquals(0, harness.history.listCalls.get())
            assertNotNull(harness.controller.persistenceNotice.value)

            // Completing the authoritative ticket reopens the shared gate for the new controller.
            assertTrue(sharedGate.completeRevoke(ticket.token, persistentHistoryCleared = true))
            assertTrue(harness.controller.isRevokeGateOpen())

            harness.controller.refreshHealthState(BackendHealthUiState.ONLINE)
            harness.controller.sendPrompt("Allowed after shared gate reopens")
            awaitUntil { harness.controller.uiState.value.generationPhase == ChatGenerationPhase.COMPLETED }
            assertEquals(1, harness.history.listSessions().size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokeGate_emergencyStopIndependent_cannotBlockOrReopenRevokeGate() {
        val sharedGate = AnkitaRevokeGate()
        val harness = TestHarness(revokeGate = sharedGate)
        try {
            val clearStarted = CountDownLatch(1)
            val releaseClear = CountDownLatch(1)
            val revokeDone = CountDownLatch(1)
            val revokeRef = AtomicReference<RevokeExecutionOutcome<Boolean>?>(null)

            harness.scope.launch {
                revokeRef.set(
                    harness.controller.executeRevoke {
                        clearStarted.countDown()
                        releaseClear.await(2, TimeUnit.SECONDS)
                        harness.history.clearAll()
                    }
                )
                revokeDone.countDown()
            }
            assertTrue(clearStarted.await(2, TimeUnit.SECONDS))

            // Emergency stop must execute immediately while revoke holds both mutexes and must NOT reopen gate.
            harness.controlFlow.value = AutomationControlSnapshot(
                paused = true,
                emergencyStopped = true,
                reason = "Emergency Stop during revoke"
            )
            harness.controller.cancelForEmergencyStop()
            awaitUntil { harness.controller.uiState.value.error?.isEmergencyBlocked == true }
            assertFalse(harness.controller.isRevokeGateOpen())
            assertEquals(RevokeGateState.DRAINING_AND_CLEARING, harness.controller.revokeGateState())

            releaseClear.countDown()
            assertTrue(revokeDone.await(2, TimeUnit.SECONDS))
            assertTrue((revokeRef.get() as RevokeExecutionOutcome.Completed<Boolean>).gateReopened)
            assertTrue(harness.controller.isRevokeGateOpen())

            // Even after revoke gate reopens, Emergency Stop must continue blocking chat.
            harness.controller.sendPrompt("Still blocked by emergency stop")
            Thread.sleep(40L)
            assertEquals(0, harness.backend.recordedRequests.size)
            assertTrue(harness.controller.uiState.value.error?.isEmergencyBlocked == true)

            // Opposite case: Emergency Stop cannot reopen a FAILED_RETRY_REQUIRED gate either.
            val failDone = CountDownLatch(1)
            harness.scope.launch {
                harness.controller.executeRevoke { false }
                failDone.countDown()
            }
            assertTrue(failDone.await(2, TimeUnit.SECONDS))
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())
            harness.controlFlow.value = AutomationControlSnapshot(paused = false, emergencyStopped = false)
            harness.controller.cancelForEmergencyStop()
            assertEquals(RevokeGateState.FAILED_RETRY_REQUIRED, harness.controller.revokeGateState())
            assertFalse(harness.controller.isRevokeGateOpen())
        } finally {
            harness.close()
        }
    }
}
