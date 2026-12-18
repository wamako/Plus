import test from "node:test";
import assert from "node:assert/strict";
import {
  buildContributorIndex,
  extractTrackCredits,
  filterTracksByCredits,
  readCachedPlaylists,
  scanPlaylistCredits,
  summarizeCreditsCoverage,
} from "../shared/credits.mjs";

const id = (n) => String(n).padStart(22, "0");
const trackUri = (n) => `spotify:track:${id(n)}`;
const artistUri = (n) => `spotify:artist:${id(n)}`;

function loadedCredits(uri, roleGroups, sources = ["Label"]) {
  return {
    status: "LOADED",
    recordingUri: uri,
    reasonCode: "ok",
    userMessage: "",
    fromCache: false,
    retryAfterMs: 0,
    rateLimited: false,
    data: {
      providerKind: "songdna_credits",
      sources,
      roleGroups,
    },
  };
}

function memStorage() {
  const map = new Map();
  return {
    get: (k) => (map.has(k) ? structuredClone(map.get(k)) : null),
    set: (k, val) => map.set(k, structuredClone(val)),
  };
}

test("Item 26: role extraction classifies producers/writers/songwriter accurately without false positives and isolates homonyms", () => {
  const uri = trackUri(1);
  const extracted = extractTrackCredits(
    loadedCredits(uri, [
      {
        title: "Performed by",
        contributors: [
          { name: "Main Star", artistUri: artistUri(1), linkable: true, songwriter: false, subroles: ["Vocals"] },
          { name: "Hidden Writer", artistUri: "", linkable: false, songwriter: true, subroles: ["Piano"] },
        ],
      },
      {
        title: "Produced by",
        contributors: [
          { name: "Jack Antonoff", artistUri: artistUri(2), linkable: true, songwriter: false, subroles: ["Producer"] },
        ],
      },
      {
        title: "Technical",
        contributors: [
          { name: "Mastering Eng", artistUri: "", linkable: false, songwriter: false, subroles: ["Mastering Engineer"] },
          { name: "Coord Person", artistUri: "", linkable: false, songwriter: false, subroles: ["Production Coordinator"] },
          { name: "Co-Prod", artistUri: "", linkable: false, songwriter: false, subroles: ["Co-Producer"] },
        ],
      },
    ]),
  );

  assert.equal(extracted.bucket, "resolved_with_roles");
  assert.deepEqual(extracted.producers.map((p) => p.name), ["Jack Antonoff", "Co-Prod"]);
  assert.deepEqual(extracted.writers.map((w) => w.name), ["Hidden Writer"]);
  assert.equal(extracted.allContributors.length, 6);

  // Sparse loaded track (Artist only) MUST NOT be labeled confirmed_empty
  const sparse = extractTrackCredits(
    loadedCredits(trackUri(2), [
      {
        title: "Artist",
        contributors: [{ name: "Noise Maker", artistUri: artistUri(5), linkable: true, songwriter: false, subroles: [] }],
      },
    ]),
  );
  assert.equal(sparse.bucket, "resolved_without_producer_writer");
  assert.equal(sparse.producers.length, 0);
  assert.equal(sparse.writers.length, 0);

  // Homonymous contributors carrying distinct artist URIs stay separate keys
  const tracks = [
    { uri: trackUri(1), title: "One" },
    { uri: trackUri(2), title: "Two" },
  ];
  const byUri = {
    [trackUri(1)]: loadedCredits(trackUri(1), [
      { title: "Producer", contributors: [{ name: "Alex Smith", artistUri: artistUri(10), linkable: true, songwriter: false, subroles: [] }] },
    ]),
    [trackUri(2)]: loadedCredits(trackUri(2), [
      { title: "Producer", contributors: [{ name: "Alex Smith", artistUri: artistUri(11), linkable: true, songwriter: false, subroles: [] }] },
    ]),
  };
  const contribIndex = buildContributorIndex(tracks, byUri, "producers");
  assert.equal(contribIndex.length, 2);
  assert.deepEqual(contribIndex.map((c) => c.artistUri).sort(), [artistUri(10), artistUri(11)]);
});

