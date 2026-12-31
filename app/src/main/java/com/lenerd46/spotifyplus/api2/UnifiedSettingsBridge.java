package com.lenerd46.spotifyplus.api2;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import com.lenerd46.spotifyplus.features.AppearanceController;
import com.lenerd46.spotifyplus.features.AppearanceProfiles;
import com.lenerd46.spotifyplus.features.LayoutPreferences;
import com.lenerd46.spotifyplus.features.LayoutProfiles;
import com.lenerd46.spotifyplus.hooks.RemoveCreateButtonHook;
import org.json.JSONObject;
import com.lenerd46.spotifyplus.theme.GlassThemeTint;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import com.lenerd46.spotifyplus.theme.UnifiedThemeStore;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Narrow built-in Settings bridge. Native preference owners remain authoritative. */
public final class UnifiedSettingsBridge {
    public static final String SETTINGS_ID = "com.lenerd.settings";
    public static final String PREFIX = "@unified/";
    private static final AtomicLong contextRevision = new AtomicLong(1L);
    private static final AtomicBoolean revisionListenersRegistered = new AtomicBoolean(false);
    private static final Object RESULT_LOCK = new Object();
    private static volatile String lastResult = "{}";
    private static long lastResultSeq = 0L;
    private static java.lang.ref.WeakReference<Activity> pendingActivity = new java.lang.ref.WeakReference<>(null);
    private static String pendingPage;

    public static synchronized boolean selectNativeChild(Activity activity, String page) {
        if (activity == null || !isNativeChildPage(page)) return false;
        pendingActivity = new java.lang.ref.WeakReference<>(activity);
        pendingPage = page;
        return true;
    }

    static boolean isNativeChildPage(String page) {
        return page != null && Set.of("theme", "extensions", "developer", "ui-order", "backup", "about").contains(page);
    }

    private static synchronized String takeNativeChild(Activity activity) throws Exception {
        String page = pendingActivity.get() == activity ? pendingPage : null;
        pendingPage = null;
        pendingActivity.clear();
        return new JSONObject().put("page", page == null ? "extensions" : page).toString();
    }
    private UnifiedSettingsBridge() {}

    public static boolean authorized(String scriptId, String key) {
        return SETTINGS_ID.equals(scriptId) && key != null && key.startsWith(PREFIX);
    }

    private static void ensureRevisionListenersRegistered() {
        if (revisionListenersRegistered.compareAndSet(false, true)) {
            com.lenerd46.spotifyplus.hooks.ThemeHook.addPaletteListener(UnifiedSettingsBridge::bumpContextRevision);
            AppearanceController.addListener(UnifiedSettingsBridge::bumpContextRevision);
        }
    }

    static void bumpContextRevision() {
        contextRevision.incrementAndGet();
    }

    static String contextRevisionKey(int widthDp, float fontScale) {
        return contextRevision.get() + ":" + widthDp + ":" + Float.floatToRawIntBits(fontScale);
    }

    private static String contextRevisionKey(Activity activity) {
        ensureRevisionListenersRegistered();
        var cfg = activity.getResources().getConfiguration();
        return contextRevisionKey(cfg.screenWidthDp, cfg.fontScale);
    }

    private static String buildResultJson(String token, boolean ok, boolean pending, String status, String message) {
        com.google.gson.JsonObject out = new com.google.gson.JsonObject();
        out.addProperty("token", token == null ? "" : token);
        out.addProperty("ok", ok);
        out.addProperty("pending", pending);
        out.addProperty("status", status);
        out.addProperty("message", message == null ? "" : message);
        return out.toString();
    }

    static String getLastResultForTest() {
        synchronized (RESULT_LOCK) {
            return lastResult;
        }
    }

    static void resetResultForTest() {
        synchronized (RESULT_LOCK) {
            lastResult = "{}";
            lastResultSeq = 0L;
        }
    }

    static Future<UnifiedThemeStore.CommitResult> handleThemeSet(
            String token,
            UnifiedThemeStore.State next,
            UnifiedThemeStore.AtomicByteWriter writer,
            Runnable publishInMemory,
            Consumer<UnifiedThemeStore.State> prefsWriter,
            Consumer<UnifiedThemeStore.CommitResult> onUiCallback,
            Executor callbackExecutor
    ) {
        final long opSeq;
        synchronized (RESULT_LOCK) {
            opSeq = ++lastResultSeq;
            lastResult = buildResultJson(token, false, true, "pending", "Saving theme...");
        }
        return UnifiedThemeStore.saveAsync(
                next,
                writer,
                publishInMemory,
                prefsWriter,
                result -> {
                    synchronized (RESULT_LOCK) {
                        if (opSeq == lastResultSeq) {
                            if (result.committed) {
                                lastResult = buildResultJson(token, true, false, "saved", "Theme saved");
                            } else {
                                lastResult = buildResultJson(token, false, false, "failed", result.errorMessage);
                            }
                        }
                    }
                    if (onUiCallback != null) {
                        if (callbackExecutor != null) {
                            callbackExecutor.execute(() -> onUiCallback.accept(result));
                        } else {
                            onUiCallback.accept(result);
                        }
                    }
                },
                null
        );
    }

