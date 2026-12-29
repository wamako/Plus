import React, { useEffect, useMemo, useRef, useState } from "react";
import { View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient } from "../../shared/data.mjs";
import { normalizeTrack, csv } from "../../shared/model.mjs";
import { ListeningTracker, SESSION_LIMIT_LABEL, aggregate, playsCsv } from "../../shared/stats.mjs";
import {
  AUDIO_FEATURES_CACHE_KEY,
  buildLocalRecap,
  exportRecapJson,
  exportRecapCsv,
  deleteLocalHistory,
} from "../../shared/stats-recap.mjs";
import {
  ListenBrainzSync,
  previewListenBrainzImport,
  mergeImportedListens,
} from "../../shared/service-sync.mjs";
import {
  RECCOBEATS_DISCLOSURE,
  fetchAudioFeaturesBatch,
} from "../../shared/audio-features.mjs";
import { RatingsStore, StatsBridge } from "../../shared/suite-store.mjs";
import { LOCAL_COLLECTION_LABELS, projectDiscoveryView } from "../../shared/local-discovery.mjs";
import { Cache } from "../../shared/net.mjs";
import { sanitizeExternalUrl } from "../../shared/links-media.mjs";
import {
  WatchlistStore,
  fetchFreshReleases,
  matchWatchlistReleases,
} from "../../shared/release-watchlist.mjs";
import {
  Page,
  Label,
  Field,
  Button,
  Choices,
  Toggle,
  register,
  useTask,
  Status,
  palette,
  useTextSetting,
  TrackRatingRow,
} from "../../shared/ui";
const client = new DataClient(S);
const ratingsStore = new RatingsStore(S.Platform.Storage);
const statsBridge = new StatsBridge(S.Platform.Storage);
const watchlistStore = new WatchlistStore(S.Platform.Storage);
const freshReleasesCache = new Cache(S.Platform.Storage, "release-watchlist-cache-v1", 2);
const lbSync = new ListenBrainzSync({ storage: S.Platform.Storage });
const tracker = new ListeningTracker(
  S.Platform.Storage.get("listening-history-v1") || {},
);
let enabled = S.Platform.Storage.get<boolean>("tracking-enabled") === true;
let timer: ReturnType<typeof setInterval> | undefined,
  lastSave = 0,
  trackingError = "";
