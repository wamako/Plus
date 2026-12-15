import test from "node:test";
import assert from "node:assert/strict";
import { clean } from "../shared/model.mjs";
import {
  ShuffleClient,
  inversePermutation,
  comparePlannedObservedOrder,
} from "../shared/shuffle.mjs";
import { ListeningTracker } from "../shared/stats.mjs";
import { RatingsStore, StatsBridge, BookmarksStore } from "../shared/suite-store.mjs";
import { SmartSkipStore } from "../shared/smart-skip.mjs";
import {
  LOCAL_COLLECTION_IDS,
  seededRng,
  DiscoveryPrefsStore,
  subscribeDiscoveryPrefs,
  matchesDiscoveryFilters,
  buildLocalCollections,
  recommendLocal,
  recommendLocalWithDiagnostics,
  projectDiscoveryView,
} from "../shared/local-discovery.mjs";

const uri = (n) => `spotify:track:${String(n).padStart(22, "0")}`;
const TICKET_A = "12345678-1234-1234-1234-123456789aaa";
const TICKET_B = "12345678-1234-1234-1234-123456789bbb";

function makeShuffleFixture(initialQueue) {
  const storage = new Map();
  const calls = [];
  let currentUri = uri(99);
  let currentUid = "cur-uid-99";
  let playerCurrentUri = uri(99);
  let playerCurrentUid = "cur-uid-99";
  let playerStateError = null;
  let liveQueue = initialQueue.map((t, i) => ({
    ...t,
    uid: t.uid || `uid-${i}`,
    isQueued: Boolean(t.isQueued),
    provider: t.provider || (t.isQueued ? "queue" : "context"),
  }));
  let ticketSeq = 0;
  const ticketSnapshots = new Map();

  const snapshotState = () => ({
    currentPresent: Boolean(currentUri),
    currentUri: currentUri || "",
    currentUid: currentUri ? currentUid : "",
    tracks: liveQueue.map((t) => ({
      uri: t.uri,
      uid: t.uid,
      isQueued: Boolean(t.isQueued),
      provider: t.provider || (t.isQueued ? "queue" : "context"),
      title: t.title,
      artist: t.artist,
    })),
  });

  const fingerprint = (snap) =>
    JSON.stringify({
      currentPresent: snap.currentPresent,
      currentUri: snap.currentUri,
      currentUid: snap.currentUid,
      tracks: snap.tracks.map((t) => [t.uri, t.uid, Boolean(t.isQueued)]),
    });

  const api = {
    Platform: {
      Storage: {
        get: (k) => (storage.has(k) ? structuredClone(storage.get(k)) : null),
        set: (k, v) => storage.set(k, structuredClone(v)),
      },
    },
    Player: {
      getState: () => {
        if (playerStateError) throw playerStateError;
        if (playerCurrentUri === undefined) return null;
        return {
          trackUri: playerCurrentUri,
          uid: playerCurrentUid,
          isPlaying: Boolean(playerCurrentUri),
          isPaused: !playerCurrentUri,
        };
      },
      getCurrentTrack: () =>
        playerCurrentUri ? { uri: playerCurrentUri, uid: playerCurrentUid, title: "Current Song" } : null,
    },
    Queue: {
      get: () => ({
        revision: "rev-1",
        current: currentUri ? { uri: currentUri, uid: currentUid, metadata: {} } : null,
        next: liveQueue
          .filter((t) => t.isQueued)
          .map((t, i) => ({
            uri: t.uri,
            uid: t.uid || `q-${i}`,
            metadata: { title: t.title || "", artist_name: t.artist || "", is_queued: "true" },
          })),
        previous: [],
      }),
    },
    UpNext: {
      get: () => ({
        revision: "rev-1",
        current: currentUri ? { uri: currentUri, uid: currentUid, metadata: {} } : null,
        next: liveQueue
          .filter((t) => !t.isQueued)
          .map((t, i) => ({
            uri: t.uri,
            uid: t.uid || `u-${i}`,
            provider: t.provider || "context",
            metadata: { title: t.title || "", artist_name: t.artist || "", is_queued: "false" },
          })),
        previous: [],
      }),
    },
    ShufflePlus: {
      capabilities: async () => ({
        version: 1,
        host: 25,
        queueRevision: "observer-initial-cas",
        queueEntryProvider: "native-factory-default",
        observerReadiness: "await-initial-state",
        collectionVerification: "provider-aware-autoplay",
        collectionMode: "first-track-explicit-queue",
        route: "native-play-and-setqueue",
        queueMode: "native-editor-options",
        playerReady: true,
        limit: 10000,
      }),
      diagnostics: async () => ({ host: 25, mode: "queue", outcome: "confirmed" }),
      copyDiagnostics: async () => true,
      readback: async () => {
        calls.push({ op: "readback" });
        const snap = snapshotState();
        return {
          revision: "rev-1",
          currentPresent: snap.currentPresent,
          currentUri: snap.currentUri,
          currentUid: snap.currentUid,
          upcoming: snap.tracks,
        };
      },
      previewQueue: async () => {
        calls.push({ op: "previewQueue" });
        const snap = snapshotState();
        const ticket = `12345678-1234-1234-1234-${String(++ticketSeq).padStart(12, "0")}`;
        ticketSnapshots.set(ticket, { mode: "queue", fp: fingerprint(snap), count: snap.tracks.length });
        return {
          mode: "queue",
          ticket,
          count: snap.tracks.length,
          currentPresent: snap.currentPresent,
          currentUri: snap.currentUri,
          currentUid: snap.currentUid,
          tracks: snap.tracks,
        };
      },
      prepare: async (context, uris) => {
        calls.push({ op: "prepare", context, uris });
        const snap = snapshotState();
        const ticket = `12345678-1234-1234-1234-${String(++ticketSeq).padStart(12, "0")}`;
        ticketSnapshots.set(ticket, { mode: "collection", fp: fingerprint(snap), uris: [...uris] });
        return {
          mode: "collection",
          ticket,
          count: uris.length,
        };
      },
      apply: async (ticket, order) => {
        calls.push({ op: "apply", ticket, order });
        const issued = ticketSnapshots.get(ticket);
        if (!issued) throw new Error("SP_SHUFFLE_USED");
        ticketSnapshots.delete(ticket);
        const liveFp = fingerprint(snapshotState());
        if (issued.fp !== liveFp) {
          throw new Error("SP_SHUFFLE_STALE_ORDER");
        }
        if (issued.mode === "collection") {
          currentUri = issued.uris[0] || null;
          currentUid = "col-cur-1";
          playerCurrentUri = currentUri;
          playerCurrentUid = currentUid;
          liveQueue = issued.uris.slice(1).map((u, idx) => ({
            uri: u,
            uid: `assigned-${idx}`,
            isQueued: true,
            provider: "queue",
            title: `Song ${idx + 2}`,
            artist: "Artist",
          }));
        } else if (order.length === liveQueue.length) {
          const queuedSlots = liveQueue.filter((t) => t.isQueued).length;
          liveQueue = order.map((srcIdx, outIdx) => ({
            ...liveQueue[srcIdx],
            isQueued: outIdx < queuedSlots,
          }));
        }
        return {
          applied: order.length,
          verification: "visible-order",
          autoplayTailCount: 0,
          selectionCompleteInWindow: true,
        };
      },
    },
  };

  return {
    api,
    client: new ShuffleClient(api),
    storage,
    calls,
    getLiveQueue: () => liveQueue.map((t) => ({ ...t })),
    setLiveQueue: (next) => {
      liveQueue = next.map((t) => ({ ...t }));
    },
    setCurrentUri: (next, uid = next ? `uid-for-${next.slice(-4)}` : "") => {
      currentUri = next;
      currentUid = uid;
      playerCurrentUri = next;
      playerCurrentUid = uid;
    },
    setNativeCurrentOnly: (next, uid = "") => {
      currentUri = next;
      currentUid = uid;
    },
    setPlayerStateOnly: (next, uid = "", err = null) => {
      playerCurrentUri = next;
      playerCurrentUid = uid;
      playerStateError = err;
    },
  };
}

