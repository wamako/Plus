import test from "node:test";
import assert from "node:assert/strict";
import { ListeningTracker } from "../shared/stats.mjs";
import {
  LISTENING_HISTORY_KEY,
  buildLocalRecap,
  exportRecapJson,
  exportRecapCsv,
  deleteLocalHistory,
} from "../shared/stats-recap.mjs";
import {
  LISTENBRAINZ_QUEUE_KEY,
  LISTENBRAINZ_IMPORT_SOURCE,
  MAX_PENDING_LISTENS,
  MAX_BATCH_SIZE,
  MAX_IMPORT_BYTES,
  isQualifiedScrobbleEvent,
  buildListenPayloadItem,
  buildSubmissionPayload,
  ListenBrainzSync,
  previewListenBrainzImport,
  mergeImportedListens,
} from "../shared/service-sync.mjs";

function makeMemoryStorage() {
  const map = new Map();
  return {
    get(key) {
      return map.has(key) ? structuredClone(map.get(key)) : null;
    },
    set(key, value) {
      map.set(key, structuredClone(value));
    },
    remove(key) {
      map.delete(key);
    },
    raw: map,
  };
}

function makeFakeBridge({ available = true, hasToken = false, accountKey = "acct111122223333" } = {}) {
  const state = {
    available,
    hasToken,
    accountKey,
    savedTokens: [],
    clearedCount: 0,
    submissions: [],
    nextResult: null,
  };
  return {
    state,
    getStatus() {
      return { available: state.available, hasToken: state.hasToken, accountKey: state.accountKey };
    },
    saveToken(rawToken) {
      state.savedTokens.push(rawToken);
      state.hasToken = true;
      return this.getStatus();
    },
    clearToken() {
      state.clearedCount++;
      state.hasToken = false;
      return this.getStatus();
    },
    submit(requestId, payload) {
      state.submissions.push({ requestId, payload });
      if (typeof state.nextResult === "function") {
        state.lastResult = state.nextResult(requestId, payload);
      }
    },
    getSubmitResult() {
      return state.lastResult || null;
    },
  };
}

function makeEvent({
  id = "evt-1",
  uri = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
  title = "Starlight",
  artist = "Muse",
  album = "Black Holes and Revelations",
  startedAt = Date.UTC(2026, 6, 15, 20, 0, 0),
  durationMs = 240_000,
  listenedMs = 180_000,
  play = true,
  source = undefined,
  skipped = false,
} = {}) {
  return {
    id,
    occurrenceId: id,
    uri,
    title,
    artist,
    album,
    image: "",
    startedAt,
    lastSampleAt: startedAt + listenedMs,
    startPositionMs: 0,
    endPositionMs: listenedMs,
    durationMs,
    listenedMs,
    play,
    ...(source ? { source } : {}),
    ...(skipped ? { skipped } : {}),
  };
}

// =========================================================================
// Phase 7 Item 30 — Local Stats Recaps & Taste Summary
// =========================================================================

