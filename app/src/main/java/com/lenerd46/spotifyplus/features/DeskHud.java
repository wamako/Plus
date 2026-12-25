package com.lenerd46.spotifyplus.features;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsPhase3Settings;
import com.lenerd46.spotifyplus.beautifullyrics.entities.PlayerStateUpdatedListener;
import com.lenerd46.spotifyplus.hooks.BeautifulLyricsHook;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

import static com.lenerd46.spotifyplus.features.FeatureSheets.dp;

/**
 * Plus-owned adaptive Desk HUD overlay for portrait and landscape stands/docks.
 * Uses dynamic {@link SheetColors} / {@link AppearanceController} contrast-safe styling
 * (with an explicit non-AMOLED charcoal floor toggle), non-blocking playback metadata,
 * {@link MediaController} transport controls, sleep-timer status pill, and one-tap Pocket Lock.
 */
public final class DeskHud {
    public static final int OVERLAY_VIEW_ID = 0x53504448; // "SPDH"
    public static final String PREF_CHARCOAL_FLOOR = "desk_hud_charcoal_floor";

    private static final int CHARCOAL_CARD_SURFACE = 0xFF242424;
    private static final int CHARCOAL_CARD_STROKE = 0xFF3A3F47;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<DeskHudView> activeHud = new WeakReference<>(null);

    private DeskHud() {
    }

    public static boolean isShowing() {
        DeskHudView view = activeHud.get();
        return view != null && view.isAttachedToWindow();
    }

    public static boolean isKeepScreenOnActiveFor(Activity activity) {
        DeskHudView view = activeHud.get();
        return view != null && activity != null && view.hostActivity() == activity && view.isKeepScreenOnOwned();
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
        DeskHudView existing = activeHud.get();
        if (existing != null) {
            if (existing.hostActivity() == activity && existing.isAttachedToWindow()) {
                existing.bringToFront();
                existing.refreshAll();
                return;
            }
            existing.dismiss();
        }
        if (activity.getWindow() == null || !(activity.getWindow().getDecorView() instanceof ViewGroup decor)) {
            return;
        }
        DeskHudView hud = new DeskHudView(activity, decor);
        activeHud = new WeakReference<>(hud);
        hud.attach();
    }

    public static void dismiss() {
        DeskHudView existing = activeHud.get();
        if (existing != null) {
            existing.dismiss();
        }
    }

    static final class NowPlayingSnapshot {
        final String title;
        final String artist;
        final Bitmap albumArt;
        final boolean isPlaying;
        final boolean hasController;

        NowPlayingSnapshot(String title, String artist, Bitmap albumArt, boolean isPlaying, boolean hasController) {
            this.title = title;
            this.artist = artist;
            this.albumArt = albumArt;
            this.isPlaying = isPlaying;
            this.hasController = hasController;
        }
    }

    static MediaController resolveActiveController() {
        MediaController mc = CustomSleepTimer.activeMediaController();
        return mc != null ? mc : BeautifulLyricsHook.getActiveMediaController();
    }

