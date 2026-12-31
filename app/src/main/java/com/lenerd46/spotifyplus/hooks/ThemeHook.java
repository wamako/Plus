package com.lenerd46.spotifyplus.hooks;

import com.lenerd46.spotifyplus.theme.AlbumArtworkGradient;
import com.lenerd46.spotifyplus.theme.AlbumGradientColors;
import com.lenerd46.spotifyplus.theme.AnimatedThemeBackground;
import com.lenerd46.spotifyplus.theme.AnimatedThemePalette;
import com.lenerd46.spotifyplus.theme.ArtworkColorExtractor;
import com.lenerd46.spotifyplus.theme.ArtworkColorExtractor.Swatches;
import com.lenerd46.spotifyplus.theme.ArtworkUrlResolver;
import com.lenerd46.spotifyplus.theme.NativePaletteRefresh;
import com.lenerd46.spotifyplus.theme.PaletteColors;
import com.lenerd46.spotifyplus.theme.ThemeChromeState;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import com.lenerd46.spotifyplus.theme.GlassThemeTint;
import com.lenerd46.spotifyplus.theme.ThemePaletteGenerator;
import com.lenerd46.spotifyplus.theme.UnifiedThemeStore;
import com.lenerd46.spotifyplus.features.GlassStyle;
import com.lenerd46.spotifyplus.theme.StatusIconColors;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class ThemeHook extends SpotifyHook {
    private static ClassLoader appearanceLoader;
    private static final Map<View,AlbumGradientBinding> albumGradients = Collections.synchronizedMap(new WeakHashMap<>());
    private static boolean artworkStyleEnabled() {
        return paletteEnabled() || !appearance().artworkGradients()
                || appearance().preset()!=com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.BALANCED;
    }

    private static final class AlbumGradientBinding {
        Drawable original;
        ColorStateList tint;
        AlbumArtworkGradient replacement;
        Integer artwork;

        void update(View target,Integer extracted) {
            if(extracted!=null) artwork=extracted;
            if(!artworkStyleEnabled()) {
                if(replacement!=null && target.getBackground()==replacement) {
                    if(original!=null && replacement.artworkFilter()!=null) original.setColorFilter(replacement.artworkFilter());
                    target.setBackground(original);
                    target.setBackgroundTintList(tint);
                }
                replacement=null;
                original=null;
                tint=null;
                return;
            }
            if(replacement==null || target.getBackground()!=replacement) {
                original=target.getBackground();
                tint=target.getBackgroundTintList();
                int start=artwork==null?baseBackground():artwork|0xff000000;
                if(artwork==null && original instanceof GradientDrawable gradient) {
                    int[] colors=gradient.getColors();
                    if(colors!=null && colors.length>0) start=colors[0];
                }
                replacement=new AlbumArtworkGradient(start,ThemeHook::baseBackground,ThemeHook::usesAnimatedBackground);
                target.setBackgroundTintList(null);
                target.setBackground(replacement);
            } else if(extracted!=null) replacement.updateArtwork(extracted|0xff000000);
            target.invalidate();
        }
    }
    private static void bindAlbumGradient(View target,Integer extracted) {
        if(target==null) return;
        albumGradients.computeIfAbsent(target,view->new AlbumGradientBinding()).update(target,extracted);
    }
    private static void refreshAlbumGradients() {
        List<View> roots;
        synchronized (albumGradients) { roots=new ArrayList<>(albumGradients.keySet()); }
        for(View view:roots) {
            if(view!=null && view.isAttachedToWindow()) {
                AlbumGradientBinding binding=albumGradients.get(view);
                if(binding!=null) binding.update(view,null);
            }
        }
    }
    private static com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig appearance() {
        return com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
    }
    private static boolean paletteEnabled() { return themeEnabled || appearance().paletteModified(); }
    private static int themeColor(int custom,int original) { return themeEnabled ? custom : original; }
    private static int accentHighlightColor() { return appearance().highContrastAccent(themeColor(ACCENT_HIGHLIGHT,0xff3be477),effectiveBase()); }
    private static int accentPressColor() { return appearance().highContrastAccent(themeColor(ACCENT_PRESS,0xff1abc54),effectiveBase()); }
    private static int announcementColor() { return themeColor(ANNOUNCEMENT,0xff539df5); }
    private static int decorativeColor() { return themeColor(DECORATIVE,0xffffffff); }
    private static int decorativeSubduedColor() { return themeColor(DECORATIVE_SUBDUED,0xff292929); }
    private static int negativeColor() { return themeColor(NEGATIVE,0xffed2c3f); }
    private static int warningColor() { return themeColor(WARNING,0xffffa42b); }
    private static int positiveColor() { return themeColor(POSITIVE,0xff1ed760); }
    private static int scrimColor() { return themeColor(SCRIM,0xff000000); }

    private static int effectiveBase() { return appearance().amoled() ? 0xff000000 : appearance().surface(themeEnabled ? BACKGROUND : 0xff121212); }
    private static com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig lastAppearance;
    public static void resumeVisibleFrost(View root) {
        animatedBackground.resumeVisibleFrost(root);
    }

    public static void refreshAppearance() {
        if (appearanceLoader == null) return;
        var next=appearance();
        var previous=lastAppearance;
        lastAppearance=next;
        boolean paletteChanged = previous==null || previous.amoled()!=next.amoled()
                || previous.highContrast()!=next.highContrast()
                || previous.reducedTransparency()!=next.reducedTransparency();
        boolean composeStyleChanged = paletteChanged || previous.style()!=next.style()
                || previous.glassEnabled()!=next.glassEnabled()
                || previous.preset()!=next.preset()
                || previous.scrimAlpha()!=next.scrimAlpha();
        if (paletteChanged) {
            refreshAnimatedBackground();
            ThemeResourcesHook.setEnabled(paletteEnabled());
            onPaletteChanged(appearanceLoader);
        }
        if (!paletteChanged) {
            refreshShortcutCards();
            refreshNavigationFades();
        }
        if (composeStyleChanged) {
            refreshApi2ComposeAppearance();
        }
        animatedBackground.refreshAppearance();
        refreshAlbumGradients();
        if(!paletteChanged && !homeHeaderOriginals.isEmpty()) {
            List<View> headers; synchronized(homeHeaderOriginals){ headers=new ArrayList<>(homeHeaderOriginals.keySet()); }
            for(View header:headers) if(header!=null && header.isAttachedToWindow()) applyHomeHeaderPalette(header);
        }
        Activity activity=visibleActivity.get();
        if (activity!=null && !activity.isDestroyed()) activity.getWindow().getDecorView().invalidate();
    }

    private static void refreshApi2ComposeAppearance() {
        try {
            Class<?> api2Theme = Class.forName("com.lenerd.spotifyplus.module.hooks.ThemeHook");
            try {
                api2Theme.getMethod("refreshForAppearance").invoke(null);
            } catch (NoSuchMethodException fallback) {
                api2Theme.getMethod("forceRefresh").invoke(null);
            }
        } catch (Throwable ignored) {}
    }


    public static final String ANIMATED_BACKGROUND_PREFERENCE = "experiment_animated_theme_background";
    private static volatile boolean animatedBackgroundEnabled;
    private static final AnimatedThemeBackground animatedBackground = new AnimatedThemeBackground();

    private static int baseBackground() {
        return usesAnimatedBackground() ? Color.TRANSPARENT : effectiveBase();
    }

    public static boolean ownsAnimatedSurface(View view) { return usesAnimatedBackground() && animatedBackground.owns(view); }
    public static boolean usesAnimatedBackground() { return themeEnabled && animatedBackgroundEnabled && !appearance().amoled(); }
    private static int textColor() {
        int value = themeEnabled ? TEXT : (usesAnimatedBackground() ? AnimatedThemePalette.TEXT : 0xffffffff);
        if (appearance().highContrast() || appearance().amoled()) return 0xffffffff;
        if (appearance().reducedTransparency()) return ThemeContrast.ensure(value,effectiveBase(),ThemeContrast.bestText(effectiveBase()),4.5);
        return value;
    }
    private static int subduedColor() {
        int value = themeEnabled ? TEXT_SUBDUED : (usesAnimatedBackground() ? AnimatedThemePalette.SUBDUED : 0xffb3b3b3);
        return appearance().highContrast() ? 0xffd4d4d8 : appearance().amoled() ? 0xffb3b3b3 : value;
    }
    private static int amoledTintedSurface(int themeSlot, float tintAmount, int fallbackGray) {
        if (!themeEnabled) return fallbackGray;
        int blended = ThemeContrast.blend(0xff000000, themeSlot | 0xff000000, appearance().highContrast() ? tintAmount * 0.65f : tintAmount) | 0xff000000;
        double minRatio = appearance().highContrast() ? 7.0 : (autoThemeStyle == ThemePaletteGenerator.Style.LIGHT ? 4.5 : 7.0);
        if (ThemeContrast.ratio(0xffffffff, blended) < minRatio) {
            int scrim = ThemeContrast.scrimAlpha(blended, 0, minRatio);
            blended = ThemeContrast.blend(blended, 0xff000000, scrim / 255f) | 0xff000000;
        }
        return blended;
    }
    private static int animatedOrSolid(int themeSlot, int fallback) {
        if (usesAnimatedBackground()) {
            int tinted = AnimatedThemePalette.tintedSurface(themeSlot, autoThemeStyle, appearance().reducedTransparency());
            return appearance().highContrast() ? appearance().surface(themeSlot) : tinted;
        }
        return appearance().surface(themeEnabled ? themeSlot : fallback);
    }
    private static int surfaceColor() {
        if (appearance().amoled()) return amoledTintedSurface(SURFACE, 0.58f, appearance().highContrast() ? 0xff121214 : 0xff0c0c0e);
        return animatedOrSolid(SURFACE, 0xff1f1f1f);
    }
    private static int surfaceHighlight() {
        if (appearance().amoled()) return amoledTintedSurface(SURFACE_HIGHLIGHT, 0.65f, 0xff171719);
        return animatedOrSolid(themeColor(SURFACE_HIGHLIGHT, 0xff2a2a2a), 0xff2a2a2a);
    }
    private static int surfacePress() {
        if (appearance().amoled()) return amoledTintedSurface(SURFACE_PRESS, 0.45f, 0xff08080a);
        return animatedOrSolid(themeColor(SURFACE_PRESS, 0xff191919), 0xff191919);
    }
    private static int tintedColor() {
        if (appearance().amoled()) return amoledTintedSurface(TINTED, 0.60f, 0xff101012);
        return animatedOrSolid(themeColor(TINTED, 0x1affffff), 0x1affffff);
    }
    private static int tintedHighlight() {
        if (appearance().amoled()) return amoledTintedSurface(TINTED_HIGHLIGHT, 0.68f, 0xff18181a);
        return animatedOrSolid(themeColor(TINTED_HIGHLIGHT, 0x24ffffff), 0x24ffffff);
    }
    private static int tintedPress() {
        if (appearance().amoled()) return amoledTintedSurface(TINTED_PRESS, 0.50f, 0xff202022);
        return animatedOrSolid(themeColor(TINTED_PRESS, 0x36ffffff), 0x36ffffff);
    }
    private static int backgroundHighlight() {
        if (appearance().amoled()) return amoledTintedSurface(BACKGROUND_HIGHLIGHT, 0.45f, 0xff050507);
        return animatedOrSolid(themeColor(BACKGROUND_HIGHLIGHT, 0xff1f1f1f), 0xff1f1f1f);
    }
    private static int backgroundPress() {
        if (appearance().amoled()) return 0xff030305;
        return animatedOrSolid(themeColor(BACKGROUND_PRESS, 0xff000000), 0xff000000);
    }
    private static int accentColor() {
        int accent=themeColor(ACCENT,0xff1ed760);
        if(appearance().highContrast()) return appearance().highContrastAccent(accent,effectiveBase());
        return appearance().amoled() ? ensureContrast(accent, effectiveBase(), Color.WHITE, 3.0) : usesAnimatedBackground() ? ensureContrast(accent, 0xFF666666, Color.WHITE, 3.0) : accent;
    }
    /**
     * Ensures active playing track row titles and equalizer icons remain crisply legible
     * on colored Auto Theme backgrounds (e.g., vivid blue/purple covers where same-hue accents
     * can read muted/low-contrast).
     */
    public static int activeTrackAccentColor(int accent, int background, int surface) {
        return ThemePaletteGenerator.activeTrackAccentColor(accent, background, surface);
    }
    private static int activeTrackAccentColor() {
        return activeTrackAccentColor(accentColor(), effectiveBase(), surfaceColor());
    }
    private static int onAccentColor() { return appearance().highContrast()?0xff000000:usesAnimatedBackground() || appearance().amoled() ? bestTextColor(accentColor()) : themeColor(ON_ACCENT,0xff000000); }
    /** Shared palette for Plus-owned settings surfaces, using the active custom/automatic theme. */
    public static int[] settingsPalette() {
        var profile = appearance();
        int background = profile.settingsBackground(themeEnabled ? effectiveBase() : Color.TRANSPARENT);
        int opaqueSurface = themeEnabled
                ? (profile.amoled() ? surfaceColor() : profile.surface(SURFACE))
                : profile.surface(0xff202b27);
        int surface = ThemeContrast.over(opaqueSurface, background);
        int text = themeEnabled ? textColor() : 0xfff5f7f5;
        int accent = profile.highContrastAccent(themeEnabled ? accentColor() : 0xff1ed760, surface);
        return new int[]{background, surface, text, accent};
    }
    private static int navigationFade() {
        int color = usesAnimatedBackground()
                ? AnimatedThemePalette.tintedNavigation(BACKGROUND, autoThemeStyle, appearance().reducedTransparency())
                : baseBackground();
        return appearance().navigationFade(color);
    }

    public static void setAnimatedBackgroundEnabled(boolean enabled, ClassLoader classLoader) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> setAnimatedBackgroundEnabled(enabled, classLoader));
            return;
        }
        animatedBackgroundEnabled = enabled;
        refreshAnimatedBackground();
        onPaletteChanged(classLoader);
        recreateVisibleActivity();
    }

    private static void refreshAnimatedBackground() {
        Activity activity = visibleActivity.get();
        if (usesAnimatedBackground() && activity != null
                && !activity.isFinishing() && !activity.isDestroyed()) {
            animatedBackground.show(activity);
            animatedBackground.refreshTheme();
        } else {
            animatedBackground.hide();
        }
    }

    private static volatile ThemeHook activeInstance;
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> paletteListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile boolean autoThemeEnabled;
    private static volatile ThemePaletteGenerator.Style autoThemeStyle = ThemePaletteGenerator.Style.NEUTRAL;
    private static volatile boolean manualOverridesEnabled;
    private static volatile Map<String, Integer> manualOverrideSlots = Collections.emptyMap();
    private static volatile Swatches lastArtworkSwatches;
    private static volatile boolean api2ThemeOwnerActive;

    public static boolean isCustomThemeActive() { return themeEnabled; }
    public static ThemePaletteGenerator.Style activeAutoThemeStyle() { return autoThemeStyle; }
    public static int paletteGeneration() { return paletteGeneration; }
    public static boolean artworkGlassActive() {
        return themeEnabled && autoThemeEnabled && !(manualOverridesEnabled && manualOverrideSlots.containsKey("surface"));
    }
    public static int activeGlassSurface() {
        return artworkGlassActive() ? GlassThemeTint.artworkSurface(appearance(), BACKGROUND, SURFACE) : SURFACE;
    }
    public static int activeGlassHighlight() { return SURFACE_HIGHLIGHT; }
    public static int activeGlassAccent() { return ACCENT; }
    public static int activeSubduedText() { return subduedColor(); }

    /** Forces an immediate live repaint of mounted Home, chrome, and glass views. */
    public static void forceRefreshMountedViews() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(ThemeHook::forceRefreshMountedViews);
            return;
        }
        try {
            Class.forName("com.lenerd.spotifyplus.module.hooks.ThemeHook")
                    .getMethod("forceRefresh")
                    .invoke(null);
        } catch (Throwable ignored) {}
        onPaletteChanged(appearanceLoader);
        refreshAlbumGradients();
        GlassStyle.refreshForTheme();
        Activity activity = visibleActivity.get();
        if (activity != null && !activity.isDestroyed() && activity.getWindow() != null) {
            View decor = activity.getWindow().getDecorView();
            decor.requestLayout();
            decor.invalidate();
        }
    }

    public static void addPaletteListener(Runnable listener) {
        if (listener != null) paletteListeners.addIfAbsent(listener);
    }

    public static void removePaletteListener(Runnable listener) {
        if (listener != null) paletteListeners.remove(listener);
    }

    public static void setApi2ThemeOwnerActive(boolean active) {
        api2ThemeOwnerActive = active;
    }

    private final SharedPreferences prefs;
    private final Context context;
    private static volatile boolean themeEnabled = false;
    private static volatile Long originalHomeFilterChipColor;
    private static volatile Field homeFilterChipColorField;
    private static volatile Object paletteState;
    private static volatile Method paletteStateRead;
    private static volatile Method paletteStateWrite;
    private static final Handler themeHandler = new Handler(Looper.getMainLooper());
    private volatile Method creativeWorkGetViewMethod;
    private volatile Method encorePaletteAccessor;
    private volatile Method encorePaletteProvider;
    private static final ThreadLocal<Boolean> imageHeaderBody = new ThreadLocal<>();
    private volatile Object modernHomeFilterChipUnselectedStyle;
    private volatile Field modernHomeFilterChipProviderField;
    private volatile boolean modernHomeFilterChipProviderReplaced;

    public static volatile int BACKGROUND = 0xFF121212;
    public static volatile int BACKGROUND_HIGHLIGHT = 0xFF1F1F1F;
    public static volatile int BACKGROUND_PRESS = 0xFF000000;

    public static volatile int SURFACE = 0xFF1F1F1F;
    public static volatile int SURFACE_HIGHLIGHT = 0xFF2A2A2A;
    public static volatile int SURFACE_PRESS = 0xFF191919;

    public static volatile int TINTED = 0x1AFFFFFF;
    public static volatile int TINTED_HIGHLIGHT = 0x24FFFFFF;
    public static volatile int TINTED_PRESS = 0x36FFFFFF;

    public static volatile int TEXT = 0xFFFFFFFF;
    public static volatile int TEXT_SUBDUED = 0xFFB3B3B3;

    public static volatile int ACCENT = 0xFF1ED760;
    public static volatile int ACCENT_HIGHLIGHT = 0xFF3BE477;
    public static volatile int ACCENT_PRESS = 0xFF1ABC54;

    public static volatile int ANNOUNCEMENT = 0xFF539DF5;
    public static volatile int DECORATIVE = 0xFFFFFFFF;
    public static volatile int DECORATIVE_SUBDUED = 0xFF292929;

    public static volatile int NEGATIVE = 0xFFED2C3F;
    public static volatile int WARNING = 0xFFFFA42B;
    public static volatile int POSITIVE = 0xFF1ED760;
    public static volatile int SCRIM = 0xFF000000;
    public static volatile int ON_ACCENT = Color.BLACK;

    private static final Map<Object, Object> encoreCache = new IdentityHashMap<>();
    private static final Map<Object, Object> material3Cache = new IdentityHashMap<>();
    private static final Map<Object, Object> originalEncorePalettes = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> originalMaterialPalettes = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, PaletteColors> nativeViews = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, HomeHeaderOriginal> homeHeaderOriginals=Collections.synchronizedMap(new WeakHashMap<>());
    private record HomeHeaderOriginal(ColorStateList tint, Drawable status, WeakReference<View> fade, int[] fadeColors) {}
    private static final Map<View, Boolean> homeHeaders = Collections.synchronizedMap(new WeakHashMap<>());
    private static final class ShortcutCardRecord {
        final int titleId;
        final ThemeChromeState.SlotRestore<ColorStateList> tint = new ThemeChromeState.SlotRestore<>();
        final ThemeChromeState.SlotRestore<ColorStateList> titleColors = new ThemeChromeState.SlotRestore<>();
        ShortcutCardRecord(int titleId) { this.titleId = titleId; }
    }
    private static final Map<View, ShortcutCardRecord> homeShortcutCards = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, NativeAccentBinding> nativeAccentIcons = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Activity, Integer> activityPaletteGenerations = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile int paletteGeneration;
    private static volatile String lastAppliedPaletteSignature;
    private static int recreationGeneration;

    private static String paletteSignature() {
        return themeEnabled + "|" + artworkGlassActive() + "|" + BACKGROUND + "|" + SURFACE + "|" + animatedBackgroundEnabled + "|" + autoThemeStyle + "|"
                + baseBackground() + "|" + surfaceColor() + "|" + tintedColor() + "|"
                + textColor() + "|" + subduedColor() + "|" + accentColor() + "|" + onAccentColor() + "|"
                + BACKGROUND_HIGHLIGHT + "|" + SURFACE_HIGHLIGHT + "|" + ACCENT_HIGHLIGHT;
    }

    private final ExecutorService artworkExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger artworkRequestGeneration = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> activeArtworkConnection = new java.util.concurrent.atomic.AtomicReference<>();
    private final LruCache<String, Swatches> artworkColorCache = new LruCache<>(64);

    private volatile String lastArtworkUrl;
    private volatile boolean lastArtworkRequestedForAnimation;
    private final Handler paletteHandler = new Handler(Looper.getMainLooper());

    private static WeakReference<Activity> visibleActivity = new WeakReference<>(null);

    public ThemeHook(Context context) {
        this.context = context;
        activeInstance = this;
        com.lenerd46.spotifyplus.features.AppearanceController.initialize(context);
        prefs = context.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        UnifiedThemeStore.State unified = UnifiedThemeStore.loadAndMigrate(context);
        applyUnifiedStateFields(unified, null);
        animatedBackgroundEnabled = prefs.getBoolean(ANIMATED_BACKGROUND_PREFERENCE, false);
        ThemeResourcesHook.setEnabled(paletteEnabled());
        ThemeResourcesHook.applyPalette(baseBackground(), surfaceColor(), tintedColor(), textColor(), subduedColor(), accentColor(), onAccentColor());
    }

    private static void applyUnifiedStateFields(UnifiedThemeStore.State state, Map<String, Integer> activeColors) {
        if (state == null) return;
        themeEnabled = state.enabled;
        autoThemeEnabled = state.autoTheme;
        autoThemeStyle = state.autoThemeStyle;
        manualOverridesEnabled = state.manualOverrides;
        manualOverrideSlots = state.overrideSlots;
        Map<String, Integer> effective = activeColors != null ? activeColors : state.effectiveArtworkColors(lastArtworkSwatches);
        applyLegacySlots(ThemePaletteGenerator.toLegacySlots(effective, state.autoThemeStyle));
    }

    private static void applyLegacySlots(ThemePaletteGenerator.LegacySlots slots) {
        BACKGROUND = slots.background();
        BACKGROUND_HIGHLIGHT = slots.backgroundHighlight();
        BACKGROUND_PRESS = slots.backgroundPress();
        SURFACE = slots.surface();
        SURFACE_HIGHLIGHT = slots.surfaceHighlight();
        SURFACE_PRESS = slots.surfacePress();
        TINTED = slots.tinted();
        TINTED_HIGHLIGHT = slots.tintedHighlight();
        TINTED_PRESS = slots.tintedPress();
        TEXT = slots.text();
        TEXT_SUBDUED = slots.textSubdued();
        ACCENT = slots.accent();
        ACCENT_HIGHLIGHT = slots.accentHighlight();
        ACCENT_PRESS = slots.accentPress();
        ANNOUNCEMENT = slots.announcement();
        DECORATIVE = slots.decorative();
        DECORATIVE_SUBDUED = slots.decorativeSubdued();
        NEGATIVE = slots.negative();
        WARNING = slots.warning();
        POSITIVE = slots.positive();
        SCRIM = slots.scrim();
        ON_ACCENT = slots.onAccent();
    }

    private static volatile long lastSyncedRevision = 0L;

    /** Immediate live synchronization from the unified store or API-2 ThemeHook. */
    public static void syncFromUnified(UnifiedThemeStore.State state, Map<String, Integer> activeColors) {
        syncFromUnified(state, activeColors, 0L, null);
    }

    public static void syncFromUnified(UnifiedThemeStore.State state, Map<String, Integer> activeColors, long revision) {
        syncFromUnified(state, activeColors, revision, null);
    }

    static void syncFromUnified(
            UnifiedThemeStore.State state,
            Map<String, Integer> activeColors,
            long revision,
            ClassLoader classLoader
    ) {
        if (state == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> syncFromUnified(state, activeColors, revision, classLoader));
            return;
        }
        if (revision > 0L && revision < lastSyncedRevision) {
            return;
        }
        if (revision > lastSyncedRevision) {
            lastSyncedRevision = revision;
        }
        applyUnifiedStateFields(state, activeColors);
        String sig = paletteSignature();
        if (sig.equals(lastAppliedPaletteSignature)) {
            if (state.enabled && state.autoTheme && activeColors == null && !api2ThemeOwnerActive) {
                refreshCurrentArtwork(true);
            }
            return;
        }
        refreshAnimatedBackground();
        ThemeResourcesHook.setEnabled(paletteEnabled());
        onPaletteChanged(classLoader != null ? classLoader : appearanceLoader);
        refreshAlbumGradients();
        if (state.enabled && state.autoTheme && activeColors == null && !api2ThemeOwnerActive) {
            refreshCurrentArtwork(true);
        }
    }

    /** Notifies the API-2 ThemeHook on the main thread when a native or bridge commit succeeded. */
    public static void syncApi2FromUnifiedStore(UnifiedThemeStore.State state, long revision) {
        if (state == null) return;
        try {
            Class<?> api2Theme = Class.forName("com.lenerd.spotifyplus.module.hooks.ThemeHook");
            api2Theme.getMethod("syncFromUnifiedStore", UnifiedThemeStore.State.class, long.class)
                    .invoke(null, state, revision);
        } catch (Throwable ignored) {}
    }

    /** Syncs only the live active colors (e.g., during smooth Auto Theme cross-fades) without writing disk. */
    public static void syncLivePalette(boolean enabled, Map<String, Integer> activeColors, ThemePaletteGenerator.Style style) {
        if (activeColors == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> syncLivePalette(enabled, activeColors, style));
            return;
        }
        themeEnabled = enabled;
        if (style != null) autoThemeStyle = style;
        applyLegacySlots(ThemePaletteGenerator.toLegacySlots(activeColors, autoThemeStyle));
        String sig = paletteSignature();
        if (sig.equals(lastAppliedPaletteSignature)) {
            return;
        }
        refreshAnimatedBackground();
        ThemeResourcesHook.setEnabled(paletteEnabled());
        onPaletteChanged(appearanceLoader);
        refreshAlbumGradients();
    }

    public static void setThemeEnabled(boolean enabled, ClassLoader classLoader) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> setThemeEnabled(enabled, classLoader));
            return;
        }
        themeEnabled = enabled;
        refreshAnimatedBackground();
        ThemeResourcesHook.setEnabled(paletteEnabled());
        onPaletteChanged(classLoader != null ? classLoader : appearanceLoader);
        refreshAlbumGradients();
        if (enabled && autoThemeEnabled) {
            refreshCurrentArtwork(true);
        }
    }

    public static void applyCustomTheme(SharedPreferences prefs, ClassLoader classLoader) {
        applyCustomTheme(prefs, classLoader, null);
    }

    public static void applyCustomTheme(
            SharedPreferences prefs,
            ClassLoader classLoader,
            java.util.function.Consumer<UnifiedThemeStore.CommitResult> onResult
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> applyCustomTheme(prefs, classLoader, onResult));
            return;
        }
        ThemeHook instance = activeInstance;
        Context ctx = instance != null ? instance.context : null;
        if (prefs == null || ctx == null) {
            if (onResult != null) {
                onResult.accept(UnifiedThemeStore.CommitResult.unavailableResult("Could not save theme"));
            } else {
                com.lenerd46.spotifyplus.features.FeatureSheets.toast("Could not save theme");
            }
            return;
        }
        Map<String, Object> candidateMap = new java.util.LinkedHashMap<>(prefs.getAll());
        candidateMap.put(UnifiedThemeStore.KEY_PALETTE_SAVED, Boolean.TRUE);
        UnifiedThemeStore.State candidate = UnifiedThemeStore.fromLegacyMap(candidateMap);
        java.io.File jsonFile = new java.io.File(ctx.getFilesDir(), UnifiedThemeStore.THEME_JSON_NAME);
        UnifiedThemeStore.State loadedConfirmed = UnifiedThemeStore.loadConfirmedState(jsonFile);
        UnifiedThemeStore.State previousConfirmed = loadedConfirmed != null ? loadedConfirmed : UnifiedThemeStore.defaultState();
        UnifiedThemeStore.saveLegacyFallbackAsync(
                candidate,
                UnifiedThemeStore.fileWriter(jsonFile),
                previousConfirmed,
                null,
                state -> UnifiedThemeStore.writeToPrefs(prefs, state),
                result -> {
                    if (result.committed) {
                        syncFromUnified(candidate, null, result.revision, classLoader);
                        syncApi2FromUnifiedStore(candidate, result.revision);
                    } else if (onResult == null) {
                        com.lenerd46.spotifyplus.features.FeatureSheets.toast("Could not save theme: " + result.errorMessage);
                    }
                    if (onResult != null) {
                        onResult.accept(result);
                    }
                },
                UnifiedThemeStore.mainThreadExecutor()
        );
    }

    public static void refreshCurrentArtwork(boolean force) {
        ThemeHook instance = activeInstance;
        if (instance == null) return;
        if (force) instance.lastArtworkUrl = null;
        Object state = com.lenerd46.spotifyplus.References.playerState.get();
        if (state != null) {
            instance.handlePlayerState(state);
        } else if (lastArtworkSwatches != null && themeEnabled && autoThemeEnabled) {
            instance.applyArtworkTheme(lastArtworkSwatches);
        }
    }

    public static void onPlayerState(Object state) {
        ThemeHook instance = activeInstance;
        if (instance != null && state != null) {
            instance.handlePlayerState(state);
        }
    }

    private static void loadCustomTheme(SharedPreferences prefs) {
        BACKGROUND = prefs.getInt("theme_background", 0xFF121212);
        BACKGROUND_HIGHLIGHT = prefs.getInt("theme_background_highlight", 0xFF1F1F1F);
        BACKGROUND_PRESS = prefs.getInt("theme_background_press", 0xFF000000);
        SURFACE = prefs.getInt("theme_surface", 0xFF1F1F1F);
        SURFACE_HIGHLIGHT = prefs.getInt("theme_surface_highlight", 0xFF2A2A2A);
        SURFACE_PRESS = prefs.getInt("theme_surface_press", 0xFF191919);
        TINTED = prefs.getInt("theme_tinted", 0x1AFFFFFF);
        TINTED_HIGHLIGHT = prefs.getInt("theme_tinted_highlight", 0x24FFFFFF);
        TINTED_PRESS = prefs.getInt("theme_tinted_press", 0x36FFFFFF);
        TEXT = prefs.getInt("theme_text", 0xFFFFFFFF);
        TEXT_SUBDUED = prefs.getInt("theme_text_subdued", 0xFFB3B3B3);
        ACCENT = prefs.getInt("theme_accent", 0xFF1ED760);
        ACCENT_HIGHLIGHT = prefs.getInt("theme_accent_highlight", 0xFF3BE477);
        ACCENT_PRESS = prefs.getInt("theme_accent_press", 0xFF1ABC54);
        ANNOUNCEMENT = prefs.getInt("theme_announcement", 0xFF539DF5);
        DECORATIVE = prefs.getInt("theme_decorative", 0xFFFFFFFF);
        DECORATIVE_SUBDUED = prefs.getInt("theme_decorative_subdued", 0xFF292929);
        NEGATIVE = prefs.getInt("theme_negative", 0xFFED2C3F);
        WARNING = prefs.getInt("theme_warning", 0xFFFFA42B);
        POSITIVE = prefs.getInt("theme_positive", 0xFF1ED760);
        SCRIM = prefs.getInt("theme_scrim", 0xFF000000);
        ON_ACCENT = prefs.getInt("theme_on_accent", 0xFF000000);
    }

    @Override
    protected void hook() {
        appearanceLoader = lpparm.classLoader;
        com.lenerd46.spotifyplus.features.AppearanceController.addListener(ThemeHook::refreshAppearance);
        hookComposeHosts();
        hookNativeViews();
        hookNativeAccentIcons();
        hookEncorePalette();
        hookMaterial3Palette();

        hookSideDrawerBackground();
        hookHomeShortcutCards();
        hookHomeHeader();
        patchHomeFilterChipColor();
        hookArtworkGradients();

        hookSpotifyConnectColor();
        hookCreativeWorkAlbumHeader();
        hookModernAlbumHeader();
        hookImageHeaderChrome();
        hookImageHeaderBody();
        hookTrackRowColors();
        hookBottomNavigationGradient();

        hookVisibleActivity();

        hookTrackArtworkColor();
    }

    private void hookEncorePalette() {
        try {
            Method paletteAccessor = findEncorePaletteAccessor();
            encorePaletteAccessor = paletteAccessor;
            XposedBridge.log("[SpotifyPlus] Encore palette accessor: " + paletteAccessor);
            XposedBridge.hookMethod(paletteAccessor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object original = param.getResult();
                    if (original == null) return;

                    try {
                        param.setResult(recolorEncorePalette(original));
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            hookEncoreLayoutPalettes(paletteAccessor.getReturnType().getName());

        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookEncoreLayoutPalettes(String paletteClassName) {
        try {
            List<MethodData> layoutThemeMethods = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().returnType(void.class).paramCount(5).addUsingString("EncoreLayoutTheme: Invalid screen dimensions (", StringMatchType.Contains)));
            if (layoutThemeMethods.size() != 1) {
                if (!layoutThemeMethods.isEmpty()) XposedBridge.log("[SpotifyPlus] Could not uniquely identify the Encore layout-theme provider: " + layoutThemeMethods);
                return;
            }
            List<String> layoutThemeParameters = layoutThemeMethods.get(0).getParamTypeNames();
            if (layoutThemeParameters.size() < 3) return;
            String composerClassName = layoutThemeParameters.get(2);
            List<MethodData> paletteResolvers = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(paletteClassName).paramTypes("int", composerClassName)));
            if (paletteResolvers.isEmpty()) return;
            if (paletteResolvers.size() != 1) throw new IllegalStateException("Expected one Encore layout palette resolver for " + paletteClassName + " and " + composerClassName + ", found " + paletteResolvers);
            MethodData paletteResolverData = paletteResolvers.get(0);
            Method paletteResolver = paletteResolverData.getMethodInstance(lpparm.classLoader);
            XposedBridge.log("[SpotifyPlus] Encore layout palette resolver: " + paletteResolver);
            XposedBridge.hookMethod(paletteResolver, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object original = param.getResult();
                    if (original == null) return;
                    try {
                        param.setResult(recolorEncorePalette(original));
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            hookEncorePaletteProviders(paletteResolverData, paletteClassName, composerClassName);
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookEncorePaletteProviders(MethodData paletteResolver, String paletteClassName, String composerClassName) throws Throwable {
        ClassData providerClass = null;
        String contentClassName = null;
        for (MethodData caller : paletteResolver.getCallers()) {
            List<String> parameters = caller.getParamTypeNames();
            if (!"void".equals(caller.getReturnType().getName()) || parameters.size() != 4 || !"int".equals(parameters.get(0)) || !composerClassName.equals(parameters.get(2)) || !"int".equals(parameters.get(3))) continue;
            if (providerClass != null && !providerClass.getName().equals(caller.getDeclaredClassName())) throw new IllegalStateException("Encore layout palette resolver has multiple provider classes: " + paletteResolver.getCallers());
            providerClass = caller.getDeclaredClass();
            contentClassName = parameters.get(1);
        }
        if (providerClass == null) return;
        List<MethodData> paletteProviders = bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(providerClass)).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class).paramTypes(paletteClassName, contentClassName, composerClassName, "int")));
        if (paletteProviders.isEmpty()) throw new IllegalStateException("Could not find the Encore palette providers in " + providerClass.getName());
        for (MethodData providerData : paletteProviders) {
            Method provider = providerData.getMethodInstance(lpparm.classLoader);
            encorePaletteProvider = provider;
            XposedBridge.log("[SpotifyPlus] Encore palette provider: " + provider);
            XposedBridge.hookMethod(provider, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object original = param.args[0];
                    if (original == null) return;
                    try {
                        param.args[0] = recolorEncorePalette(original);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
        }
    }

    private Method findEncorePaletteAccessor() throws Throwable {
        Set<String> paletteClassNames = new HashSet<>();
        var paletteInitializers = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<clinit>").usingNumbers(4278190080L, 4294967295L, 4280229663L, 4279374354L, 4280887593L)));
        for (MethodData initializer : paletteInitializers) {
            for (MethodData invoked : initializer.getInvokes()) {
                if (invoked.isConstructor() && invoked.getParamCount() == 4 && invoked.getDeclaredClass().getFieldCount() == 4) paletteClassNames.add(invoked.getClassName());
            }
        }
        if (paletteClassNames.size() != 1) throw new IllegalStateException("Expected one Encore palette type, found " + paletteClassNames);
        String paletteClassName = paletteClassNames.iterator().next();
        ClassData accessorClass = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().fieldCount(1).methodCount(5).addMethod(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(paletteClassName).paramCount(1)))).single();
        return bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(accessorClass)).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(paletteClassName).paramCount(1))).single().getMethodInstance(lpparm.classLoader);
    }

    private Object recolorEncorePalette(Object original) {
        observePalette();
        original = originalEncorePalettes.getOrDefault(original, original);
        if (!paletteEnabled()) return original;
        synchronized (encoreCache) {
            Object cached = encoreCache.get(original);
            if (cached != null) {
                return cached;
            }

            Object oldBackgrounds = getConstructorField(original, 0, 4);
            int originalBase = findEncoreBaseColor(oldBackgrounds);

            final Object replacement;

            switch (originalBase) {
                case 0xFF121212:
                    replacement = createLightEncorePalette(original, baseBackground(), backgroundHighlight(), backgroundPress());
                    break;

                case 0xFF1F1F1F:
                    replacement = createLightEncorePalette(original, surfaceColor(), surfaceHighlight(), surfacePress());
                    break;

                case 0x1AFFFFFF:
                    replacement = createLightEncorePalette(original, tintedColor(), tintedHighlight(), tintedPress());
                    break;

                case 0xFF1ED760:
                    replacement = createBlueAccentPalette(original);
                    break;

                default:
                    replacement = original;
                    break;
            }

            encoreCache.put(original, replacement);
            if (replacement != original) originalEncorePalettes.put(replacement, original);
            return replacement;
        }
    }

    private Object createLightEncorePalette(Object original, int mainBackground, int mainHighlight, int mainPress) {
        Object oldBackgrounds = getConstructorField(original, 0, 4);
        Object oldElevated = getConstructorField(oldBackgrounds, 0, 5);
        Object oldText = getConstructorField(original, 1, 4);
        Object oldEssential = getConstructorField(original, 2, 4);
        Object oldDecorative = getConstructorField(original, 3, 4);

        Object elevated = XposedHelpers.newInstance(oldElevated.getClass(), packColor(surfaceColor()), packColor(surfaceHighlight()), packColor(surfacePress()));

        Object tinted = XposedHelpers.newInstance(oldElevated.getClass(), packColor(tintedColor()), packColor(tintedHighlight()), packColor(tintedPress()));

        Object backgrounds = XposedHelpers.newInstance(oldBackgrounds.getClass(), elevated, tinted, packColor(mainBackground), packColor(mainHighlight), packColor(mainPress));

        Object text = XposedHelpers.newInstance(oldText.getClass(), packColor(textColor()), packColor(subduedColor()), packColor(accentColor()), packColor(negativeColor()), packColor(warningColor()), packColor(positiveColor()), packColor(announcementColor()));

        Object essential = XposedHelpers.newInstance(oldEssential.getClass(), packColor(textColor()), packColor(subduedColor()), packColor(accentColor()), packColor(negativeColor()), packColor(warningColor()), packColor(positiveColor()), packColor(announcementColor()));

        Object decorative = XposedHelpers.newInstance(oldDecorative.getClass(), packColor(decorativeColor()), packColor(decorativeSubduedColor()));

        return XposedHelpers.newInstance(original.getClass(), backgrounds, text, essential, decorative);
    }

    private Object createBlueAccentPalette(Object original) {
        Object oldBackgrounds = getConstructorField(original, 0, 4);
        Object oldElevated = getConstructorField(oldBackgrounds, 0, 5);
        Object oldText = getConstructorField(original, 1, 4);
        Object oldEssential = getConstructorField(original, 2, 4);
        Object oldDecorative = getConstructorField(original, 3, 4);

        // Compose draws its own fill above the native glass background. Leave a
        // little transmission while preserving the accent and interaction states.
        int fill = usesAnimatedBackground() && !appearance().reducedTransparency() ? (accentColor() & 0x00FFFFFF) | 0xD9000000 : accentColor();
        int highlight = usesAnimatedBackground() && !appearance().reducedTransparency() ? (accentHighlightColor() & 0x00FFFFFF) | 0xE6000000 : accentHighlightColor();
        int press = usesAnimatedBackground() && !appearance().reducedTransparency() ? (accentPressColor() & 0x00FFFFFF) | 0xF2000000 : accentPressColor();
        Object elevated = XposedHelpers.newInstance(oldElevated.getClass(), packColor(fill), packColor(highlight), packColor(press));
        Object tinted = XposedHelpers.newInstance(oldElevated.getClass(), packColor(fill), packColor(highlight), packColor(press));
        Object backgrounds = XposedHelpers.newInstance(oldBackgrounds.getClass(), elevated, tinted, packColor(fill), packColor(highlight), packColor(press));
        int onAccentSubdued = ThemeContrast.ensure(
                ThemeContrast.blend(onAccentColor(), fill | 0xFF000000, 0.22f) | 0xFF000000,
                fill | 0xFF000000, onAccentColor(), 4.5);
        Object text = XposedHelpers.newInstance(oldText.getClass(), packColor(onAccentColor()), packColor(onAccentSubdued), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()));
        Object essential = XposedHelpers.newInstance(oldEssential.getClass(), packColor(onAccentColor()), packColor(onAccentSubdued), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()), packColor(onAccentColor()));
        Object decorative = XposedHelpers.newInstance(oldDecorative.getClass(), packColor(onAccentColor()), packColor(onAccentSubdued));

        return XposedHelpers.newInstance(original.getClass(), backgrounds, text, essential, decorative);
    }

    private void hookMaterial3Palette() {
        try {
            ClassData colorSchemeData = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("ColorScheme(primary=", "surfaceContainerLowest="))).single();
            Method materialThemeMethod = findMaterialThemeMethod(colorSchemeData);
            XposedBridge.log("[SpotifyPlus] Material theme method: " + materialThemeMethod);
            XposedBridge.hookMethod(materialThemeMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object original = param.args[0];
                    if (original == null) return;

                    try {
                        param.args[0] = recolorMaterial3Palette(original);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });

        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private Method findMaterialThemeMethod(ClassData colorSchemeData) throws Throwable {
        String colorSchemeClassName = colorSchemeData.getName();
        List<MethodData> candidates = new ArrayList<>();
        candidates.addAll(bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class).paramTypes(colorSchemeClassName, null, null, null, null, "int"))));
        candidates.addAll(bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class).paramTypes(colorSchemeClassName, null, null, null, null, null, "int"))));
        if (candidates.isEmpty()) throw new IllegalStateException("Could not find the Material theme method for " + colorSchemeClassName);
        MethodData selected = null;
        for (MethodData candidate : candidates) {
            List<String> parameterTypes = candidate.getParamTypeNames();
            if (parameterTypes.size() == 7 && !"int".equals(parameterTypes.get(5))) {
                if (selected != null) throw new IllegalStateException("Found multiple direct Material theme methods: " + candidates);
                selected = candidate;
            }
        }
        if (selected == null && candidates.size() == 1) selected = candidates.get(0);
        if (selected == null) throw new IllegalStateException("Could not uniquely identify the Material theme method: " + candidates);
        return selected.getMethodInstance(lpparm.classLoader);
    }

    private Object recolorMaterial3Palette(Object original) {
        observePalette();
        original = originalMaterialPalettes.getOrDefault(original, original);
        if (!paletteEnabled()) return original;
        synchronized (material3Cache) {
            Object cached = material3Cache.get(original);
            if (cached != null) {
                return cached;
            }

            if (!hasPackedColor(original, 0xFF121212)) {
                material3Cache.put(original, original);
                return original;
            }

            int colorCount = 0;
            for (Constructor<?> constructor : original.getClass().getDeclaredConstructors()) {
                boolean allColors = constructor.getParameterCount() >= 36;
                for (Class<?> parameterType : constructor.getParameterTypes()) allColors &= parameterType == long.class;
                if (allColors) colorCount = Math.max(colorCount, constructor.getParameterCount());
            }
            int bg = baseBackground();
            int bgHi = backgroundHighlight();
            int bgPress = backgroundPress();
            int surf = surfaceColor();
            int surfHi = surfaceHighlight();
            int surfPress = surfacePress();
            int tint = tintedColor();
            int txt = textColor();
            int sub = subduedColor();
            int acc = accentColor();
            int accHi = accentHighlightColor();
            int onAcc = onAccentColor();
            int err = negativeColor();
            int onErr = bestTextColor(err);
            int info = announcementColor();
            int onInfo = bestTextColor(info);
            int outline = decorativeSubduedColor();
            Object[] colors;
            if (colorCount == 36) {
                colors = new Object[]{
                        packColor(acc), packColor(onAcc), packColor(tint), packColor(txt), packColor(accHi),
                        packColor(accHi), packColor(onAcc), packColor(surfHi), packColor(txt),
                        packColor(info), packColor(onInfo), packColor(surfHi), packColor(txt),
                        packColor(bg), packColor(txt), packColor(surf), packColor(txt),
                        packColor(tint), packColor(sub), packColor(acc),
                        packColor(surfHi), packColor(txt),
                        packColor(err), packColor(onErr), packColor(surfPress), packColor(err),
                        packColor(sub), packColor(outline), packColor(scrimColor()),
                        packColor(surfHi), packColor(bgPress),
                        packColor(bg), packColor(bgHi), packColor(surf), packColor(surfHi), packColor(tint)
                };
            } else if (colorCount == 48) {
                colors = new Object[]{
                        packColor(acc), packColor(onAcc), packColor(tint), packColor(txt), packColor(accHi),
                        packColor(accHi), packColor(onAcc), packColor(surfHi), packColor(txt),
                        packColor(info), packColor(onInfo), packColor(surfHi), packColor(txt),
                        packColor(bg), packColor(txt), packColor(surf), packColor(txt),
                        packColor(tint), packColor(sub), packColor(acc),
                        packColor(surfHi), packColor(txt),
                        packColor(err), packColor(onErr), packColor(surfPress), packColor(err),
                        packColor(sub), packColor(outline), packColor(scrimColor()),
                        packColor(surfHi), packColor(bgPress),
                        packColor(bg), packColor(bgHi), packColor(surf), packColor(surfHi), packColor(tint),
                        packColor(accHi), packColor(acc), packColor(onAcc), packColor(onAcc),
                        packColor(surfHi), packColor(accHi), packColor(onAcc), packColor(txt),
                        packColor(surfHi), packColor(info), packColor(onInfo), packColor(txt)
                };
            } else {
                XposedBridge.log("[SpotifyPlus] Unsupported Material ColorScheme size: " + colorCount);
                material3Cache.put(original, original);
                return original;
            }
            if (usesAnimatedBackground()) {
                // Keep distinct style-aware translucent jewel container roles over the animated backdrop.
                colors[17] = packColor(tintedColor());
                colors[18] = packColor(subduedColor());
                colors[20] = packColor(surfaceColor());
                colors[21] = packColor(textColor());
                colors[26] = packColor(0x80EBEDF2);
                colors[27] = packColor(0x33EBEDF2);
                colors[29] = packColor(surfaceHighlight());
                colors[30] = packColor(backgroundPress());
                colors[31] = packColor(baseBackground());
                colors[32] = packColor(backgroundHighlight());
                colors[33] = packColor(surfaceColor());
                colors[34] = packColor(surfaceHighlight());
                colors[35] = packColor(tintedColor());
            }
            Object replacement = XposedHelpers.newInstance(original.getClass(), colors);

            material3Cache.put(original, replacement);
            originalMaterialPalettes.put(replacement, original);
            return replacement;
        }
    }

    private void hookSideDrawerBackground() {
        try {
            Class<?> drawerClass = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("mainLayoutConfig", "drawerState", "No drawer view found with gravity "))).single().getInstance(lpparm.classLoader);
            XposedBridge.hookAllConstructors(drawerClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        ViewGroup drawerLayout = (ViewGroup) param.thisObject;
                        View outer = drawerLayout.getChildCount() > 0 ? drawerLayout.getChildAt(0) : null;
                        View drawer = outer instanceof ViewGroup && ((ViewGroup) outer).getChildCount() > 0 ? ((ViewGroup) outer).getChildAt(0) : null;
                        if (drawer != null) drawer.setBackgroundColor(surfaceColor());
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });

        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookHomeShortcutCards() {
        try {
            int shortcutLayoutId = optionalResourceId("layout", "shortcut_card");
            if (shortcutLayoutId == 0) {
                XposedBridge.log("[SpotifyPlus] Home shortcut-card theme hook skipped: layout/shortcut_card is unavailable");
                return;
            }
            int titleId = resourceId("id", "title");
            List<MethodData> shortcutConstructors = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<init>").paramCount(4).usingNumbers(shortcutLayoutId)));
            for (MethodData shortcutConstructorData : shortcutConstructors) {
                Constructor<?> shortcutConstructor = shortcutConstructorData.getConstructorInstance(lpparm.classLoader);
                XposedBridge.hookMethod(shortcutConstructor, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            View card = findRootViewWithId(param.thisObject, titleId, 2);
                            if (card == null) return;
                            ShortcutCardRecord record = homeShortcutCards.get(card);
                            if (record == null) record = new ShortcutCardRecord(titleId);
                            if (homeShortcutCards.put(card, record) == null) {
                                card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                    public void onViewAttachedToWindow(View view) {
                                        ShortcutCardRecord saved = homeShortcutCards.get(view);
                                        if (saved != null) applyHomeShortcutCardPalette(view, saved);
                                    }
                                    public void onViewDetachedFromWindow(View view) {}
                                });
                            }
                            applyHomeShortcutCardPalette(card, record);
                        } catch (Throwable throwable) {
                            XposedBridge.log(throwable);
                        }
                    }
                });
            }

        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static void refreshShortcutCards() {
        Map<View, ShortcutCardRecord> shortcuts;
        synchronized (homeShortcutCards) { shortcuts = new IdentityHashMap<>(homeShortcutCards); }
        for (Map.Entry<View, ShortcutCardRecord> entry : shortcuts.entrySet()) {
            try {
                View card = entry.getKey();
                if (card != null && card.isAttachedToWindow()) applyHomeShortcutCardPalette(card, entry.getValue());
            } catch (Throwable throwable) { XposedBridge.log(throwable); }
        }
    }

    private static void applyHomeShortcutCardPalette(View card, ShortcutCardRecord record) {
        if (card == null || record == null) return;
        TextView title = card.findViewById(record.titleId);
        if (!paletteEnabled()) {
            boolean restored = false;
            if (record.tint.isApplied()) {
                ColorStateList currentTint = card.getBackgroundTintList();
                boolean canRestoreTint = record.tint.shouldRestore(currentTint);
                ColorStateList savedTint = record.tint.consumeRestore(currentTint);
                if (canRestoreTint) {
                    card.setBackgroundTintList(savedTint);
                    restored = true;
                }
            }
            if (title != null && record.titleColors.isApplied()) {
                ColorStateList currentTitle = title.getTextColors();
                boolean canRestoreTitle = record.titleColors.shouldRestore(currentTitle);
                ColorStateList savedTitle = record.titleColors.consumeRestore(currentTitle);
                if (canRestoreTitle && savedTitle != null) {
                    title.setTextColor(savedTitle);
                    restored = true;
                }
            } else if (title == null) {
                record.titleColors.consumeRestore(null);
            }
            if (restored) card.invalidate();
            return;
        }
        var config = appearance();
        int fill = surfaceColor();
        if (artworkGlassActive() && config.wantsGlass("cards", false) && !config.classic()
                && !config.paletteModified()) {
            fill = GlassThemeTint.resolveCard(config, true, activeGlassSurface(), SURFACE_HIGHLIGHT, ACCENT).baseColor();
        }
        ColorStateList nextTint = ColorStateList.valueOf(fill);
        record.tint.recordBeforeApply(card.getBackgroundTintList(), nextTint);
        card.setBackgroundTintList(nextTint);
        if (title != null) {
            ColorStateList nextTitle = ColorStateList.valueOf(textColor());
            record.titleColors.recordBeforeApply(title.getTextColors(), nextTitle);
            title.setTextColor(nextTitle);
        }
        card.invalidate();
    }

    private void hookHomeHeader() {
        try {
            int layoutId = resourceId("layout", "funkis_home");
            int appBarId = resourceId("id", "app_bar");
            Constructor<?> constructor = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .name("<init>").usingNumbers(layoutId))).single().getConstructorInstance(lpparm.classLoader);
            XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        View root = findRootViewWithId(param.thisObject, appBarId, 1);
                        if (root == null) return;
                        View appBar = root.findViewById(appBarId);
                        homeHeaders.put(appBar, Boolean.TRUE);
                        applyHomeHeaderPalette(appBar);
                        XposedBridge.log("[SpotifyPlus] Live Home header registered: " + appBar.getClass().getName());
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            XposedBridge.log("[SpotifyPlus] Home header palette hook installed: " + constructor.getDeclaringClass().getName());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static void applyHomeHeaderPalette(View appBar) {
        boolean glass=GlassStyle.wantsGlass(appBar,ownsAnimatedSurface(appBar));
        com.lenerd46.spotifyplus.features.HeaderLayers.apply(appBar,glass||ownsAnimatedSurface(appBar));
        if (!paletteEnabled()) {
            HomeHeaderOriginal original=homeHeaderOriginals.get(appBar);
            if(original!=null && !glass && !ownsAnimatedSurface(appBar)) {
                GlassStyle.restore(appBar);
                homeHeaderOriginals.remove(appBar);
                appBar.setBackgroundTintList(original.tint());
                if(original.status()!=null) XposedHelpers.callMethod(appBar,"setStatusBarForeground",original.status());
                View fade=original.fade().get();
                if(fade!=null && original.fadeColors()!=null && fade.getBackground() instanceof GradientDrawable gradient)
                    gradient.setColors(original.fadeColors());
            }
            return;
        }
        if (glass || ownsAnimatedSurface(appBar)) return;
        Object statusBarForeground = XposedHelpers.callMethod(appBar, "getStatusBarForeground");
        int gradientId = appBar.getResources().getIdentifier("gradient", "id", "com.spotify.music");
        View fade = gradientId == 0 ? null : appBar.findViewById(gradientId);
        if(!homeHeaderOriginals.containsKey(appBar)) {
            int[] colors=fade!=null && fade.getBackground() instanceof GradientDrawable gradient ? gradient.getColors():null;
            Drawable status=statusBarForeground instanceof Drawable drawable ? drawable:null;
            if(status!=null && status.getConstantState()!=null) status=status.getConstantState().newDrawable();
            homeHeaderOriginals.put(appBar,new HomeHeaderOriginal(appBar.getBackgroundTintList(),status,new WeakReference<>(fade),
                    colors==null?null:colors.clone()));
        }
        appBar.setBackgroundTintList(ColorStateList.valueOf(baseBackground()));
        if (statusBarForeground != null) XposedHelpers.callMethod(appBar, "setStatusBarForegroundColor", baseBackground());
        if (fade != null && fade.getBackground() instanceof GradientDrawable) {
            GradientDrawable gradient = (GradientDrawable) fade.getBackground().mutate();
            gradient.setColors(new int[]{baseBackground(), Color.TRANSPARENT});
        }
        appBar.invalidate();
    }

    private void patchHomeFilterChipColor() {
        try {
            var filterChipClasses = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("HomeFilterChip").fieldCount(4)));
            if (filterChipClasses.size() != 1) {
                XposedBridge.log("[SpotifyPlus] Home filter-chip theme hook skipped: expected one matching class, found " + filterChipClasses.size());
            } else {
                ClassData filterChipClass = filterChipClasses.single();
                List<FieldData> longFields = new ArrayList<>();
                for (FieldData field : filterChipClass.getFields()) {
                    if ("long".equals(field.getTypeName()) && Modifier.isStatic(field.getModifiers())) longFields.add(field);
                }
                if (longFields.size() != 2) throw new IllegalStateException("Expected two Home filter-chip color fields, found " + longFields);
                if (patchModernHomeFilterChipStyle(filterChipClass)) {
                    hookModernHomeFilterChipRenderer(filterChipClass);
                } else {
                    homeFilterChipColorField = longFields.get(1).getFieldInstance(lpparm.classLoader);
                    homeFilterChipColorField.setAccessible(true);
                }
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        updateHomeFilterChipColor(lpparm.classLoader);
    }

    private boolean patchModernHomeFilterChipStyle(ClassData filterChipClass) throws Throwable {
        for (FieldData fieldData : filterChipClass.getFields()) {
            if (!Modifier.isStatic(fieldData.getModifiers()) || "long".equals(fieldData.getTypeName())) continue;
            Field field = fieldData.getFieldInstance(lpparm.classLoader);
            field.setAccessible(true);
            if (field.getType().isPrimitive()) continue;
            Object style = field.get(null);
            if (style == null) continue;
            Field styleColorSet = findIntFieldWithValue(style, 1);
            if (styleColorSet == null) continue;
            Object paletteProvider = null;
            Field paletteProviderField = null;
            Field providerColorSet = null;
            for (Field objectField : getInstanceFields(style.getClass())) {
                if (objectField.getType().isPrimitive()) continue;
                Object value = objectField.get(style);
                if (value == null) continue;
                List<Field> valueFields = getInstanceFields(value.getClass());
                int intFieldCount = 0;
                int objectFieldCount = 0;
                Field colorSet = null;
                for (Field valueField : valueFields) {
                    if (valueField.getType() == int.class) {
                        intFieldCount++;
                        if (valueField.getInt(value) == 1) colorSet = valueField;
                    } else if (!valueField.getType().isPrimitive()) {
                        objectFieldCount++;
                    }
                }
                if (intFieldCount == 1 && objectFieldCount == 3 && colorSet != null) {
                    paletteProvider = value;
                    paletteProviderField = objectField;
                    providerColorSet = colorSet;
                    break;
                }
            }
            if (paletteProvider == null) continue;
            styleColorSet.setInt(style, 2);
            providerColorSet.setInt(paletteProvider, 2);
            modernHomeFilterChipUnselectedStyle = style;
            modernHomeFilterChipProviderField = paletteProviderField;
            return true;
        }
        return false;
    }

    private void hookModernHomeFilterChipRenderer(ClassData filterChipClass) throws Throwable {
        Method renderer = bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(filterChipClass)).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class).paramCount(12).usingStrings("HomeFilterChip"))).single().getMethodInstance(lpparm.classLoader);
        XposedBridge.hookMethod(renderer, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (modernHomeFilterChipProviderReplaced || Boolean.TRUE.equals(param.args[3])) return;
                try {
                    Constructor<?> tintedStyleConstructor = null;
                    for (Constructor<?> constructor : param.args[1].getClass().getDeclaredConstructors()) {
                        if (constructor.getParameterCount() == 1 && constructor.getParameterTypes()[0] == int.class) tintedStyleConstructor = constructor;
                    }
                    if (tintedStyleConstructor == null) return;
                    tintedStyleConstructor.setAccessible(true);
                    Object tintedStyle = tintedStyleConstructor.newInstance(2);
                    Object tintedProvider = modernHomeFilterChipProviderField.get(tintedStyle);
                    modernHomeFilterChipProviderField.set(modernHomeFilterChipUnselectedStyle, tintedProvider);
                    modernHomeFilterChipProviderReplaced = true;
                    XposedBridge.log("[SpotifyPlus] Home filter chips now use the Encore tinted palette through " + tintedStyle.getClass().getName());
                } catch (Throwable throwable) {
                    XposedBridge.log(throwable);
                }
            }
        });
    }

    private static Field findIntFieldWithValue(Object object, int value) throws Throwable {
        for (Field field : getInstanceFields(object.getClass())) {
            if (field.getType() == int.class && field.getInt(object) == value) return field;
        }
        return null;
    }

    private static void updateHomeFilterChipColor(ClassLoader classLoader) {
        try {
            Field colorField = homeFilterChipColorField;
            if (colorField == null) return;
            if (originalHomeFilterChipColor == null) originalHomeFilterChipColor = colorField.getLong(null);
            XposedHelpers.setStaticLongField(colorField.getDeclaringClass(), colorField.getName(), paletteEnabled() ? packColor(tintedColor()) : originalHomeFilterChipColor);
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookArtworkGradients() {
        hookNowPlayingGradient();
        hookAlbumHeaderGradient();
    }

    private void hookNowPlayingGradient() {
        try {
            int startColorId = resourceId("color", "bg_gradient_start_color");
            int endColorId = resourceId("color", "bg_gradient_end_color");
            Constructor<?> gradientConstructor = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<init>").paramTypes(Context.class, AttributeSet.class, int.class).usingNumbers(startColorId, endColorId).declaredClass(ClassMatcher.create().fieldCount(1).addFieldForType(GradientDrawable.class)))).single().getConstructorInstance(lpparm.classLoader);
            XposedBridge.hookMethod(gradientConstructor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        GradientDrawable gradient = (GradientDrawable) getInstanceFieldValue(param.thisObject, GradientDrawable.class);
                        if (gradient == null) return;
                        int[] colors = {Color.TRANSPARENT, Color.TRANSPARENT, baseBackground()};

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            gradient.setColors(colors, new float[]{0.00f, 0.88f, 1.00f});
                        } else {
                            gradient.setColors(new int[]{Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT, baseBackground()});
                        }
                    } catch (Throwable throwable) {
                    }
                }
            });
        } catch (Throwable throwable) {
        }
    }

    private void hookAlbumHeaderGradient() {
        hookNativeAlbumGradientLayouts();
        hookLegacyAlbumHeaderGradient();
        hookComposeAlbumHeaderGradient();
    }

    private void hookNativeAlbumGradientLayouts() {
        try {
            final int legacyLayout = optionalResourceId("layout", "creative_work_header_layout");
            final int expandedLayout = optionalResourceId("layout", "expanded_header");
            final int condensedLayout = optionalResourceId("layout", "condensed_header");
            final boolean hasModernHeader = expandedLayout != 0 || condensedLayout != 0;
            final int legacyBackground = legacyLayout == 0 ? 0 : optionalResourceId("id", "artwork_background");
            final int modernBackground = hasModernHeader ? optionalResourceId("id", "cwp_header_artwork_background") : 0;
            if (legacyLayout == 0) {
                XposedBridge.log("[SpotifyPlus] Legacy album-gradient layout hook skipped: layout/creative_work_header_layout is unavailable");
            }
            if (legacyLayout == 0 && !hasModernHeader) {
                XposedBridge.log("[SpotifyPlus] Album-gradient layout hook skipped: no supported Spotify header layouts were found");
                return;
            }
            XposedBridge.hookAllMethods(LayoutInflater.class, "inflate", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || !(param.args[0] instanceof Integer)
                            || !(param.getResult() instanceof View)) return;
                    int layout = (Integer) param.args[0];
                    boolean legacyHeader = legacyLayout != 0 && layout == legacyLayout;
                    boolean modernHeader = (expandedLayout != 0 && layout == expandedLayout)
                            || (condensedLayout != 0 && layout == condensedLayout);
                    if (!legacyHeader && !modernHeader) return;
                    int backgroundId = legacyHeader ? legacyBackground : modernBackground;
                    if (backgroundId == 0) return;
                    View background = ((View) param.getResult()).findViewById(backgroundId);
                    bindAlbumGradient(background,null);
                }
            });
        } catch (Throwable error) { XposedBridge.log(error); }
    }

    private void hookLegacyAlbumHeaderGradient() {
        try {
            int gradientEndId = resourceId("color", "encore_header_gradient_end");
            MethodData gradientConstructorData = null;
            for (MethodData source : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().usingNumbers(gradientEndId)))) {
                for (MethodData invoked : source.getInvokes()) {
                    if (!invoked.isConstructor() || invoked.getParamCount() != 1 || !List.class.getName().equals(invoked.getParamTypeNames().get(0))) continue;
                    ClassData declaredClass = invoked.getDeclaredClass();
                    if (declaredClass.getFieldCount() != 2 || declaredClass.getInterfaceCount() != 1) continue;
                    boolean hasList = false;
                    boolean hasInteger = false;
                    for (FieldData field : declaredClass.getFields()) {
                        hasList |= List.class.getName().equals(field.getTypeName());
                        hasInteger |= Integer.class.getName().equals(field.getTypeName());
                    }
                    if (!hasList || !hasInteger) continue;
                    if (gradientConstructorData != null && !gradientConstructorData.equals(invoked)) throw new IllegalStateException("Found multiple legacy header-gradient constructors");
                    gradientConstructorData = invoked;
                }
            }
            if (gradientConstructorData == null) return;
            ClassData gradientClass = gradientConstructorData.getDeclaredClass();
            String gradientInterface = gradientClass.getInterfaces().get(0).getName();
            Constructor<?> gradientConstructor = gradientConstructorData.getConstructorInstance(lpparm.classLoader);
            Constructor<?> positionedGradientConstructor = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<init>").paramTypes(float.class, List.class).declaredClass(ClassMatcher.create().fieldCount(3).addInterface(gradientInterface).addFieldForType(float.class).addFieldForType(List.class).addFieldForType(Integer.class)))).single().getConstructorInstance(lpparm.classLoader);
            XposedBridge.hookMethod(gradientConstructor, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        List<?> original = (List<?>) param.args[0];

                        if (original == null || original.size() != 2) {
                            return;
                        }

                        Object start = original.get(0);
                        Object darkEnd = original.get(1);
                        if (start == null || darkEnd == null || start.getClass() == darkEnd.getClass()) return;
                        Object themedEnd = XposedHelpers.newInstance(darkEnd.getClass(), baseBackground());

                        ArrayList<Object> flowingGradient = new ArrayList<>(2);

                        flowingGradient.add(start);
                        flowingGradient.add(themedEnd);

                        param.args[0] = flowingGradient;

                    } catch (Throwable throwable) {
                    }
                }
            });

            XposedBridge.hookMethod(positionedGradientConstructor, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        List<?> original = (List<?>) param.args[1];

                        if (original == null || original.size() != 3) {
                            return;
                        }

                        Object firstStop = original.get(0);
                        Object secondStop = original.get(1);
                        Object finalStop = original.get(2);

                        Object firstColor = getOnlyObjectFieldValue(firstStop);
                        Object secondColor = getOnlyObjectFieldValue(secondStop);
                        Object finalColor = getOnlyObjectFieldValue(finalStop);
                        if (firstColor == null || secondColor == null || finalColor == null || firstColor.getClass() != secondColor.getClass() || firstColor.getClass() == finalColor.getClass()) return;
                        float firstPosition = ((Number) getInstanceFieldValue(firstStop, float.class)).floatValue();
                        float secondPosition = ((Number) getInstanceFieldValue(secondStop, float.class)).floatValue();
                        float finalPosition = ((Number) getInstanceFieldValue(finalStop, float.class)).floatValue();

                        if (firstPosition != 0.0f || secondPosition != 0.1f || finalPosition != 1.0f) {
                            return;
                        }

                        Object themedEnd = XposedHelpers.newInstance(finalColor.getClass(), baseBackground());

                        ArrayList<Object> themedStops = new ArrayList<>(3);
                        themedStops.add(firstStop);
                        themedStops.add(secondStop);
                        themedStops.add(XposedHelpers.newInstance(finalStop.getClass(), 1.0f, themedEnd));

                        param.args[1] = themedStops;

                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookComposeAlbumHeaderGradient() {
        try {
            int gradientStartId = resourceId("color", "encore_header_gradient_start");
            int gradientEndId = resourceId("color", "encore_header_gradient_end");
            Set<String> factoryDescriptors = new HashSet<>();
            for (MethodData source : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().usingNumbers(gradientStartId, gradientEndId)))) {
                for (MethodData invoked : source.getInvokes()) {
                    List<String> params = invoked.getParamTypeNames();
                    if (params.size() != 4 || !List.class.getName().equals(params.get(0)) || !"float".equals(params.get(1)) || !"float".equals(params.get(2)) || !"int".equals(params.get(3)) || !factoryDescriptors.add(invoked.getDescriptor())) continue;
                    XposedBridge.hookMethod(invoked.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!paletteEnabled() || !(param.args[0] instanceof List)) return;
                            try {
                                List<?> original = (List<?>) param.args[0];
                                if (original.size() < 2) return;
                                Object start = original.get(0);
                                Object end = original.get(original.size() - 1);
                                Object startValue = getInstanceFieldValue(start, long.class);
                                Object endValue = getInstanceFieldValue(end, long.class);
                                if (!(startValue instanceof Long) || !(endValue instanceof Long)) return;
                                if (!AlbumGradientColors.matchesBaseFade(unpackColor((Long) startValue), unpackColor((Long) endValue),
                                        context.getColor(gradientStartId), context.getColor(gradientEndId))) return;
                                ArrayList<Object> themed = new ArrayList<>(original);
                                themed.set(themed.size() - 1, XposedHelpers.newInstance(end.getClass(), packColor(baseBackground())));
                                param.args[0] = themed;
                            } catch (Throwable throwable) {
                                XposedBridge.log(throwable);
                            }
                        }
                    });
                }
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookNativeAccentIcons() {
        try {
            Set<Method> setters = new HashSet<>();
            setters.add(ImageView.class.getDeclaredMethod("setImageTintList", ColorStateList.class));
            setters.add(android.graphics.drawable.VectorDrawable.class.getDeclaredMethod("setTintList", ColorStateList.class));
            // The font-backed Spoticon drawable renders Connect, saved, and
            // download status icons. Discover its setters from the public view.
            for (MethodData method : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .declaredClass("com.spotify.legacyglue.icons.SpotifyIconView")))) {
                if (!method.getName().equals("setColor") && !method.getName().equals("setColorStateList")) continue;
                for (MethodData invoked : method.getInvokes()) {
                    if (!invoked.getReturnType().getName().equals("void") || invoked.getParamCount() != 1) continue;
                    String type = invoked.getParamTypeNames().get(0);
                    if (type.equals("int") || type.equals(ColorStateList.class.getName())) setters.add(invoked.getMethodInstance(lpparm.classLoader));
                }
            }
            for (Method setter : setters) {
                XposedBridge.hookMethod(setter, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!paletteEnabled() || param.args[0] == null) return;
                        Object original = param.args[0];
                        Object themed = themeStatusIconColor(original);
                        if (themed != original) {
                            nativeAccentIcons.put(param.thisObject, new NativeAccentBinding(setter, original));
                            param.args[0] = themed;
                        } else {
                            // An icon may become inactive or enter an error state.
                            nativeAccentIcons.remove(param.thisObject);
                        }
                    }
                });
            }
            XposedBridge.log("[SpotifyPlus] Native status icon accent hooks installed: " + setters.size());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static Object themeStatusIconColor(Object original) {
        if (original instanceof Integer) {
            int color = (Integer) original;
            return StatusIconColors.isSpotifyAccent(color) ? Integer.valueOf(StatusIconColors.themed(color, accentColor())) : original;
        }
        ColorStateList list = (ColorStateList) original;
        int[] colors = ((int[]) XposedHelpers.getObjectField(list, "mColors")).clone();
        boolean changed = false;
        for (int i = 0; i < colors.length; i++) {
            if (!StatusIconColors.isSpotifyAccent(colors[i])) continue;
            colors[i] = StatusIconColors.themed(colors[i], accentColor());
            changed = true;
        }
        return changed ? new ColorStateList((int[][]) XposedHelpers.getObjectField(list, "mStateSpecs"), colors) : original;
    }

    private static final class NativeAccentBinding {
        final Method setter;
        final Object sourceColor;

        NativeAccentBinding(Method setter, Object sourceColor) {
            this.setter = setter;
            this.sourceColor = sourceColor;
        }
    }

    private void hookSpotifyConnectColor() {
        try {
            int connectLabelLayoutId = optionalResourceId("layout", "connect_device_label");
            int deviceNameId = optionalResourceId("id", "connect_device_name");
            int deviceIconId = optionalResourceId("id", "connect_device_icon");
            if (connectLabelLayoutId == 0 || deviceNameId == 0 || deviceIconId == 0) {
                XposedBridge.log("[SpotifyPlus] Spotify Connect label theme hook skipped: legacy connect_device resources are unavailable");
                return;
            }
            ClassData connectLabelClass = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<init>").paramTypes(Context.class, AttributeSet.class, int.class).usingNumbers(connectLabelLayoutId))).single().getDeclaredClass();
            Method connectRenderMethod = bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(connectLabelClass)).matcher(MethodMatcher.create().returnType(void.class).paramTypes(String.class.getName(), null, "boolean", null, String.class.getName()))).single().getMethodInstance(lpparm.classLoader);
            XposedBridge.hookMethod(connectRenderMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        View label = (View) param.thisObject;
                        TextView deviceName = label.findViewById(deviceNameId);
                        ImageView deviceIcon = label.findViewById(deviceIconId);
                        if (deviceName != null) deviceName.setTextColor(accentColor());
                        if (deviceIcon != null) deviceIcon.setColorFilter(accentColor(), PorterDuff.Mode.SRC_IN);
                    } catch (Throwable throwable) {
                    }
                }
            });
        } catch (Throwable throwable) {
        }
    }

    private void hookCreativeWorkAlbumHeader() {
        try {
            int headerLayoutId = optionalResourceId("layout", "creative_work_header_layout");
            if (headerLayoutId == 0) {
                XposedBridge.log("[SpotifyPlus] Legacy creative-work album header hook skipped: modern expanded/condensed header hooks are used when present");
                return;
            }
            ClassData headerData = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().name("<init>").usingNumbers(headerLayoutId))).single().getDeclaredClass();
            Class<?> headerClass = headerData.getInstance(lpparm.classLoader);
            creativeWorkGetViewMethod = bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(headerData)).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC).returnType(View.class).paramCount(0))).single().getMethodInstance(lpparm.classLoader);
            Method headerColorMethod = bridge.findMethod(FindMethod.create().searchInClass(Collections.singletonList(headerData)).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class).paramTypes(headerData.getName(), "int"))).single().getMethodInstance(lpparm.classLoader);
            XposedBridge.hookAllConstructors(headerClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                                        try {
                        applyCreativeWorkAlbumHeader(param.thisObject, null);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            // Binding can reset text styles and add metadata after construction.
            for (Method method : headerClass.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                        || method.getParameterCount() != 1 || method.getParameterTypes()[0] != Object.class) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                                                try {
                            applyCreativeWorkAlbumHeader(param.thisObject, null);
                        } catch (Throwable throwable) {
                            XposedBridge.log(throwable);
                        }
                    }
                });
            }
            XposedBridge.hookMethod(headerColorMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                                        try {
                        Object header = param.args[0];
                        int extractedColor = (Integer) param.args[1];
                        applyCreativeWorkAlbumHeader(header, extractedColor);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            XposedBridge.log("[SpotifyPlus] Album header hooks installed: " + headerClass.getName());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookModernAlbumHeader() {
        try {
            int expandedId = resourceId("layout", "expanded_header");
            int condensedId = resourceId("layout", "condensed_header");
            int backgroundId = resourceId("id", "cwp_header_artwork_background");
            Constructor<?> constructor = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .name("<init>").usingNumbers(expandedId, condensedId))).single().getConstructorInstance(lpparm.classLoader);
            Class<?> headerClass = constructor.getDeclaringClass();
            Method getView = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .declaredClass(headerClass.getName()).returnType(View.class).paramCount(0))).single().getMethodInstance(lpparm.classLoader);
            XC_MethodHook applyHeader = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                                        try {
                        applyAlbumHeader(param.thisObject, (View) getView.invoke(param.thisObject), null, true);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            };
            XposedBridge.hookMethod(constructor, applyHeader);
            for (Method method : headerClass.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class
                        && method.getParameterCount() == 1 && method.getParameterTypes()[0] == Object.class) {
                    XposedBridge.hookMethod(method, applyHeader);
                }
            }
            // The newer header receives artwork colors in a separate callback holder.
            // Its DST_OVER filter would otherwise tint the already themed gradient again.
            List<MethodData> callbacks = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .returnType(void.class).paramTypes(Object.class).usingNumbers(backgroundId)
                    .addInvoke(MethodMatcher.create().name("setColorFilter").declaredClass("android.graphics.drawable.Drawable"))));
            for (MethodData callback : callbacks) {
                XposedBridge.hookMethod(callback.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                                                try {
                            Object header = findObjectOfType(param.thisObject, headerClass, 1, new IdentityHashMap<>());
                            if (header == null) return;
                            Integer color = param.args[0] instanceof Integer ? (Integer) param.args[0] : null;
                            applyAlbumHeader(header, (View) getView.invoke(header), color, true);
                        } catch (Throwable throwable) {
                            XposedBridge.log(throwable);
                        }
                    }
                });
            }
            XposedBridge.log("[SpotifyPlus] Modern album header hooks installed: " + headerClass.getName() + "; color callbacks: " + callbacks.size());
            if (callbacks.isEmpty()) XposedBridge.log("[SpotifyPlus] No modern album artwork-color callback found");
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookImageHeaderChrome() {
        try {
            int layoutId = resourceId("layout", "image_header_content");
            Constructor<?> constructor = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .name("<init>").usingNumbers(layoutId))).single().getConstructorInstance(lpparm.classLoader);
            Class<?> headerClass = constructor.getDeclaringClass();
            Method getView = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .declaredClass(headerClass.getName()).returnType(View.class).paramCount(0))).single().getMethodInstance(lpparm.classLoader);
            int toolbarId = resourceId("id", "toolbar");
            int titleId = resourceId("id", "toolbar_title");
            int backId = resourceId("id", "back_button");
            int backBackgroundId = resourceId("id", "back_button_bg");
            XC_MethodHook applyChrome = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        View root = (View) getView.invoke(param.thisObject);
                        // R8 shares the holder with another component. Only touch the image header.
                        if (root == null || root.findViewById(backId) == null) return;
                        root.setBackgroundColor(baseBackground());
                        View toolbar = root.findViewById(toolbarId);
                        if (toolbar != null) toolbar.setBackgroundColor(baseBackground());
                        themeTextTree(root.findViewById(titleId), textColor());
                        View back = root.findViewById(backId);
                        if (back instanceof ImageView) ((ImageView) back).setColorFilter(textColor(), PorterDuff.Mode.SRC_IN);
                        View backBackground = root.findViewById(backBackgroundId);
                        if (backBackground != null && backBackground.getBackground() != null) {
                            backBackground.getBackground().mutate().setTint(baseBackground());
                        }
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            };
            XposedBridge.hookMethod(constructor, applyChrome);
            for (Method method : headerClass.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class
                        && method.getParameterCount() == 1 && method.getParameterTypes()[0] == Object.class) {
                    XposedBridge.hookMethod(method, applyChrome);
                }
            }
            XposedBridge.log("[SpotifyPlus] Artist header chrome hook installed: " + headerClass.getName());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void hookImageHeaderBody() {
        try {
            // The verified artist heading invokes the same scrim composable as the
            // metadata/action area. Discover it by that semantic anchor, not its name.
            MethodData scrimData = null;
            for (MethodData source : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().usingStrings("verified_row")))) {
                for (MethodData invoked : source.getInvokes()) {
                    List<String> types = invoked.getParamTypeNames();
                    if (!"void".equals(invoked.getReturnType().getName()) || types.size() != 7
                            || !"float".equals(types.get(1)) || !"float".equals(types.get(2))
                            || !"int".equals(types.get(5)) || !"int".equals(types.get(6))) continue;
                    if (scrimData != null && !scrimData.getDescriptor().equals(invoked.getDescriptor())) {
                        throw new IllegalStateException("Multiple image-header scrim composables found");
                    }
                    scrimData = invoked;
                }
            }
            if (scrimData == null) {
                // 9.1.28 has no verified_row marker. The same float-range composable
                // directly constructs a gradient with two long coordinates and a color list.
                for (MethodData candidate : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                        .modifiers(Modifier.PUBLIC | Modifier.STATIC).returnType(void.class)
                        .paramTypes(null, "float", "float", null, null, "int", "int")))) {
                    boolean gradient = candidate.getInvokes().stream().anyMatch(call -> call.isConstructor()
                            && call.getParamTypeNames().contains(List.class.getName())
                            && Collections.frequency(call.getParamTypeNames(), "long") == 2);
                    if (!gradient) continue;
                    if (scrimData != null) throw new IllegalStateException("Multiple structural image-header scrims found");
                    scrimData = candidate;
                }
            }
            if (scrimData == null) throw new IllegalStateException("Could not find the image-header scrim composable");
            MethodData gradientData = null;
            for (MethodData invoked : scrimData.getInvokes()) {
                List<String> types = invoked.getParamTypeNames();
                if (!invoked.isConstructor() || !types.contains(List.class.getName())
                        || Collections.frequency(types, "long") != 2) continue;
                if (gradientData != null && !gradientData.getDescriptor().equals(invoked.getDescriptor())) {
                    throw new IllegalStateException("Multiple image-header gradient constructors found");
                }
                gradientData = invoked;
            }
            if (gradientData == null) throw new IllegalStateException("Could not find the image-header gradient constructor");
            int colorsIndex = gradientData.getParamTypeNames().indexOf(List.class.getName());
            XposedBridge.hookMethod(gradientData.getConstructorInstance(lpparm.classLoader), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled() || !Boolean.TRUE.equals(imageHeaderBody.get())) return;
                    try {
                        List<?> original = (List<?>) param.args[colorsIndex];
                        if (original == null || original.size() != 2) return;
                        int first = unpackColor((Long) getInstanceFieldValue(original.get(0), long.class));
                        int last = unpackColor((Long) getInstanceFieldValue(original.get(1), long.class));
                        if (first != 0xBF121212 || last != 0xFF121212) return;
                        ArrayList<Object> colors = new ArrayList<>(2);
                        for (Object color : original) {
                            long packed = (Long) getInstanceFieldValue(color, long.class);
                            int alpha = Color.alpha(unpackColor(packed));
                            int themed = usesAnimatedBackground() ? Color.TRANSPARENT
                                    : (BACKGROUND & 0x00FFFFFF) | (alpha << 24);
                            colors.add(XposedHelpers.newInstance(color.getClass(), packColor(themed)));
                        }
                        param.args[colorsIndex] = colors;
                        imageHeaderBody.set(false);
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            Class<?> contentInterface = scrimData.getMethodInstance(lpparm.classLoader).getParameterTypes()[3];
            XposedBridge.hookMethod(scrimData.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setObjectExtra("previousImageHeaderBody", imageHeaderBody.get());
                    // The photo uses 0 -> .75; only the body uses .75 -> 1.
                    imageHeaderBody.set(paletteEnabled() && (Float) param.args[1] == 0.75f && (Float) param.args[2] == 1.0f);
                    Object content = param.args[3];
                    Method provider = encorePaletteProvider;
                    if (Boolean.TRUE.equals(imageHeaderBody.get()) && content != null && provider != null && encorePaletteAccessor != null
                            && provider.getParameterTypes()[1].isInstance(content)) {
                        param.args[3] = Proxy.newProxyInstance(lpparm.classLoader, new Class<?>[]{contentInterface}, new ImageHeaderBodyContent(content));
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Boolean previous = (Boolean) param.getObjectExtra("previousImageHeaderBody");
                    if (previous == null) imageHeaderBody.remove();
                    else imageHeaderBody.set(previous);
                }
            });
            XposedBridge.log("[SpotifyPlus] Artist header body hook installed: " + scrimData.getDescriptor());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private final class ImageHeaderBodyContent implements InvocationHandler {
        private final Object content;

        private ImageHeaderBodyContent(Object content) {
            this.content = content;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(method.getName())) return proxy == args[0];
                if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                return "SpotifyPlus image header body";
            }
            try {
                if (!paletteEnabled()) return method.invoke(content, args);
                Object palette = encorePaletteAccessor.invoke(null, args[0]);
                Object themed = createLightEncorePalette(palette, baseBackground(), backgroundHighlight(), backgroundPress());
                // Provide a real composition local so independently recomposing buttons
                // and metadata retain their theme after this invocation returns.
                encorePaletteProvider.invoke(null, themed, content, args[0], 0);
                return null;
            } catch (InvocationTargetException exception) {
                throw exception.getCause();
            }
        }
    }

    private void hookTrackRowColors() {
        try {
            var titleConstructors = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .name("<init>").usingNumbers(resourceId("layout", "entity_title_view"), resourceId("id", "title_text"))));
            Class<?> resolvedTitleClass;
            if (!titleConstructors.isEmpty()) resolvedTitleClass = titleConstructors.single().getConstructorInstance(lpparm.classLoader).getDeclaringClass();
            else {
                // 9.1.82 moved inflation into a ViewBinding factory. Its second
                // argument is the same entity-title view previously constructed inline.
                Method binding = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                        .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                        .paramTypes(LayoutInflater.class.getName(), null)
                        .usingNumbers(resourceId("layout", "entity_title_view"), resourceId("id", "title_text"))))
                        .single().getMethodInstance(lpparm.classLoader);
                resolvedTitleClass = binding.getParameterTypes()[1];
                if (!View.class.isAssignableFrom(resolvedTitleClass)) throw new IllegalStateException("Entity title binding is not backed by a View");
            }
            final Class<?> entityTitleClass = resolvedTitleClass;
            int textBase = resourceId("attr", "textBase");
            int textSubdued = resourceId("attr", "textSubdued");
            int textAccent = resourceId("attr", "textBrightAccent");
            Set<String> resolvers = new HashSet<>();
            // Modern entity titles resolve an attribute every time their playback
            // state changes. Keep that state mapping, but supply our theme colors.
            for (MethodData renderer : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingNumbers(textBase, textSubdued, textAccent)))) {
                for (MethodData invoked : renderer.getInvokes()) {
                    List<String> types = invoked.getParamTypeNames();
                    int viewIndex = types.indexOf(View.class.getName());
                    int attrIndex = types.indexOf("int");
                    if (!"int".equals(invoked.getReturnTypeName()) || types.size() != 2
                            || viewIndex < 0 || attrIndex < 0 || !resolvers.add(invoked.getDescriptor())) continue;
                    XposedBridge.hookMethod(invoked.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!paletteEnabled() || !entityTitleClass.isInstance(param.args[viewIndex])) return;
                            int attr = (Integer) param.args[attrIndex];
                            if (attr == textBase) param.setResult(textColor());
                            else if (attr == textSubdued) param.setResult(subduedColor());
                            else if (attr == textAccent) param.setResult(activeTrackAccentColor());
                        }
                    });
                }
            }
            if (resolvers.isEmpty()) throw new IllegalStateException("Could not find the entity title color resolver");
            XposedBridge.log("[SpotifyPlus] Entity title color hook installed: " + entityTitleClass.getName());
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        try {
            // Album tracks and artist Popular tracks both inflate this inner row.
            int rowLayoutId = resourceId("layout", "row_layout");
            int titleId = resourceId("id", "title");
            int subtitleId = resourceId("id", "subtitle");
            Method rowFactory = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .paramTypes(LayoutInflater.class).usingNumbers(rowLayoutId))).single().getMethodInstance(lpparm.classLoader);
            XposedBridge.hookMethod(rowFactory, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    try {
                        View row = findRootViewWithId(param.getResult(), titleId, 1);
                        if (row == null) return;
                        animatedBackground.registerTrackRow(row);
                        TextView title = row.findViewById(titleId);
                        TextView subtitle = row.findViewById(subtitleId);
                        if (title != null) title.setTextColor(trackTextColors(textColor(), true));
                        if (subtitle != null) subtitle.setTextColor(trackTextColors(subduedColor(), false));
                    } catch (Throwable throwable) {
                        XposedBridge.log(throwable);
                    }
                }
            });
            XposedBridge.log("[SpotifyPlus] Shared track row hook installed: " + rowFactory);
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        try {
            int titleColorId = resourceId("color", "encore_row_title");
            int subtitleColorId = resourceId("color", "encore_row_subtitle");
            int placeholderBackgroundId = resourceId("color", "encore_placeholder_background");
            int placeholderIconId = resourceId("color", "encore_placeholder_icon");
            Set<String> hooked = new HashSet<>();
            // Spotify also reads this selector when building styled row text. Hook the
            // appcompat resolver so its cached XML selector cannot restore white text.
            for (MethodData source : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().usingNumbers(titleColorId)))) {
                for (MethodData invoked : source.getInvokes()) {
                    if (!ColorStateList.class.getName().equals(invoked.getReturnType().getName())
                            || !invoked.getParamTypeNames().equals(java.util.Arrays.asList(Context.class.getName(), "int"))
                            || !hooked.add(invoked.getDescriptor())) continue;
                    XposedBridge.hookMethod(invoked.getMethodInstance(lpparm.classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!paletteEnabled()) return;
                            int id = (Integer) param.args[1];
                            if (id == titleColorId) param.setResult(trackTextColors(textColor(), true));
                            else if (id == subtitleColorId) param.setResult(trackTextColors(subduedColor(), false));
                            // AppCompat caches selectors by theme/configuration.
                            // Resource replacements alone do not invalidate those
                            // entries for placeholders created after a song change.
                            else if (id == placeholderBackgroundId) param.setResult(trackTextColors(surfaceColor(), false));
                            else if (id == placeholderIconId) param.setResult(trackTextColors(subduedColor(), false));
                        }
                    });
                }
            }
            if (hooked.isEmpty()) throw new IllegalStateException("Could not find the track color-state resolver");
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static ColorStateList trackTextColors(int normal, boolean accented) {
        int disabled = (normal & 0x00FFFFFF) | (Math.round(Color.alpha(normal) * 0.5f) << 24);
        int active = accented ? activeTrackAccentColor() : normal;
        return new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled}, {android.R.attr.state_activated},
                {android.R.attr.state_selected}, {}
        }, new int[]{disabled, active, active, normal});
    }

    private static final class NavigationFade extends GradientDrawable {
        NavigationFade() {
            super(Orientation.TOP_BOTTOM, new int[]{Color.TRANSPARENT, navigationFade()});
        }
    }
    private static final class NavigationFadeRecord {
        final Drawable originalBackground;
        Integer originalBottomColor;
        boolean hasHostSetter, hostColorCaptured;
        NavigationFadeRecord(Drawable originalBackground, Integer originalBottomColor, boolean hasHostSetter) {
            this.originalBackground = originalBackground;
            this.originalBottomColor = originalBottomColor;
            this.hasHostSetter = hasHostSetter;
        }
    }
    private static final Map<View, NavigationFadeRecord> navigationFades = Collections.synchronizedMap(new WeakHashMap<>());
    private static boolean refreshingFade;

    private static NavigationFadeRecord ensureNavigationFadeRecord(View view, boolean hasHostSetter) {
        synchronized (navigationFades) {
            NavigationFadeRecord existing = navigationFades.get(view);
            if (existing != null) {
                if (hasHostSetter) existing.hasHostSetter = true;
                return existing;
            }
            Drawable bg = view.getBackground();
            NavigationFadeRecord created = new NavigationFadeRecord(
                    bg instanceof NavigationFade ? null : bg, null, hasHostSetter);
            navigationFades.put(view, created);
            return created;
        }
    }

    private static void restoreFallbackNavigationBackground(View view, NavigationFadeRecord record) {
        if (view != null && view.getBackground() instanceof NavigationFade) {
            view.setBackground(record != null ? record.originalBackground : null);
        }
    }

    private static int animatedNavigationFadeBase() {
        return AnimatedThemePalette.tintedNavigation(BACKGROUND, autoThemeStyle, appearance().reducedTransparency());
    }

    private static void refreshNavigationFades() {
        if (refreshingFade) return;
        Map<View, NavigationFadeRecord> snapshot;
        synchronized (navigationFades) {
            if (navigationFades.isEmpty()) return;
            snapshot = new IdentityHashMap<>(navigationFades);
        }
        for (var entry : snapshot.entrySet()) {
            refreshNavigationFade(entry.getKey(), entry.getValue());
        }
    }

    private static void refreshNavigationFade(View view, NavigationFadeRecord record) {
        if (view == null || record == null || refreshingFade) return;
        if (record.hasHostSetter && record.originalBottomColor != null) {
            restoreFallbackNavigationBackground(view, record);
            refreshingFade = true;
            try {
                XposedHelpers.callMethod(view, "setBottomColor", new Class<?>[]{Integer.class}, record.originalBottomColor);
                return;
            } catch (Throwable ignored) {
                // Some host versions lack a working bottom-color setter; fall back to the single background drawable.
                record.hasHostSetter = false;
            } finally {
                refreshingFade = false;
            }
        }
        if (ThemeChromeState.shouldUseFallbackNavigationDrawable(
                record.hasHostSetter, record.originalBottomColor, paletteEnabled(), usesAnimatedBackground(), appearance())) {
            if (view.getBackground() instanceof NavigationFade fade) {
                fade.setColors(new int[]{Color.TRANSPARENT, navigationFade()});
            } else {
                view.setBackground(new NavigationFade());
            }
        } else {
            restoreFallbackNavigationBackground(view, record);
        }
    }

    private void hookBottomNavigationGradient() {
        try {
            Class<?> gradientViewClass = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("topColor", "getTopColor()Ljava/lang/Integer;", "bottomColor", "getBottomColor()Ljava/lang/Integer;", "easing"))).single().getInstance(lpparm.classLoader);
            // Spotify rebuilds this gradient during scrolling, after construction.
            boolean hooked = false;
            try {
                XposedHelpers.findAndHookMethod(gradientViewClass, "setBottomColor", Integer.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        View view = (View) param.thisObject;
                        NavigationFadeRecord record = ensureNavigationFadeRecord(view, true);
                        restoreFallbackNavigationBackground(view, record);
                        if (!refreshingFade) {
                            record.originalBottomColor = (Integer) param.args[0];
                            record.hostColorCaptured = true;
                        }
                        if (param.args[0] instanceof Integer color) {
                            param.args[0] = ThemeChromeState.resolveNavigationBottomColor(
                                    color, paletteEnabled(), usesAnimatedBackground(),
                                    baseBackground(), animatedNavigationFadeBase(), appearance());
                        }
                    }
                });
                hooked = true;
            } catch (Throwable unavailable) {
                XposedBridge.log(unavailable);
            }
            final boolean setterHooked = hooked;
            Constructor<?> gradientConstructor = gradientViewClass.getDeclaredConstructor(Context.class, AttributeSet.class);
            XposedBridge.hookMethod(gradientConstructor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        View view = (View) param.thisObject;
                        NavigationFadeRecord record = ensureNavigationFadeRecord(view, setterHooked);
                        if (!record.hostColorCaptured) {
                            try {
                                record.originalBottomColor = (Integer) XposedHelpers.callMethod(view, "getBottomColor");
                            } catch (Throwable ignored) {
                                // A hooked setter will supply the first host value.
                            }
                        }
                        refreshNavigationFade(view, record);
                    } catch (Throwable throwable) {
                    }
                }
            });
        } catch (Throwable throwable) {
        }
    }

    public static void onPaletteChanged(ClassLoader classLoader) {
        lastAppliedPaletteSignature = paletteSignature();
        synchronized (encoreCache) {
            encoreCache.clear();
        }

        synchronized (material3Cache) {
            material3Cache.clear();
        }

        ThemeResourcesHook.applyPalette(baseBackground(), surfaceColor(), tintedColor(), textColor(), subduedColor(), accentColor(), onAccentColor());

        updateHomeFilterChipColor(classLoader);
        if (usesAnimatedBackground()) animatedBackground.refreshTheme();

        paletteGeneration++;
        refreshNativeViews();
        refreshNavigationFades();
        refreshComposeHosts();
        notifyPaletteListeners();
    }

    private static void notifyPaletteListeners() {
        Runnable dispatch = () -> {
            for (Runnable listener : paletteListeners) {
                try { listener.run(); } catch (Throwable ignored) {}
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch.run();
        else themeHandler.post(dispatch);
    }

    private void hookComposeHosts() {
        try {
            // Use Spotify's own Compose runtime. Reading this state while resolving
            // a palette subscribes that composition, including covered activities.
            Set<String> factories = new HashSet<>();
            for (MethodData constructor : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .name("<init>").declaredClass("androidx.compose.ui.platform.ComposeView")))) {
                for (MethodData invoked : constructor.getInvokes()) {
                    if (!invoked.getParamTypeNames().equals(Collections.singletonList(Object.class.getName()))
                            || invoked.isConstructor()) continue;
                    Method factory = invoked.getMethodInstance(lpparm.classLoader);
                    if (!Modifier.isStatic(factory.getModifiers())) continue;
                    Class<?> stateClass = factory.getReturnType();
                    try {
                        Method read = stateClass.getMethod("getValue");
                        Method write = stateClass.getMethod("setValue", Object.class);
                        if (!factories.add(invoked.getDescriptor())) continue;
                        if (factories.size() != 1) throw new IllegalStateException("Ambiguous Compose state factory");
                        paletteState = factory.invoke(null, paletteGeneration);
                        paletteStateRead = read;
                        paletteStateWrite = write;
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            }
            if (paletteState == null) throw new IllegalStateException("Could not locate Compose palette state");
            XposedBridge.log("[SpotifyPlus] Live Compose palette state initialized");
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void applyCreativeWorkAlbumHeader(Object header, Integer extractedColor) throws Throwable {
        Method getViewMethod = creativeWorkGetViewMethod;
        if (getViewMethod == null) return;
        View appBar = (View) getViewMethod.invoke(header);
        applyAlbumHeader(header, appBar, extractedColor, false);
    }

    private void applyAlbumHeader(Object header, View appBar, Integer extractedColor, boolean modern) {
        if (appBar == null) return;
        View artworkBackground = appBar.findViewById(resourceId("id", modern ? "cwp_header_artwork_background" : "artwork_background"));

        if (extractedColor != null) XposedHelpers.setAdditionalInstanceField(header, "spotifyplus.headerColor", extractedColor);
        else extractedColor = (Integer) XposedHelpers.getAdditionalInstanceField(header, "spotifyplus.headerColor");
        bindAlbumGradient(artworkBackground,extractedColor);
        if (!paletteEnabled()) return;
        if (!GlassStyle.wantsGlass(appBar,ownsAnimatedSurface(appBar)) && !ownsAnimatedSurface(appBar)) appBar.setBackgroundColor(baseBackground());
        View toolbar = appBar.findViewById(resourceId("id", "toolbar"));
        if (toolbar != null && !GlassStyle.wantsGlass(toolbar,ownsAnimatedSurface(toolbar)) && !ownsAnimatedSurface(toolbar)) toolbar.setBackgroundColor(baseBackground());
        themeTextTree(appBar.findViewById(resourceId("id", modern ? "cwp_header_title" : "title")), textColor());
        themeTextTree(appBar.findViewById(resourceId("id", modern ? "cwp_header_creatorsRow" : "creator")), textColor());
        themeTextTree(appBar.findViewById(resourceId("id", "toolbar_title")), textColor());
        View metadata = appBar.findViewById(resourceId("id", modern ? "cwp_header_metadataRow" : "metadata_container"));
        themeTextTree(metadata, subduedColor());
        themeTextTree(appBar.findViewById(resourceId("id", modern ? "cwp_header_preTitle" : "preTitle")), accentColor());
    }

    private static void themeTextTree(View view, int color) {
        if (view instanceof TextView) ((TextView) view).setTextColor(color);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) themeTextTree(group.getChildAt(i), color);
        }
    }

    private static void refreshComposeHosts() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(ThemeHook::refreshComposeHosts);
            return;
        }
        try {
            if (paletteStateWrite != null) paletteStateWrite.invoke(paletteState, paletteGeneration);
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static void observePalette() {
        try {
            if (paletteStateRead != null) paletteStateRead.invoke(paletteState);
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static volatile PaletteColors cachedNativePalette;
    private static volatile int cachedNativePaletteGen = -1;

    private static final PaletteColors DEFAULT_NATIVE_PALETTE = new PaletteColors(
            new int[]{0xff121212,0xff1f1f1f,0x1affffff,0xff1f1f1f,0xff000000,0xff2a2a2a,
                    0xff191919,0x24ffffff,0x36ffffff,0xff1ed760,0xff3be477,0xff1abc54,0xff292929},
            new int[]{0xffffffff,0xffb3b3b3,0xff1ed760,0xff000000,0xffffffff,0xff539df5,0xffed2c3f,0xffffa42b,0xff1ed760});

    private static PaletteColors currentNativePalette() {
        if (!paletteEnabled()) return DEFAULT_NATIVE_PALETTE;
        int gen = paletteGeneration;
        PaletteColors existing = cachedNativePalette;
        if (existing != null && cachedNativePaletteGen == gen) {
            return existing;
        }
        PaletteColors created = new PaletteColors(new int[]{baseBackground(), surfaceColor(), tintedColor(), backgroundHighlight(),
                backgroundPress(), surfaceHighlight(), surfacePress(), tintedHighlight(),
                tintedPress(), accentColor(), accentHighlightColor(), accentPressColor(), decorativeSubduedColor()},
                new int[]{textColor(), subduedColor(), accentColor(), onAccentColor(), decorativeColor(), announcementColor(),
                        negativeColor(), warningColor(), positiveColor()});
        cachedNativePalette = created;
        cachedNativePaletteGen = gen;
        return created;
    }

    private void hookNativeViews() {
        try {
            XposedBridge.hookMethod(View.class.getDeclaredConstructor(Context.class, AttributeSet.class, int.class, int.class), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    nativeViews.put((View) param.thisObject, currentNativePalette());
                }
            });
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!paletteEnabled()) return;
                    View view = (View) param.thisObject;
                    if (view == null) return;
                    PaletteColors current = currentNativePalette();
                    PaletteColors previous = nativeViews.get(view);
                    if (previous == current) return;
                    if (previous == null) {
                        nativeViews.put(view, current);
                        return;
                    }
                    try {
                        NativePaletteRefresh refresh = new NativePaletteRefresh();
                        GlassStyle.refreshSavedPalette(view, refresh, previous, current);
                        animatedBackground.refreshSavedPalette(view, refresh, previous, current);
                        refresh.refresh(view, previous, current);
                        nativeViews.put(view, current);
                    } catch (Throwable throwable) {
                        XposedBridge.log("[SpotifyPlus] Attached view palette refresh failed for " + view.getClass().getName());
                        XposedBridge.log(throwable);
                    }
                }
            });
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static void seedMountedViewsIfUntracked(PaletteColors fallback) {
        if (!paletteEnabled()) return;
        Set<View> roots = Collections.newSetFromMap(new IdentityHashMap<>());
        synchronized (activityPaletteGenerations) {
            for (Activity activity : activityPaletteGenerations.keySet()) {
                if (activity != null && !activity.isDestroyed() && activity.getWindow() != null) {
                    roots.add(activity.getWindow().getDecorView());
                }
            }
        }
        Activity visible = visibleActivity.get();
        if (visible != null && !visible.isDestroyed() && visible.getWindow() != null) {
            roots.add(visible.getWindow().getDecorView());
        }
        Activity current = com.lenerd46.spotifyplus.References.currentActivity;
        if (current != null && !current.isDestroyed() && current.getWindow() != null) {
            roots.add(current.getWindow().getDecorView());
        }
        if (roots.isEmpty()) return;
        List<View> untracked = new ArrayList<>();
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>(roots);
        while (!stack.isEmpty()) {
            View node = stack.pop();
            if (node == null || !node.isAttachedToWindow()) continue;
            if (!nativeViews.containsKey(node)) {
                untracked.add(node);
            }
            if (node instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child != null) stack.push(child);
                }
            }
        }
        if (untracked.isEmpty()) return;
        synchronized (nativeViews) {
            for (View node : untracked) {
                nativeViews.putIfAbsent(node, fallback);
            }
        }
    }

    private static void refreshNativeViews() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(ThemeHook::refreshNativeViews);
            return;
        }
        if (paletteEnabled()) {
            seedMountedViewsIfUntracked(DEFAULT_NATIVE_PALETTE);
        }
        PaletteColors next = currentNativePalette();
        Map<View, PaletteColors> views;
        synchronized (nativeViews) { views = new IdentityHashMap<>(nativeViews); }
        NativePaletteRefresh refresh = new NativePaletteRefresh();
        int updated = 0;
        for (Map.Entry<View, PaletteColors> entry : views.entrySet()) {
            View view = entry.getKey();
            if (view == null || !view.isAttachedToWindow()) continue;
            try {
                GlassStyle.refreshSavedPalette(view, refresh, entry.getValue(), next);
                animatedBackground.refreshSavedPalette(view, refresh, entry.getValue(), next);
                refresh.refresh(view, entry.getValue(), next);
                nativeViews.put(view, next);
                updated++;
            } catch (Throwable throwable) {
                XposedBridge.log("[SpotifyPlus] Native palette refresh failed for " + view.getClass().getName());
                XposedBridge.log(throwable);
            }
        }
        List<View> headers;
        synchronized (homeHeaders) { headers = new ArrayList<>(homeHeaders.keySet()); }
        for (View header : headers) {
            try { applyHomeHeaderPalette(header); }
            catch (Throwable throwable) { XposedBridge.log(throwable); }
        }
        refreshShortcutCards();
        Map<Object, NativeAccentBinding> icons;
        synchronized (nativeAccentIcons) { icons = new IdentityHashMap<>(nativeAccentIcons); }
        for (Map.Entry<Object, NativeAccentBinding> entry : icons.entrySet()) {
            try {
                NativeAccentBinding binding = entry.getValue();
                binding.setter.invoke(entry.getKey(), binding.sourceColor);
            } catch (Throwable throwable) { XposedBridge.log(throwable); }
        }
        List<Activity> activities;
        synchronized (activityPaletteGenerations) { activities = new ArrayList<>(activityPaletteGenerations.keySet()); }
        for (Activity activity : activities) {
            if (activity.isDestroyed()) continue;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) activity.getTheme().rebase();
            if (activity.getWindow() != null) {
                activity.getWindow().getDecorView().invalidate();
            }
        }
        XposedBridge.log("[SpotifyPlus] Live palette " + paletteGeneration + ": refreshed " + updated + " native views across " + activities.size() + " activities");
    }

    private void handlePlayerState(Object playerState) {
        if (playerState == null) return;
        try {
            ClassLoader loader = appearanceLoader != null ? appearanceLoader : playerState.getClass().getClassLoader();
            Class<?> trackClass = XposedHelpers.findClass("com.spotify.player.model.ContextTrack", loader);
            Object track = findCurrentTrackFromAccessors(playerState, trackClass);
            if (track == null) track = findObjectOfType(playerState, trackClass, 3, new IdentityHashMap<>());
            Map<?, ?> metadata = extractTrackMetadata(track);
            if (metadata == null) return;
            ArtworkUrlResolver.ResolvedArtwork resolved = ArtworkUrlResolver.resolve(metadata);
            if (resolved != null) {
                requestArtworkTheme(resolved.url(), resolved.fallbackColor());
            }
        } catch (Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static Map<?, ?> extractTrackMetadata(Object track) {
        if (track == null) return null;
        try {
            Method metadataMethod = track.getClass().getMethod("metadata");
            metadataMethod.setAccessible(true);
            Object result = metadataMethod.invoke(track);
            if (result instanceof Map<?, ?> map && !map.isEmpty()) return map;
        } catch (Throwable ignored) {}
        Map<?, ?> metadata = findMapWithKey(track, "image_large_url", 2, new IdentityHashMap<>());
        if (metadata == null) metadata = findMapWithKey(track, "image_url", 2, new IdentityHashMap<>());
        if (metadata == null) metadata = findMapWithKey(track, "show_image_url", 2, new IdentityHashMap<>());
        return metadata;
    }

    private void hookTrackArtworkColor() {
        // Named model survives changes to obfuscated Rx consumers in 9.1.94+.
        try {
            XposedHelpers.findAndHookMethod("com.spotify.player.model.AutoValue_PlayerState$Builder", lpparm.classLoader, "build", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam param) {
                    handlePlayerState(param.getResult());
                }
            });
        } catch (Throwable error) { XposedBridge.log(error); }

        try {
            Class<?> playerStateClass = XposedHelpers.findClass("com.spotify.player.model.PlayerState", lpparm.classLoader);
            Class<?> contextTrackClass = XposedHelpers.findClass("com.spotify.player.model.ContextTrack", lpparm.classLoader);
            var playerConsumerMethods = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create().returnType(void.class).paramTypes(Object.class).usingStrings("image_url").declaredClass(ClassMatcher.create().fieldCount(2).addInterface("io.reactivex.rxjava3.functions.Consumer").addFieldForType(int.class))));
            if (playerConsumerMethods.isEmpty()) {
                XposedBridge.log("[SpotifyPlus] Legacy Rx artwork-color hook skipped: no compatible player-state consumer was found");
                return;
            }
            XposedBridge.log("[SpotifyPlus] Auto-theme player-state consumers: " + playerConsumerMethods.stream().map(MethodData::getDescriptor).collect(java.util.stream.Collectors.joining(", ")));
            Set<String> hookedDescriptors = new HashSet<>();
            for (MethodData playerConsumerMethod : playerConsumerMethods) {
                if (!hookedDescriptors.add(playerConsumerMethod.getDescriptor())) continue;
                Method consumerMethod = playerConsumerMethod.getMethodInstance(lpparm.classLoader);
                boolean metadataFlatteningConsumer = getInstanceFields(consumerMethod.getDeclaringClass()).stream().anyMatch(field -> field.getType() == Object.class);
                XposedBridge.hookMethod(consumerMethod, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Map<?, ?> metadata = findCurrentTrackMetadata(param.args[0], playerStateClass, contextTrackClass);
                            if (metadata == null && metadataFlatteningConsumer) metadata = findMapWithKey(param.args[0], "image_url", 4, new IdentityHashMap<>());
                            if (metadata == null) return;
                            ArtworkUrlResolver.ResolvedArtwork resolved = ArtworkUrlResolver.resolve(metadata);
                            if (resolved == null) return;
                            requestArtworkTheme(resolved.url(), resolved.fallbackColor());
                        } catch (Throwable throwable) {
                            XposedBridge.log(throwable);
                        }
                    }
                });
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private void abortInFlightArtworkDownload() {
        HttpURLConnection conn = activeArtworkConnection.getAndSet(null);
        if (conn != null) {
            try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private void requestArtworkTheme(String spotifyImageUrl, Integer fallbackColor) {
        boolean wantAutoTheme = themeEnabled && (autoThemeEnabled || prefs.getBoolean("auto_theme", false));
        // When API-2 ThemeHook owns Auto Theme and animated background is off, let API-2 run the single
        // coordinated fetch + smooth fade and push live updates back via syncLivePalette/syncFromUnified.
        if (api2ThemeOwnerActive && !animatedBackgroundEnabled) {
            return;
        }
        if (!wantAutoTheme && !animatedBackgroundEnabled) {
            lastArtworkUrl = null;
            artworkRequestGeneration.incrementAndGet();
            abortInFlightArtworkDownload();
            return;
        }
        String downloadUrl = normalizeArtworkUrl(spotifyImageUrl);

        if (downloadUrl == null) {
            if (fallbackColor != null && wantAutoTheme) {
                int generation = artworkRequestGeneration.incrementAndGet();
                abortInFlightArtworkDownload();
                paletteHandler.post(() -> {
                    if (generation == artworkRequestGeneration.get()) {
                        lastArtworkSwatches = Swatches.single(fallbackColor);
                        applyArtworkTheme(lastArtworkSwatches);
                    }
                });
            }
            return;
        }

        String styleId = autoThemeStyle != null ? autoThemeStyle.id() : "neutral";
        String requestKey = downloadUrl + "|" + styleId;
        if (requestKey.equals(lastArtworkUrl)
                && (!animatedBackgroundEnabled || lastArtworkRequestedForAnimation)) {
            return;
        }

        lastArtworkRequestedForAnimation = animatedBackgroundEnabled;
        lastArtworkUrl = requestKey;

        int generation = artworkRequestGeneration.incrementAndGet();
        abortInFlightArtworkDownload();

        Swatches cachedColor = artworkColorCache.get(downloadUrl);

        if (cachedColor != null && !animatedBackgroundEnabled) {
            if (api2ThemeOwnerActive) return;
            paletteHandler.post(() -> {
                if (generation == artworkRequestGeneration.get()) {
                    lastArtworkSwatches = cachedColor;
                    applyArtworkTheme(cachedColor);
                }
            });
            return;
        }

        artworkExecutor.execute(() -> {
            if (generation != artworkRequestGeneration.get()) return;
            Swatches selectedColor = null;

            try {
                Bitmap artwork = downloadArtwork(downloadUrl, generation);
                if (generation != artworkRequestGeneration.get()) {
                    if (artwork != null) artwork.recycle();
                    return;
                }

                if (artwork != null) {
                    selectedColor = selectArtworkColor(artwork);

                    if (animatedBackgroundEnabled) {
                        Bitmap thumbnail = Bitmap.createScaledBitmap(artwork, 100, 100, true);
                        if (thumbnail == artwork) thumbnail = artwork.copy(Bitmap.Config.ARGB_8888, false);
                        final Bitmap image = thumbnail;
                        paletteHandler.post(() -> {
                            if (generation == artworkRequestGeneration.get()) animatedBackground.updateImage(image);
                            image.recycle();
                        });
                    }
                    artwork.recycle();
                }
            } catch (Throwable throwable) {
                if (generation == artworkRequestGeneration.get()) {
                    XposedBridge.log(throwable);
                }
            }

            if (generation != artworkRequestGeneration.get()) return;

            if (selectedColor != null) artworkColorCache.put(downloadUrl, selectedColor);
            else if (fallbackColor != null) selectedColor = Swatches.single(fallbackColor);

            if (selectedColor == null) {
                // Allow retry on subsequent player-state updates after transient network failure.
                if (requestKey.equals(lastArtworkUrl)) lastArtworkUrl = null;
                return;
            }


            final Swatches result = selectedColor;

            if (api2ThemeOwnerActive) return;
            paletteHandler.post(() -> {
                if (generation != artworkRequestGeneration.get()) {
                    return;
                }
                lastArtworkSwatches = result;
                applyArtworkTheme(result);
            });
        });
    }

    private static String normalizeArtworkUrl(String imageUrl) {
        return ArtworkUrlResolver.normalizeUrl(imageUrl);
    }

    private Bitmap downloadArtwork(String imageUrl, int generation) throws Exception {
        HttpURLConnection connection = null;

        try {
            if (generation != artworkRequestGeneration.get()) return null;
            connection = (HttpURLConnection) new URL(imageUrl).openConnection();
            activeArtworkConnection.set(connection);

            connection.setConnectTimeout(6000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "SpotifyPlus/ArtworkTheme");

            int status = connection.getResponseCode();
            if (generation != artworkRequestGeneration.get()) return null;

            if (status < 200 || status >= 300) {
                throw new IllegalStateException("Artwork request returned HTTP " + status);
            }

            try (InputStream stream = connection.getInputStream()) {
                if (generation != artworkRequestGeneration.get()) return null;
                Bitmap decoded = BitmapFactory.decodeStream(stream);

                if (decoded == null) {
                    return null;
                }

                int width = decoded.getWidth();
                int height = decoded.getHeight();
                int largest = Math.max(width, height);

                if (largest <= 64) {
                    return decoded;
                }

                float scale = 64.0f / largest;

                int scaledWidth = Math.max(1, Math.round(width * scale));

                int scaledHeight = Math.max(1, Math.round(height * scale));

                Bitmap scaled = Bitmap.createScaledBitmap(decoded, scaledWidth, scaledHeight, true);

                if (scaled != decoded) {
                    decoded.recycle();
                }

                return scaled;
            }
        } finally {
            if (connection != null) {
                activeArtworkConnection.compareAndSet(connection, null);
                connection.disconnect();
            }
        }
    }

    private static Swatches selectArtworkColor(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        return ArtworkColorExtractor.extractSwatches(pixels);
    }

    private static int averageBitmapColor(int[] pixels) {
        long red = 0;
        long green = 0;
        long blue = 0;
        int count = 0;

        for (int pixel : pixels) {
            if (Color.alpha(pixel) < 200) {
                continue;
            }

            red += Color.red(pixel);
            green += Color.green(pixel);
            blue += Color.blue(pixel);
            count++;
        }

        if (count == 0) {
            return 0xFF303030;
        }

        return Color.rgb((int) (red / count), (int) (green / count), (int) (blue / count));
    }

    private void applyArtworkTheme(Swatches artworkColor) {
        if (!themeEnabled || !(autoThemeEnabled || prefs.getBoolean("auto_theme", false))) return;
        ThemePaletteGenerator.Style style = autoThemeStyle != null
                ? autoThemeStyle
                : ThemePaletteGenerator.Style.parse(prefs.getString("auto_theme_mode", "neutral"));
        Map<String, Integer> generated = new java.util.LinkedHashMap<>(ThemePaletteGenerator.generate(artworkColor, style));
        if (manualOverridesEnabled && manualOverrideSlots != null && !manualOverrideSlots.isEmpty()) {
            ThemePaletteGenerator.mergeOverrides(generated, manualOverrideSlots);
        }
        applyLegacySlots(ThemePaletteGenerator.toLegacySlots(generated, style));
        onPaletteChanged(lpparm.classLoader);
        refreshAlbumGradients();
    }

    private static int blendColors(int first, int second, float secondAmount) {
        float firstAmount = 1.0f - secondAmount;

        return Color.rgb(Math.round(Color.red(first) * firstAmount + Color.red(second) * secondAmount), Math.round(Color.green(first) * firstAmount + Color.green(second) * secondAmount), Math.round(Color.blue(first) * firstAmount + Color.blue(second) * secondAmount));
    }

    private void hookVisibleActivity() {
        try {
            Application application = context instanceof Application ? (Application) context : null;
            if (application == null && context.getApplicationContext() instanceof Application) application = (Application) context.getApplicationContext();
            if (application == null) throw new IllegalStateException("Could not obtain Spotify's Application for activity lifecycle tracking");
            application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityResumed(Activity activity) {
                    if (!context.getPackageName().equals(activity.getPackageName())) return;
                    visibleActivity = new WeakReference<>(activity);
                    if (usesAnimatedBackground()) animatedBackground.show(activity);
                    boolean stale;
                    synchronized (activityPaletteGenerations) {
                        Integer appliedGeneration = activityPaletteGenerations.get(activity);
                        if (appliedGeneration == null) {
                            activityPaletteGenerations.put(activity, recreationGeneration);
                            stale = false;
                        } else {
                            stale = appliedGeneration != recreationGeneration;
                            if (stale) activityPaletteGenerations.put(activity, recreationGeneration);
                        }
                    }
                    if (stale) paletteHandler.post(() -> recreateActivity(activity));
                }
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                    activityPaletteGenerations.put(activity, recreationGeneration);
                }
                @Override
                public void onActivityStarted(Activity activity) {}
                @Override
                public void onActivityPaused(Activity activity) { animatedBackground.hide(activity); }
                @Override
                public void onActivityStopped(Activity activity) {}
                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}
                @Override
                public void onActivityDestroyed(Activity activity) { animatedBackground.hide(activity); activityPaletteGenerations.remove(activity); }
            });
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static void recreateVisibleActivity() {
        recreationGeneration++;
        Activity activity = visibleActivity.get();

        if (activity == null) {
            return;
        }

        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        synchronized (activityPaletteGenerations) {
            activityPaletteGenerations.put(activity, recreationGeneration);
        }

        recreateActivity(activity);
    }

    private static void recreateActivity(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.getTheme().rebase();
            }

            if (BeautifulLyricsHook.isOverlayShowing(activity)) {
                View content = activity.findViewById(android.R.id.content);
                if (content != null) {
                    content.requestLayout();
                    content.invalidate();
                }
                activity.getWindow().getDecorView().invalidate();
                return;
            }


            RemoveCreateButtonHook.resetSettingsOverlayState();
            activity.recreate();
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
    }

    private static int bestTextColor(int background) {
        int lightText = 0xFFF8FAFC;
        int darkText = 0xFF101418;

        double lightContrast = contrastRatio(lightText, background);
        double darkContrast = contrastRatio(darkText, background);

        return lightContrast >= darkContrast ? lightText : darkText;
    }

    private static int ensureContrast(int foreground, int background, int contrastTarget, double minimumRatio) {
        return com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(foreground, background, contrastTarget, minimumRatio);
    }

    private static double contrastRatio(int first, int second) {
        return com.lenerd46.spotifyplus.theme.ThemeContrast.ratio(first, second);
    }

    private static double relativeLuminance(int color) {
        return com.lenerd46.spotifyplus.theme.ThemeContrast.luminance(color);
    }

    private int resourceId(String type, String name) {
        int identifier = context.getResources().getIdentifier(name, type, context.getPackageName());
        if (identifier == 0) throw new IllegalStateException("Missing Spotify resource " + type + "/" + name);
        return identifier;
    }

    private int optionalResourceId(String type, String name) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    private static List<Field> getInstanceFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    private static Object getInstanceFieldValue(Object object, Class<?> fieldType) throws Throwable {
        for (Field field : getInstanceFields(object.getClass())) {
            if (field.getType() == fieldType || (!fieldType.isPrimitive() && fieldType.isAssignableFrom(field.getType()))) return field.get(object);
        }
        return null;
    }

    private static Object getOnlyObjectFieldValue(Object object) throws Throwable {
        Object result = null;
        for (Field field : getInstanceFields(object.getClass())) {
            if (field.getType().isPrimitive()) continue;
            Object value = field.get(object);
            if (value == null) continue;
            if (result != null) throw new IllegalStateException("Expected one object field in " + object.getClass());
            result = value;
        }
        return result;
    }

    private static Object getConstructorField(Object object, int parameterIndex, int parameterCount) {
        try {
            Constructor<?> matched = null;
            for (Constructor<?> constructor : object.getClass().getDeclaredConstructors()) {
                if (constructor.getParameterCount() == parameterCount) {
                    if (matched != null) throw new IllegalStateException("Multiple " + parameterCount + "-argument constructors in " + object.getClass());
                    matched = constructor;
                }
            }
            if (matched == null) throw new IllegalStateException("No " + parameterCount + "-argument constructor in " + object.getClass());
            Object value = getInstanceFieldValue(object, matched.getParameterTypes()[parameterIndex]);
            if (value == null) throw new IllegalStateException("Could not map constructor parameter " + parameterIndex + " in " + object.getClass());
            return value;
        } catch (Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    private static int findEncoreBaseColor(Object backgrounds) {
        try {
            for (Field field : getInstanceFields(backgrounds.getClass())) {
                if (field.getType() != long.class) continue;
                int color = unpackColor(field.getLong(backgrounds));
                if (color == 0xFF121212 || color == 0xFF1F1F1F || color == 0x1AFFFFFF || color == 0xFF1ED760) return color;
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        return 0;
    }

    private static boolean hasPackedColor(Object object, int color) {
        try {
            for (Field field : getInstanceFields(object.getClass())) {
                if (field.getType() == long.class && unpackColor(field.getLong(object)) == color) return true;
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        return false;
    }

    private static View findRootViewWithId(Object object, int id, int depth) {
        return findRootViewWithId(object, id, depth, new IdentityHashMap<>());
    }

    private static View findRootViewWithId(Object object, int id, int depth, IdentityHashMap<Object, Boolean> visited) {
        if (object == null || visited.put(object, Boolean.TRUE) != null) return null;
        if (object instanceof View) {
            View view = (View) object;
            if (view.findViewById(id) != null) {
                View root = view;
                ViewParent parent = root.getParent();
                while (parent instanceof View) {
                    root = (View) parent;
                    parent = root.getParent();
                }
                return root;
            }
        }
        if (depth == 0) return null;
        try {
            for (Field field : getInstanceFields(object.getClass())) {
                if (field.getType().isPrimitive()) continue;
                Object value = field.get(object);
                if (value == null || value instanceof Class || value instanceof String || value instanceof Number || value instanceof Collection || value instanceof Map) continue;
                View root = findRootViewWithId(value, id, depth - 1, visited);
                if (root != null) return root;
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        return null;
    }

    private static Map<?, ?> findMapWithKey(Object object, String key, int depth, IdentityHashMap<Object, Boolean> visited) {
        if (object == null || visited.put(object, Boolean.TRUE) != null) return null;
        if (object instanceof Map) return ((Map<?, ?>) object).containsKey(key) ? (Map<?, ?>) object : null;
        if (depth == 0 || object instanceof Class || object instanceof String || object instanceof Number || object instanceof Boolean || object instanceof Character || object instanceof Context || object instanceof View || object.getClass().isEnum()) return null;
        if (object instanceof Collection) {
            for (Object value : (Collection<?>) object) {
                Map<?, ?> found = findMapWithKey(value, key, depth - 1, visited);
                if (found != null) return found;
            }
            return null;
        }
        try {
            for (Field field : getInstanceFields(object.getClass())) {
                if (field.getType().isPrimitive()) continue;
                Map<?, ?> found = findMapWithKey(field.get(object), key, depth - 1, visited);
                if (found != null) return found;
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        return null;
    }

    private static Map<?, ?> findCurrentTrackMetadata(Object event, Class<?> playerStateClass, Class<?> contextTrackClass) {
        Object playerState = findObjectOfType(event, playerStateClass, 3, new IdentityHashMap<>());
        if (playerState == null) return null;
        Object currentTrack = findCurrentTrackFromAccessors(playerState, contextTrackClass);
        if (currentTrack == null) currentTrack = findObjectOfType(playerState, contextTrackClass, 3, new IdentityHashMap<>());
        if (currentTrack == null) return null;
        return findMapWithKey(currentTrack, "image_url", 2, new IdentityHashMap<>());
    }

    private static Object findCurrentTrackFromAccessors(Object playerState, Class<?> contextTrackClass) {
        for (Method method : playerState.getClass().getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0 || method.getReturnType().isPrimitive() || method.getReturnType() == String.class || Collection.class.isAssignableFrom(method.getReturnType()) || Map.class.isAssignableFrom(method.getReturnType())) continue;
            try {
                method.setAccessible(true);
                Object currentTrack = findObjectOfType(method.invoke(playerState), contextTrackClass, 2, new IdentityHashMap<>());
                if (currentTrack != null) return currentTrack;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object findObjectOfType(Object object, Class<?> wantedType, int depth, IdentityHashMap<Object, Boolean> visited) {
        if (object == null || visited.put(object, Boolean.TRUE) != null) return null;
        if (wantedType.isInstance(object)) return object;
        if (depth == 0 || object instanceof Class || object instanceof String || object instanceof Number || object instanceof Boolean || object instanceof Character || object instanceof Context || object instanceof View || object instanceof Collection || object instanceof Map || object.getClass().isEnum()) return null;
        try {
            for (Field field : getInstanceFields(object.getClass())) {
                if (field.getType().isPrimitive()) continue;
                Object found = findObjectOfType(field.get(object), wantedType, depth - 1, visited);
                if (found != null) return found;
            }
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
        }
        return null;
    }

    private static long packColor(int argb) {
        return (argb & 0xFFFFFFFFL) << 32;
    }

    private static int unpackColor(long composeColor) {
        return (int) (composeColor >>> 32);
    }

    public static void generateTheme(int baseColor, String mode, ClassLoader classLoader) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            themeHandler.post(() -> generateTheme(baseColor, mode, classLoader));
            return;
        }
        ThemePaletteGenerator.Style style = ThemePaletteGenerator.Style.parse(mode);
        ThemePaletteGenerator.LegacySlots slots = ThemePaletteGenerator.generateLegacy(baseColor | 0xFF000000, style);
        applyLegacySlots(slots);
        onPaletteChanged(classLoader != null ? classLoader : appearanceLoader);
        refreshAlbumGradients();
    }
}
