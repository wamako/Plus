import { clean } from "./model.mjs";
import { RequestError } from "./net.mjs";
import { sanitizeExternalUrl } from "./links-media.mjs";
import { extractSpotifyArtistId, releaseArtUrls } from "./musicbrainz.mjs";

export const WATCHLIST_STORAGE_KEY = "@suite/release-watchlist-v1";
export const MAX_WATCHLIST_ARTISTS = 100;
export const FRESH_RELEASES_TTL_MS = 6 * 3600 * 1000;
export const LISTENBRAINZ_USER_AGENT = "SpotifyPlusLocalExtensions/0.3.4 (https://github.com/wamako/Plus)";

const MBID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const MIN_COOLDOWN_MS = 1000;
const MAX_COOLDOWN_MS = 300000;
const DEFAULT_COOLDOWN_MS = 30000;

const defaultRateLimitState = { cooldownUntilMs: 0 };

export function resetFreshReleasesCooldownForTest() {
  defaultRateLimitState.cooldownUntilMs = 0;
}

function normalizeMbid(raw) {
  const value = String(raw || "").trim().toLowerCase();
  return MBID_RE.test(value) ? value : "";
}

function buildEntryKey({ artistName, spotifyArtistId, artistMbid }) {
  if (spotifyArtistId) return `sp:${spotifyArtistId}`;
  if (artistMbid) return `mbid:${artistMbid}`;
  return `name:${clean(artistName)}`;
}

function normalizeWatchlistEntry(raw) {
  if (!raw || typeof raw !== "object") return null;
  const artistName = typeof raw.artistName === "string" ? raw.artistName.trim().slice(0, 200) : "";
  const spotifyArtistId = extractSpotifyArtistId(raw.spotifyArtistId || raw.spotifyArtistUri || "");
  const artistMbid = normalizeMbid(raw.artistMbid);
  if (!artistName && !spotifyArtistId && !artistMbid) return null;
  const key = buildEntryKey({ artistName, spotifyArtistId, artistMbid });
  const addedAt = Number.isFinite(Number(raw.addedAt)) && Number(raw.addedAt) > 0
    ? Number(raw.addedAt)
    : 0;
  return {
    key,
    artistName: artistName || spotifyArtistId || artistMbid,
    spotifyArtistId,
    artistMbid,
    addedAt,
  };
}

export class WatchlistStore {
  constructor(storage) {
    this.storage = storage;
  }

  readState() {
    try {
      const raw = this.storage?.get?.(WATCHLIST_STORAGE_KEY);
      if (!raw || typeof raw !== "object" || !Array.isArray(raw.artists)) {
        return { version: 1, artists: [] };
      }
      const seen = new Set();
      const artists = [];
      for (const item of raw.artists) {
        const entry = normalizeWatchlistEntry(item);
        if (!entry || seen.has(entry.key)) continue;
        seen.add(entry.key);
        artists.push(entry);
        if (artists.length >= MAX_WATCHLIST_ARTISTS) break;
      }
      return { version: 1, artists };
    } catch {
      return { version: 1, artists: [] };
    }
  }

  _writeState(artists) {
    const out = {
      version: 1,
      artists: artists.slice(0, MAX_WATCHLIST_ARTISTS),
    };
    this.storage?.set?.(WATCHLIST_STORAGE_KEY, out);
    return out;
  }

  list() {
    return this.readState().artists;
  }

  find(query) {
    const artists = this.readState().artists;
    if (typeof query === "string") {
      const trimmed = query.trim();
      if (!trimmed) return null;
      const spId = extractSpotifyArtistId(trimmed);
      const mbid = normalizeMbid(trimmed);
      const normName = clean(trimmed);
      return artists.find(
        (a) =>
          a.key === trimmed ||
          (spId && a.spotifyArtistId === spId) ||
          (mbid && a.artistMbid === mbid) ||
          (normName && clean(a.artistName) === normName),
      ) || null;
    }
    if (query && typeof query === "object") {
      const spId = extractSpotifyArtistId(query.spotifyArtistId || query.spotifyArtistUri || "");
      const mbid = normalizeMbid(query.artistMbid);
      const normName = clean(query.artistName || "");
      return artists.find(
        (a) =>
          (spId && a.spotifyArtistId === spId) ||
          (mbid && a.artistMbid === mbid) ||
          (normName && clean(a.artistName) === normName),
      ) || null;
    }
    return null;
  }

  has(query) {
    return Boolean(this.find(query));
  }

