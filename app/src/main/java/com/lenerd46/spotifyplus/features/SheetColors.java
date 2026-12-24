package com.lenerd46.spotifyplus.features;

import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Opaque sheet layers with independent foregrounds for the page, cards and actions. */
record SheetColors(int page, int surface, int accent, int preferred, boolean glass, double minimum) {
    static SheetColors resolve(int[] palette, AppearanceProfiles.ResolvedAppearanceConfig profile) {
        double minimum = profile.highContrast() ? 7 : 4.5;
        int page = profile.settingsBackground(palette[0]);
        int surface = ThemeContrast.over(palette[1], page);
        int accent = ThemeContrast.over(palette[3], surface);
        if (profile.highContrast() && ThemeContrast.ratio(accent, ThemeContrast.bestText(accent)) < minimum)
            accent = ThemeContrast.ensure(accent, 0xff000000, 0xffffffff, minimum);
        return new SheetColors(page, surface, accent, palette[2] | 0xff000000,
                profile.wantsGlass("cards", false), minimum);
    }

    int text(int background, int color) {
        return ThemeContrast.ensure(color, background, ThemeContrast.bestText(background), minimum);
    }

    int cardText(int color) {
        // The glass renderer computes its scrim for white text over the actual captured backdrop.
        return glass ? 0xffffffff : text(surface, color);
    }

    int line(int background) {
        int tinted = ThemeContrast.blend(background | 0xff000000, accent | 0xff000000, 0.35f) | 0xff000000;
        return ThemeContrast.ensure(tinted, background, ThemeContrast.bestText(background), 3);
    }

    int selected() {
        return ThemeContrast.blend(surface, accent, .18f);
    }
}
