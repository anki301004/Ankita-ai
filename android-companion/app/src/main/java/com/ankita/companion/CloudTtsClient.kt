package com.ankita.companion

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Base64
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Classifies Cloud TTS outcomes so [TtsProviderRouter] can decide whether
 * to fall back to Android native TTS or abort immediately (Stop / Emergency Stop).
 */
enum class CloudTtsErrorKind {
    NONE,
    DISABLED_BY_POLICY,
    CANCELLED,
    BLOCKED_BY_SAFETY,
    MISSING_BASE_URL,
    REDIRECT_REJECTED,
    INVALID_CONTENT_TYPE,
    HTML_RESPONSE,
    HTTP_ERROR,
    QUOTA_EXCEEDED,
    BROWSER_FALLBACK,
    NETWORK_ERROR,
    TIMEOUT,
    INVALID_PAYLOAD,
    PAYLOAD_TOO_LARGE,
    AUDIO_DECODE_ERROR
}

data class CloudTtsConfig(
    val connectTimeoutMs: Int = 6_000,
    val readTimeoutMs: Int = 15_000,
    val maxJsonBytes: Int = 12 * 1024 * 1024,
    val maxAudioBytes: Int = 8 * 1024 * 1024,
    val maxTextChars: Int = 3_200
)

sealed class CloudTtsResult {
    class Audio(
        val bytes: ByteArray,
        val mimeType: String,
        val voice: String,
        val sampleRateHz: Int = DEFAULT_PCM_SAMPLE_RATE_HZ
    ) : CloudTtsResult() {
        fun wipe() {
            bytes.fill(0)
        }
    }

    data class Fallback(
        val kind: CloudTtsErrorKind,
        val reason: String,
        val httpCode: Int? = null
    ) : CloudTtsResult()

    companion object {
        const val DEFAULT_PCM_SAMPLE_RATE_HZ = 24_000
    }
}

class CloudTtsPayloadTooLargeException(message: String) : Exception(message)

/**
 * Pure-JVM protocol, validation, JSON serialization/parsing, and bounded reader
 * for ANKITA's existing `POST /api/tts` endpoint.
 *
 * Zero `org.json` or `android.*` dependencies so every path is unit-testable on pure JVM.
 */
object CloudTtsProtocol {
    const val DEFAULT_STYLE = "Warm, natural, clear assistant speaking smoothly"
    const val DEFAULT_MAX_AUDIO_BYTES = 8 * 1024 * 1024
    const val DEFAULT_MAX_TEXT_CHARS = 3_200

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    val ALLOWED_AUDIO_MIMES: Set<String> = setOf(
        "audio/wav",
        "audio/x-wav",
        "audio/wave",
        "audio/mpeg",
        "audio/mp3",
        "audio/ogg",
        "audio/mp4",
        "audio/aac",
        "audio/webm",
        "audio/pcm",
        "audio/l16"
    )

    fun isRedirectCode(httpCode: Int): Boolean = httpCode in REDIRECT_CODES

    fun parseBaseMimeType(rawMime: String?): String =
        rawMime.orEmpty()
            .substringBefore(';')
            .trim()
            .lowercase()

