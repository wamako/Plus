package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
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

    private static final class MapSharedPreferences implements android.content.SharedPreferences {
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
            assertTrue(offline.lyrics().toString().contains("First"));
            var recovered = WordTimedLyrics.loadOriginal(request, url, client);
            assertFalse(recovered.cached());
            assertTrue(recovered.lyrics().toString().contains("Updated"));
            var missing = WordTimedLyrics.loadOriginal(request, url, client);
            assertFalse(missing.retryable());
            assertNull(missing.lyrics());
        }
    }
}
