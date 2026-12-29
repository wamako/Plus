export const AUDIO_FEATURES_CACHE_KEY = "@suite/audio-features-v1";
export const AUDIO_FEATURES_CACHE_MAX = 5000;
export const AUDIO_FEATURES_HIT_TTL_MS = null;
export const AUDIO_FEATURES_MISS_TTL_MS = 24 * 60 * 60 * 1000;
export const RECCOBEATS_MAX_BATCH_SIZE = 40;
export const RECCOBEATS_DEFAULT_CONCURRENCY = 3;
export const RECCOBEATS_DISCLOSURE =
  "Opt-in: Sends Spotify track IDs to ReccoBeats (api.reccobeats.com) in batches of 40 only when you press Enrich / Load. Confirmed results are saved locally so you don't need to re-fetch them.";

const SPOTIFY_TRACK_ID_RE = /^[A-Za-z0-9]{22}$/;
const SPOTIFY_TRACK_URI_RE = /^spotify:track:([A-Za-z0-9]{22})$/;
const SPOTIFY_TRACK_URL_RE = /\/track\/([A-Za-z0-9]{22})(?:[/?#]|$)/;
const CAMELOT_KEY_RE = /^([1-9]|1[0-2])([AB])$/i;

const CAMELOT_MINOR = [
  "5A",
  "12A",
  "7A",
  "2A",
  "9A",
  "4A",
  "11A",
  "6A",
  "1A",
  "8A",
  "3A",
  "10A",
];
const CAMELOT_MAJOR = [
  "8B",
  "3B",
  "10B",
  "5B",
  "12B",
  "7B",
  "2B",
  "9B",
  "4B",
  "11B",
  "6B",
  "1B",
];

const UNIT_INTERVAL_FIELDS = [
  "energy",
  "valence",
  "danceability",
  "acousticness",
  "instrumentalness",
  "liveness",
  "speechiness",
];

const requestCooldowns = new WeakMap();

function finiteInRange(value, min, max, { strictMin = false } = {}) {
  if (value === null || value === undefined || value === "" || typeof value === "boolean") {
    return null;
  }
  const n = Number(value);
  if (!Number.isFinite(n)) return null;
  if (strictMin ? n <= min : n < min) return null;
  if (n > max) return null;
  return n;
}

function normalizeTrackIdCandidate(value) {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (!trimmed) return null;
  if (SPOTIFY_TRACK_ID_RE.test(trimmed)) return trimmed;
  const uriMatch = SPOTIFY_TRACK_URI_RE.exec(trimmed);
  if (uriMatch) return uriMatch[1];
  const urlMatch = SPOTIFY_TRACK_URL_RE.exec(trimmed);
  if (urlMatch) return urlMatch[1];
  return null;
}

export function extractSpotifyTrackId(input) {
  if (!input) return null;
  if (typeof input === "string") return normalizeTrackIdCandidate(input);
  if (typeof input !== "object") return null;
  return (
    normalizeTrackIdCandidate(input.uri) ||
    normalizeTrackIdCandidate(input.id) ||
    normalizeTrackIdCandidate(input.canonicalUri) ||
    null
  );
}

export function toCamelotKey(key, mode) {
  if (
    key === null ||
    key === undefined ||
    key === "" ||
    typeof key === "boolean" ||
    mode === null ||
    mode === undefined ||
    mode === "" ||
    typeof mode === "boolean"
  ) {
    return null;
  }
  const k = Number(key);
  const m = Number(mode);
  if (!Number.isInteger(k) || k < 0 || k > 11) return null;
  if (m === 0) return CAMELOT_MINOR[k] || null;
  if (m === 1) return CAMELOT_MAJOR[k] || null;
  return null;
}

export function parseCamelotKey(code) {
  if (typeof code !== "string") return null;
  const match = CAMELOT_KEY_RE.exec(code.trim());
  if (!match) return null;
  const num = Number(match[1]);
  const letter = match[2].toUpperCase();
  return { num, letter, code: `${num}${letter}` };
}

export function areCamelotCompatible(a, b) {
  const pa = parseCamelotKey(a);
  const pb = parseCamelotKey(b);
  if (!pa || !pb) return false;
  if (pa.num === pb.num) return true; // Same key or relative A<->B
  if (pa.letter !== pb.letter) return false;
  const diff = Math.abs(pa.num - pb.num);
  return diff === 1 || diff === 11; // ±1 wrapping 12<->1
}

function camelotRelation(a, b) {
  const pa = parseCamelotKey(a);
  const pb = parseCamelotKey(b);
  if (!pa || !pb) return null;
  if (pa.num === pb.num && pa.letter === pb.letter) return "same";
  if (pa.num === pb.num && pa.letter !== pb.letter) return "relative";
  if (pa.letter === pb.letter) {
    const diff = Math.abs(pa.num - pb.num);
    if (diff === 1 || diff === 11) return "adjacent";
  }
  return null;
}

export function bpmCompatibilityDetail(seedBpm, candBpm, tolerancePct = 4) {
  const seed = finiteInRange(seedBpm, 0, 400, { strictMin: true });
  const cand = finiteInRange(candBpm, 0, 400, { strictMin: true });
  const tol = finiteInRange(tolerancePct, 0, 100);
  if (seed == null || cand == null || tol == null) {
    return { compatible: false, ratio: null, signedPct: null, absPct: null };
  }
  const ratios = [1, 0.5, 2];
  let best = null;
  for (const ratio of ratios) {
    const target = seed * ratio;
    const signedPct = ((cand - target) / target) * 100;
    const absPct = Math.abs(signedPct);
    const compatible = absPct <= tol + 1e-9;
    if (ratio === 1 && compatible) {
      return { compatible: true, ratio: 1, signedPct, absPct };
    }
    if (!best || absPct < best.absPct) {
      best = { compatible, ratio, signedPct, absPct };
    }
  }
  return best || { compatible: false, ratio: null, signedPct: null, absPct: null };
}

export function isBpmCompatible(seedBpm, candBpm, tolerancePct = 4) {
  return bpmCompatibilityDetail(seedBpm, candBpm, tolerancePct).compatible;
}

export function normalizeAudioFeatures(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const tempo = finiteInRange(raw.tempo, 0, 400, { strictMin: true });
  const rawKey = finiteInRange(raw.key, 0, 11);
  const key = rawKey != null && Number.isInteger(rawKey) ? rawKey : null;
  const rawMode = finiteInRange(raw.mode, 0, 1);
  const mode = rawMode != null && (rawMode === 0 || rawMode === 1) ? rawMode : null;
  const loudness = finiteInRange(raw.loudness, -100, 20);
  const normalized = {
    tempo,
    key,
    mode,
    loudness,
    camelot: toCamelotKey(key, mode),
  };
  let hasAny = tempo != null || key != null || mode != null || loudness != null;
  for (const field of UNIT_INTERVAL_FIELDS) {
    const val = finiteInRange(raw[field], 0, 1);
    normalized[field] = val;
    if (val != null) hasAny = true;
  }
  if (!hasAny) return null;
  return normalized;
}

function compactFeaturesForStorage(features) {
  if (!features || typeof features !== "object") return null;
  const out = {};
  for (const [k, v] of Object.entries(features)) {
    if (v !== null && v !== undefined) out[k] = v;
  }
  return out;
}

export class AudioFeaturesCache {
  constructor(
    storage,
    {
      key = AUDIO_FEATURES_CACHE_KEY,
      maxEntries = AUDIO_FEATURES_CACHE_MAX,
      hitTtlMs = AUDIO_FEATURES_HIT_TTL_MS,
      missTtlMs = AUDIO_FEATURES_MISS_TTL_MS,
      clock = () => Date.now(),
    } = {},
  ) {
    this.storage = storage;
    this.key = key;
    this.maxEntries = Math.max(1, Math.floor(Number(maxEntries) || AUDIO_FEATURES_CACHE_MAX));
    this.hitTtlMs =
      hitTtlMs !== null && hitTtlMs !== undefined && Number.isFinite(Number(hitTtlMs)) && Number(hitTtlMs) > 0
        ? Number(hitTtlMs)
        : null;
    this.missTtlMs = missTtlMs;
    this.clock = clock;
    this.entries = new Map();

    let raw;
    try {
      raw = storage?.get?.(key);
    } catch {
      raw = null;
    }
    if (raw && typeof raw === "object" && !Array.isArray(raw)) {
      for (const [id, entry] of Object.entries(raw)) {
        if (!SPOTIFY_TRACK_ID_RE.test(id)) continue;
        if (!entry || typeof entry !== "object") continue;
        if (entry.miss === true) {
          const until = Number(entry.until);
          if (!Number.isFinite(until)) continue;
          this.entries.set(id, { value: null, miss: true, until });
        } else {
          const norm = normalizeAudioFeatures(entry.value ?? entry);
          if (!norm) continue;
          const rawUntil =
            entry.until !== null && entry.until !== undefined && Number.isFinite(Number(entry.until))
              ? Number(entry.until)
              : null;
          // Confirmed audio features (BPM/key/energy) are immutable; when permanent mode is active
          // (hitTtlMs == null), retain saved hits permanently without re-fetching.
          const effectiveUntil = this.hitTtlMs === null ? null : rawUntil;
          this.entries.set(id, { value: norm, miss: false, until: effectiveUntil });
        }
      }
    }
    this._evict();
  }

  get size() {
    return this.entries.size;
  }

  _evict() {
    while (this.entries.size > this.maxEntries) {
      const oldest = this.entries.keys().next().value;
      if (oldest === undefined) break;
      this.entries.delete(oldest);
    }
  }

  getEntry(id) {
    const entry = this.entries.get(id);
    if (!entry) return null;
    const now = this.clock();
    if (entry.until !== null && entry.until !== undefined && !(entry.until > now)) {
      this.entries.delete(id);
      return null;
    }
    // Refresh LRU position.
    this.entries.delete(id);
    this.entries.set(id, entry);
    return {
      hit: true,
      miss: Boolean(entry.miss),
      value: entry.miss ? null : entry.value,
    };
  }

  get(id) {
    const entry = this.getEntry(id);
    return entry && !entry.miss ? entry.value : null;
  }

  setHit(id, features) {
    if (!SPOTIFY_TRACK_ID_RE.test(id)) return;
    const norm = normalizeAudioFeatures(features);
    if (!norm) return;
    this.entries.delete(id);
    this.entries.set(id, {
      value: norm,
      miss: false,
      until: this.hitTtlMs === null ? null : this.clock() + this.hitTtlMs,
    });
    this._evict();
  }

  setMiss(id) {
    if (!SPOTIFY_TRACK_ID_RE.test(id)) return;
    this.entries.delete(id);
    this.entries.set(id, {
      value: null,
      miss: true,
      until: this.clock() + this.missTtlMs,
    });
    this._evict();
  }

  save() {
    if (!this.storage || typeof this.storage.set !== "function") return;
    try {
      const serialized = {};
      for (const [id, entry] of this.entries.entries()) {
        if (entry.miss) {
          serialized[id] = { value: null, miss: true, until: entry.until };
        } else if (entry.until === null || entry.until === undefined) {
          serialized[id] = { value: compactFeaturesForStorage(entry.value), miss: false };
        } else {
          serialized[id] = { value: compactFeaturesForStorage(entry.value), miss: false, until: entry.until };
        }
      }
      this.storage.set(this.key, serialized);
    } catch {
      // Storage errors must never crash callers.
    }
  }
}

function resolveCooldownState(request, explicit) {
  if (explicit && typeof explicit === "object") return explicit;
  if (typeof request === "function") {
    let state = requestCooldowns.get(request);
    if (!state) {
      state = { until: 0 };
      requestCooldowns.set(request, state);
    }
    return state;
  }
  return { until: 0 };
}

function parseRetryAfterSeconds(error) {
  const match = /retry after (\d+)/i.exec(String(error?.message || ""));
  const parsed = match ? Number(match[1]) : 30;
  return Math.min(300, Math.max(1, Number.isFinite(parsed) ? parsed : 30));
}

function extractResponseItems(payload, chunk) {
  if (Array.isArray(payload?.content)) return payload.content;
  if (Array.isArray(payload?.audio_features)) return payload.audio_features;
  if (Array.isArray(payload)) return payload;
  if (chunk.length === 1 && payload && typeof payload === "object") {
    return [payload];
  }
  return [];
}

function resolveItemSpotifyId(item, chunkSet, singleChunkFallback) {
  if (!item || typeof item !== "object") return null;
  const candidates = [
    item.href,
    item.spotifyId,
    item.trackId,
    item.uri,
    item.id,
  ];
  for (const candidate of candidates) {
    const id = normalizeTrackIdCandidate(candidate);
    if (id && chunkSet.has(id)) return id;
  }
  if (singleChunkFallback) return singleChunkFallback;
  return null;
}

/**
 * @param {any[]} tracks
 * @param {{
 *   request: (url: string, options?: any) => Promise<any>;
 *   storage?: any;
 *   cache?: AudioFeaturesCache | null;
 *   clock?: () => number;
 *   job?: { cancelled?: boolean };
 *   progress?: ((text: string) => void) | null;
 *   forceRefresh?: boolean;
 *   cooldownState?: { until: number } | null;
 *   concurrency?: number;
 *   maxUncached?: number;
 *   checkpointWaves?: boolean;
 * }} [options]
 */
export async function fetchAudioFeaturesBatch(
  tracks,
  {
    request,
    storage = null,
    cache = null,
    clock = () => Date.now(),
    job = { cancelled: false },
    progress = null,
    forceRefresh = false,
    cooldownState = null,
    concurrency = RECCOBEATS_DEFAULT_CONCURRENCY,
    maxUncached = Infinity,
    checkpointWaves = true,
  } = /** @type {any} */ ({}),
) {
  const store = cache || new AudioFeaturesCache(storage, { clock });
  const cooldown = resolveCooldownState(request, cooldownState);
  /** @type {Record<string, any>} */
  const featuresById = {};
  const uniqueIds = [];
  const seen = new Set();

  for (const track of Array.isArray(tracks) ? tracks : []) {
    const id = extractSpotifyTrackId(track);
    if (!id || seen.has(id)) continue;
    seen.add(id);
    uniqueIds.push(id);
  }

  const allUncachedIds = [];
  let cachedCount = 0;
  let cachedMissCount = 0;

  for (const id of uniqueIds) {
    if (!forceRefresh) {
      const entry = store.getEntry(id);
      if (entry) {
        if (entry.miss) {
          cachedMissCount += 1;
        } else {
          featuresById[id] = entry.value;
          cachedCount += 1;
        }
        continue;
      }
    }
    allUncachedIds.push(id);
  }

  const maxToFetch =
    Number.isFinite(Number(maxUncached)) && Number(maxUncached) > 0
      ? Math.floor(Number(maxUncached))
      : allUncachedIds.length;
  const uncachedIds = allUncachedIds.slice(0, maxToFetch);
  let remainingUncached = Math.max(0, allUncachedIds.length - uncachedIds.length);

  let fetchedCount = 0;
  let missingCount = 0;
  let chunksRequested = 0;
  let dirty = false;

  const baseResult = (extra = {}) => ({
    features: featuresById,
    fetchedCount,
    cachedCount,
    cachedMissCount,
    missingCount,
    remainingUncached,
    chunksRequested,
    cancelled: false,
    rateLimited: false,
    retryAfterMs: 0,
    ...extra,
  });

  if (uncachedIds.length === 0) {
    return baseResult();
  }

  if (typeof request !== "function") {
    throw new Error("Audio features request client is unavailable.");
  }

  const chunks = [];
  for (let offset = 0; offset < uncachedIds.length; offset += RECCOBEATS_MAX_BATCH_SIZE) {
    chunks.push(uncachedIds.slice(offset, offset + RECCOBEATS_MAX_BATCH_SIZE));
  }
  const safeConcurrency = Math.max(1, Math.min(4, Math.floor(Number(concurrency) || RECCOBEATS_DEFAULT_CONCURRENCY)));
  const totalChunks = chunks.length;

  for (let waveStart = 0; waveStart < totalChunks; waveStart += safeConcurrency) {
    if (job?.cancelled) {
      if (dirty) {
        store.save();
        dirty = false;
      }
      remainingUncached = Math.max(0, allUncachedIds.length - (fetchedCount + missingCount));
      return baseResult({ cancelled: true });
    }
    const now = clock();
    if (now < (cooldown.until || 0)) {
      if (dirty) {
        store.save();
        dirty = false;
      }
      remainingUncached = Math.max(0, allUncachedIds.length - (fetchedCount + missingCount));
      return baseResult({
        rateLimited: true,
        retryAfterMs: Math.max(0, cooldown.until - now),
      });
    }

    const wave = chunks.slice(waveStart, waveStart + safeConcurrency);
    if (typeof progress === "function") {
      try {
        const waveEnd = Math.min(totalChunks, waveStart + wave.length);
        progress(
          `Fetching ReccoBeats audio features (batches ${waveStart + 1}–${waveEnd}/${totalChunks}, ${fetchedCount + cachedCount} saved)…`,
        );
      } catch {
        // Progress callback errors must not abort fetching.
      }
    }

    const outcomes = await Promise.allSettled(
      wave.map(async (chunk) => {
        const url = `https://api.reccobeats.com/v1/audio-features?ids=${chunk.join(",")}`;
        chunksRequested += 1;
        const payload = await request(url);
        return { chunk, payload };
      }),
    );

    let waveRateLimitedError = null;
    let waveFirstError = null;
    let waveDirty = false;

    for (const outcome of outcomes) {
      if (outcome.status === "rejected") {
        const err = outcome.reason;
        if (err?.status === 429) {
          if (!waveRateLimitedError) waveRateLimitedError = err;
        } else if (!waveFirstError) {
          waveFirstError = err;
        }
        continue;
      }
      const { chunk, payload } = outcome.value;
      const chunkSet = new Set(chunk);
      const singleChunkFallback = chunk.length === 1 ? chunk[0] : null;
      const items = extractResponseItems(payload, chunk);
      const matched = new Map();
      const allowSingleFallback = items.length === 1 ? singleChunkFallback : null;
      for (const item of items) {
        const id = resolveItemSpotifyId(item, chunkSet, allowSingleFallback);
        if (!id || matched.has(id)) continue;
        const norm = normalizeAudioFeatures(item);
        if (norm) matched.set(id, norm);
      }

      for (const id of chunk) {
        const norm = matched.get(id);
        if (norm) {
          store.setHit(id, norm);
          featuresById[id] = norm;
          fetchedCount += 1;
        } else {
          store.setMiss(id);
          missingCount += 1;
        }
        dirty = true;
        waveDirty = true;
      }
    }

    if (checkpointWaves && waveDirty) {
      store.save();
      dirty = false;
    }

    if (waveRateLimitedError) {
      const seconds = parseRetryAfterSeconds(waveRateLimitedError);
      cooldown.until = clock() + seconds * 1000;
      if (dirty) {
        store.save();
        dirty = false;
      }
      remainingUncached = Math.max(0, allUncachedIds.length - (fetchedCount + missingCount));
      return baseResult({
        rateLimited: true,
        retryAfterMs: seconds * 1000,
      });
    }

    if (waveFirstError) {
      if (dirty) {
        store.save();
        dirty = false;
      }
      throw waveFirstError;
    }
  }

  if (dirty) {
    store.save();
    dirty = false;
  }
  remainingUncached = Math.max(0, allUncachedIds.length - (fetchedCount + missingCount));
  return baseResult();
}

export function countAudioFeatureCoverage(tracks, storage, clock = () => Date.now()) {
  const cache = new AudioFeaturesCache(storage, { clock });
  const seen = new Set();
  let total = 0;
  let cached = 0;
  let missing = 0;
  for (const track of Array.isArray(tracks) ? tracks : []) {
    const id = extractSpotifyTrackId(track);
    if (!id || seen.has(id)) continue;
    seen.add(id);
    total += 1;
    const entry = cache.getEntry(id);
    if (entry && !entry.miss) cached += 1;
    else if (entry && entry.miss) missing += 1;
  }
  return { total, cached, missing, uncached: Math.max(0, total - cached - missing) };
}

function extractFeatureObject(input) {
  if (!input || typeof input !== "object") return null;
  if (input.audioFeatures && typeof input.audioFeatures === "object") {
    return input.audioFeatures;
  }
  if (input.features && typeof input.features === "object") {
    return input.features;
  }
  return input;
}

function resolvedCamelot(features) {
  if (!features || typeof features !== "object") return null;
  const parsed = parseCamelotKey(features.camelot);
  if (parsed) return parsed.code;
  return toCamelotKey(features.key, features.mode);
}

function formatBpmDelta(signedPct) {
  const rounded = Math.round(signedPct * 10) / 10;
  const text = rounded.toFixed(1);
  return rounded >= 0 ? `+${text}%` : `${text}%`;
}

function buildWhyLabel({ camelot, tempo, bpmDetail }) {
  const parts = [];
  if (camelot) parts.push(camelot);
  if (tempo != null) {
    let bpmPart = `${Math.round(tempo)} BPM`;
    if (bpmDetail?.signedPct != null) {
      bpmPart += ` (${formatBpmDelta(bpmDetail.signedPct)})`;
    }
    parts.push(bpmPart);
  }
  if (bpmDetail?.ratio === 0.5) parts.push("½x");
  else if (bpmDetail?.ratio === 2) parts.push("2x");
  return parts.join(" · ");
}

export function matchHarmonicTracks(
  seedFeatures,
  candidatesWithFeatures,
  { bpmTolerancePct = 4, limit = 25 } = {},
) {
  const seedRaw = extractFeatureObject(seedFeatures);
  if (!seedRaw) return [];

  const seedCamelot = resolvedCamelot(seedRaw);
  const seedTempo = finiteInRange(seedRaw.tempo, 0, 400, { strictMin: true });
  if (!seedCamelot && seedTempo == null) return [];

  const seedEnergy = finiteInRange(seedRaw.energy, 0, 1);
  const seedValence = finiteInRange(seedRaw.valence, 0, 1);
  const seedUri = typeof seedFeatures?.uri === "string"
    ? seedFeatures.uri
    : (typeof seedFeatures?.track?.uri === "string" ? seedFeatures.track.uri : "");
  const seedId = extractSpotifyTrackId(seedFeatures?.track || seedFeatures) || "";
  const safeLimit = Number.isFinite(limit) && limit > 0 ? Math.floor(limit) : 25;

  const matches = [];
  const seenKeys = new Set();

  for (const item of Array.isArray(candidatesWithFeatures) ? candidatesWithFeatures : []) {
    if (!item || typeof item !== "object") continue;
    const track = item.track && typeof item.track === "object" ? item.track : item;
    const features = extractFeatureObject(item) || extractFeatureObject(track);
    if (!features) continue;

    const uri = typeof track.uri === "string" ? track.uri : (typeof item.uri === "string" ? item.uri : "");
    const id = extractSpotifyTrackId(track) || extractSpotifyTrackId(item) || "";

    if ((seedUri && uri && uri === seedUri) || (seedId && id && id === seedId)) {
      continue;
    }
    const dedupeKey = uri || id;
    if (dedupeKey) {
      if (seenKeys.has(dedupeKey)) continue;
      seenKeys.add(dedupeKey);
    }

    const candCamelot = resolvedCamelot(features);
    const candTempo = finiteInRange(features.tempo, 0, 400, { strictMin: true });

    let relation = null;
    if (seedCamelot) {
      if (!areCamelotCompatible(seedCamelot, candCamelot)) continue;
      relation = camelotRelation(seedCamelot, candCamelot);
    }

    let bpmDetail = { compatible: true, ratio: null, signedPct: null, absPct: null };
    if (seedTempo != null) {
      bpmDetail = bpmCompatibilityDetail(seedTempo, candTempo, bpmTolerancePct);
      if (!bpmDetail.compatible) continue;
    }

    let score = 0;
    if (relation === "same") score += 40;
    else if (relation === "relative") score += 28;
    else if (relation === "adjacent") score += 24;

    if (bpmDetail.ratio != null) {
      score += bpmDetail.ratio === 1 ? 35 : 18;
      score -= (bpmDetail.absPct || 0) * 4;
    }

    const candEnergy = finiteInRange(features.energy, 0, 1);
    const candValence = finiteInRange(features.valence, 0, 1);
    if (seedEnergy != null && candEnergy != null) {
      score += 10 * (1 - Math.abs(seedEnergy - candEnergy));
    }
    if (seedValence != null && candValence != null) {
      score += 5 * (1 - Math.abs(seedValence - candValence));
    }

    const normalizedFeatures = normalizeAudioFeatures({
      ...features,
      camelot: candCamelot,
    }) || features;

    matches.push({
      track,
      uri,
      id,
      features: { ...normalizedFeatures, camelot: candCamelot || normalizedFeatures.camelot || null },
      camelot: candCamelot,
      tempo: candTempo,
      bpmDeltaPct: bpmDetail.signedPct != null ? Math.round(bpmDetail.signedPct * 10) / 10 : null,
      bpmRatio: bpmDetail.ratio,
      keyRelation: relation,
      score: Math.round(score * 1000) / 1000,
      why: buildWhyLabel({ camelot: candCamelot, tempo: candTempo, bpmDetail }),
    });
  }

  matches.sort((a, b) => {
    if (b.score !== a.score) return b.score - a.score;
    return (a.uri || a.id || "").localeCompare(b.uri || b.id || "");
  });

  return matches.slice(0, safeLimit);
}

/**
 * Builds a DJ-style harmonic progression by greedily chaining each track to its
 * highest-scoring Camelot/BPM compatible neighbor among unused candidates.
 */
export function chainHarmonicTracks(
  seedFeatures,
  candidatesWithFeatures,
  { bpmTolerancePct = 4, limit = 250 } = {},
) {
  const seedRaw = extractFeatureObject(seedFeatures);
  if (!seedRaw) return [];
  const safeLimit = Number.isFinite(limit) && limit > 0 ? Math.floor(limit) : 250;

  const pool = [];
  const seenKeys = new Set();
  const seedUri = typeof seedFeatures?.uri === "string"
    ? seedFeatures.uri
    : (typeof seedFeatures?.track?.uri === "string" ? seedFeatures.track.uri : "");
  const seedId = extractSpotifyTrackId(seedFeatures?.track || seedFeatures) || "";
  if (seedUri) seenKeys.add(seedUri);
  if (seedId) seenKeys.add(seedId);

  for (const item of Array.isArray(candidatesWithFeatures) ? candidatesWithFeatures : []) {
    if (!item || typeof item !== "object") continue;
    const track = item.track && typeof item.track === "object" ? item.track : item;
    const features = extractFeatureObject(item) || extractFeatureObject(track);
    if (!features) continue;
    const uri = typeof track.uri === "string" ? track.uri : (typeof item.uri === "string" ? item.uri : "");
    const id = extractSpotifyTrackId(track) || extractSpotifyTrackId(item) || "";
    const key = uri || id;
    if (!key || seenKeys.has(key) || (id && seenKeys.has(id))) continue;
    seenKeys.add(key);
    if (id) seenKeys.add(id);
    pool.push({ track, uri, id, features });
  }

  const remaining = new Map(pool.map((entry, idx) => [entry.uri || entry.id || String(idx), entry]));
  const chain = [];
  let current = { uri: seedUri, id: seedId, features: seedRaw };

  while (chain.length < safeLimit && remaining.size > 0) {
    const stepMatches = matchHarmonicTracks(current, [...remaining.values()], {
      bpmTolerancePct,
      limit: 1,
    });
    if (!stepMatches.length) break;
    const next = stepMatches[0];
    const nextKey = next.uri || next.id;
    remaining.delete(nextKey);
    chain.push(next);
    current = { uri: next.uri, id: next.id, features: next.features };
  }

  return chain;
}

export function audioFeatureValue(row, field) {
  const features = extractFeatureObject(row);
  if (!features) return null;
  switch (field) {
    case "camelot":
    case "key": {
      const parsed = parseCamelotKey(resolvedCamelot(features));
      if (!parsed) return null;
      return parsed.num * 2 + (parsed.letter === "B" ? 1 : 0);
    }
    case "tempo":
    case "bpm":
      return finiteInRange(features.tempo, 0, 400, { strictMin: true });
    case "energy":
    case "valence":
    case "danceability":
    case "acousticness":
    case "instrumentalness":
    case "liveness":
    case "speechiness":
      return finiteInRange(features[field], 0, 1);
    case "loudness":
      return finiteInRange(features.loudness, -100, 20);
    default:
      return null;
  }
}

export function sortByAudioFeature(rows, field, direction = "asc") {
  const desc = direction === "desc" || direction === true;
  if (!Array.isArray(rows)) return [];
  return rows
    .map((row, index) => ({ row, index, value: audioFeatureValue(row, field) }))
    .sort((a, b) => {
      if (a.value == null) return b.value == null ? a.index - b.index : 1;
      if (b.value == null) return -1;
      const diff = a.value - b.value;
      if (diff === 0) return a.index - b.index;
      return desc ? -diff : diff;
    })
    .map((entry) => entry.row);
}

export function formatAudioFeatureSummary(features) {
  const obj = extractFeatureObject(features);
  if (!obj) return "";
  const parts = [];
  const camelot = resolvedCamelot(obj);
  const tempo = finiteInRange(obj.tempo, 0, 400, { strictMin: true });
  const energy = finiteInRange(obj.energy, 0, 1);
  const valence = finiteInRange(obj.valence, 0, 1);
  if (camelot) parts.push(camelot);
  if (tempo != null) parts.push(`${Math.round(tempo)} BPM`);
  if (energy != null) parts.push(`Energy ${Math.round(energy * 100)}%`);
  if (valence != null) parts.push(`Valence ${Math.round(valence * 100)}%`);
  return parts.join(" · ");
}