    public static synchronized String get(Activity activity, String scriptId, String key) {
        if (!authorized(scriptId,key) || activity == null) return null;
        try {
            return switch (key) {
                case "@unified/native-child" -> takeNativeChild(activity);
                case "@unified/context-rev" -> new JSONObject()
                        .put("rev", contextRevisionKey(activity)).toString();
                case "@unified/context" -> new JSONObject()
                        .put("width",activity.getResources().getConfiguration().screenWidthDp)
                        .put("fontScale",activity.getResources().getConfiguration().fontScale)
                        .put("rev", contextRevisionKey(activity))
                        .put("palette",palette()).toString();
                case "@unified/layout" -> new JSONObject(LayoutProfiles.write(LayoutPreferences.load(activity)))
                        .put("editable", LayoutPreferences.editable(activity)).toString();
                case "@unified/appearance" -> new JSONObject(appearanceValues(activity)).toString();
                case "@unified/theme" -> com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadCachedApi2Json(activity);
                case "@unified/result" -> {
                    synchronized (RESULT_LOCK) {
                        yield lastResult;
                    }
                }
                default -> null;
            };
        } catch (Exception ignored) { return null; }
    }

    public static synchronized void set(Activity activity, String scriptId, String key, Object value) {
        if (!authorized(scriptId,key) || activity == null) return;
        String token = "";
        boolean ok = false;
        String message = "Unsupported settings operation";
        try {
            JSONObject request = new JSONObject(String.valueOf(value));
            token = request.getString("token");
            switch (key) {
                case "@unified/layout" -> {
                    LayoutProfiles.Profile expected = layout(request.getJSONObject("expected"));
                    LayoutProfiles.Profile next = layout(request.getJSONObject("draft"));
                    synchronized (LayoutPreferences.class) {
                    if (!LayoutPreferences.load(activity).equals(expected))
                        throw new IllegalStateException("Layout settings changed. Reopen the editor.");
                    ok = LayoutPreferences.save(activity,next);
                    }
                    message = ok ? "Layout saved" : "Layout could not be saved";
                }
                case "@unified/appearance" -> {
                    JSONObject expected = request.getJSONObject("expected");
                    JSONObject patch = request.getJSONObject("patch");
                    if (!AppearanceController.isInitialized()) throw new IllegalStateException("Appearance is still starting");
                    Map<String,Object> before = appearanceValues(activity);
                    if (!before.equals(asMap(expected))) throw new IllegalStateException("Appearance changed. Reopen the editor.");
                    Map<String,Object> updates = asMap(patch);
                    for (var entry : updates.entrySet()) {
                        if (!validAppearanceValue(entry.getKey(),entry.getValue()))
                            throw new IllegalArgumentException("Invalid appearance setting");
                    }
                    // A native editor or restore must not be overwritten by a stale extension draft.
                    synchronized (AppearanceController.class) {
                        if (!before.equals(appearanceValues(activity)))
                            throw new IllegalStateException("Appearance changed. Reopen the editor.");
                        long id = AppearanceController.beginPreviewIfIdle();
                        if (id == 0) throw new IllegalStateException("Close the other appearance editor first.");
                        try {
                            for (var entry : updates.entrySet())
                                if (!AppearanceController.updatePreview(id, entry.getKey(), entry.getValue()))
                                    throw new IllegalStateException("Appearance preview ended");
                            ok = AppearanceController.applyPreview(id);
                            if (ok) bumpContextRevision();
                            message = ok ? "Appearance saved" : "Appearance could not be saved";
                        } finally { AppearanceController.cancelPreview(id); }
                    }
                }
                case "@unified/open" -> {
                    String page = request.getString("page");
                    ok = RemoveCreateButtonHook.openNativeSettings(activity,page);
                    message = ok ? "Opening native settings" : "Native settings unavailable";
                }
                case "@unified/theme" -> {
                    JSONObject payload = request.optJSONObject("config");
                    if (payload == null) throw new IllegalArgumentException("Missing theme configuration");
                    UnifiedThemeStore.State next = UnifiedThemeStore.fromApi2Json(payload);
                    SharedPreferences prefs = activity.getSharedPreferences(UnifiedThemeStore.PREFS_NAME, Context.MODE_PRIVATE);
                    File jsonFile = new File(activity.getFilesDir(), UnifiedThemeStore.THEME_JSON_NAME);
                    handleThemeSet(
                            token,
                            next,
                            UnifiedThemeStore.fileWriter(jsonFile),
                            null,
                            state -> UnifiedThemeStore.writeToPrefs(prefs, state),
                            result -> {
                                if (result.committed) {
                                    com.lenerd46.spotifyplus.hooks.ThemeHook.syncFromUnified(next, null, result.revision);
                                    com.lenerd46.spotifyplus.hooks.ThemeHook.syncApi2FromUnifiedStore(next, result.revision);
                                    bumpContextRevision();
                                }
                            },
                            UnifiedThemeStore.mainThreadExecutor()
                    );
                    return;
                }
                default -> { }
            }
        } catch (Exception error) { message = error.getMessage() == null ? "Settings operation failed" : error.getMessage(); }
        synchronized (RESULT_LOCK) {
            lastResultSeq++;
            lastResult = buildResultJson(token, ok, false, ok ? "saved" : "failed", message);
        }
    }