test("Item 30: windowed recaps, streaks, peak hour, rediscoveries, and optional taste summary", () => {
  const nowMs = Date.UTC(2026, 6, 20, 18, 0, 0);
  const DAY = 86400000;
  const events = [
    // Old play 60 days ago (used to trigger rediscovery in week/month windows)
    makeEvent({
      id: "old-1",
      uri: "spotify:track:1111111111111111111111",
      title: "Old Favorite",
      artist: "Retro Band",
      startedAt: nowMs - 60 * DAY,
      listenedMs: 200_000,
      play: true,
    }),
    // Play 40 days ago (inside year/all, outside month/week)
    makeEvent({
      id: "yr-1",
      uri: "spotify:track:2222222222222222222222",
      title: "Season Track",
      artist: "Season Artist",
      startedAt: nowMs - 40 * DAY,
      listenedMs: 180_000,
      play: true,
    }),
    // 3-day consecutive streak ending today (days -2, -1, 0), peak at UTC hour 21
    makeEvent({
      id: "d-2",
      uri: "spotify:track:3333333333333333333333",
      title: "Night Drive",
      artist: "Synth Wave",
      startedAt: Date.UTC(2026, 6, 18, 21, 15, 0),
      listenedMs: 210_000,
      play: true,
    }),
    makeEvent({
      id: "d-1",
      uri: "spotify:track:3333333333333333333333",
      title: "Night Drive",
      artist: "Synth Wave",
      startedAt: Date.UTC(2026, 6, 19, 21, 30, 0),
      listenedMs: 210_000,
      play: true,
    }),
    makeEvent({
      id: "d-0-a",
      uri: "spotify:track:1111111111111111111111",
      title: "Old Favorite",
      artist: "Retro Band",
      startedAt: Date.UTC(2026, 6, 20, 14, 0, 0),
      listenedMs: 190_000,
      play: true,
    }),
    // Unqualified skip (should not increment totalPlays)
    makeEvent({
      id: "d-0-skip",
      uri: "spotify:track:4444444444444444444444",
      title: "Skipped Track",
      artist: "Other",
      startedAt: Date.UTC(2026, 6, 20, 14, 5, 0),
      listenedMs: 5_000,
      play: false,
    }),
  ];

  const weekNoFeatures = buildLocalRecap(events, { window: "week", nowMs, utc: true });
  assert.equal(weekNoFeatures.window, "week");
  assert.equal(weekNoFeatures.totalPlays, 3);
  assert.equal(weekNoFeatures.totalSessions, 4);
  assert.equal(weekNoFeatures.uniqueTracks, 2);
  assert.equal(weekNoFeatures.uniqueArtists, 2);
  assert.equal(weekNoFeatures.activeDays, 3);
  assert.equal(weekNoFeatures.streaks.currentDays, 3);
  assert.equal(weekNoFeatures.streaks.longestDays, 3);
  assert.equal(weekNoFeatures.peakHour.hour, 21);
  assert.equal(weekNoFeatures.topTracks[0].title, "Night Drive");
  assert.equal(weekNoFeatures.topTracks[0].plays, 2);
  assert.equal(weekNoFeatures.rediscoveries.length, 1);
  assert.equal(weekNoFeatures.rediscoveries[0].title, "Old Favorite");
  assert.ok(weekNoFeatures.rediscoveries[0].gapDays >= 59);
  assert.equal(weekNoFeatures.tasteSummary, null);

  // Window comparison: year includes all 5 qualified plays
  const yearRecap = buildLocalRecap(events, { window: "year", nowMs, utc: true });
  assert.equal(yearRecap.totalPlays, 5);
  const allRecap = buildLocalRecap(events, { window: "all", nowMs, utc: true });
  assert.equal(allRecap.totalPlays, 5);

  // With cached @suite/audio-features-v1
  const audioFeaturesCache = {
    entries: {
      "3333333333333333333333": { tempo: 128, energy: 0.82, valence: 0.74 },
      "spotify:track:1111111111111111111111": { value: { bpm: 98, energy: 0.62, valence: 0.54 } },
    },
  };
  const weekWithTaste = buildLocalRecap(events, {
    window: "week",
    nowMs,
    audioFeatures: audioFeaturesCache,
    utc: true,
  });
  assert.ok(weekWithTaste.tasteSummary);
  assert.equal(weekWithTaste.tasteSummary.matchedPlays, 3);
  assert.equal(weekWithTaste.tasteSummary.matchedTracks, 2);
  assert.equal(weekWithTaste.tasteSummary.avgBpm, 118);
  assert.equal(weekWithTaste.tasteSummary.moodLabel, "High-energy & upbeat");

  // Regression: null energy/valence must remain null (never coerced via Number(null) === 0),
  // and expired/miss AudioFeaturesCache entries must be ignored.
  const partialAndExpiredCache = {
    "3333333333333333333333": {
      value: { tempo: 140, energy: null, valence: null },
      miss: false,
      until: nowMs + 60_000,
    },
    "1111111111111111111111": {
      value: { tempo: 90, energy: 0.9, valence: 0.9 },
      miss: false,
      until: nowMs - 1, // expired TTL
    },
    "2222222222222222222222": {
      value: null,
      miss: true,
      until: nowMs + 60_000,
    },
  };
  const partialTaste = buildLocalRecap(events, {
    window: "week",
    nowMs,
    audioFeatures: partialAndExpiredCache,
    utc: true,
  });
  assert.ok(partialTaste.tasteSummary);
  assert.equal(partialTaste.tasteSummary.matchedPlays, 2); // Only non-expired 3333... matched
  assert.equal(partialTaste.tasteSummary.avgBpm, 140);
  assert.equal(partialTaste.tasteSummary.avgEnergy, null);
  assert.equal(partialTaste.tasteSummary.avgValence, null);
  assert.equal(partialTaste.tasteSummary.moodLabel, "Tempo-driven");
});

