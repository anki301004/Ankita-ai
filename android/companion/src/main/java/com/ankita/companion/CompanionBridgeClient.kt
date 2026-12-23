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
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight zero-dependency HTTP bridge client that connects the Android Companion
 * to Ankita's live voice server (/api/bridge/poll & /api/bridge/ack).
 *
 * Reliability guarantees:
 * - Tracks explicit [BridgeConnectionState]: DISCONNECTED, RECONNECTING, CONNECTED.
 * - Uses bounded exponential backoff to auto-reconnect without requiring an app restart.
 * - Prevents duplicate concurrent poll loops via a monotonic generation counter.
 * - Deduplicates repeated command IDs via [CommandDeduplicator].
 * - Sends structured [AutomationErrorCode] values in /api/bridge/ack.
 */
data class BridgeDiagnostics(
    val baseUrlHost: String = "Not configured",
    val lastHttpCode: Int? = null,
    val lastSuccessAtMs: Long = 0L,
    val lastError: String = "",
    val retryAttempt: Int = 0,
    val commandsExecuted: Int = 0,
    val commandsRejected: Int = 0
)

class CompanionBridgeClient(private val scope: CoroutineScope) {

    private var pollJob: Job? = null
    private val sessionGeneration = AtomicLong(0L)
    private val backoff = ReconnectBackoff(baseMs = 900L, maxMs = 15_000L)
    private val deduplicator = CommandDeduplicator(windowMs = 6_000L, maxEntries = 64)

