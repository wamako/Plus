import test from "node:test";
import assert from "node:assert/strict";
import {
  BookmarksStore,
  BOOKMARKS_SCHEMA_VERSION,
  RatingsStore,
  StatsBridge,
} from "../shared/suite-store.mjs";
import {
  QUEUE_SNAPSHOT_SCHEMA_VERSION,
  QUEUE_RESTORE_JOURNAL_KEY,
  QueueSnapshotStore,
  buildTrackOccurrences,
  createQueueSnapshot,
  captureQueueSnapshot,
  previewQueueRestore,
  applyQueueRestore,
  previewQueueUndo,
  needsQueueRestoreReview,
  acknowledgeQueueRestore,
} from "../shared/queue-snapshots.mjs";

const T1 = "spotify:track:1111111111111111111111";
const T2 = "spotify:track:2222222222222222222222";
const T3 = "spotify:track:3333333333333333333333";
const T4 = "spotify:track:4444444444444444444444";
const T5 = "spotify:track:5555555555555555555555";

function memStorage() {
  const map = new Map();
  return {
    get: (k) => (map.has(k) ? structuredClone(map.get(k)) : null),
    set: (k, v) => map.set(k, structuredClone(v)),
    remove: (k) => map.delete(k),
    raw: map,
  };
}

// ---------- Item 11: BookmarksStore ----------

test("Item 11: BookmarksStore migrates legacy @suite/bookmarks-v1 records losslessly and idempotently", () => {
  const storage = memStorage();
  const legacyRecords = [
    {
      id: "legacy-1",
      uri: T1,
      title: "Paranoid Android",
      artist: "Radiohead",
      positionMs: 215000,
      note: "rain down section",
      createdAt: 1_700_000_000_000,
    },
    {
      id: "legacy-2",
      uri: T2,
      title: "Midnight City",
      artist: "M83",
      positionMs: 184000,
      note: "sax outro",
      createdAt: 1_700_000_010_000,
    },
  ];
  storage.set("@suite/bookmarks-v1", legacyRecords);

  const store = new BookmarksStore(storage);
  const readBefore = store.all();
  assert.equal(readBefore.length, 2);
  assert.equal(readBefore[0].id, "legacy-1");
  assert.equal(readBefore[0].note, "rain down section");
  assert.equal(readBefore[0].folder, "");
  assert.deepEqual(readBefore[0].tags, []);
  assert.equal(readBefore[0].resumePositionMs, null);
  assert.equal(readBefore[0].schemaVersion, BOOKMARKS_SCHEMA_VERSION);

  const firstMigration = store.migrate(1_750_000_000_000);
  assert.equal(firstMigration.migrated, 2);
  assert.equal(firstMigration.total, 2);
  assert.equal(firstMigration.schemaVersion, BOOKMARKS_SCHEMA_VERSION);

  // Underlying storage stays an array so legacy array readers keep working.
  assert.equal(Array.isArray(storage.get("@suite/bookmarks-v1")), true);

  // Idempotent on second call.
  const secondMigration = store.migrate(1_750_000_001_000);
  assert.equal(secondMigration.migrated, 0);
  assert.equal(secondMigration.total, 2);
});

