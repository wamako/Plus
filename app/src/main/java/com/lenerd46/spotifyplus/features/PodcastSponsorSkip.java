package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd.spotifyplus.module.symbols.Optionals;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.References;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

/**
 * Experimental opt-in podcast SponsorBlock feature sheet and playback observer.
 *
 * Automatic background skipping stays strictly gated off ({@link #HOST_SEEK_DEVICE_VERIFIED} = false)
 * until live Spotify 9.2.0.2053 seek is verified on physical hardware.
 */
public final class PodcastSponsorSkip {
    public static final String PREFS_NAME = "spotifyplus_sponsorblock";
    public static final boolean HOST_SEEK_DEVICE_VERIFIED = false;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_PRIVACY_ACK = "privacy_acknowledged";
    private static final String KEY_CATEGORIES = "categories";
    private static final String KEY_RESPECT_DATA_SAVER = "respect_data_saver";
    private static final String KEY_AUTO_SKIP_OPT_IN = "auto_skip_opt_in";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PodcastSponsorSegments.SegmentCache CACHE = new PodcastSponsorSegments.SegmentCache(64);
    private static final PodcastSponsorSegments.TimestampGuard TIMESTAMP_GUARD = new PodcastSponsorSegments.TimestampGuard();
    private static final Object STATE_LOCK = new Object();
    private static final Object CALL_LOCK = new Object();

    private static volatile Context appContext;
    private static volatile SharedPreferences preferences;
    private static volatile MediaController controller;
    private static volatile boolean mediaSessionSeekSupported;
    private static volatile boolean initialized;
    private static volatile EpisodeSnapshot currentSnapshot;
    private static volatile String lastDiagnostic = "Idle (opt-in disabled)";

    private static final PodcastSponsorSegments.SkipCoordinator COORDINATOR = new PodcastSponsorSegments.SkipCoordinator(
            PodcastSponsorSkip::dispatchMediaSessionSeek,
            System::currentTimeMillis,
            new PodcastSponsorSegments.ConfirmationListener() {
                @Override
                public void onSkipConfirmed(PodcastSponsorSegments.AppliedSkip applied, boolean manualFeedback) {
                    lastDiagnostic = "Skipped " + applied.segment.category + " to "
                            + PodcastSponsorSegments.formatTimestamp(applied.targetPositionMs) + " (confirmed)";
                    if (manualFeedback) {
                        FeatureSheets.toast((applied.segment.isHighlight() ? "Jumped to Highlight" : "Skipped " + applied.segment.category) + " ("
                                + PodcastSponsorSegments.formatTimestamp(applied.targetPositionMs) + "). Use Undo to jump back.");
                    }
                }

                @Override
                public void onSkipFailed(String reason, boolean manualFeedback) {
                    if ("episode-changed".equals(reason)) {
                        lastDiagnostic = "Pending skip cleared (episode changed)";
                        return;
                    }
                    lastDiagnostic = "Skip seek not confirmed (" + reason + ")";
                    if (manualFeedback) {
                        FeatureSheets.toast("Spotify did not confirm the skip seek (" + reason + ").");
                    }
                }

                @Override
                public void onUndoConfirmed(PodcastSponsorSegments.AppliedSkip undone) {
                    long target = Math.max(0L, undone.fromPositionMs);
                    lastDiagnostic = "Undid skip -> returned to " + PodcastSponsorSegments.formatTimestamp(target)
                            + " (segment suppressed until playhead exits)";
                    FeatureSheets.toast("Returned to " + PodcastSponsorSegments.formatTimestamp(target));
                }

                @Override
                public void onUndoFailed(String reason) {
                    if ("episode-changed".equals(reason)) {
                        lastDiagnostic = "Pending Undo cleared (episode changed)";
                        return;
                    }
                    lastDiagnostic = "Undo seek not confirmed (" + reason + "); Undo remains retryable on this episode";
                    FeatureSheets.toast("Spotify did not confirm Undo (" + reason + "). Tap Undo again to retry.");
                }
            }
    );

    private static Call inFlightCall;
    private static String inFlightEpisodeId;
    private static OkHttpClient httpClient;

    private static final class EpisodeSnapshot {
        final String episodeId;
        final String uri;
        final String title;
        final String showName;
        final long durationMs;
        final long positionMs;
        final long timestampMs;
        final double playbackSpeed;
        final boolean isPlaying;
        final boolean isPaused;
        final boolean isBuffering;
        final boolean isAd;

        EpisodeSnapshot(
                String episodeId,
                String uri,
                String title,
                String showName,
                long durationMs,
                long positionMs,
                long timestampMs,
                double playbackSpeed,
                boolean isPlaying,
                boolean isPaused,
                boolean isBuffering,
                boolean isAd
        ) {
            this.episodeId = episodeId;
            this.uri = uri;
            this.title = title;
            this.showName = showName;
            this.durationMs = durationMs;
            this.positionMs = positionMs;
            this.timestampMs = timestampMs;
            this.playbackSpeed = playbackSpeed;
            this.isPlaying = isPlaying;
            this.isPaused = isPaused;
            this.isBuffering = isBuffering;
            this.isAd = isAd;
        }