try {
  statsBridge.syncFromEvents(tracker.data.events);
} catch {
  // Initial summary sync is best-effort.
}
function save() {
  S.Platform.Storage.set("listening-history-v1", tracker.snapshot());
  statsBridge.syncFromEvents(tracker.data.events);
  try {
    lbSync.enqueueQualifiedEvents(tracker.data.events);
    void lbSync.maybeAutoFlush().catch(() => {});
  } catch {
    // Best-effort local enqueue and opt-in auto-flush.
  }
  lastSave = Date.now();
}
function poll() {
  try {
    const state = S.Player.getState(),
      raw = S.Player.getCurrentTrack();
    // Transient missing metadata must not manufacture another play of the same track.
    if (!raw?.uri || raw.uri !== state.trackUri) return;
    tracker.sample(
      {
        uid: typeof (state as any)?.uid === "string" ? (state as any).uid : (typeof (raw as any)?.uid === "string" ? (raw as any).uid : ""),
        track: normalizeTrack({ ...raw, explicit: undefined }),
        positionMs: state.positionMs,
        isPlaying: state.isPlaying,
        isPaused: state.isPaused,
        isBuffering: state.isBuffering,
      },
      Date.now(),
    );
    if (Date.now() - lastSave >= 10000) save();
    trackingError = "";
  } catch {
    trackingError =
      "Tracking paused by an unavailable player or storage bridge. No synthetic plays were added.";
    tracker.pause();
  }
}
function toggle(value: boolean) {
  S.Platform.Storage.set("tracking-enabled", value);
  enabled = value;
  if (timer) {
    clearInterval(timer);
    timer = undefined;
  }
  if (value) {
    poll();
    timer = setInterval(poll, 2000);
  } else {
    tracker.pause();
    save();
  }
}
if (enabled) toggle(true);
S.Events.on("trackSeeked", () => tracker.markSeek());
const minutes = (ms: number) => `${Math.round(ms / 60000)} min`;
function App() {
  const [active, setActive] = useState(enabled),
    [range, setRange] = useState("month"),
    [kind, setKind] = useState("tracks"),
    [provider, setProvider] = useState("local"),
    [remote, setRemote] = useState<any[] | null>(null),
    [tick, setTick] = useState(0),
    task = useTask();
  const userSetting = useTextSetting("provider-user", "Provider username", value => value && value.length <= 256 && !/[\x00-\x1f]/.test(value) ? "" : "Enter your public provider username."),
    keySetting = useTextSetting("lastfm-key", "Last.fm API key", value => !value || /^[0-9a-f]{32}$/i.test(value) ? "" : "Paste only your 32-character Last.fm API key, then save.");
  useEffect(() => {
    const id = setInterval(() => setTick((n) => n + 1), 10000);
    return () => clearInterval(id);
  }, []);
  const [ratingTick, setRatingTick] = useState(0);
  const [watchTick, setWatchTick] = useState(0);
  const [watchArtistInput, setWatchArtistInput] = useState("");
  const watchArtistDraftRef = useRef("");
  const [freshReleases, setFreshReleases] = useState<any[] | null>(null);
  const [freshMeta, setFreshMeta] = useState<{ fromCache: boolean; fetchedAt: number } | null>(null);
  const watchlistTask = useTask();
  const [recapWindow, setRecapWindow] = useState("month");
  const [confirmDeleteHistory, setConfirmDeleteHistory] = useState(false);
  const [recapStatus, setRecapStatus] = useState("");
  const recapEnrichTask = useTask();
  const [lbTick, setLbTick] = useState(0);
  const [tokenInput, setTokenInput] = useState("");
  const tokenDraftRef = useRef("");
  const [showQueueInspector, setShowQueueInspector] = useState(false);
  const [importInput, setImportInput] = useState("");
  const importDraftRef = useRef("");
  const [importPreview, setImportPreview] = useState<any | null>(null);
  const lbTask = useTask();
  const recap = useMemo(() => {
    let cachedAudioFeatures: any = null;
    try {
      cachedAudioFeatures = S.Platform.Storage.get(AUDIO_FEATURES_CACHE_KEY);
    } catch {
      cachedAudioFeatures = null;
    }
    return buildLocalRecap(tracker.data.events, {
      window: recapWindow,
      nowMs: Date.now(),
      audioFeatures: cachedAudioFeatures,
      topLimit: 5,
    });
  }, [recapWindow, tick, active]);
  const lbState = useMemo(() => lbSync.getQueueState(), [lbTick, tick, active]);
  function exportRecap(asJson: boolean) {
    try {
      const text = asJson ? exportRecapJson(recap) : exportRecapCsv(recap);
      if (text.length > 1000000) {
        throw new Error("Recap export exceeds the safe clipboard limit.");
      }
      S.Platform.Clipboard.writeText(text);
      setRecapStatus(asJson ? "Recap JSON copied to clipboard." : "Recap CSV copied to clipboard.");
    } catch (e) {
      setRecapStatus(e instanceof Error ? e.message : "Recap export failed.");
    }
  }
  const watchedArtists = useMemo(() => watchlistStore.list(), [watchTick, tick]);
  const matchedReleases = useMemo(
    () => (freshReleases ? matchWatchlistReleases(watchedArtists, freshReleases) : []),
    [watchedArtists, freshReleases],
  );
  const stats = useMemo(
    () =>
      aggregate(tracker.data.events, {
        after:
          range === "all"
            ? 0
            : Date.now() - (range === "week" ? 7 : 30) * 86400000,
      }),
    [range, tick, active],
  );
  const forgottenRows = useMemo(
    () =>
      provider === "local" && kind === "forgotten"
        ? statsBridge.forgottenFavorites(30, Date.now(), ratingsStore).slice(0, 50)
        : [],
    [provider, kind, tick, active, ratingTick],
  );
  const smartCollectionRows = useMemo(
    () =>
      provider === "local" && ["highly_rated", "frequently_skipped", "long_unheard_favorites"].includes(kind)
        ? projectDiscoveryView(S.Platform.Storage, [], { view: kind, nowMs: Date.now() }).tracks.slice(0, 50)
        : [],
    [provider, kind, tick, active, ratingTick],
  );
  const rows =
    provider === "local"
      ? kind === "forgotten"
        ? forgottenRows
        : ["highly_rated", "frequently_skipped", "long_unheard_favorites"].includes(kind)
          ? smartCollectionRows
          : ((stats as any)[kind] || []).slice(0, 50)
      : remote || [];
  function exportData(json: boolean) {
    try {
      save();
      const text =
        provider === "local"
          ? json
            ? JSON.stringify(tracker.snapshot(), null, 2)
            : playsCsv(tracker.data.events)
          : json
            ? JSON.stringify(rows, null, 2)
            : csv(rows, ["title", "artist", "count", "listenedMs", "uri"]);
      if (text.length > 1000000)
        throw new Error(
          "Export exceeds the safe clipboard limit. The full local history remains saved privately.",
        );
      S.Platform.Clipboard.writeText(text);
      task.setStatus("Copied to clipboard.");
    } catch (e) {
      task.setStatus(e instanceof Error ? e.message : "Export failed.");
    }
  }
  function update(fn: () => void) {
    if (task.busy) task.cancel();
    setRemote(null);
    fn();
  }
  return (
    <Page title="Listening Stats · Android">
      <Label muted>
        Local tracking starts only when enabled below. Existing Spotify history
        is not imported. Statistics count time observed while this module is
        running; Spotify Connect, sleeping processes, and skipped sampling
        intervals may be missing.
      </Label>
      <Toggle
        label="Record listening locally"
        value={active}
        onChange={(value) => {
          try {
            toggle(value);
            setActive(value);
            setTick((n) => n + 1);
          } catch {
            task.setStatus("Could not update local tracking settings.");
          }
        }}
      />
      <Label muted>
        {trackingError ||
          "A play qualifies after 30 seconds, or 90% of a shorter track. Seeking is not listening time."}
      </Label>
      <Choices
        value={provider}
        onChange={(v) =>
          update(() => {
            setProvider(v);
            if (v !== "local" && ["forgotten", "highly_rated", "frequently_skipped", "long_unheard_favorites"].includes(kind)) setKind("tracks");
          })
        }
        items={[
          ["local", "This device"],
          ["lastfm", "Last.fm"],
          ["statsfm", "Stats.fm"],
        ]}
      />
      <Choices
        value={range}
        onChange={(v) => update(() => setRange(v))}
        items={[
          ["week", "7 days"],
          ["month", "30 days / provider month"],
          ["all", "All retained history"],
        ]}
      />
      <Choices
        value={kind}
        onChange={(v) => update(() => setKind(v))}
        items={[
          ["tracks", "Top tracks"],
          ["artists", "Top artists"],
          ["albums", "Top albums"],
          ...(provider === "local"
            ? ([
                ["forgotten", "Forgotten favorites (30d+)"],
                ["highly_rated", "Highly rated (8★+)"],
                ["frequently_skipped", "Frequently skipped"],
                ["long_unheard_favorites", "Long-unheard (45d+)"],
              ] as [string, string][])
            : []),
        ]}
      />
      {provider === "local" ? (
        <View>
          <Label large>
            {stats.plays} qualifying plays · {minutes(stats.listenedMs)}
          </Label>
          <Label muted>
            {stats.events} sessions in this view. Retains at most {SESSION_LIMIT_LABEL} sessions. Artist totals use the primary artist label exposed by the
            host.
          </Label>
          <Label large>Daily listening · last 31 active days in range</Label>
          {Object.entries(stats.days)
            .sort(([a], [b]) => a.localeCompare(b))
            .slice(-31)
            .map(([day, ms]) => (
              <View key={day} style={{ marginBottom: 8 }}>
                <Label muted>
                  {day} · {minutes(Number(ms))}
                </Label>
                <View
                  style={{
                    height: 8,
                    backgroundColor: palette.accent,
                    width: `${Math.max(1, (100 * Number(ms)) / Math.max(...Object.values(stats.days).map(Number), 1))}%`,
                    borderRadius: 4,
                  }}
                />
              </View>
            ))}
          <Label large>Day of week</Label>
          {stats.weekdays.map((ms: number, i: number) => (
            <Label key={i} muted>
              {["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"][i]} ·{" "}
              {minutes(ms)}
            </Label>
          ))}
        </View>
      ) : (
        <View>
          <Field
            label={`Your public ${provider === "lastfm" ? "Last.fm" : "Stats.fm"} username`}
            value={userSetting.value}
            onChange={(v) => update(() => userSetting.change(v))}
          />
          {provider === "lastfm" ? (
            <Field
              label="Your Last.fm API key"
              secret
              value={keySetting.value}
              onChange={(v) => update(() => keySetting.change(v))}
            />
          ) : null}
          <Label muted>
            This request sends your entered username to the selected provider.
            Last.fm also receives your API key. Spotify credentials are never
            sent to these services. Providers may use calendar months or
            different time zones.
          </Label>
          <Button
            title="Save provider settings"
            onPress={() => {
              const userSaved = userSetting.save(), keySaved = keySetting.save();
              task.setStatus(userSaved && keySaved ? "Provider settings saved in this extension." : "Check the setting feedback below.");
            }}
          />
          {userSetting.status ? <Label muted>{userSetting.status}</Label> : null}
          {keySetting.status ? <Label muted>{keySetting.status}</Label> : null}
          <Button
            title="Fetch rankings"
            disabled={task.busy}
            onPress={() =>
              task.run(
                () => client.top(provider, userSetting.savedValue, keySetting.savedValue, range, kind),
                setRemote,
              )
            }
          />
          <Button
            title="Remove saved provider settings"
            onPress={() => {
              userSetting.clear();
              keySetting.clear();
              setRemote(null);
            }}
          />
        </View>
      )}
      <Status task={task} />
      <Label large>
        {kind === "forgotten"
          ? "Forgotten favorites (30+ days since last play)"
          : (LOCAL_COLLECTION_LABELS as Record<string, string>)[kind] || `Top ${kind}`}
      </Label>
      {rows.length ? (
        rows.map((row: any, i: number) => {
          const rating =
            row.rating ??
            (row.uri && /^spotify:track:/.test(row.uri)
              ? ratingsStore.get(row.uri)
              : null);
          const playCount = row.count ?? row.playCount;
          const isCollectionKind =
            kind === "forgotten" ||
            kind === "highly_rated" ||
            kind === "frequently_skipped" ||
            kind === "long_unheard_favorites";
          return (
            <View
              key={`${row.uri || row.title}:${i}`}
              style={{
                padding: 12,
                marginBottom: 6,
                backgroundColor: palette.card,
                borderRadius: 10,
              }}
            >
              <Label>
                {i + 1}. {row.title}
              </Label>
              <Label muted>
                {row.artist}
                {row.artist ? " · " : ""}
                {playCount == null
                  ? "Play count not supplied"
                  : `${playCount} plays`}
                {row.listenedMs == null ? "" : ` · ${minutes(row.listenedMs)}`}
                {rating != null ? ` · ★ ${rating}/10` : ""}
                {row.daysAgo != null ? ` · ${row.daysAgo}d ago` : ""}
              </Label>
              {row.collectionDetail ? (
                <Label muted>{row.collectionDetail}</Label>
              ) : null}
              {row.uri ? (
                <View>
                  <Button
                    title="Open in Spotify"
                    onPress={() => S.Navigation.openSpotify(row.uri)}
                  />
                  {isCollectionKind ? (
                    <Button
                      title="Queue track"
                      onPress={() => {
                        try {
                          S.Queue.add(row.uri);
                          task.setStatus(`Queued "${row.title}".`);
                        } catch {
                          task.setStatus("Could not queue track right now.");
                        }
                      }}
                    />
                  ) : null}
                  {provider === "local" && /^spotify:track:/.test(row.uri) ? (
                    <TrackRatingRow
                      uri={row.uri}
                      title={row.title}
                      artist={row.artist}
                      currentRating={rating}
                      onChange={() => setRatingTick((n) => n + 1)}
                    />
                  ) : null}
                </View>
              ) : null}
            </View>
          );
        })
      ) : (
        <Label muted>
          {provider === "local"
            ? kind === "forgotten"
              ? "No forgotten favorites yet. Rate tracks 7★+ or build local play history over 30 days."
              : kind === "highly_rated"
                ? "No tracks rated 8★+ yet. Rate songs in Listening Stats, Playlist Plus, or Queue & Bookmarks+."
                : kind === "frequently_skipped"
                  ? "No frequently skipped songs recorded yet."
                  : kind === "long_unheard_favorites"
                    ? "No long-unheard favorites (45+ days) yet."
                    : "No recorded listening in this range yet. Enable tracking and play music."
            : "Fetch a ranking to display results."}
        </Label>
      )}
      <Button
        title="Copy statistics as CSV"
        onPress={() => exportData(false)}
      />
      <Button
        title="Copy statistics as JSON"
        onPress={() => exportData(true)}
      />
      <Label muted>
        Exports use the Android clipboard. Local exports contain all retained
        sessions; remote exports contain the displayed top 50.
      </Label>
      <Label large>Recaps &amp; Taste Summary</Label>
      <Label muted>
        Private on-device recap built from your retained local listening history
        and optional cached audio features. No network requests are made.
      </Label>
      <Choices
        value={recapWindow}
        onChange={(v) => {
          setRecapWindow(v);
          setRecapStatus("");
        }}
        items={[
          ["week", "7 days"],
          ["month", "30 days"],
          ["year", "1 year"],
          ["all", "All time"],
        ]}
      />
      <View
        style={{
          padding: 12,
          marginBottom: 8,
          backgroundColor: palette.card,
          borderRadius: 10,
        }}
      >
        <Label large>
          {recap.totalPlays} plays · {minutes(recap.totalListenedMs)}
        </Label>
        <Label muted>
          {recap.uniqueTracks} unique tracks · {recap.uniqueArtists} unique artists ·{" "}
          {recap.activeDays} active days
        </Label>
        <Label muted>
          Streak: {recap.streaks.currentDays}d current · {recap.streaks.longestDays}d longest
          {recap.peakHour != null
            ? ` · Peak hour: ${String(recap.peakHour.hour).padStart(2, "0")}:00`
            : ""}
        </Label>
        {recap.tasteSummary ? (
          <Label muted>
            Taste summary ({recap.tasteSummary.moodLabel}):
            {recap.tasteSummary.avgBpm != null ? ` ${recap.tasteSummary.avgBpm} BPM` : ""}
            {recap.tasteSummary.avgEnergy != null
              ? ` · Energy ${Math.round(recap.tasteSummary.avgEnergy * 100)}%`
              : ""}
            {recap.tasteSummary.avgValence != null
              ? ` · Valence ${Math.round(recap.tasteSummary.avgValence * 100)}%`
              : ""}
            {` (${recap.tasteSummary.matchedTracks} ${recap.tasteSummary.matchedTracks === 1 ? "track" : "tracks"})`}
          </Label>
        ) : null}
        {recap.topTracks.length ? (
          <Label muted>
            Top track: {recap.topTracks[0].title} — {recap.topTracks[0].artist} ({recap.topTracks[0].plays} plays)
          </Label>
        ) : null}
        {recap.topArtists.length ? (
          <Label muted>
            Top artist: {recap.topArtists[0].artist} ({recap.topArtists[0].plays} plays)
          </Label>
        ) : null}
        {recap.rediscoveries.length ? (
          <Label muted>
            Rediscovery: {recap.rediscoveries[0].title} — {recap.rediscoveries[0].artist} (back after{" "}
            {recap.rediscoveries[0].gapDays}d)
          </Label>
        ) : null}
      </View>
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Enrich Recap Tracks (ReccoBeats)"
          disabled={recapEnrichTask.busy || recap.totalPlays === 0}
          onPress={() => {
            setRecapStatus("");
            const recapTracks = tracker.data.events
              .filter((e: any) => e?.play && /^spotify:track:/.test(String(e?.uri || "")))
              .map((e: any) => ({ uri: e.uri }));
            recapEnrichTask.run(
              (job, progress) =>
                fetchAudioFeaturesBatch(recapTracks, {
                  request: client.request,
                  storage: S.Platform.Storage,
                  job,
                  progress,
                  maxUncached: 200,
                }),
              (res) => {
                setTick((n) => n + 1);
                const remNote = res.remainingUncached > 0 ? ` · ${res.remainingUncached} uncached remaining` : "";
                if (res.cancelled) {
                  setRecapStatus(`Cancelled. Saved ${res.fetchedCount} track(s) permanently${remNote}.`);
                } else if (res.rateLimited) {
                  const waitSec = Math.max(1, Math.ceil((res.retryAfterMs || 30000) / 1000));
                  setRecapStatus(`ReccoBeats rate limit (retry in ${waitSec}s). Saved ${res.fetchedCount} new, ${res.cachedCount} cached${remNote}.`);
                } else {
                  setRecapStatus(`Saved audio features: ${res.fetchedCount} new, ${res.cachedCount} cached${remNote}.`);
                }
              },
              { deliverCancelled: true },
            );
          }}
        />
        <Button title="Export Recap JSON" onPress={() => exportRecap(true)} />
        <Button title="Export Recap CSV" onPress={() => exportRecap(false)} />
        {!confirmDeleteHistory ? (
          <Button
            title="Delete Local History"
            onPress={() => {
              setConfirmDeleteHistory(true);
              setRecapStatus("Confirm below to permanently delete local listening history and recap data.");
            }}
          />
        ) : (
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
            <Button
              title="Confirm Delete History"
              onPress={() => {
                try {
                  const res = deleteLocalHistory(S.Platform.Storage, {
                    confirmed: true,
                    tracker,
                    statsBridge,
                  });
                  setConfirmDeleteHistory(false);
                  setImportPreview(null);
                  setTick((n) => n + 1);
                  setRecapStatus(`Deleted ${res.deletedEvents} local listening session(s).`);
                } catch (e) {
                  setRecapStatus(e instanceof Error ? e.message : "Could not delete local history.");
                }
              }}
            />
            <Button
              title="Cancel"
              onPress={() => {
                setConfirmDeleteHistory(false);
                setRecapStatus("Deletion cancelled.");
              }}
            />
          </View>
        )}
      </View>
      <Status task={recapEnrichTask} />
      {recapStatus ? <Label muted>{recapStatus}</Label> : null}
      <Label muted>{RECCOBEATS_DISCLOSURE}</Label>
      <Label large>ListenBrainz (Opt-in)</Label>
      <Label muted>
        External-request disclosure: Disabled by default. When enabled and you
        press Flush Now (or enable Auto-flush below), qualified Spotify tracks
        (title, artist, album, timestamp, duration, and Spotify track ID) are
        sent to https://api.listenbrainz.org/1/submit-listens using your
        encrypted user token. Spotify credentials are never sent. Zero automatic
        network calls occur when disabled or unconfigured.
      </Label>
      <Toggle
        label="Enable ListenBrainz scrobbling (opt-in)"
        value={lbState.enabled}
        onChange={(value) => {
          lbSync.setEnabled(value, { existingEvents: value ? tracker.data.events : null });
          setLbTick((n) => n + 1);
          lbTask.setStatus(
            value
              ? "ListenBrainz scrobbling enabled for new plays. Press Flush Now (or Queue Existing Local History) to submit."
              : "ListenBrainz scrobbling disabled.",
          );
        }}
      />
      <Toggle
        label="Auto-flush queued listens (opt-in)"
        value={lbState.autoFlush}
        onChange={(value) => {
          lbSync.setAutoFlush(value);
          setLbTick((n) => n + 1);
          lbTask.setStatus(
            value
              ? "Auto-flush enabled. New qualified plays will submit automatically while ListenBrainz is enabled and configured."
              : "Auto-flush disabled. Use Flush Now to submit manually.",
          );
        }}
      />
      <Label muted>
        Token status: {lbState.hasToken ? "Configured" : "Not set"}
        {!lbState.available ? " (native bridge unavailable)" : ""}
      </Label>
      <Field
        label="ListenBrainz User Token"
        secret
        value={tokenInput}
        onChange={(text) => {
          if (typeof text !== "string") return;
          tokenDraftRef.current = text;
          setTokenInput(text);
        }}
      />
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Save Token"
          onPress={() => {
            const draft = tokenDraftRef.current;
            tokenDraftRef.current = "";
            setTokenInput("");
            const res = lbSync.saveToken(draft);
            setLbTick((n) => n + 1);
            lbTask.setStatus(
              res.ok
                ? "ListenBrainz token saved securely."
                : res.error || "Could not save ListenBrainz token.",
            );
          }}
        />
        <Button
          title="Clear Token"
          onPress={() => {
            tokenDraftRef.current = "";
            setTokenInput("");
            lbSync.clearToken();
            setLbTick((n) => n + 1);
            lbTask.setStatus("ListenBrainz token cleared.");
          }}
        />
      </View>
      <Label muted>
        Queue: {lbState.counts.pending} pending · {lbState.counts.sent} sent ·{" "}
        {lbState.counts.failed} failed · {lbState.counts.unknown} unknown
        {lbState.counts.dropped > 0 ? ` · ${lbState.counts.dropped} dropped (500 max)` : ""}
      </Label>
      {lbState.authHalted ? (
        <Label muted>
          Retries halted: {lbState.authHaltedReason || "Token rejected (401/403). Save a new token to resume."}
        </Label>
      ) : null}
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Flush Now"
          disabled={lbTask.busy || !lbState.enabled || !lbState.hasToken || lbState.authHalted}
          onPress={() =>
            lbTask.run(
              async (job, progress) => {
                lbSync.enqueueQualifiedEvents(tracker.data.events);
                return lbSync.flushListens(job, progress);
              },
              (res) => {
                setLbTick((n) => n + 1);
                const partialPrefix = res.sent > 0 ? `Flushed ${res.sent} listen(s); ` : "";
                if (res.ok) {
                  lbTask.setStatus(
                    res.sent > 0
                      ? `Flushed ${res.sent} listen(s) to ListenBrainz.`
                      : "No pending listens to flush.",
                  );
                } else if (res.reason === "unauthorized") {
                  lbTask.setStatus(`${partialPrefix}ListenBrainz rejected the token (401/403). Retries halted until token is updated.`);
                } else if (res.reason === "rate_limited" || res.reason === "cooldown") {
                  lbTask.setStatus(
                    `${partialPrefix}Rate limited. Retry available in ${Math.max(1, Math.ceil((res.retryAfterMs || 0) / 1000))}s.`,
                  );
                } else if (res.reason === "unknown") {
                  lbTask.setStatus(`${partialPrefix}Submission timed out. Affected listens were marked unknown and will not auto-retry.`);
                } else if (res.reason === "bad_request") {
                  lbTask.setStatus(`${partialPrefix}ListenBrainz rejected ${res.failed || 0} listen(s) (HTTP 400; marked failed).`);
                } else {
                  lbTask.setStatus(`${partialPrefix}Flush paused (${res.reason || "error"}).`);
                }
              },
            )
          }
        />
        <Button
          title="Queue Existing Local History"
          disabled={lbTask.busy || !lbState.enabled}
          onPress={() => {
            const res = lbSync.queueExistingLocalHistory(tracker.data.events);
            setLbTick((n) => n + 1);
            if (res.enqueued > 0) {
              const dropNote = res.dropped > 0 ? ` (${res.dropped} oldest dropped at 500-listen queue cap)` : "";
              lbTask.setStatus(
                `Queued ${res.enqueued} existing local play(s)${dropNote}. Press Flush Now to send to ListenBrainz.`,
              );
            } else {
              lbTask.setStatus("No additional qualified local plays to queue.");
            }
          }}
        />
        <Button
          title={showQueueInspector ? "Hide Queue" : "Inspect Queue"}
          onPress={() => setShowQueueInspector((v) => !v)}
        />
        <Button
          title="Export Queue JSON"
          onPress={() => {
            try {
              const json = lbSync.exportQueueJson();
              if (json.length > 1000000) throw new Error("Queue export exceeds clipboard limit.");
              S.Platform.Clipboard.writeText(json);
              lbTask.setStatus("Redacted ListenBrainz queue JSON copied to clipboard.");
            } catch (e) {
              lbTask.setStatus(e instanceof Error ? e.message : "Could not export queue.");
            }
          }}
        />
        <Button
          title="Clear Queue"
          onPress={() => {
            lbSync.clearQueue();
            setLbTick((n) => n + 1);
            lbTask.setStatus("ListenBrainz queue cleared.");
          }}
        />
        <Button
          title="Opt Out & Delete Sync Data"
          onPress={() => {
            tokenDraftRef.current = "";
            setTokenInput("");
            lbSync.optOutAndDelete();
            setShowQueueInspector(false);
            setLbTick((n) => n + 1);
            lbTask.setStatus("Opted out of ListenBrainz; token and local sync queue deleted.");
          }}
        />
      </View>
      <Status task={lbTask} />
      {showQueueInspector ? (
        <View
          style={{
            padding: 10,
            marginBottom: 8,
            backgroundColor: palette.card,
            borderRadius: 10,
          }}
        >
          <Label muted>Queue items ({lbState.items.length}, newest 20 shown):</Label>
          {lbState.items.length ? (
            lbState.items.slice(-20).reverse().map((item: any, i: number) => (
              <Label key={`${item.eventId}:${i}`} muted>
                [{item.status}] {item.title} — {item.artist}
                {item.httpStatus ? ` (HTTP ${item.httpStatus})` : ""}
              </Label>
            ))
          ) : (
            <Label muted>Queue is empty.</Label>
          )}
        </View>
      ) : null}
      <Label muted>
        Import History Preview (Dedup): Paste a ListenBrainz JSON export (&lt;= 2 MB).
        Matches within ±120s and identical normalized title/artist are deduplicated;
        imported rows are tagged listenbrainz-import and will not be re-scrobbled.
      </Label>
      <Field
        label="ListenBrainz JSON export"
        value={importInput}
        onChange={(text) => {
          if (typeof text !== "string") return;
          importDraftRef.current = text;
          setImportInput(text);
        }}
      />
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Preview Import"
          onPress={() => {
            try {
              const preview = previewListenBrainzImport(importDraftRef.current, tracker.data.events);
              setImportPreview(preview);
              lbTask.setStatus(
                `Preview ready: ${preview.toImportCount} new, ${preview.duplicateCount} duplicate(s), ${preview.invalidCount} skipped.`,
              );
            } catch (e) {
              setImportPreview(null);
              lbTask.setStatus(e instanceof Error ? e.message : "Could not parse ListenBrainz import.");
            }
          }}
        />
        {importPreview ? (
          <Button
            title={`Confirm Import (${importPreview.toImportCount})`}
            onPress={() => {
              try {
                const merged = mergeImportedListens(tracker.data.events, importPreview.rowsToImport);
                (tracker.data as any).events = merged.events;
                S.Platform.Storage.set("listening-history-v1", tracker.snapshot());
                statsBridge.syncFromEvents(tracker.data.events);
                importDraftRef.current = "";
                setImportInput("");
                setImportPreview(null);
                setTick((n) => n + 1);
                lbTask.setStatus(`Imported ${merged.added} ListenBrainz listen(s) into local history.`);
              } catch (e) {
                lbTask.setStatus(e instanceof Error ? e.message : "Import failed.");
              }
            }}
          />
        ) : null}
        {importPreview ? (
          <Button
            title="Cancel Import"
            onPress={() => {
              importDraftRef.current = "";
              setImportInput("");
              setImportPreview(null);
              lbTask.setStatus("Import preview cancelled.");
            }}
          />
        ) : null}
      </View>
      {importPreview ? (
        <View
          style={{
            padding: 10,
            marginBottom: 8,
            backgroundColor: palette.card,
            borderRadius: 10,
          }}
        >
          <Label muted>
            Parsed {importPreview.totalParsed} · New {importPreview.toImportCount} · Duplicates{" "}
            {importPreview.duplicateCount} · Invalid {importPreview.invalidCount}
          </Label>
          {importPreview.sample.slice(0, 5).map((row: any, i: number) => (
            <Label key={`${row.id}:${i}`} muted>
              + {row.title} — {row.artist}
            </Label>
          ))}
        </View>
      ) : null}
      <Label large>Release Watchlist</Label>
      <Label muted>
        Queries ListenBrainz (api.listenbrainz.org) only when you press Refresh
        Fresh Releases below. No background polling.
      </Label>
      <Field
        label="Artist name to watch"
        value={watchArtistInput}
        onChange={(text) => {
          if (typeof text !== "string") return;
          watchArtistDraftRef.current = text;
          setWatchArtistInput(text);
        }}
      />
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Add Artist"
          onPress={() => {
            try {
              const added = watchlistStore.add({ artistName: watchArtistDraftRef.current });
              watchArtistDraftRef.current = "";
              setWatchArtistInput("");
              setWatchTick((n) => n + 1);
              watchlistTask.setStatus(`Watching "${added.artistName}".`);
            } catch (e) {
              watchlistTask.setStatus(e instanceof Error ? e.message : "Could not add artist.");
            }
          }}
        />
        <Button
          title="Refresh Fresh Releases"
          disabled={watchlistTask.busy}
          onPress={() =>
            watchlistTask.run(
              async (job, progress) => {
                progress("Fetching ListenBrainz fresh releases…");
                return fetchFreshReleases({ days: 14 }, client.request, freshReleasesCache, job);
              },
              (res) => {
                setWatchTick((n) => n + 1);
                setFreshReleases(res.releases || []);
                setFreshMeta({ fromCache: Boolean(res.fromCache), fetchedAt: Number(res.fetchedAt) || Date.now() });
              },
            )
          }
        />
        {watchedArtists.length ? (
          <Button
            title="Clear Watchlist"
            onPress={() => {
              watchlistStore.clear();
              setWatchTick((n) => n + 1);
              watchlistTask.setStatus("Watchlist cleared.");
            }}
          />
        ) : null}
      </View>
      <Status task={watchlistTask} />
      {watchedArtists.length ? (
        <View style={{ marginBottom: 8 }}>
          <Label muted>Watched artists ({watchedArtists.length}/100):</Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
            {watchedArtists.map((entry) => (
              <Button
                key={entry.key}
                title={`✕ ${entry.artistName}`}
                onPress={() => {
                  watchlistStore.remove(entry.key);
                  setWatchTick((n) => n + 1);
                }}
              />
            ))}
          </View>
        </View>
      ) : (
        <Label muted>No watched artists yet. Add one here or in Open Knowledge.</Label>
      )}
      {freshReleases ? (
        <View style={{ marginBottom: 8 }}>
          <Label muted>
            Matched releases ({matchedReleases.length})
            {freshMeta?.fromCache ? " · Cached (6h)" : " · Live"}
          </Label>
          {matchedReleases.length ? (
            matchedReleases.slice(0, 30).map((rel, i) => {
              const safeUrl = sanitizeExternalUrl(rel.openUrl || rel.listenbrainzUrl || rel.musicbrainzUrl || "");
              return (
                <View
                  key={`${rel.releaseGroupMbid || rel.releaseMbid || rel.releaseName}:${i}`}
                  style={{
                    padding: 10,
                    marginBottom: 6,
                    backgroundColor: palette.card,
                    borderRadius: 10,
                  }}
                >
                  <Label>{rel.releaseName}</Label>
                  <Label muted>
                    {rel.artistCreditName}
                    {rel.releaseDate ? ` · ${rel.releaseDate}` : ""}
                    {rel.releaseGroupPrimaryType ? ` · ${rel.releaseGroupPrimaryType}` : ""}
                    {` · ${rel.matchConfidence === "mbid" ? "MBID verified" : "Exact name"}`}
                  </Label>
                  {safeUrl ? (
                    <Button
                      title="Open Release"
                      onPress={() => {
                        try {
                          S.Navigation.openExternal(safeUrl);
                        } catch {
                          watchlistTask.setStatus("Could not open release link.");
                        }
                      }}
                    />
                  ) : null}
                </View>
              );
            })
          ) : (
            <Label muted>No recent releases matched your watched artists.</Label>
          )}
        </View>
      ) : null}
    </Page>
  );
}
register("Listening Stats", App);
