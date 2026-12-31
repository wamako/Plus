package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native Android settings chrome around the existing API-2 Android view renderer. */
public final class NativeSettingsChildHost {
    private static final class LegacyBackEntry {
        final WeakReference<Activity> activity;
        final WeakReference<View> shell;
        final Runnable dismiss;

        LegacyBackEntry(Activity activity, View shell, Runnable dismiss) {
            this.activity = new WeakReference<>(activity);
            this.shell = new WeakReference<>(shell);
            this.dismiss = dismiss;
        }
    }

    private static final Deque<LegacyBackEntry> legacyBackStack = new ArrayDeque<>();
    private static final AtomicBoolean legacyBackHooked = new AtomicBoolean(false);

    private NativeSettingsChildHost() {}

    static LinearLayout header(Activity activity, String title, Runnable dismiss) {
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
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
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(new View(activity), new LinearLayout.LayoutParams(edge, 1));
        Runnable recolor = () -> {
            int[] palette = ThemeHook.settingsPalette();
            int bg = palette[0];
            int accent = palette[3];
            GlassStyle.restore(header);
            header.setBackgroundColor(bg);
            int color = ThemeContrast.ensure(palette[2], bg, Color.WHITE,
                    AppearanceController.getActiveConfig().highContrast() ? 7 : 4.5);
            heading.setTextColor(color);
            back.setTextColor(color);
            StateListDrawable states = new StateListDrawable();
            GradientDrawable focused = new GradientDrawable();
            focused.setShape(GradientDrawable.OVAL);
            focused.setColor((accent & 0x00FFFFFF) | 0x26000000);
            focused.setStroke(FeatureSheets.dp(activity, 2), accent);
            states.addState(new int[]{android.R.attr.state_focused}, focused);
            states.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            int rippleColor = (color & 0x00FFFFFF) | 0x33000000;
            back.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), states, mask));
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
        if (Build.VERSION.SDK_INT >= 28) shell.setAccessibilityPaneTitle(title);
        int[] initialPalette = ThemeHook.settingsPalette();
        var initialAppearance = AppearanceController.getActiveConfig();
        AtomicBoolean visualSettingsDirty = new AtomicBoolean(false);
        AtomicBoolean exitRefreshChecked = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);
        Runnable[] unregisterBackRef = {() -> {}};
        Runnable dismiss = () -> {
            if (!closed.compareAndSet(false, true)) return;
            try { close.run(); } catch (Throwable ignored) {}
            unregisterBackRef[0].run();
            GlassStyle.unregisterOpaqueOverlay(decor, shell);
            ModalFocusGuard.pop(shell);
            if (shell.getParent() == decor) decor.removeView(shell);
        };
        LinearLayout header = header(activity, title, dismiss);
        View backButton = header.getChildAt(0);
        shell.addView(header, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout body = new FrameLayout(activity);
        shell.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                var ime = insets.getInsets(android.view.WindowInsets.Type.ime());
                shell.setPadding(safe.left, 0, safe.right, Math.max(safe.bottom, ime.bottom));
                header.setPadding(0, safe.top, 0, 0);
            } else {
                shell.setPadding(insets.getSystemWindowInsetLeft(), 0, insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                header.setPadding(0, insets.getSystemWindowInsetTop(), 0, 0);
            }
            return insets;
        });
        // The renderer owns its native child; removing that child returns to the native menu
        // without double-sending side.close after S.Surfaces.close() already disposed the host.
        body.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            public void onChildViewAdded(View parent, View child) {}
            public void onChildViewRemoved(View parent, View child) {
                if (body.getChildCount() == 0 && shell.getParent() == decor) {
                    closed.set(true);
                    unregisterBackRef[0].run();
                    GlassStyle.unregisterOpaqueOverlay(decor, shell);
                    ModalFocusGuard.pop(shell);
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
        GlassStyle.registerOpaqueOverlay(decor, shell);
        ModalFocusGuard.push(decor, shell, backButton);
        shell.requestApplyInsets();
        AppearanceController.addListener(onVisualChange);
        ThemeHook.addPaletteListener(onVisualChange);
        // Standalone and headerless extensions handle Back through AndroidBackHook -> android.backPressed.
        // Platform overlay callbacks can run before the IME's own callback.
        Runnable systemBack = () -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var insets = shell.getRootWindowInsets();
                var controller = shell.getWindowInsetsController();
                if (controller != null && insets != null && insets.isVisible(android.view.WindowInsets.Type.ime())) {
                    controller.hide(android.view.WindowInsets.Type.ime());
                    return;
                }
            }
            dismiss.run();
        };
        Runnable unregisterBack = !settings ? () -> {}
                : Build.VERSION.SDK_INT >= 33 ? registerBack(activity, systemBack)
                : registerLegacySettingsBack(activity, shell, systemBack);
        unregisterBackRef[0] = unregisterBack;
        shell.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) {
                AppearanceController.removeListener(onVisualChange);
                ThemeHook.removePaletteListener(onVisualChange);
                unregisterBack.run();
                GlassStyle.unregisterOpaqueOverlay(decor, shell);
                ModalFocusGuard.pop(shell);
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
        AtomicBoolean registered = new AtomicBoolean(true);
        return () -> {
            if (registered.compareAndSet(true, false))
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
        };
    }

    private static Runnable registerLegacySettingsBack(Activity activity, View shell, Runnable dismiss) {
        ensureLegacyBackHook();
        LegacyBackEntry entry = new LegacyBackEntry(activity, shell, dismiss);
        synchronized (legacyBackStack) {
            legacyBackStack.push(entry);
        }
        return () -> {
            synchronized (legacyBackStack) {
                legacyBackStack.remove(entry);
            }
        };
    }

    private static void ensureLegacyBackHook() {
        if (!legacyBackHooked.compareAndSet(false, true)) return;
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onBackPressed", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    LegacyBackEntry top = null;
                    synchronized (legacyBackStack) {
                        while (!legacyBackStack.isEmpty()) {
                            LegacyBackEntry candidate = legacyBackStack.peek();
                            View s = candidate.shell.get();
                            Activity a = candidate.activity.get();
                            if (s == null || a == null || !s.isAttachedToWindow()) {
                                legacyBackStack.pop();
                                continue;
                            }
                            if (a == param.thisObject) top = candidate;
                            break;
                        }
                    }
                    if (top != null) {
                        param.setResult(null);
                        top.dismiss.run();
                    }
                }
            });
        } catch (Throwable ignored) {
            legacyBackHooked.set(false);
        }
    }
}
