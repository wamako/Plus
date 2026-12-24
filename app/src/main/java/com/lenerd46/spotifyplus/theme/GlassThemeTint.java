package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;

/**
 * Computes song-tinted Liquid Glass fill, scrim alpha, sheen gradient, and specular rim colors
 * for floating chrome pills (Mini-Player and Bottom Navigation dock) and glass cards.
 * Guarantees crisp {@code #FFFFFF} readability across Balanced, Quality, Performance,
 * High Contrast, AMOLED, and Reduced Transparency configurations.
 */
public final class GlassThemeTint {
    public record Resolved(
            int baseColor,
            int scrimAlpha,
            int[] sheenColors,
            int[] strokeColors,
            int sheenContrastOverlay
    ) {
        /** Computes the worst-case opaque composited color behind white foreground text/icons. */
        public int compositedOver(int backdropColor) {
            int overBase = ThemeContrast.over((scrimAlpha << 24) | (baseColor & 0x00FFFFFF), backdropColor);
            return ThemeContrast.over(sheenContrastOverlay, overBase);
        }
    }

    private GlassThemeTint() {}

    /**
     * Resolves Liquid Glass colors for a floating pill or glass surface.
     *
     * @param config          Active appearance configuration (preset, accessibility flags, alpha budgets)
     * @param themeActive     Whether Custom or Auto Theme is active
     * @param themeSurface    Active theme elevated surface color (opaque ARGB)
     * @param themeHighlight  Active theme surface highlight color (opaque ARGB)
     * @param themeAccent     Active theme accent color (opaque ARGB)
     * @param backdropColor   Brightest sampled backdrop color behind the glass surface (opaque ARGB)
     */
    public static Resolved resolve(
            AppearanceProfiles.ResolvedAppearanceConfig config,
            boolean themeActive,
            int themeSurface,
            int themeHighlight,
            int themeAccent,
            int backdropColor
    ) {
        double minContrast = config.highContrast() ? 7.0 : 4.5;
        int strokeAlpha = config.strokeAlpha();

        if (!themeActive) {
            int neutralBase = config.flatGlassBase();
            int tint = (config.highContrast() || config.amoled() || config.reducedTransparency()) ? 0 : config.tintAlpha();
            int[] sheen = config.preset() == AppearanceProfiles.Preset.PERFORMANCE
                    ? new int[]{argb(tint, 0xC4B5FD), argb(tint, 0xC4B5FD)}
                    : new int[]{argb(tint, 0xC4B5FD), argb(tint / 2, 0xE4F6FA), argb(tint, 0x7CE6AB)};
            int[] stroke = new int[]{
                    argb(strokeAlpha, 0xFFFFFF),
                    argb(config.highContrast() ? strokeAlpha : 0x15, 0xFFFFFF),
                    argb(config.highContrast() ? strokeAlpha : 0x55, 0xFFFFFF)
            };
            int sheenOverlay = config.glassTintForContrast();
            int alpha = config.reducedTransparency()
                    ? 255
                    : ThemeContrast.readableScrim(backdropColor, neutralBase, sheenOverlay, config.scrimAlpha(), minContrast);
            return new Resolved(neutralBase, alpha, sheen, stroke, sheenOverlay);
        }

        int opaqueSurface = themeSurface | 0xFF000000;
        int opaqueHighlight = themeHighlight | 0xFF000000;
        int opaqueAccent = themeAccent | 0xFF000000;

        // Luminous jewel-toned glass base; in AMOLED mode keep deep obsidian while retaining the song hue.
        int glassBase;
        if (config.amoled()) {
            glassBase = ThemeContrast.blend(0xFF000000, opaqueHighlight, config.highContrast() ? 0.30f : 0.48f) | 0xFF000000;
        } else {
            glassBase = ThemeContrast.blend(opaqueSurface, opaqueHighlight, 0.35f) | 0xFF000000;
        }
        glassBase = ensureWhiteContrast(glassBase, minContrast);

        // Specular sheen gradient: song-hue-tinted luminous glass reflection (disabled for High Contrast / Reduced Transparency / AMOLED).
        int sheenAlpha = (config.highContrast() || config.amoled() || config.reducedTransparency())
                ? 0
                : Math.max(20, Math.min(72, Math.round(config.tintAlpha() * 0.78f)));

        int topSheenRgb = ThemeContrast.blend(opaqueAccent, 0xFFFFFFFF, 0.45f) & 0x00FFFFFF;
        int midSheenRgb = ThemeContrast.blend(opaqueHighlight, 0xFFFFFFFF, 0.25f) & 0x00FFFFFF;
        int botSheenRgb = ThemeContrast.blend(opaqueAccent, opaqueHighlight, 0.35f) & 0x00FFFFFF;
        int[] sheen = config.preset() == AppearanceProfiles.Preset.PERFORMANCE
                ? new int[]{argb(sheenAlpha, topSheenRgb), argb(sheenAlpha / 2, botSheenRgb)}
                : new int[]{argb(sheenAlpha, topSheenRgb), argb(sheenAlpha / 2, midSheenRgb), argb(Math.round(sheenAlpha * 0.85f), botSheenRgb)};

        int sheenContrastOverlay = sheenAlpha == 0 ? 0 : argb(sheenAlpha, topSheenRgb);

        // Specular rim border: subtle hue-tinted Liquid Glass rim (bright crisp edge in High Contrast).
        int rimTopRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.30f) & 0x00FFFFFF);
        int rimMidRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.55f) & 0x00FFFFFF);
        int rimBotRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.42f) & 0x00FFFFFF);
        int[] stroke = new int[]{
                argb(strokeAlpha, rimTopRgb),
                argb(config.highContrast() ? strokeAlpha : Math.max(0x22, strokeAlpha / 4), rimMidRgb),
                argb(config.highContrast() ? strokeAlpha : Math.max(0x5A, Math.round(strokeAlpha * 0.65f)), rimBotRgb)
        };

        // Translucency vs solid fallback:
        // - Reduced Transparency -> opaque (255) jewel-toned pill surface
        // - Performance / blur disabled -> higher-opacity (floor 216) song-tinted pill surface
        // - Balanced / Quality Liquid Glass -> translucent frosted tint (floor 146..scrimAlpha), raised only if needed for >=4.5:1
        int scrimAlpha;
        if (config.reducedTransparency()) {
            scrimAlpha = 255;
        } else {
            int floor = !config.captureEnabled()
                    ? Math.max(216, config.scrimAlpha())
                    : Math.max(146, Math.min(208, config.scrimAlpha() + 52));
            scrimAlpha = ThemeContrast.readableScrim(backdropColor, glassBase, sheenContrastOverlay, floor, minContrast);
        }

        return new Resolved(glassBase, scrimAlpha, sheen, stroke, sheenContrastOverlay);
    }

    /** Returns true if {@code original} is a neutral dark-charcoal translucent pill fill ({@code #101010..#3A3A3A}, alpha {@code 0x88..0xFE}). */
    public static boolean isNativeTranslucentPill(int original) {
        int alpha = original >>> 24;
        if (alpha < 0x88 || alpha == 0xFF) return false;
        int r = (original >>> 16) & 255;
        int g = (original >>> 8) & 255;
        int b = original & 255;
        if (r < 0x10 || r > 0x3A || g < 0x10 || g > 0x3A || b < 0x10 || b > 0x3A) return false;
        return Math.abs(r - g) <= 5 && Math.abs(g - b) <= 5 && Math.abs(r - b) <= 5;
    }

    /**
     * Recolors Spotify's native Compose/View translucent dark-charcoal floating pill fills
     * (e.g., {@code 0xCC1F1F1F}, {@code 0xD9282828}) with the active song's jewel surface while
     * preserving translucency (or upgrading to opaque when Reduced Transparency is on).
     * Returns {@code original} unchanged if the input is not a neutral dark-charcoal pill surface.
     */
    public static int tintNativeTranslucentPill(int original, int themeSurface, boolean reducedTransparency) {
        if (!isNativeTranslucentPill(original)) return original;
        int alpha = original >>> 24;
        int safeSurface = ensureWhiteContrast(themeSurface | 0xFF000000, 4.5);
        int outAlpha = reducedTransparency ? 0xFF : Math.max(alpha, 0xB8);
        return (outAlpha << 24) | (safeSurface & 0x00FFFFFF);
    }

    private static int ensureWhiteContrast(int color, double minContrast) {
        if (ThemeContrast.ratio(0xFFFFFFFF, color) >= minContrast) return color;
        int scrim = ThemeContrast.scrimAlpha(color, 0, minContrast);
        return ThemeContrast.blend(color, 0xFF000000, scrim / 255f) | 0xFF000000;
    }

    private static int argb(int alpha, int rgb) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (rgb & 0x00FFFFFF);
    }
}
