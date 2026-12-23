package com.ankita.companion

import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class AnkitaAiReply(
    val ok: Boolean,
    val text: String,
    val providerName: String = "",
    val model: String = "",
    val errorCode: AutomationErrorCode = if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED
)

/**
 * Represents a single sentence chunk emitted during SSE streaming for low-latency TTS.
 */
data class SentenceChunk(
    val index: Int,
    val text: String,
    val languageTag: String,
    val isFinal: Boolean,
    val turnId: Long
)

/**
 * Pure-JVM coordinator guaranteeing:
 * - Cancellation advances a monotonic generation counter immediately so stale responses
 *   or late-registering connections can never overwrite or disconnect a newer turn.
 * - Resource disconnection runs asynchronously via [dispatchAsync], never blocking
 *   the Android main thread or triggering NetworkOnMainThreadException.
 */
class VoiceRequestCoordinator<T : Any>(
    private val onDisconnect: (T) -> Unit,
    private val dispatchAsync: (() -> Unit) -> Unit
) {
    private val generation = AtomicLong(0L)
    private val active = AtomicReference<Pair<Long, T>?>(null)

    fun beginRequest(): Long = generation.incrementAndGet()

    fun currentGeneration(): Long = generation.get()

    fun isCurrent(requestGen: Long): Boolean = generation.get() == requestGen

    fun register(requestGen: Long, resource: T): Boolean {
        if (!isCurrent(requestGen)) {
            scheduleDisconnect(resource)
            return false
        }
        val entry = requestGen to resource
        val previous = active.getAndSet(entry)
        if (previous != null && previous.second !== resource) {
            scheduleDisconnect(previous.second)
        }
        // Re-check after publishing in case cancelActive() won concurrently.
        if (!isCurrent(requestGen)) {
            if (active.compareAndSet(entry, null)) {
                scheduleDisconnect(resource)
            }
            return false
        }
        return true
    }

    fun clear(requestGen: Long, resource: T): Boolean {
        val current = active.get() ?: return false
        return if (current.first == requestGen && current.second === resource) {
            active.compareAndSet(current, null)
        } else {
            false
        }
    }

    /**
     * Immediately fences the current generation and schedules disconnect off the caller thread.
     */
    fun cancelActive(): Boolean {
        generation.incrementAndGet()
        val previous = active.getAndSet(null) ?: return false
        scheduleDisconnect(previous.second)
        return true
    }

    private fun scheduleDisconnect(resource: T) {
        dispatchAsync {
            try {
                onDisconnect(resource)
            } catch (_: Exception) {
                // Ignore socket close errors so cancel executor remains healthy.
            }
        }
    }
}

/**
 * Returns true when running on the Android main (UI) thread; safely returns false on pure JVM.
 */
internal fun isAndroidMainThread(): Boolean = try {
    Looper.myLooper() == Looper.getMainLooper()
} catch (_: Throwable) {
    false
}

/**
 * Orderly executor shutdown that lets queued disconnect/cleanup tasks execute instead of
 * discarding them with immediate `shutdownNow()`. Never blocks when [allowAwait] is false
 * (e.g., on the Android main thread), and preserves thread interruption status if interrupted.
 */
internal fun shutdownExecutorOrderly(
    executor: ExecutorService,
    awaitTimeoutMs: Long = 250L,
    allowAwait: Boolean = true
): Boolean {
    executor.shutdown()
    if (!allowAwait || awaitTimeoutMs <= 0L) {
        return executor.isTerminated
    }
    return try {
        val terminated = executor.awaitTermination(awaitTimeoutMs, TimeUnit.MILLISECONDS)
        if (!terminated) {
            executor.shutdownNow()
        }
        terminated
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        executor.shutdownNow()
        false
    }
}

/**
 * Pure-JVM incremental sentence splitter for SSE streaming responses.
 *
 * Supports:
 * - English sentence punctuation (`.`, `!`, `?`, `\n`) without breaking decimals (`3.14`)
 *   or common abbreviations (`Dr.`, `Mr.`, `Mrs.`, `Ms.`, `Prof.`, `e.g.`, `i.e.`, `Rs.`, etc.).
 * - Hindi Devanagari danda (`।`) and double danda (`॥`).
 * - Arbitrary partial chunk boundaries across SSE `delta` events.
 * - Soft clause splitting for long run-on sentences exceeding [maxChunkChars] — never
 *   drops or silently truncates any text.
 * - Turn/cancellation fencing so stale callbacks are never dispatched.
 */
