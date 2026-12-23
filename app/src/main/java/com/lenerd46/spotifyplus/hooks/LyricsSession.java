package com.lenerd46.spotifyplus.hooks;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.CancellationException;
import okhttp3.Call;
import okhttp3.Response;

/** One cancellable chain (original, then optional donors) per mounted lyrics view. */
final class LyricsSession implements AutoCloseable {
    private static final Map<String, LyricsSession> active = new HashMap<>();
    // Cancellation uses a separate executor and can overtake a queued lookup.
    private static final LinkedHashSet<String> cancelled = new LinkedHashSet<>();

    final String id;
    private final String key;
    private volatile boolean closed;
    private Call call;

    LyricsSession() { this("", ""); }

    private LyricsSession(String key, String id) {
        this.key = key;
        this.id = id;
    }

    static synchronized LyricsSession open(String key, String id) {
        if (cancelled.remove(key) || active.containsKey(key)) throw new CancellationException();
        LyricsSession session = new LyricsSession(key, id);
        active.put(key, session);
        return session;
    }

    static synchronized void cancel(String key) {
        LyricsSession session = active.get(key);
        if (session != null) session.close();
        else {
            cancelled.add(key);
            if (cancelled.size() > 64) cancelled.remove(cancelled.iterator().next());
        }
    }

    static synchronized void cancelExtension(String id) {
        for (var session : new java.util.ArrayList<>(active.values())) {
            if ((session.key.startsWith("api:") || session.key.startsWith("compare:")) && session.id.equals(id)) session.close();
        }
    }

    static synchronized void invalidate(String id) {
        for (var session : new java.util.ArrayList<>(active.values())) {
            if (id == null || session.id.equals(id)) session.close();
        }
    }

    void check() {
        if (closed || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    Response execute(Call next) throws java.io.IOException {
        synchronized (LyricsSession.class) {
            check();
            call = next;
        }
        return next.execute();
    }

    void publish(Runnable action) {
        synchronized (LyricsSession.class) {
            check();
            action.run();
        }
    }

    @Override public void close() {
        synchronized (LyricsSession.class) {
            closed = true;
            active.remove(key, this);
            if (call != null) call.cancel();
            call = null;
        }
    }
}
