package com.lenerd46.spotifyplus.api2;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Redacts and bounds a user-selected Spotify Plus diagnostic report. */
public final class DiagnosticDigest {
    public static final int DEFAULT_MAX_UTF8_BYTES = 190 * 1024;

    private static final Pattern BEARER = Pattern.compile("(?i)(\\bauthorization\\s*[:=]\\s*bearer\\s+)[^\\s,;]+|\\bbearer\\s+[A-Za-z0-9._~+/-]+=*");
    private static final Pattern GENIUS_SECRET = Pattern.compile("(?i)([\"']?\\b(?:genius[_-]?(?:client[_-]?)?(?:access[_-]?)?token(?:[_-]?iv[_-]?v\\d+)?|client[_-]?access[_-]?token|clientAccessToken|accessToken|geniusToken)\\b[\"']?)(\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;}\"&]+)");
    private static final Pattern SECRET = Pattern.compile("(?i)([\"']?\\b(?:access[_-]?token|refresh[_-]?token|client[_-]?token|token|cookie|set-cookie|password|secret)\\b[\"']?)(\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;}\"&]+)");
    private static final Pattern EMAIL = Pattern.compile("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)(\\baccount(?:[_ -]?id)?\\s*[:=]\\s*)[A-Za-z0-9._:-]+|spotify:user:[A-Za-z0-9]+");
    private static final Pattern ROUTINE_POLL = Pattern.compile("(?i).*(?:state|queue).*(?:poll|refresh).*");
    private static final Pattern FAILURE = Pattern.compile("(?i).*(?:error|failed|failure|exception|fatal|crash|warning|\\bwarn\\b).*");

    private static final class Line {
        final String text;
        int repeats = 1;
        final boolean failure;

        Line(String text) {
            this.text = text;
            this.failure = FAILURE.matcher(text).matches();
        }

        String render() {
            return repeats > 1 ? text + " (×" + repeats + ")" : text;
        }
    }

    private DiagnosticDigest() {}

    public static String redact(String input) {
        if (input == null || input.isEmpty()) return "";
        String result = BEARER.matcher(input).replaceAll("$1[REDACTED]");
        result = GENIUS_SECRET.matcher(result).replaceAll("$1$2[REDACTED]");
        result = SECRET.matcher(result).replaceAll("$1$2[REDACTED]");
        result = EMAIL.matcher(result).replaceAll("[REDACTED_EMAIL]");
        result = ACCOUNT.matcher(result).replaceAll("$1[REDACTED]");
        return result.replaceAll("[\\u0000-\\u0008\\u000b\\u000c\\u000e-\\u001f\\u007f]", " ").trim();
    }

    /** Redacts selected diagnostic lines, folds repeated/noisy output, and enforces a UTF-8 byte limit. */
    public static String digest(List<String> input, int maxUtf8Bytes) {
        if (maxUtf8Bytes < 0) throw new IllegalArgumentException("maxUtf8Bytes must not be negative");
        if (maxUtf8Bytes == 0 || input == null || input.isEmpty()) return "";

        List<Line> lines = new ArrayList<>();
        for (String raw : input) {
            String line = redact(raw);
            if (line.isEmpty() || (ROUTINE_POLL.matcher(line).matches() && !FAILURE.matcher(line).matches())) continue;
            if (!lines.isEmpty() && lines.get(lines.size() - 1).text.equals(line)) {
                lines.get(lines.size() - 1).repeats++;
            } else {
                lines.add(new Line(line));
            }
        }
        if (lines.isEmpty()) return "";

        String complete = join(lines);
        if (utf8Length(complete) <= maxUtf8Bytes) return complete;

        List<Line> kept = new ArrayList<>(lines);
        int omitted = 0;
        while (true) {
            String omission = omitted == 0 ? "" : "[" + omitted + " diagnostic lines omitted to fit the size limit]\n";
            String candidate = omission + join(kept);
            if (utf8Length(candidate) <= maxUtf8Bytes) return candidate;

            int ordinary = firstIndex(kept, false);
            if (ordinary >= 0) {
                kept.remove(ordinary);
                omitted++;
                continue;
            }

            if (kept.size() > 1) {
                kept.remove(0);
                omitted++;
                continue;
            }

            if (kept.isEmpty()) return utf8Prefix(omission, maxUtf8Bytes);
            String marker = omitted == 0 ? "" : "[" + omitted + " omitted]\n";
            int available = Math.max(0, maxUtf8Bytes - utf8Length(marker));
            return marker + utf8Prefix(kept.get(0).render(), available);
        }
    }

    private static int firstIndex(List<Line> lines, boolean failures) {
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).failure == failures) return i;
        return -1;
    }

    private static String join(List<Line> lines) {
        StringBuilder output = new StringBuilder();
        for (Line line : lines) {
            if (output.length() > 0) output.append('\n');
            output.append(line.render());
        }
        return output.toString();
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String utf8Prefix(String value, int maxBytes) {
        if (maxBytes <= 0 || value.isEmpty()) return "";
        StringBuilder output = new StringBuilder();
        int used = 0;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            int count = Character.charCount(codePoint);
            String unit = value.substring(offset, Math.min(value.length(), offset + count));
            int bytes = utf8Length(unit);
            if (used + bytes > maxBytes) break;
            output.append(unit);
            used += bytes;
            offset += count;
        }
        return output.toString();
    }
}