test("inversePermutation restores exact duplicate-URI occurrences and rejects malformed orders", () => {
  const original = [
    { uri: uri(1), title: "Dup A", occurrence: 0 },
    { uri: uri(1), title: "Dup B", occurrence: 1 },
    { uri: uri(2), title: "Unique", occurrence: 2 },
  ];
  const order = [2, 0, 1];
  const shuffled = order.map((i) => original[i]);
  const inv = inversePermutation(order);
  assert.deepEqual(inv, [1, 2, 0]);
  const restored = inv.map((i) => shuffled[i]);
  assert.deepEqual(restored, original);
  assert.equal(restored[0].occurrence, 0);
  assert.equal(restored[1].occurrence, 1);

  assert.deepEqual(inversePermutation([]), []);
  assert.throws(() => inversePermutation([0, 0]));
  assert.throws(() => inversePermutation([0, 2]));
  assert.throws(() => inversePermutation([-1, 0]));
  assert.throws(() => inversePermutation("not-array"));
});

test("comparePlannedObservedOrder distinguishes confirmed, skipped duplicate occurrence, out-of-order swap, and unknown state", () => {
  const planned = {
    mode: "collection",
    tracks: [
      { uri: uri(10), title: "First", occurrence: 0 },
      { uri: uri(1), title: "Dup 1", occurrence: 1 },
      { uri: uri(1), title: "Dup 2", occurrence: 2 },
      { uri: uri(2), title: "Song 2", occurrence: 3 },
    ],
  };

  // 1. Confirmed with trailing Autoplay and delimiter
  const confirmed = comparePlannedObservedOrder(planned, {
    currentUri: uri(10),
    upcoming: [
      { uri: uri(1), title: "Dup 1", provider: "queue", isQueued: true },
      { uri: uri(1), title: "Dup 2", provider: "queue", isQueued: true },
      { uri: uri(2), title: "Song 2", provider: "queue", isQueued: true },
      { uri: uri(50), title: "Auto 1", provider: "autoplay" },
      { uri: "spotify:meta:delimiter" },
    ],
  });
  assert.equal(confirmed.status, "confirmed");
  assert.equal(confirmed.currentMatches, true);
  assert.equal(confirmed.matchingPrefixCount, 3);
  assert.equal(confirmed.autoplayTailCount, 1);
  assert.equal(confirmed.skipped.length, 0);
  assert.equal(confirmed.unexpected.length, 0);

  // 2. Second duplicate occurrence of uri(1) skipped before uri(2)
  const skippedDup = comparePlannedObservedOrder(planned, {
    currentUri: uri(10),
    upcoming: [
      { uri: uri(1), title: "Dup 1", provider: "queue", isQueued: true },
      { uri: uri(2), title: "Song 2", provider: "queue", isQueued: true },
    ],
  });
  assert.equal(skippedDup.status, "partial");
  assert.equal(skippedDup.skipped.length, 1);
  assert.equal(skippedDup.skipped[0].uri, uri(1));
  assert.equal(skippedDup.skipped[0].occurrence, 2);

  // 3. Out-of-order late track placed first must not mark the remaining prefix as skipped
  const swapped = comparePlannedObservedOrder(
    {
      mode: "queue",
      currentUri: uri(99),
      tracks: [
        { uri: uri(1), occurrence: 0 },
        { uri: uri(2), occurrence: 1 },
        { uri: uri(3), occurrence: 2 },
        { uri: uri(4), occurrence: 3 },
      ],
    },
    {
      currentUri: uri(99),
      upcoming: [{ uri: uri(4) }, { uri: uri(1) }, { uri: uri(2) }, { uri: uri(3) }],
    },
  );
  assert.equal(swapped.status, "partial");
  assert.equal(swapped.skipped.length, 0);
  assert.equal(swapped.unexpected.length, 1);
  assert.equal(swapped.unexpected[0].uri, uri(4));

  // 4. Missing observed snapshot stays unknown
  const unknown = comparePlannedObservedOrder(planned, null);
  assert.equal(unknown.status, "unknown");
});

test("ShuffleClient guarded undo previews without mutation, restores duplicate-URI queue order, and blocks external edits", async () => {
  const initial = [
    { uri: uri(1), title: "Song A (1st)", artist: "Artist 1", uid: "uid-a1" },
    { uri: uri(1), title: "Song A (2nd)", artist: "Artist 1", uid: "uid-a2" },
    { uri: uri(2), title: "Song B", artist: "Artist 2", uid: "uid-b" },
  ];
  const f = makeShuffleFixture(initial);

  // Deterministic rng (() => 0) produces a non-identity permutation [1, 2, 0]
  const plan = await f.client.queue({}, () => 0);
  assert.deepEqual(plan.order, [1, 2, 0]);
  await f.client.apply(plan, "tok1", "tok1", {});
  assert.deepEqual(
    f.getLiveQueue().map((t) => t.uid),
    ["uid-a2", "uid-b", "uid-a1"],
  );

  // Readback observes confirmed shuffled order
  const readback = await f.client.readbackOrder({});
  assert.equal(readback.status, "confirmed");
  assert.equal(readback.matchingPrefixCount, 3);

  // Previewing undo does NOT call apply
  const appliesBefore = f.calls.filter((c) => c.op === "apply").length;
  const undoPlan = await f.client.previewUndo({});
  assert.equal(f.calls.filter((c) => c.op === "apply").length, appliesBefore);
  assert.equal(undoPlan.isUndo, true);

  // Applying undo restores exact original UIDs/occurrences
  await f.client.apply(undoPlan, "tok2", "tok2", {});
  assert.deepEqual(
    f.getLiveQueue().map((t) => t.uid),
    ["uid-a1", "uid-a2", "uid-b"],
  );
  assert.equal(f.client.lastOrderRecord().undone, true);

  // Second undo attempt is rejected
  await assert.rejects(f.client.previewUndo({}), /already undone/i);

  // New shuffle followed by external Connect queue insertion blocks undo
  const plan2 = await f.client.queue({}, () => 0);
  await f.client.apply(plan2, "tok3", "tok3", {});
  f.setLiveQueue([...f.getLiveQueue(), { uri: uri(77), title: "External", artist: "Connect", uid: "ext-1" }]);
  await assert.rejects(f.client.previewUndo({}), /changed externally/i);

  // New shuffle followed by external current-track advance blocks undo
  const plan3 = await f.client.queue({}, () => 0);
  await f.client.apply(plan3, "tok4", "tok4", {});
  f.setCurrentUri(uri(100));
  await assert.rejects(f.client.previewUndo({}), /advanced or changed externally/i);
});

test("ShuffleClient undo refuses collection shuffles and unreviewed unknown outcomes", async () => {
  const f = makeShuffleFixture([{ uri: uri(1), title: "A", artist: "B", uid: "u1" }]);
  const colPlan = await f.client.collection(
    [{ uri: uri(1), title: "A", artist: "B" }, { uri: uri(2), title: "C", artist: "D" }],
    "spotify:collection:tracks",
    {},
  );
  await f.client.apply(colPlan, "tok", "tok", {});
  await assert.rejects(f.client.previewUndo({}), /Only upcoming-queue shuffles/i);

  // Unreviewed unknown journal blocks undo
  f.storage.set("shuffle-write-v1", { phase: "unknown", operationId: "x" });
  await assert.rejects(f.client.previewUndo({}), /Inspect the previous shuffle/i);
});

