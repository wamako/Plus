package com.lenerd46.spotifyplus.api2;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.References;
import com.lenerd.spotifyplus.module.hooks.PlayerHook;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Non-blocking virtual {@code @listenbrainz/*} storage bridge restricted strictly to
 * {@link #ALLOWED_SCRIPT_ID}. Keeps ListenBrainz tokens inside {@link ServiceCredentialStore}
 * and dispatches submissions asynchronously over OkHttp without blocking {@code StorageHook.handle}.
 */
public final class ListenBrainzBridge {
    public static final String ALLOWED_SCRIPT_ID = "com.wamako.listeningstats";
    public static final String KEY_PREFIX = "@listenbrainz/";
    public static final String STATUS_KEY = "@listenbrainz/status";
    public static final String TOKEN_KEY = "@listenbrainz/token";
    public static final String SUBMIT_KEY = "@listenbrainz/submit";
    public static final String SUBMIT_RESULT_KEY = "@listenbrainz/submit-result";
    public static final String SUBMIT_URL = "https://api.listenbrainz.org/1/submit-listens";
    public static final String USER_AGENT = "SpotifyPlus/ListenBrainzBridge (Android; +https://github.com/wamako/Plus)";
    public static final int MAX_SUBMIT_PAYLOAD_BYTES = 256 * 1024;
    public static final int HTTP_TIMEOUT_SECONDS = 15;
    public static final long MIN_RETRY_AFTER_MS = 1_000L;
    public static final long MAX_RETRY_AFTER_MS = 300_000L;
    public static final long DEFAULT_RATE_LIMIT_MS = 10_000L;
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    public static final ListenBrainzBridge SHARED = new ListenBrainzBridge(
            ServiceCredentialStore.SHARED,
            createDefaultClient(),
            createDefaultExecutor(),
            ListenBrainzBridge::currentSpotifyUsername
    );

    private final ServiceCredentialStore credentialStore;
    private final OkHttpClient httpClient;
    private final ExecutorService executor;
    private final Supplier<String> usernameSupplier;
    private final Object resultLock = new Object();
    private String lastSubmitResultJson = buildSubmitResultJson("", "idle", 0, 0L);

    public ListenBrainzBridge(
            ServiceCredentialStore credentialStore,
            OkHttpClient httpClient,
            ExecutorService executor,
            Supplier<String> usernameSupplier
    ) {
        this.credentialStore = credentialStore != null ? credentialStore : ServiceCredentialStore.SHARED;
        this.httpClient = enforceHttpPolicy(httpClient != null ? httpClient : createDefaultClient());
        this.executor = executor != null ? executor : createDefaultExecutor();
        this.usernameSupplier = usernameSupplier != null ? usernameSupplier : ListenBrainzBridge::currentSpotifyUsername;
    }

    static OkHttpClient createDefaultClient() {
        return enforceHttpPolicy(new OkHttpClient());
    }

    static OkHttpClient enforceHttpPolicy(OkHttpClient base) {
        return base.newBuilder()
                .connectTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    private static ExecutorService createDefaultExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "SpotifyPlus-ListenBrainz");
            t.setDaemon(true);
            return t;
        });
    }

    private static String currentSpotifyUsername() {
        try {
            String refUser = References.spotifyUsername;
            if (refUser != null && !refUser.isBlank()) return refUser;
        } catch (Throwable ignored) {
        }
        try {
            String hookUser = PlayerHook.username;
            if (hookUser != null && !hookUser.isBlank()) return hookUser;
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static boolean isListenBrainzKey(String key) {
        return key != null && key.startsWith(KEY_PREFIX);
    }

    public static boolean isAuthorizedScript(String scriptId) {
        return ALLOWED_SCRIPT_ID.equals(scriptId);
    }

    public Object handle(Context context, String command, String scriptId, String key, Object rawValue) {
        if (!isListenBrainzKey(key) || !isAuthorizedScript(scriptId)) {
            return null;
        }
        SharedPreferences authPrefs = null;
        if (context != null) {
            try {
                credentialStore.ensurePrivateDirectory(context);
                authPrefs = ServiceCredentialStore.authPrefs(context);
            } catch (Throwable ignored) {
                authPrefs = null;
            }
        }
        return handleWithPrefs(authPrefs, command, scriptId, key, rawValue);
    }

    public Object handleWithPrefs(
            SharedPreferences authPrefs,
            String command,
            String scriptId,
            String key,
            Object rawValue
    ) {
        if (!isListenBrainzKey(key) || !isAuthorizedScript(scriptId)) {
            return null;
        }
        if ("get".equals(command)) {
            if (STATUS_KEY.equals(key)) {
                return buildStatusJson(authPrefs);
            }
            if (SUBMIT_RESULT_KEY.equals(key)) {
                synchronized (resultLock) {
                    return lastSubmitResultJson;
                }
            }
            // Never allow reading @listenbrainz/token or unknown keys.
            return null;
        }
        if ("set".equals(command)) {
            if (TOKEN_KEY.equals(key)) {
                if (authPrefs == null) return null;
                String rawToken = unwrapStringValue(rawValue);
                String username = safeUsername();
                credentialStore.saveListenBrainzToken(authPrefs, username, rawToken);
                return null;
            }
            if (SUBMIT_KEY.equals(key)) {
                dispatchSubmitAsync(authPrefs, rawValue);
                return null;
            }
            return null;
        }
        if ("remove".equals(command) || "delete".equals(command)) {
            if (TOKEN_KEY.equals(key) && authPrefs != null) {
                credentialStore.clearListenBrainzToken(authPrefs, safeUsername());
            }
            return null;
        }
        return null;
    }

    private String safeUsername() {
        try {
            String u = usernameSupplier.get();
            return u == null ? "" : u;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String buildStatusJson(SharedPreferences authPrefs) {
        JsonObject out = new JsonObject();
        String username = safeUsername();
        String accountKey = ServiceCredentialStore.accountKeyForUsername(username);
        if (authPrefs == null) {
            out.addProperty("available", false);
            out.addProperty("hasToken", false);
            out.addProperty("accountKey", accountKey);
            return out.toString();
        }
        boolean hasToken = credentialStore.hasListenBrainzToken(authPrefs, username);
        out.addProperty("available", true);
        out.addProperty("hasToken", hasToken);
        out.addProperty("accountKey", accountKey);
        return out.toString();
    }

    private void dispatchSubmitAsync(SharedPreferences authPrefs, Object rawValue) {
        String unwrapped = unwrapStringValue(rawValue);
        if (unwrapped == null || unwrapped.isBlank()) {
            publishSubmitResult("", "bad_request", 0, 0L);
            return;
        }
        byte[] envelopeBytes = unwrapped.getBytes(StandardCharsets.UTF_8);
        if (envelopeBytes.length > MAX_SUBMIT_PAYLOAD_BYTES + 2048) {
            publishSubmitResult(extractRequestIdFromPrefix(unwrapped), "bad_request", 0, 0L);
            return;
        }
        String requestId;
        String payloadJson;
        try {
            JsonElement parsed = JsonParser.parseString(unwrapped);
            if (!parsed.isJsonObject()) {
                publishSubmitResult("", "bad_request", 0, 0L);
                return;
            }
            JsonObject envelope = parsed.getAsJsonObject();
            requestId = extractSafeRequestId(envelope);
            if (requestId.isEmpty() || !envelope.has("payload") || !envelope.get("payload").isJsonObject()) {
                publishSubmitResult(requestId, "bad_request", 0, 0L);
                return;
            }
            JsonObject payloadObj = envelope.getAsJsonObject("payload");
            String listenType = payloadObj.has("listen_type") && payloadObj.get("listen_type").isJsonPrimitive()
                    ? payloadObj.get("listen_type").getAsString()
                    : "";
            if ((!"single".equals(listenType) && !"import".equals(listenType))
                    || !payloadObj.has("payload")
                    || !payloadObj.get("payload").isJsonArray()) {
                publishSubmitResult(requestId, "bad_request", 0, 0L);
                return;
            }
            payloadJson = payloadObj.toString();
            if (payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_SUBMIT_PAYLOAD_BYTES) {
                publishSubmitResult(requestId, "bad_request", 0, 0L);
                return;
            }
        } catch (Exception invalidJson) {
            publishSubmitResult("", "bad_request", 0, 0L);
            return;
        }

        final String finalRequestId = requestId;
        final String finalPayloadJson = payloadJson;
        final String usernameSnapshot = safeUsername();
        publishSubmitResult(finalRequestId, "pending", 0, 0L);

        try {
            executor.execute(() -> executeSubmit(authPrefs, usernameSnapshot, finalRequestId, finalPayloadJson));
        } catch (Exception rejected) {
            publishSubmitResult(finalRequestId, "retryable_error", 0, 0L);
        }
    }

    private void executeSubmit(
            SharedPreferences authPrefs,
            String username,
            String requestId,
            String payloadJson
    ) {
        if (authPrefs == null) {
            publishSubmitResult(requestId, "unauthorized", 401, 0L);
            return;
        }
        String token = credentialStore.loadListenBrainzToken(authPrefs, username);
        if (token == null || token.isEmpty()) {
            publishSubmitResult(requestId, "unauthorized", 401, 0L);
            return;
        }
        RequestBody body = RequestBody.create(payloadJson.getBytes(StandardCharsets.UTF_8), JSON_MEDIA_TYPE);
        Request request = new Request.Builder()
                .url(SUBMIT_URL)
                .header("Authorization", "Token " + token)
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(body)
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            int code = response.code();
            if (code == 200) {
                publishSubmitResult(requestId, "ok", code, 0L);
            } else if (code == 400) {
                publishSubmitResult(requestId, "bad_request", code, 0L);
            } else if (code == 401 || code == 403) {
                publishSubmitResult(requestId, "unauthorized", code, 0L);
            } else if (code == 429) {
                long retryAfterMs = parseRetryAfterMs(
                        response.header("Retry-After"),
                        response.header("X-RateLimit-Reset-In")
                );
                publishSubmitResult(requestId, "rate_limited", code, retryAfterMs);
            } else if (code >= 500 && code <= 599) {
                publishSubmitResult(requestId, "retryable_error", code, 0L);
            } else if (code >= 400 && code < 500) {
                publishSubmitResult(requestId, "bad_request", code, 0L);
            } else {
                publishSubmitResult(requestId, "retryable_error", code, 0L);
            }
        } catch (IOException ioFailure) {
            publishSubmitResult(requestId, "unknown", 0, 0L);
        } catch (Throwable unexpected) {
            publishSubmitResult(requestId, "unknown", 0, 0L);
        }
    }

    static long parseRetryAfterMs(String retryAfterHeader, String rateLimitResetInHeader) {
        Long parsed = tryParseDelayHeaderMs(retryAfterHeader);
        if (parsed == null) {
            parsed = tryParseDelayHeaderMs(rateLimitResetInHeader);
        }
        long raw = parsed != null ? parsed : DEFAULT_RATE_LIMIT_MS;
        return Math.max(MIN_RETRY_AFTER_MS, Math.min(MAX_RETRY_AFTER_MS, raw));
    }

    private static Long tryParseDelayHeaderMs(String headerValue) {
        if (headerValue == null) return null;
        String trimmed = headerValue.trim();
        if (trimmed.isEmpty()) return null;
        try {
            double seconds = Double.parseDouble(trimmed);
            if (Double.isFinite(seconds)) {
                return Math.round(seconds * 1000.0);
            }
        } catch (NumberFormatException ignored) {
        }
        try {
            Instant target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            long deltaMs = target.toEpochMilli() - System.currentTimeMillis();
            return deltaMs;
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String extractSafeRequestId(JsonObject envelope) {
        if (envelope == null || !envelope.has("requestId") || !envelope.get("requestId").isJsonPrimitive()) {
            return "";
        }
        return sanitizeRequestId(envelope.get("requestId").getAsString());
    }

    private static String extractRequestIdFromPrefix(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String prefix = raw.length() > 512 ? raw.substring(0, 512) : raw;
        int keyIdx = prefix.indexOf("\"requestId\"");
        if (keyIdx < 0) return "";
        int colonIdx = prefix.indexOf(':', keyIdx + 11);
        if (colonIdx < 0) return "";
        int openQuote = prefix.indexOf('"', colonIdx + 1);
        if (openQuote < 0) return "";
        int closeQuote = prefix.indexOf('"', openQuote + 1);
        if (closeQuote < 0) return "";
        return sanitizeRequestId(prefix.substring(openQuote + 1, closeQuote));
    }

    private static String sanitizeRequestId(String value) {
        if (value == null) return "";
        String raw = value.trim();
        if (raw.isEmpty() || raw.length() > 128) return "";
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c > 0x7E) return "";
        }
        return raw;
    }

    private static String unwrapStringValue(Object rawValue) {
        if (rawValue == null) return "";
        String s = String.valueOf(rawValue);
        String trimmed = s.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            try {
                JsonElement el = JsonParser.parseString(trimmed);
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    return el.getAsString();
                }
            } catch (Exception ignored) {
            }
        }
        return s;
    }

    private void publishSubmitResult(String requestId, String status, int httpStatus, long retryAfterMs) {
        String json = buildSubmitResultJson(requestId, status, httpStatus, retryAfterMs);
        synchronized (resultLock) {
            lastSubmitResultJson = json;
        }
    }

    private static String buildSubmitResultJson(String requestId, String status, int httpStatus, long retryAfterMs) {
        JsonObject out = new JsonObject();
        out.addProperty("requestId", requestId == null ? "" : requestId);
        out.addProperty("status", status == null ? "unknown" : status);
        out.addProperty("httpStatus", httpStatus);
        out.addProperty("retryAfterMs", Math.max(0L, retryAfterMs));
        return out.toString();
    }
}