test("Item 11: BookmarksStore supports folders, tags, notes, search/filter, and listings", () => {
  const storage = memStorage();
  const store = new BookmarksStore(storage);

  const b1 = store.add({
    uri: T1,
    title: "Café del Mar",
    artist: "Energy 52",
    positionMs: 90000,
    note: "Breakdown builds up nicely",
    folder: "DJ Transitions",
    tags: ["Trance", "#trance", "Warmup", "  breakdown "],
    nowMs: 1000,
  });
  const b2 = store.add({
    uri: T2,
    title: "Intro",
    artist: "The xx",
    positionMs: 30000,
    note: "",
    folder: "Focus",
    tags: ["instrumental", "warmup"],
    resumePositionMs: 45000,
    nowMs: 2000,
  });
  store.add({
    uri: T3,
    title: "Unfiled Clip",
    artist: "Artist C",
    positionMs: 12000,
    nowMs: 3000,
  });

  assert.deepEqual(b1.tags, ["trance", "warmup", "breakdown"]);
  assert.deepEqual(store.folders(), ["DJ Transitions", "Focus"]);
  assert.deepEqual(store.tags(), ["breakdown", "instrumental", "trance", "warmup"]);

  // Diacritic-insensitive query across title/note/folder/tags.
  assert.deepEqual(
    store.search({ query: "cafe" }).map((x) => x.id),
    [b1.id],
  );
  assert.deepEqual(
    store.search({ folder: "DJ Transitions" }).map((x) => x.id),
    [b1.id],
  );
  assert.deepEqual(
    store.search({ folder: "__unfiled__" }).map((x) => x.uri),
    [T3],
  );
  assert.deepEqual(
    store.search({ tags: ["warmup", "trance"], tagMatch: "all" }).map((x) => x.id),
    [b1.id],
  );
  assert.deepEqual(
    store.search({ tags: ["trance", "instrumental"], tagMatch: "any" }).map((x) => x.id),
    [b2.id, b1.id],
  );
  assert.deepEqual(
    store.search({ hasNote: true }).map((x) => x.id),
    [b1.id],
  );
  assert.deepEqual(
    store.search({ hasResume: true }).map((x) => x.id),
    [b2.id],
  );

  // Update metadata cleanly.
  const updated = store.update(b2.id, { folder: "Late Night", note: "Loop intro" }, 4000);
  assert.equal(updated.folder, "Late Night");
  assert.equal(updated.note, "Loop intro");
  assert.equal(updated.updatedAt, 4000);
});

test("Item 11: BookmarksStore duplicate guard and resume position tracking", () => {
  const storage = memStorage();
  const store = new BookmarksStore(storage);

  const first = store.add({
    uri: T1,
    title: "Song 1",
    artist: "Artist 1",
    positionMs: 60000,
    note: "chorus",
    folder: "Vocals",
    tags: ["hook"],
    nowMs: 1000,
  });

  // Near-duplicate within default 2000ms window throws DUPLICATE_BOOKMARK.
  assert.throws(
    () =>
      store.add({
        uri: T1,
        title: "Song 1",
        positionMs: 61500,
      }),
    (err) => err?.code === "DUPLICATE_BOOKMARK" && err?.existing?.id === first.id,
  );

  // onDuplicate: "update" merges tags/note into existing bookmark.
  const merged = store.add({
    uri: T1,
    positionMs: 61000,
    note: "updated chorus note",
    tags: ["bridge"],
    onDuplicate: "update",
    nowMs: 2000,
  });
  assert.equal(merged.id, first.id);
  assert.equal(merged.note, "updated chorus note");
  assert.deepEqual(merged.tags, ["hook", "bridge"]);
  assert.equal(store.all().length, 1);

  // onDuplicate: "skip" leaves entry unchanged.
  const skipped = store.add({
    uri: T1,
    positionMs: 60500,
    note: "ignored",
    onDuplicate: "skip",
  });
  assert.equal(skipped.note, "updated chorus note");

  // Different timestamp outside duplicate window succeeds.
  const second = store.add({
    uri: T1,
    title: "Song 1",
    positionMs: 120000,
    nowMs: 3000,
  });
  assert.equal(store.all().length, 2);

  // Resume position defaults to positionMs until recorded.
  assert.equal(store.getResumeTarget(second.id).effectivePositionMs, 120000);
  store.recordResume(second.id, 134500, 5000);
  const byId = store.getResumeTarget(second.id);
  assert.equal(byId.resumePositionMs, 134500);
  assert.equal(byId.effectivePositionMs, 134500);
  assert.equal(byId.lastResumedAt, 5000);

  // Lookup by track URI picks the most recently resumed bookmark.
  const byUri = store.getResumeTarget(T1);
  assert.equal(byUri.id, second.id);
  assert.equal(byUri.effectivePositionMs, 134500);
});

