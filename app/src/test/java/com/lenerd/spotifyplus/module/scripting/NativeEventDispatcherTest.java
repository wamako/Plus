package com.lenerd.spotifyplus.module.scripting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class NativeEventDispatcherTest {
    @Test
    public void buffersEventsUntilJniLibraryIsReady() {
        List<String> delivered = new ArrayList<>();
        boolean[] nativeReady = { false };
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> {
                if (!nativeReady[0]) throw new UnsatisfiedLinkError("JNI bridge not loaded");
                delivered.add(name + ":" + payload);
            }
        );

        dispatcher.send("event.updateToken", "first");
        dispatcher.send("spotify.event", "second");
        assertTrue(delivered.isEmpty());

        // Once ready, queued events must arrive in order and no early JNI call may escape.
        nativeReady[0] = true;
        dispatcher.markNativeReady();
        assertEquals(List.of("event.updateToken:first", "spotify.event:second"), delivered);
    }

    @Test
    public void doesNotReplayExpiredVisibilityQueries() {
        List<String> delivered = new ArrayList<>();
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> delivered.add(name + ":" + payload)
        );

        dispatcher.send("menu.visibility", "expired");
        dispatcher.markNativeReady();

        assertTrue(delivered.isEmpty());
    }

    @Test
    public void deliversBufferedEventsInFifoOrderBeforeConcurrentPostReadyEvents() throws Exception {
        List<String> nonVisibilityDelivered = Collections.synchronizedList(new ArrayList<>());
        List<String> visibilityDelivered = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstDispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDispatch = new CountDownLatch(1);
        AtomicBoolean blockedFirst = new AtomicBoolean(false);
        AtomicInteger executorCalls = new AtomicInteger(0);
        Executor blockingFirstExecutor = command -> {
            executorCalls.incrementAndGet();
            if (blockedFirst.compareAndSet(false, true)) {
                firstDispatchStarted.countDown();
                try {
                    assertTrue(releaseFirstDispatch.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            command.run();
        };

        AtomicReference<Thread> visibilityThread = new AtomicReference<>();
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            blockingFirstExecutor,
            (name, payload) -> {
                if ("menu.visibility".equals(name)) {
                    visibilityThread.set(Thread.currentThread());
                    visibilityDelivered.add(name + ":" + payload);
                } else {
                    nonVisibilityDelivered.add(name + ":" + payload);
                }
            }
        );

        dispatcher.send("event.updateToken", "first");
        dispatcher.send("spotify.event", "second");

        AtomicReference<Throwable> drainFailure = new AtomicReference<>();
        Thread drainThread = new Thread(() -> {
            try {
                dispatcher.markNativeReady();
            } catch (Throwable error) {
                drainFailure.set(error);
            }
        });
        drainThread.start();

        assertTrue("Expected drain to start dispatching first buffered event", firstDispatchStarted.await(5, TimeUnit.SECONDS));

        // Concurrent non-visibility send during drain must queue behind "second" without blocking.
        dispatcher.send("spotify.event", "third");
        assertEquals(1, executorCalls.get());
        // Live menu.visibility during drain must run synchronously immediately without using mainExecutor.
        dispatcher.send("menu.visibility", "live");
        assertSame(Thread.currentThread(), visibilityThread.get());
        assertEquals(List.of("menu.visibility:live"), visibilityDelivered);
        assertEquals(1, executorCalls.get());

        releaseFirstDispatch.countDown();
        drainThread.join(5000);
        assertNull(drainFailure.get());
        assertEquals(
            List.of("event.updateToken:first", "spotify.event:second", "spotify.event:third"),
            nonVisibilityDelivered
        );

        // Live menu.visibility after readiness also executes immediately without executor queuing.
        int callsBefore = executorCalls.get();
        dispatcher.send("menu.visibility", "post-ready");
        assertEquals(callsBefore, executorCalls.get());
        assertEquals(List.of("menu.visibility:live", "menu.visibility:post-ready"), visibilityDelivered);
    }

    @Test
    public void boundsPendingQueueDuringBuffering() {
        List<String> delivered = new ArrayList<>();
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> delivered.add(payload)
        );

        for (int i = 0; i < 150; i++) {
            dispatcher.send("spotify.event", String.valueOf(i));
        }
        dispatcher.markNativeReady();

        assertEquals(128, delivered.size());
        assertEquals("0", delivered.get(0));
        assertEquals("127", delivered.get(127));
    }

    @Test
    public void boundsPendingQueueWhileDrainingAndAcceptsPostReadySends() throws Exception {
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstDispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDispatch = new CountDownLatch(1);
        AtomicBoolean blockedFirst = new AtomicBoolean(false);
        Executor blockingFirstExecutor = command -> {
            if (blockedFirst.compareAndSet(false, true)) {
                firstDispatchStarted.countDown();
                try {
                    assertTrue(releaseFirstDispatch.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            command.run();
        };

        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            blockingFirstExecutor,
            (name, payload) -> delivered.add(payload)
        );
        dispatcher.send("event.updateToken", "first");
        dispatcher.send("spotify.event", "second");

        AtomicReference<Throwable> drainFailure = new AtomicReference<>();
        Thread drainThread = new Thread(() -> {
            try {
                dispatcher.markNativeReady();
            } catch (Throwable error) {
                drainFailure.set(error);
            }
        });
        drainThread.start();

        assertTrue(firstDispatchStarted.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 140; i++) {
            dispatcher.send("spotify.event", "d" + i);
        }

        releaseFirstDispatch.countDown();
        drainThread.join(5000);
        assertNull(drainFailure.get());

        // "first" was already polled, so "second" + 127 queued drain events = 128 in queue -> 129 delivered total.
        assertEquals(129, delivered.size());
        assertEquals("first", delivered.get(0));
        assertEquals("second", delivered.get(1));
        assertEquals("d0", delivered.get(2));
        assertEquals("d126", delivered.get(128));
        assertFalse(delivered.contains("d127"));

        dispatcher.send("spotify.event", "after-ready");
        assertEquals("after-ready", delivered.get(129));
    }

    @Test
    public void transitionsToReadyAndDiscardsRemainingBufferedEventsWhenDispatchThrows() {
        List<String> delivered = new ArrayList<>();
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> {
                if ("second".equals(payload)) throw new IllegalStateException("boom");
                delivered.add(payload);
            }
        );

        dispatcher.send("spotify.event", "first");
        dispatcher.send("spotify.event", "second");
        dispatcher.send("spotify.event", "third");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, dispatcher::markNativeReady);
        assertEquals("boom", thrown.getMessage());

        // Remaining buffered events ("third") were abandoned; second markNativeReady is a no-op,
        // and subsequent sends dispatch directly in STATE_READY.
        dispatcher.markNativeReady();
        dispatcher.send("spotify.event", "after-error");
        assertEquals(List.of("first", "after-error"), delivered);
    }

    @Test
    public void concurrentMarkNativeReadyCallsAreIdempotent() throws Exception {
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstDispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDispatch = new CountDownLatch(1);
        AtomicBoolean blockedFirst = new AtomicBoolean(false);
        Executor blockingFirstExecutor = command -> {
            if (blockedFirst.compareAndSet(false, true)) {
                firstDispatchStarted.countDown();
                try {
                    assertTrue(releaseFirstDispatch.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            command.run();
        };

        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            blockingFirstExecutor,
            (name, payload) -> delivered.add(payload)
        );
        dispatcher.send("event.updateToken", "first");
        dispatcher.send("spotify.event", "second");

        Thread firstCaller = new Thread(dispatcher::markNativeReady);
        firstCaller.start();
        assertTrue(firstDispatchStarted.await(5, TimeUnit.SECONDS));

        // Second caller during drain returns immediately without duplicating delivery.
        dispatcher.markNativeReady();

        releaseFirstDispatch.countDown();
        firstCaller.join(5000);
        assertEquals(List.of("first", "second"), delivered);
    }
}
