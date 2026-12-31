package com.lenerd46.spotifyplus.theme;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test
    public void loadAndMigrateCachesInMemoryAndInvalidatesOnExternalFileChange() throws Exception {
        File dir = Files.createTempDirectory("theme-store-cache-test").toFile();
        File jsonFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        try {
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.State firstState = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1D4ED8, ThemePaletteGenerator.Style.DARK, false, 0.18,
                    ThemePaletteGenerator.generate(0xFF1D4ED8, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.writeJsonFile(jsonFile, firstState);

            AtomicInteger prefsReads = new AtomicInteger();
            Map<String, Object> unifiedPrefs = Map.of(UnifiedThemeStore.SCHEMA_KEY, UnifiedThemeStore.SCHEMA_VERSION);
            UnifiedThemeStore.State loaded1 = UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile,
                    () -> { prefsReads.incrementAndGet(); return unifiedPrefs; },
                    () -> UnifiedThemeStore.SCHEMA_VERSION,
                    null
            );
            UnifiedThemeStore.State loaded2 = UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile,
                    () -> { prefsReads.incrementAndGet(); return unifiedPrefs; },
                    () -> UnifiedThemeStore.SCHEMA_VERSION,
                    null
            );
            assertEquals(1, prefsReads.get());
            assertEquals(loaded1.seedColor, loaded2.seedColor);
            assertEquals(loaded1.autoThemeStyle, loaded2.autoThemeStyle);

            // External modification (e.g., backup restore) with different content length invalidates cache
            String restoredJson = "{\"enabled\":true,\"autoTheme\":false,\"autoThemeFade\":false,\"autoThemeStyle\":\"light\",\"seedColor\":\"#FF3366\",\"colors\":{\"background\":\"#112233\",\"accent\":\"#FF3366\"}}";
            Files.write(jsonFile.toPath(), restoredJson.getBytes(StandardCharsets.UTF_8));
            UnifiedThemeStore.State afterExternal = UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile,
                    () -> { prefsReads.incrementAndGet(); return unifiedPrefs; },
                    () -> UnifiedThemeStore.SCHEMA_VERSION,
                    null
            );
            assertEquals(2, prefsReads.get());
            assertFalse(afterExternal.autoTheme);
            assertEquals(ThemePaletteGenerator.Style.LIGHT, afterExternal.autoThemeStyle);
            assertEquals(0xFFFF3366, afterExternal.seedColor);

            // Explicit invalidateCache forces re-read even without file change
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile,
                    () -> { prefsReads.incrementAndGet(); return unifiedPrefs; },
                    () -> UnifiedThemeStore.SCHEMA_VERSION,
                    null
            );
            assertEquals(3, prefsReads.get());
        } finally {
            UnifiedThemeStore.invalidateCache();
            jsonFile.delete();
            dir.delete();
        }
    }

    @Test
    public void saveCoreDefersPublicationUntilVerifiedAndPersistsRapidSavesInOrder() throws Exception {
        File dir = Files.createTempDirectory("theme-store-async-test").toFile();
        File jsonFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try {
            UnifiedThemeStore.invalidateCache();
            AtomicInteger prefWrites = new AtomicInteger();
            Map<String, Object> unifiedPrefs = new LinkedHashMap<>();
            unifiedPrefs.put(UnifiedThemeStore.SCHEMA_KEY, UnifiedThemeStore.SCHEMA_VERSION);
            unifiedPrefs.put(UnifiedThemeStore.KEY_SEED_COLOR, 0xFF1ED760);

            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK, false, 0.18,
                    ThemePaletteGenerator.generate(0xFF1ED760, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.writeJsonFile(jsonFile, themeA);
            UnifiedThemeStore.invalidateCache();
            // Warm cache with A.
            assertEquals(0xFF1ED760, UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile, () -> unifiedPrefs, () -> UnifiedThemeStore.SCHEMA_VERSION, null).seedColor);

            UnifiedThemeStore.State s1 = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFFAA0000, ThemePaletteGenerator.Style.DARK, false, 0.18,
                    ThemePaletteGenerator.generate(0xFFAA0000, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.State s2 = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF00AA55, ThemePaletteGenerator.Style.LIGHT, false, 0.25,
                    ThemePaletteGenerator.generate(0xFF00AA55, ThemePaletteGenerator.Style.LIGHT),
                    Collections.emptyMap()
            );

            java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
            // Block IO_EXECUTOR with a gate so queued writes cannot commit before our immediate read assertions.
            java.util.concurrent.Future<UnifiedThemeStore.CommitResult> blocker = UnifiedThemeStore.saveAsync(
                    themeA,
                    new UnifiedThemeStore.AtomicByteWriter() {
                        @Override public File baseFile() { return jsonFile; }
                        @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                            entered.countDown();
                            try {
                                assertTrue("Timed out waiting for gate release", release.await(5, java.util.concurrent.TimeUnit.SECONDS));
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new java.io.IOException(e);
                            }
                            return UnifiedThemeStore.fileWriter(jsonFile).startWrite();
                        }
                        @Override public void finishWrite(java.io.FileOutputStream out) throws java.io.IOException {
                            UnifiedThemeStore.fileWriter(jsonFile).finishWrite(out);
                        }
                        @Override public void failWrite(java.io.FileOutputStream out) {
                            UnifiedThemeStore.fileWriter(jsonFile).failWrite(out);
                        }
                    },
                    null,
                    null,
                    null,
                    null
            );
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

            java.util.concurrent.Future<UnifiedThemeStore.CommitResult> f1 = UnifiedThemeStore.saveCore(jsonFile, s1, prefWrites::incrementAndGet);
            java.util.concurrent.Future<UnifiedThemeStore.CommitResult> f2 = UnifiedThemeStore.saveCore(jsonFile, s2, prefWrites::incrementAndGet);

            // While IO is pending, cache and prefs must NOT prematurely claim s2 was saved.
            assertEquals(0, prefWrites.get());
            assertEquals(0xFF1ED760, UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile, () -> unifiedPrefs, () -> UnifiedThemeStore.SCHEMA_VERSION, null).seedColor);

            release.countDown();
            assertTrue(blocker.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            assertTrue(f1.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            assertTrue(f2.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            UnifiedThemeStore.awaitPendingWritesForTest();

            assertEquals(2, prefWrites.get());
            UnifiedThemeStore.State cached = UnifiedThemeStore.loadAndMigrateCore(
                    jsonFile, () -> unifiedPrefs, () -> UnifiedThemeStore.SCHEMA_VERSION, null);
            assertTrue(cached.autoTheme);
            assertFalse(cached.autoThemeFade);
            assertEquals(ThemePaletteGenerator.Style.LIGHT, cached.autoThemeStyle);
            assertEquals(0xFF00AA55, cached.seedColor);

            UnifiedThemeStore.State fromDisk = UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(jsonFile));
            assertTrue(fromDisk.autoTheme);
            assertFalse(fromDisk.autoThemeFade);
            assertEquals(ThemePaletteGenerator.Style.LIGHT, fromDisk.autoThemeStyle);
            assertEquals(0xFF00AA55, fromDisk.seedColor);
        } finally {
            release.countDown();
            UnifiedThemeStore.invalidateCache();
            jsonFile.delete();
            new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new").delete();
            dir.delete();
        }
    }

    @Test
    public void prefChangeListenerIgnoresInFlightAndMatchingWritesAndInvalidatesExternalChanges() {
        UnifiedThemeStore.State cached = new UnifiedThemeStore.State(
                true, true, ThemePaletteGenerator.Style.DARK, false,
                0xFF1D4ED8, ThemePaletteGenerator.Style.DARK, false, 0.18,
                ThemePaletteGenerator.generate(0xFF1D4ED8, ThemePaletteGenerator.Style.DARK),
                Collections.emptyMap()
        );

        // In-flight async write (completedSeq < entrySeq) must never self-invalidate cache.
        assertFalse(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                UnifiedThemeStore.KEY_AUTO_THEME, Boolean.FALSE, cached, 5L, 4L));

        // Delayed main-thread listener delivering the exact value already cached must not invalidate.
        assertFalse(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                UnifiedThemeStore.KEY_AUTO_THEME, Boolean.TRUE, cached, 5L, 5L));
        assertFalse(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                UnifiedThemeStore.KEY_AUTO_FADE, Boolean.FALSE, cached, 5L, 5L));

        // Non-theme preference changes must be ignored.
        assertFalse(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                "unrelated_pref_key", "foo", cached, 5L, 5L));

        // Genuine external theme pref modification or clear() (key == null) must invalidate.
        assertTrue(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                UnifiedThemeStore.KEY_AUTO_THEME, Boolean.FALSE, cached, 5L, 5L));
        assertTrue(UnifiedThemeStore.shouldInvalidateForPrefChangeForTest(
                null, null, cached, 5L, 5L));
    }

    @Test
    public void resetPinsDerivesReadableOnAccentPreservesCustomSlotsAndSurvivesReopenAndAutoWithoutArtwork() throws Exception {
        Map<String, Integer> baseColors = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
        baseColors.put("surface", 0xFF1A2230);
        baseColors.put("accent", 0xFF1ED760);
        baseColors.put("onAccent", 0xFF1ED760); // 1:1 unreadable pair while pinned
        Map<String, Integer> pins = new LinkedHashMap<>();
        pins.put("surface", 0xFF1A2230);
        pins.put("accent", 0xFF1ED760);
        pins.put("onAccent", 0xFF1ED760);

        UnifiedThemeStore.State pinned = new UnifiedThemeStore.State(
                true, false, ThemePaletteGenerator.Style.NEUTRAL, false,
                0xFF336699, ThemePaletteGenerator.Style.DARK,
                true, 0.32, baseColors, pins
        );

        UnifiedThemeStore.State cleared = pinned.withoutManualOverrides();
        assertFalse(cleared.manualOverrides);
        assertTrue(cleared.overrideSlots.isEmpty());
        assertEquals(0xFF1ED760, (int) cleared.colors.get("accent"));
        assertEquals(0xFF1A2230, (int) cleared.colors.get("surface"));
        assertEquals(0xFF0A0C0E, (int) cleared.colors.get("onAccent"));
        assertTrue(ThemeContrast.ratio(cleared.colors.get("onAccent"), cleared.colors.get("accent")) >= 10.0);
        // Unrelated options survive pin clearing
        assertTrue(cleared.enabled);
        assertFalse(cleared.autoTheme);
        assertFalse(cleared.autoThemeFade);
        assertEquals(0.32, cleared.artworkBlend, 0.0001);
        assertEquals(0xFF336699, cleared.seedColor);
        assertEquals(ThemePaletteGenerator.Style.DARK, cleared.generatorStyle);

        File dir = Files.createTempDirectory("theme-store-reset-pins-test").toFile();
        File jsonFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        try {
            UnifiedThemeStore.writeJsonFile(jsonFile, cleared);
            UnifiedThemeStore.State reopened = UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(jsonFile));
            assertEquals(0xFF0A0C0E, (int) reopened.colors.get("onAccent"));
            assertEquals(0xFF1A2230, (int) reopened.colors.get("surface"));
            assertEquals(0xFF0A0C0E, (int) reopened.effectiveArtworkColors(null).get("onAccent"));

            UnifiedThemeStore.State fromLegacy = UnifiedThemeStore.fromLegacyMap(UnifiedThemeStore.toLegacyMap(reopened));
            assertEquals(0xFF0A0C0E, (int) fromLegacy.colors.get("onAccent"));
            assertEquals(0xFF1A2230, (int) fromLegacy.colors.get("surface"));

            UnifiedThemeStore.State autoWithoutArtwork = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.NEUTRAL, false,
                    0xFF336699, ThemePaletteGenerator.Style.DARK,
                    false, 0.32, reopened.colors, Collections.emptyMap()
            );
            assertEquals(0xFF0A0C0E, (int) autoWithoutArtwork.effectiveArtworkColors(null).get("onAccent"));

            // Unpinned stale 1:1 accent/onAccent is fixed on effective resolution, while explicit pin is honored.
            UnifiedThemeStore.State staleUnpinned = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.NEUTRAL, true,
                    0xFF336699, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, baseColors, Collections.emptyMap()
            );
            assertEquals(0xFF0A0C0E, (int) staleUnpinned.effectiveArtworkColors(null).get("onAccent"));
            assertEquals(0xFF1ED760, (int) pinned.effectiveArtworkColors(null).get("onAccent"));
        } finally {
            jsonFile.delete();
            dir.delete();
        }
    }

    @Test
    public void atomicSaveTransactionKeepsPreviousInMemoryStateOnDirectoryAndWriteFailuresAndSucceedsOnRetry() throws Exception {
        File dir = Files.createTempDirectory("theme-store-atomic-test").toFile();
        File regularParent = new File(dir, "not-a-directory");
        Files.write(regularParent.toPath(), new byte[]{1});
        File targetFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File tmpFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".tmp");
        try {
            Map<String, Integer> initialColors = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
            initialColors.put("accent", 0xFF1ED760);
            UnifiedThemeStore.State initial = new UnifiedThemeStore.State(
                    false, false, ThemePaletteGenerator.Style.NEUTRAL, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.NEUTRAL,
                    false, 0.18, initialColors, Collections.emptyMap()
            );
            UnifiedThemeStore.MemorySession session = new UnifiedThemeStore.MemorySession(initial);
            String rejectedJson = "{\"enabled\":true,\"autoTheme\":true,\"autoThemeStyle\":\"light\",\"seedColor\":\"#402060\",\"colors\":{\"accent\":\"#402060\"}}";

            // (a) Directory creation failure
            UnifiedThemeStore.AtomicByteWriter dirFailWriter = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return new File(regularParent, UnifiedThemeStore.THEME_JSON_NAME); }
                @Override public java.io.FileOutputStream startWrite() { throw new AssertionError("Should not start write"); }
                @Override public void finishWrite(java.io.FileOutputStream out) { throw new AssertionError("Should not finish write"); }
                @Override public void failWrite(java.io.FileOutputStream out) {}
            };
            assertThrows(java.io.IOException.class, () -> session.applyCommand("set", rejectedJson, dirFailWriter));
            assertEquals(initial.enabled, session.getSaved().enabled);
            assertEquals(initial.autoTheme, session.getSaved().autoTheme);
            assertEquals(initial.seedColor, session.getSaved().seedColor);
            assertEquals(initial.colors.get("accent"), session.applyCommand("get", null, dirFailWriter).colors.get("accent"));

            // (b) startWrite() throws IOException
            int[] startFailCalls = {0};
            UnifiedThemeStore.AtomicByteWriter startFailWriter = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return targetFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    throw new java.io.IOException("Simulated startWrite failure");
                }
                @Override public void finishWrite(java.io.FileOutputStream out) {}
                @Override public void failWrite(java.io.FileOutputStream out) {
                    startFailCalls[0]++;
                    assertNull(out);
                }
            };
            assertThrows(java.io.IOException.class, () -> session.applyCommand("set", rejectedJson, startFailWriter));
            assertEquals(1, startFailCalls[0]);
            assertFalse(session.getSaved().enabled);
            assertEquals(0xFF1ED760, session.applyCommand("get", null, startFailWriter).seedColor);

            // (c) finishWrite() throws IOException after bytes are written
            java.io.FileOutputStream[] failedStream = new java.io.FileOutputStream[1];
            UnifiedThemeStore.AtomicByteWriter finishFailWriter = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return targetFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    return new java.io.FileOutputStream(tmpFile);
                }
                @Override public void finishWrite(java.io.FileOutputStream out) throws java.io.IOException {
                    throw new java.io.IOException("Simulated finishWrite failure");
                }
                @Override public void failWrite(java.io.FileOutputStream out) {
                    failedStream[0] = out;
                    try { if (out != null) out.close(); } catch (java.io.IOException ignored) {}
                    tmpFile.delete();
                }
            };
            assertThrows(java.io.IOException.class, () -> session.applyCommand("set", rejectedJson, finishFailWriter));
            assertNotNull(failedStream[0]);
            assertFalse(targetFile.exists());
            assertFalse(session.getSaved().enabled);
            assertFalse(session.getSaved().autoTheme);
            assertEquals(0xFF1ED760, (int) session.getSaved().colors.get("accent"));
            assertEquals(0xFF1ED760, session.applyCommand("get", null, finishFailWriter).seedColor);

            // (d) Retry succeeds and updates both memory and disk
            UnifiedThemeStore.AtomicByteWriter workingWriter = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return targetFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    return new java.io.FileOutputStream(tmpFile);
                }
                @Override public void finishWrite(java.io.FileOutputStream out) throws java.io.IOException {
                    out.flush();
                    out.close();
                    if (targetFile.exists() && !targetFile.delete()) {
                        throw new java.io.IOException("Could not replace target");
                    }
                    if (!tmpFile.renameTo(targetFile)) {
                        throw new java.io.IOException("Could not rename temp file");
                    }
                }
                @Override public void failWrite(java.io.FileOutputStream out) {
                    try { if (out != null) out.close(); } catch (java.io.IOException ignored) {}
                    tmpFile.delete();
                }
            };
            UnifiedThemeStore.State committed = session.applyCommand("set", rejectedJson, workingWriter);
            assertTrue(committed.enabled);
            assertTrue(committed.autoTheme);
            assertEquals(ThemePaletteGenerator.Style.LIGHT, committed.autoThemeStyle);
            assertEquals(0xFF402060, committed.seedColor);
            assertEquals(0xFF402060, (int) session.applyCommand("get", null, workingWriter).colors.get("accent"));

            UnifiedThemeStore.State fromDisk = UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(targetFile));
            assertTrue(fromDisk.enabled);
            assertTrue(fromDisk.autoTheme);
            assertEquals(ThemePaletteGenerator.Style.LIGHT, fromDisk.autoThemeStyle);
            assertEquals(0xFF402060, fromDisk.seedColor);
            assertEquals(0xFF402060, (int) fromDisk.colors.get("accent"));
        } finally {
            UnifiedThemeStore.invalidateCache();
            tmpFile.delete();
            targetFile.delete();
            regularParent.delete();
            dir.delete();
        }
    }

    @Test
    public void silentRenameFailurePreservesPreviousThemeAndPrefsWithoutCallingFailWriteAndAllowsRetry() throws Exception {
        File dir = Files.createTempDirectory("theme-store-silent-rename-test").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File newFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
        try {
            Map<String, Integer> colorsA = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
            colorsA.put("accent", 0xFF1ED760);
            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, colorsA, Collections.emptyMap()
            );
            Map<String, Integer> colorsB = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
            colorsB.put("accent", 0xFF402060);
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.25, colorsB, Collections.emptyMap()
            );

            // Seed base file, in-memory saved state, and legacy prefs map with Theme A.
            UnifiedThemeStore.writeJsonFile(baseFile, themeA);
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.State[] inMemory = { themeA };
            Map<String, Object> prefsMap = new LinkedHashMap<>(UnifiedThemeStore.toLegacyMap(themeA));
            UnifiedThemeStore.MemorySession session = new UnifiedThemeStore.MemorySession(themeA);

            boolean[] allowRename = { false };
            int[] failWriteCalls = { 0 };
            UnifiedThemeStore.AtomicFileHandle atomicHandle = new UnifiedThemeStore.AtomicFileHandle() {
                @Override public File getBaseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    return new java.io.FileOutputStream(newFile);
                }
                @Override public void finishWrite(java.io.FileOutputStream output) {
                    // Simulate Android AtomicFile.finishWrite: closes stream, logs failed rename, returns normally.
                    try { output.getFD().sync(); } catch (java.io.IOException ignored) {}
                    try { output.close(); } catch (java.io.IOException ignored) {}
                    if (allowRename[0]) {
                        if (baseFile.exists()) baseFile.delete();
                        newFile.renameTo(baseFile);
                    }
                }
                @Override public void failWrite(java.io.FileOutputStream output) {
                    failWriteCalls[0]++;
                    try { if (output != null) output.close(); } catch (java.io.IOException ignored) {}
                    newFile.delete();
                }
            };
            UnifiedThemeStore.AtomicByteWriter adapter = UnifiedThemeStore.atomicFileWriter(atomicHandle);

            assertThrows(java.io.IOException.class, () -> UnifiedThemeStore.commitConfiguration(
                    themeB,
                    adapter,
                    () -> inMemory[0] = themeB,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    }
            ));
            assertEquals("failWrite must not run after finishWrite already closed the stream", 0, failWriteCalls[0]);
            assertEquals(0xFF1ED760, inMemory[0].seedColor);
            assertEquals(0xFF1ED760, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF1ED760, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
            UnifiedThemeStore.State loadedAfterFail = UnifiedThemeStore.loadAndMigrateCore(
                    baseFile,
                    () -> prefsMap,
                    () -> UnifiedThemeStore.SCHEMA_VERSION,
                    null
            );
            assertEquals(0xFF1ED760, loadedAfterFail.seedColor);

            String themeBJson = "{\"enabled\":true,\"autoTheme\":true,\"autoThemeStyle\":\"light\",\"autoThemeFade\":false,\"seedColor\":\"#402060\",\"generatorStyle\":\"light\",\"artworkBlend\":0.25,\"colors\":{\"accent\":\"#402060\"}}";
            assertThrows(java.io.IOException.class, () -> session.applyCommand("set", themeBJson, adapter));
            assertEquals(0, failWriteCalls[0]);
            assertEquals(0xFF1ED760, session.applyCommand("get", null, adapter).seedColor);

            // Retry with rename succeeding commits Theme B to disk, memory, and prefs.
            allowRename[0] = true;
            UnifiedThemeStore.commitConfiguration(
                    themeB,
                    adapter,
                    () -> inMemory[0] = themeB,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    }
            );
            assertEquals(0, failWriteCalls[0]);
            assertEquals(0xFF402060, inMemory[0].seedColor);
            assertEquals(0xFF402060, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF402060, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
            assertEquals(0xFF402060, session.applyCommand("set", themeBJson, adapter).seedColor);
            assertEquals(0xFF402060, session.applyCommand("get", null, adapter).seedColor);
        } finally {
            UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }

    @Test
    public void silentRenameFailureWithNoPreviousBaseFileRejectsSaveAndAllowsRetry() throws Exception {
        File dir = Files.createTempDirectory("theme-store-no-base-test").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File newFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
        try {
            assertFalse(baseFile.exists());
            UnifiedThemeStore.State initial = UnifiedThemeStore.defaultState();
            UnifiedThemeStore.State[] inMemory = { initial };
            Map<String, Object> prefsMap = new LinkedHashMap<>(UnifiedThemeStore.toLegacyMap(initial));
            Map<String, Integer> colorsB = new LinkedHashMap<>(ThemePaletteGenerator.defaultDarkColors());
            colorsB.put("accent", 0xFF402060);
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.18, colorsB, Collections.emptyMap()
            );

            boolean[] allowRename = { false };
            int[] failWriteCalls = { 0 };
            UnifiedThemeStore.AtomicByteWriter adapter = UnifiedThemeStore.atomicFileWriter(new UnifiedThemeStore.AtomicFileHandle() {
                @Override public File getBaseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    return new java.io.FileOutputStream(newFile);
                }
                @Override public void finishWrite(java.io.FileOutputStream output) {
                    try { output.close(); } catch (java.io.IOException ignored) {}
                    if (allowRename[0]) newFile.renameTo(baseFile);
                }
                @Override public void failWrite(java.io.FileOutputStream output) {
                    failWriteCalls[0]++;
                    try { if (output != null) output.close(); } catch (java.io.IOException ignored) {}
                    newFile.delete();
                }
            });

            assertThrows(java.io.IOException.class, () -> UnifiedThemeStore.commitConfiguration(
                    themeB,
                    adapter,
                    () -> inMemory[0] = themeB,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    }
            ));
            assertEquals(0, failWriteCalls[0]);
            assertFalse(baseFile.exists());
            assertFalse(inMemory[0].enabled);
            assertEquals(Boolean.FALSE, prefsMap.get(UnifiedThemeStore.KEY_ENABLED));

            allowRename[0] = true;
            UnifiedThemeStore.commitConfiguration(
                    themeB,
                    adapter,
                    () -> inMemory[0] = themeB,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    }
            );
            assertTrue(baseFile.isFile());
            assertTrue(inMemory[0].enabled);
            assertEquals(Boolean.TRUE, prefsMap.get(UnifiedThemeStore.KEY_ENABLED));
            assertEquals(0xFF402060, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
        } finally {
            UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }

    @Test
    public void nativeFallbackWriteFailurePreservesDiskPrefsCacheAndUiAndAllowsRetry() throws Exception {
        File dir = Files.createTempDirectory("theme-store-native-fallback-test").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File newFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
        try {
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, ThemePaletteGenerator.generate(0xFF1ED760, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.25, ThemePaletteGenerator.generate(0xFF402060, ThemePaletteGenerator.Style.LIGHT),
                    Collections.emptyMap()
            );

            Map<String, Object> prefsMap = new LinkedHashMap<>();
            UnifiedThemeStore.State[] uiState = { null };
            String[] uiNotice = { null };
            boolean[] allowRename = { true };
            boolean[] throwStartWrite = { false };
            int[] failWriteCalls = { 0 };
            UnifiedThemeStore.AtomicByteWriter adapter = UnifiedThemeStore.atomicFileWriter(new UnifiedThemeStore.AtomicFileHandle() {
                @Override public File getBaseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    if (throwStartWrite[0]) {
                        throw new java.io.IOException("Simulated startWrite failure");
                    }
                    return new java.io.FileOutputStream(newFile);
                }
                @Override public void finishWrite(java.io.FileOutputStream output) {
                    try { output.close(); } catch (java.io.IOException ignored) {}
                    if (allowRename[0]) {
                        if (baseFile.exists()) baseFile.delete();
                        newFile.renameTo(baseFile);
                    }
                }
                @Override public void failWrite(java.io.FileOutputStream output) {
                    failWriteCalls[0]++;
                    try { if (output != null) output.close(); } catch (java.io.IOException ignored) {}
                    newFile.delete();
                }
            });

            // Seed Theme A across disk, prefs, cache, and UI.
            UnifiedThemeStore.CommitResult resA = UnifiedThemeStore.saveAsync(
                    themeA,
                    adapter,
                    null,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    },
                    res -> {
                        if (res.committed) {
                            uiState[0] = res.state;
                            uiNotice[0] = "saved";
                        } else {
                            uiNotice[0] = "failed:" + res.errorMessage;
                        }
                    },
                    null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(resA.committed);
            assertEquals(0xFF1ED760, uiState[0].seedColor);
            assertEquals("saved", uiNotice[0]);

            // (a) Simulate legacy caller that dirtied prefs with B, then fails via silent rename failure.
            prefsMap.clear();
            prefsMap.putAll(UnifiedThemeStore.toLegacyMap(themeB));
            allowRename[0] = false;
            UnifiedThemeStore.CommitResult silentFail = UnifiedThemeStore.saveLegacyFallbackAsync(
                    themeB,
                    adapter,
                    themeA,
                    null,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    },
                    res -> {
                        if (res.committed) {
                            uiState[0] = res.state;
                            uiNotice[0] = "saved";
                        } else {
                            uiNotice[0] = "failed:" + res.errorMessage;
                        }
                    },
                    null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS);
            UnifiedThemeStore.awaitPendingWritesForTest();
            assertFalse(silentFail.committed);
            assertEquals("failWrite must not be called on post-finishWrite readback mismatch", 0, failWriteCalls[0]);
            assertTrue(uiNotice[0].startsWith("failed:"));
            assertEquals(0xFF1ED760, uiState[0].seedColor);
            assertEquals(0xFF1ED760, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF1ED760, UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
            assertEquals(0xFF1ED760, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);

            // (b) Simulate legacy caller that dirtied prefs with B, then fails via throwing startWrite.
            prefsMap.clear();
            prefsMap.putAll(UnifiedThemeStore.toLegacyMap(themeB));
            throwStartWrite[0] = true;
            UnifiedThemeStore.CommitResult throwFail = UnifiedThemeStore.saveLegacyFallbackAsync(
                    themeB,
                    adapter,
                    themeA,
                    null,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    },
                    res -> {
                        if (res.committed) {
                            uiState[0] = res.state;
                            uiNotice[0] = "saved";
                        } else {
                            uiNotice[0] = "failed:" + res.errorMessage;
                        }
                    },
                    null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS);
            UnifiedThemeStore.awaitPendingWritesForTest();
            assertFalse(throwFail.committed);
            assertEquals(1, failWriteCalls[0]);
            assertTrue(uiNotice[0].startsWith("failed:"));
            assertEquals(0xFF1ED760, uiState[0].seedColor);
            assertEquals(0xFF1ED760, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF1ED760, UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);

            // (c) Retry B with working writer: disk, prefs, cache, and UI all converge on B.
            throwStartWrite[0] = false;
            allowRename[0] = true;
            UnifiedThemeStore.CommitResult retryOk = UnifiedThemeStore.saveLegacyFallbackAsync(
                    themeB,
                    adapter,
                    themeA,
                    null,
                    state -> {
                        prefsMap.clear();
                        prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                    },
                    res -> {
                        if (res.committed) {
                            uiState[0] = res.state;
                            uiNotice[0] = "saved";
                        } else {
                            uiNotice[0] = "failed:" + res.errorMessage;
                        }
                    },
                    null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS);
            UnifiedThemeStore.awaitPendingWritesForTest();
            assertTrue(retryOk.committed);
            assertEquals("saved", uiNotice[0]);
            assertEquals(0xFF402060, uiState[0].seedColor);
            assertEquals(0xFF402060, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF402060, UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
            assertEquals(0xFF402060, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
        } finally {
            UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }

    @Test
    public void fileWriterPreservesExistingBaseFileOnWriteFailureAndThrows() throws Exception {
        File dir = Files.createTempDirectory("theme-store-filewriter-test").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File notDir = new File(dir, "blocker-file");
        Files.write(notDir.toPath(), new byte[]{1});
        File impossibleFile = new File(notDir, UnifiedThemeStore.THEME_JSON_NAME);
        try {
            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, ThemePaletteGenerator.generate(0xFF1ED760, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.25, ThemePaletteGenerator.generate(0xFF402060, ThemePaletteGenerator.Style.LIGHT),
                    Collections.emptyMap()
            );

            UnifiedThemeStore.writeJsonFile(baseFile, themeA);
            assertThrows(java.io.IOException.class, () -> UnifiedThemeStore.writeJsonFile(impossibleFile, themeB));
            assertEquals(0xFF1ED760, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);

            // Simulate a failed replacement move where baseFile is a non-empty directory or unwritable temp cannot replace.
            File tmp = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
            Files.write(tmp.toPath(), new byte[]{1, 2, 3});
            UnifiedThemeStore.AtomicByteWriter failingFinish = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    return UnifiedThemeStore.fileWriter(baseFile).startWrite();
                }
                @Override public void finishWrite(java.io.FileOutputStream output) throws java.io.IOException {
                    output.close();
                    throw new java.io.IOException("Simulated move failure");
                }
                @Override public void failWrite(java.io.FileOutputStream output) {
                    UnifiedThemeStore.fileWriter(baseFile).failWrite(output);
                }
            };
            assertThrows(java.io.IOException.class, () -> UnifiedThemeStore.commitConfiguration(themeB, failingFinish, null, null));
            assertTrue(baseFile.isFile());
            assertEquals(0xFF1ED760, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
            assertFalse(tmp.exists());
        } finally {
            UnifiedThemeStore.invalidateCache();
            new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new").delete();
            baseFile.delete();
            notDir.delete();
            dir.delete();
        }
    }

    @Test
    public void interleavingSaveAsyncThenCommitConfigurationConvergesAllStoresOnLatest() throws Exception {
        File dir = Files.createTempDirectory("theme-store-interleave-ab").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File newFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
        java.util.concurrent.CountDownLatch releaseA = new java.util.concurrent.CountDownLatch(1);
        try {
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, ThemePaletteGenerator.generate(0xFF1ED760, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.25, ThemePaletteGenerator.generate(0xFF402060, ThemePaletteGenerator.Style.LIGHT),
                    Collections.emptyMap()
            );

            UnifiedThemeStore.State[] publishedMem = { null };
            Map<String, Object> prefsMap = Collections.synchronizedMap(new LinkedHashMap<>());
            long[] uiRev = { 0L };
            UnifiedThemeStore.State[] uiState = { null };
            java.util.function.BiConsumer<UnifiedThemeStore.State, Long> applyUi = (state, rev) -> {
                if (rev >= uiRev[0]) {
                    uiRev[0] = rev;
                    uiState[0] = state;
                }
            };

            java.util.concurrent.CountDownLatch enteredA = new java.util.concurrent.CountDownLatch(1);
            UnifiedThemeStore.AtomicByteWriter writerA = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    enteredA.countDown();
                    try {
                        if (!releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new java.io.IOException("Latch timed out");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(e);
                    }
                    return UnifiedThemeStore.fileWriter(baseFile).startWrite();
                }
                @Override public void finishWrite(java.io.FileOutputStream out) throws java.io.IOException {
                    UnifiedThemeStore.fileWriter(baseFile).finishWrite(out);
                }
                @Override public void failWrite(java.io.FileOutputStream out) {
                    UnifiedThemeStore.fileWriter(baseFile).failWrite(out);
                }
            };

            UnifiedThemeStore.CommitResult[] delayedUiA = { null };
            java.util.concurrent.Future<UnifiedThemeStore.CommitResult> fA = UnifiedThemeStore.saveAsync(
                    themeA,
                    writerA,
                    () -> publishedMem[0] = themeA,
                    state -> {
                        synchronized (prefsMap) {
                            prefsMap.clear();
                            prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                        }
                    },
                    res -> delayedUiA[0] = res,
                    null
            );
            assertTrue(enteredA.await(5, java.util.concurrent.TimeUnit.SECONDS));

            long[] revB = { 0L };
            java.util.concurrent.CountDownLatch bDone = new java.util.concurrent.CountDownLatch(1);
            Throwable[] bError = { null };
            Thread threadB = new Thread(() -> {
                try {
                    revB[0] = UnifiedThemeStore.commitConfiguration(
                            themeB,
                            UnifiedThemeStore.fileWriter(baseFile),
                            () -> publishedMem[0] = themeB,
                            state -> {
                                synchronized (prefsMap) {
                                    prefsMap.clear();
                                    prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                                }
                            }
                    );
                } catch (Throwable t) {
                    bError[0] = t;
                } finally {
                    bDone.countDown();
                }
            });
            threadB.start();

            // While A holds IO_EXECUTOR, B must wait and must not publish yet.
            assertFalse(bDone.await(150, java.util.concurrent.TimeUnit.MILLISECONDS));
            assertNull(publishedMem[0]);

            releaseA.countDown();
            UnifiedThemeStore.CommitResult resA = fA.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(bDone.await(5, java.util.concurrent.TimeUnit.SECONDS));
            threadB.join(5000);
            assertNull(bError[0]);
            UnifiedThemeStore.awaitPendingWritesForTest();

            assertTrue(resA.committed);
            assertTrue("Expected revB > revA", revB[0] > resA.revision);

            // Deliberately deliver A's UI callback AFTER B's UI callback; revision guard must keep B.
            applyUi.accept(themeB, revB[0]);
            applyUi.accept(delayedUiA[0].state, delayedUiA[0].revision);

            assertEquals(0xFF402060, publishedMem[0].seedColor);
            assertEquals(0xFF402060, uiState[0].seedColor);
            assertEquals(0xFF402060, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF402060, UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
            assertEquals(0xFF402060, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
        } finally {
            releaseA.countDown();
            UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }

    @Test
    public void interleavingCommitConfigurationThenSaveAsyncConvergesAllStoresOnLatest() throws Exception {
        File dir = Files.createTempDirectory("theme-store-interleave-ba").toFile();
        File baseFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME);
        File newFile = new File(dir, UnifiedThemeStore.THEME_JSON_NAME + ".new");
        java.util.concurrent.CountDownLatch releaseA = new java.util.concurrent.CountDownLatch(1);
        try {
            UnifiedThemeStore.invalidateCache();
            UnifiedThemeStore.State themeA = new UnifiedThemeStore.State(
                    true, false, ThemePaletteGenerator.Style.DARK, true,
                    0xFF1ED760, ThemePaletteGenerator.Style.DARK,
                    false, 0.18, ThemePaletteGenerator.generate(0xFF1ED760, ThemePaletteGenerator.Style.DARK),
                    Collections.emptyMap()
            );
            UnifiedThemeStore.State themeB = new UnifiedThemeStore.State(
                    true, true, ThemePaletteGenerator.Style.LIGHT, false,
                    0xFF402060, ThemePaletteGenerator.Style.LIGHT,
                    false, 0.25, ThemePaletteGenerator.generate(0xFF402060, ThemePaletteGenerator.Style.LIGHT),
                    Collections.emptyMap()
            );

            UnifiedThemeStore.State[] publishedMem = { null };
            Map<String, Object> prefsMap = Collections.synchronizedMap(new LinkedHashMap<>());
            long[] uiRev = { 0L };
            UnifiedThemeStore.State[] uiState = { null };
            java.util.function.BiConsumer<UnifiedThemeStore.State, Long> applyUi = (state, rev) -> {
                if (rev >= uiRev[0]) {
                    uiRev[0] = rev;
                    uiState[0] = state;
                }
            };

            java.util.concurrent.CountDownLatch enteredA = new java.util.concurrent.CountDownLatch(1);
            UnifiedThemeStore.AtomicByteWriter writerA = new UnifiedThemeStore.AtomicByteWriter() {
                @Override public File baseFile() { return baseFile; }
                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                    enteredA.countDown();
                    try {
                        if (!releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new java.io.IOException("Latch timed out");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(e);
                    }
                    return UnifiedThemeStore.fileWriter(baseFile).startWrite();
                }
                @Override public void finishWrite(java.io.FileOutputStream out) throws java.io.IOException {
                    UnifiedThemeStore.fileWriter(baseFile).finishWrite(out);
                }
                @Override public void failWrite(java.io.FileOutputStream out) {
                    UnifiedThemeStore.fileWriter(baseFile).failWrite(out);
                }
            };

            long[] revA = { 0L };
            Throwable[] aError = { null };
            Thread threadA = new Thread(() -> {
                try {
                    revA[0] = UnifiedThemeStore.commitConfiguration(
                            themeA,
                            writerA,
                            () -> publishedMem[0] = themeA,
                            state -> {
                                synchronized (prefsMap) {
                                    prefsMap.clear();
                                    prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                                }
                            }
                    );
                } catch (Throwable t) {
                    aError[0] = t;
                }
            });
            threadA.start();
            assertTrue(enteredA.await(5, java.util.concurrent.TimeUnit.SECONDS));

            // Queue B while A is paused inside commitConfiguration.
            UnifiedThemeStore.CommitResult[] uiB = { null };
            java.util.concurrent.Future<UnifiedThemeStore.CommitResult> fB = UnifiedThemeStore.saveAsync(
                    themeB,
                    UnifiedThemeStore.fileWriter(baseFile),
                    () -> publishedMem[0] = themeB,
                    state -> {
                        synchronized (prefsMap) {
                            prefsMap.clear();
                            prefsMap.putAll(UnifiedThemeStore.toLegacyMap(state));
                        }
                    },
                    res -> uiB[0] = res,
                    null
            );

            assertNull(publishedMem[0]);
            releaseA.countDown();
            threadA.join(5000);
            assertNull(aError[0]);
            UnifiedThemeStore.CommitResult resB = fB.get(5, java.util.concurrent.TimeUnit.SECONDS);
            UnifiedThemeStore.awaitPendingWritesForTest();

            assertTrue(resB.committed);
            assertTrue("Expected revB > revA", resB.revision > revA[0]);

            // Deliberately deliver A's UI update AFTER B's UI callback; revision guard must keep B.
            applyUi.accept(uiB[0].state, uiB[0].revision);
            applyUi.accept(themeA, revA[0]);

            assertEquals(0xFF402060, publishedMem[0].seedColor);
            assertEquals(0xFF402060, uiState[0].seedColor);
            assertEquals(0xFF402060, prefsMap.get(UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF402060, UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
            assertEquals(0xFF402060, UnifiedThemeStore.fromApi2JsonString(UnifiedThemeStore.readRawFile(baseFile)).seedColor);
        } finally {
            releaseA.countDown();
            UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }
}
