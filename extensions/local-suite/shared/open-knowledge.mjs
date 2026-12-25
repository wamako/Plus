import { sanitizeExternalUrl } from "./links-media.mjs";
import { extractSpotifyArtistId } from "./musicbrainz.mjs";

export const OPEN_KNOWLEDGE_CACHE_KEY = "@suite/open-knowledge-cache-v1";
export const WIKIPEDIA_ATTRIBUTION = "Wikipedia / CC BY-SA 4.0";
export const OPEN_KNOWLEDGE_USER_AGENT = "SpotifyPlusLocalExtensions/0.3.4 (https://github.com/wamako/Plus)";

const MAX_CACHE_ENTRIES = 120;
const HIT_TTL_MS = 7 * 86400000;
const MISS_TTL_MS = 86400000;
const MIN_COOLDOWN_MS = 1000;
const MAX_COOLDOWN_MS = 300000;
const DEFAULT_COOLDOWN_MS = 30000;

const QID_RE = /^Q[1-9]\d*$/;
const MBID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SPOTIFY_ID_RE = /^[A-Za-z0-9]{22}$/;
const SPOTIFY_ALBUM_URI_RE = /^spotify:album:([A-Za-z0-9]{22})$/;

let moduleCooldownUntilMs = 0;

export function resetOpenKnowledgeCooldownForTest() {
  moduleCooldownUntilMs = 0;
}

function extractSpotifyAlbumId(albumUriOrId) {
  const raw = String(albumUriOrId || "").trim();
  if (!raw) return "";
  if (SPOTIFY_ID_RE.test(raw)) return raw;
  const match = SPOTIFY_ALBUM_URI_RE.exec(raw);
  if (match) return match[1];
  try {
    const parsed = new URL(raw);
    if (
      parsed.protocol === "https:" &&
      !parsed.username &&
      !parsed.password &&
      /^(?:open|play)\.spotify\.com$/i.test(parsed.hostname)
    ) {
      const parts = parsed.pathname.split("/").filter(Boolean);
      if (parts[0]?.startsWith("intl-")) parts.shift();
      if (parts[0] === "album" && SPOTIFY_ID_RE.test(parts[1] || "")) {
        return parts[1];
      }
    }
  } catch {}
  return "";
}

function emptyLore(reason, fromCache = false) {
  return {
    found: false,
    qid: "",
    title: "",
    extract: "",
    thumbnailUrl: "",
    wikipediaUrl: "",
    attribution: WIKIPEDIA_ATTRIBUTION,
    fromCache,
    reason,
  };
}

function extractVerifiedArtistMbid(entity) {
  const claims = entity?.claims?.P434;
  if (!Array.isArray(claims)) return "";
  for (const claim of claims) {
    if (!claim || claim.rank === "deprecated") continue;
    const val = claim?.mainsnak?.datavalue?.value;
    if (typeof val === "string") {
      const cleaned = val.trim().toLowerCase();
      if (MBID_RE.test(cleaned)) return cleaned;
    }
  }
  return "";
}

function sanitizeLoreEntry(raw) {
  if (!raw || typeof raw !== "object") return null;
  const found = Boolean(raw.found);
  const qid = QID_RE.test(String(raw.qid || "")) ? String(raw.qid) : "";
  const title = typeof raw.title === "string" ? raw.title.trim() : "";
  const extract = typeof raw.extract === "string" ? raw.extract.trim() : "";
  const thumbnailUrl = sanitizeExternalUrl(raw.thumbnailUrl || "");
  const wikipediaUrl = sanitizeExternalUrl(raw.wikipediaUrl || "");
  const rawArtistMbid = typeof raw.artistMbid === "string" ? raw.artistMbid.trim().toLowerCase() : "";
  const artistMbid = MBID_RE.test(rawArtistMbid) ? rawArtistMbid : "";
  const reason = typeof raw.reason === "string" && raw.reason ? raw.reason : found ? "ok" : "no_verified_match";
  if (found && (!qid || !title || !wikipediaUrl)) return null;
  return {
    found,
    qid,
    title,
    extract,
    thumbnailUrl,
    wikipediaUrl,
    artistMbid,
    attribution: WIKIPEDIA_ATTRIBUTION,
    reason,
  };
}

