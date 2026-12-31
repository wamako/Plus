package com.lenerd46.spotifyplus.theme;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates rich dark-tinted artwork palettes with crisp white primary text and verified WCAG
 * contrast across Dark, Neutral, and Light modes. Shared by both native and API-2 theme hooks.
 */
public final class ThemePaletteGenerator {
    public static final int WHITE = 0xFFFFFFFF;
    public static final int NEAR_BLACK = 0xFF0A0C0E;
    public static final int DEFAULT_SEED = 0xFF1ED760;

    /** Derives a readable foreground (#0A0C0E or #FFFFFF, falling back to bestText) for an accent fill. */
    public static int readableOnAccent(int accent) {
        int fill = accent | 0xff000000;
        int text = ThemeContrast.ratio(NEAR_BLACK, fill) >= ThemeContrast.ratio(WHITE, fill)
                ? NEAR_BLACK : WHITE;
        return ThemeContrast.ratio(text, fill) >= 4.5 ? text : ThemeContrast.bestText(fill);
    }

    /** Ensures unpinned onAccent always matches canonical readableOnAccent(accent) when Auto is off or has no artwork. */
    public static void ensureUnpinnedOnAccent(Map<String, Integer> colors, boolean onAccentPinned) {
        if (onAccentPinned || colors == null) return;
        Integer accent = colors.get("accent");
        if (accent == null) return;
        colors.put("onAccent", readableOnAccent(accent));
    }

    /** Apply pins last and keep unpinned text readable after an artwork change. */
    public static void mergeOverrides(Map<String, Integer> colors, Map<String, Integer> pins) {
        colors.putAll(pins);
        if (pins.containsKey("accent") && !pins.containsKey("onAccent")) {
            colors.put("onAccent", readableOnAccent(pins.get("accent")));
        }
    }

    public static final List<String> API2_ROLES = List.of(
            "background", "backgroundHighlight", "backgroundPress",
            "surface", "surfaceHighlight", "surfacePress", "frame",
            "text", "textSubdued", "essential", "essentialSubdued",
            "accent", "accentHighlight", "accentPress", "accentText", "onAccent",
            "decorative", "negative", "warning", "positive", "announcement", "onArtwork"
    );

    public enum Style {
        DARK("dark"),
        NEUTRAL("neutral"),
        LIGHT("light");

        private final String id;

        Style(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Style parse(String raw) {
            if (raw == null) return NEUTRAL;
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Style style : values()) {
                if (style.id.equals(normalized)) return style;
            }
            return NEUTRAL;
        }
    }

    public record LegacySlots(
            int background,
            int backgroundHighlight,
            int backgroundPress,
            int surface,
            int surfaceHighlight,
            int surfacePress,
            int tinted,
            int tintedHighlight,
            int tintedPress,
            int text,
            int textSubdued,
            int accent,
            int accentHighlight,
            int accentPress,
            int announcement,
            int decorative,
            int decorativeSubdued,
            int negative,
            int warning,
            int positive,
            int scrim,
            int onAccent
    ) {}

    private ThemePaletteGenerator() {}

    /** Rich dark default colors (replacing the legacy light-lavender default). */
    public static Map<String, Integer> defaultDarkColors() {
        return generate(DEFAULT_SEED, Style.DARK);
    }

    /**
     * Generates all 22 API-2 role colors for the given artwork/seed color and style.
     * Primary text and icons remain crisp white; backgrounds stay dark-tinted and hue-faithful.
     */
    public static Map<String, Integer> generate(int seedColor, Style style) {
        return generate(ArtworkColorExtractor.Swatches.single(seedColor), style);
    }

