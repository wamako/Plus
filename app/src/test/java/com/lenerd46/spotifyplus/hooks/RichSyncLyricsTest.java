package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.lenerd46.spotifyplus.SpotifyTrack;
import java.util.concurrent.CancellationException;
import org.junit.Test;

import static com.lenerd46.spotifyplus.hooks.RichSyncLyrics.*;
import static com.lenerd46.spotifyplus.hooks.RichSyncLyrics.Status.*;
import static org.junit.Assert.*;

public class RichSyncLyricsTest {
    private static final String ID = "Aa12345678901234567890";
    private static final String TRACK = """
            {"track_id":17,"restricted":0,"track_spotify_id":"Aa12345678901234567890",
             "track_name":"Fixture","artist_name":"Unit","album_name":"Set","track_length":30}
            """;
    private static final String LINE = """
            {"ts":1.125,"te":2.5,"x":"Δ2 B","l":[{"c":"Δ","o":0},{"c":"2","o":0.1},
             {"c":" ","o":0.2},{"c":"B","o":0.375}]}
            """;
    private static final String BOTH = "[" + LINE + "," + LINE.replace("1.125","4.125").replace("2.5","5.5") + "]";
    private static final String PAIR = """
            {"subtitle":{"subtitle_body":"[00:01.125]Δ2 B\\n[00:04.125]Δ2 B",
             "subtitle_translated":{"selected_language":"fr","subtitle_body":"[00:01.125]Un\\n[00:04.125]Deux"}}}
            """;

    private static WordTimedLyrics.Recording current(long duration) {
        return new WordTimedLyrics.Recording(ID, new SpotifyTrack("Fixture", "Unit", "Set",
                "spotify:track:" + ID, 0, "", 0, "", duration, false), duration);
    }

    private static String ok(String body) {
        return "{\"message\":{\"header\":{\"status_code\":200},\"body\":" + body + "}}";
    }

    private static String metadata(String track) { return ok("{\"track\":" + track + "}"); }

    private static Reply sync(String lines) {
        return new Reply(17, ok("{\"richsync\":{\"track_id\":17,\"lyrics_copyright\":\"Fixture credit\","
                + "\"tracking_url\":\"https://example.invalid\",\"richsync_body\":" + new JsonPrimitive(lines) + "}}"));
    }

    private static Result run(String track, Reply rich) {
        return convert(current(30000), metadata(track), rich, null, null);
    }

    private static Result translated(String pair) {
        return convert(current(30000), metadata(TRACK), sync(BOTH), new Reply(17, ok(pair)), "fr");
    }

    private static JsonObject lead(Result result, int index) {
        return result.lyrics().getAsJsonArray("Content").get(index).getAsJsonObject().getAsJsonObject("Lead");
    }

    @Test public void fragmentClockAndCredits() {
        var result = run(TRACK, sync(BOTH));
        assertEquals(HIT, result.base());
        assertEquals(NOT_REQUESTED, result.translation());
        assertEquals("Musixmatch", result.lyrics().get("Source").getAsString());
        assertEquals("Fixture credit", result.lyrics().get("Copyright").getAsString());
        assertFalse(result.lyrics().toString().contains("example.invalid"));
        var voice = lead(result, 0);
        assertEquals("Δ2 B", WordTimedLyrics.lineText(voice));
        var fragments = voice.getAsJsonArray("Syllables");
        assertEquals(3, fragments.size());
        assertEquals(1.225, fragments.get(0).getAsJsonObject().get("EndTime").getAsDouble(), 0);
        assertEquals(1.325, fragments.get(1).getAsJsonObject().get("EndTime").getAsDouble(), 0);
        assertEquals(1.5, fragments.get(2).getAsJsonObject().get("StartTime").getAsDouble(), 0);
        assertEquals(2.5, voice.get("EndTime").getAsDouble(), 0);
    }

    @Test public void lineOnlyAndMixedStayLineTimed() {
        for (String lines : new String[]{"[{\"ts\":1,\"te\":2,\"x\":\"A B\"}]",
                "[" + LINE + ",{\"ts\":3,\"te\":4,\"x\":\"C\",\"l\":[]}]"}) {
            var result = run(TRACK, sync(lines));
            assertEquals("Line", result.lyrics().get("Type").getAsString());
            assertFalse(result.lyrics().toString().contains("Syllables"));
        }
    }