test("Item 26: scanPlaylistCredits handles mixed coverage buckets, duplicates, and order preservation", async () => {
  const t1 = trackUri(1);
  const t2 = trackUri(2);
  const t3 = trackUri(3);
  const t4 = trackUri(4);
  const localInvalid = "spotify:local:artist:album:track:180";

  // Notice duplicate occurrence of t1 at positions 0 and 3, plus local invalid track
  const tracks = [
    { uri: t1, title: "Hit Song", artist: "A" },
    { uri: t2, title: "Ambient Noise", artist: "B" },
    { uri: t3, title: "Confirmed Empty Synthetic", artist: "C" },
    { uri: t1, title: "Hit Song", artist: "A" },
    { uri: localInvalid, title: "Local File", artist: "D" },
    { uri: t4, title: "Failed Song", artist: "E" },
  ];

  const requestedBatches = [];
  const api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 10 }),
      fetchBatch: async ({ uris }) => {
        requestedBatches.push(uris);
        return {
          resultsByUri: {
            [t1]: {
              ...loadedCredits(t1, [
                { title: "Producer", contributors: [{ name: "Max Martin", artistUri: artistUri(99), linkable: true, songwriter: false, subroles: [] }] },
                { title: "Written by", contributors: [{ name: "Max Martin", artistUri: artistUri(99), linkable: true, songwriter: true, subroles: [] }] },
              ]),
              fromCache: true,
            },
            [t2]: loadedCredits(t2, [
              { title: "Main Artist", contributors: [{ name: "Ambient", artistUri: "", linkable: false, songwriter: false, subroles: [] }] },
            ]),
            [t3]: {
              status: "CONFIRMED_EMPTY",
              recordingUri: t3,
              reasonCode: "empty",
              userMessage: "No credits",
              fromCache: false,
              retryAfterMs: 0,
              rateLimited: false,
            },
            [t4]: {
              status: "TRANSIENT_FAILURE",
              recordingUri: t4,
              reasonCode: "http_5xx",
              userMessage: "Temporary failure",
              fromCache: false,
              retryAfterMs: 0,
              rateLimited: false,
            },
          },
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 1,
          networkFetched: 3,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: true }),
    },
  };

  const result = await scanPlaylistCredits(api, tracks, { batchSize: 10, paceMs: 0 });
  // Duplicate t1 queried only once; localInvalid skipped without network call
  assert.deepEqual(requestedBatches, [[t1, t2, t3, t4]]);
  assert.equal(result.coverage.totalOccurrences, 6);
  assert.equal(result.coverage.uniqueTracks, 5); // t1, t2, t3, t4, localInvalid
  assert.equal(result.coverage.duplicateOccurrences, 1);
  assert.equal(result.coverage.resolvedWithRoles, 1);
  assert.equal(result.coverage.resolvedWithoutProducerWriter, 1);
  assert.equal(result.coverage.confirmedEmpty, 1);
  assert.equal(result.coverage.failedOrUnsupported, 2); // localInvalid + t4 http_5xx
  assert.equal(result.coverage.unscanned, 0);
  assert.equal(result.coverage.isIncomplete, true);
  assert.match(result.coverage.coverageNotice, /failed\/unsupported.*loaded without producer\/writer/i);

  // Filter by Max Martin preserves BOTH occurrences of t1 in exact original positions
  const filtered = filterTracksByCredits(tracks, result.resultsByUri, {
    roleScope: "producers_writers",
    selectedContributorKeys: [`uri:${artistUri(99)}`],
  });
  assert.equal(filtered.length, 2);
  assert.deepEqual(filtered.map((r) => r.uri), [t1, t1]);
  assert.match(filtered[0].creditsSummary, /Max Martin/);
});

