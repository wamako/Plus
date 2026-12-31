package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GlassControlsTest {
    private static class Item extends FrameLayout {
        Item(Context context) { super(context); }
        @Override public void getLocationInWindow(int[] xy) {
            xy[0] = getLeft()+20;
            xy[1] = getTop()+12;
        }
    }

    private static void render(GlassControls controls, View bar, Bitmap output) {
        controls.update(bar);
        output.eraseColor(0);
        controls.draw(new Canvas(output),255);
    }

    @Test public void followsNativeStateWithoutChangingActionsOrLayout() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            Context context = instrumentation.getTargetContext();
            var config = AppearanceProfiles.resolve(Collections.singletonMap("reduced_motion_mode","on"),
                    AppearanceProfiles.SystemAccessibilityState.DEFAULT);
            Item bar = new Item(context), left = new Item(context), right = new Item(context);
            View label = new View(context);
            right.addView(label);
            bar.addView(right);
            bar.addView(left);
            bar.layout(0,0,240,72);
            left.layout(0,0,100,72);
            right.layout(100,0,240,72);
            int[] clicks = {0};
            left.setOnClickListener(v -> clicks[0]++);
            right.setClickable(true);
            label.setSelected(true);
            GlassControls nav = new GlassControls(true,1,config,bar::invalidate);
            nav.palette(0xffab76f0,0x12ffffff);
            Bitmap output = Bitmap.createBitmap(240,72,Bitmap.Config.ARGB_8888);
            render(nav,bar,output);
            int purple = output.getPixel(170,36);
            assertNotEquals(0,purple);
            assertEquals(0,output.getPixel(50,36));
            assertEquals(0,output.getPixel(101,36));
            nav.palette(0xff66cc77,0x12ffffff);
            render(nav,bar,output);
            assertNotEquals(purple,output.getPixel(170,36));

            left.setActivated(true);
            render(nav,bar,output);
            assertEquals(0,output.getPixel(50,36));
            assertEquals(0,output.getPixel(170,36));
            label.setSelected(false);
            render(nav,bar,output);
            assertNotEquals(0,output.getPixel(50,36));
            assertEquals(0,output.getPixel(170,36));

            GlassControls player = new GlassControls(false,1,config,bar::invalidate);
            player.palette(0xffab76f0,0);
            right.setPressed(true);
            render(player,bar,output);
            assertNotEquals(0,output.getPixel(170,36));
            assertEquals(0,output.getPixel(50,36));
            right.setPressed(false);
            render(player,bar,output);
            assertEquals(0,output.getPixel(170,36));
            left.setVisibility(View.GONE);
            render(nav,bar,output);
            assertEquals(0,output.getPixel(50,36));
            left.setVisibility(View.VISIBLE);
            assertTrue(left.performClick());
            assertEquals(1,clicks[0]);
            assertEquals(100,left.getWidth());
            assertEquals(100,right.getLeft());
            output.recycle();
        });
    }
}
