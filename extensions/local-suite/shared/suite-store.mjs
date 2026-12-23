import { finite, clean } from "./model.mjs";

const RATINGS_KEY = "@suite/track-ratings-v1";
const STATS_SUMMARY_KEY = "@suite/listening-stats-summary-v1";
const BOOKMARKS_KEY = "@suite/bookmarks-v1";
const OUTRO_KEY = "@suite/outro-skips-v1";
const MAX_BOOKMARKS = 500;
const MAX_STATS_TRACKS = 5000;
export const BOOKMARKS_SCHEMA_VERSION = 2;
const MAX_BOOKMARK_NOTE_LENGTH = 500;
const MAX_BOOKMARK_FOLDER_LENGTH = 60;
const MAX_BOOKMARK_TAGS = 12;
const MAX_BOOKMARK_TAG_LENGTH = 40;
const DEFAULT_DUPLICATE_WINDOW_MS = 2000;
const MAX_BOOKMARKS_IMPORT_BYTES = 512 * 1024;
const utf8Bytes = (text) => new TextEncoder().encode(String(text ?? "")).length;

function normalizeFolder(folder) {
  return String(folder ?? "")
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, MAX_BOOKMARK_FOLDER_LENGTH);
}

function normalizeTag(tag) {
  return clean(String(tag ?? "").replace(/[\u0000-\u001f\u007f]/g, " "))
    .replace(/^#+/, "")
    .trim()
    .slice(0, MAX_BOOKMARK_TAG_LENGTH);
}

function normalizeTags(tags) {
  const list = Array.isArray(tags)
    ? tags
    : typeof tags === "string"
      ? tags.split(/[,;]+/)
      : [];
  const seen = new Set();
  const out = [];
  for (const raw of list) {
    const t = normalizeTag(raw);
    if (!t || seen.has(t)) continue;
    seen.add(t);
    out.push(t);
    if (out.length >= MAX_BOOKMARK_TAGS) break;
  }
  return out;
}

function normalizeNote(note) {
  return String(note ?? "")
    .replace(/\r\n?/g, "\n")
    .trim()
    .slice(0, MAX_BOOKMARK_NOTE_LENGTH);
}

function normalizeNonNegInt(value) {
  const num = Number(value);
  if (!Number.isFinite(num) || num < 0) return null;
  return Math.floor(num);
}

function normalizeBookmarkRecord(raw, index = 0, nowMs = Date.now()) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const uri = typeof raw.uri === "string" ? raw.uri.trim() : "";
  if (!uri) return null;
  const pos = normalizeNonNegInt(raw.positionMs) ?? 0;
  const createdAt = normalizeNonNegInt(raw.createdAt) ?? nowMs;
  const updatedAt = normalizeNonNegInt(raw.updatedAt) ?? createdAt;
  const resumePositionMs =
    raw.resumePositionMs == null ? null : normalizeNonNegInt(raw.resumePositionMs);
  const lastResumedAt =
    raw.lastResumedAt == null ? null : normalizeNonNegInt(raw.lastResumedAt);
  const id =
    typeof raw.id === "string" && raw.id.trim()
      ? raw.id.trim()
      : `legacy:${createdAt}:${index}`;
  const isLegacy =
    raw.schemaVersion !== BOOKMARKS_SCHEMA_VERSION ||
    !Object.prototype.hasOwnProperty.call(raw, "folder") ||
    !Array.isArray(raw.tags) ||
    !Object.prototype.hasOwnProperty.call(raw, "resumePositionMs") ||
    !Object.prototype.hasOwnProperty.call(raw, "updatedAt");
  return {
    record: {
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      id,
      uri,
      title: String(raw.title ?? ""),
      artist: String(raw.artist ?? ""),
      positionMs: pos,
      note: normalizeNote(raw.note),
      folder: normalizeFolder(raw.folder),
      tags: normalizeTags(raw.tags),
      resumePositionMs,
      lastResumedAt,
      createdAt,
      updatedAt,
    },
    wasLegacy: isLegacy,
  };
}

