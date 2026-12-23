package com.ankita.companion.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ankita.companion.AnkitaApiPolicy
import com.ankita.companion.AutomationControlSnapshot
import kotlinx.coroutines.delay

/**
 * Native Jetpack Compose AI Chat interface (Phase E1, Option C).
 *
 * Stateless view bound directly to [AnkitaChatUiState] emitted by the process-scoped
 * [AnkitaChatController] owned by [AnkitaChatControllerHolder].
 * Zero WebView, zero direct network or storage calls, zero new dependencies.
 */
@Composable
fun AnkitaChatScreen(
    state: AnkitaChatUiState,
    persistenceNotice: String?,
    controlState: AutomationControlSnapshot,
    defaultProviderName: String?,
    configuredServerHost: String?,
    isTabletWide: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendPrompt: (String, ChatResponseStyle) -> Unit,
    onStopGeneration: () -> Unit,
    onRetryLastError: () -> Unit,
    onClearError: () -> Unit,
    onResponseStyleChange: (ChatResponseStyle) -> Unit,
    onLiveWebSearchChange: (Boolean) -> Unit,
    onLowDataModeChange: (Boolean) -> Unit,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onShowHistoryOnCompactChange: (Boolean) -> Unit,
    onOpenApiSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pendingDeleteSession by remember { mutableStateOf<ChatSessionSummary?>(null) }
    var citationError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(citationError) {
        if (citationError != null) {
            delay(3_000L)
            citationError = null
        }
    }

    val openSafeCitation: (ChatCitation) -> Unit = { citation ->
        val safeUrl = AnkitaApiPolicy.sanitizeCitationUrl(citation.url)
        if (safeUrl == null) {
            citationError = "Citation URL was blocked for safety."
        } else {
            val opened = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                }
                context.startActivity(intent)
            }.isSuccess
            if (!opened) {
                citationError = "No browser app available to open this link."
            }
        }
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .background(AnkitaColors.Background)
    ) {
        if (isTabletWide) {
            ChatHistorySidebar(
                sessions = state.sessions,
                activeSessionId = state.activeSessionId,
                historyLoaded = state.historyLoaded,
                isGenerating = state.isGenerating,
                onNewChat = onNewChat,
                onSelectSession = onSelectSession,
                onRequestDeleteSession = { pendingDeleteSession = it },
                modifier = Modifier
                    .width(268.dp)
                    .fillMaxHeight()
            )
            VerticalDivider(color = AnkitaColors.BorderHairline)
        }

        if (!isTabletWide && state.showHistoryPaneOnCompact) {
            ChatHistorySidebar(
                sessions = state.sessions,
                activeSessionId = state.activeSessionId,
                historyLoaded = state.historyLoaded,
                isGenerating = state.isGenerating,
                onNewChat = {
                    onNewChat()
                    onShowHistoryOnCompactChange(false)
                },
                onSelectSession = onSelectSession,
                onRequestDeleteSession = { pendingDeleteSession = it },
                onCloseCompact = { onShowHistoryOnCompactChange(false) },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .imePadding()
            ) {
                ChatHeaderBar(
                    sessionTitle = state.activeSessionTitle,
                    state = state,
                    controlState = controlState,
                    defaultProviderName = defaultProviderName,
                    configuredServerHost = configuredServerHost,
                    isTabletWide = isTabletWide,
                    sessionCount = state.sessions.size,
                    onToggleCompactHistory = { onShowHistoryOnCompactChange(true) },
                    onNewChat = onNewChat,
                    onOpenApiSettings = onOpenApiSettings
                )
                HorizontalDivider(color = AnkitaColors.BorderHairline)

                if (state.healthState == BackendHealthUiState.NOT_CONFIGURED && !controlState.emergencyStopped) {
                    ChatBackendConfigBanner(
                        onOpenApiSettings = onOpenApiSettings,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }

                if (!persistenceNotice.isNullOrBlank()) {
                    ChatNoticeStrip(
                        text = persistenceNotice,
                        toneColor = AnkitaColors.Amber,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                citationError?.takeIf { it.isNotBlank() }?.let { safeCitationError ->
                    ChatNoticeStrip(
                        text = safeCitationError,
                        toneColor = AnkitaColors.Amber,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                // Scrollable conversation viewport (bounded inside weight(1f) — never nested inside verticalScroll)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (!state.hasActiveConversation) {
                        ChatWelcomeState(
                            controlState = controlState,
                            healthState = state.healthState,
                            onStarterClick = { starter ->
                                onSendPrompt(starter.prompt, starter.responseStyle)
                            },
                            onOpenApiSettings = onOpenApiSettings,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        ChatMessageList(
                            messages = state.messages,
                            activeSessionId = state.activeSessionId,
                            generationPhase = state.generationPhase,
                            onOpenCitation = openSafeCitation,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                state.error?.let { err ->
                    ChatErrorBanner(
                        error = err,
                        canRetry = state.canRetry(controlState),
                        onRetry = onRetryLastError,
                        onDismiss = onClearError,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                HorizontalDivider(color = AnkitaColors.BorderHairline)

                ChatComposerBar(
                    state = state,
                    controlState = controlState,
                    onDraftChange = onDraftChange,
                    onSend = onSend,
                    onStopGeneration = onStopGeneration,
                    onResponseStyleChange = onResponseStyleChange,
                    onLiveWebSearchChange = onLiveWebSearchChange,
                    onLowDataModeChange = onLowDataModeChange
                )
            }
        }
    }

    pendingDeleteSession?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSession = null },
            containerColor = AnkitaColors.Card,
            titleContentColor = AnkitaColors.TextPrimary,
            textContentColor = AnkitaColors.TextSecondary,
            title = {
                Text(
                    text = "Delete conversation?",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = "Remove \"${target.title}\" permanently from encrypted on-device chat history?",
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        pendingDeleteSession = null
                        onDeleteSession(id)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AnkitaColors.Red,
                        contentColor = AnkitaColors.TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Delete", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSession = null }) {
                    Text("Cancel", color = AnkitaColors.TextSecondary, fontSize = 12.sp)
                }
            }
        )
    }
}

@Composable
private fun ChatHeaderBar(
    sessionTitle: String,
    state: AnkitaChatUiState,
    controlState: AutomationControlSnapshot,
    defaultProviderName: String?,
    configuredServerHost: String?,
    isTabletWide: Boolean,
    sessionCount: Int,
    onToggleCompactHistory: () -> Unit,
    onNewChat: () -> Unit,
    onOpenApiSettings: () -> Unit
) {
    val statusText = remember(
        state.generationPhase,
        state.activeProvider,
        controlState,
        state.healthState,
        defaultProviderName
    ) {
        AnkitaChatPolicy.deriveStatusText(
            phase = state.generationPhase,
            activeProvider = state.activeProvider,
            controlState = controlState,
            healthState = state.healthState,
            defaultProviderName = defaultProviderName
        )
    }

    val statusDotColor = when {
        controlState.emergencyStopped -> AnkitaColors.Red
        state.generationPhase.isBusy -> AnkitaColors.Cyan
        state.healthState == BackendHealthUiState.ONLINE -> AnkitaColors.Green
        state.healthState == BackendHealthUiState.CHECKING -> AnkitaColors.Amber
        state.healthState == BackendHealthUiState.OFFLINE -> AnkitaColors.DangerText
        else -> AnkitaColors.Amber
    }

    val orbState = when {
        controlState.emergencyStopped -> AnkitaOrbState.STOPPED
        state.isGenerating -> AnkitaOrbState.ACTIVE
        controlState.paused -> AnkitaOrbState.PAUSED
        else -> AnkitaOrbState.IDLE
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AnkitaColors.Card)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!isTabletWide) {
            IconButton(
                onClick = onToggleCompactHistory,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "Chat history ($sessionCount)",
                    tint = AnkitaColors.TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        AnkitaOrb(size = 32.dp, state = orbState)

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = sessionTitle.ifBlank { AnkitaChatPolicy.DEFAULT_SESSION_TITLE },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = AnkitaColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Text(
                    text = statusText,
                    fontSize = 11.sp,
                    color = AnkitaColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!configuredServerHost.isNullOrBlank() && state.healthState != BackendHealthUiState.ONLINE) {
                Text(
                    text = configuredServerHost,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AnkitaColors.TextSecondary.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (state.healthState == BackendHealthUiState.NOT_CONFIGURED || state.healthState == BackendHealthUiState.OFFLINE) {
            IconButton(
                onClick = onOpenApiSettings,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "API Settings",
                    tint = AnkitaColors.Cyan,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        IconButton(
            onClick = onNewChat,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = "New chat",
                tint = AnkitaColors.Cyan,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun ChatHistorySidebar(
    sessions: List<ChatSessionSummary>,
    activeSessionId: String?,
    historyLoaded: Boolean,
    isGenerating: Boolean,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRequestDeleteSession: (ChatSessionSummary) -> Unit,
    onCloseCompact: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val nowMs = remember(sessions) { System.currentTimeMillis() }

    Column(
        modifier = modifier
            .background(AnkitaColors.Card)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = AnkitaColors.Green,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Encrypted History",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AnkitaColors.TextPrimary
                )
            }
            if (onCloseCompact != null) {
                IconButton(
                    onClick = onCloseCompact,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close history",
                        tint = AnkitaColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Button(
            onClick = onNewChat,
            colors = ButtonDefaults.buttonColors(
                containerColor = AnkitaColors.Cyan,
                contentColor = AnkitaColors.Background
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("New Chat", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        HorizontalDivider(color = AnkitaColors.BorderHairline)

        if (!historyLoaded) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        color = AnkitaColors.Cyan,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Loading encrypted chats...",
                        fontSize = 12.sp,
                        color = AnkitaColors.TextSecondary
                    )
                }
            }
        } else if (sessions.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No saved conversations yet.\nStart a new chat to save it securely on this device.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = AnkitaColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    val selected = session.id == activeSessionId
                    Surface(
                        color = if (selected) AnkitaColors.SurfaceSubtle else AnkitaColors.Background,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) AnkitaColors.Cyan.copy(alpha = 0.65f) else AnkitaColors.BorderHairline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isGenerating || !selected) {
                                onSelectSession(session.id)
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.title,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) AnkitaColors.CyanGlow else AnkitaColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (session.previewText.isNotBlank()) {
                                    Text(
                                        text = session.previewText,
                                        fontSize = 11.sp,
                                        color = AnkitaColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${session.messageCount} msgs · ${AnkitaChatPolicy.formatRelativeTime(session.updatedAtMs, nowMs)}",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AnkitaColors.TextSecondary.copy(alpha = 0.78f),
                                    maxLines = 1
                                )
                            }
                            IconButton(
                                onClick = { onRequestDeleteSession(session) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete ${session.title}",
                                    tint = AnkitaColors.TextSecondary.copy(alpha = 0.75f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatWelcomeState(
    controlState: AutomationControlSnapshot,
    healthState: BackendHealthUiState,
    onStarterClick: (ChatStarterPrompt) -> Unit,
    onOpenApiSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val orbState = when {
        controlState.emergencyStopped -> AnkitaOrbState.STOPPED
        controlState.paused -> AnkitaOrbState.PAUSED
        healthState == BackendHealthUiState.ONLINE -> AnkitaOrbState.ACTIVE
        else -> AnkitaOrbState.IDLE
    }
    val starters = AnkitaChatPolicy.defaultStarterPrompts
    val canLaunch = AnkitaLayoutPolicy.canUseAiChat(controlState) &&
        healthState != BackendHealthUiState.NOT_CONFIGURED

    Column(
        modifier = modifier
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        AnkitaOrb(size = 64.dp, state = orbState)
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Ask ANKITA anything",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = AnkitaColors.TextPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = when {
                controlState.emergencyStopped ->
                    "Emergency Stop is active. Tap Resume from Stop above to continue chatting."
                healthState == BackendHealthUiState.NOT_CONFIGURED ->
                    "Connect your HTTPS ANKITA backend in Control → API Settings to start streaming replies."
                else ->
                    "Your conversations are encrypted on-device with Android Keystore AES-256-GCM."
            },
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = AnkitaColors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp)
        )

        if (healthState == BackendHealthUiState.NOT_CONFIGURED && !controlState.emergencyStopped) {
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = onOpenApiSettings,
                border = BorderStroke(1.dp, AnkitaColors.Cyan.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = AnkitaColors.Cyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Configure HTTPS Server",
                    color = AnkitaColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Column(
            modifier = Modifier.widthIn(max = 520.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            starters.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { starter ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = AnkitaColors.Card),
                            border = BorderStroke(
                                1.dp,
                                if (canLaunch) AnkitaColors.BorderHairline else AnkitaColors.BorderHairline.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = canLaunch) { onStarterClick(starter) }
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = starter.label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (canLaunch) AnkitaColors.CyanGlow else AnkitaColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = starter.prompt,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = AnkitaColors.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMessageList(
    messages: List<ChatUiMessage>,
    activeSessionId: String?,
    generationPhase: ChatGenerationPhase,
    onOpenCitation: (ChatCitation) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val lastMessage = messages.lastOrNull()
    val lastLength = lastMessage?.text?.length ?: 0

    // Always jump to bottom on session switch or when a brand-new message starts while near bottom.
    LaunchedEffect(activeSessionId) {
        if (messages.isNotEmpty()) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    LaunchedEffect(messages.size, lastLength) {
        if (messages.isEmpty()) return@LaunchedEffect
        val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        val isNearBottom = lastVisibleIndex < 0 || lastVisibleIndex >= messages.lastIndex - 2
        if (isNearBottom) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
    ) {
        items(messages, key = { it.id }) { message ->
            ChatMessageBubble(
                message = message,
                generationPhase = generationPhase,
                onOpenCitation = onOpenCitation
            )
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatUiMessage,
    generationPhase: ChatGenerationPhase,
    onOpenCitation: (ChatCitation) -> Unit
) {
    val isUser = message.role == ChatMessageRole.USER
    val clipboardManager = LocalClipboardManager.current
    var copiedMessage by remember(message.id) { mutableStateOf(false) }

    LaunchedEffect(copiedMessage) {
        if (copiedMessage) {
            delay(1_500L)
            copiedMessage = false
        }
    }

    val containerColor = when {
        isUser -> AnkitaColors.TealDeep
        message.isError -> AnkitaColors.Red.copy(alpha = 0.12f)
        else -> AnkitaColors.Card
    }
    val borderColor = when {
        isUser -> AnkitaColors.Cyan.copy(alpha = 0.45f)
        message.isError -> AnkitaColors.Red.copy(alpha = 0.55f)
        else -> AnkitaColors.BorderHairline
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = if (isUser) 480.dp else 640.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isUser) {
                    Text(
                        text = message.text,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AnkitaColors.TextPrimary
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "ANKITA",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = if (message.isError) AnkitaColors.DangerText else AnkitaColors.Cyan
                            )
                            message.providerBadgeLabel()?.let { badge ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(AnkitaColors.SurfaceSubtle)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = badge,
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = AnkitaColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (message.source == ChatMessageSource.VOICE) {
                                Text(
                                    text = "VOICE",
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AnkitaColors.Purple
                                )
                            }
                        }
                        if (!message.isStreaming && message.text.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(message.text))
                                    copiedMessage = true
                                },
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(
                                    imageVector = if (copiedMessage) Icons.Default.Check else Icons.Default.ContentCopy,
                                    contentDescription = "Copy response",
                                    tint = if (copiedMessage) AnkitaColors.Green else AnkitaColors.TextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    if (message.text.isBlank() && message.isStreaming) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                color = AnkitaColors.Cyan,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = when (generationPhase) {
                                    ChatGenerationPhase.SEARCHING -> "Searching the web..."
                                    else -> "Thinking..."
                                },
                                fontSize = 12.sp,
                                color = AnkitaColors.TextSecondary
                            )
                        }
                    } else {
                        MarkdownMessageContent(rawText = message.text)
                        if (message.isStreaming) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(AnkitaColors.Cyan)
                                )
                                Text(
                                    text = "Streaming...",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AnkitaColors.Cyan.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }

                    if (message.citations.isNotEmpty()) {
                        HorizontalDivider(color = AnkitaColors.BorderHairline)
                        Text(
                            text = "Sources (${message.citations.size})",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            color = AnkitaColors.TextSecondary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            message.citations.forEach { citation ->
                                Surface(
                                    color = AnkitaColors.SurfaceSubtle,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, AnkitaColors.BorderHairline),
                                    modifier = Modifier.clickable { onOpenCitation(citation) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.OpenInNew,
                                            contentDescription = null,
                                            tint = AnkitaColors.Cyan,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Text(
                                            text = citation.title,
                                            fontSize = 11.sp,
                                            color = AnkitaColors.CyanGlow,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textDecoration = TextDecoration.None,
                                            modifier = Modifier.widthIn(max = 200.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownMessageContent(rawText: String) {
    val blocks = remember(rawText) { AnkitaMarkdownParser.parse(rawText) }
    val clipboardManager = LocalClipboardManager.current

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is ChatMarkdownBlock.Heading -> {
                    val fontSize = when (block.level) {
                        1 -> 16.sp
                        2 -> 15.sp
                        else -> 14.sp
                    }
                    Text(
                        text = buildInlineAnnotatedString(block.spans),
                        fontSize = fontSize,
                        lineHeight = fontSize * 1.35f,
                        fontWeight = FontWeight.Bold,
                        color = AnkitaColors.TextPrimary
                    )
                }
                is ChatMarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineAnnotatedString(block.spans),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AnkitaColors.TextPrimary
                    )
                }
                is ChatMarkdownBlock.BulletItem -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = block.marker,
                            fontSize = 13.sp,
                            color = AnkitaColors.Cyan,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = buildInlineAnnotatedString(block.spans),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = AnkitaColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is ChatMarkdownBlock.NumberedItem -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${block.number}.",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AnkitaColors.Cyan,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                        Text(
                            text = buildInlineAnnotatedString(block.spans),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = AnkitaColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is ChatMarkdownBlock.CodeBlock -> {
                    var copiedCode by remember(block.code) { mutableStateOf(false) }
                    LaunchedEffect(copiedCode) {
                        if (copiedCode) {
                            delay(1_500L)
                            copiedCode = false
                        }
                    }
                    Surface(
                        color = AnkitaColors.Background,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AnkitaColors.BorderHairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(AnkitaColors.SurfaceSubtle)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" },
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AnkitaColors.TextSecondary
                                )
                                IconButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(block.code))
                                        copiedCode = true
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        imageVector = if (copiedCode) Icons.Default.Check else Icons.Default.ContentCopy,
                                        contentDescription = "Copy code",
                                        tint = if (copiedCode) AnkitaColors.Green else AnkitaColors.TextSecondary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                fontFamily = FontFamily.Monospace,
                                color = AnkitaColors.CyanGlow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildInlineAnnotatedString(spans: List<ChatInlineSpan>): AnnotatedString =
    buildAnnotatedString {
        for (span in spans) {
            when (span.style) {
                ChatInlineStyle.PLAIN -> append(span.text)
                ChatInlineStyle.BOLD -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(span.text)
                }
                ChatInlineStyle.ITALIC -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(span.text)
                }
                ChatInlineStyle.BOLD_ITALIC -> withStyle(
                    SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                ) {
                    append(span.text)
                }
                ChatInlineStyle.CODE -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = AnkitaColors.CyanGlow,
                        background = AnkitaColors.SurfaceSubtle
                    )
                ) {
                    append(span.text)
                }
            }
        }
    }

@Composable
private fun ChatBackendConfigBanner(
    onOpenApiSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = AnkitaColors.Card,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, AnkitaColors.Amber.copy(alpha = 0.65f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WifiOff,
                contentDescription = null,
                tint = AnkitaColors.Amber,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "HTTPS backend not configured. Add your server URL to start chatting.",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = AnkitaColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onOpenApiSettings,
                border = BorderStroke(1.dp, AnkitaColors.Cyan.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("Setup", color = AnkitaColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ChatNoticeStrip(
    text: String,
    toneColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = toneColor.copy(alpha = 0.12f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, toneColor.copy(alpha = 0.5f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = toneColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun ChatErrorBanner(
    error: ChatErrorState,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (error.isEmergencyBlocked) AnkitaColors.Red else AnkitaColors.DangerText
    Surface(
        color = AnkitaColors.Red.copy(alpha = 0.12f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = error.message,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = AnkitaColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            if (canRetry) {
                OutlinedButton(
                    onClick = onRetry,
                    border = BorderStroke(1.dp, AnkitaColors.Cyan.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = AnkitaColors.Cyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Retry", color = AnkitaColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (!error.isEmergencyBlocked) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss error",
                        tint = AnkitaColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    state: AnkitaChatUiState,
    controlState: AutomationControlSnapshot,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStopGeneration: () -> Unit,
    onResponseStyleChange: (ChatResponseStyle) -> Unit,
    onLiveWebSearchChange: (Boolean) -> Unit,
    onLowDataModeChange: (Boolean) -> Unit
) {
    val eligibility = remember(
        state.composer.draftText,
        controlState,
        state.healthState,
        state.isGenerating
    ) {
        AnkitaChatPolicy.evaluateSendEligibility(
            draftText = state.composer.draftText,
            controlState = controlState,
            healthState = state.healthState,
            isGenerating = state.isGenerating,
            hasConfiguredBaseUrl = state.healthState != BackendHealthUiState.NOT_CONFIGURED
        )
    }

    val draftLength = state.composer.draftText.length
    val overLimit = draftLength > AnkitaChatPolicy.MAX_DRAFT_CHARS

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AnkitaColors.Card)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Response style presets + Web Search & Low Data toggles
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChatResponseStyle.entries.forEach { style ->
                val selected = state.composer.responseStyle == style
                ComposerToggleChip(
                    label = style.label,
                    selected = selected,
                    activeColor = AnkitaColors.Cyan,
                    onClick = { onResponseStyleChange(style) }
                )
            }
            Spacer(Modifier.width(4.dp))
            ComposerToggleChip(
                label = "Web",
                selected = state.composer.liveWebSearch,
                activeColor = AnkitaColors.Green,
                icon = Icons.Default.Public,
                onClick = { onLiveWebSearchChange(!state.composer.liveWebSearch) }
            )
            ComposerToggleChip(
                label = "Low Data",
                selected = state.composer.lowDataMode,
                activeColor = AnkitaColors.Purple,
                onClick = { onLowDataModeChange(!state.composer.lowDataMode) }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.composer.draftText,
                onValueChange = onDraftChange,
                enabled = AnkitaLayoutPolicy.canUseAiChat(controlState),
                placeholder = {
                    Text(
                        text = if (controlState.emergencyStopped) {
                            "Blocked by Emergency Stop"
                        } else {
                            "Message ANKITA..."
                        },
                        fontSize = 13.sp,
                        color = AnkitaColors.TextSecondary.copy(alpha = 0.7f)
                    )
                },
                maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = if (overLimit) AnkitaColors.Red else AnkitaColors.Cyan,
                    unfocusedBorderColor = if (overLimit) AnkitaColors.Red else AnkitaColors.BorderHairline,
                    disabledBorderColor = AnkitaColors.BorderHairline.copy(alpha = 0.5f),
                    focusedTextColor = AnkitaColors.TextPrimary,
                    unfocusedTextColor = AnkitaColors.TextPrimary,
                    disabledTextColor = AnkitaColors.TextSecondary,
                    focusedContainerColor = AnkitaColors.Background,
                    unfocusedContainerColor = AnkitaColors.Background,
                    cursorColor = AnkitaColors.Cyan
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            )

            if (state.isGenerating) {
                Button(
                    onClick = onStopGeneration,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AnkitaColors.Red,
                        contentColor = AnkitaColors.TextPrimary
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop generation",
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Button(
                    onClick = onSend,
                    enabled = eligibility.allowed,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AnkitaColors.Cyan,
                        contentColor = AnkitaColors.Background,
                        disabledContainerColor = AnkitaColors.SurfaceSubtle,
                        disabledContentColor = AnkitaColors.TextSecondary.copy(alpha = 0.55f)
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send message",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (draftLength >= AnkitaChatPolicy.MAX_DRAFT_CHARS - 500) {
            Text(
                text = "$draftLength / ${AnkitaChatPolicy.MAX_DRAFT_CHARS} chars",
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = if (overLimit) AnkitaColors.DangerText else AnkitaColors.Amber,
                modifier = Modifier.align(Alignment.End)
            )
        }
    }
}

@Composable
private fun ComposerToggleChip(
    label: String,
    selected: Boolean,
    activeColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) activeColor.copy(alpha = 0.16f) else AnkitaColors.Background,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            1.dp,
            if (selected) activeColor.copy(alpha = 0.7f) else AnkitaColors.BorderHairline
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) activeColor else AnkitaColors.TextSecondary,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) activeColor else AnkitaColors.TextSecondary,
                maxLines = 1
            )
        }
    }
}