test("ShuffleClient undo fails closed on missing, unreadable, stopped, or changed playback state and post-preview edits", async () => {
  const initial = [
    { uri: uri(1), title: "Song A (1st)", artist: "Artist 1", uid: "uid-a1", isQueued: true },
    { uri: uri(1), title: "Song A (2nd)", artist: "Artist 1", uid: "uid-a2", isQueued: false },
    { uri: uri(2), title: "Song B", artist: "Artist 2", uid: "uid-b", isQueued: false },
  ];

  // 1. Player.getState throws (unreadable) -> fails closed
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "t1", "t1", {});
    f.setPlayerStateOnly(uri(99), "cur-uid-99", new Error("bridge unreadable"));
    await assert.rejects(f.client.previewUndo({}), /could not be read|unavailable|blocked/i);
  }

  // 2. Player.getState returns null or missing getState -> fails closed
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "t2", "t2", {});
    f.setPlayerStateOnly(undefined, "");
    await assert.rejects(f.client.previewUndo({}), /could not be read|unavailable|stopped|blocked/i);
    f.api.Player = {};
    await assert.rejects(f.client.previewUndo({}), /unavailable|could not be read|blocked/i);
  }

  // 3. Stopped playback in native snapshot even when Player.getState still reports stale trackUri -> fails closed
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "t3", "t3", {});
    f.setNativeCurrentOnly("", "");
    f.setPlayerStateOnly(uri(99), "cur-uid-99");
    await assert.rejects(f.client.previewUndo({}), /stopped|playback state|advanced or changed/i);
  }

  // 4. Current track keeps same URI (repeat/replay) but changes native occurrence UID -> fails closed
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "t4", "t4", {});
    f.setNativeCurrentOnly(uri(99), "cur-uid-99-replayed");
    f.setPlayerStateOnly(uri(99), "cur-uid-99-replayed");
    await assert.rejects(f.client.previewUndo({}), /advanced or changed externally/i);
  }

  // 5. Queue edit AFTER previewUndo invalidates the single-use ticket during apply
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "t5", "t5", {});
    const undoPlan = await f.client.previewUndo({});
    // Swap two duplicate-URI entries AFTER previewUndo issued ticket
    const q = f.getLiveQueue();
    const idxA2 = q.findIndex((t) => t.uid === "uid-a2");
    const idxA1 = q.findIndex((t) => t.uid === "uid-a1");
    [q[idxA2], q[idxA1]] = [q[idxA1], q[idxA2]];
    f.setLiveQueue(q);
    await assert.rejects(f.client.apply(undoPlan, "t6", "t6", {}), /SP_SHUFFLE_STALE_ORDER/);
    assert.equal(f.client.previous().phase, "stopped");
  }
});

test("ShuffleClient undo rejects duplicate-URI swaps/replacements, section flips, and legacy journals lacking occurrence identity", async () => {
  const initial = [
    { uri: uri(1), title: "Dup 1", artist: "A", uid: "dup-uid-1", isQueued: true },
    { uri: uri(1), title: "Dup 2", artist: "A", uid: "dup-uid-2", isQueued: true },
    { uri: uri(2), title: "Other", artist: "B", uid: "other-uid", isQueued: false },
  ];

  // 1. Reordering two distinct queue entries that share uri(1) -> detected & blocked!
  {
    const f = makeShuffleFixture(initial);
    // Use rng producing [1, 2, 0] -> shuffled queue has [dup-uid-2 (uri 1), other-uid (uri 2), dup-uid-1 (uri 1)]
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "tok1", "tok1", {});
    const q = f.getLiveQueue();
    // Swap index 0 (dup-uid-2, uri 1) and index 2 (dup-uid-1, uri 1): URI order [uri(1), uri(2), uri(1)] is IDENTICAL!
    [q[0], q[2]] = [q[2], q[0]];
    q[0].isQueued = true;
    q[1].isQueued = true;
    q[2].isQueued = false;
    f.setLiveQueue(q);
    await assert.rejects(f.client.previewUndo({}), /changed externally/i);
  }

  // 2. Replacing one duplicate-URI entry with a newly added occurrence of the same URI -> detected & blocked!
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "tok2", "tok2", {});
    const q = f.getLiveQueue();
    q[0] = { ...q[0], uid: "dup-uid-999" };
    f.setLiveQueue(q);
    await assert.rejects(f.client.previewUndo({}), /changed externally/i);
  }

  // 3. Changing isQueued section membership without changing URI or UID -> detected & blocked!
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "tok3", "tok3", {});
    const q = f.getLiveQueue();
    q[2] = { ...q[2], isQueued: true };
    f.setLiveQueue(q);
    await assert.rejects(f.client.previewUndo({}), /changed externally/i);
  }

  // 4. Legacy shuffle-history-v1 record lacking per-track uid / capturedCurrentUid -> rejected with clear message
  {
    const f = makeShuffleFixture(initial);
    const p = await f.client.queue({}, () => 0);
    await f.client.apply(p, "tok4", "tok4", {});
    const legacy = f.client.lastOrderRecord();
    delete legacy.capturedCurrentUid;
    legacy.plannedTracks = legacy.plannedTracks.map(({ uri: u, title, artist, occurrence }) => ({
      uri: u,
      title,
      artist,
      occurrence,
    }));
    f.storage.set("shuffle-history-v1", legacy);
    await assert.rejects(f.client.previewUndo({}), /occurrence identit/i);
  }
});

test("ShuffleClient atomic readback never backfills stopped currentUri from stale Player state, distinguishes URI vs occurrence verification, and preserves >500-track + Autoplay tail", async () => {
  const initial = [
    { uri: uri(1), title: "Dup 1", artist: "A", uid: "dup-1", isQueued: true },
    { uri: uri(1), title: "Dup 2", artist: "A", uid: "dup-2", isQueued: true },
    { uri: uri(2), title: "Other", artist: "B", uid: "other-3", isQueued: false },
  ];
  const f = makeShuffleFixture(initial);
  const p = await f.client.queue({}, () => 0);
  await f.client.apply(p, "tok1", "tok1", {});

  // 1. Confirmed queue readback with full native UIDs reports occurrence-order verification
  const confirmed = await f.client.readbackOrder({});
  assert.equal(confirmed.status, "confirmed");
  assert.equal(confirmed.verificationBasis, "occurrence");

  // 2. Atomic readback returns empty currentUri (stopped playback) while Player.getState still has stale uri(99)
  f.setNativeCurrentOnly("", "");
  f.setPlayerStateOnly(uri(99), "cur-uid-99");
  const stoppedReadback = await f.client.readbackOrder({});
  assert.equal(stoppedReadback.currentMatches, false);
  assert.equal(stoppedReadback.status, "partial");
  assert.ok(stoppedReadback.reasons.some((r) => /stopped|current track/i.test(r)));

  // Restore native current track, then swap duplicate-URI occurrences -> readback detects occurrence swap!
  f.setNativeCurrentOnly(uri(99), "cur-uid-99");
  const q = f.getLiveQueue();
  [q[0], q[2]] = [q[2], q[0]];
  f.setLiveQueue(q);
  const dupSwappedReadback = await f.client.readbackOrder({});
  assert.equal(dupSwappedReadback.status, "partial");
  assert.ok(dupSwappedReadback.unexpected.length > 0 || dupSwappedReadback.skipped.length > 0);

  // 3. Over-500-track collection shuffle readback + native Autoplay tail + URI-only verificationBasis
  const largeTracks = Array.from({ length: 620 }, (_, i) => ({
    uri: uri(1000 + i),
    title: `Large Song ${i + 1}`,
    artist: "Large Artist",
  }));
  const colPlan = await f.client.collection(largeTracks, "spotify:collection:tracks", {});
  f.api.ShufflePlus.apply = async (ticket, order) => {
    const res = {
      applied: order.length,
      verification: "visible-order",
      autoplayTailCount: 2,
      selectionCompleteInWindow: true,
    };
    f.setCurrentUri(largeTracks[0].uri, "col-head-uid");
    f.setLiveQueue([
      ...largeTracks.slice(1).map((t, idx) => ({
        uri: t.uri,
        uid: `assigned-${idx}`,
        isQueued: true,
        provider: "queue",
        title: t.title,
        artist: t.artist,
      })),
      { uri: uri(9001), uid: "auto-1", isQueued: false, provider: "autoplay", title: "Auto 1", artist: "Spotify" },
      { uri: uri(9002), uid: "auto-2", isQueued: false, provider: "autoplay", title: "Auto 2", artist: "Spotify" },
    ]);
    return res;
  };
  await f.client.apply(colPlan, "tok-large", "tok-large", {});
  const largeReadback = await f.client.readbackOrder({});
  assert.equal(largeReadback.status, "confirmed");
  assert.equal(largeReadback.plannedCount, 620);
  assert.equal(largeReadback.matchingPrefixCount, 619);
  assert.equal(largeReadback.autoplayTailCount, 2);
  assert.equal(largeReadback.verificationBasis, "uri");
});

