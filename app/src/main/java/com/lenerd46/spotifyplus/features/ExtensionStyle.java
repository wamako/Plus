package com.lenerd46.spotifyplus.features;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Called after API-2 writes native props. Untagged extension content owns its colors. */
public final class ExtensionStyle {
    private ExtensionStyle() {}

    public static void apply(View view, String role) {
        if (!role.startsWith("plus:")) return;
        if (GlassTargets.taggedCategory(role) != null) {
            GlassStyle.apply(view);
            return;
        }
        int[] palette = ThemeHook.settingsPalette();
        double ratio = AppearanceController.getActiveConfig().highContrast() ? 7 : 4.5;
        // Suite and Marketplace use light foregrounds, including icons and inline text.
        int base = ThemeContrast.ensure(palette[0], Color.WHITE, Color.BLACK, ratio);
        int surface = ThemeContrast.ensure(palette[1], Color.WHITE, Color.BLACK, ratio);
        switch (role) {
            case "plus:page" -> view.setBackgroundColor(base);
            case "plus:field", "plus:surface" -> {
                if (view.getBackground() instanceof GradientDrawable drawable) drawable.setColor(surface);
            }
            case "plus:text", "plus:muted" -> {
                if (view instanceof TextView text) {
                    int preferred = role.equals("plus:muted") ? 0xffbfcac5 : palette[2];
                    int lighter = ThemeContrast.luminance(base) > ThemeContrast.luminance(surface) ? base : surface;
                    text.setTextColor(ThemeContrast.ensure(preferred, lighter, Color.WHITE, ratio));
                }
            }
        }
    }
}
