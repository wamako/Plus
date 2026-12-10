import test from "node:test";
import assert from "node:assert/strict";
import {
  LIKED_SNAPSHOT_MAX_BYTES,
  LikedSongsSnapshotStore,
  isCompleteLikedSnapshot,
  reconcileTrackMetadata,
} from "../shared/library-snapshot.mjs";
import { LIKED_URI } from "../shared/liked-songs.mjs";
import { DataClient, formatLikedLoadTiming } from "../shared/data.mjs";
import { RequestError } from "../shared/net.mjs";
import { collectionResponse } from "./fixtures/collection.mjs";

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

test("reconciles checkpoint metadata during a concurrent live Liked Songs refresh while preserving live membership and order", async () => {
  const files = new Map();
  const cache = {
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
  const initialStore = new LikedSongsSnapshotStore(cache);
  await initialStore.save({
    accountKey: "self",
    tracks: [
      track(1, { title: "Track metadata unavailable", artist: "", durationMs: null, metadataUnavailable: true }),
      track(2, { title: "Track metadata unavailable", artist: "", durationMs: null, metadataUnavailable: true }),
      track(3, { title: "Track metadata unavailable", artist: "", durationMs: null, metadataUnavailable: true }),
    ],
    source: "Spotify Liked Songs context",
  }, 100);

  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    LikedSongs: { getAccount: async () => ({ username: "self" }) },
    Player: { getState: () => ({ contextUri: LIKED_URI }) },
  };

  let signalPaused;
  let resumeRefresh;
  const pausedAfterSnapshot = new Promise((resolve) => { signalPaused = resolve; });
  const client = new DataClient(api, async (url) => {
    if (url.includes("/context-resolve/")) {
      signalPaused();
      return new Promise((resolve) => { resumeRefresh = resolve; });
    }
    throw new RequestError("HTTP 404", 404);
  });

  let snapshotSeen = null;
  const refreshPromise = client.collection(LIKED_URI, { cancelled: false }, () => {}, {
    onSnapshot: (snapshot) => { snapshotSeen = snapshot; },
  });

  await pausedAfterSnapshot;
  assert.equal(snapshotSeen.tracks.length, 3);

  const artistUri = "spotify:artist:" + "b".repeat(22);
  const checkpoint = await client.likedSnapshots.mergeMetadata("self", [{
    uri: track(2).uri,
    metadata: {
      title: "Recovered Song 2",
      artist: "Recovered Artist",
      artists: [{ name: "Recovered Artist", uri: artistUri }],
      album: "Recovered Album",
      durationMs: 195000,
    },
  }]);
  assert.deepEqual(checkpoint, { saved: true, updated: 1, status: "saved" });

  // Live refresh drops track(1), reorders track(3) before track(2), and adds track(4),
  // all without track metadata.
  resumeRefresh({
    uri: LIKED_URI,
    pages: [{
      tracks: [
        { uri: track(3).uri },
        { uri: track(2).uri },
        { uri: track(4).uri },
      ],
    }],
  });

  const refreshed = await refreshPromise;
  const expectedOrder = [track(3).uri, track(2).uri, track(4).uri];
  assert.deepEqual(refreshed.tracks.map(t => t.uri), expectedOrder);
  assert.equal(refreshed.tracks[1].title, "Recovered Song 2");
  assert.equal(refreshed.tracks[1].artist, "Recovered Artist");
  assert.equal(refreshed.tracks[1].album, "Recovered Album");
  assert.equal(refreshed.tracks[1].durationMs, 195000);
  assert.equal(Boolean(refreshed.tracks[1].metadataUnavailable), false);

  const stored = await client.likedSnapshots.read("self");
  assert.deepEqual(stored.tracks.map(t => t.uri), expectedOrder);
  assert.equal(stored.tracks.some(t => t.uri === track(1).uri), false, "removed track must not be resurrected");
  assert.equal(stored.tracks[1].title, "Recovered Song 2");
  assert.equal(stored.tracks[1].artist, "Recovered Artist");
  assert.equal(stored.tracks[1].artists[0].uri, artistUri);
  assert.equal(stored.tracks[1].album, "Recovered Album");
  assert.equal(stored.tracks[1].durationMs, 195000);
  assert.equal(stored.tracks[1].metadataUnavailable, undefined);
  assert.equal(stored.tracks[0].metadataUnavailable, true);
  assert.equal(stored.tracks[2].metadataUnavailable, true);
});

