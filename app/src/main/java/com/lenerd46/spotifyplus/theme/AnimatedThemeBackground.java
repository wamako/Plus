package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.hooks.ThemeHook;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.content.res.ColorStateList;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.widget.ImageView;
import android.graphics.drawable.BitmapDrawable;
import java.util.IdentityHashMap;
import java.util.Map;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsBackgroundView;

public final class AnimatedThemeBackground {
    private Activity activity;
    public boolean owns(View target) { return target==player || target==navigation || headers.containsKey(target) || surfaces.containsKey(target); }
    private static com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig config() {
        return com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
    }
    private com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig previousConfig;
    public void refreshSavedPalette(View target,NativePaletteRefresh refresh,PaletteColors old,PaletteColors next) {
        if(target==player) {
            refresh.drawable(playerOriginal,old,next,false);
            playerTint=refresh.colors(playerTint,old,next,false);
        }
        if(target==navigation) refresh.drawable(navigationOriginal,old,next,false);
        HeaderBackground header=headers.get(target);
        if(header!=null) {
            refresh.drawable(header.original,old,next,false);
            refresh.drawable(header.contentScrim,old,next,false);
            refresh.drawable(header.statusScrim,old,next,false);
            header.tint=refresh.colors(header.tint,old,next,false);
        }
        SurfaceBackground surface=surfaces.get(target);
        if(surface!=null) {
            refresh.drawable(surface.original,old,next,false);
            surface.tint=refresh.colors(surface.tint,old,next,false);
        }
        if(target instanceof TextView text && navigationText.containsKey(text))
            navigationText.put(text,refresh.colors(navigationText.get(text),old,next,true));
        if(target instanceof ImageView image && navigationIcons.containsKey(image))
            navigationIcons.put(image,refresh.colors(navigationIcons.get(image),old,next,true));
    }

