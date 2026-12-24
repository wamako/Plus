package com.lenerd46.spotifyplus.hooks;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Opt-in Genius API client for song meaning ("About" story) and community annotations.
 *
 * <p>Uses OkHttp + Gson against Genius endpoints ({@code /search},
 * {@code /songs/{id}?text_format=plain}, {@code /referents?song_id={id}&text_format=plain})
 * with a user-supplied Client Access Token stored encrypted in
 * {@link ExternalLyricsCredentialStore}. Enforces conservative title + primary artist matching,
 * manual Genius song ID/URL correction, bounded LRU caching (&lt;= 64 entries), 429/timeout
 * cooldowns, request cancellation, negative-vote (votes &lt;= -2) and empty note filtering,
 * strict "Community annotations" labeling (never "verified"), and Genius webpage fallback links.</p>
 */
public final class GeniusMeaningClient {
    public static final String PREF_ENABLED = "lyrics_genius_enabled";
    public static final String PREF_LINE_LONG_PRESS_ENABLED = "lyrics_genius_line_long_press_enabled";
    public static final String PREF_SONG_OVERRIDE_PREFIX = "lyrics_genius_song_";
    public static final String PREF_URL_OVERRIDE_PREFIX = "lyrics_genius_url_";

    public static final String API_BASE_URL = "https://api.genius.com";
    public static final String WEB_BASE_URL = "https://genius.com";
    public static final String COMMUNITY_ANNOTATIONS_LABEL = "Community annotations";
    public static final String ATTRIBUTION = "Source: Genius · Community annotations";

    static final int MAX_LRU_ENTRIES = 64;
    static final long DEFAULT_CACHE_TTL_MS = 30 * 60_000L;
    static final long MIN_RETRY_AFTER_MS = 1_000L;
    static final long MAX_RETRY_AFTER_MS = 300_000L;
    static final long DEFAULT_RATE_LIMIT_COOLDOWN_MS = 30_000L;
    static final long DEFAULT_TRANSIENT_COOLDOWN_MS = 15_000L;
    static final double MIN_MATCH_CONFIDENCE = 0.85;
    static final double AMBIGUITY_MARGIN = 0.05;
    static final int NEGATIVE_VOTE_CUTOFF = -2;
    static final int DEFAULT_MAX_ANNOTATIONS = 10;
    static final int MAX_RESPONSE_BYTES = 512 * 1024;

    private static final Set<String> ALLOWED_GENIUS_HOSTS = Set.of("api.genius.com", "genius.com");

