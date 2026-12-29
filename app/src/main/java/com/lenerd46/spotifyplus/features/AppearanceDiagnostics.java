package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.util.Log;
import com.lenerd46.spotifyplus.BuildConfig;
import java.util.concurrent.atomic.AtomicLong;

/** Debug-only cumulative counters for measuring appearance work across activity stops. */
public final class AppearanceDiagnostics {
    private AppearanceDiagnostics() {}

    public enum Work {
        OBSERVER, GPU_RECORD, LENS_RECORD, CAPTURE_CALLBACK, GLASS_CAPTURE, FROSTED_CAPTURE,
        CHROME_CALLBACK, CHROME_LAYOUT, CHROME_DRAW, FROSTED_CALLBACK,
        DRIFT_CALLBACK, ANIMATED_CALLBACK, ANIMATED_RENDER;

        private final AtomicLong count = new AtomicLong();

        long total() { return count.get(); }

        public void record() {
            if (BuildConfig.DEBUG) count.incrementAndGet();
        }
    }

    public static void snapshot(String event, Activity activity) {
        if (!BuildConfig.DEBUG) return;
        StringBuilder message = new StringBuilder(event).append(' ')
                .append(activity.getClass().getSimpleName()).append(' ')
                .append(AppearanceController.getActiveConfig().preset());
        for (Work work : Work.values()) message.append(' ').append(work.name())
                .append('=').append(work.count.get());
        Log.d("PlusAppearanceQA", message.toString());
    }
}