test("Item 26: mid-scan cancellation keeps partial results and avoids further batches, plus incremental continuation & retry", async () => {
  const uris = [trackUri(10), trackUri(11), trackUri(12), trackUri(13)];
  const tracks = uris.map((u, idx) => ({ uri: u, title: `Song ${idx}` }));

  const job = { cancelled: false };
  const cancelledIds = [];
  let fetchCount = 0;

  const api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 2 }),
      fetchBatch: async ({ scanId, uris: batchUris }) => {
        fetchCount++;
        if (fetchCount === 1) {
          job.cancelled = true; // Cancel right after batch 1
          return {
            resultsByUri: {
              [uris[0]]: loadedCredits(uris[0], [
                { title: "Producer", contributors: [{ name: "Prod Zero", artistUri: artistUri(20), linkable: true, songwriter: false, subroles: [] }] },
              ]),
              [uris[1]]: {
                status: "TRANSIENT_FAILURE",
                recordingUri: uris[1],
                reasonCode: "network_error",
                userMessage: "Timeout",
                fromCache: false,
                retryAfterMs: 0,
                rateLimited: false,
              },
            },
            rateLimited: false,
            retryAfterMs: 0,
            batchRejected: false,
            cacheHits: 0,
            networkFetched: 2,
            cancelled: false,
          };
        }
        assert.fail(`Unexpected extra batch ${scanId} after cancellation`);
      },
      cancel: async (scanId) => {
        cancelledIds.push(scanId);
        return { cancelled: true };
      },
    },
  };

  const partial = await scanPlaylistCredits(api, tracks, { job, batchSize: 2, paceMs: 0 });
  assert.equal(fetchCount, 1);
  assert.equal(partial.cancelled, true);
  assert.equal(partial.coverage.stopReason, "cancelled");
  assert.equal(partial.coverage.resolvedWithRoles, 1);
  assert.equal(partial.coverage.failedOrUnsupported, 1);
  assert.equal(partial.coverage.unscanned, 2);
  assert.deepEqual(partial.coverage.retryableUris, [uris[1]]);

  // Continue next unscanned pass reusing partial.resultsByUri (should ONLY request [uris[2], uris[3]])
  const nextRequests = [];
  const resumeApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 2 }),
      fetchBatch: async ({ uris: batchUris }) => {
        nextRequests.push(batchUris);
        const byUri = {};
        for (const u of batchUris) {
          byUri[u] = loadedCredits(u, [
            { title: "Producer", contributors: [{ name: "Prod Next", artistUri: artistUri(21), linkable: true, songwriter: false, subroles: [] }] },
          ]);
        }
        return {
          resultsByUri: byUri,
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: batchUris.length,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };

  const resumed = await scanPlaylistCredits(resumeApi, tracks, {
    previousResultsByUri: partial.resultsByUri,
    previousMeta: partial.coverage,
    maxTracks: 10,
    batchSize: 5,
    paceMs: 0,
  });
  // Unscanned continuation ONLY requests truly unscanned [uris[2], uris[3]]; failed uris[1] waits for Retry failed.
  assert.deepEqual(nextRequests, [[uris[2], uris[3]]]);
  assert.equal(resumed.coverage.resolvedWithRoles, 3);
  assert.equal(resumed.coverage.failedOrUnsupported, 1);
  assert.equal(resumed.coverage.unscanned, 0);
  assert.deepEqual(resumed.coverage.retryableUris, [uris[1]]);

  // Explicit Retry failed targets ONLY retryable failed [uris[1]] without re-requesting resolved tracks.
  const retryRequests = [];
  const retryApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 2 }),
      fetchBatch: async ({ uris: batchUris }) => {
        retryRequests.push(batchUris);
        return {
          resultsByUri: Object.fromEntries(
            batchUris.map((u) => [
              u,
              loadedCredits(u, [
                { title: "Producer", contributors: [{ name: "Prod Retried", artistUri: artistUri(22), linkable: true, songwriter: false, subroles: [] }] },
              ]),
            ]),
          ),
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: batchUris.length,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };
  const retried = await scanPlaylistCredits(retryApi, tracks, {
    previousResultsByUri: resumed.resultsByUri,
    previousMeta: resumed.coverage,
    targetUris: resumed.coverage.retryableUris,
    maxTracks: 10,
    batchSize: 5,
    paceMs: 0,
  });
  assert.deepEqual(retryRequests, [[uris[1]]]);
  assert.equal(retried.coverage.resolvedWithRoles, 4);
  assert.equal(retried.coverage.failedOrUnsupported, 0);
  assert.equal(retried.coverage.unscanned, 0);
  assert.equal(retried.coverage.isIncomplete, false);
});

