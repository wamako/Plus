package com.lenerd46.spotifyplus.hooks;

import android.content.SharedPreferences;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.hooks.TimedLyricsParser.Format;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Provider-independent HTTPS client for user-configured authorized external lyrics services.
 * Implements Checkpoint 6F: v1 health/lookup contract, strict validation, isolated networking,
 * bounded in-memory caching, and circuit breaking.
 */
public final class ExternalLyricsProvider {
    public static final String PREF_ENABLED = "lyrics_external_enabled";
    public static final String PREF_ENDPOINT = "lyrics_external_endpoint";
    public static final String PREF_DISPLAY_NAME = "lyrics_external_name";
    public static final String AUTH_PREFS_NAME = ExternalLyricsCredentialStore.AUTH_PREFS_NAME;
    public static final String PREF_AUTH_MODE = "lyrics_external_auth_mode";
    public static final String AUTH_MODE_NONE = "none";
    public static final String AUTH_MODE_BEARER = "bearer";
    public static final String SOURCE_NAME = "External provider";

    static final int SCHEMA_VERSION = 1;
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    static final int MAX_CACHE_ENTRIES = 100;
    static final long MAX_CACHE_TTL_MS = 86_400_000L;
    static final long CIRCUIT_OPEN_MS = 5 * 60_000L;
    static final int CIRCUIT_FAILURE_THRESHOLD = 2;
    private static final MediaType JSON_MEDIA = MediaType.get("application/json; charset=utf-8");
    private static final Set<String> ISO_LANGUAGES = Set.of(Locale.getISOLanguages());

    private static final OkHttpClient ISOLATED_CLIENT = new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .proxy(java.net.Proxy.NO_PROXY)
            .retryOnConnectionFailure(false)
            .dns(host -> publicAddresses(okhttp3.Dns.SYSTEM.lookup(host)))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build();

    public enum Status {
        HIT, MISS, MISSING_IDENTITY, MISMATCH, AMBIGUOUS, INVALID, UNSUPPORTED,
        DENIED, RESTRICTED, QUOTA, RATE_LIMITED, TRANSIENT, PROTOCOL, DISABLED, CIRCUIT_OPEN;

        public String userMessage(String providerLabel) {
            String name = providerLabel == null || providerLabel.isBlank() ? SOURCE_NAME : providerLabel;
            return switch (this) {
                case HIT -> "";
                case DISABLED -> name + " is disabled.";
                case CIRCUIT_OPEN -> name + " is temporarily paused after repeated errors.";
                case MISS -> "No matching " + name + " lyrics for this recording.";
                case MISSING_IDENTITY -> name + " needs a title, artist, album and duration to match.";
                case MISMATCH -> name + " returned a different recording.";
                case AMBIGUOUS -> name + " returned multiple plausible recordings.";
                case INVALID -> name + " returned invalid lyric data.";
                case UNSUPPORTED -> name + " returned an unsupported schema or format.";
                case DENIED -> name + " denied access.";
                case RESTRICTED -> name + " content is restricted.";
                case QUOTA -> name + " quota is exhausted.";
                case RATE_LIMITED -> name + " is rate-limited. Try again later.";
                case TRANSIENT -> name + " is temporarily unavailable. Try again.";
                case PROTOCOL -> name + " returned an unexpected response.";
                default -> throw new AssertionError(this);
            };
        }

    }

    public record HealthResult(boolean ok, Status status, String providerName, String message) {}

    public record Candidate(String versionId, String title, String artist, String album,
                            long durationMs, String spotifyTrackId, String format, String timingPrecision) {}

    public record LookupResult(Status status, String providerName, String versionId, JsonObject lyrics,
                               String attributionUrl, List<Candidate> candidates, boolean fromCache) {
        LookupResult(Status status) {
            this(status, null, null, null, null, List.of(), false);
        }
    }

    private record CacheKey(String endpoint, String trackId, String title, String artist, String album,
                            long duration, String versionId, String language, String label,
                            String authMode, String credentialRevision, int schema) {}

    public static String scope(SharedPreferences prefs) {
        String endpoint = normalizeEndpointKey(prefs.getString(PREF_ENDPOINT, ""));
        return java.util.UUID.nameUUIDFromBytes(endpoint.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static boolean validVersion(String version) {
        return version != null && version.matches("[a-zA-Z0-9_:.~-]{1,128}");
    }
    private record CachedEntry(LookupResult result, long expiresAtMs) {}
    private record BreakerState(int consecutiveFailures, long openUntilMs) {}

    private final LongSupplier clock;
    private final OkHttpClient client;
    private final boolean allowTestLoopbackHttp;

    private final Map<CacheKey, CachedEntry> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHE_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CacheKey, CachedEntry> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });
    private final Map<String, BreakerState> breakers = new ConcurrentHashMap<>();
    private final Map<String, Status> lastNetworkByEndpoint = new ConcurrentHashMap<>();

    public static final ExternalLyricsProvider SHARED = new ExternalLyricsProvider(android.os.SystemClock::elapsedRealtime, ISOLATED_CLIENT, false);

