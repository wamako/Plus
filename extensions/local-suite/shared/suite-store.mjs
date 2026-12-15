import { finite, clean } from "./model.mjs";

const RATINGS_KEY = "@suite/track-ratings-v1";
const STATS_SUMMARY_KEY = "@suite/listening-stats-summary-v1";
const BOOKMARKS_KEY = "@suite/bookmarks-v1";
const OUTRO_KEY = "@suite/outro-skips-v1";
const MAX_BOOKMARKS = 500;
const MAX_STATS_TRACKS = 5000;

function readObj(storage, key, fallback = {}) {
  try {
    const value = storage?.get?.(key);
    return value && typeof value === "object" && !Array.isArray(value) ? value : fallback;
  } catch {
    return fallback;
  }
}

function readList(storage, key) {
  try {
    const value = storage?.get?.(key);
    return Array.isArray(value) ? value : [];
  } catch {
    return [];
  }
}

export class RatingsStore {
  constructor(storage) {
    this.storage = storage;
  }
  all() {
    const raw = readObj(this.storage, RATINGS_KEY, {});
    const entries = raw.entries && typeof raw.entries === "object" ? raw.entries : raw;
    return entries && typeof entries === "object" ? entries : {};
  }
  get(uri) {
    if (!uri) return null;
    const entry = this.all()[uri];
    const score = finite(typeof entry === "number" ? entry : entry?.rating);
    return score != null && score >= 1 && score <= 10 ? score : null;
  }
  set(uri, rating, meta = {}) {
    if (!uri) throw new Error("Track URI is required.");
    const score = Number(rating);
    if (!Number.isInteger(score) || score < 1 || score > 10) {
      throw new Error("Rating must be an integer from 1 to 10.");
    }
    const entries = { ...this.all() };
    entries[uri] = {
      rating: score,
      title: String(meta.title || entries[uri]?.title || ""),
      artist: String(meta.artist || entries[uri]?.artist || ""),
      updatedAt: Date.now(),
    };
    this.storage.set(RATINGS_KEY, { version: 1, entries });
    return entries[uri];
  }
  clear(uri) {
    if (!uri) return;
    const entries = { ...this.all() };
    delete entries[uri];
    this.storage.set(RATINGS_KEY, { version: 1, entries });
  }
  count() {
    return Object.keys(this.all()).length;
  }
}

