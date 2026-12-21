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

    private val lock = Any()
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
        synchronized(lock) {
            pruneExpiredLocked(now)
            callbacks[id] = onApprove
            _pending.value = listOf(item) + _pending.value
        }
        AutomationHistoryManager.record(
            action = action,
            source = source,
            summary = "Awaiting user confirmation: $title",
            status = AutomationStatus.PENDING_CONFIRMATION
        )
        return item
    }

    /**
     * Approves a pending confirmation using a single atomic admission boundary:
     * - Acquires [ActionConfirmationManager.lock] -> [AutomationControlState.tryBeginExecution]
     *   in one strict lock order (never reversed; history is always recorded outside locks).
     * - If Emergency Stop or Pause All won the lock first, [ExecutionPermit.allowed] is `false`,
     *   the callback is never invoked, and the pending item is preserved unless Emergency Stop's
     *   [cancelAll] removes it.
     * - If admission succeeded before Emergency Stop activated, the callback is released outside
     *   both locks so concurrent Emergency Stop calls cannot deadlock. Already-running external
     *   Android actions cannot always be undone; the in-flight permit tracks them cleanly.
     */
    fun approve(id: String): Pair<Boolean, String> {
        val admission: Triple<ExecutionPermit, PendingConfirmation, (() -> Pair<Boolean, String>)?> = synchronized(lock) {
            pruneExpiredLocked(System.currentTimeMillis())
            val item = _pending.value.firstOrNull { it.id == id }
                ?: return Pair(false, "Confirmation expired or not found.")
            val permit = AutomationControlState.tryBeginExecution(item.action)
            if (!permit.allowed) {
                Triple(permit, item, null)
            } else {
                val runner = callbacks.remove(id)
                _pending.value = _pending.value.filterNot { it.id == id }
                Triple(permit, item, runner)
            }
        }

        val (permit, item, runner) = admission
        if (!permit.allowed) {
            AutomationHistoryManager.record(
                action = item.action,
                source = item.source,
                summary = permit.gateResult.message,
                status = AutomationStatus.BLOCKED_SECURITY
            )
            return Pair(false, permit.gateResult.message)
        }

        val result = permit.use {
            try {
                runner?.invoke() ?: Pair(false, "No action handler attached.")
            } catch (e: Exception) {
                Pair(false, "Action failed: ${e.message ?: "error"}")
            }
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
        val item = synchronized(lock) {
            val found = _pending.value.firstOrNull { it.id == id }
                ?: return Pair(false, "Confirmation not found.")
            callbacks.remove(id)
            _pending.value = _pending.value.filterNot { it.id == id }
            found
        }
        AutomationHistoryManager.record(
            action = item.action,
            source = item.source,
            summary = "Denied by user: ${item.title}",
            status = AutomationStatus.DENIED
        )
        return Pair(true, "Cancelled ${item.title}.")
    }

    fun pruneExpired() {
        synchronized(lock) {
            pruneExpiredLocked(System.currentTimeMillis())
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val expired = _pending.value.filter { it.expiresAtMs <= now }
        if (expired.isEmpty()) return
        for (item in expired) {
            callbacks.remove(item.id)
        }
        _pending.value = _pending.value.filter { it.expiresAtMs > now }
    }

    fun cancelAll(reason: String = "Cancelled by Emergency Stop"): Int {
        val cancelledItems = synchronized(lock) {
            val current = _pending.value
            if (current.isEmpty()) return 0
            for (item in current) {
                callbacks.remove(item.id)
            }
            _pending.value = emptyList()
            current
        }
        for (item in cancelledItems) {
            AutomationHistoryManager.record(
                action = item.action,
                source = item.source,
                summary = "$reason: ${item.title}",
                status = AutomationStatus.DENIED
            )
        }
        return cancelledItems.size
    }

    fun toJsonArray(): JSONArray {
        val snapshot = synchronized(lock) {
            pruneExpiredLocked(System.currentTimeMillis())
            _pending.value
        }
        val arr = JSONArray()
        for (item in snapshot) arr.put(item.toJson())
        return arr
    }
}
