import React, { useEffect, useMemo, useRef, useState } from "react";
import { TextInput, View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient } from "../../shared/data.mjs";
import { formatDuration, spotifyUri } from "../../shared/model.mjs";
import {
  RatingsStore,
  BookmarksStore,
} from "../../shared/suite-store.mjs";
import {
  computeQueueSummary,
  resolveMissingQueueDurations,
  evaluateAbLoop,
  evaluateOutroSkip,
} from "../../shared/queue-time.mjs";
import {
  QueueSnapshotStore,
  acknowledgeQueueRestore,
  applyQueueRestore,
  captureQueueSnapshot,
  needsQueueRestoreReview,
  previewQueueRestore,
} from "../../shared/queue-snapshots.mjs";
import { findPlaylistsContainingTrack } from "../../shared/playlist-index.mjs";
import {
  Page,
  Label,
  Field,
  Button,
  Collapsible,
  Tabs,
  Toggle,
  Status,
  useTask,
  palette,
  register,
  TrackRatingRow,
} from "../../shared/ui";
import { Phase3Panel } from "../../shared/phase3-panel";
import { initPhase3Runtime } from "../../shared/phase3-overlay";

const client = new DataClient(S);
initPhase3Runtime(client);
const ratingsStore = new RatingsStore(S.Platform.Storage);
const bookmarksStore = new BookmarksStore(S.Platform.Storage);
const queueSnapshotStore = new QueueSnapshotStore(S.Platform.Storage);
const LOCAL_ACCOUNT_FALLBACK = "local-session";

let outroEnabled = S.Platform.Storage.get<boolean>("outro-skip-enabled") === true;
let outroTimer: ReturnType<typeof setInterval> | undefined;
const outroRuntime: {
  enabled: boolean;
  outroMs: number | null;
  suppressUntilMs: number;
  lastTriggeredUri: string;
  lastTriggeredAt: number;
} = {
  enabled: outroEnabled,
  outroMs: null,
  suppressUntilMs: 0,
  lastTriggeredUri: "",
  lastTriggeredAt: 0,
};

function pollOutroSkip() {
  if (!outroRuntime.enabled) return;
  try {
    const state = S.Player.getState();
    const uri = state?.trackUri || "";
    if (!uri) return;
    outroRuntime.outroMs = bookmarksStore.getOutro(uri);
    const decision = evaluateOutroSkip(
      outroRuntime,
      uri,
      S.Player.getProgress(),
      Boolean(state?.isPlaying),
      Date.now(),
    );
    if (decision.action === "skip-next") {
      outroRuntime.lastTriggeredUri = uri;
      outroRuntime.lastTriggeredAt = Date.now();
      S.Player.skipNext();
    }
  } catch {
    // Background outro watcher must tolerate transient host unavailability.
  }
}

function setOutroWatcher(value: boolean) {
  S.Platform.Storage.set("outro-skip-enabled", value);
  outroEnabled = value;
  outroRuntime.enabled = value;
  if (outroTimer) {
    clearInterval(outroTimer);
    outroTimer = undefined;
  }
  if (value) {
    outroTimer = setInterval(pollOutroSkip, 900);
  }
}

if (outroEnabled) setOutroWatcher(true);
S.Events.on("songChanged", () => {
  outroRuntime.lastTriggeredUri = "";
  outroRuntime.suppressUntilMs = 0;
});
S.Events.on("trackSeeked", () => {
  outroRuntime.suppressUntilMs = Date.now() + 3000;
});

function safeRead<T>(fn: () => T, fallback: T): T {
  try {
    return fn();
  } catch {
    return fallback;
  }
}

function readPlayerSnapshot() {
  const state = safeRead(() => S.Player.getState(), null);
  const current = safeRead(() => S.Player.getCurrentTrack(), null);
  const rawPos = safeRead(() => S.Player.getProgress(), -1);
  const pos =
    typeof rawPos === "number" && Number.isFinite(rawPos) && rawPos >= 0
      ? rawPos
      : Math.max(0, Number((state as any)?.positionMs) || 0);
  const apiAny = S as any;
  const upNext = safeRead(
    () => (apiAny.UpNext?.get ? apiAny.UpNext.get() : S.Queue.get()),
    null,
  );
  return { state, current, pos, upNext };
}

function readStoredAccountKey() {
  return safeRead(
    () => String(S.Platform.Storage.get<string>("liked-username") || "").trim(),
    "",
  ) || LOCAL_ACCOUNT_FALLBACK;
}

