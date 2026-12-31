package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.theme.PlayerGlassTint;
import com.lenerd46.spotifyplus.theme.BackdropBlur;
import java.lang.ref.WeakReference;
import java.util.*;

/** Optional native glass surfaces, inspired by LeNerd46/liquid-glass-spotify-plus. */
public final class GlassStyle {
    private static final Map<Activity, Observer> observers = new WeakHashMap<>();
    private static final LinkedHashMap<Surface, Boolean> cached = new LinkedHashMap<>(16, .75f, true);
    private static final Map<View, Surface> players = new WeakHashMap<>();
    private static boolean frameCaptureUsed;
    private static volatile long backdropEpoch = 1L;
    private static final Map<View,Saved> changed=new WeakHashMap<>();
    static final class ResourceScopeCache<R> {
        private final Map<R, Map<Integer, String>> scopes = Collections.synchronizedMap(new WeakHashMap<>());

        String resolve(R scope, int id, java.util.function.BiFunction<R, Integer, String> loader) {
            if (scope == null || id == View.NO_ID) return "";
            Map<Integer, String> entries = scopes.get(scope);
            if (entries == null) {
                synchronized (scopes) {
                    entries = scopes.get(scope);
                    if (entries == null) {
                        entries = new java.util.concurrent.ConcurrentHashMap<>();
                        scopes.put(scope, entries);
                    }
                }
            }
            String cached = entries.get(id);
            if (cached != null) return cached;
            String resolved;
            try {
                resolved = loader.apply(scope, id);
            } catch (RuntimeException ignored) {
                resolved = "";
            }
            if (resolved == null) resolved = "";
            entries.put(id, resolved);
            return resolved;
        }
    }
    private static final ResourceScopeCache<android.content.res.Resources> resourceNameCache = new ResourceScopeCache<>();
    private static final java.util.concurrent.atomic.AtomicBoolean themeListenerRegistered = new java.util.concurrent.atomic.AtomicBoolean();
    private static final class Saved {
        final int marginLeft,marginRight,marginBottom;int appliedLeft,appliedRight,appliedBottom;boolean marginsAdjusted;android.content.res.ColorStateList tint;
        final Drawable original;Surface decoration; final int left,top,right,bottom;
        Saved(View view){tint=view.getBackgroundTintList();ViewGroup.LayoutParams layout=view.getLayoutParams();marginBottom=layout instanceof ViewGroup.MarginLayoutParams m?m.bottomMargin:0;marginLeft=layout instanceof ViewGroup.MarginLayoutParams m?m.leftMargin:0;marginRight=layout instanceof ViewGroup.MarginLayoutParams m?m.rightMargin:0;Drawable bg=view.getBackground();original=bg;left=view.getPaddingLeft();top=view.getPaddingTop();right=view.getPaddingRight();bottom=view.getPaddingBottom();}

    }
    private GlassStyle(){}
    public static boolean hasAppliedViews() { return !changed.isEmpty(); }
    public static boolean hasTrackedViews() {
        return !changed.isEmpty() || !players.isEmpty() || GlassChip.hasAppliedViews() || HeaderLayers.hasAppliedViews();
    }
    public static boolean shouldHandleViewEvents() {
        return AppearanceController.getActiveConfig().glassEnabled()
                || com.lenerd46.spotifyplus.hooks.ThemeHook.usesAnimatedBackground()
                || hasTrackedViews();
    }
    public static void bumpBackdropEpoch() { backdropEpoch++; }
    public static void initialize(Context context){
        AppearanceController.initialize(context);
        if (themeListenerRegistered.compareAndSet(false, true)) {
            com.lenerd46.spotifyplus.hooks.ThemeHook.addPaletteListener(GlassStyle::refreshForTheme);
        }
    }
    public static boolean wantsGlass(View view, boolean shared) {
        return AppearanceController.getActiveConfig().wantsGlass(category(view), shared);
    }

    static String resourceName(View view) {
        if (view == null) return "";
        int id = view.getId();
        if (id == View.NO_ID) return "";
        return resourceNameCache.resolve(view.getResources(), id, android.content.res.Resources::getResourceEntryName);
    }

    private static String category(View view) {
        String explicit = GlassTargets.taggedCategory(view.getTag());
        if (explicit != null) return explicit;
        return GlassTargets.category(view.getClass().getName(), resourceName(view), view.isClickable());
    }

    private static String category(View view, String resource) {
        String explicit = GlassTargets.taggedCategory(view.getTag());
        if (explicit != null) return explicit;
        return GlassTargets.category(view.getClass().getName(), resource, view.isClickable());
    }

    private static int dockInsetDp(View view, Saved saved, AppearanceProfiles.ResolvedAppearanceConfig config) {
        float density = Math.max(1f, view.getResources().getDisplayMetrics().density);
        int availableWidthPx = view.getResources().getDisplayMetrics().widthPixels;
        if (view.getParent() instanceof View parent && parent.getWidth() > 0) {
            availableWidthPx = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        }
        availableWidthPx -= Math.max(0, saved.marginLeft) + Math.max(0, saved.marginRight);
        int availableWidthDp = Math.max(1, (int) (availableWidthPx / density));
        int tabCount = 0;
        if (view instanceof ViewGroup vg) {
            ViewGroup container = vg;
            if (vg.getChildCount() == 1 && vg.getChildAt(0) instanceof ViewGroup inner) {
                container = inner;
            }
            for (int i = 0; i < container.getChildCount(); i++) {
                if (container.getChildAt(i).getVisibility() != View.GONE) tabCount++;
            }
        }
        if (tabCount < 2) tabCount = 5;
        float fontScale = view.getResources().getConfiguration().fontScale;
        return GlassGeometry.dockHorizontalInsetDp(availableWidthDp, tabCount, fontScale, config.classic());
    }

