package com.lenerd46.spotifyplus.features;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure, unit-testable calculator for remaining queue count, duration, wall-clock finish timestamp,
 * and active sleep-timer suffix. Zero Android dependencies.
 */
public final class QueueSummaryCalculator {
    private QueueSummaryCalculator() {}

    public record UpcomingTrack(String uri, String provider, long durationMs) {
        public UpcomingTrack {
            uri = uri == null ? "" : uri.trim();
            provider = provider == null ? "" : provider.trim();
            durationMs = Math.max(0L, durationMs);
        }
    }

    public record FullQueueSnapshot(
            String anchorTrackUri,
            String revision,
            List<UpcomingTrack> upcomingTracks
    ) {
        public FullQueueSnapshot {
            anchorTrackUri = anchorTrackUri == null ? "" : anchorTrackUri.trim();
            revision = revision == null ? "" : revision.trim();
            upcomingTracks = upcomingTracks == null ? List.of() : List.copyOf(upcomingTracks);
        }
    }

    public record Input(
            String currentUri,
            long currentDurationMs,
            long currentPositionMs,
            double playbackSpeed,
            boolean isPaused,
            boolean repeatingTrack,
            List<UpcomingTrack> upcomingTracks,
            long activeSleepDurationRemainingMs,
            int activeSleepTrackCountRemaining,
            long nowEpochMs,
            ZoneId zoneId,
            Locale locale,
            Boolean use24Hour
    ) {
        public static Input empty(
                long activeSleepDurationRemainingMs,
                int activeSleepTrackCountRemaining,
                long nowEpochMs,
                ZoneId zoneId,
                Locale locale,
                Boolean use24Hour
        ) {
            return new Input(
                    "",
                    0L,
                    0L,
                    1.0,
                    true,
                    false,
                    List.of(),
                    activeSleepDurationRemainingMs,
                    activeSleepTrackCountRemaining,
                    nowEpochMs,
                    zoneId,
                    locale,
                    use24Hour
            );
        }
    }

    public record Summary(
            boolean isEmpty,
            int upcomingTrackCount,
            long remainingDurationMs,
            boolean hasUnknownDurations,
            boolean isPaused,
            boolean isRepeatingTrack,
            String finishTimeLabel,
            String sleepTimerLabel,
            String text,
            String contentDescription
    ) {}

