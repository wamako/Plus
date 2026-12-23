package com.lenerd46.spotifyplus.hooks;

import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner;
import com.lenerd46.spotifyplus.hooks.Phase5LyricsTest.MapSharedPreferences;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.Test;

import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;
import static com.lenerd46.spotifyplus.hooks.ImportedLyrics.SaveResult.*;
import static org.junit.Assert.*;

public class ImportedLyricsTest {
    private static final String ID = "abcdefghijklmnopqrstuv";
    private static final String OTHER = "bbbbbbbbbbbbbbbbbbbbbb";
    private static final String URI = "spotify:track:" + ID;
    private static final String LINES = "[ti:Fixture]\n[ar:Unit]\n[al:Set]\n[length:00:30]\n[00:01]Alpha\n[00:02]Beta";
    private final MapSharedPreferences files = new MapSharedPreferences();
    private final MapSharedPreferences prefs = new MapSharedPreferences();
    private final Recording current = track(ID, 30000);

    private static Recording track(String id, long ms) {
        return new Recording(id, new SpotifyTrack("Fixture", "Unit", "Set", "spotify:track:" + id,
                0, "", 0, "", ms, false), ms);
    }

    private ImportedLyrics.Candidate read(String name, String text) throws IOException {
        return ImportedLyrics.read(current, ImportedLyrics.format(name),
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void previewIsReadOnlyAndSaveStoresNormalizedLyricsOnly() throws Exception {
        assertFalse(com.lenerd46.spotifyplus.api2.StorageBackupHelper.isAllowedBackupPrefName(
                ImportedLyrics.STORE, java.util.Set.of(ImportedLyrics.STORE)));
        var copy = read("private.LRC", "\uFEFF" + LINES);
        assertTrue(copy.version().preview().contains("Alpha"));
        assertTrue(files.getAll().isEmpty());
        assertTrue(prefs.getAll().isEmpty());
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        assertEquals(copy.raw().getBytes(StandardCharsets.UTF_8).length, ImportedLyrics.usedBytes(files));
        String raw = files.getString(ID, null);
        assertFalse(raw.contains("private"));
        assertFalse(raw.contains("Fixture"));
        assertFalse(raw.contains("Syllables"));
        var resolved = ImportedLyrics.resolve(files, current, "en");
        assertEquals(raw, resolved.lyrics());
        var selection = new Selection(ID, IMPORTED, false, true, true);
        try (var session = LyricsSession.open("native:import", ID)) {
            remember(session, selection, resolved, 10);
            assertNull(shared(selection, 11));
        }
        assertEquals(Owner.IMPORTED, resolved.owner());
        assertEquals("", resolved.status());
        assertEquals(PREFERRED, selectedSource(prefs, ID));
    }

    @Test public void yrcUsesTheSameLocalAssociationPreviewAndRemoval() throws Exception {
        String row = "[1000,600](1000,200,0)Alpha (1200,400,0)Beta";
        var copy = read("fixture.YRC", "[ti:Fixture]\n" + row);
        assertTrue(copy.version().preview().contains("Alpha Beta"));
        assertThrows(ImportedLyrics.Mismatch.class, () -> read("other.yrc", "[ar:Other]\n" + row));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        assertEquals(Owner.IMPORTED, ImportedLyrics.resolve(files, current, "en").owner());
        assertTrue(ImportedLyrics.remove(files, prefs, ID, copy.raw()));
        assertNull(ImportedLyrics.available(files, current));
    }

    @Test public void importedFormatsKeepEmbeddedTimingAndTaggedTranslation() throws Exception {
        var enhanced = read("test.eslrc", "[00:01]Alpha [00:01.3]Beta[00:02]");
        assertTrue(enhanced.version().preview().contains("Word timing"));
        var ttml = read("test.ttml", """
                <tt xmlns="http://www.w3.org/ns/ttml" xmlns:m="http://www.w3.org/ns/ttml#metadata">
                <body><p begin="1s" end="2s">Alpha<span m:role="x-translation" xml:lang="fr">First</span></p></body></tt>
                """);
        assertTrue(ttml.raw().contains("TranslationLanguage"));
        assertTrue(ttml.raw().contains("First"));
        assertEquals("Imported lyrics", ttml.version().source());
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, ttml, null));
        assertFalse(ImportedLyrics.resolve(files, current, "fr-CA").lyrics().contains("First"));
        assertTrue(ImportedLyrics.resolve(files, current, "fr").lyrics().contains("First"));
    }

