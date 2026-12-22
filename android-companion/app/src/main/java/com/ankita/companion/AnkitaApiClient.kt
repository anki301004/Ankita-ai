package com.ankita.companion

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Typed responses for the unified ANKITA AI HTTPS backend API client.
 * Zero provider API keys are ever stored in or returned to the APK.
 */
data class ServerHealthStatus(
    val ok: Boolean,
    val activeProviderId: String? = null,
    val activeProviderName: String? = null,
    val configuredCount: Int = 0,
    val operationalCount: Int = 0,
    val freeOnly: Boolean = true,
    val error: String? = null
)

data class ResearchSource(
    val title: String,
    val url: String
)

data class ResearchResult(
    val ok: Boolean,
    val answer: String,
    val query: String,
    val depth: String,
    val sources: List<ResearchSource> = emptyList(),
    val providerName: String = "",
    val model: String = "",
    val error: String? = null
)

data class ProviderSummary(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val configured: Boolean,
    val status: String,
    val priority: Int,
    val model: String
)

data class ProvidersStatusSnapshot(
    val ok: Boolean,
    val activeProviderId: String? = null,
    val activeProviderName: String? = null,
    val configuredCount: Int = 0,
    val operationalCount: Int = 0,
    val totalDailyRequests: Int = 0,
    val freeOnly: Boolean = true,
    val providers: List<ProviderSummary> = emptyList(),
    val error: String? = null
)

data class AdminAuthState(
    val ok: Boolean,
    val mode: String = "unknown", // "env_configured" | "claimed" | "needs_setup"
    val error: String? = null
)

data class AdminSessionResult(
    val ok: Boolean,
    val tokenPresent: Boolean = false,
    val error: String? = null
)

data class ChatStreamRequest(
    val message: String,
    val history: List<ConversationTurn> = emptyList(),
    val activeMode: String = "chat",
    val responseStyle: String = "balanced",
    val liveWebSearch: Boolean = true,
    val lowDataMode: Boolean = false
)

data class ChatStreamResult(
    val ok: Boolean,
    val fullText: String,
    val providerName: String = "",
    val model: String = "",
    val errorCode: AutomationErrorCode = if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED,
    val errorMessage: String? = null
)

sealed class ChatStreamEvent {
    data class Delta(val text: String) : ChatStreamEvent()
    data class Done(val providerName: String, val model: String) : ChatStreamEvent()
    data class Error(val message: String) : ChatStreamEvent()
}

internal data class RawHttpResult(
    val ok: Boolean,
    val code: Int,
    val body: String,
    val error: String? = null
)

/**
 * Pure-JVM independent per-request registry so concurrent API calls (e.g. `fetchHealth`,
 * `fetchProvidersStatus`, `runDeepResearch`, admin calls) never abort an active `streamChat()`.
 *
 * Guarantees:
 * - Each request receives a unique monotonic ID; starting request B never cancels request A.
 * - Individual cancellation (`cancel(id)`), global cancellation (`cancelActive()`), and
 *   shutdown (`close()`) are atomic and race-free with `register()` and `finish()`.
 * - All map entries are removed on completion, cancellation, or shutdown (zero leaks).
 * - Disconnections are dispatched outside the lock via [dispatchAsync].
 */