function readRawBookmarks(storage) {
  try {
    const value = storage?.get?.(BOOKMARKS_KEY);
    if (Array.isArray(value)) return { items: value, wrapped: false };
    if (value && typeof value === "object" && Array.isArray(value.bookmarks)) {
      return { items: value.bookmarks, wrapped: true };
    }
    return { items: [], wrapped: false };
  } catch {
    return { items: [], wrapped: false };
  }
}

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
  _loadNormalized(nowMs = Date.now()) {
    const { items, wrapped } = readRawBookmarks(this.storage);
    const bookmarks = [];
    let legacyCount = 0;
    for (let i = 0; i < items.length; i++) {
      const normalized = normalizeBookmarkRecord(items[i], i, nowMs);
      if (!normalized) continue;
      if (normalized.wasLegacy) legacyCount++;
      bookmarks.push(normalized.record);
    }
    return { bookmarks, legacyCount, wrapped };
  }
  all() {
    return this._loadNormalized().bookmarks;
  }
  migrate(nowMs = Date.now()) {
    const { bookmarks, legacyCount, wrapped } = this._loadNormalized(nowMs);
    const trimmed = bookmarks.slice(0, MAX_BOOKMARKS);
    if (legacyCount > 0 || wrapped) {
      this.storage.set(BOOKMARKS_KEY, trimmed);
    }
    return {
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      migrated: legacyCount,
      total: trimmed.length,
      bookmarks: trimmed,
    };
  }
  forTrack(uri) {
    return uri ? this.all().filter((item) => item?.uri === uri) : this.all();
  }
  get(id) {
    return id ? this.all().find((item) => item?.id === id) || null : null;
  }
  findDuplicate(
    { uri, positionMs },
    duplicateWindowMs = DEFAULT_DUPLICATE_WINDOW_MS,
    excludeId = "",
  ) {
    const cleanUri = String(uri ?? "").trim();
    if (!cleanUri) return null;
    const pos = Math.max(0, Math.floor(Number(positionMs) || 0));
    const windowMs = Math.max(0, Math.floor(Number(duplicateWindowMs) || 0));
    return (
      this.all().find(
        (item) =>
          item.id !== excludeId &&
          item.uri === cleanUri &&
          Math.abs(item.positionMs - pos) <= windowMs,
      ) || null
    );
  }
  add({
    uri,
    title = "",
    artist = "",
    positionMs,
    note = "",
    folder = "",
    tags = [],
    resumePositionMs = null,
    duplicateWindowMs = DEFAULT_DUPLICATE_WINDOW_MS,
    onDuplicate = "reject",
    allowDuplicate = false,
    nowMs = Date.now(),
  }) {
    const cleanUri = String(uri ?? "").trim();
    if (!cleanUri) throw new Error("Track URI is required.");
    const pos = Math.max(0, Math.floor(Number(positionMs) || 0));
    const existingList = this.all();

    if (!allowDuplicate && onDuplicate !== "allow") {
      const windowMs = Math.max(0, Math.floor(Number(duplicateWindowMs) || 0));
      const dupIdx = existingList.findIndex(
        (item) =>
          item.uri === cleanUri && Math.abs(item.positionMs - pos) <= windowMs,
      );
      if (dupIdx >= 0) {
        const existing = existingList[dupIdx];
        if (onDuplicate === "skip") return existing;
        if (onDuplicate === "update") {
          const updated = {
            ...existing,
            title: title ? String(title) : existing.title,
            artist: artist ? String(artist) : existing.artist,
            note: note ? normalizeNote(note) : existing.note,
            folder: folder ? normalizeFolder(folder) : existing.folder,
            tags: normalizeTags([...existing.tags, ...normalizeTags(tags)]),
            resumePositionMs:
              resumePositionMs == null
                ? existing.resumePositionMs
                : normalizeNonNegInt(resumePositionMs),
            updatedAt: nowMs,
          };
          const next = existingList.map((item, idx) =>
            idx === dupIdx ? updated : item,
          );
          this.storage.set(BOOKMARKS_KEY, next);
          return updated;
        }
        const error = new Error("A bookmark already exists near this timestamp.");
        error.code = "DUPLICATE_BOOKMARK";
        error.existing = existing;
        throw error;
      }
    }

    const entry = {
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      id: `${nowMs}:${Math.random().toString(36).slice(2, 8)}`,
      uri: cleanUri,
      title: String(title),
      artist: String(artist),
      positionMs: pos,
      note: normalizeNote(note),
      folder: normalizeFolder(folder),
      tags: normalizeTags(tags),
      resumePositionMs:
        resumePositionMs == null ? null : normalizeNonNegInt(resumePositionMs),
      lastResumedAt: null,
      createdAt: nowMs,
      updatedAt: nowMs,
    };
    const next = [entry, ...existingList].slice(0, MAX_BOOKMARKS);
    this.storage.set(BOOKMARKS_KEY, next);
    return entry;
  }
  update(id, patch = {}, nowMs = Date.now()) {
    const list = this.all();
    const idx = list.findIndex((item) => item.id === id);
    if (idx < 0) throw new Error("Bookmark not found.");
    const current = list[idx];
    const nextPos =
      patch.positionMs !== undefined
        ? Math.max(0, Math.floor(Number(patch.positionMs) || 0))
        : current.positionMs;
    if (
      patch.positionMs !== undefined &&
      !patch.allowDuplicate &&
      nextPos !== current.positionMs
    ) {
      const windowMs = Math.max(
        0,
        Math.floor(
          Number(patch.duplicateWindowMs ?? DEFAULT_DUPLICATE_WINDOW_MS) || 0,
        ),
      );
      const dup = list.find(
        (item) =>
          item.id !== id &&
          item.uri === current.uri &&
          Math.abs(item.positionMs - nextPos) <= windowMs,
      );
      if (dup) {
        const error = new Error("A bookmark already exists near this timestamp.");
        error.code = "DUPLICATE_BOOKMARK";
        error.existing = dup;
        throw error;
      }
    }
    const updated = {
      ...current,
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      title: patch.title !== undefined ? String(patch.title) : current.title,
      artist: patch.artist !== undefined ? String(patch.artist) : current.artist,
      positionMs: nextPos,
      note: patch.note !== undefined ? normalizeNote(patch.note) : current.note,
      folder:
        patch.folder !== undefined
          ? normalizeFolder(patch.folder)
          : current.folder,
      tags: patch.tags !== undefined ? normalizeTags(patch.tags) : current.tags,
      resumePositionMs:
        patch.resumePositionMs !== undefined
          ? patch.resumePositionMs == null
            ? null
            : normalizeNonNegInt(patch.resumePositionMs)
          : current.resumePositionMs,
      lastResumedAt:
        patch.lastResumedAt !== undefined
          ? patch.lastResumedAt == null
            ? null
            : normalizeNonNegInt(patch.lastResumedAt)
          : current.lastResumedAt,
      updatedAt: nowMs,
    };
    const next = list.map((item, i) => (i === idx ? updated : item));
    this.storage.set(BOOKMARKS_KEY, next);
    return updated;
  }
  recordResume(id, positionMs, nowMs = Date.now()) {
    const pos = normalizeNonNegInt(positionMs);
    if (pos == null) throw new Error("Resume position must be a non-negative number.");
    return this.update(
      id,
      { resumePositionMs: pos, lastResumedAt: nowMs },
      nowMs,
    );
  }
  getResumeTarget(idOrUri) {
    const key = String(idOrUri ?? "").trim();
    if (!key) return null;
    const list = this.all();
    let entry = list.find((item) => item.id === key) || null;
    if (!entry) {
      const forUri = list.filter((item) => item.uri === key);
      if (!forUri.length) return null;
      forUri.sort(
        (a, b) =>
          (b.lastResumedAt || 0) - (a.lastResumedAt || 0) ||
          (b.updatedAt || 0) - (a.updatedAt || 0) ||
          (b.createdAt || 0) - (a.createdAt || 0),
      );
      entry = forUri[0];
    }
    const effectivePositionMs =
      entry.resumePositionMs != null ? entry.resumePositionMs : entry.positionMs;
    return {
      id: entry.id,
      uri: entry.uri,
      title: entry.title,
      artist: entry.artist,
      positionMs: entry.positionMs,
      resumePositionMs: entry.resumePositionMs,
      effectivePositionMs,
      lastResumedAt: entry.lastResumedAt,
    };
  }
  folders() {
    const set = new Set();
    for (const item of this.all()) {
      if (item.folder) set.add(item.folder);
    }
    return [...set].sort((a, b) => clean(a).localeCompare(clean(b)));
  }
  tags() {
    const set = new Set();
    for (const item of this.all()) {
      for (const tag of item.tags || []) set.add(tag);
    }
    return [...set].sort((a, b) => a.localeCompare(b));
  }
  search(options = {}) {
    const list = this.all();
    const query = clean(options.query || "");
    const hasFolderFilter =
      options.folder !== undefined && options.folder !== null;
    const targetFolder = hasFolderFilter
      ? options.folder === "__unfiled__"
        ? ""
        : normalizeFolder(options.folder)
      : "";
    const wantedTags = normalizeTags(options.tags || []);
    const tagMatch = options.tagMatch === "any" ? "any" : "all";
    const uri = typeof options.uri === "string" ? options.uri.trim() : "";

    return list.filter((item) => {
      if (uri && item.uri !== uri) return false;
      if (hasFolderFilter && clean(item.folder) !== clean(targetFolder)) {
        return false;
      }
      if (wantedTags.length) {
        const itemTags = new Set(item.tags || []);
        const matched =
          tagMatch === "any"
            ? wantedTags.some((t) => itemTags.has(t))
            : wantedTags.every((t) => itemTags.has(t));
        if (!matched) return false;
      }
      if (options.hasNote === true && !item.note) return false;
      if (options.hasNote === false && item.note) return false;
      if (options.hasResume === true && item.resumePositionMs == null) {
        return false;
      }
      if (options.hasResume === false && item.resumePositionMs != null) {
        return false;
      }
      if (query) {
        const haystack = clean(
          `${item.title} ${item.artist} ${item.note} ${item.folder} ${(item.tags || []).join(" ")} ${item.uri}`,
        );
        if (!haystack.includes(query)) return false;
      }
      return true;
    });
  }
  filter(options = {}) {
    return this.search(options);
  }
  exportJson(options = {}) {
    const bookmarks = this.all();
    const includeOutros = options.includeOutros !== false;
    const payload = {
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      kind: "spotifyplus-bookmarks",
      exportedAt: Number.isFinite(Number(options.exportedAt))
        ? Math.floor(Number(options.exportedAt))
        : Date.now(),
      count: bookmarks.length,
      bookmarks,
      ...(includeOutros ? { outros: this.allOutros() } : {}),
    };
    return JSON.stringify(payload, null, 2);
  }
  importJson(raw, options = {}) {
    if (typeof raw !== "string") {
      throw new Error("Bookmark import payload must be a JSON string.");
    }
    const bytes = utf8Bytes(raw);
    if (bytes > MAX_BOOKMARKS_IMPORT_BYTES) {
      throw new Error(
        `Bookmark import exceeds ${MAX_BOOKMARKS_IMPORT_BYTES} bytes.`,
      );
    }
    let parsed;
    try {
      parsed = JSON.parse(raw);
    } catch {
      throw new Error("Malformed bookmark JSON payload.");
    }

    let rawItems;
    let rawOutros = null;
    if (Array.isArray(parsed)) {
      rawItems = parsed;
    } else if (parsed && typeof parsed === "object" && Array.isArray(parsed.bookmarks)) {
      if (
        parsed.schemaVersion != null &&
        (!Number.isInteger(parsed.schemaVersion) ||
          parsed.schemaVersion < 1 ||
          parsed.schemaVersion > BOOKMARKS_SCHEMA_VERSION)
      ) {
        throw new Error(
          `Unsupported bookmarks schemaVersion: ${String(parsed.schemaVersion)}.`,
        );
      }
      rawItems = parsed.bookmarks;
      if (parsed.outros && typeof parsed.outros === "object" && !Array.isArray(parsed.outros)) {
        rawOutros = parsed.outros;
      }
    } else {
      throw new Error("Bookmark JSON must be an array or a versioned object with bookmarks[].");
    }

    const mode = options.mode === "replace" ? "replace" : "merge";
    const dryRun = Boolean(options.dryRun);
    const windowMs = Math.max(
      0,
      Math.floor(Number(options.duplicateWindowMs ?? DEFAULT_DUPLICATE_WINDOW_MS) || 0),
    );
    const nowMs = Number.isFinite(Number(options.nowMs)) ? Number(options.nowMs) : Date.now();
    const base = mode === "replace" ? [] : this.all();
    const combined = [...base];
    const warnings = [];

    let imported = 0;
    let skippedDuplicates = 0;
    let invalid = 0;
    let migratedLegacy = 0;

    for (let i = 0; i < rawItems.length; i++) {
      const normalized = normalizeBookmarkRecord(rawItems[i], i, nowMs);
      if (!normalized) {
        invalid++;
        continue;
      }
      const rec = normalized.record;
      const isDup = combined.some(
        (existing) =>
          existing.uri === rec.uri &&
          Math.abs(existing.positionMs - rec.positionMs) <= windowMs,
      );
      if (isDup) {
        skippedDuplicates++;
        continue;
      }
      if (normalized.wasLegacy) migratedLegacy++;
      combined.unshift(rec);
      imported++;
    }

    if (combined.length > MAX_BOOKMARKS) {
      warnings.push(`Bookmark list was capped at ${MAX_BOOKMARKS} entries.`);
    }
    const finalList = combined.slice(0, MAX_BOOKMARKS);

    let outrosImported = 0;
    if (options.includeOutros !== false && rawOutros) {
      const nextOutros = mode === "replace" ? {} : { ...this.allOutros() };
      for (const [uri, entry] of Object.entries(rawOutros)) {
        const ms = finite(typeof entry === "number" ? entry : entry?.outroMs);
        if (!uri || ms == null || ms < 5000) continue;
        nextOutros[uri] = {
          outroMs: Math.floor(ms),
          title: String(entry?.title || ""),
          artist: String(entry?.artist || ""),
          updatedAt: finite(entry?.updatedAt) || nowMs,
        };
        outrosImported++;
      }
      if (!dryRun && outrosImported > 0) {
        this.storage.set(OUTRO_KEY, { version: 1, entries: nextOutros });
      }
    }

    if (!dryRun) {
      this.storage.set(BOOKMARKS_KEY, finalList);
    }

    return {
      schemaVersion: BOOKMARKS_SCHEMA_VERSION,
      mode,
      dryRun,
      imported,
      skippedDuplicates,
      invalid,
      migratedLegacy,
      outrosImported,
      total: finalList.length,
      bookmarks: finalList,
      warnings,
    };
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
