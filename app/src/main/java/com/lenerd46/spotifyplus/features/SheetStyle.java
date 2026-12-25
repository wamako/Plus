package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.function.Consumer;
import static com.lenerd46.spotifyplus.features.FeatureSheets.dp;

/** Styling is scoped to Plus dialogs. Rows can arrive after a load or be detached by ListView. */
public final class SheetStyle {
    private SheetStyle() {}

    private static SheetColors colors() {
        return SheetColors.resolve(ThemeHook.settingsPalette(), AppearanceController.getActiveConfig());
    }

    private static void bind(View view, Consumer<SheetColors> draw) {
        Runnable update = () -> draw.accept(colors());
        View.OnAttachStateChangeListener listener = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                update.run();
                AppearanceController.addListener(update);
                ThemeHook.addPaletteListener(update);
            }
            public void onViewDetachedFromWindow(View v) {
                AppearanceController.removeListener(update);
                ThemeHook.removePaletteListener(update);
                if (GlassTargets.taggedCategory(v.getTag()) != null) GlassStyle.detach(v);
            }
        };
        view.addOnAttachStateChangeListener(listener);
        if (view.isAttachedToWindow()) listener.onViewAttachedToWindow(view);
    }

    static void page(View view) {
        bind(view, c -> view.setBackgroundColor(c.page()));
    }

    static TextView text(Context context, String label, int size) {
        TextView view = FeatureSheets.text(context, label, size);
        bind(view, c -> view.setTextColor(c.text(c.page(), c.preferred())));
        return view;
    }

    static void muted(TextView view) {
        bind(view, c -> view.setTextColor(c.text(c.page(), 0xffbfcac5)));
    }

    static TextView section(Context context, String label) {
        TextView heading = text(context, label, 18);
        heading(heading);
        int gap = dp(context, LayoutUi.spacing(context).gapDp());
        heading.setPadding(0, gap, 0, gap);
        return heading;
    }

    static void warning(TextView view) {
        bind(view, c -> view.setTextColor(c.cardText(0xffffd479)));
    }

    static void error(TextView view) {
        bind(view, c -> view.setTextColor(c.text(c.page(), 0xffffb4b4)));
    }

    public static void cardText(TextView view) {
        bind(view, c -> view.setTextColor(c.cardText(c.preferred())));
    }

    static void heading(TextView view) {
        view.setTypeface(null, android.graphics.Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
    }

    public static LinearLayout card(Context context) {
        LinearLayout card = FeatureSheets.column(context);
        LayoutProfiles.Resolved spacing = LayoutUi.spacing(context);
        int pad = dp(context, spacing.paddingDp());
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(context, spacing.gapDp());
        card.setLayoutParams(params);
        decorate(card, "plus:card", 20);
        return card;
    }

    static void decorateRow(View row) {
        decorate(row, "plus:card", 20);
    }

    private static void decorate(View view, String tag, int radius) {
        view.setTag(tag);
        bind(view, c -> {
            GlassStyle.restore(view);
            view.setBackgroundTintList(null);
            view.setBackground(LayoutUi.surface(view.getContext(), c.surface(), c.line(c.surface()), radius));
            if (view instanceof Button button) {
                button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                        new int[]{c.cardText(0xffbfcac5), c.cardText(c.preferred())}));
            }
            GlassStyle.apply(view);
        });
        if (view instanceof Button || view.isClickable()) {
            view.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null,
                    LayoutUi.surface(view.getContext(), Color.WHITE, Color.WHITE, radius)));
        }
    }

    static void notice(View panel, TextView label) {
        bind(label, c -> {
            int textColor = c.text(c.selected(), c.preferred());
            android.graphics.drawable.Drawable surface = LayoutUi.surface(panel.getContext(), c.selected(), c.line(c.selected()), 18);
            if (panel.isClickable()) {
                int rippleColor = (textColor & 0x00ffffff) | 0x26000000;
                panel.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), surface, null));
            } else {
                panel.setBackground(surface);
            }
            label.setTextColor(textColor);
        });
    }

    public static void report(TextView details) {
        bind(details, c -> {
            details.setBackground(LayoutUi.surface(details.getContext(), c.page(), c.line(c.page()), 14));
            details.setTextColor(c.text(c.page(), c.preferred()));
        });
    }

    static void field(EditText input) {
        Context context = input.getContext();
        int pad = dp(context, 12);
        input.setPadding(pad, pad, pad, pad);
        input.setMinHeight(dp(context, LayoutUi.spacing(context).targetDp()));
        bind(input, c -> {
            input.setBackgroundTintList(null);
            input.setBackground(LayoutUi.surface(context, c.page(), c.line(c.page()), 14));
            input.setTextColor(c.text(c.page(), c.preferred()));
            input.setHintTextColor(c.text(c.page(), 0xffbfcac5));
        });
    }

    public static Button action(Context context, String label, Runnable click) {
        Button button = LayoutUi.button(context, label, click);
        decorate(button, "plus:action", 28);
        return button;
    }

    static Button primary(Context context, String label, Runnable click) {
        Button button = LayoutUi.button(context, label, click);
        bind(button, c -> paint(button, c.accent(), ThemeContrast.bestText(c.accent()), c.line(c.accent())));
        return button;
    }

    static Button choice(Context context, String label, Runnable click) {
        Button button = LayoutUi.button(context, label, click);
        bind(button, c -> paintChoice(button, c));
        return button;
    }

    static void select(Button button, boolean selected) {
        button.setSelected(selected);
        button.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        if (button.isAttachedToWindow()) paintChoice(button, colors());
    }

    private static void paintChoice(Button button, SheetColors c) {
        boolean selected = button.isSelected();
        int fill = selected ? c.selected() : c.surface();
        int stroke = selected ? ThemeContrast.ensure(c.accent(), fill, ThemeContrast.bestText(fill), 3) : c.line(fill);
        paint(button, fill, c.text(fill, c.preferred()), stroke);
    }

    private static void paint(Button button, int fill, int text, int stroke) {
        button.setTextColor(text);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                LayoutUi.surface(button.getContext(), fill, stroke, 28), null));
    }
}