    @Test public void rejectBadClocksAndText() {
        for (String bad : new String[]{LINE.replace("0.1","0.2"), LINE.replace("0.1","-1"),
                LINE.replace("0.1","1.375"), LINE.replace("0.1","0.0004"), LINE.replace("2.5","31"),
                LINE.replace("2.5","1"), LINE.replace("2.5","1e100"), LINE.replace("Δ2","Ω2"),
                LINE.replace("\"ts\":", "\"ts\":1,\"ts\":"), LINE.replace("\"c\":\"B\"", "\"c\":false")}) {
            var result = run(TRACK, sync("[" + bad + "]"));
            assertEquals(bad, INVALID, result.base());
            assertNull(result.lyrics());
        }
        assertEquals(UNSUPPORTED, run(TRACK, sync("[" + LINE + "," + LINE + "]")).base());
    }

    @Test public void boundedStrictEnvelopeAndNestedJson() {
        for (String bad : new String[]{"","[]","[{}]", "[", BOTH + "[]", "[".repeat(40) + "]".repeat(40),
                "x".repeat(TimedLyricsParser.LIMIT), "Δ".repeat(140000)}) {
            assertEquals(INVALID, run(TRACK, sync(bad)).base());
        }
        assertEquals(INVALID, run(TRACK, new Reply(17, "{")).base());
        assertEquals(INVALID, run(TRACK.replace("\"track_id\":17", "\"track_id\":16,\"track_id\":17"), sync(BOTH)).base());
        assertEquals(UNSUPPORTED, run(TRACK, sync("{}")).base());
    }

    @Test public void exactRecordingAndEdition() {
        for (String bad : new String[]{TRACK.replace("Aa", "aa"), TRACK.replace("Set", "Set (Remaster)"),
                TRACK.replace("Fixture", "Fixture (Live)"), TRACK.replace("Unit", "Other")})
            assertEquals(MISMATCH, run(bad, sync(BOTH)).base());
        assertEquals(MISSING_IDENTITY, run(TRACK.replace("track_spotify_id","other"), sync(BOTH)).base());
        assertEquals(MISSING_IDENTITY, convert(null, metadata(TRACK), sync(BOTH), null, null).base());
        String entry = "{\"track\":" + TRACK + "}";
        assertEquals(AMBIGUOUS, convert(current(30000), ok("{\"track_list\":[" + entry + "," + entry + "]}"),
                sync(BOTH), null, null).base());
    }

    @Test public void durationToleranceInclusive() {
        for (int delta : new int[]{-2001,-2000,2000,2001})
            assertEquals(Math.abs(delta) <= 2000 ? HIT : MISMATCH,
                    convert(current(30000 + delta), metadata(TRACK), sync(BOTH), null, null).base());
    }

    @Test public void mismatchedRequestOrEchoCannotCrossRecordings() {
        assertEquals(MISMATCH, run(TRACK, new Reply(18, sync(BOTH).json())).base());
        assertEquals(MISMATCH, run(TRACK, new Reply(17, sync(BOTH).json().replace(":17,", ":18,"))).base());
        assertEquals(MISMATCH, convert(current(30000), metadata(TRACK), sync(BOTH),
                new Reply(18, ok(PAIR)), "fr").translation());
    }

    @Test public void deniedAndQuotaAreNotMisses() {
        assertEquals(RESTRICTED, run(TRACK.replace("restricted\":0","restricted\":1"), sync(BOTH)).base());
        int[] codes = {400,401,402,403,404,429,500,503};
        Status[] expected = {PROTOCOL,DENIED,QUOTA,DENIED,MISS,RATE_LIMITED,TRANSIENT,TRANSIENT};
        for (int i = 0; i < codes.length; i++) {
            var reply = new Reply(17, ok("{}").replace("200", String.valueOf(codes[i])));
            assertEquals(expected[i], run(TRACK, reply).base());
            assertNull(run(TRACK, reply).lyrics());
        }
    }