test("Item 30: deterministic JSON/CSV export redacts tokens and delete requires explicit confirmation", () => {
  const nowMs = Date.UTC(2026, 6, 20, 12, 0, 0);
  const recap = buildLocalRecap(
    [
      makeEvent({
        id: "e1",
        title: "Track Token secret123456",
        artist: "Artist A",
        startedAt: nowMs - 3600_000,
      }),
      makeEvent({
        id: "e2",
        uri: "spotify:track:5555555555555555555555",
        title: "Token Gesture",
        artist: "Bearer Bonds",
        startedAt: nowMs - 1800_000,
      }),
    ],
    { window: "month", nowMs, utc: true },
  );
  // Inject synthetic sensitive fields to verify export stripping
  recap.accountKey = "sensitive-account";
  recap.authToken = "super-secret-token";

  const json1 = exportRecapJson(recap);
  const json2 = exportRecapJson(recap);
  assert.equal(json1, json2);
  assert.ok(!json1.includes("sensitive-account"));
  assert.ok(!json1.includes("super-secret-token"));
  assert.ok(!json1.includes("secret123456"));
  assert.ok(json1.includes("Token Gesture"));
  assert.ok(json1.includes("Bearer Bonds"));

  const csvOut = exportRecapCsv(recap);
  assert.equal(csvOut, exportRecapCsv(recap));
  const csvHeader = csvOut.split(/\r?\n/)[0].replaceAll('"', "");
  assert.equal(csvHeader, "section,rank,title,artist,uri,plays,listenedMs,detail");
  assert.ok(csvOut.includes("summary"));
  assert.ok(csvOut.includes("top_track"));
  assert.ok(!csvOut.includes("secret123456"));

  const storage = makeMemoryStorage();
  const tracker = new ListeningTracker({ events: [makeEvent({ id: "del-1", startedAt: nowMs })] });
  storage.set(LISTENING_HISTORY_KEY, tracker.snapshot());
  let synced = null;
  const statsBridge = { syncFromEvents(ev) { synced = ev; } };

  assert.throws(() => deleteLocalHistory(storage, { tracker, statsBridge }), /Explicit confirmation/);
  assert.equal(tracker.data.events.length, 1);

  const deleted = deleteLocalHistory(storage, { confirmed: true, tracker, statsBridge, nowMs });
  assert.equal(deleted.deleted, true);
  assert.equal(deleted.deletedEvents, 1);
  assert.equal(tracker.data.events.length, 0);
  assert.equal(storage.get(LISTENING_HISTORY_KEY), null);
  assert.deepEqual(synced, []);
});

// =========================================================================
// Phase 7 Item 31 — Opt-In ListenBrainz Scrobbling & Queue
// =========================================================================

