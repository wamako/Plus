package com.lenerd46.spotifyplus.api2;

import com.lenerd.spotifyplus.module.fingerprint.FingerprintMapping;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class Api2RuntimeDispatchTest {

    @Test
    public void themeDispatchIgnoresPositionTicksAndFiresOnUriOrArtworkChange() {
        Api2Runtime.PlayerStateDispatchGate gate = new Api2Runtime.PlayerStateDispatchGate();

        Api2Runtime.PlayerStateSnapshot track1Start = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:abc", "https://i.scdn.co/image/1|", false, true, false, false, 0L, 1000L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot track1Tick = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:abc", "https://i.scdn.co/image/1|", false, true, false, false, 5000L, 6000L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot track1Paused = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:abc", "https://i.scdn.co/image/1|", false, false, true, false, 5000L, 7000L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot track1NewArtwork = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:abc", "https://i.scdn.co/image/2|", false, true, false, false, 5500L, 7500L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot track2 = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:def", "https://i.scdn.co/image/2|", false, true, false, false, 0L, 8000L, 1.0, true
        );

        // Both legacy and API-2 gates independently receive the initial track.
        assertTrue(gate.shouldDispatchLegacyTheme(track1Start));
        assertTrue(gate.shouldDispatchApi2Theme(track1Start));

        // Position/timestamp/pause ticks do not re-trigger either theme hook.
        assertFalse(gate.shouldDispatchLegacyTheme(track1Tick));
        assertFalse(gate.shouldDispatchApi2Theme(track1Tick));
        assertFalse(gate.shouldDispatchLegacyTheme(track1Paused));
        assertFalse(gate.shouldDispatchApi2Theme(track1Paused));

        // Artwork change on the same URI triggers both.
        assertTrue(gate.shouldDispatchLegacyTheme(track1NewArtwork));
        assertTrue(gate.shouldDispatchApi2Theme(track1NewArtwork));

        // Track URI change triggers both.
        assertTrue(gate.shouldDispatchLegacyTheme(track2));
        assertTrue(gate.shouldDispatchApi2Theme(track2));
    }

    @Test
    public void podcastSponsorSkipIgnoresMusicAndDeduplicatesEpisodeState() {
        Api2Runtime.PlayerStateDispatchGate gate = new Api2Runtime.PlayerStateDispatchGate();

        Api2Runtime.PlayerStateSnapshot music1 = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:song1", "img1|", false, true, false, false, 1000L, 1000L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot music2 = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:song2", "img2|", false, true, false, false, 2000L, 2000L, 1.0, true
        );
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(music1, 1000L));
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(music2, 2000L));

        // Starting an active podcast dispatches immediately.
        Api2Runtime.PlayerStateSnapshot epPlay = new Api2Runtime.PlayerStateSnapshot(
                "spotify:episode:ep123", "epimg|", true, true, false, false, 10_000L, 10_000L, 1.0, true
        );
        assertTrue(gate.shouldDispatchPodcastSponsorSkip(epPlay, 10_000L));

        // Small tick < 250ms is suppressed; >= 250ms interpolated progress dispatches.
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(epPlay, 10_150L));
        assertTrue(gate.shouldDispatchPodcastSponsorSkip(epPlay, 10_400L));

        // Pausing dispatches once; repeated unchanged paused ticks are suppressed.
        Api2Runtime.PlayerStateSnapshot epPaused = new Api2Runtime.PlayerStateSnapshot(
                "spotify:episode:ep123", "epimg|", true, false, true, false, 10_400L, 10_400L, 1.0, true
        );
        assertTrue(gate.shouldDispatchPodcastSponsorSkip(epPaused, 10_500L));
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(epPaused, 12_000L));

        // Scrubbing while paused dispatches once.
        Api2Runtime.PlayerStateSnapshot epScrubbed = new Api2Runtime.PlayerStateSnapshot(
                "spotify:episode:ep123", "epimg|", true, false, true, false, 45_000L, 12_500L, 1.0, true
        );
        assertTrue(gate.shouldDispatchPodcastSponsorSkip(epScrubbed, 12_500L));
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(epScrubbed, 15_000L));

        // Transitioning back to a music track dispatches once to reset episode state, then skips music.
        assertTrue(gate.shouldDispatchPodcastSponsorSkip(music1, 16_000L));
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(music1, 16_500L));
        assertFalse(gate.shouldDispatchPodcastSponsorSkip(music2, 17_000L));
    }

    @Test
    public void computeRefreshDelayAdaptsToForegroundPlaybackAndEpisodeState() {
        Api2Runtime.PlayerStateSnapshot activePodcast = new Api2Runtime.PlayerStateSnapshot(
                "spotify:episode:ep123", "", true, true, false, false, 0L, 0L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot playingMusic = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:song1", "", false, true, false, false, 0L, 0L, 1.0, true
        );
        Api2Runtime.PlayerStateSnapshot pausedMusic = new Api2Runtime.PlayerStateSnapshot(
                "spotify:track:song1", "", false, false, true, false, 0L, 0L, 1.0, true
        );

        assertEquals(Api2Runtime.REFRESH_ACTIVE_PODCAST_FG_MS,
                Api2Runtime.computeRefreshDelayMs(true, activePodcast, false));
        assertEquals(Api2Runtime.REFRESH_ACTIVE_PODCAST_BG_MS,
                Api2Runtime.computeRefreshDelayMs(false, activePodcast, false));
        assertEquals(Api2Runtime.REFRESH_FG_PLAYING_MS,
                Api2Runtime.computeRefreshDelayMs(true, playingMusic, false));
        assertEquals(Api2Runtime.REFRESH_FG_TOKEN_SYNC_MS,
                Api2Runtime.computeRefreshDelayMs(true, pausedMusic, true));
        assertEquals(Api2Runtime.REFRESH_FG_IDLE_MS,
                Api2Runtime.computeRefreshDelayMs(true, pausedMusic, false));
        assertEquals(Api2Runtime.REFRESH_BG_PLAYING_MS,
                Api2Runtime.computeRefreshDelayMs(false, playingMusic, false));
        assertEquals(Api2Runtime.REFRESH_NO_POLL,
                Api2Runtime.computeRefreshDelayMs(false, pausedMusic, false));
        assertEquals(Api2Runtime.REFRESH_NO_POLL,
                Api2Runtime.computeRefreshDelayMs(false, null, true));
    }

    @Test
    public void memoizedSnapshotCachesByStateIdentityAndRefreshesOnNewState() {
        Api2Runtime.clearSnapshotCacheForTest();
        try {
            Object state1 = new Object();
            Object state2 = new Object();
            AtomicInteger calls = new AtomicInteger();

            Api2Runtime.PlayerStateSnapshot snap1a = Api2Runtime.memoizedSnapshot(state1, s -> {
                calls.incrementAndGet();
                return new Api2Runtime.PlayerStateSnapshot("spotify:track:1", "img1|", false, true, false, false, 100L, 1000L, 1.0, true);
            });
            Api2Runtime.PlayerStateSnapshot snap1b = Api2Runtime.memoizedSnapshot(state1, s -> {
                calls.incrementAndGet();
                return new Api2Runtime.PlayerStateSnapshot("spotify:track:1", "img1|", false, true, false, false, 100L, 1000L, 1.0, true);
            });
            assertSame(snap1a, snap1b);
            assertEquals(1, calls.get());

            Api2Runtime.PlayerStateSnapshot snap2 = Api2Runtime.memoizedSnapshot(state2, s -> {
                calls.incrementAndGet();
                return new Api2Runtime.PlayerStateSnapshot("spotify:track:2", "img2|", false, true, false, false, 0L, 2000L, 1.0, true);
            });
            assertNotSame(snap1a, snap2);
            assertEquals(2, calls.get());
            assertEquals("spotify:track:2", snap2.uri);
        } finally {
            Api2Runtime.clearSnapshotCacheForTest();
        }
    }

    @Test
    public void dexKitLifecycleClosesOnceOnlyAfterBothDeferredPhasesComplete() {
        // Order 1: Xposed finishes first, then API-2.
        AtomicInteger closes1 = new AtomicInteger();
        AtomicInteger callbacks1 = new AtomicInteger();
        Api2Runtime.DexKitLifecycle lc1 = new Api2Runtime.DexKitLifecycle();
        lc1.register(closes1::incrementAndGet, true, callbacks1::incrementAndGet);
        lc1.markXposedDeferredDone();
        assertFalse(lc1.isClosed());
        assertEquals(0, closes1.get());
        lc1.markApi2DeferredDone();
        assertTrue(lc1.isClosed());
        assertEquals(1, closes1.get());
        assertEquals(1, callbacks1.get());
        lc1.markApi2DeferredDone();
        assertEquals(1, closes1.get());

        // Order 2: API-2 finishes first, then Xposed.
        AtomicInteger closes2 = new AtomicInteger();
        AtomicInteger callbacks2 = new AtomicInteger();
        Api2Runtime.DexKitLifecycle lc2 = new Api2Runtime.DexKitLifecycle();
        lc2.register(closes2::incrementAndGet, true, callbacks2::incrementAndGet);
        lc2.markApi2DeferredDone();
        assertFalse(lc2.isClosed());
        lc2.markXposedDeferredDone();
        assertTrue(lc2.isClosed());
        assertEquals(1, closes2.get());
        assertEquals(1, callbacks2.get());

        // When API-2 is not required/enabled, closing happens immediately after Xposed deferred hooks complete.
        AtomicInteger closes3 = new AtomicInteger();
        Api2Runtime.DexKitLifecycle lc3 = new Api2Runtime.DexKitLifecycle();
        lc3.register(closes3::incrementAndGet, false, null);
        assertFalse(lc3.isClosed());
        lc3.markXposedDeferredDone();
        assertTrue(lc3.isClosed());
        assertEquals(1, closes3.get());
    }

    @Test
    public void runtimeLazyFingerprintsIncludePlayerQueueAndPreResolveBeforeBridgeClose() {
        List<FingerprintMapping<?>> mappings = Api2Runtime.collectFingerprintMappings(
                Api2Runtime.RUNTIME_LAZY_SYMBOL_CLASSES
        );
        Set<String> keys = new HashSet<>();
        for (FingerprintMapping<?> mapping : mappings) {
            keys.add(mapping.key());
        }
        assertTrue("Expected player.queue to be pre-resolved", keys.contains("player.queue"));
        assertTrue("Expected player.queue.<init> to be pre-resolved", keys.contains("player.queue.<init>"));
        assertTrue("Expected player.queue.add to be pre-resolved", keys.contains("player.queue.add"));
        assertTrue("Expected player.queue.set to be pre-resolved", keys.contains("player.queue.set"));
        assertTrue("Expected player.queue.stream to be pre-resolved", keys.contains("player.queue.stream"));
        assertTrue("Expected player.options to be pre-resolved", keys.contains("player.options"));
        assertTrue("Expected player.state to be pre-resolved", keys.contains("player.state"));

        // Verify pre-resolution runs while DexKitLifecycle is still open, tolerates individual errors,
        // and closes immediately after markApi2DeferredDone().
        AtomicInteger closedCount = new AtomicInteger();
        Api2Runtime.DexKitLifecycle lifecycle = new Api2Runtime.DexKitLifecycle();
        lifecycle.register(closedCount::incrementAndGet, true, null);
        lifecycle.markXposedDeferredDone();
        assertFalse(lifecycle.isClosed());

        AtomicInteger seenWhileOpen = new AtomicInteger();
        int attempted = Api2Runtime.preResolveFingerprintMappings(mappings, mapping -> {
            assertFalse("DexKitBridge must stay open during pre-resolution of " + mapping.key(), lifecycle.isClosed());
            if ("player.queue".equals(mapping.key())) {
                throw new RuntimeException("simulated transient error");
            }
            seenWhileOpen.incrementAndGet();
        });
        assertEquals(mappings.size(), attempted);
        assertEquals(mappings.size() - 1, seenWhileOpen.get());
        assertEquals(0, closedCount.get());

        lifecycle.markApi2DeferredDone();
        assertTrue(lifecycle.isClosed());
        assertEquals(1, closedCount.get());
    }
}