function parseCooldownMs(headers, error) {
  const headerRaw = headers?.get?.("retry-after");
  if (headerRaw != null && String(headerRaw).trim() !== "") {
    const trimmed = String(headerRaw).trim();
    if (/^\d+$/.test(trimmed)) {
      const sec = Number.parseInt(trimmed, 10);
      if (Number.isFinite(sec) && sec > 0) {
        return Math.min(MAX_COOLDOWN_MS, Math.max(MIN_COOLDOWN_MS, sec * 1000));
      }
    }
  }
  const match = /retry after\s+(\d+)\s*s/i.exec(String(error?.message || ""));
  if (match) {
    const sec = Number.parseInt(match[1], 10);
    if (Number.isFinite(sec) && sec > 0) {
      return Math.min(MAX_COOLDOWN_MS, Math.max(MIN_COOLDOWN_MS, sec * 1000));
    }
  }
  return DEFAULT_COOLDOWN_MS;
}

class BoundedLruStore {
  constructor(storage, injectedCache, maxEntries = MAX_CACHE_ENTRIES) {
    this.storage = storage || null;
    this.injectedCache = injectedCache || null;
    this.maxEntries = Math.max(1, Number(maxEntries) || MAX_CACHE_ENTRIES);
    this.memory = new Map();
  }

  _readMap() {
    if (this.storage?.get) {
      try {
        const raw = this.storage.get(OPEN_KNOWLEDGE_CACHE_KEY);
        if (raw && typeof raw === "object" && raw.entries && typeof raw.entries === "object") {
          return new Map(Object.entries(raw.entries));
        }
      } catch {}
      return new Map();
    }
    return this.memory;
  }

  _writeMap(map) {
    while (map.size > this.maxEntries) {
      map.delete(map.keys().next().value);
    }
    if (this.storage?.set) {
      try {
        this.storage.set(OPEN_KNOWLEDGE_CACHE_KEY, {
          version: 1,
          entries: Object.fromEntries(map),
        });
      } catch {}
    } else {
      this.memory = map;
    }
  }

  get(key, nowMs) {
    if (this.injectedCache?.get) {
      try {
        const entry = this.injectedCache.get(key, nowMs);
        const safe = sanitizeLoreEntry(entry);
        if (safe) return safe;
      } catch {}
      return null;
    }
    const map = this._readMap();
    const record = map.get(key);
    if (!record || typeof record !== "object") return null;
    const until = Number(record.until || 0);
    if (!(until > nowMs)) {
      map.delete(key);
      this._writeMap(map);
      return null;
    }
    const safe = sanitizeLoreEntry(record.value);
    if (!safe) {
      map.delete(key);
      this._writeMap(map);
      return null;
    }
    // Promote on hit to maintain LRU order.
    map.delete(key);
    map.set(key, { value: safe, until });
    this._writeMap(map);
    return safe;
  }

  set(key, value, ttlMs, nowMs) {
    const safe = sanitizeLoreEntry(value);
    if (!safe) return;
    if (this.injectedCache?.set) {
      try {
        this.injectedCache.set(key, safe, ttlMs);
        this.injectedCache.save?.();
      } catch {}
      return;
    }
    const map = this._readMap();
    map.delete(key);
    map.set(key, { value: safe, until: nowMs + ttlMs });
    this._writeMap(map);
  }
}

function hasVerifiedClaim(entity, prop, expectedId) {
  const claims = entity?.claims?.[prop];
  if (!Array.isArray(claims)) return false;
  return claims.some((claim) => {
    if (!claim || claim.rank === "deprecated") return false;
    const val = claim?.mainsnak?.datavalue?.value;
    return typeof val === "string" && val.trim() === expectedId;
  });
}

function isRateLimitError(error) {
  return Number(error?.status) === 429 || /\b429\b/.test(String(error?.message || ""));
}

export class OpenKnowledgeClient {
  /**
   * @param {{ request?: any, storage?: any, cache?: any, clock?: any, maxCacheEntries?: number }} [opts]
   */
  constructor({
    request,
    storage = null,
    cache = null,
    clock = { now: Date.now },
    maxCacheEntries = MAX_CACHE_ENTRIES,
  } = {}) {
    this.request = request;
    this.clock = clock && typeof clock.now === "function" ? clock : { now: Date.now };
    this.store = new BoundedLruStore(storage, cache, maxCacheEntries);
    this.cooldownUntilMs = 0;
    this._useModuleCooldown = !storage && !cache && clock?.now === Date.now;
  }