    @Test public void ttmlIdentifiersRequireExactMembershipAndStayPrivate() throws Exception {
        String file = """
                <tt xmlns="http://www.w3.org/ns/ttml" xmlns:a="urn:fixture">
                <head><metadata><a:meta key="isrc" value="US-ABC-12-34567"/>
                <a:meta key="ncmMusicId" value="123456789"/>%s</metadata></head>
                <body><p begin="1s" end="2s">Alpha</p></body></tt>
                """;
        String tag = "<a:meta key=\"spotifyId\" value=\"%s\"/>";
        String match = tag.formatted(ID), other = tag.formatted(OTHER);
        for (String tags : List.of("", match + other, other + match + match)) {
            String raw = read("x.ttml", file.formatted(tags)).raw();
            for (String value : List.of(ID, OTHER, "US-ABC", "123456789")) assertFalse(raw.contains(value));
        }
        assertThrows(ImportedLyrics.Mismatch.class, () ->
                read("x.ttml", file.formatted(other + tag.formatted(ID.toUpperCase(java.util.Locale.ROOT)))));
        for (String bad : List.of(tag.formatted(""), tag.formatted("bad"), match.repeat(129),
                "<a:meta key=\"spotifyId\"/>", "<a:meta key=\"ncmMusicId\" value=\"-1\"/>")) {
            assertThrows(IllegalArgumentException.class, () -> read("x.ttml", file.formatted(match + bad)));
        }
    }

    @Test public void importProjectsOnlyRequestedLanguageWithoutMutatingStorage() throws Exception {
        var copy = read("x.ttml", """
                <tt xmlns="http://www.w3.org/ns/ttml" xmlns:m="http://www.w3.org/ns/ttml#metadata">
                <body><p begin="1s" end="2s">Alpha
                <span m:role="x-translation" xml:lang="fr-CA">First</span>
                <span m:role="x-translation" xml:lang="de">Second</span></p></body></tt>
                """);
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        for (String lang : List.of("fr_CA", "de", "fr", "en", "", "de")) {
            String raw = ImportedLyrics.resolve(files, current, lang).lyrics();
            assertFalse(raw.contains("TranslationVariants"));
            assertEquals(lang.equals("fr_CA"), raw.contains("First"));
            assertEquals(lang.equals("de"), raw.contains("Second"));
            assertEquals(copy.raw(), files.getString(ID, null));
        }
    }

    @Test public void explicitConflictsVariantsAndMissingIdentityAreRejected() {
        for (String tag : List.of("[ti:Fixture (Live)]", "[ar:Other]", "[al:Set Remastered]",
                "[length:00:32.001]", "[spotifyId:" + OTHER + "]")) {
            assertThrows(ImportedLyrics.Mismatch.class, () -> read("x.lrc", tag + "\n" + LINES));
        }
        assertThrows(ImportedLyrics.Mismatch.class, () -> read("x.ttml", """
                <tt xmlns="http://www.w3.org/ns/ttml" xmlns:a="urn:fixture">
                <head><metadata><a:meta key="spotifyId" value="bbbbbbbbbbbbbbbbbbbbbb"/></metadata></head>
                <body><p begin="1s" end="2s">Alpha</p></body></tt>
                """));
        assertFalse(ImportedLyrics.eligible(track("bad", 30000)));
        assertFalse(ImportedLyrics.eligible(track(ID, 0)));
        assertFalse(ImportedLyrics.eligible(new Recording(OTHER, current.track(), 30000)));
    }