    private static final Pattern DIRECT_ID_PATTERN = Pattern.compile("^(?:#|songs/)?([1-9]\\d{0,10})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SONG_PATH_PATTERN = Pattern.compile("^/songs/([1-9]\\d{0,10})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\u0000-\\u001f\\u007f]");
    private static final Pattern COVER_OR_TRIBUTE_PATTERN = Pattern.compile(
            "\\b(cover|tribute|karaoke|originally\\s+performed\\s+by|made\\s+famous\\s+by|in\\s+the\\s+style\\s+of|parody|lullaby\\s+version|8-?bit|chipmunk)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_GENIUS_ARTIST_PATTERN = Pattern.compile(
            "^genius(?:\\s+(?:english\\s+translations|romanizations|traducciones|traductions|ubersetzungen|turkce\\s+ceviri|polskie\\s+tlumaczenia|brasil|korea|japan|users|lists|community))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_SEGMENT_PATTERN = Pattern.compile(
            "\\s*(?:\\((?:feat\\.?|ft\\.?|featuring)\\s+[^)]+\\)|\\[(?:feat\\.?|ft\\.?|featuring)\\s+[^\\]]+\\]|\\b(?:feat\\.?|ft\\.?|featuring)\\s+.+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PUNCT_STRIP_PATTERN = Pattern.compile("['’`´\"“”.,!?/:;()\\[\\]{}·•\\-–—_~]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern DIACRITICS_PATTERN = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern ARTIST_SPLIT_PATTERN = Pattern.compile(
            "\\s*(?:&|,|×|\\bx\\b|\\band\\b|\\bfeat\\.?\\b|\\bft\\.?\\b)\\s*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_PARENS_PATTERN = Pattern.compile("\\s*[(\\[]([^()\\[\\]]+)[)\\]]\\s*$");
    private static final Pattern TRAILING_DASH_PATTERN = Pattern.compile("\\s+-\\s+([^-]+)$");
    private static final Pattern REMASTER_YEAR_PATTERN = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
    private static final Pattern VARIANT_REMASTER_PATTERN = Pattern.compile("\\bremaster(?:ed)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_LIVE_PATTERN = Pattern.compile("\\b(live|in\\s+concert|mtv\\s+unplugged)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_REMIX_PATTERN = Pattern.compile("\\b(remix|rework|vip\\s+mix|club\\s+mix|dance\\s+mix)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_ACOUSTIC_PATTERN = Pattern.compile("\\b(acoustic|unplugged|stripped)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_INSTRUMENTAL_PATTERN = Pattern.compile("\\b(instrumental|karaoke|backing\\s+track)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_DEMO_PATTERN = Pattern.compile("\\b(demo|rough\\s+mix|work\\s+tape)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_SPED_UP_PATTERN = Pattern.compile("\\b(sped\\s*up|nightcore)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_SLOWED_PATTERN = Pattern.compile("\\b(slowed|chopped\\s+and\\s+screwed)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_RADIO_PATTERN = Pattern.compile("\\b(radio\\s+edit|single\\s+version|clean\\s+version|explicit\\s+version)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_EXTENDED_PATTERN = Pattern.compile("\\b(extended|deluxe\\s+version|long\\s+version)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_ORCHESTRAL_PATTERN = Pattern.compile("\\b(orchestral|symphonic|piano\\s+version)\\b", Pattern.CASE_INSENSITIVE);

    private static final OkHttpClient DEFAULT_HTTP_CLIENT = new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build();

    public static final GeniusMeaningClient SHARED = new GeniusMeaningClient();

    public enum Status {
        OK,
        MATCHED,
        DISABLED,
        UNCONFIGURED,
        NO_MATCH,
        AMBIGUOUS,
        INVALID_MANUAL_OVERRIDE,
        UNAUTHORIZED,
        NOT_FOUND,
        RATE_LIMITED,
        COOLDOWN,
        OFFLINE,
        HTTP_ERROR,
        MALFORMED_RESPONSE,
        CANCELLED
    }

    public record SongMatch(
            long id,
            String title,
            String fullTitle,
            String primaryArtist,
            String artistNames,
            String url,
            String path,
            String releaseDate
    ) {}

    public record MatchCandidate(
            long id,
            String title,
            String primaryArtist,
            String url,
            double confidence,
            String reason
    ) {}

    public record ScoreResult(
            SongMatch song,
            boolean accepted,
            double confidence,
            String reason
    ) {}

    public record FindResult(
            boolean ok,
            boolean matched,
            Status status,
            String reason,
            String message,
            SongMatch song,
            double confidence,
            String matchSource,
            List<MatchCandidate> candidates,
            String fallbackUrl,
            boolean fromCache,
            int retryAfterSeconds
    ) {}

    public record Annotation(
            String id,
            String fragment,
            String body,
            int votes,
            List<String> authors,
            String url,
            String label
    ) {}

    public record ParsedAnnotations(
            String annotationsLabel,
            List<Annotation> annotations,
            int filteredCount
    ) {}

    public record MeaningResult(
            boolean ok,
            Status status,
            String reason,
            String message,
            SongMatch song,
            double confidence,
            String matchSource,
            List<MatchCandidate> candidates,
            String story,
            List<Annotation> annotations,
            int filteredAnnotationCount,
            String annotationsLabel,
            String attribution,
            String fallbackUrl,
            boolean fromCache,
            int retryAfterSeconds
    ) {}

    public record ManualInput(
            boolean valid,
            long songId,
            String url,
            String path,
            String kind,
            String error
    ) {}

    public static final class CancelHandle {
        private volatile boolean cancelled;
        private Call activeCall;

        public boolean isCancelled() {
            return cancelled || Thread.currentThread().isInterrupted();
        }

        void attach(Call call) {
            boolean cancelNow;
            synchronized (this) {
                cancelNow = cancelled;
                if (!cancelled) {
                    activeCall = call;
                }
            }
            if (cancelNow && call != null) {
                call.cancel();
            }
        }

        void clearCall(Call call) {
            synchronized (this) {
                if (activeCall == call) {
                    activeCall = null;
                }
            }
        }

        public void cancel() {
            Call toCancel;
            synchronized (this) {
                cancelled = true;
                toCancel = activeCall;
                activeCall = null;
            }
            if (toCancel != null) {
                toCancel.cancel();
            }
        }
    }

    public static final class Options {
        public final boolean enabled;
        public final String token;
        public final String manualInput;
        public final boolean forceRefresh;
        public final CancelHandle cancelHandle;
        public final int maxCacheEntries;
        public final long cacheTtlMs;
        public final long transientCooldownMs;
        public final int maxAnnotations;

        private Options(Builder b) {
            this.enabled = b.enabled;
            this.token = b.token == null ? "" : b.token.trim();
            this.manualInput = b.manualInput == null ? "" : b.manualInput.trim();
            this.forceRefresh = b.forceRefresh;
            this.cancelHandle = b.cancelHandle;
            this.maxCacheEntries = clampCacheMax(b.maxCacheEntries);
            this.cacheTtlMs = Math.max(1_000L, b.cacheTtlMs);
            this.transientCooldownMs = Math.max(1_000L, b.transientCooldownMs);
            this.maxAnnotations = Math.max(1, Math.min(50, b.maxAnnotations));
        }

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private boolean enabled;
            private String token = "";
            private String manualInput = "";
            private boolean forceRefresh;
            private CancelHandle cancelHandle;
            private int maxCacheEntries = MAX_LRU_ENTRIES;
            private long cacheTtlMs = DEFAULT_CACHE_TTL_MS;
            private long transientCooldownMs = DEFAULT_TRANSIENT_COOLDOWN_MS;
            private int maxAnnotations = DEFAULT_MAX_ANNOTATIONS;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder token(String token) { this.token = token; return this; }
            public Builder manualInput(String manualInput) { this.manualInput = manualInput; return this; }
            public Builder forceRefresh(boolean forceRefresh) { this.forceRefresh = forceRefresh; return this; }
            public Builder cancelHandle(CancelHandle cancelHandle) { this.cancelHandle = cancelHandle; return this; }
            public Builder maxCacheEntries(int maxCacheEntries) { this.maxCacheEntries = maxCacheEntries; return this; }
            public Builder cacheTtlMs(long cacheTtlMs) { this.cacheTtlMs = cacheTtlMs; return this; }
            public Builder transientCooldownMs(long transientCooldownMs) { this.transientCooldownMs = transientCooldownMs; return this; }
            public Builder maxAnnotations(int maxAnnotations) { this.maxAnnotations = maxAnnotations; return this; }
            public Options build() { return new Options(this); }
        }
    }

    private record CacheEntry(Object value, long expiresAtMs) {}
    private record FetchOutcome(boolean ok, Status status, int httpStatus, int retryAfterSeconds, String message, JsonObject payload) {}
    private record VariantInfo(String primaryKind, String baseTitle, Integer remasterYear) {}

    private final HttpUrl apiBaseUrl;
    private final OkHttpClient client;
    private final LongSupplier clockMs;
    private final boolean allowTestHost;

    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, CacheEntry> lruCache = new LinkedHashMap<>(MAX_LRU_ENTRIES, 0.75f, true);
    private long sessionCooldownUntilMs = 0L;
    private String sessionCooldownReason = "";

    public GeniusMeaningClient() {
        this(HttpUrl.get(API_BASE_URL), DEFAULT_HTTP_CLIENT, System::currentTimeMillis, false);
    }

    GeniusMeaningClient(HttpUrl apiBaseUrl, OkHttpClient client, LongSupplier clockMs, boolean allowTestHost) {
        this.apiBaseUrl = apiBaseUrl == null ? HttpUrl.get(API_BASE_URL) : apiBaseUrl;
        this.client = client == null ? DEFAULT_HTTP_CLIENT : client;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.allowTestHost = allowTestHost;
    }

    public static boolean isEnabled(SharedPreferences prefs) {
        return prefs != null && prefs.getBoolean(PREF_ENABLED, false);
    }

    public static boolean isLineLongPressEnabled(SharedPreferences prefs) {
        return isEnabled(prefs) && prefs.getBoolean(PREF_LINE_LONG_PRESS_ENABLED, false);
    }

    public static String getManualOverride(SharedPreferences prefs, String trackUri) {
        if (prefs == null || trackUri == null || trackUri.isBlank()) return "";
        String urlOverride = prefs.getString(PREF_URL_OVERRIDE_PREFIX + trackUri, "");
        if (urlOverride != null && !urlOverride.isBlank()) {
            return urlOverride.trim();
        }
        long id = prefs.getLong(PREF_SONG_OVERRIDE_PREFIX + trackUri, 0L);
        return id > 0L ? Long.toString(id) : "";
    }

    public static boolean setManualOverride(SharedPreferences prefs, String trackUri, String rawInput) {
        if (prefs == null || trackUri == null || trackUri.isBlank()) return false;
        ManualInput parsed = parseManualInput(rawInput);
        if (!parsed.valid()) return false;
        SharedPreferences.Editor editor = prefs.edit();
        if (parsed.songId() > 0L) {
            editor.putLong(PREF_SONG_OVERRIDE_PREFIX + trackUri, parsed.songId());
            editor.remove(PREF_URL_OVERRIDE_PREFIX + trackUri);
        } else {
            editor.remove(PREF_SONG_OVERRIDE_PREFIX + trackUri);
            editor.putString(PREF_URL_OVERRIDE_PREFIX + trackUri, parsed.url());
        }
        return editor.commit();
    }

    public static void clearManualOverride(SharedPreferences prefs, String trackUri) {
        if (prefs == null || trackUri == null || trackUri.isBlank()) return;
        prefs.edit()
                .remove(PREF_SONG_OVERRIDE_PREFIX + trackUri)
                .remove(PREF_URL_OVERRIDE_PREFIX + trackUri)
                .apply();
    }

    public static Options optionsFromContext(
            Context context,
            String manualInput,
            boolean forceRefresh,
            CancelHandle cancelHandle
    ) {
        if (context == null) {
            return Options.builder()
                    .enabled(false)
                    .manualInput(manualInput)
                    .forceRefresh(forceRefresh)
                    .cancelHandle(cancelHandle)
                    .build();
        }
        SharedPreferences prefs = context.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        boolean enabled = isEnabled(prefs);
        ExternalLyricsCredentialStore.SHARED.ensurePrivateDirectory(context);
        SharedPreferences authPrefs = ExternalLyricsCredentialStore.authPrefs(context);
        String token = enabled ? ExternalLyricsCredentialStore.SHARED.loadGeniusToken(authPrefs) : "";
        return Options.builder()
                .enabled(enabled)
                .token(token == null ? "" : token)
                .manualInput(manualInput)
                .forceRefresh(forceRefresh)
                .cancelHandle(cancelHandle)
                .build();
    }

    public void clearCache() {
        synchronized (cacheLock) {
            lruCache.clear();
        }
    }

    public void resetSessionState() {
        synchronized (cacheLock) {
            lruCache.clear();
            sessionCooldownUntilMs = 0L;
            sessionCooldownReason = "";
        }
    }

    public int getCacheSize() {
        synchronized (cacheLock) {
            return lruCache.size();
        }
    }

    private static int clampCacheMax(int raw) {
        if (raw <= 0) return MAX_LRU_ENTRIES;
        return Math.min(MAX_LRU_ENTRIES, Math.max(1, raw));
    }

    @SuppressWarnings("unchecked")
    private <T> T getCachedValue(String key, long nowMs, Class<T> type) {
        synchronized (cacheLock) {
            CacheEntry entry = lruCache.get(key);
            if (entry == null) return null;
            if (entry.expiresAtMs() <= nowMs) {
                lruCache.remove(key);
                return null;
            }
            return type.isInstance(entry.value()) ? (T) entry.value() : null;
        }
    }

    private void putCachedValue(String key, Object value, long nowMs, long ttlMs, int maxEntries) {
        int limit = clampCacheMax(maxEntries);
        synchronized (cacheLock) {
            lruCache.remove(key);
            lruCache.put(key, new CacheEntry(value, nowMs + Math.max(1_000L, ttlMs)));
            while (lruCache.size() > limit) {
                var it = lruCache.entrySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
        }
    }

    private void setSessionCooldown(long nowMs, long durationMs, String reason) {
        synchronized (cacheLock) {
            long until = nowMs + Math.max(1_000L, durationMs);
            if (until > sessionCooldownUntilMs) {
                sessionCooldownUntilMs = until;
                sessionCooldownReason = reason;
            }
        }
    }

    private FetchOutcome checkSessionCooldown(long nowMs) {
        synchronized (cacheLock) {
            if (sessionCooldownUntilMs > nowMs) {
                int retryAfterSec = (int) Math.max(1L, (sessionCooldownUntilMs - nowMs + 999L) / 1000L);
                boolean rateLimited = "rate_limited".equals(sessionCooldownReason);
                return new FetchOutcome(
                        false,
                        rateLimited ? Status.RATE_LIMITED : Status.COOLDOWN,
                        rateLimited ? 429 : 0,
                        retryAfterSec,
                        rateLimited
                                ? "Genius rate limited; wait " + retryAfterSec + "s before retrying or open on Genius."
                                : "Genius temporarily cooling down; wait " + retryAfterSec + "s or open on Genius.",
                        null
                );
            }
            return null;
        }
    }

    public static String sanitizeGeniusUrl(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 1024 || CONTROL_CHAR_PATTERN.matcher(trimmed).find()) {
            return "";
        }
        HttpUrl parsed = HttpUrl.parse(trimmed);
        if (parsed == null) return "";
        if (!"https".equalsIgnoreCase(parsed.scheme())) return "";
        if (!parsed.username().isEmpty() || !parsed.password().isEmpty()) return "";
        String host = parsed.host().toLowerCase(Locale.ROOT);
        if (!ALLOWED_GENIUS_HOSTS.contains(host)) return "";
        return parsed.toString();
    }

    public static String buildGeniusSearchUrl(SpotifyTrack track) {
        if (track == null) return WEB_BASE_URL + "/";
        return buildGeniusSearchUrl(track.title, primaryArtistOf(track.artist));
    }

    public static String buildGeniusSearchUrl(String title, String artist) {
        String t = title == null ? "" : title.trim();
        String a = primaryArtistOf(artist);
        String query = (t + " " + a).trim();
        if (query.isEmpty()) return WEB_BASE_URL + "/";
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20");
        return WEB_BASE_URL + "/search?q=" + encoded;
    }

    public static ManualInput parseManualInput(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return new ManualInput(false, 0L, "", "", "", "");
        }
        Matcher direct = DIRECT_ID_PATTERN.matcher(text);
        if (direct.matches()) {
            try {
                long songId = Long.parseLong(direct.group(1));
                if (songId > 0L) {
                    return new ManualInput(true, songId, WEB_BASE_URL + "/songs/" + songId, "/songs/" + songId, "id", "");
                }
            } catch (NumberFormatException ignored) {
                return new ManualInput(false, 0L, "", "", "",
                        "Enter a numeric Genius song ID (e.g. 378195) or an https://genius.com/ URL.");
            }
        }
        String safeUrl = sanitizeGeniusUrl(text);
        if (safeUrl.isEmpty()) {
            return new ManualInput(false, 0L, "", "", "",
                    "Enter a numeric Genius song ID (e.g. 378195) or an https://genius.com/ URL.");
        }
        HttpUrl parsed = HttpUrl.parse(safeUrl);
        if (parsed == null) {
            return new ManualInput(false, 0L, "", "", "",
                    "Enter a numeric Genius song ID (e.g. 378195) or an https://genius.com/ URL.");
        }
        String host = parsed.host().toLowerCase(Locale.ROOT);
        String cleanPath = parsed.encodedPath().replaceAll("/+$", "");
        if (cleanPath.isEmpty()) cleanPath = "/";
        Matcher songPath = SONG_PATH_PATTERN.matcher(cleanPath);
        if (songPath.matches()) {
            long songId = Long.parseLong(songPath.group(1));
            return new ManualInput(true, songId, WEB_BASE_URL + "/songs/" + songId, "/songs/" + songId, "song_url", "");
        }
        if ("genius.com".equals(host) && cleanPath.length() > 1 && !"/search".equalsIgnoreCase(cleanPath)) {
            return new ManualInput(true, 0L, WEB_BASE_URL + cleanPath, cleanPath, "page_url", "");
        }
        return new ManualInput(false, 0L, "", "", "",
                "Enter a numeric Genius song ID (e.g. 378195) or a Genius song page URL.");
    }

    public FindResult findSong(SpotifyTrack track) {
        return findSong(track, Options.builder().build());
    }

    public FindResult findSong(SpotifyTrack track, Options options) {
        Options opts = options == null ? Options.builder().build() : options;
        String defaultFallback = buildGeniusSearchUrl(track);

        if (!opts.manualInput.isEmpty()) {
            ManualInput parsed = parseManualInput(opts.manualInput);
            if (!parsed.valid()) {
                return unmatchedFind(Status.INVALID_MANUAL_OVERRIDE, "invalid_manual_override",
                        parsed.error(), 0.0, "manual", List.of(), defaultFallback, 0);
            }
            if (parsed.songId() > 0L) {
                String title = track == null || track.title == null ? "" : track.title.trim();
                String artist = track == null ? "" : primaryArtistOf(track.artist);
                SongMatch song = new SongMatch(parsed.songId(), title, title, artist, artist, parsed.url(), parsed.path(), "");
                return new FindResult(true, true, Status.MATCHED, "manual_override", "",
                        song, 1.0, "manual", List.of(), parsed.url(), false, 0);
            }
            if (!opts.enabled) {
                return unmatchedFind(Status.DISABLED, "genius_disabled",
                        "Genius song meaning is disabled in Spotify Plus Settings.", 0.0, "manual", List.of(), parsed.url(), 0);
            }
            if (opts.token.isEmpty()) {
                return unmatchedFind(Status.UNCONFIGURED, "missing_token",
                        "Configure a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
                        0.0, "manual", List.of(), parsed.url(), 0);
            }
            String slugQuery = slugPathToQuery(parsed.path());
            if (slugQuery.isEmpty() && track != null) {
                slugQuery = ((track.title == null ? "" : track.title.trim()) + " " + primaryArtistOf(track.artist)).trim();
            }
            HttpUrl searchUrl = apiBaseUrl.newBuilder()
                    .addPathSegment("search")
                    .addQueryParameter("q", slugQuery)
                    .build();
            FetchOutcome res = fetchJson(searchUrl, opts);
            if (!res.ok()) {
                return unmatchedFind(res.status(), res.status().name().toLowerCase(Locale.ROOT),
                        res.message(), 0.0, "manual", List.of(), parsed.url(), res.retryAfterSeconds());
            }
            JsonElement hitsEl = res.payload().get("hits");
            if (hitsEl != null && hitsEl.isJsonArray()) {
                String targetLower = parsed.path().toLowerCase(Locale.ROOT);
                for (JsonElement el : hitsEl.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject hitObj = el.getAsJsonObject();
                    JsonElement resultEl = hitObj.get("result");
                    SongMatch song = resultEl != null && resultEl.isJsonObject()
                            ? normalizeHitSong(resultEl.getAsJsonObject()) : null;
                    if (song != null && song.path().toLowerCase(Locale.ROOT).equals(targetLower)) {
                        return new FindResult(true, true, Status.MATCHED, "manual_url_resolved", "",
                                song, 1.0, "manual", List.of(), song.url(), false, 0);
                    }
                }
            }
            return unmatchedFind(Status.NO_MATCH, "manual_url_unresolved",
                    "Could not resolve that Genius URL to a numeric song ID; paste the numeric song ID or open on Genius.",
                    0.0, "manual", List.of(), parsed.url(), 0);
        }

        String title = track == null || track.title == null ? "" : track.title.trim();
        String primaryArtist = track == null ? "" : primaryArtistOf(track.artist);
        if (title.isEmpty() || primaryArtist.isEmpty()) {
            return unmatchedFind(Status.NO_MATCH, "missing_track_metadata",
                    "Track title and primary artist are required to match a song on Genius.",
                    0.0, "auto", List.of(), defaultFallback, 0);
        }

        if (!opts.enabled) {
            return unmatchedFind(Status.DISABLED, "genius_disabled",
                    "Genius song meaning is opt-in. Enable it in Spotify Plus Settings, or open on Genius.",
                    0.0, "auto", List.of(), defaultFallback, 0);
        }
        if (opts.token.isEmpty()) {
            return unmatchedFind(Status.UNCONFIGURED, "missing_token",
                    "Add a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
                    0.0, "auto", List.of(), defaultFallback, 0);
        }

        long nowMs = clockMs.getAsLong();
        String cacheKey = "find:" + normalizeTitleText(title) + "::" + normalizeArtistText(primaryArtist);
        if (!opts.forceRefresh) {
            FindResult cached = getCachedValue(cacheKey, nowMs, FindResult.class);
            if (cached != null) {
                return new FindResult(
                        cached.ok(), cached.matched(), cached.status(), cached.reason(), cached.message(),
                        cached.song(), cached.confidence(), cached.matchSource(), cached.candidates(),
                        cached.fallbackUrl(), true, cached.retryAfterSeconds());
            }
        }

        String query = (title + " " + primaryArtist).trim();
        HttpUrl searchUrl = apiBaseUrl.newBuilder()
                .addPathSegment("search")
                .addQueryParameter("q", query)
                .build();
        FetchOutcome fetched = fetchJson(searchUrl, opts);
        if (!fetched.ok()) {
            return unmatchedFind(fetched.status(), fetched.status().name().toLowerCase(Locale.ROOT),
                    fetched.message(), 0.0, "auto", List.of(), defaultFallback, fetched.retryAfterSeconds());
        }

        JsonElement rawHitsEl = fetched.payload().get("hits");
        if (rawHitsEl == null || !rawHitsEl.isJsonArray()) {
            return unmatchedFind(Status.MALFORMED_RESPONSE, "malformed_response",
                    "Genius search response was missing hits. Open on Genius instead.",
                    0.0, "auto", List.of(), defaultFallback, 0);
        }

        List<ScoreResult> scored = new ArrayList<>();
        for (JsonElement el : rawHitsEl.getAsJsonArray()) {
            if (!el.isJsonObject()) continue;
            ScoreResult entry = scoreHit(track, el.getAsJsonObject());
            if (entry.song() != null) {
                scored.add(entry);
            }
        }

        List<ScoreResult> accepted = new ArrayList<>();
        for (ScoreResult entry : scored) {
            if (entry.accepted()) accepted.add(entry);
        }
        accepted.sort(Comparator.comparingDouble(ScoreResult::confidence).reversed());

        List<ScoreResult> uniqueAccepted = new ArrayList<>();
        Set<Long> seenIds = new LinkedHashSet<>();
        for (ScoreResult entry : accepted) {
            if (seenIds.add(entry.song().id())) {
                uniqueAccepted.add(entry);
            }
        }

        List<MatchCandidate> topCandidates = new ArrayList<>();
        for (int i = 0; i < Math.min(3, scored.size()); i++) {
            ScoreResult e = scored.get(i);
            topCandidates.add(new MatchCandidate(
                    e.song().id(), e.song().title(), e.song().primaryArtist(),
                    e.song().url(), e.confidence(), e.reason()));
        }

        if (uniqueAccepted.isEmpty()) {
            scored.sort(Comparator.comparingDouble(ScoreResult::confidence).reversed());
            ScoreResult best = scored.isEmpty() ? null : scored.get(0);
            String reason = best == null ? "no_hits" : best.reason();
            double conf = best == null ? 0.0 : best.confidence();
            FindResult miss = unmatchedFind(Status.NO_MATCH, reason,
                    "No conservative Genius match found. Use a manual Genius Song ID/URL override or open on Genius.",
                    conf, "auto", Collections.unmodifiableList(topCandidates), defaultFallback, 0);
            putCachedValue(cacheKey, miss, clockMs.getAsLong(), opts.cacheTtlMs, opts.maxCacheEntries);
            return miss;
        }

        if (uniqueAccepted.size() >= 2
                && (uniqueAccepted.get(0).confidence() - uniqueAccepted.get(1).confidence()) <= AMBIGUITY_MARGIN) {
            List<MatchCandidate> ambCandidates = new ArrayList<>();
            for (int i = 0; i < Math.min(3, uniqueAccepted.size()); i++) {
                ScoreResult e = uniqueAccepted.get(i);
                ambCandidates.add(new MatchCandidate(
                        e.song().id(), e.song().title(), e.song().primaryArtist(),
                        e.song().url(), e.confidence(), "ambiguous_candidate"));
            }
            FindResult amb = unmatchedFind(Status.AMBIGUOUS, "ambiguous_match",
                    "Multiple Genius songs matched closely. Enter a manual Genius Song ID/URL or open on Genius.",
                    uniqueAccepted.get(0).confidence(), "auto",
                    Collections.unmodifiableList(ambCandidates), defaultFallback, 0);
            putCachedValue(cacheKey, amb, clockMs.getAsLong(), opts.cacheTtlMs, opts.maxCacheEntries);
            return amb;
        }

        ScoreResult winner = uniqueAccepted.get(0);
        List<MatchCandidate> acceptedCandidates = new ArrayList<>();
        for (int i = 0; i < Math.min(3, uniqueAccepted.size()); i++) {
            ScoreResult e = uniqueAccepted.get(i);
            acceptedCandidates.add(new MatchCandidate(
                    e.song().id(), e.song().title(), e.song().primaryArtist(),
                    e.song().url(), e.confidence(), e.reason()));
        }
        String winFallback = winner.song().url().isEmpty() ? defaultFallback : winner.song().url();
        FindResult matched = new FindResult(
                true, true, Status.MATCHED, "matched", "",
                winner.song(), winner.confidence(), "auto",
                Collections.unmodifiableList(acceptedCandidates), winFallback, false, 0);
        putCachedValue(cacheKey, matched, clockMs.getAsLong(), opts.cacheTtlMs, opts.maxCacheEntries);
        return matched;
    }

    public MeaningResult getMeaning(SpotifyTrack track) {
        return getMeaning(track, Options.builder().build());
    }

    public MeaningResult getMeaning(SpotifyTrack track, Options options) {
        return getMeaningInternal(track, null, options);
    }

    public MeaningResult getMeaning(FindResult match) {
        return getMeaning(match, Options.builder().build());
    }

    public MeaningResult getMeaning(FindResult match, Options options) {
        SpotifyTrack hint = match != null && match.song() != null
                ? new SpotifyTrack(match.song().title(), match.song().primaryArtist(), "", "", 0, "", 0, "", 0, false)
                : null;
        return getMeaningInternal(hint, match, options);
    }

    private MeaningResult getMeaningInternal(SpotifyTrack trackHint, FindResult priorMatch, Options options) {
        Options opts = options == null ? Options.builder().build() : options;
        ManualInput parsedManual = opts.manualInput.isEmpty() ? null : parseManualInput(opts.manualInput);
        String fallbackUrl = (parsedManual != null && parsedManual.valid() && !parsedManual.url().isEmpty())
                ? parsedManual.url()
                : (priorMatch != null && priorMatch.song() != null && !priorMatch.song().url().isEmpty())
                        ? priorMatch.song().url()
                        : (priorMatch != null && priorMatch.fallbackUrl() != null && !priorMatch.fallbackUrl().isEmpty())
                                ? priorMatch.fallbackUrl()
                                : buildGeniusSearchUrl(trackHint);

        if (parsedManual != null && !parsedManual.valid()) {
            return meaningFailure(Status.INVALID_MANUAL_OVERRIDE, "invalid_manual_override",
                    parsedManual.error(), null, 0.0, "manual", List.of(), buildGeniusSearchUrl(trackHint), 0);
        }

        if (!opts.enabled) {
            return meaningFailure(Status.DISABLED, "genius_disabled",
                    "Genius song meaning is opt-in. Enable it in Spotify Plus Settings, or open on Genius.",
                    null, 0.0, "auto", List.of(), fallbackUrl, 0);
        }
        if (opts.token.isEmpty()) {
            return meaningFailure(Status.UNCONFIGURED, "missing_token",
                    "Add a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
                    null, 0.0, "auto", List.of(), fallbackUrl, 0);
        }

        FindResult match;
        if (priorMatch != null && priorMatch.ok() && priorMatch.matched() && priorMatch.song() != null
                && priorMatch.song().id() > 0L && opts.manualInput.isEmpty()) {
            match = priorMatch;
        } else {
            match = findSong(trackHint, opts);
            if (!match.ok() || !match.matched() || match.song() == null || match.song().id() <= 0L) {
                return meaningFailure(match.status(), match.reason(), match.message(),
                        match.song(), match.confidence(), match.matchSource(),
                        match.candidates(), match.fallbackUrl(), match.retryAfterSeconds());
            }
        }

        long songId = match.song().id();
        String cacheKey = "meaning:" + songId;
        long nowMs = clockMs.getAsLong();
        if (!opts.forceRefresh) {
            MeaningResult cached = getCachedValue(cacheKey, nowMs, MeaningResult.class);
            if (cached != null) {
                return new MeaningResult(
                        cached.ok(), cached.status(), cached.reason(), cached.message(),
                        cached.song(), match.confidence(), match.matchSource(), cached.candidates(),
                        cached.story(), cached.annotations(), cached.filteredAnnotationCount(),
                        COMMUNITY_ANNOTATIONS_LABEL, ATTRIBUTION, cached.fallbackUrl(), true, 0);
            }
        }

        HttpUrl songUrl = apiBaseUrl.newBuilder()
                .addPathSegment("songs")
                .addPathSegment(Long.toString(songId))
                .addQueryParameter("text_format", "plain")
                .build();
        FetchOutcome songRes = fetchJson(songUrl, opts);
        if (!songRes.ok()) {
            String fb = match.song().url().isEmpty() ? fallbackUrl : match.song().url();
            return meaningFailure(songRes.status(), songRes.status().name().toLowerCase(Locale.ROOT),
                    songRes.message(), match.song(), match.confidence(), match.matchSource(),
                    List.of(), fb, songRes.retryAfterSeconds());
        }

        JsonElement rawSongEl = songRes.payload().get("song");
        if (rawSongEl == null || !rawSongEl.isJsonObject()) {
            String fb = match.song().url().isEmpty() ? fallbackUrl : match.song().url();
            return meaningFailure(Status.MALFORMED_RESPONSE, "malformed_response",
                    "Genius song response was incomplete. Open on Genius instead.",
                    match.song(), match.confidence(), match.matchSource(), List.of(), fb, 0);
        }

        JsonObject rawSong = rawSongEl.getAsJsonObject();
        SongMatch normalizedSong = normalizeHitSong(rawSong);
        if (normalizedSong == null) normalizedSong = match.song();
        String story = extractPlainDescription(rawSong);
        String resolvedFallback = normalizedSong.url().isEmpty() ? fallbackUrl : normalizedSong.url();

        HttpUrl referentsUrl = apiBaseUrl.newBuilder()
                .addPathSegment("referents")
                .addQueryParameter("song_id", Long.toString(songId))
                .addQueryParameter("text_format", "plain")
                .build();
        FetchOutcome refRes = fetchJson(referentsUrl, opts);

        List<Annotation> annotations = List.of();
        int filteredCount = 0;
        String partialNotice = "";

        if (refRes.ok()) {
            JsonElement rawRefsEl = refRes.payload().get("referents");
            if (rawRefsEl != null && rawRefsEl.isJsonArray()) {
                ParsedAnnotations parsedRefs = parseCommunityAnnotations(
                        rawRefsEl.getAsJsonArray(), songId, opts.maxAnnotations);
                annotations = parsedRefs.annotations();
                filteredCount = parsedRefs.filteredCount();
            } else {
                partialNotice = "Community annotations payload was malformed; showing available song details.";
            }
        } else if (refRes.status() == Status.RATE_LIMITED) {
            if (story.isEmpty()) {
                return meaningFailure(Status.RATE_LIMITED, "rate_limited", refRes.message(),
                        normalizedSong, match.confidence(), match.matchSource(),
                        List.of(), resolvedFallback, refRes.retryAfterSeconds());
            }
            partialNotice = refRes.message();
        } else if (refRes.status() == Status.CANCELLED) {
            return meaningFailure(Status.CANCELLED, "cancelled", "Operation cancelled.",
                    normalizedSong, match.confidence(), match.matchSource(),
                    List.of(), resolvedFallback, 0);
        } else {
            partialNotice = "Community annotations could not be loaded right now; open on Genius for full notes.";
        }

        MeaningResult finalResult = new MeaningResult(
                true, Status.OK, "ok", partialNotice,
                normalizedSong, roundConfidence(match.confidence()),
                match.matchSource(), List.of(),
                story, annotations, filteredCount,
                COMMUNITY_ANNOTATIONS_LABEL, ATTRIBUTION, resolvedFallback, false, 0);

        if (partialNotice.isEmpty()) {
            putCachedValue(cacheKey, finalResult, clockMs.getAsLong(), opts.cacheTtlMs, opts.maxCacheEntries);
        }
        return finalResult;
    }

    private FetchOutcome fetchJson(HttpUrl url, Options opts) {
        CancelHandle cancel = opts.cancelHandle;
        if (cancel != null && cancel.isCancelled()) {
            return new FetchOutcome(false, Status.CANCELLED, 0, 0, "Operation cancelled.", null);
        }

        long nowBefore = clockMs.getAsLong();
        FetchOutcome cd = checkSessionCooldown(nowBefore);
        if (cd != null) {
            return cd;
        }

        if (!allowTestHost && sanitizeGeniusUrl(url.toString()).isEmpty()) {
            return new FetchOutcome(false, Status.HTTP_ERROR, 0, 0, "Genius request URL is not allowed.", null);
        }

        Request request = new Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + opts.token)
                .header("Accept", "application/json")
                .header("User-Agent", "SpotifyPlus-Lyrics/0.3.4")
                .get()
                .build();

        Call call = client.newCall(request);
        if (cancel != null) {
            cancel.attach(call);
            if (cancel.isCancelled()) {
                call.cancel();
                return new FetchOutcome(false, Status.CANCELLED, 0, 0, "Operation cancelled.", null);
            }
        }

        try (Response response = call.execute()) {
            if (cancel != null && cancel.isCancelled()) {
                return new FetchOutcome(false, Status.CANCELLED, 0, 0, "Operation cancelled.", null);
            }

            long nowAfter = clockMs.getAsLong();
            int code = response.code();

            if (code == 429) {
                long waitMs = parseRetryAfterHeaderMs(response.header("Retry-After"), nowAfter);
                setSessionCooldown(nowAfter, waitMs, "rate_limited");
                int waitSec = (int) Math.max(1L, (waitMs + 999L) / 1000L);
                return new FetchOutcome(false, Status.RATE_LIMITED, 429, waitSec,
                        "Genius rate limited (HTTP 429). Retry after " + waitSec + "s or open on Genius.", null);
            }

            if (code == 401 || code == 403) {
                return new FetchOutcome(false, Status.UNAUTHORIZED, code, 0,
                        "Genius rejected the Client Access Token. Check Spotify Plus Settings or open on Genius.", null);
            }

            if (code == 404) {
                return new FetchOutcome(false, Status.NOT_FOUND, 404, 0,
                        "Genius song record was not found; open on Genius to search manually.", null);
            }

            if (code >= 500 || !response.isSuccessful()) {
                if (code >= 500 || code == 0) {
                    setSessionCooldown(nowAfter, opts.transientCooldownMs, "transient");
                }
                return new FetchOutcome(false, Status.HTTP_ERROR, code, 0,
                        "Genius returned HTTP " + code + ". Open on Genius instead.", null);
            }

            if (response.body() == null) {
                setSessionCooldown(nowAfter, opts.transientCooldownMs, "malformed");
                return new FetchOutcome(false, Status.MALFORMED_RESPONSE, code, 0,
                        "Genius returned an empty response. Open on Genius instead.", null);
            }

            var source = response.body().source();
            if (source.request(MAX_RESPONSE_BYTES + 1L)) {
                setSessionCooldown(nowAfter, opts.transientCooldownMs, "malformed");
                return new FetchOutcome(false, Status.MALFORMED_RESPONSE, code, 0,
                        "Genius response exceeded size limit. Open on Genius instead.", null);
            }
            String bodyText = source.readUtf8();

            if (cancel != null && cancel.isCancelled()) {
                return new FetchOutcome(false, Status.CANCELLED, 0, 0, "Operation cancelled.", null);
            }

            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(bodyText);
            } catch (RuntimeException invalidJson) {
                setSessionCooldown(nowAfter, opts.transientCooldownMs, "malformed");
                return new FetchOutcome(false, Status.MALFORMED_RESPONSE, code, 0,
                        "Genius returned an invalid JSON response. Open on Genius instead.", null);
            }

            if (parsed == null || !parsed.isJsonObject()) {
                setSessionCooldown(nowAfter, opts.transientCooldownMs, "malformed");
                return new FetchOutcome(false, Status.MALFORMED_RESPONSE, code, 0,
                        "Genius returned an unexpected response shape. Open on Genius instead.", null);
            }
            JsonElement inner = parsed.getAsJsonObject().get("response");
            if (inner == null || !inner.isJsonObject()) {
                setSessionCooldown(nowAfter, opts.transientCooldownMs, "malformed");
                return new FetchOutcome(false, Status.MALFORMED_RESPONSE, code, 0,
                        "Genius returned an unexpected response shape. Open on Genius instead.", null);
            }
            return new FetchOutcome(true, Status.OK, code, 0, "", inner.getAsJsonObject());
        } catch (IOException | RuntimeException networkErr) {
            if (cancel != null && cancel.isCancelled()) {
                return new FetchOutcome(false, Status.CANCELLED, 0, 0, "Operation cancelled.", null);
            }
            setSessionCooldown(clockMs.getAsLong(), opts.transientCooldownMs, "offline");
            return new FetchOutcome(false, Status.OFFLINE, 0, 0,
                    "Could not reach Genius (offline or timeout). Open on Genius instead.", null);
        } finally {
            if (cancel != null) {
                cancel.clearCall(call);
            }
        }
    }

    static long parseRetryAfterHeaderMs(String raw, long nowMs) {
        if (raw == null || raw.isBlank()) return DEFAULT_RATE_LIMIT_COOLDOWN_MS;
        String trimmed = raw.trim();
        if (trimmed.matches("\\d+")) {
            if (trimmed.length() > 6) return MAX_RETRY_AFTER_MS;
            long seconds = Long.parseLong(trimmed);
            if (seconds <= 0L) return MIN_RETRY_AFTER_MS;
            return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, seconds * 1000L));
        }
        try {
            long epochMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli();
            long delta = epochMs - nowMs;
            return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, delta));
        } catch (RuntimeException ignored) {
            return DEFAULT_RATE_LIMIT_COOLDOWN_MS;
        }
    }

    public static ScoreResult scoreHit(SpotifyTrack track, JsonObject rawHit) {
        if (rawHit == null) {
            return new ScoreResult(null, false, 0.0, "invalid_hit");
        }
        JsonObject result = rawHit.has("result") && rawHit.get("result").isJsonObject()
                ? rawHit.getAsJsonObject("result") : rawHit;
        SongMatch song = normalizeHitSong(result);
        if (song == null || song.title().isEmpty()) {
            return new ScoreResult(null, false, 0.0, "invalid_hit");
        }
        String type = optString(rawHit, "type");
        if (!type.isEmpty() && !"song".equalsIgnoreCase(type)) {
            return new ScoreResult(song, false, 0.0, "non_song_hit");
        }
        if (META_GENIUS_ARTIST_PATTERN.matcher(song.primaryArtist()).matches()) {
            return new ScoreResult(song, false, 0.0, "meta_artist_rejected");
        }

        String trackTitle = track == null || track.title == null ? "" : track.title.trim();
        String trackPrimaryArtist = track == null ? "" : primaryArtistOf(track.artist);
        if (trackTitle.isEmpty() || trackPrimaryArtist.isEmpty()) {
            return new ScoreResult(song, false, 0.0, "missing_track_metadata");
        }

        // 1. Primary artist conservative check
        String srcArtistNorm = normalizeArtistText(trackPrimaryArtist);
        String hitPrimaryNorm = normalizeArtistText(song.primaryArtist());
        String hitArtistNamesNorm = normalizeArtistText(song.artistNames());
        String srcArtistNoThe = stripLeadingThe(srcArtistNorm);
        String hitPrimaryNoThe = stripLeadingThe(hitPrimaryNorm);

        double artistScore = 0.0;
        if (!srcArtistNorm.isEmpty() && !hitPrimaryNorm.isEmpty()) {
            if (srcArtistNorm.equals(hitPrimaryNorm)) {
                artistScore = 1.0;
            } else if (!srcArtistNoThe.isEmpty() && srcArtistNoThe.equals(hitPrimaryNoThe)) {
                artistScore = 0.96;
            } else {
                String[] parts = ARTIST_SPLIT_PATTERN.split(song.artistNames());
                String firstPart = "";
                for (String p : parts) {
                    String np = normalizeArtistText(p);
                    if (!np.isEmpty()) {
                        firstPart = np;
                        break;
                    }
                }
                if (!firstPart.isEmpty()
                        && (firstPart.equals(srcArtistNorm) || stripLeadingThe(firstPart).equals(srcArtistNoThe))) {
                    artistScore = 0.92;
                } else if (hitArtistNamesNorm.equals(srcArtistNorm)) {
                    artistScore = 0.95;
                }
            }
        }
        if (artistScore == 0.0) {
            return new ScoreResult(song, false, 0.0, "artist_mismatch");
        }

        // 2. Cover / tribute / karaoke rejection
        boolean srcIsCover = hasCoverOrTributeTag(trackTitle) || hasCoverOrTributeTag(trackPrimaryArtist);
        boolean hitIsCover = hasCoverOrTributeTag(song.title())
                || hasCoverOrTributeTag(song.fullTitle())
                || hasCoverOrTributeTag(song.primaryArtist())
                || hasCoverOrTributeTag(song.artistNames());
        if (srcIsCover != hitIsCover) {
            return new ScoreResult(song, false, 0.25, "cover_mismatch");
        }

        // 3. Recording variant & remaster conservative check
        VariantInfo srcVariant = classifyVariant(trackTitle);
        VariantInfo hitVariant = classifyVariant(song.title());
        if (!srcVariant.primaryKind().equals(hitVariant.primaryKind())) {
            boolean remasterConflict = "remastered".equals(srcVariant.primaryKind())
                    || "remastered".equals(hitVariant.primaryKind());
            return new ScoreResult(song, false, 0.4, remasterConflict ? "remaster_mismatch" : "variant_mismatch");
        }
        if ("remastered".equals(srcVariant.primaryKind())
                && srcVariant.remasterYear() != null
                && hitVariant.remasterYear() != null
                && !srcVariant.remasterYear().equals(hitVariant.remasterYear())) {
            return new ScoreResult(song, false, 0.4, "remaster_year_mismatch");
        }

        // 4. Title conservative comparison
        String srcTitleExact = normalizeTitleText(trackTitle);
        String hitTitleExact = normalizeTitleText(song.title());
        String srcTitleNoFeat = normalizeTitleText(stripFeaturing(trackTitle));
        String hitTitleNoFeat = normalizeTitleText(stripFeaturing(song.title()));
        String srcBase = normalizeTitleText(srcVariant.baseTitle().isEmpty() ? stripFeaturing(trackTitle) : srcVariant.baseTitle());
        String hitBase = normalizeTitleText(hitVariant.baseTitle().isEmpty() ? stripFeaturing(song.title()) : hitVariant.baseTitle());

        double titleScore;
        if (!srcTitleExact.isEmpty() && srcTitleExact.equals(hitTitleExact)) {
            titleScore = 1.0;
        } else if (!srcTitleNoFeat.isEmpty() && srcTitleNoFeat.equals(hitTitleNoFeat)) {
            titleScore = 0.96;
        } else if (!srcBase.isEmpty() && srcBase.equals(hitBase)
                && srcVariant.primaryKind().equals(hitVariant.primaryKind())) {
            titleScore = 0.90;
        } else {
            return new ScoreResult(song, false, 0.35, "title_mismatch");
        }

        double confidence = roundConfidence(titleScore * 0.6 + artistScore * 0.4);
        boolean accepted = confidence >= MIN_MATCH_CONFIDENCE;
        return new ScoreResult(song, accepted, confidence, accepted ? "matched" : "low_confidence");
    }

    public static ParsedAnnotations parseCommunityAnnotations(JsonArray referents, long expectedSongId, int maxAnnotations) {
        int limit = Math.max(1, Math.min(50, maxAnnotations <= 0 ? DEFAULT_MAX_ANNOTATIONS : maxAnnotations));
        if (referents == null) {
            return new ParsedAnnotations(COMMUNITY_ANNOTATIONS_LABEL, List.of(), 0);
        }

        List<Annotation> parsed = new ArrayList<>();
        int filtered = 0;

        for (JsonElement refEl : referents) {
            if (refEl == null || !refEl.isJsonObject()) continue;
            JsonObject ref = refEl.getAsJsonObject();
            long refSongId = optPositiveLong(ref, "song_id");
            if (expectedSongId > 0L && refSongId > 0L && refSongId != expectedSongId) {
                continue;
            }
            String fragment = optString(ref, "fragment");
            if (fragment.isEmpty() && ref.has("range") && ref.get("range").isJsonObject()) {
                fragment = optString(ref.getAsJsonObject("range"), "content");
            }
            String refUrl = sanitizeGeniusUrl(optString(ref, "url"));
            JsonElement annArrayEl = ref.get("annotations");
            if (annArrayEl == null || !annArrayEl.isJsonArray()) continue;

            for (JsonElement annEl : annArrayEl.getAsJsonArray()) {
                if (annEl == null || !annEl.isJsonObject()) continue;
                JsonObject ann = annEl.getAsJsonObject();
                if ("deleted".equalsIgnoreCase(optString(ann, "state"))) {
                    filtered++;
                    continue;
                }
                String body = "";
                if (ann.has("body") && ann.get("body").isJsonObject()) {
                    body = optString(ann.getAsJsonObject("body"), "plain");
                }
                if (body.isEmpty() || "?".equals(body)) {
                    filtered++;
                    continue;
                }
                int votes = optInt(ann, "votes_total", optInt(ann, "votes", 0));
                if (votes <= NEGATIVE_VOTE_CUTOFF) {
                    filtered++;
                    continue;
                }

                List<String> authors = new ArrayList<>();
                JsonElement authorsEl = ann.get("authors");
                if (authorsEl != null && authorsEl.isJsonArray()) {
                    for (JsonElement aEl : authorsEl.getAsJsonArray()) {
                        if (!aEl.isJsonObject()) continue;
                        JsonElement uEl = aEl.getAsJsonObject().get("user");
                        if (uEl != null && uEl.isJsonObject()) {
                            JsonObject user = uEl.getAsJsonObject();
                            String name = optString(user, "name");
                            if (name.isEmpty()) name = optString(user, "login");
                            if (!name.isEmpty()) {
                                authors.add(name);
                                if (authors.size() >= 3) break;
                            }
                        }
                    }
                }

                String id = optString(ann, "id");
                if (id.isEmpty()) {
                    String refId = optString(ref, "id");
                    id = (refId.isEmpty() ? "ref" : refId) + "-" + parsed.size();
                }
                String annUrl = sanitizeGeniusUrl(optString(ann, "url"));
                if (annUrl.isEmpty()) annUrl = refUrl;

                parsed.add(new Annotation(
                        id,
                        fragment,
                        body,
                        votes,
                        Collections.unmodifiableList(authors),
                        annUrl,
                        COMMUNITY_ANNOTATIONS_LABEL
                ));
            }
        }

        parsed.sort((a, b) -> Integer.compare(b.votes(), a.votes()));
        List<Annotation> bounded = parsed.size() > limit
                ? new ArrayList<>(parsed.subList(0, limit))
                : parsed;
        return new ParsedAnnotations(COMMUNITY_ANNOTATIONS_LABEL, Collections.unmodifiableList(bounded), filtered);
    }

    private static SongMatch normalizeHitSong(JsonObject rawSong) {
        if (rawSong == null) return null;
        long id = optPositiveLong(rawSong, "id");
        if (id <= 0L) return null;
        String title = optString(rawSong, "title");
        if (title.isEmpty()) title = optString(rawSong, "title_with_featured");
        String fullTitle = optString(rawSong, "full_title");
        if (fullTitle.isEmpty()) fullTitle = title;
        String primaryArtist = "";
        if (rawSong.has("primary_artist") && rawSong.get("primary_artist").isJsonObject()) {
            primaryArtist = optString(rawSong.getAsJsonObject("primary_artist"), "name");
        }
        String artistNames = optString(rawSong, "artist_names");
        if (artistNames.isEmpty()) artistNames = primaryArtist;
        String safeUrl = sanitizeGeniusUrl(optString(rawSong, "url"));
        if (safeUrl.isEmpty()) safeUrl = WEB_BASE_URL + "/songs/" + id;
        String path = optString(rawSong, "path");
        if (!path.startsWith("/")) {
            HttpUrl parsed = HttpUrl.parse(safeUrl);
            path = parsed != null ? parsed.encodedPath() : "/songs/" + id;
        }
        String releaseDate = optString(rawSong, "release_date_for_display");
        if (releaseDate.isEmpty()) releaseDate = optString(rawSong, "release_date");
        return new SongMatch(id, title, fullTitle, primaryArtist, artistNames, safeUrl, path, releaseDate);
    }

    private static String extractPlainDescription(JsonObject rawSong) {
        if (rawSong == null || !rawSong.has("description") || !rawSong.get("description").isJsonObject()) {
            return "";
        }
        String plain = optString(rawSong.getAsJsonObject("description"), "plain");
        if (plain.isEmpty() || "?".equals(plain)) return "";
        return plain;
    }

    private static VariantInfo classifyVariant(String rawTitle) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        String base = stripFeaturing(title);
        StringBuilder suffixTags = new StringBuilder();

        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 4) {
            changed = false;
            Matcher paren = TRAILING_PARENS_PATTERN.matcher(base);
            if (paren.find()) {
                String tag = paren.group(1);
                if (detectVariantKind(tag) != null) {
                    suffixTags.append(' ').append(tag);
                    base = base.substring(0, paren.start()).trim();
                    changed = true;
                    continue;
                }
            }
            Matcher dash = TRAILING_DASH_PATTERN.matcher(base);
            if (dash.find()) {
                String tag = dash.group(1);
                if (detectVariantKind(tag) != null) {
                    suffixTags.append(' ').append(tag);
                    base = base.substring(0, dash.start()).trim();
                    changed = true;
                }
            }
        }

        String tagText = suffixTags.toString().trim();
        String kind = detectVariantKind(tagText);
        Integer remasterYear = null;
        if ("remastered".equals(kind)) {
            Matcher ym = REMASTER_YEAR_PATTERN.matcher(tagText);
            if (ym.find()) {
                remasterYear = Integer.valueOf(ym.group(1));
            }
        }
        return new VariantInfo(kind == null ? "studio" : kind, base, remasterYear);
    }

    private static String detectVariantKind(String text) {
        if (text == null || text.isBlank()) return null;
        if (VARIANT_LIVE_PATTERN.matcher(text).find()) return "live";
        if (VARIANT_REMIX_PATTERN.matcher(text).find()) return "remix";
        if (VARIANT_REMASTER_PATTERN.matcher(text).find()) return "remastered";
        if (VARIANT_ACOUSTIC_PATTERN.matcher(text).find()) return "acoustic";
        if (VARIANT_INSTRUMENTAL_PATTERN.matcher(text).find()) return "instrumental";
        if (VARIANT_DEMO_PATTERN.matcher(text).find()) return "demo";
        if (VARIANT_SPED_UP_PATTERN.matcher(text).find()) return "sped_up";
        if (VARIANT_SLOWED_PATTERN.matcher(text).find()) return "slowed";
        if (VARIANT_RADIO_PATTERN.matcher(text).find()) return "radio_edit";
        if (VARIANT_EXTENDED_PATTERN.matcher(text).find()) return "extended";
        if (VARIANT_ORCHESTRAL_PATTERN.matcher(text).find()) return "orchestral";
        return null;
    }

    private static boolean hasCoverOrTributeTag(String text) {
        return text != null && COVER_OR_TRIBUTE_PATTERN.matcher(text).find();
    }

    private static String stripFeaturing(String raw) {
        if (raw == null) return "";
        return FEAT_SEGMENT_PATTERN.matcher(raw).replaceAll("").trim();
    }

    private static String normalizeText(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String nfd = Normalizer.normalize(raw, Normalizer.Form.NFD);
        String noDiacritics = DIACRITICS_PATTERN.matcher(nfd).replaceAll("");
        String lower = noDiacritics.toLowerCase(Locale.ROOT);
        String noPunct = PUNCT_STRIP_PATTERN.matcher(lower).replaceAll(" ");
        return MULTI_SPACE_PATTERN.matcher(noPunct).replaceAll(" ").trim();
    }

    private static String normalizeTitleText(String raw) {
        return normalizeText(raw);
    }

    private static String normalizeArtistText(String raw) {
        return normalizeText(raw);
    }

    private static String stripLeadingThe(String normalized) {
        if (normalized == null) return "";
        return normalized.replaceFirst("^the\\s+", "").trim();
    }

    static String primaryArtistOf(String artistField) {
        if (artistField == null || artistField.isBlank()) return "";
        String[] parts = artistField.split("[,;]");
        return parts.length > 0 ? parts[0].trim() : artistField.trim();
    }

    private static String slugPathToQuery(String path) {
        if (path == null) return "";
        return path.replaceFirst("^/+", "")
                .replaceAll("(?i)-lyrics$", "")
                .replaceAll("[-_]+", " ")
                .trim();
    }

    private static double roundConfidence(double score) {
        double clamped = Math.max(0.0, Math.min(1.0, score));
        return Math.round(clamped * 100.0) / 100.0;
    }

    private static FindResult unmatchedFind(
            Status status, String reason, String message, double confidence,
            String matchSource, List<MatchCandidate> candidates, String fallbackUrl, int retryAfterSeconds
    ) {
        return new FindResult(false, false, status, reason, message, null,
                roundConfidence(confidence), matchSource, candidates, fallbackUrl, false, retryAfterSeconds);
    }

    private static MeaningResult meaningFailure(
            Status status, String reason, String message, SongMatch song, double confidence,
            String matchSource, List<MatchCandidate> candidates, String fallbackUrl, int retryAfterSeconds
    ) {
        return new MeaningResult(false, status, reason, message, song, roundConfidence(confidence),
                matchSource, candidates, "", List.of(), 0,
                COMMUNITY_ANNOTATIONS_LABEL, ATTRIBUTION, fallbackUrl, false, retryAfterSeconds);
    }

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) return "";
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return "";
        try {
            return el.getAsString().trim();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static long optPositiveLong(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) return 0L;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return 0L;
        try {
            long val = el.getAsLong();
            return val > 0L ? val : 0L;
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            return el.getAsInt();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
