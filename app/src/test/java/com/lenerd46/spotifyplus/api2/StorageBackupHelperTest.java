package com.lenerd46.spotifyplus.api2;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Set;

import static org.junit.Assert.*;

public class StorageBackupHelperTest {
    @Test public void fullListeningHistorySurvivesBackupFileRoundTrip() throws Exception {
        String row = "{\"title\":\"Café 🎧\",\"metadata\":\"" + "x".repeat(400) + "\"}";
        String history = "{\"events\":[" + (row + ",").repeat(24_999) + row + "]}";
        String json = """
                {"format":"spotifyplus-backup-v1","sharedPrefs":{"com.wamako.listeningstats":{
                  "listening-history-v1":{"t":"s","v":"%s"}
                }}}
                """.formatted(history.replace("\"", "\\\""));
        byte[] bytes = StorageBackupHelper.encodeBackupFile(json);
        assertTrue(bytes.length > 8 * 1024 * 1024);
        assertEquals(json, StorageBackupHelper.readBackupFile(new ByteArrayInputStream(bytes)));
    }

    @Test public void fileLimitIsInclusiveAndMeasuredInUtf8Bytes() throws Exception {
        int limit = StorageBackupHelper.MAX_BACKUP_BYTES;
        String exact = "é".repeat(limit / 2);
        byte[] bytes = StorageBackupHelper.encodeBackupFile(exact);
        assertEquals(limit, bytes.length);
        assertEquals(exact, StorageBackupHelper.readBackupFile(new ByteArrayInputStream(bytes)));
        assertThrows(IllegalArgumentException.class, () -> StorageBackupHelper.encodeBackupFile(exact + "x"));
        assertThrows(IllegalArgumentException.class, () ->
                StorageBackupHelper.readBackupFile(new ByteArrayInputStream(new byte[limit + 1])));
    }

    @Test public void externalAuthenticationIsLocalOnly() {
        String store = "SpotifyPlusExternalLyricsAuth";
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName(store, Set.of(store)));
        assertTrue(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_external_auth_mode"));
        assertTrue(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_external_endpoint"));
        assertTrue(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_genius_token"));
        assertTrue(StorageBackupHelper.localProviderKey("SpotifyPlus", "genius_client_access_token"));
        assertFalse(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_lrclib_enabled"));
        assertFalse(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_genius_enabled"));
        assertFalse(StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_genius_line_long_press_enabled"));
    }

    @Test
    public void suiteKeysShareStoreAcrossWamakoExtensionsOnly() {
        assertEquals(
                "com.wamako.suite",
                StorageBackupHelper.resolvePrefsName("com.wamako.listeningstats", "@suite/track-ratings-v1")
        );
        assertEquals(
                "com.wamako.suite",
                StorageBackupHelper.resolvePrefsName("com.wamako.bookmarksplus", "@suite/bookmarks-v1")
        );
        assertEquals(
                "com.wamako.sortplay",
                StorageBackupHelper.resolvePrefsName("com.wamako.sortplay", "lastfm-key")
        );
        assertEquals(
                "com.lenerd.lyrics",
                StorageBackupHelper.resolvePrefsName("com.lenerd.lyrics", "@suite/track-ratings-v1")
        );
    }

    @Test
    public void backupKeysOnlyTriggerForSettingsExtension() {
        assertTrue(StorageBackupHelper.isBackupKey("com.lenerd.settings", "@backup/stats"));
        assertTrue(StorageBackupHelper.isBackupKey("com.lenerd.settings", "@backup/export-json"));
        assertFalse(StorageBackupHelper.isBackupKey("com.wamako.sortplay", "@backup/stats"));
        assertFalse(StorageBackupHelper.isBackupKey("com.lenerd.settings", "theme-auto"));
    }

    @Test
    public void allowedBackupPrefsExcludeSpotifyInternalStoresAndPathTraversal() {
        Set<String> extras = Set.of("dev.community.ext");
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlus", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusGlass", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusAPI2", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("com.wamako.suite", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("com.wamako.bookmarksplus", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("com.lenerd.playnext", extras));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("dev.community.ext", extras));

        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("com.spotify.music_preferences", extras));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("../SpotifyPlus", extras));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("a/b", extras));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("", extras));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName(null, extras));
    }
}