class ApiRequestRegistry<T : Any>(
    private val onDisconnect: (T) -> Unit,
    private val dispatchAsync: (() -> Unit) -> Unit
) {
    private data class Entry<T : Any>(val resource: T? = null)

    private val lock = Any()
    private val nextId = AtomicLong(0L)
    private var closed = false
    private val entries = HashMap<Long, Entry<T>>()

    fun beginRequest(): Long? = synchronized(lock) {
        if (closed) return null
        val id = nextId.incrementAndGet()
        entries[id] = Entry()
        id
    }

    fun isActive(requestId: Long): Boolean = synchronized(lock) {
        !closed && entries.containsKey(requestId)
    }

    fun isClosed(): Boolean = synchronized(lock) { closed }

    fun activeCount(): Int = synchronized(lock) { entries.size }

    fun register(requestId: Long, resource: T): Boolean {
        var toDisconnect: T? = null
        val registered: Boolean
        synchronized(lock) {
            if (closed || !entries.containsKey(requestId)) {
                toDisconnect = resource
                registered = false
            } else {
                val previous = entries.put(requestId, Entry(resource))?.resource
                if (previous != null && previous !== resource) {
                    toDisconnect = previous
                }
                registered = true
            }
        }
        if (toDisconnect != null) {
            scheduleDisconnect(toDisconnect!!)
        }
        return registered
    }

    fun cancel(requestId: Long): Boolean {
        val removed = synchronized(lock) { entries.remove(requestId) } ?: return false
        removed.resource?.let { scheduleDisconnect(it) }
        return true
    }

    /**
     * Removes the request entry when it completes normally. Returns the tracked resource
     * only if the caller owns cleanup (i.e. it was not already cancelled/closed).
     */
    fun finish(requestId: Long, resource: T?): T? = synchronized(lock) {
        val removed = entries.remove(requestId) ?: return null
        if (removed.resource != null && (resource == null || removed.resource === resource)) {
            removed.resource
        } else {
            null
        }
    }

    fun cancelActive(): Int {
        val resources: List<T>
        val count: Int
        synchronized(lock) {
            count = entries.size
            resources = entries.values.mapNotNull { it.resource }
            entries.clear()
        }
        resources.forEach { scheduleDisconnect(it) }
        return count
    }

    fun close(): Int {
        val resources: List<T>
        val count: Int
        synchronized(lock) {
            closed = true
            count = entries.size
            resources = entries.values.mapNotNull { it.resource }
            entries.clear()
        }
        resources.forEach { scheduleDisconnect(it) }
        return count
    }

    private fun scheduleDisconnect(resource: T) {
        dispatchAsync {
            try {
                onDisconnect(resource)
            } catch (_: Exception) {
                // Ignore socket close errors so cancel executor stays healthy.
            }
        }
    }
}

/**
 * Pure-JVM security policy & URL validation for the unified ANKITA AI HTTPS client.
 */
object AnkitaApiPolicy {
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    fun normalizeAndValidateHttpsBaseUrl(raw: String?): String? {
        val cleaned = PairingCredentialUtils.normalizeBridgeUrl(raw)
        if (!PairingCredentialUtils.isValidBridgeUrl(cleaned)) return null
        if (!cleaned.startsWith("https://", ignoreCase = true)) return null
        val host = PairingCredentialUtils.extractHost(cleaned)
        if (host.isBlank() || host == "Not configured" || host == "Invalid URL") return null
        if (PairingCredentialUtils.isPreviewRedirectHost(cleaned)) return null
        return cleaned.trimEnd('/')
    }

    fun resolveEndpointUrl(rawBaseUrl: String?, apiPath: String): String? {
        val base = normalizeAndValidateHttpsBaseUrl(rawBaseUrl) ?: return null
        val cleanPath = apiPath.trim()
        if (!cleanPath.startsWith("/api/") || cleanPath.contains("..") || cleanPath.contains('\n') || cleanPath.contains('\r')) {
            return null
        }
        return "$base$cleanPath"
    }

    fun isRedirectStatus(httpCode: Int): Boolean = httpCode in REDIRECT_CODES

    fun isHtmlContentType(contentType: String?): Boolean =
        contentType?.lowercase()?.contains("text/html") == true

