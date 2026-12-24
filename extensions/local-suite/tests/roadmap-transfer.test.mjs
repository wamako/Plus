import test from "node:test";
import assert from "node:assert/strict";
import {
  TRANSFER_SCHEMA_VERSION,
  MAX_TRANSFER_BYTES,
  exportCollection,
  importCollection,
  applyManualMatchOverride,
} from "../shared/collection-transfer.mjs";
import {
  PLAYLIST_AUDIT_SCHEMA_VERSION,
  auditPlaylist,
} from "../shared/playlist-audit.mjs";
import {
  MERGE_MAX_CHUNK_SIZE,
  MERGE_JOURNAL_KEY,
  BATCH_LIKE_CAPABILITY_STATUS,
  planPlaylistMerge,
  applyPlaylistMerge,
  needsPlaylistMergeReview,
  acknowledgePlaylistMerge,
  planBatchLikes,
} from "../shared/playlist-merge.mjs";

const makeUri = (n) => `spotify:track:${String(n).padStart(22, "0")}`;
const T1 = makeUri(1);
const T2 = makeUri(2);
const T3 = makeUri(3);
const T4 = makeUri(4);
const T5 = makeUri(5);
const PLAYLIST_URI = "spotify:playlist:1111111111111111111111";

function memStorage() {
  const map = new Map();
  return {
    get: (k) => (map.has(k) ? structuredClone(map.get(k)) : null),
    set: (k, v) => map.set(k, structuredClone(v)),
    remove: (k) => map.delete(k),
  };
}

// ---------- Item 13: Collection Transfer ----------

test("Item 13: exportCollection and importCollection round-trip json, csv (with quoting/newlines), and m3u8", () => {
  const rows = [
    {
      uri: T1,
      title: 'Hello, "World"\nLine 2',
      artist: "Artist A, Artist B",
      album: "Album (Deluxe)",
      durationMs: 215000,
      isrc: "USRC17607839",
      addedAt: Date.parse("2025-01-15T12:00:00.000Z"),
    },
    {
      uri: T2,
      title: "=SUM(A1:A2)",
      artist: "Formula Artist",
      album: "Normal Album",
      durationMs: 180000,
      isrc: "GBAYE0601498",
      addedAt: Date.parse("2025-02-01T08:30:00.000Z"),
    },
  ];

  // JSON round-trip
  const jsonText = exportCollection(rows, "json", { name: "My List", exportedAt: 12345 });
  const jsonParsed = JSON.parse(jsonText);
  assert.equal(jsonParsed.schemaVersion, TRANSFER_SCHEMA_VERSION);
  const jsonImport = importCollection(jsonText, "json");
  assert.equal(jsonImport.valid, true);
  assert.equal(jsonImport.summary.exactUri, 2);
  assert.equal(jsonImport.rows[0].parsed.title, 'Hello, "World"\nLine 2');
  assert.equal(jsonImport.resolvedTracks[1].uri, T2);

  // CSV round-trip with RFC 4180 multi-line quoted field + formula neutralization
  const csvText = exportCollection(rows, "csv");
  assert.match(csvText, /"'=SUM\(A1:A2\)"/);
  const csvImport = importCollection(csvText, "csv");
  assert.equal(csvImport.valid, true);
  assert.equal(csvImport.totalRows, 2);
  assert.equal(csvImport.summary.exactUri, 2);
  assert.equal(csvImport.rows[0].parsed.title, 'Hello, "World"\nLine 2');
  assert.equal(csvImport.rows[0].parsed.artist, "Artist A, Artist B");
  assert.equal(csvImport.rows[0].parsed.isrc, "USRC17607839");

  // M3U8 round-trip (sanitizes embedded newline in #EXTINF)
  const m3u8Text = exportCollection(rows, "m3u8", { name: "Road\nTrip" });
  assert.ok(m3u8Text.startsWith("#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:Road Trip\n"));
  const m3u8Import = importCollection(m3u8Text, "m3u8");
  assert.equal(m3u8Import.valid, true);
  assert.equal(m3u8Import.summary.exactUri, 2);
  assert.deepEqual(
    m3u8Import.resolvedTracks.map((t) => t.uri),
    [T1, T2],
  );
});

