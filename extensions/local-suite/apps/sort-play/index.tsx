import { LIKED_URI } from "../../shared/liked-songs.mjs";
import React, { useMemo, useState } from "react";
import { View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { DataClient, formatLikedLoadTiming } from "../../shared/data.mjs";
import {
  filterTracks,
  findDuplicates,
  sortTracks,
  smartShuffle,
  trackMetric,
} from "../../shared/model.mjs";
import { RatingsStore, StatsBridge } from "../../shared/suite-store.mjs";
import {
  AudioFeaturesCache,
  RECCOBEATS_DISCLOSURE,
  audioFeatureValue,
  extractSpotifyTrackId,
  fetchAudioFeaturesBatch,
  formatAudioFeatureSummary,
  sortByAudioFeature,
} from "../../shared/audio-features.mjs";
import {
  Page,
  Label,
  Field,
  Button,
  Toggle,
  Choices,
  Results,
  Actions,
  useTask,
  Status,
  initialUri,
  currentContext,
  register,
  useLikedSource,
  LikedSongsSource,
} from "../../shared/ui";
const client = new DataClient(S);
const ratingsStore = new RatingsStore(S.Platform.Storage);
const statsBridge = new StatsBridge(S.Platform.Storage);
function App() {
  const liked = useLikedSource();
  const [uri, setUri] = useState(initialUri),
    [data, setData] = useState<any>(null),
    [query, setQuery] = useState(""),
    [metric, setMetric] = useState("title"),
    [desc, setDesc] = useState(false),
    [dedupe, setDedupe] = useState(""),
    [showDupes, setShowDupes] = useState(false),
    [one, setOne] = useState(false),
    [explicit, setExplicit] = useState(""),
    [minRating, setMinRating] = useState(""),
    [forgotten, setForgotten] = useState(false),
    [ratingTick, setRatingTick] = useState(0),
    [audioFeatureTick, setAudioFeatureTick] = useState(0),
    [audioStatus, setAudioStatus] = useState(""),
    [shuffled, setShuffled] = useState<any[] | null>(null),
    task = useTask(),
    audioTask = useTask();
  const isAudioMetric = ["tempo", "camelot", "energy", "valence", "danceability"].includes(metric);
  const hydratedTracks = useMemo(() => {
    if (!data) return [];
    const base = statsBridge.hydrateTracks(data.tracks, ratingsStore);
    const featureCache = new AudioFeaturesCache(S.Platform.Storage);
    return base.map((track: any) => {
      const id = extractSpotifyTrackId(track);
      const feat = id ? featureCache.get(id) : null;
      if (!feat) return track;
      const summary = formatAudioFeatureSummary(feat);
      return {
        ...track,
        audioFeatures: feat,
        collectionDetail: track.collectionDetail
          ? `${track.collectionDetail} · ${summary}`
          : summary,
      };
    });
  }, [data, ratingTick, audioFeatureTick]);
  const preview = useMemo(() => {
    if (!data) return [];
    const filtered = filterTracks(hydratedTracks, {
      query,
      dedupe,
      onePerArtist: one,
      explicit,
      minRating: minRating ? Number(minRating) : null,
      forgottenDays: forgotten ? 30 : null,
    });
    if (isAudioMetric) {
      return sortByAudioFeature(filtered, metric, desc ? "desc" : "asc");
    }
    return sortTracks(filtered, metric, desc);
  }, [data, hydratedTracks, query, dedupe, one, explicit, minRating, forgotten, metric, desc, isAudioMetric]);
  const dupes = useMemo(
    () => (showDupes && dedupe ? findDuplicates(hydratedTracks, dedupe) : []),
    [hydratedTracks, showDupes, dedupe],
  );
  const tracks = shuffled || preview;
  function change(fn: () => void) {
    setShuffled(null);
    fn();
  }

  function load(input = uri) {
    setData(null);
    setShuffled(null);
    task.run(
      (job, progress) =>
        client.collection(input, job, progress, {
          username: liked.savedUsername,
          onSnapshot: setData,
          onLoaded: setData,
        }),
      setData,
    );
  }
  return (
    <Page title="Sort Play · Android">
      <Label muted>
        Read a playlist or album, adjust its preview, then save a separate copy
        or append to the queue.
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
        label="Spotify playlist, album, or track link / URI"
        value={uri}
        onChange={setUri}
      />
      <Button
        title="Use current playing context"
        disabled={task.busy}
        onPress={() => setUri(currentContext())}
      />
      <Button
        title="Load collection"
        disabled={task.busy}
        onPress={() => load()}
      />
      <Status task={task} />
      {data?.loadTiming ? <Label muted>{formatLikedLoadTiming(data.loadTiming)}</Label> : null}
      {data ? (
        <View>
          <Label large>{data.name}</Label>
          {data.cacheSnapshot ? <Label muted>Showing a complete saved snapshot while Spotify refreshes Liked Songs. Copy and queue actions stay disabled until refresh succeeds.</Label> : null}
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
          <Label muted>
            {data.source}. {data.skipped} non-track or unavailable metadata rows
            omitted.
          </Label>
          <Field
            label="Search within preview"
            value={query}
            onChange={(v) => change(() => setQuery(v))}
          />
          <Label>Sort by</Label>
          <Choices
            value={metric}
            onChange={(v) => change(() => setMetric(v))}
            items={[
              ["title", "Title"],
              ["artist", "Artist"],
              ["album", "Album"],
              ["release", "Release date"],
              ["added", "Date added"],
              ["duration", "Duration"],
              ["popularity", "Popularity (if available)"],
              ["rating", "Rating (1–10★)"],
              ["playCount", "Local play count"],
              ["lastPlayed", "Last played date"],
              ["tempo", "BPM (ReccoBeats)"],
              ["camelot", "Camelot Key (ReccoBeats)"],
              ["energy", "Energy (ReccoBeats)"],
              ["valence", "Valence (ReccoBeats)"],
            ]}
          />
          <Button
            title="Load BPM / Key / Energy (ReccoBeats)"
            disabled={task.busy || audioTask.busy || !hydratedTracks.length}
            onPress={() => {
              setAudioStatus("");
              audioTask.run(
                (job, progress) =>
                  fetchAudioFeaturesBatch(hydratedTracks, {
                    request: client.request,
                    storage: S.Platform.Storage,
                    job,
                    progress,
                  }),
                (res) => {
                  setAudioFeatureTick((n) => n + 1);
                  if (res.cancelled) {
                    setAudioStatus(`Cancelled. Saved ${res.fetchedCount} newly fetched track(s).`);
                  } else if (res.rateLimited) {
                    const waitSec = Math.max(1, Math.ceil((res.retryAfterMs || 30000) / 1000));
                    setAudioStatus(`ReccoBeats rate limit reached (retry in ${waitSec}s). Fetched ${res.fetchedCount}, cached ${res.cachedCount}.`);
                  } else {
                    setAudioStatus(`ReccoBeats: ${res.fetchedCount} fetched, ${res.cachedCount} cached, ${res.missingCount + res.cachedMissCount} missing (${res.chunksRequested} request(s)).`);
                  }
                },
                { deliverCancelled: true },
              );
            }}
          />
          <Label muted>{RECCOBEATS_DISCLOSURE}</Label>
          <Status task={audioTask} />
          {audioStatus ? <Label muted>{audioStatus}</Label> : null}
          <Toggle
            label="Descending order"
            value={desc}
            onChange={(v) => change(() => setDesc(v))}
          />
          <Label muted>
            {
              hydratedTracks.filter((t: any) =>
                isAudioMetric ? audioFeatureValue(t, metric) == null : trackMetric(t, metric) == null,
              ).length
            }{" "}
            tracks have no value for this sort. Unknown values stay at the end.
          </Label>
          <Choices
            value={dedupe}
            onChange={(v) => change(() => setDedupe(v))}
            items={[
              ["", "Keep duplicates"],
              ["uri", "Unique track URIs"],
              ["recording", "Unique ISRC recordings"],
              ["title-artist", "Unique title + artist (remasters/deluxe)"],
            ]}
          />
          <Label muted>
            Recording uses ISRC when provided; Title + Artist catches remasters
            and deluxe re-releases.
          </Label>
          {dedupe ? (
            <Toggle
              label="Preview detected duplicates"
              value={showDupes}
              onChange={setShowDupes}
            />
          ) : null}
          {showDupes && dedupe ? (
            <View>
              <Label muted>
                {dupes.length
                  ? `${dupes.length} duplicate(s) removed by "${dedupe}" mode (showing up to 30):`
                  : "No duplicates detected for the selected mode."}
              </Label>
              {dupes.slice(0, 30).map((d: any, i: number) => (
                <Label key={`${d.duplicate.uri}:${i}`} muted>
                  • {d.duplicate.title} — {d.duplicate.artist} (matches{" "}
                  {d.kept.title})
                </Label>
              ))}
            </View>
          ) : null}
          <Toggle
            label="One track per primary artist"
            value={one}
            onChange={(v) => change(() => setOne(v))}
          />
          <Choices
            value={explicit}
            onChange={(v) => change(() => setExplicit(v))}
            items={[
              ["", "Any content rating"],
              ["clean", "Known clean only"],
              ["explicit", "Known explicit only"],
            ]}
          />
          <Label>Rating & Forgotten filters</Label>
          <Choices
            value={minRating}
            onChange={(v) => change(() => setMinRating(v))}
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
            onChange={(v) => change(() => setForgotten(v))}
          />
          <Button
            title="Shuffle preview, separating artists where possible"
            onPress={() => setShuffled(smartShuffle(preview))}
          />
          <Button
            title="Restore sorted preview"
            onPress={() => setShuffled(null)}
          />
          <Actions
            key={data.uri}
            client={client}
            tracks={tracks}
            name={data.name}
            blocked={task.busy || Boolean(data.cacheSnapshot)}
          />
          <Results tracks={tracks} resetKey={JSON.stringify([data.uri, query, metric, desc, dedupe, showDupes, one, explicit, minRating, forgotten, Boolean(shuffled)])} onRate={() => setRatingTick((n) => n + 1)} />
        </View>
      ) : null}
    </Page>
  );
}
register("Sort Play", App, ["playlist", "album", "track"]);
