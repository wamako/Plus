package com.lenerd46.spotifyplus.features;

import java.util.Locale;
import java.util.Map;

/** Layout settings are independent of appearance and Spotify's resource configuration. */
public final class LayoutProfiles {
    public static final int SCHEMA_VERSION = 1;
    public static final int MIN_TOUCH_DP = 48;
    public enum Density { COMPACT, COMFORTABLE, SPACIOUS }
    public enum Width { ADAPTIVE, FULL }
    public record Profile(Density density, Width width) {}
    public record Resolved(int widthDp, int paddingDp, int gapDp, int targetDp, boolean largeText) {}
    public static final Profile DEFAULT = new Profile(Density.COMFORTABLE, Width.ADAPTIVE);

    private LayoutProfiles() {}

    public static boolean supported(Map<String, ?> values) {
        Object version = values.get("schema_version");
        return !(version instanceof Integer n) || n <= SCHEMA_VERSION;
    }

    public static Profile read(Map<String, ?> values) {
        if (!supported(values)) return DEFAULT;
        return new Profile(parse(Density.class, values.get("density"), DEFAULT.density()),
                parse(Width.class, values.get("width"), DEFAULT.width()));
    }

    private static <T extends Enum<T>> T parse(Class<T> type, Object raw, T fallback) {
        if (!(raw instanceof String value)) return fallback;
        try { return Enum.valueOf(type, value.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return fallback; }
    }

    public static Map<String, Object> write(Profile profile) {
        return Map.of("schema_version", SCHEMA_VERSION,
                "density", profile.density().name().toLowerCase(Locale.ROOT),
                "width", profile.width().name().toLowerCase(Locale.ROOT));
    }

    public static Resolved resolve(Profile profile, int safeWidthDp, float fontScale) {
        int available = Math.max(0, safeWidthDp);
        boolean large = !Float.isFinite(fontScale) || fontScale >= 1.3f;
        int width = available;
        if (profile.width() == Width.ADAPTIVE && !large) {
            if (available >= 840) width = Math.min(available, 720);
            else if (available >= 600) width = 600;
        }
        int padding = switch (profile.density()) {
            case COMPACT -> 12;
            case SPACIOUS -> 24;
            default -> 18;
        };
        // Preserve room for wrapped content in very narrow multi-window panes.
        padding = Math.min(padding, width / 12);
        int gap = switch (profile.density()) {
            case COMPACT -> 4;
            case SPACIOUS -> 16;
            default -> 8;
        };
        int target = profile.density() == Density.SPACIOUS ? 64 : MIN_TOUCH_DP;
        return new Resolved(width, padding, gap, target, large);
    }

    public static boolean sideBySide(int safeWidthDp, float fontScale) {
        return safeWidthDp >= 760 && Float.isFinite(fontScale) && fontScale < 1.3f;
    }

    public static boolean densityCards(int contentWidthDp, float fontScale) {
        return contentWidthDp >= 340 && Float.isFinite(fontScale) && fontScale < 1.3f;
    }

    /** The same editor survives remeasurement, independently of the current window size. */
    public static final class Draft {
        private Profile saved, current;
        public Draft(Profile saved) { this.saved = saved; current = saved; }
        public Profile current() { return current; }
        public boolean dirty() { return !current.equals(saved); }
        public void density(Density density) { current = new Profile(density, current.width()); }
        public void width(Width width) { current = new Profile(current.density(), width); }
        public void discard() { current = saved; }
        public void reset() { current = DEFAULT; }
        public void applied() { saved = current; }
    }
}

