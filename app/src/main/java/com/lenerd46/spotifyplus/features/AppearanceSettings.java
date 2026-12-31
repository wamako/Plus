package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.GlassThemeTint;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.HashMap;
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

    static int countCustomizedOverrides(Map<String, ?> values) {
        if (values == null || values.isEmpty()) return 0;
        int count = 0;
        for (String key : OVERRIDES) {
            if (values.get(key) != null) count++;
        }
        return count;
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
        private final Map<String, View> focusTargets = new HashMap<>();
        private long session;
        private GlassPreview sample;
        private TextView status;
        private Button apply, discard;
        private boolean overridesExpanded;
        private final Runnable refreshListener = this::refreshStatus;
        private boolean populating;

        Editor(LinearLayout body, LinearLayout footer) {
            this.body = body;
            this.footer = footer;
            context = body.getContext();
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
            if (!compact()) {
                LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(-1, -2);
                previewParams.bottomMargin = FeatureSheets.dp(context, 6);
                footer.addView(sample, previewParams);
            }
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            footer.addView(status);
            LinearLayout actions = new LinearLayout(context);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
            actionsParams.topMargin = FeatureSheets.dp(context, 8);
            footer.addView(actions, actionsParams);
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
                    long fresh = AppearanceController.beginPreviewIfIdle();
                    if (fresh != 0) { session = fresh; rebuild(); }
                    else status.setText("Close the other appearance editor to start a new preview.");
                }
            });
            LinearLayout.LayoutParams applyParams = new LinearLayout.LayoutParams(0, -2, 1);
            LinearLayout.LayoutParams discardParams = new LinearLayout.LayoutParams(0, -2, 1);
            discardParams.setMarginStart(FeatureSheets.dp(context, 8));
            actions.addView(apply, applyParams);
            actions.addView(discard, discardParams);
            rebuild();
        }

        private Map<String, Object> values() { return AppearanceController.previewValues(session); }

        private boolean set(String key, Object value) {
            if (populating) return false;
            if (AppearanceController.updatePreview(session, key, value)) {
                refreshStatus();
                return true;
            }
            refreshStatus();
            rebuild();
            return false;
        }

        private ScrollView findScrollView() {
            for (var p = body.getParent(); p instanceof View v; p = v.getParent()) {
                if (v instanceof ScrollView sv) return sv;
            }
            return null;
        }

        private void refreshStatus() {
            boolean available = AppearanceController.isPreviewActive(session);
            boolean dirty = AppearanceController.hasChanges(session);
            apply.setEnabled(dirty);
            discard.setEnabled(!available || dirty);
            discard.setText(available ? "Discard" : "Start preview");
            discard.setContentDescription(discard.getText());
            String message = !available ? "Preview ended. Start a new preview to edit restored settings."
                    : dirty ? "Unsaved preview" : "Preview changes until you apply.";
            if (!android.text.TextUtils.equals(status.getText(), message)) status.setText(message);
            drawSample();
        }

        private Button button(String label, Runnable action) {
            Button button = LayoutUi.button(context, label, action);
            button.setMinHeight(FeatureSheets.dp(context, 48));
            button.setMinimumHeight(FeatureSheets.dp(context, 48));
            button.setMaxLines(Integer.MAX_VALUE);
            button.setContentDescription(label);
            return button;
        }

        private boolean canShowDialog() {
            Activity activity = References.currentActivity;
            return body.isAttachedToWindow() && activity != null && !activity.isFinishing() && !activity.isDestroyed();
        }

        private void heading(String title) {
            TextView text = FeatureSheets.text(context, title, 18);
            text.setPadding(0, FeatureSheets.dp(context, 12), 0, FeatureSheets.dp(context, 6));
            text.setTypeface(null, Typeface.BOLD);
            if (Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
            body.addView(text);
        }

        private boolean compact() {
            var screen = context.getResources().getConfiguration();
            return screen.screenHeightDp < 460 || screen.fontScale > 1.5f;
        }

        private CharSequence styledChoice(String title, String description, int secondaryColor) {
            SpannableStringBuilder text = new SpannableStringBuilder(title);
            text.setSpan(new StyleSpan(Typeface.BOLD), 0, title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int start = text.length();
            text.append('\n').append(description);
            text.setSpan(new RelativeSizeSpan(0.86f), start + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new ForegroundColorSpan(secondaryColor), start + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return text;
        }

        private ColorStateList accentToggleTint(int accent, int inactiveColor) {
            return new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{accent, inactiveColor}
            );
        }

        private void styleActionButtons(int[] palette, boolean dirty, boolean highContrast) {
            int surface = palette[1];
            int text = palette[2];
            int accent = palette[3];
            double ratio = highContrast ? 7.0 : 4.5;
            int subtleBorder = GlassThemeTint.subtleBorder(surface, accent, highContrast);

            int applyFill = dirty ? accent : surface;
            int applyBorder = dirty ? accent : subtleBorder;
            int applyText = dirty
                    ? ThemeContrast.ensure(ThemeContrast.bestText(accent), accent, ThemeContrast.bestText(accent), ratio)
                    : ThemeContrast.blend(surface, ThemeContrast.ensure(text, surface, Color.WHITE, ratio), 0.50f) | 0xFF000000;
            applyButtonStyle(apply, applyFill, applyBorder, applyText, accent);

            int discardText = ThemeContrast.ensure(text, surface, Color.WHITE, ratio);
            int disabledDiscard = ThemeContrast.blend(surface, discardText, 0.50f) | 0xFF000000;
            apply.setTextColor(applyText);
            discard.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{disabledDiscard, discardText}
            ));
            applyButtonStyle(discard, surface, subtleBorder, discardText, accent);
        }

        private void applyButtonStyle(Button target, int fill, int border, int textColor, int accent) {
            StateListDrawable states = new StateListDrawable();
            GradientDrawable focused = LayoutUi.surface(context, fill, accent, 14);
            focused.setStroke(FeatureSheets.dp(context, 2), ThemeContrast.bestText(fill));
            states.addState(new int[]{android.R.attr.state_focused}, focused);
            states.addState(new int[]{}, LayoutUi.surface(context, fill, border, 14));
            int ripple = (textColor & 0x00FFFFFF) | 0x33000000;
            target.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(ripple), states, LayoutUi.surface(context, Color.WHITE, Color.WHITE, 14)));
        }

        private void restoreControl(String key, boolean accessibility) {
            if (key == null) return;
            View target = focusTargets.get(key);
            if ((target == null || target.getVisibility() != View.VISIBLE) && key.startsWith("reset:")) {
                target = focusTargets.get("ctrl:" + key.substring("reset:".length()));
            }
            if (target == null || target.getVisibility() != View.VISIBLE) {
                target = focusTargets.get("overrides:toggle");
            }
            final View control = target;
            if (control == null) return;
            control.post(() -> {
                if (!control.isAttachedToWindow() || !control.isShown()) return;
                if (accessibility) {
                    control.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
                } else control.requestFocus();
            });
        }

        private String overrideLabel(int count) {
            return "Advanced overrides · " + (count == 0 ? "Preset defaults" : count + " customized")
                    + (overridesExpanded ? " ▴" : " ▾");
        }

        private void rebuild() {
            String restoreKey = null, accessibilityKey = null;
            for (var entry : focusTargets.entrySet()) {
                View control = entry.getValue();
                if (control.hasFocus()) restoreKey = entry.getKey();
                if (Build.VERSION.SDK_INT >= 21 && control.isAccessibilityFocused()) accessibilityKey = entry.getKey();
            }
            ScrollView scroll = findScrollView();
            int scrollY = scroll != null ? scroll.getScrollY() : -1;

            populating = true;
            focusTargets.clear();
            body.removeAllViews();

            Map<String, Object> values = values();
            ResolvedAppearanceConfig activeConfig = resolve(values, SystemAccessibilityState.DEFAULT);
            int[] palette = ThemeHook.settingsPalette();
            double ratio = activeConfig.highContrast() ? 7.0 : 4.5;
            int secondary = ThemeContrast.ensure(ThemeHook.activeSubduedText(), palette[0], Color.WHITE, ratio);
            int accent = palette[3];
            ColorStateList radioTint = accentToggleTint(accent, secondary);

            heading("Appearance & Glass");
            toggle("Enable glass styling", "enabled", false, accent, secondary);
            if (sample.getParent() == null) body.addView(sample, new LinearLayout.LayoutParams(-1, -2));

            heading("Glass style");
            body.addView(FeatureSheets.text(context, "Styles follow your theme. Manual overrides take priority over style and preset defaults.", 14));
            RadioGroup styles = new RadioGroup(context);
            styles.setOrientation(RadioGroup.VERTICAL);
            Style selected = activeConfig.style();
            for (Style style : Style.values()) {
                RadioButton choice = new RadioButton(context);
                choice.setId(View.generateViewId());
                choice.setText(styledChoice(style.label, style.description, secondary));
                choice.setTextColor(Color.WHITE);
                choice.setButtonTintList(radioTint);
                choice.setMinHeight(FeatureSheets.dp(context, 60));
                choice.setPadding(FeatureSheets.dp(context, 6), FeatureSheets.dp(context, 6), 0, FeatureSheets.dp(context, 6));
                choice.setChecked(style == selected);
                focusTargets.put("style:" + style.key(), choice);
                styles.addView(choice);
                choice.setOnClickListener(v -> {
                    if (AppearanceController.getActiveConfig().style() != style && set("glass_style", style.key())) {
                        rebuild();
                    }
                });
            }
            body.addView(styles);

            heading("Appearance preset");
            RadioGroup presets = new RadioGroup(context);
            presets.setOrientation(RadioGroup.VERTICAL);
            String[][] presetRows = {
                    {"performance", "Performance", "Flat glass and lower animation cost"},
                    {"balanced", "Balanced", "Everyday blur and capture budget"},
                    {"quality", "Quality", "Richer blur and artwork gradients"}
            };
            for (String[] row : presetRows) {
                String name = row[0];
                RadioButton choice = new RadioButton(context);
                choice.setId(View.generateViewId());
                choice.setText(styledChoice(row[1], row[2], secondary));
                choice.setTextColor(Color.WHITE);
                choice.setButtonTintList(radioTint);
                choice.setMinHeight(FeatureSheets.dp(context, 64));
                choice.setPadding(FeatureSheets.dp(context, 6), FeatureSheets.dp(context, 6), 0, FeatureSheets.dp(context, 6));
                choice.setChecked(activeConfig.preset().name().equalsIgnoreCase(name));
                focusTargets.put("preset:" + name, choice);
                presets.addView(choice);
                choice.setOnClickListener(v -> { if (set("preset", name)) rebuild(); });
            }
            body.addView(presets);

            heading("Surfaces");
            toggle("Headers, toolbars and filter chips", "headers", true, accent, secondary);
            toggle("Mini-player and navigation", "player", true, accent, secondary);
            toggle("Menus, drawers and sheets", "menus", true, accent, secondary);
            toggle("Cards and settings rows", "cards", true, accent, secondary);

            int customCount = countCustomizedOverrides(values);
            String toggleLabel = overrideLabel(customCount);
            Button expandOverrides = button(toggleLabel, () -> {
                overridesExpanded = !overridesExpanded;
                rebuild();
            });
            if (Build.VERSION.SDK_INT >= 30) {
                expandOverrides.setStateDescription(overridesExpanded ? "Expanded" : "Collapsed");
            }
            LinearLayout.LayoutParams expandParams = (LinearLayout.LayoutParams) expandOverrides.getLayoutParams();
            expandParams.topMargin = FeatureSheets.dp(context, 12);
            expandOverrides.setLayoutParams(expandParams);
            focusTargets.put("overrides:toggle", expandOverrides);
            body.addView(expandOverrides);

            if (overridesExpanded) {
                heading("Independent overrides");
                options("Blur level", "override_blur_level", new String[]{"Inherited", "Off", "Low", "Medium", "High"},
                        new Object[]{null, 0, 1, 2, 3});
                slider("Glass intensity", "override_glass_intensity", 100, accent, secondary);
                slider("Scrim opacity", "override_scrim_opacity", 255, accent, secondary);
                options("Capture cadence", "override_capture_interval_ms", new String[]{"Inherited", "Off", "500 ms", "250 ms", "120 ms"},
                        new Object[]{null, 0, 500, 250, 120});
                options("Artwork gradients", "override_artwork_gradients", new String[]{"Inherited", "Off", "On"},
                        new Object[]{null, 0, 1});
                options("Background motion", "override_background_motion", new String[]{"Inherited", "Off", "On"},
                        new Object[]{null, 0, 1});
                Button resetOverrides = button("Reset overrides to preset", () -> {
                    AppearanceController.resetOverrides(session);
                    rebuild();
                });
                focusTargets.put("overrides:resetAll", resetOverrides);
                resetOverrides.setVisibility(customCount > 0 ? View.VISIBLE : View.GONE);
                body.addView(resetOverrides);
            }

            heading("Accessibility");
            body.addView(FeatureSheets.text(context, "White text contrast target · 4.5:1 normally, 7:1 in high contrast", 14));
            toggle("AMOLED black", "amoled_enabled", false, accent, secondary);
            options("Contrast", "contrast_mode", new String[]{"Follow system", "Normal", "High"},
                    new Object[]{"system", "normal", "high"});
            options("Reduced transparency", "reduced_transparency_mode", new String[]{"Follow system", "On", "Off"},
                    new Object[]{"system", "on", "off"});
            options("Reduced motion", "reduced_motion_mode", new String[]{"Follow system", "On", "Off"},
                    new Object[]{"system", "on", "off"});
            Button resetAll = button("Reset appearance defaults", () -> {
                if (!canShowDialog()) return;
                new android.app.AlertDialog.Builder(References.currentActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Reset appearance defaults?")
                        .setMessage("Reset glass style, presets, glass categories, overrides and accessibility choices in this preview.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Reset", (dialog, which) -> {
                            AppearanceController.resetDefaults(session);
                            rebuild();
                        }).show();
            });
            focusTargets.put("defaults:reset", resetAll);
            body.addView(resetAll);

            populating = false;
            refreshStatus();

            if (scroll != null && scrollY >= 0) {
                final int savedY = scrollY;
                scroll.post(() -> scroll.scrollTo(0, savedY));
            }
            restoreControl(restoreKey, false);
            restoreControl(accessibilityKey, true);
        }

        private void toggle(String label, String key, boolean fallback, int accent, int inactiveColor) {
            Switch control = new Switch(context);
            control.setText(label);
            control.setTextColor(Color.WHITE);
            control.setContentDescription(label);
            control.setMinHeight(FeatureSheets.dp(context, 48));
            control.setThumbTintList(accentToggleTint(accent, Color.WHITE));
            control.setTrackTintList(accentToggleTint((accent & 0x00FFFFFF) | 0x80000000, (inactiveColor & 0x00FFFFFF) | 0x55000000));
            control.setChecked(bool(values(), key, fallback));
            control.setOnCheckedChangeListener((v, checked) -> {
                if (set(key, checked) && "amoled_enabled".equals(key)) rebuild();
            });
            focusTargets.put("ctrl:" + key, control);
            body.addView(control);
        }

        private void options(String label, String key, String[] labels, Object[] choices) {
            TextView title = FeatureSheets.text(context, label, 15);
            body.addView(title);
            Object current = values().get(key);
            int selected = 0;
            for (int i = 1; i < choices.length; i++) if (choices[i].equals(current)) selected = i;
            String description = labels[selected];
            if (key.startsWith("override_")) {
                if (selected != 0) description += " · Customized";
                else if ("override_capture_interval_ms".equals(key) && current instanceof Integer cadence && cadence > 0)
                    description = Math.max(100, Math.min(2000, cadence)) + " ms · Customized";
                else description += " · " + inheritedOverrideSummary(AppearanceController.getActiveConfig(), key);
            }
            Button selection = button(description, () -> {
                Object now = values().get(key);
                int sel = 0;
                for (int i = 1; i < choices.length; i++) if (choices[i].equals(now)) sel = i;
                if (!canShowDialog()) return;
                new android.app.AlertDialog.Builder(References.currentActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(label)
                        .setSingleChoiceItems(labels, sel, (dialog, which) -> {
                            dialog.dismiss();
                            if (set(key, choices[which])) rebuild();
                        }).setNegativeButton("Cancel", null).show();
            });
            selection.setContentDescription(label + ", " + description);
            if (Build.VERSION.SDK_INT >= 30) selection.setStateDescription(description);
            focusTargets.put("ctrl:" + key, selection);
            body.addView(selection);
            if (key.startsWith("override_") && current != null) {
                Button reset = button("Reset " + label.toLowerCase(java.util.Locale.ROOT), () -> {
                    if (set(key, null)) rebuild();
                });
                focusTargets.put("reset:" + key, reset);
                body.addView(reset);
            }
        }

        private void slider(String label, String key, int max, int accent, int secondary) {
            Map<String, Object> raw = values();
            int stored = integer(raw, key, -1);
            if (stored > max) stored = max;
            ResolvedAppearanceConfig config = AppearanceController.getActiveConfig();
            boolean scrim = key.contains("scrim");
            int currentValue = stored < 0 ? (key.contains("intensity") ? config.intensity() : config.scrimAlpha()) : stored;
            String inherited = " · Inherited · " + inheritedOverrideSummary(config, key);

            LinearLayout headerRow = new LinearLayout(context);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = FeatureSheets.text(context, label + (stored < 0 ? inherited : " · Customized"), 15);
            headerRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

            TextView valueLabel = FeatureSheets.text(context,
                    scrim ? Math.round(currentValue * 100f / 255) + "%" : String.valueOf(currentValue), 15);
            valueLabel.setTypeface(null, Typeface.BOLD);
            valueLabel.setFontFeatureSettings("tnum");
            valueLabel.setGravity(Gravity.END);
            valueLabel.setSingleLine(true);
            String widestSample = scrim ? "100%" : String.valueOf(max);
            int minValueWidth = Math.round(valueLabel.getPaint().measureText(widestSample)) + FeatureSheets.dp(context, 12);
            valueLabel.setMinWidth(minValueWidth);
            headerRow.addView(valueLabel, new LinearLayout.LayoutParams(-2, -2));
            body.addView(headerRow);

            SeekBar bar = new SeekBar(context);
            bar.setMax(max);
            bar.setMinHeight(FeatureSheets.dp(context, 48));
            bar.setProgress(currentValue);
            bar.setProgressTintList(ColorStateList.valueOf(accent));
            bar.setThumbTintList(ColorStateList.valueOf(accent));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf((secondary & 0x00FFFFFF) | 0x55000000));
            bar.setContentDescription(label);
            if (Build.VERSION.SDK_INT >= 30) {
                bar.setStateDescription((stored < 0 ? "Inherited, " : "Customized, ")
                        + (scrim ? Math.round(currentValue * 100f / 255) + "%" : String.valueOf(currentValue)));
            }
            if (config.reducedTransparency()) {
                bar.setEnabled(false);
                title.append(" · Opaque surfaces active");
            }
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar view, int progress, boolean user) {
                    if (user && set(key, progress)) {
                        String formatted = scrim ? Math.round(progress * 100f / 255) + "%" : String.valueOf(progress);
                        View reset = focusTargets.get("reset:" + key);
                        if (reset != null && reset.getVisibility() != View.VISIBLE) {
                            // Do not replace the SeekBar during touch, key or TalkBack input.
                            reset.setVisibility(View.VISIBLE);
                            title.setText(label + " · Customized");
                            View all = focusTargets.get("overrides:resetAll");
                            if (all != null) all.setVisibility(View.VISIBLE);
                            if (focusTargets.get("overrides:toggle") instanceof Button toggle) {
                                String summary = overrideLabel(countCustomizedOverrides(values()));
                                toggle.setText(summary);
                                toggle.setContentDescription(summary);
                            }
                        }
                        valueLabel.setText(formatted);
                        if (Build.VERSION.SDK_INT >= 30) view.setStateDescription("Customized, " + formatted);
                    }
                }
                public void onStartTrackingTouch(SeekBar view) {}
                public void onStopTrackingTouch(SeekBar view) {}
            });
            focusTargets.put("ctrl:" + key, bar);
            body.addView(bar);
            Button reset = button("Reset " + label.toLowerCase(java.util.Locale.ROOT), () -> {
                if (set(key, null)) rebuild();
            });
            reset.setVisibility(stored >= 0 ? View.VISIBLE : View.GONE);
            focusTargets.put("reset:" + key, reset);
            body.addView(reset);
        }

        private void recolorLabels(View view, int background, int foreground, double ratio) {
            if (view == sample) return;
            if (view instanceof TextView text && (!(text instanceof Button) || text instanceof CompoundButton)) {
                text.setTextColor(ThemeContrast.ensure(foreground, background, Color.WHITE, ratio));
            } else if (view instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) recolorLabels(group.getChildAt(i), background, foreground, ratio);
            }
        }

        private void drawSample() {
            if (sample == null) return;
            ResolvedAppearanceConfig config = AppearanceController.getActiveConfig();
            int[] palette = ThemeHook.settingsPalette();
            body.setBackgroundColor(palette[0]);
            footer.setBackgroundColor(palette[1]);
            recolorLabels(body, palette[0], palette[2], config.highContrast() ? 7 : 4.5);
            recolorLabels(footer, palette[1], palette[2], config.highContrast() ? 7 : 4.5);
            styleActionButtons(palette, AppearanceController.hasChanges(session), config.highContrast());
            sample.update(config);
        }
    }
}
