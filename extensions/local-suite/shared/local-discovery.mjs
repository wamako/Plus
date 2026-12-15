import { clean, finite, formatDuration, genreTags, normalizeTitleArtistKey } from "./model.mjs";
import { KEYWORD_PRESETS, SmartSkipStore, extractTrackArtists } from "./smart-skip.mjs";
import { BookmarksStore, RatingsStore, StatsBridge } from "./suite-store.mjs";

export const DISCOVERY_PREFS_KEY = "@suite/discovery-prefs-v1";
export const MAX_EXCLUDED_ARTISTS = 250;
export const LOCAL_COLLECTION_IDS = [
  "unplayed_saves",
  "rediscoveries",
  "highly_rated",
  "frequently_skipped",
  "bookmarks",
  "long_unheard_favorites",
];
export const LOCAL_COLLECTION_LABELS = {
  unplayed_saves: "Unplayed saves",
  rediscoveries: "Rediscoveries (14–44d)",
  highly_rated: "Highly rated (8★+)",
  frequently_skipped: "Frequently skipped",
  bookmarks: "Bookmarked songs",
  long_unheard_favorites: "Long-unheard favorites (45d+)",
};
export const VERSION_FILTER_IDS = KEYWORD_PRESETS.map((p) => p.id);

const VALID_EXPLICIT_FILTERS = new Set(["off", "hide-explicit", "clean-only"]);
const DAY_MS = 86_400_000;

export function clampArtistCap(raw) {
  const n = Math.round(Number(raw));
  if (!Number.isFinite(n)) return 2;
  return Math.max(1, Math.min(10, n));
}

function hashSeed32(seed) {
  const text = typeof seed === "number" && Number.isFinite(seed)
    ? `n:${seed}`
    : `s:${String(seed ?? "default")}`;
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  return (h >>> 0) || 0x9e3779b9;
}

