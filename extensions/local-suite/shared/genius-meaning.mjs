import { clean } from "./model.mjs";
import { classifyRecordingVariant } from "./recording-variants.mjs";
import { extractTrackArtists } from "./smart-skip.mjs";

export const GENIUS_API_BASE = "https://api.genius.com";
export const GENIUS_WEB_BASE = "https://genius.com";
export const COMMUNITY_ANNOTATIONS_LABEL = "Community annotations";
export const GENIUS_ATTRIBUTION = "Source: Genius · Community annotations";

const ALLOWED_GENIUS_HOSTS = ["api.genius.com", "genius.com"];
const MAX_LRU_ENTRIES = 64;
const DEFAULT_CACHE_TTL_MS = 30 * 60 * 1000; // 30 minutes
const DEFAULT_TIMEOUT_MS = 12000;
const MIN_RETRY_AFTER_MS = 1000;
const MAX_RETRY_AFTER_MS = 300000;
const DEFAULT_RATE_LIMIT_COOLDOWN_MS = 30000;
const DEFAULT_TRANSIENT_COOLDOWN_MS = 15000;
const MIN_MATCH_CONFIDENCE = 0.85;
const AMBIGUITY_MARGIN = 0.05;
const NEGATIVE_VOTE_CUTOFF = -2;
const DEFAULT_MAX_ANNOTATIONS = 10;

const COVER_OR_TRIBUTE_RE =
  /\b(cover|tribute|karaoke|originally\s+performed\s+by|made\s+famous\s+by|in\s+the\s+style\s+of|parody|lullaby\s+version|8-?bit|chipmunk)\b/i;
const META_GENIUS_ARTIST_RE =
  /^genius(?:\s+(?:english\s+translations|romanizations|traducciones|traductions|ubersetzungen|turkce\s+ceviri|polskie\s+tlumaczenia|brasil|korea|japan|users|lists|community))?$/i;
const FEAT_SEGMENT_RE =
  /\s*(?:\((?:feat\.?|ft\.?|featuring)\s+[^)]+\)|\[(?:feat\.?|ft\.?|featuring)\s+[^\]]+\]|\b(?:feat\.?|ft\.?|featuring)\s+.+)$/i;
