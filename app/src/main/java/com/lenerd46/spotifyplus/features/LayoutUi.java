package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import com.lenerd46.spotifyplus.References;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import android.content.res.Configuration;
import android.graphics.Color;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Only opt-in native Plus sheets use these layout helpers. */
public final class LayoutUi {
    private LayoutUi() {}

    static int dp(Context context, int value) { return FeatureSheets.dp(context, value); }

    static int toDp(Context context, int pixels) {
        return Math.round(pixels / context.getResources().getDisplayMetrics().density);
    }

    static LayoutProfiles.Resolved spacing(Context context) {
        return LayoutProfiles.resolve(LayoutPreferences.load(context), 1000,
                context.getResources().getConfiguration().fontScale);
    }

    public static Button button(Context context, String label, Runnable action) {
        Button button = FeatureSheets.button(context, label, action);
        LayoutProfiles.Resolved style = spacing(context);
        button.setMinHeight(dp(context, style.targetDp()));
        button.setMinimumHeight(dp(context, style.targetDp()));
        button.setMinWidth(dp(context, LayoutProfiles.MIN_TOUCH_DP));
        button.setMinimumWidth(dp(context, LayoutProfiles.MIN_TOUCH_DP));
        button.setMaxLines(Integer.MAX_VALUE);
        button.setGravity(Gravity.CENTER);
        var appearance = AppearanceController.getActiveConfig();
        int[] palette = com.lenerd46.spotifyplus.hooks.ThemeHook.settingsPalette();
        int fill = palette[1];
        int accent = palette[3];
        double ratio = appearance.highContrast() ? 7 : 4.5;
        int stroke = com.lenerd46.spotifyplus.theme.GlassThemeTint.subtleBorder(fill, accent, appearance.highContrast());
        int textColor = ThemeContrast.ensure(palette[2], fill, Color.WHITE, ratio);
        int disabledText = ThemeContrast.blend(fill, textColor, 0.50f) | 0xFF000000;
        button.setTextColor(new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{disabledText, textColor}
        ));
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused = surface(context, fill, accent, 14);
        focused.setStroke(dp(context, 2), accent);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, surface(context, fill, stroke, 14));
        int rippleColor = (textColor & 0x00FFFFFF) | 0x33000000;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), states, surface(context, Color.WHITE, Color.WHITE, 14)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(context, style.gapDp());
        button.setLayoutParams(params);
        return button;
    }

    static GradientDrawable surface(Context context, int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radius));
        drawable.setStroke(dp(context, 1), stroke);
        return drawable;
    }

    /** Measured after the scroll viewport's safe insets; no resource density changes. */
    static final class Pane extends LinearLayout {
        private final boolean editor;
        private LayoutProfiles.Resolved last;

        Pane(Context context, boolean editor) {
            super(context);
            this.editor = editor;
            setOrientation(VERTICAL);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int available = toDp(getContext(), MeasureSpec.getSize(widthSpec));
            float font = getResources().getConfiguration().fontScale;
            LayoutProfiles.Resolved value = LayoutProfiles.resolve(
                    editor ? LayoutProfiles.DEFAULT : LayoutPreferences.load(getContext()), available, font);
            int width = editor ? Math.min(available, 1000) : value.widthDp();
            if (!value.equals(last)) {
                int padding = dp(getContext(), value.paddingDp());
                setPaddingRelative(padding, padding, padding, padding);
                last = value;
            }
            super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(widthSpec),
                    dp(getContext(), width)), MeasureSpec.EXACTLY), heightSpec);
        }

        @Override protected void onConfigurationChanged(Configuration configuration) {
            super.onConfigurationChanged(configuration);
            last = null;
            requestLayout();
        }
    }

    static void attach(ScrollView scroll, Pane pane) {
        FrameLayout frame = new FrameLayout(scroll.getContext());
        frame.addView(pane, new FrameLayout.LayoutParams(-1, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroll.addView(frame, new ScrollView.LayoutParams(-1, -2));
    }
    /** Reflow children without removing them; Android keeps focus and input state. */
    static final class AdaptiveRow extends LinearLayout {
        private final int threshold, gap;
        private boolean arranged;
        AdaptiveRow(Context context, int threshold, int gap) {
            super(context); this.threshold=threshold; this.gap=gap;
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            boolean horizontal=LayoutUi.toDp(getContext(),MeasureSpec.getSize(widthSpec))>=threshold &&
                    getResources().getConfiguration().fontScale<1.3f;
            int orientation=horizontal?HORIZONTAL:VERTICAL;
            if(!arranged||getOrientation()!=orientation) {
                setOrientation(orientation);
                for(int i=0;i<getChildCount();i++) {
                    LayoutParams params=horizontal?new LayoutParams(0,-2,1):new LayoutParams(-1,-2);
                    if(i>0) {
                        if(horizontal)params.setMarginStart(LayoutUi.dp(getContext(),gap));
                        else params.topMargin=LayoutUi.dp(getContext(),gap);
                    }
                    getChildAt(i).setLayoutParams(params);
                }
                arranged=true;
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }

    static void watchText(EditText view, Consumer<String> changed) {
        view.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence value,int start,int before,int count) {
                changed.accept(value.toString());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
    }

    /** A Plus-owned dialog can restore its draft when only its host configuration changes. */
    static void recreateWith(Activity activity, BiFunction<Activity,Runnable,Dialog> opener) {
        if(activity == References.currentActivity && !activity.isFinishing() && !activity.isDestroyed())
            new RecreatingSheet(activity,opener).open(activity);
    }

    private static final class RecreatingSheet implements Application.ActivityLifecycleCallbacks {
        private final Application app;
        private final int task;
        private final Class<?> type;
        private final BiFunction<Activity,Runnable,Dialog> opener;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Runnable expiry = this::finish;
        private Activity owner;
        private Dialog dialog;
        private boolean waiting, closed;

        RecreatingSheet(Activity activity, BiFunction<Activity,Runnable,Dialog> opener) {
            app=activity.getApplication();
            task=activity.getTaskId();
            type=activity.getClass();
            this.opener=opener;
            app.registerActivityLifecycleCallbacks(this);
        }

        void open(Activity activity) {
            owner=activity;
            waiting=false;
            main.removeCallbacks(expiry);
            try {
                dialog=opener.apply(activity,()->{
                    if(owner!=activity)return;
                    if(activity.isChangingConfigurations()) waitForReplacement();
                    else finish();
                });
                if(dialog==null)finish();
            } catch(RuntimeException error) {
                finish();
                throw error;
            }
        }

        private void waitForReplacement() {
            waiting=true;
            main.removeCallbacks(expiry);
            main.postDelayed(expiry,30000);
        }

        private void finish() {
            if(closed)return;
            closed=true;
            app.unregisterActivityLifecycleCallbacks(this);
            main.removeCallbacks(expiry);
            owner=null;
            dialog=null;
        }

        @Override public void onActivityDestroyed(Activity activity) {
            if(activity!=owner)return;
            if(!activity.isChangingConfigurations()){finish();return;}
            waitForReplacement();
            if(dialog!=null)dialog.dismiss();
            owner=null;
            dialog=null;
        }

        @Override public void onActivityResumed(Activity activity) {
            if(!waiting||closed)return;
            if(activity.getTaskId()!=task||activity.getClass()!=type){finish();return;}
            activity.getWindow().getDecorView().post(()->{
                if(!closed&&waiting&&References.currentActivity==activity&&
                        !activity.isFinishing()&&!activity.isDestroyed())open(activity);
            });
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    }}