export function seededRng(seed = "default") {
  let state = hashSeed32(seed);
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/**
 * @typedef {{
 *   version: number;
 *   explicitFilter: string;
 *   excludedVersionPresets: Record<string, boolean>;
 *   excludedArtists: Record<string, { key: string; name: string; uri: string; addedAt: number }>;
 *   maxPerArtist: number;
 *   respectSmartSkipBans: boolean;
 * }} DiscoveryPrefs
 */

/** @returns {DiscoveryPrefs} */
export function defaultDiscoveryPrefs() {
  return {
    version: 1,
    explicitFilter: "off",
    excludedVersionPresets: {},
    excludedArtists: {},
    maxPerArtist: 2,
    respectSmartSkipBans: true,
  };
}

const localDiscoveryListeners = new Set();

export function notifyDiscoveryPrefsChanged() {
  for (const listener of [...localDiscoveryListeners]) {
    try {
      listener();
    } catch {
      // Listener errors must never block storage persistence.
    }
  }
}

export function discoveryPrefsSignature(storage) {
  try {
    return JSON.stringify({
      prefs: new DiscoveryPrefsStore(storage).readState(),
      skip: new SmartSkipStore(storage).readState(),
    });
  } catch {
    return "";
  }
}

/**
 * @param {any} storage
 * @param {(prefs: DiscoveryPrefs) => void} onChange
 * @param {{ intervalMs?: number; setIntervalFn?: any; clearIntervalFn?: any }} [options]
 * @returns {() => void}
 */
export function subscribeDiscoveryPrefs(
  storage,
  onChange,
  {
    intervalMs = 250,
    setIntervalFn = setInterval,
    clearIntervalFn = clearInterval,
  } = {},
) {
  if (typeof onChange !== "function") return () => {};
  let disposed = false;
  let lastSig = discoveryPrefsSignature(storage);
  const check = () => {
    if (disposed) return;
    const nextSig = discoveryPrefsSignature(storage);
    if (nextSig !== lastSig) {
      lastSig = nextSig;
      onChange(new DiscoveryPrefsStore(storage).readState());
    }
  };
  localDiscoveryListeners.add(check);
  const timer = intervalMs > 0 ? setIntervalFn(check, intervalMs) : null;
  if (timer && typeof timer === "object" && typeof timer.unref === "function") {
    timer.unref();
  }
  return () => {
    if (disposed) return;
    disposed = true;
    localDiscoveryListeners.delete(check);
    if (timer !== null) {
      clearIntervalFn(timer);
    }
  };
}

export class DiscoveryPrefsStore {
  constructor(storage) {
    this.storage = storage;
  }

  /** @returns {DiscoveryPrefs} */
  readState() {
    try {
      const raw = this.storage?.get?.(DISCOVERY_PREFS_KEY);
      if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
        return defaultDiscoveryPrefs();
      }
      /** @type {Record<string, boolean>} */
      const presets = {};
      if (raw.excludedVersionPresets && typeof raw.excludedVersionPresets === "object") {
        for (const id of VERSION_FILTER_IDS) {
          if (raw.excludedVersionPresets[id] === true) presets[id] = true;
        }
      }
      /** @type {Record<string, { key: string; name: string; uri: string; addedAt: number }>} */
      const excludedArtists = {};
      if (raw.excludedArtists && typeof raw.excludedArtists === "object") {
        for (const [k, v] of Object.entries(raw.excludedArtists)) {
          if (!k) continue;
          excludedArtists[k] = {
            key: k,
            name: String(v?.name || k).trim(),
            uri: typeof v?.uri === "string" ? v.uri : "",
            addedAt: finite(v?.addedAt) || 0,
          };
        }
      }
      return {
        version: 1,
        explicitFilter: VALID_EXPLICIT_FILTERS.has(raw.explicitFilter) ? raw.explicitFilter : "off",
        excludedVersionPresets: presets,
        excludedArtists,
        maxPerArtist: clampArtistCap(raw.maxPerArtist),
        respectSmartSkipBans: raw.respectSmartSkipBans !== false,
      };
    } catch {
      return defaultDiscoveryPrefs();
    }
  }

  writeState(patch) {
    const cur = this.readState();
    const next = {
      ...cur,
      ...patch,
      version: 1,
      explicitFilter: VALID_EXPLICIT_FILTERS.has(patch?.explicitFilter ?? cur.explicitFilter)
        ? (patch?.explicitFilter ?? cur.explicitFilter)
        : "off",
      maxPerArtist: clampArtistCap(patch?.maxPerArtist ?? cur.maxPerArtist),
    };
    this.storage?.set?.(DISCOVERY_PREFS_KEY, next);
    notifyDiscoveryPrefsChanged();
    return next;
  }

  setExplicitFilter(mode) {
    return this.writeState({
      explicitFilter: VALID_EXPLICIT_FILTERS.has(mode) ? mode : "off",
    });
  }

  toggleVersionFilter(presetId, enabled) {
    if (!VERSION_FILTER_IDS.includes(presetId)) return this.readState();
    const state = this.readState();
    const nextPresets = { ...state.excludedVersionPresets };
    if (enabled) nextPresets[presetId] = true;
    else delete nextPresets[presetId];
    return this.writeState({ excludedVersionPresets: nextPresets });
  }

  excludeArtist(artistInput) {
    const name = typeof artistInput === "string"
      ? artistInput.trim()
      : String(artistInput?.name || "").trim();
    const uri = typeof artistInput === "object" && typeof artistInput?.uri === "string"
      ? artistInput.uri.trim()
      : "";
    const key = clean(name) || uri;
    if (!key) return this.readState();
    const state = this.readState();
    const nextArtists = { ...state.excludedArtists };
    const existingKeys = Object.keys(nextArtists);
    if (!nextArtists[key] && existingKeys.length >= MAX_EXCLUDED_ARTISTS) {
      existingKeys
        .sort((a, b) => (nextArtists[a]?.addedAt || 0) - (nextArtists[b]?.addedAt || 0))
        .slice(0, existingKeys.length - MAX_EXCLUDED_ARTISTS + 1)
        .forEach((oldKey) => delete nextArtists[oldKey]);
    }
    nextArtists[key] = {
      key,
      name: name || uri,
      uri,
      addedAt: Date.now(),
    };
    return this.writeState({ excludedArtists: nextArtists });
  }

  includeArtist(keyOrName) {
    const norm = clean(keyOrName);
    const raw = String(keyOrName || "").trim();
    const state = this.readState();
    const nextArtists = { ...state.excludedArtists };
    delete nextArtists[raw];
    if (norm) delete nextArtists[norm];
    for (const [k, entry] of Object.entries(nextArtists)) {
      if ((raw && entry.uri === raw) || (norm && clean(entry.name) === norm)) {
        delete nextArtists[k];
      }
    }
    return this.writeState({ excludedArtists: nextArtists });
  }

  setMaxPerArtist(limit) {
    return this.writeState({ maxPerArtist: clampArtistCap(limit) });
  }
}

function trackArtistIdentities(track) {
  const keys = [];
  if (Array.isArray(track?.artists)) {
    for (const a of track.artists) {
      const uri = typeof a === "object" && typeof a?.uri === "string" ? a.uri.trim() : "";
      const name = typeof a === "string" ? a : String(a?.name || "");
      const norm = clean(name);
      if (norm || uri) keys.push({ norm, uri, name: name.trim() || uri });
    }
  }
  if (!keys.length) {
    for (const name of extractTrackArtists(track)) {
      const norm = clean(name);
      if (norm) keys.push({ norm, uri: "", name });
    }
  }
  return keys;
}

