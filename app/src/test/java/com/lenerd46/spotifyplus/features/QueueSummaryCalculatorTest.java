package com.lenerd46.spotifyplus.features;

import org.junit.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

import static com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Input;
import static com.lenerd46.spotifyplus.features.QueueSummaryCalculator.Summary;
import static com.lenerd46.spotifyplus.features.QueueSummaryCalculator.UpcomingTrack;
import static org.junit.Assert.*;

public class QueueSummaryCalculatorTest {
    private static final ZoneId NY_ZONE = ZoneId.of("America/New_York");
    // 2026-12-24 22:56:00 EST -> +52m = 11:48 PM (23:48)
    private static final long BASE_EPOCH_MS = LocalDateTime.of(2026, 12, 24, 22, 56, 0)
            .atZone(NY_ZONE)
            .toInstant()
            .toEpochMilli();

    private static long minMs(int minutes) {
        return minutes * 60_000L;
    }

    @Test
    public void normalQueue_formatsTrackCountRemainingAnd12h24hFinishTime() {
        List<UpcomingTrack> next = List.of(
                new UpcomingTrack("spotify:track:t1", "context", minMs(20)),
                new UpcomingTrack("spotify:track:t2", "queue", minMs(30))
        );
        Input input12h = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(2), // 2m left on current + 50m upcoming = 52m
                1.0,
                false,
                false,
                next,
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary s12 = QueueSummaryCalculator.calculate(input12h);
        assertFalse(s12.isEmpty());
        assertEquals(2, s12.upcomingTrackCount());
        assertEquals(minMs(52), s12.remainingDurationMs());
        assertEquals("2 tracks · 52m left · Ends 11:48 PM", s12.text());
        assertTrue(s12.contentDescription().contains("Tap to open sleep timer."));

        Input input24h = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(2),
                1.0,
                false,
                false,
                next,
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.GERMANY,
                true
        );
        Summary s24 = QueueSummaryCalculator.calculate(input24h);
        assertEquals("2 tracks · 52m left · Ends 23:48", s24.text());
    }

    @Test
    public void overOneHourQueue_formatsHoursAndMinutesCleanly() {
        List<UpcomingTrack> next = List.of(
                new UpcomingTrack("spotify:track:t1", "context", minMs(35)),
                new UpcomingTrack("spotify:track:t2", "context", minMs(35))
        );
        Input input = new Input(
                "spotify:track:current",
                minMs(5),
                minMs(1), // 4m + 70m = 74m = 1h 14m
                1.0,
                false,
                false,
                next,
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertEquals("2 tracks · 1h 14m left · Ends 12:10 AM", summary.text());
    }

    @Test
    public void playbackSpeed_adjustsCurrentTrackRemainingDuration() {
        // 30m remaining on podcast at 1.5x -> 20m wall-clock left; upcoming 10m track stays 10m -> 30m total.
        Input input = new Input(
                "spotify:episode:ep1",
                minMs(45),
                minMs(15), // 30m raw left / 1.5 = 20m
                1.5,
                false,
                false,
                List.of(new UpcomingTrack("spotify:track:t1", "queue", minMs(10))),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertEquals(minMs(30), summary.remainingDurationMs());
        assertEquals("1 track · 30m left · Ends 11:26 PM", summary.text());
    }

    @Test
    public void excludesDelimitersAdsAndAutoplayRecommendations() {
        List<UpcomingTrack> next = List.of(
                new UpcomingTrack("spotify:track:real1", "context", minMs(4)),
                new UpcomingTrack("spotify:delimiter", "context", minMs(99)),
                new UpcomingTrack("spotify:meta:delimiter", "", minMs(99)),
                new UpcomingTrack("spotify:ad:adslot1", "ad", minMs(1)),
                new UpcomingTrack("spotify:track:auto1", "autoplay", minMs(40)),
                new UpcomingTrack("spotify:track:auto2", "AUTOPLAY", minMs(40))
        );
        Input input = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(1), // 3m left + 4m real1 = 7m
                1.0,
                false,
                false,
                next,
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertEquals(1, summary.upcomingTrackCount());
        assertEquals(minMs(7), summary.remainingDurationMs());
        assertEquals("1 track · 7m left · Ends 11:03 PM", summary.text());
    }

    @Test
    public void pausedState_showsPausedWithoutTickingFinishTime() {
        Input input = new Input(
                "spotify:track:current",
                minMs(5),
                minMs(1),
                1.0,
                true,
                false,
                List.of(new UpcomingTrack("spotify:track:t1", "context", minMs(48))),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertTrue(summary.isPaused());
        assertEquals("", summary.finishTimeLabel());
        assertEquals("1 track · 52m left (paused)", summary.text());
    }

    @Test
    public void emptyQueue_reportsQueueEmpty() {
        Input input = new Input(
                "",
                0L,
                0L,
                1.0,
                true,
                false,
                List.of(
                        new UpcomingTrack("spotify:delimiter", "", 0L),
                        new UpcomingTrack("spotify:track:auto1", "autoplay", minMs(3))
                ),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertTrue(summary.isEmpty());
        assertEquals("Queue empty", summary.text());
    }

    @Test
    public void missingAndPartialDurations_avoidFakeZeroMinutes() {
        // Partial: one track has 0ms unknown duration, known total is 42m.
        Input partialInput = new Input(
                "spotify:track:current",
                minMs(2),
                0L,
                1.0,
                false,
                false,
                List.of(
                        new UpcomingTrack("spotify:track:known", "context", minMs(40)),
                        new UpcomingTrack("spotify:track:unknown", "context", 0L)
                ),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary partial = QueueSummaryCalculator.calculate(partialInput);
        assertTrue(partial.hasUnknownDurations());
        assertEquals("2 tracks · ~42m+ left · Ends ~11:38 PM", partial.text());

        // All unknown (0ms): shows Duration unknown, never fake 0m.
        Input allUnknownInput = new Input(
                "spotify:track:current",
                0L,
                0L,
                1.0,
                false,
                false,
                List.of(new UpcomingTrack("spotify:track:unknown", "context", 0L)),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary allUnknown = QueueSummaryCalculator.calculate(allUnknownInput);
        assertTrue(allUnknown.hasUnknownDurations());
        assertEquals("1 track · Duration unknown", allUnknown.text());
        assertFalse(allUnknown.text().contains("0m"));

        // Sub-minute known remaining: <1m left, never 0m.
        Input subMinuteInput = new Input(
                "spotify:track:current",
                60_000L,
                40_000L, // 20s left
                1.0,
                false,
                false,
                List.of(),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary subMinute = QueueSummaryCalculator.calculate(subMinuteInput);
        assertEquals("Last track · <1m left · Ends 10:56 PM", subMinute.text());
    }

    @Test
    public void repeatOne_omitsFiniteEndTime() {
        Input input = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(1),
                1.0,
                false,
                true,
                List.of(new UpcomingTrack("spotify:track:t1", "context", minMs(4))),
                0L,
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        Summary summary = QueueSummaryCalculator.calculate(input);
        assertTrue(summary.isRepeatingTrack());
        assertEquals("", summary.finishTimeLabel());
        assertEquals("1 track · Repeat 1", summary.text());
    }

    @Test
    public void activeMinuteAndTrackCountSleepTimers_appendExpectedBadges() {
        List<UpcomingTrack> next = List.of(
                new UpcomingTrack("spotify:track:t1", "context", minMs(20)),
                new UpcomingTrack("spotify:track:t2", "context", minMs(30))
        );

        // Track-count badge (plural & singular)
        Input trackTimer3 = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(2),
                1.0,
                false,
                false,
                next,
                0L,
                3,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        assertEquals(
                "2 tracks · 52m left · Ends 11:48 PM · Sleep after 3 tracks",
                QueueSummaryCalculator.calculate(trackTimer3).text()
        );

        Input trackTimer1 = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(2),
                1.0,
                false,
                false,
                next,
                0L,
                1,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        assertEquals(
                "2 tracks · 52m left · Ends 11:48 PM · Sleep after 1 track",
                QueueSummaryCalculator.calculate(trackTimer1).text()
        );

        // Minute sleep timer badge: 22:56 + 19m = 11:15 PM
        Input minuteTimer = new Input(
                "spotify:track:current",
                minMs(4),
                minMs(2),
                1.0,
                false,
                false,
                next,
                minMs(19),
                0,
                BASE_EPOCH_MS,
                NY_ZONE,
                Locale.US,
                false
        );
        assertEquals(
                "2 tracks · 52m left · Ends 11:48 PM · Sleep 11:15 PM",
                QueueSummaryCalculator.calculate(minuteTimer).text()
        );
    }

    @Test
    public void parseDurationMs_handlesStringsNumbersAndInvalidValues() {
        assertEquals(214_000L, QueueSummaryCalculator.parseDurationMs("214000"));
        assertEquals(180_000L, QueueSummaryCalculator.parseDurationMs(180_000L));
        assertEquals(0L, QueueSummaryCalculator.parseDurationMs(null));
        assertEquals(0L, QueueSummaryCalculator.parseDurationMs(""));
        assertEquals(0L, QueueSummaryCalculator.parseDurationMs("-500"));
        assertEquals(0L, QueueSummaryCalculator.parseDurationMs("not-a-number"));
    }
}
