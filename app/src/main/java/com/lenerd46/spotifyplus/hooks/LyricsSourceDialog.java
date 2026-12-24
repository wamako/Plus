package com.lenerd46.spotifyplus.hooks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static com.lenerd46.spotifyplus.hooks.WordTimedLyrics.*;

/** Shared by the embedded view and the API-2 lyrics options action. */
final class LyricsSourceDialog {
    private static final String FILE_MENU = "Manage lyric file…";
    private static final String GENIUS_MENU = "Song meaning & annotations (Genius)…";
    private final Activity activity;
    private final String id;
    private final SharedPreferences prefs;
    private final BooleanSupplier current;
    private final Runnable changed;
    private final long opened = revision();
    private final List<LyricsVersions.Version> externalVersions = new ArrayList<>();

    private LyricsSourceDialog(Activity activity, String id, BooleanSupplier current, Runnable changed) {
        this.activity = activity;
        this.id = id;
        this.current = current;
        this.changed = changed;
        prefs = activity.getSharedPreferences("SpotifyPlus", Activity.MODE_PRIVATE);
    }

    private boolean valid() {
        if (activity.isFinishing() || activity.isDestroyed() || opened != revision()) return false;
        try { return current.getAsBoolean(); }
        catch (RuntimeException unavailable) { return false; }
    }

    static void show(Activity activity, String id, BooleanSupplier current, Runnable changed) {
        new LyricsSourceDialog(activity, id, current, changed).choose();
    }

