package com.ankita.companion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sin

/**
 * Gemini Live-style draggable floating ANKITA AI orb + expandable control panel.
 *
 * Compliant Android Overlay guarantees:
 * - Requires explicit user grant of SYSTEM_ALERT_WINDOW (checked before every addView).
 * - Never blocks critical controls — small circular orb snaps smoothly to nearest edge.
 * - Handles dark/light theme and orientation/split-screen resizes cleanly.
 * - Every button dispatches directly to the persistent foreground [WakeWordService].
 * - Releases all views, animators, and callbacks cleanly on [hide].
 */
class FloatingVoiceOverlayController(
    context: Context,
    private val onToggleMute: () -> Unit,
    private val onTogglePause: () -> Unit,
    private val onStopSpeech: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onEndConversation: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: AnkitaOrbView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private var statusBadgeView: TextView? = null
    private var providerView: TextView? = null
    private var transcriptView: TextView? = null
    private var waveformView: MiniWaveformView? = null
    private var muteButton: TextView? = null
    private var pauseButton: TextView? = null
    private var stopButton: TextView? = null

    private var snapAnimator: ValueAnimator? = null
    private var isShowing = false
    private var isExpanded = false
    private var currentSnapshot = LiveVoiceSnapshot()
    private var componentCallbacksRegistered = false

    private val configCallback = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            mainHandler.post {
                if (!isShowing) return@post
                snapBubbleIntoBounds(animated = false)
                if (isExpanded) positionPanelNearBubble()
                applyThemeColors()
            }
        }

        override fun onLowMemory() {}
    }

    fun canDrawOverlay(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(appContext) else true

    fun isVisible(): Boolean = isShowing

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (!canDrawOverlay()) {
                LiveVoiceStateStore.update { it.copy(overlayVisible = false, overlayExpanded = false) }
                return@post
            }
            if (isShowing) {
                render(currentSnapshot)
                return@post
            }

            val (screenW, screenH) = screenDimensionsPx()
            val bubbleSize = dp(60)
            val margin = dp(12)
            val topSafe = dp(72)
            val bottomSafe = dp(110)

            val orb = AnkitaOrbView(appContext)
            val params = WindowManager.LayoutParams(
                bubbleSize,
                bubbleSize,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (screenW - bubbleSize - margin).coerceAtLeast(margin)
                y = (screenH / 2 - bubbleSize / 2).coerceIn(topSafe, (screenH - bubbleSize - bottomSafe).coerceAtLeast(topSafe))
            }

            var initialX = 0
            var initialY = 0
            var touchStartX = 0f
            var touchStartY = 0f
            var dragging = false
            val touchSlop = dp(10)

            orb.setOnTouchListener { _, event ->
                val p = bubbleParams ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        snapAnimator?.cancel()
                        initialX = p.x
                        initialY = p.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            dragging = true
                        }
                        if (dragging) {
                            val (sw, sh) = screenDimensionsPx()
                            p.x = (initialX + dx).coerceIn(0, (sw - p.width).coerceAtLeast(0))
                            p.y = (initialY + dy).coerceIn(dp(24), (sh - p.height - dp(24)).coerceAtLeast(dp(24)))
                            safeUpdateLayout(orb, p)
                            if (isExpanded) positionPanelNearBubble()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            snapBubbleIntoBounds(animated = true)
                        } else {
                            toggleExpanded()
                        }
                        true
                    }
                    else -> false
                }
            }

            try {
                windowManager.addView(orb, params)
                bubbleView = orb
                bubbleParams = params
                isShowing = true
                isExpanded = false
                if (!componentCallbacksRegistered) {
                    appContext.registerComponentCallbacks(configCallback)
                    componentCallbacksRegistered = true
                }
                orb.startAnimationLoop()
                orb.setVisualState(currentSnapshot.state, currentSnapshot.audioLevel)
                LiveVoiceStateStore.update { it.copy(overlayVisible = true, overlayExpanded = false) }
            } catch (_: Exception) {
                bubbleView = null
                bubbleParams = null
                isShowing = false
                LiveVoiceStateStore.update { it.copy(overlayVisible = false, overlayExpanded = false) }
            }
        }
    }

    fun toggleExpanded() {
        mainHandler.post {
            if (!isShowing) return@post
            if (isExpanded) collapsePanel() else expandPanel()
        }
    }

    fun expandPanel() {
        mainHandler.post {
            if (!isShowing || isExpanded || !canDrawOverlay()) return@post
            val panel = buildControlPanel()
            val widthPx = dp(268).coerceAtMost((screenDimensionsPx().first - dp(24)).coerceAtLeast(dp(220)))
            val params = WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            try {
                panelView = panel
                panelParams = params
                windowManager.addView(panel, params)
                isExpanded = true
                positionPanelNearBubble()
                applyThemeColors()
                render(currentSnapshot)
                waveformView?.startAnimationLoop()
                LiveVoiceStateStore.update { it.copy(overlayExpanded = true) }
            } catch (_: Exception) {
                panelView = null
                panelParams = null
                isExpanded = false
            }
        }
    }

    fun collapsePanel() {
        mainHandler.post {
            waveformView?.stopAnimationLoop()
            panelView?.let { safeRemoveView(it) }
            panelView = null
            panelParams = null
            statusBadgeView = null
            providerView = null
            transcriptView = null
            waveformView = null
            muteButton = null
            pauseButton = null
            stopButton = null
            isExpanded = false
            LiveVoiceStateStore.update { it.copy(overlayExpanded = false) }
        }
    }

    fun render(snapshot: LiveVoiceSnapshot) {
        currentSnapshot = snapshot
        mainHandler.post {
            bubbleView?.setVisualState(snapshot.state, snapshot.audioLevel)
            waveformView?.setVisualState(snapshot.state, snapshot.audioLevel)
            statusBadgeView?.text = when (snapshot.state) {
                LiveVoiceState.LISTENING -> "● Listening..."
                LiveVoiceState.THINKING -> "◐ Thinking..."
                LiveVoiceState.SPEAKING -> "◈ Speaking..."
                LiveVoiceState.CONNECTING -> "○ Connecting..."
                LiveVoiceState.RECONNECTING -> "↻ Reconnecting..."
                LiveVoiceState.MUTED -> "⊘ Mic Muted"
                LiveVoiceState.PAUSED -> "❚❚ Paused"
                LiveVoiceState.INTERRUPTED -> "■ Interrupted"
                LiveVoiceState.ERROR -> "⚠ ${snapshot.errorMessage ?: "Voice error"}"
                LiveVoiceState.ENDED -> "Ended"
                LiveVoiceState.IDLE -> "Ready"
            }
            providerView?.text = if (snapshot.activeProvider.isNotBlank()) {
                "AI: ${snapshot.activeProvider}"
            } else {
                "ANKITA Live · Zero-Cost"
            }
            transcriptView?.text = when {
                snapshot.state == LiveVoiceState.ERROR && !snapshot.errorMessage.isNullOrBlank() -> snapshot.errorMessage
                snapshot.state == LiveVoiceState.SPEAKING && snapshot.lastAssistantText.isNotBlank() -> snapshot.lastAssistantText
                snapshot.lastUserText.isNotBlank() -> "You: ${snapshot.lastUserText}"
                else -> snapshot.statusDetail
            }
            muteButton?.text = if (snapshot.muted) "Unmute" else "Mute"
            pauseButton?.text = if (snapshot.paused) "Resume" else "Pause"
            stopButton?.alpha = if (snapshot.state == LiveVoiceState.SPEAKING || snapshot.state == LiveVoiceState.THINKING) 1f else 0.55f
        }
    }

    fun hide() {
        mainHandler.post {
            snapAnimator?.cancel()
            snapAnimator = null
            collapsePanel()
            bubbleView?.stopAnimationLoop()
            bubbleView?.let { safeRemoveView(it) }
            bubbleView = null
            bubbleParams = null
            isShowing = false
            if (componentCallbacksRegistered) {
                try {
                    appContext.unregisterComponentCallbacks(configCallback)
                } catch (_: Exception) {
                }
                componentCallbacksRegistered = false
            }
            LiveVoiceStateStore.update { it.copy(overlayVisible = false, overlayExpanded = false) }
        }
    }

    private fun buildControlPanel(): LinearLayout {
        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(10).toFloat()
        }

        // Top row: Brand + Status + Close panel
        val header = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val statusTxt = TextView(appContext).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            text = "ANKITA AI"
        }.also { statusBadgeView = it }
        val provTxt = TextView(appContext).apply {
            textSize = 10f
            text = "ANKITA Live · Zero-Cost"
        }.also { providerView = it }
        titleCol.addView(statusTxt)
        titleCol.addView(provTxt)

        val closeBtn = TextView(appContext).apply {
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { collapsePanel() }
        }
        header.addView(titleCol)
        header.addView(closeBtn)
        root.addView(header)

        // Live animated waveform bar
        val wave = MiniWaveformView(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(30)
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(6)
            }
        }.also { waveformView = it }
        root.addView(wave)

        // Latest heard / spoken text preview
        val preview = TextView(appContext).apply {
            textSize = 11f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }.also { transcriptView = it }
        root.addView(preview)

        // Action row 1: Mute/Unmute | Pause/Resume | Stop
        val row1 = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val btnMute = makePillButton("Mute") { onToggleMute() }.also { muteButton = it }
        val btnPause = makePillButton("Pause") { onTogglePause() }.also { pauseButton = it }
        val btnStop = makePillButton("Stop") { onStopSpeech() }.also { stopButton = it }
        row1.addView(btnMute, weightedParams(endMarginDp = 4))
        row1.addView(btnPause, weightedParams(startMarginDp = 2, endMarginDp = 2))
        row1.addView(btnStop, weightedParams(startMarginDp = 4))
        root.addView(row1)

        // Action row 2: Open App | End Conversation
        val row2 = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnOpen = makePillButton("Open ANKITA") {
            collapsePanel()
            onOpenApp()
        }
        val btnEnd = makePillButton("End", isDanger = true) {
            onEndConversation()
        }
        row2.addView(btnOpen, weightedParams(weight = 1.3f, endMarginDp = 4))
        row2.addView(btnEnd, weightedParams(weight = 1f, startMarginDp = 4))
        root.addView(row2)

        return root
    }

    private fun makePillButton(label: String, isDanger: Boolean = false, onClick: () -> Unit): TextView {
        val dark = isDarkTheme()
        val bgColor = when {
            isDanger -> Color.argb(46, 239, 68, 68)
            dark -> Color.parseColor("#182235")
            else -> Color.parseColor("#E9EEF5")
        }
        val strokeColor = when {
            isDanger -> Color.argb(170, 239, 68, 68)
            dark -> Color.parseColor("#2A3B59")
            else -> Color.parseColor("#CBD5E1")
        }
        val textColor = when {
            isDanger -> Color.parseColor("#F87171")
            dark -> Color.parseColor("#EDF2FA")
            else -> Color.parseColor("#141923")
        }
        return TextView(appContext).apply {
            text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(bgColor)
                setStroke(dp(1), strokeColor)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyThemeColors() {
        val dark = isDarkTheme()
        val panel = panelView ?: return
        panel.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (dark) Color.argb(242, 11, 16, 27) else Color.argb(246, 250, 251, 253))
            setStroke(dp(1), if (dark) Color.argb(140, 34, 211, 238) else Color.argb(120, 15, 92, 110))
        }
        statusBadgeView?.setTextColor(if (dark) Color.parseColor("#22D3EE") else Color.parseColor("#0F5C6E"))
        providerView?.setTextColor(if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#525C6E"))
        transcriptView?.setTextColor(if (dark) Color.parseColor("#EDF2FA") else Color.parseColor("#141923"))
    }

    private fun snapBubbleIntoBounds(animated: Boolean) {
        val view = bubbleView ?: return
        val p = bubbleParams ?: return
        val (sw, sh) = screenDimensionsPx()
        val (targetX, targetY) = LiveVoiceStateStore.snapBubblePosition(
            currentX = p.x,
            currentY = p.y,
            bubbleSizePx = p.width,
            screenWidthPx = sw,
            screenHeightPx = sh,
            marginPx = dp(12),
            topSafePx = dp(64),
            bottomSafePx = dp(104)
        )
        if (!animated) {
            p.x = targetX
            p.y = targetY
            safeUpdateLayout(view, p)
            return
        }
        snapAnimator?.cancel()
        val startX = p.x
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                p.x = anim.animatedValue as Int
                p.y = targetY
                safeUpdateLayout(view, p)
                if (isExpanded) positionPanelNearBubble()
            }
            start()
        }
    }

    private fun positionPanelNearBubble() {
        val panel = panelView ?: return
        val pp = panelParams ?: return
        val bp = bubbleParams ?: return
        val (sw, sh) = screenDimensionsPx()
        val margin = dp(12)
        pp.x = if (bp.x < sw / 2) {
            (bp.x).coerceIn(margin, (sw - pp.width - margin).coerceAtLeast(margin))
        } else {
            (bp.x + bp.width - pp.width).coerceIn(margin, (sw - pp.width - margin).coerceAtLeast(margin))
        }
        val preferBelow = bp.y < sh / 2
        val rawY = if (preferBelow) bp.y + bp.height + dp(10) else bp.y - dp(210)
        pp.y = rawY.coerceIn(dp(48), (sh - dp(220)).coerceAtLeast(dp(48)))
        safeUpdateLayout(panel, pp)
    }

    private fun weightedParams(weight: Float = 1f, startMarginDp: Int = 0, endMarginDp: Int = 0) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
            marginStart = dp(startMarginDp)
            marginEnd = dp(endMarginDp)
        }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun screenDimensionsPx(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = appContext.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun isDarkTheme(): Boolean =
        (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        } catch (_: Exception) {
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.removeView(view)
            }
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics
        ).toInt()
}