function primaryArtistBucketKey(track, indexFallback = 0, unambiguousNameToUri = null) {
  const first = track?.artists?.[0];
  const uri = typeof first === "object" && typeof first?.uri === "string" ? first.uri.trim() : "";
  if (uri) return uri;
  const name = clean(
    (typeof first === "string" ? first : first?.name) ||
      String(track?.artist || "").split(",")[0] ||
      "",
  );
  if (name && unambiguousNameToUri?.has(name)) {
    return unambiguousNameToUri.get(name);
  }
  return name || `unknown-artist:${track?.uri || indexFallback}`;
}

function recordingVariantKeys(track) {
  const keys = [];
  if (typeof track?.isrc === "string" && track.isrc.trim()) {
    keys.push(`isrc:${track.isrc.trim().toUpperCase()}`);
  }
  if (!track?.metadataUnavailable) {
    const ta = normalizeTitleArtistKey(track);
    if (ta) keys.push(`ta:${ta}`);
  }
  return keys;
}

export function matchesDiscoveryFilters(
  track,
  prefs = defaultDiscoveryPrefs(),
  /** @type {any} */ smartSkipState = null,
  { allowTrashed = false } = {},
) {
  if (!track?.uri || !/^spotify:track:/.test(track.uri)) {
    return { allowed: false, reason: "Unsupported URI" };
  }
  if (track.available === false) {
    return { allowed: false, reason: "Track unavailable" };
  }
  if (!allowTrashed && smartSkipState?.trashedTracks?.[track.uri]) {
    return { allowed: false, reason: "Trashed track" };
  }

  const excludedMap = prefs?.excludedArtists || {};
  const excludedUris = new Set(
    Object.values(excludedMap)
      .map((e) => e?.uri)
      .filter(Boolean),
  );
  const bannedArtists = prefs?.respectSmartSkipBans !== false ? (smartSkipState?.bannedArtists || {}) : {};
  for (const id of trackArtistIdentities(track)) {
    if ((id.norm && excludedMap[id.norm]) || (id.uri && (excludedMap[id.uri] || excludedUris.has(id.uri)))) {
      return { allowed: false, reason: `Excluded artist: ${id.name}` };
    }
    if (id.norm && bannedArtists[id.norm]) {
      return { allowed: false, reason: `Banned artist: ${id.name}` };
    }
  }

  const explicitMode = prefs?.explicitFilter || "off";
  if (explicitMode === "hide-explicit" && track.explicit === true) {
    return { allowed: false, reason: "Explicit track hidden" };
  }
  if (explicitMode === "clean-only" && track.explicit !== false) {
    return { allowed: false, reason: "Not verified clean" };
  }

  const activePresets = prefs?.excludedVersionPresets || {};
  if (Object.keys(activePresets).length > 0 && !track.metadataUnavailable) {
    const title = String(track.title || track.name || "");
    const album = typeof track.album === "string"
      ? track.album
      : String(track.album?.title || track.album?.name || "");
    const haystack = `${title} ${album}`.trim();
    for (const preset of KEYWORD_PRESETS) {
      if (activePresets[preset.id] && preset.pattern.test(haystack)) {
        return { allowed: false, reason: `Excluded version: ${preset.label}` };
      }
    }
  }

  return { allowed: true, reason: "" };
}

function isPlaceholderTrackTitle(value, uri = "") {
  if (typeof value !== "string") return true;
  const trimmed = value.trim();
  if (!trimmed) return true;
  const lower = trimmed.toLowerCase();
  return (
    lower === "track metadata unavailable" ||
    lower === "unknown track" ||
    (Boolean(uri) && trimmed === uri)
  );
}

function mergeHydratedCandidate(base, stat, ratingEntry) {
  const rating = finite(base?.rating) ?? finite(typeof ratingEntry === "number" ? ratingEntry : ratingEntry?.rating);
  const playCount = finite(base?.playCount) ?? (stat ? finite(stat.count) : null);
  const skipCount = finite(base?.skipCount) ?? (stat ? finite(stat.skipCount) : null);
  const lastPlayed = finite(base?.lastPlayed) ?? (stat ? finite(stat.lastPlayed) : null);
  const uri = base?.uri || "";
  const realTitle = [base?.title, stat?.title, ratingEntry?.title].find(
    (candidate) => !isPlaceholderTrackTitle(candidate, uri),
  );
  const title = realTitle || base?.title || stat?.title || ratingEntry?.title || uri || "Unknown track";
  const artist = base?.artist || stat?.artist || ratingEntry?.artist || "";
  const metadataUnavailable = Boolean(base?.metadataUnavailable && !realTitle && !artist);
  return {
    ...base,
    uri,
    title,
    artist,
    metadataUnavailable,
    artists: Array.isArray(base?.artists) && base.artists.length
      ? base.artists
      : (artist ? [{ name: artist, uri: "" }] : []),
    genres: Array.isArray(base?.genres) ? genreTags(base.genres) : [],
    rating: rating != null && rating >= 1 && rating <= 10 ? rating : null,
    playCount,
    skipCount,
    lastPlayed,
  };
}

