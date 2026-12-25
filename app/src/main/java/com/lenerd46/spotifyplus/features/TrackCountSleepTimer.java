package com.lenerd46.spotifyplus.features;

import java.util.Locale;

/**
 * Pure, thread-safe, in-memory state machine for the Track-Count Sleep Timer ("Stop After N Songs").
 * Zero Android dependencies so stale timers never survive process kills and all transitions are unit-testable.
 */
public final class TrackCountSleepTimer {
    public static final int[] PRESETS = {1, 2, 3, 5, 10};
    public static final int MIN_TRACKS = 1;
    public static final int MAX_TRACKS = 99;

    private long generation;
    private int remaining;
    private boolean armed;
    private String lastUri = "";

    public static int parseTrackCount(String rawText) {
        if (rawText == null) {
            throw new IllegalArgumentException("Enter a whole number of tracks from 1 to 99.");
        }
        try {
            int count = Integer.parseInt(rawText.trim());
            if (count < MIN_TRACKS || count > MAX_TRACKS) {
                throw new IllegalArgumentException();
            }
            return count;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Enter a whole number of tracks from 1 to 99.");
        }
    }

    public static String normalizeMediaUri(String rawUri) {
        if (rawUri == null) return "";
        String trimmed = rawUri.trim();
        if (trimmed.isEmpty()) return "";
        int queryIdx = trimmed.indexOf('?');
        String clean = queryIdx >= 0 ? trimmed.substring(0, queryIdx) : trimmed;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://open.spotify.com/track/")) {
            String id = extractPathSegment(clean.substring("https://open.spotify.com/track/".length()));
            return id.isEmpty() ? "" : "spotify:track:" + id;
        }
        if (lower.startsWith("https://open.spotify.com/episode/")) {
            String id = extractPathSegment(clean.substring("https://open.spotify.com/episode/".length()));
            return id.isEmpty() ? "" : "spotify:episode:" + id;
        }
        return clean;
    }

    private static String extractPathSegment(String tail) {
        int slash = tail.indexOf('/');
        return (slash >= 0 ? tail.substring(0, slash) : tail).trim();
    }

    public static boolean isCountableMediaUri(String rawUri) {
        String uri = normalizeMediaUri(rawUri);
        if (uri.isEmpty()) return false;
        String lower = uri.toLowerCase(Locale.ROOT);
        if (lower.startsWith("spotify:ad:")
                || lower.equals("spotify:delimiter")
                || lower.startsWith("spotify:delimiter:")
                || lower.equals("spotify:meta:delimiter")
                || lower.startsWith("spotify:meta:delimiter:")) {
            return false;
        }
        if (lower.startsWith("spotify:track:")) {
            return uri.length() > "spotify:track:".length();
        }
        if (lower.startsWith("spotify:episode:")) {
            return uri.length() > "spotify:episode:".length();
        }
        return false;
    }

    public synchronized long arm(int trackCount, String currentUri) {
        if (trackCount < MIN_TRACKS || trackCount > MAX_TRACKS) {
            throw new IllegalArgumentException("Enter a whole number of tracks from 1 to 99.");
        }
        this.remaining = trackCount;
        this.armed = true;
        String normalized = normalizeMediaUri(currentUri);
        this.lastUri = isCountableMediaUri(normalized) ? normalized : "";
        return ++generation;
    }

    /**
     * Observes a track/media URI from either {@code PlayerState} or {@code MediaSession.setMetadata}.
     *
     * @return {@code true} iff remaining reached {@code 0} on this call (disarms immediately so pause fires once).
     */
    public synchronized boolean onTrackUri(String rawUri) {
        if (!armed || remaining <= 0) return false;
        String uri = normalizeMediaUri(rawUri);
        if (!isCountableMediaUri(uri)) return false;
        if (lastUri.isEmpty()) {
            lastUri = uri;
            return false;
        }
        if (lastUri.equals(uri)) {
            return false;
        }
        lastUri = uri;
        remaining--;
        if (remaining <= 0) {
            remaining = 0;
            armed = false;
            lastUri = "";
            generation++;
            return true;
        }
        return false;
    }

    public synchronized int remaining() {
        return armed ? remaining : 0;
    }

    public synchronized boolean isArmed() {
        return armed && remaining > 0;
    }

    public synchronized String lastUri() {
        return lastUri;
    }

    public synchronized void cancel() {
        remaining = 0;
        armed = false;
        lastUri = "";
        generation++;
    }

    /**
     * Pure-Java coordinator enforcing 3-way mutual exclusion across:
     * Native Spotify Sleep Timer ({@link #cancelAll()}) &lt;-&gt; Plus Minute Timer &lt;-&gt; Plus Track-Count Timer.
     */
    public static final class Coordinator {
        private final SleepTimerState durationState;
        private final TrackCountSleepTimer trackState;

        public Coordinator(SleepTimerState durationState, TrackCountSleepTimer trackState) {
            this.durationState = durationState;
            this.trackState = trackState;
        }

        public synchronized long startDuration(long nowElapsedMs, long minutes) {
            trackState.cancel();
            return durationState.start(nowElapsedMs, minutes);
        }

        public synchronized long startTrackCount(int trackCount, String seedUri) {
            durationState.cancel();
            return trackState.arm(trackCount, seedUri);
        }

        public synchronized void cancelAll() {
            durationState.cancel();
            trackState.cancel();
        }

        public synchronized boolean takeDurationExpired(long token, long nowElapsedMs) {
            return durationState.takeExpired(token, nowElapsedMs);
        }

        public synchronized boolean onTrackUri(String rawUri) {
            return trackState.onTrackUri(rawUri);
        }

        public synchronized long durationDeadline() {
            return durationState.deadline();
        }

        public synchronized long activeDurationRemainingMs(long nowElapsedMs) {
            return durationState.remaining(nowElapsedMs);
        }

        public synchronized int activeTrackCountRemaining() {
            return trackState.remaining();
        }
    }
}
