package com.lenerd46.spotifyplus.hooks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.OpenableColumns;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One foreground picker. A slow documents provider cannot queue work or publish after cancellation. */
public final class LyricsFilePicker {
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> new Thread(r, "Plus-LyricsImport"));
    private static LyricsFilePicker active;
    private static int sequence;

    private final int request = 0x6c00 + (sequence++ & 255);
    private final Activity activity;
    private final WordTimedLyrics.Recording recording;
    private final BooleanSupplier current;
    private final Consumer<ImportedLyrics.Candidate> review;
    private final CancellationSignal signal = new CancellationSignal();
    private volatile InputStream stream;
    private Future<?> task;
    private AlertDialog progress;

    private LyricsFilePicker(Activity activity, WordTimedLyrics.Recording recording,
                             BooleanSupplier current, Consumer<ImportedLyrics.Candidate> review) {
        this.activity = activity;
        this.recording = recording;
        this.current = current;
        this.review = review;
    }

    static void choose(Activity activity, WordTimedLyrics.Recording recording,
                       BooleanSupplier current, Consumer<ImportedLyrics.Candidate> review) {
        if (!current.getAsBoolean() || !ImportedLyrics.eligible(recording)) return;
        if (active != null) active.cancel();
        var job = new LyricsFilePicker(activity, recording, current, review);
        active = job;
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), job.request);
        } catch (RuntimeException unavailable) {
            active = null;
            Toast.makeText(activity, "Could not open the document picker.", Toast.LENGTH_SHORT).show();
        }
    }

    public static void destroyed(Activity activity) {
        if (active != null && active.activity == activity) active.cancel();
    }

    public static boolean onActivityResult(Activity activity, int request, int result, Intent data) {
        var job = active;
        if (job == null || job.activity != activity || request != job.request || job.progress != null) return false;
        Uri uri = result == Activity.RESULT_OK && data != null ? data.getData() : null;
        if (uri == null || !"content".equals(uri.getScheme()) || uri.getAuthority() == null
                || data.getClipData() != null || !job.current.getAsBoolean()) job.cancel();
        else job.start(uri);
        return true;
    }

    private void start(Uri uri) {
        progress = new AlertDialog.Builder(activity).setMessage("Checking lyric file…")
                .setNegativeButton("Cancel", (d, w) -> cancel()).setOnCancelListener(d -> cancel()).show();
        var root = progress.getWindow().getDecorView();
        long deadline = android.os.SystemClock.elapsedRealtime() + 15000;
        root.postDelayed(new Runnable() {
            @Override public void run() {
                if (active != LyricsFilePicker.this) return;
                if (!current.getAsBoolean()) cancel();
                else if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    cancel();
                    Toast.makeText(activity, "Reading the lyric file timed out.", Toast.LENGTH_SHORT).show();
                } else root.postDelayed(this, 500);
            }
        }, 500);
        try { task = WORKER.submit(() -> read(uri)); }
        catch (RejectedExecutionException busy) { finish(null, "Previous file is still closing. Try again."); }
    }

    private void read(Uri uri) {
        var resolver = activity.getContentResolver();
        try {
            TimedLyricsParser.Format format;
            try (var cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                    null, null, null, signal)) {
                if (cursor == null || !cursor.moveToFirst()) throw new IOException();
                format = ImportedLyrics.format(cursor.getString(0));
            }
            try (var file = resolver.openAssetFileDescriptor(uri, "r", signal)) {
                if (file == null || file.getLength() > TimedLyricsParser.LIMIT) throw new IOException();
                try (var input = file.createInputStream()) {
                    stream = input;
                    var candidate = ImportedLyrics.read(recording, format, input);
                    finish(candidate, null);
                } finally { stream = null; }
            }
        } catch (ImportedLyrics.Mismatch mismatch) {
            finish(null, "File metadata conflicts with the current recording.");
        } catch (UnsupportedOperationException unsupported) {
            finish(null, "Choose a supported .lrc, .eslrc, .yrc or .ttml file.");
        } catch (IOException | RuntimeException invalid) {
            finish(null, "Could not read valid UTF-8 lyrics within 256 KiB and this track’s duration.");
        }
    }

    private void finish(ImportedLyrics.Candidate candidate, String error) {
        activity.runOnUiThread(() -> {
            if (active != this) return;
            active = null;
            progress.dismiss();
            if (!current.getAsBoolean()) return;
            if (candidate != null) review.accept(candidate);
            else Toast.makeText(activity, error, Toast.LENGTH_LONG).show();
        });
    }

    private void cancel() {
        if (active != this) return;
        active = null;
        if (progress != null) progress.dismiss();
        if (task == null) return;
        task.cancel(true);
        new Thread(() -> {
            signal.cancel();
            var input = stream;
            if (input != null) try { input.close(); } catch (IOException ignored) {}
        }, "Plus-CloseLyricsFile").start();
    }
}
