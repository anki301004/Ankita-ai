package com.ankita.companion.ui

import android.content.Context
import com.ankita.companion.AnkitaApiClient
import com.ankita.companion.AutomationControlSnapshot
import com.ankita.companion.AutomationControlState
import com.ankita.companion.ChatHistoryStore
import com.ankita.companion.ChatSession
import com.ankita.companion.ChatStreamEvent
import com.ankita.companion.ChatStreamRequest
import com.ankita.companion.ChatStreamResult
import com.ankita.companion.ResearchSource
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pure-JVM backend gateway isolating [AnkitaChatController] from Android/HTTP concrete classes.
 * Intentionally matches the exact existing [AnkitaApiClient.streamChat] surface without inventing
 * non-existent events such as `Mode` / `onMode`.
 */
interface ChatBackendGateway {
    fun resolveBaseUrl(): String?
    fun cancelActiveChat(): Boolean
    fun streamChat(
        request: ChatStreamRequest,
        isCancelled: () -> Boolean = { false },
        onDelta: (String) -> Unit = {},
        onSources: (List<ResearchSource>) -> Unit = {},
        onProviderSelected: (ChatStreamEvent.ProviderSelected) -> Unit = {}
    ): ChatStreamResult
}

/**
 * Pure-JVM encrypted history gateway isolating [AnkitaChatController] from Android Context.
 * Backed by [ChatHistoryStore] (Android Keystore AES-256-GCM) in production.
 */
interface ChatHistoryGateway {
    fun listSessions(): List<ChatSession>
    fun getSession(sessionId: String): ChatSession?
    fun createSession(title: String = AnkitaChatPolicy.DEFAULT_SESSION_TITLE): ChatSession
    fun appendMessage(
        sessionId: String,
        role: String,
        text: String,
        providerName: String = "",
        model: String = "",
        source: String = "chat"
    ): ChatSession?
    fun deleteSession(sessionId: String): Boolean
    fun clearAll(): Boolean
}

/**
 * Production backend adapter backed by the shared [AnkitaApiClient].
 */
class AndroidChatBackendGateway(
    private val apiClient: AnkitaApiClient
) : ChatBackendGateway {
    override fun resolveBaseUrl(): String? = apiClient.resolveBaseUrl()

    override fun cancelActiveChat(): Boolean = apiClient.cancelActiveChat()

    override fun streamChat(
        request: ChatStreamRequest,
        isCancelled: () -> Boolean,
        onDelta: (String) -> Unit,
        onSources: (List<ResearchSource>) -> Unit,
        onProviderSelected: (ChatStreamEvent.ProviderSelected) -> Unit
    ): ChatStreamResult = apiClient.streamChat(
        request = request,
        isCancelled = isCancelled,
        onDelta = onDelta,
        onSentence = null,
        onSources = onSources,
        onProviderSelected = onProviderSelected
    )
}

/**
 * Production encrypted history adapter delegating exclusively to [ChatHistoryStore].
 * Always holds `context.applicationContext` (zero Activity Context leaks).
 */
class AndroidChatHistoryGateway(context: Context) : ChatHistoryGateway {
    private val appContext: Context = context.applicationContext

    override fun listSessions(): List<ChatSession> = ChatHistoryStore.listSessions(appContext)

    override fun getSession(sessionId: String): ChatSession? =
        ChatHistoryStore.getSession(appContext, sessionId)

    override fun createSession(title: String): ChatSession =
        ChatHistoryStore.createSession(appContext, title)

    override fun appendMessage(
        sessionId: String,
        role: String,
        text: String,
        providerName: String,
        model: String,
        source: String
    ): ChatSession? = ChatHistoryStore.appendMessage(
        context = appContext,
        sessionId = sessionId,
        role = role,
        text = text,
        providerName = providerName,
        model = model,
        source = source
    )

    override fun deleteSession(sessionId: String): Boolean =
        ChatHistoryStore.deleteSession(appContext, sessionId)

    override fun clearAll(): Boolean = ChatHistoryStore.clearAll(appContext)
}

/**
 * Lifecycle state of [AnkitaRevokeGate].
 * Transitions:
 * - `OPEN -> DRAINING_AND_CLEARING` on [AnkitaRevokeGate.beginRevoke]
 * - `DRAINING_AND_CLEARING -> OPEN` only when the *current* revoke token reports cleared & active
 * - `DRAINING_AND_CLEARING -> FAILED_RETRY_REQUIRED` on failure, exception, or cancellation
 * - `FAILED_RETRY_REQUIRED -> DRAINING_AND_CLEARING` on a subsequent revoke retry
 */
enum class RevokeGateState {
    OPEN,
    DRAINING_AND_CLEARING,
    FAILED_RETRY_REQUIRED
}

/**
 * Result of atomic operation admission against [AnkitaRevokeGate].
 */
sealed class AdmissionTicket {
    data class Admitted(val revokeEpoch: Long) : AdmissionTicket()
    data class Rejected(val gateState: RevokeGateState) : AdmissionTicket()
}

/**
 * Authoritative token/epoch issued by [AnkitaRevokeGate.beginRevoke].
 */
data class RevokeTicket(
    val token: Long,
    val epoch: Long
)

/**
 * Result of running a fenced synchronous history write through [AnkitaRevokeGate.withWriteFence].
 */
sealed class FencedWriteResult<out T> {
    data class Executed<T>(val value: T) : FencedWriteResult<T>()
    data object Skipped : FencedWriteResult<Nothing>()
}

/**
 * Outcome of [AnkitaRevokeGate.executeRevoke].
 */
sealed class RevokeExecutionOutcome<out R> {
    data class Completed<R>(
        val result: R,
        val historyCleared: Boolean,
        val gateReopened: Boolean
    ) : RevokeExecutionOutcome<R>()

    data class Failed<R>(
        val error: Throwable,
        val gateState: RevokeGateState
    ) : RevokeExecutionOutcome<R>()

    data object Superseded : RevokeExecutionOutcome<Nothing>()
}

/**
 * Single authoritative fail-closed revoke gate shared between [AnkitaChatControllerHolder] and
 * [AnkitaChatController] (including any controller instance created mid-revoke).
 *
 * Strict lock-order DAG (never invert, never invoke callbacks/IO/Job.cancel under leaf locks):
 * `revokeLifecycleMutex -> historyWriteMutex -> AnkitaChatController.stateLock -> lock`
 */
class AnkitaRevokeGate {
    // Leaf JVM monitor guarding ONLY state, revokeEpoch, and activeRevokeToken.
    private val lock = Any()
    // Outermost coroutine mutex serializing the entire drain + persistent clear lifecycle.
    private val revokeLifecycleMutex = Mutex()
    // Single authoritative coroutine mutex fencing all persistent history writes and revoke clears.
    private val historyWriteMutex = Mutex()

    private var state: RevokeGateState = RevokeGateState.OPEN
    private var revokeEpoch: Long = 0L
    private var activeRevokeToken: Long = 0L

    fun tryAdmitOperation(): AdmissionTicket = synchronized(lock) {
        if (state == RevokeGateState.OPEN) {
            AdmissionTicket.Admitted(revokeEpoch)
        } else {
            AdmissionTicket.Rejected(state)
        }
    }

    fun isEpochStillOpen(expectedEpoch: Long): Boolean = synchronized(lock) {
        state == RevokeGateState.OPEN && revokeEpoch == expectedEpoch
    }

    fun isOpen(): Boolean = synchronized(lock) {
        state == RevokeGateState.OPEN
    }

    fun currentState(): RevokeGateState = synchronized(lock) { state }

    fun currentEpoch(): Long = synchronized(lock) { revokeEpoch }

    /**
     * Immediately closes the gate (fail-closed), advances [revokeEpoch], and mints a unique
     * authoritative [RevokeTicket]. Safe to call from any thread; never blocks.
     */
    fun beginRevoke(): RevokeTicket = synchronized(lock) {
        state = RevokeGateState.DRAINING_AND_CLEARING
        revokeEpoch += 1L
        activeRevokeToken += 1L
        RevokeTicket(token = activeRevokeToken, epoch = revokeEpoch)
    }

    fun isCurrentRevokeToken(token: Long): Boolean = synchronized(lock) {
        token == activeRevokeToken
    }

    /**
     * Applies completion for [token]. Stale tokens are ignored and can never reopen the gate.
     */
    fun completeRevoke(token: Long, persistentHistoryCleared: Boolean): Boolean = synchronized(lock) {
        if (token != activeRevokeToken) return@synchronized false
        state = if (persistentHistoryCleared) {
            RevokeGateState.OPEN
        } else {
            RevokeGateState.FAILED_RETRY_REQUIRED
        }
        true
    }

