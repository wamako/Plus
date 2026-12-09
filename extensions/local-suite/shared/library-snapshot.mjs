import { LIKED_URI, MAX_LIKED_ITEMS, validUsername } from "./liked-songs.mjs";

export const LIKED_SNAPSHOT_VERSION = 1;
export const LIKED_SNAPSHOT_MAX_BYTES = 8 * 1024 * 1024;
const SNAPSHOT_PATHS = [
  "liked-songs-snapshot-a-v1.json",
  "liked-songs-snapshot-b-v1.json",
];
const TRACK_URI = /^spotify:track:[A-Za-z0-9]{22}$/;

export function likedAccountKey(username) {
  if (typeof username !== "string") return "";
  const value = username.trim().toLowerCase();
  return validUsername(value) ? value : "";
}

function jsonBytes(value) {
  try {
    const json = JSON.stringify(value);
    return typeof json === "string" ? Buffer.byteLength(json, "utf8") : Infinity;
  } catch {
    return Infinity;
  }
}

function boundedText(value, limit) {
  return typeof value === "string" ? value.slice(0, limit) : "";
}

function compactTrack(track, index) {
  if (!track || typeof track !== "object" || !TRACK_URI.test(track.uri || ""))
    return null;
  const artists = Array.isArray(track.artists)
    ? track.artists.slice(0, 1).map((artist) => {
        if (typeof artist === "string") {
          const name = boundedText(artist, 160);
          return name ? { name } : null;
        }
        const name = boundedText(artist?.name, 160);
        if (!name) return null;
        const uri = boundedText(artist?.uri, 80);
        return { name, ...(uri ? { uri } : {}) };
      }).filter(Boolean)
    : [];
  const result = {
    uri: track.uri,
    title: boundedText(track.title, 256) || "Unknown track",
    artist: boundedText(track.artist, 512) || artists.map(({ name }) => name).join(", "),
  };
  if (artists.length) result.artists = artists;

  for (const [field, limit] of [["album", 256], ["releaseDate", 32]]) {
    const value = boundedText(track[field], limit);
    if (value) result[field] = value;
  }
  for (const field of ["durationMs", "addedAt", "popularity", "rating", "playCount", "lastPlayed"]) {
    if (Number.isFinite(track[field])) result[field] = track[field];
  }
  for (const field of ["explicit", "available"]) {
    if (typeof track[field] === "boolean") result[field] = track[field];
  }
  if (track.liked === true) result.liked = true;
  if (track.metadataUnavailable === true) result.metadataUnavailable = true;
  if (Array.isArray(track.genres)) {
    const genres = [...new Set(track.genres
      .filter((genre) => typeof genre === "string")
      .map((genre) => boundedText(genre, 64).trim())
      .filter(Boolean))].slice(0, 24);
    if (genres.length) result.genres = genres;
  }
  // The array order is the source order. A redundant sourceIndex is omitted.
  return result;
}

function hasSnapshotShape(value, expectedAccount = "") {
  if (
    !value ||
    typeof value !== "object" ||
    value.schemaVersion !== LIKED_SNAPSHOT_VERSION ||
    value.complete !== true ||
    value.uri !== LIKED_URI ||
    !likedAccountKey(value.accountKey) ||
    (expectedAccount && likedAccountKey(value.accountKey) !== likedAccountKey(expectedAccount)) ||
    !Number.isFinite(value.fetchedAt) ||
    value.fetchedAt < 0 ||
    !Array.isArray(value.tracks) ||
    value.tracks.length > MAX_LIKED_ITEMS ||
    !Number.isSafeInteger(value.skipped) ||
    value.skipped < 0 ||
    (value.revision != null && (typeof value.revision !== "string" || value.revision.length > 4096))
  )
    return false;
  const seen = new Set();
  for (const track of value.tracks) {
    if (!track || typeof track !== "object" || !TRACK_URI.test(track.uri || "") || seen.has(track.uri))
      return false;
    seen.add(track.uri);
  }
  return true;
}

export function isCompleteLikedSnapshot(value, expectedAccount = "") {
  return hasSnapshotShape(value, expectedAccount) && jsonBytes(value) <= LIKED_SNAPSHOT_MAX_BYTES;
}