    public static void apply(View view){
        AppearanceProfiles.ResolvedAppearanceConfig config = AppearanceController.getActiveConfig();
        boolean animatedBg=com.lenerd46.spotifyplus.hooks.ThemeHook.usesAnimatedBackground();
        if(!config.glassEnabled()&&!animatedBg&&!hasTrackedViews())return;
        String resource = resourceName(view);
        if (GlassTargets.taggedChip(view.getTag()) || GlassTargets.filterChip(view.getClass().getName(),resource)) {
            GlassChip.apply(view,config);
            return;
        }
        String category = category(view, resource);
        boolean animatedOwns = animatedBg && com.lenerd46.spotifyplus.hooks.ThemeHook.ownsAnimatedSurface(view);
        boolean enabled=config.wantsGlass(category, false) && !animatedOwns;
        if ("headers".equals(category) && view instanceof ViewGroup) HeaderLayers.apply(view,enabled||animatedOwns);
        Saved old=changed.get(view);
        if (!enabled) {
            if (old != null || (!players.isEmpty() && players.containsKey(view))) restore(view);
            return;
        }
        if(old==null || !(view.getBackground() instanceof Surface)) {
            if (old!=null) restore(view);
            old=new Saved(view);changed.put(view,old);
        }
        if (GlassTargets.navigation(resource) && view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams m) {
            int sideInset = FeatureSheets.dp(view.getContext(), dockInsetDp(view, old, config));
            int leftMargin=old.marginLeft+sideInset;
            int rightMargin=old.marginRight+sideInset;
            android.view.WindowInsets insets=view.getRootWindowInsets();
            int systemBottom=insets==null?0:android.os.Build.VERSION.SDK_INT>=30?insets.getInsets(WindowInsets.Type.navigationBars()).bottom:insets.getSystemWindowInsetBottom();
            int bottom=old.marginBottom+systemBottom+FeatureSheets.dp(view.getContext(),8);
            old.marginsAdjusted=true;old.appliedLeft=leftMargin;old.appliedRight=rightMargin;old.appliedBottom=bottom;
            if(m.bottomMargin!=bottom || m.leftMargin!=leftMargin || m.rightMargin!=rightMargin){
                m.leftMargin=leftMargin;m.rightMargin=rightMargin;m.bottomMargin=bottom;view.setLayoutParams(m);}
        }
        view.setBackgroundTintList(null);
        int paletteGen = com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration();
        if(view.getBackground() instanceof Surface surface && surface.config.equals(config)) {
            surface.updateTheme(paletteGen);
            return;
        }
        float radius=FeatureSheets.dp(view.getContext(),category.equals("headers") || category.equals("cards") ? 20 : 40);
        boolean cardSurface = "cards".equals(category);
        boolean playerSurface = "player".equals(category);
        int left=view.getPaddingLeft(),top=view.getPaddingTop(),right=view.getPaddingRight(),bottom=view.getPaddingBottom();
        if (old.decoration!=null) old.decoration.release();
        else if (view.getBackground() instanceof Surface previous) previous.release();
        old.decoration=new Surface(view,radius,config,cardSurface,playerSurface);
        if (old.decoration.playerSurface) players.put(view,old.decoration);
        else players.remove(view);
        view.setBackground(old.decoration);
        view.setPadding(left,top,right,bottom);
    }
    public static void refreshSavedPalette(View view,com.lenerd46.spotifyplus.theme.NativePaletteRefresh refresh,
                                          com.lenerd46.spotifyplus.theme.PaletteColors old,com.lenerd46.spotifyplus.theme.PaletteColors next) {
        if (!changed.isEmpty()) {
            Saved saved=changed.get(view);
            if (saved!=null) {
                refresh.drawable(saved.original,old,next,false);
                saved.tint=refresh.colors(saved.tint,old,next,false);
            }
        }
        HeaderLayers.refreshSavedPalette(view,refresh,old,next);
    }

    private static boolean isSharedInUse(SharedGlassBackdrop candidate) {
        for (Surface other : players.values()) {
            if (other != null && other.shared == candidate) return true;
        }
        return false;
    }

    /** Release a glass-owned background before another renderer takes ownership. */
    public static void restore(View view) {
        if (view == null) return;
        if (GlassChip.hasAppliedViews()) GlassChip.restore(view);
        if (!players.isEmpty()) {
            Surface player = players.remove(view);
            if (player != null) {
                SharedGlassBackdrop shared = player.shared;
                player.shared = null;
                player.releaseLens();
                if (shared != null && !isSharedInUse(shared)) {
                    shared.clear();
                }
            }
        }
        if (changed.isEmpty()) return;
        Saved old = changed.remove(view);
        if (old == null) return;
        if(old.decoration!=null) old.decoration.release();
        if (view.getBackground() instanceof Surface surface) {
            if(surface!=old.decoration) surface.release();
            view.setBackground(old.original);
            view.setBackgroundTintList(old.tint);
            view.setPadding(old.left,old.top,old.right,old.bottom);
        }
        if (old.marginsAdjusted && view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins) {
            boolean modified=false;
            if(margins.leftMargin==old.appliedLeft) { margins.leftMargin=old.marginLeft;modified=true; }
            if(margins.rightMargin==old.appliedRight) { margins.rightMargin=old.marginRight;modified=true; }
            if(margins.bottomMargin==old.appliedBottom) { margins.bottomMargin=old.marginBottom;modified=true; }
            if(modified) view.setLayoutParams(margins);
        }
    }
    static boolean isPlayerSurface(View view) {
        return view.getBackground() instanceof Surface surface && surface.playerSurface;
    }

