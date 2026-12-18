package com.lenerd46.spotifyplus.features;

import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Offline unit tests for {@link TrackCredits}, {@link TrackCreditsClient}, and
 * {@link TrackCredits.CreditsSession}.
 *
 * <p>Provenance note: protobuf and JSON wire payloads here are synthetic fixtures constructed from
 * Spotify 9.2.0.2053 DEX class/field definitions and repository {@code extended-metadata.mjs}
 * framing; they verify parser/client/session invariants and do not establish live Spotify 9.2.0.2053
 * server responses.
 */
public class TrackCreditsTest {
    private static final String TRACK_A = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
    private static final String TRACK_B = "spotify:track:7GhIk7Il098yCjg4BQjzvb";
    private static final String TRACK_C = "spotify:track:11dFghVXANMlKmJXsNCbNl";
    private static final String ARTIST_1 = "spotify:artist:0gxyHStUsqpMadRV0Di1Qt";
    private static final String ARTIST_2 = "spotify:artist:3TVXtAsR1Inumwj472S9r4";
    private static final String ARTIST_3 = "spotify:artist:1uNFoZAHBGtllmzznpCI3s";

    // ---- 1. Populated credits decoding across all schemas ----

    @Test
    public void decodeSongDnaCreditsPopulatedAndGrouped() {
        byte[] c1 = protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "Rick Astley"),
                protoBytes(3, protoMessage(
                        protoString(1, "Lead Vocals"),
                        protoBytes(2, protoString(1, "Performed by"))
                )),
                protoBytes(4, protoMessage(protoString(1, "BMG Rights Management"), protoVarint(2, 1)))
        );
        byte[] c2 = protoMessage(
                protoString(1, "spotify:songwriter:invalidNotArtist"),
                protoString(2, "Mike Stock"),
                protoBytes(3, protoMessage(protoString(1, ""))),
                protoVarint(5, 1)
        );
        byte[] c3 = protoMessage(
                protoString(1, "https://open.spotify.com/artist/3TVXtAsR1Inumwj472S9r4?si=tracking"),
                protoString(2, "Pete Waterman"),
                protoBytes(3, protoMessage(
                        protoString(1, "Producer"),
                        protoBytes(2, protoString(1, "Produced by"))
                )),
                protoBytes(4, protoMessage(protoString(1, "PWL Archive"), protoVarint(2, 0)))
        );
        byte[] songDnaPayload = protoMessage(
                protoBytes(1, c1),
                protoBytes(1, c2),
                protoBytes(1, c3)
        );

        byte[] response = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/com.spotify.songdna.credits.v1.Credits", songDnaPayload))
        );

        TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, result.status);
        assertEquals("ok", result.reasonCode);
        assertNotNull(result.data);
        assertEquals(TrackCredits.PROVIDER_SONGDNA_CREDITS, result.data.providerKind);
        assertEquals(TRACK_A, result.data.recordingUri);
        assertEquals(3, result.data.roleGroups.size());

        assertEquals("Performed by", result.data.roleGroups.get(0).title);
        TrackCredits.Contributor rick = result.data.roleGroups.get(0).contributors.get(0);
        assertEquals("Rick Astley", rick.name);
        assertEquals(ARTIST_1, rick.artistUri);
        assertTrue(rick.linkable);
        assertEquals(Collections.singletonList("Lead Vocals"), rick.subroles);

        assertEquals("Written by", result.data.roleGroups.get(1).title);
        TrackCredits.Contributor mike = result.data.roleGroups.get(1).contributors.get(0);
        assertEquals("Mike Stock", mike.name);
        assertNull(mike.artistUri);
        assertFalse(mike.linkable);

        assertEquals("Produced by", result.data.roleGroups.get(2).title);
        TrackCredits.Contributor pete = result.data.roleGroups.get(2).contributors.get(0);
        assertEquals("Pete Waterman", pete.name);
        assertEquals(ARTIST_2, pete.artistUri);
        assertTrue(pete.linkable);
        assertEquals(Collections.singletonList("Producer"), pete.subroles);

        assertEquals(Arrays.asList("BMG Rights Management", "PWL Archive"), result.data.sources);
    }

    @Test
    public void decodeCreditsV2AndCreditsTraitWithDedupAndLinkUpgrade() {
        byte[] dupNameOnly = protoMessage(
                protoString(1, "Max Martin"),
                protoString(2, "Keyboards"),
                protoBytes(6, protoString(1, "Produced by"))
        );
        byte[] dupWithLink = protoMessage(
                protoString(1, "max martin"),
                protoString(2, "Producer"),
                protoString(3, ARTIST_2),
                protoBytes(6, protoString(1, "Produced by"))
        );
        byte[] traitPayload = protoMessage(
                protoBytes(1, dupNameOnly),
                protoBytes(1, dupWithLink),
                protoBytes(2, protoString(1, "MXM Music"))
        );

        byte[] v2Response = batchedResponse(
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(200, TRACK_A, "type.googleapis.com/com.spotify.contentagnostic.v2.CreditsTrait", traitPayload))
        );
        TrackCredits.LookupResult v2 = TrackCredits.decodeExtendedMetadataResponse(v2Response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, v2.status);
        assertEquals(TrackCredits.PROVIDER_CREDITS_V2_TRAIT, v2.data.providerKind);
        assertEquals(1, v2.data.roleGroups.size());
        assertEquals(1, v2.data.roleGroups.get(0).contributors.size());
        TrackCredits.Contributor merged = v2.data.roleGroups.get(0).contributors.get(0);
        assertEquals("Max Martin", merged.name);
        assertEquals(ARTIST_2, merged.artistUri);
        assertTrue(merged.linkable);
        assertEquals(Arrays.asList("Keyboards", "Producer"), merged.subroles);
        assertEquals(Collections.singletonList("MXM Music"), v2.data.sources);

        byte[] v1Response = batchedResponse(
                extensionArray(TrackCredits.EXT_CREDITS_TRAIT,
                        extensionData(200, TRACK_A, "type.googleapis.com/com.spotify.contentagnostic.v2.CreditsTrait", traitPayload))
        );
        TrackCredits.LookupResult v1 = TrackCredits.decodeExtendedMetadataResponse(v1Response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, v1.status);
        assertEquals(TrackCredits.PROVIDER_CREDITS_TRAIT, v1.data.providerKind);
    }

    @Test
    public void decodeTrackExtendedCreditsRespectsOrdinalAndLinkableFlag() {
        byte[] secondCredit = protoMessage(
                protoString(1, ARTIST_2),
                protoString(2, "Non-Linkable Artist"),
                protoString(3, "Performed by"),
                protoVarint(4, 2)
                // field 5 omitted => proto3 default false => NOT linkable
        );
        byte[] firstCredit = protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "Linkable Artist"),
                protoString(3, "Performed by"),
                protoVarint(4, 1),
                protoVarint(5, 1)
        );
        byte[] extPayload = protoMessage(
                protoBytes(1, secondCredit),
                protoBytes(1, firstCredit)
        );

        byte[] response = batchedResponse(
                extensionArray(TrackCredits.EXT_TRACK_EXTENDED_CREDITS,
                        extensionData(200, TRACK_A,
                                "type.googleapis.com/com.spotify.extendedmetadata.extensions.extendedcreditsimpl.proto.ExtendedCredits",
                                extPayload))
        );

        TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, result.status);
        assertEquals(TrackCredits.PROVIDER_TRACK_EXTENDED_CREDITS, result.data.providerKind);
        List<TrackCredits.Contributor> list = result.data.roleGroups.get(0).contributors;
        assertEquals(2, list.size());
        assertEquals("Linkable Artist", list.get(0).name);
        assertTrue(list.get(0).linkable);
        assertEquals(ARTIST_1, list.get(0).artistUri);
        assertEquals("Non-Linkable Artist", list.get(1).name);
        assertFalse(list.get(1).linkable);
    }

    @Test
    public void priorityOrderPrefersHigherExtensionKind() {
        byte[] ext96 = protoBytes(1, protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "From 96"),
                protoString(3, "Performed by"),
                protoVarint(5, 1)
        ));
        byte[] ext232 = protoBytes(1, protoMessage(
                protoString(1, ARTIST_2),
                protoString(2, "From 232"),
                protoBytes(3, protoMessage(protoString(1, "Performed by")))
        ));
        byte[] response = batchedResponse(
                extensionArray(TrackCredits.EXT_TRACK_EXTENDED_CREDITS,
                        extensionData(200, TRACK_A,
                                "type.googleapis.com/com.spotify.extendedmetadata.extensions.extendedcreditsimpl.proto.ExtendedCredits",
                                ext96)),
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A,
                                "type.googleapis.com/com.spotify.songdna.credits.v1.Credits",
                                ext232))
        );

        TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, result.status);
        assertEquals(TrackCredits.PROVIDER_SONGDNA_CREDITS, result.data.providerKind);
        assertEquals("From 232", result.data.roleGroups.get(0).contributors.get(0).name);
    }

    @Test
    public void decodeTrackCreditsViewJsonPopulatedAndEmpty() {
        String json = "{"
                + "\"trackUri\":\"" + TRACK_A + "\","
                + "\"roleCredits\":["
                + "  {\"roleTitle\":\"Performed by\",\"artists\":["
                + "    {\"name\":\"Daft Punk\",\"uri\":\"https://open.spotify.com/intl-fr/artist/0gxyHStUsqpMadRV0Di1Qt\",\"subroles\":[\"Vocals\"]},"
                + "    {\"name\":\"Session Musician\"}"
                + "  ]},"
                + "  {\"roleTitle\":\"Produced by\",\"artists\":[{\"name\":\"Nile Rodgers\",\"uri\":\"" + ARTIST_2 + "\"}]}"
                + "],"
                + "\"sourceNames\":[\"Columbia Records\"]"
                + "}";
        TrackCredits.LookupResult loaded = TrackCredits.decodeTrackCreditsViewJson(json, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, loaded.status);
        assertEquals(TrackCredits.PROVIDER_TRACK_CREDITS_VIEW, loaded.data.providerKind);
        assertEquals(2, loaded.data.roleGroups.size());
        assertEquals(ARTIST_1, loaded.data.roleGroups.get(0).contributors.get(0).artistUri);
        assertTrue(loaded.data.roleGroups.get(0).contributors.get(0).linkable);
        assertFalse(loaded.data.roleGroups.get(0).contributors.get(1).linkable);
        assertEquals(Collections.singletonList("Columbia Records"), loaded.data.sources);

        String emptyJson = "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[],\"sourceNames\":[]}";
        TrackCredits.LookupResult empty = TrackCredits.decodeTrackCreditsViewJson(emptyJson, TRACK_A);
        assertEquals(TrackCredits.Status.CONFIRMED_EMPTY, empty.status);
        assertEquals("empty", empty.reasonCode);
    }

    @Test
    public void encodeExtendedMetadataRequestContainsTrackUriAndKinds() {
        byte[] encoded = TrackCredits.encodeExtendedMetadataRequest(TRACK_A);
        assertTrue(encoded.length > TRACK_A.length());
        String asLatin = new String(encoded, StandardCharsets.ISO_8859_1);
        assertTrue(asLatin.contains(TRACK_A));
    }

    // ---- 2. Confirmed empty vs Unsupported vs Transient Failure ----

    @Test
    public void confirmedEmptyDistinctFromUnsupportedAndTransient() {
        // Synthetic zero-length Any.value (200, recognized type_url, length-0 value):
        // without an established Spotify 9.2.0.2053 contract, must classify as unverified/unsupported & non-cacheable.
        byte[] zeroLenProto = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/com.spotify.songdna.credits.v1.Credits", new byte[0]))
        );
        TrackCredits.LookupResult zeroLenRes = TrackCredits.decodeExtendedMetadataResponse(zeroLenProto, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, zeroLenRes.status);
        assertEquals("unverified_empty_payload", zeroLenRes.reasonCode);
        assertFalse(zeroLenRes.isCacheable());
        assertFalse(zeroLenRes.userMessage.toLowerCase(Locale.ROOT).contains("no credits"));

        // Unrecognized schema
        byte[] badTypeUrl = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/com.spotify.other.UnknownProto", new byte[0]))
        );
        TrackCredits.LookupResult badSchema = TrackCredits.decodeExtendedMetadataResponse(badTypeUrl, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, badSchema.status);
        assertEquals("unrecognized_schema", badSchema.reasonCode);

        // Missing entity_uri attribution
        byte[] missingAttribution = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, "", "type.googleapis.com/com.spotify.songdna.credits.v1.Credits", new byte[0]))
        );
        TrackCredits.LookupResult missingRes = TrackCredits.decodeExtendedMetadataResponse(missingAttribution, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, missingRes.status);
        assertEquals("missing_attribution", missingRes.reasonCode);

        // Wrong entity_uri attribution
        byte[] wrongUri = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_B, "type.googleapis.com/com.spotify.songdna.credits.v1.Credits", new byte[0]))
        );
        TrackCredits.LookupResult wrongRes = TrackCredits.decodeExtendedMetadataResponse(wrongUri, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, wrongRes.status);
        assertEquals("uri_mismatch", wrongRes.reasonCode);

        // 404 in-band => kind_unavailable
        byte[] kind404 = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(404, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult unavailable = TrackCredits.decodeExtendedMetadataResponse(kind404, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, unavailable.status);
        assertEquals("kind_unavailable", unavailable.reasonCode);

        // Malformed protobuf bytes
        TrackCredits.LookupResult malformedProto = TrackCredits.decodeExtendedMetadataResponse(
                new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, malformedProto.status);
        assertEquals("malformed_payload", malformedProto.reasonCode);

        // Peer transient 503 prevents claiming CONFIRMED_EMPTY
        byte[] emptyWithTransientPeer = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS, extensionData(503, TRACK_A, "", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_TRAIT, extensionData(200, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult peerFail = TrackCredits.decodeExtendedMetadataResponse(emptyWithTransientPeer, TRACK_A);
        assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, peerFail.status);
        assertEquals("http_5xx", peerFail.reasonCode);

        // JSON mismatch and malformed cases
        assertEquals("uri_mismatch",
                TrackCredits.decodeTrackCreditsViewJson("{\"trackUri\":\"" + TRACK_B + "\",\"roleCredits\":[]}", TRACK_A).reasonCode);
        assertEquals("uri_mismatch",
                TrackCredits.decodeTrackCreditsViewJson("{\"roleCredits\":[]}", TRACK_A).reasonCode);
        assertEquals("malformed_payload",
                TrackCredits.decodeTrackCreditsViewJson("{\"trackUri\":\"" + TRACK_A + "\"}", TRACK_A).reasonCode);
        assertEquals("malformed_payload",
                TrackCredits.decodeTrackCreditsViewJson("{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":\"bad\"}", TRACK_A).reasonCode);
        assertEquals("malformed_payload",
                TrackCredits.decodeTrackCreditsViewJson("{not json", TRACK_A).reasonCode);
        assertEquals("invalid_uri",
                TrackCredits.decodeTrackCreditsViewJson("{}", "spotify:episode:4cOdK2wGLETKBW3PvgPWqT").reasonCode);
    }

    // ---- 3. HTTP transport, retry, rate limit, fallback gating, security ----

    @Test
    public void transientFailureIsNotCachedAndRetrySucceeds() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Producer A", ARTIST_1))));

            AtomicLong clock = new AtomicLong(1_000L);
            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            String secretAccess = "SECRET_ACCESS_TOKEN_999";
            String secretClient = "SECRET_CLIENT_TOKEN_888";
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(secretAccess, secretClient),
                    cache,
                    clock::get,
                    server.url("/").toString()
            );

            TrackCredits.LookupResult first = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, first.status);
            assertEquals("http_5xx", first.reasonCode);
            assertFalse(first.userMessage.contains(secretAccess));
            assertFalse(first.userMessage.contains(secretClient));
            assertEquals(0, cache.size());
            assertEquals(1, server.getRequestCount()); // No fallback on 5xx!

            RecordedRequest req1 = server.takeRequest();
            assertEquals("/extended-metadata/v0/extended-metadata", req1.getPath());
            assertEquals("Bearer " + secretAccess, req1.getHeader("Authorization"));
            assertEquals(secretClient, req1.getHeader("Client-Token"));
            assertEquals("Android", req1.getHeader("App-Platform"));

            // Retry succeeds and caches
            TrackCredits.LookupResult second = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.LOADED, second.status);
            assertFalse(second.fromCache);
            assertEquals(1, cache.size());
            assertEquals(2, server.getRequestCount());

            // Next fetch hits cache with 0 network calls
            TrackCredits.LookupResult third = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.LOADED, third.status);
            assertTrue(third.fromCache);
            assertEquals(2, server.getRequestCount());
        }
    }

    @Test
    public void http429RespectsRetryAfterCooldownThenRecovers() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(429).addHeader("Retry-After", "45"));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Artist After Cooldown", ARTIST_1))));

            AtomicLong clock = new AtomicLong(10_000L);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    new TrackCredits.CreditsCache(16),
                    clock::get,
                    server.url("/").toString()
            );

            TrackCredits.LookupResult limited = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, limited.status);
            assertEquals("rate_limited", limited.reasonCode);
            assertEquals(45_000L, limited.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            // During cooldown: zero network calls even with forceRefresh=true
            clock.addAndGet(10_000L);
            TrackCredits.LookupResult stillLimited = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, stillLimited.status);
            assertEquals("rate_limited", stillLimited.reasonCode);
            assertEquals(35_000L, stillLimited.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            // After cooldown expires: succeeds
            clock.addAndGet(36_000L);
            TrackCredits.LookupResult recovered = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.LOADED, recovered.status);
            assertEquals(2, server.getRequestCount());
        }
    }

    @Test
    public void fallbackTriggersOnlyOnKindUnavailableAndNotOnConfirmedEmptyOrTransientOrMalformed() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            // Case 1: primary 404 => fallback JSON succeeds
            server.enqueue(new MockResponse().setResponseCode(404));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Written by\",\"artists\":[{\"name\":\"Fallback Writer\"}]}]}"));

            // Case 2: primary explicit zero-length Any.value => unverified UNSUPPORTED, NO fallback, NOT cached
            byte[] zeroLenProto = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                            extensionData(200, TRACK_B, "type.googleapis.com/com.spotify.songdna.credits.v1.Credits", new byte[0]))
            );
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(zeroLenProto)));

            // Case 3: primary malformed => NO fallback
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(new byte[]{(byte) 0xFF})));

            // Case 4: primary 302 redirect => NOT followed, NO fallback
            server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", server.url("/evil").toString()));

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            TrackCredits.LookupResult res1 = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.LOADED, res1.status);
            assertEquals(TrackCredits.PROVIDER_TRACK_CREDITS_VIEW, res1.data.providerKind);
            assertEquals(2, server.getRequestCount());
            assertEquals(1, cache.size());
            server.takeRequest();
            RecordedRequest fallbackReq = server.takeRequest();
            assertEquals("/track-credits-view/v0/experimental/" + TrackCredits.extractTrackId(TRACK_A) + "/credits",
                    fallbackReq.getPath());

            TrackCredits.LookupResult res2 = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, res2.status);
            assertEquals("unverified_empty_payload", res2.reasonCode);
            assertFalse(res2.isCacheable());
            assertEquals(3, server.getRequestCount());
            assertEquals(1, cache.size()); // Case 2 did NOT enter cache

            TrackCredits.LookupResult res3 = client.fetch(TRACK_C, false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, res3.status);
            assertEquals("malformed_payload", res3.reasonCode);
            assertEquals(4, server.getRequestCount());

            TrackCredits.LookupResult res4 = client.fetch(TRACK_C, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res4.status);
            assertEquals("network_error", res4.reasonCode);
            assertEquals(5, server.getRequestCount());
        }
    }

    @Test
    public void missingOrMalformedTokensAndInvalidUriMakeZeroNetworkCalls() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            TrackCreditsClient badTokenClient = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("bad\ntoken", "tok_c"),
                    new TrackCredits.CreditsCache(16),
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            TrackCredits.LookupResult invalidUri = badTokenClient.fetch("spotify:album:4cOdK2wGLETKBW3PvgPWqT", false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, invalidUri.status);
            assertEquals("invalid_uri", invalidUri.reasonCode);

            TrackCredits.LookupResult badToken = badTokenClient.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, badToken.status);
            assertEquals("session_not_ready", badToken.reasonCode);
            assertEquals(0, server.getRequestCount());
        }
    }

    // ---- 4. Cache reuse, recording-level isolation, LRU eviction, TTL, forceRefresh ----

    @Test
    public void cacheIsolatesRecordingsEvictsLruExpiresTtlAndForceRefreshes() throws Exception {
        TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(2);

        TrackCredits.LookupResult loadedA = TrackCredits.LookupResult.loaded(TRACK_A,
                new TrackCredits.CreditsData(TRACK_A,
                        Collections.singletonList(new TrackCredits.RoleGroup("Performed by",
                                Collections.singletonList(new TrackCredits.Contributor("Same Song Studio", ARTIST_1, true, null)))),
                        Collections.emptyList(), TrackCredits.PROVIDER_SONGDNA_CREDITS));
        TrackCredits.LookupResult loadedB = TrackCredits.LookupResult.loaded(TRACK_B,
                new TrackCredits.CreditsData(TRACK_B,
                        Collections.singletonList(new TrackCredits.RoleGroup("Performed by",
                                Collections.singletonList(new TrackCredits.Contributor("Same Song Live", ARTIST_2, true, null)))),
                        Collections.emptyList(), TrackCredits.PROVIDER_SONGDNA_CREDITS));
        TrackCredits.LookupResult emptyC = TrackCredits.LookupResult.confirmedEmpty(TRACK_C);

        // Recording-level isolation
        cache.put(loadedA, 1_000L);
        cache.put(loadedB, 1_000L);
        TrackCredits.LookupResult hitA = cache.get(TRACK_A, 2_000L);
        TrackCredits.LookupResult hitB = cache.get(TRACK_B, 2_000L);
        assertNotNull(hitA);
        assertNotNull(hitB);
        assertTrue(hitA.fromCache);
        assertEquals("Same Song Studio", hitA.data.roleGroups.get(0).contributors.get(0).name);
        assertEquals("Same Song Live", hitB.data.roleGroups.get(0).contributors.get(0).name);

        // Touch TRACK_A so TRACK_B becomes LRU; inserting TRACK_C evicts TRACK_B
        assertNotNull(cache.get(TRACK_A, 3_000L));
        cache.put(emptyC, 3_000L);
        assertEquals(2, cache.size());
        assertNotNull(cache.get(TRACK_A, 4_000L));
        assertNull(cache.get(TRACK_B, 4_000L));
        assertNotNull(cache.get(TRACK_C, 4_000L));

        // TTL expiry
        assertNull(cache.get(TRACK_C, 3_000L + TrackCredits.TTL_CONFIRMED_EMPTY_MS));
        assertNotNull(cache.get(TRACK_A, 1_000L + TrackCredits.TTL_LOADED_MS - 1L));
        assertNull(cache.get(TRACK_A, 1_000L + TrackCredits.TTL_LOADED_MS));

        // Malformed UNSUPPORTED and TRANSIENT_FAILURE are never cached
        cache.put(TrackCredits.LookupResult.unsupported(TRACK_A, "malformed_payload", "bad"), 5_000L);
        cache.put(TrackCredits.LookupResult.transientFailure(TRACK_B, "http_5xx", "err", 0L), 5_000L);
        assertEquals(0, cache.size());

        // kind_unavailable IS cached for 5 min
        cache.put(TrackCredits.LookupResult.unsupported(TRACK_A, "kind_unavailable", "no kind"), 5_000L);
        assertNotNull(cache.get(TRACK_A, 5_000L + TrackCredits.TTL_UNSUPPORTED_MS - 1L));
        assertNull(cache.get(TRACK_A, 5_000L + TrackCredits.TTL_UNSUPPORTED_MS));

        // forceRefresh bypasses cache in client
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "First Version", ARTIST_1))));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Refreshed Version", ARTIST_2))));

            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    new TrackCredits.CreditsCache(16),
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            assertEquals("First Version", client.fetch(TRACK_A, false, null).data.roleGroups.get(0).contributors.get(0).name);
            assertEquals("First Version", client.fetch(TRACK_A, false, null).data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(1, server.getRequestCount());

            TrackCredits.LookupResult refreshed = client.fetch(TRACK_A, true, null);
            assertFalse(refreshed.fromCache);
            assertEquals("Refreshed Version", refreshed.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(2, server.getRequestCount());
        }
    }

    // ---- 5. Stale response guards (CreditsSession) ----

    @Test
    public void sessionCloseCancelsInFlightAndRejectsLateResponse() {
        TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, true);
        TrackCredits.RequestToken token = session.beginRequest(TRACK_A);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        session.attachCancellation(token, () -> cancelled.set(true));

        assertTrue(session.isCurrent(token));
        session.close();

        assertTrue(session.isClosed());
        assertTrue(cancelled.get());
        assertFalse(session.isCurrent(token));

        // Attaching cancellation to an already-stale token invokes cancel immediately
        AtomicBoolean lateCancelled = new AtomicBoolean(false);
        session.attachCancellation(token, () -> lateCancelled.set(true));
        assertTrue(lateCancelled.get());
    }

    @Test
    public void sessionTrackChangeAndRapidReturnKeepsOriginalTokenInvalid() {
        TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, true);
        TrackCredits.RequestToken tokenA = session.beginRequest(TRACK_A);
        AtomicInteger cancelCount = new AtomicInteger(0);
        session.attachCancellation(tokenA, cancelCount::incrementAndGet);

        // Track changes A -> B
        assertTrue(session.onActiveTrackChanged(TRACK_B));
        assertEquals(1, cancelCount.get());
        assertFalse(session.isCurrent(tokenA));

        // Rapid return B -> A: original tokenA stays permanently invalid!
        session.onActiveTrackChanged(TRACK_A);
        assertFalse(session.isCurrent(tokenA));
    }

    @Test
    public void sessionNotFollowingCurrentTrackIgnoresBackgroundTrackChanges() {
        TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, false);
        TrackCredits.RequestToken token = session.beginRequest(TRACK_A);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        session.attachCancellation(token, () -> cancelled.set(true));

        assertFalse(session.onActiveTrackChanged(TRACK_B));
        assertFalse(cancelled.get());
        assertTrue(session.isCurrent(token));
    }

    // ---- 6. Artist navigation with and without a usable ID ----

    @Test
    public void artistNavigationAcceptsCanonicalUrisAndRejectsUnsafeOrMissingIds() {
        AtomicReference<String> opened = new AtomicReference<>();
        TrackCredits.ArtistNavigator recordingNav = uri -> {
            opened.set(uri);
            return true;
        };

        // Canonical spotify:artist URI
        TrackCredits.Contributor direct = new TrackCredits.Contributor("Artist One", ARTIST_1, true, null);
        assertEquals(TrackCredits.ArtistNavigationOutcome.OPENED, TrackCredits.openArtist(direct, recordingNav));
        assertEquals(ARTIST_1, opened.get());

        // Canonical open.spotify.com URL with intl prefix and query string
        opened.set(null);
        TrackCredits.Contributor webUrl = new TrackCredits.Contributor(
                "Artist Two", "https://open.spotify.com/intl-de/artist/3TVXtAsR1Inumwj472S9r4?si=abc#top", true, null);
        assertEquals(TrackCredits.ArtistNavigationOutcome.OPENED, TrackCredits.openArtist(webUrl, recordingNav));
        assertEquals(ARTIST_2, opened.get());

        // Explicit normalizeArtistId supports bare Base62 and 32-hex GID
        assertEquals(ARTIST_3, TrackCredits.normalizeArtistId("1uNFoZAHBGtllmzznpCI3s"));
        assertEquals("spotify:artist:0000000000000000000000",
                TrackCredits.normalizeArtistId("00000000000000000000000000000000"));
        assertNotNull(TrackCredits.normalizeArtistId("ffffffffffffffffffffffffffffffff"));
        assertNull(TrackCredits.normalizeArtistId("too-short"));

        // Non-navigable contributors NEVER invoke navigator
        AtomicInteger unexpectedCalls = new AtomicInteger(0);
        TrackCredits.ArtistNavigator strictNav = uri -> {
            unexpectedCalls.incrementAndGet();
            return true;
        };

        List<TrackCredits.Contributor> nonNavigable = Arrays.asList(
                new TrackCredits.Contributor("Name Only", null, true, null),
                new TrackCredits.Contributor("Flagged Unlinkable", ARTIST_1, false, null),
                new TrackCredits.Contributor("Songwriter URI", "spotify:songwriter:0gxyHStUsqpMadRV0Di1Qt", true, null),
                new TrackCredits.Contributor("Track URI", TRACK_A, true, null),
                new TrackCredits.Contributor("User URI", "spotify:user:0gxyHStUsqpMadRV0Di1Qt", true, null),
                new TrackCredits.Contributor("JS Scheme", "javascript:alert(1)", true, null),
                new TrackCredits.Contributor("Evil Host", "https://evil.example/artist/0gxyHStUsqpMadRV0Di1Qt", true, null),
                new TrackCredits.Contributor("Extra Path", "https://open.spotify.com/artist/0gxyHStUsqpMadRV0Di1Qt/related", true, null),
                new TrackCredits.Contributor("Short ID", "spotify:artist:12345", true, null),
                new TrackCredits.Contributor("Bare ID In Untrusted Field", "0gxyHStUsqpMadRV0Di1Qt", true, null)
        );
        for (TrackCredits.Contributor c : nonNavigable) {
            assertNull("Expected non-navigable for " + c.name, TrackCredits.resolveNavigableArtistUri(c));
            assertEquals(TrackCredits.ArtistNavigationOutcome.NO_USABLE_ID, TrackCredits.openArtist(c, strictNav));
        }
        assertEquals(0, unexpectedCalls.get());

        // Navigator returning false or throwing => LAUNCH_FAILED
        assertEquals(TrackCredits.ArtistNavigationOutcome.LAUNCH_FAILED, TrackCredits.openArtist(direct, uri -> false));
        assertEquals(TrackCredits.ArtistNavigationOutcome.LAUNCH_FAILED, TrackCredits.openArtist(direct, uri -> {
            throw new IllegalStateException("Activity launch failed");
        }));
    }

    // ---- 7. Menu entry point deduplication ----

    @Test
    public void shouldAddMenuActionValidatesTrackUriAndDeduplicates() {
        Set<String> ids = new HashSet<>(Arrays.asList("queue_track", "spotifyplus_bookmark"));
        assertTrue(TrackCredits.shouldAddMenuAction(TRACK_A, ids, TrackCredits.MENU_ITEM_ID));

        ids.add(TrackCredits.MENU_ITEM_ID);
        assertFalse(TrackCredits.shouldAddMenuAction(TRACK_A, ids, TrackCredits.MENU_ITEM_ID));

        assertFalse(TrackCredits.shouldAddMenuAction("spotify:episode:4cOdK2wGLETKBW3PvgPWqT", Collections.emptySet(), TrackCredits.MENU_ITEM_ID));
        assertFalse(TrackCredits.shouldAddMenuAction("spotify:album:4cOdK2wGLETKBW3PvgPWqT", Collections.emptySet(), TrackCredits.MENU_ITEM_ID));
        assertFalse(TrackCredits.shouldAddMenuAction(null, Collections.emptySet(), TrackCredits.MENU_ITEM_ID));
        assertFalse(TrackCredits.shouldAddMenuAction(TRACK_A, Collections.emptySet(), ""));
    }

    @Test
    public void emptyTypeUrlAndProviderErrorHeadersClassifyStrictly() {
        // 200 with omitted/blank Any.type_url MUST be UNSUPPORTED("unrecognized_schema"), never CONFIRMED_EMPTY
        byte[] blankTypeUrl = batchedResponse(
                extensionArrayWithHeader(0, TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult blankRes = TrackCredits.decodeExtendedMetadataResponse(blankTypeUrl, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, blankRes.status);
        assertEquals("unrecognized_schema", blankRes.reasonCode);

        // Provider-level header 503 on a recognized kind => TRANSIENT_FAILURE("http_5xx")
        byte[] provider503 = batchedResponse(
                extensionArrayWithHeader(503, TrackCredits.EXT_CREDITS_V2_TRAIT)
        );
        TrackCredits.LookupResult p503 = TrackCredits.decodeExtendedMetadataResponse(provider503, TRACK_A);
        assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, p503.status);
        assertEquals("http_5xx", p503.reasonCode);

        // Provider-level header 404 on a recognized kind => UNSUPPORTED("kind_unavailable")
        byte[] provider404 = batchedResponse(
                extensionArrayWithHeader(404, TrackCredits.EXT_CREDITS_V2_TRAIT)
        );
        TrackCredits.LookupResult p404 = TrackCredits.decodeExtendedMetadataResponse(provider404, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, p404.status);
        assertEquals("kind_unavailable", p404.reasonCode);
    }

    @Test
    public void inBand429SetsCooldownAndHttp410FallsBack() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            AtomicLong clock = new AtomicLong(500_000L);
            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "cli_b"),
                    cache,
                    clock::get,
                    server.url("").toString().replaceAll("/$", "")
            );

            // In-band 429 inside HTTP 200 BatchedExtensionResponse sets cooldown
            byte[] inBand429 = batchedResponse(
                    extensionArrayWithHeader(429, TrackCredits.EXT_SONGDNA_CREDITS)
            );
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(inBand429)));
            TrackCredits.LookupResult first = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, first.status);
            assertEquals("rate_limited", first.reasonCode);
            assertEquals(TrackCreditsClient.DEFAULT_RETRY_AFTER_MS, first.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            // Immediate retry during cooldown makes zero network calls
            clock.addAndGet(5_000L);
            TrackCredits.LookupResult blocked = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blocked.status);
            assertEquals("rate_limited", blocked.reasonCode);
            assertEquals(1, server.getRequestCount());

            // Advance past cooldown -> HTTP 410 on primary falls back cleanly to track-credits-view JSON
            clock.addAndGet(30_000L);
            server.enqueue(new MockResponse().setResponseCode(410));
            server.enqueue(new MockResponse().setResponseCode(200).setBody(
                    "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Written by\",\"artists\":[{\"name\":\"Fallback Writer\"}]}]}"
            ));
            TrackCredits.LookupResult recovered = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.LOADED, recovered.status);
            assertEquals(TrackCredits.PROVIDER_TRACK_CREDITS_VIEW, recovered.data.providerKind);
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test
    public void homonymousArtistsWithDistinctUrisAreNotCollapsed() {
        TrackCredits.Contributor first = new TrackCredits.Contributor("John Smith", ARTIST_1, true, Collections.singletonList("Guitar"));
        TrackCredits.Contributor second = new TrackCredits.Contributor("John Smith", ARTIST_2, true, Collections.singletonList("Drums"));
        TrackCredits.RoleGroup group = new TrackCredits.RoleGroup("Performed by", Arrays.asList(first, second));
        assertEquals(2, group.contributors.size());
        assertEquals(ARTIST_1, group.contributors.get(0).artistUri);
        assertEquals(ARTIST_2, group.contributors.get(1).artistUri);
    }

    // ---- 8. Review-fix regressions: false empty, type_url, JSON, session revisions, mixed 429 ----

    @Test
    public void omittedAnyOrAnyValueIsUnsupportedAndNeverCachedUnlikeExplicitZeroLength() {
        TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);

        // Omitted Any (field 3 absent) -> UNSUPPORTED("incomplete_payload"), never CONFIRMED_EMPTY or cached
        byte[] omittedAny = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS, extensionDataOmittedAny(200, TRACK_A))
        );
        TrackCredits.LookupResult resOmittedAny = TrackCredits.decodeExtendedMetadataResponse(omittedAny, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resOmittedAny.status);
        assertEquals("incomplete_payload", resOmittedAny.reasonCode);
        assertFalse(resOmittedAny.isCacheable());
        cache.put(resOmittedAny, 1_000L);
        assertEquals(0, cache.size());

        // Omitted Any.value (type_url present, field 2 absent) -> UNSUPPORTED("incomplete_payload"), not cached
        byte[] omittedVal = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionDataOmittedValue(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits"))
        );
        TrackCredits.LookupResult resOmittedVal = TrackCredits.decodeExtendedMetadataResponse(omittedVal, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resOmittedVal.status);
        assertEquals("incomplete_payload", resOmittedVal.reasonCode);
        assertFalse(resOmittedVal.isCacheable());
        cache.put(resOmittedVal, 1_000L);
        assertEquals(0, cache.size());

        // Non-empty Any.value containing only unknown fields or blank-name contributor -> incomplete_payload, not empty
        byte[] blankContributorOnly = protoBytes(1, protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "   ")
        ));
        byte[] nonEmptyButInvalid = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", blankContributorOnly))
        );
        TrackCredits.LookupResult resBlank = TrackCredits.decodeExtendedMetadataResponse(nonEmptyButInvalid, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resBlank.status);
        assertEquals("incomplete_payload", resBlank.reasonCode);
        assertFalse(resBlank.isCacheable());

        // Explicitly zero-length Any.value (field 2 present with length 0) + valid full message name ->
        // distinct reasonCode from omitted Any.value, unverified & non-cacheable (never CONFIRMED_EMPTY / "No credits")
        byte[] explicitZeroLen = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0]))
        );
        TrackCredits.LookupResult resExplicitZero = TrackCredits.decodeExtendedMetadataResponse(explicitZeroLen, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resExplicitZero.status);
        assertEquals("unverified_empty_payload", resExplicitZero.reasonCode);
        assertFalse(resExplicitZero.reasonCode.equals(resOmittedVal.reasonCode));
        assertFalse(resExplicitZero.isCacheable());
        assertFalse(resExplicitZero.userMessage.toLowerCase(Locale.ROOT).contains("no credits"));
        cache.put(resExplicitZero, 1_000L);
        assertEquals(0, cache.size());
    }

    @Test
    public void misleadingTypeSuffixesAreRejectedAsUnrecognizedSchema() {
        String[] misleadingTypeUrls = {
                "type.googleapis.com/evil.ExtendedCredits",
                "type.googleapis.com/evil.com.spotify.songdna.credits.v1.Credits",
                "type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait/extra",
                "com.spotify.songdna.credits.v1.Credits"
        };
        int[] kinds = {
                TrackCredits.EXT_TRACK_EXTENDED_CREDITS,
                TrackCredits.EXT_SONGDNA_CREDITS,
                TrackCredits.EXT_CREDITS_V2_TRAIT,
                TrackCredits.EXT_SONGDNA_CREDITS
        };
        for (int i = 0; i < misleadingTypeUrls.length; i++) {
            byte[] payload = batchedResponse(
                    extensionArray(kinds[i], extensionData(200, TRACK_A, misleadingTypeUrls[i], new byte[0]))
            );
            TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(payload, TRACK_A);
            assertEquals("Expected UNSUPPORTED for " + misleadingTypeUrls[i],
                    TrackCredits.Status.UNSUPPORTED, result.status);
            assertEquals("unrecognized_schema", result.reasonCode);
            assertFalse(result.isCacheable());
        }
    }

    @Test
    public void malformedOrIncompleteJsonRolesNeverEstablishConfirmedEmpty() {
        String[] invalidJsonPayloads = {
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\"}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\",\"artists\":null}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\",\"artists\":[]}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\",\"artists\":[{}]}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\",\"artists\":[{\"name\":\"   \"}]}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Produced by\",\"artists\":[\"bad\"]}]}",
                "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[],\"sourceNames\":[123]}"
        };
        for (String payload : invalidJsonPayloads) {
            TrackCredits.LookupResult result = TrackCredits.decodeTrackCreditsViewJson(payload, TRACK_A);
            assertEquals("Expected UNSUPPORTED for " + payload, TrackCredits.Status.UNSUPPORTED, result.status);
            assertEquals("malformed_payload", result.reasonCode);
            assertFalse(result.isCacheable());
        }
    }

    @Test
    public void mixedEmptyWithUnknownOrMalformedOrIncompleteExtensionNeverClaimsConfirmedEmpty() {
        // Empty 232 + unknown extension kind 999 -> unrecognized_schema, not CONFIRMED_EMPTY
        byte[] emptyPlusUnknown = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(999,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.unknown.FutureCredits", new byte[0]))
        );
        TrackCredits.LookupResult resUnknown = TrackCredits.decodeExtendedMetadataResponse(emptyPlusUnknown, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resUnknown.status);
        assertEquals("unrecognized_schema", resUnknown.reasonCode);
        assertFalse(resUnknown.isCacheable());

        // Empty 232 + malformed 186 -> malformed_payload, not CONFIRMED_EMPTY
        byte[] emptyPlusMalformed = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait",
                                new byte[]{(byte) 0xFF, (byte) 0xFF}))
        );
        TrackCredits.LookupResult resMalformed = TrackCredits.decodeExtendedMetadataResponse(emptyPlusMalformed, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resMalformed.status);
        assertEquals("malformed_payload", resMalformed.reasonCode);
        assertFalse(resMalformed.isCacheable());

        // Empty 232 + omitted Any.value on 186 -> incomplete_payload, not CONFIRMED_EMPTY
        byte[] emptyPlusOmittedValue = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionDataOmittedValue(200, TRACK_A, "type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait"))
        );
        TrackCredits.LookupResult resIncomplete = TrackCredits.decodeExtendedMetadataResponse(emptyPlusOmittedValue, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resIncomplete.status);
        assertEquals("incomplete_payload", resIncomplete.reasonCode);
        assertFalse(resIncomplete.isCacheable());

        // Zero-length 232 + valid populated 186 -> LOADED (zero-length payload must not suppress valid credits)
        byte[] populated186Payload = protoBytes(1, protoMessage(
                protoString(1, "Valid Producer"),
                protoString(2, "Producer"),
                protoString(3, ARTIST_1),
                protoBytes(6, protoString(1, "Produced by"))
        ));
        byte[] zeroLenPlusLoaded = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait",
                                populated186Payload))
        );
        TrackCredits.LookupResult resLoaded = TrackCredits.decodeExtendedMetadataResponse(zeroLenPlusLoaded, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, resLoaded.status);
        assertEquals(TrackCredits.PROVIDER_CREDITS_V2_TRAIT, resLoaded.data.providerKind);
        assertEquals("Valid Producer", resLoaded.data.roleGroups.get(0).contributors.get(0).name);

        // Zero-length 232 + entry 404 on 186 -> unverified_empty_payload (non-cacheable), never kind_unavailable or CONFIRMED_EMPTY
        byte[] emptyPlus404 = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(404, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult res404 = TrackCredits.decodeExtendedMetadataResponse(emptyPlus404, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, res404.status);
        assertEquals("unverified_empty_payload", res404.reasonCode);
        assertFalse(res404.isCacheable());

        // Zero-length 232 + provider-header 404 on 186 -> unverified_empty_payload (non-cacheable)
        byte[] emptyPlusHeader404 = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArrayWithHeader(404, TrackCredits.EXT_CREDITS_V2_TRAIT)
        );
        TrackCredits.LookupResult resHeader404 = TrackCredits.decodeExtendedMetadataResponse(emptyPlusHeader404, TRACK_A);
        assertEquals(TrackCredits.Status.UNSUPPORTED, resHeader404.status);
        assertEquals("unverified_empty_payload", resHeader404.reasonCode);
        assertFalse(resHeader404.isCacheable());

        // Zero-length 232 + transient 503 on 186 -> transient failure preserves precedence
        byte[] emptyPlus503 = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(503, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult res503 = TrackCredits.decodeExtendedMetadataResponse(emptyPlus503, TRACK_A);
        assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res503.status);
        assertEquals("http_5xx", res503.reasonCode);

        // Zero-length 232 + 429 on 186 -> rate_limited transient failure preserves precedence
        byte[] emptyPlus429 = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                        extensionData(429, TRACK_A, "", new byte[0]))
        );
        TrackCredits.LookupResult res429 = TrackCredits.decodeExtendedMetadataResponse(emptyPlus429, TRACK_A);
        assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res429.status);
        assertEquals("rate_limited", res429.reasonCode);
    }

    @Test
    public void sessionBannerRevisionAndLoadCurrentSongRevalidationGuards() {
        // Scenario 1: A -> B -> A while A's request is still in flight (before banner renders)
        TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
        TrackCredits.RequestToken tokenA = session.beginRequest(TRACK_A);
        AtomicInteger cancelledA = new AtomicInteger(0);
        session.attachCancellation(tokenA, cancelledA::incrementAndGet);

        TrackCredits.CreditsSession.PlaybackNotification toB = session.onPlaybackTrackUpdated(TRACK_B);
        assertNotNull(toB);
        assertEquals(1L, toB.playbackRevision);
        assertTrue(toB.showBanner);
        assertEquals(1, cancelledA.get());
        assertFalse(session.isCurrent(tokenA));
        assertFalse(session.markResultDelivered(tokenA));

        TrackCredits.CreditsSession.PlaybackNotification backToA = session.onPlaybackTrackUpdated(TRACK_A);
        assertNotNull(backToA);
        assertEquals(2L, backToA.playbackRevision);
        assertEquals(TRACK_A, backToA.activeTrackUri);
        assertTrue(backToA.showBanner); // A's initial request never rendered, so banner stays available
        assertFalse(session.isCurrent(tokenA)); // A's original request stays permanently invalidated
        assertFalse(session.isBannerUpdateCurrent(toB.playbackRevision)); // Queued B banner discarded
        assertTrue(session.isBannerUpdateCurrent(backToA.playbackRevision));

        // Stale tap on old B button when live playback is A -> rejected
        TrackCredits.CreditsSession.LoadCurrentDecision staleTapB =
                session.revalidateLoadCurrentSong(toB.playbackRevision, TRACK_B, TRACK_A);
        assertFalse(staleTapB.allowed);

        // Current tap for rev 2 when live playback is A -> allowed
        TrackCredits.CreditsSession.LoadCurrentDecision validTapA =
                session.revalidateLoadCurrentSong(backToA.playbackRevision, TRACK_A, TRACK_A);
        assertTrue(validTapA.allowed);
        assertEquals(TRACK_A, validTapA.targetTrackUri);

        // Complete a new load for A, then transition A -> B -> C and verify queued B banner + ended-track tap
        TrackCredits.RequestToken tokenA2 = session.beginRequest(TRACK_A);
        assertTrue(session.markResultDelivered(tokenA2));

        TrackCredits.CreditsSession.PlaybackNotification toB2 = session.onPlaybackTrackUpdated(TRACK_B);
        TrackCredits.CreditsSession.PlaybackNotification toC = session.onPlaybackTrackUpdated(TRACK_C);
        assertNotNull(toB2);
        assertNotNull(toC);
        assertFalse(session.isBannerUpdateCurrent(toB2.playbackRevision));
        assertTrue(session.isBannerUpdateCurrent(toC.playbackRevision));

        // Tapping C's button after playback has stopped/ended (live = null) -> rejected
        TrackCredits.CreditsSession.LoadCurrentDecision endedTap =
                session.revalidateLoadCurrentSong(toC.playbackRevision, TRACK_C, null);
        assertFalse(endedTap.allowed);
        assertTrue(endedTap.showBanner);
        assertNull(endedTap.currentActiveUri);

        // Scenario 2: A -> B -> A AFTER A had already rendered -> stale B banner hides cleanly
        TrackCredits.CreditsSession renderedSession = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
        TrackCredits.RequestToken renderedToken = renderedSession.beginRequest(TRACK_A);
        assertTrue(renderedSession.markResultDelivered(renderedToken));
        TrackCredits.CreditsSession.PlaybackNotification moveB = renderedSession.onPlaybackTrackUpdated(TRACK_B);
        assertTrue(moveB.showBanner);
        TrackCredits.CreditsSession.PlaybackNotification returnA = renderedSession.onPlaybackTrackUpdated(TRACK_A);
        assertFalse(returnA.showBanner);
        assertFalse(renderedSession.isCurrent(renderedToken));

        // Scenario 3: Dismissal blocks callbacks, banners, and Load Current Song taps
        TrackCredits.RequestToken activeBeforeClose = renderedSession.beginRequest(TRACK_A);
        AtomicBoolean cancelledOnClose = new AtomicBoolean(false);
        renderedSession.attachCancellation(activeBeforeClose, () -> cancelledOnClose.set(true));
        renderedSession.close();
        assertTrue(cancelledOnClose.get());
        assertFalse(renderedSession.markResultDelivered(activeBeforeClose));
        assertFalse(renderedSession.isBannerUpdateCurrent(renderedSession.getPlaybackRevision()));
        assertFalse(renderedSession.revalidateLoadCurrentSong(
                renderedSession.getPlaybackRevision(), TRACK_A, TRACK_A).allowed);

        // Scenario 4: Sheet opened for non-playing track ignores background playback changes
        TrackCredits.CreditsSession nonPlaying = new TrackCredits.CreditsSession(TRACK_A, TRACK_B, false);
        TrackCredits.RequestToken nonPlayingToken = nonPlaying.beginRequest(TRACK_A);
        assertNull(nonPlaying.onPlaybackTrackUpdated(TRACK_C));
        assertNull(nonPlaying.onPlaybackTrackUpdated(null));
        assertTrue(nonPlaying.isCurrent(nonPlayingToken));
    }

    @Test
    public void mixedLoadedPlus429DisplaysCreditsEstablishesClientCooldownAndRecovers() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();

            byte[] loadedTraitPayload = protoMessage(
                    protoBytes(1, protoMessage(
                            protoString(1, "Rick Astley"),
                            protoString(2, "Vocals"),
                            protoString(3, ARTIST_1),
                            protoBytes(6, protoString(1, "Performed by"))
                    ))
            );
            byte[] mixedLoadedPlus429 = batchedResponse(
                    extensionArrayWithHeader(0, TrackCredits.EXT_CREDITS_V2_TRAIT,
                            extensionData(200, TRACK_A, "type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait",
                                    loadedTraitPayload)),
                    extensionArrayWithHeader(429, TrackCredits.EXT_SONGDNA_CREDITS,
                            extensionData(429, TRACK_A, "", new byte[0]))
            );

            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Retry-After", "45")
                    .setBody(new Buffer().write(mixedLoadedPlus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_B, "Producer B", ARTIST_2))));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Refreshed Producer A", ARTIST_3))));

            AtomicLong clock = new AtomicLong(1_000_000L);
            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    clock::get,
                    server.url("/").toString()
            );

            // Mixed loaded + 429 returns LOADED credits AND sets 45s client-wide cooldown without fallback
            TrackCredits.LookupResult first = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.LOADED, first.status);
            assertTrue(first.rateLimited);
            assertEquals(45_000L, first.retryAfterMs);
            assertEquals("Rick Astley", first.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(1, server.getRequestCount());

            // During cooldown: cached lookup for TRACK_A still serves cached credits
            clock.addAndGet(10_000L);
            TrackCredits.LookupResult cachedHit = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.LOADED, cachedHit.status);
            assertTrue(cachedHit.fromCache);
            assertFalse(cachedHit.rateLimited);
            assertEquals(1, server.getRequestCount());

            // During cooldown: forceRefresh on TRACK_A is blocked before any network call
            TrackCredits.LookupResult blockedRefresh = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedRefresh.status);
            assertEquals("rate_limited", blockedRefresh.reasonCode);
            assertEquals(35_000L, blockedRefresh.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            // During cooldown: lookup for another uncached recording TRACK_B is also blocked before network call
            TrackCredits.LookupResult blockedOther = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedOther.status);
            assertEquals("rate_limited", blockedOther.reasonCode);
            assertEquals(35_000L, blockedOther.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            // After cooldown expires: TRACK_B and forceRefresh on TRACK_A recover cleanly
            clock.addAndGet(36_000L);
            TrackCredits.LookupResult recoveredB = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.LOADED, recoveredB.status);
            assertEquals("Producer B", recoveredB.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(2, server.getRequestCount());

            TrackCredits.LookupResult refreshedA = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.LOADED, refreshedA.status);
            assertEquals("Refreshed Producer A", refreshedA.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test
    public void retryAfterParsingIsOverflowSafeAndHttp429NeverTriggersFallback() throws Exception {
        long now = 1_000_000L;
        // Seconds that would overflow Long (seconds * 1000L) or exceed Long.MAX_VALUE clamp to 300s
        assertEquals(300_000L, TrackCreditsClient.parseRetryAfterMs("9223372036854776", now));
        assertEquals(300_000L, TrackCreditsClient.parseRetryAfterMs("99999999999999999999999999999", now));
        assertEquals(300_000L, TrackCreditsClient.parseRetryAfterMs("999", now));
        assertEquals(1_000L, TrackCreditsClient.parseRetryAfterMs("0", now));
        assertEquals(1_000L, TrackCreditsClient.parseRetryAfterMs("-50", now));

        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(429).addHeader("Retry-After", "9223372036854776"));

            AtomicLong clock = new AtomicLong(now);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    new TrackCredits.CreditsCache(16),
                    clock::get,
                    server.url("/").toString()
            );

            TrackCredits.LookupResult limited = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, limited.status);
            assertEquals("rate_limited", limited.reasonCode);
        assertEquals(300_000L, limited.retryAfterMs);
            assertEquals(1, server.getRequestCount()); // Never triggers fallback
        }
    }

    @Test
    public void sanitizeTypeUrlForDiagnosticPermitsOnlyAllowlistedMessageTypes() {
        assertEquals("missing", TrackCredits.sanitizeTypeUrlForDiagnostic(null));
        assertEquals("missing", TrackCredits.sanitizeTypeUrlForDiagnostic(""));

        assertEquals("type.googleapis.com/spotify.songdna.credits.v1.Credits",
                TrackCredits.sanitizeTypeUrlForDiagnostic("type.googleapis.com/spotify.songdna.credits.v1.Credits"));
        assertEquals("type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait",
                TrackCredits.sanitizeTypeUrlForDiagnostic("type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait"));
        assertEquals("type.googleapis.com/spotify.extendedcredits.ExtendedCredits",
                TrackCredits.sanitizeTypeUrlForDiagnostic("type.googleapis.com/spotify.extendedcredits.ExtendedCredits"));

        String[] unsafeOrUnknown = {
                "type.googleapis.com/BQD_secret_access_token_1234567890",
                "type.googleapis.com/eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyMTIzIn0.sig_abc_123",
                "type.googleapis.com/spotify.unknown.SecretMessage",
                "spotify.songdna.credits.v1.Credits",
                "type.googleapis.com/spotify.songdna.credits.v1.Credits/extra",
                "type.googleapis.com/foo?token=secret",
                "https://evil.example/type.googleapis.com/spotify.songdna.credits.v1.Credits",
                "Bearer secret_header"
        };
        for (String candidate : unsafeOrUnknown) {
            assertEquals("Expected redaction for " + candidate,
                    "redacted", TrackCredits.sanitizeTypeUrlForDiagnostic(candidate));
        }

        String jwtTypeUrl = "type.googleapis.com/eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyMTIzIn0.sig_abc_123";
        byte[] payload = batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, TRACK_A, jwtTypeUrl, new byte[0]))
        );
        List<String> diagnostics = new ArrayList<>();
        TrackCredits.LookupResult decoded = TrackCredits.decodeExtendedMetadataResponse(payload, TRACK_A, diagnostics::add);
        assertEquals(TrackCredits.Status.UNSUPPORTED, decoded.status);
        assertEquals("unrecognized_schema", decoded.reasonCode);
        String joined = String.join("\n", diagnostics);
        assertTrue(joined.contains("type=redacted"));
        assertFalse(joined.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertFalse(joined.contains("sig_abc_123"));
    }

    @Test
    public void mixedZeroLengthAndUnsupportedSkipsFallbackIsNotCachedAndPreserves429Cooldown() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            AtomicLong clock = new AtomicLong(2_000_000L);
            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    clock::get,
                    server.url("/").toString()
            );

            // Case 1: Zero-length 232 + entry 404 on 186 -> unverified_empty_payload, NOT cached, NO JSON fallback
            byte[] emptyPlus404 = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                            extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                            extensionData(404, TRACK_A, "", new byte[0]))
            );
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(emptyPlus404)));

            TrackCredits.LookupResult res1 = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, res1.status);
            assertEquals("unverified_empty_payload", res1.reasonCode);
            assertFalse(res1.isCacheable());
            assertEquals(0, cache.size());
            assertEquals(1, server.getRequestCount());

            // Case 2: Zero-length 232 + 404 on 186 + 429 on unrecognized kind 999 -> unverified_empty_payload,
            // rateLimited=true, sets 30s cooldown, NOT cached, NO JSON fallback
            byte[] emptyPlus404Plus429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                            extensionData(200, TRACK_A, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                            extensionData(404, TRACK_A, "", new byte[0])),
                    extensionArrayWithHeader(429, 999)
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "30")
                    .setBody(new Buffer().write(emptyPlus404Plus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_B, "Producer B", ARTIST_2))));

            TrackCredits.LookupResult res2 = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, res2.status);
            assertEquals("unverified_empty_payload", res2.reasonCode);
            assertTrue(res2.rateLimited);
            assertEquals(30_000L, res2.retryAfterMs);
            assertFalse(res2.isCacheable());
            assertEquals(0, cache.size());
            assertEquals(2, server.getRequestCount());

            // During cooldown: TRACK_B is blocked before any network call
            clock.addAndGet(5_000L);
            TrackCredits.LookupResult blockedB = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedB.status);
            assertEquals("rate_limited", blockedB.reasonCode);
            assertEquals(2, server.getRequestCount());

            // After cooldown expires: TRACK_B succeeds
            clock.addAndGet(26_000L);
            TrackCredits.LookupResult loadedB = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.LOADED, loadedB.status);
            assertEquals(3, server.getRequestCount());

            // Case 3: Zero-length 232 + 429 on recognized kind 186 -> TRANSIENT_FAILURE("rate_limited"), sets cooldown
            byte[] emptyPlusRecognized429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                            extensionData(200, TRACK_C, "type.googleapis.com/spotify.songdna.credits.v1.Credits", new byte[0])),
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT,
                            extensionData(429, TRACK_C, "", new byte[0]))
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "20")
                    .setBody(new Buffer().write(emptyPlusRecognized429)));
            TrackCredits.LookupResult res3 = client.fetch(TRACK_C, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res3.status);
            assertEquals("rate_limited", res3.reasonCode);
            assertEquals(20_000L, res3.retryAfterMs);
            assertEquals(4, server.getRequestCount());

            // Cooldown blocks immediate retry on TRACK_C
            TrackCredits.LookupResult blockedC = client.fetch(TRACK_C, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedC.status);
            assertEquals("rate_limited", blockedC.reasonCode);
            assertEquals(4, server.getRequestCount());
        }
    }

    @Test
    public void activeHttpCallCancelledOnSessionClosePreventsDeliveryAndCacheAndAllowsNextLookup() throws Exception {
        runActiveHttpCancellationScenario(
                (session, token) -> session.close(),
                (server, client, cache, delivered) -> {
                    TrackCredits.CreditsSession nextSession = new TrackCredits.CreditsSession(TRACK_B, TRACK_B, true);
                    TrackCredits.RequestToken nextToken = nextSession.beginRequest(TRACK_B);
                    TrackCredits.LookupResult nextResult = client.fetch(
                            TRACK_B, false, cancel -> nextSession.attachCancellation(nextToken, cancel));
                    if (nextSession.markResultDelivered(nextToken)) {
                        delivered.add(nextResult);
                    }
                    assertEquals(TrackCredits.Status.LOADED, nextResult.status);
                    assertEquals(1, delivered.size());
                    assertEquals(1, cache.size());
                    assertNotNull(cache.get(TRACK_B, 2_000L));
                    assertNull(cache.get(TRACK_A, 2_000L));
                },
                TRACK_B
        );
    }

    @Test
    public void activeHttpCallCancelledOnTrackChangePreventsDeliveryAndCacheAndAllowsNewTrackLookup() throws Exception {
        runActiveHttpCancellationScenario(
                (session, token) -> {
                    TrackCredits.CreditsSession.PlaybackNotification n = session.onPlaybackTrackUpdated(TRACK_B);
                    assertNotNull(n);
                    assertTrue(n.showBanner);
                },
                (server, client, cache, delivered) -> {
                    TrackCredits.CreditsSession nextSession = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
                    TrackCredits.CreditsSession.PlaybackNotification toB = nextSession.onPlaybackTrackUpdated(TRACK_B);
                    assertNotNull(toB);
                    TrackCredits.CreditsSession.LoadCurrentDecision decision =
                            nextSession.revalidateLoadCurrentSong(toB.playbackRevision, TRACK_B, TRACK_B);
                    assertTrue(decision.allowed);
                    TrackCredits.RequestToken tokenB = nextSession.beginRequest(decision.targetTrackUri);
                    TrackCredits.LookupResult nextResult = client.fetch(
                            decision.targetTrackUri, false, cancel -> nextSession.attachCancellation(tokenB, cancel));
                    if (nextSession.markResultDelivered(tokenB)) {
                        delivered.add(nextResult);
                    }
                    assertEquals(TrackCredits.Status.LOADED, nextResult.status);
                    assertEquals(1, delivered.size());
                    assertEquals(1, cache.size());
                    assertNotNull(cache.get(TRACK_B, 2_000L));
                    assertNull(cache.get(TRACK_A, 2_000L));
                },
                TRACK_B
        );
    }

    @Test
    public void activeHttpCallCancelledOnRapidABAReturnStaysInvalidAndAllowsFreshLookup() throws Exception {
        AtomicReference<TrackCredits.CreditsSession> sessionRef = new AtomicReference<>();
        AtomicLong revARef = new AtomicLong();
        runActiveHttpCancellationScenario(
                (session, token) -> {
                    sessionRef.set(session);
                    TrackCredits.CreditsSession.PlaybackNotification toB = session.onPlaybackTrackUpdated(TRACK_B);
                    assertNotNull(toB);
                    TrackCredits.CreditsSession.PlaybackNotification backToA = session.onPlaybackTrackUpdated(TRACK_A);
                    assertNotNull(backToA);
                    assertTrue(backToA.showBanner);
                    assertFalse(session.isCurrent(token));
                    revARef.set(backToA.playbackRevision);
                },
                (server, client, cache, delivered) -> {
                    TrackCredits.CreditsSession session = sessionRef.get();
                    TrackCredits.CreditsSession.LoadCurrentDecision decision =
                            session.revalidateLoadCurrentSong(revARef.get(), TRACK_A, TRACK_A);
                    assertTrue(decision.allowed);
                    TrackCredits.RequestToken freshToken = session.beginRequest(TRACK_A);
                    TrackCredits.LookupResult nextResult = client.fetch(
                            TRACK_A, false, cancel -> session.attachCancellation(freshToken, cancel));
                    if (session.markResultDelivered(freshToken)) {
                        delivered.add(nextResult);
                    }
                    assertEquals(TrackCredits.Status.LOADED, nextResult.status);
                    assertEquals(1, delivered.size());
                    assertEquals(1, cache.size());
                    assertNotNull(cache.get(TRACK_A, 2_000L));
                },
                TRACK_A
        );
    }

    @FunctionalInterface
    private interface SessionCancellationTrigger {
        void trigger(TrackCredits.CreditsSession session, TrackCredits.RequestToken token);
    }

    @FunctionalInterface
    private interface PostCancellationAssertion {
        void verify(MockWebServer server, TrackCreditsClient client, TrackCredits.CreditsCache cache,
                List<TrackCredits.LookupResult> delivered) throws Exception;
    }

    private static void runActiveHttpCancellationScenario(
            SessionCancellationTrigger cancelTrigger,
            PostCancellationAssertion followUp,
            String followUpTrackUri
    ) throws Exception {
        CountDownLatch serverReceivedFirst = new CountDownLatch(1);
        CountDownLatch releaseFirstResponse = new CountDownLatch(1);
        CountDownLatch okHttpCanceledLatch = new CountDownLatch(1);
        AtomicInteger requestCount = new AtomicInteger(0);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                    int n = requestCount.incrementAndGet();
                    if (n == 1) {
                        serverReceivedFirst.countDown();
                        releaseFirstResponse.await(15, TimeUnit.SECONDS);
                        return new MockResponse().setResponseCode(200)
                                .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Stale Producer A", ARTIST_1)));
                    }
                    return new MockResponse().setResponseCode(200)
                            .setBody(new Buffer().write(sampleLoadedProto(followUpTrackUri, "Fresh Producer", ARTIST_2)));
                }
            });
            server.start();

            OkHttpClient observableHttp = new OkHttpClient.Builder()
                    .eventListener(new EventListener() {
                        @Override
                        public void canceled(Call call) {
                            okHttpCanceledLatch.countDown();
                        }
                    })
                    .build();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            AtomicLong clock = new AtomicLong(1_000L);
            TrackCreditsClient client = new TrackCreditsClient(
                    observableHttp,
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    clock::get,
                    server.url("/").toString()
            );

            TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken token = session.beginRequest(TRACK_A);
            List<TrackCredits.LookupResult> delivered = Collections.synchronizedList(new ArrayList<>());

            Future<TrackCredits.LookupResult> inFlight = executor.submit(() -> {
                TrackCredits.LookupResult res = client.fetch(
                        TRACK_A, false, cancel -> session.attachCancellation(token, cancel));
                if (session.markResultDelivered(token)) {
                    delivered.add(res);
                }
                return res;
            });

            // Wait until the real OkHttp Call is actively executing on the server.
            assertTrue("Server did not receive initial HTTP request in time",
                    serverReceivedFirst.await(5, TimeUnit.SECONDS));

            // Trigger cancellation while the server is still holding the first response.
            cancelTrigger.trigger(session, token);

            assertTrue("OkHttp EventListener.canceled was not invoked promptly",
                    okHttpCanceledLatch.await(3, TimeUnit.SECONDS));
            TrackCredits.LookupResult cancelledResult = inFlight.get(3, TimeUnit.SECONDS);
            assertEquals("Call should have been aborted before server released response",
                    1L, releaseFirstResponse.getCount());
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, cancelledResult.status);
            assertEquals("cancelled", cancelledResult.reasonCode);
            assertTrue(delivered.isEmpty());
            assertFalse(session.markResultDelivered(token));
            assertEquals(0, cache.size());

            // Release the held server handler and verify no late delivery or cache pollution occurs.
            releaseFirstResponse.countDown();
            assertTrue(delivered.isEmpty());
            assertEquals(0, cache.size());

            // Subsequent lookup succeeds cleanly.
            followUp.verify(server, client, cache, delivered);
            assertEquals(2, server.getRequestCount());
        } finally {
            releaseFirstResponse.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void mixedUnrecognized429WithRecognizedTransientPreservesClassificationAndEnforcesCooldown() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            AtomicLong clock = new AtomicLong(3_000_000L);
            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    clock::get,
                    server.url("/").toString()
            );

            // 1. Recognized 186 -> 401 + unrecognized 999 -> 429 (Retry-After: 40)
            byte[] auth401Plus429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT, extensionData(401, TRACK_A, "", new byte[0])),
                    extensionArrayWithHeader(429, 999)
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "40")
                    .setBody(new Buffer().write(auth401Plus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_B, "Recovered After 401+429", ARTIST_2))));

            TrackCredits.LookupResult res401 = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res401.status);
            assertEquals("http_401", res401.reasonCode);
            assertTrue(res401.rateLimited);
            assertEquals(40_000L, res401.retryAfterMs);
            assertFalse(res401.isCacheable());
            assertEquals(0, cache.size());
            assertEquals(1, server.getRequestCount());

            clock.addAndGet(10_000L);
            TrackCredits.LookupResult blockedAfter401 = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedAfter401.status);
            assertEquals("rate_limited", blockedAfter401.reasonCode);
            assertEquals(30_000L, blockedAfter401.retryAfterMs);
            assertEquals(1, server.getRequestCount());

            clock.addAndGet(31_000L);
            TrackCredits.LookupResult recovered1 = client.fetch(TRACK_B, false, null);
            assertEquals(TrackCredits.Status.LOADED, recovered1.status);
            assertEquals(2, server.getRequestCount());

            // 2. Recognized 186 -> 403 + unrecognized 999 -> 429 (Retry-After: 25)
            byte[] forbidden403Plus429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT, extensionData(403, TRACK_A, "", new byte[0])),
                    extensionArrayWithHeader(429, 999)
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "25")
                    .setBody(new Buffer().write(forbidden403Plus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Recovered After 403+429", ARTIST_1))));

            TrackCredits.LookupResult res403 = client.fetch(TRACK_A, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res403.status);
            assertEquals("http_403", res403.reasonCode);
            assertTrue(res403.rateLimited);
            assertEquals(25_000L, res403.retryAfterMs);
            assertEquals(3, server.getRequestCount());

            TrackCredits.LookupResult blockedAfter403 = client.fetch(TRACK_A, true, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, blockedAfter403.status);
            assertEquals("rate_limited", blockedAfter403.reasonCode);
            assertEquals(3, server.getRequestCount());

            clock.addAndGet(26_000L);
            assertEquals(TrackCredits.Status.LOADED, client.fetch(TRACK_A, false, null).status);
            assertEquals(4, server.getRequestCount());

            // 3. Recognized 186 -> 503 + unrecognized 999 -> 429 (Retry-After: 15)
            byte[] server503Plus429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_CREDITS_V2_TRAIT, extensionData(503, TRACK_C, "", new byte[0])),
                    extensionArrayWithHeader(429, 999)
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "15")
                    .setBody(new Buffer().write(server503Plus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_C, "Recovered After 503+429", ARTIST_3))));

            TrackCredits.LookupResult res503 = client.fetch(TRACK_C, false, null);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, res503.status);
            assertEquals("http_5xx", res503.reasonCode);
            assertTrue(res503.rateLimited);
            assertEquals(15_000L, res503.retryAfterMs);
            assertEquals(5, server.getRequestCount());

            TrackCredits.LookupResult blockedAfter503 = client.fetch(TRACK_C, true, null);
            assertEquals("rate_limited", blockedAfter503.reasonCode);
            assertEquals(5, server.getRequestCount());

            clock.addAndGet(16_000L);
            assertEquals(TrackCredits.Status.LOADED, client.fetch(TRACK_C, false, null).status);
            assertEquals(6, server.getRequestCount());

            // 4. Recognized 232 -> 404 (kind_unavailable) + unrecognized 999 -> 429 (Retry-After: 20)
            // Must preserve UNSUPPORTED("kind_unavailable"), set rateLimited=true, NOT cache, and NOT trigger JSON fallback
            cache.invalidate(TRACK_C);
            byte[] unavail404Plus429 = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS, extensionData(404, TRACK_C, "", new byte[0])),
                    extensionArrayWithHeader(429, 999)
            );
            server.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Retry-After", "20")
                    .setBody(new Buffer().write(unavail404Plus429)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_C, "Recovered After 404+429", ARTIST_3))));

            TrackCredits.LookupResult res404 = client.fetch(TRACK_C, false, null);
            assertEquals(TrackCredits.Status.UNSUPPORTED, res404.status);
            assertEquals("kind_unavailable", res404.reasonCode);
            assertTrue(res404.rateLimited);
            assertEquals(20_000L, res404.retryAfterMs);
            assertFalse(res404.isCacheable());
            assertNull(cache.get(TRACK_C, clock.get()));
            assertEquals(7, server.getRequestCount());

            TrackCredits.LookupResult blockedAfter404 = client.fetch(TRACK_C, false, null);
            assertEquals("rate_limited", blockedAfter404.reasonCode);
            assertEquals(7, server.getRequestCount());

            clock.addAndGet(21_000L);
            assertEquals(TrackCredits.Status.LOADED, client.fetch(TRACK_C, false, null).status);
            assertEquals(8, server.getRequestCount());
        }
    }

    @Test
    public void cancellationAfterProtobufDecodePreventsCacheInsertionAndDeliveryAndAllowsFreshLookup() throws Exception {
        CountDownLatch decodedLatch = new CountDownLatch(1);
        CountDownLatch releaseDecodeLatch = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Stale Producer", ARTIST_1))));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Fresh Producer", ARTIST_2))));
            server.start();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    () -> 10_000L,
                    server.url("/").toString()
            );
            AtomicInteger decodeCount = new AtomicInteger(0);
            client.setProtobufDecoderForTest((bytes, uri) -> {
                TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(bytes, uri);
                if (decodeCount.incrementAndGet() == 1) {
                    decodedLatch.countDown();
                    try {
                        assertTrue("Release latch timed out", releaseDecodeLatch.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                return result;
            });

            TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken token = session.beginRequest(TRACK_A);
            List<TrackCredits.LookupResult> delivered = Collections.synchronizedList(new ArrayList<>());

            Future<TrackCredits.LookupResult> future = executor.submit(() -> {
                TrackCredits.LookupResult res = client.fetch(
                        TRACK_A, false, cancel -> session.attachCancellation(token, cancel));
                if (session.markResultDelivered(token)) {
                    delivered.add(res);
                }
                return res;
            });

            assertTrue("Protobuf decoder was not reached in time", decodedLatch.await(5, TimeUnit.SECONDS));
            session.close();
            releaseDecodeLatch.countDown();

            TrackCredits.LookupResult cancelled = future.get(5, TimeUnit.SECONDS);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, cancelled.status);
            assertEquals("cancelled", cancelled.reasonCode);
            assertTrue(delivered.isEmpty());
            assertFalse(session.markResultDelivered(token));
            assertEquals(0, cache.size());
            assertEquals(1, server.getRequestCount());

            // Fresh lookup succeeds cleanly and caches
            TrackCredits.CreditsSession freshSession = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken freshToken = freshSession.beginRequest(TRACK_A);
            TrackCredits.LookupResult freshResult = client.fetch(
                    TRACK_A, false, cancel -> freshSession.attachCancellation(freshToken, cancel));
            assertTrue(freshSession.markResultDelivered(freshToken));
            assertEquals(TrackCredits.Status.LOADED, freshResult.status);
            assertEquals("Fresh Producer", freshResult.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(1, cache.size());
            assertEquals(2, server.getRequestCount());
        } finally {
            releaseDecodeLatch.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void cancellationAfterProtobufKindUnavailablePreventsJsonFallbackAndCache() throws Exception {
        CountDownLatch decodedLatch = new CountDownLatch(1);
        CountDownLatch releaseDecodeLatch = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try (MockWebServer server = new MockWebServer()) {
            byte[] kind404 = batchedResponse(
                    extensionArray(TrackCredits.EXT_SONGDNA_CREDITS, extensionData(404, TRACK_A, "", new byte[0]))
            );
            server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(kind404)));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_B, "Track B Producer", ARTIST_2))));
            server.start();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    () -> 20_000L,
                    server.url("/").toString()
            );
            AtomicInteger decodeCount = new AtomicInteger(0);
            client.setProtobufDecoderForTest((bytes, uri) -> {
                TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(bytes, uri);
                if (decodeCount.incrementAndGet() == 1) {
                    decodedLatch.countDown();
                    try {
                        assertTrue("Release latch timed out", releaseDecodeLatch.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                return result;
            });

            TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken tokenA = session.beginRequest(TRACK_A);
            List<TrackCredits.LookupResult> delivered = Collections.synchronizedList(new ArrayList<>());

            Future<TrackCredits.LookupResult> future = executor.submit(() -> {
                TrackCredits.LookupResult res = client.fetch(
                        TRACK_A, false, cancel -> session.attachCancellation(tokenA, cancel));
                if (session.markResultDelivered(tokenA)) {
                    delivered.add(res);
                }
                return res;
            });

            assertTrue("Protobuf decoder was not reached in time", decodedLatch.await(5, TimeUnit.SECONDS));
            TrackCredits.CreditsSession.PlaybackNotification toB = session.onPlaybackTrackUpdated(TRACK_B);
            assertNotNull(toB);
            releaseDecodeLatch.countDown();

            TrackCredits.LookupResult cancelled = future.get(5, TimeUnit.SECONDS);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, cancelled.status);
            assertEquals("cancelled", cancelled.reasonCode);
            assertTrue(delivered.isEmpty());
            assertEquals(0, cache.size());
            assertEquals(1, server.getRequestCount()); // JSON fallback was NOT initiated

            TrackCredits.CreditsSession.LoadCurrentDecision decision =
                    session.revalidateLoadCurrentSong(toB.playbackRevision, TRACK_B, TRACK_B);
            assertTrue(decision.allowed);
            TrackCredits.RequestToken tokenB = session.beginRequest(TRACK_B);
            TrackCredits.LookupResult resultB = client.fetch(
                    TRACK_B, false, cancel -> session.attachCancellation(tokenB, cancel));
            assertTrue(session.markResultDelivered(tokenB));
            assertEquals(TrackCredits.Status.LOADED, resultB.status);
            assertEquals(1, cache.size());
            assertNotNull(cache.get(TRACK_B, 21_000L));
            assertEquals(2, server.getRequestCount());
        } finally {
            releaseDecodeLatch.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void cancellationAfterJsonDecodePreventsCacheInsertionAndDeliveryAndAllowsFreshLookup() throws Exception {
        CountDownLatch jsonDecodedLatch = new CountDownLatch(1);
        CountDownLatch releaseJsonDecodeLatch = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(404));
            server.enqueue(new MockResponse().setResponseCode(200).setBody(
                    "{\"trackUri\":\"" + TRACK_A + "\",\"roleCredits\":[{\"roleTitle\":\"Written by\",\"artists\":[{\"name\":\"JSON Writer\"}]}]}"));
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody(new Buffer().write(sampleLoadedProto(TRACK_A, "Fresh Proto Producer", ARTIST_1))));
            server.start();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials("tok_a", "tok_c"),
                    cache,
                    () -> 30_000L,
                    server.url("/").toString()
            );
            AtomicInteger jsonDecodeCount = new AtomicInteger(0);
            client.setJsonDecoderForTest((json, uri) -> {
                TrackCredits.LookupResult result = TrackCredits.decodeTrackCreditsViewJson(json, uri);
                if (jsonDecodeCount.incrementAndGet() == 1) {
                    jsonDecodedLatch.countDown();
                    try {
                        assertTrue("Release JSON latch timed out", releaseJsonDecodeLatch.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                return result;
            });

            TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken token = session.beginRequest(TRACK_A);
            List<TrackCredits.LookupResult> delivered = Collections.synchronizedList(new ArrayList<>());

            Future<TrackCredits.LookupResult> future = executor.submit(() -> {
                TrackCredits.LookupResult res = client.fetch(
                        TRACK_A, false, cancel -> session.attachCancellation(token, cancel));
                if (session.markResultDelivered(token)) {
                    delivered.add(res);
                }
                return res;
            });

            assertTrue("JSON decoder was not reached in time", jsonDecodedLatch.await(5, TimeUnit.SECONDS));
            session.close();
            releaseJsonDecodeLatch.countDown();

            TrackCredits.LookupResult cancelled = future.get(5, TimeUnit.SECONDS);
            assertEquals(TrackCredits.Status.TRANSIENT_FAILURE, cancelled.status);
            assertEquals("cancelled", cancelled.reasonCode);
            assertTrue(delivered.isEmpty());
            assertFalse(session.markResultDelivered(token));
            assertEquals(0, cache.size());
            assertEquals(2, server.getRequestCount());

            TrackCredits.CreditsSession freshSession = new TrackCredits.CreditsSession(TRACK_A, TRACK_A, true);
            TrackCredits.RequestToken freshToken = freshSession.beginRequest(TRACK_A);
            TrackCredits.LookupResult freshResult = client.fetch(
                    TRACK_A, false, cancel -> freshSession.attachCancellation(freshToken, cancel));
            assertTrue(freshSession.markResultDelivered(freshToken));
            assertEquals(TrackCredits.Status.LOADED, freshResult.status);
            assertEquals("Fresh Proto Producer", freshResult.data.roleGroups.get(0).contributors.get(0).name);
            assertEquals(1, cache.size());
            assertEquals(3, server.getRequestCount());
        } finally {
            releaseJsonDecodeLatch.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void liveKind96TypeUrlDecodesCleanlyAndDefaultRequestOmitsDeadKind131() {
        byte[] extPayload = protoBytes(1, protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "Live Kind96 Artist"),
                protoString(3, "Producer"),
                protoVarint(4, 1),
                protoVarint(5, 1)
        ));
        byte[] response = batchedResponse(
                extensionArray(TrackCredits.EXT_TRACK_EXTENDED_CREDITS,
                        extensionData(200, TRACK_A,
                                "type.googleapis.com/spotify.extendedcredits.ExtendedCredits",
                                extPayload))
        );
        TrackCredits.LookupResult result = TrackCredits.decodeExtendedMetadataResponse(response, TRACK_A);
        assertEquals(TrackCredits.Status.LOADED, result.status);
        assertEquals(TrackCredits.PROVIDER_TRACK_EXTENDED_CREDITS, result.data.providerKind);
        assertEquals("Live Kind96 Artist", result.data.roleGroups.get(0).contributors.get(0).name);
        assertTrue(result.data.roleGroups.get(0).contributors.get(0).linkable);

        // Default request includes 232, 186, 96 and omits dead 131 (which returned 404 on Spotify 9.2.0.2053)
        assertEquals(3, TrackCredits.DEFAULT_EXTENSION_KINDS.length);
        for (int kind : TrackCredits.DEFAULT_EXTENSION_KINDS) {
            assertFalse(kind == TrackCredits.EXT_CREDITS_TRAIT);
        }
    }

    // ---- Protobuf test builders ----

    private static byte[] sampleLoadedProto(String trackUri, String contributorName, String artistUri) {
        byte[] contributor = protoMessage(
                protoString(1, artistUri),
                protoString(2, contributorName),
                protoBytes(3, protoMessage(protoString(1, "Produced by")))
        );
        return batchedResponse(
                extensionArray(TrackCredits.EXT_SONGDNA_CREDITS,
                        extensionData(200, trackUri, "type.googleapis.com/com.spotify.songdna.credits.v1.Credits",
                                protoBytes(1, contributor)))
        );
    }

    private static byte[] batchedResponse(byte[]... extensionArrays) {
        List<byte[]> fields = new ArrayList<>();
        for (byte[] arr : extensionArrays) {
            fields.add(protoBytes(2, arr));
        }
        return protoMessage(fields.toArray(new byte[0][]));
    }

    private static byte[] extensionArray(int kind, byte[]... entries) {
        return extensionArrayWithHeader(0, kind, entries);
    }

    private static byte[] extensionArrayWithHeader(int providerErrorStatus, int kind, byte[]... entries) {
        List<byte[]> fields = new ArrayList<>();
        // Real Spotify EntityExtensionDataArray wire schema:
        // field 1 = header { field 1 = provider_error_status }, field 2 = extension_kind, field 3 = repeated extension_data
        byte[] header = providerErrorStatus != 0 ? protoVarint(1, providerErrorStatus) : new byte[0];
        fields.add(protoBytes(1, header));
        fields.add(protoVarint(2, kind));
        for (byte[] entry : entries) {
            fields.add(protoBytes(3, entry));
        }
        return protoMessage(fields.toArray(new byte[0][]));
    }

    private static byte[] extensionData(int statusCode, String entityUri, String typeUrl, byte[] anyValue) {
        byte[] header = protoVarint(1, statusCode);
        byte[] any = protoMessage(
                typeUrl.isEmpty() ? new byte[0] : protoString(1, typeUrl),
                anyValue == null ? new byte[0] : protoBytes(2, anyValue)
        );
        return protoMessage(
                protoBytes(1, header),
                entityUri.isEmpty() ? new byte[0] : protoString(2, entityUri),
                protoBytes(3, any)
        );
    }

    private static byte[] extensionDataOmittedValue(int statusCode, String entityUri, String typeUrl) {
        return extensionData(statusCode, entityUri, typeUrl, null);
    }

    private static byte[] extensionDataOmittedAny(int statusCode, String entityUri) {
        byte[] header = protoVarint(1, statusCode);
        return protoMessage(
                protoBytes(1, header),
                entityUri.isEmpty() ? new byte[0] : protoString(2, entityUri)
        );
    }

    private static byte[] protoMessage(byte[]... chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            if (chunk != null && chunk.length > 0) {
                out.write(chunk, 0, chunk.length);
            }
        }
        return out.toByteArray();
    }

    private static byte[] protoVarint(int fieldNumber, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) fieldNumber << 3));
        writeVarint(out, value);
        return out.toByteArray();
    }

    private static byte[] protoBytes(int fieldNumber, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) fieldNumber << 3) | 2L);
        writeVarint(out, data.length);
        out.write(data, 0, data.length);
        return out.toByteArray();
    }

    private static byte[] protoString(int fieldNumber, String value) {
        return protoBytes(fieldNumber, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }
}