    fun parseSampleRateHz(rawMime: String?, defaultRateHz: Int = CloudTtsResult.DEFAULT_PCM_SAMPLE_RATE_HZ): Int {
        val raw = rawMime.orEmpty()
        val match = Regex("rate\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE).find(raw) ?: return defaultRateHz
        val parsed = match.groupValues[1].toIntOrNull() ?: return defaultRateHz
        return parsed.coerceIn(8_000, 48_000)
    }

    fun isAllowedAudioMimeType(rawMime: String?): Boolean =
        parseBaseMimeType(rawMime) in ALLOWED_AUDIO_MIMES

    fun isHtmlContentType(contentType: String?): Boolean {
        val lower = contentType.orEmpty().lowercase()
        return lower.contains("text/html") || lower.contains("application/xhtml+xml")
    }

    fun isValidJsonContentType(contentType: String?): Boolean {
        val lower = parseBaseMimeType(contentType)
        if (lower.isEmpty()) return false
        if (isHtmlContentType(contentType)) return false
        return lower == "application/json" || lower.endsWith("+json")
    }

    fun looksLikeHtmlBody(body: String): Boolean {
        val head = body.trimStart().take(128).lowercase()
        return head.startsWith("<!doctype html") ||
            head.startsWith("<html") ||
            head.startsWith("<head") ||
            head.startsWith("<body")
    }

    fun looksLikeQuotaError(message: String?): Boolean {
        val lower = message.orEmpty().lowercase()
        return lower.contains("429") ||
            lower.contains("quota") ||
            lower.contains("rate limit") ||
            lower.contains("resource_exhausted") ||
            lower.contains("per day") ||
            lower.contains("too many requests")
    }

    fun resolveEndpointUrl(rawBaseUrl: String?): String? {
        val normalized = PairingCredentialUtils.normalizeBridgeUrl(rawBaseUrl.orEmpty())
        if (!PairingCredentialUtils.isValidBridgeUrl(normalized)) return null
        return "$normalized/api/tts"
    }

    fun escapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun buildRequestJson(
        text: String,
        voiceName: String,
        style: String? = null,
        maxTextChars: Int = DEFAULT_MAX_TEXT_CHARS
    ): String {
        val safeText = text.trim().take(maxTextChars.coerceIn(1, DEFAULT_MAX_TEXT_CHARS))
        val safeVoice = VoicePreferencesStore.sanitizeVoiceName(voiceName)
        val safeStyle = style?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: DEFAULT_STYLE
        return buildString {
            append("{\"text\":\"")
            append(escapeJsonString(safeText))
            append("\",\"voiceName\":\"")
            append(escapeJsonString(safeVoice))
            append("\",\"style\":\"")
            append(escapeJsonString(safeStyle))
            append("\"}")
        }
    }

    /**
     * Minimal, strict top-level JSON string-field extractor (zero `org.json` dependency).
     * Properly skips nested objects/arrays and decodes standard JSON escapes.
     */
    fun extractJsonStringField(json: String, fieldName: String): String? {
        var idx = skipWs(json, 0)
        if (idx >= json.length || json[idx] != '{') return null
        idx++
        while (idx < json.length) {
            idx = skipWs(json, idx)
            if (idx >= json.length) return null
            if (json[idx] == '}') return null
            if (json[idx] != '"') return null

            val (key, afterKey) = readJsonString(json, idx) ?: return null
            idx = skipWs(json, afterKey)
            if (idx >= json.length || json[idx] != ':') return null
            idx = skipWs(json, idx + 1)
            if (idx >= json.length) return null

            if (key == fieldName) {
                return if (json[idx] == '"') {
                    readJsonString(json, idx)?.first
                } else {
                    null
                }
            }

            idx = skipJsonValue(json, idx) ?: return null
            idx = skipWs(json, idx)
            if (idx < json.length && json[idx] == ',') {
                idx++
            } else if (idx < json.length && json[idx] == '}') {
                return null
            } else {
                return null
            }
        }
        return null
    }

    private fun skipWs(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        return i
    }

    private fun readJsonString(s: String, startQuote: Int): Pair<String, Int>? {
        if (startQuote >= s.length || s[startQuote] != '"') return null
        val sb = StringBuilder()
        var i = startQuote + 1
        while (i < s.length) {
            val ch = s[i]
            if (ch == '"') return sb.toString() to (i + 1)
            if (ch == '\\') {
                if (i + 1 >= s.length) return null
                val esc = s[i + 1]
                when (esc) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000C'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 6 > s.length) return null
                        val hex = s.substring(i + 2, i + 6)
                        val code = hex.toIntOrNull(16) ?: return null
                        sb.append(code.toChar())
                        i += 6
                    }
                    else -> return null
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return null
    }

    private fun skipJsonValue(s: String, start: Int): Int? {
        if (start >= s.length) return null
        return when (s[start]) {
            '"' -> readJsonString(s, start)?.second
            '{' -> skipBalanced(s, start, '{', '}')
            '[' -> skipBalanced(s, start, '[', ']')
            else -> {
                var i = start
                while (i < s.length && s[i] != ',' && s[i] != '}' && s[i] != ']') i++
                i
            }
        }
    }

    private fun skipBalanced(s: String, start: Int, open: Char, close: Char): Int? {
        var depth = 0
        var i = start
        while (i < s.length) {
            when (s[i]) {
                '"' -> i = readJsonString(s, i)?.second ?: return null
                open -> { depth++; i++ }
                close -> {
                    depth--
                    i++
                    if (depth == 0) return i
                }
                else -> i++
            }
        }
        return null
    }

    /**
     * Verifies decoded audio bytes look like genuine audio (never HTML/JSON masquerading as audio).
     */
    fun validateAudioHeader(bytes: ByteArray, baseMime: String): Boolean {
        if (bytes.isEmpty()) return false
        val asciiHead = String(bytes, 0, minOf(bytes.size, 32), Charsets.ISO_8859_1)
            .trimStart()
            .lowercase()
        if (asciiHead.startsWith("<!doctype") ||
            asciiHead.startsWith("<html") ||
            asciiHead.startsWith("{\"error") ||
            asciiHead.startsWith("{\"fallback")
        ) {
            return false
        }

        return when (baseMime) {
            "audio/wav", "audio/x-wav", "audio/wave" -> {
                bytes.size >= 44 &&
                    bytes[0] == 'R'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte() &&
                    bytes[8] == 'W'.code.toByte() &&
                    bytes[9] == 'A'.code.toByte() &&
                    bytes[10] == 'V'.code.toByte() &&
                    bytes[11] == 'E'.code.toByte()
            }
            "audio/ogg" -> {
                bytes.size >= 4 &&
                    bytes[0] == 'O'.code.toByte() &&
                    bytes[1] == 'g'.code.toByte() &&
                    bytes[2] == 'g'.code.toByte() &&
                    bytes[3] == 'S'.code.toByte()
            }
            "audio/mpeg", "audio/mp3" -> {
                if (bytes.size < 4) return false
                val isId3 = bytes[0] == 'I'.code.toByte() &&
                    bytes[1] == 'D'.code.toByte() &&
                    bytes[2] == '3'.code.toByte()
                val isFrameSync = (bytes[0].toInt() and 0xFF) == 0xFF &&
                    (bytes[1].toInt() and 0xE0) == 0xE0
                isId3 || isFrameSync
            }
            "audio/mp4" -> {
                bytes.size >= 8 &&
                    bytes[4] == 'f'.code.toByte() &&
                    bytes[5] == 't'.code.toByte() &&
                    bytes[6] == 'y'.code.toByte() &&
                    bytes[7] == 'p'.code.toByte()
            }
            "audio/webm" -> {
                bytes.size >= 4 &&
                    (bytes[0].toInt() and 0xFF) == 0x1A &&
                    (bytes[1].toInt() and 0xFF) == 0x45 &&
                    (bytes[2].toInt() and 0xFF) == 0xDF &&
                    (bytes[3].toInt() and 0xFF) == 0xA3
            }
            "audio/aac" -> {
                if (bytes.size < 4) return false
                val isAdts = (bytes[0].toInt() and 0xFF) == 0xFF &&
                    (bytes[1].toInt() and 0xF0) == 0xF0
                val isFtyp = bytes.size >= 8 &&
                    bytes[4] == 'f'.code.toByte() &&
                    bytes[5] == 't'.code.toByte() &&
                    bytes[6] == 'y'.code.toByte() &&
                    bytes[7] == 'p'.code.toByte()
                isAdts || isFtyp
            }
            "audio/pcm", "audio/l16" -> {
                bytes.size >= 2 && (bytes.size % 2 == 0)
            }
            else -> false
        }
    }

    fun readBoundedUtf8(
        input: InputStream,
        maxBytes: Int,
        isCancelled: () -> Boolean
    ): String? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            if (isCancelled()) return null
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw CloudTtsPayloadTooLargeException("TTS response exceeded ${maxBytes} byte limit.")
            }
            out.write(buffer, 0, read)
        }
        if (isCancelled()) return null
        return out.toString(Charsets.UTF_8.name())
    }

    fun parseHttpResponse(
        httpCode: Int,
        contentType: String?,
        body: String,
        maxAudioBytes: Int = DEFAULT_MAX_AUDIO_BYTES
    ): CloudTtsResult {
        if (isRedirectCode(httpCode)) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.REDIRECT_REJECTED,
                reason = "Cloud TTS rejected redirect (HTTP $httpCode).",
                httpCode = httpCode
            )
        }

        if (isHtmlContentType(contentType) || looksLikeHtmlBody(body)) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.HTML_RESPONSE,
                reason = "Cloud TTS returned HTML instead of JSON audio.",
                httpCode = httpCode
            )
        }

        if (httpCode == 429) {
            val apiError = if (isValidJsonContentType(contentType)) extractJsonStringField(body, "error") else null
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.QUOTA_EXCEEDED,
                reason = apiError ?: "Cloud TTS rate limit or quota exceeded (HTTP 429).",
                httpCode = 429
            )
        }

        if (httpCode != 200) {
            val apiError = if (isValidJsonContentType(contentType)) extractJsonStringField(body, "error") else null
            val kind = if (looksLikeQuotaError(apiError)) {
                CloudTtsErrorKind.QUOTA_EXCEEDED
            } else {
                CloudTtsErrorKind.HTTP_ERROR
            }
            return CloudTtsResult.Fallback(
                kind = kind,
                reason = apiError ?: "Cloud TTS HTTP $httpCode error.",
                httpCode = httpCode
            )
        }

        if (!isValidJsonContentType(contentType)) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.INVALID_CONTENT_TYPE,
                reason = "Unexpected Content-Type from /api/tts: ${contentType ?: "missing"}.",
                httpCode = httpCode
            )
        }

        val fallback = extractJsonStringField(body, "fallback")
        if (!fallback.isNullOrBlank()) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.BROWSER_FALLBACK,
                reason = "Backend requested local fallback ($fallback).",
                httpCode = 200
            )
        }

        val errorMsg = extractJsonStringField(body, "error")
        if (!errorMsg.isNullOrBlank()) {
            val kind = if (looksLikeQuotaError(errorMsg)) {
                CloudTtsErrorKind.QUOTA_EXCEEDED
            } else {
                CloudTtsErrorKind.HTTP_ERROR
            }
            return CloudTtsResult.Fallback(
                kind = kind,
                reason = errorMsg,
                httpCode = 200
            )
        }

        val audioBase64 = extractJsonStringField(body, "audioBase64")?.trim().orEmpty()
        if (audioBase64.isEmpty()) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.INVALID_PAYLOAD,
                reason = "Cloud TTS response missing audioBase64.",
                httpCode = 200
            )
        }

        val estimatedBytes = (audioBase64.length.toLong() * 3L) / 4L
        if (estimatedBytes > maxAudioBytes.toLong()) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.PAYLOAD_TOO_LARGE,
                reason = "Cloud TTS audio exceeded safe in-memory limit.",
                httpCode = 200
            )
        }

        val rawMime = extractJsonStringField(body, "mimeType") ?: "audio/wav"
        val baseMime = parseBaseMimeType(rawMime)
        if (!isAllowedAudioMimeType(rawMime)) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.INVALID_CONTENT_TYPE,
                reason = "Unsupported Cloud TTS audio MIME type: $baseMime.",
                httpCode = 200
            )
        }

        val decoded = try {
            val compact = audioBase64.replace(Regex("\\s+"), "")
            Base64.getDecoder().decode(compact)
        } catch (e: IllegalArgumentException) {
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.AUDIO_DECODE_ERROR,
                reason = "Invalid Base64 audio payload: ${e.message ?: "decode error"}.",
                httpCode = 200
            )
        }

        if (decoded.size > maxAudioBytes) {
            decoded.fill(0)
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.PAYLOAD_TOO_LARGE,
                reason = "Decoded Cloud TTS audio exceeded $maxAudioBytes bytes.",
                httpCode = 200
            )
        }

        if (!validateAudioHeader(decoded, baseMime)) {
            decoded.fill(0)
            return CloudTtsResult.Fallback(
                kind = CloudTtsErrorKind.AUDIO_DECODE_ERROR,
                reason = "Cloud TTS audio header failed safety validation for $baseMime.",
                httpCode = 200
            )
        }

        val voice = VoicePreferencesStore.sanitizeVoiceName(extractJsonStringField(body, "voice"))
        val sampleRateHz = parseSampleRateHz(rawMime)
        return CloudTtsResult.Audio(
            bytes = decoded,
            mimeType = baseMime,
            voice = voice,
            sampleRateHz = sampleRateHz
        )
    }
}