export function buildLocalCollections({
  pool = [],
  statsSummary = {},
  ratings = {},
  bookmarks = [],
  smartSkipState = null,
  prefs = defaultDiscoveryPrefs(),
  likedUris = null,
  nowMs = Date.now(),
  rediscoveryMinDays = 14,
  longUnheardDays = 45,
  minHighlyRated = 8,
} = {}) {
  const statsTracks = statsSummary?.tracks && typeof statsSummary.tracks === "object"
    ? statsSummary.tracks
    : (statsSummary && typeof statsSummary === "object" ? statsSummary : {});
  const ratingMap = ratings?.entries && typeof ratings.entries === "object"
    ? ratings.entries
    : (ratings && typeof ratings === "object" ? ratings : {});
  const likedSet = likedUris instanceof Set
    ? likedUris
    : Array.isArray(likedUris)
      ? new Set(likedUris)
      : null;

  const byUri = new Map();
  for (const raw of pool || []) {
    if (!raw?.uri || !/^spotify:track:/.test(raw.uri) || byUri.has(raw.uri)) continue;
    byUri.set(raw.uri, mergeHydratedCandidate(raw, statsTracks[raw.uri], ratingMap[raw.uri]));
  }
  for (const [uri, stat] of Object.entries(statsTracks)) {
    if (!/^spotify:track:/.test(uri) || byUri.has(uri)) continue;
    byUri.set(uri, mergeHydratedCandidate({ uri }, stat, ratingMap[uri]));
  }
  for (const [uri, rate] of Object.entries(ratingMap)) {
    if (!/^spotify:track:/.test(uri) || byUri.has(uri)) continue;
    byUri.set(uri, mergeHydratedCandidate({ uri }, statsTracks[uri], rate));
  }

  const bookmarkGroups = new Map();
  for (const bm of Array.isArray(bookmarks) ? bookmarks : []) {
    const uri = bm?.uri;
    if (!uri || !/^spotify:track:/.test(uri)) continue;
    const prev = bookmarkGroups.get(uri) || {
      count: 0,
      latestCreatedAt: 0,
      firstPositionMs: Infinity,
      latestNote: "",
      title: bm.title || "",
      artist: bm.artist || "",
    };
    prev.count += 1;
    const createdAt = finite(bm.createdAt) || 0;
    const pos = Math.max(0, Math.floor(Number(bm.positionMs) || 0));
    if (pos < prev.firstPositionMs) prev.firstPositionMs = pos;
    if (createdAt >= prev.latestCreatedAt) {
      prev.latestCreatedAt = createdAt;
      if (bm.note) prev.latestNote = String(bm.note);
    } else if (!prev.latestNote && bm.note) {
      prev.latestNote = String(bm.note);
    }
    if (!prev.title && bm.title) prev.title = bm.title;
    if (!prev.artist && bm.artist) prev.artist = bm.artist;
    bookmarkGroups.set(uri, prev);
    if (!byUri.has(uri)) {
      byUri.set(
        uri,
        mergeHydratedCandidate(
          { uri, title: prev.title, artist: prev.artist },
          statsTracks[uri],
          ratingMap[uri],
        ),
      );
    }
  }

  const unplayed_saves = [];
  const rediscoveries = [];
  const highly_rated = [];
  const frequently_skipped = [];
  const bookmarked = [];
  const long_unheard_favorites = [];

  for (const track of byUri.values()) {
    const plays = track.playCount ?? 0;
    const statSkips = track.skipCount ?? 0;
    const streakSkips = Number(smartSkipState?.skipStreaks?.[track.uri]) || 0;
    const trashedInfo = smartSkipState?.trashedTracks?.[track.uri];
    const effectiveSkips = Math.max(statSkips, streakSkips, trashedInfo ? 2 : 0);
    const daysAgo = track.lastPlayed != null ? Math.max(0, Math.floor((nowMs - track.lastPlayed) / DAY_MS)) : null;
    const isSaved = track.liked === true || Boolean(likedSet?.has(track.uri));

    // Frequently skipped inspects skipped/auto-trashed items while still honoring artist/explicit/version filters.
    if (
      effectiveSkips >= 2 &&
      effectiveSkips > plays &&
      matchesDiscoveryFilters(track, prefs, smartSkipState, { allowTrashed: true }).allowed
    ) {
      frequently_skipped.push({
        ...track,
        effectiveSkips,
        collectionDetail: `${effectiveSkips} skips${plays ? ` · ${plays} plays` : ""}${trashedInfo ? ` · ${trashedInfo.reason || "trashed"}` : ""}`,
      });
    }

    if (!matchesDiscoveryFilters(track, prefs, smartSkipState, { allowTrashed: false }).allowed) {
      continue;
    }

    if (isSaved && plays === 0) {
      unplayed_saves.push({
        ...track,
        collectionDetail: track.addedAt
          ? `Saved ${Math.max(0, Math.floor((nowMs - track.addedAt) / DAY_MS))}d ago · 0 local plays`
          : "Saved · 0 local plays",
      });
    }

    if (plays >= 1 && daysAgo != null && daysAgo >= rediscoveryMinDays && daysAgo < longUnheardDays) {
      rediscoveries.push({
        ...track,
        daysAgo,
        collectionDetail: `Last heard ${daysAgo}d ago · ${plays} play${plays === 1 ? "" : "s"}`,
      });
    }

    if (track.rating != null && track.rating >= minHighlyRated) {
      highly_rated.push({
        ...track,
        daysAgo,
        collectionDetail: `Rated ★ ${track.rating}/10${plays ? ` · ${plays} plays` : ""}`,
      });
    }

    const bmGroup = bookmarkGroups.get(track.uri);
    if (bmGroup) {
      const atLabel = Number.isFinite(bmGroup.firstPositionMs) ? formatDuration(bmGroup.firstPositionMs) : "0s";
      bookmarked.push({
        ...track,
        bookmarkCount: bmGroup.count,
        firstBookmarkMs: Number.isFinite(bmGroup.firstPositionMs) ? bmGroup.firstPositionMs : 0,
        latestBookmarkAt: bmGroup.latestCreatedAt,
        latestBookmarkNote: bmGroup.latestNote,
        collectionDetail: `${bmGroup.count} bookmark${bmGroup.count === 1 ? "" : "s"} · first @ ${atLabel}${bmGroup.latestNote ? ` (“${bmGroup.latestNote}”)` : ""}`,
      });
    }

    const isLongUnheardFav =
      (track.rating != null && track.rating >= 7 && (daysAgo == null || daysAgo >= longUnheardDays)) ||
      (plays >= 3 && daysAgo != null && daysAgo >= longUnheardDays);
    if (isLongUnheardFav) {
      long_unheard_favorites.push({
        ...track,
        daysAgo,
        collectionDetail: `${daysAgo != null ? `${daysAgo}d unheard` : "Never played locally"}${track.rating != null ? ` · ★ ${track.rating}/10` : ""}${plays ? ` · ${plays} plays` : ""}`,
      });
    }
  }

  unplayed_saves.sort(
    (a, b) => (b.addedAt || 0) - (a.addedAt || 0) || (a.sourceIndex ?? 0) - (b.sourceIndex ?? 0) || clean(a.title).localeCompare(clean(b.title)),
  );
  rediscoveries.sort(
    (a, b) => (b.daysAgo || 0) - (a.daysAgo || 0) || (b.rating || 0) - (a.rating || 0) || (b.playCount || 0) - (a.playCount || 0),
  );
  highly_rated.sort(
    (a, b) => (b.rating || 0) - (a.rating || 0) || (b.playCount || 0) - (a.playCount || 0) || clean(a.title).localeCompare(clean(b.title)),
  );
  frequently_skipped.sort(
    (a, b) => b.effectiveSkips - a.effectiveSkips || (a.playCount || 0) - (b.playCount || 0) || clean(a.title).localeCompare(clean(b.title)),
  );
  bookmarked.sort(
    (a, b) => (b.latestBookmarkAt || 0) - (a.latestBookmarkAt || 0) || b.bookmarkCount - a.bookmarkCount || clean(a.title).localeCompare(clean(b.title)),
  );
  long_unheard_favorites.sort(
    (a, b) =>
      (b.rating || 0) - (a.rating || 0) ||
      (b.daysAgo ?? 999999) - (a.daysAgo ?? 999999) ||
      (b.playCount || 0) - (a.playCount || 0) ||
      clean(a.title).localeCompare(clean(b.title)),
  );

  return {
    unplayed_saves,
    rediscoveries,
    highly_rated,
    frequently_skipped,
    bookmarks: bookmarked,
    long_unheard_favorites,
  };
}

