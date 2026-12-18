import { clean } from "./model.mjs";
import { classifyRecordingVariant } from "./recording-variants.mjs";
import { extractTrackArtists } from "./smart-skip.mjs";

const SONGLINK_CACHE_NS = "@suite/songlink-cache-v1";
const SONGLINK_LRU_KEY = "@suite/songlink-lru-v1";
const TRACK_URI_RE = /^spotify:track:([A-Za-z0-9]{22})$/;
const SONGLINK_TTL_MS = 7 * 86400000;
const MIN_RETRY_AFTER_MS = 1000;
const MAX_RETRY_AFTER_MS = 300000;
const DEFAULT_RETRY_AFTER_MS = 30000;

let songlinkCooldownUntilMs = 0;

export function resetUniversalLinksCooldownForTest() {
  songlinkCooldownUntilMs = 0;
}

const PLATFORM_LABELS = [
  ["youtubeMusic", "YouTube Music"],
  ["youtube", "YouTube"],
  ["appleMusic", "Apple Music"],
  ["tidal", "TIDAL"],
  ["deezer", "Deezer"],
  ["soundcloud", "SoundCloud"],
  ["amazonMusic", "Amazon Music"],
];

export function spotifyTrackUrl(uriOrUrl) {
  const raw = String(uriOrUrl || "").trim();
  const match = TRACK_URI_RE.exec(raw);
  if (match) return `https://open.spotify.com/track/${match[1]}`;
  try {
    const parsed = new URL(raw);
    if (parsed.protocol === "https:" && !parsed.username && !parsed.password &&
        /^(?:open|play)\.spotify\.com$/i.test(parsed.hostname)) {
      const parts = parsed.pathname.split("/").filter(Boolean);
      if (parts[0]?.startsWith("intl-")) parts.shift();
      if (parts[0] === "track" && /^[A-Za-z0-9]{22}$/.test(parts[1] || "")) {
        return `https://open.spotify.com/track/${parts[1]}`;
      }
    }
  } catch {
    // Ignore malformed URLs.
  }
  return "";
}

export function songlinkApiUrl(spotifyUrl) {
  const cleanUrl = spotifyTrackUrl(spotifyUrl);
  if (!cleanUrl) return "";
  return `https://api.song.link/v1-alpha.1/links?url=${encodeURIComponent(cleanUrl)}&userCountry=US`;
}

// Use the documented public embed, which accepts a canonical Spotify URI.
// On the odesli.co host, /s/<id> can resolve to an unrelated custom page.
export function songlinkPageUrl(trackUriOrUrl) {
  const cleanUrl = spotifyTrackUrl(trackUriOrUrl);
  if (!cleanUrl) return "";
  const uri = `spotify:track:${cleanUrl.split("/").at(-1)}`;
  return `https://odesli.co/embed?url=${encodeURIComponent(uri)}`;
}

export function sanitizeExternalUrl(raw) {
  const trimmed = String(raw || "").trim();
  if (!trimmed || trimmed.length > 2048 || /[\u0000-\u001f\u007f]/.test(trimmed)) {
    return "";
  }
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" || parsed.username || parsed.password) {
      return "";
    }
    return parsed.toString();
  } catch {
    return "";
  }
}

function parseRetryAfterHeaderMs(raw, nowMs) {
  const trimmed = String(raw || "").trim();
  if (!trimmed) return DEFAULT_RETRY_AFTER_MS;
  if (/^\d+$/.test(trimmed)) {
    if (trimmed.length > 6) return MAX_RETRY_AFTER_MS;
    const seconds = Number.parseInt(trimmed, 10);
    if (!Number.isFinite(seconds) || seconds <= 0) return MIN_RETRY_AFTER_MS;
    return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, seconds * 1000));
  }
  if (/^[+-]\d+$/.test(trimmed)) return DEFAULT_RETRY_AFTER_MS;
  const parsedEpoch = Date.parse(trimmed);
  if (Number.isFinite(parsedEpoch)) {
    const delta = parsedEpoch - nowMs;
    return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, delta));
  }
  return DEFAULT_RETRY_AFTER_MS;
}

