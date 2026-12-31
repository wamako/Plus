package com.lenerd46.spotifyplus.theme;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

public final class FrostedBackdrop {
    private final BackdropBlur.Profile profile;

    public FrostedBackdrop() { this(BackdropBlur.Profile.UNIFORM); }

    public FrostedBackdrop(BackdropBlur.Profile profile) { this.profile = profile; }

    private Bitmap tracks, controls;
    private Canvas sampleCanvas;
    private int[] pixels, scratch;
    private final int[] sourcePosition = new int[2], targetPosition = new int[2];
    private RectF destination;
    private long sampledAt;
    private boolean unsupportedSource;

    enum DrawAction {
        SKIP_ZERO_ALPHA,
        FALLBACK_KEEP_BUFFERS,
        FALLBACK_RELEASE_BUFFERS,
        SAMPLE_AND_DRAW,
        DRAW_CACHED
    }

    void markDirty() { sampledAt=0; }

    void recordSampled(long nowMs) { sampledAt = nowMs; }

    public boolean canSample() { return !unsupportedSource; }

    DrawAction decideDraw(
            int originalAlpha,
            boolean glassCapturing,
            boolean captureEnabled,
            boolean hasSource,
            int sourceWidth,
            int sourceHeight,
            boolean hasWindowFocus,
            boolean targetShown,
            boolean targetCovered,
            boolean buffersReady,
            boolean moving,
            int frostedIntervalMs,
            long nowMs
    ) {
        if (originalAlpha == 0) {
            return DrawAction.SKIP_ZERO_ALPHA;
        }
        if (glassCapturing || targetCovered) {
            return DrawAction.FALLBACK_KEEP_BUFFERS;
        }
        if (!captureEnabled || !hasSource || !hasWindowFocus) {
            return DrawAction.FALLBACK_RELEASE_BUFFERS;
        }
        if (unsupportedSource || !targetShown || sourceWidth == 0 || sourceHeight == 0) {
            return DrawAction.FALLBACK_KEEP_BUFFERS;
        }
        if (!buffersReady || sampledAt == 0 || (moving && nowMs - sampledAt >= frostedIntervalMs)) {
            return DrawAction.SAMPLE_AND_DRAW;
        }
        return DrawAction.DRAW_CACHED;
    }

    private static void drawFallback(
            Canvas canvas,
            RectF bounds,
            Paint paint,
            com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig config,
            int originalAlpha
    ) {
        paint.setColor(config.surface(0xff151b26));
        paint.setAlpha(originalAlpha);
        canvas.drawRect(bounds, paint);
    }

    public void draw(Canvas canvas, View source, View target, RectF bounds, Paint paint, boolean elevated) {
        var config = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
        int originalAlpha = paint.getAlpha();
        if (originalAlpha == 0) return;
        boolean glassCapturing = com.lenerd46.spotifyplus.features.GlassBackdrop.isCapturing();
        boolean targetCovered = target == null || com.lenerd46.spotifyplus.features.GlassStyle.isViewCoveredByOverlay(target);
        boolean captureEnabled = config.captureEnabled();
        boolean hasSource = source != null;
        int sourceW = hasSource ? source.getWidth() : 0;
        int sourceH = hasSource ? source.getHeight() : 0;
        boolean hasWindowFocus = target != null && target.hasWindowFocus();
        boolean targetShown = target != null && target.isShown();

        DrawAction preflight = decideDraw(
                originalAlpha, glassCapturing, captureEnabled, hasSource, sourceW, sourceH,
                hasWindowFocus, targetShown, targetCovered, false, false, 0, 0L
        );
        if (preflight == DrawAction.SKIP_ZERO_ALPHA) return;
        if (preflight == DrawAction.FALLBACK_RELEASE_BUFFERS) {
            release();
            drawFallback(canvas, bounds, paint, config, originalAlpha);
            return;
        }
        if (preflight == DrawAction.FALLBACK_KEEP_BUFFERS) {
            drawFallback(canvas, bounds, paint, config, originalAlpha);
            return;
        }

        try {
            float density = source.getResources().getDisplayMetrics().density;
            float divisor = (config.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.QUALITY ? 10f : 12f) * density;
            int width = Math.min(config.maxEdge(), Math.max(2, Math.round(sourceW / divisor)));
            int height = Math.min(config.maxEdge(), Math.max(2, Math.round(sourceH / divisor)));
            boolean buffersReady = tracks != null && tracks.getWidth() == width && tracks.getHeight() == height;
            if (!buffersReady) {
                release();
                tracks = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                if (profile == BackdropBlur.Profile.UNIFORM) {
                    controls = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                }
                sampleCanvas = new Canvas(tracks);
                pixels = new int[width * height];
                scratch = new int[pixels.length];
            }
            long now = SystemClock.uptimeMillis();
            boolean moving = profile == BackdropBlur.Profile.UNIFORM ? config.animateThemeFrost() : config.animateFrost();
            DrawAction action = decideDraw(
                    originalAlpha, false, true, true, sourceW, sourceH,
                    true, true, false, buffersReady, moving, config.frostedInterval(), now
            );
            if (action == DrawAction.SAMPLE_AND_DRAW) {
                com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.FROSTED_CAPTURE.record();
                tracks.eraseColor(0xFF151B26);
                int saved = sampleCanvas.save();
                sampleCanvas.scale(width / (float) sourceW, height / (float) sourceH);
                source.draw(sampleCanvas);
                sampleCanvas.restoreToCount(saved);
                tracks.getPixels(pixels, 0, width, 0, 0, width, height);
                BackdropBlur.apply(pixels, scratch, width, height, config.radius() + 1, profile);
                tracks.setPixels(pixels, 0, width, 0, 0, width, height);
                if (controls != null) {
                    BackdropBlur.apply(pixels, scratch, width, height, (config.radius() + 1) * 2);
                    controls.setPixels(pixels, 0, width, 0, 0, width, height);
                }
                recordSampled(now);
            }
            if (destination == null) destination = new RectF();
            source.getLocationOnScreen(sourcePosition);
            target.getLocationOnScreen(targetPosition);
            float left = sourcePosition[0] - targetPosition[0];
            float top = sourcePosition[1] - targetPosition[1];
            destination.set(left, top, left + sourceW, top + sourceH);
            int saved = canvas.save();
            canvas.clipRect(bounds);
            try {
                canvas.drawBitmap(elevated && controls != null ? controls : tracks, null, destination, paint);
                paint.setColor(0xff000000);
                int scrim = config.scrimAlpha();
                if (profile == BackdropBlur.Profile.SHEET) {
                    scrim = Math.max(scrim, config.highContrast() ? 196 : 160);
                }
                paint.setAlpha(Math.round(scrim * originalAlpha / 255f));
                canvas.drawRect(bounds, paint);
            } finally {
                canvas.restoreToCount(saved);
            }
        } catch (Throwable error) {
            release();
            // A lyrics background may require a hardware canvas. Keep failures local to that dialog.
            if (profile == BackdropBlur.Profile.SHEET) unsupportedSource = true;
            else com.lenerd46.spotifyplus.features.AppearanceController.disableCapture();
            drawFallback(canvas, bounds, paint, config, originalAlpha);
        } finally {
            paint.setAlpha(originalAlpha);
        }
    }

    public void release() {
        unsupportedSource = false;
        // A sheet display list can still reference the previous frame after a resize.
        if (profile == BackdropBlur.Profile.UNIFORM) {
            if (tracks != null) tracks.recycle();
            if (controls != null) controls.recycle();
        }
        tracks = controls = null;
        sampleCanvas = null;
        pixels = scratch = null;
        sampledAt = 0;
    }
}