    @Test public void strictBytesBoundedReadsAndCancellationNeverWrite() {
        for (String name : List.of("x.txt", "x.lrc.exe", "lrc", "x.mp3"))
            assertThrows(UnsupportedOperationException.class, () -> read(name, LINES));
        for (byte[] data : List.of(new byte[]{(byte) 0xc3, 0x28}, new byte[256 * 1024 + 1]))
            assertThrows(IOException.class, () -> ImportedLyrics.read(current, TimedLyricsParser.Format.LRC,
                    new ByteArrayInputStream(data)));
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class, () -> read("x.lrc", LINES));
        } finally { Thread.interrupted(); }
        assertTrue(files.getAll().isEmpty());
    }

    @Test public void staleConfirmationCannotOverwriteOrRemoveAChangedFile() throws Exception {
        var first = read("a.lrc", LINES);
        var second = read("b.lrc", LINES.replace("Alpha", "Gamma"));
        assertTrue(ImportedLyrics.sameRecording(current, track(ID, 30000)));
        assertFalse(ImportedLyrics.sameRecording(current, new Recording(ID,
                new SpotifyTrack("Fixture (Live)", "Unit", "Set", URI, 0, "", 0, "", 30000, false), 30000)));
        assertEquals(STALE, ImportedLyrics.save(files, prefs, track(OTHER, 30000), first, null));
        assertEquals(STALE, ImportedLyrics.save(files, prefs, track(ID, 30100), first, null));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, first, null));
        assertEquals(STALE, ImportedLyrics.save(files, prefs, current, second, null));
        assertEquals(first, ImportedLyrics.available(files, current));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, second, first.raw()));
        assertFalse(ImportedLyrics.remove(files, prefs, ID, first.raw()));
        assertEquals(second, ImportedLyrics.available(files, current));
        assertNull(ImportedLyrics.resolve(files, track(OTHER, 30000), "en").lyrics());
        assertNull(ImportedLyrics.resolve(files, track(ID, 33000), "en").lyrics());
    }

    @Test public void removingFileRestoresPinAndKeepsTimingAndUnrelatedData() throws Exception {
        prefs.edit().putString("lyrics_correction_v1_" + ID, LRCLIB).putBoolean("lyrics_lrclib_enabled", true)
                .putString("draft", "fixture").apply();
        LyricsOffsetStore.setOffsetMs(prefs, URI, -650);
        LyricsOffsetStore.setSourceDelta(prefs, URI, Owner.LOCAL, 100);
        LyricsOffsetStore.setSourceDelta(prefs, URI, Owner.IMPORTED, 250);
        var before = prefs.getAll();
        var candidate = read("x.lrc", LINES);
        files.edit().putString(OTHER, "unrelated").apply();
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, candidate, null));
        assertTrue(LyricsVersions.apply(prefs, ID, candidate.version(), List.of(candidate.version())));
        assertEquals(IMPORTED, selectedSource(prefs, ID));
        assertEquals(-400, LyricsOffsetStore.effectiveMs(prefs, URI, Owner.IMPORTED));
        LyricsVersions.undo(prefs, ID);
        assertEquals(before, prefs.getAll());
        LyricsVersions.useImport(prefs, ID, true);
        assertTrue(ImportedLyrics.remove(files, prefs, ID, candidate.raw()));
        assertEquals(before, prefs.getAll());
        assertEquals("unrelated", files.getString(OTHER, null));
        assertEquals(LRCLIB, selectedSource(prefs, ID));
        assertEquals(ImportedLyrics.UNAVAILABLE, ImportedLyrics.resolve(files, current, "en").status());
    }

    @Test public void restoreWithoutFileAndSwitchAwayDoNotChangeOtherSources() throws Exception {
        LyricsVersions.useImport(prefs, ID, true);
        assertEquals(ImportedLyrics.UNAVAILABLE, ImportedLyrics.resolve(files, current, "en").status());
        assertTrue(ImportedLyrics.remove(files, prefs, ID, null));
        assertEquals(PREFERRED, selectedSource(prefs, ID));
        var copy = read("test.lrc", LINES);
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        LyricsVersions.useImport(prefs, ID, true);
        LyricsVersions.choose(prefs, ID, ORIGINAL).apply();
        assertEquals(ORIGINAL, selectedSource(prefs, ID));
        assertEquals(copy, ImportedLyrics.available(files, current));
        LyricsVersions.mark(prefs, ID, true);
        assertTrue(ImportedLyrics.remove(files, prefs, ID, copy.raw()));
        assertEquals(LyricsVersions.INSTRUMENTAL, selectedSource(prefs, ID));
    }

    @Test public void storageBudgetValidatesLimitsAndKeepsOtherSettings() {
        prefs.edit().putString("draft", "fixture").apply();
        assertEquals(32, ImportedLyrics.limitMiB(prefs));
        assertFalse(prefs.contains(ImportedLyrics.LIMIT_KEY));
        assertTrue(ImportedLyrics.setLimitMiB(prefs, 32));
        assertTrue(ImportedLyrics.setLimitMiB(prefs, 8));
        assertEquals(8, ImportedLyrics.limitMiB(prefs));
        for (int bad : new int[]{-1, 0, 33, Integer.MAX_VALUE}) {
            assertFalse(ImportedLyrics.setLimitMiB(prefs, bad));
            assertEquals(8, ImportedLyrics.limitMiB(prefs));
        }
        prefs.edit().putInt(ImportedLyrics.LIMIT_KEY, -1).apply();
        assertEquals(32, ImportedLyrics.limitMiB(prefs));
        assertEquals("fixture", prefs.getString("draft", ""));
    }

    @Test public void newDefaultAllowsGrowthPastEightMiBWhileAnExplicitEightMiBRemainsBinding() throws Exception {
        String chunk = "x".repeat(256 * 1024);
        for (int i = 0; i < 32; i++) files.edit().putString("legacy" + i, chunk).apply();
        var copy = read("x.lrc", LINES);
        var configured = new MapSharedPreferences();
        configured.edit().putInt(ImportedLyrics.LIMIT_KEY, 8).apply();
        assertEquals(FULL, ImportedLyrics.save(files, configured, current, copy, null));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        assertEquals(8, ImportedLyrics.limitMiB(configured));
        assertEquals(copy, ImportedLyrics.available(files, current));
    }

    @Test public void legacyCopiesCountByUtf8SizeAndCanExceedTwentyFourTracks() throws Exception {
        for (int i = 0; i < 24; i++) files.edit().putString("entry" + i, "界").apply();
        assertEquals(72, ImportedLyrics.usedBytes(files));
        var copy = read("x.lrc", LINES);
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        assertEquals(72 + copy.raw().getBytes(StandardCharsets.UTF_8).length, ImportedLyrics.usedBytes(files));
        assertTrue(ImportedLyrics.remove(files, prefs, ID, copy.raw()));
        assertEquals(72, ImportedLyrics.usedBytes(files));
    }

    @Test public void exactFitRejectsOneByteGrowthUntilLimitIsRaised() throws Exception {
        var copy = read("x.lrc", LINES);
        var larger = read("x.lrc", LINES + "x");
        int bytes = copy.raw().getBytes(StandardCharsets.UTF_8).length;
        String chunk = "a".repeat(256 * 1024);
        for (int i = 0; i < 3; i++) files.edit().putString("legacy" + i, chunk).apply();
        files.edit().putString("legacy3", chunk.substring(bytes)).apply();
        ImportedLyrics.setLimitMiB(prefs, 1);
        assertEquals(FULL, ImportedLyrics.save(files, prefs, current, larger, null));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        assertEquals(ImportedLyrics.MIB, ImportedLyrics.usedBytes(files));
        var before = files.getAll();
        assertEquals(FULL, ImportedLyrics.save(files, prefs, current, larger, copy.raw()));
        assertEquals(before, files.getAll());
        ImportedLyrics.setLimitMiB(prefs, 2);
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, larger, copy.raw()));
        assertEquals(ImportedLyrics.MIB + 1, ImportedLyrics.usedBytes(files));
    }

    @Test public void lowerLimitPreservesExistingCopiesAndAllowsSmallerReplacement() throws Exception {
        for (int i = 0; i < 4; i++) files.edit().putString("legacy" + i, "x".repeat(256 * 1024)).apply();
        var copy = read("file.lrc", LINES);
        var smaller = read("file.lrc", LINES.replace("Alpha", "A"));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, copy, null));
        var before = files.getAll();
        ImportedLyrics.setLimitMiB(prefs, 1);
        assertEquals(before, files.getAll());
        assertEquals(copy, ImportedLyrics.available(files, current));
        assertEquals(SAVED, ImportedLyrics.save(files, prefs, current, smaller, copy.raw()));
        assertEquals(FULL, ImportedLyrics.save(files, prefs, current, copy, smaller.raw()));
        assertTrue(ImportedLyrics.remove(files, prefs, ID, smaller.raw()));
        assertEquals(ImportedLyrics.MIB, ImportedLyrics.usedBytes(files));
    }
}
