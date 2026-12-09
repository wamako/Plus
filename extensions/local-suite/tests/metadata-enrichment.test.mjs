import test from "node:test";
import assert from "node:assert/strict";
import { DataClient } from "../shared/data.mjs";

const uri = n => `spotify:track:${String(n).padStart(22, "0")}`;
const missing = n => ({ uri: uri(n), title: "Track metadata unavailable", artist: "", durationMs: null, metadataUnavailable: true, addedAt: n * 1000, genres: [] });
const found = value => ({ uri: value, statusCode: 200, metadata: { title: `Title ${value.slice(-1)}`, artist: "Batch Artist", album: "Batch Album", durationMs: 180000 } });

function client() {
  return new DataClient({ Platform: { Storage: {} } });
}

test("batch enrichment deduplicates requests and preserves every source row and order", async () => {
  const data = client(), requests = [];
  data.probeExtendedMetadata = async uris => {
    requests.push(uris);
    return { entries: uris.map(found) };
  };
  const rows = [missing(1), missing(2), { ...missing(4), metadataUnavailable: false, durationMs: 210000 }, missing(1), missing(3)];
  const result = await data.enrichMissingMetadata(rows, { batchSize: 2 });
  assert.deepEqual(requests, [[uri(1), uri(2)], [uri(3)]]);
  assert.deepEqual(result.tracks.map(track => track.uri), rows.map(track => track.uri));
  assert.equal(result.requested, 3);
  assert.equal(result.checked, 3);
  assert.equal(result.updated, 4, "duplicate row receives metadata from one URI request");
  assert.equal(result.unavailable, 0);
  assert.deepEqual(result.tracks.map(track => track.durationMs), [180000, 180000, 210000, 180000, 180000]);
  assert.equal(result.tracks[0].addedAt, 1000);
  assert.deepEqual(result.tracks[0].genres, []);
  assert.equal(result.snapshotStatus, "not-applicable");
});

test("recovery observes cancellation after a checkpoint and retains updated preview rows", async () => {
  const data = client(), calls = [];
  data.probeExtendedMetadata = async uris => {
    calls.push(uris);
    return { entries: uris.map(found) };
  };
  const job = { cancelled: false };
  const result = await data.enrichMissingMetadata([missing(1), missing(2), missing(3), missing(4)], {
    batchSize: 2,
    job,
    onUpdate: (_tracks, counts) => { if (counts.updated) job.cancelled = true; },
  });
  assert.deepEqual(calls, [[uri(1), uri(2)]]);
  assert.equal(result.cancelled, true);
  assert.equal(result.updated, 2);
  assert.equal(result.unavailable, 0);
  assert.equal(result.remaining, 2);
  assert.ok(result.tracks.slice(0, 2).every(track => track.durationMs === 180000));
  assert.ok(result.tracks.slice(2).every(track => track.durationMs === null));
});

test("a rate limit stops the current recovery pass without retry or fan-out", async () => {
  const data = client(); let calls = 0;
  data.probeExtendedMetadata = async () => { calls++; throw Object.assign(new Error("rate limited"), { status: 429 }); };
  const result = await data.enrichMissingMetadata([missing(1), missing(2), missing(3)], { batchSize: 2 });
  assert.equal(calls, 1);
  assert.equal(result.updated, 0);
  assert.equal(result.stopReason, "Stopped after HTTP 429.");
  assert.equal(result.unavailable, 0);
  assert.equal(result.remaining, 3);
});

test("metadata recovery validates the requested batch size", async () => {
  const data = client();
  await assert.rejects(data.probeExtendedMetadata(Array.from({ length: 51 }, (_, i) => uri(i + 1)), {}), /1–50/);
});

test("bounded runs skip definitive misses and retry transient item failures", async () => {
  const data = client(), calls = [];
  data.probeExtendedMetadata = async uris => {
    calls.push(uris);
    return { entries: uris.map(uri => ({ uri, statusCode: calls.length === 1 ? 404 : 503 })) };
  };
  const rows = [missing(1), missing(2), missing(3)];
  for (let i = 0; i < 3; i++) {
    const result = await data.enrichMissingMetadata(rows, {maxTracks: 1});
    assert.equal(result.checked, 1);
    assert.equal(result.unavailable, 1);
    assert.equal(result.remaining, i ? 1 : 2);
  }
  assert.deepEqual(calls, [[uri(1)], [uri(2)], [uri(2)]]);
});

test("stop during a request applies and saves the completed batch", async () => {
  const data = client(), job = {}, saved = [];
  data.probeExtendedMetadata = async uris => { job.cancelled = true; return { entries: uris.map(found) }; };
  data.likedSnapshots.mergeMetadata = async (account, patches) => {
    saved.push([account, patches.length]); return {saved: true, status: "saved"};
  };
  const result = await data.enrichMissingMetadata(Array.from({length: 51}, (_, i) => missing(i)), {job, accountKey: "self"});
  assert.deepEqual(saved, [["self", 50]]);
  assert.equal(result.updated, 50);
  assert.equal(result.remaining, 1);
  assert.equal(result.cancelled, true);
});

const vi = n => n >= 128 ? [128 | (n % 128), ...vi(Math.floor(n / 128))] : [n];
const field = (tag, bytes) => [tag * 8 + 2, ...vi(bytes.length), ...bytes];
const string = (tag, value) => field(tag, Buffer.from(value));
const entity = (id, payload) => field(3, [
  ...field(1, [8, ...vi(200)]), ...string(2, uri(id)),
  ...field(3, [...string(1, "type.googleapis.com/spotify.metadata.Track"), ...field(2, payload)]),
]);

test("a malformed track payload does not discard its valid batch peer", async () => {
  const response = Uint8Array.from(field(2, [16, 10,
    ...entity(1, [18, 128]),
    ...entity(2, [...string(2, "Valid"), 56, ...vi(360000)]),
  ]));
  const data = new DataClient({Platform: {Session: {accessToken: "test"}, Storage: {}}}, async () => response);
  const result = await data.enrichMissingMetadata([missing(1), missing(2)]);
  assert.equal(result.checked, 2);
  assert.equal(result.unavailable, 1);
  assert.equal(result.tracks[1].title, "Valid");
  assert.equal(result.tracks[1].durationMs, 180000);
});

test("checkpoints send only new patches and fast batches coalesce UI updates", async () => {
  const data = client(), events = [], commits = [], progress = [];
  data.clock = () => 1;
  data.probeExtendedMetadata = async uris => {
    events.push(["request", uris.length]);
    return {entries: uris.map(found)};
  };
  data.likedSnapshots.mergeMetadata = async (_account, patches) => {
    events.push(["save", patches.length]);
    return {saved: true, status: "saved"};
  };
  await data.enrichMissingMetadata(Array.from({length: 101}, (_, i) => missing(i)), {
    accountKey: "self", onUpdate: (_, counts) => commits.push(counts.updated),
    progress: message => progress.push(message),
  });
  assert.deepEqual(events, [["request", 50], ["request", 50], ["save", 100], ["request", 1], ["save", 1]]);
  assert.deepEqual(commits, [50, 101]);
  assert.equal(progress.length, 3);
});
