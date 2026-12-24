package com.lenerd46.spotifyplus.api2;

import org.junit.Test;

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
}
