import { LIKED_URI } from "../../shared/liked-songs.mjs";
import React, { useEffect, useMemo, useRef, useState } from "react";
import { View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient, formatLikedLoadTiming } from "../../shared/data.mjs";
import {
  applyRecoveredMetadata,
  filterTracks,
  genreCounts,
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
import {
  Page,
  Label,
  Field,
  Button,
  Choices,
  Toggle,
  Results,
  Actions,
  useTask,
  Status,
  initialUri,
  currentContext,
  register,
  useLikedSource,
  LikedSongsSource,
  useGenreSettings,
  GenreSettings,
} from "../../shared/ui";
const client = new DataClient(S);
const ratingsStore = new RatingsStore(S.Platform.Storage);
const statsBridge = new StatsBridge(S.Platform.Storage);
const discoveryPrefsStore = new DiscoveryPrefsStore(S.Platform.Storage);
function App() {
  const liked = useLikedSource();
  const [uri, setUri] = useState(initialUri),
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
    [metadataProbe, setMetadataProbe] = useState<any>(null),
    [metadataBatchSize, setMetadataBatchSize] = useState("50"), batchRef = useRef("50"),
    [metadataRecovery, setMetadataRecovery] = useState<any>(null),
    [creditsResultsByUri, setCreditsResultsByUri] = useState<Record<string, any>>({}),
    [creditsMeta, setCreditsMeta] = useState<any>({}),
    [creditsRoleScope, setCreditsRoleScope] = useState("producers_writers"),
    [creditsQuery, setCreditsQuery] = useState(""),
    [selectedContributors, setSelectedContributors] = useState<string[]>([]),
    [contributorLimit, setContributorLimit] = useState(24),
    task = useTask(),
    creditsTask = useTask(),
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
  const missingCount = useMemo(() => data?.tracks?.filter((t: any) => t.metadataUnavailable || !(Number.isSafeInteger(t.durationMs) && t.durationMs > 0)).length || 0, [data]);
  const recoverDisabled = task.busy || Boolean(data?.cacheSnapshot) || !missingCount;
  function recover(maxTracks: number, scope?: any[]) {
    setMetadataRecovery(null);
    task.run((job, progress) => client.enrichMissingMetadata(data.tracks, {
      accountKey: data.uri === LIKED_URI ? (data.metadataAccountKey || "") : "",
      maxTracks, batchSize: Number(batchRef.current), paceMs: 100, job, progress,
      scopeUris: scope && new Set(scope.map(track => track.uri)),
      onUpdate: (updated: any[]) => {
        setData((current: any) => current?.tracks && current.uri === data.uri ? { ...current, tracks: updated } : current);
        const patches = new Map(updated.filter((track, i) => track !== data.tracks[i]).map(track => [track.uri, track]));
        setShuffle(current => current?.map(track => applyRecoveredMetadata(track, patches.get(track.uri))) ?? null);
      },
    }), setMetadataRecovery, { deliverCancelled: true });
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
      const loadTiming = collection.loadTiming ? {
        ...collection.loadTiming,
        endToEndMs: Math.max(0, Math.round((finished - started) * 10) / 10),
        details: {
          ...collection.loadTiming.details,
          genreClassificationMs: Math.max(0, Math.round((finished - enrichmentStarted) * 10) / 10),
        },
      } : undefined;
      return { ...collection, tracks, ...(loadTiming ? { loadTiming } : {}) };
    }, setData);
  }
  return (
    <Page title="Playlist Plus · Android">
      <Label muted>
        Filter a collection by genre. Select one or more tags, choose Any or
        All, and review the results. The original playlist stays intact.
      </Label>
      <LikedSongsSource
        settings={liked}
        busy={task.busy}
        onLoad={() => {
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
      {cachedPlaylists.length ? (
        <View style={{ marginBottom: 6 }}>
          <Label muted>
            Cached playlist snapshots ({cachedPlaylists.length} · instant credits scan; load live playlist to verify membership before copy/queue):
          </Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
            {cachedPlaylists.slice(0, 10).map((pl: any) => (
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
        </View>
      ) : null}
      <GenreSettings settings={settings} />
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
      <Status task={task} />
      {data ? (
        <View>
          <Label large>{data.name}</Label>
          {data.cacheSnapshot ? (
            <View style={{ marginBottom: 6 }}>
              <Label muted>
                {data.snapshotKind === "playlist-index"
                  ? `Showing a cached playlist snapshot (${data.snapshotFresh ? "fresh" : "stale"}, ${data.snapshotComplete ? "complete" : "incomplete"}). You can scan credits immediately, but copy and queue actions stay disabled until live playlist membership is verified.`
                  : "Showing a complete saved snapshot while Spotify refreshes Liked Songs. Copy and queue actions stay disabled until refresh succeeds."}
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
              {
                data.tracks.filter((track: any) => track.metadataUnavailable)
                  .length
              }{" "}
              saved tracks have unavailable metadata; their URIs remain in the
              preview.
            </Label>
          ) : null}
          {data.tracks.find((t: any) => t.genreStatus)?.genreStatus ? (
            <Label muted>{data.tracks.find((t: any) => t.genreStatus).genreStatus}</Label>
          ) : null}
          <Label muted>
            {data.source}.{" "}
            {unknownGenreCount(data.tracks)} tracks
            have unknown genres. Unknown tracks cannot match genre filters. With no genres selected, all loaded songs are shown.{" "}
            {data.skipped} non-track rows omitted.
          </Label>
          {data.loadTiming ? <Label muted>{formatLikedLoadTiming(data.loadTiming)}</Label> : null}
          <Label muted>Metadata batch size for probe and recovery</Label>
          <Choices
            value={metadataBatchSize}
            disabled={task.busy} onChange={value => { batchRef.current = value; setMetadataBatchSize(value); }}
            items={[["3", "3 per request"], ["5", "5 per request"], ["10", "10 per request"], ["25", "25 per request"], ["50", "50 per request"]]}
          />
          <Button
            title={`Probe Spotify batch metadata (${metadataBatchSize} tracks)`}
            disabled={task.busy || !data.tracks.length}
            onPress={() => {
              setMetadataProbe(null);
              task.run(async (job, progress) => {
                progress("Checking Spotify batch metadata…");
                return client.probeExtendedMetadata(
                  [...new Set(data.tracks.map((track: any) => track.uri))].slice(0, Number(batchRef.current)),
                  job,
                );
              }, setMetadataProbe);
            }}
          />
          {metadataProbe ? (
            <Label muted>
              Batch response: {metadataProbe.matched}/{metadataProbe.requested} tracks, {metadataProbe.responseBytes} bytes.{" "}
                {metadataProbe.entries.slice(0, 5).map((entry: any) => {
                  const metadata = entry.metadata;
                  const details = metadata
                    ? [metadata.title, metadata.artist, metadata.durationMs ? `${Math.round(metadata.durationMs / 1000)}s` : ""].filter(Boolean).join(" — ")
                    : "Track fields not recognized";
                  return `${entry.statusCode || "no item status"} · ${details} · ${entry.payloadBytes} bytes · ${entry.typeUrl || "no type URL"}`;
                }).join("; ")}
              {metadataProbe.entries.length > 5 ? ` · ${metadataProbe.entries.length - 5} more entries` : ""}
            </Label>
          ) : null}
          <Button title="Fetch current page (up to 40)" disabled={recoverDisabled} onPress={() => recover(40, tracks.slice(pageStart, pageStart + 40))} />
          <Button title={`Fetch next ${Number(metadataBatchSize) * 10} missing (up to 10 requests)`} disabled={recoverDisabled} onPress={() => recover(Number(batchRef.current) * 10)} />
          <Button title={`Fetch all missing metadata (about ${Math.ceil(missingCount / Number(metadataBatchSize))} requests)`} disabled={recoverDisabled} onPress={() => recover(Infinity)} />
          {metadataRecovery ? <Label muted>
            Metadata recovery: {metadataRecovery.updated} updated, {metadataRecovery.checked} checked, {metadataRecovery.unavailable} unavailable, {metadataRecovery.remaining} remaining{metadataRecovery.cancelled ? "; stopped" : ""}{metadataRecovery.stopReason ? `; ${metadataRecovery.stopReason}` : ""}. Liked Songs snapshot: {metadataRecovery.snapshotStatus}.
          </Label> : null}
          <Label large>Producer &amp; Writer Credits (Phase 4)</Label>
          <Label muted>
            Explicitly scans unique tracks in the selected playlist (up to 100 per pass, sharing the Song Credits cache).
          </Label>
          {creditsCoverage ? (
            <View style={{ marginBottom: 8 }}>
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
                      {matchingContributors
                        .slice(0, contributorLimit)
                        .map((c: any) => {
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
                    <Label muted>
                      No matching producer or writer credits found in scanned tracks so far.
                    </Label>
                  )}
                  {matchingContributors.length > 24 ? (
                    <View style={{ marginBottom: 6 }}>
                      <Label muted>
                        Showing {Math.min(contributorLimit, matchingContributors.length)} of {matchingContributors.length} matching contributors.
                      </Label>
                      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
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
                        {contributorLimit < matchingContributors.length ? (
                          <Button
                            title={`Show all ${matchingContributors.length} contributors`}
                            onPress={() => setContributorLimit(matchingContributors.length)}
                          />
                        ) : null}
                        {contributorLimit > 24 ? (
                          <Button
                            title="Show fewer contributors"
                            onPress={() => setContributorLimit(24)}
                          />
                        ) : null}
                      </View>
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
          ) : null}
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
            <Label>
              No genre labels were returned. Try your own Last.fm key or another
              collection.
            </Label>
          )}
          {counts.filter((g) =>
            g.name.includes(genreQuery.toLowerCase().trim()),
          ).length > genreLimit ? (
            <Button
              title="Show more genres"
              onPress={() => setGenreLimit(genreLimit + 80)}
            />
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
                Scores local history, likes, cached playlists, genres, recency and popularity deterministically. Each result explains why it was chosen.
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
          <Label>Rating & Forgotten filters</Label>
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
          <Button
            title="Restore playlist order"
            onPress={() => setShuffle(null)}
          />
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
          <Results tracks={tracks} resetKey={JSON.stringify([data.uri, discoveryView, radioSeed, radioArtistCap, discoveryTick, selected, match, minRating, forgotten, creditsRoleScope, selectedContributors, creditsQuery, Boolean(shuffle)])} currentPage={page} onPageChange={setPage} onRate={() => setRatingTick((n) => n + 1)} />
        </View>
      ) : null}
    </Page>
  );
}
register("Playlist Plus", App, ["playlist", "album"]);