/**
 * Custom animated glowing ANKITA orb icon rendered smoothly at low CPU overhead.
 */
private class AnkitaOrbView(context: Context) : View(context) {
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private var state: LiveVoiceState = LiveVoiceState.IDLE
    private var audioLevel: Float = 0f
    private var phase: Float = 0f
    private var animator: ValueAnimator? = null

    fun setVisualState(nextState: LiveVoiceState, level: Float) {
        state = nextState
        audioLevel = level.coerceIn(0f, 1f)
        invalidate()
    }

    fun startAnimationLoop() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 2000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimationLoop() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseR = (minOf(width, height) / 2f) * 0.72f
        val wave = (sin(phase.toDouble()).toFloat() + 1f) / 2f

        val (glowColor, c1, c2) = when (state) {
            LiveVoiceState.LISTENING -> Triple(Color.argb(120, 34, 211, 238), Color.parseColor("#22D3EE"), Color.parseColor("#0EA5E9"))
            LiveVoiceState.SPEAKING -> Triple(Color.argb(145, 168, 85, 247), Color.parseColor("#22D3EE"), Color.parseColor("#A855F7"))
            LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING ->
                Triple(Color.argb(120, 245, 158, 11), Color.parseColor("#F59E0B"), Color.parseColor("#A855F7"))
            LiveVoiceState.MUTED -> Triple(Color.argb(75, 100, 116, 139), Color.parseColor("#475569"), Color.parseColor("#334155"))
            LiveVoiceState.PAUSED -> Triple(Color.argb(80, 148, 163, 184), Color.parseColor("#64748B"), Color.parseColor("#1E293B"))
            LiveVoiceState.ERROR -> Triple(Color.argb(130, 239, 68, 68), Color.parseColor("#EF4444"), Color.parseColor("#991B1B"))
            else -> Triple(Color.argb(90, 34, 211, 238), Color.parseColor("#0F5C6E"), Color.parseColor("#6D28D9"))
        }

