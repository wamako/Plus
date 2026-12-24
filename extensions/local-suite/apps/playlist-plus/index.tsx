import { LIKED_URI } from "../../shared/liked-songs.mjs";
import React, { useEffect, useMemo, useRef, useState } from "react";
import { TextInput, View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient, formatLikedLoadTiming } from "../../shared/data.mjs";
import {
  applyRecoveredMetadata,
  filterTracks,
  genreCounts,
  idFromUri,
  smartShuffle,
  unknownGenreCount,
} from "../../shared/model.mjs";
import { RatingsStore, StatsBridge } from "../../shared/suite-store.mjs";
import { KEYWORD_PRESETS, SmartSkipStore } from "../../shared/smart-skip.mjs";
import {
  DiscoveryPrefsStore,
  LOCAL_COLLECTION_IDS,
  LOCAL_COLLECTION_LABELS,
  matchesDiscoveryFilters,
  projectDiscoveryView,
  subscribeDiscoveryPrefs,
} from "../../shared/local-discovery.mjs";
import {
  CREDIT_ROLE_SCOPES,
  buildContributorIndex,
  filterTracksByCredits,
  readCachedPlaylists,
  scanPlaylistCredits,
  summarizeCreditsCoverage,
} from "../../shared/credits.mjs";
import { auditPlaylist } from "../../shared/playlist-audit.mjs";
import {
  acknowledgePlaylistMerge,
  applyPlaylistMerge,
  needsPlaylistMergeReview,
  planBatchLikes,
  planPlaylistMerge,
} from "../../shared/playlist-merge.mjs";
import {
  exportCollection,
  importCollection,
} from "../../shared/collection-transfer.mjs";
import {
  Page,
  Label,
  Field,
  Button,
  Choices,
  Toggle,
  Tabs,
  Collapsible,
  Results,
  Actions,
  Status,
  palette,
  useTask,
  initialUri,
  currentContext,
  register,
  useLikedSource,
  useGenreSettings,
} from "../../shared/ui";

const client = new DataClient(S);
const ratingsStore = new RatingsStore(S.Platform.Storage);
const statsBridge = new StatsBridge(S.Platform.Storage);
const discoveryPrefsStore = new DiscoveryPrefsStore(S.Platform.Storage);

