package com.ankita.studentaiassistant;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Draggable floating ANKITA AI orb + expandable control panel.
 *
 * Compliant Android Overlay guarantees:
 * - Requires explicit user grant of SYSTEM_ALERT_WINDOW (checked before every addView).
 * - Small circular orb snaps smoothly to the nearest edge.
 * - Handles dark/light theme and orientation/split-screen resizes cleanly.
 * - Releases all views, animators, and callbacks cleanly on hide().
 */
public final class FloatingVoiceOverlayController {

    public enum OverlayState {
        IDLE,
        LISTENING,
        THINKING,
        SPEAKING,
        MUTED,
        PAUSED,
        ERROR
    }

    public static final class Snapshot {
        public final OverlayState state;
        public final String statusDetail;
        public final boolean muted;
        public final boolean paused;
        public final float audioLevel;
        public final boolean overlayVisible;
        public final boolean overlayExpanded;

        public Snapshot(
            OverlayState state,
            String statusDetail,
            boolean muted,
            boolean paused,
            float audioLevel,
            boolean overlayVisible,
            boolean overlayExpanded
        ) {
            this.state = state;
            this.statusDetail = statusDetail;
            this.muted = muted;
            this.paused = paused;
            this.audioLevel = audioLevel;
            this.overlayVisible = overlayVisible;
            this.overlayExpanded = overlayExpanded;
        }

        public static Snapshot initial() {
            return new Snapshot(OverlayState.IDLE, "Ready", false, false, 0f, false, false);
        }

        public Snapshot withVisibility(boolean visible, boolean expanded) {
            return new Snapshot(state, statusDetail, muted, paused, audioLevel, visible, expanded);
        }
    }

    public interface Callbacks {
        void onToggleMute();
        void onTogglePause();
        void onOpenApp();
        void onTriggerWake();
        void onHideOverlay();
        void onVisibilityChanged(boolean visible, boolean expanded);
    }

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Callbacks callbacks;

    private AnkitaOrbView bubbleView;
    private WindowManager.LayoutParams bubbleParams;
    private LinearLayout panelView;
    private WindowManager.LayoutParams panelParams;

    private TextView statusBadgeView;
    private TextView subtitleView;
    private TextView detailView;
    private MiniWaveformView waveformView;
    private TextView muteButton;
    private TextView pauseButton;

    private ValueAnimator snapAnimator;
    private volatile boolean isShowing = false;
    private volatile boolean isExpanded = false;
    private volatile Snapshot currentSnapshot = Snapshot.initial();
    private boolean componentCallbacksRegistered = false;

    private final ComponentCallbacks configCallback = new ComponentCallbacks() {
        @Override
        public void onConfigurationChanged(Configuration newConfig) {
            mainHandler.post(() -> {
                if (!isShowing) {
                    return;
                }
                snapBubbleIntoBounds(false);
                if (isExpanded) {
                    positionPanelNearBubble();
                }
                applyThemeColors();
            });
        }

        @Override
        public void onLowMemory() {}
    };

    public FloatingVoiceOverlayController(Context context, Callbacks callbacks) {
        this.appContext = context.getApplicationContext();
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.callbacks = callbacks;
    }