    public static Map<String, Integer> generate(ArtworkColorExtractor.Swatches artwork, Style style) {
        Style resolved = style == null ? Style.NEUTRAL : style;
        int seedColor = artwork.dominant();
        float[] supporting = rgbToHsl(artwork.secondary());
        float[] vibrant = rgbToHsl(artwork.vibrant());
        int opaqueSeed = seedColor | 0xFF000000;
        float[] hsl = rgbToHsl(opaqueSeed);
        float hue = hsl[0];
        float seedSat = hsl[1];
        boolean chromatic = seedSat >= 0.08f;
        float tint = chromatic ? clamp((seedSat - 0.06f) / 0.16f, 0.15f, 1f) : 0f;
        // Jewel-tone chroma boost curve so chromatic covers stay rich and vivid instead of dusty slate/olive gray.
        float boosted = chromatic ? (float) Math.pow(seedSat, 0.45) : 0f;

        float bgSat;
        float cardSat;
        double bgLum, bgHiLum, bgPressLum, frameLum;
        double surfLum, surfHiLum, surfPressLum;
        double maxSurfaceLum;
        double primaryMinRatio;

        switch (resolved) {
            case DARK -> {
                // Near-AMOLED obsidian tint (bg Y = 0.008–0.016, cards Y = 0.024–0.037), crisp #FFFFFF >= 12:1 on cards.
                bgSat = chromatic ? clamp(Math.max(boosted * 0.82f, 0.56f), 0.56f, 0.78f) * tint : 0f;
                cardSat = chromatic ? clamp(Math.max(boosted * 0.96f, 0.70f), 0.70f, 0.90f) * tint : 0f;
                bgLum = 0.012;
                bgHiLum = 0.028;
                bgPressLum = 0.006;
                frameLum = 0.019;
                surfLum = 0.030;
                surfHiLum = 0.036;
                surfPressLum = 0.022;
                maxSurfaceLum = 0.0368; // CR(#FFFFFF) >= 12.1:1
                primaryMinRatio = 12.0;
            }
            case LIGHT -> {
                // Vivid lifted mid-tone pushed up to the 4.5:1 #FFFFFF ceiling (bg Y = 0.115–0.135, cards Y = 0.152–0.178).
                bgSat = chromatic ? clamp(Math.max(boosted * 1.14f, 0.92f), 0.90f, 1.00f) * tint : 0f;
                cardSat = chromatic ? clamp(Math.max(boosted * 1.20f, 0.96f), 0.94f, 1.00f) * tint : 0f;
                bgLum = 0.128;
                bgHiLum = 0.158;
                bgPressLum = 0.104;
                frameLum = 0.144;
                surfLum = 0.164;
                surfHiLum = 0.178;
                surfPressLum = 0.140;
                maxSurfaceLum = 0.181; // CR(#FFFFFF) >= 4.54:1
                primaryMinRatio = 4.5;
            }
            default -> {
                // NEUTRAL: balanced deep jewel tone (bg Y = 0.045–0.060, cards Y = 0.075–0.098), crisp #FFFFFF >= 7:1.
                bgSat = chromatic ? clamp(Math.max(boosted * 1.06f, 0.86f), 0.84f, 0.98f) * tint : 0f;
                cardSat = chromatic ? clamp(Math.max(boosted * 1.12f, 0.92f), 0.90f, 1.00f) * tint : 0f;
                bgLum = 0.052;
                bgHiLum = 0.079;
                bgPressLum = 0.038;
                frameLum = 0.066;
                surfLum = 0.084;
                surfHiLum = 0.096;
                surfPressLum = 0.068;
                maxSurfaceLum = 0.098; // CR(#FFFFFF) >= 7.09:1
                primaryMinRatio = 7.0;
            }
        }

        int background = colorAtLuminance(hue, bgSat, bgLum, maxSurfaceLum, primaryMinRatio);
        int backgroundHighlight = colorAtLuminance(hue, cardSat, bgHiLum, maxSurfaceLum, primaryMinRatio);
        int backgroundPress = colorAtLuminance(hue, bgSat, bgPressLum, maxSurfaceLum, primaryMinRatio);
        int frame = colorAtLuminance(hue, cardSat, frameLum, maxSurfaceLum, primaryMinRatio);
        float supportingSat = artwork.secondary() == seedColor ? cardSat
                : Math.min(cardSat, (float) Math.sqrt(supporting[1]));
        int surface = colorAtLuminance(supporting[0], supportingSat, surfLum, maxSurfaceLum, primaryMinRatio);
        int surfaceHighlight = colorAtLuminance(supporting[0], supportingSat, surfHiLum, maxSurfaceLum, primaryMinRatio);
        int surfacePress = colorAtLuminance(supporting[0], supportingSat, surfPressLum, maxSurfaceLum, primaryMinRatio);

        int text = WHITE;
        int essential = WHITE;

        // Secondary text & icons: crisp hue-tinted near-white on Light (Y >= 0.85+) so card surfaces never clamp down;
        // guaranteed >= 4.5:1 on background & surface (>= 4.5:1 on Dark/Neutral highlight cards, >= 3.8:1 on Light highlight cards).
        float subduedSat = chromatic
                ? clamp(cardSat * (resolved == Style.LIGHT ? 0.14f : 0.24f), 0.06f, resolved == Style.LIGHT ? 0.14f : 0.22f)
                : 0f;
        int subduedBase = hslToRgb(hue, subduedSat, resolved == Style.LIGHT ? 0.95f : 0.84f);
        int iconSubduedBase = hslToRgb(hue, subduedSat, resolved == Style.LIGHT ? 0.94f : 0.80f);

        int worstPrimarySurface = resolved == Style.LIGHT ? surface : surfaceHighlight;
        int textSubdued = ensureOnMultiple(subduedBase, new int[]{background, surface, worstPrimarySurface}, 4.55);
        int essentialSubdued = ensureOnMultiple(iconSubduedBase, new int[]{background, surface, worstPrimarySurface}, 4.55);
        if (resolved == Style.LIGHT) {
            textSubdued = ThemeContrast.ensure(textSubdued, surfaceHighlight, WHITE, 3.85);
            essentialSubdued = ThemeContrast.ensure(essentialSubdued, surfaceHighlight, WHITE, 3.85);
        }

        // Accent: punchy, jewel-saturated pop for active filter chips ("All"), Play buttons, and mini-player checkmarks.
        boolean accentChromatic = vibrant[1] >= 0.08f;
        int accent;
        if (accentChromatic) {
            float accentSat = clamp(Math.max((float) Math.pow(vibrant[1], 0.45) * 1.15f, 0.88f), 0.85f, 1.00f);
            double accentTargetLum = resolved == Style.LIGHT ? 0.58 : 0.50;
            accent = colorAtLuminanceUnbounded(vibrant[0], accentSat, accentTargetLum);
            accent = ThemeContrast.ensure(accent, surface, WHITE, 3.4);
        } else {
            accent = 0xFFEFF3F6;
        }
        int onAccent = ThemeContrast.ratio(NEAR_BLACK, accent) >= ThemeContrast.ratio(WHITE, accent)
                ? NEAR_BLACK : WHITE;
        int accentHighlight = ThemeContrast.blend(accent, WHITE, 0.14f) | 0xFF000000;
        int accentPress = ThemeContrast.blend(accent, NEAR_BLACK, 0.18f) | 0xFF000000;
        int accentText = ensureOnMultiple(
                accentChromatic ? ThemeContrast.blend(accent, WHITE, resolved == Style.LIGHT ? 0.38f : 0.14f) | 0xFF000000 : WHITE,
                new int[]{background, surface},
                4.55
        );

        int decorative = colorAtLuminanceUnbounded(supporting[0], supportingSat * 0.65f, resolved == Style.LIGHT ? 0.36 : 0.24);
        int negative = ensureOnMultiple(0xFFFF7A88, new int[]{background, surface}, 4.5);
        int warning = ensureOnMultiple(0xFFFFBD4A, new int[]{background, surface}, 4.5);
        int positive = ensureOnMultiple(0xFF47E680, new int[]{background, surface}, 4.5);
        int announcement = ensureOnMultiple(0xFF7CB8FF, new int[]{background, surface}, 4.5);

        Map<String, Integer> colors = new LinkedHashMap<>();
        colors.put("background", background);
        colors.put("backgroundHighlight", backgroundHighlight);
        colors.put("backgroundPress", backgroundPress);
        colors.put("surface", surface);
        colors.put("surfaceHighlight", surfaceHighlight);
        colors.put("surfacePress", surfacePress);
        colors.put("frame", frame);
        colors.put("text", text);
        colors.put("textSubdued", textSubdued);
        colors.put("essential", essential);
        colors.put("essentialSubdued", essentialSubdued);
        colors.put("accent", accent);
        colors.put("accentHighlight", accentHighlight);
        colors.put("accentPress", accentPress);
        colors.put("accentText", accentText);
        colors.put("onAccent", onAccent);
        colors.put("decorative", decorative);
        colors.put("negative", negative);
        colors.put("warning", warning);
        colors.put("positive", positive);
        colors.put("announcement", announcement);
        colors.put("onArtwork", WHITE);
        return Collections.unmodifiableMap(colors);
    }