test("Item 13: importCollection enforces size/parse bounds and flags unsupported/local URIs", () => {
  assert.throws(
    () => importCollection("a".repeat(MAX_TRANSFER_BYTES + 1), "json"),
    /byte limit/,
  );
  assert.throws(() => importCollection("[]", "xml"), /Unsupported transfer format/);

  const badJson = importCollection("{not valid", "json");
  assert.equal(badJson.valid, false);
  assert.match(badJson.errors[0], /Malformed JSON/);

  const futureSchema = importCollection(
    JSON.stringify({ schemaVersion: 9, tracks: [] }),
    "json",
  );
  assert.equal(futureSchema.valid, false);
  assert.match(futureSchema.errors[0], /Unsupported collection JSON schemaVersion/);

  const badCsv = importCollection('uri,title\n"unclosed', "csv");
  assert.equal(badCsv.valid, false);
  assert.match(badCsv.errors[0], /unclosed quote/);

  const m3uWithLocal = [
    "#EXTM3U",
    "#EXTINF:180,Local Artist - Local File",
    "C:\\Music\\song.mp3",
    "#EXTINF:200,Podcast - Ep 1",
    "spotify:episode:1111111111111111111111",
    "#EXTINF:190,Web Link - Valid",
    `https://open.spotify.com/track/${T3.slice("spotify:track:".length)}?si=abc`,
  ].join("\n");

  const preview = importCollection(m3uWithLocal, "m3u8");
  assert.equal(preview.valid, true);
  assert.equal(preview.summary.unsupported, 2);
  assert.equal(preview.summary.exactUri, 1);
  assert.equal(preview.rows[0].matchStatus, "unsupported");
  assert.equal(preview.rows[1].matchStatus, "unsupported");
  assert.equal(preview.rows[2].resolvedUri, T3);
});

test("Item 13: importCollection confidence scoring and manual match override preview", () => {
  const catalog = [
    { uri: T1, title: "Dreams", artist: "Fleetwood Mac", durationMs: 257000, isrc: "USWB10002407" },
    { uri: T2, title: "Creep", artist: "Radiohead", durationMs: 238000 },
    { uri: T3, title: "Creep", artist: "Stone Temple Pilots", durationMs: 333000 },
    { uri: T4, title: "Creep (Acoustic)", artist: "Radiohead", durationMs: 258000 },
  ];

  const csv = [
    "uri,title,artist,duration_ms,isrc",
    ",Dreams,Fleetwood Mac,257000,USWB10002407",
    ",Creep,Radiohead,,",
    "spotify:local:Artist:Album:Missing:180,Unknown Song,Nobody,180000,",
  ].join("\n");

  const preview = importCollection(csv, "csv", { catalog });
  assert.equal(preview.valid, true);
  // Row 0: high-confidence ISRC match
  assert.equal(preview.rows[0].matchStatus, "isrc_match");
  assert.equal(preview.rows[0].resolvedUri, T1);
  assert.ok(preview.rows[0].confidence >= 0.9);

  // Row 1: ambiguous (multiple Radiohead "Creep" variants without duration/ISRC)
  assert.equal(preview.rows[1].matchStatus, "ambiguous");
  assert.equal(preview.rows[1].resolvedUri, "");
  assert.ok(preview.rows[1].candidates.length >= 2);

  // Row 2: unsupported local URI
  assert.equal(preview.rows[2].matchStatus, "unsupported");
  assert.equal(preview.summary.matched, 1);
  assert.equal(preview.summary.ambiguous, 1);
  assert.equal(preview.summary.unsupported, 1);

  // Apply manual match override immutably.
  const updated = applyManualMatchOverride(preview, 1, {
    uri: T2,
    title: "Creep",
    artist: "Radiohead",
    durationMs: 238000,
  });
  assert.equal(preview.rows[1].manualOverride, false);
  assert.equal(updated.rows[1].manualOverride, true);
  assert.equal(updated.rows[1].matchStatus, "manual_override");
  assert.equal(updated.rows[1].resolvedUri, T2);
  assert.equal(updated.rows[1].confidence, 1);
  assert.equal(updated.summary.matched, 2);
  assert.equal(updated.summary.manualOverrides, 1);
  assert.equal(updated.summary.ambiguous, 0);
  assert.deepEqual(
    updated.resolvedTracks.map((t) => t.uri),
    [T1, T2],
  );

  // Reject invalid manual override URI.
  assert.throws(
    () => applyManualMatchOverride(preview, 1, "not-a-spotify-uri"),
    /Invalid manual override URI/,
  );
});

