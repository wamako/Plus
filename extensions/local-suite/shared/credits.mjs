import { clean } from "./model.mjs";

const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;
const ARTIST_URI_RE = /^spotify:artist:[A-Za-z0-9]{22}$/;
const PLAYLIST_INDEX_CACHE_KEY = "@suite/playlist-index-v1";
const PLAYLIST_INDEX_TTL_MS = 15 * 60 * 1000;
const hasOwn = (obj, key) => Boolean(obj && Object.prototype.hasOwnProperty.call(obj, key));

const PRODUCER_ROLE_RE = /\b(produced\s+by|(?:co[-\s]?|executive\s+|vocal\s+|associate\s+|additional\s+|music\s+)?producer|additional\s+production)\b|^production$/i;
const WRITER_ROLE_RE = /\b(written\s+by|song[-\s]?writer|writer|composer|lyricist|lyrics\s+by|music\s+by|composition|co[-\s]?writer|author)\b/i;

const AUTH_STOP_REASONS = new Set(["http_401", "http_403", "session_not_ready"]);
const VALID_RESULT_STATUSES = new Set([
  "LOADED",
  "CONFIRMED_EMPTY",
  "UNSUPPORTED",
  "TRANSIENT_FAILURE",
]);
const RETRYABLE_UNSUPPORTED_REASONS = new Set([
  "entry_missing",
  "batch_rejected",
  "attribution_mismatch",
  "malformed_response",
]);

export const CREDIT_ROLE_SCOPES = [
  ["producers_writers", "Producers & Writers"],
  ["producers", "Producers"],
  ["writers", "Writers / Songwriters"],
  ["all", "All Credits"],
];

let scanCounter = 0;

function nextScanId() {
  scanCounter += 1;
  return `credits_${scanCounter}_${Math.random().toString(36).slice(2, 8)}`;
}

const defaultWait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export function isValidTrackUri(uri) {
  return typeof uri === "string" && TRACK_URI_RE.test(uri.trim());
}

export function normalizeArtistUri(raw) {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  return ARTIST_URI_RE.test(trimmed) ? trimmed : "";
}

export function contributorKey(contributor) {
  const artistUri = normalizeArtistUri(contributor?.artistUri);
  if (artistUri) return `uri:${artistUri}`;
  return `name:${clean(contributor?.name || "")}`;
}

export function isProducerRole(text) {
  const value = String(text || "").trim();
  if (!value) return false;
  if (/\bproduction\s+(?:assistant|coordinator|manager|accountant)\b/i.test(value)) {
    return false;
  }
  return PRODUCER_ROLE_RE.test(value);
}

export function isWriterRole(text) {
  const value = String(text || "").trim();
  if (!value) return false;
  return WRITER_ROLE_RE.test(value);
}

function addRoleTag(targetList, tag) {
  const trimmed = String(tag || "").trim();
  if (!trimmed) return;
  const lower = trimmed.toLowerCase();
  if (!targetList.some((existing) => existing.toLowerCase() === lower)) {
    targetList.push(trimmed);
  }
}

function pushMatchedContributor(list, byKey, entry, matchedRoleLabel) {
  const key = contributorKey(entry);
  if (!key || key === "name:") return;
  const existing = byKey.get(key);
  if (!existing) {
    const roles = [];
    if (matchedRoleLabel) addRoleTag(roles, matchedRoleLabel);
    const created = { ...entry, key, roles };
    byKey.set(key, created);
    list.push(created);
    return;
  }
  if (!existing.linkable && entry.linkable && entry.artistUri) {
    existing.artistUri = entry.artistUri;
    existing.linkable = true;
  }
  if (entry.songwriter) existing.songwriter = true;
  if (matchedRoleLabel) addRoleTag(existing.roles, matchedRoleLabel);
}

function isPlainObject(value) {
  return Boolean(value && typeof value === "object" && !Array.isArray(value));
}

function isCanonicalTrackUri(uri) {
  return typeof uri === "string" && TRACK_URI_RE.test(uri);
}

function validateLoadedCreditsData(data) {
  if (!isPlainObject(data)) return false;
  if (typeof data.providerKind !== "string" || data.providerKind.trim().length === 0) {
    return false;
  }
  if (!Array.isArray(data.sources) || !data.sources.every((s) => typeof s === "string")) {
    return false;
  }
  if (!Array.isArray(data.roleGroups) || data.roleGroups.length === 0) {
    return false;
  }
  for (const group of data.roleGroups) {
    if (!isPlainObject(group)) return false;
    if (typeof group.title !== "string" || group.title.trim().length === 0) {
      return false;
    }
    if (!Array.isArray(group.contributors) || group.contributors.length === 0) {
      return false;
    }
    for (const contrib of group.contributors) {
      if (!isPlainObject(contrib)) return false;
      if (typeof contrib.name !== "string" || contrib.name.trim().length === 0) {
        return false;
      }
      if (typeof contrib.artistUri !== "string") {
        return false;
      }
      if (contrib.artistUri !== "" && !ARTIST_URI_RE.test(contrib.artistUri)) {
        return false;
      }
      if (typeof contrib.linkable !== "boolean") {
        return false;
      }
      if (contrib.linkable && contrib.artistUri === "") {
        return false;
      }
      if (typeof contrib.songwriter !== "boolean") {
        return false;
      }
      if (
        !Array.isArray(contrib.subroles) ||
        !contrib.subroles.every((sr) => typeof sr === "string" && sr.trim().length > 0)
      ) {
        return false;
      }
    }
  }
  return true;
}