function inspectEntityMatch(entity, sourceTrack) {
  if (!entity || typeof entity !== "object") {
    return { matchedTitle: "", matchedArtist: "", matchStatus: "unverified", warnings: [] };
  }
  const matchedTitle = typeof entity.title === "string" ? entity.title.trim() : "";
  const matchedArtist = typeof entity.artistName === "string" ? entity.artistName.trim() : "";
  if (!sourceTrack || !matchedTitle || !matchedArtist ||
      !String(sourceTrack.title || sourceTrack.name || "").trim() ||
      !extractTrackArtists(sourceTrack).some((name) => clean(name))) {
    return { matchedTitle, matchedArtist, matchStatus: "unverified", warnings: [] };
  }
  const warnings = [];
  const srcVariant = classifyRecordingVariant(sourceTrack);
  const candVariant = classifyRecordingVariant({ title: matchedTitle, artist: matchedArtist });
  const srcBase = clean(srcVariant.baseTitle || sourceTrack.title || sourceTrack.name || "");
  const candBase = clean(candVariant.baseTitle || matchedTitle);
  if (srcBase && candBase && srcBase !== candBase) {
    warnings.push(`Matched title differs ("${matchedTitle}")`);
  }
  if (
    srcVariant.primaryKind !== candVariant.primaryKind ||
    (srcVariant.remasterYear != null &&
      candVariant.remasterYear != null &&
      srcVariant.remasterYear !== candVariant.remasterYear)
  ) {
    warnings.push(`Variant differs (${candVariant.badges[0]} vs ${srcVariant.badges[0]})`);
  }
  const srcArtists = new Set(extractTrackArtists(sourceTrack).map(clean).filter(Boolean));
  if (srcArtists.size && matchedArtist) {
    const candParts = matchedArtist.split(/[,&]/).map(clean).filter(Boolean);
    if (!candParts.some((p) => srcArtists.has(p)) && !srcArtists.has(clean(matchedArtist))) {
      warnings.push(`Artist differs ("${matchedArtist}")`);
    }
  }
  return {
    matchedTitle,
    matchedArtist,
    matchStatus: warnings.length ? "ambiguous" : "metadata_match",
    warnings,
  };
}

export function extractPlatformLinks(payload, sourceTrack = null) {
  if (!payload || typeof payload !== "object") {
    return { pageUrl: "", platforms: [] };
  }
  const pageUrl = sanitizeExternalUrl(payload.pageUrl);
  const byPlatform = payload.linksByPlatform || {};
  const entities = payload.entitiesByUniqueId && typeof payload.entitiesByUniqueId === "object"
    ? payload.entitiesByUniqueId
    : {};
  const platforms = [];
  for (const [key, label] of PLATFORM_LABELS) {
    const item = byPlatform?.[key];
    const url = sanitizeExternalUrl(item?.url);
    if (url) {
      const hasEntity =
        typeof item?.entityUniqueId === "string" &&
        Object.prototype.hasOwnProperty.call(entities, item.entityUniqueId);
      const entity = hasEntity ? entities[item.entityUniqueId] : null;
      const evaluation = entity
        ? inspectEntityMatch(entity, sourceTrack)
        : { matchedTitle: "", matchedArtist: "", matchStatus: "unverified", warnings: [] };
      platforms.push({
        id: key,
        label,
        url,
        ...evaluation,
      });
    }
  }
  return { pageUrl, platforms };
}

function readLruCached(storage, trackUri, legacyKey, nowMs) {
  try {
    const rawLru = storage?.get?.(SONGLINK_LRU_KEY);
    if (
      rawLru &&
      typeof rawLru === "object" &&
      rawLru.entries &&
      typeof rawLru.entries === "object" &&
      Object.prototype.hasOwnProperty.call(rawLru.entries, trackUri)
    ) {
      const entry = rawLru.entries[trackUri];
      const savedAt = Number(entry?.savedAt || 0);
      if (entry?.data && nowMs - savedAt < SONGLINK_TTL_MS) {
        return { data: entry.data, savedAt };
      }
    }
    const legacy = storage?.get?.(legacyKey);
    const legacySavedAt = Number(legacy?.savedAt || 0);
    if (legacy?.data && nowMs - legacySavedAt < SONGLINK_TTL_MS) {
      return { data: legacy.data, savedAt: legacySavedAt };
    }
  } catch {
    // Cache read error should not block live fetch.
  }
  return null;
}

function writeLruCached(storage, trackUri, data, savedAt, maxEntries) {
  if (!storage?.set) return;
  try {
    const rawLru = storage?.get?.(SONGLINK_LRU_KEY);
    const entries = rawLru && typeof rawLru === "object" && rawLru.entries && typeof rawLru.entries === "object"
      ? { ...rawLru.entries }
      : {};
    delete entries[trackUri];
    entries[trackUri] = { savedAt, data };
    const keys = Object.keys(entries);
    while (keys.length > Math.max(1, maxEntries)) {
      const oldest = keys.shift();
      if (oldest) delete entries[oldest];
    }
    storage.set(SONGLINK_LRU_KEY, { version: 1, entries });
  } catch {
    // Non-fatal cache write failure.
  }
}

function reevaluateCachedPlatforms(platforms, sourceTrack) {
  if (!Array.isArray(platforms)) return [];
  if (!sourceTrack) return platforms;
  return platforms.map((plat) => {
    if (!plat?.matchedTitle && !plat?.matchedArtist) {
      return { ...plat, matchStatus: "unverified", warnings: [] };
    }
    const evaluation = inspectEntityMatch(
      { title: plat.matchedTitle, artistName: plat.matchedArtist },
      sourceTrack,
    );
    return { ...plat, ...evaluation };
  });
}

