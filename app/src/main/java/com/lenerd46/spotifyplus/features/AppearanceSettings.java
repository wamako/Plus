package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import android.os.Build;
import android.view.View;
import android.widget.*;
import com.lenerd46.spotifyplus.References;
import java.util.Map;
import static com.lenerd46.spotifyplus.features.AppearanceProfiles.*;

/** The same transactional editor is used by Theme settings and the glass shortcut. */
public final class AppearanceSettings {
    private AppearanceSettings() {}

    public static void show() {
        Activity activity = References.currentActivity;
        if (activity == null) return;
        activity.runOnUiThread(() -> FeatureSheets.showWithFooter("Appearance & Glass", (body, footer) -> bind(body, footer)));
    }

    public static void bind(LinearLayout body, LinearLayout footer) {
        Editor editor = new Editor(body, footer);
        body.setTag(editor);
        editor.open();
    }

    public static void cancel(View body) {
        if (body != null && body.getTag() instanceof Editor editor) AppearanceController.cancelPreview(editor.session);
    }

    static String inheritedOverrideSummary(ResolvedAppearanceConfig config, String key) {
        String preset = config.preset().name().toLowerCase(java.util.Locale.ROOT);
        if ("override_blur_level".equals(key) || "override_scrim_opacity".equals(key)) {
            return config.style().label + " · " + preset;
        }
        return preset;
    }

    private static final class Editor {
        private final LinearLayout body, footer;
        private final Context context;
        private long session;
        private GlassPreview sample;
        private TextView status;
        private Button apply, discard;
        private final Runnable refreshListener = this::refreshStatus;
        private boolean populating;
        Editor(LinearLayout body, LinearLayout footer) {
            this.body = body; this.footer = footer; context = body.getContext();
        }

