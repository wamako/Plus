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
    private final RectF destination = new RectF();
    private long sampledAt;
    private boolean unsupportedSource;

    void markDirty() { sampledAt=0; }

    public boolean canSample() { return !unsupportedSource; }

    public void draw(Canvas canvas, View source, View target, RectF bounds, Paint paint, boolean elevated) {
        var config = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig();
        int originalAlpha=paint.getAlpha();
        if(originalAlpha==0) return;
        if (com.lenerd46.spotifyplus.features.GlassBackdrop.isCapturing()) {
            paint.setColor(config.surface(0xff151b26));
            paint.setAlpha(originalAlpha);
            canvas.drawRect(bounds,paint);
            return;
        }
        if (unsupportedSource || !config.captureEnabled() || source == null || !target.hasWindowFocus() || !target.isShown()
                || source.getWidth() == 0 || source.getHeight() == 0) {
            if(!config.captureEnabled() || source==null || !target.hasWindowFocus()) release();
            paint.setColor(config.surface(0xff151b26));
            paint.setAlpha(originalAlpha);
            canvas.drawRect(bounds, paint);
            return;
        }
        try {
            float density = source.getResources().getDisplayMetrics().density;
            int width = Math.max(2, Math.round(source.getWidth() / ((config.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.QUALITY ? 10f : 12f) * density)));
            int height = Math.max(2, Math.round(source.getHeight() / ((config.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.QUALITY ? 10f : 12f) * density)));
            width = Math.min(config.maxEdge(), width);
            height = Math.min(config.maxEdge(), height);
            if (tracks == null || tracks.getWidth() != width || tracks.getHeight() != height) {
                release();
                tracks = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                if (profile == BackdropBlur.Profile.UNIFORM) controls = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                sampleCanvas = new Canvas(tracks);
                pixels = new int[width * height];
                scratch = new int[pixels.length];
            }
            long now = SystemClock.uptimeMillis();
            boolean moving = profile==BackdropBlur.Profile.UNIFORM ? config.animateThemeFrost() : config.animateFrost();
            if (sampledAt == 0 || moving && now - sampledAt >= config.frostedInterval()) {
                com.lenerd46.spotifyplus.features.AppearanceDiagnostics.Work.FROSTED_CAPTURE.record();
                tracks.eraseColor(0xFF151B26);
                int saved = sampleCanvas.save();
                sampleCanvas.scale(width / (float) source.getWidth(), height / (float) source.getHeight());
                source.draw(sampleCanvas);
                sampleCanvas.restoreToCount(saved);
                tracks.getPixels(pixels, 0, width, 0, 0, width, height);
                BackdropBlur.apply(pixels, scratch, width, height, config.radius()+1, profile);
                tracks.setPixels(pixels, 0, width, 0, 0, width, height);

                if (controls != null) {
                    BackdropBlur.apply(pixels, scratch, width, height, (config.radius()+1)*2);
                    controls.setPixels(pixels, 0, width, 0, 0, width, height);
                }
                sampledAt = now;
            }
            source.getLocationOnScreen(sourcePosition);
            target.getLocationOnScreen(targetPosition);
            float left = sourcePosition[0] - targetPosition[0];
            float top = sourcePosition[1] - targetPosition[1];
            destination.set(left, top, left + source.getWidth(), top + source.getHeight());
            int saved = canvas.save();
            canvas.clipRect(bounds);

            try {
                canvas.drawBitmap(elevated && controls!=null ? controls : tracks, null, destination, paint);
                paint.setColor(0xff000000);
                int scrim = config.scrimAlpha();
                if (profile == BackdropBlur.Profile.SHEET) scrim = Math.max(scrim, config.highContrast() ? 196 : 160);
                paint.setAlpha(Math.round(scrim*originalAlpha/255f));
                canvas.drawRect(bounds, paint);
            } finally { canvas.restoreToCount(saved); }
        } catch (Throwable error) {
            release();
            // A lyrics background may require a hardware canvas. Keep failures local to that dialog.
            if (profile == BackdropBlur.Profile.SHEET) unsupportedSource = true;
            else com.lenerd46.spotifyplus.features.AppearanceController.disableCapture();
            paint.setColor(config.surface(0xff151b26));
            paint.setAlpha(originalAlpha);
            canvas.drawRect(bounds,paint);
        } finally { paint.setAlpha(originalAlpha); }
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
