package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Map;
import static org.junit.Assert.*;
import static com.lenerd46.spotifyplus.features.LayoutProfiles.*;

@RunWith(AndroidJUnit4.class)
public class LayoutProfilesAndroidTest {
    private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();

    private Context fixture(float fontScale) {
        Configuration configuration=new Configuration(context.getResources().getConfiguration());
        configuration.fontScale=fontScale;
        return new ContextWrapper(context.createConfigurationContext(configuration)) {
            @Override public SharedPreferences getSharedPreferences(String name,int mode) {
                return super.getSharedPreferences(name.equals(LayoutPreferences.STORE) ?
                        "item29_layout_test_fixture" : name,mode);
            }
        };
    }

    @Test public void persistAndMigrateWithoutMutatingAppearanceOrForeignKeys() {
        Context owner=fixture(1);
        SharedPreferences store=owner.getSharedPreferences(LayoutPreferences.STORE,Context.MODE_PRIVATE);
        Map<String,?> appearance=context.getSharedPreferences(AppearanceController.STORE,Context.MODE_PRIVATE).getAll();
        Map<String,?> host=context.getSharedPreferences("SpotifyPlus",Context.MODE_PRIVATE).getAll();
        try {
            assertTrue(store.edit().clear().putString("future_extra","retain").putInt("density",42).commit());
            assertEquals(DEFAULT,LayoutPreferences.load(owner));
            Profile profile=new Profile(Density.SPACIOUS,Width.FULL);
            assertTrue(LayoutPreferences.save(owner,profile));
            assertEquals(profile,LayoutPreferences.load(owner));
            assertEquals("retain",store.getString("future_extra",null));
            assertEquals(1,store.getInt("schema_version",0));
            assertTrue(store.edit().putInt("schema_version",2).commit());
            assertEquals(DEFAULT,LayoutPreferences.load(owner));
            Map<String,?> future=store.getAll();
            assertFalse(LayoutPreferences.save(owner,DEFAULT));
            assertEquals(future,store.getAll());
            assertEquals(appearance,context.getSharedPreferences(AppearanceController.STORE,Context.MODE_PRIVATE).getAll());
            assertEquals(host,context.getSharedPreferences("SpotifyPlus",Context.MODE_PRIVATE).getAll());
        } finally { store.edit().clear().commit(); }
    }

