package com.lenerd46.spotifyplus.hooks;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.api2.Api2Runtime;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStore.KeyProvider;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.CancelHandle;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.FindResult;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.ManualInput;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.MeaningResult;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.Options;
import com.lenerd46.spotifyplus.hooks.GeniusMeaningClient.Status;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GeniusMeaningClientTest {
    private static final String TEST_TOKEN = "genius_test_client_access_token_abc123XYZ";

    @Rule
    public final TemporaryFolder privateFiles = new TemporaryFolder();

    private MockWebServer server;
    private AtomicLong clockMs;
    private GeniusMeaningClient client;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        clockMs = new AtomicLong(1_000_000L);
        OkHttpClient http = new OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .build();
        client = new GeniusMeaningClient(server.url("/"), http, clockMs::get, true);
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private static SpotifyTrack track(String title, String artist) {
        return new SpotifyTrack(title, artist, "Album",
                "spotify:track:0123456789abcdefABCDEF", 0, "", 0, "", 210_000, false);
    }

    private static Options enabledOpts() {
        return Options.builder().enabled(true).token(TEST_TOKEN).build();
    }

    @Test
    public void conservativeMatchingMatchesExactFeaturingLeadingTheAndMultiArtist() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{
                    "id":378195,
                    "title":"HUMBLE.",
                    "full_title":"HUMBLE. by Kendrick Lamar",
                    "primary_artist":{"name":"Kendrick Lamar"},
                    "artist_names":"Kendrick Lamar",
                    "url":"https://genius.com/Kendrick-lamar-humble-lyrics",
                    "path":"/Kendrick-lamar-humble-lyrics"
                  }}
                ]}}
                """));
        FindResult res = client.findSong(track("HUMBLE.", "Kendrick Lamar"), enabledOpts());
        assertTrue(res.ok());
        assertTrue(res.matched());
        assertEquals(Status.MATCHED, res.status());
        assertEquals(378195L, res.song().id());
        assertEquals(1.0, res.confidence(), 0.001);
        assertFalse(res.fromCache());
        RecordedRequest req = server.takeRequest();
        assertEquals("Bearer " + TEST_TOKEN, req.getHeader("Authorization"));
        assertTrue(req.getPath().startsWith("/search?q="));

        // Featuring segment + leading "The" + multi-artist primary artist
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{
                    "id":5001,
                    "title":"Starboy",
                    "primary_artist":{"name":"Weeknd"},
                    "artist_names":"The Weeknd & Daft Punk",
                    "url":"https://genius.com/The-weeknd-starboy-lyrics",
                    "path":"/The-weeknd-starboy-lyrics"
                  }}
                ]}}
                """));
        FindResult featRes = client.findSong(track("Starboy (feat. Daft Punk)", "The Weeknd"), enabledOpts());
        assertTrue(featRes.matched());
        assertEquals(5001L, featRes.song().id());
        assertTrue(featRes.confidence() >= 0.85);
    }

    @Test
    public void rejectsCoversTributesRemastersLiveRemixesMetaArtistsAndAmbiguousHits() {
        // Cover / tribute / live / remaster / meta-artist must all be rejected for studio track
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{"id":1,"title":"Bohemian Rhapsody (Cover)","primary_artist":{"name":"Queen"},"url":"https://genius.com/songs/1"}},
                  {"type":"song","result":{"id":2,"title":"Bohemian Rhapsody (2011 Remaster)","primary_artist":{"name":"Queen"},"url":"https://genius.com/songs/2"}},
                  {"type":"song","result":{"id":3,"title":"Bohemian Rhapsody (Live at Wembley)","primary_artist":{"name":"Queen"},"url":"https://genius.com/songs/3"}},
                  {"type":"song","result":{"id":4,"title":"Bohemian Rhapsody","primary_artist":{"name":"Genius English Translations"},"url":"https://genius.com/songs/4"}},
                  {"type":"song","result":{"id":5,"title":"Bohemian Rhapsody","primary_artist":{"name":"Tribute Band"},"url":"https://genius.com/songs/5"}}
                ]}}
                """));
        FindResult rejected = client.findSong(track("Bohemian Rhapsody", "Queen"), enabledOpts());
        assertFalse(rejected.ok());
        assertFalse(rejected.matched());
        assertEquals(Status.NO_MATCH, rejected.status());
        assertTrue(rejected.fallbackUrl().startsWith("https://genius.com/search?q="));

        // Remaster year mismatch rejected
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{"id":10,"title":"Time (2023 Remaster)","primary_artist":{"name":"Pink Floyd"},"url":"https://genius.com/songs/10"}}
                ]}}
                """));
        FindResult yearMismatch = client.findSong(track("Time (2011 Remaster)", "Pink Floyd"), enabledOpts());
        assertFalse(yearMismatch.matched());
        assertEquals("remaster_year_mismatch", yearMismatch.reason());

        // Ambiguous: two accepted hits within <= 0.05 confidence margin
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{"id":101,"title":"Dreams","primary_artist":{"name":"Fleetwood Mac"},"url":"https://genius.com/songs/101"}},
                  {"type":"song","result":{"id":102,"title":"Dreams","primary_artist":{"name":"Fleetwood Mac"},"url":"https://genius.com/songs/102"}}
                ]}}
                """));
        FindResult ambiguous = client.findSong(track("Dreams", "Fleetwood Mac"), enabledOpts());
        assertFalse(ambiguous.ok());
        assertEquals(Status.AMBIGUOUS, ambiguous.status());
        assertEquals(2, ambiguous.candidates().size());
        assertTrue(ambiguous.fallbackUrl().startsWith("https://genius.com/search?q="));
    }

    @Test
    public void manualMatchCorrectionSupportsNumericIdsUrlsSlugsAndRejectsInvalidInput() throws Exception {
        ManualInput direct = GeniusMeaningClient.parseManualInput("378195");
        assertTrue(direct.valid());
        assertEquals(378195L, direct.songId());
        assertEquals("https://genius.com/songs/378195", direct.url());

        assertEquals(378195L, GeniusMeaningClient.parseManualInput("#378195").songId());
        assertEquals(378195L, GeniusMeaningClient.parseManualInput("songs/378195").songId());
        assertEquals(378195L, GeniusMeaningClient.parseManualInput("https://genius.com/songs/378195").songId());

        ManualInput pageUrl = GeniusMeaningClient.parseManualInput("https://genius.com/Kendrick-lamar-humble-lyrics");
        assertTrue(pageUrl.valid());
        assertEquals(0L, pageUrl.songId());
        assertEquals("/Kendrick-lamar-humble-lyrics", pageUrl.path());

        assertFalse(GeniusMeaningClient.parseManualInput("http://genius.com/songs/378195").valid());
        assertFalse(GeniusMeaningClient.parseManualInput("https://evil.example.com/songs/378195").valid());
        assertFalse(GeniusMeaningClient.parseManualInput("javascript:alert(1)").valid());

        // Invalid manual override fails cleanly without network
        MeaningResult badManual = client.getMeaning(
                track("Any", "Artist"),
                Options.builder().enabled(true).token(TEST_TOKEN).manualInput("https://evil.example/songs/1").build());
        assertFalse(badManual.ok());
        assertEquals(Status.INVALID_MANUAL_OVERRIDE, badManual.status());
        assertEquals(0, server.getRequestCount());

        // Manual numeric ID skips /search and fetches /songs/{id} + /referents directly
        server.enqueue(new MockResponse().setBody("""
                {"response":{"song":{
                  "id":378195,
                  "title":"HUMBLE.",
                  "primary_artist":{"name":"Kendrick Lamar"},
                  "url":"https://genius.com/Kendrick-lamar-humble-lyrics",
                  "description":{"plain":"A punchy single from DAMN."}
                }}}
                """));
        server.enqueue(new MockResponse().setBody("{\"response\":{\"referents\":[]}}"));
        MeaningResult manualMeaning = client.getMeaning(
                track("Wrong Title", "Wrong Artist"),
                Options.builder().enabled(true).token(TEST_TOKEN).manualInput("378195").build());
        assertTrue(manualMeaning.ok());
        assertEquals("manual", manualMeaning.matchSource());
        assertEquals("A punchy single from DAMN.", manualMeaning.story());
        assertEquals("/songs/378195?text_format=plain", server.takeRequest().getPath());
        assertEquals("/referents?song_id=378195&text_format=plain", server.takeRequest().getPath());

        // Manual Genius page URL resolves via /search matching exact path
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[
                  {"type":"song","result":{
                    "id":888,
                    "title":"Custom Song",
                    "primary_artist":{"name":"Artist"},
                    "url":"https://genius.com/Artist-custom-song-lyrics",
                    "path":"/Artist-custom-song-lyrics"
                  }}
                ]}}
                """));
        FindResult slugRes = client.findSong(
                track("Something", "Else"),
                Options.builder().enabled(true).token(TEST_TOKEN)
                        .manualInput("https://genius.com/Artist-custom-song-lyrics").build());
        assertTrue(slugRes.matched());
        assertEquals(888L, slugRes.song().id());
        assertEquals("manual", slugRes.matchSource());
    }

    @Test
    public void filtersNegativeVotesAndEmptyAnnotationsAndEnforcesCommunityAnnotationsLabelNeverVerified() {
        server.enqueue(new MockResponse().setBody("""
                {"response":{"song":{
                  "id":777,
                  "title":"Annotated Song",
                  "primary_artist":{"name":"Test Artist"},
                  "url":"https://genius.com/Test-artist-annotated-song-lyrics",
                  "description":{"plain":"Song backstory."}
                }}}
                """));
        server.enqueue(new MockResponse().setBody("""
                {"response":{"referents":[
                  {"id":1,"song_id":777,"fragment":"Line A","url":"https://genius.com/1","annotations":[
                    {"id":11,"verified":true,"votes_total":12,"body":{"plain":"High voted community note"},"authors":[{"user":{"name":"Alice"}}]},
                    {"id":12,"votes_total":-2,"body":{"plain":"Downvoted at cutoff"}},
                    {"id":13,"votes_total":-5,"body":{"plain":"Heavily downvoted"}},
                    {"id":14,"votes_total":-1,"body":{"plain":"Borderline note kept"}},
                    {"id":15,"votes_total":9,"body":{"plain":"   "}},
                    {"id":16,"votes_total":8,"body":{"plain":"?"}},
                    {"id":17,"state":"deleted","votes_total":20,"body":{"plain":"Deleted note"}}
                  ]},
                  {"id":2,"song_id":999,"fragment":"Wrong Song","annotations":[
                    {"id":21,"votes_total":50,"body":{"plain":"Different song note"}}
                  ]}
                ]}}
                """));

        FindResult manual = client.findSong(track("Annotated Song", "Test Artist"),
                Options.builder().enabled(true).token(TEST_TOKEN).manualInput("777").build());
        MeaningResult res = client.getMeaning(manual, enabledOpts());

        assertTrue(res.ok());
        assertEquals("Song backstory.", res.story());
        assertEquals(GeniusMeaningClient.COMMUNITY_ANNOTATIONS_LABEL, res.annotationsLabel());
        assertEquals("Community annotations", res.annotationsLabel());
        assertEquals(GeniusMeaningClient.ATTRIBUTION, res.attribution());
        assertFalse(res.annotationsLabel().toLowerCase().contains("verified"));
        assertFalse(res.attribution().toLowerCase().contains("verified"));

        assertEquals(2, res.annotations().size());
        assertEquals(5, res.filteredAnnotationCount());
        // Sorted descending by votes
        assertEquals("High voted community note", res.annotations().get(0).body());
        assertEquals(12, res.annotations().get(0).votes());
        assertEquals("Community annotations", res.annotations().get(0).label());
        assertFalse(res.annotations().get(0).label().toLowerCase().contains("verified"));
        assertEquals("Borderline note kept", res.annotations().get(1).body());
        assertEquals(-1, res.annotations().get(1).votes());
    }

    @Test
    public void handlesMalformedAndChangedGeniusJsonSafelyWithFallbackLinks() {
        // Invalid JSON
        server.enqueue(new MockResponse().setBody("{not-valid-json"));
        FindResult badJson = client.findSong(track("Track One", "Artist One"), enabledOpts());
        assertFalse(badJson.ok());
        assertEquals(Status.MALFORMED_RESPONSE, badJson.status());
        assertTrue(badJson.fallbackUrl().startsWith("https://genius.com/search?q="));

        // Advance past transient cooldown
        clockMs.addAndGet(30_000L);

        // Missing response.hits
        server.enqueue(new MockResponse().setBody("{\"response\":{\"unexpected\":[]}}"));
        FindResult missingHits = client.findSong(track("Track Two", "Artist Two"), enabledOpts());
        assertFalse(missingHits.ok());
        assertEquals(Status.MALFORMED_RESPONSE, missingHits.status());

        // Missing response.song on /songs/{id}
        clockMs.addAndGet(30_000L);
        server.enqueue(new MockResponse().setBody("{\"response\":{}}"));
        MeaningResult missingSong = client.getMeaning(
                track("Track Three", "Artist Three"),
                Options.builder().enabled(true).token(TEST_TOKEN).manualInput("42").build());
        assertFalse(missingSong.ok());
        assertEquals(Status.MALFORMED_RESPONSE, missingSong.status());
        assertEquals("https://genius.com/songs/42", missingSong.fallbackUrl());
    }

    @Test
    public void enforcesRateLimit429AndTimeoutCooldowns() {
        server.enqueue(new MockResponse().setResponseCode(429).addHeader("Retry-After", "45"));
        FindResult limited = client.findSong(track("Rate Limited", "Artist"), enabledOpts());
        assertFalse(limited.ok());
        assertEquals(Status.RATE_LIMITED, limited.status());
        assertEquals(45, limited.retryAfterSeconds());
        assertTrue(limited.fallbackUrl().startsWith("https://genius.com/search?q="));
        assertEquals(1, server.getRequestCount());

        // During cooldown window, no network request is sent
        clockMs.addAndGet(10_000L);
        FindResult duringCooldown = client.findSong(track("Another Song", "Artist"), enabledOpts());
        assertFalse(duringCooldown.ok());
        assertEquals(Status.RATE_LIMITED, duringCooldown.status());
        assertEquals(35, duringCooldown.retryAfterSeconds());
        assertEquals(1, server.getRequestCount());

        // After cooldown expires, timeout triggers transient cooldown
        clockMs.addAndGet(40_000L);
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        FindResult timedOut = client.findSong(track("Slow Song", "Artist"), enabledOpts());
        assertFalse(timedOut.ok());
        assertEquals(Status.OFFLINE, timedOut.status());
        assertEquals(2, server.getRequestCount());

        FindResult cooling = client.findSong(track("Next Song", "Artist"), enabledOpts());
        assertFalse(cooling.ok());
        assertEquals(Status.COOLDOWN, cooling.status());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void boundedLruCacheCapsAt64EntriesAndServesCacheHits() {
        for (int i = 1; i <= 70; i++) {
            server.enqueue(new MockResponse().setBody(
                    "{\"response\":{\"hits\":[{\"type\":\"song\",\"result\":{\"id\":" + i
                            + ",\"title\":\"Song " + i + "\",\"primary_artist\":{\"name\":\"Artist " + i
                            + "\"},\"url\":\"https://genius.com/songs/" + i + "\"}}]}}"));
            FindResult r = client.findSong(track("Song " + i, "Artist " + i), enabledOpts());
            assertTrue(r.matched());
            assertFalse(r.fromCache());
        }
        assertEquals(64, client.getCacheSize());
        assertEquals(70, server.getRequestCount());

        // Recent entry is served from cache without hitting network
        FindResult cached = client.findSong(track("Song 70", "Artist 70"), enabledOpts());
        assertTrue(cached.matched());
        assertTrue(cached.fromCache());
        assertEquals(70, server.getRequestCount());
    }

    @Test
    public void cancellationAbortsInFlightRequestAndDialogSessionCancelsHandle() throws Exception {
        CancelHandle handle = new CancelHandle();
        server.enqueue(new MockResponse().setBodyDelay(5, TimeUnit.SECONDS).setBody("{\"response\":{\"hits\":[]}}"));

        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<FindResult> outcome = new AtomicReference<>();
        Thread t = new Thread(() -> {
            outcome.set(client.findSong(
                    track("Cancel Me", "Artist"),
                    Options.builder().enabled(true).token(TEST_TOKEN).cancelHandle(handle).build()));
            finished.countDown();
        });
        t.start();
        Thread.sleep(100);
        handle.cancel();
        assertTrue("Cancelled call should unwind promptly", finished.await(3, TimeUnit.SECONDS));
        assertNotNull(outcome.get());
        assertEquals(Status.CANCELLED, outcome.get().status());

        // Cancellation must not trigger a session cooldown
        server.enqueue(new MockResponse().setBody("""
                {"response":{"hits":[{"type":"song","result":{"id":99,"title":"Fresh","primary_artist":{"name":"Artist"},"url":"https://genius.com/songs/99"}}]}}
                """));
        FindResult next = client.findSong(track("Fresh", "Artist"), enabledOpts());
        assertTrue(next.matched());

        // GeniusDialogSession cancels its CancelHandle on invalidate/close
        GeniusDialogSession session = new GeniusDialogSession(() -> true);
        assertFalse(session.cancelHandle().isCancelled());
        session.invalidate();
        assertTrue(session.cancelHandle().isCancelled());
    }

    @Test
    public void returnsFallbackLinksWhenDisabledUnconfiguredOrEmpty() {
        FindResult disabled = client.findSong(track("Some Song", "Some Artist"),
                Options.builder().enabled(false).token(TEST_TOKEN).build());
        assertEquals(Status.DISABLED, disabled.status());
        assertEquals("https://genius.com/search?q=Some%20Song%20Some%20Artist", disabled.fallbackUrl());
        assertEquals(0, server.getRequestCount());

        MeaningResult unconfigured = client.getMeaning(track("Some Song", "Some Artist"),
                Options.builder().enabled(true).token("").build());
        assertEquals(Status.UNCONFIGURED, unconfigured.status());
        assertEquals("https://genius.com/search?q=Some%20Song%20Some%20Artist", unconfigured.fallbackUrl());
        assertEquals(0, server.getRequestCount());

        // Empty story ("?") and empty annotations still succeed with Genius song webpage link
        server.enqueue(new MockResponse().setBody("""
                {"response":{"song":{"id":55,"title":"Empty","primary_artist":{"name":"Artist"},"url":"https://genius.com/songs/55","description":{"plain":"?"}}}}
                """));
        server.enqueue(new MockResponse().setBody("{\"response\":{\"referents\":[]}}"));
        MeaningResult empty = client.getMeaning(track("Empty", "Artist"),
                Options.builder().enabled(true).token(TEST_TOKEN).manualInput("55").build());
        assertTrue(empty.ok());
        assertEquals("", empty.story());
        assertTrue(empty.annotations().isEmpty());
        assertEquals("https://genius.com/songs/55", empty.fallbackUrl());
    }

    @Test
    public void encryptedGeniusTokenStorageAndReadOnlyApi2BridgeWorkWithoutPlaintextOrCrossClearing() throws Exception {
        MemPrefs appPrefs = new MemPrefs();
        MemPrefs authPrefs = new MemPrefs();
        InMemoryKeyProvider keyProvider = new InMemoryKeyProvider();
        ExternalLyricsCredentialStore store = new ExternalLyricsCredentialStore(keyProvider);
        store.usePrivateDirectory(privateFiles.getRoot().toPath());

        // Opt-in defaults are false
        assertFalse(GeniusMeaningClient.isEnabled(appPrefs));
        assertFalse(GeniusMeaningClient.isLineLongPressEnabled(appPrefs));
        appPrefs.edit().putBoolean(GeniusMeaningClient.PREF_LINE_LONG_PRESS_ENABLED, true).apply();
        // Line long-press requires BOTH geniusEnabled AND geniusLineLongPressEnabled
        assertFalse(GeniusMeaningClient.isLineLongPressEnabled(appPrefs));

        // Save both external lyrics key and Genius token; clearing one keeps the other intact
        String extEndpoint = "https://lyrics.example.com:443/";
        assertTrue(store.saveCredential(authPrefs, extEndpoint, "ext_secret_token_123"));
        assertTrue(store.saveGeniusToken(authPrefs, TEST_TOKEN));
        assertFalse(authPrefs.getAll().containsValue(TEST_TOKEN));
        assertEquals(TEST_TOKEN, store.loadGeniusToken(authPrefs));
        assertTrue(store.hasGeniusToken(authPrefs));

        // Read-only Api2Runtime bridge hides token while geniusEnabled is false
        Method bridgeMethod = Api2Runtime.class.getDeclaredMethod(
                "handleGeniusBridgeStorageGet",
                android.content.SharedPreferences.class,
                android.content.SharedPreferences.class,
                ExternalLyricsCredentialStore.class,
                String.class,
                String.class);
        bridgeMethod.setAccessible(true);

        String disabledConfigJson = (String) bridgeMethod.invoke(
                null, appPrefs, authPrefs, store, "com.wamako.bookmarksplus", Api2Runtime.GENIUS_BRIDGE_CONFIG_KEY);
        JsonObject disabledConfig = JsonParser.parseString(disabledConfigJson).getAsJsonObject();
        assertTrue(disabledConfig.get("available").getAsBoolean());
        assertFalse(disabledConfig.get("enabled").getAsBoolean());
        assertTrue(disabledConfig.get("hasToken").getAsBoolean());
        assertEquals("", disabledConfig.get("token").getAsString());

        // Enabling Genius exposes token only to authorized scripts on @genius/config, never on @genius/status
        appPrefs.edit().putBoolean(GeniusMeaningClient.PREF_ENABLED, true).apply();
        assertTrue(GeniusMeaningClient.isLineLongPressEnabled(appPrefs));

        String enabledStatusJson = (String) bridgeMethod.invoke(
                null, appPrefs, authPrefs, store, "com.wamako.playlistplus", Api2Runtime.GENIUS_BRIDGE_STATUS_KEY);
        JsonObject enabledStatus = JsonParser.parseString(enabledStatusJson).getAsJsonObject();
        assertTrue(enabledStatus.get("available").getAsBoolean());
        assertTrue(enabledStatus.get("enabled").getAsBoolean());
        assertTrue(enabledStatus.get("hasToken").getAsBoolean());
        assertFalse(enabledStatus.has("token"));

        String enabledConfigJson = (String) bridgeMethod.invoke(
                null, appPrefs, authPrefs, store, "com.wamako.playlistplus", Api2Runtime.GENIUS_BRIDGE_CONFIG_KEY);
        JsonObject enabledConfig = JsonParser.parseString(enabledConfigJson).getAsJsonObject();
        assertEquals(TEST_TOKEN, enabledConfig.get("token").getAsString());

        // Unauthorized extension ID receives null
        assertNull(bridgeMethod.invoke(
                null, appPrefs, authPrefs, store, "com.untrusted.thirdparty", Api2Runtime.GENIUS_BRIDGE_CONFIG_KEY));

        // Clearing Genius token leaves ExternalLyricsCredentialStore's external key intact
        store.clearGeniusToken(authPrefs);
        assertNull(store.loadGeniusToken(authPrefs));
        assertEquals("ext_secret_token_123", store.loadCredential(authPrefs, extEndpoint));
    }

    @Test
    public void extensionLyricLineLongPressRequiresBothOptInTogglesAndNonEmptyLine() {
        MemPrefs prefs = new MemPrefs();
        // Both toggles default false
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, "Sit down, be humble"));

        // Only Genius enabled -> still false
        prefs.edit().putBoolean(GeniusMeaningClient.PREF_ENABLED, true).apply();
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, "Sit down, be humble"));

        // Only line long-press enabled -> still false
        prefs.edit()
                .putBoolean(GeniusMeaningClient.PREF_ENABLED, false)
                .putBoolean(GeniusMeaningClient.PREF_LINE_LONG_PRESS_ENABLED, true)
                .apply();
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, "Sit down, be humble"));

        // Both enabled -> requires non-blank line text
        prefs.edit().putBoolean(GeniusMeaningClient.PREF_ENABLED, true).apply();
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, ""));
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, "   "));
        assertFalse(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, null));
        assertTrue(WordTimedLyrics.shouldHandleExtensionGeniusLongPress(prefs, "Sit down, be humble"));
    }

    private static final class InMemoryKeyProvider implements KeyProvider {
        private SecretKey key;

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

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> pending = new HashMap<>();
                @Override public Editor putString(String k, String v) { pending.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { return this; }
                @Override public Editor putInt(String k, int v) { pending.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { pending.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
                @Override public Editor remove(String k) { pending.put(k, null); return this; }
                @Override public Editor clear() { values.clear(); return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    for (var e : pending.entrySet()) {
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