function memStorage() {
  const map = new Map();
  return {
    get: (k) => (map.has(k) ? structuredClone(map.get(k)) : null),
    set: (k, v) => map.set(k, structuredClone(v)),
    remove: (k) => map.delete(k),
  };
}

test("seededRng is repeatable per seed and produces distinct bounded sequences across seeds", () => {
  const rngA1 = seededRng("morning-radio-42");
  const rngA2 = seededRng("morning-radio-42");
  const rngB = seededRng("evening-radio-99");
  const seqA1 = Array.from({ length: 12 }, () => rngA1());
  const seqA2 = Array.from({ length: 12 }, () => rngA2());
  const seqB = Array.from({ length: 12 }, () => rngB());

  assert.deepEqual(seqA1, seqA2);
  assert.notDeepEqual(seqA1, seqB);
  assert.ok(seqA1.every((v) => Number.isFinite(v) && v >= 0 && v < 1));
});

test("StatsBridge records intentional skips while ignoring manual seeks and rapid auto-skip cascades", () => {
  const NOW = 1_800_000_000_000;
  const storage = memStorage();
  const bridge = new StatsBridge(storage);

  // Verify ListeningTracker manual seek does not manufacture extra sessions
  const tracker = new ListeningTracker({}, 30000);
  tracker.sample({ track: { uri: uri(10), title: "Seeked Song", artist: "A", durationMs: 200000 }, positionMs: 1000, isPlaying: true }, NOW - 500000);
  tracker.markSeek();
  tracker.sample({ track: { uri: uri(10), title: "Seeked Song", artist: "A", durationMs: 200000 }, positionMs: 90000, isPlaying: true }, NOW - 498000);
  tracker.sample({ track: { uri: uri(10), title: "Seeked Song", artist: "A", durationMs: 200000 }, positionMs: 125000, isPlaying: true }, NOW - 463000);
  assert.equal(tracker.data.events.length, 1);
  assert.equal(tracker.data.events[0].play, true);

  const events = [
    ...tracker.data.events,
    // Two intentional manual skips of uri(11) separated in time (played 6s and 8s, then switched)
    { uri: uri(11), title: "Skipped Twice", artist: "Artist S", startedAt: NOW - 400000, listenedMs: 6000, play: false },
    { uri: uri(12), title: "Normal Play", artist: "Artist N", startedAt: NOW - 390000, listenedMs: 180000, play: true },
    { uri: uri(11), title: "Skipped Twice", artist: "Artist S", startedAt: NOW - 200000, listenedMs: 8000, play: false },
    // Rapid 4-track auto-skip cascade (<2000ms listened, <6000ms apart) -> must NOT count as intentional skips
    { uri: uri(21), title: "Cascade 1", artist: "Live Band", startedAt: NOW - 100000, listenedMs: 400, play: false },
    { uri: uri(22), title: "Cascade 2", artist: "Live Band", startedAt: NOW - 99200, listenedMs: 300, play: false },
    { uri: uri(23), title: "Cascade 3", artist: "Live Band", startedAt: NOW - 98500, listenedMs: 500, play: false },
    { uri: uri(24), title: "Cascade 4", artist: "Live Band", startedAt: NOW - 97800, listenedMs: 200, play: false },
    // Currently active track started 5 seconds ago -> still playing, NOT a skip!
    { uri: uri(30), title: "Currently Playing", artist: "Artist C", startedAt: NOW - 5000, listenedMs: 5000, play: false },
  ];

  const summary = bridge.syncFromEvents(events, NOW);
  assert.equal(summary.tracks[uri(10)].skipCount, 0);
  assert.equal(summary.tracks[uri(11)].skipCount, 2);
  assert.equal(summary.tracks[uri(21)]?.skipCount || 0, 0);
  assert.equal(summary.tracks[uri(22)]?.skipCount || 0, 0);
  assert.equal(summary.tracks[uri(23)]?.skipCount || 0, 0);
  assert.equal(summary.tracks[uri(24)]?.skipCount || 0, 0);
  assert.equal(summary.tracks[uri(30)]?.skipCount || 0, 0);
});

test("recommendLocal is deterministic, explains 'why this track', caps artists, deduplicates recording variants, and handles missing metadata / small pools", () => {
  const NOW = 1_800_000_000_000;
  const DAY = 86_400_000;
  const seedTrack = {
    uri: uri(100),
    title: "Midnight City",
    artist: "M83",
    artists: [{ name: "M83", uri: "spotify:artist:m83" }],
    genres: ["synthpop", "indie electronic"],
    isrc: "FRZ111100100",
  };

  const pool = [
    // Exact seed URI and deluxe variant of seed -> both must be excluded
    seedTrack,
    {
      uri: uri(101),
      title: "Midnight City (Deluxe Remaster)",
      artist: "M83",
      artists: [{ name: "M83", uri: "spotify:artist:m83" }],
      genres: ["synthpop"],
      isrc: "FRZ111100100",
    },
    // Three distinct songs by M83 -> with maxPerArtist=2, at most 2 can be recommended
    {
      uri: uri(102),
      title: "Reunion",
      artist: "M83",
      artists: [{ name: "M83", uri: "spotify:artist:m83" }],
      genres: ["synthpop", "indie electronic"],
      liked: true,
      popularity: 74,
      rating: 9,
      playCount: 4,
      lastPlayed: NOW - 35 * DAY,
    },
    {
      uri: uri(103),
      title: "Wait",
      artist: "M83",
      artists: [{ name: "M83", uri: "spotify:artist:m83" }],
      genres: ["synthpop"],
      liked: true,
      popularity: 78,
      playCount: 2,
      lastPlayed: NOW - 25 * DAY,
    },
    {
      uri: uri(104),
      title: "Steve McQueen",
      artist: "M83",
      artists: [{ name: "M83", uri: "spotify:artist:m83" }],
      genres: ["synthpop"],
      liked: true,
      popularity: 65,
    },
    // Duplicate recording variants of same Chvrches song (Album vs Single) -> only best one kept
    {
      uri: uri(105),
      title: "The Mother We Share",
      artist: "CHVRCHES",
      artists: [{ name: "CHVRCHES", uri: "spotify:artist:chvrches" }],
      genres: ["synthpop", "electropop"],
      liked: true,
      popularity: 75,
      isrc: "GBUM71301234",
    },
    {
      uri: uri(106),
      title: "The Mother We Share - Single Version",
      artist: "CHVRCHES",
      artists: [{ name: "CHVRCHES", uri: "spotify:artist:chvrches" }],
      genres: ["synthpop"],
      popularity: 50,
      isrc: "GBUM71301234",
    },
    // URI-only metadataUnavailable liked track -> must not produce NaN or crash
    {
      uri: uri(107),
      title: "Track metadata unavailable",
      artist: "",
      artists: [],
      metadataUnavailable: true,
      liked: true,
      addedAt: NOW - 2 * DAY,
      popularity: null,
      explicit: null,
    },
  ];

  const playlists = [
    {
      uri: "spotify:playlist:pl1",
      name: "Night Drive",
      tracks: [{ uri: uri(100) }, { uri: uri(102) }, { uri: uri(105) }],
    },
  ];

  const input = {
    pool,
    seedTracks: [seedTrack],
    playlists,
    seed: "synth-seed-1",
    nowMs: NOW,
    limit: 10,
    maxPerArtist: 2,
  };

  const first = recommendLocal(input);
  const second = recommendLocal(input);
  assert.deepEqual(first, second, "recommendLocal must be strictly deterministic for a fixed seed");

  // Seed & seed variant excluded
  assert.ok(first.every((r) => r.uri !== uri(100) && r.uri !== uri(101)));

  // Recording variant deduplicated (only one of 105 / 106 present, preferring higher-scored 105)
  const chvrchesPicks = first.filter((r) => [uri(105), uri(106)].includes(r.uri));
  assert.equal(chvrchesPicks.length, 1);
  assert.equal(chvrchesPicks[0].uri, uri(105));

  // Artist cap enforced: M83 appears at most 2 times despite 3 eligible M83 tracks
  const m83Picks = first.filter((r) => r.track.artist === "M83");
  assert.equal(m83Picks.length, 2);

  // Every recommendation carries finite score, scoreBreakdown, reasons[], and human-readable why
  for (const rec of first) {
    assert.ok(Number.isFinite(rec.score));
    assert.ok(Array.isArray(rec.reasons) && rec.reasons.length >= 1);
    assert.ok(typeof rec.why === "string" && rec.why.length > 0);
    for (const val of Object.values(rec.scoreBreakdown)) {
      assert.ok(Number.isFinite(val));
    }
  }

  // Top pick (uri 102) cites genre/playlist/rating/liked reasons
  const top = first[0];
  assert.equal(top.uri, uri(102));
  assert.match(top.why, /genre|playlist|rated|liked/i);

  // Diagnostics report insufficientPool when limit (10) exceeds eligible capped candidates (4)
  const diag = recommendLocalWithDiagnostics(input);
  assert.equal(diag.insufficientPool, true);
  assert.equal(diag.recommendations.length, 4);
});

