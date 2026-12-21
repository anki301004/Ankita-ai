package com.ankita.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Gemini Live-style voice session state machine shared across:
 * - WakeWordService (persistent foreground microphone owner)
 * - FloatingVoiceOverlayController (draggable bubble + expanded panel)
 * - MainActivity (companion UI)
 * - LocalBridgeServer (/voice-state sync to web app)
 */
enum class LiveVoiceState {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    PAUSED,
    INTERRUPTED,
    RECONNECTING,
    ENDED,
    ERROR
}

enum class VoiceControlIntent {
    NONE,
    STOP_SPEECH,
    PAUSE,
    RESUME,
    END_SESSION
}

data class ConversationTurn(
    val role: String, // "user" | "assistant"
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class LiveVoiceSnapshot(
    val state: LiveVoiceState = LiveVoiceState.IDLE,
    val sessionActive: Boolean = false,
    val muted: Boolean = false,
    val paused: Boolean = false,
    val overlayVisible: Boolean = false,
    val overlayExpanded: Boolean = false,
    val lastUserText: String = "",
    val lastAssistantText: String = "",
    val activeProvider: String = "",
    val statusDetail: String = "Ready",
    val errorMessage: String? = null,
    val audioLevel: Float = 0f,
    val turnId: Long = 0L,
    val historyCount: Int = 0
)

/**
 * Thread-safe singleton coordinator guaranteeing:
 * - Valid state synchronization across UI, Service, Overlay, and Web bridge.
 * - Turn-ID fencing so interrupted/stale AI replies never speak or duplicate.
 * - Bounded rolling conversation history (last 10 turns) sent to /api/chat.
 */
object LiveVoiceStateStore {
    const val MAX_HISTORY_TURNS = 10

    private val turnCounter = AtomicLong(0L)
    private val historyLock = Any()
    private val history = ArrayDeque<ConversationTurn>()

    private val _snapshot = MutableStateFlow(LiveVoiceSnapshot())
    val snapshot: StateFlow<LiveVoiceSnapshot> = _snapshot.asStateFlow()

    fun nextTurnId(): Long = turnCounter.incrementAndGet()
    fun currentTurnId(): Long = turnCounter.get()

    fun update(transform: (LiveVoiceSnapshot) -> LiveVoiceSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun setState(next: LiveVoiceState, detail: String? = null, error: String? = null) {
        _snapshot.value = _snapshot.value.copy(
            state = next,
            sessionActive = isActiveState(next),
            muted = if (next == LiveVoiceState.MUTED) true else if (next == LiveVoiceState.ENDED || next == LiveVoiceState.IDLE) false else _snapshot.value.muted,
            paused = if (next == LiveVoiceState.PAUSED) true else if (next == LiveVoiceState.ENDED || next == LiveVoiceState.IDLE) false else _snapshot.value.paused,
            statusDetail = detail ?: defaultLabelFor(next),
            errorMessage = if (next == LiveVoiceState.ERROR) error else null
        )
    }

    fun setAudioLevel(level: Float) {
        _snapshot.value = _snapshot.value.copy(audioLevel = level.coerceIn(0f, 1f))
    }

    fun appendHistory(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val size = synchronized(historyLock) {
            // Avoid duplicate back-to-back identical turns.
            val last = history.lastOrNull()
            if (last != null && last.role == role && last.text == clean) {
                return@synchronized history.size
            }
            history.addLast(ConversationTurn(role = role, text = clean))
            while (history.size > MAX_HISTORY_TURNS) {
                history.removeFirst()
            }
            history.size
        }
        _snapshot.value = _snapshot.value.copy(
            lastUserText = if (role == "user") clean else _snapshot.value.lastUserText,
            lastAssistantText = if (role == "assistant") clean else _snapshot.value.lastAssistantText,
            historyCount = size
        )
    }

    fun getHistorySnapshot(): List<ConversationTurn> = synchronized(historyLock) {
        history.toList()
    }

    fun clearHistory() {
        synchronized(historyLock) { history.clear() }
        _snapshot.value = _snapshot.value.copy(historyCount = 0)
    }

    fun resetSession() {
        turnCounter.incrementAndGet()
        _snapshot.value = LiveVoiceSnapshot(
            state = LiveVoiceState.ENDED,
            sessionActive = false,
            muted = false,
            paused = false,
            overlayVisible = false,
            overlayExpanded = false,
            statusDetail = "Conversation ended",
            audioLevel = 0f,
            turnId = turnCounter.get(),
            historyCount = synchronized(historyLock) { history.size }
        )
    }

    fun isActiveState(state: LiveVoiceState): Boolean = when (state) {
        LiveVoiceState.IDLE, LiveVoiceState.ENDED, LiveVoiceState.ERROR -> false
        else -> true
    }

    fun defaultLabelFor(state: LiveVoiceState): String = when (state) {
        LiveVoiceState.IDLE -> "Ready"
        LiveVoiceState.CONNECTING -> "Connecting..."
        LiveVoiceState.LISTENING -> "Listening..."
        LiveVoiceState.THINKING -> "Thinking..."
        LiveVoiceState.SPEAKING -> "Speaking..."
        LiveVoiceState.MUTED -> "Microphone muted"
        LiveVoiceState.PAUSED -> "Conversation paused"
        LiveVoiceState.INTERRUPTED -> "Interrupted"
        LiveVoiceState.RECONNECTING -> "Reconnecting..."
        LiveVoiceState.ENDED -> "Conversation ended"
        LiveVoiceState.ERROR -> "Error"
    }

    /**
     * Pure-JVM voice intent classifier supporting English, Hinglish, and Hindi Devanagari.
     */
    fun classifyVoiceIntent(rawText: String): VoiceControlIntent {
        val clean = rawText.trim().lowercase().replace(Regex("\\s+"), " ")
            .replace(Regex("[.!?,;:।]+$"), "")
        if (clean.isEmpty() || clean.length > 64) return VoiceControlIntent.NONE

        val endPhrases = setOf(
            "end conversation", "end session", "stop conversation", "bye ankita",
            "goodbye", "good bye", "close voice", "baat band karo", "session band karo",
            "अलविदा", "बात बंद करो", "सेशन बंद करो"
        )
        if (clean in endPhrases || clean.startsWith("end conversation")) {
            return VoiceControlIntent.END_SESSION
        }

        val pausePhrases = setOf(
            "pause", "pause conversation", "hold on", "wait a second",
            "thoda ruko", "abhi ruko", "pause karo", "रुक जाओ थोड़ा", "पॉज", "पॉज करो"
        )
        if (clean in pausePhrases) return VoiceControlIntent.PAUSE

        val resumePhrases = setOf(
            "continue", "resume", "resume conversation", "go on", "carry on",
            "aage badho", "chalo", "bolo", "bol", "phir se suno",
            "जारी रखो", "आगे बढ़ो", "बोलो", "चलो"
        )
        if (clean in resumePhrases) return VoiceControlIntent.RESUME

        if (VoiceSessionManager.isStopCommand(clean)) return VoiceControlIntent.STOP_SPEECH
        return VoiceControlIntent.NONE
    }

    /**
     * Pure-JVM edge-snap calculator so the floating bubble snaps cleanly to the nearest
     * horizontal screen edge and stays inside visible safe bounds after dragging or rotating.
     */
    fun snapBubblePosition(
        currentX: Int,
        currentY: Int,
        bubbleSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        marginPx: Int,
        topSafePx: Int,
        bottomSafePx: Int
    ): Pair<Int, Int> {
        val maxX = (screenWidthPx - bubbleSizePx - marginPx).coerceAtLeast(marginPx)
        val minY = topSafePx.coerceAtLeast(marginPx)
        val maxY = (screenHeightPx - bubbleSizePx - bottomSafePx).coerceAtLeast(minY)
        val centerX = currentX + bubbleSizePx / 2
        val targetX = if (abs(centerX) < screenWidthPx / 2) marginPx else maxX
        val targetY = currentY.coerceIn(minY, maxY)
        return targetX to targetY
    }
}