test("snapshot save reconciles missing same-account fields without crossing accounts", async () => {
  const storage = memoryStorage();
  const store = new LikedSongsSnapshotStore(storage);
  const storedArtistUri = "spotify:artist:" + "c".repeat(22);

  assert.equal(await store.save({
    accountKey: "other-account",
    tracks: [track(1, { title: "Other Account Title", artist: "Other Artist", durationMs: 240000 })],
  }, 100), true);

  assert.equal(await store.save({
    accountKey: "self",
    tracks: [track(2, {
      title: "Stored Title 2",
      artist: "Stored Artist 2",
      artists: [{ name: "Live Artist 2", uri: storedArtistUri }],
      album: "Stored Album 2",
      durationMs: 182000,
      addedAt: 500,
    })],
  }, 200), true);

  // Save under "self": track(1) must NOT inherit from "other-account";
  // track(2) with partial live metadata keeps missing stored fields and latest addedAt.
  assert.equal(await store.save({
    accountKey: "self",
    tracks: [
      track(1, { title: "Track metadata unavailable", artist: "", metadataUnavailable: true }),
      {
        uri: track(2).uri,
        title: "Live Title 2",
        artist: "Live Artist 2",
        artists: [{ name: "Live Artist 2" }],
        addedAt: 9999,
      },
    ],
  }, 300), true);

  const selfSaved = await store.read("self");
  assert.equal(selfSaved.tracks[0].title, "Track metadata unavailable");
  assert.equal(selfSaved.tracks[0].durationMs, undefined);
  assert.equal(selfSaved.tracks[0].metadataUnavailable, true);

  assert.equal(selfSaved.tracks[1].title, "Live Title 2");
  assert.equal(selfSaved.tracks[1].artist, "Live Artist 2");
  assert.equal(selfSaved.tracks[1].artists[0].uri, storedArtistUri);
  assert.equal(selfSaved.tracks[1].album, "Stored Album 2");
  assert.equal(selfSaved.tracks[1].durationMs, 182000);
  assert.equal(selfSaved.tracks[1].addedAt, 9999);
});

test("reconcileTrackMetadata preserves stored artist name and URI for partial artist placeholders without crossing artists", () => {
  const sameArtistUri = "spotify:artist:" + "d".repeat(22);
  const differentArtistUri = "spotify:artist:" + "e".repeat(22);
  const stored = {
    uri: track(1).uri,
    title: "Stored Title",
    artist: "Recovered Artist",
    artists: [{ name: "Recovered Artist", uri: sameArtistUri }],
  };

  // Empty artist placeholder keeps stored name, URI, and artist label while preserving live title.
  const fromEmpty = reconcileTrackMetadata({
    uri: track(1).uri,
    title: "Live Title",
    artist: "",
    artists: [{ name: "", uri: "" }],
  }, stored);
  assert.equal(fromEmpty.title, "Live Title");
  assert.equal(fromEmpty.artist, "Recovered Artist");
  assert.deepEqual(fromEmpty.artists, [{ name: "Recovered Artist", uri: sameArtistUri }]);

  // Partial entry carrying only matching artist URI recovers artist name.
  const fromUriOnly = reconcileTrackMetadata({
    uri: track(1).uri,
    title: "Live Title",
    artist: "",
    artists: [{ name: "", uri: sameArtistUri }],
  }, stored);
  assert.equal(fromUriOnly.artist, "Recovered Artist");
  assert.deepEqual(fromUriOnly.artists, [{ name: "Recovered Artist", uri: sameArtistUri }]);

  // Different artist name never inherits stored URI.
  const differentArtist = reconcileTrackMetadata({
    uri: track(1).uri,
    title: "Live Title",
    artist: "Different Live Artist",
    artists: [{ name: "Different Live Artist", uri: "" }],
  }, {
    ...stored,
    artists: [{ name: "Old Stored Artist", uri: differentArtistUri }],
  });
  assert.equal(differentArtist.artist, "Different Live Artist");
  assert.deepEqual(differentArtist.artists, [{ name: "Different Live Artist", uri: "" }]);
});

