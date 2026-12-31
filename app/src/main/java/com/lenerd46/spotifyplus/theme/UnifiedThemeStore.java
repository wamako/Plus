package com.lenerd46.spotifyplus.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Single source of truth for Spotify Plus Theme settings.
 * Unifies and migrates legacy {@code SpotifyPlus} SharedPreferences keys and API-2
 * {@code files/spotifyplus-theme.json} while preserving full {@code StorageBackupHelper}
 * backup/restore compatibility.
 */
public final class UnifiedThemeStore {
    public static final String PREFS_NAME = "SpotifyPlus";
    public static final String THEME_JSON_NAME = "spotifyplus-theme.json";
    public static final String SCHEMA_KEY = "theme_unified_schema_version";
    public static final int SCHEMA_VERSION = 1;

    // Canonical SharedPreferences keys (retaining legacy names for StorageBackupHelper compatibility)
    public static final String KEY_ENABLED = "theme_enabled";
    public static final String KEY_AUTO_THEME = "auto_theme";
    public static final String KEY_AUTO_STYLE = "auto_theme_mode";
    public static final String KEY_AUTO_FADE = "auto_theme_fade";
    public static final String KEY_SEED_COLOR = "theme_base";
    public static final String KEY_GENERATOR_STYLE = "generated_theme_mode";
    public static final String KEY_PALETTE_SAVED = "theme_palette_saved";
    public static final String KEY_MANUAL_OVERRIDES = "theme_manual_overrides";
    public static final String KEY_MANUAL_OVERRIDE_SLOTS = "theme_manual_override_slots";