function App() {
  const [activeTab, setActiveTab] = useState("queue");
  const [selectedUri, setSelectedUri] = useState(
    () => S.Platform.Storage.get<string>("selected-uri") || "",
  );
  const [snap, setSnap] = useState(() => readPlayerSnapshot());
  const [extraDurations, setExtraDurations] = useState<Map<string, number>>(
    () => new Map(),
  );
  const [snapshotName, setSnapshotName] = useState("");
  const [snapshotTick, setSnapshotTick] = useState(0);
  const [snapshotStatus, setSnapshotStatus] = useState("");
  const [restoreDiff, setRestoreDiff] = useState<any>(null);
  const [note, setNote] = useState("");
  const [bmFolder, setBmFolder] = useState("");
  const [bmTags, setBmTags] = useState("");
  const [bmSearchQuery, setBmSearchQuery] = useState("");
  const [bmFolderFilter, setBmFolderFilter] = useState<string | null>(null);
  const [bmTagFilter, setBmTagFilter] = useState<string[]>([]);
  const [bmImportText, setBmImportText] = useState("");
  const [bmImportPreview, setBmImportPreview] = useState<any>(null);
  const [bmStatus, setBmStatus] = useState("");
  const [showAllBookmarks, setShowAllBookmarks] = useState(false);
  const [bookmarkTick, setBookmarkTick] = useState(0);
  const [ratingTick, setRatingTick] = useState(0);
  const [abOpen, setAbOpen] = useState(false);
  const [outroOpen, setOutroOpen] = useState(false);
  const [peekOpen, setPeekOpen] = useState(false);
  const [outroActive, setOutroActive] = useState(outroEnabled);
  const [outroStatus, setOutroStatus] = useState("");
  const [loopState, setLoopState] = useState<{
    trackUri: string;
    loopA: number | null;
    loopB: number | null;
    enabled: boolean;
  }>({ trackUri: "", loopA: null, loopB: null, enabled: false });
  const [playlistMatches, setPlaylistMatches] = useState<{
    uri: string;
    scannedPlaylists: number;
    fromCache: boolean;
    matches: any[];
  } | null>(null);
  const [resolvedTrack, setResolvedTrack] = useState<any>(null);
  const queueTask = useTask();
  const snapshotTask = useTask();
  const playlistTask = useTask();
  const loopRef = useRef(loopState);
  loopRef.current = loopState;

  function refreshSnapshot() {
    setSnap(readPlayerSnapshot());
  }

  useEffect(() => {
    refreshSnapshot();
    const onSongChanged = (ev: any) => {
      if (loopRef.current.enabled && ev?.uri && ev.uri !== loopRef.current.trackUri) {
        setLoopState((prev) => ({ ...prev, enabled: false }));
      }
      refreshSnapshot();
    };
    S.Events.on("songChanged", onSongChanged);
    S.Events.on("upNextChanged", refreshSnapshot);
    S.Events.on("playPause", refreshSnapshot);
    S.Events.on("trackSeeked", refreshSnapshot);
    const id = setInterval(refreshSnapshot, 2500);
    return () => {
      S.Events.off("songChanged", onSongChanged);
      S.Events.off("upNextChanged", refreshSnapshot);
      S.Events.off("playPause", refreshSnapshot);
      S.Events.off("trackSeeked", refreshSnapshot);
      clearInterval(id);
    };
  }, []);

  useEffect(() => {
    if (!loopState.enabled || loopState.loopA == null || loopState.loopB == null) return;
    const id = setInterval(() => {
      try {
        const state = S.Player.getState();
        const decision = evaluateAbLoop(
          loopRef.current,
          state?.trackUri || "",
          S.Player.getProgress(),
          Boolean(state?.isPlaying),
        );
        if (decision.action === "seek" && typeof decision.positionMs === "number") {
          S.Player.seek(decision.positionMs);
        }
      } catch {
        // Ignore transient player polling failures while A-B loop runs.
      }
    }, 450);
    return () => clearInterval(id);
  }, [loopState.enabled, loopState.loopA, loopState.loopB, loopState.trackUri]);

  const currentTrack = snap.current || snap.upNext?.current || null;
  const currentUri = snap.state?.trackUri || currentTrack?.uri || "";
  const activeUri = selectedUri || currentUri;

  useEffect(() => {
    const job = { cancelled: false };
    if (!activeUri || !/^spotify:track:[A-Za-z0-9]{22}$/.test(activeUri)) {
      setResolvedTrack(null);
      return;
    }
    const isPlayingActive = activeUri === currentUri && Boolean(currentTrack?.title);
    client
      .recordingIdentity(activeUri, job, { remoteFallback: !isPlayingActive })
      .then((item) => {
        if (!job.cancelled) setResolvedTrack(item);
      })
      .catch(() => {
        if (!job.cancelled) setResolvedTrack(null);
      });
    return () => {
      job.cancelled = true;
    };
  }, [activeUri, currentUri, currentTrack?.title]);

  const targetTrack = useMemo(() => {
    const resolved = resolvedTrack?.uri === activeUri ? resolvedTrack : null;
    if (currentTrack?.uri && (!activeUri || currentTrack.uri === activeUri)) {
      const currentArtist =
        currentTrack.artist ||
        (Array.isArray(currentTrack.artists)
          ? currentTrack.artists.map((a: any) => a?.name || a).filter(Boolean).join(", ")
          : "");
      return {
        ...(resolved || {}),
        uri: currentTrack.uri,
        title: currentTrack.title || resolved?.title || currentTrack.uri,
        artist: currentArtist || resolved?.artist || "",
        artists: resolved?.artists?.length ? resolved.artists : currentTrack.artists,
        durationMs: currentTrack.durationMs || resolved?.durationMs || 0,
        isrc: resolved?.isrc || "",
        canonicalUri: resolved?.canonicalUri || "",
        alternatives: resolved?.alternatives || [],
        explicit: typeof resolved?.explicit === "boolean" ? resolved.explicit : null,
        originalTitle: resolved?.originalTitle || "",
        versionTitle: resolved?.versionTitle || "",
        releaseDate: resolved?.releaseDate || "",
        releaseType: resolved?.releaseType || "",
        identitySource: resolved?.identitySource || "",
      };
    }
    if (resolved) return resolved;
    return activeUri
      ? { uri: activeUri, title: activeUri, artist: "", durationMs: 0, isrc: "" }
      : null;
  }, [activeUri, currentUri, currentTrack, resolvedTrack]);

  const queueSummary = useMemo(
    () =>
      computeQueueSummary({
        upNext: snap.upNext,
        playerState: snap.state ? { ...snap.state, positionMs: snap.pos } : null,
        currentTrack: currentTrack?.uri
          ? {
              uri: currentTrack.uri,
              durationMs: currentTrack.durationMs || resolvedTrack?.durationMs || 0,
            }
          : resolvedTrack?.uri === currentUri
            ? { uri: resolvedTrack.uri, durationMs: resolvedTrack.durationMs || 0 }
            : null,
        extraDurations,
        nowMs: Date.now(),
      }),
    [snap, currentTrack, currentUri, resolvedTrack, extraDurations],
  );

  const accountKey = useMemo(() => readStoredAccountKey(), [snapshotTick]);
  const savedSnapshots = useMemo(() => {
    void snapshotTick;
    return queueSnapshotStore.list(accountKey);
  }, [accountKey, snapshotTick]);
  const restoreNeedsReview = useMemo(() => {
    void snapshotTick;
    return needsQueueRestoreReview(S.Platform.Storage);
  }, [snapshotTick]);

  const hasBmFilter =
    Boolean(bmSearchQuery.trim()) ||
    bmFolderFilter !== null ||
    bmTagFilter.length > 0;
  const bookmarkFolders = useMemo(() => {
    void bookmarkTick;
    return bookmarksStore.folders();
  }, [bookmarkTick]);
  const bookmarkTags = useMemo(() => {
    void bookmarkTick;
    return bookmarksStore.tags();
  }, [bookmarkTick]);
  const trackBookmarks = useMemo(() => {
    void bookmarkTick;
    if (!activeUri && !hasBmFilter) return [];
    return bookmarksStore.search({
      ...(showAllBookmarks || hasBmFilter ? {} : { uri: activeUri }),
      query: bmSearchQuery,
      ...(bmFolderFilter !== null ? { folder: bmFolderFilter } : {}),
      tags: bmTagFilter,
    });
  }, [activeUri, bookmarkTick, showAllBookmarks, hasBmFilter, bmSearchQuery, bmFolderFilter, bmTagFilter]);

  const currentRating = useMemo(
    () => (activeUri ? ratingsStore.get(activeUri) : null),
    [activeUri, ratingTick],
  );
  const outroMs = useMemo(
    () => (activeUri ? bookmarksStore.getOutro(activeUri) : null),
    [activeUri, bookmarkTick],
  );

  function buildLiveQueueObject() {
    const cur = currentTrack?.uri
      ? {
          uri: currentTrack.uri,
          title: currentTrack.title || "",
          artist: currentTrack.artist || "",
          durationMs: currentTrack.durationMs || resolvedTrack?.durationMs || 0,
        }
      : null;
    const nextList = Array.isArray(snap.upNext?.next) ? snap.upNext.next : [];
    return {
      accountKey,
      current: cur,
      positionMs: Math.max(0, Number(snap.pos) || 0),
      upcoming: nextList,
    };
  }

  function handleSaveQueueSnapshot() {
    const defaultLabel =
      snapshotName.trim() ||
      `Queue · ${new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}`;
    snapshotTask.run(
      async () => {
        const snapshot = await captureQueueSnapshot(buildLiveQueueObject(), {
          name: defaultLabel,
          accountKey,
        } as any);
        queueSnapshotStore.save(snapshot);
        return snapshot;
      },
      (saved) => {
        setSnapshotName("");
        setSnapshotStatus(`Saved snapshot “${saved.name}” (${saved.upcoming.length} upcoming).`);
        setSnapshotTick((n) => n + 1);
      },
    );
  }

  function handlePreviewQueueSnapshot(snapshot: any) {
    setRestoreDiff(null);
    snapshotTask.run(
      async () => previewQueueRestore(snapshot, buildLiveQueueObject(), { accountKey }),
      (diff) => {
        setRestoreDiff(diff);
        setSnapshotStatus(`Preview ready for “${snapshot.name}”.`);
      },
    );
  }

  function handleApplyQueueRestore() {
    if (!restoreDiff) return;
    const diff = restoreDiff;
    snapshotTask.run(
      async () =>
        applyQueueRestore(
          diff,
          {
            storage: S.Platform.Storage,
            readQueue: async () => buildLiveQueueObject(),
          },
          {
            storage: S.Platform.Storage,
            confirmationToken: diff.confirmationToken,
          },
        ),
      (res) => {
        setRestoreDiff(null);
        setSnapshotTick((n) => n + 1);
        setSnapshotStatus(
          `Restore ${res.status}: ${res.reasons?.join(" ") || "Done."}`,
        );
      },
    );
  }

  function saveBookmark() {
    if (!targetTrack?.uri || !/^spotify:track:/.test(targetTrack.uri)) {
      setBmStatus("Start or select a track first to save a bookmark.");
      return;
    }
    const pos = targetTrack.uri === currentUri ? Math.max(0, Number(snap.pos) || 0) : 0;
    try {
      bookmarksStore.add({
        uri: targetTrack.uri,
        title: targetTrack.title,
        artist: targetTrack.artist,
        positionMs: pos,
        note,
        folder: bmFolder,
        tags: bmTags as any,
      });
      setNote("");
      setBmTags("");
      setBookmarkTick((n) => n + 1);
      setBmStatus(`Saved bookmark at ${formatDuration(pos)}.`);
    } catch (e: any) {
      setBmStatus(e?.message || "Could not save bookmark.");
    }
  }

  function exportBookmarks() {
    try {
      const json = bookmarksStore.exportJson();
      if (json.length > 1000000) {
        setBmStatus("Bookmark export is too large for the Android clipboard.");
        return;
      }
      S.Platform.Clipboard.writeText(json);
      setBmStatus(`Copied bookmarks JSON (${json.length} chars) to clipboard.`);
    } catch (e: any) {
      setBmStatus(e?.message || "Could not export bookmarks.");
    }
  }

  function previewBookmarksImport() {
    try {
      const res = bookmarksStore.importJson(bmImportText, { dryRun: true, mode: "merge" });
      setBmImportPreview(res);
      setBmStatus(
        `Import preview: ${res.imported} new, ${res.skippedDuplicates} duplicates, ${res.invalid} invalid.`,
      );
    } catch (e: any) {
      setBmImportPreview(null);
      setBmStatus(e?.message || "Invalid bookmark JSON.");
    }
  }

  function applyBookmarksImport() {
    try {
      const res = bookmarksStore.importJson(bmImportText, { dryRun: false, mode: "merge" });
      setBmImportPreview(null);
      setBmImportText("");
      setBookmarkTick((n) => n + 1);
      setBmStatus(`Imported ${res.imported} bookmark(s) (${res.skippedDuplicates} duplicates skipped).`);
    } catch (e: any) {
      setBmStatus(e?.message || "Could not import bookmarks.");
    }
  }

  function saveOutro(ms: number) {
    if (!targetTrack?.uri || !/^spotify:track:/.test(targetTrack.uri)) return;
    try {
      const clamped = Math.max(5000, Math.floor(ms));
      bookmarksStore.setOutro(targetTrack.uri, clamped, {
        title: targetTrack.title,
        artist: targetTrack.artist,
      });
      setOutroStatus(`Outro auto-skip set at ${formatDuration(clamped)}.`);
      setBookmarkTick((n) => n + 1);
    } catch (e: any) {
      setOutroStatus(e?.message || "Could not save outro timestamp.");
    }
  }

  function scanPlaylists(forceRefresh: boolean) {
    if (!targetTrack?.uri) {
      playlistTask.setStatus("No track selected.");
      return;
    }
    playlistTask.run(
      (job, progress) =>
        findPlaylistsContainingTrack(client, targetTrack, {
          forceRefresh,
          job,
          progress,
        }),
      (res) => setPlaylistMatches({ uri: targetTrack.uri, ...res }),
    );
  }

  const posNow = Math.max(0, Number(snap.pos) || 0);
  const isPlayingTarget = Boolean(targetTrack?.uri && targetTrack.uri === currentUri);

  const queueTab = (
    <View>
      <Label large>Queue Remaining Time</Label>
      {queueSummary.totalCount > 0 ? (
        <View>
          <Label>
            {queueSummary.formattedRemaining} remaining · Ends around{" "}
            {queueSummary.formattedEndsAt}
          </Label>
          <Label muted>
            {queueSummary.totalCount} tracks ({queueSummary.knownCount} with known
            duration
            {queueSummary.missingDurationCount > 0
              ? `, ${queueSummary.missingDurationCount} missing`
              : ""}
            ). Position: {formatDuration(posNow)}.
          </Label>
        </View>
      ) : (
        <Label muted>Start playback in Spotify to inspect the active queue.</Label>
      )}
      <Button
        title="Refresh queue summary"
        disabled={queueTask.busy}
        onPress={refreshSnapshot}
      />
      {queueSummary.missingDurationCount > 0 ? (
        <Button
          title="Resolve missing queue durations"
          disabled={queueTask.busy}
          onPress={() =>
            queueTask.run(
              async (job, progress) => {
                progress("Fetching missing track durations for queue…");
                const entries = [
                  ...(snap.upNext?.current ? [snap.upNext.current] : []),
                  ...(snap.upNext?.next || []),
                ];
                return resolveMissingQueueDurations(entries, client, 60, job);
              },
              (resolved) => {
                setExtraDurations((prev) => {
                  const next = new Map(prev);
                  for (const [k, v] of resolved.entries()) next.set(k, v);
                  return next;
                });
              },
            )
          }
        />
      ) : null}
      <Status task={queueTask} />

      <Label large>Queue Snapshots</Label>
      <Label muted>Save local queue checkpoints and preview diffs before restoring.</Label>
      {restoreNeedsReview ? (
        <View style={{ marginBottom: 6 }}>
          <Label muted>
            Previous queue restore outcome is pending or unknown. Inspect Spotify first.
          </Label>
          <Button
            title="Acknowledge previous restore"
            onPress={() => {
              acknowledgeQueueRestore(S.Platform.Storage);
              setSnapshotTick((n) => n + 1);
            }}
          />
        </View>
      ) : null}
      <Field
        label="Snapshot name (optional)"
        value={snapshotName}
        onChange={setSnapshotName}
      />
      <Button
        title="Save current queue snapshot"
        disabled={snapshotTask.busy}
        onPress={handleSaveQueueSnapshot}
      />
      {snapshotStatus ? <Label muted>{snapshotStatus}</Label> : null}
      <Status task={snapshotTask} />

      {restoreDiff ? (
        <View
          style={{
            padding: 10,
            backgroundColor: palette.card,
            borderRadius: 10,
            marginBottom: 8,
          }}
        >
          <Label>Restore preview: {restoreDiff.snapshot.name}</Label>
          <Label muted>
            +{restoreDiff.added.length} / -{restoreDiff.removed.length} tracks ·{" "}
            {restoreDiff.reordered ? "Reordered" : "Same order"} · Autoplay preserved:{" "}
            {restoreDiff.preservedAutoplay.length}
          </Label>
          {restoreDiff.warnings?.length ? (
            <Label muted>{restoreDiff.warnings.join(" ")}</Label>
          ) : null}
          <Button
            title="Confirm restore"
            disabled={snapshotTask.busy || !restoreDiff.canApply}
            onPress={handleApplyQueueRestore}
          />
          <Button title="Cancel restore" onPress={() => setRestoreDiff(null)} />
        </View>
      ) : null}

      {savedSnapshots.length ? (
        savedSnapshots.slice(0, 10).map((s: any) => (
          <View
            key={s.id}
            style={{
              padding: 10,
              backgroundColor: palette.card,
              borderRadius: 10,
              marginBottom: 6,
            }}
          >
            <Label>{s.name}</Label>
            <Label muted>
              {s.upcoming.length} upcoming · {s.current?.title || s.current?.uri || "Stopped"}
            </Label>
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
              <Button
                title="Preview restore"
                disabled={snapshotTask.busy}
                onPress={() => handlePreviewQueueSnapshot(s)}
              />
              <Button
                title="Delete"
                onPress={() => {
                  queueSnapshotStore.remove(s.id, accountKey);
                  setSnapshotTick((n) => n + 1);
                }}
              />
            </View>
          </View>
        ))
      ) : (
        <Label muted>No queue snapshots saved yet.</Label>
      )}
    </View>
  );

  const bookmarksTab = (
    <View>
      <Label large>Selected Track &amp; Rating</Label>
      {targetTrack ? (
        <View
          style={{
            padding: 12,
            backgroundColor: palette.card,
            borderRadius: 12,
            marginBottom: 8,
          }}
        >
          <Label>{targetTrack.title}</Label>
          <Label muted>
            {targetTrack.artist || targetTrack.uri}
            {isPlayingTarget ? ` · Playing (${formatDuration(posNow)})` : " · Selected"}
          </Label>
          {selectedUri && currentUri && selectedUri !== currentUri ? (
            <Button
              title="Switch to currently playing track"
              onPress={() => {
                S.Platform.Storage.remove("selected-uri");
                setSelectedUri("");
              }}
            />
          ) : null}
          {/^spotify:track:/.test(targetTrack.uri) ? (
            <TrackRatingRow
              uri={targetTrack.uri}
              title={targetTrack.title}
              artist={targetTrack.artist}
              currentRating={currentRating}
              onChange={() => setRatingTick((n) => n + 1)}
            />
          ) : null}
        </View>
      ) : (
        <Label muted>No active or selected track.</Label>
      )}

      <Label large>Timestamped Bookmarks</Label>
      <Field label="Bookmark note (optional)" value={note} onChange={setNote} />
      <Field label="Bookmark folder (optional)" value={bmFolder} onChange={setBmFolder} />
      <Field label="Bookmark tags (comma-separated)" value={bmTags} onChange={setBmTags} />
      <Button title="Save bookmark at current position" onPress={saveBookmark} />
      {bmStatus ? <Label muted>{bmStatus}</Label> : null}

      <Field
        label="Search bookmarks"
        value={bmSearchQuery}
        onChange={setBmSearchQuery}
      />
      {bookmarkFolders.length ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
          <Button
            title="All folders"
            active={bmFolderFilter === null}
            onPress={() => setBmFolderFilter(null)}
          />
          {bookmarkFolders.map((folder: string) => (
            <Button
              key={folder}
              title={folder}
              active={bmFolderFilter === folder}
              onPress={() => setBmFolderFilter(bmFolderFilter === folder ? null : folder)}
            />
          ))}
        </View>
      ) : null}
      {bookmarkTags.length ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
          {bookmarkTags.map((tag: string) => {
            const active = bmTagFilter.includes(tag);
            return (
              <Button
                key={tag}
                title={`#${tag}`}
                active={active}
                onPress={() =>
                  setBmTagFilter((old) =>
                    old.includes(tag) ? old.filter((t) => t !== tag) : [...old, tag],
                  )
                }
              />
            );
          })}
        </View>
      ) : null}
      <Toggle
        label="Show all saved bookmarks across tracks"
        value={showAllBookmarks}
        onChange={setShowAllBookmarks}
      />

      {trackBookmarks.length ? (
        trackBookmarks.slice(0, 40).map((bm: any) => (
          <View
            key={bm.id}
            style={{
              padding: 10,
              backgroundColor: palette.card,
              borderRadius: 10,
              marginBottom: 6,
            }}
          >
            <Label>
              {formatDuration(bm.positionMs)}
              {bm.folder ? ` · [${bm.folder}]` : ""}
              {bm.note ? ` · ${bm.note}` : ""}
            </Label>
            <Label muted>
              {bm.title}
              {bm.tags?.length ? ` · ${bm.tags.map((t: string) => `#${t}`).join(" ")}` : ""}
            </Label>
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
              <Button
                title={bm.uri === currentUri ? "Jump to bookmark" : "Open track in Spotify"}
                onPress={() => {
                  if (bm.uri === currentUri) S.Player.seek(bm.positionMs);
                  else {
                    S.Platform.Storage.set("selected-uri", bm.uri);
                    setSelectedUri(bm.uri);
                    S.Navigation.openSpotify(spotifyUri(bm.uri));
                  }
                }}
              />
              {bm.uri === currentUri ? (
                <Button
                  title="Update resume"
                  onPress={() => {
                    bookmarksStore.recordResume(bm.id, Math.max(0, S.Player.getProgress()));
                    setBookmarkTick((n) => n + 1);
                    setBmStatus("Updated resume position.");
                  }}
                />
              ) : null}
              <Button
                title="Delete bookmark"
                onPress={() => {
                  bookmarksStore.remove(bm.id);
                  setBookmarkTick((n) => n + 1);
                }}
              />
            </View>
          </View>
        ))
      ) : (
        <Label muted>
          {hasBmFilter
            ? "No bookmarks match the current filters."
            : "No bookmarks saved for this track yet."}
        </Label>
      )}

      <Collapsible title="Export / Import Bookmarks" summary="JSON">
        <Button title="Export bookmarks JSON" onPress={exportBookmarks} />
        <Label muted>Paste versioned bookmark JSON to merge:</Label>
        <TextInput
          tag="plus:field"
          value={bmImportText}
          onChangeText={(next) => {
            setBmImportText(next);
            setBmImportPreview(null);
          }}
          multiline
          style={{
            color: palette.text,
            backgroundColor: palette.card,
            fontSize: 14,
            padding: 12,
            borderRadius: 10,
            minHeight: 88,
            marginBottom: 8,
          }}
        />
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
          <Button
            title="Preview import"
            disabled={!bmImportText.trim()}
            onPress={previewBookmarksImport}
          />
          {bmImportPreview ? (
            <Button title="Apply merge import" onPress={applyBookmarksImport} />
          ) : null}
        </View>
      </Collapsible>
    </View>
  );

  const playbackTab = (
    <View>
      <Collapsible
        title="A–B Section Loop"
        summary={
          loopState.enabled
            ? "Active"
            : loopState.loopA != null || loopState.loopB != null
              ? "Points set"
              : "Off"
        }
        open={abOpen}
        onToggle={setAbOpen}
      >
        <Label muted>
          Loops cleanly between A and B; disables automatically on track change.
        </Label>
        <Label>
          A: {loopState.loopA != null ? formatDuration(loopState.loopA) : "unset"} · B:{" "}
          {loopState.loopB != null ? formatDuration(loopState.loopB) : "unset"}
        </Label>
        <Button
          title="Set A at current time"
          disabled={!isPlayingTarget}
          onPress={() =>
            setLoopState((prev) => ({
              ...prev,
              trackUri: currentUri,
              loopA: Math.max(0, S.Player.getProgress()),
            }))
          }
        />
        <Button
          title="Set B at current time"
          disabled={!isPlayingTarget}
          onPress={() =>
            setLoopState((prev) => ({
              ...prev,
              trackUri: currentUri,
              loopB: Math.max(0, S.Player.getProgress()),
            }))
          }
        />
        <Toggle
          label="Enable A–B loop"
          value={loopState.enabled}
          onChange={(value) => {
            if (
              value &&
              (loopState.loopA == null ||
                loopState.loopB == null ||
                loopState.loopB <= loopState.loopA + 500)
            ) {
              queueTask.setStatus(
                "Set A before B (at least 0.5s apart) on the playing track first.",
              );
              return;
            }
            setLoopState((prev) => ({ ...prev, enabled: value }));
          }}
        />
        <Button
          title="Clear A–B loop"
          onPress={() =>
            setLoopState({ trackUri: "", loopA: null, loopB: null, enabled: false })
          }
        />
      </Collapsible>

      <Collapsible
        title="Outro Auto-Skip"
        summary={outroActive ? "Watcher ON" : "Watcher OFF"}
        open={outroOpen}
        onToggle={setOutroOpen}
      >
        <Toggle
          label="Enable outro auto-skip watcher"
          value={outroActive}
          onChange={(value) => {
            setOutroWatcher(value);
            setOutroActive(value);
          }}
        />
        <Label muted>
          {outroMs != null
            ? `Saved outro skip: ${formatDuration(outroMs)}`
            : "No outro skip set for this track."}
        </Label>
        <Button
          title="Set outro skip at current position"
          disabled={!isPlayingTarget}
          onPress={() => saveOutro(S.Player.getProgress())}
        />
        {outroMs != null ? (
          <View>
            <Button title="-5s earlier" onPress={() => saveOutro(outroMs - 5000)} />
            <Button title="+5s later" onPress={() => saveOutro(outroMs + 5000)} />
            <Button
              title="Clear outro skip for track"
              onPress={() => {
                if (targetTrack?.uri) bookmarksStore.clearOutro(targetTrack.uri);
                setOutroStatus("Outro skip cleared.");
                setBookmarkTick((n) => n + 1);
              }}
            />
          </View>
        ) : null}
        {outroStatus ? <Label muted>{outroStatus}</Label> : null}
      </Collapsible>

      <Collapsible
        title="Up-Next Peek"
        summary="Lead window"
        open={peekOpen}
        onToggle={setPeekOpen}
      >
        <Phase3Panel
          client={client}
          targetTrack={targetTrack}
          section="peek"
          hidePeekHeading
          onExternalStateChange={() => setRatingTick((n) => n + 1)}
        />
      </Collapsible>
    </View>
  );

  const filtersAndToolsTab = (
    <View>
      <Phase3Panel
        client={client}
        targetTrack={targetTrack}
        section="filters"
        onExternalStateChange={() => setRatingTick((n) => n + 1)}
      />

      <Label large>Find in Playlists</Label>
      <Label muted>
        Matches URI, ISRC, and normalized title + artist (cached 15 min).
      </Label>
      <Button
        title="Find in playlists (cached)"
        disabled={playlistTask.busy || !targetTrack?.uri}
        onPress={() => scanPlaylists(false)}
      />
      <Button
        title="Rescan library playlists"
        disabled={playlistTask.busy || !targetTrack?.uri}
        onPress={() => scanPlaylists(true)}
      />
      <Status task={playlistTask} />
      {playlistMatches && playlistMatches.uri === targetTrack?.uri ? (
        playlistMatches.matches.length ? (
          <View>
            <Label muted>
              Found in {playlistMatches.matches.length} of{" "}
              {playlistMatches.scannedPlaylists} playlists (
              {playlistMatches.fromCache ? "cached" : "fresh scan"}):
            </Label>
            {playlistMatches.matches.map((pl: any) => (
              <View
                key={pl.uri}
                style={{
                  padding: 10,
                  backgroundColor: palette.card,
                  borderRadius: 10,
                  marginBottom: 6,
                }}
              >
                <Label>{pl.name}</Label>
                <Label muted>
                  {pl.trackCount} tracks · match: {pl.matchType} ({pl.matchedTitle})
                </Label>
                <Button
                  title="Open playlist"
                  onPress={() => S.Navigation.openSpotify(pl.uri)}
                />
              </View>
            ))}
          </View>
        ) : (
          <Label muted>
            Not found in {playlistMatches.scannedPlaylists} scanned library playlists.
          </Label>
        )
      ) : null}
    </View>
  );

  return (
    <Page title="Queue & Bookmarks+">
      <Tabs
        activeId={activeTab}
        onChange={setActiveTab}
        items={[
          { id: "queue", label: "Queue", content: queueTab },
          { id: "bookmarks", label: "Bookmarks", content: bookmarksTab },
          { id: "playback", label: "Playback", content: playbackTab },
          { id: "filters", label: "Filters & Tools", content: filtersAndToolsTab },
        ]}
      />
    </Page>
  );
}

register("Queue & Bookmarks+", App, ["track"]);
