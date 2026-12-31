package com.lenerd46.spotifyplus.hooks;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.*;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.core.content.res.ResourcesCompat;
import com.google.android.flexbox.FlexDirection;
import com.google.android.flexbox.FlexWrap;
import com.google.android.flexbox.FlexboxLayout;
import com.google.android.flexbox.JustifyContent;
import com.google.gson.*;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.beautifullyrics.entities.*;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.*;
import com.lenerd46.spotifyplus.beautifullyrics.entities.interludes.InterludeVisual;
import com.lenerd46.spotifyplus.beautifullyrics.translation.*;
import com.lenerd46.spotifyplus.beautifullyrics.sync.*;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XposedBridge;
import okhttp3.*;
import org.jetbrains.annotations.NotNull;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class BeautifulLyricsHook extends SpotifyHook {

    private static final String LYRICS_ACTIVITY = "com.spotify.lyrics.fullscreenview.page.LyricsFullscreenPageActivity";
    private static BeautifulLyricsHook instance;
    public static boolean isSyncingLyrics() { return instance != null && instance.syncEditor != null; }
    public static boolean confirmCancelLyricsSync() {
        if (!isSyncingLyrics()) return false;
        instance.syncEditor.requestCancel(); return true;
    }
    private static Map<FlexboxLayout, List<SyncableVocals>> vocalGroups;
    private volatile boolean stop = false;
    private Thread mainLoop;
    private ImageView closeButton;
    private LinearLayout rightContainer;
    private Constructor<?> ctor = null;
    private Method seekMethod = null;
    private Object seekInstance = null;
    private volatile boolean isPlaying = true;
    private static final OkHttpClient SHARED_HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build();
    private static final android.util.LruCache<String, Bitmap> COVER_BITMAP_CACHE = new android.util.LruCache<>(20);
    private Choreographer.FrameCallback progressFrameCallback;
    private volatile android.media.session.MediaController syncMediaController;
    private LyricsSyncEditor syncEditor;
    private ImageView syncButton;
    private TextView syncOffsetChip;
    private GradientDrawable syncOffsetChipBg;
    private ImageView reportButton;
    private SpotifyTrack activeLyricsTrack;
    private Bitmap activeLyricsAlbumArt;
    private int activeLyricsAccentColor = LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR;
    private LyricsReportDialog reportDialog;
    private View syncHiddenContent;
    private JsonObject syncSource;
    private String lyricsProviderStatus = "";
    private LyricsOffsetStore.Owner timingOwner;
    private String mergeReport = "";
    private final Map<String, Long> firstRendered = new java.util.TreeMap<>();
    private android.app.AlertDialog lyricsProbeDialog;

    private void noteRendered(String field, double start) {
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG)
            firstRendered.merge(field, Math.round(start * 1000), Math::min);
    }
    private int oppositeGroups, backingGroups, providerTranslations, renderedRomanized;
    private long lyricsRecordingDuration;
    private boolean communitySynced;
    private final AtomicInteger translationSession = new AtomicInteger();
    private final List<TranslationBinding> translationBindings = new ArrayList<>();
    private final List<View> translationViews = new ArrayList<>();
    private LyricsTranslationService translationService;
    private ImageView translationButton;
    private boolean translationsReady;
    private LinearLayout translationLyricsContainer;
    private boolean translationUsesExperimentalScroll;

    private static final float SCROLL_POSITION_RATIO = 0.18f;
    private static final long LINE_ANIMATION_DELAY_MS = 25L;
    private static final long LINE_ANIMATION_DURATION_MS = 420L;

    private View experimentalTouchSurface;
    private View headerFadeAnchor;
    private TopFadeLayout embeddedLyricsViewport;
    private static final float HEADER_FADE_DISTANCE_DP = 96f;
    private static final float HEADER_FADE_MIN_ALPHA = 0.12f;
    private static final float HEADER_PIXEL_FADE_DP = 72f;

    private GestureDetector gestureDetector;
    private double targetScrollOffset = 0;
    private double contentHeight = 0;
    private double viewportHeight = 0;
    private boolean isUserInteracting = false;
    private boolean isFollowingPlayback = true;
    private View currentActiveLineView = null;
    private String currentLineSpacingMode = "default";

    private final Runnable finishLineScrollEffects = () -> {
        applyHeaderFadeToLines();
        applyLineFocusEffects();
    };

    private final Map<View, Integer> logicalLineTops = new HashMap<>();
    private final Map<View, Double> lineBaseOffsets = new HashMap<>();

    private final List<View> lineRoots = new ArrayList<>();
    private final List<View> scrollFollowers = new ArrayList<>();
    private final Map<View, Integer> lineIndex = new WeakHashMap<>();
    private int activeLineIndex = -1;

    private static final int BLUR_MAX_DISTANCE = 3;

    private static final float[] BLUR_LEVELS_DP = new float[]{
            0f,
            0.6f,
            1.4f,
            2f
    };

    private int lastAppliedActiveIndex = Integer.MIN_VALUE;
    private boolean lastBlurAllowed = true;
    private ValueAnimator inertiaAnimator;
    private WeakReference<Activity> lastHostActivity = new WeakReference<>(null);
    private Activity overlayActivity;
    private FrameLayout overlayHost;
    private FrameLayout backgroundContainer;
    private LinearLayout overlayLyricsContainer;
    private ImageView overlayCover;
    private TextView overlayTitle;
    private TextView overlayArtist;
    private ScrollView overlayScrollView;
    private LyricsBackgroundView animatedBackground;
    private View backgroundScrim;
    private LyricsSession activeLyricsSession;
    private Call activeSubmitterAvatarCall;
    private ExecutorService lyricsExecutor;
    private volatile String currentTrackUri;
    private volatile GeniusDialogSession geniusSession;
    private int previousStatusBarColor;
    private int previousNavigationBarColor;
    private int previousSystemUiVisibility;
    private boolean previousStatusBarContrastEnforced;
    private boolean previousNavigationBarContrastEnforced;
    private int previousLayoutInDisplayCutoutMode;
    private boolean previousEmbeddedFitsSystemWindows;
    private final Map<ViewGroup, Boolean> embeddedClipChildren = new LinkedHashMap<>();
    private final Map<ViewGroup, Boolean> embeddedClipToPadding = new LinkedHashMap<>();
    private boolean embeddedWindowAdjusted;
    private boolean dismissing;
    private OnBackInvokedCallback backCallback;
    private View underlyingContent;
    private int underlyingVisibility;
    private int underlyingAccessibility;
    private boolean underlyingSuspended;
    private boolean embeddedMode;
    private java.util.function.Consumer<Boolean> embeddedCloseRequest;
    private Runnable embeddedInteraction;
    private SensorManager proximitySensorManager;
    private SensorEventListener proximityListener;
    private volatile boolean isProximityNear = false;
    private volatile boolean activityResumed = true;

    public static android.media.session.MediaController getActiveMediaController() {
        BeautifulLyricsHook hook = instance;
        return hook != null ? hook.syncMediaController : null;
    }

    public static boolean isPlaybackActive() {
        BeautifulLyricsHook hook = instance;
        return hook != null && hook.isPlaying;
    }

    public static Bitmap getActiveAlbumArt() {
        BeautifulLyricsHook hook = instance;
        return hook != null ? hook.activeLyricsAlbumArt : null;
    }

    public static void refreshKeepScreenOnState() {
        BeautifulLyricsHook hook = instance;
        if (hook == null) return;
        new Handler(Looper.getMainLooper()).post(hook::reevaluateKeepScreenOn);
    }

    public static void showOverlay(Activity activity, boolean scrollToTop) {
        BeautifulLyricsHook hook = instance;
        if (hook == null) return;
        new Handler(Looper.getMainLooper()).post(() -> hook.openOverlay(activity, scrollToTop));
    }

    static void refreshLyrics(String uri) {
        new Handler(Looper.getMainLooper()).post(() -> {
            BeautifulLyricsHook hook = instance;
            if (hook == null || hook.overlayHost == null || hook.dismissing || hook.syncEditor != null
                    || hook.activeLyricsTrack == null || uri != null && !uri.equals(hook.currentTrackUri)) return;
            hook.loadTrack(hook.activeLyricsTrack);
        });
    }

    public static boolean isOverlayShowing(Activity activity) {
        BeautifulLyricsHook hook = instance;
        return hook != null && !hook.embeddedMode && hook.overlayHost != null && hook.overlayActivity == activity && !hook.dismissing;
    }

    public static boolean isOverlayAttached(Activity activity) {
        BeautifulLyricsHook hook = instance;
        return hook != null && !hook.embeddedMode && hook.overlayHost != null && hook.overlayActivity == activity;
    }

    public static boolean showEmbedded(Activity activity, ViewGroup parent, java.util.function.Consumer<Boolean> closeRequest, Runnable interaction) {
        BeautifulLyricsHook hook = instance;
        return hook != null && hook.openEmbedded(activity, parent, closeRequest, interaction);
    }

    public static void removeEmbedded(boolean animated) {
        BeautifulLyricsHook hook = instance;
        if(hook == null || !hook.embeddedMode || hook.overlayHost == null) return;
        hook.removeEmbeddedInternal(animated);
    }

    public static boolean isEmbeddedShowing() {
        BeautifulLyricsHook hook = instance;
        return hook != null && hook.embeddedMode && hook.overlayHost != null && !hook.dismissing;
    }

    public static ImageView getEmbeddedCover() {
        BeautifulLyricsHook hook = instance;
        return hook != null && hook.embeddedMode ? hook.overlayCover : null;
    }

    public static void setEmbeddedControlOcclusion(View control, boolean visible) {
        BeautifulLyricsHook hook = instance;
        if(hook != null) hook.updateEmbeddedControlOcclusion(control, visible);
    }

    @Override
    protected void hook() {
        instance = this;
        new LyricsSyncPlaybackSettings().init(lpparm, bridge);
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                if (!LYRICS_ACTIVITY.equals(activity.getClass().getName())) lastHostActivity = new WeakReference<>(activity);
                if (overlayActivity == activity && overlayHost != null && !dismissing) {
                    activityResumed = true;
                    reevaluateKeepScreenOn();
                }
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onPause", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (overlayActivity != param.thisObject) return;
                activityResumed = false;
                unregisterProximityGuard();
                LyricsPhase3Settings.applyKeepScreenOn((Activity) param.thisObject, false);
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onBackPressed", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (overlayHost == null || overlayActivity != param.thisObject || dismissing) return;
                param.setResult(null);
                if(embeddedMode) {
                    requestEmbeddedClose();
                    return;
                }
                dismissOverlay(true);
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if(overlayActivity != param.thisObject) return;
                if(embeddedMode && overlayHost != null) finishDismiss(overlayHost);
                else dismissOverlay(false);
            }
        });
        XposedHelpers.findAndHookMethod(LYRICS_ACTIVITY, lpparm.classLoader, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (com.lenerd46.spotifyplus.api2.Api2Runtime.isEnabled()) return;
                Activity lyricsActivity = (Activity) param.thisObject;
                Activity host = lastHostActivity.get();
                lyricsActivity.overridePendingTransition(0, 0);
                lyricsActivity.finish();
                if (host != null) showOverlay(host, true);
            }
        });

        try {
            var whateverThisClassEvenDoes = bridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                    .modifiers(Modifier.PUBLIC | Modifier.FINAL).interfaceCount(1).fields(FieldsMatcher.create()
                            .add(FieldMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL))
                            .add(FieldMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL).type(String.class))
                            .add(FieldMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                    .type(ArrayList.class))
                            .add(FieldMatcher.create().modifiers(Modifier.PUBLIC).type(Object.class))
                            .add(FieldMatcher.create().modifiers(Modifier.PUBLIC).type(Bundle.class)))));

            Method getStateMethod = bridge
                    .findMethod(FindMethod.create().searchInClass(whateverThisClassEvenDoes)
                            .matcher(MethodMatcher.create().name("getState")))
                    .get(0).getMethodInstance(lpparm.classLoader);
            XposedBridge.hookMethod(getStateMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    References.playerStateWrapper = new WeakReference<>(param.thisObject);
                }
            });
        } catch (Exception e) {
            XposedBridge.log(e);
        }

        try {

            // Class<?> playerStateChangedClass =
            // bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("PlayerStateChanged(trackUri="))).get(0).getInstance(lpparm.classLoader);
            // XposedHelpers.findAndHookConstructor("p.xb90", lpparm.classLoader,
            // String.class, boolean.class, boolean.class, boolean.class, boolean.class,
            // boolean.class, boolean.class, XposedHelpers.findClass("p.gqf",
            // lpparm.classLoader), new XC_MethodHook() {
            // protected void afterHookedMethod(MethodHookParam p) {
            //// XposedBridge.log("[SpotifyPlus] Object: " + p.thisObject.toString());
            // References.notifyTrackStateChanged(p.thisObject);
            // isPlaying = !XposedHelpers.getBooleanField(p.thisObject, "c");
            // }
            // });

            XposedHelpers.findAndHookMethod("android.media.session.MediaSession", lpparm.classLoader,
                    "setPlaybackState",
                    XposedHelpers.findClass("android.media.session.PlaybackState", lpparm.classLoader),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            PlaybackState playbackState = (PlaybackState) param.args[0];
                            if (playbackState == null)
                                return;

                            android.media.session.MediaController candidate =
                                    ((android.media.session.MediaSession) param.thisObject).getController();
                            if (candidate != null && !"com.spotify.music".equals(candidate.getPackageName())) {
                                return;
                            }
                            boolean nowPlaying = playbackState.getState() == PlaybackState.STATE_PLAYING;
                            boolean flipped = nowPlaying != isPlaying;
                            isPlaying = nowPlaying;
                            syncMediaController = candidate;
                            if (flipped && overlayHost != null && overlayActivity != null) {
                                Activity hostActivity = overlayActivity;
                                hostActivity.runOnUiThread(BeautifulLyricsHook.this::reevaluateKeepScreenOn);
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod("android.media.session.MediaSession", lpparm.classLoader,
                    "setMetadata",
                    MediaMetadata.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            android.media.session.MediaController candidate =
                                    ((android.media.session.MediaSession) param.thisObject).getController();
                            if (candidate != null && "com.spotify.music".equals(candidate.getPackageName())) {
                                syncMediaController = candidate;
                            }
                        }
                    });
        } catch (Exception e) {
            XposedBridge.log(e);
        }

        XposedHelpers.findAndHookMethod("com.spotify.player.model.AutoValue_PlayerState$Builder", lpparm.classLoader,
                "build", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        Object state = param.getResult();
                        References.playerState = new WeakReference<>(state);
                        References.notifyPlayerStateChanged(state);
                        // API-2 also uses this overlay; suppressing its updates leaves the
                        // previous song (and any Genius dialog) visible after playback changes.
                        try { handleTrackChange(); }
                        catch (Throwable error) { XposedBridge.log(error); }
                    }
                });

        try {
            var contextPlayerClasses = bridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                    .usingStrings("spotify.player.esperanto.proto.ContextPlayer", "SetOptions")));
            if (contextPlayerClasses.size() != 1) {
                XposedBridge.log("[SpotifyPlus] Legacy lyrics seek hook skipped: expected one ContextPlayer class, found " + contextPlayerClasses.size());
            } else {
                Class<?> contextPlayer = contextPlayerClasses.get(0).getInstance(lpparm.classLoader);
                var seekClasses = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL).interfaceCount(1)
                                .methodCount(3).fields(FieldsMatcher.create().count(3)
                                        .add(FieldMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL).type(contextPlayer))
                                        .add(FieldMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                                .type(boolean.class)))));
                if (seekClasses.size() != 1) {
                    XposedBridge.log("[SpotifyPlus] Legacy lyrics seek hook skipped: expected one compatible seek class, found " + seekClasses.size());
                } else {
                    Class<?> seek = seekClasses.get(0).getInstance(lpparm.classLoader);
                    XposedBridge.hookAllConstructors(seek, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            seekInstance = param.thisObject;
                        }
                    });
                }
            }
        } catch (Exception e) {
            XposedBridge.log(e);
        }

        try {
            var okHttp = bridge.findClass(
                    FindClass.create().matcher(ClassMatcher.create().usingStrings("method.isEmpty() == true",
                            " must not have a request body.", " must have a request body.")));
            if (okHttp.size() != 1) throw new IllegalStateException("Ambiguous HTTP request builder: " + okHttp);
            var requests = bridge.findMethod(FindMethod.create().searchInClass(okHttp)
                    .matcher(MethodMatcher.create().returnType(void.class)
                            .paramTypes(String.class, String.class)));
            if (requests.isEmpty()) throw new IllegalStateException("No OkHttp header writers found");
            for (var request : requests) XposedBridge.hookMethod(request.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    String headerName = (String) param.args[0];
                    String headerValue = (String) param.args[1];

                    if (headerName != null && headerName.equalsIgnoreCase("authorization") && headerValue != null
                            && headerValue.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        String token = headerValue.substring(7).trim();
                        if (token.isEmpty()) return;
                        String accessToken = References.accessToken;

                        if (accessToken != null && !accessToken.isEmpty() && accessToken.equals(token))
                            return;
                        References.accessToken = token;
                    } else if (headerName != null && headerName.equalsIgnoreCase("client-token")
                            && headerValue != null && !headerValue.isBlank()) {
                        References.clientToken = headerValue.trim();
                    }
                }
            });
        } catch (Exception e) {
            XposedBridge.log(e);
        }
    }

    private void openOverlay(Activity activity, boolean scrollToTop) {
        if (activity == null || activity.isFinishing() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed())) return;
        if (overlayHost != null && overlayActivity == activity && overlayHost.isAttachedToWindow()) {
            overlayHost.bringToFront();
            if (scrollToTop) scrollOverlayToTop();
            return;
        }
        if (overlayHost != null) dismissOverlay(false);
        SpotifyTrack track = References.getTrackTitle(lpparm, bridge);
        if (track == null) {
            Toast.makeText(activity, References.getString(R.string.ui_no_song_is_currently_playing), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            buildOverlay(activity);
            loadTrack(track);
            overlayHost.post(() -> {
                if (overlayHost == null) return;
                FrameLayout host = overlayHost;
                host.setTranslationY(host.getHeight());
                host.animate().translationY(0f).setDuration(320).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> suspendUnderlyingContent(host)).start();
            });
            XposedBridge.log("[SpotifyPlus] Opened Beautiful Lyrics overlay");
        } catch (Throwable t) {
            XposedBridge.log(t);
            dismissOverlay(false);
        }
    }

    private boolean openEmbedded(Activity activity, ViewGroup parent, java.util.function.Consumer<Boolean> closeRequest, Runnable interaction) {
        if(activity == null || parent == null || activity.isFinishing() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed())) return false;
        SpotifyTrack track = References.getTrackTitle(lpparm, bridge);
        if(track == null) {
            Toast.makeText(activity, References.getString(R.string.ui_no_song_is_currently_playing), Toast.LENGTH_SHORT).show();
            return false;
        }
        try {
            if(overlayHost != null) {
                if(embeddedMode) finishDismiss(overlayHost);
                else dismissOverlay(false);
            }
            embeddedMode = true;
            embeddedCloseRequest = closeRequest;
            embeddedInteraction = interaction;
            buildEmbedded(activity, parent);
            loadTrack(track);
            XposedBridge.log("[SpotifyPlus] Opened embedded Beautiful Lyrics page");
            return true;
        } catch(Throwable throwable) {
            XposedBridge.log(throwable);
            if(overlayHost != null) finishDismiss(overlayHost);
            return false;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildEmbedded(Activity activity, ViewGroup parent) {
        boolean landscape = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        int leftPaneWidth = landscape ? Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.39f) : 0;
        overlayActivity = activity;
        applyKeepScreenOnIfEnabled(activity);
        previousStatusBarColor = activity.getWindow().getStatusBarColor();
        previousNavigationBarColor = activity.getWindow().getNavigationBarColor();
        previousSystemUiVisibility = activity.getWindow().getDecorView().getSystemUiVisibility();
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            previousStatusBarContrastEnforced = activity.getWindow().isStatusBarContrastEnforced();
            previousNavigationBarContrastEnforced = activity.getWindow().isNavigationBarContrastEnforced();
        }
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams windowAttributes = activity.getWindow().getAttributes();
            previousLayoutInDisplayCutoutMode = windowAttributes.layoutInDisplayCutoutMode;
            windowAttributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            activity.getWindow().setAttributes(windowAttributes);
        }
        previousEmbeddedFitsSystemWindows = parent.getFitsSystemWindows();
        embeddedWindowAdjusted = true;
        activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
        activity.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.getWindow().setStatusBarContrastEnforced(false);
            activity.getWindow().setNavigationBarContrastEnforced(false);
        }
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.getWindow().setDecorFitsSystemWindows(false);
        activity.getWindow().getDecorView().setSystemUiVisibility(previousSystemUiVisibility | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        parent.setFitsSystemWindows(false);
        View clipView = parent;
        while(clipView instanceof ViewGroup) {
            ViewGroup clipGroup = (ViewGroup) clipView;
            embeddedClipChildren.put(clipGroup, clipGroup.getClipChildren());
            embeddedClipToPadding.put(clipGroup, clipGroup.getClipToPadding());
            clipGroup.setClipChildren(false);
            clipGroup.setClipToPadding(false);
            ViewParent clipParent = clipGroup.getParent();
            clipView = clipParent instanceof View ? (View) clipParent : null;
        }
        parent.requestApplyInsets();
        overlayHost = new InteractionFrameLayout(activity, () -> {
            Runnable interaction = embeddedInteraction;
            if(interaction != null) interaction.run();
        });
        int statusBarResource = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
        int statusBarHeight = statusBarResource == 0 ? 0 : activity.getResources().getDimensionPixelSize(statusBarResource);
        int navigationBarResource = activity.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        int navigationBarHeight = navigationBarResource == 0 ? 0 : activity.getResources().getDimensionPixelSize(navigationBarResource);
        overlayHost.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayHost.setTranslationY(-statusBarHeight);
        int initialBg = initialBackgroundColorFor(activity);
        overlayHost.setBackgroundColor(initialBg);
        overlayHost.setClickable(true);
        overlayHost.setFocusable(true);
        backgroundContainer = new FrameLayout(activity);
        backgroundContainer.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        backgroundContainer.setBackgroundColor(initialBg);
        overlayHost.addView(backgroundContainer);

        GridLayout grid = new GridLayout(activity);
        grid.setRowCount(2);
        grid.setColumnCount(1);
        FrameLayout.LayoutParams gridParams = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        if(landscape) gridParams.setMargins(leftPaneWidth, 0, 0, 0);
        grid.setLayoutParams(gridParams);
        if(landscape) grid.setPadding(dpToPx(16, activity), 0, dpToPx(24, activity), 0);
        grid.setClipChildren(true);
        grid.setClipToPadding(false);

        FrameLayout headerContainer = new FrameLayout(activity);
        GridLayout.LayoutParams headerParams = new GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(0));
        headerParams.width = GridLayout.LayoutParams.MATCH_PARENT;
        headerParams.height = GridLayout.LayoutParams.WRAP_CONTENT;
        headerContainer.setLayoutParams(headerParams);
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dpToPx(22, activity), dpToPx(landscape ? 18 : 36, activity), dpToPx(70, activity), dpToPx(landscape ? 8 : 18, activity));
        header.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        overlayCover = new ImageView(activity);
        int coverSize = dpToPx(landscape ? 228 : 56, activity);
        overlayCover.setLayoutParams(new LinearLayout.LayoutParams(coverSize, coverSize));
        overlayCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        overlayCover.setContentDescription(References.getString(R.string.ui_return_to_now_playing));
        overlayCover.setOnClickListener(view -> requestEmbeddedClose());
        LinearLayout titleAndArtist = new LinearLayout(activity);
        titleAndArtist.setOrientation(LinearLayout.VERTICAL);
        titleAndArtist.setPadding(dpToPx(landscape ? 0 : 12, activity), landscape ? dpToPx(14, activity) : 0, 0, 0);
        titleAndArtist.setLayoutParams(landscape ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT) : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overlayTitle = new TextView(activity);
        overlayTitle.setTextColor(Color.WHITE);
        overlayTitle.setTextSize(landscape ? 16f : 20f);
        overlayTitle.setSingleLine(true);
        overlayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overlayArtist = new TextView(activity);
        overlayArtist.setTextColor(Color.LTGRAY);
        overlayArtist.setTextSize(landscape ? 13f : 16f);
        overlayArtist.setSingleLine(true);
        overlayArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleAndArtist.addView(overlayTitle);
        titleAndArtist.addView(overlayArtist);
        if(landscape) {
            LinearLayout leftPanel = new LinearLayout(activity);
            leftPanel.setOrientation(LinearLayout.VERTICAL);
            leftPanel.setGravity(Gravity.CENTER);
            leftPanel.setPadding(dpToPx(24, activity), dpToPx(18, activity), dpToPx(18, activity), dpToPx(18, activity));
            leftPanel.setLayoutParams(new FrameLayout.LayoutParams(leftPaneWidth, FrameLayout.LayoutParams.MATCH_PARENT));
            overlayTitle.setGravity(Gravity.CENTER);
            overlayArtist.setGravity(Gravity.CENTER);
            leftPanel.addView(overlayCover);
            leftPanel.addView(titleAndArtist);
            overlayHost.addView(leftPanel);
        } else {
            header.addView(overlayCover);
            header.addView(titleAndArtist);
        }
        rightContainer = new LinearLayout(activity);
        rightContainer.setOrientation(LinearLayout.HORIZONTAL);
        rightContainer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams rightParams = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        rightParams.setMargins(0, dpToPx(8, activity), dpToPx(14, activity), 0);
        rightContainer.setLayoutParams(rightParams);
        translationButton = new ImageView(activity);
        translationButton.setImageDrawable(ResourcesCompat.getDrawable(References.modResources, R.drawable.translate, null));
        translationButton.setContentDescription(References.getString(R.string.ui_toggle_lyric_translations));
        translationButton.setVisibility(View.GONE);
        translationButton.setPadding(dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity));
        translationButton.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(48, activity), dpToPx(48, activity)));
        translationButton.setOnClickListener(view -> toggleTranslations(activity));
        rightContainer.addView(translationButton);
        headerContainer.addView(header);
        addSyncButton(activity);
        headerContainer.addView(rightContainer);
        headerFadeAnchor = headerContainer;
        ((InteractionFrameLayout) overlayHost).setHeader(headerContainer);

        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        TopFadeLayout fadeWrapper = new TopFadeLayout(activity, dpToPx((int) HEADER_PIXEL_FADE_DP, activity));
        GridLayout.LayoutParams scrollParams = new GridLayout.LayoutParams(GridLayout.spec(1), GridLayout.spec(0));
        scrollParams.width = GridLayout.LayoutParams.MATCH_PARENT;
        scrollParams.height = GridLayout.LayoutParams.MATCH_PARENT;
        fadeWrapper.setLayoutParams(scrollParams);
        fadeWrapper.setClipChildren(false);
        fadeWrapper.setClipToPadding(false);
        embeddedLyricsViewport = fadeWrapper;
        overlayLyricsContainer = new LinearLayout(activity);
        overlayLyricsContainer.setOrientation(LinearLayout.VERTICAL);
        if(prefs.getBoolean("experiment_scroll", true)) {
            overlayLyricsContainer.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dpToPx(40000, activity)));
            overlayLyricsContainer.setClipChildren(true);
            overlayLyricsContainer.setClipToPadding(false);
            fadeWrapper.addView(overlayLyricsContainer);
            setupGestureDetector(activity, fadeWrapper, overlayLyricsContainer);
            experimentalTouchSurface = fadeWrapper;
            overlayScrollView = null;
        } else {
            overlayScrollView = new ScrollView(activity);
            overlayScrollView.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            overlayScrollView.setClipToPadding(false);
            overlayScrollView.setClipChildren(false);
            overlayScrollView.setVerticalScrollBarEnabled(false);
            overlayLyricsContainer.setLayoutParams(new ScrollView.LayoutParams(ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
            overlayLyricsContainer.setClipToPadding(false);
            overlayLyricsContainer.setClipChildren(false);
            overlayScrollView.addView(overlayLyricsContainer);
            overlayScrollView.setOnScrollChangeListener((view, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                applyHeaderFadeToLines();
            });
            fadeWrapper.addView(overlayScrollView);
            experimentalTouchSurface = null;
        }
        grid.addView(headerContainer);
        grid.addView(fadeWrapper);
        overlayHost.addView(grid);
        parent.addView(overlayHost, 0, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayHost.setOnApplyWindowInsetsListener((view, insets) -> {
            view.post(() -> layoutEmbeddedEdgeToEdge(parent));
            return insets;
        });
        overlayHost.requestApplyInsets();
        parent.post(() -> layoutEmbeddedEdgeToEdge(parent));
        applyKeepScreenOnIfEnabled(activity);
    }

    private void layoutEmbeddedEdgeToEdge(ViewGroup parent) {
        if(!embeddedMode || overlayHost == null || overlayHost.getParent() != parent) return;
        View decor = overlayActivity == null ? null : overlayActivity.getWindow().getDecorView();
        if(decor == null || parent.getHeight() == 0 || decor.getHeight() == 0) return;
        int[] parentLocation = new int[2];
        int[] decorLocation = new int[2];
        parent.getLocationInWindow(parentLocation);
        decor.getLocationInWindow(decorLocation);
        int leftGap = Math.max(0, parentLocation[0] - decorLocation[0]);
        int rightGap = Math.max(0, decor.getWidth() - leftGap - parent.getWidth());
        int statusBarResource = parent.getResources().getIdentifier("status_bar_height", "dimen", "android");
        int statusBarHeight = statusBarResource == 0 ? 0 : parent.getResources().getDimensionPixelSize(statusBarResource);
        int topGap = Math.max(statusBarHeight, Math.max(0, parentLocation[1] - decorLocation[1]));
        int bottomGap = Math.max(0, decor.getHeight() - topGap - parent.getHeight());
        ViewGroup.LayoutParams params = overlayHost.getLayoutParams();
        params.width = parent.getWidth() + leftGap + rightGap;
        params.height = parent.getHeight() + topGap + bottomGap;
        overlayHost.setLayoutParams(params);
        overlayHost.setTranslationX(-leftGap);
        overlayHost.setTranslationY(-topGap);
    }

    private void updateEmbeddedControlOcclusion(View control, boolean visible) {
        TopFadeLayout viewport = embeddedLyricsViewport;
        if(!embeddedMode || viewport == null) return;
        if(!visible || control == null) {
            viewport.setBottomClipInset(0);
            return;
        }
        viewport.post(() -> {
            if(!embeddedMode || embeddedLyricsViewport != viewport || !control.isAttachedToWindow()) return;
            int[] viewportLocation = new int[2];
            int[] controlLocation = new int[2];
            viewport.getLocationInWindow(viewportLocation);
            control.getLocationInWindow(controlLocation);
            if(controlLocation[0] + control.getWidth() <= viewportLocation[0] || controlLocation[0] >= viewportLocation[0] + viewport.getWidth()) {
                viewport.setBottomClipInset(0);
                return;
            }
            int clipMargin = Math.round(12f * viewport.getResources().getDisplayMetrics().density);
            int clipBottom = Math.max(0, viewport.getHeight() - (controlLocation[1] - viewportLocation[1] - clipMargin));
            viewport.setBottomClipInset(clipBottom);
        });
    }

    private void requestEmbeddedClose() {
        dismissOverlay(true);
    }

    private void removeEmbeddedInternal(boolean animated) {
        unregisterProximityGuard();
        if(overlayHost == null || (animated && dismissing)) return;
        closeGeniusSession();
        dismissing = true;
        FrameLayout host = overlayHost;
        host.animate().cancel();
        if(animated && host.isAttachedToWindow()) host.animate().alpha(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> finishDismiss(host)).start();
        else finishDismiss(host);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildOverlay(Activity activity) {
        overlayActivity = activity;
        applyKeepScreenOnIfEnabled(activity);
        previousStatusBarColor = activity.getWindow().getStatusBarColor();
        activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        underlyingContent = activity.findViewById(android.R.id.content);
        if (underlyingContent != null) {
            underlyingVisibility = underlyingContent.getVisibility();
            underlyingAccessibility = underlyingContent.getImportantForAccessibility();
        }
        overlayHost = new FrameLayout(activity);
        overlayHost.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int initialBg = initialBackgroundColorFor(activity);
        overlayHost.setBackgroundColor(initialBg);
        overlayHost.setClickable(true);
        overlayHost.setFocusable(true);
        overlayHost.setElevation(dpToPx(32, activity));
        backgroundContainer = new FrameLayout(activity);
        backgroundContainer.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        backgroundContainer.setBackgroundColor(initialBg);
        overlayHost.addView(backgroundContainer);

        GridLayout grid = new GridLayout(activity);
        grid.setRowCount(2);
        grid.setColumnCount(1);
        grid.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        grid.setClipChildren(true);
        grid.setClipToPadding(false);

        FrameLayout headerContainer = new FrameLayout(activity);
        GridLayout.LayoutParams headerParams = new GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(0));
        headerParams.width = GridLayout.LayoutParams.MATCH_PARENT;
        headerParams.height = GridLayout.LayoutParams.WRAP_CONTENT;
        headerContainer.setLayoutParams(headerParams);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dpToPx(22, activity), dpToPx(36, activity), dpToPx(116, activity), dpToPx(18, activity));
        header.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        overlayCover = new ImageView(activity);
        int coverSize = dpToPx(56, activity);
        overlayCover.setLayoutParams(new LinearLayout.LayoutParams(coverSize, coverSize));
        overlayCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout titleAndArtist = new LinearLayout(activity);
        titleAndArtist.setOrientation(LinearLayout.VERTICAL);
        titleAndArtist.setPadding(dpToPx(12, activity), 0, 0, 0);
        titleAndArtist.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overlayTitle = new TextView(activity);
        overlayTitle.setTextColor(Color.WHITE);
        overlayTitle.setTextSize(20f);
        overlayTitle.setSingleLine(true);
        overlayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overlayArtist = new TextView(activity);
        overlayArtist.setTextColor(Color.LTGRAY);
        overlayArtist.setTextSize(16f);
        overlayArtist.setSingleLine(true);
        overlayArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleAndArtist.addView(overlayTitle);
        titleAndArtist.addView(overlayArtist);
        header.addView(overlayCover);
        header.addView(titleAndArtist);

        rightContainer = new LinearLayout(activity);
        rightContainer.setOrientation(LinearLayout.HORIZONTAL);
        rightContainer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams rightParams = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        rightParams.setMargins(0, dpToPx(8, activity), dpToPx(14, activity), 0);
        rightContainer.setLayoutParams(rightParams);
        translationButton = new ImageView(activity);
        translationButton.setImageDrawable(ResourcesCompat.getDrawable(References.modResources, R.drawable.translate, null));
        translationButton.setContentDescription(References.getString(R.string.ui_toggle_lyric_translations));
        translationButton.setVisibility(View.GONE);
        translationButton.setPadding(dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity));
        translationButton.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(48, activity), dpToPx(48, activity)));
        translationButton.setOnClickListener(v -> toggleTranslations(activity));
        closeButton = new ImageView(activity);
        closeButton.setImageDrawable(createChevronDownIcon(activity));
        closeButton.setContentDescription(References.getString(R.string.ui_close_lyrics));
        closeButton.setPadding(dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity));
        closeButton.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(48, activity), dpToPx(48, activity)));
        closeButton.setOnClickListener(v -> dismissOverlay(true));
        rightContainer.addView(translationButton);
        rightContainer.addView(closeButton);
        addSyncButton(activity);
        headerContainer.addView(header);
        headerContainer.addView(rightContainer);
        headerFadeAnchor = headerContainer;
        View.OnTouchListener dragListener = new HeaderDragDismissListener();
        header.setOnTouchListener(dragListener);
        headerContainer.setOnTouchListener(dragListener);

        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        int fadePx = dpToPx((int) HEADER_PIXEL_FADE_DP, activity);
        TopFadeLayout fadeWrapper = new TopFadeLayout(activity, fadePx);
        GridLayout.LayoutParams scrollParams = new GridLayout.LayoutParams(GridLayout.spec(1), GridLayout.spec(0));
        scrollParams.width = GridLayout.LayoutParams.MATCH_PARENT;
        scrollParams.height = GridLayout.LayoutParams.MATCH_PARENT;
        fadeWrapper.setLayoutParams(scrollParams);
        fadeWrapper.setClipChildren(false);
        fadeWrapper.setClipToPadding(false);
        overlayLyricsContainer = new LinearLayout(activity);
        overlayLyricsContainer.setOrientation(LinearLayout.VERTICAL);
        if (prefs.getBoolean("experiment_scroll", true)) {
            overlayLyricsContainer.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dpToPx(40000, activity)));
            overlayLyricsContainer.setClipChildren(true);
            overlayLyricsContainer.setClipToPadding(false);
            fadeWrapper.addView(overlayLyricsContainer);
            setupGestureDetector(activity, fadeWrapper, overlayLyricsContainer);
            experimentalTouchSurface = fadeWrapper;
            overlayScrollView = null;
        } else {
            overlayScrollView = new ScrollView(activity);
            overlayScrollView.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            overlayScrollView.setClipToPadding(false);
            overlayScrollView.setClipChildren(false);
            overlayScrollView.setVerticalScrollBarEnabled(false);
            overlayLyricsContainer.setLayoutParams(new ScrollView.LayoutParams(ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
            overlayLyricsContainer.setClipToPadding(false);
            overlayLyricsContainer.setClipChildren(false);
            overlayScrollView.addView(overlayLyricsContainer);
            overlayScrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> applyHeaderFadeToLines());
            fadeWrapper.addView(overlayScrollView);
            experimentalTouchSurface = null;
        }
        grid.addView(headerContainer);
        grid.addView(fadeWrapper);
        overlayHost.addView(grid);
        decor.addView(overlayHost);
        registerBackCallback(activity);
        applyKeepScreenOnIfEnabled(activity);
    }

    private void addSyncButton(Activity activity) {
        syncButton = new ImageView(activity);
        syncButton.setImageDrawable(ResourcesCompat.getDrawable(References.modResources, R.drawable.sync_lyrics, null));
        syncButton.setContentDescription(References.getString(R.string.ui_sync_lyrics_word_by_word));
        syncButton.setPadding(dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity));
        syncButton.setVisibility(View.GONE);
        syncButton.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(48, activity), dpToPx(48, activity)));
        syncButton.setOnClickListener(v -> startLyricsSync());
        rightContainer.addView(syncButton, 0);
        reportButton = new ImageView(activity);
        reportButton.setImageDrawable(ResourcesCompat.getDrawable(References.modResources, R.drawable.report, null));
        reportButton.setContentDescription(References.getString(R.string.ui_report_community_lyrics));
        reportButton.setPadding(dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity), dpToPx(12, activity));
        reportButton.setVisibility(View.GONE);
        reportButton.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(48, activity), dpToPx(48, activity)));
        reportButton.setOnClickListener(v -> reportLyrics());
        rightContainer.addView(reportButton, 0);
        addSyncOffsetChip(activity);
        rightContainer.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!(view.getParent() instanceof FrameLayout)) return;
            View header = ((FrameLayout) view.getParent()).getChildAt(0);
            int padding = right - left + dpToPx(28, activity);
            if (header != view && header.getPaddingRight() != padding) header.setPadding(header.getPaddingLeft(), header.getPaddingTop(), padding, header.getPaddingBottom());
        });
    }

    private void startLyricsSync() {
        if (syncEditor != null || syncSource == null || overlayActivity == null) return;
        SpotifyTrack track = References.getTrackTitle(lpparm, bridge);
        if (track == null || !Objects.equals(track.uri, currentTrackUri)) return;
        JsonObject source = syncSource.deepCopy();
        try {
            double lyricsEnd = source.has("EndTime") ? source.get("EndTime").getAsDouble() : 0;
            LyricsSyncPlayer player = new LyricsSyncPlayer(syncMediaController, track.duration, lyricsEnd);
            LyricsSyncEditor editor = new LyricsSyncEditor(overlayActivity, source,
                    track.uri.substring(track.uri.lastIndexOf(':') + 1), player, new LyricsSyncEditor.Host() {
                public void cancel() { restoreSyncLyrics(track, source); }
                public void saved(JsonObject lyrics) { restoreSyncLyrics(track, lyrics); }
            }, getConfiguredFontSizeSp(currentLineSpacingMode), getConfiguredLineSpacingDp(currentLineSpacingMode), backgroundContainer);
            clearTrackResources();
            syncEditor = editor;
            if (embeddedInteraction != null) embeddedInteraction.run();
            translationButton.setVisibility(View.GONE);
            syncHiddenContent = overlayScrollView != null ? overlayScrollView : overlayLyricsContainer;
            FrameLayout viewport = (FrameLayout) syncHiddenContent.getParent();
            syncHiddenContent.setVisibility(View.GONE);
            viewport.addView(editor, new FrameLayout.LayoutParams(-1, -1));
            if (viewport instanceof TopFadeLayout) ((TopFadeLayout) viewport).setAuthoring(true);
            if (headerFadeAnchor != null) headerFadeAnchor.setAlpha(1f);
            editor.post(editor::showHelpIfNeeded);
        } catch (Exception e) {
            removeSyncEditor();
            XposedBridge.log(e);
            Toast.makeText(overlayActivity, e.getMessage() == null ? References.getString(R.string.ui_could_not_open_lyrics_sync) : e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void reportLyrics() {
        if (!communitySynced || overlayActivity == null || (reportDialog != null && reportDialog.isShowing())) return;
        SpotifyTrack track = References.getTrackTitle(lpparm, bridge);
        if (track == null || !Objects.equals(track.uri, currentTrackUri)) return;

        if (embeddedInteraction != null) embeddedInteraction.run();
        reportDialog = new LyricsReportDialog(overlayActivity, track.uri.substring(track.uri.lastIndexOf(':') + 1), backgroundContainer, overlayScrollView != null ? overlayScrollView : overlayLyricsContainer);
        reportDialog.show();
    }

    private void removeSyncEditor() {
        if (syncEditor != null) {
            syncEditor.dispose();
            ViewParent parent = syncEditor.getParent();
            if (parent instanceof TopFadeLayout) ((TopFadeLayout) parent).setAuthoring(false);
            if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(syncEditor);
            syncEditor = null;
        }
        if (syncHiddenContent != null) syncHiddenContent.setVisibility(View.VISIBLE);
        syncHiddenContent = null;
    }

    private void restoreSyncLyrics(SpotifyTrack track, JsonObject json) {
        if (overlayActivity == null || !Objects.equals(track.uri, currentTrackUri)) return;
        clearTrackResources(); stop = false; scrollOverlayToTop(); overlayLyricsContainer.removeAllViews();
        SpotifyTrack current = References.getTrackTitle(lpparm, bridge);
        SpotifyTrack displayTrack = current != null && Objects.equals(current.uri, track.uri) ? current : track;
        String writers = json.has("SongWriters") ? json.getAsJsonArray("SongWriters").asList().stream().map(JsonElement::getAsString).collect(Collectors.joining(", ")) : "";
        LyricsSubmitter submitter = parseLyricsSubmitter(json.get("SubmittedBy"));
        updateSyncAvailability(json);
        ProviderLyrics provider = new ProviderLyrics();
        if ("Syllable".equals(json.get("Type").getAsString())) {
            communitySynced = json.has("Community") && json.get("Community").getAsBoolean();
            if (reportButton != null) reportButton.setVisibility(communitySynced ? View.VISIBLE : View.GONE);
            provider.syllableLyrics = new Gson().fromJson(json, SyllableSyncedLyrics.class);
            TransformedLyrics transformed = LyricUtilities.transformLyrics(provider, overlayActivity);
            renderSyllableLyrics(overlayActivity, transformed, overlayLyricsContainer, displayTrack, writers, submitter);
            beginTranslations(overlayActivity, transformed, overlayLyricsContainer, translationSession.get());
        } else {
            provider.lineLyrics = new Gson().fromJson(json, LineSyncedLyrics.class);
            TransformedLyrics transformed = LyricUtilities.transformLyrics(provider, overlayActivity);
            renderLineLyrics(overlayActivity, transformed, overlayLyricsContainer, displayTrack, writers);
            beginTranslations(overlayActivity, transformed, overlayLyricsContainer, translationSession.get());
        }
    }

    private void updateSyncAvailability(JsonObject lyrics) {
        syncSource = WordTimedLyrics.canSync(lyrics) ? lyrics : null;
        if (syncButton != null) syncButton.setVisibility(syncSource == null ? View.GONE : View.VISIBLE);
    }

    private void loadTrack(SpotifyTrack track) {
        if (overlayHost == null || overlayActivity == null || track == null) return;
        clearTrackResources();
        int session = translationSession.incrementAndGet();
        currentTrackUri = track.uri;
        timingOwner = null;
        activeLyricsTrack = track;
        updateSyncOffsetChip();
        stop = false;
        lastUpdatedAt = 0;
        lastTimestamp = 0;
        targetScrollOffset = 0;
        overlayTitle.setText(track.title);
        overlayArtist.setText(track.artist);
        overlayCover.setImageDrawable(null);
        overlayLyricsContainer.removeAllViews();
        translationButton.setVisibility(View.GONE);
        scrollOverlayToTop();
        renderLyrics(overlayActivity, track, overlayLyricsContainer, overlayCover, session);
    }

    private void handleTrackChange() {
        Activity activity = overlayActivity;
        if (activity == null || overlayHost == null) return;
        SpotifyTrack track = References.getTrackTitle(lpparm, bridge);
        GeniusDialogSession previous = geniusSession;
        if (track == null || Objects.equals(track.uri, currentTrackUri)) return;
        if (previous != null) previous.invalidate();
        activity.runOnUiThread(() -> {
            if (previous != null && geniusSession == previous) closeGeniusSession();
            if (overlayHost == null || overlayActivity != activity) return;
            // A newer player state may have arrived while this callback was queued.
            SpotifyTrack latest = References.getTrackTitle(lpparm, bridge);
            if (latest == null || Objects.equals(latest.uri, currentTrackUri)) return;
            loadTrack(latest);
        });
    }

    private boolean isOverlaySessionActive(Activity activity, SpotifyTrack track, int session) {
        return overlayHost != null && !dismissing && overlayActivity == activity && session == translationSession.get() && Objects.equals(currentTrackUri, track.uri);
    }

    private void showNoLyrics(Activity activity, SpotifyTrack track, int session, String reason) {
        showNoLyrics(activity, track, session, reason, false);
    }

    private void showNoLyrics(Activity activity, SpotifyTrack track, int session, String reason, boolean retryable) {
        XposedBridge.log("[SpotifyPlus] Lyrics unavailable: " + reason);
        activity.runOnUiThread(() -> {
            if (!isOverlaySessionActive(activity, track, session)) return;
            updateSyncAvailability(null);
            lyricsProviderStatus = reason.isEmpty() ? "Lyrics unavailable" : "Lyrics unavailable · " + reason;
            overlayLyricsContainer.removeAllViews();
            TextView message = new TextView(activity);
            message.setTextColor(android.graphics.Color.WHITE);
            message.setTextSize(18);
            message.setPadding(dpToPx(24, activity), dpToPx(24, activity), dpToPx(24, activity), dpToPx(12, activity));
            message.setText(References.getString(retryable
                    ? R.string.ui_lyrics_connection_error : R.string.ui_no_lyrics_found_for_this_song));
            if (reason.startsWith(WordTimedLyrics.LRCLIB) || reason.startsWith(WordTimedLyrics.LYRICS_PLUS)
                    || reason.startsWith("No matching ") || reason.startsWith("No local timing")) message.setText(reason);
            boolean instrumental = LyricsVersions.INSTRUMENTAL_MESSAGE.equals(reason);
            if (instrumental || ImportedLyrics.UNAVAILABLE.equals(reason)) message.setText(reason);
            overlayLyricsContainer.addView(message);
            if (instrumental) {
                Button restore = new Button(activity);
                restore.setText("Undo instrumental mark");
                restore.setOnClickListener(view -> {
                    if (!isOverlaySessionActive(activity, track, session)) return;
                    LyricsVersions.mark(activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE),
                            track.uri.substring(track.uri.lastIndexOf(':') + 1), false);
                    WordTimedLyrics.providerChanged(track.uri);
                });
                overlayLyricsContainer.addView(restore);
            } else if (retryable) {
                android.widget.Button retry = new android.widget.Button(activity);
                retry.setText(References.getString(R.string.ui_lyrics_retry));
                retry.setOnClickListener(view -> {
                    if (!isOverlaySessionActive(activity, track, session)) return;
                    WordTimedLyrics.providerChanged(track.uri);
                });
                overlayLyricsContainer.addView(retry);
            }
        });
    }

    private void scrollOverlayToTop() {
        if (overlayScrollView != null) overlayScrollView.scrollTo(0, 0);
        if (overlayLyricsContainer != null && experimentalTouchSurface != null) applyImmediateScrollOffset(overlayLyricsContainer, 0);
    }

    private void dismissOverlay(boolean animated) {
        if (overlayHost == null || (animated && dismissing)) return;
        if (syncEditor != null) { syncEditor.requestCancel(); return; }
        GeniusDialogSession.dispatchDismiss(embeddedMode, animated, this::closeGeniusSession, embeddedCloseRequest,
                () -> overlayHost != null && (!animated || !dismissing),
                () -> removeEmbeddedInternal(animated),
                () -> {
                    dismissing = true;
                    FrameLayout host = overlayHost;
                    host.animate().cancel();
                    resumeUnderlyingContent();
                    if (animated && host.isAttachedToWindow()) {
                        float destination = Math.max(host.getHeight(), host.getResources().getDisplayMetrics().heightPixels);
                        host.animate().translationY(destination).alpha(0.92f).setDuration(260).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> finishDismiss(host)).start();
                    } else {
                        finishDismiss(host);
                    }
                });
    }

    private void finishDismiss(FrameLayout host) {
        unregisterProximityGuard();
        host.animate().cancel();
        if (overlayHost != host) {
            ViewParent staleParent = host.getParent();
            if (staleParent instanceof ViewGroup) ((ViewGroup) staleParent).removeView(host);
            return;
        }
        Activity activity = overlayActivity;
        boolean wasEmbedded = embeddedMode;
        ViewParent hostParent = host.getParent();
        clearTrackResources();
        if(!wasEmbedded) unregisterBackCallback(activity);
        if(hostParent instanceof ViewGroup) ((ViewGroup) hostParent).removeView(host);
        if(activity != null && !activity.isFinishing() && (!wasEmbedded || embeddedWindowAdjusted)) activity.getWindow().setStatusBarColor(previousStatusBarColor);
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing()) activity.getWindow().setNavigationBarColor(previousNavigationBarColor);
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) activity.getWindow().setStatusBarContrastEnforced(previousStatusBarContrastEnforced);
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) activity.getWindow().setNavigationBarContrastEnforced(previousNavigationBarContrastEnforced);
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams windowAttributes = activity.getWindow().getAttributes();
            windowAttributes.layoutInDisplayCutoutMode = previousLayoutInDisplayCutoutMode;
            activity.getWindow().setAttributes(windowAttributes);
        }
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.getWindow().setDecorFitsSystemWindows(true);
        if(wasEmbedded && embeddedWindowAdjusted && activity != null && !activity.isFinishing()) activity.getWindow().getDecorView().setSystemUiVisibility(previousSystemUiVisibility);
        if(wasEmbedded && embeddedWindowAdjusted && hostParent instanceof ViewGroup) {
            ((ViewGroup) hostParent).setFitsSystemWindows(previousEmbeddedFitsSystemWindows);
            ((ViewGroup) hostParent).requestApplyInsets();
        }
        if(wasEmbedded && embeddedWindowAdjusted) {
            for(Map.Entry<ViewGroup, Boolean> entry : embeddedClipChildren.entrySet()) entry.getKey().setClipChildren(entry.getValue());
            for(Map.Entry<ViewGroup, Boolean> entry : embeddedClipToPadding.entrySet()) entry.getKey().setClipToPadding(entry.getValue());
            embeddedClipChildren.clear();
            embeddedClipToPadding.clear();
        }
        if(!wasEmbedded && activity != null && activity.getWindow() != null) {
            com.lenerd46.spotifyplus.features.GlassStyle.unregisterOpaqueOverlay(activity.getWindow().getDecorView(), host);
        }
        overlayHost = null;
        backgroundContainer = null;
        overlayLyricsContainer = null;
        overlayCover = null;
        overlayTitle = null;
        overlayArtist = null;
        overlayScrollView = null;
        animatedBackground = null;
        backgroundScrim = null;
        overlayActivity = null;
        LyricsPhase3Settings.applyKeepScreenOn(activity, false);
        syncOffsetChip = null;
        syncOffsetChipBg = null;
        activeLyricsTrack = null;
        activeLyricsAlbumArt = null;
        activeLyricsAccentColor = LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR;
        currentTrackUri = null;
        headerFadeAnchor = null;
        experimentalTouchSurface = null;
        embeddedLyricsViewport = null;
        underlyingContent = null;
        underlyingSuspended = false;
        embeddedMode = false;
        embeddedCloseRequest = null;
        embeddedInteraction = null;
        embeddedWindowAdjusted = false;
        dismissing = false;
    }

    private void suspendUnderlyingContent(FrameLayout host) {
        if (overlayHost != host || dismissing || underlyingContent == null || underlyingContent == overlayHost) return;
        underlyingContent.setVisibility(View.INVISIBLE);
        underlyingContent.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        underlyingSuspended = true;
        if (!embeddedMode && overlayActivity != null && overlayActivity.getWindow() != null) {
            com.lenerd46.spotifyplus.features.GlassStyle.registerOpaqueOverlay(overlayActivity.getWindow().getDecorView(), host);
        }
    }

    private void resumeUnderlyingContent() {
        if (!underlyingSuspended || underlyingContent == null) return;
        underlyingContent.setVisibility(underlyingVisibility);
        underlyingContent.setImportantForAccessibility(underlyingAccessibility);
        underlyingSuspended = false;
        if (!embeddedMode && overlayActivity != null && overlayActivity.getWindow() != null && overlayHost != null) {
            com.lenerd46.spotifyplus.features.GlassStyle.unregisterOpaqueOverlay(overlayActivity.getWindow().getDecorView(), overlayHost);
        }
    }

    private void closeGeniusSession() {
        if (geniusSession != null) {
            geniusSession.close();
            geniusSession = null;
        }
    }

    private void clearTrackResources() {
        closeGeniusSession();
        removeSyncEditor();
        updateSyncAvailability(null);
        lyricsProviderStatus = "";
        mergeReport = "";
        if (lyricsProbeDialog != null) lyricsProbeDialog.dismiss();
        lyricsProbeDialog = null;
        firstRendered.clear();
        oppositeGroups = backingGroups = providerTranslations = 0;
        lyricsRecordingDuration = 0;
        communitySynced = false;
        if (reportDialog != null) reportDialog.dispose();
        reportDialog = null;
        if (reportButton != null) reportButton.setVisibility(View.GONE);
        stop = true;
        if (progressFrameCallback != null) {
            Choreographer.getInstance().removeFrameCallback(progressFrameCallback);
            progressFrameCallback = null;
        }
        translationSession.incrementAndGet();
        if (mainLoop != null) mainLoop.interrupt();
        mainLoop = null;
        if (activeLyricsSession != null) activeLyricsSession.close();
        activeLyricsSession = null;
        if (activeSubmitterAvatarCall != null) activeSubmitterAvatarCall.cancel();
        activeSubmitterAvatarCall = null;
        if (lyricsExecutor != null) lyricsExecutor.shutdownNow();
        lyricsExecutor = null;
        cancelTranslationRequests();
        translationBindings.clear();
        translationViews.clear();
        translationsReady = false;
        translationLyricsContainer = null;
        vocalGroups = null;
        if(overlayLyricsContainer != null) overlayLyricsContainer.removeCallbacks(finishLineScrollEffects);
        logicalLineTops.clear();
        lineBaseOffsets.clear();
        for(View line : lineRoots) line.animate().cancel();
        for(View follower : scrollFollowers) follower.animate().cancel();
        lineRoots.clear();
        scrollFollowers.clear();
        lineIndex.clear();
        currentActiveLineView = null;
        activeLineIndex = -1;
        lastAppliedActiveIndex = Integer.MIN_VALUE;
        if (inertiaAnimator != null) inertiaAnimator.cancel();
        inertiaAnimator = null;
        if (lyricsScrollAnimator != null) lyricsScrollAnimator.cancel();
    }

    private void registerBackCallback(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        backCallback = () -> dismissOverlay(true);
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCallback);
    }

    private void unregisterBackCallback(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || activity == null || backCallback == null) return;
        try {
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        } catch (Throwable ignored) {
        }
        backCallback = null;
    }

    private final class HeaderDragDismissListener implements View.OnTouchListener {
        private float downY;
        private boolean dragging;
        private VelocityTracker velocityTracker;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (overlayHost == null || dismissing) return false;
            if (syncEditor != null) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = event.getRawY();
                    dragging = false;
                    velocityTracker = VelocityTracker.obtain();
                    velocityTracker.addMovement(event);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    velocityTracker.addMovement(event);
                    float distance = Math.max(0f, event.getRawY() - downY);
                    if (!dragging && distance > ViewConfiguration.get(view.getContext()).getScaledTouchSlop()) dragging = true;
                    if (dragging) {
                        resumeUnderlyingContent();
                        overlayHost.setTranslationY(distance);
                        overlayHost.setAlpha(1f - Math.min(0.12f, distance / Math.max(1f, overlayHost.getHeight()) * 0.12f));
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    velocityTracker.addMovement(event);
                    velocityTracker.computeCurrentVelocity(1000);
                    float velocityY = velocityTracker.getYVelocity();
                    velocityTracker.recycle();
                    velocityTracker = null;
                    float threshold = overlayHost.getHeight() * 0.22f;
                    if (dragging && (overlayHost.getTranslationY() > threshold || velocityY > 1200f)) {
                        dismissOverlay(true);
                    } else {
                        FrameLayout host = overlayHost;
                        host.animate().translationY(0f).alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> suspendUnderlyingContent(host)).start();
                    }
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    private void renderStaticLyrics(Activity activity, TransformedLyrics transformedLyrics,
                                    LinearLayout lyricsContainer) {
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean showRomanized = LyricsPhase3Settings.isShowRomanized(prefs);
        firstRendered.clear();
        oppositeGroups = backingGroups = providerTranslations = renderedRomanized = 0;
        for (var line : transformedLyrics.lyrics.staticLyrics.lines) {
            LinearLayout lineStack = new LinearLayout(activity);
            lineStack.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                    RelativeLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(dpToPx(15, activity), dpToPx(20, activity), dpToPx(15, activity), 0);
            lineStack.setLayoutParams(params);

            TextView text = new TextView(activity);
            String displayText = LyricsPhase3Settings.resolveDisplayText(line.text, line.romanizedText, showRomanized);
            if (showRomanized && line.romanizedText != null && !line.romanizedText.isBlank()) {
                renderedRomanized++;
            }
            text.setText(displayText);
            text.setTextColor(Color.WHITE);
            text.setTextSize(26f);
            text.setTypeface(References.beautifulFont.get());
            lineStack.addView(text);

            TextView translation = new TextView(activity);
            translation.setTextColor(Color.argb(190, 255, 255, 255));
            translation.setTextSize(18f);
            translation.setTypeface(References.beautifulFont.get());
            translation.setPadding(0, dpToPx(2, activity), 0, 0);
            translation.setVisibility(View.GONE);
            lineStack.addView(translation);

            lyricsContainer.addView(lineStack);
            attachLongPressShare(lineStack, lineStack, line.text);
            attachLongPressShare(text, lineStack, line.text);
            attachLongPressShare(translation, lineStack, line.text);
            translationBindings.add(TranslationBinding.forStatic(line.text, lineStack, text, translation));
        }
    }

    private void beginTranslations(Activity activity, TransformedLyrics transformedLyrics, LinearLayout lyricsContainer, int pageTranslationSession) {
        if (pageTranslationSession != translationSession.get()) {
            return;
        }

        String language = transformedLyrics.language == null ? "" : transformedLyrics.language.trim();
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        String configuredLanguage = LyricsTranslationService.normalizeTargetLanguage(prefs.getString("lyrics_translation_language", LyricsTranslationService.DEFAULT_TARGET_LANGUAGE));
        String targetLanguage = configuredLanguage.isEmpty() ? LyricsTranslationService.DEFAULT_TARGET_LANGUAGE : configuredLanguage;
        if (!LyricsTranslationService.shouldTranslateLanguage(language, targetLanguage) || translationBindings.isEmpty()) {
            if (translationButton != null) {
                translationButton.setVisibility(View.GONE);
            }
            return;
        }

        translationLyricsContainer = lyricsContainer;
        translationUsesExperimentalScroll = prefs.getBoolean("experiment_scroll", false);
        translationsReady = false;
        translationButton.setVisibility(View.VISIBLE);
        translationButton.setEnabled(false);
        updateTranslationButtonState(prefs.getBoolean("lyrics_translations_enabled", false), true);

        List<String> lines = translationBindings.stream()
                .filter(binding -> !binding.hasProviderTranslation(targetLanguage))
                .map(binding -> binding.sourceText)
                .filter(text -> text != null && !text.isBlank())
                .collect(Collectors.toList());

        java.util.function.Consumer<Map<String, TranslationResult>> deliver = translations -> activity.runOnUiThread(() -> {
            if (pageTranslationSession != translationSession.get() || activity.isFinishing()) {
                return;
            }

            applyTranslations(activity, translations, targetLanguage);
            if (translationViews.isEmpty()) {
                translationButton.setVisibility(View.GONE);
                translationsReady = false;
                return;
            }

            translationsReady = true;
            translationButton.setEnabled(true);
            applyTranslationVisibility(activity);
        });
        cancelTranslationRequests();
        if (timingOwner == LyricsOffsetStore.Owner.IMPORTED || timingOwner == LyricsOffsetStore.Owner.EXTERNAL || lines.isEmpty()) deliver.accept(Collections.emptyMap());
        else {
            translationService = new LyricsTranslationService(targetLanguage);
            translationService.translateLines(lines, deliver::accept);
        }
    }

    private void applyTranslations(Activity activity, Map<String, TranslationResult> translations, String language) {
        translationViews.clear();

        for (TranslationBinding binding : translationBindings) {
            TranslationResult result = translations.get(binding.sourceText);
            String translated = binding.hasProviderTranslation(language) ? binding.providerTranslation
                    : result == null ? "" : result.translatedText;
            if (translated.isBlank()) continue;

            if (binding.kind == TranslationKind.SYLLABLE) {
                List<TimedTranslationToken> tokens = LyricsTranslationMapper.mapTokens(
                        binding.sourceSyllables, translated);
                if (tokens.isEmpty()) {
                    continue;
                }

                List<SyllableMetadata> translatedSyllables = new ArrayList<>();
                for (TimedTranslationToken token : tokens) {
                    SyllableMetadata metadata = new SyllableMetadata();
                    metadata.text = token.text;
                    metadata.startTime = token.startTime;
                    metadata.endTime = token.endTime;
                    metadata.isPartOfWord = false;
                    translatedSyllables.add(metadata);
                }

                SyllableVocals translatedVocals = new SyllableVocals(binding.translationContainer,
                        translatedSyllables, false, false, binding.oppositeAligned, activity,
                        binding.fontSize, true);
                binding.translatedSyllableVocals = translatedVocals;
                binding.hasTranslation = true;
                binding.animationGroup.add(translatedVocals);
                translationViews.add(binding.translationContainer);
            } else if (binding.kind == TranslationKind.LINE) {
                LineVocal translatedLine = new LineVocal();
                translatedLine.text = translated;
                translatedLine.startTime = binding.lineVocal.startTime;
                translatedLine.endTime = binding.lineVocal.endTime;
                translatedLine.oppositeAligned = binding.lineVocal.oppositeAligned;

                LineVocals translatedVocals = new LineVocals(binding.translationContainer, translatedLine,
                        false, activity, binding.fontSize, true);
                binding.translatedLineVocals = translatedVocals;
                binding.hasTranslation = true;
                binding.animationGroup.add(translatedVocals);
                translationViews.add(binding.translationContainer);
            } else {
                binding.staticTranslation.setText(translated);
                binding.hasTranslation = true;
                translationViews.add(binding.staticTranslation);
            }
        }
    }

    private void toggleTranslations(Activity activity) {
        if (!translationsReady) {
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean enabled = !prefs.getBoolean("lyrics_translations_enabled", false);
        prefs.edit().putBoolean("lyrics_translations_enabled", enabled).apply();
        applyTranslationVisibility(activity);
    }

    private void applyTranslationVisibility(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean("lyrics_translations_enabled", false);
        boolean swapTranslations = enabled && prefs.getBoolean("lyrics_swap_translations", false);
        boolean hideOriginal = enabled && prefs.getBoolean("lyrics_hide_original", false);

        for (TranslationBinding binding : translationBindings) {
            boolean showTranslation = enabled && binding.hasTranslation;
            boolean swapThisLine = showTranslation && (swapTranslations || hideOriginal);

            binding.originalView.setVisibility(showTranslation && hideOriginal ? View.GONE : View.VISIBLE);
            binding.getTranslationView().setVisibility(showTranslation ? View.VISIBLE : View.GONE);
            ensureTranslationOrder(binding, swapThisLine);

            if (binding.kind == TranslationKind.SYLLABLE) {
                binding.originalSyllableVocals.setSecondary(swapThisLine);
                if (binding.translatedSyllableVocals != null) {
                    binding.translatedSyllableVocals.setSecondary(!swapThisLine);
                }
            } else if (binding.kind == TranslationKind.LINE) {
                binding.originalLineVocals.setSecondary(swapThisLine);
                if (binding.translatedLineVocals != null) {
                    binding.translatedLineVocals.setSecondary(!swapThisLine);
                }
            } else {
                applyStaticLyricStyle(binding.staticOriginal, swapThisLine);
                applyStaticLyricStyle(binding.staticTranslation, !swapThisLine);
            }
        }
        updateTranslationButtonState(enabled, false);

        if (translationLyricsContainer != null) {
            translationLyricsContainer.requestLayout();
            translationLyricsContainer.post(() -> refreshLayoutAfterTranslationToggle(translationLyricsContainer));
        }
    }

    private void ensureTranslationOrder(TranslationBinding binding, boolean swapped) {
        ViewGroup parent = binding.lineStack;
        int originalIndex = parent.indexOfChild(binding.originalView);
        int translationIndex = parent.indexOfChild(binding.getTranslationView());
        if (originalIndex < 0 || translationIndex < 0
                || (swapped && translationIndex < originalIndex)
                || (!swapped && originalIndex < translationIndex)) {
            return;
        }

        int firstIndex = Math.min(originalIndex, translationIndex);
        int secondIndex = Math.max(originalIndex, translationIndex);
        View first = swapped ? binding.getTranslationView() : binding.originalView;
        View second = swapped ? binding.originalView : binding.getTranslationView();

        parent.removeViewAt(secondIndex);
        parent.removeViewAt(firstIndex);
        parent.addView(first, firstIndex);
        parent.addView(second, secondIndex);
    }

    private void applyStaticLyricStyle(TextView text, boolean secondary) {
        text.setTextSize(secondary ? 18f : 26f);
        text.setTextColor(secondary ? Color.argb(190, 255, 255, 255) : Color.WHITE);
    }

    private void updateTranslationButtonState(boolean enabled, boolean pending) {
        if (translationButton == null) {
            return;
        }
        translationButton.setAlpha(pending ? 0.35f : enabled ? 1f : 0.55f);
        translationButton.setContentDescription(enabled ? References.getString(R.string.ui_hide_lyric_translations) : References.getString(R.string.ui_show_lyric_translations));
    }

    private void refreshLayoutAfterTranslationToggle(LinearLayout lyricsContainer) {
        computeLogicalLayout(lyricsContainer);
        if (currentActiveLineView != null) {
            if (translationUsesExperimentalScroll) {
                experimentalScrollToNewLine(currentActiveLineView, lyricsContainer, true);
            } else if (lyricsContainer.getParent() instanceof ScrollView) {
                scrollToNewLine(currentActiveLineView, (ScrollView) lyricsContainer.getParent(), true);
            }
        }
        applyHeaderFadeToLines();
    }

    private FlexboxLayout createTranslationContainer(Activity activity, boolean oppositeAligned) {
        FlexboxLayout container = new FlexboxLayout(activity.getApplicationContext());
        container.setFlexWrap(FlexWrap.WRAP);
        container.setClipToPadding(false);
        container.setClipChildren(false);
        container.setJustifyContent(oppositeAligned ? JustifyContent.FLEX_END : JustifyContent.FLEX_START);
        container.setPadding(dpToPx(6, activity), dpToPx(2, activity), dpToPx(6, activity), 0);
        container.setVisibility(View.GONE);
        container.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private void cancelTranslationRequests() {
        if (translationService != null) {
            translationService.cancel();
            translationService = null;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupGestureDetector(Context context, View touchSurface, LinearLayout contentContainer) {
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                isUserInteracting = true;
                if (inertiaAnimator != null) {
                    inertiaAnimator.cancel();
                    inertiaAnimator = null;
                }

                clearHeaderFade();
                clearAllLineBlur();
                lastAppliedActiveIndex = Integer.MIN_VALUE;
                for(View line : lineRoots) line.animate().cancel();
                for(View follower : scrollFollowers) follower.animate().cancel();
                if(currentActiveLineView != null) targetScrollOffset = currentActiveLineView.getTranslationY() - getFocusedPairOffsetPx(currentActiveLineView);

                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                isFollowingPlayback = false;

                contentHeight = contentContainer.getHeight();
                viewportHeight = touchSurface.getHeight();

                double maxScroll = 0;
                double minScroll = Math.min(0, -(contentHeight - viewportHeight));

                double effectiveDistanceY = distanceY;
                if (targetScrollOffset > maxScroll || targetScrollOffset < minScroll) {
                    effectiveDistanceY *= 0.3;
                }

                double newOffset = targetScrollOffset - effectiveDistanceY;
                applyImmediateScrollOffset(contentContainer, newOffset);

                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                double velocity = velocityY * 0.001;

                inertiaAnimator = ValueAnimator.ofFloat((float) velocity, 0f);
                inertiaAnimator.setDuration(800);
                inertiaAnimator.setInterpolator(new DecelerateInterpolator());
                inertiaAnimator.addUpdateListener(animation -> {
                    float v = (float) animation.getAnimatedValue();
                    if (!isUserInteracting) {
                        targetScrollOffset += v * 16;
                        applyImmediateScrollOffset(contentContainer, targetScrollOffset);
                    }
                });
                inertiaAnimator.start();
                return true;
            }
        });

        if(touchSurface instanceof TopFadeLayout) ((TopFadeLayout) touchSurface).setGestureTouchListener((v, event) -> handleTouchSurfaceEvent(touchSurface, contentContainer, event));
    }

    private void limitScrollBounds(View contentContainer) {
        if (contentContainer == null)
            return;

        contentHeight = contentContainer.getHeight();

        View parent = (View) contentContainer.getParent();
        if (parent != null) {
            viewportHeight = parent.getHeight();
        }

        if (contentHeight == 0 || viewportHeight == 0)
            return;

        double maxScroll = 0;
        double minScroll = Math.min(0, -(contentHeight - viewportHeight));

        if (targetScrollOffset > maxScroll) {
            targetScrollOffset = maxScroll;
        } else if (targetScrollOffset < minScroll) {
            targetScrollOffset = minScroll;
        }
    }

    private void renderLyrics(Activity activity, SpotifyTrack track, LinearLayout lyricsContainer, ImageView albumView, int pageTranslationSession) {
        JsonObject cachedSource = LyricsSyncStore.source(activity, track.uri.substring(track.uri.lastIndexOf(':') + 1));
        if (cachedSource != null) {
            syncSource = cachedSource;
            startLyricsSync();
        }
        boolean restoringDraft = syncEditor != null;
        int artworkSession = restoringDraft ? translationSession.get() : pageTranslationSession;
        String id = track.uri.substring(track.uri.lastIndexOf(':') + 1);
        if (activeLyricsSession != null) activeLyricsSession.close();
        LyricsSession session = LyricsSession.open("native:" + pageTranslationSession, id);
        activeLyricsSession = session;
        vocalGroups = new HashMap<>();
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        lyricsExecutor = executorService;
        executorService.execute(() -> {
            try {
                SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);

                session.check();
                Bitmap albumArt = getBitmap(activity, track.imageId);
                activity.runOnUiThread(() -> {
                    if (!isOverlaySessionActive(activity, track, artworkSession)) return;
                    activeLyricsAlbumArt = albumArt;
                    albumView.setImageBitmap(albumArt);
                    updateOverlayBackground(activity, track, albumArt, prefs.getBoolean("lyric_enable_background", true));
                });
                if (restoringDraft) return;
                if (!isOverlaySessionActive(activity, track, pageTranslationSession)) return;

                if (!id.matches("[A-Za-z0-9]{22}")) {
                    showNoLyrics(activity, track, pageTranslationSession, "Unsupported recording");
                    return;
                }
                var result = WordTimedLyrics.resolve(activity, track, verifiedLyricsDuration(track), session);
                session.check();
                if (!isOverlaySessionActive(activity, track, pageTranslationSession)) return;
                if (result.lyrics() == null) {
                    showNoLyrics(activity, track, pageTranslationSession, result.status(),
                            result.retryable() || !result.status().isEmpty());
                } else {
                    handleLyricsResponseString(activity, track, lyricsContainer, pageTranslationSession,
                            result.lyrics(), result.status(), result.duration(), result.owner());
                }
            } catch (java.util.concurrent.CancellationException obsolete) {
                // A newer view owns publication.
            } catch (Exception ex) {
                if (isOverlaySessionActive(activity, track, pageTranslationSession))
                    showNoLyrics(activity, track, pageTranslationSession, "Lyrics could not load", true);
            } finally {
                session.close();
                executorService.shutdown();
            }
        });
    }

    private void ensureSeekConstructorResolved() {
        if (ctor != null) return;
        synchronized (this) {
            if (ctor != null) return;
            try {
                Class<?> requestClass = bridge
                        .findClass(FindClass.create()
                                .matcher(ClassMatcher.create()
                                        .modifiers(Modifier.PUBLIC | Modifier.FINAL).fieldCount(1)
                                        .addField(FieldMatcher.create()
                                                .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                                .type(long.class))
                                        .methods(MethodsMatcher.create()
                                                .count(6)
                                                .add(MethodMatcher.create()
                                                        .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                                        .returnType(Object.class).paramCount(13))
                                                .add(MethodMatcher.create()
                                                        .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                                        .returnType(void.class).paramCount(12))
                                                .add(MethodMatcher.create()
                                                        .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                                        .returnType(boolean.class)
                                                        .addParamType(Object.class)))))
                        .get(0).getInstance(lpparm.classLoader);
                Constructor<?> resolved = requestClass.getConstructor(long.class);
                resolved.setAccessible(true);
                ctor = resolved;
            } catch (Exception e) {
                XposedBridge.log(e);
            }
        }
    }

    private void performLyricsSeek(double startTimeSeconds) {
        if (overlayActivity == null) return;
        var prefs = overlayActivity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        long targetMs = LyricsPlaybackClock.seekTarget(startTimeSeconds, LyricsOffsetStore.effectiveMs(prefs, currentTrackUri, timingOwner));
        if (syncMediaController != null) {
            try {
                syncMediaController.getTransportControls().seekTo(targetMs);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            ensureSeekConstructorResolved();
            if (ctor == null || seekInstance == null) {
                XposedBridge.log("[SpotifyPlus] seekInstance or ctor is null");
                return;
            }
            Object seekArg = ctor.newInstance(targetMs);
            if (seekMethod == null) {
                seekMethod = bridge.findMethod(
                                FindMethod.create()
                                        .searchInClass(Collections
                                                .singletonList(bridge.getClassData(seekInstance.getClass())))
                                        .matcher(MethodMatcher.create()
                                                .paramTypes(ctor.getDeclaringClass().getSuperclass())))
                        .get(0).getMethodInstance(lpparm.classLoader);
            }
            Object block = seekMethod.invoke(seekInstance, seekArg);
            if (block != null) {
                XposedHelpers.callMethod(block, "subscribe");
            }
        } catch (Exception e) {
            XposedBridge.log(e);
        }
    }

    private long verifiedLyricsDuration(SpotifyTrack track) {
        if (track == null) return 0L;
        if (track.duration > 0L) return LocalLyricsAlignment.verifiedDuration(track.uri, track.duration, null, 0L);
        var controller = syncMediaController;
        var metadata = controller == null ? null : controller.getMetadata();
        return LocalLyricsAlignment.verifiedDuration(track.uri, 0L,
                metadata == null ? null : metadata.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID),
                metadata == null ? 0L : metadata.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION));
    }

    private void handleLyricsResponseString(Activity activity, SpotifyTrack track, LinearLayout lyricsContainer, int pageTranslationSession,
                                            String contentFull, String status, long recordingDuration, LyricsOffsetStore.Owner owner) {
        JsonElement parsedResponse;
        try {
            parsedResponse = JsonParser.parseString(contentFull);
        } catch (RuntimeException exception) {
            showNoLyrics(activity, track, pageTranslationSession, "malformed JSON response");
            return;
        }
        if (!parsedResponse.isJsonObject()) {
            showNoLyrics(activity, track, pageTranslationSession, "response was not a JSON object");
            return;
        }
        JsonObject original = parsedResponse.getAsJsonObject();
        WordTimedLyrics.applyDisplayOffset(original);
        boolean lineOnly = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE).getBoolean("lyrics_line_only", false);
        JsonObject jsonObject = lineOnly ? WordTimedLyrics.lineDisplay(original) : original;
        JsonElement typeElement = jsonObject.get("Type");
        if (typeElement == null || !typeElement.isJsonPrimitive()) {
            showNoLyrics(activity, track, pageTranslationSession, "missing lyric type");
            return;
        }
        String content = jsonObject.toString();
        String type = typeElement.getAsString();
        String lyricsField = type.equals("Static") ? "Lines" : type.equals("Syllable") || type.equals("Line") ? "Content" : "";
        JsonElement lyricsElement = lyricsField.isEmpty() ? null : jsonObject.get(lyricsField);
        if (lyricsElement == null || !lyricsElement.isJsonArray() || lyricsElement.getAsJsonArray().isEmpty()) {
            showNoLyrics(activity, track, pageTranslationSession, lyricsField.isEmpty() ? "unsupported lyric type " + type : "empty " + type + " lyrics");
            return;
        }
        var writers = jsonObject.get("SongWriters");
        String writtenBy;
        if (writers != null && writers.isJsonArray()) {
            writtenBy = writers.getAsJsonArray().asList().stream().filter(JsonElement::isJsonPrimitive).map(JsonElement::getAsString)
                    .collect(Collectors.joining(", "));
        } else {
            writtenBy = "";
        }

        LyricsSubmitter submitter = parseLyricsSubmitter(jsonObject.get("SubmittedBy"));

        // Resolve seek constructor on background thread once so we never stall the main thread
        ensureSeekConstructorResolved();

        if (!isOverlaySessionActive(activity, track, pageTranslationSession)) return;
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(() -> {
            if (!isOverlaySessionActive(activity, track, pageTranslationSession)) return;
            try {
                updateSyncAvailability(owner == LyricsOffsetStore.Owner.IMPORTED || owner == LyricsOffsetStore.Owner.EXTERNAL ? null : original);
                lyricsRecordingDuration = recordingDuration;
                timingOwner = "Static".equals(type) ? null : owner;
                updateSyncOffsetChip();
                String source = WordTimedLyrics.string(original, "Source");
                if (source.isBlank()) source = WordTimedLyrics.ORIGINAL;
                String upstream = WordTimedLyrics.string(original, "UpstreamSource");
                String timing = type.equals("Syllable") ? "Word timing" : type.equals("Line") ? "Line timing" : "Unsynced";
                lyricsProviderStatus = timing + " · " + source + (upstream.isEmpty() ? "" : " (" + upstream + ")");
                String enrichment = WordTimedLyrics.string(original, "EnrichmentSource");
                if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
                    mergeReport = WordTimedLyrics.string(original, "PlusMergeQA");
                }
                if (!enrichment.isEmpty()) lyricsProviderStatus += "\nEnrichment source · " + enrichment;
                if (!status.isEmpty()) lyricsProviderStatus += "\n" + status;
                communitySynced = false;
                if (reportButton != null) reportButton.setVisibility(View.GONE);
                if (type.equals("Syllable")) {
                    communitySynced = jsonObject.has("Community") && jsonObject.get("Community").getAsBoolean();
                    if (reportButton != null) reportButton.setVisibility(communitySynced ? View.VISIBLE : View.GONE);
                    Gson gson = new Gson();
                    SyllableSyncedLyrics providerLyrics = gson.fromJson(content,
                            SyllableSyncedLyrics.class);
                    ProviderLyrics lyrics = new ProviderLyrics();
                    lyrics.syllableLyrics = providerLyrics;
                    XposedBridge.log("[SpotifyPlus] Line Count: " + lyrics.syllableLyrics.content.size());

                    TransformedLyrics transformedLyrics = LyricUtilities.transformLyrics(lyrics, activity);

                    renderSyllableLyrics(activity, transformedLyrics, lyricsContainer, track, writtenBy, submitter);
                    beginTranslations(activity, transformedLyrics, lyricsContainer, pageTranslationSession);
                } else if (type.equals("Line")) {
                    Gson gson = new Gson();
                    LineSyncedLyrics providerLyrics = gson.fromJson(content, LineSyncedLyrics.class);
                    ProviderLyrics lyrics = new ProviderLyrics();
                    lyrics.lineLyrics = providerLyrics;

                    TransformedLyrics transformedLyrics = LyricUtilities.transformLyrics(lyrics, activity);

                    renderLineLyrics(activity, transformedLyrics, lyricsContainer, track, writtenBy);
                    beginTranslations(activity, transformedLyrics, lyricsContainer,
                            pageTranslationSession);
                } else if (type.equals("Static")) {
                    Gson gson = new Gson();
                    StaticSyncedLyrics providerLyrics = gson.fromJson(content, StaticSyncedLyrics.class);

                    ProviderLyrics providerLyricsThing = new ProviderLyrics();
                    providerLyricsThing.staticLyrics = providerLyrics;

                    TransformedLyrics transformedLyrics = LyricUtilities
                            .transformLyrics(providerLyricsThing, activity);
                    renderStaticLyrics(activity, transformedLyrics, lyricsContainer);
                    if (owner != LyricsOffsetStore.Owner.EXTERNAL) beginTranslations(activity, transformedLyrics, lyricsContainer,
                            pageTranslationSession);
                }
            } catch (Throwable throwable) {
                XposedBridge.log("[SpotifyPlus] Failed to render lyrics response");
                XposedBridge.log(throwable);
                showNoLyrics(activity, track, pageTranslationSession, "invalid lyric data");
            }
        });
    }

    private void updateOverlayBackground(Activity activity, SpotifyTrack track, Bitmap albumArt, boolean animated) {
        if (backgroundContainer == null) return;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        String staticPalette = LyricsPhase3Settings.getStaticPalette(prefs);
        boolean highContrast = prefs.getBoolean("lyrics_high_contrast", false);
        if (highContrast || LyricsPhase3Settings.isStaticPalette(staticPalette)) {
            backgroundContainer.removeAllViews();
            animatedBackground = null;
            backgroundScrim = null;
            int primary = highContrast ? 0xFF101010 : LyricsPhase3Settings.primaryColorForPalette(staticPalette);
            int secondary = highContrast ? primary : LyricsPhase3Settings.secondaryColorForPalette(staticPalette);
            activeLyricsAccentColor = primary;
            GradientDrawable gradient = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{primary, secondary}
            );
            backgroundContainer.setBackground(gradient);
            return;
        }
        int safeTrackColor = parseTrackColor(track != null ? track.color : null);
        activeLyricsAccentColor = safeTrackColor;
        if (!animated || albumArt == null) {
            backgroundContainer.removeAllViews();
            animatedBackground = null;
            backgroundScrim = null;
            backgroundContainer.setBackgroundColor(safeTrackColor);
            return;
        }
        backgroundContainer.setBackgroundColor(LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR);
        if (animatedBackground == null) {
            backgroundContainer.removeAllViews();
            animatedBackground = new LyricsBackgroundView(activity, albumArt);
            animatedBackground.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            backgroundContainer.addView(animatedBackground);
        } else {
            animatedBackground.updateImage(albumArt);
        }
        if (backgroundScrim == null || backgroundScrim.getParent() != backgroundContainer) {
            backgroundScrim = new View(activity);
            backgroundScrim.setBackgroundColor(LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR);
            backgroundScrim.setAlpha(0.12f);
            backgroundContainer.addView(backgroundScrim, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            backgroundScrim.bringToFront();
        }
    }

    private int parseTrackColor(String color) {
        try {
            int parsed = Color.parseColor(color != null && color.startsWith("#") ? color : "#" + color);
            return LyricsPhase3Settings.enforceNonAmoledFloor(parsed);
        } catch (Throwable ignored) {
            return LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR;
        }
    }

    private void applyKeepScreenOnIfEnabled(Activity activity) {
        if (activity == null) return;
        activityResumed = true;
        reevaluateKeepScreenOnFor(activity, overlayHost != null && !dismissing);
    }

    private void reevaluateKeepScreenOn() {
        Activity activity = overlayActivity;
        if (activity == null) {
            unregisterProximityGuard();
            return;
        }
        boolean visible = overlayHost != null && !dismissing && activityResumed;
        reevaluateKeepScreenOnFor(activity, visible);
    }

    private void reevaluateKeepScreenOnFor(Activity activity, boolean overlayVisible) {
        if (activity == null || activity.isFinishing()) {
            unregisterProximityGuard();
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean prefKeepOn = LyricsPhase3Settings.isKeepScreenOn(prefs);
        boolean pauseGuard = LyricsPhase3Settings.isKeepScreenOnPauseGuard(prefs);
        boolean proximityGuard = LyricsPhase3Settings.isKeepScreenOnProximityGuard(prefs);
        syncProximityGuard(activity, overlayVisible && prefKeepOn && proximityGuard);
        boolean keepOn = ScreenAwakePolicy.shouldKeepScreenOn(
                prefKeepOn,
                overlayVisible,
                isPlaying,
                pauseGuard,
                proximityGuard,
                isProximityNear
        );
        if (!keepOn && com.lenerd46.spotifyplus.features.DeskHud.isKeepScreenOnActiveFor(activity)) {
            return;
        }
        LyricsPhase3Settings.applyKeepScreenOn(activity, keepOn);
    }

    private void syncProximityGuard(Activity activity, boolean shouldListen) {
        if (!shouldListen || activity == null || activity.isFinishing()) {
            unregisterProximityGuard();
            return;
        }
        if (proximityListener != null) {
            return;
        }
        try {
            SensorManager sm = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
            if (sm == null) return;
            Sensor sensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            if (sensor == null) return;
            final float maxRange = sensor.getMaximumRange();
            SensorEventListener listener = new SensorEventListener() {
                @Override
                public void onSensorChanged(SensorEvent event) {
                    if (event == null || event.values == null || event.values.length == 0) return;
                    float range = event.sensor != null ? event.sensor.getMaximumRange() : maxRange;
                    boolean near = ScreenAwakePolicy.isProximityNear(event.values[0], range);
                    if (near != isProximityNear) {
                        isProximityNear = near;
                        reevaluateKeepScreenOn();
                    }
                }

                @Override
                public void onAccuracyChanged(Sensor s, int accuracy) {
                }
            };
            if (sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
                proximitySensorManager = sm;
                proximityListener = listener;
            }
        } catch (Throwable ignored) {
            unregisterProximityGuard();
        }
    }

    private void unregisterProximityGuard() {
        SensorManager sm = proximitySensorManager;
        SensorEventListener listener = proximityListener;
        proximitySensorManager = null;
        proximityListener = null;
        isProximityNear = false;
        if (sm != null && listener != null) {
            try {
                sm.unregisterListener(listener);
            } catch (Throwable ignored) {
            }
        }
    }

    private int initialBackgroundColorFor(Activity activity) {
        if (activity == null) return LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        String staticPalette = LyricsPhase3Settings.getStaticPalette(prefs);
        return LyricsPhase3Settings.isStaticPalette(staticPalette)
                ? LyricsPhase3Settings.primaryColorForPalette(staticPalette)
                : LyricsPhase3Settings.COLOR_CHARCOAL_FLOOR;
    }

    private boolean isCalmerMotionMode(Context context) {
        Context target = context != null ? context : overlayActivity;
        if (target == null) return false;
        SharedPreferences prefs = target.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        return LyricsPhase3Settings.isReducedMotion(target, prefs);
    }

    private boolean hasValidLyricLineMapping(View lineRoot) {
        if (lineRoot == null || !lineRoot.isAttachedToWindow()) return false;
        if (!lineRoots.isEmpty()) {
            Integer idx = lineIndex.get(lineRoot);
            return idx != null && idx >= 0 && idx < lineRoots.size() && lineRoots.get(idx) == lineRoot;
        }
        LinearLayout container = overlayLyricsContainer;
        if (container == null) return false;
        int idx = container.indexOfChild(lineRoot);
        return idx >= 0 && idx < container.getChildCount();
    }

    private void attachLongPressShare(View view, View lineRoot, String lineText) {
        if (view == null || lineText == null || lineText.trim().isEmpty()) return;
        view.setLongClickable(true);
        int session = translationSession.get();
        SpotifyTrack track = activeLyricsTrack;
        view.setOnLongClickListener(v -> {
            Activity activity = overlayActivity;
            if (activity == null || track == null || dismissing || syncEditor != null
                    || activity.isFinishing() || activity.isDestroyed() || !view.isAttachedToWindow()
                    || !isOverlaySessionActive(activity, track, session)) return false;
            SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
            Runnable onGeniusMeaning = null;
            if (GeniusMeaningClient.isLineLongPressEnabled(prefs) && hasValidLyricLineMapping(lineRoot)) {
                String trackUri = track.uri;
                onGeniusMeaning = () -> {
                    Activity active = overlayActivity;
                    if (active == null || active != activity || dismissing || syncEditor != null
                            || active.isFinishing() || active.isDestroyed()
                            || !isOverlaySessionActive(active, track, session)
                            || !Objects.equals(currentTrackUri, trackUri)) return;
                    closeGeniusSession();
                    geniusSession = GeniusLyrics.show(
                            active,
                            track,
                            () -> overlayActivity == active && !dismissing && Objects.equals(currentTrackUri, trackUri),
                            lineText);
                };
            }
            LyricShareHelper.showLineActionDialog(
                    activity, lineText, activeLyricsTrack, activeLyricsAlbumArt, activeLyricsAccentColor, onGeniusMeaning);
            return true;
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private View.OnTouchListener createSeekAndLongPressTouchListener(
            Activity activity,
            LinearLayout lyricsContainer,
            GradientDrawable highlightBackground
    ) {
        final float touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        final float[] downX = new float[1];
        final float[] downY = new float[1];
        final boolean[] isDragging = new boolean[1];
        final boolean[] longPressed = new boolean[1];
        final View[] activeView = new View[1];
        final Runnable fadeHighlightOut = () -> {
            ObjectAnimator endAnimation = ObjectAnimator.ofInt(highlightBackground, "alpha",
                    highlightBackground.getAlpha(), 0).setDuration(400);
            endAnimation.setInterpolator(new DecelerateInterpolator(2.0f));
            endAnimation.start();
        };
        final Runnable longPressTask = () -> {
            View target = activeView[0];
            if (!isDragging[0] && target != null && target.isAttachedToWindow()) {
                longPressed[0] = true;
                fadeHighlightOut.run();
                target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                target.performLongClick();
            }
        };

        return (v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.removeCallbacks(longPressTask);
                    activeView[0] = v;
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    isDragging[0] = false;
                    longPressed[0] = false;

                    ObjectAnimator startAnimation = ObjectAnimator.ofInt(highlightBackground, "alpha",
                            highlightBackground.getAlpha(), 50).setDuration(400);
                    startAnimation.setInterpolator(new DecelerateInterpolator(2.0f));
                    startAnimation.start();
                    v.postDelayed(longPressTask, ViewConfiguration.getLongPressTimeout());
                    break;

                case MotionEvent.ACTION_MOVE:
                    if (!isDragging[0]) {
                        float dx = event.getX() - downX[0];
                        float dy = event.getY() - downY[0];
                        if (Math.hypot(dx, dy) > touchSlop) {
                            isDragging[0] = true;
                            v.removeCallbacks(longPressTask);
                        }
                    }
                    break;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(longPressTask);
                    activeView[0] = null;
                    if (!longPressed[0]) {
                        fadeHighlightOut.run();
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP && !isDragging[0] && !longPressed[0]) {
                        resumeAutoFollowAfterTap(lyricsContainer);
                        v.performClick();
                    } else {
                        isUserInteracting = false;
                    }
                    break;
            }
            return true;
        };
    }

    private android.graphics.drawable.Drawable lyricsButtonBackground(
            Activity activity, int fill, int border, int accent, int rippleRgb, int radiusDp) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(dpToPx(radiusDp, activity));
        focused.setColor(fill);
        focused.setStroke(dpToPx(2, activity), accent);
        GradientDrawable normal = new GradientDrawable();
        normal.setCornerRadius(dpToPx(radiusDp, activity));
        normal.setColor(fill);
        normal.setStroke(dpToPx(1, activity), border);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, normal);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dpToPx(radiusDp, activity));
        mask.setColor(Color.WHITE);
        int rippleColor = (rippleRgb & 0x00FFFFFF) | 0x33000000;
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(rippleColor), states, mask);
    }

    private TextView lyricsSectionHeading(Activity activity, String title, int color, int topMarginDp) {
        TextView heading = new TextView(activity);
        heading.setText(title);
        heading.setTextColor(color);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dpToPx(topMarginDp, activity);
        lp.bottomMargin = dpToPx(6, activity);
        heading.setLayoutParams(lp);
        return heading;
    }

    private Button lyricsActionButton(Activity activity, String label, int fill, int border,
                                      int accent, int textColor, int disabledText, int bottomGapDp) {
        Button btn = new Button(activity);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setMinHeight(dpToPx(48, activity));
        btn.setMinimumHeight(dpToPx(48, activity));
        btn.setMinWidth(dpToPx(48, activity));
        btn.setMinimumWidth(dpToPx(48, activity));
        btn.setPadding(dpToPx(14, activity), dpToPx(10, activity), dpToPx(14, activity), dpToPx(10, activity));
        btn.setTextColor(new android.content.res.ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{disabledText, textColor}));
        btn.setBackground(lyricsButtonBackground(activity, fill, border, accent, textColor, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(bottomGapDp, activity);
        btn.setLayoutParams(lp);
        return btn;
    }

    private android.widget.CheckBox lyricsCheckBox(Activity activity, String label, int textColor, int accent, int inactive) {
        android.widget.CheckBox box = new android.widget.CheckBox(activity);
        box.setText(label);
        box.setTextColor(textColor);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        box.setMinHeight(dpToPx(48, activity));
        box.setMinimumHeight(dpToPx(48, activity));
        box.setPadding(dpToPx(8, activity), dpToPx(6, activity), dpToPx(4, activity), dpToPx(6, activity));
        box.setButtonTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, inactive}));
        return box;
    }

    private void addSyncOffsetChip(Activity activity) {
        if (rightContainer == null || activity == null) return;
        syncOffsetChip = new TextView(activity);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dpToPx(48, activity));
        params.setMargins(0, 0, dpToPx(6, activity), 0);
        syncOffsetChip.setLayoutParams(params);
        syncOffsetChip.setGravity(Gravity.CENTER);
        syncOffsetChip.setPadding(dpToPx(12, activity), 0, dpToPx(12, activity), 0);
        syncOffsetChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        syncOffsetChip.setTypeface(Typeface.DEFAULT_BOLD);
        syncOffsetChip.setFontFeatureSettings("tnum");
        syncOffsetChip.setSingleLine(true);
        syncOffsetChip.setTextColor(Color.WHITE);
        syncOffsetChip.setMinHeight(dpToPx(48, activity));
        syncOffsetChip.setMinimumHeight(dpToPx(48, activity));
        int reservedWidth = Math.max(dpToPx(48, activity),
                Math.round(syncOffsetChip.getPaint().measureText("-10000ms")) + dpToPx(24, activity));
        syncOffsetChip.setMinWidth(reservedWidth);
        syncOffsetChip.setMinimumWidth(dpToPx(48, activity));
        syncOffsetChip.setFocusable(true);
        syncOffsetChip.setContentDescription("Adjust lyrics timing offset");
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setCornerRadius(dpToPx(16, activity));
        chipBg.setColor(0x28FFFFFF);
        chipBg.setStroke(dpToPx(1, activity), 0x44FFFFFF);
        GradientDrawable chipFocused = new GradientDrawable();
        chipFocused.setCornerRadius(dpToPx(16, activity));
        chipFocused.setColor(0x40FFFFFF);
        chipFocused.setStroke(dpToPx(2, activity), 0xFF1ED760);
        android.graphics.drawable.StateListDrawable chipStates = new android.graphics.drawable.StateListDrawable();
        chipStates.addState(new int[]{android.R.attr.state_focused}, chipFocused);
        chipStates.addState(new int[]{}, chipBg);
        int verticalInset = dpToPx(8, activity);
        android.graphics.drawable.InsetDrawable pillInset =
                new android.graphics.drawable.InsetDrawable(chipStates, 0, verticalInset, 0, verticalInset);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dpToPx(16, activity));
        mask.setColor(Color.WHITE);
        android.graphics.drawable.InsetDrawable maskInset =
                new android.graphics.drawable.InsetDrawable(mask, 0, verticalInset, 0, verticalInset);
        syncOffsetChipBg = chipBg;
        syncOffsetChip.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), pillInset, maskInset));
        syncOffsetChip.setTag("plus:chip");
        syncOffsetChip.setOnClickListener(v -> showOffsetAdjustmentDialog(activity));
        rightContainer.addView(syncOffsetChip, 0);
        updateSyncOffsetChip();
    }

    private void updateSyncOffsetChip() {
        TextView chip = syncOffsetChip;
        Activity activity = overlayActivity;
        if (chip == null || activity == null) return;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        int offsetMs = LyricsOffsetStore.effectiveMs(prefs, currentTrackUri, timingOwner);
        String label = offsetMs == 0 ? "\u00B10ms" : LyricsOffsetStore.formatOffsetLabel(offsetMs);
        Runnable apply = () -> {
            if (syncOffsetChip == null) return;
            syncOffsetChip.setText(label);
            int sdkInt = android.os.Build.VERSION.SDK_INT;
            syncOffsetChip.setContentDescription(LyricsOffsetStore.chipContentDescription(label, sdkInt));
            if (sdkInt >= 30) {
                syncOffsetChip.setStateDescription(LyricsOffsetStore.chipStateDescription(label, sdkInt));
            }
            syncOffsetChip.setActivated(offsetMs != 0);
            GradientDrawable bg = syncOffsetChipBg != null
                    ? syncOffsetChipBg
                    : (syncOffsetChip.getBackground() instanceof GradientDrawable g ? g : null);
            if (bg != null) {
                bg.setColor(offsetMs == 0 ? 0x26FFFFFF : 0x4D1DB954);
                bg.setStroke(dpToPx(1, activity), offsetMs == 0 ? 0x44FFFFFF : 0xCC1ED760);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply.run();
        } else {
            activity.runOnUiThread(apply);
        }
    }

    private void showOffsetAdjustmentDialog(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        String trackUri = currentTrackUri;
        if (trackUri == null || trackUri.trim().isEmpty()) return;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);

        int[] palette = com.lenerd46.spotifyplus.hooks.ThemeHook.settingsPalette();
        int bg = palette[0];
        int surface = palette[1];
        int accent = palette[3];
        boolean highContrast = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig().highContrast();
        double minRatio = highContrast ? 7.0 : 4.5;
        int fg = com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(palette[2], bg, Color.WHITE, minRatio);
        int surfaceFg = com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(palette[2], surface, Color.WHITE, minRatio);
        int disabledFg = com.lenerd46.spotifyplus.theme.ThemeContrast.blend(surface, surfaceFg, 0.50f) | 0xFF000000;
        int subdued = com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(
                com.lenerd46.spotifyplus.hooks.ThemeHook.activeSubduedText(), bg, fg, minRatio);
        int border = com.lenerd46.spotifyplus.theme.GlassThemeTint.subtleBorder(surface, accent, highContrast);
        int errorColor = com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(0xFFFF8B9E, bg, Color.WHITE, minRatio);
        int successColor = com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(accent, bg, Color.WHITE, minRatio);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(dpToPx(20, activity), dpToPx(12, activity), dpToPx(20, activity), dpToPx(12, activity));

        root.addView(lyricsSectionHeading(activity, "Timing", fg, 4));

        int screenWidthPx = activity.getResources().getDisplayMetrics().widthPixels;
        int maxContentWidthPx = Math.max(dpToPx(160, activity),
                Math.min(dpToPx(320, activity), screenWidthPx - dpToPx(96, activity)));

        TextView valueLabel = new TextView(activity);
        valueLabel.setTextColor(fg);
        valueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        valueLabel.setTypeface(Typeface.DEFAULT_BOLD);
        valueLabel.setFontFeatureSettings("tnum");
        valueLabel.setGravity(Gravity.CENTER_HORIZONTAL);
        valueLabel.setPadding(0, dpToPx(4, activity), 0, dpToPx(4, activity));
        int widestLabelPx = Math.round(valueLabel.getPaint().measureText("Track -10000ms · Source -10000ms"));
        valueLabel.setMinWidth(Math.min(widestLabelPx, maxContentWidthPx));
        var owner = timingOwner;
        int generation = translationSession.get();
        java.util.function.BooleanSupplier current = () -> overlayActivity == activity && !dismissing
                && syncEditor == null && generation == translationSession.get()
                && Objects.equals(currentTrackUri, trackUri) && (owner == null || owner == timingOwner);
        var sourceOnly = lyricsCheckBox(activity, "", fg, accent, subdued);
        if (owner != null) {
            String name = switch (owner) {
                default -> WordTimedLyrics.ORIGINAL;
                case LRCLIB -> WordTimedLyrics.LRCLIB;
                case LYRICS_PLUS -> WordTimedLyrics.LYRICS_PLUS;
                case LOCAL -> WordTimedLyrics.LOCAL;
                case IMPORTED -> WordTimedLyrics.IMPORTED;
            };
            sourceOnly.setText("Adjust only " + name + " for this song");
            root.addView(sourceOnly);
        }
        Runnable showOffsets = () -> {
            String track = LyricsOffsetStore.formatOffsetLabel(LyricsOffsetStore.getOffsetMs(prefs, trackUri));
            valueLabel.setText(owner == null ? "Track " + track : "Track " + track + " · Source "
                    + LyricsOffsetStore.formatOffsetLabel(LyricsOffsetStore.sourceDelta(prefs, trackUri, owner))
                    + "\nTotal " + LyricsOffsetStore.formatOffsetLabel(LyricsOffsetStore.effectiveMs(prefs, trackUri, owner)));
        };
        showOffsets.run();
        Runnable changedOffset = () -> {
            WordTimedLyrics.offsetChanged(prefs, trackUri);
            showOffsets.run();
            updateSyncOffsetChip();
            lastTimestamp = -9999d;
        };
        root.addView(valueLabel);

        TextView hint = new TextView(activity);
        hint.setText("Positive values advance the highlight. Total limited to ±10 seconds.");
        hint.setTextColor(subdued);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        hint.setPadding(0, 0, 0, dpToPx(12, activity));
        root.addView(hint);

        TextView transferStatus = new TextView(activity);
        transferStatus.setTextColor(subdued);
        transferStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        transferStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        transferStatus.setPadding(0, dpToPx(2, activity), 0, dpToPx(6, activity));

        LyricsOffsetStore.NudgeAnnouncementCoalescer nudgeCoalescer = new LyricsOffsetStore.NudgeAnnouncementCoalescer();
        Runnable[] pendingNudgeTask = new Runnable[1];
        Runnable cancelPendingNudgeAnnouncement = () -> {
            nudgeCoalescer.cancel();
            if (pendingNudgeTask[0] != null) {
                transferStatus.removeCallbacks(pendingNudgeTask[0]);
                pendingNudgeTask[0] = null;
            }
        };
        Runnable scheduleNudgeAnnouncement = () -> {
            int trackMs = LyricsOffsetStore.getOffsetMs(prefs, trackUri);
            Integer sourceMs = owner == null ? null : LyricsOffsetStore.sourceDelta(prefs, trackUri, owner);
            int totalMs = LyricsOffsetStore.effectiveMs(prefs, trackUri, owner);
            String announcement = LyricsOffsetStore.formatNudgeAnnouncement(
                    trackMs, sourceMs, totalMs, owner != null && sourceOnly.isChecked());
            if (pendingNudgeTask[0] != null) {
                transferStatus.removeCallbacks(pendingNudgeTask[0]);
            }
            int token = nudgeCoalescer.enqueue(announcement);
            Runnable task = () -> {
                pendingNudgeTask[0] = null;
                if (!current.getAsBoolean()) {
                    nudgeCoalescer.cancel();
                    return;
                }
                String ready = nudgeCoalescer.consumeIfCurrent(token);
                if (ready != null) {
                    transferStatus.setTextColor(subdued);
                    transferStatus.setText(ready);
                }
            };
            pendingNudgeTask[0] = task;
            transferStatus.postDelayed(task, 300L);
        };

        LinearLayout nudgeContainer = new LinearLayout(activity);
        nudgeContainer.setOrientation(LinearLayout.VERTICAL);
        int[] deltas = new int[]{-LyricsOffsetStore.COARSE_STEP_MS, -LyricsOffsetStore.FINE_STEP_MS,
                LyricsOffsetStore.FINE_STEP_MS, LyricsOffsetStore.COARSE_STEP_MS};
        String[] labels = new String[]{"-250ms", "-50ms", "+50ms", "+250ms"};
        Button[] nudgeButtons = new Button[deltas.length];
        int buttonPadH = dpToPx(8, activity);
        int buttonPadV = dpToPx(10, activity);
        int buttonGapPx = dpToPx(8, activity);
        int maxNudgeLabelPx = 0;
        for (int i = 0; i < deltas.length; i++) {
            final int delta = deltas[i];
            Button btn = new Button(activity);
            btn.setText(labels[i]);
            btn.setAllCaps(false);
            btn.setFontFeatureSettings("tnum");
            btn.setTextColor(surfaceFg);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            btn.setMinHeight(dpToPx(48, activity));
            btn.setMinimumHeight(dpToPx(48, activity));
            btn.setMinWidth(dpToPx(48, activity));
            btn.setMinimumWidth(dpToPx(48, activity));
            btn.setPadding(buttonPadH, buttonPadV, buttonPadH, buttonPadV);
            btn.setBackground(lyricsButtonBackground(activity, surface, border, accent, surfaceFg, 12));
            maxNudgeLabelPx = Math.max(maxNudgeLabelPx, (int) Math.ceil(btn.getPaint().measureText(labels[i])));
            btn.setOnClickListener(v -> LyricsOffsetStore.applyGuardedNudge(
                    current,
                    () -> {
                        if (prefs.getBoolean("lyrics_offset_haptics", false)) {
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        }
                    },
                    () -> {
                        if (sourceOnly.isChecked()) {
                            int before = LyricsOffsetStore.sourceDelta(prefs, trackUri, owner);
                            LyricsOffsetStore.setSourceDelta(prefs, trackUri, owner, before + delta);
                        } else {
                            LyricsOffsetStore.nudgeOffsetMs(prefs, trackUri, delta);
                        }
                        changedOffset.run();
                        scheduleNudgeAnnouncement.run();
                    },
                    () -> {
                        cancelPendingNudgeAnnouncement.run();
                        transferStatus.setTextColor(errorColor);
                        transferStatus.setText("Track changed. Reopen timing controls for the current song.");
                    }
            ));
            nudgeButtons[i] = btn;
        }
        final int measuredWidestLabelPx = maxNudgeLabelPx;
        final int[] activeCols = { 0 };
        java.util.function.IntConsumer arrangeNudgeRows = cols -> {
            if (activeCols[0] == cols) return;
            activeCols[0] = cols;
            for (Button btn : nudgeButtons) {
                if (btn.getParent() instanceof ViewGroup parent) {
                    parent.removeView(btn);
                }
            }
            nudgeContainer.removeAllViews();
            int rowCount = (nudgeButtons.length + cols - 1) / cols;
            for (int r = 0; r < rowCount; r++) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (r > 0) rowLp.topMargin = buttonGapPx;
                row.setLayoutParams(rowLp);
                int start = r * cols;
                int end = Math.min(nudgeButtons.length, start + cols);
                for (int c = start; c < end; c++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    if (c > start) lp.setMarginStart(buttonGapPx);
                    nudgeButtons[c].setLayoutParams(lp);
                    row.addView(nudgeButtons[c]);
                }
                nudgeContainer.addView(row);
            }
        };
        int initialAvailablePx = Math.max(1, screenWidthPx - dpToPx(88, activity));
        arrangeNudgeRows.accept(LyricsOffsetStore.nudgeButtonColumns(
                initialAvailablePx, measuredWidestLabelPx, buttonPadH * 2, buttonGapPx));
        nudgeContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int width = right - left;
            if (width <= 0) return;
            int desiredCols = LyricsOffsetStore.nudgeButtonColumns(
                    width, measuredWidestLabelPx, buttonPadH * 2, buttonGapPx);
            if (desiredCols != activeCols[0]) {
                nudgeContainer.post(() -> arrangeNudgeRows.accept(desiredCols));
            }
        });
        root.addView(nudgeContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.CheckBox haptics = lyricsCheckBox(activity, "Vibrate when adjusting lyric timing", fg, accent, subdued);
        haptics.setChecked(prefs.getBoolean("lyrics_offset_haptics", false));
        haptics.setOnCheckedChangeListener((view, enabled) ->
                prefs.edit().putBoolean("lyrics_offset_haptics", enabled).apply());
        LinearLayout.LayoutParams hapticsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hapticsLp.topMargin = dpToPx(6, activity);
        root.addView(haptics, hapticsLp);

        android.widget.EditText transfer = new android.widget.EditText(activity);
        transfer.setSingleLine();
        transfer.setHint("Paste +150, -200ms, or track correction");
        transfer.setTextColor(surfaceFg);
        transfer.setHintTextColor(subdued);
        transfer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        transfer.setMinHeight(dpToPx(48, activity));
        transfer.setMinimumHeight(dpToPx(48, activity));
        transfer.setPadding(dpToPx(14, activity), dpToPx(10, activity), dpToPx(14, activity), dpToPx(10, activity));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(dpToPx(12, activity));
        inputBg.setColor(surface);
        inputBg.setStroke(dpToPx(1, activity), border);
        transfer.setBackground(inputBg);
        LinearLayout.LayoutParams transferLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        transferLp.topMargin = dpToPx(4, activity);
        transferLp.bottomMargin = dpToPx(8, activity);
        root.addView(transfer, transferLp);

        Button copy = lyricsActionButton(activity, "Copy track timing correction", surface, border, accent, surfaceFg, disabledFg, 8);
        copy.setOnClickListener(v -> {
            cancelPendingNudgeAnnouncement.run();
            if (!current.getAsBoolean()) {
                transferStatus.setTextColor(errorColor);
                transferStatus.setText("Track changed. Reopen timing controls for the current song.");
                return;
            }
            int offsetMs = LyricsOffsetStore.getOffsetMs(prefs, trackUri);
            String correction = trackUri + " " + offsetMs;
            try {
                android.content.ClipboardManager clipboard = activity.getSystemService(android.content.ClipboardManager.class);
                if (clipboard == null) throw new IllegalStateException("Clipboard unavailable");
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Lyrics timing correction", correction));
                transferStatus.setTextColor(successColor);
                transferStatus.setText("Copied " + LyricsOffsetStore.formatOffsetLabel(offsetMs) + " for this song.");
            } catch (Throwable error) {
                transferStatus.setTextColor(errorColor);
                transferStatus.setText("Could not copy timing correction to clipboard.");
            }
        });
        root.addView(copy);

        Button apply = lyricsActionButton(activity, "Apply pasted correction", surface, border, accent, surfaceFg, disabledFg, 4);
        apply.setOnClickListener(v -> {
            cancelPendingNudgeAnnouncement.run();
            if (!current.getAsBoolean()) {
                String message = "Track changed. Reopen timing controls for the current song.";
                transfer.setError(message);
                transferStatus.setTextColor(errorColor);
                transferStatus.setText(message);
                return;
            }
            String value = transfer.getText().toString().trim();
            Integer parsed = LyricsOffsetStore.parseCorrectionInput(value, trackUri);
            if (parsed == null) {
                String message = "Enter e.g. +150, -200ms, or a valid correction for this song (±10000ms).";
                transfer.setError(message);
                transferStatus.setTextColor(errorColor);
                transferStatus.setText(message);
                return;
            }
            transfer.setError(null);
            LyricsOffsetStore.setOffsetMs(prefs, trackUri, parsed);
            changedOffset.run();
            transferStatus.setTextColor(successColor);
            transferStatus.setText("Applied " + LyricsOffsetStore.formatOffsetLabel(parsed) + ".");
        });
        root.addView(apply);
        root.addView(transferStatus);

        root.addView(lyricsSectionHeading(activity, "Display", fg, 12));

        String id = trackUri.substring(trackUri.lastIndexOf(':') + 1);
        TextView status = new TextView(activity);
        status.setText(lyricsProviderStatus);
        status.setTextColor(subdued);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        status.setPadding(0, 0, 0, dpToPx(6, activity));
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            status.setOnLongClickListener(view -> {
                lyricsProbeDialog = new android.app.AlertDialog.Builder(activity).setTitle("Lyrics diagnostics")
                        .setMessage((mergeReport.isEmpty() ? "No qualifying merge" : mergeReport)
                                + "\nAll rendered groups including primary source"
                                + "\nOpposite alignment " + oppositeGroups + " · backing " + backingGroups + " · romanized " + renderedRomanized
                                + "\nProvider translation bindings " + providerTranslations
                                + "\nFirst rendered or bound (ms) " + firstRendered)
                        .setPositiveButton("Close", null).show();
                return true;
            });
        }
        root.addView(status);

        android.widget.CheckBox lineOnly = lyricsCheckBox(activity, "Show line timing only", fg, accent, subdued);
        lineOnly.setChecked(prefs.getBoolean("lyrics_line_only", false));
        root.addView(lineOnly);
        android.widget.CheckBox romanizedToggle = lyricsCheckBox(activity, "Show romanized text", fg, accent, subdued);
        romanizedToggle.setChecked(LyricsPhase3Settings.isShowRomanized(prefs));
        root.addView(romanizedToggle);
        android.widget.CheckBox contrast = lyricsCheckBox(activity, "High-contrast background", fg, accent, subdued);
        contrast.setChecked(prefs.getBoolean("lyrics_high_contrast", false));
        contrast.setOnCheckedChangeListener((view, enabled) -> {
            prefs.edit().putBoolean("lyrics_high_contrast", enabled).apply();
            updateOverlayBackground(activity, activeLyricsTrack, activeLyricsAlbumArt, prefs.getBoolean("lyric_enable_background", true));
        });
        root.addView(contrast);

        root.addView(lyricsSectionHeading(activity, "Source & Meaning", fg, 12));

        Button source = lyricsActionButton(activity, "Lyrics source · " + WordTimedLyrics.selectedSource(prefs, id),
                surface, border, accent, surfaceFg, disabledFg, 8);
        root.addView(source);
        Button retry = lyricsActionButton(activity, "Reload lyrics",
                surface, border, accent, surfaceFg, disabledFg, 8);
        root.addView(retry);
        Button meaning = lyricsActionButton(activity, "Song Meaning & Community Annotations · Genius",
                surface, border, accent, surfaceFg, disabledFg, 8);
        root.addView(meaning);
        Button align = lyricsActionButton(activity, "Align local WAV file",
                surface, border, accent, surfaceFg, disabledFg, 4);
        String noAlignment = LocalLyricsAlignment.unavailableReason(syncSource, lyricsRecordingDuration);
        align.setEnabled(noAlignment == null);
        root.addView(align);
        if (noAlignment != null) {
            TextView reason = new TextView(activity);
            reason.setText(noAlignment);
            reason.setTextColor(subdued);
            reason.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            reason.setPadding(dpToPx(4, activity), dpToPx(2, activity), 0, dpToPx(4, activity));
            root.addView(reason);
        }

        android.app.AlertDialog controls = new android.app.AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Lyrics options and timing")

                .setView(scrollTimingControls(activity, root))
                .setNeutralButton("Reset track", (d, w) -> {
                    cancelPendingNudgeAnnouncement.run();
                    if (!current.getAsBoolean()) return;
                    if (sourceOnly.isChecked()) LyricsOffsetStore.setSourceDelta(prefs, trackUri, owner, 0);
                    else LyricsOffsetStore.setOffsetMs(prefs, trackUri, 0);
                    changedOffset.run();
                })
                .setPositiveButton("Done", null)
                .show();
        controls.setOnDismissListener(d -> cancelPendingNudgeAnnouncement.run());
        sourceOnly.setOnCheckedChangeListener((button, enabled) ->
                controls.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setText(enabled ? "Reset source" : "Reset track"));
        Runnable reload = () -> {
            controls.dismiss();
            if (Objects.equals(currentTrackUri, trackUri) && activeLyricsTrack != null) loadTrack(activeLyricsTrack);
        };
        lineOnly.setOnCheckedChangeListener((view, enabled) -> {
            prefs.edit().putBoolean("lyrics_line_only", enabled).apply();
            reload.run();
        });
        romanizedToggle.setOnCheckedChangeListener((view, enabled) -> {
            prefs.edit().putBoolean(LyricsPhase3Settings.PREF_SHOW_ROMANIZED, enabled).apply();
            reload.run();
        });
        Runnable refreshBoth = () -> {
            controls.dismiss();
            WordTimedLyrics.providerChanged(trackUri);
        };
        source.setOnClickListener(view -> chooseLyricsSource(activity, id, refreshBoth));
        retry.setOnClickListener(view -> refreshBoth.run());
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            meaning.setOnLongClickListener(view -> {
                lyricsProbeDialog = new android.app.AlertDialog.Builder(activity).setTitle("Genius checks")
                        .setItems(new String[]{"Hold result for 15 seconds", "Close lyrics with lookup open",
                                "Close lyrics with story open", "Close lyrics with search open", "Close lyrics with override open"}, (dialog, choice) -> {
                            if (activeLyricsTrack == null || overlayActivity != activity || !controls.isShowing()
                                    || !Objects.equals(currentTrackUri, trackUri)) return;
                            controls.dismiss();
                            closeGeniusSession();
                            FrameLayout host = overlayHost;
                            if (choice >= 2) {
                                String stage = new String[]{"Story", "Search", "Override"}[choice - 2];
                                geniusSession = GeniusLyrics.show(activity, activeLyricsTrack,
                                        () -> overlayHost == host && overlayActivity == activity && Objects.equals(currentTrackUri, trackUri),
                                        new GeniusDialogSession.DebugTeardown(stage, () -> dismissOverlay(false)));
                                return;
                            }
                            geniusSession = GeniusLyrics.probe(activity, activeLyricsTrack,
                                    () -> overlayHost == host && overlayActivity == activity && Objects.equals(currentTrackUri, trackUri),
                                    choice == 0 ? null : () -> dismissOverlay(false));
                        }).show();
                return true;
            });
        }
        meaning.setOnClickListener(view -> {
            if (activeLyricsTrack == null || !Objects.equals(currentTrackUri, trackUri)) return;
            controls.dismiss();
            closeGeniusSession();
            geniusSession = GeniusLyrics.show(activity, activeLyricsTrack, () -> overlayActivity == activity && Objects.equals(currentTrackUri, trackUri));
        });
        align.setOnClickListener(view -> {
            SpotifyTrack playing = References.getTrackTitle(lpparm, bridge);
            if (syncSource == null || playing == null || !trackUri.equals(playing.uri)
                    || !trackUri.equals(currentTrackUri)) return;
            int session = translationSession.get();
            long freshDuration = verifiedLyricsDuration(playing);
            long verifiedDuration = freshDuration > 0 ? freshDuration : lyricsRecordingDuration;
            controls.dismiss();
            LocalLyricsAlignment.choose(activity, id, verifiedDuration, syncSource, () -> {
                if (overlayActivity != activity || translationSession.get() != session
                        || !trackUri.equals(currentTrackUri)) return false;
                SpotifyTrack now = References.getTrackTitle(lpparm, bridge);
                return now != null && trackUri.equals(now.uri);
            }, refreshBoth);
        });
    }

    private void chooseLyricsSource(Activity activity, String id, Runnable changed) {
        int session = translationSession.get();
        LyricsSourceDialog.show(activity, id, () -> {
            if (overlayActivity != activity || translationSession.get() != session || dismissing || syncEditor != null)
                return false;
            SpotifyTrack now = References.getTrackTitle(lpparm, bridge);
            return now != null && ("spotify:track:" + id).equals(now.uri) && now.uri.equals(currentTrackUri);
        }, changed);
    }

    private android.widget.ScrollView scrollTimingControls(Activity activity, View controls) {
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(controls);
        return scroll;
    }

    private LyricsSubmitter parseLyricsSubmitter(JsonElement element) {
        if (element == null || !element.isJsonObject()) return null;

        JsonObject object = element.getAsJsonObject();
        String username = getOptionalJsonString(object, "username");
        if (username == null || username.isBlank()) return null;

        return new LyricsSubmitter(username.trim(), getOptionalJsonString(object, "avatar"));
    }

    private String getOptionalJsonString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) return null;

        String result = value.getAsString();
        return result == null || result.isBlank() ? null : result.trim();
    }

    private void addSubmitterCredit(Activity activity, LinearLayout lyricsContainer,
                                    String trackUri, LyricsSubmitter submitter) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView avatarView = new ImageView(activity);
        int avatarSize = dpToPx(24, activity);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(avatarSize, avatarSize);
        avatarParams.setMarginEnd(dpToPx(8, activity));
        avatarView.setLayoutParams(avatarParams);
        avatarView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable avatarShape = new GradientDrawable();
        avatarShape.setShape(GradientDrawable.OVAL);
        avatarShape.setColor(Color.TRANSPARENT);
        avatarView.setBackground(avatarShape);
        avatarView.setClipToOutline(true);
        avatarView.setContentDescription(References.getString(R.string.lyrics_avatar_for, submitter.username));
        avatarView.setVisibility(View.GONE);

        TextView usernameView = new TextView(activity);
        usernameView.setText(References.getString(R.string.lyrics_synced_by, submitter.username));
        usernameView.setTextSize(14f);
        usernameView.setTextColor(Color.LTGRAY);

        row.addView(avatarView);
        row.addView(usernameView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(dpToPx(30, activity), dpToPx(8, activity), dpToPx(30, activity), 0);
        lyricsContainer.addView(row, rowParams);
        scrollFollowers.add(row);

        if (submitter.avatarUrl == null) return;

        Request avatarRequest;
        try {
            avatarRequest = new Request.Builder().url(submitter.avatarUrl).build();
        } catch (IllegalArgumentException exception) {
            XposedBridge.log("[SpotifyPlus] Invalid submitter avatar URL");
            return;
        }

        Call avatarCall = SHARED_HTTP_CLIENT.newCall(avatarRequest);
        activeSubmitterAvatarCall = avatarCall;
        avatarCall.enqueue(new Callback() {
            @Override
            public void onResponse(@NotNull Call call, @NotNull Response response) {
                Bitmap avatar = null;
                try (Response closeableResponse = response) {
                    if (closeableResponse.isSuccessful() && closeableResponse.body() != null) {
                        avatar = BitmapFactory.decodeStream(closeableResponse.body().byteStream());
                    }
                }

                Bitmap downloadedAvatar = avatar;
                activity.runOnUiThread(() -> {
                    if (activeSubmitterAvatarCall != call) return;
                    activeSubmitterAvatarCall = null;
                    if (downloadedAvatar == null || !Objects.equals(trackUri, currentTrackUri)
                            || avatarView.getParent() == null) return;

                    avatarView.setImageBitmap(downloadedAvatar);
                    avatarView.setVisibility(View.VISIBLE);
                });
            }

            @Override
            public void onFailure(@NotNull Call call, @NotNull IOException exception) {
                if (activeSubmitterAvatarCall == call) activeSubmitterAvatarCall = null;
                if (!call.isCanceled()) XposedBridge.log("[SpotifyPlus] Failed to load submitter avatar");
            }
        });
    }

    private static final class LyricsSubmitter {
        final String username;
        final String avatarUrl;

        LyricsSubmitter(String username, String avatarUrl) {
            this.username = username;
            this.avatarUrl = avatarUrl;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void renderSyllableLyrics(Activity activity, TransformedLyrics transformedLyrics,
                                      LinearLayout lyricsContainer,
                                      SpotifyTrack track, String writtenBy, LyricsSubmitter submitter) {
        List<View> lines = new ArrayList<>();
        vocalGroups = new HashMap<>();
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean newScrollingSystem = prefs.getBoolean("experiment_scroll", true);
        currentLineSpacingMode = prefs.getString("line_spacing", "default");

        int lineSpacing = getConfiguredLineSpacingDp(currentLineSpacingMode);
        int fontSize = getConfiguredFontSizeSp(currentLineSpacingMode);

        SyllableSyncedLyrics lyrics = transformedLyrics.lyrics.syllableLyrics;
        boolean showRomanized = LyricsPhase3Settings.isShowRomanized(prefs);
        firstRendered.clear();
        oppositeGroups = backingGroups = providerTranslations = renderedRomanized = 0;

        int i = 0;
        for (var vocalGroup : lyrics.content) {
            if (vocalGroup instanceof Interlude) {
                Interlude interlude = (Interlude) vocalGroup;
                RelativeLayout topGroup = new RelativeLayout(activity);
                topGroup.setClipToPadding(false);
                topGroup.setClipChildren(false);

                FlexboxLayout vocalGroupContainer = new FlexboxLayout(activity.getApplicationContext());
                vocalGroupContainer.setClipToPadding(false);
                vocalGroupContainer.setClipChildren(false);

                if (interlude.time.startTime == 0) {
                    RelativeLayout.MarginLayoutParams params = new RelativeLayout.LayoutParams(
                            RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                    params.setMargins(dpToPx(30, activity), dpToPx(40, activity), 0, 0);
                    vocalGroupContainer.setLayoutParams(params);
                } else {
                    RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                            RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                    params.setMargins(dpToPx(30, activity), dpToPx(20, activity), 0, 0);
                    vocalGroupContainer.setLayoutParams(params);

                    if (i != lyrics.content.size() - 1 && isOppositeAlignedLyric(lyrics.content.get(i + 1))) {
                        params.addRule(RelativeLayout.ALIGN_PARENT_END);
                        params.setMargins(0, dpToPx(20, activity), dpToPx(30, activity), 0);
                    }
                }

                List<SyncableVocals> visual = new ArrayList<>();
                visual.add(new InterludeVisual(vocalGroupContainer, interlude, activity));
                vocalGroups.put(vocalGroupContainer, visual);

                // Check opposite alignment

                topGroup.addView(vocalGroupContainer);
                lines.add(topGroup);
            } else if (vocalGroup instanceof SyllableVocalSet) {
                SyllableVocalSet set = (SyllableVocalSet) vocalGroup;

                RelativeLayout evenMoreTopGroup = new RelativeLayout(activity);
                evenMoreTopGroup.setClipToPadding(false);
                evenMoreTopGroup.setClipChildren(false);

                LinearLayout topGroup = new LinearLayout(activity);
                topGroup.setOrientation(LinearLayout.VERTICAL);
                topGroup.setClipToPadding(false);
                topGroup.setClipChildren(false);
                RelativeLayout.LayoutParams parms = new RelativeLayout.LayoutParams(
                        RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                parms.setMargins(dpToPx(25, activity), dpToPx(lineSpacing, activity), dpToPx(35, activity), 0);

                topGroup.setLayoutParams(parms);

                FlexboxLayout vocalGroupContainer = new FlexboxLayout(activity.getApplicationContext());
                vocalGroupContainer.setFlexWrap(FlexWrap.WRAP);
                vocalGroupContainer.setClipToPadding(false);
                vocalGroupContainer.setClipChildren(false);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                vocalGroupContainer.setLayoutParams(params);
                vocalGroupContainer.setPadding(dpToPx(6, activity), dpToPx(4, activity), dpToPx(6, activity),
                        dpToPx(4, activity));

                if (set.oppositeAligned) {
                    oppositeGroups++;
                    noteRendered("OppositeAligned", set.lead.startTime);
                    parms.addRule(RelativeLayout.ALIGN_PARENT_END);
                    parms.setMargins(dpToPx(35, activity), dpToPx(lineSpacing, activity), dpToPx(25, activity), 0);

                    vocalGroupContainer.setJustifyContent(JustifyContent.FLEX_END);
                }

                topGroup.addView(vocalGroupContainer);
                evenMoreTopGroup.addView(topGroup);
                lines.add(evenMoreTopGroup);

                List<SyllableVocals> vocals = new ArrayList<>();
                double startTime = set.lead.startTime;
                boolean leadHasSyllableRomanized = showRomanized && hasSyllableRomanization(set.lead.syllables);
                String groupRomanized = showRomanized && !leadHasSyllableRomanized
                        ? LyricsPhase3Settings.firstNonBlank(set.lead.romanizedText, set.romanizedText) : "";

                SyllableVocals sv = set.lead.syllables.isEmpty() ? null : new SyllableVocals(vocalGroupContainer, set.lead.syllables, false, leadHasSyllableRomanized,
                        set.oppositeAligned, activity, fontSize);
                if (sv != null && leadHasSyllableRomanized) {
                    renderedRomanized++;
                    noteRendered("RomanizedText", set.lead.startTime);
                }
                ActivityChangedListener followVocal = info -> {
                    View lineView = (View) info.view.getParent().getParent();
                    View scrollView = (View) lyricsContainer.getParent();

                    currentActiveLineView = lineView;
                    onActiveLineChanged(info.view, lyricsContainer);

                    if (newScrollingSystem) {
                        experimentalScrollToNewLine(lineView, lyricsContainer, info.immediate);
                    } else {
                        scrollToNewLine(lineView, (ScrollView) scrollView, info.immediate);
                    }
                };

                if (sv != null) { sv.activityChanged.addListener(followVocal); vocals.add(sv); }

                if (set.background != null && !set.background.isEmpty()) {
                    FlexboxLayout backgroundVocalGroupContainer = new FlexboxLayout(activity.getApplicationContext());
                    backgroundVocalGroupContainer.setFlexWrap(FlexWrap.WRAP);
                    backgroundVocalGroupContainer.setClipToPadding(false);
                    backgroundVocalGroupContainer.setClipChildren(false);
                    backgroundVocalGroupContainer.setJustifyContent(
                            set.oppositeAligned ? JustifyContent.FLEX_END : JustifyContent.FLEX_START);
                    topGroup.addView(backgroundVocalGroupContainer);
                    backgroundVocalGroupContainer.setPadding(dpToPx(6, activity), 0, dpToPx(6, activity), 0);

                    for (var backgroundVocal : set.background) {
                        startTime = Math.min(startTime, backgroundVocal.startTime);
                        if (backgroundVocal.syllables.isEmpty()) continue;
                        SyllableVocals backing = new SyllableVocals(backgroundVocalGroupContainer, backgroundVocal.syllables, true,
                                showRomanized && hasSyllableRomanization(backgroundVocal.syllables), set.oppositeAligned, activity, fontSize);
                        if (sv == null) backing.activityChanged.addListener(followVocal);
                        vocals.add(backing);
                    }
                    if (backgroundVocalGroupContainer.getChildCount() > 0) {
                        backingGroups++;
                        noteRendered("Background", set.lead.startTime);
                    }
                }

                TextView romanizedSubLine = null;
                if (!groupRomanized.isBlank()) {
                    romanizedSubLine = new TextView(activity);
                    romanizedSubLine.setText(groupRomanized);
                    romanizedSubLine.setTextColor(Color.argb(217, 255, 255, 255));
                    romanizedSubLine.setTextSize(Math.max(16f, fontSize * 0.62f));
                    romanizedSubLine.setTypeface(References.beautifulFont.get());
                    romanizedSubLine.setPadding(dpToPx(6, activity), 0, dpToPx(6, activity), dpToPx(2, activity));
                    if (set.oppositeAligned) {
                        romanizedSubLine.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_END);
                        romanizedSubLine.setGravity(Gravity.END);
                    }
                    topGroup.addView(romanizedSubLine, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    renderedRomanized++;
                    noteRendered("RomanizedText", set.lead.startTime);
                }

                FlexboxLayout translationContainer = createTranslationContainer(activity, set.oppositeAligned);
                topGroup.addView(translationContainer);

                final double finalStartTime = startTime;
                int radius = dpToPx(8, activity);
                final GradientDrawable highlightBackground = new GradientDrawable();
                highlightBackground.setColor(Color.WHITE);
                highlightBackground.setCornerRadius(radius);
                highlightBackground.setAlpha(0);
                highlightBackground.mutate();
                vocalGroupContainer.setBackground(highlightBackground);

                View.OnTouchListener seekTouchListener = createSeekAndLongPressTouchListener(activity, lyricsContainer, highlightBackground);
                vocalGroupContainer.setOnTouchListener(seekTouchListener);
                translationContainer.setOnTouchListener(seekTouchListener);
                if (romanizedSubLine != null) romanizedSubLine.setOnTouchListener(seekTouchListener);

                View.OnClickListener seekClickListener = (v) -> {
                    resumeAutoFollowAfterTap(lyricsContainer);
                    performLyricsSeek(finalStartTime);
                };
                vocalGroupContainer.setOnClickListener(seekClickListener);
                translationContainer.setOnClickListener(seekClickListener);
                if (romanizedSubLine != null) romanizedSubLine.setOnClickListener(seekClickListener);
                String syllableLineText = LyricsTranslationMapper.reconstructLine(set.lead.syllables);
                attachLongPressShare(topGroup, topGroup, syllableLineText);
                attachLongPressShare(vocalGroupContainer, topGroup, syllableLineText);
                attachLongPressShare(translationContainer, topGroup, syllableLineText);
                if (romanizedSubLine != null) attachLongPressShare(romanizedSubLine, topGroup, syllableLineText);

                CopyOnWriteArrayList<SyncableVocals> syncedVocals = new CopyOnWriteArrayList<>(vocals);
                vocalGroups.put(vocalGroupContainer, syncedVocals);
                if (sv != null) {
                    TranslationBinding binding = TranslationBinding.forSyllables(
                        syllableLineText, topGroup,
                        vocalGroupContainer, translationContainer, syncedVocals, sv,
                        set.lead.syllables, set.oppositeAligned, fontSize);
                    String translatedText = set.lead.translatedText != null && !set.lead.translatedText.isBlank()
                            ? set.lead.translatedText : set.translatedText;
                    String translationLanguage = set.lead.translationLanguage != null && !set.lead.translationLanguage.isBlank()
                            ? set.lead.translationLanguage : set.translationLanguage;
                    if (translatedText != null && !translatedText.isBlank()
                            && translationLanguage != null && !translationLanguage.isBlank()) {
                        binding.providerTranslation = translatedText;
                        binding.providerLanguage = translationLanguage;
                        providerTranslations++;
                        noteRendered("TranslatedText", set.lead.startTime);
                    }
                    translationBindings.add(binding);
                }
            }

            i++;
        }

        lines.forEach(lyricsContainer::addView);
        registerLineRoots(lines);

        if (!writtenBy.isBlank()) {
            TextView writtenByTextView = new TextView(activity.getApplicationContext());
            writtenByTextView.setText(References.getString(R.string.written_by, writtenBy));
            writtenByTextView.setTextSize(16f);
            writtenByTextView.setTypeface(References.beautifulFont.get());
            writtenByTextView.setTextColor(Color.parseColor("#f5f5f5"));

            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(dpToPx(30, activity), dpToPx(20, activity), dpToPx(30, activity), 0);
            writtenByTextView.setLayoutParams(p);

            lyricsContainer.addView(writtenByTextView);
            scrollFollowers.add(writtenByTextView);
        }

        if (communitySynced) {
            TextView credit = new TextView(activity);
            credit.setText(References.getString(R.string.ui_community_synced)); credit.setTextSize(14f); credit.setTextColor(Color.LTGRAY);
            LinearLayout.LayoutParams creditParams = new LinearLayout.LayoutParams(-1, -2);
            creditParams.setMargins(dpToPx(30, activity), dpToPx(8, activity), dpToPx(30, activity), 0);
            lyricsContainer.addView(credit, creditParams); scrollFollowers.add(credit);

            if (submitter != null) addSubmitterCredit(activity, lyricsContainer, track.uri, submitter);
        }
        View spacer = new View(activity);
        LinearLayout.LayoutParams spacerParams = new LinearLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT,
                dpToPx(180, activity));
        spacer.setLayoutParams(spacerParams);
        lyricsContainer.addView(spacer);

        lyricsContainer.post(() -> {
            computeLogicalLayout(lyricsContainer);

            update(vocalGroups, track.position / 1000d, 1.0d / 60d, true);
            updateProgress(track.position, vocalGroups);
            applyHeaderFadeToLines();
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void renderLineLyrics(Activity activity, TransformedLyrics transformedLyrics,
                                  LinearLayout lyricsContainer,
                                  SpotifyTrack track, String writtenBy) {
        List<View> lines = new ArrayList<>();
        vocalGroups = new HashMap<>();
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean newScrollingSystem = prefs.getBoolean("experiment_scroll", true);
        currentLineSpacingMode = prefs.getString("line_spacing", "default");

        LineSyncedLyrics lyrics = transformedLyrics.lyrics.lineLyrics;
        boolean showRomanized = LyricsPhase3Settings.isShowRomanized(prefs);
        firstRendered.clear();
        oppositeGroups = backingGroups = providerTranslations = renderedRomanized = 0;
        int lineSpacing = getConfiguredLineSpacingDp(currentLineSpacingMode);
        int fontSize = getConfiguredFontSizeSp(currentLineSpacingMode);

        int i = 0;
        for (var vocalGroup : lyrics.content) {
            if (vocalGroup instanceof Interlude) {
                Interlude interlude = (Interlude) vocalGroup;

                RelativeLayout topGroup = new RelativeLayout(activity);
                topGroup.setClipToPadding(false);
                topGroup.setClipChildren(false);

                FlexboxLayout vocalGroupContainer = new FlexboxLayout(activity.getApplicationContext());
                vocalGroupContainer.setClipToPadding(false);
                vocalGroupContainer.setClipChildren(false);

                if (interlude.time.startTime == 0) {
                    RelativeLayout.MarginLayoutParams params = new RelativeLayout.LayoutParams(
                            RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                    params.setMargins(dpToPx(30, activity), dpToPx(40, activity), 0, 0);
                    vocalGroupContainer.setLayoutParams(params);
                } else {
                    RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                            RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                    params.setMargins(dpToPx(30, activity), dpToPx(20, activity), 0, 0);
                    vocalGroupContainer.setLayoutParams(params);

                    if (i != lyrics.content.size() - 1 && isOppositeAlignedLyric(lyrics.content.get(i + 1))) {
                        params.addRule(RelativeLayout.ALIGN_PARENT_END);
                        params.setMargins(0, dpToPx(20, activity), dpToPx(30, activity), 0);
                    }
                }

                List<SyncableVocals> visual = new ArrayList<>();
                visual.add(new InterludeVisual(vocalGroupContainer, interlude, activity));
                vocalGroups.put(vocalGroupContainer, visual);

                topGroup.addView(vocalGroupContainer);
                lines.add(topGroup);
            } else if (vocalGroup instanceof LineVocal) {
                LineVocal vocal = (LineVocal) vocalGroup;

                RelativeLayout topGroup = new RelativeLayout(activity);
                topGroup.setClipToPadding(false);
                topGroup.setClipChildren(false);

                FlexboxLayout vocalGroupContainer = new FlexboxLayout(activity.getApplicationContext());
                vocalGroupContainer.setFlexWrap(FlexWrap.WRAP);
                vocalGroupContainer.setClipToPadding(false);
                vocalGroupContainer.setClipChildren(false);
                LinearLayout lineStack = new LinearLayout(activity);
                lineStack.setOrientation(LinearLayout.VERTICAL);
                lineStack.setClipToPadding(false);
                lineStack.setClipChildren(false);
                RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                        RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
                params.setMargins(dpToPx(25, activity), dpToPx(lineSpacing, activity), dpToPx(35, activity), 0);

                if (vocal.oppositeAligned) {
                    oppositeGroups++;
                    noteRendered("OppositeAligned", vocal.startTime);
                    params.addRule(RelativeLayout.ALIGN_PARENT_END);
                    params.setMargins(dpToPx(35, activity), dpToPx(lineSpacing, activity), dpToPx(25, activity), 0);
                    vocalGroupContainer.setJustifyContent(JustifyContent.FLEX_END);
                }

                lineStack.setLayoutParams(params);
                vocalGroupContainer.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                vocalGroupContainer.setPadding(dpToPx(6, activity), dpToPx(4, activity), dpToPx(6, activity), dpToPx(4, activity));
                lineStack.addView(vocalGroupContainer);
                FlexboxLayout translationContainer = createTranslationContainer(activity, vocal.oppositeAligned);
                lineStack.addView(translationContainer);
                topGroup.addView(lineStack);

                LineVocals lv = new LineVocals(vocalGroupContainer, vocal, showRomanized, activity, fontSize, false);
                if (showRomanized && vocal.romanizedText != null && !vocal.romanizedText.isBlank()) {
                    renderedRomanized++;
                    noteRendered("RomanizedText", vocal.startTime);
                }
                lv.activityChanged.addListener(info -> {
                    View lineView = topGroup;
                    View scrollView = (View) lyricsContainer.getParent();

                    currentActiveLineView = lineView;
                    onActiveLineChanged(info.view, lyricsContainer);

                    if (newScrollingSystem) {
                        experimentalScrollToNewLine(lineView, lyricsContainer, info.immediate);
                    } else {
                        scrollToNewLine(lineView, (ScrollView) scrollView, info.immediate);
                    }
                });

                CopyOnWriteArrayList<SyncableVocals> syncedVocals = new CopyOnWriteArrayList<>();
                syncedVocals.add(lv);
                vocalGroups.put(vocalGroupContainer, syncedVocals);
                TranslationBinding binding = TranslationBinding.forLine(vocal.text, lineStack,
                        vocalGroupContainer, translationContainer, syncedVocals, vocal, lv, fontSize);
                if (vocal.translatedText != null && !vocal.translatedText.isBlank()
                        && vocal.translationLanguage != null && !vocal.translationLanguage.isBlank()) {
                    binding.providerTranslation = vocal.translatedText;
                    binding.providerLanguage = vocal.translationLanguage;
                    providerTranslations++;
                    noteRendered("TranslatedText", vocal.startTime);
                }
                translationBindings.add(binding);

                final double finalStartTime = lv.startTime;
                int radius = dpToPx(8, activity);
                final GradientDrawable highlightBackground = new GradientDrawable();
                highlightBackground.setColor(Color.WHITE);
                highlightBackground.setCornerRadius(radius);
                highlightBackground.setAlpha(0);
                highlightBackground.mutate();
                vocalGroupContainer.setBackground(highlightBackground);

                View.OnTouchListener seekTouchListener = createSeekAndLongPressTouchListener(activity, lyricsContainer, highlightBackground);
                vocalGroupContainer.setOnTouchListener(seekTouchListener);
                translationContainer.setOnTouchListener(seekTouchListener);

                View.OnClickListener seekClickListener = (v) -> {
                    resumeAutoFollowAfterTap(lyricsContainer);
                    performLyricsSeek(finalStartTime);
                };
                vocalGroupContainer.setOnClickListener(seekClickListener);
                translationContainer.setOnClickListener(seekClickListener);
                attachLongPressShare(topGroup, topGroup, vocal.text);
                attachLongPressShare(vocalGroupContainer, topGroup, vocal.text);
                attachLongPressShare(translationContainer, topGroup, vocal.text);

                lines.add(topGroup);
            }
            i++;
        }

        lines.forEach(lyricsContainer::addView);
        registerLineRoots(lines);

        if (!writtenBy.isBlank()) {
            TextView writtenByTextView = new TextView(activity.getApplicationContext());
            writtenByTextView.setText(References.getString(R.string.written_by, writtenBy));
            writtenByTextView.setTextSize(16f);
            writtenByTextView.setTypeface(References.beautifulFont.get());
            writtenByTextView.setTextColor(Color.parseColor("#f5f5f5"));

            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(dpToPx(30, activity), dpToPx(20, activity), dpToPx(30, activity), 0);
            writtenByTextView.setLayoutParams(p);

            lyricsContainer.addView(writtenByTextView);
            scrollFollowers.add(writtenByTextView);
        }

        View spacer = new View(activity);
        LinearLayout.LayoutParams spacerParams = new LinearLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT,
                dpToPx(180, activity));
        spacer.setLayoutParams(spacerParams);
        lyricsContainer.addView(spacer);

        lyricsContainer.post(() -> {
            computeLogicalLayout(lyricsContainer);

            update(vocalGroups, track.position / 1000d, 1.0d / 60d, true);
            updateProgress(track.position, vocalGroups);
            applyHeaderFadeToLines();
        });
    }

    private void update(Map<FlexboxLayout, List<SyncableVocals>> vocalGroups, double timestamp, double deltaTime,
                        boolean skipped) {
        try {
            for (var vocalGroup : vocalGroups.values()) {
                for (var vocal : vocalGroup) {
                    vocal.animate(timestamp, deltaTime, skipped);
                }
            }
        } catch (Exception e) {
            XposedBridge.log(e);
        }
    }

    private long lastUpdatedAt = 0;
    private double lastTimestamp = 0;

    private void updateProgress(long initialPosition, Map<FlexboxLayout, List<SyncableVocals>> groups) {
        var frames = Choreographer.getInstance();
        if (progressFrameCallback != null) frames.removeFrameCallback(progressFrameCallback);
        final String uri = currentTrackUri;
        if (overlayActivity == null) return;
        final var prefs = overlayActivity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        final var clock = new LyricsPlaybackClock(initialPosition);
        lastUpdatedAt = android.os.SystemClock.elapsedRealtime();
        progressFrameCallback = new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) {
                if (stop || this != progressFrameCallback || !Objects.equals(currentTrackUri, uri)) return;
                long now = android.os.SystemClock.elapsedRealtime();
                long position = com.lenerd46.spotifyplus.api2.Api2Runtime.isEnabled()
                        ? com.lenerd.spotifyplus.module.scripting.SpotifyServices.lyricsPosition(uri) : -1;
                if (position < 0 && clock.needsSample(now, isPlaying)) {
                    position = References.getCurrentPlaybackPosition(bridge, lpparm);
                }
                double time = clock.seconds(now, position, isPlaying, LyricsOffsetStore.effectiveMs(prefs, uri, timingOwner));
                if (time != lastTimestamp || clock.firstFrame()) {
                    update(groups, time, Math.max(0.001d, (now - lastUpdatedAt) / 1000d),
                            Math.abs(time - lastTimestamp) > 0.075d || clock.firstFrame());
                    lastTimestamp = time;
                }
                lastUpdatedAt = now;
                if (!stop && this == progressFrameCallback) frames.postFrameCallback(this);
            }
        };
        frames.postFrameCallback(progressFrameCallback);
    }

    private void registerLineRoots(List<View> roots) {
        lineRoots.clear();
        lineIndex.clear();

        for (int i = 0; i < roots.size(); i++) {
            View v = roots.get(i);
            lineRoots.add(v);
            lineIndex.put(v, i);
        }

        activeLineIndex = -1;
        lastAppliedActiveIndex = Integer.MIN_VALUE;
        lastBlurAllowed = true;
    }

    private void onActiveLineChanged(View anyViewInsideLine, LinearLayout lyricsContainer) {
        View root = findLineRoot(anyViewInsideLine, lyricsContainer);
        if (root == null)
            return;

        Integer idx = lineIndex.get(root);
        if (idx == null)
            idx = lineRoots.indexOf(root);
        if (idx == null || idx < 0)
            return;

        activeLineIndex = idx;

        lyricsContainer.post(() -> {
            applyCurrentLineTranslations();
            applyLineFocusEffects();
        });
    }

    private View findLineRoot(View v, LinearLayout lyricsContainer) {
        View cur = v;
        while (cur != null) {
            ViewParent p = cur.getParent();
            if (p == lyricsContainer)
                return cur;
            if (!(p instanceof View))
                return null;
            cur = (View) p;
        }
        return null;
    }

    private void applyLineFocusEffects() {
        if (isCalmerMotionMode(overlayActivity)) {
            if (lastBlurAllowed) {
                clearAllLineBlur();
                lastBlurAllowed = false;
            }
            lastAppliedActiveIndex = activeLineIndex;
            return;
        }
        boolean blurAllowed = isFollowingPlayback && !isUserInteracting;

        // if user is scrolling or we aren't following playback, clear everything
        if (!blurAllowed) {
            if (lastBlurAllowed) {
                clearAllLineBlur();
                lastBlurAllowed = false;
            }
            return;
        }

        lastBlurAllowed = true;

        if (activeLineIndex < 0) {
            clearAllLineBlur();
            return;
        }

        // no need to redo if same active line and blur is allowed
        if (activeLineIndex == lastAppliedActiveIndex)
            return;
        lastAppliedActiveIndex = activeLineIndex;

        for (int i = 0; i < lineRoots.size(); i++) {
            View line = lineRoots.get(i);

            int dist = Math.abs(i - activeLineIndex);
            int bucket = Math.min(dist, BLUR_MAX_DISTANCE);

            float radiusDp = BLUR_LEVELS_DP[bucket];
            float radiusPx = dpToPxF(radiusDp, line);

            setLineBlur(line, radiusPx);
        }
    }

    private void clearAllLineBlur() {
        for (View line : lineRoots) {
            setLineBlur(line, 0f);
        }
    }

    private float dpToPxF(float dp, View v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp,
                v.getResources().getDisplayMetrics());
    }

    private void setLineBlur(View line, float radiusPx) {
        // No blur requested → clear effect
        if (radiusPx <= 0.01f) {
            RenderEffectCompat.clear(line);
            // optional: drop hardware layer if you want
            // line.setLayerType(View.LAYER_TYPE_NONE, null);
            return;
        }

        // optional: force hardware layer for performance stability
        // line.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        RenderEffectCompat.blur(line, radiusPx);
    }

    private static final class RenderEffectCompat {
        private static boolean checked;
        private static boolean available;

        private static Class<?> cRenderEffect;
        private static java.lang.reflect.Method mCreateBlurEffect;
        private static java.lang.reflect.Method mSetRenderEffect;

        // cache by integer px so we aren’t allocating a new effect constantly
        private static final Map<Integer, Object> blurCache = new HashMap<>();

        private static void ensure() {
            if (checked)
                return;
            checked = true;

            try {
                cRenderEffect = Class.forName("android.graphics.RenderEffect");
                mCreateBlurEffect = cRenderEffect.getMethod(
                        "createBlurEffect",
                        float.class, float.class, android.graphics.Shader.TileMode.class);
                mSetRenderEffect = View.class.getMethod("setRenderEffect", cRenderEffect);
                available = true;
            } catch (Throwable t) {
                available = false;
            }
        }

        static void blur(View v, float radiusPx) {
            ensure();
            if (!available)
                return;

            try {
                int key = Math.max(1, Math.round(radiusPx));
                Object effect = blurCache.get(key);
                if (effect == null) {
                    effect = mCreateBlurEffect.invoke(null, (float) key, (float) key,
                            android.graphics.Shader.TileMode.CLAMP);
                    blurCache.put(key, effect);
                }
                mSetRenderEffect.invoke(v, effect);
            } catch (Throwable ignored) {
            }
        }

        static void clear(View v) {
            ensure();
            if (!available)
                return;

            try {
                mSetRenderEffect.invoke(v, new Object[]{null});
            } catch (Throwable ignored) {
            }
        }
    }

    private void experimentalScrollToNewLine(View activeLine, LinearLayout lyricsContainer, boolean immediate) {
        if (isUserInteracting || !isFollowingPlayback)
            return;

        View finalLine = activeLine;
        while (finalLine.getParent() != lyricsContainer && finalLine.getParent() != null) {
            finalLine = (View) finalLine.getParent();
        }

        int finalActiveIndex = lineRoots.indexOf(finalLine);
        if(finalActiveIndex == -1) return;
        final View finalLineForCalc = finalLine;

        lyricsContainer.post(() -> {
            try {
                if (lyricsContainer.getParent() instanceof View) {
                    viewportHeight = ((View) lyricsContainer.getParent()).getHeight();
                }
                if (viewportHeight <= 0)
                    return;

                int activeLineTop = finalLineForCalc.getTop();
                int activeLineHeight = finalLineForCalc.getHeight();

                float scrollPositionRatio = overlayActivity != null && overlayActivity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE ? 0.48f : SCROLL_POSITION_RATIO;
                int screenTargetY = (int) (viewportHeight * scrollPositionRatio) - (activeLineHeight / 2);

                double newGlobalOffset = screenTargetY - activeLineTop;
                targetScrollOffset = newGlobalOffset;

                limitScrollBounds(lyricsContainer);
                lyricsContainer.setTranslationY(0f);
                clearHeaderFade();
                clearAllLineBlur();
                lastAppliedActiveIndex = Integer.MIN_VALUE;
                long longestDelay = 0L;
                float overscan = (float)viewportHeight * 0.35f;
                for(int i = 0; i < lineRoots.size(); i++) {
                    View line = lineRoots.get(i);
                    float targetTranslation = (float)targetScrollOffset + getFocusedPairOffsetPx(line);
                    float currentTop = line.getTop() + line.getTranslationY();
                    float targetTop = line.getTop() + targetTranslation;
                    boolean nearViewport = currentTop + line.getHeight() >= -overscan && currentTop <= viewportHeight + overscan || targetTop + line.getHeight() >= -overscan && targetTop <= viewportHeight + overscan;
                    line.animate().cancel();
                    if(immediate || !nearViewport) {
                        line.setTranslationY(targetTranslation);
                        continue;
                    }
                    boolean calmerMotion = isCalmerMotionMode(lyricsContainer.getContext());
                    int distance = Math.abs(i - finalActiveIndex);
                    long delay = calmerMotion ? 0L : (i == finalActiveIndex ? 0L : i < finalActiveIndex ? Math.round(distance * LINE_ANIMATION_DELAY_MS * 0.3d) : distance * LINE_ANIMATION_DELAY_MS);
                    long duration = calmerMotion ? Math.min(180L, LINE_ANIMATION_DURATION_MS) : LINE_ANIMATION_DURATION_MS;
                    longestDelay = Math.max(longestDelay, delay);
                    line.animate().translationY(targetTranslation).setStartDelay(delay).setDuration(duration).setInterpolator(new DecelerateInterpolator(1.6f)).start();
                }
                for(View follower : scrollFollowers) {
                    float targetTranslation = (float)targetScrollOffset;
                    float currentTop = follower.getTop() + follower.getTranslationY();
                    float targetTop = follower.getTop() + targetTranslation;
                    boolean nearViewport = currentTop + follower.getHeight() >= -overscan && currentTop <= viewportHeight + overscan || targetTop + follower.getHeight() >= -overscan && targetTop <= viewportHeight + overscan;
                    follower.animate().cancel();
                    if(immediate || !nearViewport) {
                        follower.setTranslationY(targetTranslation);
                        continue;
                    }
                    boolean calmerMotion = isCalmerMotionMode(lyricsContainer.getContext());
                    long delay = calmerMotion ? 0L : Math.max(0, lineRoots.size() - finalActiveIndex) * LINE_ANIMATION_DELAY_MS;
                    long duration = calmerMotion ? Math.min(180L, LINE_ANIMATION_DURATION_MS) : LINE_ANIMATION_DURATION_MS;
                    longestDelay = Math.max(longestDelay, delay);
                    follower.animate().translationY(targetTranslation).setStartDelay(delay).setDuration(duration).setInterpolator(new DecelerateInterpolator(1.6f)).start();
                }
                lyricsContainer.removeCallbacks(finishLineScrollEffects);
                if(immediate) finishLineScrollEffects.run();
                else lyricsContainer.postDelayed(finishLineScrollEffects, (isCalmerMotionMode(lyricsContainer.getContext()) ? Math.min(180L, LINE_ANIMATION_DURATION_MS) : LINE_ANIMATION_DURATION_MS) + longestDelay);
            } catch (Exception e) {
                XposedBridge.log(e);
            }
        });
    }

    private void resumeAutoFollowAfterTap(LinearLayout lyricsContainer) {
        isUserInteracting = false;
        isFollowingPlayback = true;

        if (inertiaAnimator != null) {
            inertiaAnimator.cancel();
            inertiaAnimator = null;
        }

        lyricsContainer.setTranslationY(0f);
        for(View line : lineRoots) {
            line.animate().cancel();
            line.setTranslationY((float)targetScrollOffset + getFocusedPairOffsetPx(line));
        }
        for(View follower : scrollFollowers) {
            follower.animate().cancel();
            follower.setTranslationY((float)targetScrollOffset);
        }

        lyricsContainer.post(() -> {
            applyCurrentLineTranslations();
            applyLineFocusEffects();
            applyHeaderFadeToLines();
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private boolean handleTouchSurfaceEvent(View touchSurface, LinearLayout contentContainer, MotionEvent event) {
        rightContainer.setAlpha(1f);

        boolean result = gestureDetector.onTouchEvent(event);

        if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
            isUserInteracting = false;
            limitScrollBounds(contentContainer);
            touchSurface.post(finishLineScrollEffects);

            if (!isFollowingPlayback && currentActiveLineView != null) {
                View parent = (View) contentContainer.getParent();
                if (parent != null) {
                    float viewportH = parent.getHeight();

                    float activeTop = currentActiveLineView.getTop() + currentActiveLineView.getTranslationY();
                    float activeBottom = activeTop + currentActiveLineView.getHeight();

                    boolean visible = activeBottom > 0 && activeTop < viewportH;

                    if (visible) {
                        isFollowingPlayback = true;
                        contentContainer.post(this::applyLineFocusEffects);
                    }
                }
            }
        }

        return result;
    }

    private void computeLogicalLayout(LinearLayout container) {
        logicalLineTops.clear();
        lineBaseOffsets.clear();

        int width = container.getWidth();
        if (width == 0) {
            width = container.getResources().getDisplayMetrics().widthPixels;
        }

        int widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        container.measure(widthSpec, heightSpec);

        int y = container.getPaddingTop();

        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) child.getLayoutParams();

            y += lp.topMargin;
            logicalLineTops.put(child, y);
            y += child.getMeasuredHeight() + lp.bottomMargin;
        }

        contentHeight = y + container.getPaddingBottom();

        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            Integer logicalTop = logicalLineTops.get(child);
            if (logicalTop == null)
                continue;

            int actualTop = child.getTop();
            lineBaseOffsets.put(child, (double) (logicalTop - actualTop));
        }

        View parent = (View) container.getParent();
        if (parent != null) {
            viewportHeight = parent.getHeight();
        }
    }

    private int getConfiguredLineSpacingDp(String spacingMode) {
        switch (spacingMode) {
            case "compact":
                return 32;
            case "spacious":
                return 42;
            case "more":
                return 46;
            case "max":
                return 46;
            default:
                return 36;
        }
    }

    private int getConfiguredFontSizeSp(String spacingMode) {
        boolean landscape = overlayActivity != null && overlayActivity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        switch(spacingMode) {
            case "compact": return 28;
            case "spacious": return landscape ? 31 : 36;
            case "more":
            case "max": return landscape ? 32 : 38;
            default: return landscape ? 30 : 34;
        }
    }

    private boolean isOppositeAlignedLyric(Object lyric) {
        return lyric instanceof SyllableVocalSet ? ((SyllableVocalSet)lyric).oppositeAligned : lyric instanceof LineVocal && ((LineVocal)lyric).oppositeAligned;
    }

    private static boolean hasSyllableRomanization(List<SyllableMetadata> syllables) {
        if (syllables == null) return false;
        for (SyllableMetadata syllable : syllables) {
            if (syllable != null && syllable.romanizedText != null && !syllable.romanizedText.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private boolean isMaxPairSpacingEnabled() {
        return currentLineSpacingMode.equals("max");
    }

    private float getFocusedPairIsolationAmountPx(View anyLine) {
        float vh = (float) viewportHeight;

        if (vh <= 0f) {
            ViewParent parent = anyLine.getParent();
            if (parent instanceof View) {
                vh = ((View) parent).getHeight();
            }
        }

        float min = dpToPxF(300f, anyLine);
        float max = dpToPxF(320f, anyLine);

        if (vh <= 0f)
            return min;

        float preferred = vh * 0.35f;
        return Math.max(min, Math.min(max, preferred));
    }

    private float getFocusedPairOffsetPx(View line) {
        if (!isMaxPairSpacingEnabled())
            return 0f;
        if (activeLineIndex < 0)
            return 0f;

        Integer idxObj = lineIndex.get(line);
        if (idxObj == null) {
            int idx = lineRoots.indexOf(line);
            if (idx < 0)
                return 0f;
            idxObj = idx;
        }

        int idx = idxObj;
        int nextIndex = Math.min(activeLineIndex + 1, lineRoots.size() - 1);

        float isolation = getFocusedPairIsolationAmountPx(line);

        if (idx < activeLineIndex) {
            return -isolation;
        }

        if (idx > nextIndex) {
            return isolation;
        }

        return 0f;
    }

    private void applyCurrentLineTranslations() {
        for (View line : lineRoots) {
            float translation = (float)targetScrollOffset + getFocusedPairOffsetPx(line);
            if(Math.abs(line.getTranslationY() - translation) > 0.1f) line.setTranslationY(translation);
        }
        for(View follower : scrollFollowers) if(Math.abs(follower.getTranslationY() - (float)targetScrollOffset) > 0.1f) follower.setTranslationY((float)targetScrollOffset);

        applyHeaderFadeToLines();
    }

    private void applyImmediateScrollOffset(LinearLayout contentContainer, double offset) {
        targetScrollOffset = offset;
        limitScrollBounds(contentContainer);
        contentContainer.setTranslationY(0f);
        for(View line : lineRoots) line.setTranslationY((float)targetScrollOffset + getFocusedPairOffsetPx(line));
        for(View follower : scrollFollowers) follower.setTranslationY((float)targetScrollOffset);
    }

    private void applyHeaderFadeToLines() {
        if (headerFadeAnchor == null || lineRoots.isEmpty())
            return;
        if (!headerFadeAnchor.isAttachedToWindow())
            return;

        float fadeDistancePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                HEADER_FADE_DISTANCE_DP,
                headerFadeAnchor.getResources().getDisplayMetrics());

        int[] headerLoc = new int[2];
        headerFadeAnchor.getLocationInWindow(headerLoc);
        float headerBottomInWindow = headerLoc[1] + headerFadeAnchor.getHeight();
        ViewParent lineParent = lineRoots.get(0).getParent();
        if(!(lineParent instanceof View)) return;
        int[] containerLoc = new int[2];
        ((View)lineParent).getLocationInWindow(containerLoc);

        for (View line : lineRoots) {
            if (line == null || !line.isAttachedToWindow())
                continue;

            float lineTopInWindow = containerLoc[1] + line.getTop() + line.getTranslationY();
            float lineBottomInWindow = lineTopInWindow + line.getHeight();
            float lineCenterInWindow = (lineTopInWindow + lineBottomInWindow) * 0.5f;

            float distanceBelowHeader = lineCenterInWindow - headerBottomInWindow;

            float alpha;
            if (distanceBelowHeader <= 0f) {
                alpha = HEADER_FADE_MIN_ALPHA;
            } else if (distanceBelowHeader >= fadeDistancePx) {
                alpha = 1f;
            } else {
                float t = distanceBelowHeader / fadeDistancePx;
                t = t * t * (3f - 2f * t);
                alpha = HEADER_FADE_MIN_ALPHA + ((1f - HEADER_FADE_MIN_ALPHA) * t);
            }

            if(Math.abs(line.getAlpha() - alpha) > 0.005f) line.setAlpha(alpha);
        }
    }

    private void clearHeaderFade() {
        for (View line : lineRoots) {
            if (line != null) {
                line.setAlpha(1f);
            }
        }
    }

    private ValueAnimator lyricsScrollAnimator = new ValueAnimator();

    private void scrollToNewLine(View activeLine, ScrollView scrollView, boolean immediate) {
        scrollView.post(() -> {
            final int scrollViewHeight = scrollView.getHeight();
            final int lineHeight = activeLine.getHeight();
            final int lineTopInSv = activeLine.getTop();
            final int targetScrollY = lineTopInSv - (scrollViewHeight / 3) + (lineHeight / 2);
            final int scrollY = scrollView.getScrollY();
            final int lineBottom = lineTopInSv + activeLine.getHeight();

            final View content = scrollView.getChildAt(0);
            final int maxScrollY = content.getHeight() - scrollViewHeight;
            final int targetScroll = Math.max(0, Math.min(targetScrollY, maxScrollY));

            if (lyricsScrollAnimator != null && lyricsScrollAnimator.isRunning()) {
                lyricsScrollAnimator.cancel();
            }

            if (immediate || (!scrollView.isPressed() && lineTopInSv >= scrollY
                    && lineBottom <= scrollY + scrollViewHeight)) {
                lyricsScrollAnimator = ValueAnimator.ofFloat(scrollView.getScrollY(), targetScroll);
                lyricsScrollAnimator.setDuration(400);
                lyricsScrollAnimator.setInterpolator(new DecelerateInterpolator());

                lyricsScrollAnimator.addUpdateListener(animation -> {
                    float value = (float) animation.getAnimatedValue();
                    scrollView.scrollTo(0, (int) value);
                });

                lyricsScrollAnimator.start();
            }

            activeLine.setPivotY(activeLine.getHeight() / 2.0f);
            activeLine.animate().scaleX(1.008f).scaleY(1.008f).setDuration(400)
                    .setInterpolator(new OvershootInterpolator());
        });
    }

    private Bitmap getBitmap(Context context, String id) {
        if (id == null || id.isBlank()) return null;
        Bitmap cached = COVER_BITMAP_CACHE.get(id);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        HttpURLConnection connection = null;
        java.io.File download = null;
        try {
            connection = (HttpURLConnection) new URL(com.lenerd46.spotifyplus.ArtworkSource.url(id)).openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            download = java.io.File.createTempFile("lyrics-cover-", ".img", context.getCacheDir());
            try (InputStream input = connection.getInputStream();
                 java.io.OutputStream output = new java.io.FileOutputStream(download)) {
                byte[] buffer = new byte[8192];
                int total = 0, count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) return null;
                    total += count;
                    if (total > 4 * 1024 * 1024) return null;
                    output.write(buffer, 0, count);
                }
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(download.getAbsolutePath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 512) {
                options.inSampleSize *= 2;
            }
            if (Thread.currentThread().isInterrupted()) return null;
            options.inJustDecodeBounds = false;
            Bitmap decoded = BitmapFactory.decodeFile(download.getAbsolutePath(), options);
            if (decoded != null) {
                COVER_BITMAP_CACHE.put(id, decoded);
            }
            return decoded;
        } catch (IOException e) {
            XposedBridge.log(e);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
            if (download != null) download.delete();
        }
    }

    private TrackAnalysis getTrackAnalysis(String id) {
        Gson gson = new Gson();

        Request request = new Request.Builder().url("https://api.reccobeats.com/v1/audio-features?ids=" + id).get()
                .build();

        try (Response response = SHARED_HTTP_CLIENT.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                Handler mainHandler = new Handler(Looper.getMainLooper());
                mainHandler.post(() -> {
                    Toast.makeText(References.currentActivity, References.getString(R.string.ui_failed_to_get_track_analysis), Toast.LENGTH_LONG)
                            .show();
                });

                return TrackAnalysis.defaultTrack;
            }

            String body = response.body().string();
            return gson.fromJson(body, TrackAnalysis.class);
        } catch (IOException e) {
            Handler mainHandler = new Handler(Looper.getMainLooper());
            mainHandler.post(() -> {
                Toast.makeText(References.currentActivity, References.getString(R.string.ui_failed_to_get_track_analysis), Toast.LENGTH_LONG).show();
            });

            return TrackAnalysis.defaultTrack;
        }
    }

    private Drawable createTranslationIcon(Activity context) {
        int size = dpToPx(24, context);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.parseColor("#E6FFFFFF"));
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);

        paint.setTextSize(size * 0.55f);
        canvas.drawText("A", size * 0.34f, size * 0.62f, paint);
        paint.setTextSize(size * 0.38f);
        canvas.drawText("文", size * 0.72f, size * 0.78f, paint);

        return new BitmapDrawable(context.getResources(), bitmap);
    }

    private enum TranslationKind {
        SYLLABLE,
        LINE,
        STATIC
    }

    private static final class TranslationBinding {
        final TranslationKind kind;
        final String sourceText;
        final ViewGroup lineStack;
        final View originalView;
        final FlexboxLayout translationContainer;
        final CopyOnWriteArrayList<SyncableVocals> animationGroup;
        final List<SyllableMetadata> sourceSyllables;
        final LineVocal lineVocal;
        final TextView staticOriginal;
        final TextView staticTranslation;
        final boolean oppositeAligned;
        final int fontSize;
        final SyllableVocals originalSyllableVocals;
        final LineVocals originalLineVocals;
        SyllableVocals translatedSyllableVocals;
        LineVocals translatedLineVocals;
        boolean hasTranslation;
        String providerTranslation;
        String providerLanguage;

        boolean hasProviderTranslation(String language) {
            return providerTranslation != null && !providerTranslation.isBlank() && providerLanguage != null
                    && language.equalsIgnoreCase(LyricsTranslationService.normalizeTargetLanguage(providerLanguage));
        }

        private TranslationBinding(TranslationKind kind, String sourceText, ViewGroup lineStack,
                View originalView, FlexboxLayout translationContainer,
                CopyOnWriteArrayList<SyncableVocals> animationGroup,
                List<SyllableMetadata> sourceSyllables, LineVocal lineVocal,
                TextView staticOriginal, TextView staticTranslation,
                boolean oppositeAligned, int fontSize,
                SyllableVocals originalSyllableVocals, LineVocals originalLineVocals) {
            this.kind = kind;
            this.sourceText = sourceText == null ? "" : sourceText.trim();
            this.lineStack = lineStack;
            this.originalView = originalView;
            this.translationContainer = translationContainer;
            this.animationGroup = animationGroup;
            this.sourceSyllables = sourceSyllables;
            this.lineVocal = lineVocal;
            this.staticOriginal = staticOriginal;
            this.staticTranslation = staticTranslation;
            this.oppositeAligned = oppositeAligned;
            this.fontSize = fontSize;
            this.originalSyllableVocals = originalSyllableVocals;
            this.originalLineVocals = originalLineVocals;
        }

        View getTranslationView() {
            return kind == TranslationKind.STATIC ? staticTranslation : translationContainer;
        }

        static TranslationBinding forSyllables(String sourceText, ViewGroup lineStack,
                FlexboxLayout originalContainer, FlexboxLayout translationContainer,
                CopyOnWriteArrayList<SyncableVocals> animationGroup,
                SyllableVocals originalVocals, List<SyllableMetadata> sourceSyllables,
                boolean oppositeAligned, int fontSize) {
            return new TranslationBinding(TranslationKind.SYLLABLE, sourceText, lineStack,
                    originalContainer, translationContainer, animationGroup, sourceSyllables,
                    null, null, null, oppositeAligned, fontSize, originalVocals, null);
        }

        static TranslationBinding forLine(String sourceText, ViewGroup lineStack,
                FlexboxLayout originalContainer, FlexboxLayout translationContainer,
                CopyOnWriteArrayList<SyncableVocals> animationGroup, LineVocal lineVocal,
                LineVocals originalVocals, int fontSize) {
            return new TranslationBinding(TranslationKind.LINE, sourceText, lineStack,
                    originalContainer, translationContainer, animationGroup, null, lineVocal,
                    null, null, lineVocal.oppositeAligned, fontSize, null, originalVocals);
        }

        static TranslationBinding forStatic(String sourceText, ViewGroup lineStack,
                TextView staticOriginal, TextView staticTranslation) {
            return new TranslationBinding(TranslationKind.STATIC, sourceText, lineStack,
                    staticOriginal, null, null, null, null, staticOriginal,
                    staticTranslation, false, 26, null, null);
        }
    }

    private Drawable createChevronDownIcon(Activity context) {
        int size = dpToPx(24, context);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        Paint paint = new Paint();
        paint.setColor(Color.parseColor("#B3B3B3"));
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dpToPx(2, context));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);

        float scale = size / 24f;

        Path path = new Path();
        path.moveTo(6f * scale, 9f * scale);
        path.lineTo(12f * scale, 15f * scale);
        path.lineTo(18f * scale, 9f * scale);

        canvas.drawPath(path, paint);

        return new BitmapDrawable(context.getResources(), bitmap);
    }

    int dpToPx(int dp, Activity activity) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp,
                activity.getResources().getDisplayMetrics());
    }

    private static class TopFadeLayout extends FrameLayout {
        private boolean authoring;
        private GridLayout.LayoutParams authoringPreviousParams;
        void setAuthoring(boolean authoring) {
            if (this.authoring == authoring) return;
            this.authoring = authoring;
            if (authoring && getLayoutParams() instanceof GridLayout.LayoutParams) {
                authoringPreviousParams = new GridLayout.LayoutParams((GridLayout.LayoutParams) getLayoutParams());
                GridLayout.LayoutParams p = new GridLayout.LayoutParams(authoringPreviousParams);
                p.rowSpec = GridLayout.spec(1, 1f); p.height = 0; p.setGravity(Gravity.FILL); setLayoutParams(p);
            } else if (!authoring && authoringPreviousParams != null) {
                setLayoutParams(authoringPreviousParams); authoringPreviousParams = null;
            }
            invalidate();
        }
        private final Paint fadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bottomFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint solidPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private LinearGradient fadeShader;
        private LinearGradient bottomFadeShader;
        private int fadeHeightPx;
        private int bottomClipInset;
        private OnTouchListener gestureTouchListener;

        public TopFadeLayout(Context context, int fadeHeightPx) {
            super(context);
            this.fadeHeightPx = fadeHeightPx;
            setWillNotDraw(false);

            fadePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            bottomFadePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));

            solidPaint.setColor(0xFFFFFFFF);
            solidPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setGestureTouchListener(OnTouchListener gestureTouchListener) {
            this.gestureTouchListener = gestureTouchListener;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            boolean gestureHandled = !authoring && gestureTouchListener != null && gestureTouchListener.onTouch(this, event);
            if (authoring && event.getActionMasked() == MotionEvent.ACTION_DOWN && getParent() != null)
                getParent().requestDisallowInterceptTouchEvent(true);
            boolean handled = super.dispatchTouchEvent(event);
            if (authoring && (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) && getParent() != null)
                getParent().requestDisallowInterceptTouchEvent(false);
            return handled || gestureHandled || authoring;
        }

        public void setFadeHeightPx(int fadeHeightPx) {
            this.fadeHeightPx = fadeHeightPx;
            rebuildShader();
            invalidate();
        }

        public void setBottomClipInset(int bottomClipInset) {
            int boundedInset = Math.max(0, Math.min(bottomClipInset, getHeight()));
            if(this.bottomClipInset == boundedInset) return;
            this.bottomClipInset = boundedInset;
            rebuildShader();
            invalidate();
        }

        private void rebuildShader() {
            if (getWidth() <= 0 || getHeight() <= 0 || fadeHeightPx <= 0) {
                fadeShader = null;
                bottomFadeShader = null;
                fadePaint.setShader(null);
                bottomFadePaint.setShader(null);
                return;
            }

            fadeShader = new LinearGradient(
                    0f, 0f,
                    0f, fadeHeightPx,
                    0x00FFFFFF,
                    0xFFFFFFFF,
                    Shader.TileMode.CLAMP);
            fadePaint.setShader(fadeShader);
            int contentBottom = Math.max(0, getHeight() - bottomClipInset);
            int bottomFadeTop = Math.max(0, contentBottom - fadeHeightPx);
            bottomFadeShader = new LinearGradient(0f, bottomFadeTop, 0f, contentBottom, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            bottomFadePaint.setShader(bottomFadeShader);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildShader();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (authoring) { super.dispatchDraw(canvas); return; }
            int contentBottom = Math.max(0, getHeight() - bottomClipInset);
            int save = canvas.saveLayer(0, 0, getWidth(), contentBottom, null);
            canvas.clipRect(0, 0, getWidth(), contentBottom);

            super.dispatchDraw(canvas);

            if (fadeHeightPx > 0) {
                if (fadeShader != null) {
                    canvas.drawRect(0, 0, getWidth(), fadeHeightPx, fadePaint);
                }

                canvas.drawRect(0, fadeHeightPx, getWidth(), contentBottom, solidPaint);
            }
            if(bottomClipInset > 0 && bottomFadeShader != null) canvas.drawRect(0, Math.max(0, contentBottom - fadeHeightPx), getWidth(), contentBottom, bottomFadePaint);

            canvas.restoreToCount(save);
        }
    }

    private static class InteractionFrameLayout extends FrameLayout {
        private final Runnable interaction;
        private View header;
        private boolean lyricsGesture;
        private boolean moved;
        private float downRawY;

        InteractionFrameLayout(Context context, Runnable interaction) {
            super(context);
            this.interaction = interaction;
        }

        void setHeader(View header) {
            this.header = header;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if(action == MotionEvent.ACTION_DOWN) {
                lyricsGesture = header == null || event.getY() >= header.getBottom();
                downRawY = event.getRawY();
                moved = false;
                if(lyricsGesture) getParent().requestDisallowInterceptTouchEvent(true);
            } else if(action == MotionEvent.ACTION_MOVE && lyricsGesture) {
                getParent().requestDisallowInterceptTouchEvent(true);
                float distance = event.getRawY() - downRawY;
                int touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if(Math.abs(distance) > touchSlop) moved = true;
                if(distance > touchSlop) interaction.run();
            }
            boolean handled = super.dispatchTouchEvent(event);
            if(action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if(lyricsGesture) getParent().requestDisallowInterceptTouchEvent(false);
                if(action == MotionEvent.ACTION_UP && lyricsGesture && !moved) interaction.run();
                lyricsGesture = false;
            }
            return handled;
        }
    }
}
