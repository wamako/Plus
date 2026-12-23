package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import static com.lenerd46.spotifyplus.hooks.TimedLyricsParser.*;
import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;

/** Absolute media-time TTML lyric subset. Keep at most one paragraph's mixed content. */
final class TtmlLyrics extends DefaultHandler {
    private static final String TT = "http://www.w3.org/ns/ttml";
    private static final String META = TT + "#metadata";
    private static final String XML = "http://www.w3.org/XML/1998/namespace";
    private final TimedLyricsParser output;
    private final long duration;
    private final ArrayDeque<Node> stack = new ArrayDeque<>();
    private final java.util.Set<String> spotifyIds = new java.util.HashSet<>();
    private int identifierCount;
    private int elements;
    private boolean body;
    private String firstAgent;

    private TtmlLyrics(TimedLyricsParser output, long duration) {
        this.output = output;
        this.duration = duration;
    }

    static void read(String text, TimedLyricsParser output, long duration, String expectedId) {
        // Reject all declarations before XML processing, including internal subsets. A character
        // reader prevents an encoding declaration from changing the bytes being inspected.
        require(!text.contains("<!"));
        var factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        try {
            var reader = new TtmlLyrics(output, duration);
            factory.newSAXParser().parse(new InputSource(new StringReader(text)), reader);
            if (expectedId != null && !reader.spotifyIds.isEmpty() && !reader.spotifyIds.contains(expectedId))
                throw new ImportedLyrics.Mismatch();
        } catch (SAXException | IOException malformed) {
            throw new IllegalArgumentException("Invalid TTML");
        } catch (ParserConfigurationException unavailable) {
            throw new UnsupportedOperationException("XML reader unavailable");
        }
    }

    // Platform IDs are untrusted hints. Only Spotify has a local counterpart.
    private void identifier(String key, String value) {
        if (key == null) return;
        switch (key.toLowerCase(Locale.ROOT)) {
            case "spotifyid", "spotify_id" -> {
                require(value != null && value.matches("[A-Za-z0-9]{22}"));
                spotifyIds.add(value);
            }
            case "isrc" -> require(value != null && value.matches("(?i)[a-z]{2}-?[a-z0-9]{3}-?[0-9]{2}-?[0-9]{5}"));
            case "ncmmusicid" -> require(value != null && value.matches("[1-9][0-9]{0,18}"));
            default -> { return; }
        }
        require(++identifierCount <= 128);
    }