function arrangeArtistSeparated(entries) {
  const remaining = entries.slice();
  const ordered = [];
  let lastArtist = "";
  while (remaining.length > 0) {
    let pickIdx = remaining.findIndex((item) => item.artistBucket !== lastArtist);
    if (pickIdx < 0) pickIdx = 0;
    const [picked] = remaining.splice(pickIdx, 1);
    ordered.push(picked);
    lastArtist = picked.artistBucket;
  }
  return ordered;
}

export function recommendLocalWithDiagnostics({
  pool = [],
  seedTracks = [],
  statsSummary = {},
  ratings = {},
  playlists = [],
  likedUris = null,
  smartSkipState = null,
  prefs = defaultDiscoveryPrefs(),
  seed = "default",
  nowMs = Date.now(),
  limit = 50,
  maxPerArtist = undefined,
} = {}) {
  const safeLimit = Number.isSafeInteger(limit) && limit > 0 ? Math.min(limit, 10000) : 50;
  const artistCap = clampArtistCap(maxPerArtist ?? prefs?.maxPerArtist ?? 2);
  const rng = seededRng(seed);

  const statsTracks = statsSummary?.tracks && typeof statsSummary.tracks === "object"
    ? statsSummary.tracks
    : (statsSummary && typeof statsSummary === "object" ? statsSummary : {});
  const ratingMap = ratings?.entries && typeof ratings.entries === "object"
    ? ratings.entries
    : (ratings && typeof ratings === "object" ? ratings : {});
  const likedSet = likedUris instanceof Set
    ? likedUris
    : Array.isArray(likedUris)
      ? new Set(likedUris)
      : null;

  const seedUriSet = new Set();
  const seedVariantSet = new Set();
  const seedGenreWeights = new Map();
  const seedArtistWeights = new Map();

  for (const s of seedTracks || []) {
    if (!s?.uri) continue;
    seedUriSet.add(s.uri);
    for (const vk of recordingVariantKeys(s)) seedVariantSet.add(vk);
    for (const g of genreTags(s.genres || [])) {
      seedGenreWeights.set(g, (seedGenreWeights.get(g) || 0) + 3);
    }
    for (const a of trackArtistIdentities(s)) {
      if (a.norm) seedArtistWeights.set(a.norm, (seedArtistWeights.get(a.norm) || 0) + 2);
    }
  }

  // Derive local taste profile from play history + ratings + pool genres when seeds lack genres
  const artistPlayTotals = new Map();
  for (const raw of pool || []) {
    const hydrated = mergeHydratedCandidate(raw, statsTracks[raw?.uri], ratingMap[raw?.uri]);
    const plays = hydrated.playCount ?? 0;
    const rating = hydrated.rating ?? 0;
    if (plays > 0 || rating >= 7) {
      const weight = Math.min(8, plays) + (rating >= 8 ? 4 : rating >= 7 ? 2 : 0);
      for (const a of trackArtistIdentities(hydrated)) {
        if (a.norm) artistPlayTotals.set(a.norm, (artistPlayTotals.get(a.norm) || 0) + weight);
      }
      for (const g of hydrated.genres) {
        seedGenreWeights.set(g, (seedGenreWeights.get(g) || 0) + Math.max(1, Math.min(4, Math.ceil(weight / 2))));
      }
    }
  }
  for (const stat of Object.values(statsTracks)) {
    const plays = finite(stat?.count) || 0;
    if (plays > 0 && stat?.artist) {
      const norm = clean(stat.artist.split(",")[0]);
      if (norm) artistPlayTotals.set(norm, (artistPlayTotals.get(norm) || 0) + Math.min(8, plays));
    }
  }

  // Playlist co-occurrence index
  const playlistCountByUri = new Map();
  const sharedSeedPlaylistCountByUri = new Map();
  for (const pl of Array.isArray(playlists) ? playlists : []) {
    const rows = Array.isArray(pl?.tracks) ? pl.tracks : [];
    const urisInPl = new Set(rows.map((r) => r?.uri).filter(Boolean));
    const hasSeed = [...seedUriSet].some((u) => urisInPl.has(u));
    for (const u of urisInPl) {
      playlistCountByUri.set(u, (playlistCountByUri.get(u) || 0) + 1);
      if (hasSeed) {
        sharedSeedPlaylistCountByUri.set(u, (sharedSeedPlaylistCountByUri.get(u) || 0) + 1);
      }
    }
  }

  const urisByNormArtist = new Map();
  for (const raw of pool || []) {
    for (const id of trackArtistIdentities(raw)) {
      if (id.norm && id.uri) {
        let set = urisByNormArtist.get(id.norm);
        if (!set) {
          set = new Set();
          urisByNormArtist.set(id.norm, set);
        }
        set.add(id.uri);
      }
    }
  }
  const unambiguousNameToUri = new Map();
  for (const [norm, uriSet] of urisByNormArtist.entries()) {
    if (uriSet.size === 1) {
      unambiguousNameToUri.set(norm, [...uriSet][0]);
    }
  }

  const scoredCandidates = [];
  const seenUris = new Set();

  for (let idx = 0; idx < (pool || []).length; idx++) {
    const raw = pool[idx];
    if (!raw?.uri || seenUris.has(raw.uri)) continue;
    seenUris.add(raw.uri);

    if (seedUriSet.has(raw.uri)) continue;
    const candidate = mergeHydratedCandidate(raw, statsTracks[raw.uri], ratingMap[raw.uri]);
    const vKeys = recordingVariantKeys(candidate);
    if (vKeys.some((vk) => seedVariantSet.has(vk))) continue;

    if (!matchesDiscoveryFilters(candidate, prefs, smartSkipState, { allowTrashed: false }).allowed) {
      continue;
    }

    const reasons = [];
    let historyScore = 0;
    let likesScore = 0;
    let playlistsScore = 0;
    let genresScore = 0;
    let recencyScore = 0;
    let popularityScore = 0;

    // 1. History (rating, track plays, artist affinity, intentional skip penalty)
    const plays = candidate.playCount ?? 0;
    const skips = Math.max(candidate.skipCount ?? 0, Number(smartSkipState?.skipStreaks?.[candidate.uri]) || 0);
    if (candidate.rating != null) {
      if (candidate.rating >= 8) {
        const boost = 14 + (candidate.rating - 8) * 3;
        historyScore += boost;
        reasons.push(`Rated ★ ${candidate.rating}/10`);
      } else if (candidate.rating === 7) {
        historyScore += 9;
        reasons.push("Rated ★ 7/10");
      } else if (candidate.rating <= 4) {
        historyScore -= (5 - candidate.rating) * 6;
      }
    }
    if (plays >= 1 && plays <= 12) {
      historyScore += Math.min(8, 2 + plays);
    } else if (plays > 12) {
      historyScore += Math.max(2, 8 - Math.floor((plays - 12) / 6));
    }
    let bestArtistAffinity = 0;
    let matchedSeedArtist = "";
    for (const a of trackArtistIdentities(candidate)) {
      if (!a.norm) continue;
      if (seedArtistWeights.has(a.norm)) {
        bestArtistAffinity = Math.max(bestArtistAffinity, 12);
        matchedSeedArtist = a.name;
      }
      const artScore = artistPlayTotals.get(a.norm) || 0;
      if (artScore > 0) {
        bestArtistAffinity = Math.max(bestArtistAffinity, Math.min(10, Math.round(Math.log2(1 + artScore) * 3)));
      }
    }
    if (bestArtistAffinity > 0) {
      historyScore += bestArtistAffinity;
      reasons.push(matchedSeedArtist ? `Artist affinity: ${matchedSeedArtist}` : "Familiar artist in your history");
    }
    if (skips > 0) {
      historyScore -= Math.min(24, skips * 8);
    }

    // 2. Likes
    const isLiked = candidate.liked === true || Boolean(likedSet?.has(candidate.uri));
    if (isLiked) {
      likesScore += 12;
      reasons.push("Saved in Liked Songs");
    }

    // 3. Playlists
    const sharedPls = sharedSeedPlaylistCountByUri.get(candidate.uri) || 0;
    const totalPls = playlistCountByUri.get(candidate.uri) || 0;
    if (sharedPls > 0) {
      playlistsScore += Math.min(24, 12 + (sharedPls - 1) * 6);
      reasons.push(sharedPls === 1 ? "Shares a playlist with seed" : `Shares ${sharedPls} playlists with seed`);
    } else if (totalPls > 0) {
      playlistsScore += Math.min(10, 4 + (totalPls - 1) * 3);
      reasons.push(`Featured in ${totalPls} local playlist${totalPls === 1 ? "" : "s"}`);
    }

    // 4. Genres
    if (candidate.genres.length > 0 && seedGenreWeights.size > 0) {
      const matchedGenres = candidate.genres
        .filter((g) => seedGenreWeights.has(g))
        .sort((a, b) => (seedGenreWeights.get(b) || 0) - (seedGenreWeights.get(a) || 0));
      if (matchedGenres.length > 0) {
        genresScore += Math.min(28, 12 + (matchedGenres.length - 1) * 6);
        reasons.push(`Shared genre: ${matchedGenres.slice(0, 2).join(", ")}`);
      }
    }

    // 5. Recency
    if (candidate.lastPlayed != null) {
      const ageMs = Math.max(0, nowMs - candidate.lastPlayed);
      const ageDays = ageMs / DAY_MS;
      if (ageDays < 1) {
        recencyScore -= 20;
      } else if (ageDays < 3) {
        recencyScore -= 8;
      } else if (ageDays >= 21) {
        recencyScore += Math.min(14, 6 + Math.floor(ageDays / 15) * 2);
        reasons.push(`Not played in ${Math.floor(ageDays)}d`);
      }
    } else if (plays === 0) {
      recencyScore += isLiked ? 9 : 4;
      if (isLiked) reasons.push("Unplayed save");
    }

    // 6. Popularity (bounded tie-breaker; neutral 0 when omitted / metadataUnavailable)
    const pop = finite(candidate.popularity);
    if (pop != null && pop >= 0 && pop <= 100) {
      popularityScore = Math.round((pop / 100) * 6 * 10) / 10;
      if (pop >= 70 && reasons.length < 2) {
        reasons.push(`Popularity ${Math.round(pop)}/100`);
      }
    }

    const jitter = Math.round(rng() * 4000) / 1000;
    const totalScore =
      Math.round(
        (historyScore + likesScore + playlistsScore + genresScore + recencyScore + popularityScore + jitter) *
          1000,
      ) / 1000;

    if (reasons.length === 0) {
      reasons.push(candidate.metadataUnavailable ? "Saved URI in collection pool" : "Local collection discovery pick");
    }

    scoredCandidates.push({
      uri: candidate.uri,
      track: candidate,
      score: totalScore,
      scoreBreakdown: {
        history: historyScore,
        likes: likesScore,
        playlists: playlistsScore,
        genres: genresScore,
        recency: recencyScore,
        popularity: popularityScore,
        jitter,
      },
      reasons,
      why: reasons.slice(0, 3).join(" · "),
      variantKeys: vKeys,
      artistBucket: primaryArtistBucketKey(candidate, idx, unambiguousNameToUri),
    });
  }

  scoredCandidates.sort((a, b) => b.score - a.score || a.uri.localeCompare(b.uri));

  // Deduplicate recording variants (keep highest-scoring recording)
  const seenVariantKeys = new Set();
  const variantDeduped = [];
  for (const entry of scoredCandidates) {
    if (entry.variantKeys.some((vk) => seenVariantKeys.has(vk))) continue;
    for (const vk of entry.variantKeys) seenVariantKeys.add(vk);
    variantDeduped.push(entry);
  }

  // Enforce per-artist cap
  const artistCounts = new Map();
  const capped = [];
  for (const entry of variantDeduped) {
    const count = artistCounts.get(entry.artistBucket) || 0;
    if (count >= artistCap) continue;
    artistCounts.set(entry.artistBucket, count + 1);
    capped.push(entry);
    if (capped.length >= safeLimit) break;
  }

  const ordered = arrangeArtistSeparated(capped).map(
    ({ variantKeys: _vk, artistBucket: _ab, ...publicRec }) => ({
      ...publicRec,
      track: {
        ...publicRec.track,
        discoveryWhy: publicRec.why,
      },
    }),
  );

  return {
    recommendations: ordered,
    poolSize: Array.isArray(pool) ? pool.length : 0,
    eligibleCount: scoredCandidates.length,
    variantDedupedCount: variantDeduped.length,
    artistCappedCount: capped.length,
    insufficientPool: ordered.length < safeLimit,
  };
}