const PUNCT_STRIP_RE = /['’`´"“”.,!?/:;()[\]{}·•\-–—_~]+/g;

// Bounded in-memory LRU cache (strictly <= 64 entries)
const meaningLruCache = new Map();

// Per-session cooldown state for 429 and transient errors
let sessionCooldownUntilMs = 0;
let sessionCooldownReason = "";

export function clearGeniusCacheForTest() {
  meaningLruCache.clear();
}

export function resetGeniusSessionStateForTest() {
  meaningLruCache.clear();
  sessionCooldownUntilMs = 0;
  sessionCooldownReason = "";
}

export function getGeniusCacheSize() {
  return meaningLruCache.size;
}

function clampCacheMax(raw) {
  const n = Math.floor(Number(raw));
  if (!Number.isFinite(n) || n <= 0) return MAX_LRU_ENTRIES;
  return Math.min(MAX_LRU_ENTRIES, Math.max(1, n));
}

function clonePlainValue(value) {
  if (value == null || typeof value !== "object") return value;
  return JSON.parse(JSON.stringify(value));
}

export function redactGeniusErrorText(raw) {
  const text = String(raw || "").trim();
  if (!text) return "";
  return text
    .replace(/\b(Bearer\s+)[A-Za-z0-9._~+/-]+=*/gi, "$1[REDACTED]")
    .replace(/\b((?:genius[_-]?)?(?:client[_-]?)?(?:access[_-]?)?token\s*[:=]\s*)[^\s,;}"&]+/gi, "$1[REDACTED]");
}

function getCachedValue(key, nowMs) {
  if (!meaningLruCache.has(key)) return null;
  const entry = meaningLruCache.get(key);
  if (!entry || entry.expiresAt <= nowMs) {
    meaningLruCache.delete(key);
    return null;
  }
  // Refresh recency for LRU ordering
  meaningLruCache.delete(key);
  meaningLruCache.set(key, entry);
  return clonePlainValue(entry.value);
}

function setCachedValue(key, value, nowMs, ttlMs = DEFAULT_CACHE_TTL_MS, maxEntries = MAX_LRU_ENTRIES) {
  const limit = clampCacheMax(maxEntries);
  if (meaningLruCache.has(key)) {
    meaningLruCache.delete(key);
  }
  meaningLruCache.set(key, {
    value: clonePlainValue(value),
    expiresAt: nowMs + Math.max(1000, Number(ttlMs) || DEFAULT_CACHE_TTL_MS),
  });
  while (meaningLruCache.size > limit) {
    const oldestKey = meaningLruCache.keys().next().value;
    if (oldestKey === undefined) break;
    meaningLruCache.delete(oldestKey);
  }
}

function sanitizeGeniusUrl(raw) {
  const trimmed = String(raw || "").trim();
  if (!trimmed || trimmed.length > 1024 || /[\u0000-\u001f\u007f]/.test(trimmed)) {
    return "";
  }
  try {
    const parsed = new URL(trimmed);
    if (
      parsed.protocol !== "https:" ||
      parsed.username ||
      parsed.password ||
      !ALLOWED_GENIUS_HOSTS.includes(parsed.hostname.toLowerCase())
    ) {
      return "";
    }
    return parsed.toString();
  } catch {
    return "";
  }
}

function assertAllowedGeniusRequestUrl(raw) {
  const safe = sanitizeGeniusUrl(raw);
  if (!safe) {
    throw new Error("Genius request URL is not allowed.");
  }
  return safe;
}

function normalizeTitleText(raw) {
  return clean(String(raw || ""))
    .replace(PUNCT_STRIP_RE, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function stripFeaturing(raw) {
  return String(raw || "").replace(FEAT_SEGMENT_RE, "").trim();
}

function normalizeArtistText(raw) {
  return clean(String(raw || ""))
    .replace(PUNCT_STRIP_RE, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function stripLeadingThe(normalized) {
  return normalized.replace(/^the\s+/, "").trim();
}

function getPrimaryTrackArtist(track) {
  const artists = extractTrackArtists(track);
  if (artists.length > 0 && artists[0]) return artists[0];
  if (typeof track?.artist === "string" && track.artist.trim()) {
    return track.artist.split(/[,;&]/)[0].trim();
  }
  return "";
}

function getTrackTitle(track) {
  return String(track?.title || track?.name || "").trim();
}

function hasCoverOrTributeTag(text) {
  return COVER_OR_TRIBUTE_RE.test(String(text || ""));
}

function roundConfidence(score) {
  return Math.round(Math.max(0, Math.min(1, Number(score) || 0)) * 100) / 100;
}

/**
 * Builds a public Genius search URL fallback for any track.
 * Safe to use when unconfigured, disabled, offline, or rate-limited.
 */
export function buildGeniusSearchUrl(track) {
  const title = getTrackTitle(track);
  const primaryArtist = getPrimaryTrackArtist(track);
  const query = [title, primaryArtist].filter(Boolean).join(" ").trim();
  if (!query) return `${GENIUS_WEB_BASE}/`;
  return `${GENIUS_WEB_BASE}/search?q=${encodeURIComponent(query)}`;
}

/**
 * Parses a user-supplied manual Genius song ID or https://genius.com/ URL.
 */
export function parseManualGeniusInput(raw) {
  const text = String(raw ?? "").trim();
  if (!text) {
    return { valid: false, songId: null, url: "", path: "", kind: "", error: "" };
  }
  const directId = /^(?:#|songs\/)?([1-9]\d{0,10})$/i.exec(text);
  if (directId) {
    const songId = Number.parseInt(directId[1], 10);
    return {
      valid: true,
      songId,
      url: `${GENIUS_WEB_BASE}/songs/${songId}`,
      path: `/songs/${songId}`,
      kind: "id",
      error: "",
    };
  }
  const safeUrl = sanitizeGeniusUrl(text);
  if (!safeUrl) {
    return {
      valid: false,
      songId: null,
      url: "",
      path: "",
      kind: "",
      error: "Enter a numeric Genius song ID (e.g. 378195) or an https://genius.com/ URL.",
    };
  }
  const parsed = new URL(safeUrl);
  const host = parsed.hostname.toLowerCase();
  const cleanPath = parsed.pathname.replace(/\/+$/, "") || "/";
  const songPathMatch = /^\/songs\/([1-9]\d{0,10})$/i.exec(cleanPath);
  if (songPathMatch) {
    const songId = Number.parseInt(songPathMatch[1], 10);
    return {
      valid: true,
      songId,
      url: `${GENIUS_WEB_BASE}/songs/${songId}`,
      path: `/songs/${songId}`,
      kind: "song_url",
      error: "",
    };
  }
  if (host === "genius.com" && cleanPath.length > 1 && cleanPath !== "/search") {
    return {
      valid: true,
      songId: null,
      url: `${GENIUS_WEB_BASE}${cleanPath}`,
      path: cleanPath,
      kind: "page_url",
      error: "",
    };
  }
  return {
    valid: false,
    songId: null,
    url: "",
    path: "",
    kind: "",
    error: "Enter a numeric Genius song ID (e.g. 378195) or a Genius song page URL.",
  };
}

/**
 * Lightweight bridge reader helper.
 * Reads native Genius enabled/token status if exposed by Api2Runtime,
 * gracefully returning { available: false, enabled: false, hasToken: false } when absent.
 */
export async function readGeniusBridgeStatus(api = null, options = {}) {
  const includeToken = options?.includeToken === true;
  const fallback = includeToken
    ? { available: false, enabled: false, hasToken: false, token: "" }
    : { available: false, enabled: false, hasToken: false };

  if (!api || typeof api !== "object") {
    return fallback;
  }

  try {
    let raw = null;
    if (typeof api.Genius?.getConfig === "function") {
      raw = await api.Genius.getConfig();
    } else if (typeof api.Genius?.status === "function") {
      raw = await api.Genius.status();
    } else if (typeof api.Genius?.capabilities === "function") {
      raw = await api.Genius.capabilities();
    } else if (typeof api.Internal?.getGeniusStatus === "function") {
      raw = await api.Internal.getGeniusStatus();
    } else if (typeof api.Internal?.geniusStatus === "function") {
      raw = await api.Internal.geniusStatus();
    } else if (typeof api.Platform?.Storage?.get === "function") {
      const stored = await api.Platform.Storage.get(
        includeToken ? "@genius/config" : "@genius/status",
      );
      if (typeof stored === "string" && stored.trim().startsWith("{")) {
        raw = JSON.parse(stored);
      } else if (stored && typeof stored === "object") {
        raw = stored;
      }
    } else {
      return fallback;
    }

    if (!raw || typeof raw !== "object") {
      return fallback;
    }

    const enabled = raw.enabled === true;
    let token = typeof raw.token === "string"
      ? raw.token.trim()
      : typeof raw.accessToken === "string"
        ? raw.accessToken.trim()
        : "";

    if (includeToken && enabled && !token && typeof api.Genius?.getToken === "function") {
      try {
        const fetched = await api.Genius.getToken();
        if (typeof fetched === "string") token = fetched.trim();
        else if (typeof fetched?.token === "string") token = fetched.token.trim();
        else if (typeof fetched?.accessToken === "string") token = fetched.accessToken.trim();
      } catch {
        token = "";
      }
    }

    const hasToken = Boolean(raw.hasToken === true || token.length > 0);
    return includeToken
      ? { available: true, enabled, hasToken, token }
      : { available: true, enabled, hasToken };
  } catch {
    return fallback;
  }
}

async function resolveGeniusAuth(options = {}) {
  if (typeof options.token === "string") {
    const token = options.token.trim();
    const enabled = options.enabled !== false;
    return {
      enabled,
      hasToken: token.length > 0,
      token,
      source: "override",
    };
  }
  const bridge = await readGeniusBridgeStatus(options.api || options.bridge || null, {
    includeToken: true,
  });
  return {
    enabled: bridge.enabled,
    hasToken: bridge.hasToken && Boolean(bridge.token),
    token: bridge.token || "",
    source: bridge.available ? "bridge" : "none",
  };
}

function parseRetryAfterHeaderMs(raw, nowMs) {
  const trimmed = String(raw || "").trim();
  if (!trimmed) return DEFAULT_RATE_LIMIT_COOLDOWN_MS;
  if (/^\d+$/.test(trimmed)) {
    if (trimmed.length > 6) return MAX_RETRY_AFTER_MS;
    const seconds = Number.parseInt(trimmed, 10);
    if (!Number.isFinite(seconds) || seconds <= 0) return MIN_RETRY_AFTER_MS;
    return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, seconds * 1000));
  }
  const parsedEpoch = Date.parse(trimmed);
  if (Number.isFinite(parsedEpoch)) {
    return Math.min(MAX_RETRY_AFTER_MS, Math.max(MIN_RETRY_AFTER_MS, parsedEpoch - nowMs));
  }
  return DEFAULT_RATE_LIMIT_COOLDOWN_MS;
}

function setSessionCooldown(nowMs, durationMs, reason) {
  const until = nowMs + Math.max(1000, durationMs);
  if (until > sessionCooldownUntilMs) {
    sessionCooldownUntilMs = until;
    sessionCooldownReason = reason;
  }
}

function checkSessionCooldown(nowMs) {
  if (sessionCooldownUntilMs > nowMs) {
    const retryAfterSeconds = Math.max(1, Math.ceil((sessionCooldownUntilMs - nowMs) / 1000));
    return {
      active: true,
      retryAfterSeconds,
      reason: sessionCooldownReason || "cooldown",
    };
  }
  return { active: false, retryAfterSeconds: 0, reason: "" };
}

async function geniusFetchJson(url, token, options = {}) {
  const {
    fetchImpl = globalThis.fetch,
    job = null,
    clock = Date.now,
    timeoutMs = DEFAULT_TIMEOUT_MS,
    transientCooldownMs = DEFAULT_TRANSIENT_COOLDOWN_MS,
  } = options;

  if (job?.cancelled) {
    return { ok: false, status: "cancelled", message: "Operation cancelled." };
  }

  const nowBefore = clock();
  const cd = checkSessionCooldown(nowBefore);
  if (cd.active) {
    return {
      ok: false,
      status: cd.reason === "rate_limited" ? "rate_limited" : "cooldown",
      retryAfterSeconds: cd.retryAfterSeconds,
      message:
        cd.reason === "rate_limited"
          ? `Genius rate limited; wait ${cd.retryAfterSeconds}s before retrying or open on Genius.`
          : `Genius temporarily cooling down; wait ${cd.retryAfterSeconds}s or open on Genius.`,
    };
  }

  if (typeof fetchImpl !== "function") {
    return {
      ok: false,
      status: "offline",
      message: "Network fetch is unavailable; open on Genius instead.",
    };
  }

  const safeUrl = assertAllowedGeniusRequestUrl(url);
  const controller = typeof globalThis.AbortController === "function"
    ? new globalThis.AbortController()
    : null;
  let timerId = null;

  try {
    const fetchWork = (async () => {
      const baseInit = {
        method: "GET",
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: "application/json",
        },
        ...(controller ? { signal: controller.signal } : {}),
      };
      let response;
      try {
        response = await fetchImpl(safeUrl, { ...baseInit, redirect: "error" });
      } catch (err) {
        const msg = String(err?.message || err || "");
        if (/redirect/i.test(msg) && !/redirected|manual|error/i.test(String(err?.code || ""))) {
          response = await fetchImpl(safeUrl, baseInit);
          if (response?.redirected || (response?.url && !sanitizeGeniusUrl(response.url))) {
            throw new Error("Genius request redirected to an unexpected host.");
          }
        } else {
          throw err;
        }
      }
      return response;
    })();

    const response = await Promise.race([
      fetchWork,
      new Promise((_, reject) => {
        timerId = setTimeout(() => {
          controller?.abort();
          const err = new Error("Genius request timed out.");
          err.code = "ETIMEDOUT";
          reject(err);
        }, timeoutMs);
      }),
    ]);

    if (job?.cancelled) {
      return { ok: false, status: "cancelled", message: "Operation cancelled." };
    }

    const nowAfter = clock();
    const httpStatus = Number(response?.status || 0);

    if (httpStatus === 429) {
      const retryRaw =
        typeof response?.headers?.get === "function"
          ? response.headers.get("retry-after")
          : response?.headers?.["retry-after"] ?? response?.headers?.["Retry-After"];
      const waitMs = parseRetryAfterHeaderMs(retryRaw, nowAfter);
      setSessionCooldown(nowAfter, waitMs, "rate_limited");
      const waitSec = Math.max(1, Math.ceil(waitMs / 1000));
      return {
        ok: false,
        status: "rate_limited",
        httpStatus: 429,
        retryAfterSeconds: waitSec,
        message: `Genius rate limited (HTTP 429). Retry after ${waitSec}s or open on Genius.`,
      };
    }

    if (httpStatus === 401 || httpStatus === 403) {
      return {
        ok: false,
        status: "unauthorized",
        httpStatus,
        message: "Genius rejected the Client Access Token. Check Spotify Plus Settings or open on Genius.",
      };
    }

    if (httpStatus === 404) {
      return {
        ok: false,
        status: "not_found",
        httpStatus: 404,
        message: "Genius song record was not found; open on Genius to search manually.",
      };
    }

    if (httpStatus >= 500 || !response?.ok) {
      if (httpStatus >= 500 || httpStatus === 0) {
        setSessionCooldown(nowAfter, transientCooldownMs, "transient");
      }
      return {
        ok: false,
        status: "http_error",
        httpStatus,
        message: `Genius returned HTTP ${httpStatus || "error"}. Open on Genius instead.`,
      };
    }

    let payload;
    try {
      payload = await response.json();
    } catch {
      setSessionCooldown(nowAfter, transientCooldownMs, "malformed");
      return {
        ok: false,
        status: "malformed_response",
        message: "Genius returned an invalid JSON response. Open on Genius instead.",
      };
    }

    if (job?.cancelled) {
      return { ok: false, status: "cancelled", message: "Operation cancelled." };
    }

    if (!payload || typeof payload !== "object" || !payload.response || typeof payload.response !== "object") {
      setSessionCooldown(nowAfter, transientCooldownMs, "malformed");
      return {
        ok: false,
        status: "malformed_response",
        message: "Genius returned an unexpected response shape. Open on Genius instead.",
      };
    }

    return { ok: true, payload };
  } catch {
    if (job?.cancelled) {
      return { ok: false, status: "cancelled", message: "Operation cancelled." };
    }
    setSessionCooldown(clock(), transientCooldownMs, "offline");
    return {
      ok: false,
      status: "offline",
      message: "Could not reach Genius (offline or network error). Open on Genius instead.",
    };
  } finally {
    if (timerId !== null) clearTimeout(timerId);
  }
}

function normalizeHitSong(rawSong) {
  if (!rawSong || typeof rawSong !== "object") return null;
  const id = Number(rawSong.id);
  if (!Number.isInteger(id) || id <= 0) return null;
  const title = String(rawSong.title || rawSong.title_with_featured || "").trim();
  const fullTitle = String(rawSong.full_title || title).trim();
  const primaryArtist = String(rawSong.primary_artist?.name || "").trim();
  const artistNames = String(rawSong.artist_names || primaryArtist).trim();
  const safeUrl = sanitizeGeniusUrl(rawSong.url) || `${GENIUS_WEB_BASE}/songs/${id}`;
  const path = typeof rawSong.path === "string" && rawSong.path.startsWith("/")
    ? rawSong.path
    : new URL(safeUrl).pathname;
  return {
    id,
    title,
    fullTitle,
    primaryArtist,
    artistNames,
    url: safeUrl,
    path,
    releaseDate: String(rawSong.release_date_for_display || rawSong.release_date || "").trim(),
  };
}

/**
 * Scores a single Genius search hit conservatively against a Spotify track.
 * Rejects wrong-artist hits, covers/tributes, meta Genius accounts, and
 * mismatched recording variants (live/remix/remaster/acoustic/instrumental/etc.).
 */
export function scoreGeniusHit(track, rawHit) {
  const result = rawHit?.result && typeof rawHit.result === "object" ? rawHit.result : rawHit;
  const song = normalizeHitSong(result);
  if (!song || !song.title) {
    return { song: null, accepted: false, confidence: 0, reason: "invalid_hit" };
  }
  if (rawHit?.type && String(rawHit.type).toLowerCase() !== "song") {
    return { song, accepted: false, confidence: 0, reason: "non_song_hit" };
  }
  if (META_GENIUS_ARTIST_RE.test(song.primaryArtist)) {
    return { song, accepted: false, confidence: 0, reason: "meta_artist_rejected" };
  }

  const trackTitle = getTrackTitle(track);
  const trackPrimaryArtist = getPrimaryTrackArtist(track);
  if (!trackTitle || !trackPrimaryArtist) {
    return { song, accepted: false, confidence: 0, reason: "missing_track_metadata" };
  }

  // 1. Primary artist conservative check
  const srcArtistNorm = normalizeArtistText(trackPrimaryArtist);
  const hitPrimaryNorm = normalizeArtistText(song.primaryArtist);
  const hitArtistNamesNorm = normalizeArtistText(song.artistNames);
  const srcArtistNoThe = stripLeadingThe(srcArtistNorm);
  const hitPrimaryNoThe = stripLeadingThe(hitPrimaryNorm);

  let artistScore = 0;
  if (srcArtistNorm && hitPrimaryNorm) {
    if (srcArtistNorm === hitPrimaryNorm) {
      artistScore = 1.0;
    } else if (srcArtistNoThe && srcArtistNoThe === hitPrimaryNoThe) {
      artistScore = 0.96;
    } else {
      // Allow multi-artist primary strings like "Artist A & Artist B" only when
      // the first listed primary artist matches the track's primary artist.
      const hitParts = song.artistNames
        .split(/\s*(?:&|,|×|x|\band\b|\bfeat\.?\b|\bft\.?\b)\s*/i)
        .map((p) => normalizeArtistText(p))
        .filter(Boolean);
      if (
        hitParts.length > 0 &&
        (hitParts[0] === srcArtistNorm || stripLeadingThe(hitParts[0]) === srcArtistNoThe)
      ) {
        artistScore = 0.92;
      } else if (hitArtistNamesNorm === srcArtistNorm) {
        artistScore = 0.95;
      }
    }
  }

  if (artistScore === 0) {
    return { song, accepted: false, confidence: 0, reason: "artist_mismatch" };
  }

  // 2. Cover / tribute / karaoke rejection
  const srcIsCover = hasCoverOrTributeTag(trackTitle) || hasCoverOrTributeTag(trackPrimaryArtist);
  const hitIsCover =
    hasCoverOrTributeTag(song.title) ||
    hasCoverOrTributeTag(song.fullTitle) ||
    hasCoverOrTributeTag(song.primaryArtist) ||
    hasCoverOrTributeTag(song.artistNames);
  if (srcIsCover !== hitIsCover) {
    return { song, accepted: false, confidence: 0.25, reason: "cover_mismatch" };
  }

  // 3. Variant & remaster conservative check
  const srcVariant = classifyRecordingVariant({
    title: trackTitle,
    artist: trackPrimaryArtist,
    versionTitle: track?.versionTitle,
  });
  const hitVariant = classifyRecordingVariant({
    title: song.title,
    artist: song.primaryArtist,
  });

  if (srcVariant.primaryKind !== hitVariant.primaryKind) {
    const isRemasterConflict =
      srcVariant.primaryKind === "remastered" || hitVariant.primaryKind === "remastered";
    return {
      song,
      accepted: false,
      confidence: 0.4,
      reason: isRemasterConflict ? "remaster_mismatch" : "variant_mismatch",
    };
  }

  if (
    srcVariant.primaryKind === "remastered" &&
    srcVariant.remasterYear != null &&
    hitVariant.remasterYear != null &&
    srcVariant.remasterYear !== hitVariant.remasterYear
  ) {
    return { song, accepted: false, confidence: 0.4, reason: "remaster_year_mismatch" };
  }

  // 4. Title conservative comparison
  const srcTitleExact = normalizeTitleText(trackTitle);
  const hitTitleExact = normalizeTitleText(song.title);
  const srcTitleNoFeat = normalizeTitleText(stripFeaturing(trackTitle));
  const hitTitleNoFeat = normalizeTitleText(stripFeaturing(song.title));
  const srcBase = normalizeTitleText(srcVariant.baseTitle || stripFeaturing(trackTitle));
  const hitBase = normalizeTitleText(hitVariant.baseTitle || stripFeaturing(song.title));

  let titleScore = 0;
  if (srcTitleExact && srcTitleExact === hitTitleExact) {
    titleScore = 1.0;
  } else if (srcTitleNoFeat && srcTitleNoFeat === hitTitleNoFeat) {
    titleScore = 0.96;
  } else if (srcBase && srcBase === hitBase && srcVariant.primaryKind === hitVariant.primaryKind) {
    titleScore = 0.9;
  } else {
    return { song, accepted: false, confidence: 0.35, reason: "title_mismatch" };
  }

  const confidence = roundConfidence(titleScore * 0.6 + artistScore * 0.4);
  return {
    song,
    accepted: confidence >= MIN_MATCH_CONFIDENCE,
    confidence,
    reason: confidence >= MIN_MATCH_CONFIDENCE ? "matched" : "low_confidence",
  };
}

function makeUnmatchedResult(track, status, reason, message, extras = {}) {
  return {
    ok: false,
    matched: false,
    status,
    reason,
    message,
    song: null,
    confidence: roundConfidence(extras.confidence || 0),
    matchSource: extras.matchSource || "auto",
    candidates: extras.candidates || [],
    fallbackUrl: extras.fallbackUrl || buildGeniusSearchUrl(track),
    fromCache: false,
    ...(extras.retryAfterSeconds ? { retryAfterSeconds: extras.retryAfterSeconds } : {}),
  };
}

function slugPathToQuery(path) {
  return String(path || "")
    .replace(/^\/+/, "")
    .replace(/-lyrics$/i, "")
    .replace(/[-_]+/g, " ")
    .trim();
}

/**
 * Finds the Genius song for a track using conservative title + primary artist matching,
 * or resolves an explicit manualSongId / manualUrl override.
 */
export async function findSong(track, options = {}) {
  const {
    manualSongId = null,
    manualUrl = "",
    apiBase = GENIUS_API_BASE,
    clock = Date.now,
    cacheTtlMs = DEFAULT_CACHE_TTL_MS,
    maxCacheEntries = MAX_LRU_ENTRIES,
  } = options || {};

  const defaultFallback = buildGeniusSearchUrl(track);

  // Validate manual override first if provided
  const rawManual = manualSongId != null && String(manualSongId).trim() !== ""
    ? String(manualSongId).trim()
    : String(manualUrl || "").trim();

  if (rawManual) {
    const parsed = parseManualGeniusInput(rawManual);
    if (!parsed.valid) {
      return makeUnmatchedResult(
        track,
        "invalid_manual_override",
        "invalid_manual_override",
        parsed.error,
        { fallbackUrl: defaultFallback, matchSource: "manual" },
      );
    }
    if (parsed.songId) {
      return {
        ok: true,
        matched: true,
        status: "matched",
        reason: "manual_override",
        message: "",
        song: {
          id: parsed.songId,
          title: getTrackTitle(track),
          fullTitle: getTrackTitle(track),
          primaryArtist: getPrimaryTrackArtist(track),
          artistNames: getPrimaryTrackArtist(track),
          url: parsed.url,
          path: parsed.path,
          releaseDate: "",
        },
        confidence: 1,
        matchSource: "manual",
        candidates: [],
        fallbackUrl: parsed.url,
        fromCache: false,
      };
    }

    // Manual Genius page URL without numeric ID -> resolve via /search matching exact path
    const auth = await resolveGeniusAuth(options);
    if (!auth.enabled) {
      return makeUnmatchedResult(
        track,
        "disabled",
        "genius_disabled",
        "Genius song meaning is disabled in Spotify Plus Settings.",
        { fallbackUrl: parsed.url, matchSource: "manual" },
      );
    }
    if (!auth.hasToken) {
      return makeUnmatchedResult(
        track,
        "unconfigured",
        "missing_token",
        "Configure a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
        { fallbackUrl: parsed.url, matchSource: "manual" },
      );
    }

    const query = slugPathToQuery(parsed.path) || [getTrackTitle(track), getPrimaryTrackArtist(track)].filter(Boolean).join(" ");
    const searchUrl = `${apiBase.replace(/\/+$/, "")}/search?q=${encodeURIComponent(query)}`;
    const res = await geniusFetchJson(searchUrl, auth.token, options);
    if (!res.ok) {
      return makeUnmatchedResult(track, res.status, res.status, res.message, {
        fallbackUrl: parsed.url,
        matchSource: "manual",
        retryAfterSeconds: res.retryAfterSeconds,
      });
    }
    const hits = Array.isArray(res.payload?.response?.hits) ? res.payload.response.hits : [];
    const targetPathLower = parsed.path.toLowerCase();
    for (const hit of hits) {
      const song = normalizeHitSong(hit?.result);
      if (song && song.path.toLowerCase() === targetPathLower) {
        return {
          ok: true,
          matched: true,
          status: "matched",
          reason: "manual_url_resolved",
          message: "",
          song,
          confidence: 1,
          matchSource: "manual",
          candidates: [],
          fallbackUrl: song.url,
          fromCache: false,
        };
      }
    }
    return makeUnmatchedResult(
      track,
      "no_match",
      "manual_url_unresolved",
      "Could not resolve that Genius URL to a numeric song ID; paste the numeric song ID or open on Genius.",
      { fallbackUrl: parsed.url, matchSource: "manual" },
    );
  }

  const title = getTrackTitle(track);
  const primaryArtist = getPrimaryTrackArtist(track);
  if (!title || !primaryArtist) {
    return makeUnmatchedResult(
      track,
      "no_match",
      "missing_track_metadata",
      "Track title and primary artist are required to match a song on Genius.",
      { fallbackUrl: defaultFallback },
    );
  }

  const auth = await resolveGeniusAuth(options);
  if (!auth.enabled) {
    return makeUnmatchedResult(
      track,
      "disabled",
      "genius_disabled",
      "Genius song meaning is opt-in. Enable it in Spotify Plus Settings, or open on Genius.",
      { fallbackUrl: defaultFallback },
    );
  }
  if (!auth.hasToken) {
    return makeUnmatchedResult(
      track,
      "unconfigured",
      "missing_token",
      "Add a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
      { fallbackUrl: defaultFallback },
    );
  }

  const nowMs = clock();
  const cacheKey = `find:${normalizeTitleText(title)}::${normalizeArtistText(primaryArtist)}`;
  if (!options.forceRefresh) {
    const cached = getCachedValue(cacheKey, nowMs);
    if (cached) {
      return { ...cached, fromCache: true };
    }
  }

  const query = `${title} ${primaryArtist}`.trim();
  const searchUrl = `${apiBase.replace(/\/+$/, "")}/search?q=${encodeURIComponent(query)}`;
  const fetched = await geniusFetchJson(searchUrl, auth.token, options);
  if (!fetched.ok) {
    return makeUnmatchedResult(track, fetched.status, fetched.status, fetched.message, {
      fallbackUrl: defaultFallback,
      retryAfterSeconds: fetched.retryAfterSeconds,
    });
  }

  const rawHits = fetched.payload?.response?.hits;
  if (!Array.isArray(rawHits)) {
    return makeUnmatchedResult(
      track,
      "malformed_response",
      "malformed_response",
      "Genius search response was missing hits. Open on Genius instead.",
      { fallbackUrl: defaultFallback },
    );
  }

  const scored = rawHits
    .map((hit) => scoreGeniusHit(track, hit))
    .filter((entry) => entry.song !== null);

  const accepted = scored
    .filter((entry) => entry.accepted)
    .sort((a, b) => b.confidence - a.confidence);

  // Deduplicate accepted hits by song id
  const uniqueAccepted = [];
  const seenIds = new Set();
  for (const entry of accepted) {
    if (!seenIds.has(entry.song.id)) {
      seenIds.add(entry.song.id);
      uniqueAccepted.push(entry);
    }
  }

  const topCandidates = scored
    .slice(0, 3)
    .map((entry) => ({
      id: entry.song.id,
      title: entry.song.title,
      primaryArtist: entry.song.primaryArtist,
      url: entry.song.url,
      confidence: entry.confidence,
      reason: entry.reason,
    }));

  if (uniqueAccepted.length === 0) {
    const best = scored.sort((a, b) => b.confidence - a.confidence)[0];
    const reason = best?.reason || "no_hits";
    const result = makeUnmatchedResult(
      track,
      "no_match",
      reason,
      "No conservative Genius match found. Use a manual Genius Song ID/URL override or open on Genius.",
      {
        confidence: best?.confidence || 0,
        candidates: topCandidates,
        fallbackUrl: defaultFallback,
      },
    );
    setCachedValue(cacheKey, result, clock(), cacheTtlMs, maxCacheEntries);
    return result;
  }

  if (
    uniqueAccepted.length >= 2 &&
    uniqueAccepted[0].confidence - uniqueAccepted[1].confidence <= AMBIGUITY_MARGIN
  ) {
    const result = makeUnmatchedResult(
      track,
      "ambiguous",
      "ambiguous_match",
      "Multiple Genius songs matched closely. Enter a manual Genius Song ID/URL or open on Genius.",
      {
        confidence: uniqueAccepted[0].confidence,
        candidates: uniqueAccepted.slice(0, 3).map((entry) => ({
          id: entry.song.id,
          title: entry.song.title,
          primaryArtist: entry.song.primaryArtist,
          url: entry.song.url,
          confidence: entry.confidence,
          reason: "ambiguous_candidate",
        })),
        fallbackUrl: defaultFallback,
      },
    );
    setCachedValue(cacheKey, result, clock(), cacheTtlMs, maxCacheEntries);
    return result;
  }

  const winner = uniqueAccepted[0];
  const matchedResult = {
    ok: true,
    matched: true,
    status: "matched",
    reason: "matched",
    message: "",
    song: winner.song,
    confidence: winner.confidence,
    matchSource: "auto",
    candidates: uniqueAccepted.slice(0, 3).map((entry) => ({
      id: entry.song.id,
      title: entry.song.title,
      primaryArtist: entry.song.primaryArtist,
      url: entry.song.url,
      confidence: entry.confidence,
    })),
    fallbackUrl: winner.song.url || defaultFallback,
    fromCache: false,
  };

  setCachedValue(cacheKey, matchedResult, clock(), cacheTtlMs, maxCacheEntries);
  return matchedResult;
}

function extractPlainDescription(rawSong) {
  const plain = typeof rawSong?.description?.plain === "string"
    ? rawSong.description.plain.trim()
    : "";
  // Genius uses "?" as a placeholder when a song has no About story
  if (!plain || plain === "?") return "";
  return plain;
}

/**
 * Parses Genius referents into strictly community-labeled annotations.
 * Filters out empty bodies and negative-vote notes (votes <= -2).
 * Never labels any annotation as verified.
 */
export function parseCommunityAnnotations(referents, options = {}) {
  const maxAnnotations = Math.max(1, Math.min(50, Number(options.maxAnnotations) || DEFAULT_MAX_ANNOTATIONS));
  if (!Array.isArray(referents)) {
    return {
      annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
      annotations: [],
      filteredCount: 0,
    };
  }

  const parsed = [];
  let filteredCount = 0;

  for (const ref of referents) {
    if (!ref || typeof ref !== "object") continue;
    const fragment = String(ref.fragment || ref.range?.content || "").trim();
    const refUrl = sanitizeGeniusUrl(ref.url);
    const list = Array.isArray(ref.annotations) ? ref.annotations : [];

    for (const ann of list) {
      if (!ann || typeof ann !== "object") continue;
      if (String(ann.state || "").toLowerCase() === "deleted") {
        filteredCount += 1;
        continue;
      }
      const body = typeof ann.body?.plain === "string" ? ann.body.plain.trim() : "";
      if (!body) {
        filteredCount += 1;
        continue;
      }
      const rawVotes = ann.votes_total ?? ann.votes ?? 0;
      const votes = Number.isFinite(Number(rawVotes)) ? Number(rawVotes) : 0;
      if (votes <= NEGATIVE_VOTE_CUTOFF) {
        filteredCount += 1;
        continue;
      }

      const authors = Array.isArray(ann.authors)
        ? ann.authors
            .map((a) => String(a?.user?.name || a?.user?.login || "").trim())
            .filter(Boolean)
            .slice(0, 3)
        : [];

      parsed.push({
        id: ann.id != null ? String(ann.id) : `${ref.id || "ref"}-${parsed.length}`,
        fragment,
        body,
        votes,
        authors,
        url: sanitizeGeniusUrl(ann.url) || refUrl,
        label: COMMUNITY_ANNOTATIONS_LABEL,
      });
    }
  }

  parsed.sort((a, b) => b.votes - a.votes);
  return {
    annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
    annotations: parsed.slice(0, maxAnnotations),
    filteredCount,
  };
}

function makeMeaningFailure(track, base = {}) {
  return {
    ok: false,
    status: base.status || "no_match",
    reason: base.reason || base.status || "no_match",
    message: base.message || "Could not load song meaning from Genius.",
    song: base.song || null,
    confidence: roundConfidence(base.confidence || 0),
    matchSource: base.matchSource || "auto",
    candidates: base.candidates || [],
    story: "",
    annotations: [],
    filteredAnnotationCount: 0,
    annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
    attribution: GENIUS_ATTRIBUTION,
    fallbackUrl: base.fallbackUrl || buildGeniusSearchUrl(track),
    fromCache: false,
    ...(base.retryAfterSeconds ? { retryAfterSeconds: base.retryAfterSeconds } : {}),
  };
}

/**
 * Loads the Genius song story ("About" description.plain) and filtered community annotations
 * for either a Spotify track object or a prior findSong() match object.
 */
export async function getMeaning(matchOrTrack, options = {}) {
  const {
    apiBase = GENIUS_API_BASE,
    clock = Date.now,
    cacheTtlMs = DEFAULT_CACHE_TTL_MS,
    maxCacheEntries = MAX_LRU_ENTRIES,
    forceRefresh = false,
  } = options || {};

  const isMatchObject = Boolean(
    matchOrTrack &&
      typeof matchOrTrack === "object" &&
      (Number.isInteger(Number(matchOrTrack.song?.id)) ||
        Number.isInteger(Number(matchOrTrack.songId))),
  );

  const trackHint = isMatchObject
    ? {
        title: matchOrTrack.song?.title || matchOrTrack.title || "",
        artist: matchOrTrack.song?.primaryArtist || matchOrTrack.artist || "",
      }
    : matchOrTrack;

  const auth = await resolveGeniusAuth(options);
  const manualRaw =
    options?.manualSongId != null && String(options.manualSongId).trim() !== ""
      ? String(options.manualSongId).trim()
      : String(options?.manualUrl || "").trim();
  const parsedManualFallback = manualRaw ? parseManualGeniusInput(manualRaw) : null;
  const fallbackUrl =
    (parsedManualFallback?.valid && parsedManualFallback.url) ||
    (isMatchObject && sanitizeGeniusUrl(matchOrTrack.song?.url || matchOrTrack.fallbackUrl)) ||
    buildGeniusSearchUrl(trackHint);

  if (parsedManualFallback && !parsedManualFallback.valid) {
    return makeMeaningFailure(trackHint, {
      status: "invalid_manual_override",
      reason: "invalid_manual_override",
      message: parsedManualFallback.error,
      matchSource: "manual",
      fallbackUrl: buildGeniusSearchUrl(trackHint),
    });
  }

  if (!auth.enabled) {
    return makeMeaningFailure(trackHint, {
      status: "disabled",
      reason: "genius_disabled",
      message: "Genius song meaning is opt-in. Enable it in Spotify Plus Settings, or open on Genius.",
      fallbackUrl,
    });
  }
  if (!auth.hasToken) {
    return makeMeaningFailure(trackHint, {
      status: "unconfigured",
      reason: "missing_token",
      message: "Add a Genius Client Access Token in Spotify Plus Settings, or open on Genius.",
      fallbackUrl,
    });
  }

  let match;
  if (isMatchObject && !manualRaw) {
    const songId = Number(matchOrTrack.song?.id ?? matchOrTrack.songId);
    match = {
      ok: true,
      matched: true,
      song: matchOrTrack.song || {
        id: songId,
        title: String(matchOrTrack.title || ""),
        fullTitle: String(matchOrTrack.title || ""),
        primaryArtist: String(matchOrTrack.artist || ""),
        artistNames: String(matchOrTrack.artist || ""),
        url: `${GENIUS_WEB_BASE}/songs/${songId}`,
        path: `/songs/${songId}`,
        releaseDate: "",
      },
      confidence: matchOrTrack.confidence ?? 1,
      matchSource: matchOrTrack.matchSource || "manual",
      fallbackUrl,
    };
  } else {
    match = await findSong(trackHint, options);
    if (!match.ok || !match.matched || !match.song?.id) {
      return makeMeaningFailure(trackHint, match);
    }
  }

  const songId = match.song.id;
  const cacheKey = `meaning:${songId}`;
  const nowMs = clock();
  if (!forceRefresh) {
    const cached = getCachedValue(cacheKey, nowMs);
    if (cached) {
      return {
        ...cached,
        confidence: match.confidence,
        matchSource: match.matchSource,
        fromCache: true,
      };
    }
  }

  const base = apiBase.replace(/\/+$/, "");
  const songUrl = `${base}/songs/${songId}?text_format=plain`;
  const songRes = await geniusFetchJson(songUrl, auth.token, options);
  if (!songRes.ok) {
    return makeMeaningFailure(trackHint, {
      status: songRes.status,
      reason: songRes.status,
      message: songRes.message,
      song: match.song,
      confidence: match.confidence,
      matchSource: match.matchSource,
      fallbackUrl: match.song.url || fallbackUrl,
      retryAfterSeconds: songRes.retryAfterSeconds,
    });
  }

  const rawSong = songRes.payload?.response?.song;
  if (!rawSong || typeof rawSong !== "object") {
    return makeMeaningFailure(trackHint, {
      status: "malformed_response",
      reason: "malformed_response",
      message: "Genius song response was incomplete. Open on Genius instead.",
      song: match.song,
      confidence: match.confidence,
      matchSource: match.matchSource,
      fallbackUrl: match.song.url || fallbackUrl,
    });
  }

  const normalizedSong = normalizeHitSong(rawSong) || match.song;
  const story = extractPlainDescription(rawSong);

  const referentsUrl = `${base}/referents?song_id=${songId}&text_format=plain`;
  const refRes = await geniusFetchJson(referentsUrl, auth.token, options);
  let annotations = [];
  let filteredAnnotationCount = 0;
  let partialNotice = "";

  if (refRes.ok) {
    const rawRefs = refRes.payload?.response?.referents;
    if (Array.isArray(rawRefs)) {
      const parsedRefs = parseCommunityAnnotations(rawRefs, options);
      annotations = parsedRefs.annotations;
      filteredAnnotationCount = parsedRefs.filteredCount;
    } else {
      partialNotice = "Community annotations payload was malformed; showing available song details.";
    }
  } else if (refRes.status === "rate_limited") {
    if (!story) {
      return makeMeaningFailure(trackHint, {
        status: "rate_limited",
        reason: "rate_limited",
        message: refRes.message,
        song: normalizedSong,
        confidence: match.confidence,
        matchSource: match.matchSource,
        fallbackUrl: normalizedSong.url || fallbackUrl,
        retryAfterSeconds: refRes.retryAfterSeconds,
      });
    }
    partialNotice = refRes.message;
  } else if (refRes.status === "cancelled") {
    return makeMeaningFailure(trackHint, {
      status: "cancelled",
      reason: "cancelled",
      message: "Operation cancelled.",
      song: normalizedSong,
      confidence: match.confidence,
      matchSource: match.matchSource,
      fallbackUrl: normalizedSong.url || fallbackUrl,
    });
  } else {
    partialNotice = "Community annotations could not be loaded right now; open on Genius for full notes.";
  }

  const finalResult = {
    ok: true,
    status: "ok",
    reason: "ok",
    message: partialNotice,
    song: normalizedSong,
    confidence: roundConfidence(match.confidence),
    matchSource: match.matchSource || "auto",
    story,
    annotations,
    filteredAnnotationCount,
    annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
    attribution: GENIUS_ATTRIBUTION,
    fallbackUrl: normalizedSong.url || fallbackUrl,
    fromCache: false,
  };

  if (!partialNotice) {
    setCachedValue(cacheKey, finalResult, clock(), cacheTtlMs, maxCacheEntries);
  }
  return finalResult;
}