    @Test public void repeatedLinesHaveIndependentTranslations() {
        var result = translated(PAIR);
        assertEquals(HIT, result.translation());
        assertEquals("Un", lead(result,0).get("TranslatedText").getAsString());
        assertEquals("Deux", lead(result,1).get("TranslatedText").getAsString());
        assertEquals("fr", lead(result,1).get("TranslationLanguage").getAsString());
        assertFalse(lead(result,1).getAsJsonArray("Syllables").toString().contains("TranslatedText"));
    }

    @Test public void translationFailureIsAtomic() {
        for (String bad : new String[]{PAIR.replace("selected_language","unknown"), PAIR.replace("fr","fr-CA"),
                PAIR.replace("fr","de"), PAIR.replace("04.125]Deux","04.126]Deux"),
                PAIR.replace("04.125]Deux","01.125]Deux"), PAIR.replace("04.125]Δ","04.125]A"),
                PAIR.replace("\\n[00:04.125]Deux",""), PAIR.replace("Deux"," ")}) {
            var result = translated(bad);
            assertNotEquals(HIT, result.translation());
            assertEquals(run(TRACK, sync(BOTH)).lyrics(), result.lyrics());
        }
    }

    @Test public void lineAnchorIsIndependentOfFirstFragment() {
        var rich = sync(BOTH.replace("\"o\":0}", "\"o\":0.025}"));
        var result = convert(current(30000), metadata(TRACK), rich, new Reply(17, ok(PAIR)), "fr");
        assertEquals(HIT, result.translation());
        assertEquals(1.125, lead(result,0).get("StartTime").getAsDouble(), 0);
        assertEquals(1.15, lead(result,0).getAsJsonArray("Syllables").get(0)
                .getAsJsonObject().get("StartTime").getAsDouble(), 0);
    }

    @Test public void rejectConflictingSubtitleMetadataAndRestrictions() {
        for (String field : new String[]{"\"subtitle_length\":45,", "\"track_id\":18,", "\"subtitle_language\":\"de\","}) {
            var result = translated(PAIR.replace("\"selected_language\"", field + "\"selected_language\""));
            assertEquals(MISMATCH, result.translation());
            assertEquals(HIT, result.base());
        }
        assertEquals(RESTRICTED, translated(PAIR.replace("\"subtitle\":", "\"restricted\":1,\"subtitle\":")).translation());
        assertEquals(RESTRICTED, run(TRACK, new Reply(17, sync(BOTH).json()
                .replace("\"richsync\":", "\"restricted\":1,\"richsync\":"))).base());
    }

    @Test public void roundsAbsoluteFragmentTimesOnce() {
        String input = LINE.replace("1.125", "1.1254").replace("2.5", "2.5009").replace("0.1}", "0.1004}");
        var result = run(TRACK, sync("[" + input + "]"));
        assertEquals(HIT, result.base());
        var voice = lead(result, 0);
        assertEquals(2.501, voice.get("EndTime").getAsDouble(), 0);
        assertEquals(1.226, voice.getAsJsonArray("Syllables").get(1).getAsJsonObject()
                .get("StartTime").getAsDouble(), 0);
        for (String bad : new String[]{"0.10001", "0.1999", "1.3755"})
            assertEquals(INVALID, run(TRACK, sync("[" + input.replace("0.1004", bad) + "]")).base());
    }

    @Test public void pairedEndMarkersMustAgreeAndFollowVocals() {
        String marked = PAIR.replace("04.125]Δ2 B", "04.125]Δ2 B\\n[00:06.00]")
                .replace("Deux", "Deux\\n[00:06.00]");
        assertEquals(HIT, translated(marked).translation());
        assertEquals(2, translated(marked).lyrics().getAsJsonArray("Content").size());
        for (String bad : new String[]{marked.replace("Deux\\n[00:06.00]", "Deux"),
                marked.replace("Deux\\n[00:06.00]", "Deux\\n[00:06.01]"),
                marked.replace("06.00", "05.00"), marked.replace("06.00", "31.00"),
                marked.replace("06.00]", "06.00]X")}) {
            var result = translated(bad);
            assertNotEquals(HIT, result.translation());
            assertEquals(run(TRACK, sync(BOTH)).lyrics(), result.lyrics());
        }
    }