test("Item 31: qualification rules, payload Unix seconds, single vs chunked import (<=50)", async () => {
  // Qualification checks
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ durationMs: 200_000, listenedMs: 100_000 })), true); // 50%
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ durationMs: 600_000, listenedMs: 240_000 })), true); // >= 4 min
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ durationMs: 200_000, listenedMs: 90_000 })), false); // < 50%
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ uri: "spotify:episode:12345" })), false);
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ uri: "spotify:ad:12345" })), false);
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ uri: "spotify:local:a:b:c:10" })), false);
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ skipped: true })), false);
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ durationMs: 40_000, listenedMs: 21_000, play: false })), false);
  assert.equal(isQualifiedScrobbleEvent({ ...makeEvent(), isAd: true }), false);
  assert.equal(isQualifiedScrobbleEvent(makeEvent({ source: LISTENBRAINZ_IMPORT_SOURCE })), false);

  // Payload accuracy
  const item = buildListenPayloadItem(
    makeEvent({
      uri: "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
      startedAt: 1700000123999,
      durationMs: 213456,
    }),
  );
  assert.equal(item.listened_at, 1700000123); // Unix seconds!
  assert.equal(item.track_metadata.additional_info.submission_client, "SpotifyPlus");
  assert.equal(item.track_metadata.additional_info.spotify_id, "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT");
  assert.equal(item.track_metadata.additional_info.duration_ms, 213456);

  assert.equal(buildSubmissionPayload([item]).listen_type, "single");
  assert.equal(buildSubmissionPayload([item, item]).listen_type, "import");

  // Strictly opt-in by default (zero calls when disabled)
  const storage = makeMemoryStorage();
  const bridge = makeFakeBridge({ available: true, hasToken: true });
  const sentPayloads = [];
  const sync = new ListenBrainzSync({
    storage,
    bridge,
    submitter: async (payload) => {
      sentPayloads.push(payload);
      return { status: "ok", httpStatus: 200, retryAfterMs: 0 };
    },
  });
  assert.equal(sync.isEnabled(), false);
  const disabledEnqueue = sync.enqueueQualifiedEvents([makeEvent({ id: "disabled-1" })]);
  assert.equal(disabledEnqueue.enqueued, 0);
  assert.equal(disabledEnqueue.skippedDisabled, true);
  const disabledFlush = await sync.flushListens();
  assert.equal(disabledFlush.skipped, true);
  assert.equal(sentPayloads.length, 0);

  // Enable and enqueue 101 unique listens -> 50 (import) + 50 (import) + 1 (single)
  sync.setEnabled(true);
  const events101 = Array.from({ length: 101 }, (_, i) =>
    makeEvent({
      id: `batch-${i}`,
      title: `Track ${i}`,
      startedAt: 1700000000000 + i * 300_000,
    }),
  );
  const enq1 = sync.enqueueQualifiedEvents(events101);
  assert.equal(enq1.enqueued, 101);
  // Repeating save() tick with same event IDs must NOT double-enqueue
  const enq2 = sync.enqueueQualifiedEvents(events101);
  assert.equal(enq2.enqueued, 0);

  const flushRes = await sync.flushListens();
  assert.equal(flushRes.ok, true);
  assert.equal(flushRes.sent, 101);
  assert.equal(sentPayloads.length, 3);
  assert.equal(sentPayloads[0].listen_type, "import");
  assert.equal(sentPayloads[0].payload.length, MAX_BATCH_SIZE);
  assert.equal(sentPayloads[1].listen_type, "import");
  assert.equal(sentPayloads[1].payload.length, MAX_BATCH_SIZE);
  assert.equal(sentPayloads[2].listen_type, "single");
  assert.equal(sentPayloads[2].payload.length, 1);
  assert.equal(sync.getQueueCounts().pending, 0);
  assert.equal(sync.getQueueCounts().sent, 101);
});

test("Item 31: 500-entry queue bound and account scoping", () => {
  const storage = makeMemoryStorage();
  const bridgeA = makeFakeBridge({ available: true, hasToken: true, accountKey: "aaaa111122223333" });
  const syncA = new ListenBrainzSync({ storage, bridge: bridgeA });
  syncA.setEnabled(true);

  const events520 = Array.from({ length: 520 }, (_, i) =>
    makeEvent({ id: `q-${i}`, title: `Song ${i}`, startedAt: 1700000000000 + i * 60_000 }),
  );
  const res = syncA.enqueueQualifiedEvents(events520);
  assert.equal(res.enqueued, 520);
  assert.equal(res.dropped, 20);
  assert.equal(syncA.getQueueCounts().pending, MAX_PENDING_LISTENS);
  assert.equal(syncA.getQueueCounts().dropped, 20);
  // Oldest 20 (q-0..q-19) were dropped, q-20 is now first pending
  const stateA = syncA.getQueueState();
  assert.equal(stateA.items[0].eventId, "q-20");

  // Separate account B has isolated disabled/empty state
  const bridgeB = makeFakeBridge({ available: true, hasToken: false, accountKey: "bbbb111122223333" });
  const syncB = new ListenBrainzSync({ storage, bridge: bridgeB });
  assert.equal(syncB.isEnabled(), false);
  assert.equal(syncB.getQueueCounts().pending, 0);
});