    fun sanitizeBearerToken(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 512) return null
        if (trimmed.any { it.isWhitespace() || it.code < 33 || it.code > 126 }) return null
        return trimmed
    }

    /**
     * Never attach Authorization headers to non-HTTPS URLs or empty tokens.
     */
    fun buildAuthHeader(endpointUrl: String, rawBearerToken: String?): String? {
        if (!endpointUrl.startsWith("https://", ignoreCase = true)) return null
        val safeToken = sanitizeBearerToken(rawBearerToken) ?: return null
        return "Bearer $safeToken"
    }

    fun redactErrorMessage(raw: String?): String {
        val clean = PairingCredentialUtils.sanitizeErrorMessage(raw)
        return clean
            .replace(Regex("Bearer\\s+(?:\\[REDACTED\\]|[A-Za-z0-9._\\-]+)", RegexOption.IGNORE_CASE), "Bearer [redacted]")
            .take(280)
    }
}

/**
 * Pure-JVM JSON & SSE parser used by [AnkitaApiClient] (no `org.json` dependency,
 * so every parser path is directly unit-testable without Android stubs).
 */
object AnkitaApiParser {

    fun buildChatRequestJson(request: ChatStreamRequest): String {
        val sb = StringBuilder()
        sb.append('{')
        sb.append("\"message\":\"").append(CloudTtsProtocol.escapeJsonString(request.message.take(6_000))).append("\",")
        sb.append("\"activeMode\":\"").append(CloudTtsProtocol.escapeJsonString(request.activeMode.ifBlank { "chat" })).append("\",")
        sb.append("\"responseStyle\":\"").append(CloudTtsProtocol.escapeJsonString(request.responseStyle.ifBlank { "balanced" })).append("\",")
        sb.append("\"liveWebSearch\":").append(request.liveWebSearch).append(',')
        sb.append("\"lowDataMode\":").append(request.lowDataMode).append(',')
        sb.append("\"history\":[")
        val bounded = request.history.takeLast(12)
        bounded.forEachIndexed { idx, turn ->
            if (idx > 0) sb.append(',')
            val role = if (turn.role == "assistant" || turn.role == "model") "model" else "user"
            sb.append("{\"role\":\"").append(role)
            sb.append("\",\"text\":\"").append(CloudTtsProtocol.escapeJsonString(turn.text.take(2_000))).append("\"}")
        }
        sb.append("]}")
        return sb.toString()
    }

    fun buildResearchRequestJson(query: String, depth: String, language: String): String {
        val safeDepth = when (depth.trim().lowercase()) {
            "quick", "compare" -> depth.trim().lowercase()
            else -> "deep"
        }
        val safeLang = when (language.trim().lowercase()) {
            "hindi", "hinglish" -> language.trim().lowercase()
            else -> "english"
        }
        return "{\"query\":\"${CloudTtsProtocol.escapeJsonString(query.trim().take(600))}\"," +
            "\"depth\":\"$safeDepth\",\"language\":\"$safeLang\"}"
    }

    fun buildPasswordJson(password: String): String =
        "{\"password\":\"${CloudTtsProtocol.escapeJsonString(password)}\"}"

    fun parseChatSseLine(line: String): ChatStreamEvent? {
        if (!line.startsWith("data:")) return null
        val raw = line.removePrefix("data:").trim()
        if (raw.isEmpty() || raw == "[DONE]") return null
        return when (CloudTtsProtocol.extractJsonStringField(raw, "type")) {
            "delta" -> {
                val delta = CloudTtsProtocol.extractJsonStringField(raw, "text").orEmpty()
                if (delta.isNotEmpty()) ChatStreamEvent.Delta(delta) else null
            }
            "done" -> ChatStreamEvent.Done(
                providerName = CloudTtsProtocol.extractJsonStringField(raw, "providerName").orEmpty(),
                model = CloudTtsProtocol.extractJsonStringField(raw, "model").orEmpty()
            )
            "error" -> ChatStreamEvent.Error(
                AnkitaApiPolicy.redactErrorMessage(
                    CloudTtsProtocol.extractJsonStringField(raw, "error") ?: "AI provider temporarily unavailable."
                )
            )
            else -> null
        }
    }

