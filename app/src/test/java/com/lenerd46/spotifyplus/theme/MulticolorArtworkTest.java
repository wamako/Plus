package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.theme.ArtworkColorExtractor.Swatches;
import com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style;
import org.junit.Test;

import java.util.Arrays;
import java.util.Map;

import static org.junit.Assert.*;

public class MulticolorArtworkTest {
    private static final int PURPLE = 0xff8252ad;
    private static final int BLUE = 0xff4175c2;
    private static final int PINK = 0xffff007f;

    private static int[] cover() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0, 60, PURPLE);
        Arrays.fill(pixels, 60, 90, BLUE);
        Arrays.fill(pixels, 90, 100, PINK);
        return pixels;
    }

    private static void assertHue(int expected, int actual) {
        float distance = ThemePaletteGenerator.hueDistance(
                ThemePaletteGenerator.rgbToHsl(expected)[0], ThemePaletteGenerator.rgbToHsl(actual)[0]);
        assertTrue("Hue shifted by " + distance, distance < 5);
    }

    @Test public void separateArtworkFamiliesDriveExistingRolesAcrossStyles() {
        Swatches colors = ArtworkColorExtractor.extractSwatches(cover());
        assertEquals(new Swatches(PURPLE, BLUE, PINK), colors);
        int[] reordered = cover();
        Arrays.sort(reordered);
        assertEquals(colors, ArtworkColorExtractor.extractSwatches(reordered));
        for (Style style : Style.values()) {
            var p = ThemePaletteGenerator.generate(colors, style);
            assertEquals(ThemePaletteGenerator.generate(PINK, style).keySet(), p.keySet());
            assertHue(PURPLE, p.get("background"));
            assertHue(BLUE, p.get("surface"));
            assertHue(PINK, p.get("accent"));
            assertEquals((int)p.get("background"), ImmersiveArtworkColors.background(cover(), style));
        }
    }

    @Test public void twoColorsNeedNoInventedThirdHue() {
        int[] pixels = cover();
        Arrays.fill(pixels, 60, 100, PINK);
        assertEquals(new Swatches(PURPLE, PURPLE, PINK), ArtworkColorExtractor.extractSwatches(pixels));
    }

    @Test public void noiseTransparencyAndSingleColorRetainLegacyResults() {
        int[] pixels = new int[200];
        Arrays.fill(pixels, 0, 100, BLUE);
        pixels[0] = PINK;
        Arrays.fill(pixels, 100, 200, 0x00ffff00);
        assertEquals(Swatches.single(BLUE), ArtworkColorExtractor.extractSwatches(pixels));
        assertEquals(Swatches.single(0xff121212), ArtworkColorExtractor.extractSwatches(null));
        for (int color : new int[]{BLUE, 0xffaaaaaa, 0xffffffff, 0xff000000}) {
            var swatches = ArtworkColorExtractor.extractSwatches(new int[]{color});
            assertEquals(Swatches.single(color), swatches);
            for (Style style : Style.values()) {
                assertEquals(ThemePaletteGenerator.generate(color, style), ThemePaletteGenerator.generate(swatches, style));
            }
        }
    }

    @Test public void manualOverridesAndCustomThemesTakePrecedence() {
        var saved = ThemePaletteGenerator.generate(BLUE, Style.DARK);
        var artwork = ArtworkColorExtractor.extractSwatches(cover());
        for (boolean auto : new boolean[]{true, false}) {
            var state = new UnifiedThemeStore.State(true, auto, Style.DARK, true, BLUE, Style.DARK,
                    true, 0.18, saved, Map.of("accent", 0xffabcdef));
            var result = state.effectiveArtworkColors(artwork);
            assertEquals(0xffabcdef, (int)result.get("accent"));
            assertHue(auto ? PURPLE : BLUE, result.get("background"));
            assertEquals(auto ? ThemePaletteGenerator.generate(artwork, Style.DARK) : saved,
                    state.withoutManualOverrides().effectiveArtworkColors(artwork));
        }
    }

    @Test public void multicolorContrastAcrossHueWheel() {
        for (int h = 0; h < 360; h += 10) {
            var colors = new Swatches(ThemePaletteGenerator.hslToRgb(h, .8f, .45f),
                    ThemePaletteGenerator.hslToRgb((h + 120) % 360, .7f, .5f),
                    ThemePaletteGenerator.hslToRgb((h + 240) % 360, 1, .5f));
            for (Style style : Style.values()) {
                var p = ThemePaletteGenerator.generate(colors, style);
                for (String role : new String[]{"background", "surface", "surfaceHighlight"}) {
                    double min = style == Style.DARK ? 12 : style == Style.LIGHT ? 4.5 : 7;
                    assertTrue(ThemeContrast.ratio(p.get("text"), p.get(role)) >= min);
                }
                assertTrue(ThemeContrast.ratio(p.get("textSubdued"), p.get("surface")) >= 4.5);
                assertTrue(ThemeContrast.ratio(p.get("accent"), p.get("onAccent")) >= 4.5);
            }
        }
    }

    @Test public void achromaticDominantStillKeepsVividAccentChromatic() {
        var colors = new Swatches(0xff808080, 0xff808080, PINK);
        for (Style style : Style.values()) {
            var p = ThemePaletteGenerator.generate(colors, style);
            assertNotEquals("Accent should not fall back to neutral gray", 0xFFEFF3F6, (int) p.get("accent"));
            assertHue(PINK, p.get("accent"));
            assertTrue(ThemeContrast.ratio(p.get("accent"), p.get("onAccent")) >= 4.5);
            assertTrue(ThemeContrast.ratio(p.get("accentText"), p.get("background")) >= 4.5);
            assertTrue(ThemeContrast.ratio(p.get("accentText"), p.get("surface")) >= 4.5);
        }
    }
}