    /**
     * Reads current track metadata and playback state non-blockingly from {@link MediaController}
     * and {@link References#playerState} without DexKit or blocking Rx calls.
     */
    static NowPlayingSnapshot readNowPlayingSnapshot() {
        MediaController mc = resolveActiveController();
        boolean hasController = mc != null;
        Boolean controllerPlaying = null;
        String title = "";
        String artist = "";
        Bitmap art = null;

        if (mc != null) {
            try {
                PlaybackState pb = mc.getPlaybackState();
                if (pb != null) {
                    int pbState = pb.getState();
                    if (pbState == PlaybackState.STATE_PLAYING
                            || pbState == PlaybackState.STATE_BUFFERING
                            || pbState == PlaybackState.STATE_FAST_FORWARDING) {
                        controllerPlaying = Boolean.TRUE;
                    } else if (pbState == PlaybackState.STATE_PAUSED
                            || pbState == PlaybackState.STATE_STOPPED) {
                        controllerPlaying = Boolean.FALSE;
                    }
                }
                MediaMetadata meta = mc.getMetadata();
                if (meta != null) {
                    title = LyricsPhase3Settings.firstNonBlank(
                            meta.getString(MediaMetadata.METADATA_KEY_TITLE),
                            meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                    );
                    artist = LyricsPhase3Settings.firstNonBlank(
                            meta.getString(MediaMetadata.METADATA_KEY_ARTIST),
                            LyricsPhase3Settings.firstNonBlank(
                                    meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                                    meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                            )
                    );
                    art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                }
            } catch (Throwable ignored) {
            }
        }

        Boolean playerStatePlaying = null;
        Object state = References.playerState != null ? References.playerState.get() : null;
        if (state != null) {
            Object paused = invokeZeroArg(state, "isPaused");
            Object playingObj = invokeZeroArg(state, "isPlaying");
            if (paused instanceof Boolean isPaused) {
                playerStatePlaying = !isPaused && (!(playingObj instanceof Boolean isPl) || isPl);
            } else if (playingObj instanceof Boolean isPl) {
                playerStatePlaying = isPl;
            }
            if (title.isEmpty() || artist.isEmpty()) {
                Map<?, ?> metaMap = extractPlayerStateMetadata(state);
                if (metaMap != null) {
                    if (title.isEmpty()) {
                        title = stringOf(metaMap.get("title"));
                    }
                    if (artist.isEmpty()) {
                        artist = LyricsPhase3Settings.firstNonBlank(
                                stringOf(metaMap.get("artist_name")),
                                stringOf(metaMap.get("album_artist_name"))
                        );
                    }
                }
            }
        }

        boolean playing;
        if (playerStatePlaying != null) {
            playing = playerStatePlaying;
        } else if (controllerPlaying != null) {
            playing = controllerPlaying;
        } else {
            playing = BeautifulLyricsHook.isPlaybackActive();
        }

        if (art == null) {
            art = BeautifulLyricsHook.getActiveAlbumArt();
        }
        if (title.isEmpty()) title = "Nothing playing";
        if (artist.isEmpty()) artist = "Start playback in Spotify";
        return new NowPlayingSnapshot(title, artist, art, playing, hasController);
    }

    private static Map<?, ?> extractPlayerStateMetadata(Object state) {
        try {
            Object optionalTrack = invokeZeroArg(state, "track");
            if (optionalTrack == null) return null;
            Method presentMethod = findZeroArgBooleanMethod(optionalTrack.getClass());
            if (presentMethod == null) return null;
            Object present = presentMethod.invoke(optionalTrack);
            if (!Boolean.TRUE.equals(present)) return null;
            for (Class<?> c = optionalTrack.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                    if (m.getReturnType() == boolean.class || m.getReturnType() == void.class) continue;
                    if ("toString".equals(m.getName()) || "hashCode".equals(m.getName())) continue;
                    Object candidate = m.invoke(optionalTrack);
                    if (candidate == null) continue;
                    Object metadata = invokeZeroArg(candidate, "metadata");
                    if (metadata instanceof Map<?, ?> map) {
                        return map;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findZeroArgBooleanMethod(Class<?> type) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isPublic(m.getModifiers())
                        && m.getParameterCount() == 0
                        && m.getReturnType() == boolean.class
                        && !"equals".equals(m.getName())) {
                    return m;
                }
            }
        }
        return null;
    }

    private static Object invokeZeroArg(Object target, String methodName) {
        if (target == null) return null;
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(methodName);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static String stringOf(Object value) {
        return value instanceof String s ? s.trim() : "";
    }

    static String formatSleepTimerPillText(long durationRemainingMs, int tracksRemaining) {
        String durationPart = "";
        if (durationRemainingMs > 0L) {
            long totalMinutes = Math.max(1L, (durationRemainingMs + 59_999L) / 60_000L);
            if (totalMinutes >= 60L) {
                long hours = totalMinutes / 60L;
                long mins = totalMinutes % 60L;
                durationPart = mins > 0L ? (hours + "h " + mins + "m") : (hours + "h");
            } else {
                durationPart = totalMinutes + "m";
            }
        }
        String tracksPart = "";
        if (tracksRemaining > 0) {
            tracksPart = tracksRemaining + (tracksRemaining == 1 ? " track" : " tracks");
        }
        if (!durationPart.isEmpty() && !tracksPart.isEmpty()) {
            return "Sleep: " + durationPart + " · " + tracksPart;
        }
        if (!durationPart.isEmpty()) {
            return "Sleep: " + durationPart;
        }
        if (!tracksPart.isEmpty()) {
            return "Sleep: " + tracksPart;
        }
        return "Sleep: Off";
    }

    @SuppressLint("ViewConstructor")
    private static final class DeskHudView extends FrameLayout {
        private final WeakReference<Activity> activityRef;
        private final WeakReference<ViewGroup> decorRef;
        private final SharedPreferences prefs;
        private final Runnable themeRefresh = this::applyDynamicTheme;
        private final PlayerStateUpdatedListener playerStateListener =
                state -> MAIN.post(this::refreshPlaybackAndTimer);

        private MediaController observedController;
        private final MediaController.Callback mediaCallback = new MediaController.Callback() {
            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                refreshPlaybackAndTimer();
            }

            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                refreshPlaybackAndTimer();
            }
        };

