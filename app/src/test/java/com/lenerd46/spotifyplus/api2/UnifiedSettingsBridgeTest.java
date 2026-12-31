package com.lenerd46.spotifyplus.api2;

import org.junit.Test;
import java.util.Set;
import static org.junit.Assert.*;

public class UnifiedSettingsBridgeTest {
    @Test public void onlyBuiltInSettingsMayUseReservedBridge() {
        assertTrue(UnifiedSettingsBridge.authorized("com.lenerd.settings","@unified/layout"));
        assertFalse(UnifiedSettingsBridge.authorized("com.wamako.shuffle","@unified/layout"));
        assertFalse(UnifiedSettingsBridge.authorized("com.lenerd.settings","other-key"));
        assertFalse(UnifiedSettingsBridge.authorized(null,"@unified/layout"));
    }

    @Test public void rejectUnknownAndWronglyTypedAppearanceWrites() {
        for (String name : new String[]{"crystal","liquid_glass","frosted","artwork","classic"})
            assertTrue(UnifiedSettingsBridge.validAppearanceValue("glass_style",name));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("glass_style","unknown"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("glass_style",3));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("preset","quality"));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_glass_intensity",73));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_scrim_opacity",255));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_blur_level",null));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("override_glass_intensity",101));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("enabled","true"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("preset","unrecognized"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("foreign_setting",null));
        for (Integer ms : new Integer[]{null, 0, 100, 120, 150, 250, 500, 1000, 2000}) {
            assertTrue("Expected valid cadence: " + ms,
                    UnifiedSettingsBridge.validAppearanceValue("override_capture_interval_ms", ms));
        }
        for (Object invalid : new Object[]{-1, 1, 99, 2001, "250"}) {
            assertFalse("Expected invalid cadence: " + invalid,
                    UnifiedSettingsBridge.validAppearanceValue("override_capture_interval_ms", invalid));
        }
    }

    @Test public void nativeChildRoutesDoNotExposeASecondSettingsHome() {
        for (String page : Set.of("theme", "extensions", "developer", "ui-order", "backup", "about")) {
            assertTrue(UnifiedSettingsBridge.isNativeChildPage(page));
        }
        for (String page : Set.of("home", "general", "glass", "layout", "unknown")) {
            assertFalse(UnifiedSettingsBridge.isNativeChildPage(page));
        }
        assertFalse(UnifiedSettingsBridge.isNativeChildPage(null));
    }

    @Test public void backupAllowlistIncludesExistingLayoutStore() {
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusLayout", Set.of()));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("../SpotifyPlusLayout", Set.of()));
    }

    @Test public void contextRevisionChangesOnRevisionBumpOrConfigurationChange() {
        String base = UnifiedSettingsBridge.contextRevisionKey(412, 1.0f);
        assertEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.0f));
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(800, 1.0f));
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.3f));

        UnifiedSettingsBridge.bumpContextRevision();
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.0f));
    }

    @Test public void themeBridgeReportsPendingThenPreservesConfirmedThemeOnFailureAndSucceedsOnRetry() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("bridge-theme-test").toFile();
        java.io.File baseFile = new java.io.File(dir, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.THEME_JSON_NAME);
        java.io.File newFile = new java.io.File(dir, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.THEME_JSON_NAME + ".new");
        java.util.concurrent.CountDownLatch releaseA = new java.util.concurrent.CountDownLatch(1);
        try {
            UnifiedSettingsBridge.resetResultForTest();
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.invalidateCache();

            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State themeA =
                    new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                            true, false, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK, true,
                            0xFF1ED760, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK,
                            false, 0.18,
                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(
                                    0xFF1ED760, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK),
                            java.util.Collections.emptyMap()
                    );
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State themeB =
                    new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                            true, true, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT, false,
                            0xFF402060, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT,
                            false, 0.25,
                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(
                                    0xFF402060, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT),
                            java.util.Collections.emptyMap()
                    );

            java.util.Map<String, Object> prefsMap = new java.util.LinkedHashMap<>();
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State[] uiState = { null };
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State[] memState = { null };
            boolean[] allowRename = { true };
            int[] failWriteCalls = { 0 };
            java.util.concurrent.CountDownLatch enteredA = new java.util.concurrent.CountDownLatch(1);

            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.AtomicByteWriter adapter =
                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.atomicFileWriter(
                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.AtomicFileHandle() {
                                @Override public java.io.File getBaseFile() { return baseFile; }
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
                                    return new java.io.FileOutputStream(newFile);
                                }
                                @Override public void finishWrite(java.io.FileOutputStream out) {
                                    try { out.close(); } catch (java.io.IOException ignored) {}
                                    if (allowRename[0]) {
                                        if (baseFile.exists()) baseFile.delete();
                                        newFile.renameTo(baseFile);
                                    }
                                }
                                @Override public void failWrite(java.io.FileOutputStream out) {
                                    failWriteCalls[0]++;
                                    try { if (out != null) out.close(); } catch (java.io.IOException ignored) {}
                                    newFile.delete();
                                }
                            }
                    );

            // 1. Save A: immediate result must report pending (never "Theme saved").
            java.util.concurrent.Future<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult> fA =
                    UnifiedSettingsBridge.handleThemeSet(
                            "tok-a",
                            themeA,
                            adapter,
                            () -> memState[0] = themeA,
                            state -> {
                                prefsMap.clear();
                                prefsMap.putAll(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toLegacyMap(state));
                            },
                            res -> { if (res.committed) uiState[0] = res.state; },
                            null
                    );
            assertTrue(enteredA.await(5, java.util.concurrent.TimeUnit.SECONDS));
            com.google.gson.JsonObject pendingA = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-a", pendingA.get("token").getAsString());
            assertFalse(pendingA.get("ok").getAsBoolean());
            assertTrue(pendingA.get("pending").getAsBoolean());
            assertEquals("pending", pendingA.get("status").getAsString());
            assertNotEquals("Theme saved", pendingA.get("message").getAsString());

            releaseA.countDown();
            assertTrue(fA.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            com.google.gson.JsonObject savedA = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-a", savedA.get("token").getAsString());
            assertTrue(savedA.get("ok").getAsBoolean());
            assertFalse(savedA.get("pending").getAsBoolean());
            assertEquals("saved", savedA.get("status").getAsString());
            assertEquals("Theme saved", savedA.get("message").getAsString());
            assertEquals(0xFF1ED760, memState[0].seedColor);
            assertEquals(0xFF1ED760, uiState[0].seedColor);
            assertEquals(0xFF1ED760, prefsMap.get(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF1ED760, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.fromApi2JsonString(
                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.readRawFile(baseFile)).seedColor);

            // 2. Induce silent rename failure for B: A must survive across disk, prefs, cache, memory, and UI.
            allowRename[0] = false;
            java.util.concurrent.Future<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult> fB =
                    UnifiedSettingsBridge.handleThemeSet(
                            "tok-b-fail",
                            themeB,
                            adapter,
                            () -> memState[0] = themeB,
                            state -> {
                                prefsMap.clear();
                                prefsMap.putAll(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toLegacyMap(state));
                            },
                            res -> { if (res.committed) uiState[0] = res.state; },
                            null
                    );
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult failResult =
                    fB.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(failResult.committed);
            assertEquals(0, failWriteCalls[0]);
            com.google.gson.JsonObject failedB = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-b-fail", failedB.get("token").getAsString());
            assertFalse(failedB.get("ok").getAsBoolean());
            assertFalse(failedB.get("pending").getAsBoolean());
            assertEquals("failed", failedB.get("status").getAsString());
            assertFalse(failedB.get("message").getAsString().isBlank());
            assertEquals(0xFF1ED760, memState[0].seedColor);
            assertEquals(0xFF1ED760, uiState[0].seedColor);
            assertEquals(0xFF1ED760, prefsMap.get(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF1ED760, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
            assertEquals(0xFF1ED760, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.fromApi2JsonString(
                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.readRawFile(baseFile)).seedColor);

            // 3. Retry B with rename succeeding: all stores converge on B.
            allowRename[0] = true;
            java.util.concurrent.Future<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult> fRetry =
                    UnifiedSettingsBridge.handleThemeSet(
                            "tok-b-retry",
                            themeB,
                            adapter,
                            () -> memState[0] = themeB,
                            state -> {
                                prefsMap.clear();
                                prefsMap.putAll(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toLegacyMap(state));
                            },
                            res -> { if (res.committed) uiState[0] = res.state; },
                            null
                    );
            assertTrue(fRetry.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            com.google.gson.JsonObject savedB = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-b-retry", savedB.get("token").getAsString());
            assertTrue(savedB.get("ok").getAsBoolean());
            assertFalse(savedB.get("pending").getAsBoolean());
            assertEquals("saved", savedB.get("status").getAsString());
            assertEquals("Theme saved", savedB.get("message").getAsString());
            assertEquals(0xFF402060, memState[0].seedColor);
            assertEquals(0xFF402060, uiState[0].seedColor);
            assertEquals(0xFF402060, prefsMap.get(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_SEED_COLOR));
            assertEquals(0xFF402060, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
        } finally {
            releaseA.countDown();
            UnifiedSettingsBridge.resetResultForTest();
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }

    @Test public void rapidTwoTokenBridgeSubmissionPreventsOlderCompletionFromOverwritingNewerResult() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("bridge-two-token-test").toFile();
        java.io.File baseFile = new java.io.File(dir, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.THEME_JSON_NAME);
        java.io.File newFile = new java.io.File(dir, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.THEME_JSON_NAME + ".new");
        java.util.concurrent.CountDownLatch releaseFirst = new java.util.concurrent.CountDownLatch(1);
        try {
            UnifiedSettingsBridge.resetResultForTest();
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.invalidateCache();

            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State themeA =
                    new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                            true, false, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK, true,
                            0xFF1ED760, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK,
                            false, 0.18,
                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(
                                    0xFF1ED760, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.DARK),
                            java.util.Collections.emptyMap()
                    );
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State themeB =
                    new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                            true, true, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT, false,
                            0xFF402060, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT,
                            false, 0.25,
                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(
                                    0xFF402060, com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.LIGHT),
                            java.util.Collections.emptyMap()
                    );

            java.util.concurrent.CountDownLatch enteredFirst = new java.util.concurrent.CountDownLatch(1);
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.AtomicByteWriter firstWriter =
                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.atomicFileWriter(
                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.AtomicFileHandle() {
                                @Override public java.io.File getBaseFile() { return baseFile; }
                                @Override public java.io.FileOutputStream startWrite() throws java.io.IOException {
                                    enteredFirst.countDown();
                                    try {
                                        if (!releaseFirst.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                                            throw new java.io.IOException("Latch timed out");
                                        }
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                        throw new java.io.IOException(e);
                                    }
                                    return new java.io.FileOutputStream(newFile);
                                }
                                @Override public void finishWrite(java.io.FileOutputStream out) {
                                    try { out.close(); } catch (java.io.IOException ignored) {}
                                    if (baseFile.exists()) baseFile.delete();
                                    newFile.renameTo(baseFile);
                                }
                                @Override public void failWrite(java.io.FileOutputStream out) {
                                    try { if (out != null) out.close(); } catch (java.io.IOException ignored) {}
                                    newFile.delete();
                                }
                            }
                    );

            java.util.concurrent.Future<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult> f1 =
                    UnifiedSettingsBridge.handleThemeSet("tok-1", themeA, firstWriter, null, null, null, null);
            assertTrue(enteredFirst.await(5, java.util.concurrent.TimeUnit.SECONDS));

            // Second token supersedes tok-1 while tok-1 is still in flight.
            java.util.concurrent.Future<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.CommitResult> f2 =
                    UnifiedSettingsBridge.handleThemeSet(
                            "tok-2",
                            themeB,
                            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.fileWriter(baseFile),
                            null,
                            null,
                            null,
                            null
                    );
            com.google.gson.JsonObject mid = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-2", mid.get("token").getAsString());
            assertTrue(mid.get("pending").getAsBoolean());

            releaseFirst.countDown();
            assertTrue(f1.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            assertTrue(f2.get(5, java.util.concurrent.TimeUnit.SECONDS).committed);
            com.google.gson.JsonObject finalResult = com.google.gson.JsonParser.parseString(UnifiedSettingsBridge.getLastResultForTest()).getAsJsonObject();
            assertEquals("tok-2", finalResult.get("token").getAsString());
            assertTrue(finalResult.get("ok").getAsBoolean());
            assertFalse(finalResult.get("pending").getAsBoolean());
            assertEquals("saved", finalResult.get("status").getAsString());
            assertEquals(0xFF402060, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadConfirmedState(baseFile).seedColor);
        } finally {
            releaseFirst.countDown();
            UnifiedSettingsBridge.resetResultForTest();
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.invalidateCache();
            newFile.delete();
            baseFile.delete();
            dir.delete();
        }
    }
}
