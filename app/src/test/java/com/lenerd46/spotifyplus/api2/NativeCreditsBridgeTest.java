package com.lenerd46.spotifyplus.api2;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.lenerd46.spotifyplus.features.TrackCredits;
import com.lenerd46.spotifyplus.features.TrackCreditsClient;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Offline unit tests for {@link NativeCreditsBridge} and {@link NativeApiDispatch}.
 */
public class NativeCreditsBridgeTest {
    private static final String TRACK_A = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
    private static final String ARTIST_1 = "spotify:artist:0gxyHStUsqpMadRV0Di1Qt";
    private static final String ACCESS_SECRET = "bridge-test-access-token-secret";
    private static final String CLIENT_SECRET = "bridge-test-client-token-secret";

    @Before
    public void setUp() {
        NativeCreditsBridge.resetStateForTest();
    }

    @After
    public void tearDown() {
        NativeCreditsBridge.resetStateForTest();
    }

    private static JsonArray jsonUris(String... uris) {
        JsonArray arr = new JsonArray();
        for (String uri : uris) {
            arr.add(uri);
        }
        return arr;
    }

    @Test
    public void capabilitiesBatchSerializationAndCredentialRedaction() throws Exception {
        JsonObject caps = NativeCreditsBridge.executeJson(null, "credits.capabilities", new JsonObject());
        assertEquals(1, caps.get("version").getAsInt());
        assertEquals("native-credits-v1", caps.get("transport").getAsString());
        assertEquals(TrackCredits.MAX_BATCH_TRACKS, caps.get("maxBatchSize").getAsInt());
        assertEquals(TrackCredits.DEFAULT_BATCH_TRACKS, caps.get("defaultBatchSize").getAsInt());

        byte[] contributor = protoMessage(
                protoString(1, ARTIST_1),
                protoString(2, "Producer Bridge"),
                protoBytes(3, protoMessage(protoString(1, "Produced by"))),
                protoVarint(5, 1)
        );
        byte[] responseBytes = protoBytes(2, protoMessage(
                protoBytes(1, new byte[0]),
                protoVarint(2, TrackCredits.EXT_SONGDNA_CREDITS),
                protoBytes(3, protoMessage(
                        protoBytes(1, protoVarint(1, 200)),
                        protoString(2, TRACK_A),
                        protoBytes(3, protoMessage(
                                protoString(1, "type.googleapis.com/spotify.songdna.credits.v1.Credits"),
                                protoBytes(2, protoBytes(1, contributor))
                        ))
                ))
        ));

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    assertEquals("Bearer " + ACCESS_SECRET, request.getHeader("Authorization"));
                    assertEquals(CLIENT_SECRET, request.getHeader("Client-Token"));
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(new Buffer().write(responseBytes));
                }
            });
            server.start();

            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    new TrackCredits.CreditsCache(32),
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            JsonObject batchArgs = new JsonObject();
            batchArgs.addProperty("scanId", "scan_caps_1");
            batchArgs.add("uris", jsonUris(TRACK_A));
            JsonObject reply = NativeCreditsBridge.executeJson(client, "credits.batch", batchArgs);

            String serialized = reply.toString();
            assertFalse(serialized.contains(ACCESS_SECRET));
            assertFalse(serialized.contains(CLIENT_SECRET));
            assertEquals(1, reply.get("networkFetched").getAsInt());
            assertFalse(reply.get("cancelled").getAsBoolean());

            JsonObject trackObj = reply.getAsJsonObject("resultsByUri").getAsJsonObject(TRACK_A);
            assertEquals("LOADED", trackObj.get("status").getAsString());
            JsonObject contribJson = trackObj.getAsJsonObject("data")
                    .getAsJsonArray("roleGroups")
                    .get(0).getAsJsonObject()
                    .getAsJsonArray("contributors")
                    .get(0).getAsJsonObject();
            assertEquals("Producer Bridge", contribJson.get("name").getAsString());
            assertEquals(ARTIST_1, contribJson.get("artistUri").getAsString());
            assertTrue(contribJson.get("linkable").getAsBoolean());
            assertTrue(contribJson.get("songwriter").getAsBoolean());
            assertEquals(0, NativeCreditsBridge.activeScanCount());
        }
    }

    @Test
    public void cancelAbortsActiveHttpCallAndCleansUpScanHandle() throws Exception {
        CountDownLatch requestReachedServer = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    requestReachedServer.countDown();
                    try {
                        releaseServer.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse().setResponseCode(503);
                }
            });
            server.start();

            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    new TrackCredits.CreditsCache(16),
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                JsonObject batchArgs = new JsonObject();
                batchArgs.addProperty("scanId", "active_cancel_1");
                batchArgs.add("uris", jsonUris(TRACK_A));
                Future<JsonObject> batchFuture = executor.submit(() ->
                        NativeCreditsBridge.executeJson(client, "credits.batch", batchArgs));
                assertTrue(requestReachedServer.await(5, TimeUnit.SECONDS));

                JsonObject cancelArgs = new JsonObject();
                cancelArgs.addProperty("scanId", "active_cancel_1");
                JsonObject cancelReply = NativeCreditsBridge.executeJson(client, "credits.cancel", cancelArgs);
                assertTrue(cancelReply.get("cancelled").getAsBoolean());

                JsonObject batchReply = batchFuture.get(5, TimeUnit.SECONDS);
                assertTrue(batchReply.get("cancelled").getAsBoolean());
                assertEquals("cancelled", batchReply.getAsJsonObject("resultsByUri")
                        .getAsJsonObject(TRACK_A).get("reasonCode").getAsString());
                assertEquals(0, NativeCreditsBridge.activeScanCount());

                JsonObject secondCancel = NativeCreditsBridge.executeJson(client, "credits.cancel", cancelArgs);
                assertFalse(secondCancel.get("cancelled").getAsBoolean());
            } finally {
                releaseServer.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test
    public void rejectsInvalidOperationAndInputsCleanly() {
        TrackCreditsClient client = new TrackCreditsClient(
                new OkHttpClient(),
                () -> null,
                new TrackCredits.CreditsCache(8)
        );
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.unknown", new JsonObject()));

        JsonObject badScanId = new JsonObject();
        badScanId.addProperty("scanId", "../bad");
        badScanId.add("uris", jsonUris(TRACK_A));
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.batch", badScanId));

        JsonObject emptyUris = new JsonObject();
        emptyUris.addProperty("scanId", "ok_id");
        emptyUris.add("uris", new JsonArray());
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.batch", emptyUris));

        JsonObject badCancelId = new JsonObject();
        badCancelId.addProperty("scanId", "bad/id");
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.cancel", badCancelId));
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(null, "credits.batch", badCancelId));

        JsonObject invalidTrackUri = new JsonObject();
        invalidTrackUri.addProperty("scanId", "bad_uri_1");
        invalidTrackUri.add("uris", jsonUris("spotify:album:4cOdK2wGLETKBW3PvgPWqT"));
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.batch", invalidTrackUri));

        JsonObject badForceRefresh = new JsonObject();
        badForceRefresh.addProperty("scanId", "bad_force_1");
        badForceRefresh.add("uris", jsonUris(TRACK_A));
        badForceRefresh.addProperty("forceRefresh", "yes");
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.batch", badForceRefresh));

        JsonArray tooManyUris = new JsonArray();
        for (int i = 0; i < TrackCredits.MAX_BATCH_TRACKS + 1; i++) {
            tooManyUris.add(String.format("spotify:track:%022d", i));
        }
        JsonObject oversized = new JsonObject();
        oversized.addProperty("scanId", "too_many_1");
        oversized.add("uris", tooManyUris);
        assertThrows(IllegalArgumentException.class,
                () -> NativeCreditsBridge.executeJson(client, "credits.batch", oversized));
    }

    @Test
    public void productionDispatchCancelsActiveHttpBatchWhileSingleThreadApiExecutorIsBlocked() throws Exception {
        // Reproduces SpotifyNativeBridge's exact production dispatch architecture:
        // a 1-worker apiExecutor wrapped in NativeApiDispatch.
        ExecutorService singleThreadApiExecutor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(64),
                r -> new Thread(r, "SpotifyPlus-API-Test")
        );
        NativeApiDispatch dispatch = new NativeApiDispatch(singleThreadApiExecutor);

        CountDownLatch apiExecutorOccupied = new CountDownLatch(1);
        CountDownLatch releaseApiExecutor = new CountDownLatch(1);
        CountDownLatch requestReachedServer = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    requestReachedServer.countDown();
                    try {
                        releaseServer.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse().setResponseCode(503);
                }
            });
            server.start();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    cache,
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            // Occupy the single-threaded apiExecutor completely with a non-credits operation.
            CompletableFuture<String> generalOp = new CompletableFuture<>();
            dispatch.execute("player.state", () -> {
                apiExecutorOccupied.countDown();
                try {
                    releaseApiExecutor.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                generalOp.complete(Thread.currentThread().getName());
            });
            assertTrue(apiExecutorOccupied.await(5, TimeUnit.SECONDS));

            // Dispatch credits.batch through NativeApiDispatch with request args (pre-queue registration).
            CompletableFuture<JsonObject> batchFuture = new CompletableFuture<>();
            JsonObject batchArgs = new JsonObject();
            batchArgs.addProperty("scanId", "prod_cancel_1");
            batchArgs.add("uris", jsonUris(TRACK_A));
            dispatch.execute("credits.batch", batchArgs, () -> {
                try {
                    batchFuture.complete(NativeCreditsBridge.executeJson(client, "credits.batch", batchArgs));
                } catch (Throwable t) {
                    batchFuture.completeExceptionally(t);
                }
            });
            assertTrue("HTTP call must reach server while apiExecutor is busy",
                    requestReachedServer.await(5, TimeUnit.SECONDS));

            // Dispatch credits.cancel through NativeApiDispatch while BOTH apiExecutor AND
            // creditsExecutor are busy — must run immediately on the dedicated cancel worker.
            CompletableFuture<JsonObject> cancelFuture = new CompletableFuture<>();
            AtomicReference<String> cancelThreadName = new AtomicReference<>();
            JsonObject cancelArgs = new JsonObject();
            cancelArgs.addProperty("scanId", "prod_cancel_1");
            dispatch.execute("credits.cancel", () -> {
                cancelThreadName.set(Thread.currentThread().getName());
                try {
                    cancelFuture.complete(NativeCreditsBridge.executeJson(client, "credits.cancel", cancelArgs));
                } catch (Throwable t) {
                    cancelFuture.completeExceptionally(t);
                }
            });

            JsonObject cancelReply = cancelFuture.get(5, TimeUnit.SECONDS);
            assertTrue(cancelReply.get("cancelled").getAsBoolean());
            assertTrue("Cancel must execute on dedicated cancel worker",
                    cancelThreadName.get() != null && cancelThreadName.get().startsWith("SpotifyPlus-CreditsCancel"));

            JsonObject batchReply = batchFuture.get(5, TimeUnit.SECONDS);
            assertTrue(batchReply.get("cancelled").getAsBoolean());
            assertEquals("cancelled", batchReply.getAsJsonObject("resultsByUri")
                    .getAsJsonObject(TRACK_A).get("reasonCode").getAsString());
            assertNull(cache.get(TRACK_A, System.currentTimeMillis()));
            assertEquals(0, NativeCreditsBridge.activeScanCount());

            // Non-credits operations still execute strictly on SpotifyPlus-API-Test.
            assertFalse(generalOp.isDone());
            releaseApiExecutor.countDown();
            assertEquals("SpotifyPlus-API-Test", generalOp.get(5, TimeUnit.SECONDS));
            // Release blocked MockWebServer dispatcher before try-with-resources closes server.
            releaseServer.countDown();
        } finally {
            releaseApiExecutor.countDown();
            releaseServer.countDown();
            dispatch.shutdownNow();
            singleThreadApiExecutor.shutdownNow();
        }
    }

    @Test
    public void earlyCancelAbortsBeforeHttpAndStaleCancelCannotAffectSubsequentScan() throws Exception {
        AtomicLong fakeNow = new AtomicLong(100_000L);
        NativeCreditsBridge.setClockForTest(fakeNow::get);

        byte[] loadedBody = protoBytes(2, protoMessage(
                protoBytes(1, new byte[0]),
                protoVarint(2, TrackCredits.EXT_SONGDNA_CREDITS),
                protoBytes(3, protoMessage(
                        protoBytes(1, protoVarint(1, 200)),
                        protoString(2, TRACK_A),
                        protoBytes(3, protoMessage(
                                protoString(1, "type.googleapis.com/spotify.songdna.credits.v1.Credits"),
                                protoBytes(2, protoBytes(1, protoMessage(
                                        protoString(1, ARTIST_1),
                                        protoString(2, "Early Test Prod"),
                                        protoBytes(3, protoMessage(protoString(1, "Produced by")))
                                )))
                        ))
                ))
        ));

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(200).setBody(new Buffer().write(loadedBody));
                }
            });
            server.start();

            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    new TrackCredits.CreditsCache(16),
                    fakeNow::get,
                    server.url("/").toString()
            );

            // 1. Cancel arrives BEFORE credits.batch starts -> aborts before HTTP attachment.
            JsonObject earlyCancelArgs = new JsonObject();
            earlyCancelArgs.addProperty("scanId", "race_early_1");
            JsonObject earlyCancelReply = NativeCreditsBridge.executeJson(client, "credits.cancel", earlyCancelArgs);
            assertTrue(earlyCancelReply.get("cancelled").getAsBoolean());

            JsonObject earlyBatchArgs = new JsonObject();
            earlyBatchArgs.addProperty("scanId", "race_early_1");
            earlyBatchArgs.add("uris", jsonUris(TRACK_A));
            JsonObject earlyBatchReply = NativeCreditsBridge.executeJson(client, "credits.batch", earlyBatchArgs);
            assertTrue(earlyBatchReply.get("cancelled").getAsBoolean());
            assertEquals(0, server.getRequestCount());
            assertEquals(0, NativeCreditsBridge.earlyCancelCountForTest());
            assertEquals(0, NativeCreditsBridge.activeScanCount());

            // 2. Completed scan followed by stale cancel -> stale cancel returns false and does NOT
            //    poison a subsequent scan (even if reusing the same scanId).
            JsonObject normalArgs = new JsonObject();
            normalArgs.addProperty("scanId", "completed_scan_1");
            normalArgs.add("uris", jsonUris(TRACK_A));
            normalArgs.addProperty("forceRefresh", true);
            JsonObject okReply = NativeCreditsBridge.executeJson(client, "credits.batch", normalArgs);
            assertFalse(okReply.get("cancelled").getAsBoolean());
            assertEquals(1, server.getRequestCount());

            JsonObject staleCancelArgs = new JsonObject();
            staleCancelArgs.addProperty("scanId", "completed_scan_1");
            JsonObject staleCancelReply = NativeCreditsBridge.executeJson(client, "credits.cancel", staleCancelArgs);
            assertFalse("Stale cancel after completion must return false", staleCancelReply.get("cancelled").getAsBoolean());
            assertEquals(0, NativeCreditsBridge.earlyCancelCountForTest());

            // Subsequent scan succeeds without being cancelled by the stale cancel above.
            JsonObject subsequent = NativeCreditsBridge.executeJson(client, "credits.batch", normalArgs);
            assertFalse(subsequent.get("cancelled").getAsBoolean());
            assertEquals(2, server.getRequestCount());
            assertEquals("LOADED", subsequent.getAsJsonObject("resultsByUri")
                    .getAsJsonObject(TRACK_A).get("status").getAsString());
        }
    }

    @Test
    public void atomicActiveScanLimitEnforcedUnderConcurrencyAndHandlesCleanedUpOnException() throws Exception {
        int totalThreads = NativeCreditsBridge.MAX_ACTIVE_SCANS + 8;
        CountDownLatch allActiveEnteredServer = new CountDownLatch(NativeCreditsBridge.MAX_ACTIVE_SCANS);
        CountDownLatch releaseServer = new CountDownLatch(1);
        CyclicBarrier startGate = new CyclicBarrier(totalThreads);

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    allActiveEnteredServer.countDown();
                    try {
                        releaseServer.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse().setResponseCode(503);
                }
            });
            server.start();

            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    new TrackCredits.CreditsCache(64),
                    System::currentTimeMillis,
                    server.url("/").toString()
            );

            ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
            AtomicInteger limitErrors = new AtomicInteger(0);
            AtomicInteger completed = new AtomicInteger(0);
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < totalThreads; i++) {
                    final String scanId = "concurrent_scan_" + i;
                    futures.add(pool.submit(() -> {
                        try {
                            startGate.await(5, TimeUnit.SECONDS);
                            JsonObject args = new JsonObject();
                            args.addProperty("scanId", scanId);
                            args.add("uris", jsonUris(TRACK_A));
                            args.addProperty("forceRefresh", true);
                            NativeCreditsBridge.executeJson(client, "credits.batch", args);
                            completed.incrementAndGet();
                        } catch (IllegalStateException limit) {
                            if ("SP_CREDITS_LIMIT".equals(limit.getMessage())) {
                                limitErrors.incrementAndGet();
                            } else {
                                throw new AssertionError("Unexpected IllegalStateException", limit);
                            }
                        } catch (Exception e) {
                            throw new AssertionError("Unexpected exception", e);
                        }
                    }));
                }

                assertTrue(allActiveEnteredServer.await(5, TimeUnit.SECONDS));
                assertEquals(NativeCreditsBridge.MAX_ACTIVE_SCANS, NativeCreditsBridge.activeScanCount());
                releaseServer.countDown();

                for (Future<?> f : futures) {
                    f.get(10, TimeUnit.SECONDS);
                }
                assertEquals(NativeCreditsBridge.MAX_ACTIVE_SCANS, completed.get());
                assertEquals(8, limitErrors.get());
                assertEquals(0, NativeCreditsBridge.activeScanCount());

                // Runtime exception inside fetchBatch must still clean up ACTIVE_SCANS handle cleanly.
                TrackCreditsClient throwingClient = new TrackCreditsClient(
                        new OkHttpClient(),
                        () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                        new TrackCredits.CreditsCache(8),
                        () -> { throw new IllegalStateException("simulated clock failure"); },
                        server.url("/").toString()
                );
                JsonObject boomArgs = new JsonObject();
                boomArgs.addProperty("scanId", "boom_cleanup_1");
                boomArgs.add("uris", jsonUris(TRACK_A));
                assertThrows(IllegalStateException.class,
                        () -> NativeCreditsBridge.executeJson(throwingClient, "credits.batch", boomArgs));
                assertEquals(0, NativeCreditsBridge.activeScanCount());
            } finally {
                releaseServer.countDown();
                pool.shutdownNow();
            }
        }
    }

    @Test
    public void queuedScanCancelledAndDelayedBeyond15sNeverInitiatesHttpAndQueueExpiryRejectionCleanup() throws Exception {
        AtomicLong fakeNow = new AtomicLong(500_000L);
        NativeCreditsBridge.setClockForTest(fakeNow::get);

        ExecutorService defaultExec = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
        ExecutorService boundedCreditsExec = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2));
        ExecutorService boundedCancelExec = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
        NativeApiDispatch dispatch = new NativeApiDispatch(
                defaultExec, boundedCreditsExec, boundedCancelExec, true);

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(500);
                }
            });
            server.start();

            TrackCredits.CreditsCache cache = new TrackCredits.CreditsCache(16);
            TrackCreditsClient client = new TrackCreditsClient(
                    new OkHttpClient(),
                    () -> new TrackCreditsClient.Credentials(ACCESS_SECRET, CLIENT_SECRET),
                    cache,
                    fakeNow::get,
                    server.url("/").toString()
            );

            // 1. Occupy credits worker so subsequent credits.batch requests sit queued.
            CountDownLatch workerOccupied1 = new CountDownLatch(1);
            CountDownLatch releaseWorker1 = new CountDownLatch(1);
            dispatch.execute("credits.capabilities", () -> {
                workerOccupied1.countDown();
                try {
                    releaseWorker1.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerOccupied1.await(5, TimeUnit.SECONDS));

            // Enqueue credits.batch: must register in ACTIVE_SCANS immediately BEFORE execution.
            JsonObject queuedArgs = new JsonObject();
            queuedArgs.addProperty("scanId", "queued_cancel_20s");
            queuedArgs.add("uris", jsonUris(TRACK_A));
            CompletableFuture<JsonObject> queuedFuture = new CompletableFuture<>();
            dispatch.execute("credits.batch", queuedArgs.toString(), () -> {
                try {
                    queuedFuture.complete(NativeCreditsBridge.executeJson(client, "credits.batch", queuedArgs));
                } catch (Throwable t) {
                    queuedFuture.completeExceptionally(t);
                }
            });
            assertEquals("Queued scan must be registered before execution",
                    1, NativeCreditsBridge.activeScanCount());

            // Duplicate scanId while queued must fail cleanly without leaking a second handle.
            CompletableFuture<JsonObject> dupFuture = new CompletableFuture<>();
            dispatch.execute("credits.batch", queuedArgs.toString(), () -> {
                try {
                    dupFuture.complete(NativeCreditsBridge.executeJson(client, "credits.batch", queuedArgs));
                } catch (Throwable t) {
                    dupFuture.completeExceptionally(t);
                }
            });
            assertEquals(1, NativeCreditsBridge.activeScanCount());

            // Cancel queued_cancel_20s while it is still queued, then advance clock +20s (> 15s, <= 25s).
            CompletableFuture<JsonObject> cancelFuture = new CompletableFuture<>();
            JsonObject cancelArgs = new JsonObject();
            cancelArgs.addProperty("scanId", "queued_cancel_20s");
            dispatch.execute("credits.cancel", cancelArgs.toString(), () -> {
                try {
                    cancelFuture.complete(NativeCreditsBridge.executeJson(client, "credits.cancel", cancelArgs));
                } catch (Throwable t) {
                    cancelFuture.completeExceptionally(t);
                }
            });
            assertTrue(cancelFuture.get(5, TimeUnit.SECONDS).get("cancelled").getAsBoolean());

            fakeNow.addAndGet(20_000L); // Beyond old 15s tombstone TTL, within 25s queue lifetime
            releaseWorker1.countDown();

            JsonObject cancelledResult = queuedFuture.get(5, TimeUnit.SECONDS);
            assertTrue(cancelledResult.get("cancelled").getAsBoolean());
            assertEquals("cancelled", cancelledResult.getAsJsonObject("resultsByUri")
                    .getAsJsonObject(TRACK_A).get("reasonCode").getAsString());
            assertEquals("Cancelled queued scan must initiate ZERO HTTP requests",
                    0, server.getRequestCount());
            assertNull(cache.get(TRACK_A, fakeNow.get()));

            // Duplicate queued request rejects with IllegalArgumentException("SP_CREDITS_INPUT").
            try {
                dupFuture.get(5, TimeUnit.SECONDS);
                throw new AssertionError("Expected duplicate queued scanId to fail");
            } catch (java.util.concurrent.ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IllegalArgumentException);
                assertEquals("SP_CREDITS_INPUT", expected.getCause().getMessage());
            }
            assertEquals(0, NativeCreditsBridge.activeScanCount());

            // 2. Queue overflow rejection + 25s queue expiration both release registered handles.
            CountDownLatch workerOccupied2 = new CountDownLatch(1);
            CountDownLatch releaseWorker2 = new CountDownLatch(1);
            dispatch.execute("credits.capabilities", () -> {
                workerOccupied2.countDown();
                try {
                    releaseWorker2.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerOccupied2.await(5, TimeUnit.SECONDS));

            JsonObject exp1 = new JsonObject();
            exp1.addProperty("scanId", "queued_exp_1");
            exp1.add("uris", jsonUris(TRACK_A));
            CompletableFuture<JsonObject> expFuture1 = new CompletableFuture<>();
            dispatch.execute("credits.batch", exp1.toString(), () -> {
                try {
                    expFuture1.complete(NativeCreditsBridge.executeJson(client, "credits.batch", exp1));
                } catch (Throwable t) {
                    expFuture1.completeExceptionally(t);
                }
            });

            JsonObject exp2 = new JsonObject();
            exp2.addProperty("scanId", "queued_exp_2");
            exp2.add("uris", jsonUris(TRACK_A));
            CompletableFuture<JsonObject> expFuture2 = new CompletableFuture<>();
            dispatch.execute("credits.batch", exp2.toString(), () -> {
                try {
                    expFuture2.complete(NativeCreditsBridge.executeJson(client, "credits.batch", exp2));
                } catch (Throwable t) {
                    expFuture2.completeExceptionally(t);
                }
            });
            assertEquals(2, NativeCreditsBridge.activeScanCount());

            // 3rd queued item overflows the 2-slot queue -> RejectedExecutionException & immediate disposal.
            JsonObject overflow = new JsonObject();
            overflow.addProperty("scanId", "queued_overflow_3");
            overflow.add("uris", jsonUris(TRACK_A));
            assertThrows(java.util.concurrent.RejectedExecutionException.class,
                    () -> dispatch.execute("credits.batch", overflow.toString(), () -> {}));
            assertEquals("Rejected queue submission must dispose handle immediately",
                    2, NativeCreditsBridge.activeScanCount());

            // Advance clock +26s (> 25s MAX_QUEUE_WAIT_MS) -> both queued scans expire without HTTP.
            fakeNow.addAndGet(26_000L);
            releaseWorker2.countDown();

            for (CompletableFuture<JsonObject> f : List.of(expFuture1, expFuture2)) {
                try {
                    f.get(5, TimeUnit.SECONDS);
                    throw new AssertionError("Expected expired queued scan to fail");
                } catch (java.util.concurrent.ExecutionException expected) {
                    assertTrue(expected.getCause() instanceof IllegalStateException);
                    assertTrue(expected.getCause().getMessage().contains("expired"));
                }
            }
            assertEquals(0, server.getRequestCount());
            assertNull(cache.get(TRACK_A, fakeNow.get()));
            assertEquals(0, NativeCreditsBridge.activeScanCount());
        } finally {
            dispatch.shutdownNow();
            defaultExec.shutdownNow();
        }
    }

    private static byte[] protoMessage(byte[]... chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            if (chunk != null && chunk.length > 0) out.write(chunk, 0, chunk.length);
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