    @Test public void paneReflowsAndRetainsInputAndMinimumTarget() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context owner=fixture(1);
            SharedPreferences store=owner.getSharedPreferences(LayoutPreferences.STORE,Context.MODE_PRIVATE);
            try {
                assertTrue(LayoutPreferences.save(owner,new Profile(Density.SPACIOUS,Width.ADAPTIVE)));
                LayoutUi.Pane pane=new LayoutUi.Pane(owner,false);
                EditText input=new EditText(owner);
                input.setText("17.5");
                LayoutUi.AdaptiveRow row=new LayoutUi.AdaptiveRow(owner,340,8);
                Button button=LayoutUi.button(owner,"An action with a longer label",()->{});
                row.addView(button);
                row.addView(input);
                pane.addView(row,new LinearLayout.LayoutParams(-1,-2));
                FrameLayout frame=new FrameLayout(owner);
                frame.addView(pane,new FrameLayout.LayoutParams(-1,-1,android.view.Gravity.CENTER_HORIZONTAL));
                measure(frame,owner,390);
                assertEquals(LayoutUi.dp(owner,390),pane.getMeasuredWidth(),1);
                measure(frame,owner,800);
                assertEquals(LayoutUi.dp(owner,600),pane.getMeasuredWidth(),1);
                assertEquals(LinearLayout.HORIZONTAL,row.getOrientation());
                measure(frame,owner,1000);
                assertEquals(LayoutUi.dp(owner,720),pane.getMeasuredWidth(),1);
                measure(frame,owner,320);
                assertEquals(LinearLayout.VERTICAL,row.getOrientation());
                assertSame(input,row.getChildAt(1));
                assertEquals("17.5",input.getText().toString());
                assertTrue(button.getMeasuredHeight()>=LayoutUi.dp(owner,64));
                Context large=fixture(1.5f);
                LayoutUi.Pane largePane=new LayoutUi.Pane(large,false);
                LayoutUi.AdaptiveRow largeRow=new LayoutUi.AdaptiveRow(large,340,8);
                largeRow.addView(LayoutUi.button(large,"Long label that should wrap",()->{}));
                largePane.addView(largeRow,new LinearLayout.LayoutParams(-1,-2));
                measure(largePane,large,800);
                assertEquals(LayoutUi.dp(large,800),largePane.getMeasuredWidth(),1);
                assertEquals(LinearLayout.VERTICAL,largeRow.getOrientation());
            } finally { store.edit().clear().commit(); }
        });
    }

    @Test public void nativeEditorSelectionAndPreviewRemainIndependent() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context owner=fixture(1);
            SharedPreferences store=owner.getSharedPreferences(LayoutPreferences.STORE,Context.MODE_PRIVATE);
            try {
                assertTrue(store.edit().clear().commit());
                LinearLayout root=FeatureSheets.column(owner);
                LayoutSettings.Session session=new LayoutSettings.Session(owner);
                new LayoutSettings.Editor(root,session);
                android.widget.RadioGroup density=findGroup(root,3,"Compact");
                android.widget.RadioGroup width=findGroup(root,2,"Adaptive");
                android.widget.RadioGroup windows=findGroup(root,3,"Phone");
                assertNotNull(density);
                assertNotNull(width);
                assertNotNull(windows);
                density.getChildAt(0).performClick();
                assertEquals(density.getChildAt(0).getId(),density.getCheckedRadioButtonId());
                assertEquals(Density.COMPACT,session.draft.current().density());
                density.getChildAt(2).performClick();
                assertEquals(density.getChildAt(2).getId(),density.getCheckedRadioButtonId());
                width.getChildAt(1).performClick();
                assertEquals(Width.FULL,session.draft.current().width());
                windows.getChildAt(2).performClick();
                assertEquals(1000,session.previewWidth);
                assertEquals(DEFAULT,LayoutPreferences.load(owner));
                measure(root,owner,390);
                measure(root,owner,800);
                assertEquals(new Profile(Density.SPACIOUS,Width.FULL),session.draft.current());
                assertEquals(density.getChildAt(2).getId(),density.getCheckedRadioButtonId());
            } finally { store.edit().clear().commit(); }
        });
    }

    private static android.widget.RadioGroup findGroup(View view,int count,String firstLabel) {
        if(view instanceof android.widget.RadioGroup group&&group.getChildCount()==count&&
                group.getChildAt(0) instanceof android.widget.RadioButton button&&
                button.getText().toString().startsWith(firstLabel)) return group;
        if(view instanceof android.view.ViewGroup parent) {
            for(int i=0;i<parent.getChildCount();i++) {
                android.widget.RadioGroup found=findGroup(parent.getChildAt(i),count,firstLabel);
                if(found!=null)return found;
            }
        }
        return null;
    }
    @Test public void sheetControlsKeepDraftSelectionAndTapTargetsWhenRemeasured() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context owner = fixture(1.6f);
            LinearLayout card = SheetStyle.card(owner);
            EditText duration = new EditText(owner);
            SheetStyle.field(duration);
            duration.setText("12.5");
            card.addView(duration);
            LinearLayout options = new LayoutUi.AdaptiveRow(owner, 240, 8);
            Button minutes = SheetStyle.choice(owner, "Minutes", () -> {});
            Button hours = SheetStyle.choice(owner, "Hours", () -> {});
            SheetStyle.select(hours, true);
            options.addView(minutes);
            options.addView(hours);
            card.addView(options);
            int[] clicks = {0};
            Button load = SheetStyle.action(owner, "Load current song", () -> clicks[0]++);
            card.addView(load);
            assertEquals("plus:card", card.getTag());
            assertEquals("plus:action", load.getTag());
            assertNull(hours.getTag());
            for (int width : new int[]{320, 800, 320}) {
                measure(card, owner, width);
                assertEquals("12.5", duration.getText().toString());
                assertTrue(hours.isSelected());
                assertFalse(minutes.isSelected());
                for (View control : new View[]{duration, minutes, hours, load})
                    assertTrue(control.getMeasuredHeight() >= LayoutUi.dp(owner, MIN_TOUCH_DP));
            }
            assertTrue(load.performClick());
            assertEquals(1, clicks[0]);
        });
    }

    private static void measure(View view,Context context,int width) {
        int pixels=LayoutUi.dp(context,width);
        int height=LayoutUi.dp(context,800);
        view.measure(View.MeasureSpec.makeMeasureSpec(pixels,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        view.layout(0,0,pixels,height);
    }
}

