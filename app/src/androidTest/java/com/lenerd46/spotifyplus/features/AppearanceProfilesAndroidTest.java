package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.lenerd46.spotifyplus.features.AppearanceProfiles.*;

@RunWith(AndroidJUnit4.class)
public class AppearanceProfilesAndroidTest {
    private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void captureRespectsBoundsAndOpaqueMode() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            FrameLayout root=new FrameLayout(context);
            root.setBackgroundColor(Color.BLACK);
            View foreground=new View(context);
            root.addView(foreground,new FrameLayout.LayoutParams(-1,-1));
            root.measure(View.MeasureSpec.makeMeasureSpec(2000,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000,View.MeasureSpec.EXACTLY));
            root.layout(0,0,2000,1000);
            var quality=resolve(Map.of("schema_version",1,"preset","quality"),SystemAccessibilityState.DEFAULT);
            Bitmap bitmap=GlassBackdrop.capture(foreground,quality,null);
            assertNotNull(bitmap);
            assertTrue(bitmap.getWidth()<=240);
            assertSame(bitmap,GlassBackdrop.capture(foreground,quality,bitmap));
            bitmap.recycle();
            var opaque=resolve(Map.of("schema_version",1,"reduced_transparency_mode","on"),SystemAccessibilityState.DEFAULT);
            assertNull(GlassBackdrop.capture(foreground,opaque,null));
        });
    }

    @Test public void previewCancelAndApplyAreTransactional() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            AppearanceController.initialize(context);
            SharedPreferences prefs=context.getSharedPreferences(AppearanceController.STORE,Context.MODE_PRIVATE);
            Map<String,?> before=prefs.getAll();
            long session=AppearanceController.beginPreview();
            AppearanceController.updatePreview(session,"preset","quality");
            assertTrue(AppearanceController.updatePreview(session,"glass_style","artwork"));
            assertEquals(Style.ARTWORK,AppearanceController.getActiveConfig().style());
            assertEquals(before,prefs.getAll());
            AppearanceController.cancelPreview(session);
            assertEquals(before,prefs.getAll());
            assertFalse(AppearanceController.applyPreview(session));
            long next=AppearanceController.beginPreview();
            AppearanceController.updatePreview(next,"preset","performance");
            assertTrue(AppearanceController.updatePreview(next,"glass_style","crystal"));
            AppearanceController.resetOverrides(next);
            assertTrue(AppearanceController.applyPreview(next));
            assertEquals("crystal",prefs.getString("glass_style",null));
            assertEquals("performance",prefs.getString("preset",null));
            assertTrue(AppearanceController.restoreProfile(context,before));
        });
    }

    @Test public void previewRepaintsAndRespectsOpaqueMode() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            GlassPreview sample=new GlassPreview(context);
            Bitmap output=Bitmap.createBitmap(640,160,Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas=new android.graphics.Canvas(output);
            sample.measure(View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(160,View.MeasureSpec.EXACTLY));
            sample.layout(0,0,640,160);
            for (Style style : Style.values()) {
                sample.update(resolve(Map.of("enabled",true,"glass_style",style.key()),SystemAccessibilityState.DEFAULT));
                output.eraseColor(0);
                sample.draw(canvas);
                assertTrue(sample.getText().toString().contains(style.label));
                assertEquals(255,Color.alpha(output.getPixel(320,80)));
                assertEquals(0,output.getPixel(0,0));
            }
            sample.update(resolve(Map.of("enabled",true,"reduced_transparency_mode","on"),SystemAccessibilityState.DEFAULT));
            assertTrue(sample.getText().toString().contains("Opaque"));
            output.recycle();
        });
    }

    @Test public void profileBackupTypesRoundTrip() throws Exception {
        Map<String,Object> profile=Map.ofEntries(
                Map.entry("schema_version",1),Map.entry("enabled",true),
                Map.entry("preset","quality"),Map.entry("glass_style","frosted"),Map.entry("override_blur_level",2),
                Map.entry("override_glass_intensity",73),Map.entry("override_scrim_opacity",204),
                Map.entry("override_capture_interval_ms",250),Map.entry("override_artwork_gradients",0),
                Map.entry("override_background_motion",1),Map.entry("amoled_enabled",true),
                Map.entry("contrast_mode","high"),Map.entry("reduced_transparency_mode","off"),
                Map.entry("reduced_motion_mode","on"),Map.entry("player",false));
        SharedPreferences fixture=context.getSharedPreferences("appearance_backup_roundtrip_fixture",Context.MODE_PRIVATE);
        SharedPreferences.Editor editor=fixture.edit().clear();
        for (var entry : profile.entrySet()) {
            Object serialized=com.lenerd46.spotifyplus.api2.StorageBackupHelper.serializePrefValue(entry.getValue());
            com.lenerd46.spotifyplus.api2.StorageBackupHelper.applyPrefEntry(editor,entry.getKey(),serialized);
        }
        try {
            assertTrue(editor.commit());
            assertEquals(profile,fixture.getAll());
            assertEquals(resolve(profile,SystemAccessibilityState.DEFAULT),resolve(fixture.getAll(),SystemAccessibilityState.DEFAULT));
        } finally { fixture.edit().clear().commit(); }
    }

    @Test public void backupRestoreInvalidatesPendingApplyAndStaleEditorCannotSupersede() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            AppearanceController.initialize(context);
            SharedPreferences prefs=context.getSharedPreferences(AppearanceController.STORE,Context.MODE_PRIVATE);
            Map<String,?> before=prefs.getAll();
            try {
                long old=AppearanceController.beginPreview();
                AppearanceController.updatePreview(old,"preset","quality");
                long active=AppearanceController.beginPreview();
                assertFalse(AppearanceController.updatePreview(old,"preset","performance"));
                assertEquals(0,AppearanceController.beginPreviewIfIdle());
                AppearanceController.updatePreview(active,"override_blur_level",3);
                assertTrue(AppearanceController.restoreProfile(context,Map.of("schema_version",1,"preset","performance")));
                assertFalse(AppearanceController.applyPreview(active));
                assertFalse(prefs.contains("override_blur_level"));
                assertEquals("performance",prefs.getString("preset",null));
                long fresh=AppearanceController.beginPreviewIfIdle();
                assertTrue(fresh!=0);
                AppearanceController.cancelPreview(fresh);
            } finally {
                assertTrue(AppearanceController.restoreProfile(context,before));
            }
        });
    }
}
