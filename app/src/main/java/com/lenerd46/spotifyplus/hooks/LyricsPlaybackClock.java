package com.lenerd46.spotifyplus.hooks;

/** Prefer the API-2 position (already accounts for speed, pause, buffering and seeks).
 * Only extrapolate between samples when the shared reader is unavailable. */
final class LyricsPlaybackClock {
    private long position;
    private long last = -1;
    private long sampledAt = -1;
    private boolean playing;
    private boolean first;

    LyricsPlaybackClock(long initialPosition) {
        position = Math.max(0, initialPosition);
    }

    static long seekTarget(double startSeconds, int offsetMs) {
        return Math.max(0, Math.round(startSeconds * 1000) - offsetMs);
    }

    boolean firstFrame() { return first; }

    boolean needsSample(long now, boolean running) {
        return sampledAt < 0 || running != playing || now - sampledAt >= 100;
    }

    double seconds(long now, long sample, boolean running, int offsetMs) {
        first = last < 0;
        if (sample >= 0) {
            position = sample;
            sampledAt = now;
        } else if (!first && playing && running) {
            position += Math.max(0, now - last);
        }
        last = now;
        playing = running;
        return (position + offsetMs) / 1000d;
    }
}