        val pulseBoost = when (state) {
            LiveVoiceState.LISTENING -> (wave * 0.14f + audioLevel * 0.18f)
            LiveVoiceState.SPEAKING -> (wave * 0.20f)
            LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING -> (wave * 0.12f)
            else -> (wave * 0.05f)
        }
        val glowR = (baseR * (1.28f + pulseBoost)).coerceAtMost(minOf(width, height) / 2f)

        ringPaint.shader = RadialGradient(
            cx, cy, glowR,
            intArrayOf(glowColor, Color.TRANSPARENT),
            floatArrayOf(0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowR, ringPaint)

        val coreR = baseR * (0.94f + pulseBoost * 0.25f)
        corePaint.shader = LinearGradient(
            cx - coreR, cy - coreR, cx + coreR, cy + coreR,
            c1, c2, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR, corePaint)

        labelPaint.textSize = coreR * 0.85f
        val textY = cy - (labelPaint.descent() + labelPaint.ascent()) / 2f
        val glyph = when (state) {
            LiveVoiceState.MUTED -> "⊘"
            LiveVoiceState.PAUSED -> "❚❚"
            else -> "A"
        }
        canvas.drawText(glyph, cx, textY, labelPaint)
    }
}

/**
 * Compact animated waveform indicator inside the expanded floating panel.
 */
