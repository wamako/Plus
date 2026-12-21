package com.lenerd46.spotifyplus.features;

import org.junit.Test;
import static org.junit.Assert.*;

public class NativeSettingsMenuTest {
    @Test public void onlyBundledPagesWithTheirOwnHeaderSkipTheShell() {
        for (String id : new String[]{"bookmarksplus", "genres", "listeningstats", "playlistplus", "sortplay", "shuffleplus"})
            assertTrue(NativeSettingsChildHost.hasOwnHeader("com.wamako." + id));
        assertTrue(NativeSettingsChildHost.hasOwnHeader("com.lenerd.marketplace"));
        assertFalse(NativeSettingsChildHost.hasOwnHeader("com.lenerd.settings"));
        assertFalse(NativeSettingsChildHost.hasOwnHeader("com.wamako.other"));
    }
    @Test public void largeTextAndNarrowWindowsStaySingleColumn() {
        assertFalse(NativeSettingsMenu.twoColumns(390, 1f));
        assertTrue(NativeSettingsMenu.twoColumns(720, 1f));
        assertFalse(NativeSettingsMenu.twoColumns(720, 1.5f));
    }

    @Test public void searchMatchesTitlesAndDescriptions() {
        assertTrue(NativeSettingsMenu.matches("glass", "Appearance & Glass", "Presets and accessibility"));
        assertTrue(NativeSettingsMenu.matches("bookmarks", "Backup & Restore", "Settings, bookmarks and layout"));
        assertTrue(NativeSettingsMenu.matches("", "Developer", "Local extensions"));
        assertFalse(NativeSettingsMenu.matches("lyrics", "Theme", "Custom and automatic themes"));
    }
}
