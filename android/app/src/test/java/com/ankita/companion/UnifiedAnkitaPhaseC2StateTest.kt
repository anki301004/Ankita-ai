package com.ankita.companion

import com.ankita.companion.ui.AnkitaChatPolicy
import com.ankita.companion.ui.AnkitaChatUiState
import com.ankita.companion.ui.AnkitaMarkdownParser
import com.ankita.companion.ui.BackendHealthUiState
import com.ankita.companion.ui.ChatBlockReason
import com.ankita.companion.ui.ChatErrorState
import com.ankita.companion.ui.ChatGenerationPhase
import com.ankita.companion.ui.ChatInlineSpan
import com.ankita.companion.ui.ChatInlineStyle
import com.ankita.companion.ui.ChatMarkdownBlock
import com.ankita.companion.ui.ChatMessageRole
import com.ankita.companion.ui.ChatMessageSource
import com.ankita.companion.ui.ChatProviderStatus
import com.ankita.companion.ui.ChatResponseStyle
import com.ankita.companion.ui.ChatSessionSummary
import com.ankita.companion.ui.ChatUiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase C2 Step 1:
 * - Chat state models & mappings from ChatHistoryStore records
 * - Composer send eligibility under ACTIVE / PAUSED / EMERGENCY_STOP / unconfigured / busy
 * - Retry, error redaction, provider selection, and cancellation transitions
 * - Citation sanitization & history turn slicing
 * - Lightweight streaming-safe Markdown-like parser
 */
class UnifiedAnkitaPhaseC2StateTest {

    @Test
    fun responseStyleAndRoleMapping_normalizeWireValuesSafely() {
        assertEquals(ChatResponseStyle.BALANCED, ChatResponseStyle.fromApiValue(null))
        assertEquals(ChatResponseStyle.CONCISE, ChatResponseStyle.fromApiValue("concise"))
        assertEquals(ChatResponseStyle.DETAILED, ChatResponseStyle.fromApiValue("DETAILED"))
        assertEquals(ChatResponseStyle.HINGLISH, ChatResponseStyle.fromApiValue(" hinglish "))
        assertEquals(ChatResponseStyle.BALANCED, ChatResponseStyle.fromApiValue("unknown"))

        assertEquals(ChatMessageRole.ASSISTANT, ChatMessageRole.fromRaw("assistant"))
        assertEquals(ChatMessageRole.ASSISTANT, ChatMessageRole.fromRaw("model"))
        assertEquals(ChatMessageRole.USER, ChatMessageRole.fromRaw("user"))
        assertEquals(ChatMessageRole.USER, ChatMessageRole.fromRaw("other"))

        assertEquals(ChatMessageSource.VOICE, ChatMessageSource.fromRaw("voice"))
        assertEquals(ChatMessageSource.CHAT, ChatMessageSource.fromRaw("chat"))
        assertEquals(ChatMessageSource.CHAT, ChatMessageSource.fromRaw(null))
    }