    private void choose() {
        if (!valid()) return;
        List<String> sources = new ArrayList<>(List.of(PREFERRED, ORIGINAL, LRCLIB, LYRICS_PLUS));
        if (prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false)) sources.add(EXTERNAL);
        if (LocalLyricsAlignment.saved(activity, id) != null) sources.add(LOCAL);
        if (ImportedLyrics.available(ImportedLyrics.files(activity), recording(id)) != null) sources.add(IMPORTED);
        sources.add(GENIUS_MENU);
        sources.add(FILE_MENU);
        var dialog = new AlertDialog.Builder(activity).setTitle("Lyrics source for this track")
                .setSingleChoiceItems(sources.toArray(new String[0]), sources.indexOf(selectedSource(prefs, id)),
                        (d, index) -> {
                            d.dismiss();
                            if (valid()) choose(sources.get(index));
                        })
                .setNeutralButton("Compare & correct", (d, w) -> compare())
                .setNegativeButton("Cancel", null).show();
        watch(dialog, null);
    }

    private void choose(String source) {
        if (GENIUS_MENU.equals(source)) {
            var rec = recording(id);
            if (rec != null && rec.track() != null) {
                GeniusLyrics.show(activity, rec.track(), this::valid);
            }
            return;
        }
        if (FILE_MENU.equals(source)) { manageFile(); return; }
        if (IMPORTED.equals(source)) {
            if (ImportedLyrics.available(ImportedLyrics.files(activity), recording(id)) == null || editing()) return;
            LyricsVersions.useImport(prefs, id, true);
            changed.run();
            return;
        }
        String consent = LRCLIB.equals(source) ? "lyrics_lrclib_enabled"
                : LYRICS_PLUS.equals(source) ? "lyrics_lyricsplus_enabled" : null;
        Runnable save = () -> {
            if (!valid()) return;
            var edit = LyricsVersions.choose(prefs, id, source);
            if (consent != null) edit.putBoolean(consent, true);
            edit.apply();
            changed.run();
        };
        if (consent == null || prefs.getBoolean(consent, false)) save.run();
        else watch(new AlertDialog.Builder(activity).setTitle("Enable " + source + "?")
                .setMessage("Lookup sends track title, artist, album and duration to " + source + ".")
                .setPositiveButton("Enable", (d, w) -> save.run()).setNegativeButton("Cancel", null).show(), null);
    }

    private boolean editing() {
        if (!BeautifulLyricsHook.isSyncingLyrics()
                && com.lenerd46.spotifyplus.beautifullyrics.sync.LyricsSyncStore.source(activity, id) == null) return false;
        Toast.makeText(activity, "Finish your Split Lyrics draft first.", Toast.LENGTH_LONG).show();
        return true;
    }

    private void storageLimit() {
        if (!valid()) return;
        var builder = new AlertDialog.Builder(activity);
        var input = new android.widget.EditText(builder.getContext());
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(ImportedLyrics.limitMiB(prefs)));
        input.setSelectAllOnFocus(true);
        String range = "Enter a whole number from 1 to " + ImportedLyrics.MAX_MIB + " MiB.";
        var dialog = builder.setTitle("Imported lyrics storage")
                .setMessage(range + " This counts saved lyric data across all tracks. Lowering the limit keeps every copy."
                        + " Above the limit, only replacements that use the same or less space are allowed.")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null).show();
        watch(dialog, null);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!valid()) { dialog.dismiss(); return; }
            int limit;
            try { limit = Integer.parseInt(input.getText().toString().strip()); }
            catch (NumberFormatException invalid) { limit = 0; }
            if (!ImportedLyrics.setLimitMiB(prefs, limit)) {
                input.setError(range);
                return;
            }
            dialog.dismiss();
            manageFile();
        });
    }

    private void manageFile() {
        var files = ImportedLyrics.files(activity);
        String previous = files.getString(id, null);
        var target = recording(id);
        boolean enabled = ImportedLyrics.eligible(target) && !LyricsVersions.instrumental(prefs, id);
        var menu = new AlertDialog.Builder(activity);
        var storage = new Button(menu.getContext());
        long used = ImportedLyrics.usedBytes(files);
        int limit = ImportedLyrics.limitMiB(prefs);
        String size = used < 1024 ? used + " B" : used < ImportedLyrics.MIB
                ? String.format(java.util.Locale.getDefault(), "%.1f KiB", used / 1024d)
                : String.format(java.util.Locale.getDefault(), "%.2f MiB", (double) used / ImportedLyrics.MIB);
        storage.setAllCaps(false);
        storage.setText("Storage limit · " + size + " used / " + limit + " MiB");
        menu.setTitle("Local lyric file").setView(storage)
                .setMessage("Choose a UTF-8 .lrc, .eslrc, .yrc or .ttml file up to 256 KiB. Plus stores one copy per track, "
                        + "outside Plus backups. Only translations in the file are used. The original file stays unchanged."
                        + (used > limit * ImportedLyrics.MIB ? "\n\nOver limit. Remove a copy or increase the limit to add more." : "")
                        + (enabled ? "" : "\n\nVerify track duration and undo any instrumental mark before importing."))
                .setNegativeButton("Cancel", null);
        if (enabled) menu.setPositiveButton(previous == null ? "Choose file" : "Replace file", (d, w) -> {
            if (!valid() || editing()) return;
            LyricsFilePicker.choose(activity, target, this::valid, candidate -> {
                String sample = candidate.version().preview();
                if (!valid()) return;
                if (sample.isEmpty()) {
                    Toast.makeText(activity, "This file has no previewable lyrics.", Toast.LENGTH_LONG).show();
                    return;
                }
                var track = target.track();
                String description = stringOrUnknown(track.title) + " · " + stringOrUnknown(track.artist)
                        + "\n" + stringOrUnknown(track.album) + " · " + target.duration() / 1000d + " s\n" + id;
                watch(new AlertDialog.Builder(activity).setTitle("Confirm this recording")
                        .setMessage(description + "\n\n" + sample
                                + "\n\nCheck the edition and timing. File metadata may be incomplete. "
                                + (previous == null ? "Save and use this copy?" : "Replace the saved copy and use this version?"))
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(previous == null ? "Save and use" : "Replace and use", (dialog, which) -> {
                            if (!valid() || editing()) return;
                            var now = recording(id);
                            var saved = ImportedLyrics.sameRecording(target, now)
                                    ? ImportedLyrics.save(files, prefs, now, candidate, previous)
                                    : ImportedLyrics.SaveResult.STALE;
                            if (saved == ImportedLyrics.SaveResult.FULL) {
                                Toast.makeText(activity, "Not enough lyric storage. Increase the limit or remove a copy.",
                                        Toast.LENGTH_LONG).show();
                                manageFile();
                                return;
                            }
                            if (saved == ImportedLyrics.SaveResult.STALE) {
                                Toast.makeText(activity, "Recording or file changed. No changes made.", Toast.LENGTH_LONG).show();
                                return;
                            }
                            LyricsVersions.useImport(prefs, id, true);
                            changed.run();
                        }).show(), null);
            });
        });
        if (previous != null || LyricsVersions.usingImport(prefs, id)) menu.setNeutralButton("Remove copy", (d, w) -> {
            if (!valid()) return;
            watch(new AlertDialog.Builder(activity).setTitle("Remove imported lyrics?")
                    .setMessage("Remove only the copy for this track. Keep the original file, corrections, offsets and local alignment.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Remove", (dialog, which) -> {
                        if (valid() && ImportedLyrics.remove(files, prefs, id, previous)) changed.run();
                    }).show(), null);
        });
        var dialog = menu.show();
        watch(dialog, null);
        storage.setOnClickListener(view -> {
            dialog.dismiss();
            storageLimit();
        });
    }

    private void watch(AlertDialog dialog, LyricsSession session) {
        var root = dialog.getWindow().getDecorView();
        Runnable guard = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                if (!valid()) dialog.dismiss();
                else root.postDelayed(this, 750);
            }
        };
        root.postDelayed(guard, 750);
        dialog.setOnDismissListener(d -> {
            root.removeCallbacks(guard);
            if (session != null) session.close();
        });
    }

    private List<LyricsVersions.Version> available() {
        var local = LocalLyricsAlignment.saved(activity, id);
        var versions = new ArrayList<>(versions(prefs, id, local == null ? null : local.toString()));
        var copy = ImportedLyrics.available(ImportedLyrics.files(activity), recording(id));
        if (copy != null) versions.add(0, copy.version());
        versions.addAll(externalVersions);
        return versions;
    }

    private void addExternal(ExternalLyricsProvider.LookupResult result, Recording recording) {
        var data = result.lyrics();
        if (result.status() != ExternalLyricsProvider.Status.HIT || data == null) return;
        var version = new LyricsVersions.Version(id, EXTERNAL, data.toString(),
                data.get("ExternalDurationMs").getAsLong() - recording.duration(),
                data.get("ExternalIdMatch").getAsBoolean());
        if (!externalVersions.contains(version)) externalVersions.add(version);
    }

    private static String stringOrUnknown(String value) {
        return value == null || value.isBlank() ? "Unknown" : value;
    }

    private void compare() {
        if (!valid()) return;
        var builder = new AlertDialog.Builder(activity);
        var context = builder.getContext();
        var scroll = new ScrollView(context);
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(context.getResources().getDisplayMetrics().density * 20);
        content.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(content);
        var info = new TextView(context);
        var recording = recording(id);
        String edition = recording == null ? id + "\n" : String.join(" · ",
                stringOrUnknown(recording.track().title), stringOrUnknown(recording.track().artist),
                stringOrUnknown(recording.track().album)) + "\n";
        info.setText(edition + "Current choice · " + selectedSource(prefs, id)
                + (LyricsVersions.pinned(prefs, id).isEmpty() ? "" : "\nPinned source · " + LyricsVersions.pinned(prefs, id))
                + "\nPreview only. Applying saves the source for this track. Versions may change when refreshed.");
        content.addView(info);
        var options = new RadioGroup(context);
        content.addView(options);
        var preview = new TextView(context);
        preview.setTextSize(16);
        preview.setPadding(0, pad / 2, 0, pad / 2);
        content.addView(preview);
        var status = new TextView(context);
        content.addView(status);
        var health = new TextView(context);
        health.setPadding(0, pad / 2, 0, pad / 2);
        content.addView(health);
        var check = new Button(context);
        check.setText("Check enabled sources");
        boolean lrc = prefs.getBoolean("lyrics_lrclib_enabled", false);
        boolean plus = prefs.getBoolean("lyrics_lyricsplus_enabled", false);
        boolean external = prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false);
        var alternatives = new LinearLayout(context);
        alternatives.setOrientation(LinearLayout.VERTICAL);
        content.addView(alternatives);
        if (!LyricsVersions.instrumental(prefs, id) && recording != null && recording.duration() > 0 && (lrc || plus || external)) {
            content.addView(check);
            var disclosure = new TextView(context);
            var enabled = new ArrayList<String>();
            if (lrc) enabled.add(LRCLIB);
            if (plus) enabled.add(LYRICS_PLUS);
            if (external) enabled.add(EXTERNAL);
            disclosure.setText("Check sends title, artist, album and duration to " + String.join(", ", enabled)
                    + " if needed." + (external ? " The external service also receives the Spotify ID and configured language." : ""));
            content.addView(disclosure);
        }

        var undo = new Button(context);
        boolean imported = LyricsVersions.usingImport(prefs, id);
        undo.setText(imported ? "Return to previous source" : "Undo source correction");
        if (imported || !LyricsVersions.pinned(prefs, id).isEmpty()) content.addView(undo);
        boolean marked = LyricsVersions.instrumental(prefs, id);
        var mark = new Button(context);
        mark.setText(marked ? "Undo instrumental mark" : "Mark instrumental for this track");
        content.addView(mark);
        var dialog = builder.setTitle("Compare lyric versions").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply source", null).show();
        var session = LyricsSession.open("compare:" + java.util.UUID.randomUUID(), id);
        watch(dialog, session);
        var apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        options.setOnCheckedChangeListener((group, checked) -> {
            apply.setEnabled(false);
            if (checked == android.view.View.NO_ID) return;
            if (!valid()) { dialog.dismiss(); return; }
            var candidate = (LyricsVersions.Version) group.findViewById(checked).getTag();
            String sample = candidate.preview();
            preview.setText(sample.isEmpty() ? "Cannot preview this version." : sample);
            apply.setEnabled(!sample.isEmpty());
        });
        Runnable populate = () -> {
            health.setText(providerHealth(prefs, recording));
            apply.setEnabled(false);
            options.clearCheck();
            options.removeAllViews();
            var candidates = available();
            preview.setText(candidates.isEmpty() ? "No versions available yet." : "Select a version to preview.");
            for (var candidate : candidates) {
                var choice = new RadioButton(context);
                choice.setId(android.view.View.generateViewId());
                String label = candidate.source();
                if (EXTERNAL.equals(label)) label += " · " + com.google.gson.JsonParser.parseString(candidate.raw())
                        .getAsJsonObject().get("ExternalVersionId").getAsString();
                choice.setText(label + " · " + candidate.evidence());
                choice.setTag(candidate);
                options.addView(choice);
            }
        };
        populate.run();
        check.setOnClickListener(v -> {
            if (!valid()) { dialog.dismiss(); return; }
            check.setEnabled(false);
            apply.setEnabled(false);
            externalVersions.clear();
            alternatives.removeAllViews();
            populate.run();
            status.setText("Checking enabled sources…");
            new Thread(() -> {
                String message;
                var externalResult = new java.util.concurrent.atomic.AtomicReference<ExternalLyricsProvider.LookupResult>();
                try { message = checkEnabled(prefs, recording, session, externalResult::set); }
                catch (CancellationException obsolete) { return; }
                catch (RuntimeException unavailable) { message = "Could not check sources. Try again."; }
                String outcome = message;
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || !valid()) return;
                    var result = externalResult.get();
                    if (result != null) {
                        addExternal(result, recording);
                        if (result.status() == ExternalLyricsProvider.Status.AMBIGUOUS
                                || result.status() == ExternalLyricsProvider.Status.HIT) {
                            for (var item : result.candidates()) {
                                if (item.versionId().equals(result.versionId()) && result.status() == ExternalLyricsProvider.Status.HIT) continue;
                                if (!ExternalLyricsProvider.matchesCandidate(item, recording)) continue;
                                var button = new Button(context);
                                String precision = switch (item.timingPrecision()) {
                                    case "word" -> "Word timing";
                                    case "line" -> "Line timing";
                                    case "plain" -> "Plain text";
                                    default -> "Timing unknown";
                                };
                                button.setText("Fetch preview · " + precision + " · " + item.versionId());
                                alternatives.addView(button);
                                button.setOnClickListener(clicked -> {
                                    if (!valid() || !check.isEnabled()) return;
                                    check.setEnabled(false);
                                    status.setText("Loading preview…");
                                    new Thread(() -> {
                                        try {
                                            var reply = ExternalLyricsProvider.SHARED.lookupVersion(prefs, recording.track(),
                                                    recording.duration(), prefs.getString("lyrics_translation_language", ""),
                                                    session, item.versionId());
                                            activity.runOnUiThread(() -> {
                                                if (!dialog.isShowing() || !valid()) return;
                                                check.setEnabled(true);
                                                addExternal(reply, recording);
                                                populate.run();
                                                status.setText(reply.status().userMessage(EXTERNAL));
                                            });
                                        } catch (CancellationException obsolete) { }
                                    }, "Plus-LyricsPreview").start();
                                });
                            }
                        }
                    }
                    populate.run();
                    status.setText(outcome.isEmpty() ? "Check complete." : outcome);
                    check.setEnabled(true);
                });
            }, "Plus-LyricsComparison").start();
        });
        apply.setOnClickListener(v -> {
            if (!valid()) { dialog.dismiss(); return; }
            RadioButton selected = options.findViewById(options.getCheckedRadioButtonId());
            if (selected != null && IMPORTED.equals(((LyricsVersions.Version) selected.getTag()).source()) && editing()) return;
            if (selected == null || !LyricsVersions.apply(prefs, id,
                    (LyricsVersions.Version) selected.getTag(), available())) {
                Toast.makeText(activity, "Versions changed. Preview again.", Toast.LENGTH_SHORT).show();
                populate.run();
                return;
            }
            dialog.dismiss();
            changed.run();
        });
        undo.setOnClickListener(v -> {
            dialog.dismiss();
            if (!valid()) return;
            LyricsVersions.undo(prefs, id);
            changed.run();
        });
        mark.setOnClickListener(v -> {
            dialog.dismiss();
            if (!valid()) return;
            LyricsVersions.mark(prefs, id, !marked);
            changed.run();
        });
    }
}
