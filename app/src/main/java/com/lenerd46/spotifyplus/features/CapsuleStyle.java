package com.lenerd46.spotifyplus.features;

import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Pure geometry and palette math for the glass controls. */
final class CapsuleStyle {
    private CapsuleStyle() {}

    // Advance the leading edge and let the trailing edge catch up. Never pass either tab.
    static float edge(float from, float to, float progress, float stretch, boolean right) {
        float distance = to - from;
        float bow = Math.min(Math.abs(distance), stretch) * progress * (1f - progress);
        return from + distance * progress + (right ? bow : -bow);
    }

    // The capsule sits under the existing sheen. Budget for its brightest possible stop.
    static int fill(int accent, int sheen, boolean highContrast) {
        int color = ThemeContrast.blend(accent | 0xff000000, 0xffffffff, .32f);
        double minimum = highContrast ? 7.2 : 4.7;
        int shade = ThemeContrast.readableScrim(color, 0xff000000, sheen, 0, minimum);
        return ThemeContrast.over(shade << 24, color);
    }
}
