package com.lenerd46.spotifyplus;

import android.app.Activity;
import android.app.Application;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.content.res.XModuleResources;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.android.material.button.MaterialButton;
import com.lenerd46.spotifyplus.hooks.*;
import com.lenerd46.spotifyplus.scripting.ScriptManager;
//import com.yausername.youtubedl_android.YoutubeDL;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_InitPackageResources;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import org.luckypray.dexkit.DexKitBridge;

import java.io.*;
import java.lang.ref.WeakReference;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class XposedLoader implements IXposedHookLoadPackage, IXposedHookZygoteInit, IXposedHookInitPackageResources {
    static {
        System.loadLibrary("dexkit");
    }

    private DexKitBridge bridge;
    private String modulePath = null;
    private static final String MODULE_VERSION = BuildConfig.VERSION_NAME;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!lpparam.packageName.equals("com.spotify.music"))
            return;
        XposedBridge.log("[SpotifyPlus] Loading SpotifyPlus v" + MODULE_VERSION);

        if (bridge == null) {
            StartupDiagnostics.initialize("DexKit bridge", () -> bridge = DexKitBridge.create(lpparam.appInfo.sourceDir));
        }

        StartupDiagnostics.initialize("Spotify user hook", () -> SpotifyUserHook.init(lpparam.classLoader));
        StartupDiagnostics.initialize("Now-playing heart hook", () -> new NowPlayingHeartHook().init(lpparam, bridge));

        final java.util.concurrent.atomic.AtomicBoolean deferredHooksScheduled = new java.util.concurrent.atomic.AtomicBoolean(false);
        final Runnable[] deferredHooksAction = new Runnable[1];
        StartupDiagnostics.initialize("Activity resume hook", () -> XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Activity activity = (Activity) param.thisObject;
                References.currentActivity = activity;
                Runnable deferred = deferredHooksAction[0];
                if (deferred != null && deferredHooksScheduled.compareAndSet(false, true)) {
                    new Handler(Looper.getMainLooper()).post(deferred);
                }
            }
        }));

        StartupDiagnostics.initialize("Activity cleanup hook", () -> XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                com.lenerd46.spotifyplus.hooks.LyricsFilePicker.destroyed(activity);
                if (References.currentActivity == activity) References.currentActivity = null;
                if (com.lenerd.spotifyplus.module.SpotifyHook.currentActivity == activity)
                    com.lenerd.spotifyplus.module.SpotifyHook.currentActivity = null;
            }
        }));

        StartupDiagnostics.initialize("Activity result hook", () -> XposedHelpers.findAndHookMethod(Activity.class, "onActivityResult", int.class, int.class, Intent.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        int requestCode = (int) param.args[0];
                        Intent data = (Intent) param.args[2];
                        if (com.lenerd46.spotifyplus.hooks.LyricsFilePicker.onActivityResult(
                                (Activity) param.thisObject, requestCode, (int) param.args[1], data)) return;
                        if (com.lenerd46.spotifyplus.hooks.LocalLyricsAlignment.onActivityResult(
                                (Activity) param.thisObject, requestCode, (int) param.args[1], data)) return;

                        if (requestCode == 9072022 && data != null) {
                            Uri tree = data.getData();
                            ContentResolver content = ((Activity) param.thisObject).getContentResolver();
                            content.takePersistableUriPermission(tree,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

                            SharedPreferences prefs = ((Activity) param.thisObject).getSharedPreferences("SpotifyPlus",
                                    Context.MODE_PRIVATE);
                            prefs.edit().putString("scripts_directory", tree.toString()).apply();
                        }
                    }
                }));

        final boolean[] startupInitialized = {false};
        StartupDiagnostics.initialize("Startup page hook", () -> XposedHelpers.findAndHookMethod(Activity.class, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Activity activity = (Activity) param.thisObject;
                Typeface beautifulFont = References.beautifulFont.get();

                if (beautifulFont == null) {
                    try {
                        Resources resources = References.modResources != null
                                ? References.modResources
                                : XModuleResources.createInstance(modulePath, null);
                        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
                        String fontPref = prefs.getString("lyrics_font", "default");
                        String assetPath;
                        if ("spotify".equals(fontPref)) {
                            assetPath = "fonts/spotifymix-medium.ttf";
                        } else if ("apple".equals(fontPref)) {
                            assetPath = "fonts/sf-pro-display-bold.ttf";
                        } else {
                            assetPath = "fonts/lyrics_medium.ttf";
                        }
                        beautifulFont = Typeface.createFromAsset(resources.getAssets(), assetPath);
                        References.setBeautifulFont(beautifulFont);
                        XposedBridge.log("[SpotifyPlus] Successfully loaded font (" + fontPref + ")!");
                    } catch (Throwable t) {
                        XposedBridge.log("[SpotifyPlus] Failed to load font (error)");
                        XposedBridge.log(t);
                    }
                }

                if (startupInitialized[0]) {
                    return;
                }
                startupInitialized[0] = true;

                try {
                    navigateToStartupPage(activity);
                } catch (Throwable error) {
                    StartupDiagnostics.recordRuntimeFailure("Startup page navigation", error);
                }

                // Compatibility builds use the fork-specific update link in Settings → About.
            }
        }));

        StartupDiagnostics.initialize("Application attach hook", () -> XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Context context = (Context) param.args[0];
                StartupDiagnostics.initialize("Lyrics credentials", () ->
                        com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.initializeCredentials(context));

                StartupDiagnostics.initialize("Runtime cache directory", () -> {
                    File outDir = new File(context.getCodeCacheDir(), "spotifyplus-libs");
                    if (!outDir.exists() && !outDir.mkdirs())
                        throw new IllegalStateException("Failed to create cache directory");
                });

                StartupDiagnostics.initialize("Settings overlay", () -> SpotifyBottomSheet.initialize(bridge, lpparam.classLoader));
                StartupDiagnostics.initialize("Spotify Plus settings", () -> new RemoveCreateButtonHook(context).init(lpparam, bridge));
                StartupDiagnostics.initialize("Network hooks", () -> new NetworkHook(context).init(lpparam, bridge));
                StartupDiagnostics.initialize("Theme", () -> new ThemeHook((Application) param.thisObject).init(lpparam, bridge));
                StartupDiagnostics.initialize("Glass styling", () -> new GlassStyleHook(context).init(lpparam, bridge));
                StartupDiagnostics.initialize("Extension host", () -> com.lenerd46.spotifyplus.api2.Api2Runtime.initialize(context, lpparam.classLoader, bridge, modulePath));
                com.lenerd46.spotifyplus.api2.Api2Runtime.registerDexKitBridge(bridge, () -> bridge = null);
                StartupDiagnostics.initialize("Early player state capture", () -> XposedHelpers.findAndHookMethod(
                        "com.spotify.player.model.AutoValue_PlayerState$Builder",
                        lpparam.classLoader,
                        "build",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam p) {
                                Object state = p.getResult();
                                if (state != null) {
                                    References.playerState = new WeakReference<>(state);
                                }
                            }
                        }
                ));
                StartupDiagnostics.initialize("Share link sanitizer", () -> com.lenerd46.spotifyplus.hooks.ShareLinkSanitizerHook.install(lpparam));

                // Defer non-initial-frame hooks until after the first Activity resume frame
                // (or 3s fallback for headless background starts) so cold start paints Home immediately.
                deferredHooksAction[0] = () -> {
                    try {
                        new Thread(() -> StartupDiagnostics.initialize("Cache cleanup", () -> cleanUpCache(context)), "SpotifyPlus-CacheCleanup").start();
                        SharedPreferences prefs = context.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
                        String scriptDir = prefs.getString("scripts_directory", null);
                        if (scriptDir != null && !scriptDir.isBlank()) {
                            StartupDiagnostics.initialize("Extension settings", () -> ScriptManager.getInstance().init(context, lpparam.classLoader));
                        }
                        StartupDiagnostics.initialize("Beautiful Lyrics", () -> new BeautifulLyricsHook().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Lyrics gradient", () -> new NowPlayingLyricsGradientHook().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Now-playing view", () -> new NowPlayingViewHook(context).init(lpparam, bridge));
                        StartupDiagnostics.initialize("Last.fm", () -> new LastFmHook().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Context menu", () -> new ContextMenu_AddButton().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Animated artwork", () -> new AnimatedAlbumArtwork().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Context menu compatibility", () -> new NewContextMenuHook().init(lpparam, bridge));
                        StartupDiagnostics.initialize("Sleep timer", () -> new SleepTimerHook(context).init(lpparam, bridge));
                        StartupDiagnostics.initialize("Private session", () -> new PrivateSessionHook(context).init(lpparam, bridge));
                        StartupDiagnostics.initialize("Playback history", () -> new com.lenerd46.spotifyplus.hooks.PlaybackHistoryHook(context).init(lpparam, bridge));
                    } finally {
                        com.lenerd46.spotifyplus.api2.Api2Runtime.markXposedDeferredHooksComplete();
                    }
                };
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    Runnable deferred = deferredHooksAction[0];
                    if (deferred != null && deferredHooksScheduled.compareAndSet(false, true)) {
                        deferred.run();
                    }
                }, 3000L);
            }
        }));
    }

    @Override
    public void initZygote(StartupParam startupParam) throws Throwable {
        modulePath = startupParam.modulePath;
    }

    private void navigateToStartupPage(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        String page = prefs.getString("startup_page", "HOME");

        Intent intent = new Intent();
        intent.setAction(Intent.ACTION_VIEW);
        intent.setPackage("com.spotify.music");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        switch (page) {
            case "HOME":
                intent.setData(Uri.parse("spotify:home"));
                break;

            case "SEARCH":
                intent.setData(Uri.parse("spotify:search"));
                break;

            case "EXPLORE":
                intent.setData(Uri.parse("spotify:find"));
                break;

            case "LIBRARY":
                intent.setData(Uri.parse("spotify:collection"));
                break;
        }

        activity.startActivity(intent);
    }

    public boolean hasInternet(Context ctx) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null)
                return false;

            if (android.os.Build.VERSION.SDK_INT >= 23) {
                android.net.Network nw = cm.getActiveNetwork();
                if (nw == null)
                    return false;
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(nw);
                if (caps == null)
                    return false;
                // INTERNET = can reach the internet, VALIDATED = actually has connectivity (not
                // just a Wi‑Fi w/o backhaul)
                return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            } else {
                @SuppressWarnings("deprecation")
                android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                @SuppressWarnings("deprecation")
                boolean connected = (ni != null && ni.isConnected());
                return connected;
            }
        } catch (Throwable t) {
            // Never crash due to OEM weirdness
            de.robv.android.xposed.XposedBridge.log("[SpotifyPlus] hasInternet() failed: " + t);
            return false;
        }
    }

    private void cleanUpCache(Context context) {
        File[] files = context.getCacheDir().listFiles();

        for (File file : files) {
            if (file.getName().endsWith(".apk")) {
                file.delete();
            }
        }
    }

    private static final int COLOR_BACKGROUND_PRIMARY = 0xFF000000;
    private static final int COLOR_BACKGROUND_SECONDARY = 0xFF121212;
    private static final int COLOR_ACCENT = 0xFF1ED760;
    private static final int COLOR_ACCENT_PRESSED = 0xFF1ABC54;

    @Override
    public void handleInitPackageResources(XC_InitPackageResources.InitPackageResourcesParam resparam)
            throws Throwable {
        if (!"com.spotify.music".equals(resparam.packageName)) {
            return;
        }

        References.modResources = XModuleResources.createInstance(modulePath, resparam.res);
        References.xresources = resparam.res;

        // final int primaryBackground = 0xFF000000; // AMOLED black
        // final int secondaryBackground = 0xFF121212; // elevated cards / surfaces
        // final int accentColor = 0xFF1ED760; // Spotify green
        // final int accentPressed = 0xFF1ABC54; // darker pressed green
        //
        // final boolean overridePlayerGradientColor = true;
        //
        // // Main background color
        // replaceColor(resparam, "gray_7", primaryBackground);
        // replaceColor(resparam, "gray_10", primaryBackground);
        // replaceColor(resparam, "dark_base_background_base", primaryBackground);
        // replaceColor(resparam, "dark_base_background_elevated_base",
        // primaryBackground);
        // replaceColor(resparam, "sthlm_blk", primaryBackground);
        // replaceColor(resparam, "sthlm_blk_grad_start", primaryBackground);
        // replaceColor(resparam, "image_placeholder_color", primaryBackground);
        //
        // // Player gradient:
        // // ReVanced skips bg_gradient_start_color unless overridePlayerGradientColor
        // is enabled,
        // // but always themes the end color.
        // if (overridePlayerGradientColor) {
        // replaceColor(resparam, "bg_gradient_start_color", primaryBackground);
        // }
        // replaceColor(resparam, "bg_gradient_end_color", primaryBackground);
        //
        // // Secondary background color
        // replaceColor(resparam, "gray_15", secondaryBackground);
        // replaceColor(resparam, "track_credits_card_bg", secondaryBackground);
        // replaceColor(resparam, "benefit_list_default_color", secondaryBackground);
        // replaceColor(resparam, "merch_card_background", secondaryBackground);
        // replaceColor(resparam, "opacity_white_10", secondaryBackground);
        // replaceColor(resparam, "dark_base_background_tinted_highlight",
        // secondaryBackground);
        //
        // // Accent color
        // replaceColor(resparam, "dark_brightaccent_background_base", accentColor);
        // replaceColor(resparam, "dark_base_text_brightaccent", accentColor);
        // replaceColor(resparam, "green_light", accentColor);
        // replaceColor(resparam, "spotify_green_157", accentColor);
        //
        // // Pressed accent color
        // replaceColor(resparam, "dark_brightaccent_background_press", accentPressed);
        //
        // XposedBridge.log("[SpotifyPlus] Custom theme resources applied");
    }

    private void replaceColor(XC_InitPackageResources.InitPackageResourcesParam resparam, String name, int color) {
        try {
            resparam.res.setReplacement("com.spotify.music", "color", name, color);
            XposedBridge.log("[SpotifyPlus] Replaced color resource: " + name);
        } catch (Throwable t) {
            XposedBridge.log("[SpotifyPlus] Failed to replace color resource: " + name);
            XposedBridge.log(t);
        }
    }

    private static void extractLibraries(String apkPath, File outDir) throws Exception {
        if(!outDir.exists() && !outDir.mkdirs()) throw new IllegalStateException("Failed to create cache directory");

        try(ZipFile zip = new ZipFile(apkPath)) {
            String abi = findBestAbi(zip);
            if(abi == null) throw new IllegalStateException("No compatible native libraries found");

            String prefix = "lib/" + abi + "/";
            Enumeration<? extends ZipEntry> entries = zip.entries();

            while(entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();

                if(entry.isDirectory() || !entry.getName().startsWith(prefix)) continue;

                String fileName = entry.getName().substring(prefix.length());
                if(fileName.isEmpty()) continue;

                File outFile = new File(outDir, fileName);

                try(InputStream in = zip.getInputStream(entry); FileOutputStream out = new FileOutputStream(outFile, false)) {
                    byte[] buffer = new byte[8192];
                    int read;

                    while((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }

                Log.d("SpotifyPlus", "Extracted native file: " + fileName);
            }
        }
    }

    private static String findBestAbi(ZipFile zip) {
        for(String abi : Build.SUPPORTED_ABIS) {
            String prefix = "lib/" + abi + "/";

            Enumeration<? extends ZipEntry> entries = zip.entries();
            while(entries.hasMoreElements()) {
                if(entries.nextElement().getName().startsWith(prefix)) return abi;
            }
        }

        return null;
    }

    private static void loadNativeLibraries(File dir) {
        loadIfExists(dir, "libandroid-support.so");

        loadIfExists(dir, "libpython.so");

        loadIfExists(dir, "libavutil.so.59");
        loadIfExists(dir, "libswresample.so.5");
        loadIfExists(dir, "libswscale.so.8");
        loadIfExists(dir, "libavcodec.so.61");
        loadIfExists(dir, "libavformat.so.61");
        loadIfExists(dir, "libavfilter.so.10");
        loadIfExists(dir, "libavdevice.so.61");

        loadIfExists(dir, "libffmpeg.so");
    }

    private static void loadIfExists(File dir, String name) {
        File file = new File(dir, name);

        if(!file.exists()) {
            Log.d("SpotifyPlus", "Native library does not exist: " + name);
            return;
        }

        Log.d("SpotifyPlus", "Loading native library: " + file.getAbsolutePath());
        System.load(file.getAbsolutePath());
    }

    private static void extractAndLoad(String apkPath, File outDir, String libName) throws Exception {
        ZipEntry entry = findBestLibEntry(apkPath, libName);
        if (entry == null) {
            Log.d("SpotifyPlus", "Library not found in APK, skipping: " + libName);
            return;
        }

        File outFile = new File(outDir, libName);
        extractEntry(apkPath, entry, outFile);
        Log.d("SpotifyPlus", "Loading " + outFile.getAbsolutePath());
        System.load(outFile.getAbsolutePath());
    }

    private static ZipEntry findBestLibEntry(String apkPath, String libName) throws Exception {
        try (ZipFile zip = new ZipFile(apkPath)) {
            for (String abi : Build.SUPPORTED_ABIS) {
                ZipEntry entry = zip.getEntry("lib/" + abi + "/" + libName);
                if (entry != null) return entry;
            }

            ZipEntry fallback = zip.getEntry("lib/arm64-v8a/" + libName);
            if (fallback != null) return fallback;

            fallback = zip.getEntry("lib/armeabi-v7a/" + libName);
            if (fallback != null) return fallback;

            fallback = zip.getEntry("lib/x86_64/" + libName);
            if (fallback != null) return fallback;

            fallback = zip.getEntry("lib/x86/" + libName);
            return fallback;
        }
    }

    private static void extractEntry(String apkPath, ZipEntry entry, File outFile) throws Exception {
        try (ZipFile zip = new ZipFile(apkPath); InputStream in = zip.getInputStream(entry); FileOutputStream out = new FileOutputStream(outFile, false)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.flush();
        }
    }

    public class LibraryContext extends ContextWrapper {
        private final ApplicationInfo applicationInfo;

        public LibraryContext(Context base, File nativeLibraryDir) {
            super(base);

            applicationInfo = new ApplicationInfo(base.getApplicationInfo());
            applicationInfo.nativeLibraryDir = nativeLibraryDir.getAbsolutePath();
        }

        @Override
        public ApplicationInfo getApplicationInfo() {
            return applicationInfo;
        }
    }
}
