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
import static org.junit.Assert.assertThrows;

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

    @Test
    public void responseContractAcceptsMissingServiceRejectsNonSpotifyAndMalformedServiceAndClassifiesDurationEvidence() {
        String payload = "[" +
                // 1. Real hash-prefix response shape: no "service" key echoed, valid Spotify episode ID, positive videoDuration
                "{" +
                "  \"videoID\": \"" + EPISODE_ID + "\"," +
                "  \"segments\": [" +
                "    {\"segment\": [10.0, 30.0], \"UUID\": \"missing-service-pos-dur\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 3}," +
                "    {\"segment\": [50.0, 70.0], \"UUID\": \"missing-dur\", \"category\": \"sponsor\", \"votes\": 2}," +
                "    {\"segment\": [80.0, 95.0], \"UUID\": \"zero-dur\", \"category\": \"selfpromo\", \"videoDuration\": 0, \"votes\": 1}," +
                "    {\"segment\": [100.0, 115.0], \"UUID\": \"neg-dur\", \"category\": \"sponsor\", \"videoDuration\": -25.0, \"votes\": 1}," +
                "    {\"segment\": [120.0, 135.0], \"UUID\": \"string-dur\", \"category\": \"sponsor\", \"videoDuration\": \"1800\", \"votes\": 1}," +
                "    {\"segment\": [140.0, 155.0], \"UUID\": \"obj-dur\", \"category\": \"sponsor\", \"videoDuration\": {\"sec\": 1800}, \"votes\": 1}," +
                "    {\"segment\": [160.0, 180.0], \"UUID\": \"drifted-dur\", \"category\": \"sponsor\", \"videoDuration\": 1820.0, \"votes\": 4}" +
                "  ]" +
                "}," +
                // 2. Malformed non-string service object -> must be rejected even if videoID matches!
                "{" +
                "  \"videoID\": \"" + EPISODE_ID + "\"," +
                "  \"service\": {\"name\": \"Spotify\"}," +
                "  \"segments\": [" +
                "    {\"segment\": [200.0, 220.0], \"UUID\": \"bad-service-obj\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "  ]" +
                "}," +
                // 3. Explicit non-Spotify service ("SoundCloud") -> rejected
                "{" +
                "  \"videoID\": \"" + EPISODE_ID + "\"," +
                "  \"service\": \"SoundCloud\"," +
                "  \"segments\": [" +
                "    {\"segment\": [230.0, 250.0], \"UUID\": \"soundcloud-row\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "  ]" +
                "}" +
                "]";

        List<PodcastSponsorSegments.Segment> parsed = PodcastSponsorSegments.parseSegments(payload, EPISODE_ID);
        assertEquals(4, parsed.size());
        assertTrue(parsed.get(0).hasPositiveDurationEvidence());
        assertEquals(1_800_000L, parsed.get(0).videoDurationMs);
        for (int i = 1; i <= 2; i++) {
            assertFalse("Missing or zero duration must have no positive duration evidence",
                    parsed.get(i).hasPositiveDurationEvidence());
            assertEquals(0L, parsed.get(i).videoDurationMs);
        }
        assertTrue(parsed.get(3).hasPositiveDurationEvidence());
        assertEquals(1_820_000L, parsed.get(3).videoDurationMs);

        Set<String> cats = PodcastSponsorSegments.DEFAULT_CATEGORIES;
        // Manual mode (requirePositiveDurationEvidence = false): keeps within-tolerance AND unverified-duration rows, drops out-of-tolerance (1820s vs 1800s)
        List<PodcastSponsorSegments.Segment> manualUsable = PodcastSponsorSegments.usableSegments(parsed, 1_800_000L, cats, false);
        assertEquals(3, manualUsable.size());
        assertTrue(manualUsable.stream().noneMatch(s -> s.uuid.contains("drifted-dur")));

        // Automatic mode (requirePositiveDurationEvidence = true): ONLY keeps positive within-tolerance duration evidence!
        List<PodcastSponsorSegments.Segment> autoUsable = PodcastSponsorSegments.usableSegments(parsed, 1_800_000L, cats, true);
        assertEquals(1, autoUsable.size());
        assertEquals("missing-service-pos-dur", autoUsable.get(0).uuid);

        // Unknown episode duration (0ms) blocks all automatic segments while allowing manual inspection
        assertTrue(PodcastSponsorSegments.usableSegments(parsed, 0L, cats, true).isEmpty());
        assertFalse(PodcastSponsorSegments.usableSegments(parsed, 0L, cats, false).isEmpty());

        // Merging a duration-verified segment with an adjacent unverified segment must not leak positive duration evidence
        List<PodcastSponsorSegments.Segment> adjacentMixed = Arrays.asList(
                new PodcastSponsorSegments.Segment("v1", "sponsor", 10_000L, 30_000L, 1_800_000L),
                new PodcastSponsorSegments.Segment("u2", "sponsor", 30_500L, 45_000L, 0L)
        );
        List<PodcastSponsorSegments.Segment> mergedManual = PodcastSponsorSegments.usableSegments(adjacentMixed, 1_800_000L, cats, false);
        assertEquals(1, mergedManual.size());
        assertEquals(45_000L, mergedManual.get(0).endMs);
        assertFalse(mergedManual.get(0).hasPositiveDurationEvidence());
        List<PodcastSponsorSegments.Segment> autoOnlyVerified = PodcastSponsorSegments.usableSegments(adjacentMixed, 1_800_000L, cats, true);
        assertEquals(1, autoOnlyVerified.size());
        assertEquals(30_000L, autoOnlyVerified.get(0).endMs);
    }

    @Test
    public void skipConfirmationRequiresFreshObservationClearsOnTimeoutRejectionOrEpisodeChangeAndKeepsFailedUndoRetryable() {
        assertFalse("Production automatic skip gate must remain false until physical phone verification",
                PodcastSponsorSkip.HOST_SEEK_DEVICE_VERIFIED);

        final long[] now = {10_000L};
        final java.util.ArrayList<Long> seekCalls = new java.util.ArrayList<>();
        final boolean[] rejectNextSeek = {false};
        final java.util.ArrayList<String> events = new java.util.ArrayList<>();

        PodcastSponsorSegments.SkipCoordinator coordinator = new PodcastSponsorSegments.SkipCoordinator(
                targetMs -> {
                    if (rejectNextSeek[0]) return false;
                    seekCalls.add(targetMs);
                    return true;
                },
                () -> now[0],
                new PodcastSponsorSegments.ConfirmationListener() {
                    @Override
                    public void onSkipConfirmed(PodcastSponsorSegments.AppliedSkip applied, boolean manualFeedback) {
                        events.add("skip-confirmed:" + applied.targetPositionMs + ":manual=" + manualFeedback);
                    }

                    @Override
                    public void onSkipFailed(String reason, boolean manualFeedback) {
                        events.add("skip-failed:" + reason + ":manual=" + manualFeedback);
                    }

                    @Override
                    public void onUndoConfirmed(PodcastSponsorSegments.AppliedSkip undone) {
                        events.add("undo-confirmed:" + undone.fromPositionMs);
                    }

                    @Override
                    public void onUndoFailed(String reason) {
                        events.add("undo-failed:" + reason);
                    }
                }
        );

        PodcastSponsorSegments.Segment verifiedSeg = new PodcastSponsorSegments.Segment(
                "seg-verified", "sponsor", 10_000L, 40_000L, 1_800_000L
        );
        PodcastSponsorSegments.Segment unverifiedDurSeg = new PodcastSponsorSegments.Segment(
                "seg-no-dur", "sponsor", 60_000L, 90_000L, 0L
        );
        List<PodcastSponsorSegments.Segment> segments = Arrays.asList(verifiedSeg, unverifiedDurSeg);

        // 0. Disabled by default / gated off when hostSeekVerified == false: zero seeks
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 12_000L, 10_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                false, false, false
        );
        assertTrue(seekCalls.isEmpty());
        assertNull(coordinator.lastAppliedSkip());

        // 1. Rejected seek clears immediately without recording AppliedSkip or success
        rejectNextSeek[0] = true;
        boolean startedRejected = coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(verifiedSeg, 12_000L, 40_000L), 10_000L, true
        );
        assertFalse(startedRejected);
        assertNull(coordinator.lastAppliedSkip());
        assertTrue(events.contains("skip-failed:rejected:manual=true"));
        events.clear();
        rejectNextSeek[0] = false;

        // 2. Pending manual skip that times out (player ignores seek and stays at 12s..17s) clears without success!
        assertTrue(coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(verifiedSeg, 12_000L, 40_000L), 10_000L, true
        ));
        assertEquals(1, seekCalls.size());
        assertNull("Pending skip must NOT be recorded as applied before confirmation", coordinator.lastAppliedSkip());

        // Stale observation with same/older stateTimestamp (10_000L) even at 40_000ms must NOT confirm!
        now[0] = 10_500L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 40_000L, 10_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull("Non-fresh state timestamp must not confirm pending seek", coordinator.lastAppliedSkip());
        assertTrue(events.isEmpty());

        // Advance past timeout (4500ms later) with fresh timestamp still back at 16_500ms -> timeout failure, no success!
        now[0] = 15_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 16_500L, 15_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull(coordinator.lastAppliedSkip());
        assertTrue(events.contains("skip-failed:timeout:manual=true"));
        events.clear();
        seekCalls.clear();

        // 3. Pending skip cancelled by episode change before confirmation -> clears without success!
        now[0] = 20_000L;
        assertTrue(coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(verifiedSeg, 17_000L, 40_000L), 15_000L, true
        ));
        now[0] = 20_500L;
        coordinator.onPlaybackState(
                OTHER_ID, 1_800_000L, 40_000L, 20_500L, 1.0,
                true, false, false, false,
                Collections.emptyList(), PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull(coordinator.lastAppliedSkip());
        assertTrue(events.contains("skip-failed:episode-changed:manual=true"));
        events.clear();
        seekCalls.clear();

        // 4. Exercise gated automatic skip path end-to-end with fake player & clock (hostSeekVerified = true, autoSkipOptIn = true):
        // Playhead enters verifiedSeg at 11_000ms -> dispatches ONE seekTo(40_000), does NOT mark applied yet,
        // and does NOT re-seek on an intermediate pre-confirmation tick!
        now[0] = 30_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 11_000L, 30_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals(Collections.singletonList(40_000L), seekCalls);
        assertNull("Auto-skip must wait for fresh playback confirmation", coordinator.lastAppliedSkip());
        assertTrue(events.isEmpty());

        // Intermediate tick 300ms later while player is still at 11_300ms: NO second seek dispatched!
        now[0] = 30_300L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 11_300L, 30_300L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals("Strictly one seek per segment while pending", 1, seekCalls.size());
        assertNull(coordinator.lastAppliedSkip());

        // Fake player emits fresh state confirming playhead moved to 39_800ms (codec keyframe just before 40_000ms):
        // confirms skip AND does NOT trigger a second seek for the remaining 200ms of verifiedSeg!
        now[0] = 30_600L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 39_800L, 30_600L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals("Strictly one seek per segment even with codec keyframe landing at 39.8s", 1, seekCalls.size());
        assertNotNull(coordinator.lastAppliedSkip());
        assertEquals(11_000L, coordinator.lastAppliedSkip().fromPositionMs);
        assertEquals(40_000L, coordinator.lastAppliedSkip().targetPositionMs);
        assertTrue(events.contains("skip-confirmed:40000:manual=false"));
        events.clear();

        // 5. Automatic skip refuses unverifiedDurSeg (missing positive duration evidence) at 65_000ms!
        now[0] = 35_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 65_000L, 35_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals("Auto-skip must never fire without positive duration evidence", 1, seekCalls.size());

        // 6. Failed Undo stays retryable on the same episode!
        // First Undo attempt: transport rejects seek -> lastAppliedSkip preserved!
        rejectNextSeek[0] = true;
        assertFalse(coordinator.requestUndo(35_000L));
        assertNotNull("Rejected Undo must keep lastAppliedSkip retryable", coordinator.lastAppliedSkip());
        assertTrue(events.contains("undo-failed:rejected"));
        events.clear();
        rejectNextSeek[0] = false;

        // Second Undo attempt: seek dispatched to 11_000ms, but fake player ignores it and times out at 69_500ms -> STILL retryable!
        now[0] = 36_000L;
        assertTrue(coordinator.requestUndo(35_000L));
        assertEquals(2, seekCalls.size());
        assertEquals(11_000L, seekCalls.get(1).longValue());
        assertNotNull("Pending Undo must not consume lastAppliedSkip before confirmation", coordinator.lastAppliedSkip());

        now[0] = 40_500L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 69_500L, 40_500L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertTrue(events.contains("undo-failed:timeout"));
        assertNotNull("Timed-out Undo on same episode must remain retryable", coordinator.lastAppliedSkip());
        events.clear();

        // Third Undo attempt: fake player confirms jump back to 11_000ms -> Undo confirmed, lastAppliedSkip consumed,
        // and verifiedSeg stays suppressed against immediate reskipping until playhead exits >= 40_000ms!
        now[0] = 41_000L;
        assertTrue(coordinator.requestUndo(40_500L));
        assertEquals(3, seekCalls.size());

        now[0] = 41_400L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 11_100L, 41_400L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertTrue(events.contains("undo-confirmed:11000"));
        assertNull("Confirmed Undo consumes lastAppliedSkip", coordinator.lastAppliedSkip());
        assertEquals("Must not immediately re-skip after Undo confirmation", 3, seekCalls.size());

        // Playhead advances through 25_000ms and 39_000ms inside verifiedSeg -> zero auto-skips!
        now[0] = 55_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 25_000L, 55_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals(3, seekCalls.size());
        assertTrue(coordinator.suppressedKeys().contains(verifiedSeg.key()));

        // Playhead exits segment at 41_000ms -> suppression clears!
        now[0] = 72_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 41_000L, 72_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertFalse(coordinator.suppressedKeys().contains(verifiedSeg.key()));

        // Episode change resets suppression and any undo state!
        now[0] = 75_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 12_000L, 75_000L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertEquals(4, seekCalls.size());
        now[0] = 75_400L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 40_100L, 75_400L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertNotNull(coordinator.lastAppliedSkip());
        assertTrue(coordinator.requestUndo(75_400L));
        now[0] = 75_800L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 12_050L, 75_800L, 1.0,
                true, false, false, false,
                segments, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertTrue(coordinator.suppressedKeys().contains(verifiedSeg.key()));

        // Switch to OTHER_ID -> suppression resets immediately
        now[0] = 77_000L;
        coordinator.onPlaybackState(
                OTHER_ID, 1_800_000L, 5_000L, 77_000L, 1.0,
                true, false, false, false,
                Collections.emptyList(), PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, true, true
        );
        assertTrue(coordinator.suppressedKeys().isEmpty());
        assertNull(coordinator.lastAppliedSkip());
    }

    @Test
    public void serviceResponseValidationAcceptsOmittedAndSpotifyWhileRejectingNullEmptyMalformedNonSpotifyAndMismatchedIds() {
        String payload = "[" +
                // 1. Omitted service (official /api/skipSegments/{sha256HashPrefix} contract) -> accepted
                "{\"videoID\": \"" + EPISODE_ID + "\", \"hash\": \"deadbeef\", \"segments\": [" +
                "  {\"segment\": [10.0, 20.0], \"UUID\": \"ok-omitted\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 2}" +
                "]}," +
                // 2. Valid Spotify service (case-insensitive) -> accepted
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": \"Spotify\", \"segments\": [" +
                "  {\"segment\": [30.0, 40.0], \"UUID\": \"ok-spotify\", \"category\": \"selfpromo\", \"videoDuration\": 1800.0, \"votes\": 2}" +
                "]}," +
                // 3. Present null service -> MUST BE REJECTED
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": null, \"segments\": [" +
                "  {\"segment\": [50.0, 60.0], \"UUID\": \"bad-null-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                // 4. Present empty / whitespace service -> MUST BE REJECTED
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": \"\", \"segments\": [" +
                "  {\"segment\": [70.0, 80.0], \"UUID\": \"bad-empty-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": \"   \", \"segments\": [" +
                "  {\"segment\": [85.0, 95.0], \"UUID\": \"bad-blank-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                // 5. Present non-string malformed service (number, boolean, array, object) -> MUST BE REJECTED
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": 123, \"segments\": [" +
                "  {\"segment\": [100.0, 110.0], \"UUID\": \"bad-num-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": true, \"segments\": [" +
                "  {\"segment\": [115.0, 125.0], \"UUID\": \"bad-bool-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": [\"Spotify\"], \"segments\": [" +
                "  {\"segment\": [130.0, 140.0], \"UUID\": \"bad-arr-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": {\"id\": \"Spotify\"}, \"segments\": [" +
                "  {\"segment\": [145.0, 155.0], \"UUID\": \"bad-obj-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                // 6. Explicit non-Spotify service -> MUST BE REJECTED
                "{\"videoID\": \"" + EPISODE_ID + "\", \"service\": \"YouTube\", \"segments\": [" +
                "  {\"segment\": [160.0, 170.0], \"UUID\": \"bad-yt-service\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                // 7. Full episode ID mismatches / null / non-string videoID -> MUST BE REJECTED
                "{\"videoID\": \"" + OTHER_ID + "\", \"segments\": [" +
                "  {\"segment\": [175.0, 185.0], \"UUID\": \"bad-other-id\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}," +
                "{\"videoID\": null, \"segments\": [" +
                "  {\"segment\": [190.0, 200.0], \"UUID\": \"bad-null-id\", \"category\": \"sponsor\", \"videoDuration\": 1800.0, \"votes\": 5}" +
                "]}" +
                "]";

        List<PodcastSponsorSegments.Segment> parsed = PodcastSponsorSegments.parseSegments(payload, EPISODE_ID);
        assertEquals(2, parsed.size());
        assertEquals("ok-omitted", parsed.get(0).uuid);
        assertEquals("ok-spotify", parsed.get(1).uuid);
    }

    @Test
    public void ignoredSeekReachingTargetViaNormalPlaybackNeverFalseConfirmsSkipOrUndo() {
        final long[] now = {10_000L};
        final java.util.ArrayList<Long> seekCalls = new java.util.ArrayList<>();
        final java.util.ArrayList<String> events = new java.util.ArrayList<>();

        PodcastSponsorSegments.SkipCoordinator coordinator = new PodcastSponsorSegments.SkipCoordinator(
                targetMs -> {
                    // Transport accepts seek call, but fake player may ignore it!
                    seekCalls.add(targetMs);
                    return true;
                },
                () -> now[0],
                new PodcastSponsorSegments.ConfirmationListener() {
                    @Override
                    public void onSkipConfirmed(PodcastSponsorSegments.AppliedSkip applied, boolean manualFeedback) {
                        events.add("skip-confirmed:" + applied.targetPositionMs);
                    }

                    @Override
                    public void onSkipFailed(String reason, boolean manualFeedback) {
                        events.add("skip-failed:" + reason);
                    }

                    @Override
                    public void onUndoConfirmed(PodcastSponsorSegments.AppliedSkip undone) {
                        events.add("undo-confirmed:" + undone.fromPositionMs);
                    }

                    @Override
                    public void onUndoFailed(String reason) {
                        events.add("undo-failed:" + reason);
                    }
                }
        );

        PodcastSponsorSegments.Segment shortSeg = new PodcastSponsorSegments.Segment(
                "short-seg", "sponsor", 9_000L, 10_000L, 1_800_000L
        );
        List<PodcastSponsorSegments.Segment> shortList = Collections.singletonList(shortSeg);

        // Baseline observation at 9,000 ms (1.0x playing)
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 9_000L, 10_000L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );

        // 1. Request manual move from 9,000 ms -> 10,000 ms; transport accepts but ignores it.
        assertTrue(coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(shortSeg, 9_000L, 10_000L), 10_000L, true
        ));
        assertEquals(1, seekCalls.size());

        // One second later (now = 11,000 ms), normal unseeked playback reaches 10,000 ms!
        // This MUST NOT count as a confirmed seek.
        now[0] = 11_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 10_000L, 11_000L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull("Normal 1.0x playback reaching 10,000 ms 1s after a 9,000->10,000 seek must NOT confirm",
                coordinator.lastAppliedSkip());
        assertTrue("No skip-confirmed event may fire for ignored seek", events.isEmpty());
        assertTrue(coordinator.hasPendingSkip());

        // Normal playback continues to 12,000 ms (+2s) and 14,000 ms (+4s timeout) -> times out without confirming!
        now[0] = 12_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 11_000L, 12_000L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull(coordinator.lastAppliedSkip());

        now[0] = 14_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 13_000L, 14_000L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNull(coordinator.lastAppliedSkip());
        assertFalse(coordinator.hasPendingSkip());
        assertTrue(events.contains("skip-failed:timeout"));
        events.clear();
        seekCalls.clear();

        // 2. Contrast: when Spotify ACTUALLY jumps 9,000 ms -> 10,000 ms promptly (e.g. 10,150 ms only 150 ms later), it DOES confirm!
        now[0] = 20_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 9_000L, 20_000L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertTrue(coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(shortSeg, 9_000L, 10_000L), 20_000L, true
        ));
        now[0] = 20_150L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 10_150L, 20_150L, 1.0,
                true, false, false, false,
                shortList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNotNull("Prompt genuine jump to 10,150 ms after 150 ms must confirm", coordinator.lastAppliedSkip());
        assertTrue(events.contains("skip-confirmed:10000"));
        events.clear();

        // 3. Ignored Undo seek must ALSO not false-confirm via natural playback drift!
        // Suppose user previously skipped from 15,000 -> 40,000 (confirmed), then manually scrubbed to 14,000 ms and tapped Undo (-> 15,000 ms).
        PodcastSponsorSegments.Segment longSeg = new PodcastSponsorSegments.Segment(
                "long-seg", "sponsor", 15_000L, 40_000L, 1_800_000L
        );
        List<PodcastSponsorSegments.Segment> longList = Collections.singletonList(longSeg);
        now[0] = 30_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 15_000L, 30_000L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertTrue(coordinator.requestManualSkip(
                EPISODE_ID, new PodcastSponsorSegments.SkipDecision(longSeg, 15_000L, 40_000L), 30_000L, true
        ));
        now[0] = 30_300L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 40_100L, 30_300L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNotNull(coordinator.lastAppliedSkip());
        events.clear();

        // User manually scrubbed to 14,000 ms and tapped Undo (target = 15,000 ms); transport ignores Undo and normal playback reaches 15,000 ms 1s later!
        now[0] = 35_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 14_000L, 35_000L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertTrue(coordinator.requestUndo(35_000L));
        now[0] = 36_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 15_000L, 36_000L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertNotNull("Ignored Undo reaching 15,000 ms via 1s natural drift must NOT consume lastAppliedSkip",
                coordinator.lastAppliedSkip());
        assertTrue(events.isEmpty());

        // Timeout at +4s keeps Undo retryable, then real jump from 18,000 ms back to 15,000 ms confirms!
        now[0] = 39_000L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 18_000L, 39_000L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertTrue(events.contains("undo-failed:timeout"));
        assertNotNull(coordinator.lastAppliedSkip());
        events.clear();

        assertTrue(coordinator.requestUndo(39_000L));
        now[0] = 39_300L;
        coordinator.onPlaybackState(
                EPISODE_ID, 1_800_000L, 15_050L, 39_300L, 1.0,
                true, false, false, false,
                longList, PodcastSponsorSegments.DEFAULT_CATEGORIES,
                true, false, false
        );
        assertTrue(events.contains("undo-confirmed:15000"));
        assertNull(coordinator.lastAppliedSkip());
    }
    @Test
    public void highlightSubmissionRoundTripsWithoutJoiningSkipRanges() {
        var payload = PodcastSponsorSegments.submission(
                EPISODE_ID, "test-contributor", "poi_highlight", 4500, 4500, 60000, true);
        assertEquals("Spotify", payload.get("service").getAsString());
        assertEquals(60.0, payload.get("videoDuration").getAsDouble(), 0.0);
        assertEquals(6, payload.size());
        var segments = payload.getAsJsonArray("segments");
        segments.get(0).getAsJsonObject().addProperty("videoDuration", 60);
        var row = new com.google.gson.JsonObject();
        row.addProperty("videoID", EPISODE_ID);
        row.add("segments", segments);
        var rows = new com.google.gson.JsonArray();
        rows.add(row);
        var parsed = PodcastSponsorSegments.parseSegments(rows.toString(), EPISODE_ID);
        assertEquals(1, parsed.size());
        assertTrue(parsed.get(0).isHighlight());
        assertEquals(4500L, parsed.get(0).endMs);
        assertEquals(1, PodcastSponsorSegments.usableSegments(parsed, 60000, Set.of("sponsor")).size());
        assertTrue(PodcastSponsorSegments.usableSegments(parsed, 60000, Set.of("poi_highlight"), true).isEmpty());
        assertFalse(PodcastSponsorSegments.nextSkip(4500, parsed, Set.of()).isPresent());
        var mixed = new java.util.ArrayList<>(parsed);
        mixed.add(new PodcastSponsorSegments.Segment("range", "sponsor", 4000, 6000, 60000));
        assertEquals(2, PodcastSponsorSegments.usableSegments(mixed, 60000, Set.of("sponsor")).size());
        assertEquals("range", PodcastSponsorSegments.nextSkip(4100, mixed, Set.of()).get().segment.uuid);
        var cache = new PodcastSponsorSegments.SegmentCache();
        cache.putNotFound(EPISODE_ID, 100);
        assertFalse(cache.canFetch(EPISODE_ID, 101));
        cache.invalidate(EPISODE_ID);
        assertTrue(cache.canFetch(EPISODE_ID, 101));
    }

    @Test
    public void submissionRejectsInvalidBoundsAndCategoryActionMismatch() {
        assertThrows(IllegalArgumentException.class, () -> PodcastSponsorSegments.submission(
                EPISODE_ID, "test-contributor", "sponsor", 5000, 5000, 60000, false));
        assertThrows(IllegalArgumentException.class, () -> PodcastSponsorSegments.submission(
                EPISODE_ID, "test-contributor", "poi_highlight", 5000, 5001, 60000, true));
        assertThrows(IllegalArgumentException.class, () -> PodcastSponsorSegments.submission(
                EPISODE_ID, "test-contributor", "sponsor", 5000, 60001, 60000, false));
        assertThrows(IllegalArgumentException.class, () -> PodcastSponsorSegments.submission(
                EPISODE_ID, "test-contributor", "intro", 0, 0, 60000, true));
    }
}

