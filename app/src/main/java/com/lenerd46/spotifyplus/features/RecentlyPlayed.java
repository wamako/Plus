package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import com.lenerd46.spotifyplus.api2.Api2Runtime;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RecentlyPlayed {
    private static PlaybackHistory history;
    private static final AtomicBoolean refreshing = new AtomicBoolean(false);
    private static final AtomicBoolean refreshQueued = new AtomicBoolean(false);

    public static void initialize(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("SpotifyPlusPlaybackHistory", Context.MODE_PRIVATE);
        history = new PlaybackHistory(new PlaybackHistory.Storage() {
            public String read() { return prefs.getString("state", "{}"); }
            public void write(String json) {
                if (!prefs.edit().putString("state", json).commit()) {
                    throw new IllegalStateException("Could not save playback history");
                }
            }
        });
    }

    public static void observe(Object state) {
        try {
            if (history == null || !(Boolean) XposedHelpers.callMethod(state, "isPlaying") || (Boolean) XposedHelpers.callMethod(state, "isPaused")) return;
            Object optional = XposedHelpers.callMethod(state, "track");
            if (!(Boolean) XposedHelpers.callMethod(optional, "c")) return;
            Object track = XposedHelpers.callMethod(optional, "b");
            history.observe(item(track), true, System.currentTimeMillis());
        } catch (Exception ignored) {}
    }

    private static BookmarkCollection.Item item(Object track) {
        String uri = (String) XposedHelpers.callMethod(track, "uri");
        Map<?, ?> metadata = (Map<?, ?>) XposedHelpers.callMethod(track, "metadata");
        String artwork = (String) metadata.get("image_large_url");
        if (artwork == null || artwork.isEmpty()) artwork = (String) metadata.get("image_url");
        return new BookmarkCollection.Item(uri, (String) metadata.get("title"), (String) metadata.get("artist_name"), artwork);
    }

    public static List<PlaybackHistory.Entry> entries() {
        return history == null ? List.of() : history.entries();
    }

    public static void refreshFromQueue(Runnable refreshed) {
        Api2Runtime.markFullQueueRefreshAttempt();
        if (!refreshing.compareAndSet(false, true)) {
            refreshQueued.set(true);
            return;
        }
        new Thread(() -> {
            try {
                do {
                    refreshQueued.set(false);
                    Api2Runtime.markFullQueueRefreshAttempt();
                    readQueueSnapshotOnce();
                    if (refreshed != null) {
                        new Handler(Looper.getMainLooper()).post(refreshed);
                    }
                } while (refreshQueued.compareAndSet(true, false));
            } finally {
                refreshing.set(false);
                if (refreshQueued.compareAndSet(true, false)) {
                    refreshFromQueue(refreshed);
                }
            }
        }, "SpotifyPlus-QueueHistory").start();
    }

    private static void readQueueSnapshotOnce() {
        try {
            Object repository = com.lenerd46.spotifyplus.player.NextUpQueue.currentRepository();
            if (repository == null) return;
            Object stream = null;
            for (Field f : repository.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object value = f.get(repository);
                if (value != null && isFlowable(value.getClass())) {
                    stream = value;
                    break;
                }
            }
            if (stream == null) return;
            Class<?> single = XposedHelpers.findClass("io.reactivex.rxjava3.core.Single", repository.getClass().getClassLoader());
            Method read = Arrays.stream(stream.getClass().getMethods())
                    .filter(m -> !Modifier.isStatic(m.getModifiers()) && !m.isBridge() && m.getParameterCount() == 0 && single.isAssignableFrom(m.getReturnType()))
                    .findFirst()
                    .orElseThrow();
            Object snapshot = XposedHelpers.callMethod(
                    XposedHelpers.callMethod(read.invoke(stream), "timeout", 3L, TimeUnit.SECONDS),
                    "blockingGet"
            );
            if (snapshot == null) return;
            // Share the full PlayerQueue snapshot (nextTracks) with QueueSummaryCalculator without extra threads or UI blocking.
            Api2Runtime.updateFullQueueSnapshot(snapshot);
            if (history != null) {
                List<BookmarkCollection.Item> previous = new ArrayList<>();
                for (Object track : (Iterable<?>) XposedHelpers.callMethod(snapshot, "prevTracks")) {
                    try { previous.add(item(track)); } catch (Exception ignored) {}
                }
                history.importPrevious(previous, System.currentTimeMillis());
            }
        } catch (Exception ignored) {}
    }

    private static boolean isFlowable(Class<?> type) {
        for (; type != null; type = type.getSuperclass()) {
            if (type.getName().equals("io.reactivex.rxjava3.core.Flowable")) return true;
        }
        return false;
    }
}