// ---------- Item 14: Playlist Audit ----------

test("Item 14: auditPlaylist detects unavailable items, exact & variant duplicates, artist/album runs, and stale entries while keeping unknown as unknown", () => {
  const now = Date.parse("2026-06-01T00:00:00.000Z");
  const oldAdded = now - 240 * 86400000;
  const recentAdded = now - 10 * 86400000;
  const oldPlayed = now - 200 * 86400000;

  const rows = [
    // 0: Normal available track, stale (added 240d ago, 0 plays)
    {
      uri: T1,
      title: "Everlong",
      artist: "Foo Fighters",
      artists: [{ name: "Foo Fighters", uri: "spotify:artist:aaaaaaaaaaaaaaaaaaaaaa" }],
      album: "The Colour and the Shape",
      durationMs: 250000,
      available: true,
      explicit: false,
      isrc: "USRW29700001",
      addedAt: oldAdded,
      playCount: 0,
      lastPlayed: null,
    },
    // 1: Exact duplicate of T1, same artist + album run #2
    {
      uri: T1,
      title: "Everlong",
      artist: "Foo Fighters",
      artists: [{ name: "Foo Fighters", uri: "spotify:artist:aaaaaaaaaaaaaaaaaaaaaa" }],
      album: "The Colour and the Shape",
      durationMs: 250000,
      available: true,
      explicit: false,
      isrc: "USRW29700001",
      addedAt: recentAdded,
      playCount: 5,
      lastPlayed: now - 5 * 86400000,
    },
    // 2: Variant duplicate of T1 (Remastered + different URI), artist + album run #3
    {
      uri: T2,
      title: "Everlong (2011 Remaster)",
      artist: "Foo Fighters",
      artists: [{ name: "Foo Fighters", uri: "spotify:artist:aaaaaaaaaaaaaaaaaaaaaa" }],
      album: "The Colour and the Shape",
      durationMs: 251000,
      available: false, // unavailable
      explicit: false,
      addedAt: oldAdded,
      playCount: 2,
      lastPlayed: oldPlayed, // long unheard
    },
    // 3: Variant duplicate via same ISRC (even with alternate title)
    {
      uri: T3,
      title: "Everlong - Acoustic Live",
      artist: "Foo Fighters",
      artists: [{ name: "Foo Fighters", uri: "spotify:artist:aaaaaaaaaaaaaaaaaaaaaa" }],
      album: "Skin and Bones",
      durationMs: 280000,
      available: true,
      explicit: true,
      isrc: "USRW29700001",
      addedAt: recentAdded,
      playCount: 1,
      lastPlayed: recentAdded,
    },
    // 4: Track with UNKNOWN availability, UNKNOWN metadata, UNKNOWN play stats, UNKNOWN explicitness
    {
      uri: T4,
      title: "Unknown track",
      artist: "",
      album: "",
      available: null,
      explicit: null,
      addedAt: oldAdded,
      playCount: null,
      lastPlayed: null,
    },
    // 5: Another unknown-metadata track — must NOT create a false artist/album run or variant duplicate
    {
      uri: T5,
      title: "",
      artist: "",
      album: "",
      available: undefined,
      explicit: undefined,
    },
    // 6: Local URI track
    {
      uri: "spotify:local:Band:Album:Local+Song:180",
      title: "Local Song",
      artist: "Band",
      album: "Album",
      available: null,
    },
  ];

  const audit = auditPlaylist(rows, { nowMs: now, staleDays: 180, minArtistRun: 3, minAlbumRun: 3 });
  assert.equal(audit.schemaVersion, PLAYLIST_AUDIT_SCHEMA_VERSION);
  assert.equal(audit.totalTracks, 7);

  // Unavailable: only index 2 (indices 4, 5, 6 have unknown availability and stay unknown!)
  assert.deepEqual(
    audit.unavailable.map((x) => x.index),
    [2],
  );
  assert.deepEqual(
    audit.unknown.availability.map((x) => x.index),
    [4, 5, 6],
  );

  // Unsupported local URI flagged separately
  assert.deepEqual(
    audit.unsupportedItems.map((x) => x.index),
    [6],
  );

  // Exact duplicate: index 1 duplicates index 0
  assert.equal(audit.exactDuplicates.length, 1);
  assert.equal(audit.exactDuplicates[0].index, 1);
  assert.equal(audit.exactDuplicates[0].firstIndex, 0);

  // Variant duplicates: index 2 (title_artist_variant) and index 3 (same_isrc)
  assert.equal(audit.variantDuplicates.length, 2);
  assert.equal(audit.variantDuplicates[0].index, 2);
  assert.equal(audit.variantDuplicates[0].reason, "title_artist_variant");
  assert.equal(audit.variantDuplicates[1].index, 3);
  assert.equal(audit.variantDuplicates[1].reason, "same_isrc");

  // Artist run: Foo Fighters indices 0..3 (length 4)
  assert.equal(audit.artistRuns.length, 1);
  assert.equal(audit.artistRuns[0].length, 4);
  assert.deepEqual(audit.artistRuns[0].indices, [0, 1, 2, 3]);

  // Album run: The Colour and the Shape indices 0..2 (length 3)
  assert.equal(audit.albumRuns.length, 1);
  assert.equal(audit.albumRuns[0].length, 3);
  assert.deepEqual(audit.albumRuns[0].indices, [0, 1, 2]);

  // Stale entries: index 0 (added_unplayed) and index 2 (long_unheard); indices 4/5/6 stay unknown!
  assert.deepEqual(
    audit.staleEntries.map((x) => [x.index, x.reason]),
    [
      [0, "added_unplayed"],
      [2, "long_unheard"],
    ],
  );
  assert.deepEqual(
    audit.unknown.staleness.map((x) => x.index),
    [4, 5, 6],
  );
  assert.deepEqual(
    audit.unknown.metadata.map((x) => x.index),
    [4, 5],
  );
});

