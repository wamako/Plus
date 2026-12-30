package com.lenerd46.spotifyplus.features;

import java.util.HashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Pure resolver. Accessibility and runtime safety never mutate saved overrides. */
public final class AppearanceProfiles {
    public static final Set<String> OVERRIDES = keys("override_blur_level", "override_glass_intensity",
            "override_scrim_opacity", "override_capture_interval_ms", "override_artwork_gradients",
            "override_background_motion");
    public static final Set<String> KEYS = keys("enabled", "headers", "player", "menus", "cards",
            "preset", "glass_style", "intensity", "amoled_enabled", "contrast_mode", "reduced_transparency_mode",
            "reduced_motion_mode", "override_blur_level", "override_glass_intensity", "override_scrim_opacity",
            "override_capture_interval_ms", "override_artwork_gradients", "override_background_motion");

    private static Set<String> keys(String... names) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
    }

    public enum Preset { PERFORMANCE, BALANCED, QUALITY }
    public enum Style {
        CRYSTAL("Crystal", "Clearer backdrop and stronger edge refraction"),
        LIQUID_GLASS("Liquid Glass", "Adaptive frost and reflective edges"),
        FROSTED("Frosted", "Deeper blur and softer edges"),
        ARTWORK("Artwork", "Richer color from the active theme"),
        CLASSIC("Classic", "Original glass without lenses or moving capsules");

        public final String label, description;
        Style(String label, String description) { this.label=label; this.description=description; }
        public String key() { return name().toLowerCase(Locale.ROOT); }
        public static Style parse(String value) {
            for (Style style : values()) if (style.key().equals(value)) return style;
            return LIQUID_GLASS;
        }
    }
    public record SystemAccessibilityState(boolean highContrast, boolean reducedTransparency, boolean reducedMotion) {
        public static final SystemAccessibilityState DEFAULT = new SystemAccessibilityState(false, false, false);
    }
    public record ResolvedAppearanceConfig(Preset preset, Style style, boolean glassEnabled,
            boolean headers, boolean player, boolean menus, boolean cards,
            int blurPasses, int radius, int divisor, int maxEdge, int captureIntervalMs,
            int maxSurfaces, int observerIntervalMs, int frostedIntervalMs, int intensity, int scrimAlpha, int tintAlpha,
            int strokeAlpha, boolean artworkGradients, boolean backgroundMotion,
            boolean amoled, boolean highContrast, boolean reducedTransparency, boolean reducedMotion,
            boolean captureSafe, boolean powerSave) {
        public boolean category(String category) {
            return switch (category) {
                case "headers" -> headers; case "player" -> player; case "menus" -> menus;
                case "cards" -> cards; default -> false;
            };
        }
        public boolean wantsGlass(String category, boolean shared) {
            return category != null && glassEnabled && category(category) && (!shared || !reducedTransparency);
        }
        public boolean captureEnabled() { return captureSafe && !powerSave && blurPasses > 0 && captureIntervalMs > 0; }
        public int navigationFade(int color) {
            if (!wantsGlass("player",true) || !captureEnabled() || classic() || paletteModified()
                    || scrimAlpha == 255) return color;
            int limit = switch (style) {
                case CRYSTAL -> 24;
                case LIQUID_GLASS -> 56;
                case ARTWORK -> 80;
                default -> 108;
            };
            return (Math.min(color >>> 24, limit) << 24) | (color & 0xffffff);
        }
        public boolean animateFrost() { return captureEnabled() && backgroundMotion; }
        public boolean opaqueThemeBackground() { return amoled || highContrast || reducedTransparency; }
        public boolean animateThemeFrost() { return animateFrost() && !opaqueThemeBackground(); }
        public boolean classic() { return style==Style.CLASSIC; }
        // Preserve the earlier player's additional scrim without weakening an accessibility floor.
        public int playerScrim(int alpha) {
            return classic() ? Math.max(alpha,Math.min(240,alpha+28)) : alpha;
        }
        public int lensIntensity() {
            return switch (style) {
                case CRYSTAL -> Math.round(100f*(float)Math.sqrt(intensity/100f));
                case FROSTED -> intensity/3;
                case CLASSIC -> 0;
                default -> intensity;
            };
        }
        public boolean lensEnabled(int sdk) {
            return sdk >= 33 && wantsGlass("player", true) && captureEnabled()
                    && preset != Preset.PERFORMANCE && lensIntensity() > 0 && scrimAlpha < 255
                    && !highContrast && !reducedMotion;
        }
        public boolean paletteModified() { return amoled || highContrast || reducedTransparency; }
        public int surface(int fallback) {
            if (amoled) return highContrast ? 0xff121214 : 0xff0c0c0e;
            int opaque = (fallback >>> 24)==255 ? fallback : ThemeContrast.blend(
                    0xff121212, fallback | 0xff000000, (fallback >>> 24)/255f);
            if (highContrast) return ThemeContrast.blend(opaque, 0xff000000,
                    ThemeContrast.scrimAlpha(opaque, 0, 7) / 255f);
            return reducedTransparency ? opaque : fallback;
        }
        // Settings stack above the drawer and other pages. Only their controls can be translucent.
        public int settingsBackground(int base) {
            return amoled ? 0xff000000 : ThemeContrast.over(base, surface(0xff141b1b));
        }
        public int glassTintForContrast() {
            return (amoled || highContrast || reducedTransparency) ? 0 :
                    (tintAlpha<<24)|0xe4f6fd;
        }
        public int flatGlassBase() { return surface(reducedTransparency?0xff1f1f1f:0xff10141a); }
        public int readableGlassScrim(int backdrop, int base) {
            if (reducedTransparency) return 255;
            return ThemeContrast.readableScrim(backdrop,base,glassTintForContrast(),scrimAlpha,highContrast?7:4.5);
        }
        public int highContrastAccent(int accent,int background) {
            if(!highContrast) return accent;
            int readable=ThemeContrast.ensure(accent|0xff000000,background,0xffffffff,3);
            return ThemeContrast.ensure(readable,0xff000000,0xffffffff,7);
        }
        public int transitionMs(int standard) {
            return reducedMotion ? 0 : preset == Preset.PERFORMANCE ? Math.min(120, standard) : standard;
        }
        public int frostedInterval() { return frostedIntervalMs; }
        public int brightnessInterval() { return preset == Preset.QUALITY ? 180 : 250; }
    }

    private AppearanceProfiles() {}
    public static int integer(Map<String, ?> prefs, String key, int fallback) {
        Object value = prefs.get(key);
        return value instanceof Integer ? (Integer) value : fallback;
    }
    public static boolean bool(Map<String, ?> prefs, String key, boolean fallback) {
        Object value = prefs.get(key);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }
    public static String string(Map<String, ?> prefs, String key, String fallback) {
        Object value = prefs.get(key);
        return value instanceof String ? ((String) value).trim().toLowerCase(Locale.ROOT) : fallback;
    }
    private static int clamp(int value, int max) { return Math.max(0, Math.min(max, value)); }
    private static int bounded(Map<String, ?> prefs, String key, int fallback, int max) {
        int value = integer(prefs, key, -1);
        return value < 0 ? fallback : clamp(value, max);
    }
    private static int option(Map<String, ?> prefs, String key, int fallback, int max) {
        int value = integer(prefs, key, -1);
        return value < 0 || value > max ? fallback : value;
    }
    private static boolean mode(Map<String, ?> prefs, String key, boolean system, String on, String off) {
        String value = string(prefs, key, "system");
        return value.equals(on) || (!value.equals(off) && system);
    }
    public static Map<String, Object> migrated(Map<String, ?> prefs) {
        Map<String, Object> result = new HashMap<>(prefs);
        if (integer(prefs, "schema_version", 0) < 1) {
            int intensity = clamp(integer(prefs, "intensity", 50), 100);
            result.put("preset", "balanced");
            if (intensity != 50) result.put("override_glass_intensity", intensity);
            result.put("schema_version", 1);
        }
        return result;
    }
    /** Apply a complete profile snapshot without erasing keys from a newer schema. */
    public static Map<String,Object> restoreSnapshot(Map<String,?> current, Map<String,?> incoming) {
        Map<String,Object> restored = new HashMap<>(current);
        for (String key : KEYS) restored.remove(key);
        Map<String,Object> migrated = migrated(incoming);
        restored.putAll(migrated);
        restored.put("schema_version", Math.max(integer(current,"schema_version",1),integer(migrated,"schema_version",1)));
        return restored;
    }
    public static ResolvedAppearanceConfig resolve(Map<String, ?> raw, SystemAccessibilityState system) {
        return resolve(raw, system, true);
    }
    public static ResolvedAppearanceConfig resolve(Map<String, ?> raw, SystemAccessibilityState system, boolean safe) {
        return resolve(raw,system,safe,false);
    }
    /** Runtime limits are applied after user preferences, never written into them. */
    public static ResolvedAppearanceConfig resolve(Map<String, ?> raw, SystemAccessibilityState system,
                                                    boolean safe, boolean powerSave) {
        Map<String, ?> prefs = integer(raw, "schema_version", 0) < 1 ? migrated(raw) : raw;
        Preset preset;
        try { preset = Preset.valueOf(string(prefs, "preset", "balanced").toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { preset = Preset.BALANCED; }
        boolean performance = preset == Preset.PERFORMANCE, quality = preset == Preset.QUALITY;
        Style style = Style.parse(string(prefs, "glass_style", "liquid_glass"));
        int intensity = bounded(prefs, "override_glass_intensity", quality ? 80 : 50, 100);
        int customIntensity = integer(prefs, "override_glass_intensity", -1);
        int defaultBlur = switch (style) {
            case CRYSTAL -> 1;
            case FROSTED -> 3;
            default -> quality ? 3 : 2;
        };
        int blur = option(prefs, "override_blur_level", performance ? 0 : defaultBlur, 3);
        int requestedInterval = integer(prefs, "override_capture_interval_ms", -1);
        int interval = requestedInterval;
        if (interval < 0) interval = blur == 0 ? 0 : quality ? 120 : 250;
        else if (interval != 0) interval = Math.max(100, Math.min(2000, interval));
        int baseScrim = customIntensity >= 0 ? 65 + intensity / 2 : performance ? 178 : quality ? 78 : 90;
        int adjustment = switch (style) {
            case CRYSTAL -> -54;
            case FROSTED -> 88;
            case ARTWORK -> 62;
            default -> 0;
        };
        int scrim = bounded(prefs, "override_scrim_opacity", baseScrim + adjustment, 255);
        int tint = performance && customIntensity < 0 ? 36 : 28 + intensity / 2;
        boolean high = mode(prefs, "contrast_mode", system.highContrast(), "high", "normal");
        boolean opaque = mode(prefs, "reduced_transparency_mode", system.reducedTransparency(), "on", "off");
        boolean still = powerSave || mode(prefs, "reduced_motion_mode", system.reducedMotion(), "on", "off");
        boolean motion = safe && !still && option(prefs, "override_background_motion", 1, 1) != 0;
        if (high) scrim = Math.max(scrim, 196);
        if (opaque) { blur = 0; scrim = 255; tint = 0; }
        if (blur == 0) interval = 0;
        int frostedInterval = requestedInterval < 0 ? (quality ? 66 : performance ? 250 : 100) : interval;
        int radius = blur == 0 ? 0 : blur == 1 ? 2 : blur == 2 ? 3 : 4;
        // RenderEffect uses radius alone. Pass count only affects the software path.
        if (blur > 0 && option(prefs,"override_blur_level",-1,3) < 0) {
            radius = switch (style) {
                case CRYSTAL -> 1;
                case ARTWORK -> 2;
                case LIQUID_GLASS -> 3;
                default -> radius;
            };
        }
        int stroke = high ? 0xcc : opaque ? 0x99 : performance ? 0x66 : quality ? 0xaa : 0x8f;
        if (!high && !opaque) {
            stroke = switch (style) {
                case CRYSTAL -> 0xe8;
                case FROSTED -> 0x54;
                case ARTWORK -> 0xc8;
                default -> stroke;
            };
        }
        return new ResolvedAppearanceConfig(preset, style, bool(prefs, "enabled", false),
                bool(prefs, "headers", true), bool(prefs, "player", true), bool(prefs, "menus", true),
                bool(prefs, "cards", true), blur, radius, quality ? 6 : 8, quality ? 240 : 160,
                interval, blur == 0 ? 0 : quality ? 8 : 6, performance ? 1000 : quality ? 350 : 500, frostedInterval,
                intensity, scrim, tint, stroke,
                option(prefs, "override_artwork_gradients", 1, 1) != 0, motion,
                bool(prefs, "amoled_enabled", false), high, opaque, still, safe, powerSave);
    }
}
