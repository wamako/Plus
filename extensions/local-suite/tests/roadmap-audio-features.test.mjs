import assert from "node:assert/strict";
import test from "node:test";
import { hostAllowed, makeHttp, RequestError } from "../shared/net.mjs";
import {
  AUDIO_FEATURES_CACHE_KEY,
  AUDIO_FEATURES_CACHE_MAX,
  AUDIO_FEATURES_HIT_TTL_MS,
  AUDIO_FEATURES_MISS_TTL_MS,
  AudioFeaturesCache,
  RECCOBEATS_DISCLOSURE,
  RECCOBEATS_MAX_BATCH_SIZE,
  areCamelotCompatible,
  audioFeatureValue,
  bpmCompatibilityDetail,
  chainHarmonicTracks,
  countAudioFeatureCoverage,
  extractSpotifyTrackId,
  fetchAudioFeaturesBatch,
  formatAudioFeatureSummary,
  isBpmCompatible,
  matchHarmonicTracks,
  normalizeAudioFeatures,
  parseCamelotKey,
  sortByAudioFeature,
  toCamelotKey,
} from "../shared/audio-features.mjs";

function makeMemoryStorage(initial = {}) {
  const map = new Map(Object.entries(initial));
  const writes = [];
  return {
    map,
    writes,
    get(key) {
      return map.has(key) ? structuredClone(map.get(key)) : undefined;
    },
    set(key, value) {
      writes.push({ key, count: value && typeof value === "object" ? Object.keys(value).length : 0 });
      map.set(key, structuredClone(value));
    },
  };
}

function makeTrackId(index) {
  const suffix = String(index).padStart(6, "0");
  return `trackId000000000${suffix}`;
}

test("makeHttp allowlists api.reccobeats.com and keeps strict URL validation", async () => {
  const seenUrls = [];
  const http = makeHttp(async (url, init) => {
    seenUrls.push({ url, init });
    return {
      status: 200,
      headers: { get: () => null },
      json: async () => ({ content: [] }),
    };
  });

  const okUrl = `https://api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`;
  const res = await http(okUrl);
  assert.deepEqual(res, { content: [] });
  assert.equal(seenUrls.length, 1);
  assert.equal(seenUrls[0].init.redirect, "error");

  assert.throws(() => hostAllowed(`http://api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`, ["api.reccobeats.com"]));
  assert.throws(() => hostAllowed(`https://user:pass@api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`, ["api.reccobeats.com"]));
  assert.throws(() => hostAllowed(`https://evil-api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`, ["api.reccobeats.com"]));
  await assert.rejects(() => http(`http://api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`));
  await assert.rejects(() => http(`https://user:pass@api.reccobeats.com/v1/audio-features?ids=${makeTrackId(1)}`));
  await assert.rejects(() => http(`https://api.reccobeats.com.evil.example/v1/audio-features`));
});

test("disclosure names ReccoBeats and api.reccobeats.com", () => {
  assert.match(RECCOBEATS_DISCLOSURE, /ReccoBeats/);
  assert.match(RECCOBEATS_DISCLOSURE, /api\.reccobeats\.com/);
});

test("extractSpotifyTrackId handles URIs, URLs, objects, and rejects invalid IDs", () => {
  const id = makeTrackId(42);
  assert.equal(extractSpotifyTrackId(id), id);
  assert.equal(extractSpotifyTrackId(`spotify:track:${id}`), id);
  assert.equal(extractSpotifyTrackId(`https://open.spotify.com/track/${id}?si=abc`), id);
  assert.equal(extractSpotifyTrackId({ uri: `spotify:track:${id}` }), id);
  assert.equal(extractSpotifyTrackId({ id }), id);
  assert.equal(extractSpotifyTrackId({ canonicalUri: `spotify:track:${id}` }), id);
  assert.equal(extractSpotifyTrackId("spotify:local:foo:bar:baz:123"), null);
  assert.equal(extractSpotifyTrackId("spotify:episode:1234567890123456789012"), null);
  assert.equal(extractSpotifyTrackId("too-short"), null);
  assert.equal(extractSpotifyTrackId(null), null);
});