// ---------- Item 15: Playlist Merge & Read-Only Batch Likes ----------

test("Item 15: planPlaylistMerge separates sourceDuplicates vs targetDuplicates vs fresh with preserveSourceDuplicates toggle", () => {
  const target = [{ uri: T1, title: "In Target" }];
  const source = [
    { uri: T1, title: "In Target" },
    { uri: T2, title: "Fresh One" },
    { uri: T2, title: "Fresh One (dup in source)" },
    { uri: T3, title: "Fresh Two" },
    { uri: "spotify:local:invalid" },
  ];

  const dedupPlan = planPlaylistMerge(source, target, { preserveSourceDuplicates: false });
  assert.deepEqual(dedupPlan.targetDuplicates.map((x) => x.uri), [T1]);
  assert.deepEqual(dedupPlan.sourceDuplicates.map((x) => [x.uri, x.occurrence]), [[T2, 1]]);
  assert.deepEqual(dedupPlan.fresh.map((x) => x.uri), [T2, T3]);
  assert.equal(dedupPlan.invalidSource.length, 1);

  const keepSourceDupsPlan = planPlaylistMerge(source, target, { preserveSourceDuplicates: true });
  assert.deepEqual(keepSourceDupsPlan.targetDuplicates.map((x) => x.uri), [T1]);
  assert.deepEqual(keepSourceDupsPlan.sourceDuplicates.map((x) => [x.uri, x.occurrence]), [[T2, 1]]);
  assert.deepEqual(
    keepSourceDupsPlan.fresh.map((x) => [x.uri, x.occurrence]),
    [
      [T2, 0],
      [T2, 1],
      [T3, 0],
    ],
  );
});

