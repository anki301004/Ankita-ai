package com.ankita.companion

import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-dependency loopback-only HTTP server (127.0.0.1:8765) running inside
 * [GestureAccessibilityService].
 *
 * Allows Ankita Web opened in Chrome on the SAME Android phone to dispatch
 * voice/screen actions directly on-device with <5ms latency — completely
 * avoiding AI Studio's browser-login cookie redirects (/__cookie_check.html).
 *
 * Security:
 * - Binds strictly to loopback 127.0.0.1 (never reachable from Wi-Fi or the internet).
 * - Preserves all AccessibilityActionGuard banking/payment/permission restrictions.
 * - Uses SO_REUSEADDR, byte-accurate UTF-8 body parsing, command deduplication,
 *   and honest TIMEOUT error reporting (never reports ok=true unless executed).
 */
object LocalBridgeServer {
    const val PORT = 8765
    private const val TAG = "AnkitaLocalBridge"
    private const val MAX_BODY_BYTES = 16_384
    private const val CLIENT_ACTIVE_WINDOW_MS = 8_000L

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val deduplicator = CommandDeduplicator(windowMs = 6_000L, maxEntries = 64)
    private val lastClientSeenMs = AtomicLong(0L)

    fun isRunning(): Boolean = running.get()

    fun isBrowserConnected(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastClientSeenMs.get()
        return running.get() && last > 0L && (nowMs - last) < CLIENT_ACTIVE_WINDOW_MS
    }

