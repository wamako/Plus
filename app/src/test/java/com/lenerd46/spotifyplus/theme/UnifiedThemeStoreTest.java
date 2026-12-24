package com.lenerd46.spotifyplus.theme;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class UnifiedThemeStoreTest {

    @Test
    public void migratesLegacyOnlyThemePreferencesIntoCanonicalStore() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("theme_enabled", false);
        legacy.put("auto_theme", true);
        legacy.put("auto_theme_mode", "dark");
        legacy.put("theme_base", 0xFF3CC0AE);
        legacy.put("generated_theme_mode", "neutral");
        legacy.put("theme_palette_saved", true);
        legacy.put("theme_background", 0xFF0A2420);
        legacy.put("theme_surface", 0xFF103530);
        legacy.put("theme_accent", 0xFF3CC0AE);

        UnifiedThemeStore.State state = UnifiedThemeStore.migrateGson(legacy, null);
        assertTrue("Auto theme migration must activate custom theming", state.enabled);
        assertTrue(state.autoTheme);
        assertEquals(ThemePaletteGenerator.Style.DARK, state.autoThemeStyle);
        assertTrue("Fade defaults to true when migrating from legacy menu", state.autoThemeFade);
        assertEquals(0xFF3CC0AE, state.seedColor);
        assertEquals(0xFF0A2420, (int) state.colors.get("background"));

        JsonObject api2 = UnifiedThemeStore.toGsonObject(state);
        assertTrue(api2.get("enabled").getAsBoolean());
        assertTrue(api2.get("autoTheme").getAsBoolean());
        assertTrue(api2.get("autoThemeFade").getAsBoolean());
        assertEquals("dark", api2.get("autoThemeStyle").getAsString());
        assertEquals("#0A2420", api2.getAsJsonObject("colors").get("background").getAsString());
    }

    @Test
    public void migratesApi2OnlyThemeColorsJsonIntoLegacyPrefsMap() {
        JsonObject colors = new JsonObject();
        colors.addProperty("background", "#10433C");
        colors.addProperty("surface", "#16544C");
        colors.addProperty("text", "#FFFFFF");
        colors.addProperty("accent", "#3CC0AE");
        JsonObject api2 = new JsonObject();
        api2.addProperty("enabled", false);
        api2.addProperty("autoTheme", true);
        api2.addProperty("autoThemeFade", false);
        api2.addProperty("autoThemeStyle", "light");
        api2.add("colors", colors);

        UnifiedThemeStore.State state = UnifiedThemeStore.migrateGson(null, api2);
        assertTrue("Auto theme enabled in API-2 JSON must also enable custom theme", state.enabled);
        assertTrue(state.autoTheme);
        assertFalse(state.autoThemeFade);
        assertEquals(ThemePaletteGenerator.Style.LIGHT, state.autoThemeStyle);
        assertEquals(0xFF10433C, (int) state.colors.get("background"));

        Map<String, Object> legacyMap = UnifiedThemeStore.toLegacyMap(state);
        assertEquals(UnifiedThemeStore.SCHEMA_VERSION, legacyMap.get(UnifiedThemeStore.SCHEMA_KEY));
        assertEquals(Boolean.TRUE, legacyMap.get(UnifiedThemeStore.KEY_ENABLED));
        assertEquals(Boolean.TRUE, legacyMap.get(UnifiedThemeStore.KEY_AUTO_THEME));
        assertEquals("light", legacyMap.get(UnifiedThemeStore.KEY_AUTO_STYLE));
        assertEquals(Boolean.FALSE, legacyMap.get(UnifiedThemeStore.KEY_AUTO_FADE));
        assertEquals(0xFF10433C, legacyMap.get("theme_background"));
    }

    @Test
    public void ignoresUntouchedUpstreamLavenderDefaultWhenLegacyHasCustomTheme() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("theme_enabled", true);
        legacy.put("auto_theme", false);
        legacy.put("theme_palette_saved", true);
        legacy.put("theme_background", 0xFF112233);
        legacy.put("theme_accent", 0xFF44AAFF);

        JsonObject untouchedColors = new JsonObject();
        untouchedColors.addProperty("background", "#F3EBFF");
        JsonObject untouchedApi2 = new JsonObject();
        untouchedApi2.addProperty("enabled", false);
        untouchedApi2.addProperty("autoTheme", false);
        untouchedApi2.add("colors", untouchedColors);

        UnifiedThemeStore.State state = UnifiedThemeStore.migrateGson(legacy, untouchedApi2);
        assertTrue(state.enabled);
        assertFalse(state.autoTheme);
        assertEquals(0xFF112233, (int) state.colors.get("background"));
        assertEquals(0xFF44AAFF, (int) state.colors.get("accent"));
    }

    @Test
    public void mergesConflictingDualMenuSettingsWithoutDroppingAutoThemeOrFade() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("theme_enabled", true);
        legacy.put("auto_theme", true);
        legacy.put("auto_theme_mode", "dark");

        JsonObject api2Colors = new JsonObject();
        api2Colors.addProperty("background", "#10433C");
        JsonObject api2 = new JsonObject();
        api2.addProperty("enabled", true);
        api2.addProperty("autoTheme", false);
        api2.addProperty("autoThemeFade", false);
        api2.addProperty("autoThemeStyle", "neutral");
        api2.add("colors", api2Colors);

        UnifiedThemeStore.State merged = UnifiedThemeStore.migrateGson(legacy, api2);
        assertTrue(merged.enabled);
        assertTrue("Legacy auto_theme=true must survive dual-menu merge", merged.autoTheme);
        assertEquals(ThemePaletteGenerator.Style.DARK, merged.autoThemeStyle);
        assertFalse("Explicit API-2 autoThemeFade=false must be preserved", merged.autoThemeFade);
    }

    @Test
    public void manualOverrideSlotsStayPinnedOverAutoThemeUntilReset() {
        Map<String, Integer> overrides = Map.of("accent", 0xFFFF00AA, "background", 0xFF110022);
        UnifiedThemeStore.State state = new UnifiedThemeStore.State(
                true, true, ThemePaletteGenerator.Style.NEUTRAL, true,
                0xFF3CC0AE, ThemePaletteGenerator.Style.NEUTRAL,
                true, 0.18, ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.NEUTRAL),
                overrides
        );

        Map<String, Integer> effective = state.effectiveColors(0xFFFFD600);
        assertEquals(0xFFFF00AA, (int) effective.get("accent"));
        assertEquals(0xFF110022, (int) effective.get("background"));

        // Round-trip through JSON & legacy prefs preserves manual overrides
        UnifiedThemeStore.State fromJson = UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.toApi2JsonString(state));
        assertTrue(fromJson.manualOverrides);
        assertEquals(overrides, fromJson.overrideSlots);

        UnifiedThemeStore.State fromLegacy = UnifiedThemeStore.fromLegacyMap(UnifiedThemeStore.toLegacyMap(state));
        assertTrue(fromLegacy.manualOverrides);
        assertEquals(overrides, fromLegacy.overrideSlots);

        // Reset clears manual overrides so pure Auto Theme applies to every slot
        UnifiedThemeStore.State cleared = state.withoutManualOverrides();
        assertFalse(cleared.manualOverrides);
        assertTrue(cleared.overrideSlots.isEmpty());
        Map<String, Integer> autoOnly = cleared.effectiveColors(0xFFFFD600);
        assertEquals(ThemePaletteGenerator.generate(0xFFFFD600, ThemePaletteGenerator.Style.NEUTRAL), autoOnly);
    }

    @Test
    public void artworkUrlResolverHandlesTracksPodcastEpisodesBareHexAndFallbackColors() {
        var track = ArtworkUrlResolver.resolve(Map.of(
                "image_large_url", "spotify:image:ab67616d0000b2730123456789abcdef01234567",
                "extracted_color", "#3CC0AE"
        ));
        assertNotNull(track);
        assertEquals("https://i.scdn.co/image/ab67616d0000b2730123456789abcdef01234567", track.url());
        assertEquals(Integer.valueOf(0xFF3CC0AE), track.fallbackColor());

        var episode = ArtworkUrlResolver.resolve(Map.of(
                "image_url", "",
                "show_image_url", "ab6765630000ba8a0123456789abcdef01234567",
                "extracted_color_dark", "1a2b3c"
        ));
        assertNotNull(episode);
        assertEquals("https://i.scdn.co/image/ab6765630000ba8a0123456789abcdef01234567", episode.url());
        assertEquals(Integer.valueOf(0xFF1A2B3C), episode.fallbackColor());

        var colorOnly = ArtworkUrlResolver.resolve(Map.of("extracted_color", "#FFD600"));
        assertNotNull(colorOnly);
        assertNull(colorOnly.url());
        assertEquals(Integer.valueOf(0xFFFFD600), colorOnly.fallbackColor());
    }
}
