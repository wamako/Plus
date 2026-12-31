package com.lenerd46.spotifyplus.theme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;

public final class FrostedPlayerDrawable extends GradientDrawable implements Runnable {
    private final AnimatedThemeBackground source;
    private final boolean header;
    private final WeakReference<View> target;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private int clipLeft = Integer.MIN_VALUE, clipTop, clipRight, clipBottom;
    private float clipRadius;
    private Shader sheen;
    private GlassThemeTint.Resolved tint;
    private com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig lastConfig;
    private int sheenHeight;
    private int sheenTop;
    private int sheenPaletteGen = Integer.MIN_VALUE;
    private int alpha = 255;

    public FrostedPlayerDrawable(AnimatedThemeBackground source, View target) {
        this(source, target, false);
    }

    public FrostedPlayerDrawable(AnimatedThemeBackground source, View target, boolean header) {
        this.header = header;

        super.setColor(0xFF151B26);
        this.source = source;
        this.target = new WeakReference<>(target);
    }

    private void updateClip(android.graphics.Rect bounds) {
        if (clipLeft == bounds.left && clipTop == bounds.top
                && clipRight == bounds.right && clipBottom == bounds.bottom) return;
        clipLeft = bounds.left;
        clipTop = bounds.top;
        clipRight = bounds.right;
        clipBottom = bounds.bottom;
        rect.set(bounds);
        clipRadius = header ? 0 : rect.height() / 2f;
        clip.reset();
        clip.addRoundRect(rect, clipRadius, clipRadius, Path.Direction.CW);
    }

    @Override protected void onBoundsChange(android.graphics.Rect bounds) {
        super.onBoundsChange(bounds);
        updateClip(bounds);
    }

    @Override public void draw(Canvas canvas) {
        View owner = target.get();
        android.graphics.Rect bounds = getBounds();
        if (owner == null || bounds.isEmpty()) return;
        updateClip(bounds);
        float radius = clipRadius;
        int saved = canvas.save();
        canvas.clipPath(clip);
        var config = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
        long now = SystemClock.uptimeMillis();
        paint.setShader(null);
        paint.setAlpha(alpha);
        source.drawFrostedBackdrop(canvas, owner, rect, paint, !header);
        if (!header) {
            int currentGen = com.lenerd46.spotifyplus.hooks.ThemeHook.paletteGeneration();
            boolean themeActive = com.lenerd46.spotifyplus.hooks.ThemeHook.isCustomThemeActive();
            if (sheen == null || sheenHeight != getBounds().height() || sheenTop != getBounds().top
                    || sheenPaletteGen != currentGen || config != lastConfig) {
                lastConfig = config;
                tint = GlassThemeTint.resolve(config, themeActive,
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassSurface(),
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassHighlight(),
                        com.lenerd46.spotifyplus.hooks.ThemeHook.activeGlassAccent(), 0xFF202020);
                sheenHeight = getBounds().height();
                sheenTop = getBounds().top;
                sheenPaletteGen = currentGen;
                int topColor = themeActive
                        ? ((Math.min(0x88, tint.scrimAlpha()) << 24) | (tint.baseColor() & 0x00FFFFFF))
                        : 0x66445167;
                int bottomColor = themeActive
                        ? ((Math.min(0xBB, Math.max(0x99, tint.scrimAlpha())) << 24) | (ThemeContrast.blend(tint.baseColor(), 0xFF000000, 0.25f) & 0x00FFFFFF))
                        : 0x99101722;
                sheen = new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{topColor, bottomColor}, null, Shader.TileMode.CLAMP);
            }
            if (config.reducedTransparency()) {
                paint.setShader(null);
                paint.setColor(themeActive ? tint.baseColor() : 0xFF151B26);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(rect, radius, radius, paint);
            } else if (!config.highContrast()) {
                paint.setShader(sheen);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(rect, radius, radius, paint);
                paint.setShader(null);
            }
            int rimColor = tint.strokeColors()[0];
            paint.setColor(rimColor);
            paint.setAlpha(Math.round((rimColor >>> 24) * alpha / 255f));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(owner.getResources().getDisplayMetrics().density);
            canvas.drawRoundRect(rect, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        canvas.restoreToCount(saved);
        if (!com.lenerd46.spotifyplus.features.GlassBackdrop.isCapturing()) {
            unscheduleSelf(this);
            if (config.animateThemeFrost() && owner.hasWindowFocus() && owner.isShown() && owner.isAttachedToWindow()
                    && !com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(owner))
                scheduleSelf(this, now + config.frostedInterval());
        }
    }

    @Override public void run() {
        View owner = target.get();
        if (owner != null && com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(owner)) return;
        com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.FROSTED_CALLBACK.record();
        invalidateSelf();
    }
    @Override public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), header ? 0 : getBounds().height() / 2f);
        outline.setAlpha(alpha / 255f);
    }
    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) {

    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    public void release() {
        unscheduleSelf(this);
    }
}
