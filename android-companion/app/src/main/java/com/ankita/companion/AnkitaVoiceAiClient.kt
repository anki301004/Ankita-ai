package com.ankita.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

data class AnkitaAiReply(
    val ok: Boolean,
    val text: String,
    val providerName: String = "",
    val model: String = "",
    val errorCode: AutomationErrorCode = if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED
)

/**
 * Zero-key Android client for ANKITA's existing /api/chat SSE endpoint.
 *
 * Security & Zero-Cost guarantees:
 * - Zero AI API keys stored in the Android APK.
 * - Reuses the backend's configured multi-provider failover (Gemini -> Groq -> OpenRouter Free -> Cloudflare Workers AI).
 * - Preserves FREE_ONLY=true and web search grounding on the backend.
 * - Supports instant cancellation on barge-in / Stop.
 */
class AnkitaVoiceAiClient(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        "ankita_companion_prefs",
        Context.MODE_PRIVATE
    )
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    fun resolveConfiguredBaseUrl(): String? {
        val raw = (prefs.getString("bridge_url", "") ?: "").trim().trimEnd('/')
        if (!raw.startsWith("https://") && !raw.startsWith("http://")) return null
        val apiIdx = raw.indexOf("/api/")
        val cleaned = if (apiIdx > 8) raw.substring(0, apiIdx) else raw
        val finalUrl = cleaned.substringBefore("?").trimEnd('/')
        if (finalUrl == "https://" || finalUrl == "http://" || finalUrl.length < 10) return null
        return finalUrl
    }

    fun cancelActiveRequest() {
        activeConnection.getAndSet(null)?.let { conn ->
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Blocking SSE chat call (always invoke on a background thread).
     */
    fun ask(
        userMessage: String,
        history: List<ConversationTurn>,
        isCancelled: () -> Boolean
    ): AnkitaAiReply {
        val baseUrl = resolveConfiguredBaseUrl()
            ?: return AnkitaAiReply(
                ok = false,
                text = "Add your public ANKITA server URL in the app to answer general questions in the background. Local phone commands like torch, volume, and open YouTube still work right now.",
                errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
            )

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

            conn = (URL("$baseUrl/api/chat").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 6_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream")
            }
            activeConnection.set(conn)

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }

            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                return AnkitaAiReply(
                    ok = false,
                    text = "Your ANKITA URL redirected to a login page. Use a deployed public URL without login redirects for background AI replies.",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }
            if (code != 200) {
                return AnkitaAiReply(
                    ok = false,
                    text = "ANKITA server returned HTTP $code. Trying again on the next turn.",
                    errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED
                )
            }

            val contentType = (conn.contentType ?: "").lowercase()
            if (contentType.contains("text/html")) {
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

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (!isCancelled()) {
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
                        "delta" -> fullText.append(evt.optString("text", ""))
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

            if (isCancelled()) {
                return AnkitaAiReply(
                    ok = false,
                    text = "",
                    errorCode = AutomationErrorCode.ACTION_REJECTED
                )
            }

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
            if (isCancelled()) {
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
            activeConnection.compareAndSet(conn, null)
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun cleanForSpeech(raw: String): String =
        raw.replace(Regex("[*`#_|>]+"), " ")
            .replace(Regex("\\[(.*?)\\]\\((.*?)\\)"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(600)
}