test("normalizeAudioFeatures validates finite numeric ranges and computes Camelot key", () => {
  const valid = normalizeAudioFeatures({
    tempo: 122.4,
    key: 9,
    mode: 0,
    energy: 0.74,
    valence: 0.61,
    danceability: 0.8,
    acousticness: 0.1,
    instrumentalness: 0.02,
    liveness: 0.15,
    loudness: -6.5,
    speechiness: 0.05,
  });
  assert.equal(valid.tempo, 122.4);
  assert.equal(valid.key, 9);
  assert.equal(valid.mode, 0);
  assert.equal(valid.camelot, "8A");
  assert.equal(valid.energy, 0.74);
  assert.equal(valid.loudness, -6.5);

  const partial = normalizeAudioFeatures({
    tempo: Number.NaN,
    key: -1,
    mode: 2,
    energy: 1.5,
    valence: 0.45,
    danceability: "bad",
    loudness: Number.POSITIVE_INFINITY,
  });
  assert.equal(partial.tempo, null);
  assert.equal(partial.key, null);
  assert.equal(partial.mode, null);
  assert.equal(partial.camelot, null);
  assert.equal(partial.energy, null);
  assert.equal(partial.valence, 0.45);
  assert.equal(partial.danceability, null);
  assert.equal(partial.loudness, null);

  assert.equal(normalizeAudioFeatures({ tempo: 0, key: -1, mode: 99, energy: -0.1 }), null);
  assert.equal(normalizeAudioFeatures(null), null);
});

test("Camelot wheel math handles all 24 keys, wrap-around 12<->1, relative A<->B, and invalid inputs", () => {
  // C minor -> 5A, C major -> 8B, A minor -> 8A, G# minor -> 1A, C# minor -> 12A
  assert.equal(toCamelotKey(0, 0), "5A");
  assert.equal(toCamelotKey(0, 1), "8B");
  assert.equal(toCamelotKey(9, 0), "8A");
  assert.equal(toCamelotKey(8, 0), "1A");
  assert.equal(toCamelotKey(1, 0), "12A");
  assert.equal(toCamelotKey(4, 1), "12B");
  assert.equal(toCamelotKey(11, 1), "1B");

  assert.equal(toCamelotKey(-1, 1), null);
  assert.equal(toCamelotKey(12, 0), null);
  assert.equal(toCamelotKey(1.5, 0), null);
  assert.equal(toCamelotKey(0, 2), null);
  assert.equal(toCamelotKey(null, 1), null);
  assert.equal(toCamelotKey(0, null), null);

  assert.deepEqual(parseCamelotKey("8a"), { num: 8, letter: "A", code: "8A" });
  assert.equal(parseCamelotKey("13A"), null);
  assert.equal(parseCamelotKey("0B"), null);

  // Same key
  assert.equal(areCamelotCompatible("8A", "8A"), true);
  // Relative major/minor
  assert.equal(areCamelotCompatible("8A", "8B"), true);
  assert.equal(areCamelotCompatible("8B", "8A"), true);
  // Adjacent ±1
  assert.equal(areCamelotCompatible("8A", "7A"), true);
  assert.equal(areCamelotCompatible("8A", "9A"), true);
  // Wrap-around 12 <-> 1
  assert.equal(areCamelotCompatible("12A", "1A"), true);
  assert.equal(areCamelotCompatible("1A", "12A"), true);
  assert.equal(areCamelotCompatible("12B", "1B"), true);
  assert.equal(areCamelotCompatible("1B", "12B"), true);
  // Incompatible
  assert.equal(areCamelotCompatible("12A", "1B"), false);
  assert.equal(areCamelotCompatible("8A", "9B"), false);
  assert.equal(areCamelotCompatible("8A", "6A"), false);
  assert.equal(areCamelotCompatible("8A", null), false);
});

test("isBpmCompatible checks ±4%, custom tolerance, 0.5x half-time, and 2x double-time", () => {
  assert.equal(isBpmCompatible(120, 120), true);
  assert.equal(isBpmCompatible(120, 124.8), true); // +4% exact
  assert.equal(isBpmCompatible(120, 115.2), true); // -4% exact
  assert.equal(isBpmCompatible(120, 125.5), false); // +4.58%
  assert.equal(isBpmCompatible(120, 125.5, 5), true);

  // Half-time & double-time
  assert.equal(isBpmCompatible(140, 70), true);
  assert.equal(isBpmCompatible(140, 72.5), true); // +3.57% of 70
  assert.equal(isBpmCompatible(140, 74), false);
  assert.equal(isBpmCompatible(70, 140), true);
  assert.equal(isBpmCompatible(70, 135), true); // -3.57% of 140
  assert.equal(isBpmCompatible(70, 148), false);

  const half = bpmCompatibilityDetail(140, 71.4, 4);
  assert.equal(half.compatible, true);
  assert.equal(half.ratio, 0.5);
  assert.equal(Math.round(half.signedPct * 10) / 10, 2);

  assert.equal(isBpmCompatible(0, 120), false);
  assert.equal(isBpmCompatible(120, -1), false);
  assert.equal(isBpmCompatible(NaN, 120), false);
});