test("buildLocalCollections builds all six local collections and enforces opt-in explicit/version filters and artist exclusions", () => {
  const NOW = 1_800_000_000_000;
  const DAY = 86_400_000;
  const storage = memStorage();
  const ratingsStore = new RatingsStore(storage);
  const bookmarksStore = new BookmarksStore(storage);
  const smartSkipStore = new SmartSkipStore(storage);
  const prefsStore = new DiscoveryPrefsStore(storage);

  // Default filters are opt-in (off)
  assert.equal(prefsStore.readState().explicitFilter, "off");
  assert.deepEqual(prefsStore.readState().excludedVersionPresets, {});
  assert.deepEqual(prefsStore.readState().excludedArtists, {});

  ratingsStore.set(uri(3), 9, { title: "Beloved Hit", artist: "Pearl Jam" });
  ratingsStore.set(uri(6), 8, { title: "Long Unheard Gem", artist: "Oasis" });
  bookmarksStore.add({ uri: uri(5), title: "Podcast-ish Song", artist: "Tool", positionMs: 95000, note: "Guitar solo" });

  const pool = [
    // 1. Unplayed save (explicit: true)
    { uri: uri(1), title: "Fresh Save", artist: "Artist U", liked: true, playCount: 0, explicit: true },
    // 2. Rediscovery (played 2x, 22 days ago)
    { uri: uri(2), title: "Alive", artist: "Pearl Jam", liked: true, playCount: 2, lastPlayed: NOW - 22 * DAY, explicit: false },
    // 3. Highly rated (9★, played yesterday)
    { uri: uri(3), title: "Beloved Hit", artist: "Pearl Jam", liked: true, rating: 9, playCount: 10, lastPlayed: NOW - 1 * DAY, explicit: false },
    // 4. Frequently skipped (skipCount: 4, playCount: 0)
    { uri: uri(4), title: "Annoying Intro", artist: "Skip Artist", liked: true, playCount: 0, skipCount: 4, explicit: false },
    // 5. Bookmarked track
    { uri: uri(5), title: "Podcast-ish Song", artist: "Tool", liked: false, playCount: 1, lastPlayed: NOW - 3 * DAY, explicit: false },
    // 6. Long-unheard favorite (8★, 60 days ago, titled "Live Forever" - NOT a live concert version!)
    { uri: uri(6), title: "Live Forever", artist: "Oasis", liked: true, rating: 8, playCount: 5, lastPlayed: NOW - 60 * DAY, explicit: false },
    // Live concert variant that SHOULD be filtered only when "live" version filter is opted in
    { uri: uri(7), title: "Everlong (Live at Wembley)", artist: "Foo Fighters", liked: true, playCount: 0, explicit: false },
    // Excluded artist track
    { uri: uri(8), title: "Blocked Song", artist: "Blocked Artist", liked: true, playCount: 0, explicit: false },
  ];

  const colsDefault = buildLocalCollections({
    pool,
    ratings: ratingsStore.all(),
    bookmarks: bookmarksStore.all(),
    smartSkipState: smartSkipStore.readState(),
    prefs: prefsStore.readState(),
    nowMs: NOW,
  });

  assert.deepEqual(Object.keys(colsDefault).sort(), [...LOCAL_COLLECTION_IDS].sort());
  assert.ok(colsDefault.unplayed_saves.some((t) => t.uri === uri(1)));
  assert.ok(colsDefault.unplayed_saves.some((t) => t.uri === uri(7)));
  assert.ok(colsDefault.rediscoveries.some((t) => t.uri === uri(2)));
  assert.ok(colsDefault.highly_rated.some((t) => t.uri === uri(3)));
  assert.ok(colsDefault.frequently_skipped.some((t) => t.uri === uri(4)));
  assert.ok(colsDefault.bookmarks.some((t) => t.uri === uri(5)));
  assert.ok(colsDefault.long_unheard_favorites.some((t) => t.uri === uri(6)));

  // Opt-in explicit filter + "live" version filter + user-managed artist exclusion
  prefsStore.setExplicitFilter("hide-explicit");
  prefsStore.toggleVersionFilter("live", true);
  prefsStore.excludeArtist("Blocked Artist");

  const prefsActive = prefsStore.readState();
  assert.equal(matchesDiscoveryFilters(pool[1], prefsActive).allowed, true, "'Alive' must not false-match live preset");
  assert.equal(matchesDiscoveryFilters(pool[5], prefsActive).allowed, true, "'Live Forever' must not false-match live preset");
  assert.equal(matchesDiscoveryFilters(pool[6], prefsActive).allowed, false, "'Live at Wembley' must match live preset");

  const colsFiltered = buildLocalCollections({
    pool,
    ratings: ratingsStore.all(),
    bookmarks: bookmarksStore.all(),
    smartSkipState: smartSkipStore.readState(),
    prefs: prefsActive,
    nowMs: NOW,
  });

  assert.ok(!colsFiltered.unplayed_saves.some((t) => t.uri === uri(1)), "Explicit track hidden when hide-explicit enabled");
  assert.ok(!colsFiltered.unplayed_saves.some((t) => t.uri === uri(7)), "Live version hidden when live filter enabled");
  assert.ok(!colsFiltered.unplayed_saves.some((t) => t.uri === uri(8)), "Excluded artist hidden");
  assert.ok(colsFiltered.rediscoveries.some((t) => t.uri === uri(2)), "'Alive' preserved");
  assert.ok(colsFiltered.long_unheard_favorites.some((t) => t.uri === uri(6)), "'Live Forever' preserved");

  // Re-including artist restores uri(8)
  prefsStore.includeArtist("Blocked Artist");
  const colsRestored = buildLocalCollections({
    pool,
    ratings: ratingsStore.all(),
    bookmarks: bookmarksStore.all(),
    smartSkipState: smartSkipStore.readState(),
    prefs: prefsStore.readState(),
    nowMs: NOW,
  });
  assert.ok(colsRestored.unplayed_saves.some((t) => t.uri === uri(8)));
});

