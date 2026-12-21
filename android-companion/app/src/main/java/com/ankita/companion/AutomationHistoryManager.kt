package com.ankita.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class AutomationStatus {
    EXECUTED,
    PENDING_CONFIRMATION,
    APPROVED,
    DENIED,
    BLOCKED_SECURITY,
    FAILED
}

data class AutomationRecord(
    val id: String,
    val timestampMs: Long,
    val timeLabel: String,
    val action: String,
    val source: String,
    val summary: String,
    val status: AutomationStatus
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampMs", timestampMs)
        put("timeLabel", timeLabel)
        put("action", action)
        put("source", source)
        put("summary", summary)
        put("status", status.name)
    }
}

/**
 * Local capped audit log for user-authorized phone actions.
 * Privacy rule: NEVER pass passwords, OTPs, PINs, or private message bodies into summary.
 */
object AutomationHistoryManager {
    private const val MAX_RECORDS = 80
    private val lock = Any()
    // Immutable and thread-safe on Android API 26+ (project minSdk = 26) and JVM 17.
    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    private val _records = MutableStateFlow<List<AutomationRecord>>(emptyList())
    val records: StateFlow<List<AutomationRecord>> = _records.asStateFlow()

    fun record(
        action: String,
        source: String,
        summary: String,
        status: AutomationStatus
    ): AutomationRecord {
        val now = System.currentTimeMillis()
        val timeLabel = timeFormatter.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
        val entry = AutomationRecord(
            id = "act_${now}_${(100..999).random()}",
            timestampMs = now,
            timeLabel = timeLabel,
            action = action.take(48),
            source = source.take(32),
            summary = summary.take(180),
            status = status
        )
        synchronized(lock) {
            val next = (listOf(entry) + _records.value).take(MAX_RECORDS)
            _records.value = next
        }
        return entry
    }

    fun toJsonArray(limit: Int = 30): JSONArray {
        val arr = JSONArray()
        for (item in _records.value.take(limit.coerceIn(1, MAX_RECORDS))) {
            arr.put(item.toJson())
        }
        return arr
    }

    fun clear() {
        synchronized(lock) {
            _records.value = emptyList()
        }
    }
}
