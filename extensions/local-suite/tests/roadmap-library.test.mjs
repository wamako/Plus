import test from "node:test";
import assert from "node:assert/strict";
import {
  LIKED_SNAPSHOT_MAX_BYTES,
  LikedSongsSnapshotStore,
  isCompleteLikedSnapshot,
} from "../shared/library-snapshot.mjs";
import { LIKED_URI } from "../shared/liked-songs.mjs";
import { DataClient, formatLikedLoadTiming } from "../shared/data.mjs";
import { RequestError } from "../shared/net.mjs";

const track = (n, extra = {}) => ({
  uri: `spotify:track:${String(n).padStart(22, "0")}`,
  title: `Track ${n}`,
  artist: "Artist",
  ...extra,
});

function memoryStorage() {
  const files = new Map();
  return {
    files,
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
}

test("Liked Songs snapshots are complete, bounded, and scoped to the matching account", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  assert.equal(await store.save({ accountKey: "Self", tracks: [track(1)], source: "saved collection" }, 100), true);
  assert.equal((await store.read("self")).tracks[0].uri, track(1).uri);
  assert.equal(await store.read("other-account"), null);
  assert.equal(await store.save({ accountKey: "other-account", tracks: [track(2)] }, 200), true);
  assert.equal((await store.read("self")).tracks[0].uri, track(1).uri);
  assert.equal((await store.read("other-account")).tracks[0].uri, track(2).uri);
});

test("incomplete, duplicate, malformed, or account-mismatched snapshots are ignored", async () => {
  const valid = {
    schemaVersion: 1, accountKey: "self", revision: null, fetchedAt: 100,
    complete: true, uri: LIKED_URI, skipped: 0, tracks: [track(1)],
  };
  assert.equal(isCompleteLikedSnapshot(valid, "self"), true);
  assert.equal(isCompleteLikedSnapshot({ ...valid, complete: false }, "self"), false);
  assert.equal(isCompleteLikedSnapshot({ ...valid, accountKey: "other" }, "self"), false);
  assert.equal(isCompleteLikedSnapshot({ ...valid, tracks: [track(1), track(1)] }, "self"), false);
  const storage = memoryStorage();
  storage.files.set("liked-songs-snapshot-a-v1.json", "{broken json");
  storage.files.set("liked-songs-snapshot-b-v1.json", JSON.stringify({ ...valid, complete: false }));
  assert.equal(await new LikedSongsSnapshotStore(storage).read("self"), null);
});

test("a failed replacement preserves the previous complete snapshot", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  assert.equal(await store.save({ accountKey: "self", tracks: [track(1)] }, 100), true);
  const originalRead = storage.read;
  const originalWrite = storage.write;
  storage.write = async (path) => {
    if (path === "liked-songs-snapshot-b-v1.json") throw new Error("disk full");
    return originalWrite(path, "");
  };
  assert.equal(await store.save({ accountKey: "self", tracks: [track(2)] }, 200), false);
  assert.equal(store.lastSaveReport.status, "storage-error");
  storage.read = originalRead;
  assert.equal((await store.read("self")).tracks[0].uri, track(1).uri);
});

test("metadata patches preserve account, URI order, dates, and unaffected snapshot rows", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  const source = [
    track(1, { addedAt: 100, liked: true, metadataUnavailable: true }),
    track(2, { addedAt: 200, liked: true, metadataUnavailable: true }),
    track(3, { addedAt: 300, liked: true, metadataUnavailable: true }),
  ];
  assert.equal(await store.save({ accountKey: "self", tracks: source, source: "Liked Songs" }, 1000), true);
  const merged = await store.mergeMetadata("self", [{
    uri: track(2).uri,
    metadata: { title: "Recovered song", artist: "Recovered artist", album: "Recovered album", durationMs: 184000 },
  }]);
  assert.deepEqual(merged, { saved: true, updated: 1, status: "saved" });
  const saved = await store.read("self");
  assert.deepEqual(saved.tracks.map(value => value.uri), source.map(value => value.uri));
  assert.deepEqual(saved.tracks.map(value => value.addedAt), [100, 200, 300]);
  assert.equal(saved.tracks[1].title, "Recovered song");
  assert.equal(saved.tracks[1].artist, "Recovered artist");
  assert.equal(saved.tracks[1].album, "Recovered album");
  assert.equal(saved.tracks[1].durationMs, 184000);
  assert.equal(saved.tracks[1].metadataUnavailable, undefined);
  assert.equal(saved.tracks[0].metadataUnavailable, true);
  assert.equal(saved.tracks[2].metadataUnavailable, true);
  assert.equal(await store.read("other-account"), null);
});

test("metadata merge refuses an unavailable account and keeps the prior snapshot", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  assert.equal(await store.save({ accountKey: "self", tracks: [track(1)] }, 100), true);
  const before = await store.read("self");
  const result = await store.mergeMetadata("", [{ uri: track(1).uri, metadata: { durationMs: 1000 } }]);
  assert.equal(result.saved, false);
  assert.equal(result.status, "account-unavailable");
  assert.deepEqual(await store.read("self"), before);
});