    private final ExternalLyricsCredentialStore credentials;
    private volatile SharedPreferences credentialPrefs;

    public static void initializeCredentials(android.content.Context context) {
        SHARED.credentials.usePrivateDirectory(context.getNoBackupFilesDir().toPath());
        SHARED.credentialPrefs = ExternalLyricsCredentialStore.authPrefs(context);
    }

    ExternalLyricsProvider(LongSupplier clock, OkHttpClient client, boolean allowTestLoopbackHttp) {
        this(clock, client, allowTestLoopbackHttp, ExternalLyricsCredentialStore.SHARED, null);
    }

    ExternalLyricsProvider(LongSupplier clock, OkHttpClient client, boolean allowTestLoopbackHttp,
                           ExternalLyricsCredentialStore credentials, SharedPreferences credentialPrefs) {
        this.credentials = credentials;
        this.credentialPrefs = credentialPrefs;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.client = client == null ? ISOLATED_CLIENT : client;
        this.allowTestLoopbackHttp = allowTestLoopbackHttp;
    }

    public static OkHttpClient defaultClient() {
        return ISOLATED_CLIENT;
    }

    public static void clearConfiguration(SharedPreferences prefs) {
        clearConfiguration(prefs, SHARED.credentialPrefs);
    }

    public static void clearConfiguration(SharedPreferences prefs, SharedPreferences authPrefs) {
        if (prefs != null) {
            prefs.edit()
                    .remove(PREF_ENABLED)
                    .remove(PREF_ENDPOINT)
                    .remove(PREF_DISPLAY_NAME)
                    .remove(PREF_AUTH_MODE)
                    .apply();
        }
        ExternalLyricsCredentialStore.SHARED.clearCredential(authPrefs);
        SHARED.clearCache();
    }

    private volatile long generation;

    public synchronized void clearCache() {
        generation++;
        cache.clear();
        breakers.clear();
        lastNetworkByEndpoint.clear();
    }

    public Status lastStatus(String endpoint) {
        return lastNetworkByEndpoint.get(normalizeEndpointKey(endpoint));
    }

    public long breakerRemainingMs(String endpoint) {
        BreakerState state = breakers.get(normalizeEndpointKey(endpoint));
        if (state == null) return 0;
        long remaining = state.openUntilMs - clock.getAsLong();
        return Math.max(0, remaining);
    }