  /**
   * @param {{ artistName?: string, spotifyArtistId?: string, artistMbid?: string }} [input]
   * @param {number} [nowMs]
   * @returns {{ key: string, artistName: string, spotifyArtistId: string, artistMbid: string, addedAt: number }}
   */
  add({ artistName = "", spotifyArtistId = "", artistMbid = "" } = {}, nowMs = Date.now()) {
    const entry = normalizeWatchlistEntry({
      artistName,
      spotifyArtistId,
      artistMbid,
      addedAt: nowMs,
    });
    if (!entry) {
      throw new Error("Enter an artist name or verified identifier to watch.");
    }
    const state = this.readState();
    const existingIdx = state.artists.findIndex(
      (a) =>
        a.key === entry.key ||
        (entry.spotifyArtistId && a.spotifyArtistId === entry.spotifyArtistId) ||
        (entry.artistMbid && a.artistMbid === entry.artistMbid) ||
        (clean(entry.artistName) && clean(a.artistName) === clean(entry.artistName)),
    );
    if (existingIdx >= 0) {
      const prev = state.artists[existingIdx];
      const merged = normalizeWatchlistEntry({
        artistName: entry.artistName || prev.artistName,
        spotifyArtistId: entry.spotifyArtistId || prev.spotifyArtistId,
        artistMbid: entry.artistMbid || prev.artistMbid,
        addedAt: prev.addedAt || nowMs,
      }) || entry;
      const next = [...state.artists];
      next[existingIdx] = merged;
      this._writeState(next);
      return merged;
    }
    if (state.artists.length >= MAX_WATCHLIST_ARTISTS) {
      throw new Error(`Watchlist is full (max ${MAX_WATCHLIST_ARTISTS} artists).`);
    }
    const next = [...state.artists, entry];
    this._writeState(next);
    return entry;
  }

  remove(keyOrQuery) {
    const state = this.readState();
    const target = this.find(keyOrQuery);
    if (!target) return false;
    const next = state.artists.filter((a) => a.key !== target.key);
    this._writeState(next);
    return true;
  }

  exportJson() {
    return JSON.stringify(this.readState(), null, 2);
  }

  clear() {
    this._writeState([]);
  }
}

function parseHeaderSecondsMs(raw) {
  const trimmed = String(raw || "").trim();
  if (!trimmed || !/^\d+$/.test(trimmed)) return 0;
  const sec = Number.parseInt(trimmed, 10);
  if (!Number.isFinite(sec) || sec <= 0) return MIN_COOLDOWN_MS;
  return Math.min(MAX_COOLDOWN_MS, Math.max(MIN_COOLDOWN_MS, sec * 1000));
}

function normalizeFreshRelease(raw) {
  if (!raw || typeof raw !== "object") return null;
  const releaseName = typeof raw.release_name === "string"
    ? raw.release_name.trim()
    : typeof raw.releaseName === "string"
      ? raw.releaseName.trim()
      : "";
  const artistCreditName = typeof raw.artist_credit_name === "string"
    ? raw.artist_credit_name.trim()
    : typeof raw.artistCreditName === "string"
      ? raw.artistCreditName.trim()
      : "";
  if (!releaseName) return null;

  const rawArtistMbids = Array.isArray(raw.artist_mbids)
    ? raw.artist_mbids
    : Array.isArray(raw.artistMbids)
      ? raw.artistMbids
      : [];
  const artistMbids = [];
  for (const id of rawArtistMbids) {
    const cleanId = normalizeMbid(id);
    if (cleanId && !artistMbids.includes(cleanId)) artistMbids.push(cleanId);
  }

  const releaseMbid = normalizeMbid(raw.release_mbid || raw.releaseMbid);
  const releaseGroupMbid = normalizeMbid(raw.release_group_mbid || raw.releaseGroupMbid);
  const rawDate = String(raw.release_date || raw.releaseDate || "").trim();
  const releaseDate = DATE_RE.test(rawDate) ? rawDate : "";
  const releaseGroupPrimaryType = typeof raw.release_group_primary_type === "string"
    ? raw.release_group_primary_type.trim()
    : typeof raw.releaseGroupPrimaryType === "string"
      ? raw.releaseGroupPrimaryType.trim()
      : "";

  const musicbrainzUrl = releaseGroupMbid
    ? sanitizeExternalUrl(`https://musicbrainz.org/release-group/${releaseGroupMbid}`)
    : releaseMbid
      ? sanitizeExternalUrl(`https://musicbrainz.org/release/${releaseMbid}`)
      : "";
  const listenbrainzUrl = releaseGroupMbid
    ? sanitizeExternalUrl(`https://listenbrainz.org/album/${releaseGroupMbid}`)
    : artistMbids[0]
      ? sanitizeExternalUrl(`https://listenbrainz.org/artist/${artistMbids[0]}`)
      : "";
  const art = releaseMbid ? releaseArtUrls(releaseMbid) : null;

  return {
    releaseName,
    artistCreditName,
    artistMbids,
    releaseMbid,
    releaseGroupMbid,
    releaseDate,
    releaseGroupPrimaryType,
    musicbrainzUrl,
    listenbrainzUrl,
    openUrl: listenbrainzUrl || musicbrainzUrl,
    coverArtUrl: art?.front1200 || "",
  };
}

