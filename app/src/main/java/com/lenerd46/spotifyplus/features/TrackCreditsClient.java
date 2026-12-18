package com.lenerd46.spotifyplus.features;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Pure JVM HTTP transport for on-demand Spotify song credits lookups.
 * Uses Spotify's primary {@code extended-metadata} protobuf endpoint with a tightly scoped
 * fallback to {@code track-credits-view} JSON only when metadata kinds are unavailable.
 */
public final class TrackCreditsClient {
    public static final String DEFAULT_BASE_URL = "https://spclient.wg.spotify.com";

    private static final String EXTENDED_METADATA_PATH = "/extended-metadata/v0/extended-metadata";
    private static final String TRACK_CREDITS_VIEW_PREFIX = "/track-credits-view/v0/experimental/";
    private static final String TRACK_CREDITS_VIEW_SUFFIX = "/credits";
    private static final MediaType MEDIA_TYPE_PROTOBUF = MediaType.get("application/x-protobuf");
    private static final long MIN_RETRY_AFTER_MS = 1_000L;
    private static final long MAX_RETRY_AFTER_MS = 300_000L;
    static final long DEFAULT_RETRY_AFTER_MS = 30_000L;
    private static final Pattern INTEGER_PATTERN = Pattern.compile("^[+-]?\\d+$");

    private final OkHttpClient http;
    private final Supplier<Credentials> credentialsSupplier;
    private final TrackCredits.CreditsCache cache;
    private final LongSupplier clockMs;
    private final String baseUrl;
    private Consumer<String> diagnostic = ignored -> {};
    private Consumer<String> beforeFallbackHook = ignored -> {};
    private final Object cooldownLock = new Object();
    private final AtomicLong retryAfterUntilMs = new AtomicLong(0L);
    private BiFunction<byte[], String, TrackCredits.LookupResult> protobufDecoder =
            (bytes, uri) -> TrackCredits.decodeExtendedMetadataResponse(bytes, uri, this.diagnostic);
    private BiFunction<byte[], List<String>, TrackCredits.BatchDecodeResult> batchProtobufDecoder =
            (bytes, uris) -> TrackCredits.decodeExtendedMetadataBatchResponse(bytes, uris, this.diagnostic);
    private BiFunction<String, String, TrackCredits.LookupResult> jsonDecoder =
            TrackCredits::decodeTrackCreditsViewJson;

    public static final class BatchLookupResult {
        public final Map<String, TrackCredits.LookupResult> resultsByUri;
        public final boolean rateLimited;
        public final long retryAfterMs;
        public final boolean batchRejected;
        public final int cacheHits;
        public final int networkFetched;
        public final boolean cancelled;

        public BatchLookupResult(
                Map<String, TrackCredits.LookupResult> resultsByUri,
                boolean rateLimited,
                long retryAfterMs,
                boolean batchRejected,
                int cacheHits,
                int networkFetched,
                boolean cancelled
        ) {
            this.resultsByUri = Collections.unmodifiableMap(new LinkedHashMap<>(resultsByUri));
            this.rateLimited = rateLimited;
            this.retryAfterMs = Math.max(0L, retryAfterMs);
            this.batchRejected = batchRejected;
            this.cacheHits = Math.max(0, cacheHits);
            this.networkFetched = Math.max(0, networkFetched);
            this.cancelled = cancelled;
        }
    }

    public static final class Credentials {
        public final String accessToken;
        public final String clientToken;

        public Credentials(String accessToken, String clientToken) {
            this.accessToken = accessToken;
            this.clientToken = clientToken;
        }