    /**
     * Validates an external provider base URL.
     * Production requires HTTPS and rejects embedded credentials, queries, fragments, and local/private hosts.
     */
    public static HttpUrl validateEndpoint(String raw, boolean allowTestLoopbackHttp) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 512 || !trimmed.matches("https?://[^/]+(?:/[A-Za-z0-9._~-]+)*/?")
                || trimmed.contains("@") || trimmed.contains("\\") || trimmed.matches(".*/\\.{1,2}(/.*)?")) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isISOControl(trimmed.charAt(i))) return null;
        }
        HttpUrl parsed = HttpUrl.parse(trimmed);
        if (parsed == null) return null;
        if (!parsed.username().isEmpty() || !parsed.password().isEmpty()) return null;
        if (parsed.query() != null || parsed.fragment() != null) return null;
        String scheme = parsed.scheme().toLowerCase(Locale.ROOT);
        String host = parsed.host().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) return null;

        if ("https".equals(scheme)) {
            if (!allowTestLoopbackHttp && isDisallowedLocalOrPrivateHost(host)) return null;
        } else if (allowTestLoopbackHttp && "http".equals(scheme)) {
            if (!isLoopbackHost(host)) return null;
        } else {
            return null;
        }

        HttpUrl.Builder clean = parsed.newBuilder();
        List<String> segments = parsed.pathSegments();
        if (!segments.isEmpty() && segments.get(segments.size() - 1).isEmpty()) {
            clean.removePathSegment(segments.size() - 1);
        }
        return clean.build();
    }

    private static boolean isLoopbackHost(String host) {
        return "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host) || "[::1]".equals(host);
    }

    private static boolean isDisallowedLocalOrPrivateHost(String host) {
        if (host.endsWith(".") || host.endsWith(".local") || host.endsWith(".internal")
                || host.endsWith(".localhost") || host.endsWith(".home.arpa")) return true;
        if (!host.contains(":") && !host.matches("[0-9.]+")) {
            return !host.contains(".") || host.matches("(?i)(?:0x[0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+))*");
        }
        if (!host.contains(":") && !host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")) return true;
        try {
            return !publicAddress(InetAddress.getByName(host));
        } catch (java.net.UnknownHostException invalid) {
            return true;
        }
    }

    // Validate the exact answers OkHttp connects to, including mixed public/private DNS replies.
    static List<InetAddress> publicAddresses(List<InetAddress> answers) throws java.net.UnknownHostException {
        if (answers.isEmpty() || !answers.stream().allMatch(ExternalLyricsProvider::publicAddress))
            throw new java.net.UnknownHostException("Non-public lyrics endpoint");
        return answers;
    }

    private static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255, b = bytes[1] & 255;
        if (bytes.length == 16) return (a & 0xe0) == 0x20 && !(a == 0x20 && b == 2);
        return a > 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 198 && (b == 18 || b == 19)) && !(a == 192 && b == 0);
    }

    static String normalizeEndpointKey(String endpoint) {
        if (endpoint == null) return "";
        HttpUrl url = HttpUrl.parse(endpoint.trim());
        if (url == null) return endpoint.trim();
        return url.toString().replaceFirst("/$", "");
    }

    public static String resolveDisplayName(SharedPreferences prefs, String responseProviderName) {
        String custom = prefs == null ? "" : prefs.getString(PREF_DISPLAY_NAME, "");
        String sanitizedCustom = sanitizeLabel(custom, 48);
        if (!sanitizedCustom.isEmpty()) return sanitizedCustom;
        String sanitizedResp = sanitizeLabel(responseProviderName, 48);
        return sanitizedResp.isEmpty() ? SOURCE_NAME : sanitizedResp;
    }

    static String sanitizeLabel(String raw, int maxLen) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c) && Character.getType(c) != Character.FORMAT) sb.append(c);
        }
        return sb.toString().trim();
    }

    public static String validateAttributionUrl(String raw) {
        if (raw == null) return null;
        HttpUrl parsed = validateEndpoint(raw, false);
        return parsed == null ? null : parsed.toString();
    }

    /** Metadata-free health check (`GET /v1/health`). */
    private static String credentialRevision(String mode, SharedPreferences prefs) {
        return AUTH_MODE_BEARER.equals(mode) && prefs != null
                ? prefs.getString(ExternalLyricsCredentialStore.PREF_REVISION, "") : "";
    }

    HealthResult checkConfiguredHealth(SharedPreferences prefs, LyricsSession session) {
        long started = generation;
        if (!prefs.getBoolean(PREF_ENABLED, false))
            return new HealthResult(false, Status.DISABLED, null, "Enable the provider before testing.");
        String ep = prefs.getString(PREF_ENDPOINT, "");
        String mode = prefs.getString(PREF_AUTH_MODE, AUTH_MODE_NONE);
        String token = null;
        if (!AUTH_MODE_NONE.equals(mode)) {
            if (AUTH_MODE_BEARER.equals(mode))
                token = credentials.loadCredential(credentialPrefs, normalizeEndpointKey(ep));
            if (token == null)
                return new HealthResult(false, Status.DENIED, null, "API key missing or unavailable. Save a key first.");
        }
        if (started != generation) throw new CancellationException();
        HealthResult result = checkHealth(ep, token, session);
        if (started != generation) throw new CancellationException();
        return result;
    }

    public HealthResult checkHealth(String rawEndpoint, LyricsSession session) {
        return checkHealth(rawEndpoint, null, session);
    }

    /** Metadata-free health check (`GET /v1/health`) with optional bearer token. */
    public HealthResult checkHealth(String rawEndpoint, String bearerToken, LyricsSession session) {
        HttpUrl base = validateEndpoint(rawEndpoint, allowTestLoopbackHttp);
        if (base == null) {
            return new HealthResult(false, Status.INVALID, null, "Invalid or unsafe HTTPS endpoint.");
        }
        HttpUrl url = base.newBuilder().addPathSegment("v1").addPathSegment("health").build();
        Request.Builder req = new Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json");
        attachOptionalAuth(req, bearerToken);


        try (Response response = execute(req.build(), session)) {
            int code = response.code();
            if (code == 401) return new HealthResult(false, Status.DENIED, null,
                    bearerToken == null ? "API key required." : "API key rejected.");
            if (code == 403) return new HealthResult(false, Status.DENIED, null, "Access forbidden.");
            if (code == 402) return new HealthResult(false, Status.QUOTA, null, Status.QUOTA.userMessage(SOURCE_NAME));
            if (code == 451) return new HealthResult(false, Status.RESTRICTED, null, Status.RESTRICTED.userMessage(SOURCE_NAME));
            if (code == 429) return new HealthResult(false, Status.RATE_LIMITED, null, Status.RATE_LIMITED.userMessage(SOURCE_NAME));
            if (code == 408 || code >= 500) return new HealthResult(false, Status.TRANSIENT, null, Status.TRANSIENT.userMessage(SOURCE_NAME));
            if (code != 200) return new HealthResult(false, Status.PROTOCOL, null, "Unexpected HTTP " + code);

            String body = readBoundedBody(response.body());
            JsonObject obj = parseStrictObject(body);
            if (obj == null) return new HealthResult(false, Status.INVALID, null, "Invalid health JSON.");
            long schema = integerField(obj, "schemaVersion", -1);
            if (schema != SCHEMA_VERSION) return new HealthResult(false, Status.UNSUPPORTED, null, "Unsupported schemaVersion.");
            String status = stringField(obj, "status");
            String name = sanitizeLabel(stringField(obj, "providerName"), 64);
            if (!"ok".equalsIgnoreCase(status)) {
                Status error = parseOutcome(status);
                if (error == null || error == Status.HIT) error = Status.PROTOCOL;
                return new HealthResult(false, error, name, error.userMessage(SOURCE_NAME));
            }
            return new HealthResult(true, Status.HIT, name, "Connected" + (name.isEmpty() ? "" : " (" + name + ")"));
        } catch (CancellationException ce) {
            throw ce;
        } catch (IOException io) {
            return new HealthResult(false, Status.TRANSIENT, null, "Connection failed.");
        }
    }

    /** Looks up lyrics via `POST /v1/lyrics/lookup` with strict validation, matching, caching, and circuit breaking. */
    public LookupResult lookup(SharedPreferences prefs,
                               SpotifyTrack track, long durationMs,
                               String requestedTranslationLanguage, LyricsSession session) {
        return lookup(prefs, credentialPrefs, track, durationMs, requestedTranslationLanguage, session);
    }

    public LookupResult lookup(SharedPreferences prefs, SharedPreferences authPrefs,
                               SpotifyTrack track, long durationMs,
                               String requestedTranslationLanguage, LyricsSession session) {
        String trackId = track == null ? null : extractSpotifyId(track.uri);
        String version = prefs == null || trackId == null ? "" : LyricsVersions.externalPin(prefs, trackId);
        return lookupVersion(prefs, authPrefs, track, durationMs, requestedTranslationLanguage, session, version);
    }

    LookupResult lookupVersion(SharedPreferences prefs, SpotifyTrack track, long durationMs,
                               String requestedTranslationLanguage, LyricsSession session, String version) {
        return lookupVersion(prefs, credentialPrefs, track, durationMs, requestedTranslationLanguage, session, version);
    }

    LookupResult lookupVersion(SharedPreferences prefs, SharedPreferences authPrefs,
                               SpotifyTrack track, long durationMs,
                               String requestedTranslationLanguage, LyricsSession session, String version) {
        return fetch(prefs, authPrefs, track, durationMs, requestedTranslationLanguage, session, version, false);
    }

    LookupResult compareVersions(SharedPreferences prefs, SpotifyTrack track, long durationMs,
                                 String target, LyricsSession session) {
        return fetch(prefs, credentialPrefs, track, durationMs, target, session, "", true);
    }

    private LookupResult fetch(SharedPreferences prefs, SharedPreferences authPrefs, SpotifyTrack track,
                               long durationMs, String requestedTranslationLanguage, LyricsSession session,
                               String version, boolean compare) {
        long started = generation;
        if (session != null) session.check();
        if (!version.isEmpty() && !validVersion(version)) return new LookupResult(Status.INVALID);
        if (prefs == null || !prefs.getBoolean(PREF_ENABLED, false)) {
            return new LookupResult(Status.DISABLED);
        }
        String rawEndpoint = prefs.getString(PREF_ENDPOINT, "");
        HttpUrl base = validateEndpoint(rawEndpoint, allowTestLoopbackHttp);
        if (base == null) return new LookupResult(Status.INVALID);

        if (track == null || durationMs <= 0 || durationMs > 86_400_000L
                || !validRecordingField(track.title) || !validRecordingField(track.artist)
                || !validRecordingField(track.album)) {
            return new LookupResult(Status.MISSING_IDENTITY);
        }

        String endpointKey = normalizeEndpointKey(base.toString());
        String authMode = prefs.getString(PREF_AUTH_MODE, AUTH_MODE_NONE);
        if (!AUTH_MODE_NONE.equals(authMode) && !AUTH_MODE_BEARER.equals(authMode))
            return new LookupResult(Status.DENIED);
        String revision = credentialRevision(authMode, authPrefs);
        String bearerToken = null;
        if (AUTH_MODE_BEARER.equals(authMode)) {
            bearerToken = credentials.loadCredential(authPrefs, endpointKey);
            if (bearerToken == null || bearerToken.isEmpty()) {
                return new LookupResult(Status.DENIED);
            }
        }
        if (breakerRemainingMs(endpointKey) > 0) {
            return new LookupResult(Status.CIRCUIT_OPEN);
        }

        String trackId = extractSpotifyId(track.uri);
        if (trackId == null) return new LookupResult(Status.MISSING_IDENTITY);
        if (session != null && !session.id.isEmpty() && !session.id.equals(trackId)) throw new CancellationException();
        String targetLang = normalizeLanguageTag(requestedTranslationLanguage);
        String displayNameOverride = sanitizeLabel(prefs.getString(PREF_DISPLAY_NAME, ""), 48);
        CacheKey cacheKey = new CacheKey(endpointKey, trackId, track.title, track.artist, track.album, durationMs,
                version, targetLang, displayNameOverride, authMode, revision, SCHEMA_VERSION);
        Runnable check = () -> {
            if (session != null) session.check();
            if (started != generation || !prefs.getBoolean(PREF_ENABLED, false)
                    || !revision.equals(credentialRevision(authMode, authPrefs))
                    || !authMode.equals(prefs.getString(PREF_AUTH_MODE, AUTH_MODE_NONE))
                    || !rawEndpoint.equals(prefs.getString(PREF_ENDPOINT, ""))) throw new CancellationException();
        };
        check.run();
        CachedEntry cached = compare ? null : cache.get(cacheKey);
        if (cached != null && cached.expiresAtMs > clock.getAsLong()) {
            var copy = copyHit(cached.result, true);
            check.run();
            return copy;
        }

        JsonObject reqJson = new JsonObject();
        reqJson.addProperty("schemaVersion", SCHEMA_VERSION);
        reqJson.addProperty("spotifyTrackId", trackId);
        if (!version.isEmpty()) reqJson.addProperty("versionId", version);
        reqJson.addProperty("title", track.title.trim());
        reqJson.addProperty("artist", track.artist.trim());
        reqJson.addProperty("album", track.album.trim());
        reqJson.addProperty("durationMs", durationMs);
        if (!targetLang.isEmpty()) reqJson.addProperty("translationLanguage", targetLang);

        HttpUrl url = base.newBuilder().addPathSegment("v1").addPathSegment("lyrics").addPathSegment("lookup").build();
        Request.Builder req = new Request.Builder()
                .url(url)
                .post(RequestBody.create(reqJson.toString(), JSON_MEDIA))
                .header("Accept", "application/json");
        if (compare) req.header("X-Plus-Lyrics-Compare", "1");
        attachOptionalAuth(req, bearerToken);
        check.run();

        LookupResult result;
        try (Response response = execute(req.build(), session)) {
            if (session != null) session.check();
            result = processLookupResponse(response, track, trackId, durationMs, targetLang, displayNameOverride);
        } catch (CancellationException ce) {
            throw ce;
        } catch (IOException io) {
            result = new LookupResult(Status.TRANSIENT);
        }

        if (result.status == Status.HIT) result.lyrics.addProperty("ExternalScope", scope(prefs));
        if (result.status == Status.HIT && !version.isEmpty() && !version.equals(result.versionId))
            result = new LookupResult(Status.MISMATCH);
        synchronized (LyricsSession.class) {
            synchronized (this) {
                check.run();
                lastNetworkByEndpoint.put(endpointKey, result.status);
                updateBreaker(endpointKey, result.status);
                if (result.status == Status.HIT) {
                    long ttl = extractApprovedTtlMs(result.lyrics);
                    if (!compare && ttl > 0) cache.put(cacheKey, new CachedEntry(copyHit(result, false), clock.getAsLong() + ttl));
                }
            }
        }
        return result;
    }

    private static LookupResult copyHit(LookupResult hit, boolean cached) {
        return new LookupResult(Status.HIT, hit.providerName, hit.versionId, hit.lyrics.deepCopy(),
                hit.attributionUrl, List.copyOf(hit.candidates), cached);
    }

    private static long extractApprovedTtlMs(JsonObject lyrics) {
        if (lyrics != null && lyrics.has("_externalCacheTtlMs")) {
            long ttl = lyrics.get("_externalCacheTtlMs").getAsLong();
            lyrics.remove("_externalCacheTtlMs");
            return Math.min(Math.max(ttl, 0L), MAX_CACHE_TTL_MS);
        }
        return 0L;
    }

    private void updateBreaker(String endpointKey, Status status) {
        if (status == Status.HIT || status == Status.MISS || status == Status.MISMATCH || status == Status.AMBIGUOUS) {
            breakers.remove(endpointKey);
            return;
        }
        if (status == Status.TRANSIENT || status == Status.RATE_LIMITED || status == Status.PROTOCOL) {
            breakers.compute(endpointKey, (k, prev) -> {
                int count = (prev == null ? 0 : prev.consecutiveFailures) + 1;
                long openUntil = count >= CIRCUIT_FAILURE_THRESHOLD ? clock.getAsLong() + CIRCUIT_OPEN_MS : 0L;
                return new BreakerState(count, openUntil);
            });
        }
    }

    private LookupResult processLookupResponse(Response response, SpotifyTrack track, String trackId,
                                               long durationMs, String targetLang, String displayNameOverride) throws IOException {
        int code = response.code();
        if (code == 401 || code == 403) return new LookupResult(Status.DENIED);
        if (code == 300) return new LookupResult(Status.AMBIGUOUS);
        if (code == 402) return new LookupResult(Status.QUOTA);
        if (code == 404) return new LookupResult(Status.MISS);
        if (code == 415) return new LookupResult(Status.UNSUPPORTED);
        if (code == 429) return new LookupResult(Status.RATE_LIMITED);
        if (code == 451) return new LookupResult(Status.RESTRICTED);
        if (code == 400 || code == 422) return new LookupResult(Status.INVALID);
        if (code == 408 || code >= 500) return new LookupResult(Status.TRANSIENT);
        if (code != 200) return new LookupResult(Status.PROTOCOL);

        String body = readBoundedBody(response.body());
        if (body == null) return new LookupResult(Status.INVALID);
        JsonObject obj = parseStrictObject(body);
        if (obj == null) return new LookupResult(Status.INVALID);

        long schema = integerField(obj, "schemaVersion", -1);
        if (schema != SCHEMA_VERSION) return new LookupResult(Status.UNSUPPORTED);

        Status appStatus = parseOutcome(stringField(obj, "outcome"));
        if (appStatus == null) return new LookupResult(Status.UNSUPPORTED);

        String providerName = !displayNameOverride.isEmpty()
                ? displayNameOverride
                : sanitizeLabel(stringField(obj, "providerName"), 48);
        if (providerName.isEmpty()) providerName = SOURCE_NAME;
        String versionId = stringField(obj, "versionId");
        String attributionUrl = validateAttributionUrl(stringField(obj, "attributionUrl"));

        if (obj.has("candidates") && (!obj.get("candidates").isJsonArray()
                || obj.getAsJsonArray("candidates").size() > 20)) return new LookupResult(Status.INVALID);
        List<Candidate> candidates = parseCandidates(obj.get("candidates"));
        if (obj.has("candidates") && candidates.size() != obj.getAsJsonArray("candidates").size())
            return new LookupResult(Status.INVALID);
        if (appStatus == Status.AMBIGUOUS || (appStatus == Status.HIT && candidates.size() > 1)) {
            return new LookupResult(Status.AMBIGUOUS, providerName, versionId, null, attributionUrl, candidates, false);
        }
        if (appStatus != Status.HIT) {
            return new LookupResult(appStatus, providerName, versionId, null, attributionUrl, candidates, false);
        }

        if (!validVersion(versionId) || obj.has("attributionUrl") && attributionUrl == null)
            return new LookupResult(Status.INVALID);
        if (!candidates.isEmpty() && !versionId.equals(candidates.get(0).versionId)) return new LookupResult(Status.AMBIGUOUS);
        if (obj.has("alternatives")) {
            if (!candidates.isEmpty() || !obj.get("alternatives").isJsonArray()
                    || obj.getAsJsonArray("alternatives").size() > 20) return new LookupResult(Status.INVALID);
            candidates = parseCandidates(obj.get("alternatives"));
            if (candidates.size() != obj.getAsJsonArray("alternatives").size()
                    || candidates.stream().anyMatch(item -> versionId.equals(item.versionId)))
                return new LookupResult(Status.INVALID);
        }
        // Validate recording metadata
        JsonObject rec = obj.has("recording") && obj.get("recording").isJsonObject()
                ? obj.getAsJsonObject("recording") : null;
        if (rec == null || !matchesRecording(rec, track, trackId, durationMs)) {
            return new LookupResult(Status.MISMATCH, providerName, versionId, null, attributionUrl, candidates, false);
        }

        String format = stringField(obj, "format").toLowerCase(Locale.ROOT);
        String content = stringField(obj, "content");
        if (content.isEmpty()) return new LookupResult(Status.INVALID);

        JsonObject parsedLyrics;
        try { parsedLyrics = parseLyricsContent(format, content, durationMs, providerName, trackId); }
        catch (IllegalArgumentException malformed) { return new LookupResult(Status.INVALID); }
        if (parsedLyrics == null) return new LookupResult(Status.UNSUPPORTED);
        if (obj.has("timingPrecision")) {
            String precision = switch (stringField(parsedLyrics, "Type")) {
                case "Line" -> "line";
                case "Syllable" -> "word";
                default -> "plain";
            };
            if (!precision.equals(stringField(obj, "timingPrecision"))) return new LookupResult(Status.INVALID);
        }

        String credit = sanitizeLabel(stringField(obj, "providerName"), 64);
        if (!credit.isEmpty() && !credit.equals(providerName)) parsedLyrics.addProperty("UpstreamSource", credit);
        parsedLyrics.addProperty("ExternalDurationMs", integerField(rec, "durationMs", 0));
        parsedLyrics.addProperty("ExternalIdMatch", rec.has("spotifyTrackId"));
        if (attributionUrl != null) parsedLyrics.addProperty("AttributionUrl", attributionUrl);
        if (!versionId.isEmpty()) parsedLyrics.addProperty("ExternalVersionId", versionId);
        String origLang = normalizeLanguageTag(stringField(obj, "originalLanguage"));
        if (!origLang.isEmpty()) parsedLyrics.addProperty("Language", origLang);

        // Optional explicitly-tagged translation enrichment (never guess language tags)
        if (!targetLang.isEmpty() && obj.has("translations") && obj.get("translations").isJsonArray()) {
            attachTranslation(parsedLyrics, obj.getAsJsonArray("translations"), targetLang, durationMs, providerName);
        }

        if (obj.has("romanization") && obj.get("romanization").isJsonObject())
            attachAuxiliary(parsedLyrics, obj.getAsJsonObject("romanization"), "", durationMs, providerName);
        if (parsedLyrics.toString().getBytes(StandardCharsets.UTF_8).length > MAX_RESPONSE_BYTES)
            return new LookupResult(Status.INVALID);
        long cacheTtlSeconds = integerField(obj, "cacheTtlSeconds", 0);
        if (cacheTtlSeconds > 0) {
            parsedLyrics.addProperty("_externalCacheTtlMs", Math.min(cacheTtlSeconds, MAX_CACHE_TTL_MS / 1000L) * 1000L);
        }

        return new LookupResult(Status.HIT, providerName, versionId, parsedLyrics, attributionUrl, candidates, false);
    }

    private static JsonObject parseLyricsContent(String format, String content, long durationMs,
                                                 String providerName, String expectedTrackId) {
        try {
            return switch (format) {
                case "ttml" -> TimedLyricsParser.parse(Format.TTML, content, durationMs, providerName, expectedTrackId);
                case "lrc" -> TimedLyricsParser.parse(Format.LRC, content, durationMs, providerName);
                case "eslrc" -> TimedLyricsParser.parse(Format.ESLRC, content, durationMs, providerName);
                case "yrc" -> TimedLyricsParser.parse(Format.YRC, content, durationMs, providerName);
                case "richsync" -> RichSyncLyrics.parseRichSync(content, durationMs, providerName);
                case "plain" -> buildPlainStaticLyrics(content, providerName);
                default -> null;
            };
        } catch (UnsupportedOperationException e) {
            return null;
        }
    }

    private static JsonObject buildPlainStaticLyrics(String content, String providerName) {
        String[] rawLines = content.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        JsonArray lines = new JsonArray();
        for (String line : rawLines) {
            TimedLyricsParser.require(line.length() <= 4096 && lines.size() < 4096
                    && line.chars().noneMatch(Character::isISOControl));
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            JsonObject entry = new JsonObject();
            entry.addProperty("Text", trimmed);
            lines.add(entry);
        }
        TimedLyricsParser.require(!lines.isEmpty());
        JsonObject out = new JsonObject();
        out.addProperty("Type", "Static");
        out.add("Lines", lines);
        out.addProperty("Source", providerName);
        return out;
    }

    private static void attachTranslation(JsonObject base, JsonArray translations, String targetLang,
                                          long durationMs, String providerName) {
        JsonObject chosen = null;
        for (JsonElement el : translations) {
            if (!el.isJsonObject()) continue;
            var item = el.getAsJsonObject();
            if (!targetLang.equals(normalizeLanguageTag(stringField(item, "language")))) continue;
            if (chosen != null) return;
            chosen = item;
        }
        if (chosen != null) attachAuxiliary(base, chosen, targetLang, durationMs, providerName);
    }

    private static void attachAuxiliary(JsonObject base, JsonObject item, String language, long duration, String name) {
        if (!base.has("Content") || !"lrc".equals(stringField(item, "format"))) return;
        JsonObject parsed;
        try { parsed = TimedLyricsParser.parse(Format.LRC, stringField(item, "content"), duration, name); }
        catch (IllegalArgumentException | UnsupportedOperationException malformed) { return; }
        if (parsed.has("LyricOffset") || base.has("LyricOffset")) return;
        var lines = base.getAsJsonArray("Content");
        var donor = parsed.getAsJsonArray("Content");
        if (lines.size() != donor.size()) return;
        boolean roman = language.isEmpty();
        String field = roman ? "RomanizedText" : "TranslatedText";
        long previous = -1;
        for (int i = 0; i < lines.size(); i++) {
            var lead = WordTimedLyrics.vocal(lines.get(i).getAsJsonObject());
            var other = WordTimedLyrics.vocal(donor.get(i).getAsJsonObject());
            long at = Math.round(WordTimedLyrics.decimal(lead, "StartTime") * 1000);
            if (at <= previous || at != Math.round(WordTimedLyrics.decimal(other, "StartTime") * 1000)
                    || lead.has(field) || lead.has(roman ? "Pronunciation" : "Translation")) return;
            previous = at;
        }
        for (int i = 0; i < lines.size(); i++) {
            var lead = WordTimedLyrics.vocal(lines.get(i).getAsJsonObject());
            lead.addProperty(field, WordTimedLyrics.lineText(WordTimedLyrics.vocal(donor.get(i).getAsJsonObject())));
            if (!roman) lead.addProperty("TranslationLanguage", language);
        }
    }

    private static boolean matchesRecording(JsonObject rec, SpotifyTrack track, String trackId, long durationMs) {
        String recId = stringField(rec, "spotifyTrackId");
        if (rec.has("spotifyTrackId") && !recId.equals(trackId)) return false;

        String recTitle = stringField(rec, "title");
        String recArtist = stringField(rec, "artist");
        String recAlbum = stringField(rec, "album");
        long recDuration = integerField(rec, "durationMs", -1);
        if (!validRecordingField(recTitle) || !validRecordingField(recArtist) || recDuration <= 0) return false;
        if (Math.abs(recDuration - durationMs) > 2_000L) return false;
        if (!recTitle.trim().equalsIgnoreCase(track.title.trim())) return false;
        if (!recArtist.trim().equalsIgnoreCase(track.artist.trim())) return false;
        if (!validRecordingField(recAlbum) || !recAlbum.trim().equalsIgnoreCase(track.album.trim())) return false;
        return true;
    }

    static boolean matchesCandidate(Candidate candidate, WordTimedLyrics.Recording current) {
        if (!ImportedLyrics.eligible(current) || !validVersion(candidate.versionId)) return false;
        var rec = new JsonObject();
        rec.addProperty("title", candidate.title);
        rec.addProperty("artist", candidate.artist);
        rec.addProperty("album", candidate.album);
        rec.addProperty("durationMs", candidate.durationMs);
        if (!candidate.spotifyTrackId.isEmpty()) rec.addProperty("spotifyTrackId", candidate.spotifyTrackId);
        return matchesRecording(rec, current.track(), current.id(), current.duration());
    }

    private static List<Candidate> parseCandidates(JsonElement el) {
        if (el == null || !el.isJsonArray()) return List.of();
        JsonArray arr = el.getAsJsonArray();
        List<Candidate> list = new ArrayList<>();
        for (int i = 0; i < arr.size() && i < 20; i++) {
            if (!arr.get(i).isJsonObject()) continue;
            JsonObject c = arr.get(i).getAsJsonObject();
            String vid = stringField(c, "versionId");
            JsonObject rec = c.has("recording") && c.get("recording").isJsonObject() ? c.getAsJsonObject("recording") : null;
            if (!validVersion(vid) || rec == null || list.stream().anyMatch(existing -> existing.versionId.equals(vid))) continue;
            if (!validRecordingField(stringField(rec, "title")) || !validRecordingField(stringField(rec, "artist"))
                    || !validRecordingField(stringField(rec, "album")) || integerField(rec, "durationMs", -1) <= 0
                    || rec.has("spotifyTrackId") && !stringField(rec, "spotifyTrackId").matches("[a-zA-Z0-9]{22}")) continue;
            list.add(new Candidate(vid, stringField(rec, "title"), stringField(rec, "artist"),
                    stringField(rec, "album"), integerField(rec, "durationMs", 0),
                    stringField(rec, "spotifyTrackId"), stringField(c, "format"), stringField(c, "timingPrecision")));
        }
        return list;
    }

    private static Status parseOutcome(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Status status = Status.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            return status == Status.DISABLED || status == Status.CIRCUIT_OPEN || status == Status.MISSING_IDENTITY
                    || status == Status.PROTOCOL ? null : status;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void attachOptionalAuth(Request.Builder req, String token) {
        if (token == null) return;
        if (!ExternalLyricsCredentialStore.validToken(token)) throw new IllegalArgumentException("Invalid API key");
        req.header("Authorization", "Bearer " + token);
    }

    private Response execute(Request request, LyricsSession session) throws IOException {
        Call call = client.newCall(request);
        if (session != null) {
            return session.execute(call);
        }
        return call.execute();
    }

    private static String readBoundedBody(ResponseBody body) throws IOException {
        if (body == null) return null;
        try (InputStream in = body.byteStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_RESPONSE_BYTES) return null;
                out.write(buf, 0, n);
            }
            try {
                return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString();
            } catch (java.nio.charset.CharacterCodingException invalid) { return null; }
        }
    }

    private static JsonObject parseStrictObject(String json) {
        if (json == null || json.isBlank()) return null;
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.setNestingLimit(32);
            JsonElement el = readStrictValue(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT || !el.isJsonObject()) return null;
            return el.getAsJsonObject();
        } catch (IOException | JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static JsonElement readStrictValue(JsonReader reader) throws IOException {
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject obj = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (obj.has(name)) throw new JsonParseException("Duplicate key: " + name);
                    obj.add(name, readStrictValue(reader));
                }
                reader.endObject();
                yield obj;
            }
            case BEGIN_ARRAY -> {
                JsonArray arr = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) {
                    if (arr.size() >= 4096) throw new JsonParseException("Array too large");
                    arr.add(readStrictValue(reader));
                }
                reader.endArray();
                yield arr;
            }
            case STRING -> {
                String text = reader.nextString();
                if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw new JsonParseException("Invalid Unicode");
                yield new com.google.gson.JsonPrimitive(text);
            }
            case NUMBER -> new com.google.gson.JsonPrimitive(new com.google.gson.internal.LazilyParsedNumber(reader.nextString()));
            case BOOLEAN -> new com.google.gson.JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield com.google.gson.JsonNull.INSTANCE;
            }
            default -> throw new JsonParseException("Unexpected token");
        };
    }

    private static boolean validRecordingField(String value) {
        return value != null && !value.isBlank() && value.length() <= 300
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static String extractSpotifyId(String uri) {
        if (uri == null) return null;
        if (!uri.startsWith("spotify:track:")) return null;
        String id = uri.substring("spotify:track:".length());
        return id.matches("[A-Za-z0-9]{22}") ? id : null;
    }

    private static String normalizeLanguageTag(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return ISO_LANGUAGES.contains(norm) ? norm : "";
    }

    private static String stringField(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return "";
        var p = obj.getAsJsonPrimitive(key);
        return p.isString() ? p.getAsString() : "";
    }

    private static long integerField(JsonObject obj, String key, long fallback) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return fallback;
        var p = obj.getAsJsonPrimitive(key);
        if (!p.isNumber()) return fallback;
        String digits = p.getAsString();
        if (!digits.matches("[0-9]{1,18}")) return fallback;
        return Long.parseLong(digits);
    }
}
