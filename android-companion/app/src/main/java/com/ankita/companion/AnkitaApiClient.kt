package com.ankita.companion

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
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
    val url: String,
    val snippet: String = ""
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
    val sources: List<ResearchSource> = emptyList(),
    val errorCode: AutomationErrorCode = if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED,
    val errorMessage: String? = null
)

sealed class ChatStreamEvent {
    data class ProviderSelected(
        val providerId: String,
        val providerName: String,
        val model: String,
        val attempt: Int
    ) : ChatStreamEvent()
    data class Delta(val text: String) : ChatStreamEvent()
    data class Sources(val sources: List<ResearchSource>) : ChatStreamEvent()
    data class Done(val providerName: String, val model: String) : ChatStreamEvent()
    data class Error(val message: String) : ChatStreamEvent()
}

data class ProviderPolicyRequest(
    val freeOnly: Boolean = true,
    val password: String = "",
    val confirmDisableFreeOnly: Boolean = false,
    val reason: String? = null
)

data class ProviderUpdateRequest(
    val name: String? = null,
    val endpoint: String? = null,
    val enabled: Boolean? = null,
    val priority: Int? = null,
    val model: String? = null,
    val models: List<String>? = null,
    val costClassification: String? = null,
    val freeAllowanceNote: String? = null,
    val runtimeApiKey: String? = null,
    val runtimeAccountId: String? = null
)

data class AddProviderRequest(
    val id: String? = null,
    val templateId: String? = null,
    val name: String,
    val endpoint: String? = null,
    val model: String,
    val models: List<String>? = null,
    val apiKey: String? = null,
    val accountId: String? = null,
    val priority: Int? = null,
    val enabled: Boolean? = null,
    val costClassification: String? = null,
    val freeConfirmed: Boolean = false,
    val freeAllowanceNote: String? = null
)

data class ProviderMutationResult(
    val ok: Boolean,
    val snapshot: ProvidersStatusSnapshot? = null,
    val error: String? = null
)

data class ProviderTestResult(
    val ok: Boolean,
    val latencyMs: Int? = null,
    val message: String = "",
    val status: String = "",
    val model: String = "",
    val snapshot: ProvidersStatusSnapshot? = null,
    val error: String? = null
)

data class OpenRouterVerifyResult(
    val ok: Boolean,
    val verifiedModels: List<String> = emptyList(),
    val blockedCount: Int = 0,
    val snapshot: ProvidersStatusSnapshot? = null,
    val error: String? = null
)

data class WikiSummaryResult(
    val ok: Boolean,
    val title: String = "",
    val description: String = "",
    val extract: String = "",
    val lang: String = "en",
    val url: String? = null,
    val error: String? = null
)

data class DictionaryDefinition(
    val definition: String,
    val example: String = ""
)

data class DictionaryMeaning(
    val partOfSpeech: String,
    val definitions: List<DictionaryDefinition> = emptyList(),
    val synonyms: List<String> = emptyList()
)

data class DictionaryResult(
    val ok: Boolean,
    val word: String = "",
    val phonetic: String = "",
    val meanings: List<DictionaryMeaning> = emptyList(),
    val sourceUrl: String? = null,
    val error: String? = null
)

