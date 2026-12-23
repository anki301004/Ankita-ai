package com.ankita.companion.ui

import com.ankita.companion.AnkitaApiPolicy
import com.ankita.companion.AutomationControlSnapshot
import com.ankita.companion.ChatMessage
import com.ankita.companion.ChatSession
import com.ankita.companion.ConversationTurn
import com.ankita.companion.ResearchSource

/**
 * Response style presets matching `POST /api/chat` in `server.ts`.
 */
enum class ChatResponseStyle(
    val apiValue: String,
    val label: String,
    val description: String
) {
    BALANCED("balanced", "Balanced", "Clear and helpful default answers"),
    CONCISE("concise", "Concise", "Short, direct responses"),
    DETAILED("detailed", "Detailed", "Thorough step-by-step explanations"),
    HINGLISH("hinglish", "Hinglish", "Natural Hindi + English mix");

    companion object {
        fun fromApiValue(raw: String?): ChatResponseStyle =
            entries.firstOrNull { it.apiValue.equals(raw?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

/**
 * Normalized message role for UI rendering.
 */
enum class ChatMessageRole(val wireValue: String) {
    USER("user"),
    ASSISTANT("assistant");

    companion object {
        fun fromRaw(raw: String?): ChatMessageRole = when (raw?.trim()?.lowercase()) {
            "assistant", "model" -> ASSISTANT
            else -> USER
        }
    }
}

/**
 * Origin channel for a message (matches [ChatMessage.source]).
 */
enum class ChatMessageSource(val wireValue: String) {
    CHAT("chat"),
    VOICE("voice");

    companion object {
        fun fromRaw(raw: String?): ChatMessageSource =
            if (raw?.trim().equals("voice", ignoreCase = true)) VOICE else CHAT
    }
}

/**
 * Streaming/generation lifecycle state for the active chat request.
 */
enum class ChatGenerationPhase {
    IDLE,
    CONNECTING,
    SEARCHING,
    STREAMING,
    COMPLETED,
    CANCELLED,
    ERROR;

    val isBusy: Boolean
        get() = this == CONNECTING || this == SEARCHING || this == STREAMING
}

/**
 * Reason why sending a message from the composer is currently blocked.
 */
enum class ChatBlockReason {
    NONE,
    BLANK_MESSAGE,
    MESSAGE_TOO_LONG,
    EMERGENCY_STOP,
    BACKEND_NOT_CONFIGURED,
    GENERATION_IN_PROGRESS
}

/**
 * Result of evaluating whether the chat composer may dispatch a message.
 */
data class ChatSendEligibility(
    val allowed: Boolean,
    val reason: ChatBlockReason,
    val message: String = ""
)

/**
 * Sanitized in-memory citation model for assistant responses.
 * Always constructed via [fromResearchSource] or [AnkitaChatPolicy.sanitizeCitations].
 */
data class ChatCitation(
    val title: String,
    val url: String,
    val snippet: String = ""
) {
    companion object {
        const val MAX_TITLE_CHARS = 160
        const val MAX_SNIPPET_CHARS = 320

        fun fromResearchSource(source: ResearchSource): ChatCitation? {
            val safeUrl = AnkitaApiPolicy.sanitizeCitationUrl(source.url) ?: return null
            val cleanTitle = source.title.trim().ifBlank { safeUrl }.take(MAX_TITLE_CHARS)
            val cleanSnippet = source.snippet.trim().take(MAX_SNIPPET_CHARS)
            return ChatCitation(title = cleanTitle, url = safeUrl, snippet = cleanSnippet)
        }
    }
}

/**
 * Active AI provider presentation metadata emitted during SSE streaming (`type: "provider"` / `done`).
 */
data class ChatProviderStatus(
    val providerId: String = "",
    val providerName: String = "",
    val model: String = "",
    val attempt: Int = 1
) {
    fun hasIdentity(): Boolean =
        providerName.isNotBlank() || model.isNotBlank() || providerId.isNotBlank()

    fun displayLabel(): String {
        val name = providerName.trim().ifBlank { providerId.trim() }
        val mdl = model.trim()
        return when {
            name.isNotEmpty() && mdl.isNotEmpty() -> "$name · $mdl"
            name.isNotEmpty() -> name
            mdl.isNotEmpty() -> mdl
            else -> "AI Provider"
        }
    }

    fun shortLabel(): String =
        providerName.trim().ifBlank { providerId.trim() }.ifBlank { model.trim() }.ifBlank { "AI" }
}

/**
 * Redacted chat error presentation state with retry context.
 */
data class ChatErrorState(
    val message: String,
    val failedPrompt: String = "",
    val retryable: Boolean = true,
    val isEmergencyBlocked: Boolean = false
) {
    companion object {
        fun create(
            rawMessage: String?,
            failedPrompt: String = "",
            retryable: Boolean = true,
            isEmergencyBlocked: Boolean = false,
            fallback: String = DEFAULT_FALLBACK_MESSAGE
        ): ChatErrorState {
            val safeFallback = AnkitaApiPolicy.redactErrorMessage(fallback.ifBlank { DEFAULT_FALLBACK_MESSAGE })
                .ifBlank { DEFAULT_FALLBACK_MESSAGE }
            val safeMsg = if (rawMessage.isNullOrBlank()) {
                safeFallback
            } else {
                AnkitaApiPolicy.redactErrorMessage(rawMessage).ifBlank { safeFallback }
            }
            return ChatErrorState(
                message = safeMsg,
                failedPrompt = failedPrompt.trim().take(AnkitaChatPolicy.MAX_DRAFT_CHARS),
                retryable = retryable && !isEmergencyBlocked,
                isEmergencyBlocked = isEmergencyBlocked
            )
        }

        const val DEFAULT_FALLBACK_MESSAGE = "Unable to get a response right now. Please try again."
    }
}

/**
 * Immutable UI model for a single rendered message bubble.
 * Citations remain in-memory only in Phase C2 (zero change to ChatHistoryStore schema).
 */
data class ChatUiMessage(
    val id: String,
    val role: ChatMessageRole,
    val text: String,
    val timestampMs: Long,
    val providerName: String = "",
    val model: String = "",
    val source: ChatMessageSource = ChatMessageSource.CHAT,
    val citations: List<ChatCitation> = emptyList(),
    val isStreaming: Boolean = false,
    val isError: Boolean = false
) {
    fun providerBadgeLabel(): String? {
        if (role != ChatMessageRole.ASSISTANT) return null
        val name = providerName.trim()
        val mdl = model.trim()
        return when {
            name.isNotEmpty() && mdl.isNotEmpty() -> "$name · $mdl"
            name.isNotEmpty() -> name
            mdl.isNotEmpty() -> mdl
            else -> null
        }
    }

    companion object {
        fun fromStoredMessage(
            stored: ChatMessage,
            citations: List<ChatCitation> = emptyList()
        ): ChatUiMessage = ChatUiMessage(
            id = stored.id,
            role = ChatMessageRole.fromRaw(stored.role),
            text = stored.text,
            timestampMs = stored.timestampMs,
            providerName = stored.providerName,
            model = stored.model,
            source = ChatMessageSource.fromRaw(stored.source),
            citations = citations,
            isStreaming = false,
            isError = false
        )
    }
}

/**
 * Lightweight summary row for the session sidebar and Assistant Home recent chats list.
 */
data class ChatSessionSummary(
    val id: String,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val messageCount: Int,
    val previewText: String = ""
) {
    companion object {
        const val MAX_PREVIEW_CHARS = 96

        fun fromStoredSession(session: ChatSession): ChatSessionSummary {
            val preview = session.messages.lastOrNull()?.text
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty()
                .take(MAX_PREVIEW_CHARS)
            return ChatSessionSummary(
                id = session.id,
                title = AnkitaChatPolicy.deriveSessionTitle(session.title),
                createdAtMs = session.createdAtMs,
                updatedAtMs = session.updatedAtMs,
                messageCount = session.messages.size,
                previewText = preview
            )
        }
    }
}

/**
 * Starter prompt suggestion shown on Assistant Home and empty Chat state.
 */
data class ChatStarterPrompt(
    val id: String,
    val label: String,
    val prompt: String,
    val responseStyle: ChatResponseStyle = ChatResponseStyle.BALANCED
)

/**
 * Immutable composer input and per-send options.
 */
data class ChatComposerState(
    val draftText: String = "",
    val responseStyle: ChatResponseStyle = ChatResponseStyle.BALANCED,
    val liveWebSearch: Boolean = true,
    val lowDataMode: Boolean = false
)

/**
 * Single immutable UI snapshot exposed by the future Phase C2 chat controller.
 */
data class AnkitaChatUiState(
    val sessions: List<ChatSessionSummary> = emptyList(),
    val activeSessionId: String? = null,
    val activeSessionTitle: String = AnkitaChatPolicy.DEFAULT_SESSION_TITLE,
    val messages: List<ChatUiMessage> = emptyList(),
    val streamingMessageId: String? = null,
    val generationPhase: ChatGenerationPhase = ChatGenerationPhase.IDLE,
    val activeProvider: ChatProviderStatus? = null,
    val activeMode: String = "chat",
    val composer: ChatComposerState = ChatComposerState(),
    val error: ChatErrorState? = null,
    val healthState: BackendHealthUiState = BackendHealthUiState.NOT_CONFIGURED,
    val historyLoaded: Boolean = false,
    val showHistoryPaneOnCompact: Boolean = false
) {
    val isGenerating: Boolean
        get() = generationPhase.isBusy

    val hasActiveConversation: Boolean
        get() = messages.isNotEmpty()

    val lastUserMessageText: String?
        get() = messages.lastOrNull { it.role == ChatMessageRole.USER }?.text

    fun canRetry(controlState: AutomationControlSnapshot): Boolean =
        AnkitaChatPolicy.shouldShowRetry(this, controlState)
}

/**
 * Pure-JVM chat policies and immutable state transition helpers (zero Android dependencies).
 */
object AnkitaChatPolicy {
    const val DEFAULT_SESSION_TITLE = "New chat"
    const val MAX_SESSION_TITLE_CHARS = 80
    const val MAX_DRAFT_CHARS = 6_000
    const val MAX_HISTORY_TURNS = 12
    const val MAX_HISTORY_TURN_CHARS = 2_000
    const val MAX_CITATIONS_PER_MESSAGE = 8
    const val MAX_RECENT_SESSIONS_HOME = 5

    val defaultStarterPrompts: List<ChatStarterPrompt> = listOf(
        ChatStarterPrompt(
            id = "study-explain",
            label = "Explain simply",
            prompt = "Explain a difficult concept to me step by step with a simple example."
        ),
        ChatStarterPrompt(
            id = "hinglish-summary",
            label = "Hinglish help",
            prompt = "Aaj mujhe ek quick Hinglish study summary bana do.",
            responseStyle = ChatResponseStyle.HINGLISH
        ),
        ChatStarterPrompt(
            id = "quick-plan",
            label = "Plan my day",
            prompt = "Help me build a focused study and task plan for today."
        ),
        ChatStarterPrompt(
            id = "quick-code",
            label = "Debug helper",
            prompt = "Give me a quick checklist to debug a crash or logic bug cleanly."
        )
    )

    fun evaluateSendEligibility(
        draftText: String,
        controlState: AutomationControlSnapshot,
        healthState: BackendHealthUiState,
        isGenerating: Boolean,
        hasConfiguredBaseUrl: Boolean = healthState != BackendHealthUiState.NOT_CONFIGURED
    ): ChatSendEligibility {
        if (!AnkitaLayoutPolicy.canUseAiChat(controlState)) {
            return ChatSendEligibility(
                allowed = false,
                reason = ChatBlockReason.EMERGENCY_STOP,
                message = "Chat is blocked while Emergency Stop is active. Tap Resume from Stop to continue."
            )
        }
        if (isGenerating) {
            return ChatSendEligibility(
                allowed = false,
                reason = ChatBlockReason.GENERATION_IN_PROGRESS,
                message = "Stop or wait for the current reply before sending another message."
            )
        }
        if (!hasConfiguredBaseUrl || healthState == BackendHealthUiState.NOT_CONFIGURED) {
            return ChatSendEligibility(
                allowed = false,
                reason = ChatBlockReason.BACKEND_NOT_CONFIGURED,
                message = "Configure an HTTPS ANKITA server URL in Control -> API Settings."
            )
        }
        val trimmed = draftText.trim()
        if (trimmed.isEmpty()) {
            return ChatSendEligibility(
                allowed = false,
                reason = ChatBlockReason.BLANK_MESSAGE,
                message = "Type a message to send."
            )
        }
        if (trimmed.length > MAX_DRAFT_CHARS) {
            return ChatSendEligibility(
                allowed = false,
                reason = ChatBlockReason.MESSAGE_TOO_LONG,
                message = "Message exceeds the $MAX_DRAFT_CHARS character limit."
            )
        }
        return ChatSendEligibility(allowed = true, reason = ChatBlockReason.NONE)
    }

    fun shouldShowRetry(
        state: AnkitaChatUiState,
        controlState: AutomationControlSnapshot
    ): Boolean {
        val err = state.error ?: return false
        return !state.isGenerating &&
            err.retryable &&
            !err.isEmergencyBlocked &&
            err.failedPrompt.isNotBlank() &&
            AnkitaLayoutPolicy.canUseAiChat(controlState) &&
            state.healthState != BackendHealthUiState.NOT_CONFIGURED
    }

    fun sanitizeCitations(
        sources: List<ResearchSource>,
        maxCount: Int = MAX_CITATIONS_PER_MESSAGE
    ): List<ChatCitation> {
        val safeMax = maxCount.coerceAtLeast(0)
        if (safeMax == 0 || sources.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<String, ChatCitation>()
        for (source in sources) {
            val clean = ChatCitation.fromResearchSource(source) ?: continue
            deduped.putIfAbsent(clean.url, clean)
            if (deduped.size >= safeMax) break
        }
        return deduped.values.toList()
    }

    fun buildHistoryTurns(
        messages: List<ChatUiMessage>,
        maxTurns: Int = MAX_HISTORY_TURNS
    ): List<ConversationTurn> {
        val safeMax = maxTurns.coerceAtLeast(0)
        if (safeMax == 0 || messages.isEmpty()) return emptyList()
        return messages
            .filter { !it.isStreaming && !it.isError && it.text.isNotBlank() }
            .takeLast(safeMax)
            .map { msg ->
                ConversationTurn(
                    role = msg.role.wireValue,
                    text = msg.text.trim().take(MAX_HISTORY_TURN_CHARS),
                    timestampMs = msg.timestampMs
                )
            }
    }

    fun deriveSessionTitle(
        rawTitleOrFirstMessage: String?,
        fallback: String = DEFAULT_SESSION_TITLE
    ): String {
        val singleLine = rawTitleOrFirstMessage.orEmpty()
            .replace(Regex("\\s+"), " ")
            .trim()
        return singleLine.ifEmpty { fallback }.take(MAX_SESSION_TITLE_CHARS)
    }

    fun recentHomeSessions(
        sessions: List<ChatSessionSummary>,
        maxCount: Int = MAX_RECENT_SESSIONS_HOME
    ): List<ChatSessionSummary> =
        sessions
            .sortedByDescending { it.updatedAtMs }
            .take(maxCount.coerceAtLeast(0))

    fun deriveStatusText(
        phase: ChatGenerationPhase,
        activeProvider: ChatProviderStatus?,
        controlState: AutomationControlSnapshot,
        healthState: BackendHealthUiState,
        defaultProviderName: String? = null
    ): String {
        if (controlState.emergencyStopped) return "Emergency Stop active"
        return when (phase) {
            ChatGenerationPhase.CONNECTING -> "Connecting to AI provider..."
            ChatGenerationPhase.SEARCHING -> "Searching the web..."
            ChatGenerationPhase.STREAMING -> {
                val label = activeProvider?.takeIf { it.hasIdentity() }?.shortLabel()
                if (label != null) "Responding · $label" else "Responding..."
            }
            ChatGenerationPhase.CANCELLED -> "Generation stopped"
            ChatGenerationPhase.ERROR -> "Response failed"
            ChatGenerationPhase.IDLE,
            ChatGenerationPhase.COMPLETED -> {
                val base = when (healthState) {
                    BackendHealthUiState.NOT_CONFIGURED -> "Server not configured"
                    BackendHealthUiState.CHECKING -> "Checking connection..."
                    BackendHealthUiState.OFFLINE -> "Backend offline"
                    BackendHealthUiState.ONLINE -> {
                        val active = activeProvider?.takeIf { it.hasIdentity() }?.shortLabel()
                            ?: defaultProviderName?.trim()?.takeIf { it.isNotEmpty() }
                        if (active != null) "Online · $active" else "Online"
                    }
                }
                if (controlState.paused) "$base · Automation paused (Chat ready)" else base
            }
        }
    }

    fun applyProviderSelected(
        state: AnkitaChatUiState,
        providerId: String,
        providerName: String,
        model: String,
        attempt: Int
    ): AnkitaChatUiState {
        val status = ChatProviderStatus(
            providerId = providerId.trim(),
            providerName = providerName.trim(),
            model = model.trim(),
            attempt = attempt.coerceAtLeast(1)
        )
        if (!status.hasIdentity()) return state
        val targetId = state.streamingMessageId
        val updatedMessages = if (targetId != null) {
            state.messages.map { msg ->
                if (msg.id == targetId) {
                    msg.copy(
                        providerName = status.providerName.ifBlank { msg.providerName },
                        model = status.model.ifBlank { msg.model }
                    )
                } else {
                    msg
                }
            }
        } else {
            state.messages
        }
        return state.copy(
            activeProvider = status,
            messages = updatedMessages
        )
    }

    fun applyGenerationError(
        state: AnkitaChatUiState,
        rawError: String?,
        failedPrompt: String,
        controlState: AutomationControlSnapshot
    ): AnkitaChatUiState {
        val emergencyBlocked = !AnkitaLayoutPolicy.canUseAiChat(controlState)
        val err = ChatErrorState.create(
            rawMessage = rawError,
            failedPrompt = failedPrompt,
            retryable = !emergencyBlocked,
            isEmergencyBlocked = emergencyBlocked
        )
        val targetId = state.streamingMessageId
        val updatedMessages = if (targetId != null) {
            state.messages.mapNotNull { msg ->
                if (msg.id != targetId) {
                    msg
                } else if (msg.text.isBlank()) {
                    null
                } else {
                    msg.copy(isStreaming = false, isError = true)
                }
            }
        } else {
            state.messages
        }
        return state.copy(
            messages = updatedMessages,
            streamingMessageId = null,
            generationPhase = ChatGenerationPhase.ERROR,
            error = err
        )
    }

    fun applyGenerationCancelled(state: AnkitaChatUiState): AnkitaChatUiState {
        val targetId = state.streamingMessageId
        val updatedMessages = if (targetId != null) {
            state.messages.mapNotNull { msg ->
                if (msg.id != targetId) {
                    msg
                } else if (msg.text.isBlank()) {
                    null
                } else {
                    msg.copy(isStreaming = false)
                }
            }
        } else {
            state.messages
        }
        return state.copy(
            messages = updatedMessages,
            streamingMessageId = null,
            generationPhase = ChatGenerationPhase.CANCELLED
        )
    }

    fun formatRelativeTime(timestampMs: Long, nowMs: Long): String {
        if (timestampMs <= 0L || nowMs < timestampMs) return "Earlier"
        val deltaSec = (nowMs - timestampMs) / 1_000L
        return when {
            deltaSec < 60L -> "Just now"
            deltaSec < 3_600L -> "${deltaSec / 60L}m ago"
            deltaSec < 86_400L -> "${deltaSec / 3_600L}h ago"
            deltaSec < 604_800L -> "${deltaSec / 86_400L}d ago"
            else -> "Earlier"
        }
    }
}

/**
 * Inline style kinds emitted by [AnkitaMarkdownParser].
 */
enum class ChatInlineStyle {
    PLAIN,
    BOLD,
    ITALIC,
    BOLD_ITALIC,
    CODE
}

/**
 * A single styled text run inside a parsed Markdown-like block.
 */
data class ChatInlineSpan(
    val text: String,
    val style: ChatInlineStyle = ChatInlineStyle.PLAIN
)

/**
 * Block-level AST nodes for lightweight native chat rendering (zero external dependencies).
 * Raw HTML is never interpreted and always remains plain text.
 */
sealed class ChatMarkdownBlock {
    data class Heading(
        val level: Int,
        val spans: List<ChatInlineSpan>
    ) : ChatMarkdownBlock()

    data class Paragraph(
        val spans: List<ChatInlineSpan>
    ) : ChatMarkdownBlock()

    data class BulletItem(
        val spans: List<ChatInlineSpan>,
        val marker: String = "•"
    ) : ChatMarkdownBlock()

    data class NumberedItem(
        val number: String,
        val spans: List<ChatInlineSpan>
    ) : ChatMarkdownBlock()

    data class CodeBlock(
        val language: String,
        val code: String
    ) : ChatMarkdownBlock()
}

/**
 * Pure-JVM, streaming-safe lightweight Markdown-like parser.
 *
 * Supported syntax:
 * - Fenced code blocks (` ```lang ... ``` `, tolerates unclosed fences during streaming)
 * - Headings (`#`, `##`, `###`)
 * - Bullet lists (`- `, `* `, `• `)
 * - Numbered lists (`1. `, `2) `)
 * - Inline bold (`**text**`), italic (`*text*`), bold+italic (`***text***`), and inline code (`` `code` ``)
 *
 * Raw HTML tags and unclosed inline delimiters degrade safely to plain text.
 */
object AnkitaMarkdownParser {
    const val MAX_INPUT_CHARS = 16_000
    const val MAX_BLOCKS = 200

    private val HEADING_REGEX = Regex("""^(#{1,3})\s+(.+)$""")
    private val BULLET_REGEX = Regex("""^\s*[-*•]\s+(.+)$""")
    private val NUMBERED_REGEX = Regex("""^\s*(\d+)[.)]\s+(.+)$""")
    private val CODE_FENCE_OPEN_REGEX = Regex("""^\s*(`{3,})([A-Za-z0-9_+#.-]*)\s*$""")
    private val CODE_FENCE_CLOSE_REGEX = Regex("""^\s*(`{3,})\s*$""")

    fun parse(raw: String): List<ChatMarkdownBlock> {
        if (raw.isEmpty()) return emptyList()
        val normalized = raw
            .take(MAX_INPUT_CHARS)
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val lines = normalized.split('\n')
        val blocks = mutableListOf<ChatMarkdownBlock>()
        val paragraphLines = mutableListOf<String>()

        var inCodeFence = false
        var openFenceBackticks = 0
        var fenceLanguage = ""
        val codeLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isEmpty() || blocks.size >= MAX_BLOCKS) {
                paragraphLines.clear()
                return
            }
            val joined = paragraphLines.joinToString("\n").trimEnd()
            paragraphLines.clear()
            if (joined.isNotBlank()) {
                blocks.add(ChatMarkdownBlock.Paragraph(parseInline(joined)))
            }
        }

        fun flushCodeBlock() {
            if (blocks.size >= MAX_BLOCKS) {
                codeLines.clear()
                fenceLanguage = ""
                openFenceBackticks = 0
                return
            }
            blocks.add(
                ChatMarkdownBlock.CodeBlock(
                    language = fenceLanguage,
                    code = codeLines.joinToString("\n")
                )
            )
            codeLines.clear()
            fenceLanguage = ""
            openFenceBackticks = 0
        }

        for (line in lines) {
            if (blocks.size >= MAX_BLOCKS) break

            if (inCodeFence) {
                val closeMatch = CODE_FENCE_CLOSE_REGEX.matchEntire(line)
                if (closeMatch != null && closeMatch.groupValues[1].length >= openFenceBackticks) {
                    inCodeFence = false
                    flushCodeBlock()
                } else {
                    codeLines.add(line)
                }
                continue
            }

            val openFenceMatch = CODE_FENCE_OPEN_REGEX.matchEntire(line)
            if (openFenceMatch != null) {
                flushParagraph()
                inCodeFence = true
                openFenceBackticks = openFenceMatch.groupValues[1].length
                fenceLanguage = openFenceMatch.groupValues[2]
                continue
            }

            if (line.isBlank()) {
                flushParagraph()
                continue
            }

            val headingMatch = HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                flushParagraph()
                val level = headingMatch.groupValues[1].length
                val content = headingMatch.groupValues[2].trim()
                blocks.add(ChatMarkdownBlock.Heading(level = level, spans = parseInline(content)))
                continue
            }

            val bulletMatch = BULLET_REGEX.matchEntire(line)
            if (bulletMatch != null) {
                flushParagraph()
                blocks.add(ChatMarkdownBlock.BulletItem(spans = parseInline(bulletMatch.groupValues[1])))
                continue
            }

            val numberedMatch = NUMBERED_REGEX.matchEntire(line)
            if (numberedMatch != null) {
                flushParagraph()
                blocks.add(
                    ChatMarkdownBlock.NumberedItem(
                        number = numberedMatch.groupValues[1],
                        spans = parseInline(numberedMatch.groupValues[2])
                    )
                )
                continue
            }

            paragraphLines.add(line)
        }

        if (inCodeFence) {
            flushCodeBlock()
        } else {
            flushParagraph()
        }

        return blocks
    }

    fun parseInline(text: String): List<ChatInlineSpan> {
        if (text.isEmpty()) return emptyList()
        val bounded = if (text.length > MAX_INPUT_CHARS) text.take(MAX_INPUT_CHARS) else text
        val out = mutableListOf<ChatInlineSpan>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                appendSpan(out, plain.toString(), ChatInlineStyle.PLAIN)
                plain.clear()
            }
        }

        // Monotonic missing-delimiter flags ensure each failed forward scan happens at most once.
        var noMoreBacktick = false
        var noMoreTripleStar = false
        var noMoreDoubleStar = false
        var noMoreSingleStar = false

        var i = 0
        val n = bounded.length
        while (i < n) {
            val ch = bounded[i]

            if (ch == '`' && !noMoreBacktick) {
                val close = bounded.indexOf('`', startIndex = i + 1)
                if (close < 0) {
                    noMoreBacktick = true
                } else if (close > i + 1) {
                    flushPlain()
                    appendSpan(out, bounded.substring(i + 1, close), ChatInlineStyle.CODE)
                    i = close + 1
                    continue
                }
            }

            if (ch == '*') {
                // Bold + italic (***text***)
                if (!noMoreTripleStar && i + 2 < n && bounded[i + 1] == '*' && bounded[i + 2] == '*') {
                    val close = bounded.indexOf("***", startIndex = i + 3)
                    if (close < 0) {
                        noMoreTripleStar = true
                    } else if (close > i + 3) {
                        flushPlain()
                        appendSpan(out, bounded.substring(i + 3, close), ChatInlineStyle.BOLD_ITALIC)
                        i = close + 3
                        continue
                    }
                }
                // Bold (**text**)
                if (!noMoreDoubleStar && i + 1 < n && bounded[i + 1] == '*') {
                    val close = bounded.indexOf("**", startIndex = i + 2)
                    if (close < 0) {
                        noMoreDoubleStar = true
                    } else if (close > i + 2) {
                        flushPlain()
                        appendSpan(out, bounded.substring(i + 2, close), ChatInlineStyle.BOLD)
                        i = close + 2
                        continue
                    }
                }
                // Italic (*text*), requiring standalone '*' followed by non-whitespace
                if (!noMoreSingleStar &&
                    i + 1 < n &&
                    bounded[i + 1] != '*' &&
                    (i == 0 || bounded[i - 1] != '*') &&
                    !bounded[i + 1].isWhitespace()
                ) {
                    val close = findClosingSingleAsterisk(bounded, i + 1)
                    if (close < 0) {
                        noMoreSingleStar = true
                    } else if (close > i + 1) {
                        flushPlain()
                        appendSpan(out, bounded.substring(i + 1, close), ChatInlineStyle.ITALIC)
                        i = close + 1
                        continue
                    }
                }
            }

            plain.append(ch)
            i++
        }

        flushPlain()
        return out
    }

    private fun findClosingSingleAsterisk(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length) {
            if (text[idx] == '*') {
                val prevIsSpace = text[idx - 1].isWhitespace()
                val nextIsStar = idx + 1 < text.length && text[idx + 1] == '*'
                if (!prevIsSpace && !nextIsStar) {
                    return idx
                }
            }
            idx++
        }
        return -1
    }

    private fun appendSpan(
        target: MutableList<ChatInlineSpan>,
        text: String,
        style: ChatInlineStyle
    ) {
        if (text.isEmpty()) return
        val last = target.lastOrNull()
        if (last != null && last.style == style && style == ChatInlineStyle.PLAIN) {
            target[target.lastIndex] = last.copy(text = last.text + text)
        } else {
            target.add(ChatInlineSpan(text = text, style = style))
        }
    }
}
