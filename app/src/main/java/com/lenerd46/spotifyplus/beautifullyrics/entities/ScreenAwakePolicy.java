package com.lenerd46.spotifyplus.beautifullyrics.entities;

/**
 * Pure JVM policy helper for Lyrics keep-screen-on guards (playback pause and proximity cover)
 * and native-resolution high-refresh display mode selection (e.g. S24 Ultra 120 Hz).
 *
 * <p>Zero Android SDK dependencies so all policy rules are unit-testable on standard JVM.</p>
 */
public final class ScreenAwakePolicy {
    /** Minimum Android SDK version supporting {@code WindowManager.LayoutParams.preferredDisplayModeId}. */
    public static final int MIN_PREFERRED_DISPLAY_MODE_SDK = 23;

    /** Default minimum refresh rate threshold for 120 Hz mode matching (tolerates 119.88/119.95 Hz panels). */
    public static final float DEFAULT_HIGH_REFRESH_MIN_HZ = 119.0f;

    public static final class DisplayModeCandidate {
        public final int modeId;
        public final int width;
        public final int height;
        public final float refreshRateHz;

        public DisplayModeCandidate(int modeId, int width, int height, float refreshRateHz) {
            this.modeId = modeId;
            this.width = width;
            this.height = height;
            this.refreshRateHz = refreshRateHz;
        }
    }

    private ScreenAwakePolicy() {
    }

    /**
     * Determines whether {@code FLAG_KEEP_SCREEN_ON} should remain active for the lyrics overlay.
     * Returns {@code true} only when {@code prefKeepOn && overlayVisible}, releasing when
     * {@code pauseGuardEnabled && !isPlaying} or {@code proximityGuardEnabled && isNear}.
     */
    public static boolean shouldKeepScreenOn(
            boolean prefKeepOn,
            boolean overlayVisible,
            boolean isPlaying,
            boolean pauseGuardEnabled,
            boolean proximityGuardEnabled,
            boolean isNear
    ) {
        if (!prefKeepOn || !overlayVisible) {
            return false;
        }
        if (pauseGuardEnabled && !isPlaying) {
            return false;
        }
        if (proximityGuardEnabled && isNear) {
            return false;
        }
        return true;
    }

    /**
     * Evaluates proximity sensor readings safely across binary ({@code 0f} / {@code maxRangeCm})
     * and analog proximity sensors while rejecting {@code NaN}, infinite, negative distances,
     * and non-positive {@code maxRangeCm}.
     */
    public static boolean isProximityNear(float distanceCm, float maxRangeCm) {
        if (!Float.isFinite(distanceCm) || !Float.isFinite(maxRangeCm)) {
            return false;
        }
        if (maxRangeCm <= 0f || distanceCm < 0f) {
            return false;
        }
        return distanceCm < maxRangeCm;
    }

    /**
     * Picks the highest refresh-rate {@code modeId} matching the current physical resolution
     * ({@code width == currentWidth && height == currentHeight}) at or above {@code minRefreshRateHz}.
     * Returns {@code 0} (leave system default untouched) if none match or input is invalid.
     */
    public static int selectBestHighRefreshModeId(
            DisplayModeCandidate[] modes,
            int currentWidth,
            int currentHeight,
            float minRefreshRateHz
    ) {
        if (modes == null || modes.length == 0 || currentWidth <= 0 || currentHeight <= 0) {
            return 0;
        }
        if (!Float.isFinite(minRefreshRateHz) || minRefreshRateHz <= 0f) {
            return 0;
        }
        int bestModeId = 0;
        float bestRefreshRate = -1f;
        for (DisplayModeCandidate candidate : modes) {
            if (candidate == null || candidate.modeId <= 0) {
                continue;
            }
            if (candidate.width != currentWidth || candidate.height != currentHeight) {
                continue;
            }
            if (!Float.isFinite(candidate.refreshRateHz) || candidate.refreshRateHz < minRefreshRateHz) {
                continue;
            }
            if (candidate.refreshRateHz > bestRefreshRate) {
                bestRefreshRate = candidate.refreshRateHz;
                bestModeId = candidate.modeId;
            }
        }
        return bestModeId;
    }

    /**
     * SDK- and preference-aware overload returning {@code 0} when disabled or {@code sdkInt < 23}.
     */
    public static int selectBestHighRefreshModeId(
            boolean enabled,
            int sdkInt,
            DisplayModeCandidate[] modes,
            int currentWidth,
            int currentHeight,
            float minRefreshRateHz
    ) {
        if (!enabled || sdkInt < MIN_PREFERRED_DISPLAY_MODE_SDK) {
            return 0;
        }
        return selectBestHighRefreshModeId(modes, currentWidth, currentHeight, minRefreshRateHz);
    }
}
