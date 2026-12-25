package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native Android settings chrome around the existing API-2 Android view renderer. */
public final class NativeSettingsChildHost {
    private NativeSettingsChildHost() {}

    static LinearLayout header(Activity activity, String title, Runnable dismiss) {
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setTag("plus:header");
        int edge = FeatureSheets.dp(activity, 56);
        header.setMinimumHeight(FeatureSheets.dp(activity, 64));
        TextView back = FeatureSheets.text(activity, "←", 25);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> dismiss.run());
        back.setFocusable(true);
        back.setContentDescription("Back");
        header.addView(back, new LinearLayout.LayoutParams(edge, edge));
        TextView heading = FeatureSheets.text(activity, title, 17);
        heading.setGravity(Gravity.CENTER);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(new View(activity), new LinearLayout.LayoutParams(edge, 1));
        Runnable recolor = () -> {
            int[] palette = ThemeHook.settingsPalette();
            int bg = palette[0];
            GlassStyle.restore(header);
            header.setBackgroundColor(bg);
            int color = ThemeContrast.ensure(palette[2], bg, Color.WHITE,
                    AppearanceController.getActiveConfig().highContrast() ? 7 : 4.5);
            heading.setTextColor(color);
            back.setTextColor(color);
        };
        recolor.run();
        header.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                AppearanceController.addListener(recolor);
                ThemeHook.addPaletteListener(recolor);
                recolor.run();
            }
            public void onViewDetachedFromWindow(View v) {
                AppearanceController.removeListener(recolor);
                ThemeHook.removePaletteListener(recolor);
                GlassStyle.detach(v);
            }
        });
        return header;
    }

    public static boolean hasOwnHeader(String script) {
        return switch (script) {
            case "com.lenerd.marketplace", "com.wamako.bookmarksplus", "com.wamako.genres",
                 "com.wamako.listeningstats", "com.wamako.playlistplus", "com.wamako.sortplay",
                 "com.wamako.shuffleplus" -> true;
            default -> false;
        };
    }

    public static ViewGroup show(Activity activity, String title, Runnable close, boolean settings) {
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        LinearLayout shell = FeatureSheets.column(activity);
        shell.setClickable(true);
        int[] initialPalette = ThemeHook.settingsPalette();
        var initialAppearance = AppearanceController.getActiveConfig();
        AtomicBoolean visualSettingsDirty = new AtomicBoolean(false);
        AtomicBoolean exitRefreshChecked = new AtomicBoolean(false);
        Runnable dismiss = () -> {
            close.run();
            if (shell.getParent() == decor) decor.removeView(shell);
        };
        LinearLayout header = header(activity, title, dismiss);
        shell.addView(header, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout body = new FrameLayout(activity);
        shell.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                shell.setPadding(safe.left, 0, safe.right, safe.bottom);
                header.setPadding(0, safe.top, 0, 0);
            } else {
                shell.setPadding(insets.getSystemWindowInsetLeft(), 0, insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                header.setPadding(0, insets.getSystemWindowInsetTop(), 0, 0);
            }
            return insets;
        });
        // The renderer owns its native child; removing that child returns to the native menu.
        body.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            public void onChildViewAdded(View parent, View child) {}
            public void onChildViewRemoved(View parent, View child) {
                if (body.getChildCount() == 0 && shell.getParent() == decor) {
                    decor.removeView(shell);
                }
            }
        });
        Runnable update = () -> {
            int[] palette = ThemeHook.settingsPalette();
            shell.setBackgroundColor(palette[0]);
        };
        update.run();
        Runnable onVisualChange = () -> {
            visualSettingsDirty.set(true);
            update.run();
        };
        decor.addView(shell, new ViewGroup.LayoutParams(-1, -1));
        shell.requestApplyInsets();
        AppearanceController.addListener(onVisualChange);
        ThemeHook.addPaletteListener(onVisualChange);
        // Standalone extensions may handle Back inside their own pages.
        Runnable unregisterBack = settings && android.os.Build.VERSION.SDK_INT >= 33 ? registerBack(activity, dismiss) : () -> {};
        shell.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) {
                AppearanceController.removeListener(onVisualChange);
                ThemeHook.removePaletteListener(onVisualChange);
                unregisterBack.run();
                if (exitRefreshChecked.compareAndSet(false, true)
                        && NativeSettingsMenu.shouldForceRefreshOnDetach(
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
        return body;
    }

    private static Runnable registerBack(Activity activity, Runnable close) {
        android.window.OnBackInvokedCallback callback = close::run;
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback);
        return () -> activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
    }
}