test("Item 26: 429 rate-limit stops scanning, batchRejected downgrades to single-track batches, and readCachedPlaylists reads safely", async () => {
  const uris = [trackUri(30), trackUri(31), trackUri(32), trackUri(33)];
  const tracks = uris.map((u, i) => ({ uri: u, title: `Track ${i}` }));

  const batchLog = [];
  let stage = 0;
  const api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 4 }),
      fetchBatch: async ({ uris: chunk }) => {
        batchLog.push(chunk);
        stage++;
        if (stage === 1 && chunk.length > 1) {
          // Server rejects multi-track batch -> triggers automatic downgrade to batchSize=1
          return {
            resultsByUri: Object.fromEntries(chunk.map((u) => [u, { status: "UNSUPPORTED", recordingUri: u, reasonCode: "batch_rejected" }])),
            rateLimited: false,
            retryAfterMs: 0,
            batchRejected: true,
            cacheHits: 0,
            networkFetched: chunk.length,
            cancelled: false,
          };
        }
        const single = chunk[0];
        if (single === uris[1]) {
          // Trigger 429 on second single-track call -> must stop before uris[2] and uris[3]!
          return {
            resultsByUri: {
              [single]: {
                status: "TRANSIENT_FAILURE",
                recordingUri: single,
                reasonCode: "rate_limited",
                userMessage: "429",
                fromCache: false,
                retryAfterMs: 25000,
                rateLimited: true,
              },
            },
            rateLimited: true,
            retryAfterMs: 25000,
            batchRejected: false,
            cacheHits: 0,
            networkFetched: 1,
            cancelled: false,
          };
        }
        return {
          resultsByUri: {
            [single]: loadedCredits(single, [
              { title: "Producer", contributors: [{ name: "Solo Prod", artistUri: artistUri(30), linkable: true, songwriter: false, subroles: [] }] },
            ]),
          },
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: 1,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };

  const res = await scanPlaylistCredits(api, tracks, { batchSize: 4, paceMs: 0 });
  assert.deepEqual(batchLog, [[uris[0], uris[1], uris[2], uris[3]], [uris[0]], [uris[1]]]);
  assert.equal(res.coverage.batchDowngraded, true);
  assert.equal(res.coverage.rateLimited, true);
  assert.equal(res.coverage.stopReason, "rate_limited");
  assert.equal(res.coverage.resolvedWithRoles, 1);
  assert.equal(res.coverage.failedOrUnsupported, 1);
  assert.equal(res.coverage.unscanned, 2);
  assert.match(res.coverage.coverageNotice, /25s cooldown/);

  // Cached playlist index reader annotates snapshot freshness/completeness and ignores malformed items
  const storage = memStorage();
  const nowMs = 1_000_000;
  storage.set("@suite/playlist-index-v1", {
    version: 1,
    updatedAt: nowMs - 60_000, // 1 min old -> fresh
    playlists: [
      { uri: `spotify:playlist:${id(7)}`, name: "My Cached Mix", count: 1, tracks: [{ uri: trackUri(1), title: "A" }] },
      { uri: `spotify:playlist:${id(8)}`, name: "Incomplete Mix", count: 3, tracks: [{ uri: trackUri(1), title: "A" }] },
      { uri: "invalid:uri", name: "Bad", tracks: [] },
    ],
  });
  const cached = readCachedPlaylists(storage, nowMs);
  assert.equal(cached.length, 2);
  assert.equal(cached[0].name, "My Cached Mix");
  assert.equal(cached[0].snapshot, true);
  assert.equal(cached[0].isFresh, true);
  assert.equal(cached[0].isComplete, true);
  assert.equal(cached[1].name, "Incomplete Mix");
  assert.equal(cached[1].isComplete, false);

  // Stale cache (> 15 min) is marked isFresh=false
  const staleCached = readCachedPlaylists(storage, nowMs + 20 * 60 * 1000);
  assert.equal(staleCached[0].isFresh, false);

  // Unsupported host summary stays clean
  const unsupportedCov = summarizeCreditsCoverage(tracks, {}, { stopReason: "credits_api_unavailable" });
  assert.match(unsupportedCov.coverageNotice, /bridge unavailable/i);

  // Unscanned playlist with duplicate local rows stays unscanned with empty notice
  const localRow = "spotify:local:artist:album:track:120";
  const unscannedCov = summarizeCreditsCoverage([
    { uri: trackUri(40), title: "Valid Track" },
    { uri: localRow, title: "Local File" },
    { uri: localRow, title: "Local File Dup" },
  ], {});
  assert.equal(unscannedCov.uniqueTracks, 2);
  assert.equal(unscannedCov.duplicateOccurrences, 1);
  assert.equal(unscannedCov.scannedUnique, 0);
  assert.equal(unscannedCov.failedOrUnsupported, 0);
  assert.equal(unscannedCov.unscanned, unscannedCov.uniqueTracks);
  assert.equal(unscannedCov.coverageNotice, "");

  // Prototype-colliding reason codes like "constructor" accumulate cleanly as 1
  const ctorCov = summarizeCreditsCoverage(
    [{ uri: trackUri(41), title: "Proto Edge" }],
    {
      [trackUri(41)]: {
        status: "UNSUPPORTED",
        recordingUri: trackUri(41),
        reasonCode: "constructor",
      },
    },
  );
  assert.equal(Object.prototype.hasOwnProperty.call(ctorCov.reasonCounts, "constructor"), true);
  assert.equal(ctorCov.reasonCounts.constructor, 1);
});

