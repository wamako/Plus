package com.lenerd46.spotifyplus.features;

import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import com.lenerd46.spotifyplus.theme.PlayerGlassTint;

/** Called inside the existing rounded clip, before the sheen, rim and foreground. */
final class PlayerGlass {
    private PlayerGlass() {}

    static LinearGradient gradient(PlayerGlassTint colors, float left, float right) {
        if (colors == null || colors.tint() == colors.endTint() || right <= left) return null;
        return new LinearGradient(left, 0, right, 0, colors.tint(), colors.endTint(), Shader.TileMode.CLAMP);
    }

    static void draw(Canvas canvas, PlayerGlassTint colors, int alpha, Paint paint, LinearGradient gradient) {
        if (gradient == null) {
            canvas.drawColor(fade(colors.tint(), alpha));
        } else {
            paint.setShader(gradient);
            paint.setAlpha(alpha);
            canvas.drawPaint(paint);
            paint.setShader(null);
        }
        if ((colors.darken() >>> 24) != 0) {
            canvas.drawColor(fade(colors.darken(), alpha), PorterDuff.Mode.DARKEN);
        }
    }

    static void drawFlat(Canvas canvas, PlayerGlassTint colors, int alpha,
                         boolean reducedTransparency, Paint paint, LinearGradient gradient) {
        if (reducedTransparency || gradient == null) {
            int color = reducedTransparency ? (colors.tint() | 0xff000000) : fade(colors.tint(), alpha);
            canvas.drawColor(color);
            return;
        }
        paint.setShader(gradient);
        paint.setAlpha(alpha);
        canvas.drawPaint(paint);
        paint.setShader(null);
    }

    private static int fade(int color, int alpha) {
        return (color & 0xffffff) | (((color >>> 24) * alpha / 255) << 24);
    }
}