function App() {
  const liked = useLikedSource();
  const [activeTab, setActiveTab] = useState("source");
  const [uri, setUri] = useState(initialUri),
    [cachedPlaylistsOpen, setCachedPlaylistsOpen] = useState(false),
    [cachedPlaylistQuery, setCachedPlaylistQuery] = useState(""),
    [likedOptionsOpen, setLikedOptionsOpen] = useState(false),
    [genreQuery, setGenreQuery] = useState(""),
    [genreLimit, setGenreLimit] = useState(80),
    [data, setData] = useState<any>(null),
    [selected, setSelected] = useState<string[]>([]),
    [match, setMatch] = useState("any"),
    [minRating, setMinRating] = useState(""),
    [forgotten, setForgotten] = useState(false),
    [discoveryView, setDiscoveryView] = useState("all"),
    [radioSeed, setRadioSeed] = useState("playlist-radio-1"),
    [radioArtistCap, setRadioArtistCap] = useState(
      () => String(discoveryPrefsStore.readState().maxPerArtist || 2),
    ),
    [showDiscoveryFilters, setShowDiscoveryFilters] = useState(false),
    [excludeArtistInput, setExcludeArtistInput] = useState(""),
    [discoveryTick, setDiscoveryTick] = useState(0),
    [ratingTick, setRatingTick] = useState(0),
    [preset, setPreset] = useState(""),
    [presets, setPresets] = useState<any>(
      () => S.Platform.Storage.get("genre-presets") || {},
    ),
    [shuffle, setShuffle] = useState<any[] | null>(null),
    [metadataOpen, setMetadataOpen] = useState(false),
    [metadataProbe, setMetadataProbe] = useState<any>(null),
    [metadataBatchSize, setMetadataBatchSize] = useState("50"),
    batchRef = useRef("50"),
    [metadataRecovery, setMetadataRecovery] = useState<any>(null),
    [creditsOpen, setCreditsOpen] = useState(false),
    [creditsResultsByUri, setCreditsResultsByUri] = useState<Record<string, any>>({}),
    [creditsMeta, setCreditsMeta] = useState<any>({}),
    [creditsRoleScope, setCreditsRoleScope] = useState("producers_writers"),
    [creditsQuery, setCreditsQuery] = useState(""),
    [selectedContributors, setSelectedContributors] = useState<string[]>([]),
    [contributorLimit, setContributorLimit] = useState(24),
    [auditResult, setAuditResult] = useState<any>(null),
    [mergeTargetUri, setMergeTargetUri] = useState(""),
    [mergeMode, setMergeMode] = useState("fresh-only"),
    [mergePreserveDups, setMergePreserveDups] = useState(false),
    [mergePlan, setMergePlan] = useState<any>(null),
    [mergeConfirm, setMergeConfirm] = useState<{ token: string; targetUri: string } | null>(null),
    [mergeOutcome, setMergeOutcome] = useState<any>(null),
    [mergeJournalTick, setMergeJournalTick] = useState(0),
    [transferFormat, setTransferFormat] = useState("json"),
    [transferText, setTransferText] = useState(""),
    [transferExportText, setTransferExportText] = useState(""),
    [transferPreview, setTransferPreview] = useState<any>(null),
    [transferStatus, setTransferStatus] = useState(""),
    [batchLikeAction, setBatchLikeAction] = useState("like"),
    [batchLikePlan, setBatchLikePlan] = useState<any>(null),
    task = useTask(),
    creditsTask = useTask(),
    mergeTask = useTask(),
    settings = useGenreSettings();

  const creditsScanIdRef = useRef("");
  const creditsRevRef = useRef(0);
  const activeDataUri = data?.uri || "";
  const activeDataUriRef = useRef(activeDataUri);
  activeDataUriRef.current = activeDataUri;

  const stopCreditsScan = () => {
    creditsTask.cancel();
    if (creditsScanIdRef.current) {
      try {
        S.Credits?.cancel?.(creditsScanIdRef.current)?.catch?.(() => {});
      } catch {
        // Ignore host cancel unavailability in unsupported sandboxes.
      }
      creditsScanIdRef.current = "";
    }
  };

  useEffect(() => {
    creditsRevRef.current += 1;
    stopCreditsScan();
    setCreditsResultsByUri({});
    setCreditsMeta({});
    setSelectedContributors([]);
    setCreditsQuery("");
    setContributorLimit(24);
    creditsTask.setStatus("");
    setAuditResult(null);
    setMergePlan(null);
    setMergeConfirm(null);
    setBatchLikePlan(null);
  }, [activeDataUri]);

  useEffect(() => () => stopCreditsScan(), []);
  useEffect(
    () =>
      subscribeDiscoveryPrefs(S.Platform.Storage, (nextPrefs) => {
        setRadioArtistCap(String(nextPrefs.maxPerArtist || 2));
        setDiscoveryTick((n) => n + 1);
        const skipState = new SmartSkipStore(S.Platform.Storage).readState();
        setShuffle((prev) =>
          prev
            ? prev.filter((t) => matchesDiscoveryFilters(t, nextPrefs, skipState).allowed)
            : null,
        );
      }),
    [],
  );

  const hydratedTracks = useMemo(
    () => (data ? statsBridge.hydrateTracks(data.tracks, ratingsStore) : []),
    [data, ratingTick],
  );
  const discoveryProjection = useMemo(
    () =>
      data
        ? projectDiscoveryView(S.Platform.Storage, hydratedTracks, {
            view: discoveryView,
            seed: radioSeed,
            maxPerArtist: Number(radioArtistCap),
            limit: Math.max(1, hydratedTracks.length),
          })
        : null,
    [data, hydratedTracks, discoveryView, radioSeed, radioArtistCap, discoveryTick, ratingTick],
  );
  const baseTracks = discoveryProjection ? discoveryProjection.tracks : hydratedTracks;
  const counts = useMemo(() => genreCounts(hydratedTracks), [hydratedTracks]);
  const cachedPlaylists = useMemo(() => readCachedPlaylists(S.Platform.Storage), [data]);
  const filteredCachedPlaylists = useMemo(() => {
    const q = cachedPlaylistQuery.trim().toLowerCase();
    if (!q) return cachedPlaylists;
    return cachedPlaylists.filter(
      (pl: any) =>
        String(pl.name || "").toLowerCase().includes(q) ||
        String(pl.uri || "").toLowerCase().includes(q),
    );
  }, [cachedPlaylists, cachedPlaylistQuery]);
  const preview = useMemo(() => {
    if (!data) return [];
    return filterTracks(baseTracks, {
      genres: selected.length ? selected : undefined,
      match,
      minRating: minRating ? Number(minRating) : null,
      forgottenDays: forgotten ? 30 : null,
    });
  }, [data, baseTracks, selected, match, minRating, forgotten]);
  const creditsFiltered = useMemo(() => {
    if (!data) return [];
    return filterTracksByCredits(preview, creditsResultsByUri, {
      roleScope: creditsRoleScope,
      selectedContributorKeys: selectedContributors,
      query: creditsQuery,
    });
  }, [data, preview, creditsResultsByUri, creditsRoleScope, selectedContributors, creditsQuery]);
  const creditsCoverage = useMemo(
    () => (data ? summarizeCreditsCoverage(data.tracks, creditsResultsByUri, creditsMeta) : null),
    [data, creditsResultsByUri, creditsMeta],
  );
  const contributorIndex = useMemo(
    () => (data ? buildContributorIndex(data.tracks, creditsResultsByUri, creditsRoleScope) : []),
    [data, creditsResultsByUri, creditsRoleScope],
  );
  const matchingContributors = useMemo(() => {
    const q = creditsQuery.trim().toLowerCase();
    if (!q) return contributorIndex;
    return contributorIndex.filter(
      (c) =>
        c.name.toLowerCase().includes(q) ||
        (c.roles || []).some((r: string) => r.toLowerCase().includes(q)),
    );
  }, [contributorIndex, creditsQuery]);
  const selectedContributorEntries = useMemo(
    () => contributorIndex.filter((c) => selectedContributors.includes(c.key)),
    [contributorIndex, selectedContributors],
  );
  const tracks = shuffle || creditsFiltered;
  const [page, setPage] = useState(0);
  const pageStart = Math.min(page, Math.max(0, Math.ceil(tracks.length / 40) - 1)) * 40;
  const missingCount = useMemo(
    () =>
      data?.tracks?.filter(
        (t: any) => t.metadataUnavailable || !(Number.isSafeInteger(t.durationMs) && t.durationMs > 0),
      ).length || 0,
    [data],
  );
  const recoverDisabled = task.busy || Boolean(data?.cacheSnapshot) || !missingCount;
  const mergeNeedsReview = useMemo(() => {
    void mergeJournalTick;
    return needsPlaylistMergeReview(S.Platform.Storage);
  }, [mergeJournalTick, mergeOutcome]);

  function recover(maxTracks: number, scope?: any[]) {
    setMetadataRecovery(null);
    task.run(
      (job, progress) =>
        client.enrichMissingMetadata(data.tracks, {
          accountKey: data.uri === LIKED_URI ? data.metadataAccountKey || "" : "",
          maxTracks,
          batchSize: Number(batchRef.current),
          paceMs: 100,
          job,
          progress,
          scopeUris: scope && new Set(scope.map((track) => track.uri)),
          onUpdate: (updated: any[]) => {
            setData((current: any) =>
              current?.tracks && current.uri === data.uri
                ? { ...current, tracks: updated }
                : current,
            );
            const patches = new Map(
              updated
                .filter((track, i) => track !== data.tracks[i])
                .map((track) => [track.uri, track]),
            );
            setShuffle(
              (current) =>
                current?.map((track) => applyRecoveredMetadata(track, patches.get(track.uri))) ??
                null,
            );
          },
        }),
      setMetadataRecovery,
      { deliverCancelled: true },
    );
  }

  function pick(name: string) {
    setSelected((old) =>
      old.includes(name) ? old.filter((g) => g !== name) : [...old, name],
    );
    setShuffle(null);
  }

  function startCreditsScan(targetUris: string[] | null = null, forceRefresh = false) {
    if (!data?.tracks?.length || creditsTask.busy) return;
    const reqUri = data.uri;
    const reqRev = ++creditsRevRef.current;
    const previousResults = creditsResultsByUri;
    creditsTask.run(
      async (job, progress) =>
        scanPlaylistCredits(S, data.tracks, {
          job,
          progress,
          previousResultsByUri: previousResults,
          previousMeta: creditsMeta,
          targetUris,
          maxTracks: 100,
          batchSize: 10,
          paceMs: 250,
          forceRefresh,
          onActiveScanId: (scanId: string) => {
            if (creditsRevRef.current === reqRev && activeDataUriRef.current === reqUri) {
              creditsScanIdRef.current = scanId;
            } else if (scanId) {
              try {
                S.Credits?.cancel?.(scanId)?.catch?.(() => {});
              } catch {
                // Ignore cancel failure if host bridge is unavailable.
              }
            }
          },
          onPartial: (snap: any) => {
            if (creditsRevRef.current !== reqRev || activeDataUriRef.current !== reqUri) return;
            setCreditsResultsByUri(snap.resultsByUri);
            setCreditsMeta(snap.coverage);
          },
        }),
      (snap: any) => {
        if (creditsRevRef.current !== reqRev || activeDataUriRef.current !== reqUri) return;
        creditsScanIdRef.current = "";
        setCreditsResultsByUri(snap.resultsByUri);
        setCreditsMeta(snap.coverage);
      },
      { deliverCancelled: true },
    );
  }

  function load(input = uri, classifyGenres = false) {
    setPage(0);
    setData(null);
    setShuffle(null);
    task.run(async (job, progress) => {
      const started = globalThis.performance?.now?.() ?? Date.now();
      const collection = await client.collection(input, job, progress, {
        username: liked.savedUsername,
        onSnapshot: setData,
        onLoaded: setData,
      });
      if (!classifyGenres) return collection;
      const enrichmentStarted = globalThis.performance?.now?.() ?? Date.now();
      const tracks = await client.classify(
        collection.tracks,
        { key: settings.apiKey, lastfmFirst: true, musicbrainz: settings.musicbrainz },
        job,
        progress,
      );
      const finished = globalThis.performance?.now?.() ?? Date.now();
      const loadTiming = collection.loadTiming
        ? {
            ...collection.loadTiming,
            endToEndMs: Math.max(0, Math.round((finished - started) * 10) / 10),
            details: {
              ...collection.loadTiming.details,
              genreClassificationMs: Math.max(0, Math.round((finished - enrichmentStarted) * 10) / 10),
            },
          }
        : undefined;
      return { ...collection, tracks, ...(loadTiming ? { loadTiming } : {}) };
    }, setData);
  }

  function previewMerge() {
    setMergeOutcome(null);
    setMergeConfirm(null);
    setMergePlan(null);
    if (!tracks.length) {
      mergeTask.setStatus("Load a source collection first.");
      return;
    }
    const targetInput = mergeTargetUri.trim();
    mergeTask.run(
      async (job, progress) => {
        const { uri: validTarget } = idFromUri(targetInput, "playlist");
        progress("Reading target playlist for merge preview…");
        const target = await client.collection(validTarget, job, progress, {
          username: liked.savedUsername,
        });
        const plan = planPlaylistMerge(tracks, target.tracks || [], {
          preserveSourceDuplicates: mergePreserveDups,
        });
        return { targetUri: validTarget, targetName: target.name || validTarget, plan };
      },
      (res) => setMergePlan(res),
    );
  }

  function executeMerge() {
    if (!mergePlan || !mergeConfirm) return;
    const pending = mergeConfirm;
    const activePlan = mergePlan;
    setMergeConfirm(null);
    mergeTask.run(
      async (job, progress) => {
        const hasNativeAdd = typeof client.api.Playlists?.addTracks === "function";
        const hasWebToken = Boolean(client.api.Platform?.Session?.accessToken);
        const addTracks = hasNativeAdd
          ? async (tUri: string, uris: string[]) =>
              client.api.Playlists.addTracks(tUri, uris)
          : hasWebToken
            ? async (tUri: string, uris: string[]) => {
                const { id } = idFromUri(tUri, "playlist");
                return client.spotify(`/playlists/${id}/items`, "POST", { uris });
              }
            : undefined;
        return applyPlaylistMerge(
          pending.targetUri,
          activePlan.plan,
          mergeMode,
          {
            storage: S.Platform.Storage,
            readTarget: async (tUri: string) => {
              const target = await client.collection(tUri, job, progress, {
                username: liked.savedUsername,
              });
              return target.tracks || [];
            },
            ...(addTracks ? { addTracks } : {}),
          } as any,
          {
            storage: S.Platform.Storage,
            confirmationToken: pending.token,
            expectedToken: pending.token,
            job,
            progress: (info: any) =>
              progress(`Merged ${info.completed} of ${info.total} tracks…`),
          },
        );
      },
      (res) => {
        setMergeOutcome(res);
        setMergeJournalTick((n) => n + 1);
      },
    );
  }

  function runTransferExport() {
    try {
      const out = exportCollection(tracks, transferFormat, {
        name: data?.name || "Playlist",
      });
      setTransferExportText(out);
      if (out.length <= 1000000) {
        S.Platform.Clipboard.writeText(out);
        setTransferStatus(
          `Exported ${tracks.length} tracks as ${transferFormat.toUpperCase()} (${out.length} chars) and copied to clipboard.`,
        );
      } else {
        setTransferStatus(
          `Exported ${tracks.length} tracks (${out.length} chars); too large for Android clipboard.`,
        );
      }
    } catch (error) {
      setTransferStatus(error instanceof Error ? error.message : "Export failed.");
    }
  }

  function runTransferImportPreview() {
    try {
      const previewRes = importCollection(transferText, transferFormat, {
        catalog: data?.tracks || [],
      });
      setTransferPreview(previewRes);
      if (!previewRes.valid) {
        setTransferStatus(previewRes.errors.join(" ") || "Import preview invalid.");
      } else {
        setTransferStatus(
          `Previewed ${previewRes.summary.total} rows: ${previewRes.summary.matched} matched, ${previewRes.summary.ambiguous} ambiguous, ${previewRes.summary.unmatched} unmatched, ${previewRes.summary.unsupported} unsupported.`,
        );
      }
    } catch (error) {
      setTransferPreview(null);
      setTransferStatus(error instanceof Error ? error.message : "Import preview failed.");
    }
  }

  const sourceTab = (
    <View>
      <Label muted>
        Load a playlist, album, or Liked Songs—originals stay intact.
      </Label>
      <Button
        title="Load Liked Songs"
        disabled={task.busy}
        onPress={() => {
          setUri(LIKED_URI);
          load(LIKED_URI);
        }}
      />
      <Field
        label="Spotify collection link / URI"
        value={uri}
        onChange={setUri}
      />
      <Button
        title="Use current playing context"
        onPress={() => setUri(currentContext())}
      />
      <Button
        title="Load live playlist"
        disabled={task.busy || creditsTask.busy}
        onPress={() => load(uri, false)}
      />
      <Button
        title="Load and classify genres"
        disabled={task.busy || creditsTask.busy}
        onPress={() => load(uri, true)}
      />
      {cachedPlaylists.length ? (
        <Collapsible
          title="Cached playlists"
          summary={`${cachedPlaylists.length} saved`}
          open={cachedPlaylistsOpen}
          onToggle={setCachedPlaylistsOpen}
        >
          <Label muted>
            Instant local snapshots; verify live before copying or queueing.
          </Label>
          <Field
            label="Filter cached playlists"
            value={cachedPlaylistQuery}
            onChange={setCachedPlaylistQuery}
          />
          {filteredCachedPlaylists.length ? (
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
              {filteredCachedPlaylists.slice(0, 12).map((pl: any) => (
                <Button
                  key={pl.uri}
                  title={`${pl.name} (${pl.count}${!pl.isComplete ? " · incomplete" : !pl.isFresh ? " · stale" : ""})`}
                  disabled={task.busy || creditsTask.busy}
                  active={data?.uri === pl.uri}
                  onPress={() => {
                    stopCreditsScan();
                    setUri(pl.uri);
                    setPage(0);
                    setSelected([]);
                    setDiscoveryView("all");
                    setShuffle(null);
                    setData({
                      uri: pl.uri,
                      name: pl.name,
                      tracks: pl.tracks,
                      source: "Cached playlist snapshot",
                      skipped: 0,
                      cacheSnapshot: true,
                      snapshotKind: "playlist-index",
                      snapshotFresh: Boolean(pl.isFresh),
                      snapshotComplete: Boolean(pl.isComplete),
                      snapshotUpdatedAt: pl.updatedAt || 0,
                    });
                  }}
                />
              ))}
            </View>
          ) : (
            <Label muted>No cached playlists match that filter.</Label>
          )}
        </Collapsible>
      ) : null}
      {data ? (
        <View
          style={{
            padding: 12,
            backgroundColor: palette.card,
            borderRadius: 12,
            marginTop: 4,
          }}
        >
          <Label>{data.name}</Label>
          <Label muted>
            {data.tracks.length} tracks loaded · {data.source}
            {data.cacheSnapshot ? " (snapshot)" : ""}
          </Label>
          <Button
            title="Open Browse tab"
            onPress={() => setActiveTab("browse")}
          />
        </View>
      ) : null}
    </View>
  );

  const browseTab = data ? (
    <View>
      <Label large>{data.name}</Label>
      {data.cacheSnapshot ? (
        <View style={{ marginBottom: 6 }}>
          <Label muted>
            {data.snapshotKind === "playlist-index"
              ? `Cached snapshot (${data.snapshotFresh ? "fresh" : "stale"}, ${data.snapshotComplete ? "complete" : "incomplete"}); verify live before copy/queue.`
              : "Saved Liked Songs snapshot; copy/queue stay disabled until refresh finishes."}
          </Label>
          {data.snapshotKind === "playlist-index" ? (
            <Button
              title="Verify live playlist membership"
              disabled={task.busy || creditsTask.busy}
              onPress={() => load(data.uri, false)}
            />
          ) : null}
        </View>
      ) : null}
      {data.tracks.some((track: any) => track.metadataUnavailable) ? (
        <Label muted>
          {data.tracks.filter((track: any) => track.metadataUnavailable).length}{" "}
          saved tracks have unavailable metadata; their URIs remain in the preview.
        </Label>
      ) : null}
      {data.tracks.find((t: any) => t.genreStatus)?.genreStatus ? (
        <Label muted>{data.tracks.find((t: any) => t.genreStatus).genreStatus}</Label>
      ) : null}
      <Label muted>
        {data.source}. {unknownGenreCount(data.tracks)} tracks have unknown genres.{" "}
        {data.skipped} non-track rows omitted.
      </Label>
      {data.loadTiming ? <Label muted>{formatLikedLoadTiming(data.loadTiming)}</Label> : null}

      <Label large>Genre filter</Label>
      <Choices
        value={match}
        onChange={(v) => {
          setMatch(v);
          setShuffle(null);
        }}
        items={[
          ["any", "Match Any selected genre"],
          ["all", "Match All selected genres"],
        ]}
      />
      <Label>Selected: {selected.join(" · ") || "None"}</Label>
      <Field
        label="Find a genre"
        value={genreQuery}
        onChange={(v) => {
          setGenreQuery(v);
          setGenreLimit(80);
        }}
      />
      <Label>Genres</Label>
      {counts.length ? (
        counts
          .filter((g) => g.name.includes(genreQuery.toLowerCase().trim()))
          .slice(0, genreLimit)
          .map((g) => (
            <Button
              key={g.name}
              title={`${selected.includes(g.name) ? "✓ " : ""}${g.name} · ${g.count} (${g.percentage}%)`}
              active={selected.includes(g.name)}
              onPress={() => pick(g.name)}
            />
          ))
      ) : (
        <Label muted>
          No genre labels returned. Try a Last.fm key in Settings or another collection.
        </Label>
      )}
      {counts.filter((g) => g.name.includes(genreQuery.toLowerCase().trim())).length >
      genreLimit ? (
        <Button title="Show more genres" onPress={() => setGenreLimit(genreLimit + 80)} />
      ) : null}
      <Button
        title="Clear selection"
        onPress={() => {
          setSelected([]);
          setMinRating("");
          setForgotten(false);
          setDiscoveryView("all");
          setShuffle(null);
        }}
      />

      <Label large>Local Discovery &amp; Smart Collections</Label>
      <Choices
        value={discoveryView}
        onChange={(v) => {
          setDiscoveryView(v);
          setShuffle(null);
        }}
        items={[
          ["all", "Loaded collection"],
          ["radio", "Local Taste Radio"],
          ...LOCAL_COLLECTION_IDS.map((id): [string, string] => [
            id,
            `${(LOCAL_COLLECTION_LABELS as Record<string, string>)[id]} (${discoveryProjection?.counts?.[id] ?? 0})`,
          ]),
        ]}
      />
      {discoveryView === "radio" ? (
        <View>
          <Field
            label="Deterministic radio seed"
            value={radioSeed}
            onChange={(v) => {
              setRadioSeed(v);
              setShuffle(null);
            }}
          />
          <Choices
            value={radioArtistCap}
            onChange={(cap) => {
              discoveryPrefsStore.setMaxPerArtist(Number(cap));
              setRadioArtistCap(cap);
              setDiscoveryTick((n) => n + 1);
              setShuffle(null);
            }}
            items={[
              ["1", "Cap: 1 per artist"],
              ["2", "Cap: 2 per artist"],
              ["3", "Cap: 3 per artist"],
              ["5", "Cap: 5 per artist"],
            ]}
          />
          <Label muted>
            Deterministic ranking using local history, likes, genres, and recency.
          </Label>
        </View>
      ) : null}
      <Button
        title={
          showDiscoveryFilters
            ? "Hide opt-in discovery filters & artist exclusions"
            : "Discovery filters & artist exclusions (opt-in)"
        }
        active={showDiscoveryFilters}
        onPress={() => setShowDiscoveryFilters((v) => !v)}
      />
      {showDiscoveryFilters ? (
        <View>
          <Label muted>Opt-in explicit filter (off by default):</Label>
          <Choices
            value={discoveryProjection?.prefs?.explicitFilter || "off"}
            onChange={(mode) => {
              discoveryPrefsStore.setExplicitFilter(mode);
              setDiscoveryTick((n) => n + 1);
              setShuffle(null);
            }}
            items={[
              ["off", "Explicit: Off (All)"],
              ["hide-explicit", "Hide known explicit"],
              ["clean-only", "Verified clean only"],
            ]}
          />
          <Label muted>Opt-in version exclusions:</Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
            {KEYWORD_PRESETS.map((p) => {
              const active = Boolean(
                discoveryProjection?.prefs?.excludedVersionPresets?.[p.id],
              );
              return (
                <Button
                  key={p.id}
                  title={`${p.label}${active ? " ✓" : ""}`}
                  active={active}
                  onPress={() => {
                    discoveryPrefsStore.toggleVersionFilter(p.id, !active);
                    setDiscoveryTick((n) => n + 1);
                    setShuffle(null);
                  }}
                />
              );
            })}
          </View>
          <Field
            label="Exclude artist from local discovery"
            value={excludeArtistInput}
            onChange={setExcludeArtistInput}
          />
          <Button
            title="Add excluded artist"
            disabled={!excludeArtistInput.trim()}
            onPress={() => {
              discoveryPrefsStore.excludeArtist(excludeArtistInput);
              setExcludeArtistInput("");
              setDiscoveryTick((n) => n + 1);
              setShuffle(null);
            }}
          />
          {Object.values(discoveryProjection?.prefs?.excludedArtists || {}).map(
            (entry: any) => (
              <Button
                key={entry.key}
                title={`Include ${entry.name}`}
                onPress={() => {
                  discoveryPrefsStore.includeArtist(entry.key);
                  setDiscoveryTick((n) => n + 1);
                  setShuffle(null);
                }}
              />
            ),
          )}
        </View>
      ) : null}

      <Label>Rating &amp; Forgotten filters</Label>
      <Choices
        value={minRating}
        onChange={(v) => {
          setMinRating(v);
          setShuffle(null);
        }}
        items={[
          ["", "Any personal rating"],
          ["7", "Rated 7★+"],
          ["8", "Rated 8★+"],
          ["9", "Rated 9–10★"],
          ["-1", "Unrated only"],
        ]}
      />
      <Toggle
        label="Forgotten favorites only (30d+ unplayed)"
        value={forgotten}
        onChange={(v) => {
          setForgotten(v);
          setShuffle(null);
        }}
      />
      <Field
        label="Name for a genre selection preset"
        value={preset}
        onChange={setPreset}
      />
      <Button
        title="Save this genre preset"
        disabled={!preset.trim() || !selected.length}
        onPress={() => {
          const next = {
            ...presets,
            [preset.trim().slice(0, 60)]: { genres: selected, match },
          };
          S.Platform.Storage.set("genre-presets", next);
          setPresets(next);
        }}
      />
      {Object.entries(presets).map(([name, value]: [string, any]) => (
        <View key={name}>
          <Button
            title={`Load preset: ${name}`}
            onPress={() => {
              setSelected(value.genres);
              setMatch(value.match);
              setShuffle(null);
            }}
          />
          <Button
            title={`Delete preset: ${name}`}
            onPress={() => {
              const next = { ...presets };
              delete next[name];
              S.Platform.Storage.set("genre-presets", next);
              setPresets(next);
            }}
          />
        </View>
      ))}
      <Button
        title="Shuffle matching preview"
        disabled={!creditsFiltered.length}
        onPress={() => setShuffle(smartShuffle(creditsFiltered))}
      />
      <Button title="Restore playlist order" onPress={() => setShuffle(null)} />
      <Actions
        key={data.uri}
        client={client}
        tracks={tracks}
        name={
          selectedContributors.length || creditsQuery.trim()
            ? `${data.name} · credits`
            : `${data.name} · genres`
        }
        blocked={task.busy || creditsTask.busy || Boolean(data.cacheSnapshot)}
      />
      <Results
        tracks={tracks}
        resetKey={JSON.stringify([
          data.uri,
          discoveryView,
          radioSeed,
          radioArtistCap,
          discoveryTick,
          selected,
          match,
          minRating,
          forgotten,
          creditsRoleScope,
          selectedContributors,
          creditsQuery,
          Boolean(shuffle),
        ])}
        currentPage={page}
        onPageChange={setPage}
        onRate={() => setRatingTick((n) => n + 1)}
      />
    </View>
  ) : (
    <View>
      <Label muted>Load a collection in the Source tab to filter and browse results.</Label>
      <Button title="Go to Source" onPress={() => setActiveTab("source")} />
    </View>
  );

  const toolsTab = (
    <View>
      <Label muted>
        Audit, merge, transfer (JSON/CSV/M3U8), and read-only batch-like planning.
      </Label>

      <Collapsible
        title="Playlist Audit"
        summary={auditResult ? `${auditResult.summary.totalIssues} issues` : "Read-only"}
        defaultOpen
      >
        <Label muted>
          Checks duplicates, variants, unavailable items, runs, and stale tracks locally.
        </Label>
        <Button
          title="Run playlist audit"
          disabled={!data?.tracks?.length}
          onPress={() => setAuditResult(auditPlaylist(tracks.length ? tracks : data.tracks))}
        />
        {auditResult ? (
          <View style={{ marginTop: 4 }}>
            <Label>
              {auditResult.summary.totalIssues} issues across {auditResult.summary.totalTracks} tracks
            </Label>
            <Label muted>
              Unavailable: {auditResult.summary.unavailableCount} · Exact dups:{" "}
              {auditResult.summary.exactDuplicateCount} · Variants:{" "}
              {auditResult.summary.variantDuplicateCount} · Artist runs:{" "}
              {auditResult.summary.artistRunCount} · Album runs:{" "}
              {auditResult.summary.albumRunCount} · Stale: {auditResult.summary.staleCount}
            </Label>
            <Label muted>
              Unknown — availability: {auditResult.summary.unknownAvailabilityCount}, metadata:{" "}
              {auditResult.summary.unknownMetadataCount}, staleness:{" "}
              {auditResult.summary.unknownStalenessCount}, explicit:{" "}
              {auditResult.summary.unknownExplicitCount}
            </Label>
            {auditResult.exactDuplicates.slice(0, 5).map((d: any) => (
              <Label key={`ex-${d.index}`} muted>
                Exact dup #{d.index + 1}: {d.track?.title || d.uri}
              </Label>
            ))}
            {auditResult.variantDuplicates.slice(0, 5).map((d: any) => (
              <Label key={`vr-${d.index}`} muted>
                Variant dup #{d.index + 1}: {d.track?.title || d.uri}
                {d.differences?.length ? ` (${d.differences.join(", ")})` : ""}
              </Label>
            ))}
            {auditResult.artistRuns.slice(0, 5).map((r: any) => (
              <Label key={`ar-${r.startIndex}`} muted>
                Artist run: {r.artist} ×{r.length} (#{r.startIndex + 1}–{r.endIndex + 1})
              </Label>
            ))}
            <Button title="Clear audit" onPress={() => setAuditResult(null)} />
          </View>
        ) : null}
      </Collapsible>

      <Collapsible
        title="Playlist Merge"
        summary={mergePlan ? `${mergePlan.plan.summary.freshCount} fresh` : "Preview first"}
      >
        <Label muted>
          Previews fresh vs duplicate tracks against a target playlist before any write.
        </Label>
        {mergeNeedsReview ? (
          <View style={{ marginBottom: 6 }}>
            <Label muted>
              Previous merge has an unknown or pending outcome. Inspect Spotify before merging again.
            </Label>
            <Button
              title="Acknowledge previous merge"
              onPress={() => {
                acknowledgePlaylistMerge(S.Platform.Storage);
                setMergeJournalTick((n) => n + 1);
              }}
            />
          </View>
        ) : null}
        <Field
          label="Target playlist URI for merge"
          value={mergeTargetUri}
          onChange={(v) => {
            setMergeTargetUri(v);
            setMergeConfirm(null);
          }}
        />
        <Toggle
          label="Preserve duplicate tracks in source"
          value={mergePreserveDups}
          onChange={(v) => {
            setMergePreserveDups(v);
            setMergePlan(null);
            setMergeConfirm(null);
          }}
        />
        <Choices
          value={mergeMode}
          onChange={(v) => {
            setMergeMode(v);
            setMergeConfirm(null);
          }}
          items={[
            ["fresh-only", "Fresh tracks only"],
            ["all", "All tracks"],
          ]}
        />
        <Button
          title="Preview merge plan"
          disabled={mergeTask.busy || !tracks.length || !mergeTargetUri.trim()}
          onPress={previewMerge}
        />
        <Status task={mergeTask} />
        {mergePlan ? (
          <View style={{ marginTop: 4 }}>
            <Label>
              Target: {mergePlan.targetName} ({mergePlan.plan.summary.targetCount} tracks)
            </Label>
            <Label muted>
              Source: {mergePlan.plan.summary.sourceCount} · Fresh:{" "}
              {mergePlan.plan.summary.freshCount} · In target:{" "}
              {mergePlan.plan.summary.targetDuplicateCount} · Source dups:{" "}
              {mergePlan.plan.summary.sourceDuplicateCount} · Invalid:{" "}
              {mergePlan.plan.summary.invalidSourceCount}
            </Label>
            {!mergeConfirm ? (
              <Button
                title="Stage merge confirmation"
                disabled={mergeTask.busy || mergeNeedsReview}
                onPress={() =>
                  setMergeConfirm({
                    targetUri: mergePlan.targetUri,
                    token: `${Date.now()}:${Math.random()}`,
                  })
                }
              />
            ) : (
              <View>
                <Label>
                  Add{" "}
                  {mergeMode === "all"
                    ? mergePlan.plan.source.length
                    : mergePlan.plan.fresh.length}{" "}
                  tracks to “{mergePlan.targetName}”?
                </Label>
                <Button
                  title="Confirm merge"
                  disabled={mergeTask.busy || mergeNeedsReview}
                  onPress={executeMerge}
                />
                <Button title="Cancel merge" onPress={() => setMergeConfirm(null)} />
              </View>
            )}
          </View>
        ) : null}
        {mergeOutcome ? (
          <Label muted>
            Merge {mergeOutcome.status}: added {mergeOutcome.value?.added ?? 0}, failed{" "}
            {mergeOutcome.value?.failed ?? 0}.
            {mergeOutcome.reasons?.length ? ` ${mergeOutcome.reasons.join(" ")}` : ""}
          </Label>
        ) : null}
      </Collapsible>

      <Collapsible
        title="Collection Transfer (JSON / CSV / M3U8)"
        summary={transferFormat.toUpperCase()}
      >
        <Label muted>
          Bounded copy/paste text export and preview import (no file picker required).
        </Label>
        <Choices
          value={transferFormat}
          onChange={(fmt) => {
            setTransferFormat(fmt);
            setTransferPreview(null);
            setTransferStatus("");
          }}
          items={[
            ["json", "JSON"],
            ["csv", "CSV"],
            ["m3u8", "M3U8"],
          ]}
        />
        <Button
          title={`Export preview as ${transferFormat.toUpperCase()}`}
          disabled={!tracks.length}
          onPress={runTransferExport}
        />
        {transferExportText ? (
          <Label muted>
            Last export ready ({transferExportText.length} chars).
          </Label>
        ) : null}
        <Label muted>Paste JSON, CSV, or M3U8 text to preview import:</Label>
        <TextInput
          tag="plus:field"
          value={transferText}
          onChangeText={(next) => {
            setTransferText(next);
            setTransferPreview(null);
          }}
          multiline
          style={{
            color: palette.text,
            backgroundColor: palette.card,
            fontSize: 14,
            padding: 12,
            borderRadius: 10,
            minHeight: 96,
            marginBottom: 8,
          }}
        />
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
          <Button
            title="Preview import"
            disabled={!transferText.trim()}
            onPress={runTransferImportPreview}
          />
          <Button
            title="Clear transfer draft"
            disabled={!transferText && !transferPreview && !transferExportText}
            onPress={() => {
              setTransferText("");
              setTransferExportText("");
              setTransferPreview(null);
              setTransferStatus("");
            }}
          />
        </View>
        {transferStatus ? <Label muted>{transferStatus}</Label> : null}
        {transferPreview?.valid ? (
          <View style={{ marginTop: 4 }}>
            <Label muted>
              Matched {transferPreview.summary.matched}/{transferPreview.summary.total} (exact:{" "}
              {transferPreview.summary.exactUri}, ambiguous: {transferPreview.summary.ambiguous},
              unmatched: {transferPreview.summary.unmatched}, unsupported:{" "}
              {transferPreview.summary.unsupported})
            </Label>
            {transferPreview.rows.slice(0, 6).map((row: any) => (
              <Label key={`tr-${row.index}`} muted>
                #{row.index + 1} [{row.matchStatus}]{" "}
                {row.parsed?.title || row.resolvedUri || row.parsed?.rawLocation || "empty"}
              </Label>
            ))}
            {transferPreview.resolvedTracks?.length ? (
              <Button
                title={`Load ${transferPreview.resolvedTracks.length} imported tracks into Browse`}
                onPress={() => {
                  setData({
                    uri: `local:import:${Date.now()}`,
                    name: `Imported ${transferFormat.toUpperCase()} preview`,
                    tracks: transferPreview.resolvedTracks,
                    source: `Imported ${transferFormat.toUpperCase()} transfer`,
                    skipped:
                      transferPreview.summary.unmatched + transferPreview.summary.unsupported,
                  });
                  setSelected([]);
                  setDiscoveryView("all");
                  setShuffle(null);
                  setPage(0);
                  setActiveTab("browse");
                }}
              />
            ) : null}
          </View>
        ) : null}
      </Collapsible>

      <Collapsible
        title="Batch-Like Planner (Read-Only)"
        summary={batchLikePlan ? `${batchLikePlan.summary.candidateCount} planned` : "Gated"}
      >
        <Label muted>
          Read-only preview only—no batch like/unlike host mutations are enabled.
        </Label>
        <Choices
          value={batchLikeAction}
          onChange={(next) => {
            setBatchLikeAction(next);
            setBatchLikePlan(null);
          }}
          items={[
            ["like", "Plan Like"],
            ["unlike", "Plan Unlike"],
          ]}
        />
        <Button
          title="Preview batch-like plan (read-only)"
          disabled={!tracks.length}
          onPress={() =>
            setBatchLikePlan(
              planBatchLikes(tracks, {
                action: batchLikeAction,
              }),
            )
          }
        />
        {batchLikePlan ? (
          <View style={{ marginTop: 4 }}>
            <Label muted>
              Status: {batchLikePlan.capabilityStatus} (readOnly=true, canApply=false)
            </Label>
            <Label muted>
              Candidates: {batchLikePlan.summary.candidateCount} in{" "}
              {batchLikePlan.summary.chunkCount} chunk(s) · Already target state:{" "}
              {batchLikePlan.summary.alreadyInTargetStateCount} · Duplicates:{" "}
              {batchLikePlan.summary.duplicateInputCount} · Unknown state:{" "}
              {batchLikePlan.summary.unknownLikeStateCount}
            </Label>
            <Label muted>{batchLikePlan.capabilityGate.reason}</Label>
          </View>
        ) : null}
      </Collapsible>

      <Collapsible
        title="Metadata Batch Probe &amp; Recovery"
        summary={data ? `${missingCount} missing` : "Load first"}
        open={metadataOpen}
        onToggle={setMetadataOpen}
      >
        {data ? (
          <View>
            <Label muted>Batch size for extended metadata probe and recovery.</Label>
            <Choices
              value={metadataBatchSize}
              disabled={task.busy}
              onChange={(value) => {
                batchRef.current = value;
                setMetadataBatchSize(value);
              }}
              items={[
                ["3", "3 per request"],
                ["5", "5 per request"],
                ["10", "10 per request"],
                ["25", "25 per request"],
                ["50", "50 per request"],
              ]}
            />
            <Button
              title={`Probe Spotify batch metadata (${metadataBatchSize} tracks)`}
              disabled={task.busy || !data.tracks.length}
              onPress={() => {
                setMetadataProbe(null);
                task.run(async (job, progress) => {
                  progress("Checking Spotify batch metadata…");
                  return client.probeExtendedMetadata(
                    [...new Set(data.tracks.map((track: any) => track.uri))].slice(
                      0,
                      Number(batchRef.current),
                    ),
                    job,
                  );
                }, setMetadataProbe);
              }}
            />
            {metadataProbe ? (
              <Label muted>
                Batch response: {metadataProbe.matched}/{metadataProbe.requested} tracks,{" "}
                {metadataProbe.responseBytes} bytes.{" "}
                {metadataProbe.entries
                  .slice(0, 5)
                  .map((entry: any) => {
                    const metadata = entry.metadata;
                    const details = metadata
                      ? [
                          metadata.title,
                          metadata.artist,
                          metadata.durationMs ? `${Math.round(metadata.durationMs / 1000)}s` : "",
                        ]
                          .filter(Boolean)
                          .join(" — ")
                      : "Track fields not recognized";
                    return `${entry.statusCode || "no item status"} · ${details} · ${entry.payloadBytes} bytes · ${entry.typeUrl || "no type URL"}`;
                  })
                  .join("; ")}
                {metadataProbe.entries.length > 5
                  ? ` · ${metadataProbe.entries.length - 5} more entries`
                  : ""}
              </Label>
            ) : null}
            <Button
              title="Fetch current page (up to 40)"
              disabled={recoverDisabled}
              onPress={() => recover(40, tracks.slice(pageStart, pageStart + 40))}
            />
            <Button
              title={`Fetch next ${Number(metadataBatchSize) * 10} missing (up to 10 requests)`}
              disabled={recoverDisabled}
              onPress={() => recover(Number(batchRef.current) * 10)}
            />
            <Button
              title={`Fetch all missing metadata (about ${Math.ceil(missingCount / Number(metadataBatchSize))} requests)`}
              disabled={recoverDisabled}
              onPress={() => recover(Infinity)}
            />
            {metadataRecovery ? (
              <Label muted>
                Metadata recovery: {metadataRecovery.updated} updated, {metadataRecovery.checked}{" "}
                checked, {metadataRecovery.unavailable} unavailable, {metadataRecovery.remaining}{" "}
                remaining{metadataRecovery.cancelled ? "; stopped" : ""}
                {metadataRecovery.stopReason ? `; ${metadataRecovery.stopReason}` : ""}. Liked Songs
                snapshot: {metadataRecovery.snapshotStatus}.
              </Label>
            ) : null}
          </View>
        ) : (
          <Label muted>Load a collection in Source to probe or recover metadata.</Label>
        )}
      </Collapsible>

      <Collapsible
        title="Producer &amp; Writer Credits"
        summary={
          creditsCoverage
            ? `${creditsCoverage.scannedUnique}/${creditsCoverage.uniqueTracks} scanned`
            : "Load first"
        }
        open={creditsOpen}
        onToggle={setCreditsOpen}
      >
        {creditsCoverage ? (
          <View>
            <Label muted>
              Scans up to 100 unique tracks per pass using the shared Song Credits cache.
            </Label>
            <Label muted>
              {creditsCoverage.scannedUnique === 0 && !creditsTask.busy
                ? `Ready to scan ${creditsCoverage.uniqueTracks} unique tracks (${creditsCoverage.totalOccurrences} total rows).`
                : `Coverage: ${creditsCoverage.resolvedWithRoles} with producer/writer · ${creditsCoverage.resolvedWithoutProducerWriter} loaded without producer/writer · ${creditsCoverage.confirmedEmpty} confirmed empty · ${creditsCoverage.failedOrUnsupported} failed/unsupported · ${creditsCoverage.unscanned} unscanned (${creditsCoverage.cacheHits} cached, ${creditsCoverage.networkFetched} fetched).`}
            </Label>
            {creditsCoverage.coverageNotice ? (
              <Label muted>⚠ {creditsCoverage.coverageNotice}</Label>
            ) : null}
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
              {creditsCoverage.scannedUnique === 0 ? (
                <Button
                  title={`Scan credits (${Math.min(100, creditsCoverage.uniqueTracks)} tracks)`}
                  disabled={creditsTask.busy || task.busy || !creditsCoverage.uniqueTracks}
                  onPress={() => startCreditsScan(null, false)}
                />
              ) : null}
              {creditsCoverage.scannedUnique > 0 && creditsCoverage.unscanned > 0 ? (
                <Button
                  title={`Scan next ${Math.min(100, creditsCoverage.unscanned)} unscanned`}
                  disabled={creditsTask.busy || task.busy}
                  onPress={() => startCreditsScan(null, false)}
                />
              ) : null}
              {creditsCoverage.retryableUris.length > 0 ? (
                <Button
                  title={
                    creditsCoverage.retryableUris.length > 100
                      ? `Retry failed (100 of ${creditsCoverage.retryableUris.length})`
                      : `Retry failed (${creditsCoverage.retryableUris.length})`
                  }
                  disabled={creditsTask.busy || task.busy}
                  onPress={() => startCreditsScan(creditsCoverage.retryableUris, false)}
                />
              ) : null}
              {creditsTask.busy ? (
                <Button title="Stop credits scan" onPress={stopCreditsScan} />
              ) : null}
            </View>
            {creditsTask.status ? <Label muted>{creditsTask.status}</Label> : null}
            {creditsCoverage.scannedUnique > 0 || contributorIndex.length > 0 ? (
              <View style={{ marginTop: 6 }}>
                <Choices
                  value={creditsRoleScope}
                  onChange={(scope) => {
                    setCreditsRoleScope(scope);
                    setSelectedContributors([]);
                    setContributorLimit(24);
                    setShuffle(null);
                  }}
                  items={CREDIT_ROLE_SCOPES as Array<[string, string]>}
                />
                <Field
                  label="Filter by producer, writer, or role"
                  value={creditsQuery}
                  onChange={(q) => {
                    setCreditsQuery(q);
                    setContributorLimit(24);
                    setShuffle(null);
                  }}
                />
                {matchingContributors.length ? (
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
                    {matchingContributors.slice(0, contributorLimit).map((c: any) => {
                      const active = selectedContributors.includes(c.key);
                      return (
                        <Button
                          key={c.key}
                          title={`${active ? "✓ " : ""}${c.name} · ${c.tracksMatched}`}
                          active={active}
                          onPress={() => {
                            setSelectedContributors((old) =>
                              old.includes(c.key)
                                ? old.filter((k) => k !== c.key)
                                : [...old, c.key],
                            );
                            setShuffle(null);
                          }}
                        />
                      );
                    })}
                  </View>
                ) : (
                  <Label muted>No matching producer or writer credits found so far.</Label>
                )}
                {matchingContributors.length > 24 ? (
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
                    {contributorLimit < matchingContributors.length ? (
                      <Button
                        title={`Show ${Math.min(50, matchingContributors.length - contributorLimit)} more contributors`}
                        onPress={() =>
                          setContributorLimit((n) =>
                            Math.min(matchingContributors.length, n + 50),
                          )
                        }
                      />
                    ) : null}
                    {contributorLimit > 24 ? (
                      <Button
                        title="Show fewer contributors"
                        onPress={() => setContributorLimit(24)}
                      />
                    ) : null}
                  </View>
                ) : null}
                {selectedContributorEntries.some((c: any) => c.linkable && c.artistUri) ? (
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
                    {selectedContributorEntries
                      .filter((c: any) => c.linkable && c.artistUri)
                      .slice(0, 6)
                      .map((c: any) => (
                        <Button
                          key={`open-${c.key}`}
                          title={`Open artist: ${c.name}`}
                          onPress={() => S.Navigation.openSpotify(c.artistUri)}
                        />
                      ))}
                  </View>
                ) : null}
                {selectedContributors.length > 0 || creditsQuery.trim() ? (
                  <Button
                    title="Clear credits filter"
                    onPress={() => {
                      setSelectedContributors([]);
                      setCreditsQuery("");
                      setShuffle(null);
                    }}
                  />
                ) : null}
              </View>
            ) : null}
          </View>
        ) : (
          <Label muted>Load a collection in Source to scan track credits.</Label>
        )}
      </Collapsible>
    </View>
  );

  const settingsTab = (
    <View>
      <Label muted>Private API keys, metadata fallbacks, and account options.</Label>
      <Field
        label="Optional: your Last.fm API key (for tag fallback)"
        value={settings.key}
        onChange={settings.setKey}
        secret
      />
      <Label muted>Saved privately in this extension; sent only with Last.fm lookups.</Label>
      <Button title="Save key" onPress={settings.save} />
      <Button title="Remove saved key" onPress={settings.clear} />
      {settings.status ? <Label muted>{settings.status}</Label> : null}

      <Toggle
        label="Use MusicBrainz fallback (no API key)"
        value={settings.musicbrainz}
        onChange={settings.setMusicBrainz}
      />
      <Label muted>Sends artist names only when enabled; large libraries are slower.</Label>
      {settings.optionStatus ? <Label muted>{settings.optionStatus}</Label> : null}

      <Button
        title="Liked Songs account options"
        active={likedOptionsOpen}
        onPress={() => setLikedOptionsOpen(!likedOptionsOpen)}
      />
      {likedOptionsOpen ? (
        <View>
          <Field
            label="Spotify username (only if automatic account lookup fails)"
            value={liked.username}
            onChange={liked.setUsername}
          />
          <Label muted>Leave blank to auto-detect; use your account username, not display name.</Label>
          <Button title="Save username option" onPress={liked.save} />
          {liked.status ? <Label muted>{liked.status}</Label> : null}
        </View>
      ) : null}
    </View>
  );

  return (
    <Page title="Playlist Plus · Android">
      <Tabs
        activeId={activeTab}
        onChange={setActiveTab}
        items={[
          { id: "source", label: "Source", content: sourceTab },
          { id: "browse", label: "Browse", content: browseTab },
          { id: "tools", label: "Tools", content: toolsTab },
          { id: "settings", label: "Settings", content: settingsTab },
        ]}
      />
      <Status task={task} />
    </Page>
  );
}

register("Playlist Plus", App, ["playlist", "album"]);
