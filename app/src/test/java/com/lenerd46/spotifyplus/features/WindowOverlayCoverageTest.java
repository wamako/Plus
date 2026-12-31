package com.lenerd46.spotifyplus.features;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class WindowOverlayCoverageTest {
    private static boolean inside(Object target, Object overlay, Map<Object, Object> parents) {
        Object cur = target;
        while (cur != null) {
            if (cur == overlay) return true;
            cur = parents.get(cur);
        }
        return false;
    }

    @Test public void singleOverlayPushAndPopTransitionsCleanly() {
        var tracker = new WindowOverlayCoverage.Tracker<Object, Object>();
        Object window = new Object();
        Object overlay = new Object();
        Object bar = new Object();

        assertFalse(tracker.isWindowCovered(window));
        assertFalse(tracker.isTargetCovered(window, bar, (t, o) -> false));

        assertTrue(tracker.push(window, overlay));
        assertTrue(tracker.isWindowCovered(window));
        assertSame(overlay, tracker.topOverlay(window));
        assertEquals(1, tracker.activeCount(window));
        assertTrue(tracker.isTargetCovered(window, bar, (t, o) -> false));

        // Duplicate push is idempotent and does not report an uncovered->covered transition.
        assertFalse(tracker.push(window, overlay));
        assertEquals(1, tracker.activeCount(window));

        assertTrue(tracker.pop(window, overlay));
        assertFalse(tracker.isWindowCovered(window));
        assertNull(tracker.topOverlay(window));
        assertFalse(tracker.isTargetCovered(window, bar, (t, o) -> false));

        // Popping an absent overlay is a no-op.
        assertFalse(tracker.pop(window, overlay));
    }

    @Test public void nestedOverlaysTrackTopAndSupportOutOfOrderPop() {
        var tracker = new WindowOverlayCoverage.Tracker<Object, Object>();
        Object window = new Object();
        Object settings = new Object();
        Object lyrics = new Object();
        Object baseBar = new Object();
        Object settingsChip = new Object();
        Object lyricsControl = new Object();
        Map<Object, Object> parents = Map.of(
                settingsChip, settings,
                lyricsControl, lyrics
        );

        assertTrue(tracker.push(window, settings));
        assertFalse(tracker.push(window, lyrics));
        assertEquals(2, tracker.activeCount(window));
        assertSame(lyrics, tracker.topOverlay(window));

        // Only targets inside the topmost overlay remain uncovered.
        assertTrue(tracker.isTargetCovered(window, baseBar, (t, o) -> inside(t, o, parents)));
        assertTrue(tracker.isTargetCovered(window, settingsChip, (t, o) -> inside(t, o, parents)));
        assertFalse(tracker.isTargetCovered(window, lyricsControl, (t, o) -> inside(t, o, parents)));

        // Popping the lower overlay while the top stays active keeps the window covered.
        assertFalse(tracker.pop(window, settings));
        assertTrue(tracker.isWindowCovered(window));
        assertSame(lyrics, tracker.topOverlay(window));
        assertFalse(tracker.isTargetCovered(window, lyricsControl, (t, o) -> inside(t, o, parents)));

        // Re-pushing settings promotes it to top.
        assertFalse(tracker.push(window, settings));
        assertSame(settings, tracker.topOverlay(window));
        assertFalse(tracker.isTargetCovered(window, settingsChip, (t, o) -> inside(t, o, parents)));
        assertTrue(tracker.isTargetCovered(window, lyricsControl, (t, o) -> inside(t, o, parents)));

        assertFalse(tracker.pop(window, settings));
        assertSame(lyrics, tracker.topOverlay(window));
        assertTrue(tracker.pop(window, lyrics));
        assertFalse(tracker.isWindowCovered(window));
        assertFalse(tracker.isTargetCovered(window, baseBar, (t, o) -> inside(t, o, parents)));
    }

    @Test public void separateWindowsAreIsolatedAndUnregisteredPartialOverlaysStayLive() {
        var tracker = new WindowOverlayCoverage.Tracker<Object, Object>();
        Object mainWindow = new Object();
        Object secondaryWindow = new Object();
        Object fullOverlay = new Object();
        Object mainBar = new Object();
        Object secondaryBar = new Object();

        assertTrue(tracker.push(mainWindow, fullOverlay));
        assertTrue(tracker.isTargetCovered(mainWindow, mainBar, (t, o) -> false));
        assertFalse(tracker.isWindowCovered(secondaryWindow));
        assertFalse(tracker.isTargetCovered(secondaryWindow, secondaryBar, (t, o) -> false));

        // Null target or null window never reports covered.
        assertFalse(tracker.isTargetCovered(mainWindow, null, (t, o) -> false));
        assertFalse(tracker.isTargetCovered(null, mainBar, (t, o) -> false));
    }

    @Test public void detachedOverlayStillDeliversExactlyOneRecovery() {
        var stack = new java.util.ArrayList<java.lang.ref.WeakReference<String>>();
        String menu = "menu", detail = "detail";
        stack.add(new java.lang.ref.WeakReference<>(menu));
        stack.add(new java.lang.ref.WeakReference<>(detail));
        assertSame(detail, WindowOverlayCoverage.settledTop(stack, v -> true));
        assertSame(menu, WindowOverlayCoverage.settledTop(stack, v -> v == menu));
        assertTrue(WindowOverlayCoverage.removeEntry(stack, detail));
        assertFalse(WindowOverlayCoverage.removeEntry(stack, detail));
        assertNull(WindowOverlayCoverage.settledTop(stack, v -> false));
        assertTrue(WindowOverlayCoverage.removeEntry(stack, menu));
        assertTrue(stack.isEmpty());
    }

    @Test public void nestedOutOfOrderRemovalTriggersExactlyOneGenuineUncover() {
        var stack = new java.util.ArrayList<java.lang.ref.WeakReference<String>>();
        String lower = "lower", upper = "upper";
        stack.add(new java.lang.ref.WeakReference<>(lower));
        stack.add(new java.lang.ref.WeakReference<>(upper));

        // Removing the covered lower overlay while upper remains settled does not change settledTop.
        String before = WindowOverlayCoverage.settledTop(stack, v -> true);
        assertTrue(WindowOverlayCoverage.removeEntry(stack, lower));
        String afterLower = WindowOverlayCoverage.settledTop(stack, v -> true);
        assertSame(upper, before);
        assertSame(before, afterLower);

        // Removing the settled upper overlay triggers genuine uncover (settledTop transitions to null) once.
        assertTrue(WindowOverlayCoverage.removeEntry(stack, upper));
        assertNull(WindowOverlayCoverage.settledTop(stack, v -> true));
        assertFalse(WindowOverlayCoverage.removeEntry(stack, upper));
    }

    @Test public void lastOverlayExitOrDetachTriggersSingleRecoveryEvenWhenAlreadyUnsettled() {
        var stack = new java.util.ArrayList<java.lang.ref.WeakReference<String>>();
        String overlay = "exitingOverlay";
        stack.add(new java.lang.ref.WeakReference<>(overlay));

        assertTrue(WindowOverlayCoverage.unregisterEntry(stack, overlay, v -> false));
        assertTrue(stack.isEmpty());
        assertFalse(WindowOverlayCoverage.unregisterEntry(stack, overlay, v -> false));
    }

    @Test public void lowerOverlayRemovalBeneathSettledUpperOverlaySkipsUncoverUntilUpperRemoves() {
        var stack = new java.util.ArrayList<java.lang.ref.WeakReference<String>>();
        String lower = "lower", upper = "upper";
        stack.add(new java.lang.ref.WeakReference<>(lower));
        stack.add(new java.lang.ref.WeakReference<>(upper));

        // Lower removed while upper is still settled -> suppress redundant uncover.
        assertFalse(WindowOverlayCoverage.unregisterEntry(stack, lower, v -> v == upper));
        // Duplicate lower removal is a no-op.
        assertFalse(WindowOverlayCoverage.unregisterEntry(stack, lower, v -> v == upper));
        // Upper removed after exit/detach cleared settled -> genuine uncover fires once.
        assertTrue(WindowOverlayCoverage.unregisterEntry(stack, upper, v -> false));
        assertTrue(stack.isEmpty());
        assertFalse(WindowOverlayCoverage.unregisterEntry(stack, upper, v -> false));
    }

    @Test public void unsettledUpperOverlayDoesNotBlockLowerRemovalRecovery() {
        var stack = new java.util.ArrayList<java.lang.ref.WeakReference<String>>();
        String lower = "lower", transientUpper = "transientUpper";
        stack.add(new java.lang.ref.WeakReference<>(lower));
        stack.add(new java.lang.ref.WeakReference<>(transientUpper));

        assertTrue(WindowOverlayCoverage.unregisterEntry(stack, lower, v -> false));
    }
}
