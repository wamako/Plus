package com.lenerd46.spotifyplus.features;

import android.view.View;
import android.view.ViewParent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.Predicate;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.BiPredicate;

/**
 * Tracks active full-screen opaque overlays per window root so covered glass surfaces suspend
 * capture without stalling visible surfaces inside the topmost overlay or separate windows.
 */
final class WindowOverlayCoverage {
    private static final float SETTLED_ALPHA = 0.99f;

    /** Pure JVM-testable per-window overlay stack. */
    static final class Tracker<W, T> {
        private final IdentityHashMap<W, List<T>> stacks = new IdentityHashMap<>();

        boolean push(W window, T overlay) {
            if (window == null || overlay == null) return false;
            List<T> stack = stacks.get(window);
            boolean wasEmpty = stack == null || stack.isEmpty();
            if (stack == null) {
                stack = new ArrayList<>(2);
                stacks.put(window, stack);
            } else {
                stack.remove(overlay);
            }
            stack.add(overlay);
            return wasEmpty;
        }

        boolean pop(W window, T overlay) {
            if (window == null || overlay == null) return false;
            List<T> stack = stacks.get(window);
            if (stack == null || stack.isEmpty()) return false;
            boolean removed = stack.remove(overlay);
            if (removed && stack.isEmpty()) {
                stacks.remove(window);
                return true;
            }
            return false;
        }

        boolean isWindowCovered(W window) {
            if (window == null) return false;
            List<T> stack = stacks.get(window);
            return stack != null && !stack.isEmpty();
        }

        T topOverlay(W window) {
            if (window == null) return null;
            List<T> stack = stacks.get(window);
            return stack == null || stack.isEmpty() ? null : stack.get(stack.size() - 1);
        }

        boolean isTargetCovered(W window, T target, BiPredicate<T, T> isInsideOverlay) {
            if (target == null) return false;
            T top = topOverlay(window);
            if (top == null) return false;
            return !isInsideOverlay.test(target, top);
        }

        int activeCount(W window) {
            if (window == null) return 0;
            List<T> stack = stacks.get(window);
            return stack == null ? 0 : stack.size();
        }
    }

    private static final WeakHashMap<View, List<WeakReference<View>>> activeOverlays = new WeakHashMap<>();

    private WindowOverlayCoverage() {}

    static boolean register(View root, View overlay) {
        if (root == null || overlay == null) return false;
        synchronized (activeOverlays) {
            List<WeakReference<View>> stack = activeOverlays.get(root);
            if (stack == null) {
                stack = new ArrayList<>(2);
                activeOverlays.put(root, stack);
            }
            removeEntry(stack, overlay);
            boolean wasEmpty = stack.isEmpty();
            stack.add(new WeakReference<>(overlay));
            return wasEmpty;
        }
    }

    static boolean unregister(View root, View overlay) {
        if (root == null || overlay == null) return false;
        synchronized (activeOverlays) {
            List<WeakReference<View>> stack = activeOverlays.get(root);
            if (stack == null) return false;
            boolean uncovered = unregisterEntry(stack, overlay, WindowOverlayCoverage::isSettled);
            if (stack.isEmpty()) activeOverlays.remove(root);
            return uncovered;
        }
    }

    /**
     * Removes {@code target} (and any cleared weak refs) from {@code stack} and returns {@code true}
     * iff {@code target} was present and no settled overlay remains above it. This preserves single
     * recovery when the last overlay exits or detaches after its settled predicate has already turned
     * {@code false}, while suppressing redundant recovery when a lower overlay is removed beneath an
     * upper settled overlay.
     */
    static <T> boolean unregisterEntry(List<WeakReference<T>> stack, T target, Predicate<T> settled) {
        if (stack == null || target == null) return false;
        boolean removed = false;
        boolean hasSettledAbove = false;
        for (int i = stack.size() - 1; i >= 0; --i) {
            T item = stack.get(i).get();
            if (item == null) {
                stack.remove(i);
            } else if (item == target) {
                stack.remove(i);
                removed = true;
            } else if (!removed && settled.test(item)) {
                hasSettledAbove = true;
            }
        }
        return removed && !hasSettledAbove;
    }

    // Android can clear attachment before delivering the detach callback.
    // Consume the registration by identity even when it is no longer visible.
    static <T> boolean removeEntry(List<WeakReference<T>> stack, T target) {
        boolean removed = false;
        for (int i = stack.size() - 1; i >= 0; --i) {
            T item = stack.get(i).get();
            if (item == null || item == target) {
                stack.remove(i);
                removed |= item == target;
            }
        }
        return removed;
    }

    static <T> T settledTop(List<WeakReference<T>> stack, Predicate<T> settled) {
        for (int i = stack.size() - 1; i >= 0; --i) {
            T item = stack.get(i).get();
            if (item != null && settled.test(item)) return item;
        }
        return null;
    }

    static boolean hasSettledOpaqueOverlay(View root) {
        return topSettledOverlay(root) != null;
    }

    static boolean isTargetCovered(View root, View target) {
        if (root == null || target == null) return false;
        View top = topSettledOverlay(root);
        if (top == null) return false;
        return !isAncestorOrSelf(target, top);
    }

    static boolean isAncestorOrSelf(View candidate, View ancestor) {
        if (candidate == null || ancestor == null) return false;
        if (candidate == ancestor) return true;
        for (ViewParent parent = candidate.getParent(); parent instanceof View view; parent = view.getParent()) {
            if (view == ancestor) return true;
        }
        return false;
    }

    private static View topSettledOverlay(View root) {
        if (root == null) return null;
        synchronized (activeOverlays) {
            List<WeakReference<View>> stack = activeOverlays.get(root);
            if (stack == null || stack.isEmpty()) return null;
            return settledTop(stack, WindowOverlayCoverage::isSettled);
        }
    }

    private static boolean isSettled(View overlay) {
        return overlay.isAttachedToWindow()
                && overlay.isShown()
                && overlay.getAlpha() >= SETTLED_ALPHA
                && overlay.getTranslationX() == 0f
                && overlay.getTranslationY() == 0f;
    }
}
