package com.lenerd46.spotifyplus.features;

import android.annotation.TargetApi;
import android.graphics.*;
import android.view.View;
import android.view.ViewGroup;
import java.util.List;

/** One UI-thread display list per window. Never record the window or a player ancestor. */
@TargetApi(31)
final class SharedGlassBackdrop {
    private final RenderNode strip = new RenderNode("Plus glass backdrop");
    private final Rect area = new Rect();
    private final Rect next = new Rect();
    private final Rect bounds = new Rect();
    private final Rect probe = new Rect();
    private final int[] location = new int[2];
    private View source;
    private long epoch, recordedAt, revision;
    private int originX, originY, divisor, radius;
    private boolean dirty, disabled;

    private void locate(View view, Rect out) {
        view.getLocationInWindow(location);
        out.set(location[0], location[1], location[0]+view.getWidth(), location[1]+view.getHeight());
    }

    static boolean isContentCandidate(boolean isViewGroup, boolean willNotDraw,
                                      boolean hasDrawable, boolean hasVisibleIntersectingChild) {
        return !isViewGroup || !willNotDraw || hasDrawable || hasVisibleIntersectingChild;
    }

    private boolean hasVisibleContent(View view, Rect targetRect, int depth) {
        if (!view.isShown() || view.getAlpha() == 0f || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
        locate(view, probe);
        if (!Rect.intersects(probe, targetRect)) return false;
        if (!(view instanceof ViewGroup group)) return true;
        boolean hasDrawable = view.getBackground() != null || view.getForeground() != null;
        if (isContentCandidate(true, view.willNotDraw(), hasDrawable, false)) return true;
        if (depth >= 8) return true;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (hasVisibleContent(group.getChildAt(i), targetRect, depth + 1)) return true;
        }
        return false;
    }

    // Walk outward from the first control. A candidate must sit behind every
    // control at this level, including when both live inside a common overlay.
    private View findSource(List<View> targets) {
        View branch = targets.get(0);
        while (branch.getParent() instanceof ViewGroup group) {
            int first = group.indexOfChild(branch);
            float z = branch.getZ();
            boolean common = true;
            for (int i=1; i<targets.size(); i++) {
                View child = targets.get(i);
                while (child.getParent()!=group && child.getParent() instanceof View parent) child=parent;
                if (child.getParent()!=group) { common=false; break; }
                first = Math.min(first, group.indexOfChild(child));
                z = Math.min(z, child.getZ());
            }
            if (common) {
                for (int i=first-1; i>=0; i--) {
                    View candidate=group.getChildAt(i);
                    if (!candidate.isShown() || candidate.getAlpha()!=1f || candidate.getZ()>z
                            || !candidate.getMatrix().isIdentity() || candidate instanceof android.view.SurfaceView) continue;
                    locate(candidate, bounds);
                    if (bounds.contains(next) && hasVisibleContent(candidate, next, 0)) return candidate;
                }
            }
            branch=group;
        }
        return null;
    }

    /** Returns true when consumers need to re-record their local crop. */
    boolean prepare(List<View> targets, AppearanceProfiles.ResolvedAppearanceConfig config,
                    long generation, long now) {
        if (disabled || targets.isEmpty() || !config.captureEnabled()) return clear();
        next.setEmpty();
        for (int i=0; i<targets.size(); i++) {
            View target=targets.get(i);
            for (View v=target; v!=null; v=v.getParent() instanceof View p ? p : null) {
                if (v.getScaleX()!=1 || v.getScaleY()!=1 || v.getRotation()!=0
                        || v.getRotationX()!=0 || v.getRotationY()!=0) return clear();
            }
            locate(target, bounds);
            next.union(bounds);
        }
        View content=findSource(targets);
        if (content==null) return clear();
        int x=bounds.left-content.getScrollX(), y=bounds.top-content.getScrollY();
        int padding=2*config.radius()*config.divisor();
        next.inset(-padding,-padding);
        if (!next.intersect(bounds)) return clear();
        int scale=Math.max(config.divisor(), (Math.max(next.width(),next.height())+config.maxEdge()-1)/config.maxEdge());
        boolean changed=source!=content || !area.equals(next) || scale!=divisor
                || radius!=config.radius() || !strip.hasDisplayList();
        dirty |= changed || generation!=epoch || x!=originX || y!=originY || content.isDirty();
        if (!dirty || (!changed && now-recordedAt<config.captureIntervalMs())) return false;

        int width=(next.width()+scale-1)/scale, height=(next.height()+scale-1)/scale;
        strip.setPosition(0,0,width,height);
        if (radius!=config.radius()) {
            radius=config.radius();
            // The shared strip is already downsampled. Keep its fine detail at low radii.
            float sigma = radius == 1 ? .45f : radius == 2 ? 1.1f : radius == 3 ? 1.85f : radius;
            strip.setRenderEffect(RenderEffect.createBlurEffect(sigma,sigma,Shader.TileMode.CLAMP));
        }
        RecordingCanvas c=strip.beginRecording();
        try {
            c.scale(1f/scale,1f/scale);
            c.translate(x-next.left,y-next.top);
            GlassBackdrop.recordContent(content,c);
        } finally {
            strip.endRecording();
        }
        revision++;
        AppearanceDiagnostics.Work.GPU_RECORD.record();
        source=content;
        originX=x;
        originY=y;
        divisor=scale;
        area.set(next);
        recordedAt=now;
        epoch=generation;
        dirty=false;
        return true;
    }

    long remaining(long now, int interval) {
        return dirty ? Math.max(1,recordedAt+interval-now) : 0;
    }

    long revision() { return revision; }

    boolean available() { return source!=null && strip.hasDisplayList(); }

    boolean draw(Canvas canvas, View target) {
        if (!available() || !canvas.isHardwareAccelerated() || GlassBackdrop.isCapturing()) return false;
        locate(target,bounds);
        if (!area.contains(bounds)) return false;
        int saved=canvas.save();
        try {
            canvas.translate(area.left-bounds.left,area.top-bounds.top);
            canvas.scale(divisor,divisor);
            canvas.drawRenderNode(strip);
        } finally {
            canvas.restoreToCount(saved);
        }
        return true;
    }

    void disable() {
        disabled=true;
        clear();
    }

    boolean clear() {
        boolean hadSource=source!=null;
        source=null;
        dirty=false;
        if (strip.hasDisplayList()) strip.discardDisplayList();
        return hadSource;
    }
}
