package com.lenerd46.spotifyplus.hooks;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.beautifullyrics.sync.LyricsSyncStore;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/** Optional offline alignment of a file the listener explicitly opens. */
public final class LocalLyricsAlignment {
    private static final int PICK_AUDIO = 45314;
    private static final int RATE = 16_000;
    private static final int MAX_SECONDS = 480;
    private static final double MAX_LINE_WINDOW_SECONDS = 15.0;
    private static final int MIN_WINDOW_SAMPLES = 400;
    private static final double MIN_TRACK_VOCAL_RMS = 0.005;
    private static final double MIN_WINDOW_RMS = 0.001;
    private static final double MIN_LINE_MEAN_CHAR_LP = -5.5;
    private static final double STRONG_LINE_MEAN_CHAR_LP = -3.6;
    private static final double WEAK_LINE_LATE_START_SECONDS = 0.80;
    private static final double MIN_TRACK_MEAN_CHAR_LP = -3.8;
    private static final double VERIFIED_CHAR_LP = -3.0;
    private static final int LINE_FALLBACK_MIN_TRACK_LINES = 20;
    private static final int MAX_LINE_FALLBACKS = 3;
    private static final int MODEL_BYTES = 121_954_282;
    private static final String MODEL_SHA = "02bcb2e690107934e4636ff883a2623f2f4a186530d42594296df87711789202";
    private static final String MODEL_URL = "https://huggingface.co/MixDirective/wav2vec2-base-960h-onnx/resolve/0d4c5dd9249432d9c415ee33d53cad7a28159690/model.int8.onnx";
    private static final String ALPHABET = "ETAONIHSRDLUMWCFGYPBVK'XJQZ";
    private static final String UNSUPPORTED_WORD = "?";
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().callTimeout(5, TimeUnit.MINUTES).build();
    private static final Executor WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "SpotifyPlus-LocalLyricsAlignment");
        thread.setDaemon(true);
        return thread;
    });
    private static final int SAVED_LIMIT = 40;
    private static final int MAX_ALIGNMENT_WORDS = 1500;
    private static Job active;

    private LocalLyricsAlignment() {}

    @FunctionalInterface
    interface Check {
        void run() throws IOException;
    }

    @FunctionalInterface
    interface Scorer {
        float[][] score(float[] normalizedClip) throws Exception;
    }

    private record VocalLine(JsonObject line, List<String> words, double begin, double end) {}

    private record AlignedLine(JsonObject vocal, int charCount, double charLogProbSum, int verifiedChars, boolean strongLine) {}

    private static final class Job {
        final Activity activity;
        final String id;
        final long duration;
        final JsonObject source;
        final BooleanSupplier current;
        final Runnable changed;
        final String previous;
        final AtomicBoolean cancelled = new AtomicBoolean();
        volatile Call download;
        volatile OrtSession.RunOptions inference;
        boolean running;

        Job(Activity activity, String id, long duration, JsonObject source, BooleanSupplier current, Runnable changed) {
            this.activity = activity;
            this.id = id;
            this.duration = duration;
            this.source = source.deepCopy();
            WordTimedLyrics.applyDisplayOffset(this.source);
            this.current = current;
            this.changed = changed;
            previous = preferences(activity).getString(id, null);
        }

        void cancel() {
            cancelled.set(true);
            Call call = download;
            if (call != null) call.cancel();
            var options = inference;
            if (options != null) {
                try { options.setTerminate(true); } catch (Exception ignored) {}
            }
        }

        void check() throws IOException {
            if (cancelled.get() || Thread.currentThread().isInterrupted() || !current.getAsBoolean()) {
                throw new IOException("Alignment cancelled.");
            }
        }
    }

    private static boolean uiAlive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void dismissQuietly(AlertDialog dialog) {
        if (dialog == null) return;
        try {
            if (dialog.isShowing()) dialog.dismiss();
        } catch (RuntimeException ignored) {}
    }

    static long verifiedDuration(String uri, long snapshotDuration, String metadataId, long metadataDuration) {
        if (uri == null || !uri.matches("spotify:track:[A-Za-z0-9]{22}")) return 0L;
        if (snapshotDuration > 0L) return snapshotDuration;
        String id = uri.substring("spotify:track:".length());
        return uri.equals(metadataId) || id.equals(metadataId) ? Math.max(0L, metadataDuration) : 0L;
    }

    static String unavailableReason(JsonObject source, long duration) {
        if (!WordTimedLyrics.canSync(source)) return "Local WAV alignment requires line-timed lyrics.";
        if (duration < 1000L) return "Current recording duration could not be verified.";
        if (duration > MAX_SECONDS * 1000L) return "Local WAV alignment supports recordings up to eight minutes.";
        return null;
    }

    public static void choose(Activity activity, String id, long duration, JsonObject source,
                              BooleanSupplier current, Runnable changed) {
        if (!uiAlive(activity)) return;
        if (id == null || !id.matches("[A-Za-z0-9]{22}") || !current.getAsBoolean()) return;
        String unavailable = unavailableReason(source, duration);
        if (unavailable != null) {
            message(activity, unavailable);
            return;
        }
        if (LyricsSyncStore.source(activity, id) != null || BeautifulLyricsHook.isSyncingLyrics()) {
            message(activity, "Finish or discard your Split Lyrics draft before aligning a file.");
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Align a local audio file")
                .setMessage("Choose the same recording as a 16 kHz mono, 16-bit PCM WAV. The English alignment model needs a one-time 122 MB download. Your audio is processed on the phone and is not saved or uploaded.")
                .setNegativeButton("Cancel", null).setPositiveButton("Choose WAV", (dialog, which) -> {
                    if (!uiAlive(activity) || !current.getAsBoolean()) return;
                    if (LyricsSyncStore.source(activity, id) != null || BeautifulLyricsHook.isSyncingLyrics()) {
                        message(activity, "Finish or discard your Split Lyrics draft before aligning a file.");
                        return;
                    }
                    if (active != null && !active.running) {
                        active.cancel();
                        active = null;
                    }
                    if (active != null && (active.activity.isDestroyed() || active.activity.isFinishing() || !active.current.getAsBoolean())) {
                        active.cancel();
                        active = null;
                    }
                    if (active != null) {
                        message(activity, "A file selection or alignment is already in progress.");
                        return;
                    }
                    active = new Job(activity, id, duration, source, current, changed);
                    try {
                        activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*")
                                .addCategory(Intent.CATEGORY_OPENABLE), PICK_AUDIO);
                    } catch (android.content.ActivityNotFoundException missing) {
                        active = null;
                        message(activity, "No file picker is available.");
                    }
                }).show();
    }

    public static boolean onActivityResult(Activity activity, int request, int result, Intent data) {
        Job job = active;
        if (request != PICK_AUDIO || job == null || job.activity != activity || job.running) return false;
        Uri uri = result != Activity.RESULT_OK || data == null ? null : data.getData();
        if (uri == null || !"content".equals(uri.getScheme()) || !uiAlive(activity) || !job.current.getAsBoolean()) {
            job.cancel();
            active = null;
            return true;
        }
        job.running = true;
        AlertDialog progress = new AlertDialog.Builder(activity).setTitle("Aligning lyrics")
                .setMessage("Checking the WAV file and preparing the alignment model…")
                .setNegativeButton("Cancel", (d, w) -> job.cancel()).create();
        progress.setOnCancelListener(d -> job.cancel());
        progress.show();
        WORKER.execute(() -> {
            JsonObject lyrics = null;
            String error = "This recording could not be aligned reliably. Existing lyrics and timing offsets were kept.";
            try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Cannot read the selected WAV file. Existing lyrics and timing offsets were kept.");
                float[] samples = readWav(input, job.duration, job::check);
                try {
                    File model = model(job);
                    activity.runOnUiThread(() -> {
                        if (uiAlive(activity) && !job.cancelled.get() && progress.isShowing()) {
                            progress.setMessage("Matching the lyrics to the recording…");
                        }
                    });
                    lyrics = align(job, samples, model);
                } finally {
                    Arrays.fill(samples, 0);
                }
            } catch (IOException invalid) {
                if (invalid.getMessage() != null && invalid.getMessage().length() < 200) error = invalid.getMessage();
            } catch (LinkageError unavailable) {
                error = "The local alignment runtime could not load on this device. Existing lyrics and timing offsets were kept.";
            } catch (ai.onnxruntime.OrtException failure) {
                error = "The local alignment model could not run on this device. Existing lyrics and timing offsets were kept.";
            } catch (Exception failure) {
                error = "Local alignment could not read or process this recording. Existing lyrics and timing offsets were kept.";
            }
            JsonObject completed = lyrics;
            String failure = error;
            activity.runOnUiThread(() -> {
                if (active == job) active = null;
                dismissQuietly(progress);
                if (job.cancelled.get() || !uiAlive(activity) || !job.current.getAsBoolean()) return;
                if (completed == null) {
                    message(activity, failure);
                    return;
                }
                int fallbackLines = completed.has("LineTimingFallbacks")
                        ? completed.get("LineTimingFallbacks").getAsInt() : 0;
                String review = "The alignment is an estimate. Review the timing while listening.";
                if (fallbackLines > 0) {
                    review += " " + fallbackLines + (fallbackLines == 1
                            ? " line kept its original line timing." : " lines kept their original line timing.");
                }
                new AlertDialog.Builder(activity).setTitle("Generated word timing")
                        .setMessage(review + " Apply it for the current track?")
                        .setNegativeButton("Discard", null)
                        .setPositiveButton("Apply", (d, w) -> save(job, completed))
                        .show();
            });
        });
        return true;
    }

    static String commitTiming(SharedPreferences timingPrefs, SharedPreferences appPrefs,
                               boolean hasSplitEdits, boolean trackCurrent,
                               String trackId, String expectedPrevious,
                               JsonObject completed, long savedAtMs) {
        if (completed == null) {
            return "This recording could not be aligned reliably. Existing lyrics and timing offsets were kept.";
        }
        if (!trackCurrent) {
            return "The track changed before timing was applied. Existing lyrics and timing offsets were kept.";
        }
        if (hasSplitEdits || !Objects.equals(expectedPrevious, timingPrefs.getString(trackId, null))) {
            return "Timing changed while alignment was running. Your current edits were kept.";
        }
        String content = completed.toString();
        if (content.length() > 256 * 1024) {
            return "The generated timing exceeds the local storage limit.";
        }
        var edit = timingPrefs.edit();
        var entries = timingPrefs.getAll().keySet().stream()
                .filter(key -> key.matches("[A-Za-z0-9]{22}") && !key.equals(trackId))
                .sorted(Comparator.comparingLong(key -> timingPrefs.getLong("savedAt:" + key, 0)))
                .toList();
        for (int i = 0; i <= entries.size() - SAVED_LIMIT; i++) {
            edit.remove(entries.get(i)).remove("savedAt:" + entries.get(i));
        }
        edit.putString(trackId, content).putLong("savedAt:" + trackId, savedAtMs).apply();
        appPrefs.edit().putString("lyrics_provider_" + trackId, WordTimedLyrics.LOCAL).apply();
        return null;
    }

    private static void save(Job job, JsonObject lyrics) {
        Activity activity = job.activity;
        if (!uiAlive(activity)) return;
        String error = commitTiming(
                preferences(activity),
                activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE),
                LyricsSyncStore.source(activity, job.id) != null || BeautifulLyricsHook.isSyncingLyrics(),
                job.current.getAsBoolean(),
                job.id,
                job.previous,
                lyrics,
                System.currentTimeMillis());
        if (error != null) {
            message(activity, error);
            return;
        }
        job.changed.run();
    }

    static JsonObject saved(Context context, String id) {
        try { return WordTimedLyrics.object(JsonParser.parseString(preferences(context).getString(id, "null"))); }
        catch (RuntimeException invalid) { return null; }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("SpotifyPlusLocalLyricTiming", Context.MODE_PRIVATE);
    }

    private static void message(Activity activity, String text) {
        if (!uiAlive(activity)) return;
        new AlertDialog.Builder(activity).setTitle("Local lyrics alignment").setMessage(text).setPositiveButton("OK", null).show();
    }

    private static File model(Job job) throws Exception {
        job.check();
        File complete = new File(job.activity.getCacheDir(), "lyrics-alignment-" + MODEL_SHA.substring(0, 12) + ".onnx");
        if (complete.isFile() && complete.length() == MODEL_BYTES) return complete;
        File partial = new File(job.activity.getCacheDir(), complete.getName() + ".part");
        Call call = CLIENT.newCall(new Request.Builder().url(MODEL_URL).build());
        job.download = call;
        try (var response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("Alignment model download failed.");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            try (InputStream input = response.body().byteStream(); FileOutputStream out = new FileOutputStream(partial)) {
                byte[] buffer = new byte[64 * 1024];
                for (int count; (count = input.read(buffer)) != -1; ) {
                    job.check();
                    bytes += count;
                    if (bytes > MODEL_BYTES) throw new IOException("Alignment model size mismatch.");
                    digest.update(buffer, 0, count);
                    out.write(buffer, 0, count);
                }
            }
            if (bytes != MODEL_BYTES || !Arrays.equals(digest.digest(), hex(MODEL_SHA)) || !partial.renameTo(complete)) {
                throw new IOException("Could not verify and save the alignment model.");
            }
            return complete;
        } finally {
            partial.delete();
            job.download = null;
        }
    }

    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

    static float[] readWav(InputStream stream, long expectedMs) throws IOException {
        return readWav(stream, expectedMs, () -> {});
    }

    static float[] readWav(InputStream stream, long expectedMs, Check check) throws IOException {
        try (DataInputStream input = new DataInputStream(new java.io.BufferedInputStream(stream))) {
            if (input.readInt() != 0x52494646) throw new IOException("Select a PCM WAV file. Existing lyrics and timing offsets were kept.");
            long size = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()));
            if (size < 36 || size > MAX_SECONDS * RATE * 2 + 65536 || input.readInt() != 0x57415645) {
                throw new IOException("Unsupported WAV size or format. Use a 16 kHz mono, 16-bit PCM WAV file.");
            }
            long remaining = size - 4;
            boolean pcm = false;
            while (remaining >= 8) {
                check.run();
                int chunk = input.readInt();
                long length = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()));
                long padded = length + (length & 1);
                remaining -= 8;
                if (padded > remaining) break;
                if (chunk == 0x666d7420 && length >= 16) {
                    int format = Short.reverseBytes(input.readShort());
                    int channels = Short.reverseBytes(input.readShort());
                    int rate = Integer.reverseBytes(input.readInt());
                    int byteRate = Integer.reverseBytes(input.readInt());
                    int align = Short.reverseBytes(input.readShort());
                    int bits = Short.reverseBytes(input.readShort());
                    pcm = format == 1 && channels == 1 && rate == RATE && byteRate == RATE * 2 && align == 2 && bits == 16;
                    skipFully(input, padded - 16);
                } else if (chunk == 0x64617461) {
                    if (!pcm || (length & 1) != 0) {
                        throw new IOException("Use a 16 kHz mono, 16-bit PCM WAV file. Existing lyrics and timing offsets were kept.");
                    }
                    int count = (int) (length / 2);
                    if (count < RATE || count > MAX_SECONDS * RATE || Math.abs(count * 1000L / RATE - expectedMs) > 2000) {
                        throw new IOException("The WAV duration does not match the current recording. Existing lyrics and timing offsets were kept.");
                    }
                    float[] samples = new float[count];
                    try {
                        for (int i = 0; i < count; i++) {
                            if (i % RATE == 0) check.run();
                            samples[i] = Short.reverseBytes(input.readShort()) / 32768f;
                        }
                        return samples;
                    } catch (IOException failure) {
                        Arrays.fill(samples, 0);
                        throw failure;
                    }
                } else skipFully(input, padded);
                remaining -= padded;
            }
            throw new IOException("The WAV file has no readable audio data. Existing lyrics and timing offsets were kept.");
        } catch (java.io.EOFException truncated) {
            throw new IOException("The WAV file is incomplete. Existing lyrics and timing offsets were kept.", truncated);
        }
    }

    private static void skipFully(DataInputStream input, long n) throws IOException {
        while (n > 0) {
            int count = input.skipBytes((int) Math.min(Integer.MAX_VALUE, n));
            if (count == 0) { input.readByte(); count = 1; }
            n -= count;
        }
    }

    private static JsonObject align(Job job, float[] audio, File model) throws Exception {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            try (var session = env.createSession(model.getPath(), options)) {
                return alignAudio(job.source, job.duration, audio, clip -> {
                    try (var tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(clip), new long[]{1, clip.length});
                         var run = new OrtSession.RunOptions()) {
                        job.inference = run;
                        try {
                            job.check();
                            try (var result = session.run(Map.of("input_values", tensor), run)) {
                                return ((float[][][]) result.get(0).getValue())[0];
                            }
                        } finally {
                            job.inference = null;
                        }
                    }
                }, job::check);
            }
        }
    }

    static JsonObject alignAudio(JsonObject source, long durationMs, float[] audio, Scorer scorer, Check check) throws Exception {
        if (source == null || audio == null || audio.length < RATE || durationMs < 1000 || durationMs > MAX_SECONDS * 1000L) {
            throw new IOException("This recording cannot be aligned. Existing lyrics and timing offsets were kept.");
        }
        double audioSec = audio.length / (double) RATE;
        double maxAudioSec = Math.min(durationMs / 1000.0, audioSec);
        List<VocalLine> vocalLines = new ArrayList<>();
        int wordCount = 0;
        double prevBegin = -1.0;

        for (var element : WordTimedLyrics.array(source.get("Content"))) {
            check.run();
            JsonObject line = WordTimedLyrics.object(element);
            if (!"Vocal".equals(WordTimedLyrics.string(line, "Type"))) continue;
            List<String> expected = lyricWords(WordTimedLyrics.string(line, "Text"));
            if (expected.isEmpty()) continue;
            for (String word : expected) {
                if (UNSUPPORTED_WORD.equals(modelWord(word))) {
                    throw new IOException("Local alignment currently supports English lyrics only. Existing lyrics and timing offsets were kept.");
                }
            }
            wordCount += expected.size();
            if (wordCount > MAX_ALIGNMENT_WORDS) {
                throw new IOException("These lyrics exceed the local alignment word limit. Existing lyrics and timing offsets were kept.");
            }
            double begin = WordTimedLyrics.decimal(line, "StartTime");
            double end = WordTimedLyrics.decimal(line, "EndTime");
            if (!(Double.isFinite(begin) && Double.isFinite(end) && begin >= 0 && end > begin
                    && begin >= prevBegin && begin < maxAudioSec - 0.04 && end <= audioSec + 2.0)) {
                throw new IOException("Line timestamps in these lyrics do not fit the recording. Existing lyrics and timing offsets were kept.");
            }
            prevBegin = begin;
            vocalLines.add(new VocalLine(line, expected, begin, end));
        }

        if (vocalLines.isEmpty()) {
            throw new IOException("No alignable vocal lines were found. Existing lyrics and timing offsets were kept.");
        }

        double maxTrackRms = 0.0;
        for (int i = 0; i < vocalLines.size(); i++) {
            VocalLine item = vocalLines.get(i);
            double roughStart = Math.max(0.0, item.begin() - 0.15);
            double roughEnd = Math.min(maxAudioSec, Math.min(item.end(), item.begin() + MAX_LINE_WINDOW_SECONDS) + 0.20);
            int from = Math.max(0, (int) Math.ceil(roughStart * RATE));
            int to = Math.min(audio.length, (int) Math.floor(roughEnd * RATE));
            if (to - from >= MIN_WINDOW_SAMPLES) {
                maxTrackRms = Math.max(maxTrackRms, windowRms(audio, from, to));
            }
        }
        if (maxTrackRms < MIN_TRACK_VOCAL_RMS) {
            throw new IOException("The selected WAV is silent or too quiet to align. Existing lyrics and timing offsets were kept.");
        }

        JsonArray content = new JsonArray();
        double previousEnd = 0.0;
        int totalChars = 0;
        double totalCharLp = 0.0;
        int totalVerifiedChars = 0;
        int strongLines = 0;
        int fallbackLines = 0;
        int fallbackLimit = Math.min(MAX_LINE_FALLBACKS, vocalLines.size() / LINE_FALLBACK_MIN_TRACK_LINES);

        for (int i = 0; i < vocalLines.size(); i++) {
            check.run();
            VocalLine item = vocalLines.get(i);
            double prevFloor = i == 0 ? 0.0 : Math.max(previousEnd, Math.min(item.begin(), vocalLines.get(i - 1).end()));
            double winStart = Math.max(0.0, Math.max(item.begin() - 0.15, prevFloor));
            double cappedEnd = Math.min(item.end(), item.begin() + MAX_LINE_WINDOW_SECONDS);
            double nextLimit = (i + 1 < vocalLines.size() && vocalLines.get(i + 1).begin() >= cappedEnd)
                    ? vocalLines.get(i + 1).begin()
                    : maxAudioSec;
            double winEnd = Math.min(maxAudioSec, Math.min(cappedEnd + 0.20, nextLimit));
            if (winEnd - winStart > MAX_LINE_WINDOW_SECONDS) winEnd = winStart + MAX_LINE_WINDOW_SECONDS;

            int from = (int) Math.ceil(winStart * RATE);
            int to = Math.min(audio.length, (int) Math.floor(winEnd * RATE));
            if (from < 0 || to - from < MIN_WINDOW_SAMPLES) {
                throw new IOException("Line timing windows overlap or fall outside the recording. Existing lyrics and timing offsets were kept.");
            }

            float[] clip = Arrays.copyOfRange(audio, from, to);
            try {
                double rms = normalizeAndMeasureRms(clip);
                if (rms < Math.max(MIN_WINDOW_RMS, maxTrackRms * 0.01)) {
                    throw new IOException("The selected WAV is silent or missing vocals during expected lyric lines. Existing lyrics and timing offsets were kept.");
                }
                check.run();
                float[][] logits = scorer.score(clip);
                check.run();
                AlignedLine aligned = forcedMatchInternal(item.words(), logits, from / (double) RATE, maxAudioSec);
                // A weak CTC path can compress real vocals into the end of the window.
                // Trust the existing line anchor instead of presenting guessed word boundaries.
                boolean weakLateStart = aligned != null && !aligned.strongLine()
                        && WordTimedLyrics.decimal(aligned.vocal(), "StartTime") - item.begin()
                        >= WEAK_LINE_LATE_START_SECONDS;
                if (aligned == null || weakLateStart) {
                    // A late word match may use the original line only when it fits safely.
                    // If it does not fit, keep the valid match and apply the usual confidence gates.
                    double following = i + 1 < vocalLines.size() ? vocalLines.get(i + 1).begin() : maxAudioSec;
                    boolean canFallBack = fallbackLines < fallbackLimit
                            && item.begin() >= previousEnd - 1e-9
                            && item.end() <= Math.min(following, maxAudioSec) + 1e-9
                            && item.end() <= item.begin() + MAX_LINE_WINDOW_SECONDS;
                    if (canFallBack) {
                        aligned = originalLineFallback(item);
                        fallbackLines++;
                    } else if (aligned == null) {
                        throw new IOException("The English model could not match these lyrics to the selected audio. Existing lyrics and timing offsets were kept.");
                    }
                }
                double start = WordTimedLyrics.decimal(aligned.vocal(), "StartTime");
                double stop = WordTimedLyrics.decimal(aligned.vocal(), "EndTime");
                if (start < previousEnd - 1e-9 || stop <= start || stop > maxAudioSec + 1e-9) {
                    throw new IOException("Generated word timings fell outside valid track bounds. Existing lyrics and timing offsets were kept.");
                }
                previousEnd = stop;
                totalChars += aligned.charCount();
                totalCharLp += aligned.charLogProbSum();
                totalVerifiedChars += aligned.verifiedChars();
                if (aligned.strongLine()) strongLines++;

                JsonObject group = new JsonObject();
                group.addProperty("Type", "Vocal");
                group.add("Lead", aligned.vocal());
                if (item.line().has("OppositeAligned")) group.add("OppositeAligned", item.line().get("OppositeAligned"));
                content.add(group);
            } finally {
                Arrays.fill(clip, 0);
            }
        }

        check.run();
        if (content.isEmpty() || totalChars == 0) {
            throw new IOException("No alignable words were verified in this recording. Existing lyrics and timing offsets were kept.");
        }
        double trackMeanCharLp = totalCharLp / totalChars;
        boolean enoughVerifiedChars = totalVerifiedChars * 100 >= totalChars * 35;
        boolean enoughStrongLines = strongLines * 3 >= vocalLines.size();
        if (trackMeanCharLp < MIN_TRACK_MEAN_CHAR_LP || !enoughVerifiedChars || !enoughStrongLines) {
            throw new IOException("The English model could not match these lyrics to the selected audio. Existing lyrics and timing offsets were kept.");
        }

        JsonObject result = WordTimedLyrics.result("Syllable", WordTimedLyrics.LOCAL, durationMs, content);
        JsonObject enriched = WordTimedLyrics.enrich(result, source);
        enriched.remove("PlusMergeQA"); // Diagnostics belong to the current render only.
        if (fallbackLines > 0) enriched.addProperty("LineTimingFallbacks", fallbackLines);
        return enriched;
    }

    private static AlignedLine originalLineFallback(VocalLine item) {
        JsonObject token = new JsonObject();
        token.addProperty("Text", WordTimedLyrics.string(item.line(), "Text"));
        token.addProperty("StartTime", item.begin());
        token.addProperty("EndTime", item.end());
        token.addProperty("IsPartOfWord", false);
        JsonArray tokens = new JsonArray();
        tokens.add(token);
        JsonObject vocal = new JsonObject();
        vocal.add("Syllables", tokens);
        vocal.addProperty("StartTime", item.begin());
        vocal.addProperty("EndTime", item.end());
        int chars = item.words().stream().mapToInt(word -> modelWord(word).length()).sum();
        return new AlignedLine(vocal, chars, chars * MIN_LINE_MEAN_CHAR_LP, 0, false);
    }

    private static double windowRms(float[] audio, int from, int to) {
        int len = to - from;
        if (len <= 0) return 0.0;
        double mean = 0.0, power = 0.0;
        for (int i = from; i < to; i++) {
            double x = audio[i];
            mean += x;
            power += x * x;
        }
        mean /= len;
        double variance = power / len - mean * mean;
        return variance > 0.0 ? Math.sqrt(variance) : 0.0;
    }

    private static double normalizeAndMeasureRms(float[] window) {
        if (window.length < MIN_WINDOW_SAMPLES) return 0.0;
        double mean = 0.0, power = 0.0;
        for (float x : window) {
            mean += x;
            power += (double) x * x;
        }
        mean /= window.length;
        double variance = power / window.length - mean * mean;
        if (variance < MIN_WINDOW_RMS * MIN_WINDOW_RMS) return 0.0;
        double rms = Math.sqrt(variance);
        double scale = 1.0 / rms;
        for (int i = 0; i < window.length; i++) window[i] = (float) ((window[i] - mean) * scale);
        return rms;
    }

    private record Word(String text, int from, int to) {}

    static List<String> lyricWords(String line) {
        if (line == null || line.isBlank()) return List.of();
        return Arrays.stream(line.strip().split("\\s+"))
                .filter(word -> !modelWord(word).isEmpty()).toList();
    }

    private static String modelWord(String text) {
        if (text == null || text.isEmpty()) return "";
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
                .toUpperCase(Locale.ROOT)
                .replace("\u2019", "'")
                .replace("\u2018", "'")
                .replaceAll("\\p{M}+", "");
        for (int i = 0; i < decomposed.length(); ) {
            int cp = decomposed.codePointAt(i);
            if (Character.isLetter(cp) && !(cp >= 'A' && cp <= 'Z')) {
                return UNSUPPORTED_WORD;
            }
            i += Character.charCount(cp);
        }
        String lettersAndApostrophes = decomposed.replaceAll("[^A-Z']+", "");
        return lettersAndApostrophes.replaceAll("^'+|'+$", "");
    }

    private static double logAddExp(double a, double b) {
        if (a < b) { double t = a; a = b; b = t; }
        if (!Double.isFinite(b)) return a;
        return a + Math.log1p(Math.exp(b - a));
    }

    private static double frameLogSumExp(float[] scores) {
        double maximum = Double.NEGATIVE_INFINITY;
        for (float score : scores) {
            if (!Float.isFinite(score)) return Double.NaN;
            if (score > maximum) maximum = score;
        }
        double sum = 0.0;
        for (float score : scores) sum += Math.exp(score - maximum);
        return maximum + Math.log(sum);
    }

    /** Viterbi alignment of supplied text against CTC emissions, with symmetric background scoring. */
    static JsonObject forcedMatch(List<String> words, float[][] logits, double offset) {
        AlignedLine aligned = forcedMatchInternal(words, logits, offset, Double.POSITIVE_INFINITY);
        return aligned == null ? null : aligned.vocal();
    }

    private static AlignedLine forcedMatchInternal(List<String> words, float[][] logits, double offset, double maxEndTime) {
        if (words == null || words.isEmpty() || logits == null || logits.length == 0 || !Double.isFinite(offset) || offset < 0) {
            return null;
        }
        List<Integer> labels = new ArrayList<>();
        List<Integer> owners = new ArrayList<>();
        List<Integer> wordBoundaries = new ArrayList<>();
        for (int word = 0; word < words.size(); word++) {
            String normalized = modelWord(words.get(word));
            if (normalized.isEmpty() || UNSUPPORTED_WORD.equals(normalized)) return null;
            for (int i = 0; i < normalized.length(); i++) {
                int label = ALPHABET.indexOf(normalized.charAt(i));
                if (label < 0) return null;
                labels.add(label + 5);
                owners.add(word);
            }
            wordBoundaries.add(labels.size());
        }
        int charCount = labels.size();
        int states = charCount * 2 + 1;
        if (logits.length < charCount || (long) states * logits.length > 2_000_000) return null;

        boolean[] boundaryBlank = new boolean[states];
        boundaryBlank[0] = true;
        boundaryBlank[states - 1] = true;
        for (int boundary : wordBoundaries) boundaryBlank[boundary * 2] = true;

        byte[][] transitions = new byte[logits.length][states];
        double[] previous = new double[states], current = new double[states];
        Arrays.fill(previous, Double.NEGATIVE_INFINITY);
        previous[0] = 0.0;

        for (int frame = 0; frame < logits.length; frame++) {
            float[] scores = logits[frame];
            if (scores == null || scores.length != 32) return null;
            double logSum = frameLogSumExp(scores);
            if (!Double.isFinite(logSum)) return null;
            double blankLp = scores[0] - logSum;
            double bgLp = logAddExp(blankLp, scores[4] - logSum);

            Arrays.fill(current, Double.NEGATIVE_INFINITY);
            current[0] = previous[0] + bgLp;
            for (int state = 1; state < states; state++) {
                boolean isChar = (state & 1) == 1;
                int label = isChar ? labels.get(state / 2) : 0;
                double best = previous[state];
                byte step = 0;
                if (previous[state - 1] > best) { best = previous[state - 1]; step = 1; }
                if (isChar && state >= 3 && label != labels.get(state / 2 - 1)
                        && previous[state - 2] > best) { best = previous[state - 2]; step = 2; }
                double emit = isChar ? (scores[label] - logSum) : (boundaryBlank[state] ? bgLp : blankLp);
                current[state] = best + emit;
                transitions[frame][state] = step;
            }
            double[] swap = previous; previous = current; current = swap;
        }

        int state = previous[states - 1] >= previous[states - 2] ? states - 1 : states - 2;
        if (!Double.isFinite(previous[state])) return null;

        int[] first = new int[words.size()], last = new int[words.size()];
        Arrays.fill(first, -1);
        double[] charBestLp = new double[charCount];
        Arrays.fill(charBestLp, Double.NEGATIVE_INFINITY);

        for (int frame = logits.length - 1; frame >= 0; frame--) {
            if ((state & 1) == 1) {
                int charIdx = state / 2;
                int owner = owners.get(charIdx);
                first[owner] = frame;
                if (last[owner] == 0) last[owner] = frame + 1;
                double logSum = frameLogSumExp(logits[frame]);
                double clp = logits[frame][labels.get(charIdx)] - logSum;
                if (clp > charBestLp[charIdx]) charBestLp[charIdx] = clp;
            }
            state -= transitions[frame][state];
            if (state < 0) return null;
        }
        if (state != 0) return null;

        double charLpSum = 0.0;
        int verifiedChars = 0;
        for (int c = 0; c < charCount; c++) {
            if (!Double.isFinite(charBestLp[c])) return null;
            charLpSum += charBestLp[c];
            if (charBestLp[c] > VERIFIED_CHAR_LP) verifiedChars++;
        }
        double meanCharLp = charLpSum / charCount;
        if (meanCharLp < MIN_LINE_MEAN_CHAR_LP || verifiedChars < 1) return null;
        boolean strongLine = meanCharLp >= STRONG_LINE_MEAN_CHAR_LP && verifiedChars * 100 >= charCount * 35;

        JsonArray tokens = new JsonArray();
        double prevWordEnd = offset;
        for (int i = 0; i < words.size(); i++) {
            if (first[i] < 0 || last[i] <= first[i]) return null;
            double wordStart = offset + first[i] * 0.020;
            double wordEnd = offset + last[i] * 0.020;
            if (Double.isFinite(maxEndTime)) {
                if (wordStart >= maxEndTime - 0.005) return null;
                if (wordEnd > maxEndTime && wordEnd <= maxEndTime + 0.025) wordEnd = maxEndTime;
            }
            if (wordStart < prevWordEnd - 1e-9) return null;
            if (wordStart < prevWordEnd) wordStart = prevWordEnd;
            if (wordEnd <= wordStart || wordEnd > maxEndTime + 1e-9) return null;
            prevWordEnd = wordEnd;

            JsonObject token = new JsonObject();
            token.addProperty("Text", words.get(i));
            token.addProperty("StartTime", wordStart);
            token.addProperty("EndTime", wordEnd);
            token.addProperty("IsPartOfWord", false);
            tokens.add(token);
        }
        JsonObject vocal = new JsonObject();
        vocal.add("Syllables", tokens);
        vocal.add("StartTime", tokens.get(0).getAsJsonObject().get("StartTime"));
        vocal.add("EndTime", tokens.get(tokens.size() - 1).getAsJsonObject().get("EndTime"));
        return new AlignedLine(vocal, charCount, charLpSum, verifiedChars, strongLine);
    }

    static JsonObject match(List<String> expected, float[][] logits, double offset) {
        List<Word> spoken = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        int previous = -1, first = 0, last = 0;
        for (int t = 0; t <= logits.length; t++) {
            int label = 4;
            if (t < logits.length) {
                float[] scores = logits[t];
                if (scores.length != 32) return null;
                label = 0;
                for (int i = 0; i < scores.length; i++) {
                    if (!Float.isFinite(scores[i])) return null;
                    if (scores[i] > scores[label]) label = i;
                }
                if (label == 3) return null;
            }
            if (label == 4 && !word.isEmpty()) {
                spoken.add(new Word(word.toString(), first, last + 1));
                word.setLength(0);
            } else if (label >= 5) {
                if (word.isEmpty()) first = t;
                if (label != previous) word.append(ALPHABET.charAt(label - 5));
                last = t;
            }
            previous = label;
        }
        int match = -1;
        for (int start = 0; start <= spoken.size() - expected.size(); start++) {
            boolean equal = true;
            for (int i = 0; i < expected.size(); i++) {
                String clean = modelWord(expected.get(i));
                if (!clean.equals(spoken.get(start + i).text())) { equal = false; break; }
            }
            if (equal) {
                if (match != -1) return null;
                match = start;
            }
        }
        if (match < 0 || expected.isEmpty()) return null;
        JsonArray tokens = new JsonArray();
        for (int i = 0; i < expected.size(); i++) {
            Word observed = spoken.get(match + i);
            JsonObject token = new JsonObject();
            token.addProperty("Text", expected.get(i));
            token.addProperty("StartTime", offset + observed.from() * 0.020);
            token.addProperty("EndTime", offset + observed.to() * 0.020);
            token.addProperty("IsPartOfWord", false);
            tokens.add(token);
        }
        JsonObject vocal = new JsonObject();
        vocal.add("Syllables", tokens);
        vocal.add("StartTime", tokens.get(0).getAsJsonObject().get("StartTime"));
        vocal.add("EndTime", tokens.get(tokens.size() - 1).getAsJsonObject().get("EndTime"));
        return vocal;
    }
}
