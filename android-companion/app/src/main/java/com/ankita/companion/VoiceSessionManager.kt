package com.ankita.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.regex.Pattern

enum class VoiceSessionState {
    IDLE,
    STANDBY,
    LISTENING_COMMAND,
    SPEAKING,
    ERROR
}

/**
 * Coordinates ANKITA voice sessions on Android:
 * - Enforces mutual exclusion so microphone capture and TTS output never overlap unexpectedly.
 * - Detects Hindi, Hinglish, and English stop/cancel commands ("Stop", "Ruko", "Cancel", "Bas", "Chup").
 * - Applies anti-echo cooldown after TTS completes so speaker tail never re-triggers wake standby.
 */
object VoiceSessionManager {
    private const val POST_TTS_COOLDOWN_MS = 1400L

    private val _state = MutableStateFlow(VoiceSessionState.IDLE)
    val state: StateFlow<VoiceSessionState> = _state.asStateFlow()

    private val _lastTranscript = MutableStateFlow("")
    val lastTranscript: StateFlow<String> = _lastTranscript.asStateFlow()

    private val _lastReply = MutableStateFlow("")
    val lastReply: StateFlow<String> = _lastReply.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var suppressMicUntilMs: Long = 0L

    private val STOP_PATTERN: Pattern = Pattern.compile(
        "^(?:(?:hey|hay|hi|ok|okay|oye|suno|sun|please|ankita|ankeeta|ankitha|हे|सुनो|अंकिता)\\s+)*" +
            "(?:stop|stop\\s+it|stop\\s+now|stop\\s+speaking|quiet|cancel|never\\s*mind|pause|wait|enough|abort|" +
            "ruko|ruk|ruk\\s+jao|bas|bas\\s+karo|chup|band\\s+karo|hatao|rehne\\s+do|" +
            "रुको|रुक\\s*जाओ|बस|बस\\s*करो|चुप|बंद\\s*करो|रद्द\\s*करो|कैंसल|स्टॉप)" +
            "(?:\\s+(?:please|now|it|ankita|yaar|bhai|अंकिता))*[.!?,;:।]*$",
        Pattern.CASE_INSENSITIVE
    )

    fun setState(next: VoiceSessionState, error: String? = null) {
        _state.value = next
        _lastError.value = if (next == VoiceSessionState.ERROR) error else null
    }

    fun recordTranscript(text: String) {
        _lastTranscript.value = text.trim()
    }

    fun recordReply(text: String) {
        _lastReply.value = text.trim()
    }

    fun markTtsStarted() {
        _state.value = VoiceSessionState.SPEAKING
        suppressMicUntilMs = Long.MAX_VALUE
    }

    fun markTtsEnded(resumeStandby: Boolean) {
        suppressMicUntilMs = System.currentTimeMillis() + POST_TTS_COOLDOWN_MS
        _state.value = if (resumeStandby) VoiceSessionState.STANDBY else VoiceSessionState.IDLE
    }

    fun isMicSuppressedByEchoGuard(): Boolean {
        val until = suppressMicUntilMs
        return System.currentTimeMillis() < until
    }

    fun isStopCommand(rawText: String): Boolean {
        val clean = rawText.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty() || clean.length > 64) return false
        return STOP_PATTERN.matcher(clean).matches()
    }

    fun detectLanguageTag(text: String): String {
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari) "hi-IN" else "en-IN"
    }

    fun clearForRevoke() {
        suppressMicUntilMs = 0L
        _lastTranscript.value = ""
        _lastReply.value = ""
        _lastError.value = null
        _state.value = VoiceSessionState.IDLE
    }

    fun normalize(text: String): String = text.lowercase(Locale.ROOT).trim()
}