/**
 * Pure-JVM HTTP response container for [CloudTtsFetchEngine].
 */
data class CloudTtsHttpResponse(
    val httpCode: Int,
    val contentType: String?,
    val body: String
)

/**
 * Pure-JVM Cloud TTS fetch orchestrator.
 * Reusable across Android runtime and unit tests without Android framework stubs.
 */
class CloudTtsFetchEngine(
    private val baseUrlProvider: () -> String?,
    private val executePost: (endpointUrl: String, jsonBody: String, isCancelled: () -> Boolean) -> CloudTtsHttpResponse,
    private val isSafetyBlocked: () -> Boolean = { false },
    private val config: CloudTtsConfig = CloudTtsConfig()
) {
    fun synthesize(
        text: String,
        voiceName: String,
        style: String? = null,
        isCancelled: () -> Boolean
    ): CloudTtsResult {
        if (isCancelled()) {
            return CloudTtsResult.Fallback(CloudTtsErrorKind.CANCELLED, "TTS request cancelled.")
        }
        if (isSafetyBlocked()) {
            return CloudTtsResult.Fallback(CloudTtsErrorKind.BLOCKED_BY_SAFETY, "Blocked by automation safety control.")
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return CloudTtsResult.Fallback(CloudTtsErrorKind.INVALID_PAYLOAD, "Empty TTS text.")
        }

        val endpointUrl = CloudTtsProtocol.resolveEndpointUrl(baseUrlProvider())
            ?: return CloudTtsResult.Fallback(
                CloudTtsErrorKind.MISSING_BASE_URL,
                "ANKITA server URL is not configured."
            )

        val requestJson = CloudTtsProtocol.buildRequestJson(
            text = cleanText,
            voiceName = voiceName,
            style = style,
            maxTextChars = config.maxTextChars
        )

        return try {
            val response = executePost(endpointUrl, requestJson, isCancelled)
            if (isCancelled()) {
                return CloudTtsResult.Fallback(CloudTtsErrorKind.CANCELLED, "TTS request cancelled during download.")
            }
            if (isSafetyBlocked()) {
                return CloudTtsResult.Fallback(CloudTtsErrorKind.BLOCKED_BY_SAFETY, "Blocked by automation safety control.")
            }
            CloudTtsProtocol.parseHttpResponse(
                httpCode = response.httpCode,
                contentType = response.contentType,
                body = response.body,
                maxAudioBytes = config.maxAudioBytes
            )
        } catch (e: CloudTtsPayloadTooLargeException) {
            CloudTtsResult.Fallback(
                CloudTtsErrorKind.PAYLOAD_TOO_LARGE,
                e.message ?: "Cloud TTS payload exceeded limit."
            )
        } catch (e: SocketTimeoutException) {
            if (isCancelled()) {
                CloudTtsResult.Fallback(CloudTtsErrorKind.CANCELLED, "TTS request cancelled.")
            } else {
                CloudTtsResult.Fallback(
                    CloudTtsErrorKind.TIMEOUT,
                    "Cloud TTS timed out: ${e.message ?: "timeout"}."
                )
            }
        } catch (e: Exception) {
            if (isCancelled()) {
                CloudTtsResult.Fallback(CloudTtsErrorKind.CANCELLED, "TTS request cancelled.")
            } else {
                val msg = e.message.orEmpty()
                val kind = if (msg.contains("timeout", ignoreCase = true)) {
                    CloudTtsErrorKind.TIMEOUT
                } else {
                    CloudTtsErrorKind.NETWORK_ERROR
                }
                CloudTtsResult.Fallback(
                    kind = kind,
                    reason = "Cloud TTS network error: ${msg.ifBlank { "connection failed" }}."
                )
            }
        }
    }
}

