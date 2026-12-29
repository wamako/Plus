package com.lenerd46.spotifyplus.api2;

import android.content.SharedPreferences;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class ServiceCredentialStoreTest {
    private Path tempDir;
    private InMemoryKeyProvider keyProvider;
    private ServiceCredentialStore store;
    private InMemorySharedPreferences authPrefs;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("service-cred-store-test-");
        keyProvider = new InMemoryKeyProvider();
        store = new ServiceCredentialStore(keyProvider);
        store.usePrivateDirectory(tempDir);
        authPrefs = new InMemorySharedPreferences();
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            try (var stream = Files.walk(tempDir)) {
                stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @Test
    public void roundTripEncryptDecryptAndNoPlaintextPersistence() throws Exception {
        String token = "12345678-1234-4abc-8def-1234567890ab";
        assertTrue(store.saveListenBrainzToken(authPrefs, "AliceUser", token));
        assertTrue(store.hasListenBrainzToken(authPrefs, "AliceUser"));
        assertEquals(token, store.loadListenBrainzToken(authPrefs, "aliceuser "));

        // Verify neither SharedPreferences nor sealed file contains plaintext token or raw username.
        for (Map.Entry<String, ?> entry : authPrefs.getAll().entrySet()) {
            assertFalse(entry.getKey().toLowerCase().contains("aliceuser"));
            String val = String.valueOf(entry.getValue());
            assertFalse(val.contains(token));
            assertFalse(val.toLowerCase().contains("aliceuser"));
        }
        String accountKey = ServiceCredentialStore.accountKeyForUsername("AliceUser");
        Path sealed = tempDir.resolve(
                ServiceCredentialStore.SEALED_FILE_PREFIX + accountKey + ServiceCredentialStore.SEALED_FILE_SUFFIX);
        assertTrue(Files.isRegularFile(sealed));
        String sealedRaw = new String(Files.readAllBytes(sealed), StandardCharsets.ISO_8859_1);
        assertFalse(sealedRaw.contains(token));
    }

    @Test
    public void hashedAccountScopingAndDefaultFallback() {
        assertEquals("default", ServiceCredentialStore.accountKeyForUsername(null));
        assertEquals("default", ServiceCredentialStore.accountKeyForUsername("   "));

        String aliceKey = ServiceCredentialStore.accountKeyForUsername("Alice");
        String aliceNormalizedKey = ServiceCredentialStore.accountKeyForUsername("  alice ");
        String bobKey = ServiceCredentialStore.accountKeyForUsername("Bob");
        assertEquals(16, aliceKey.length());
        assertTrue(aliceKey.matches("[0-9a-f]{16}"));
        assertEquals(aliceKey, aliceNormalizedKey);
        assertNotEquals(aliceKey, bobKey);

        String aliceToken = "aaaaaaaa-1111-4222-8333-444444444444";
        String bobToken = "bbbbbbbb-1111-4222-8333-444444444444";
        String defaultToken = "dddddddd-1111-4222-8333-444444444444";

        assertTrue(store.saveListenBrainzToken(authPrefs, "Alice", aliceToken));
        assertTrue(store.saveListenBrainzToken(authPrefs, "Bob", bobToken));
        assertTrue(store.saveListenBrainzToken(authPrefs, "", defaultToken));

        assertEquals(aliceToken, store.loadListenBrainzToken(authPrefs, "alice"));
        assertEquals(bobToken, store.loadListenBrainzToken(authPrefs, "BOB"));
        assertEquals(defaultToken, store.loadListenBrainzToken(authPrefs, null));

        // Clearing Alice keeps Bob and Default intact and retains Keystore key.
        store.clearListenBrainzToken(authPrefs, "Alice");
        assertFalse(store.hasListenBrainzToken(authPrefs, "Alice"));
        assertEquals(bobToken, store.loadListenBrainzToken(authPrefs, "Bob"));
        assertEquals(defaultToken, store.loadListenBrainzToken(authPrefs, ""));
        assertNotNull(keyProvider.key);

        // Clearing remaining accounts deletes the Keystore key too.
        store.clearListenBrainzToken(authPrefs, "Bob");
        store.clearListenBrainzToken(authPrefs, "");
        assertFalse(store.hasListenBrainzToken(authPrefs, "Bob"));
        assertFalse(store.hasListenBrainzToken(authPrefs, ""));
        assertNull(keyProvider.key);
    }

    @Test
    public void rejectsInvalidTokensAndRedactsSecrets() {
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", null));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", ""));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", "short"));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", "Token abcdefgh1234"));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", "validtoken123\r\nX-Inject: 1"));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", "validtoken123\nsecondline"));
        assertFalse(store.saveListenBrainzToken(authPrefs, "Alice", "a".repeat(257)));
        assertFalse(store.hasListenBrainzToken(authPrefs, "Alice"));

        // Base64-padded tokens without whitespace/control chars are accepted.
        String b64Token = "YWJjZGVmZ2hpamtsbW5vcA==";
        assertTrue(store.saveListenBrainzToken(authPrefs, "Alice", b64Token));
        assertEquals(b64Token, store.loadListenBrainzToken(authPrefs, "Alice"));
        store.clearListenBrainzToken(authPrefs, "Alice");

        String secret = "secret-lb-token-99887766";
        assertEquals("[redacted]", ServiceCredentialStore.redactToken(secret));
        String redacted = ServiceCredentialStore.redactSecrets(
                "Authorization: Token " + secret + " failed for " + secret,
                secret);
        assertFalse(redacted.contains(secret));
        assertTrue(redacted.contains("[redacted]"));
    }

    @Test
    public void backupHelperExcludesServiceAuthPrefs() {
        assertEquals("SpotifyPlusServiceAuth", ServiceCredentialStore.AUTH_PREFS_NAME);
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusServiceAuth", Set.of()));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName(
                "SpotifyPlusServiceAuth", Set.of("SpotifyPlusServiceAuth")));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusExternalLyricsAuth", Set.of()));
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("com.wamako.suite", Set.of()));
    }

    @Test
    public void bridgeEnforcesScriptAllowlistAndNeverExposesToken() {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            ListenBrainzBridge bridge = new ListenBrainzBridge(
                    store,
                    new OkHttpClient(),
                    exec,
                    () -> "Alice"
            );
            String token = "12345678-aaaa-4bbb-8ccc-1234567890ef";

            // Unauthorized scripts are completely blocked.
            assertNull(bridge.handleWithPrefs(authPrefs, "get", "com.wamako.playlistplus", "@listenbrainz/status", null));
            assertNull(bridge.handleWithPrefs(authPrefs, "get", "com.lenerd.settings", "@listenbrainz/status", null));
            assertNull(bridge.handleWithPrefs(authPrefs, "set", "com.wamako.playlistplus", "@listenbrainz/token", token));
            assertFalse(store.hasListenBrainzToken(authPrefs, "Alice"));

            // Authorized script can save token and read status without token leakage.
            bridge.handleWithPrefs(
                    authPrefs, "set", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/token", "\"" + token + "\"");
            assertTrue(store.hasListenBrainzToken(authPrefs, "Alice"));
            assertNull(bridge.handleWithPrefs(
                    authPrefs, "get", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/token", null));

            String statusRaw = (String) bridge.handleWithPrefs(
                    authPrefs, "get", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/status", null);
            assertNotNull(statusRaw);
            assertFalse(statusRaw.contains(token));
            assertFalse(statusRaw.toLowerCase().contains("alice"));
            JsonObject status = JsonParser.parseString(statusRaw).getAsJsonObject();
            assertTrue(status.get("available").getAsBoolean());
            assertTrue(status.get("hasToken").getAsBoolean());
            assertEquals(ServiceCredentialStore.accountKeyForUsername("Alice"), status.get("accountKey").getAsString());

            // Remove clears token.
            bridge.handleWithPrefs(
                    authPrefs, "remove", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/token", null);
            assertFalse(store.hasListenBrainzToken(authPrefs, "Alice"));
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    public void bridgeMapsHttpStatusesAndTimeoutAsyncWithoutLeakingToken() throws Exception {
        String token = "99999999-aaaa-4bbb-8ccc-1234567890ef";
        assertTrue(store.saveListenBrainzToken(authPrefs, "Alice", token));

        AtomicReference<Request> capturedRequest = new AtomicReference<>();
        AtomicReference<String> mode = new AtomicReference<>("200");
        AtomicInteger callCount = new AtomicInteger();

        Interceptor fakeNetwork = chain -> {
            Request req = chain.request();
            capturedRequest.set(req);
            callCount.incrementAndGet();
            String m = mode.get();
            if ("timeout".equals(m)) {
                throw new SocketTimeoutException("Simulated timeout with " + token);
            }
            int code = switch (m) {
                case "200" -> 200;
                case "400" -> 400;
                case "401" -> 401;
                case "403" -> 403;
                case "429-retry", "429-reset", "429-high", "429-low" -> 429;
                case "500" -> 500;
                default -> 503;
            };
            Response.Builder builder = new Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Mock")
                    .body(ResponseBody.create("{\"echo\":\"" + token + "\"}", MediaType.parse("application/json")));
            if ("429-retry".equals(m)) builder.header("Retry-After", "42");
            if ("429-reset".equals(m)) builder.header("X-RateLimit-Reset-In", "17");
            if ("429-high".equals(m)) builder.header("Retry-After", "9999");
            if ("429-low".equals(m)) builder.header("Retry-After", "0");
            return builder.build();
        };

        OkHttpClient mockClient = new OkHttpClient.Builder().addInterceptor(fakeNetwork).build();
        CountDownLatch asyncThreadCheck = new CountDownLatch(1);
        AtomicReference<String> execThreadName = new AtomicReference<>();
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
            execThreadName.set(Thread.currentThread().getName());
            asyncThreadCheck.countDown();
            r.run();
        }, "Test-LB-Worker"));

        try {
            ListenBrainzBridge bridge = new ListenBrainzBridge(store, mockClient, exec, () -> "Alice");
            String payloadTemplate = "{\"requestId\":\"%s\",\"payload\":{\"listen_type\":\"single\",\"payload\":[{\"listened_at\":1700000000,\"track_metadata\":{\"artist_name\":\"A\",\"track_name\":\"T\"}}]}}";

            // 200 -> ok + verify request URL, headers, async execution
            mode.set("200");
            JsonObject res200 = submitAndAwait(bridge, "req-200", String.format(payloadTemplate, "req-200"), token);
            assertEquals("ok", res200.get("status").getAsString());
            assertEquals(200, res200.get("httpStatus").getAsInt());
            assertTrue(asyncThreadCheck.await(2, TimeUnit.SECONDS));
            assertEquals("Test-LB-Worker", execThreadName.get());
            Request req = capturedRequest.get();
            assertNotNull(req);
            assertEquals(ListenBrainzBridge.SUBMIT_URL, req.url().toString());
            assertEquals("POST", req.method());
            assertEquals("Token " + token, req.header("Authorization"));
            assertTrue(req.header("Content-Type").startsWith("application/json"));
            assertTrue(req.header("User-Agent").contains("SpotifyPlus"));

            // 400 -> bad_request
            mode.set("400");
            JsonObject res400 = submitAndAwait(bridge, "req-400", String.format(payloadTemplate, "req-400"), token);
            assertEquals("bad_request", res400.get("status").getAsString());
            assertEquals(400, res400.get("httpStatus").getAsInt());

            // 401 & 403 -> unauthorized
            mode.set("401");
            JsonObject res401 = submitAndAwait(bridge, "req-401", String.format(payloadTemplate, "req-401"), token);
            assertEquals("unauthorized", res401.get("status").getAsString());
            assertEquals(401, res401.get("httpStatus").getAsInt());

            mode.set("403");
            JsonObject res403 = submitAndAwait(bridge, "req-403", String.format(payloadTemplate, "req-403"), token);
            assertEquals("unauthorized", res403.get("status").getAsString());
            assertEquals(403, res403.get("httpStatus").getAsInt());

            // 429 -> rate_limited with clamping 1s..300s
            mode.set("429-retry");
            JsonObject res429 = submitAndAwait(bridge, "req-429-a", String.format(payloadTemplate, "req-429-a"), token);
            assertEquals("rate_limited", res429.get("status").getAsString());
            assertEquals(42_000L, res429.get("retryAfterMs").getAsLong());

            mode.set("429-reset");
            JsonObject res429Reset = submitAndAwait(bridge, "req-429-b", String.format(payloadTemplate, "req-429-b"), token);
            assertEquals(17_000L, res429Reset.get("retryAfterMs").getAsLong());

            mode.set("429-high");
            JsonObject res429High = submitAndAwait(bridge, "req-429-c", String.format(payloadTemplate, "req-429-c"), token);
            assertEquals(300_000L, res429High.get("retryAfterMs").getAsLong());

            mode.set("429-low");
            JsonObject res429Low = submitAndAwait(bridge, "req-429-d", String.format(payloadTemplate, "req-429-d"), token);
            assertEquals(1_000L, res429Low.get("retryAfterMs").getAsLong());

            // 500 -> retryable_error
            mode.set("500");
            JsonObject res500 = submitAndAwait(bridge, "req-500", String.format(payloadTemplate, "req-500"), token);
            assertEquals("retryable_error", res500.get("status").getAsString());
            assertEquals(500, res500.get("httpStatus").getAsInt());

            // Timeout IOException -> unknown
            mode.set("timeout");
            JsonObject resTimeout = submitAndAwait(bridge, "req-io", String.format(payloadTemplate, "req-io"), token);
            assertEquals("unknown", resTimeout.get("status").getAsString());
            assertEquals(0, resTimeout.get("httpStatus").getAsInt());

            // Oversized payload (> 256 KB) rejected locally without network call.
            int beforeCalls = callCount.get();
            String bigTrack = "x".repeat(265_000);
            String bigEnvelope = "{\"requestId\":\"req-big\",\"payload\":{\"listen_type\":\"single\",\"payload\":[{\"listened_at\":1700000000,\"track_metadata\":{\"artist_name\":\"A\",\"track_name\":\"" + bigTrack + "\"}}]}}";
            JsonObject resBig = submitAndAwait(bridge, "req-big", bigEnvelope, token);
            assertEquals("bad_request", resBig.get("status").getAsString());
            assertEquals(beforeCalls, callCount.get());

            // Verify HTTP policy defaults enforce no redirects and 15s timeouts.
            OkHttpClient enforced = ListenBrainzBridge.createDefaultClient();
            assertFalse(enforced.followRedirects());
            assertFalse(enforced.followSslRedirects());
            assertEquals(15_000, enforced.connectTimeoutMillis());
            assertEquals(15_000, enforced.readTimeoutMillis());
            assertEquals(15_000, enforced.writeTimeoutMillis());
        } finally {
            exec.shutdownNow();
        }
    }

    private JsonObject submitAndAwait(ListenBrainzBridge bridge, String reqId, String rawEnvelope, String secretToken)
            throws Exception {
        bridge.handleWithPrefs(authPrefs, "set", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/submit", rawEnvelope);
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            String raw = (String) bridge.handleWithPrefs(
                    authPrefs, "get", ListenBrainzBridge.ALLOWED_SCRIPT_ID, "@listenbrainz/submit-result", null);
            assertNotNull(raw);
            assertFalse("Submit result must never leak token", raw.contains(secretToken));
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            if (reqId.equals(obj.get("requestId").getAsString()) && !"pending".equals(obj.get("status").getAsString())) {
                return obj;
            }
            Thread.sleep(10);
        }
        fail("Timed out waiting for submit result for " + reqId);
        return null;
    }

    private static final class InMemoryKeyProvider implements ServiceCredentialStore.KeyProvider {
        SecretKey key;

        @Override
        public SecretKey getOrCreateKey() throws Exception {
            if (key == null) {
                KeyGenerator gen = KeyGenerator.getInstance("AES");
                gen.init(256);
                key = gen.generateKey();
            }
            return key;
        }

        @Override
        public SecretKey getExistingKey() {
            return key;
        }

        @Override
        public void deleteKey() {
            key = null;
        }
    }

    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();

        @Override
        public synchronized Map<String, ?> getAll() {
            return new HashMap<>(data);
        }

        @Override
        public synchronized String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String s ? s : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set<?> s ? new HashSet<>((Set<String>) s) : defValues;
        }

        @Override
        public synchronized int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer i ? i : defValue;
        }

        @Override
        public synchronized long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long l ? l : defValue;
        }

        @Override
        public synchronized float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float f ? f : defValue;
        }

        @Override
        public synchronized boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean b ? b : defValue;
        }

        @Override
        public synchronized boolean contains(String key) {
            return data.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> puts = new HashMap<>();
                private final Set<String> removals = new HashSet<>();
                private boolean clearAll = false;

                @Override
                public Editor putString(String key, String value) {
                    if (value == null) removals.add(key);
                    else puts.put(key, value);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    puts.put(key, values == null ? null : new HashSet<>(values));
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    puts.put(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    puts.put(key, value);
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    puts.put(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    puts.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    removals.add(key);
                    puts.remove(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    clearAll = true;
                    puts.clear();
                    removals.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    synchronized (InMemorySharedPreferences.this) {
                        if (clearAll) data.clear();
                        for (String r : removals) data.remove(r);
                        data.putAll(puts);
                    }
                    return true;
                }

                @Override
                public void apply() {
                    commit();
                }
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }
    }
}
