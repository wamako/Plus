package com.lenerd46.spotifyplus.hooks;

import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore.KeyProvider;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.HealthResult;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.Status;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class ExternalLyricsCredentialStoreTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder privateFiles = new org.junit.rules.TemporaryFolder();
    private MemPrefs prefs;
    private MemPrefs authPrefs;
    private InMemoryKeyProvider keyProvider;
    private ExternalLyricsCredentialStore store;
    private MockWebServer server;

    @Before
    public void setUp() throws Exception {
        prefs = new MemPrefs();
        authPrefs = new MemPrefs();
        keyProvider = new InMemoryKeyProvider();
        store = new ExternalLyricsCredentialStore(keyProvider);
        store.usePrivateDirectory(privateFiles.getRoot().toPath());
        server = new MockWebServer();
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void encryptsDecryptsWithAadEndpointBindingAndRejectsCorruptedOrLegacy() throws Exception {
        String epA = "https://lyrics-a.example.com:443/";
        String epB = "https://lyrics-b.example.com:443/";

        // Legacy plaintext token is ignored and never migrated
        authPrefs.edit().putString(ExternalLyricsCredentialStore.LEGACY_PLAINTEXT_KEY, "legacy-plain").apply();
        assertNull(store.loadCredential(authPrefs, epA));
        assertFalse(store.hasCredential(authPrefs, epA));

        // Save encrypted credential bound to epA
        assertTrue(store.saveCredential(authPrefs, epA, "plk_abc123_secretvalue999999"));
        assertFalse(authPrefs.contains(ExternalLyricsCredentialStore.LEGACY_PLAINTEXT_KEY));
        assertTrue(store.hasCredential(authPrefs, epA));
        assertEquals("plk_abc123_secretvalue999999", store.loadCredential(authPrefs, epA));

        // Cannot be decrypted for a different endpoint (AAD mismatch)
        assertNull(store.loadCredential(authPrefs, epB));
        authPrefs.edit().putString(ExternalLyricsCredentialStore.PREF_BOUND_ENDPOINT, epB).apply();
        assertNull(store.loadCredential(authPrefs, epB));
        authPrefs.edit().putString(ExternalLyricsCredentialStore.PREF_BOUND_ENDPOINT, epA).apply();
        var reopened = new ExternalLyricsCredentialStore(keyProvider);
        reopened.usePrivateDirectory(privateFiles.getRoot().toPath());
        assertEquals("plk_abc123_secretvalue999999", reopened.loadCredential(authPrefs, epA));

        // Corrupted ciphertext fails closed without erasing data on read
        assertFalse(authPrefs.contains(ExternalLyricsCredentialStore.PREF_CIPHERTEXT));
        var file = privateFiles.getRoot().toPath().resolve("spotifyplus-lyrics-key-v1.bin");
        var sealed = java.nio.file.Files.readAllBytes(file);
        sealed[0] ^= 1;
        java.nio.file.Files.write(file, sealed);
        assertNull(store.loadCredential(authPrefs, epA));
        assertFalse(store.hasCredential(authPrefs, epA));
    }

    @Test
    public void unavailableKeystoreFailsClosedWithoutPlaintextFallback() {
        KeyProvider broken = new KeyProvider() {
            @Override public SecretKey getOrCreateKey() throws Exception { throw new IllegalStateException("No keystore"); }
            @Override public SecretKey getExistingKey() throws Exception { throw new IllegalStateException("No keystore"); }
            @Override public void deleteKey() {}
        };
        var brokenStore = new ExternalLyricsCredentialStore(broken);
        assertFalse(brokenStore.saveCredential(authPrefs, "https://lyrics.example.com:443/", "plk_1_secret1234567890"));
        assertFalse(authPrefs.contains(ExternalLyricsCredentialStore.PREF_CIPHERTEXT));
        assertFalse(authPrefs.contains(ExternalLyricsCredentialStore.LEGACY_PLAINTEXT_KEY));
    }

    @Test
    public void authenticatedHealthCheckAttachesBearerHeaderAndAnonymousOmitsIt() throws Exception {
        OkHttpClient client = ExternalLyricsProvider.defaultClient().newBuilder()
                .dns(okhttp3.Dns.SYSTEM)
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .build();
        var provider = new ExternalLyricsProvider(new AtomicLong(1_000_000L)::get, client, true);
        String base = server.url("/").toString();

        // Anonymous mode: no Authorization header
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"schemaVersion\":1,\"status\":\"ok\",\"providerName\":\"Anon\"}"));
        HealthResult anon = provider.checkHealth(base, null, new LyricsSession());
        assertTrue(anon.ok());
        RecordedRequest req1 = server.takeRequest();
        assertNull(req1.getHeader("Authorization"));

        // Authenticated mode: attaches Bearer header
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"schemaVersion\":1,\"status\":\"ok\",\"providerName\":\"Authed\"}"));
        HealthResult authed = provider.checkHealth(base, "plk_id1_secret1234567890", new LyricsSession());
        assertTrue(authed.ok());
        RecordedRequest req2 = server.takeRequest();
        assertEquals("Bearer plk_id1_secret1234567890", req2.getHeader("Authorization"));

        // 401 -> DENIED
        server.enqueue(new MockResponse().setResponseCode(401));
        HealthResult denied = provider.checkHealth(base, "plk_id1_wrong", new LyricsSession());
        assertFalse(denied.ok());
        assertEquals(Status.DENIED, denied.status());
    }

    @Test
    public void bearerModeWithoutCredentialFailsClosedWithoutNetworkCall() {
        OkHttpClient client = ExternalLyricsProvider.defaultClient();
        var provider = new ExternalLyricsProvider(new AtomicLong(1_000_000L)::get, client, true);
        prefs.edit()
                .putBoolean(ExternalLyricsProvider.PREF_ENABLED, true)
                .putString(ExternalLyricsProvider.PREF_ENDPOINT, server.url("/").toString())
                .putString(ExternalLyricsProvider.PREF_AUTH_MODE, ExternalLyricsProvider.AUTH_MODE_BEARER)
                .apply();
        SpotifyTrack track = new SpotifyTrack("Synthetic", "Artist", "Album",
                "spotify:track:0123456789abcdefABCDEF", 0, "", 0, "", 180_000, false);

        var res = provider.lookup(prefs, authPrefs, track, 180_000, "", new LyricsSession());
        assertEquals(Status.DENIED, res.status());
        assertEquals(0, server.getRequestCount());
    }

    private ExternalLyricsProvider configured(String base) {
        prefs.edit().putBoolean(ExternalLyricsProvider.PREF_ENABLED, true)
                .putString(ExternalLyricsProvider.PREF_ENDPOINT, base)
                .putString(ExternalLyricsProvider.PREF_AUTH_MODE, ExternalLyricsProvider.AUTH_MODE_BEARER).apply();
        return new ExternalLyricsProvider(System::currentTimeMillis,
                ExternalLyricsProvider.defaultClient().newBuilder().dns(okhttp3.Dns.SYSTEM).build(),
                true, store, authPrefs);
    }

    private static SpotifyTrack synthetic() {
        return new SpotifyTrack("Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection",
                "spotify:track:0123456789abcdefABCDEF", 0, "", 0, "", 180_000, false);
    }

    @Test public void configuredHealthAndComparisonRequireTheSameBoundKey() throws Exception {
        String base = server.url("/base/").toString();
        var provider = configured(base);
        assertEquals(Status.DENIED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
        assertEquals("https://example.com/path", ExternalLyricsProvider.normalizeEndpointKey("https://EXAMPLE.com:443/path/"));
        String key = ExternalLyricsProvider.normalizeEndpointKey(base);
        assertTrue(store.saveCredential(authPrefs, key, "synthetic-key"));
        assertFalse(store.saveCredential(authPrefs, key, "bad key"));
        assertFalse(store.saveCredential(authPrefs, key, "nonascii-\u2603"));
        assertFalse(authPrefs.getAll().containsValue("synthetic-key"));
        server.enqueue(new MockResponse().setResponseCode(403));
        assertEquals(Status.DENIED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
        assertEquals("Bearer synthetic-key", server.takeRequest().getHeader("Authorization"));
        server.enqueue(new MockResponse().setResponseCode(401));
        assertEquals(Status.DENIED, provider.lookupVersion(prefs, synthetic(), 180000, "", new LyricsSession(), "v1").status());
        var request = server.takeRequest();
        assertEquals("Bearer synthetic-key", request.getHeader("Authorization"));
        assertNull(request.getHeader("Cookie"));
        assertEquals("/base/v1/lyrics/lookup", request.getPath());
        assertFalse(request.getBody().readUtf8().contains("synthetic-key"));
        prefs.edit().putString(ExternalLyricsProvider.PREF_ENDPOINT, server.url("/other").toString()).apply();
        assertEquals(Status.DENIED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
        prefs.edit().putString(ExternalLyricsProvider.PREF_AUTH_MODE, "unknown").apply();
        assertEquals(Status.DENIED, provider.lookup(prefs, synthetic(), 180000, "", new LyricsSession()).status());
        assertEquals(2, server.getRequestCount());
    }

    @Test public void missingKeyNeverFallsBackOrDeletesOnRead() {
        String base = server.url("/").toString();
        var provider = configured(base);
        assertTrue(store.saveCredential(authPrefs, ExternalLyricsProvider.normalizeEndpointKey(base), "synthetic-key"));
        keyProvider.deleteKey();
        assertEquals(Status.DENIED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
        assertEquals(1, privateFiles.getRoot().list().length);
        assertEquals(0, server.getRequestCount());
        store.clearCredential(authPrefs);
        assertTrue(authPrefs.getAll().isEmpty());
        assertEquals(0, privateFiles.getRoot().list().length);
    }

    @Test(timeout = 30000) public void managedPythonBackendInteroperability() throws Exception {
        runBackend(false);
    }

    @Test(timeout = 30000) public void comparisonKeepsPrimaryAndFetchesExplicitUpstream() throws Exception {
        runBackend(true);
    }

    private void runBackend(boolean compare) throws Exception {
        String python = System.getenv("PLUS_TEST_PYTHON");
        org.junit.Assume.assumeTrue(python != null && !python.isBlank());
        var dir = java.nio.file.Path.of("services/lyrics-backend");
        if (!java.nio.file.Files.exists(dir)) dir = java.nio.file.Path.of("..").resolve(dir);
        var builder = new ProcessBuilder(python, "-u", "tests/managed_loopback.py")
                .directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put("PYTHONPATH", dir.resolve("src").toAbsolutePath().toString());
        if (compare) builder.command().add("--compare");
        var process = builder.start();
        try (var input = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()));
             var commands = new java.io.PrintWriter(process.getOutputStream(), true)) {
            String base = input.readLine();
            assertNotNull(base);
            String key = ExternalLyricsProvider.normalizeEndpointKey(base);
            var provider = configured(base);
            assertTrue(store.saveCredential(authPrefs, key, input.readLine()));
            if (compare) {
                var primary = provider.compareVersions(prefs, synthetic(), 180000, "es", new LyricsSession());
                assertEquals(Status.HIT, primary.status());
                assertEquals("synth-track1-lrc-v1", primary.versionId());
                assertEquals(2, primary.candidates().size());
                var ttml = primary.candidates().get(0).versionId();
                assertTrue(ttml.startsWith("amll:"));
                var timed = provider.lookupVersion(prefs, synthetic(), 180000, "es", new LyricsSession(), ttml);
                assertEquals(Status.HIT, timed.status());
                assertEquals("Syllable", timed.lyrics().get("Type").getAsString());
                var version = primary.candidates().get(1).versionId();
                assertEquals("lrclib:71", version);
                var preview = provider.lookupVersion(prefs, synthetic(), 180000, "es", new LyricsSession(), version);
                assertEquals(Status.HIT, preview.status());
                assertEquals("LRCLIB", preview.providerName());
                assertEquals("Line", preview.lyrics().get("Type").getAsString());
                assertFalse(provider.lookupVersion(prefs, synthetic(), 180000, "es", new LyricsSession(), version).fromCache());
            } else {
                assertTrue(provider.checkConfiguredHealth(prefs, new LyricsSession()).ok());
                var result = provider.lookup(prefs, synthetic(), 180000, "es", new LyricsSession());
                assertEquals(Status.HIT, result.status());
                assertTrue(provider.lookup(prefs, synthetic(), 180000, "es", new LyricsSession()).fromCache());
                assertEquals(Status.HIT, provider.lookupVersion(prefs, synthetic(), 180000, "es",
                        new LyricsSession(), "synth-track1-lrc-v1").status());
                assertEquals(Status.RATE_LIMITED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
                commands.println("rotate");
                String replacement = input.readLine();
                assertEquals(Status.DENIED, provider.checkConfiguredHealth(prefs, new LyricsSession()).status());
                assertTrue(store.saveCredential(authPrefs, key, replacement));
                var refreshed = provider.lookup(prefs, synthetic(), 180000, "es", new LyricsSession());
                assertEquals(Status.HIT, refreshed.status());
                assertFalse(refreshed.fromCache());
                commands.println("revoke");
                assertEquals("True", input.readLine());
                provider.clearCache();
                assertEquals(Status.DENIED, provider.lookup(prefs, synthetic(), 180000, "es", new LyricsSession()).status());
            }
        } finally {
            if (!process.waitFor(4, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
        }
        assertEquals(0, process.exitValue());
    }

    private static final class InMemoryKeyProvider implements KeyProvider {
        private SecretKey key;

        @Override public SecretKey getOrCreateKey() throws Exception {
            if (key == null) {
                KeyGenerator gen = KeyGenerator.getInstance("AES");
                gen.init(256);
                key = gen.generateKey();
            }
            return key;
        }

        @Override public SecretKey getExistingKey() { return key; }
        @Override public void deleteKey() { key = null; }
    }

    private static final class MemPrefs implements android.content.SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();
        @Override public Map<String, ?> getAll() { return new HashMap<>(values); }
        @Override public String getString(String k, String d) { Object v = values.get(k); return v instanceof String s ? s : d; }
        @Override public Set<String> getStringSet(String k, Set<String> d) { return d; }
        @Override public int getInt(String k, int d) { Object v = values.get(k); return v instanceof Integer i ? i : d; }
        @Override public long getLong(String k, long d) { Object v = values.get(k); return v instanceof Long l ? l : d; }
        @Override public float getFloat(String k, float d) { Object v = values.get(k); return v instanceof Float f ? f : d; }
        @Override public boolean getBoolean(String k, boolean d) { Object v = values.get(k); return v instanceof Boolean b ? b : d; }
        @Override public boolean contains(String k) { return values.containsKey(k); }
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> p = new HashMap<>();
                @Override public Editor putString(String k, String v) { p.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { return this; }
                @Override public Editor putInt(String k, int v) { p.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { p.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { p.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { p.put(k, v); return this; }
                @Override public Editor remove(String k) { p.put(k, null); return this; }
                @Override public Editor clear() { values.clear(); return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    for (var e : p.entrySet()) {
                        if (e.getValue() == null) values.remove(e.getKey());
                        else values.put(e.getKey(), e.getValue());
                    }
                }
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    }
}
