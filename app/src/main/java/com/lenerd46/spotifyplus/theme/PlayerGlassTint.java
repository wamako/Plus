package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig;

/** Shared by the mini-player and navigation. All colors are computed once per palette. */
public record PlayerGlassTint(GlassThemeTint.Resolved fallback, int tint, int darken) {
    public static PlayerGlassTint resolve(ResolvedAppearanceConfig config, boolean themed,
                                          int surface, int highlight, int accent) {
        var fallback = GlassThemeTint.resolve(config, themed, surface, highlight, accent, 0xffffffff);
        int base = fallback.baseColor();
        if (!config.captureEnabled()) {
            return new PlayerGlassTint(fallback, argb(fallback.scrimAlpha(), base), 0);
        }

        // Keep the palette hue and rim even at the lighter Balanced/Quality opacity.
        // Bound every gradient stop, including the neutral theme's brighter sheen.
        int[] sheen = fallback.sheenColors().clone();
        int maxAlpha = 0;
        for (int i = 0; i < sheen.length; i++) {
            int alpha = Math.min(18, sheen[i] >>> 24);
            sheen[i] = argb(alpha, sheen[i]);
            maxAlpha = Math.max(maxAlpha, alpha);
        }
        int worstSheen = maxAlpha == 0 ? 0 : argb(maxAlpha, 0xffffff);
        double contrast = config.highContrast() ? 7.3 : 4.7; // leave room for pixel rounding
        int safeAlpha = ThemeContrast.readableScrim(0xffffffff, base, worstSheen,
                Math.max(config.scrimAlpha(), fallback.scrimAlpha()), contrast);
        fallback = new GlassThemeTint.Resolved(base, safeAlpha, sheen, fallback.strokeColors(), worstSheen);

        int tint = argb(config.scrimAlpha(), base);
        // DARKEN leaves channels below the threshold untouched. Above it, the
        // result approaches the threshold while preserving highlight detail.
        // White bounds all channels, so the same pass works without GPU readback.
        int threshold = ThemeContrast.blend(0xff262626, base, .48f);
        int brightest = ThemeContrast.over(tint, 0xffffffff);
        int strength = ThemeContrast.readableScrim(brightest, threshold, worstSheen, 0, contrast);
        return new PlayerGlassTint(fallback, tint, argb(strength, threshold));
    }

    private static int argb(int alpha, int color) {
        return (alpha << 24) | (color & 0xffffff);
    }
}