    private static JSONObject palette() throws Exception {
        var config = AppearanceController.getActiveConfig();
        int[] base = com.lenerd46.spotifyplus.hooks.ThemeHook.settingsPalette();
        int background = base[0];
        int surface = base[1];
        int accent = base[3];
        int pressed = ThemeContrast.blend(surface, 0xffffffff, 0.08f) | 0xff000000;
        int border = GlassThemeTint.subtleBorder(surface, accent, config.highContrast());
        int text = ThemeContrast.ensure(base[2], surface, 0xffffffff, config.highContrast() ? 7 : 4.5);
        int secondary = ThemeContrast.ensure(com.lenerd46.spotifyplus.hooks.ThemeHook.activeSubduedText(), surface, 0xffffffff, config.highContrast() ? 7 : 4.5);
        return new JSONObject().put("background", hex(background)).put("surface", hex(surface))
                .put("pressed", hex(pressed)).put("border", hex(border)).put("text", hex(text))
                .put("secondary", hex(secondary)).put("accent", hex(accent));
    }

    private static String hex(int color) {
        return String.format(java.util.Locale.ROOT,"#%06x",color & 0xffffff);
    }
    private static Map<String,Object> appearanceValues(Context context) {
        Map<String,Object> result = new LinkedHashMap<>();
        Map<String,?> values = context.getSharedPreferences(AppearanceController.STORE,Context.MODE_PRIVATE).getAll();
        for (String key : AppearanceProfiles.KEYS) {
            Object value = values.get(key);
            if (value instanceof String || value instanceof Boolean || value instanceof Integer)
                result.put(key,value);
        }
        return result;
    }

    private static Map<String,Object> asMap(JSONObject object) throws Exception {
        Map<String,Object> values = new LinkedHashMap<>();
        for (var keys = object.keys(); keys.hasNext();) {
            String key = keys.next();
            Object value = object.get(key);
            values.put(key,value == JSONObject.NULL ? null : value);
        }
        return values;
    }

    static LayoutProfiles.Profile layout(JSONObject object) throws Exception {
        if (object.optInt("schema_version",0) != LayoutProfiles.SCHEMA_VERSION)
            throw new IllegalArgumentException("Unsupported layout schema");
        String density = object.getString("density"), width = object.getString("width");
        if (!Set.of("compact","comfortable","spacious").contains(density) || !Set.of("adaptive","full").contains(width))
            throw new IllegalArgumentException("Invalid layout choice");
        return LayoutProfiles.read(Map.of("density",density,"width",width));
    }

    static boolean validAppearanceValue(String key, Object value) {
        if (!AppearanceProfiles.KEYS.contains(key)) return false;
        if (value == null) return true;
        return switch (key) {
            case "enabled","headers","player","menus","cards","amoled_enabled" -> value instanceof Boolean;
            case "glass_style" -> value instanceof String style && AppearanceProfiles.Style.parse(style).key().equals(style);
            case "preset" -> value instanceof String && Set.of("performance","balanced","quality").contains(value);
            case "contrast_mode" -> value instanceof String && Set.of("system","normal","high").contains(value);
            case "reduced_transparency_mode","reduced_motion_mode" -> value instanceof String && Set.of("system","on","off").contains(value);
            case "override_blur_level" -> value instanceof Integer i && i >= 0 && i <= 3;
            case "intensity","override_glass_intensity" -> value instanceof Integer i && i >= 0 && i <= 100;
            case "override_scrim_opacity" -> value instanceof Integer i && i >= 0 && i <= 255;
            case "override_capture_interval_ms" -> value instanceof Integer i && (i == 0 || (i >= 100 && i <= 2000));
            case "override_artwork_gradients","override_background_motion" -> value instanceof Integer && Set.of(0,1).contains(value);
            default -> false;
        };
    }
}



