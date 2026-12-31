package com.lenerd46.spotifyplus.features;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Switch;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/** Called after API-2 writes native props. Untagged extension content owns its colors. */
public final class ExtensionStyle {
    private static final Map<View, Boolean> switchStates = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<View> switchDelegates = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ThreadLocal<Boolean> dispatchingSwitchEvent = ThreadLocal.withInitial(() -> Boolean.FALSE);

    record SwitchSemantics(
            String className,
            boolean checkable,
            boolean checked,
            String stateDescription,
            boolean notifyLegacyStateChange
    ) {}

    static SwitchSemantics resolveSwitchSemantics(Boolean previousChecked, boolean checked) {
        return new SwitchSemantics(
                Switch.class.getName(),
                true,
                checked,
                checked ? "On" : "Off",
                previousChecked != null && previousChecked != checked
        );
    }

    static boolean shouldSuppressPrematureClickEvent(boolean dispatching, int eventType) {
        return eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && !dispatching;
    }

    private ExtensionStyle() {}

    private static void applySwitchSemantics(View view, boolean checked) {
        Boolean previous = switchStates.put(view, checked);
        SwitchSemantics semantics = resolveSwitchSemantics(previous, checked);
        if (switchDelegates.add(view)) {
            view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void sendAccessibilityEvent(View host, int eventType) {
                    if (shouldSuppressPrematureClickEvent(Boolean.TRUE.equals(dispatchingSwitchEvent.get()), eventType)) {
                        return;
                    }
                    super.sendAccessibilityEvent(host, eventType);
                }

                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    Boolean current = switchStates.get(host);
                    boolean isOn = current != null && current;
                    info.setClassName(Switch.class.getName());
                    info.setCheckable(true);
                    info.setChecked(isOn);
                    if (Build.VERSION.SDK_INT >= 30) {
                        info.setStateDescription(isOn ? "On" : "Off");
                    }
                }

                @Override
                public void onInitializeAccessibilityEvent(View host, AccessibilityEvent event) {
                    super.onInitializeAccessibilityEvent(host, event);
                    Boolean current = switchStates.get(host);
                    boolean isOn = current != null && current;
                    event.setClassName(Switch.class.getName());
                    event.setChecked(isOn);
                }
            });
        }
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Objects.equals(view.getStateDescription(), semantics.stateDescription())) {
                view.setStateDescription(semantics.stateDescription());
            }
        } else if (semantics.notifyLegacyStateChange()) {
            dispatchingSwitchEvent.set(Boolean.TRUE);
            try {
                view.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED);
            } finally {
                dispatchingSwitchEvent.set(Boolean.FALSE);
            }
        }
    }

    public static void apply(View view, String role) {
        if (!role.startsWith("plus:")) return;
        if (role.equals("plus:switch:on") || role.equals("plus:switch:off")
                || role.equals("plus:card:switch:on") || role.equals("plus:card:switch:off")) {
            applySwitchSemantics(view, role.endsWith(":on"));
            if (GlassTargets.taggedCategory(role) != null) {
                GlassStyle.apply(view);
            }
            return;
        }
        if (GlassTargets.taggedCategory(role) != null) {
            GlassStyle.apply(view);
            return;
        }
        int[] palette = ThemeHook.settingsPalette();
        double ratio = AppearanceController.getActiveConfig().highContrast() ? 7 : 4.5;
        // Suite and Marketplace use light foregrounds, including icons and inline text.
        int base = ThemeContrast.ensure(palette[0], Color.WHITE, Color.BLACK, ratio);
        int surface = ThemeContrast.ensure(palette[1], Color.WHITE, Color.BLACK, ratio);
        switch (role) {
            case "plus:page" -> view.setBackgroundColor(base);
            case "plus:field", "plus:surface" -> {
                if (view.getBackground() instanceof GradientDrawable drawable) drawable.setColor(surface);
            }
            case "plus:text", "plus:muted" -> {
                if (view instanceof TextView text) {
                    int preferred = role.equals("plus:muted") ? 0xffbfcac5 : palette[2];
                    int lighter = ThemeContrast.luminance(base) > ThemeContrast.luminance(surface) ? base : surface;
                    text.setTextColor(ThemeContrast.ensure(preferred, lighter, Color.WHITE, ratio));
                }
            }
            case "plus:status" -> view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
    }
}