    @Test
    fun sendEligibility_enforcesSafetyAndComposerConstraints() {
        val active = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        val paused = AutomationControlSnapshot(paused = true, emergencyStopped = false)
        val emergency = AutomationControlSnapshot(paused = false, emergencyStopped = true)

        assertTrue(
            AnkitaChatPolicy.evaluateSendEligibility(
                draftText = "Hello Ankita",
                controlState = active,
                healthState = BackendHealthUiState.ONLINE,
                isGenerating = false
            ).allowed
        )

        // Pause All blocks device automation, NOT AI chat.
        assertTrue(
            AnkitaChatPolicy.evaluateSendEligibility(
                draftText = "Explain Ohm's law",
                controlState = paused,
                healthState = BackendHealthUiState.ONLINE,
                isGenerating = false
            ).allowed
        )

        // Offline/checking still allow retry attempt if base URL is configured.
        assertTrue(
            AnkitaChatPolicy.evaluateSendEligibility(
                draftText = "Retry ping",
                controlState = active,
                healthState = BackendHealthUiState.OFFLINE,
                isGenerating = false
            ).allowed
        )

        val stopped = AnkitaChatPolicy.evaluateSendEligibility(
            draftText = "Hello",
            controlState = emergency,
            healthState = BackendHealthUiState.ONLINE,
            isGenerating = false
        )
        assertFalse(stopped.allowed)
        assertEquals(ChatBlockReason.EMERGENCY_STOP, stopped.reason)

        val busy = AnkitaChatPolicy.evaluateSendEligibility(
            draftText = "Hello",
            controlState = active,
            healthState = BackendHealthUiState.ONLINE,
            isGenerating = true
        )
        assertFalse(busy.allowed)
        assertEquals(ChatBlockReason.GENERATION_IN_PROGRESS, busy.reason)

        val unconfigured = AnkitaChatPolicy.evaluateSendEligibility(
            draftText = "Hello",
            controlState = active,
            healthState = BackendHealthUiState.NOT_CONFIGURED,
            isGenerating = false
        )
        assertFalse(unconfigured.allowed)
        assertEquals(ChatBlockReason.BACKEND_NOT_CONFIGURED, unconfigured.reason)

        val blank = AnkitaChatPolicy.evaluateSendEligibility(
            draftText = "   \n  ",
            controlState = active,
            healthState = BackendHealthUiState.ONLINE,
            isGenerating = false
        )
        assertFalse(blank.allowed)
        assertEquals(ChatBlockReason.BLANK_MESSAGE, blank.reason)

        val tooLong = AnkitaChatPolicy.evaluateSendEligibility(
            draftText = "a".repeat(AnkitaChatPolicy.MAX_DRAFT_CHARS + 1),
            controlState = active,
            healthState = BackendHealthUiState.ONLINE,
            isGenerating = false
        )
        assertFalse(tooLong.allowed)
        assertEquals(ChatBlockReason.MESSAGE_TOO_LONG, tooLong.reason)
    }

    @Test
    fun storedModelMappings_andRecentHomeSessions_preserveOrderingAndPreview() {
        val storedMsg = ChatMessage(
            id = "m1",
            role = "assistant",
            text = "Newton's second law is F = ma.",
            timestampMs = 1_000L,
            providerName = "Gemini",
            model = "gemini-helium",
            source = "chat"
        )
        val uiMsg = ChatUiMessage.fromStoredMessage(storedMsg)
        assertEquals(ChatMessageRole.ASSISTANT, uiMsg.role)
        assertEquals("Gemini · gemini-helium", uiMsg.providerBadgeLabel())

        val older = ChatSessionSummary.fromStoredSession(
            ChatSession(
                id = "s1",
                title = "  Old\n  Session  ",
                createdAtMs = 100L,
                updatedAtMs = 200L,
                messages = listOf(storedMsg.copy(text = "Line 1\n  Line 2"))
            )
        )
        val newer = ChatSessionSummary.fromStoredSession(
            ChatSession(
                id = "s2",
                title = "",
                createdAtMs = 300L,
                updatedAtMs = 500L,
                messages = emptyList()
            )
        )

        assertEquals("Old Session", older.title)
        assertEquals("Line 1 Line 2", older.previewText)
        assertEquals("New chat", newer.title)

        val recent = AnkitaChatPolicy.recentHomeSessions(listOf(older, newer), maxCount = 1)
        assertEquals(listOf("s2"), recent.map { it.id })
    }

    @Test
    fun sanitizeCitations_deduplicatesDropsUnsafeUrlsAndCapsCount() {
        val sources = listOf(
            ResearchSource(title = "NCERT", url = "https://ncert.nic.in/book", snippet = "Official"),
            ResearchSource(title = "Duplicate", url = "https://ncert.nic.in/book", snippet = "Dup"),
            ResearchSource(title = "Evil", url = "javascript:alert(1)", snippet = "Bad"),
            ResearchSource(title = "", url = "http://example.org/info", snippet = "Fallback title")
        )
        val clean = AnkitaChatPolicy.sanitizeCitations(sources, maxCount = 8)
        assertEquals(2, clean.size)
        assertEquals("NCERT", clean[0].title)
        assertEquals("http://example.org/info", clean[1].title)

        val many = (1..12).map { ResearchSource("Site $it", "https://example.com/$it") }
        assertEquals(8, AnkitaChatPolicy.sanitizeCitations(many).size)
    }

