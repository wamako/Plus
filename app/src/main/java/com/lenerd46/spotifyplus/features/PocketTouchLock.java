package com.lenerd46.spotifyplus.features;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.beautifullyrics.entities.PlayerStateUpdatedListener;
import com.lenerd46.spotifyplus.hooks.BeautifulLyricsHook;

import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

import static com.lenerd46.spotifyplus.features.FeatureSheets.dp;

/**
 * Full-window touch-intercept overlay attached to {@code Activity}'s {@code DecorView}
 * (zero {@code SYSTEM_ALERT_WINDOW} permission). Blocks accidental pocket touches while
 * preserving hardware volume keys, unlocking after a 1.5-second continuous hold.
 */
public final class PocketTouchLock {
    public static final int OVERLAY_VIEW_ID = 0x5350544C; // "SPTL"
    public static final long HOLD_TO_UNLOCK_MS = 1500L;

    private static final int COLOR_SCRIM = 0xF60D1015;
    private static final int COLOR_CARD_BG = 0xF2181E27;
    private static final int COLOR_CARD_STROKE = 0xFF394659;
    private static final int COLOR_TEXT_PRIMARY = 0xFFF4F7FB;
    private static final int COLOR_TEXT_SECONDARY = 0xFFBCC6D4;
    private static final int COLOR_ACCENT = 0xFF1ED760;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<LockOverlayView> activeOverlay = new WeakReference<>(null);

    private PocketTouchLock() {
    }

    public static boolean isShowing() {
        LockOverlayView view = activeOverlay.get();
        return view != null && view.isAttachedToWindow();
    }

