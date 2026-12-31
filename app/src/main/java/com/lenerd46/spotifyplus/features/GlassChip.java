package com.lenerd46.spotifyplus.features;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.WeakHashMap;

/** An inset rim only. Spotify keeps its chip fill, text contrast, ripple and touch handling. */
final class GlassChip extends GradientDrawable {
    private static final WeakHashMap<View, GlassChip> chips = new WeakHashMap<>();
    private static final int[][] STATES = {
            {-android.R.attr.state_enabled}, {android.R.attr.state_pressed}, {android.R.attr.state_focused},
            {android.R.attr.state_checked}, {android.R.attr.state_selected}, {android.R.attr.state_activated}, {}
    };
    private int generation = Integer.MIN_VALUE;
    private boolean high;
    private AppearanceProfiles.Style style;

    static boolean hasAppliedViews() { return !chips.isEmpty(); }

    static void apply(View view, AppearanceProfiles.ResolvedAppearanceConfig config) {
        if (config.classic() || !config.wantsGlass("headers",false)) {
            restore(view);
            return;
        }
        GlassChip rim = chips.get(view);
        if (view.getForeground()!=null && view.getForeground()!=rim) {
            chips.remove(view);
            return;
        }
        if (rim==null) {
            rim = new GlassChip();
            rim.setColor(0);
            rim.setCornerRadius(10000f);
            chips.put(view,rim);
        }
        rim.palette(view,config);
        if (view.getForeground()!=rim) view.setForeground(rim);
    }

    private void palette(View view, AppearanceProfiles.ResolvedAppearanceConfig config) {
        int next = ThemeHook.paletteGeneration();
        if (generation==next && high==config.highContrast() && style==config.style()) return;
        style = config.style();
        generation = next;
        high = config.highContrast();
        int accent = ThemeHook.isCustomThemeActive() ? ThemeHook.activeGlassAccent() : 0xffc9d6e6;
        int bright = ThemeContrast.blend(accent | 0xff000000,0xffffffff,high ? 1f : .48f);
        int selected = (bright & 0xffffff) | (high ? 0xff000000 : 0xc0000000);
        int idleAlpha = high ? 0x99 : switch (style) {
            case CRYSTAL -> 0x90;
            case FROSTED -> 0x20;
            case ARTWORK -> 0x78;
            default -> 0x36;
        };
        int idle = ((style==AppearanceProfiles.Style.ARTWORK && !high ? accent : bright) & 0xffffff)
                | (idleAlpha << 24);
        setStroke(Math.max(1,Math.round(view.getResources().getDisplayMetrics().density * (high ? 1.5f : 1f))),
                new ColorStateList(STATES,new int[]{0,bright,bright,selected,selected,selected,idle}));
    }

    static void refresh() {
        var config = AppearanceController.getActiveConfig();
        for (View view : new java.util.ArrayList<>(chips.keySet())) {
            if (view==null) continue;
            if (view.isAttachedToWindow()) apply(view,config);
            else restore(view);
        }
    }

    static void restore(View view) {
        if (chips.isEmpty()) return;
        GlassChip rim = chips.remove(view);
        if (rim!=null && view.getForeground()==rim) view.setForeground(null);
    }
}