    @Test
    fun buildHistoryTurns_excludesStreamingErrorAndBlankMessagesAndCapsLength() {
        val messages = listOf(
            ChatUiMessage("1", ChatMessageRole.USER, "Hi", 10L),
            ChatUiMessage("2", ChatMessageRole.ASSISTANT, "Hello!", 20L),
            ChatUiMessage("3", ChatMessageRole.ASSISTANT, "", 30L, isStreaming = true),
            ChatUiMessage("4", ChatMessageRole.ASSISTANT, "Failed", 40L, isError = true),
            ChatUiMessage("5", ChatMessageRole.USER, "x".repeat(2_500), 50L)
        )
        val turns = AnkitaChatPolicy.buildHistoryTurns(messages, maxTurns = 2)
        assertEquals(2, turns.size)
        assertEquals("assistant", turns[0].role)
        assertEquals("Hello!", turns[0].text)
        assertEquals("user", turns[1].role)
        assertEquals(AnkitaChatPolicy.MAX_HISTORY_TURN_CHARS, turns[1].text.length)
    }

    @Test
    fun stateTransitions_handleProviderSelectedErrorRedactionRetryAndCancel() {
        val active = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        val emergency = AutomationControlSnapshot(paused = false, emergencyStopped = true)

        val base = AnkitaChatUiState(
            activeSessionId = "s1",
            messages = listOf(
                ChatUiMessage("u1", ChatMessageRole.USER, "Explain gravity", 10L),
                ChatUiMessage("a1", ChatMessageRole.ASSISTANT, "", 11L, isStreaming = true)
            ),
            streamingMessageId = "a1",
            generationPhase = ChatGenerationPhase.CONNECTING,
            healthState = BackendHealthUiState.ONLINE
        )

        val withProvider = AnkitaChatPolicy.applyProviderSelected(
            state = base,
            providerId = "groq-free",
            providerName = "Groq",
            model = "llama-3.3-70b-versatile",
            attempt = 2
        )
        assertNotNull(withProvider.activeProvider)
        assertEquals("Groq · llama-3.3-70b-versatile", withProvider.activeProvider?.displayLabel())
        assertEquals("Groq", withProvider.messages[1].providerName)

        // Cancel with blank streaming text removes the empty assistant bubble cleanly.
        val cancelledEmpty = AnkitaChatPolicy.applyGenerationCancelled(withProvider)
        assertEquals(ChatGenerationPhase.CANCELLED, cancelledEmpty.generationPhase)
        assertNull(cancelledEmpty.streamingMessageId)
        assertEquals(1, cancelledEmpty.messages.size)

        // Cancel with partial streamed text retains partial text and clears isStreaming.
        val partial = withProvider.copy(
            messages = listOf(
                withProvider.messages[0],
                withProvider.messages[1].copy(text = "Gravity is ")
            )
        )
        val cancelledPartial = AnkitaChatPolicy.applyGenerationCancelled(partial)
        assertEquals("Gravity is ", cancelledPartial.messages[1].text)
        assertFalse(cancelledPartial.messages[1].isStreaming)

        // Error redacts secrets and enables retry only when not emergency-stopped.
        val errored = AnkitaChatPolicy.applyGenerationError(
            state = partial,
            rawError = "Failed Bearer secret123 key=AIzaSyA1B2C3D4E5F6G7H8I9",
            failedPrompt = "Explain gravity",
            controlState = active
        )
        assertEquals(ChatGenerationPhase.ERROR, errored.generationPhase)
        assertFalse(errored.error?.message.orEmpty().contains("secret123"))
        assertFalse(errored.error?.message.orEmpty().contains("AIzaSyA1B2C3D4E5F6G7H8I9"))
        assertTrue(errored.canRetry(active))
        assertFalse(errored.canRetry(emergency))

        val emergencyErr = ChatErrorState.create("Stopped", failedPrompt = "Hi", isEmergencyBlocked = true)
        assertFalse(emergencyErr.retryable)
    }