    /**
     * Evaluates a JSON HTTP response while ensuring cancelled or aborted reads are never
     * reported as successful (`ok = true`) with an empty body.
     */
    internal fun evaluateJsonHttpResponse(
        code: Int,
        body: String?,
        cancelled: Boolean
    ): RawHttpResult {
        if (cancelled || body == null) {
            return RawHttpResult(ok = false, code = code, body = "", error = "Request cancelled.")
        }
        return if (code in 200..299) {
            RawHttpResult(ok = true, code = code, body = body)
        } else {
            val err = CloudTtsProtocol.extractJsonStringField(body, "error") ?: "HTTP $code"
            RawHttpResult(ok = false, code = code, body = body, error = AnkitaApiPolicy.redactErrorMessage(err))
        }
    }

    fun parseHealthResponse(json: String): ServerHealthStatus {
        val ok = extractBooleanField(json, "ok") ?: false
        val freeOnly = extractBooleanField(json, "freeOnly") ?: true
        return ServerHealthStatus(
            ok = ok,
            activeProviderId = CloudTtsProtocol.extractJsonStringField(json, "activeProviderId"),
            activeProviderName = CloudTtsProtocol.extractJsonStringField(json, "activeProviderName"),
            configuredCount = extractIntField(json, "configuredCount") ?: 0,
            operationalCount = extractIntField(json, "operationalCount") ?: 0,
            freeOnly = freeOnly,
            error = if (ok) null else AnkitaApiPolicy.redactErrorMessage(CloudTtsProtocol.extractJsonStringField(json, "error"))
        )
    }

    fun parseAdminAuthState(json: String): AdminAuthState {
        val mode = CloudTtsProtocol.extractJsonStringField(json, "mode")
        return if (mode in setOf("env_configured", "claimed", "needs_setup")) {
            AdminAuthState(ok = true, mode = mode!!)
        } else {
            AdminAuthState(ok = false, error = "Unexpected admin auth state response.")
        }
    }

