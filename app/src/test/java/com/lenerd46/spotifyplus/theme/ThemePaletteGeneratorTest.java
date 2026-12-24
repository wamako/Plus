package com.lenerd46.spotifyplus.theme;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class ThemePaletteGeneratorTest {
    private static final int NEON_TEAL = 0xFF3CC0AE;
    private static final int PURE_WHITE = 0xFFFFFFFF;
    private static final int BRIGHT_YELLOW = 0xFFFFD600;
    private static final int NEAR_BLACK = 0xFF080808;
    private static final int MID_GRAY = 0xFF404040;
    private static final int DUSTY_BLUE = 0xFF56738A;

    private static final int[] TEST_SEEDS = {NEON_TEAL, PURE_WHITE, BRIGHT_YELLOW, NEAR_BLACK, MID_GRAY};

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
            assertTrue(tag + " textSubdued on surfaceHighlight >= 3.8:1", ThemeContrast.ratio(subText, surfHi) >= 3.8);
            assertTrue(tag + " essentialSubdued on bg >= 4.5:1", ThemeContrast.ratio(subIcon, bg) >= 4.5);
            assertTrue(tag + " essentialSubdued on surface >= 4.5:1", ThemeContrast.ratio(subIcon, surf) >= 4.5);
            assertTrue(tag + " essentialSubdued on surfaceHighlight >= 3.8:1", ThemeContrast.ratio(subIcon, surfHi) >= 3.8);

            ThemePaletteGenerator.LegacySlots legacy = ThemePaletteGenerator.generateLegacy(seed, ThemePaletteGenerator.Style.LIGHT);
            assertEquals(0xFFFFFFFF, legacy.text());
            assertTrue(tag + " legacy tinted >= 4.5:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tinted()) >= 4.5);
            assertTrue(tag + " legacy tintedHighlight >= 4.5:1", ThemeContrast.ratio(0xFFFFFFFF, legacy.tintedHighlight()) >= 4.5);
        }
    }

    @Test
    public void chromaticInputsPreserveTrueHueAndRichSaturationAcrossAllStyles() {
        for (int seed : new int[]{NEON_TEAL, BRIGHT_YELLOW, DUSTY_BLUE}) {
            float[] seedHsl = ThemePaletteGenerator.rgbToHsl(seed);
            float seedHue = seedHsl[0];
            for (ThemePaletteGenerator.Style style : ThemePaletteGenerator.Style.values()) {
                Map<String, Integer> p = ThemePaletteGenerator.generate(seed, style);
                float[] bgHsl = ThemePaletteGenerator.rgbToHsl(p.get("background"));
                float[] surfHsl = ThemePaletteGenerator.rgbToHsl(p.get("surface"));
                String tag = String.format("#%06X/%s", seed & 0xFFFFFF, style.id());

                assertTrue(tag + " bg hue drifted too far: seed=" + seedHue + " bg=" + bgHsl[0],
                        ThemePaletteGenerator.hueDistance(seedHue, bgHsl[0]) <= 8.0f);
                assertTrue(tag + " surface hue drifted too far: seed=" + seedHue + " surf=" + surfHsl[0],
                        ThemePaletteGenerator.hueDistance(seedHue, surfHsl[0]) <= 8.0f);

                float minBgSat = style == ThemePaletteGenerator.Style.DARK ? 0.50f
                        : style == ThemePaletteGenerator.Style.NEUTRAL ? 0.78f : 0.85f;
                float minSurfSat = style == ThemePaletteGenerator.Style.DARK ? 0.68f
                        : style == ThemePaletteGenerator.Style.NEUTRAL ? 0.85f : 0.90f;
                assertTrue(tag + " bg must have rich jewel saturation >= " + minBgSat + " (was " + bgHsl[1] + ")",
                        bgHsl[1] >= minBgSat);
                assertTrue(tag + " surface must have rich jewel saturation >= " + minSurfSat + " (was " + surfHsl[1] + ")",
                        surfHsl[1] >= minSurfSat);
                if (seed == DUSTY_BLUE) {
                    assertTrue(tag + " chroma boost should noticeably lift dusty seed saturation (" + seedHsl[1] + " -> " + surfHsl[1] + ")",
                            surfHsl[1] >= seedHsl[1] + 0.35f);
                }
            }
        }
    }

    @Test
    public void achromaticInputsStayNeutralAndStylesStepProgressivelyBrighter() {
        for (int seed : new int[]{PURE_WHITE, MID_GRAY, NEAR_BLACK}) {
            Map<String, Integer> dark = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.DARK);
            Map<String, Integer> neutral = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.NEUTRAL);
            Map<String, Integer> light = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.LIGHT);

            for (Map<String, Integer> p : new Map[]{dark, neutral, light}) {
                float[] bgHsl = ThemePaletteGenerator.rgbToHsl(p.get("background"));
                float[] surfHsl = ThemePaletteGenerator.rgbToHsl(p.get("surface"));
                assertTrue("Achromatic artwork bg should stay neutral gray (sat=" + bgHsl[1] + ")", bgHsl[1] <= 0.02f);
                assertTrue("Achromatic artwork surface should stay neutral gray (sat=" + surfHsl[1] + ")", surfHsl[1] <= 0.02f);
            }

            double darkLum = ThemeContrast.luminance(dark.get("background"));
            double neutralLum = ThemeContrast.luminance(neutral.get("background"));
            double lightLum = ThemeContrast.luminance(light.get("background"));
            assertTrue("Neutral must be lighter than Dark", neutralLum > darkLum);
            assertTrue("Light must be lighter than Neutral", lightLum > neutralLum);
        }
    }

    private static double cieLStar(double y) {
        return y <= 216.0 / 24389.0 ? y * (24389.0 / 27.0) : Math.cbrt(y) * 116.0 - 16.0;
    }

    @Test
    public void stylesStepVisiblyBrighterFromDarkToNeutralToLight() {
        for (int seed : new int[]{NEON_TEAL, 0xFFD81B60, BRIGHT_YELLOW, MID_GRAY, PURE_WHITE, NEAR_BLACK}) {
            Map<String, Integer> dark = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.DARK);
            Map<String, Integer> neutral = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.NEUTRAL);
            Map<String, Integer> light = ThemePaletteGenerator.generate(seed, ThemePaletteGenerator.Style.LIGHT);
            String tag = String.format("#%06X", seed & 0xFFFFFF);

            double darkBg = ThemeContrast.luminance(dark.get("background"));
            double neutralBg = ThemeContrast.luminance(neutral.get("background"));
            double lightBg = ThemeContrast.luminance(light.get("background"));
            assertTrue(tag + " Dark bg lum <= 0.018 (was " + darkBg + ")", darkBg <= 0.018);
            assertTrue(tag + " Neutral bg lum in [0.042, 0.065] (was " + neutralBg + ")",
                    neutralBg >= 0.042 && neutralBg <= 0.065);
            assertTrue(tag + " Light bg lum in [0.110, 0.145] (was " + lightBg + ")",
                    lightBg >= 0.110 && lightBg <= 0.145);

            double dToNL = cieLStar(neutralBg) - cieLStar(darkBg);
            double nToLL = cieLStar(lightBg) - cieLStar(neutralBg);
            assertTrue(tag + " Dark->Neutral bg separation >= 2.2x or >= 10 L* (ratio=" + (neutralBg / Math.max(darkBg, 1e-6)) + ", dL*=" + dToNL + ")",
                    neutralBg >= darkBg * 2.2 || dToNL >= 10.0);
            assertTrue(tag + " Neutral->Light bg separation >= 2.2x or >= 10 L* (ratio=" + (lightBg / neutralBg) + ", dL*=" + nToLL + ")",
                    lightBg >= neutralBg * 2.2 || nToLL >= 10.0);

            double darkCard = ThemeContrast.luminance(dark.get("backgroundHighlight"));
            double neutralCard = ThemeContrast.luminance(neutral.get("backgroundHighlight"));
            double lightCard = ThemeContrast.luminance(light.get("backgroundHighlight"));
            assertTrue(tag + " Dark card lum <= 0.037 (was " + darkCard + ")", darkCard <= 0.037);
            assertTrue(tag + " Neutral card lum in [0.072, 0.099] (was " + neutralCard + ")",
                    neutralCard >= 0.072 && neutralCard <= 0.099);
            assertTrue(tag + " Light card lum in [0.148, 0.181] (was " + lightCard + ")",
                    lightCard >= 0.148 && lightCard <= 0.181);

            assertTrue(tag + " Dark bg white contrast >= 13:1",
                    ThemeContrast.ratio(0xFFFFFFFF, dark.get("background")) >= 13.0);
            assertTrue(tag + " Dark card white contrast >= 12:1",
                    ThemeContrast.ratio(0xFFFFFFFF, dark.get("backgroundHighlight")) >= 12.0);
            assertTrue(tag + " Dark surface white contrast >= 12:1",
                    ThemeContrast.ratio(0xFFFFFFFF, dark.get("surface")) >= 12.0);
            assertTrue(tag + " Neutral bg white contrast >= 9:1",
                    ThemeContrast.ratio(0xFFFFFFFF, neutral.get("background")) >= 9.0);
            assertTrue(tag + " Neutral card white contrast >= 7:1",
                    ThemeContrast.ratio(0xFFFFFFFF, neutral.get("backgroundHighlight")) >= 7.0);
            assertTrue(tag + " Light card white contrast >= 4.5:1",
                    ThemeContrast.ratio(0xFFFFFFFF, light.get("backgroundHighlight")) >= 4.5);

            double darkSurf = ThemeContrast.luminance(dark.get("surface"));
            double neutralSurf = ThemeContrast.luminance(neutral.get("surface"));
            double lightSurf = ThemeContrast.luminance(light.get("surface"));
            assertTrue(tag + " Dark surface lum <= 0.037 (was " + darkSurf + ")", darkSurf <= 0.037);
            assertTrue(tag + " Neutral surface lum in [0.072, 0.099] (was " + neutralSurf + ")",
                    neutralSurf >= 0.072 && neutralSurf <= 0.099);
            assertTrue(tag + " Light surface lum in [0.148, 0.181] (was " + lightSurf + ")",
                    lightSurf >= 0.148 && lightSurf <= 0.181);
        }
    }

    @Test
    public void artworkExtractorPrefersVividAccentOverLargeDarkOrGrayAreas() {
        // 88% dark obsidian/charcoal + 12% vivid crimson-red accent (like dark album art with neon/red graphic)
        int total = 64 * 64;
        int[] pixels = new int[total];
        int vividCount = (int) (total * 0.12);
        for (int i = 0; i < total; i++) {
            pixels[i] = i < vividCount ? 0xFFE62B45 : (i % 2 == 0 ? 0xFF101012 : 0xFF2B2C2E);
        }
        int extracted = ArtworkColorExtractor.extract(pixels);
        float[] hsl = ThemePaletteGenerator.rgbToHsl(extracted);
        float targetHue = ThemePaletteGenerator.rgbToHsl(0xFFE62B45)[0];
        assertTrue("Vivid accent hue should win over 88% dark/gray area (hue=" + hsl[0] + ")",
                ThemePaletteGenerator.hueDistance(targetHue, hsl[0]) <= 15f);
        assertTrue("Extracted accent should remain saturated (sat=" + hsl[1] + ")", hsl[1] >= 0.55f);
    }

    @Test
    public void artworkExtractorIgnoresTinyColoredNoiseOnMonochromeCovers() {
        // 99% monochrome grayscale + 1.0% bright red sticker/noise speck (< 1.5% threshold)
        int total = 64 * 64;
        int[] pixels = new int[total];
        int noiseCount = (int) (total * 0.010);
        for (int i = 0; i < total; i++) {
            pixels[i] = i < noiseCount ? 0xFFFF1E1E : (i % 2 == 0 ? 0xFF282828 : 0xFF707070);
        }
        int extracted = ArtworkColorExtractor.extract(pixels);
        float[] hsl = ThemePaletteGenerator.rgbToHsl(extracted);
        assertTrue("Tiny <1.5% speck on monochrome cover must not falsely tint cover (sat=" + hsl[1] + ")",
                hsl[1] <= 0.03f);
    }

    @Test
    public void animatedBackdropAndImmersiveColorsRespectDarkNeutralLightStepping() {
        var balanced = com.lenerd46.spotifyplus.features.AppearanceProfiles.resolve(
                Map.of("schema_version", 1, "preset", "balanced", "enabled", true),
                com.lenerd46.spotifyplus.features.AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        var reduced = com.lenerd46.spotifyplus.features.AppearanceProfiles.resolve(
                Map.of("schema_version", 1, "preset", "balanced", "reduced_transparency_mode", "on"),
                com.lenerd46.spotifyplus.features.AppearanceProfiles.SystemAccessibilityState.DEFAULT);

        Map<String, Integer> dark = ThemePaletteGenerator.generate(NEON_TEAL, ThemePaletteGenerator.Style.DARK);
        Map<String, Integer> neutral = ThemePaletteGenerator.generate(NEON_TEAL, ThemePaletteGenerator.Style.NEUTRAL);
        Map<String, Integer> light = ThemePaletteGenerator.generate(NEON_TEAL, ThemePaletteGenerator.Style.LIGHT);

        // Over both dark and bright animated artwork frames, the composited canvas must step Dark < Neutral < Light
        for (int artBackdrop : new int[]{0xFF102020, 0xFF3CC0AE}) {
            double artLum = ThemeContrast.luminance(artBackdrop);
            int darkVeil = AnimatedThemePalette.backdropOverlay(dark.get("background"), ThemePaletteGenerator.Style.DARK, artLum, balanced);
            int neutralVeil = AnimatedThemePalette.backdropOverlay(neutral.get("background"), ThemePaletteGenerator.Style.NEUTRAL, artLum, balanced);
            int lightVeil = AnimatedThemePalette.backdropOverlay(light.get("background"), ThemePaletteGenerator.Style.LIGHT, artLum, balanced);

            int darkCanvas = ThemeContrast.over(darkVeil, artBackdrop);
            int neutralCanvas = ThemeContrast.over(neutralVeil, artBackdrop);
            int lightCanvas = ThemeContrast.over(lightVeil, artBackdrop);

            double darkY = ThemeContrast.luminance(darkCanvas);
            double neutralY = ThemeContrast.luminance(neutralCanvas);
            double lightY = ThemeContrast.luminance(lightCanvas);

            assertTrue("Animated Dark canvas must stay deep (Y=" + darkY + ")", darkY <= 0.028);
            assertTrue("Animated Neutral canvas must step well above Dark (" + darkY + " -> " + neutralY + ")",
                    neutralY >= darkY * 2.0);
            assertTrue("Animated Light canvas must step well above Neutral (" + neutralY + " -> " + lightY + ")",
                    lightY >= neutralY * 1.6);
            assertTrue("Animated Light canvas keeps >= 4.5:1 white contrast",
                    ThemeContrast.ratio(0xFFFFFFFF, lightCanvas) >= 4.5);

            // Translucent animated cards also step distinctly across styles
            int darkCard = ThemeContrast.over(AnimatedThemePalette.tintedSurface(dark.get("surface"), ThemePaletteGenerator.Style.DARK, false), darkCanvas);
            int neutralCard = ThemeContrast.over(AnimatedThemePalette.tintedSurface(neutral.get("surface"), ThemePaletteGenerator.Style.NEUTRAL, false), neutralCanvas);
            int lightCard = ThemeContrast.over(AnimatedThemePalette.tintedSurface(light.get("surface"), ThemePaletteGenerator.Style.LIGHT, false), lightCanvas);
            assertTrue("Animated cards must step Dark < Neutral < Light",
                    ThemeContrast.luminance(darkCard) * 1.8 <= ThemeContrast.luminance(neutralCard)
                            && ThemeContrast.luminance(neutralCard) * 1.5 <= ThemeContrast.luminance(lightCard));
            assertTrue("Animated Light card keeps >= 4.5:1 white contrast",
                    ThemeContrast.ratio(0xFFFFFFFF, lightCard) >= 4.5);
        }

        // Reduced Transparency turns animated backdrop veil opaque matching the exact theme background
        assertEquals((int) light.get("background"),
                AnimatedThemePalette.backdropOverlay(light.get("background"), ThemePaletteGenerator.Style.LIGHT, 0.5, reduced));

        // Style-aware ImmersiveArtworkColors respects Dark / Neutral / Light tiers
        int[] tealPixels = new int[64 * 64];
        java.util.Arrays.fill(tealPixels, NEON_TEAL);
        double immDark = ThemeContrast.luminance(ImmersiveArtworkColors.background(tealPixels, ThemePaletteGenerator.Style.DARK));
        double immNeutral = ThemeContrast.luminance(ImmersiveArtworkColors.background(tealPixels, ThemePaletteGenerator.Style.NEUTRAL));
        double immLight = ThemeContrast.luminance(ImmersiveArtworkColors.background(tealPixels, ThemePaletteGenerator.Style.LIGHT));
        assertTrue("ImmersiveArtworkColors must step Dark < Neutral < Light",
                immDark <= 0.018 && immNeutral >= 0.042 && immLight >= 0.110);
    }
}