test("Item 26: 101+ tracks continuation never starves unscanned tracks when first 100 are unsupported or failed", async () => {
  // 105 unique tracks + 2 duplicate occurrences = 107 total rows
  const uniqueUris = Array.from({ length: 105 }, (_, i) => trackUri(1000 + i));
  const tracks = [
    ...uniqueUris.map((u, i) => ({ uri: u, title: `Song ${i + 1}` })),
    { uri: uniqueUris[0], title: "Song 1 dup" },
    { uri: uniqueUris[104], title: "Song 105 dup" },
  ];

  const pass1Requested = [];
  const pass1Api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async ({ uris }) => {
        pass1Requested.push(...uris);
        return {
          resultsByUri: Object.fromEntries(
            uris.map((u, idx) => [
              u,
              idx === 0
                ? {
                    status: "TRANSIENT_FAILURE",
                    recordingUri: u,
                    reasonCode: "http_5xx",
                    userMessage: "Temporary error",
                    fromCache: false,
                    retryAfterMs: 0,
                    rateLimited: false,
                  }
                : {
                    status: "UNSUPPORTED",
                    recordingUri: u,
                    reasonCode: "kind_unavailable",
                    userMessage: "Unavailable",
                    fromCache: false,
                    retryAfterMs: 0,
                    rateLimited: false,
                  },
            ]),
          ),
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: uris.length,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };

  const pass1 = await scanPlaylistCredits(pass1Api, tracks, { maxTracks: 100, batchSize: 20, paceMs: 0 });
  assert.equal(pass1Requested.length, 100);
  assert.equal(pass1.coverage.uniqueTracks, 105);
  assert.equal(pass1.coverage.duplicateOccurrences, 2);
  assert.equal(pass1.coverage.scannedUnique, 100);
  assert.equal(pass1.coverage.failedOrUnsupported, 100);
  assert.equal(pass1.coverage.unscanned, 5);
  assert.equal(pass1.coverage.retryableUris.length, 5); // 1 per 20-track batch

  // Pass 2 ("Scan next unscanned") MUST ONLY scan tracks 101..105 (never re-request 1..100).
  const pass2Requested = [];
  const pass2Api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async ({ uris }) => {
        pass2Requested.push(...uris);
        return {
          resultsByUri: Object.fromEntries(
            uris.map((u) => [
              u,
              loadedCredits(u, [
                { title: "Produced by", contributors: [{ name: "Tail Producer", artistUri: artistUri(500), linkable: true, songwriter: false, subroles: [] }] },
              ]),
            ]),
          ),
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 1,
          networkFetched: uris.length - 1,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };

  const pass2 = await scanPlaylistCredits(pass2Api, tracks, {
    previousResultsByUri: pass1.resultsByUri,
    previousMeta: pass1.coverage,
    maxTracks: 100,
    batchSize: 20,
    paceMs: 0,
  });
  assert.deepEqual(pass2Requested, uniqueUris.slice(100, 105));
  assert.equal(pass2.coverage.unscanned, 0);
  assert.equal(pass2.coverage.resolvedWithRoles, 5);
  assert.equal(pass2.coverage.cacheHits, 1);
  assert.equal(pass2.coverage.networkFetched, 104);
  assert.equal(pass2.coverage.duplicateOccurrences, 2);

  // Pass 3 ("Scan next" when 0 unscanned remain) issues ZERO network calls.
  let extraCalled = false;
  const noopApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async () => {
        extraCalled = true;
        throw new Error("Should not fetch when no unscanned tracks remain");
      },
      cancel: async () => ({ cancelled: false }),
    },
  };
  await scanPlaylistCredits(noopApi, tracks, {
    previousResultsByUri: pass2.resultsByUri,
    previousMeta: pass2.coverage,
    maxTracks: 100,
    batchSize: 20,
    paceMs: 0,
  });
  assert.equal(extraCalled, false);

  // Pass 4 ("Retry failed") targets ONLY the 5 retryable http_5xx tracks, never the 95 kind_unavailable or 5 loaded tracks.
  const retryRequested = [];
  const retryApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async ({ uris }) => {
        retryRequested.push(...uris);
        return {
          resultsByUri: Object.fromEntries(
            uris.map((u) => [
              u,
              loadedCredits(u, [
                { title: "Written by", contributors: [{ name: "Retry Writer", artistUri: artistUri(501), linkable: true, songwriter: true, subroles: [] }] },
              ]),
            ]),
          ),
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: uris.length,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };
  const pass4 = await scanPlaylistCredits(retryApi, tracks, {
    previousResultsByUri: pass2.resultsByUri,
    previousMeta: pass2.coverage,
    targetUris: pass2.coverage.retryableUris,
    maxTracks: 100,
    batchSize: 20,
    paceMs: 0,
  });
  assert.deepEqual(retryRequested, pass2.coverage.retryableUris);
  assert.equal(pass4.coverage.resolvedWithRoles, 10);
  assert.equal(pass4.coverage.failedOrUnsupported, 95);
  assert.equal(pass4.coverage.retryableUris.length, 0);
});

test("Item 26: JS boundary rejects mismatched recordingUri, malformed payloads, and unrequested keys across normal, cached, cancelled, and partial responses", async () => {
  const tA = trackUri(70);
  const tB = trackUri(71);
  const tC = trackUri(72);
  const tUnrequested = trackUri(73);
  const tracks = [
    { uri: tA, title: "Track A" },
    { uri: tB, title: "Track B" },
    { uri: tC, title: "Track C" },
  ];

  // Normal response: tA carries tB's recordingUri (cross-attribution!), tB has malformed LOADED
  // without roleGroups, tC is valid, and an unrequested tUnrequested key is injected.
  const normalApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 10 }),
      fetchBatch: async () => ({
        resultsByUri: {
          [tA]: loadedCredits(tB, [
            { title: "Produced by", contributors: [{ name: "Wrong Track Producer", artistUri: artistUri(701), linkable: true, songwriter: false, subroles: [] }] },
          ]),
          [tB]: {
            status: "LOADED",
            recordingUri: tB,
            reasonCode: "ok",
            userMessage: "",
            fromCache: false,
            retryAfterMs: 0,
            rateLimited: false,
            data: null, // malformed LOADED
          },
          [tC]: loadedCredits(tC, [
            { title: "Produced by", contributors: [{ name: "Legit Producer", artistUri: artistUri(702), linkable: true, songwriter: false, subroles: [] }] },
          ]),
          [tUnrequested]: loadedCredits(tUnrequested, [
            { title: "Produced by", contributors: [{ name: "Unrequested Ghost", artistUri: artistUri(703), linkable: true, songwriter: false, subroles: [] }] },
          ]),
        },
        rateLimited: false,
        retryAfterMs: 0,
        batchRejected: false,
        cacheHits: 0,
        networkFetched: 3,
        cancelled: false,
      }),
      cancel: async () => ({ cancelled: false }),
    },
  };

  const scanned = await scanPlaylistCredits(normalApi, tracks, { batchSize: 10, paceMs: 0 });
  assert.equal(Object.prototype.hasOwnProperty.call(scanned.resultsByUri, tUnrequested), false);
  assert.equal(scanned.resultsByUri[tA].status, "UNSUPPORTED");
  assert.equal(scanned.resultsByUri[tA].reasonCode, "attribution_mismatch");
  assert.equal(scanned.resultsByUri[tB].status, "UNSUPPORTED");
  assert.equal(scanned.resultsByUri[tB].reasonCode, "malformed_response");
  assert.equal(scanned.coverage.resolvedWithRoles, 1);
  assert.equal(scanned.coverage.confirmedEmpty, 0);
  assert.equal(scanned.coverage.failedOrUnsupported, 2);
  assert.equal(scanned.coverage.reasonCounts.attribution_mismatch, 1);
  assert.equal(scanned.coverage.reasonCounts.malformed_response, 1);

  const index = buildContributorIndex(tracks, scanned.resultsByUri, "all");
  assert.deepEqual(index.map((c) => c.name), ["Legit Producer"]);

  const filteredWrong = filterTracksByCredits(tracks, scanned.resultsByUri, {
    roleScope: "all",
    query: "Wrong Track Producer",
  });
  assert.equal(filteredWrong.length, 0);

  // Direct defense-in-depth: even if resultsByUri is directly tampered with outside scanPlaylistCredits,
  // summarizeCreditsCoverage, buildContributorIndex, and filterTracksByCredits still reject tA.
  const tampered = {
    [tA]: {
      status: "CONFIRMED_EMPTY",
      recordingUri: tB,
      reasonCode: "empty",
    },
  };
  const tamperedCov = summarizeCreditsCoverage([{ uri: tA, title: "A" }], tampered);
  assert.equal(tamperedCov.confirmedEmpty, 0);
  assert.equal(tamperedCov.failedOrUnsupported, 1);
  assert.equal(tamperedCov.reasonCounts.attribution_mismatch, 1);
  assert.deepEqual(buildContributorIndex([{ uri: tA, title: "A" }], {
    [tA]: loadedCredits(tB, [
      { title: "Produced by", contributors: [{ name: "Tampered Prod", artistUri: artistUri(704), linkable: true, songwriter: false, subroles: [] }] },
    ]),
  }, "all"), []);

  // Cancelled response with a cached item whose recordingUri is mismatched MUST NOT be ingested.
  const cancelMismatchApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 10 }),
      fetchBatch: async () => ({
        resultsByUri: {
          [tA]: {
            ...loadedCredits(tB, [
              { title: "Produced by", contributors: [{ name: "Bad Cached", artistUri: artistUri(705), linkable: true, songwriter: false, subroles: [] }] },
            ]),
            fromCache: true,
          },
          [tC]: {
            ...loadedCredits(tC, [
              { title: "Produced by", contributors: [{ name: "Good Cached", artistUri: artistUri(706), linkable: true, songwriter: false, subroles: [] }] },
            ]),
            fromCache: true,
          },
        },
        rateLimited: false,
        retryAfterMs: 0,
        batchRejected: false,
        cacheHits: 1,
        networkFetched: 0,
        cancelled: true,
      }),
      cancel: async () => ({ cancelled: true }),
    },
  };
  const cancelRes = await scanPlaylistCredits(cancelMismatchApi, tracks, { batchSize: 10, paceMs: 0 });
  assert.equal(cancelRes.resultsByUri[tA], undefined);
  assert.equal(cancelRes.resultsByUri[tC].status, "LOADED");
  assert.equal(cancelRes.coverage.resolvedWithRoles, 1);
  assert.equal(cancelRes.coverage.unscanned, 2);
});

