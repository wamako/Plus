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

    /** Coordinated slate/emerald fallback colors used only when no Custom/Auto Theme is active. */
    public static final int FALLBACK_ACCENT = 0xFF1ED760;
    public static final int FALLBACK_SLATE = 0xFF7FA9C4;
    private static final int FALLBACK_SHEEN_SLATE = 0xB8D4E3;

    private GlassThemeTint() {}

    /** The background carries the dominant artwork hue, the surface its supporting hue. */
    public static int artworkSurface(AppearanceProfiles.ResolvedAppearanceConfig config,
                                     int background, int surface) {
        if (!config.glassEnabled() || config.classic() || config.paletteModified()) return surface;
        return ThemeContrast.blend(surface | 0xff000000, background | 0xff000000, .64f);
    }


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
            int neutralBase = styledSurface(config, config.flatGlassBase(), FALLBACK_ACCENT);
            int tint = (config.highContrast() || config.amoled() || config.reducedTransparency()) ? 0 : config.tintAlpha();
            int[] sheen = config.preset() == AppearanceProfiles.Preset.PERFORMANCE
                    ? new int[]{argb(tint, FALLBACK_SHEEN_SLATE), argb(tint, FALLBACK_SHEEN_SLATE)}
                    : new int[]{argb(tint, FALLBACK_SHEEN_SLATE), argb(tint / 2, 0xE4F6FA), argb(tint, 0x7CE6AB)};
            int[] stroke = new int[]{
                    argb(strokeAlpha, 0xFFFFFF),
                    argb(config.highContrast() ? strokeAlpha : 0x15, 0xFFFFFF),
                    argb(config.highContrast() ? strokeAlpha : 0x55, 0xFFFFFF)
            };
            int sheenOverlay = tint == 0 ? 0 : argb(tint, 0xffffff);
            int shade = ThemeContrast.readableScrim(neutralBase, 0xff000000, sheenOverlay, 0, minContrast + .1);
            neutralBase = ThemeContrast.over(shade << 24, neutralBase);
            int alpha = config.reducedTransparency()
                    ? 255
                    : ThemeContrast.readableScrim(backdropColor, neutralBase, sheenOverlay, config.scrimAlpha(), minContrast);
            return new Resolved(neutralBase, alpha, sheen, stroke, sheenOverlay);
        }

        int opaqueSurface = themeSurface | 0xFF000000;
        int opaqueHighlight = themeHighlight | 0xFF000000;
        int opaqueAccent = themeAccent | 0xFF000000;
        opaqueSurface = styledSurface(config,opaqueSurface,opaqueAccent);
        opaqueHighlight = styledSurface(config,opaqueHighlight,opaqueAccent);

        // Luminous jewel-toned glass base preserving the full Dark < Neutral < Light separation.
        // In translucent frosted mode (blur active, Reduced Transparency off), cap only near the upper
        // Light ceiling (Y <= 0.124 normal, 0.062 High Contrast) so Dark pills stay deep obsidian, Neutral
        // stays rich jewel-toned, and Light pills stay visibly lifted AND frosted translucent with >= 4.5:1 #FFFFFF.
        int glassBase;
        if (config.amoled()) {
            glassBase = ThemeContrast.blend(0xFF000000, opaqueHighlight, config.highContrast() ? 0.30f : 0.48f) | 0xFF000000;
        } else if (!config.reducedTransparency() && config.captureEnabled()) {
            glassBase = ThemeContrast.blend(opaqueSurface, opaqueHighlight, 0.15f) | 0xFF000000;
            double ceiling = config.highContrast() ? 0.062 : 0.124;
            glassBase = capLuminance(glassBase, ceiling);
        } else {
            glassBase = ThemeContrast.blend(opaqueSurface, opaqueHighlight, 0.30f) | 0xFF000000;
        }
        glassBase = ensureWhiteContrast(glassBase, minContrast);

        // Specular sheen gradient: subtle song-hue-tinted luminous glass reflection (keeps Light frosted, never washed out).
        int sheenAlpha = (config.highContrast() || config.amoled() || config.reducedTransparency())
                ? 0
                : Math.max(10, Math.min(18, Math.round(config.tintAlpha() * 0.28f)));

        int topSheenRgb = ThemeContrast.blend(opaqueAccent, 0xFFFFFFFF, 0.42f) & 0x00FFFFFF;
        int midSheenRgb = ThemeContrast.blend(opaqueHighlight, 0xFFFFFFFF, 0.22f) & 0x00FFFFFF;
        int botSheenRgb = ThemeContrast.blend(opaqueAccent, opaqueHighlight, 0.35f) & 0x00FFFFFF;
        int[] sheen = config.preset() == AppearanceProfiles.Preset.PERFORMANCE
                ? new int[]{argb(sheenAlpha, topSheenRgb), argb(sheenAlpha / 2, botSheenRgb)}
                : new int[]{argb(sheenAlpha, topSheenRgb), argb(sheenAlpha / 2, midSheenRgb), argb(Math.round(sheenAlpha * 0.80f), botSheenRgb)};

        int sheenContrastOverlay = sheenAlpha == 0 ? 0 : argb(sheenAlpha, 0xffffff);
        // A bright tint can already use the entire contrast budget before the sheen.
        int shade = ThemeContrast.readableScrim(glassBase, 0xff000000, sheenContrastOverlay, 0, minContrast + .1);
        glassBase = ThemeContrast.over(shade << 24, glassBase);

        // Specular rim border: subtle hue-tinted Liquid Glass rim (bright crisp edge in High Contrast).
        int rimTopRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.30f) & 0x00FFFFFF);
        int rimMidRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.55f) & 0x00FFFFFF);
        int rimBotRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, opaqueAccent, 0.42f) & 0x00FFFFFF);
        int[] stroke = new int[]{
                argb(strokeAlpha, rimTopRgb),
                argb(config.highContrast() ? strokeAlpha : Math.max(0x22, strokeAlpha / 4), rimMidRgb),
                argb(config.highContrast() ? strokeAlpha : Math.round(strokeAlpha * 0.65f), rimBotRgb)
        };

        if (!config.classic() && !config.paletteModified()) {
            // Alternate a specular glint and a quiet edge without adding another draw pass.
            stroke = new int[]{argb(strokeAlpha, rimTopRgb), argb(strokeAlpha / 5, opaqueHighlight),
                    argb(strokeAlpha / 2, opaqueAccent), argb(strokeAlpha / 6, opaqueHighlight),
                    argb(strokeAlpha * 3 / 4, rimBotRgb)};
        }

        // Translucency vs solid fallback:
        // - Reduced Transparency -> opaque (255) jewel-toned pill surface
        // - Performance / blur disabled -> higher-opacity (floor 216) song-tinted pill surface
        // - Balanced / Quality Liquid Glass -> consistent frosted translucency across Dark, Neutral, AND Light
        //   with additional shading for text contrast. Never lower a requested opacity.
        int scrimAlpha;
        if (config.reducedTransparency()) {
            scrimAlpha = 255;
        } else {
            int floor = !config.captureEnabled()
                    ? Math.max(216, config.scrimAlpha())
                    : Math.max(config.scrimAlpha(), Math.min(176, config.scrimAlpha() + 46));
            if (config.classic()) floor = Math.max(136, floor);
            scrimAlpha = ThemeContrast.readableScrim(backdropColor, glassBase, sheenContrastOverlay, floor, minContrast);
        }

        return new Resolved(glassBase, scrimAlpha, sheen, stroke, sheenContrastOverlay);
    }

    /**
     * Resolves a uniform, cohesive jewel-tinted card surface for Settings rows and Theme cards
     * (never subject to 6-surface backdrop-capture LRU eviction differences between sibling cards).
     */
    public static Resolved resolveCard(
            AppearanceProfiles.ResolvedAppearanceConfig config,
            boolean themeActive,
            int themeSurface,
            int themeHighlight,
            int themeAccent
    ) {
        double minContrast = config.highContrast() ? 7.0 : 4.5;
        int cardBase;
        if (!themeActive) {
            cardBase = styledSurface(config, config.surface(0xFF202B27) | 0xFF000000, FALLBACK_ACCENT);
        } else if (config.amoled()) {
            cardBase = ThemeContrast.blend(0xFF000000, themeHighlight | 0xFF000000, config.highContrast() ? 0.35f : 0.52f) | 0xFF000000;
        } else {
            cardBase = styledSurface(config,themeSurface | 0xff000000,themeAccent | 0xff000000);
        }

        int sheenAlpha = (config.highContrast() || config.amoled() || config.reducedTransparency() || !config.glassEnabled())
                ? 0 : 16;
        int accentRgb = (themeActive ? themeAccent : FALLBACK_ACCENT) & 0x00FFFFFF;
        int topSheen = ThemeContrast.blend(accentRgb | 0xFF000000, 0xFFFFFFFF, 0.50f) & 0x00FFFFFF;
        int[] sheen = new int[]{argb(sheenAlpha, topSheen), argb(0, topSheen), argb(sheenAlpha / 2, accentRgb)};

        int rimAlpha = config.highContrast() ? 0xAA : switch (config.style()) {
            case CRYSTAL -> 0x88;
            case FROSTED -> 0x24;
            case ARTWORK -> 0x66;
            default -> 0x34;
        };
        int rimRgb = config.highContrast() ? 0xFFFFFF : (ThemeContrast.blend(0xFFFFFFFF, accentRgb | 0xFF000000, 0.35f) & 0x00FFFFFF);
        int[] stroke = new int[]{argb(rimAlpha, rimRgb), argb(rimAlpha / 2, rimRgb), argb(rimAlpha, rimRgb)};
        int overlay = sheenAlpha == 0 ? 0 : argb(sheenAlpha, 0xffffff);
        int shade = ThemeContrast.readableScrim(cardBase, 0xff000000, overlay, 0, minContrast + .1);
        cardBase = ThemeContrast.over(shade << 24, cardBase);
        return new Resolved(cardBase, 255, sheen, stroke, overlay);
    }

    private static int styledSurface(AppearanceProfiles.ResolvedAppearanceConfig config, int color, int accent) {
        if (config.amoled() || config.highContrast()) return color;
        return switch (config.style()) {
            case CRYSTAL -> ThemeContrast.blend(color,0xff070e18,.44f);
            case FROSTED -> ThemeContrast.blend(color,0xff858392,.48f);
            case ARTWORK -> ThemeContrast.blend(color,accent,.50f);
            default -> color;
        };
    }

    /** Subtle hue-tinted border color for settings inputs/dividers matching the active surface. */
    public static int subtleBorder(int surface, int accent, boolean highContrast) {
        int base = surface | 0xFF000000;
        if (highContrast) return ThemeContrast.ensure(0xFFCCCCCC, base, 0xFFFFFFFF, 4.5);
        int tinted = ThemeContrast.blend(base, ThemeContrast.blend(accent | 0xFF000000, 0xFFFFFFFF, 0.45f), 0.24f) | 0xFF000000;
        return ThemeContrast.ensure(tinted, base, 0xFFFFFFFF, 1.45);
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
        int safeSurface = ensureWhiteContrast(
                reducedTransparency ? (themeSurface | 0xFF000000) : capLuminance(themeSurface | 0xFF000000, 0.165),
                4.5
        );
        int outAlpha = reducedTransparency ? 0xFF : Math.min(0xD4, Math.max(alpha, 0xA8));
        return (outAlpha << 24) | (safeSurface & 0x00FFFFFF);
    }

    /**
     * Style- and artwork-aware translucent pill tint shared by API-2 Compose surfaces so Compose pills
     * follow the same dominant artwork surface, Glass style, and accessibility policy as native glass.
     */
    public static int tintNativeTranslucentPill(
            int original,
            AppearanceProfiles.ResolvedAppearanceConfig config,
            boolean artworkGlassActive,
            int themeBackground,
            int themeSurface,
            int themeAccent
    ) {
        if (!isNativeTranslucentPill(original)) return original;
        if (config == null) return tintNativeTranslucentPill(original, themeSurface, false);
        int base = config.glassEnabled() && artworkGlassActive
                ? artworkSurface(config, themeBackground, themeSurface)
                : (themeSurface | 0xFF000000);
        if (config.amoled()) {
            base = ThemeContrast.blend(0xFF000000, base | 0xFF000000, config.highContrast() ? 0.30f : 0.48f) | 0xFF000000;
        } else if (config.glassEnabled()) {
            base = styledSurface(config, base, themeAccent | 0xFF000000);
        }
        double minContrast = config.highContrast() ? 7.0 : 4.5;
        int safeSurface = ensureWhiteContrast(
                config.reducedTransparency()
                        ? (base | 0xFF000000)
                        : capLuminance(base | 0xFF000000, config.highContrast() ? 0.08 : 0.165),
                minContrast
        );
        int alpha = original >>> 24;
        int outAlpha;
        if (config.reducedTransparency()) {
            outAlpha = 0xFF;
        } else if (config.highContrast()) {
            outAlpha = Math.max(0xD4, Math.min(0xFF, config.glassEnabled() ? config.scrimAlpha() : alpha));
        } else if (config.glassEnabled() && !config.classic()) {
            outAlpha = switch (config.style()) {
                case CRYSTAL -> Math.min(0xB8, Math.max(alpha, 0x98));
                case FROSTED -> Math.min(0xE2, Math.max(alpha, 0xC4));
                case ARTWORK -> Math.min(0xDC, Math.max(alpha, 0xBA));
                default -> Math.min(0xD4, Math.max(alpha, 0xA8));
            };
        } else {
            outAlpha = Math.min(0xD4, Math.max(alpha, 0xA8));
        }
        // Bound the final composited pixel, including artwork behind the pill.
        outAlpha = ThemeContrast.readableScrim(0xffffffff, safeSurface, 0, outAlpha, minContrast);
        return (outAlpha << 24) | (safeSurface & 0x00FFFFFF);
    }

    private static int capLuminance(int color, double maxLum) {
        if (ThemeContrast.luminance(color) <= maxLum) return color;
        for (int step = 1; step <= 100; step++) {
            int candidate = ThemeContrast.blend(color, 0xFF000000, step / 100f) | 0xFF000000;
            if (ThemeContrast.luminance(candidate) <= maxLum) return candidate;
        }
        return 0xFF121212;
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