test("Item 11: BookmarksStore versioned JSON import/export, dry-run, deduplication, and bounds", () => {
  const storage = memStorage();
  const store = new BookmarksStore(storage);
  store.add({
    uri: T1,
    title: "Track 1",
    artist: "Artist 1",
    positionMs: 42000,
    folder: "Practice",
    tags: ["riff"],
    note: "measure 16",
    resumePositionMs: 44000,
    nowMs: 1000,
  });
  store.setOutro(T1, 210000, { title: "Track 1", artist: "Artist 1" });

  const exported = store.exportJson({ exportedAt: 9999 });
  const parsed = JSON.parse(exported);
  assert.equal(parsed.schemaVersion, BOOKMARKS_SCHEMA_VERSION);
  assert.equal(parsed.kind, "spotifyplus-bookmarks");
  assert.equal(parsed.bookmarks.length, 1);
  assert.equal(parsed.outros[T1].outroMs, 210000);

  // Import into a fresh store with dryRun first, then apply.
  const targetStorage = memStorage();
  const target = new BookmarksStore(targetStorage);
  const dry = target.importJson(exported, { dryRun: true });
  assert.equal(dry.imported, 1);
  assert.equal(target.all().length, 0);

  const real = target.importJson(exported);
  assert.equal(real.imported, 1);
  assert.equal(real.outrosImported, 1);
  assert.equal(target.all().length, 1);
  assert.equal(target.all()[0].folder, "Practice");
  assert.equal(target.all()[0].resumePositionMs, 44000);
  assert.equal(target.getOutro(T1), 210000);

  // Re-importing same JSON in merge mode skips duplicates cleanly.
  const dupRun = target.importJson(exported, { mode: "merge" });
  assert.equal(dupRun.imported, 0);
  assert.equal(dupRun.skippedDuplicates, 1);

  // Legacy bare array import migrates losslessly.
  const legacyImport = target.importJson(
    JSON.stringify([{ id: "old-9", uri: T2, title: "Old", positionMs: 15000 }]),
  );
  assert.equal(legacyImport.imported, 1);
  assert.equal(legacyImport.migratedLegacy, 1);
  assert.equal(target.all().length, 2);

  // Reject malformed JSON, unsupported future schemaVersion, and oversized payload.
  assert.throws(() => target.importJson("{bad json"), /Malformed/);
  assert.throws(
    () => target.importJson(JSON.stringify({ schemaVersion: 99, bookmarks: [] })),
    /Unsupported bookmarks schemaVersion/,
  );
  assert.throws(() => target.importJson("x".repeat(600 * 1024)), /exceeds/);

  // Existing RatingsStore & StatsBridge exports stay intact.
  const ratings = new RatingsStore(storage);
  ratings.set(T1, 8, { title: "Track 1" });
  assert.equal(ratings.get(T1), 8);
  const bridge = new StatsBridge(storage);
  assert.equal(typeof bridge.hydrateTracks, "function");
});

// ---------- Item 12: Queue Snapshots ----------

test("Item 12: QueueSnapshot schemaVersion, account scoping, duplicate TrackOccurrences, and Autoplay", async () => {
  const storage = memStorage();
  const store = new QueueSnapshotStore(storage);

  const captured = await captureQueueSnapshot(
    {
      readQueue: async () => ({
        accountKey: "acct-alpha",
        current: { uri: T1, uid: "u0", title: "Now" },
        positionMs: 42000,
        upcoming: [
          { uri: T2, uid: "u1", provider: "queue", isQueued: true },
          { uri: "spotify:delimiter" },
          { uri: T2, uid: "u2", provider: "context", isQueued: false },
          { uri: T3, uid: "u3", provider: "context", isQueued: false },
          { uri: T4, uid: "u4", provider: "autoplay", isQueued: false },
        ],
      }),
    },
    { name: "Commute Mix", accountKey: "acct-alpha", nowMs: 10000 },
  );

  assert.equal(captured.schemaVersion, QUEUE_SNAPSHOT_SCHEMA_VERSION);
  assert.equal(captured.accountKey, "acct-alpha");
  assert.equal(captured.current.uri, T1);
  assert.equal(captured.positionMs, 42000);
  // Delimiter stripped; duplicate T2 occurrences preserved as occurrence 0 and 1; Autoplay preserved.
  assert.equal(captured.upcoming.length, 4);
  assert.deepEqual(
    captured.upcoming.map((t) => [t.uri, t.occurrence, t.provider]),
    [
      [T2, 0, "queue"],
      [T2, 1, "context"],
      [T3, 0, "context"],
      [T4, 0, "autoplay"],
    ],
  );

  store.save(captured);
  const otherAcctSnap = createQueueSnapshot({
    name: "Work Queue",
    accountKey: "acct-beta",
    upcoming: [{ uri: T5 }],
    capturedAt: 20000,
  });
  store.save(otherAcctSnap);

  // Strict account isolation.
  assert.deepEqual(
    store.list("acct-alpha").map((s) => s.id),
    [captured.id],
  );
  assert.deepEqual(
    store.list("acct-beta").map((s) => s.id),
    [otherAcctSnap.id],
  );

  // buildTrackOccurrences handles duplicate URIs cleanly.
  const occs = buildTrackOccurrences([{ uri: T1 }, { uri: T1 }, { uri: T2 }]);
  assert.deepEqual(
    occs.map((o) => [o.uri, o.occurrence]),
    [
      [T1, 0],
      [T1, 1],
      [T2, 0],
    ],
  );
});