    public boolean canDrawOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(appContext);
        }
        return true;
    }

    public boolean isVisible() {
        return isShowing;
    }

    public boolean isExpanded() {
        return isExpanded;
    }

    @SuppressLint("ClickableViewAccessibility")
    public void show() {
        mainHandler.post(() -> {
            if (windowManager == null || !canDrawOverlay()) {
                isShowing = false;
                isExpanded = false;
                callbacks.onVisibilityChanged(false, false);
                return;
            }
            if (isShowing) {
                render(currentSnapshot);
                return;
            }

            int[] dims = screenDimensionsPx();
            int screenW = dims[0];
            int screenH = dims[1];
            int bubbleSize = dp(60);
            int margin = dp(12);
            int topSafe = dp(72);
            int bottomSafe = dp(110);

            AnkitaOrbView orb = new AnkitaOrbView(appContext);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                bubbleSize,
                bubbleSize,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(margin, screenW - bubbleSize - margin);
            int maxTop = Math.max(topSafe, screenH - bubbleSize - bottomSafe);
            params.y = clamp(screenH / 2 - bubbleSize / 2, topSafe, maxTop);

            final int touchSlop = dp(10);
            final int[] dragState = new int[2]; // initialX, initialY
            final float[] touchStart = new float[2]; // rawX, rawY
            final boolean[] dragging = new boolean[1];

            orb.setOnTouchListener((v, event) -> {
                WindowManager.LayoutParams p = bubbleParams;
                if (p == null) {
                    return false;
                }
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    if (snapAnimator != null) {
                        snapAnimator.cancel();
                    }
                    dragState[0] = p.x;
                    dragState[1] = p.y;
                    touchStart[0] = event.getRawX();
                    touchStart[1] = event.getRawY();
                    dragging[0] = false;
                    return true;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    int dx = (int) (event.getRawX() - touchStart[0]);
                    int dy = (int) (event.getRawY() - touchStart[1]);
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        dragging[0] = true;
                    }
                    if (dragging[0]) {
                        int[] sz = screenDimensionsPx();
                        p.x = clamp(dragState[0] + dx, 0, Math.max(0, sz[0] - p.width));
                        p.y = clamp(dragState[1] + dy, dp(24), Math.max(dp(24), sz[1] - p.height - dp(24)));
                        safeUpdateLayout(orb, p);
                        if (isExpanded) {
                            positionPanelNearBubble();
                        }
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (dragging[0]) {
                        snapBubbleIntoBounds(true);
                    } else {
                        toggleExpanded();
                    }
                    return true;
                }
                return false;
            });

            try {
                windowManager.addView(orb, params);
                bubbleView = orb;
                bubbleParams = params;
                isShowing = true;
                isExpanded = false;
                if (!componentCallbacksRegistered) {
                    appContext.registerComponentCallbacks(configCallback);
                    componentCallbacksRegistered = true;
                }
                orb.startAnimationLoop();
                orb.setVisualState(currentSnapshot.state, currentSnapshot.audioLevel);
                callbacks.onVisibilityChanged(true, false);
            } catch (Exception ignored) {
                bubbleView = null;
                bubbleParams = null;
                isShowing = false;
                isExpanded = false;
                callbacks.onVisibilityChanged(false, false);
            }
        });
    }

    public void toggleExpanded() {
        mainHandler.post(() -> {
            if (!isShowing) {
                return;
            }
            if (isExpanded) {
                collapsePanel();
            } else {
                expandPanel();
            }
        });
    }

    public void expandPanel() {
        mainHandler.post(() -> {
            if (windowManager == null || !isShowing || isExpanded || !canDrawOverlay()) {
                return;
            }
            LinearLayout panel = buildControlPanel();
            int screenW = screenDimensionsPx()[0];
            int widthPx = Math.min(dp(268), Math.max(dp(220), screenW - dp(24)));
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            try {
                panelView = panel;
                panelParams = params;
                windowManager.addView(panel, params);
                isExpanded = true;
                positionPanelNearBubble();
                applyThemeColors();
                render(currentSnapshot);
                if (waveformView != null) {
                    waveformView.startAnimationLoop();
                }
                callbacks.onVisibilityChanged(true, true);
            } catch (Exception ignored) {
                panelView = null;
                panelParams = null;
                isExpanded = false;
            }
        });
    }

    public void collapsePanel() {
        mainHandler.post(() -> {
            if (waveformView != null) {
                waveformView.stopAnimationLoop();
            }
            if (panelView != null) {
                safeRemoveView(panelView);
            }
            panelView = null;
            panelParams = null;
            statusBadgeView = null;
            subtitleView = null;
            detailView = null;
            waveformView = null;
            muteButton = null;
            pauseButton = null;
            isExpanded = false;
            callbacks.onVisibilityChanged(isShowing, false);
        });
    }

    public void render(Snapshot snapshot) {
        currentSnapshot = snapshot;
        mainHandler.post(() -> {
            if (bubbleView != null) {
                bubbleView.setVisualState(snapshot.state, snapshot.audioLevel);
            }
            if (waveformView != null) {
                waveformView.setVisualState(snapshot.state, snapshot.audioLevel);
            }
            if (statusBadgeView != null) {
                String label;
                switch (snapshot.state) {
                    case LISTENING:
                        label = "Listening...";
                        break;
                    case THINKING:
                        label = "Thinking...";
                        break;
                    case SPEAKING:
                        label = "Speaking...";
                        break;
                    case MUTED:
                        label = "Mic Muted";
                        break;
                    case PAUSED:
                        label = "Paused";
                        break;
                    case ERROR:
                        label = "Attention Needed";
                        break;
                    default:
                        label = "ANKITA Ready";
                        break;
                }
                statusBadgeView.setText(label);
            }
            if (subtitleView != null) {
                subtitleView.setText("ANKITA Student AI · Built-in");
            }
            if (detailView != null) {
                detailView.setText(snapshot.statusDetail != null ? snapshot.statusDetail : "Ready");
            }
            if (muteButton != null) {
                muteButton.setText(snapshot.muted ? "Unmute" : "Mute");
            }
            if (pauseButton != null) {
                pauseButton.setText(snapshot.paused ? "Resume" : "Pause");
            }
        });
    }

    public void hide() {
        mainHandler.post(() -> {
            if (snapAnimator != null) {
                snapAnimator.cancel();
                snapAnimator = null;
            }
            collapsePanel();
            if (bubbleView != null) {
                bubbleView.stopAnimationLoop();
                safeRemoveView(bubbleView);
            }
            bubbleView = null;
            bubbleParams = null;
            isShowing = false;
            if (componentCallbacksRegistered) {
                try {
                    appContext.unregisterComponentCallbacks(configCallback);
                } catch (Exception ignored) {
                }
                componentCallbacksRegistered = false;
            }
            callbacks.onVisibilityChanged(false, false);
        });
    }

    private LinearLayout buildControlPanel() {
        LinearLayout root = new LinearLayout(appContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setElevation(dp(10));

        LinearLayout header = new LinearLayout(appContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(appContext);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView statusTxt = new TextView(appContext);
        statusTxt.setTextSize(13f);
        statusTxt.setTypeface(null, Typeface.BOLD);
        statusTxt.setText("ANKITA AI");
        statusBadgeView = statusTxt;

        TextView subTxt = new TextView(appContext);
        subTxt.setTextSize(10f);
        subTxt.setText("ANKITA Student AI · Built-in");
        subtitleView = subTxt;

        titleCol.addView(statusTxt);
        titleCol.addView(subTxt);

        TextView closeBtn = new TextView(appContext);
        closeBtn.setText("X");
        closeBtn.setTextSize(13f);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(dp(10), dp(4), dp(4), dp(4));
        closeBtn.setTextColor(isDarkTheme() ? Color.parseColor("#94A3B8") : Color.parseColor("#525C6E"));
        closeBtn.setOnClickListener(v -> collapsePanel());

        header.addView(titleCol);
        header.addView(closeBtn);
        root.addView(header);

        MiniWaveformView wave = new MiniWaveformView(appContext);
        LinearLayout.LayoutParams waveParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(28)
        );
        waveParams.topMargin = dp(8);
        waveParams.bottomMargin = dp(6);
        wave.setLayoutParams(waveParams);
        waveformView = wave;
        root.addView(wave);

        TextView detail = new TextView(appContext);
        detail.setTextSize(11f);
        detail.setMaxLines(2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        detailParams.bottomMargin = dp(10);
        detail.setLayoutParams(detailParams);
        detailView = detail;
        root.addView(detail);

        LinearLayout row1 = new LinearLayout(appContext);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row1Params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        row1Params.bottomMargin = dp(6);
        row1.setLayoutParams(row1Params);

        TextView btnTalk = makeButton("Talk", false, v -> {
            collapsePanel();
            callbacks.onTriggerWake();
        });
        TextView btnMute = makeButton("Mute", false, v -> callbacks.onToggleMute());
        TextView btnPause = makeButton("Pause", false, v -> callbacks.onTogglePause());
        muteButton = btnMute;
        pauseButton = btnPause;

        row1.addView(btnTalk, weightedParams(1f, 0, 4));
        row1.addView(btnMute, weightedParams(1f, 2, 2));
        row1.addView(btnPause, weightedParams(1f, 4, 0));
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(appContext);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnOpen = makeButton("Open ANKITA", false, v -> {
            collapsePanel();
            callbacks.onOpenApp();
        });
        TextView btnHide = makeButton("Hide", true, v -> callbacks.onHideOverlay());

        row2.addView(btnOpen, weightedParams(1.4f, 0, 4));
        row2.addView(btnHide, weightedParams(1f, 4, 0));
        root.addView(row2);

        return root;
    }

    private TextView makeButton(String label, boolean isDanger, View.OnClickListener onClick) {
        boolean dark = isDarkTheme();
        int bgColor = isDanger
            ? Color.argb(46, 239, 68, 68)
            : (dark ? Color.parseColor("#182235") : Color.parseColor("#E9EEF5"));
        int strokeColor = isDanger
            ? Color.argb(170, 239, 68, 68)
            : (dark ? Color.parseColor("#2A3B59") : Color.parseColor("#CBD5E1"));
        int textColor = isDanger
            ? Color.parseColor("#F87171")
            : (dark ? Color.parseColor("#EDF2FA") : Color.parseColor("#141923"));

        TextView tv = new TextView(appContext);
        tv.setText(label);
        tv.setTextSize(11.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(textColor);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(bgColor);
        bg.setStroke(dp(1), strokeColor);
        tv.setBackground(bg);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void applyThemeColors() {
        boolean dark = isDarkTheme();
        if (panelView == null) {
            return;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(dark ? Color.argb(242, 11, 16, 27) : Color.argb(246, 250, 251, 253));
        bg.setStroke(dp(1), dark ? Color.argb(140, 34, 211, 238) : Color.argb(120, 15, 92, 110));
        panelView.setBackground(bg);

        if (statusBadgeView != null) {
            statusBadgeView.setTextColor(dark ? Color.parseColor("#22D3EE") : Color.parseColor("#0F5C6E"));
        }
        if (subtitleView != null) {
            subtitleView.setTextColor(dark ? Color.parseColor("#94A3B8") : Color.parseColor("#525C6E"));
        }
        if (detailView != null) {
            detailView.setTextColor(dark ? Color.parseColor("#EDF2FA") : Color.parseColor("#141923"));
        }
    }

    private void snapBubbleIntoBounds(boolean animated) {
        if (bubbleView == null || bubbleParams == null) {
            return;
        }
        int[] dims = screenDimensionsPx();
        int sw = dims[0];
        int sh = dims[1];
        int margin = dp(12);
        int topSafe = dp(64);
        int bottomSafe = dp(104);

        final int targetX = (bubbleParams.x + bubbleParams.width / 2 < sw / 2)
            ? margin
            : Math.max(margin, sw - bubbleParams.width - margin);
        final int targetY = clamp(bubbleParams.y, topSafe, Math.max(topSafe, sh - bubbleParams.height - bottomSafe));

        if (!animated) {
            bubbleParams.x = targetX;
            bubbleParams.y = targetY;
            safeUpdateLayout(bubbleView, bubbleParams);
            return;
        }

        if (snapAnimator != null) {
            snapAnimator.cancel();
        }
        final int startX = bubbleParams.x;
        snapAnimator = ValueAnimator.ofInt(startX, targetX);
        snapAnimator.setDuration(210L);
        snapAnimator.setInterpolator(new DecelerateInterpolator());
        snapAnimator.addUpdateListener(anim -> {
            if (bubbleView == null || bubbleParams == null) {
                return;
            }
            bubbleParams.x = (Integer) anim.getAnimatedValue();
            bubbleParams.y = targetY;
            safeUpdateLayout(bubbleView, bubbleParams);
            if (isExpanded) {
                positionPanelNearBubble();
            }
        });
        snapAnimator.start();
    }

    private void positionPanelNearBubble() {
        if (panelView == null || panelParams == null || bubbleParams == null) {
            return;
        }
        int[] dims = screenDimensionsPx();
        int sw = dims[0];
        int sh = dims[1];
        int margin = dp(12);
        int maxX = Math.max(margin, sw - panelParams.width - margin);

        if (bubbleParams.x < sw / 2) {
            panelParams.x = clamp(bubbleParams.x, margin, maxX);
        } else {
            panelParams.x = clamp(bubbleParams.x + bubbleParams.width - panelParams.width, margin, maxX);
        }
        boolean preferBelow = bubbleParams.y < sh / 2;
        int rawY = preferBelow ? bubbleParams.y + bubbleParams.height + dp(10) : bubbleParams.y - dp(210);
        panelParams.y = clamp(rawY, dp(48), Math.max(dp(48), sh - dp(220)));
        safeUpdateLayout(panelView, panelParams);
    }

    private LinearLayout.LayoutParams weightedParams(float weight, int startMarginDp, int endMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            weight
        );
        lp.setMarginStart(dp(startMarginDp));
        lp.setMarginEnd(dp(endMarginDp));
        return lp;
    }

    private int overlayWindowType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return legacyOverlayWindowType();
    }

    @SuppressWarnings("deprecation")
    private int legacyOverlayWindowType() {
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private int[] screenDimensionsPx() {
        if (windowManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Rect bounds = windowManager.getCurrentWindowMetrics().getBounds();
            return new int[] { Math.max(1, bounds.width()), Math.max(1, bounds.height()) };
        }
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        return new int[] { Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels) };
    }

    private boolean isDarkTheme() {
        return (appContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }

    private void safeUpdateLayout(View view, WindowManager.LayoutParams params) {
        if (windowManager == null) {
            return;
        }
        try {
            if (view.isAttachedToWindow()) {
                windowManager.updateViewLayout(view, params);
            }
        } catch (Exception ignored) {
        }
    }

    private void safeRemoveView(View view) {
        if (windowManager == null) {
            return;
        }
        try {
            if (view.isAttachedToWindow()) {
                windowManager.removeView(view);
            }
        } catch (Exception ignored) {
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            appContext.getResources().getDisplayMetrics()
        );
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }

    private static final class AnkitaOrbView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private OverlayState state = OverlayState.IDLE;
        private float audioLevel = 0f;
        private float phase = 0f;
        private ValueAnimator animator;

        AnkitaOrbView(Context context) {
            super(context);
            labelPaint.setColor(Color.WHITE);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        }

        void setVisualState(OverlayState nextState, float level) {
            this.state = nextState;
            this.audioLevel = Math.max(0f, Math.min(1f, level));
            invalidate();
        }

        void startAnimationLoop() {
            if (animator != null) {
                return;
            }
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            animator.setDuration(2000L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        void stopAnimationLoop() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float halfMin = Math.min(getWidth(), getHeight()) / 2f;
            float baseR = halfMin * 0.72f;
            float wave = ((float) Math.sin(phase) + 1f) / 2f;

            int glowColor;
            int c1;
            int c2;
            switch (state) {
                case LISTENING:
                    glowColor = Color.argb(120, 34, 211, 238);
                    c1 = Color.parseColor("#22D3EE");
                    c2 = Color.parseColor("#0EA5E9");
                    break;
                case SPEAKING:
                    glowColor = Color.argb(145, 168, 85, 247);
                    c1 = Color.parseColor("#22D3EE");
                    c2 = Color.parseColor("#A855F7");
                    break;
                case THINKING:
                    glowColor = Color.argb(120, 245, 158, 11);
                    c1 = Color.parseColor("#F59E0B");
                    c2 = Color.parseColor("#A855F7");
                    break;
                case MUTED:
                    glowColor = Color.argb(75, 100, 116, 139);
                    c1 = Color.parseColor("#475569");
                    c2 = Color.parseColor("#334155");
                    break;
                case PAUSED:
                    glowColor = Color.argb(80, 148, 163, 184);
                    c1 = Color.parseColor("#64748B");
                    c2 = Color.parseColor("#1E293B");
                    break;
                case ERROR:
                    glowColor = Color.argb(130, 239, 68, 68);
                    c1 = Color.parseColor("#EF4444");
                    c2 = Color.parseColor("#991B1B");
                    break;
                default:
                    glowColor = Color.argb(90, 34, 211, 238);
                    c1 = Color.parseColor("#0F5C6E");
                    c2 = Color.parseColor("#6D28D9");
                    break;
            }

            float pulseBoost;
            if (state == OverlayState.LISTENING) {
                pulseBoost = wave * 0.14f + audioLevel * 0.18f;
            } else if (state == OverlayState.SPEAKING) {
                pulseBoost = wave * 0.20f;
            } else if (state == OverlayState.THINKING) {
                pulseBoost = wave * 0.12f;
            } else {
                pulseBoost = wave * 0.05f;
            }

            float glowR = Math.min(halfMin, baseR * (1.28f + pulseBoost));
            ringPaint.setShader(new RadialGradient(
                cx, cy, glowR,
                new int[] { glowColor, Color.TRANSPARENT },
                new float[] { 0.45f, 1f },
                Shader.TileMode.CLAMP
            ));
            canvas.drawCircle(cx, cy, glowR, ringPaint);

            float coreR = baseR * (0.94f + pulseBoost * 0.25f);
            corePaint.setShader(new LinearGradient(
                cx - coreR, cy - coreR, cx + coreR, cy + coreR,
                c1, c2, Shader.TileMode.CLAMP
            ));
            canvas.drawCircle(cx, cy, coreR, corePaint);

            labelPaint.setTextSize(coreR * 0.85f);
            float textY = cy - (labelPaint.descent() + labelPaint.ascent()) / 2f;
            String glyph = (state == OverlayState.MUTED) ? "X" : (state == OverlayState.PAUSED ? "||" : "A");
            canvas.drawText(glyph, cx, textY, labelPaint);
        }
    }

    private static final class MiniWaveformView extends View {
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private OverlayState state = OverlayState.IDLE;
        private float audioLevel = 0f;
        private float phase = 0f;
        private ValueAnimator animator;

        MiniWaveformView(Context context) {
            super(context);
        }

        void setVisualState(OverlayState nextState, float level) {
            this.state = nextState;
            this.audioLevel = Math.max(0f, Math.min(1f, level));
        }

        void startAnimationLoop() {
            if (animator != null) {
                return;
            }
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            animator.setDuration(1200L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        void stopAnimationLoop() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int bars = 15;
            float gap = getWidth() / (bars + 1f);
            float barW = Math.max(4f, gap * 0.42f);
            float midY = getHeight() / 2f;

            if (state == OverlayState.SPEAKING) {
                barPaint.setColor(Color.parseColor("#A855F7"));
            } else if (state == OverlayState.THINKING) {
                barPaint.setColor(Color.parseColor("#F59E0B"));
            } else if (state == OverlayState.MUTED || state == OverlayState.PAUSED) {
                barPaint.setColor(Color.parseColor("#64748B"));
            } else if (state == OverlayState.ERROR) {
                barPaint.setColor(Color.parseColor("#EF4444"));
            } else {
                barPaint.setColor(Color.parseColor("#22D3EE"));
            }

            for (int i = 0; i < bars; i++) {
                float x = gap * (i + 1);
                float centerFactor = 1f - Math.abs(i - bars / 2f) / (bars / 2f);
                float amp;
                if (state == OverlayState.LISTENING) {
                    amp = 0.2f + audioLevel * 0.7f + ((float) Math.sin(phase + i * 0.65) * 0.15f + 0.15f);
                } else if (state == OverlayState.SPEAKING) {
                    amp = 0.3f + ((float) Math.sin(phase * 1.4 + i * 0.75) * 0.35f + 0.35f);
                } else if (state == OverlayState.THINKING) {
                    amp = 0.2f + ((float) Math.sin(phase + i * 0.9) * 0.2f + 0.2f);
                } else {
                    amp = 0.14f;
                }
                float halfH = Math.max(3f, getHeight() * 0.44f * amp * (0.45f + centerFactor * 0.55f));
                canvas.drawRoundRect(x - barW / 2f, midY - halfH, x + barW / 2f, midY + halfH, barW / 2f, barW / 2f, barPaint);
            }
        }
    }
}
