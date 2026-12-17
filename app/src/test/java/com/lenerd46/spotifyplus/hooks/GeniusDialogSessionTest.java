package com.lenerd46.spotifyplus.hooks;

import org.junit.Test;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class GeniusDialogSessionTest {
    @Test public void workerInvalidationBlocksDeliveryBeforeUiDismissal() throws InterruptedException {
        GeniusDialogSession old = new GeniusDialogSession(() -> true);
        AtomicInteger dismissed = new AtomicInteger();
        old.track(dismissed::incrementAndGet);
        Thread callback = new Thread(old::invalidate);
        callback.start();
        callback.join();
        assertFalse(old.getAsBoolean());
        assertEquals(0, dismissed.get());
        old.close();
        assertEquals(1, dismissed.get());
    }
    @Test public void trackChangeDismissesDialogsAndRejectsLateResultsEvenAfterReturning() {
        AtomicBoolean current = new AtomicBoolean(true);
        GeniusDialogSession session = new GeniusDialogSession(current::get);
        AtomicInteger dismissed = new AtomicInteger();
        session.track(dismissed::incrementAndGet);
        session.track(dismissed::incrementAndGet);
        current.set(false);
        session.close();
        assertEquals(2, dismissed.get());
        current.set(true);
        assertFalse(session.getAsBoolean());
        session.track(dismissed::incrementAndGet);
        assertEquals(3, dismissed.get());
        session.close();
        assertEquals(3, dismissed.get());
    }

    @Test public void normalDialogTransitionKeepsSessionValidAndReleasesOldDialog() {
        GeniusDialogSession session = new GeniusDialogSession(() -> true);
        AtomicInteger dismissed = new AtomicInteger();
        Runnable loading = dismissed::incrementAndGet;
        session.track(loading);
        session.forget(loading);
        assertTrue(session.getAsBoolean());
        session.track(() -> { dismissed.incrementAndGet(); session.forget(loading); });
        session.close();
        assertEquals(1, dismissed.get());
    }

    @Test public void invalidOwnerRejectsDialogWithoutAffectingNewSession() {
        GeniusDialogSession old = new GeniusDialogSession(() -> false);
        AtomicInteger dismissed = new AtomicInteger();
        old.track(dismissed::incrementAndGet);
        assertEquals(1, dismissed.get());
        assertFalse(old.getAsBoolean());
        GeniusDialogSession fresh = new GeniusDialogSession(() -> true);
        old.close();
        assertTrue(fresh.getAsBoolean());
    }

    @Test public void directEmbeddedTeardownClosesGeniusAndRestoresEmbeddedHostSynchronously() {
        AtomicBoolean attached = new AtomicBoolean(true);
        AtomicBoolean hostRestored = new AtomicBoolean(false);
        AtomicInteger fallbackRemovals = new AtomicInteger();
        AtomicInteger standaloneDismissals = new AtomicInteger();
        AtomicInteger dialogDismissals = new AtomicInteger();
        GeniusDialogSession session = new GeniusDialogSession(attached::get);
        session.track(dialogDismissals::incrementAndGet);

        GeniusDialogSession.dispatchDismiss(
                true, false, session::close,
                animated -> {
                    assertFalse(animated);
                    assertFalse(session.getAsBoolean());
                    hostRestored.set(true);
                    attached.set(false);
                },
                attached::get, fallbackRemovals::incrementAndGet, standaloneDismissals::incrementAndGet);

        assertTrue(hostRestored.get());
        assertFalse(attached.get());
        assertEquals(1, dialogDismissals.get());
        assertFalse(session.getAsBoolean());
        assertEquals(0, fallbackRemovals.get());
        assertEquals(0, standaloneDismissals.get());
    }

    @Test public void directEmbeddedTeardownFallsBackWhenHostDoesNotDetachOverlay() {
        AtomicBoolean attached = new AtomicBoolean(true);
        AtomicInteger fallbackRemovals = new AtomicInteger();
        AtomicInteger dialogDismissals = new AtomicInteger();
        GeniusDialogSession session = new GeniusDialogSession(attached::get);
        session.track(dialogDismissals::incrementAndGet);

        GeniusDialogSession.dispatchDismiss(
                true, false, session::close,
                animated -> {},
                attached::get,
                () -> { fallbackRemovals.incrementAndGet(); attached.set(false); },
                () -> fail("standalone dismiss must not run in embedded mode"));

        assertFalse(attached.get());
        assertEquals(1, dialogDismissals.get());
        assertEquals(1, fallbackRemovals.get());
    }

    @Test public void animatedEmbeddedClosePreservesAnimationAndStandaloneDismissBypassesEmbeddedHost() {
        AtomicBoolean attached = new AtomicBoolean(true);
        AtomicBoolean embeddedAnimated = new AtomicBoolean(false);
        AtomicInteger fallbackRemovals = new AtomicInteger();
        AtomicInteger standaloneDismissals = new AtomicInteger();
        GeniusDialogSession session = new GeniusDialogSession(attached::get);

        GeniusDialogSession.dispatchDismiss(
                true, true, session::close,
                animated -> embeddedAnimated.set(animated),
                attached::get, fallbackRemovals::incrementAndGet, standaloneDismissals::incrementAndGet);

        assertFalse(session.getAsBoolean());
        assertTrue(embeddedAnimated.get());
        assertEquals(0, fallbackRemovals.get());
        assertEquals(0, standaloneDismissals.get());

        GeniusDialogSession.dispatchDismiss(
                false, false, () -> {},
                animated -> fail("embedded close must not run in standalone mode"),
                () -> true, fallbackRemovals::incrementAndGet, standaloneDismissals::incrementAndGet);

        assertEquals(1, standaloneDismissals.get());
        assertEquals(0, fallbackRemovals.get());
    }

    @Test public void immediateDismissPreemptsInFlightAnimatedEmbeddedCloseAndNullCallbackFallsBack() {
        AtomicBoolean attached = new AtomicBoolean(true);
        AtomicBoolean hostClosingAnimated = new AtomicBoolean(false);
        AtomicBoolean hostRestoredImmediate = new AtomicBoolean(false);
        AtomicInteger fallbackRemovals = new AtomicInteger();
        AtomicInteger dialogDismissals = new AtomicInteger();
        GeniusDialogSession session = new GeniusDialogSession(attached::get);
        session.track(dialogDismissals::incrementAndGet);

        // Start animated embedded close (host detaches asynchronously later).
        GeniusDialogSession.dispatchDismiss(
                true, true, session::close,
                animated -> {
                    assertTrue(animated);
                    hostClosingAnimated.set(true);
                },
                attached::get, fallbackRemovals::incrementAndGet,
                () -> fail("standalone dismiss must not run in embedded mode"));

        assertTrue(hostClosingAnimated.get());
        assertTrue(attached.get());
        assertFalse(session.getAsBoolean());
        assertEquals(1, dialogDismissals.get());
        assertEquals(0, fallbackRemovals.get());

        // Immediate teardown arrives while animated close is still in flight.
        GeniusDialogSession.dispatchDismiss(
                true, false, session::close,
                animated -> {
                    assertFalse(animated);
                    hostRestoredImmediate.set(true);
                    attached.set(false);
                },
                attached::get, fallbackRemovals::incrementAndGet,
                () -> fail("standalone dismiss must not run in embedded mode"));

        assertTrue(hostRestoredImmediate.get());
        assertFalse(attached.get());
        assertEquals(0, fallbackRemovals.get());

        // Null embeddedClose callback falls back to direct embedded removal for both animated and immediate close.
        AtomicBoolean secondAttached = new AtomicBoolean(true);
        GeniusDialogSession.dispatchDismiss(
                true, true, () -> {},
                null,
                secondAttached::get,
                () -> { fallbackRemovals.incrementAndGet(); secondAttached.set(false); },
                () -> fail("standalone dismiss must not run in embedded mode"));

        assertFalse(secondAttached.get());
        assertEquals(1, fallbackRemovals.get());
    }
}
