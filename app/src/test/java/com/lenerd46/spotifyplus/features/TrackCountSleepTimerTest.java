package com.lenerd46.spotifyplus.features;

import org.junit.Test;

import static org.junit.Assert.*;

public class TrackCountSleepTimerTest {

    @Test
    public void presetsAndCustomRangeValidation_enforceOneToNinetyNine() {
        assertArrayEquals(new int[]{1, 2, 3, 5, 10}, TrackCountSleepTimer.PRESETS);
        assertEquals(1, TrackCountSleepTimer.parseTrackCount("1"));
        assertEquals(99, TrackCountSleepTimer.parseTrackCount(" 99 "));

        for (String invalid : new String[]{null, "", "   ", "0", "-3", "100", "2.5", "abc"}) {
            try {
                TrackCountSleepTimer.parseTrackCount(invalid);
                fail("Expected IllegalArgumentException for: " + invalid);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    @Test
    public void seedAtArm_doesNotBurnCountOnAlreadyPlayingTrackOrSameUriTicks() {
        TrackCountSleepTimer timer = new TrackCountSleepTimer();
        timer.arm(1, "spotify:track:songA");
        assertTrue(timer.isArmed());
        assertEquals(1, timer.remaining());

        // Pause, resume, seek, and repeated metadata/playerState ticks on songA are no-ops
        assertFalse(timer.onTrackUri("spotify:track:songA"));
        assertFalse(timer.onTrackUri("spotify:track:songA"));
        assertFalse(timer.onTrackUri("https://open.spotify.com/track/songA?si=abc"));
        assertEquals(1, timer.remaining());

        // Transition to songB decrements 1 -> 0, triggers pause once, and disarms
        assertTrue(timer.onTrackUri("spotify:track:songB"));
        assertFalse(timer.isArmed());
        assertEquals(0, timer.remaining());
    }

    @Test
    public void unseededArm_adoptsFirstValidTrackWithoutBurningCount() {
        TrackCountSleepTimer timer = new TrackCountSleepTimer();
        timer.arm(1, null);
        assertEquals(1, timer.remaining());

        // First countable URI observed seeds lastUri without decrementing
        assertFalse(timer.onTrackUri("spotify:track:songA"));
        assertEquals(1, timer.remaining());
        assertEquals("spotify:track:songA", timer.lastUri());

        // Next distinct track triggers pause
        assertTrue(timer.onTrackUri("spotify:track:songB"));
        assertEquals(0, timer.remaining());
    }

    @Test
    public void ignoresAdsDelimitersBlankAndNullUris_countsTracksAndEpisodes() {
        TrackCountSleepTimer timer = new TrackCountSleepTimer();
        timer.arm(2, "spotify:track:song1");

        assertFalse(timer.onTrackUri(null));
        assertFalse(timer.onTrackUri(""));
        assertFalse(timer.onTrackUri("   "));
        assertFalse(timer.onTrackUri("spotify:ad:123456"));
        assertFalse(timer.onTrackUri("spotify:delimiter"));
        assertFalse(timer.onTrackUri("spotify:meta:delimiter"));
        assertFalse(timer.onTrackUri("spotify:album:notATrack"));
        assertEquals(2, timer.remaining());

        // Valid transition 1: track -> episode
        assertFalse(timer.onTrackUri("spotify:episode:ep1"));
        assertEquals(1, timer.remaining());

        // Ad between episode and next track must not burn remaining count or erase lastUri
        assertFalse(timer.onTrackUri("spotify:ad:ad999"));
        assertEquals(1, timer.remaining());
        assertEquals("spotify:episode:ep1", timer.lastUri());

        // Valid transition 2: episode -> track reaches 0 and pauses
        assertTrue(timer.onTrackUri("spotify:track:song2"));
        assertEquals(0, timer.remaining());
        assertFalse(timer.isArmed());
    }

    @Test
    public void dualFeedDeduplicationAndSingleFirePause_neverDoubleDecrementsOrReFires() {
        TrackCountSleepTimer timer = new TrackCountSleepTimer();
        timer.arm(3, "spotify:track:t0");

        // Song 1 arrives on both MediaSession.setMetadata and Api2Runtime.onPlayerState
        assertFalse(timer.onTrackUri("https://open.spotify.com/track/t1"));
        assertFalse(timer.onTrackUri("spotify:track:t1"));
        assertEquals(2, timer.remaining());

        // Song 2 arrives on both feeds
        assertFalse(timer.onTrackUri("spotify:track:t2"));
        assertFalse(timer.onTrackUri("spotify:track:t2"));
        assertEquals(1, timer.remaining());

        // Song 3 arrives on feed 1 -> fires pause ONCE; feed 2 arrives right after -> false!
        assertTrue(timer.onTrackUri("spotify:track:t3"));
        assertFalse(timer.onTrackUri("spotify:track:t3"));

        // Subsequent manual playback transitions after disarm never unexpectedly pause
        assertFalse(timer.onTrackUri("spotify:track:t4"));
        assertFalse(timer.onTrackUri("spotify:track:t5"));
    }

    @Test
    public void threeWayMutualExclusion_cancelsCompetingTimersAndPreventsStaleFiring() {
        SleepTimerState durationState = new SleepTimerState();
        TrackCountSleepTimer trackState = new TrackCountSleepTimer();
        TrackCountSleepTimer.Coordinator coordinator =
                new TrackCountSleepTimer.Coordinator(durationState, trackState);

        // 1. Arm Plus Minute Timer (15m)
        long durationToken = coordinator.startDuration(1_000L, 15L);
        assertEquals(15L * 60_000L, coordinator.activeDurationRemainingMs(1_000L));
        assertEquals(0, coordinator.activeTrackCountRemaining());

        // 2. Arm Plus Track-Count Timer (2 tracks) -> cancels Plus Minute Timer
        coordinator.startTrackCount(2, "spotify:track:a");
        assertEquals(0L, coordinator.activeDurationRemainingMs(1_000L));
        assertEquals(2, coordinator.activeTrackCountRemaining());
        // Stale minute-timer alarm callback must NOT fire
        assertFalse(coordinator.takeDurationExpired(durationToken, 1_000L + 20L * 60_000L));

        // 3. Arm Plus Minute Timer again (10m) -> cancels Plus Track-Count Timer
        long secondDurationToken = coordinator.startDuration(5_000L, 10L);
        assertEquals(0, coordinator.activeTrackCountRemaining());
        assertEquals(10L * 60_000L, coordinator.activeDurationRemainingMs(5_000L));
        // Track transitions must NOT pause while minute timer owns sleep state
        assertFalse(coordinator.onTrackUri("spotify:track:b"));
        assertFalse(coordinator.onTrackUri("spotify:track:c"));

        // 4. Native Spotify Sleep Timer selected (or explicit Cancel) -> calls cancelAll()
        coordinator.cancelAll();
        assertEquals(0L, coordinator.activeDurationRemainingMs(5_000L));
        assertEquals(0, coordinator.activeTrackCountRemaining());
        assertFalse(coordinator.takeDurationExpired(secondDurationToken, 5_000L + 15L * 60_000L));
    }
}
