package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner;
import com.lenerd46.spotifyplus.hooks.WordTimedLyrics.Outcome;
import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.LRCLIB;
import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.LYRICS_PLUS;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class Phase5LyricsTest {
    private static JsonObject json(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }

    @Test public void wavDurationUsesExactTrackIdentityInsteadOfArtistCredits() {
        String id = "2ZODsvze7elDpCrVeHCWLo";
        String uri = "spotify:track:" + id;
        assertEquals(316440L, LocalLyricsAlignment.verifiedDuration(uri, 316440L, "unrelated", 42000L));
        assertEquals(316440L, LocalLyricsAlignment.verifiedDuration(uri, 0L, uri, 316440L));
        assertEquals(316440L, LocalLyricsAlignment.verifiedDuration(uri, 0L, id, 316440L));
        assertEquals(0L, LocalLyricsAlignment.verifiedDuration(uri, 0L, "spotify:track:abcdefghijklmnopqrstuv", 316440L));
        assertEquals(0L, LocalLyricsAlignment.verifiedDuration(uri, 0L, null, 316440L));
        assertEquals(0L, LocalLyricsAlignment.verifiedDuration(uri, 0L, id, -1L));
        assertEquals(0L, LocalLyricsAlignment.verifiedDuration("spotify:episode:" + id, 316440L, id, 316440L));
    }

    @Test public void wavEligibilityDistinguishesMissingDurationFromIneligibleLyrics() {
        var lineLyrics = json("""
                {"Type":"Line","Content":[{"Type":"Vocal","StartTime":1,"EndTime":2,"Text":"Test"}]}
                """);
        assertNull(LocalLyricsAlignment.unavailableReason(lineLyrics, 316440L));
        assertTrue(LocalLyricsAlignment.unavailableReason(lineLyrics, 0L).contains("duration"));
        assertTrue(LocalLyricsAlignment.unavailableReason(lineLyrics, 480001L).contains("eight minutes"));
        assertTrue(LocalLyricsAlignment.unavailableReason(json("{\"Type\":\"Syllable\"}"), 316440L).contains("line-timed"));
    }

    @Test public void syncUsesSourceTimingEvenWhenDisplayedAsLines() {
        var words = json("""
                {"Type":"Syllable","Source":"LyricsPlus","Content":[{"Type":"Vocal","Lead":{
                    "StartTime":1,"EndTime":2,"Syllables":[{"Text":"Ex","IsPartOfWord":true},{"Text":"ample"}]
                }}]}
                """);
        var lines = WordTimedLyrics.lineDisplay(words);
        assertFalse(WordTimedLyrics.canSync(null));
        assertFalse(WordTimedLyrics.canSync(words));
        assertFalse(WordTimedLyrics.canSync(json("{\"Type\":\"Line\"}")));
        assertTrue(WordTimedLyrics.canSync(lines));
        assertEquals("Example", lines.getAsJsonArray("Content").get(0).getAsJsonObject().get("Text").getAsString());
        assertEquals("Syllable", words.get("Type").getAsString());
    }

    private static JsonObject mergeRow(String target, String donor) {
        var result = json("{\"EndTime\":12,\"Content\":[" + target + "]}");
        var source = json("{\"Source\":\"Fixture\",\"Content\":[" + donor + "]}");
        var before = source.deepCopy();
        WordTimedLyrics.enrich(result, source);
        assertEquals(before, source);
        return result.getAsJsonArray("Content").get(0).getAsJsonObject();
    }

    @Test public void skippedChorusAndSharedCandidatesCannotShiftOrReuseDonors() {
        var target = json("""
                {"Content":[{"Text":"A","StartTime":1},{"Text":"A","StartTime":1.4},
                 {"Text":"A","StartTime":4},{"Text":"A","StartTime":7},{"Text":"A","StartTime":9}]}
                """);
        var donor = json("""
                {"LyricOffset":0.25,"Content":[
                  {"Text":"a","StartTime":8.25,"RomanizedText":"Last"},
                  {"Text":"A","StartTime":1,"RomanizedText":"Ambiguous"},
                  {"Text":"A","StartTime":3.75,"RomanizedText":"Middle"}]}
                """);
        var rows = WordTimedLyrics.enrich(target, donor).getAsJsonArray("Content");
        for (int i : List.of(0, 1, 3)) assertFalse(rows.get(i).getAsJsonObject().has("RomanizedText"));
        assertEquals("Middle", rows.get(2).getAsJsonObject().get("RomanizedText").getAsString());
        assertEquals("Last", rows.get(4).getAsJsonObject().get("RomanizedText").getAsString());
        assertEquals(8.25, donor.getAsJsonArray("Content").get(0).getAsJsonObject().get("StartTime").getAsDouble(), 0);
    }

    @Test public void timedAndPlainAuxiliariesCannotBeSplicedAcrossProviders() {
        var row = mergeRow("""
                {"StartTime":1,"Text":"A","TranslationLanguage":"fr",
                 "Translation":[{"StartTime":1,"EndTime":2,"Text":"Old"}],"RomanizedText":"Keep"}
                """, """
                {"StartTime":1,"Text":"A","TranslationLanguage":"de","TranslatedText":"New",
                 "Pronunciation":[{"StartTime":1,"EndTime":2,"Text":"Other"}]}
                """);
        assertEquals("fr", row.get("TranslationLanguage").getAsString());
        assertFalse(row.has("TranslatedText"));
        assertFalse(row.has("Pronunciation"));
        assertEquals("Keep", row.get("RomanizedText").getAsString());
    }

    @Test public void conflictingDonorFieldsAreRejectedIndependently() {
        String target = "{\"Text\":\"A\",\"StartTime\":1}";
        var row = mergeRow(target, """
                {"Lead":{"StartTime":1,"Text":"A","TranslatedText":"First","TranslationLanguage":"fr",
                         "RomanizedText":"Read","RomanizationLanguage":"ja-Latn"},
                 "TranslatedText":"Second","TranslationLanguage":"de"}
                """);
        assertFalse(row.has("TranslatedText"));
        assertEquals("Read", row.get("RomanizedText").getAsString());
        assertEquals("ja-Latn", row.get("RomanizationLanguage").getAsString());
        var other = mergeRow(target, """
                {"Lead":{"StartTime":1,"Text":"A","RomanizedText":"One"},
                 "RomanizedText":"Two","TranslationLanguage":"und","TranslatedText":"Unknown"}
                """);
        assertFalse(other.has("RomanizedText"));
        assertFalse(other.has("TranslatedText"));
    }

    @Test public void duetAndBackingRespectExistingRolesAndOccurrenceBounds() {
        String target = "{\"Lead\":{\"Text\":\"A (Echo)\",\"StartTime\":1,\"EndTime\":2}}";
        String donor = """
                {"Text":"A (Echo)","StartTime":1,"OppositeAligned":true,
                 "Background":[{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"Back","StartTime":1,"EndTime":2}]}]}
                """;
        var valid = mergeRow(target, donor);
        assertTrue(valid.get("OppositeAligned").getAsBoolean());
        assertTrue(valid.has("Background"));
        for (String bad : List.of(donor.replace("Back\"", "Echo\""),
                donor.replace(":1,\"EndTime\":2", ":6,\"EndTime\":7"),
                donor.replace("\"Syllables\"", "\"TranslatedText\":\"Untagged\",\"Syllables\""))) {
            assertFalse(mergeRow(target, bad).has("Background"));
        }
        var fixed = mergeRow(target.replace("{\"Lead\"", "{\"OppositeAligned\":false,\"Lead\""), donor);
        assertFalse(fixed.get("OppositeAligned").getAsBoolean());
        assertFalse(fixed.has("Background"));
    }

    @Test public void auxiliaryClocksMustBelongToThisOccurrenceAndStayOrdered() {
        String target = "{\"Text\":\"A\",\"StartTime\":1,\"EndTime\":2}";
        String donor = """
                {"StartTime":1,"EndTime":2,"Text":"A","TranslationLanguage":"en",
                 "Translation":[{"StartTime":1,"EndTime":1.4,"Text":"X"},{"StartTime":1.5,"EndTime":2,"Text":"Y"}]}
                """;
        assertEquals(2, mergeRow(target, donor).getAsJsonArray("Translation").size());
        for (String bad : List.of(donor.replace("1.5", "1.3"), donor.replace("1.5", "2.1"),
                """
                {"StartTime":1,"EndTime":2,"Text":"A","TranslationLanguage":"en",
                 "Translation":[{"StartTime":6,"EndTime":7,"Text":"Later"}]}
                """)) {
            assertFalse(mergeRow(target, bad).has("Translation"));
        }
    }

    @Test public void backingAndWordReadingsStayWithTheirOwnVoice() {
        String target = """
                {"Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"A","RomanizedText":"Keep"}]}}
                """;
        String source = """
                {"Text":"A","StartTime":1,"RomanizedText":"Other",
                 "Background":[{"StartTime":1,"EndTime":2,
                 "Syllables":[{"Text":"B","StartTime":1,"EndTime":2,"RomanizedText":"Backing"}]}]}
                """;
        var row = mergeRow(target, source);
        assertFalse(row.getAsJsonObject("Lead").has("RomanizedText"));
        assertTrue(row.getAsJsonArray("Background").toString().contains("Backing"));
        assertEquals(row, mergeRow(row.toString(), source.replace("Backing", "Replacement")));
    }

    @Test public void identicalTimestampDuplicatesAreAmbiguousInEitherDirection() {
        String row = "{\"Text\":\"Same\",\"StartTime\":1,\"RomanizedText\":\"Reading\"}";
        String single = "{\"Text\":\"Same\",\"StartTime\":1}";
        assertFalse(mergeRow(single, row + "," + row).has("RomanizedText"));
        assertFalse(mergeRow(single + "," + single, row).has("RomanizedText"));
    }

    @Test public void existingDonorCreditCannotBeReplacedOrMisapplied() {
        var target = json("""
                {"EnrichmentSource":"First","Content":[{"Text":"A","StartTime":1}]}
                """);
        var donor = json("""
                {"Source":"Second","Content":[{"Text":"A","StartTime":1,"RomanizedText":"Other"}]}
                """);
        assertEquals(target.deepCopy(), WordTimedLyrics.enrich(target, donor));
    }

    @Test public void repeatedLinesArePairedByTimeAndExtrasNeedOneThirdCoverage() {
        var original = json("""
                {"Type":"Line","Content":[
                    {"StartTime":1,"Text":"Repeat","TranslatedText":"First","TranslationLanguage":"en"},
                    {"StartTime":4,"Text":"Repeat","TranslatedText":"Second","TranslationLanguage":"en"},
                    {"StartTime":8,"Text":"Different"}
                ]}
                """);
        var result = json("""
                {"Type":"Line","Content":[{"StartTime":1.3,"Text":"Repeat"},
                    {"StartTime":4.3,"Text":"Repeat"},{"StartTime":8,"Text":"Other"}]}
                """);
        var enriched = WordTimedLyrics.enrich(result.deepCopy(), original);
        assertEquals("First", enriched.getAsJsonArray("Content").get(0).getAsJsonObject().get("TranslatedText").getAsString());
        assertEquals("Second", enriched.getAsJsonArray("Content").get(1).getAsJsonObject().get("TranslatedText").getAsString());
        assertTrue(enriched.has("EnrichmentSource"));
        original.getAsJsonArray("Content").add(json("{\"StartTime\":1.4,\"Text\":\"Repeat\"}"));
        assertFalse(WordTimedLyrics.enrich(result, original).has("EnrichmentSource"));
    }

    @Test public void defaultAlignmentAloneDoesNotClaimEnrichment() {
        var target = json("""
                {"Content":[{"StartTime":1,"Text":"Repeat"}]}
                """);
        var source = json("""
                {"Content":[{"StartTime":1,"Text":"Repeat","OppositeAligned":false}]}
                """);
        assertFalse(WordTimedLyrics.enrich(target, source).has("EnrichmentSource"));
        assertFalse(target.getAsJsonArray("Content").get(0).getAsJsonObject().has("OppositeAligned"));
    }

    @Test public void onlySecondRepeatedVocalReceivesDuetAndBacking() {
        var target = json("""
                {"EndTime":8,"Content":[{"Lead":{"StartTime":1,"Text":"Repeat"}},
                  {"Lead":{"StartTime":5,"Text":"Repeat"}}]}
                """);
        var source = json("""
                {"Source":"Secondary","Content":[{"StartTime":5,"Text":"Repeat","OppositeAligned":true,
                "Background":[{"StartTime":5,"EndTime":6,"Syllables":[{"Text":"Echo","StartTime":5,"EndTime":6}]}]},
                {"StartTime":1,"Text":"Repeat","OppositeAligned":false}]}
                """);
        var merged = WordTimedLyrics.enrich(target, source);
        var rows = merged.getAsJsonArray("Content");
        assertFalse(rows.get(0).getAsJsonObject().has("Background"));
        assertTrue(rows.get(1).getAsJsonObject().get("OppositeAligned").getAsBoolean());
        assertEquals(1, rows.get(1).getAsJsonObject().getAsJsonArray("Background").size());
        assertEquals("Secondary", merged.get("EnrichmentSource").getAsString());
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            String report = merged.get("PlusMergeQA").getAsString();
            assertTrue(report.contains("repeated matches 2"));
            assertTrue(report.contains("Background=1"));
            assertTrue(report.contains("Background=5000"));
            assertTrue(report.contains("OppositeAligned=5000"));
            assertFalse(report.contains("Repeat"));
        }
    }

    @Test public void groupLevelRomanizedAndTranslatedFieldsEnrichMatchingRepeatedOccurrencesOnly() {
        var target = json("""
                {"Type":"Line","EndTime":12,"Content":[
                  {"StartTime":1,"EndTime":2,"Text":"Repeat"},
                  {"StartTime":5,"EndTime":6,"Text":"Repeat"},
                  {"StartTime":9,"EndTime":10,"Text":"Untagged"}
                ]}
                """);
        var source = json("""
                {"Type":"Syllable","Source":"Original lyrics","Content":[
                  {"Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"Repeat","StartTime":1,"EndTime":2}]}},
                  {"Lead":{"StartTime":5,"EndTime":6,"Syllables":[{"Text":"Repeat","StartTime":5,"EndTime":6}]},
                   "RomanizedText":"Ri-pit","TranslatedText":"Again","TranslationLanguage":"en"},
                  {"Lead":{"StartTime":9,"EndTime":10,"Syllables":[{"Text":"Untagged","StartTime":9,"EndTime":10}]},
                   "RomanizedText":"Un-tag","TranslatedText":"NoLang"}
                ]}
                """);
        var merged = WordTimedLyrics.enrich(target.deepCopy(), source);
        var rows = merged.getAsJsonArray("Content");
        assertFalse(rows.get(0).getAsJsonObject().has("RomanizedText"));
        assertFalse(rows.get(0).getAsJsonObject().has("TranslatedText"));
        assertEquals("Ri-pit", rows.get(1).getAsJsonObject().get("RomanizedText").getAsString());
        assertEquals("Again", rows.get(1).getAsJsonObject().get("TranslatedText").getAsString());
        assertEquals("en", rows.get(1).getAsJsonObject().get("TranslationLanguage").getAsString());
        assertEquals("Un-tag", rows.get(2).getAsJsonObject().get("RomanizedText").getAsString());
        assertFalse(rows.get(2).getAsJsonObject().has("TranslatedText"));
        assertEquals("Original lyrics", merged.get("EnrichmentSource").getAsString());
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            String report = merged.get("PlusMergeQA").getAsString();
            assertTrue(report.contains("RomanizedText=2"));
            assertTrue(report.contains("TranslatedText=1"));
            assertTrue(report.contains("RomanizedText=5000"));
            assertTrue(report.contains("TranslatedText=5000"));
        }

        // Existing target group-level RomanizedText/TranslatedText must not be overwritten.
        var syllableTarget = json("""
                {"Type":"Syllable","EndTime":10,"Content":[
                  {"Lead":{"StartTime":5,"EndTime":6,"Syllables":[{"Text":"Repeat","StartTime":5,"EndTime":6}]},
                   "RomanizedText":"ExistingRom","TranslatedText":"ExistingTr","TranslationLanguage":"en"}
                ]}
                """);
        var syllableSource = json("""
                {"Type":"Syllable","Source":"Secondary","Content":[
                  {"Lead":{"StartTime":5,"EndTime":6,"Syllables":[{"Text":"Repeat","StartTime":5,"EndTime":6}]},
                   "RomanizedText":"NewRom","TranslatedText":"NewTr","TranslationLanguage":"en"}
                ]}
                """);
        var unchanged = WordTimedLyrics.enrich(syllableTarget, syllableSource);
        assertFalse(unchanged.has("EnrichmentSource"));
        assertFalse(unchanged.getAsJsonArray("Content").get(0).getAsJsonObject().getAsJsonObject("Lead").has("RomanizedText"));
        assertFalse(unchanged.getAsJsonArray("Content").get(0).getAsJsonObject().getAsJsonObject("Lead").has("TranslatedText"));
    }

    @Test public void deserializesGroupAndLeadRomanizedTranslatedAndLanguageFields() {
        var gson = new com.google.gson.Gson();
        var groupLevelSet = gson.fromJson("""
                {"Type":"Vocal","OppositeAligned":true,
                 "Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"안녕","StartTime":1,"EndTime":2}]},
                 "RomanizedText":"annyeong","TranslatedText":"Hello","TranslationLanguage":"en"}
                """, com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.SyllableVocalSet.class);
        assertEquals("annyeong", groupLevelSet.romanizedText);
        assertEquals("Hello", groupLevelSet.translatedText);
        assertEquals("en", groupLevelSet.translationLanguage);

        // Enriched syllable targets write copied fields onto Lead; SyllableVocal must preserve all three.
        var leadTarget = json("""
                {"Type":"Syllable","EndTime":10,"Content":[
                  {"Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"안녕","StartTime":1,"EndTime":2}]}}
                ]}
                """);
        var groupSource = json("""
                {"Type":"Syllable","Source":"Original lyrics","Content":[
                  {"Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"안녕","StartTime":1,"EndTime":2}]},
                   "RomanizedText":"annyeong","TranslatedText":"Hello","TranslationLanguage":"en"}
                ]}
                """);
        var enriched = WordTimedLyrics.enrich(leadTarget, groupSource);
        var enrichedSet = gson.fromJson(
                enriched.getAsJsonArray("Content").get(0),
                com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.SyllableVocalSet.class);
        assertEquals("annyeong", enrichedSet.lead.romanizedText);
        assertEquals("Hello", enrichedSet.lead.translatedText);
        assertEquals("en", enrichedSet.lead.translationLanguage);

        var lineVocal = gson.fromJson("""
                {"Type":"Vocal","StartTime":1,"EndTime":2,"Text":"안녕",
                 "RomanizedText":"annyeong","TranslatedText":"Hello","TranslationLanguage":"en"}
                """, com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.LineVocal.class);
        assertEquals("annyeong", lineVocal.romanizedText);
        assertEquals("Hello", lineVocal.translatedText);
        assertEquals("en", lineVocal.translationLanguage);

        var staticLine = gson.fromJson("""
                {"Text":"안녕","RomanizedText":"annyeong"}
                """, com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.TextMetadata.class);
        assertEquals("annyeong", staticLine.romanizedText);
    }

    @Test public void lineDisplayPreservesGroupRomanizationAndTaggedTranslationWithoutGuessingLanguage() {
        var words = json("""
                {"Type":"Syllable","Source":"Original lyrics","Content":[
                  {"Type":"Vocal","OppositeAligned":true,
                   "Lead":{"StartTime":1,"EndTime":2,"Syllables":[{"Text":"안녕","StartTime":1,"EndTime":2}]},
                   "RomanizedText":"annyeong","TranslatedText":"Hello","TranslationLanguage":"en"},
                  {"Type":"Vocal",
                   "Lead":{"StartTime":3,"EndTime":4,"Syllables":[{"Text":"세상","StartTime":3,"EndTime":4}]},
                   "RomanizedText":"sesang","TranslatedText":"Untagged"}
                ]}
                """);
        var lines = WordTimedLyrics.lineDisplay(words);
        var content = lines.getAsJsonArray("Content");
        var first = content.get(0).getAsJsonObject();
        assertEquals("annyeong", first.get("RomanizedText").getAsString());
        assertEquals("Hello", first.get("TranslatedText").getAsString());
        assertEquals("en", first.get("TranslationLanguage").getAsString());
        assertTrue(first.get("OppositeAligned").getAsBoolean());

        var second = content.get(1).getAsJsonObject();
        assertEquals("sesang", second.get("RomanizedText").getAsString());
        assertFalse(second.has("TranslatedText"));
        assertFalse(second.has("TranslationLanguage"));
    }

    @Test public void lyricsPlusValidatesRecordingAndCarriesBackgroundAndSinger() {
        var track = new SpotifyTrack("Song", "Artist", "Album", "", 0, "", 0, "", 30_000, false);
        var response = json("""
                {"type":"Word","metadata":{"title":"Song","artist":"Artist","album":"Album","totalDuration":"0:30.000",
                  "source":"Apple","agents":{"one":{"type":"person"},"two":{"type":"person"}}},
                 "lyrics":[
                   {"time":1000,"duration":1000,"text":"Hello", "element":{"singer":"one"},
                    "syllabus":[{"time":1000,"duration":500,"text":"Hello"}]},
                   {"time":3000,"duration":1000,"text":"World", "element":{"singer":"two"},
                    "syllabus":[{"time":3000,"duration":500,"text":"World"},{"time":3200,"duration":400,"text":"Echo","isBackground":true}]}
                 ]}
                """);
        var result = json(WordTimedLyrics.convertLyricsPlus(response, track, 30_000));
        assertEquals("Apple", result.get("UpstreamSource").getAsString());
        var second = result.getAsJsonArray("Content").get(1).getAsJsonObject();
        assertTrue(second.get("OppositeAligned").getAsBoolean());
        assertEquals(1, second.getAsJsonArray("Background").size());
        assertNull(WordTimedLyrics.convertLyricsPlus(response, track, 25_000));
        response.getAsJsonObject("metadata").addProperty("album", "Live");
        assertNull(WordTimedLyrics.convertLyricsPlus(response, track, 30_000));
    }

    @Test public void geniusRejectsAmbiguousMatchesAndUsesBestSameSongAnnotation() {
        var search = json("""
                {"sections":[{"hits":[
                  {"result":{"id":10,"title":"Song","primary_artist":{"name":"Artist"}}},
                  {"result":{"id":20,"title":"Song (Live)","primary_artist":{"name":"Artist"}}}
                ]}]}
                """);
        assertEquals(10L, GeniusLyrics.exactSong(search, "song", "ARTIST"));
        search.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("hits").add(
                json("{\"result\":{\"id\":30,\"title\":\"Song\",\"primary_artist\":{\"name\":\"Artist\"}}}"));
        assertEquals(0L, GeniusLyrics.exactSong(search, "Song", "Artist"));
        var notes = GeniusLyrics.annotations(json("""
                {"referents":[{"song_id":10,"fragment":"One","annotations":[
                  {"votes_total":-1,"body":{"plain":"Rejected"}},
                  {"votes_total":4,"body":{"plain":"Good"}},
                  {"votes_total":10,"body":{"plain":"?"}}
                ]},{"song_id":20,"fragment":"One","annotations":[{"votes_total":50,"body":{"plain":"Other song"}}]}]}
                """), 10);
        assertEquals("Good", notes.get("One").text());
    }

    @Test public void localWavRejectsMismatchedOrTruncatedInputAndAlignsExactWords() throws Exception {
        ByteBuffer wav = ByteBuffer.allocate(44 + 32000).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R','I','F','F'}).putInt(32036).put(new byte[]{'W','A','V','E','f','m','t',' '})
                .putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000)
                .putShort((short)2).putShort((short)16).put(new byte[]{'d','a','t','a'}).putInt(32000);
        assertEquals(16000, LocalLyricsAlignment.readWav(new ByteArrayInputStream(wav.array()), 1000).length);
        assertThrows(IOException.class, () -> LocalLyricsAlignment.readWav(new ByteArrayInputStream(wav.array()), 6000));
        assertThrows(IOException.class, () -> LocalLyricsAlignment.readWav(new ByteArrayInputStream(wav.array(), 0, 47), 1000));
        // The model alphabet maps E and T to labels 5 and 6, with 4 as a word separator.
        float[][] logits = logits(0, 5, 5, 6, 4);
        var match = LocalLyricsAlignment.match(List.of("Et"), logits, 1.0);
        assertNotNull(match);
        assertEquals(1.02, match.get("StartTime").getAsDouble(), 0.0001);
        assertEquals(1.08, match.get("EndTime").getAsDouble(), 0.0001);
        assertNull(LocalLyricsAlignment.match(List.of("TE"), logits, 1.0));
        assertNull(LocalLyricsAlignment.match(List.of("ET"), logits(5, 6, 4, 5, 6, 4), 1.0));
    }

    private static float[][] logits(int... labels) {
        float[][] frames = new float[labels.length][32];
        for (int i = 0; i < labels.length; i++) frames[i][labels[i]] = 1;
        return frames;
    }

    @Test public void alignmentIgnoresStandaloneSymbolsAndNormalizesApostrophes() {
        var words = LocalLyricsAlignment.lyricWords(" ♪ (I’m) … ");
        assertEquals(List.of("(I’m)"), words);
        var result = LocalLyricsAlignment.match(words, logits(10, 27, 17, 4), 1.0);
        assertNotNull(result);
        assertEquals("(I’m)", result.getAsJsonArray("Syllables").get(0).getAsJsonObject().get("Text").getAsString());
    }

    @Test public void forcedAlignmentUsesExpectedTextWithoutExactGreedyTranscript() {
        float[][] frames = logits(0, 5, 5, 0, 6, 0, 0);
        for (float[] frame : frames) for (int i = 0; i < frame.length; i++) frame[i] *= 10;
        frames[4][7] = 10.1f;
        var aligned = LocalLyricsAlignment.forcedMatch(List.of("Et"), frames, 1.0);
        assertNotNull(aligned);
        assertTrue(aligned.get("StartTime").getAsDouble() >= 1.02);
        assertTrue(aligned.get("StartTime").getAsDouble() <= 1.04);
        assertEquals(1.10, aligned.get("EndTime").getAsDouble(), 0.001);
        assertNull(LocalLyricsAlignment.forcedMatch(List.of("unsupported-字"), frames, 0));
    }

    private static final String TEST_ALPHABET = "ETAONIHSRDLUMWCFGYPBVK'XJQZ";

    private static int charLabel(char c) {
        int idx = TEST_ALPHABET.indexOf(Character.toUpperCase(c));
        assertTrue("Missing character in alphabet: " + c, idx >= 0);
        return idx + 5;
    }

    private static float[][] confidentWordLogits(int leadingBlanks, int trailingBlanks, String... words) {
        java.util.List<Integer> seq = new java.util.ArrayList<>();
        for (int i = 0; i < leadingBlanks; i++) seq.add(0);
        for (int w = 0; w < words.length; w++) {
            if (w > 0) seq.add(4); // '|' word separator
            String word = words[w];
            for (int c = 0; c < word.length(); c++) {
                int label = charLabel(word.charAt(c));
                if (!seq.isEmpty() && seq.get(seq.size() - 1) == label) seq.add(0);
                seq.add(label);
            }
        }
        for (int i = 0; i < trailingBlanks; i++) seq.add(0);
        float[][] frames = new float[seq.size()][32];
        for (int t = 0; t < seq.size(); t++) frames[t][seq.get(t)] = 10f;
        return frames;
    }

    private static float[] sineAudio(int samples, double amplitude) {
        float[] pcm = new float[samples];
        for (int i = 0; i < samples; i++) {
            pcm[i] = (float) (amplitude * Math.sin(2.0 * Math.PI * 220.0 * i / 16000.0));
        }
        return pcm;
    }

    @Test public void forcedAlignmentAvoidsFreePrefixLateCollapseAndAcceptsWordSeparators() {
        // Frames 0..1: blank; Frames 2..5: T R U E; Frame 6: '|'; Frames 7..8: T O;
        // Frames 9..28: sustained noisy accompaniment where P(blank) < 1 so log P(blank) < 0.
        float[][] frames = new float[29][32];
        frames[0][0] = 8f;
        frames[1][0] = 8f;
        frames[2][charLabel('T')] = 9f;
        frames[3][charLabel('R')] = 9f;
        frames[4][charLabel('U')] = 9f;
        frames[5][charLabel('E')] = 9f;
        frames[6][4] = 9f; // native wav2vec2 '|' word separator
        frames[7][charLabel('T')] = 9f;
        frames[8][charLabel('O')] = 9f;
        for (int t = 9; t < 29; t++) {
            frames[t][0] = 1.5f;
            for (int k = 5; k < 15; k++) frames[t][k] = 1.2f;
        }
        var aligned = LocalLyricsAlignment.forcedMatch(List.of("True", "to"), frames, 1.0);
        assertNotNull(aligned);
        var syllables = aligned.getAsJsonArray("Syllables");
        assertEquals(2, syllables.size());
        var firstWord = syllables.get(0).getAsJsonObject();
        var secondWord = syllables.get(1).getAsJsonObject();
        assertEquals("True", firstWord.get("Text").getAsString());
        assertEquals(1.04, firstWord.get("StartTime").getAsDouble(), 0.021);
        assertEquals(1.12, firstWord.get("EndTime").getAsDouble(), 0.021);
        assertEquals("to", secondWord.get("Text").getAsString());
        assertEquals(1.14, secondWord.get("StartTime").getAsDouble(), 0.021);
        assertEquals(1.18, secondWord.get("EndTime").getAsDouble(), 0.021);
    }

    @Test public void forcedAlignmentRejectsSilenceFlatNoiseMismatchedSpeechAndNonLatinTokens() {
        float[][] blankOnly = confidentWordLogits(25, 0);
        assertNull(LocalLyricsAlignment.forcedMatch(List.of("How", "many"), blankOnly, 0.0));

        float[][] flatNoise = new float[25][32]; // uniform 1/32 probabilities
        assertNull(LocalLyricsAlignment.forcedMatch(List.of("How", "many"), flatNoise, 0.0));

        float[][] unrelatedSpeech = confidentWordLogits(3, 4, "ONE", "TWO");
        assertNull(LocalLyricsAlignment.forcedMatch(List.of("How", "many"), unrelatedSpeech, 0.0));

        // Short token containing non-Latin script must be rejected even when logits.length >> labels.size()
        float[][] validA = confidentWordLogits(3, 10, "A");
        assertNull(LocalLyricsAlignment.forcedMatch(List.of("a-字"), validA, 0.0));

        // Hyphenated English compound word must align cleanly and preserve exact display text
        float[][] hyphenated = confidentWordLogits(2, 3, "SELFAWARE");
        var matched = LocalLyricsAlignment.forcedMatch(List.of("self-aware"), hyphenated, 2.0);
        assertNotNull(matched);
        assertEquals("self-aware", matched.getAsJsonArray("Syllables").get(0).getAsJsonObject().get("Text").getAsString());
    }

    @Test public void alignAudioRejectsDigitalSilenceAndQuietRoomNoiseWithClearMessage() {
        var source = json("""
                {"Type":"Line","Content":[
                  {"Type":"Vocal","StartTime":0.5,"EndTime":2.5,"Text":"How many hands"}
                ]}
                """);
        float[] digitalSilence = new float[16000 * 3];
        var err1 = assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                source, 3000L, digitalSilence,
                clip -> confidentWordLogits(4, 4, "HOW", "MANY", "HANDS"), () -> {}));
        assertTrue(err1.getMessage().toLowerCase(java.util.Locale.ROOT).contains("silent"));

        // -62 dBFS room noise floor (RMS ~ 0.0008, variance ~ 6.4e-7 > 1e-7) must also be rejected as too quiet
        float[] quietNoise = new float[16000 * 3];
        java.util.Random rng = new java.util.Random(42L);
        for (int i = 0; i < quietNoise.length; i++) quietNoise[i] = (float) (rng.nextGaussian() * 0.0008);
        var err2 = assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                source, 3000L, quietNoise,
                clip -> confidentWordLogits(4, 4, "HOW", "MANY", "HANDS"), () -> {}));
        assertTrue(err2.getMessage().toLowerCase(java.util.Locale.ROOT).contains("silent")
                || err2.getMessage().toLowerCase(java.util.Locale.ROOT).contains("quiet"));
    }

    @Test public void alignAudioRejectsWeakAggregateConfidenceAcrossTrack() {
        var source = json("""
                {"Type":"Line","Content":[
                  {"Type":"Vocal","StartTime":0.5,"EndTime":2.5,"Text":"Horizon call us to"},
                  {"Type":"Vocal","StartTime":2.8,"EndTime":4.8,"Text":"A place where love is found"}
                ]}
                """);
        float[] audio = sineAudio(16000 * 5, 0.15);
        // Construct weak emissions where only 1 frame has a slight character preference and all other frames are blank
        var err = assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                source, 5000L, audio, clip -> {
                    float[][] weak = new float[45][32];
                    for (int t = 0; t < weak.length; t++) weak[t][0] = 4.6f;
                    weak[5][charLabel('H')] = 4.2f;
                    weak[6][charLabel('A')] = 4.2f;
                    return weak;
                }, () -> {}));
        assertTrue(err.getMessage().toLowerCase(java.util.Locale.ROOT).contains("match"));
    }

    @Test public void alignAudioClampsLineWindowsRespectsDurationBoundsAndOrdersWordsStrictly() throws Exception {
        // Line 0 and Line 1 share boundary 2.0s (LRC-style); Line 1 has a 22s pre-interlude EndTime (> 15s);
        // WAV audio is 25.2s while track durationMs is 24000ms (within ±2000ms WAV tolerance).
        var source = json("""
                {"Type":"Line","Content":[
                  {"Type":"Vocal","StartTime":0.4,"EndTime":2.0,"Text":"First line"},
                  {"Type":"Vocal","StartTime":2.0,"EndTime":24.0,"Text":"Second phrase here"}
                ]}
                """);
        float[] audio = sineAudio((int) (16000 * 25.2), 0.15);
        java.util.List<Integer> windowLengths = new java.util.ArrayList<>();
        var result = LocalLyricsAlignment.alignAudio(source, 24_000L, audio, clip -> {
            windowLengths.add(clip.length);
            if (windowLengths.size() == 1) return confidentWordLogits(3, 5, "FIRST", "LINE");
            return confidentWordLogits(3, 10, "SECOND", "PHRASE", "HERE");
        }, () -> {});
        assertNotNull(result);
        // First line [0.4..2.0] with -0.15s lead -> [0.25..2.0] (must not bleed past 2.0s into Line 1!)
        assertTrue("First window must not bleed past next line start 2.0s", windowLengths.get(0) <= (int) Math.ceil(1.75 * 16000) + 2);
        // Second line [2.0..24.0] must be capped to <= 15s window
        assertTrue("Long pre-interlude line window must be capped to 15s", windowLengths.get(1) <= 15 * 16000);

        var content = result.getAsJsonArray("Content");
        assertEquals(2, content.size());
        double prevEnd = 0.0;
        for (int i = 0; i < content.size(); i++) {
            var lead = content.get(i).getAsJsonObject().getAsJsonObject("Lead");
            double lineStart = lead.get("StartTime").getAsDouble();
            double lineEnd = lead.get("EndTime").getAsDouble();
            assertTrue(lineStart >= prevEnd);
            assertTrue(lineEnd > lineStart && lineEnd <= 24.0);
            var words = lead.getAsJsonArray("Syllables");
            double wordPrev = lineStart;
            for (int w = 0; w < words.size(); w++) {
                var token = words.get(w).getAsJsonObject();
                double ws = token.get("StartTime").getAsDouble();
                double we = token.get("EndTime").getAsDouble();
                assertTrue(ws >= wordPrev - 1e-9);
                assertTrue(we > ws && we <= 24.0);
                wordPrev = we;
            }
            prevEnd = lineEnd;
        }
    }

    @Test public void oneWeakLineRetainsOriginalLineTimingWithoutInventingWords() throws Exception {
        var source = fallbackTrack();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var result = LocalLyricsAlignment.alignAudio(source, 40000L, sineAudio(16000 * 40, 0.15), clip ->
                calls.incrementAndGet() == 20 ? confidentWordLogits(25, 0)
                        : confidentWordLogits(3, 10, "FIRST", "LINE"), () -> {});
        assertEquals(1, result.get("LineTimingFallbacks").getAsInt());
        var groups = result.getAsJsonArray("Content");
        assertEquals(20, groups.size());
        assertEquals(2, groups.get(18).getAsJsonObject().getAsJsonObject("Lead").getAsJsonArray("Syllables").size());
        var last = groups.get(19).getAsJsonObject().getAsJsonObject("Lead").getAsJsonArray("Syllables");
        assertEquals(1, last.size());
        var token = last.get(0).getAsJsonObject();
        assertEquals("First line", token.get("Text").getAsString());
        assertEquals(38.5, token.get("StartTime").getAsDouble(), 0.000001);
        assertEquals(39.75, token.get("EndTime").getAsDouble(), 0.000001);
    }

    @Test public void tooManyWeakLinesCannotBeHiddenByLineFallback() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                fallbackTrack(), 40000L, sineAudio(16000 * 40, 0.15), clip ->
                        calls.incrementAndGet() >= 19 ? confidentWordLogits(25, 0)
                                : confidentWordLogits(3, 10, "FIRST", "LINE"), () -> {}));
    }

    @Test public void weakLateOnsetFallsBackWithoutRetimingAdjacentLines() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var result = LocalLyricsAlignment.alignAudio(fallbackTrack(), 40000L,
                sineAudio(16000 * 40, 0.15), clip -> {
                    int line = calls.incrementAndGet();
                    if (line == 10) return weakLineLogits(53);
                    if (line == 11) return confidentWordLogits(53, 4, "FIRST", "LINE");
                    if (line == 9) return weakLineLogits(18);
                    return confidentWordLogits(3, 10, "FIRST", "LINE");
                }, () -> {});
        assertTrue("Only the weak, late line should fall back", result.has("LineTimingFallbacks"));
        assertEquals(1, result.get("LineTimingFallbacks").getAsInt());
        var groups = result.getAsJsonArray("Content");
        var lead = groups.get(9).getAsJsonObject().getAsJsonObject("Lead");
        assertEquals(18.5, lead.get("StartTime").getAsDouble(), 1e-9);
        assertEquals(19.75, lead.get("EndTime").getAsDouble(), 1e-9);
        assertEquals(1, lead.getAsJsonArray("Syllables").size());
        assertEquals("First line", lead.getAsJsonArray("Syllables").get(0)
                .getAsJsonObject().get("Text").getAsString());
        for (int i : new int[]{8, 10}) {
            assertEquals(2, groups.get(i).getAsJsonObject().getAsJsonObject("Lead")
                    .getAsJsonArray("Syllables").size());
        }
    }

    @Test public void weakLateMatchWithoutFallbackBudgetKeepsWordTiming() throws Exception {
        var source = fallbackTrack();
        source.getAsJsonArray("Content").remove(19);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var result = LocalLyricsAlignment.alignAudio(source, 40000L, sineAudio(16000 * 40, 0.15),
                clip -> calls.incrementAndGet() == 10 ? weakLineLogits(53)
                        : confidentWordLogits(3, 10, "FIRST", "LINE"), () -> {});
        assertFalse(result.has("LineTimingFallbacks"));
        var lead = result.getAsJsonArray("Content").get(9).getAsJsonObject().getAsJsonObject("Lead");
        assertEquals(2, lead.getAsJsonArray("Syllables").size());
        assertTrue(lead.get("StartTime").getAsDouble() >= 19.3);
    }

    @Test public void weakLateMatchWithOverlappingFallbackKeepsWordTiming() throws Exception {
        var source = fallbackTrack();
        var lines = source.getAsJsonArray("Content");
        lines.get(9).getAsJsonObject().addProperty("EndTime", 20.55);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var result = LocalLyricsAlignment.alignAudio(source, 40000L, sineAudio(16000 * 40, 0.15),
                clip -> calls.incrementAndGet() == 10 ? weakLineLogits(53)
                        : confidentWordLogits(3, 10, "FIRST", "LINE"), () -> {});
        assertFalse(result.has("LineTimingFallbacks"));
        var content = result.getAsJsonArray("Content");
        var lead = content.get(9).getAsJsonObject().getAsJsonObject("Lead");
        var next = content.get(10).getAsJsonObject().getAsJsonObject("Lead");
        assertEquals(2, lead.getAsJsonArray("Syllables").size());
        assertTrue(lead.get("EndTime").getAsDouble() <= next.get("StartTime").getAsDouble());
    }

    @Test public void optionalFallbackWithSpentBudgetDoesNotRescueMissingMatch() throws Exception {
        for (boolean missing : new boolean[]{false, true}) {
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            LocalLyricsAlignment.Scorer scorer = clip -> switch (calls.incrementAndGet()) {
                case 8 -> weakLineLogits(53);
                case 10 -> missing ? confidentWordLogits(25, 0) : weakLineLogits(53);
                default -> confidentWordLogits(3, 10, "FIRST", "LINE");
            };
            var audio = sineAudio(16000 * 40, 0.15);
            if (missing) {
                assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                        fallbackTrack(), 40000L, audio, scorer, () -> {}));
            } else {
                var result = LocalLyricsAlignment.alignAudio(fallbackTrack(), 40000L, audio, scorer, () -> {});
                assertEquals(1, result.get("LineTimingFallbacks").getAsInt());
                var lead = result.getAsJsonArray("Content").get(9).getAsJsonObject().getAsJsonObject("Lead");
                assertEquals(2, lead.getAsJsonArray("Syllables").size());
            }
        }
    }

    private static float[][] weakLineLogits(int leadingBlanks) {
        float[][] frames = confidentWordLogits(leadingBlanks, 4, "FIRST", "LINE");
        // Only the initial and final characters have high-confidence evidence.
        for (int t = leadingBlanks + 1; t < frames.length - 5; t++) {
            for (int c = 5; c < frames[t].length; c++) {
                if (frames[t][c] == 10f) frames[t][c] = 0.20f;
            }
        }
        return frames;
    }

    private static com.google.gson.JsonObject fallbackTrack() {
        var lines = new com.google.gson.JsonArray();
        for (int i = 0; i < 20; i++) {
            var line = new com.google.gson.JsonObject();
            line.addProperty("Type", "Vocal");
            line.addProperty("Text", "First line");
            line.addProperty("StartTime", i * 2 + 0.5);
            line.addProperty("EndTime", i * 2 + 1.75);
            lines.add(line);
        }
        var source = new com.google.gson.JsonObject();
        source.addProperty("Type", "Line");
        source.add("Content", lines);
        return source;
    }

    @Test public void cancellationAbortsWavReadAndAlignmentPromptly() {
        ByteBuffer wav = ByteBuffer.allocate(44 + 64000).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R','I','F','F'}).putInt(64036).put(new byte[]{'W','A','V','E','f','m','t',' '})
                .putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000)
                .putShort((short)2).putShort((short)16).put(new byte[]{'d','a','t','a'}).putInt(64000);
        java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(IOException.class, () -> LocalLyricsAlignment.readWav(
                new ByteArrayInputStream(wav.array()), 2000L, () -> {
                    if (checks.incrementAndGet() >= 3) throw new IOException("Alignment cancelled.");
                }));

        var source = json("""
                {"Type":"Line","Content":[
                  {"Type":"Vocal","StartTime":0.5,"EndTime":1.8,"Text":"First line"},
                  {"Type":"Vocal","StartTime":2.0,"EndTime":3.5,"Text":"Second line"}
                ]}
                """);
        float[] audio = sineAudio(16000 * 4, 0.15);
        java.util.concurrent.atomic.AtomicInteger scoredLines = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        assertThrows(IOException.class, () -> LocalLyricsAlignment.alignAudio(
                source, 4000L, audio, clip -> {
                    if (scoredLines.incrementAndGet() == 1) cancelled.set(true);
                    return confidentWordLogits(2, 4, "FIRST", "LINE");
                }, () -> {
                    if (cancelled.get()) throw new IOException("Alignment cancelled.");
                }));
        assertEquals("Second line must not be scored after cancellation", 1, scoredLines.get());
    }

    @Test public void rejectedOrStaleAlignmentPreservesExistingLyricsSplitEditsAndUserOffsets() {
        String id = "2ZODsvze7elDpCrVeHCWLo";
        String uri = "spotify:track:" + id;
        var timingPrefs = new MapSharedPreferences();
        var appPrefs = new MapSharedPreferences();
        String existingLocal = "{\"Type\":\"Syllable\",\"Source\":\"Local alignment\",\"Content\":[]}";
        timingPrefs.edit().putString(id, existingLocal).putLong("savedAt:" + id, 100L).apply();
        appPrefs.edit().putString("lyrics_provider_" + id, WordTimedLyrics.LRCLIB).apply();
        com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.setOffsetMs(appPrefs, uri, 350);

        // 1. Rejected alignment (null completed) keeps existing saved timing, provider, and +350ms user offset
        assertNotNull(LocalLyricsAlignment.commitTiming(timingPrefs, appPrefs, false, true, id, existingLocal, null, 200L));
        assertEquals(existingLocal, timingPrefs.getString(id, null));
        assertEquals(WordTimedLyrics.LRCLIB, appPrefs.getString("lyrics_provider_" + id, null));
        assertEquals(350, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.getOffsetMs(appPrefs, uri));

        var fresh = json("{\"Type\":\"Syllable\",\"Source\":\"Local alignment\",\"Content\":[{\"Type\":\"Vocal\"}]}");

        // 2. Active Split Lyrics draft blocks overwrite
        String splitMsg = LocalLyricsAlignment.commitTiming(timingPrefs, appPrefs, true, true, id, existingLocal, fresh, 200L);
        assertNotNull(splitMsg);
        assertEquals(existingLocal, timingPrefs.getString(id, null));
        assertEquals(WordTimedLyrics.LRCLIB, appPrefs.getString("lyrics_provider_" + id, null));
        assertEquals(350, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.getOffsetMs(appPrefs, uri));

        // 3. Concurrent change to saved timing blocks overwrite
        String staleMsg = LocalLyricsAlignment.commitTiming(timingPrefs, appPrefs, false, true, id, null, fresh, 200L);
        assertNotNull(staleMsg);
        assertEquals(existingLocal, timingPrefs.getString(id, null));

        // 4. Track changed before Apply blocks overwrite
        assertNotNull(LocalLyricsAlignment.commitTiming(timingPrefs, appPrefs, false, false, id, existingLocal, fresh, 200L));
        assertEquals(existingLocal, timingPrefs.getString(id, null));
        assertEquals(WordTimedLyrics.LRCLIB, appPrefs.getString("lyrics_provider_" + id, null));

        // 5. Valid commit updates local timing and provider while preserving the user's +350ms offset
        assertNull(LocalLyricsAlignment.commitTiming(timingPrefs, appPrefs, false, true, id, existingLocal, fresh, 300L));
        assertEquals(fresh.toString(), timingPrefs.getString(id, null));
        assertEquals(WordTimedLyrics.LOCAL, appPrefs.getString("lyrics_provider_" + id, null));
        assertEquals(350, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.getOffsetMs(appPrefs, uri));
    }

    static final class MapSharedPreferences implements android.content.SharedPreferences {
        private final java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();

        @Override public java.util.Map<String, ?> getAll() { return new java.util.LinkedHashMap<>(data); }
        @Override public String getString(String key, String defValue) { return data.get(key) instanceof String s ? s : defValue; }
        @SuppressWarnings("unchecked")
        @Override public java.util.Set<String> getStringSet(String key, java.util.Set<String> defValues) {
            return data.get(key) instanceof java.util.Set<?> s ? (java.util.Set<String>) s : defValues;
        }
        @Override public int getInt(String key, int defValue) { return data.get(key) instanceof Integer v ? v : defValue; }
        @Override public long getLong(String key, long defValue) { return data.get(key) instanceof Long v ? v : defValue; }
        @Override public float getFloat(String key, float defValue) { return data.get(key) instanceof Float v ? v : defValue; }
        @Override public boolean getBoolean(String key, boolean defValue) { return data.get(key) instanceof Boolean v ? v : defValue; }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public Editor edit() {
            return new Editor() {
                private final java.util.Map<String, Object> pending = new java.util.LinkedHashMap<>();
                private boolean clear;
                @Override public Editor putString(String k, String v) { pending.put(k, v); return this; }
                @Override public Editor putStringSet(String k, java.util.Set<String> v) { pending.put(k, v); return this; }
                @Override public Editor putInt(String k, int v) { pending.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { pending.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
                @Override public Editor remove(String k) { pending.put(k, null); return this; }
                @Override public Editor clear() { clear = true; return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    if (clear) data.clear();
                    for (var e : pending.entrySet()) {
                        if (e.getValue() == null) data.remove(e.getKey());
                        else data.put(e.getKey(), e.getValue());
                    }
                }
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    }

    private static final String LRC = """
            {"trackName":"Fixture","artistName":"Unit","albumName":"Set","duration":30,
             "syncedLyrics":"[00:01.00]Alpha\\n[00:02.00]Beta"}
            """;
    private static final String WORDS = """
            {"type":"Word","metadata":{"title":"Fixture","artist":"Unit","album":"Set",
             "totalDuration":"0:30.000","source":"Test source"},
             "lyrics":[{"time":1000,"duration":500,"text":"Alpha",
             "syllabus":[{"text":"Alpha","time":1000,"duration":500}]}]}
            """;

    // Intercept before DNS. Tests exercise real HTTP classification, conversion and cache policy.
    private static final class SecondaryFixture {
        final SpotifyTrack track = new SpotifyTrack("Fixture", "Unit", "Set", "", 0, "", 0, "", 30_000, false);
        long now;
        int calls;
        int code = 200;
        String retry;
        String body = LRC;
        final WordTimedLyrics.SecondaryLookup lookup = new WordTimedLyrics.SecondaryLookup(() -> now);
        final okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
            calls++;
            if (code == 0) throw new IOException("synthetic offline");
            var reply = new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code).message("fixture").body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json")));
            if (retry != null) reply.header("Retry-After", retry);
            return reply.build();
        }).build();

        WordTimedLyrics.Attempt fetch(String source) {
            return lookup.fetch(track, 30_000, source, client);
        }

        void expect(String source, WordTimedLyrics.Outcome expected) {
            var attempt = fetch(source);
            assertEquals(expected, attempt.outcome());
            assertEquals(expected == WordTimedLyrics.Outcome.HIT, attempt.converted() != null);
        }
    }

    @Test public void comparisonRanksOnlyVerifiedVersionsAndKeepsTiesExplicit() {
        var f = new SecondaryFixture();
        f.body = LRC.replace(":30,", ":32,");
        var line = f.fetch(LRCLIB);
        f.body = WORDS;
        var word = f.fetch(LYRICS_PLUS);
        var rows = LyricsVersions.rank("a", line.converted(), null, 30000, line, word);
        assertEquals(3, rows.size());
        assertTrue(rows.get(0).byId());
        assertEquals(LYRICS_PLUS, rows.get(1).source());
        assertTrue(rows.get(1).preview().contains("Word timing"));
        assertTrue(rows.get(1).preview().contains("Test source"));
        assertTrue(rows.get(2).preview().contains("+2000 ms"));
        assertTrue(rows.get(2).preview().contains("Line timing"));
        assertEquals(2, LyricsVersions.rank("a", null, null, 31000, line, word).size());
        assertTrue(LyricsVersions.rank("a", null, null, 27999, line, word).isEmpty());
        var variant = new SecondaryFixture();
        variant.body = LRC.replace("Fixture", "Fixture (Live)");
        assertTrue(LyricsVersions.rank("a", null, null, 30000, variant.fetch(LRCLIB), null).isEmpty());
    }

    @Test public void previewPreservesOccurrencesTimingAndRejectsUnsupportedLocalData() {
        var local = """
                {"Type":"Line","LyricOffset":0.25,"Content":[{"StartTime":1,"Text":"Alpha"},
                {"StartTime":2,"Text":"Alpha"}]}
                """;
        var rows = LyricsVersions.rank("a", null, local, 30000, null, null);
        String sample = rows.get(0).preview();
        assertTrue(sample.contains("0:01.250  Alpha"));
        assertTrue(sample.contains("0:02.250  Alpha"));
        assertEquals(sample, rows.get(0).preview());
        assertEquals(local, rows.get(0).raw());
        for (String broken : List.of("{}", "{")) {
            var bad = LyricsVersions.rank("a", null, broken, 30000, null, null);
            assertFalse(LyricsVersions.apply(new MapSharedPreferences(), "a", bad.get(0), bad));
        }
    }

    @Test public void correctionsAreReversibleAndLeaveDraftOffsetAndOtherTracksAlone() {
        var prefs = new MapSharedPreferences();
        prefs.edit().putString("lyrics_provider_a", LYRICS_PLUS).putBoolean("lyrics_lrclib_enabled", true)
                .putInt("offset", -650).putString("draft", "fixture").apply();
        var before = prefs.getAll();
        var hit = new SecondaryFixture().fetch(LRCLIB);
        var rows = LyricsVersions.rank("a", null, null, 30000, hit, null);
        var row = rows.get(0);
        assertTrue(row.preview().contains("Alpha"));
        assertEquals(before, prefs.getAll());
        assertFalse(LyricsVersions.apply(prefs, "b", row, rows));
        assertTrue(LyricsVersions.apply(prefs, "a", row, rows));
        assertEquals(LRCLIB, WordTimedLyrics.selectedSource(prefs, "a"));
        assertEquals(WordTimedLyrics.PREFERRED, WordTimedLyrics.selectedSource(prefs, "b"));
        var original = json(hit.converted());
        assertNull(WordTimedLyrics.withOriginal(hit, LRCLIB, original).lyrics());
        assertNotNull(WordTimedLyrics.withOriginal(hit, LRCLIB, original, true).lyrics());
        LyricsVersions.mark(prefs, "a", true);
        assertEquals(LyricsVersions.INSTRUMENTAL, WordTimedLyrics.selectedSource(prefs, "a"));
        LyricsVersions.mark(prefs, "a", false);
        assertEquals(LRCLIB, WordTimedLyrics.selectedSource(prefs, "a"));
        LyricsVersions.undo(prefs, "a");
        assertEquals(before, prefs.getAll());
        assertTrue(LyricsVersions.apply(prefs, "a", row, rows));
        LyricsVersions.mark(prefs, "a", true);
        LyricsVersions.choose(prefs, "a", WordTimedLyrics.LOCAL).apply();
        assertEquals(WordTimedLyrics.LOCAL, WordTimedLyrics.selectedSource(prefs, "a"));
        assertEquals("", LyricsVersions.pinned(prefs, "a"));
    }

    @Test public void checkHonorsConsentExpiryAndTrackCancellation() {
        var prefs = new MapSharedPreferences();
        var f = new SecondaryFixture();
        var rec = new WordTimedLyrics.Recording("a", f.track, 30000);
        try (var session = LyricsSession.open("compare:test", "a")) {
            WordTimedLyrics.checkEnabled(prefs, rec, session, f.lookup, f.client);
            assertEquals(0, f.calls);
            prefs.edit().putBoolean("lyrics_lrclib_enabled", true).apply();
            for (int i = 0; i < 2; i++)
                assertEquals("", WordTimedLyrics.checkEnabled(prefs, rec, session, f.lookup, f.client));
            assertEquals(1, f.calls);
            var rows = LyricsVersions.rank("a", null, null, 30000, f.lookup.cached(rec, LRCLIB), null);
            prefs.edit().putBoolean("lyrics_lrclib_enabled", false).apply();
            assertFalse(LyricsVersions.apply(prefs, "a", rows.get(0), rows));
            prefs.edit().putBoolean("lyrics_lrclib_enabled", true).apply();
            f.now = 3_600_000;
            var expired = LyricsVersions.rank("a", null, null, 30000, f.lookup.cached(rec, LRCLIB), null);
            assertFalse(LyricsVersions.apply(prefs, "a", rows.get(0), expired));
            WordTimedLyrics.trackLeft("spotify:track:a");
            assertThrows(java.util.concurrent.CancellationException.class,
                    () -> WordTimedLyrics.checkEnabled(prefs, rec, session, f.lookup, f.client));
            assertEquals(1, f.calls);
        }
    }

    @Test public void comparisonKeepsFailureReasonsSeparateAndSkipsMarkedTracks() {
        var prefs = new MapSharedPreferences();
        prefs.edit().putBoolean("lyrics_lrclib_enabled", true).apply();
        for (var outcome : List.of(Outcome.MISS, Outcome.TRANSIENT, Outcome.RATE_LIMITED, Outcome.MISMATCH)) {
            var f = new SecondaryFixture();
            f.code = switch (outcome) {
                case MISS -> 404;
                case TRANSIENT -> 500;
                case RATE_LIMITED -> 429;
                default -> 200;
            };
            f.body = LRC.replace("Set", "Set Remaster");
            var rec = new WordTimedLyrics.Recording("a", f.track, 30000);
            try (var session = LyricsSession.open("compare:failure", "a")) {
                LyricsVersions.mark(prefs, "a", true);
                assertThrows(java.util.concurrent.CancellationException.class,
                        () -> WordTimedLyrics.checkEnabled(prefs, rec, session, f.lookup, f.client));
                assertEquals(0, f.calls);
                LyricsVersions.mark(prefs, "a", false);
                assertEquals(outcome.status(LRCLIB),
                        WordTimedLyrics.checkEnabled(prefs, rec, session, f.lookup, f.client));
                assertTrue(LyricsVersions.rank("a", null, null, 30000, f.lookup.cached(rec, LRCLIB), null).isEmpty());
                assertEquals("", LyricsVersions.pinned(prefs, "a"));
            }
        }
    }

    @Test public void sourceDeltasPreserveLegacyTrackOffsetsPinsAndIndependentReset() {
        String id = "abcdefghijklmnopqrstuv", uri = "spotify:track:" + id;
        var prefs = new MapSharedPreferences();
        prefs.edit().putInt("lyrics_offset_" + uri, -650).putString("lyrics_correction_v1_" + id, LRCLIB)
                .putString("draft", "fixture").apply();
        var before = prefs.getAll();
        for (Owner owner : Owner.values()) assertEquals(-650, LyricsOffsetStore.effectiveMs(prefs, uri, owner));
        assertEquals(before, prefs.getAll());
        LyricsOffsetStore.setSourceDelta(prefs, "https://open.spotify.com/track/" + id + "?a=b", Owner.LRCLIB, 250);
        LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LOCAL, -50);
        assertEquals(java.util.Map.of("original", -650, "local", -700, "imported", -650, "lrclib", -400, "lyricsplus", -650, "external", -650),
                WordTimedLyrics.liveOffsets(prefs, uri));
        assertEquals(-400, LyricsOffsetStore.effectiveMs(prefs, uri, Owner.LRCLIB));
        assertEquals(-700, LyricsOffsetStore.effectiveMs(prefs, uri, Owner.LOCAL));
        assertEquals(-650, LyricsOffsetStore.effectiveMs(prefs, uri, Owner.ORIGINAL));
        assertEquals(0, LyricsOffsetStore.effectiveMs(prefs, "spotify:track:" + "b".repeat(22), Owner.LRCLIB));
        assertEquals(LRCLIB, WordTimedLyrics.selectedSource(prefs, id));
        LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LRCLIB, 0);
        assertFalse(prefs.contains("lyrics_source_delta_v1_lrclib_" + id));
        assertEquals(-700, LyricsOffsetStore.effectiveMs(prefs, uri, Owner.LOCAL));
        LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LOCAL, 0);
        assertEquals(before, prefs.getAll());
    }

    @Test public void combinedClockAndSeekClampWithoutFlatteningComponents() {
        var prefs = new MapSharedPreferences();
        String uri = "spotify:track:abcdefghijklmnopqrstuv";
        var clock = new LyricsPlaybackClock(0);
        for (int sign : new int[]{1, -1}) {
            LyricsOffsetStore.setOffsetMs(prefs, uri, sign * 9900);
            LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LYRICS_PLUS, sign * 250);
            int effective = LyricsOffsetStore.effectiveMs(prefs, uri, Owner.LYRICS_PLUS);
            assertEquals(sign * 10000, effective);
            assertEquals(15, clock.seconds(1000, LyricsPlaybackClock.seekTarget(15, effective), false, effective), 0.001);
            LyricsOffsetStore.setOffsetMs(prefs, uri, 0);
            assertEquals(sign * 250, LyricsOffsetStore.effectiveMs(prefs, uri, Owner.LYRICS_PLUS));
        }
        LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LRCLIB, Integer.MAX_VALUE);
        assertEquals(10000, LyricsOffsetStore.sourceDelta(prefs, uri, Owner.LRCLIB));
        LyricsOffsetStore.setSourceDelta(prefs, "spotify:episode:abcdefghijklmnopqrstuv", Owner.LOCAL, 50);
        assertEquals(0, LyricsOffsetStore.sourceDelta(prefs, uri, Owner.LOCAL));
    }

    @Test public void timingOwnerFollowsResolvedLyricsEvenWhenSourceLabelsDisagree() {
        var f = new SecondaryFixture();
        var original = json(f.fetch(LRCLIB).converted());
        assertEquals(Owner.ORIGINAL, WordTimedLyrics.withOriginal(f.fetch(LRCLIB), LRCLIB, original).owner());
        assertEquals(Owner.LRCLIB, WordTimedLyrics.withOriginal(f.fetch(LRCLIB), LRCLIB, original, true).owner());
        f.body = WORDS;
        var words = f.fetch(LYRICS_PLUS);
        assertEquals(Owner.LYRICS_PLUS, WordTimedLyrics.withOriginal(words, LYRICS_PLUS, original).owner());
        var prefs = new MapSharedPreferences();
        assertEquals(Owner.ORIGINAL, WordTimedLyrics.select(f.track, 30000, original, LRCLIB, prefs, f.client).owner());
        var donor = WordTimedLyrics.withOriginal(f.fetch(LRCLIB), LRCLIB, null);
        var preferred = WordTimedLyrics.preferOriginalTiming(donor, json(words.converted()), true);
        assertNotNull(preferred.lyrics());
        assertEquals(Owner.ORIGINAL, preferred.owner());
    }

    @Test public void restoredIntegerOffsetsKeepSourceAndTrackKeysSeparate() throws Exception {
        String uri = "spotify:track:abcdefghijklmnopqrstuv";
        var prefs = new MapSharedPreferences();
        LyricsOffsetStore.setOffsetMs(prefs, uri, -650);
        LyricsOffsetStore.setSourceDelta(prefs, uri, Owner.LRCLIB, 250);
        var restored = new MapSharedPreferences();
        var edit = restored.edit();
        for (var item : prefs.getAll().entrySet()) {
            com.lenerd46.spotifyplus.api2.StorageBackupHelper.applyPrefEntry(edit, item.getKey(), item.getValue());
        }
        edit.apply();
        assertEquals(prefs.getAll(), restored.getAll());
        assertEquals(-400, LyricsOffsetStore.effectiveMs(restored, uri, Owner.LRCLIB));
        assertEquals(-650, LyricsOffsetStore.effectiveMs(restored, uri, Owner.LOCAL));
    }

    @Test public void sharedPositionAppliesSavedAdjustmentOnceAcrossPausesSeeksAndResumes() {
        var clock = new LyricsPlaybackClock(0);
        var prefs = new MapSharedPreferences();
        String uri = "spotify:track:abcdefghijklmnopqrstuv";
        com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.setOffsetMs(prefs, uri, -650);
        int offset = com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.getOffsetMs(prefs, uri);
        assertEquals(1650, LyricsPlaybackClock.seekTarget(1, offset));
        assertEquals(900, LyricsPlaybackClock.seekTarget(1, 100));
        assertEquals(0, LyricsPlaybackClock.seekTarget(0.25, 300));
        assertEquals(13.35, clock.seconds(0, 14000, true, offset), 0.00001);
        assertEquals(13.35, clock.seconds(100, 14000, false, offset), 0.00001);
        assertEquals(13.35, clock.seconds(4000, -1, false, offset), 0.00001);
        assertEquals(0.999, clock.seconds(4100, 1649, false, offset), 0.00001);
        assertEquals(1, clock.seconds(4200, 1650, true, offset), 0.00001);
        assertEquals(1.001, clock.seconds(4201, 1651, true, offset), 0.00001);
        assertEquals(1.75, clock.seconds(4300, 1650, false, 100), 0.00001);
        assertEquals(1.65, clock.seconds(4400, 1650, false, 0), 0.00001);
        assertEquals(1.65, clock.seconds(4500, 1650, true, 0), 0.00001);
        assertEquals(1.7, clock.seconds(4550, -1, true, 0), 0.00001);
    }

    @Test public void externalLookupUsesExplicitExtensionTargetWithoutChangingNativeLanguage() {
        var prefs = new MapSharedPreferences();
        prefs.edit().putString("lyrics_translation_language", "fr").apply();
        assertEquals("es", WordTimedLyrics.externalLanguage(prefs, "ES"));
        assertEquals("", WordTimedLyrics.externalLanguage(prefs, ""));
        assertEquals("", WordTimedLyrics.externalLanguage(prefs, "invalid"));
        assertEquals("fr", WordTimedLyrics.externalLanguage(prefs, null));
    }

    @Test public void bothViewsReuseOnlyTheVerifiedRecordingAndSelection() {
        String id = "abcdefghijklmnopqrstuv";
        var prefs = new MapSharedPreferences();
        assertEquals(WordTimedLyrics.PREFERRED, WordTimedLyrics.selectedSource(prefs, id));
        prefs.edit().putBoolean("lyrics_original_" + id, true).apply();
        assertEquals(WordTimedLyrics.ORIGINAL, WordTimedLyrics.selectedSource(prefs, id));
        prefs.edit().putString("lyrics_provider_" + id, LRCLIB).apply();
        assertEquals(LRCLIB, WordTimedLyrics.selectedSource(prefs, id));
        var selection = new WordTimedLyrics.Selection(id, LRCLIB, false, true, false);
        var f = new SecondaryFixture();
        var raw = json(f.fetch(LRCLIB).converted());
        raw.addProperty("LyricOffset", 0.25);
        var result = new WordTimedLyrics.Resolved(raw.toString(), "", false, 30000, Owner.ORIGINAL);
        try (var session = LyricsSession.open("api:fixture", id)) {
            WordTimedLyrics.remember(session, selection, result, 100);
            var display = json(WordTimedLyrics.shared(selection, 101).lyrics());
            WordTimedLyrics.applyDisplayOffset(display);
            WordTimedLyrics.applyDisplayOffset(display);
            assertEquals(1.25, display.getAsJsonArray("Content").get(0).getAsJsonObject().get("StartTime").getAsDouble(), 0);
            assertEquals(Owner.ORIGINAL, WordTimedLyrics.shared(selection, 102).owner());
            assertEquals(raw, json(WordTimedLyrics.shared(selection, 102).lyrics()));
            assertNull(WordTimedLyrics.shared(selection, 120100));
            assertNull(WordTimedLyrics.shared(new WordTimedLyrics.Selection("other", LRCLIB, false, true, false), 101));
            assertNull(WordTimedLyrics.shared(new WordTimedLyrics.Selection(id, LRCLIB, false, false, false), 101));
            assertNull(WordTimedLyrics.shared(new WordTimedLyrics.Selection(id, LRCLIB, true, true, false), 101));
            assertNull(WordTimedLyrics.shared(new WordTimedLyrics.Selection(id, LYRICS_PLUS, false, true, true), 101));
            WordTimedLyrics.trackLeft("spotify:track:" + id);
            assertNull(WordTimedLyrics.shared(selection, 103));
            assertThrows(java.util.concurrent.CancellationException.class,
                    () -> WordTimedLyrics.remember(session, selection, result, 104));
        }
    }

    @Test public void queuedCancellationAndRapidTrackChangesCannotPublishAnOldOccurrence() {
        assertTrue(WordTimedLyrics.cancelExtensionLookup("queued"));
        assertThrows(java.util.concurrent.CancellationException.class, () -> LyricsSession.open("api:queued", "A"));
        try (var old = LyricsSession.open("api:old", "A"); var nativeView = LyricsSession.open("native:1", "A")) {
            WordTimedLyrics.trackLeft("spotify:track:A");
            try (var next = LyricsSession.open("api:second", "B"); var current = LyricsSession.open("api:new", "A")) {
                WordTimedLyrics.trackLeft("spotify:track:B");
                assertThrows(java.util.concurrent.CancellationException.class, old::check);
                assertThrows(java.util.concurrent.CancellationException.class, next::check);
                current.check();
                nativeView.check();
                LyricsSession.invalidate("A");
                assertThrows(java.util.concurrent.CancellationException.class, nativeView::check);
                assertThrows(java.util.concurrent.CancellationException.class, current::check);
            }
        }
    }

    @Test public void closingOneViewCancelsItsCallWithoutCachingOrCancellingOtherRequests() {
        var f = new SecondaryFixture();
        var owned = new java.util.concurrent.atomic.AtomicReference<okhttp3.Call>();
        var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
            owned.set(chain.call());
            WordTimedLyrics.cancelExtensionLookup("pending");
            throw new IOException("cancelled fixture");
        }).build();
        try (var session = LyricsSession.open("api:pending", "A");
             var other = LyricsSession.open("api:other", "A")) {
            assertThrows(java.util.concurrent.CancellationException.class,
                    () -> f.lookup.fetch(f.track, 30000, LRCLIB, client, session));
            assertTrue(owned.get().isCanceled());
            var prefs = new MapSharedPreferences();
            prefs.edit().putBoolean("lyrics_lrclib_enabled", true).apply();
            assertTrue(f.lookup.health(prefs, null, null).contains("LRCLIB · No request yet"));
            other.check();
            f.expect(LRCLIB, Outcome.HIT);
            assertEquals(1, f.calls);
        }
    }

    @Test public void lyricsCancellationDoesNotQueueBehindTheLookup() {
        var dispatch = new com.lenerd46.spotifyplus.api2.NativeApiDispatch(Runnable::run);
        try {
            assertNotSame(dispatch.executorFor("lyrics.wordTiming"), dispatch.executorFor("lyrics.cancelTiming"));
        } finally {
            dispatch.shutdownNow();
        }
    }

    @Test public void healthIsPassiveRedactedAndSeparatesSessionFromTrackCache() {
        var f = new SecondaryFixture();
        var prefs = new MapSharedPreferences();
        var track = new WordTimedLyrics.Recording("private-id", f.track, 30000);
        assertTrue(f.lookup.health(prefs, track, null).contains("LRCLIB · Off"));
        prefs.edit().putBoolean("lyrics_lrclib_enabled", true).apply();
        assertTrue(f.lookup.health(prefs, track, null).contains("LRCLIB · No request yet"));
        assertEquals(0, f.calls);
        f.expect(LRCLIB, Outcome.HIT);
        f.code = 503;
        f.retry = "21";
        assertEquals(Outcome.RATE_LIMITED, f.lookup.fetch(f.track, 31000, LRCLIB, f.client).outcome());
        f.now = 1500;
        f.expect(LRCLIB, Outcome.HIT);
        String report = f.lookup.health(prefs, track, Outcome.TRANSIENT);
        assertTrue(report.contains("Original lyrics · Temporary failure"));
        assertTrue(report.contains("LRCLIB · Rate limited · Retry in 20 s · This track cached"));
        assertTrue(report.contains("LyricsPlus · Off"));
        for (String secret : List.of("Fixture", "Unit", "Set", "Alpha", "private-id", "https:", "30000"))
            assertFalse(report.contains(secret));
        assertEquals(2, f.calls);
        f.now = 600000;
        String after = f.lookup.health(prefs, track, null);
        assertFalse(after.contains("Retry in"));
        assertFalse(after.contains("cached"));
        f.code = 404;
        f.expect(LRCLIB, Outcome.MISS);
        assertTrue(f.lookup.health(prefs, track, null).contains("Cached miss for this track"));
        prefs.edit().putBoolean("lyrics_lrclib_enabled", false).apply();
        assertFalse(f.lookup.health(prefs, track, null).contains("cached"));
        assertEquals(3, f.calls);
    }

    @Test public void conflictingKeysAndControlCharactersFailClosedWithoutCaching() {
        var f = new SecondaryFixture();
        for (String body : List.of(LRC.replace("{", "{\"trackName\":\"Fixture (Live)\","),
                LRC.replace("{", "{\"duration\":130,"), LRC.replace("Fixture", "Fixture\\n"),
                LRC + "{}", LRC.replace("Fixture", "Fixture\\u0000"))) {
            f.body = body;
            f.expect(LRCLIB, Outcome.INVALID);
        }
        f.body = WORDS.replace("\"title\":", "\"title\":\"Other\",\"title\":");
        f.expect(LYRICS_PLUS, Outcome.INVALID);
        f.body = WORDS;
        f.expect(LYRICS_PLUS, Outcome.HIT);
        var bad = new SpotifyTrack("Fixture\n", "Unit", "Set", "", 0, "", 0, "", 30000, false);
        assertEquals(Outcome.MISSING_IDENTITY, f.lookup.fetch(bad, 30000, LRCLIB, f.client).outcome());
        assertEquals(7, f.calls);
    }

    @Test public void multiplePlausibleRecordingsAreNeverRankedOrCached() {
        var f = new SecondaryFixture();
        f.body = "[" + LRC + "," + LRC.replace(":30,", ":31,") + "]";
        f.expect(LRCLIB, Outcome.AMBIGUOUS);
        assertNull(f.lookup.cached(new WordTimedLyrics.Recording("a", f.track, 30000), LRCLIB));
        for (String body : List.of("[" + LRC + "]", "[" + LRC + "," + LRC + "]",
                "[" + LRC + "," + LRC.replace("Alpha", "Other") + "]",
                "[" + LRC + ",{}]", "[" + LRC + "," + LRC.replace("Set", "Set Live") + "]")) {
            f.body = body;
            f.expect(LRCLIB, Outcome.INVALID);
        }
        f.body = LRC;
        f.expect(LRCLIB, Outcome.HIT);
        assertEquals(7, f.calls);
    }

    @Test public void secondaryRecordingEvidenceIsRequiredBeforeMatching() {
        var f = new SecondaryFixture();
        for (String field : List.of("trackName", "artistName", "albumName", "duration")) {
            var record = json(LRC);
            record.remove(field);
            f.body = record.toString();
            f.expect(LRCLIB, Outcome.INVALID);
        }
        for (String value : List.of(LRC.replace("Fixture", "Fixture (Live)"), LRC.replace("Set", "Set Remaster"),
                LRC.replace("Unit", "Other"), LRC.replace(":30,", ":32.001,"))) {
            f.body = value;
            f.expect(LRCLIB, Outcome.MISMATCH);
        }
        f.body = LRC.replace(":30,", ":32,");
        f.expect(LRCLIB, Outcome.HIT);
        assertEquals(9, f.calls);
    }

    @Test public void secondaryInvalidResponsesNeverPoisonTheNextLookup() {
        var f = new SecondaryFixture();
        for (String bad : List.of("", "{", "[]", "{}", LRC.replace("\"duration\"", "duration"),
                LRC + " ".repeat(256 * 1024), LRC.replace(":30,", ":\"30\","),
                LRC.replace("00:01", "00:65"), LRC.replace("00:02", "00:01"))) {
            f.body = bad;
            f.expect(LRCLIB, Outcome.INVALID);
        }
        var plain = json(LRC);
        plain.remove("syncedLyrics");
        plain.addProperty("plainLyrics", "Synthetic");
        f.body = plain.toString();
        f.expect(LRCLIB, Outcome.UNSUPPORTED);
        var lines = json(LRC);
        lines.addProperty("lyricsfile", "lines: [");
        f.body = lines.toString();
        var result = json(f.fetch(LRCLIB).converted());
        assertEquals("Line", result.get("Type").getAsString());
        assertEquals(LRCLIB, result.get("Source").getAsString());
        assertFalse(result.toString().contains("Syllables"));
    }

    @Test public void lrclibUsesSharedEnhancedParserAfterRecordingValidation() {
        var f = new SecondaryFixture();
        var data = json(LRC);
        data.addProperty("syncedLyrics", "[00:01]Alpha<00:01.4> Beta<00:01.3>");
        f.body = data.toString();
        f.expect(LRCLIB, Outcome.INVALID);
        data.addProperty("syncedLyrics", "[00:01]Alpha <00:01.4>Beta<00:02>");
        f.body = data.toString();
        var hit = f.fetch(LRCLIB);
        assertEquals(Outcome.HIT, hit.outcome());
        var model = json(hit.converted());
        assertEquals(LRCLIB, WordTimedLyrics.string(model, "Source"));
        assertEquals("Syllable", WordTimedLyrics.string(model, "Type"));
        assertEquals(2, f.calls);
    }

    @Test public void secondaryWordsDistinguishUnsupportedInvalidAndWrongRecording() {
        var f = new SecondaryFixture();
        f.body = WORDS.replace("Word", "Other");
        f.expect(LYRICS_PLUS, Outcome.UNSUPPORTED);
        for (String bad : List.of(WORDS.replace("totalDuration", "missing"), WORDS.replace("0:30", "0:65"),
                WORDS.replace("\"duration\":500", "\"duration\":0"), WORDS.replace("syllabus", "missing"))) {
            f.body = bad;
            f.expect(LYRICS_PLUS, Outcome.INVALID);
        }
        f.body = WORDS.replace("0:30.000", "0:27.999");
        f.expect(LYRICS_PLUS, Outcome.MISMATCH);
        f.body = WORDS.replace("0:30.000", "0:28.000");
        var result = json(f.fetch(LYRICS_PLUS).converted());
        assertEquals("Syllable", result.get("Type").getAsString());
        assertEquals("Test source", result.get("UpstreamSource").getAsString());
    }

    @Test public void secondaryCachesOnlyConfirmedHitsAndMissesBySourceUntilExpiry() {
        var f = new SecondaryFixture();
        f.code = 404;
        f.expect(LRCLIB, Outcome.MISS);
        f.code = 200;
        f.now = 119_999;
        f.expect(LRCLIB, Outcome.MISS);
        assertEquals(1, f.calls);
        f.body = WORDS;
        f.expect(LYRICS_PLUS, Outcome.HIT);
        f.now++;
        f.body = LRC;
        f.expect(LRCLIB, Outcome.HIT);
        f.code = 503;
        f.now = 719_999;
        f.expect(LRCLIB, Outcome.HIT);
        assertEquals(3, f.calls);
        f.now++;
        f.expect(LRCLIB, Outcome.TRANSIENT);
        assertEquals(4, f.calls);
    }

    @Test public void secondaryCacheDoesNotPersistDonorEnrichmentOrLineFallback() {
        var f = new SecondaryFixture();
        var donor = json("""
                {"Type":"Line","Source":"Original lyrics","Content":[
                  {"Type":"Vocal","StartTime":1,"EndTime":1.5,"Text":"Alpha","RomanizedText":"Donor only"}]}
                """);
        var fallback = WordTimedLyrics.withOriginal(f.fetch(LRCLIB), LRCLIB, donor);
        assertNull(fallback.lyrics());
        assertTrue(fallback.status().contains("Showing original"));
        assertEquals("Line", json(WordTimedLyrics.withOriginal(f.fetch(LRCLIB), LRCLIB, null).lyrics())
                .get("Type").getAsString());
        f.body = WORDS;
        var enriched = WordTimedLyrics.withOriginal(f.fetch(LYRICS_PLUS), LYRICS_PLUS, donor);
        assertTrue(enriched.lyrics().contains("Donor only"));
        var fresh = WordTimedLyrics.withOriginal(f.fetch(LYRICS_PLUS), LYRICS_PLUS, null);
        assertFalse(fresh.lyrics().contains("Donor only"));
        assertEquals(2, f.calls);
    }

    @Test public void secondaryFailureMessagesAreDistinctWithoutLeakingTheRequest() {
        var messages = new java.util.HashSet<String>();
        for (var outcome : Outcome.values()) {
            if (outcome == Outcome.HIT) continue;
            var result = WordTimedLyrics.withOriginal(new WordTimedLyrics.Attempt(outcome), LRCLIB, null);
            assertNull(result.lyrics());
            assertTrue(result.status().startsWith(LRCLIB) || result.status().startsWith("No matching " + LRCLIB));
            assertFalse(result.status().contains("https:"));
            assertTrue(messages.add(result.status()));
        }
    }

    @Test public void secondaryFailuresStayDistinctAndRecoverWithoutNegativeCaching() {
        var f = new SecondaryFixture();
        for (int code : new int[]{0, 408, 500, 503}) {
            f.code = code;
            f.expect(LRCLIB, Outcome.TRANSIENT);
        }
        for (int code : new int[]{401, 403}) {
            f.code = code;
            f.expect(LRCLIB, Outcome.DENIED);
        }
        f.code = 302;
        f.expect(LRCLIB, Outcome.PROTOCOL);
        f.code = 200;
        f.expect(LRCLIB, Outcome.HIT);
        assertEquals(8, f.calls);
    }

    @Test public void secondaryBackoffIsBoundedAndProviderScoped() {
        for (int code : new int[]{429, 503}) {
            var f = new SecondaryFixture();
            f.code = code;
            f.retry = code == 429 ? "invalid" : "7200";
            f.expect(LRCLIB, Outcome.RATE_LIMITED);
            f.code = 200;
            f.now = (code == 429 ? 60_000 : 3_600_000) - 1;
            f.expect(LRCLIB, Outcome.RATE_LIMITED);
            assertEquals(1, f.calls);
            f.body = WORDS;
            f.expect(LYRICS_PLUS, Outcome.HIT);
            f.now++;
            f.body = LRC;
            f.expect(LRCLIB, Outcome.HIT);
            assertEquals(3, f.calls);
        }
    }

    @Test public void secondaryDefaultsAndIncompleteIdentitySkipTransport() {
        var f = new SecondaryFixture();
        var prefs = new MapSharedPreferences();
        for (String choice : List.of(WordTimedLyrics.PREFERRED, WordTimedLyrics.ORIGINAL, LRCLIB, LYRICS_PLUS)) {
            var result = WordTimedLyrics.select(f.track, 30_000, null, choice, prefs, f.client);
            assertNull(result.lyrics());
            assertEquals(choice.equals(LRCLIB) || choice.equals(LYRICS_PLUS), result.status().contains("is off"));
        }
        assertEquals(Outcome.MISSING_IDENTITY, f.lookup.fetch(f.track, 0, LRCLIB, f.client).outcome());
        assertEquals(0, f.calls);
    }

    @Test public void originalHealthClassifiesFailuresWithoutExposingBodiesOrTriggeringRequests() {
        var f = new SecondaryFixture();
        var prefs = new MapSharedPreferences();
        var request = new WordTimedLyrics.OriginalRequest("private-track", false);
        var url = okhttp3.HttpUrl.get("https://fixture.invalid/lyrics");
        String[] labels = {"Rate limited", "Access denied", "Unexpected response", "Invalid data", "Unsupported format"};
        int[] codes = {429, 403, 400, 200, 200};
        for (int i = 0; i < codes.length; i++) {
            f.code = codes[i];
            f.body = i == 4 ? "{\"Type\":\"Unknown\",\"secret\":\"PRIVATE\"}" : "{";
            assertTrue(WordTimedLyrics.loadOriginal(request, url, f.client).retryable());
            String report = WordTimedLyrics.providerHealth(prefs, null);
            assertTrue(report.contains("Original lyrics · " + labels[i]));
            assertFalse(report.contains("PRIVATE"));
            assertFalse(report.contains("fixture.invalid"));
            assertFalse(report.contains("private-track"));
            assertEquals(i + 1, f.calls);
        }
    }

    @Test public void originalLyricsRetryUsesCacheOnlyForMatchingRequestAndRecovers() throws Exception {
        var request = new WordTimedLyrics.OriginalRequest("abcdefghijklmnopqrstuv", true);
        var other = new WordTimedLyrics.OriginalRequest(request.id(), false);
        var client = new okhttp3.OkHttpClient();
        try (var server = new okhttp3.mockwebserver.MockWebServer()) {
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(503));
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setBody("{\"Type\":\"Static\",\"Lines\":[{\"Text\":\"First\"}]}"));
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(503));
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(503));
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setBody("{\"Type\":\"Static\",\"Lines\":[{\"Text\":\"Updated\"}]}"));
            server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(404));
            var url = server.url("/lyrics");
            var failed = WordTimedLyrics.loadOriginal(request, url, client);
            assertTrue(failed.retryable());
            assertNull(failed.lyrics());
            assertNotNull(WordTimedLyrics.loadOriginal(request, url, client).lyrics());
            assertNull(WordTimedLyrics.loadOriginal(other, url, client).lyrics());
            var offline = WordTimedLyrics.loadOriginal(request, url, client);
            assertTrue(offline.cached());
            assertTrue(WordTimedLyrics.providerHealth(new MapSharedPreferences(), null)
                    .contains("Original lyrics · Temporary failure"));
            assertTrue(offline.lyrics().toString().contains("First"));
            var recovered = WordTimedLyrics.loadOriginal(request, url, client);
            assertFalse(recovered.cached());
            assertTrue(recovered.lyrics().toString().contains("Updated"));
            var missing = WordTimedLyrics.loadOriginal(request, url, client);
            assertFalse(missing.retryable());
            assertNull(missing.lyrics());
            assertTrue(WordTimedLyrics.providerHealth(new MapSharedPreferences(), null)
                    .contains("Original lyrics · No match"));
        }
    }
}