class SentenceStreamDispatcher(
    private val turnId: Long,
    private val isCancelled: () -> Boolean,
    private val onSentence: (SentenceChunk) -> Unit,
    private val maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS
) {
    private val buffer = StringBuilder()
    private var nextIndex = 0
    private var cancelled = false

    fun append(delta: String) {
        if (delta.isEmpty()) return
        if (checkCancelled()) return
        buffer.append(delta)
        drainReady(finalFlush = false)
    }

    fun flush() {
        if (checkCancelled()) return
        drainReady(finalFlush = true)
    }

    fun clear() {
        buffer.setLength(0)
        cancelled = true
    }

    private fun checkCancelled(): Boolean {
        if (cancelled || isCancelled()) {
            buffer.setLength(0)
            cancelled = true
            return true
        }
        return false
    }

    private fun drainReady(finalFlush: Boolean) {
        while (buffer.isNotEmpty()) {
            if (checkCancelled()) return
            val boundaryEnd = findSentenceBoundaryEnd(buffer)
            if (boundaryEnd > 0) {
                emitSlice(boundaryEnd, isFinal = false)
                continue
            }

            if (!finalFlush && buffer.length >= maxChunkChars) {
                val softSplit = findSoftSplitEnd(buffer, maxChunkChars)
                if (softSplit > 0) {
                    emitSlice(softSplit, isFinal = false)
                    continue
                }
            }

            if (finalFlush) {
                emitSlice(buffer.length, isFinal = true)
            }
            break
        }
    }

    private fun emitSlice(endExclusive: Int, isFinal: Boolean) {
        val rawChunk = buffer.substring(0, endExclusive)
        buffer.delete(0, endExclusive)
        val cleaned = cleanMarkdownForSpeech(rawChunk)
        if (cleaned.isEmpty()) return
        if (checkCancelled()) return
        val chunk = SentenceChunk(
            index = nextIndex++,
            text = cleaned,
            languageTag = VoiceSessionManager.detectLanguageTag(cleaned),
            isFinal = isFinal,
            turnId = turnId
        )
        onSentence(chunk)
    }

    companion object {
        const val DEFAULT_MAX_CHUNK_CHARS = 320

        private val ABBREVIATIONS = setOf(
            "dr", "mr", "mrs", "ms", "prof", "sr", "jr", "st", "rs", "no", "vs", "etc", "eg", "ie", "e.g", "i.e"
        )

        fun cleanMarkdownForSpeech(raw: String): String =
            raw.replace(Regex("[*`#_|>]+"), " ")
                .replace(Regex("\\[(.*?)\\]\\((.*?)\\)"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()

        internal fun findSentenceBoundaryEnd(text: CharSequence): Int {
            var i = 0
            val len = text.length
            while (i < len) {
                val ch = text[i]
                // Newline always ends a spoken segment.
                if (ch == '\n' || ch == '\r') {
                    var end = i + 1
                    while (end < len && (text[end] == '\n' || text[end] == '\r')) end++
                    return end
                }
                // Hindi Devanagari danda (।) and double danda (॥).
                if (ch == '\u0964' || ch == '\u0965') {
                    var end = i + 1
                    while (end < len && (text[end] == '\u0964' || text[end] == '\u0965' || text[end] == '"' || text[end] == '\'' || text[end] == ')' || text[end] == ' ')) {
                        if (text[end] == ' ') {
                            end++
                            break
                        }
                        end++
                    }
                    // Wait for trailing whitespace or newline only if not at double danda.
                    return end
                }
                // English sentence terminators.
                if (ch == '.' || ch == '!' || ch == '?') {
                    // Decimal numbers (e.g. 3.14) must not split.
                    if (ch == '.' && i > 0 && text[i - 1].isDigit() && i + 1 < len && text[i + 1].isDigit()) {
                        i++
                        continue
                    }
                    // Wait for the next character to decide if chunk is mid-decimal, ellipsis, or abbreviation.
                    if (i + 1 >= len) {
                        return -1
                    }
                    // Ellipsis (...) — consume contiguous terminator characters together.
                    var punctEnd = i + 1
                    while (punctEnd < len && (text[punctEnd] == '.' || text[punctEnd] == '!' || text[punctEnd] == '?')) {
                        punctEnd++
                    }
                    // Closing quote/bracket right after punctuation.
                    while (punctEnd < len && (text[punctEnd] == '"' || text[punctEnd] == '\'' || text[punctEnd] == ')' || text[punctEnd] == ']')) {
                        punctEnd++
                    }
                    if (punctEnd >= len) {
                        return -1
                    }
                    val after = text[punctEnd]
                    if (after.isWhitespace()) {
                        if (ch == '.' && isAbbreviationBeforeDot(text, i)) {
                            i = punctEnd + 1
                            continue
                        }
                        return punctEnd + 1
                    }
                    i = punctEnd
                    continue
                }
                i++
            }
            return -1
        }

        private fun isAbbreviationBeforeDot(text: CharSequence, dotIndex: Int): Boolean {
            var start = dotIndex - 1
            while (start >= 0 && (text[start].isLetter() || text[start] == '.')) {
                start--
            }
            val token = text.subSequence(start + 1, dotIndex).toString().lowercase()
            return token in ABBREVIATIONS || (token.length == 1 && token[0].isLetter())
        }

        internal fun findSoftSplitEnd(text: CharSequence, maxLen: Int): Int {
            val limit = minOf(maxLen, text.length)
            // Prefer clause punctuation in the second half of the window.
            val minClause = maxLen / 2
            for (i in limit - 1 downTo minClause) {
                val c = text[i]
                if (c == ',' || c == ';' || c == ':' || c == '\u2014') {
                    return i + 1
                }
            }
            // Otherwise split cleanly on the last whitespace before limit.
            for (i in limit - 1 downTo 1) {
                if (text[i].isWhitespace()) {
                    return i + 1
                }
            }
            return limit
        }
    }
}

/**
 * Zero-key Android client for ANKITA's existing /api/chat SSE endpoint.
 *
 * Security & Zero-Cost guarantees:
 * - Zero AI API keys stored in the Android APK.
 * - Reuses the backend's configured multi-provider failover (Gemini -> Groq -> OpenRouter Free -> Cloudflare Workers AI).
 * - Preserves FREE_ONLY=true and web search grounding on the backend.
 * - Supports non-blocking, generation-fenced cancellation on barge-in / Stop / Pause / Emergency Stop.
 * - Supports optional sentence-based streaming callbacks without silently truncating AI responses.
 */
class AnkitaVoiceAiClient(context: Context) {

    private val appContext = context.applicationContext
    private val shuttingDown = AtomicBoolean(false)
    private val cancelExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-voice-ai-cancel").apply { isDaemon = true }
    }
    private val requestCoordinator = VoiceRequestCoordinator<HttpURLConnection>(
        onDisconnect = { conn -> conn.disconnect() },
        dispatchAsync = { task ->
            try {
                cancelExecutor.execute(task)
            } catch (_: Exception) {
                // Executor unavailable during process teardown; ignore safely.
            }
        }
    )

    fun resolveConfiguredBaseUrl(): String? {
        val cleaned = PairingCredentialUtils.normalizeBridgeUrl(
            SecureDeviceStore.getBridgeUrl(appContext)
        )
        return if (PairingCredentialUtils.isValidBridgeUrl(cleaned)) cleaned else null
    }

    /**
     * Immediately fences any in-flight AI turn and disconnects its socket asynchronously
     * on a background daemon thread (safe to call from Android's main thread).
     */
    fun cancelActiveRequest() {
        requestCoordinator.cancelActive()
    }

    /**
     * Cancels any in-flight AI turn and shuts down the cancellation daemon executor orderly
     * so queued `disconnect()` tasks can complete without blocking the Android main thread.
     */
    fun shutdown() {
        shuttingDown.set(true)
        cancelActiveRequest()
        try {
            shutdownExecutorOrderly(
                executor = cancelExecutor,
                awaitTimeoutMs = 250L,
                allowAwait = !isAndroidMainThread()
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Blocking SSE chat call (always invoke on a background thread).
     * Preserves full AI reply text without silent truncation; optionally dispatches
     * complete sentences eagerly via [onSentence] for lower TTS latency.
     */
    fun ask(
        userMessage: String,
        history: List<ConversationTurn>,
        isCancelled: () -> Boolean,
        onSentence: ((SentenceChunk) -> Unit)? = null
    ): AnkitaAiReply {
        if (shuttingDown.get()) {
            return AnkitaAiReply(
                ok = false,
                text = "Voice assistant is shutting down.",
                errorCode = AutomationErrorCode.ACTION_REJECTED
            )
        }
        val reqGen = requestCoordinator.beginRequest()
        fun aborted(): Boolean = shuttingDown.get() || isCancelled() || !requestCoordinator.isCurrent(reqGen)

        val baseUrl = resolveConfiguredBaseUrl()
            ?: return AnkitaAiReply(
                ok = false,
                text = "Add your public ANKITA server URL in the app to answer general questions in the background. Local phone commands like torch, volume, and open YouTube still work right now.",
                errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
            )

        if (aborted()) {
            return AnkitaAiReply(false, "", errorCode = AutomationErrorCode.ACTION_REJECTED)
        }

        val sentenceDispatcher = if (onSentence != null) {
            SentenceStreamDispatcher(
                turnId = reqGen,
                isCancelled = ::aborted,
                onSentence = onSentence
            )
        } else {
            null
        }

        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                put("message", userMessage)
                put("activeMode", "chat")
                put("responseStyle", "concise")
                put("liveWebSearch", true)
                put("lowDataMode", true)
                val histArr = JSONArray()
                history.takeLast(LiveVoiceStateStore.MAX_HISTORY_TURNS).forEach { turn ->
                    histArr.put(JSONObject().apply {
                        put("role", if (turn.role == "assistant") "model" else "user")
                        put("text", turn.text.take(800))
                    })
                }
                put("history", histArr)
            }.toString()

            val created = (URL("$baseUrl/api/chat").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 6_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream")
            }
            conn = created
            if (!requestCoordinator.register(reqGen, created) || aborted()) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(false, "", errorCode = AutomationErrorCode.ACTION_REJECTED)
            }

            OutputStreamWriter(created.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }

            if (aborted()) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(false, "", errorCode = AutomationErrorCode.ACTION_REJECTED)
            }

            val code = created.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(
                    ok = false,
                    text = "Your ANKITA URL redirected to a login page. Use a deployed public URL without login redirects for background AI replies.",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }
            if (code != 200) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(
                    ok = false,
                    text = "ANKITA server returned HTTP $code. Trying again on the next turn.",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }

            val contentType = (created.contentType ?: "").lowercase()
            if (contentType.contains("text/html")) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(
                    ok = false,
                    text = "Server returned an HTML login page instead of AI response. Use a deployed public ANKITA URL.",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }

            val fullText = StringBuilder()
            var providerName = ""
            var modelName = ""
            var streamError: String? = null

            BufferedReader(InputStreamReader(created.inputStream, Charsets.UTF_8)).use { reader ->
                while (!aborted()) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val rawJson = line.removePrefix("data:").trim()
                    if (rawJson.isEmpty() || rawJson == "[DONE]") continue
                    val evt = try {
                        JSONObject(rawJson)
                    } catch (_: Exception) {
                        continue
                    }
                    when (evt.optString("type")) {
                        "delta" -> {
                            val deltaText = evt.optString("text", "")
                            if (deltaText.isNotEmpty()) {
                                fullText.append(deltaText)
                                sentenceDispatcher?.append(deltaText)
                            }
                        }
                        "done" -> {
                            providerName = evt.optString("providerName", providerName)
                            modelName = evt.optString("model", modelName)
                        }
                        "error" -> {
                            streamError = evt.optString("error", "AI provider temporarily unavailable.")
                        }
                    }
                }
            }

            if (aborted()) {
                sentenceDispatcher?.clear()
                return AnkitaAiReply(
                    ok = false,
                    text = "",
                    errorCode = AutomationErrorCode.ACTION_REJECTED
                )
            }

            sentenceDispatcher?.flush()

            val cleaned = cleanForSpeech(fullText.toString())
            if (cleaned.isNotEmpty()) {
                AnkitaAiReply(
                    ok = true,
                    text = cleaned,
                    providerName = providerName,
                    model = modelName,
                    errorCode = AutomationErrorCode.NONE
                )
            } else {
                AnkitaAiReply(
                    ok = false,
                    text = streamError ?: "No response received from free AI providers right now.",
                    errorCode = AutomationErrorCode.ACTION_REJECTED
                )
            }
        } catch (e: Exception) {
            sentenceDispatcher?.clear()
            if (aborted()) {
                AnkitaAiReply(false, "", errorCode = AutomationErrorCode.ACTION_REJECTED)
            } else {
                val msg = e.message ?: "network error"
                val isTimeout = msg.contains("timeout", ignoreCase = true)
                AnkitaAiReply(
                    ok = false,
                    text = if (isTimeout) "Connection timed out. Check your internet and speak again." else "Network disconnected. Reconnecting automatically.",
                    errorCode = if (isTimeout) AutomationErrorCode.TIMEOUT else AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }
        } finally {
            conn?.let { activeConn ->
                if (requestCoordinator.clear(reqGen, activeConn)) {
                    try {
                        activeConn.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun cleanForSpeech(raw: String): String =
        SentenceStreamDispatcher.cleanMarkdownForSpeech(raw)
}