/**
 * Synchronized in-memory MediaDataSource so Cloud TTS audio is never persisted to disk
 * and can be zero-filled instantly on Stop, Emergency Stop, or Revoke.
 */
private class InMemoryAudioDataSource(initialBytes: ByteArray) : MediaDataSource() {
    private val lock = Any()
    private var data: ByteArray? = initialBytes

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        synchronized(lock) {
            val current = data ?: return -1
            if (position < 0 || position >= current.size) return -1
            val remaining = (current.size - position).toInt()
            val toRead = minOf(size, remaining)
            System.arraycopy(current, position.toInt(), buffer, offset, toRead)
            return toRead
        }
    }

    override fun getSize(): Long = synchronized(lock) {
        data?.size?.toLong() ?: -1L
    }

    override fun close() {
        wipe()
    }

    fun wipe() {
        synchronized(lock) {
            data?.fill(0)
            data = null
        }
    }
}

/**
 * Pure-JVM completion tracker guaranteeing exactly-once playback callbacks.
 */
internal class CloudPlaybackCompletionTracker(
    private val onFinished: (Boolean, String?) -> Unit
) {
    private val completed = AtomicBoolean(false)

    fun completeOnce(ok: Boolean, error: String?) {
        if (completed.compareAndSet(false, true)) {
            onFinished(ok, error)
        }
    }

    fun isCompleted(): Boolean = completed.get()
}

