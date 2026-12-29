package com.lenerd46.spotifyplus.features;

import android.graphics.Canvas;
import android.graphics.PorterDuff;
import com.lenerd46.spotifyplus.theme.PlayerGlassTint;

/** Called inside the existing rounded clip, before the sheen, rim and foreground. */
final class PlayerGlass {
    private PlayerGlass() {}

    static void draw(Canvas canvas, PlayerGlassTint colors, int alpha) {
        canvas.drawColor(fade(colors.tint(), alpha));
        if ((colors.darken() >>> 24) != 0) {
            canvas.drawColor(fade(colors.darken(), alpha), PorterDuff.Mode.DARKEN);
        }
    }

    private static int fade(int color, int alpha) {
        return (color & 0xffffff) | (((color >>> 24) * alpha / 255) << 24);
    }
}
