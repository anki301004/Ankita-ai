package com.ankita.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class PendingConfirmation(
    val id: String,
    val action: String,
    val title: String,
    val details: String,
    val source: String,
    val createdAtMs: Long,
    val expiresAtMs: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("action", action)
        put("title", title)
        put("details", details)
        put("source", source)
        put("createdAtMs", createdAtMs)
        put("expiresAtMs", expiresAtMs)
    }
}

/**
 * Enforces explicit user confirmation before irreversible actions run
 * (calls, sending messages, payments, locks, deletes, or multi-step automations).
 */
object ActionConfirmationManager {
    private const val DEFAULT_TTL_MS = 60_000L

    private val callbacks = ConcurrentHashMap<String, () -> Pair<Boolean, String>>()
    private val _pending = MutableStateFlow<List<PendingConfirmation>>(emptyList())
    val pending: StateFlow<List<PendingConfirmation>> = _pending.asStateFlow()

    fun enqueue(
        action: String,
        title: String,
        details: String,
        source: String,
        ttlMs: Long = DEFAULT_TTL_MS,
        onApprove: () -> Pair<Boolean, String>
    ): PendingConfirmation {
        pruneExpired()
        val now = System.currentTimeMillis()
        val id = "cfm_${now}_${(100..999).random()}"
        val item = PendingConfirmation(
            id = id,
            action = action.take(48),
            title = title.take(80),
            details = details.take(180),
            source = source.take(32),
            createdAtMs = now,
            expiresAtMs = now + ttlMs
        )
        callbacks[id] = onApprove
        _pending.value = listOf(item) + _pending.value
        AutomationHistoryManager.record(
            action = action,
            source = source,
            summary = "Awaiting user confirmation: $title",
            status = AutomationStatus.PENDING_CONFIRMATION
        )
        return item
    }

    fun approve(id: String): Pair<Boolean, String> {
        pruneExpired()
        val item = _pending.value.firstOrNull { it.id == id }
            ?: return Pair(false, "Confirmation expired or not found.")
        val runner = callbacks.remove(id)
        _pending.value = _pending.value.filterNot { it.id == id }
        val result = try {
            runner?.invoke() ?: Pair(false, "No action handler attached.")
        } catch (e: Exception) {
            Pair(false, "Action failed: ${e.message ?: "error"}")
        }
        AutomationHistoryManager.record(
            action = item.action,
            source = item.source,
            summary = if (result.first) "Approved: ${result.second}" else "Approved but failed: ${result.second}",
            status = if (result.first) AutomationStatus.APPROVED else AutomationStatus.FAILED
        )
        return result
    }

    fun deny(id: String): Pair<Boolean, String> {
        val item = _pending.value.firstOrNull { it.id == id }
            ?: return Pair(false, "Confirmation not found.")
        callbacks.remove(id)
        _pending.value = _pending.value.filterNot { it.id == id }
        AutomationHistoryManager.record(
            action = item.action,
            source = item.source,
            summary = "Denied by user: ${item.title}",
            status = AutomationStatus.DENIED
        )
        return Pair(true, "Cancelled ${item.title}.")
    }

    fun pruneExpired() {
        val now = System.currentTimeMillis()
        val expired = _pending.value.filter { it.expiresAtMs <= now }
        if (expired.isEmpty()) return
        for (item in expired) {
            callbacks.remove(item.id)
        }
        _pending.value = _pending.value.filter { it.expiresAtMs > now }
    }

    fun toJsonArray(): JSONArray {
        pruneExpired()
        val arr = JSONArray()
        for (item in _pending.value) arr.put(item.toJson())
        return arr
    }
}