/**
 * @param {{ days?: number, releaseDate?: string | null }} [params]
 * @param {any} [request]
 * @param {any} [cache]
 * @param {any} [job]
 * @param {any} [options]
 */
export async function fetchFreshReleases(
  { days = 14, releaseDate = null } = {},
  request,
  cache = null,
  job = {},
  options = {},
) {
  if (job?.cancelled) throw new Error("Operation cancelled.");
  const clock = options?.clock && typeof options.clock.now === "function"
    ? options.clock
    : { now: Date.now };
  const rateState = options?.rateLimitState || defaultRateLimitState;
  const nowMs = clock.now();

  const clampedDays = Math.min(30, Math.max(1, Math.round(Number(days) || 14)));
  const cleanDate = releaseDate && DATE_RE.test(String(releaseDate).trim())
    ? String(releaseDate).trim()
    : "";
  const windowKey = cleanDate || new Date(nowMs).toISOString().slice(0, 10);
  const cacheKey = `listenbrainz-fresh-releases:${windowKey}:${clampedDays}`;

  if (!options?.forceRefresh && cache?.get) {
    const cached = cache.get(cacheKey, nowMs);
    if (
      cached &&
      Array.isArray(cached.releases) &&
      (!Number.isFinite(cached.expiresAt) || cached.expiresAt > nowMs)
    ) {
      return { ...cached, fromCache: true };
    }
  }

  if (nowMs < (rateState.cooldownUntilMs || 0)) {
    const waitSec = Math.max(1, Math.ceil((rateState.cooldownUntilMs - nowMs) / 1000));
    throw new RequestError(`ListenBrainz rate limit: wait ${waitSec}s before retrying.`, 429);
  }

  if (typeof request !== "function") {
    throw new Error("Network request client is unavailable.");
  }

  const params = new URLSearchParams({
    days: String(clampedDays),
    sort: "release_date",
    past: "true",
    future: "false",
  });
  if (cleanDate) params.set("release_date", cleanDate);

  let rateRemaining = null;
  let rateResetMs = 0;
  let retryAfterMs = 0;
  const onHeaders = (headers) => {
    if (!headers || typeof headers.get !== "function") return;
    const remRaw = headers.get("x-ratelimit-remaining");
    if (remRaw != null && String(remRaw).trim() !== "") {
      const parsed = Number.parseInt(String(remRaw).trim(), 10);
      if (Number.isFinite(parsed)) rateRemaining = parsed;
    }
    const resetMs = parseHeaderSecondsMs(headers.get("x-ratelimit-reset-in"));
    if (resetMs) rateResetMs = resetMs;
    const raMs = parseHeaderSecondsMs(headers.get("retry-after"));
    if (raMs) retryAfterMs = raMs;
  };

  let data;
  try {
    data = await request(
      `https://api.listenbrainz.org/1/explore/fresh-releases/?${params.toString()}`,
      {
        headers: {
          Accept: "application/json",
          "User-Agent": LISTENBRAINZ_USER_AGENT,
        },
        onHeaders,
      },
    );
  } catch (error) {
    if (job?.cancelled) throw new Error("Operation cancelled.");
    if (Number(error?.status) === 429) {
      const waitMs = retryAfterMs || rateResetMs || DEFAULT_COOLDOWN_MS;
      rateState.cooldownUntilMs = Math.max(rateState.cooldownUntilMs || 0, clock.now() + waitMs);
    }
    throw error;
  }

  if (rateRemaining !== null && rateRemaining <= 0) {
    const waitMs = rateResetMs || retryAfterMs || DEFAULT_COOLDOWN_MS;
    rateState.cooldownUntilMs = Math.max(rateState.cooldownUntilMs || 0, clock.now() + waitMs);
  }

  if (job?.cancelled) throw new Error("Operation cancelled.");

  if (!data || typeof data !== "object" || !data.payload || !Array.isArray(data.payload.releases)) {
    throw new RequestError("ListenBrainz returned an invalid fresh-releases response.");
  }

  const releases = data.payload.releases.map(normalizeFreshRelease).filter(Boolean);
  const fetchedAt = clock.now();
  const result = {
    releases,
    windowDate: windowKey,
    days: clampedDays,
    fetchedAt,
    expiresAt: fetchedAt + FRESH_RELEASES_TTL_MS,
    totalCount: Number.isFinite(Number(data.payload.total_count))
      ? Number(data.payload.total_count)
      : releases.length,
  };

  if (cache?.set) {
    try {
      cache.set(cacheKey, result, FRESH_RELEASES_TTL_MS);
      cache.save?.();
    } catch {}
  }

  return { ...result, fromCache: false };
}

