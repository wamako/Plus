package com.lenerd46.spotifyplus.theme;

import android.graphics.ColorFilter;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import de.robv.android.xposed.XposedHelpers;

public final class AlbumArtworkGradient extends GradientDrawable {
    private final java.util.function.IntSupplier endpoint;
    private final java.util.function.BooleanSupplier animated;
    private int artwork;
    private ColorFilter artworkFilter;
    private long appearanceGeneration = -1;

    public AlbumArtworkGradient(int artwork,int endpoint,boolean animated) {
        this(artwork,()->endpoint,()->animated);
    }

    public AlbumArtworkGradient(int artwork, java.util.function.IntSupplier endpoint,
                                java.util.function.BooleanSupplier animated) {
        super(Orientation.TOP_BOTTOM,AlbumGradientColors.stops(artwork,endpoint.getAsInt(),
                animated.getAsBoolean(),com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig()));
        this.artwork=artwork;
        this.endpoint=endpoint;
        this.animated=animated;
    }

    @Override public void draw(android.graphics.Canvas canvas) {
        long generation = com.lenerd46.spotifyplus.features.AppearanceController.generation();
        if (appearanceGeneration != generation) {
            appearanceGeneration = generation;
            updateStops();
        }
        super.draw(canvas);
    }

    private void updateStops() {
        var config = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
        setColors(AlbumGradientColors.stops(artwork, config.amoled()?0xff000000:endpoint.getAsInt(), animated.getAsBoolean(), config));
    }

    public int artworkColor() { return artwork; }
    public void updateArtwork(int color) { artwork=color;updateStops();invalidateSelf(); }
    public ColorFilter artworkFilter() { return artworkFilter; }

    @Override public void setColorFilter(ColorFilter filter) {
        if (filter instanceof PorterDuffColorFilter) {
            PorterDuffColorFilter tint = (PorterDuffColorFilter) filter;
            PorterDuff.Mode mode = (PorterDuff.Mode) XposedHelpers.getObjectField(tint, "mMode");
            if (mode == PorterDuff.Mode.DST_OVER) {
                int color = XposedHelpers.getIntField(tint, "mColor");
                artwork = color;
                artworkFilter=filter;
                updateStops();
                super.setColorFilter(null);
                return;
            }
        }
        super.setColorFilter(filter);
    }
}
