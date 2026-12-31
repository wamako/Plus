package com.lenerd46.spotifyplus.features;

import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Isolates covered sibling decorView children from TalkBack traversal and keyboard/D-pad focus
 * while an in-window modal shell is mounted, restoring original flags and focus safely across
 * nested overlays without exposing content beneath an outer modal.
 */
final class ModalFocusGuard {
    private ModalFocusGuard() {}

    static final class LayerStack<V, S> {
        private static final class Layer<V> {
            final V modal;
            V previousFocus;
            final List<V> siblings;

            Layer(V modal, V previousFocus, List<V> siblings) {
                this.modal = modal;
                this.previousFocus = previousFocus;
                this.siblings = siblings;
            }
        }

        private final List<Layer<V>> layers = new ArrayList<>();
        private final Map<V, S> originals = new IdentityHashMap<>();

        boolean isEmpty() {
            return layers.isEmpty();
        }

        void push(V modal, List<V> siblings, V previousFocus,
                  Function<V, S> captureState, Consumer<V> suppress) {
            if (modal == null) return;
            for (Layer<V> existing : layers) {
                if (existing.modal == modal) return;
            }
            List<V> tracked = new ArrayList<>(siblings.size());
            for (V sibling : siblings) {
                if (sibling == null || sibling == modal) continue;
                if (!originals.containsKey(sibling)) {
                    originals.put(sibling, captureState.apply(sibling));
                }
                suppress.accept(sibling);
                tracked.add(sibling);
            }
            layers.add(new Layer<>(modal, previousFocus, tracked));
        }

        void pop(V modal, BiConsumer<V, S> restoreState, Consumer<V> restoreFocus) {
            if (modal == null) return;
            int index = -1;
            for (int i = layers.size() - 1; i >= 0; i--) {
                if (layers.get(i).modal == modal) {
                    index = i;
                    break;
                }
            }
            if (index < 0) return;
            Layer<V> removed = layers.remove(index);
            boolean removedTop = index == layers.size();
            // If a parent disappears first, its successor inherits the return target.
            if (!removedTop) layers.get(index).previousFocus = removed.previousFocus;
            Map<V, Boolean> stillCovered = new IdentityHashMap<>();
            for (Layer<V> active : layers) {
                for (V sibling : active.siblings) {
                    stillCovered.put(sibling, Boolean.TRUE);
                }
            }
            for (V sibling : removed.siblings) {
                if (!stillCovered.containsKey(sibling)) {
                    S saved = originals.remove(sibling);
                    if (saved != null) restoreState.accept(sibling, saved);
                }
            }
            if (!removedTop) return;
            if (removed.previousFocus != null && !stillCovered.containsKey(removed.previousFocus)) {
                restoreFocus.accept(removed.previousFocus);
            } else if (!layers.isEmpty()) {
                restoreFocus.accept(layers.get(layers.size() - 1).modal);
            }
        }
    }

    private record SavedViewFocusState(
            int importantForAccessibility,
            int focusable,
            boolean focusableInTouchMode,
            int descendantFocusability
    ) {}

    private static final WeakHashMap<ViewGroup, LayerStack<View, SavedViewFocusState>> stacks = new WeakHashMap<>();
    private static final WeakHashMap<View, ViewGroup> owners = new WeakHashMap<>();

    static void push(ViewGroup decor, View modal, View initialFocus) {
        if (decor == null || modal == null) return;
        List<View> siblings = new ArrayList<>(decor.getChildCount());
        for (int i = 0; i < decor.getChildCount(); i++) {
            View child = decor.getChildAt(i);
            if (child != modal) siblings.add(child);
        }
        View previousFocus = decor.findFocus();
        if (previousFocus == modal || isDescendantOf(previousFocus, modal)) previousFocus = null;
        LayerStack<View, SavedViewFocusState> stack;
        synchronized (stacks) {
            stack = stacks.computeIfAbsent(decor, key -> new LayerStack<>());
            owners.put(modal, decor);
        }
        stack.push(modal, siblings, previousFocus, ModalFocusGuard::captureState, ModalFocusGuard::suppressView);
        View focusTarget = initialFocus != null ? initialFocus : modal;
        focusTarget.post(() -> {
            if (focusTarget.isAttachedToWindow()) {
                focusTarget.requestFocus();
            }
        });
    }

    static void pop(View modal) {
        if (modal == null) return;
        ViewGroup decor;
        LayerStack<View, SavedViewFocusState> stack;
        synchronized (stacks) {
            decor = owners.remove(modal);
            stack = decor != null ? stacks.get(decor) : null;
        }
        if (stack == null) return;
        stack.pop(modal, ModalFocusGuard::restoreState, target -> {
            if (target.isAttachedToWindow()) {
                target.requestFocus();
            }
        });
        synchronized (stacks) {
            if (stack.isEmpty()) stacks.remove(decor);
        }
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        for (var parent = view.getParent(); parent instanceof View v; parent = v.getParent()) {
            if (v == ancestor) return true;
        }
        return false;
    }

    private static SavedViewFocusState captureState(View view) {
        int focusable = Build.VERSION.SDK_INT >= 26
                ? view.getFocusable()
                : (view.isFocusable() ? View.FOCUSABLE : View.NOT_FOCUSABLE);
        int descendants = view instanceof ViewGroup vg ? vg.getDescendantFocusability() : 0;
        return new SavedViewFocusState(
                view.getImportantForAccessibility(),
                focusable,
                view.isFocusableInTouchMode(),
                descendants
        );
    }

    private static void suppressView(View view) {
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 26) {
            view.setFocusable(View.NOT_FOCUSABLE);
        } else {
            view.setFocusable(false);
        }
        view.setFocusableInTouchMode(false);
        if (view instanceof ViewGroup vg) {
            vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
    }

    private static void restoreState(View view, SavedViewFocusState state) {
        view.setImportantForAccessibility(state.importantForAccessibility());
        if (Build.VERSION.SDK_INT >= 26) {
            view.setFocusable(state.focusable());
        } else {
            view.setFocusable(state.focusable() == View.FOCUSABLE);
        }
        view.setFocusableInTouchMode(state.focusableInTouchMode());
        if (view instanceof ViewGroup vg) {
            vg.setDescendantFocusability(state.descendantFocusability());
        }
    }
}