test("Item 12: previewQueueRestore + applyQueueRestore preserves duplicates & autoplay, journals, and confirms via readback", async () => {
  const storage = memStorage();
  const targetSnapshot = createQueueSnapshot({
    id: "snap-1",
    name: "Saved Set",
    accountKey: "acct-1",
    current: { uri: T1 },
    positionMs: 15000,
    upcoming: [
      { uri: T2, provider: "queue", isQueued: true },
      { uri: T2, provider: "context", isQueued: false },
      { uri: T3, provider: "context", isQueued: false },
    ],
  });

  let liveState = {
    accountKey: "acct-1",
    revision: "rev-1",
    current: { uri: T1, uid: "c1" },
    positionMs: 30000,
    upcoming: [
      { uri: T2, uid: "q1", provider: "queue", isQueued: true },
      { uri: T5, uid: "q2", provider: "context", isQueued: false },
      { uri: T4, uid: "ap1", provider: "autoplay", isQueued: false },
    ],
  };

  let writePayloads = [];
  const adapter = {
    readQueue: async () => structuredClone(liveState),
    writeQueue: async (payload) => {
      writePayloads.push(structuredClone(payload));
      liveState = {
        accountKey: "acct-1",
        revision: "rev-2",
        current: payload.current,
        positionMs: payload.positionMs,
        upcoming: [...payload.upcoming, ...payload.autoplay],
      };
    },
  };

  const diff = await previewQueueRestore(targetSnapshot, adapter, { nowMs: 5000 });
  assert.equal(diff.canApply, true);
  assert.equal(diff.duplicateOccurrences, 1);
  assert.equal(diff.preservedAutoplay.length, 1);
  assert.equal(diff.preservedAutoplay[0].uri, T4);
  // Occurrence-aware diff: second T2 (occurrence 1) and T3 are added; T5 is removed.
  assert.deepEqual(
    diff.added.map((t) => [t.uri, t.occurrence]),
    [
      [T2, 1],
      [T3, 0],
    ],
  );
  assert.deepEqual(
    diff.removed.map((t) => t.uri),
    [T5],
  );

  const result = await applyQueueRestore(diff, adapter, {
    storage,
    confirmationToken: diff.confirmationToken,
  });
  assert.equal(result.status, "confirmed");
  assert.equal(writePayloads.length, 1);
  assert.equal(writePayloads[0].preserveAutoplay, true);
  assert.equal(writePayloads[0].autoplay.length, 1);
  assert.equal(result.readback.autoplayTailCount, 1);
  assert.equal(result.readback.expectedCount, 3);
  assert.equal(storage.get(QUEUE_RESTORE_JOURNAL_KEY).phase, "complete");

  // Re-using the same diff is rejected cleanly.
  const reused = await applyQueueRestore(diff, adapter, { storage });
  assert.equal(reused.status, "rejected");
  assert.equal(reused.code, "ALREADY_USED");
  assert.equal(writePayloads.length, 1);
});

test("Item 12: applyQueueRestore re-reads live queue and rejects stale/external or cross-account writes with zero mutations", async () => {
  const storage = memStorage();
  const snap = createQueueSnapshot({
    id: "snap-stale",
    name: "Evening",
    accountKey: "acct-1",
    current: { uri: T1 },
    upcoming: [{ uri: T2 }, { uri: T3 }],
  });

  let liveState = {
    accountKey: "acct-1",
    revision: "rev-10",
    current: { uri: T1, uid: "c1" },
    positionMs: 1000,
    upcoming: [{ uri: T5, uid: "x1" }],
  };
  let writes = 0;
  const adapter = {
    readQueue: async () => structuredClone(liveState),
    writeQueue: async () => {
      writes++;
    },
  };

  const diff = await previewQueueRestore(snap, adapter);
  assert.equal(diff.canApply, true);

  // External Connect device modifies the queue before apply runs.
  liveState = {
    ...liveState,
    revision: "rev-11",
    upcoming: [{ uri: T4, uid: "ext-1" }],
  };

  const rejected = await applyQueueRestore(diff, adapter, { storage });
  assert.equal(rejected.status, "rejected");
  assert.equal(rejected.code, "STALE_QUEUE");
  assert.equal(writes, 0);

  // Cross-account preview is also blocked.
  const wrongAcctDiff = await previewQueueRestore(snap, {
    readQueue: async () => ({
      accountKey: "acct-2",
      current: { uri: T1 },
      upcoming: [],
    }),
  });
  assert.equal(wrongAcctDiff.canApply, false);
  const blocked = await applyQueueRestore(wrongAcctDiff, adapter, { storage });
  assert.equal(blocked.status, "rejected");
  assert.equal(blocked.code, "ACCOUNT_MISMATCH");
  assert.equal(writes, 0);
});