  _getCooldownUntil() {
    return Math.max(this.cooldownUntilMs, this._useModuleCooldown ? moduleCooldownUntilMs : 0);
  }

  _setCooldown(ms) {
    const until = this.clock.now() + ms;
    this.cooldownUntilMs = Math.max(this.cooldownUntilMs, until);
    if (this._useModuleCooldown) {
      moduleCooldownUntilMs = Math.max(moduleCooldownUntilMs, until);
    }
  }

  async _fetchJson(url, job) {
    if (job?.cancelled) return { cancelled: true, data: null, status: 0 };
    if (this.clock.now() < this._getCooldownUntil()) {
      return { rateLimited: true, data: null, status: 429 };
    }
    if (typeof this.request !== "function") {
      throw new Error("Network request client is unavailable.");
    }
    let lastHeaders = null;
    try {
      const data = await this.request(url, {
        headers: {
          Accept: "application/json",
          "User-Agent": OPEN_KNOWLEDGE_USER_AGENT,
        },
        onHeaders: (headers) => {
          lastHeaders = headers;
        },
      });
      if (job?.cancelled) return { cancelled: true, data: null, status: 0 };
      return { data, status: 200 };
    } catch (error) {
      if (job?.cancelled) return { cancelled: true, data: null, status: 0 };
      if (isRateLimitError(error)) {
        this._setCooldown(parseCooldownMs(lastHeaders, error));
        return { rateLimited: true, data: null, status: 429 };
      }
      if (Number(error?.status) === 404) {
        return { notFound: true, data: null, status: 404 };
      }
      throw error;
    }
  }

