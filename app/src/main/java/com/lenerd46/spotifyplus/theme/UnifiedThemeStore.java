package com.lenerd46.spotifyplus.theme;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SpotifyPlus-ThemeStore-IO");
        t.setDaemon(true);
        return t;
    });
    private static final Object CACHE_LOCK = new Object();
    private static volatile CacheEntry cachedEntry;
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
            if (autoTheme && autoSeedColor != null) {
                resolved = new LinkedHashMap<>(ThemePaletteGenerator.generate(autoSeedColor, autoThemeStyle));
                if (manualOverrides && !overrideSlots.isEmpty()) {
                    resolved.putAll(overrideSlots);
                }
            } else {
                resolved = new LinkedHashMap<>(colors);
                if (manualOverrides && !overrideSlots.isEmpty()) {
                    resolved.putAll(overrideSlots);
                }
            }
            return Collections.unmodifiableMap(resolved);
        }

        public State withoutManualOverrides() {
            return new State(
                    enabled, autoTheme, autoThemeStyle, autoThemeFade,
                    seedColor, generatorStyle, false, artworkBlend,
                    colors, Collections.emptyMap()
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
        synchronized (CACHE_LOCK) {
            fresh = getFreshEntry(jsonFile);
            if (fresh != null) {
                return fresh.state;
            }
            String api2Raw = readRawFile(jsonFile);
            DiskStamp readStamp = DiskStamp.of(jsonFile);
            State state = migrateJsonText(prefsMapSupplier.get(), api2Raw);
            boolean needsPersist = schemaVersionSupplier.getAsInt() < SCHEMA_VERSION
                    || (api2Raw == null && (state.enabled || state.autoTheme));
            if (needsPersist && persistCallback != null) {
                persistCallback.accept(state);
            } else {
                long seq = writeSeq.get();
                String compactJson = COMPACT_GSON.toJson(toGsonObject(state));
                cachedEntry = new CacheEntry(jsonFile, state, compactJson, seq, readStamp);
                if (seq > completedWriteSeq) {
                    completedWriteSeq = seq;
                }
            }
            return state;
        }
    }

    static void saveCore(File jsonFile, State state, Runnable prefsWriter) {
        if (jsonFile == null || state == null) return;
        String compactJson = COMPACT_GSON.toJson(toGsonObject(state));
        final long seq;
        final CacheEntry entry;
        synchronized (CACHE_LOCK) {
            seq = writeSeq.incrementAndGet();
            entry = new CacheEntry(jsonFile, state, compactJson, seq, null);
            cachedEntry = entry;
        }
        if (prefsWriter != null) {
            prefsWriter.run();
        }
        IO_EXECUTOR.execute(() -> {
            if (writeSeq.get() > seq) {
                return;
            }
            writeJsonFile(jsonFile, state);
            DiskStamp stamp = DiskStamp.of(jsonFile);
            synchronized (CACHE_LOCK) {
                entry.diskStamp = stamp;
                if (seq > completedWriteSeq) {
                    completedWriteSeq = seq;
                }
            }
        });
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
                state -> saveCore(jsonFile, state, () -> writeToPrefs(prefs, state))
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

    public static void save(Context context, State state) {
        if (context == null || state == null) return;
        ensurePrefsListenerRegistered(context);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        File jsonFile = new File(context.getFilesDir(), THEME_JSON_NAME);
        saveCore(jsonFile, state, () -> writeToPrefs(prefs, state));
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

    public static void writeJsonFile(File file, State state) {
        if (file == null || state == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        File tmp = new File(parent, file.getName() + ".tmp");
        try {
            byte[] bytes = toApi2JsonString(state).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.flush();
            }
            if (file.exists() && !file.delete()) {
                // Fall back to direct write if delete fails
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                    out.flush();
                }
                tmp.delete();
                return;
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                    out.flush();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
            tmp.delete();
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