test("long metadata fields are bounded instead of rejecting the full snapshot", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  const long = track(1, {
    title: "t".repeat(300),
    artist: "a".repeat(600),
    album: "b".repeat(300),
  });
  assert.equal(await store.save({ accountKey: "self", tracks: [long] }, 100), true);
  const saved = (await store.read("self")).tracks[0];
  assert.equal(saved.title.length, 256);
  assert.equal(saved.artist.length, 512);
  assert.equal(saved.album.length, 256);
});

test("ten-thousand-track snapshots fit the entry guard and oversize snapshots are not stored", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  const tracks = Array.from({ length: 10_000 }, (_, i) => track(i));
  assert.equal(await store.save({ accountKey: "self", tracks }, 100), true);
  assert.equal((await store.read("self")).tracks.length, 10_000);
  const oversized = Array.from({ length: 17_580 }, (_, i) =>
    track(i, { artist: "a".repeat(512) }));
  assert.equal(await store.save({ accountKey: "self", tracks: oversized }, 200), false);
  assert.equal(store.lastSaveReport.status, "too-large");
  assert.ok(store.lastSaveReport.serializedBytes > LIKED_SNAPSHOT_MAX_BYTES);
  assert.equal((await store.read("self")).tracks.length, 10_000);
});

test("a 17,580-track snapshot retains preview fields within the storage byte cap", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  const tracks = Array.from({ length: 17_580 }, (_, index) => ({
    ...track(index, {
      title: `Representative song title ${index}`,
      artist: `Primary Artist ${index % 900}, Featured Artist`,
      artists: [
        { name: `Primary Artist ${index % 900}`, uri: `spotify:artist:${String(index % 900).padStart(22, "0")}` },
        { name: "Featured Artist", uri: `spotify:artist:${"1".repeat(22)}` },
      ],
      album: `Representative album ${index % 4200}`,
      albumUri: `spotify:album:${String(index % 4200).padStart(22, "0")}`,
      image: `https://i.scdn.co/image/${"abcdef0123456789".repeat(2).slice(0, 40)}`,
      durationMs: 214_000,
      explicit: false,
      available: true,
      releaseDate: "2024-03-07",
      releaseType: "album",
      addedAt: 1_760_000_000_000 - index,
      popularity: 62,
      liked: true,
      genres: [],
      features: { energy: 0.72, danceability: 0.48 },
      sourceIndex: index,
      metadataStatus: "This verbose status is not needed in a warm preview.",
    }),
  }));

  assert.equal(await store.save({ accountKey: "self", tracks }, 100), true);
  const stored = [...storage.files.values()][0];
  assert.ok(Buffer.byteLength(stored, "utf8") <= LIKED_SNAPSHOT_MAX_BYTES);
  const snapshot = await store.read("self");
  assert.equal(snapshot.tracks.length, 17_580);
  assert.equal(snapshot.tracks[0].title, "Representative song title 0");
  assert.equal(snapshot.tracks[0].artists[0].name, "Primary Artist 0");
  assert.equal(snapshot.tracks[0].durationMs, 214_000);
  assert.equal(snapshot.tracks[0].releaseDate, "2024-03-07");
  assert.equal("image" in snapshot.tracks[0], false);
  assert.equal("features" in snapshot.tracks[0], false);
});

test("a warm Quick Load publishes the complete cached library before refresh finishes", async () => {
  const files = new Map();
  const cache = {
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    LikedSongs: { getAccount: async () => ({ username: "self" }) },
    Player: { getState: () => ({ contextUri: LIKED_URI }) },
  };
  let refreshPending = false;
  let releaseContext;
  let contextRequested;
  const client = new DataClient(api, async (url) => {
    if (url.includes("/context-resolve/")) {
      if (refreshPending) {
        contextRequested?.();
        return new Promise((resolve) => { releaseContext = resolve; });
      }
      throw new RequestError("HTTP 404", 404);
    }
    if (url.includes("/collection/v2/paging")) throw new RequestError("HTTP 404", 404);
    return {
      items: [{ track: { ...track(1), name: "Track 1", artists: [{ name: "Artist" }], album: { name: "Album" } } }],
      total: 1,
      next: null,
    };
  });

  await client.collection(LIKED_URI, { cancelled: false });
  refreshPending = true;
  const job = { cancelled: false };
  const snapshotReady = new Promise((resolve) => { contextRequested = resolve; });
  let displayed;
  const refreshed = client.collection(LIKED_URI, job, () => {}, {
    onSnapshot: (snapshot) => { displayed = snapshot; },
  });

  await snapshotReady;
  assert.equal(displayed.cacheSnapshot, true);
  assert.equal(displayed.loadTiming.cacheHit, true);
  assert.equal(displayed.tracks.length, 1);
  assert.equal(displayed.tracks[0].uri, track(1).uri);

  job.cancelled = true;
  releaseContext({ pages: [] });
  await assert.rejects(refreshed, /cancelled/i);
});