    @Test public void unpairedOrConflictingTranslationShapesCannotEnrich() {
        String sibling = PAIR.replace("04.125]Δ2 B\",", "04.125]Δ2 B\"},").replace("}}}", "}}");
        for (String input : new String[]{sibling, "{\"translations_list\":[]}",
                PAIR.replace("\"subtitle\":", "\"subtitle_translated\":{},\"subtitle\":")}) {
            var result = translated(input);
            assertEquals(UNSUPPORTED, result.translation());
            assertEquals(HIT, result.base());
            assertFalse(result.lyrics().toString().contains("TranslatedText"));
        }
    }

    @Test public void pairedCreditsRemainSeparateAndTrackingFieldsStayOut() {
        String pair = PAIR.replace("\"subtitle_translated\":", "\"lyrics_copyright\":\"Subtitle credit\","
                + "\"pixel_tracking_url\":\"https://example.invalid\",\"subtitle_translated\":")
                .replace("\"selected_language\":", "\"lyrics_copyright\":\"Translation credit\",\"selected_language\":");
        var result = translated(pair);
        assertEquals(HIT, result.translation());
        assertEquals("Fixture credit", result.lyrics().get("Copyright").getAsString());
        assertEquals("Subtitle credit", result.lyrics().get("SubtitleCopyright").getAsString());
        assertEquals("Translation credit", result.lyrics().get("TranslationCopyright").getAsString());
        assertFalse(result.lyrics().toString().contains("example.invalid"));
        assertFalse(translated(pair.replace("Deux", " ")).lyrics().has("SubtitleCopyright"));
    }

    @Test public void noTerritoryProofForRegionLimitedContent() {
        for (String rules : new String[]{"{\"allowed\":[\"FR\"],\"blocked\":[]}",
                "{\"allowed\":[],\"blocked\":[\"FR\"]}"}) {
            String field = "\"region_restriction\":" + rules + ",";
            assertEquals(RESTRICTED, translated(PAIR.replace("\"subtitle_translated\":", field + "\"subtitle_translated\":")).translation());
            assertEquals(RESTRICTED, run(TRACK.replace("\"track_id\":", field + "\"track_id\":"), sync(BOTH)).base());
        }
        assertEquals(INVALID, translated(PAIR.replace("\"selected_language\":",
                "\"region_restriction\":{},\"selected_language\":")).translation());
    }

    @Test public void contentIdentityMustAgreeAcrossEnvelopeAndItem() {
        var rich = sync(BOTH).json();
        for (String bad : new String[]{rich.replace("\"richsync\":", "\"track_id\":18,\"richsync\":"),
                rich.replace("\"richsync_body\":", "\"track_spotify_id\":\"Bb12345678901234567890\",\"richsync_body\":")})
            assertEquals(MISMATCH, run(TRACK, new Reply(17, bad)).base());
        assertEquals(MISMATCH, translated(PAIR.replace("\"subtitle\":", "\"track_id\":18,\"subtitle\":")).translation());
    }

    private static final class Scenario implements OfflineResponses {
        Request request = new Request(current(30000), false, false, null);
        final java.util.List<String> calls = new java.util.ArrayList<>();
        String track = TRACK;
        Reply rich = sync(BOTH);
        Reply pair = new Reply(17, ok(PAIR));
        Result result;
        java.util.function.Consumer<String> after = stage -> {};

        void run(LyricsSession session) {
            lookupOffline(session, () -> request, this, value -> result = value);
        }

        void stage(String name) {
            calls.add(name);
            after.accept(name);
        }

        public String metadata(String spotifyId) {
            assertEquals(ID, spotifyId);
            stage("metadata");
            return RichSyncLyricsTest.metadata(track);
        }

        public Reply richSync(long trackId) {
            assertEquals(17, trackId);
            stage("rich");
            return rich;
        }

        public Reply subtitles(long trackId, String language) {
            assertEquals(17, trackId);
            assertEquals("fr", language);
            stage("pair");
            return pair;
        }
    }

