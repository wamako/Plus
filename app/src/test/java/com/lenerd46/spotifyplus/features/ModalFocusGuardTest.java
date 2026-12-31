package com.lenerd46.spotifyplus.features;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class ModalFocusGuardTest {
    private static final class FakeNode {
        final String name;
        String state;
        boolean suppressed;

        FakeNode(String name, String state) {
            this.name = name;
            this.state = state;
        }
    }

    @Test
    public void singleModalSuppressesSiblingsAndRestoresStateAndFocus() {
        FakeNode base = new FakeNode("base", "IMPORTANT|FOCUSABLE|AFTER");
        FakeNode modal = new FakeNode("modal", "MODAL");
        AtomicReference<FakeNode> focused = new AtomicReference<>(base);

        var stack = new ModalFocusGuard.LayerStack<FakeNode, String>();
        stack.push(modal, List.of(base), base, n -> n.state, n -> {
            n.suppressed = true;
            n.state = "HIDDEN|BLOCKED";
        });

        assertTrue(base.suppressed);
        assertEquals("HIDDEN|BLOCKED", base.state);

        stack.pop(modal, (n, saved) -> {
            n.suppressed = false;
            n.state = saved;
        }, focused::set);

        assertFalse(base.suppressed);
        assertEquals("IMPORTANT|FOCUSABLE|AFTER", base.state);
        assertSame(base, focused.get());
        assertTrue(stack.isEmpty());
    }

    @Test
    public void nestedModalsPreserveBaseOriginalsAndRestoreLayerByLayer() {
        FakeNode base = new FakeNode("base", "ORIGINAL_BASE");
        FakeNode m1 = new FakeNode("m1", "ORIGINAL_M1");
        FakeNode m2 = new FakeNode("m2", "ORIGINAL_M2");
        AtomicReference<FakeNode> focused = new AtomicReference<>(base);

        var stack = new ModalFocusGuard.LayerStack<FakeNode, String>();
        stack.push(m1, List.of(base), base, n -> n.state, n -> {
            n.suppressed = true;
            n.state = "SUPPRESSED";
        });
        focused.set(m1);

        // Second modal covers both base and m1; base's original must NOT be overwritten with SUPPRESSED.
        stack.push(m2, List.of(base, m1), m1, n -> n.state, n -> {
            n.suppressed = true;
            n.state = "SUPPRESSED";
        });
        focused.set(m2);
        assertTrue(base.suppressed);
        assertTrue(m1.suppressed);

        // Closing m2 restores m1 and focus to m1 while keeping base suppressed.
        stack.pop(m2, (n, saved) -> {
            n.suppressed = false;
            n.state = saved;
        }, focused::set);
        assertTrue("Base must stay suppressed while m1 is still open", base.suppressed);
        assertEquals("SUPPRESSED", base.state);
        assertFalse(m1.suppressed);
        assertEquals("ORIGINAL_M1", m1.state);
        assertSame(m1, focused.get());

        // Double-pop is an idempotent no-op.
        stack.pop(m2, (n, saved) -> {
            n.suppressed = false;
            n.state = saved;
        }, focused::set);
        assertTrue(base.suppressed);

        // Closing m1 finally restores base to its true original state and focus.
        stack.pop(m1, (n, saved) -> {
            n.suppressed = false;
            n.state = saved;
        }, focused::set);
        assertFalse(base.suppressed);
        assertEquals("ORIGINAL_BASE", base.state);
        assertSame(base, focused.get());
        assertTrue(stack.isEmpty());
    }

    @Test public void outOfOrderDismissReturnsToOriginalControl() {
        var stack = new ModalFocusGuard.LayerStack<String, String>();
        var focus = new AtomicReference<>("upper");
        stack.push("lower", java.util.List.of("root"), "button", v -> v, v -> {});
        stack.push("upper", java.util.List.of("root","lower"), "lowerButton", v -> v, v -> {});
        stack.pop("lower", (v,s) -> {}, focus::set);
        assertEquals("upper", focus.get());
        stack.pop("upper", (v,s) -> {}, focus::set);
        assertEquals("button", focus.get());
    }
}