test("a saved username can key snapshots when account identity APIs are unavailable", async () => {
  const files = new Map();
  const cache = {
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    Player: { getState: () => ({ contextUri: "spotify:playlist:0123456789012345678901" }) },
  };
  let refreshPending = false;
  let releaseContext;
  let signalContext;
  const contextRequested = new Promise((resolve) => { signalContext = resolve; });
  const client = new DataClient(api, async (url) => {
    if (url.includes("/context-resolve/")) {
      if (refreshPending) {
        signalContext();
        return new Promise((resolve) => { releaseContext = resolve; });
      }
      throw new RequestError("HTTP 404", 404);
    }
    if (url.includes("/collection/v2/paging")) throw new RequestError("HTTP 404", 404);
    return {
      items: [{ track: { ...track(1), name: "Track 1", artists: [{ name: "Artist" }], album: { name: "Album" } } }],
      total: 1,
      next: null,
    };
  });

  let loaded;
  const first = await client.collection(LIKED_URI, { cancelled: false }, () => {}, {
    username: "self",
    onLoaded: (value) => { loaded = value; },
  });
  assert.equal(first.loadTiming.snapshotSave, "saved");
  assert.equal(loaded.tracks[0].uri, track(1).uri);
  assert.match(formatLikedLoadTiming(first.loadTiming), /snapshot saved/);
  assert.ok(files.size > 0);

  refreshPending = true;
  const job = { cancelled: false };
  let displayed;
  const refreshed = client.collection(LIKED_URI, job, () => {}, {
    username: "self",
    onSnapshot: (snapshot) => { displayed = snapshot; },
  });
  await contextRequested;
  assert.equal(displayed.cacheSnapshot, true);
  assert.equal(displayed.loadTiming.cacheHit, true);
  assert.equal(displayed.tracks.length, 1);

  job.cancelled = true;
  releaseContext({ pages: [] });
  await assert.rejects(refreshed, /cancelled/i);
});

test("snapshot write failures are visible while preserving the completed library read", async () => {
  const cache = {
    read: async () => null,
    write: async () => { throw new Error("disk full"); },
  };
  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    LikedSongs: { getAccount: async () => ({ username: "self" }) },
    Player: { getState: () => ({ contextUri: "spotify:playlist:0123456789012345678901" }) },
  };
  const client = new DataClient(api, async (url) => {
    if (url.includes("/context-resolve/") || url.includes("/collection/v2/paging"))
      throw new RequestError("HTTP 404", 404);
    return {
      items: [{ track: { ...track(1), name: "Track 1", artists: [{ name: "Artist" }], album: { name: "Album" } } }],
      total: 1,
      next: null,
    };
  });

  let loaded;
  const result = await client.collection(LIKED_URI, { cancelled: false }, () => {}, {
    onLoaded: (value) => { loaded = value; },
  });
  assert.equal(result.tracks[0].uri, track(1).uri);
  assert.equal(result.loadTiming.snapshotSave, "failed");
  assert.equal(result.loadTiming.snapshotSaveReport.status, "storage-error");
  assert.equal(loaded.tracks[0].uri, track(1).uri);
  assert.match(formatLikedLoadTiming(result.loadTiming), /snapshot save failed/);
});

test("a saved username override cannot reuse a different current account's snapshot", async () => {
  const files = new Map();
  const cache = {
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
  await new LikedSongsSnapshotStore(cache).save({ accountKey: "self", tracks: [track(1)] }, 100);
  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    LikedSongs: { getAccount: async () => ({ username: "self" }) },
  };
  let markRequest;
  let releaseContext;
  const requestStarted = new Promise((resolve) => { markRequest = resolve; });
  const client = new DataClient(api, async (url) => {
    assert.match(url, /spotify:user:other:collection/);
    markRequest();
    return new Promise((resolve) => { releaseContext = resolve; });
  });
  const job = { cancelled: false };
  let displayed;
  const refresh = client.collection(LIKED_URI, job, () => {}, {
    username: "other",
    onSnapshot: (snapshot) => { displayed = snapshot; },
  });
  await requestStarted;
  assert.equal(displayed, undefined);
  job.cancelled = true;
  releaseContext({ pages: [] });
  await assert.rejects(refresh, /cancelled/i);
});

test("queued refresh and metadata merges rotate slots safely with three reads per merge", async () => {
  const storage = memoryStorage(), originalRead = storage.read;
  const store = new LikedSongsSnapshotStore(storage);
  let reads = 0;
  storage.read = async path => { reads++; return originalRead(path); };
  const rows = [track(1), track(2)];
  const artist = {name: "Artist", uri: "spotify:artist:" + "a".repeat(22)};
  const refresh = store.save({accountKey: "self", tracks: rows});
  const first = store.mergeMetadata("self", [{uri: rows[0].uri, metadata: {artists: [artist], durationMs: 1000}}]);
  const second = store.mergeMetadata("self", [{uri: rows[1].uri, metadata: {durationMs: 2000}}]);
  assert.deepEqual((await Promise.all([refresh, first, second])).map(value => value.saved ?? value), [true, true, true]);
  assert.equal(reads, 9, "two slot reads and one verification per write");
  const saved = await store.read("self");
  assert.deepEqual(saved.tracks.map(row => row.durationMs), [1000, 2000]);
  assert.equal(saved.tracks[0].artists[0].uri, artist.uri);
});
