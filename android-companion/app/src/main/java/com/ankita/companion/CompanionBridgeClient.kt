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

    private val _activeProviderSummary = MutableStateFlow("Zero-Cost Multi-API Ready")
    val activeProviderSummary: StateFlow<String> = _activeProviderSummary.asStateFlow()

    /**
     * Fetches masked, read-only status from the backend's Zero-Cost Multi-API Manager.
     * No AI API keys are ever stored in or sent to the Android APK.
     */
    fun refreshProviderSummary(rawBaseUrl: String) {
        val baseUrl = rawBaseUrl.trim().trimEnd('/').substringBefore("?")
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) return
        scope.launch(Dispatchers.IO) {
            try {
                val conn = (URL("$baseUrl/api/providers/status").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 3500
                    readTimeout = 3500
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val active = json.optString("activeProviderName", "None")
                    val ready = json.optInt("operationalCount", 0)
                    val freeOnly = json.optJSONObject("policy")?.optBoolean("FREE_ONLY", true) ?: true
                    _activeProviderSummary.value = if (freeOnly) {
                        "Active: $active ($ready free ready · Zero-Cost)"
                    } else {
                        "Active: $active ($ready ready)"
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
                // Non-fatal read-only status fetch
            }
        }
    }

    fun start(rawBaseUrl: String, rawPairCode: String) {
        stop()
        var baseUrl = rawBaseUrl.trim().trimEnd('/')
        // Strip accidentally pasted /api/... subpaths or query strings
        val apiIdx = baseUrl.indexOf("/api/")
        if (apiIdx > 8) baseUrl = baseUrl.substring(0, apiIdx)
        baseUrl = baseUrl.substringBefore("?").trimEnd('/')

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
                        instanceFollowRedirects = false
                        connectTimeout = 4500
                        readTimeout = 4500
                        setRequestProperty("Accept", "application/json")
                    }
                    val code = conn.responseCode
                    val contentType = (conn.contentType ?: "").lowercase()

                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location") ?: ""
                        conn.disconnect()
                        _statusText.value = if (loc.contains("cookie_check") || loc.contains("accounts.google")) {
                            "Blocked by AI Studio login redirect. Use Direct Phone Mode (127.0.0.1:8765) in Chrome on this phone, or a deployed public URL."
                        } else {
                            "Server redirected (HTTP $code). Use your direct public backend URL."
                        }
                        delay(2500L)
                        continue
                    }

                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        conn.disconnect()
                        val trimmed = body.trimStart()
                        if (contentType.contains("text/html") || trimmed.startsWith("<")) {
                            _statusText.value =
                                "Server returned an HTML login page instead of JSON. Use Direct Phone Mode (127.0.0.1:8765) in Chrome on this phone, or a published public URL."
                            delay(2500L)
                            continue
                        }
                        val json = JSONObject(body)
                        _statusText.value = "Live Connected ($pairCode)"
                        if (!json.isNull("command")) {
                            val cmd = json.getJSONObject("command")
                            handleCommand(baseUrl, pairCode, cmd)
                        }
                    } else {
                        conn.disconnect()
                        _statusText.value = "Server HTTP $code — check URL & pair code"
                    }
                } catch (e: Exception) {
                    val msg = e.message ?: "network error"
                    _statusText.value = if (msg.contains("<!doctype", ignoreCase = true) || msg.contains("JSONObject", ignoreCase = true)) {
                        "Server returned HTML instead of JSON. Use Direct Phone Mode (127.0.0.1:8765) in Chrome on this phone, or a published public URL."
                    } else {
                        "Waiting for server: $msg"
                    }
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
            "set_flashlight" -> {
                val (ok, msg) = service.setFlashlight(text.ifBlank { "toggle" })
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "set_volume" -> {
                val (ok, msg) = service.adjustDeviceVolume(text)
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "open_notifications" -> {
                val ok = service.openNotificationsShade()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", if (ok) "Opened notifications" else "Failed")
            }
            "open_quick_settings" -> {
                val ok = service.openQuickSettingsShade()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", if (ok) "Opened Quick Settings" else "Failed")
            }
            "lock_screen" -> {
                val (ok, msg) = service.lockDeviceScreen()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "take_screenshot" -> {
                val (ok, msg) = service.takeDeviceScreenshot()
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "set_native_alarm" -> {
                val parts = text.split("|", limit = 2)
                val (ok, msg) = service.setNativeAlarm(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
                postAck(baseUrl, pairCode, id, if (ok) "ok" else "error", msg)
            }
            "set_native_timer" -> {
                val parts = text.split("|", limit = 2)
                val secs = parts.getOrElse(0) { "60" }.toIntOrNull() ?: 60
                val (ok, msg) = service.setNativeTimer(secs, parts.getOrElse(1) { "" })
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
