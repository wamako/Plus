package com.lenerd46.spotifyplus.hooks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.Toast;
import com.google.gson.JsonObject;
import com.lenerd46.spotifyplus.SpotifyTrack;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/** On-demand reads of Genius's public web endpoints, independently of lyrics provider preferences. */
final class GeniusLyrics {
    private static final HttpUrl BASE = HttpUrl.get("https://genius.com/api/");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false)
            .callTimeout(4, TimeUnit.SECONDS).build();
    private static final java.util.concurrent.Executor WORKER = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(2));
    private static long retryAfter;

    private GeniusLyrics() {}

    static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current) {
        return show(activity, track, current, null);
    }

    static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current,
                                    GeniusDialogSession.DebugTeardown debugTeardown) {
        GeniusDialogSession session = new GeniusDialogSession(() -> current.getAsBoolean()
                && !activity.isFinishing() && !activity.isDestroyed());
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) session.debugTeardown = debugTeardown;
        show(activity, track, session);
        return session;
    }

    private static void show(Activity activity, SpotifyTrack track, GeniusDialogSession current) {
        show(activity, track, current, 0, null);
    }

    private static final java.util.concurrent.atomic.AtomicInteger probes = new java.util.concurrent.atomic.AtomicInteger();

    static GeniusDialogSession probe(Activity activity, SpotifyTrack track, BooleanSupplier owner, Runnable teardown) {
        if (!com.lenerd46.spotifyplus.BuildConfig.DEBUG) throw new IllegalStateException();
        GeniusDialogSession session = new GeniusDialogSession(() -> owner.getAsBoolean()
                && !activity.isFinishing() && !activity.isDestroyed());
        show(activity, track, session, probes.incrementAndGet(), teardown);
        return session;
    }

    private static void show(Activity activity, SpotifyTrack track, GeniusDialogSession current, int probe, Runnable teardown) {
        var prefs = activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE);
        String key = "lyrics_genius_song_" + track.uri;
        Runnable load = () -> {
            if (!current.getAsBoolean() || activity.isFinishing() || activity.isDestroyed()) return;
            long override = prefs.getLong(key, 0);
            AlertDialog progress = present(current, new AlertDialog.Builder(activity)
                    .setTitle("Genius song story").setMessage("Loading story and community annotations…")
                    .setNegativeButton("Cancel", null));
            try {
                WORKER.execute(() -> {
                    Story story = null;
                    String error = "No unique title and artist match. You can choose the Genius song manually.";
                    try {
                        long id = override != 0 ? override : exactSong(get(BASE.newBuilder().addPathSegments("search/song")
                                .addQueryParameter("q", track.title + " " + track.artist).build()), track.title, track.artist);
                        if (id != 0 && progressActive(progress, current)) story = load(id);
                    } catch (IOException | RuntimeException unavailable) {
                        error = "Genius is temporarily unavailable. Try again or open Genius in your browser.";
                    }
                    Story result = story;
                    String message = error;
                    Runnable deliver = () -> {
                        if (probe != 0) android.util.Log.i("PlusLyricsQA", "lookup=" + probe
                                + " delivery current=" + current.getAsBoolean() + " showing=" + progress.isShowing());
                        if (!progress.isShowing()) return;
                        progress.dismiss();
                        if (!current.getAsBoolean() || activity.isFinishing()) return;
                        present(current, "Story", new AlertDialog.Builder(activity).setTitle("Song story and annotations · Genius")
                                .setMessage(result == null ? message : result.text())
                                .setNegativeButton("Close", null)
                                .setNeutralButton("Find another song", (dialog, which) -> searchSongs(activity, track, key, current))
                                .setPositiveButton("Open Genius", (dialog, which) -> {
                                    if (current.getAsBoolean()) open(activity, result == null
                                            ? Uri.parse("https://genius.com/search").buildUpon()
                                            .appendQueryParameter("q", track.title + " " + track.artist).build()
                                            : Uri.parse("https://genius.com/songs/" + result.id()));
                                }));
                    };
                    activity.runOnUiThread(() -> {
                        if (probe == 0) {
                            deliver.run();
                            return;
                        }
                        android.util.Log.i("PlusLyricsQA", "lookup=" + probe + " ready story=" + (result != null));
                        if (!progressActive(progress, current)) return;
                        progress.setMessage(teardown == null ? "Result held for 15 seconds. Switch tracks now."
                                : "Closing lyrics with this dialog open…");
                        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                        if (teardown != null) main.postDelayed(() -> {
                            if (!progressActive(progress, current)) return;
                            teardown.run();
                            android.util.Log.i("PlusLyricsQA", "lookup=" + probe + " teardown showing=" + progress.isShowing());
                        }, 1500);
                        main.postDelayed(deliver, teardown == null ? 15000 : 3500);
                    });
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                progress.dismiss();
                Toast.makeText(activity, "Genius is busy. Try again shortly.", Toast.LENGTH_SHORT).show();
            }
        };
        if (prefs.getBoolean("lyrics_genius_enabled", false)) {
            load.run();
            return;
        }
        present(current, new AlertDialog.Builder(activity).setTitle("Enable Genius lookups?")
                .setMessage("Opening Song story sends this song’s title and artist, or a manually chosen Genius song ID, to Genius.")
                .setPositiveButton("Enable and load", (dialog, which) -> {
                    if (!current.getAsBoolean()) return;
                    prefs.edit().putBoolean("lyrics_genius_enabled", true).apply();
                    load.run();
                }).setNegativeButton("Cancel", null));
    }

    private static AlertDialog present(GeniusDialogSession session, AlertDialog.Builder builder) {
        return present(session, "", builder);
    }

    private static AlertDialog present(GeniusDialogSession session, String stage, AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        Runnable dismiss = dialog::dismiss;
        dialog.setOnDismissListener(ignored -> session.forget(dismiss));
        if (session.getAsBoolean()) {
            dialog.show();
            session.track(dismiss);
            var probe = session.debugTeardown;
            if (com.lenerd46.spotifyplus.BuildConfig.DEBUG && probe != null && probe.title().equals(stage)) {
                session.debugTeardown = null;
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    if (!progressActive(dialog, session)) return;
                    android.util.Log.i("PlusLyricsQA", "modal ready " + probe.title());
                    probe.close().run();
                    android.util.Log.i("PlusLyricsQA", "modal teardown showing=" + dialog.isShowing()
                            + " current=" + session.getAsBoolean());
                }, 1500);
            }
        }
        return dialog;
    }

    private static boolean progressActive(AlertDialog dialog, BooleanSupplier current) {
        return dialog.isShowing() && current.getAsBoolean();
    }

    private static void searchSongs(Activity activity, SpotifyTrack track, String key, GeniusDialogSession current) {
        EditText query = new EditText(activity);
        query.setSingleLine(true);
        query.setText(track.title + " " + track.artist);
        present(current, "Search", new AlertDialog.Builder(activity).setTitle("Search Genius")
                .setMessage("Search by title and artist, then choose the matching song.")
                .setView(query).setNegativeButton("Cancel", null)
                .setNeutralButton("Enter song ID", (d, w) -> chooseSong(activity, key, current))
                .setPositiveButton("Search", (d, w) -> {
                    String text = query.getText().toString().strip();
                    if (text.isEmpty() || !current.getAsBoolean()) return;
                    try {
                        WORKER.execute(() -> {
                            java.util.List<Long> ids = new java.util.ArrayList<>();
                            java.util.List<String> labels = new java.util.ArrayList<>();
                            try {
                                JsonObject response = get(BASE.newBuilder().addPathSegments("search/song")
                                        .addQueryParameter("q", text).build());
                                for (var section : WordTimedLyrics.array(response.get("sections"))) {
                                    var group = WordTimedLyrics.object(section);
                                    if (group == null) continue;
                                    for (var hit : WordTimedLyrics.array(group.get("hits"))) {
                                        var row = WordTimedLyrics.object(hit);
                                        var song = row == null ? null : WordTimedLyrics.object(row.get("result"));
                                        long id = song == null ? 0 : songId(song, "id");
                                        String label = WordTimedLyrics.string(song, "full_title");
                                        if (id > 0 && !label.isBlank() && !ids.contains(id) && ids.size() < 20) {
                                            ids.add(id); labels.add(label);
                                        }
                                    }
                                }
                            } catch (IOException | RuntimeException ignored) { }
                            activity.runOnUiThread(() -> {
                                if (!current.getAsBoolean() || activity.isFinishing() || activity.isDestroyed()) return;
                                if (ids.isEmpty()) {
                                    Toast.makeText(activity, "No results or Genius is unavailable. Try again.", Toast.LENGTH_LONG).show();
                                    return;
                                }
                                present(current, new AlertDialog.Builder(activity).setTitle("Choose a Genius song")
                                        .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                                            if (!current.getAsBoolean()) return;
                                            activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE)
                                                    .edit().putLong(key, ids.get(which)).apply();
                                            show(activity, track, current);
                                        }).setNegativeButton("Cancel", null));
                            });
                        });
                    } catch (java.util.concurrent.RejectedExecutionException busy) {
                        Toast.makeText(activity, "Genius is busy. Try again shortly.", Toast.LENGTH_SHORT).show();
                    }
                }));
    }

    private static void chooseSong(Activity activity, String key, GeniusDialogSession current) {
        var prefs = activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE);
        EditText field = new EditText(activity);
        field.setHint("Numeric Genius song ID");
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        long existing = prefs.getLong(key, 0);
        if (existing > 0) field.setText(Long.toString(existing));
        AlertDialog dialog = present(current, "Override", new AlertDialog.Builder(activity).setTitle("Genius song override")
                .setMessage("Choose an ID from Genius, then reopen Song story to review the match.")
                .setView(field).setNegativeButton("Cancel", null)
                .setNeutralButton("Use automatic match", (d, w) -> {
                    if (current.getAsBoolean()) prefs.edit().remove(key).apply();
                }).setPositiveButton("Save", null));
        if (!dialog.isShowing()) return;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!current.getAsBoolean()) { dialog.dismiss(); return; }
            try {
                long id = Long.parseLong(field.getText().toString().strip());
                if (id <= 0 || id > Integer.MAX_VALUE) throw new IllegalArgumentException();
                prefs.edit().putLong(key, id).apply();
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) {
                field.setError("Enter a valid Genius song ID");
            }
        });
    }

    private static void open(Activity activity, Uri uri) {
        try { activity.startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
        catch (android.content.ActivityNotFoundException missing) {
            Toast.makeText(activity, "No browser available", Toast.LENGTH_SHORT).show();
        }
    }

    static long exactSong(JsonObject response, String title, String artist) {
        long match = 0;
        if (title == null || artist == null || title.isBlank() || artist.isBlank()) return 0;
        for (var section : WordTimedLyrics.array(response.get("sections"))) {
            var group = WordTimedLyrics.object(section);
            if (group == null) continue;
            for (var hit : WordTimedLyrics.array(group.get("hits"))) {
                var item = WordTimedLyrics.object(hit);
                var song = item == null ? null : WordTimedLyrics.object(item.get("result"));
                if (song == null) continue;
                var primary = WordTimedLyrics.object(song.get("primary_artist"));
                if (!WordTimedLyrics.normalize(title).equals(WordTimedLyrics.normalize(WordTimedLyrics.string(song, "title")))
                        || !WordTimedLyrics.normalize(artist).equals(WordTimedLyrics.normalize(WordTimedLyrics.string(primary, "name")))) continue;
                long id = songId(song, "id");
                if (id <= 0) continue;
                if (match > 0 && match != id) return 0;
                match = id;
            }
        }
        return match;
    }

    private static Story load(long id) throws IOException {
        var response = get(BASE.newBuilder().addPathSegment("songs").addPathSegment(Long.toString(id))
                .addQueryParameter("text_format", "plain").build());
        var song = WordTimedLyrics.object(response.get("song"));
        if (song == null || songId(song, "id") != id) throw new IOException("Song mismatch");
        String title = WordTimedLyrics.string(song, "full_title");
        String story = plain(song, "description", 2000);
        StringBuilder text = new StringBuilder(title).append("\n\n").append(story.isEmpty() || "?".equals(story)
                ? "Genius has no story for this song." : story);
        try {
            var referents = get(BASE.newBuilder().addPathSegment("referents").addQueryParameter("song_id", Long.toString(id))
                    .addQueryParameter("text_format", "plain").addQueryParameter("per_page", "50").build());
            var notes = annotations(referents, id);
            if (notes.isEmpty()) text.append("\n\nGenius has no matching community annotations.");
            notes.entrySet().stream().limit(12).forEach(note -> text.append("\n\n").append(note.getKey())
                    .append("\n").append(note.getValue().text()));
        } catch (IOException | RuntimeException unavailable) {
            text.append("\n\nCommunity annotations are temporarily unavailable.");
        }
        return new Story(id, text.toString());
    }

    static Map<String, Annotation> annotations(JsonObject response, long id) {
        Map<String, Annotation> notes = new LinkedHashMap<>();
        for (var row : WordTimedLyrics.array(response.get("referents"))) {
            var referent = WordTimedLyrics.object(row);
            if (referent == null || songId(referent, "song_id") != id) continue;
            String fragment = WordTimedLyrics.string(referent, "fragment").strip();
            if (fragment.isEmpty() || fragment.length() > 400) continue;
            for (var item : WordTimedLyrics.array(referent.get("annotations"))) {
                var annotation = WordTimedLyrics.object(item);
                if (annotation == null || !annotation.has("votes_total")
                        || !annotation.get("votes_total").isJsonPrimitive()
                        || !annotation.getAsJsonPrimitive("votes_total").isNumber()) continue;
                int votes = annotation.get("votes_total").getAsInt();
                String text = plain(annotation, "body", 900);
                if (votes < 0 || text.isEmpty() || "?".equals(text)) continue;
                notes.merge(fragment, new Annotation(votes, text), (a, b) -> a.votes() >= b.votes() ? a : b);
            }
        }
        return notes;
    }

    private static long songId(JsonObject value, String field) {
        try { return Long.parseLong(value.get(field).getAsString()); }
        catch (RuntimeException invalid) { return 0; }
    }

    private static String plain(JsonObject object, String key, int max) {
        String text = WordTimedLyrics.string(WordTimedLyrics.object(object.get(key)), "plain").strip();
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }

    private static JsonObject get(HttpUrl url) throws IOException {
        if (android.os.SystemClock.elapsedRealtime() < retryAfter) throw new IOException("Rate limited");
        Request request = new Request.Builder().url(url).header("User-Agent", "Spotify Plus Lyrics").build();
        try (var response = CLIENT.newCall(request).execute()) {
            if (response.code() == 429) retryAfter = android.os.SystemClock.elapsedRealtime() + 60_000;
            if (!response.isSuccessful()) throw new IOException("Genius unavailable");
            var document = WordTimedLyrics.readJson(response);
            var payload = document == null ? null : WordTimedLyrics.object(document.get("response"));
            if (payload == null) throw new IOException("Missing response");
            return payload;
        }
    }

    record Annotation(int votes, String text) {}
    private record Story(long id, String text) {}
}