    /** Previous upstream API-2 light-lavender default background, used to detect untouched defaults. */
    private static final int UPSTREAM_LAVENDER_DEFAULT_BG = 0xFFF3EBFF;
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Gson COMPACT_GSON = new Gson();
    private static volatile Thread ioWorkerThread;
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            ioWorkerThread = Thread.currentThread();
            r.run();
        }, "SpotifyPlus-ThemeStore-IO");
        t.setDaemon(true);
        return t;
    });
    private static final Object CACHE_LOCK = new Object();
    private static final Object FILE_WRITE_LOCK = new Object();
    private static volatile CacheEntry cachedEntry;
    private static volatile State lastCommittedState;
    private static volatile File lastCommittedFile;
    private static final AtomicLong writeSeq = new AtomicLong(0L);
    private static volatile long completedWriteSeq = 0L;
    private static final AtomicInteger internalPrefWriteDepth = new AtomicInteger(0);
    private static SharedPreferences registeredPrefs;
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_LISTENER = (sp, key) -> {
        if (internalPrefWriteDepth.get() > 0 || !isThemePrefKey(key)) {
            return;
        }
        Object newValue = null;
        if (key != null && sp != null) {
            try {
                newValue = sp.getAll().get(key);
            } catch (Throwable ignored) {
                newValue = null;
            }
        }
        synchronized (CACHE_LOCK) {
            if (shouldInvalidateForPrefChange(key, newValue, cachedEntry, completedWriteSeq)) {
                cachedEntry = null;
            }
        }
    };

    static boolean shouldInvalidateForPrefChange(String key, Object newValue, CacheEntry entry, long completedSeq) {
        if (!isThemePrefKey(key)) return false;
        if (entry == null) return false;
        if (completedSeq < entry.seq) return false;
        if (key == null) return true;
        Map<String, Object> expected = toLegacyMap(entry.state);
        if (expected.containsKey(key) && Objects.equals(expected.get(key), newValue)) {
            return false;
        }
        return true;
    }

    static boolean shouldInvalidateForPrefChangeForTest(
            String key, Object newValue, State cachedState, long entrySeq, long completedSeq
    ) {
        CacheEntry entry = cachedState == null ? null : new CacheEntry(null, cachedState, "", entrySeq, null);
        return shouldInvalidateForPrefChange(key, newValue, entry, completedSeq);
    }

    private static final class DiskStamp {
        final boolean exists;
        final long length;
        final long lastModifiedMillis;

        DiskStamp(boolean exists, long length, long lastModifiedMillis) {
            this.exists = exists;
            this.length = length;
            this.lastModifiedMillis = lastModifiedMillis;
        }

        static DiskStamp of(File file) {
            if (file == null || !file.isFile()) {
                return new DiskStamp(false, 0L, 0L);
            }
            long len = file.length();
            long mtime;
            try {
                mtime = Files.getLastModifiedTime(file.toPath()).toMillis();
            } catch (Throwable ignored) {
                mtime = file.lastModified();
            }
            return new DiskStamp(true, len, mtime);
        }

        boolean matches(File file) {
            DiskStamp current = of(file);
            return this.exists == current.exists
                    && this.length == current.length
                    && this.lastModifiedMillis == current.lastModifiedMillis;
        }
    }

    private static final class CacheEntry {
        final File jsonFile;
        final State state;
        final String compactApi2Json;
        final long seq;
        volatile DiskStamp diskStamp;

        CacheEntry(File jsonFile, State state, String compactApi2Json, long seq, DiskStamp diskStamp) {
            this.jsonFile = jsonFile;
            this.state = state;
            this.compactApi2Json = compactApi2Json;
            this.seq = seq;
            this.diskStamp = diskStamp;
        }
    }

    public static final class State {
        public final boolean enabled;
        public final boolean autoTheme;
        public final ThemePaletteGenerator.Style autoThemeStyle;
        public final boolean autoThemeFade;
        public final int seedColor;
        public final ThemePaletteGenerator.Style generatorStyle;
        public final boolean manualOverrides;
        public final double artworkBlend;
        public final Map<String, Integer> colors;
        public final Map<String, Integer> overrideSlots;

        public State(
                boolean enabled,
                boolean autoTheme,
                ThemePaletteGenerator.Style autoThemeStyle,
                boolean autoThemeFade,
                int seedColor,
                ThemePaletteGenerator.Style generatorStyle,
                boolean manualOverrides,
                double artworkBlend,
                Map<String, Integer> colors,
                Map<String, Integer> overrideSlots
        ) {
            this.enabled = enabled;
            this.autoTheme = autoTheme;
            this.autoThemeStyle = autoThemeStyle == null ? ThemePaletteGenerator.Style.NEUTRAL : autoThemeStyle;
            this.autoThemeFade = autoThemeFade;
            this.seedColor = seedColor | 0xFF000000;
            this.generatorStyle = generatorStyle == null ? ThemePaletteGenerator.Style.NEUTRAL : generatorStyle;
            this.artworkBlend = Double.isFinite(artworkBlend) ? Math.max(0.0, Math.min(1.0, artworkBlend)) : 0.18;

            Map<String, Integer> base = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
            if (colors != null) {
                for (Map.Entry<String, Integer> entry : colors.entrySet()) {
                    if (base.containsKey(entry.getKey()) && entry.getValue() != null) {
                        base.put(entry.getKey(), entry.getValue() | 0xFF000000);
                    }
                }
            }
            this.colors = Collections.unmodifiableMap(base);

            Map<String, Integer> overrides = new LinkedHashMap<>();
            if (overrideSlots != null) {
                for (Map.Entry<String, Integer> entry : overrideSlots.entrySet()) {
                    if (base.containsKey(entry.getKey()) && entry.getValue() != null) {
                        overrides.put(entry.getKey(), entry.getValue() | 0xFF000000);
                    }
                }
            }
            this.manualOverrides = manualOverrides || !overrides.isEmpty();
            this.overrideSlots = Collections.unmodifiableMap(overrides);
        }

        public Map<String, Integer> effectiveColors(Integer autoSeedColor) {
            return effectiveArtworkColors(autoSeedColor == null ? null : ArtworkColorExtractor.Swatches.single(autoSeedColor));
        }

        public Map<String, Integer> effectiveArtworkColors(ArtworkColorExtractor.Swatches autoSeedColor) {
            Map<String, Integer> resolved;
            boolean onAccentPinned = manualOverrides && overrideSlots.containsKey("onAccent");
            if (autoTheme && autoSeedColor != null) {
                resolved = new LinkedHashMap<>(ThemePaletteGenerator.generate(autoSeedColor, autoThemeStyle));
                if (manualOverrides && !overrideSlots.isEmpty()) {
                    ThemePaletteGenerator.mergeOverrides(resolved, overrideSlots);
                }
            } else {
                resolved = new LinkedHashMap<>(colors);
                if (manualOverrides && !overrideSlots.isEmpty()) {
                    ThemePaletteGenerator.mergeOverrides(resolved, overrideSlots);
                }
                ThemePaletteGenerator.ensureUnpinnedOnAccent(resolved, onAccentPinned);
            }
            return Collections.unmodifiableMap(resolved);
        }

        public State withoutManualOverrides() {
            Map<String, Integer> updatedColors = new LinkedHashMap<>(colors);
            Integer accent = updatedColors.get("accent");
            if (accent != null) {
                updatedColors.put("onAccent", ThemePaletteGenerator.readableOnAccent(accent));
            }
            return new State(
                    enabled, autoTheme, autoThemeStyle, autoThemeFade,
                    seedColor, generatorStyle, false, artworkBlend,
                    updatedColors, Collections.emptyMap()
            );
        }
    }

    private UnifiedThemeStore() {}

    public static State defaultState() {
        return new State(
                false,
                false,
                ThemePaletteGenerator.Style.NEUTRAL,
                true,
                ThemePaletteGenerator.DEFAULT_SEED,
                ThemePaletteGenerator.Style.NEUTRAL,
                false,
                0.18,
                ThemePaletteGenerator.defaultDarkColors(),
                Collections.emptyMap()
        );
    }

    /**
     * Pure-Java migration and reconciliation between legacy {@code SpotifyPlus} SharedPreferences
     * values and API-2 {@code spotifyplus-theme.json} (as org.json.JSONObject on Android).
     */
    public static State migrate(Map<String, ?> legacyPrefs, JSONObject api2Json) {
        return migrateJsonText(legacyPrefs, api2Json == null ? null : api2Json.toString());
    }

    /** Pure-Java migration accepting raw JSON text (JVM and Android compatible). */
    public static State migrateJsonText(Map<String, ?> legacyPrefs, String api2JsonText) {
        JsonObject parsed = parseJsonObject(api2JsonText);
        return migrateGson(legacyPrefs, parsed);
    }

    public static State migrateGson(Map<String, ?> legacyPrefs, JsonObject api2Json) {
        Map<String, ?> legacy = legacyPrefs == null ? Collections.emptyMap() : legacyPrefs;
        boolean alreadyUnified = intPref(legacy, SCHEMA_KEY, 0) >= SCHEMA_VERSION;

        boolean hasLegacy = hasLegacyThemeKeys(legacy);
        boolean hasApi2 = api2Json != null && api2Json.size() > 0;

        if (!hasLegacy && !hasApi2) {
            return defaultState();
        }

        State legacyState = hasLegacy ? fromLegacyMap(legacy) : null;
        State api2State = hasApi2 ? fromGsonObject(api2Json) : null;

        if (alreadyUnified) {
            if (api2State != null && legacyState != null) {
                return reconcileAlreadyUnified(legacyState, api2State, api2Json);
            }
            return api2State != null ? api2State : legacyState;
        }

        if (legacyState != null && api2State == null) {
            return normalizeActivatedAutoTheme(legacyState);
        }
        if (api2State != null && legacyState == null) {
            return normalizeActivatedAutoTheme(api2State);
        }

        // First-time migration when BOTH legacy Theme and API-2 Theme colors stores exist:
        boolean api2Customized = isApi2Customized(api2State);
        boolean legacyCustomized = legacyState.enabled || legacyState.autoTheme || boolPref(legacy, KEY_PALETTE_SAVED, false);

        if (api2Customized && !legacyCustomized) {
            return normalizeActivatedAutoTheme(api2State);
        }
        if (legacyCustomized && !api2Customized) {
            return normalizeActivatedAutoTheme(legacyState);
        }

        // Both have active or saved data: unify without dropping Auto Theme or Fade preferences.
        boolean autoTheme = api2State.autoTheme || legacyState.autoTheme;
        boolean enabled = api2State.enabled || legacyState.enabled || autoTheme;
        ThemePaletteGenerator.Style autoStyle = api2State.autoTheme
                ? api2State.autoThemeStyle
                : legacyState.autoTheme ? legacyState.autoThemeStyle : api2State.autoThemeStyle;
        boolean autoFade = api2Json.has("autoThemeFade") ? api2State.autoThemeFade : legacyState.autoThemeFade;
        Map<String, Integer> chosenColors = api2State.enabled || !legacyState.enabled
                ? api2State.colors : legacyState.colors;
        boolean manualOverrides = api2State.manualOverrides || legacyState.manualOverrides;
        Map<String, Integer> overrideSlots = !api2State.overrideSlots.isEmpty()
                ? api2State.overrideSlots : legacyState.overrideSlots;

        return new State(
                enabled,
                autoTheme,
                autoStyle,
                autoFade,
                legacyState.seedColor != ThemePaletteGenerator.DEFAULT_SEED ? legacyState.seedColor : api2State.seedColor,
                legacyState.generatorStyle,
                manualOverrides,
                api2State.artworkBlend,
                chosenColors,
                overrideSlots
        );
    }

    private static State reconcileAlreadyUnified(State legacy, State api2, JsonObject api2Json) {
        int seedColor = api2Json.has("seedColor") ? api2.seedColor : legacy.seedColor;
        ThemePaletteGenerator.Style genStyle = api2Json.has("generatorStyle") ? api2.generatorStyle : legacy.generatorStyle;
        boolean manual = api2Json.has("manualOverrides") ? api2.manualOverrides : legacy.manualOverrides;
        Map<String, Integer> overrides = api2Json.has("overrideSlots")
                ? api2.overrideSlots
                : (manual ? legacy.overrideSlots : Collections.emptyMap());
        return new State(
                api2.enabled,
                api2.autoTheme,
                api2.autoThemeStyle,
                api2.autoThemeFade,
                seedColor,
                genStyle,
                manual,
                api2.artworkBlend,
                api2.colors,
                overrides
        );
    }

    private static State normalizeActivatedAutoTheme(State state) {
        if (state.autoTheme && !state.enabled) {
            return new State(
                    true, true, state.autoThemeStyle, state.autoThemeFade,
                    state.seedColor, state.generatorStyle, state.manualOverrides,
                    state.artworkBlend, state.colors, state.overrideSlots
            );
        }
        return state;
    }

    private static boolean isApi2Customized(State api2) {
        if (api2.enabled || api2.autoTheme) return true;
        Integer bg = api2.colors.get("background");
        return bg != null && bg != UPSTREAM_LAVENDER_DEFAULT_BG && bg != ThemePaletteGenerator.defaultDarkColors().get("background");
    }

    private static boolean hasLegacyThemeKeys(Map<String, ?> map) {
        return map.containsKey(KEY_ENABLED)
                || map.containsKey(KEY_AUTO_THEME)
                || map.containsKey(KEY_AUTO_STYLE)
                || map.containsKey(KEY_PALETTE_SAVED)
                || map.containsKey("theme_background");
    }

    public static State fromLegacyMap(Map<String, ?> map) {
        boolean enabled = boolPref(map, KEY_ENABLED, false);
        boolean autoTheme = boolPref(map, KEY_AUTO_THEME, false);
        ThemePaletteGenerator.Style autoStyle = ThemePaletteGenerator.Style.parse(strPref(map, KEY_AUTO_STYLE, "neutral"));
        boolean autoFade = boolPref(map, KEY_AUTO_FADE, true);
        int seedColor = intPref(map, KEY_SEED_COLOR, ThemePaletteGenerator.DEFAULT_SEED);
        ThemePaletteGenerator.Style genStyle = ThemePaletteGenerator.Style.parse(strPref(map, KEY_GENERATOR_STYLE, "neutral"));
        boolean manualOverrides = boolPref(map, KEY_MANUAL_OVERRIDES, false);

        Map<String, Integer> colors = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
        if (boolPref(map, KEY_PALETTE_SAVED, false) || map.containsKey("theme_background")) {
            putIfPresent(map, "theme_background", colors, "background");
            putIfPresent(map, "theme_background_highlight", colors, "backgroundHighlight");
            putIfPresent(map, "theme_background_press", colors, "backgroundPress");
            putIfPresent(map, "theme_surface", colors, "surface");
            putIfPresent(map, "theme_surface_highlight", colors, "surfaceHighlight");
            putIfPresent(map, "theme_surface_press", colors, "surfacePress");
            putIfPresent(map, "theme_surface", colors, "frame");
            putIfPresent(map, "theme_text", colors, "text");
            putIfPresent(map, "theme_text_subdued", colors, "textSubdued");
            putIfPresent(map, "theme_text", colors, "essential");
            putIfPresent(map, "theme_text_subdued", colors, "essentialSubdued");
            putIfPresent(map, "theme_accent", colors, "accent");
            putIfPresent(map, "theme_accent_highlight", colors, "accentHighlight");
            putIfPresent(map, "theme_accent_press", colors, "accentPress");
            putIfPresent(map, "theme_accent", colors, "accentText");
            putIfPresent(map, "theme_on_accent", colors, "onAccent");
            putIfPresent(map, "theme_decorative_subdued", colors, "decorative");
            putIfPresent(map, "theme_negative", colors, "negative");
            putIfPresent(map, "theme_warning", colors, "warning");
            putIfPresent(map, "theme_positive", colors, "positive");
            putIfPresent(map, "theme_announcement", colors, "announcement");
        }

        Map<String, Integer> overrideSlots = parseOverrideSlotsJson(strPref(map, KEY_MANUAL_OVERRIDE_SLOTS, ""));
        return new State(
                enabled, autoTheme, autoStyle, autoFade,
                seedColor, genStyle, manualOverrides, 0.18,
                colors, overrideSlots
        );
    }

    public static State fromApi2Json(JSONObject json) {
        return json == null ? defaultState() : fromApi2JsonString(json.toString());
    }

    public static State fromApi2JsonString(String rawJson) {
        JsonObject json = parseJsonObject(rawJson);
        return json == null ? defaultState() : fromGsonObject(json);
    }

    public static State fromGsonObject(JsonObject json) {
        if (json == null) return defaultState();
        boolean enabled = jsonBool(json, "enabled", false);
        boolean autoTheme = jsonBool(json, "autoTheme", false);
        boolean autoFade = jsonBool(json, "autoThemeFade", true);
        ThemePaletteGenerator.Style autoStyle = ThemePaletteGenerator.Style.parse(jsonString(json, "autoThemeStyle", "neutral"));
        double blend = jsonDouble(json, "artworkBlend", 0.18);
        Integer parsedSeed = ArtworkUrlResolver.parseHexColor(jsonString(json, "seedColor", ""));
        int seedColor = parsedSeed != null ? parsedSeed : ThemePaletteGenerator.DEFAULT_SEED;
        ThemePaletteGenerator.Style genStyle = ThemePaletteGenerator.Style.parse(jsonString(json, "generatorStyle", autoStyle.id()));
        boolean manualOverrides = jsonBool(json, "manualOverrides", false);

        Map<String, Integer> colors = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
        JsonObject colorsObj = jsonObject(json, "colors");
        if (colorsObj != null) {
            for (Map.Entry<String, JsonElement> entry : colorsObj.entrySet()) {
                String key = entry.getKey();
                if (!colors.containsKey(key) || !entry.getValue().isJsonPrimitive()) continue;
                Integer value = ArtworkUrlResolver.parseHexColor(entry.getValue().getAsString());
                if (value != null) colors.put(key, value | 0xFF000000);
            }
        }

        Map<String, Integer> overrideSlots = new LinkedHashMap<>();
        JsonObject overridesObj = jsonObject(json, "overrideSlots");
        if (overridesObj != null) {
            for (Map.Entry<String, JsonElement> entry : overridesObj.entrySet()) {
                String key = entry.getKey();
                if (!colors.containsKey(key) || !entry.getValue().isJsonPrimitive()) continue;
                Integer value = ArtworkUrlResolver.parseHexColor(entry.getValue().getAsString());
                if (value != null) overrideSlots.put(key, value | 0xFF000000);
            }
        }

        return new State(
                enabled, autoTheme, autoStyle, autoFade,
                seedColor, genStyle, manualOverrides, blend,
                colors, overrideSlots
        );
    }

    public static JsonObject toGsonObject(State state) {
        JsonObject colors = new JsonObject();
        for (String role : ThemePaletteGenerator.API2_ROLES) {
            Integer value = state.colors.get(role);
            if (value != null) colors.addProperty(role, hex6(value));
        }
        JsonObject out = new JsonObject();
        out.addProperty("enabled", state.enabled);
        out.addProperty("autoTheme", state.autoTheme);
        out.addProperty("autoThemeFade", state.autoThemeFade);
        out.addProperty("autoThemeStyle", state.autoThemeStyle.id());
        out.addProperty("artworkBlend", state.artworkBlend);
        out.addProperty("seedColor", hex6(state.seedColor));
        out.addProperty("generatorStyle", state.generatorStyle.id());
        out.addProperty("manualOverrides", state.manualOverrides);
        if (!state.overrideSlots.isEmpty()) {
            JsonObject overrides = new JsonObject();
            for (Map.Entry<String, Integer> entry : state.overrideSlots.entrySet()) {
                overrides.addProperty(entry.getKey(), hex6(entry.getValue()));
            }
            out.add("overrideSlots", overrides);
        }
        out.add("colors", colors);
        return out;
    }

    public static String toApi2JsonString(State state) {
        return PRETTY_GSON.toJson(toGsonObject(state));
    }

    public static JSONObject toApi2Json(State state) throws Exception {
        return new JSONObject(toApi2JsonString(state));
    }

    /** Writes canonical state into a plain map (useful for tests) or SharedPreferences.Editor. */
    public static Map<String, Object> toLegacyMap(State state) {
        ThemePaletteGenerator.LegacySlots slots = ThemePaletteGenerator.toLegacySlots(state.colors, state.autoThemeStyle);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(SCHEMA_KEY, SCHEMA_VERSION);
        out.put(KEY_ENABLED, state.enabled);
        out.put(KEY_AUTO_THEME, state.autoTheme);
        out.put(KEY_AUTO_STYLE, state.autoThemeStyle.id());
        out.put(KEY_AUTO_FADE, state.autoThemeFade);
        out.put(KEY_SEED_COLOR, state.seedColor);
        out.put(KEY_GENERATOR_STYLE, state.generatorStyle.id());
        out.put(KEY_PALETTE_SAVED, true);
        out.put(KEY_MANUAL_OVERRIDES, state.manualOverrides);
        out.put(KEY_MANUAL_OVERRIDE_SLOTS, serializeOverrideSlots(state.overrideSlots));
        out.put("theme_background", slots.background());
        out.put("theme_background_highlight", slots.backgroundHighlight());
        out.put("theme_background_press", slots.backgroundPress());
        out.put("theme_surface", slots.surface());
        out.put("theme_surface_highlight", slots.surfaceHighlight());
        out.put("theme_surface_press", slots.surfacePress());
        out.put("theme_tinted", slots.tinted());
        out.put("theme_tinted_highlight", slots.tintedHighlight());
        out.put("theme_tinted_press", slots.tintedPress());
        out.put("theme_text", slots.text());
        out.put("theme_text_subdued", slots.textSubdued());
        out.put("theme_accent", slots.accent());
        out.put("theme_accent_highlight", slots.accentHighlight());
        out.put("theme_accent_press", slots.accentPress());
        out.put("theme_announcement", slots.announcement());
        out.put("theme_decorative", slots.decorative());
        out.put("theme_decorative_subdued", slots.decorativeSubdued());
        out.put("theme_negative", slots.negative());
        out.put("theme_warning", slots.warning());
        out.put("theme_positive", slots.positive());
        out.put("theme_scrim", slots.scrim());
        out.put("theme_on_accent", slots.onAccent());
        return out;
    }

    public static void writeToPrefs(SharedPreferences prefs, State state) {
        if (prefs == null || state == null) return;
        internalPrefWriteDepth.incrementAndGet();
        try {
            SharedPreferences.Editor editor = prefs.edit();
            for (Map.Entry<String, Object> entry : toLegacyMap(state).entrySet()) {
                Object val = entry.getValue();
                if (val instanceof Boolean b) editor.putBoolean(entry.getKey(), b);
                else if (val instanceof Integer i) editor.putInt(entry.getKey(), i);
                else if (val instanceof String s) editor.putString(entry.getKey(), s);
            }
            editor.apply();
        } finally {
            internalPrefWriteDepth.decrementAndGet();
        }
    }

    static boolean isThemePrefKey(String key) {
        if (key == null) return true;
        return key.startsWith("theme_")
                || KEY_AUTO_THEME.equals(key)
                || KEY_AUTO_STYLE.equals(key)
                || KEY_AUTO_FADE.equals(key)
                || KEY_GENERATOR_STYLE.equals(key);
    }

    private static void ensurePrefsListenerRegistered(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        Context target = app != null ? app : context;
        SharedPreferences prefs = target.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        synchronized (CACHE_LOCK) {
            if (registeredPrefs != prefs) {
                if (registeredPrefs != null) {
                    try { registeredPrefs.unregisterOnSharedPreferenceChangeListener(PREFS_LISTENER); } catch (Throwable ignored) {}
                }
                registeredPrefs = prefs;
                try { prefs.registerOnSharedPreferenceChangeListener(PREFS_LISTENER); } catch (Throwable ignored) {}
            }
        }
    }

    public static void invalidateCache() {
        synchronized (CACHE_LOCK) {
            cachedEntry = null;
            lastCommittedState = null;
            lastCommittedFile = null;
        }
    }

    public static long latestCommittedRevision() {
        return writeSeq.get();
    }

    public static State latestCommittedState() {
        return lastCommittedState;
    }

    public static Executor mainThreadExecutor() {
        try {
            Looper main = Looper.getMainLooper();
            if (main == null) return null;
            Handler handler = new Handler(main);
            return handler::post;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static State loadConfirmedState(File jsonFile) {
        if (jsonFile == null) return null;
        CacheEntry fresh = getFreshEntry(jsonFile);
        if (fresh != null) {
            return fresh.state;
        }
        String raw = readRawFile(jsonFile);
        if (raw == null) return null;
        JsonObject parsed = parseJsonObject(raw);
        return parsed == null ? null : fromGsonObject(parsed);
    }

    public static final class CommitResult {
        public final boolean committed;
        public final long revision;
        public final State state;
        public final String errorMessage;
        public final Throwable error;

        private CommitResult(boolean committed, long revision, State state, String errorMessage, Throwable error) {
            this.committed = committed;
            this.revision = revision;
            this.state = state;
            this.errorMessage = errorMessage;
            this.error = error;
        }

        static CommitResult success(long revision, State state) {
            return new CommitResult(true, revision, state, null, null);
        }

        static CommitResult failure(long latestRevision, State confirmedState, Throwable error) {
            String message = error == null ? null : error.getMessage();
            if (message == null || message.isBlank()) {
                message = "Theme configuration could not be saved";
            }
            return new CommitResult(false, latestRevision, confirmedState, message, error);
        }

        public static CommitResult unavailableResult(String message) {
            return failure(writeSeq.get(), lastCommittedState, new java.io.IOException(message));
        }
    }

    static void awaitPendingWritesForTest() {
        try {
            IO_EXECUTOR.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException("Timed out waiting for theme store IO executor", e);
        }
    }

    private static CacheEntry getFreshEntry(File jsonFile) {
        CacheEntry entry = cachedEntry;
        if (entry == null || !Objects.equals(entry.jsonFile, jsonFile)) {
            return null;
        }
        if (completedWriteSeq < entry.seq) {
            return entry;
        }
        DiskStamp stamp = entry.diskStamp;
        if (stamp != null && stamp.matches(jsonFile)) {
            return entry;
        }
        return null;
    }

    static State loadAndMigrateCore(
            File jsonFile,
            Supplier<Map<String, ?>> prefsMapSupplier,
            IntSupplier schemaVersionSupplier,
            Consumer<State> persistCallback
    ) {
        CacheEntry fresh = getFreshEntry(jsonFile);
        if (fresh != null) {
            return fresh.state;
        }
        final State state;
        final boolean needsPersist;
        synchronized (CACHE_LOCK) {
            fresh = getFreshEntry(jsonFile);
            if (fresh != null) {
                return fresh.state;
            }
            String api2Raw = readRawFile(jsonFile);
            DiskStamp readStamp = DiskStamp.of(jsonFile);
            state = migrateJsonText(prefsMapSupplier.get(), api2Raw);
            needsPersist = schemaVersionSupplier.getAsInt() < SCHEMA_VERSION
                    || (api2Raw == null && (state.enabled || state.autoTheme));
            long seq = writeSeq.get();
            String compactJson = COMPACT_GSON.toJson(toGsonObject(state));
            cachedEntry = new CacheEntry(jsonFile, state, compactJson, seq, readStamp);
            if (seq > completedWriteSeq) {
                completedWriteSeq = seq;
            }
        }
        // Run persistence outside CACHE_LOCK to avoid lock inversion with IO_EXECUTOR / callbacks.
        if (needsPersist && persistCallback != null) {
            persistCallback.accept(state);
        }
        return state;
    }

    static Future<CommitResult> saveCore(File jsonFile, State state, Runnable prefsWriter) {
        if (jsonFile == null || state == null) return null;
        return saveAsync(
                state,
                fileWriter(jsonFile),
                null,
                prefsWriter == null ? null : committed -> prefsWriter.run(),
                null,
                null
        );
    }

    public static State loadAndMigrate(Context context) {
        if (context == null) return defaultState();
        ensurePrefsListenerRegistered(context);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        File jsonFile = new File(context.getFilesDir(), THEME_JSON_NAME);
        return loadAndMigrateCore(
                jsonFile,
                prefs::getAll,
                () -> prefs.getInt(SCHEMA_KEY, 0),
                state -> saveAsync(
                        state,
                        fileWriter(jsonFile),
                        null,
                        committed -> writeToPrefs(prefs, committed),
                        null,
                        null
                )
        );
    }

    public static String loadCachedApi2Json(Context context) {
        if (context == null) return COMPACT_GSON.toJson(toGsonObject(defaultState()));
        ensurePrefsListenerRegistered(context);
        File jsonFile = new File(context.getFilesDir(), THEME_JSON_NAME);
        CacheEntry fresh = getFreshEntry(jsonFile);
        if (fresh != null) {
            return fresh.compactApi2Json;
        }
        State state = loadAndMigrate(context);
        fresh = cachedEntry;
        if (fresh != null && Objects.equals(fresh.jsonFile, jsonFile) && fresh.compactApi2Json != null) {
            return fresh.compactApi2Json;
        }
        return COMPACT_GSON.toJson(toGsonObject(state));
    }

    public static Future<CommitResult> saveAsync(Context context, State state, Consumer<CommitResult> onComplete) {
        if (context == null || state == null) return null;
        ensurePrefsListenerRegistered(context);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        File jsonFile = new File(context.getFilesDir(), THEME_JSON_NAME);
        return saveAsync(
                state,
                fileWriter(jsonFile),
                null,
                committed -> writeToPrefs(prefs, committed),
                onComplete,
                mainThreadExecutor()
        );
    }

    public static void save(Context context, State state) {
        saveAsync(context, state, null);
    }

    public static String readRawFile(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            return raw.isBlank() ? null : raw;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static JSONObject readJsonFile(File file) {
        String raw = readRawFile(file);
        if (raw == null) return null;
        try {
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static AtomicByteWriter fileWriter(File baseFile) {
        Objects.requireNonNull(baseFile, "baseFile");
        File parent = baseFile.getParentFile();
        File tmp = parent != null
                ? new File(parent, baseFile.getName() + ".new")
                : new File(baseFile.getName() + ".new");
        return new AtomicByteWriter() {
            @Override public File baseFile() { return baseFile; }
            @Override public FileOutputStream startWrite() throws java.io.IOException {
                return new FileOutputStream(tmp);
            }
            @Override public void finishWrite(FileOutputStream output) throws java.io.IOException {
                output.flush();
                try { output.getFD().sync(); } catch (java.io.IOException ignored) {}
                output.close();
                try {
                    try {
                        Files.move(tmp.toPath(), baseFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException fallback) {
                        Files.move(tmp.toPath(), baseFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (java.io.IOException moveError) {
                    tmp.delete();
                    throw moveError;
                }
            }
            @Override public void failWrite(FileOutputStream output) {
                try { if (output != null) output.close(); } catch (java.io.IOException ignored) {}
                tmp.delete();
            }
        };
    }

    public static void writeJsonFile(File file, State state) throws java.io.IOException {
        if (file == null || state == null) return;
        runSerializedOnIo(() -> {
            synchronized (FILE_WRITE_LOCK) {
                writeAndVerifyLocked(state, fileWriter(file));
                synchronized (CACHE_LOCK) {
                    long seq = writeSeq.incrementAndGet();
                    if (seq > completedWriteSeq) {
                        completedWriteSeq = seq;
                    }
                    cachedEntry = null;
                    lastCommittedState = state;
                    lastCommittedFile = file;
                }
            }
            return null;
        });
    }

    public interface AtomicByteWriter {
        File baseFile();
        FileOutputStream startWrite() throws java.io.IOException;
        void finishWrite(FileOutputStream output) throws java.io.IOException;
        void failWrite(FileOutputStream output);
    }

    /** Matches {@code android.util.AtomicFile} where {@code finishWrite} returns {@code void} and may log a failed rename. */
    public interface AtomicFileHandle {
        File getBaseFile();
        FileOutputStream startWrite() throws java.io.IOException;
        void finishWrite(FileOutputStream output);
        void failWrite(FileOutputStream output);
    }

    public static AtomicByteWriter atomicFileWriter(android.util.AtomicFile atomicFile) {
        Objects.requireNonNull(atomicFile, "atomicFile");
        return atomicFileWriter(new AtomicFileHandle() {
            @Override public File getBaseFile() { return atomicFile.getBaseFile(); }
            @Override public FileOutputStream startWrite() throws java.io.IOException { return atomicFile.startWrite(); }
            @Override public void finishWrite(FileOutputStream output) { atomicFile.finishWrite(output); }
            @Override public void failWrite(FileOutputStream output) { atomicFile.failWrite(output); }
        });
    }

    public static AtomicByteWriter atomicFileWriter(AtomicFileHandle handle) {
        Objects.requireNonNull(handle, "handle");
        return new AtomicByteWriter() {
            @Override public File baseFile() { return handle.getBaseFile(); }
            @Override public FileOutputStream startWrite() throws java.io.IOException { return handle.startWrite(); }
            @Override public void finishWrite(FileOutputStream output) { handle.finishWrite(output); }
            @Override public void failWrite(FileOutputStream output) { handle.failWrite(output); }
        };
    }

    private static <T> T runSerializedOnIo(Callable<T> task) throws java.io.IOException {
        if (Thread.currentThread() == ioWorkerThread) {
            try {
                return task.call();
            } catch (java.io.IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new java.io.IOException("Theme configuration IO failed", e);
            }
        }
        Future<T> future = IO_EXECUTOR.submit(task);
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("Interrupted waiting for theme configuration IO", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof java.io.IOException io) throw io;
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new java.io.IOException("Theme configuration IO failed", cause);
        }
    }

    private static File writeAndVerifyLocked(State candidate, AtomicByteWriter writer) throws java.io.IOException {
        File base = writer.baseFile();
        if (base == null) {
            throw new java.io.IOException("Theme configuration base file is unavailable");
        }
        File parent = base.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new java.io.IOException("Could not create theme configuration directory");
        }
        byte[] payload = toApi2JsonString(candidate).getBytes(StandardCharsets.UTF_8);
        FileOutputStream output = null;
        try {
            output = writer.startWrite();
            if (output == null) {
                throw new java.io.IOException("Theme configuration stream could not be opened");
            }
            output.write(payload);
            output.flush();
            writer.finishWrite(output);
        } catch (java.io.IOException | RuntimeException error) {
            writer.failWrite(output);
            throw error;
        }
        verifyCommittedPayload(base, payload);
        return base;
    }

    private static long executeVerifiedCommitOnIoThread(
            State candidate,
            AtomicByteWriter writer,
            Runnable publishInMemory,
            Consumer<State> prefsWriter
    ) throws java.io.IOException {
        final long rev;
        synchronized (FILE_WRITE_LOCK) {
            File base = writeAndVerifyLocked(candidate, writer);
            String compactJson = COMPACT_GSON.toJson(toGsonObject(candidate));
            DiskStamp stamp = DiskStamp.of(base);
            synchronized (CACHE_LOCK) {
                rev = writeSeq.incrementAndGet();
                cachedEntry = new CacheEntry(base, candidate, compactJson, rev, stamp);
                lastCommittedState = candidate;
                lastCommittedFile = base;
                if (rev > completedWriteSeq) {
                    completedWriteSeq = rev;
                }
            }
        }
        // Locks are released before reentrant callbacks while IO_EXECUTOR keeps commits strictly ordered.
        if (publishInMemory != null) {
            publishInMemory.run();
        }
        if (prefsWriter != null) {
            prefsWriter.accept(candidate);
        }
        return rev;
    }

    /**
     * Serializes, writes, and verifies the committed base file on {@code IO_EXECUTOR} before
     * publishing cache, in-memory state, or SharedPreferences. If verification fails after
     * {@code finishWrite}, the previous state and preferences stay unchanged and {@code IOException}
     * is thrown so the caller can retry. Returns the committed revision number.
     */
    public static long commitConfiguration(
            State candidate,
            AtomicByteWriter writer,
            Runnable publishInMemory,
            Consumer<State> prefsWriter
    ) throws java.io.IOException {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(writer, "writer");
        return runSerializedOnIo(() -> executeVerifiedCommitOnIoThread(candidate, writer, publishInMemory, prefsWriter));
    }

    public static Future<CommitResult> saveAsync(
            State candidate,
            AtomicByteWriter writer,
            Runnable publishInMemory,
            Consumer<State> prefsWriter,
            Consumer<CommitResult> onComplete,
            Executor callbackExecutor
    ) {
        return saveAsyncInternal(candidate, writer, null, publishInMemory, prefsWriter, onComplete, callbackExecutor);
    }

    public static Future<CommitResult> saveLegacyFallbackAsync(
            State candidate,
            AtomicByteWriter writer,
            State rollbackState,
            Runnable publishInMemory,
            Consumer<State> prefsWriter,
            Consumer<CommitResult> onComplete,
            Executor callbackExecutor
    ) {
        Objects.requireNonNull(rollbackState, "rollbackState");
        return saveAsyncInternal(candidate, writer, rollbackState, publishInMemory, prefsWriter, onComplete, callbackExecutor);
    }

    private static Future<CommitResult> saveAsyncInternal(
            State candidate,
            AtomicByteWriter writer,
            State rollbackState,
            Runnable publishInMemory,
            Consumer<State> prefsWriter,
            Consumer<CommitResult> onComplete,
            Executor callbackExecutor
    ) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(writer, "writer");
        return IO_EXECUTOR.submit(() -> {
            CommitResult result;
            try {
                long rev = executeVerifiedCommitOnIoThread(candidate, writer, publishInMemory, prefsWriter);
                result = CommitResult.success(rev, candidate);
            } catch (Throwable error) {
                File base = null;
                try {
                    base = writer.baseFile();
                } catch (Throwable ignored) {}
                State confirmed;
                long latestRev;
                synchronized (CACHE_LOCK) {
                    latestRev = writeSeq.get();
                    confirmed = (base == null || Objects.equals(lastCommittedFile, base)) ? lastCommittedState : null;
                }
                if (confirmed == null && base != null) {
                    confirmed = loadConfirmedState(base);
                }
                if (confirmed == null) {
                    confirmed = rollbackState;
                }
                if (rollbackState != null && prefsWriter != null) {
                    try {
                        prefsWriter.accept(confirmed != null ? confirmed : rollbackState);
                    } catch (Throwable ignored) {}
                }
                result = CommitResult.failure(latestRev, confirmed, error);
            }
            if (onComplete != null) {
                final CommitResult finalResult = result;
                if (callbackExecutor != null) {
                    callbackExecutor.execute(() -> onComplete.accept(finalResult));
                } else {
                    onComplete.accept(finalResult);
                }
            }
            return result;
        });
    }

    /**
     * Atomically persists a candidate {@link State} on {@code IO_EXECUTOR} under {@code FILE_WRITE_LOCK}
     * and verifies the committed base file bytes before returning. Post-finish readback runs outside
     * open-stream cleanup so {@link AtomicByteWriter#failWrite} is never called on an already-finished
     * stream. Readback detects missing or stale files (e.g., if {@code AtomicFile.finishWrite} logs a
     * failed rename and returns normally); it cannot establish power-loss durability or detect all sync errors.
     */
    public static void writeCandidateAtomically(State candidate, AtomicByteWriter writer) throws java.io.IOException {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(writer, "writer");
        runSerializedOnIo(() -> {
            synchronized (FILE_WRITE_LOCK) {
                File base = writeAndVerifyLocked(candidate, writer);
                String compactJson = COMPACT_GSON.toJson(toGsonObject(candidate));
                DiskStamp stamp = DiskStamp.of(base);
                synchronized (CACHE_LOCK) {
                    long seq = writeSeq.incrementAndGet();
                    if (seq > completedWriteSeq) {
                        completedWriteSeq = seq;
                    }
                    lastCommittedState = candidate;
                    lastCommittedFile = base;
                    cachedEntry = new CacheEntry(base, candidate, compactJson, seq, stamp);
                }
            }
            return null;
        });
    }

    private static void verifyCommittedPayload(File base, byte[] expected) throws java.io.IOException {
        if (!base.isFile()) {
            throw new java.io.IOException("Theme configuration file was not committed: " + base.getName());
        }
        byte[] actual = Files.readAllBytes(base.toPath());
        if (!java.util.Arrays.equals(expected, actual)) {
            throw new java.io.IOException("Theme configuration commit verification failed: file content does not match candidate");
        }
    }

    /**
     * Pure-Java command processor mirroring API-2 {@code ThemeHook.configuration(command, input)}.
     * Builds the candidate state from local values, persists atomically via {@link #writeCandidateAtomically},
     * and keeps the previous in-memory state untouched if the write fails.
     */
    public static final class MemorySession {
        private static final java.util.Set<String> ALLOWED_KEYS = java.util.Set.of(
                "enabled", "colors", "artworkBlend", "autoTheme", "autoThemeFade", "autoThemeStyle",
                "manualOverrides", "overrideSlots", "seedColor", "generatorStyle"
        );
        private State saved;

        public MemorySession() {
            this(defaultState());
        }

        public MemorySession(State initial) {
            this.saved = initial == null ? defaultState() : initial;
        }

        public synchronized State getSaved() {
            return saved;
        }

        public synchronized State applyCommand(String command, String rawInputJson, AtomicByteWriter writer) throws java.io.IOException {
            if ("get".equals(command)) {
                return saved;
            }
            if (!"set".equals(command) && !"reset".equals(command)) {
                throw new IllegalArgumentException("Unknown theme command: " + command);
            }
            boolean reset = "reset".equals(command);
            State candidate;
            if (reset) {
                candidate = defaultState();
            } else {
                JsonObject input = rawInputJson == null || rawInputJson.isBlank()
                        ? new JsonObject()
                        : JsonParser.parseString(rawInputJson).getAsJsonObject();
                for (String key : input.keySet()) {
                    if (!ALLOWED_KEYS.contains(key)) {
                        throw new IllegalArgumentException("Unknown theme option: " + key);
                    }
                }
                boolean nextEnabled = input.has("enabled") ? jsonBool(input, "enabled", saved.enabled) : saved.enabled;
                double nextBlend = input.has("artworkBlend") ? jsonDouble(input, "artworkBlend", saved.artworkBlend) : saved.artworkBlend;
                Map<String, Integer> nextColors = new LinkedHashMap<>(saved.colors);
                JsonObject colorsObj = jsonObject(input, "colors");
                if (colorsObj != null) {
                    for (Map.Entry<String, JsonElement> entry : colorsObj.entrySet()) {
                        String key = entry.getKey();
                        if (!nextColors.containsKey(key)) {
                            throw new IllegalArgumentException("Unknown theme color: " + key);
                        }
                        Integer parsed = ArtworkUrlResolver.parseHexColor(entry.getValue().getAsString());
                        if (parsed == null) {
                            throw new IllegalArgumentException("Invalid theme color: " + entry.getValue());
                        }
                        nextColors.put(key, parsed | 0xFF000000);
                    }
                }
                boolean nextAuto = input.has("autoTheme") ? jsonBool(input, "autoTheme", saved.autoTheme) : saved.autoTheme;
                boolean nextFade = input.has("autoThemeFade") ? jsonBool(input, "autoThemeFade", saved.autoThemeFade) : saved.autoThemeFade;
                ThemePaletteGenerator.Style nextStyle = input.has("autoThemeStyle")
                        ? ThemePaletteGenerator.Style.parse(jsonString(input, "autoThemeStyle", saved.autoThemeStyle.id()))
                        : saved.autoThemeStyle;
                boolean nextManual = input.has("manualOverrides")
                        ? jsonBool(input, "manualOverrides", saved.manualOverrides)
                        : saved.manualOverrides;
                Map<String, Integer> nextOverrides = new LinkedHashMap<>();
                if (input.has("overrideSlots")) {
                    JsonObject obj = jsonObject(input, "overrideSlots");
                    if (obj != null) {
                        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                            String k = entry.getKey();
                            if (!nextColors.containsKey(k)) continue;
                            Integer parsed = ArtworkUrlResolver.parseHexColor(entry.getValue().getAsString());
                            if (parsed == null) {
                                throw new IllegalArgumentException("Invalid override color: " + entry.getValue());
                            }
                            nextOverrides.put(k, parsed | 0xFF000000);
                        }
                    }
                } else if (nextManual) {
                    nextOverrides.putAll(saved.overrideSlots);
                }
                if (!nextManual) {
                    nextOverrides.clear();
                }
                int nextSeed = input.has("seedColor")
                        ? Objects.requireNonNull(
                                ArtworkUrlResolver.parseHexColor(jsonString(input, "seedColor", "")),
                                "Invalid seedColor")
                        : saved.seedColor;
                ThemePaletteGenerator.Style nextGenStyle = input.has("generatorStyle")
                        ? ThemePaletteGenerator.Style.parse(jsonString(input, "generatorStyle", saved.generatorStyle.id()))
                        : saved.generatorStyle;
                boolean turningAutoOn = nextAuto && !saved.autoTheme;
                if (turningAutoOn && !nextEnabled) {
                    nextEnabled = true;
                }
                candidate = new State(
                        nextEnabled, nextAuto, nextStyle, nextFade,
                        nextSeed, nextGenStyle, nextManual && !nextOverrides.isEmpty(), nextBlend,
                        nextColors, nextOverrides
                );
            }
            writeCandidateAtomically(candidate, writer);
            this.saved = candidate;
            return this.saved;
        }
    }

    public static String hex6(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }

    private static void putIfPresent(Map<String, ?> map, String legacyKey, Map<String, Integer> dest, String role) {
        Object val = map.get(legacyKey);
        if (val instanceof Number num) {
            dest.put(role, num.intValue() | 0xFF000000);
        }
    }

    private static boolean boolPref(Map<String, ?> map, String key, boolean def) {
        Object val = map.get(key);
        return val instanceof Boolean b ? b : def;
    }

    private static int intPref(Map<String, ?> map, String key, int def) {
        Object val = map.get(key);
        return val instanceof Number n ? n.intValue() : def;
    }

    private static String strPref(Map<String, ?> map, String key, String def) {
        Object val = map.get(key);
        return val instanceof String s ? s : def;
    }

    private static JsonObject parseJsonObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean jsonBool(JsonObject obj, String key, boolean def) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() ? el.getAsBoolean() : def;
    }

    private static double jsonDouble(JsonObject obj, String key, double def) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber() ? el.getAsDouble() : def;
    }

    private static String jsonString(JsonObject obj, String key, String def) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : def;
    }

    private static JsonObject jsonObject(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static Map<String, Integer> parseOverrideSlotsJson(String raw) {
        JsonObject obj = parseJsonObject(raw);
        if (obj == null) return Collections.emptyMap();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) continue;
            Integer parsed = ArtworkUrlResolver.parseHexColor(entry.getValue().getAsString());
            if (parsed != null) out.put(entry.getKey(), parsed | 0xFF000000);
        }
        return out;
    }

    private static String serializeOverrideSlots(Map<String, Integer> slots) {
        if (slots == null || slots.isEmpty()) return "";
        JsonObject obj = new JsonObject();
        for (Map.Entry<String, Integer> entry : slots.entrySet()) {
            obj.addProperty(entry.getKey(), hex6(entry.getValue()));
        }
        return obj.toString();
    }
}