    private static final class Observer implements Runnable, ViewTreeObserver.OnWindowFocusChangeListener,
            ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnPreDrawListener {
        private SharedGlassBackdrop shared;
        private final ArrayList<View> targets=new ArrayList<>();
        private final BackdropRefreshClock refreshClock=new BackdropRefreshClock();
        private boolean gpuFailed, wakeScheduled;
        private final int[] cropLocation=new int[2];
        private final Runnable wake=()-> {
            wakeScheduled=false;
            if (this.running) {
                refreshClock.markSelfInvalidated();
                requestFrame();
            }
        };
        private final Runnable scrollTrailing = this::runScrollTrailing;
        private void runScrollTrailing() {
            long now = android.os.SystemClock.uptimeMillis();
            refreshClock.onTrailingFired(now);
            if (!running || !root.hasWindowFocus() || !AppearanceController.getActiveConfig().captureEnabled()) return;
            if (isWindowFullyCovered(root)) return;
            gpuGeneration++;
            bumpBackdropEpoch();
            refreshClock.markSelfInvalidated();
            invalidateCapturedSurfaces();
        }
        private void requestFrame() { root.invalidate(); }

        private void releaseShared() {
            root.removeCallbacks(wake);
            wakeScheduled=false;
            if (shared==null) return;
            shared.clear();
            for (Surface player : players.values()) {
                if (player.shared==shared) {
                    player.shared=null;
                    player.releaseLens();
                    refreshClock.markSelfInvalidated();
                    player.invalidateSelf();
                }
            }
            shared=null;
        }

        @Override public boolean onPreDraw() {
            if (!running) return true;
            AppearanceProfiles.ResolvedAppearanceConfig config=AppearanceController.getActiveConfig();
            if (!config.wantsGlass("player",false) || !root.hasWindowFocus() || players.isEmpty()) {
                if (shared!=null) releaseShared();
                return true;
            }
            boolean anyControlInvalidated=false;
            try {
                for (View view : players.keySet()) {
                    Surface player = players.get(view);
                    if (view.getRootView()!=root || player==null || view.getBackground()!=player
                            || !view.isShown() || view.getWidth()<=0 || view.getHeight()<=0
                            || WindowOverlayCoverage.isTargetCovered(root, view)) continue;
                    if (player.controlInvalidated) {
                        player.controlInvalidated=false;
                        anyControlInvalidated=true;
                    }
                    if (player.controls!=null) {
                        try {
                            player.controls.update(view);
                        } catch (RuntimeException failure) {
                            player.controls.reset();
                            player.controls=null;
                            refreshClock.markSelfInvalidated();
                            player.invalidateSelf();
                            android.util.Log.w("SpotifyPlusAppearance","Control feedback unavailable",failure);
                        }
                    }
                    targets.add(view);
                }
                if (targets.isEmpty() || config.classic() || gpuFailed || android.os.Build.VERSION.SDK_INT<31
                        || !config.captureEnabled() || !root.isHardwareAccelerated()) {
                    if (shared!=null) releaseShared();
                    return true;
                }
                boolean externalFrame=refreshClock.consumeExternalPreDraw() && !anyControlInvalidated;
                if (shared!=null && externalFrame) gpuGeneration++;
                if (shared==null) shared=new SharedGlassBackdrop();
                long now=android.os.SystemClock.uptimeMillis();
                boolean updated=shared.prepare(targets,config,backdropEpoch+gpuGeneration,now);
                long delay=shared.remaining(now,config.captureIntervalMs());
                if (delay>0 && !wakeScheduled) wakeScheduled=root.postDelayed(wake,delay);
                if (delay==0 && wakeScheduled) {
                    root.removeCallbacks(wake);
                    wakeScheduled=false;
                }
                SharedGlassBackdrop active=shared.available() ? shared : null;
                for (int i=0;i<targets.size();i++) {
                    Surface player=players.get(targets.get(i));
                    if (player==null) continue;
                    if (active!=null && player.shared==null) player.releaseBackdrop();
                    // A child can translate inside a stationary outer container.
                    // Refresh its crop even when the union of the controls is unchanged.
                    boolean needsInvalidate=updated || player.shared!=active;
                    if (active!=null) {
                        targets.get(i).getLocationInWindow(cropLocation);
                        if (player.cropX!=cropLocation[0] || player.cropY!=cropLocation[1]) {
                            player.cropX=cropLocation[0];
                            player.cropY=cropLocation[1];
                            needsInvalidate=true;
                        }
                    }
                    if (active==null) player.releaseLens();
                    player.shared=active;
                    if (needsInvalidate) {
                        refreshClock.markSelfInvalidated();
                        player.invalidateSelf();
                    }
                }
            } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                gpuFailed=true;
                releaseShared();
                android.util.Log.w("SpotifyPlusAppearance","GPU backdrop unavailable",failure);
            } finally {
                targets.clear();
            }
            return true;
        }

