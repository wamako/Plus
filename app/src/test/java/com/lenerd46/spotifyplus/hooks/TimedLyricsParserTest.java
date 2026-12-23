package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsParser;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.Test;

import static com.lenerd46.spotifyplus.hooks.TimedLyricsParser.Format.*;
import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;
import static org.junit.Assert.*;

public class TimedLyricsParserTest {
    private static final String HEAD = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:m="http://www.w3.org/ns/ttml#metadata" xml:lang="en">
            <head><metadata><m:agent xml:id="a" type="person"/></metadata></head><body><div>
            """;
    private static final String END = "</div></body></tt>";
    private static final String DUET = """
            <p begin="00:01.2" end="3s" m:agent="a"><span begin="1200ms" end="1.55s">Al</span><span begin="1.55s" end="1.756s">pha</span> <span begin="2s" end="2.5s">Beta</span>
            <span m:role="x-bg" begin="1.3s" end="2s"><span begin="1.35s" end="1.8s">Echo</span></span>
            <span m:role="x-translation" xml:lang="fr-CA">First</span><span m:role="x-roman" xml:lang="ja-Latn">Reading</span></p>
            <p begin="00:00:02.000" end="4s" m:agent="b"><span begin="2s" end="3.9s">Alpha Beta</span>
            <span m:role="x-translation">Untagged</span></p>
            """;

    private static JsonObject parse(TimedLyricsParser.Format format, String text) {
        return TimedLyricsParser.parse(format, text, 10000, "Fixture");
    }

    private static JsonObject row(JsonObject model, int i) {
        return model.getAsJsonArray("Content").get(i).getAsJsonObject();
    }

    @Test public void repeatedLrcRowsHaveSeparateIntervalsAndOneEmbeddedOffset() {
        var model = parse(LRC, "\uFEFF[ar:Fixture]\r\n[offset:+120]\n[00:01.2][00:04.01]Same\n[00:02.005]Other\n[00:03.0]");
        assertEquals("Line", string(model, "Type"));
        assertEquals("Fixture", string(model, "Source"));
        assertEquals(3, model.getAsJsonArray("Content").size());
        assertEquals(1.2, decimal(row(model, 0), "StartTime"), 0);
        assertEquals(2.005, decimal(row(model, 0), "EndTime"), 0);
        assertEquals(3, decimal(row(model, 1), "EndTime"), 0);
        assertEquals(4.01, decimal(row(model, 2), "StartTime"), 0);
        assertFalse(model.toString().contains("Syllables"));
        applyDisplayOffset(model);
        applyDisplayOffset(model);
        assertEquals(1.08, decimal(row(model, 0), "StartTime"), 0.0001);
    }

    @Test public void enhancedClocksRetainExplicitIntervalsAndWordSpacing() {
        for (String text : List.of("[00:01]<00:01>Al<00:01.250>pha <00:01.5>Beta<00:02>",
                "[00:01]Al[00:01.250]pha [00:01.5]Beta[00:02]")) {
            var model = parse(ESLRC, text);
            assertEquals("Syllable", string(model, "Type"));
            var lead = vocal(row(model, 0));
            assertEquals("Alpha Beta", lineText(lead));
            assertEquals(1.25, decimal(lead.getAsJsonArray("Syllables").get(0).getAsJsonObject(), "EndTime"), 0);
            assertEquals(2, decimal(lead, "EndTime"), 0);
        }
    }

    @Test public void incompleteOrMixedEnhancedTextRemainsLineOnly() {
        for (String value : List.of("[00:01]Alpha Beta<00:03>", "[00:01]<00:01>Alpha <00:02>Beta",
                "[00:01]Alpha<00:02> Beta<00:03>\n[00:04]Other")) {
            var model = parse(LRC, value);
            assertEquals("Line", string(model, "Type"));
            assertEquals("Alpha Beta", lineText(row(model, 0)));
            assertFalse(model.toString().contains("Syllables"));
        }
    }

    @Test public void invalidLrcCannotTurnIntoAUsablePartialHit() {
        for (String text : List.of("[00:60]Bad", "[00:01]A\n[00:01]B", "[00:02]A\n[00:01]B",
                "[00:01]A\n[00:10]B", "[00:01]A<00:00>", "[00:01]A<00:01>",
                "[00:01]A<00:03>\n[00:02]B", "[00:01]A<00:02.0000>", "[00:01]A\u0000",
                "[00:01]A\n[00:03.1234]B", "[offset:10001]\n[00:01]A", "[00:01]\uD800",
                "[00:01]" + "界".repeat(90000))) {
            assertThrows(IllegalArgumentException.class, () -> parse(LRC, text));
        }
    }

    @Test public void ttmlPreservesConcurrentVocalsWithoutReusingAuxiliaryText() {
        var model = parse(TTML, HEAD + DUET + END);
        assertEquals("Syllable", string(model, "Type"));
        var group = row(model, 0);
        var lead = vocal(group);
        assertEquals("Alpha Beta", lineText(lead));
        assertEquals("a", string(lead, "Agent"));
        assertEquals("First", string(lead, "TranslatedText"));
        assertEquals("fr-CA", string(lead, "TranslationLanguage"));
        assertEquals("Reading", string(lead, "RomanizedText"));
        assertEquals("ja-Latn", string(lead, "RomanizationLanguage"));
        var bg = group.getAsJsonArray("Background").get(0).getAsJsonObject();
        assertEquals("Echo", lineText(bg));
        assertEquals(1.35, decimal(bg, "StartTime"), 0);
        assertEquals(1.8, decimal(bg, "EndTime"), 0);
        assertFalse(group.get("OppositeAligned").getAsBoolean());
        assertTrue(row(model, 1).get("OppositeAligned").getAsBoolean());
        assertFalse(vocal(row(model, 1)).has("TranslatedText"));
        assertFalse(model.toString().contains("Untagged"));
        assertEquals("First", string(row(lineDisplay(model), 0), "TranslatedText"));
        var adapted = new LyricsParser().parseLyrics(HEAD + DUET + END).syllableLyrics;
        assertEquals(1.2, adapted.startTime, 0);
        assertTrue(adapted.content.get(0) instanceof com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.SyllableVocalSet);
    }

    @Test public void lineFallbackPreservesBackingAndExplicitTranslation() {
        var model = parse(TTML, HEAD + DUET + "<p begin=\"4s\" end=\"5s\">Test &amp; \\</p>" + END);
        assertEquals("Line", string(model, "Type"));
        assertFalse(model.toString().contains("Syllables"));
        assertEquals("Echo", string(row(model, 0).getAsJsonArray("Background").get(0).getAsJsonObject(), "Text"));
        assertEquals("fr-CA", string(row(model, 0), "TranslationLanguage"));
        assertEquals("Test & \\", string(row(model, 2), "Text"));
    }

    @Test public void malformedTtmlAndUnsupportedProfilesFailClosed() {
        var parser = new LyricsParser();
        for (String text : List.of("<!DOCTYPE tt [<!ENTITY e SYSTEM 'file:///nonexistent'>]>" + HEAD + DUET + END,
                HEAD + "<xi:include xmlns:xi=\"http://www.w3.org/2001/XInclude\" href=\"fixture\"/>" + END,
                HEAD + "<div>".repeat(33) + DUET + "</div>".repeat(33) + END,
                HEAD + "<div/>".repeat(20001) + END, HEAD + DUET,
                HEAD.replace("ns/ttml", "ns/unknown") + DUET + END,
                HEAD + DUET.replace("1.756s", "1.4s") + END,
                HEAD + DUET.replace("1.35s", "0s") + END,
                HEAD + DUET.replace("1200ms", "15f") + END,
                HEAD + DUET.replace("1.55s", "NaN") + END,
                HEAD + DUET.replace("m:role", "role") + END,
                HEAD + DUET.replace("x-bg", "unsupported") + END)) {
            assertNull(parser.parseLyrics(text));
        }
        assertThrows(IllegalArgumentException.class, () -> parse(TTML, HEAD + DUET.replace("4s", "11s") + END));
        assertThrows(UnsupportedOperationException.class, () -> parse(TTML, HEAD + "<p>Plain</p>" + END));
    }

    @Test public void multilingualTimingIsScopedToVoiceAndOccurrence() {
        String second = "<span m:role=\"x-translation\" xml:lang=\"de\">Second</span>";
        String fixture = DUET.replace(">First</span>",
                "><span begin=\"1.45s\" end=\"2s\">First</span></span>" + second)
                .replace("Echo</span>", "Echo</span>" + second +
                        "<span m:role=\"x-translation\" xml:lang=\"fr-CA\">Backing</span>");
        var model = parse(TTML, HEAD + fixture + END);
        TtmlLyrics.selectTranslations(model, "FR-ca");
        var lead = vocal(row(model, 0));
        assertEquals("First", string(lead, "TranslatedText"));
        assertEquals(1.45, decimal(lead.getAsJsonArray("Translation").get(0).getAsJsonObject(), "StartTime"), 0);
        assertEquals("Backing", string(row(model, 0).getAsJsonArray("Background").get(0).getAsJsonObject(), "TranslatedText"));
        assertFalse(vocal(row(model, 1)).has("TranslatedText"));
        assertFalse(model.toString().contains("Second"));
        assertThrows(IllegalArgumentException.class, () ->
                parse(TTML, HEAD + fixture.replace("\"de\"", "\"fr-ca\"") + END));
        var many = new StringBuilder();
        for (int i = 0; i < 17; i++) many.append(second.replace("\"de\"", "\"de-x-" + i + "\""));
        assertThrows(IllegalArgumentException.class, () ->
                parse(TTML, HEAD + DUET.replace("First</span>", "First</span>" + many) + END));
    }

    @Test public void timedAuxiliariesKeepTheirOwnClocksAndRequireExplicitTranslationTags() {
        String timed = DUET.replace(">First</span>", "><span begin=\"1.45s\" end=\"2s\">First</span></span>")
                .replace(">Reading</span>", "><span begin=\"1.6s\" end=\"2s\">Reading</span></span>");
        var lead = vocal(row(parse(TTML, HEAD + timed + END), 0));
        assertEquals(1.45, decimal(lead.getAsJsonArray("Translation").get(0).getAsJsonObject(), "StartTime"), 0);
        assertEquals(1.6, decimal(lead.getAsJsonArray("Pronunciation").get(0).getAsJsonObject(), "StartTime"), 0);
        assertEquals("Alpha Beta", lineText(lead));
        for (var tag : List.of("", "xml:lang=\"bad_tag\"", "xml:lang=\"und\"")) {
            var untagged = vocal(row(parse(TTML, HEAD + timed.replace("xml:lang=\"fr-CA\"", tag) + END), 0));
            assertFalse(untagged.has("Translation"));
            assertFalse(untagged.has("TranslatedText"));
            assertTrue(untagged.has("Pronunciation"));
        }
    }

    @Test public void plainLrcDoesNotOverrideAValidatedDuetRole() {
        var lines = parse(LRC, "[00:01.2]Alpha Beta\n[00:02]Alpha Beta");
        assertFalse(row(lines, 1).has("OppositeAligned"));
        var result = enrich(lines, parse(TTML, HEAD + DUET + END));
        assertTrue(row(result, 1).get("OppositeAligned").getAsBoolean());
        assertFalse(row(result, 1).has("TranslatedText"));
        assertEquals("First", string(row(result, 0), "TranslatedText"));
    }

    @Test public void yrcUsesAbsoluteWordStartsAndPreservesLineBoundsAndUnicode() {
        var model = parse(YRC, """
                {"t":0,"c":[{"tx":"Fixture credit"}]}
                [offset:-240]
                [3200,2000](3300,200,0)Al(3500,300,0)pha(3800,100,0) (4100,500,0)β (x)
                [6000,1000](6000,100,0)甲(6100,200,0)乙
                """);
        assertEquals("Syllable", string(model, "Type"));
        assertEquals(0.24, decimal(model, "LyricOffset"), 0);
        assertFalse(model.toString().contains("Fixture credit"));
        var voice = vocal(row(model, 0));
        assertEquals(3.2, decimal(voice, "StartTime"), 0);
        assertEquals(5.2, decimal(voice, "EndTime"), 0);
        assertEquals("Alpha β (x)", lineText(voice));
        assertEquals("甲乙", lineText(vocal(row(model, 1))));
        var tokens = voice.getAsJsonArray("Syllables");
        assertEquals(3, tokens.size());
        assertEquals(3.3, decimal(tokens.get(0).getAsJsonObject(), "StartTime"), 0);
        assertEquals(4.6, decimal(tokens.get(2).getAsJsonObject(), "EndTime"), 0);
    }

    @Test public void yrcRejectsPartialMalformedRelativeOrOverlappingWords() {
        for (String bad : List.of("[offset:-10001]\n[0,200](0,100,0)A",
                "[offset:1]\n[offset:2]\n[0,200](0,100,0)A", "untimed", "[9000,1001](9000,100,0)A", "[1000,500](0,100,0)A",
                "[0,200](0,0,0)A", "[0,100](0,101,0)A", "[0,300](0,200,0)A(100,100,0)B",
                "[0,300](0,100,0)A(120,x,0)B", "[0,100](0,100,0)", "[1,2]A", "{\"c\":}",
                "[0,100](0,50,0)A(50,20,0)", "[0,200](0,100,0)A\n[00:01]Other")) {
            assertThrows(IllegalArgumentException.class, () -> parse(YRC, bad));
        }
    }

    @Test public void interruptedParsesAreCancelled() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class, () -> parse(TTML, HEAD + DUET + END));
        } finally { Thread.interrupted(); }
    }
}