    fun parseResearchResponse(json: String): ResearchResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return ResearchResult(
                ok = false,
                answer = "",
                query = CloudTtsProtocol.extractJsonStringField(json, "query").orEmpty(),
                depth = CloudTtsProtocol.extractJsonStringField(json, "depth").orEmpty(),
                error = AnkitaApiPolicy.redactErrorMessage(error)
            )
        }
        val answer = CloudTtsProtocol.extractJsonStringField(json, "answer").orEmpty()
        val sourcesArray = extractArraySlice(json, "sources")
        val sources = if (sourcesArray != null) {
            splitTopLevelObjects(sourcesArray).mapNotNull { obj ->
                val url = CloudTtsProtocol.extractJsonStringField(obj, "url").orEmpty().trim()
                if (!url.startsWith("https://") && !url.startsWith("http://")) return@mapNotNull null
                val title = CloudTtsProtocol.extractJsonStringField(obj, "title").orEmpty().ifBlank { url }
                ResearchSource(title = title, url = url)
            }
        } else {
            emptyList()
        }
        return ResearchResult(
            ok = answer.isNotBlank(),
            answer = answer,
            query = CloudTtsProtocol.extractJsonStringField(json, "query").orEmpty(),
            depth = CloudTtsProtocol.extractJsonStringField(json, "depth") ?: "deep",
            sources = sources,
            providerName = CloudTtsProtocol.extractJsonStringField(json, "providerName").orEmpty(),
            model = CloudTtsProtocol.extractJsonStringField(json, "model").orEmpty(),
            error = if (answer.isBlank()) "No research results returned." else null
        )
    }

    fun parseProvidersStatus(json: String): ProvidersStatusSnapshot {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return ProvidersStatusSnapshot(ok = false, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val providersSlice = extractArraySlice(json, "providers")
        val providers = if (providersSlice != null) {
            splitTopLevelObjects(providersSlice).mapNotNull { obj ->
                val id = CloudTtsProtocol.extractJsonStringField(obj, "id")?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                ProviderSummary(
                    id = id,
                    name = CloudTtsProtocol.extractJsonStringField(obj, "name") ?: id,
                    enabled = extractBooleanField(obj, "enabled") ?: false,
                    configured = extractBooleanField(obj, "configured") ?: false,
                    status = CloudTtsProtocol.extractJsonStringField(obj, "status") ?: "unknown",
                    priority = extractIntField(obj, "priority") ?: 0,
                    model = CloudTtsProtocol.extractJsonStringField(obj, "model").orEmpty()
                )
            }
        } else {
            emptyList()
        }
        return ProvidersStatusSnapshot(
            ok = true,
            activeProviderId = CloudTtsProtocol.extractJsonStringField(json, "activeProviderId"),
            activeProviderName = CloudTtsProtocol.extractJsonStringField(json, "activeProviderName"),
            configuredCount = extractIntField(json, "configuredCount") ?: providers.count { it.configured },
            operationalCount = extractIntField(json, "operationalCount") ?: providers.count { it.status == "operational" },
            totalDailyRequests = extractIntField(json, "totalDailyRequests") ?: 0,
            freeOnly = extractBooleanField(json, "freeOnly") ?: true,
            providers = providers
        )
    }

    fun extractBooleanField(json: String, fieldName: String): Boolean? {
        val match = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*(true|false)").find(json) ?: return null
        return match.groupValues[1] == "true"
    }

    fun extractIntField(json: String, fieldName: String): Int? {
        val match = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*(-?\\d+)").find(json) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private fun extractArraySlice(json: String, fieldName: String): String? {
        val keyMatch = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*\\[").find(json) ?: return null
        val start = keyMatch.range.last
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return json.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun splitTopLevelObjects(arrayJson: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var objStart = -1
        var inString = false
        var escaped = false
        for (i in arrayJson.indices) {
            val ch = arrayJson[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) objStart = i
                        depth++
                    }
                    '}' -> {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            out.add(arrayJson.substring(objStart, i + 1))
                            objStart = -1
                        }
                    }
                }
            }
        }
        return out
    }
}

/**
 * Unified HTTPS API client for the single ANKITA AI Android application.
 *
 * Security & lifecycle guarantees:
 * - Zero provider API keys embedded in the APK.
 * - HTTPS-only endpoints; rejects redirects (`301/302/303/307/308`) and HTML login pages.
 * - In-memory Bearer admin session token only attached over HTTPS (cleared on logout/revoke).
 * - Independent per-request lifecycle via [ApiRequestRegistry] so concurrent metadata/research
 *   calls never abort an active `streamChat()` SSE stream.
 * - Respects [AutomationControlState] before admin mutations while keeping ordinary AI chat
 *   usable during Pause All.
 */
class AnkitaApiClient(context: Context) {

