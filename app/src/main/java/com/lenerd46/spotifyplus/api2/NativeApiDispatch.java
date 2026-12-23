package com.lenerd46.spotifyplus.api2;

import com.google.gson.JsonObject;
import org.json.JSONObject;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Production API-2 operation router that registers queued {@code credits.batch} scans
 * prior to queueing and routes {@code credits.cancel} onto an independent, bounded
 * executor so cancellation retains state across the full queue lifetime and interrupts
 * active HTTP requests immediately.
 *
 * <p>Lyrics cancellation also uses the independent cancellation executor so
 * it can interrupt a lookup occupying the default worker.</p>
 */
public final class NativeApiDispatch {
    public static final int CREDITS_QUEUE_CAPACITY = 16;
    public static final int CANCEL_QUEUE_CAPACITY = 32;

    private final Executor defaultExecutor;
    private final ExecutorService creditsExecutor;
    private final ExecutorService cancelExecutor;
    private final boolean ownsSpecializedExecutors;

    public NativeApiDispatch(Executor defaultExecutor) {
        this(
                defaultExecutor,
                newBoundedSingleWorker("SpotifyPlus-Credits", CREDITS_QUEUE_CAPACITY),
                newBoundedSingleWorker("SpotifyPlus-CreditsCancel", CANCEL_QUEUE_CAPACITY),
                true
        );
    }

    NativeApiDispatch(
            Executor defaultExecutor,
            ExecutorService creditsExecutor,
            ExecutorService cancelExecutor,
            boolean ownsSpecializedExecutors
    ) {
        this.defaultExecutor = Objects.requireNonNull(defaultExecutor, "defaultExecutor");
        this.creditsExecutor = Objects.requireNonNull(creditsExecutor, "creditsExecutor");
        this.cancelExecutor = Objects.requireNonNull(cancelExecutor, "cancelExecutor");
        this.ownsSpecializedExecutors = ownsSpecializedExecutors;
    }

    public Executor executorFor(String operation) {
        if ("credits.cancel".equals(operation) || "lyrics.cancelTiming".equals(operation)) {
            return cancelExecutor;
        }
        if (operation != null && operation.startsWith("credits.")) {
            return creditsExecutor;
        }
        return defaultExecutor;
    }

    public void execute(String operation, Runnable task) {
        execute(operation, (String) null, task);
    }

    public void execute(String operation, JSONObject args, Runnable task) {
        execute(operation, args == null ? null : args.toString(), task);
    }

    public void execute(String operation, JsonObject args, Runnable task) {
        Objects.requireNonNull(task, "task");
        if ("credits.batch".equals(operation) && args != null) {
            NativeCreditsBridge.QueuedScanTicket ticket = NativeCreditsBridge.registerQueuedBatch(args);
            submitQueuedBatch(ticket, task);
            return;
        }
        executorFor(operation).execute(task);
    }

    public void execute(String operation, String rawArgsJson, Runnable task) {
        Objects.requireNonNull(task, "task");
        if ("credits.batch".equals(operation) && rawArgsJson != null) {
            NativeCreditsBridge.QueuedScanTicket ticket = NativeCreditsBridge.registerQueuedBatch(rawArgsJson);
            submitQueuedBatch(ticket, task);
            return;
        }
        executorFor(operation).execute(task);
    }

    private void submitQueuedBatch(NativeCreditsBridge.QueuedScanTicket ticket, Runnable task) {
        QueuedBatchRunnable wrapped = new QueuedBatchRunnable(ticket, task);
        try {
            creditsExecutor.execute(wrapped);
        } catch (RejectedExecutionException rejected) {
            ticket.dispose();
            throw rejected;
        }
    }

    public void shutdownNow() {
        if (!ownsSpecializedExecutors) {
            return;
        }
        List<Runnable> dropped = creditsExecutor.shutdownNow();
        for (Runnable task : dropped) {
            if (task instanceof QueuedBatchRunnable queued) {
                queued.dispose();
            }
        }
        cancelExecutor.shutdownNow();
    }

    private static final class QueuedBatchRunnable implements Runnable {
        private final NativeCreditsBridge.QueuedScanTicket ticket;
        private final Runnable delegate;

        QueuedBatchRunnable(NativeCreditsBridge.QueuedScanTicket ticket, Runnable delegate) {
            this.ticket = ticket;
            this.delegate = delegate;
        }

        @Override
        public void run() {
            ticket.runBound(delegate);
        }

        void dispose() {
            ticket.dispose();
        }
    }

    private static ExecutorService newBoundedSingleWorker(String threadPrefix, int queueCapacity) {
        AtomicInteger counter = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, threadPrefix + "-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1,
                1,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
}