test("DataClient.likedSongs retains recovered artist name/URI with partial context metadata and preserves live addedAt", async () => {
  const artistUri = "spotify:artist:" + "f".repeat(22);
  const recoveryPatch = [{
    uri: track(1).uri,
    metadata: {
      title: "Recovered Title",
      artist: "Recovered Artist",
      artists: [{ name: "Recovered Artist", uri: artistUri }],
      album: "Recovered Album",
      durationMs: 195000,
    },
  }];

  // Case A: context feed returns title with empty artist placeholder.
  {
    const files = new Map();
    const cache = {
      read: async (path) => files.get(path) ?? null,
      write: async (path, value) => files.set(path, value),
    };
    await new LikedSongsSnapshotStore(cache).save({
      accountKey: "self",
      tracks: [track(1, { title: "Track metadata unavailable", artist: "", metadataUnavailable: true, addedAt: 1000 })],
    }, 100);
    const api = {
      Platform: {
        Session: { accessToken: "test-token" },
        Storage: { get: () => null, set: () => {}, Cache: cache },
      },
      LikedSongs: { getAccount: async () => ({ username: "self" }) },
      Player: { getState: () => ({ contextUri: LIKED_URI }) },
    };
    let signalPaused;
    let resumeRefresh;
    const paused = new Promise((resolve) => { signalPaused = resolve; });
    const client = new DataClient(api, async (url) => {
      if (url.includes("/context-resolve/")) {
        signalPaused();
        return new Promise((resolve) => { resumeRefresh = resolve; });
      }
      throw new RequestError("HTTP 404", 404);
    });

    const refreshPromise = client.collection(LIKED_URI, { cancelled: false }, () => {}, { onSnapshot: () => {} });
    await paused;
    assert.equal((await client.likedSnapshots.mergeMetadata("self", recoveryPatch)).saved, true);

    resumeRefresh({
      uri: LIKED_URI,
      pages: [{
        tracks: [{
          uri: track(1).uri,
          metadata: { title: "Live Context Title", artist_name: "", artist_uri: "" },
        }],
      }],
    });

    const refreshed = await refreshPromise;
    assert.equal(refreshed.tracks[0].title, "Live Context Title");
    assert.equal(refreshed.tracks[0].artist, "Recovered Artist");
    assert.equal(refreshed.tracks[0].artists[0].name, "Recovered Artist");
    assert.equal(refreshed.tracks[0].artists[0].uri, artistUri);
    assert.equal(refreshed.tracks[0].album, "Recovered Album");
    assert.equal(refreshed.tracks[0].durationMs, 195000);

    const saved = await client.likedSnapshots.read("self");
    assert.equal(saved.tracks[0].title, "Live Context Title");
    assert.equal(saved.tracks[0].artist, "Recovered Artist");
    assert.equal(saved.tracks[0].artists[0].name, "Recovered Artist");
    assert.equal(saved.tracks[0].artists[0].uri, artistUri);
    assert.equal(saved.tracks[0].album, "Recovered Album");
    assert.equal(saved.tracks[0].durationMs, 195000);
  }

  // Case B: collection-v2 feed supplies authoritative live addedAt while retaining checkpoint metadata.
  {
    const files = new Map();
    const cache = {
      read: async (path) => files.get(path) ?? null,
      write: async (path, value) => files.set(path, value),
    };
    await new LikedSongsSnapshotStore(cache).save({
      accountKey: "self",
      tracks: [track(1, { title: "Track metadata unavailable", artist: "", metadataUnavailable: true, addedAt: 1000 })],
    }, 100);
    const api = {
      Platform: {
        Session: { accessToken: "test-token" },
        Storage: { get: () => null, set: () => {}, Cache: cache },
      },
      LikedSongs: { getAccount: async () => ({ username: "self" }) },
      Player: { getState: () => ({ contextUri: LIKED_URI }) },
    };
    let signalPaused;
    let resumeCollection;
    const paused = new Promise((resolve) => { signalPaused = resolve; });
    const client = new DataClient(api, async (url) => {
      if (url.includes("/context-resolve/")) throw new RequestError("HTTP 404", 404);
      if (url.includes("/collection/v2/paging")) {
        signalPaused();
        return new Promise((resolve) => { resumeCollection = resolve; });
      }
      throw new RequestError("HTTP 404", 404);
    });

    const refreshPromise = client.collection(LIKED_URI, { cancelled: false }, () => {}, { onSnapshot: () => {} });
    await paused;
    assert.equal((await client.likedSnapshots.mergeMetadata("self", recoveryPatch)).saved, true);

    resumeCollection(collectionResponse([{ uri: track(1).uri, seconds: 1700000555 }]));
    const refreshed = await refreshPromise;
    assert.equal(refreshed.tracks[0].addedAt, 1700000555000);
    assert.equal(refreshed.tracks[0].artist, "Recovered Artist");
    assert.equal(refreshed.tracks[0].artists[0].name, "Recovered Artist");
    assert.equal(refreshed.tracks[0].artists[0].uri, artistUri);
    assert.equal(refreshed.tracks[0].durationMs, 195000);

    const saved = await client.likedSnapshots.read("self");
    assert.equal(saved.tracks[0].addedAt, 1700000555000);
    assert.equal(saved.tracks[0].artist, "Recovered Artist");
    assert.equal(saved.tracks[0].artists[0].name, "Recovered Artist");
    assert.equal(saved.tracks[0].artists[0].uri, artistUri);
    assert.equal(saved.tracks[0].durationMs, 195000);
  }
});