    public static void show() {
        Activity activity = References.currentActivity;
        if (activity == null) return;
        activity.runOnUiThread(() -> show(activity));
    }

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed()) return;
        FeatureSheets.close();
        LockOverlayView existing = activeOverlay.get();
        if (existing != null) {
            if (existing.hostActivity() == activity && existing.isAttachedToWindow()) {
                existing.bringToFront();
                existing.requestFocus();
                return;
            }
            existing.dismiss();
        }
        if (activity.getWindow() == null || !(activity.getWindow().getDecorView() instanceof ViewGroup decor)) {
            return;
        }
        LockOverlayView overlay = new LockOverlayView(activity, decor);
        activeOverlay = new WeakReference<>(overlay);
        overlay.attach();
    }

    public static void dismiss() {
        LockOverlayView existing = activeOverlay.get();
        if (existing != null) {
            existing.dismiss();
        }
    }

    @SuppressLint("ViewConstructor")
    private static final class LockOverlayView extends FrameLayout {
        private final WeakReference<Activity> activityRef;
        private final WeakReference<ViewGroup> decorRef;
        private final TextView trackTitleView;
        private final TextView trackArtistView;
        private final TextView statusHintView;
        private final UnlockHoldTargetView holdTargetView;

        private final Map<View, Integer> hiddenDecorSiblings = new IdentityHashMap<>();

        private MediaController observedController;
        private final MediaController.Callback mediaCallback = new MediaController.Callback() {
            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                refreshTrackMetadata();
            }

            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                refreshTrackMetadata();
            }
        };
        private final PlayerStateUpdatedListener playerStateListener =
                state -> MAIN.post(this::refreshTrackMetadata);

        private Application registeredApp;
        private Application.ActivityLifecycleCallbacks lifecycleCallbacks;
        private OnBackInvokedCallback backCallback;
        private boolean cleanedUp;

        LockOverlayView(Activity activity, ViewGroup decor) {
            super(activity);
            this.activityRef = new WeakReference<>(activity);
            this.decorRef = new WeakReference<>(decor);

            setId(OVERLAY_VIEW_ID);
            setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            setBackgroundColor(COLOR_SCRIM);
            setClickable(true);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setElevation(dp(activity, 64));
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription("Pocket lock screen active");

            setOnApplyWindowInsetsListener((v, insets) -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    );
                    v.setPadding(
                            bars.left + dp(activity, 24),
                            bars.top + dp(activity, 24),
                            bars.right + dp(activity, 24),
                            bars.bottom + dp(activity, 24)
                    );
                } else {
                    v.setPadding(
                            insets.getSystemWindowInsetLeft() + dp(activity, 24),
                            insets.getSystemWindowInsetTop() + dp(activity, 24),
                            insets.getSystemWindowInsetRight() + dp(activity, 24),
                            insets.getSystemWindowInsetBottom() + dp(activity, 24)
                    );
                }
                return insets;
            });

            LinearLayout centerColumn = new LinearLayout(activity);
            centerColumn.setOrientation(LinearLayout.VERTICAL);
            centerColumn.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams centerParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
            );
            addView(centerColumn, centerParams);

            TextView badge = new TextView(activity);
            badge.setText("POCKET LOCK");
            badge.setTextSize(12f);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setLetterSpacing(0.12f);
            badge.setTextColor(COLOR_ACCENT);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(0x331ED760);
            badgeBg.setCornerRadius(dp(activity, 16));
            badgeBg.setStroke(dp(activity, 1), 0x881ED760);
            badge.setBackground(badgeBg);
            badge.setPadding(dp(activity, 14), dp(activity, 6), dp(activity, 14), dp(activity, 6));
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            badgeParams.bottomMargin = dp(activity, 16);
            centerColumn.addView(badge, badgeParams);

            TextClock clock = new TextClock(activity);
            Locale locale = Locale.getDefault();
            clock.setFormat12Hour(DateFormat.getBestDateTimePattern(locale, "hma"));
            clock.setFormat24Hour(DateFormat.getBestDateTimePattern(locale, "Hm"));
            clock.setTextSize(48f);
            clock.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            clock.setTextColor(COLOR_TEXT_PRIMARY);
            clock.setGravity(Gravity.CENTER);
            clock.setContentDescription("Current time");
            LinearLayout.LayoutParams clockParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            clockParams.bottomMargin = dp(activity, 12);
            centerColumn.addView(clock, clockParams);

            trackTitleView = new TextView(activity);
            trackTitleView.setTextSize(18f);
            trackTitleView.setTypeface(Typeface.DEFAULT_BOLD);
            trackTitleView.setTextColor(COLOR_TEXT_PRIMARY);
            trackTitleView.setGravity(Gravity.CENTER);
            trackTitleView.setMaxLines(2);
            trackTitleView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            titleParams.bottomMargin = dp(activity, 4);
            centerColumn.addView(trackTitleView, titleParams);

            trackArtistView = new TextView(activity);
            trackArtistView.setTextSize(14f);
            trackArtistView.setTextColor(COLOR_TEXT_SECONDARY);
            trackArtistView.setGravity(Gravity.CENTER);
            trackArtistView.setSingleLine(true);
            trackArtistView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            artistParams.bottomMargin = dp(activity, 28);
            centerColumn.addView(trackArtistView, artistParams);

            holdTargetView = new UnlockHoldTargetView(activity, this::onHoldCompleted);
            LinearLayout.LayoutParams holdParams = new LinearLayout.LayoutParams(
                    dp(activity, 268),
                    dp(activity, 80)
            );
            holdParams.bottomMargin = dp(activity, 14);
            centerColumn.addView(holdTargetView, holdParams);

            statusHintView = new TextView(activity);
            statusHintView.setText("Touch locked • Volume keys remain active");
            statusHintView.setTextSize(13f);
            statusHintView.setTextColor(COLOR_TEXT_SECONDARY);
            statusHintView.setGravity(Gravity.CENTER);
            centerColumn.addView(statusHintView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    cleanup();
                }
            });
        }

        Activity hostActivity() {
            return activityRef.get();
        }

        void attach() {
            Activity activity = activityRef.get();
            ViewGroup decor = decorRef.get();
            if (activity == null || decor == null) return;

            hiddenDecorSiblings.clear();
            for (int i = 0; i < decor.getChildCount(); i++) {
                View sibling = decor.getChildAt(i);
                if (sibling != null && sibling != this) {
                    hiddenDecorSiblings.put(sibling, sibling.getImportantForAccessibility());
                    sibling.setImportantForAccessibility(
                            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    );
                }
            }

            registerLifecycleObserver(activity);
            registerBackHandler(activity);
            References.registerPlayerStateListener(playerStateListener);
            bindMediaController();
            refreshTrackMetadata();

            decor.addView(this);
            requestApplyInsets();
            requestFocus();
        }

        private void onHoldCompleted() {
            boolean hapticPerformed = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                hapticPerformed = holdTargetView.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            }
            if (!hapticPerformed) {
                holdTargetView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
            dismiss();
        }

        void dismiss() {
            cleanup();
            ViewParent parent = getParent();
            if (parent instanceof ViewGroup group) {
                group.removeView(this);
            }
        }

        private void cleanup() {
            if (cleanedUp) return;
            cleanedUp = true;
            holdTargetView.cancelHold();
            References.unregisterPlayerStateListener(playerStateListener);
            unbindMediaController();

            Activity activity = activityRef.get();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback != null && activity != null) {
                try {
                    activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
                } catch (Throwable ignored) {
                }
            }
            backCallback = null;

            if (registeredApp != null && lifecycleCallbacks != null) {
                try {
                    registeredApp.unregisterActivityLifecycleCallbacks(lifecycleCallbacks);
                } catch (Throwable ignored) {
                }
            }
            registeredApp = null;
            lifecycleCallbacks = null;

            for (Map.Entry<View, Integer> entry : hiddenDecorSiblings.entrySet()) {
                View sibling = entry.getKey();
                if (sibling != null) {
                    sibling.setImportantForAccessibility(entry.getValue());
                }
            }
            hiddenDecorSiblings.clear();
            if (activeOverlay.get() == this) {
                activeOverlay.clear();
            }
        }

        private void bindMediaController() {
            unbindMediaController();
            MediaController mc = DeskHud.resolveActiveController();
            if (mc != null) {
                try {
                    mc.registerCallback(mediaCallback, MAIN);
                    observedController = mc;
                } catch (Throwable ignored) {
                }
            }
        }

        private void unbindMediaController() {
            if (observedController != null) {
                try {
                    observedController.unregisterCallback(mediaCallback);
                } catch (Throwable ignored) {
                }
                observedController = null;
            }
        }

        private void refreshTrackMetadata() {
            if (cleanedUp) return;
            if (observedController == null && DeskHud.resolveActiveController() != null) {
                bindMediaController();
            }
            DeskHud.NowPlayingSnapshot snap = DeskHud.readNowPlayingSnapshot();
            trackTitleView.setText(snap.title);
            trackArtistView.setText(snap.artist);
        }

        private void registerLifecycleObserver(Activity activity) {
            Application app = activity.getApplication();
            if (app == null) return;
            Application.ActivityLifecycleCallbacks cb = new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity a, Bundle b) {}

                @Override
                public void onActivityStarted(Activity a) {}

                @Override
                public void onActivityResumed(Activity a) {
                    if (a == activityRef.get()) {
                        refreshTrackMetadata();
                        requestFocus();
                    }
                }

                @Override
                public void onActivityPaused(Activity a) {
                    if (a == activityRef.get()) {
                        holdTargetView.cancelHold();
                    }
                }

                @Override
                public void onActivityStopped(Activity a) {}

                @Override
                public void onActivitySaveInstanceState(Activity a, Bundle b) {}

                @Override
                public void onActivityDestroyed(Activity a) {
                    if (a == activityRef.get()) {
                        dismiss();
                    }
                }
            };
            app.registerActivityLifecycleCallbacks(cb);
            registeredApp = app;
            lifecycleCallbacks = cb;
        }

        private void registerBackHandler(Activity activity) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                OnBackInvokedCallback cb = () -> statusHintView.setText("Hold 'Hold to unlock' for 1.5 s");
                try {
                    activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                            OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb
                    );
                    backCallback = cb;
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (event != null) {
                int code = event.getKeyCode();
                if (code == KeyEvent.KEYCODE_VOLUME_UP
                        || code == KeyEvent.KEYCODE_VOLUME_DOWN
                        || code == KeyEvent.KEYCODE_VOLUME_MUTE
                        || code == KeyEvent.KEYCODE_HEADSETHOOK
                        || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        || code == KeyEvent.KEYCODE_MEDIA_PLAY
                        || code == KeyEvent.KEYCODE_MEDIA_PAUSE
                        || code == KeyEvent.KEYCODE_MEDIA_NEXT
                        || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    return false;
                }
                if (code == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        statusHintView.setText("Hold 'Hold to unlock' for 1.5 s");
                    }
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                statusHintView.setText("Pocket lock active • Hold ring below for 1.5 s");
            }
            return true;
        }
    }

    /**
     * Interactive 1.5-second continuous-press ring + progress pill control.
     * Driven by {@link SystemClock#uptimeMillis()} so system reduced-motion settings
     * cannot bypass the 1.5 s hold duration.
     */
    @SuppressLint("ViewConstructor")
    private static final class UnlockHoldTargetView extends View {
        private final Runnable onUnlocked;
        private final Paint cardFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cardStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringProgressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final RectF ringRect = new RectF();

        private boolean holding;
        private long holdStartUptimeMs;
        private float downX;
        private float downY;
        private float progress;

        private final Runnable unlockRunnable = this::completeUnlock;

        private void completeUnlock() {
            if (!holding) return;
            holding = false;
            progress = 1f;
            stopFrameUpdates();
            invalidate();
            onUnlocked.run();
        }

        private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (!holding) return;
                long elapsed = Math.max(0L, SystemClock.uptimeMillis() - holdStartUptimeMs);
                progress = Math.min(1f, elapsed / (float) HOLD_TO_UNLOCK_MS);
                invalidate();
                if (progress < 1f) {
                    Choreographer.getInstance().postFrameCallback(this);
                }
            }
        };

        UnlockHoldTargetView(Context context, Runnable onUnlocked) {
            super(context);
            this.onUnlocked = onUnlocked;
            setClickable(true);
            setFocusable(true);
            setContentDescription("Hold to unlock");

            cardFillPaint.setStyle(Paint.Style.FILL);
            cardFillPaint.setColor(COLOR_CARD_BG);

            cardStrokePaint.setStyle(Paint.Style.STROKE);
            cardStrokePaint.setStrokeWidth(dp(context, 1));
            cardStrokePaint.setColor(COLOR_CARD_STROKE);

            barFillPaint.setStyle(Paint.Style.FILL);
            barFillPaint.setColor(0x3D1ED760);

            ringTrackPaint.setStyle(Paint.Style.STROKE);
            ringTrackPaint.setStrokeWidth(dp(context, 3));
            ringTrackPaint.setColor(0x44BCC6D4);

            ringProgressPaint.setStyle(Paint.Style.STROKE);
            ringProgressPaint.setStrokeWidth(dp(context, 3));
            ringProgressPaint.setStrokeCap(Paint.Cap.ROUND);
            ringProgressPaint.setColor(COLOR_ACCENT);

            textPaint.setColor(COLOR_TEXT_PRIMARY);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextSize(dp(context, 16));

            subTextPaint.setColor(COLOR_TEXT_SECONDARY);
            subTextPaint.setTextSize(dp(context, 12));
        }

        void cancelHold() {
            if (!holding && progress == 0f) return;
            holding = false;
            progress = 0f;
            MAIN.removeCallbacks(unlockRunnable);
            stopFrameUpdates();
            invalidate();
        }

        private void stopFrameUpdates() {
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback);
            } catch (Throwable ignored) {
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event == null) return true;
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    if (event.getPointerCount() > 1) {
                        cancelHold();
                        return true;
                    }
                    holding = true;
                    holdStartUptimeMs = SystemClock.uptimeMillis();
                    downX = event.getX();
                    downY = event.getY();
                    progress = 0.02f;
                    MAIN.removeCallbacks(unlockRunnable);
                    MAIN.postDelayed(unlockRunnable, HOLD_TO_UNLOCK_MS);
                    stopFrameUpdates();
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelHold();
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (!holding) return true;
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    float maxDrift = dp(getContext(), 56);
                    if (event.getPointerCount() > 1
                            || (dx * dx + dy * dy) > (maxDrift * maxDrift)
                            || event.getX() < -maxDrift
                            || event.getX() > getWidth() + maxDrift
                            || event.getY() < -maxDrift
                            || event.getY() > getHeight() + maxDrift) {
                        cancelHold();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelHold();
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float strokeHalf = cardStrokePaint.getStrokeWidth() * 0.5f;
            cardRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf);
            float corner = h * 0.5f;

            canvas.drawRoundRect(cardRect, corner, corner, cardFillPaint);

            if (progress > 0f) {
                int save = canvas.save();
                canvas.clipRect(0f, 0f, w * progress, h);
                canvas.drawRoundRect(cardRect, corner, corner, barFillPaint);
                canvas.restoreToCount(save);
            }

            canvas.drawRoundRect(cardRect, corner, corner, cardStrokePaint);

            float ringRadius = dp(getContext(), 18);
            float ringCx = dp(getContext(), 38);
            float ringCy = h * 0.5f;
            ringRect.set(ringCx - ringRadius, ringCy - ringRadius, ringCx + ringRadius, ringCy + ringRadius);
            canvas.drawOval(ringRect, ringTrackPaint);
            float sweep = Math.max(12f, progress * 360f);
            if (progress > 0f) {
                canvas.drawArc(ringRect, -90f, sweep, false, ringProgressPaint);
            }

            // Minimal lock glyph inside the ring
            float lockHalfW = dp(getContext(), 5);
            float lockTop = ringCy - dp(getContext(), 1);
            float lockBottom = ringCy + dp(getContext(), 7);
            canvas.drawRoundRect(
                    ringCx - lockHalfW,
                    lockTop,
                    ringCx + lockHalfW,
                    lockBottom,
                    dp(getContext(), 2),
                    dp(getContext(), 2),
                    ringProgressPaint
            );

            float textX = ringCx + ringRadius + dp(getContext(), 16);
            String headline = holding ? "Keep holding…" : "Hold to unlock";
            String subtitle = holding
                    ? String.format(Locale.US, "%.1f s remaining", Math.max(0f, (1f - progress) * 1.5f))
                    : "Press & hold for 1.5 s";
            canvas.drawText(headline, textX, h * 0.44f, textPaint);
            canvas.drawText(subtitle, textX, h * 0.72f, subTextPaint);
        }
    }
}