test("Item 15: applyPlaylistMerge enforces chunk size <= 100, re-reads target before writing, and supports fresh-only and all", async () => {
  const storage = memStorage();
  const source = Array.from({ length: 215 }, (_, i) => ({ uri: makeUri(i + 1) }));
  const target = [{ uri: makeUri(1) }, { uri: makeUri(2) }];

  const plan = planPlaylistMerge(source, target, { preserveSourceDuplicates: false });
  assert.equal(plan.fresh.length, 213);

  // Reject chunkSize > 100
  await assert.rejects(
    () => applyPlaylistMerge(PLAYLIST_URI, plan, "fresh-only", {}, { storage, chunkSize: 101 }),
    /between 1 and 100/,
  );

  // Live target gains makeUri(3) externally between plan and apply.
  let liveTarget = [...target, { uri: makeUri(3) }];
  const sentChunks = [];
  let readCalls = 0;
  const adapter = {
    readTarget: async () => {
      readCalls++;
      return [...liveTarget];
    },
    addTracks: async (_uri, batch) => {
      assert.ok(batch.length <= MERGE_MAX_CHUNK_SIZE);
      sentChunks.push(batch);
      liveTarget.push(...batch.map((uri) => ({ uri })));
    },
  };

  // Fresh-only mode re-reads target and skips makeUri(3) automatically.
  const freshRes = await applyPlaylistMerge(PLAYLIST_URI, plan, "fresh-only", adapter, { storage });
  assert.equal(freshRes.status, "confirmed");
  assert.equal(readCalls, 1);
  assert.equal(freshRes.value.added, 212);
  assert.equal(freshRes.value.skippedOnReread, 1);
  assert.deepEqual(
    sentChunks.map((c) => c.length),
    [100, 100, 12],
  );
  assert.equal(storage.get(MERGE_JOURNAL_KEY).phase, "complete");

  // Mode "all" adds every valid source item in chunks <= 100.
  const allChunks = [];
  const allRes = await applyPlaylistMerge(
    PLAYLIST_URI,
    planPlaylistMerge([{ uri: T1 }, { uri: T2 }, { uri: T2 }], [{ uri: T1 }]),
    "all",
    {
      readTarget: async () => [{ uri: T1 }],
      addTracks: async (_u, batch) => allChunks.push(batch),
    },
    { storage, chunkSize: 2 },
  );
  assert.equal(allRes.status, "confirmed");
  assert.equal(allRes.value.added, 3);
  assert.deepEqual(allChunks, [[T1, T2], [T2]]);

  // Optional strict target rejection blocks when target changed since preview.
  const staleRes = await applyPlaylistMerge(
    PLAYLIST_URI,
    plan,
    "fresh-only",
    adapter,
    { storage, rejectOnTargetChange: true },
  );
  assert.equal(staleRes.status, "rejected");
  assert.equal(staleRes.code, "STALE_TARGET");
});