    /**
     * Executes a synchronous persistent write on [ioDispatcher] guarded by [historyWriteMutex].
     * Revalidates [expectedEpoch] and [isStillValid] *inside* the mutex immediately before
     * executing [block] so cancelled or revoked writes can never slip past revoke drain or clear.
     */
    suspend fun <T> withWriteFence(
        ioDispatcher: CoroutineDispatcher,
        expectedEpoch: Long,
        isStillValid: () -> Boolean,
        block: () -> T
    ): FencedWriteResult<T> = withContext(ioDispatcher) {
        historyWriteMutex.withLock {
            if (!isEpochStillOpen(expectedEpoch) || !isStillValid()) {
                FencedWriteResult.Skipped
            } else {
                FencedWriteResult.Executed(block())
            }
        }
    }

    /**
     * Drains in-flight revoke/write work without reopening the gate. Used exclusively by the
     * deprecated [AnkitaChatController.resetForRevokeAndAwaitWrites] compatibility shim.
     */
    internal suspend fun drainWithoutReopening(
        ioDispatcher: CoroutineDispatcher,
        ticket: RevokeTicket
    ) {
        withContext(ioDispatcher) {
            revokeLifecycleMutex.withLock {
                if (!isCurrentRevokeToken(ticket.token)) return@withLock
                historyWriteMutex.withLock {
                    // Fail-closed drain barrier only; intentionally never calls completeRevoke(..., true).
                }
            }
        }
    }

    /**
     * Atomically closes the gate, runs immediate non-blocking invalidation, serializes draining
     * and synchronous [clearPersistentData] under `revokeLifecycleMutex -> historyWriteMutex`,
     * and reopens the gate ONLY if [ticket] is still authoritative, [isHistoryCleared] returned
     * `true`, and this coroutine is still active when the synchronous clear returns.
     *
     * Never wraps mutex waits in `NonCancellable`. If cancelled while waiting for either mutex,
     * the gate remains closed (`DRAINING_AND_CLEARING`). If cancelled while [clearPersistentData]
     * is executing synchronously, both mutexes remain held until it returns, after which the
     * gate transitions to `FAILED_RETRY_REQUIRED`.
     */
    suspend fun <R> executeRevoke(
        ioDispatcher: CoroutineDispatcher,
        onBeforeLockInvalidation: () -> Unit = {},
        clearPersistentData: () -> R,
        isHistoryCleared: (R) -> Boolean
    ): RevokeExecutionOutcome<R> {
        val ticket = beginRevoke()
        onBeforeLockInvalidation()

        return withContext(ioDispatcher) {
            revokeLifecycleMutex.withLock {
                if (!isCurrentRevokeToken(ticket.token)) {
                    return@withLock RevokeExecutionOutcome.Superseded
                }
                historyWriteMutex.withLock {
                    if (!isCurrentRevokeToken(ticket.token)) {
                        return@withLock RevokeExecutionOutcome.Superseded
                    }
                    val clearResult = try {
                        clearPersistentData()
                    } catch (e: CancellationException) {
                        completeRevoke(ticket.token, persistentHistoryCleared = false)
                        throw e
                    } catch (t: Throwable) {
                        completeRevoke(ticket.token, persistentHistoryCleared = false)
                        return@withLock RevokeExecutionOutcome.Failed(
                            error = t,
                            gateState = currentState()
                        )
                    }
                    val cleared = try {
                        isHistoryCleared(clearResult)
                    } catch (e: CancellationException) {
                        completeRevoke(ticket.token, persistentHistoryCleared = false)
                        throw e
                    } catch (t: Throwable) {
                        completeRevoke(ticket.token, persistentHistoryCleared = false)
                        return@withLock RevokeExecutionOutcome.Failed(
                            error = t,
                            gateState = currentState()
                        )
                    }
                    val canReopen = cleared && currentCoroutineContext().isActive
                    val applied = completeRevoke(ticket.token, persistentHistoryCleared = canReopen)
                    if (!applied) {
                        RevokeExecutionOutcome.Superseded
                    } else {
                        RevokeExecutionOutcome.Completed(
                            result = clearResult,
                            historyCleared = cleared,
                            gateReopened = canReopen
                        )
                    }
                }
            }
        }
    }
}

/**
 * Phase C2 native chat controller coordinating:
 * - Streaming SSE chat requests with ~55 ms delta coalescing
 * - Monotonic turn-token fencing against stale callbacks
 * - Provider selection / failover tracking and final result authority
 * - Bounded in-memory sanitized citations (never persisted in [ChatHistoryStore])
 * - Off-main-thread encrypted conversation history persistence
 * - `PAUSED` (chat allowed) vs `EMERGENCY_STOP` (chat blocked + active stream cancelled)
 * - Fail-closed [AnkitaRevokeGate] admission/write fencing and clean coroutine lifecycle shutdown
 */
