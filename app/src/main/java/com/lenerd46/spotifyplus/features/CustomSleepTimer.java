package com.lenerd46.spotifyplus.features;

import android.app.*;
import android.content.*;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.api2.Api2Runtime;
import de.robv.android.xposed.*;
import org.json.*;
import java.util.*;

/** Custom timers use Spotify's own media session and survive screen-off during playback. */
public final class CustomSleepTimer {
    private static volatile Handler main;
    private static final SleepTimerState state = new SleepTimerState();
    private static final TrackCountSleepTimer trackState = new TrackCountSleepTimer();
    private static final TrackCountSleepTimer.Coordinator coordinator =
            new TrackCountSleepTimer.Coordinator(state, trackState);
    private static volatile MediaController controller;
    private static AlarmManager alarms;
    private static AlarmManager.OnAlarmListener alarm;
    private static Runnable fallback;
    private static SharedPreferences preferences;
    private static boolean initialized;

    private CustomSleepTimer() {}

    private static Handler mainHandler() {
        Handler h = main;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            main = h;
        }
        return h;
    }

    public static void initialize(Context context) {
        if (initialized) return;
        initialized = true;
        alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        preferences = context.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
        XposedHelpers.findAndHookMethod(MediaSession.class, "setPlaybackState", PlaybackState.class, new XC_MethodHook() {
            protected void afterHookedMethod(MethodHookParam p) {
                MediaController current = ((MediaSession) p.thisObject).getController();
                if ("com.spotify.music".equals(current.getPackageName())) controller = current;
            }
        });
        XposedHelpers.findAndHookMethod(MediaSession.class, "setMetadata", MediaMetadata.class, new XC_MethodHook() {
            protected void afterHookedMethod(MethodHookParam p) {
                MediaController current = ((MediaSession) p.thisObject).getController();
                if (!"com.spotify.music".equals(current.getPackageName())) return;
                controller = current;
                if (p.args.length > 0 && p.args[0] instanceof MediaMetadata meta) {
                    onTrackUriObserved(extractMetadataUri(meta));
                }
            }
        });
        com.lenerd46.spotifyplus.hooks.RemoveCreateButtonHook.registerSideButton("Sleep timer", -408, CustomSleepTimer::show);
    }

    private static String extractMetadataUri(MediaMetadata meta) {
        if (meta == null) return "";
        String id = TrackCountSleepTimer.normalizeMediaUri(meta.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
        if (TrackCountSleepTimer.isCountableMediaUri(id)) return id;
        String uri = TrackCountSleepTimer.normalizeMediaUri(meta.getString(MediaMetadata.METADATA_KEY_MEDIA_URI));
        if (TrackCountSleepTimer.isCountableMediaUri(uri)) return uri;
        return !id.isEmpty() ? id : uri;
    }

    private static String resolveSeedUri() {
        String playerUri = TrackCountSleepTimer.normalizeMediaUri(Api2Runtime.currentTrackUri());
        if (TrackCountSleepTimer.isCountableMediaUri(playerUri)) return playerUri;
        MediaController current = controller;
        if (current != null) {
            try {
                String metaUri = extractMetadataUri(current.getMetadata());
                if (TrackCountSleepTimer.isCountableMediaUri(metaUri)) return metaUri;
            } catch (Throwable ignored) {}
        }
        return playerUri;
    }

    static MediaController activeMediaController() {
        return controller;
    }

    public static long activeDurationRemainingMs() {
        return coordinator.activeDurationRemainingMs(SystemClock.elapsedRealtime());
    }

    public static int activeTrackCountRemaining() {
        return coordinator.activeTrackCountRemaining();
    }

    public static void onTrackUriObserved(String rawUri) {
        if (!coordinator.onTrackUri(rawUri)) return;
        clearScheduledDurationCallbacks();
        MediaController current = controller;
        if (current != null) {
            try {
                current.getTransportControls().pause();
            } catch (Throwable error) {
                XposedBridge.log("[SpotifyPlus][SleepTimer] Track-count pause failed: " + error);
            }
        }
    }

    private static void clearScheduledDurationCallbacks() {
        if (alarm != null && alarms != null) alarms.cancel(alarm);
        if (fallback != null && main != null) main.removeCallbacks(fallback);
        alarm = null;
        fallback = null;
    }

    public static void cancel() {
        coordinator.cancelAll();
        clearScheduledDurationCallbacks();
    }

    private static void start(long minutes) {
        if (controller == null) throw new IllegalStateException("Start Spotify playback before setting a sleep timer.");
        clearScheduledDurationCallbacks();
        long token = coordinator.startDuration(SystemClock.elapsedRealtime(), minutes);
        Handler handler = mainHandler();
        Runnable expire = () -> {
            if (coordinator.takeDurationExpired(token, SystemClock.elapsedRealtime())) {
                clearScheduledDurationCallbacks();
                MediaController current = controller;
                if (current != null) current.getTransportControls().pause();
            }
        };
        alarm = expire::run;
        fallback = expire;
        try {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, coordinator.durationDeadline(), "SpotifyPlusCustomSleepTimer", alarm, handler);
            handler.postDelayed(fallback, Math.multiplyExact(minutes, 60000L));
        } catch (RuntimeException error) {
            cancel();
            throw new IllegalStateException("Could not schedule the sleep timer: " + error.getMessage(), error);
        }
    }

    private static void startTrackCount(int trackCount) {
        if (controller == null) throw new IllegalStateException("Start Spotify playback before setting a sleep timer.");
        clearScheduledDurationCallbacks();
        coordinator.startTrackCount(trackCount, resolveSeedUri());
    }

    private static String label(long minutes) {
        return minutes % 60 == 0 ? (minutes / 60) + ((minutes == 60) ? " hour" : " hours") : minutes + " minutes";
    }

    private static String text(int resId, String fallback) {
        String value = References.getString(resId);
        return (value != null && !value.isEmpty()) ? value : fallback;
    }

    private static String trackPresetLabel(int tracks) {
        return tracks == 1 ? text(R.string.sleep_timer_tracks_end_of_track, "End of track (1)") : tracks + " tracks";
    }

    public static void show() {
        Activity a = References.currentActivity;
        if (a != null && preferences != null) {
            a.runOnUiThread(() -> {
                PageState draft = new PageState();
                LayoutUi.recreateWith(a, (owner, dismiss) -> FeatureSheets.showAdaptive("Sleep timer", root -> new Page(owner, root, draft), dismiss));
            });
        }
    }

    private static final class PageState {
        String duration = "";
        String trackCount = "";
        boolean hours, save, editing;
    }

    private static final class Page {
        final Activity activity;
        final LinearLayout presets;
        final TextView status, error, repeatHint;
        final EditText input, trackInput;
        final List<Button> trackPresetButtons = new ArrayList<>();
        final SavedTimerDurations values;
        final PageState draft;

        Page(Activity a, LinearLayout root, PageState draft) {
            this.draft = draft;
            values = new SavedTimerDurations(loadPresets(), this::persist);
            activity = a;
            int pad = FeatureSheets.dp(a, LayoutUi.spacing(a).paddingDp());
            int gap = FeatureSheets.dp(a, LayoutUi.spacing(a).gapDp());

            error = FeatureSheets.text(a, "", 14);
            SheetStyle.error(error);

            LinearLayout summary = FeatureSheets.column(a);
            summary.setPadding(pad, pad, pad, 0);
            status = FeatureSheets.text(a, "", 16);
            status.setPadding(0, 0, 0, gap);
            SheetStyle.notice(summary, status);
            summary.addView(status);
            summary.addView(SheetStyle.action(a, "Cancel active timer", () -> {
                cancel();
                error.setText("");
                refreshStatus();
            }));
            LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(-1, -2);
            summaryParams.bottomMargin = gap;
            root.addView(summary, summaryParams);
            root.addView(error);

            // Track-Count Sleep Timer ("Stop After N Songs")
            LinearLayout trackCard = SheetStyle.card(a);
            root.addView(trackCard);
            TextView trackHeading = FeatureSheets.text(a, text(R.string.sleep_timer_tracks_heading, "Stop after N tracks"), 17);
            SheetStyle.heading(trackHeading);
            SheetStyle.cardText(trackHeading);
            trackHeading.setPadding(0, 0, 0, gap);
            trackCard.addView(trackHeading);

            repeatHint = FeatureSheets.text(a, text(R.string.sleep_timer_tracks_repeat_one_hint, "Repeat 1 is active — track count only advances when changing tracks."), 13);
            SheetStyle.warning(repeatHint);
            repeatHint.setPadding(0, 0, 0, gap);
            repeatHint.setVisibility(View.GONE);
            trackCard.addView(repeatHint);

            // Full-width "End of track (1)" followed by a balanced 2x2 grid so preset pills stay single-line and uniform height.
            LinearLayout presetRowEnd = FeatureSheets.column(a);
            addTrackPresetButton(a, presetRowEnd, 1);
            trackCard.addView(presetRowEnd);

            LinearLayout presetRowTop = new LayoutUi.AdaptiveRow(a, 240, LayoutUi.spacing(a).gapDp());
            presetRowTop.setPadding(0, 0, 0, gap);
            addTrackPresetButton(a, presetRowTop, 2);
            addTrackPresetButton(a, presetRowTop, 3);
            trackCard.addView(presetRowTop);

            LinearLayout presetRowBottom = new LayoutUi.AdaptiveRow(a, 240, LayoutUi.spacing(a).gapDp());
            presetRowBottom.setPadding(0, 0, 0, gap);
            addTrackPresetButton(a, presetRowBottom, 5);
            addTrackPresetButton(a, presetRowBottom, 10);
            trackCard.addView(presetRowBottom);

            trackInput = new EditText(a);
            SheetStyle.field(trackInput);
            trackInput.setHint(text(R.string.sleep_timer_tracks_custom_hint, "Custom tracks (1–99)"));
            trackInput.setInputType(InputType.TYPE_CLASS_NUMBER);
            trackInput.setSingleLine(true);
            trackInput.setText(draft.trackCount);
            LayoutUi.watchText(trackInput, value -> draft.trackCount = value);
            LinearLayout.LayoutParams trackInputParams = new LinearLayout.LayoutParams(-1, -2);
            trackInputParams.bottomMargin = gap;
            trackCard.addView(trackInput, trackInputParams);

            trackCard.addView(SheetStyle.primary(a, text(R.string.sleep_timer_tracks_start, "Start track timer"), () -> {
                try {
                    int count = TrackCountSleepTimer.parseTrackCount(trackInput.getText().toString());
                    startTrackCount(count);
                    error.setText("");
                    refreshStatus();
                } catch (Exception e) {
                    error.setText(e.getMessage());
                    refreshStatus();
                }
            }));

            // Duration Sleep Timer
            LinearLayout form = SheetStyle.card(a);
            root.addView(form);
            TextView duration = FeatureSheets.text(a, "Pause playback after a custom duration", 17);
            SheetStyle.heading(duration);
            SheetStyle.cardText(duration);
            duration.setPadding(0, 0, 0, gap);
            form.addView(duration);
            input = new EditText(a);
            SheetStyle.field(input);
            input.setHint("Duration");
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            input.setSingleLine(true);
            input.setText(draft.duration);
            LayoutUi.watchText(input, value -> draft.duration = value);
            form.addView(input);
            LinearLayout units = new LayoutUi.AdaptiveRow(a, 240, LayoutUi.spacing(a).gapDp());
            units.setPadding(0, gap, 0, gap);
            Button min = SheetStyle.choice(a, "Minutes", () -> {});
            Button hr = SheetStyle.choice(a, "Hours", () -> {});
            Runnable select = () -> {
                SheetStyle.select(min, !draft.hours);
                SheetStyle.select(hr, draft.hours);
                min.setText(draft.hours ? "Minutes" : "✓ Minutes");
                hr.setText(draft.hours ? "✓ Hours" : "Hours");
            };
            min.setOnClickListener(v -> {
                draft.hours = false;
                select.run();
            });
            hr.setOnClickListener(v -> {
                draft.hours = true;
                select.run();
            });
            select.run();
            units.addView(min, new LinearLayout.LayoutParams(0, -2, 1));
            units.addView(hr, new LinearLayout.LayoutParams(0, -2, 1));
            form.addView(units);

            Button saving = SheetStyle.choice(a, "Save as preset: " + (draft.save ? "Yes" : "No"), () -> {});
            SheetStyle.select(saving, draft.save);
            saving.setOnClickListener(v -> {
                draft.save = !draft.save;
                SheetStyle.select(saving, draft.save);
                saving.setText(draft.save ? "Save as preset: Yes" : "Save as preset: No");
            });
            form.addView(saving);
            root.addView(SheetStyle.primary(a, "Start sleep timer", () -> {
                try {
                    long minutes = SleepTimerState.minutes(input.getText().toString(), draft.hours);
                    start(minutes);
                    if (draft.save) {
                        values.add(minutes);
                        render();
                    }
                    error.setText("");
                    refreshStatus();
                } catch (Exception e) {
                    error.setText(e.getMessage());
                    refreshStatus();
                }
            }));
            root.addView(SheetStyle.action(a, "Save preset for player menu", () -> {
                try {
                    long minutes = SleepTimerState.minutes(input.getText().toString(), draft.hours);
                    values.add(minutes);
                    render();
                    error.setText("");
                    FeatureSheets.toast("Saved. Reopen the player's Sleep timer menu to use it.");
                } catch (Exception e) {
                    error.setText(e.getMessage());
                }
            }));
            LinearLayout saved = new LayoutUi.AdaptiveRow(a, 320, LayoutUi.spacing(a).gapDp());
            saved.setGravity(Gravity.CENTER_VERTICAL);
            saved.addView(SheetStyle.section(a, "Saved timers"));
            Button edit = SheetStyle.choice(a, draft.editing ? "Done" : "Edit saved timers", () -> {});
            edit.setOnClickListener(v -> {
                draft.editing = !draft.editing;
                edit.setText(draft.editing ? "Done" : "Edit saved timers");
                render();
            });
            saved.addView(edit);
            saved.setPadding(0, 0, 0, gap);
            root.addView(saved);
            presets = FeatureSheets.column(a);
            root.addView(presets);
            render();
            refreshStatus();
            Runnable ticker = new Runnable() {
                public void run() {
                    if (!status.isAttachedToWindow()) return;
                    refreshStatus();
                    status.postDelayed(this, 1000);
                }
            };
            status.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {
                    status.post(ticker);
                }
                public void onViewDetachedFromWindow(View v) {
                    status.removeCallbacks(ticker);
                }
            });
        }

        private void addTrackPresetButton(Activity a, LinearLayout row, int count) {
            Button btn = SheetStyle.choice(a, trackPresetLabel(count), () -> {
                try {
                    startTrackCount(count);
                    error.setText("");
                    refreshStatus();
                } catch (Exception e) {
                    error.setText(e.getMessage());
                    refreshStatus();
                }
            });
            btn.setSingleLine(true);
            btn.setMaxLines(1);
            btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            btn.setTag(Integer.valueOf(count));
            trackPresetButtons.add(btn);
            if (count == 1) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                params.bottomMargin = FeatureSheets.dp(a, LayoutUi.spacing(a).gapDp());
                row.addView(btn, params);
            } else {
                row.addView(btn, new LinearLayout.LayoutParams(0, -2, 1));
            }
        }

        void refreshStatus() {
            int tracksLeft = activeTrackCountRemaining();
            long durationLeft = activeDurationRemainingMs();
            boolean repeatOne = Api2Runtime.isRepeatOneActive();
            repeatHint.setVisibility(repeatOne ? View.VISIBLE : View.GONE);

            for (Button btn : trackPresetButtons) {
                int preset = (btn.getTag() instanceof Integer n) ? n : -1;
                boolean selected = tracksLeft > 0 && tracksLeft == preset;
                SheetStyle.select(btn, selected);
                btn.setText((selected ? "✓ " : "") + trackPresetLabel(preset));
            }

            if (tracksLeft > 0) {
                String msg = tracksLeft == 1
                        ? "Playback pauses after 1 track (end of current track)"
                        : "Playback pauses after " + tracksLeft + " tracks";
                if (repeatOne) {
                    msg += " · Repeat 1 is on";
                }
                status.setText(msg);
            } else if (durationLeft > 0) {
                long mins = (durationLeft + 59999L) / 60000L;
                status.setText("Playback pauses in " + mins + (mins == 1 ? " minute" : " minutes"));
            } else {
                status.setText("No active custom timer");
            }
        }

        List<Long> loadPresets() {
            List<Long> loaded = new ArrayList<>();
            try {
                JSONArray stored = new JSONArray(preferences.getString("custom_sleep_timers", "[{\"value\":5,\"unit\":false},{\"value\":10,\"unit\":false},{\"value\":15,\"unit\":false},{\"value\":30,\"unit\":false},{\"value\":45,\"unit\":false},{\"value\":1,\"unit\":true}]"));
                for (int i = 0; i < stored.length(); i++) {
                    JSONObject item = stored.getJSONObject(i);
                    try {
                        loaded.add(SleepTimerState.minutes(item.get("value").toString(), item.optBoolean("unit")));
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
            return loaded;
        }

        void persist(List<Long> durations) {
            JSONArray array = new JSONArray();
            for (long minutes : durations) {
                JSONObject value = new JSONObject();
                try {
                    value.put("value", minutes);
                    value.put("unit", false);
                    array.put(value);
                } catch (JSONException e) {
                    throw new IllegalStateException(e);
                }
            }
            if (!preferences.edit().putString("custom_sleep_timers", array.toString()).commit()) {
                throw new IllegalStateException("Could not save timers");
            }
        }

        void edit(Runnable action) {
            try {
                action.run();
                render();
                error.setText("");
            } catch (Exception e) {
                error.setText(e.getMessage());
            }
        }

        void render() {
            presets.removeAllViews();
            List<Long> durations = values.list();
            for (int i = 0; i < durations.size(); i++) {
                final int index = i;
                long minutes = durations.get(i);
                LinearLayout row = new LayoutUi.AdaptiveRow(activity, 300, LayoutUi.spacing(activity).gapDp());
                Button play = SheetStyle.action(activity, label(minutes), () -> {
                    try {
                        start(minutes);
                        error.setText("");
                        refreshStatus();
                    } catch (Exception e) {
                        error.setText(e.getMessage());
                    }
                });
                row.addView(play, new LinearLayout.LayoutParams(0, -2, 1));
                if (draft.editing) {
                    Button up = SheetStyle.action(activity, "↑", () -> edit(() -> values.moveUp(index)));
                    up.setContentDescription("Move timer up");
                    row.addView(up);
                    Button remove = SheetStyle.action(activity, "×", () -> edit(() -> values.remove(index)));
                    remove.setContentDescription("Remove timer");
                    row.addView(remove);
                }
                row.setPadding(0, 0, 0, FeatureSheets.dp(activity, LayoutUi.spacing(activity).gapDp()));
                presets.addView(row);
            }
        }
    }
}
