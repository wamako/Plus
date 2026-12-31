package com.lenerd46.spotifyplus.beautifullyrics.entities;

import org.junit.Test;
import static org.junit.Assert.*;

public class LyricsOffsetStoreTest {
    private static final String TRACK = "spotify:track:4uLU6hMCjMI75M1A2tKUQC";
    private static final String OTHER = "spotify:track:1111111111111111111111";

    @Test
    public void parsesPlainSignedMillisecondInputsForCurrentTrack() {
        assertEquals(Integer.valueOf(150), LyricsOffsetStore.parseCorrectionInput("+150", TRACK));
        assertEquals(Integer.valueOf(-200), LyricsOffsetStore.parseCorrectionInput("-200ms", TRACK));
        assertEquals(Integer.valueOf(150), LyricsOffsetStore.parseCorrectionInput(" +150 MS ", TRACK));
        assertEquals(Integer.valueOf(0), LyricsOffsetStore.parseCorrectionInput("0", TRACK));
        assertEquals(Integer.valueOf(0), LyricsOffsetStore.parseCorrectionInput("0ms", TRACK));
        assertEquals(Integer.valueOf(10000), LyricsOffsetStore.parseCorrectionInput("+10000", TRACK));
        assertEquals(Integer.valueOf(-10000), LyricsOffsetStore.parseCorrectionInput("-10000ms", TRACK));
    }

    @Test
    public void parsesTaggedCorrectionsAndNormalizesOpenSpotifyUrls() {
        assertEquals(Integer.valueOf(250), LyricsOffsetStore.parseCorrectionInput(TRACK + " 250", TRACK));
        assertEquals(Integer.valueOf(-350), LyricsOffsetStore.parseCorrectionInput(TRACK + " -350ms", TRACK));
        assertEquals(Integer.valueOf(125), LyricsOffsetStore.parseCorrectionInput(TRACK + " +125 ms", TRACK));
        String url = "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=abc";
        assertEquals(Integer.valueOf(400), LyricsOffsetStore.parseCorrectionInput(url + " +400ms", TRACK));
        assertEquals(Integer.valueOf(400), LyricsOffsetStore.parseCorrectionInput(TRACK + " 400", url));
    }

    @Test
    public void rejectsWrongTrackOutOfRangeAndMalformedInputs() {
        assertNull(LyricsOffsetStore.parseCorrectionInput(null, TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("   ", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("+150", null));
        assertNull(LyricsOffsetStore.parseCorrectionInput(OTHER + " 150", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("10001", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("-10001ms", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput(TRACK + " 10001", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("abc", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("150s", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput(TRACK + " 150 extra", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput("+150 ms extra", TRACK));
    }

    @Test public void duplicateUnitsAreInvalid() {
        assertNull(LyricsOffsetStore.parseCorrectionInput("150ms ms", TRACK));
        assertNull(LyricsOffsetStore.parseCorrectionInput(TRACK + " -200ms MS", TRACK));
    }

    @Test public void chipDescriptionsExposeOffsetViaStateDescriptionOnApi30Plus() {
        assertEquals("Adjust lyrics timing offset, +150ms", LyricsOffsetStore.chipContentDescription("+150ms", 29));
        assertNull(LyricsOffsetStore.chipStateDescription("+150ms", 29));
        assertEquals("Adjust lyrics timing offset", LyricsOffsetStore.chipContentDescription("+150ms", 30));
        assertEquals("+150ms", LyricsOffsetStore.chipStateDescription("+150ms", 30));
    }

    @Test public void guardedNudgeChecksTrackBeforeHapticsOrMutation() {
        int[] events = {0, 0, 0}; // haptic, apply, stale
        assertFalse(LyricsOffsetStore.applyGuardedNudge(
                () -> false,
                () -> events[0]++,
                () -> events[1]++,
                () -> events[2]++
        ));
        assertArrayEquals(new int[]{0, 0, 1}, events);

        assertTrue(LyricsOffsetStore.applyGuardedNudge(
                () -> true,
                () -> events[0]++,
                () -> events[1]++,
                () -> events[2]++
        ));
        assertArrayEquals(new int[]{1, 1, 1}, events);
    }

    @Test public void nudgeAnnouncementCoalescerEmitsOnlyLatestAndSupportsCancel() {
        LyricsOffsetStore.NudgeAnnouncementCoalescer coalescer = new LyricsOffsetStore.NudgeAnnouncementCoalescer();
        int t1 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(50, null, 50, false));
        int t2 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(100, null, 100, false));
        int t3 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(150, null, 150, false));
        int t4 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(200, null, 200, false));
        assertNull(coalescer.consumeIfCurrent(t1));
        assertNull(coalescer.consumeIfCurrent(t2));
        assertNull(coalescer.consumeIfCurrent(t3));
        assertEquals("Timing offset +200ms", coalescer.consumeIfCurrent(t4));
        assertNull(coalescer.consumeIfCurrent(t4));

        int t5 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(0, 250, 250, true));
        assertEquals("Source offset +250ms, total +250ms", coalescer.consumeIfCurrent(t5));

        int t6 = coalescer.enqueue(LyricsOffsetStore.formatNudgeAnnouncement(300, null, 300, false));
        coalescer.cancel();
        assertNull(coalescer.consumeIfCurrent(t6));
    }

    @Test public void nudgeButtonsWrapToTwoRowsAt320dpAnd200PercentFontScale() {
        // Standard 360dp phone at 1x font scale: ~272dp available, ~46dp label + 16dp padding + 8dp gap => 4*62+24=272 => 4 cols.
        assertEquals(4, LyricsOffsetStore.nudgeButtonColumns(272, 46, 16, 8));
        // Narrow 320dp phone at 200% font scale: ~232dp available, ~92dp widest "-250ms" label => 4*108+24=456 => 2 cols.
        assertEquals(2, LyricsOffsetStore.nudgeButtonColumns(232, 92, 16, 8));
    }
}