export function recommendLocal(input = {}) {
  return recommendLocalWithDiagnostics(input).recommendations;
}

/**
 * @param {any} storage
 * @param {any[]} [tracks]
 * @param {{
 *   view?: string;
 *   seed?: string | number;
 *   maxPerArtist?: number;
 *   limit?: number;
 *   seedTracks?: any[];
 *   nowMs?: number;
 * }} [options]
 */
export function projectDiscoveryView(storage, tracks = [], options = {}) {
  const {
    view = "all",
    seed = "default",
    maxPerArtist,
    limit,
    seedTracks = [],
    nowMs = Date.now(),
  } = options || {};
  const statsBridge = new StatsBridge(storage);
  const ratingsStore = new RatingsStore(storage);
  const bookmarksStore = new BookmarksStore(storage);
  const smartSkipStore = new SmartSkipStore(storage);
  const prefsStore = new DiscoveryPrefsStore(storage);

  const prefs = prefsStore.readState();
  const smartSkipState = smartSkipStore.readState();
  const statsSummary = statsBridge.readSummary();
  const ratings = ratingsStore.all();
  const bookmarks = bookmarksStore.all();
  let cachedPlaylists = [];
  try {
    const rawPl = storage?.get?.("@suite/playlist-index-v1");
    if (Array.isArray(rawPl?.playlists)) cachedPlaylists = rawPl.playlists;
  } catch {}

  const hydrated = statsBridge.hydrateTracks(tracks, ratingsStore);
  const collections = buildLocalCollections({
    pool: hydrated,
    statsSummary,
    ratings,
    bookmarks,
    smartSkipState,
    prefs,
    nowMs,
  });
  const counts = Object.fromEntries(
    LOCAL_COLLECTION_IDS.map((id) => [id, (collections[id] || []).length]),
  );

  if (view === "radio") {
    const diag = recommendLocalWithDiagnostics({
      pool: hydrated,
      seedTracks,
      statsSummary,
      ratings,
      playlists: cachedPlaylists,
      smartSkipState,
      prefs,
      seed,
      nowMs,
      limit: limit ?? Math.max(1, hydrated.length || 50),
      maxPerArtist: maxPerArtist ?? prefs.maxPerArtist,
    });
    return {
      view,
      tracks: diag.recommendations.map((r) => r.track),
      diagnostics: diag,
      counts,
      prefs,
    };
  }

  if (LOCAL_COLLECTION_IDS.includes(view)) {
    return {
      view,
      tracks: collections[view] || [],
      diagnostics: null,
      counts,
      prefs,
    };
  }

  const hasActiveFilters =
    prefs.explicitFilter !== "off" ||
    Object.keys(prefs.excludedVersionPresets || {}).length > 0 ||
    Object.keys(prefs.excludedArtists || {}).length > 0;

  return {
    view: "all",
    tracks: hasActiveFilters
      ? hydrated.filter((t) => matchesDiscoveryFilters(t, prefs, smartSkipState).allowed)
      : hydrated,
    diagnostics: null,
    counts,
    prefs,
  };
}