    /** Generates the 22 legacy ThemeHook slots from the exact same canonical palette. */
    public static LegacySlots generateLegacy(int seedColor, Style style) {
        Style resolved = style == null ? Style.NEUTRAL : style;
        Map<String, Integer> colors = generate(seedColor, resolved);
        return toLegacySlots(colors, resolved);
    }

    /** Maps a canonical 22-role API-2 color map to the 22 legacy ThemeHook slots. */
    public static LegacySlots toLegacySlots(Map<String, Integer> colors, Style style) {
        int bg = colors.getOrDefault("background", 0xFF121212) | 0xFF000000;
        int bgHi = colors.getOrDefault("backgroundHighlight", 0xFF1C1C1C) | 0xFF000000;
        int bgPress = colors.getOrDefault("backgroundPress", 0xFF0A0A0A) | 0xFF000000;
        int surf = colors.getOrDefault("surface", 0xFF1F1F1F) | 0xFF000000;
        int surfHi = colors.getOrDefault("surfaceHighlight", 0xFF2B2B2B) | 0xFF000000;
        int surfPress = colors.getOrDefault("surfacePress", 0xFF181818) | 0xFF000000;
        int text = colors.getOrDefault("text", WHITE) | 0xFF000000;
        int textSubdued = colors.getOrDefault("textSubdued", 0xFFD4D4D4) | 0xFF000000;
        int accent = colors.getOrDefault("accent", DEFAULT_SEED) | 0xFF000000;
        int accentHi = colors.getOrDefault("accentHighlight", 0xFF3BE477) | 0xFF000000;
        int accentPress = colors.getOrDefault("accentPress", 0xFF1ABC54) | 0xFF000000;
        int onAccent = colors.getOrDefault("onAccent", NEAR_BLACK) | 0xFF000000;
        int announcement = colors.getOrDefault("announcement", 0xFF7CB8FF) | 0xFF000000;
        int decorative = colors.getOrDefault("essential", WHITE) | 0xFF000000;
        int decorativeSubdued = colors.getOrDefault("decorative", 0xFF2E2E2E) | 0xFF000000;
        int negative = colors.getOrDefault("negative", 0xFFFF7A88) | 0xFF000000;
        int warning = colors.getOrDefault("warning", 0xFFFFBD4A) | 0xFF000000;
        int positive = colors.getOrDefault("positive", 0xFF47E680) | 0xFF000000;

        // Tinted cards/pills stay dark-tinted and legible with white text.
        double minPrimary = style == Style.LIGHT ? 4.5 : 7.0;
        int tinted = clampDarkSurface(ThemeContrast.blend(surf, accent, 0.16f) | 0xFF000000, minPrimary);
        int tintedHi = clampDarkSurface(ThemeContrast.blend(surfHi, accent, 0.18f) | 0xFF000000, minPrimary);
        int tintedPress = clampDarkSurface(ThemeContrast.blend(surfPress, accent, 0.12f) | 0xFF000000, minPrimary);

        return new LegacySlots(
                bg, bgHi, bgPress,
                surf, surfHi, surfPress,
                tinted, tintedHi, tintedPress,
                text, textSubdued,
                accent, accentHi, accentPress,
                announcement, decorative, decorativeSubdued,
                negative, warning, positive,
                0xFF000000, onAccent
        );
    }