    @Test public void offlineLookupRequiresOptInAndSelection() {
        var fixture = new Scenario();
        try (var session = LyricsSession.open("native:consent", ID)) {
            fixture.run(session);
            fixture.request = new Request(current(30000), true, false, "fr");
            fixture.run(session);
            fixture.request = new Request(current(30000), false, true, "fr");
            fixture.run(session);
            assertTrue(fixture.calls.isEmpty());
            assertNull(fixture.result);
            fixture.request = new Request(current(30000), true, true, "fr");
            fixture.run(session);
            assertEquals(java.util.List.of("metadata", "rich", "pair"), fixture.calls);
            assertEquals(translated(PAIR), fixture.result);
        }
    }

    @Test public void noLaterStageAfterMismatchOrQuota() {
        var fixture = new Scenario();
        fixture.request = new Request(current(30000), true, true, "fr");
        try (var session = LyricsSession.open("api:ordering", ID)) {
            fixture.track = TRACK.replace("Set", "Set (Live)");
            fixture.run(session);
            assertEquals(MISMATCH, fixture.result.base());
            assertEquals(java.util.List.of("metadata"), fixture.calls);
            fixture.track = TRACK;
            fixture.rich = new Reply(17, ok("{}").replace("200", "402"));
            fixture.run(session);
            assertEquals(QUOTA, fixture.result.base());
            assertEquals(java.util.List.of("metadata", "metadata", "rich"), fixture.calls);
        }
    }

    @Test public void onlySupportedExplicitLanguageReadsTranslation() {
        for (String language : new String[]{null, "", "fr-CA", "zz"}) {
            var fixture = new Scenario();
            fixture.request = new Request(current(30000), true, true, language);
            try (var session = LyricsSession.open("native:language", ID)) {
                fixture.run(session);
                assertEquals(HIT, fixture.result.base());
                assertEquals(language == null ? NOT_REQUESTED : UNSUPPORTED, fixture.result.translation());
                assertEquals(java.util.List.of("metadata", "rich"), fixture.calls);
            }
        }
    }

    @Test public void translationThrottlePreservesBaseAndIsNotCached() {
        var fixture = new Scenario();
        fixture.request = new Request(current(30000), true, true, "fr");
        try (var session = LyricsSession.open("api:throttle", ID)) {
            fixture.pair = new Reply(17, ok("{}").replace("200", "429"));
            fixture.run(session);
            assertEquals(RATE_LIMITED, fixture.result.translation());
            assertEquals(run(TRACK, sync(BOTH)).lyrics(), fixture.result.lyrics());
            fixture.pair = new Reply(17, ok(PAIR));
            fixture.run(session);
            assertEquals(HIT, fixture.result.translation());
            assertEquals(6, fixture.calls.size());
        }
    }

    @Test public void optOutAndStaleRequestsCannotPublish() {
        for (var next : new Request[]{new Request(current(30000), false, true, "fr"),
                new Request(current(30000), true, false, "fr"), new Request(current(30001), true, true, "fr"),
                new Request(current(30000), true, true, "de"), null}) {
            var fixture = new Scenario();
            fixture.request = new Request(current(30000), true, true, "fr");
            fixture.after = stage -> fixture.request = next;
            try (var session = LyricsSession.open("native:stale", ID)) {
                assertThrows(CancellationException.class, () -> fixture.run(session));
                assertEquals(java.util.List.of("metadata"), fixture.calls);
                assertNull(fixture.result);
            }
        }
    }

    @Test public void closingViewAtAnyStagePreventsPublication() {
        for (String stop : new String[]{"metadata", "rich", "pair"}) {
            var fixture = new Scenario();
            fixture.request = new Request(current(30000), true, true, "fr");
            try (var session = LyricsSession.open("api:teardown", ID)) {
                fixture.after = stage -> { if (stop.equals(stage)) LyricsSession.cancelExtension(ID); };
                assertThrows(CancellationException.class, () -> fixture.run(session));
                assertEquals(stop, fixture.calls.get(fixture.calls.size() - 1));
                assertNull(fixture.result);
            }
        }
    }

    @Test(expected = CancellationException.class) public void interruptionPropagates() {
        Thread.currentThread().interrupt();
        try { translated(PAIR); } finally { Thread.interrupted(); }
    }
}