    @Volatile
    private var lastBaseUrl: String = ""
    @Volatile
    private var lastPairCode: String = ""

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _connectionState = MutableStateFlow(BridgeConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BridgeConnectionState> = _connectionState.asStateFlow()

    private val _statusText = MutableStateFlow("Disconnected")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _diagnostics = MutableStateFlow(BridgeDiagnostics())
    val diagnostics: StateFlow<BridgeDiagnostics> = _diagnostics.asStateFlow()

    private val _activeProviderSummary = MutableStateFlow("Zero-Cost Multi-API Ready")
    val activeProviderSummary: StateFlow<String> = _activeProviderSummary.asStateFlow()

    /**
     * Fetches masked, read-only status from the backend's Zero-Cost Multi-API Manager.
     * No AI API keys are ever stored in or sent to the Android APK.
     */
    fun refreshProviderSummary(rawBaseUrl: String) {
        val baseUrl = PairingCredentialUtils.normalizeBridgeUrl(rawBaseUrl)
        if (!PairingCredentialUtils.isValidBridgeUrl(baseUrl)) return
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
        if (AutomationControlState.isEmergencyStopped()) {
            _connectionState.value = BridgeConnectionState.DISCONNECTED
            _statusText.value = "Blocked by Emergency Stop — tap Resume in Security Center"
            _diagnostics.value = _diagnostics.value.copy(
                lastError = "Emergency Stop active"
            )
            return
        }

        val baseUrl = PairingCredentialUtils.normalizeBridgeUrl(rawBaseUrl)
        val pairCode = PairingCredentialUtils.normalizePairCode(rawPairCode)
        val maskedCode = PairingCredentialUtils.maskPairCode(pairCode)

        if (!PairingCredentialUtils.isValidBridgeUrl(baseUrl)) {
            _connectionState.value = BridgeConnectionState.DISCONNECTED
            _statusText.value = "Enter a valid https:// or http:// server URL"
            _diagnostics.value = _diagnostics.value.copy(
                baseUrlHost = "Invalid URL",
                lastError = "Invalid server URL"
            )
            return
        }
        if (!PairingCredentialUtils.isValidPairCode(pairCode)) {
            _connectionState.value = BridgeConnectionState.DISCONNECTED
            _statusText.value = "Pair code must be 4-12 alphanumeric characters"
            _diagnostics.value = _diagnostics.value.copy(
                baseUrlHost = PairingCredentialUtils.extractHost(baseUrl),
                lastError = "Invalid pair code format"
            )
            return
        }

        // Prevent duplicate connections if already polling the exact same endpoint + code.
        if (_isRunning.value && pollJob?.isActive == true && lastBaseUrl == baseUrl && lastPairCode == pairCode) {
            return
        }

        stop(silent = true)
        lastBaseUrl = baseUrl
        lastPairCode = pairCode
        backoff.reset()
        val gen = sessionGeneration.incrementAndGet()
        val host = PairingCredentialUtils.extractHost(baseUrl)

        _isRunning.value = true
        _connectionState.value = BridgeConnectionState.RECONNECTING
        _statusText.value = "Connecting ($maskedCode)..."
        _diagnostics.value = _diagnostics.value.copy(
            baseUrlHost = host,
            lastError = "",
            retryAttempt = 0
        )
        GestureAccessibilityService.emitLog("Bridge connecting ($host)")

        pollJob = scope.launch(Dispatchers.IO) {
            var wasConnected = false
            while (isActive && sessionGeneration.get() == gen) {
                if (AutomationControlState.isEmergencyStopped()) {
                    _isRunning.value = false
                    _connectionState.value = BridgeConnectionState.DISCONNECTED
                    _statusText.value = "Stopped by Emergency Stop"
                    break
                }
                var nextDelayMs = 650L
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
                        if (wasConnected) {
                            GestureAccessibilityService.emitLog("✕ [BRIDGE_DISCONNECTED] Server redirected (HTTP $code)")
                            wasConnected = false
                        }
                        val errText = if (loc.contains("cookie_check") || loc.contains("accounts.google")) {
                            "Blocked by AI Studio login redirect"
                        } else {
                            "Server redirected (HTTP $code)"
                        }
                        _connectionState.value = BridgeConnectionState.RECONNECTING
                        _statusText.value = if (loc.contains("cookie_check") || loc.contains("accounts.google")) {
                            "Blocked by AI Studio login redirect. Use Direct Phone Mode (127.0.0.1:8765) in Chrome on this tablet, or a deployed public URL."
                        } else {
                            "Server redirected (HTTP $code). Retrying..."
                        }
                        nextDelayMs = backoff.nextDelayMs()
                        _diagnostics.value = _diagnostics.value.copy(
                            lastHttpCode = code,
                            lastError = errText,
                            retryAttempt = backoff.attemptCount()
                        )
                        delay(nextDelayMs)
                        continue
                    }

                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        conn.disconnect()
                        val trimmed = body.trimStart()
                        if (contentType.contains("text/html") || trimmed.startsWith("<")) {
                            if (wasConnected) {
                                GestureAccessibilityService.emitLog("✕ [BRIDGE_DISCONNECTED] Received HTML login page instead of JSON")
                                wasConnected = false
                            }
                            _connectionState.value = BridgeConnectionState.RECONNECTING
                            _statusText.value =
                                "Server returned HTML login page instead of JSON. Use Direct Phone Mode (127.0.0.1:8765) or a published public URL."
                            nextDelayMs = backoff.nextDelayMs()
                            _diagnostics.value = _diagnostics.value.copy(
                                lastHttpCode = code,
                                lastError = "HTML login page instead of JSON",
                                retryAttempt = backoff.attemptCount()
                            )
                            delay(nextDelayMs)
                            continue
                        }
                        val json = JSONObject(body)
                        backoff.reset()
                        if (!wasConnected) {
                            wasConnected = true
                            GestureAccessibilityService.emitLog("✓ Bridge connected ($host)")
                        }
                        _connectionState.value = BridgeConnectionState.CONNECTED
                        _statusText.value = "Connected ($maskedCode)"
                        _diagnostics.value = _diagnostics.value.copy(
                            lastHttpCode = code,
                            lastSuccessAtMs = System.currentTimeMillis(),
                            lastError = "",
                            retryAttempt = 0
                        )
                        if (!json.isNull("command")) {
                            val cmd = json.getJSONObject("command")
                            handleCommand(baseUrl, pairCode, cmd)
                        }
                    } else {
                        conn.disconnect()
                        if (wasConnected) {
                            GestureAccessibilityService.emitLog("⚠ [BRIDGE_DISCONNECTED] Server HTTP $code — reconnecting")
                            wasConnected = false
                        }
                        _connectionState.value = BridgeConnectionState.RECONNECTING
                        _statusText.value = "Reconnecting (HTTP $code)..."
                        nextDelayMs = backoff.nextDelayMs()
                        _diagnostics.value = _diagnostics.value.copy(
                            lastHttpCode = code,
                            lastError = "HTTP $code",
                            retryAttempt = backoff.attemptCount()
                        )
                    }
                } catch (e: Exception) {
                    val safeErr = PairingCredentialUtils.sanitizeErrorMessage(e.message)
                    if (wasConnected) {
                        GestureAccessibilityService.emitLog("⚠ [BRIDGE_DISCONNECTED] $safeErr — reconnecting")
                        wasConnected = false
                    }
                    _connectionState.value = BridgeConnectionState.RECONNECTING
                    nextDelayMs = backoff.nextDelayMs()
                    _statusText.value = if (safeErr.startsWith("HTML")) {
                        "Server returned HTML instead of JSON. Use Direct Phone Mode (127.0.0.1:8765) or a published public URL."
                    } else {
                        "Reconnecting in ${nextDelayMs / 1000}s ($safeErr)"
                    }
                    _diagnostics.value = _diagnostics.value.copy(
                        lastError = safeErr,
                        retryAttempt = backoff.attemptCount()
                    )
                }
                if (isActive && sessionGeneration.get() == gen) {
                    delay(nextDelayMs)
                }
            }
        }
    }

    /**
     * Re-establishes the remote bridge automatically when the app resumes after backgrounding
     * if a valid URL and pair code were previously started and Emergency Stop is not active.
     */
    fun ensureConnectedIfConfigured() {
        if (AutomationControlState.isEmergencyStopped()) return
        if (!_isRunning.value && lastBaseUrl.isNotBlank() && lastPairCode.length >= 4) {
            start(lastBaseUrl, lastPairCode)
        }
    }

    fun reconnectNow() {
        if (AutomationControlState.isEmergencyStopped()) {
            _statusText.value = "Blocked by Emergency Stop — tap Resume in Security Center"
            return
        }
        if (lastBaseUrl.isNotBlank() && lastPairCode.length >= 4) {
            val url = lastBaseUrl
            val code = lastPairCode
            stop(silent = true)
            start(url, code)
        }
    }

    fun stop(silent: Boolean = false) {
        sessionGeneration.incrementAndGet()
        pollJob?.cancel()
        pollJob = null
        val wasActive = _isRunning.value || _connectionState.value != BridgeConnectionState.DISCONNECTED
        _isRunning.value = false
        _connectionState.value = BridgeConnectionState.DISCONNECTED
        if (wasActive && !silent) {
            _statusText.value = "Disconnected"
            GestureAccessibilityService.emitLog("⚠ [BRIDGE_DISCONNECTED] Bridge disconnected")
        }
    }

    fun revoke() {
        stop(silent = true)
        lastBaseUrl = ""
        lastPairCode = ""
        deduplicator.clear()
        backoff.reset()
        _statusText.value = "Disconnected (credentials revoked)"
        _diagnostics.value = BridgeDiagnostics()
        GestureAccessibilityService.emitLog("⚠ Connection revoked and bridge credentials cleared")
    }

    private fun recordCommandStat(ok: Boolean) {
        _diagnostics.value = if (ok) {
            _diagnostics.value.copy(commandsExecuted = _diagnostics.value.commandsExecuted + 1)
        } else {
            _diagnostics.value.copy(commandsRejected = _diagnostics.value.commandsRejected + 1)
        }
    }

    private fun handleCommand(baseUrl: String, pairCode: String, cmd: JSONObject) {
        val id = cmd.optString("id", "")
        val action = cmd.optString("action", "")
        val dedupKey = id.ifBlank { "${action}:${cmd.optString("text", "")}" }
        if (!deduplicator.shouldExecute(dedupKey)) {
            GestureAccessibilityService.emitLog("⚠ [DUPLICATE_IGNORED] Skipped duplicate command $action")
            postAck(
                baseUrl,
                pairCode,
                id,
                "ignored",
                "Duplicate command skipped",
                AutomationErrorCode.DUPLICATE_IGNORED
            )
            return
        }

        val gate = AutomationControlState.checkExecutionAllowed(action)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            AutomationHistoryManager.record(
                action = action,
                source = "remote_bridge",
                summary = gate.message,
                status = AutomationStatus.BLOCKED_SECURITY
            )
            postAck(
                baseUrl,
                pairCode,
                id,
                "error",
                gate.message,
                gate.errorCode
            )
            return
        }

        val x = if (cmd.has("x") && !cmd.isNull("x")) cmd.optDouble("x", 0.5).toFloat() else 0.5f
        val y = if (cmd.has("y") && !cmd.isNull("y")) cmd.optDouble("y", 0.5).toFloat() else 0.5f
        val endX = if (cmd.has("endX") && !cmd.isNull("endX")) cmd.optDouble("endX", x.toDouble()).toFloat() else x
        val endY = if (cmd.has("endY") && !cmd.isNull("endY")) cmd.optDouble("endY", y.toDouble()).toFloat() else y
        val text = cmd.optString("text", "")
        val durationMs = if (cmd.has("durationMs") && !cmd.isNull("durationMs")) cmd.optLong("durationMs", 350L) else 350L

        val dispatchResult = AccessibilityServiceRegistry.withActiveService(
            disconnectedMessage = "Accessibility Service is not enabled"
        ) { service, isStillCurrent ->
            if (!isStillCurrent()) {
                return@withActiveService CompanionActionResult.ServiceStale("Accessibility Service disconnected before $action")
            }
            when (action) {
                "tap" -> service.tapNormalized(x, y) { status ->
                    val (ack, errCode) = ackOutcome(status)
                    postAck(baseUrl, pairCode, id, ack, status.toString(), errCode)
                }
                "long_press" -> service.longPressNormalized(x, y, durationMs.coerceAtLeast(500L)) { status ->
                    val (ack, errCode) = ackOutcome(status)
                    postAck(baseUrl, pairCode, id, ack, status.toString(), errCode)
                }
                "swipe" -> service.swipeNormalized(x, y, endX, endY, durationMs) { status ->
                    val (ack, errCode) = ackOutcome(status)
                    postAck(baseUrl, pairCode, id, ack, status.toString(), errCode)
                }
                "scroll_down" -> service.scrollDown(durationMs) { status ->
                    val (ack, errCode) = ackOutcome(status)
                    postAck(baseUrl, pairCode, id, ack, status.toString(), errCode)
                }
                "scroll_up" -> service.scrollUp(durationMs) { status ->
                    val (ack, errCode) = ackOutcome(status)
                    postAck(baseUrl, pairCode, id, ack, status.toString(), errCode)
                }
                "click_text" -> {
                    val res = service.clickNodeByTextDetailed(text)
                    postAck(baseUrl, pairCode, id, if (res.ok) "ok" else "error", res.message, res.errorCode)
                }
                "type_text" -> {
                    val res = service.typeTextDetailed(text, submitSearch = false)
                    postAck(baseUrl, pairCode, id, if (res.ok) "ok" else "error", res.message, res.errorCode)
                }
                "search" -> {
                    val res = service.searchOnScreenDetailed(text)
                    postAck(baseUrl, pairCode, id, if (res.ok) "ok" else "error", res.message, res.errorCode)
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
                else -> postAck(
                    baseUrl,
                    pairCode,
                    id,
                    "error",
                    "Unsupported action: $action",
                    AutomationErrorCode.INVALID_INPUT
                )
            }
            CompanionActionResult.Executed("dispatched")
        }
        if (!dispatchResult.ok) {
            GestureAccessibilityService.emitLog("✕ [BRIDGE_DISCONNECTED] ${dispatchResult.messageOrReason()} for $action")
            postAck(
                baseUrl,
                pairCode,
                id,
                "error",
                dispatchResult.messageOrReason(),
                AutomationErrorCode.BRIDGE_DISCONNECTED
            )
        }
    }

    private fun ackOutcome(status: GestureDispatchStatus): Pair<String, AutomationErrorCode> = when (status) {
        is GestureDispatchStatus.Completed -> "ok" to AutomationErrorCode.NONE
        is GestureDispatchStatus.Cancelled -> "cancelled" to AutomationErrorCode.ACTION_REJECTED
        is GestureDispatchStatus.Rejected -> "error" to AutomationErrorCode.ACTION_REJECTED
    }

    private fun postAck(
        baseUrl: String,
        pairCode: String,
        id: String,
        status: String,
        message: String,
        errorCode: AutomationErrorCode = if (status == "ok") AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED
    ) {
        recordCommandStat(ok = status == "ok")
        scope.launch(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("pairCode", pairCode)
                    put("id", id)
                    put("status", status)
                    put("errorCode", errorCode.name)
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
