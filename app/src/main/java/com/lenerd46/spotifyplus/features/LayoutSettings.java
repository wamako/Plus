package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import static com.lenerd46.spotifyplus.features.LayoutProfiles.*;

/** Premium layout editor with a local sample and an independently saved draft. */
public final class LayoutSettings {
    private LayoutSettings() {}

    public static void show() {
        Activity activity = References.currentActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(() -> {
            Session session=new Session(activity);
            LayoutUi.recreateWith(activity,(owner,dismiss)->FeatureSheets.showLayoutEditor("Layout",
                    root->new Editor(root,session),dismiss));
        });
    }

    static final class Session {
        final Draft draft;
        int previewWidth;
        Session(Context activity) {
            draft=new Draft(LayoutPreferences.load(activity));
            int width=activity.getResources().getConfiguration().screenWidthDp;
            previewWidth=width>=840?1000:width>=600?800:390;
        }
    }
    static final class Editor {
        private final Context context;
        private final Session session;
        private final Draft draft;
        private final RadioGroup density, width, windows;
        private final RadioButton[] densityButtons = new RadioButton[Density.values().length];
        private final android.graphics.drawable.Drawable[] densityIndicators = new android.graphics.drawable.Drawable[densityButtons.length];
        private final RadioButton[] widthButtons = new RadioButton[Width.values().length];
        private final RadioButton[] windowButtons = new RadioButton[3];
        private final android.graphics.drawable.Drawable[] windowIndicators = new android.graphics.drawable.Drawable[windowButtons.length];
        private final TextView summary, widthInfo, status;
        private final PreviewFrame preview;
        private final LinearLayout sample;
        private final Button apply, discard, reset;
        private final int accent, normal, selected, border, text;
        private float lastFont = -1;