test("Item 31: 429 cooldown, 5xx backoff, 401 halt/resume, 400 non-retry, timeout unknown", async () => {
  let now = 1_700_000_000_000;
  const clock = () => now;
  const storage = makeMemoryStorage();
  const bridge = makeFakeBridge({ available: true, hasToken: true });
  let nextResponse = { status: "rate_limited", httpStatus: 429, retryAfterMs: 30_000 };
  let calls = 0;

  const sync = new ListenBrainzSync({
    storage,
    bridge,
    clock,
    baseBackoffMs: 5_000,
    submitter: async () => {
      calls++;
      return nextResponse;
    },
  });
  sync.setEnabled(true);
  sync.enqueueQualifiedEvents([makeEvent({ id: "r-1" })]);

  // 429 rate limit -> sets cooldown and blocks flush until cooldown expires
  const r429 = await sync.flushListens();
  assert.equal(r429.reason, "rate_limited");
  assert.equal(calls, 1);
  const blocked = await sync.flushListens();
  assert.equal(blocked.reason, "cooldown");
  assert.equal(calls, 1);

  // Advance past cooldown -> 500 retryable_error triggers exponential backoff
  now += 31_000;
  nextResponse = { status: "retryable_error", httpStatus: 500, retryAfterMs: 0 };
  const r500 = await sync.flushListens();
  assert.equal(r500.reason, "retryable_error");
  assert.equal(calls, 2);
  assert.equal(r500.retryAfterMs, 10_000); // 2nd consecutive failure -> 5s * 2^1 = 10s

  // Advance past backoff -> 401 halts retries until token is updated
  now += 15_000;
  nextResponse = { status: "unauthorized", httpStatus: 401, retryAfterMs: 0 };
  const r401 = await sync.flushListens();
  assert.equal(r401.reason, "unauthorized");
  assert.equal(r401.halted, true);
  assert.equal(calls, 3);

  now += 60_000;
  const stillHalted = await sync.flushListens();
  assert.equal(stillHalted.halted, true);
  assert.equal(calls, 3); // Zero retries while auth-halted

  // Updating token clears halt and allows flush
  const saved = sync.saveToken("new-valid-lb-token-12345678");
  assert.equal(saved.ok, true);
  nextResponse = { status: "ok", httpStatus: 200, retryAfterMs: 0 };
  const resumed = await sync.flushListens();
  assert.equal(resumed.ok, true);
  assert.equal(resumed.sent, 1);
  assert.equal(calls, 4);

  // 400 bad_request -> marks failed without infinite retry
  sync.enqueueQualifiedEvents([makeEvent({ id: "r-400", startedAt: now + 1000 })]);
  nextResponse = { status: "bad_request", httpStatus: 400, retryAfterMs: 0 };
  const r400 = await sync.flushListens();
  assert.equal(r400.reason, "bad_request");
  assert.equal(sync.getQueueCounts().failed, 1);
  assert.equal(sync.getQueueCounts().pending, 0);
  const after400 = await sync.flushListens();
  assert.equal(after400.reason, "empty");
  assert.equal(calls, 5); // Did not retry 400 item

  // Timeout unknown -> marks unknown and never auto-retries
  sync.enqueueQualifiedEvents([makeEvent({ id: "r-unk", startedAt: now + 2000 })]);
  nextResponse = { status: "unknown", httpStatus: 0, retryAfterMs: 0 };
  const rUnk = await sync.flushListens();
  assert.equal(rUnk.reason, "unknown");
  assert.equal(sync.getQueueCounts().unknown, 1);
  assert.equal(sync.getQueueCounts().pending, 0);
  const afterUnk = await sync.flushListens();
  assert.equal(afterUnk.reason, "empty");
  assert.equal(calls, 6); // Did not auto-retry unknown item
});