        void open() {
            session = AppearanceController.beginPreview();
            sample = new GlassPreview(context);
            body.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    AppearanceController.addListener(refreshListener);
                    ThemeHook.addPaletteListener(refreshListener);
                }
                @Override public void onViewDetachedFromWindow(View v) {
                    AppearanceController.removeListener(refreshListener);
                    ThemeHook.removePaletteListener(refreshListener);
                    AppearanceController.cancelPreview(session);
                    body.removeOnAttachStateChangeListener(this);
                }
            });
            if (body.isAttachedToWindow()) {
                AppearanceController.addListener(refreshListener);
                ThemeHook.addPaletteListener(refreshListener);
            }
            footer.removeAllViews();
            footer.setOrientation(LinearLayout.VERTICAL);
            status = FeatureSheets.text(context, "Preview changes until you apply.", 13);
            if (!compact()) footer.addView(sample,new LinearLayout.LayoutParams(-1,-2));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            footer.addView(status);
            LinearLayout actions = new LinearLayout(context);
            footer.addView(actions);
            apply = button("Apply", () -> {
                if (AppearanceController.applyPreview(session)) {
                    session = AppearanceController.beginPreviewIfIdle();
                    rebuild();
                    status.setText("Appearance saved");
                }
            });
            discard = button("Discard", () -> {
                if (AppearanceController.isPreviewActive(session)) {
                    AppearanceController.cancelPreview(session);
                    session = AppearanceController.beginPreviewIfIdle();
                    rebuild();
                    status.setText("Preview discarded");
                } else {
                    long fresh=AppearanceController.beginPreviewIfIdle();
                    if (fresh!=0) { session=fresh; rebuild(); }
                    else status.setText("Close the other appearance editor to start a new preview.");
                }
            });
            actions.addView(apply, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(discard, new LinearLayout.LayoutParams(0, -2, 1));
            rebuild();
        }

        private Map<String, Object> values() { return AppearanceController.previewValues(session); }
        private boolean set(String key, Object value) {
            if (populating) return false;
            if (AppearanceController.updatePreview(session,key,value)) {
                refreshStatus();
                return true;
            }
            refreshStatus();
            rebuild();
            return false;
        }

        private void refreshStatus() {
            boolean available=AppearanceController.isPreviewActive(session);
            boolean dirty=AppearanceController.hasChanges(session);
            apply.setEnabled(dirty);
            discard.setEnabled(!available || dirty);
            discard.setText(available?"Discard":"Start preview");
            discard.setContentDescription(discard.getText());
            String message=!available?"Preview ended. Start a new preview to edit restored settings.":
                    dirty?"Unsaved preview":"Preview changes until you apply.";
            if (!android.text.TextUtils.equals(status.getText(),message)) status.setText(message);
            drawSample();
        }

        private Button button(String label, Runnable action) {
            Button button = LayoutUi.button(context, label, action);
            button.setMinHeight(FeatureSheets.dp(context,48));
            button.setMinimumHeight(FeatureSheets.dp(context,48));
            button.setMaxLines(Integer.MAX_VALUE);
            button.setContentDescription(label);
            return button;
        }

        private boolean canShowDialog() {
            Activity activity=References.currentActivity;
            return body.isAttachedToWindow() && activity!=null && !activity.isFinishing() && !activity.isDestroyed();
        }

        private void heading(String title) {
            TextView text = FeatureSheets.text(context, title, 18);
            text.setPadding(0, FeatureSheets.dp(context,12), 0, FeatureSheets.dp(context,6));
            text.setTypeface(null, android.graphics.Typeface.BOLD);
            if (Build.VERSION.SDK_INT>=28) text.setAccessibilityHeading(true);
            body.addView(text);
        }

        private boolean compact() {
            var screen=context.getResources().getConfiguration();
            return screen.screenHeightDp < 460 || screen.fontScale > 1.5f;
        }

        private void rebuild() {
            populating = true;
            body.removeAllViews();
            Map<String, Object> values = values();
            heading("Appearance & Glass");
            toggle("Enable glass styling","enabled",false);
            if (sample.getParent()==null) body.addView(sample,new LinearLayout.LayoutParams(-1,-2));
            heading("Glass style");
            body.addView(FeatureSheets.text(context,"Styles follow your theme. Manual overrides take priority over style and preset defaults.",14));
            RadioGroup styles = new RadioGroup(context);
            styles.setOrientation(RadioGroup.VERTICAL);
            Style selected = resolve(values,SystemAccessibilityState.DEFAULT).style();
            for (Style style : Style.values()) {
                RadioButton choice = new RadioButton(context);
                choice.setId(View.generateViewId());
                choice.setText(style.label+"\n"+style.description);
                choice.setTextColor(Color.WHITE);
                choice.setMinHeight(FeatureSheets.dp(context,60));
                choice.setChecked(style==selected);
                styles.addView(choice);
                choice.setOnClickListener(v -> {
                    if (AppearanceController.getActiveConfig().style()!=style && set("glass_style",style.key())) {
                        rebuild();
                    }
                });
            }
            body.addView(styles);
            heading("Appearance preset");
            RadioGroup presets = new RadioGroup(context);
            presets.setOrientation(RadioGroup.VERTICAL);
            String[] descriptions = {"Performance\nFlat glass and lower animation cost",
                    "Balanced\nEveryday blur and capture budget", "Quality\nRicher blur and artwork gradients"};
            String[] names = {"performance","balanced","quality"};
            for (int i=0;i<names.length;i++) {
                RadioButton choice = new RadioButton(context);
                choice.setId(View.generateViewId());
                choice.setText(descriptions[i]);
                choice.setTextColor(Color.WHITE);
                choice.setMinHeight(FeatureSheets.dp(context,64));
                String name = names[i];
                choice.setChecked(resolve(values,SystemAccessibilityState.DEFAULT).preset().name().equalsIgnoreCase(name));
                presets.addView(choice);
                choice.setOnClickListener(v -> { if (set("preset", name)) rebuild(); });
            }
            body.addView(presets);
            heading("Surfaces");
            toggle("Headers, toolbars and filter chips","headers",true);
            toggle("Mini-player and navigation","player",true);
            toggle("Menus, drawers and sheets","menus",true);
            toggle("Cards and settings rows","cards",true);
            heading("Independent overrides");
            options("Blur level","override_blur_level",new String[]{"Inherited","Off","Low","Medium","High"},
                    new Object[]{null,0,1,2,3});
            slider("Glass intensity","override_glass_intensity",100);
            slider("Scrim opacity","override_scrim_opacity",255);
            options("Capture cadence","override_capture_interval_ms",new String[]{"Inherited","Off","500 ms","250 ms","120 ms"},
                    new Object[]{null,0,500,250,120});
            options("Artwork gradients","override_artwork_gradients",new String[]{"Inherited","Off","On"},
                    new Object[]{null,0,1});
            options("Background motion","override_background_motion",new String[]{"Inherited","Off","On"},
                    new Object[]{null,0,1});
            heading("Accessibility");
            body.addView(FeatureSheets.text(context,"White text contrast target · 4.5:1 normally, 7:1 in high contrast",14));
            toggle("AMOLED black","amoled_enabled",false);
            options("Contrast","contrast_mode",new String[]{"Follow system","Normal","High"},
                    new Object[]{"system","normal","high"});
            options("Reduced transparency","reduced_transparency_mode",new String[]{"Follow system","On","Off"},
                    new Object[]{"system","on","off"});
            options("Reduced motion","reduced_motion_mode",new String[]{"Follow system","On","Off"},
                    new Object[]{"system","on","off"});
            body.addView(button("Reset overrides to preset", () -> {
                AppearanceController.resetOverrides(session); rebuild();
            }));
            body.addView(button("Reset appearance defaults", () -> {
                if (!canShowDialog()) return;
                new android.app.AlertDialog.Builder(References.currentActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Reset appearance defaults?")
                        .setMessage("Reset glass style, presets, glass categories, overrides and accessibility choices in this preview.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Reset",(dialog,which)->{
                            AppearanceController.resetDefaults(session); rebuild();
                        }).show();
            }));
            populating = false;
            refreshStatus();
        }

        private void toggle(String label, String key, boolean fallback) {
            Switch control = new Switch(context);
            control.setText(label);
            control.setTextColor(Color.WHITE);
            control.setContentDescription(label);
            control.setMinHeight(FeatureSheets.dp(context,48));
            control.setChecked(bool(values(),key,fallback));
            control.setOnCheckedChangeListener((v, checked) -> { if (set(key, checked) && "amoled_enabled".equals(key)) rebuild(); });
            body.addView(control);
        }

        private void options(String label, String key, String[] labels, Object[] choices) {
            TextView title = FeatureSheets.text(context,label,15);
            body.addView(title);
            Button selection = button("", () -> {
                Object current = values().get(key);
                int selected = 0;
                for (int i=1;i<choices.length;i++) if (choices[i].equals(current)) selected=i;
                if (!canShowDialog()) return;
                new android.app.AlertDialog.Builder(References.currentActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(label)
                        .setSingleChoiceItems(labels,selected,(dialog,which)->{
                            dialog.dismiss();
                            if (set(key,choices[which])) rebuild();
                        }).setNegativeButton("Cancel", null).show();
            });
            Object current = values().get(key);
            int selected=0;
            for(int i=1;i<choices.length;i++) if(choices[i].equals(current)) selected=i;
            String description = labels[selected];
            if (key.startsWith("override_")) {
                if (selected!=0) description+=" · Customized";
                else if ("override_capture_interval_ms".equals(key) && current instanceof Integer cadence && cadence>0)
                    description=Math.max(100,Math.min(2000,cadence))+" ms · Customized";
                else description+=" · "+inheritedOverrideSummary(AppearanceController.getActiveConfig(), key);
            }
            selection.setText(description);
            selection.setContentDescription(label+", "+description);
            if (Build.VERSION.SDK_INT>=30) selection.setStateDescription(description);
            body.addView(selection);
            if (key.startsWith("override_")) {
                body.addView(button("Reset "+label.toLowerCase(java.util.Locale.ROOT),()->{
                    if (set(key,null)) rebuild();
                }));
            }
        }

        private void slider(String label, String key, int max) {
            Map<String,Object> raw = values();
            int stored = integer(raw,key,-1);
            if (stored>max) stored=max;
            ResolvedAppearanceConfig config=AppearanceController.getActiveConfig();
            String inherited=" · Inherited · "+inheritedOverrideSummary(config, key);
            boolean scrim=key.contains("scrim");
            TextView title = FeatureSheets.text(context,label+(stored<0?inherited:" · Customized: "+(scrim?Math.round(stored*100f/255)+"%":stored)),15);
            body.addView(title);
            SeekBar bar = new SeekBar(context);
            bar.setMax(max); bar.setMinHeight(FeatureSheets.dp(context,48));
            bar.setProgress(stored < 0 ? (key.contains("intensity") ? config.intensity() : config.scrimAlpha()) : stored);
            bar.setContentDescription(label);
            if (Build.VERSION.SDK_INT>=30) bar.setStateDescription((stored<0?"Inherited, ":"Customized, ")
                    +(scrim?Math.round(bar.getProgress()*100f/255)+"%":String.valueOf(bar.getProgress())));
            if (config.reducedTransparency()) {
                bar.setEnabled(false);
                title.append(" · Opaque surfaces active");
            }
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar view,int progress,boolean user) {
                    if (user && set(key,progress)) { title.setText(label+" · Customized: "+(scrim?Math.round(progress*100f/255)+"%":progress));
                        if (Build.VERSION.SDK_INT>=30) view.setStateDescription("Customized, "+(scrim?Math.round(progress*100f/255)+"%":String.valueOf(progress))); }
                }
                public void onStartTrackingTouch(SeekBar view) {}
                public void onStopTrackingTouch(SeekBar view) {}
            });
            body.addView(bar);
            body.addView(button("Reset "+label.toLowerCase(java.util.Locale.ROOT),()->{ if (set(key,null)) rebuild(); }));
        }

        private void recolorLabels(View view, int background, int foreground, double ratio) {
            if (view == sample) return;
            if (view instanceof TextView text && (!(text instanceof Button) || text instanceof CompoundButton)) {
                text.setTextColor(com.lenerd46.spotifyplus.theme.ThemeContrast.ensure(foreground, background, Color.WHITE, ratio));
            } else if (view instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) recolorLabels(group.getChildAt(i), background, foreground, ratio);
            }
        }

        private void drawSample() {
            if (sample == null) return;
            ResolvedAppearanceConfig config = AppearanceController.getActiveConfig();
            int[] palette = com.lenerd46.spotifyplus.hooks.ThemeHook.settingsPalette();
            body.setBackgroundColor(palette[0]);
            footer.setBackgroundColor(palette[1]);
            recolorLabels(body,palette[0],palette[2],config.highContrast()?7:4.5);
            recolorLabels(footer,palette[1],palette[2],config.highContrast()?7:4.5);
            sample.update(config);
        }
    }
}