        Editor(LinearLayout root, Session session) {
            context = root.getContext();
            this.session = session;
            draft = session.draft;
            var appearance = AppearanceController.getActiveConfig();
            int[] palette = com.lenerd46.spotifyplus.hooks.ThemeHook.settingsPalette();
            normal = palette[1];
            selected = ThemeContrast.blend(normal, palette[3], .16f);
            accent = ThemeContrast.ensure(palette[3], selected, palette[2], 3);
            border = ThemeContrast.ensure(0xff62756d, normal, Color.WHITE, 3);
            text = ThemeContrast.ensure(palette[2], normal, Color.WHITE, appearance.highContrast() ? 7 : 4.5);
            root.setBackgroundColor(palette[0]);

            TextView description = label("Personalize control spacing and content width for supported Plus pages.", 15);
            root.addView(description);

            LayoutUi.AdaptiveRow columns = new LayoutUi.AdaptiveRow(context, 760, 24);
            root.addView(columns, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout controls = FeatureSheets.column(context);
            columns.addView(controls);
            controls.addView(heading("Control spacing"));
            density = new RadioGroup(context);
            controls.addView(density);
            String[] names = {"Compact\nMore content", "Comfortable\nDefault", "Spacious\nExtra room"};
            for (int i=0;i<densityButtons.length;i++) {
                final Density choice = Density.values()[i];
                RadioButton button = choice(names[i]);
                densityButtons[i] = button; densityIndicators[i]=button.getButtonDrawable();
                density.addView(button);
                button.setOnClickListener(v -> { draft.density(choice); refresh(); });
            }

            controls.addView(heading("Content width"));
            width = new RadioGroup(context);
            width.setOrientation(LinearLayout.VERTICAL);
            controls.addView(width);
            String[] widths = {"Adaptive\nCentred on larger windows · Default", "Full width\nUse the available safe width"};
            for (int i=0;i<widthButtons.length;i++) {
                final Width choice = Width.values()[i];
                RadioButton button = choice(widths[i]);
                widthButtons[i] = button;
                width.addView(button, radioParams(false));
                button.setOnClickListener(v -> { draft.width(choice); refresh(); });
            }

            LinearLayout example = FeatureSheets.column(context);
            example.setPadding(dp(12),dp(10),dp(12),dp(12));
            example.setBackground(LayoutUi.surface(context, normal, border, 20));
            columns.addView(example);
            example.addView(heading("Live preview"));
            summary = label("", 14);
            example.addView(summary);
            example.addView(label("Try the layout at different window widths.", 13));
            windows = new RadioGroup(context);
            example.addView(windows);
            String[] devices = {"Phone", "Landscape", "Tablet"};
            int[] sizes = {390, 800, 1000};
            for (int i=0;i<windowButtons.length;i++) {
                final int size = sizes[i];
                RadioButton button = choice(devices[i]);
                windowButtons[i] = button; windowIndicators[i]=button.getButtonDrawable();
                windows.addView(button);
                button.setOnClickListener(v -> { session.previewWidth=size; refresh(); });
            }
            preview = new PreviewFrame(context);
            preview.setBackground(LayoutUi.surface(context, palette[0], border, 14));
            sample = FeatureSheets.column(context);
            preview.addView(sample, new FrameLayout.LayoutParams(-1,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
            example.addView(preview, new LinearLayout.LayoutParams(-1,-2));
            widthInfo = label("", 13);
            widthInfo.setGravity(Gravity.CENTER);
            example.addView(widthInfo);
            example.addView(label("Applies to Bookmarks, Sleep timer, Song Credits and Extensions launcher (including startup details). Spotify navigation keeps its layout.", 13));

            status = label("", 14);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(status);
            LayoutUi.AdaptiveRow actions = new LayoutUi.AdaptiveRow(context, 340, 8);
            root.addView(actions, new LinearLayout.LayoutParams(-1,-2));
            reset = action("Reset", () -> { draft.reset(); refresh(); });
            discard = action("Discard", () -> { draft.discard(); refresh(); });
            apply = action("Apply", () -> {
                if (LayoutPreferences.save(context, draft.current())) {
                    draft.applied();
                    refresh();
                    status.setText("Layout saved");
                } else status.setText("Could not save layout");
            });
            apply.setBackgroundTintList(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                    new int[]{normal,appearance.highContrastAccent(0xff1ed760, normal)}));
            apply.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                    new int[]{text,ThemeContrast.bestText(appearance.highContrastAccent(0xff1ed760, normal))}));
            actions.addView(reset); actions.addView(discard); actions.addView(apply);

            // Reflow existing groups on resize; the draft and sample size are owned by Session.
            controls.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> adapt());
            example.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> adapt());
            adapt();
            refresh();
        }

        private int dp(int value) { return LayoutUi.dp(context,value); }

        private TextView label(String value, int sp) {
            TextView view = FeatureSheets.text(context,value,sp);
            view.setTextColor(text);
            view.setPadding(0,dp(4),0,dp(4));
            return view;
        }

        private TextView heading(String value) {
            TextView view = label(value,18);
            view.setTypeface(null,Typeface.BOLD);
            view.setAccessibilityHeading(true);
            view.setPadding(0,dp(12),0,dp(6));
            return view;
        }

        private RadioButton choice(String value) {
            RadioButton view = new RadioButton(context);
            view.setId(View.generateViewId());
            view.setText(value);
            view.setTextSize(14);
            view.setTextColor(text);
            view.setButtonTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked},{}},new int[]{accent, border}));
            view.setMinHeight(dp(MIN_TOUCH_DP));
            view.setMinimumHeight(dp(MIN_TOUCH_DP));
            view.setMaxLines(Integer.MAX_VALUE);
            view.setMinimumWidth(dp(MIN_TOUCH_DP));
            view.setPadding(dp(8),dp(8),dp(8),dp(8));
            return view;
        }

        private RadioGroup.LayoutParams radioParams(boolean horizontal) {
            RadioGroup.LayoutParams params = horizontal ? new RadioGroup.LayoutParams(0,-2,1) :
                    new RadioGroup.LayoutParams(-1,-2);
            params.setMargins(dp(2),dp(3),dp(2),dp(3));
            return params;
        }

        private void groupMode(RadioGroup group, RadioButton[] buttons, boolean horizontal) {
            int orientation = horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (group.getOrientation() == orientation && buttons[0].getLayoutParams().width ==
                    (horizontal ? 0 : -1)) return;
            group.setOrientation(orientation);
            for (int i=0;i<buttons.length;i++) {
                RadioButton button=buttons[i];
                button.setLayoutParams(radioParams(horizontal));
                if (group==density) {
                    button.setButtonDrawable(horizontal?null:densityIndicators[i]);
                    button.setGravity(horizontal?Gravity.CENTER:Gravity.START|Gravity.CENTER_VERTICAL);
                    button.setCompoundDrawables(null,horizontal?diagram(i,button.isChecked()):null,null,null);
                    button.setCompoundDrawablePadding(dp(4));
                } else if(group==windows) {
                    button.setButtonDrawable(horizontal?null:windowIndicators[i]);
                    button.setGravity(horizontal?Gravity.CENTER:Gravity.START|Gravity.CENTER_VERTICAL);
                    button.setPadding(dp(horizontal?4:8),dp(8),dp(horizontal?4:8),dp(8));
                    button.setCompoundDrawables(null,horizontal?windowIndicator(button.isChecked()):null,null,null);
                    button.setCompoundDrawablePadding(dp(4));
                }
            }
        }

        private android.graphics.drawable.Drawable diagram(int index, boolean checked) {
            android.graphics.drawable.Drawable drawable = new android.graphics.drawable.Drawable() {
                final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                @Override public void draw(android.graphics.Canvas canvas) {
                    android.graphics.Rect bounds=getBounds();
                    paint.setColor(border);
                    paint.setStyle(android.graphics.Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(1));
                    canvas.drawRoundRect(bounds.left+1,bounds.top+1,bounds.right-1,bounds.bottom-1,dp(5),dp(5),paint);
                    paint.setStyle(android.graphics.Paint.Style.FILL);
                    paint.setColor(accent);
                    int gap=dp(4+index*3);
                    float center=bounds.exactCenterY();
                    for(int row=-1;row<=1;row++) {
                        float y=center+row*gap;
                        canvas.drawRoundRect(bounds.left+dp(6),y-dp(1),bounds.right-dp(12),y+dp(1),dp(1),dp(1),paint);
                    }
                    float x=bounds.right-dp(6);
                    float y=bounds.top+dp(6);
                    paint.setStyle(android.graphics.Paint.Style.STROKE);
                    canvas.drawCircle(x,y,dp(4),paint);
                    if(checked){
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        canvas.drawCircle(x,y,dp(2),paint);
                    }
                }
                @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
                @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
                @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
            };
            drawable.setBounds(0,0,dp(52),dp(32));
            return drawable;
        }
        private android.graphics.drawable.Drawable windowIndicator(boolean active) {
            android.graphics.drawable.GradientDrawable indicator=new android.graphics.drawable.GradientDrawable();
            indicator.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            indicator.setColor(active?accent:Color.TRANSPARENT);
            indicator.setStroke(dp(1),active?accent:border);
            indicator.setBounds(0,0,dp(10),dp(10));
            return indicator;
        }
        private void adapt() {
            float font = context.getResources().getConfiguration().fontScale;
            int densityWidth = LayoutUi.toDp(context,density.getWidth());
            groupMode(density,densityButtons,densityCards(densityWidth,font));
                        float widest=0;
            for(RadioButton button:windowButtons)
                widest=Math.max(widest,android.text.Layout.getDesiredWidth(button.getText(),button.getPaint()));
            int required=(int)Math.ceil(widest+dp(12))*windowButtons.length;
            groupMode(windows,windowButtons,windows.getWidth()>=required && font<1.3f);
            if (lastFont != font) { lastFont=font; refresh(); }
        }

        private void paint(RadioButton[] buttons, int selectedIndex) {
            RadioGroup group=(RadioGroup)buttons[0].getParent();
            group.check(buttons[selectedIndex].getId());
            for (int i=0;i<buttons.length;i++) {
                boolean active=i==selectedIndex;
                if(buttons==densityButtons&&density.getOrientation()==LinearLayout.HORIZONTAL)
                    buttons[i].setCompoundDrawables(null,diagram(i,active),null,null);
                if(buttons==windowButtons&&windows.getOrientation()==LinearLayout.HORIZONTAL)
                    buttons[i].setCompoundDrawables(null,windowIndicator(active),null,null);
                buttons[i].setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                        LayoutUi.surface(context,active?selected:normal,active?accent:border,14),null));
            }
        }

        private Button action(String title, Runnable click) {
            Button button=LayoutUi.button(context,title,click);
            button.setMinHeight(dp(MIN_TOUCH_DP));
            button.setMinimumHeight(dp(MIN_TOUCH_DP));
            return button;
        }

        private void refresh() {
            Profile profile=draft.current();
            paint(densityButtons,profile.density().ordinal());
            paint(widthButtons,profile.width().ordinal());
            paint(windowButtons,session.previewWidth==390?0:session.previewWidth==800?1:2);
            summary.setText(title(profile.density().name())+" · "+(profile.width()==Width.FULL?"Full width":"Adaptive"));
            float font=context.getResources().getConfiguration().fontScale;
            Resolved layout=resolve(profile,session.previewWidth,font);
            preview.fraction=(float)layout.widthDp()/session.previewWidth;
            preview.requestLayout();
            sample.removeAllViews();
            sample.setPadding(dp(layout.paddingDp()),dp(layout.paddingDp()),dp(layout.paddingDp()),dp(layout.paddingDp()));
            sample.addView(label("Extensions",16));
            for(String label:new String[]{"Listening stats","Shuffle Plus"}) {
                TextView row=label(label,15);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinHeight(dp(layout.targetDp()));
                row.setPadding(dp(12),dp(8),dp(12),dp(8));
                row.setBackground(LayoutUi.surface(context,normal,border,12));
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
                params.bottomMargin=dp(layout.gapDp());
                sample.addView(row,params);
            }
            widthInfo.setText(layout.widthDp()+" / "+session.previewWidth+" dp");
            boolean editable=LayoutPreferences.editable(context);
            apply.setEnabled(editable&&draft.dirty());
            discard.setEnabled(draft.dirty());
            reset.setEnabled(editable&&!profile.equals(DEFAULT));
            status.setText(!editable?"Layout settings were saved by a newer version.":
                    draft.dirty()?"Unsaved preview":"Saved layout");
        }
    }

    private static String title(String text) {
        return text.substring(0,1)+text.substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    private static final class PreviewFrame extends FrameLayout {
        float fraction=1;
        PreviewFrame(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if(getChildCount()>0) {
                LayoutParams params=(LayoutParams)getChildAt(0).getLayoutParams();
                int width=Math.round(MeasureSpec.getSize(widthSpec)*fraction);
                // A different-sized sample can be narrower than the real window, but text wraps.
                if(params.width!=width) params.width=width;
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }
}







