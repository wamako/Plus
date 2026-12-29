import { HOST } from "../../shared/build-info.mjs";
import React, { useEffect, useRef, useState } from "react";
import { View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient, formatLikedLoadTiming } from "../../shared/data.mjs";
import { ShuffleClient, shuffleTracks, playbackRange, SHUFFLE_LIMIT } from "../../shared/shuffle.mjs";
import { applyRecoveredMetadata, smartShuffle, weightedForgottenShuffle } from "../../shared/model.mjs";
import { RatingsStore, StatsBridge } from "../../shared/suite-store.mjs";
import { DiscoveryPrefsStore, projectDiscoveryView, subscribeDiscoveryPrefs } from "../../shared/local-discovery.mjs";
import {
  AudioFeaturesCache,
  RECCOBEATS_DISCLOSURE,
  chainHarmonicTracks,
  countAudioFeatureCoverage,
  extractSpotifyTrackId,
  fetchAudioFeaturesBatch,
  matchHarmonicTracks,
} from "../../shared/audio-features.mjs";
import { LIKED_URI } from "../../shared/liked-songs.mjs";
import { Page, Label, Field, Button, Choices, Results, useTask, Status, initialUri, currentContext, register, useLikedSource, LikedSongsSource } from "../../shared/ui";
const dataClient = new DataClient(S), shuffleClient = new ShuffleClient(S);
const ratingsStore = new RatingsStore(S.Platform.Storage), statsBridge = new StatsBridge(S.Platform.Storage);
const discoveryPrefsStore = new DiscoveryPrefsStore(S.Platform.Storage);
function orderHarmonicTracks(list: any[]) {
  const featureCache = new AudioFeaturesCache(S.Platform.Storage);
  const withFeatures = list.map((track) => {
    const id = extractSpotifyTrackId(track);
    const feat = id ? featureCache.get(id) : null;
    return feat ? { ...track, audioFeatures: feat } : track;
  });
  let currentUri = "";
  try {
    currentUri = S.Player.getState()?.trackUri || "";
  } catch {
    currentUri = "";
  }
  const currentId = extractSpotifyTrackId(currentUri);
  let seedTrack = currentUri
    ? withFeatures.find((t) => t.uri === currentUri && t.audioFeatures)
    : null;
  let seedFeatures = seedTrack?.audioFeatures || (currentId ? featureCache.get(currentId) : null);
  if (!seedFeatures) {
    seedTrack = withFeatures.find((t) => t.audioFeatures) || null;
    seedFeatures = seedTrack?.audioFeatures || null;
  }
  if (!seedFeatures) {
    return list.slice();
  }
  const seedUri = seedTrack?.uri || currentUri || "";
  const seedId = extractSpotifyTrackId(seedTrack || currentUri) || "";
  const chained = chainHarmonicTracks(
    { uri: seedUri, id: seedId, features: seedFeatures },
    withFeatures,
    { bpmTolerancePct: 4, limit: Math.max(1, withFeatures.length) },
  );
  const direct = matchHarmonicTracks(
    { uri: seedUri, id: seedId, features: seedFeatures },
    withFeatures,
    { bpmTolerancePct: 4, limit: Math.max(1, withFeatures.length) },
  );
  const matches = chained.length >= direct.length ? chained : direct;
  const ordered: any[] = [];
  const usedUris = new Set<string>();
  if (seedTrack) {
    const seedLabel = [seedFeatures.camelot, seedFeatures.tempo != null ? `${Math.round(seedFeatures.tempo)} BPM` : ""]
      .filter(Boolean)
      .join(" · ");
    ordered.push({
      ...seedTrack,
      discoveryWhy: seedLabel ? `Harmonic seed · ${seedLabel}` : "Harmonic seed",
    });
    if (seedTrack.uri) usedUris.add(seedTrack.uri);
  }
  for (const m of matches) {
    if (m.uri && usedUris.has(m.uri)) continue;
    ordered.push({ ...m.track, discoveryWhy: m.why });
    if (m.uri) usedUris.add(m.uri);
  }
  for (const track of withFeatures) {
    if (track.uri && usedUris.has(track.uri)) continue;
    ordered.push(track);
    if (track.uri) usedUris.add(track.uri);
  }
  return ordered;
}
function orderTracks(list: any[], mode: string, radioSeed = "shuffle-radio-1", artistCap = discoveryPrefsStore.readState().maxPerArtist) {
  if (mode === "artist") return smartShuffle(list);
  if (mode === "forgotten") return weightedForgottenShuffle(statsBridge.hydrateTracks(list, ratingsStore));
  if (mode === "radio") {
    return projectDiscoveryView(S.Platform.Storage, list, {
      view: "radio",
      seed: radioSeed,
      maxPerArtist: artistCap,
      limit: Math.max(1, list.length),
    }).tracks;
  }
  if (mode === "harmonic") return orderHarmonicTracks(list);
  return shuffleTracks(list);
}
function App() {
  const [uri, setUri] = useState(initialUri), input = useRef(uri),
    [data, setData] = useState<any>(null), [tracks, setTracks] = useState<any[]>([]),
    [shuffleMode, setShuffleMode] = useState("fisher"),
    [radioSeed, setRadioSeed] = useState("radio-1"),
    [artistCap, setArtistCap] = useState(() => String(discoveryPrefsStore.readState().maxPerArtist)),
    [orderReadback, setOrderReadback] = useState<any>(null),
    [part, setPart] = useState(0), [rangeSize, setRangeSize] = useState(SHUFFLE_LIMIT), [plan, setPlan] = useState<any>(null),
    [confirmation, setConfirmation] = useState<string | null>(null),
    [reviewed, setReviewed] = useState(0), [outcome, setOutcome] = useState(""), [runtime, setRuntime] = useState(""),
    [metadataBatchSize, setMetadataBatchSize] = useState("50"), batchRef = useRef("50"), [metadataRecovery, setMetadataRecovery] = useState<any>(null),
    [harmonicStatus, setHarmonicStatus] = useState(""),
    [audioFeatureTick, setAudioFeatureTick] = useState(0),
    task = useTask(), audioTask = useTask(), liked = useLikedSource();
  const [previewVersion, setPreviewVersion] = useState(0);
  const artistCapRef = useRef(artistCap);
  artistCapRef.current = artistCap;
  const shuffleModeRef = useRef(shuffleMode);
  shuffleModeRef.current = shuffleMode;
  const radioSeedRef = useRef(radioSeed);
  radioSeedRef.current = radioSeed;
  const dataRef = useRef(data);
  dataRef.current = data;
  useEffect(
    () =>
      subscribeDiscoveryPrefs(S.Platform.Storage, (nextPrefs) => {
        const nextCap = String(nextPrefs.maxPerArtist);
        artistCapRef.current = nextCap;
        setArtistCap(nextCap);
        const curData = dataRef.current;
        if (curData?.mode === "collection" && curData.tracks?.length && shuffleModeRef.current === "radio") {
          setPlan(null);
          setConfirmation(null);
          setOutcome("");
          setTracks(orderTracks(curData.tracks, "radio", radioSeedRef.current, nextPrefs.maxPerArtist));
          setPart(0);
        }
      }),
    [],
  );
  const range = playbackRange(tracks.length, rangeSize, part),
    selected = data?.mode === "queue" ? tracks : tracks.slice(range.from, range.to),
    needsReview = shuffleClient.needsReview(),
    lastHistory = shuffleClient.lastOrderRecord(),
    canUndoQueue = Boolean(lastHistory?.mode === "queue" && !lastHistory?.undone && !needsReview),
    collectionReady = plan?.mode === "collection" && confirmation;
  const missingCount = React.useMemo(() => data?.tracks?.filter((t: any) => t.metadataUnavailable || !(Number.isSafeInteger(t.durationMs) && t.durationMs > 0)).length || 0, [data]);
  const harmonicCoverage = React.useMemo(
    () => (shuffleMode === "harmonic" && data?.tracks?.length ? countAudioFeatureCoverage(data.tracks, S.Platform.Storage) : null),
    [shuffleMode, data, audioFeatureTick],
  );
  const recoverDisabled = task.busy || Boolean(data?.cacheSnapshot) || !missingCount;
  function enrichAudio(targetTracks: any[], maxUncached: number) {
    setHarmonicStatus("");
    audioTask.run(
      (job, progress) =>
        fetchAudioFeaturesBatch(targetTracks, {
          request: dataClient.request,
          storage: S.Platform.Storage,
          job,
          progress,
          maxUncached,
        }),
      (res) => {
        setAudioFeatureTick((n) => n + 1);
        const remNote = res.remainingUncached > 0 ? ` · ${res.remainingUncached} uncached remaining` : "";
        if (res.cancelled) {
          setHarmonicStatus(`Cancelled. Saved ${res.fetchedCount} newly fetched track(s) permanently${remNote}.`);
        } else if (res.rateLimited) {
          const waitSec = Math.max(1, Math.ceil((res.retryAfterMs || 30000) / 1000));
          setHarmonicStatus(`ReccoBeats rate limit reached (retry in ${waitSec}s). Saved ${res.fetchedCount} new, ${res.cachedCount} already saved${remNote}.`);
        } else {
          setHarmonicStatus(`ReccoBeats saved: ${res.fetchedCount} new, ${res.cachedCount} already cached, ${res.missingCount + res.cachedMissCount} unavailable (${res.chunksRequested} batch request(s))${remNote}.`);
        }
        if (data?.mode === "collection" && data.tracks?.length) {
          clear();
          setTracks(orderTracks(data.tracks, "harmonic", radioSeedRef.current, Number(artistCapRef.current)));
          setPart(0);
        }
      },
      { deliverCancelled: true },
    );
  }
  function recover(maxTracks: number, scope?: any[]) {
    setMetadataRecovery(null);
    clear();
    task.run((job, progress) => dataClient.enrichMissingMetadata(data.tracks, {
      accountKey: data.uri === LIKED_URI ? (data.metadataAccountKey || "") : "",
      maxTracks, batchSize: Number(batchRef.current), paceMs: 100, job, progress,
      scopeUris: scope && new Set(scope.map(track => track.uri)),
      onUpdate: (updated: any[]) => {
        setData((current: any) => current?.tracks && current.uri === data.uri ? { ...current, tracks: updated } : current);
        const patches = new Map(updated.filter((track, i) => track !== data.tracks[i]).map(track => [track.uri, track]));
        setTracks(current => current?.map(track => applyRecoveredMetadata(track, patches.get(track.uri))));
      },
    }), setMetadataRecovery, { deliverCancelled: true });
  }
  function clear() { setPlan(null); setConfirmation(null); setOutcome(""); }
  function change(value: string) { input.current = value; setUri(value); clear(); setData(null); setTracks([]); setPart(0); }
  function load(value = input.current, mode = shuffleModeRef.current) {
    clear(); setData(null); setTracks([]); setPart(0);
    task.run(async (job, progress) => {
      await shuffleClient.capabilities(job);
      let published = false;
      const publishCollection = (loaded: any) => {
        const snapshot = { ...loaded, mode: "collection" };
        setData(snapshot);
        setTracks(orderTracks(snapshot.tracks, mode, radioSeedRef.current, Number(artistCapRef.current)));
      };
      const source = await dataClient.collection(value, job, progress, {
        username: liked.savedUsername,
        onSnapshot: publishCollection,
        onLoaded: (loaded: any) => { publishCollection(loaded); published = true; },
      });
      if (!published && !job.cancelled) publishCollection(source);
    });
  }
  function prepare() {
    clear();
    task.run((job, progress) => {
      progress("Preparing shuffled playback…");
      return shuffleClient.collection(selected, data.uri, job);
    }, value => {
      setPlan(value); setConfirmation(`${Date.now()}:${Math.random()}`);
    });
  }
  function apply() {
    if (!plan || !confirmation) return;
    const selectedPlan = plan, token = confirmation;
    clear();
    setOrderReadback(null);
    task.run((job, progress) => { progress("Applying through Spotify’s native player and checking the queue…"); return shuffleClient.apply(selectedPlan, token, token, job); }, value => {
      setOutcome(selectedPlan.isUndo
        ? `Restored the previous order for ${value.applied} upcoming songs. The playing song and history were kept.`
        : selectedPlan.mode === "queue"
          ? `Verified: ${value.applied} upcoming songs reordered. The playing song and history were kept.`
          : `Started the ${value.applied}-song selection. Its current song and visible selected songs match the preview.${value.autoplayTailCount ? ` ${value.autoplayTailCount} Spotify Autoplay recommendations follow the complete selection.` : ""}`);
    });
  }
  return <Page title="Shuffle+">
    <Label muted>Random song order without taste or artist weighting. Previewing never changes playback. Requires Spotify Plus R{HOST}.</Label>
    <Button title="Check active playback adapter" disabled={task.busy} onPress={() => task.run(job => shuffleClient.capabilities(job), info => setRuntime(`Active module R${info.host} · native Play + explicit queue · binding ${info.binding || "unknown"} · ${info.playerReady ? "player captured" : "start playback in Spotify first"}`))} />
    {runtime ? <Label>{runtime}</Label> : null}
    <Button title="Copy last shuffle diagnostics" disabled={task.busy} onPress={() => task.run(job => shuffleClient.copyDiagnostics(job), () => setRuntime("Shuffle diagnostics copied. They contain counts/status only; no song IDs, account names or tokens."))} />
    {shuffleClient.previous()?.diagnostics ? <Label muted>{JSON.stringify(shuffleClient.previous().diagnostics)}</Label> : null}
    {lastHistory ? <Button title="Inspect observed playback order" disabled={task.busy} onPress={() => task.run(job => shuffleClient.readbackOrder(job), report => setOrderReadback(report))} /> : null}
    {orderReadback ? <View>
      <Label muted>{`Readback (${orderReadback.mode}): ${orderReadback.status} (${orderReadback.verificationBasis === "occurrence" ? "occurrence order" : "URI order only"}) · planned ${orderReadback.plannedCount} · matched prefix ${orderReadback.matchingPrefixCount}/${orderReadback.observedWindowCount} · skipped ${orderReadback.skipped.length} · unexpected ${orderReadback.unexpected.length}${orderReadback.autoplayTailCount ? ` · Autoplay tail ${orderReadback.autoplayTailCount}` : ""}`}</Label>
      {orderReadback.reasons?.length ? <Label muted>{orderReadback.reasons.join(" ")}</Label> : null}
      {orderReadback.skipped?.length ? <Label muted>{`Skipped planned positions: ${orderReadback.skipped.slice(0, 6).map((row: any) => `#${row.position} ${row.title}`).join(", ")}${orderReadback.skipped.length > 6 ? "…" : ""}`}</Label> : null}
      {orderReadback.observed?.length ? <Label muted>{`Observed window preview: ${orderReadback.observed.slice(0, 5).map((row: any) => `${row.position}. ${row.title}`).join(" · ")}${orderReadback.observed.length > 5 ? "…" : ""}`}</Label> : null}
    </View> : null}
    {canUndoQueue ? <Button title="Preview undo last queue shuffle" disabled={task.busy} onPress={() => {
      clear(); setOrderReadback(null); setData(null); setTracks([]); setPart(0);
      task.run(job => shuffleClient.previewUndo(job), value => {
        setData({ mode: "queue" }); setTracks(value.tracks); setPlan(value); setConfirmation(`${Date.now()}:${Math.random()}`);
      });
    }} /> : null}
    <Button title="Preview shuffled upcoming queue" disabled={task.busy} onPress={() => {
      clear(); setOrderReadback(null); setData(null); setTracks([]); setPart(0);
      task.run(job => shuffleClient.queue(job), value => {
        setData({ mode: "queue" }); setTracks(value.tracks); setPlan(value); setConfirmation(`${Date.now()}:${Math.random()}`);
      });
    }} />
    <Label muted>Queue reshuffling keeps the playing song and previous songs. Turn Spotify's own shuffle off first.</Label>
    <LikedSongsSource settings={liked} busy={task.busy} onLoad={() => { change(LIKED_URI); load(LIKED_URI); }} />
    <Field label="Playlist or album link / URI" value={uri} onChange={change} />
    <Button title="Use current playing context" disabled={task.busy} onPress={() => change(currentContext())} />
    <Choices value={shuffleMode} onChange={(mode) => { shuffleModeRef.current = mode; setShuffleMode(mode); if (data?.mode === "collection" && (data.tracks?.length || tracks.length)) { clear(); setTracks(orderTracks(data.tracks?.length ? data.tracks : tracks, mode, radioSeedRef.current, Number(artistCapRef.current))); setPart(0); } }} items={[["fisher", "Pure Fisher-Yates (Default)"], ["artist", "Artist-Separated"], ["forgotten", "Forgotten Favorites Weighted"], ["radio", "Local Taste Radio"], ["harmonic", "Harmonic Mix (Camelot/BPM)"]]} />
    {shuffleMode === "harmonic" ? <View>
      <Label muted>{RECCOBEATS_DISCLOSURE}</Label>
      {harmonicCoverage ? (
        <Label muted>
          Saved audio features: {harmonicCoverage.cached}/{harmonicCoverage.total} tracks
          {harmonicCoverage.uncached > 0 ? ` · ${harmonicCoverage.uncached} uncached` : " · All checked"}
        </Label>
      ) : null}
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 4 }}>
        <Button
          title={`Enrich Selected Range (${selected.length})`}
          disabled={task.busy || audioTask.busy || !selected.length}
          onPress={() => enrichAudio(selected, Infinity)}
        />
        <Button
          title="Enrich Next 400 Uncached"
          disabled={task.busy || audioTask.busy || !data?.tracks?.length || harmonicCoverage?.uncached === 0}
          onPress={() => enrichAudio(data.tracks, 400)}
        />
        <Button
          title="Enrich All Missing"
          disabled={task.busy || audioTask.busy || !data?.tracks?.length || harmonicCoverage?.uncached === 0}
          onPress={() => enrichAudio(data.tracks, Infinity)}
        />
      </View>
      <Status task={audioTask} />
      {harmonicStatus ? <Label muted>{harmonicStatus}</Label> : null}
    </View> : null}
    {shuffleMode === "radio" ? <View>
      <Field label="Deterministic radio seed" value={radioSeed} onChange={(next) => { setRadioSeed(next); if (data?.mode === "collection" && data.tracks?.length) { clear(); setTracks(orderTracks(data.tracks, "radio", next, Number(artistCap))); setPart(0); } }} />
      <Choices
        value={artistCap}
        onChange={(cap) => {
          artistCapRef.current = cap;
          setArtistCap(cap);
          discoveryPrefsStore.setMaxPerArtist(Number(cap));
          if (data?.mode === "collection" && data.tracks?.length) {
            clear();
            setTracks(orderTracks(data.tracks, "radio", radioSeed, Number(cap)));
            setPart(0);
          }
        }}
        items={
          ["1", "2", "3", "5"].includes(artistCap)
            ? [["1", "Cap: 1 per artist"], ["2", "Cap: 2 per artist"], ["3", "Cap: 3 per artist"], ["5", "Cap: 5 per artist"]]
            : [[artistCap, `Cap: ${artistCap} per artist`], ["1", "Cap: 1 per artist"], ["2", "Cap: 2 per artist"], ["3", "Cap: 3 per artist"], ["5", "Cap: 5 per artist"]]
        }
      />
      <Label muted>Deterministic local radio scores history, likes, playlists, genres, recency and popularity locally with no social endpoint. Shared excluded artists and opt-in filters are respected.</Label>
    </View> : null}
    <Button title="Load and shuffle collection" disabled={task.busy} onPress={() => load()} />
    {data?.tracks?.length && !tracks.length ? (
      <Label muted>All {data.tracks.length} loaded songs were excluded by your active Local Discovery filters or artist exclusions.</Label>
    ) : null}
    {tracks.length ? <View>
        <Label>{tracks.length} songs loaded. {shuffleMode === "radio" ? "Recording variants are deduplicated and your artist cap is enforced." : "Duplicate occurrences are preserved."}</Label>
        {data?.cacheSnapshot ? <Label muted>Showing a complete saved snapshot while Spotify refreshes Liked Songs. Playback changes stay disabled until refresh succeeds.</Label> : null}
      {data?.loadTiming ? <Label muted>{formatLikedLoadTiming(data.loadTiming)}</Label> : null}
      {data?.mode === "collection" ? <View>
        <Button title="Reshuffle preview" disabled={task.busy} onPress={() => {
          clear();
          const nextSeed = shuffleMode === "radio" ? `${radioSeed}#${previewVersion + 1}` : radioSeed;
          if (shuffleMode === "radio") setRadioSeed(nextSeed);
          setTracks(orderTracks(data.tracks?.length ? data.tracks : tracks, shuffleMode, nextSeed, Number(artistCap)));
          setPart(0);
          setPreviewVersion(n => n + 1);
        }} />
        <Label muted>Metadata batch size for explicit recovery</Label>
        <Choices value={metadataBatchSize} disabled={task.busy} onChange={value => { batchRef.current = value; setMetadataBatchSize(value); }} items={[["3", "3 per request"], ["5", "5 per request"], ["10", "10 per request"], ["25", "25 per request"], ["50", "50 per request"]]} />
        <Button title="Fetch selected range" disabled={recoverDisabled} onPress={() => recover(selected.length, selected)} />
        <Button title="Fetch next 500 missing" disabled={recoverDisabled} onPress={() => recover(500)} />
        {metadataRecovery ? <Label muted>Metadata recovery: {metadataRecovery.updated} updated, {metadataRecovery.checked} checked, {metadataRecovery.unavailable} unavailable, {metadataRecovery.remaining} remaining{metadataRecovery.cancelled ? "; stopped" : ""}{metadataRecovery.stopReason ? `; ${metadataRecovery.stopReason}` : ""}. Snapshot: {metadataRecovery.snapshotStatus}.</Label> : null}
        <Label muted>{`Selected playback range ${range.from + 1}–${range.to} of ${tracks.length}. Only these ${selected.length} previewed songs will be requested.`}</Label>
        <Button title="Use 20-song test ranges" active={rangeSize === 20} disabled={task.busy} onPress={() => { setRangeSize(20); setPart(0); clear(); }} />
        <Button title="Use up to 10,000-song ranges" active={rangeSize === SHUFFLE_LIMIT} disabled={task.busy} onPress={() => { setRangeSize(SHUFFLE_LIMIT); setPart(0); clear(); }} />
        {range.count > 1 ? <View>
          <Button title="Previous playback range" disabled={task.busy || range.part === 0} onPress={() => { setPart(range.part - 1); clear(); }} />
          <Button title="Next playback range" disabled={task.busy || range.part + 1 >= range.count} onPress={() => { setPart(range.part + 1); clear(); }} />
        </View> : null}
        {selected.some(t => t.metadataUnavailable) ? <Label muted>{selected.filter(t => t.metadataUnavailable).length} selected songs have missing metadata. Their saved URIs are retained; missing metadata does not prove that a song is unplayable. Metadata network failures and queue-order confirmation are separate checks.</Label> : null}
        <Button title={collectionReady ? "Start shuffled playback" : "Prepare shuffled playback"} disabled={task.busy || needsReview || Boolean(data.cacheSnapshot)} onPress={collectionReady ? apply : prepare} />
        {collectionReady ? <View>
          <Label>Ready to start the first song, then explicitly queue the remaining {plan.count - 1} songs. Spotify shuffle and repeat will be off for this playback. This confirmation expires after two minutes.</Label>
          <Button title="Cancel shuffle confirmation" disabled={task.busy} onPress={clear} />
        </View> : null}
        <Label muted>Prepare first, then tap Start shuffled playback in the same place. Starting plays the first previewed song, then installs the remaining preview as queued songs. If the second step fails, the first song may still be playing; inspect the queue before another attempt. Manually queued songs must be cleared first. Spotify may append Autoplay recommendations after the selection, following your Spotify preference. Your source collection is not edited.</Label>
      </View> : null}
    </View> : null}
    {plan?.mode === "queue" && confirmation ? <View>
      <Label>{plan.isUndo ? `Restore the previous order for ${plan.count} upcoming songs? External changes were verified absent. This confirmation expires after two minutes.` : `Reshuffle ${plan.count} upcoming songs while keeping the playing song and history? This confirmation expires after two minutes.`}</Label>
      <Button title={plan.isUndo ? "Confirm undo queue shuffle" : "Confirm upcoming shuffle"} disabled={task.busy || needsReview} onPress={apply} />
      <Button title="Cancel shuffle confirmation" disabled={task.busy} onPress={clear} />
    </View> : null}
    {needsReview ? <View>
      <Label muted>The previous shuffle has an unconfirmed outcome. Check Spotify's player and queue before starting another.</Label>
      <Button title="I checked playback; allow another shuffle" disabled={task.busy} onPress={() => task.run(async () => { shuffleClient.acknowledge(); }, () => { clear(); setReviewed(reviewed + 1); })} />
    </View> : null}
    <Status task={task} />
    {outcome ? <Label>{outcome}</Label> : null}
    {tracks.length ? <Results tracks={selected} resetKey={JSON.stringify([data?.uri, data?.mode, shuffleMode, range.from, range.to, previewVersion])} /> : null}
  </Page>;
}
register("Shuffle+", App, ["playlist", "album"]);
