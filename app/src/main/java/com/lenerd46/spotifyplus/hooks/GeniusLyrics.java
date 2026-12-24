package com.lenerd46.spotifyplus.hooks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.gson.JsonObject;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.SpotifyTrack;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Native Song Meaning & Community Annotations sheet for Beautiful Lyrics.
 *
 * <p>Uses {@link GeniusMeaningClient} with the user's opt-in preference and encrypted Client
 * Access Token from {@link ExternalLyricsCredentialStore}. Cancels in-flight requests cleanly
 * on track change or sheet dismissal, provides manual Genius song ID/URL correction, enforces
 * strict "Community annotations" labeling (never "verified"), and always offers an
 * "Open on Genius" webpage fallback link.</p>
 */
final class GeniusLyrics {
    private static final java.util.concurrent.Executor WORKER = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(4));

    private static final java.util.concurrent.atomic.AtomicInteger probes =
            new java.util.concurrent.atomic.AtomicInteger();

    private GeniusLyrics() {}

    static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current) {
        return show(activity, track, current, null, null);
    }

    static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current, String focusLine) {
        return show(activity, track, current, null, focusLine);
    }

    static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current,
                                    GeniusDialogSession.DebugTeardown debugTeardown) {
        return show(activity, track, current, debugTeardown, null);
    }

    private static GeniusDialogSession show(Activity activity, SpotifyTrack track, BooleanSupplier current,
                                            GeniusDialogSession.DebugTeardown debugTeardown, String focusLine) {
        GeniusDialogSession session = new GeniusDialogSession(() -> current.getAsBoolean()
                && !activity.isFinishing() && !activity.isDestroyed());
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) session.debugTeardown = debugTeardown;
        showInternal(activity, track, session, 0, null, focusLine);
        return session;
    }

    static GeniusDialogSession probe(Activity activity, SpotifyTrack track, BooleanSupplier owner, Runnable teardown) {
        if (!com.lenerd46.spotifyplus.BuildConfig.DEBUG) throw new IllegalStateException();
        GeniusDialogSession session = new GeniusDialogSession(() -> owner.getAsBoolean()
                && !activity.isFinishing() && !activity.isDestroyed());
        showInternal(activity, track, session, probes.incrementAndGet(), teardown, null);
        return session;
    }

    private static void showInternal(
            Activity activity,
            SpotifyTrack track,
            GeniusDialogSession session,
            int probe,
            Runnable teardown,
            String focusLine
    ) {
        if (activity == null || track == null || !session.getAsBoolean()) return;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE);
        ExternalLyricsCredentialStore.SHARED.ensurePrivateDirectory(activity);
        SharedPreferences authPrefs = ExternalLyricsCredentialStore.authPrefs(activity);

        boolean enabled = GeniusMeaningClient.isEnabled(prefs);
        boolean hasToken = ExternalLyricsCredentialStore.SHARED.hasGeniusToken(authPrefs);
        String savedOverride = GeniusMeaningClient.getManualOverride(prefs, track.uri);
        String fallbackUrl = GeniusMeaningClient.buildGeniusSearchUrl(track);

        if (!enabled) {
            present(session, "Story", new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(References.getString(R.string.ui_lyrics_genius_sheet_title))
                    .setMessage(References.getString(R.string.ui_lyrics_genius_disclosure)
                            + "\n\nGenius lookups are currently disabled in Spotify Plus Settings → Beautiful Lyrics."
                            + (hasToken ? "" : "\n\nAdd a Genius Client Access Token in Spotify Plus Settings, or open this song on Genius directly."))
                    .setNeutralButton(References.getString(R.string.ui_lyrics_genius_open_web), (d, w) -> {
                        if (session.getAsBoolean()) openUrl(activity, fallbackUrl);
                    })
                    .setPositiveButton("Enable & load", (d, w) -> {
                        if (!session.getAsBoolean()) return;
                        prefs.edit().putBoolean(GeniusMeaningClient.PREF_ENABLED, true).apply();
                        if (ExternalLyricsCredentialStore.SHARED.hasGeniusToken(authPrefs)) {
                            loadMeaningAsync(activity, track, session, savedOverride, false, probe, teardown, focusLine);
                        } else {
                            presentSheet(activity, track, session,
                                    GeniusMeaningClient.SHARED.getMeaning(track,
                                            GeniusMeaningClient.Options.builder()
                                                    .enabled(true)
                                                    .token("")
                                                    .manualInput(savedOverride)
                                                    .cancelHandle(session.cancelHandle())
                                                    .build()),
                                    savedOverride, focusLine);
                        }
                    })
                    .setNegativeButton("Close", null));
            return;
        }

        if (!hasToken) {
            GeniusMeaningClient.MeaningResult unconfigured = GeniusMeaningClient.SHARED.getMeaning(
                    track,
                    GeniusMeaningClient.Options.builder()
                            .enabled(true)
                            .token("")
                            .manualInput(savedOverride)
                            .cancelHandle(session.cancelHandle())
                            .build());
            presentSheet(activity, track, session, unconfigured, savedOverride, focusLine);
            return;
        }

        loadMeaningAsync(activity, track, session, savedOverride, false, probe, teardown, focusLine);
    }

    private static void loadMeaningAsync(
            Activity activity,
            SpotifyTrack track,
            GeniusDialogSession session,
            String manualOverride,
            boolean forceRefresh,
            int probe,
            Runnable teardown,
            String focusLine
    ) {
        if (!session.getAsBoolean() || activity.isFinishing() || activity.isDestroyed()) return;

        AlertDialog progress = present(session, "", new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(References.getString(R.string.ui_lyrics_genius_sheet_title))
                .setMessage("Loading song story and community annotations…")
                .setNegativeButton("Cancel", (d, w) -> session.close()));

        progress.setOnCancelListener(d -> session.close());

        try {
            WORKER.execute(() -> {
                if (!session.getAsBoolean()) return;
                GeniusMeaningClient.Options opts = GeniusMeaningClient.optionsFromContext(
                        activity, manualOverride, forceRefresh, session.cancelHandle());
                GeniusMeaningClient.MeaningResult result = GeniusMeaningClient.SHARED.getMeaning(track, opts);

                Runnable deliver = () -> {
                    if (probe != 0) {
                        android.util.Log.i("PlusLyricsQA", "lookup=" + probe
                                + " delivery current=" + session.getAsBoolean()
                                + " showing=" + progress.isShowing());
                    }
                    if (!progress.isShowing()) return;
                    progress.dismiss();
                    if (!session.getAsBoolean() || activity.isFinishing() || activity.isDestroyed()) return;
                    if (result.status() == GeniusMeaningClient.Status.CANCELLED) return;
                    presentSheet(activity, track, session, result, manualOverride, focusLine);
                };

                activity.runOnUiThread(() -> {
                    if (probe == 0) {
                        deliver.run();
                        return;
                    }
                    android.util.Log.i("PlusLyricsQA", "lookup=" + probe + " ready ok=" + result.ok());
                    if (!progressActive(progress, session)) return;
                    progress.setMessage(teardown == null
                            ? "Result held for 15 seconds. Switch tracks now."
                            : "Closing lyrics with this dialog open…");
                    android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                    if (teardown != null) {
                        main.postDelayed(() -> {
                            if (!progressActive(progress, session)) return;
                            teardown.run();
                            android.util.Log.i("PlusLyricsQA", "lookup=" + probe + " teardown showing=" + progress.isShowing());
                        }, 1500);
                    }
                    main.postDelayed(deliver, teardown == null ? 15000 : 3500);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            progress.dismiss();
            Toast.makeText(activity, "Genius is busy. Try again shortly.", Toast.LENGTH_SHORT).show();
        }
    }

    private static void presentSheet(
            Activity activity,
            SpotifyTrack track,
            GeniusDialogSession session,
            GeniusMeaningClient.MeaningResult result,
            String activeOverride,
            String focusLine
    ) {
        if (!session.getAsBoolean() || activity.isFinishing() || activity.isDestroyed()) return;
        SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE);
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(18f * density);
        int gap = Math.round(10f * density);
        int smallGap = Math.round(6f * density);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, gap, pad, pad);
        scroll.addView(root);

        // Track & match header
        String displayTitle = result.song() != null && !result.song().title().isEmpty()
                ? result.song().title()
                : (track.title == null ? "" : track.title);
        String displayArtist = result.song() != null && !result.song().primaryArtist().isEmpty()
                ? result.song().primaryArtist()
                : (track.artist == null ? "" : track.artist);
        TextView heading = makeText(activity, displayTitle, 17f, true, Color.WHITE);
        root.addView(heading);

        StringBuilder meta = new StringBuilder(displayArtist);
        if (result.ok()) {
            if ("manual".equals(result.matchSource())) {
                meta.append(" · Manual Genius override");
            } else {
                meta.append(" · Match confidence ").append(Math.round(result.confidence() * 100)).append("%");
            }
            if (result.fromCache()) meta.append(" · Cached");
        }
        TextView sub = makeText(activity, meta.toString(), 13f, false, 0xCCFFFFFF);
        sub.setPadding(0, smallGap / 2, 0, gap);
        root.addView(sub);

        if (focusLine != null && !focusLine.isBlank()) {
            TextView focusView = makeText(activity, "Selected lyric: “" + focusLine.trim() + "”", 13f, true, 0xFFE6F4EA);
            focusView.setPadding(0, 0, 0, gap);
            root.addView(focusView);
        }

        if (result.ok()) {
            // Song Story
            TextView storyHeader = makeText(activity, "Song Story", 15f, true, Color.WHITE);
            storyHeader.setPadding(0, smallGap, 0, smallGap / 2);
            root.addView(storyHeader);

            String storyBody = result.story().isEmpty()
                    ? "No song story available on Genius for this track."
                    : result.story();
            TextView storyView = makeText(activity, storyBody, 14f, false, 0xE6FFFFFF);
            storyView.setPadding(0, 0, 0, gap);
            root.addView(storyView);

            // Community Annotations (strictly labeled "Community annotations", never "verified")
            List<GeniusMeaningClient.Annotation> anns = orderAnnotationsForFocusLine(result.annotations(), focusLine);
            TextView annHeader = makeText(activity,
                    GeniusMeaningClient.COMMUNITY_ANNOTATIONS_LABEL + " (" + anns.size() + ")",
                    15f, true, Color.WHITE);
            annHeader.setPadding(0, smallGap, 0, smallGap);
            root.addView(annHeader);

            if (anns.isEmpty()) {
                TextView emptyAnn = makeText(activity,
                        "No community annotations available for this track.", 13f, false, 0xB8FFFFFF);
                emptyAnn.setPadding(0, 0, 0, gap);
                root.addView(emptyAnn);
            } else {
                for (GeniusMeaningClient.Annotation ann : anns) {
                    LinearLayout card = new LinearLayout(activity);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackgroundColor(0x1FFFFFFF);
                    card.setPadding(gap, gap, gap, gap);
                    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    cardLp.bottomMargin = smallGap;
                    if (!ann.fragment().isEmpty()) {
                        TextView frag = makeText(activity, "“" + ann.fragment() + "”", 13f, true, Color.WHITE);
                        frag.setPadding(0, 0, 0, smallGap / 2);
                        card.addView(frag);
                    }
                    TextView body = makeText(activity, ann.body(), 13f, false, 0xE6FFFFFF);
                    card.addView(body);

                    StringBuilder footer = new StringBuilder(GeniusMeaningClient.COMMUNITY_ANNOTATIONS_LABEL);
                    footer.append(" · Votes: ").append(ann.votes());
                    if (!ann.authors().isEmpty()) {
                        footer.append(" · ").append(TextUtils.join(", ", ann.authors()));
                    }
                    TextView annMeta = makeText(activity, footer.toString(), 11.5f, false, 0xA8FFFFFF);
                    annMeta.setPadding(0, smallGap / 2, 0, 0);
                    card.addView(annMeta);
                    root.addView(card, cardLp);
                }
            }

            if (!result.message().isEmpty()) {
                TextView notice = makeText(activity, result.message(), 12.5f, false, 0xCCFFFFFF);
                notice.setPadding(0, smallGap / 2, 0, gap);
                root.addView(notice);
            }
        } else {
            TextView errView = makeText(activity, result.message(), 14f, false, 0xE6FFFFFF);
            errView.setPadding(0, smallGap, 0, gap);
            root.addView(errView);

            if (!result.candidates().isEmpty()) {
                TextView candHeader = makeText(activity,
                        "Candidate Genius IDs (paste below to override):", 13f, true, Color.WHITE);
                candHeader.setPadding(0, smallGap / 2, 0, smallGap / 2);
                root.addView(candHeader);
                for (GeniusMeaningClient.MatchCandidate cand : result.candidates()) {
                    TextView row = makeText(activity,
                            "#" + cand.id() + " · " + cand.title() + " — " + cand.primaryArtist(),
                            12.5f, false, 0xCCFFFFFF);
                    row.setPadding(0, 0, 0, smallGap / 2);
                    root.addView(row);
                }
            }
        }

        // Manual Genius song ID / URL correction section
        TextView overrideLabel = makeText(activity,
                "Manual Genius song ID or https://genius.com/ URL", 13f, true, Color.WHITE);
        overrideLabel.setPadding(0, gap, 0, smallGap / 2);
        root.addView(overrideLabel);

        EditText overrideInput = new EditText(activity);
        overrideInput.setSingleLine(true);
        overrideInput.setHint("e.g. 378195 or https://genius.com/songs/378195");
        overrideInput.setTextColor(Color.WHITE);
        overrideInput.setHintTextColor(0x88FFFFFF);
        if (activeOverride != null && !activeOverride.isEmpty()) {
            overrideInput.setText(activeOverride);
        }
        root.addView(overrideInput);

        LinearLayout overrideActions = new LinearLayout(activity);
        overrideActions.setOrientation(LinearLayout.HORIZONTAL);
        Button applyOverrideBtn = new Button(activity);
        applyOverrideBtn.setAllCaps(false);
        applyOverrideBtn.setText("Apply match");
        overrideActions.addView(applyOverrideBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button resetOverrideBtn = new Button(activity);
        resetOverrideBtn.setAllCaps(false);
        resetOverrideBtn.setText("Auto match");
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        resetLp.setMarginStart(smallGap);
        overrideActions.addView(resetOverrideBtn, resetLp);
        root.addView(overrideActions);

        // Attribution footer
        TextView attribution = makeText(activity,
                result.attribution().isEmpty() ? GeniusMeaningClient.ATTRIBUTION : result.attribution(),
                12f, false, 0xA8FFFFFF);
        attribution.setPadding(0, gap, 0, 0);
        root.addView(attribution);

        String fallbackUrl = result.fallbackUrl().isEmpty()
                ? GeniusMeaningClient.buildGeniusSearchUrl(track)
                : result.fallbackUrl();

        AlertDialog dialog = present(session, "Story",
                new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(References.getString(R.string.ui_lyrics_genius_sheet_title))
                        .setView(scroll)
                        .setPositiveButton(References.getString(R.string.ui_lyrics_genius_open_web), (d, w) -> {
                            if (session.getAsBoolean()) openUrl(activity, fallbackUrl);
                        })
                        .setNegativeButton("Close", (d, w) -> session.close()));

        applyOverrideBtn.setOnClickListener(v -> {
            if (!session.getAsBoolean()) { dialog.dismiss(); return; }
            String raw = String.valueOf(overrideInput.getText()).trim();
            GeniusMeaningClient.ManualInput parsed = GeniusMeaningClient.parseManualInput(raw);
            if (!parsed.valid()) {
                overrideInput.setError(parsed.error());
                return;
            }
            GeniusMeaningClient.setManualOverride(prefs, track.uri, raw);
            dialog.dismiss();
            loadMeaningAsync(activity, track, session, raw, true, 0, null, focusLine);
        });

        resetOverrideBtn.setOnClickListener(v -> {
            if (!session.getAsBoolean()) { dialog.dismiss(); return; }
            GeniusMeaningClient.clearManualOverride(prefs, track.uri);
            dialog.dismiss();
            loadMeaningAsync(activity, track, session, "", true, 0, null, focusLine);
        });
    }

    private static List<GeniusMeaningClient.Annotation> orderAnnotationsForFocusLine(
            List<GeniusMeaningClient.Annotation> annotations,
            String focusLine
    ) {
        if (annotations == null || annotations.isEmpty() || focusLine == null || focusLine.isBlank()) {
            return annotations == null ? List.of() : annotations;
        }
        String needle = focusLine.trim().toLowerCase(Locale.ROOT);
        java.util.List<GeniusMeaningClient.Annotation> matched = new java.util.ArrayList<>();
        java.util.List<GeniusMeaningClient.Annotation> rest = new java.util.ArrayList<>();
        for (GeniusMeaningClient.Annotation ann : annotations) {
            String frag = ann.fragment().toLowerCase(Locale.ROOT);
            if (!frag.isEmpty() && (frag.contains(needle) || needle.contains(frag))) {
                matched.add(ann);
            } else {
                rest.add(ann);
            }
        }
        if (matched.isEmpty()) return annotations;
        matched.addAll(rest);
        return matched;
    }

    private static TextView makeText(Activity activity, String text, float sp, boolean bold, int color) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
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

    private static void openUrl(Activity activity, String rawUrl) {
        String safe = GeniusMeaningClient.sanitizeGeniusUrl(rawUrl);
        if (safe.isEmpty()) safe = GeniusMeaningClient.WEB_BASE_URL + "/";
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(safe)));
        } catch (android.content.ActivityNotFoundException missing) {
            Toast.makeText(activity, "No browser available", Toast.LENGTH_SHORT).show();
        }
    }

    // Legacy helpers retained for existing Phase5LyricsTest compatibility.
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

    record Annotation(int votes, String text) {}
}