test("fetchAudioFeaturesBatch chunks at <=40, dedupes IDs, parses href/array/single, caches hits/misses, and calls save()", async () => {
  const storage = makeMemoryStorage();
  let now = 1_700_000_000_000;
  const clock = () => now;
  const calls = [];

  const tracks = [];
  for (let i = 1; i <= 85; i += 1) {
    tracks.push({ uri: `spotify:track:${makeTrackId(i)}` });
  }
  // Duplicates & non-track URIs must be ignored.
  tracks.push({ uri: `spotify:track:${makeTrackId(1)}` });
  tracks.push({ uri: `https://open.spotify.com/track/${makeTrackId(2)}?si=xyz` });
  tracks.push({ uri: "spotify:local:artist:album:title:100" });
  tracks.push({ uri: "spotify:episode:1234567890123456789012" });

  const request = async (url) => {
    const parsed = new URL(url);
    assert.equal(parsed.origin, "https://api.reccobeats.com");
    assert.equal(parsed.pathname, "/v1/audio-features");
    const ids = parsed.searchParams.get("ids").split(",");
    assert.ok(ids.length <= RECCOBEATS_MAX_BATCH_SIZE);
    calls.push(ids);

    // Chunk 1: { content } with Spotify href
    if (calls.length === 1) {
      return {
        content: ids.slice(0, -1).map((id, idx) => ({
          id: `rb-internal-${idx}`,
          href: `https://open.spotify.com/track/${id}`,
          tempo: 120 + (idx % 10),
          key: 9,
          mode: 0,
          energy: 0.7,
          valence: 0.5,
          danceability: 0.6,
        })),
      };
    }
    // Chunk 2: bare array with direct id match
    if (calls.length === 2) {
      return ids.map((id) => ({
        id,
        tempo: 128,
        key: 0,
        mode: 1,
        energy: 0.85,
        valence: 0.6,
      }));
    }
    // Chunk 3: { audio_features } with spotifyId
    return {
      audio_features: ids.map((id) => ({
        spotifyId: id,
        tempo: 95,
        key: 8,
        mode: 0,
        energy: 0.4,
      })),
    };
  };

  const first = await fetchAudioFeaturesBatch(tracks, { request, storage, clock, concurrency: 1 });
  assert.deepEqual(calls.map((c) => c.length), [40, 40, 5]);
  assert.equal(first.chunksRequested, 3);
  assert.equal(first.fetchedCount, 84);
  assert.equal(first.missingCount, 1); // last ID of chunk 1 omitted
  assert.equal(first.cachedCount, 0);
  assert.equal(first.cancelled, false);
  assert.equal(first.rateLimited, false);
  assert.equal(first.features[makeTrackId(1)].camelot, "8A");
  assert.equal(first.features[makeTrackId(40)], undefined);
  assert.equal(first.features[makeTrackId(41)].camelot, "8B");
  assert.equal(first.features[makeTrackId(85)].camelot, "1A");
  assert.equal(storage.writes.length, 3); // Checkpointed after every completed wave
  assert.equal(storage.writes[2].key, AUDIO_FEATURES_CACHE_KEY);
  assert.equal(storage.writes[2].count, 85);

  // Re-querying immediately uses cache (hits + miss) with zero network requests.
  const second = await fetchAudioFeaturesBatch(tracks, { request, storage, clock });
  assert.equal(calls.length, 3);
  assert.equal(second.chunksRequested, 0);
  assert.equal(second.cachedCount, 84);
  assert.equal(second.cachedMissCount, 1);
  assert.equal(second.fetchedCount, 0);

  // Advance past 24h miss TTL: only the single missing ID is re-fetched; hits remain permanently saved.
  now += AUDIO_FEATURES_MISS_TTL_MS + 1000;
  let singleCallCount = 0;
  const third = await fetchAudioFeaturesBatch(tracks, {
    request: async (url) => {
      singleCallCount += 1;
      const ids = new URL(url).searchParams.get("ids").split(",");
      assert.deepEqual(ids, [makeTrackId(40)]);
      return { tempo: 118, key: 9, mode: 0, energy: 0.66 }; // single object response without id
    },
    storage,
    clock,
  });
  assert.equal(singleCallCount, 1);
  assert.equal(third.fetchedCount, 1);
  assert.equal(third.cachedCount, 84);
  assert.equal(third.features[makeTrackId(40)].tempo, 118);

  // Even 365 days later, confirmed hits remain permanently saved (AUDIO_FEATURES_HIT_TTL_MS === null).
  assert.equal(AUDIO_FEATURES_HIT_TTL_MS, null);
  now += 365 * 24 * 60 * 60 * 1000;
  const persistentCache = new AudioFeaturesCache(storage, { clock });
  assert.equal(persistentCache.get(makeTrackId(1)).camelot, "8A");
  assert.equal(persistentCache.get(makeTrackId(40)).tempo, 118);

  // Optional finite hitTtlMs override still expires when explicitly configured.
  const expiringStorage = makeMemoryStorage();
  let expNow = 1_700_000_000_000;
  const expCache = new AudioFeaturesCache(expiringStorage, { hitTtlMs: 1000, clock: () => expNow });
  expCache.setHit(makeTrackId(1), { tempo: 120, key: 9, mode: 0 });
  expNow += 2000;
  assert.equal(expCache.get(makeTrackId(1)), null);
});