export class StatsBridge {
  constructor(storage) {
    this.storage = storage;
  }
  readSummary() {
    const raw = readObj(this.storage, STATS_SUMMARY_KEY, { version: 1, updatedAt: 0, tracks: {} });
    return {
      updatedAt: finite(raw.updatedAt) || 0,
      tracks: raw.tracks && typeof raw.tracks === "object" ? raw.tracks : {},
    };
  }
  syncFromEvents(events, nowMs = Date.now()) {
    const list = Array.isArray(events) ? events : [];
    const burstIndices = new Set();
    let runStart = -1;
    const flushBurstRun = (endExclusive) => {
      if (runStart >= 0 && endExclusive - runStart >= 3) {
        for (let k = runStart; k < endExclusive; k++) burstIndices.add(k);
      }
      runStart = -1;
    };
    for (let i = 0; i < list.length; i++) {
      const e = list[i];
      const ms = Number(e?.listenedMs) || 0;
      const isMicroSkip = Boolean(e?.uri) && !e.play && ms < 2000;
      if (!isMicroSkip) {
        flushBurstRun(i);
        continue;
      }
      if (runStart < 0) {
        runStart = i;
        continue;
      }
      const prevStarted = Number(list[i - 1]?.startedAt) || 0;
      const curStarted = Number(e?.startedAt) || 0;
      if (Math.abs(curStarted - prevStarted) <= 6000) continue;
      flushBurstRun(i);
      runStart = i;
    }
    flushBurstRun(list.length);

    const isSameContinuousOccurrence = (left, right) => {
      if (!left || !right || left.uri !== right.uri) return false;
      if (left.occurrenceId && right.occurrenceId) {
        return left.occurrenceId === right.occurrenceId;
      }
      if (left.occurrenceId || right.occurrenceId) return false;
      if (left.uid && right.uid && left.uid !== right.uid) return false;
      if (left.play) return false;
      if (
        typeof left.endPositionMs === "number" &&
        typeof right.startPositionMs === "number"
      ) {
        const hasMatchingUid = Boolean(left.uid && right.uid && left.uid === right.uid);
        const leftEndAt =
          Number(left.lastSampleAt) ||
          ((Number(left.startedAt) || 0) + (Number(left.listenedMs) || 0));
        const rightStartAt = Number(right.startedAt) || 0;
        if (leftEndAt > 0 && rightStartAt > 0) {
          const gapMs = rightStartAt - leftEndAt;
          if (gapMs < 0) return false;
          if (!hasMatchingUid && gapMs > 15 * 60 * 1000) return false;
        }
        if (!hasMatchingUid && (left.endPositionMs < 3000 || right.startPositionMs < 2000)) {
          return false;
        }
        return (
          Boolean(right.seeked && hasMatchingUid) ||
          (right.startPositionMs >= Math.max(0, left.endPositionMs - 1500) &&
            right.startPositionMs <= left.endPositionMs + 2500)
        );
      }
      return false;
    };

    const byUri = new Map();
    let i = 0;
    while (i < list.length) {
      const first = list[i];
      const uri = first?.uri;
      if (!uri || !/^spotify:track:/.test(uri)) {
        i++;
        continue;
      }
      let endIdx = i;
      let totalMs = Number(first.listenedMs) || 0;
      let anyPlay = Boolean(first.play);
      let anySeeked = Boolean(first.seeked);
      let anyBurst = burstIndices.has(i);
      let maxDuration = Number(first.durationMs) || 0;
      const started = Number(first.startedAt) || 0;
      let lastActivityAt = Number(first.lastSampleAt) || (started + totalMs);
      let title = first.title || "";
      let artist = first.artist || "";

      while (endIdx + 1 < list.length && isSameContinuousOccurrence(list[endIdx], list[endIdx + 1])) {
        endIdx++;
        const seg = list[endIdx];
        const segMs = Number(seg.listenedMs) || 0;
        const segStart = Number(seg.startedAt) || 0;
        totalMs += segMs;
        if (seg.play) anyPlay = true;
        if (seg.seeked) anySeeked = true;
        if (burstIndices.has(endIdx)) anyBurst = true;
        const segDur = Number(seg.durationMs) || 0;
        if (segDur > maxDuration) maxDuration = segDur;
        const segEnd = Number(seg.lastSampleAt) || (segStart + segMs);
        if (segEnd > lastActivityAt) lastActivityAt = segEnd;
        if (!title && seg.title) title = seg.title;
        if (!artist && seg.artist) artist = seg.artist;
      }

      const qualifiesAsPlay =
        anyPlay ||
        totalMs >= 30000 ||
        (maxDuration > 0 && totalMs >= maxDuration * 0.9);

      const prev = byUri.get(uri) || {
        uri,
        title,
        artist,
        count: 0,
        skipCount: 0,
        lastPlayed: 0,
        listenedMs: 0,
      };
      if (qualifiesAsPlay) {
        prev.count += 1;
        if (started > prev.lastPlayed) prev.lastPlayed = started;
      } else {
        const isCompletedSession =
          endIdx < list.length - 1 || (started > 0 && nowMs - lastActivityAt > 60000);
        if (
          isCompletedSession &&
          !anySeeked &&
          totalMs < 30000 &&
          !anyBurst
        ) {
          prev.skipCount += 1;
        }
      }
      prev.listenedMs += totalMs;
      if (!prev.lastPlayed && started > 0 && qualifiesAsPlay) prev.lastPlayed = started;
      if (!prev.title && title) prev.title = title;
      if (!prev.artist && artist) prev.artist = artist;
      byUri.set(uri, prev);
      i = endIdx + 1;
    }
    const sorted = [...byUri.values()]
      .sort((a, b) => b.count - a.count || b.skipCount - a.skipCount || b.lastPlayed - a.lastPlayed)
      .slice(0, MAX_STATS_TRACKS);
    const tracks = {};
    for (const item of sorted) {
      tracks[item.uri] = {
        count: item.count,
        skipCount: item.skipCount,
        lastPlayed: item.lastPlayed || null,
        listenedMs: item.listenedMs,
        title: item.title,
        artist: item.artist,
      };
    }
    const payload = { version: 1, updatedAt: nowMs, tracks };
    try {
      this.storage.set(STATS_SUMMARY_KEY, payload);
    } catch {
      // Summary bridge is best-effort and must not disrupt stats polling.
    }
    return payload;
  }
  hydrateTracks(tracks, ratingsStore = new RatingsStore(this.storage)) {
    const summary = this.readSummary().tracks;
    const ratings = ratingsStore.all();
    return (tracks || []).map((track) => {
      const stat = summary[track.uri];
      const rateEntry = ratings[track.uri];
      const rating = finite(typeof rateEntry === "number" ? rateEntry : rateEntry?.rating);
      return {
        ...track,
        // A liked-song snapshot intentionally omits empty metadata arrays.
        // Keep the UI track shape stable when hydrating those compact rows.
        genres: Array.isArray(track.genres) ? track.genres : [],
        playCount: track.playCount ?? (stat ? finite(stat.count) : null),
        skipCount: track.skipCount ?? (stat ? finite(stat.skipCount) : null),
        lastPlayed: track.lastPlayed ?? (stat ? finite(stat.lastPlayed) : null),
        rating: track.rating ?? (rating != null && rating >= 1 && rating <= 10 ? rating : null),
      };
    });
  }
  forgottenFavorites(days = 30, nowMs = Date.now(), ratingsStore = new RatingsStore(this.storage)) {
    const cutoff = nowMs - Math.max(1, days) * 86400000;
    const summary = this.readSummary().tracks;
    const ratings = ratingsStore.all();
    const seen = new Set([...Object.keys(summary), ...Object.keys(ratings)]);
    const results = [];
    for (const uri of seen) {
      const stat = summary[uri] || {};
      const rateEntry = ratings[uri];
      const rating = finite(typeof rateEntry === "number" ? rateEntry : rateEntry?.rating);
      const count = finite(stat.count) || 0;
      const last = finite(stat.lastPlayed);
      const qualifies = (rating != null && rating >= 7 && (last == null || last < cutoff)) ||
        (count >= 2 && last != null && last < cutoff);
      if (!qualifies) continue;
      results.push({
        uri,
        title: stat.title || rateEntry?.title || uri,
        artist: stat.artist || rateEntry?.artist || "",
        count,
        rating,
        lastPlayed: last,
        daysAgo: last != null ? Math.floor((nowMs - last) / 86400000) : null,
      });
    }
    return results.sort(
      (a, b) => (b.rating || 0) - (a.rating || 0) || b.count - a.count || clean(a.title).localeCompare(clean(b.title)),
    );
  }
}

