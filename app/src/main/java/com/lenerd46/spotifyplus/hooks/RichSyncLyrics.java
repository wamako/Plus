package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.lenerd46.spotifyplus.hooks.TimedLyricsParser.*;
import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;
import static com.lenerd46.spotifyplus.hooks.RichSyncLyrics.Status.*;

/** Offline synthetic profile only. No transport, storage, display permission or provider registration. */
final class RichSyncLyrics {
    private static final String SOURCE = "Musixmatch";
    private static final Set<String> LANGUAGES = Set.of(Locale.getISOLanguages());
    private static final Pattern ROW = Pattern.compile("\\[(\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?)]([^\\[\\]\\r\\n]+)");

    private static final Pattern END_MARKER = Pattern.compile("\\[(\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?)]");

    enum Status {
        HIT, NOT_REQUESTED, MISS, MISSING_IDENTITY, MISMATCH, AMBIGUOUS, INVALID, UNSUPPORTED,
        DENIED, RESTRICTED, QUOTA, RATE_LIMITED, TRANSIENT, PROTOCOL
    }

    // The caller binds each content reply to its request, even when no ID is echoed.
    record Reply(long requestedTrackId, String json) {}
    record Result(Status base, Status translation, JsonObject lyrics) {}
    private static final class Failure extends RuntimeException {
        final Status status;
        Failure(Status status) { this.status = status; }
    }

    static Result convert(Recording current, String metadata, Reply sync, Reply subtitles, String target) {
        return convert(current, metadata, ignored -> sync, subtitles == null ? null : ignored -> subtitles, target);
    }

    /** In-memory responses only. No transport or authority to display or retain the result. */
    interface OfflineResponses {
        String metadata(String spotifyId);
        Reply richSync(long trackId);
        Reply subtitles(long trackId, String language);
    }

    record Request(Recording recording, boolean optedIn, boolean selected, String target) {}

    static void lookupOffline(LyricsSession session, Supplier<Request> state,
                              OfflineResponses responses, Consumer<Result> completed) {
        session.check();
        Request request = state.get();
        if (request == null || !request.optedIn || !request.selected) return;
        var current = request.recording;
        if (!ImportedLyrics.eligible(current) || !session.id.equals(current.id())) throw new CancellationException();
        Runnable check = () -> {
            session.check();
            var now = state.get();
            if (now == null || !now.optedIn || !now.selected || !ImportedLyrics.sameRecording(current, now.recording)
                    || !java.util.Objects.equals(request.target, now.target)) throw new CancellationException();
        };

        Result result;
        var track = current.track();
        if (!usable(track.title) || !usable(track.artist) || !usable(track.album)) {
            result = new Result(MISSING_IDENTITY, NOT_REQUESTED, null);
        } else {
            check.run();
            String metadata = responses.metadata(current.id());
            check.run();
            result = convert(current, metadata, id -> {
                check.run();
                var reply = responses.richSync(id);
                check.run();
                return reply;
            }, request.target == null ? null : id -> {
                check.run();
                var reply = responses.subtitles(id, request.target);
                check.run();
                return reply;
            }, request.target);
        }
        session.publish(() -> {
            check.run();
            completed.accept(result);
        });
    }

    private static Result convert(Recording current, String metadata, LongFunction<Reply> sync,
                                  LongFunction<Reply> subtitles, String target) {
        JsonObject base;
        Identity id;
        try {
            id = match(current, body(metadata));
            var rich = part(bound(sync.apply(id.trackId), id), "richsync", id);
            if (rich.has("richsync_length")) checkLength(rich, "richsync_length", current.duration());
            if (!rich.has("richsync_body")) throw new Failure(UNSUPPORTED);
            base = parseLines(json(string(rich, "richsync_body")), current.duration());
            if (rich.has("lyrics_copyright")) base.addProperty("Copyright", field(rich, "lyrics_copyright", 1024));
            require(base.toString().getBytes(StandardCharsets.UTF_8).length <= LIMIT);
        } catch (RuntimeException error) {
            return new Result(status(error), NOT_REQUESTED, null);
        }
        if (subtitles == null) return new Result(HIT, NOT_REQUESTED, base);
        if (target == null || !LANGUAGES.contains(target)) return new Result(HIT, UNSUPPORTED, base);
        try {
            var copy = base.deepCopy();
            translate(copy, bound(subtitles.apply(id.trackId), id), id, target, current.duration());
            require(copy.toString().getBytes(StandardCharsets.UTF_8).length <= LIMIT);
            return new Result(HIT, HIT, copy);
        } catch (RuntimeException error) {
            return new Result(HIT, status(error), base);
        }
    }