    public static long parseDurationMs(Object raw) {
        if (raw == null) return 0L;
        if (raw instanceof Number number) {
            long val = number.longValue();
            return Math.max(0L, val);
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return 0L;
        try {
            long val = Long.parseLong(text);
            return Math.max(0L, val);
        } catch (NumberFormatException ignored) {
            try {
                double dbl = Double.parseDouble(text);
                if (!Double.isFinite(dbl) || dbl <= 0.0) return 0L;
                return Math.max(0L, Math.round(dbl));
            } catch (NumberFormatException ignoredAgain) {
                return 0L;
            }
        }
    }

    public static boolean isExcludedTrackUri(String uri) {
        if (uri == null) return true;
        String trimmed = uri.trim();
        if (trimmed.isEmpty()) return true;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return lower.equals("spotify:delimiter")
                || lower.startsWith("spotify:delimiter:")
                || lower.equals("spotify:meta:delimiter")
                || lower.startsWith("spotify:meta:delimiter:")
                || lower.startsWith("spotify:ad:");
    }

    public static boolean isAutoplayProvider(String provider) {
        return provider != null && "autoplay".equalsIgnoreCase(provider.trim());
    }

    public static boolean isExcludedUpcomingTrack(UpcomingTrack track) {
        return track == null || isExcludedTrackUri(track.uri()) || isAutoplayProvider(track.provider());
    }

    /**
     * Resolves the best upcoming track list by preferring a matching full {@code PlayerQueue} snapshot
     * over {@code PlayerState.nextTracks()} (which Spotify Android caps to a 2-track lookahead window).
     * Handles seamless head-consumption when playback advances by 1+ tracks and rejects stale snapshots
     * after playlist switches or queue edits.
     */
    public static List<UpcomingTrack> resolveUpcomingTracks(
            String liveCurrentUri,
            List<UpcomingTrack> lookaheadTracks,
            FullQueueSnapshot fullQueue
    ) {
        List<UpcomingTrack> safeLookahead = lookaheadTracks == null ? List.of() : lookaheadTracks;
        if (fullQueue == null) {
            return safeLookahead;
        }
        String liveUri = liveCurrentUri == null ? "" : liveCurrentUri.trim();
        List<UpcomingTrack> filteredLookahead = filterUpcoming(safeLookahead);
        List<UpcomingTrack> filteredFull = filterUpcoming(fullQueue.upcomingTracks());

        if (fullQueue.anchorTrackUri().isEmpty() || fullQueue.anchorTrackUri().equals(liveUri)) {
            if (lookaheadMatchesPrefix(filteredLookahead, filteredFull)) {
                return enrichMissingDurations(filteredFull, filteredLookahead);
            }
            return safeLookahead;
        }

        if (!liveUri.isEmpty()) {
            for (int i = 0; i < filteredFull.size(); i++) {
                if (liveUri.equals(filteredFull.get(i).uri())) {
                    List<UpcomingTrack> tail = filteredFull.subList(i + 1, filteredFull.size());
                    if (lookaheadMatchesPrefix(filteredLookahead, tail)) {
                        return enrichMissingDurations(tail, filteredLookahead);
                    }
                    break;
                }
            }
        }
        return safeLookahead;
    }

    public static boolean isFullQueueStale(
            String liveCurrentUri,
            List<UpcomingTrack> lookaheadTracks,
            FullQueueSnapshot fullQueue
    ) {
        if (fullQueue == null) return true;
        String liveUri = liveCurrentUri == null ? "" : liveCurrentUri.trim();
        if (!fullQueue.anchorTrackUri().isEmpty() && !fullQueue.anchorTrackUri().equals(liveUri)) {
            return true;
        }
        List<UpcomingTrack> filteredLookahead = filterUpcoming(lookaheadTracks);
        List<UpcomingTrack> filteredFull = filterUpcoming(fullQueue.upcomingTracks());
        return !lookaheadMatchesPrefix(filteredLookahead, filteredFull);
    }

    private static List<UpcomingTrack> filterUpcoming(List<UpcomingTrack> tracks) {
        if (tracks == null || tracks.isEmpty()) return List.of();
        List<UpcomingTrack> filtered = new ArrayList<>(tracks.size());
        for (UpcomingTrack track : tracks) {
            if (!isExcludedUpcomingTrack(track)) {
                filtered.add(track);
            }
        }
        return filtered;
    }

    private static boolean lookaheadMatchesPrefix(
            List<UpcomingTrack> filteredLookahead,
            List<UpcomingTrack> candidateUpcoming
    ) {
        if (filteredLookahead.isEmpty()) {
            return true;
        }
        if (candidateUpcoming.size() < filteredLookahead.size()) {
            return false;
        }
        for (int i = 0; i < filteredLookahead.size(); i++) {
            if (!filteredLookahead.get(i).uri().equals(candidateUpcoming.get(i).uri())) {
                return false;
            }
        }
        return true;
    }

    private static List<UpcomingTrack> enrichMissingDurations(
            List<UpcomingTrack> fullTracks,
            List<UpcomingTrack> lookaheadTracks
    ) {
        if (fullTracks.isEmpty() || lookaheadTracks.isEmpty()) {
            return fullTracks;
        }
        boolean anyMissing = false;
        int limit = Math.min(fullTracks.size(), lookaheadTracks.size());
        for (int i = 0; i < limit; i++) {
            if (fullTracks.get(i).durationMs() <= 0L && lookaheadTracks.get(i).durationMs() > 0L) {
                anyMissing = true;
                break;
            }
        }
        if (!anyMissing) {
            return fullTracks;
        }
        List<UpcomingTrack> enriched = new ArrayList<>(fullTracks);
        for (int i = 0; i < limit; i++) {
            UpcomingTrack current = enriched.get(i);
            UpcomingTrack look = lookaheadTracks.get(i);
            if (current.durationMs() <= 0L && look.durationMs() > 0L && current.uri().equals(look.uri())) {
                enriched.set(i, new UpcomingTrack(current.uri(), current.provider(), look.durationMs()));
            }
        }
        return enriched;
    }

    public static Summary calculate(Input input) {
        if (input == null) {
            return calculate(Input.empty(0L, 0, 0L, ZoneId.of("UTC"), Locale.US, null));
        }
        ZoneId zone = input.zoneId() != null ? input.zoneId() : ZoneId.systemDefault();
        Locale locale = input.locale() != null ? input.locale() : Locale.getDefault();
        Boolean use24Hour = input.use24Hour();

        String sleepBadge = formatSleepTimerBadge(
                input.activeSleepDurationRemainingMs(),
                input.activeSleepTrackCountRemaining(),
                input.nowEpochMs(),
                zone,
                locale,
                use24Hour
        );

        boolean hasCurrent = !isExcludedTrackUri(input.currentUri());
        int upcomingCount = 0;
        int knownDurations = 0;
        int unknownDurations = 0;
        long totalRemainingMs = 0L;

        if (hasCurrent) {
            double speed = (Double.isFinite(input.playbackSpeed()) && input.playbackSpeed() > 0.0)
                    ? input.playbackSpeed()
                    : 1.0;
            if (input.currentDurationMs() > 0L) {
                knownDurations++;
                long clampedPos = Math.max(0L, Math.min(input.currentPositionMs(), input.currentDurationMs()));
                long rawCurrentLeft = input.currentDurationMs() - clampedPos;
                long adjustedCurrentLeft = Math.max(0L, Math.round(rawCurrentLeft / speed));
                totalRemainingMs = saturatingAdd(totalRemainingMs, adjustedCurrentLeft);
            } else {
                unknownDurations++;
            }
        }

        List<UpcomingTrack> nextTracks = input.upcomingTracks();
        if (nextTracks != null) {
            for (UpcomingTrack track : nextTracks) {
                if (isExcludedUpcomingTrack(track)) continue;
                upcomingCount++;
                if (track.durationMs() > 0L) {
                    knownDurations++;
                    totalRemainingMs = saturatingAdd(totalRemainingMs, track.durationMs());
                } else {
                    unknownDurations++;
                }
            }
        }

        if (!hasCurrent && upcomingCount == 0) {
            List<String> parts = new ArrayList<>(2);
            parts.add("Queue empty");
            if (!sleepBadge.isEmpty()) parts.add(sleepBadge);
            String text = String.join(" · ", parts);
            return new Summary(
                    true,
                    0,
                    0L,
                    false,
                    input.isPaused(),
                    false,
                    "",
                    sleepBadge,
                    text,
                    buildContentDescription(parts)
            );
        }

        String countLabel = upcomingCount == 0
                ? "Last track"
                : (upcomingCount == 1 ? "1 track" : upcomingCount + " tracks");

        if (input.repeatingTrack()) {
            List<String> parts = new ArrayList<>(3);
            parts.add(countLabel);
            parts.add(input.isPaused() ? "Repeat 1 (paused)" : "Repeat 1");
            if (!sleepBadge.isEmpty()) parts.add(sleepBadge);
            String text = String.join(" · ", parts);
            return new Summary(
                    false,
                    upcomingCount,
                    0L,
                    false,
                    input.isPaused(),
                    true,
                    "",
                    sleepBadge,
                    text,
                    buildContentDescription(parts)
            );
        }

        boolean partial = unknownDurations > 0;
        if (knownDurations == 0) {
            List<String> parts = new ArrayList<>(3);
            parts.add(countLabel);
            parts.add(input.isPaused() ? "Duration unknown (paused)" : "Duration unknown");
            if (!sleepBadge.isEmpty()) parts.add(sleepBadge);
            String text = String.join(" · ", parts);
            return new Summary(
                    false,
                    upcomingCount,
                    0L,
                    true,
                    input.isPaused(),
                    false,
                    "",
                    sleepBadge,
                    text,
                    buildContentDescription(parts)
            );
        }

        String durationCore = formatDurationCompact(totalRemainingMs, partial);
        List<String> parts = new ArrayList<>(4);
        parts.add(countLabel);
        String finishLabel = "";
        if (input.isPaused()) {
            parts.add(durationCore + " left (paused)");
        } else {
            parts.add(durationCore + " left");
            String wallClock = formatWallClock(
                    saturatingAdd(input.nowEpochMs(), totalRemainingMs),
                    zone,
                    locale,
                    use24Hour
            );
            finishLabel = partial ? "Ends ~" + wallClock : "Ends " + wallClock;
            parts.add(finishLabel);
        }
        if (!sleepBadge.isEmpty()) {
            parts.add(sleepBadge);
        }
        String text = String.join(" · ", parts);
        return new Summary(
                false,
                upcomingCount,
                totalRemainingMs,
                partial,
                input.isPaused(),
                false,
                finishLabel,
                sleepBadge,
                text,
                buildContentDescription(parts)
        );
    }

    static String formatDurationCompact(long durationMs, boolean partial) {
        long clamped = Math.max(0L, durationMs);
        if (clamped < 60_000L) {
            return partial ? "~1m+" : "<1m";
        }
        long totalMinutes = Math.round(clamped / 60_000.0);
        long hours = totalMinutes / 60L;
        long minutes = totalMinutes % 60L;
        String base;
        if (hours == 0L) {
            base = minutes + "m";
        } else if (minutes == 0L) {
            base = hours + "h";
        } else {
            base = hours + "h " + minutes + "m";
        }
        return partial ? "~" + base + "+" : base;
    }

    static String formatWallClock(long epochMs, ZoneId zoneId, Locale locale, Boolean use24Hour) {
        ZonedDateTime zdt = Instant.ofEpochMilli(epochMs).atZone(zoneId);
        DateTimeFormatter formatter;
        if (Boolean.TRUE.equals(use24Hour)) {
            formatter = DateTimeFormatter.ofPattern("HH:mm", locale);
        } else if (Boolean.FALSE.equals(use24Hour)) {
            formatter = DateTimeFormatter.ofPattern("h:mm a", locale);
        } else {
            formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale);
        }
        return normalizeSpaces(formatter.format(zdt));
    }

    private static String formatSleepTimerBadge(
            long durationRemainingMs,
            int trackCountRemaining,
            long nowEpochMs,
            ZoneId zoneId,
            Locale locale,
            Boolean use24Hour
    ) {
        if (trackCountRemaining > 0) {
            return trackCountRemaining == 1
                    ? "Sleep after 1 track"
                    : "Sleep after " + trackCountRemaining + " tracks";
        }
        if (durationRemainingMs > 0L) {
            String wallClock = formatWallClock(
                    saturatingAdd(nowEpochMs, durationRemainingMs),
                    zoneId,
                    locale,
                    use24Hour
            );
            return "Sleep " + wallClock;
        }
        return "";
    }

    private static String buildContentDescription(List<String> parts) {
        return "Queue summary: " + String.join(", ", parts) + ". Tap to open sleep timer.";
    }

    private static String normalizeSpaces(String text) {
        if (text == null) return "";
        return text.replace('\u202F', ' ').replace('\u00A0', ' ').trim();
    }

    private static long saturatingAdd(long a, long b) {
        if (b <= 0L) return a;
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }
}