test("AudioFeaturesCache defaults to 5000 cap and enforces LRU eviction order", () => {
  const storage = makeMemoryStorage();
  const clock = () => 1_700_000_000_000;
  const defaultCache = new AudioFeaturesCache(storage, { clock });
  assert.equal(AUDIO_FEATURES_CACHE_MAX, 5000);
  assert.equal(defaultCache.maxEntries, 5000);

  const cache = new AudioFeaturesCache(storage, { maxEntries: 500, clock });
  for (let i = 1; i <= 500; i += 1) {
    cache.setHit(makeTrackId(i), { tempo: 100 + (i % 40), key: 0, mode: 1 });
  }
  assert.equal(cache.size, 500);
  // Touch entry #1 so entry #2 becomes least recently used.
  assert.ok(cache.get(makeTrackId(1)));
  cache.setHit(makeTrackId(501), { tempo: 120, key: 9, mode: 0 });
  assert.equal(cache.size, 500);
  assert.ok(cache.get(makeTrackId(1)));
  assert.equal(cache.get(makeTrackId(2)), null);
  assert.ok(cache.get(makeTrackId(501)));
  cache.save();
  assert.equal(Object.keys(storage.get(AUDIO_FEATURES_CACHE_KEY)).length, 500);
});

test("fetchAudioFeaturesBatch supports parallel concurrency waves, maxUncached scoping, coverage & chaining", async () => {
  const storage = makeMemoryStorage();
  const tracks = Array.from({ length: 140 }, (_, i) => ({
    uri: `spotify:track:${makeTrackId(i + 1)}`,
    title: `Track ${i + 1}`,
  }));
  let inFlight = 0;
  let peakInFlight = 0;
  const reqParallel = async (url) => {
    inFlight += 1;
    if (inFlight > peakInFlight) peakInFlight = inFlight;
    await new Promise((r) => setTimeout(r, 10));
    const ids = new URL(url).searchParams.get("ids").split(",");
    inFlight -= 1;
    return {
      content: ids.map((id) => ({
        href: `https://open.spotify.com/track/${id}`,
        tempo: 120,
        key: 9,
        mode: 0,
      })),
    };
  };

  // Fetch scoped batch of maxUncached = 120 with concurrency = 3 (1 parallel wave of 3 x 40!)
  const batch1 = await fetchAudioFeaturesBatch(tracks, {
    request: reqParallel,
    storage,
    concurrency: 3,
    maxUncached: 120,
  });
  assert.equal(peakInFlight, 3);
  assert.equal(batch1.fetchedCount, 120);
  assert.equal(batch1.remainingUncached, 20);
  assert.equal(batch1.chunksRequested, 3);
  assert.deepEqual(countAudioFeatureCoverage(tracks, storage), {
    total: 140,
    cached: 120,
    missing: 0,
    uncached: 20,
  });

  // Second run fetches only the remaining 20 tracks.
  const batch2 = await fetchAudioFeaturesBatch(tracks, {
    request: reqParallel,
    storage,
    concurrency: 3,
  });
  assert.equal(batch2.fetchedCount, 20);
  assert.equal(batch2.cachedCount, 120);
  assert.equal(batch2.remainingUncached, 0);

  // Harmonic chain steps smoothly across Camelot keys (8A -> 9A -> 10A)
  const chain = chainHarmonicTracks(
    { uri: `spotify:track:${makeTrackId(1)}`, features: { tempo: 120, key: 9, mode: 0, camelot: "8A" } },
    [
      { track: { uri: `spotify:track:${makeTrackId(2)}`, title: "Step 9A" }, features: { tempo: 122, key: 4, mode: 0, camelot: "9A" } },
      { track: { uri: `spotify:track:${makeTrackId(3)}`, title: "Step 10A" }, features: { tempo: 124, key: 11, mode: 0, camelot: "10A" } },
    ],
    { bpmTolerancePct: 4, limit: 10 },
  );
  assert.deepEqual(chain.map((c) => c.track.title), ["Step 9A", "Step 10A"]);
});