export class BookmarksStore {
  constructor(storage) {
    this.storage = storage;
  }
  all() {
    return readList(this.storage, BOOKMARKS_KEY);
  }
  forTrack(uri) {
    return uri ? this.all().filter((item) => item?.uri === uri) : this.all();
  }
  add({ uri, title = "", artist = "", positionMs, note = "" }) {
    if (!uri) throw new Error("Track URI is required.");
    const pos = Math.max(0, Math.floor(Number(positionMs) || 0));
    const entry = {
      id: `${Date.now()}:${Math.random().toString(36).slice(2, 8)}`,
      uri,
      title: String(title),
      artist: String(artist),
      positionMs: pos,
      note: String(note || "").trim().slice(0, 120),
      createdAt: Date.now(),
    };
    const next = [entry, ...this.all()].slice(0, MAX_BOOKMARKS);
    this.storage.set(BOOKMARKS_KEY, next);
    return entry;
  }
  remove(id) {
    const next = this.all().filter((item) => item?.id !== id);
    this.storage.set(BOOKMARKS_KEY, next);
    return next;
  }
  allOutros() {
    const raw = readObj(this.storage, OUTRO_KEY, {});
    return raw.entries && typeof raw.entries === "object" ? raw.entries : raw;
  }
  getOutro(uri) {
    if (!uri) return null;
    const entry = this.allOutros()[uri];
    const ms = finite(typeof entry === "number" ? entry : entry?.outroMs);
    return ms != null && ms > 0 ? ms : null;
  }
  setOutro(uri, outroMs, meta = {}) {
    if (!uri) throw new Error("Track URI is required.");
    const ms = Math.floor(Number(outroMs));
    if (!Number.isFinite(ms) || ms < 5000) {
      throw new Error("Outro skip timestamp must be at least 5 seconds.");
    }
    const entries = { ...this.allOutros() };
    entries[uri] = {
      outroMs: ms,
      title: String(meta.title || ""),
      artist: String(meta.artist || ""),
      updatedAt: Date.now(),
    };
    this.storage.set(OUTRO_KEY, { version: 1, entries });
    return entries[uri];
  }
  clearOutro(uri) {
    if (!uri) return;
    const entries = { ...this.allOutros() };
    delete entries[uri];
    this.storage.set(OUTRO_KEY, { version: 1, entries });
  }
}