test("Item 26: 429 strictly takes precedence over batchRejected downgrade and auth failures while preserving validly attributed mixed results", async () => {
  const uris = [trackUri(80), trackUri(81), trackUri(82), trackUri(83)];
  const tracks = uris.map((u, i) => ({ uri: u, title: `Mixed ${i}` }));

  let calls = 0;
  const api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 2 }),
      fetchBatch: async () => {
        calls += 1;
        return {
          resultsByUri: {
            [uris[0]]: loadedCredits(uris[0], [
              { title: "Produced by", contributors: [{ name: "Kept Producer", artistUri: artistUri(801), linkable: true, songwriter: false, subroles: [] }] },
            ]),
            [uris[1]]: {
              status: "TRANSIENT_FAILURE",
              recordingUri: uris[1],
              reasonCode: "http_401",
              userMessage: "Auth error",
              fromCache: false,
              retryAfterMs: 40000,
              rateLimited: true,
            },
          },
          rateLimited: true,
          retryAfterMs: 40000,
          batchRejected: true, // MUST NOT trigger downgrade when rateLimited=true
          cacheHits: 0,
          networkFetched: 2,
          cancelled: false,
        };
      },
      cancel: async () => ({ cancelled: false }),
    },
  };

  const res = await scanPlaylistCredits(api, tracks, { batchSize: 2, paceMs: 0 });
  assert.equal(calls, 1, "Must stop immediately without issuing a batchRejected single-track retry");
  assert.equal(res.coverage.stopReason, "rate_limited");
  assert.equal(res.coverage.rateLimited, true);
  assert.equal(res.coverage.retryAfterMs, 40000);
  assert.equal(res.coverage.batchDowngraded, false);
  assert.equal(res.coverage.resolvedWithRoles, 1);
  assert.equal(res.coverage.failedOrUnsupported, 1);
  assert.equal(res.coverage.unscanned, 2);
  assert.equal(res.resultsByUri[uris[0]].status, "LOADED");
});

