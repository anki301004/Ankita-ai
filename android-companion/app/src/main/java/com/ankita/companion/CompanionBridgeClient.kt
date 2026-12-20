package com.ankita.companion

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight zero-dependency HTTP bridge client that connects the Android Companion
 * to Ankita's live voice server (/api/bridge/poll & /api/bridge/ack).
 *
 * When paired with the same 6-character code shown inside Ankita Talk Live,
 * spoken screen commands execute directly on the phone via [GestureAccessibilityService].
 */
class CompanionBridgeClient(private val scope: CoroutineScope) {

    private var pollJob: Job? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusText = MutableStateFlow("Disconnected")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    fun start(rawBaseUrl: String, rawPairCode: String) {
        stop()
        val baseUrl = rawBaseUrl.trim().trimEnd('/')
        val pairCode = rawPairCode.trim().uppercase()
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) {
            _statusText.value = "Enter a valid https:// or http:// server URL"
            return
        }
        if (pairCode.length < 4) {
            _statusText.value = "Pair code must be 4-12 characters"
            return
        }

        _isRunning.value = true
        _statusText.value = "Connecting ($pairCode)..."
        GestureAccessibilityService.emitLog("Bridge started for $pairCode")

        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val encoded = URLEncoder.encode(pairCode, "UTF-8")
                    val conn = (URL("$baseUrl/api/bridge/poll?pairCode=$encoded").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    val code = conn.responseCode
                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        conn.disconnect()
                        _statusText.value = "Live Connected ($pairCode)"
                        val json = JSONObject(body)
                        if (!json.isNull("command")) {
                            val cmd = json.getJSONObject("command")
                            handleCommand(baseUrl, pairCode, cmd)
                        }
                    } else {
                        conn.disconnect()
                        _statusText.value = "Server HTTP $code"
                    }
                } catch (e: Exception) {
                    _statusText.value = "Waiting for server: ${e.message ?: "network error"}"
                }
                delay(650L)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        if (_isRunning.value) {
            _isRunning.value = false
            _statusText.value = "Disconnected"
            GestureAccessibilityService.emitLog("Bridge disconnected")
        }
    }

    private fun handleCommand(baseUrl: String, pairCode: String, cmd: JSONObject) {
        val id = cmd.optString("id", "")
        val action = cmd.optString("action", "")
        val service = GestureAccessibilityService.instance
        if (service == null) {
            postAck(baseUrl, pairCode, id, "error", "Accessibility Service is not enabled")
            return
        }

        val x = if (cmd.has("x") && !cmd.isNull("x")) cmd.optDouble("x", 0.5).toFloat() else 0.5f
        val y = if (cmd.has("y") && !cmd.isNull("y")) cmd.optDouble("y", 0.5).toFloat() else 0.5f
        val endX = if (cmd.has("endX") && !cmd.isNull("endX")) cmd.optDouble("endX", x.toDouble()).toFloat() else x
        val endY = if (cmd.has("endY") && !cmd.isNull("endY")) cmd.optDouble("endY", y.toDouble()).toFloat() else y
        val text = cmd.optString("text", "")
        val durationMs = if (cmd.has("durationMs") && !cmd.isNull("durationMs")) cmd.optLong("durationMs", 350L) else 350L

        when (action) {
            "tap" -> service.tapNormalized(x, y) { status ->
                postAck(baseUrl, pairCode, id, ackStatus(status), status.toString())
            }
            "long_press" -> service.longPressNormalized(x, y, durationMs.coerceAtLeast(500L)) { status ->
                postAck(baseUrl, pairCode, id, ackStatus(status), status.toString())
            }
            "swipe" -> service.swipeNormalized(x, y, endX, endY, durationMs) { status ->
                postAck(baseUrl, pairCode, id, ackStatus(status), status.toString())
            }
            "scroll_down" -> service.scrollDown(durationMs) { status ->
                postAck(baseUrl, pairCode, id, ackStatus(status), status.toString())
            }
            "scroll_up" -> service.scrollUp(durationMs) { status ->
                postAck(baseUrl, pairCode, id, ackStatus(status), status.toString())
            }
            "click_text" -> {
                val (ok, msg) = service.clickNodeByText(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "type_text" -> {
                val (ok, msg) = service.typeText(text, submitSearch = false)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "search" -> {
                val (ok, msg) = service.searchOnScreen(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "press_back" -> {
                val ok = service.performBack()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", if (ok) "Pressed Back" else "Back failed")
            }
            "press_home" -> {
                val ok = service.performHome()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", if (ok) "Pressed Home" else "Home failed")
            }
            "open_recents" -> {
                val ok = service.performRecents()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", if (ok) "Opened Recents" else "Recents failed")
            }
            "open_settings" -> {
                val (ok, msg) = service.openSettingsPanel(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "open_app" -> {
                val (ok, msg) = service.openAppByName(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "open_url" -> {
                val (ok, msg) = service.openUri(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            else -> postAck(baseUrl, pairCode, id, "error", "Unsupported action: $action")
        }
    }

    private fun ackStatus(status: GestureDispatchStatus): String = when (status) {
        is GestureDispatchStatus.Completed -> "ok"
        is GestureDispatchStatus.Cancelled -> "cancelled"
        is GestureDispatchStatus.Rejected -> "error"
    }

    private fun postAck(baseUrl: String, pairCode: String, id: String, status: String, message: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("pairCode", pairCode)
                    put("id", id)
                    put("status", status)
                    put("message", message.take(200))
                }.toString()
                val conn = (URL("$baseUrl/api/bridge/ack").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("Content-Type", "application/json")
                }
                OutputStreamWriter(conn.outputStream).use { it.write(payload) }
                conn.responseCode
                conn.disconnect()
            } catch (_: Exception) {
                // Non-fatal ack failure
            }
        }
    }
}