private class MiniWaveformView(context: Context) : View(context) {
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var state: LiveVoiceState = LiveVoiceState.IDLE
    private var audioLevel: Float = 0f
    private var phase: Float = 0f
    private var animator: ValueAnimator? = null

    fun setVisualState(nextState: LiveVoiceState, level: Float) {
        state = nextState
        audioLevel = level.coerceIn(0f, 1f)
    }

    fun startAnimationLoop() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimationLoop() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bars = 15
        val gap = width / (bars + 1f)
        val barW = (gap * 0.42f).coerceAtLeast(4f)
        val midY = height / 2f

        barPaint.color = when (state) {
            LiveVoiceState.SPEAKING -> Color.parseColor("#A855F7")
            LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING -> Color.parseColor("#F59E0B")
            LiveVoiceState.MUTED, LiveVoiceState.PAUSED -> Color.parseColor("#64748B")
            LiveVoiceState.ERROR -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#22D3EE")
        }

        for (i in 0 until bars) {
            val x = gap * (i + 1)
            val centerFactor = 1f - abs(i - bars / 2f) / (bars / 2f)
            val amp = when (state) {
                LiveVoiceState.LISTENING -> 0.2f + audioLevel * 0.7f + (sin(phase + i * 0.65).toFloat() * 0.15f + 0.15f)
                LiveVoiceState.SPEAKING -> 0.3f + (sin(phase * 1.4 + i * 0.75).toFloat() * 0.35f + 0.35f)
                LiveVoiceState.THINKING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING ->
                    0.2f + (sin(phase + i * 0.9).toFloat() * 0.2f + 0.2f)
                else -> 0.14f
            }
            val halfH = (height * 0.44f * amp * (0.45f + centerFactor * 0.55f)).coerceAtLeast(3f)
            canvas.drawRoundRect(x - barW / 2f, midY - halfH, x + barW / 2f, midY + halfH, barW / 2f, barW / 2f, barPaint)
        }
    }
}