    /**
     * Binary-searches HSL lightness for a fixed (hue, saturation) to hit {@code targetLuminance}
     * while guaranteeing WCAG contrast >= {@code minWhiteContrast} against crisp white.
     */
    static int colorAtLuminance(float hue, float saturation, double targetLuminance, double maxLuminance, double minWhiteContrast) {
        double clampedTarget = Math.min(targetLuminance, maxLuminance);
        float lo = 0.01f;
        float hi = 0.80f;
        int best = hslToRgb(hue, saturation, lo);
        for (int i = 0; i < 24; i++) {
            float mid = (lo + hi) * 0.5f;
            int candidate = hslToRgb(hue, saturation, mid);
            double lum = ThemeContrast.luminance(candidate);
            if (lum <= clampedTarget && ThemeContrast.ratio(WHITE, candidate) >= minWhiteContrast) {
                best = candidate;
                lo = mid;
            } else {
                hi = mid;
            }
        }
        // Final safety guard against rounding crossing the contrast floor.
        if (ThemeContrast.ratio(WHITE, best) < minWhiteContrast) {
            best = clampDarkSurface(best, minWhiteContrast);
        }
        return best;
    }

    private static int colorAtLuminanceUnbounded(float hue, float saturation, double targetLuminance) {
        float lo = 0.02f;
        float hi = 0.94f;
        int best = hslToRgb(hue, saturation, 0.5f);
        double bestDiff = Double.MAX_VALUE;
        for (int i = 0; i < 22; i++) {
            float mid = (lo + hi) * 0.5f;
            int candidate = hslToRgb(hue, saturation, mid);
            double lum = ThemeContrast.luminance(candidate);
            double diff = Math.abs(lum - targetLuminance);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = candidate;
            }
            if (lum < targetLuminance) lo = mid;
            else hi = mid;
        }
        return best;
    }

    private static int clampDarkSurface(int color, double minWhiteContrast) {
        if (ThemeContrast.ratio(WHITE, color) >= minWhiteContrast) return color;
        for (int step = 1; step <= 100; step++) {
            int candidate = ThemeContrast.blend(color, 0xFF000000, step / 100f) | 0xFF000000;
            if (ThemeContrast.ratio(WHITE, candidate) >= minWhiteContrast) return candidate;
        }
        return 0xFF121212;
    }

    private static int ensureOnMultiple(int foreground, int[] backgrounds, double minRatio) {
        int current = foreground | 0xFF000000;
        for (int bg : backgrounds) {
            current = ThemeContrast.ensure(current, bg, WHITE, minRatio) | 0xFF000000;
        }
        return current;
    }

    public static float[] rgbToHsl(int argb) {
        float r = ((argb >>> 16) & 255) / 255f;
        float g = ((argb >>> 8) & 255) / 255f;
        float b = (argb & 255) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        float l = (max + min) * 0.5f;
        float h = 0f;
        float s = 0f;
        if (delta > 1e-6f) {
            s = delta / (1f - Math.abs(2f * l - 1f));
            if (max == r) {
                h = 60f * (((g - b) / delta) % 6f);
            } else if (max == g) {
                h = 60f * (((b - r) / delta) + 2f);
            } else {
                h = 60f * (((r - g) / delta) + 4f);
            }
            if (h < 0f) h += 360f;
        }
        return new float[]{h, clamp(s, 0f, 1f), clamp(l, 0f, 1f)};
    }

    public static int hslToRgb(float hue, float saturation, float lightness) {
        float h = ((hue % 360f) + 360f) % 360f;
        float s = clamp(saturation, 0f, 1f);
        float l = clamp(lightness, 0f, 1f);
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs(((h / 60f) % 2f) - 1f));
        float m = l - c * 0.5f;
        float r, g, b;
        if (h < 60f) { r = c; g = x; b = 0f; }
        else if (h < 120f) { r = x; g = c; b = 0f; }
        else if (h < 180f) { r = 0f; g = c; b = x; }
        else if (h < 240f) { r = 0f; g = x; b = c; }
        else if (h < 300f) { r = x; g = 0f; b = c; }
        else { r = c; g = 0f; b = x; }
        return 0xFF000000
                | (channel((r + m) * 255f) << 16)
                | (channel((g + m) * 255f) << 8)
                | channel((b + m) * 255f);
    }

    /** Shortest circular angular distance in degrees [0, 180]. */
    public static float hueDistance(float a, float b) {
        float diff = Math.abs((((a - b) % 360f) + 360f) % 360f);
        return diff > 180f ? 360f - diff : diff;
    }

    /**
     * Ensures active playing track row titles and equalizer icons remain crisply legible
     * on colored Auto Theme backgrounds (e.g., vivid blue/purple covers where same-hue accents
     * can read muted/low-contrast).
     */
    public static int activeTrackAccentColor(int accent, int background, int surface) {
        int opaqueAccent = accent | 0xFF000000;
        int opaqueBg = background | 0xFF000000;
        int opaqueSurface = surface | 0xFF000000;
        float[] bgHsl = rgbToHsl(opaqueBg);
        float[] accentHsl = rgbToHsl(opaqueAccent);
        boolean sameHueChromatic = bgHsl[1] >= 0.25f && hueDistance(bgHsl[0], accentHsl[0]) < 45f;
        double minBg = sameHueChromatic ? 8.0 : 7.0;
        double minSurface = sameHueChromatic ? 6.0 : 5.5;
        int bgTarget = ThemeContrast.luminance(opaqueBg) > 0.35 ? 0xFF000000 : WHITE;
        int surfaceTarget = ThemeContrast.luminance(opaqueSurface) > 0.35 ? 0xFF000000 : WHITE;
        int result = ThemeContrast.ensure(opaqueAccent, opaqueBg, bgTarget, minBg);
        result = ThemeContrast.ensure(result, opaqueSurface, surfaceTarget, minSurface);
        return result;
    }

    private static int channel(float value) {
        return Math.max(0, Math.min(255, Math.round(value)));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