test("Item 31: async bridge polling, cancellation, import preview/dedup, no echo, export & opt-out", async () => {
  const storage = makeMemoryStorage();
  const bridge = makeFakeBridge({ available: true, hasToken: true });
  let pollCount = 0;
  bridge.submit = (requestId, payload) => {
    bridge.state.submissions.push({ requestId, payload });
    bridge.state.lastResult = { requestId, status: "pending", httpStatus: 0, retryAfterMs: 0 };
    pollCount = 0;
  };
  bridge.getSubmitResult = () => {
    pollCount++;
    const reqId = bridge.state.submissions[bridge.state.submissions.length - 1]?.requestId || "";
    if (pollCount >= 2) {
      return { requestId: reqId, status: "ok", httpStatus: 200, retryAfterMs: 0 };
    }
    return { requestId: reqId, status: "pending", httpStatus: 0, retryAfterMs: 0 };
  };

  const sync = new ListenBrainzSync({ storage, bridge, pollIntervalMs: 5, pollTimeoutMs: 500 });
  sync.setEnabled(true);
  sync.enqueueQualifiedEvents([makeEvent({ id: "poll-1" })]);

  // Cancelled job aborts without sending
  const cancelled = await sync.flushListens({ cancelled: true });
  assert.equal(cancelled.reason, "cancelled");
  assert.equal(bridge.state.submissions.length, 0);

  // Normal flush polls pending -> ok
  const okRes = await sync.flushListens();
  assert.equal(okRes.ok, true);
  assert.equal(okRes.sent, 1);

  // Import preview / dedup (both raw array and { payload: { listens } })
  const existing = [
    makeEvent({
      id: "local-1",
      title: "Starlight",
      artist: "Muse",
      startedAt: 1700001000000,
    }),
  ];
  const exportPayload = JSON.stringify({
    payload: {
      listens: [
        // Duplicate within ±120s (90s offset, different casing)
        {
          listened_at: 1700001090,
          track_metadata: { artist_name: "muse", track_name: "STARLIGHT" },
        },
        // New listen (> 120s away)
        {
          listened_at: 1700005000,
          track_metadata: {
            artist_name: "Radiohead",
            track_name: "Reckoner",
            release_name: "In Rainbows",
            additional_info: {
              spotify_id: "https://open.spotify.com/track/02ppMPbg1GEdHjcD123456",
              duration_ms: 290_000,
            },
          },
        },
        // Raw duplicate inside same import
        {
          listened_at: 1700005030,
          track_metadata: { artist_name: "Radiohead", track_name: "Reckoner" },
        },
      ],
    },
  });
  const preview = previewListenBrainzImport(exportPayload, existing);
  assert.equal(preview.totalParsed, 3);
  assert.equal(preview.duplicateCount, 2);
  assert.equal(preview.toImportCount, 1);
  assert.equal(preview.rowsToImport[0].source, LISTENBRAINZ_IMPORT_SOURCE);

  // Also test raw array format and > 2 MB guard
  const rawArrPreview = previewListenBrainzImport(
    JSON.stringify([
      {
        listened_at: 1700009000,
        track_metadata: {
          artist_name: "Daft Punk",
          track_name: "Veridis Quo",
          additional_info: { spotify_id: "https://open.spotify.com/track/2LD2gT7gwAurzdQD6ORds1", duration_ms: 345000 },
        },
      },
    ]),
    existing,
  );
  assert.equal(rawArrPreview.toImportCount, 1);
  assert.equal(rawArrPreview.rowsToImport[0].uri, "spotify:track:2LD2gT7gwAurzdQD6ORds1");
  assert.throws(() => previewListenBrainzImport(" ".repeat(MAX_IMPORT_BYTES + 10), []), /2 MB/);

  // Merge imported rows into local history and confirm they NEVER re-enqueue for scrobbling
  const merged = mergeImportedListens(existing, rawArrPreview.rowsToImport);
  assert.equal(merged.added, 1);
  const echoAttempt = sync.enqueueQualifiedEvents(merged.events.filter((e) => e.source === LISTENBRAINZ_IMPORT_SOURCE));
  assert.equal(echoAttempt.enqueued, 0);

  // Export queue JSON is redacted (no token), clearQueue resets counts, optOutAndDelete removes all state
  const exportedQueue = sync.exportQueueJson();
  assert.ok(exportedQueue.includes("spotifyplus-listenbrainz-queue-v1"));
  assert.ok(!exportedQueue.includes("tokenValue"));

  sync.clearQueue();
  assert.equal(sync.getQueueCounts().sent, 0);

  const optedOut = sync.optOutAndDelete();
  assert.equal(optedOut.optedOut, true);
  assert.equal(bridge.state.clearedCount, 1);
  assert.equal(sync.isEnabled(), false);
  assert.equal(storage.get(LISTENBRAINZ_QUEUE_KEY), null);

  // Regression: opting in with existingEvents marks pre-opt-in completed plays as seen
  // (so historical plays aren't retroactively dumped), while in-progress plays still scrobble once completed;
  // also verify base64 token support and concurrent flush deduplication.
  const preOptInDone = makeEvent({ id: "pre-done", startedAt: 1700010000000, play: true });
  const inProgress = makeEvent({
    id: "in-prog",
    startedAt: 1700010300000,
    durationMs: 200_000,
    listenedMs: 20_000,
    play: false,
  });
  assert.equal(sync.saveToken("YWJjZGVmZ2hpamtsbW5vcA==").ok, true);
  sync.setEnabled(true, { existingEvents: [preOptInDone, inProgress] });

  // Later tick: inProgress finishes and qualifies; preOptInDone is skipped
  const completedInProg = { ...inProgress, listenedMs: 150_000, play: true };
  const postOptInEnq = sync.enqueueQualifiedEvents([preOptInDone, completedInProg]);
  assert.equal(postOptInEnq.enqueued, 1);
  assert.equal(sync.getQueueState().items[0].eventId, "in-prog");

  // Concurrent flushListens calls share the single in-flight promise (never double-POSTing)
  let submitCalls = 0;
  const mutexSync = new ListenBrainzSync({
    storage,
    bridge,
    submitter: async () => {
      submitCalls++;
      await new Promise((r) => setTimeout(r, 15));
      return { status: "ok", httpStatus: 200, retryAfterMs: 0 };
    },
  });
  const [f1, f2] = await Promise.all([mutexSync.flushListens(), mutexSync.flushListens()]);
  assert.equal(submitCalls, 1);
  assert.equal(f1.sent, 1);
  assert.equal(f2.sent, 1);
});

