package com.lenerd46.spotifyplus.theme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.view.View;
import java.lang.ref.WeakReference;

public final class FrostedSurfaceDrawable extends GradientDrawable implements Drawable.Callback {
    public enum Surface { TRACK, LIST, CONTROL, STRIP }

    private static final int[] STATE_PRESSED = { android.R.attr.state_pressed };
    private static final int[] STATE_FOCUSED = { android.R.attr.state_focused };

    private final AnimatedThemeBackground source;
    private final WeakReference<View> target;
    private final Surface surface;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private int lastClipLeft = Integer.MIN_VALUE;
    private int lastClipTop = Integer.MIN_VALUE;
    private int lastClipRight = Integer.MIN_VALUE;
    private int lastClipBottom = Integer.MIN_VALUE;
    private float lastClipRadius = -1f;
    private boolean drawingOriginal;
    private Drawable original;
    private int opacity = 255;

    public FrostedSurfaceDrawable(AnimatedThemeBackground source, View target, Surface surface) {
        this.source = source;
        this.target = new WeakReference<>(target);
        this.surface = surface;
        super.setColor(0xFF151B26);
    }

    public void setOriginal(Drawable drawable) {
        if (original != null) original.setCallback(null);
        original = drawable;
        if (original != null) {
            original.setCallback(this);
            original.setBounds(getBounds());
            original.setState(getState());
        }
    }

    private float radius(View owner) {
        return surface == Surface.CONTROL ? rect.height() / 2f : 0f;
    }

    public Surface surface() { return surface; }

    private boolean isControl() { return surface == Surface.CONTROL || surface == Surface.STRIP; }

    @Override public void draw(Canvas canvas) {
        View owner = target.get();
        Rect bounds = getBounds();
        if (owner == null || bounds.isEmpty()) return;
        rect.set(bounds);
        float radius = radius(owner);
        int saved = canvas.save();
        if (radius > 0f) {
            if (bounds.left != lastClipLeft || bounds.top != lastClipTop
                    || bounds.right != lastClipRight || bounds.bottom != lastClipBottom
                    || radius != lastClipRadius) {
                lastClipLeft = bounds.left;
                lastClipTop = bounds.top;
                lastClipRight = bounds.right;
                lastClipBottom = bounds.bottom;
                lastClipRadius = radius;
                clip.reset();
                clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            }
            canvas.clipPath(clip);
        } else {
            canvas.clipRect(rect);
        }
        var config = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(opacity);
        source.drawFrostedBackdrop(canvas, owner, rect, paint, isControl());
        int baseFill;
        if (com.lenerd46.spotifyplus.hooks.ThemeHook.isCustomThemeActive()) {
            int activeRgb = com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassSurface() & 0x00FFFFFF;
            int surfaceAlpha = surface == Surface.LIST ? 0x2E : surface == Surface.TRACK ? 0x44 : 0xB8;
            baseFill = (surfaceAlpha << 24) | activeRgb;
        } else {
            baseFill = surface == Surface.LIST ? AnimatedThemePalette.LIST_GLASS
                    : surface == Surface.TRACK ? AnimatedThemePalette.TRACK_GLASS : AnimatedThemePalette.CONTROL_GLASS;
        }
        paint.setColor(config.surface(baseFill));
        paint.setAlpha(config.reducedTransparency() ? 255 : Math.round((paint.getColor() >>> 24) * opacity / 255f));
        if (radius > 0f) canvas.drawRoundRect(rect, radius, radius, paint);
        else canvas.drawRect(rect, paint);
        boolean reducedMode = config.reducedTransparency() || config.highContrast()
                || config.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.PERFORMANCE;
        if (original != null && !reducedMode) {
            int targetAlpha = Math.round(opacity * (isControl() ? 0.86f : 0.35f));
            int prevAlpha = original.getAlpha();
            drawingOriginal = true;
            try {
                original.setAlpha(targetAlpha);
                original.draw(canvas);
            } finally {
                original.setAlpha(prevAlpha);
                drawingOriginal = false;
            }
        }
        if (reducedMode) {
            int[] state = getState();
            if (android.util.StateSet.stateSetMatches(STATE_PRESSED, state)
                    || android.util.StateSet.stateSetMatches(STATE_FOCUSED, state)) {
                paint.setColor(0x22ffffff);
                if (radius > 0f) canvas.drawRoundRect(rect, radius, radius, paint);
                else canvas.drawRect(rect, paint);
            }
        }
        if (surface == Surface.CONTROL) {
            paint.setColor(config.highContrast() ? 0xccffffff : 0x28ffffff);
            paint.setAlpha(Math.round((config.highContrast() ? 0xcc : 0x28) * opacity / 255f));
            paint.setStyle(Paint.Style.STROKE);
            float stroke = owner.getResources().getDisplayMetrics().density;
            paint.setStrokeWidth(stroke);
            rect.inset(stroke / 2f, stroke / 2f);
            canvas.drawRoundRect(rect, Math.max(0, radius - stroke / 2f), Math.max(0, radius - stroke / 2f), paint);
            paint.setStyle(Paint.Style.FILL);
        }
        canvas.restoreToCount(saved);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (original != null) original.setBounds(bounds);
    }
    @Override public boolean isStateful() { return true; }
    @Override protected boolean onStateChange(int[] state) {
        boolean changed = original != null && original.setState(state);
        invalidateSelf();
        return changed || super.onStateChange(state);
    }
    @Override protected boolean onLevelChange(int level) { return original != null && original.setLevel(level); }
    @Override public void setHotspot(float x, float y) { if (original != null) original.setHotspot(x, y); }
    @Override public void setHotspotBounds(int l, int t, int r, int b) {
        if (original != null) original.setHotspotBounds(l, t, r, b);
    }
    @Override public void jumpToCurrentState() { if (original != null) original.jumpToCurrentState(); }
    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (original != null) changed |= original.setVisible(visible, restart);
        return changed;
    }
    @Override public boolean getPadding(Rect padding) {
        return original != null ? original.getPadding(padding) : super.getPadding(padding);
    }
    @Override public void getOutline(Outline outline) {
        View owner = target.get();
        if (owner == null) return;
        rect.set(getBounds());
        outline.setRoundRect(getBounds(), radius(owner));
        outline.setAlpha(opacity / 255f);
    }
    @Override public void setAlpha(int alpha) { opacity = alpha; invalidateSelf(); }
    @Override public int getAlpha() { return opacity; }
    @Override public void setTintList(ColorStateList tint) {
        if (original != null) original.setTintList(tint);
    }
    @Override public void setTintMode(PorterDuff.Mode mode) {
        if (original != null) original.setTintMode(mode);
    }
    @Override public void setColor(int color) {
        super.setColor(color);
        if (original instanceof GradientDrawable) ((GradientDrawable) original).setColor(color);
    }
    @Override public void setColor(ColorStateList colors) {
        super.setColor(colors);
        if (original instanceof GradientDrawable) ((GradientDrawable) original).setColor(colors);
    }
    @Override public void setColors(int[] colors) {
        super.setColors(colors);
        if (original instanceof GradientDrawable) ((GradientDrawable) original).setColors(colors);
    }
    @Override public void setColorFilter(ColorFilter filter) {

        if (original != null) original.setColorFilter(filter);
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void invalidateDrawable(Drawable who) {
        if (!drawingOriginal) invalidateSelf();
    }
    @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
    @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
    public void release() { setOriginal(null); }
}