test("Item 15: applyPlaylistMerge never retries unknown write outcomes and blocks subsequent merges until acknowledged", async () => {
  const storage = memStorage();
  const source = Array.from({ length: 150 }, (_, i) => ({ uri: makeUri(i + 1) }));
  const plan = planPlaylistMerge(source, []);

  let calls = 0;
  const flakyAdapter = {
    readTarget: async () => [],
    addTracks: async () => {
      calls++;
      if (calls === 2) {
        throw new Error("Transport timeout on chunk 2");
      }
    },
  };

  const res = await applyPlaylistMerge(PLAYLIST_URI, plan, "fresh-only", flakyAdapter, {
    storage,
    chunkSize: 100,
  });
  assert.equal(res.status, "unknown");
  assert.equal(res.code, "WRITE_UNKNOWN");
  assert.equal(res.value.added, 100);
  assert.equal(res.value.failed, 50);
  assert.equal(calls, 2); // Chunk 2 was NEVER retried.
  assert.equal(needsPlaylistMergeReview(storage), true);
  assert.equal(storage.get(MERGE_JOURNAL_KEY).phase, "unknown");

  // Subsequent merge is blocked while previous write is unknown.
  const blocked = await applyPlaylistMerge(PLAYLIST_URI, plan, "fresh-only", flakyAdapter, {
    storage,
  });
  assert.equal(blocked.status, "unknown");
  assert.equal(blocked.code, "PREVIOUS_WRITE_UNKNOWN");
  assert.equal(calls, 2);

  acknowledgePlaylistMerge(storage);
  assert.equal(needsPlaylistMergeReview(storage), false);

  // Known deterministic refusal after chunk 1 reports partial cleanly.
  let refusalCalls = 0;
  const partialRes = await applyPlaylistMerge(
    PLAYLIST_URI,
    plan,
    "fresh-only",
    {
      readTarget: async () => [],
      addTracks: async () => {
        refusalCalls++;
        if (refusalCalls === 2) {
          const err = new Error("HTTP 403 Forbidden");
          err.unknown = false;
          throw err;
        }
      },
    },
    { storage, chunkSize: 100 },
  );
  assert.equal(partialRes.status, "partial");
  assert.equal(partialRes.value.added, 100);
  assert.equal(partialRes.value.failed, 50);
});

test("Item 15: planBatchLikes stays strictly gated read-only with explicit capability status and zero host mutation calls", () => {
  let hostMutationCalls = 0;
  const hostTrap = new Proxy(
    {},
    {
      get() {
        hostMutationCalls++;
        throw new Error("Host mutation API must never be touched by planBatchLikes");
      },
    },
  );

  const preview = planBatchLikes(
    [
      { uri: T1, title: "Already Liked", liked: true },
      { uri: T2, title: "Not Liked", liked: false },
      { uri: T2, title: "Duplicate Input", liked: false },
      { uri: T3, title: "Unknown Like State", liked: null },
      { uri: "spotify:local:bad" },
    ],
    {
      action: "like",
      chunkSize: 50,
      adapter: hostTrap,
      api: hostTrap,
    },
  );

  assert.equal(hostMutationCalls, 0);
  assert.equal(preview.readOnly, true);
  assert.equal(preview.canApply, false);
  assert.equal(preview.capabilityStatus, BATCH_LIKE_CAPABILITY_STATUS);
  assert.equal(preview.capabilityGate.status, "unsupported");
  assert.equal(preview.capabilityGate.mutationSupported, false);
  assert.equal(preview.capabilityGate.readbackVerified, false);

  assert.deepEqual(preview.alreadyLiked.map((x) => x.uri), [T1]);
  assert.deepEqual(preview.duplicateInputs.map((x) => x.uri), [T2]);
  assert.deepEqual(preview.unknownLikeState.map((x) => x.uri), [T3]);
  assert.deepEqual(preview.candidates.map((x) => x.uri), [T2, T3]);
  assert.equal(preview.invalid.length, 1);
  assert.deepEqual(preview.plannedChunks, [[T2, T3]]);
});