test("fetchAudioFeaturesBatch honors HTTP 429 cooldown and cancellation while saving partial results", async () => {
  const storage = makeMemoryStorage();
  let now = 1_700_000_000_000;
  const clock = () => now;
  const cooldownState = { until: 0 };

  const tracks = Array.from({ length: 85 }, (_, i) => ({
    uri: `spotify:track:${makeTrackId(i + 1)}`,
  }));

  let calls = 0;
  const req429 = async (url) => {
    calls += 1;
    const ids = new URL(url).searchParams.get("ids").split(",");
    if (calls === 1) {
      return {
        content: ids.map((id) => ({
          href: `https://open.spotify.com/track/${id}`,
          tempo: 120,
          key: 9,
          mode: 0,
        })),
      };
    }
    throw new RequestError("Provider rate limit. Retry after 45 seconds.", 429);
  };

  const res429 = await fetchAudioFeaturesBatch(tracks, {
    request: req429,
    storage,
    clock,
    cooldownState,
    concurrency: 1,
  });
  assert.equal(res429.rateLimited, true);
  assert.equal(res429.retryAfterMs, 45000);
  assert.equal(res429.fetchedCount, 40);
  assert.equal(calls, 2);
  assert.equal(storage.writes.length, 1);

  // Immediate retry must be short-circuited by cooldown without calling request.
  const duringCooldown = await fetchAudioFeaturesBatch(tracks, {
    request: req429,
    storage,
    clock,
    cooldownState,
    concurrency: 1,
  });
  assert.equal(duringCooldown.rateLimited, true);
  assert.equal(calls, 2);
  assert.equal(duringCooldown.cachedCount, 40);

  // Cancellation stops before next chunk and persists prior chunk.
  now += 50_000;
  const cancelStorage = makeMemoryStorage();
  const job = { cancelled: false };
  let cancelCalls = 0;
  const resCancel = await fetchAudioFeaturesBatch(tracks, {
    request: async (url) => {
      cancelCalls += 1;
      const ids = new URL(url).searchParams.get("ids").split(",");
      job.cancelled = true;
      return {
        content: ids.map((id) => ({
          href: `https://open.spotify.com/track/${id}`,
          tempo: 125,
          key: 0,
          mode: 1,
        })),
      };
    },
    storage: cancelStorage,
    clock,
    job,
    concurrency: 1,
  });
  assert.equal(resCancel.cancelled, true);
  assert.equal(cancelCalls, 1);
  assert.equal(resCancel.fetchedCount, 40);
  assert.equal(cancelStorage.writes.length, 1);
});

