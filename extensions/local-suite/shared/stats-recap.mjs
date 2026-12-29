import { clean, csv } from "./model.mjs";

export const RECAP_SCHEMA = "spotifyplus-local-recap-v1";
export const RECAP_WINDOWS = ["week", "month", "year", "all"];
export const AUDIO_FEATURES_CACHE_KEY = "@suite/audio-features-v1";
export const LISTENING_HISTORY_KEY = "listening-history-v1";

const DAY_MS = 86400000;
const MIN_ACTIVE_DAY_LISTEN_MS = 30000;
const WINDOW_DAYS = {
  week: 7,
  month: 30,
  year: 365,
};
const SENSITIVE_KEY_RE = /(?:token|secret|password|auth|accountKey|username|cookie|authorization)/i;
const SENSITIVE_VALUE_RE =
  /\b(?:Authorization\s*:\s*(?:Token|Bearer)\s+\S+|(?:Token|Bearer)\s+(?=[A-Za-z0-9._~+/=-]*(?:[0-9._~+/=-]|[A-Za-z]{16}))[A-Za-z0-9._~+/=-]{8,})/gi;

export function normalizeRecapWindow(window) {
  const key = String(window || "").trim().toLowerCase();
  return RECAP_WINDOWS.includes(key) ? key : "month";
}