    @Test
    fun statusTextAndRelativeTime_presentClearLabels() {
        val active = AutomationControlSnapshot(paused = false, emergencyStopped = false)
        val paused = AutomationControlSnapshot(paused = true, emergencyStopped = false)
        val emergency = AutomationControlSnapshot(paused = false, emergencyStopped = true)
        val provider = ChatProviderStatus(providerId = "gemini", providerName = "Gemini", model = "gemini-helium")

        assertEquals(
            "Emergency Stop active",
            AnkitaChatPolicy.deriveStatusText(ChatGenerationPhase.STREAMING, provider, emergency, BackendHealthUiState.ONLINE)
        )
        assertEquals(
            "Searching the web...",
            AnkitaChatPolicy.deriveStatusText(ChatGenerationPhase.SEARCHING, provider, active, BackendHealthUiState.ONLINE)
        )
        assertEquals(
            "Responding · Gemini",
            AnkitaChatPolicy.deriveStatusText(ChatGenerationPhase.STREAMING, provider, active, BackendHealthUiState.ONLINE)
        )
        assertEquals(
            "Online · Gemini · Automation paused (Chat ready)",
            AnkitaChatPolicy.deriveStatusText(ChatGenerationPhase.IDLE, null, paused, BackendHealthUiState.ONLINE, "Gemini")
        )

        val baseTs = 1_000_000L
        assertEquals("Just now", AnkitaChatPolicy.formatRelativeTime(baseTs, baseTs + 30_000L))
        assertEquals("5m ago", AnkitaChatPolicy.formatRelativeTime(baseTs, baseTs + 300_000L))
        assertEquals("2h ago", AnkitaChatPolicy.formatRelativeTime(baseTs, baseTs + 7_200_000L))
        assertEquals("3d ago", AnkitaChatPolicy.formatRelativeTime(baseTs, baseTs + 259_200_000L))
        assertEquals("Earlier", AnkitaChatPolicy.formatRelativeTime(0L, 300_000L))
        assertEquals("Earlier", AnkitaChatPolicy.formatRelativeTime(500L, 100L))
    }

    @Test
    fun markdownParser_handlesHeadingsListsCodeFencesInlineStylesAndUntrustedHtml() {
        val input = """
            ## Summary
            This is **bold**, *italic*, ***both***, and `**literal**`.
            - First point
            1. Step one
            ```kotlin
            val x = 1
            ```
            <script>alert(1)</script>
        """.trimIndent()

        val blocks = AnkitaMarkdownParser.parse(input)
        assertEquals(6, blocks.size)

        val heading = blocks[0] as ChatMarkdownBlock.Heading
        assertEquals(2, heading.level)
        assertEquals(listOf(ChatInlineSpan("Summary", ChatInlineStyle.PLAIN)), heading.spans)

        val para = blocks[1] as ChatMarkdownBlock.Paragraph
        assertTrue(para.spans.any { it.style == ChatInlineStyle.BOLD && it.text == "bold" })
        assertTrue(para.spans.any { it.style == ChatInlineStyle.ITALIC && it.text == "italic" })
        assertTrue(para.spans.any { it.style == ChatInlineStyle.BOLD_ITALIC && it.text == "both" })
        assertTrue(para.spans.any { it.style == ChatInlineStyle.CODE && it.text == "**literal**" })

        val bullet = blocks[2] as ChatMarkdownBlock.BulletItem
        assertEquals("First point", bullet.spans.joinToString("") { it.text })

        val numbered = blocks[3] as ChatMarkdownBlock.NumberedItem
        assertEquals("1", numbered.number)
        assertEquals("Step one", numbered.spans.joinToString("") { it.text })

        val code = blocks[4] as ChatMarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1", code.code)

        val htmlPara = blocks[5] as ChatMarkdownBlock.Paragraph
        assertEquals("<script>alert(1)</script>", htmlPara.spans.single().text)
        assertEquals(ChatInlineStyle.PLAIN, htmlPara.spans.single().style)
    }

    @Test
    fun markdownParser_handlesStreamingUnclosedFenceAndUnclosedInlineMarkersSafely() {
        val streaming = "```python\nprint('hi')\n"
        val blocks = AnkitaMarkdownParser.parse(streaming)
        assertEquals(1, blocks.size)
        val code = blocks[0] as ChatMarkdownBlock.CodeBlock
        assertEquals("python", code.language)
        assertEquals("print('hi')\n", code.code)

        val unclosedInline = AnkitaMarkdownParser.parseInline("Hello **world and `code")
        assertEquals("Hello **world and `code", unclosedInline.joinToString("") { it.text })
        assertTrue(unclosedInline.all { it.style == ChatInlineStyle.PLAIN })
    }

