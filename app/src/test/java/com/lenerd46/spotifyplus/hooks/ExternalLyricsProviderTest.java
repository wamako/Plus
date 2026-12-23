package com.lenerd46.spotifyplus.hooks;

import com.lenerd46.spotifyplus.SpotifyTrack;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.HealthResult;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.LookupResult;
import com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.Status;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class ExternalLyricsProviderTest {
    private MockWebServer server;
    private AtomicLong clock;
    private ExternalLyricsProvider provider;
    private MemoryPrefs prefs;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        clock = new AtomicLong(1_000_000L);
        OkHttpClient testClient = ExternalLyricsProvider.defaultClient().newBuilder()
                .dns(okhttp3.Dns.SYSTEM)
                .retryOnConnectionFailure(false)
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .build();
        provider = new ExternalLyricsProvider(clock::get, testClient, true);
        prefs = new MemoryPrefs();

    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private String baseUrl() {
        return server.url("/").toString();
    }

    private SpotifyTrack syntheticTrack() {
        return new SpotifyTrack("Synthetic Track", "Synthetic Artist", "Synthetic Album",
                "spotify:track:0123456789abcdefABCDEF", 0, "", 0, "", 180_000, false);
    }

    private void enableProvider() {
        prefs.edit()
                .putBoolean(ExternalLyricsProvider.PREF_ENABLED, true)
                .putString(ExternalLyricsProvider.PREF_ENDPOINT, baseUrl())
                .apply();
    }

    @Test
    public void disabledByDefaultMakesNoNetworkRequest() {
        LookupResult res = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.DISABLED, res.status());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void productionEndpointValidationRejectsUnsafeUrls() {
        assertNotNull(ExternalLyricsProvider.validateEndpoint("https://lyrics.example.com/api", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("http://lyrics.example.com/api", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("https://user:pass@lyrics.example.com", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("https://127.0.0.1:8443", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("https://192.168.1.10/api", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("https://localhost/api", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("https://lyrics.example.com/?q=1", false));
        assertNull(ExternalLyricsProvider.validateEndpoint("javascript:alert(1)", false));
    }

    @Test
    public void healthCheckSuccessAndMetadataFree() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"schemaVersion\":1,\"status\":\"ok\",\"providerName\":\"SynthService\"}"));

        HealthResult health = provider.checkHealth(baseUrl(), new LyricsSession());
        assertTrue(health.ok());
        assertEquals(Status.HIT, health.status());
        assertEquals("SynthService", health.providerName());

        RecordedRequest req = server.takeRequest();
        assertEquals("GET", req.getMethod());
        assertEquals("/v1/health", req.getPath());
        assertNull(req.getHeader("Authorization"));
        assertEquals("", req.getBody().readUtf8());
    }

    @Test
    public void lookupSendsMinimalMetadataAndNoSpotifyCookies() throws Exception {
        enableProvider();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1,
                  "outcome": "HIT",
                  "providerName": "SynthService",
                  "versionId": "v1",
                  "recording": {
                    "spotifyTrackId": "0123456789abcdefABCDEF",
                    "title": "Synthetic Track",
                    "artist": "Synthetic Artist",
                    "album": "Synthetic Album",
                    "durationMs": 180000
                  },
                  "format": "lrc",
                  "content": "[00:01.00]First synthetic line\\n[00:04.00]Second synthetic line",
                  "attributionUrl": "https://lyrics.example.com/v1"
                }
                """));

        LookupResult res = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.HIT, res.status());
        assertNotNull(res.lyrics());
        assertEquals("Line", res.lyrics().get("Type").getAsString());
        assertEquals("https://lyrics.example.com/v1", res.attributionUrl());

        RecordedRequest req = server.takeRequest();
        assertEquals("POST", req.getMethod());
        assertEquals("/v1/lyrics/lookup", req.getPath());
        assertNull(req.getHeader("Cookie"));
        String body = req.getBody().readUtf8();
        assertTrue(body.contains("\"spotifyTrackId\":\"0123456789abcdefABCDEF\""));
        assertTrue(body.contains("\"title\":\"Synthetic Track\""));
        assertFalse(body.contains("translationLanguage"));
    }

    @Test
    public void supportsAllDocumentedFormatsWithoutInventingWordTiming() {
        enableProvider();

        // 1. RichSync (word-timed)
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "rs1",
                  "recording": {"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
                  "format": "richsync",
                  "content": "[{\\"ts\\":1.0,\\"te\\":3.0,\\"l\\":[{\\"c\\":\\"Hello\\",\\"o\\":0.0},{\\"c\\":\\" \\",\\"o\\":0.5},{\\"c\\":\\"world\\",\\"o\\":0.6}],\\"x\\":\\"Hello world\\"}]"
                }
                """));
        LookupResult rs = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.HIT, rs.status());
        assertEquals("Syllable", rs.lyrics().get("Type").getAsString());

        // 2. Plain (static, no invented timestamps)
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "pl1",
                  "recording": {"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
                  "format": "plain",
                  "content": "Plain line one\\nPlain line two"
                }
                """));
        LookupResult pl = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.HIT, pl.status());
        assertEquals("Static", pl.lyrics().get("Type").getAsString());
        assertEquals(2, pl.lyrics().getAsJsonArray("Lines").size());
    }

    @Test
    public void rejectsDuplicateJsonKeysAndUnsupportedSchema() {
        enableProvider();
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"schemaVersion\":1,\"schemaVersion\":2,\"outcome\":\"HIT\"}"));
        assertEquals(Status.INVALID, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"schemaVersion\":99,\"outcome\":\"HIT\"}"));
        assertEquals(Status.UNSUPPORTED, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());
    }

    @Test
    public void rejectsOversizedResponseAndCrossOriginRedirects() {
        enableProvider();
        String big = "x".repeat(ExternalLyricsProvider.MAX_RESPONSE_BYTES + 100);
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"schemaVersion\":1,\"outcome\":\"HIT\",\"content\":\"" + big + "\"}"));
        assertEquals(Status.INVALID, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example.com/"));
        assertEquals(Status.PROTOCOL, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());
    }

    @Test
    public void rejectsDurationMismatchConflictingIdAndAmbiguousCandidates() {
        enableProvider();
        // Duration mismatch (> 2000 ms)
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "v1",
                  "recording": {"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":185000},
                  "format": "lrc", "content": "[00:01.00]Line"
                }
                """));
        assertEquals(Status.MISMATCH, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        // Conflicting Spotify ID
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "v2",
                  "recording": {"spotifyTrackId":"ZZZZZZZZZZZZZZZZZZZZZZ","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
                  "format": "lrc", "content": "[00:01.00]Line"
                }
                """));
        assertEquals(Status.MISMATCH, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        // Ambiguous candidates
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "AMBIGUOUS",
                  "candidates": [
                    {"versionId":"c1","recording":{"title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000}},
                    {"versionId":"c2","recording":{"title":"Synthetic Track (Live)","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000}}
                  ]
                }
                """));
        LookupResult amb = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.AMBIGUOUS, amb.status());
        assertEquals(2, amb.candidates().size());
    }

    @Test
    public void handlesHttpAndAppLevelStatusCodesAndCircuitBreaker() {
        enableProvider();
        server.enqueue(new MockResponse().setResponseCode(401));
        assertEquals(Status.DENIED, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"schemaVersion\":1,\"outcome\":\"QUOTA\"}"));
        assertEquals(Status.QUOTA, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        // Two consecutive transient failures trip the 5-minute circuit breaker
        server.enqueue(new MockResponse().setResponseCode(503));
        assertEquals(Status.TRANSIENT, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());
        server.enqueue(new MockResponse().setResponseCode(429));
        assertEquals(Status.RATE_LIMITED, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());

        // Breaker is now open; no network request is sent
        int before = server.getRequestCount();
        assertEquals(Status.CIRCUIT_OPEN, provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession()).status());
        assertEquals(before, server.getRequestCount());

        // Advance clock past 5 minutes -> breaker closes
        clock.addAndGet(ExternalLyricsProvider.CIRCUIT_OPEN_MS + 1);
        assertEquals(0, provider.breakerRemainingMs(baseUrl()));
    }

    @Test
    public void cachesOnlyWhenApprovedTtlProvidedAndRespectsExpiration() {
        enableProvider();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "v1", "cacheTtlSeconds": 60,
                  "recording": {"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
                  "format": "lrc", "content": "[00:01.00]Cached line"
                }
                """));

        LookupResult first = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.HIT, first.status());
        assertFalse(first.fromCache());

        LookupResult second = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.HIT, second.status());
        assertTrue(second.fromCache());
        assertEquals(1, server.getRequestCount());

        // Expire cache
        clock.addAndGet(61_000L);
        server.enqueue(new MockResponse().setResponseCode(404));
        LookupResult expired = provider.lookup(prefs, syntheticTrack(), 180_000L, "", new LyricsSession());
        assertEquals(Status.MISS, expired.status());
        assertFalse(expired.fromCache());
    }

    @Test
    public void taggedTranslationAttachedAndUntaggedIgnored() {
        enableProvider();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "schemaVersion": 1, "outcome": "HIT", "versionId": "v1",
                  "recording": {"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track","artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
                  "format": "lrc", "content": "[00:01.00]Original line",
                  "translations": [
                    {"language": "", "format": "lrc", "content": "[00:01.00]Untagged"},
                    {"language": "es", "format": "lrc", "content": "[00:01.00]Linea traducida"}
                  ]
                }
                """));

        LookupResult res = provider.lookup(prefs, syntheticTrack(), 180_000L, "es", new LyricsSession());
        assertEquals(Status.HIT, res.status());
        var item = res.lyrics().getAsJsonArray("Content").get(0).getAsJsonObject();
        var lead = item.has("Lead") ? item.getAsJsonObject("Lead") : item;
        assertEquals("Linea traducida", lead.get("TranslatedText").getAsString());
        assertEquals("es", lead.get("TranslationLanguage").getAsString());
    }

    @Test(expected = CancellationException.class)
    public void cancelledSessionThrowsBeforeNetworkCall() {
        enableProvider();
        LyricsSession session = LyricsSession.open("test:ext", "0123456789abcdefABCDEF");
        session.close();
        provider.lookup(prefs, syntheticTrack(), 180_000L, "", session);
    }

    @Test
    public void authPrefsExcludedFromBackupsAndExternalOwnerOffsetIndependent() {
        assertFalse(com.lenerd46.spotifyplus.api2.StorageBackupHelper.isAllowedBackupPrefName(
                ExternalLyricsProvider.AUTH_PREFS_NAME, Set.of(ExternalLyricsProvider.AUTH_PREFS_NAME)));

        String uri = "spotify:track:0123456789abcdefABCDEF";
        prefs.edit().putInt("lyrics_offset_" + uri, -650).apply();
        com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.setSourceDelta(
                prefs, uri, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner.EXTERNAL, 150);
        assertEquals(-500, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.effectiveMs(
                prefs, uri, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner.EXTERNAL));
        assertEquals(-650, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.effectiveMs(
                prefs, uri, com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsOffsetStore.Owner.ORIGINAL));
    }

    private static final String ID = "0123456789abcdefABCDEF";
    private static final String HIT = """
            {"schemaVersion":1,"outcome":"HIT","versionId":"v1",
             "recording":{"spotifyTrackId":"0123456789abcdefABCDEF","title":"Synthetic Track",
             "artist":"Synthetic Artist","album":"Synthetic Album","durationMs":180000},
             "format":"lrc","content":"[00:01]A\\n[00:02]A"}
            """;

    private LookupResult reply(String json) {
        server.enqueue(new MockResponse().setBody(json));
        return provider.lookup(prefs, syntheticTrack(), 180000, "fr", new LyricsSession());
    }

    @Test public void requireEditionVersionAndExactNumericFields() {
        enableProvider();
        assertEquals(Status.MISMATCH, reply(HIT.replace("\"album\":\"Synthetic Album\",", "")).status());
        assertEquals(Status.MISMATCH, reply(HIT.replace("Synthetic Album", "Synthetic Album (Remastered)")).status());
        assertEquals(Status.MISMATCH, reply(HIT.replace("\"" + ID + "\"", "false")).status());
        assertEquals(Status.MISMATCH, reply(HIT.replace("180000", "180000.000000000000001")).status());
        assertEquals(Status.INVALID, reply(HIT.replace("\"versionId\":\"v1\",", "")).status());
        assertEquals(Status.INVALID, reply(HIT.replace("\"format\"", "\"attributionUrl\":\"https://localhost/x\",\"format\"")).status());
        assertEquals(Status.INVALID, reply(HIT.replace("\"format\"", "\"candidates\":[{}],\"format\"")).status());
        assertEquals(Status.INVALID, reply(HIT.replace("[00:01]", "[99:99]")).status());
        assertEquals(Status.UNSUPPORTED, reply(HIT.replace("\"lrc\"", "\"unknown\"")).status());
    }

    @Test public void privateDnsAndAmbiguousUrlsFailClosed() throws Exception {
        for (String host : new String[]{"127.1","2130706433","[fc00::1]","100.64.0.1","localhost.",
                "localhost.local","api.example/../path","@api.example","internal","api.example/a%2fb"}) {
            assertNull(host, ExternalLyricsProvider.validateEndpoint("https://" + host, false));
        }
        var publicIp = java.net.InetAddress.getByAddress(new byte[]{8,8,8,8});
        var local = java.net.InetAddress.getLoopbackAddress();
        assertThrows(java.net.UnknownHostException.class,
                () -> ExternalLyricsProvider.publicAddresses(java.util.List.of(publicIp, local)));
    }

    @Test public void largeRichSyncAndAuxiliaryConflicts() {
        enableProvider();
        var data = com.google.gson.JsonParser.parseString(HIT).getAsJsonObject();
        data.addProperty("format", "richsync");
        data.addProperty("content", "[{\"ts\":1,\"te\":2,\"x\":\"" + "A".repeat(350) + "\"}]");
        assertEquals(Status.HIT, reply(data.toString()).status());
        String aux = "{\"language\":\"fr\",\"format\":\"lrc\",\"content\":\"[00:01]B\\n[00:02]C\"}";
        String pair = HIT.replace("\"recording\"", "\"translations\":[" + aux + "],\"romanization\":" + aux + ",\"recording\"");
        var lines = reply(pair).lyrics().getAsJsonArray("Content");
        assertEquals("B", lines.get(0).getAsJsonObject().get("TranslatedText").getAsString());
        assertEquals("C", lines.get(1).getAsJsonObject().get("RomanizedText").getAsString());
        for (String bad : new String[]{pair.replace(aux, aux + "," + aux).replace("\"romanization\":" + aux + "," + aux, "\"romanization\":" + aux),
                pair.replace("[00:02]C", "[00:03]C"), pair.replace("[00:01]B", "[offset:100]\\n[00:01]B")})
            assertFalse(reply(bad).lyrics().toString().contains("TranslatedText"));
    }

    @Test public void cachedHitsAreIsolatedAndBoundToDuration() throws Exception {
        enableProvider();
        var first = reply(HIT.replace("\"recording\"", "\"cacheTtlSeconds\":10,\"recording\""));
        first.lyrics().addProperty("Source", "changed");
        assertFalse(provider.lookup(prefs, syntheticTrack(), 180000, "fr", new LyricsSession()).lyrics()
                .toString().contains("changed"));
        var closed = new LyricsSession();
        closed.close();
        assertThrows(CancellationException.class, () -> provider.lookup(prefs, syntheticTrack(), 180000, "fr", closed));
        server.enqueue(new MockResponse().setBody(HIT));
        assertEquals(Status.MISMATCH, provider.lookup(prefs, syntheticTrack(), 190000, "fr", new LyricsSession()).status());
        assertEquals(2, server.getRequestCount());
        assertNull(server.takeRequest().getHeader("Authorization"));
    }

    @Test public void pinChecksServiceAndVersionAndKeepsOffsetsSeparate() throws Exception {
        enableProvider();
        var hit = reply(HIT);
        var v = new LyricsVersions.Version(ID, WordTimedLyrics.EXTERNAL, hit.lyrics().toString(), 0, true);
        assertTrue(LyricsVersions.apply(prefs, ID, v, java.util.List.of(v)));
        assertEquals("v1", LyricsVersions.externalPin(prefs, ID));
        assertEquals(Status.MISMATCH, reply(HIT.replace("v1","v2")).status());
        server.takeRequest();
        assertTrue(server.takeRequest().getBody().readUtf8().contains("\"versionId\":\"v1\""));
        String scope = ExternalLyricsProvider.scope(prefs);
        LyricsOffsetStore.bindExternal(ID, scope, "v1");
        LyricsOffsetStore.setSourceDelta(prefs, syntheticTrack().uri, LyricsOffsetStore.Owner.EXTERNAL, 100);
        LyricsOffsetStore.bindExternal(ID, scope, "v2");
        assertEquals(0, LyricsOffsetStore.sourceDelta(prefs, syntheticTrack().uri, LyricsOffsetStore.Owner.EXTERNAL));
        LyricsOffsetStore.bindExternal(ID, scope, "v1");
        assertEquals(100, LyricsOffsetStore.sourceDelta(prefs, syntheticTrack().uri, LyricsOffsetStore.Owner.EXTERNAL));
        prefs.edit().putString(ExternalLyricsProvider.PREF_ENDPOINT, baseUrl() + "new").apply();
        assertEquals("", LyricsVersions.pinned(prefs, ID));
        assertFalse(LyricsVersions.apply(prefs, ID, v, java.util.List.of(v)));
        assertEquals(0, LyricsOffsetStore.sourceDelta(prefs, syntheticTrack().uri, LyricsOffsetStore.Owner.EXTERNAL));
    }

    @Test public void backupAndHandoffCannotReactivateOrRetainExternalResults() {
        for (String key : new String[]{"lyrics_external_enabled","lyrics_external_endpoint","lyrics_external_token"})
            assertTrue(com.lenerd46.spotifyplus.api2.StorageBackupHelper.localProviderKey("SpotifyPlus", key));
        assertFalse(com.lenerd46.spotifyplus.api2.StorageBackupHelper.localProviderKey("SpotifyPlus", "lyrics_lrclib_enabled"));
        var selection = new WordTimedLyrics.Selection(ID, WordTimedLyrics.EXTERNAL, false, false, false, true, baseUrl());
        var resolved = new WordTimedLyrics.Resolved("{}", "", false, 180000, LyricsOffsetStore.Owner.EXTERNAL);
        WordTimedLyrics.remember(new LyricsSession(), selection, resolved, 1);
        assertNull(WordTimedLyrics.shared(selection, 2));
    }

    @Test public void cancelInFlightIsNotRecordedAsTransient() throws Exception {
        enableProvider();
        server.enqueue(new MockResponse().setBody(HIT).setBodyDelay(3, TimeUnit.SECONDS));
        var session = new LyricsSession();
        var task = new java.util.concurrent.FutureTask<>(() -> provider.lookup(prefs, syntheticTrack(), 180000, "", session));
        new Thread(task).start();
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS));
        session.close();
        var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> task.get(2, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof CancellationException);
        assertNull(provider.lastStatus(baseUrl()));
    }

    @Test public void gzipExpansionAndMalformedUtf8Rejected() throws Exception {
        enableProvider();
        var bytes = new okio.Buffer();
        try (var gzip = new java.util.zip.GZIPOutputStream(bytes.outputStream())) {
            gzip.write((" ".repeat(262145) + HIT).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        server.enqueue(new MockResponse().setHeader("Content-Encoding","gzip").setBody(bytes));
        assertEquals(Status.INVALID, provider.lookup(prefs, syntheticTrack(), 180000, "", new LyricsSession()).status());
        var invalid = new okio.Buffer().writeUtf8(HIT.replace("A\\n", "#\\n").split("#")[0]).writeByte(255)
                .writeUtf8(HIT.replace("A\\n", "#\\n").split("#")[1]);
        server.enqueue(new MockResponse().setBody(invalid));
        assertEquals(Status.INVALID, provider.lookup(prefs, syntheticTrack(), 180000, "", new LyricsSession()).status());
    }

    @Test public void timedFormatsUseSharedParserAndRejectFalsePrecision() {
        enableProvider();
        for (var fixture : Map.of(
                "ttml", "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"2s\">A</p></div></body></tt>",
                "eslrc", "[00:01]<00:01>A <00:01.250>B<00:02>",
                "yrc", "[1000,1000](1000,500,0)A (1500,500,0)B").entrySet()) {
            var data = com.google.gson.JsonParser.parseString(HIT).getAsJsonObject();
            data.addProperty("format", fixture.getKey());
            data.addProperty("content", fixture.getValue());
            var hit = reply(data.toString());
            assertEquals(fixture.getKey(), Status.HIT, hit.status());
            assertEquals(fixture.getKey().equals("ttml") ? "Line" : "Syllable", hit.lyrics().get("Type").getAsString());
        }
        assertEquals(Status.INVALID, reply(HIT.replace("\"format\"", "\"timingPrecision\":\"word\",\"format\"")).status());
    }

    @Test public void externalFallbackNeverReplacesAvailableOriginal() {
        enableProvider();
        var original = new com.google.gson.JsonObject();
        original.addProperty("Type", "Line");
        var lookup = WordTimedLyrics.select(syntheticTrack(), 180000, original,
                WordTimedLyrics.PREFERRED, prefs, ExternalLyricsProvider.defaultClient());
        assertEquals("", lookup.status());
        assertNull(lookup.lyrics());
        assertEquals(0, server.getRequestCount());
    }

    @Test public void configChangeDuringLookupDropsSuccessAndDiagnostics() throws Exception {
        enableProvider();
        server.enqueue(new MockResponse().setBody(HIT).setBodyDelay(350, TimeUnit.MILLISECONDS));
        var task = new java.util.concurrent.FutureTask<>(() -> provider.lookup(prefs, syntheticTrack(), 180000, "", new LyricsSession()));
        new Thread(task).start();
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS));
        provider.clearCache();
        var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> task.get(2, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof CancellationException);
        assertNull(provider.lastStatus(baseUrl()));
    }

    @Test public void rejectEpisodeAndTimeoutWithoutPoisoningMissCache() {
        enableProvider();
        var episode = new SpotifyTrack("A", "B", "C", "spotify:episode:" + ID, 0, "", 0, "", 180000, false);
        assertEquals(Status.MISSING_IDENTITY, provider.lookup(prefs, episode, 180000, "", new LyricsSession()).status());
        assertEquals(0, server.getRequestCount());
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));
        assertEquals(Status.TRANSIENT, provider.lookup(prefs, syntheticTrack(), 180000, "fr", new LyricsSession()).status());
        provider.clearCache();
        assertEquals(Status.HIT, reply(HIT).status());
    }

    private static final class MemoryPrefs implements android.content.SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(values); }
        @Override public String getString(String key, String defValue) {
            Object v = values.get(key); return v instanceof String s ? s : defValue;
        }
        @Override public Set<String> getStringSet(String key, Set<String> defValues) { return defValues; }
        @Override public int getInt(String key, int defValue) {
            Object v = values.get(key); return v instanceof Integer i ? i : defValue;
        }
        @Override public long getLong(String key, long defValue) {
            Object v = values.get(key); return v instanceof Long l ? l : defValue;
        }
        @Override public float getFloat(String key, float defValue) {
            Object v = values.get(key); return v instanceof Float f ? f : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = values.get(key); return v instanceof Boolean b ? b : defValue;
        }
        @Override public boolean contains(String key) { return values.containsKey(key); }
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> pending = new HashMap<>();
                private boolean clear;
                @Override public Editor putString(String k, String v) { pending.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { return this; }
                @Override public Editor putInt(String k, int v) { pending.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { pending.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
                @Override public Editor remove(String k) { pending.put(k, null); return this; }
                @Override public Editor clear() { clear = true; return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    if (clear) values.clear();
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