test("Item 26: complete JS credits response schema rejects malformed nested payloads and contradictory statuses while preserving valid artist-only and producer/writer credits", async () => {
  const tNullGroup = trackUri(90);
  const tEmptyGroups = trackUri(91);
  const tContradictoryEmpty = trackUri(92);
  const tBadArtistUri = trackUri(93);
  const tContradictoryLinkable = trackUri(94);
  const tBadSubroles = trackUri(95);
  const tNonCanonicalUri = trackUri(96);
  const tArtistOnly = trackUri(97);
  const tValidProducerWriter = trackUri(98);

  const tracks = [
    tNullGroup,
    tEmptyGroups,
    tContradictoryEmpty,
    tBadArtistUri,
    tContradictoryLinkable,
    tBadSubroles,
    tNonCanonicalUri,
    tArtistOnly,
    tValidProducerWriter,
  ].map((uri, idx) => ({ uri, title: `Schema Case ${idx}` }));

  const responsePayloads = {
    // 1. Codex reproduction: LOADED with roleGroups: [null]
    [tNullGroup]: {
      status: "LOADED",
      recordingUri: tNullGroup,
      reasonCode: "ok",
      userMessage: "",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: { providerKind: "songdna_credits", sources: [], roleGroups: [null] },
    },
    // 2. Codex reproduction: LOADED with roleGroups: []
    [tEmptyGroups]: {
      status: "LOADED",
      recordingUri: tEmptyGroups,
      reasonCode: "ok",
      userMessage: "",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: { providerKind: "songdna_credits", sources: [], roleGroups: [] },
    },
    // 3. Codex reproduction: CONFIRMED_EMPTY with populated contributors
    [tContradictoryEmpty]: {
      status: "CONFIRMED_EMPTY",
      recordingUri: tContradictoryEmpty,
      reasonCode: "empty",
      userMessage: "No credits",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: {
        providerKind: "songdna_credits",
        sources: ["Label"],
        roleGroups: [
          {
            title: "Produced by",
            contributors: [{ name: "Ghost Producer", artistUri: artistUri(901), linkable: true, songwriter: false, subroles: [] }],
          },
        ],
      },
    },
    // 4. Malformed nested artistUri (track URI instead of artist URI)
    [tBadArtistUri]: {
      status: "LOADED",
      recordingUri: tBadArtistUri,
      reasonCode: "ok",
      userMessage: "",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: {
        providerKind: "songdna_credits",
        sources: [],
        roleGroups: [
          {
            title: "Produced by",
            contributors: [{ name: "Bad Uri Prod", artistUri: trackUri(1), linkable: true, songwriter: false, subroles: [] }],
          },
        ],
      },
    },
    // 5. Contradictory linkable=true with empty artistUri=""
    [tContradictoryLinkable]: {
      status: "LOADED",
      recordingUri: tContradictoryLinkable,
      reasonCode: "ok",
      userMessage: "",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: {
        providerKind: "songdna_credits",
        sources: [],
        roleGroups: [
          {
            title: "Produced by",
            contributors: [{ name: "Broken Link Prod", artistUri: "", linkable: true, songwriter: false, subroles: [] }],
          },
        ],
      },
    },
    // 6. Malformed subroles array containing non-string / blank entry
    [tBadSubroles]: {
      status: "LOADED",
      recordingUri: tBadSubroles,
      reasonCode: "ok",
      userMessage: "",
      fromCache: false,
      retryAfterMs: 0,
      rateLimited: false,
      data: {
        providerKind: "songdna_credits",
        sources: [],
        roleGroups: [
          {
            title: "Produced by",
            contributors: [{ name: "Bad Subrole Prod", artistUri: "", linkable: false, songwriter: false, subroles: ["Producer", "   "] }],
          },
        ],
      },
    },
    // 7. Non-canonical recordingUri with surrounding whitespace
    [tNonCanonicalUri]: {
      ...loadedCredits(tNonCanonicalUri, [
        {
          title: "Produced by",
          contributors: [{ name: "Padded Uri Prod", artistUri: "", linkable: false, songwriter: false, subroles: [] }],
        },
      ]),
      recordingUri: ` ${tNonCanonicalUri} `,
    },
    // 8. Legitimate artist-only credits -> resolved_without_producer_writer
    [tArtistOnly]: loadedCredits(tArtistOnly, [
      {
        title: "Artist",
        contributors: [{ name: "Solo Artist", artistUri: artistUri(902), linkable: true, songwriter: false, subroles: ["Vocals"] }],
      },
    ]),
    // 9. Legitimate populated producer/writer credits -> resolved_with_roles
    [tValidProducerWriter]: loadedCredits(tValidProducerWriter, [
      {
        title: "Produced by",
        contributors: [{ name: "Valid Producer", artistUri: artistUri(903), linkable: true, songwriter: false, subroles: ["Executive Producer"] }],
      },
      {
        title: "Performed by",
        contributors: [{ name: "Valid Writer", artistUri: "", linkable: false, songwriter: true, subroles: ["Guitar"] }],
      },
    ]),
  };

  const api = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async () => ({
        resultsByUri: responsePayloads,
        rateLimited: false,
        retryAfterMs: 0,
        batchRejected: false,
        cacheHits: 0,
        networkFetched: tracks.length,
        cancelled: false,
      }),
      cancel: async () => ({ cancelled: false }),
    },
  };

  const scanned = await scanPlaylistCredits(api, tracks, { batchSize: 20, paceMs: 0 });

  for (const malformedUri of [
    tNullGroup,
    tEmptyGroups,
    tContradictoryEmpty,
    tBadArtistUri,
    tContradictoryLinkable,
    tBadSubroles,
  ]) {
    assert.equal(scanned.resultsByUri[malformedUri].status, "UNSUPPORTED");
    assert.equal(scanned.resultsByUri[malformedUri].reasonCode, "malformed_response");
  }
  assert.equal(scanned.resultsByUri[tNonCanonicalUri].status, "UNSUPPORTED");
  assert.equal(scanned.resultsByUri[tNonCanonicalUri].reasonCode, "attribution_mismatch");

  assert.equal(scanned.coverage.resolvedWithRoles, 1);
  assert.equal(scanned.coverage.resolvedWithoutProducerWriter, 1);
  assert.equal(scanned.coverage.confirmedEmpty, 0);
  assert.equal(scanned.coverage.failedOrUnsupported, 7);
  assert.equal(scanned.coverage.reasonCounts.malformed_response, 6);
  assert.equal(scanned.coverage.reasonCounts.attribution_mismatch, 1);

  // Contributor index MUST ONLY include legitimate contributors (never Ghost Producer or broken entries).
  const allIndex = buildContributorIndex(tracks, scanned.resultsByUri, "all");
  assert.deepEqual(
    allIndex.map((c) => c.name).sort(),
    ["Solo Artist", "Valid Producer", "Valid Writer"],
  );

  const pwFiltered = filterTracksByCredits(tracks, scanned.resultsByUri, {
    roleScope: "producers_writers",
    query: "Valid",
  });
  assert.deepEqual(pwFiltered.map((t) => t.uri), [tValidProducerWriter]);

  // Also verify cancelled cached responses and previousResultsByUri reject malformed payloads consistently.
  const cancelledMalformedApi = {
    Credits: {
      capabilities: async () => ({ version: 1, maxBatchSize: 20, defaultBatchSize: 20 }),
      fetchBatch: async () => ({
        resultsByUri: {
          [tNullGroup]: { ...responsePayloads[tNullGroup], fromCache: true },
          [tEmptyGroups]: { ...responsePayloads[tEmptyGroups], fromCache: true },
          [tContradictoryEmpty]: { ...responsePayloads[tContradictoryEmpty], fromCache: true },
        },
        rateLimited: false,
        retryAfterMs: 0,
        batchRejected: false,
        cacheHits: 3,
        networkFetched: 0,
        cancelled: true,
      }),
      cancel: async () => ({ cancelled: true }),
    },
  };
  const cancelRes = await scanPlaylistCredits(
    cancelledMalformedApi,
    tracks.slice(0, 3),
    {
      previousResultsByUri: {
        [tNullGroup]: responsePayloads[tNullGroup],
      },
      batchSize: 10,
      paceMs: 0,
    },
  );
  assert.equal(cancelRes.resultsByUri[tNullGroup].status, "UNSUPPORTED");
  assert.equal(cancelRes.resultsByUri[tNullGroup].reasonCode, "malformed_response");
  assert.equal(cancelRes.resultsByUri[tEmptyGroups], undefined);
  assert.equal(cancelRes.resultsByUri[tContradictoryEmpty], undefined);
  assert.equal(cancelRes.coverage.resolvedWithRoles, 0);
  assert.equal(cancelRes.coverage.resolvedWithoutProducerWriter, 0);
  assert.equal(cancelRes.coverage.confirmedEmpty, 0);
});
