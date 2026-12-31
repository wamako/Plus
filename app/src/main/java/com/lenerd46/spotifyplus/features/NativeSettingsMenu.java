package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd.spotifyplus.module.hooks.SideDrawerHook;
import com.lenerd46.spotifyplus.theme.GlassThemeTint;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** The native settings overlay is the only settings category navigator. */
public final class NativeSettingsMenu {
    private NativeSettingsMenu() {}

    private record Entry(String title, String detail, int id, Runnable action) {}
    private record Group(String label, List<Entry> entries) {}
    private record Rendered(Group group, LinearLayout section, LinearLayout card, List<LinearLayout> rows) {}

    public static void install(View page) {
        LinearLayout content = page.findViewById(R.id.unified_settings_content);
        if (content == null) return;
        Context context = content.getContext();
        View legacyThemeRow = page.findViewById(R.id.settings_theme);
        Runnable openUnifiedTheme = () -> SideDrawerHook.openThemeSettings(
                legacyThemeRow != null ? legacyThemeRow::performClick : null);
        List<Group> groups = List.of(
                new Group("Appearance", List.of(
                        new Entry("Theme", "Auto theme, colors, surfaces and overrides", R.id.settings_theme, openUnifiedTheme),
                        new Entry("Appearance & Glass", "Glass styles, live preview and accessibility", R.id.settings_appearance, AppearanceSettings::show),
                        existing(page, R.id.settings_layout, "Layout", "Spacing and content width"))),
                new Group("Plus features", List.of(
                        existing(page, R.id.settings_general, "General", "Updates, Last.fm and sleep timers"),
                        existing(page, R.id.settings_lyrics, "Beautiful Lyrics", "Visuals, providers and accessibility"),
                        existing(page, R.id.settings_experimental, "Experimental", "Artwork and backgrounds"))),
                new Group("Extensions", List.of(
                        new Entry("Extension settings", "Settings provided by installed extensions", R.id.settings_extension_preferences, () -> SideDrawerHook.openSettingsPage("extensions")),
                        existing(page, R.id.settings_extensions, "Installed extension pages", "Open extensions and Marketplace"),
                        new Entry("UI extension order", "Visual hierarchy of extensions", R.id.settings_ui_order, () -> SideDrawerHook.openSettingsPage("ui-order")),
                        new Entry("Developer", "Developer mode and local extensions", R.id.settings_developer, () -> SideDrawerHook.openSettingsPage("developer")))),
                new Group("Data & information", List.of(
                        new Entry("Backup & Restore", "Settings, ratings, bookmarks, theme and layout", R.id.settings_backup, () -> SideDrawerHook.openSettingsPage("backup")),
                        existing(page, R.id.settings_about, "About", "Version, diagnostics and GitHub"))));

        content.removeAllViews();
        // A measured pane constrains large windows without changing the host's navigation layout.
        LayoutUi.Pane pane = new LayoutUi.Pane(context, false);
        LinearLayout.LayoutParams paneParams = new LinearLayout.LayoutParams(-1, -2);
        paneParams.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(pane, paneParams);
        EditText search = new EditText(context);
        search.setSingleLine(true);
        search.setHint("Search settings");
        search.setContentDescription("Search settings");
        search.setMinHeight(FeatureSheets.dp(context, 48));
        search.setTextSize(16);
        search.setPadding(FeatureSheets.dp(context, 16), 0, FeatureSheets.dp(context, 16), 0);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(-1, -2);
        searchParams.topMargin = FeatureSheets.dp(context, 8);
        pane.addView(search, searchParams);
        LinearLayout groupContainer = FeatureSheets.column(context);
        pane.addView(groupContainer, new LinearLayout.LayoutParams(-1, -2));
        List<Rendered> rendered = new ArrayList<>();
        for (Group group : groups) {
            LinearLayout section = FeatureSheets.column(context);
            LinearLayout.LayoutParams sectionParams = new LinearLayout.LayoutParams(-1, -2);
            sectionParams.topMargin = FeatureSheets.dp(context, 16);
            groupContainer.addView(section, sectionParams);
            TextView heading = text(context, group.label, 14, true);
            heading.setAccessibilityHeading(true);
            heading.setPadding(FeatureSheets.dp(context, 4), 0, 0, FeatureSheets.dp(context, 8));
            section.addView(heading);
            LinearLayout card = FeatureSheets.column(context);
            section.addView(card, new LinearLayout.LayoutParams(-1, -2));
            List<LinearLayout> rows = new ArrayList<>();
            for (Entry entry : group.entries) {
                LinearLayout row = new LinearLayout(context);
                row.setTag("plus:card");
                row.setGravity(Gravity.CENTER_VERTICAL);
                android.widget.ImageView icon = new android.widget.ImageView(context);
                icon.setImageResource(iconFor(entry.id));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(FeatureSheets.dp(context, 24), FeatureSheets.dp(context, 24));
                iconParams.setMarginEnd(FeatureSheets.dp(context, 14));
                row.addView(icon, iconParams);
                LinearLayout labels = FeatureSheets.column(context);
                row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
                if (entry.id != 0) row.setId(entry.id);
                row.setFocusable(true);
                row.setClickable(true);
                row.setOnClickListener(v -> entry.action.run());
                labels.addView(text(context, entry.title, 16, true));
                labels.addView(text(context, entry.detail, 13, false));
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
                if (!rows.isEmpty()) rowParams.topMargin = FeatureSheets.dp(context, 8);
                card.addView(row, rowParams);
                rows.add(row);
            }
            rendered.add(new Rendered(group, section, card, rows));
        }
        // Use the actual safe pane width and font scale. Preserve search and row instances when reflowing.
        boolean[] columns = {false};
        pane.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            boolean wide = twoColumns(LayoutUi.toDp(context, right-left), context.getResources().getConfiguration().fontScale);
            if (wide == columns[0]) return;
            columns[0] = wide;
            pane.post(() -> {
                for (Rendered group : rendered) {
                    if (group.section.getParent() instanceof android.view.ViewGroup parent) parent.removeView(group.section);
                }
                groupContainer.removeAllViews();
                groupContainer.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                if (wide) {
                    LinearLayout first = FeatureSheets.column(context), second = FeatureSheets.column(context);
                    LinearLayout.LayoutParams firstParams = new LinearLayout.LayoutParams(0,-2,1);
                    firstParams.rightMargin = FeatureSheets.dp(context, 8);
                    groupContainer.addView(first,firstParams);
                    groupContainer.addView(second,new LinearLayout.LayoutParams(0,-2,1));
                    for (int i = 0; i < rendered.size(); i++) {
                        (i < 2 ? first : second).addView(rendered.get(i).section);
                    }
                } else for (Rendered group : rendered) groupContainer.addView(group.section);
            });
        });
        Runnable filter = () -> {
            String query = search.getText().toString().strip().toLowerCase(Locale.ROOT);
            for (Rendered group : rendered) {
                boolean present = false;
                for (int i = 0; i < group.rows.size(); i++) {
                    Entry entry = group.group.entries.get(i);
                    boolean matches = matches(query, entry.title, entry.detail);
                    group.rows.get(i).setVisibility(matches ? View.VISIBLE : View.GONE);
                    present |= matches;
                }
                group.section.setVisibility(present ? View.VISIBLE : View.GONE);
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            public void afterTextChanged(Editable s) {}
        });
        Runnable recolor = () -> {
            int[] palette = ThemeHook.settingsPalette();
            int bg = palette[0];
            int surface = palette[1];
            int accent = palette[3];
            var appearance = AppearanceController.getActiveConfig();
            double contrast = appearance.highContrast() ? 7 : 4.5;
            int primary = ThemeContrast.ensure(palette[2], surface, Color.WHITE, contrast);
            int headerText = ThemeContrast.ensure(palette[2], bg, Color.WHITE, contrast);
            int subduedSeed = ThemeHook.activeSubduedText();
            int secondary = ThemeContrast.ensure(subduedSeed, surface, primary, contrast);
            int headingColor = ThemeContrast.ensure(subduedSeed, bg, headerText, contrast);
            int border = GlassThemeTint.subtleBorder(surface, accent, appearance.highContrast());
            page.setClickable(true);
            page.setBackgroundColor(bg);
            if (page instanceof androidx.coordinatorlayout.widget.CoordinatorLayout coordinator) {
                coordinator.setStatusBarBackgroundColor(bg);
            }
            content.setBackgroundColor(bg);
            if (content.getParent() instanceof View scroll) {
                scroll.setBackgroundColor(bg);
            }
            View appbar = page.findViewById(R.id.appbar);
            if (appbar != null) {
                appbar.setBackgroundColor(bg);
                appbar.setElevation(0f);
                appbar.setStateListAnimator(null);
            }
            View toolbar = page.findViewById(R.id.toolbar);
            if (toolbar instanceof com.google.android.material.appbar.MaterialToolbar bar) {
                GlassStyle.restore(bar);
                bar.setBackgroundColor(bg);
                bar.setTitleTextColor(headerText);
                bar.setNavigationIconTint(headerText);
            }
            search.setTextColor(primary);
            search.setHintTextColor(secondary);
            search.setBackground(LayoutUi.surface(context, surface, border, 16));
            var spacing = LayoutUi.spacing(context);
            for (Rendered group : rendered) {
                ((TextView) group.section.getChildAt(0)).setTextColor(headingColor);
                group.card.setBackground(null);
                for (LinearLayout row : group.rows) {
                    GlassStyle.restore(row);
                    row.setPadding(FeatureSheets.dp(context, 14), FeatureSheets.dp(context, spacing.gapDp()),
                            FeatureSheets.dp(context, 14), FeatureSheets.dp(context, spacing.gapDp()));
                    row.setMinimumHeight(FeatureSheets.dp(context, Math.max(58, spacing.targetDp())));
                    row.setBackground(LayoutUi.surface(context, surface, border, 20));
                    row.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, LayoutUi.surface(context, Color.WHITE, Color.WHITE, 20)));
                    ((android.widget.ImageView) row.getChildAt(0)).setImageTintList(ColorStateList.valueOf(primary));
                    LinearLayout labels = (LinearLayout) row.getChildAt(1);
                    ((TextView) labels.getChildAt(0)).setTextColor(primary);
                    ((TextView) labels.getChildAt(1)).setTextColor(secondary);
                    if (row.getId() != View.NO_ID) GlassStyle.apply(row);
                }
            }
            pane.requestLayout();
        };
        int[] initialPalette = ThemeHook.settingsPalette();
        var initialAppearance = AppearanceController.getActiveConfig();
        AtomicBoolean visualSettingsDirty = new AtomicBoolean(false);
        recolor.run();
        Runnable onVisualSettingsChanged = () -> {
            visualSettingsDirty.set(true);
            recolor.run();
        };
        AppearanceController.addListener(onVisualSettingsChanged);
        ThemeHook.addPaletteListener(onVisualSettingsChanged);
        android.view.ViewTreeObserver.OnWindowFocusChangeListener focusListener = focused -> { if (focused) recolor.run(); };
        page.getViewTreeObserver().addOnWindowFocusChangeListener(focusListener);
        if (page.isAttachedToWindow()) {
            GlassStyle.registerOpaqueOverlay(page.getRootView(), page);
        }
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                GlassStyle.registerOpaqueOverlay(v.getRootView(), v);
            }
            public void onViewDetachedFromWindow(View v) {
                GlassStyle.unregisterOpaqueOverlay(v.getRootView(), v);
                AppearanceController.removeListener(onVisualSettingsChanged);
                ThemeHook.removePaletteListener(onVisualSettingsChanged);
                if (v.getViewTreeObserver().isAlive()) v.getViewTreeObserver().removeOnWindowFocusChangeListener(focusListener);
                if (shouldForceRefreshOnDetach(
                        visualSettingsDirty.get(),
                        initialPalette,
                        ThemeHook.settingsPalette(),
                        initialAppearance,
                        AppearanceController.getActiveConfig()
                )) {
                    ThemeHook.forceRefreshMountedViews();
                }
            }
        });
        // Avoid automatically opening the keyboard on entry.
        pane.setFocusableInTouchMode(true);
        pane.requestFocus();
    }

    /** Preserve original preference widgets and listeners; update their page chrome. */
    public static void styleDetail(View page) {
        Runnable update = () -> {
            int[] palette = ThemeHook.settingsPalette();
            page.setClickable(true);
            page.setBackgroundColor(palette[0]);
            if (page instanceof androidx.coordinatorlayout.widget.CoordinatorLayout coordinator) {
                coordinator.setStatusBarBackgroundColor(palette[0]);
            }
            styleToolbars(page, palette);
        };
        update.run();
        AppearanceController.addListener(update);
        ThemeHook.addPaletteListener(update);
        if (page.isAttachedToWindow()) {
            GlassStyle.registerOpaqueOverlay(page.getRootView(), page);
        }
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                GlassStyle.registerOpaqueOverlay(v.getRootView(), v);
            }
            public void onViewDetachedFromWindow(View v) {
                GlassStyle.unregisterOpaqueOverlay(v.getRootView(), v);
                AppearanceController.removeListener(update);
                ThemeHook.removePaletteListener(update);
            }
        });
    }

    private static void styleToolbars(View view, int[] palette) {
        if (view instanceof com.google.android.material.appbar.AppBarLayout appbar) {
            appbar.setBackgroundColor(palette[0]);
            appbar.setElevation(0f);
            appbar.setStateListAnimator(null);
            for (int i = 0; i < appbar.getChildCount(); i++) styleToolbars(appbar.getChildAt(i), palette);
        } else if (view instanceof com.google.android.material.appbar.MaterialToolbar toolbar) {
            GlassStyle.restore(toolbar);
            toolbar.setBackgroundColor(palette[0]);
            int color = ThemeContrast.ensure(palette[2], palette[0], Color.WHITE,
                    AppearanceController.getActiveConfig().highContrast() ? 7 : 4.5);
            toolbar.setTitleTextColor(color);
            toolbar.setNavigationIconTint(color);
        } else if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) styleToolbars(group.getChildAt(i), palette);
        }
    }

    static boolean shouldForceRefreshOnDetach(
            boolean listenerFired,
            int[] initialPalette,
            int[] currentPalette,
            Object initialAppearance,
            Object currentAppearance
    ) {
        if (listenerFired) return true;
        if (!Arrays.equals(initialPalette, currentPalette)) return true;
        return !Objects.equals(initialAppearance, currentAppearance);
    }

    static boolean twoColumns(int widthDp, float fontScale) { return widthDp >= 600 && fontScale < 1.3f; }

    static boolean matches(String query, String title, String detail) {
        return (title + " " + detail).toLowerCase(Locale.ROOT).contains(query);
    }

    private static int iconFor(int id) {
        if (id == R.id.settings_theme || id == R.id.settings_theme_colors || id == R.id.settings_appearance) return R.drawable.palette;
        if (id == R.id.settings_layout || id == R.id.settings_ui_order) return R.drawable.reorder;
        if (id == R.id.settings_lyrics) return R.drawable.music_note;
        if (id == R.id.settings_experimental) return R.drawable.experiment;
        if (id == R.id.settings_extensions || id == R.id.settings_developer) return R.drawable.code;
        if (id == R.id.settings_backup) return R.drawable.cloud_download;
        if (id == R.id.settings_about) return R.drawable.info;
        return R.drawable.wrench;
    }

    private static Entry existing(View page, int id, String title, String detail) {
        View old = page.findViewById(id);
        return new Entry(title, detail, id, old::performClick);
    }

    private static TextView text(Context context, String label, int size, boolean bold) {
        TextView view = FeatureSheets.text(context, label, size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }
}