/**
 * Pure-JVM coordinator for active cloud playback cancellation callbacks.
 * Ensures `stopAndClear()` pops and invokes any waiting callback outside locks
 * and never triggers completion twice.
 */
internal class CloudPlaybackCancelCoordinator {
    private val lock = Any()
    private val epoch = AtomicLong(0L)
    private var activeTracker: CloudPlaybackCompletionTracker? = null

    fun currentEpoch(): Long = epoch.get()

    fun beginEpoch(): Long = epoch.incrementAndGet()

    fun register(expectedEpoch: Long, tracker: CloudPlaybackCompletionTracker): Boolean {
        synchronized(lock) {
            if (epoch.get() != expectedEpoch) return false
            activeTracker = tracker
            return true
        }
    }

    fun clearIfEpoch(expectedEpoch: Long) {
        synchronized(lock) {
            if (epoch.get() == expectedEpoch) {
                activeTracker = null
            }
        }
    }

    fun beginCancel(): Pair<Long, CloudPlaybackCompletionTracker?> {
        val nextEpoch = epoch.incrementAndGet()
        val popped = synchronized(lock) {
            val current = activeTracker
            activeTracker = null
            current
        }
        return nextEpoch to popped
    }

    fun cancelActive(reason: String = "Cloud TTS playback cancelled"): Long {
        val (nextEpoch, popped) = beginCancel()
        popped?.completeOnce(false, reason)
        return nextEpoch
    }
}