        long livePositionMs(long nowMs) {
            return PodcastSponsorSegments.interpolatePositionMs(
                    positionMs,
                    timestampMs,
                    nowMs,
                    playbackSpeed,
                    durationMs,
                    isPlaying && !isPaused && !isBuffering
            );
        }
    }

    private PodcastSponsorSkip() {}

    public static synchronized void initialize(Context context) {
        if (initialized || context == null) return;
        initialized = true;
        appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        httpClient = new OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();

        XposedHelpers.findAndHookMethod(MediaSession.class, "setPlaybackState", PlaybackState.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    MediaController current = ((MediaSession) param.thisObject).getController();
                    if (current != null && "com.spotify.music".equals(current.getPackageName())) {
                        controller = current;
                        PlaybackState ps = param.args != null && param.args.length > 0 && param.args[0] instanceof PlaybackState
                                ? (PlaybackState) param.args[0]
                                : current.getPlaybackState();
                        mediaSessionSeekSupported = ps != null && (ps.getActions() & PlaybackState.ACTION_SEEK_TO) != 0L;
                    }
                } catch (Throwable ignored) {
                }
            }
        });

        com.lenerd46.spotifyplus.hooks.RemoveCreateButtonHook.registerSideButton(
                "Podcast SponsorBlock", -409, PodcastSponsorSkip::show
        );
        lastDiagnostic = isEnabled() ? "Ready (opt-in enabled)" : "Idle (opt-in disabled)";
    }

    public static boolean isEnabled() {
        SharedPreferences prefs = preferences;
        return prefs != null && prefs.getBoolean(KEY_ENABLED, false) && prefs.getBoolean(KEY_PRIVACY_ACK, false);
    }

    public static boolean isRespectDataSaver() {
        SharedPreferences prefs = preferences;
        return prefs == null || prefs.getBoolean(KEY_RESPECT_DATA_SAVER, true);
    }

    public static boolean isAutoSkipOptIn() {
        SharedPreferences prefs = preferences;
        return prefs != null && prefs.getBoolean(KEY_AUTO_SKIP_OPT_IN, false);
    }

    public static Set<String> selectedCategories() {
        SharedPreferences prefs = preferences;
        if (prefs == null) return PodcastSponsorSegments.DEFAULT_CATEGORIES;
        String raw = prefs.getString(KEY_CATEGORIES, "sponsor,selfpromo");
        if (raw == null || raw.trim().isEmpty()) {
            return PodcastSponsorSegments.DEFAULT_CATEGORIES;
        }
        Set<String> split = new LinkedHashSet<>(Arrays.asList(raw.split(",")));
        Set<String> normalized = PodcastSponsorSegments.normalizeCategories(split);
        return normalized.isEmpty() ? PodcastSponsorSegments.DEFAULT_CATEGORIES : normalized;
    }

    private static void saveSelectedCategories(Set<String> categories) {
        SharedPreferences prefs = preferences;
        if (prefs == null) return;
        Set<String> normalized = PodcastSponsorSegments.normalizeCategories(categories);
        if (normalized.isEmpty()) {
            normalized = PodcastSponsorSegments.DEFAULT_CATEGORIES;
        }
        prefs.edit().putString(KEY_CATEGORIES, String.join(",", normalized)).apply();
    }

    private static void setEnabled(boolean enable) {
        SharedPreferences prefs = preferences;
        if (prefs == null) return;
        prefs.edit()
                .putBoolean(KEY_ENABLED, enable)
                .putBoolean(KEY_PRIVACY_ACK, enable || prefs.getBoolean(KEY_PRIVACY_ACK, false))
                .apply();
        if (!enable) {
            cancelInFlight();
            COORDINATOR.reset();
            lastDiagnostic = "Disabled by user";
        } else {
            lastDiagnostic = "Enabled (privacy notice acknowledged)";
            EpisodeSnapshot snap = currentSnapshot;
            if (snap != null) {
                maybeFetchEpisodeSegments(snap.episodeId, false);
            }
        }
    }

    private static boolean isDataSaverRestricted() {
        if (!isRespectDataSaver()) return false;
        Context ctx = appContext;
        if (ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            return cm.isActiveNetworkMetered()
                    && cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void cancelInFlight() {
        synchronized (CALL_LOCK) {
            if (inFlightCall != null) {
                try {
                    inFlightCall.cancel();
                } catch (Throwable ignored) {
                }
                inFlightCall = null;
            }
            inFlightEpisodeId = null;
        }
    }

    public static void onPlayerState(Object state) {
        if (!initialized || state == null) return;
        try {
            long stateTimestampMs = extractTimestampMs(state);
            EpisodeSnapshot snap = extractSnapshot(state, stateTimestampMs);
            final long nowMs = System.currentTimeMillis();
            final long livePos;
            final boolean enabled = isEnabled();
            synchronized (STATE_LOCK) {
                if (!TIMESTAMP_GUARD.accept(stateTimestampMs, snap != null)) {
                    return;
                }
                if (snap == null) {
                    if (currentSnapshot != null) {
                        currentSnapshot = null;
                        cancelInFlight();
                        COORDINATOR.reset();
                    }
                    return;
                }
                EpisodeSnapshot previous = currentSnapshot;
                currentSnapshot = snap;
                if (previous != null && !Objects.equals(previous.episodeId, snap.episodeId)) {
                    cancelInFlight();
                }
                livePos = snap.livePositionMs(nowMs);
            }

            if (enabled && CACHE.canFetch(snap.episodeId, nowMs)) {
                maybeFetchEpisodeSegments(snap.episodeId, false);
            }

            List<PodcastSponsorSegments.Segment> rawCached = enabled
                    ? CACHE.getSegments(snap.episodeId, nowMs).orElse(Collections.emptyList())
                    : Collections.emptyList();
            COORDINATOR.onPlaybackState(
                    snap.episodeId,
                    snap.durationMs,
                    livePos,
                    snap.timestampMs,
                    snap.playbackSpeed,
                    snap.isPlaying,
                    snap.isPaused,
                    snap.isBuffering,
                    snap.isAd,
                    rawCached,
                    selectedCategories(),
                    enabled,
                    HOST_SEEK_DEVICE_VERIFIED,
                    isAutoSkipOptIn()
            );
        } catch (Throwable t) {
            XposedBridge.log("[SpotifyPlus] PodcastSponsorSkip state check skipped: " + t.getClass().getSimpleName());
        }
    }

    private static long extractTimestampMs(Object state) {
        try {
            Object ts = XposedHelpers.callMethod(state, "timestamp");
            if (ts instanceof Number) return ((Number) ts).longValue();
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static EpisodeSnapshot extractSnapshot(Object state, long timestampMs) {
        Object track = null;
        try {
            track = Optionals.get(XposedHelpers.callMethod(state, "track"));
        } catch (Throwable ignored) {
            try {
                Object opt = XposedHelpers.callMethod(state, "track");
                if (opt != null && Boolean.TRUE.equals(XposedHelpers.callMethod(opt, "c"))) {
                    track = XposedHelpers.callMethod(opt, "b");
                }
            } catch (Throwable ignoredFallback) {
            }
        }
        if (track == null) return null;

        String uri = String.valueOf(XposedHelpers.callMethod(track, "uri"));
        boolean isAd = uri.startsWith("spotify:ad:");
        String episodeId = PodcastSponsorSegments.extractEpisodeId(uri);
        if (episodeId == null) {
            return null;
        }

        String title = "";
        String showName = "";
        try {
            Map<?, ?> md = (Map<?, ?>) XposedHelpers.callMethod(track, "metadata");
            if (md != null) {
                Object rawTitle = md.get("title");
                Object rawShow = md.get("album_title");
                if (rawShow == null || String.valueOf(rawShow).isEmpty()) {
                    rawShow = md.get("artist_name");
                }
                if (rawTitle != null) title = String.valueOf(rawTitle);
                if (rawShow != null) showName = String.valueOf(rawShow);
                if ("ad".equalsIgnoreCase(String.valueOf(md.get("track_type")))
                        || Boolean.parseBoolean(String.valueOf(md.get("is_advertisement")))) {
                    isAd = true;
                }
            }
        } catch (Throwable ignored) {
        }

        boolean paused = Boolean.TRUE.equals(XposedHelpers.callMethod(state, "isPaused"));
        boolean playing = Boolean.TRUE.equals(XposedHelpers.callMethod(state, "isPlaying")) && !paused;
        boolean buffering = Boolean.TRUE.equals(XposedHelpers.callMethod(state, "isBuffering"));

        long durationMs = extractOptionalLong(state, "duration");
        long positionMs = extractOptionalLong(state, "positionAsOfTimestamp");
        double playbackSpeed = extractOptionalDouble(state, "playbackSpeed", 1.0);

        if ((durationMs <= 0L || title.isEmpty()) && controller != null) {
            try {
                MediaMetadata meta = controller.getMetadata();
                if (meta != null) {
                    if (durationMs <= 0L) durationMs = Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION));
                    if (title.isEmpty()) {
                        CharSequence mt = meta.getText(MediaMetadata.METADATA_KEY_TITLE);
                        if (mt != null) title = mt.toString();
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        return new EpisodeSnapshot(
                episodeId, uri, title, showName, durationMs, positionMs, timestampMs, playbackSpeed, playing, paused, buffering, isAd
        );
    }

    private static long extractOptionalLong(Object target, String methodName) {
        try {
            Object raw = XposedHelpers.callMethod(target, methodName);
            if (raw == null) return 0L;
            if (raw instanceof Number) return ((Number) raw).longValue();
            if (!Optionals.isPresent(raw)) return 0L;
            Object unwrapped = Optionals.get(raw);
            if (unwrapped instanceof Number) return ((Number) unwrapped).longValue();
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static double extractOptionalDouble(Object target, String methodName, double fallback) {
        try {
            Object raw = XposedHelpers.callMethod(target, methodName);
            if (raw == null) return fallback;
            if (raw instanceof Number) {
                double v = ((Number) raw).doubleValue();
                return (Double.isFinite(v) && v > 0.0) ? v : fallback;
            }
            if (!Optionals.isPresent(raw)) return fallback;
            Object unwrapped = Optionals.get(raw);
            if (unwrapped instanceof Number) {
                double v = ((Number) unwrapped).doubleValue();
                return (Double.isFinite(v) && v > 0.0) ? v : fallback;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static void maybeFetchEpisodeSegments(String episodeId, boolean manualTrigger) {
        if (episodeId == null || httpClient == null) return;
        if (!isEnabled()) {
            lastDiagnostic = "Enable SponsorBlock opt-in first";
            return;
        }
        if (!manualTrigger && isDataSaverRestricted()) {
            lastDiagnostic = "Skipped automatic lookup (Android Data Saver active)";
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (!CACHE.canFetch(episodeId, nowMs)) {
            long rem = CACHE.cooldownRemainingMs(episodeId, nowMs);
            if (rem > 0L) {
                lastDiagnostic = "Lookup cooldown active (" + ((rem + 999L) / 1000L) + "s remaining)";
            }
            return;
        }

        final Call call;
        synchronized (CALL_LOCK) {
            if (episodeId.equals(inFlightEpisodeId) && inFlightCall != null) {
                return;
            }
            if (inFlightCall != null) {
                try {
                    inFlightCall.cancel();
                } catch (Throwable ignored) {
                }
            }
            String url = PodcastSponsorSegments.buildLookupUrl(
                    PodcastSponsorSegments.DEFAULT_SKIP_SEGMENTS_ENDPOINT,
                    episodeId,
                    new LinkedHashSet<>(PodcastSponsorSegments.ALL_CATEGORIES)
            );
            Request request = new Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "SpotifyPlus-Android/0.3 (Experimental Podcast SponsorBlock)")
                    .get()
                    .build();
            call = httpClient.newCall(request);
            inFlightCall = call;
            inFlightEpisodeId = episodeId;
        }
        lastDiagnostic = "Checking segments via 4-hex SHA-256 prefix (" + PodcastSponsorSegments.hashPrefix(episodeId) + ")…";

        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                synchronized (CALL_LOCK) {
                    if (inFlightCall != c) return;
                    inFlightCall = null;
                    inFlightEpisodeId = null;
                    if (c.isCanceled()) return;
                    CACHE.putTransientFailure(episodeId, 0, System.currentTimeMillis());
                    lastDiagnostic = "Network lookup failed (60s retry cooldown)";
                }
            }

            @Override
            public void onResponse(Call c, Response response) {
                try (Response res = response) {
                    int code = res.code();
                    List<PodcastSponsorSegments.Segment> parsed = Collections.emptyList();
                    if (code == 200) {
                        ResponseBody body = res.body();
                        parsed = PodcastSponsorSegments.parseSegments(body != null ? body.string() : "[]", episodeId);
                    }
                    synchronized (CALL_LOCK) {
                        if (inFlightCall != c || c.isCanceled()) return;
                        inFlightCall = null;
                        inFlightEpisodeId = null;
                        long now = System.currentTimeMillis();
                        if (code == 404) {
                            CACHE.putNotFound(episodeId, now);
                            lastDiagnostic = "No community segments submitted for this episode (HTTP 404)";
                        } else if (code == 200) {
                            CACHE.putSuccess(episodeId, parsed, now);
                            lastDiagnostic = parsed.isEmpty() ? "0 community segments for this episode"
                                    : "Loaded " + parsed.size() + " community segment(s)";
                        } else {
                            CACHE.putTransientFailure(episodeId, code, now);
                            lastDiagnostic = "SponsorBlock returned HTTP " + code + " (60s retry cooldown)";
                        }
                    }
                } catch (Exception error) {
                    onFailure(c, new IOException("Could not read lookup response", error));
                }
            }
        });
    }

    private static boolean dispatchMediaSessionSeek(long targetPositionMs) {
        MediaController current = controller;
        if (current == null) {
            return false;
        }
        try {
            PlaybackState ps = current.getPlaybackState();
            boolean canSeek = mediaSessionSeekSupported
                    || (ps != null && (ps.getActions() & PlaybackState.ACTION_SEEK_TO) != 0L);
            if (!canSeek && ps != null) {
                return false;
            }
            current.getTransportControls().seekTo(Math.max(0L, targetPositionMs));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final String SUBMISSION_DISCLOSURE =
            "SponsorBlock receives the full Spotify episode ID, timestamps, category, duration, "
            + "and a locally generated random contributor ID. The segment is shared publicly. "
            + "Spotify tokens and account identifiers are never sent.";
    private static boolean submitting;
    private static String submissionStatus = "";

    private static SharedPreferences submissionPrefs() {
        return appContext.getSharedPreferences("spotifyplus_sponsorblock_submission", Context.MODE_PRIVATE);
    }

    private static void submitSegment(EpisodeSnapshot source, String category, long start, long end, boolean highlight) {
        EpisodeSnapshot latest = currentSnapshot;
        if (!submissionPrefs().getBoolean("enabled", false) || submitting || latest == null || latest.isAd
                || !source.episodeId.equals(latest.episodeId) || source.durationMs != latest.durationMs) {
            FeatureSheets.toast("Submission unavailable. Check the current episode and sharing setting.");
            return;
        }
        SharedPreferences prefs = submissionPrefs();
        String contributor = prefs.getString("contributor_id", "");
        if (contributor == null || contributor.isEmpty()) {
            contributor = UUID.randomUUID().toString();
            prefs.edit().putString("contributor_id", contributor).apply();
        }
        final String body;
        try {
            body = PodcastSponsorSegments.submission(source.episodeId, contributor, category,
                    start, end, source.durationMs, highlight).toString();
        } catch (IllegalArgumentException error) {
            FeatureSheets.toast(error.getMessage());
            return;
        }
        Request request = new Request.Builder()
                .url(PodcastSponsorSegments.DEFAULT_SKIP_SEGMENTS_ENDPOINT)
                .post(RequestBody.create(body, MediaType.get("application/json")))
                .build();
        submitting = true;
        submissionStatus = "Submitting...";
        httpClient.newBuilder().retryOnConnectionFailure(false).build().newCall(request).enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                MAIN.post(() -> finishSubmission(source.episodeId, 0));
            }
            @Override public void onResponse(Call call, Response response) {
                try (Response result = response) {
                    int code = result.code();
                    MAIN.post(() -> finishSubmission(source.episodeId, code));
                }
            }
        });
    }

    private static void finishSubmission(String episodeId, int code) {
        submitting = false;
        if (code >= 200 && code < 300) {
            synchronized (CALL_LOCK) {
                if (episodeId.equals(inFlightEpisodeId) && inFlightCall != null) {
                    inFlightCall.cancel();
                    inFlightCall = null;
                    inFlightEpisodeId = null;
                }
                CACHE.invalidate(episodeId);
            }
            submissionStatus = "Segment submitted. It may take time to appear in the community list.";
            EpisodeSnapshot latest = currentSnapshot;
            if (latest != null && episodeId.equals(latest.episodeId) && isEnabled()) {
                maybeFetchEpisodeSegments(episodeId, true);
            }
        } else {
            submissionStatus = switch (code) {
                case 0 -> "Submission could not be confirmed. Check the community list before trying again.";
                case 400 -> "SponsorBlock rejected the timestamps or category (HTTP 400).";
                case 403 -> "SponsorBlock moderation rejected the submission (HTTP 403).";
                case 409 -> "SponsorBlock already has this segment (HTTP 409).";
                case 429 -> "SponsorBlock rate limit reached (HTTP 429). Try later.";
                default -> "SponsorBlock submission failed (HTTP " + code + ").";
            };
        }
        FeatureSheets.toast(submissionStatus);
    }

    private static boolean performSeek(String episodeId, PodcastSponsorSegments.SkipDecision decision, boolean showFeedback) {
        MediaController current = controller;
        if (current == null) {
            if (showFeedback) FeatureSheets.toast("Start podcast playback before seeking.");
            return false;
        }
        PlaybackState ps = current.getPlaybackState();
        boolean canSeek = mediaSessionSeekSupported
                || (ps != null && (ps.getActions() & PlaybackState.ACTION_SEEK_TO) != 0L);
        if (!canSeek && ps != null) {
            if (showFeedback) FeatureSheets.toast("Spotify session does not currently advertise seek support.");
            return false;
        }
        EpisodeSnapshot snap = currentSnapshot;
        boolean matchesSnap = snap != null && Objects.equals(snap.episodeId, episodeId);
        long nowMs = System.currentTimeMillis();
        if (!matchesSnap || snap.isAd || !isEnabled()) return false;
        long originPos = matchesSnap ? snap.livePositionMs(nowMs) : decision.fromPositionMs;
        long baselineTs = matchesSnap ? snap.timestampMs : 0L;
        double originSpeed = matchesSnap ? snap.playbackSpeed : 1.0;
        boolean originActive = !matchesSnap || (snap.isPlaying && !snap.isPaused && !snap.isBuffering);
        boolean started = COORDINATOR.requestManualSkip(
                episodeId,
                new PodcastSponsorSegments.SkipDecision(decision.segment, originPos, decision.targetPositionMs),
                originPos,
                baselineTs,
                originSpeed,
                originActive,
                showFeedback
        );
        if (started) {
            lastDiagnostic = "Seeking " + decision.segment.category + " to "
                    + PodcastSponsorSegments.formatTimestamp(decision.targetPositionMs)
                    + " (awaiting playback confirmation)…";
        }
        return started;
    }

    private static boolean performUndo() {
        MediaController current = controller;
        if (current == null) {
            FeatureSheets.toast("Spotify media controller unavailable.");
            return false;
        }
        PlaybackState ps = current.getPlaybackState();
        boolean canSeek = mediaSessionSeekSupported
                || (ps != null && (ps.getActions() & PlaybackState.ACTION_SEEK_TO) != 0L);
        if (!canSeek && ps != null) {
            FeatureSheets.toast("Spotify session does not currently advertise seek support.");
            return false;
        }
        PodcastSponsorSegments.AppliedSkip last = COORDINATOR.lastAppliedSkip();
        if (last == null) {
            FeatureSheets.toast("No applied skip to undo for this episode.");
            return false;
        }
        EpisodeSnapshot snap = currentSnapshot;
        boolean matchesSnap = snap != null && Objects.equals(snap.episodeId, last.episodeId);
        long nowMs = System.currentTimeMillis();
        long originPos = matchesSnap ? snap.livePositionMs(nowMs) : last.targetPositionMs;
        long baselineTs = matchesSnap ? snap.timestampMs : 0L;
        double originSpeed = matchesSnap ? snap.playbackSpeed : 1.0;
        boolean originActive = !matchesSnap || (snap.isPlaying && !snap.isPaused && !snap.isBuffering);
        boolean started = COORDINATOR.requestUndo(originPos, baselineTs, originSpeed, originActive);
        if (started) {
            lastDiagnostic = "Undoing skip to "
                    + PodcastSponsorSegments.formatTimestamp(Math.max(0L, last.fromPositionMs))
                    + " (awaiting playback confirmation)…";
        }
        return started;
    }

    private static String modString(int resId, String fallback) {
        try {
            String value = References.getString(resId);
            if (value != null && !value.isEmpty()) return value;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    public static void show() {
        Activity activity = References.currentActivity;
        if (activity == null || preferences == null) return;
        String title = modString(R.string.sponsorblock_title, "Podcast SponsorBlock (Experimental)");
        activity.runOnUiThread(() -> FeatureSheets.show(title, root -> new Page(activity, root)));
    }

    private static final class Page {
        final Activity activity;
        final TextView statusView;
        final TextView episodeView;
        final LinearLayout actionsBox;
        final LinearLayout segmentsBox;
        final LinearLayout categoriesBox;
        final Button optInButton;
        final Button dataSaverButton;

        String draftEpisode = "";
        long draftStart = -1;
        long draftEnd = -1;

        void reviewSubmission(EpisodeSnapshot snap, boolean highlight) {
            long start = highlight ? snap.livePositionMs(System.currentTimeMillis()) : draftStart;
            long end = highlight ? start : draftEnd;
            if (start < 0 || start >= snap.durationMs || end > snap.durationMs || (!highlight && start >= end)) {
                FeatureSheets.toast("Mark valid timestamps within the episode.");
                return;
            }
            String[] categories = PodcastSponsorSegments.ALL_CATEGORIES.stream()
                    .filter(category -> highlight == "poi_highlight".equals(category)).toArray(String[]::new);
            new AlertDialog.Builder(activity).setTitle("Choose a category").setItems(categories, (dialog, which) -> {
                String category = categories[which];
                String time = PodcastSponsorSegments.formatTimestamp(start)
                        + (highlight ? "" : " to " + PodcastSponsorSegments.formatTimestamp(end));
                new AlertDialog.Builder(activity).setTitle("Submit " + category + "?")
                        .setMessage(snap.title + "\n" + time + "\n\n" + SUBMISSION_DISCLOSURE)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Submit", (confirm, button) -> submitSegment(snap, category, start, end, highlight))
                        .show();
            }).show();
        }

        void showSubmission(EpisodeSnapshot snap) {
            if (!snap.episodeId.equals(draftEpisode)) {
                draftEpisode = snap.episodeId;
                draftStart = draftEnd = -1;
            }
            boolean enabled = submissionPrefs().getBoolean("enabled", false);
            actionsBox.addView(FeatureSheets.button(activity, enabled ? "Disable sharing segments" : "Enable sharing segments", () -> {
                if (enabled) {
                    submissionPrefs().edit().putBoolean("enabled", false).apply();
                    renderLiveState();
                    return;
                }
                new AlertDialog.Builder(activity).setTitle("Share segments with SponsorBlock?")
                        .setMessage(SUBMISSION_DISCLOSURE).setNegativeButton("Cancel", null)
                        .setPositiveButton("Enable sharing", (dialog, which) -> {
                            submissionPrefs().edit().putBoolean("enabled", true).apply();
                            renderLiveState();
                        }).show();
            }));
            if (!submissionStatus.isEmpty()) actionsBox.addView(FeatureSheets.text(activity, submissionStatus, 13));
            if (!enabled || submitting || snap.isAd || snap.durationMs <= 0) return;
            actionsBox.addView(FeatureSheets.button(activity, draftStart < 0 ? "Mark start" :
                    "Mark start again (" + PodcastSponsorSegments.formatTimestamp(draftStart) + ")", () -> {
                draftStart = snap.livePositionMs(System.currentTimeMillis());
                draftEnd = -1;
                renderLiveState();
            }));
            if (draftStart >= 0) {
                actionsBox.addView(FeatureSheets.button(activity, draftEnd < 0 ? "Mark end" :
                        "Mark end again (" + PodcastSponsorSegments.formatTimestamp(draftEnd) + ")", () -> {
                    draftEnd = snap.livePositionMs(System.currentTimeMillis());
                    renderLiveState();
                }));
                if (draftEnd > draftStart) actionsBox.addView(FeatureSheets.button(activity, "Review segment", () -> reviewSubmission(snap, false)));
            }
            actionsBox.addView(FeatureSheets.button(activity, "Mark and review highlight", () -> reviewSubmission(snap, true)));
        }

        Page(Activity a, LinearLayout root) {
            this.activity = a;

            TextView badge = FeatureSheets.text(a,
                    "EXPERIMENTAL • Opt-in external lookup (sponsor.ajay.app)", 13);
            badge.setTextColor(0xffffd479);
            root.addView(badge);

            TextView privacy = FeatureSheets.text(a,
                    modString(R.string.sponsorblock_privacy_disclosure,
                            "Opt-in only. Sends only a 4-character SHA-256 hash prefix of podcast episode IDs with service=Spotify to sponsor.ajay.app. Never sends Spotify tokens, account identifiers, or music track IDs."),
                    13);
            privacy.setTextColor(0xffc6cfde);
            privacy.setPadding(0, FeatureSheets.dp(a, 6), 0, FeatureSheets.dp(a, 10));
            root.addView(privacy);

            optInButton = FeatureSheets.button(a, "", () -> {
                setEnabled(!isEnabled());
                render();
            });
            root.addView(optInButton);

            dataSaverButton = FeatureSheets.button(a, "", () -> {
                SharedPreferences prefs = preferences;
                if (prefs != null) {
                    prefs.edit().putBoolean(KEY_RESPECT_DATA_SAVER, !isRespectDataSaver()).apply();
                }
                render();
            });
            root.addView(dataSaverButton);

            TextView gateNotice = FeatureSheets.text(a,
                    modString(R.string.sponsorblock_auto_skip_gated_notice,
                            "Automatic skip remains gated off pending Spotify 9.2.0.2053 live seek validation on device and requires positive ±3s episode-duration evidence. Manual Skip and retryable Undo are available; for rows marked (duration unverified), check timestamps against dynamic-ad drift before skipping."),
                    13);
            gateNotice.setTextColor(0xff9fb0c9);
            gateNotice.setPadding(0, FeatureSheets.dp(a, 8), 0, FeatureSheets.dp(a, 8));
            root.addView(gateNotice);

            root.addView(FeatureSheets.text(a, "Segment categories", 16));
            categoriesBox = new LinearLayout(a);
            FeatureSheets.pillRow(root, categoriesBox);

            episodeView = FeatureSheets.text(a, "", 15);
            episodeView.setPadding(0, FeatureSheets.dp(a, 10), 0, FeatureSheets.dp(a, 4));
            root.addView(episodeView);

            statusView = FeatureSheets.text(a, "", 13);
            statusView.setTextColor(0xffb7bece);
            statusView.setPadding(0, 0, 0, FeatureSheets.dp(a, 8));
            root.addView(statusView);

            actionsBox = FeatureSheets.column(a);
            root.addView(actionsBox);

            root.addView(FeatureSheets.text(a, "Episode segments", 16));
            segmentsBox = FeatureSheets.column(a);
            root.addView(segmentsBox);

            render();
            Runnable ticker = new Runnable() {
                @Override
                public void run() {
                    if (!statusView.isAttachedToWindow()) return;
                    renderLiveState();
                    MAIN.postDelayed(this, 1000L);
                }
            };
            statusView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    MAIN.post(ticker);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    MAIN.removeCallbacks(ticker);
                }
            });
        }

        void render() {
            boolean enabled = isEnabled();
            optInButton.setText(enabled
                    ? "Podcast SponsorBlock: Enabled (Tap to disable)"
                    : "Enable Podcast SponsorBlock (Accept privacy notice)");
            optInButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    enabled ? 0xff23634f : 0xff293142));

            dataSaverButton.setText("Respect Android Data Saver: " + (isRespectDataSaver() ? "On" : "Off"));

            categoriesBox.removeAllViews();
            Set<String> activeCats = new LinkedHashSet<>(selectedCategories());
            for (String cat : PodcastSponsorSegments.ALL_CATEGORIES) {
                if ("poi_highlight".equals(cat)) continue;
                boolean active = activeCats.contains(cat);
                Button pill = FeatureSheets.button(activity, active ? (cat + " ✓") : cat, () -> {
                    Set<String> updated = new LinkedHashSet<>(selectedCategories());
                    if (updated.contains(cat) && updated.size() > 1) {
                        updated.remove(cat);
                    } else {
                        updated.add(cat);
                    }
                    saveSelectedCategories(updated);
                    render();
                });
                pill.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                        active ? 0xff23634f : 0xff293142));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.setMarginEnd(FeatureSheets.dp(activity, 6));
                categoriesBox.addView(pill, lp);
            }
            renderLiveState();
        }

        void renderLiveState() {
            long nowMs = System.currentTimeMillis();
            EpisodeSnapshot snap = currentSnapshot;
            actionsBox.removeAllViews();
            segmentsBox.removeAllViews();

            if (snap == null) {
                episodeView.setText("Current playback: Not playing a podcast episode");
                statusView.setText("Status: " + lastDiagnostic);
                segmentsBox.addView(FeatureSheets.text(activity,
                        "Start playing any Spotify podcast episode to inspect or manually skip SponsorBlock segments.", 14));
                return;
            }

            long posMs = snap.livePositionMs(nowMs);
            String titleLine = snap.title.isEmpty() ? ("Episode " + snap.episodeId) : snap.title;
            if (!snap.showName.isEmpty()) {
                titleLine += " • " + snap.showName;
            }
            episodeView.setText(titleLine + "\nPosition: "
                    + PodcastSponsorSegments.formatTimestamp(posMs)
                    + (snap.durationMs > 0L ? (" / " + PodcastSponsorSegments.formatTimestamp(snap.durationMs)) : ""));
            statusView.setText("Status: " + lastDiagnostic);

            actionsBox.addView(FeatureSheets.button(activity, "Check episode segments now", () -> {
                maybeFetchEpisodeSegments(snap.episodeId, true);
                renderLiveState();
            }));

            showSubmission(snap);

            PodcastSponsorSegments.AppliedSkip lastSkip = COORDINATOR.lastAppliedSkip();
            if (lastSkip != null && snap.episodeId.equals(lastSkip.episodeId)) {
                String undoLabel = COORDINATOR.hasPendingUndo()
                        ? "Undoing skip… (awaiting playhead confirmation)"
                        : ((lastSkip.segment.isHighlight() ? "Undo highlight jump (return to " : "Undo last skip (return to ") + PodcastSponsorSegments.formatTimestamp(lastSkip.fromPositionMs) + ")");
                Button undoBtn = FeatureSheets.button(activity, undoLabel, () -> {
                    performUndo();
                    renderLiveState();
                });
                undoBtn.setEnabled(!COORDINATOR.hasPendingUndo());
                actionsBox.addView(undoBtn);
            }

            Optional<List<PodcastSponsorSegments.Segment>> cached = CACHE.getSegments(snap.episodeId, nowMs);
            if (!cached.isPresent()) {
                segmentsBox.addView(FeatureSheets.text(activity,
                        isEnabled()
                                ? "No cached segments yet. Tap “Check episode segments now” to query SponsorBlock."
                                : "Enable Podcast SponsorBlock above to look up segments for this episode.",
                        14));
                return;
            }

            List<PodcastSponsorSegments.Segment> usable = PodcastSponsorSegments.usableSegments(
                    cached.get(), snap.durationMs, selectedCategories()
            );
            if (usable.isEmpty()) {
                segmentsBox.addView(FeatureSheets.text(activity,
                        cached.get().isEmpty()
                                ? "SponsorBlock has no community segments for this episode yet (HTTP 404 or 0 results). Skip and Jump appear when usable segments exist. Undo appears after Spotify confirms a Skip or Jump."
                                : "Segments exist, but none match your enabled categories or ±3s episode-duration tolerance.",
                        14));
                return;
            }

            Optional<PodcastSponsorSegments.SkipDecision> activeNow = PodcastSponsorSegments.nextSkip(
                    posMs, usable, COORDINATOR.suppressedKeys()
            );
            if (activeNow.isPresent()) {
                PodcastSponsorSegments.SkipDecision decision = activeNow.get();
                Button skipActive = FeatureSheets.button(activity,
                        COORDINATOR.hasPendingSkip()
                                ? "Seeking… (awaiting playhead confirmation)"
                                : ("Skip active " + decision.segment.category + " -> "
                                        + PodcastSponsorSegments.formatTimestamp(decision.targetPositionMs)),
                        () -> {
                            performSeek(snap.episodeId, decision, true);
                            renderLiveState();
                        });
                skipActive.setEnabled(!COORDINATOR.hasPendingSkip());
                skipActive.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff23634f));
                actionsBox.addView(skipActive);
            }

            Set<String> suppressed = COORDINATOR.suppressedKeys();
            for (PodcastSponsorSegments.Segment seg : usable) {
                LinearLayout row = new LinearLayout(activity);
                row.setPadding(0, FeatureSheets.dp(activity, 4), 0, FeatureSheets.dp(activity, 4));
                boolean isSuppressed = suppressed.contains(seg.key());
                String label = seg.summary() + (isSuppressed ? " (suppressed until exit)" : "");
                TextView desc = FeatureSheets.text(activity, label, 14);
                row.addView(desc, new LinearLayout.LayoutParams(0, -2, 1));
                row.addView(FeatureSheets.button(activity,
                        seg.isHighlight() ? "Jump to Highlight" : "Skip to " + PodcastSponsorSegments.formatTimestamp(seg.endMs),
                        () -> {
                            long currentPos = snap.livePositionMs(System.currentTimeMillis());
                            performSeek(snap.episodeId,
                                    new PodcastSponsorSegments.SkipDecision(seg, currentPos, seg.endMs),
                                    true);
                            renderLiveState();
                        }));
                segmentsBox.addView(row);
            }
        }
    }
}