    private static Status status(RuntimeException error) {
        if (error instanceof CancellationException cancelled) throw cancelled;
        if (error instanceof Failure failure) return failure.status;
        if (error instanceof IllegalArgumentException
                || error instanceof JsonParseException) return INVALID;
        throw error;
    }

    private record Identity(long trackId, String spotifyId) {
        void check(JsonObject item) {
            if (item.has("track_id") && integer(item, "track_id") != trackId) throw new Failure(MISMATCH);
            if (item.has("track_spotify_id") && !spotifyId.equals(field(item, "track_spotify_id", 22)))
                throw new Failure(MISMATCH);
        }
    }

    private static JsonObject bound(Reply reply, Identity id) {
        require(reply != null);
        if (reply.requestedTrackId != id.trackId) throw new Failure(MISMATCH);
        var response = body(reply.json);
        id.check(response);
        return response;
    }

    private static JsonObject body(String input) {
        var message = obj(obj(json(input)).get("message"));
        long code = integer(obj(message.get("header")), "status_code");
        require(code >= 100 && code <= 599);
        if (code != 200) throw new Failure(switch ((int) code) {
            case 401, 403 -> DENIED;
            case 402 -> QUOTA;
            case 404 -> MISS;
            case 429 -> RATE_LIMITED;
            default -> code >= 500 ? TRANSIENT : PROTOCOL;
        });
        var body = obj(message.get("body"));
        unrestricted(body);
        return body;
    }

    private static JsonObject part(JsonObject body, String key, Identity id) {
        var item = obj(body.get(key));
        id.check(item);
        unrestricted(item);
        return item;
    }

    private static void unrestricted(JsonObject item) {
        if (item.has("region_restriction")) {
            var region = obj(item.get("region_restriction"));
            var allowed = arrayOf(region.get("allowed"));
            var blocked = arrayOf(region.get("blocked"));
            // No territory context in this offline profile.
            if (!allowed.isEmpty() || !blocked.isEmpty() || region.size() != 2) throw new Failure(RESTRICTED);
        }
        if (!item.has("restricted")) return;
        long restricted = integer(item, "restricted");
        if (restricted == 1) throw new Failure(RESTRICTED);
        require(restricted == 0);
    }

    private static Identity match(Recording current, JsonObject body) {
        if (!ImportedLyrics.eligible(current)) throw new Failure(MISSING_IDENTITY);
        if (body.has("track_list")) {
            var list = arrayOf(body.get("track_list"));
            for (var entry : list) obj(obj(entry).get("track"));
            throw new Failure(list.size() > 1 ? AMBIGUOUS : UNSUPPORTED);
        }
        var track = obj(body.get("track"));
        require(track.has("restricted"));
        unrestricted(track);
        long id = integer(track, "track_id");
        require(id > 0);
        var local = current.track();
        if (!track.has("track_spotify_id")) throw new Failure(MISSING_IDENTITY);
        if (!current.id().equals(field(track, "track_spotify_id", 22))) throw new Failure(MISMATCH);
        compare(track, "track_name", local.title);
        compare(track, "artist_name", local.artist);
        compare(track, "album_name", local.album);
        checkLength(track, "track_length", current.duration());
        var identity = new Identity(id, current.id());
        identity.check(body);
        return identity;
    }

    private static boolean usable(String local) {
        return local != null && !local.isBlank() && local.length() <= 300 && local.chars().noneMatch(Character::isISOControl);
    }

    private static void compare(JsonObject track, String key, String local) {
        if (!usable(local) || !track.has(key)) throw new Failure(MISSING_IDENTITY);
        if (!field(track, key, 300).strip().equalsIgnoreCase(local.strip())) throw new Failure(MISMATCH);
    }

    private static void checkLength(JsonObject item, String key, long duration) {
        long seconds = integer(item, key);
        require(seconds > 0 && seconds <= 86400);
        if (Math.abs(seconds * 1000 - duration) > 2000) throw new Failure(MISMATCH);
    }

