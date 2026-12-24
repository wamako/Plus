package com.lenerd46.spotifyplus.theme;

import com.lenerd.spotifyplus.module.hooks.ThemeHook.FadeCoordinator;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class ThemeOptimizationTest {

    @Test
    public void fadeCoordinatorCapsStepsAndLandsOnExactTarget() {
        FadeCoordinator coordinator = new FadeCoordinator(480L, 6, 75L, 450L, 120L);
        FadeCoordinator.StartPlan start = coordinator.begin(1000L);
        assertFalse(start.rapidSkip());
        assertEquals(0L, start.debounceDelayMs());

        int applied = 0;
        boolean sawFinal = false;
        long lastStepElapsed = -75L;
        for (long elapsed = 0L; elapsed <= 1000L; elapsed += 16L) {
            FadeCoordinator.StepDecision decision = coordinator.step(start.token(), elapsed, applied, lastStepElapsed);
            if (decision.apply()) {
                applied++;
                lastStepElapsed = elapsed;
                if (decision.isFinal()) {
                    assertEquals(1.0, decision.easedProgress(), 0.0);
                    sawFinal = true;
                    break;
                }
            }
        }
        assertTrue("Fade must terminate on the exact final palette", sawFinal);
        assertTrue("Fade must be capped at <= 6 steps, got " + applied, applied <= 6);
        assertFalse(coordinator.isCurrent(start.token()));
    }

    @Test
    public void fadeCoordinatorCancelsSupersededFadeAndDebouncesRapidSkip() {
        FadeCoordinator coordinator = new FadeCoordinator(480L, 6, 75L, 450L, 120L);
        FadeCoordinator.StartPlan first = coordinator.begin(1000L);
        FadeCoordinator.StartPlan second = coordinator.begin(1120L);

        assertTrue("Second fade within rapid-skip window must debounce", second.rapidSkip());
        assertEquals(120L, second.debounceDelayMs());
        assertNotEquals(first.token(), second.token());

        // Old callback is rejected cleanly.
        assertFalse(coordinator.isCurrent(first.token()));
        assertFalse(coordinator.step(first.token(), 200L, 1, 0L).apply());
        assertFalse(coordinator.finishFinal(first.token()));

        // Latest fade completes cleanly once.
        assertTrue(coordinator.isCurrent(second.token()));
        assertTrue(coordinator.finishFinal(second.token()));
        assertFalse(coordinator.finishFinal(second.token()));
    }

    @Test
    public void activeTrackAccentColorMaintainsHighContrastAcrossStyles() {
        int[] seeds = {0xFF1D4ED8, 0xFF7C3AED, 0xFFDC2626, 0xFF1ED760, 0xFF808080};
        for (ThemePaletteGenerator.Style style : ThemePaletteGenerator.Style.values()) {
            for (int seed : seeds) {
                Map<String, Integer> palette = ThemePaletteGenerator.generate(seed, style);
                int bg = palette.get("background");
                int surface = palette.get("surface");
                int accent = palette.get("accent");
                int resolved = ThemePaletteGenerator.activeTrackAccentColor(accent, bg, surface);

                double bgRatio = ThemeContrast.ratio(resolved, bg);
                double surfRatio = ThemeContrast.ratio(resolved, surface);
                double maxBg = ThemeContrast.ratio(ThemePaletteGenerator.WHITE, bg);
                double maxSurf = ThemeContrast.ratio(ThemePaletteGenerator.WHITE, surface);
                double expectedBg = style == ThemePaletteGenerator.Style.LIGHT ? Math.min(5.5, maxBg) : 7.0;
                double expectedSurf = style == ThemePaletteGenerator.Style.LIGHT ? Math.min(4.5, maxSurf) : 5.5;
                assertTrue("Expected bg contrast >= " + expectedBg + " for " + style + " seed=" + Integer.toHexString(seed) + " got " + bgRatio,
                        bgRatio >= expectedBg);
                assertTrue("Expected surface contrast >= " + expectedSurf + " for " + style + " seed=" + Integer.toHexString(seed) + " got " + surfRatio,
                        surfRatio >= expectedSurf);
            }
        }
    }

    @Test
    public void activeTrackAccentColorLiftsSameHueBlueOnBlueContrast() {
        int blueBg = 0xFF163B8C;
        int blueSurface = 0xFF1D4BA8;
        int mutedBlueAccent = 0xFF4F7FE0;
        int resolved = ThemePaletteGenerator.activeTrackAccentColor(mutedBlueAccent, blueBg, blueSurface);
        assertTrue("Expected blue-on-blue active track contrast >= 8.0, got " + ThemeContrast.ratio(resolved, blueBg),
                ThemeContrast.ratio(resolved, blueBg) >= 8.0);
        assertTrue("Expected blue-on-blue surface contrast >= 6.0, got " + ThemeContrast.ratio(resolved, blueSurface),
                ThemeContrast.ratio(resolved, blueSurface) >= 6.0);
    }
}