test("projectDiscoveryView synchronizes @suite discovery exclusions, radio reasons, and collection counts across apps", () => {
  const NOW = 1_800_000_000_000;
  const storage = memStorage();
  const ratings = new RatingsStore(storage);
  const prefs = new DiscoveryPrefsStore(storage);

  ratings.set(uri(201), 9, { title: "Star Song", artist: "Aurora" });
  prefs.excludeArtist("Excluded Band");

  const loaded = [
    { uri: uri(201), title: "Star Song", artist: "Aurora", liked: true, genres: ["art pop"] },
    { uri: uri(202), title: "Unplayed Track", artist: "excluded band", liked: true },
    { uri: uri(203), title: "Second Pick", artist: "Björk", liked: true, genres: ["art pop"] },
  ];

  const radioView = projectDiscoveryView(storage, loaded, {
    view: "radio",
    seed: "cross-app-seed",
    maxPerArtist: 2,
    nowMs: NOW,
  });
  assert.equal(radioView.tracks.length, 2);
  assert.ok(radioView.tracks.every((t) => clean(t.artist) !== "excluded band"));
  assert.ok(radioView.tracks.every((t) => typeof t.discoveryWhy === "string" && t.discoveryWhy.length > 0));

  const ratedView = projectDiscoveryView(storage, loaded, {
    view: "highly_rated",
    nowMs: NOW,
  });
  assert.deepEqual(ratedView.tracks.map((t) => t.uri), [uri(201)]);
  assert.equal(ratedView.counts.unplayed_saves, 2);
});

test("review regressions: real-host Autoplay readback, >500 collection shuffles, null/uid undo guards, <30s seeks, mixed artist-URI caps, and placeholder titles", async () => {
  const NOW = 1_800_000_000_000;

  // 1. Real-host >500-song collection shuffle + Autoplay tail where Queue.get()/UpNext.get() omit provider
  //    and ShufflePlus.readback() supplies atomic nextTracks with ContextTrack.provider().
  const colStorage = memStorage();
  const bigTracks = Array.from({ length: 650 }, (_, i) => ({
    uri: uri(1000 + i),
    title: `Song ${i + 1}`,
    artist: `Artist ${(i % 25) + 1}`,
  }));
  const atomicUpcoming = [
    ...bigTracks.slice(1).map((t, i) => ({
      uri: t.uri,
      uid: `q-${i}`,
      title: t.title,
      artist: t.artist,
      provider: "queue",
      isQueued: true,
    })),
    { uri: uri(9001), uid: "auto-1", title: "Auto 1", artist: "Auto", provider: "autoplay", isQueued: false },
    { uri: uri(9002), uid: "auto-2", title: "Auto 2", artist: "Auto", provider: "autoplay", isQueued: false },
  ];
  const colClient = new ShuffleClient({
    Platform: { Storage: colStorage },
    Player: { getState: () => ({ trackUri: bigTracks[0].uri, uid: "cur-0" }) },
    // Real SpotifyServices.track omits `provider` on Queue.get / UpNext.get:
    Queue: { get: () => ({ current: { uri: bigTracks[0].uri, uid: "cur-0", metadata: {} }, next: atomicUpcoming.filter((x) => x.isQueued).map(({ uri: u, uid }) => ({ uri: u, uid, metadata: { is_queued: "true" } })) }) },
    UpNext: { get: () => ({ current: { uri: bigTracks[0].uri, uid: "cur-0", metadata: {} }, next: atomicUpcoming.filter((x) => !x.isQueued).map(({ uri: u, uid }) => ({ uri: u, uid, metadata: {} })) }) },
    ShufflePlus: {
      capabilities: async () => ({
        version: 1, host: 25, queueRevision: "observer-initial-cas", queueEntryProvider: "native-factory-default",
        observerReadiness: "await-initial-state", collectionVerification: "provider-aware-autoplay",
        collectionMode: "first-track-explicit-queue", route: "native-play-and-setqueue",
        queueMode: "native-editor-options", playerReady: true, limit: 10000,
      }),
      prepare: async (_ctx, uris) => ({ ticket: "11111111-2222-3333-4444-555555555555", mode: "collection", count: uris.length }),
      apply: async (_ticket, order) => ({ applied: order.length, verification: "visible-order", autoplayTailCount: 2, selectionCompleteInWindow: true }),
      readback: async () => ({ revision: "r-650", currentUri: bigTracks[0].uri, currentUid: "cur-0", upcoming: atomicUpcoming }),
    },
  });
  const colPlan = await colClient.collection(bigTracks, "spotify:playlist:0000000000000000000001");
  await colClient.apply(colPlan, colPlan.ticket, colPlan.ticket);
  const colReadback = await colClient.readbackOrder();
  assert.equal(colReadback.status, "confirmed");
  assert.equal(colReadback.matchingPrefixCount, 649);
  assert.equal(colReadback.autoplayTailCount, 2);
  assert.equal(colReadback.unverifiedTailCount, 0);

  // 2. ShuffleClient.previewUndo rejects null live trackUri (stopped playback) and changed duplicate-occurrence UID
  const undoStorage = memStorage();
  let livePlayerState = { trackUri: uri(500), uid: "playing-occ-0" };
  let liveQueue = [
    { uri: uri(501), uid: "q-occ-1", isQueued: true, title: "Q1", artist: "A" },
    { uri: uri(502), uid: "q-occ-2", isQueued: false, title: "Q2", artist: "B" },
  ];
  const undoClient = new ShuffleClient({
    Platform: { Storage: undoStorage },
    Player: { getState: () => livePlayerState },
    ShufflePlus: {
      capabilities: async () => ({
        version: 1, host: 25, queueRevision: "observer-initial-cas", queueEntryProvider: "native-factory-default",
        observerReadiness: "await-initial-state", collectionVerification: "provider-aware-autoplay",
        collectionMode: "first-track-explicit-queue", route: "native-play-and-setqueue",
        queueMode: "native-editor-options", playerReady: true, limit: 10000,
      }),
      previewQueue: async () => ({
        ticket: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        mode: "queue",
        count: liveQueue.length,
        currentPresent: Boolean(livePlayerState?.trackUri),
        currentUri: livePlayerState?.trackUri || "",
        currentUid: livePlayerState?.uid || "",
        tracks: liveQueue,
      }),
      apply: async (_ticket, order) => {
        const queuedSlots = liveQueue.filter((t) => t.isQueued).length;
        liveQueue = order.map((idx, outIdx) => ({ ...liveQueue[idx], isQueued: outIdx < queuedSlots }));
        return { applied: order.length, verification: "visible-order" };
      },
    },
  });
  const qPlan = await undoClient.queue(undefined, () => 0);
  await undoClient.apply(qPlan, qPlan.ticket, qPlan.ticket);

  livePlayerState = { trackUri: null, uid: "" };
  await assert.rejects(() => undoClient.previewUndo(), /Playback is stopped|Playback advanced or changed externally/);

  livePlayerState = { trackUri: uri(500), uid: "playing-occ-1" };
  await assert.rejects(() => undoClient.previewUndo(), /Playback advanced or changed externally/);

  // 3. Within-track <30s manual seek and split same-track pause sessions do not increment skipCount
  const seekTracker = new ListeningTracker({}, 30000);
  seekTracker.sample({ track: { uri: uri(601), title: "Outro Scrub", artist: "A", durationMs: 240000 }, positionMs: 0, isPlaying: true }, NOW - 90000);
  seekTracker.sample({ track: { uri: uri(601), title: "Outro Scrub", artist: "A", durationMs: 240000 }, positionMs: 5000, isPlaying: true }, NOW - 85000);
  seekTracker.markSeek();
  seekTracker.sample({ track: { uri: uri(601), title: "Outro Scrub", artist: "A", durationMs: 240000 }, positionMs: 230000, isPlaying: true }, NOW - 84000);
  seekTracker.sample({ track: { uri: uri(601), title: "Outro Scrub", artist: "A", durationMs: 240000 }, positionMs: 238000, isPlaying: true }, NOW - 76000);
  // Pause/split on uri(602) followed by resuming uri(602) to completion
  seekTracker.sample({ track: { uri: uri(602), title: "Paused Mid", artist: "B", durationMs: 200000 }, positionMs: 0, isPlaying: true }, NOW - 75000);
  seekTracker.sample({ track: { uri: uri(602), title: "Paused Mid", artist: "B", durationMs: 200000 }, positionMs: 8000, isPlaying: true }, NOW - 67000);
  seekTracker.pause();
  seekTracker.sample({ track: { uri: uri(602), title: "Paused Mid", artist: "B", durationMs: 200000 }, positionMs: 8000, isPlaying: true }, NOW - 65000);
  seekTracker.sample({ track: { uri: uri(602), title: "Paused Mid", artist: "B", durationMs: 200000 }, positionMs: 42000, isPlaying: true }, NOW - 31000);
  // Move to next song so uri(601) and uri(602) are finished
  seekTracker.sample({ track: { uri: uri(603), title: "Current", artist: "C", durationMs: 200000 }, positionMs: 0, isPlaying: true }, NOW - 2000);

  const skipBridge = new StatsBridge(memStorage());
  const skipSummary = skipBridge.syncFromEvents(seekTracker.snapshot().events, NOW);
  assert.equal(skipSummary.tracks[uri(601)]?.skipCount || 0, 0);
  assert.equal(skipSummary.tracks[uri(602)]?.skipCount || 0, 0);

  // 4. Mixed URI + name-only artist metadata shares one maxPerArtist cap bucket & placeholder titles recover from stats/ratings
  const mixedPool = [
    { uri: uri(701), title: "M83 One", artist: "M83", artists: [{ name: "M83", uri: "spotify:artist:0000000000000000000m83" }], liked: true, genres: ["synthpop"] },
    { uri: uri(702), title: "M83 Two", artist: "M83", artists: [{ name: "M83", uri: "spotify:artist:0000000000000000000m83" }], liked: true, genres: ["synthpop"] },
    { uri: uri(703), title: "M83 Three (TRACK_V4)", artist: "M83", artists: [{ name: "M83", uri: "" }], liked: true, genres: ["synthpop"] },
    { uri: uri(704), title: "M83 Four (Name Only)", artist: "M83", liked: true, genres: ["synthpop"] },
    { uri: uri(705), title: "Track metadata unavailable", artist: "", liked: true, metadataUnavailable: true },
  ];
  const mixedRecs = recommendLocal({
    pool: mixedPool,
    ratings: { [uri(705)]: { rating: 9, title: "Recovered Real Title", artist: "Chvrches", updatedAt: NOW - 1000 } },
    seed: "mixed-uri-cap",
    maxPerArtist: 2,
    limit: 10,
    nowMs: NOW,
  });
  const m83Count = mixedRecs.filter((r) => clean(r.track.artist) === "m83").length;
  assert.equal(m83Count, 2);
  const recovered = mixedRecs.find((r) => r.track.uri === uri(705));
  assert.ok(recovered);
  assert.equal(recovered.track.title, "Recovered Real Title");
  assert.equal(recovered.track.artist, "Chvrches");
});