        private LinearLayout contentContainer;
        private LinearLayout clockCard;
        private LinearLayout playerCard;
        private TextView headerTitle;
        private Button sleepTimerPill;
        private Button charcoalTogglePill;
        private Button pocketLockButton;
        private Button closeButton;
        private TextClock wallClock;
        private TextClock dateClock;
        private ImageView albumArtView;
        private TextView trackTitleView;
        private TextView trackArtistView;
        private Button prevButton;
        private Button playPauseButton;
        private Button nextButton;

        private final Map<View, Integer> hiddenDecorSiblings = new IdentityHashMap<>();
        private Application registeredApp;
        private Application.ActivityLifecycleCallbacks lifecycleCallbacks;
        private OnBackInvokedCallback backCallback;
        private boolean keepScreenOnActive;
        private boolean currentLandscapeLayout;
        private boolean cleanedUp;

        DeskHudView(Activity activity, ViewGroup decor) {
            super(activity);
            this.activityRef = new WeakReference<>(activity);
            this.decorRef = new WeakReference<>(decor);
            this.prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);

            setId(OVERLAY_VIEW_ID);
            setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            setClickable(true);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setElevation(dp(activity, 40));
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

            setOnApplyWindowInsetsListener((v, insets) -> {
                int padH = dp(activity, 20);
                int padV = dp(activity, 16);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    );
                    v.setPadding(bars.left + padH, bars.top + padV, bars.right + padH, bars.bottom + padV);
                } else {
                    v.setPadding(
                            insets.getSystemWindowInsetLeft() + padH,
                            insets.getSystemWindowInsetTop() + padV,
                            insets.getSystemWindowInsetRight() + padH,
                            insets.getSystemWindowInsetBottom() + padV
                    );
                }
                return insets;
            });

            rebuildAdaptiveLayout(isLandscape(activity));

            addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    AppearanceController.addListener(themeRefresh);
                    ThemeHook.addPaletteListener(themeRefresh);
                    applyDynamicTheme();
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    AppearanceController.removeListener(themeRefresh);
                    ThemeHook.removePaletteListener(themeRefresh);
                    cleanup();
                }
            });
        }

        Activity hostActivity() {
            return activityRef.get();
        }

        boolean isKeepScreenOnOwned() {
            return keepScreenOnActive && !cleanedUp;
        }

        private static boolean isLandscape(Context context) {
            Configuration cfg = context.getResources().getConfiguration();
            if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) return true;
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            return dm.widthPixels > dm.heightPixels;
        }

        private void rebuildAdaptiveLayout(boolean landscape) {
            Activity activity = activityRef.get();
            if (activity == null) return;
            currentLandscapeLayout = landscape;
            removeAllViews();

            LinearLayout outer = new LinearLayout(activity);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));

            // Top bar: Title on the left + pinned Close button on the right
            LinearLayout topBar = new LinearLayout(activity);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams topBarParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            topBarParams.bottomMargin = dp(activity, 10);

            headerTitle = new TextView(activity);
            headerTitle.setText("Desk HUD");
            headerTitle.setTextSize(22f);
            headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
            SheetStyle.heading(headerTitle);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
            );
            titleLp.rightMargin = dp(activity, 12);
            topBar.addView(headerTitle, titleLp);

            closeButton = createHudButton(activity, "Close", this::dismiss);
            closeButton.setContentDescription("Close Desk HUD");
            topBar.addView(closeButton, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            outer.addView(topBar, topBarParams);

            // Second row: full-width 3-pill quick-action bar (Sleep timer, Charcoal floor, Pocket lock)
            LinearLayout actionRow = new LinearLayout(activity);
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams actionRowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            actionRowParams.bottomMargin = dp(activity, 14);

            sleepTimerPill = createCompactPillButton(activity, "Sleep: Off", () -> CustomSleepTimer.show());
            sleepTimerPill.setContentDescription("Sleep timer status and settings");
            LinearLayout.LayoutParams sleepLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            sleepLp.rightMargin = dp(activity, 8);
            actionRow.addView(sleepTimerPill, sleepLp);

            charcoalTogglePill = createCompactPillButton(activity, "Charcoal", this::toggleCharcoalFloor);
            charcoalTogglePill.setContentDescription("Toggle non-AMOLED charcoal dark surface");
            LinearLayout.LayoutParams charcoalLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            charcoalLp.rightMargin = dp(activity, 8);
            actionRow.addView(charcoalTogglePill, charcoalLp);

            pocketLockButton = createCompactPillButton(activity, "Pocket lock", () -> {
                Activity host = activityRef.get();
                if (host != null) PocketTouchLock.show(host);
            });
            pocketLockButton.setContentDescription("Activate Pocket lock");
            LinearLayout.LayoutParams pocketLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            actionRow.addView(pocketLockButton, pocketLp);

            outer.addView(actionRow, actionRowParams);

            // Adaptive body container
            ScrollView bodyScroll = new ScrollView(activity);
            bodyScroll.setFillViewport(true);
            bodyScroll.setVerticalScrollBarEnabled(false);
            LinearLayout.LayoutParams bodyScrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
            );

            contentContainer = new LinearLayout(activity);
            contentContainer.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            contentContainer.setGravity(Gravity.CENTER);
            contentContainer.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            // Clock card
            clockCard = new LinearLayout(activity);
            clockCard.setOrientation(LinearLayout.VERTICAL);
            clockCard.setGravity(Gravity.CENTER);
            int cardPad = dp(activity, landscape ? 24 : 22);
            clockCard.setPadding(cardPad, cardPad, cardPad, cardPad);

            Locale locale = Locale.getDefault();
            wallClock = new TextClock(activity);
            wallClock.setFormat12Hour(DateFormat.getBestDateTimePattern(locale, "hma"));
            wallClock.setFormat24Hour(DateFormat.getBestDateTimePattern(locale, "Hm"));
            wallClock.setTextSize(landscape ? 54f : 60f);
            wallClock.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            wallClock.setGravity(Gravity.CENTER);
            wallClock.setContentDescription("Current wall clock time");
            wallClock.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {}

                @Override
                public void afterTextChanged(Editable s) {
                    refreshSleepTimerPill();
                }
            });
            clockCard.addView(wallClock, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            dateClock = new TextClock(activity);
            String datePattern = DateFormat.getBestDateTimePattern(locale, "EEEMMMd");
            dateClock.setFormat12Hour(datePattern);
            dateClock.setFormat24Hour(datePattern);
            dateClock.setTextSize(16f);
            dateClock.setGravity(Gravity.CENTER);
            dateClock.setContentDescription("Current date");
            LinearLayout.LayoutParams dateLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            dateLp.topMargin = dp(activity, 6);
            clockCard.addView(dateClock, dateLp);

            // Now Playing + Transport card
            playerCard = new LinearLayout(activity);
            playerCard.setOrientation(LinearLayout.VERTICAL);
            playerCard.setGravity(Gravity.CENTER_VERTICAL);
            playerCard.setPadding(cardPad, cardPad, cardPad, cardPad);

            LinearLayout trackHeaderRow = new LinearLayout(activity);
            trackHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
            trackHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

            int artSize = dp(activity, landscape ? 88 : 96);
            albumArtView = new ImageView(activity);
            albumArtView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            albumArtView.setContentDescription("Current track album art");
            albumArtView.setClipToOutline(true);
            albumArtView.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(activity, 16));
                }
            });
            LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(artSize, artSize);
            artLp.rightMargin = dp(activity, 16);
            trackHeaderRow.addView(albumArtView, artLp);

            LinearLayout metaCol = new LinearLayout(activity);
            metaCol.setOrientation(LinearLayout.VERTICAL);
            metaCol.setLayoutParams(new LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
            ));

            trackTitleView = new TextView(activity);
            trackTitleView.setTextSize(20f);
            trackTitleView.setTypeface(Typeface.DEFAULT_BOLD);
            trackTitleView.setMaxLines(2);
            trackTitleView.setEllipsize(TextUtils.TruncateAt.END);
            metaCol.addView(trackTitleView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            trackArtistView = new TextView(activity);
            trackArtistView.setTextSize(15f);
            trackArtistView.setSingleLine(true);
            trackArtistView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams artistLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            artistLp.topMargin = dp(activity, 4);
            metaCol.addView(trackArtistView, artistLp);

            trackHeaderRow.addView(metaCol);
            LinearLayout.LayoutParams headerRowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            headerRowLp.bottomMargin = dp(activity, 18);
            playerCard.addView(trackHeaderRow, headerRowLp);

            // Transport controls row
            LinearLayout controlsRow = new LinearLayout(activity);
            controlsRow.setOrientation(LinearLayout.HORIZONTAL);
            controlsRow.setGravity(Gravity.CENTER);

            prevButton = createHudButton(activity, "Prev", this::skipPrevious);
            prevButton.setContentDescription("Previous track");
            LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            prevLp.rightMargin = dp(activity, 10);
            controlsRow.addView(prevButton, prevLp);

            playPauseButton = createHudButton(activity, "Play", this::togglePlayPause);
            playPauseButton.setContentDescription("Play or pause playback");
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
            playLp.rightMargin = dp(activity, 10);
            controlsRow.addView(playPauseButton, playLp);

            nextButton = createHudButton(activity, "Next", this::skipNext);
            nextButton.setContentDescription("Next track");
            LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            controlsRow.addView(nextButton, nextLp);

            playerCard.addView(controlsRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            if (landscape) {
                LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        0.44f
                );
                leftLp.rightMargin = dp(activity, 16);
                LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        0.56f
                );
                contentContainer.addView(clockCard, leftLp);
                contentContainer.addView(playerCard, rightLp);
            } else {
                LinearLayout.LayoutParams topCardLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                topCardLp.bottomMargin = dp(activity, 16);
                LinearLayout.LayoutParams bottomCardLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                contentContainer.addView(clockCard, topCardLp);
                contentContainer.addView(playerCard, bottomCardLp);
            }

            bodyScroll.addView(contentContainer);
            outer.addView(bodyScroll, bodyScrollLp);
            addView(outer);

            applyDynamicTheme();
            refreshAll();
        }

        private static Button createHudButton(Context context, String label, Runnable onClick) {
            Button b = new Button(context);
            b.setText(label);
            b.setAllCaps(false);
            b.setTextSize(13.5f);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            int minH = dp(context, 48);
            b.setMinHeight(minH);
            b.setMinimumHeight(minH);
            b.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
            b.setOnClickListener(v -> onClick.run());
            return b;
        }

        private static Button createCompactPillButton(Context context, String label, Runnable onClick) {
            Button b = createHudButton(context, label, onClick);
            b.setTextSize(12.5f);
            b.setPadding(dp(context, 6), dp(context, 8), dp(context, 6), dp(context, 8));
            return b;
        }

        private void toggleCharcoalFloor() {
            boolean next = !prefs.getBoolean(PREF_CHARCOAL_FLOOR, false);
            prefs.edit().putBoolean(PREF_CHARCOAL_FLOOR, next).apply();
            applyDynamicTheme();
        }

        private void applyDynamicTheme() {
            Activity activity = activityRef.get();
            if (activity == null || headerTitle == null) return;

            SheetColors colors = SheetColors.resolve(
                    ThemeHook.settingsPalette(),
                    AppearanceController.getActiveConfig()
            );
            boolean charcoal = prefs.getBoolean(PREF_CHARCOAL_FLOOR, false);

            int pageBg = charcoal
                    ? LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR
                    : LyricsPhase3Settings.enforceNonAmoledFloor(colors.page());
            int cardBg = charcoal
                    ? CHARCOAL_CARD_SURFACE
                    : LyricsPhase3Settings.enforceNonAmoledFloor(colors.surface());
            int cardStroke = charcoal
                    ? CHARCOAL_CARD_STROKE
                    : colors.line(cardBg);

            int pageText = ThemeContrast.ensure(
                    charcoal ? 0xFFF2F5F8 : colors.text(pageBg, colors.preferred()),
                    pageBg,
                    ThemeContrast.bestText(pageBg),
                    4.5
            );
            int cardPrimaryText = ThemeContrast.ensure(
                    charcoal ? 0xFFF2F5F8 : colors.text(cardBg, colors.preferred()),
                    cardBg,
                    ThemeContrast.bestText(cardBg),
                    4.5
            );
            int cardMutedText = ThemeContrast.ensure(
                    charcoal ? 0xFFBAC4CE : colors.text(cardBg, 0xFFBFCAC5),
                    cardBg,
                    ThemeContrast.bestText(cardBg),
                    4.5
            );
            int accentFill = colors.accent();
            int accentText = ThemeContrast.bestText(accentFill);
            int accentStroke = colors.line(accentFill);

            setBackgroundColor(pageBg);
            headerTitle.setTextColor(pageText);

            clockCard.setBackground(LayoutUi.surface(activity, cardBg, cardStroke, 24));
            playerCard.setBackground(LayoutUi.surface(activity, cardBg, cardStroke, 24));

            wallClock.setTextColor(cardPrimaryText);
            dateClock.setTextColor(cardMutedText);
            trackTitleView.setTextColor(cardPrimaryText);
            trackArtistView.setTextColor(cardMutedText);

            styleButton(activity, sleepTimerPill, cardBg, cardPrimaryText, cardStroke);
            int charcoalFill = charcoal ? colors.selected() : cardBg;
            int charcoalText = ThemeContrast.ensure(
                    colors.text(charcoalFill, colors.preferred()),
                    charcoalFill,
                    ThemeContrast.bestText(charcoalFill),
                    4.5
            );
            int charcoalStroke = charcoal
                    ? ThemeContrast.ensure(accentFill, charcoalFill, ThemeContrast.bestText(charcoalFill), 3.0)
                    : cardStroke;
            styleButton(activity, charcoalTogglePill, charcoalFill, charcoalText, charcoalStroke);
            charcoalTogglePill.setText(charcoal ? "Charcoal ✓" : "Charcoal");

            styleButton(activity, pocketLockButton, cardBg, cardPrimaryText, cardStroke);
            styleButton(activity, closeButton, cardBg, cardPrimaryText, cardStroke);
            styleButton(activity, prevButton, cardBg, cardPrimaryText, cardStroke);
            styleButton(activity, playPauseButton, accentFill, accentText, accentStroke);
            styleButton(activity, nextButton, cardBg, cardPrimaryText, cardStroke);

            if (albumArtView.getDrawable() instanceof PlaceholderArtDrawable) {
                albumArtView.setImageDrawable(new PlaceholderArtDrawable(cardStroke, cardMutedText));
            }
        }

        private static void styleButton(Context context, Button button, int fill, int textColor, int stroke) {
            if (button == null) return;
            button.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{(textColor & 0x00FFFFFF) | 0x88000000, textColor}
            ));
            button.setBackgroundTintList(null);
            int rippleColor = (textColor & 0x00FFFFFF) | 0x2E000000;
            button.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(rippleColor),
                    LayoutUi.surface(context, fill, stroke, 24),
                    null
            ));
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

            keepScreenOnActive = true;
            LyricsPhase3Settings.applyKeepScreenOn(activity, true);

            registerLifecycleObserver(activity);
            registerBackHandler(activity);
            References.registerPlayerStateListener(playerStateListener);
            bindMediaController();
            refreshAll();

            decor.addView(this);
            requestApplyInsets();
            requestFocus();
        }

        void refreshAll() {
            refreshPlaybackAndTimer();
            applyDynamicTheme();
        }

        private void refreshPlaybackAndTimer() {
            if (cleanedUp || trackTitleView == null) return;
            if (observedController == null && resolveActiveController() != null) {
                bindMediaController();
            }
            NowPlayingSnapshot snap = readNowPlayingSnapshot();
            trackTitleView.setText(snap.title);
            trackArtistView.setText(snap.artist);
            if (snap.albumArt != null && !snap.albumArt.isRecycled()) {
                albumArtView.setImageBitmap(snap.albumArt);
            } else if (!(albumArtView.getDrawable() instanceof PlaceholderArtDrawable)) {
                albumArtView.setImageDrawable(new PlaceholderArtDrawable(0xFF3A3F47, 0xFFBAC4CE));
            }
            playPauseButton.setText(snap.isPlaying ? "Pause" : "Play");
            playPauseButton.setContentDescription(snap.isPlaying ? "Pause playback" : "Resume playback");
            prevButton.setEnabled(snap.hasController);
            playPauseButton.setEnabled(snap.hasController);
            nextButton.setEnabled(snap.hasController);
            refreshSleepTimerPill();
        }

        private void refreshSleepTimerPill() {
            if (sleepTimerPill == null) return;
            String label = formatSleepTimerPillText(
                    CustomSleepTimer.activeDurationRemainingMs(),
                    CustomSleepTimer.activeTrackCountRemaining()
            );
            sleepTimerPill.setText(label);
            sleepTimerPill.setContentDescription(label + ", tap to configure sleep timer");
        }

        private void togglePlayPause() {
            MediaController mc = resolveActiveController();
            if (mc == null) return;
            try {
                NowPlayingSnapshot snap = readNowPlayingSnapshot();
                if (snap.isPlaying) {
                    mc.getTransportControls().pause();
                } else {
                    mc.getTransportControls().play();
                }
            } catch (Throwable ignored) {
            }
        }

        private void skipPrevious() {
            MediaController mc = resolveActiveController();
            if (mc == null) return;
            try {
                mc.getTransportControls().skipToPrevious();
            } catch (Throwable ignored) {
            }
        }

        private void skipNext() {
            MediaController mc = resolveActiveController();
            if (mc == null) return;
            try {
                mc.getTransportControls().skipToNext();
            } catch (Throwable ignored) {
            }
        }

        @Override
        protected void onConfigurationChanged(Configuration newConfig) {
            super.onConfigurationChanged(newConfig);
            Activity activity = activityRef.get();
            if (activity == null) return;
            boolean nextLandscape = newConfig != null
                    ? newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
                    : isLandscape(activity);
            if (nextLandscape != currentLandscapeLayout) {
                rebuildAdaptiveLayout(nextLandscape);
            }
        }

        @Override
        public void onWindowFocusChanged(boolean hasWindowFocus) {
            super.onWindowFocusChanged(hasWindowFocus);
            if (hasWindowFocus && !cleanedUp) {
                refreshPlaybackAndTimer();
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    dismiss();
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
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
            keepScreenOnActive = false;

            AppearanceController.removeListener(themeRefresh);
            ThemeHook.removePaletteListener(themeRefresh);
            References.unregisterPlayerStateListener(playerStateListener);
            unbindMediaController();

            Activity activity = activityRef.get();
            if (activity != null) {
                LyricsPhase3Settings.applyKeepScreenOn(activity, false);
                BeautifulLyricsHook.refreshKeepScreenOnState();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback != null) {
                    try {
                        activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
                    } catch (Throwable ignored) {
                    }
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
            if (activeHud.get() == this) {
                activeHud.clear();
            }
        }

        private void bindMediaController() {
            unbindMediaController();
            MediaController mc = resolveActiveController();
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
                    if (a == activityRef.get() && !cleanedUp) {
                        keepScreenOnActive = true;
                        LyricsPhase3Settings.applyKeepScreenOn(a, true);
                        bindMediaController();
                        refreshPlaybackAndTimer();
                    }
                }

                @Override
                public void onActivityPaused(Activity a) {
                    if (a == activityRef.get() && !cleanedUp) {
                        keepScreenOnActive = false;
                        LyricsPhase3Settings.applyKeepScreenOn(a, false);
                        unbindMediaController();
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
                OnBackInvokedCallback cb = this::dismiss;
                try {
                    activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                            OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb
                    );
                    backCallback = cb;
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final class PlaceholderArtDrawable extends Drawable {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PlaceholderArtDrawable(int bgColor, int fgColor) {
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor((bgColor & 0x00FFFFFF) | 0x44000000);
            fgPaint.setStyle(Paint.Style.STROKE);
            fgPaint.setStrokeWidth(5f);
            fgPaint.setColor(fgColor);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            canvas.drawRect(b, bgPaint);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.24f;
            canvas.drawCircle(cx, cy, r, fgPaint);
            canvas.drawCircle(cx, cy, r * 0.28f, fgPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            bgPaint.setAlpha(alpha);
            fgPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            bgPaint.setColorFilter(colorFilter);
            fgPaint.setColorFilter(colorFilter);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