test("Item 31: queueExistingLocalHistory backfills safely without re-scrobbling sent or imported rows", async () => {
  const storage = makeMemoryStorage();
  const bridge = makeFakeBridge({ available: true, hasToken: true });
  const sentPayloads = [];
  const sync = new ListenBrainzSync({
    storage,
    bridge,
    submitter: async (payload) => {
      sentPayloads.push(payload);
      return { status: "ok", httpStatus: 200, retryAfterMs: 0 };
    },
  });

  const oldPlay1 = makeEvent({ id: "old-1", title: "Old 1", startedAt: 1700000100000, play: true });
  const oldPlay2 = makeEvent({ id: "old-2", title: "Old 2", startedAt: 1700000200000, play: true });
  const skippedPlay = makeEvent({ id: "skip-1", title: "Skip", startedAt: 1700000300000, durationMs: 40_000, listenedMs: 21_000, play: false });
  const importedPlay = makeEvent({
    id: "imp-1",
    title: "Imported",
    startedAt: 1700000400000,
    play: true,
    source: LISTENBRAINZ_IMPORT_SOURCE,
  });
  const history = [oldPlay2, importedPlay, skippedPlay, oldPlay1];

  // Disabled -> skipped
  assert.equal(sync.queueExistingLocalHistory(history).skippedDisabled, true);

  // Opt in with existingEvents -> automatic enqueue ignores pre-opt-in plays
  sync.setEnabled(true, { existingEvents: history });
  assert.equal(sync.enqueueQualifiedEvents(history).enqueued, 0);

  // Explicit backfill queues only qualified, non-imported pre-opt-in plays (old-1, old-2)
  const backfill1 = sync.queueExistingLocalHistory(history);
  assert.equal(backfill1.enqueued, 2);
  assert.equal(backfill1.counts.pending, 2);

  // Repeating backfill does not duplicate already-queued plays
  assert.equal(sync.queueExistingLocalHistory(history).enqueued, 0);

  // Flush marks old-1 & old-2 sent and records sentEventIds
  const flushed = await sync.flushListens();
  assert.equal(flushed.ok, true);
  assert.equal(flushed.sent, 2);
  assert.equal(sentPayloads.length, 1);

  // Even after clearQueue(), sentEventIds prevents re-queuing old-1 / old-2 on backfill
  sync.clearQueue();
  assert.equal(sync.getQueueCounts().sent, 0);
  const newPlay = makeEvent({ id: "new-1", title: "New 1", startedAt: 1700000500000, play: true });
  const backfillAfterClear = sync.queueExistingLocalHistory([...history, newPlay]);
  assert.equal(backfillAfterClear.enqueued, 1);
  assert.equal(sync.getQueueState().items[0].eventId, "new-1");

  // 500-entry queue bound retains the newest 500 plays chronologically
  sync.clearQueue();
  const many = Array.from({ length: 525 }, (_, i) =>
    makeEvent({ id: `bf-${i}`, title: `Backfill ${i}`, startedAt: 1700010000000 + i * 60_000, play: true }),
  );
  // Reverse order input verifies chronological sorting before capping
  const capped = sync.queueExistingLocalHistory([...many].reverse());
  assert.equal(capped.enqueued, 525);
  assert.equal(capped.dropped, 25);
  assert.equal(capped.counts.pending, MAX_PENDING_LISTENS);
  assert.equal(sync.getQueueState().items[0].eventId, "bf-25");
  assert.equal(sync.getQueueState().items[MAX_PENDING_LISTENS - 1].eventId, "bf-524");
});