test("Item 12: applyQueueRestore handles partial readback, unknown writes (never auto-retried), and guarded undo", async () => {
  const storage = memStorage();
  const snap = createQueueSnapshot({
    id: "snap-partial",
    name: "Partial Test",
    accountKey: "acct-1",
    current: { uri: T1 },
    upcoming: [{ uri: T2 }, { uri: T3, available: false }],
  });

  // 1. Partial readback (Spotify skipped unavailable T3).
  let live = {
    accountKey: "acct-1",
    current: { uri: T1 },
    positionMs: 5000,
    upcoming: [{ uri: T5 }],
  };
  const partialAdapter = {
    readQueue: async () => structuredClone(live),
    writeQueue: async () => {
      live = {
        accountKey: "acct-1",
        current: { uri: T1 },
        positionMs: 0,
        upcoming: [{ uri: T2 }], // T3 missing
      };
    },
  };

  const diff1 = await previewQueueRestore(snap, partialAdapter);
  assert.equal(diff1.unavailableTracks.length, 1);
  const res1 = await applyQueueRestore(diff1, partialAdapter, { storage });
  assert.equal(res1.status, "partial");
  assert.equal(res1.readback.missing.length, 1);
  assert.equal(res1.readback.missing[0].uri, T3);
  assert.equal(storage.get(QUEUE_RESTORE_JOURNAL_KEY).phase, "partial");

  // Guarded undo previews restoring back to prior live snapshot and still rejects if queue changes again.
  const undoDiff = await previewQueueUndo(diff1, partialAdapter);
  assert.equal(undoDiff.snapshot.upcoming[0].uri, T5);
  live = { ...live, upcoming: [{ uri: T4 }] }; // external change after undo preview
  const undoBlocked = await applyQueueRestore(undoDiff, partialAdapter, { storage });
  assert.equal(undoBlocked.status, "rejected");
  assert.equal(undoBlocked.code, "STALE_QUEUE");

  // 2. Unknown write outcome: never auto-retried and blocks subsequent restores until acknowledged.
  let writeAttempts = 0;
  const timeoutAdapter = {
    readQueue: async () => structuredClone(live),
    writeQueue: async () => {
      writeAttempts++;
      throw new Error("Bridge call timed out");
    },
  };
  const diff2 = await previewQueueRestore(snap, timeoutAdapter);
  const res2 = await applyQueueRestore(diff2, timeoutAdapter, { storage });
  assert.equal(res2.status, "unknown");
  assert.equal(res2.code, "WRITE_UNKNOWN");
  assert.equal(writeAttempts, 1);
  assert.equal(needsQueueRestoreReview(storage), true);
  assert.equal(storage.get(QUEUE_RESTORE_JOURNAL_KEY).phase, "unknown");

  const diff3 = await previewQueueRestore(snap, timeoutAdapter);
  const blockedByJournal = await applyQueueRestore(diff3, timeoutAdapter, { storage });
  assert.equal(blockedByJournal.status, "unknown");
  assert.equal(blockedByJournal.code, "PREVIOUS_WRITE_UNKNOWN");
  assert.equal(writeAttempts, 1);

  // Explicit user acknowledgement clears the review gate.
  acknowledgeQueueRestore(storage);
  assert.equal(needsQueueRestoreReview(storage), false);

  // Unsupported adapter returns unsupported cleanly.
  const unsupported = await applyQueueRestore(diff3, {}, { storage });
  assert.equal(unsupported.status, "unsupported");
});