test("snapshot save and reconcileTrackMetadata preserve URI-only live artists without cross-artist leakage", async () => {
  const sameArtistUri = "spotify:artist:" + "g".repeat(22);
  const storedOtherUri = "spotify:artist:" + "h".repeat(22);
  const liveDifferentUri = "spotify:artist:" + "i".repeat(22);

  // Direct reconcileTrackMetadata guard: different live URI must not inherit stored.artist or stored URI.
  const directDifferent = reconcileTrackMetadata({
    uri: track(2).uri,
    title: "Live Track 2",
    artist: "",
    artists: [{ name: "", uri: liveDifferentUri }],
  }, {
    uri: track(2).uri,
    title: "Stored Track 2",
    artist: "Old Stored Artist",
    artists: [{ name: "Old Stored Artist", uri: storedOtherUri }],
  });
  assert.equal(directDifferent.artist, "");
  assert.deepEqual(directDifferent.artists, [{ name: "", uri: liveDifferentUri }]);

  // LikedSongsSnapshotStore.save must match same-artist URI-only entries and preserve different live URIs.
  const store = new LikedSongsSnapshotStore(memoryStorage());
  assert.equal(await store.save({
    accountKey: "self",
    tracks: [
      track(1, {
        title: "Stored Track 1",
        artist: "Same Artist",
        artists: [{ name: "Same Artist", uri: sameArtistUri }],
        durationMs: 210000,
      }),
      track(2, {
        title: "Stored Track 2",
        artist: "Old Stored Artist",
        artists: [{ name: "Old Stored Artist", uri: storedOtherUri }],
        durationMs: 220000,
      }),
    ],
  }, 100), true);

  assert.equal(await store.save({
    accountKey: "self",
    tracks: [
      {
        uri: track(1).uri,
        title: "Live Track 1",
        artist: "",
        artists: [{ name: "", uri: sameArtistUri }],
        addedAt: 5000,
      },
      {
        uri: track(2).uri,
        title: "Live Track 2",
        artist: "",
        artists: [{ name: "", uri: liveDifferentUri }],
        addedAt: 6000,
      },
    ],
  }, 200), true);

  const saved = await store.read("self");
  assert.equal(saved.tracks[0].title, "Live Track 1");
  assert.equal(saved.tracks[0].artist, "Same Artist");
  assert.deepEqual(saved.tracks[0].artists, [{ name: "Same Artist", uri: sameArtistUri }]);
  assert.equal(saved.tracks[0].addedAt, 5000);
  assert.equal(saved.tracks[0].durationMs, 210000);

  assert.equal(saved.tracks[1].title, "Live Track 2");
  assert.equal(saved.tracks[1].artist, "");
  assert.deepEqual(saved.tracks[1].artists, [{ uri: liveDifferentUri }]);
  assert.equal(saved.tracks[1].addedAt, 6000);
  assert.equal(saved.tracks[1].durationMs, 220000);
});

