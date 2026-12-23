package com.lenerd46.spotifyplus.hooks;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;

/** Only a normalized, explicitly confirmed copy is retained. No URI, path or persistent grant. */
final class ImportedLyrics {
    static final String STORE = "SpotifyPlusImportedLyrics";
    static final String UNAVAILABLE = "Imported lyrics unavailable for this recording. Choose another source or import again.";
    static final long MIB = 1024L * 1024;
    static final int MAX_MIB = 32;
    static final int DEFAULT_MIB = MAX_MIB;
    static final String LIMIT_KEY = "lyrics_import_limit_mib_v1";
    private static final String USED_KEY = "used_bytes_v1";
    enum SaveResult { SAVED, FULL, STALE }

    static int limitMiB(SharedPreferences prefs) {
        try {
            int limit = prefs.getInt(LIMIT_KEY, DEFAULT_MIB);
            return validLimit(limit) ? limit : DEFAULT_MIB;
        } catch (ClassCastException invalidRestore) { return DEFAULT_MIB; }
    }

    static boolean validLimit(int limit) {
        return limit >= 1 && limit <= MAX_MIB;
    }

    static boolean setLimitMiB(SharedPreferences prefs, int limit) {
        if (!validLimit(limit)) return false;
        prefs.edit().putInt(LIMIT_KEY, limit).apply();
        return true;
    }

    private static long bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    // Only normalized UTF-8 content counts. Update the total in the same edit as each copy.
    // Stores predating the byte budget have no counter and contain at most 24 copies.
    static synchronized long usedBytes(SharedPreferences files) {
        long total = files.getLong(USED_KEY, -1);
        if (total >= 0) return total;
        total = 0;
        for (Object value : files.getAll().values()) {
            if (value instanceof String raw) total += bytes(raw);
        }
        return total;
    }
    private static final Pattern TAG = Pattern.compile("(?i)\\[(ti|ar|al|length|spotifyId):([^]]*)]");
    record Candidate(String id, long duration, String raw) {
        LyricsVersions.Version version() { return new LyricsVersions.Version(id, IMPORTED, raw, 0, true); }
    }

    static SharedPreferences files(Context context) {
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    static boolean eligible(Recording recording) {
        return recording != null && recording.id() != null && recording.id().matches("[A-Za-z0-9]{22}")
                && recording.track() != null && ("spotify:track:" + recording.id()).equals(recording.track().uri)
                && recording.duration() > 0 && recording.duration() <= 86_400_000;
    }

    static boolean sameRecording(Recording before, Recording now) {
        return eligible(before) && eligible(now) && before.id().equals(now.id()) && before.duration() == now.duration()
                && Objects.equals(before.track().title, now.track().title)
                && Objects.equals(before.track().artist, now.track().artist)
                && Objects.equals(before.track().album, now.track().album);
    }

    static TimedLyricsParser.Format format(String name) {
        if (name == null || name.lastIndexOf('.') < 1) throw new UnsupportedOperationException();
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "ttml" -> TimedLyricsParser.Format.TTML;
            case "yrc" -> TimedLyricsParser.Format.YRC;
            case "eslrc" -> TimedLyricsParser.Format.ESLRC;
            case "lrc" -> TimedLyricsParser.Format.LRC;
            default -> throw new UnsupportedOperationException();
        };
    }

    static Candidate read(Recording recording, TimedLyricsParser.Format format, InputStream stream) throws IOException {
        if (!eligible(recording) || stream == null) throw new IllegalArgumentException();
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int count = stream.read(buffer, 0, Math.min(buffer.length, TimedLyricsParser.LIMIT + 1 - out.size()));
            if (count < 0) break;
            if (count == 0 || out.size() + count > TimedLyricsParser.LIMIT) throw new IOException();
            out.write(buffer, 0, count);
        }
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        if (format != TimedLyricsParser.Format.TTML) {
            for (String row : text.split("\\R")) {
                var tag = TAG.matcher(row.replace("\uFEFF", "").strip());
                if (!tag.matches()) continue;
                String value = tag.group(2).strip();
                if (value.isEmpty()) continue;
                var track = recording.track();
                boolean matches = switch (tag.group(1).toLowerCase(Locale.ROOT)) {
                    case "ti" -> same(value, track.title);
                    case "ar" -> same(value, track.artist);
                    case "al" -> same(value, track.album);
                    case "length" -> Math.abs(TimedLyricsParser.clock(value) - recording.duration()) <= 2000;
                    default -> recording.id().equals(value);
                };
                if (!matches) throw new Mismatch();
            }
        }
        var model = TimedLyricsParser.parse(format, text, recording.duration(), IMPORTED, recording.id());
        return new Candidate(recording.id(), recording.duration(), model.toString());
    }

    static final class Mismatch extends IllegalArgumentException {}

    private static boolean same(String value, String expected) {
        return expected != null && value.equalsIgnoreCase(expected.strip());
    }

    static Candidate available(SharedPreferences files, Recording current) {
        return available(files, current, null);
    }

    private static Candidate available(SharedPreferences files, Recording current, String displayTarget) {
        if (!eligible(current)) return null;
        try {
            String raw = files.getString(current.id(), null);
            if (raw == null || raw.length() > TimedLyricsParser.LIMIT) return null;
            var model = JsonParser.parseString(raw).getAsJsonObject();
            long duration = Math.round(decimal(model, "EndTime") * 1000);
            if (duration <= 0 || duration > 86_400_000 || Math.abs(duration - current.duration()) > 2000
                    || !IMPORTED.equals(string(model, "Source")) || array(model.get("Content")).isEmpty()
                    || !("Line".equals(string(model, "Type")) || "Syllable".equals(string(model, "Type")))) return null;
            if (displayTarget != null && raw.contains("\"TranslationLanguage\"")) {
                TtmlLyrics.selectTranslations(model, displayTarget);
                raw = model.toString();
            }
            return new Candidate(current.id(), duration, raw);
        } catch (RuntimeException malformed) { return null; }
    }

    static Resolved resolve(SharedPreferences files, Recording current, String target) {
        var copy = available(files, current, target == null ? "" : target);
        return copy == null ? new Resolved(null, UNAVAILABLE, false, current.duration(), null)
                : new Resolved(copy.raw, "", false, current.duration(),
                        com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner.IMPORTED);
    }

    // Compare the exact previous value so a pending confirmation cannot replace a newer copy.
    static synchronized SaveResult save(SharedPreferences files, SharedPreferences prefs, Recording current,
                                      Candidate candidate, String previous) {
        if (!eligible(current) || !current.id().equals(candidate.id) || candidate.duration != current.duration()
                || !Objects.equals(previous, files.getString(candidate.id, null))) return SaveResult.STALE;
        long used = usedBytes(files);
        long projected = used - bytes(previous) + bytes(candidate.raw);
        // Lowering the budget never evicts anything. Allow replacements that do not grow usage.
        if (projected > used && projected > limitMiB(prefs) * MIB) return SaveResult.FULL;
        files.edit().putString(candidate.id, candidate.raw).putLong(USED_KEY, projected).apply();
        return SaveResult.SAVED;
    }

    static synchronized boolean remove(SharedPreferences files, SharedPreferences prefs, String id, String previous) {
        if (!Objects.equals(previous, files.getString(id, null))) return false;
        if (previous != null) {
            long remaining = usedBytes(files) - bytes(previous);
            var edit = files.edit().remove(id);
            if (remaining > 0) edit.putLong(USED_KEY, remaining);
            else edit.remove(USED_KEY);
            edit.apply();
        }
        LyricsVersions.useImport(prefs, id, false);
        return true;
    }
}