function validateAttributedResult(expectedUri, raw) {
  if (!isPlainObject(raw)) {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (expectedUri) {
    if (
      !isCanonicalTrackUri(expectedUri) ||
      typeof raw.recordingUri !== "string" ||
      raw.recordingUri !== expectedUri
    ) {
      return { ok: false, reasonCode: "attribution_mismatch" };
    }
  } else if (!isCanonicalTrackUri(raw.recordingUri)) {
    return { ok: false, reasonCode: "attribution_mismatch" };
  }

  const status = typeof raw.status === "string" ? raw.status : "";
  if (!VALID_RESULT_STATUSES.has(status)) {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (raw.reasonCode !== undefined && typeof raw.reasonCode !== "string") {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (raw.userMessage !== undefined && typeof raw.userMessage !== "string") {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (raw.fromCache !== undefined && typeof raw.fromCache !== "boolean") {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (raw.rateLimited !== undefined && typeof raw.rateLimited !== "boolean") {
    return { ok: false, reasonCode: "malformed_response" };
  }
  if (
    raw.retryAfterMs !== undefined &&
    (typeof raw.retryAfterMs !== "number" ||
      !Number.isFinite(raw.retryAfterMs) ||
      raw.retryAfterMs < 0)
  ) {
    return { ok: false, reasonCode: "malformed_response" };
  }

  if (status === "LOADED") {
    if (!validateLoadedCreditsData(raw.data)) {
      return { ok: false, reasonCode: "malformed_response" };
    }
  } else {
    // CONFIRMED_EMPTY, UNSUPPORTED, and TRANSIENT_FAILURE must never carry populated credits data.
    if (raw.data !== undefined && raw.data !== null) {
      return { ok: false, reasonCode: "malformed_response" };
    }
    if (raw.roleGroups !== undefined || raw.contributors !== undefined) {
      return { ok: false, reasonCode: "malformed_response" };
    }
  }
  return { ok: true, reasonCode: "" };
}

function makeRejectedAttributionResult(uri, reasonCode, rateLimited = false) {
  return {
    status: "UNSUPPORTED",
    recordingUri: uri,
    reasonCode,
    userMessage:
      reasonCode === "attribution_mismatch"
        ? "Credits response recording URI did not match this track."
        : "Credits response payload was malformed.",
    fromCache: false,
    retryAfterMs: 0,
    rateLimited: Boolean(rateLimited),
  };
}

/**
 * Classifies one native Credits lookup result into conservative role buckets without
 * inventing confirmed-empty status from missing producer/writer credits alone.
 * When {@code expectedUri} is provided, strictly validates {@code lookupResult.recordingUri === expectedUri}.
 */
export function extractTrackCredits(lookupResult, expectedUri = "") {
  const normalizedExpected = typeof expectedUri === "string" ? expectedUri.trim() : "";
  if (lookupResult === null || lookupResult === undefined) {
    return {
      status: "UNSCANNED",
      bucket: "unscanned",
      recordingUri: normalizedExpected,
      reasonCode: "",
      userMessage: "",
      fromCache: false,
      retryable: false,
      rateLimited: false,
      retryAfterMs: 0,
      producers: [],
      writers: [],
      allContributors: [],
      sources: [],
      providerKind: "",
    };
  }

  const validation = validateAttributedResult(normalizedExpected, lookupResult);
  if (!validation.ok) {
    return {
      status: "UNSUPPORTED",
      bucket: "failed_or_unsupported",
      recordingUri: normalizedExpected,
      reasonCode: validation.reasonCode,
      userMessage:
        validation.reasonCode === "attribution_mismatch"
          ? "Credits response recording URI did not match this track."
          : "Credits response payload was malformed.",
      fromCache: false,
      retryable: true,
      rateLimited: Boolean(isPlainObject(lookupResult) && lookupResult.rateLimited),
      retryAfterMs: 0,
      producers: [],
      writers: [],
      allContributors: [],
      sources: [],
      providerKind: "",
    };
  }

  const status = String(lookupResult.status);
  const recordingUri = isValidTrackUri(lookupResult.recordingUri) ? lookupResult.recordingUri.trim() : "";
  const reasonCode = String(lookupResult.reasonCode || "");
  const userMessage = String(lookupResult.userMessage || "");
  const fromCache = Boolean(lookupResult.fromCache);
  const rateLimited = Boolean(lookupResult.rateLimited);
  const retryAfterMs = Math.max(0, Number(lookupResult.retryAfterMs) || 0);

  if (status === "LOADED" && lookupResult.data && Array.isArray(lookupResult.data.roleGroups)) {
    const producers = [];
    const producerByKey = new Map();
    const writers = [];
    const writerByKey = new Map();
    const allContributors = [];
    const allByKey = new Map();

    for (const group of lookupResult.data.roleGroups) {
      const groupTitle = String(group?.title || "").trim();
      const contributors = Array.isArray(group?.contributors) ? group.contributors : [];
      const groupProducer = isProducerRole(groupTitle);
      const groupWriter = isWriterRole(groupTitle);

      for (const rawContrib of contributors) {
        const name = String(rawContrib?.name || "").trim();
        if (!name) continue;
        const artistUri = normalizeArtistUri(rawContrib?.artistUri);
        const linkable = Boolean(rawContrib?.linkable && artistUri);
        const subroles = Array.isArray(rawContrib?.subroles)
          ? rawContrib.subroles.map((s) => String(s || "").trim()).filter(Boolean)
          : [];
        const songwriter = Boolean(rawContrib?.songwriter);

        const baseEntry = {
          name,
          artistUri,
          linkable,
          songwriter,
          subroles,
        };

        const roleLabel = subroles.length ? `${groupTitle || "Credit"} (${subroles.join(", ")})` : (groupTitle || "Credit");
        pushMatchedContributor(allContributors, allByKey, baseEntry, roleLabel);

        const matchedSubProducer = subroles.filter(isProducerRole);
        if (groupProducer || matchedSubProducer.length > 0) {
          pushMatchedContributor(
            producers,
            producerByKey,
            baseEntry,
            matchedSubProducer[0] || groupTitle || "Producer",
          );
        }

        const matchedSubWriter = subroles.filter(isWriterRole);
        if (songwriter || groupWriter || matchedSubWriter.length > 0) {
          pushMatchedContributor(
            writers,
            writerByKey,
            baseEntry,
            matchedSubWriter[0] || (groupWriter ? groupTitle : "Songwriter"),
          );
        }
      }
    }

    const bucket = producers.length > 0 || writers.length > 0
      ? "resolved_with_roles"
      : "resolved_without_producer_writer";

    return {
      status,
      bucket,
      recordingUri,
      reasonCode,
      userMessage,
      fromCache,
      retryable: false,
      rateLimited,
      retryAfterMs,
      producers,
      writers,
      allContributors,
      sources: Array.isArray(lookupResult.data.sources) ? lookupResult.data.sources : [],
      providerKind: String(lookupResult.data.providerKind || ""),
    };
  }

  if (status === "CONFIRMED_EMPTY") {
    return {
      status,
      bucket: "confirmed_empty",
      recordingUri,
      reasonCode: reasonCode || "empty",
      userMessage,
      fromCache,
      retryable: false,
      rateLimited,
      retryAfterMs,
      producers: [],
      writers: [],
      allContributors: [],
      sources: [],
      providerKind: "",
    };
  }

  const retryable =
    status === "TRANSIENT_FAILURE" ||
    RETRYABLE_UNSUPPORTED_REASONS.has(reasonCode);

  return {
    status,
    bucket: "failed_or_unsupported",
    recordingUri,
    reasonCode,
    userMessage,
    fromCache,
    retryable,
    rateLimited,
    retryAfterMs,
    producers: [],
    writers: [],
    allContributors: [],
    sources: [],
    providerKind: "",
  };
}

function contributorsForScope(extracted, roleScope) {
  if (!extracted || (extracted.bucket !== "resolved_with_roles" && extracted.bucket !== "resolved_without_producer_writer")) {
    return [];
  }
  if (roleScope === "producers") return extracted.producers;
  if (roleScope === "writers") return extracted.writers;
  if (roleScope === "all") return extracted.allContributors;
  // Default: producers_writers
  const combined = [];
  const byKey = new Map();
  for (const p of extracted.producers) {
    pushMatchedContributor(combined, byKey, p, p.roles?.[0] || "Producer");
  }
  for (const w of extracted.writers) {
    pushMatchedContributor(combined, byKey, w, w.roles?.[0] || "Songwriter");
  }
  return combined;
}

export function formatTrackCreditsSummary(lookupResult, roleScope = "producers_writers", expectedUri = "") {
  const extracted = extractTrackCredits(lookupResult, expectedUri);
  if (extracted.bucket === "unscanned") return "";
  if (extracted.bucket === "confirmed_empty") return "Credits: No credits listed";
  if (extracted.bucket === "failed_or_unsupported") {
    return `Credits unavailable (${extracted.reasonCode || "unsupported"})`;
  }
  const prodNames = extracted.producers.map((p) => p.name);
  const writerNames = extracted.writers.map((w) => w.name);
  if (roleScope === "producers") {
    return prodNames.length
      ? `Produced by: ${prodNames.join(", ")}`
      : "Credits loaded (no producer role listed)";
  }
  if (roleScope === "writers") {
    return writerNames.length
      ? `Written by: ${writerNames.join(", ")}`
      : "Credits loaded (no writer role listed)";
  }
  if (roleScope === "all") {
    const names = extracted.allContributors.map((c) => `${c.name}${c.roles?.[0] ? ` (${c.roles[0]})` : ""}`);
    return names.length ? `Credits: ${names.slice(0, 6).join(", ")}` : "Credits loaded";
  }
  const parts = [];
  if (prodNames.length) parts.push(`Produced by ${prodNames.join(", ")}`);
  if (writerNames.length) parts.push(`Written by ${writerNames.join(", ")}`);
  if (!parts.length) return "Credits loaded (no producer/writer roles listed)";
  return parts.join(" · ");
}

/**
 * Computes separate coverage counts across unique tracks and occurrences with an explicit
 * incomplete-coverage notice whenever any track lacks verified producer/writer coverage.
 * @param {any[]} [tracks]
 * @param {Record<string, any>} [resultsByUri]
 * @param {any} [meta]
 */
export function summarizeCreditsCoverage(tracks = [], resultsByUri = {}, meta = {}) {
  const list = Array.isArray(tracks) ? tracks : [];
  const uniqueInvalid = [];
  const seenInvalid = new Set();
  const uniqueValid = [];
  const seen = new Set();

  for (const track of list) {
    const uri = typeof track?.uri === "string" ? track.uri.trim() : "";
    if (!isValidTrackUri(uri)) {
      const invalidKey = uri || "(invalid)";
      if (!seenInvalid.has(invalidKey)) {
        seenInvalid.add(invalidKey);
        uniqueInvalid.push(invalidKey);
      }
      continue;
    }
    if (!seen.has(uri)) {
      seen.add(uri);
      uniqueValid.push(uri);
    }
  }

  const hasScanActivity = Boolean(
    meta?.hasScanned ||
    meta?.stopReason ||
    Number(meta?.cacheHits) > 0 ||
    Number(meta?.networkFetched) > 0 ||
    (resultsByUri && Object.keys(resultsByUri).length > 0),
  );

  let resolvedWithRoles = 0;
  let resolvedWithoutProducerWriter = 0;
  let confirmedEmpty = 0;
  let failedOrUnsupported = hasScanActivity ? uniqueInvalid.length : 0;
  let unscanned = hasScanActivity ? 0 : uniqueInvalid.length;
  const retryableUris = [];
  const reasonCountMap = Object.create(null);

  if (hasScanActivity && uniqueInvalid.length) {
    reasonCountMap.invalid_uri = uniqueInvalid.length;
  }

  for (const uri of uniqueValid) {
    const raw = hasOwn(resultsByUri, uri) ? resultsByUri[uri] : null;
    if (!raw) {
      unscanned++;
      continue;
    }
    const extracted = extractTrackCredits(raw, uri);
    if (extracted.bucket === "resolved_with_roles") {
      resolvedWithRoles++;
    } else if (extracted.bucket === "resolved_without_producer_writer") {
      resolvedWithoutProducerWriter++;
    } else if (extracted.bucket === "confirmed_empty") {
      confirmedEmpty++;
    } else if (extracted.bucket === "failed_or_unsupported") {
      failedOrUnsupported++;
      const code = extracted.reasonCode || "unsupported";
      reasonCountMap[code] = (reasonCountMap[code] || 0) + 1;
      if (extracted.retryable) retryableUris.push(uri);
    } else {
      unscanned++;
    }
  }

  const reasonCounts = {};
  for (const [code, count] of Object.entries(reasonCountMap)) {
    Object.defineProperty(reasonCounts, code, {
      value: count,
      enumerable: true,
      configurable: true,
      writable: true,
    });
  }

  const totalUnique = uniqueValid.length + uniqueInvalid.length;
  const scannedUnique = totalUnique - unscanned;
  const isIncomplete =
    unscanned > 0 ||
    failedOrUnsupported > 0 ||
    resolvedWithoutProducerWriter > 0;

  let coverageNotice = "";
  if (hasScanActivity) {
    const notices = [];
    if (unscanned > 0) notices.push(`${unscanned} unscanned`);
    if (failedOrUnsupported > 0) notices.push(`${failedOrUnsupported} failed/unsupported`);
    if (resolvedWithoutProducerWriter > 0) {
      notices.push(`${resolvedWithoutProducerWriter} loaded without producer/writer roles`);
    }

    if (meta.stopReason === "rate_limited") {
      const waitSec = Math.max(1, Math.ceil((Number(meta.retryAfterMs) || 30000) / 1000));
      notices.push(`paused on Spotify 429 rate limit (~${waitSec}s cooldown)`);
    } else if (meta.stopReason === "cancelled") {
      notices.push("stopped by user");
    } else if (meta.stopReason && AUTH_STOP_REASONS.has(meta.stopReason)) {
      notices.push(`stopped on ${meta.stopReason}`);
    } else if (meta.stopReason === "credits_api_unavailable") {
      notices.push("native Credits bridge unavailable in this host");
    }
    if (meta.batchDowngraded) {
      notices.push("fell back to single-track requests after multi-track batch rejection");
    }

    if (notices.length) {
      coverageNotice = `Incomplete coverage (${notices.join("; ")}). Missing or unscanned tracks are not treated as having no credits.`;
    }
  }

  return {
    totalOccurrences: list.length,
    uniqueTracks: totalUnique,
    duplicateOccurrences: Math.max(0, list.length - totalUnique),
    scannedUnique,
    resolvedWithRoles,
    resolvedWithoutProducerWriter,
    confirmedEmpty,
    failedOrUnsupported,
    unscanned,
    cacheHits: Math.max(0, Number(meta.cacheHits) || 0),
    networkFetched: Math.max(0, Number(meta.networkFetched) || 0),
    retryableUris,
    reasonCounts,
    isIncomplete,
    coverageNotice,
    stopReason: String(meta.stopReason || ""),
    rateLimited: Boolean(meta.rateLimited),
    retryAfterMs: Math.max(0, Number(meta.retryAfterMs) || 0),
    batchDowngraded: Boolean(meta.batchDowngraded),
  };
}

/**
 * Aggregates contributors across playlist tracks for the chosen role scope, keying by
 * validated artist URI when present so homonymous artists remain isolated.
 */
export function buildContributorIndex(tracks = [], resultsByUri = {}, roleScope = "producers_writers") {
  const list = Array.isArray(tracks) ? tracks : [];
  const indexMap = new Map();

  for (const track of list) {
    const uri = typeof track?.uri === "string" ? track.uri.trim() : "";
    if (!isValidTrackUri(uri)) continue;
    const raw = hasOwn(resultsByUri, uri) ? resultsByUri[uri] : null;
    if (!raw) continue;

    const extracted = extractTrackCredits(raw, uri);
    const contributors = contributorsForScope(extracted, roleScope);
    const seenOnThisOccurrence = new Set();

    for (const c of contributors) {
      if (seenOnThisOccurrence.has(c.key)) continue;
      seenOnThisOccurrence.add(c.key);
      let agg = indexMap.get(c.key);
      if (!agg) {
        agg = {
          key: c.key,
          name: c.name,
          artistUri: c.artistUri,
          linkable: c.linkable,
          songwriter: Boolean(c.songwriter),
          roles: [],
          tracksMatched: 0,
          uniqueTrackUris: new Set(),
        };
        indexMap.set(c.key, agg);
      }
      if (!agg.linkable && c.linkable && c.artistUri) {
        agg.artistUri = c.artistUri;
        agg.linkable = true;
      }
      if (c.songwriter) agg.songwriter = true;
      for (const r of c.roles || []) addRoleTag(agg.roles, r);
      agg.tracksMatched += 1;
      agg.uniqueTrackUris.add(uri);
    }
  }

  return [...indexMap.values()]
    .map((agg) => ({
      key: agg.key,
      name: agg.name,
      artistUri: agg.artistUri,
      linkable: agg.linkable,
      songwriter: agg.songwriter,
      roles: agg.roles,
      tracksMatched: agg.tracksMatched,
      uniqueTracksMatched: agg.uniqueTrackUris.size,
      trackUris: [...agg.uniqueTrackUris],
    }))
    .sort(
      (a, b) =>
        b.tracksMatched - a.tracksMatched ||
        b.uniqueTracksMatched - a.uniqueTracksMatched ||
        a.name.localeCompare(b.name),
    );
}

/**
 * Filters playlist rows by selected contributors and/or free-text contributor/role query
 * while strictly preserving original playlist order and duplicate track occurrences.
 * @param {any[]} tracks
 * @param {Record<string, any>} resultsByUri
 * @param {{ roleScope?: string, selectedContributorKeys?: string[], query?: string }} [filter]
 */
export function filterTracksByCredits(
  tracks = [],
  resultsByUri = {},
  { roleScope = "producers_writers", selectedContributorKeys = [], query = "" } = {},
) {
  const list = Array.isArray(tracks) ? tracks : [];
  const selectedKeys = new Set(Array.isArray(selectedContributorKeys) ? selectedContributorKeys : []);
  const cleanQuery = clean(query || "");
  const hasFilter = selectedKeys.size > 0 || Boolean(cleanQuery);

  const output = [];
  for (const track of list) {
    const uri = typeof track?.uri === "string" ? track.uri.trim() : "";
    const raw = isValidTrackUri(uri) && hasOwn(resultsByUri, uri) ? resultsByUri[uri] : null;
    const summary = raw ? formatTrackCreditsSummary(raw, roleScope, uri) : "";
    const enriched = summary ? { ...track, creditsSummary: summary } : track;

    if (!hasFilter) {
      output.push(enriched);
      continue;
    }

    if (!raw) continue;
    const extracted = extractTrackCredits(raw, uri);
    const scoped = contributorsForScope(extracted, roleScope);
    if (!scoped.length) continue;

    if (selectedKeys.size > 0 && !scoped.some((c) => selectedKeys.has(c.key))) {
      continue;
    }
    if (cleanQuery) {
      const queryMatch = scoped.some(
        (c) =>
          clean(c.name).includes(cleanQuery) ||
          (c.roles || []).some((r) => clean(r).includes(cleanQuery)),
      );
      if (!queryMatch) continue;
    }
    output.push(enriched);
  }
  return output;
}

/**
 * Explicitly starts or resumes a cancellable, bounded batch scan of playlist track credits
 * through the native {@code api.Credits} bridge.
 * @param {any} api
 * @param {any[]} [tracks]
 * @param {{
 *   job?: any,
 *   progress?: ((text: string) => void) | null,
 *   onPartial?: ((snapshot: any) => void) | null,
 *   onActiveScanId?: ((scanId: string) => void) | null,
 *   previousResultsByUri?: Record<string, any>,
 *   previousMeta?: any,
 *   targetUris?: string[] | Set<string> | null,
 *   maxTracks?: number,
 *   batchSize?: number,
 *   paceMs?: number,
 *   forceRefresh?: boolean,
 *   wait?: (ms: number) => Promise<any>,
 * }} [options]
 */
export async function scanPlaylistCredits(api, tracks = [], options = {}) {
  const {
    job = {},
    progress = null,
    onPartial = null,
    onActiveScanId = null,
    previousResultsByUri = {},
    previousMeta = null,
    targetUris = null,
    maxTracks = 100,
    batchSize = 10,
    paceMs = 250,
    forceRefresh = false,
    wait = defaultWait,
  } = options || {};

  const resultsByUri = {};
  if (isPlainObject(previousResultsByUri)) {
    for (const [key, val] of Object.entries(previousResultsByUri)) {
      if (isCanonicalTrackUri(key)) {
        const prevCheck = validateAttributedResult(key, val);
        resultsByUri[key] = prevCheck.ok
          ? val
          : makeRejectedAttributionResult(key, prevCheck.reasonCode, Boolean(isPlainObject(val) && val.rateLimited));
      } else if (key && !isValidTrackUri(key) && isPlainObject(val)) {
        Object.defineProperty(resultsByUri, key, {
          value: val,
          enumerable: true,
          writable: true,
          configurable: true,
        });
      }
    }
  }
  let cacheHits = Math.max(0, Number(previousMeta?.cacheHits) || 0);
  let networkFetched = Math.max(0, Number(previousMeta?.networkFetched) || 0);
  let stopReason = "";
  let rateLimited = false;
  let retryAfterMs = 0;
  let batchDowngraded = false;
  let activeScanId = "";

  const emitSnapshot = () => {
    const coverage = summarizeCreditsCoverage(tracks, resultsByUri, {
      hasScanned: true,
      cacheHits,
      networkFetched,
      stopReason,
      rateLimited,
      retryAfterMs,
      batchDowngraded,
    });
    const snapshot = {
      resultsByUri: { ...resultsByUri },
      coverage,
      cancelled: stopReason === "cancelled" || Boolean(job?.cancelled),
    };
    onPartial?.(snapshot);
    return snapshot;
  };

  if (job?.cancelled) {
    stopReason = "cancelled";
    return emitSnapshot();
  }

  let caps = null;
  try {
    if (typeof api?.Credits?.capabilities === "function" && typeof api?.Credits?.fetchBatch === "function") {
      caps = await api.Credits.capabilities();
    }
  } catch {
    caps = null;
  }

  if (!isPlainObject(caps) || Number(caps.version) !== 1) {
    stopReason = "credits_api_unavailable";
    return emitSnapshot();
  }

  const orderedUnique = [];
  const seen = new Set();
  const targetSet = targetUris
    ? new Set(Array.isArray(targetUris) ? targetUris : [...targetUris])
    : null;

  for (const track of Array.isArray(tracks) ? tracks : []) {
    const uri = typeof track?.uri === "string" ? track.uri.trim() : "";
    if (!isValidTrackUri(uri)) {
      if (uri && !hasOwn(resultsByUri, uri)) {
        Object.defineProperty(resultsByUri, uri, {
          value: {
            status: "UNSUPPORTED",
            recordingUri: uri,
            reasonCode: "invalid_uri",
            userMessage: "Credits are only available for Spotify tracks.",
            fromCache: false,
            retryAfterMs: 0,
            rateLimited: false,
          },
          enumerable: true,
          writable: true,
          configurable: true,
        });
      }
      continue;
    }
    if (seen.has(uri)) continue;
    seen.add(uri);
    const existing = hasOwn(resultsByUri, uri) ? resultsByUri[uri] : null;
    if (targetSet) {
      if (!targetSet.has(uri)) continue;
      if (!forceRefresh && existing) {
        const existingValid = validateAttributedResult(uri, existing);
        if (
          existingValid.ok &&
          (existing.status === "LOADED" || existing.status === "CONFIRMED_EMPTY")
        ) {
          continue;
        }
      }
    } else if (!forceRefresh) {
      // Continuation mode ("Scan credits" / "Scan next unscanned") strictly selects
      // previously unscanned tracks so failed or unsupported tracks in earlier passes
      // never starve unscanned tracks beyond the 100-track pass cap.
      if (existing) {
        continue;
      }
    }
    orderedUnique.push(uri);
  }

  const cappedBudget = maxTracks === Infinity
    ? orderedUnique.length
    : Math.max(0, Math.floor(Number(maxTracks) || 0));
  const queue = orderedUnique.slice(0, cappedBudget);

  if (!queue.length) {
    return emitSnapshot();
  }

  const capsMaxBatch = Number.isFinite(Number(caps.maxBatchSize)) && Number(caps.maxBatchSize) >= 1
    ? Math.floor(Number(caps.maxBatchSize))
    : 20;
  const capsDefaultBatch = Number.isFinite(Number(caps.defaultBatchSize)) && Number(caps.defaultBatchSize) >= 1
    ? Math.floor(Number(caps.defaultBatchSize))
    : 10;
  let activeBatchSize = Math.max(
    1,
    Math.min(
      20,
      capsMaxBatch,
      Number.isFinite(Number(batchSize)) && Number(batchSize) >= 1
        ? Math.floor(Number(batchSize))
        : capsDefaultBatch,
    ),
  );

  const ingestChunkResults = (chunk, responseByUri, { cacheOnly = false, fallbackRateLimited = false } = {}) => {
    let batchAuthFailure = "";
    for (const uri of chunk) {
      const raw = hasOwn(responseByUri, uri) ? responseByUri[uri] : null;
      if (raw === null || raw === undefined) {
        if (!cacheOnly) {
          resultsByUri[uri] = {
            status: "UNSUPPORTED",
            recordingUri: uri,
            reasonCode: "entry_missing",
            userMessage: "Credits response omitted this track.",
            fromCache: false,
            retryAfterMs: 0,
            rateLimited: Boolean(fallbackRateLimited),
          };
        }
        continue;
      }
      if (
        isPlainObject(raw) &&
        raw.status === "TRANSIENT_FAILURE" &&
        raw.reasonCode === "cancelled"
      ) {
        continue;
      }
      const check = validateAttributedResult(uri, raw);
      if (!check.ok) {
        if (!cacheOnly) {
          resultsByUri[uri] = makeRejectedAttributionResult(
            uri,
            check.reasonCode,
            fallbackRateLimited,
          );
        }
        continue;
      }
      if (cacheOnly) {
        if (raw.fromCache && raw.status !== "TRANSIENT_FAILURE") {
          resultsByUri[uri] = raw;
        }
        continue;
      }
      resultsByUri[uri] = raw;
      if (!batchAuthFailure && AUTH_STOP_REASONS.has(raw.reasonCode)) {
        batchAuthFailure = raw.reasonCode;
      }
    }
    return batchAuthFailure;
  };

  let cursor = 0;
  while (cursor < queue.length) {
    if (job?.cancelled) {
      stopReason = "cancelled";
      break;
    }

    const chunk = queue.slice(cursor, cursor + activeBatchSize);
    cursor += chunk.length;
    progress?.(
      `Scanning credits (${Math.min(cursor, queue.length)} of ${queue.length} tracks in this pass)…`,
    );

    activeScanId = nextScanId();
    onActiveScanId?.(activeScanId);
    let response;
    try {
      response = await api.Credits.fetchBatch({
        scanId: activeScanId,
        uris: chunk,
        forceRefresh: Boolean(forceRefresh),
      });
    } catch (error) {
      // Account for bridge.js's 30-second requestApi timeout (or concurrent abort) by
      // explicitly cancelling the native scanId so an orphaned queued/running batch is disposed.
      try {
        api?.Credits?.cancel?.(activeScanId)?.catch?.(() => {});
      } catch {
        // Ignore bridge cancel unavailability on error path.
      }
      if (job?.cancelled) {
        stopReason = "cancelled";
        break;
      }
      for (const uri of chunk) {
        resultsByUri[uri] = {
          status: "TRANSIENT_FAILURE",
          recordingUri: uri,
          reasonCode: "bridge_error",
          userMessage: error?.message || "Credits lookup failed cleanly.",
          fromCache: false,
          retryAfterMs: 0,
          rateLimited: false,
        };
      }
      emitSnapshot();
      continue;
    } finally {
      onActiveScanId?.("");
    }

    if (!isPlainObject(response)) {
      if (job?.cancelled) {
        stopReason = "cancelled";
        break;
      }
      for (const uri of chunk) {
        resultsByUri[uri] = {
          status: "TRANSIENT_FAILURE",
          recordingUri: uri,
          reasonCode: "bridge_error",
          userMessage: "Native Credits bridge returned an invalid response envelope.",
          fromCache: false,
          retryAfterMs: 0,
          rateLimited: false,
        };
      }
      emitSnapshot();
      continue;
    }

    const responseByUri = isPlainObject(response.resultsByUri) ? response.resultsByUri : {};
    const responseRateLimited = Boolean(response.rateLimited);

    if (response.cancelled) {
      cacheHits += Math.max(0, Number(response.cacheHits) || 0);
      ingestChunkResults(chunk, responseByUri, {
        cacheOnly: true,
        fallbackRateLimited: responseRateLimited,
      });
      if (responseRateLimited) {
        rateLimited = true;
        retryAfterMs = Math.max(retryAfterMs, Number(response.retryAfterMs) || 30000);
      }
      stopReason = "cancelled";
      break;
    }

    // 429 rate-limit strictly takes precedence over batchRejected downgrade,
    // auth-failure classification, and any further scheduling.
    if (responseRateLimited) {
      cacheHits += Math.max(0, Number(response.cacheHits) || 0);
      networkFetched += Math.max(0, Number(response.networkFetched) || 0);
      ingestChunkResults(chunk, responseByUri, {
        cacheOnly: false,
        fallbackRateLimited: true,
      });
      rateLimited = true;
      retryAfterMs = Math.max(retryAfterMs, Number(response.retryAfterMs) || 30000);
      stopReason = "rate_limited";
      emitSnapshot();
      break;
    }

    if (response.batchRejected && chunk.length > 1 && !batchDowngraded) {
      if (job?.cancelled) {
        stopReason = "cancelled";
        break;
      }
      batchDowngraded = true;
      activeBatchSize = 1;
      cursor -= chunk.length;
      continue;
    }

    cacheHits += Math.max(0, Number(response.cacheHits) || 0);
    networkFetched += Math.max(0, Number(response.networkFetched) || 0);

    const batchAuthFailure = ingestChunkResults(chunk, responseByUri, {
      cacheOnly: false,
      fallbackRateLimited: false,
    });

    if (batchAuthFailure) {
      stopReason = batchAuthFailure;
      emitSnapshot();
      break;
    }

    if (job?.cancelled) {
      stopReason = "cancelled";
      break;
    }

    emitSnapshot();

    if (cursor < queue.length && paceMs > 0 && Number(response.networkFetched) > 0) {
      await wait(paceMs);
      if (job?.cancelled) {
        stopReason = "cancelled";
        break;
      }
    }
  }

  return emitSnapshot();
}

/**
 * Reads already-cached playlists from {@code @suite/playlist-index-v1} without issuing any network call.
 * Annotates each entry as a saved snapshot with freshness and completeness metadata so UI copy/queue
 * actions remain blocked until live membership is verified.
 */
export function readCachedPlaylists(storage, nowMs = Date.now()) {
  try {
    const raw = storage?.get?.(PLAYLIST_INDEX_CACHE_KEY);
    if (!raw || !Array.isArray(raw.playlists)) return [];
    const updatedAt = Number.isFinite(Number(raw.updatedAt)) && Number(raw.updatedAt) > 0
      ? Number(raw.updatedAt)
      : 0;
    const ageMs = updatedAt > 0 && nowMs >= updatedAt ? nowMs - updatedAt : Infinity;
    const isFresh = updatedAt > 0 && nowMs >= updatedAt && ageMs <= PLAYLIST_INDEX_TTL_MS;
    const out = [];
    for (const entry of raw.playlists) {
      if (!entry || typeof entry !== "object") continue;
      const uri = typeof entry.uri === "string" ? entry.uri.trim() : "";
      if (!/^spotify:playlist:[A-Za-z0-9]{22}$/.test(uri)) continue;
      const rawTracks = Array.isArray(entry.tracks) ? entry.tracks : [];
      const tracks = rawTracks.filter(
        (t) => t && typeof t === "object" && typeof t.uri === "string" && t.uri.trim().length > 0,
      );
      const declaredCount =
        Number.isInteger(Number(entry.count)) && Number(entry.count) >= 0
          ? Number(entry.count)
          : null;
      const isComplete =
        entry.complete !== false &&
        declaredCount !== null &&
        tracks.length === declaredCount &&
        tracks.length === rawTracks.length;
      out.push({
        uri,
        name: typeof entry.name === "string" && entry.name.trim() ? entry.name.trim() : uri,
        count: declaredCount !== null ? declaredCount : tracks.length,
        tracks,
        updatedAt,
        ageMs,
        isFresh,
        isComplete,
        snapshot: true,
      });
    }
    return out;
  } catch {
    return [];
  }
}
