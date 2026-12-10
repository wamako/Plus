package com.lenerd46.spotifyplus.features;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PodcastSponsorSegmentsTest {
    private static final String EPISODE_ID = "4rOoJ6Egrf8K2IrywzwOMk";
    private static final String OTHER_ID = "1a2b3c4d5e6f7g8h9i0j1k";

    @Test
    public void extractEpisodeIdAcceptsPodcastEpisodesAndRejectsNonEpisodes() {
        assertEquals(EPISODE_ID, PodcastSponsorSegments.extractEpisodeId("spotify:episode:" + EPISODE_ID));
        assertEquals(EPISODE_ID, PodcastSponsorSegments.extractEpisodeId("  spotify:episode:" + EPISODE_ID + "  "));
        assertEquals(EPISODE_ID, PodcastSponsorSegments.extractEpisodeId("https://open.spotify.com/episode/" + EPISODE_ID + "?si=abc123"));
        assertEquals(EPISODE_ID, PodcastSponsorSegments.extractEpisodeId("https://open.spotify.com/intl-de/episode/" + EPISODE_ID));

        assertNull(PodcastSponsorSegments.extractEpisodeId(null));
        assertNull(PodcastSponsorSegments.extractEpisodeId(""));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:track:" + EPISODE_ID));
        assertNull(PodcastSponsorSegments.extractEpisodeId("https://open.spotify.com/track/" + EPISODE_ID));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:show:" + EPISODE_ID));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:ad:0000000000000000000001"));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:video:" + EPISODE_ID));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:local:artist:album:title:180"));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:episode:tooShort123"));
        assertNull(PodcastSponsorSegments.extractEpisodeId("spotify:episode:" + EPISODE_ID + "Extra"));
        assertNull(PodcastSponsorSegments.extractEpisodeId("https://evil.example/episode/" + EPISODE_ID));
    }

    @Test
    public void hashPrefixAndLookupUrlUsePrivacyPreservingFourHexPrefixWithoutCredentials() throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest(EPISODE_ID.getBytes(StandardCharsets.UTF_8));
        String expectedFullHex = String.format("%02x%02x", bytes[0] & 0xff, bytes[1] & 0xff);

        String prefix = PodcastSponsorSegments.hashPrefix(EPISODE_ID);
        assertEquals(4, prefix.length());
        assertEquals(expectedFullHex, prefix);

        Set<String> categories = new LinkedHashSet<>(Arrays.asList("selfpromo", "sponsor", "unknown_cat"));
        String url = PodcastSponsorSegments.buildLookupUrl("https://sponsor.ajay.app/api/skipSegments/", EPISODE_ID, categories);
        assertTrue(url.startsWith("https://sponsor.ajay.app/api/skipSegments/" + expectedFullHex + "?"));
        assertTrue(url.contains("service=Spotify"));
        assertTrue(url.contains("categories="));
        assertFalse("Full episode ID must never be sent in prefix lookup URL", url.contains(EPISODE_ID));
        assertFalse(url.contains("unknown_cat"));
        assertFalse(url.toLowerCase().contains("bearer"));
        assertFalse(url.toLowerCase().contains("token"));
    }

    @Test
    public void parseSegmentsFiltersPrefixCollisionsWrongServiceNonSkipActionsDownvotesAndMalformedJson() {
        String payload = "[" +
                "{" +
                "  \"videoID\": \"" + OTHER_ID + "\"," +
                "  \"service\": \"Spotify\"," +
                "  \"segments\": [" +
                "    {\"segment\": [5.0, 25.0], \"UUID\": \"collision-uuid\", \"category\": \"sponsor\", \"actionType\": \"skip\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "  ]" +
                "}," +
                "{" +
                "  \"videoID\": \"" + EPISODE_ID + "\"," +
                "  \"service\": \"YouTube\"," +
                "  \"segments\": [" +
                "    {\"segment\": [10.0, 30.0], \"UUID\": \"yt-uuid\", \"category\": \"sponsor\", \"actionType\": \"skip\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "  ]" +
                "}," +
                "{" +
                "  \"videoID\": \"" + EPISODE_ID + "\"," +
                "  \"service\": \"Spotify\"," +
                "  \"segments\": [" +
                "    {\"segment\": [12.5, 42.25], \"UUID\": \"valid-sponsor\", \"category\": \"sponsor\", \"actionType\": \"skip\", \"videoDuration\": 1800.0, \"votes\": 4}," +
                "    {\"segment\": [60.0, 75.0], \"UUID\": \"poi-ignored\", \"category\": \"interaction\", \"actionType\": \"poi\", \"videoDuration\": 1800.0, \"votes\": 2}," +
                "    {\"segment\": [90.0, 110.0], \"UUID\": \"downvoted\", \"category\": \"sponsor\", \"actionType\": \"skip\", \"videoDuration\": 1800.0, \"votes\": -2}," +
                "    {\"segment\": [120.0, 150.0], \"UUID\": \"valid-default-action\", \"category\": \"selfpromo\", \"videoDuration\": 1800.0, \"votes\": 0}" +
                "  ]" +
                "}" +
                "]";

        List<PodcastSponsorSegments.Segment> parsed = PodcastSponsorSegments.parseSegments(payload, EPISODE_ID);
        assertEquals(2, parsed.size());
        assertEquals("valid-sponsor", parsed.get(0).uuid);
        assertEquals(12_500L, parsed.get(0).startMs);
        assertEquals(42_250L, parsed.get(0).endMs);
        assertEquals(1_800_000L, parsed.get(0).videoDurationMs);
        assertEquals("sponsor", parsed.get(0).category);

        assertEquals("valid-default-action", parsed.get(1).uuid);
        assertEquals(120_000L, parsed.get(1).startMs);
        assertEquals(150_000L, parsed.get(1).endMs);
        assertEquals("selfpromo", parsed.get(1).category);

        assertTrue(PodcastSponsorSegments.parseSegments(null, EPISODE_ID).isEmpty());
        assertTrue(PodcastSponsorSegments.parseSegments("", EPISODE_ID).isEmpty());
        assertTrue(PodcastSponsorSegments.parseSegments("{not-valid-json", EPISODE_ID).isEmpty());
        assertTrue(PodcastSponsorSegments.parseSegments("[]", EPISODE_ID).isEmpty());
    }

    @Test
    public void usableSegmentsEnforcesCategoriesDurationDriftToleranceMinLengthClampingAndMergeGap() {
        List<PodcastSponsorSegments.Segment> raw = Arrays.asList(
                // Valid segment #1: [10_000, 30_000] within ±3000ms duration tolerance (1_802_000 vs 1_800_000)
                new PodcastSponsorSegments.Segment("u1", "sponsor", 10_000L, 30_000L, 1_802_000L),
                // Nearby segment #2: starts at 30_900 (<= 30_000 + 1_000 merge gap), merges into [10_000, 45_000]
                new PodcastSponsorSegments.Segment("u2", "selfpromo", 30_900L, 45_000L, 1_800_000L),
                // Disallowed category ("intro" not in allowed set)
                new PodcastSponsorSegments.Segment("u3", "intro", 0L, 8_000L, 1_800_000L),
                // Dynamic-ad duration drift > 3000ms (1_835_000 vs 1_800_000) -> dropped!
                new PodcastSponsorSegments.Segment("u4", "sponsor", 100_000L, 130_000L, 1_835_000L),
                // Too short (< 1000ms) -> dropped!
                new PodcastSponsorSegments.Segment("u5", "sponsor", 200_000L, 200_850L, 1_800_000L),
                // Extends slightly past episode end within tolerance -> clamped to 1_800_000
                new PodcastSponsorSegments.Segment("u6", "sponsor", 1_790_000L, 1_801_500L, 1_801_500L)
        );

        Set<String> allowed = new LinkedHashSet<>(Arrays.asList("sponsor", "selfpromo"));
        List<PodcastSponsorSegments.Segment> usable = PodcastSponsorSegments.usableSegments(raw, 1_800_000L, allowed);

        assertEquals(2, usable.size());
        assertEquals(10_000L, usable.get(0).startMs);
        assertEquals(45_000L, usable.get(0).endMs);
        assertEquals(1_790_000L, usable.get(1).startMs);
        assertEquals(1_800_000L, usable.get(1).endMs);
    }

    @Test
    public void episodeTrackerSupportsManualSkipUndoSuppressionUntilExitSeekCooldownAndGatedAutoSkip() {
        List<PodcastSponsorSegments.Segment> usable = Collections.singletonList(
                new PodcastSponsorSegments.Segment("seg-1", "sponsor", 10_000L, 40_000L, 1_800_000L)
        );
        PodcastSponsorSegments.EpisodeTracker tracker = new PodcastSponsorSegments.EpisodeTracker();
        tracker.onPosition(EPISODE_ID, 15_000L, 1_000L);

        // Automatic skip MUST stay disabled whenever hostSeekVerified is false, even if user opted in.
        Optional<PodcastSponsorSegments.SkipDecision> gatedOff = tracker.evaluateAutoSkip(
                EPISODE_ID, 15_000L, usable,
                false, true, true, false, false, false, 1_000L
        );
        assertFalse("Auto-skip must remain off while Spotify 9.2 seek is unverified", gatedOff.isPresent());

        // Manual skip decision works when inside segment.
        Optional<PodcastSponsorSegments.SkipDecision> decisionOpt = PodcastSponsorSegments.nextSkip(
                15_000L, usable, tracker.suppressedKeys()
        );
        assertTrue(decisionOpt.isPresent());
        PodcastSponsorSegments.SkipDecision decision = decisionOpt.get();
        assertEquals(15_000L, decision.fromPositionMs);
        assertEquals(40_000L, decision.targetPositionMs);

        tracker.recordAppliedSkip(EPISODE_ID, decision, 1_000L);
        assertNotNull(tracker.lastAppliedSkip());

        // Player momentarily reports 40_100ms right after manual skip, then user presses Undo.
        tracker.onPosition(EPISODE_ID, 40_100L, 1_500L);
        Optional<PodcastSponsorSegments.AppliedSkip> undone = tracker.undoSkip(2_000L);
        assertTrue(undone.isPresent());
        assertEquals(15_000L, undone.get().fromPositionMs);
        assertNull("Undo consumes lastAppliedSkip", tracker.lastAppliedSkip());

        // Even if one stale position tick (40_150ms) arrives before seekTo(15_000) lands, suppression holds.
        tracker.onPosition(EPISODE_ID, 40_150L, 2_200L);
        assertTrue(tracker.suppressedKeys().contains(usable.get(0).key()));

        // Once seekTo(15_000) lands inside the segment, segment remains suppressed while playhead is inside [startMs - 1500, endMs).
        tracker.onPosition(EPISODE_ID, 15_000L, 2_500L);
        assertFalse(PodcastSponsorSegments.nextSkip(15_000L, usable, tracker.suppressedKeys()).isPresent());
        tracker.onPosition(EPISODE_ID, 28_000L, 5_000L);
        assertFalse(PodcastSponsorSegments.nextSkip(28_000L, usable, tracker.suppressedKeys()).isPresent());

        // Once playhead exits past endMs (40_500ms), suppression clears so future replays can skip again.
        tracker.onPosition(EPISODE_ID, 40_500L, 18_000L);
        assertFalse(tracker.suppressedKeys().contains(usable.get(0).key()));
        assertTrue(PodcastSponsorSegments.nextSkip(12_000L, usable, tracker.suppressedKeys()).isPresent());

        // When hostSeekVerified && autoSkipOptIn are both true, paused/buffering/ad states and seek cooldown still block auto-skip.
        assertFalse(tracker.evaluateAutoSkip(EPISODE_ID, 12_000L, usable, true, true, true, true, false, false, 20_000L).isPresent());
        assertFalse(tracker.evaluateAutoSkip(EPISODE_ID, 12_000L, usable, true, true, true, false, true, false, 20_000L).isPresent());
        assertFalse(tracker.evaluateAutoSkip(EPISODE_ID, 12_000L, usable, true, true, true, false, false, true, 20_000L).isPresent());

        Optional<PodcastSponsorSegments.SkipDecision> autoDecision = tracker.evaluateAutoSkip(
                EPISODE_ID, 12_000L, usable, true, true, true, false, false, false, 20_000L
        );
        assertTrue(autoDecision.isPresent());
        tracker.recordAppliedSkip(EPISODE_ID, autoDecision.get(), 20_000L);

        // Rapid seek cooldown blocks another auto-skip 500ms later.
        List<PodcastSponsorSegments.Segment> twoSegs = Arrays.asList(
                new PodcastSponsorSegments.Segment("seg-1", "sponsor", 10_000L, 40_000L, 1_800_000L),
                new PodcastSponsorSegments.Segment("seg-2", "selfpromo", 40_000L, 60_000L, 1_800_000L)
        );
        assertFalse(tracker.evaluateAutoSkip(EPISODE_ID, 40_100L, twoSegs, true, true, true, false, false, false, 20_500L).isPresent());
        assertTrue(tracker.evaluateAutoSkip(EPISODE_ID, 40_100L, twoSegs, true, true, true, false, false, false, 22_000L).isPresent());

        // Switching episodes clears undo state and suppression.
        tracker.undoSkip(23_000L);
        tracker.onPosition(OTHER_ID, 5_000L, 24_000L);
        assertTrue(tracker.suppressedKeys().isEmpty());
        assertNull(tracker.lastAppliedSkip());
    }

    @Test
    public void segmentCacheCachesHttp404AsEmptyAndEnforcesSixtySecondTransientFailureCooldown() {
        PodcastSponsorSegments.SegmentCache cache = new PodcastSponsorSegments.SegmentCache(4);
        assertTrue(cache.canFetch(EPISODE_ID, 1_000L));
        assertFalse(cache.getSegments(EPISODE_ID, 1_000L).isPresent());

        // Transient failure (e.g. HTTP 503) enforces 60_000 ms cooldown without retrying in a loop.
        cache.putTransientFailure(EPISODE_ID, 503, 1_000L);
        assertFalse(cache.canFetch(EPISODE_ID, 1_000L));
        assertFalse(cache.canFetch(EPISODE_ID, 60_999L));
        assertFalse(cache.getSegments(EPISODE_ID, 30_000L).isPresent());
        assertTrue("Retry permitted once 60s cooldown expires", cache.canFetch(EPISODE_ID, 61_000L));

        // HTTP 404 is cached as a definitive empty segment list (no repeat network fetch while fresh).
        cache.putNotFound(EPISODE_ID, 61_000L);
        assertFalse(cache.canFetch(EPISODE_ID, 62_000L));
        Optional<List<PodcastSponsorSegments.Segment>> emptyHit = cache.getSegments(EPISODE_ID, 62_000L);
        assertTrue(emptyHit.isPresent());
        assertTrue(emptyHit.get().isEmpty());

        // Bounded LRU eviction evicts oldest entry when capacity (4) is exceeded.
        cache.putNotFound("0000000000000000000001", 63_000L);
        cache.putNotFound("0000000000000000000002", 64_000L);
        cache.putNotFound("0000000000000000000003", 65_000L);
        cache.putNotFound("0000000000000000000004", 66_000L);
        assertTrue("Oldest entry evicted past maxEntries=4", cache.canFetch(EPISODE_ID, 67_000L));
    }

    @Test
    public void interpolatePositionScalesByPodcastSpeedAndTimestampGuardRejectsStaleStates() {
        // 1.5x podcast speed over 20s elapsed advances 30s from 10_000ms -> 40_000ms
        assertEquals(40_000L, PodcastSponsorSegments.interpolatePositionMs(
                10_000L, 100_000L, 120_000L, 1.5, 1_800_000L, true
        ));
        // Paused or buffering keeps base position
        assertEquals(10_000L, PodcastSponsorSegments.interpolatePositionMs(
                10_000L, 100_000L, 120_000L, 2.0, 1_800_000L, false
        ));
        // Clamps to episode duration
        assertEquals(60_000L, PodcastSponsorSegments.interpolatePositionMs(
                50_000L, 100_000L, 120_000L, 2.0, 60_000L, true
        ));

        // TimestampGuard rejects stale out-of-order states and empty timestamp=0 builders once live state exists
        PodcastSponsorSegments.TimestampGuard guard = new PodcastSponsorSegments.TimestampGuard();
        assertTrue(guard.accept(100_000L, true));
        assertFalse("Stale older timestamp must be ignored", guard.accept(99_500L, true));
        assertFalse("Empty timestamp=0 builder must not wipe active episode state", guard.accept(0L, false));
        assertTrue("Newer non-episode track state (e.g. switched to music) is accepted", guard.accept(105_000L, false));
    }
}

