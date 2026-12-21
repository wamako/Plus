package com.lenerd46.spotifyplus.features;

import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class SheetColorsTest {
    private static final int[] PALETTE = {0xff141b1b, 0xff202b27, 0xfff5f7f5, 0xff1ed760};

    private static AppearanceProfiles.ResolvedAppearanceConfig profile(Map<String, ?> values) {
        return AppearanceProfiles.resolve(values, AppearanceProfiles.SystemAccessibilityState.DEFAULT);
    }

    @Test public void pageAndCardsStayOpaqueForAnimatedAndTransparentThemes() {
        int[] transparent = {0, 0x7f202b27, 0x80f5f7f5, 0xff1ed760};
        SheetColors c = SheetColors.resolve(transparent, profile(Map.of()));
        assertEquals(0xff141b1b, c.page());
        assertEquals(0xff, c.surface() >>> 24);
        assertEquals(0xff, c.preferred() >>> 24);
        assertEquals(0, transparent[0]);
        assertFalse(c.glass());
    }

    @Test public void glassFollowsCardOverrideIndependentlyOfHeaders() {
        var headers = profile(Map.of("schema_version", 1, "enabled", true, "cards", false));
        assertTrue(headers.wantsGlass("headers", false));
        assertFalse(SheetColors.resolve(PALETTE, headers).glass());
        var cards = profile(Map.of("schema_version", 1, "enabled", true, "headers", false));
        SheetColors c = SheetColors.resolve(PALETTE, cards);
        assertTrue(c.glass());
        assertEquals(0xffffffff, c.cardText(0xff111111));
        assertFalse(cards.wantsGlass("headers", false));
    }

    @Test public void customLightAndDarkThemesKeepControlsReadable() {
        for (int base : new int[]{0xfff9fdff, 0xff15171f, 0xff777777}) {
            SheetColors c = SheetColors.resolve(new int[]{base, base, base, 0xff12ab78}, profile(Map.of()));
            assertEquals(base, c.page());
            assertNotEquals(c.surface(), c.selected());
            assertTrue(ThemeContrast.ratio(c.cardText(base), c.surface()) >= 4.5);
            assertTrue(ThemeContrast.ratio(c.text(c.selected(), base), c.selected()) >= 4.5);
            assertTrue(ThemeContrast.ratio(c.line(base), base) >= 3);
        }
    }

    @Test public void highContrastAndAmoledPreserveBlackPageAndReadablePrimaryAction() {
        var config = profile(Map.of("schema_version", 1, "amoled_enabled", true,
                "contrast_mode", "high", "reduced_transparency_mode", "on"));
        var c = SheetColors.resolve(new int[]{0xff484848, 0xff222222, 0xff333333, 0xff777777}, config);
        assertEquals(0xff000000, c.page());
        assertEquals(7, c.minimum(), 0);
        assertTrue(ThemeContrast.ratio(c.cardText(c.preferred()), c.surface()) >= 7);
        assertTrue(ThemeContrast.ratio(ThemeContrast.bestText(c.accent()), c.accent()) >= 7);
        assertFalse(config.captureEnabled());
    }
}