  async _resolveViaWikidata(prop, expectedId, job = {}) {
    if (job?.cancelled) return emptyLore("cancelled");
    const cacheKey = `wikidata:${prop}:${expectedId}`;
    const nowMs = this.clock.now();
    const cached = this.store.get(cacheKey, nowMs);
    if (cached) return { ...cached, fromCache: true };

    if (nowMs < this._getCooldownUntil()) {
      return emptyLore("rate_limited");
    }

    const searchParams = new URLSearchParams({
      action: "query",
      list: "search",
      srsearch: `haswbstatement:${prop}=${expectedId}`,
      srnamespace: "0",
      srlimit: "5",
      format: "json",
    });
    const searchRes = await this._fetchJson(
      `https://www.wikidata.org/w/api.php?${searchParams.toString()}`,
      job,
    );
    if (searchRes.cancelled) return emptyLore("cancelled");
    if (searchRes.rateLimited) return emptyLore("rate_limited");
    if (searchRes.notFound) {
      const miss = emptyLore("no_verified_match");
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const rawHits = Array.isArray(searchRes.data?.query?.search) ? searchRes.data.query.search : [];
    const qids = [];
    for (const hit of rawHits) {
      const title = String(hit?.title || "").trim();
      if (QID_RE.test(title) && !qids.includes(title)) qids.push(title);
      if (qids.length >= 5) break;
    }
    if (!qids.length) {
      const miss = emptyLore("no_verified_match");
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const entityParams = new URLSearchParams({
      action: "wbgetentities",
      ids: qids.join("|"),
      props: "sitelinks|claims",
      sitefilter: "enwiki",
      format: "json",
    });
    const entityRes = await this._fetchJson(
      `https://www.wikidata.org/w/api.php?${entityParams.toString()}`,
      job,
    );
    if (entityRes.cancelled) return emptyLore("cancelled");
    if (entityRes.rateLimited) return emptyLore("rate_limited");

    const entities = entityRes.data?.entities && typeof entityRes.data.entities === "object"
      ? entityRes.data.entities
      : {};
    const verified = [];
    for (const qid of qids) {
      const entity = entities[qid];
      if (entity && hasVerifiedClaim(entity, prop, expectedId)) {
        verified.push({ qid, entity });
      }
    }
    if (!verified.length) {
      const miss = emptyLore("no_verified_match");
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }
    if (verified.length > 1) {
      const miss = emptyLore("ambiguous");
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const { qid, entity } = verified[0];
    const artistMbid = extractVerifiedArtistMbid(entity);
    const enwikiTitle = String(entity?.sitelinks?.enwiki?.title || "").trim();
    if (!enwikiTitle) {
      const miss = { ...emptyLore("no_enwiki_sitelink"), qid, artistMbid };
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const encodedTitle = encodeURIComponent(enwikiTitle.replace(/ /g, "_"));
    const summaryRes = await this._fetchJson(
      `https://en.wikipedia.org/api/rest_v1/page/summary/${encodedTitle}`,
      job,
    );
    if (summaryRes.cancelled) return emptyLore("cancelled");
    if (summaryRes.rateLimited) return emptyLore("rate_limited");
    if (summaryRes.notFound) {
      const miss = { ...emptyLore("not_found"), qid, artistMbid };
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const summary = summaryRes.data;
    if (!summary || typeof summary !== "object") {
      const miss = { ...emptyLore("not_found"), qid, artistMbid };
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }
    if (summary.type === "disambiguation") {
      const miss = { ...emptyLore("ambiguous"), qid, artistMbid };
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const title = typeof summary.title === "string" && summary.title.trim()
      ? summary.title.trim()
      : enwikiTitle;
    const extract = typeof summary.extract === "string" ? summary.extract.trim() : "";
    const thumbnailUrl = sanitizeExternalUrl(summary?.thumbnail?.source || "");
    const wikipediaUrl = sanitizeExternalUrl(
      summary?.content_urls?.desktop?.page ||
      summary?.content_urls?.mobile?.page ||
      `https://en.wikipedia.org/wiki/${encodedTitle}`,
    );
    if (!wikipediaUrl) {
      const miss = { ...emptyLore("no_verified_match"), qid, artistMbid };
      this.store.set(cacheKey, miss, MISS_TTL_MS, this.clock.now());
      return miss;
    }

    const result = {
      found: true,
      qid,
      title,
      extract,
      thumbnailUrl,
      wikipediaUrl,
      artistMbid,
      attribution: WIKIPEDIA_ATTRIBUTION,
      fromCache: false,
      reason: "ok",
    };
    this.store.set(cacheKey, result, HIT_TTL_MS, this.clock.now());
    return result;
  }

  async lookupArtistLore({ artistName = "", spotifyArtistId = "", mbid = "" } = {}, job = {}) {
    void artistName;
    if (job?.cancelled) return emptyLore("cancelled");
    const spId = extractSpotifyArtistId(spotifyArtistId);
    const cleanMbid = String(mbid || "").trim().toLowerCase();
    const validMbid = MBID_RE.test(cleanMbid) ? cleanMbid : "";
    if (spId) {
      const res = await this._resolveViaWikidata("P1902", spId, job);
      if (
        !res.found &&
        res.reason !== "rate_limited" &&
        res.reason !== "cancelled" &&
        validMbid
      ) {
        return this._resolveViaWikidata("P434", validMbid, job);
      }
      return res;
    }
    if (validMbid) {
      return this._resolveViaWikidata("P434", validMbid, job);
    }
    return emptyLore("no_verified_match");
  }

  async lookupAlbumLore({ albumTitle = "", artistName = "", spotifyAlbumId = "" } = {}, job = {}) {
    void albumTitle;
    void artistName;
    if (job?.cancelled) return emptyLore("cancelled");
    const albumId = extractSpotifyAlbumId(spotifyAlbumId);
    if (!albumId) {
      return emptyLore("no_verified_match");
    }
    return this._resolveViaWikidata("P2207", albumId, job);
  }
}

export async function lookupArtistLore(params, optionsOrJob = {}) {
  if (optionsOrJob && typeof optionsOrJob.request === "function") {
    const client = new OpenKnowledgeClient(optionsOrJob);
    return client.lookupArtistLore(params, optionsOrJob.job);
  }
  const client = new OpenKnowledgeClient({
    request: params?.request,
    storage: params?.storage,
    cache: params?.cache,
    clock: params?.clock,
    maxCacheEntries: params?.maxCacheEntries,
  });
  return client.lookupArtistLore(params, optionsOrJob);
}

export async function lookupAlbumLore(params, optionsOrJob = {}) {
  if (optionsOrJob && typeof optionsOrJob.request === "function") {
    const client = new OpenKnowledgeClient(optionsOrJob);
    return client.lookupAlbumLore(params, optionsOrJob.job);
  }
  const client = new OpenKnowledgeClient({
    request: params?.request,
    storage: params?.storage,
    cache: params?.cache,
    clock: params?.clock,
    maxCacheEntries: params?.maxCacheEntries,
  });
  return client.lookupAlbumLore(params, optionsOrJob);
}