    private val appContext = context.applicationContext
    private val shuttingDown = AtomicBoolean(false)
    private val adminToken = AtomicReference<String?>(null)
    private val activeChatRequestId = AtomicLong(-1L)
    private val cancelExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-unified-api-cancel").apply { isDaemon = true }
    }
    private val requestRegistry = ApiRequestRegistry<HttpURLConnection>(
        onDisconnect = { conn -> conn.disconnect() },
        dispatchAsync = { task ->
            try {
                cancelExecutor.execute(task)
            } catch (_: Exception) {
            }
        }
    )

    fun hasAdminSession(): Boolean = adminToken.get() != null

    fun clearAdminSession() {
        adminToken.set(null)
    }

    fun resolveBaseUrl(): String? =
        AnkitaApiPolicy.normalizeAndValidateHttpsBaseUrl(SecureDeviceStore.getBridgeUrl(appContext))

    fun cancelActiveChat(): Boolean {
        val chatId = activeChatRequestId.getAndSet(-1L)
        return if (chatId > 0L) requestRegistry.cancel(chatId) else false
    }

    fun cancelActive() {
        activeChatRequestId.set(-1L)
        requestRegistry.cancelActive()
    }

    fun shutdown() {
        shuttingDown.set(true)
        clearAdminSession()
        activeChatRequestId.set(-1L)
        requestRegistry.close()
        try {
            shutdownExecutorOrderly(
                executor = cancelExecutor,
                awaitTimeoutMs = 250L,
                allowAwait = !isAndroidMainThread()
            )
        } catch (_: Exception) {
        }
    }

    fun fetchHealth(): ServerHealthStatus {
        val res = executeJsonRequest(method = "GET", apiPath = "/api/health", jsonBody = null, includeAuth = false)
        return if (res.ok) AnkitaApiParser.parseHealthResponse(res.body)
        else ServerHealthStatus(ok = false, error = res.error)
    }

    fun fetchProvidersStatus(): ProvidersStatusSnapshot {
        val res = executeJsonRequest(method = "GET", apiPath = "/api/providers/status", jsonBody = null, includeAuth = false)
        return if (res.ok) AnkitaApiParser.parseProvidersStatus(res.body)
        else ProvidersStatusSnapshot(ok = false, error = res.error)
    }

    fun fetchAdminAuthState(): AdminAuthState {
        val res = executeJsonRequest(method = "GET", apiPath = "/api/providers/admin/state", jsonBody = null, includeAuth = false)
        return if (res.ok) AnkitaApiParser.parseAdminAuthState(res.body)
        else AdminAuthState(ok = false, error = res.error)
    }

    fun loginAdmin(password: String): AdminSessionResult {
        val gate = AutomationControlState.checkExecutionAllowed("admin_login")
        if (!gate.ok) return AdminSessionResult(ok = false, error = gate.message)
        if (password.isBlank()) return AdminSessionResult(ok = false, error = "Enter your admin password.")
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/providers/admin/login",
            jsonBody = AnkitaApiParser.buildPasswordJson(password),
            includeAuth = false
        )
        if (!res.ok) {
            return AdminSessionResult(ok = false, error = res.error)
        }
        val token = AnkitaApiPolicy.sanitizeBearerToken(CloudTtsProtocol.extractJsonStringField(res.body, "token"))
            ?: return AdminSessionResult(ok = false, error = "Server did not return a valid session token.")
        adminToken.set(token)
        return AdminSessionResult(ok = true, tokenPresent = true)
    }

    fun logoutAdmin(): Boolean {
        val token = adminToken.getAndSet(null) ?: return true
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/providers/admin/logout",
            jsonBody = "{}",
            includeAuth = false,
            overrideToken = token
        )
        return res.ok
    }

    fun runDeepResearch(
        query: String,
        depth: String = "deep",
        language: String = "english"
    ): ResearchResult {
        val clean = query.trim()
        if (clean.isEmpty()) {
            return ResearchResult(ok = false, answer = "", query = "", depth = depth, error = "Enter a research question.")
        }
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/research/deep",
            jsonBody = AnkitaApiParser.buildResearchRequestJson(clean, depth, language),
            includeAuth = false,
            readTimeoutMs = 30_000
        )
        return if (res.ok) {
            AnkitaApiParser.parseResearchResponse(res.body)
        } else {
            ResearchResult(ok = false, answer = "", query = clean, depth = depth, error = res.error)
        }
    }

    /**
     * Streams a full AI chat reply over SSE (`POST /api/chat`) without truncating output.
     * Always invoke on a background thread.
     */
    fun streamChat(
        request: ChatStreamRequest,
        isCancelled: () -> Boolean = { false },
        onDelta: (String) -> Unit = {},
        onSentence: ((SentenceChunk) -> Unit)? = null
    ): ChatStreamResult {
        if (shuttingDown.get()) {
            return ChatStreamResult(ok = false, fullText = "", errorMessage = "API client is shutting down.")
        }
        val endpoint = AnkitaApiPolicy.resolveEndpointUrl(SecureDeviceStore.getBridgeUrl(appContext), "/api/chat")
            ?: return ChatStreamResult(
                ok = false,
                fullText = "",
                errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED,
                errorMessage = "Configure a valid HTTPS ANKITA server URL."
            )

        val reqId = requestRegistry.beginRequest()
            ?: return ChatStreamResult(ok = false, fullText = "", errorMessage = "API client is shutting down.")
        activeChatRequestId.set(reqId)
        fun aborted(): Boolean = shuttingDown.get() || isCancelled() || !requestRegistry.isActive(reqId)
        if (aborted()) {
            activeChatRequestId.compareAndSet(reqId, -1L)
            requestRegistry.finish(reqId, null)
            return ChatStreamResult(ok = false, fullText = "", errorMessage = "Cancelled")
        }

        val sentenceDispatcher = if (onSentence != null) {
            SentenceStreamDispatcher(turnId = reqId, isCancelled = ::aborted, onSentence = onSentence)
        } else null

        var conn: HttpURLConnection? = null
        return try {
            val created = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 7_000
                readTimeout = 30_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream")
            }
            conn = created
            if (!requestRegistry.register(reqId, created) || aborted()) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(ok = false, fullText = "", errorMessage = "Cancelled")
            }

            OutputStreamWriter(created.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(AnkitaApiParser.buildChatRequestJson(request))
                writer.flush()
            }

            val code = created.responseCode
            if (aborted()) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(ok = false, fullText = "", errorMessage = "Cancelled")
            }
            if (AnkitaApiPolicy.isRedirectStatus(code)) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(
                    ok = false,
                    fullText = "",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED,
                    errorMessage = "Server redirected ($code). Use a direct HTTPS deployment URL."
                )
            }
            if (code != 200) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(
                    ok = false,
                    fullText = "",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED,
                    errorMessage = "ANKITA server returned HTTP $code."
                )
            }
            if (AnkitaApiPolicy.isHtmlContentType(created.contentType)) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(
                    ok = false,
                    fullText = "",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED,
                    errorMessage = "Server returned HTML instead of an AI stream."
                )
            }

            val fullText = StringBuilder()
            var providerName = ""
            var modelName = ""
            var streamError: String? = null

            BufferedReader(InputStreamReader(created.inputStream, Charsets.UTF_8)).use { reader ->
                while (!aborted()) {
                    val line = reader.readLine() ?: break
                    when (val evt = AnkitaApiParser.parseChatSseLine(line)) {
                        is ChatStreamEvent.Delta -> {
                            fullText.append(evt.text)
                            onDelta(evt.text)
                            sentenceDispatcher?.append(evt.text)
                        }
                        is ChatStreamEvent.Done -> {
                            providerName = evt.providerName
                            modelName = evt.model
                        }
                        is ChatStreamEvent.Error -> {
                            streamError = evt.message
                        }
                        null -> Unit
                    }
                }
            }

            if (aborted()) {
                sentenceDispatcher?.clear()
                return ChatStreamResult(ok = false, fullText = fullText.toString(), errorMessage = "Cancelled")
            }

            sentenceDispatcher?.flush()
            val text = fullText.toString().trim()
            if (text.isNotEmpty()) {
                ChatStreamResult(ok = true, fullText = text, providerName = providerName, model = modelName)
            } else {
                ChatStreamResult(
                    ok = false,
                    fullText = "",
                    errorMessage = streamError ?: "No response received from AI providers."
                )
            }
        } catch (e: Exception) {
            sentenceDispatcher?.clear()
            if (aborted()) {
                ChatStreamResult(ok = false, fullText = "", errorMessage = "Cancelled")
            } else {
                val msg = AnkitaApiPolicy.redactErrorMessage(e.message)
                val isTimeout = msg.contains("timeout", ignoreCase = true)
                ChatStreamResult(
                    ok = false,
                    fullText = "",
                    errorCode = if (isTimeout) AutomationErrorCode.TIMEOUT else AutomationErrorCode.BRIDGE_DISCONNECTED,
                    errorMessage = if (isTimeout) "Connection timed out." else "Network error: $msg"
                )
            }
        } finally {
            activeChatRequestId.compareAndSet(reqId, -1L)
            requestRegistry.finish(reqId, conn)?.let { owned ->
                try { owned.disconnect() } catch (_: Exception) {}
            }
        }
    }

    private fun executeJsonRequest(
        method: String,
        apiPath: String,
        jsonBody: String?,
        includeAuth: Boolean,
        overrideToken: String? = null,
        readTimeoutMs: Int = 15_000
    ): RawHttpResult {
        if (shuttingDown.get()) {
            return RawHttpResult(false, 0, "", "API client is shutting down.")
        }
        val endpoint = AnkitaApiPolicy.resolveEndpointUrl(SecureDeviceStore.getBridgeUrl(appContext), apiPath)
            ?: return RawHttpResult(false, 0, "", "Configure a valid HTTPS ANKITA server URL.")

        val reqId = requestRegistry.beginRequest()
            ?: return RawHttpResult(false, 0, "", "API client is shutting down.")
        var conn: HttpURLConnection? = null
        var lastCode = 0
        return try {
            val created = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = 7_000
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                val tokenToUse = overrideToken ?: if (includeAuth) adminToken.get() else null
                AnkitaApiPolicy.buildAuthHeader(endpoint, tokenToUse)?.let { header ->
                    setRequestProperty("Authorization", header)
                }
            }
            conn = created
            if (!requestRegistry.register(reqId, created) || shuttingDown.get() || !requestRegistry.isActive(reqId)) {
                return RawHttpResult(false, 0, "", "Request cancelled.")
            }

            if (jsonBody != null) {
                OutputStreamWriter(created.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
            }

            val code = created.responseCode
            lastCode = code
            if (shuttingDown.get() || !requestRegistry.isActive(reqId)) {
                return RawHttpResult(false, code, "", "Request cancelled.")
            }
            if (AnkitaApiPolicy.isRedirectStatus(code)) {
                return RawHttpResult(false, code, "", "Server redirected ($code). Use a direct HTTPS URL.")
            }
            if (AnkitaApiPolicy.isHtmlContentType(created.contentType)) {
                return RawHttpResult(false, code, "", "Server returned HTML instead of JSON.")
            }
            val stream: InputStream? = if (code in 200..299) created.inputStream else created.errorStream
            val body: String? = if (stream != null) {
                stream.use {
                    CloudTtsProtocol.readBoundedUtf8(it, MAX_JSON_RESPONSE_BYTES) {
                        shuttingDown.get() || !requestRegistry.isActive(reqId)
                    }
                }
            } else {
                ""
            }
            val cancelled = shuttingDown.get() || !requestRegistry.isActive(reqId)
            AnkitaApiParser.evaluateJsonHttpResponse(code = code, body = body, cancelled = cancelled)
        } catch (_: CloudTtsPayloadTooLargeException) {
            RawHttpResult(false, lastCode, "", "Response exceeded 2 MB limit.")
        } catch (e: Exception) {
            if (shuttingDown.get() || !requestRegistry.isActive(reqId)) {
                RawHttpResult(false, lastCode, "", "Request cancelled.")
            } else {
                RawHttpResult(false, 0, "", AnkitaApiPolicy.redactErrorMessage(e.message ?: "Network error"))
            }
        } finally {
            requestRegistry.finish(reqId, conn)?.let { owned ->
                try { owned.disconnect() } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val MAX_JSON_RESPONSE_BYTES = 2 * 1024 * 1024
    }
}
