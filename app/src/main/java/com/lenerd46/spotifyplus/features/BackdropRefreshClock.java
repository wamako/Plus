package com.lenerd46.spotifyplus.features;

/** Coordinates external-frame backdrop invalidation and throttled leading+trailing scroll refreshes. */
final class BackdropRefreshClock {
    private boolean selfInvalidated;
    private long lastScrollEpochAt = Long.MIN_VALUE;
    private boolean scrollTrailingScheduled;

    void markSelfInvalidated() {
        selfInvalidated = true;
    }

    /**
     * Returns true when an onPreDraw() pass was triggered externally (such as Jetpack Compose
     * LazyColumn scrolling or async artwork loading) rather than solely by our own invalidation.
     */
    boolean consumeExternalPreDraw() {
        if (selfInvalidated) {
            selfInvalidated = false;
            return false;
        }
        return true;
    }

    /**
     * Decides whether a scroll event should refresh captured surfaces immediately (returns 0),
     * schedule a coalesced trailing refresh (returns delay > 0 ms), or coalesce into an already
     * scheduled trailing refresh (returns -1).
     */
    long onScroll(long now, long intervalMs) {
        long interval = Math.max(120L, intervalMs);
        if (lastScrollEpochAt == Long.MIN_VALUE || now - lastScrollEpochAt >= interval) {
            lastScrollEpochAt = now;
            scrollTrailingScheduled = false;
            return 0L;
        }
        if (scrollTrailingScheduled) return -1L;
        scrollTrailingScheduled = true;
        return Math.max(1L, interval - (now - lastScrollEpochAt));
    }

    void onTrailingFired(long now) {
        scrollTrailingScheduled = false;
        lastScrollEpochAt = now;
    }

    void reset() {
        selfInvalidated = false;
        scrollTrailingScheduled = false;
    }
}