function parseSnapshot(raw) {
  if (raw == null) return null;
  try {
    const binary = raw instanceof Uint8Array || raw instanceof ArrayBuffer;
    if (binary) {
      const bytes = raw instanceof Uint8Array ? Buffer.from(raw) : Buffer.from(new Uint8Array(raw));
      if (bytes.length > LIKED_SNAPSHOT_MAX_BYTES) return null;
      raw = bytes.toString("utf8");
      if (!Buffer.from(raw, "utf8").equals(bytes)) return null;
    }
    if (typeof raw !== "string") return isCompleteLikedSnapshot(raw) ? raw : null;
    if (!binary && Buffer.byteLength(raw, "utf8") > LIKED_SNAPSHOT_MAX_BYTES) return null;
    const value = JSON.parse(raw);
    return hasSnapshotShape(value) ? value : null;
  } catch {
    return null;
  }
}

export class LikedSongsSnapshotStore {
  constructor(storage) {
    this.storage = storage;
    this.writeLock = Promise.resolve();
    this.lastSaveReport = { status: "not-run", trackCount: 0, serializedBytes: 0 };
  }

  async readSlots() {
    if (typeof this.storage?.read !== "function") return [];
    const slots = await Promise.all(SNAPSHOT_PATHS.map(async (path, index) => {
      try {
        const snapshot = parseSnapshot(await this.storage.read(path));
        return snapshot ? { path, index, snapshot } : null;
      } catch {
        return null;
      }
    }));
    return slots.filter(Boolean);
  }

  async read(account) {
    const accountKey = likedAccountKey(account);
    if (!accountKey) return null;
    const matching = (await this.readSlots())
      .filter(({ snapshot }) => likedAccountKey(snapshot.accountKey) === accountKey)
      .sort((a, b) => b.snapshot.fetchedAt - a.snapshot.fetchedAt);
    return matching[0]?.snapshot ?? null;
  }

  enqueueWrite(write) {
    const result = this.writeLock.then(write);
    this.writeLock = result.catch(() => {});
    return result;
  }

  save(input = {}, now = Date.now()) {
    return this.enqueueWrite(() => this.saveSnapshot(input, now));
  }

  async saveSnapshot(input, now, slots) {
    const { accountKey: account, tracks, skipped = 0, source = "", revision = null } =
      input && typeof input === "object" ? input : {};
    const trackCount = Array.isArray(tracks) ? tracks.length : 0;
    const fail = (status, serializedBytes = 0) => {
      this.lastSaveReport = { status, trackCount, serializedBytes };
      return false;
    };
    const accountKey = likedAccountKey(account);
    if (!accountKey) return fail("account-unavailable");
    if (!Array.isArray(tracks)) return fail("invalid-input");
    if (typeof this.storage?.write !== "function" || typeof this.storage?.read !== "function")
      return fail("storage-unavailable");
    const compactTracks = tracks.map(compactTrack);
    if (compactTracks.some((track) => !track)) return fail("invalid-entry");
    const existing = slots ?? await this.readSlots();
    const latest = Math.max(-1, ...existing.map(({ snapshot }) => snapshot.fetchedAt));
    const fetchedAt = Math.max(Number.isFinite(now) ? now : Date.now(), latest + 1);
    const snapshot = {
      schemaVersion: LIKED_SNAPSHOT_VERSION,
      accountKey,
      revision: typeof revision === "string" ? revision.slice(0, 4096) : null,
      fetchedAt,
      complete: true,
      uri: LIKED_URI,
      name: "Liked Songs",
      source: typeof source === "string" ? source.slice(0, 120) : "",
      skipped: Number.isSafeInteger(skipped) && skipped >= 0 ? skipped : 0,
      tracks: compactTracks,
    };
    const serialized = JSON.stringify(snapshot);
    const serializedBytes = Buffer.byteLength(serialized, "utf8");
    if (serializedBytes > LIKED_SNAPSHOT_MAX_BYTES) return fail("too-large", serializedBytes);
    if (!hasSnapshotShape(snapshot)) return fail("invalid-snapshot", serializedBytes);

    const matching = existing
      .filter(({ snapshot: value }) => likedAccountKey(value.accountKey) === accountKey)
      .sort((a, b) => b.snapshot.fetchedAt - a.snapshot.fetchedAt);
    const invalidSlot = SNAPSHOT_PATHS.findIndex((path, index) => !existing.some((slot) => slot.index === index));
    const targetIndex = matching.length
      ? 1 - matching[0].index
      : invalidSlot >= 0
        ? invalidSlot
        : existing.reduce((oldest, slot) => slot.snapshot.fetchedAt < oldest.snapshot.fetchedAt ? slot : oldest).index;
    const path = SNAPSHOT_PATHS[targetIndex];
    try {
      await this.storage.write(path, serialized);
      const verified = parseSnapshot(await this.storage.read(path));
      const valid = Boolean(
        verified &&
        likedAccountKey(verified.accountKey) === accountKey &&
        verified.fetchedAt === fetchedAt &&
        verified.tracks.length === tracks.length &&
        verified.tracks.every((track, index) => track.uri === compactTracks[index].uri),
      );
      if (!valid) return fail("verification-failed", serializedBytes);
      this.lastSaveReport = { status: "saved", trackCount, serializedBytes };
      return true;
    } catch {
      return fail("storage-error", serializedBytes);
    }
  }

