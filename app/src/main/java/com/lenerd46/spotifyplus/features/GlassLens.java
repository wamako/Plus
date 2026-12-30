package com.lenerd46.spotifyplus.features;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.view.View;

/** Per-control optical pass over the shared, already blurred strip. Never records foreground views. */
@TargetApi(33)
final class GlassLens {
    private static final String SOURCE = """
            uniform shader backdrop;
            uniform float2 extent;
            uniform float radius;
            uniform float strength;
            uniform float density;

            half4 main(float2 p) {
                // Signed distance and outward normal of the inset rounded clip.
                float2 pos = p - extent * 0.5;
                float2 q = abs(pos) - (extent * 0.5 - 0.7 - radius);
                float2 corner = max(q, float2(0.0));
                float len = length(corner);
                float depth = radius - len - min(max(q.x, q.y), 0.0);
                float band = min(radius * 0.82, 14.0 * density);
                if (depth >= band) return backdrop.eval(p);

                float2 normal = sign(pos) * corner / max(len, 0.001);
                float edge = 1.0 - smoothstep(0.0, band, depth);
                float2 samplePos = p - normal * (0.58 * band * strength * edge);
                half4 color = backdrop.eval(clamp(samplePos, float2(0.5), extent - 0.5));

                // Upper-left key light and weaker opposing glint. Preserve premultiplied alpha.
                float light = dot(normal, float2(-0.6, -0.8));
                float rim = 1.0 - smoothstep(0.0, min(band, 2.4 * density), depth);
                float glint = (0.10 + max(light, -0.55 * light)) * (0.54 * rim + 0.09 * edge);
                color.rgb = mix(color.rgb, color.aaa, half(glint * strength));
                return color;
            }
            """;

    private final RenderNode crop = new RenderNode("Plus glass lens");
    private final RuntimeShader shader = new RuntimeShader(SOURCE);
    private int width, height;
    private int intensity = -1;
    private final int[] position = new int[2];
    private int cropX, cropY;
    private SharedGlassBackdrop recorded;
    private long revision;
    private float radius, density;

    GlassLens(int intensity) {
        setIntensity(intensity);
    }

    void setIntensity(int intensity) {
        if (this.intensity == intensity) return;
        this.intensity = intensity;
        shader.setFloatUniform("strength", intensity / 100f);
        recorded = null;
        if (width > 0 && height > 0) {
            crop.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "backdrop"));
        }
    }

    void release() {
        crop.setRenderEffect(null);
        if (crop.hasDisplayList()) crop.discardDisplayList();
        recorded = null;
        width = 0;
        height = 0;
        radius = 0f;
        density = 0f;
    }

    boolean draw(Canvas canvas, SharedGlassBackdrop shared, View view, float cornerRadius) {
        if (!shared.available() || GlassBackdrop.isCapturing() || !prepare(canvas,view,cornerRadius)) return false;
        // Press and selection redraws change only the foreground. Reuse the filtered layer
        // until the strip, crop position or geometry changes.
        view.getLocationInWindow(position);
        if (recorded==shared && revision==shared.revision() && cropX==position[0]
                && cropY==position[1] && crop.hasDisplayList()) {
            canvas.drawRenderNode(crop);
            return true;
        }
        recorded=null;
        RecordingCanvas input = crop.beginRecording();
        try {
            if (!shared.draw(input, view)) return false;
        } finally {
            crop.endRecording();
        }
        recorded=shared;
        revision=shared.revision();
        cropX=position[0];
        cropY=position[1];
        AppearanceDiagnostics.Work.LENS_RECORD.record();
        canvas.drawRenderNode(crop);
        return true;
    }

    boolean preview(Canvas canvas, View view, Bitmap image, Rect bounds, Paint paint) {
        if (!prepare(canvas,view,bounds.height()*.5f)) return false;
        recorded=null;
        RecordingCanvas input = crop.beginRecording();
        try {
            input.drawBitmap(image,null,bounds,paint);
        } finally {
            crop.endRecording();
        }
        canvas.drawRenderNode(crop);
        return true;
    }

    private boolean prepare(Canvas canvas, View view, float cornerRadius) {
        int w = view.getWidth(), h = view.getHeight();
        float r = Math.min(cornerRadius, Math.min(w, h) * .5f - .7f);
        float scale = view.getResources().getDisplayMetrics().density;
        if (r < 1f || !canvas.isHardwareAccelerated()) return false;
        if (w != width || h != height || radius != r || density != scale) {
            recorded=null;
            crop.setPosition(0, 0, w, h);
            shader.setFloatUniform("extent", (float) w, (float) h);
            shader.setFloatUniform("radius", r);
            shader.setFloatUniform("density", scale);
            crop.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "backdrop"));
            width = w;
            height = h;
            radius = r;
            density = scale;
        }
        return true;
    }
}
