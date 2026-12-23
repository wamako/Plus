package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;

/** Normalizes bounded text, never opens a file or resolves an identifier. All input clocks are absolute. */
public final class TimedLyricsParser {
    public enum Format { LRC, ESLRC, TTML, YRC }
    static final int LIMIT = 256 * 1024;
    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?)]");
    private static final Pattern INLINE = Pattern.compile("<(\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?)>");
    private static final Pattern META = Pattern.compile("\\[([A-Za-z][\\w-]*):(.*)]");
    private static final Pattern CLOCK = Pattern.compile("(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)(?:\\.(\\d{1,3}))?");
    private static final Pattern SECONDS = Pattern.compile("(\\d{1,5})(?:\\.(\\d{1,3}))?s");

    private final long duration;
    private final JsonArray content = new JsonArray();
    private boolean lineOnly;
    private int offset;
    private boolean hasOffset;
    private long last = -1;

    TimedLyricsParser(long duration) { this.duration = duration; }

    /** Invalid input throws IllegalArgumentException. Unsupported profiles throw UnsupportedOperationException. */
    public static JsonObject parse(Format format, String text, long duration, String source) {
        return parse(format, text, duration, source, null);
    }

    static JsonObject parse(Format format, String text, long duration, String source, String expectedId) {
        require(format != null && duration > 0 && duration <= 86_400_000 && source != null && !source.isBlank() && source.length() <= 300);
        require(text != null && text.length() <= LIMIT && !text.isBlank());
        try {
            require(StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text)).remaining() <= LIMIT);
        } catch (CharacterCodingException malformed) { throw new IllegalArgumentException(); }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        require(text.codePoints().noneMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t'));
        var parser = new TimedLyricsParser(duration);
        if (format == Format.TTML) TtmlLyrics.read(text, parser, duration, expectedId);
        else if (format == Format.YRC) parser.yrc(text);
        else parser.lrc(text, format);
        return parser.finish(source);
    }

    JsonObject finish(String source) {
        require(!content.isEmpty());
        var groups = content;
        if (lineOnly) {
            groups = new JsonArray();
            for (var item : content) {
                var group = item.getAsJsonObject();
                var lead = group.remove("Lead").getAsJsonObject();
                flatten(lead);
                for (var bg : array(group.get("Background"))) flatten(bg.getAsJsonObject());
                for (var entry : group.entrySet()) lead.add(entry.getKey(), entry.getValue());
                groups.add(lead);
            }
        }
        var output = result(lineOnly ? "Line" : "Syllable", source, duration, groups);
        if (offset != 0) output.addProperty("LyricOffset", -offset / 1000d);
        require(output.toString().getBytes(StandardCharsets.UTF_8).length <= LIMIT);
        return output;
    }

    private static void flatten(JsonObject voice) {
        voice.addProperty("Text", lineText(voice));
        voice.remove("Syllables");
    }

    static void require(boolean condition) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (!condition) throw new IllegalArgumentException("Invalid timed lyrics");
    }

    static long clock(String text) {
        var match = CLOCK.matcher(text);
        if (match.matches()) {
            int minutes = Integer.parseInt(match.group(2));
            int hours = match.group(1) == null ? 0 : Integer.parseInt(match.group(1));
            require(match.group(1) == null || minutes < 60);
            return ((hours * 60L + minutes) * 60 + Integer.parseInt(match.group(3))) * 1000 + fraction(match.group(4));
        }
        match = SECONDS.matcher(text);
        if (match.matches()) return Long.parseLong(match.group(1)) * 1000 + fraction(match.group(2));
        if (text.matches("\\d{1,8}ms")) return Long.parseLong(text.substring(0, text.length() - 2));
        throw new IllegalArgumentException("Unsupported or malformed clock");
    }

    private static int fraction(String digits) {
        return digits == null ? 0 : Integer.parseInt((digits + "000").substring(0, 3));
    }

    void add(long start, JsonObject lead, JsonArray backing, boolean opposite) {
        require(start >= last && start < duration && content.size() < 4096);
        last = start;
        var group = new JsonObject();
        group.addProperty("Type", "Vocal");
        if (lead.has("Agent")) group.addProperty("OppositeAligned", opposite);
        group.add("Lead", lead);
        if (!backing.isEmpty()) group.add("Background", backing);
        if (!lead.has("Syllables")) lineOnly = true;
        for (var bg : backing) if (!bg.getAsJsonObject().has("Syllables")) lineOnly = true;
        content.add(group);
    }

    private static final Pattern YRC_LINE = Pattern.compile("^\\[(\\d{1,8}),(\\d{1,8})]");
    private static final Pattern YRC_WORD = Pattern.compile("\\((\\d{1,8}),(\\d{1,8}),(-?\\d{1,8})\\)");
    private static final Pattern BROKEN_WORD = Pattern.compile("\\([-+]?\\d+,");

    private boolean metadata(String row) {
        var meta = META.matcher(row);
        if (!meta.matches()) return false;
        if ("offset".equalsIgnoreCase(meta.group(1))) {
            require(!hasOffset && meta.group(2).strip().matches("[+-]?\\d{1,5}"));
            offset = Integer.parseInt(meta.group(2).strip());
            require(Math.abs(offset) <= 10000);
            hasOffset = true;
        }
        return true;
    }

    private static void credit(String row) {
        try (var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(row))) {
            reader.setStrictness(com.google.gson.Strictness.STRICT);
            reader.setNestingLimit(8);
            var entry = com.google.gson.JsonParser.parseReader(reader).getAsJsonObject();
            require(reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT
                    && number(entry, "t") >= 0 && entry.has("c") && entry.get("c").isJsonArray());
        } catch (java.io.IOException | com.google.gson.JsonParseException | IllegalStateException invalid) {
            if (invalid instanceof CancellationException cancelled) throw cancelled;
            throw new IllegalArgumentException("Invalid YRC metadata");
        }
    }

    /** Plain YRC uses absolute starts for both rows and words, including rows after an intro. */
    private void yrc(String text) {
        for (String input : text.split("\\R")) {
            String row = input.strip();
            if (row.isEmpty()) continue;
            // Credit records are not vocals and never supply recording identity or timing.
            if (row.startsWith("{")) {
                credit(row);
                continue;
            }
            if (metadata(row)) continue;
            var line = YRC_LINE.matcher(row);
            require(line.find());
            long start = Long.parseLong(line.group(1));
            long end = start + Long.parseLong(line.group(2));
            require(start < end && end <= duration);
            var word = YRC_WORD.matcher(row).region(line.end(), row.length());
            require(word.lookingAt());
            var tokens = new JsonArray();
            long previous = start;
            boolean more;
            do {
                long from = Long.parseLong(word.group(1));
                long to = from + Long.parseLong(word.group(2));
                require(from >= previous && to > from && to <= end && tokens.size() < 2048);
                previous = to;
                int begin = word.end();
                more = word.find();
                String value = row.substring(begin, more ? word.start() : row.length());
                require(!value.isEmpty() && !BROKEN_WORD.matcher(value).find());
                if (value.isBlank()) {
                    if (!tokens.isEmpty()) {
                        var prior = tokens.get(tokens.size() - 1).getAsJsonObject();
                        prior.addProperty("Text", string(prior, "Text") + " ");
                    }
                    continue;
                }
                var token = timing(from, to);
                token.addProperty("Text", value);
                tokens.add(token);
            } while (more);
            require(!tokens.isEmpty());
            var lead = lyricVocal(tokens);
            lead.addProperty("StartTime", start / 1000d);
            lead.addProperty("EndTime", end / 1000d);
            add(start, lead, new JsonArray(), false);
        }
    }

    private void lrc(String text, Format format) {
        var rows = new TreeMap<Long, String>();
        long previous = -1;
        int expanded = 0;
        for (String input : text.split("\\R")) {
            String row = input.strip();
            if (row.isEmpty()) continue;
            if (metadata(row)) continue;
            var stamp = STAMP.matcher(row);
            List<Long> starts = new ArrayList<>();
            int pos = 0;
            while (stamp.region(pos, row.length()).lookingAt()) {
                long start = clock(stamp.group(1));
                require(starts.size() < 4096 && (starts.isEmpty() || start > starts.get(starts.size() - 1)));
                starts.add(start);
                pos = stamp.end();
            }
            require(!starts.isEmpty() && starts.get(0) > previous);
            previous = starts.get(0);
            String value = row.substring(pos).strip();
            require(!value.matches("^\\[\\d+:.*") && (starts.size() == 1 || !hasBrokenMarker(value, format)));
            for (long start : starts) {
                expanded += value.length();
                require(expanded <= LIMIT && rows.size() < 4096 && (start < duration || start == duration && value.isEmpty()));
                require(rows.put(start, value) == null);
            }
        }
        for (var entry : rows.entrySet()) {
            String value = entry.getValue();
            if (value.isEmpty()) continue; // A timestamp-only row still closes the previous line.
            long start = entry.getKey();
            Long next = rows.higherKey(start);
            long end = next == null ? duration : next;
            var voice = enhanced(value, start, end, format);
            add(start, voice, new JsonArray(), false);
        }
    }

    private static JsonObject enhanced(String text, long start, long end, Format format) {
        var pattern = format == Format.ESLRC && !text.contains("<") ? STAMP : INLINE;
        var marker = pattern.matcher(text);
        var tokens = new JsonArray();
        int pos = 0;
        long from = start;
        StringBuilder plain = new StringBuilder();
        while (marker.find()) {
            String part = text.substring(pos, marker.start());
            long to = clock(marker.group(1));
            require(to >= from && to <= end && !hasBrokenMarker(part, format));
            if (!part.isBlank()) {
                require(to > from && tokens.size() < 2048);
                var token = timing(from, to);
                token.addProperty("Text", part);
                tokens.add(token);
            }
            plain.append(part);
            pos = marker.end();
            from = to;
        }
        String tail = text.substring(pos);
        require(!hasBrokenMarker(tail, format));
        if (pos > 0 && tail.isBlank() && !tokens.isEmpty()) {
            // A single end stamp after a whole phrase supplies only a line boundary.
            if (tokens.size() > 1 || plain.toString().strip().chars().noneMatch(Character::isWhitespace))
                return lyricVocal(tokens);
            var token = tokens.get(0).getAsJsonObject();
            token.addProperty("Text", plain.toString().strip());
            return token;
        }
        // A missing last boundary cannot establish the end of the final word.
        String value = plain.append(tail).toString().strip();
        require(!value.isBlank() && from < end);
        var voice = timing(start, end);
        voice.addProperty("Text", value);
        return voice;
    }

    private static boolean hasBrokenMarker(String part, Format format) {
        return part.matches(".*<\\d.*") || format == Format.ESLRC && part.matches(".*\\[\\d.*");
    }
}