        public static boolean isValidHeaderToken(String value) {
            if (value == null || value.isBlank()) {
                return false;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c <= 32 || c >= 127) {
                    return false;
                }
            }
            return true;
        }
    }

    public TrackCreditsClient(
            OkHttpClient http,
            Supplier<Credentials> credentialsSupplier,
            TrackCredits.CreditsCache cache
    ) {
        this(http, credentialsSupplier, cache, System::currentTimeMillis, DEFAULT_BASE_URL);
    }

    public TrackCreditsClient(
            OkHttpClient http,
            Supplier<Credentials> credentialsSupplier,
            TrackCredits.CreditsCache cache,
            LongSupplier clockMs
    ) {
        this(http, credentialsSupplier, cache, clockMs, DEFAULT_BASE_URL);
    }

    public TrackCreditsClient(
            OkHttpClient http,
            Supplier<Credentials> credentialsSupplier,
            TrackCredits.CreditsCache cache,
            LongSupplier clockMs,
            String baseUrl
    ) {
        this.credentialsSupplier = credentialsSupplier;
        this.cache = cache == null ? new TrackCredits.CreditsCache(128) : cache;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.baseUrl = normalizeBaseUrl(baseUrl);
        OkHttpClient base = (http == null) ? new OkHttpClient() : http;
        this.http = base.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    long remainingMs;
                    synchronized (cooldownLock) {
                        long now = this.clockMs.getAsLong();
                        long until = retryAfterUntilMs.get();
                        remainingMs = until > now ? (until - now) : 0L;
                    }
                    if (remainingMs > 0L) {
                        throw new CooldownActiveIOException(remainingMs);
                    }
                    return chain.proceed(chain.request());
                })
                .addNetworkInterceptor(chain -> {
                    Response networkResponse = chain.proceed(chain.request());
                    if (networkResponse.code() == 429) {
                        long rateNowMs = this.clockMs.getAsLong();
                        long waitMs = parseRetryAfterMs(networkResponse.header("Retry-After"), rateNowMs);
                        updateCooldown(rateNowMs, waitMs);
                    }
                    return networkResponse;
                })
                .build();
    }

    void setBeforeFallbackHookForTest(Consumer<String> hook) {
        this.beforeFallbackHook = hook == null ? ignored -> {} : hook;
    }

    void setDiagnostic(Consumer<String> diagnostic) {
        this.diagnostic = diagnostic == null ? ignored -> {} : diagnostic;
    }

    void setProtobufDecoderForTest(BiFunction<byte[], String, TrackCredits.LookupResult> decoder) {
        this.protobufDecoder = decoder == null
                ? (bytes, uri) -> TrackCredits.decodeExtendedMetadataResponse(bytes, uri, this.diagnostic)
                : decoder;
    }

    void setJsonDecoderForTest(BiFunction<String, String, TrackCredits.LookupResult> decoder) {
        this.jsonDecoder = decoder == null ? TrackCredits::decodeTrackCreditsViewJson : decoder;
    }

    void setBatchProtobufDecoderForTest(BiFunction<byte[], List<String>, TrackCredits.BatchDecodeResult> decoder) {
        this.batchProtobufDecoder = decoder == null
                ? (bytes, uris) -> TrackCredits.decodeExtendedMetadataBatchResponse(bytes, uris, this.diagnostic)
                : decoder;
    }

    private static String normalizeBaseUrl(String raw) {
        String candidate = (raw == null || raw.isBlank()) ? DEFAULT_BASE_URL : raw.trim();
        while (candidate.endsWith("/")) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }
        return candidate;
    }

    public TrackCredits.LookupResult fetch(
            String recordingUri,
            boolean forceRefresh,
            Consumer<Runnable> cancelSink
    ) {
        if (!TrackCredits.isValidTrackUri(recordingUri)) {
            return TrackCredits.LookupResult.unsupported(
                    recordingUri,
                    "invalid_uri",
                    "Song credits are only available for Spotify tracks."
            );
        }

        long nowMs = clockMs.getAsLong();
        if (!forceRefresh) {
            TrackCredits.LookupResult cached = cache.get(recordingUri, nowMs);
            if (cached != null) {
                return cached;
            }
        }

        long cooldownUntil = retryAfterUntilMs.get();
        if (cooldownUntil > nowMs) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    cooldownUntil - nowMs
            );
        }

        Credentials creds = captureCredentials();
        if (creds == null) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "session_not_ready",
                    "Spotify session tokens are not ready yet. Play a track or reopen Spotify and retry.",
                    0L
            );
        }

        LookupCancellation cancellation = new LookupCancellation();
        if (cancelSink != null) {
            cancelSink.accept(cancellation::cancel);
        }
        if (cancellation.isCancelled()) {
            return cancelledResult(recordingUri);
        }

        TrackCredits.LookupResult primaryResult = fetchExtendedMetadata(recordingUri, creds, cancellation);
        if (cancellation.isCancelled()) {
            long rem = currentCooldownRemainingMs();
            return cancelledResult(recordingUri, rem > 0L, rem);
        }

        TrackCredits.LookupResult finalResult = primaryResult;
        if (primaryResult.status == TrackCredits.Status.UNSUPPORTED
                && "kind_unavailable".equals(primaryResult.reasonCode)
                && !primaryResult.rateLimited) {
            finalResult = fetchTrackCreditsView(recordingUri, creds, cancellation);
            if (cancellation.isCancelled()) {
                long rem = currentCooldownRemainingMs();
                return cancelledResult(recordingUri, rem > 0L, rem);
            }
        }

        final TrackCredits.LookupResult resultToPublish = finalResult;
        boolean published = cancellation.tryPublish(() -> {
            if (resultToPublish.isCacheable()) {
                cache.put(resultToPublish, clockMs.getAsLong());
            }
        });
        if (!published) {
            long rem = currentCooldownRemainingMs();
            return cancelledResult(recordingUri, rem > 0L, rem);
        }
        return resultToPublish;
    }

    /**
     * Fetches attributed song credits for a bounded batch of tracks using shared caching,
     * client-wide 429 cooldown, active HTTP cancellation, and atomic post-decode cache guard.
     * Never triggers per-track JSON fallback during batch scans.
     */
    public BatchLookupResult fetchBatch(
            List<String> recordingUris,
            boolean forceRefresh,
            Consumer<Runnable> cancelSink
    ) {
        if (recordingUris == null || recordingUris.isEmpty()) {
            return new BatchLookupResult(Collections.emptyMap(), false, 0L, false, 0, 0, false);
        }
        Set<String> uniqueUris = new LinkedHashSet<>();
        for (String uri : recordingUris) {
            uniqueUris.add(uri == null ? "" : uri);
        }
        if (uniqueUris.size() > TrackCredits.MAX_BATCH_TRACKS) {
            throw new IllegalArgumentException(
                    "Credits batch accepts at most " + TrackCredits.MAX_BATCH_TRACKS + " unique tracks");
        }

        long nowMs = clockMs.getAsLong();
        Map<String, TrackCredits.LookupResult> orderedResults = new LinkedHashMap<>();
        List<String> toFetch = new ArrayList<>();
        int cacheHits = 0;

        for (String uri : uniqueUris) {
            if (!TrackCredits.isValidTrackUri(uri)) {
                orderedResults.put(uri, TrackCredits.LookupResult.unsupported(
                        uri, "invalid_uri", "Song credits are only available for Spotify tracks."
                ));
                continue;
            }
            if (!forceRefresh) {
                TrackCredits.LookupResult cached = cache.get(uri, nowMs);
                if (cached != null) {
                    orderedResults.put(uri, cached);
                    cacheHits++;
                    continue;
                }
            }
            toFetch.add(uri);
            orderedResults.put(uri, null);
        }

        if (toFetch.isEmpty()) {
            return new BatchLookupResult(orderedResults, false, 0L, false, cacheHits, 0, false);
        }

        long cooldownUntil = retryAfterUntilMs.get();
        if (cooldownUntil > nowMs) {
            long remaining = cooldownUntil - nowMs;
            for (String uri : toFetch) {
                orderedResults.put(uri, TrackCredits.LookupResult.transientFailure(
                        uri, "rate_limited",
                        "Spotify rate-limited credits requests. Try again shortly.",
                        remaining, true
                ));
            }
            return new BatchLookupResult(orderedResults, true, remaining, false, cacheHits, 0, false);
        }

        Credentials creds = captureCredentials();
        if (creds == null) {
            for (String uri : toFetch) {
                orderedResults.put(uri, TrackCredits.LookupResult.transientFailure(
                        uri, "session_not_ready",
                        "Spotify session tokens are not ready yet. Play a track or reopen Spotify and retry.",
                        0L
                ));
            }
            return new BatchLookupResult(orderedResults, false, 0L, false, cacheHits, 0, false);
        }

        LookupCancellation cancellation = new LookupCancellation();
        if (cancelSink != null) {
            cancelSink.accept(cancellation::cancel);
        }
        if (cancellation.isCancelled()) {
            return cancelledBatch(orderedResults, toFetch, cacheHits);
        }

        byte[] payload = TrackCredits.encodeExtendedMetadataBatchRequest(toFetch);
        Request request = new Request.Builder()
                .url(baseUrl + EXTENDED_METADATA_PATH)
                .header("Authorization", "Bearer " + creds.accessToken)
                .header("Client-Token", creds.clientToken)
                .header("App-Platform", "Android")
                .header("Accept", "application/x-protobuf")
                .post(RequestBody.create(payload, MEDIA_TYPE_PROTOBUF))
                .build();

        Call call = http.newCall(request);
        long admission = admitOutboundCall(call, cancellation);
        if (admission > 0L) {
            if (cancellation.isCancelled()) {
                return cancelledBatch(orderedResults, toFetch, cacheHits, true, admission);
            }
            return fillBatchStatus(orderedResults, toFetch, cacheHits, 0, true, admission, false, false,
                    uri -> TrackCredits.LookupResult.transientFailure(
                            uri, "rate_limited",
                            "Spotify rate-limited credits requests. Try again shortly.",
                            admission, true));
        }
        if (admission < 0L) {
            call.cancel();
            long rem = currentCooldownRemainingMs();
            return cancelledBatch(orderedResults, toFetch, cacheHits, rem > 0L, rem);
        }

        try (Response response = call.execute()) {
            int code = response.code();
            diagnostic.accept("batch http status=" + code + " count=" + toFetch.size());
            if (code == 200) {
                byte[] bodyBytes = readBoundedBytes(response.body(), TrackCredits.MAX_PROTOBUF_BYTES);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits);
                }
                if (bodyBytes == null) {
                    if (!cancellation.tryPublish(null)) {
                        return cancelledBatch(orderedResults, toFetch, cacheHits);
                    }
                    return fillBatchStatus(orderedResults, toFetch, cacheHits, toFetch.size(), false, 0L, false, false,
                            uri -> TrackCredits.LookupResult.unsupported(
                                    uri, "malformed_payload", "Credits response exceeded the safety size limit."));
                }

                TrackCredits.BatchDecodeResult decoded = batchProtobufDecoder.apply(bodyBytes, toFetch);
                boolean anyRateLimit = decoded.sawRateLimit || containsRateLimit(decoded.resultsByUri);
                long waitMs = 0L;
                if (anyRateLimit) {
                    long rateNowMs = clockMs.getAsLong();
                    String retryHeader = response.header("Retry-After");
                    waitMs = (retryHeader != null && !retryHeader.isBlank())
                            ? parseRetryAfterMs(retryHeader, rateNowMs)
                            : DEFAULT_RETRY_AFTER_MS;
                    updateCooldown(rateNowMs, waitMs);
                }
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, anyRateLimit, waitMs);
                }

                // Single-track batches (e.g. after multi-track batchRejected downgrade) retain
                // Item 25's legacy JSON fallback when extended-metadata kinds are unavailable and
                // no rate limit was observed. Multi-track batches skip JSON fallback and MUST NOT
                // cache provisional kind_unavailable negatives into the shared cache.
                boolean allowNegativeKindCache = false;
                Map<String, TrackCredits.LookupResult> finalDecodedByUri = new LinkedHashMap<>(decoded.resultsByUri);
                if (toFetch.size() == 1) {
                    String singleUri = toFetch.get(0);
                    TrackCredits.LookupResult singleItem = finalDecodedByUri.get(singleUri);
                    if (singleItem != null
                            && singleItem.status == TrackCredits.Status.UNSUPPORTED
                            && "kind_unavailable".equals(singleItem.reasonCode)
                            && !anyRateLimit) {
                        TrackCredits.LookupResult fallback = fetchTrackCreditsView(singleUri, creds, cancellation);
                        if (fallback.rateLimited
                                || (fallback.status == TrackCredits.Status.TRANSIENT_FAILURE
                                && "rate_limited".equals(fallback.reasonCode))) {
                            anyRateLimit = true;
                            waitMs = Math.max(waitMs, fallback.retryAfterMs > 0L
                                    ? fallback.retryAfterMs : DEFAULT_RETRY_AFTER_MS);
                        }
                        if (cancellation.isCancelled()
                                || call.isCanceled()
                                || (fallback.status == TrackCredits.Status.TRANSIENT_FAILURE
                                && "cancelled".equals(fallback.reasonCode))) {
                            return cancelledBatch(orderedResults, toFetch, cacheHits, anyRateLimit, waitMs);
                        }
                        finalDecodedByUri.put(singleUri, fallback);
                        allowNegativeKindCache = true;
                    }
                }

                final boolean cacheFinalNegative = allowNegativeKindCache;
                final long cacheNowMs = clockMs.getAsLong();
                boolean published = cancellation.tryPublish(() -> {
                    for (TrackCredits.LookupResult item : finalDecodedByUri.values()) {
                        if (shouldCacheBatchItem(item, cacheFinalNegative)) {
                            cache.put(item, cacheNowMs);
                        }
                    }
                });
                if (!published) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, anyRateLimit, waitMs);
                }

                for (String uri : toFetch) {
                    TrackCredits.LookupResult item = finalDecodedByUri.get(uri);
                    if (item == null) {
                        item = TrackCredits.LookupResult.unsupported(
                                uri, "entry_missing", "Batch credits response omitted this track.", anyRateLimit);
                    } else if (anyRateLimit && item.retryAfterMs == 0L && waitMs > 0L) {
                        item = new TrackCredits.LookupResult(
                                item.status, item.recordingUri, item.data, item.reasonCode, item.userMessage,
                                item.fromCache, waitMs, true);
                    }
                    orderedResults.put(uri, item);
                }
                return new BatchLookupResult(
                        orderedResults, anyRateLimit, waitMs,
                        decoded.batchRejected && !anyRateLimit,
                        cacheHits, toFetch.size(), false);
            }

            // Record HTTP 429 cooldown BEFORE checking cancellation so a rate limit observed
            // immediately prior to cancellation still protects both Item 25 and Item 26.
            if (code == 429) {
                long rateNowMs = clockMs.getAsLong();
                long waitMs = parseRetryAfterMs(response.header("Retry-After"), rateNowMs);
                updateCooldown(rateNowMs, waitMs);
                if (cancellation.isCancelled() || call.isCanceled() || !cancellation.tryPublish(null)) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, true, waitMs);
                }
                return fillBatchStatus(orderedResults, toFetch, cacheHits, toFetch.size(),
                        true, waitMs, false, false,
                        uri -> TrackCredits.LookupResult.transientFailure(
                                uri, "rate_limited",
                                "Spotify rate-limited credits requests. Try again shortly.",
                                waitMs, true));
            }

            if (cancellation.isCancelled() || call.isCanceled()) {
                return cancelledBatch(orderedResults, toFetch, cacheHits, false, 0L);
            }

            if (code == 400 && toFetch.size() > 1) {
                if (!cancellation.tryPublish(null)) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, false, 0L);
                }
                return fillBatchStatus(orderedResults, toFetch, cacheHits, toFetch.size(), false, 0L, true, false,
                        uri -> TrackCredits.LookupResult.unsupported(
                                uri, "batch_rejected", "Spotify did not accept multi-track batch credits."));
            }

            String retryHeader = response.header("Retry-After");
            TrackCredits.LookupResult sample = mapHttpFailure(toFetch.get(0), code, retryHeader);
            if (toFetch.size() == 1
                    && sample.status == TrackCredits.Status.UNSUPPORTED
                    && "kind_unavailable".equals(sample.reasonCode)
                    && !sample.rateLimited) {
                String singleUri = toFetch.get(0);
                TrackCredits.LookupResult fallback = fetchTrackCreditsView(singleUri, creds, cancellation);
                boolean fbRateLimited = fallback.rateLimited
                        || (fallback.status == TrackCredits.Status.TRANSIENT_FAILURE
                        && "rate_limited".equals(fallback.reasonCode));
                long fbWaitMs = fbRateLimited
                        ? (fallback.retryAfterMs > 0L ? fallback.retryAfterMs : DEFAULT_RETRY_AFTER_MS)
                        : 0L;
                if (cancellation.isCancelled()
                        || call.isCanceled()
                        || (fallback.status == TrackCredits.Status.TRANSIENT_FAILURE
                        && "cancelled".equals(fallback.reasonCode))) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, fbRateLimited, fbWaitMs);
                }
                final long cacheNowMs = clockMs.getAsLong();
                boolean published = cancellation.tryPublish(() -> {
                    if (fallback.isCacheable()) {
                        cache.put(fallback, cacheNowMs);
                    }
                });
                if (!published) {
                    return cancelledBatch(orderedResults, toFetch, cacheHits, fbRateLimited, fbWaitMs);
                }
                orderedResults.put(singleUri, fallback);
                return new BatchLookupResult(
                        orderedResults, fbRateLimited, fbWaitMs, false, cacheHits, 1, false);
            }
            if (!cancellation.tryPublish(null)) {
                return cancelledBatch(orderedResults, toFetch, cacheHits, sample.rateLimited, sample.retryAfterMs);
            }
            return fillBatchStatus(orderedResults, toFetch, cacheHits, toFetch.size(),
                    sample.rateLimited, sample.retryAfterMs, false, false,
                    uri -> new TrackCredits.LookupResult(
                            sample.status, uri, null, sample.reasonCode, sample.userMessage,
                            false, sample.retryAfterMs, sample.rateLimited));
        } catch (CooldownActiveIOException cooldown) {
            if (cancellation.isCancelled() || call.isCanceled() || !cancellation.tryPublish(null)) {
                return cancelledBatch(orderedResults, toFetch, cacheHits, true, cooldown.remainingMs);
            }
            return fillBatchStatus(orderedResults, toFetch, cacheHits, 0, true, cooldown.remainingMs, false, false,
                    uri -> TrackCredits.LookupResult.transientFailure(
                            uri, "rate_limited",
                            "Spotify rate-limited credits requests. Try again shortly.",
                            cooldown.remainingMs, true));
        } catch (IOException e) {
            if (cancellation.isCancelled() || call.isCanceled() || !cancellation.tryPublish(null)) {
                long remainingCooldown = currentCooldownRemainingMs();
                return cancelledBatch(orderedResults, toFetch, cacheHits,
                        remainingCooldown > 0L, remainingCooldown);
            }
            return fillBatchStatus(orderedResults, toFetch, cacheHits, toFetch.size(), false, 0L, false, false,
                    uri -> TrackCredits.LookupResult.transientFailure(
                            uri, "network_error",
                            "Could not reach Spotify for credits. Check your connection and retry.",
                            0L));
        } finally {
            cancellation.clearCall(call);
        }
    }

    private static boolean shouldCacheBatchItem(
            TrackCredits.LookupResult item,
            boolean allowFinalizedKindUnavailable
    ) {
        if (item == null || !item.isCacheable()) {
            return false;
        }
        if (item.status == TrackCredits.Status.LOADED || item.status == TrackCredits.Status.CONFIRMED_EMPTY) {
            return true;
        }
        return allowFinalizedKindUnavailable
                && item.status == TrackCredits.Status.UNSUPPORTED
                && "kind_unavailable".equals(item.reasonCode)
                && !item.rateLimited;
    }

    private static BatchLookupResult cancelledBatch(
            Map<String, TrackCredits.LookupResult> orderedResults,
            List<String> toFetch,
            int cacheHits
    ) {
        return cancelledBatch(orderedResults, toFetch, cacheHits, false, 0L);
    }

    private static BatchLookupResult cancelledBatch(
            Map<String, TrackCredits.LookupResult> orderedResults,
            List<String> toFetch,
            int cacheHits,
            boolean rateLimited,
            long retryAfterMs
    ) {
        return fillBatchStatus(orderedResults, toFetch, cacheHits, 0, rateLimited, retryAfterMs, false, true,
                uri -> cancelledResult(uri, rateLimited, retryAfterMs));
    }

    private static BatchLookupResult fillBatchStatus(
            Map<String, TrackCredits.LookupResult> orderedResults,
            List<String> toFetch,
            int cacheHits,
            int networkFetched,
            boolean rateLimited,
            long retryAfterMs,
            boolean batchRejected,
            boolean cancelled,
            java.util.function.Function<String, TrackCredits.LookupResult> factory
    ) {
        for (String uri : toFetch) {
            orderedResults.put(uri, factory.apply(uri));
        }
        return new BatchLookupResult(
                orderedResults, rateLimited, retryAfterMs, batchRejected, cacheHits, networkFetched, cancelled);
    }

    private static boolean containsRateLimit(Map<String, TrackCredits.LookupResult> resultsByUri) {
        for (TrackCredits.LookupResult item : resultsByUri.values()) {
            if (item != null && (item.rateLimited
                    || (item.status == TrackCredits.Status.TRANSIENT_FAILURE
                    && "rate_limited".equals(item.reasonCode)))) {
                return true;
            }
        }
        return false;
    }

    private Credentials captureCredentials() {
        if (credentialsSupplier == null) {
            return null;
        }
        Credentials creds;
        try {
            creds = credentialsSupplier.get();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (creds == null
                || !Credentials.isValidHeaderToken(creds.accessToken)
                || !Credentials.isValidHeaderToken(creds.clientToken)) {
            return null;
        }
        return creds;
    }

    private TrackCredits.LookupResult fetchExtendedMetadata(
            String recordingUri,
            Credentials creds,
            LookupCancellation cancellation
    ) {
        byte[] payload = TrackCredits.encodeExtendedMetadataRequest(recordingUri);
        Request request = new Request.Builder()
                .url(baseUrl + EXTENDED_METADATA_PATH)
                .header("Authorization", "Bearer " + creds.accessToken)
                .header("Client-Token", creds.clientToken)
                .header("App-Platform", "Android")
                .header("Accept", "application/x-protobuf")
                .post(RequestBody.create(payload, MEDIA_TYPE_PROTOBUF))
                .build();

        Call call = http.newCall(request);
        long admission = admitOutboundCall(call, cancellation);
        if (admission > 0L) {
            if (cancellation.isCancelled()) {
                return cancelledResult(recordingUri, true, admission);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    admission,
                    true
            );
        }
        if (admission < 0L) {
            call.cancel();
            long rem = currentCooldownRemainingMs();
            return cancelledResult(recordingUri, rem > 0L, rem);
        }

        try (Response response = call.execute()) {
            int code = response.code();
            diagnostic.accept("http status=" + code);
            if (code == 200) {
                byte[] bodyBytes = readBoundedBytes(response.body(), TrackCredits.MAX_PROTOBUF_BYTES);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri);
                }
                if (bodyBytes == null) {
                    return TrackCredits.LookupResult.unsupported(
                            recordingUri,
                            "malformed_payload",
                            "Credits response exceeded the safety size limit."
                    );
                }
                TrackCredits.LookupResult decoded = protobufDecoder.apply(bodyBytes, recordingUri);
                if (decoded.rateLimited
                        || (decoded.status == TrackCredits.Status.TRANSIENT_FAILURE
                        && "rate_limited".equals(decoded.reasonCode))) {
                    long nowMs = clockMs.getAsLong();
                    String retryHeader = response.header("Retry-After");
                    long waitMs = (retryHeader != null && !retryHeader.isBlank())
                            ? parseRetryAfterMs(retryHeader, nowMs)
                            : (decoded.retryAfterMs > 0L ? clampRetryAfterMs(decoded.retryAfterMs) : DEFAULT_RETRY_AFTER_MS);
                    updateCooldown(nowMs, waitMs);
                    if (cancellation.isCancelled() || call.isCanceled()) {
                        return cancelledResult(recordingUri, true, waitMs);
                    }
                    if (decoded.status == TrackCredits.Status.LOADED && decoded.data != null) {
                        return TrackCredits.LookupResult.loaded(recordingUri, decoded.data, true, waitMs);
                    }
                    if (decoded.status == TrackCredits.Status.UNSUPPORTED) {
                        return new TrackCredits.LookupResult(
                                TrackCredits.Status.UNSUPPORTED,
                                recordingUri,
                                null,
                                decoded.reasonCode,
                                decoded.userMessage,
                                false,
                                waitMs,
                                true
                        );
                    }
                    if (decoded.status == TrackCredits.Status.CONFIRMED_EMPTY) {
                        return new TrackCredits.LookupResult(
                                TrackCredits.Status.CONFIRMED_EMPTY,
                                recordingUri,
                                null,
                                decoded.reasonCode,
                                decoded.userMessage,
                                false,
                                waitMs,
                                true
                        );
                    }
                    String reason = decoded.reasonCode.isEmpty() ? "rate_limited" : decoded.reasonCode;
                    return TrackCredits.LookupResult.transientFailure(
                            recordingUri,
                            reason,
                            decoded.userMessage,
                            waitMs,
                            true
                    );
                }
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri);
                }
                return decoded;
            }
            if (code == 429) {
                long nowMs = clockMs.getAsLong();
                long waitMs = parseRetryAfterMs(response.header("Retry-After"), nowMs);
                updateCooldown(nowMs, waitMs);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri, true, waitMs);
                }
                return TrackCredits.LookupResult.transientFailure(
                        recordingUri,
                        "rate_limited",
                        "Spotify rate-limited credits requests. Try again shortly.",
                        waitMs,
                        true
                );
            }
            if (cancellation.isCancelled() || call.isCanceled()) {
                return cancelledResult(recordingUri);
            }
            return mapHttpFailure(recordingUri, code, response.header("Retry-After"));
        } catch (CooldownActiveIOException cooldown) {
            if (cancellation.isCancelled() || call.isCanceled()) {
                return cancelledResult(recordingUri, true, cooldown.remainingMs);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    cooldown.remainingMs,
                    true
            );
        } catch (IOException e) {
            if (cancellation.isCancelled() || call.isCanceled()) {
                long rem = currentCooldownRemainingMs();
                return cancelledResult(recordingUri, rem > 0L, rem);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "network_error",
                    "Could not reach Spotify for credits. Check your connection and retry.",
                    0L
            );
        } finally {
            cancellation.clearCall(call);
        }
    }

    private TrackCredits.LookupResult fetchTrackCreditsView(
            String recordingUri,
            Credentials creds,
            LookupCancellation cancellation
    ) {
        String trackId = TrackCredits.extractTrackId(recordingUri);
        if (trackId == null) {
            return TrackCredits.LookupResult.unsupported(
                    recordingUri,
                    "invalid_uri",
                    "Song credits are only available for Spotify tracks."
            );
        }

        beforeFallbackHook.accept(recordingUri);
        if (cancellation.isCancelled()) {
            long rem = currentCooldownRemainingMs();
            return cancelledResult(recordingUri, rem > 0L, rem);
        }

        Request request = new Request.Builder()
                .url(baseUrl + TRACK_CREDITS_VIEW_PREFIX + trackId + TRACK_CREDITS_VIEW_SUFFIX)
                .header("Authorization", "Bearer " + creds.accessToken)
                .header("Client-Token", creds.clientToken)
                .header("App-Platform", "Android")
                .header("Accept", "application/json")
                .get()
                .build();

        Call call = http.newCall(request);
        long admission = admitOutboundCall(call, cancellation);
        if (admission > 0L) {
            if (cancellation.isCancelled()) {
                return cancelledResult(recordingUri, true, admission);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    admission,
                    true
            );
        }
        if (admission < 0L) {
            call.cancel();
            long rem = currentCooldownRemainingMs();
            return cancelledResult(recordingUri, rem > 0L, rem);
        }

        try (Response response = call.execute()) {
            int code = response.code();
            diagnostic.accept("http status=" + code);
            if (code == 200) {
                byte[] bodyBytes = readBoundedBytes(response.body(), TrackCredits.MAX_JSON_BYTES);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri);
                }
                if (bodyBytes == null) {
                    return TrackCredits.LookupResult.unsupported(
                            recordingUri,
                            "malformed_payload",
                            "Credits response exceeded the safety size limit."
                    );
                }
                String json = new String(bodyBytes, StandardCharsets.UTF_8);
                TrackCredits.LookupResult decoded = jsonDecoder.apply(json, recordingUri);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri);
                }
                return decoded;
            }
            if (code == 429) {
                long nowMs = clockMs.getAsLong();
                long waitMs = parseRetryAfterMs(response.header("Retry-After"), nowMs);
                updateCooldown(nowMs, waitMs);
                if (cancellation.isCancelled() || call.isCanceled()) {
                    return cancelledResult(recordingUri, true, waitMs);
                }
                return TrackCredits.LookupResult.transientFailure(
                        recordingUri,
                        "rate_limited",
                        "Spotify rate-limited credits requests. Try again shortly.",
                        waitMs,
                        true
                );
            }
            if (cancellation.isCancelled() || call.isCanceled()) {
                return cancelledResult(recordingUri);
            }
            return mapHttpFailure(recordingUri, code, response.header("Retry-After"));
        } catch (CooldownActiveIOException cooldown) {
            if (cancellation.isCancelled() || call.isCanceled()) {
                return cancelledResult(recordingUri, true, cooldown.remainingMs);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    cooldown.remainingMs,
                    true
            );
        } catch (IOException e) {
            if (cancellation.isCancelled() || call.isCanceled()) {
                long rem = currentCooldownRemainingMs();
                return cancelledResult(recordingUri, rem > 0L, rem);
            }
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "network_error",
                    "Could not reach Spotify for credits. Check your connection and retry.",
                    0L
            );
        } finally {
            cancellation.clearCall(call);
        }
    }

    private static TrackCredits.LookupResult cancelledResult(String recordingUri) {
        return cancelledResult(recordingUri, false, 0L);
    }

    private static TrackCredits.LookupResult cancelledResult(
            String recordingUri,
            boolean rateLimited,
            long retryAfterMs
    ) {
        return new TrackCredits.LookupResult(
                TrackCredits.Status.TRANSIENT_FAILURE,
                recordingUri,
                null,
                "cancelled",
                "Credits request cancelled.",
                false,
                rateLimited ? Math.max(0L, retryAfterMs) : 0L,
                rateLimited
        );
    }

    private static final class CooldownActiveIOException extends IOException {
        final long remainingMs;

        CooldownActiveIOException(long remainingMs) {
            super("Credits rate-limit cooldown active");
            this.remainingMs = Math.max(1L, remainingMs);
        }
    }

    private long admitOutboundCall(Call call, LookupCancellation cancellation) {
        synchronized (cooldownLock) {
            long nowMs = clockMs.getAsLong();
            long cooldownUntil = retryAfterUntilMs.get();
            if (cooldownUntil > nowMs) {
                return cooldownUntil - nowMs;
            }
            if (!cancellation.attachCall(call)) {
                return -1L;
            }
            return 0L;
        }
    }

    private long currentCooldownRemainingMs() {
        synchronized (cooldownLock) {
            long nowMs = clockMs.getAsLong();
            long untilMs = retryAfterUntilMs.get();
            return untilMs > nowMs ? (untilMs - nowMs) : 0L;
        }
    }

    private static final class LookupCancellation {
        private final Object lock = new Object();
        private boolean cancelled;
        private boolean published;
        private Call activeCall;

        void cancel() {
            Call toCancel;
            synchronized (lock) {
                if (cancelled || published) {
                    return;
                }
                cancelled = true;
                toCancel = activeCall;
                activeCall = null;
            }
            if (toCancel != null) {
                toCancel.cancel();
            }
        }

        boolean attachCall(Call call) {
            synchronized (lock) {
                if (cancelled) {
                    return false;
                }
                activeCall = call;
                return true;
            }
        }

        void clearCall(Call call) {
            synchronized (lock) {
                if (activeCall == call) {
                    activeCall = null;
                }
            }
        }

        boolean isCancelled() {
            synchronized (lock) {
                return cancelled;
            }
        }

        boolean tryPublish(Runnable publishAction) {
            synchronized (lock) {
                if (cancelled) {
                    return false;
                }
                published = true;
                if (publishAction != null) {
                    publishAction.run();
                }
                return true;
            }
        }
    }

    private TrackCredits.LookupResult mapHttpFailure(String recordingUri, int code, String retryAfterHeader) {
        if (code == 429) {
            long nowMs = clockMs.getAsLong();
            long waitMs = parseRetryAfterMs(retryAfterHeader, nowMs);
            updateCooldown(nowMs, waitMs);
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "rate_limited",
                    "Spotify rate-limited credits requests. Try again shortly.",
                    waitMs
            );
        }
        if (code == 401) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "http_401",
                    "Spotify session expired. Play a song or reopen Spotify and retry.",
                    0L
            );
        }
        if (code == 403) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "http_403",
                    "Spotify denied access to song credits right now. Retry shortly.",
                    0L
            );
        }
        if (code == 408 || (code >= 500 && code <= 599)) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "http_5xx",
                    "Spotify credits service is temporarily unavailable. Retry shortly.",
                    0L
            );
        }
        if (code == 400 || code == 404 || code == 405 || code == 410 || code == 501) {
            return TrackCredits.LookupResult.unsupported(
                    recordingUri,
                    "kind_unavailable",
                    "Song credits endpoint is not available for this track."
            );
        }
        if (code >= 300 && code <= 399) {
            return TrackCredits.LookupResult.transientFailure(
                    recordingUri,
                    "network_error",
                    "Unexpected redirect from Spotify credits service. Retry shortly.",
                    0L
            );
        }
        return TrackCredits.LookupResult.unsupported(
                recordingUri,
                "malformed_payload",
                "Spotify returned an unexpected response for song credits."
        );
    }

    private void updateCooldown(long nowMs, long waitMs) {
        long clamped = clampRetryAfterMs(waitMs);
        long targetMs = nowMs > Long.MAX_VALUE - clamped ? Long.MAX_VALUE : nowMs + clamped;
        synchronized (cooldownLock) {
            retryAfterUntilMs.accumulateAndGet(targetMs, Math::max);
        }
    }

    private static long clampRetryAfterMs(long rawMs) {
        return Math.max(MIN_RETRY_AFTER_MS, Math.min(MAX_RETRY_AFTER_MS, rawMs));
    }

    static long parseRetryAfterMs(String headerValue, long nowMs) {
        if (headerValue == null || headerValue.isBlank()) {
            return DEFAULT_RETRY_AFTER_MS;
        }
        String trimmed = headerValue.trim();
        if (INTEGER_PATTERN.matcher(trimmed).matches()) {
            try {
                BigInteger seconds = new BigInteger(trimmed);
                if (seconds.signum() <= 0) {
                    return MIN_RETRY_AFTER_MS;
                }
                BigInteger maxSeconds = BigInteger.valueOf(MAX_RETRY_AFTER_MS / 1_000L);
                if (seconds.compareTo(maxSeconds) >= 0) {
                    return MAX_RETRY_AFTER_MS;
                }
                return clampRetryAfterMs(seconds.longValue() * 1_000L);
            } catch (NumberFormatException ignored) {
                return DEFAULT_RETRY_AFTER_MS;
            }
        }
        try {
            long epochMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli();
            if (epochMs <= nowMs) {
                return MIN_RETRY_AFTER_MS;
            }
            BigInteger deltaMs = BigInteger.valueOf(epochMs).subtract(BigInteger.valueOf(nowMs));
            if (deltaMs.compareTo(BigInteger.valueOf(MAX_RETRY_AFTER_MS)) >= 0) {
                return MAX_RETRY_AFTER_MS;
            }
            return clampRetryAfterMs(deltaMs.longValue());
        } catch (DateTimeParseException | ArithmeticException ignored) {
            return DEFAULT_RETRY_AFTER_MS;
        }
    }

    private static byte[] readBoundedBytes(ResponseBody body, int maxBytes) throws IOException {
        if (body == null) {
            return new byte[0];
        }
        long declaredLength = body.contentLength();
        if (declaredLength > maxBytes) {
            return null;
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream input = body.byteStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() > maxBytes - read) {
                    return null;
                }
                output.write(buffer, 0, read);
            }
        }
        return output.toByteArray();
    }
}