    static JsonObject parseRichSync(String rawJson, long duration, String source) {
        require(duration > 0 && duration <= 86_400_000 && rawJson != null && !rawJson.isBlank() && rawJson.length() <= LIMIT);
        JsonObject out;
        try { out = parseLines(json(rawJson), duration); }
        catch (Failure failure) {
            if (failure.status == UNSUPPORTED) throw new UnsupportedOperationException();
            throw new IllegalArgumentException();
        }
        if (usable(source)) out.addProperty("Source", source);
        return out;
    }

    private static JsonObject parseLines(JsonElement value, long duration) {
        if (!value.isJsonArray()) throw new Failure(UNSUPPORTED);
        var parser = new TimedLyricsParser(duration);
        long previousEnd = 0;
        for (var entry : value.getAsJsonArray()) {
            var line = obj(entry);
            long startTicks = ticks(line, "ts"), endTicks = ticks(line, "te");
            long start = millis(startTicks), end = millis(endTicks);
            require(start < end && endTicks <= duration * 10);
            // No verified voice identifiers in this profile.
            if (startTicks < previousEnd) throw new Failure(UNSUPPORTED);
            previousEnd = endTicks;
            String text = field(line, "x", 4096);
            var fragments = line.has("l") ? arrayOf(line.get("l")) : new JsonArray();
            var lead = voice(fragments, text, startTicks, end);
            parser.add(start, lead, new JsonArray(), false);
        }
        return parser.finish(SOURCE);
    }

    private static JsonObject voice(JsonArray fragments, String text, long startTicks, long end) {
        long start = millis(startTicks);
        require(fragments.size() <= 1024);
        var tokens = new JsonArray();
        var joined = new StringBuilder();
        JsonObject pending = null;
        long previous = -1;
        for (var entry : fragments) {
            var fragment = obj(entry);
            long at = millis(startTicks + ticks(fragment, "o"));
            require(at > previous && at < end);
            previous = at;
            String chunk = string(fragment, "c");
            require(!chunk.isEmpty() && joined.length() + chunk.length() <= 4096);
            joined.append(chunk);
            if (pending != null) {
                pending.addProperty("EndTime", at / 1000d);
                if (chunk.isBlank()) pending.addProperty("Text", string(pending, "Text") + " ");
                pending = null;
            }
            if (!chunk.isBlank()) {
                pending = timing(at, end);
                pending.addProperty("Text", chunk);
                tokens.add(pending);
            }
        }
        if (!fragments.isEmpty()) require(joined.toString().equals(text));
        if (tokens.size() <= 1) {
            var lead = timing(start, end);
            lead.addProperty("Text", text);
            return lead;
        }
        var lead = lyricVocal(tokens);
        // The line can start before the first fragment or end after the last one.
        lead.addProperty("StartTime", start / 1000d);
        lead.addProperty("EndTime", end / 1000d);
        require(lineText(lead).equals(text.strip().replaceAll("\\s+", " ")));
        return lead;
    }