    @Test
    fun errorStateCreate_returnsFriendlyFallbackForNullOrBlankAndPreservesRedactionAndTruncation() {
        val nullErr = ChatErrorState.create(rawMessage = null, failedPrompt = "  Hi  ")
        assertEquals(ChatErrorState.DEFAULT_FALLBACK_MESSAGE, nullErr.message)
        assertEquals("Hi", nullErr.failedPrompt)
        assertTrue(nullErr.retryable)

        val blankErr = ChatErrorState.create(rawMessage = "   \n\t  ")
        assertEquals(ChatErrorState.DEFAULT_FALLBACK_MESSAGE, blankErr.message)

        val customFallback = ChatErrorState.create(rawMessage = "", fallback = "Try reconnecting.")
        assertEquals("Try reconnecting.", customFallback.message)

        val secretFallback = ChatErrorState.create(
            rawMessage = null,
            fallback = "Error Bearer secretFallbackToken"
        )
        assertFalse(secretFallback.message.contains("secretFallbackToken"))
        assertTrue(secretFallback.message.contains("Bearer [redacted]"))

        val longErr = ChatErrorState.create(rawMessage = "E".repeat(400))
        assertTrue(longErr.message.length <= 100)
        assertTrue(longErr.message.isNotBlank())
    }

    @Test
    fun markdownParser_keepsNestedLanguageTaggedFencesAndFourBacktickExamplesIntact() {
        // Language-tagged fence line inside an open block must not close the outer fence.
        val taggedInside = listOf(
            "```markdown",
            "Example:",
            "```kotlin",
            "val x = 1",
            "```",
            "After"
        ).joinToString("\n")
        val taggedBlocks = AnkitaMarkdownParser.parse(taggedInside)
        assertEquals(2, taggedBlocks.size)
        val firstCode = taggedBlocks[0] as ChatMarkdownBlock.CodeBlock
        assertEquals("markdown", firstCode.language)
        assertEquals("Example:\n```kotlin\nval x = 1", firstCode.code)
        val trailing = taggedBlocks[1] as ChatMarkdownBlock.Paragraph
        assertEquals("After", trailing.spans.single().text)

        // Four-backtick outer fence safely wraps complete three-backtick inner examples.
        val fourBacktick = listOf(
            "````markdown",
            "```python",
            "print('nested')",
            "```",
            "````",
            "Done"
        ).joinToString("\n")
        val nestedBlocks = AnkitaMarkdownParser.parse(fourBacktick)
        assertEquals(2, nestedBlocks.size)
        val outerCode = nestedBlocks[0] as ChatMarkdownBlock.CodeBlock
        assertEquals("markdown", outerCode.language)
        assertEquals("```python\nprint('nested')\n```", outerCode.code)
        assertEquals("Done", (nestedBlocks[1] as ChatMarkdownBlock.Paragraph).spans.single().text)
    }

    @Test
    fun markdownParser_handlesAdversarialInlineDelimitersAndEnforcesCaps() {
        val unclosedStarInput = "*a ".repeat(6_000)
        val starSpans = AnkitaMarkdownParser.parseInline(unclosedStarInput)
        assertEquals(AnkitaMarkdownParser.MAX_INPUT_CHARS, starSpans.sumOf { it.text.length })
        assertTrue(starSpans.all { it.style == ChatInlineStyle.PLAIN })

        val mixedAdversarial = "**" + "a".repeat(2_000) + "`" + "*x ".repeat(4_000) + "y"
        val mixedSpans = AnkitaMarkdownParser.parseInline(mixedAdversarial)
        assertEquals(mixedAdversarial.length, mixedSpans.sumOf { it.text.length })
        assertTrue(mixedSpans.all { it.style == ChatInlineStyle.PLAIN })

        val validAfterUnclosedBold = AnkitaMarkdownParser.parseInline("**open *italic* end")
        assertTrue(validAfterUnclosedBold.any { it.style == ChatInlineStyle.ITALIC && it.text == "italic" })

        val manyBlocksInput = (1..250).joinToString("\n\n") { "Paragraph $it" }
        val parsedBlocks = AnkitaMarkdownParser.parse(manyBlocksInput)
        assertEquals(AnkitaMarkdownParser.MAX_BLOCKS, parsedBlocks.size)
    }
}