export function matchWatchlistReleases(watchlist, freshReleases) {
  const entries = Array.isArray(watchlist) ? watchlist : [];
  const releases = Array.isArray(freshReleases) ? freshReleases : [];
  if (!entries.length || !releases.length) return [];

  const byMbid = new Map();
  const byName = new Map();
  for (const entry of entries) {
    const mbid = normalizeMbid(entry?.artistMbid);
    if (mbid && !byMbid.has(mbid)) byMbid.set(mbid, entry);
    const norm = clean(entry?.artistName || "");
    if (norm && !byName.has(norm)) byName.set(norm, entry);
  }

  const matchedMap = new Map();
  for (const raw of releases) {
    const normalized = normalizeFreshRelease(raw);
    if (!normalized) continue;
    const rel = {
      ...normalized,
      listenbrainzUrl: sanitizeExternalUrl(raw?.listenbrainzUrl || normalized.listenbrainzUrl || ""),
      musicbrainzUrl: sanitizeExternalUrl(raw?.musicbrainzUrl || normalized.musicbrainzUrl || ""),
      coverArtUrl: sanitizeExternalUrl(raw?.coverArtUrl || normalized.coverArtUrl || ""),
    };

    let matchEntry = null;
    let matchConfidence = "";
    for (const mbid of Array.isArray(rel.artistMbids) ? rel.artistMbids : []) {
      const cleanId = normalizeMbid(mbid);
      if (cleanId && byMbid.has(cleanId)) {
        matchEntry = byMbid.get(cleanId);
        matchConfidence = "mbid";
        break;
      }
    }
    if (!matchEntry) {
      const relArtistNorm = clean(rel.artistCreditName || "");
      if (relArtistNorm && byName.has(relArtistNorm)) {
        matchEntry = byName.get(relArtistNorm);
        matchConfidence = "exact_name";
      }
    }
    if (!matchEntry) continue;

    const dedupKey = rel.releaseGroupMbid || rel.releaseMbid ||
      `${clean(rel.artistCreditName)}::${clean(rel.releaseName)}::${rel.releaseDate}`;
    const existing = matchedMap.get(dedupKey);
    if (existing && (existing.matchConfidence === "mbid" || matchConfidence !== "mbid")) {
      continue;
    }

    const listenbrainzUrl = sanitizeExternalUrl(rel.listenbrainzUrl || "");
    const musicbrainzUrl = sanitizeExternalUrl(rel.musicbrainzUrl || "");
    matchedMap.set(dedupKey, {
      ...rel,
      listenbrainzUrl,
      musicbrainzUrl,
      openUrl: listenbrainzUrl || musicbrainzUrl,
      coverArtUrl: sanitizeExternalUrl(rel.coverArtUrl || ""),
      matchedArtist: matchEntry.artistName || rel.artistCreditName,
      matchedKey: matchEntry.key || "",
      matchConfidence,
    });
  }

  return Array.from(matchedMap.values()).sort((a, b) => {
    const dateA = a.releaseDate || "";
    const dateB = b.releaseDate || "";
    if (dateA !== dateB) return dateB.localeCompare(dateA);
    if (a.matchConfidence !== b.matchConfidence) {
      return a.matchConfidence === "mbid" ? -1 : 1;
    }
    return String(a.releaseName || "").localeCompare(String(b.releaseName || ""));
  });
}
