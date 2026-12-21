package com.ankita.companion

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
 * - Requires matching CORS Private Network Access headers only for browser calls.
 */
object LocalBridgeServer {
    const val PORT = 8765
    private const val TAG = "AnkitaLocalBridge"

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun isRunning(): Boolean = running.get()

    fun start(service: GestureAccessibilityService) {
        if (!running.compareAndSet(false, true)) return
        executor.execute {
            try {
                val ss = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                Log.i(TAG, "Local bridge listening on http://127.0.0.1:$PORT")
                GestureAccessibilityService.emitLog("Local bridge ready on 127.0.0.1:$PORT")
                while (running.get() && !ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    executor.execute { handleClient(client, service) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not start local bridge: ${e.message}")
                GestureAccessibilityService.emitLog("Local bridge port busy: ${e.message ?: "error"}")
                running.set(false)
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        Log.i(TAG, "Local bridge stopped")
    }

    private fun handleClient(socket: Socket, service: GestureAccessibilityService) {
        socket.use { s ->
            try {
                s.soTimeout = 5000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawPath = parts[1].substringBefore("?")

                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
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

                if (method == "GET" && rawPath == "/ping") {
                    val (w, h) = service.getScreenSizePx()
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("connected", GestureAccessibilityService.isConnected.value)
                        put("screen", "${w}x${h}")
                        put("mode", "local_loopback")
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

                if (method == "POST" && rawPath == "/execute") {
                    val safeLen = contentLength.coerceIn(0, 16_384)
                    val bodyChars = CharArray(safeLen)
                    var readTotal = 0
                    while (readTotal < safeLen) {
                        val r = reader.read(bodyChars, readTotal, safeLen - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val bodyStr = String(bodyChars, 0, readTotal)
                    val cmd = try {
                        JSONObject(bodyStr)
                    } catch (_: Exception) {
                        sendResponse(
                            out,
                            400,
                            "Bad Request",
                            JSONObject().put("ok", false).put("message", "Invalid JSON body").toString()
                        )
                        return
                    }
                    val result = executeOnService(service, cmd)
                    sendResponse(out, 200, "OK", result.toString())
                    return
                }

                sendResponse(
                    out,
                    404,
                    "Not Found",
                    JSONObject().put("ok", false).put("message", "Unknown endpoint").toString()
                )
            } catch (_: Exception) {
                // Ignore disconnected client
            }
        }
    }

    private fun executeOnService(
        service: GestureAccessibilityService,
        cmd: JSONObject
    ): JSONObject {
        val action = cmd.optString("action", "")
        val x = if (cmd.has("x") && !cmd.isNull("x")) cmd.optDouble("x", 0.5).toFloat() else 0.5f
        val y = if (cmd.has("y") && !cmd.isNull("y")) cmd.optDouble("y", 0.5).toFloat() else 0.5f
        val endX = if (cmd.has("endX") && !cmd.isNull("endX")) cmd.optDouble("endX", x.toDouble()).toFloat() else x
        val endY = if (cmd.has("endY") && !cmd.isNull("endY")) cmd.optDouble("endY", y.toDouble()).toFloat() else y
        val text = cmd.optString("text", "")
        val durationMs = if (cmd.has("durationMs") && !cmd.isNull("durationMs")) cmd.optLong("durationMs", 350L) else 350L

        fun awaitGesture(dispatch: ((GestureDispatchStatus) -> Unit) -> Boolean): Pair<Boolean, String> {
            val latch = CountDownLatch(1)
            val outcome = AtomicReference<GestureDispatchStatus?>(null)
            val accepted = dispatch { status ->
                outcome.set(status)
                latch.countDown()
            }
            if (!accepted) return Pair(false, "Gesture rejected by system")
            latch.await(1500, TimeUnit.MILLISECONDS)
            return when (val st = outcome.get()) {
                is GestureDispatchStatus.Completed -> Pair(true, "Completed: ${st.label}")
                is GestureDispatchStatus.Cancelled -> Pair(false, "Cancelled: ${st.label}")
                is GestureDispatchStatus.Rejected -> Pair(false, "Rejected: ${st.reason}")
                null -> Pair(true, "Dispatched")
            }
        }

        val (ok, message) = when (action) {
            "tap" -> awaitGesture { cb -> service.tapNormalized(x, y, cb) }
            "long_press" -> awaitGesture { cb -> service.longPressNormalized(x, y, durationMs.coerceAtLeast(500L), cb) }
            "swipe" -> awaitGesture { cb -> service.swipeNormalized(x, y, endX, endY, durationMs, cb) }
            "scroll_down" -> awaitGesture { cb -> service.scrollDown(durationMs, cb) }
            "scroll_up" -> awaitGesture { cb -> service.scrollUp(durationMs, cb) }
            "click_text" -> service.clickNodeByText(text)
            "type_text" -> service.typeText(text, submitSearch = false)
            "search" -> service.searchOnScreen(text)
            "press_back" -> service.performBack().let { it to if (it) "Pressed Back" else "Back failed" }
            "press_home" -> service.performHome().let { it to if (it) "Pressed Home" else "Home failed" }
            "open_recents" -> service.performRecents().let { it to if (it) "Opened Recents" else "Recents failed" }
            "open_settings" -> service.openSettingsPanel(text)
            "open_app" -> service.openAppByName(text)
            "open_url" -> service.openUri(text)
            "set_flashlight" -> service.setFlashlight(text.ifBlank { "toggle" })
            "set_volume" -> service.adjustDeviceVolume(text)
            "open_notifications" -> service.openNotificationsShade().let { it to if (it) "Opened notifications" else "Failed" }
            "open_quick_settings" -> service.openQuickSettingsShade().let { it to if (it) "Opened Quick Settings" else "Failed" }
            "lock_screen" -> service.lockDeviceScreen()
            "take_screenshot" -> service.takeDeviceScreenshot()
            "set_native_alarm" -> {
                val parts = text.split("|", limit = 2)
                service.setNativeAlarm(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
            }
            "set_native_timer" -> {
                val parts = text.split("|", limit = 2)
                val secs = parts.getOrElse(0) { "60" }.toIntOrNull() ?: 60
                service.setNativeTimer(secs, parts.getOrElse(1) { "" })
            }
            "navigate_maps" -> AndroidActionManager.openMapsNavigation(service, text, "local_bridge")
            "share_text" -> AndroidActionManager.openShareSheet(service, text, source = "local_bridge")
            "prepare_call" -> {
                val parts = text.split("|", limit = 2)
                AndroidActionManager.requestCallConfirmation(service, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, "local_bridge")
            }
            "prepare_message" -> {
                val parts = text.split("|", limit = 2)
                AndroidActionManager.requestMessageConfirmation(service, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, "local_bridge")
            }
            else -> Pair(false, "Unsupported action: $action")
        }

        return JSONObject().apply {
            put("ok", ok)
            put("status", if (ok) "ok" else "error")
            put("message", message.take(200))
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
