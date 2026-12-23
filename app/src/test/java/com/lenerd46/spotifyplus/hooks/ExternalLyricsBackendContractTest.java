package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.HealthResult;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.LookupResult;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.Status;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Cross-language interoperability test feeding Python-backend-generated synthetic contract
 * fixtures through the actual Android ExternalLyricsProvider parser and MockWebServer.
 */
public class ExternalLyricsBackendContractTest {
    private MockWebServer server;
    private ExternalLyricsProvider provider;
    private JsonObject fixtures;
    private MemPrefs prefs;

    @Before
    public void setUp() throws Exception {
        Path p = Path.of("services/lyrics-backend/tests/fixtures/contract-fixtures.json");
        if (!Files.exists(p)) p = Path.of("../services/lyrics-backend/tests/fixtures/contract-fixtures.json");
        fixtures = JsonParser.parseString(new String(Files.readAllBytes(p), StandardCharsets.UTF_8)).getAsJsonObject();

        server = new MockWebServer();
        server.start();
        OkHttpClient client = ExternalLyricsProvider.defaultClient().newBuilder()
                .dns(okhttp3.Dns.SYSTEM)
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .build();
        provider = new ExternalLyricsProvider(new AtomicLong(1_000_000L)::get, client, true);
        prefs = new MemPrefs();
        prefs.edit()
                .putBoolean(ExternalLyricsProvider.PREF_ENABLED, true)
                .putString(ExternalLyricsProvider.PREF_ENDPOINT, server.url("/").toString())
                .apply();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private void enqueue(String key) {
        JsonObject f = fixtures.getAsJsonObject(key);
        server.enqueue(new MockResponse()
                .setResponseCode(f.get("status").getAsInt())
                .setBody(f.getAsJsonObject("body").toString()));
    }

    @Test
    public void pythonBackendHealthAndHitsAreAcceptedByAndroid() {
        enqueue("health");
        HealthResult health = provider.checkHealth(server.url("/").toString(), new LyricsSession());
        assertTrue(health.ok());
        assertEquals("Plus Local Lyrics", health.providerName());

        // LRC + tagged translation + romanization
        enqueue("lrcHit");
        SpotifyTrack t1 = new SpotifyTrack("Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection",
                "spotify:track:0123456789abcdefABCDEF", 0, "", 0, "", 180_000, false);
        LookupResult r1 = provider.lookup(prefs, t1, 180_000, "es", new LyricsSession());
        assertEquals(Status.HIT, r1.status());
        assertEquals("Line", r1.lyrics().get("Type").getAsString());
        var line = r1.lyrics().getAsJsonArray("Content").get(0).getAsJsonObject();
        assertEquals("es", line.get("TranslationLanguage").getAsString());
        assertEquals("Primera linea sintetica del horizonte", line.get("TranslatedText").getAsString());
        assertEquals("Furst sin-thet-ik ho-ri-zon lain", line.get("RomanizedText").getAsString());
        assertEquals("https://lyrics.example.invalid/synth-track1", r1.attributionUrl());

        // ESLRC explicit version selection
        enqueue("eslrcHit");
        SpotifyTrack t2 = new SpotifyTrack("Dual Version Fixture", "Synthetic Duo", "Fixture Album",
                "spotify:track:1111111111111111111111", 0, "", 0, "", 200_000, false);
        LookupResult r2 = provider.lookupVersion(prefs, t2, 200_000, "", new LyricsSession(), "synth-track2-word-v2");
        assertEquals(Status.HIT, r2.status());
        assertEquals("Syllable", r2.lyrics().get("Type").getAsString());

        // TTML
        enqueue("ttmlHit");
        SpotifyTrack t3 = new SpotifyTrack("TTML Fixture", "Synthetic Soloist", "TTML Album",
                "spotify:track:2222222222222222222222", 0, "", 0, "", 120_000, false);
        LookupResult r3 = provider.lookup(prefs, t3, 120_000, "", new LyricsSession());
        assertEquals(Status.HIT, r3.status());
        assertEquals("Syllable", r3.lyrics().get("Type").getAsString());

        // RichSync
        enqueue("richsyncHit");
        SpotifyTrack t4 = new SpotifyTrack("RichSync Fixture", "Synthetic Band", "RichSync Album",
                "spotify:track:3333333333333333333333", 0, "", 0, "", 150_000, false);
        LookupResult r4 = provider.lookup(prefs, t4, 150_000, "", new LyricsSession());
        assertEquals(Status.HIT, r4.status());
        assertEquals("Syllable", r4.lyrics().get("Type").getAsString());
    }

    @Test public void plainAndYrcTimingAreDistinct() {
        for (String key : new String[]{"plainHit", "yrcHit"}) {
            enqueue(key);
            boolean plain = key.equals("plainHit");
            String id = (plain ? "4" : "5").repeat(22);
            var track = new SpotifyTrack("Fixture", "Unit", "Set", "spotify:track:" + id,
                    0, "", 0, "", 30000, false);
            var hit = provider.lookup(prefs, track, 30000, "", new LyricsSession());
            assertEquals(Status.HIT, hit.status());
            assertEquals(plain ? "Static" : "Syllable", hit.lyrics().get("Type").getAsString());
            if (plain) assertEquals("Alpha Ω", hit.lyrics().getAsJsonArray("Lines").get(0)
                    .getAsJsonObject().get("Text").getAsString());
        }
    }

    @Test
    public void pythonBackendAmbiguousAndErrorOutcomesMapCleanly() {
        SpotifyTrack t2 = new SpotifyTrack("Dual Version Fixture", "Synthetic Duo", "Fixture Album",
                "spotify:track:1111111111111111111111", 0, "", 0, "", 200_000, false);

        enqueue("ambiguous");
        LookupResult amb = provider.lookup(prefs, t2, 200_000, "", new LyricsSession());
        assertEquals(Status.AMBIGUOUS, amb.status());
        assertEquals(2, amb.candidates().size());

        enqueue("miss");
        assertEquals(Status.MISS, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("mismatch");
        assertEquals(Status.MISMATCH, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("invalid");
        assertEquals(Status.INVALID, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("unsupported");
        assertEquals(Status.UNSUPPORTED, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("denied");
        assertEquals(Status.DENIED, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("restricted");
        assertEquals(Status.RESTRICTED, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("quota");
        assertEquals(Status.QUOTA, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("rateLimited");
        assertEquals(Status.RATE_LIMITED, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
        enqueue("transient");
        assertEquals(Status.TRANSIENT, provider.lookup(prefs, t2, 200_000, "", new LyricsSession()).status());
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