test("Item 31: autoFlush defaults false, guards disabled/unconfigured/429/401, and resets on opt-out", async () => {
  let now = 1_700_000_000_000;
  const clock = () => now;
  const storage = makeMemoryStorage();
  const bridge = makeFakeBridge({ available: true, hasToken: false });
  let calls = 0;
  let nextResult = { status: "ok", httpStatus: 200, retryAfterMs: 0 };

  const sync = new ListenBrainzSync({
    storage,
    bridge,
    clock,
    submitter: async () => {
      calls++;
      return nextResult;
    },
  });

  // Defaults to false
  assert.equal(sync.isAutoFlushEnabled(), false);
  assert.equal(sync.getQueueState().autoFlush, false);

  // Disabled & autoFlush off -> zero calls
  assert.equal((await sync.maybeAutoFlush()).skipped, true);
  assert.equal(calls, 0);

  // Enable scrobbling, leave autoFlush off -> zero calls
  sync.setEnabled(true);
  sync.enqueueQualifiedEvents([makeEvent({ id: "af-1", startedAt: now })]);
  assert.equal((await sync.maybeAutoFlush()).reason, "auto_flush_disabled");
  assert.equal(calls, 0);

  // Enable autoFlush while token is missing -> zero calls (unconfigured)
  assert.equal(sync.setAutoFlush(true), true);
  assert.equal((await sync.maybeAutoFlush()).reason, "unconfigured");
  assert.equal(calls, 0);

  // Configure token -> maybeAutoFlush submits pending listen
  assert.equal(sync.saveToken("valid-auto-flush-token-1234").ok, true);
  const sent = await sync.maybeAutoFlush();
  assert.equal(sent.ok, true);
  assert.equal(sent.sent, 1);
  assert.equal(calls, 1);

  // Empty queue -> zero calls
  assert.equal((await sync.maybeAutoFlush()).reason, "empty");
  assert.equal(calls, 1);

  // 429 cooldown blocks maybeAutoFlush
  sync.enqueueQualifiedEvents([makeEvent({ id: "af-2", startedAt: now + 60_000 })]);
  nextResult = { status: "rate_limited", httpStatus: 429, retryAfterMs: 30_000 };
  const rl = await sync.maybeAutoFlush();
  assert.equal(rl.reason, "rate_limited");
  assert.equal(calls, 2);
  assert.equal((await sync.maybeAutoFlush()).reason, "cooldown");
  assert.equal(calls, 2);

  // 401 halts maybeAutoFlush until token is updated
  now += 31_000;
  nextResult = { status: "unauthorized", httpStatus: 401, retryAfterMs: 0 };
  const unauth = await sync.maybeAutoFlush();
  assert.equal(unauth.halted, true);
  assert.equal(calls, 3);
  assert.equal((await sync.maybeAutoFlush()).halted, true);
  assert.equal(calls, 3);

  // optOutAndDelete resets autoFlush back to false
  sync.optOutAndDelete();
  assert.equal(sync.isAutoFlushEnabled(), false);
  assert.equal(sync.isEnabled(), false);
});

test("playback and imports retain the newest 25,000 sessions across reloads", () => {
  const events = Array.from({ length: 24999 }, (_, i) => ({ startedAt: i + 1 }));
  const tracker = new ListeningTracker({ events });
  const sample = { isPlaying: true, track: { uri: "spotify:track:a" }, positionMs: 0 };
  tracker.sample(sample, 30000);
  assert.equal(tracker.data.events.length, 25000);
  sample.track = { uri: "spotify:track:b" };
  tracker.sample(sample, 31000);
  assert.equal(tracker.data.events[0].startedAt, 2);
  const merged = mergeImportedListens(tracker.data.events, [
    { artist: "A", title: "Too old", startedAt: 1 },
    { artist: "B", title: "Recent", startedAt: 29000 },
  ]);
  assert.equal(merged.added, 1);
  tracker.data.events = merged.events;
  tracker.sample({ ...sample, positionMs: 2000 }, 33000);
  const restored = new ListeningTracker(JSON.parse(JSON.stringify(tracker.snapshot())));
  assert.equal(restored.data.events.length, 25000);
  assert.equal(restored.data.events[0].startedAt, 3);
  assert.equal(restored.data.events.at(-1).listenedMs, 2000);
});
