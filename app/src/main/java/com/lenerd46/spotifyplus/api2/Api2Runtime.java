package com.lenerd46.spotifyplus.api2;

import android.app.Activity;
import android.content.*;
import android.os.*;
import android.util.Log;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.features.FeatureSheets;
import com.lenerd46.spotifyplus.features.PodcastSponsorSegments;
import com.lenerd46.spotifyplus.features.SheetStyle;
import com.lenerd46.spotifyplus.theme.ArtworkUrlResolver;
import com.lenerd.spotifyplus.module.Utils;
import com.lenerd.spotifyplus.module.fingerprint.FingerprintMapping;
import com.lenerd.spotifyplus.module.fingerprint.HookFingerprints;
import com.lenerd.spotifyplus.module.hooks.*;
import com.lenerd.spotifyplus.module.scripting.*;
import com.lenerd.spotifyplus.module.scripting.entities.PlatformData;
import com.lenerd.spotifyplus.module.symbols.CoreSymbols;
import com.lenerd.spotifyplus.module.symbols.MenuSymbols;
import com.lenerd.spotifyplus.module.symbols.NativeUiSymbols;
import com.lenerd.spotifyplus.module.symbols.NavigationSymbols;
import com.lenerd.spotifyplus.module.symbols.Optionals;
import com.lenerd.spotifyplus.module.symbols.PageSymbols;
import com.lenerd.spotifyplus.module.symbols.PlayerSymbols;
import com.lenerd.spotifyplus.module.symbols.ProtoSymbols;
import com.lenerd.spotifyplus.module.symbols.RegionSymbols;
import com.lenerd.spotifyplus.module.symbols.ServiceSymbols;
import com.lenerd.spotifyplus.module.symbols.SleepTimerSymbols;
import com.lenerd.spotifyplus.module.symbols.ThemeSymbols;
import com.lenerd.spotifyplus.module.symbols.VectorSymbols;
import de.robv.android.xposed.*;
import org.luckypray.dexkit.DexKitBridge;
import org.json.JSONObject;
import java.io.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/** Starts the actual API-2 host while retaining the working legacy hooks and preferences. */
public final class Api2Runtime {
    private static final String LYRICS_SEED_REV = "83238365a1-phase5-item24-genius-longpress";
    private static final String PLAYNEXT_SEED_REV = "1f46c66111";
    private static final String SUITE_SEED_REV = "phase7-open-knowledge-reccobeats-0.3.5";
    public static final String GENIUS_BRIDGE_STATUS_KEY = "@genius/status";
    public static final String GENIUS_BRIDGE_CONFIG_KEY = "@genius/config";
    static final long REFRESH_NO_POLL = -1L;
    static final long REFRESH_ACTIVE_PODCAST_FG_MS = 1000L;
    static final long REFRESH_ACTIVE_PODCAST_BG_MS = 1500L;
    static final long REFRESH_FG_PLAYING_MS = 5000L;
    static final long REFRESH_FG_TOKEN_SYNC_MS = 3000L;
    static final long REFRESH_FG_IDLE_MS = 15000L;
    static final long REFRESH_BG_PLAYING_MS = 30000L;
    private static final long SPONSOR_POSITION_DELTA_MS = 250L;
    private static volatile boolean enabled,started;
    private static final AtomicBoolean starting=new AtomicBoolean();
    private static final AtomicBoolean deferredHooksInitialized=new AtomicBoolean();
    private static final Set<Activity> activeActivities=Collections.newSetFromMap(new WeakHashMap<>());
    private static volatile boolean appForeground=false;
    private static final Runnable REFRESH_RUNNABLE=Api2Runtime::refresh;
    private static final PlayerStateDispatchGate DISPATCH_GATE=new PlayerStateDispatchGate();
    private static final DexKitLifecycle DEXKIT_LIFECYCLE=new DexKitLifecycle();
    private record SnapshotCache(WeakReference<Object> stateRef, PlayerStateSnapshot snapshot) {}
    private static volatile SnapshotCache lastSnapshotCache;
    private record QueueMetadataCache(
            WeakReference<Object> stateRef,
            String currentUri,
            long currentDurationMs,
            boolean repeatingTrack,
            String queueContextSignature,
            List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> upcomingTracks
    ) {}
    private static volatile QueueMetadataCache lastQueueMetadataCache;
    private static volatile com.lenerd46.spotifyplus.features.QueueSummaryCalculator.FullQueueSnapshot fullQueueSnapshot;
    private static volatile String lastFullQueueContextSig = "";
    private static volatile long lastFullQueueAttemptMs = 0L;
    private static final long FULL_QUEUE_REFRESH_MIN_INTERVAL_MS = 1500L;
    private static volatile WeakReference<Object> lastServicesState=new WeakReference<>(null);
    private static volatile ClassLoader hookLoader;
    private static volatile DexKitBridge hookDex;
    private static volatile String hookDataDir;
    private static volatile Handler main;
    private static Handler mainHandler(){
        Handler h=main;
        if(h==null){h=new Handler(Looper.getMainLooper());main=h;}
        return h;
    }
    private static String token="";
    private static volatile String moduleIdentity="";
    private static volatile String stage="initializing", failure="";
    private Api2Runtime(){}
    public static boolean isEnabled(){return enabled;}
    public static boolean isStarted(){return started;}
    public static String diagnosticStatus(){
        if(started)return "running";
        if(enabled)return starting.get()?"starting":"enabled; waiting for Spotify activity";
        if(!failure.isEmpty())return "failed at "+stage;
        return "not initialized";
    }
    public static void startFailed(Throwable error){
        started=false;enabled=false;
        DEXKIT_LIFECYCLE.markApi2DeferredDone();
        Throwable cause=error;
        for(int i=0;i<8 && cause.getCause()!=null && cause.getCause()!=cause;i++)cause=cause.getCause();
        failure="Stage: "+stage+"\n"+cause.getClass().getSimpleName()+": "+String.valueOf(cause.getMessage());
        Log.e("SpotifyPlus:API2","Native extension host failed",error);
        com.lenerd46.spotifyplus.features.FeatureSheets.toast("Extensions could not start. The native Spotify Plus features remain available.");
    }
    public static void initialize(Context context,ClassLoader loader,DexKitBridge dex,String modulePath){
        if(Build.VERSION.SDK_INT<30||!java.util.Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))return;
        try{
            stage="hook initialization";
            Utils.MODULE_APK_PATH=modulePath;Utils.bridge=dex;Utils.spotifyVersion=context.getPackageManager().getPackageInfo("com.spotify.music",0).versionName;
            Utils.platformData=new PlatformData(Utils.spotifyVersion,"android",Build.VERSION.RELEASE,Build.VERSION.SDK_INT);
            String sourceDir=context.getApplicationInfo().sourceDir;
            String dataDir=context.getApplicationInfo().dataDir;
            hookLoader=loader;
            hookDex=dex;
            hookDataDir=dataDir;
            File moduleApk=new File(modulePath);
            String resolvedIdentity=com.lenerd46.spotifyplus.BuildConfig.VERSION_NAME+"-"+com.lenerd46.spotifyplus.BuildConfig.VERSION_CODE+":"+moduleApk.length()+":"+moduleApk.lastModified();
            moduleIdentity=resolvedIdentity;
            com.lenerd.spotifyplus.module.fingerprint.HookFingerprints.initialize(dex,loader,sourceDir,dataDir,resolvedIdentity);
            com.lenerd.spotifyplus.module.scripting.nativestuff.NativeHooks.initialize(loader,dex);
            // All extension preferences, write journals and file storage route
            // through this handler. Register it before the Node host can start.
            new StorageHook().init(loader,dex);
            new GeniusBridgeStorageHook().init(loader,dex);
            new SystemHook().init(loader,dex);
            new AndroidBackHook().init(loader,dex);
            new ServicesHook().init(loader,dex);new PlayerHook().init(loader,dex);
            new SideDrawerHook().init(loader,dex);new ContextMenuHook().init(loader,dex);
            new NowPlayingUITarget().init(loader,dex);
            new ReactManager().init(loader,dex);new LocalExtensionHook().init(loader,dex);
            enabled=true;
            XposedHelpers.findAndHookMethod(Activity.class,"onResume",new XC_MethodHook(){protected void afterHookedMethod(MethodHookParam p){
                Activity activity=(Activity)p.thisObject;com.lenerd.spotifyplus.module.SpotifyHook.currentActivity=activity;
                synchronized(activeActivities){activeActivities.add(activity);appForeground=true;}
                if(enabled && starting.compareAndSet(false,true))new Thread(()->start(activity),"SpotifyPlus-API2-Start").start();
                else if(started)scheduleRefresh(250L);
            }});
            XposedHelpers.findAndHookMethod(Activity.class,"onStop",new XC_MethodHook(){protected void afterHookedMethod(MethodHookParam p){
                Activity activity=(Activity)p.thisObject;
                boolean stillForeground;
                synchronized(activeActivities){activeActivities.remove(activity);stillForeground=!activeActivities.isEmpty();appForeground=stillForeground;}
                if(started && !stillForeground)rescheduleRefreshForCurrentState();
            }});
            XposedHelpers.findAndHookMethod(Activity.class,"onActivityResult",int.class,int.class,Intent.class,new XC_MethodHook(){protected void beforeHookedMethod(MethodHookParam p){
                if(p.args==null||p.args.length<3||!(p.args[0] instanceof Integer))return;
                int requestCode=(Integer)p.args[0];
                if(requestCode!=StorageBackupHelper.REQUEST_BACKUP_RESTORE_FILE)return;
                int resultCode=p.args[1] instanceof Integer?(Integer)p.args[1]:Activity.RESULT_CANCELED;
                Intent data=p.args[2] instanceof Intent?(Intent)p.args[2]:null;
                if(StorageBackupHelper.handleActivityResult((Activity)p.thisObject,requestCode,resultCode,data))p.setResult(null);
            }});
        }catch(Throwable e){startFailed(e);}
    }
    public static void registerDexKitBridge(DexKitBridge dex, Runnable onClose) {
        DEXKIT_LIFECYCLE.register(dex, enabled, () -> {
            hookDex = null;
            if (Utils.bridge == dex) Utils.bridge = null;
            if (onClose != null) onClose.run();
        });
    }

    public static void markXposedDeferredHooksComplete() {
        DEXKIT_LIFECYCLE.markXposedDeferredDone();
    }

    static final class DexKitLifecycle {
        private AutoCloseable bridge;
        private Runnable onClose;
        private boolean api2Required = true;
        private boolean xposedDone;
        private boolean api2Done;
        private boolean closed;

        synchronized void register(AutoCloseable bridge, boolean api2Required, Runnable onClose) {
            if (this.closed) {
                closeSafely(bridge, onClose);
                return;
            }
            this.bridge = bridge;
            this.api2Required = api2Required;
            this.onClose = onClose;
            if (!api2Required) this.api2Done = true;
            maybeCloseLocked();
        }

        synchronized void markXposedDeferredDone() {
            xposedDone = true;
            maybeCloseLocked();
        }

        synchronized void markApi2DeferredDone() {
            api2Done = true;
            maybeCloseLocked();
        }

        synchronized boolean isClosed() {
            return closed;
        }

        private void maybeCloseLocked() {
            if (closed || bridge == null || !xposedDone || (api2Required && !api2Done)) return;
            closed = true;
            AutoCloseable toClose = bridge;
            Runnable callback = onClose;
            bridge = null;
            onClose = null;
            closeSafely(toClose, callback);
        }

        private static void closeSafely(AutoCloseable toClose, Runnable callback) {
            if (callback != null) {
                try { callback.run(); } catch (Throwable ignored) {}
            }
            if (toClose != null) {
                try { toClose.close(); } catch (Throwable ignored) {}
            }
        }
    }

    static final Class<?>[] RUNTIME_LAZY_SYMBOL_CLASSES = {
            PlayerSymbols.class,
            CoreSymbols.class,
            ServiceSymbols.class,
            ProtoSymbols.class,
            NativeUiSymbols.class,
            MenuSymbols.class,
            NavigationSymbols.class,
            VectorSymbols.class,
            ThemeSymbols.class,
            SleepTimerSymbols.class,
            PageSymbols.class,
            RegionSymbols.class
    };

    static List<FingerprintMapping<?>> collectFingerprintMappings(Class<?>... symbolClasses) {
        Map<String, FingerprintMapping<?>> ordered = new LinkedHashMap<>();
        if (symbolClasses == null) return List.of();
        for (Class<?> catalog : symbolClasses) {
            if (catalog == null) continue;
            for (Field field : catalog.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())
                        || !FingerprintMapping.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(null);
                    if (value instanceof FingerprintMapping<?> mapping) {
                        ordered.putIfAbsent(mapping.key(), mapping);
                    }
                } catch (Throwable ignored) {}
            }
        }
        return new ArrayList<>(ordered.values());
    }

    static int preResolveFingerprintMappings(
            List<FingerprintMapping<?>> mappings,
            Consumer<FingerprintMapping<?>> resolver
    ) {
        if (mappings == null || resolver == null) return 0;
        int attempted = 0;
        for (FingerprintMapping<?> mapping : mappings) {
            if (mapping == null) continue;
            attempted++;
            try {
                resolver.accept(mapping);
            } catch (Throwable ignored) {}
        }
        return attempted;
    }

    private static void preResolveLazyFingerprints() {
        List<FingerprintMapping<?>> mappings = collectFingerprintMappings(RUNTIME_LAZY_SYMBOL_CLASSES);
        preResolveFingerprintMappings(mappings, HookFingerprints::find);
    }

    private static void initializeDeferredHooks(){
        if(!deferredHooksInitialized.compareAndSet(false,true))return;
        try{
            ClassLoader loader=hookLoader;
            DexKitBridge dex=hookDex;
            String dataDir=hookDataDir;
            if(loader==null||dex==null||dataDir==null)return;
            new ThemeHook().init(dataDir,loader,dex);
            Object initialPlayerState = References.playerState.get();
            if (initialPlayerState != null) {
                Utils.playerState = initialPlayerState;
                PlayerStateSnapshot snap = extractPlayerStateSnapshot(initialPlayerState);
                if (DISPATCH_GATE.shouldDispatchApi2Theme(snap)) {
                    try { ThemeHook.onPlayerState(initialPlayerState); } catch (Throwable ignored) {}
                }
            }
            new UiInspectorHook().init(loader,dex);
            new SongChangeHook().init(loader,dex);
            new SleepTimerHook().init(loader,dex);
            // Compose renderer hooks are provisional on Spotify 9.2.
            if (!"9.2.0.2053".equals(Utils.spotifyVersion)) {
                new ComposeHeaderTarget().init(loader,dex);
                new MenuUITargets().init(loader,dex);
                new PageUITargets().init(loader,dex);
                new RegionUITargets().init(loader,dex);
                new ComposeRegionTargets().init(loader,dex);
            }
            // Pre-resolve runtime-lazy fingerprints (e.g. PlayerSymbols.QUEUE) while DexKitBridge
            // is still open so they populate FingerprintResolver's memory + disk cache before close().
            preResolveLazyFingerprints();
            com.lenerd.spotifyplus.module.diagnostics.HookHealth.startupComplete=true;
            if (com.lenerd46.spotifyplus.BuildConfig.DEBUG && "9.2.0.2053".equals(Utils.spotifyVersion)) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(Api2Runtime::logUiPlacementDiagnostics);
            }
        } finally {
            DEXKIT_LIFECYCLE.markApi2DeferredDone();
        }
    }
    private static void logUiPlacementDiagnostics() {
        String[] placements = {
            "contextMenu.header", "contextMenu.action", "contextMenu.root", "contextMenu.actions",
            "navigation.drawer", "navigation.bar", "navigation.item", "queue.page",
            "home.page", "search.page", "library.page", "playlist.page", "album.page", "artist.page",
            "artist.discography.page", "settings.page", "profile.page", "miniPlayer.root",
            "playlist.header", "album.header", "artist.header", "library.header",
            "playlist.actions", "album.actions", "artist.actions", "search.field", "search.results",
            "search.filters", "library.filters", "nowPlaying.page", "lyrics.page"
        };
        try {
            for (String placement : placements) {
                org.json.JSONObject result = (org.json.JSONObject)
                        com.lenerd.spotifyplus.module.scripting.UITargets.execute(
                                "ui.inspect", new org.json.JSONObject().put("target", placement));
                android.util.Log.i("PlusUiPlacement", placement + " available="
                        + result.getBoolean("available") + " operations=" + result.getJSONArray("operations"));
            }
        } catch (Exception error) {
            android.util.Log.w("PlusUiPlacement", "Inspection failed: " + error.getClass().getSimpleName());
        }
    }
    private static void start(Activity activity){
        try{
            stage="deferred hook initialization";
            initializeDeferredHooks();
            stage="bundled extension assets";
            seedBundledExtensions(activity);
            Utils.token=References.accessToken;Utils.clientToken=References.clientToken;
            stage="native libraries";
            ScriptManager manager=new ScriptManager(activity);
            stage="extension host";
            manager.start();if(enabled){started=true;scheduleRefresh(0L);}
        }catch(Throwable e){starting.set(false);startFailed(e);}
    }
    public static void showFailure(){
        com.lenerd46.spotifyplus.features.FeatureSheets.showAdaptive("Extension startup",root->{
            Activity a=References.currentActivity;
            String report="Spotify Plus "+com.lenerd46.spotifyplus.BuildConfig.VERSION_NAME+"\nSpotify "+Utils.spotifyVersion+"\nAndroid "+Build.VERSION.RELEASE+" (API "+Build.VERSION.SDK_INT+")\n"+(failure.isEmpty()?"The extension host has not initialized.":failure);
            var card = SheetStyle.card(a);
            var heading = FeatureSheets.text(a, "Extensions did not start.", 21);
            heading.setTypeface(null, android.graphics.Typeface.BOLD);
            SheetStyle.cardText(heading);
            card.addView(heading);
            var explanation = FeatureSheets.text(a, "Copy these details if restarting Spotify does not resolve it.", 16);
            SheetStyle.cardText(explanation);
            card.addView(explanation);
            var details = FeatureSheets.text(a, report, 14);
            int pad = FeatureSheets.dp(a, 14);
            details.setPadding(pad, pad, pad, pad);
            SheetStyle.report(details);
            var params = new android.widget.LinearLayout.LayoutParams(-1, -2);
            params.topMargin = pad;
            card.addView(details, params);
            root.addView(card);
            root.addView(SheetStyle.action(a,"Copy startup details",()->{
                android.content.ClipboardManager clipboard=(android.content.ClipboardManager)a.getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText("Spotify Plus startup",report));
                com.lenerd46.spotifyplus.features.FeatureSheets.toast("Startup details copied");
            }));
        });
    }
    private static String bundledSeedRevision(String baseRev){
        String identity=moduleIdentity;
        return identity==null||identity.isEmpty()?baseRev:baseRev+"|"+identity;
    }
    private static void seedBundledExtensions(Context context)throws IOException{
        SharedPreferences prefs=context.getSharedPreferences("SpotifyPlusAPI2",Context.MODE_PRIVATE);
        File root=new File(context.getFilesDir(),"spotifyplus-installed-extensions");
        seedExtension(prefs,root,"lyrics_seeded_rev",bundledSeedRevision(LYRICS_SEED_REV),"lyrics_seeded",".bundled-lyrics","api2-extensions/beautiful-lyrics","com.lenerd.beautifullyrics","Beautiful Lyrics");
        seedExtension(prefs,root,"playnext_seeded_rev",bundledSeedRevision(PLAYNEXT_SEED_REV),"playnext_seeded",".bundled-playnext","api2-extensions/play-next","com.lenerd.playnext","Play Next");
        seedExtensionGroup(prefs,root,"suite_seeded_rev",bundledSeedRevision(SUITE_SEED_REV),"api2-extensions/local-suite");
    }
    private static void seedExtension(SharedPreferences prefs,File root,String revKey,String rev,String boolKey,String stagingName,String assetPath,String targetId,String displayName)throws IOException{
        File target=new File(root,targetId);
        if(rev.equals(prefs.getString(revKey,""))&&new File(target,"manifest.json").isFile())return;
        File staging=new File(root,stagingName);
        deleteRecursively(staging);
        copyAssets(Utils.getModuleAssetManager(),assetPath,staging);
        deleteRecursively(target);
        if(!staging.renameTo(target))throw new IOException("Cannot activate bundled "+displayName);
        SharedPreferences.Editor editor=prefs.edit().putString(revKey,rev);
        if(boolKey!=null)editor.putBoolean(boolKey,true);
        if(!editor.commit())throw new IOException("Cannot save activation state for "+displayName);
    }
    private static void seedExtensionGroup(SharedPreferences prefs,File root,String revKey,String rev,String assetGroupPath)throws IOException{
        android.content.res.AssetManager assets=Utils.getModuleAssetManager();
        if(assets==null)throw new IOException("Module assets are unavailable");
        String[] children=assets.list(assetGroupPath);
        if(children==null||children.length==0)return;
        boolean already=rev.equals(prefs.getString(revKey,""));
        if(already){
            boolean allPresent=true;
            for(String id:children){if(!new File(new File(root,id),"manifest.json").isFile()){allPresent=false;break;}}
            if(allPresent)return;
        }
        for(String id:children){
            seedExtensionDirect(assets,root,assetGroupPath+"/"+id,id);
        }
        if(!prefs.edit().putString(revKey,rev).commit())throw new IOException("Cannot save activation state for "+assetGroupPath);
    }
    private static void seedExtensionDirect(android.content.res.AssetManager assets,File root,String assetPath,String targetId)throws IOException{
        File target=new File(root,targetId);
        File staging=new File(root,".bundled-"+targetId);
        deleteRecursively(staging);
        copyAssets(assets,assetPath,staging);
        deleteRecursively(target);
        if(!staging.renameTo(target))throw new IOException("Cannot activate bundled "+targetId);
    }
    private static void deleteRecursively(File file)throws IOException{
        if(!file.exists())return;
        if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)deleteRecursively(child);}
        if(!file.delete())throw new IOException("Cannot remove "+file);
    }
    private static void copyAssets(android.content.res.AssetManager assets,String path,File target)throws IOException{
        if(assets==null)throw new IOException("Module assets are unavailable");
        String[] children=assets.list(path);
        if(children!=null&&children.length>0){if(!target.isDirectory()&&!target.mkdirs())throw new IOException("Cannot create extension folder");for(String child:children)copyAssets(assets,path+"/"+child,new File(target,child));return;}
        File parent=target.getParentFile();if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs())throw new IOException("Cannot create extension folder");
        try(InputStream in=assets.open(path);OutputStream out=new FileOutputStream(target)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}
    }
    static final class PlayerStateSnapshot {
        final String uri;
        final String artworkKey;
        final boolean isEpisode;
        final boolean isPlaying;
        final boolean isPaused;
        final boolean isBuffering;
        final long positionMs;
        final long timestampMs;
        final double playbackSpeed;
        final boolean inspectable;

        PlayerStateSnapshot(
                String uri,
                String artworkKey,
                boolean isEpisode,
                boolean isPlaying,
                boolean isPaused,
                boolean isBuffering,
                long positionMs,
                long timestampMs,
                double playbackSpeed,
                boolean inspectable
        ) {
            this.uri = uri == null ? "" : uri;
            this.artworkKey = artworkKey == null ? "" : artworkKey;
            this.isEpisode = isEpisode;
            this.isPlaying = isPlaying;
            this.isPaused = isPaused;
            this.isBuffering = isBuffering;
            this.positionMs = positionMs;
            this.timestampMs = timestampMs;
            this.playbackSpeed = Double.isFinite(playbackSpeed) && playbackSpeed > 0.0 ? playbackSpeed : 1.0;
            this.inspectable = inspectable;
        }

        long livePositionMs(long nowMs) {
            return PodcastSponsorSegments.interpolatePositionMs(
                    positionMs,
                    timestampMs,
                    nowMs,
                    playbackSpeed,
                    0L,
                    isPlaying && !isPaused && !isBuffering
            );
        }

        String themeSignature() {
            return uri + "\0" + artworkKey;
        }
    }

    static final class PlayerStateDispatchGate {
        private String lastLegacyThemeSignature;
        private String lastApi2ThemeSignature;
        private boolean lastSponsorWasEpisode;
        private String lastSponsorUri = "";
        private boolean lastSponsorPlaying;
        private boolean lastSponsorPaused;
        private boolean lastSponsorBuffering;
        private long lastSponsorRawPositionMs = Long.MIN_VALUE;
        private long lastSponsorLivePositionMs = Long.MIN_VALUE;

        synchronized boolean shouldDispatchLegacyTheme(PlayerStateSnapshot snap) {
            if (snap == null) return false;
            String sig = snap.themeSignature();
            if (!snap.inspectable) {
                if (lastLegacyThemeSignature == null) {
                    lastLegacyThemeSignature = sig;
                    return true;
                }
                return false;
            }
            if (sig.equals(lastLegacyThemeSignature)) return false;
            lastLegacyThemeSignature = sig;
            return true;
        }

        synchronized boolean shouldDispatchApi2Theme(PlayerStateSnapshot snap) {
            if (snap == null) return false;
            String sig = snap.themeSignature();
            if (!snap.inspectable) {
                if (lastApi2ThemeSignature == null) {
                    lastApi2ThemeSignature = sig;
                    return true;
                }
                return false;
            }
            if (sig.equals(lastApi2ThemeSignature)) return false;
            lastApi2ThemeSignature = sig;
            return true;
        }

        synchronized boolean shouldDispatchPodcastSponsorSkip(PlayerStateSnapshot snap, long nowMs) {
            if (snap == null) return false;
            if (!snap.inspectable) return lastSponsorWasEpisode;
            if (!snap.isEpisode) {
                if (lastSponsorWasEpisode) {
                    lastSponsorWasEpisode = false;
                    lastSponsorUri = "";
                    lastSponsorPlaying = false;
                    lastSponsorPaused = false;
                    lastSponsorBuffering = false;
                    lastSponsorRawPositionMs = Long.MIN_VALUE;
                    lastSponsorLivePositionMs = Long.MIN_VALUE;
                    return true;
                }
                return false;
            }
            boolean activelyPlaying = snap.isPlaying && !snap.isPaused && !snap.isBuffering;
            long effectivePos = activelyPlaying ? snap.livePositionMs(nowMs) : snap.positionMs;
            if (!lastSponsorWasEpisode
                    || !snap.uri.equals(lastSponsorUri)
                    || lastSponsorPlaying != snap.isPlaying
                    || lastSponsorPaused != snap.isPaused
                    || lastSponsorBuffering != snap.isBuffering) {
                lastSponsorWasEpisode = true;
                lastSponsorUri = snap.uri;
                lastSponsorPlaying = snap.isPlaying;
                lastSponsorPaused = snap.isPaused;
                lastSponsorBuffering = snap.isBuffering;
                lastSponsorRawPositionMs = snap.positionMs;
                lastSponsorLivePositionMs = effectivePos;
                return true;
            }
            if (!activelyPlaying) {
                if (snap.positionMs != lastSponsorRawPositionMs) {
                    lastSponsorRawPositionMs = snap.positionMs;
                    lastSponsorLivePositionMs = effectivePos;
                    return true;
                }
                return false;
            }
            if (snap.positionMs != lastSponsorRawPositionMs
                    || Math.abs(effectivePos - lastSponsorLivePositionMs) >= SPONSOR_POSITION_DELTA_MS) {
                lastSponsorRawPositionMs = snap.positionMs;
                lastSponsorLivePositionMs = effectivePos;
                return true;
            }
            return false;
        }

        synchronized void reset() {
            lastLegacyThemeSignature = null;
            lastApi2ThemeSignature = null;
            lastSponsorWasEpisode = false;
            lastSponsorUri = "";
            lastSponsorPlaying = false;
            lastSponsorPaused = false;
            lastSponsorBuffering = false;
            lastSponsorRawPositionMs = Long.MIN_VALUE;
            lastSponsorLivePositionMs = Long.MIN_VALUE;
        }
    }

    static long computeRefreshDelayMs(boolean foreground, PlayerStateSnapshot snap, boolean needsTokenSync) {
        boolean activePodcast = snap != null && snap.isEpisode && snap.isPlaying && !snap.isPaused && !snap.isBuffering;
        if (activePodcast) {
            return foreground ? REFRESH_ACTIVE_PODCAST_FG_MS : REFRESH_ACTIVE_PODCAST_BG_MS;
        }
        boolean activePlayback = snap != null && snap.isPlaying && !snap.isPaused;
        if (foreground) {
            if (activePlayback) return REFRESH_FG_PLAYING_MS;
            if (needsTokenSync) return REFRESH_FG_TOKEN_SYNC_MS;
            return REFRESH_FG_IDLE_MS;
        }
        if (activePlayback) return REFRESH_BG_PLAYING_MS;
        return REFRESH_NO_POLL;
    }

    private static void scheduleRefresh(long delayMs) {
        Handler h = mainHandler();
        h.removeCallbacks(REFRESH_RUNNABLE);
        if (!started || delayMs < 0L) return;
        h.postDelayed(REFRESH_RUNNABLE, delayMs);
    }

    private static void rescheduleRefreshForCurrentState() {
        Object state = References.playerState.get();
        PlayerStateSnapshot snap = extractPlayerStateSnapshot(state);
        boolean needsTokenSync = token.isEmpty() && (References.accessToken == null || References.accessToken.isEmpty());
        scheduleRefresh(computeRefreshDelayMs(appForeground, snap, needsTokenSync));
    }

    static PlayerStateSnapshot memoizedSnapshot(Object state, Function<Object, PlayerStateSnapshot> extractor) {
        if (state == null) return null;
        SnapshotCache cached = lastSnapshotCache;
        if (cached != null && cached.stateRef().get() == state) {
            return cached.snapshot();
        }
        PlayerStateSnapshot computed = extractor.apply(state);
        lastSnapshotCache = new SnapshotCache(new WeakReference<>(state), computed);
        return computed;
    }

    static void clearSnapshotCacheForTest() {
        lastSnapshotCache = null;
        lastQueueMetadataCache = null;
        fullQueueSnapshot = null;
        lastFullQueueContextSig = "";
        lastFullQueueAttemptMs = 0L;
    }

    public static void markFullQueueRefreshAttempt() {
        lastFullQueueAttemptMs = SystemClock.elapsedRealtime();
    }

    public static boolean needsFullQueueRefresh() {
        long nowElapsed = SystemClock.elapsedRealtime();
        if (nowElapsed - lastFullQueueAttemptMs < FULL_QUEUE_REFRESH_MIN_INTERVAL_MS) {
            return false;
        }
        Object state = References.playerState.get();
        if (state == null) return false;
        QueueMetadataCache meta = extractQueueMetadata(state);
        if (meta == null) return false;
        com.lenerd46.spotifyplus.features.QueueSummaryCalculator.FullQueueSnapshot snapshot = fullQueueSnapshot;
        if (snapshot == null) return true;
        if (!meta.queueContextSignature().equals(lastFullQueueContextSig)) return true;
        return com.lenerd46.spotifyplus.features.QueueSummaryCalculator.isFullQueueStale(
                meta.currentUri(), meta.upcomingTracks(), snapshot
        );
    }

    public static void updateFullQueueSnapshot(Object playerQueueSnapshot) {
        if (playerQueueSnapshot == null) return;
        try {
            String anchorUri = "";
            Object rawTrack = unwrapOptionalValue(callOptionalMethod(playerQueueSnapshot, "track"));
            if (rawTrack != null) {
                Object rawUri = callOptionalMethod(rawTrack, "uri");
                if (rawUri != null) anchorUri = String.valueOf(rawUri).trim();
            }
            Object rawRevision = unwrapOptionalValue(callOptionalMethod(playerQueueSnapshot, "revision"));
            String revision = rawRevision != null ? String.valueOf(rawRevision).trim() : "";
            List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> upcoming =
                    extractUpcomingTracks(unwrapOptionalValue(callOptionalMethod(playerQueueSnapshot, "nextTracks")));
            fullQueueSnapshot = new com.lenerd46.spotifyplus.features.QueueSummaryCalculator.FullQueueSnapshot(
                    anchorUri, revision, upcoming
            );
            QueueMetadataCache meta = extractQueueMetadata(References.playerState.get());
            if (meta != null) {
                lastFullQueueContextSig = meta.queueContextSignature();
            }
            if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
                int valid = 0, knownDur = 0, autoplay = 0, delimiters = 0;
                for (var t : upcoming) {
                    if (com.lenerd46.spotifyplus.features.QueueSummaryCalculator.isAutoplayProvider(t.provider())) autoplay++;
                    else if (com.lenerd46.spotifyplus.features.QueueSummaryCalculator.isExcludedTrackUri(t.uri())) delimiters++;
                    else {
                        valid++;
                        if (t.durationMs() > 0L) knownDur++;
                    }
                }
                Log.d("SpotifyPlus:QueueSummary", "PlayerQueue snapshot updated: raw=" + upcoming.size()
                        + " valid=" + valid + " knownDur=" + knownDur + " autoplay=" + autoplay
                        + " delimiters=" + delimiters + " rev=" + revision);
            }
        } catch (Throwable ignored) {}
    }

    public static String currentTrackUri() {
        PlayerStateSnapshot snap = extractPlayerStateSnapshot(References.playerState.get());
        return snap != null && snap.inspectable ? snap.uri : "";
    }

    public static boolean isRepeatOneActive() {
        QueueMetadataCache meta = extractQueueMetadata(References.playerState.get());
        return meta != null && meta.repeatingTrack();
    }

    public static com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Input readQueueSummaryInput(
            long nowEpochMs,
            Boolean use24Hour
    ) {
        long sleepDurationLeftMs = com.lenerd46.spotifyplus.features.CustomSleepTimer.activeDurationRemainingMs();
        int sleepTracksLeft = com.lenerd46.spotifyplus.features.CustomSleepTimer.activeTrackCountRemaining();
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.util.Locale locale = java.util.Locale.getDefault();
        Object state = References.playerState.get();
        if (state == null) {
            return com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Input.empty(
                    sleepDurationLeftMs, sleepTracksLeft, nowEpochMs, zone, locale, use24Hour
            );
        }
        PlayerStateSnapshot snap = extractPlayerStateSnapshot(state);
        QueueMetadataCache meta = extractQueueMetadata(state);
        if (snap == null || !snap.inspectable || meta == null) {
            return com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Input.empty(
                    sleepDurationLeftMs, sleepTracksLeft, nowEpochMs, zone, locale, use24Hour
            );
        }
        boolean effectivelyPaused = snap.isPaused || !snap.isPlaying;
        long livePosMs = snap.livePositionMs(nowEpochMs);
        List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> resolvedUpcoming =
                com.lenerd46.spotifyplus.features.QueueSummaryCalculator.resolveUpcomingTracks(
                        meta.currentUri(),
                        meta.upcomingTracks(),
                        fullQueueSnapshot
                );
        return new com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Input(
                meta.currentUri(),
                meta.currentDurationMs(),
                livePosMs,
                snap.playbackSpeed,
                effectivelyPaused,
                meta.repeatingTrack(),
                resolvedUpcoming,
                sleepDurationLeftMs,
                sleepTracksLeft,
                nowEpochMs,
                zone,
                locale,
                use24Hour
        );
    }

    private static QueueMetadataCache extractQueueMetadata(Object state) {
        if (state == null) return null;
        QueueMetadataCache cached = lastQueueMetadataCache;
        if (cached != null && cached.stateRef().get() == state) {
            return cached;
        }
        QueueMetadataCache computed = extractQueueMetadataUncached(state);
        lastQueueMetadataCache = computed;
        return computed;
    }

    private static QueueMetadataCache extractQueueMetadataUncached(Object state) {
        String currentUri = "";
        long currentDurationMs = extractOptionalLong(state, "duration", 0L);
        boolean repeatingTrack = false;
        boolean shufflingContext = false;
        boolean repeatingContext = false;
        String queueRevision = "";
        List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> upcoming = List.of();
        try {
            Object track = unwrapOptionalValue(callOptionalMethod(state, "track"));
            if (track != null) {
                Object rawUri = callOptionalMethod(track, "uri");
                if (rawUri != null) currentUri = String.valueOf(rawUri).trim();
                if (currentDurationMs <= 0L) {
                    Object rawMeta = callOptionalMethod(track, "metadata");
                    if (rawMeta instanceof Map<?, ?> meta) {
                        currentDurationMs = com.lenerd46.spotifyplus.features.QueueSummaryCalculator.parseDurationMs(meta.get("duration"));
                    }
                }
            }
            Object options = unwrapOptionalValue(callOptionalMethod(state, "options"));
            if (options != null) {
                repeatingTrack = Boolean.TRUE.equals(unwrapOptionalValue(callOptionalMethod(options, "repeatingTrack")));
                shufflingContext = Boolean.TRUE.equals(unwrapOptionalValue(callOptionalMethod(options, "shufflingContext")));
                repeatingContext = Boolean.TRUE.equals(unwrapOptionalValue(callOptionalMethod(options, "repeatingContext")));
            }
            Object rawRev = unwrapOptionalValue(callOptionalMethod(state, "queueRevision"));
            if (rawRev != null) queueRevision = String.valueOf(rawRev).trim();
            upcoming = extractUpcomingTracks(unwrapOptionalValue(callOptionalMethod(state, "nextTracks")));
        } catch (Throwable ignored) {}
        StringBuilder sig = new StringBuilder(currentUri)
                .append('|').append(queueRevision)
                .append('|').append(shufflingContext ? 'S' : '-')
                .append(repeatingContext ? 'R' : '-');
        for (var t : upcoming) {
            sig.append('|').append(t.uri());
        }
        return new QueueMetadataCache(
                new WeakReference<>(state),
                currentUri,
                currentDurationMs,
                repeatingTrack,
                sig.toString(),
                upcoming
        );
    }

    private static List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> extractUpcomingTracks(Object rawNext) {
        if (!(rawNext instanceof Iterable<?> iterable)) return List.of();
        List<com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack> upcoming = new ArrayList<>();
        for (Object rawItem : iterable) {
            Object item = unwrapOptionalValue(rawItem);
            if (item == null) continue;
            Object itemUriObj = callOptionalMethod(item, "uri");
            String itemUri = itemUriObj != null ? String.valueOf(itemUriObj).trim() : "";
            Object itemProviderObj = unwrapOptionalValue(callOptionalMethod(item, "provider"));
            String provider = itemProviderObj != null ? String.valueOf(itemProviderObj).trim() : "";
            long itemDurationMs = 0L;
            Object itemMetaObj = callOptionalMethod(item, "metadata");
            if (itemMetaObj instanceof Map<?, ?> itemMeta) {
                itemDurationMs = com.lenerd46.spotifyplus.features.QueueSummaryCalculator.parseDurationMs(itemMeta.get("duration"));
                if (provider.isEmpty()) {
                    Object metaProvider = itemMeta.get("provider");
                    if (metaProvider != null) {
                        provider = String.valueOf(metaProvider).trim();
                    } else if ("true".equalsIgnoreCase(String.valueOf(itemMeta.get("is_autoplay")))) {
                        provider = "autoplay";
                    }
                }
            }
            if (itemDurationMs <= 0L) {
                itemDurationMs = extractOptionalLong(item, "duration", 0L);
            }
            upcoming.add(new com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack(
                    itemUri, provider, itemDurationMs
            ));
        }
        return List.copyOf(upcoming);
    }

    private static Object unwrapOptionalValue(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String || raw instanceof Number || raw instanceof Boolean
                || raw instanceof Map<?, ?> || raw instanceof Iterable<?>) {
            return raw;
        }
        try {
            Object val = Optionals.get(raw);
            if (val != null) return val;
        } catch (Throwable ignored) {}
        try {
            Object present = XposedHelpers.callMethod(raw, "c");
            if (present instanceof Boolean b) {
                return b ? XposedHelpers.callMethod(raw, "b") : null;
            }
        } catch (Throwable ignored) {}
        try {
            Object present = XposedHelpers.callMethod(raw, "isPresent");
            if (present instanceof Boolean b) {
                return b ? XposedHelpers.callMethod(raw, "get") : null;
            }
        } catch (Throwable ignored) {}
        return raw;
    }

    private static PlayerStateSnapshot extractPlayerStateSnapshot(Object state) {
        return memoizedSnapshot(state, Api2Runtime::extractPlayerStateSnapshotUncached);
    }

    private static PlayerStateSnapshot extractPlayerStateSnapshotUncached(Object state) {
        if (state == null) return null;
        try {
            Object track = null;
            try {
                track = Optionals.get(XposedHelpers.callMethod(state, "track"));
            } catch (Throwable ignored) {
                try {
                    Object opt = XposedHelpers.callMethod(state, "track");
                    if (opt != null && Boolean.TRUE.equals(XposedHelpers.callMethod(opt, "c"))) {
                        track = XposedHelpers.callMethod(opt, "b");
                    }
                } catch (Throwable ignoredFallback) {}
            }
            String uri = "";
            String artworkKey = "";
            if (track != null) {
                try {
                    Object rawUri = XposedHelpers.callMethod(track, "uri");
                    if (rawUri != null) uri = String.valueOf(rawUri);
                } catch (Throwable ignored) {}
                try {
                    Object rawMeta = XposedHelpers.callMethod(track, "metadata");
                    if (rawMeta instanceof Map<?, ?> metadata) {
                        ArtworkUrlResolver.ResolvedArtwork resolved = ArtworkUrlResolver.resolve(metadata);
                        if (resolved != null) {
                            String url = resolved.url() == null ? "" : resolved.url();
                            String fallback = resolved.fallbackColor() == null ? "" : String.valueOf(resolved.fallbackColor());
                            artworkKey = url + "|" + fallback;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            boolean isEpisode = PodcastSponsorSegments.extractEpisodeId(uri) != null;
            boolean paused = Boolean.TRUE.equals(callOptionalMethod(state, "isPaused"));
            boolean playing = Boolean.TRUE.equals(callOptionalMethod(state, "isPlaying")) && !paused;
            boolean buffering = Boolean.TRUE.equals(callOptionalMethod(state, "isBuffering"));
            long timestampMs = extractOptionalLong(state, "timestamp", 0L);
            long positionMs = extractOptionalLong(state, "positionAsOfTimestamp", 0L);
            double playbackSpeed = extractOptionalDouble(state, "playbackSpeed", 1.0);
            return new PlayerStateSnapshot(
                    uri, artworkKey, isEpisode, playing, paused, buffering,
                    positionMs, timestampMs, playbackSpeed, true
            );
        } catch (Throwable ignored) {
            return new PlayerStateSnapshot("", "", false, false, false, false, 0L, 0L, 1.0, false);
        }
    }

    private static Object callOptionalMethod(Object target, String name) {
        try {
            return XposedHelpers.callMethod(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long extractOptionalLong(Object target, String name, long defaultValue) {
        Object raw = callOptionalMethod(target, name);
        if (raw == null) return defaultValue;
        try {
            Object unwrapped = Optionals.get(raw);
            if (unwrapped instanceof Number n) return n.longValue();
        } catch (Throwable ignored) {}
        if (raw instanceof Number n) return n.longValue();
        return defaultValue;
    }

    private static double extractOptionalDouble(Object target, String name, double defaultValue) {
        Object raw = callOptionalMethod(target, name);
        if (raw == null) return defaultValue;
        try {
            Object unwrapped = Optionals.get(raw);
            if (unwrapped instanceof Number n) return n.doubleValue();
        } catch (Throwable ignored) {}
        if (raw instanceof Number n) return n.doubleValue();
        return defaultValue;
    }

    private static void dispatchServicesIfNew(Object state) {
        if (lastServicesState.get() == state) return;
        SpotifyServices.onPlayerState(state);
        lastServicesState = new WeakReference<>(state);
    }

    private static void refresh(){
        if(!started)return;
        PlayerStateSnapshot snap=null;
        boolean needsTokenSync=false;
        try{
            Utils.clientToken=References.clientToken;PlayerHook.username=References.spotifyUsername;
            Object repository=com.lenerd46.spotifyplus.player.NextUpQueue.currentRepository();if(repository!=null)PlayerHook.adoptFallbackCore(repository);
            String current=References.accessToken;
            if(current!=null&&!current.isEmpty()&&!current.equals(token)){token=current;Utils.token=current;SpotifyNativeBridge.sendJsonEvent("event.updateToken",new JSONObject().put("accessToken",current));}
            needsTokenSync=token.isEmpty()&&(current==null||current.isEmpty());
            Object state=References.playerState.get();
            if(state!=null){
                Utils.playerState=state;
                snap=extractPlayerStateSnapshot(state);
                if(snap!=null&&snap.inspectable&&!snap.uri.isEmpty()){
                    try{com.lenerd46.spotifyplus.features.CustomSleepTimer.onTrackUriObserved(snap.uri);}catch(Throwable ignored){}
                }
                dispatchServicesIfNew(state);
                if(DISPATCH_GATE.shouldDispatchApi2Theme(snap)){try{ThemeHook.onPlayerState(state);}catch(Throwable ignored){}}
                if(DISPATCH_GATE.shouldDispatchLegacyTheme(snap)){try{com.lenerd46.spotifyplus.hooks.ThemeHook.onPlayerState(state);}catch(Throwable ignored){}}
                if(DISPATCH_GATE.shouldDispatchPodcastSponsorSkip(snap,System.currentTimeMillis())){try{com.lenerd46.spotifyplus.features.PodcastSponsorSkip.onPlayerState(state);}catch(Throwable ignored){}}
            }
        }catch(Throwable e){Log.e("SpotifyPlus:API2","Could not refresh extension player state",e);}
        scheduleRefresh(computeRefreshDelayMs(appForeground,snap,needsTokenSync));
    }
    public static void onPlayerState(Object state){
        if(state==null)return;
        PlayerStateSnapshot snap=extractPlayerStateSnapshot(state);
        if(snap!=null&&snap.inspectable&&!snap.uri.isEmpty()){
            try{com.lenerd46.spotifyplus.features.CustomSleepTimer.onTrackUriObserved(snap.uri);}catch(Throwable ignored){}
        }
        long nowMs=System.currentTimeMillis();
        if(DISPATCH_GATE.shouldDispatchPodcastSponsorSkip(snap,nowMs)){
            try{com.lenerd46.spotifyplus.features.PodcastSponsorSkip.onPlayerState(state);}catch(Throwable ignored){}
        }
        if(DISPATCH_GATE.shouldDispatchLegacyTheme(snap)){
            try{com.lenerd46.spotifyplus.hooks.ThemeHook.onPlayerState(state);}catch(Throwable ignored){}
        }
        if(!enabled)return;
        Utils.playerState=state;
        if(started){
            try{
                dispatchServicesIfNew(state);
                if(DISPATCH_GATE.shouldDispatchApi2Theme(snap))ThemeHook.onPlayerState(state);
                if(appForeground)NowPlayingUITarget.refresh();
            }catch(Throwable e){Log.e("SpotifyPlus:API2","Could not publish player state",e);}
            scheduleRefresh(computeRefreshDelayMs(appForeground,snap,token.isEmpty()));
        }
    }

    public static boolean isGeniusBridgeKey(String key){
        return GENIUS_BRIDGE_STATUS_KEY.equals(key)||GENIUS_BRIDGE_CONFIG_KEY.equals(key);
    }

    public static boolean isAuthorizedGeniusBridgeScript(String scriptId){
        if(scriptId==null||scriptId.isEmpty())return false;
        return scriptId.startsWith(StorageBackupHelper.SUITE_PREFIX)
                ||"com.lenerd.beautifullyrics".equals(scriptId)
                ||StorageBackupHelper.SETTINGS_SCRIPT_ID.equals(scriptId);
    }

    /**
     * Read-only Genius bridge matching {@code readGeniusBridgeStatus} in
     * {@code extensions/local-suite/shared/genius-meaning.mjs}.
     * Never logs the Client Access Token and only surfaces it when Genius is enabled.
     */
    public static JSONObject readGeniusBridgeStatus(Context context){
        return readGeniusBridgeStatus(context,false);
    }

    public static JSONObject readGeniusBridgeStatus(Context context,boolean includeToken){
        try{
            return new JSONObject(readGeniusBridgeStatusJson(context,includeToken).toString());
        }catch(Exception ignored){
            return new JSONObject();
        }
    }

    static com.google.gson.JsonObject readGeniusBridgeStatusJson(Context context,boolean includeToken){
        if(context==null)return unavailableGeniusBridgeJson(includeToken);
        try{
            SharedPreferences appPrefs=context.getSharedPreferences("SpotifyPlus",Context.MODE_PRIVATE);
            com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore.SHARED.ensurePrivateDirectory(context);
            SharedPreferences authPrefs=com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore.authPrefs(context);
            return readGeniusBridgeStatusJson(appPrefs,authPrefs,
                    com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore.SHARED,includeToken);
        }catch(Throwable ignored){
            return unavailableGeniusBridgeJson(includeToken);
        }
    }

    static com.google.gson.JsonObject readGeniusBridgeStatusJson(
            SharedPreferences appPrefs,
            SharedPreferences authPrefs,
            com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore store,
            boolean includeToken
    ){
        com.google.gson.JsonObject out=new com.google.gson.JsonObject();
        try{
            boolean geniusEnabled=com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.isEnabled(appPrefs);
            String savedToken=store==null||authPrefs==null?null:store.loadGeniusToken(authPrefs);
            boolean hasToken=savedToken!=null&&!savedToken.isEmpty();
            out.addProperty("available",true);
            out.addProperty("enabled",geniusEnabled);
            out.addProperty("hasToken",hasToken);
            if(includeToken)out.addProperty("token",geniusEnabled&&hasToken?savedToken:"");
            return out;
        }catch(Exception ignored){
            return unavailableGeniusBridgeJson(includeToken);
        }
    }

    private static com.google.gson.JsonObject unavailableGeniusBridgeJson(boolean includeToken){
        com.google.gson.JsonObject out=new com.google.gson.JsonObject();
        out.addProperty("available",false);
        out.addProperty("enabled",false);
        out.addProperty("hasToken",false);
        if(includeToken)out.addProperty("token","");
        return out;
    }

    public static String handleGeniusBridgeStorageGet(Context context,String scriptId,String key){
        if(!isAuthorizedGeniusBridgeScript(scriptId)||!isGeniusBridgeKey(key))return null;
        return readGeniusBridgeStatusJson(context,GENIUS_BRIDGE_CONFIG_KEY.equals(key)).toString();
    }

    static String handleGeniusBridgeStorageGet(
            SharedPreferences appPrefs,
            SharedPreferences authPrefs,
            com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore store,
            String scriptId,
            String key
    ){
        if(!isAuthorizedGeniusBridgeScript(scriptId)||!isGeniusBridgeKey(key))return null;
        return readGeniusBridgeStatusJson(appPrefs,authPrefs,store,GENIUS_BRIDGE_CONFIG_KEY.equals(key)).toString();
    }

    private static final class GeniusBridgeStorageHook extends StorageHook{
        @Override
        public Object handle(String command,Object[] args){
            if(args!=null&&args.length>=2&&args[0] instanceof String scriptId&&args[1] instanceof String key){
                if(isGeniusBridgeKey(key)){
                    if("get".equals(command))return handleGeniusBridgeStorageGet(currentActivity,scriptId,key);
                    // Strictly read-only bridge: disallow set/remove from extension JS.
                    return null;
                }
                if(ListenBrainzBridge.isListenBrainzKey(key)){
                    Context ctx=currentActivity!=null?currentActivity:References.currentActivity;
                    Object rawValue=args.length>=3?args[2]:null;
                    return ListenBrainzBridge.SHARED.handle(ctx,command,scriptId,key,rawValue);
                }
            }
            return super.handle(command,args);
        }
    }
}
