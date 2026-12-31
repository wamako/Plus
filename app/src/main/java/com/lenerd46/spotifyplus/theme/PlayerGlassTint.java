package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig;

/** Shared by the mini-player and navigation. All colors are computed once per palette. */
public record PlayerGlassTint(GlassThemeTint.Resolved fallback, int tint, int darken, int endTint) {
    public PlayerGlassTint(GlassThemeTint.Resolved fallback, int tint, int darken) {
        this(fallback, tint, darken, tint);
    }

    public static PlayerGlassTint resolve(ResolvedAppearanceConfig config, boolean themed,
                                          int surface, int highlight, int accent) {
        var fallback = GlassThemeTint.resolve(config, themed, surface, highlight, accent, 0xffffffff);
        int base = fallback.baseColor();
        if (!config.captureEnabled()) {
            int alpha = fallback.scrimAlpha();
            int sheenOverlay = fallback.sheenContrastOverlay();
            if (allowTwoColorGradient(config, themed)) {
                double minContrast = config.highContrast() ? 7.3 : 4.7;
                alpha = ThemeContrast.readableScrim(0xffffffff, base, sheenOverlay, alpha, minContrast);
                fallback = new GlassThemeTint.Resolved(base, alpha, fallback.sheenColors(),
                        fallback.strokeColors(), sheenOverlay);
                int tint = argb(alpha, base);
                int end = ensureReadableEndStop(secondaryEndRgb(config, base, highlight, accent),
                        alpha, sheenOverlay, minContrast);
                return new PlayerGlassTint(fallback, tint, 0, argb(alpha, end));
            }
            int tint = argb(alpha, base);
            return new PlayerGlassTint(fallback, tint, 0, tint);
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
        // Hold opacity constant across the pill so a manual override applies to both ends.
        int endTint = tint;
        if (allowTwoColorGradient(config, themed)) {
            endTint = argb(config.scrimAlpha(), secondaryEndRgb(config, base, highlight, accent));
        }
        // DARKEN leaves channels below the threshold untouched. Above it, the
        // result approaches the threshold while preserving highlight detail.
        // White bounds all channels, so the same pass works without GPU readback.
        int threshold = ThemeContrast.blend(0xff262626, base, .48f);
        // Bound each channel independently, including mixed hues in the middle.
        int peak = 0;
        for (int shift=0; shift<24; shift+=8) {
            peak |= Math.max((tint >>> shift) & 255, (endTint >>> shift) & 255) << shift;
        }
        int brightest = ThemeContrast.over(argb(config.scrimAlpha(), peak), 0xffffffff);
        int strength = ThemeContrast.readableScrim(brightest, threshold, worstSheen, 0, contrast);
        return new PlayerGlassTint(fallback, tint, argb(strength, threshold), endTint);
    }

    private static boolean allowTwoColorGradient(ResolvedAppearanceConfig config, boolean themed) {
        return themed && !config.paletteModified() && config.artworkGradients() && !config.classic();
    }

    private static int secondaryEndRgb(ResolvedAppearanceConfig config, int base, int highlight, int accent) {
        float weight = switch (config.style()) {
            case CRYSTAL -> .25f;
            case FROSTED -> .22f;
            case ARTWORK -> .80f;
            default -> .46f;
        };
        int secondary = ThemeContrast.blend(highlight | 0xff000000, accent | 0xff000000, .24f);
        return ThemeContrast.blend(base, secondary, weight);
    }

    private static int ensureReadableEndStop(int candidateRgb, int alpha, int sheenOverlay, double minContrast) {
        if (meetsWhiteContrast(candidateRgb, alpha, sheenOverlay, minContrast)) return candidateRgb;
        float lo = 0f, hi = 1f;
        int best = 0xff000000;
        for (int i = 0; i < 10; i++) {
            float mid = (lo + hi) * 0.5f;
            int blended = ThemeContrast.blend(candidateRgb | 0xff000000, 0xff000000, mid);
            if (meetsWhiteContrast(blended, alpha, sheenOverlay, minContrast)) {
                best = blended;
                hi = mid;
            } else {
                lo = mid;
            }
        }
        return best;
    }

    private static boolean meetsWhiteContrast(int rgb, int alpha, int sheenOverlay, double minContrast) {
        int pixel = ThemeContrast.over(sheenOverlay, ThemeContrast.over(argb(alpha, rgb), 0xffffffff));
        return ThemeContrast.ratio(0xffffffff, pixel) >= minContrast;
    }

    private static int argb(int alpha, int color) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (clamped << 24) | (color & 0xffffff);
    }
}
