package com.lenerd46.spotifyplus.features;

import android.content.Context;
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
        root.addView(feed);
        root.addView(player);
        root.addView(nav);
        feed.layout(0,0,480,640);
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

    private static void checkPixels(SharedGlassBackdrop cache, View player, View nav) {
        RenderNode output=new RenderNode("Two crops");
        output.setPosition(0,0,400,320);
        RecordingCanvas canvas=output.beginRecording();
        try {
            canvas.save();
            canvas.clipRect(0,0,400,160);
            assertTrue(cache.draw(canvas,player));
            canvas.restore();
            canvas.translate(0,160);
            canvas.clipRect(0,0,400,160);
            assertTrue(cache.draw(canvas,nav));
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