/**
 * @param {string} trackUriOrUrl
 * @param {any} [storage]
 * @param {any} [fetchImpl]
 * @param {{ sourceTrack?: any, job?: any, forceRefresh?: boolean, nowMs?: number, clock?: () => number, maxCacheEntries?: number }} [options]
 */
export async function fetchUniversalLinks(
  trackUriOrUrl,
  storage = null,
  fetchImpl = null,
  options = {},
) {
  const {
    sourceTrack = null,
    job = null,
    forceRefresh = false,
    nowMs = options?.clock?.() ?? Date.now(),
    clock = options?.nowMs === undefined ? Date.now : () => nowMs,
    maxCacheEntries = 200,
  } = options || {};
  if (job?.cancelled) {
    throw new Error("Operation cancelled.");
  }
  const canonicalUrl = spotifyTrackUrl(trackUriOrUrl);
  if (!canonicalUrl) {
    throw new Error("A valid Spotify track link or URI is required.");
  }
  const trackId = canonicalUrl.split("/").at(-1);
  const trackUri = `spotify:track:${trackId}`;
  const legacyKey = `${SONGLINK_CACHE_NS}:${canonicalUrl}`;

  if (!forceRefresh) {
    const cached = readLruCached(storage, trackUri, legacyKey, nowMs);
    if (cached?.data) {
      const safeData = {
        pageUrl: sanitizeExternalUrl(cached.data.pageUrl),
        platforms: Array.isArray(cached.data.platforms)
          ? cached.data.platforms.flatMap((platform) => {
              const label = PLATFORM_LABELS.find(([id]) => id === platform?.id)?.[1];
              const url = sanitizeExternalUrl(platform?.url);
              return label && url ? [{
                id: platform.id, label, url,
                matchedTitle: typeof platform.matchedTitle === "string" ? platform.matchedTitle : "",
                matchedArtist: typeof platform.matchedArtist === "string" ? platform.matchedArtist : "",
                matchStatus: "unverified", warnings: [],
              }] : [];
            })
          : [],
      };
      if (safeData.pageUrl || safeData.platforms.length) {
        writeLruCached(storage, trackUri, safeData, cached.savedAt || nowMs, maxCacheEntries);
        try { storage?.remove?.(legacyKey); } catch {}
        return {
          ...safeData,
          ...(fetchImpl === null ? { pageUrl: songlinkPageUrl(trackUri), publicPageOnly: true } : {}),
          platforms: reevaluateCachedPlatforms(safeData.platforms, sourceTrack),
          fromCache: true,
        };
      }
    }
  }

  // The public API was retired in 2026. A caller selecting the public page
  // route must never contact that endpoint or cache an unverified match.
  if (fetchImpl === null) {
    return { pageUrl: songlinkPageUrl(trackUri), platforms: [], fromCache: false, publicPageOnly: true };
  }

  if (songlinkCooldownUntilMs > nowMs) {
    const waitSec = Math.max(1, Math.ceil((songlinkCooldownUntilMs - nowMs) / 1000));
    const err = new Error(`Song.link rate limited; wait ${waitSec}s before retrying.`);
    err.status = 429;
    throw err;
  }

  if (typeof fetchImpl !== "function") {
    throw new Error("Network fetch is unavailable in this environment.");
  }
  if (job?.cancelled) {
    throw new Error("Operation cancelled.");
  }

  const endpoint = songlinkApiUrl(canonicalUrl);
  const response = await fetchImpl(endpoint, {
    headers: { Accept: "application/json" },
    redirect: "error",
  });
  if (response?.status === 429) {
    const responseMs = clock();
    const waitMs = parseRetryAfterHeaderMs(response.headers?.get?.("retry-after"), responseMs);
    songlinkCooldownUntilMs = Math.max(songlinkCooldownUntilMs, responseMs + waitMs);
    if (job?.cancelled) throw new Error("Operation cancelled.");
    const err = new Error(`Song.link rate limited (HTTP 429). Retry after ${Math.ceil(waitMs / 1000)}s.`);
    err.status = 429;
    throw err;
  }
  if (job?.cancelled) throw new Error("Operation cancelled.");
  if (!response?.ok) {
    throw new Error(`Song.link returned HTTP ${response?.status || "error"}`);
  }
  const payload = await response.json();
  if (job?.cancelled) {
    throw new Error("Operation cancelled.");
  }
  const extracted = extractPlatformLinks(payload, sourceTrack);
  if (!extracted.pageUrl && !extracted.platforms.length) {
    throw new Error("Song.link returned no cross-platform matches.");
  }

  writeLruCached(storage, trackUri, extracted, clock(), maxCacheEntries);
  return { ...extracted, fromCache: false };
}

export function youtubeVideoSearchUrl(track) {
  const title = String(track?.title || track?.name || "").trim();
  const artist = extractTrackArtists(track)[0] || "";
  const query = [title, artist, "official music video"]
    .filter(Boolean)
    .join(" ")
    .trim();
  return query
    ? `https://www.youtube.com/results?search_query=${encodeURIComponent(query)}`
    : "https://www.youtube.com/";
}