        final View root;
        boolean running;
        boolean scheduled;
        long lastLayoutSignature = Long.MIN_VALUE;
        long lastVisitAt;
        long gpuGeneration;
        Observer(View root) { this.root = root; }
        void start() {
            if (!AppearanceController.getActiveConfig().glassEnabled() || !root.hasWindowFocus()) return;
            if (!running) {
                running = true;
                ViewTreeObserver observer = root.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.addOnGlobalLayoutListener(this);
                    observer.addOnScrollChangedListener(this);
                    observer.addOnPreDrawListener(this);
                }
            }
            scheduleVisit(true);
        }
        void scheduleVisit(boolean force) {
            if (!running || scheduled) return;
            if (force) lastLayoutSignature = Long.MIN_VALUE;
            long now = android.os.SystemClock.uptimeMillis();
            long minInterval = Math.max(120L, AppearanceController.getActiveConfig().observerIntervalMs());
            long delay = Math.max(0L, minInterval - (now - lastVisitAt));
            scheduled = true;
            if (delay == 0L) root.post(this);
            else root.postDelayed(this, delay);
        }
        @Override public void onGlobalLayout() {
            if (!running || !root.hasWindowFocus()) return;
            gpuGeneration++;
            long sig = computeSignature(root);
            if (sig == lastLayoutSignature) return;
            lastLayoutSignature = sig;
            bumpBackdropEpoch();
            scheduleVisit(false);
        }
        @Override public void onScrollChanged() {
            if (!running || !root.hasWindowFocus() || !AppearanceController.getActiveConfig().captureEnabled()) return;
            if (isWindowFullyCovered(root)) return;
            long now = android.os.SystemClock.uptimeMillis();
            gpuGeneration++;
            long delay = refreshClock.onScroll(now, AppearanceController.getActiveConfig().captureIntervalMs());
            if (delay == 0L) {
                root.removeCallbacks(scrollTrailing);
                bumpBackdropEpoch();
                refreshClock.markSelfInvalidated();
                invalidateCapturedSurfaces();
            } else if (delay > 0L) {
                root.postDelayed(scrollTrailing, delay);
            }
        }
        @Override public void run() {
            scheduled = false;
            AppearanceDiagnostics.Work.OBSERVER.record();
            if (!running) return;
            if (!root.isAttachedToWindow() || !root.hasWindowFocus()
                    || !AppearanceController.getActiveConfig().glassEnabled()) {
                stop(); return;
            }
            lastVisitAt = android.os.SystemClock.uptimeMillis();
            lastLayoutSignature = computeSignature(root);
            visit(root);
        }
        void stop() {
            running = false;
            scheduled = false;
            root.removeCallbacks(this);
            root.removeCallbacks(scrollTrailing);
            refreshClock.reset();
            for (Surface player : players.values()) {
                View view = player.owner.get();
                if (view!=null && view.getRootView()==root && player.controls!=null) {
                    player.controls.reset();
                    player.invalidateSelf();
                }
            }
            releaseShared();
            ViewTreeObserver observer = root.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(this);
                observer.removeOnScrollChangedListener(this);
                observer.removeOnPreDrawListener(this);
            }
        }
        @Override public void onWindowFocusChanged(boolean focused) {
            if (focused) {
                bumpBackdropEpoch();
                start();
            } else {
                stop();
                releaseBitmaps();
            }
        }
        private static long computeSignature(View node) {
            long hash = 1469598103934665603L;
            hash = (hash ^ node.getWidth()) * 1099511628211L;
            hash = (hash ^ node.getHeight()) * 1099511628211L;
            if (node instanceof ViewGroup group) {
                int count = group.getChildCount();
                hash = (hash ^ count) * 1099511628211L;
                for (int i = 0; i < count; i++) {
                    View child = group.getChildAt(i);
                    hash = (hash ^ child.getId()) * 1099511628211L;
                    hash = (hash ^ child.getVisibility()) * 1099511628211L;
                    hash = (hash ^ child.getWidth()) * 1099511628211L;
                    hash = (hash ^ child.getHeight()) * 1099511628211L;
                }
            }
            return hash;
        }
    }

    public static void observe(Activity activity) {
        if (observers.containsKey(activity)) return;
        Observer observer = new Observer(activity.getWindow().getDecorView());
        observers.put(activity, observer);
        observer.root.getViewTreeObserver().addOnWindowFocusChangeListener(observer);
        observer.start();
    }

    public static void pause(Activity activity) {
        Observer observer = observers.remove(activity);
        if (observer != null) {
            observer.stop();
            if (observer.root.getViewTreeObserver().isAlive())
                observer.root.getViewTreeObserver().removeOnWindowFocusChangeListener(observer);
        }
        releaseBitmaps();
    }

    public static boolean isViewCoveredByOverlay(View view) {
        return view != null && WindowOverlayCoverage.isTargetCovered(view.getRootView(), view);
    }

    private static boolean isWindowFullyCovered(View root) {
        if (root == null || !WindowOverlayCoverage.hasSettledOpaqueOverlay(root)) return false;
        for (Saved saved : changed.values()) {
            if (saved == null || saved.decoration == null || saved.decoration.cardSurface) continue;
            View owner = saved.decoration.owner.get();
            if (owner != null && owner.getRootView() == root && owner.isAttachedToWindow() && owner.isShown()
                    && !WindowOverlayCoverage.isTargetCovered(root, owner)) {
                return false;
            }
        }
        return true;
    }

    private static Observer findObserverForRoot(View root) {
        if (root == null) return null;
        for (Observer observer : observers.values()) {
            if (observer != null && observer.root == root) return observer;
        }
        return null;
    }

    public static void registerOpaqueOverlay(View root, View overlay) {
        if (root == null || overlay == null) return;
        WindowOverlayCoverage.register(root, overlay);
        boolean hasUncoveredPlayer = false;
        for (Saved saved : new ArrayList<>(changed.values())) {
            if (saved == null || saved.decoration == null) continue;
            View owner = saved.decoration.owner.get();
            if (owner == null || owner.getRootView() != root) continue;
            if (WindowOverlayCoverage.isTargetCovered(root, owner)) {
                if (saved.decoration.captureTask != null) {
                    owner.removeCallbacks(saved.decoration.captureTask);
                    saved.decoration.pending = false;
                    saved.decoration.captureTask = null;
                }
                saved.decoration.releaseBackdrop();
            } else if (saved.decoration.playerSurface && owner.isShown()) {
                hasUncoveredPlayer = true;
            }
        }
        Observer observer = findObserverForRoot(root);
        if (observer != null && !hasUncoveredPlayer) {
            observer.root.removeCallbacks(observer.scrollTrailing);
            observer.releaseShared();
        }
    }

    public static void unregisterOpaqueOverlay(View root, View overlay) {
        if (root == null || overlay == null) return;
        if (!WindowOverlayCoverage.unregister(root, overlay)) return;
        com.lenerd46.spotifyplus.hooks.ThemeHook.resumeVisibleFrost(root);
        boolean captureEnabled = AppearanceController.getActiveConfig().captureEnabled();
        Observer observer = findObserverForRoot(root);
        int paletteGen = com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration();
        if (captureEnabled) {
            bumpBackdropEpoch();
            if (observer != null) {
                observer.gpuGeneration++;
                observer.refreshClock.markSelfInvalidated();
            }
        }
        for (Saved saved : new ArrayList<>(changed.values())) {
            if (saved == null || saved.decoration == null) continue;
            View owner = saved.decoration.owner.get();
            if (owner == null || owner.getRootView() != root) continue;
            if (WindowOverlayCoverage.isTargetCovered(root, owner)) continue;
            if (captureEnabled) {
                saved.decoration.releaseBackdrop();
                saved.decoration.captured = 0;
                saved.decoration.capturedEpoch = -1L;
                if (owner.isAttachedToWindow() && owner.isShown()) {
                    saved.decoration.invalidateSelf();
                }
            } else {
                saved.decoration.updateTheme(paletteGen);
                if (owner.isAttachedToWindow() && owner.isShown()) {
                    saved.decoration.invalidateSelf();
                }
            }
        }
        if (captureEnabled && observer != null) {
            observer.requestFrame();
        }
    }

    public static void detach(View view) {
        if (view == null) return;
        if (!changed.isEmpty() || !players.isEmpty() || GlassChip.hasAppliedViews()) restore(view);
        if (view.getBackground() instanceof Surface surface) surface.release();
        if (HeaderLayers.hasAppliedViews()) HeaderLayers.restore(view);
    }

    private static void invalidateCapturedSurfaces() {
        for (Saved saved : new ArrayList<>(changed.values())) {
            if (saved == null || saved.decoration == null || saved.decoration.cardSurface) continue;
            View owner = saved.decoration.owner.get();
            if (owner != null && owner.isAttachedToWindow() && owner.isShown()
                    && !WindowOverlayCoverage.isTargetCovered(owner.getRootView(), owner)) {
                saved.decoration.invalidateSelf();
            }
        }
    }

    public static void releaseBitmaps() {
        for (Observer observer : observers.values()) observer.releaseShared();
        for(Saved saved:new ArrayList<>(changed.values()))
            if(saved.decoration!=null) saved.decoration.releaseBackdrop();
        for (Surface surface : new ArrayList<>(cached.keySet())) surface.releaseBackdrop();
        GlassBackdrop.trimBuffers();
    }

    public static void refreshForTheme() {
        Activity a = References.currentActivity;
        if (a == null || a.isDestroyed()) return;
        bumpBackdropEpoch();
        a.runOnUiThread(() -> {
            GlassChip.refresh();
            int gen = com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration();
            for (Saved saved : new ArrayList<>(changed.values())) {
                if (saved != null && saved.decoration != null) {
                    saved.decoration.updateTheme(gen);
                }
            }
        });
    }

    public static void refresh() {
        Activity a = References.currentActivity;
        if (a == null || a.isDestroyed()) return;
        bumpBackdropEpoch();
        a.runOnUiThread(() -> {
            GlassChip.refresh();
            for (View v : new ArrayList<>(changed.keySet())) if (v != null) {
                if (v.isAttachedToWindow()) apply(v); else restore(v);
            }
            visit(a.getWindow().getDecorView());
            Observer observer = observers.get(a);
            if (observer != null) observer.start();
            if (!AppearanceController.getActiveConfig().captureEnabled()
                    || !AppearanceController.getActiveConfig().glassEnabled()) releaseBitmaps();
        });
    }

    private static void visit(View v) {
        try { apply(v); } catch (Throwable error) { android.util.Log.w("SpotifyPlusAppearance","Glass target refresh failed: "+error.getClass().getSimpleName()); }
        if (v instanceof ViewGroup group) for (int i=0;i<group.getChildCount();i++) visit(group.getChildAt(i));
    }

    public static void show() { AppearanceSettings.show(); }

    private static final class Surface extends Drawable {
        final WeakReference<View> owner; Bitmap backdrop;long captured;long capturedEpoch=-1L;boolean capturing,pending;
        final AppearanceProfiles.ResolvedAppearanceConfig config;
        final boolean cardSurface;
        final boolean playerSurface;
        final BackdropBlur.Profile blurProfile;
        private final boolean classicPlayer;
        private boolean emphasized;
        private int emphasisColor;
        private Runnable captureTask;
        private SharedGlassBackdrop shared;
        private PlayerGlassTint playerTint;
        private GlassControls controls;
        private volatile boolean controlInvalidated;
        private GlassLens lens;
        private boolean lensFailed;
        private int cropX, cropY;
        private int backdropScrim;
        private int backdropBase;
        private int flatScrim;
        private int flatBase;
        private int lastBrightestBackdrop = 0xFF1A2226;
        private int themeGen = Integer.MIN_VALUE;
        private com.lenerd46.spotifyplus.theme.GlassThemeTint.Resolved resolvedTint;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final float radius;int alpha=255;
        final RectF drawRect=new RectF();
        final Path clipPath=new Path();
        int cachedLeft=Integer.MIN_VALUE,cachedTop=Integer.MIN_VALUE,cachedRight=Integer.MIN_VALUE,cachedBottom=Integer.MIN_VALUE;
        private float cachedDensity = -1f, cachedStrokePx = 1f, cachedInsetPx = 0.5f, cachedCornerRadius;
        LinearGradient fillShader,strokeShader,playerGradient;
        Surface(View view,float radius,int intensity) {
            this(view, radius, AppearanceProfiles.resolve(Collections.singletonMap("intensity",intensity),
                    AppearanceProfiles.SystemAccessibilityState.DEFAULT), false, false);
        }
        Surface(View view,float radius,AppearanceProfiles.ResolvedAppearanceConfig config, boolean cardSurface, boolean playerSurface) {
            owner=new WeakReference<>(view); this.radius=radius; this.config=config;
            this.cardSurface = cardSurface;
            this.playerSurface = playerSurface && !config.classic();
            classicPlayer = playerSurface && config.classic();
            String role = category(view);
            blurProfile = config.classic() ? BackdropBlur.Profile.UNIFORM : "headers".equals(role) ? BackdropBlur.Profile.HEADER
                    : "menus".equals(role) ? BackdropBlur.Profile.SHEET : BackdropBlur.Profile.UNIFORM;
            if (this.playerSurface && (view instanceof ViewGroup || view.isClickable())) {
                controls = new GlassControls(GlassTargets.navigation(resourceName(view)),
                        view.getResources().getDisplayMetrics().density,config,() -> {
                            controlInvalidated = true;
                            invalidateSelf();
                        });
            }
            updateTheme(com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration());
        }
        void updateTheme(int generation) {
            if (themeGen == generation && resolvedTint != null) return;
            themeGen = generation;
            boolean themeActive = com.lenerd46.spotifyplus.hooks.ThemeHook.isCustomThemeActive();
            int surf = com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassSurface();
            int hi = com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassHighlight();
            int acc = com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassAccent();
            if (playerSurface) {
                playerTint = PlayerGlassTint.resolve(config, themeActive, surf, hi, acc);
                resolvedTint = playerTint.fallback();
                if (controls!=null) controls.palette(themeActive ? acc : 0xffc9d6e6, resolvedTint.sheenContrastOverlay());
                flatBase = resolvedTint.baseColor();
                flatScrim = resolvedTint.scrimAlpha();
            } else if (cardSurface) {
                resolvedTint = com.lenerd46.spotifyplus.theme.GlassThemeTint.resolveCard(config, themeActive, surf, hi, acc);
                flatBase = resolvedTint.baseColor();
                flatScrim = resolvedTint.scrimAlpha();
                emphasisColor = CapsuleStyle.fill(themeActive ? acc : 0xffc9d6e6,
                        resolvedTint.sheenContrastOverlay(),config.highContrast());
                backdropBase = flatBase;
                backdropScrim = flatScrim;
            } else {
                com.lenerd46.spotifyplus.theme.GlassThemeTint.Resolved flat =
                        com.lenerd46.spotifyplus.theme.GlassThemeTint.resolve(config, themeActive, surf, hi, acc, classicPlayer ? 0xFFFFFFFF : 0xFF202020);
                flatBase = flat.baseColor();
                flatScrim = flat.scrimAlpha();
                resolvedTint = com.lenerd46.spotifyplus.theme.GlassThemeTint.resolve(config, themeActive, surf, hi, acc, lastBrightestBackdrop);
                backdropBase = resolvedTint.baseColor();
                backdropScrim = resolvedTint.scrimAlpha();
            }
            fillShader = null;
            strokeShader = null;
            playerGradient = null;
            invalidateSelf();
        }
        void releaseLens() {
            if (lens != null) {
                lens.release();
                lens = null;
            }
        }
        void release() {
            if (controls!=null) controls.reset();
            releaseBackdrop();
        }
        void releaseBackdrop() {
            View view = owner.get();
            if (view != null && captureTask != null) view.removeCallbacks(captureTask);
            releaseLens();
            pending = false; captureTask = null;
            if (backdrop != null) {
                Bitmap retired=backdrop;
                backdrop=null;
                // A visible view's recorded display list may still retain the prior
                // frame. Let that list retire the pixels after invalidation.
                if(view==null || !view.isAttachedToWindow() || !view.hasWindowFocus()) retired.recycle();
                invalidateSelf();
            }
            cached.remove(this);
            captured=0;
            capturedEpoch=-1L;
        }
        private boolean drawShared(Canvas canvas, View view, Rect bounds) {
            if (android.os.Build.VERSION.SDK_INT >= 33 && !lensFailed && playerSurface
                    && config.lensEnabled(android.os.Build.VERSION.SDK_INT)
                    && bounds.left == 0 && bounds.top == 0
                    && bounds.right == view.getWidth() && bounds.bottom == view.getHeight()) {
                try {
                    if (lens == null) lens = new GlassLens(config.lensIntensity());
                    if (lens.draw(canvas, shared, view, cachedCornerRadius, cachedInsetPx)) return true;
                } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                    // A shader failure must not disable the shared Android 12 blur.
                    lensFailed = true;
                    releaseLens();
                    android.util.Log.w("SpotifyPlusAppearance", "Glass lens unavailable", failure);
                }
            }
            return shared.draw(canvas, view);
        }

        @Override public boolean isStateful() { return cardSurface && !config.classic(); }

        @Override protected boolean onStateChange(int[] states) {
            if (!isStateful()) return false;
            boolean active = false;
            for (int state : states) {
                if (state==android.R.attr.state_pressed || state==android.R.attr.state_focused
                        || state==android.R.attr.state_selected || state==android.R.attr.state_checked
                        || state==android.R.attr.state_activated) active = true;
            }
            if (active==emphasized) return false;
            emphasized=active;
            invalidateSelf();
            return true;
        }

        // Nested toolbars and sheet content share their outer container's glass.
        private boolean covered(View view) {
            if (blurProfile==BackdropBlur.Profile.UNIFORM || view==null) return false;
            for (ViewParent p=view.getParent(); p instanceof View parent; p=parent.getParent()) {
                if (parent.getBackground() instanceof Surface outer && outer.blurProfile==blurProfile) return true;
            }
            return false;
        }

        public void draw(Canvas c){
            View v=owner.get();
            if (covered(v)) return;
            boolean occluded = v != null && WindowOverlayCoverage.isTargetCovered(v.getRootView(), v);
            long epoch=backdropEpoch;
            boolean stale = backdrop == null || backdrop.isRecycled() || capturedEpoch != epoch;
            boolean useShared=!occluded && shared!=null && v!=null && alpha==255 && c.isHardwareAccelerated()
                    && config.captureEnabled() && AppearanceController.getActiveConfig().captureEnabled()
                    && !GlassBackdrop.isCapturing() && shared.available();
            if (!occluded && !useShared && !cardSurface && stale && !getBounds().isEmpty() && v != null && config.captureEnabled() && AppearanceController.getActiveConfig().captureEnabled()
                    && v.getRootView()!=v
                    && v.isAttachedToWindow() && v.hasWindowFocus() && v.isShown() && !pending && !capturing
                    && !GlassBackdrop.isCapturing() && android.os.SystemClock.uptimeMillis()-captured >= config.captureIntervalMs()) {
                pending=true;
                long generation=AppearanceController.generation();
                captureTask=()-> {
                    AppearanceDiagnostics.Work.CAPTURE_CALLBACK.record();
                    pending=false; captureTask=null;
                    if (generation != AppearanceController.generation() || !AppearanceController.getActiveConfig().captureEnabled()) return;
                    if (WindowOverlayCoverage.isTargetCovered(v.getRootView(), v)) return;
                    if (shared!=null && shared.available() && alpha==255 && v.isHardwareAccelerated()) return;
                    if (frameCaptureUsed) { invalidateSelf(); return; }
                    frameCaptureUsed=true;
                    Choreographer.getInstance().postFrameCallback(time -> frameCaptureUsed=false);
                    captured=android.os.SystemClock.uptimeMillis();
                    capture(v);
                };
                v.postOnAnimation(captureTask);
            }
            Rect b=getBounds();
            float density = v != null ? v.getResources().getDisplayMetrics().density : (cachedDensity > 0f ? cachedDensity : 1f);
            if(b.left!=cachedLeft||b.top!=cachedTop||b.right!=cachedRight||b.bottom!=cachedBottom||density!=cachedDensity||fillShader==null||strokeShader==null){
                if (cachedLeft != Integer.MIN_VALUE && (cachedRight-cachedLeft != b.width() || cachedBottom-cachedTop != b.height())) releaseBackdrop();
                cachedLeft=b.left;cachedTop=b.top;cachedRight=b.right;cachedBottom=b.bottom;
                cachedDensity=density;
                cachedStrokePx=GlassGeometry.strokeWidthPx(density,cardSurface,playerSurface,config.highContrast());
                cachedInsetPx=GlassGeometry.insetPx(cachedStrokePx);
                cachedCornerRadius=GlassGeometry.clampedCornerRadius(radius,b.width(),b.height(),cachedInsetPx);
                drawRect.set(b.left+cachedInsetPx,b.top+cachedInsetPx,b.right-cachedInsetPx,b.bottom-cachedInsetPx);
                clipPath.reset();
                if (cachedCornerRadius > 0f) clipPath.addRoundRect(drawRect,cachedCornerRadius,cachedCornerRadius,Path.Direction.CW);
                com.lenerd46.spotifyplus.theme.GlassThemeTint.Resolved currentTint = resolvedTint;
                if (currentTint == null) {
                    updateTheme(com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration());
                    currentTint = resolvedTint;
                }
                playerGradient=PlayerGlass.gradient(playerTint,drawRect.left,drawRect.right);
                fillShader=new LinearGradient(drawRect.left,drawRect.top,drawRect.right,drawRect.bottom,currentTint.sheenColors(),null,Shader.TileMode.CLAMP);
                strokeShader=new LinearGradient(drawRect.left,drawRect.top,drawRect.right,drawRect.bottom,currentTint.strokeColors(),null,Shader.TileMode.CLAMP);
            }
            paint.setStyle(Paint.Style.FILL);paint.setShader(null);
            int save=c.save();
            if (cachedCornerRadius > 0f) c.clipPath(clipPath);
            else c.clipRect(drawRect);
            boolean gpu=false;
            if (useShared) {
                try {
                    gpu=drawShared(c,v,b);
                } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                    shared.disable();
                    v.postInvalidateOnAnimation();
                    android.util.Log.w("SpotifyPlusAppearance","GPU crop unavailable",failure);
                }
            }
            boolean bitmap = !occluded && !gpu && !cardSurface && backdrop!=null && !backdrop.isRecycled()
                    && !GlassBackdrop.isCapturing() && config.captureEnabled()
                    && AppearanceController.getActiveConfig().captureEnabled();
            if (bitmap) {
                cached.get(this);
                paint.setAlpha(alpha);
                paint.setFilterBitmap(true);
                c.drawBitmap(backdrop,null,drawRect,paint);
            }
            if (playerSurface && (gpu || bitmap)) {
                PlayerGlass.draw(c,playerTint,alpha,paint,playerGradient);
            } else if (playerSurface && !config.captureEnabled() && playerTint != null) {
                PlayerGlass.drawFlat(c,playerTint,alpha,config.reducedTransparency(),paint,playerGradient);
            } else {
                paint.setColor(bitmap ? backdropBase : flatBase);
                int scrim = bitmap ? backdropScrim : flatScrim;
                if (classicPlayer && bitmap) scrim = config.playerScrim(scrim);
                paint.setAlpha(config.reducedTransparency()?255:alpha*scrim/255);
                c.drawRoundRect(drawRect,cachedCornerRadius,cachedCornerRadius,paint);
            }
            if (emphasized) {
                paint.setColor(emphasisColor);
                paint.setAlpha(alpha*2/3);
                c.drawRoundRect(drawRect,cachedCornerRadius,cachedCornerRadius,paint);
            }
            if (controls!=null && !GlassBackdrop.isCapturing()) controls.draw(c,alpha);
            c.restoreToCount(save);
            paint.setAlpha(alpha);paint.setShader(fillShader);c.drawRoundRect(drawRect,cachedCornerRadius,cachedCornerRadius,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(cachedStrokePx);paint.setShader(strokeShader);c.drawRoundRect(drawRect,cachedCornerRadius,cachedCornerRadius,paint);paint.setShader(null);
        }
        private void capture(View view){
            if(covered(view)||WindowOverlayCoverage.isTargetCovered(view.getRootView(),view)||capturing||GlassBackdrop.isCapturing()||view==view.getRootView()||!AppearanceController.getActiveConfig().captureEnabled()||!view.isAttachedToWindow()||!view.hasWindowFocus()||!view.isShown()||view.getBackground()!=this||view.getWidth()==0||view.getHeight()==0)return;
            capturing=true;
            try{
                Bitmap image=GlassBackdrop.capture(view, config, backdrop, blurProfile);
                if (image == null) {
                    AppearanceController.disableCapture();
                    releaseBackdrop();
                    invalidateSelf();
                    return;
                }
                // The previous visible frame may still be referenced by RenderThread.
                backdrop=image;
                capturedEpoch=backdropEpoch;
                if (!playerSurface) updateSampledTint(image);
                cached.put(this, true);
                while (cached.size() > config.maxSurfaces()) {
                    Surface evicted=cached.keySet().iterator().next();
                    long lastCapture=evicted.captured;
                    evicted.releaseBackdrop();
                    evicted.captured=lastCapture;
                }
            } catch (RuntimeException | OutOfMemoryError error) {
                AppearanceController.disableCapture();
            } finally{capturing=false;}
            invalidateSelf();
        }
        private void updateSampledTint(Bitmap image) {
            // Bound the luminance of a bright captured background before overlaying white controls.
            int brightest=GlassBackdrop.brightestBackdrop(image);
            lastBrightestBackdrop = brightest;
            boolean themeActive = com.lenerd46.spotifyplus.hooks.ThemeHook.isCustomThemeActive();
            if (themeActive) {
                resolvedTint = com.lenerd46.spotifyplus.theme.GlassThemeTint.resolve(
                        config, true,
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassSurface(),
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassHighlight(),
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassAccent(),
                        brightest
                );
                backdropBase = resolvedTint.baseColor();
                backdropScrim = resolvedTint.scrimAlpha();
            } else {
                backdropBase=config.flatGlassBase();
                // Keep the legacy Balanced gray tint where it satisfies the selected contrast budget.
                if (config.preset()==AppearanceProfiles.Preset.BALANCED && !config.amoled() && !config.highContrast()) {
                    int legacy=0xffa8adb5;
                    int rendered=com.lenerd46.spotifyplus.theme.ThemeContrast.over(config.glassTintForContrast(),
                            com.lenerd46.spotifyplus.theme.ThemeContrast.over((config.scrimAlpha()<<24)|(legacy&0xffffff),brightest));
                    if (com.lenerd46.spotifyplus.theme.ThemeContrast.ratio(0xffffffff,rendered)>=4.5) backdropBase=legacy;
                }
                backdropScrim=config.readableGlassScrim(brightest,backdropBase);
            }
        }
        public void setAlpha(int a){alpha=a;invalidateSelf();}public int getOpacity(){return PixelFormat.TRANSLUCENT;}public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
    }
}