test("matchHarmonicTracks ranks compatible tracks, skips seed, formats why reason, and respects limit", () => {
  const seed = {
    uri: `spotify:track:${makeTrackId(1)}`,
    features: { tempo: 120, key: 9, mode: 0, camelot: "8A", energy: 0.7, valence: 0.5 },
  };
  const candidates = [
    // Seed itself must be skipped.
    { track: { uri: `spotify:track:${makeTrackId(1)}`, title: "Seed" }, features: seed.features },
    // Same key, +1.6% BPM
    {
      track: { uri: `spotify:track:${makeTrackId(2)}`, title: "Exact Key +1.6%" },
      features: { tempo: 122, key: 9, mode: 0, energy: 0.72, valence: 0.52 },
    },
    // Relative major 8B, exact BPM
    {
      track: { uri: `spotify:track:${makeTrackId(3)}`, title: "Relative Major" },
      features: { tempo: 120, key: 0, mode: 1, energy: 0.7, valence: 0.5 },
    },
    // Adjacent 9A, exact BPM
    {
      track: { uri: `spotify:track:${makeTrackId(4)}`, title: "Adjacent 9A" },
      features: { tempo: 120, key: 4, mode: 0, energy: 0.7, valence: 0.5 },
    },
    // Half-time compatible 8A @ 60 BPM
    {
      track: { uri: `spotify:track:${makeTrackId(5)}`, title: "Half-time" },
      features: { tempo: 60, key: 9, mode: 0, energy: 0.65, valence: 0.5 },
    },
    // Incompatible key 5A
    {
      track: { uri: `spotify:track:${makeTrackId(6)}`, title: "Wrong Key" },
      features: { tempo: 120, key: 0, mode: 0, energy: 0.7, valence: 0.5 },
    },
    // Incompatible BPM 135 (+12.5%)
    {
      track: { uri: `spotify:track:${makeTrackId(7)}`, title: "Wrong BPM" },
      features: { tempo: 135, key: 9, mode: 0, energy: 0.7, valence: 0.5 },
    },
  ];

  const ranked = matchHarmonicTracks(seed, candidates, { bpmTolerancePct: 4, limit: 25 });
  assert.deepEqual(
    ranked.map((r) => r.track.title),
    ["Exact Key +1.6%", "Relative Major", "Adjacent 9A", "Half-time"],
  );
  assert.equal(ranked[0].why, "8A · 122 BPM (+1.7%)");
  assert.equal(ranked[1].why, "8B · 120 BPM (+0.0%)");
  assert.equal(ranked[3].why, "8A · 60 BPM (+0.0%) · ½x");

  // Exact +1.6% formatting check (121.92 BPM vs 120 BPM -> +1.6%)
  const exactPct = matchHarmonicTracks(
    seed,
    [
      {
        track: { uri: `spotify:track:${makeTrackId(99)}`, title: "Exact 1.6" },
        features: { tempo: 121.92, key: 9, mode: 0, energy: 0.7, valence: 0.5 },
      },
    ],
    { bpmTolerancePct: 4, limit: 1 },
  );
  assert.equal(exactPct[0].why, "8A · 122 BPM (+1.6%)");

  const limited = matchHarmonicTracks(seed, candidates, { bpmTolerancePct: 4, limit: 2 });
  assert.equal(limited.length, 2);
});

test("sortByAudioFeature sorts tempo, energy, valence, danceability, camelot with unknowns stably last", () => {
  const rows = [
    { id: "u1", title: "Unknown 1" },
    { id: "a", audioFeatures: { tempo: 130, energy: 0.9, valence: 0.2, danceability: 0.4, key: 4, mode: 1 } }, // 12B
    { id: "u2", title: "Unknown 2", audioFeatures: { tempo: null } },
    { id: "b", audioFeatures: { tempo: 100, energy: 0.3, valence: 0.8, danceability: 0.9, key: 8, mode: 0 } }, // 1A
    { id: "c", audioFeatures: { tempo: 120, energy: 0.6, valence: 0.5, danceability: 0.7, key: 9, mode: 0 } }, // 8A
  ];

  assert.deepEqual(sortByAudioFeature(rows, "tempo", "asc").map((r) => r.id), ["b", "c", "a", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "tempo", "desc").map((r) => r.id), ["a", "c", "b", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "energy", "desc").map((r) => r.id), ["a", "c", "b", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "valence", "asc").map((r) => r.id), ["a", "c", "b", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "danceability", "desc").map((r) => r.id), ["b", "c", "a", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "camelot", "asc").map((r) => r.id), ["b", "c", "a", "u1", "u2"]);
  assert.deepEqual(sortByAudioFeature(rows, "camelot", "desc").map((r) => r.id), ["a", "c", "b", "u1", "u2"]);

  assert.equal(audioFeatureValue(rows[0], "tempo"), null);
  assert.equal(
    formatAudioFeatureSummary(rows[4].audioFeatures),
    "8A · 120 BPM · Energy 60% · Valence 50%",
  );
  // Input array must not be mutated.
  assert.deepEqual(rows.map((r) => r.id), ["u1", "a", "u2", "b", "c"]);
});