data class WeatherResult(
    val ok: Boolean,
    val location: String = "",
    val temperatureC: Double? = null,
    val feelsLikeC: Double? = null,
    val humidity: Double? = null,
    val windKmh: Double? = null,
    val condition: String = "",
    val maxC: Double? = null,
    val minC: Double? = null,
    val rainChance: Double? = null,
    val sourceUrl: String? = null,
    val error: String? = null
)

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

    fun sanitizeCitationUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it.isWhitespace() || it.code < 33 || it.code > 126 }) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            val host = uri.host?.trim().orEmpty()
            if (host.isEmpty()) return null
            trimmed
        } catch (_: Exception) {
            null
        }
    }

    fun encodePathSegment(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 128) return null
        if (trimmed == "." || trimmed == ".." || trimmed.contains('/') || trimmed.contains('\\') ||
            trimmed.contains('\n') || trimmed.contains('\r') || trimmed.contains('\u0000')
        ) {
            return null
        }
        return try {
            URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        } catch (_: Exception) {
            null
        }
    }

    fun encodeQueryParam(raw: String): String = try {
        URLEncoder.encode(raw, "UTF-8")
    } catch (_: Exception) {
        raw.replace(Regex("[^A-Za-z0-9._\\-]"), "")
    }

    private val API_KEY_SECRET_REGEX = Regex(
        """\b(?:AIza[0-9A-Za-z_\-]{12,}|gsk_[0-9A-Za-z_\-]{12,}|sk-or-[0-9A-Za-z_\-]{10,}|sk-[0-9A-Za-z_\-]{16,})\b"""
    )

    fun redactErrorMessage(raw: String?): String {
        val clean = PairingCredentialUtils.sanitizeErrorMessage(raw)
        return clean
            .replace(Regex("Bearer\\s+(?:\\[REDACTED\\]|[A-Za-z0-9._\\-]+)", RegexOption.IGNORE_CASE), "Bearer [redacted]")
            .replace(API_KEY_SECRET_REGEX, "[redacted-key]")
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

    fun buildPolicyRequestJson(request: ProviderPolicyRequest): String = buildString {
        append("{\"freeOnly\":").append(request.freeOnly)
        append(",\"password\":\"").append(CloudTtsProtocol.escapeJsonString(request.password)).append("\"")
        append(",\"confirmDisableFreeOnly\":").append(request.confirmDisableFreeOnly)
        if (!request.reason.isNullOrBlank()) {
            append(",\"reason\":\"").append(CloudTtsProtocol.escapeJsonString(request.reason.take(200))).append("\"")
        }
        append('}')
    }

    fun buildReorderRequestJson(orderedIds: List<String>): String = buildString {
        append("{\"orderedIds\":[")
        orderedIds.map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { idx, id ->
            if (idx > 0) append(',')
            append('"').append(CloudTtsProtocol.escapeJsonString(id)).append('"')
        }
        append("]}")
    }

    fun buildStringListJson(items: List<String>): String = buildString {
        append('[')
        items.map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { idx, item ->
            if (idx > 0) append(',')
            append('"').append(CloudTtsProtocol.escapeJsonString(item)).append('"')
        }
        append(']')
    }

    fun buildProviderUpdateJson(request: ProviderUpdateRequest): String {
        val fields = mutableListOf<String>()
        request.name?.let { fields.add("\"name\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.endpoint?.let { fields.add("\"endpoint\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.enabled?.let { fields.add("\"enabled\":$it") }
        request.priority?.let { fields.add("\"priority\":$it") }
        request.model?.let { fields.add("\"model\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.models?.let { fields.add("\"models\":${buildStringListJson(it)}") }
        request.costClassification?.let { fields.add("\"costClassification\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.freeAllowanceNote?.let { fields.add("\"freeAllowanceNote\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.runtimeApiKey?.let { fields.add("\"runtimeApiKey\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        request.runtimeAccountId?.let { fields.add("\"runtimeAccountId\":\"${CloudTtsProtocol.escapeJsonString(it)}\"") }
        return "{${fields.joinToString(",")}}"
    }

    fun buildAddProviderJson(request: AddProviderRequest): String {
        val fields = mutableListOf<String>()
        request.id?.takeIf { it.isNotBlank() }?.let { fields.add("\"id\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        request.templateId?.takeIf { it.isNotBlank() }?.let { fields.add("\"templateId\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        fields.add("\"name\":\"${CloudTtsProtocol.escapeJsonString(request.name.trim())}\"")
        request.endpoint?.takeIf { it.isNotBlank() }?.let { fields.add("\"endpoint\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        fields.add("\"model\":\"${CloudTtsProtocol.escapeJsonString(request.model.trim())}\"")
        request.models?.let { fields.add("\"models\":${buildStringListJson(it)}") }
        request.apiKey?.takeIf { it.isNotBlank() }?.let { fields.add("\"apiKey\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        request.accountId?.takeIf { it.isNotBlank() }?.let { fields.add("\"accountId\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        request.priority?.let { fields.add("\"priority\":$it") }
        request.enabled?.let { fields.add("\"enabled\":$it") }
        request.costClassification?.takeIf { it.isNotBlank() }?.let { fields.add("\"costClassification\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        fields.add("\"freeConfirmed\":${request.freeConfirmed}")
        request.freeAllowanceNote?.takeIf { it.isNotBlank() }?.let { fields.add("\"freeAllowanceNote\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        return "{${fields.joinToString(",")}}"
    }

    fun buildAddProviderKeyJson(label: String?, apiKey: String): String {
        val fields = mutableListOf<String>()
        label?.takeIf { it.isNotBlank() }?.let { fields.add("\"label\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        fields.add("\"apiKey\":\"${CloudTtsProtocol.escapeJsonString(apiKey.trim())}\"")
        return "{${fields.joinToString(",")}}"
    }

    fun buildUpdateProviderKeyJson(label: String?, enabled: Boolean?, apiKey: String?): String {
        val fields = mutableListOf<String>()
        label?.let { fields.add("\"label\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        enabled?.let { fields.add("\"enabled\":$it") }
        apiKey?.takeIf { it.isNotBlank() }?.let { fields.add("\"apiKey\":\"${CloudTtsProtocol.escapeJsonString(it.trim())}\"") }
        return "{${fields.joinToString(",")}}"
    }

    fun buildTestProviderJson(keyId: String?): String =
        if (!keyId.isNullOrBlank()) "{\"keyId\":\"${CloudTtsProtocol.escapeJsonString(keyId.trim())}\"}"
        else "{}"

    fun parseSourcesArray(json: String, fieldName: String = "sources"): List<ResearchSource> {
        val sourcesArray = extractArraySlice(json, fieldName) ?: return emptyList()
        return splitTopLevelObjects(sourcesArray).mapNotNull { obj ->
            val rawUrl = CloudTtsProtocol.extractJsonStringField(obj, "url")
            val safeUrl = AnkitaApiPolicy.sanitizeCitationUrl(rawUrl) ?: return@mapNotNull null
            val title = CloudTtsProtocol.extractJsonStringField(obj, "title").orEmpty().trim().ifBlank { safeUrl }
            val snippet = (
                CloudTtsProtocol.extractJsonStringField(obj, "snippet")
                    ?: CloudTtsProtocol.extractJsonStringField(obj, "description")
                    ?: ""
                ).trim().take(320)
            ResearchSource(title = title, url = safeUrl, snippet = snippet)
        }.take(16)
    }

    fun parseChatSseLine(line: String): ChatStreamEvent? {
        if (!line.startsWith("data:")) return null
        val raw = line.removePrefix("data:").trim()
        if (raw.isEmpty() || raw == "[DONE]") return null
        return when (CloudTtsProtocol.extractJsonStringField(raw, "type")) {
            "provider" -> {
                val id = CloudTtsProtocol.extractJsonStringField(raw, "providerId").orEmpty()
                val name = CloudTtsProtocol.extractJsonStringField(raw, "providerName").orEmpty()
                val model = CloudTtsProtocol.extractJsonStringField(raw, "model").orEmpty()
                val rawAttempt = extractIntField(raw, "attempt") ?: 1
                if (id.isNotBlank() || name.isNotBlank() || model.isNotBlank()) {
                    ChatStreamEvent.ProviderSelected(
                        providerId = id,
                        providerName = name,
                        model = model,
                        attempt = if (rawAttempt >= 1) rawAttempt else 1
                    )
                } else {
                    null
                }
            }
            "delta" -> {
                val delta = CloudTtsProtocol.extractJsonStringField(raw, "text").orEmpty()
                if (delta.isNotEmpty()) ChatStreamEvent.Delta(delta) else null
            }
            "sources" -> {
                val parsed = parseSourcesArray(raw, "sources")
                if (parsed.isNotEmpty()) ChatStreamEvent.Sources(parsed) else null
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
        val sources = parseSourcesArray(json, "sources")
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

    fun parseProviderMutationResponse(json: String): ProviderMutationResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return ProviderMutationResult(ok = false, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val ok = extractBooleanField(json, "ok") ?: true
        val snapshotJson = extractObjectSlice(json, "snapshot")
        val snapshot = snapshotJson?.let { parseProvidersStatus(it) }
        return ProviderMutationResult(ok = ok, snapshot = snapshot, error = if (ok) null else "Provider update failed.")
    }

    fun parseProviderTestResponse(json: String): ProviderTestResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        val snapshot = extractObjectSlice(json, "snapshot")?.let { parseProvidersStatus(it) }
        if (!error.isNullOrBlank()) {
            return ProviderTestResult(ok = false, snapshot = snapshot, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val ok = extractBooleanField(json, "ok") ?: false
        val msg = AnkitaApiPolicy.redactErrorMessage(CloudTtsProtocol.extractJsonStringField(json, "message").orEmpty())
        return ProviderTestResult(
            ok = ok,
            latencyMs = extractIntField(json, "latencyMs"),
            message = msg,
            status = CloudTtsProtocol.extractJsonStringField(json, "status").orEmpty(),
            model = CloudTtsProtocol.extractJsonStringField(json, "model").orEmpty(),
            snapshot = snapshot,
            error = if (ok) null else msg.ifBlank { "Provider test failed." }
        )
    }

    fun parseOpenRouterVerifyResponse(json: String): OpenRouterVerifyResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        val snapshot = extractObjectSlice(json, "snapshot")?.let { parseProvidersStatus(it) }
        if (!error.isNullOrBlank()) {
            return OpenRouterVerifyResult(ok = false, snapshot = snapshot, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val verified = extractStringArray(json, "verified")
        val blockedCount = extractIntField(json, "blockedCount") ?: 0
        return OpenRouterVerifyResult(
            ok = true,
            verifiedModels = verified,
            blockedCount = blockedCount,
            snapshot = snapshot
        )
    }

    fun parseWikiSummaryResponse(json: String): WikiSummaryResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return WikiSummaryResult(ok = false, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val title = CloudTtsProtocol.extractJsonStringField(json, "title").orEmpty()
        val extract = CloudTtsProtocol.extractJsonStringField(json, "extract").orEmpty()
        return WikiSummaryResult(
            ok = extract.isNotBlank(),
            title = title,
            description = CloudTtsProtocol.extractJsonStringField(json, "description").orEmpty(),
            extract = extract,
            lang = CloudTtsProtocol.extractJsonStringField(json, "lang") ?: "en",
            url = AnkitaApiPolicy.sanitizeCitationUrl(CloudTtsProtocol.extractJsonStringField(json, "url")),
            error = if (extract.isBlank()) "No Wikipedia summary found." else null
        )
    }

    fun parseDictionaryResponse(json: String): DictionaryResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return DictionaryResult(ok = false, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val word = CloudTtsProtocol.extractJsonStringField(json, "word").orEmpty()
        val meaningsSlice = extractArraySlice(json, "meanings")
        val meanings = if (meaningsSlice != null) {
            splitTopLevelObjects(meaningsSlice).map { mObj ->
                val defsSlice = extractArraySlice(mObj, "definitions")
                val defs = if (defsSlice != null) {
                    splitTopLevelObjects(defsSlice).mapNotNull { dObj ->
                        val def = CloudTtsProtocol.extractJsonStringField(dObj, "definition").orEmpty().trim()
                        if (def.isEmpty()) null
                        else DictionaryDefinition(
                            definition = def,
                            example = CloudTtsProtocol.extractJsonStringField(dObj, "example").orEmpty().trim()
                        )
                    }
                } else emptyList()
                DictionaryMeaning(
                    partOfSpeech = CloudTtsProtocol.extractJsonStringField(mObj, "partOfSpeech") ?: "word",
                    definitions = defs,
                    synonyms = extractStringArray(mObj, "synonyms")
                )
            }
        } else emptyList()
        return DictionaryResult(
            ok = word.isNotBlank() && meanings.isNotEmpty(),
            word = word,
            phonetic = CloudTtsProtocol.extractJsonStringField(json, "phonetic").orEmpty(),
            meanings = meanings,
            sourceUrl = AnkitaApiPolicy.sanitizeCitationUrl(CloudTtsProtocol.extractJsonStringField(json, "sourceUrl")),
            error = if (word.isBlank() || meanings.isEmpty()) "No dictionary entry found." else null
        )
    }

    fun parseWeatherResponse(json: String): WeatherResult {
        val error = CloudTtsProtocol.extractJsonStringField(json, "error")
        if (!error.isNullOrBlank()) {
            return WeatherResult(ok = false, error = AnkitaApiPolicy.redactErrorMessage(error))
        }
        val location = CloudTtsProtocol.extractJsonStringField(json, "location").orEmpty()
        return WeatherResult(
            ok = location.isNotBlank(),
            location = location,
            temperatureC = extractDoubleField(json, "temperatureC"),
            feelsLikeC = extractDoubleField(json, "feelsLikeC"),
            humidity = extractDoubleField(json, "humidity"),
            windKmh = extractDoubleField(json, "windKmh"),
            condition = CloudTtsProtocol.extractJsonStringField(json, "condition").orEmpty(),
            maxC = extractDoubleField(json, "maxC"),
            minC = extractDoubleField(json, "minC"),
            rainChance = extractDoubleField(json, "rainChance"),
            sourceUrl = AnkitaApiPolicy.sanitizeCitationUrl(CloudTtsProtocol.extractJsonStringField(json, "sourceUrl")),
            error = if (location.isBlank()) "Could not load weather." else null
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

    fun extractDoubleField(json: String, fieldName: String): Double? {
        val match = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    private fun extractStringArray(json: String, fieldName: String): List<String> {
        val slice = extractArraySlice(json, fieldName) ?: return emptyList()
        val out = mutableListOf<String>()
        var i = 1
        while (i < slice.length - 1) {
            while (i < slice.length && (slice[i] == ' ' || slice[i] == '\t' || slice[i] == '\n' || slice[i] == '\r' || slice[i] == ',')) i++
            if (i >= slice.length || slice[i] != '"') break
            val sb = StringBuilder()
            i++
            var closed = false
            while (i < slice.length) {
                val ch = slice[i]
                if (ch == '\\' && i + 1 < slice.length) {
                    val esc = slice[i + 1]
                    when (esc) {
                        '"', '\\', '/' -> { sb.append(esc); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'b' -> { sb.append('\b'); i += 2 }
                        'f' -> { sb.append('\u000C'); i += 2 }
                        'u' -> {
                            if (i + 6 <= slice.length) {
                                slice.substring(i + 2, i + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                i += 6
                            } else { i = slice.length }
                        }
                        else -> { sb.append(esc); i += 2 }
                    }
                } else if (ch == '"') {
                    closed = true
                    i++
                    break
                } else {
                    sb.append(ch)
                    i++
                }
            }
            if (closed && sb.isNotEmpty()) out.add(sb.toString())
        }
        return out
    }

    private fun extractObjectSlice(json: String, fieldName: String): String? {
        val keyMatch = Regex("\"${Regex.escape(fieldName)}\"\\s*:\\s*\\{").find(json) ?: return null
        val start = keyMatch.range.last
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return json.substring(start, i + 1)
                    }
                }
            }
        }
        return null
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

    fun claimAdminPassword(password: String): AdminSessionResult {
        val gate = AutomationControlState.checkExecutionAllowed("admin_claim")
        if (!gate.ok) return AdminSessionResult(ok = false, error = gate.message)
        if (password.isBlank()) return AdminSessionResult(ok = false, error = "Enter a new admin password.")
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/providers/admin/claim",
            jsonBody = AnkitaApiParser.buildPasswordJson(password),
            includeAuth = false
        )
        if (!res.ok) return AdminSessionResult(ok = false, error = res.error)
        val token = AnkitaApiPolicy.sanitizeBearerToken(CloudTtsProtocol.extractJsonStringField(res.body, "token"))
            ?: return AdminSessionResult(ok = false, error = "Server did not return a valid session token.")
        adminToken.set(token)
        return AdminSessionResult(ok = true, tokenPresent = true)
    }

    fun updateProviderPolicy(request: ProviderPolicyRequest): ProviderMutationResult =
        executeAdminMutation("provider_policy", "POST", "/api/providers/policy", AnkitaApiParser.buildPolicyRequestJson(request))

    fun reorderProviders(orderedIds: List<String>): ProviderMutationResult {
        if (orderedIds.isEmpty()) return ProviderMutationResult(ok = false, error = "Provide at least one provider ID.")
        return executeAdminMutation("provider_reorder", "POST", "/api/providers/reorder", AnkitaApiParser.buildReorderRequestJson(orderedIds))
    }

    fun updateProvider(providerId: String, request: ProviderUpdateRequest): ProviderMutationResult {
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid provider ID.")
        return executeAdminMutation("provider_update", "POST", "/api/providers/$safeId", AnkitaApiParser.buildProviderUpdateJson(request))
    }

    fun addProvider(request: AddProviderRequest): ProviderMutationResult {
        if (request.name.isBlank() || request.model.isBlank()) {
            return ProviderMutationResult(ok = false, error = "Provider name and model are required.")
        }
        return executeAdminMutation("provider_add", "POST", "/api/providers", AnkitaApiParser.buildAddProviderJson(request))
    }

    fun addProviderKey(providerId: String, label: String?, apiKey: String): ProviderMutationResult {
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid provider ID.")
        if (apiKey.isBlank()) return ProviderMutationResult(ok = false, error = "Enter an API key.")
        return executeAdminMutation(
            "provider_key_add",
            "POST",
            "/api/providers/$safeId/keys",
            AnkitaApiParser.buildAddProviderKeyJson(label, apiKey)
        )
    }

    fun updateProviderKey(
        providerId: String,
        keyId: String,
        label: String? = null,
        enabled: Boolean? = null,
        apiKey: String? = null
    ): ProviderMutationResult {
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid provider ID.")
        val safeKeyId = AnkitaApiPolicy.encodePathSegment(keyId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid key ID.")
        return executeAdminMutation(
            "provider_key_update",
            "POST",
            "/api/providers/$safeId/keys/$safeKeyId",
            AnkitaApiParser.buildUpdateProviderKeyJson(label, enabled, apiKey)
        )
    }

    fun deleteProviderKey(providerId: String, keyId: String): ProviderMutationResult {
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid provider ID.")
        val safeKeyId = AnkitaApiPolicy.encodePathSegment(keyId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid key ID.")
        return executeAdminMutation("provider_key_delete", "DELETE", "/api/providers/$safeId/keys/$safeKeyId", null)
    }

    fun deleteProvider(providerId: String): ProviderMutationResult {
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderMutationResult(ok = false, error = "Invalid provider ID.")
        return executeAdminMutation("provider_delete", "DELETE", "/api/providers/$safeId", null)
    }

    fun testProvider(providerId: String, keyId: String? = null): ProviderTestResult {
        val gate = AutomationControlState.checkExecutionAllowed("provider_test")
        if (!gate.ok) return ProviderTestResult(ok = false, error = gate.message)
        if (!hasAdminSession()) return ProviderTestResult(ok = false, error = "Admin sign-in required.")
        val safeId = AnkitaApiPolicy.encodePathSegment(providerId)
            ?: return ProviderTestResult(ok = false, error = "Invalid provider ID.")
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/providers/$safeId/test",
            jsonBody = AnkitaApiParser.buildTestProviderJson(keyId),
            includeAuth = true,
            readTimeoutMs = 25_000
        )
        return if (res.ok) AnkitaApiParser.parseProviderTestResponse(res.body)
        else ProviderTestResult(ok = false, error = res.error)
    }

    fun verifyOpenRouterModels(): OpenRouterVerifyResult {
        val gate = AutomationControlState.checkExecutionAllowed("provider_verify_models")
        if (!gate.ok) return OpenRouterVerifyResult(ok = false, error = gate.message)
        if (!hasAdminSession()) return OpenRouterVerifyResult(ok = false, error = "Admin sign-in required.")
        val res = executeJsonRequest(
            method = "POST",
            apiPath = "/api/providers/openrouter/verify-models",
            jsonBody = "{}",
            includeAuth = true,
            readTimeoutMs = 25_000
        )
        return if (res.ok) AnkitaApiParser.parseOpenRouterVerifyResponse(res.body)
        else OpenRouterVerifyResult(ok = false, error = res.error)
    }

    fun clearProviderLogs(): ProviderMutationResult =
        executeAdminMutation("provider_logs_clear", "POST", "/api/providers/logs/clear", "{}")

    private fun executeAdminMutation(
        actionName: String,
        method: String,
        apiPath: String,
        jsonBody: String?
    ): ProviderMutationResult {
        val gate = AutomationControlState.checkExecutionAllowed(actionName)
        if (!gate.ok) return ProviderMutationResult(ok = false, error = gate.message)
        if (!hasAdminSession()) return ProviderMutationResult(ok = false, error = "Admin sign-in required.")
        val res = executeJsonRequest(
            method = method,
            apiPath = apiPath,
            jsonBody = jsonBody,
            includeAuth = true
        )
        return if (res.ok) AnkitaApiParser.parseProviderMutationResponse(res.body)
        else ProviderMutationResult(ok = false, error = res.error)
    }

    fun fetchWikiSummary(query: String, lang: String = "en"): WikiSummaryResult {
        val clean = query.trim().take(120)
        if (clean.isEmpty()) return WikiSummaryResult(ok = false, error = "Enter a topic to search.")
        val safeLang = if (lang.equals("hi", ignoreCase = true)) "hi" else "en"
        val res = executeJsonRequest(
            method = "GET",
            apiPath = "/api/free/wiki?q=${AnkitaApiPolicy.encodeQueryParam(clean)}&lang=$safeLang",
            jsonBody = null,
            includeAuth = false
        )
        return if (res.ok) AnkitaApiParser.parseWikiSummaryResponse(res.body)
        else WikiSummaryResult(ok = false, error = res.error)
    }

    fun defineWord(word: String): DictionaryResult {
        val clean = word.trim().take(60)
        if (clean.isEmpty()) return DictionaryResult(ok = false, error = "Enter a word to define.")
        val res = executeJsonRequest(
            method = "GET",
            apiPath = "/api/free/define?word=${AnkitaApiPolicy.encodeQueryParam(clean)}",
            jsonBody = null,
            includeAuth = false
        )
        return if (res.ok) AnkitaApiParser.parseDictionaryResponse(res.body)
        else DictionaryResult(ok = false, error = res.error)
    }

    fun fetchWeather(city: String = "Gaya"): WeatherResult {
        val clean = city.trim().ifBlank { "Gaya" }.take(80)
        val res = executeJsonRequest(
            method = "GET",
            apiPath = "/api/free/weather?city=${AnkitaApiPolicy.encodeQueryParam(clean)}",
            jsonBody = null,
            includeAuth = false
        )
        return if (res.ok) AnkitaApiParser.parseWeatherResponse(res.body)
        else WeatherResult(ok = false, error = res.error)
    }

    /**
     * Streams a full AI chat reply over SSE (`POST /api/chat`) without truncating output.
     * Always invoke on a background thread.
     */
    fun streamChat(
        request: ChatStreamRequest,
        isCancelled: () -> Boolean = { false },
        onDelta: (String) -> Unit = {},
        onSentence: ((SentenceChunk) -> Unit)? = null,
        onSources: (List<ResearchSource>) -> Unit = {},
        onProviderSelected: (ChatStreamEvent.ProviderSelected) -> Unit = {}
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
            val collectedSources = LinkedHashMap<String, ResearchSource>()
            var providerName = ""
            var modelName = ""
            var streamError: String? = null

            BufferedReader(InputStreamReader(created.inputStream, Charsets.UTF_8)).use { reader ->
                while (!aborted()) {
                    val line = reader.readLine() ?: break
                    when (val evt = AnkitaApiParser.parseChatSseLine(line)) {
                        is ChatStreamEvent.ProviderSelected -> {
                            providerName = evt.providerName
                            modelName = evt.model
                            onProviderSelected(evt)
                        }
                        is ChatStreamEvent.Delta -> {
                            fullText.append(evt.text)
                            onDelta(evt.text)
                            sentenceDispatcher?.append(evt.text)
                        }
                        is ChatStreamEvent.Sources -> {
                            for (src in evt.sources) {
                                collectedSources.putIfAbsent(src.url, src)
                            }
                            onSources(collectedSources.values.toList())
                        }
                        is ChatStreamEvent.Done -> {
                            if (evt.providerName.isNotBlank()) providerName = evt.providerName
                            if (evt.model.isNotBlank()) modelName = evt.model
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
                return ChatStreamResult(
                    ok = false,
                    fullText = fullText.toString(),
                    sources = collectedSources.values.toList(),
                    errorMessage = "Cancelled"
                )
            }

            sentenceDispatcher?.flush()
            val text = fullText.toString().trim()
            if (text.isNotEmpty()) {
                ChatStreamResult(
                    ok = true,
                    fullText = text,
                    providerName = providerName,
                    model = modelName,
                    sources = collectedSources.values.toList()
                )
            } else {
                ChatStreamResult(
                    ok = false,
                    fullText = "",
                    sources = collectedSources.values.toList(),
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
        } catch (_: ProtocolException) {
            RawHttpResult(
                false,
                0,
                "",
                "HTTP $method is not supported by Android HttpURLConnection on this device."
            )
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