test("DataClient.likedSongs restores same-URI artist names and protects different URI-only live artists", async () => {
  const sameArtistUri = "spotify:artist:" + "j".repeat(22);
  const oldStoredUri = "spotify:artist:" + "k".repeat(22);
  const liveDifferentUri = "spotify:artist:" + "l".repeat(22);
  const files = new Map();
  const cache = {
    read: async (path) => files.get(path) ?? null,
    write: async (path, value) => files.set(path, value),
  };
  await new LikedSongsSnapshotStore(cache).save({
    accountKey: "self",
    tracks: [
      track(1, { title: "Track metadata unavailable", artist: "", metadataUnavailable: true }),
      track(2, { title: "Track metadata unavailable", artist: "", metadataUnavailable: true }),
    ],
  }, 100);
  const api = {
    Platform: {
      Session: { accessToken: "test-token" },
      Storage: { get: () => null, set: () => {}, Cache: cache },
    },
    LikedSongs: { getAccount: async () => ({ username: "self" }) },
    Player: { getState: () => ({ contextUri: LIKED_URI }) },
  };
  let signalPaused;
  let resumeRefresh;
  const paused = new Promise((resolve) => { signalPaused = resolve; });
  const client = new DataClient(api, async (url) => {
    if (url.includes("/context-resolve/")) {
      signalPaused();
      return new Promise((resolve) => { resumeRefresh = resolve; });
    }
    throw new RequestError("HTTP 404", 404);
  });

  const refreshPromise = client.collection(LIKED_URI, { cancelled: false }, () => {}, { onSnapshot: () => {} });
  await paused;
  assert.equal((await client.likedSnapshots.mergeMetadata("self", [
    {
      uri: track(1).uri,
      metadata: {
        title: "Recovered 1",
        artist: "Same Artist Name",
        artists: [{ name: "Same Artist Name", uri: sameArtistUri }],
        durationMs: 185000,
      },
    },
    {
      uri: track(2).uri,
      metadata: {
        title: "Recovered 2",
        artist: "Old Stored Name",
        artists: [{ name: "Old Stored Name", uri: oldStoredUri }],
        durationMs: 205000,
      },
    },
  ])).saved, true);

  resumeRefresh({
    uri: LIKED_URI,
    pages: [{
      tracks: [
        {
          uri: track(2).uri,
          metadata: { title: "Live Title 2", artist_name: "", artist_uri: liveDifferentUri },
        },
        {
          uri: track(1).uri,
          metadata: { title: "Live Title 1", artist_name: "", artist_uri: sameArtistUri },
        },
      ],
    }],
  });

  const refreshed = await refreshPromise;
  assert.deepEqual(refreshed.tracks.map((t) => t.uri), [track(2).uri, track(1).uri]);
  assert.equal(refreshed.tracks[0].title, "Live Title 2");
  assert.equal(refreshed.tracks[0].artist, "");
  assert.equal(refreshed.tracks[0].artists[0].uri, liveDifferentUri);
  assert.equal(refreshed.tracks[1].title, "Live Title 1");
  assert.equal(refreshed.tracks[1].artist, "Same Artist Name");
  assert.equal(refreshed.tracks[1].artists[0].name, "Same Artist Name");
  assert.equal(refreshed.tracks[1].artists[0].uri, sameArtistUri);

  const saved = await client.likedSnapshots.read("self");
  assert.deepEqual(saved.tracks.map((t) => t.uri), [track(2).uri, track(1).uri]);
  assert.equal(saved.tracks[0].title, "Live Title 2");
  assert.equal(saved.tracks[0].artist, "");
  assert.deepEqual(saved.tracks[0].artists, [{ uri: liveDifferentUri }]);
  assert.equal(saved.tracks[1].title, "Live Title 1");
  assert.equal(saved.tracks[1].artist, "Same Artist Name");
  assert.deepEqual(saved.tracks[1].artists, [{ name: "Same Artist Name", uri: sameArtistUri }]);
});