test("continuous track occurrence split by pause evaluates segments together while keeping repeat plays of the same URI distinct", () => {
  const NOW = 1_800_000_000_000;

  // 1. Two 20-second segments of ONE continuous occurrence split by pause() -> 40s qualifying play, 0 skips
  const tracker = new ListeningTracker({}, 30000);
  const songPauseQualify = { uri: uri(801), uid: "occ-pause-1", title: "Paused Qualifier", artist: "Artist P", durationMs: 200000 };
  tracker.sample({ track: songPauseQualify, positionMs: 0, isPlaying: true }, NOW - 300000);
  tracker.sample({ track: songPauseQualify, positionMs: 20000, isPlaying: true }, NOW - 280000);
  tracker.pause();
  // Paused for 30s wall-clock, then resumed at the same 20s playhead for another 20s -> total 40s
  tracker.sample({ track: songPauseQualify, positionMs: 20000, isPlaying: true }, NOW - 250000);
  tracker.sample({ track: songPauseQualify, positionMs: 40000, isPlaying: true }, NOW - 230000);

  // 2. Two 10-second segments of ONE continuous occurrence split by pause(), then skipped -> 20s (<30s), 0 plays, 1 skip (not 2, not 0)
  const songPauseShort = { uri: uri(802), uid: "occ-pause-2", title: "Paused Then Skipped", artist: "Artist P", durationMs: 200000 };
  tracker.sample({ track: songPauseShort, positionMs: 0, isPlaying: true }, NOW - 220000);
  tracker.sample({ track: songPauseShort, positionMs: 10000, isPlaying: true }, NOW - 210000);
  tracker.pause();
  tracker.sample({ track: songPauseShort, positionMs: 10000, isPlaying: true }, NOW - 200000);
  tracker.sample({ track: songPauseShort, positionMs: 20000, isPlaying: true }, NOW - 190000);

  // 3. Repeat plays of the SAME URI representing two separate occurrences (restarted from 0ms without markSeek) -> 2 distinct skips, 0 plays!
  const songRepeatedRestart = { uri: uri(803), title: "Restarted Twice", artist: "Artist R", durationMs: 200000 };
  tracker.sample({ track: songRepeatedRestart, positionMs: 0, isPlaying: true }, NOW - 180000);
  tracker.sample({ track: songRepeatedRestart, positionMs: 20000, isPlaying: true }, NOW - 160000);
  tracker.pause();
  // Restarted from 0ms (separate occurrence!) for 20s, then skipped
  tracker.sample({ track: songRepeatedRestart, positionMs: 0, isPlaying: true }, NOW - 150000);
  tracker.sample({ track: songRepeatedRestart, positionMs: 20000, isPlaying: true }, NOW - 130000);

  // 4. Two distinct queue occurrences sharing the SAME URI (distinct native uid) played 20s each -> 2 distinct skips, 0 plays!
  tracker.sample(
    { track: { uri: uri(804), uid: "dup-occ-A", title: "Dup Queue Entry", artist: "Artist D", durationMs: 200000 }, positionMs: 0, isPlaying: true },
    NOW - 120000,
  );
  tracker.sample(
    { track: { uri: uri(804), uid: "dup-occ-A", title: "Dup Queue Entry", artist: "Artist D", durationMs: 200000 }, positionMs: 20000, isPlaying: true },
    NOW - 100000,
  );
  tracker.sample(
    { track: { uri: uri(804), uid: "dup-occ-B", title: "Dup Queue Entry", artist: "Artist D", durationMs: 200000 }, positionMs: 0, isPlaying: true },
    NOW - 98000,
  );
  tracker.sample(
    { track: { uri: uri(804), uid: "dup-occ-B", title: "Dup Queue Entry", artist: "Artist D", durationMs: 200000 }, positionMs: 20000, isPlaying: true },
    NOW - 78000,
  );

  // 5. Manual backward scrub to 0ms WITH markSeek() stays one occurrence and is not a skip
  const songManualRewind = { uri: uri(805), uid: "occ-seek-back", title: "Manual Rewind", artist: "Artist M", durationMs: 200000 };
  tracker.sample({ track: songManualRewind, positionMs: 0, isPlaying: true }, NOW - 70000);
  tracker.sample({ track: songManualRewind, positionMs: 12000, isPlaying: true }, NOW - 58000);
  tracker.markSeek();
  tracker.sample({ track: songManualRewind, positionMs: 0, isPlaying: true }, NOW - 57000);
  tracker.sample({ track: songManualRewind, positionMs: 10000, isPlaying: true }, NOW - 47000);

  // Advance to active current track so all prior occurrences are completed
  tracker.sample(
    { track: { uri: uri(899), uid: "occ-active", title: "Now Playing", artist: "Artist Z", durationMs: 200000 }, positionMs: 0, isPlaying: true },
    NOW - 2000,
  );

  const bridge = new StatsBridge(memStorage());
  const summary = bridge.syncFromEvents(tracker.snapshot().events, NOW);

  assert.equal(summary.tracks[uri(801)]?.count, 1, "20s + pause + 20s on same occurrence must qualify as 1 play");
  assert.equal(summary.tracks[uri(801)]?.skipCount, 0, "20s + pause + 20s on same occurrence must record 0 skips");
  assert.equal(summary.tracks[uri(801)]?.listenedMs, 40000);

  assert.equal(summary.tracks[uri(802)]?.count, 0);
  assert.equal(summary.tracks[uri(802)]?.skipCount, 1, "10s + pause + 10s then skipped must count as 1 skip");

  assert.equal(summary.tracks[uri(803)]?.count, 0, "Two separate 20s restarts must NOT combine into a 40s play");
  assert.equal(summary.tracks[uri(803)]?.skipCount, 2, "Two separate 20s restarts must count as 2 skips");

  assert.equal(summary.tracks[uri(804)]?.count, 0, "Two distinct-UID occurrences of 20s each must NOT combine into a play");
  assert.equal(summary.tracks[uri(804)]?.skipCount, 2, "Two distinct-UID occurrences of 20s each must count as 2 skips");

  assert.equal(summary.tracks[uri(805)]?.skipCount, 0, "Manual seek backward must preserve manual-seek guard");

  // Reloading ListeningTracker mid-pause from saved snapshot also resumes the same occurrence
  const prePause = new ListeningTracker({}, 30000);
  prePause.sample({ track: { uri: uri(806), uid: "occ-reload", title: "Reloaded Pause", artist: "Artist L", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 60000);
  prePause.sample({ track: { uri: uri(806), uid: "occ-reload", title: "Reloaded Pause", artist: "Artist L", durationMs: 180000 }, positionMs: 20000, isPlaying: true }, NOW - 40000);
  prePause.pause();
  const reloaded = new ListeningTracker(prePause.snapshot(), 30000);
  reloaded.sample({ track: { uri: uri(806), uid: "occ-reload", title: "Reloaded Pause", artist: "Artist L", durationMs: 180000 }, positionMs: 20000, isPlaying: true }, NOW - 30000);
  reloaded.sample({ track: { uri: uri(806), uid: "occ-reload", title: "Artist L", artist: "Artist L", durationMs: 180000 }, positionMs: 40000, isPlaying: true }, NOW - 10000);
  reloaded.sample({ track: { uri: uri(899), uid: "occ-active-2", title: "Next", artist: "Z", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 1000);
  const reloadedSummary = new StatsBridge(memStorage()).syncFromEvents(reloaded.snapshot().events, NOW);
  assert.equal(reloadedSummary.tracks[uri(806)]?.count, 1);
  assert.equal(reloadedSummary.tracks[uri(806)]?.skipCount, 0);

  // Legitimate UID-less mid-track pause + prompt snapshot reload (within bounded pause window) still resumes cleanly
  const uidlessPause = new ListeningTracker({}, 30000);
  uidlessPause.sample({ track: { uri: uri(807), title: "UIDless Mid Pause", artist: "Artist U", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 70000);
  uidlessPause.sample({ track: { uri: uri(807), title: "UIDless Mid Pause", artist: "Artist U", durationMs: 180000 }, positionMs: 20000, isPlaying: false, isPaused: true }, NOW - 50000);
  const uidlessReloaded = new ListeningTracker(uidlessPause.snapshot(), 30000);
  uidlessReloaded.sample({ track: { uri: uri(807), title: "UIDless Mid Pause", artist: "Artist U", durationMs: 180000 }, positionMs: 20000, isPlaying: true }, NOW - 35000);
  uidlessReloaded.sample({ track: { uri: uri(807), title: "UIDless Mid Pause", artist: "Artist U", durationMs: 180000 }, positionMs: 40000, isPlaying: true }, NOW - 15000);
  assert.equal(uidlessReloaded.data.events.length, 1);
  assert.equal(uidlessReloaded.data.events[0].play, true);
  assert.equal(uidlessReloaded.data.events[0].listenedMs, 40000);

  // Much later cold-start replay of the SAME URI with NO UID (even at a similar position!) MUST start a new occurrence
  const staleBefore = new ListeningTracker({}, 30000);
  const coldTrack = { uri: uri(808), title: "Cold Start Replay", artist: "Artist C", durationMs: 180000 };
  const TWO_HOURS_MS = 2 * 60 * 60 * 1000;
  staleBefore.sample({ track: coldTrack, positionMs: 0, isPlaying: true }, NOW - TWO_HOURS_MS - 20000);
  staleBefore.sample({ track: coldTrack, positionMs: 20000, isPlaying: true }, NOW - TWO_HOURS_MS);
  staleBefore.pause();

  const coldReload = new ListeningTracker(staleBefore.snapshot(), 30000);
  // Replay 2 hours later without UID at similar 20,000 ms position -> must NOT append to stale prior event!
  coldReload.sample({ track: coldTrack, positionMs: 20000, isPlaying: true }, NOW - 25000);
  coldReload.sample({ track: coldTrack, positionMs: 40000, isPlaying: true }, NOW - 5000);
  assert.equal(coldReload.data.events.length, 2, "Much later UID-less cold start must create a new occurrence");
  assert.equal(coldReload.data.events[0].listenedMs, 20000);
  assert.equal(coldReload.data.events[0].play, false);
  assert.equal(coldReload.data.events[1].listenedMs, 20000);
  assert.equal(coldReload.data.events[1].play, false);

  // Ambiguous UID-less cold starts (snapshot saved while actively playing without pause, OR near-zero position replay) must also start new occurrences
  const unpausedSnap = new ListeningTracker({}, 30000);
  unpausedSnap.sample({ track: { uri: uri(809), title: "Killed Active", artist: "Artist K", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 50000);
  unpausedSnap.sample({ track: { uri: uri(809), title: "Killed Active", artist: "Artist K", durationMs: 180000 }, positionMs: 1500, isPlaying: true }, NOW - 48500);
  // App killed/reloaded WITHOUT pause() or isPaused=true, then cold-started at 0 ms 15s later:
  const afterKill = new ListeningTracker(unpausedSnap.snapshot(), 30000);
  afterKill.sample({ track: { uri: uri(809), title: "Killed Active", artist: "Artist K", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 30000);
  assert.equal(afterKill.data.events.length, 2, "Ambiguous cold start without persisted pause state must create a new occurrence");

  const nearZeroPaused = new ListeningTracker({}, 30000);
  nearZeroPaused.sample({ track: { uri: uri(810), title: "Paused Near Zero", artist: "Artist Z", durationMs: 180000 }, positionMs: 1000, isPlaying: true }, NOW - 40000);
  nearZeroPaused.pause();
  const nearZeroReload = new ListeningTracker(nearZeroPaused.snapshot(), 30000);
  nearZeroReload.sample({ track: { uri: uri(810), title: "Paused Near Zero", artist: "Artist Z", durationMs: 180000 }, positionMs: 0, isPlaying: true }, NOW - 30000);
  assert.equal(nearZeroReload.data.events.length, 2, "UID-less cold start at 0ms after near-zero snapshot must create a new occurrence");
});

test("subscribeDiscoveryPrefs notifies same-realm and cross-sandbox storage updates and disposes timer on cleanup", () => {
  const storage = memStorage();
  const storeA = new DiscoveryPrefsStore(storage);
  let ticks = 0;
  let lastCap = 2;
  let activeIntervalCb = null;
  let clearedCount = 0;
  const unsubscribe = subscribeDiscoveryPrefs(
    storage,
    (prefs) => {
      ticks++;
      lastCap = prefs.maxPerArtist;
    },
    {
      intervalMs: 250,
      setIntervalFn: (cb) => {
        activeIntervalCb = cb;
        return 77;
      },
      clearIntervalFn: (id) => {
        if (id === 77) {
          clearedCount++;
          activeIntervalCb = null;
        }
      },
    },
  );

  // Same-realm mutation fires immediately
  storeA.setMaxPerArtist(3);
  assert.equal(ticks, 1);
  assert.equal(lastCap, 3);

  // Cross-sandbox write directly into underlying storage (bypassing storeA) fires on next interval tick
  storage.set("@suite/discovery-prefs-v1", {
    ...storeA.readState(),
    maxPerArtist: 5,
    excludedArtists: { "rick astley": { key: "rick astley", name: "Rick Astley", uri: "", addedAt: 1 } },
  });
  assert.ok(activeIntervalCb);
  activeIntervalCb();
  assert.equal(ticks, 2);
  assert.equal(lastCap, 5);

  // Unsubscribing clears interval and stops notifications
  unsubscribe();
  assert.equal(clearedCount, 1);
  storeA.setMaxPerArtist(1);
  assert.equal(ticks, 2);
});