    @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
        throw new SAXException("External resolution disabled");
    }

    @Override public void processingInstruction(String target, String data) throws SAXException {
        throw new SAXException("Processing instructions disabled");
    }

    private static final class Node {
        final String name, agent, role, language;
        final long start, end;
        final boolean timed, header;
        final List<Node> children = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        String before;

        Node(String name, Attributes attrs, Node parent, long duration, boolean header) {
            this.header = header;
            this.name = name;
            for (int i = 0; !header && i < attrs.getLength(); i++) {
                String key = attrs.getLocalName(i);
                if (key.equals("role") || key.equals("agent")) require(META.equals(attrs.getURI(i)));
            }
            role = attrs.getValue(META, "role");
            agent = attrs.getValue(META, "agent");
            language = attrs.getValue(XML, "lang");
            String begin = attrs.getValue("begin"), finish = attrs.getValue("end");
            timed = !header && (begin != null || finish != null);
            long lower = parent == null ? 0 : parent.start;
            long upper = parent == null ? duration : parent.end;
            if (!header && (attrs.getValue("dur") != null || attrs.getValue("timeContainer") != null
                    || attrs.getValue(TT + "#parameter", "timeBase") != null &&
                    !"media".equals(attrs.getValue(TT + "#parameter", "timeBase"))))
                throw new UnsupportedOperationException("Unsupported TTML timing");
            require(!timed || begin != null && finish != null);
            start = timed ? clock(begin) : lower;
            end = timed ? clock(finish) : upper;
            require(start >= lower && end > start && end <= upper);
        }
    }

    @Override public void startElement(String uri, String name, String qualified, Attributes attrs) {
        require(stack.size() < 32 && ++elements <= 20000 && attrs.getLength() <= 64);
        require(!"http://www.w3.org/2001/XInclude".equals(uri));
        Node parent = stack.peek();
        boolean header = parent != null && (parent.header || parent.name.equals("tt") && name.equals("head"));
        if (parent == null || !parent.header) require(TT.equals(uri));
        if (header && name.equals("meta")) identifier(attrs.getValue("key"), attrs.getValue("value"));
        if (!header) {
            boolean supported = switch (name) {
                case "tt" -> parent == null;
                case "body" -> parent != null && parent.name.equals("tt") && !body;
                case "div", "p" -> parent != null && (parent.name.equals("body") || parent.name.equals("div"));
                case "span" -> parent != null && (parent.name.equals("p") || parent.name.equals("span"));
                default -> false;
            };
            if (!supported) throw new UnsupportedOperationException("Unsupported TTML structure");
        }
        Node node = new Node(name, attrs, parent, duration, header);
        if (!header && !name.equals("p") && !name.equals("span") && (node.role != null || node.agent != null))
            throw new UnsupportedOperationException("Inherited vocal roles");
        if (!header && name.equals("body")) body = true;
        if (!header && name.equals("span")) {
            node.before = parent.text.toString();
            parent.text.setLength(0);
            parent.children.add(node);
        }
        stack.push(node);
    }

    @Override public void characters(char[] ch, int start, int length) {
        Node node = stack.peek();
        if (node == null || node.header) return;
        if (node.name.equals("span") || node.name.equals("p")) node.text.append(ch, start, length);
        else for (int i = start; i < start + length; i++) require(Character.isWhitespace(ch[i]));
    }

    @Override public void endElement(String uri, String name, String qualified) {
        Node node = stack.pop();
        if (node.header || !name.equals("p")) return;
        if (!node.timed || node.role != null) throw new UnsupportedOperationException("Expected timed lead paragraph");
        if (node.agent != null) {
            require(node.agent.matches("[A-Za-z_][A-Za-z0-9_.-]{0,63}"));
            if (firstAgent == null) firstAgent = node.agent;
        }
        var backing = new JsonArray();
        var lead = voice(node, backing);
        output.add(node.start, lead, backing, node.agent != null && !node.agent.equals(firstAgent));
    }

    private static JsonObject voice(Node node, JsonArray backing) {
        var tokens = new JsonArray();
        var plain = new StringBuilder();
        var extra = new JsonObject();
        boolean complete = true;
        long previousEnd = node.start;
        for (Node span : node.children) {
            plain.append(span.before);
            if (!span.before.isBlank()) complete = false;
            if (span.role != null) {
                if ("x-bg".equals(span.role)) {
                    require(backing != null && backing.size() < 16);
                    backing.add(voice(span, null));
                } else auxiliary(span, extra);
                continue;
            }
            if (span.agent != null || !span.children.isEmpty()) throw new UnsupportedOperationException("Nested lead span");
            String value = span.text.toString();
            plain.append(value);
            if (!span.timed) {
                if (!value.isBlank()) complete = false;
                continue;
            }
            require(!value.isBlank() && span.start >= previousEnd && tokens.size() < 2048);
            previousEnd = span.end;
            if (!tokens.isEmpty() && !span.before.isEmpty()) {
                var last = tokens.get(tokens.size() - 1).getAsJsonObject();
                last.addProperty("Text", string(last, "Text") + " ");
            }
            var token = timing(span.start, span.end);
            token.addProperty("Text", value);
            tokens.add(token);
        }
        plain.append(node.text);
        require(!plain.toString().isBlank());
        JsonObject voice;
        if (complete && node.text.toString().isBlank() && !tokens.isEmpty()) voice = lyricVocal(tokens);
        else {
            voice = timing(node.start, node.end);
            voice.addProperty("Text", plain.toString().strip());
        }
        if (node.agent != null) voice.addProperty("Agent", node.agent);
        for (var entry : extra.entrySet()) voice.add(entry.getKey(), entry.getValue());
        return voice;
    }

    private static final List<String> FIELDS = List.of("TranslatedText", "TranslationLanguage", "Translation");

    private static String tag(String language) {
        return language.replace('_', '-').toLowerCase(Locale.ROOT);
    }

    private static void addTranslation(JsonObject voice, JsonObject translation) {
        // Preserve the original shape when there's just one translation.
        var variants = voice.getAsJsonObject("TranslationVariants");
        if (variants == null && !voice.has("TranslationLanguage")) {
            translation.entrySet().forEach(e -> voice.add(e.getKey(), e.getValue()));
            return;
        }
        if (variants == null) {
            variants = new JsonObject();
            var first = new JsonObject();
            for (String field : FIELDS) if (voice.has(field)) first.add(field, voice.remove(field));
            variants.add(tag(string(first, "TranslationLanguage")), first);
            voice.add("TranslationVariants", variants);
        }
        String key = tag(string(translation, "TranslationLanguage"));
        require(variants.size() < 16 && !variants.has(key));
        variants.add(key, translation);
    }

    // Project a fresh display copy before offset application or line-only conversion.
    static void selectTranslations(JsonObject model, String target) {
        String key = tag(target == null ? "" : target);
        for (var item : array(model.get("Content"))) {
            var group = item.getAsJsonObject();
            selectVoice(vocal(group), key);
            for (var bg : array(group.get("Background"))) selectVoice(bg.getAsJsonObject(), key);
        }
    }

    private static void selectVoice(JsonObject voice, String key) {
        var variants = object(voice.remove("TranslationVariants"));
        if (variants == null) {
            if (voice.has("TranslationLanguage") && !key.equals(tag(string(voice, "TranslationLanguage")))) {
                for (String field : FIELDS) voice.remove(field);
            }
            return;
        }
        var selected = object(variants.get(key));
        if (selected != null && key.equals(tag(string(selected, "TranslationLanguage")))) {
            for (String field : FIELDS) if (selected.has(field)) voice.add(field, selected.get(field));
        }
    }

    private static void auxiliary(Node span, JsonObject extra) {
        for (Node child : span.children) {
            if (child.role != null) throw new UnsupportedOperationException("Nested auxiliary role");
        }
        var parsed = voice(span, null);
        String text = lineText(parsed);
        String language = span.language;
        if (language != null) {
            try {
                var locale = new Locale.Builder().setLanguageTag(language).build();
                if (locale.getLanguage().isEmpty() || language.length() > 63) return;
            } catch (java.util.IllformedLocaleException invalid) { return; }
        }
        switch (span.role) {
            case "x-translation" -> {
                if (language == null) return; // Never inherit the song's language.
                JsonObject translation = new JsonObject();
                translation.addProperty("TranslatedText", text);
                translation.addProperty("TranslationLanguage", language);
                if (parsed.has("Syllables")) translation.add("Translation", parsed.get("Syllables"));
                addTranslation(extra, translation);
            }
            case "x-roman", "x-romanization" -> {
                require(!extra.has("RomanizedText"));
                extra.addProperty("RomanizedText", text);
                if (parsed.has("Syllables")) extra.add("Pronunciation", parsed.get("Syllables"));
                if (language != null) extra.addProperty("RomanizationLanguage", language);
            }
            default -> throw new UnsupportedOperationException("Unknown TTML vocal role");
        }
    }
}