/**
 * Safely dispatches a PCM playback task onto [executor]. If the executor is already shutting down
 * and throws [RejectedExecutionException], wipes [audioBytes], runs [onRejectedCleanup], and
 * completes [tracker] exactly once with failure so waiting callers are never left blocked.
 */
internal fun submitPcmPlaybackTask(
    executor: Executor,
    audioBytes: ByteArray,
    tracker: CloudPlaybackCompletionTracker,
    onRejectedCleanup: () -> Unit = {},
    task: () -> Unit
): Boolean {
    return try {
        executor.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        audioBytes.fill(0)
        onRejectedCleanup()
        tracker.completeOnce(false, "Cloud TTS shutting down")
        false
    }
}

/**
 * Serializes [AudioTrack] playback parameter setup, `play()`, `write()`, and `release()`
 * under a single lock without nesting inside `playbackLock`, preventing concurrent native
 * state faults during Stop / Emergency Stop / Revoke / shutdown.
 */
private class ManagedAudioTrack(private val track: AudioTrack) {
    private val lock = Any()
    private var released = false

    fun startSafely(speechRate: Float, pitch: Float): Boolean {
        synchronized(lock) {
            if (released) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    track.playbackParams = PlaybackParams()
                        .setSpeed(speechRate)
                        .setPitch(pitch)
                } catch (_: Exception) {
                    // Device decoder may reject extreme PlaybackParams; continue at default speed/pitch.
                }
            }
            return try {
                track.play()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun writeChunk(bytes: ByteArray, offset: Int, size: Int): Int {
        synchronized(lock) {
            if (released) return -1
            return try {
                track.write(bytes, offset, size)
            } catch (_: Exception) {
                -1
            }
        }
    }

    fun releaseSafely() {
        synchronized(lock) {
            if (released) return
            released = true
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: Exception) {
            }
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * Zero-key Android Cloud TTS client using the existing backend `POST /api/tts`.
 *
 * Security & lifecycle guarantees:
 * - Zero API keys stored in the APK.
 * - Rejects HTTP redirects and HTML login pages.
 * - Decodes audio strictly in memory (zero temp files written to disk).
 * - Zero-fills in-memory audio buffers on Stop, Emergency Stop, Revoke, or completion.
 * - Cancellation disconnects sockets off the main thread via a dedicated daemon executor.
 * - Respects [AutomationControlState] before download and before playback.
 */
class CloudTtsClient(
    context: Context,
    private val config: CloudTtsConfig = CloudTtsConfig()
) : CloudTtsSynthesizer, CloudAudioPlayer {

    private val appContext = context.applicationContext
    private val shuttingDown = AtomicBoolean(false)
    private val cancelExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-cloud-tts-cancel").apply { isDaemon = true }
    }
    private val pcmExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ankita-cloud-tts-pcm").apply { isDaemon = true }
    }
    private val requestCoordinator = VoiceRequestCoordinator<HttpURLConnection>(
        onDisconnect = { conn -> conn.disconnect() },
        dispatchAsync = { task ->
            try {
                cancelExecutor.execute(task)
            } catch (_: Exception) {
            }
        }
    )

    private val playbackLock = Any()
    private val cancelCoordinator = CloudPlaybackCancelCoordinator()
    private var activeMediaPlayer: MediaPlayer? = null
    private var activeDataSource: InMemoryAudioDataSource? = null
    private var activeAudioTrack: ManagedAudioTrack? = null
    private var activeAudioBuffer: ByteArray? = null

    private val fetchEngine = CloudTtsFetchEngine(
        baseUrlProvider = { SecureDeviceStore.getBridgeUrl(appContext) },
        executePost = { endpointUrl, jsonBody, isCancelled ->
            performHttpPost(endpointUrl, jsonBody, isCancelled)
        },
        isSafetyBlocked = { AutomationControlState.isExecutionBlocked() },
        config = config
    )

    override fun synthesize(
        text: String,
        voiceName: String,
        style: String?,
        isCancelled: () -> Boolean
    ): CloudTtsResult = fetchEngine.synthesize(
        text = text,
        voiceName = voiceName,
        style = style,
        isCancelled = isCancelled
    )

    override fun cancelAndClear() {
        requestCoordinator.cancelActive()
        stopAndClear()
    }

    override fun stopAndClear() {
        val player: MediaPlayer?
        val ds: InMemoryAudioDataSource?
        val track: ManagedAudioTrack?
        val buf: ByteArray?
        val tracker: CloudPlaybackCompletionTracker?
        synchronized(playbackLock) {
            tracker = cancelCoordinator.beginCancel().second
            player = activeMediaPlayer
            activeMediaPlayer = null
            ds = activeDataSource
            activeDataSource = null
            track = activeAudioTrack
            activeAudioTrack = null
            buf = activeAudioBuffer
            activeAudioBuffer = null
        }

        try {
            player?.setOnCompletionListener(null)
            player?.setOnErrorListener(null)
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        try {
            ds?.wipe()
        } catch (_: Exception) {
        }
        track?.releaseSafely()
        buf?.fill(0)
        // Always release any caller awaiting playback completion outside playbackLock.
        tracker?.completeOnce(false, "Cloud TTS playback cancelled")
    }

    /**
     * Marks the client shutting down, cancels active requests/playback, wipes buffers,
     * and terminates owned daemon executors orderly so queued HTTP disconnects can run
     * without blocking the Android main thread.
     */
    fun shutdown() {
        shuttingDown.set(true)
        cancelAndClear()
        val allowAwait = !isAndroidMainThread()
        try {
            shutdownExecutorOrderly(
                executor = cancelExecutor,
                awaitTimeoutMs = 250L,
                allowAwait = allowAwait
            )
        } catch (_: Exception) {
        }
        try {
            shutdownExecutorOrderly(
                executor = pcmExecutor,
                awaitTimeoutMs = 250L,
                allowAwait = allowAwait
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Explicit alias for Stop / Emergency Stop / Revoke cleanup callers.
     */
    fun clearBuffers() = stopAndClear()

    override fun play(
        audio: CloudTtsResult.Audio,
        speechRate: Float,
        pitch: Float,
        isCancelled: () -> Boolean,
        onStarted: () -> Unit,
        onFinished: (Boolean, String?) -> Unit
    ) {
        val gate = AutomationControlState.checkExecutionAllowed("cloud_tts_play")
        if (shuttingDown.get() || !gate.ok || isCancelled()) {
            audio.wipe()
            onFinished(
                false,
                when {
                    shuttingDown.get() -> "Cloud TTS shutting down"
                    gate.ok -> "Cancelled"
                    else -> gate.message
                }
            )
            return
        }

        stopAndClear()
        val epoch = cancelCoordinator.beginEpoch()
        val safeRate = VoicePreferencesStore.clampSpeechRate(speechRate)
        val safePitch = VoicePreferencesStore.clampPitch(pitch)

        val baseMime = CloudTtsProtocol.parseBaseMimeType(audio.mimeType)
        if (baseMime == "audio/pcm" || baseMime == "audio/l16") {
            playPcmInMemory(audio, safeRate, safePitch, epoch, isCancelled, onStarted, onFinished)
        } else {
            playMediaInMemory(audio, safeRate, safePitch, epoch, isCancelled, onStarted, onFinished)
        }
    }

    private fun playMediaInMemory(
        audio: CloudTtsResult.Audio,
        speechRate: Float,
        pitch: Float,
        epoch: Long,
        isCancelled: () -> Boolean,
        onStarted: () -> Unit,
        onFinished: (Boolean, String?) -> Unit
    ) {
        val tracker = CloudPlaybackCompletionTracker(onFinished)
        fun aborted(): Boolean =
            shuttingDown.get() || cancelCoordinator.currentEpoch() != epoch ||
                isCancelled() || AutomationControlState.isExecutionBlocked()

        fun complete(ok: Boolean, error: String?) {
            synchronized(playbackLock) {
                cancelCoordinator.clearIfEpoch(epoch)
            }
            if (cancelCoordinator.currentEpoch() == epoch) {
                stopAndClear()
            } else {
                audio.wipe()
            }
            tracker.completeOnce(ok, error)
        }

        val dataSource = InMemoryAudioDataSource(audio.bytes)
        val player = MediaPlayer()
        var cancelledBeforeStart = false
        synchronized(playbackLock) {
            if (aborted() || !cancelCoordinator.register(epoch, tracker)) {
                dataSource.wipe()
                audio.wipe()
                try { player.release() } catch (_: Exception) {}
                cancelledBeforeStart = true
            } else {
                activeDataSource = dataSource
                activeMediaPlayer = player
                activeAudioBuffer = audio.bytes
            }
        }
        if (cancelledBeforeStart) {
            complete(false, "Cancelled before playback")
            return
        }

        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(dataSource)
            player.setOnCompletionListener {
                complete(true, null)
            }
            player.setOnErrorListener { _, what, extra ->
                complete(false, "Cloud audio playback error ($what/$extra).")
                true
            }
            player.prepare()
            if (aborted()) {
                complete(false, "Cancelled during audio prepare")
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    val params = PlaybackParams()
                        .setSpeed(speechRate)
                        .setPitch(pitch)
                    player.playbackParams = params
                } catch (_: Exception) {
                    // Device decoder may reject extreme PlaybackParams; continue at default speed/pitch.
                }
            }
            player.start()
            if (!aborted()) onStarted()
        } catch (e: Exception) {
            complete(false, "Cloud audio decode failed: ${e.message ?: "error"}.")
        }
    }

    private fun playPcmInMemory(
        audio: CloudTtsResult.Audio,
        speechRate: Float,
        pitch: Float,
        epoch: Long,
        isCancelled: () -> Boolean,
        onStarted: () -> Unit,
        onFinished: (Boolean, String?) -> Unit
    ) {
        val tracker = CloudPlaybackCompletionTracker(onFinished)
        fun aborted(): Boolean =
            shuttingDown.get() || cancelCoordinator.currentEpoch() != epoch ||
                isCancelled() || AutomationControlState.isExecutionBlocked()

        fun completePcm(ok: Boolean, err: String?) {
            synchronized(playbackLock) {
                cancelCoordinator.clearIfEpoch(epoch)
            }
            tracker.completeOnce(ok, err)
        }

        submitPcmPlaybackTask(
            executor = pcmExecutor,
            audioBytes = audio.bytes,
            tracker = tracker,
            onRejectedCleanup = {
                synchronized(playbackLock) {
                    cancelCoordinator.clearIfEpoch(epoch)
                }
            }
        ) {
            var managedTrack: ManagedAudioTrack? = null
            try {
                if (aborted()) {
                    audio.wipe()
                    completePcm(false, "Cancelled before PCM playback")
                    return@submitPcmPlaybackTask
                }
                val sampleRate = audio.sampleRateHz.coerceIn(8_000, 48_000)
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val rawTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                val holder = ManagedAudioTrack(rawTrack)
                managedTrack = holder

                var cancelledBeforeStart = false
                synchronized(playbackLock) {
                    if (aborted() || !cancelCoordinator.register(epoch, tracker)) {
                        cancelledBeforeStart = true
                    } else {
                        activeAudioTrack = holder
                        activeAudioBuffer = audio.bytes
                    }
                }
                if (cancelledBeforeStart) {
                    holder.releaseSafely()
                    audio.wipe()
                    completePcm(false, "Cancelled before PCM start")
                    return@submitPcmPlaybackTask
                }

                if (!holder.startSafely(speechRate, pitch)) {
                    completePcm(false, "AudioTrack start failed or cancelled")
                    return@submitPcmPlaybackTask
                }
                if (!aborted()) onStarted()

                val chunkSize = 4096
                var offset = 0
                while (offset < audio.bytes.size) {
                    if (aborted()) {
                        completePcm(false, "PCM playback cancelled")
                        return@submitPcmPlaybackTask
                    }
                    val toWrite = minOf(chunkSize, audio.bytes.size - offset)
                    val written = holder.writeChunk(audio.bytes, offset, toWrite)
                    if (written < 0) {
                        completePcm(false, "AudioTrack write error ($written).")
                        return@submitPcmPlaybackTask
                    }
                    offset += written
                }
                completePcm(true, null)
            } catch (e: Exception) {
                completePcm(false, "PCM playback error: ${e.message ?: "error"}.")
            } finally {
                if (cancelCoordinator.currentEpoch() == epoch) {
                    stopAndClear()
                } else {
                    managedTrack?.releaseSafely()
                    audio.wipe()
                }
            }
        }
    }

    private fun performHttpPost(
        endpointUrl: String,
        jsonBody: String,
        isCancelled: () -> Boolean
    ): CloudTtsHttpResponse {
        val reqGen = requestCoordinator.beginRequest()
        fun aborted(): Boolean = isCancelled() || !requestCoordinator.isCurrent(reqGen) || AutomationControlState.isExecutionBlocked()

        val created = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            connectTimeout = config.connectTimeoutMs
            readTimeout = config.readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }

        if (!requestCoordinator.register(reqGen, created) || aborted()) {
            try { created.disconnect() } catch (_: Exception) {}
            throw IllegalStateException("Cancelled")
        }

        try {
            OutputStreamWriter(created.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }
            if (aborted()) {
                throw IllegalStateException("Cancelled")
            }
            val code = created.responseCode
            val contentType = created.contentType
            val stream = if (code in 200..299) created.inputStream else created.errorStream
            val body = stream?.use {
                CloudTtsProtocol.readBoundedUtf8(it, config.maxJsonBytes, ::aborted)
            } ?: ""
            return CloudTtsHttpResponse(code, contentType, body)
        } finally {
            if (requestCoordinator.clear(reqGen, created)) {
                try { created.disconnect() } catch (_: Exception) {}
            }
        }
    }
}
