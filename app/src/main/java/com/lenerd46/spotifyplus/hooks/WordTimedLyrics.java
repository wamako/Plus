package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

public final class WordTimedLyrics {
    private static final int MAX_BYTES = 256 * 1024;

    private static final Map<HttpUrl, CachedLyrics> CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(40, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<HttpUrl, CachedLyrics> entry) {
                    return size() > 40;
                }
            });
    private static final Map<String, Long> RETRY_AFTER = new java.util.concurrent.ConcurrentHashMap<>();
    private record CachedLyrics(String converted, String status, long expiresAt) {}
    record Lookup(String lyrics, String status) {}

    static final String ORIGINAL = "Original lyrics";
    static final String PREFERRED = "Preferred timing";
    static final String LRCLIB = "LRCLIB";
    static final String LYRICS_PLUS = "LyricsPlus";
    static final String LOCAL = "Local alignment";
    private static final long MAX_DURATION_MS = 86_400_000;

    private static final OkHttpClient CLIENT = new OkHttpClient();
    record OriginalRequest(String id, boolean disableAi) {}
    record OriginalLyrics(JsonObject lyrics, boolean retryable, boolean cached) {}
    private static final Map<OriginalRequest, String> ORIGINAL_CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(24, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<OriginalRequest, String> entry) {
                    return size() > 24;
                }
            });

    public static Object extensionLookup(android.content.Context context, JsonObject request) {
        var prefs = context.getSharedPreferences("SpotifyPlus", android.content.Context.MODE_PRIVATE);
        try {
            String title = string(request, "title");
            String artist = string(request, "artist");
            String album = string(request, "album");
            long duration = number(request, "durationMs");
            String id = string(request, "id");
            if (!id.matches("[A-Za-z0-9]{22}")) return null;
            OriginalLyrics original = loadOriginal(new OriginalRequest(id, flag(request, "disableAi")));
            String source = prefs.getString("lyrics_provider_" + id, prefs.getBoolean("lyrics_original_" + id, false)
                    || "default".equals(string(request, "source")) ? ORIGINAL : PREFERRED);
            SpotifyTrack track = new SpotifyTrack(title, artist, album, "", 0, "", 0, "", duration, false);
            Lookup result = LOCAL.equals(source) ? localTiming(context, id)
                    : select(track, duration, original.lyrics(), source, prefs, CLIENT);
            String status = result.status();
            if (original.cached() && result.lyrics() == null) {
                status = status.isEmpty() ? "Showing saved lyrics. Reload to try again." :
                        status + "\nShowing saved lyrics. Reload to try again.";
            }
            var response = new org.json.JSONObject().put("status", status).put("retryable", original.retryable());
            String lyrics = result.lyrics();
            if (lyrics == null && original.lyrics() != null) lyrics = original.lyrics().toString();
            if (lyrics != null) response.put("lyrics", new org.json.JSONObject(lyrics));
            return response;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static OriginalLyrics loadOriginal(OriginalRequest recording) {
        HttpUrl.Builder url = HttpUrl.get("https://spotifyplus-api.devon-shoutz.workers.dev/api/lyrics/")
                .newBuilder().addPathSegment(recording.id());
        if (recording.disableAi()) url.addQueryParameter("ai", "0");
        return loadOriginal(recording, url.build(), CLIENT);
    }

    static OriginalLyrics loadOriginal(OriginalRequest recording, HttpUrl url, OkHttpClient client) {
        try (Response response = client.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
                .newCall(new Request.Builder().url(url).build()).execute()) {
            if (response.code() == 404) {
                ORIGINAL_CACHE.remove(recording);
                return new OriginalLyrics(null, false, false);
            }
            if (response.isSuccessful()) {
                JsonObject lyrics = readJson(response);
                boolean usable = switch (string(lyrics, "Type")) {
                    case "Line", "Syllable" -> !array(lyrics.get("Content")).isEmpty();
                    case "Static" -> !array(lyrics.get("Lines")).isEmpty();
                    default -> false;
                };
                if (usable) {
                    ORIGINAL_CACHE.put(recording, lyrics.toString());
                    return new OriginalLyrics(lyrics, false, false);
                }
            }
        } catch (java.io.IOException | RuntimeException ignored) {
            // Keep the previous usable response if the next request fails.
        }
        String cached = ORIGINAL_CACHE.get(recording);
        return new OriginalLyrics(cached == null ? null : JsonParser.parseString(cached).getAsJsonObject(), true, cached != null);
    }

    static Lookup localTiming(android.content.Context context, String id) {
        JsonObject saved = LocalLyricsAlignment.saved(context, id);
        return saved == null ? new Lookup(null, "No local timing is saved for this track.") : new Lookup(saved.toString(), "");
    }

    static Lookup select(SpotifyTrack track, long duration, JsonObject original, String source,
                         android.content.SharedPreferences prefs, OkHttpClient client) {
        boolean lrc = prefs.getBoolean("lyrics_lrclib_enabled", false);
        boolean plus = prefs.getBoolean("lyrics_lyricsplus_enabled", false);
        if (LRCLIB.equals(source) || LYRICS_PLUS.equals(source)) {
            if (LRCLIB.equals(source) ? lrc : plus) return lookup(track, duration, original, source, client);
            return new Lookup(null, source + " is off. Enable it in Lyrics options.");
        }
        if (!PREFERRED.equals(source)) return new Lookup(null, "");
        boolean originalWordTiming = "Syllable".equals(string(original, "Type"));
        JsonObject fallback = originalWordTiming ? null : original;
        Lookup first = lrc ? lookup(track, duration, fallback, LRCLIB, client) : new Lookup(null, "");
        if (first.lyrics() != null && (!plus || !originalWordTiming && "Syllable".equals(
                string(JsonParser.parseString(first.lyrics()).getAsJsonObject(), "Type")))) {
            return preferOriginalTiming(first, original, originalWordTiming);
        }
        if (!plus) return first;
        Lookup second = lookup(track, duration, fallback, LYRICS_PLUS, client);
        if (second.lyrics() != null) {
            return preferOriginalTiming(second, original, originalWordTiming);
        }
        return first.lyrics() != null ? preferOriginalTiming(first, original, originalWordTiming) : new Lookup(null,
                first.status().isEmpty() ? second.status() : first.status() + "\n" + second.status());
    }

    private static Lookup preferOriginalTiming(Lookup secondary, JsonObject original, boolean preserve) {
        if (!preserve) return secondary;
        JsonObject enrichment = JsonParser.parseString(secondary.lyrics()).getAsJsonObject();
        return new Lookup(enrich(original.deepCopy(), enrichment).toString(), secondary.status());
    }

    static Lookup lookup(SpotifyTrack track, long duration, JsonObject original, String source, OkHttpClient client) {
        if (ORIGINAL.equals(source)) return new Lookup(null, "");
        if (duration <= 0 || duration > MAX_DURATION_MS || !validIdentity(track.title)
                || !validIdentity(track.artist) || !validIdentity(track.album)) {
            return new Lookup(null, source + " needs a title, artist, album and duration to match this recording.");
        }
        boolean lyricsPlus = LYRICS_PLUS.equals(source);
        String unavailable = source + " is temporarily unavailable. Try again.";
        try {
            HttpUrl url = HttpUrl.get(lyricsPlus ? "https://lyricsplus.binimum.org/v2/lyrics/get" : "https://lrclib.net/api/get").newBuilder()
                    .addQueryParameter(lyricsPlus ? "title" : "track_name", track.title)
                    .addQueryParameter(lyricsPlus ? "artist" : "artist_name", track.artist)
                    .addQueryParameter(lyricsPlus ? "album" : "album_name", track.album)
                    .addQueryParameter("duration", Double.toString(duration / 1000.0))
                    .build();
            long now = android.os.SystemClock.elapsedRealtime();
            CachedLyrics cached = CACHE.get(url);
            if (cached != null && cached.expiresAt() > now) {
                return withOriginal(cached, original);
            }
            if (now < RETRY_AFTER.getOrDefault(source, 0L)) return new Lookup(null, source + " is rate-limited. Try again later.");
            Request request = new Request.Builder().url(url).header("User-Agent", "Spotify Plus Lyrics").build();
            try (Response response = client.newBuilder().followRedirects(false).callTimeout(3500, TimeUnit.MILLISECONDS)
                    .build().newCall(request).execute()) {
                if (response.code() == 429 || response.code() == 503 && response.header("Retry-After") != null) {
                    long seconds = 60;
                    try { seconds = Long.parseLong(response.header("Retry-After", "60")); }
                    catch (NumberFormatException ignored) {}
                    RETRY_AFTER.merge(source, now + Math.max(1, Math.min(3600, seconds)) * 1000, Math::max);
                    return new Lookup(null, source + " is rate-limited. Try again later.");
                }
                if (response.code() == 404) {
                    var miss = new CachedLyrics(null, "No matching " + source + " lyrics for this recording.", now + 120000);
                    CACHE.put(url, miss);
                    return withOriginal(miss, original);
                }
                if (!response.isSuccessful() || response.body() == null) return new Lookup(null, unavailable);
                JsonObject record = readJson(response);
                if (record == null) return new Lookup(null, unavailable);
                String converted = lyricsPlus ? convertLyricsPlus(record, track, duration) : convertLrclib(record, track, duration);
                if (converted == null) return new Lookup(null, source + " returned no usable lyrics for this recording.");
                var hit = new CachedLyrics(converted, "", now + 600000);
                CACHE.put(url, hit);
                return withOriginal(hit, original);
            }
        } catch (Exception ignored) {
            return new Lookup(null, unavailable);
        }
    }

    private static Lookup withOriginal(CachedLyrics cached, JsonObject original) {
        if (cached.converted() == null) return new Lookup(null, cached.status());
        JsonObject result = JsonParser.parseString(cached.converted()).getAsJsonObject();
        if ("Line".equals(string(result, "Type")) && "Line".equals(string(original, "Type"))
                && LRCLIB.equals(string(result, "Source"))) {
            return new Lookup(null, "LRCLIB has line timing only. Showing original lyrics.");
        }
        return new Lookup(enrich(result, original).toString(), cached.status());
    }

    static boolean canSync(JsonObject lyrics) {
        return lyrics != null && "Line".equals(string(lyrics, "Type")) && !vocalLines(lyrics).isEmpty();
    }

    public static Object extensionOptions(String operation, org.json.JSONObject request,
                                          java.util.function.BooleanSupplier trackCurrent) {
        String uri = request.optString("uri"), title = request.optString("title"), artist = request.optString("artist");
        String id = uri.startsWith("spotify:track:") ? uri.substring("spotify:track:".length()) : "";
        var activity = com.lenerd.spotifyplus.module.SpotifyHook.currentActivity;
        if (activity == null || activity.isFinishing() || !id.matches("[A-Za-z0-9]{22}")) return false;
        activity.runOnUiThread(() -> {
            if (com.lenerd.spotifyplus.module.SpotifyHook.currentActivity != activity || activity.isFinishing()
                    || !trackCurrent.getAsBoolean()) return;
            Runnable changed = () -> {
                var payload = new org.json.JSONObject(java.util.Map.of("name", "lyrics.providerChanged", "payload", uri));
                com.lenerd.spotifyplus.module.scripting.SpotifyNativeBridge.sendJsonEvent("spotify.event", payload);
            };
            if (operation.equals("lyrics.chooseSource")) {
                BeautifulLyricsHook.chooseLyricsSource(activity, id, changed);
            } else if (operation.equals("lyrics.alignLocal")) {
                var source = request.optJSONObject("source");
                if (source != null && source.toString().length() <= MAX_BYTES) {
                    LocalLyricsAlignment.choose(activity, id, request.optLong("durationMs"),
                            object(JsonParser.parseString(source.toString())), trackCurrent, changed);
                }
            } else if (validIdentity(title) && validIdentity(artist)) {
                var track = new SpotifyTrack(title, artist, "", "", 0, uri, 0, "", 0, false);
                GeniusLyrics.show(activity, track, () -> com.lenerd.spotifyplus.module.SpotifyHook.currentActivity == activity
                        && trackCurrent.getAsBoolean());
            }
        });
        return true;
    }

    static JsonObject readJson(Response response) throws java.io.IOException {
        if (response.body() == null) return null;
        var source = response.body().source();
        if (source.request(MAX_BYTES + 1L)) return null;
        return object(JsonParser.parseString(source.readUtf8()));
    }

    static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    static JsonArray array(JsonElement value) {
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static String string(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static boolean validIdentity(String value) {
        return value != null && !value.isBlank() && value.length() <= 300;
    }

    static double decimal(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsDouble() : Double.NaN;
    }

    static long number(JsonObject object, String key) {
        double value = decimal(object, key);
        return value >= 0 && value <= MAX_DURATION_MS && value == Math.rint(value) ? (long) value : -1;
    }

    static JsonObject enrich(JsonObject result, JsonObject source) {
        if (source == null) return result;
        JsonObject sourceWithTiming = source.deepCopy();
        double targetOffset = decimal(result, "LyricOffset"), sourceOffset = decimal(source, "LyricOffset");
        double delta = (Double.isFinite(sourceOffset) ? sourceOffset : 0) - (Double.isFinite(targetOffset) ? targetOffset : 0);
        if (delta != 0) shiftTimes(sourceWithTiming, delta);
        List<JsonObject> targetLines = vocalLines(result);
        List<JsonObject> sourceLines = vocalLines(sourceWithTiming);
        Map<JsonObject, JsonObject> matches = new IdentityHashMap<>();
        Map<JsonObject, Integer> uses = new IdentityHashMap<>();
        for (JsonObject target : targetLines) {
            JsonObject match = null;
            int candidates = 0;
            for (JsonObject candidate : sourceLines) {
                if (!normalize(lineText(vocal(target))).equals(normalize(lineText(vocal(candidate))))
                        || !(Math.abs(decimal(vocal(target), "StartTime") - decimal(vocal(candidate), "StartTime")) <= 0.5)) continue;
                uses.merge(candidate, 1, Integer::sum);
                match = candidate;
                candidates++;
            }
            if (candidates == 1) matches.put(target, match);
        }
        matches.values().removeIf(line -> uses.get(line) != 1);
        if (matches.isEmpty() || matches.size() * 3 < Math.max(targetLines.size(), sourceLines.size())) return result;

        Map<String, Integer> copied = new java.util.TreeMap<>();
        Map<String, Long> firstCopy = new java.util.TreeMap<>();
        for (var entry : matches.entrySet()) {
            JsonObject group = entry.getKey(), match = entry.getValue();
            JsonObject lead = vocal(group);
            JsonObject sourceVocal = vocal(match);
            String sourceTranslationLanguage = firstNonBlank(sourceVocal, match, "TranslationLanguage");
            for (String field : List.of("Translation", "Pronunciation")) {
                JsonArray tokens = array(sourceVocal.get(field));
                if (array(lead.get(field)).isEmpty() && !tokens.isEmpty()
                        && (!"Translation".equals(field) || !sourceTranslationLanguage.isBlank())
                        && (!"Translation".equals(field) || firstNonBlank(lead, group, "TranslatedText").isBlank())
                        && tokens.asList().stream().allMatch(token -> validToken(object(token), decimal(result, "EndTime")))) {
                    lead.add(field, sourceVocal.get(field).deepCopy());
                    if ("Translation".equals(field)) lead.addProperty("TranslationLanguage", sourceTranslationLanguage);
                    noteCopy(copied, firstCopy, field, lead);
                }
            }
            if (!group.has("OppositeAligned") && flag(match, "OppositeAligned")) {
                group.add("OppositeAligned", match.get("OppositeAligned").deepCopy());
                noteCopy(copied, firstCopy, "OppositeAligned", lead);
            }
            String sourceRomanized = firstNonBlank(sourceVocal, match, "RomanizedText");
            if (firstNonBlank(lead, group, "RomanizedText").isBlank() && !sourceRomanized.isBlank()) {
                lead.addProperty("RomanizedText", sourceRomanized);
                noteCopy(copied, firstCopy, "RomanizedText", lead);
            }
            String sourceTranslated = firstNonBlank(sourceVocal, match, "TranslatedText");
            if (firstNonBlank(lead, group, "TranslatedText").isBlank() && !sourceTranslated.isBlank()
                    && !sourceTranslationLanguage.isBlank()) {
                lead.addProperty("TranslatedText", sourceTranslated);
                lead.addProperty("TranslationLanguage", sourceTranslationLanguage);
                noteCopy(copied, firstCopy, "TranslatedText", lead);
            }
            if (group.has("Lead") && array(group.get("Background")).isEmpty()) {
                JsonArray background = array(match.get("Background"));
                double duration = decimal(result, "EndTime");
                if (!background.isEmpty() && background.asList().stream().allMatch(item -> validVocal(object(item), duration))) {
                    group.add("Background", background.deepCopy());
                    noteCopy(copied, firstCopy, "Background", lead);
                }
            }
        }
        for (String field : List.of("SongWriters", "Language")) {
            if (!result.has(field) && source.has(field)) result.add(field, source.get(field).deepCopy());
        }
        if (!copied.isEmpty()) result.addProperty("EnrichmentSource", string(source, "Source").isEmpty() ? ORIGINAL : string(source, "Source"));
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            var counts = new java.util.HashMap<String, Integer>();
            for (var line : targetLines) counts.merge(normalize(lineText(vocal(line))), 1, Integer::sum);
            long repeated = matches.keySet().stream()
                    .filter(line -> counts.get(normalize(lineText(vocal(line)))) > 1).count();
            result.addProperty("PlusMergeQA", "Matched " + matches.size() + "/" + targetLines.size()
                    + " · repeated matches " + repeated + "\nCopied groups " + copied
                    + "\nFirst copy (ms) " + firstCopy);
        }
        return result;
    }

    private static String firstNonBlank(JsonObject primary, JsonObject fallback, String key) {
        String value = string(primary, key);
        return !value.isBlank() ? value : string(fallback, key);
    }

    private static void noteCopy(Map<String, Integer> counts, Map<String, Long> first, String field, JsonObject lead) {
        counts.merge(field, 1, Integer::sum);
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG)
            first.merge(field, Math.round(decimal(lead, "StartTime") * 1000), Math::min);
    }

    private static boolean validVocal(JsonObject vocal, double duration) {
        if (vocal == null) return false;
        double start = decimal(vocal, "StartTime"), end = decimal(vocal, "EndTime");
        var words = array(vocal.get("Syllables"));
        if (!(start >= 0 && end > start && end <= duration) || words.isEmpty()) return false;
        return words.asList().stream().allMatch(item -> validToken(object(item), end)
                && decimal(object(item), "StartTime") >= start);
    }

    private static boolean validToken(JsonObject token, double duration) {
        double from = decimal(token, "StartTime"), to = decimal(token, "EndTime");
        return !string(token, "Text").isBlank() && from >= 0 && to > from && to <= duration;
    }

    private static List<JsonObject> vocalLines(JsonObject lyrics) {
        List<JsonObject> lines = new ArrayList<>();
        for (var element : array(lyrics.get("Content"))) {
            JsonObject line = object(element);
            if (line != null && !lineText(vocal(line)).isBlank()) lines.add(line);
        }
        return lines;
    }

    private static JsonObject vocal(JsonObject group) {
        JsonObject lead = object(group.get("Lead"));
        return lead == null ? group : lead;
    }

    private static String lineText(JsonObject vocal) {
        if (!vocal.has("Syllables")) return string(vocal, "Text");
        StringBuilder text = new StringBuilder();
        for (var element : array(vocal.get("Syllables"))) {
            JsonObject word = object(element);
            text.append(string(word, "Text"));
            if (!flag(word, "IsPartOfWord")) text.append(' ');
        }
        return text.toString().strip();
    }

    private static boolean flag(JsonObject object, String key) {
        var value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    static JsonObject lineDisplay(JsonObject lyrics) {
        if (!"Syllable".equals(string(lyrics, "Type"))) return lyrics;
        JsonObject display = lyrics.deepCopy();
        display.addProperty("Type", "Line");
        JsonArray lines = new JsonArray();
        for (JsonObject group : vocalLines(lyrics)) {
            JsonObject lead = vocal(group);
            JsonObject line = lead.deepCopy();
            line.remove("Syllables");
            line.addProperty("Type", "Vocal");
            line.addProperty("Text", lineText(lead));
            line.addProperty("OppositeAligned", flag(group, "OppositeAligned"));
            String romanized = firstNonBlank(lead, group, "RomanizedText");
            if (!romanized.isBlank()) line.addProperty("RomanizedText", romanized);
            String translated = firstNonBlank(lead, group, "TranslatedText");
            String language = firstNonBlank(lead, group, "TranslationLanguage");
            if (!translated.isBlank() && !language.isBlank()) {
                line.addProperty("TranslatedText", translated);
                line.addProperty("TranslationLanguage", language);
            }
            lines.add(line);
        }
        display.add("Content", lines);
        return display;
    }

    static String normalize(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean matches(JsonObject record, String key, String expected) {
        return expected.strip().equalsIgnoreCase(string(record, key).strip());
    }

    private static String convertLrclib(JsonObject record, SpotifyTrack track, long duration) {
        if (!matches(record, "trackName", track.title) || !matches(record, "artistName", track.artist)
                || !matches(record, "albumName", track.album)
                || !(Math.abs(decimal(record, "duration") * 1000 - duration) <= 2000)) return null;
        String file = string(record, "lyricsfile");
        String wordTiming = file.isBlank() ? null : convert(file, duration);
        if (wordTiming != null) return wordTiming;
        JsonArray lines = new JsonArray();
        var timestamp = java.util.regex.Pattern.compile("^\\[(\\d{1,3}:\\d{2}(?:\\.\\d{1,3})?)\\](.+)$");
        long previous = -1;
        JsonObject current = null;
        for (String row : string(record, "syncedLyrics").split("\\R")) {
            var match = timestamp.matcher(row.strip());
            if (!match.matches() || match.group(2).isBlank()) continue;
            long start = clockMillis(match.group(1));
            if (start <= previous || start >= duration) return null;
            if (current != null) current.addProperty("EndTime", start / 1000.0);
            current = timing(start, duration);
            current.addProperty("Type", "Vocal");
            current.addProperty("Text", match.group(2).strip());
            lines.add(current);
            previous = start;
        }
        return lines.isEmpty() ? null : result("Line", LRCLIB, duration, lines).toString();
    }

    private static long clockMillis(String value) {
        if (!value.matches("\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?")) return -1;
        String[] parts = value.split(":");
        return Long.parseLong(parts[0]) * 60_000 + Math.round(Double.parseDouble(parts[1]) * 1000);
    }

    static String convertLyricsPlus(JsonObject record, SpotifyTrack track, long duration) {
        JsonObject metadata = object(record.get("metadata"));
        if (!"Word".equalsIgnoreCase(string(record, "type")) || metadata == null
                || !matches(metadata, "title", track.title) || !matches(metadata, "artist", track.artist)
                || !matches(metadata, "album", track.album)) return null;
        long matchedDuration = clockMillis(string(metadata, "totalDuration"));
        if (matchedDuration < 0 || Math.abs(matchedDuration - duration) > 2000) return null;

        JsonArray content = new JsonArray();
        String firstSinger = null;
        long previous = -1;
        for (JsonElement element : array(record.get("lyrics"))) {
            JsonObject row = object(element);
            if (row == null || string(row, "text").isBlank()) continue;
            long from = number(row, "time"), length = number(row, "duration");
            long end = from + length;
            if (from < 0 || from < previous || length <= 0 || end > duration + 2000) return null;
            previous = from;
            JsonArray leadWords = new JsonArray(), backgroundWords = new JsonArray();
            for (JsonElement item : array(row.get("syllabus"))) {
                JsonObject word = object(item);
                String text = string(word, "text");
                if (text.isBlank()) continue;
                long start = number(word, "time"), wordLength = number(word, "duration");
                if (start < 0 || wordLength <= 0 || start + wordLength > duration + 2000) return null;
                JsonArray destination = flag(word, "isBackground") ? backgroundWords : leadWords;
                if (!destination.isEmpty() && start / 1000.0 < decimal(destination.get(destination.size() - 1).getAsJsonObject(), "StartTime")) return null;
                JsonObject token = timing(start, start + wordLength);
                token.addProperty("Text", text);
                String romanized = string(word, "romanizedText");
                if (!romanized.isBlank()) token.addProperty("RomanizedText", romanized.strip());
                destination.add(token);
            }
            if (leadWords.isEmpty()) return null;
            JsonObject group = new JsonObject();
            group.addProperty("Type", "Vocal");
            JsonObject lead = lyricVocal(leadWords);
            group.add("Lead", lead);
            String romanized = string(object(row.get("transliteration")), "text");
            if (!romanized.isBlank()) lead.addProperty("RomanizedText", romanized.strip());
            JsonObject translation = object(row.get("translation"));
            String translated = string(translation, "text");
            String language = string(translation, "language");
            if (!translated.isBlank() && !language.isBlank()) {
                lead.addProperty("TranslatedText", translated.strip());
                lead.addProperty("TranslationLanguage", language);
            }
            if (!backgroundWords.isEmpty()) {
                JsonArray background = new JsonArray();
                background.add(lyricVocal(backgroundWords));
                group.add("Background", background);
            }
            String singer = string(object(row.get("element")), "singer");
            var agent = object(metadata.get("agents"));
            if (agent != null && "person".equals(string(object(agent.get(singer)), "type"))) {
                if (firstSinger == null) firstSinger = singer;
                group.addProperty("OppositeAligned", !firstSinger.equals(singer));
            }
            content.add(group);
        }
        if (content.isEmpty()) return null;
        JsonObject lyrics = result("Syllable", LYRICS_PLUS, Math.max(duration, matchedDuration), content);
        String upstream = string(metadata, "source");
        if (!upstream.isBlank() && upstream.length() <= 40) lyrics.addProperty("UpstreamSource", upstream);
        String language = string(metadata, "language");
        if (!language.isBlank()) lyrics.addProperty("Language", language);
        if (!array(metadata.get("songWriters")).isEmpty()) lyrics.add("SongWriters", metadata.get("songWriters"));
        return lyrics.toString();
    }

    private static JsonObject lyricVocal(JsonArray tokens) {
        double start = decimal(tokens.get(0).getAsJsonObject(), "StartTime"), end = start;
        for (int i = 0; i < tokens.size(); i++) {
            JsonObject token = tokens.get(i).getAsJsonObject();
            String text = string(token, "Text");
            boolean linked = i + 1 < tokens.size() && !Character.isWhitespace(text.charAt(text.length() - 1))
                    && !Character.isWhitespace(string(tokens.get(i + 1).getAsJsonObject(), "Text").charAt(0));
            token.addProperty("Text", text.strip());
            token.addProperty("IsPartOfWord", linked);
            end = Math.max(end, decimal(token, "EndTime"));
        }
        JsonObject vocal = new JsonObject();
        vocal.addProperty("StartTime", start);
        vocal.addProperty("EndTime", end);
        vocal.add("Syllables", tokens);
        return vocal;
    }

    static void applyDisplayOffset(JsonObject lyrics) {
        JsonElement offset = lyrics.remove("LyricOffset");
        if (offset == null || !offset.isJsonPrimitive() || !offset.getAsJsonPrimitive().isNumber()) return;
        double seconds = offset.getAsDouble();
        if (!Double.isFinite(seconds) || seconds == 0) return;
        shiftTimes(lyrics, seconds);
    }

    private static void shiftTimes(JsonObject value, double seconds) {
        for (String key : List.of("StartTime", "EndTime")) {
            double time = decimal(value, key);
            if (Double.isFinite(time)) value.addProperty(key, Math.max(0, time + seconds));
        }
        for (String key : List.of("Content", "Background", "Syllables", "Translation", "Pronunciation")) {
            for (JsonElement element : array(value.get(key))) {
                if (element.isJsonObject()) shiftTimes(element.getAsJsonObject(), seconds);
            }
        }
        JsonObject lead = object(value.get("Lead"));
        if (lead != null) shiftTimes(lead, seconds);
    }

    static String convert(String file, long duration) {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(MAX_BYTES);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(12);
        Object parsed = new Yaml(new SafeConstructor(options)).load(file);
        if (!(parsed instanceof Map<?, ?> root) || !(root.get("lines") instanceof List<?> lines)) return null;
        JsonArray content = new JsonArray();
        for (Object item : lines) {
            if (!(item instanceof Map<?, ?> line) || !(line.get("words") instanceof List<?> words)
                    || words.isEmpty()) return null;
            long start = time(line, "start_ms");
            long end = time(line, "end_ms");
            if (start < 0 || end <= start || end > duration + 2000) return null;
            JsonArray syllables = new JsonArray();
            for (int i = 0; i < words.size(); i++) {
                if (!(words.get(i) instanceof Map<?, ?> word) || !(word.get("text") instanceof String text)
                        || text.isBlank()) return null;
                long from = time(word, "start_ms");
                long next = i + 1 == words.size() ? end : words.get(i + 1) instanceof Map<?, ?> following
                        ? time(following, "start_ms") : -1;
                long to = word.containsKey("end_ms") ? time(word, "end_ms") : next;
                if (from < start || to <= from || to > end || from > next) return null;
                JsonObject syllable = timing(from, to);
                syllable.addProperty("Text", text.trim());
                syllable.addProperty("IsPartOfWord", false);
                syllables.add(syllable);
            }
            JsonObject vocal = timing(start, end);
            vocal.add("Syllables", syllables);
            JsonObject group = new JsonObject();
            group.addProperty("Type", "Vocal");
            group.add("Lead", vocal);
            content.add(group);
        }
        if (content.isEmpty()) return null;
        return result("Syllable", LRCLIB, duration, content).toString();
    }

    static JsonObject result(String type, String source, long duration, JsonArray content) {
        JsonObject result = new JsonObject();
        result.addProperty("Type", type);
        result.addProperty("Source", source);
        result.addProperty("StartTime", 0);
        result.addProperty("EndTime", duration / 1000.0);
        result.add("Content", content);
        return result;
    }

    private static long time(Map<?, ?> value, String key) {
        return value.get(key) instanceof Number number ? number.longValue() : -1;
    }

    private static JsonObject timing(long start, long end) {
        JsonObject result = new JsonObject();
        result.addProperty("StartTime", start / 1000.0);
        result.addProperty("EndTime", end / 1000.0);
        return result;
    }
}
