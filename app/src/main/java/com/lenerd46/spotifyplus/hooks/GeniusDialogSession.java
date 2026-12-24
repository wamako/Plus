package com.lenerd46.spotifyplus.hooks;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Dialog ownership is UI-thread confined; workers may only read validity. */
final class GeniusDialogSession implements BooleanSupplier {
    private final BooleanSupplier current;
    private final List<Runnable> dialogs = new ArrayList<>();
    private final GeniusMeaningClient.CancelHandle cancelHandle = new GeniusMeaningClient.CancelHandle();
    private volatile boolean closed;
    DebugTeardown debugTeardown;

    record DebugTeardown(String title, Runnable close) {}

    GeniusDialogSession(BooleanSupplier current) { this.current = current; }

    GeniusMeaningClient.CancelHandle cancelHandle() { return cancelHandle; }

    @Override public boolean getAsBoolean() { return !closed && !cancelHandle.isCancelled() && current.getAsBoolean(); }

    void track(Runnable dismiss) {
        if (getAsBoolean()) dialogs.add(dismiss);
        else dismiss.run();
    }

    void forget(Runnable dismiss) { dialogs.remove(dismiss); }

    // A player callback may see B while the UI is still displaying A.
    // Invalidate immediately, cancelling any in-flight Genius HTTP call and leaving Android dialog dismissal to the UI thread.
    void invalidate() {
        closed = true;
        cancelHandle.cancel();
    }

    void close() {
        closed = true;
        cancelHandle.cancel();
        List<Runnable> pending = new ArrayList<>(dialogs);
        dialogs.clear();
        for (Runnable dismiss : pending) dismiss.run();
    }

    static void dispatchDismiss(boolean embeddedMode, boolean animated, Runnable closeGenius,
                                java.util.function.Consumer<Boolean> embeddedClose,
                                BooleanSupplier stillAttached,
                                Runnable removeEmbedded, Runnable dismissStandalone) {
        closeGenius.run();
        if (embeddedMode) {
            if (embeddedClose != null) embeddedClose.accept(animated);
            if ((embeddedClose == null || !animated) && stillAttached.getAsBoolean()) removeEmbedded.run();
            return;
        }
        dismissStandalone.run();
    }
}
