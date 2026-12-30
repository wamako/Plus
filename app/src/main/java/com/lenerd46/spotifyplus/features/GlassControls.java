package com.lenerd46.spotifyplus.features;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Checkable;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Background-only feedback. No touch listeners, child transforms or retained child views. */
final class GlassControls {
    private final boolean navigation;
    private final float dp;
    private final AppearanceProfiles.ResolvedAppearanceConfig config;
    private final Runnable invalidate;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF start = new RectF(), current = new RectF(), target = new RectF();
    private final RectF press = new RectF(), rect = new RectF();
    private final int[] origin = new int[2], location = new int[2];
    private final ValueAnimator slide = ValueAnimator.ofFloat(0f, 1f);
    private final ValueAnimator release = ValueAnimator.ofFloat(0f, 1f);
    private int fill, rim, remaining;
    private float pressure;
    private boolean down, ambiguous;
    private View selected, pressed;

    GlassControls(boolean navigation, float dp, AppearanceProfiles.ResolvedAppearanceConfig config,
                  Runnable invalidate) {
        this.navigation = navigation;
        this.dp = dp;
        this.config = config;
        this.invalidate = invalidate;
        slide.setInterpolator(new DecelerateInterpolator());
        slide.setDuration(config.transitionMs(240));
        slide.addUpdateListener(anim -> {
            float t = anim.getAnimatedFraction();
            float stretch = 24 * dp;
            current.set(CapsuleStyle.edge(start.left,target.left,t,stretch,false),
                    start.top + (target.top-start.top)*t,
                    CapsuleStyle.edge(start.right,target.right,t,stretch,true),
                    start.bottom + (target.bottom-start.bottom)*t);
            invalidate.run();
        });
        release.setDuration(config.transitionMs(150));
        release.addUpdateListener(anim -> {
            pressure = 1f - anim.getAnimatedFraction();
            invalidate.run();
        });
    }

    void palette(int accent, int sheen) {
        fill = CapsuleStyle.fill(accent, sheen, config.highContrast());
        rim = ThemeContrast.blend(accent | 0xff000000, 0xffffffff, config.highContrast() ? 1f : .58f);
    }

    // Bound traversal to the small native control tree. A selected label belongs to its
    // clickable tab. Never guess a tab from order, text or a press alone.
    private void scan(View node, View action, int depth) {
        if (--remaining < 0 || depth > 8 || node.getVisibility() != View.VISIBLE
                || node.getAlpha() == 0 || !node.isEnabled()) return;
        if (depth > 0 && GlassStyle.isPlayerSurface(node)) return;
        if ((depth > 0 || !navigation) && node.isClickable()) action = node;
        if (action != null) {
            // Keyboard and D-pad focus share press feedback without activating a tab.
            if (node.isPressed() || (node.isFocused() && !node.isInTouchMode() && pressed==null)) pressed = action;
            if (navigation && (node.isSelected() || node.isActivated()
                    || node instanceof Checkable check && check.isChecked())) {
                if (selected != null && selected != action) ambiguous = true;
                selected = action;
            }
        }
        if (node instanceof ViewGroup group) {
            for (int i=0; i<group.getChildCount() && remaining>0; i++) {
                scan(group.getChildAt(i), action, depth+1);
            }
        }
    }

    private void bounds(View bar, View child) {
        rect.setEmpty();
        if (child == null || child.getWidth() <= 0 || child.getHeight() <= 0) return;
        bar.getLocationInWindow(origin);
        child.getLocationInWindow(location);
        float x = location[0]-origin[0], y = location[1]-origin[1];
        rect.set(x,y,x+child.getWidth(),y+child.getHeight());
        if (!rect.intersect(0,0,bar.getWidth(),bar.getHeight())) {
            rect.setEmpty();
            return;
        }
        float inset = Math.min(4*dp, Math.min(rect.width(),rect.height())*.12f);
        rect.inset(inset,inset);
    }

    void update(View bar) {
        remaining = 96;
        ambiguous = false;
        try {
            scan(bar,null,0);
            boolean animate = !config.reducedMotion() && ValueAnimator.areAnimatorsEnabled();
            if (navigation) {
                bounds(bar, ambiguous ? null : selected);
                if (!target.equals(rect)) {
                    slide.cancel();
                    start.set(current);
                    target.set(rect);
                    if (animate && !start.isEmpty() && !target.isEmpty()) slide.start();
                    else current.set(target);
                    invalidate.run();
                }
            }
            if (pressed == null && !down) return;
            bounds(bar,pressed);
            if (!rect.isEmpty()) {
                if (!down || !press.equals(rect)) {
                    release.cancel();
                    press.set(rect);
                    pressure = 1;
                    down = true;
                    invalidate.run();
                }
            } else if (down) {
                down = false;
                if (animate) release.start();
                else pressure = 0;
                invalidate.run();
            }
        } finally {
            selected = pressed = null;
        }
    }

    void draw(Canvas canvas, int alpha) {
        if (!current.isEmpty()) pill(canvas,current,alpha, false);
        if (pressure > 0) {
            rect.set(press);
            float inset = Math.min(2*dp, Math.min(rect.width(),rect.height())*.08f)*pressure;
            rect.inset(inset,inset);
            pill(canvas,rect,Math.round(alpha*pressure),true);
        }
    }

    private void pill(Canvas canvas, RectF box, int alpha, boolean active) {
        float r = Math.min(box.width(),box.height())*.5f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        int selectedAlpha = config.highContrast() ? 180 : switch (config.style()) {
            case CRYSTAL -> 88;
            case FROSTED -> 140;
            case ARTWORK -> 152;
            default -> 112;
        };
        paint.setAlpha(alpha * (active ? 192 : selectedAlpha) / 255);
        canvas.drawRoundRect(box,r,r,paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp * (config.highContrast() ? 1.5f : .8f));
        paint.setColor(rim);
        paint.setAlpha(alpha * (config.highContrast() ? 220 : active ? 136 : 84) / 255);
        canvas.drawRoundRect(box,r,r,paint);
    }

    void reset() {
        slide.cancel();
        release.cancel();
        current.setEmpty();
        target.setEmpty();
        down = false;
        pressure = 0;
    }
}
