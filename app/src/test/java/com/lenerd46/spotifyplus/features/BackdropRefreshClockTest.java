package com.lenerd46.spotifyplus.features;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackdropRefreshClockTest {
    @Test public void externalPreDrawBumpsWithoutSelfInvalidationLoop() {
        BackdropRefreshClock clock = new BackdropRefreshClock();
        // Initial external frame (e.g., Compose LazyColumn scroll or async artwork load) bumps.
        assertTrue(clock.consumeExternalPreDraw());
        // Our own invalidateSelf / wake call suppresses exactly one subsequent preDraw.
        clock.markSelfInvalidated();
        assertFalse(clock.consumeExternalPreDraw());
        // A later external frame bumps again.
        assertTrue(clock.consumeExternalPreDraw());
        // Reset clears pending self-invalidation.
        clock.markSelfInvalidated();
        clock.reset();
        assertTrue(clock.consumeExternalPreDraw());
    }

    @Test public void scrollRefreshRunsImmediatelyThenCoalescesSingleTrailingRefresh() {
        BackdropRefreshClock clock = new BackdropRefreshClock();
        // First scroll runs immediately.
        assertEquals(0L, clock.onScroll(1000L, 120L));
        // Scroll inside throttle window schedules a trailing refresh for remaining time.
        assertEquals(90L, clock.onScroll(1030L, 120L));
        // Additional scroll events inside the same window coalesce without duplicating callbacks.
        assertEquals(-1L, clock.onScroll(1060L, 120L));
        assertEquals(-1L, clock.onScroll(1110L, 120L));
        // Once trailing fires, window advances and subsequent scroll after interval runs immediately.
        clock.onTrailingFired(1120L);
        assertEquals(100L, clock.onScroll(1140L, 120L));
        clock.reset();
        // After stop/reset, trailing can be scheduled again cleanly.
        assertEquals(70L, clock.onScroll(1170L, 120L));
        assertEquals(0L, clock.onScroll(1240L, 120L));
    }

    @Test public void emptyTransparentOverlayContainerIsSkippedAsBackdropSource() {
        // Leaf view (e.g., ImageView, custom View) always counts as visible content.
        assertTrue(SharedGlassBackdrop.isContentCandidate(false, true, false, false));
        // Container with its own background/foreground drawable counts as content.
        assertTrue(SharedGlassBackdrop.isContentCandidate(true, true, true, false));
        // Container that draws itself (willNotDraw == false, e.g., AndroidComposeView / RecyclerView) counts.
        assertTrue(SharedGlassBackdrop.isContentCandidate(true, false, false, false));
        // Container with a visible child intersecting the target strip counts.
        assertTrue(SharedGlassBackdrop.isContentCandidate(true, true, false, true));
        // Empty transparent overlay host (FrameLayout with willNotDraw=true, no drawable, no intersecting child) is skipped.
        assertFalse(SharedGlassBackdrop.isContentCandidate(true, true, false, false));
    }

    @Test public void inheritedOverrideSummaryIncludesGlassStyleForStyleAffectedOverrides() {
        var crystal = AppearanceProfiles.resolve(
                Map.of("preset", "balanced", "glass_style", "crystal"),
                AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        assertEquals("Crystal · balanced", AppearanceSettings.inheritedOverrideSummary(crystal, "override_blur_level"));
        assertEquals("Crystal · balanced", AppearanceSettings.inheritedOverrideSummary(crystal, "override_scrim_opacity"));
        assertEquals("balanced", AppearanceSettings.inheritedOverrideSummary(crystal, "override_capture_interval_ms"));
        assertEquals("balanced", AppearanceSettings.inheritedOverrideSummary(crystal, "override_glass_intensity"));
    }

    @Test public void countCustomizedOverridesCountsOnlyNonNullOverrides() {
        assertEquals(0, AppearanceSettings.countCustomizedOverrides(null));
        assertEquals(0, AppearanceSettings.countCustomizedOverrides(Map.of("preset", "quality", "glass_style", "crystal")));
        var customized = new java.util.HashMap<String, Object>();
        customized.put("preset", "quality");
        customized.put("override_blur_level", 2);
        customized.put("override_scrim_opacity", null);
        customized.put("override_glass_intensity", 75);
        assertEquals(2, AppearanceSettings.countCustomizedOverrides(customized));
    }
}