    public void releaseBackdrops() {
        frostedBackdrop.release();
        if (brightnessSample != null) brightnessSample.recycle();
        brightnessSample=null; brightnessCanvas=null; brightnessSampleTime=0;
    }
    public void refreshAppearance() {
        if (activity == null) return;
        forceChromeUpdate = true;
        dimmingDirty = true;
        surfacesDirty = true;
        updateChrome();
        var next=config();
        var previous=previousConfig;
        previousConfig=next;
        if (previous==null || previous.opaqueThemeBackground()!=next.opaqueThemeBackground()
                || previous.captureEnabled()!=next.captureEnabled()
                || previous.radius()!=next.radius() || previous.preset()!=next.preset()
                || previous.frostedInterval()!=next.frostedInterval() || previous.backgroundMotion()!=next.backgroundMotion()) {
            releaseBackdrops();
        }
        if (view != null) {
            setDimming(AnimatedThemePalette.backdropOverlay(ThemeHook.BACKGROUND,
                    ThemeHook.activeAutoThemeStyle(), lastSampledMaxLum, next));
            view.invalidate();
        }
        if (glass != null) glass.invalidateSelf();
        for (HeaderBackground header : headers.values()) header.animated.invalidateSelf();
        for (SurfaceBackground surface : surfaces.values()) surface.animated.invalidateSelf();
        if (navigation != null) navigation.setBackgroundColor(AnimatedThemePalette.tintedNavigation(ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), next.reducedTransparency()));
    }

    /** Immediately updates the animated canvas veil, fallback gradient, and frosted chrome for a new style/palette. */
    public void refreshTheme() {
        if (activity == null || view == null) return;
        var next = config();
        brightnessSampleTime = 0;
        frostedBackdrop.markDirty();
        dimmingDirty = true;
        surfacesDirty = true;
        forceChromeUpdate = true;
        setDimming(AnimatedThemePalette.backdropOverlay(
                ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), lastSampledMaxLum, next));
        if (artwork == null) {
            Bitmap fallback = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            fallback.setPixels(new int[]{ThemeHook.BACKGROUND, ThemeHook.ACCENT,
                    ThemeHook.SURFACE, ThemeHook.BACKGROUND_HIGHLIGHT}, 0, 2, 0, 0, 2, 2);
            view.updateImage(fallback);
            fallback.recycle();
        }
        view.invalidate();
        if (glass != null && player != null && !com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(player)) {
            glass.invalidateSelf();
        }
        for (Map.Entry<View, HeaderBackground> entry : headers.entrySet()) {
            if (!com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(entry.getKey())) {
                entry.getValue().animated.invalidateSelf();
            }
        }
        for (Map.Entry<View, SurfaceBackground> entry : surfaces.entrySet()) {
            if (!com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(entry.getKey())) {
                entry.getValue().animated.invalidateSelf();
            }
        }
        if (navigation != null) {
            navigation.setBackgroundColor(AnimatedThemePalette.tintedNavigation(
                    ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), next.reducedTransparency()));
        }
    }

    private LyricsBackgroundView view;
    private Bitmap artwork;
    private Canvas artworkCanvas;
    private final Paint artworkPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect artworkBounds = new Rect(0, 0, 100, 100);
    private final GradientDrawable dimming = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{AnimatedThemePalette.SCRIM, AnimatedThemePalette.SCRIM});
    private int dimmingColor;

    private void setDimming(int color) {
        dimmingColor = color;
        dimming.setColors(AnimatedThemePalette.artworkVeil(color, ThemeHook.SURFACE_HIGHLIGHT,
                ThemeHook.artworkGlassActive(), config()));
    }
    private double lastSampledMaxLum = 0.25;
    private Bitmap brightnessSample;
    private Canvas brightnessCanvas;
    private final int[] brightnessPixels = new int[16 * 32];
    private long brightnessSampleTime;
    private boolean dimmingDirty = true;
    private boolean surfacesDirty = true;
    private boolean forceChromeUpdate = true;
    private long lastLayoutSignature = Long.MIN_VALUE;
    private View contentRoot;
    /** A covered drawable can consume its last scheduled callback while hidden; mark dirty and invalidate all visible consumers on uncover. */
    public void resumeVisibleFrost(View root) {
        boolean resumedAny = false;
        if (glass != null && visibleInWindow(player, root)) {
            glass.invalidateSelf();
            resumedAny = true;
        }
        for (var item : headers.entrySet()) {
            if (visibleInWindow(item.getKey(), root)) {
                item.getValue().animated.invalidateSelf();
                resumedAny = true;
            }
        }
        for (var item : surfaces.entrySet()) {
            if (visibleInWindow(item.getKey(), root)) {
                item.getValue().animated.invalidateSelf();
                resumedAny = true;
            }
        }
        if (resumedAny) {
            frostedBackdrop.markDirty();
            surfacesDirty = true;
        }
    }

    private static boolean visibleInWindow(View owner, View root) {
        return owner != null && owner.getRootView() == root && owner.isAttachedToWindow()
                && owner.isShown() && !com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(owner);
    }

    private View player;
    private View navigation;
    private Drawable playerOriginal;
    private ColorStateList playerTint;
    private Drawable navigationOriginal;
    private FrostedPlayerDrawable glass;
    private final FrostedBackdrop frostedBackdrop = new FrostedBackdrop();
    private final Map<View, SurfaceBackground> surfaces = new IdentityHashMap<>();
    private final Map<View, Boolean> trackRows = new java.util.WeakHashMap<>();
    private final Map<Integer, String> resourceNames = new java.util.HashMap<>();
    private final Map<String, Integer> idCache = new java.util.HashMap<>();
    private long surfacesInvalidatedAt;
    private long lastChromeUpdateAt;
    private boolean chromeUpdateScheduled;
    private final Runnable scheduledChromeUpdate = () -> {
        com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.CHROME_CALLBACK.record();
        chromeUpdateScheduled=false;
        if(contentRoot!=null && contentRoot.hasWindowFocus()) updateChrome();
    };
    private final ViewTreeObserver.OnWindowFocusChangeListener focusListener=focused->{
        if(contentRoot==null) return;
        if(focused) { forceChromeUpdate=true; dimmingDirty=true; surfacesDirty=true; updateChrome(); contentRoot.invalidate(); }
        else {
            contentRoot.removeCallbacks(scheduledChromeUpdate);
            chromeUpdateScheduled=false;
            releaseBackdrops();
            if(glass!=null) glass.release();
            for(HeaderBackground header:this.headers.values()) header.animated.release();
        }
    };
    private final class SurfaceBackground {
        Drawable original;
        ColorStateList tint;
        final FrostedSurfaceDrawable animated;

        SurfaceBackground(View target, FrostedSurfaceDrawable.Surface surface) {
            animated = new FrostedSurfaceDrawable(AnimatedThemeBackground.this, target, surface);
            apply(target);
        }

        void apply(View target) {
            if (target.getBackground() != animated) {
                com.lenerd46.spotifyplus.features.GlassStyle.restore(target);
                original = target.getBackground();
                tint = target.getBackgroundTintList();
                animated.setOriginal(original);
                replaceBackground(target, animated, tint);

                animated.setOriginal(original);
            } else {
                tint = target.getBackgroundTintList();
            }
        }

        void restore(View target) {
            animated.release();
            if (target.getBackground() == animated) replaceBackground(target, original, tint);
        }
    }
    private final Map<View, HeaderBackground> headers = new IdentityHashMap<>();
    private static final class HeaderBackground {
        final Drawable original;
        ColorStateList tint;
        final FrostedPlayerDrawable animated;
        Drawable contentScrim;
        Drawable statusScrim;
        java.lang.reflect.Method setContentScrim;
        java.lang.reflect.Method setStatusScrim;
        HeaderBackground(AnimatedThemeBackground source, View target) {
            com.lenerd46.spotifyplus.features.GlassStyle.restore(target);
            original = target.getBackground();
            tint = target.getBackgroundTintList();
            animated = new FrostedPlayerDrawable(source, target, true);
            if (target.getClass().getName().endsWith(".CollapsingToolbarLayout")) {
                try {
                    contentScrim = (Drawable) target.getClass().getMethod("getContentScrim").invoke(target);
                    statusScrim = (Drawable) target.getClass().getMethod("getStatusBarScrim").invoke(target);
                    setContentScrim = target.getClass().getMethod("setContentScrim", Drawable.class);
                    setStatusScrim = target.getClass().getMethod("setStatusBarScrim", Drawable.class);
                } catch (ReflectiveOperationException ignored) {}
            }
        }
        void scrims(View target, boolean restore) {
            try {
                if (setContentScrim != null) setContentScrim.invoke(target, restore ? contentScrim : null);
                if (setStatusScrim != null) setStatusScrim.invoke(target, restore ? statusScrim : null);
            } catch (ReflectiveOperationException ignored) {}
        }
    }
    private final Map<TextView, ColorStateList> navigationText = new IdentityHashMap<>();
    private final Map<ImageView, ColorStateList> navigationIcons = new IdentityHashMap<>();
    private final ColorStateList navigationColors = new ColorStateList(new int[][]{
            {-android.R.attr.state_enabled}, {android.R.attr.state_selected},
            {android.R.attr.state_activated}, {}},
            new int[]{0x80EBEDF2, AnimatedThemePalette.TEXT, AnimatedThemePalette.TEXT, 0xFFCCD3DF});
    private final ViewTreeObserver.OnScrollChangedListener scrollListener = () -> {
        surfacesDirty = true;
    };
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = () -> {
        com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.CHROME_LAYOUT.record();
        if (contentRoot == null || !contentRoot.hasWindowFocus()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastChromeUpdateAt >= 600L) {
            forceChromeUpdate = true;
        }
        long signature = layoutSignature(contentRoot);
        if (!forceChromeUpdate && signature == lastLayoutSignature) return;
        if (now - lastChromeUpdateAt >= 80) {
            updateChrome();
        } else if (!chromeUpdateScheduled) {
            chromeUpdateScheduled = true;
            contentRoot.postDelayed(scheduledChromeUpdate, 80 - (now - lastChromeUpdateAt));
        }
    };
    private final ViewTreeObserver.OnPreDrawListener drawListener = () -> {
        com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.CHROME_DRAW.record();
        if (contentRoot == null || !contentRoot.hasWindowFocus()) { releaseBackdrops(); return true; }
        if (dimmingDirty) {
            updateDimming();
        }
        for (Map.Entry<View, HeaderBackground> entry : headers.entrySet()) {
            View target = entry.getKey();
            entry.getValue().scrims(target, false);
            if (target.getBackgroundTintList() != null) target.setBackgroundTintList(null);
            if (target.getBackground() != entry.getValue().animated) target.setBackground(entry.getValue().animated);
        }

        if (player != null && glass != null) {
            if (player.getBackgroundTintList() != null) player.setBackgroundTintList(null);
            if (player.getBackground() != glass) player.setBackground(glass);
        }
        boolean shouldRefresh = surfacesDirty || config().animateThemeFrost();
        if (shouldRefresh) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - surfacesInvalidatedAt >= config().frostedInterval()) {
                for (Map.Entry<View, SurfaceBackground> entry : surfaces.entrySet()) {
                    View target = entry.getKey();
                    entry.getValue().apply(target);
                    if (target.isShown() && !com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(target)) {
                        entry.getValue().animated.invalidateSelf();
                    }
                }
                surfacesInvalidatedAt = now;
                surfacesDirty = false;
            }
        }
        return true;
    };

    private static long layoutSignature(View root) {
        long hash = 1469598103934665603L;
        hash = (hash ^ root.getWidth()) * 1099511628211L;
        hash = (hash ^ root.getHeight()) * 1099511628211L;
        if (root instanceof ViewGroup group) {
            int count = group.getChildCount();
            hash = (hash ^ count) * 1099511628211L;
            for (int i = 0; i < count; i++) {
                View child = group.getChildAt(i);
                hash = (hash ^ child.getId()) * 1099511628211L;
                hash = (hash ^ child.getVisibility()) * 1099511628211L;
                hash = (hash ^ child.getWidth()) * 1099511628211L;
                hash = (hash ^ child.getHeight()) * 1099511628211L;
                hash = (hash ^ child.getTop()) * 1099511628211L;
                if (child instanceof ViewGroup inner) {
                    hash = (hash ^ inner.getChildCount()) * 1099511628211L;
                }
            }
        }
        return hash;
    }

    public void show(Activity next) {
        if (activity == next && view != null) return;
        hide();
        View content = next.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) return;
        Bitmap image = artwork;
        if (image == null) {
            image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            image.setPixels(new int[]{ThemeHook.BACKGROUND, ThemeHook.ACCENT,
                    ThemeHook.SURFACE, ThemeHook.BACKGROUND_HIGHLIGHT}, 0, 2, 0, 0, 2, 2);
        }
        previousConfig=config();
        view = new LyricsBackgroundView(next, image, true);
        if (artwork == null) image.recycle();
        setDimming(initialDimming(config()));
        view.setForeground(dimming);
        view.setClickable(false);
        view.setFocusable(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ((FrameLayout) content).addView(view, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        activity = next;
        contentRoot = content;
        content.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        content.getViewTreeObserver().addOnPreDrawListener(drawListener);
        content.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        content.getViewTreeObserver().addOnWindowFocusChangeListener(focusListener);
        updateChrome();
    }

    private static int initialDimming(com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig config) {
        return AnimatedThemePalette.backdropOverlay(ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), 0.28, config);
    }

    private void updateDimming() {
        var activeConfig = config();
        if (!activeConfig.captureSafe() || !activeConfig.backgroundMotion() || activeConfig.opaqueThemeBackground() || activeConfig.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.PERFORMANCE) {
            dimmingDirty = false;
            return;
        }
        if (view == null || view.getChildCount() == 0 || view.getWidth() == 0 || view.getHeight() == 0) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - brightnessSampleTime < activeConfig.brightnessInterval()) return;
        try {
            brightnessSampleTime = now;
            if (brightnessSample == null) {
                brightnessSample = Bitmap.createBitmap(16, 32, Bitmap.Config.ARGB_8888);
                brightnessCanvas = new Canvas(brightnessSample);
            }
            brightnessSample.eraseColor(0xFF000000);
            int saved = brightnessCanvas.save();
            brightnessCanvas.scale(16f / view.getWidth(), 32f / view.getHeight());

            view.getChildAt(0).draw(brightnessCanvas);
            brightnessCanvas.restoreToCount(saved);
            brightnessSample.getPixels(brightnessPixels, 0, 16, 0, 0, 16, 32);
            double maxLum = 0.0;
            for (int pixel : brightnessPixels) {
                double lum = ThemeContrast.luminance(pixel | 0xFF000000);
                if (lum > maxLum) maxLum = lum;
            }
            lastSampledMaxLum = maxLum;
            int targetColor = AnimatedThemePalette.backdropOverlay(
                    ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), maxLum, activeConfig);
            int currentColor = dimmingColor;
            if ((currentColor & 0x00FFFFFF) != (targetColor & 0x00FFFFFF)) {
                setDimming(targetColor);
                dimmingDirty = false;
            } else {
                int currentAlpha = currentColor >>> 24;
                int targetAlpha = targetColor >>> 24;
                int nextAlpha = targetAlpha >= currentAlpha ? targetAlpha : Math.max(targetAlpha, currentAlpha - 8);
                if (nextAlpha != currentAlpha) {
                    setDimming((nextAlpha << 24) | (targetColor & 0x00FFFFFF));
                    dimmingDirty = nextAlpha != targetAlpha;
                } else {
                    dimmingDirty = false;
                }
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            dimmingDirty = false;
            releaseBackdrops();
            setDimming(initialDimming(activeConfig));
            com.lenerd46.spotifyplus.features.AppearanceController.disableCapture();
        }
    }

    public void drawFrostedBackdrop(Canvas canvas, View target, android.graphics.RectF bounds,
                             Paint paint, boolean elevated) {
        frostedBackdrop.draw(canvas, view, target, bounds, paint, elevated);
    }

    private View find(String name) {
        Integer cached = idCache.get(name);
        int id = cached != null ? cached : activity.getResources().getIdentifier(name, "id", activity.getPackageName());
        if (cached == null && id != 0) idCache.put(name, id);
        return id == 0 ? null : contentRoot.findViewById(id);
    }

    private void updateChrome() {
        if (contentRoot == null) return;
        long signature = layoutSignature(contentRoot);
        boolean shouldWalk = forceChromeUpdate || signature != lastLayoutSignature;
        forceChromeUpdate = false;
        lastLayoutSignature = signature;
        lastChromeUpdateAt = android.os.SystemClock.uptimeMillis();
        if (!shouldWalk) return;
        View nextPlayer = find("now_playing_bar_layout");
        if(nextPlayer!=null && com.lenerd46.spotifyplus.features.GlassStyle.wantsGlass(nextPlayer,true)) nextPlayer=null;
        if (nextPlayer != player) {
            restorePlayer();
            player = nextPlayer;
            if (player != null) {
                com.lenerd46.spotifyplus.features.GlassStyle.restore(player);
                playerOriginal = player.getBackground();
                playerTint = player.getBackgroundTintList();
                glass = new FrostedPlayerDrawable(this, player);
                player.setBackgroundTintList(null);
                player.setBackground(glass);
            }
        }
        View nextNavigation = find("navigation_bar");
        if(nextNavigation!=null && com.lenerd46.spotifyplus.features.GlassStyle.wantsGlass(nextNavigation,true)) nextNavigation=null;
        if (nextNavigation != navigation) {
            restoreNavigation();
            navigation = nextNavigation;
            if (navigation != null) {
                com.lenerd46.spotifyplus.features.GlassStyle.restore(navigation);
                navigationOriginal = navigation.getBackground();
                navigation.setBackgroundColor(AnimatedThemePalette.tintedNavigation(ThemeHook.BACKGROUND, ThemeHook.activeAutoThemeStyle(), config().reducedTransparency()));
            }
        }
        if (navigation != null) tintNavigation(navigation);

        java.util.Set<View> desiredHeaders=java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        View home=find("app_bar");
        if(home!=null && com.lenerd46.spotifyplus.features.HeaderLayers.isHomeHeader(home)) desiredHeaders.add(home);
        boolean albumOrPlaylist = find("cwp_header_artwork_background") != null
                || find("artwork_background") != null || find("header_layout") != null;
        if (albumOrPlaylist) {
            for (String name : new String[]{"toolbar", "toolbar_wrapper", "cwp_header_toolbar"}) {
                View header=find(name);
                if(header!=null) desiredHeaders.add(header);
            }
        }
        desiredHeaders.removeIf(header -> com.lenerd46.spotifyplus.features.GlassStyle.wantsGlass(header,true));
        java.util.Iterator<Map.Entry<View,HeaderBackground>> iterator=headers.entrySet().iterator();
        while(iterator.hasNext()) {
            Map.Entry<View,HeaderBackground> entry=iterator.next();
            if(!entry.getKey().isAttachedToWindow() || !desiredHeaders.contains(entry.getKey())) {
                restoreHeader(entry.getKey(),entry.getValue());
                com.lenerd46.spotifyplus.features.HeaderLayers.apply(entry.getKey(),false);
                iterator.remove();
            }
        }
        for(View header:desiredHeaders) {
            if(!headers.containsKey(header)) {
                HeaderBackground saved=new HeaderBackground(this,header);
                headers.put(header,saved);
                header.setBackgroundTintList(null);
                header.setBackground(saved.animated);
            }
            com.lenerd46.spotifyplus.features.HeaderLayers.apply(header,true);
        }
        Map<View, FrostedSurfaceDrawable.Surface> desired = new IdentityHashMap<>();
        discoverSurfaces(contentRoot, desired, false);

        desired.entrySet().removeIf(entry -> com.lenerd46.spotifyplus.features.GlassStyle.wantsGlass(entry.getKey(),true)
                || (entry.getValue() == FrostedSurfaceDrawable.Surface.TRACK
                && hasListSurfaceAncestor(entry.getKey(), desired)));
        java.util.Iterator<Map.Entry<View, SurfaceBackground>> surfaceIterator = surfaces.entrySet().iterator();
        while (surfaceIterator.hasNext()) {
            Map.Entry<View, SurfaceBackground> entry = surfaceIterator.next();
            if (!entry.getKey().isAttachedToWindow() || desired.get(entry.getKey()) != entry.getValue().animated.surface()) {
                entry.getValue().restore(entry.getKey());
                surfaceIterator.remove();
            }
        }
        for (Map.Entry<View, FrostedSurfaceDrawable.Surface> entry : desired.entrySet()) {
            if (!surfaces.containsKey(entry.getKey())) {
                surfaces.put(entry.getKey(), new SurfaceBackground(entry.getKey(), entry.getValue()));
                surfacesDirty = true;
            }
        }
    }

    public void registerTrackRow(View row) {
        trackRows.put(row, Boolean.TRUE);
    }

    private String resourceName(View target) {
        int id = target.getId();
        if (id == View.NO_ID) return "";
        String name = resourceNames.get(id);
        if (name == null) {
            try { name = target.getResources().getResourceEntryName(id); }
            catch (android.content.res.Resources.NotFoundException ignored) { name = ""; }
            resourceNames.put(id, name);
        }
        return name;
    }

    private void discoverSurfaces(View target, Map<View, FrostedSurfaceDrawable.Surface> desired, boolean inRow) {
        if (target == view || target == player || target == navigation || target.getVisibility() != View.VISIBLE
                || com.lenerd46.spotifyplus.features.GlassStyle.wantsGlass(target,true)) return;
        String name = resourceName(target);
        String type = target.getClass().getName();
        FrostedSurfaceDrawable.Surface surface = null;
        boolean row = trackRows.containsKey(target) || name.equals("row_root")
                || name.equals("track_row_queue_root") || hasDirectChild(target, "guide_row_start");
        if (row && hasDirectChild(target, "content_column")) {
            View list = recyclerAncestor(target);
            if (list != null) desired.put(list, FrostedSurfaceDrawable.Surface.LIST);
        } else if (row && !inRow) {
            surface = FrostedSurfaceDrawable.Surface.TRACK;
        } else if (name.equals("filter_chips_container") && find("app_bar")==null) {

            surface = FrostedSurfaceDrawable.Surface.STRIP;
        } else if (name.equals("button_play_and_pause")
                || (name.equals("header_play_button") && type.contains("ComposeView"))
                || type.equals("com.spotify.encoreconsumermobile.elements.chipbutton.ChipButtonView")
                || (!inRow && (type.equals("com.spotify.encoreconsumermobile.elements.smartshufflebutton.SmartShuffleButtonView")
                    || type.equals("com.spotify.encoreconsumermobile.elements.downloadbutton.DownloadButtonView")
                    || type.equals("com.spotify.encoreconsumermobile.elements.roundsharebutton.RoundShareButtonView"))
                    && hasActionRowAncestor(target))) {
            surface = FrostedSurfaceDrawable.Surface.CONTROL;
        }
        if (surface != null) desired.put(target, surface);

        if (surface != null && surface != FrostedSurfaceDrawable.Surface.TRACK) return;
        if (target instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) target;
            for (int i = 0; i < group.getChildCount(); i++) discoverSurfaces(group.getChildAt(i), desired, inRow || row);
        }
    }

    private boolean hasDirectChild(View target, String name) {
        if (!(target instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) target;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (resourceName(group.getChildAt(i)).equals(name)) return true;
        }
        return false;
    }

    private boolean hasActionRowAncestor(View target) {
        for (android.view.ViewParent parent = target.getParent(); parent instanceof View; parent = parent.getParent()) {
            if (resourceName((View) parent).equals("action_row")) return true;
        }
        return false;
    }

    private static View recyclerAncestor(View target) {
        for (android.view.ViewParent parent = target.getParent(); parent instanceof View; parent = parent.getParent()) {
            for (Class<?> type = parent.getClass(); type != null; type = type.getSuperclass()) {
                if (type.getName().equals("androidx.recyclerview.widget.RecyclerView")) return (View) parent;
            }
        }
        return null;
    }

    private static boolean hasListSurfaceAncestor(View target, Map<View, FrostedSurfaceDrawable.Surface> desired) {
        for (android.view.ViewParent parent = target.getParent(); parent instanceof View; parent = parent.getParent()) {
            if (desired.get(parent) == FrostedSurfaceDrawable.Surface.LIST) return true;
        }
        return false;
    }

    private static void replaceBackground(View target, Drawable drawable, ColorStateList tint) {
        int left = target.getPaddingLeft(), top = target.getPaddingTop();
        int right = target.getPaddingRight(), bottom = target.getPaddingBottom();
        target.setBackground(drawable);
        if (target.getBackgroundTintList() != tint) target.setBackgroundTintList(tint);
        target.setPadding(left, top, right, bottom);
    }

    private void restoreHeader(View target, HeaderBackground background) {
        if(target.getBackground()==background.animated) {
            target.setBackground(background.original);
            target.setBackgroundTintList(background.tint);
        }
        background.scrims(target, true);
        background.animated.release();
    }

    private void tintNavigation(View node) {
        if (node instanceof TextView) {
            TextView text = (TextView) node;
            if (!navigationText.containsKey(text)) navigationText.put(text, text.getTextColors());
            if (text.getTextColors() != navigationColors) text.setTextColor(navigationColors);
        }
        if (node instanceof ImageView && !(((ImageView) node).getDrawable() instanceof BitmapDrawable)) {
            ImageView icon = (ImageView) node;
            if (!navigationIcons.containsKey(icon)) navigationIcons.put(icon, icon.getImageTintList());
            if (icon.getImageTintList() != navigationColors) icon.setImageTintList(navigationColors);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) tintNavigation(group.getChildAt(i));
        }
    }

    private void restorePlayer() {
        if (player != null && player.getBackground()==glass) {
            player.setBackground(playerOriginal);
            player.setBackgroundTintList(playerTint);
        }
        if (glass != null) glass.release();
        glass = null;
        player = null;
        playerOriginal = null;
        playerTint = null;
    }

    private void restoreNavigation() {
        if (navigation != null) navigation.setBackground(navigationOriginal);
        for (Map.Entry<TextView, ColorStateList> entry : navigationText.entrySet()) entry.getKey().setTextColor(entry.getValue());
        for (Map.Entry<ImageView, ColorStateList> entry : navigationIcons.entrySet()) entry.getKey().setImageTintList(entry.getValue());
        navigationText.clear();
        navigationIcons.clear();
        navigation = null;
        navigationOriginal = null;
    }

    public void updateImage(Bitmap image) {
        if (artwork == null) {
            artwork = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
            artworkCanvas = new Canvas(artwork);
        }
        artworkCanvas.drawBitmap(image, null, artworkBounds, artworkPaint);
        dimmingDirty = true;
        surfacesDirty = true;
        frostedBackdrop.markDirty();
        if (view != null) view.updateImage(artwork);
    }

    public void hide(Activity owner) {
        if (activity == owner) hide();
    }

    public void hide() {
        if (contentRoot != null) {
            contentRoot.removeCallbacks(scheduledChromeUpdate);
            if (contentRoot.getViewTreeObserver().isAlive()) {
                contentRoot.getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
                contentRoot.getViewTreeObserver().removeOnPreDrawListener(drawListener);
                contentRoot.getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
                contentRoot.getViewTreeObserver().removeOnWindowFocusChangeListener(focusListener);
            }
        }
        chromeUpdateScheduled = false;
        lastChromeUpdateAt = 0;
        lastLayoutSignature = Long.MIN_VALUE;
        forceChromeUpdate = true;
        dimmingDirty = true;
        surfacesDirty = true;
        restorePlayer();
        restoreNavigation();
        for (Map.Entry<View, HeaderBackground> entry : headers.entrySet()) restoreHeader(entry.getKey(), entry.getValue());
        for(View header:headers.keySet())com.lenerd46.spotifyplus.features.HeaderLayers.apply(header,false);
        headers.clear();
        for (Map.Entry<View, SurfaceBackground> entry : surfaces.entrySet()) entry.getValue().restore(entry.getKey());
        surfaces.clear();
        resourceNames.clear();
        frostedBackdrop.release();
        surfacesInvalidatedAt = 0;
        if (brightnessSample != null) brightnessSample.recycle();
        brightnessSample = null;
        brightnessCanvas = null;
        brightnessSampleTime = 0;
        contentRoot = null;
        if (view != null && view.getParent() instanceof ViewGroup) {

            ((ViewGroup) view.getParent()).removeView(view);
        }
        view = null;
        activity = null;
    }
}