  mergeMetadata(account, patches) {
    return this.enqueueWrite(() => this.mergeSnapshotMetadata(account, patches));
  }

  async mergeSnapshotMetadata(account, patches) {
    const accountKey = likedAccountKey(account);
    const slots = accountKey ? await this.readSlots() : [];
    const snapshot = slots
      .filter(slot => likedAccountKey(slot.snapshot.accountKey) === accountKey)
      .sort((a, b) => b.snapshot.fetchedAt - a.snapshot.fetchedAt)[0]?.snapshot;
    if (!snapshot || !Array.isArray(patches))
      return { saved: false, updated: 0, status: accountKey ? "snapshot-unavailable" : "account-unavailable" };
    const byUri = new Map();
    for (const patch of patches) {
      if (!patch || !TRACK_URI.test(patch.uri || "") || !patch.metadata || typeof patch.metadata !== "object") continue;
      byUri.set(patch.uri, patch.metadata);
    }
    let updated = 0;
    const tracks = snapshot.tracks.map(track => {
      const metadata = byUri.get(track.uri);
      if (!metadata) return track;
      const merged = { ...track };
      if (typeof metadata.title === "string" && metadata.title.trim()) merged.title = boundedText(metadata.title, 256);
      if (typeof metadata.artist === "string" && metadata.artist.trim()) merged.artist = boundedText(metadata.artist, 512);
      if (Array.isArray(metadata.artists)) {
        const artists = metadata.artists.slice(0, 1).map(artist => {
          const name = boundedText(artist?.name, 160);
          const uri = boundedText(artist?.uri || (name === track.artists?.[0]?.name ? track.artists[0].uri : ""), 80);
          return { name, ...(uri ? { uri } : {}) };
        }).filter(artist => artist.name);
        if (artists.length) merged.artists = artists;
      }
      if (typeof metadata.album === "string" && metadata.album.trim()) merged.album = boundedText(metadata.album, 256);
      if (Number.isSafeInteger(metadata.durationMs) && metadata.durationMs > 0) merged.durationMs = metadata.durationMs;
      if (Number.isSafeInteger(metadata.durationMs) && metadata.durationMs > 0 || merged.title !== track.title || merged.artist !== track.artist || merged.artists !== track.artists) {
        delete merged.metadataUnavailable;
        updated++;
      }
      return merged;
    });
    if (!updated) return { saved: true, updated: 0, status: "no-matching-metadata" };
    const saved = await this.saveSnapshot({
      accountKey,
      tracks,
      skipped: snapshot.skipped,
      source: snapshot.source,
      revision: snapshot.revision,
    }, Date.now(), slots);
    return { saved, updated: saved ? updated : 0, status: saved ? "saved" : this.lastSaveReport.status };
  }
}
