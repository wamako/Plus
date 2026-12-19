package com.lenerd46.spotifyplus.theme;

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

    private AnimatedThemePalette() {}
}
