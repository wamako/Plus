package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;

public final class AnimatedThemePalette {
    public static final int SCRIM = 0x33000000;
    public static final int TEXT = 0xFFFFFFFF;
    public static final int SUBDUED = 0xFFEBEDF2;
    public static final int SURFACE = 0xB31A202C;
    public static final int TINTED = 0x85202732;
    public static final int HIGHLIGHT = 0xB33B4555;
    public static final int PRESS = 0xD14B5768;
    public static final int NAVIGATION = 0xEE0A0E16;
    public static final int TRACK_GLASS = 0x26111823;
    public static final int LIST_GLASS = 0x14111823;
    public static final int CONTROL_GLASS = 0x80404B60;

    public static int scrimAlphaFor(int color) {
        return ThemeContrast.scrimAlpha(color, SCRIM >>> 24, 1.05 / .195);
    }

    /**
     * Computes a style-aware translucent jewel surface from an active {@link ThemePaletteGenerator}
     * slot so animated-background cards/bars preserve full Dark / Neutral / Light stepping.
     */
    public static int tintedSurface(int opaqueSlot, ThemePaletteGenerator.Style style, boolean reducedTransparency) {
        int rgb = opaqueSlot & 0x00FFFFFF;
        if (reducedTransparency) return 0xFF000000 | rgb;
        ThemePaletteGenerator.Style resolved = style == null ? ThemePaletteGenerator.Style.NEUTRAL : style;
        int alpha = switch (resolved) {
            case DARK -> 0xDC;
            case LIGHT -> 0xE2;
            default -> 0xD4;
        };
        return (alpha << 24) | rgb;
    }

    /** Style-aware translucent navigation bar / bottom fade tint matching the active palette. */
    public static int tintedNavigation(int opaqueBackground, ThemePaletteGenerator.Style style, boolean reducedTransparency) {
        int rgb = opaqueBackground & 0x00FFFFFF;
        if (reducedTransparency) return 0xFF000000 | rgb;
        int alpha = style == ThemePaletteGenerator.Style.DARK ? 0xF2 : 0xE6;
        return (alpha << 24) | rgb;
    }

    /**
     * Computes the style-aware tinted veil painted over {@code LyricsBackgroundView} so the animated
     * artwork shimmers smoothly underneath while the Home canvas hits each style's target luminance band:
     * Dark (near-AMOLED obsidian), Neutral (balanced deep jewel), Light (vivid lifted mid-tone).
     */
    public static int backdropOverlay(
            int themeBackground,
            ThemePaletteGenerator.Style style,
            double sampledMaxLuminance,
            AppearanceProfiles.ResolvedAppearanceConfig config
    ) {
        int bg = themeBackground | 0xFF000000;
        if (config != null && config.amoled()) return 0xFF000000;
        // A translucent contrast veil can fall below 7:1 over white album art.
        if (config != null && config.opaqueThemeBackground()) return config.surface(bg);

        ThemePaletteGenerator.Style resolved = style == null ? ThemePaletteGenerator.Style.NEUTRAL : style;
        double bgLum = ThemeContrast.luminance(bg);
        double minAlpha;
        double maxAlpha;
        double maxCompositedLum;
        switch (resolved) {
            case DARK -> {
                minAlpha = 0.88;
                maxAlpha = 0.97;
                maxCompositedLum = 0.022;
            }
            case LIGHT -> {
                minAlpha = 0.84;
                maxAlpha = 0.94;
                maxCompositedLum = 0.152;
            }
            default -> {
                minAlpha = 0.76;
                maxAlpha = 0.94;
                maxCompositedLum = 0.072;
            }
        }

        double alpha = minAlpha;
        double sample = Math.max(0.0, Math.min(1.0, sampledMaxLuminance));
        if (sample > maxCompositedLum && sample > bgLum + 1e-4) {
            double needed = (sample - maxCompositedLum) / (sample - bgLum);
            alpha = Math.max(alpha, Math.min(maxAlpha, needed));
        }
        int outAlpha = Math.max(0, Math.min(255, (int) Math.round(alpha * 255.0)));
        return (outAlpha << 24) | (bg & 0x00FFFFFF);
    }

    /** Keep the live brightness sample's alpha and cap both stops over white artwork. */
    static int[] artworkVeil(int overlay, int secondary, boolean auto,
                             AppearanceProfiles.ResolvedAppearanceConfig config) {
        if (!auto || !config.glassEnabled() || config.classic() || !config.artworkGradients()
                || config.opaqueThemeBackground()) return new int[]{overlay, overlay};
        int start = overlay | 0xff000000;
        int end = ThemeContrast.blend(start, secondary | 0xff000000, .74f);
        int alpha = overlay >>> 24;
        int[] stops = {start, end};
        for (int i=0; i<stops.length; i++) {
            int shade = ThemeContrast.scrimAlpha(stops[i], 0, 4.7);
            stops[i] = ThemeContrast.over(shade << 24, stops[i]);
            alpha = ThemeContrast.readableScrim(0xffffffff, stops[i], 0, alpha, 4.7);
        }
        for (int i=0; i<stops.length; i++) stops[i] = (alpha << 24) | (stops[i] & 0xffffff);
        return stops;
    }

    private AnimatedThemePalette() {}
}