function dayKeyFromMs(ms, utc) {
  const d = new Date(ms);
  const year = utc ? d.getUTCFullYear() : d.getFullYear();
  const month = (utc ? d.getUTCMonth() : d.getMonth()) + 1;
  const day = utc ? d.getUTCDate() : d.getDate();
  return `${year}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
}

function hourFromMs(ms, utc) {
  const d = new Date(ms);
  return utc ? d.getUTCHours() : d.getHours();
}

function dayKeyToUtcMs(dayKey) {
  const parts = String(dayKey).split("-").map(Number);
  if (parts.length !== 3 || parts.some((n) => !Number.isFinite(n))) return NaN;
  return Date.UTC(parts[0], parts[1] - 1, parts[2]);
}

function extractTrackId(uri) {
  const str = String(uri || "").trim();
  const m = /^spotify:track:([A-Za-z0-9]+)$/.exec(str);
  return m ? m[1] : "";
}

function trackKey(event) {
  const uri = String(event?.uri || "").trim();
  if (uri) return uri;
  const artist = clean(event?.artist);
  const title = clean(event?.title);
  if (!title && !artist) return "";
  return `${artist}:${title}`;
}

function finiteFeatureValue(value, min, max, strictMin = false) {
  if (value === null || value === undefined || value === "" || typeof value === "boolean") {
    return null;
  }
  const n = Number(value);
  if (!Number.isFinite(n)) return null;
  if (strictMin ? n <= min : n < min) return null;
  if (n > max) return null;
  return n;
}

function extractFeatureRecord(raw, nowMs) {
  if (!raw || typeof raw !== "object") return null;
  if (raw.miss === true) return null;
  if (raw.until !== undefined && raw.until !== null) {
    const until = Number(raw.until);
    if (Number.isFinite(until) && until <= nowMs) return null;
  }
  const candidate =
    raw.features && typeof raw.features === "object"
      ? raw.features
      : raw.value && typeof raw.value === "object"
        ? raw.value
        : raw.data && typeof raw.data === "object"
          ? raw.data
          : raw;
  const bpm = finiteFeatureValue(candidate.bpm ?? candidate.tempo, 0, 400, true);
  const energy = finiteFeatureValue(candidate.energy, 0, 1, false);
  const valence = finiteFeatureValue(candidate.valence, 0, 1, false);
  if (bpm === null && energy === null && valence === null) return null;
  return { bpm, energy, valence };
}

function extractAudioFeaturesLookup(rawCache, nowMs = Date.now()) {
  const map = new Map();
  if (!rawCache || typeof rawCache !== "object") return map;

  const ingest = (key, value) => {
    const rec = extractFeatureRecord(value, nowMs);
    if (!rec) return;
    const rawKey = String(key || value?.uri || value?.trackUri || value?.id || value?.trackId || "").trim();
    if (!rawKey) return;
    map.set(rawKey, rec);
    const id = extractTrackId(rawKey) || (rawKey.length === 22 && /^[A-Za-z0-9]+$/.test(rawKey) ? rawKey : "");
    if (id) {
      map.set(id, rec);
      map.set(`spotify:track:${id}`, rec);
    }
  };

  if (rawCache instanceof Map) {
    for (const [k, v] of rawCache.entries()) ingest(k, v);
    return map;
  }

  const container =
    rawCache.entries && typeof rawCache.entries === "object"
      ? rawCache.entries
      : rawCache.byTrackId && typeof rawCache.byTrackId === "object"
        ? rawCache.byTrackId
        : rawCache.tracks && typeof rawCache.tracks === "object"
          ? rawCache.tracks
          : rawCache.items && typeof rawCache.items === "object"
            ? rawCache.items
            : rawCache;

  if (Array.isArray(container)) {
    for (const item of container) ingest("", item);
  } else if (container && typeof container === "object") {
    for (const [k, v] of Object.entries(container)) {
      if (k === "version" || k === "updatedAt" || k === "schema") continue;
      ingest(k, v);
    }
  }
  return map;
}

function computeStreaks(activeDayKeys, nowMs, utc) {
  if (!activeDayKeys.length) {
    return { activeDays: 0, longestDays: 0, currentDays: 0 };
  }
  const sorted = [...activeDayKeys].sort();
  let longest = 1;
  let run = 1;
  for (let i = 1; i < sorted.length; i++) {
    const prevMs = dayKeyToUtcMs(sorted[i - 1]);
    const currMs = dayKeyToUtcMs(sorted[i]);
    if (currMs - prevMs === DAY_MS) {
      run++;
      if (run > longest) longest = run;
    } else if (currMs !== prevMs) {
      run = 1;
    }
  }

  const activeSet = new Set(sorted);
  const todayKey = dayKeyFromMs(nowMs, utc);
  const yesterdayKey = dayKeyFromMs(nowMs - DAY_MS, utc);
  let anchorMs = NaN;
  if (activeSet.has(todayKey)) anchorMs = dayKeyToUtcMs(todayKey);
  else if (activeSet.has(yesterdayKey)) anchorMs = dayKeyToUtcMs(yesterdayKey);

  let current = 0;
  if (Number.isFinite(anchorMs)) {
    let cursor = anchorMs;
    while (activeSet.has(dayKeyFromMs(cursor, true))) {
      current++;
      cursor -= DAY_MS;
    }
  }
  return { activeDays: sorted.length, longestDays: longest, currentDays: current };
}

function deriveMoodLabel(avgEnergy, avgValence) {
  if (avgEnergy === null && avgValence === null) return "Tempo-driven";
  const e = avgEnergy ?? 0.5;
  const v = avgValence ?? 0.5;
  if (e >= 0.65 && v >= 0.6) return "High-energy & upbeat";
  if (e >= 0.65 && v < 0.45) return "Driving & intense";
  if (e < 0.45 && v >= 0.6) return "Chill & sunny";
  if (e < 0.45 && v < 0.45) return "Mellow & reflective";
  return "Balanced mix";
}

function roundTo(value, decimals) {
  const factor = Math.pow(10, decimals);
  return Math.round(value * factor) / factor;
}

/**
 * Builds a private local listening recap and optional audio-feature taste summary
 * from ListeningTracker events. Pure and side-effect free.
 */
export function buildLocalRecap(
  events,
  {
    window = "month",
    nowMs = Date.now(),
    audioFeatures = null,
    topLimit = 10,
    rediscoveryGapDays = 30,
    utc = false,
  } = {},
) {
  const normalizedWindow = normalizeRecapWindow(window);
  const safeNow = Number.isFinite(Number(nowMs)) ? Number(nowMs) : Date.now();
  const limit = Math.max(1, Math.min(100, Number(topLimit) || 10));
  const after =
    normalizedWindow === "all"
      ? 0
      : Math.max(0, safeNow - WINDOW_DAYS[normalizedWindow] * DAY_MS);
  const before = safeNow + 1;

  const allValid = Array.isArray(events)
    ? events.filter((e) => e && Number.isFinite(Number(e.startedAt)) && Number(e.startedAt) > 0)
    : [];
  const inWindow = allValid.filter((e) => Number(e.startedAt) >= after && Number(e.startedAt) < before);

  let totalPlays = 0;
  let totalListenedMs = 0;
  const trackMap = new Map();
  const artistMap = new Map();
  const activeDaySet = new Set();
  const hours = Array.from({ length: 24 }, (_, hour) => ({ hour, plays: 0, listenedMs: 0 }));

  const featureLookup = extractAudioFeaturesLookup(audioFeatures, safeNow);
  let bpmSum = 0,
    bpmCount = 0,
    minBpm = Infinity,
    maxBpm = -Infinity;
  let energySum = 0,
    energyCount = 0;
  let valenceSum = 0,
    valenceCount = 0;
  let matchedPlays = 0;
  const matchedTrackKeys = new Set();

  for (const e of inWindow) {
    const ms = Math.max(0, Number(e.listenedMs) || 0);
    const qualified = Boolean(e.play);
    const startedAt = Number(e.startedAt);
    totalListenedMs += ms;
    if (qualified) totalPlays++;

    if (qualified || ms >= MIN_ACTIVE_DAY_LISTEN_MS) {
      activeDaySet.add(dayKeyFromMs(startedAt, utc));
    }
    if (qualified || ms > 0) {
      const hr = hourFromMs(startedAt, utc);
      if (hr >= 0 && hr < 24) {
        hours[hr].listenedMs += ms;
        if (qualified) hours[hr].plays++;
      }
    }

    const tKey = trackKey(e);
    if (tKey && (qualified || ms > 0)) {
      const existing = trackMap.get(tKey) || {
        uri: String(e.uri || ""),
        title: String(e.title || ""),
        artist: String(e.artist || ""),
        album: String(e.album || ""),
        plays: 0,
        listenedMs: 0,
      };
      if (qualified) existing.plays++;
      existing.listenedMs += ms;
      if (!existing.title && e.title) existing.title = String(e.title);
      if (!existing.artist && e.artist) existing.artist = String(e.artist);
      trackMap.set(tKey, existing);
    }

    const aKey = clean(e.artist);
    if (aKey && (qualified || ms > 0)) {
      const existing = artistMap.get(aKey) || {
        key: aKey,
        artist: String(e.artist || ""),
        plays: 0,
        listenedMs: 0,
        trackSet: new Set(),
      };
      if (qualified) {
        existing.plays++;
        if (tKey) existing.trackSet.add(tKey);
      }
      existing.listenedMs += ms;
      artistMap.set(aKey, existing);
    }

    if (qualified && featureLookup.size > 0) {
      const id = extractTrackId(e.uri);
      const feat = (id && featureLookup.get(id)) || (e.uri && featureLookup.get(String(e.uri))) || null;
      if (feat) {
        matchedPlays++;
        if (tKey) matchedTrackKeys.add(tKey);
        if (feat.bpm !== null) {
          bpmSum += feat.bpm;
          bpmCount++;
          if (feat.bpm < minBpm) minBpm = feat.bpm;
          if (feat.bpm > maxBpm) maxBpm = feat.bpm;
        }
        if (feat.energy !== null) {
          energySum += feat.energy;
          energyCount++;
        }
        if (feat.valence !== null) {
          valenceSum += feat.valence;
          valenceCount++;
        }
      }
    }
  }

  const qualifiedTrackEntries = [...trackMap.values()].filter((t) => t.plays > 0);
  const qualifiedArtistEntries = [...artistMap.values()].filter((a) => a.plays > 0);

  const topTracks = qualifiedTrackEntries
    .sort((a, b) => b.plays - a.plays || b.listenedMs - a.listenedMs || a.title.localeCompare(b.title))
    .slice(0, limit);

  const topArtists = qualifiedArtistEntries
    .map((a) => ({
      key: a.key,
      artist: a.artist,
      plays: a.plays,
      listenedMs: a.listenedMs,
      uniqueTracks: a.trackSet.size,
    }))
    .sort((a, b) => b.plays - a.plays || b.listenedMs - a.listenedMs || a.artist.localeCompare(b.artist))
    .slice(0, limit);

  const activeDayKeys = [...activeDaySet].sort();
  const streaks = computeStreaks(activeDayKeys, safeNow, utc);

  let peakHour = null;
  for (const bucket of hours) {
    if (bucket.listenedMs === 0 && bucket.plays === 0) continue;
    if (
      !peakHour ||
      bucket.listenedMs > peakHour.listenedMs ||
      (bucket.listenedMs === peakHour.listenedMs && bucket.plays > peakHour.plays)
    ) {
      peakHour = { ...bucket };
    }
  }

  // Rediscoveries: qualified plays in window preceded by a gap >= rediscoveryGapDays.
  const gapMsThreshold = Math.max(1, Number(rediscoveryGapDays) || 30) * DAY_MS;
  const historyByTrack = new Map();
  for (const e of allValid) {
    if (!e.play) continue;
    const tKey = trackKey(e);
    if (!tKey) continue;
    let list = historyByTrack.get(tKey);
    if (!list) {
      list = [];
      historyByTrack.set(tKey, list);
    }
    list.push(e);
  }

  const rediscoveries = [];
  for (const [, list] of historyByTrack.entries()) {
    if (list.length < 2) continue;
    list.sort((a, b) => Number(a.startedAt) - Number(b.startedAt));
    let bestGapMs = 0;
    let bestPrev = 0;
    let bestRediscovered = 0;
    let windowPlays = 0;
    let sample = list[list.length - 1];
    for (let i = 0; i < list.length; i++) {
      const ts = Number(list[i].startedAt);
      const inCurrentWindow = ts >= after && ts < before;
      if (inCurrentWindow) {
        windowPlays++;
        sample = list[i];
        if (i > 0) {
          const prevTs = Number(list[i - 1].startedAt);
          const gap = ts - prevTs;
          if (gap >= gapMsThreshold && gap > bestGapMs) {
            bestGapMs = gap;
            bestPrev = prevTs;
            bestRediscovered = ts;
          }
        }
      }
    }
    if (bestGapMs >= gapMsThreshold && windowPlays > 0) {
      rediscoveries.push({
        uri: String(sample.uri || ""),
        title: String(sample.title || ""),
        artist: String(sample.artist || ""),
        gapDays: Math.floor(bestGapMs / DAY_MS),
        previousPlayedAt: bestPrev,
        rediscoveredAt: bestRediscovered,
        windowPlays,
      });
    }
  }
  rediscoveries.sort(
    (a, b) => b.gapDays - a.gapDays || b.windowPlays - a.windowPlays || a.title.localeCompare(b.title),
  );

  let tasteSummary = null;
  if (matchedPlays > 0) {
    const avgBpm = bpmCount > 0 ? roundTo(bpmSum / bpmCount, 1) : null;
    const avgEnergy = energyCount > 0 ? roundTo(energySum / energyCount, 3) : null;
    const avgValence = valenceCount > 0 ? roundTo(valenceSum / valenceCount, 3) : null;
    tasteSummary = {
      avgBpm,
      minBpm: bpmCount > 0 ? roundTo(minBpm, 1) : null,
      maxBpm: bpmCount > 0 ? roundTo(maxBpm, 1) : null,
      avgEnergy,
      avgValence,
      matchedPlays,
      matchedTracks: matchedTrackKeys.size,
      coverageRatio: totalPlays > 0 ? roundTo(matchedPlays / totalPlays, 3) : 0,
      moodLabel: deriveMoodLabel(avgEnergy, avgValence),
    };
  }

  return {
    schema: RECAP_SCHEMA,
    window: normalizedWindow,
    generatedAt: safeNow,
    after,
    before,
    totalSessions: inWindow.length,
    totalPlays,
    totalListenedMs,
    uniqueTracks: qualifiedTrackEntries.length,
    uniqueArtists: qualifiedArtistEntries.length,
    activeDays: streaks.activeDays,
    activeDayKeys,
    streaks,
    hours,
    peakHour,
    topTracks,
    topArtists,
    rediscoveries: rediscoveries.slice(0, limit),
    tasteSummary,
  };
}

function redactValue(value) {
  if (typeof value === "string") {
    return value.replace(SENSITIVE_VALUE_RE, "[redacted]");
  }
  if (Array.isArray(value)) {
    return value.map(redactValue);
  }
  if (value && typeof value === "object") {
    const out = {};
    for (const key of Object.keys(value)) {
      if (SENSITIVE_KEY_RE.test(key)) continue;
      out[key] = redactValue(value[key]);
    }
    return out;
  }
  return value;
}

export function exportRecapJson(recap) {
  const safe = redactValue({
    schema: RECAP_SCHEMA,
    window: normalizeRecapWindow(recap?.window),
    generatedAt: Number(recap?.generatedAt) || 0,
    summary: {
      totalSessions: Number(recap?.totalSessions) || 0,
      totalPlays: Number(recap?.totalPlays) || 0,
      totalListenedMs: Number(recap?.totalListenedMs) || 0,
      uniqueTracks: Number(recap?.uniqueTracks) || 0,
      uniqueArtists: Number(recap?.uniqueArtists) || 0,
      activeDays: Number(recap?.activeDays) || 0,
      currentStreakDays: Number(recap?.streaks?.currentDays) || 0,
      longestStreakDays: Number(recap?.streaks?.longestDays) || 0,
      peakHour: recap?.peakHour ? recap.peakHour.hour : null,
    },
    hours: Array.isArray(recap?.hours) ? recap.hours : [],
    topTracks: Array.isArray(recap?.topTracks) ? recap.topTracks : [],
    topArtists: Array.isArray(recap?.topArtists) ? recap.topArtists : [],
    rediscoveries: Array.isArray(recap?.rediscoveries) ? recap.rediscoveries : [],
    tasteSummary: recap?.tasteSummary || null,
  });
  return JSON.stringify(safe, null, 2);
}

export function exportRecapCsv(recap) {
  const rows = [];
  const win = normalizeRecapWindow(recap?.window);
  rows.push({
    section: "summary",
    rank: "",
    title: `Recap (${win})`,
    artist: "",
    uri: "",
    plays: Number(recap?.totalPlays) || 0,
    listenedMs: Number(recap?.totalListenedMs) || 0,
    detail: `uniqueTracks=${Number(recap?.uniqueTracks) || 0}; uniqueArtists=${Number(recap?.uniqueArtists) || 0}; activeDays=${Number(recap?.activeDays) || 0}; longestStreak=${Number(recap?.streaks?.longestDays) || 0}; currentStreak=${Number(recap?.streaks?.currentDays) || 0}; peakHour=${recap?.peakHour ? recap.peakHour.hour : "none"}`,
  });
  if (recap?.tasteSummary) {
    const t = recap.tasteSummary;
    rows.push({
      section: "taste_summary",
      rank: "",
      title: String(t.moodLabel || ""),
      artist: "",
      uri: "",
      plays: Number(t.matchedPlays) || 0,
      listenedMs: "",
      detail: `avgBpm=${t.avgBpm ?? ""}; avgEnergy=${t.avgEnergy ?? ""}; avgValence=${t.avgValence ?? ""}; coverage=${t.coverageRatio ?? 0}`,
    });
  }
  const tracks = Array.isArray(recap?.topTracks) ? recap.topTracks : [];
  tracks.forEach((t, i) => {
    rows.push({
      section: "top_track",
      rank: i + 1,
      title: redactValue(String(t.title || "")),
      artist: redactValue(String(t.artist || "")),
      uri: String(t.uri || ""),
      plays: Number(t.plays) || 0,
      listenedMs: Number(t.listenedMs) || 0,
      detail: redactValue(String(t.album || "")),
    });
  });
  const artists = Array.isArray(recap?.topArtists) ? recap.topArtists : [];
  artists.forEach((a, i) => {
    rows.push({
      section: "top_artist",
      rank: i + 1,
      title: "",
      artist: redactValue(String(a.artist || "")),
      uri: "",
      plays: Number(a.plays) || 0,
      listenedMs: Number(a.listenedMs) || 0,
      detail: `uniqueTracks=${Number(a.uniqueTracks) || 0}`,
    });
  });
  const rediscoveries = Array.isArray(recap?.rediscoveries) ? recap.rediscoveries : [];
  rediscoveries.forEach((r, i) => {
    rows.push({
      section: "rediscovery",
      rank: i + 1,
      title: redactValue(String(r.title || "")),
      artist: redactValue(String(r.artist || "")),
      uri: String(r.uri || ""),
      plays: Number(r.windowPlays) || 0,
      listenedMs: "",
      detail: `gapDays=${Number(r.gapDays) || 0}`,
    });
  });
  return csv(rows, ["section", "rank", "title", "artist", "uri", "plays", "listenedMs", "detail"]);
}

/**
 * Deletes local listening history and recap state only when explicit confirmation is passed.
 * @param {any} storage
 * @param {{ confirmed?: boolean, tracker?: any, statsBridge?: any, nowMs?: number }} [options]
 */
export function deleteLocalHistory(
  storage,
  { confirmed = false, tracker = null, statsBridge = null, nowMs = Date.now() } = {},
) {
  if (confirmed !== true) {
    throw new Error("Explicit confirmation is required to delete local listening history.");
  }
  const previousCount = Array.isArray(tracker?.data?.events) ? tracker.data.events.length : 0;
  if (tracker && typeof tracker === "object") {
    tracker.data = { version: 1, startedAt: nowMs, events: [] };
    tracker.previous = null;
    tracker.active = null;
    tracker.paused = null;
    tracker.seek = false;
    tracker.occurrenceCounter = 0;
  }
  if (storage && typeof storage === "object") {
    if (typeof storage.remove === "function") {
      storage.remove(LISTENING_HISTORY_KEY);
    } else if (typeof storage.set === "function") {
      storage.set(LISTENING_HISTORY_KEY, { version: 1, startedAt: nowMs, events: [], pausedSession: null });
    }
  }
  if (statsBridge && typeof statsBridge.syncFromEvents === "function") {
    try {
      statsBridge.syncFromEvents([]);
    } catch {
      // Best-effort summary reset.
    }
  }
  return {
    deleted: true,
    deletedEvents: previousCount,
    clearedAt: nowMs,
  };
}
