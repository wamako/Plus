package com.lenerd46.spotifyplus.beautifullyrics.entities;

import com.lenerd46.spotifyplus.beautifullyrics.entities.ScreenAwakePolicy.DisplayModeCandidate;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ScreenAwakePolicyTest {

    @Test
    public void shouldKeepScreenOn_respectsPrefAndOverlayVisibility() {
        assertFalse(ScreenAwakePolicy.shouldKeepScreenOn(false, true, true, true, true, false));
        assertFalse(ScreenAwakePolicy.shouldKeepScreenOn(true, false, true, true, true, false));
        assertFalse(ScreenAwakePolicy.shouldKeepScreenOn(false, false, true, false, false, false));
        assertTrue(ScreenAwakePolicy.shouldKeepScreenOn(true, true, true, true, true, false));
    }

    @Test
    public void shouldKeepScreenOn_handlesPauseGuardOnAndOff() {
        // Paused with pause guard enabled -> releases keep-screen-on
        assertFalse(ScreenAwakePolicy.shouldKeepScreenOn(true, true, false, true, true, false));
        // Paused with pause guard disabled -> keeps screen on
        assertTrue(ScreenAwakePolicy.shouldKeepScreenOn(true, true, false, false, true, false));
        // Playing with pause guard enabled -> keeps screen on
        assertTrue(ScreenAwakePolicy.shouldKeepScreenOn(true, true, true, true, false, false));
    }

    @Test
    public void shouldKeepScreenOn_handlesProximityGuardOnAndOff() {
        // Proximity near with proximity guard enabled -> releases keep-screen-on
        assertFalse(ScreenAwakePolicy.shouldKeepScreenOn(true, true, true, true, true, true));
        // Proximity near with proximity guard disabled -> keeps screen on
        assertTrue(ScreenAwakePolicy.shouldKeepScreenOn(true, true, true, true, false, true));
        // Proximity far with proximity guard enabled -> keeps screen on
        assertTrue(ScreenAwakePolicy.shouldKeepScreenOn(true, true, true, true, true, false));
    }

    @Test
    public void isProximityNear_handlesBinaryAnalogAndInvalidInputs() {
        // Binary near (0 cm vs 5 cm max range)
        assertTrue(ScreenAwakePolicy.isProximityNear(0f, 5.0f));
        // Analog near (< maxRange)
        assertTrue(ScreenAwakePolicy.isProximityNear(2.4f, 5.0f));
        // Far (>= maxRange)
        assertFalse(ScreenAwakePolicy.isProximityNear(5.0f, 5.0f));
        assertFalse(ScreenAwakePolicy.isProximityNear(8.0f, 5.0f));
        // Invalid distance or maxRange
        assertFalse(ScreenAwakePolicy.isProximityNear(Float.NaN, 5.0f));
        assertFalse(ScreenAwakePolicy.isProximityNear(0f, Float.NaN));
        assertFalse(ScreenAwakePolicy.isProximityNear(Float.POSITIVE_INFINITY, 5.0f));
        assertFalse(ScreenAwakePolicy.isProximityNear(-0.5f, 5.0f));
        assertFalse(ScreenAwakePolicy.isProximityNear(0f, 0f));
        assertFalse(ScreenAwakePolicy.isProximityNear(0f, -1f));
    }

    @Test
    public void selectBestHighRefreshModeId_picksMatchingResolution120HzMode() {
        // S24 Ultra style mode table: FHD+ 60/120 and QHD+ 60/120
        DisplayModeCandidate[] modes = new DisplayModeCandidate[]{
                new DisplayModeCandidate(1, 1080, 2340, 60.0f),
                new DisplayModeCandidate(2, 1080, 2340, 120.0f),
                new DisplayModeCandidate(3, 1440, 3120, 60.0f),
                new DisplayModeCandidate(4, 1440, 3120, 120.00001f)
        };
        assertEquals(4, ScreenAwakePolicy.selectBestHighRefreshModeId(
                modes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
        assertEquals(2, ScreenAwakePolicy.selectBestHighRefreshModeId(
                modes, 1080, 2340, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
    }

    @Test
    public void selectBestHighRefreshModeId_ignoresWrongResolution120HzModes() {
        DisplayModeCandidate[] modes = new DisplayModeCandidate[]{
                new DisplayModeCandidate(1, 1080, 2340, 120.0f),
                new DisplayModeCandidate(2, 1440, 3120, 60.0f)
        };
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                modes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
    }

    @Test
    public void selectBestHighRefreshModeId_returnsZeroWhenBelowThresholdEmptyOrDisabled() {
        DisplayModeCandidate[] sub119Modes = new DisplayModeCandidate[]{
                new DisplayModeCandidate(1, 1440, 3120, 60.0f),
                new DisplayModeCandidate(2, 1440, 3120, 90.0f)
        };
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                sub119Modes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                new DisplayModeCandidate[0], 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                null, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));

        DisplayModeCandidate[] validModes = new DisplayModeCandidate[]{
                new DisplayModeCandidate(5, 1440, 3120, 119.95f)
        };
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                false, 34, validModes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
        assertEquals(0, ScreenAwakePolicy.selectBestHighRefreshModeId(
                true, 22, validModes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
        assertEquals(5, ScreenAwakePolicy.selectBestHighRefreshModeId(
                true, 34, validModes, 1440, 3120, ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ));
    }
}
