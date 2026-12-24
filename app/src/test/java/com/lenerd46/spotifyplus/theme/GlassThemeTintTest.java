package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class GlassThemeTintTest {
    private static AppearanceProfiles.ResolvedAppearanceConfig config(Map<String, Object> overrides) {
        java.util.HashMap<String, Object> map = new java.util.HashMap<>(overrides);
        map.put("schema_version", 1);
        map.put("enabled", true);
        return AppearanceProfiles.resolve(map, AppearanceProfiles.SystemAccessibilityState.DEFAULT);
    }

    @Test
    public void themedLiquidGlassPillPreservesTranslucencyHueSpecularBorderAndWhiteContrast() {
        Map<String, Integer> palette = ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.NEUTRAL);
        float seedHue = ThemePaletteGenerator.rgbToHsl(0xFF3CC0AE)[0];
        var balanced = config(Map.of("preset", "balanced"));

        // Over a dark backdrop, Liquid Glass stays translucent (< 255) with song hue and specular rim
        GlassThemeTint.Resolved darkBackdrop = GlassThemeTint.resolve(
                balanced, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"), 0xFF102020);
        assertTrue("Balanced Liquid Glass should stay translucent (alpha=" + darkBackdrop.scrimAlpha() + ")",
                darkBackdrop.scrimAlpha() >= 136 && darkBackdrop.scrimAlpha() < 230);
        assertTrue("Specular border must be visible", (darkBackdrop.strokeColors()[0] >>> 24) >= 0x60);

        float[] baseHsl = ThemePaletteGenerator.rgbToHsl(darkBackdrop.baseColor());
        assertTrue("Glass pill base should preserve song hue (hue=" + baseHsl[0] + ")",
                ThemePaletteGenerator.hueDistance(seedHue, baseHsl[0]) <= 10f);
        assertTrue("Glass pill base should stay richly saturated (sat=" + baseHsl[1] + ")", baseHsl[1] >= 0.70f);
        assertTrue("White text on composited glass pill must meet >= 4.5:1",
                ThemeContrast.ratio(0xFFFFFFFF, darkBackdrop.compositedOver(0xFF102020)) >= 4.5);

        // Even over a pure white backdrop, readableScrim lifts alpha enough to guarantee >= 4.5:1
        GlassThemeTint.Resolved whiteBackdrop = GlassThemeTint.resolve(
                balanced, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"), 0xFFFFFFFF);
        assertTrue("White text over bright backdrop must still meet >= 4.5:1",
                ThemeContrast.ratio(0xFFFFFFFF, whiteBackdrop.compositedOver(0xFFFFFFFF)) >= 4.5);
    }

    @Test
    public void reducedTransparencyAndPerformanceUseHighOpacityOrOpaqueSongTintedPill() {
        Map<String, Integer> palette = ThemePaletteGenerator.generate(0xFFE62B45, ThemePaletteGenerator.Style.LIGHT);
        float seedHue = ThemePaletteGenerator.rgbToHsl(0xFFE62B45)[0];

        var reduced = config(Map.of("preset", "balanced", "reduced_transparency_mode", "on"));
        GlassThemeTint.Resolved opaquePill = GlassThemeTint.resolve(
                reduced, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"), 0xFFFFFFFF);
        assertEquals("Reduced Transparency must produce opaque pill", 255, opaquePill.scrimAlpha());
        assertEquals("Sheen overlay disabled in Reduced Transparency", 0, opaquePill.sheenContrastOverlay());
        assertTrue("Reduced Transparency pill keeps song hue",
                ThemePaletteGenerator.hueDistance(seedHue, ThemePaletteGenerator.rgbToHsl(opaquePill.baseColor())[0]) <= 10f);
        assertTrue("Reduced Transparency pill maintains >= 4.5:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, opaquePill.compositedOver(0xFFFFFFFF)) >= 4.5);

        var performance = config(Map.of("preset", "performance"));
        GlassThemeTint.Resolved perfPill = GlassThemeTint.resolve(
                performance, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"), 0xFFFFFFFF);
        assertTrue("Performance pill uses higher-opacity song tint (>= 216)", perfPill.scrimAlpha() >= 216);
        assertTrue("Performance pill maintains >= 4.5:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, perfPill.compositedOver(0xFFFFFFFF)) >= 4.5);
    }

    @Test
    public void disabledThemeRevertsCleanlyToNeutralDefaultGlass() {
        var balanced = config(Map.of("preset", "balanced"));
        GlassThemeTint.Resolved neutral = GlassThemeTint.resolve(
                balanced, false, 0xFF551122, 0xFF772233, 0xFFFF3366, 0xFF222222);
        assertEquals(balanced.flatGlassBase(), neutral.baseColor());
        assertTrue(ThemeContrast.ratio(0xFFFFFFFF, neutral.compositedOver(0xFF222222)) >= 4.5);
    }

    @Test
    public void nativeTranslucentPillTintRecolorsCharcoalPillsWithoutTouchingBlackScrimsOrWhiteOverlays() {
        int themeSurface = ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.NEUTRAL).get("surface");

        // Spotify translucent charcoal floating pill -> tinted with song surface, translucency preserved
        int pill = 0xCC1F1F1F;
        assertTrue(GlassThemeTint.isNativeTranslucentPill(pill));
        int tinted = GlassThemeTint.tintNativeTranslucentPill(pill, themeSurface, false);
        assertEquals(0xCC, tinted >>> 24);
        assertEquals(themeSurface & 0x00FFFFFF, tinted & 0x00FFFFFF);

        // Reduced transparency upgrades translucent pill to opaque song surface
        int opaque = GlassThemeTint.tintNativeTranslucentPill(pill, themeSurface, true);
        assertEquals(0xFF, opaque >>> 24);
        assertEquals(themeSurface & 0x00FFFFFF, opaque & 0x00FFFFFF);

        // Pure black artwork scrim and translucent white glass sheen are NOT touched
        assertFalse(GlassThemeTint.isNativeTranslucentPill(0xB3000000));
        assertEquals(0xB3000000, GlassThemeTint.tintNativeTranslucentPill(0xB3000000, themeSurface, false));
        assertFalse(GlassThemeTint.isNativeTranslucentPill(0x24FFFFFF));
        assertEquals(0x24FFFFFF, GlassThemeTint.tintNativeTranslucentPill(0x24FFFFFF, themeSurface, false));
    }

    @Test
    public void lightStylePreservesLiquidGlassTranslucencyAndMonotonicLift() {
        var balanced = config(Map.of("preset", "balanced"));
        Map<String, Integer> dark = ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.DARK);
        Map<String, Integer> neutral = ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.NEUTRAL);
        Map<String, Integer> light = ThemePaletteGenerator.generate(0xFF3CC0AE, ThemePaletteGenerator.Style.LIGHT);

        int typicalBackdrop = 0xFF3A4A48;
        GlassThemeTint.Resolved darkGlass = GlassThemeTint.resolve(
                balanced, true, dark.get("surface"), dark.get("surfaceHighlight"), dark.get("accent"), typicalBackdrop);
        GlassThemeTint.Resolved neutralGlass = GlassThemeTint.resolve(
                balanced, true, neutral.get("surface"), neutral.get("surfaceHighlight"), neutral.get("accent"), typicalBackdrop);
        GlassThemeTint.Resolved lightGlass = GlassThemeTint.resolve(
                balanced, true, light.get("surface"), light.get("surfaceHighlight"), light.get("accent"), typicalBackdrop);

        assertTrue("Light pill must stay frosted translucent over typical backdrop (alpha=" + lightGlass.scrimAlpha() + ")",
                lightGlass.scrimAlpha() < 205);
        assertTrue("Light pill must maintain >= 4.5:1 white text contrast",
                ThemeContrast.ratio(0xFFFFFFFF, lightGlass.compositedOver(typicalBackdrop)) >= 4.5);

        GlassThemeTint.Resolved lightOverWhite = GlassThemeTint.resolve(
                balanced, true, light.get("surface"), light.get("surfaceHighlight"), light.get("accent"), 0xFFFFFFFF);
        assertTrue("Light pill must stay translucent even over bright backdrop (alpha=" + lightOverWhite.scrimAlpha() + ")",
                lightOverWhite.scrimAlpha() < 245);
        assertTrue("Light pill over bright backdrop must still meet >= 4.5:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, lightOverWhite.compositedOver(0xFFFFFFFF)) >= 4.5);

        double darkLum = ThemeContrast.luminance(darkGlass.baseColor());
        double neutralLum = ThemeContrast.luminance(neutralGlass.baseColor());
        double lightLum = ThemeContrast.luminance(lightGlass.baseColor());
        assertTrue("Glass pill base luminance must rise Dark < Neutral < Light (" + darkLum + " < " + neutralLum + " < " + lightLum + ")",
                darkLum < neutralLum && neutralLum < lightLum);

        // Native translucent pill in Light mode also preserves translucency (alpha <= 0xD4)
        int lightNativePill = GlassThemeTint.tintNativeTranslucentPill(0xCC242424, light.get("surface"), false);
        assertTrue("Light native pill stays translucent (alpha=" + (lightNativePill >>> 24) + ")",
                (lightNativePill >>> 24) <= 0xD4 && (lightNativePill >>> 24) >= 0xA8);
        assertTrue("Light native pill surface preserves >= 4.5:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, lightNativePill | 0xFF000000) >= 4.5);
    }

    @Test
    public void settingsCardsAreUniformAndHueTinted() {
        var balanced = config(Map.of("preset", "balanced"));
        var highContrast = config(Map.of("preset", "balanced", "contrast_mode", "high"));
        Map<String, Integer> palette = ThemePaletteGenerator.generate(0xFFE62B45, ThemePaletteGenerator.Style.LIGHT);

        GlassThemeTint.Resolved card = GlassThemeTint.resolveCard(
                balanced, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"));
        assertEquals("Settings cards render as uniform opaque jewel surfaces", 255, card.scrimAlpha());
        assertTrue("Settings card meets >= 4.5:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, card.baseColor()) >= 4.5);

        GlassThemeTint.Resolved hcCard = GlassThemeTint.resolveCard(
                highContrast, true, palette.get("surface"), palette.get("surfaceHighlight"), palette.get("accent"));
        assertTrue("High-contrast settings card meets >= 7:1 white contrast",
                ThemeContrast.ratio(0xFFFFFFFF, hcCard.baseColor()) >= 7.0);

        int border = GlassThemeTint.subtleBorder(palette.get("surface"), palette.get("accent"), false);
        assertTrue("Subtle border has visible contrast against card surface",
                ThemeContrast.ratio(border, palette.get("surface")) >= 1.4);
    }
}