class AnkitaChatController(
    private val scope: CoroutineScope,
    private val backend: ChatBackendGateway,
    private val history: ChatHistoryGateway,
    private val controlStateFlow: StateFlow<AutomationControlSnapshot>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val deltaFlushIntervalMs: Long = DEFAULT_DELTA_FLUSH_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val onHistoryCountChanged: (Int) -> Unit = {},
    private val revokeGate: AnkitaRevokeGate = AnkitaRevokeGate()
) {
    private val stateLock = Any()
    private val activeTurnToken = AtomicLong(0L)
    private val historyEpoch = AtomicLong(0L)
    private val shutDown = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(AnkitaChatUiState())
    val uiState: StateFlow<AnkitaChatUiState> = _uiState.asStateFlow()

    private val _persistenceNotice = MutableStateFlow<String?>(null)
    val persistenceNotice: StateFlow<String?> = _persistenceNotice.asStateFlow()

    // Guarded by stateLock. Never call backend/history/Job.cancel/callbacks while holding stateLock.
    private var activeStreamJob: Job? = null
    private var activeFlushJob: Job? = null
    private var activeHistoryJob: Job? = null
    private var emergencyObserverJob: Job? = null

    private var streamingToken: Long = -1L
    private var streamingSessionId: String? = null
    private var streamingMessageId: String? = null
    private var streamingPrompt: String = ""
    private var streamingTextBuffer: StringBuilder = StringBuilder()
    private var streamingDirty: Boolean = false
    private var streamingHasFlushedFirstToken: Boolean = false
    private var streamingLastFlushMs: Long = 0L
    private var streamingCancelledByUser: Boolean = false
    private var streamingCancelledByEmergencyStop: Boolean = false
    private var streamingInvalidated: Boolean = false
    private val streamingCitations: LinkedHashMap<String, ChatCitation> = LinkedHashMap()

    // Bounded in-memory citation cache keyed by sessionId -> messageId -> sanitized citations.
    private val citationsBySessionId: LinkedHashMap<String, LinkedHashMap<String, List<ChatCitation>>> =
        LinkedHashMap()

    init {
        startEmergencyStopObserver()
    }

    private fun startEmergencyStopObserver() {
        val observer = scope.launch {
            controlStateFlow.collect { snapshot ->
                if (!AnkitaLayoutPolicy.canUseAiChat(snapshot)) {
                    handleEmergencyStopTriggered(snapshot)
                }
            }
        }
        val shouldCancelObserver = synchronized(stateLock) {
            if (shutDown.get()) {
                true
            } else {
                emergencyObserverJob = observer
                false
            }
        }
        if (shouldCancelObserver) {
            observer.cancel()
        }
    }

    fun refreshHealthState(healthState: BackendHealthUiState) {
        if (shutDown.get()) return
        _uiState.update { current ->
            if (current.healthState == healthState) current else current.copy(healthState = healthState)
        }
    }

    fun updateDraft(text: String) {
        if (shutDown.get()) return
        _uiState.update { current ->
            current.copy(composer = current.composer.copy(draftText = text))
        }
    }

    fun setResponseStyle(style: ChatResponseStyle) {
        if (shutDown.get()) return
        _uiState.update { current ->
            current.copy(composer = current.composer.copy(responseStyle = style))
        }
    }

    fun setLiveWebSearch(enabled: Boolean) {
        if (shutDown.get()) return
        _uiState.update { current ->
            current.copy(composer = current.composer.copy(liveWebSearch = enabled))
        }
    }

    fun setLowDataMode(enabled: Boolean) {
        if (shutDown.get()) return
        _uiState.update { current ->
            current.copy(composer = current.composer.copy(lowDataMode = enabled))
        }
    }

    fun setShowHistoryPaneOnCompact(show: Boolean) {
        if (shutDown.get()) return
        _uiState.update { current ->
            if (current.showHistoryPaneOnCompact == show) current
            else current.copy(showHistoryPaneOnCompact = show)
        }
    }

    fun clearError() {
        if (shutDown.get()) return
        _uiState.update { current ->
            if (current.error == null) current else current.copy(error = null)
        }
    }

    fun loadHistory() {
        if (shutDown.get()) return
        var admittedEpoch = -1L
        var epoch = -1L
        var rejectedState: RevokeGateState? = null
        val prevJob = synchronized(stateLock) {
            if (shutDown.get()) return
            when (val ticket = revokeGate.tryAdmitOperation()) {
                is AdmissionTicket.Admitted -> {
                    admittedEpoch = ticket.revokeEpoch
                    epoch = historyEpoch.incrementAndGet()
                    activeHistoryJob
                }
                is AdmissionTicket.Rejected -> {
                    rejectedState = ticket.gateState
                    null
                }
            }
        }
        rejectedState?.let { gateState ->
            _persistenceNotice.value = noticeForRejectedGate(gateState)
            return
        }
        prevJob?.cancel()

        val job = scope.launch {
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                return@launch
            }
            val loadResult = runCatching {
                withContext(ioDispatcher) {
                    if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                        return@withContext null
                    }
                    history.listSessions()
                        .sortedByDescending { it.updatedAtMs }
                        .map { ChatSessionSummary.fromStoredSession(it) }
                }
            }
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                return@launch
            }
            loadResult.onSuccess { summaries ->
                if (summaries == null) return@onSuccess
                _uiState.update { current ->
                    current.copy(
                        sessions = summaries,
                        historyLoaded = true
                    )
                }
                _persistenceNotice.value = null
                notifyHistoryCountSafe(summaries.size)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update { current -> current.copy(historyLoaded = true) }
                _persistenceNotice.value = NOTICE_HISTORY_LOAD_FAILED
            }
        }
        val shouldCancelNewJob = synchronized(stateLock) {
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                true
            } else {
                activeHistoryJob = job
                false
            }
        }
        if (shouldCancelNewJob) {
            job.cancel()
        }
    }

    fun sendMessage() {
        if (shutDown.get()) return
        val current = _uiState.value
        dispatchPrompt(
            rawPrompt = current.composer.draftText,
            responseStyleOverride = null,
            reuseTrailingUserMessage = false
        )
    }

    fun sendPrompt(prompt: String, responseStyle: ChatResponseStyle? = null) {
        if (shutDown.get()) return
        dispatchPrompt(
            rawPrompt = prompt,
            responseStyleOverride = responseStyle,
            reuseTrailingUserMessage = false
        )
    }

    fun retryLastError() {
        if (shutDown.get()) return
        val current = _uiState.value
        val control = controlStateFlow.value
        if (!AnkitaLayoutPolicy.canUseAiChat(control)) {
            handleEmergencyStopTriggered(control)
            return
        }
        if (!AnkitaChatPolicy.shouldShowRetry(current, control)) return
        val failedPrompt = current.error?.failedPrompt?.trim().orEmpty()
        if (failedPrompt.isEmpty()) return

        val reuseLastUser = shouldReuseTrailingUserMessage(current.messages, failedPrompt)
        dispatchPrompt(
            rawPrompt = failedPrompt,
            responseStyleOverride = null,
            reuseTrailingUserMessage = reuseLastUser
        )
    }

    fun stopGeneration() {
        if (shutDown.get()) return
        val cancelInfo = synchronized(stateLock) {
            if (streamingToken < 0L || streamingInvalidated || streamingCancelledByUser || streamingCancelledByEmergencyStop) {
                return@synchronized null
            }
            streamingCancelledByUser = true
            val token = streamingToken
            val jobToCancel = activeStreamJob
            val flushToCancel = activeFlushJob
            activeFlushJob = null
            activeStreamJob = null
            val flushedText = flushBufferedTextLocked(token = token, force = true, nextPhase = null)
            CancelSnapshot(
                token = token,
                sessionId = streamingSessionId,
                messageId = streamingMessageId,
                streamJob = jobToCancel,
                flushJob = flushToCancel,
                flushedText = flushedText
            )
        } ?: return

        cancelInfo.flushJob?.cancel()
        // Normal user stop cancels only the active chat request, never health or provider calls.
        runCatching { backend.cancelActiveChat() }
        cancelInfo.streamJob?.cancel()

        // Advance turn token so any late callback racing with cancellation is rejected.
        activeTurnToken.incrementAndGet()
        synchronized(stateLock) {
            clearActiveStreamBookkeepingLocked()
        }

        _uiState.update { current ->
            val withFlushed = applyFlushedTextIfMatching(
                state = current,
                sessionId = cancelInfo.sessionId,
                messageId = cancelInfo.messageId,
                text = cancelInfo.flushedText,
                nextPhase = null
            )
            AnkitaChatPolicy.applyGenerationCancelled(withFlushed)
        }
    }

    fun startNewChat() {
        if (shutDown.get()) return
        historyEpoch.incrementAndGet()
        invalidateActiveStream(cancelBackend = true)
        _uiState.update { current ->
            current.copy(
                activeSessionId = null,
                activeSessionTitle = AnkitaChatPolicy.DEFAULT_SESSION_TITLE,
                messages = emptyList(),
                streamingMessageId = null,
                generationPhase = ChatGenerationPhase.IDLE,
                activeProvider = null,
                error = null
            )
        }
    }

    fun selectSession(sessionId: String) {
        if (shutDown.get()) return
        val cleanId = sessionId.trim()
        if (cleanId.isEmpty()) return
        var admittedEpoch = -1L
        var epoch = -1L
        var rejectedState: RevokeGateState? = null
        val prevHistoryJob = synchronized(stateLock) {
            if (shutDown.get()) return
            when (val ticket = revokeGate.tryAdmitOperation()) {
                is AdmissionTicket.Admitted -> {
                    admittedEpoch = ticket.revokeEpoch
                    epoch = historyEpoch.incrementAndGet()
                    activeHistoryJob
                }
                is AdmissionTicket.Rejected -> {
                    rejectedState = ticket.gateState
                    null
                }
            }
        }
        rejectedState?.let { gateState ->
            _persistenceNotice.value = noticeForRejectedGate(gateState)
            return
        }
        invalidateActiveStream(cancelBackend = true)
        prevHistoryJob?.cancel()

        val job = scope.launch {
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                return@launch
            }
            val loadedResult = runCatching {
                withContext(ioDispatcher) {
                    if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                        return@withContext null to true
                    }
                    history.getSession(cleanId) to false
                }
            }
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                return@launch
            }
            loadedResult.onSuccess { (session, skipped) ->
                if (skipped) return@onSuccess
                if (session == null) {
                    _persistenceNotice.value = NOTICE_SESSION_NOT_FOUND
                    return@onSuccess
                }
                val cachedCitations = synchronized(stateLock) {
                    citationsBySessionId[session.id]?.mapValues { it.value.toList() }.orEmpty()
                }
                val uiMessages = session.messages.map { stored ->
                    val sanitized = cachedCitations[stored.id].orEmpty()
                    ChatUiMessage.fromStoredMessage(stored, citations = sanitized)
                }
                _uiState.update { current ->
                    current.copy(
                        activeSessionId = session.id,
                        activeSessionTitle = AnkitaChatPolicy.deriveSessionTitle(session.title),
                        messages = uiMessages,
                        streamingMessageId = null,
                        generationPhase = ChatGenerationPhase.IDLE,
                        error = null,
                        showHistoryPaneOnCompact = false
                    )
                }
                _persistenceNotice.value = null
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _persistenceNotice.value = NOTICE_HISTORY_LOAD_FAILED
            }
        }
        val shouldCancelNewJob = synchronized(stateLock) {
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                true
            } else {
                activeHistoryJob = job
                false
            }
        }
        if (shouldCancelNewJob) {
            job.cancel()
        }
    }

    fun deleteSession(sessionId: String) {
        if (shutDown.get()) return
        val cleanId = sessionId.trim()
        if (cleanId.isEmpty()) return
        var admittedEpoch = -1L
        var epoch = -1L
        var shouldCancelActive = false
        var rejectedState: RevokeGateState? = null
        val prevHistoryJob = synchronized(stateLock) {
            if (shutDown.get()) return
            when (val ticket = revokeGate.tryAdmitOperation()) {
                is AdmissionTicket.Admitted -> {
                    admittedEpoch = ticket.revokeEpoch
                    shouldCancelActive = streamingSessionId == cleanId || _uiState.value.activeSessionId == cleanId
                    epoch = historyEpoch.incrementAndGet()
                    activeHistoryJob
                }
                is AdmissionTicket.Rejected -> {
                    rejectedState = ticket.gateState
                    null
                }
            }
        }
        rejectedState?.let { gateState ->
            _persistenceNotice.value = noticeForRejectedGate(gateState)
            return
        }
        if (shouldCancelActive) {
            invalidateActiveStream(cancelBackend = true)
        }
        prevHistoryJob?.cancel()

        val job = scope.launch {
            val deleteResult = runCatching {
                revokeGate.withWriteFence(
                    ioDispatcher = ioDispatcher,
                    expectedEpoch = admittedEpoch,
                    isStillValid = { !shutDown.get() && epoch == historyEpoch.get() }
                ) {
                    val deleted = history.deleteSession(cleanId)
                    val remaining = if (deleted) {
                        history.listSessions()
                            .sortedByDescending { it.updatedAtMs }
                            .map { ChatSessionSummary.fromStoredSession(it) }
                    } else {
                        null
                    }
                    deleted to remaining
                }
            }
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                return@launch
            }
            deleteResult.onSuccess { fenced ->
                val (deleted, remaining) = when (fenced) {
                    FencedWriteResult.Skipped -> return@onSuccess
                    is FencedWriteResult.Executed -> fenced.value
                }
                if (!deleted || remaining == null) {
                    _persistenceNotice.value = NOTICE_SESSION_DELETE_FAILED
                    return@onSuccess
                }
                synchronized(stateLock) {
                    citationsBySessionId.remove(cleanId)
                }
                _uiState.update { current ->
                    val deletingActive = current.activeSessionId == cleanId
                    current.copy(
                        sessions = remaining,
                        activeSessionId = if (deletingActive) null else current.activeSessionId,
                        activeSessionTitle = if (deletingActive) {
                            AnkitaChatPolicy.DEFAULT_SESSION_TITLE
                        } else {
                            current.activeSessionTitle
                        },
                        messages = if (deletingActive) emptyList() else current.messages,
                        streamingMessageId = if (deletingActive) null else current.streamingMessageId,
                        generationPhase = if (deletingActive) ChatGenerationPhase.IDLE else current.generationPhase,
                        error = if (deletingActive) null else current.error
                    )
                }
                _persistenceNotice.value = null
                notifyHistoryCountSafe(remaining.size)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _persistenceNotice.value = NOTICE_SESSION_DELETE_FAILED
            }
        }
        val shouldCancelNewJob = synchronized(stateLock) {
            if (shutDown.get() || epoch != historyEpoch.get() || !revokeGate.isEpochStillOpen(admittedEpoch)) {
                true
            } else {
                activeHistoryJob = job
                false
            }
        }
        if (shouldCancelNewJob) {
            job.cancel()
        }
    }

    fun isRevokeGateOpen(): Boolean = revokeGate.isOpen()

    fun revokeGateState(): RevokeGateState = revokeGate.currentState()

    fun cancelForEmergencyStop() {
        if (shutDown.get()) return
        handleEmergencyStopTriggered(controlStateFlow.value)
    }

    /**
     * Immediately closes the shared fail-closed [revokeGate], invalidates active chat/history
     * work, and clears **in-memory** controller state.
     *
     * Contract:
     * - **Non-blocking & fail-closed**: Never blocks the calling (Android Main) thread and does
     *   **not** erase persistent encrypted history in [ChatHistoryStore] or auto-reopen the gate.
     * - Advances the gate revoke token/epoch, [historyEpoch], and [activeTurnToken] so zero new
     *   backend requests or history operations can be admitted.
     * - Does **not** wait for a persistence write that has already entered `historyWriteMutex`.
     *   Async revoke callers that invoke `ChatHistoryStore.clearAll()` MUST use [executeRevoke]
     *   so draining and persistent erasure remain serialized under the gate lifecycle mutex.
     */
    fun resetForRevoke() {
        revokeGate.beginRevoke()
        invalidateAfterGateClosed()
    }

    /**
     * Executes the complete fail-closed revoke lifecycle: closes [revokeGate], invalidates active
     * in-memory work, drains any in-flight history write, runs synchronous [clearPersistentData]
     * while holding both revoke lifecycle and write-fence mutexes, and reopens the gate ONLY when
     * this revoke token is still current, [isHistoryCleared] returns `true`, and this coroutine
     * remains active.
     */
    suspend fun <R> executeRevoke(
        clearPersistentData: () -> R,
        isHistoryCleared: (R) -> Boolean
    ): RevokeExecutionOutcome<R> = revokeGate.executeRevoke(
        ioDispatcher = ioDispatcher,
        onBeforeLockInvalidation = { invalidateAfterGateClosed() },
        clearPersistentData = clearPersistentData,
        isHistoryCleared = isHistoryCleared
    )

    suspend fun executeRevoke(
        clearPersistentHistory: () -> Boolean
    ): RevokeExecutionOutcome<Boolean> = executeRevoke(
        clearPersistentData = clearPersistentHistory,
        isHistoryCleared = { it }
    )

    /**
     * Compatibility shim that closes [revokeGate], invalidates in-memory state, and suspends
     * until any already-entered persistent write finishes — **without** reopening the gate.
     * Callers must migrate to [executeRevoke] so persistent clearing runs inside the gate.
     */
    @Deprecated(
        message = "Use executeRevoke() so the fail-closed revoke gate spans drain and persistent clear.",
        replaceWith = ReplaceWith("executeRevoke(clearPersistentData, isHistoryCleared)")
    )
    suspend fun resetForRevokeAndAwaitWrites() {
        val ticket = revokeGate.beginRevoke()
        invalidateAfterGateClosed()
        revokeGate.drainWithoutReopening(ioDispatcher, ticket)
    }

    internal fun invalidateAfterGateClosed() {
        historyEpoch.incrementAndGet()
        val jobsToCancel = invalidateActiveStreamLockedAndReturnJobs(
            cancelBackend = false,
            emergencyStop = false
        )
        val historyJob = synchronized(stateLock) {
            citationsBySessionId.clear()
            val h = activeHistoryJob
            activeHistoryJob = null
            h
        }
        historyJob?.cancel()
        jobsToCancel.flushJob?.cancel()
        if (jobsToCancel.hadStream) {
            runCatching { backend.cancelActiveChat() }
        }
        jobsToCancel.streamJob?.cancel()

        _uiState.value = AnkitaChatUiState(
            healthState = BackendHealthUiState.NOT_CONFIGURED,
            historyLoaded = false
        )
        _persistenceNotice.value = null
        notifyHistoryCountSafe(0)
    }

    fun shutdown() {
        if (!shutDown.compareAndSet(false, true)) return
        activeTurnToken.incrementAndGet()
        historyEpoch.incrementAndGet()
        val jobs = synchronized(stateLock) {
            val stream = activeStreamJob
            val flush = activeFlushJob
            val hist = activeHistoryJob
            val observer = emergencyObserverJob
            activeStreamJob = null
            activeFlushJob = null
            activeHistoryJob = null
            emergencyObserverJob = null
            clearActiveStreamBookkeepingLocked()
            citationsBySessionId.clear()
            ShutdownJobs(stream, flush, hist, observer)
        }
        jobs.observerJob?.cancel()
        jobs.historyJob?.cancel()
        jobs.flushJob?.cancel()
        if (jobs.streamJob != null) {
            runCatching { backend.cancelActiveChat() }
        }
        jobs.streamJob?.cancel()
    }

    private fun dispatchPrompt(
        rawPrompt: String,
        responseStyleOverride: ChatResponseStyle?,
        reuseTrailingUserMessage: Boolean
    ) {
        val initialControl = controlStateFlow.value
        if (!AnkitaLayoutPolicy.canUseAiChat(initialControl)) {
            handleEmergencyStopTriggered(initialControl)
            return
        }
        if (_uiState.value.isGenerating) return

        val trimmedPrompt = rawPrompt.trim()
        if (trimmedPrompt.isEmpty() || trimmedPrompt.length > AnkitaChatPolicy.MAX_DRAFT_CHARS) {
            val prelim = AnkitaChatPolicy.evaluateSendEligibility(
                draftText = rawPrompt,
                controlState = initialControl,
                healthState = _uiState.value.healthState,
                isGenerating = _uiState.value.isGenerating,
                hasConfiguredBaseUrl = _uiState.value.healthState != BackendHealthUiState.NOT_CONFIGURED
            )
            if (!prelim.allowed && prelim.reason != ChatBlockReason.BACKEND_NOT_CONFIGURED) {
                _uiState.update { current ->
                    current.copy(
                        error = ChatErrorState.create(
                            rawMessage = prelim.message,
                            failedPrompt = trimmedPrompt,
                            retryable = false,
                            isEmergencyBlocked = prelim.reason == ChatBlockReason.EMERGENCY_STOP
                        )
                    )
                }
                return
            }
        }

        // Reserve a monotonic turn token and atomically admit against revokeGate strictly under
        // stateLock so rejected operations or double-taps cannot invalidate streams or start work.
        var token = -1L
        var opRevokeEpoch = -1L
        var rejectedState: RevokeGateState? = null
        val prevJobs = synchronized(stateLock) {
            if (shutDown.get()) return
            if (activeStreamJob?.isActive == true || streamingToken >= 0L) {
                return
            }
            when (val ticket = revokeGate.tryAdmitOperation()) {
                is AdmissionTicket.Admitted -> {
                    token = activeTurnToken.incrementAndGet()
                    opRevokeEpoch = ticket.revokeEpoch
                    streamingToken = token
                    streamingSessionId = _uiState.value.activeSessionId
                    streamingMessageId = null
                    streamingPrompt = trimmedPrompt
                    streamingTextBuffer = StringBuilder()
                    streamingDirty = false
                    streamingHasFlushedFirstToken = false
                    streamingLastFlushMs = 0L
                    streamingCancelledByUser = false
                    streamingCancelledByEmergencyStop = false
                    streamingInvalidated = false
                    streamingCitations.clear()
                    val prevFlush = activeFlushJob
                    activeFlushJob = null
                    val prevStream = activeStreamJob
                    prevStream to prevFlush
                }
                is AdmissionTicket.Rejected -> {
                    rejectedState = ticket.gateState
                    null
                }
            }
        }
        rejectedState?.let { gateState ->
            emitRevokeRejectedError(gateState, trimmedPrompt)
            return
        }
        prevJobs?.second?.cancel()
        prevJobs?.first?.cancel()

        val styleToUse = responseStyleOverride ?: _uiState.value.composer.responseStyle
        val liveWebSearch = _uiState.value.composer.liveWebSearch
        val lowDataMode = _uiState.value.composer.lowDataMode
        val activeMode = _uiState.value.activeMode

        val streamJob = scope.launch {
            try {
                if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch

                // Step 1: Resolve configured backend URL off main thread.
                val configuredBaseUrl = runCatching {
                    withContext(ioDispatcher) { backend.resolveBaseUrl() }
                }.getOrNull()

                if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch

                val controlBeforeSend = controlStateFlow.value
                if (!AnkitaLayoutPolicy.canUseAiChat(controlBeforeSend)) {
                    handleEmergencyStopTriggered(controlBeforeSend)
                    return@launch
                }

                val hasBaseUrl = !configuredBaseUrl.isNullOrBlank()
                val currentHealth = _uiState.value.healthState
                val effectiveHealth = when {
                    !hasBaseUrl -> BackendHealthUiState.NOT_CONFIGURED
                    currentHealth == BackendHealthUiState.NOT_CONFIGURED -> BackendHealthUiState.CHECKING
                    else -> currentHealth
                }
                val eligibility = AnkitaChatPolicy.evaluateSendEligibility(
                    draftText = rawPrompt,
                    controlState = controlBeforeSend,
                    healthState = effectiveHealth,
                    isGenerating = false,
                    hasConfiguredBaseUrl = hasBaseUrl
                )
                if (!eligibility.allowed) {
                    synchronized(stateLock) {
                        if (streamingToken == token) clearActiveStreamBookkeepingLocked()
                    }
                    _uiState.update { current ->
                        current.copy(
                            healthState = effectiveHealth,
                            generationPhase = if (eligibility.reason == ChatBlockReason.BACKEND_NOT_CONFIGURED) {
                                ChatGenerationPhase.IDLE
                            } else {
                                current.generationPhase
                            },
                            error = ChatErrorState.create(
                                rawMessage = eligibility.message,
                                failedPrompt = trimmedPrompt,
                                retryable = false,
                                isEmergencyBlocked = eligibility.reason == ChatBlockReason.EMERGENCY_STOP
                            )
                        )
                    }
                    return@launch
                }

                // Step 2: Resolve/create session & prepare non-duplicated conversation history.
                val snapshotBefore = _uiState.value
                val messagesForHistory = if (reuseTrailingUserMessage) {
                    trimTrailingFailedTurnAndUser(snapshotBefore.messages, trimmedPrompt)
                } else {
                    snapshotBefore.messages
                }
                val historyTurns = AnkitaChatPolicy.buildHistoryTurns(messagesForHistory)
                val derivedTitle = AnkitaChatPolicy.deriveSessionTitle(trimmedPrompt)

                var resolvedSessionId = snapshotBefore.activeSessionId
                var resolvedSessionTitle = snapshotBefore.activeSessionTitle
                var persistedNotice: String? = null
                var persistedSessions: List<ChatSessionSummary>? = null

                if (resolvedSessionId == null) {
                    val createdResult = runCatching {
                        revokeGate.withWriteFence(
                            ioDispatcher = ioDispatcher,
                            expectedEpoch = opRevokeEpoch,
                            isStillValid = { isTurnStillValid(token) }
                        ) {
                            history.createSession(derivedTitle)
                        }
                    }
                    if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch
                    createdResult.onSuccess { fenced ->
                        val created = when (fenced) {
                            FencedWriteResult.Skipped -> return@launch
                            is FencedWriteResult.Executed -> fenced.value
                        }
                        resolvedSessionId = created.id
                        resolvedSessionTitle = AnkitaChatPolicy.deriveSessionTitle(created.title)
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        resolvedSessionId = idGenerator()
                        resolvedSessionTitle = derivedTitle
                        persistedNotice = NOTICE_HISTORY_SAVE_FAILED
                    }
                } else if (snapshotBefore.messages.isEmpty()) {
                    resolvedSessionTitle = derivedTitle
                }

                val sessionId = resolvedSessionId ?: idGenerator()
                var userUiMessage = ChatUiMessage(
                    id = idGenerator(),
                    role = ChatMessageRole.USER,
                    text = trimmedPrompt,
                    timestampMs = clockMs(),
                    source = ChatMessageSource.CHAT
                )

                // Step 3: Persist user message on Dispatchers.IO unless retrying an already-present prompt.
                if (!reuseTrailingUserMessage) {
                    val persistUserResult = runCatching {
                        revokeGate.withWriteFence(
                            ioDispatcher = ioDispatcher,
                            expectedEpoch = opRevokeEpoch,
                            isStillValid = { isTurnStillValid(token) }
                        ) {
                            val updated = history.appendMessage(
                                sessionId = sessionId,
                                role = ChatMessageRole.USER.wireValue,
                                text = trimmedPrompt,
                                source = ChatMessageSource.CHAT.wireValue
                            )
                            val summaries = if (updated != null) {
                                history.listSessions()
                                    .sortedByDescending { it.updatedAtMs }
                                    .map { ChatSessionSummary.fromStoredSession(it) }
                            } else {
                                null
                            }
                            updated to summaries
                        }
                    }
                    if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch
                    persistUserResult.onSuccess { fenced ->
                        val (updatedSession, summaries) = when (fenced) {
                            FencedWriteResult.Skipped -> return@launch
                            is FencedWriteResult.Executed -> fenced.value
                        }
                        if (updatedSession == null) {
                            persistedNotice = NOTICE_HISTORY_SAVE_FAILED
                        } else {
                            updatedSession.messages.lastOrNull { it.role == ChatMessageRole.USER.wireValue }?.let { stored ->
                                userUiMessage = ChatUiMessage.fromStoredMessage(stored)
                            }
                            resolvedSessionTitle = AnkitaChatPolicy.deriveSessionTitle(updatedSession.title)
                            persistedSessions = summaries
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        persistedNotice = NOTICE_HISTORY_SAVE_FAILED
                    }
                }

                if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch
                if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) {
                    handleEmergencyStopTriggered(controlStateFlow.value)
                    return@launch
                }

                val placeholderId = idGenerator()
                val placeholderMessage = ChatUiMessage(
                    id = placeholderId,
                    role = ChatMessageRole.ASSISTANT,
                    text = "",
                    timestampMs = clockMs(),
                    source = ChatMessageSource.CHAT,
                    isStreaming = true
                )

                synchronized(stateLock) {
                    if (streamingToken != token || streamingInvalidated || streamingCancelledByUser || streamingCancelledByEmergencyStop) {
                        return@launch
                    }
                    streamingSessionId = sessionId
                    streamingMessageId = placeholderId
                }

                _uiState.update { current ->
                    val baseMessages = if (reuseTrailingUserMessage) {
                        dropTrailingErrorAssistant(current.messages)
                    } else {
                        current.messages + userUiMessage
                    }
                    current.copy(
                        sessions = persistedSessions ?: current.sessions,
                        activeSessionId = sessionId,
                        activeSessionTitle = resolvedSessionTitle,
                        messages = baseMessages + placeholderMessage,
                        streamingMessageId = placeholderId,
                        generationPhase = ChatGenerationPhase.CONNECTING,
                        composer = current.composer.copy(
                            draftText = "",
                            responseStyle = styleToUse
                        ),
                        error = null,
                        healthState = effectiveHealth
                    )
                }
                if (persistedNotice != null) {
                    _persistenceNotice.value = persistedNotice
                } else if (persistedSessions != null) {
                    _persistenceNotice.value = null
                    notifyHistoryCountSafe(persistedSessions!!.size)
                }

                // Step 4: Execute SSE streaming on ioDispatcher with stale-callback fencing.
                val request = ChatStreamRequest(
                    message = trimmedPrompt,
                    history = historyTurns,
                    activeMode = activeMode,
                    responseStyle = styleToUse.apiValue,
                    liveWebSearch = liveWebSearch,
                    lowDataMode = lowDataMode
                )

                if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) return@launch

                val streamResult = withContext(ioDispatcher) {
                    if (!isTurnStillValid(token) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) {
                        return@withContext null
                    }
                    backend.streamChat(
                        request = request,
                        isCancelled = {
                            !isTurnStillValid(token) ||
                                !revokeGate.isEpochStillOpen(opRevokeEpoch) ||
                                !AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)
                        },
                        onDelta = { delta ->
                            handleStreamDelta(token, sessionId, placeholderId, delta)
                        },
                        onSources = { sources ->
                            handleStreamSources(token, sessionId, placeholderId, sources)
                        },
                        onProviderSelected = { evt ->
                            handleProviderSelected(token, sessionId, evt)
                        }
                    )
                }

                // Stop any pending coalescing flush job before finalizing.
                val finalBuffered = synchronized(stateLock) {
                    val flush = activeFlushJob
                    activeFlushJob = null
                    val stillMatches = streamingToken == token &&
                        !streamingInvalidated &&
                        !streamingCancelledByUser &&
                        !streamingCancelledByEmergencyStop &&
                        streamingSessionId == sessionId
                    flush to (if (stillMatches) streamingTextBuffer.toString() else null)
                }
                finalBuffered.first?.cancel()

                if (streamResult == null) return@launch
                if (!isTurnStillValid(token, expectedSessionId = sessionId) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) {
                    return@launch
                }

                val controlAfterStream = controlStateFlow.value
                if (!AnkitaLayoutPolicy.canUseAiChat(controlAfterStream)) {
                    handleEmergencyStopTriggered(controlAfterStream)
                    return@launch
                }

                if (streamResult.ok && streamResult.fullText.isNotBlank()) {
                    finalizeSuccess(
                        token = token,
                        opRevokeEpoch = opRevokeEpoch,
                        sessionId = sessionId,
                        placeholderId = placeholderId,
                        result = streamResult
                    )
                } else if (streamResult.errorMessage.equals("Cancelled", ignoreCase = true)) {
                    synchronized(stateLock) {
                        if (streamingToken == token) clearActiveStreamBookkeepingLocked()
                    }
                    _uiState.update { current ->
                        val withFlushed = applyFlushedTextIfMatching(
                            state = current,
                            sessionId = sessionId,
                            messageId = placeholderId,
                            text = finalBuffered.second,
                            nextPhase = null
                        )
                        AnkitaChatPolicy.applyGenerationCancelled(withFlushed)
                    }
                } else {
                    synchronized(stateLock) {
                        if (streamingToken == token) clearActiveStreamBookkeepingLocked()
                    }
                    _uiState.update { current ->
                        val withFlushed = applyFlushedTextIfMatching(
                            state = current,
                            sessionId = sessionId,
                            messageId = placeholderId,
                            text = finalBuffered.second,
                            nextPhase = null
                        )
                        AnkitaChatPolicy.applyGenerationError(
                            state = withFlushed,
                            rawError = streamResult.errorMessage,
                            failedPrompt = trimmedPrompt,
                            controlState = controlAfterStream
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTurnStillValid(token)) return@launch
                val controlOnErr = controlStateFlow.value
                synchronized(stateLock) {
                    if (streamingToken == token) clearActiveStreamBookkeepingLocked()
                }
                _uiState.update { current ->
                    AnkitaChatPolicy.applyGenerationError(
                        state = current,
                        rawError = e.message,
                        failedPrompt = trimmedPrompt,
                        controlState = controlOnErr
                    )
                }
            } finally {
                val flushToCancel = synchronized(stateLock) {
                    if (streamingToken == token) {
                        val f = activeFlushJob
                        activeFlushJob = null
                        activeStreamJob = null
                        clearActiveStreamBookkeepingLocked()
                        f
                    } else {
                        null
                    }
                }
                flushToCancel?.cancel()
            }
        }

        val shouldCancelNewStream = synchronized(stateLock) {
            if (!shutDown.get() && streamingToken == token && revokeGate.isEpochStillOpen(opRevokeEpoch)) {
                activeStreamJob = streamJob
                false
            } else {
                true
            }
        }
        if (shouldCancelNewStream) {
            streamJob.cancel()
        }
    }

    private fun handleStreamDelta(
        token: Long,
        sessionId: String,
        messageId: String,
        delta: String
    ) {
        if (delta.isEmpty()) return
        if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) return
        if (!isTurnStillValid(token, expectedSessionId = sessionId)) return

        val action = synchronized(stateLock) {
            if (shutDown.get() ||
                streamingToken != token ||
                streamingInvalidated ||
                streamingCancelledByUser ||
                streamingCancelledByEmergencyStop ||
                streamingSessionId != sessionId ||
                streamingMessageId != messageId
            ) {
                return@synchronized null
            }
            streamingTextBuffer.append(delta)
            streamingDirty = true
            val now = clockMs()
            val flushImmediately = !streamingHasFlushedFirstToken ||
                deltaFlushIntervalMs <= 0L ||
                (now - streamingLastFlushMs) >= deltaFlushIntervalMs

            if (flushImmediately) {
                streamingHasFlushedFirstToken = true
                streamingLastFlushMs = now
                streamingDirty = false
                DeltaAction.FlushNow(streamingTextBuffer.toString())
            } else if (activeFlushJob?.isActive != true) {
                val waitMs = (deltaFlushIntervalMs - (now - streamingLastFlushMs)).coerceAtLeast(1L)
                DeltaAction.ScheduleFlush(waitMs)
            } else {
                null
            }
        } ?: return

        when (action) {
            is DeltaAction.FlushNow -> {
                if (!isTurnStillValid(token, expectedSessionId = sessionId)) return
                if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) return
                _uiState.update { current ->
                    applyFlushedTextIfMatching(
                        state = current,
                        sessionId = sessionId,
                        messageId = messageId,
                        text = action.text,
                        nextPhase = ChatGenerationPhase.STREAMING
                    )
                }
            }
            is DeltaAction.ScheduleFlush -> {
                val flushJob = scope.launch {
                    delay(action.delayMs)
                    val textToFlush = synchronized(stateLock) {
                        if (shutDown.get() ||
                            streamingToken != token ||
                            streamingInvalidated ||
                            streamingCancelledByUser ||
                            streamingCancelledByEmergencyStop ||
                            streamingSessionId != sessionId ||
                            streamingMessageId != messageId ||
                            !streamingDirty
                        ) {
                            activeFlushJob = null
                            return@synchronized null
                        }
                        streamingLastFlushMs = clockMs()
                        streamingDirty = false
                        activeFlushJob = null
                        streamingTextBuffer.toString()
                    } ?: return@launch
                    if (!isTurnStillValid(token, expectedSessionId = sessionId)) return@launch
                    if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) return@launch
                    _uiState.update { current ->
                        applyFlushedTextIfMatching(
                            state = current,
                            sessionId = sessionId,
                            messageId = messageId,
                            text = textToFlush,
                            nextPhase = ChatGenerationPhase.STREAMING
                        )
                    }
                }
                val flushToCancel = synchronized(stateLock) {
                    if (streamingToken == token && !streamingInvalidated && !streamingCancelledByUser && !streamingCancelledByEmergencyStop) {
                        val prev = activeFlushJob
                        activeFlushJob = flushJob
                        prev
                    } else {
                        flushJob
                    }
                }
                flushToCancel?.cancel()
            }
        }
    }

    private fun handleStreamSources(
        token: Long,
        sessionId: String,
        messageId: String,
        sources: List<ResearchSource>
    ) {
        if (sources.isEmpty()) return
        if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) return
        if (!isTurnStillValid(token, expectedSessionId = sessionId)) return

        val sanitized = AnkitaChatPolicy.sanitizeCitations(sources)
        if (sanitized.isEmpty()) return

        val merged = synchronized(stateLock) {
            if (shutDown.get() ||
                streamingToken != token ||
                streamingInvalidated ||
                streamingCancelledByUser ||
                streamingCancelledByEmergencyStop ||
                streamingSessionId != sessionId ||
                streamingMessageId != messageId
            ) {
                return@synchronized null
            }
            for (citation in sanitized) {
                if (streamingCitations.size >= AnkitaChatPolicy.MAX_CITATIONS_PER_MESSAGE &&
                    !streamingCitations.containsKey(citation.url)
                ) {
                    break
                }
                streamingCitations.putIfAbsent(citation.url, citation)
            }
            streamingCitations.values.toList()
        } ?: return

        if (!isTurnStillValid(token, expectedSessionId = sessionId)) return
        _uiState.update { current ->
            if (current.activeSessionId != sessionId) return@update current
            current.copy(
                messages = current.messages.map { msg ->
                    if (msg.id == messageId) msg.copy(citations = merged) else msg
                }
            )
        }
    }

    private fun handleProviderSelected(
        token: Long,
        sessionId: String,
        event: ChatStreamEvent.ProviderSelected
    ) {
        if (!AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)) return
        if (!isTurnStillValid(token, expectedSessionId = sessionId)) return

        _uiState.update { current ->
            if (current.activeSessionId != sessionId) return@update current
            AnkitaChatPolicy.applyProviderSelected(
                state = current,
                providerId = event.providerId,
                providerName = event.providerName,
                model = event.model,
                attempt = event.attempt
            )
        }
    }

    private suspend fun finalizeSuccess(
        token: Long,
        opRevokeEpoch: Long,
        sessionId: String,
        placeholderId: String,
        result: ChatStreamResult
    ) {
        val sanitizedFinalSources = AnkitaChatPolicy.sanitizeCitations(result.sources)
        val mergedCitations = synchronized(stateLock) {
            for (citation in sanitizedFinalSources) {
                if (streamingCitations.size >= AnkitaChatPolicy.MAX_CITATIONS_PER_MESSAGE &&
                    !streamingCitations.containsKey(citation.url)
                ) {
                    break
                }
                streamingCitations.putIfAbsent(citation.url, citation)
            }
            streamingCitations.values.toList()
        }

        val currentProvider = _uiState.value.activeProvider
        val finalProviderName = result.providerName.trim()
            .ifBlank { currentProvider?.providerName.orEmpty() }
        val finalModel = result.model.trim()
            .ifBlank { currentProvider?.model.orEmpty() }

        // Persist completed assistant message on Dispatchers.IO under the authoritative revoke write-fence.
        val persistResult = runCatching {
            revokeGate.withWriteFence(
                ioDispatcher = ioDispatcher,
                expectedEpoch = opRevokeEpoch,
                isStillValid = {
                    isTurnStillValid(token, expectedSessionId = sessionId) &&
                        AnkitaLayoutPolicy.canUseAiChat(controlStateFlow.value)
                }
            ) {
                val updated = history.appendMessage(
                    sessionId = sessionId,
                    role = ChatMessageRole.ASSISTANT.wireValue,
                    text = result.fullText,
                    providerName = finalProviderName,
                    model = finalModel,
                    source = ChatMessageSource.CHAT.wireValue
                )
                val summaries = if (updated != null) {
                    history.listSessions()
                        .sortedByDescending { it.updatedAtMs }
                        .map { ChatSessionSummary.fromStoredSession(it) }
                } else {
                    null
                }
                updated to summaries
            }
        }

        if (!isTurnStillValid(token, expectedSessionId = sessionId) || !revokeGate.isEpochStillOpen(opRevokeEpoch)) {
            return
        }
        val controlNow = controlStateFlow.value
        if (!AnkitaLayoutPolicy.canUseAiChat(controlNow)) {
            handleEmergencyStopTriggered(controlNow)
            return
        }

        var finalMessageId = placeholderId
        var persistedSummaries: List<ChatSessionSummary>? = null
        var notice: String? = null
        persistResult.onSuccess { fenced ->
            val (updatedSession, summaries) = when (fenced) {
                FencedWriteResult.Skipped -> return
                is FencedWriteResult.Executed -> fenced.value
            }
            if (updatedSession == null) {
                notice = NOTICE_REPLY_SAVE_FAILED
            } else {
                updatedSession.messages.lastOrNull { it.role == ChatMessageRole.ASSISTANT.wireValue }?.let { stored ->
                    finalMessageId = stored.id
                }
                persistedSummaries = summaries
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            notice = NOTICE_REPLY_SAVE_FAILED
        }

        synchronized(stateLock) {
            if (streamingToken == token) {
                if (mergedCitations.isNotEmpty()) {
                    cacheCitationsLocked(sessionId, finalMessageId, mergedCitations)
                }
                clearActiveStreamBookkeepingLocked()
            }
        }

        _uiState.update { current ->
            if (current.activeSessionId != sessionId) return@update current
            val updatedProvider = when {
                finalProviderName.isNotBlank() || finalModel.isNotBlank() -> ChatProviderStatus(
                    providerId = current.activeProvider?.providerId.orEmpty(),
                    providerName = finalProviderName,
                    model = finalModel,
                    attempt = current.activeProvider?.attempt ?: 1
                )
                else -> current.activeProvider
            }
            current.copy(
                sessions = persistedSummaries ?: current.sessions,
                messages = current.messages.map { msg ->
                    if (msg.id == placeholderId) {
                        msg.copy(
                            id = finalMessageId,
                            text = result.fullText,
                            providerName = finalProviderName,
                            model = finalModel,
                            citations = mergedCitations,
                            isStreaming = false,
                            isError = false
                        )
                    } else {
                        msg
                    }
                },
                streamingMessageId = null,
                generationPhase = ChatGenerationPhase.COMPLETED,
                activeProvider = updatedProvider,
                error = null
            )
        }

        if (notice != null) {
            _persistenceNotice.value = notice
        } else if (persistedSummaries != null) {
            _persistenceNotice.value = null
            notifyHistoryCountSafe(persistedSummaries!!.size)
        }
    }

    private fun handleEmergencyStopTriggered(controlState: AutomationControlSnapshot) {
        val cancelInfo = invalidateActiveStreamLockedAndReturnJobs(
            cancelBackend = false,
            emergencyStop = true
        )
        cancelInfo.flushJob?.cancel()
        if (cancelInfo.hadStream) {
            runCatching { backend.cancelActiveChat() }
        }
        cancelInfo.streamJob?.cancel()

        val hasActiveWork = cancelInfo.hadStream || _uiState.value.isGenerating
        if (hasActiveWork) {
            _uiState.update { current ->
                val withFlushed = applyFlushedTextIfMatching(
                    state = current,
                    sessionId = cancelInfo.sessionId,
                    messageId = cancelInfo.messageId,
                    text = cancelInfo.flushedText,
                    nextPhase = null
                )
                AnkitaChatPolicy.applyGenerationError(
                    state = withFlushed,
                    rawError = EMERGENCY_STOP_MESSAGE,
                    failedPrompt = cancelInfo.failedPrompt,
                    controlState = controlState
                )
            }
        } else {
            _uiState.update { current ->
                val existingErr = current.error
                if (existingErr != null && existingErr.isEmergencyBlocked) {
                    current
                } else {
                    current.copy(
                        error = ChatErrorState.create(
                            rawMessage = EMERGENCY_STOP_MESSAGE,
                            failedPrompt = existingErr?.failedPrompt.orEmpty(),
                            retryable = false,
                            isEmergencyBlocked = true
                        )
                    )
                }
            }
        }
    }

    private fun invalidateActiveStream(cancelBackend: Boolean) {
        val cancelInfo = invalidateActiveStreamLockedAndReturnJobs(
            cancelBackend = cancelBackend,
            emergencyStop = false
        )
        cancelInfo.flushJob?.cancel()
        if (cancelBackend && cancelInfo.hadStream) {
            runCatching { backend.cancelActiveChat() }
        }
        cancelInfo.streamJob?.cancel()
    }

    private fun invalidateActiveStreamLockedAndReturnJobs(
        cancelBackend: Boolean,
        emergencyStop: Boolean
    ): InvalidatedStreamInfo {
        activeTurnToken.incrementAndGet()
        return synchronized(stateLock) {
            val hadStream = streamingToken >= 0L || activeStreamJob != null
            val info = InvalidatedStreamInfo(
                hadStream = hadStream,
                streamJob = activeStreamJob,
                flushJob = activeFlushJob,
                sessionId = streamingSessionId,
                messageId = streamingMessageId,
                failedPrompt = streamingPrompt,
                flushedText = if (emergencyStop) {
                    flushBufferedTextLocked(streamingToken, force = true, nextPhase = null)
                } else {
                    null
                }
            )
            if (emergencyStop) {
                streamingCancelledByEmergencyStop = true
            } else if (cancelBackend) {
                streamingInvalidated = true
            }
            activeStreamJob = null
            activeFlushJob = null
            clearActiveStreamBookkeepingLocked()
            info
        }
    }

    private fun clearActiveStreamBookkeepingLocked() {
        streamingToken = -1L
        streamingSessionId = null
        streamingMessageId = null
        streamingPrompt = ""
        streamingTextBuffer = StringBuilder()
        streamingDirty = false
        streamingHasFlushedFirstToken = false
        streamingLastFlushMs = 0L
        streamingCancelledByUser = false
        streamingCancelledByEmergencyStop = false
        streamingInvalidated = false
        streamingCitations.clear()
    }

    private fun flushBufferedTextLocked(
        token: Long,
        force: Boolean,
        nextPhase: ChatGenerationPhase?
    ): String? {
        if (streamingToken != token) return null
        if (!force && !streamingDirty) return null
        if (streamingTextBuffer.isEmpty()) return null
        streamingDirty = false
        if (nextPhase != null) {
            streamingLastFlushMs = clockMs()
        }
        return streamingTextBuffer.toString()
    }

    private fun applyFlushedTextIfMatching(
        state: AnkitaChatUiState,
        sessionId: String?,
        messageId: String?,
        text: String?,
        nextPhase: ChatGenerationPhase?
    ): AnkitaChatUiState {
        if (text == null || sessionId == null || messageId == null) return state
        if (state.activeSessionId != sessionId) return state
        val updatedMessages = state.messages.map { msg ->
            if (msg.id == messageId) msg.copy(text = text) else msg
        }
        return state.copy(
            messages = updatedMessages,
            generationPhase = nextPhase ?: state.generationPhase
        )
    }

    private fun isTurnStillValid(token: Long, expectedSessionId: String? = null): Boolean {
        if (shutDown.get()) return false
        if (token != activeTurnToken.get()) return false
        return synchronized(stateLock) {
            if (streamingToken != token ||
                streamingInvalidated ||
                streamingCancelledByUser ||
                streamingCancelledByEmergencyStop
            ) {
                false
            } else if (expectedSessionId != null && streamingSessionId != expectedSessionId) {
                false
            } else {
                true
            }
        }
    }

    private fun cacheCitationsLocked(
        sessionId: String,
        messageId: String,
        citations: List<ChatCitation>
    ) {
        val safeList = citations.take(AnkitaChatPolicy.MAX_CITATIONS_PER_MESSAGE)
        if (safeList.isEmpty()) return
        val existing = citationsBySessionId.remove(sessionId) ?: LinkedHashMap()
        existing.remove(messageId)
        existing[messageId] = safeList
        while (existing.size > MAX_CACHED_MESSAGES_PER_SESSION) {
            val oldestKey = existing.entries.firstOrNull()?.key ?: break
            existing.remove(oldestKey)
        }
        citationsBySessionId[sessionId] = existing
        while (citationsBySessionId.size > MAX_CACHED_SESSIONS) {
            val oldestSession = citationsBySessionId.entries.firstOrNull()?.key ?: break
            citationsBySessionId.remove(oldestSession)
        }
    }

    private fun shouldReuseTrailingUserMessage(
        messages: List<ChatUiMessage>,
        failedPrompt: String
    ): Boolean {
        val trimmed = dropTrailingErrorAssistant(messages)
        val last = trimmed.lastOrNull() ?: return false
        return last.role == ChatMessageRole.USER && last.text.trim() == failedPrompt.trim()
    }

    private fun dropTrailingErrorAssistant(messages: List<ChatUiMessage>): List<ChatUiMessage> {
        val last = messages.lastOrNull() ?: return messages
        return if (last.role == ChatMessageRole.ASSISTANT && last.isError) {
            messages.dropLast(1)
        } else {
            messages
        }
    }

    private fun trimTrailingFailedTurnAndUser(
        messages: List<ChatUiMessage>,
        failedPrompt: String
    ): List<ChatUiMessage> {
        val withoutErr = dropTrailingErrorAssistant(messages)
        val last = withoutErr.lastOrNull() ?: return withoutErr
        return if (last.role == ChatMessageRole.USER && last.text.trim() == failedPrompt.trim()) {
            withoutErr.dropLast(1)
        } else {
            withoutErr
        }
    }

    private fun notifyHistoryCountSafe(count: Int) {
        runCatching { onHistoryCountChanged(count) }
    }

    private fun noticeForRejectedGate(gateState: RevokeGateState): String = when (gateState) {
        RevokeGateState.FAILED_RETRY_REQUIRED -> NOTICE_REVOKE_FAILED_RETRY
        RevokeGateState.DRAINING_AND_CLEARING,
        RevokeGateState.OPEN -> NOTICE_REVOKE_IN_PROGRESS
    }

    private fun emitRevokeRejectedError(gateState: RevokeGateState, failedPrompt: String) {
        val notice = noticeForRejectedGate(gateState)
        _persistenceNotice.value = notice
        _uiState.update { current ->
            current.copy(
                error = ChatErrorState.create(
                    rawMessage = notice,
                    failedPrompt = failedPrompt,
                    retryable = false,
                    isEmergencyBlocked = false
                )
            )
        }
    }

    private sealed class DeltaAction {
        data class FlushNow(val text: String) : DeltaAction()
        data class ScheduleFlush(val delayMs: Long) : DeltaAction()
    }

    private data class CancelSnapshot(
        val token: Long,
        val sessionId: String?,
        val messageId: String?,
        val streamJob: Job?,
        val flushJob: Job?,
        val flushedText: String?
    )

    private data class InvalidatedStreamInfo(
        val hadStream: Boolean,
        val streamJob: Job?,
        val flushJob: Job?,
        val sessionId: String?,
        val messageId: String?,
        val failedPrompt: String,
        val flushedText: String?
    )

    private data class ShutdownJobs(
        val streamJob: Job?,
        val flushJob: Job?,
        val historyJob: Job?,
        val observerJob: Job?
    )

    companion object {
        const val DEFAULT_DELTA_FLUSH_INTERVAL_MS = 55L
        const val MAX_CACHED_SESSIONS = 30
        const val MAX_CACHED_MESSAGES_PER_SESSION = 80

        private const val EMERGENCY_STOP_MESSAGE =
            "Chat is blocked while Emergency Stop is active. Tap Resume from Stop to continue."
        private const val NOTICE_HISTORY_LOAD_FAILED =
            "Encrypted chat history could not be loaded."
        private const val NOTICE_HISTORY_SAVE_FAILED =
            "Message sent, but encrypted history could not be saved."
        private const val NOTICE_REPLY_SAVE_FAILED =
            "Reply received, but encrypted history could not be saved."
        private const val NOTICE_SESSION_NOT_FOUND =
            "Selected conversation is no longer available."
        private const val NOTICE_SESSION_DELETE_FAILED =
            "Conversation could not be deleted from encrypted history."
        private const val NOTICE_REVOKE_IN_PROGRESS =
            "Data reset is in progress. Please wait until clearing completes."
        private const val NOTICE_REVOKE_FAILED_RETRY =
            "Previous data reset did not finish. Please retry clearing local data before chatting."
    }
}

