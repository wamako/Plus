package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.beautifullyrics.translation.LyricsTranslationService;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.TreeMap;
import java.util.Locale;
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

    record Lookup(String lyrics, String status, Owner owner) {
        // Unavailable secondaries fall back to the original, never to the requested owner's delta.
        Lookup(String lyrics, String status) { this(lyrics, status, Owner.ORIGINAL); }
    }

    static final String ORIGINAL = "Original lyrics";
    static final String PREFERRED = "Preferred timing";
    static final String LRCLIB = "LRCLIB";
    static final String LYRICS_PLUS = "LyricsPlus";
    static final String IMPORTED = "Imported lyrics";
    static final String LOCAL = "Local alignment";
    static final String EXTERNAL = ExternalLyricsProvider.SOURCE_NAME;
    private static final long MAX_DURATION_MS = 86_400_000;

    private static final OkHttpClient CLIENT = new OkHttpClient();
    record OriginalRequest(String id, boolean disableAi) {}
    record OriginalLyrics(JsonObject lyrics, boolean retryable, boolean cached) {}
    private static volatile Outcome lastOriginal;
    private static final Map<OriginalRequest, String> ORIGINAL_CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(24, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<OriginalRequest, String> entry) {
                    return size() > 24;
                }
            });

    record Resolved(String lyrics, String status, boolean retryable, long duration, Owner owner) {}
    record Selection(String id, String source, boolean disableAi, boolean lrclib, boolean lyricsPlus,
                     boolean external, String externalEndpoint) {
        Selection(String id, String source, boolean disableAi, boolean lrclib, boolean lyricsPlus) {
            this(id, source, disableAi, lrclib, lyricsPlus, false, "");
        }
    }
    private record Handoff(Selection selection, Resolved result, long expires) {}
    private static Handoff handoff;
    record Recording(String id, SpotifyTrack track, long duration) {}
    private static volatile Recording recording;
    private static volatile long revision;

    static long revision() { return revision; }
    static Recording recording(String id) {
        Recording current = recording;
        return current != null && current.id.equals(id) ? current : null;
    }

    static List<LyricsVersions.Version> versions(android.content.SharedPreferences prefs, String id, String local) {
        synchronized (LyricsSession.class) {
            Recording current = recording(id);
            String original = ORIGINAL_CACHE.get(new OriginalRequest(id, disableAi));
            return LyricsVersions.rank(id, original, local, current == null ? 0 : current.duration,
                    prefs.getBoolean("lyrics_lrclib_enabled", false) ? SECONDARY.cached(current, LRCLIB) : null,
                    prefs.getBoolean("lyrics_lyricsplus_enabled", false) ? SECONDARY.cached(current, LYRICS_PLUS) : null);
        }
    }
    private static String legacyOriginalId;
    private static boolean disableAi;

    // Only invoked by an explicit check in the comparison sheet. No search or alternate ID lookup.
    static String checkEnabled(android.content.SharedPreferences prefs, Recording current,
                               LyricsSession session, SecondaryLookup lookup, OkHttpClient client) {
        return checkEnabled(prefs, current, session, lookup, client, ignored -> {});
    }

    static String checkEnabled(android.content.SharedPreferences prefs, Recording current,
                               LyricsSession session, SecondaryLookup lookup, OkHttpClient client,
                               java.util.function.Consumer<ExternalLyricsProvider.LookupResult> receive) {
        List<String> messages = new ArrayList<>();
        for (String source : List.of(LRCLIB, LYRICS_PLUS, EXTERNAL)) {
            session.check();
            if (current == null || !session.id.equals(current.id) || LyricsVersions.instrumental(prefs, session.id)) {
                throw new java.util.concurrent.CancellationException();
            }
            if (EXTERNAL.equals(source)) {
                if (!prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false)) continue;
                var ext = ExternalLyricsProvider.SHARED.compareVersions(prefs, current.track, current.duration,
                        prefs.getString("lyrics_translation_language", ""), session);
                session.check();
                receive.accept(ext);
                if (ext.status() != ExternalLyricsProvider.Status.HIT) {
                    messages.add(ext.status().userMessage(ExternalLyricsProvider.resolveDisplayName(prefs, null)));
                }
                continue;
            }
            if (!prefs.getBoolean(LRCLIB.equals(source) ? "lyrics_lrclib_enabled" : "lyrics_lyricsplus_enabled", false)) continue;
            var attempt = lookup.fetch(current.track, current.duration, source, client, session);
            session.check();
            if (attempt.outcome() != Outcome.HIT) messages.add(attempt.outcome().status(source));
        }
        return String.join("\n", messages);
    }

    static String checkEnabled(android.content.SharedPreferences prefs, Recording current, LyricsSession session) {
        return checkEnabled(prefs, current, session, SECONDARY, CLIENT);
    }

    static String checkEnabled(android.content.SharedPreferences prefs, Recording current, LyricsSession session,
                               java.util.function.Consumer<ExternalLyricsProvider.LookupResult> receive) {
        return checkEnabled(prefs, current, session, SECONDARY, CLIENT, receive);
    }

    static String selectedSource(android.content.SharedPreferences prefs, String id) {
        synchronized (LyricsSession.class) {
            if (LyricsVersions.instrumental(prefs, id)) return LyricsVersions.INSTRUMENTAL;
            if (LyricsVersions.usingImport(prefs, id)) return IMPORTED;
            String pin = LyricsVersions.pinned(prefs, id);
            if (!pin.isEmpty()) return pin;
            String source = prefs.getString("lyrics_provider_" + id, prefs.getBoolean("lyrics_original_" + id, false)
                    || id.equals(legacyOriginalId) ? ORIGINAL : PREFERRED);
            if (EXTERNAL.equals(source) && !ExternalLyricsProvider.scope(prefs)
                    .equals(prefs.getString("lyrics_external_choice_" + id, ""))) return PREFERRED;
            return source;
        }
    }

    private static Selection selection(android.content.SharedPreferences prefs, String id) {
        return new Selection(id, selectedSource(prefs, id), disableAi,
                prefs.getBoolean("lyrics_lrclib_enabled", false), prefs.getBoolean("lyrics_lyricsplus_enabled", false),
                prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false),
                prefs.getString(ExternalLyricsProvider.PREF_ENDPOINT, ""));
    }

    // An already validated version for this exact Spotify ID can cross views even when
    // one view has not yet received the duration. Never share mutable display objects.
    static Resolved shared(Selection selection, long now) {
        synchronized (LyricsSession.class) {
            return handoff != null && handoff.selection.equals(selection) && now < handoff.expires
                    ? handoff.result : null;
        }
    }

    static void remember(LyricsSession session, Selection choice, Resolved result, long now) {
        if (result.owner == Owner.EXTERNAL || result.lyrics == null || result.retryable || !result.status.isEmpty() || LOCAL.equals(choice.source)
                || IMPORTED.equals(choice.source)) return;
        session.publish(() -> handoff = new Handoff(choice, result, now + 120_000));
    }

    static Resolved resolve(android.content.Context context, SpotifyTrack track, long duration, LyricsSession session) {
        return resolve(context, track, duration, session, null);
    }

    private static Resolved resolve(android.content.Context context, SpotifyTrack track, long duration,
                                    LyricsSession session, String translationTarget) {
        String id = session.id;
        var prefs = context.getSharedPreferences("SpotifyPlus", android.content.Context.MODE_PRIVATE);
        Selection choice;
        synchronized (LyricsSession.class) {
            session.check();
            choice = selection(prefs, id);
            if (LyricsVersions.INSTRUMENTAL.equals(choice.source)) {
                return new Resolved(null, LyricsVersions.INSTRUMENTAL_MESSAGE, false, duration, null);
            }
            Resolved previous = shared(choice, android.os.SystemClock.elapsedRealtime());
            if (previous != null && (duration <= 0 || previous.duration > 0
                    && Math.abs(previous.duration - duration) <= 2_000)) return previous;
        }
        if (duration <= 0) {
            duration = com.lenerd.spotifyplus.module.scripting.SpotifyServices.lookupCurrentTrackDuration("spotify:track:" + id);
        }
        Recording snapshot = new Recording(id, track, duration);
        session.publish(() -> recording = snapshot);
        if (IMPORTED.equals(choice.source)) {
            if (translationTarget == null) {
                translationTarget = LyricsTranslationService.normalizeTargetLanguage(
                        prefs.getString("lyrics_translation_language", LyricsTranslationService.DEFAULT_TARGET_LANGUAGE));
                if (translationTarget.isEmpty()) translationTarget = LyricsTranslationService.DEFAULT_TARGET_LANGUAGE;
            }
            var copy = ImportedLyrics.resolve(ImportedLyrics.files(context), snapshot, translationTarget);
            session.check();
            if (!choice.equals(selection(prefs, id))) throw new java.util.concurrent.CancellationException();
            return copy;
        }
        OriginalLyrics original = loadOriginal(new OriginalRequest(id, choice.disableAi), session);
        session.check();
        Lookup lookup = LOCAL.equals(choice.source) ? localTiming(context, id)
                : select(track, duration, original.lyrics(), choice.source, prefs,
                        CLIENT, session, translationTarget);
        session.check();
        String status = lookup.status();
        if (original.cached() && lookup.lyrics() == null) {
            status = (status.isEmpty() ? "" : status + "\n") + "Showing saved lyrics. Reload to try again.";
        }
        String lyrics = lookup.lyrics();
        if (lyrics == null && original.lyrics() != null) lyrics = original.lyrics().toString();
        Resolved result = new Resolved(lyrics, status, original.retryable(), duration, lyrics == null ? null : lookup.owner);
        synchronized (LyricsSession.class) {
            session.check();
            if (!choice.equals(selection(prefs, id))) throw new java.util.concurrent.CancellationException();
            if (result.owner == Owner.EXTERNAL && result.lyrics != null) {
                var data = JsonParser.parseString(result.lyrics).getAsJsonObject();
                LyricsOffsetStore.bindExternal(id, string(data, "ExternalScope"), string(data, "ExternalVersionId"));
            }
            remember(session, choice, result, android.os.SystemClock.elapsedRealtime());
        }
        return result;
    }

    public static void trackLeft(String uri) {
        if (!uri.startsWith("spotify:track:")) return;
        String id = uri.substring("spotify:track:".length());
        synchronized (LyricsSession.class) {
            revision++;
            if (recording(id) != null) recording = null;
            if (handoff != null && handoff.selection.id.equals(id)) handoff = null;
            LyricsSession.cancelExtension(id);
        }
    }

    public static boolean cancelExtensionLookup(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_-]{1,80}")) return false;
        LyricsSession.cancel("api:" + key);
        return true;
    }

    public static Object extensionLookup(android.content.Context context, JsonObject request) {
        String id = string(request, "id");
        String key = string(request, "requestId");
        if (!id.matches("[A-Za-z0-9]{22}") || !key.matches("[a-zA-Z0-9_-]{1,80}")) return null;
        try (var session = LyricsSession.open("api:" + key, id)) {
            var prefs = context.getSharedPreferences("SpotifyPlus", android.content.Context.MODE_PRIVATE);
            boolean changed;
            synchronized (LyricsSession.class) {
                session.check();
                var previous = selection(prefs, id);
                legacyOriginalId = "default".equals(string(request, "source")) ? id : null;
                disableAi = flag(request, "disableAi");
                changed = !previous.equals(selection(prefs, id)) || flag(request, "retry");
                if (changed) handoff = null;
            }
            long duration = number(request, "durationMs");
            var track = new SpotifyTrack(string(request, "title"), string(request, "artist"), string(request, "album"),
                    "spotify:track:" + id, 0, "", 0, "", duration, false);
            var result = resolve(context, track, duration, session,
                    request.has("translationTarget") ? string(request, "translationTarget") : null);
            var response = new org.json.JSONObject().put("status", result.status).put("retryable", result.retryable)
                    .put("timingOwner", result.owner == null ? "" : result.owner.key)
                    .put("offsetMs", LyricsOffsetStore.effectiveMs(prefs, track.uri, result.owner));
            if (result.lyrics != null) response.put("lyrics", new org.json.JSONObject(result.lyrics));
            session.check();
            if (changed) BeautifulLyricsHook.refreshLyrics(track.uri);
            return response;
        } catch (Exception ignored) {
            return null;
        }
    }

    static void providerChanged(String uri) {
        synchronized (LyricsSession.class) {
            revision++;
            handoff = null;
            LyricsSession.invalidate(uri == null ? null : uri.substring(uri.lastIndexOf(':') + 1));
        }
        BeautifulLyricsHook.refreshLyrics(uri);
        sendChange("lyrics.providerChanged", uri == null ? "*" : uri);
    }

    static Map<String, Integer> liveOffsets(android.content.SharedPreferences prefs, String uri) {
        // The other view may still be loading or showing a different fallback.
        Map<String, Integer> offsets = new java.util.HashMap<>();
        for (Owner owner : Owner.values()) offsets.put(owner.key, LyricsOffsetStore.effectiveMs(prefs, uri, owner));
        return offsets;
    }

    static void offsetChanged(android.content.SharedPreferences prefs, String uri) {
        sendChange("lyrics.offsetChanged", Map.of("uri", uri, "offsetMs", LyricsOffsetStore.getOffsetMs(prefs, uri),
                "byOwner", liveOffsets(prefs, uri)));
    }

    private static void sendChange(String name, Object value) {
        if (!com.lenerd46.spotifyplus.api2.Api2Runtime.isEnabled()) return;
        var payload = new org.json.JSONObject(java.util.Map.of("name", name, "payload", value));
        com.lenerd.spotifyplus.module.scripting.SpotifyNativeBridge.sendJsonEvent("spotify.event", payload);
    }

    private static OriginalLyrics loadOriginal(OriginalRequest recording, LyricsSession session) {
        HttpUrl.Builder url = HttpUrl.get("https://spotifyplus-api.devon-shoutz.workers.dev/api/lyrics/")
                .newBuilder().addPathSegment(recording.id());
        if (recording.disableAi()) url.addQueryParameter("ai", "0");
        return loadOriginal(recording, url.build(), CLIENT, session);
    }

    static OriginalLyrics loadOriginal(OriginalRequest recording, HttpUrl url, OkHttpClient client) {
        return loadOriginal(recording, url, client, new LyricsSession());
    }

    private static OriginalLyrics loadOriginal(OriginalRequest recording, HttpUrl url, OkHttpClient client, LyricsSession session) {
        var call = client.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
                .newCall(new Request.Builder().url(url).build());
        Outcome failure;
        try (Response response = session.execute(call)) {
            if (response.code() == 404) {
                session.publish(() -> {
                    ORIGINAL_CACHE.remove(recording);
                    lastOriginal = Outcome.MISS;
                });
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
                    String raw = lyrics.toString();
                    session.publish(() -> {
                        ORIGINAL_CACHE.put(recording, raw);
                        lastOriginal = Outcome.HIT;
                    });
                    return new OriginalLyrics(lyrics, false, false);
                }
                failure = switch (string(lyrics, "Type")) {
                    case "", "Line", "Syllable", "Static" -> Outcome.INVALID;
                    default -> Outcome.UNSUPPORTED;
                };
            } else failure = httpOutcome(response);
        } catch (java.io.IOException unavailable) {
            failure = Outcome.TRANSIENT;
        } catch (RuntimeException malformed) {
            failure = Outcome.INVALID;
        }
        Outcome completed = failure;
        session.publish(() -> lastOriginal = completed);
        String cached = ORIGINAL_CACHE.get(recording);
        return new OriginalLyrics(cached == null ? null : JsonParser.parseString(cached).getAsJsonObject(), true, cached != null);
    }

    static Lookup localTiming(android.content.Context context, String id) {
        JsonObject saved = LocalLyricsAlignment.saved(context, id);
        return saved == null ? new Lookup(null, "No local timing is saved for this track.") : new Lookup(saved.toString(), "", Owner.LOCAL);
    }

    static Lookup select(SpotifyTrack track, long duration, JsonObject original, String source,
                         android.content.SharedPreferences prefs, OkHttpClient client) {
        return select(track, duration, original, source, prefs, client, new LyricsSession(), null);
    }

    private static Lookup select(SpotifyTrack track, long duration, JsonObject original, String source,
                                 android.content.SharedPreferences prefs,
                                 OkHttpClient client, LyricsSession session, String translationTarget) {
        boolean lrc = prefs.getBoolean("lyrics_lrclib_enabled", false);
        boolean plus = prefs.getBoolean("lyrics_lyricsplus_enabled", false);
        boolean ext = prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false);
        if (EXTERNAL.equals(source)) {
            if (!ext) return new Lookup(null, EXTERNAL + " is off. Enable it in Lyrics options.");
            boolean pinned = EXTERNAL.equals(LyricsVersions.pinned(prefs, session.id));
            return lookupExternal(track, duration, original, prefs, session, pinned, translationTarget);
        }
        if (LRCLIB.equals(source) || LYRICS_PLUS.equals(source)) {
            if (LRCLIB.equals(source) ? lrc : plus) {
                boolean pinned = source.equals(LyricsVersions.pinned(prefs, session.id));
                return withOriginal(SECONDARY.fetch(track, duration, source, client, session), source, original, pinned);
            }
            return new Lookup(null, source + " is off. Enable it in Lyrics options.");
        }
        if (!PREFERRED.equals(source)) return new Lookup(null, "");
        boolean originalWordTiming = "Syllable".equals(string(original, "Type"));
        JsonObject fallback = originalWordTiming ? null : original;
        Lookup first = lrc ? lookup(track, duration, fallback, LRCLIB, client, session) : new Lookup(null, "");
        if (first.lyrics() != null && (!plus || !originalWordTiming && "Syllable".equals(
                string(JsonParser.parseString(first.lyrics()).getAsJsonObject(), "Type")))) {
            return preferOriginalTiming(first, original, originalWordTiming);
        }
        if (plus) {
            Lookup second = lookup(track, duration, fallback, LYRICS_PLUS, client, session);
            if (second.lyrics() != null) {
                return preferOriginalTiming(second, original, originalWordTiming);
            }
            if (first.lyrics() != null) return preferOriginalTiming(first, original, originalWordTiming);
            first = new Lookup(null, first.status().isEmpty() ? second.status() : first.status() + "\n" + second.status());
        }
        if (ext && original == null && first.lyrics() == null) {
            Lookup third = lookupExternal(track, duration, fallback, prefs, session, false, translationTarget);
            if (third.lyrics() != null) return third;
            String combined = first.status().isEmpty() ? third.status() : first.status() + "\n" + third.status();
            return new Lookup(null, combined);
        }
        return first.lyrics() != null ? preferOriginalTiming(first, original, originalWordTiming) : first;
    }

    static String externalLanguage(android.content.SharedPreferences prefs, String requested) {
        // An explicitly empty extension target must not inherit a different view's language.
        return LyricsTranslationService.normalizeTargetLanguage(requested == null
                ? prefs.getString("lyrics_translation_language", "") : requested);
    }

    private static Lookup lookupExternal(SpotifyTrack track, long duration, JsonObject original,
                                         android.content.SharedPreferences prefs,
                                         LyricsSession session, boolean pinned, String translationTarget) {
        String lang = externalLanguage(prefs, translationTarget);
        var res = ExternalLyricsProvider.SHARED.lookup(prefs, track, duration, lang, session);
        String label = ExternalLyricsProvider.resolveDisplayName(prefs, res.providerName());
        if (res.status() == ExternalLyricsProvider.Status.HIT && res.lyrics() != null) {
            return new Lookup(res.lyrics().toString(), "", Owner.EXTERNAL);
        }
        String msg = res.status().userMessage(label);
        if (original != null && !pinned) {
            return new Lookup(original.toString(), msg, Owner.ORIGINAL);
        }
        return new Lookup(null, msg);
    }

    static Lookup preferOriginalTiming(Lookup secondary, JsonObject original, boolean preserve) {
        if (!preserve) return secondary;
        JsonObject enrichment = JsonParser.parseString(secondary.lyrics()).getAsJsonObject();
        return new Lookup(enrich(original.deepCopy(), enrichment).toString(), secondary.status());
    }

    private static Outcome httpOutcome(Response response) {
        int code = response.code();
        if (code == 404) return Outcome.MISS;
        if (code == 429 || code == 503 && response.header("Retry-After") != null) return Outcome.RATE_LIMITED;
        if (code == 401 || code == 403) return Outcome.DENIED;
        if (code == 408 || code >= 500) return Outcome.TRANSIENT;
        return Outcome.PROTOCOL;
    }

    enum Outcome {
        HIT, MISS, MISSING_IDENTITY, MISMATCH, AMBIGUOUS, INVALID, UNSUPPORTED, RATE_LIMITED, TRANSIENT, DENIED, PROTOCOL;

        String status(String source) {
            return switch (this) {
                case HIT -> "";
                case MISS -> "No matching " + source + " lyrics for this recording.";
                case MISSING_IDENTITY -> source + " needs a title, artist, album and duration to match this recording.";
                case MISMATCH -> source + " returned a different recording.";
                case AMBIGUOUS -> source + " returned multiple plausible recordings. No version selected.";
                case INVALID -> source + " returned invalid lyric data.";
                case UNSUPPORTED -> source + " returned an unsupported lyrics format.";
                case RATE_LIMITED -> source + " is rate-limited. Try again later.";
                case TRANSIENT -> source + " is temporarily unavailable. Try again.";
                case DENIED -> source + " denied access.";
                case PROTOCOL -> source + " returned an unexpected response.";
                default -> throw new AssertionError(this);
            };
        }
    }

    static String providerHealth(android.content.SharedPreferences prefs, Recording current) {
        synchronized (LyricsSession.class) {
            return SECONDARY.health(prefs, current, lastOriginal);
        }
    }

    record Attempt(Outcome outcome, String converted, long matchedMs) {
        Attempt(Outcome outcome) { this(outcome, null, 0); }
    }

    private record CachedLyrics(Attempt attempt, long expiresAt) {}

    static final class SecondaryLookup {
        private final java.util.function.LongSupplier clock;
        private final Map<HttpUrl, CachedLyrics> cache = java.util.Collections.synchronizedMap(
                new java.util.LinkedHashMap<>(40, 0.75f, true) {
                    @Override protected boolean removeEldestEntry(Map.Entry<HttpUrl, CachedLyrics> entry) {
                        return size() > 40;
                    }
                });
        private final Map<String, Long> retryAfter = new java.util.concurrent.ConcurrentHashMap<>();

        // Last completed network result only. Never retain metadata, URLs or exception strings here.
        private final Map<String, Outcome> lastNetwork = new java.util.concurrent.ConcurrentHashMap<>();

        private static String summary(Outcome outcome) {
            if (outcome == null) return "No request yet";
            return switch (outcome) {
                case HIT -> "Lyrics received";
                case MISS -> "No match";
                case MISMATCH -> "Different recording";
                case AMBIGUOUS -> "Ambiguous recording";
                case INVALID -> "Invalid data";
                case UNSUPPORTED -> "Unsupported format";
                case RATE_LIMITED -> "Rate limited";
                case TRANSIENT -> "Temporary failure";
                case DENIED -> "Access denied";
                case PROTOCOL -> "Unexpected response";
                case MISSING_IDENTITY -> "Missing recording details";
                default -> throw new AssertionError(outcome);
            };
        }

        String health(android.content.SharedPreferences prefs, Recording current, Outcome original) {
            StringBuilder result = new StringBuilder("Provider health snapshot · last network result for any track this session");
            result.append("\n").append(ORIGINAL).append(" · ").append(summary(original));
            if (current != null && ORIGINAL_CACHE.containsKey(new OriginalRequest(current.id, disableAi))) {
                result.append(" · This track cached");
            }
            for (String source : List.of(LRCLIB, LYRICS_PLUS)) {
                result.append("\n").append(source).append(" · ");
                if (!prefs.getBoolean(LRCLIB.equals(source) ? "lyrics_lrclib_enabled" : "lyrics_lyricsplus_enabled", false)) {
                    result.append("Off");
                    continue;
                }
                result.append(summary(lastNetwork.get(source)));
                long remaining = retryAfter.getOrDefault(source, 0L) - clock.getAsLong();
                if (remaining > 0) result.append(" · Retry in ").append((remaining + 999) / 1000).append(" s");
                if (current == null || !canMatch(current.track, current.duration)) {
                    result.append(" · Missing track details");
                    continue;
                }
                var saved = cached(current, source);
                if (saved != null) result.append(saved.outcome() == Outcome.HIT
                        ? " · This track cached" : " · Cached miss for this track");
            }
            result.append("\n").append(ExternalLyricsProvider.resolveDisplayName(prefs, null)).append(" · ");
            if (!prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false)) {
                result.append("Off");
            } else {
                String ep = prefs.getString(ExternalLyricsProvider.PREF_ENDPOINT, "");
                var extStatus = ExternalLyricsProvider.SHARED.lastStatus(ep);
                result.append(extStatus == null ? "No request yet" : extStatus.name().replace('_', ' ').toLowerCase(java.util.Locale.ROOT));
                long rem = ExternalLyricsProvider.SHARED.breakerRemainingMs(ep);
                if (rem > 0) result.append(" · Paused ").append((rem + 999) / 1000).append(" s");
            }
            return result.toString();
        }

        private static boolean canMatch(SpotifyTrack track, long duration) {
            return track != null && duration > 0 && duration <= MAX_DURATION_MS && recordingField(track.title)
                    && recordingField(track.artist) && recordingField(track.album);
        }

        SecondaryLookup(java.util.function.LongSupplier clock) {
            this.clock = clock;
        }

        Attempt cached(Recording current, String source) {
            if (current == null || !canMatch(current.track, current.duration)) return null;
            var cached = cache.get(url(current.track, current.duration, LYRICS_PLUS.equals(source)));
            return cached != null && cached.expiresAt() > clock.getAsLong() ? cached.attempt() : null;
        }

        private static HttpUrl url(SpotifyTrack track, long duration, boolean plus) {
            return HttpUrl.get(plus ? "https://lyricsplus.binimum.org/v2/lyrics/get" : "https://lrclib.net/api/get").newBuilder()
                    .addQueryParameter(plus ? "title" : "track_name", track.title)
                    .addQueryParameter(plus ? "artist" : "artist_name", track.artist)
                    .addQueryParameter(plus ? "album" : "album_name", track.album)
                    .addQueryParameter("duration", Double.toString(duration / 1000.0))
                    .build();
        }

        Attempt fetch(SpotifyTrack track, long duration, String source, OkHttpClient client) {
            return fetch(track, duration, source, client, new LyricsSession());
        }

        Attempt fetch(SpotifyTrack track, long duration, String source, OkHttpClient client, LyricsSession session) {
            session.check();
            boolean plus = LYRICS_PLUS.equals(source);
            if (!plus && !LRCLIB.equals(source)) return new Attempt(Outcome.UNSUPPORTED);
            if (!canMatch(track, duration)) {
                return new Attempt(Outcome.MISSING_IDENTITY);
            }
            HttpUrl url = url(track, duration, plus);
            long now = clock.getAsLong();
            CachedLyrics cached = cache.get(url);
            if (cached != null && cached.expiresAt() > now) return cached.attempt();
            if (now < retryAfter.getOrDefault(source, 0L)) return new Attempt(Outcome.RATE_LIMITED);

            Request request = new Request.Builder().url(url).header("User-Agent", "Spotify Plus Lyrics").build();
            var call = client.newBuilder().followRedirects(false).callTimeout(3500, TimeUnit.MILLISECONDS)
                    .build().newCall(request);
            try (Response response = session.execute(call)) {
                session.check();
                Outcome outcome = response.code() == 200 ? null : httpOutcome(response);
                if (outcome == Outcome.RATE_LIMITED) {
                    long seconds = 60;
                    try { seconds = Long.parseLong(response.header("Retry-After", "60")); }
                    catch (NumberFormatException ignored) {}
                    long until = clock.getAsLong() + Math.max(1, Math.min(3600, seconds)) * 1000;
                    session.publish(() -> {
                        retryAfter.merge(source, until, Math::max);
                        lastNetwork.put(source, outcome);
                    });
                    return new Attempt(outcome);
                }
                Attempt attempt = outcome == null ? parseSecondary(response, track, duration, plus) : new Attempt(outcome);
                session.publish(() -> {
                    lastNetwork.put(source, attempt.outcome());
                    if (attempt.outcome() == Outcome.HIT || attempt.outcome() == Outcome.MISS) {
                        long ttl = attempt.outcome() == Outcome.HIT ? 600_000 : 120_000;
                        cache.put(url, new CachedLyrics(attempt, clock.getAsLong() + ttl));
                    }
                });
                return attempt;
            } catch (java.io.IOException e) {
                session.publish(() -> lastNetwork.put(source, Outcome.TRANSIENT));
                return new Attempt(Outcome.TRANSIENT);
            }
        }
    }

    private static final SecondaryLookup SECONDARY = new SecondaryLookup(android.os.SystemClock::elapsedRealtime);

    // Gson's object model otherwise silently keeps the last duplicate recording field.
    private static JsonObject recordingObject(JsonReader reader, boolean plus) throws java.io.IOException {
        reader.beginObject();
        JsonObject record = new JsonObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if (record.has(key)) throw new IllegalArgumentException("Duplicate field");
            record.add(key, plus && key.equals("metadata") && reader.peek() == JsonToken.BEGIN_OBJECT
                    ? recordingObject(reader, false) : JsonParser.parseReader(reader));
        }
        reader.endObject();
        return record;
    }

    private static Attempt parseRecording(String text, SpotifyTrack track, long duration, boolean plus)
            throws java.io.IOException {
        try (var reader = new JsonReader(new java.io.StringReader(text))) {
            reader.setStrictness(com.google.gson.Strictness.STRICT);
            reader.setNestingLimit(32);
            Attempt result;
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                // Single-record endpoints only. Diagnose alternatives, never pick or cache one.
                reader.beginArray();
                int count = 0;
                long firstDuration = 0;
                boolean ambiguous = false;
                while (reader.hasNext()) {
                    if (++count > 16 || reader.peek() != JsonToken.BEGIN_OBJECT) return new Attempt(Outcome.INVALID);
                    var candidate = recordingObject(reader, plus);
                    var attempt = validateSecondary(candidate, track, duration, plus);
                    if (attempt.outcome() == Outcome.MISMATCH) continue;
                    if (attempt.outcome() != Outcome.HIT) return new Attempt(Outcome.INVALID);
                    // Differences in lyrics, credits or ordering do not identify a new recording.
                    if (firstDuration == 0) firstDuration = attempt.matchedMs();
                    else if (firstDuration != attempt.matchedMs()) ambiguous = true;
                }
                reader.endArray();
                result = new Attempt(ambiguous ? Outcome.AMBIGUOUS : Outcome.INVALID);
            } else {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) return new Attempt(Outcome.INVALID);
                result = validateSecondary(recordingObject(reader, plus), track, duration, plus);
            }
            return reader.peek() == JsonToken.END_DOCUMENT ? result : new Attempt(Outcome.INVALID);
        }
    }

    private static Attempt parseSecondary(Response response, SpotifyTrack track, long duration, boolean plus)
            throws java.io.IOException {
        if (response.body() == null) return new Attempt(Outcome.INVALID);
        var bytes = response.body().source();
        if (bytes.request(MAX_BYTES + 1L)) return new Attempt(Outcome.INVALID);
        try {
            String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes.readByteArray())).toString();
            return parseRecording(text, track, duration, plus);
        } catch (UnsupportedOperationException unsupported) {
            return new Attempt(Outcome.UNSUPPORTED);
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (java.io.IOException | com.google.gson.JsonParseException | IllegalStateException
                 | IllegalArgumentException e) {
            return new Attempt(Outcome.INVALID);
        }
    }

    private static Attempt validateSecondary(JsonObject record, SpotifyTrack track, long duration, boolean plus) {
        if (record == null) return new Attempt(Outcome.INVALID);
        if (plus) {
            String type = string(record, "type");
            if (type.isBlank()) return new Attempt(Outcome.INVALID);
            if (!"Word".equalsIgnoreCase(type)) return new Attempt(Outcome.UNSUPPORTED);
        }
        JsonObject metadata = plus ? object(record.get("metadata")) : record;
        String title = plus ? "title" : "trackName";
        String artist = plus ? "artist" : "artistName";
        String album = plus ? "album" : "albumName";
        double matched = plus ? clockMillis(string(metadata, "totalDuration")) : decimal(metadata, "duration") * 1000;
        if (!recordingField(string(metadata, title)) || !recordingField(string(metadata, artist))
                || !recordingField(string(metadata, album)) || !(matched > 0 && matched <= MAX_DURATION_MS)) {
            return new Attempt(Outcome.INVALID);
        }
        if (!matches(metadata, title, track.title) || !matches(metadata, artist, track.artist)
                || !matches(metadata, album, track.album) || Math.abs(matched - duration) > 2000) {
            return new Attempt(Outcome.MISMATCH);
        }
        if (!plus && string(record, "syncedLyrics").isBlank() && string(record, "lyricsfile").isBlank()
                && (!string(record, "plainLyrics").isBlank() || flag(record, "instrumental"))) {
            return new Attempt(Outcome.UNSUPPORTED);
        }
        String converted = plus ? convertWords(record, metadata, duration, (long) matched) : convertLrclib(record, duration);
        return converted == null ? new Attempt(Outcome.INVALID) : new Attempt(Outcome.HIT, converted, Math.round(matched));
    }

    private static Lookup lookup(SpotifyTrack track, long duration, JsonObject original, String source, OkHttpClient client, LyricsSession session) {
        if (ORIGINAL.equals(source)) return new Lookup(null, "");
        return withOriginal(SECONDARY.fetch(track, duration, source, client, session), source, original);
    }

    static Lookup withOriginal(Attempt attempt, String source, JsonObject original) {
        return withOriginal(attempt, source, original, false);
    }

    static Lookup withOriginal(Attempt attempt, String source, JsonObject original, boolean pinned) {
        if (attempt.converted() == null) return new Lookup(null, attempt.outcome().status(source));
        JsonObject result = JsonParser.parseString(attempt.converted()).getAsJsonObject();
        if (!pinned && "Line".equals(string(result, "Type")) && "Line".equals(string(original, "Type"))
                && LRCLIB.equals(string(result, "Source"))) {
            return new Lookup(null, "LRCLIB has line timing only. Showing original lyrics.");
        }
        return new Lookup(enrich(result, original).toString(), "", LRCLIB.equals(source) ? Owner.LRCLIB : Owner.LYRICS_PLUS);
    }

    static boolean canSync(JsonObject lyrics) {
        return lyrics != null && "Line".equals(string(lyrics, "Type")) && !vocalLines(lyrics).isEmpty();
    }

    private static volatile GeniusDialogSession extensionGeniusSession;

    static boolean shouldHandleExtensionGeniusLongPress(android.content.SharedPreferences prefs, String lineText) {
        return GeniusMeaningClient.isLineLongPressEnabled(prefs)
                && lineText != null
                && !lineText.trim().isEmpty();
    }

    public static Object extensionOptions(String operation, org.json.JSONObject request,
                                          java.util.function.BooleanSupplier trackCurrent) {
        String uri = request.optString("uri"), title = request.optString("title"), artist = request.optString("artist");
        String lineText = request.optString("lineText", "").trim();
        boolean longPress = request.optBoolean("longPress", false);
        String id = uri.startsWith("spotify:track:") ? uri.substring("spotify:track:".length()) : "";
        var activity = com.lenerd.spotifyplus.module.SpotifyHook.currentActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !id.matches("[A-Za-z0-9]{22}")) return false;
        activity.runOnUiThread(() -> {
            if (com.lenerd.spotifyplus.module.SpotifyHook.currentActivity != activity
                    || activity.isFinishing() || activity.isDestroyed()
                    || !trackCurrent.getAsBoolean()) return;
            Runnable changed = () -> providerChanged(uri);
            if (operation.equals("lyrics.chooseSource")) {
                LyricsSourceDialog.show(activity, id, () ->
                        com.lenerd.spotifyplus.module.SpotifyHook.currentActivity == activity && trackCurrent.getAsBoolean(), changed);
            } else if (operation.equals("lyrics.alignLocal")) {
                var source = request.optJSONObject("source");
                if (source != null && source.toString().length() <= MAX_BYTES) {
                    LocalLyricsAlignment.choose(activity, id, request.optLong("durationMs"),
                            object(JsonParser.parseString(source.toString())), trackCurrent, changed);
                }
            } else if (validIdentity(title) && validIdentity(artist)) {
                if (longPress) {
                    android.content.SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", android.content.Context.MODE_PRIVATE);
                    if (!shouldHandleExtensionGeniusLongPress(prefs, lineText)) return;
                    android.view.Window win = activity.getWindow();
                    android.view.View decor = win == null ? null : win.getDecorView();
                    if (decor == null || !decor.isAttachedToWindow()) return;
                    decor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                }
                GeniusDialogSession previous = extensionGeniusSession;
                if (previous != null) previous.close();
                var track = new SpotifyTrack(title, artist, "", "", 0, uri, 0, "", 0, false);
                extensionGeniusSession = GeniusLyrics.show(
                        activity,
                        track,
                        () -> com.lenerd.spotifyplus.module.SpotifyHook.currentActivity == activity
                                && !activity.isFinishing()
                                && !activity.isDestroyed()
                                && trackCurrent.getAsBoolean(),
                        lineText.isEmpty() ? null : lineText);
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

    private static boolean recordingField(String value) {
        return validIdentity(value) && value.chars().noneMatch(Character::isISOControl);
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
        String donorCredit = string(source, "Source").isBlank() ? ORIGINAL : string(source, "Source");
        String existingCredit = string(result, "EnrichmentSource");
        if (!existingCredit.isBlank() && !existingCredit.equals(donorCredit)) return result;
        JsonObject sourceWithTiming = source.deepCopy();
        double targetOffset = decimal(result, "LyricOffset"), sourceOffset = decimal(source, "LyricOffset");
        double delta = (Double.isFinite(sourceOffset) ? sourceOffset : 0) - (Double.isFinite(targetOffset) ? targetOffset : 0);
        if (delta != 0) shiftTimes(sourceWithTiming, delta);
        List<JsonObject> targetLines = vocalLines(result);
        List<JsonObject> sourceLines = vocalLines(sourceWithTiming);
        Map<JsonObject, JsonObject> matches = new IdentityHashMap<>();
        var targets = new Occurrences(targetLines);
        var donors = new Occurrences(sourceLines);
        for (JsonObject target : targetLines) {
            var donor = donors.uniqueNear(target);
            if (donor != null && targets.uniqueNear(donor) == target) matches.put(target, donor);
        }
        if (matches.isEmpty() || matches.size() * 3 < Math.max(targetLines.size(), sourceLines.size())) return result;

        Map<String, Integer> copied = new java.util.TreeMap<>();
        Map<String, Long> firstCopy = new java.util.TreeMap<>();
        for (var entry : matches.entrySet()) {
            JsonObject group = entry.getKey(), match = entry.getValue();
            JsonObject lead = vocal(group);
            double duration = decimal(result, "EndTime");
            for (Auxiliary family : Auxiliary.values()) {
                if (family.present(group)) continue;
                JsonObject fields = family.read(match, lead, duration);
                if (fields == null) continue;
                for (var field : fields.entrySet()) {
                    lead.add(field.getKey(), field.getValue().deepCopy());
                    if (!field.getKey().equals(family.language)) noteCopy(copied, firstCopy, field.getKey(), lead);
                }
            }
            if (group.has("OppositeAligned") && match.has("OppositeAligned")
                    && !group.get("OppositeAligned").equals(match.get("OppositeAligned"))) continue;
            if (!group.has("OppositeAligned") && flag(match, "OppositeAligned")) {
                group.addProperty("OppositeAligned", true);
                noteCopy(copied, firstCopy, "OppositeAligned", lead);
            }
            if (group.has("Lead") && array(group.get("Background")).isEmpty()) {
                JsonArray background = array(match.get("Background"));
                if (!background.isEmpty() && background.size() <= 16 && background.asList().stream()
                        .allMatch(item -> validBacking(object(item), lead, vocal(match), duration))) {
                    group.add("Background", background.deepCopy());
                    noteCopy(copied, firstCopy, "Background", lead);
                }
            }
        }
        for (String field : List.of("SongWriters", "Language")) {
            if (!result.has(field) && source.has(field)) result.add(field, source.get(field).deepCopy());
        }
        if (!copied.isEmpty()) result.addProperty("EnrichmentSource", donorCredit);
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

    // Both directions must have exactly one candidate, even if one is nearer.
    // Null marks simultaneous duplicates. Indexing avoids a full lyric scan per occurrence.
    private static final class Occurrences {
        private final Map<String, TreeMap<Double, JsonObject>> lines = new java.util.HashMap<>();

        Occurrences(List<JsonObject> groups) {
            for (var group : groups) {
                var voice = vocal(group);
                double start = decimal(voice, "StartTime");
                if (!Double.isFinite(start) || start < 0) continue;
                var times = lines.computeIfAbsent(normalize(lineText(voice)), key -> new TreeMap<>());
                times.put(start, times.containsKey(start) ? null : group);
            }
        }

        JsonObject uniqueNear(JsonObject group) {
            var voice = vocal(group);
            var times = lines.get(normalize(lineText(voice)));
            double start = decimal(voice, "StartTime");
            if (times == null || !Double.isFinite(start) || start < 0) return null;
            var first = times.ceilingEntry(start - 0.5);
            if (first == null || first.getKey() > start + 0.5) return null;
            var next = times.higherKey(first.getKey());
            return next != null && next <= start + 0.5 ? null : first.getValue();
        }
    }

    // Text, timed tokens and language belong to one provider as a unit.
    private enum Auxiliary {
        TRANSLATION("TranslatedText", "Translation", "TranslationLanguage"),
        ROMANIZATION("RomanizedText", "Pronunciation", "RomanizationLanguage");

        final String text, tokens, language;

        Auxiliary(String text, String tokens, String language) {
            this.text = text;
            this.tokens = tokens;
            this.language = language;
        }

        boolean hasFields(JsonObject group) {
            var lead = vocal(group);
            if (this == TRANSLATION && (lead.has("TranslationVariants") || group.has("TranslationVariants"))) return true;
            return !firstNonBlank(lead, group, text).isBlank() || !firstNonBlank(lead, group, language).isBlank()
                    || !array(lead.get(tokens)).isEmpty() || !array(group.get(tokens)).isEmpty();
        }

        boolean present(JsonObject group) {
            if (hasFields(group)) return true;
            var lead = vocal(group);
            return array(lead.get("Syllables")).asList().stream().anyMatch(word -> !string(object(word), text).isBlank());
        }

        JsonObject read(JsonObject group, JsonObject target, double duration) {
            var lead = vocal(group);
            if (this == TRANSLATION && (lead.has("TranslationVariants") || group.has("TranslationVariants"))) return null;
            String value = firstNonBlank(lead, group, text);
            String tag = firstNonBlank(lead, group, language);
            var timed = array(lead.get(tokens));
            var outer = array(group.get(tokens));
            if (timed.isEmpty()) timed = outer;
            if (value.isBlank() && timed.isEmpty()) return null;
            if (!string(group, text).isBlank() && !value.equals(string(group, text))
                    || !string(group, language).isBlank() && !tag.equalsIgnoreCase(string(group, language))
                    || !outer.isEmpty() && !timed.equals(outer)) return null;
            if (tag.isBlank() && this == TRANSLATION) return null;
            if (!tag.isBlank()) {
                try {
                    if (tag.length() > 63 || new Locale.Builder().setLanguageTag(tag).build().getLanguage().isEmpty())
                        return null;
                } catch (java.util.IllformedLocaleException invalid) { return null; }
            }
            var fields = new JsonObject();
            if (!timed.isEmpty()) {
                if (!validTokens(timed, 0, duration)) return null;
                double start = decimal(object(timed.get(0)), "StartTime");
                double end = decimal(object(timed.get(timed.size() - 1)), "EndTime");
                if (!overlaps(lead, start, end) || !overlaps(target, start, end)) return null;
                fields.add(tokens, timed);
            }
            if (!value.isBlank()) fields.addProperty(text, value);
            if (!tag.isBlank()) fields.addProperty(language, tag);
            return fields;
        }
    }

    private static boolean overlaps(JsonObject lead, double start, double end) {
        double from = decimal(lead, "StartTime"), to = decimal(lead, "EndTime");
        // Some original rows carry only a start. Don't extend those across the rest of the track.
        return end > from && (Double.isFinite(to) ? start < to : start <= from + 0.5);
    }

    private static boolean validBacking(JsonObject voice, JsonObject lead, JsonObject donor, double duration) {
        if (voice == null || voice.has("Lead") || voice.has("Background")) return false;
        double start = decimal(voice, "StartTime"), end = decimal(voice, "EndTime");
        if (!(start >= 0 && end > start && end <= duration)
                || !overlaps(lead, start, end) || !overlaps(donor, start, end)
                || !validTokens(array(voice.get("Syllables")), start, end)) return false;
        String main = normalize(lineText(lead)), backing = normalize(lineText(voice));
        if (backing.startsWith("(") && backing.endsWith(")")) backing = backing.substring(1, backing.length() - 1).strip();
        if (backing.isBlank() || main.equals(backing) || main.contains("(" + backing + ")")) return false;
        for (var word : array(voice.get("Syllables"))) {
            // Word readings are supported. Translation metadata belongs on the tagged voice.
            if (Auxiliary.TRANSLATION.hasFields(word.getAsJsonObject())) return false;
        }
        for (Auxiliary family : Auxiliary.values()) {
            if (family.hasFields(voice) && family.read(voice, voice, duration) == null) return false;
        }
        return true;
    }

    private static boolean validTokens(JsonArray words, double start, double end) {
        if (words.isEmpty() || words.size() > 2048) return false;
        double previous = start;
        for (var item : words) {
            var token = object(item);
            double from = decimal(token, "StartTime"), to = decimal(token, "EndTime");
            if (string(token, "Text").isBlank() || !(from >= previous && to > from && to <= end)) return false;
            previous = to;
        }
        return true;
    }

    private static List<JsonObject> vocalLines(JsonObject lyrics) {
        List<JsonObject> lines = new ArrayList<>();
        for (var element : array(lyrics.get("Content"))) {
            JsonObject line = object(element);
            if (line != null && !lineText(vocal(line)).isBlank()) lines.add(line);
        }
        return lines;
    }

    static JsonObject vocal(JsonObject group) {
        JsonObject lead = object(group.get("Lead"));
        return lead == null ? group : lead;
    }

    static String lineText(JsonObject vocal) {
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

    private static String convertLrclib(JsonObject record, long duration) {
        String file = string(record, "lyricsfile");
        if (!file.isBlank()) {
            try {
                String wordTiming = convert(file, duration);
                if (wordTiming != null) return wordTiming;
            } catch (org.yaml.snakeyaml.error.YAMLException | NumberFormatException ignored) {
                // Optional word data can fail independently of the synced LRC.
            }
        }
        return TimedLyricsParser.parse(TimedLyricsParser.Format.LRC, string(record, "syncedLyrics"), duration, LRCLIB).toString();
    }

    private static long clockMillis(String value) {
        if (!value.matches("\\d{1,3}:[0-5]\\d(?:\\.\\d{1,3})?")) return -1;
        return TimedLyricsParser.clock(value);
    }

    static String convertLyricsPlus(JsonObject record, SpotifyTrack track, long duration) {
        return validateSecondary(record, track, duration, true).converted();
    }

    private static String convertWords(JsonObject record, JsonObject metadata, long duration, long matchedDuration) {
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

    static JsonObject lyricVocal(JsonArray tokens) {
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

    static JsonObject timing(long start, long end) {
        JsonObject result = new JsonObject();
        result.addProperty("StartTime", start / 1000.0);
        result.addProperty("EndTime", end / 1000.0);
        return result;
    }
}
