package com.lenerd46.spotifyplus.features;

import android.content.Context;
import com.lenerd46.spotifyplus.theme.PlayerGlassTint;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import android.graphics.*;
import android.media.Image;
import android.media.ImageReader;
import android.view.View;
import android.widget.FrameLayout;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

/** Offscreen Android 12+ hardware test. No Spotify activity or window capture required. */
final class SharedBackdropFixture {
    private static class Tile extends View {
        int records;
        boolean dirty;
        Tile(Context context) { super(context); }
        @Override public boolean isShown() { return true; }
        @Override public boolean isDirty() { return dirty; }
        @Override public void getLocationInWindow(int[] xy) {
            xy[0]=getLeft()+12;
            xy[1]=getTop()+24;
        }
        @Override protected void onDraw(Canvas canvas) {
            assertTrue(GlassBackdrop.isCapturing());
            records++;
            canvas.drawColor(Color.RED);
            Paint paint=new Paint();
            paint.setColor(Color.BLUE);
            canvas.drawRect(0,400,480,640,paint);
        }
    }

    static void verify(Context context) {
        FrameLayout root=new FrameLayout(context);
        Tile feed=new Tile(context), player=new Tile(context), nav=new Tile(context);
        FrameLayout emptyOverlay=new FrameLayout(context) {
            @Override public boolean isShown() { return true; }
            @Override public void getLocationInWindow(int[] xy) {
                xy[0]=getLeft()+12;
                xy[1]=getTop()+24;
            }
        };
        root.addView(feed);
        root.addView(emptyOverlay);
        root.addView(player);
        root.addView(nav);
        feed.layout(0,0,480,640);
        emptyOverlay.layout(0,0,480,640);
        player.layout(40,240,440,400);
        nav.layout(20,400,460,560);
        List<View> targets=Arrays.asList(nav,player);
        var config=AppearanceProfiles.resolve(Collections.emptyMap(),AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        SharedGlassBackdrop cache=new SharedGlassBackdrop();
        assertTrue(cache.prepare(targets,config,1,0));
        assertFalse(cache.prepare(targets,config,1,500));
        assertEquals(1,feed.records);
        assertEquals(0,player.records+nav.records);
        assertFalse(GlassBackdrop.isCapturing());
        assertFalse(cache.draw(new Canvas(),player));
        checkPixels(cache,player,nav);
        assertTrue(cache.prepare(targets,config,2,510));
        feed.dirty=true;
        assertFalse(cache.prepare(targets,config,2,520));
        feed.dirty=false;
        assertEquals(config.captureIntervalMs()-10,cache.remaining(520,config.captureIntervalMs()));
        assertTrue(cache.prepare(targets,config,2,510+config.captureIntervalMs()));
        assertEquals(3,feed.records);
        nav.offsetTopAndBottom(8);
        assertTrue(cache.prepare(targets,config,2,800));
        var opaque=AppearanceProfiles.resolve(Collections.singletonMap("reduced_transparency_mode","on"),
                AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        assertTrue(cache.prepare(targets,opaque,3,810));
        assertFalse(cache.available());
        assertTrue(cache.prepare(targets,config,3,820));
        player.setScaleX(.8f);
        assertTrue(cache.prepare(targets,config,3,830));
        assertFalse(cache.available());
        player.setScaleX(1f);
        assertTrue(cache.prepare(targets,config,3,840));
        assertTrue(cache.clear());
        assertFalse(cache.available());
        root.removeView(feed);
        assertFalse(cache.prepare(targets,config,3,900));
        assertFalse(cache.available());
    }

    private static void checkTintPatch(Canvas canvas, PlayerGlassTint colors) {
        canvas.save();
        canvas.clipRect(0,0,80,160);
        canvas.drawColor(0xff121212);
        Paint paint=new Paint();
        paint.setColor(Color.WHITE);
        canvas.drawRect(40,0,80,160,paint);
        PlayerGlass.draw(canvas,colors,255,paint,PlayerGlass.gradient(colors,0,80));
        canvas.drawColor(colors.fallback().sheenContrastOverlay());
        canvas.restore();
    }

    private static int pixel(Image.Plane plane,int x,int y) {
        int offset=x*plane.getPixelStride()+y*plane.getRowStride();
        var data=plane.getBuffer();
        return Color.rgb(data.get(offset)&255,data.get(offset+1)&255,data.get(offset+2)&255);
    }

    private static void checkPixels(SharedGlassBackdrop cache, View player, View nav) {
        var config=AppearanceProfiles.resolve(Collections.emptyMap(),AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        var purple=PlayerGlassTint.resolve(config,true,0xff391558,0xff6938a2,0xffb387ff);
        RenderNode output=new RenderNode("Two crops");
        output.setPosition(0,0,400,320);
        RecordingCanvas canvas=output.beginRecording();
        try {
            canvas.save();
            canvas.clipRect(0,0,400,160);
            assertTrue(cache.draw(canvas,player));
            checkTintPatch(canvas,purple);
            canvas.restore();
            canvas.translate(0,160);
            canvas.clipRect(0,0,400,160);
            assertTrue(cache.draw(canvas,nav));
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                // Compare adjacent columns of the same horizontal red/blue transition.
                canvas.save();
                canvas.clipRect(240,0,400,160);
                GlassLens lens=new GlassLens(100);
                long before=AppearanceDiagnostics.Work.LENS_RECORD.total();
                assertTrue(lens.draw(canvas,cache,nav,80f));
                assertTrue(lens.draw(canvas,cache,nav,80f));
                assertEquals(before+1,AppearanceDiagnostics.Work.LENS_RECORD.total());
                canvas.restore();
            }
            checkTintPatch(canvas,purple);
        } finally {
            output.endRecording();
        }
        try (ImageReader reader=ImageReader.newInstance(400,320,PixelFormat.RGBA_8888,2)) {
            HardwareRenderer renderer=new HardwareRenderer();
            try {
                renderer.setSurface(reader.getSurface());
                renderer.setContentRoot(output);
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
                try (Image image=reader.acquireLatestImage()) {
                    assertNotNull(image);
                    Image.Plane plane=image.getPlanes()[0];
                    for (int y : new int[]{80,240}) {
                        int dark=pixel(plane,20,y), bright=pixel(plane,60,y);
                        assertTrue(Color.blue(dark)>Color.green(dark));
                        assertTrue(Color.blue(bright)>Color.green(bright));
                        assertTrue(ThemeContrast.luminance(bright)>ThemeContrast.luminance(dark)+.08);
                        assertTrue(ThemeContrast.ratio(Color.WHITE,bright)>=4.5);
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        int plain=pixel(plane,200,161), lens=pixel(plane,280,161);
                        assertTrue("Missing reflection", Color.green(lens)>Color.green(plain)+5);
                        assertTrue("Expected a shift into blue below the boundary",
                                Color.blue(lens)-Color.red(lens)>Color.blue(plain)-Color.red(plain)+5);
                        assertEquals(pixel(plane,200,240),pixel(plane,280,240));
                    }
                    int x=200*plane.getPixelStride(), row=plane.getRowStride();
                    assertTrue((plane.getBuffer().get(x+80*row)&255)>200);
                    assertTrue((plane.getBuffer().get(x+240*row+2)&255)>200);
                    int edge=plane.getBuffer().get(x+160*row)&255;
                    assertTrue("Expected a blurred boundary, red="+edge,edge>20 && edge<235);
                }
            } finally {
                renderer.destroy();
            }
        }
    }
}