/**
 * Process-scoped holder for [AnkitaChatController], reusing [AnkitaApiClientHolder] and owning
 * the single authoritative [sharedRevokeGate] so configuration changes, split-screen resizing,
 * or controller creation mid-revoke always observe the same fail-closed gate state.
 * Holds zero Activity Context references.
 */
object AnkitaChatControllerHolder {
    private val lock = Any()
    private val sharedRevokeGate = AnkitaRevokeGate()

    @Volatile
    private var instance: AnkitaChatController? = null

    @Volatile
    private var holderScope: CoroutineScope? = null

    fun get(context: Context): AnkitaChatController {
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: run {
                val appContext = context.applicationContext
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val apiClient = AnkitaApiClientHolder.get(appContext)
                val created = AnkitaChatController(
                    scope = scope,
                    backend = AndroidChatBackendGateway(apiClient),
                    history = AndroidChatHistoryGateway(appContext),
                    controlStateFlow = AutomationControlState.state,
                    ioDispatcher = Dispatchers.IO,
                    revokeGate = sharedRevokeGate
                )
                holderScope = scope
                instance = created
                created
            }
        }
    }

    fun peek(): AnkitaChatController? = instance

    fun isRevokeGateOpen(): Boolean = sharedRevokeGate.isOpen()

    fun revokeGateState(): RevokeGateState = sharedRevokeGate.currentState()

    fun cancelForEmergencyStop() {
        instance?.cancelForEmergencyStop()
        AnkitaApiClientHolder.cancelActive()
    }

    /**
     * Immediate non-blocking fail-closed invalidation using the single authoritative
     * [sharedRevokeGate] (does NOT wait for already-entered IO writes or erase persistent
     * `ChatHistoryStore`). Use [executeRevoke] to run persistent clearing under the gate.
     */
    fun resetForRevoke() {
        sharedRevokeGate.beginRevoke()
        val controller = instance
        controller?.invalidateAfterGateClosed()
        runCatching { AnkitaApiClientHolder.cancelActive() }
    }

    /**
     * Executes the complete fail-closed revoke lifecycle using [sharedRevokeGate]: closes the
     * gate, invalidates any active controller and HTTP stream, drains in-flight history writes,
     * executes synchronous [clearPersistentData], and reopens only if authoritative, cleared,
     * and still active.
     */
    suspend fun <R> executeRevoke(
        clearPersistentData: () -> R,
        isHistoryCleared: (R) -> Boolean
    ): RevokeExecutionOutcome<R> {
        val controller = instance
        return sharedRevokeGate.executeRevoke(
            ioDispatcher = Dispatchers.IO,
            onBeforeLockInvalidation = {
                controller?.invalidateAfterGateClosed()
                runCatching { AnkitaApiClientHolder.cancelActive() }
            },
            clearPersistentData = clearPersistentData,
            isHistoryCleared = isHistoryCleared
        )
    }

    suspend fun executeRevoke(
        clearPersistentHistory: () -> Boolean
    ): RevokeExecutionOutcome<Boolean> = executeRevoke(
        clearPersistentData = clearPersistentHistory,
        isHistoryCleared = { it }
    )

    /**
     * Compatibility shim that closes [sharedRevokeGate], invalidates active work, and waits for
     * already-entered writes **without** reopening the gate. Migrate callers to [executeRevoke].
     */
    @Deprecated(
        message = "Use executeRevoke() so the fail-closed revoke gate spans drain and persistent clear.",
        replaceWith = ReplaceWith("executeRevoke(clearPersistentData, isHistoryCleared)")
    )
    suspend fun resetForRevokeAndAwaitWrites() {
        val ticket = sharedRevokeGate.beginRevoke()
        val controller = instance
        controller?.invalidateAfterGateClosed()
        runCatching { AnkitaApiClientHolder.cancelActive() }
        sharedRevokeGate.drainWithoutReopening(Dispatchers.IO, ticket)
    }

    fun shutdown() {
        val (toClose, scopeToCancel) = synchronized(lock) {
            val prev = instance
            val prevScope = holderScope
            instance = null
            holderScope = null
            prev to prevScope
        }
        toClose?.shutdown()
        scopeToCancel?.let { scope ->
            scope.coroutineContext[Job]?.cancel()
        }
    }
}
