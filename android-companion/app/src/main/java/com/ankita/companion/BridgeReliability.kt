package com.ankita.companion

/**
 * Explicit connection states shared by both Direct Phone Mode (LocalBridgeServer)
 * and Remote Bridge (CompanionBridgeClient).
 */
enum class BridgeConnectionState {
    DISCONNECTED,
    RECONNECTING,
    CONNECTED
}

/**
 * Categorized automation error codes so UI logs, bridge ACKs, and the AI voice agent
 * can cleanly distinguish missing elements, disconnects, timeouts, and security blocks.
 */
enum class AutomationErrorCode {
    NONE,
    ELEMENT_NOT_FOUND,
    BRIDGE_DISCONNECTED,
    TIMEOUT,
    SECURITY_BLOCKED,
    NO_ACTIVE_WINDOW,
    ACTION_REJECTED,
    INVALID_INPUT,
    DUPLICATE_IGNORED
}

/**
 * Structured outcome for every Accessibility or bridge action.
 * Never reports ok=true unless the underlying action actually returned success.
 */
data class ActionResult(
    val ok: Boolean,
    val errorCode: AutomationErrorCode = if (ok) AutomationErrorCode.NONE else AutomationErrorCode.ACTION_REJECTED,
    val message: String,
    val diagnostics: String = ""
) {
    fun formatLogLine(prefixIcon: String = if (ok) "✓" else if (errorCode == AutomationErrorCode.SECURITY_BLOCKED) "⚠" else "✕"): String {
        val codeTag = if (!ok && errorCode != AutomationErrorCode.NONE) "[${errorCode.name}] " else ""
        val diagSuffix = if (diagnostics.isNotBlank()) " ($diagnostics)" else ""
        return "$prefixIcon $codeTag$message$diagSuffix"
    }
}

/**
 * Bounded exponential backoff for automatic bridge reconnection without tight retry loops.
 */
class ReconnectBackoff(
    private val baseMs: Long = 1_000L,
    private val maxMs: Long = 15_000L
) {
    private var attempts: Int = 0

    @Synchronized
    fun nextDelayMs(): Long {
        val shift = attempts.coerceAtMost(6)
        attempts++
        val delay = baseMs * (1L shl shift)
        return delay.coerceAtMost(maxMs)
    }

    @Synchronized
    fun attemptCount(): Int = attempts

    @Synchronized
    fun reset() {
        attempts = 0
    }
}

/**
 * Thread-safe sliding-window deduplicator preventing duplicate execution of retried
 * bridge commands (by explicit command ID, or burst fingerprint when no ID is supplied).
 */
class CommandDeduplicator(
    private val windowMs: Long = 5_000L,
    private val maxEntries: Int = 64
) {
    private val seenAtMs = LinkedHashMap<String, Long>()

    @Synchronized
    fun shouldExecute(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = key.trim()
        if (clean.isEmpty()) return true
        pruneLocked(nowMs)
        val prev = seenAtMs[clean]
        if (prev != null && (nowMs - prev) < windowMs) {
            return false
        }
        seenAtMs[clean] = nowMs
        while (seenAtMs.size > maxEntries) {
            val eldest = seenAtMs.entries.iterator()
            if (eldest.hasNext()) {
                eldest.next()
                eldest.remove()
            } else {
                break
            }
        }
        return true
    }

    @Synchronized
    fun clear() {
        seenAtMs.clear()
    }

    private fun pruneLocked(nowMs: Long) {
        val iter = seenAtMs.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if ((nowMs - entry.value) >= windowMs) {
                iter.remove()
            }
        }
    }
}

/**
 * Prevents repeatedly scanning the Accessibility tree and spamming Dispatch Result Log
 * when the same nonexistent text is requested back-to-back in the same window.
 */
class MissingElementCooldown(
    private val cooldownMs: Long = 3_500L,
    private val maxEntries: Int = 24
) {
    private val lastMissAtMs = LinkedHashMap<String, Long>()

    @Synchronized
    fun isInCooldown(activePackage: String?, targetLabel: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = makeKey(activePackage, targetLabel)
        pruneLocked(nowMs)
        val last = lastMissAtMs[key] ?: return false
        return (nowMs - last) < cooldownMs
    }

    @Synchronized
    fun recordMiss(activePackage: String?, targetLabel: String, nowMs: Long = System.currentTimeMillis()) {
        val key = makeKey(activePackage, targetLabel)
        pruneLocked(nowMs)
        lastMissAtMs[key] = nowMs
        while (lastMissAtMs.size > maxEntries) {
            val eldest = lastMissAtMs.entries.iterator()
            if (eldest.hasNext()) {
                eldest.next()
                eldest.remove()
            } else {
                break
            }
        }
    }

    @Synchronized
    fun clearMatch(activePackage: String?, targetLabel: String) {
        lastMissAtMs.remove(makeKey(activePackage, targetLabel))
    }

    @Synchronized
    fun clear() {
        lastMissAtMs.clear()
    }

    private fun makeKey(activePackage: String?, targetLabel: String): String {
        val pkg = activePackage?.trim()?.lowercase().orEmpty()
        val lbl = BridgeElementMatcher.normalize(targetLabel)
        return "$pkg::$lbl"
    }

    private fun pruneLocked(nowMs: Long) {
        val iter = lastMissAtMs.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if ((nowMs - entry.value) >= cooldownMs) {
                iter.remove()
            }
        }
    }
}

/**
 * Pure-JVM text & contentDescription matcher used by Accessibility node lookup
 * and unit tests (no Android framework dependency).
 */
object BridgeElementMatcher {
    fun normalize(raw: String?): String =
        raw.orEmpty()
            .trim()
            .lowercase()
            .replace(Regex("\\s+"), " ")

    /**
     * Match quality score:
     * - 2 = exact match on text or contentDescription
     * - 1 = substring match on text or contentDescription
     * - 0 = no match
     */
    fun matchScore(candidateText: String?, contentDescription: String?, target: String): Int {
        val normTarget = normalize(target)
        if (normTarget.isEmpty()) return 0
        val normText = normalize(candidateText)
        val normDesc = normalize(contentDescription)
        if (normText == normTarget || normDesc == normTarget) return 2
        if ((normText.isNotEmpty() && normText.contains(normTarget)) ||
            (normDesc.isNotEmpty() && normDesc.contains(normTarget))
        ) {
            return 1
        }
        return 0
    }

    fun matches(candidateText: String?, contentDescription: String?, target: String): Boolean =
        matchScore(candidateText, contentDescription, target) > 0
}
