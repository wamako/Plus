package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.lenerd.spotifyplus.module.symbols.Optionals;
import com.lenerd46.spotifyplus.R;
import com.lenerd46.spotifyplus.References;
import com.lenerd46.spotifyplus.api2.NavigationIntents;
import com.lenerd46.spotifyplus.beautifullyrics.entities.PlayerStateUpdatedListener;
import de.robv.android.xposed.XposedHelpers;
import okhttp3.OkHttpClient;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android sheet UI for on-demand song credits and safe artist profile navigation.
 */
public final class TrackCreditsSheet {
    private static final TrackCredits.CreditsCache CACHE = new TrackCredits.CreditsCache(128);
    private static final TrackCreditsClient CLIENT = new TrackCreditsClient(
            new OkHttpClient(),
            () -> new TrackCreditsClient.Credentials(References.accessToken, References.clientToken),
            CACHE
    );
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "spotifyplus-credits");
        thread.setDaemon(true);
        return thread;
    });

    private TrackCreditsSheet() {}

    public static void show(String trackUri, String trackTitle, String trackArtist) {
        if (!TrackCredits.isValidTrackUri(trackUri)) {
            FeatureSheets.toast(stringOr(R.string.song_credits_unsupported,
                    "Song credits are only available for Spotify tracks."));
            return;
        }
        Activity activity = References.currentActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        activity.runOnUiThread(() -> openSheet(activity, trackUri, trackTitle, trackArtist));
    }

    private static void openSheet(Activity activity, String trackUri, String trackTitle, String trackArtist) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        TrackSnapshot currentPlayback = extractTrackSnapshot(
                References.playerState == null ? null : References.playerState.get()
        );
        boolean followCurrentTrack = trackUri.equals(currentPlayback.uri);
        TrackCredits.CreditsSession session = new TrackCredits.CreditsSession(
                trackUri, currentPlayback.uri, followCurrentTrack
        );
        SheetViews views = new SheetViews();

        PlayerStateUpdatedListener listener = playerState -> {
            TrackSnapshot next = extractTrackSnapshot(playerState);
            TrackCredits.CreditsSession.PlaybackNotification notification = session.onPlaybackTrackUpdated(next.uri);
            if (notification == null) {
                return;
            }
            MAIN.post(() -> {
                boolean currentRev = session.isBannerUpdateCurrent(notification.playbackRevision);
                boolean active = !activity.isFinishing() && !activity.isDestroyed() && views.banner != null;
                if (!currentRev || !active) {
                    return;
                }
                if (notification.showBanner) {
                    showTrackChangedBanner(activity, session, views, next, notification.playbackRevision);
                } else {
                    hideTrackChangedBanner(views);
                }
            });
        };

        References.registerPlayerStateListener(listener);
        Dialog dialog = FeatureSheets.show(
                stringOr(R.string.song_credits_title, "Song Credits"),
                root -> buildSheetContent(activity, root, session, views, trackUri, trackTitle, trackArtist),
                () -> {
                    session.close();
                    References.unregisterPlayerStateListener(listener);
                }
        );
        if (dialog == null) {
            session.close();
            References.unregisterPlayerStateListener(listener);
        }
    }

    private static void buildSheetContent(
            Activity activity,
            LinearLayout root,
            TrackCredits.CreditsSession session,
            SheetViews views,
            String trackUri,
            String trackTitle,
            String trackArtist
    ) {
        LinearLayout metaRow = new LinearLayout(activity);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout metaText = FeatureSheets.column(activity);

        views.trackTitleView = FeatureSheets.text(activity, nonBlankOr(trackTitle, trackUri), 18);
        views.trackTitleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        metaText.addView(views.trackTitleView);

        views.trackArtistView = FeatureSheets.text(activity, trackArtist == null ? "" : trackArtist.trim(), 14);
        views.trackArtistView.setTextColor(0xffbec5d3);
        views.trackArtistView.setVisibility(
                views.trackArtistView.getText().length() > 0 ? View.VISIBLE : View.GONE
        );
        metaText.addView(views.trackArtistView);
        metaRow.addView(metaText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        views.cacheBadge = FeatureSheets.text(activity, "Cached", 11);
        views.cacheBadge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        views.cacheBadge.setTextColor(0xffd7e3fc);
        views.cacheBadge.setPadding(
                FeatureSheets.dp(activity, 10),
                FeatureSheets.dp(activity, 4),
                FeatureSheets.dp(activity, 10),
                FeatureSheets.dp(activity, 4)
        );
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0x443b82f6);
        badgeBg.setCornerRadius(FeatureSheets.dp(activity, 12));
        badgeBg.setStroke(FeatureSheets.dp(activity, 1), 0x8860a5fa);
        views.cacheBadge.setBackground(badgeBg);
        views.cacheBadge.setVisibility(View.GONE);
        metaRow.addView(views.cacheBadge);

        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        metaParams.bottomMargin = FeatureSheets.dp(activity, 12);
        root.addView(metaRow, metaParams);

        views.banner = FeatureSheets.column(activity);
        views.banner.setVisibility(View.GONE);
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        bannerParams.bottomMargin = FeatureSheets.dp(activity, 12);
        root.addView(views.banner, bannerParams);

        views.content = FeatureSheets.column(activity);
        root.addView(views.content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        startLoad(activity, session, views, trackUri, false);
    }

    private static void hideTrackChangedBanner(SheetViews views) {
        if (views.banner != null) {
            views.banner.setVisibility(View.GONE);
            views.banner.removeAllViews();
        }
    }

    private static void showTrackChangedBanner(
            Activity activity,
            TrackCredits.CreditsSession session,
            SheetViews views,
            TrackSnapshot nextTrack,
            long bannerRevision
    ) {
        views.banner.removeAllViews();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x443a4158);
        bg.setCornerRadius(FeatureSheets.dp(activity, 14));
        bg.setStroke(FeatureSheets.dp(activity, 1), 0xff727b91);
        views.banner.setBackground(bg);
        int pad = FeatureSheets.dp(activity, 12);
        views.banner.setPadding(pad, pad, pad, pad);

        TextView notice = FeatureSheets.text(
                activity,
                stringOr(R.string.song_credits_track_changed, "Playback moved to another song."),
                14
        );
        views.banner.addView(notice);

        if (TrackCredits.isValidTrackUri(nextTrack.uri)) {
            Button loadButton = FeatureSheets.button(
                    activity,
                    stringOr(R.string.song_credits_load_current, "Load current song"),
                    () -> {
                        TrackSnapshot live = extractTrackSnapshot(
                                References.playerState == null ? null : References.playerState.get()
                        );
                        TrackCredits.CreditsSession.LoadCurrentDecision decision =
                                session.revalidateLoadCurrentSong(bannerRevision, nextTrack.uri, live.uri);
                        if (!decision.allowed) {
                            if (decision.showBanner) {
                                showTrackChangedBanner(activity, session, views, live, decision.currentRevision);
                            } else {
                                hideTrackChangedBanner(views);
                            }
                            return;
                        }
                        hideTrackChangedBanner(views);
                        views.trackTitleView.setText(nonBlankOr(live.title, nonBlankOr(nextTrack.title, decision.targetTrackUri)));
                        String artistSource = !live.artist.trim().isEmpty() ? live.artist : nextTrack.artist;
                        String artistText = artistSource == null ? "" : artistSource.trim();
                        views.trackArtistView.setText(artistText);
                        views.trackArtistView.setVisibility(artistText.isEmpty() ? View.GONE : View.VISIBLE);
                        startLoad(activity, session, views, decision.targetTrackUri, false);
                    }
            );
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.topMargin = FeatureSheets.dp(activity, 8);
            views.banner.addView(loadButton, lp);
        }

        views.banner.setVisibility(View.VISIBLE);
    }

    private static void startLoad(
            Activity activity,
            TrackCredits.CreditsSession session,
            SheetViews views,
            String recordingUri,
            boolean forceRefresh
    ) {
        TrackCredits.RequestToken token = session.beginRequest(recordingUri);
        if (!session.isCurrent(token)) {
            return;
        }

        views.cacheBadge.setVisibility(View.GONE);
        views.content.removeAllViews();
        TextView loading = FeatureSheets.text(
                activity,
                stringOr(R.string.song_credits_loading, "Loading song credits…"),
                15
        );
        loading.setTextColor(0xffbec5d3);
        loading.setPadding(0, FeatureSheets.dp(activity, 12), 0, FeatureSheets.dp(activity, 12));
        views.content.addView(loading);

        EXECUTOR.execute(() -> {
            if (!session.isCurrent(token)) {
                return;
            }
            TrackCredits.LookupResult result = CLIENT.fetch(
                    recordingUri,
                    forceRefresh,
                    cancel -> session.attachCancellation(token, cancel)
            );
            MAIN.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed() || !session.markResultDelivered(token)) {
                    return;
                }
                renderResult(activity, session, views, recordingUri, result);
            });
        });
    }

    private static void renderResult(
            Activity activity,
            TrackCredits.CreditsSession session,
            SheetViews views,
            String recordingUri,
            TrackCredits.LookupResult result
    ) {
        views.cacheBadge.setVisibility(result.fromCache ? View.VISIBLE : View.GONE);
        views.content.removeAllViews();

        if (result.status == TrackCredits.Status.LOADED) {
            renderLoaded(activity, session, views, recordingUri, result.data);
        } else if (result.status == TrackCredits.Status.CONFIRMED_EMPTY) {
            renderStatusCard(
                    activity,
                    session,
                    views,
                    recordingUri,
                    stringOr(R.string.song_credits_empty, "No credits are listed for this song."),
                    null,
                    stringOr(R.string.song_credits_refresh, "Refresh")
            );
        } else if (result.status == TrackCredits.Status.UNSUPPORTED) {
            renderStatusCard(
                    activity,
                    session,
                    views,
                    recordingUri,
                    stringOr(R.string.song_credits_unsupported,
                            "Song credits are not available in a supported format for this song."),
                    result.reasonCode.isEmpty() ? null : "Status: " + result.reasonCode,
                    stringOr(R.string.song_credits_retry, "Retry")
            );
        } else {
            String message = result.userMessage.isEmpty()
                    ? stringOr(R.string.song_credits_transient_error,
                            "Could not load song credits right now. Check your connection and try again.")
                    : result.userMessage;
            String detail = null;
            if ("rate_limited".equals(result.reasonCode) && result.retryAfterMs > 0L) {
                long seconds = Math.max(1L, (result.retryAfterMs + 999L) / 1000L);
                detail = "Retry available in about " + seconds + "s.";
            }
            renderStatusCard(
                    activity,
                    session,
                    views,
                    recordingUri,
                    message,
                    detail,
                    stringOr(R.string.song_credits_retry, "Retry")
            );
        }
    }

    private static void renderLoaded(
            Activity activity,
            TrackCredits.CreditsSession session,
            SheetViews views,
            String recordingUri,
            TrackCredits.CreditsData data
    ) {
        for (TrackCredits.RoleGroup group : data.roleGroups) {
            LinearLayout card = createCard(activity);

            TextView heading = FeatureSheets.text(activity, group.title, 13);
            heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            heading.setTextColor(0xffb8c4d9);
            LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            headingParams.bottomMargin = FeatureSheets.dp(activity, 8);
            card.addView(heading, headingParams);

            for (TrackCredits.Contributor contributor : group.contributors) {
                String displayName = contributor.subroles.isEmpty()
                        ? contributor.name
                        : contributor.name + " · " + String.join(", ", contributor.subroles);
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                );
                rowParams.bottomMargin = FeatureSheets.dp(activity, 6);

                if (TrackCredits.resolveNavigableArtistUri(contributor) != null) {
                    Button linkButton = FeatureSheets.button(
                            activity,
                            displayName + "  ›",
                            () -> handleArtistNavigation(activity, session, contributor)
                    );
                    linkButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    card.addView(linkButton, rowParams);
                } else {
                    TextView plainRow = FeatureSheets.text(activity, displayName, 15);
                    plainRow.setClickable(false);
                    plainRow.setFocusable(false);
                    plainRow.setPadding(
                            FeatureSheets.dp(activity, 4),
                            FeatureSheets.dp(activity, 6),
                            FeatureSheets.dp(activity, 4),
                            FeatureSheets.dp(activity, 6)
                    );
                    card.addView(plainRow, rowParams);
                }
            }
            views.content.addView(card);
        }

        if (!data.sources.isEmpty()) {
            TextView sourcesView = FeatureSheets.text(
                    activity,
                    "Source: " + String.join(", ", data.sources),
                    12
            );
            sourcesView.setTextColor(0xff9ba4b5);
            LinearLayout.LayoutParams sourceParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            sourceParams.topMargin = FeatureSheets.dp(activity, 4);
            sourceParams.bottomMargin = FeatureSheets.dp(activity, 12);
            views.content.addView(sourcesView, sourceParams);
        }

        Button refreshButton = FeatureSheets.button(
                activity,
                stringOr(R.string.song_credits_refresh, "Refresh"),
                () -> startLoad(activity, session, views, recordingUri, true)
        );
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        refreshParams.topMargin = FeatureSheets.dp(activity, 4);
        views.content.addView(refreshButton, refreshParams);
    }

    private static void renderStatusCard(
            Activity activity,
            TrackCredits.CreditsSession session,
            SheetViews views,
            String recordingUri,
            String message,
            String detail,
            String actionLabel
    ) {
        LinearLayout card = createCard(activity);
        TextView messageView = FeatureSheets.text(activity, message, 15);
        card.addView(messageView);

        if (detail != null && !detail.isEmpty()) {
            TextView detailView = FeatureSheets.text(activity, detail, 12);
            detailView.setTextColor(0xff9ba4b5);
            LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            detailParams.topMargin = FeatureSheets.dp(activity, 6);
            card.addView(detailView, detailParams);
        }

        Button actionButton = FeatureSheets.button(
                activity,
                actionLabel,
                () -> startLoad(activity, session, views, recordingUri, true)
        );
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        buttonParams.topMargin = FeatureSheets.dp(activity, 12);
        card.addView(actionButton, buttonParams);

        views.content.addView(card);
    }

    private static LinearLayout createCard(Activity activity) {
        LinearLayout card = FeatureSheets.column(activity);
        int pad = FeatureSheets.dp(activity, 12);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x332d3449);
        bg.setCornerRadius(FeatureSheets.dp(activity, 14));
        card.setBackground(bg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        params.bottomMargin = FeatureSheets.dp(activity, 10);
        card.setLayoutParams(params);
        return card;
    }

    private static void handleArtistNavigation(
            Activity activity,
            TrackCredits.CreditsSession session,
            TrackCredits.Contributor contributor
    ) {
        TrackCredits.ArtistNavigationOutcome outcome = TrackCredits.openArtist(
                contributor,
                artistUri -> openSpotifyArtist(activity, session, artistUri)
        );
        if (outcome == TrackCredits.ArtistNavigationOutcome.NO_USABLE_ID
                || outcome == TrackCredits.ArtistNavigationOutcome.LAUNCH_FAILED) {
            FeatureSheets.toast(stringOr(R.string.song_credits_artist_unavailable,
                    "Could not open this artist page in Spotify."));
        }
    }

    private static boolean openSpotifyArtist(
            Activity activity,
            TrackCredits.CreditsSession session,
            String artistUri
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        try {
            Intent intent = NavigationIntents.create(activity, artistUri, "spotify");
            if (intent == null) {
                return false;
            }
            session.close();
            FeatureSheets.close();
            activity.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static TrackSnapshot extractTrackSnapshot(Object playerState) {
        if (playerState == null) {
            return TrackSnapshot.EMPTY;
        }
        try {
            Object rawTrack = XposedHelpers.callMethod(playerState, "track");
            if (rawTrack == null) {
                return TrackSnapshot.EMPTY;
            }
            Object track = unwrapOptional(rawTrack);
            if (track == null) {
                return TrackSnapshot.EMPTY;
            }
            Object uriObj = XposedHelpers.callMethod(track, "uri");
            String uri = uriObj instanceof String s ? s : null;
            String title = "";
            String artist = "";
            try {
                Object metadataObj = XposedHelpers.callMethod(track, "metadata");
                if (metadataObj instanceof Map<?, ?> metadata) {
                    Object t = metadata.get("title");
                    Object a = metadata.get("artist_name");
                    if (t != null) title = String.valueOf(t);
                    if (a != null) artist = String.valueOf(a);
                }
            } catch (Throwable ignored) {
                // Metadata is optional for track-change detection.
            }
            return new TrackSnapshot(uri, title, artist);
        } catch (Throwable ignored) {
            return TrackSnapshot.EMPTY;
        }
    }

    private static Object unwrapOptional(Object candidate) {
        try {
            return Optionals.get(candidate);
        } catch (Throwable ignored) {
            return candidate;
        }
    }

    private static String stringOr(int resId, String fallback) {
        String value = References.getString(resId);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    private static String nonBlankOr(String preferred, String fallback) {
        if (preferred != null && !preferred.trim().isEmpty()) {
            return preferred.trim();
        }
        return fallback == null ? "" : fallback;
    }

    private static final class SheetViews {
        TextView trackTitleView;
        TextView trackArtistView;
        TextView cacheBadge;
        LinearLayout banner;
        LinearLayout content;
    }

    private static final class TrackSnapshot {
        static final TrackSnapshot EMPTY = new TrackSnapshot(null, "", "");
        final String uri;
        final String title;
        final String artist;

        TrackSnapshot(String uri, String title, String artist) {
            this.uri = uri;
            this.title = title;
            this.artist = artist;
        }
    }
}