test("reconcileTrackMetadata prevents duplicate artist backfill and preserves canonical order across all cases", async () => {
  const uriA = "spotify:artist:" + "m".repeat(22);
  const uriB = "spotify:artist:" + "n".repeat(22);
  const uriC = "spotify:artist:" + "o".repeat(22);
  const conflictingUri = "spotify:artist:" + "p".repeat(22);

  // 1. live [empty, A] with stored [A]: must not positional-backfill A into slot 0.
  const emptyThenA = reconcileTrackMetadata({
    uri: track(1).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "", uri: "" }, { name: "Artist A", uri: uriA }],
  }, {
    uri: track(1).uri,
    title: "Stored Track",
    artist: "Artist A",
    artists: [{ name: "Artist A", uri: uriA }],
  });
  assert.equal(emptyThenA.artist, "Artist A");
  assert.deepEqual(emptyThenA.artists, [{ name: "", uri: "" }, { name: "Artist A", uri: uriA }]);

  // Also when slot 1 has name-only A or URI-only uriA against stored [A]: no duplicate backfill in slot 0.
  const emptyThenNameA = reconcileTrackMetadata({
    uri: track(1).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "", uri: "" }, { name: "Artist A", uri: "" }],
  }, {
    uri: track(1).uri,
    artist: "Artist A",
    artists: [{ name: "Artist A", uri: uriA }],
  });
  assert.equal(emptyThenNameA.artist, "Artist A");
  assert.deepEqual(emptyThenNameA.artists, [{ name: "", uri: "" }, { name: "Artist A", uri: uriA }]);

  // Snapshot save compacts [empty, A] cleanly without duplicating or dropping A.
  const store = new LikedSongsSnapshotStore(memoryStorage());
  assert.equal(await store.save({
    accountKey: "self",
    tracks: [track(1, { title: "Stored", artist: "Artist A", artists: [{ name: "Artist A", uri: uriA }], durationMs: 200000 })],
  }, 100), true);
  assert.equal(await store.save({
    accountKey: "self",
    tracks: [{ uri: track(1).uri, title: "Live Track", artist: "", artists: [{ name: "", uri: "" }, { name: "Artist A", uri: uriA }] }],
  }, 200), true);
  const savedEmptyThenA = await store.read("self");
  assert.equal(savedEmptyThenA.tracks[0].artist, "Artist A");
  assert.deepEqual(savedEmptyThenA.tracks[0].artists, [{ name: "Artist A", uri: uriA }]);

  // 2. URI-only live artist (matching stored URI restores name; non-matching keeps live URI).
  const uriOnlyMatched = reconcileTrackMetadata({
    uri: track(2).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "", uri: uriA }],
  }, {
    uri: track(2).uri,
    artist: "Artist A",
    artists: [{ name: "Artist A", uri: uriA }],
  });
  assert.equal(uriOnlyMatched.artist, "Artist A");
  assert.deepEqual(uriOnlyMatched.artists, [{ name: "Artist A", uri: uriA }]);

  // 3. Matching URI with different label preserves canonical live label and prevents slot 0 stored backfill.
  const matchingUriDifferentLabel = reconcileTrackMetadata({
    uri: track(3).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "", uri: "" }, { name: "Canonical Live A", uri: uriA }],
  }, {
    uri: track(3).uri,
    artist: "Stored Old Label",
    artists: [{ name: "Stored Old Label", uri: uriA }],
  });
  assert.equal(matchingUriDifferentLabel.artist, "Canonical Live A");
  assert.deepEqual(matchingUriDifferentLabel.artists, [{ name: "", uri: "" }, { name: "Canonical Live A", uri: uriA }]);

  // 4. Same-name compatible fallback attaches stored URI safely.
  const sameNameFallback = reconcileTrackMetadata({
    uri: track(4).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "Artist A", uri: "" }],
  }, {
    uri: track(4).uri,
    artist: "Artist A",
    artists: [{ name: "Artist A", uri: uriA }],
  });
  assert.equal(sameNameFallback.artist, "Artist A");
  assert.deepEqual(sameNameFallback.artists, [{ name: "Artist A", uri: uriA }]);

  // 5. Conflicting URI preserves canonical live URI and never grafts stored URI.
  const conflicting = reconcileTrackMetadata({
    uri: track(5).uri,
    title: "Live Track",
    artist: "",
    artists: [{ name: "", uri: "" }, { name: "Artist A", uri: conflictingUri }],
  }, {
    uri: track(5).uri,
    artist: "Artist A",
    artists: [{ name: "Artist A", uri: uriA }],
  });
  assert.equal(conflicting.artist, "Artist A");
  assert.deepEqual(conflicting.artists, [{ name: "", uri: "" }, { name: "Artist A", uri: conflictingUri }]);

  // 6. Multiple artists and order preservation (reordered + distinct positional backfill).
  const reorderedMulti = reconcileTrackMetadata({
    uri: track(6).uri,
    title: "Live Multi",
    artist: "",
    artists: [
      { name: "Artist B", uri: "" },
      { name: "", uri: uriA },
      { name: "Artist C", uri: uriC },
    ],
  }, {
    uri: track(6).uri,
    artist: "Artist A, Artist B",
    artists: [{ name: "Artist A", uri: uriA }, { name: "Artist B", uri: uriB }],
  });
  assert.equal(reorderedMulti.artist, "Artist B, Artist A, Artist C");
  assert.deepEqual(reorderedMulti.artists, [
    { name: "Artist B", uri: uriB },
    { name: "Artist A", uri: uriA },
    { name: "Artist C", uri: uriC },
  ]);

  const distinctPositionalBackfill = reconcileTrackMetadata({
    uri: track(7).uri,
    title: "Live Multi 2",
    artist: "",
    artists: [{ name: "", uri: "" }, { name: "Artist B", uri: uriB }],
  }, {
    uri: track(7).uri,
    artist: "Artist A, Artist B",
    artists: [{ name: "Artist A", uri: uriA }, { name: "Artist B", uri: uriB }],
  });
  assert.equal(distinctPositionalBackfill.artist, "Artist A, Artist B");
  assert.deepEqual(distinctPositionalBackfill.artists, [
    { name: "Artist A", uri: uriA },
    { name: "Artist B", uri: uriB },
  ]);
});