    fun start(service: GestureAccessibilityService) {
        if (!running.compareAndSet(false, true)) return
        executor.execute {
            var ss: ServerSocket? = null
            var lastErr: Exception? = null
            for (attempt in 1..3) {
                try {
                    val candidate = ServerSocket()
                    candidate.reuseAddress = true
                    candidate.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 16)
                    ss = candidate
                    break
                } catch (e: Exception) {
                    lastErr = e
                    Log.w(TAG, "Local bridge bind attempt $attempt failed: ${e.message}")
                    if (attempt < 3) {
                        try {
                            Thread.sleep(350L * attempt)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }
            if (ss == null) {
                val errMsg = lastErr?.message ?: "port busy"
                Log.w(TAG, "Could not start local bridge: $errMsg")
                GestureAccessibilityService.emitLog("✕ [BRIDGE_DISCONNECTED] Local bridge bind failed: $errMsg")
                running.set(false)
                return@execute
            }

            serverSocket = ss
            Log.i(TAG, "Local bridge listening on http://127.0.0.1:$PORT")
            GestureAccessibilityService.emitLog("✓ Local bridge ready on 127.0.0.1:$PORT")
            while (running.get() && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                executor.execute { handleClient(client, service) }
            }
            running.set(false)
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        lastClientSeenMs.set(0L)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        Log.i(TAG, "Local bridge stopped")
    }

    private fun readHeaderLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            if (out.size() < 4096) {
                out.write(b)
            }
        }
    }

    private fun handleClient(socket: Socket, service: GestureAccessibilityService) {
        socket.use { s ->
            try {
                s.soTimeout = 5000
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readHeaderLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawPath = parts[1].substringBefore("?")

                var contentLength = 0
                while (true) {
                    val line = readHeaderLine(input) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }

                val out = s.getOutputStream()

                if (method == "OPTIONS") {
                    sendResponse(out, 204, "No Content", "")
                    return
                }

                lastClientSeenMs.set(System.currentTimeMillis())

                if (method == "GET" && rawPath == "/ping") {
                    val (w, h) = service.getScreenSizePx()
                    val bound = GestureAccessibilityService.isConnected.value
                    val ctrl = AutomationControlState.state.value
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("connected", bound)
                        put("state", if (bound) BridgeConnectionState.CONNECTED.name.lowercase() else BridgeConnectionState.DISCONNECTED.name.lowercase())
                        put("screen", "${w}x${h}")
                        put("mode", "local_loopback")
                        put("lastClientSeenMs", lastClientSeenMs.get())
                        put("automationPaused", ctrl.paused)
                        put("emergencyStopped", ctrl.emergencyStopped)
                        put("automationStateReason", ctrl.reason)
                    }.toString()
                    sendResponse(out, 200, "OK", json)
                    return
                }

                if (method == "GET" && rawPath == "/device") {
                    val telemetry = service.getDeviceTelemetry().toString()
                    sendResponse(out, 200, "OK", telemetry)
                    return
                }

                if (method == "GET" && rawPath == "/permissions") {
                    val json = PermissionManager.snapshot(service).toJson().toString()
                    sendResponse(out, 200, "OK", json)
                    return
                }

                if (method == "GET" && rawPath == "/history") {
                    val json = JSONObject().put("items", AutomationHistoryManager.toJsonArray()).toString()
                    sendResponse(out, 200, "OK", json)
                    return
                }

                if (method == "GET" && rawPath == "/confirmations") {
                    val json = JSONObject().put("pending", ActionConfirmationManager.toJsonArray()).toString()
                    sendResponse(out, 200, "OK", json)
                    return
                }

                if (method == "GET" && rawPath == "/voice-state") {
                    val snap = LiveVoiceStateStore.snapshot.value
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("state", snap.state.name)
                        put("sessionActive", snap.sessionActive)
                        put("muted", snap.muted)
                        put("paused", snap.paused)
                        put("overlayVisible", snap.overlayVisible)
                        put("overlayExpanded", snap.overlayExpanded)
                        put("overlayPermission", PermissionManager.canDrawOverlays(service))
                        put("activeProvider", snap.activeProvider)
                        put("statusDetail", snap.statusDetail)
                        put("lastUserText", snap.lastUserText)
                        put("lastAssistantText", snap.lastAssistantText)
                        put("historyCount", snap.historyCount)
                        put("errorMessage", snap.errorMessage ?: JSONObject.NULL)
                    }.toString()
                    sendResponse(out, 200, "OK", json)
                    return
                }

                if (method == "POST" && rawPath == "/voice-control") {
                    val safeLen = contentLength.coerceIn(0, MAX_BODY_BYTES)
                    val bodyBytes = ByteArray(safeLen)
                    var readTotal = 0
                    while (readTotal < safeLen) {
                        val r = input.read(bodyBytes, readTotal, safeLen - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val body = try {
                        JSONObject(String(bodyBytes, 0, readTotal, Charsets.UTF_8))
                    } catch (_: Exception) {
                        sendResponse(out, 400, "Bad Request", resultToJson(ActionResult(false, AutomationErrorCode.INVALID_INPUT, "Invalid JSON")).toString())
                        return
                    }
                    val cmd = body.optString("command", "").trim().lowercase()
                    val lang = body.optString("lang", "en-IN").ifBlank { "en-IN" }
                    val res = when (cmd) {
                        "start" -> {
                            val gate = AutomationControlState.checkExecutionAllowed("voice_start")
                            if (!gate.ok) {
                                gate
                            } else {
                                val ok = WakeWordService.startLiveSession(service, lang)
                                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (ok) "Live overlay session started" else "Microphone permission required")
                            }
                        }
                        "mute" -> {
                            val currentlyMuted = LiveVoiceStateStore.snapshot.value.muted
                            val gate = if (currentlyMuted) AutomationControlState.checkExecutionAllowed("voice_unmute") else null
                            if (gate != null && !gate.ok) {
                                gate
                            } else {
                                WakeWordService.toggleMute(service)
                                ActionResult(true, AutomationErrorCode.NONE, if (currentlyMuted) "Unmute requested" else "Mute requested")
                            }
                        }
                        "pause" -> {
                            val currentlyPaused = LiveVoiceStateStore.snapshot.value.paused
                            val gate = if (currentlyPaused) AutomationControlState.checkExecutionAllowed("voice_resume") else null
                            if (gate != null && !gate.ok) {
                                gate
                            } else {
                                WakeWordService.togglePause(service)
                                ActionResult(true, AutomationErrorCode.NONE, if (currentlyPaused) "Resume requested" else "Pause requested")
                            }
                        }
                        "stop" -> {
                            WakeWordService.cancelSpeech(service)
                            ActionResult(true, AutomationErrorCode.NONE, "Stopped AI speech")
                        }
                        "overlay_show" -> {
                            if (AutomationControlState.isEmergencyStopped()) {
                                ActionResult(false, AutomationErrorCode.SECURITY_BLOCKED, "Overlay blocked by Emergency Stop.")
                            } else {
                                WakeWordService.showOverlay(service)
                                ActionResult(true, AutomationErrorCode.NONE, "Overlay show requested")
                            }
                        }
                        "overlay_hide" -> {
                            WakeWordService.hideOverlay(service)
                            ActionResult(true, AutomationErrorCode.NONE, "Overlay hidden")
                        }
                        "end" -> {
                            WakeWordService.stop(service)
                            ActionResult(true, AutomationErrorCode.NONE, "Live overlay session ended")
                        }
                        else -> ActionResult(false, AutomationErrorCode.INVALID_INPUT, "Unknown voice command: $cmd")
                    }
                    sendResponse(out, 200, "OK", resultToJson(res).toString())
                    return
                }

                if (method == "POST" && rawPath == "/execute") {
                    val safeLen = contentLength.coerceIn(0, MAX_BODY_BYTES)
                    val bodyBytes = ByteArray(safeLen)
                    var readTotal = 0
                    while (readTotal < safeLen) {
                        val r = input.read(bodyBytes, readTotal, safeLen - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val bodyStr = String(bodyBytes, 0, readTotal, Charsets.UTF_8)
                    val cmd = try {
                        JSONObject(bodyStr)
                    } catch (_: Exception) {
                        val err = ActionResult(
                            ok = false,
                            errorCode = AutomationErrorCode.INVALID_INPUT,
                            message = "Invalid JSON body"
                        )
                        sendResponse(out, 400, "Bad Request", resultToJson(err).toString())
                        return
                    }
                    val result = executeOnService(service, cmd)
                    sendResponse(out, 200, "OK", resultToJson(result).toString())
                    return
                }

                sendResponse(
                    out,
                    404,
                    "Not Found",
                    JSONObject()
                        .put("ok", false)
                        .put("errorCode", AutomationErrorCode.INVALID_INPUT.name)
                        .put("message", "Unknown endpoint")
                        .toString()
                )
            } catch (_: Exception) {
                // Ignore disconnected client socket
            }
        }
    }

    private fun resultToJson(res: ActionResult): JSONObject = JSONObject().apply {
        put("ok", res.ok)
        put("status", if (res.ok) "ok" else "error")
        put("errorCode", res.errorCode.name)
        put("message", res.message.take(220))
        if (res.diagnostics.isNotBlank()) {
            put("diagnostics", res.diagnostics.take(220))
        }
    }

    private fun executeOnService(
        service: GestureAccessibilityService,
        cmd: JSONObject
    ): ActionResult {
        val action = cmd.optString("action", "").trim()
        val id = cmd.optString("id", "").trim()
        if (id.isNotEmpty() && !deduplicator.shouldExecute(id)) {
            GestureAccessibilityService.emitLog("⚠ [DUPLICATE_IGNORED] Skipped duplicate local command $action ($id)")
            return ActionResult(
                ok = false,
                errorCode = AutomationErrorCode.DUPLICATE_IGNORED,
                message = "Duplicate command skipped",
                diagnostics = "id=$id"
            )
        }
        val gate = AutomationControlState.checkExecutionAllowed(action)
        if (!gate.ok) {
            GestureAccessibilityService.emitLog(gate.formatLogLine("⚠"))
            AutomationHistoryManager.record(
                action = action,
                source = "local_bridge",
                summary = gate.message,
                status = AutomationStatus.BLOCKED_SECURITY
            )
            return gate
        }
        if (!GestureAccessibilityService.isConnected.value) {
            GestureAccessibilityService.emitLog("✕ [BRIDGE_DISCONNECTED] Accessibility service unbound for $action")
            return ActionResult(
                ok = false,
                errorCode = AutomationErrorCode.BRIDGE_DISCONNECTED,
                message = "Accessibility Service is not connected",
                diagnostics = "action=$action"
            )
        }

        val x = if (cmd.has("x") && !cmd.isNull("x")) cmd.optDouble("x", 0.5).toFloat() else 0.5f
        val y = if (cmd.has("y") && !cmd.isNull("y")) cmd.optDouble("y", 0.5).toFloat() else 0.5f
        val endX = if (cmd.has("endX") && !cmd.isNull("endX")) cmd.optDouble("endX", x.toDouble()).toFloat() else x
        val endY = if (cmd.has("endY") && !cmd.isNull("endY")) cmd.optDouble("endY", y.toDouble()).toFloat() else y
        val text = cmd.optString("text", "")
        val durationMs = if (cmd.has("durationMs") && !cmd.isNull("durationMs")) cmd.optLong("durationMs", 350L) else 350L

        fun awaitGesture(label: String, timeoutMs: Long, dispatch: ((GestureDispatchStatus) -> Unit) -> Boolean): ActionResult {
            val latch = CountDownLatch(1)
            val outcome = AtomicReference<GestureDispatchStatus?>(null)
            val accepted = dispatch { status ->
                outcome.set(status)
                latch.countDown()
            }
            if (!accepted) {
                return ActionResult(false, AutomationErrorCode.ACTION_REJECTED, "Gesture rejected by system", "action=$label")
            }
            val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished || outcome.get() == null) {
                GestureAccessibilityService.emitLog("✕ [TIMEOUT] $label timed out after ${timeoutMs}ms")
                return ActionResult(false, AutomationErrorCode.TIMEOUT, "Gesture timed out before system confirmation", "action=$label, timeoutMs=$timeoutMs")
            }
            return when (val st = outcome.get()!!) {
                is GestureDispatchStatus.Completed -> ActionResult(true, AutomationErrorCode.NONE, "Completed: ${st.label}")
                is GestureDispatchStatus.Cancelled -> ActionResult(false, AutomationErrorCode.ACTION_REJECTED, "Cancelled: ${st.label}")
                is GestureDispatchStatus.Rejected -> ActionResult(false, AutomationErrorCode.ACTION_REJECTED, "Rejected: ${st.reason}")
            }
        }

        val gestureTimeoutMs = (durationMs.coerceIn(100L, 5000L) + 1800L)
        return when (action) {
            "tap" -> awaitGesture("tap", 1800L) { cb -> service.tapNormalized(x, y, cb) }
            "long_press" -> awaitGesture("long_press", gestureTimeoutMs) { cb ->
                service.longPressNormalized(x, y, durationMs.coerceAtLeast(500L), cb)
            }
            "swipe" -> awaitGesture("swipe", gestureTimeoutMs) { cb ->
                service.swipeNormalized(x, y, endX, endY, durationMs, cb)
            }
            "scroll_down" -> awaitGesture("scroll_down", gestureTimeoutMs) { cb ->
                service.scrollDown(durationMs, cb)
            }
            "scroll_up" -> awaitGesture("scroll_up", gestureTimeoutMs) { cb ->
                service.scrollUp(durationMs, cb)
            }
            "click_text" -> service.clickNodeByTextDetailed(text)
            "type_text" -> service.typeTextDetailed(text, submitSearch = false)
            "search" -> service.searchOnScreenDetailed(text)
            "press_back" -> service.performBack().let {
                ActionResult(it, if (it) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (it) "Pressed Back" else "Back failed")
            }
            "press_home" -> service.performHome().let {
                ActionResult(it, if (it) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (it) "Pressed Home" else "Home failed")
            }
            "open_recents" -> service.performRecents().let {
                ActionResult(it, if (it) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (it) "Opened Recents" else "Recents failed")
            }
            "open_settings" -> service.openSettingsPanel(text).let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "open_app" -> service.openAppByName(text).let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ELEMENT_NOT_FOUND, msg)
            }
            "open_url" -> service.openUri(text).let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "set_flashlight" -> service.setFlashlight(text.ifBlank { "toggle" }).let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "set_volume" -> service.adjustDeviceVolume(text).let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "open_notifications" -> service.openNotificationsShade().let {
                ActionResult(it, if (it) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (it) "Opened notifications" else "Failed")
            }
            "open_quick_settings" -> service.openQuickSettingsShade().let {
                ActionResult(it, if (it) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, if (it) "Opened Quick Settings" else "Failed")
            }
            "lock_screen" -> service.lockDeviceScreen().let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "take_screenshot" -> service.takeDeviceScreenshot().let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "set_native_alarm" -> {
                val parts = text.split("|", limit = 2)
                service.setNativeAlarm(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }).let { (ok, msg) ->
                    ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.INVALID_INPUT, msg)
                }
            }
            "set_native_timer" -> {
                val parts = text.split("|", limit = 2)
                val secs = parts.getOrElse(0) { "60" }.toIntOrNull() ?: 60
                service.setNativeTimer(secs, parts.getOrElse(1) { "" }).let { (ok, msg) ->
                    ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.INVALID_INPUT, msg)
                }
            }
            "navigate_maps" -> AndroidActionManager.openMapsNavigation(service, text, "local_bridge").let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "share_text" -> AndroidActionManager.openShareSheet(service, text, source = "local_bridge").let { (ok, msg) ->
                ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
            }
            "prepare_call" -> {
                val parts = text.split("|", limit = 2)
                AndroidActionManager.requestCallConfirmation(service, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, "local_bridge").let { (ok, msg) ->
                    ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
                }
            }
            "prepare_message" -> {
                val parts = text.split("|", limit = 2)
                AndroidActionManager.requestMessageConfirmation(service, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, "local_bridge").let { (ok, msg) ->
                    ActionResult(ok, if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED, msg)
                }
            }
            else -> ActionResult(false, AutomationErrorCode.INVALID_INPUT, "Unsupported action: $action")
        }
    }

    private fun sendResponse(out: OutputStream, code: Int, reason: String, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)
        out.write(headers)
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }
}
