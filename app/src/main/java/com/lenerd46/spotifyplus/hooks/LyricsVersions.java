package com.lenerd46.spotifyplus.hooks;

import android.content.SharedPreferences;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;

/** Comparison is a read-only snapshot. Only an explicit action writes a per-track preference. */
final class LyricsVersions {
    static final String INSTRUMENTAL = "Marked instrumental";
    static final String INSTRUMENTAL_MESSAGE = "Marked instrumental for this track. Open Lyrics source to undo.";
    private static final String USE_FILE = "lyrics_use_import_v1_";

    static boolean usingImport(SharedPreferences prefs, String id) {
        return prefs.getBoolean(USE_FILE + id, false);
    }

    static void useImport(SharedPreferences prefs, String id, boolean use) {
        var edit = prefs.edit();
        if (use) edit.putBoolean(USE_FILE + id, true).remove(MUTED + id);
        else edit.remove(USE_FILE + id);
        edit.apply();
    }

    private static final String PIN = "lyrics_correction_v1_";
    private static final String MUTED = "lyrics_instrumental_v1_";
    private static final List<String> SOURCES = List.of(ORIGINAL, LOCAL, LRCLIB, LYRICS_PLUS, EXTERNAL);

    static String pinned(SharedPreferences prefs, String id) {
        String source = prefs.getString(PIN + id, "");
        if (EXTERNAL.equals(source) && externalPin(prefs, id).isEmpty()) return "";
        return SOURCES.contains(source) ? source : "";
    }

    static String externalPin(SharedPreferences prefs, String id) {
        if (!EXTERNAL.equals(prefs.getString(PIN + id, ""))) return "";
        String version = prefs.getString("lyrics_external_pin_" + ExternalLyricsProvider.scope(prefs) + "_" + id, "");
        return ExternalLyricsProvider.validVersion(version) ? version : "";
    }

    static boolean instrumental(SharedPreferences prefs, String id) {
        return prefs.getBoolean(MUTED + id, false);
    }

    static void mark(SharedPreferences prefs, String id, boolean instrumental) {
        var edit = prefs.edit();
        if (instrumental) edit.putBoolean(MUTED + id, true);
        else edit.remove(MUTED + id);
        edit.apply();
    }

    static void undo(SharedPreferences prefs, String id) {
        if (usingImport(prefs, id)) useImport(prefs, id, false);
        else prefs.edit().remove(PIN + id).apply();
    }

    static SharedPreferences.Editor choose(SharedPreferences prefs, String id, String source) {
        var edit = prefs.edit();
        if (EXTERNAL.equals(source)) edit.putString("lyrics_external_choice_" + id, ExternalLyricsProvider.scope(prefs));
        return edit.remove(USE_FILE + id).remove(PIN + id).remove(MUTED + id).putString("lyrics_provider_" + id, source);
    }

    record Version(String id, String source, String raw, long deltaMs, boolean byId) {
        String evidence() {
            if (IMPORTED.equals(source)) return "Local file · manual match";
            if (byId) return LOCAL.equals(source) ? "Saved for this track" : "Spotify track ID";
            return "Title, artist and album match · " +
                    (deltaMs == 0 ? "same duration" : String.format(Locale.ROOT, "%+d ms", deltaMs));
        }

        String preview() {
            try { return render(); }
            catch (RuntimeException malformed) { return ""; }
        }

        private String render() {
            var lyrics = JsonParser.parseString(raw).getAsJsonObject();
            String type = string(lyrics, "Type");
            String timing = switch (type) {
                case "Syllable" -> "Word timing";
                case "Line" -> "Line timing";
                case "Static" -> "Unsynced";
                default -> "";
            };
            StringBuilder text = new StringBuilder(timing).append("\n").append(evidence());
            for (String field : List.of("Source", "UpstreamSource", "EnrichmentSource")) {
                String credit = string(lyrics, field).strip();
                if (!credit.isEmpty() && !credit.equals(source)) {
                    text.append("\n").append(field.equals("EnrichmentSource") ? "Enrichment · " : "From · ")
                            .append(credit, 0, Math.min(credit.length(), 100));
                }
            }
            applyDisplayOffset(lyrics);
            int shown = 0;
            for (var item : array(lyrics.get(type.equals("Static") ? "Lines" : "Content"))) {
                JsonObject group = object(item);
                if (group == null || "Interlude".equals(string(group, "Type"))) continue;
                var lead = vocal(group);
                String line = lineText(lead).strip();
                if (line.isEmpty()) continue;
                text.append(shown == 0 ? "\n\n" : "\n");
                double start = decimal(lead, "StartTime");
                if (!type.equals("Static") && Double.isFinite(start) && start >= 0) {
                    long ms = Math.round(start * 1000);
                    text.append(String.format(Locale.ROOT, "%d:%02d.%03d  ", ms / 60000, ms / 1000 % 60, ms % 1000));
                }
                text.append(line, 0, Math.min(120, line.length()));
                if (++shown == 5) break;
            }
            return shown == 0 || timing.isEmpty() ? "" : text.toString();
        }
    }

    // Only validated single-record hits get here. The displayed delta is the actual
    // provider duration difference, not the duration of the normalized lyric model.
    static List<Version> rank(String id, String original, String local, long duration, Attempt lrc, Attempt plus) {
        List<Version> versions = new ArrayList<>();
        if (original != null) versions.add(new Version(id, ORIGINAL, original, 0, true));
        if (local != null) versions.add(new Version(id, LOCAL, local, 0, true));
        add(versions, id, LRCLIB, duration, lrc);
        add(versions, id, LYRICS_PLUS, duration, plus);
        versions.sort(Comparator.comparing((Version v) -> !v.byId)
                .thenComparingLong(v -> Math.abs(v.deltaMs)));
        return List.copyOf(versions);
    }

    private static void add(List<Version> versions, String id, String source, long duration, Attempt hit) {
        if (hit == null || hit.outcome() != Outcome.HIT || hit.converted() == null
                || duration <= 0 || hit.matchedMs() <= 0 || Math.abs(hit.matchedMs() - duration) > 2000) return;
        versions.add(new Version(id, source, hit.converted(), hit.matchedMs() - duration, false));
    }

    static boolean apply(SharedPreferences prefs, String id, Version selected, List<Version> current) {
        if (selected == null || !id.equals(selected.id) || !current.contains(selected) || selected.preview().isEmpty()
                || (!IMPORTED.equals(selected.source) && !SOURCES.contains(selected.source))
                || (LRCLIB.equals(selected.source) && !prefs.getBoolean("lyrics_lrclib_enabled", false))
                || (LYRICS_PLUS.equals(selected.source) && !prefs.getBoolean("lyrics_lyricsplus_enabled", false))) return false;
        if (EXTERNAL.equals(selected.source)) {
            if (!prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false)) return false;
            var data = JsonParser.parseString(selected.raw).getAsJsonObject();
            String version = string(data, "ExternalVersionId");
            String scope = ExternalLyricsProvider.scope(prefs);
            if (!scope.equals(string(data, "ExternalScope")) || !ExternalLyricsProvider.validVersion(version)) return false;
            prefs.edit().remove(USE_FILE + id).remove(MUTED + id).putString(PIN + id, EXTERNAL)
                    .putString("lyrics_external_pin_" + scope + "_" + id, version).apply();
        } else if (IMPORTED.equals(selected.source)) useImport(prefs, id, true);
        else prefs.edit().remove(USE_FILE + id).putString(PIN + id, selected.source).remove(MUTED + id).apply();
        return true;
    }
}