    private static void translate(JsonObject base, JsonObject body, Identity id, String target, long duration) {
        // Crowd translations have no verified timing contract. Only accept paired subtitles.
        if (!body.has("subtitle") || body.has("subtitle_translated")) throw new Failure(UNSUPPORTED);
        var original = part(body, "subtitle", id);
        if (!original.has("subtitle_translated")) throw new Failure(UNSUPPORTED);
        var translated = part(original, "subtitle_translated", id);
        for (var item : new JsonObject[]{original, translated}) {
            if (item.has("subtitle_length")) checkLength(item, "subtitle_length", duration);
        }
        if (!translated.has("selected_language"))
            throw new Failure(UNSUPPORTED);
        if (!target.equals(string(translated, "selected_language"))) throw new Failure(MISMATCH);
        if (translated.has("subtitle_language") && !target.equals(string(translated, "subtitle_language")))
            throw new Failure(MISMATCH);
        if (original.has("lyrics_copyright"))
            base.addProperty("SubtitleCopyright", field(original, "lyrics_copyright", 1024));
        if (translated.has("lyrics_copyright"))
            base.addProperty("TranslationCopyright", field(translated, "lyrics_copyright", 1024));
        var lines = base.getAsJsonArray("Content");
        String[] from = rows(original), to = rows(translated);
        if (from.length != to.length) throw new Failure(MISMATCH);
        int count = lines.size();
        if (from.length == count + 1) {
            var left = END_MARKER.matcher(from[count].strip());
            var right = END_MARKER.matcher(to[count].strip());
            if (!left.matches() || !right.matches()) throw new Failure(MISMATCH);
            long marker = clock(left.group(1));
            var last = vocal(lines.get(count - 1).getAsJsonObject());
            if (marker != clock(right.group(1)) || marker > duration
                    || marker < Math.round(decimal(last, "EndTime") * 1000)) throw new Failure(MISMATCH);
        } else if (from.length != count) throw new Failure(MISMATCH);
        for (int i = 0; i < count; i++) {
            var source = ROW.matcher(from[i]);
            var translation = ROW.matcher(to[i]);
            require(source.matches() && translation.matches());
            var group = lines.get(i).getAsJsonObject();
            var voice = vocal(group);
            long start = clock(source.group(1));
            if (start != clock(translation.group(1)) || start != Math.round(decimal(voice, "StartTime") * 1000)
                    || !source.group(2).strip().equals(lineText(voice))) throw new Failure(MISMATCH);
            String text = translation.group(2).strip();
            validate(text, 4096);
            voice.addProperty("TranslatedText", text);
            voice.addProperty("TranslationLanguage", target);
        }
    }

    private static String[] rows(JsonObject subtitle) {
        String text = string(subtitle, "subtitle_body");
        require(!text.isBlank());
        if (!text.startsWith("[")) throw new Failure(UNSUPPORTED);
        return text.replaceFirst("\\r?\\n\\z", "").split("\\r?\\n", -1);
    }

    private static String field(JsonObject item, String key, int max) {
        String value = string(item, key);
        validate(value, max);
        return value;
    }

    private static void validate(String value, int max) {
        require(value.length() <= max && !value.isBlank() && value.chars().noneMatch(Character::isISOControl)
                && StandardCharsets.UTF_8.newEncoder().canEncode(value));
    }

    // Keep 100-microsecond precision until the relative offset has been added.
    private static long millis(long ticks) { return (ticks + 5) / 10; }

    private static long ticks(JsonObject item, String key) {
        String value = numeric(item, key);
        require(value.matches("[0-9]{1,5}(?:\\.[0-9]{1,4})?"));
        return new java.math.BigDecimal(value).movePointRight(4).longValueExact();
    }

    private static long integer(JsonObject item, String key) {
        String value = numeric(item, key);
        require(value.matches("[0-9]{1,19}"));
        return Long.parseLong(value);
    }

    private static String numeric(JsonObject item, String key) {
        var value = item.get(key);
        require(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber());
        return value.getAsString();
    }

    private static JsonObject obj(JsonElement value) {
        require(value != null && value.isJsonObject());
        return value.getAsJsonObject();
    }

    private static JsonArray arrayOf(JsonElement value) {
        require(value != null && value.isJsonArray());
        return value.getAsJsonArray();
    }

    private static JsonElement json(String input) {
        require(input != null && input.length() <= LIMIT && input.getBytes(StandardCharsets.UTF_8).length <= LIMIT
                && StandardCharsets.UTF_8.newEncoder().canEncode(input));
        try (var reader = new JsonReader(new StringReader(input))) {
            reader.setStrictness(Strictness.STRICT);
            reader.setNestingLimit(32);
            var value = read(reader);
            require(reader.peek() == JsonToken.END_DOCUMENT);
            return value;
        } catch (IOException malformed) {
            throw new Failure(INVALID);
        }
    }

    // Reject duplicate fields before a tree parser can silently overwrite identity or timing.
    private static JsonElement read(JsonReader reader) throws IOException {
        require(reader.peek() != JsonToken.END_DOCUMENT);
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            var object = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                require(!object.has(key));
                object.add(key, read(reader));
            }
            reader.endObject();
            return object;
        }
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            var items = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) {
                require(items.size() < 4096);
                items.add(read(reader));
            }
            reader.endArray();
            return items;
        }
        return JsonParser.parseReader(reader);
    }
}
