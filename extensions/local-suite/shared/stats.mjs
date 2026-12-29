import { clean, csv } from "./model.mjs";
export const MAX_LISTENING_SESSIONS = 25_000;
export const SESSION_LIMIT_LABEL = String(MAX_LISTENING_SESSIONS).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
const trackable = (uri) => /^spotify:(track|local):/.test(String(uri || ""));
const MAX_SNAPSHOT_UIDLESS_RESUME_MS = 15 * 60 * 1000;
const MAX_INMEMORY_UIDLESS_RESUME_MS = 30 * 60 * 1000;
const MIN_SNAPSHOT_UIDLESS_PAUSED_POSITION_MS = 3000;
const MIN_SNAPSHOT_UIDLESS_RESUME_POSITION_MS = 2000;

export class ListeningTracker {
  constructor(saved = {}, thresholdMs = 30000) {
    const { pausedSession: rawPaused = null, ...restSaved } = saved || {};
    this.data = { version: 1, startedAt: Date.now(), events: [], ...restSaved };
    if (!Array.isArray(this.data.events)) this.data.events = [];
    if (this.data.events.length > MAX_LISTENING_SESSIONS)
      this.data.events = this.data.events.slice(-MAX_LISTENING_SESSIONS);
    this.threshold = thresholdMs;
    this.previous = null;
    this.active = null;
    this.seek = false;
    this.occurrenceCounter = this.data.events.length;
    const last = this.data.events[this.data.events.length - 1];
    const validPersistedPause =
      last &&
      rawPaused &&
      typeof rawPaused === "object" &&
      typeof last.uri === "string" &&
      rawPaused.uri === last.uri &&
      (!rawPaused.eventId || rawPaused.eventId === last.id) &&
      (!rawPaused.occurrenceId || !last.occurrenceId || rawPaused.occurrenceId === last.occurrenceId) &&
      Number.isFinite(rawPaused.position) &&
      rawPaused.position >= 0 &&
      Number.isFinite(rawPaused.pausedAt) &&
      rawPaused.pausedAt > 0;
    this.paused = validPersistedPause
      ? {
          event: last,
          uri: last.uri,
          uid: typeof rawPaused.uid === "string" ? rawPaused.uid : (typeof last.uid === "string" ? last.uid : ""),
          position: Number(rawPaused.position),
          duration: Number(rawPaused.duration) || Number(last.durationMs) || 0,
          now: Number(rawPaused.pausedAt),
          fromSnapshot: true,
        }
      : null;
  }
  markSeek() {
    this.seek = true;
    if (this.active) this.active.seeked = true;
    if (!this.active && this.paused?.event && !this.paused.fromSnapshot) {
      this.paused.event.seeked = true;
    }
  }
  canResumePausedSession(paused, uri, uid, position, now) {
    if (!paused || !paused.event || paused.uri !== uri) return false;
    if (paused.uid && uid && paused.uid !== uid) return false;
    if (!(Number.isFinite(paused.now) && paused.now > 0) || now < paused.now) {
      return false;
    }
    const hasMatchingUid = Boolean(paused.uid && uid && paused.uid === uid);
    const gapMs = now - paused.now;
    if (!hasMatchingUid) {
      const maxGapMs = paused.fromSnapshot
        ? MAX_SNAPSHOT_UIDLESS_RESUME_MS
        : MAX_INMEMORY_UIDLESS_RESUME_MS;
      if (gapMs > maxGapMs) return false;
      if (paused.fromSnapshot) {
        if (
          paused.position < MIN_SNAPSHOT_UIDLESS_PAUSED_POSITION_MS ||
          position < MIN_SNAPSHOT_UIDLESS_RESUME_POSITION_MS
        ) {
          return false;
        }
        return (
          position >= paused.position - 1500 &&
          position <= paused.position + 2500
        );
      }
    }
    return Boolean(
      this.seek ||
        (position >= Math.max(0, paused.position - 2000) &&
          position <= paused.position + 5000),
    );
  }
  sample(sample, now) {
    const previous = this.previous,
      uri = sample?.track?.uri;
    if (!trackable(uri)) {
      this.previous = null;
      this.active = null;
      this.paused = null;
      return;
    }
    const uid =
      typeof sample?.uid === "string" && sample.uid
        ? sample.uid
        : typeof sample?.track?.uid === "string"
          ? sample.track.uid
          : "";
    const position = Number(sample.positionMs) || 0,
      duration = Number(sample.track.durationMs) || 0,
      dt = previous ? now - previous.now : 0,
      delta = previous ? position - previous.position : 0;
    const uidChanged = Boolean(
      previous && previous.uri === uri && previous.uid && uid && previous.uid !== uid,
    );
    const loop =
      previous &&
      previous.uri === uri &&
      !uidChanged &&
      !this.seek &&
      ((previous.duration > 0 &&
        previous.position >= previous.duration * 0.9 &&
        position < 3000 &&
        dt > 0 &&
        dt < 10000) ||
        (previous.position >= 5000 && position < 2000 && position + 3000 < previous.position));

    if (!previous) {
      const paused = this.paused;
      if (this.canResumePausedSession(paused, uri, uid, position, now)) {
        this.active = paused.event;
        if (uid && !this.active.uid) this.active.uid = uid;
        if (duration > 0 && !this.active.durationMs) this.active.durationMs = duration;
        if (this.seek) this.active.seeked = true;
      } else {
        const occId = `${now}:${++this.occurrenceCounter}`;
        this.active = {
          id: `${now}:${this.data.events.length}`,
          occurrenceId: occId,
          uri,
          ...(uid ? { uid } : {}),
          title: sample.track.title || "",
          artist: sample.track.artist || "",
          album: sample.track.album || "",
          image: sample.track.image || "",
          startedAt: now,
          lastSampleAt: now,
          startPositionMs: position,
          endPositionMs: position,
          ...(duration > 0 ? { durationMs: duration } : {}),
          listenedMs: 0,
          play: false,
        };
        this.data.events.push(this.active);
        if (this.data.events.length > MAX_LISTENING_SESSIONS)
          this.data.events.splice(0, this.data.events.length - MAX_LISTENING_SESSIONS);
      }
      this.paused = null;
    } else if (previous.uri !== uri || uidChanged || loop) {
      const occId = `${now}:${++this.occurrenceCounter}`;
      this.active = {
        id: `${now}:${this.data.events.length}`,
        occurrenceId: occId,
        uri,
        ...(uid ? { uid } : {}),
        title: sample.track.title || "",
        artist: sample.track.artist || "",
        album: sample.track.album || "",
        image: sample.track.image || "",
        startedAt: now,
        lastSampleAt: now,
        startPositionMs: position,
        endPositionMs: position,
        ...(duration > 0 ? { durationMs: duration } : {}),
        listenedMs: 0,
        play: false,
      };
      this.data.events.push(this.active);
      if (this.data.events.length > MAX_LISTENING_SESSIONS)
        this.data.events.splice(0, this.data.events.length - MAX_LISTENING_SESSIONS);
      this.paused = null;
    } else if (this.active && this.seek) {
      this.active.seeked = true;
    } else if (
      this.active &&
      previous.playing &&
      dt > 0 &&
      dt <= 60000 &&
      !this.seek &&
      delta >= 0 &&
      Math.abs(delta - dt) <= Math.max(2000, dt * 0.25)
    ) {
      this.active.listenedMs += Math.min(delta, dt);
    }
    if (this.active) {
      this.active.endPositionMs = position;
      this.active.lastSampleAt = now;
      if (duration > 0) this.active.durationMs = duration;
      if (uid && !this.active.uid) this.active.uid = uid;
      if (
        this.active.listenedMs >= this.threshold ||
        (duration > 0 && this.active.listenedMs >= duration * 0.9)
      ) {
        this.active.play = true;
      }
    }
    this.seek = false;
    this.previous = {
      uri,
      uid,
      position,
      now,
      duration,
      playing: Boolean(sample.isPlaying && !sample.isPaused && !sample.isBuffering),
    };
  }
  snapshot() {
    let pausedSession = null;
    if (this.paused?.event && Number.isFinite(this.paused.now) && this.paused.now > 0) {
      pausedSession = {
        eventId: this.paused.event.id || "",
        occurrenceId: this.paused.event.occurrenceId || "",
        uri: this.paused.uri,
        uid: this.paused.uid || "",
        position: this.paused.position,
        duration: this.paused.duration || 0,
        pausedAt: this.paused.now,
      };
    } else if (
      this.active &&
      this.previous &&
      !this.previous.playing &&
      Number.isFinite(this.previous.now) &&
      this.previous.now > 0
    ) {
      pausedSession = {
        eventId: this.active.id || "",
        occurrenceId: this.active.occurrenceId || "",
        uri: this.previous.uri,
        uid: this.previous.uid || "",
        position: this.previous.position,
        duration: this.previous.duration || 0,
        pausedAt: this.previous.now,
      };
    }
    return {
      version: 1,
      startedAt: this.data.startedAt,
      events: this.data.events.map((row) => ({ ...row })),
      pausedSession,
    };
  }
  pause() {
    if (this.active && this.previous) {
      this.paused = {
        event: this.active,
        uri: this.previous.uri,
        uid: this.previous.uid || "",
        position: this.previous.position,
        duration: this.previous.duration,
        now: this.previous.now,
        fromSnapshot: false,
      };
    }
    this.previous = null;
    this.active = null;
  }
}
export function aggregate(events, { after = 0, before = Infinity } = {}) {
  const selected = events.filter(
    (e) => e.startedAt >= after && e.startedAt < before,
  );
  const maps = { tracks: new Map(), artists: new Map(), albums: new Map() },
    days = {},
    hours = Array(24).fill(0),
    weekdays = Array(7).fill(0);
  let listenedMs = 0,
    plays = 0;
  for (const e of selected) {
    const ms = Number(e.listenedMs) || 0;
    listenedMs += ms;
    if (e.play) plays++;
    const date = new Date(e.startedAt),
      day = `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
    days[day] = (days[day] || 0) + ms;
    hours[date.getHours()] += ms;
    weekdays[date.getDay()] += ms;
    for (const [kind, key, label] of [
      ["tracks", e.uri, e.title],
      ["artists", clean(e.artist), e.artist],
      ["albums", `${clean(e.artist)}:${clean(e.album)}`, e.album],
    ]) {
      if (!key || !label) continue;
      const previous = maps[kind].get(key) || {
        key,
        title: label,
        artist: e.artist,
        uri: kind === "tracks" ? e.uri : "",
        count: 0,
        listenedMs: 0,
      };
      previous.count += e.play ? 1 : 0;
      previous.listenedMs += ms;
      maps[kind].set(key, previous);
    }
  }
  return {
    plays,
    listenedMs,
    events: selected.length,
    retention: `Most recent ${SESSION_LIMIT_LABEL} sessions`,
    days,
    hours,
    weekdays,
    ...Object.fromEntries(
      Object.entries(maps).map(([key, value]) => [
        key,
        [...value.values()].sort(
          (a, b) => b.count - a.count || b.listenedMs - a.listenedMs,
        ),
      ]),
    ),
  };
}
export const playsCsv = (events) =>
  csv(events, [
    "uri",
    "title",
    "artist",
    "album",
    "startedAt",
    "listenedMs",
    "play",
  ]);
