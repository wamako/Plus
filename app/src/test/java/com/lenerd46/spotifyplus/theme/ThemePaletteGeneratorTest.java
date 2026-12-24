package com.lenerd46.spotifyplus.theme;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class ThemePaletteGeneratorTest {
    private static final int NEON_TEAL = 0xFF3CC0AE;
    private static final int PURE_WHITE = 0xFFFFFFFF;
    private static final int BRIGHT_YELLOW = 0xFFFFD600;
    private static final int NEAR_BLACK = 0xFF080808;

    private static final int[] TEST_SEEDS = {NEON_TEAL, PURE_WHITE, BRIGHT_YELLOW, NEAR_BLACK};

    @Test
    public void darkAndNeutralEnforceAaaPrimaryAndAaSecondaryWithCrispWhiteText() {
        for (int seed : TEST_SEEDS) {
            for (ThemePaletteGenerator.Style style : new ThemePaletteGenerator.Style[]{
                    ThemePaletteGenerator.Style.DARK, ThemePaletteGenerator.Style.NEUTRAL}) {
                Map<String, Integer> p = ThemePaletteGenerator.generate(seed, style);
                String tag = String.format("#%06X/%s", seed & 0xFFFFFF, style.id());

                assertEquals(tag + " primary text must stay crisp #FFFFFF", 0xFFFFFFFF, (int) p.get("text"));
                assertEquals(tag + " primary icons must stay crisp #FFFFFF", 0xFFFFFFFF, (int) p.get("essential"));
                assertEquals(tag + " onArtwork must stay #FFFFFF", 0xFFFFFFFF, (int) p.get("onArtwork"));

                int bg = p.get("background");
                int surf = p.get("surface");
                int surfHi = p.get("surfaceHighlight");
                int frame = p.get("frame");
                int subText = p.get("textSubdued");
                int subIcon = p.get("essentialSubdued");

                assertTrue(tag + " white on bg >= 7:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, bg) + ")",
                        ThemeContrast.ratio(0xFFFFFFFF, bg) >= 7.0);
                assertTrue(tag + " white on surface >= 7:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, surf) + ")",
                        ThemeContrast.ratio(0xFFFFFFFF, surf) >= 7.0);
                assertTrue(tag + " white on surfaceHighlight >= 7:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, surfHi) + ")",
                        ThemeContrast.ratio(0xFFFFFFFF, surfHi) >= 7.0);
                assertTrue(tag + " white on frame >= 7:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, frame) + ")",
                        ThemeContrast.ratio(0xFFFFFFFF, frame) >= 7.0);

                assertTrue(tag + " textSubdued on bg >= 4.5:1", ThemeContrast.ratio(subText, bg) >= 4.5);
                assertTrue(tag + " textSubdued on surface >= 4.5:1", ThemeContrast.ratio(subText, surf) >= 4.5);
                assertTrue(tag + " textSubdued on surfaceHighlight >= 4.5:1", ThemeContrast.ratio(subText, surfHi) >= 4.5);
                assertTrue(tag + " essentialSubdued on bg >= 4.5:1", ThemeContrast.ratio(subIcon, bg) >= 4.5);
                assertTrue(tag + " essentialSubdued on surface >= 4.5:1", ThemeContrast.ratio(subIcon, surf) >= 4.5);
                assertTrue(tag + " essentialSubdued on surfaceHighlight >= 4.5:1", ThemeContrast.ratio(subIcon, surfHi) >= 4.5);

                // Accent and onAccent readability
                assertTrue(tag + " onAccent on accent >= 4.5:1",
                        ThemeContrast.ratio(p.get("onAccent"), p.get("accent")) >= 4.5);
                assertTrue(tag + " accentText on bg >= 4.5:1",
                        ThemeContrast.ratio(p.get("accentText"), bg) >= 4.5);
                assertTrue(tag + " accentText on surface >= 4.5:1",
                        ThemeContrast.ratio(p.get("accentText"), surf) >= 4.5);

                // Legacy slots also meet WCAG 7:1 primary and 4.5:1 secondary
                ThemePaletteGenerator.LegacySlots legacy = ThemePaletteGenerator.generateLegacy(seed, style);
                assertEquals(0xFFFFFFFF, legacy.text());
                assertTrue(tag + " legacy tinted >= 7:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tinted()) >= 7.0);
                assertTrue(tag + " legacy tintedHighlight >= 7:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tintedHighlight()) >= 7.0);
                assertTrue(tag + " legacy subdued >= 4.5:1", ThemeContrast.ratio(legacy.textSubdued(), legacy.surface()) >= 4.5);
            }
        }
    }

    @Test
    public void lightModeStaysDarkTintedWithCrispWhiteTextAndExactWcagTargets() {
        for (int seed : TEST_SEEDS) {
            Map<String, Integer> p = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.LIGHT);
            String tag = String.format("#%06X/light", seed & 0xFFFFFF);

            assertEquals(tag + " primary text must stay crisp #FFFFFF", 0xFFFFFFFF, (int) p.get("text"));
            assertEquals(tag + " primary icons must stay crisp #FFFFFF", 0xFFFFFFFF, (int) p.get("essential"));

            int bg = p.get("background");
            int surf = p.get("surface");
            int surfHi = p.get("surfaceHighlight");
            int frame = p.get("frame");
            int subText = p.get("textSubdued");
            int subIcon = p.get("essentialSubdued");

            assertTrue(tag + " white on bg >= 4.5:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, bg) + ")",
                    ThemeContrast.ratio(0xFFFFFFFF, bg) >= 4.5);
            assertTrue(tag + " white on surface >= 4.5:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, surf) + ")",
                    ThemeContrast.ratio(0xFFFFFFFF, surf) >= 4.5);
            assertTrue(tag + " white on surfaceHighlight >= 4.5:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, surfHi) + ")",
                    ThemeContrast.ratio(0xFFFFFFFF, surfHi) >= 4.5);
            assertTrue(tag + " white on frame >= 4.5:1 (was " + ThemeContrast.ratio(0xFFFFFFFF, frame) + ")",
                    ThemeContrast.ratio(0xFFFFFFFF, frame) >= 4.5);

            assertTrue(tag + " textSubdued on bg >= 4.5:1", ThemeContrast.ratio(subText, bg) >= 4.5);
            assertTrue(tag + " textSubdued on surface >= 4.5:1", ThemeContrast.ratio(subText, surf) >= 4.5);
            assertTrue(tag + " textSubdued on surfaceHighlight >= 3.5:1", ThemeContrast.ratio(subText, surfHi) >= 3.5);
            assertTrue(tag + " essentialSubdued on bg >= 4.5:1", ThemeContrast.ratio(subIcon, bg) >= 4.5);
            assertTrue(tag + " essentialSubdued on surface >= 4.5:1", ThemeContrast.ratio(subIcon, surf) >= 4.5);
            assertTrue(tag + " essentialSubdued on surfaceHighlight >= 3.5:1", ThemeContrast.ratio(subIcon, surfHi) >= 3.5);

            ThemePaletteGenerator.LegacySlots legacy = ThemePaletteGenerator.generateLegacy(seed, ThemePaletteGenerator.Style.LIGHT);
            assertEquals(0xFFFFFFFF, legacy.text());
            assertTrue(tag + " legacy tinted >= 4.5:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tinted()) >= 4.5);
            assertTrue(tag + " legacy tintedHighlight >= 4.5:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tintedHighlight()) >= 4.5);
        }
    }

    @Test
    public void chromaticInputsPreserveTrueHueAndRichSaturationAcrossAllStyles() {
        for (int seed : new int[]{NEON_TEAL, BRIGHT_YELLOW}) {
            float seedHue = ThemePaletteGenerator.rgbToHsl(seed)[0];
            for (ThemePaletteGenerator.Style style : ThemePaletteGenerator.Style.values()) {
                Map<String, Integer> p = ThemePaletteGenerator.generate(seed, style);
                float[] bgHsl = ThemePaletteGenerator.rgbToHsl(p.get("background"));
                float[] surfHsl = ThemePaletteGenerator.rgbToHsl(p.get("surface"));
                String tag = String.format("#%06X/%s", seed & 0xFFFFFF, style.id());

                assertTrue(tag + " bg hue drifted too far: seed=" + seedHue + " bg=" + bgHsl[0],
                        ThemePaletteGenerator.hueDistance(seedHue, bgHsl[0]) <= 8.0f);
                assertTrue(tag + " surface hue drifted too far: seed=" + seedHue + " surf=" + surfHsl[0],
                        ThemePaletteGenerator.hueDistance(seedHue, surfHsl[0]) <= 8.0f);
                assertTrue(tag + " bg must stay richly saturated, not muddy gray (sat=" + bgHsl[1] + ")",
                        bgHsl[1] >= 0.40f);
                assertTrue(tag + " surface must stay richly saturated (sat=" + surfHsl[1] + ")",
                        surfHsl[1] >= 0.40f);
            }
        }
    }

    @Test
    public void achromaticInputsStayNeutralAndStylesStepProgressivelyBrighter() {
        for (int seed : new int[]{PURE_WHITE, NEAR_BLACK}) {
            Map<String, Integer> dark = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.DARK);
            Map<String, Integer> neutral = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.NEUTRAL);
            Map<String, Integer> light = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.LIGHT);

            for (Map<String, Integer> p : new Map[]{dark, neutral, light}) {
                float[] bgHsl = ThemePaletteGenerator.rgbToHsl(p.get("background"));
                assertTrue("Achromatic artwork should stay neutral gray (sat=" + bgHsl[1] + ")", bgHsl[1] <= 0.02f);
            }

            double darkLum = ThemeContrast.luminance(dark.get("background"));
            double neutralLum = ThemeContrast.luminance(neutral.get("background"));
            double lightLum = ThemeContrast.luminance(light.get("background"));
            assertTrue("Neutral must be lighter than Dark", neutralLum > darkLum);
            assertTrue("Light must be lighter than Neutral", lightLum > neutralLum);
        }
    }
}
