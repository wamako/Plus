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

for (const code of [401, 403, 429]) {
  test(`embedded provider status ${code} stops enrichment before another batch and keeps items retryable`, async () => {
    const data = client(), calls = [];
    data.probeExtendedMetadata = async uris => {
      calls.push(uris);
      return { entries: [], providerStatus: code };
    };
    const result = await data.enrichMissingMetadata([missing(1), missing(2), missing(3)], { batchSize: 2 });
    assert.equal(calls.length, 1);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 0);
    assert.equal(result.updated, 0);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 3);

    // Confirm aborted URIs were not poisoned into unavailableMetadata.
    data.probeExtendedMetadata = async uris => {
      calls.push(uris);
      return { entries: uris.map(found), providerStatus: 0 };
    };
    const retry = await data.enrichMissingMetadata([missing(1)], { maxTracks: 1 });
    assert.equal(calls.length, 2);
    assert.equal(retry.updated, 1);
  });

  test(`embedded per-entry status ${code} persists prior batch hits, stops immediately, and does not poison item`, async () => {
    const data = client(), calls = [], saved = [];
    data.probeExtendedMetadata = async uris => {
      calls.push(uris);
      return {
        entries: [
          found(uris[0]),
          { uri: uris[1], statusCode: code, providerStatus: 0, metadata: null },
        ],
      };
    };
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };
    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3), missing(4)],
      { batchSize: 2, accountKey: "self" },
    );
    assert.deepEqual(calls, [[uri(1), uri(2)]]);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 3);
    assert.deepEqual(saved, [["self", [uri(1)]]]);
    assert.equal(result.tracks[0].durationMs, 180000);
    assert.equal(result.tracks[1].durationMs, null);

    // uri(2) must still be eligible for retry on the next run.
    data.probeExtendedMetadata = async uris => {
      calls.push(uris);
      return { entries: uris.map(found) };
    };
    const retry = await data.enrichMissingMetadata([missing(2)], { maxTracks: 1 });
    assert.equal(calls.length, 2);
    assert.equal(retry.updated, 1);
  });
}

test("raw protobuf provider HTTP 429 stops batch recovery without another request", async () => {
  const empty429 = Uint8Array.from(field(2, [...field(1, [8, ...vi(429)]), 16, 10]));
  let requests = 0;
  const data = new DataClient(
    { Platform: { Session: { accessToken: "test" }, Storage: {} } },
    async () => { requests++; return empty429; },
  );
  const result = await data.enrichMissingMetadata([missing(1), missing(2), missing(3)], { batchSize: 2 });
  assert.equal(requests, 1);
  assert.equal(result.stopReason, "Stopped after HTTP 429.");
  assert.equal(result.unavailable, 0);
  assert.equal(result.checked, 0);
  assert.equal(result.remaining, 3);
});

test("absent or malformed status fields are handled safely within bounded budget", async () => {
  const data = client(), calls = [];
  data.probeExtendedMetadata = async uris => {
    calls.push(uris);
    if (calls.length === 1) return { entries: null, providerStatus: "bad" };
    return {
      entries: [
        { uri: uris[0], statusCode: "bad", metadata: null },
        { uri: uris[1], statusCode: Number.NaN },
      ],
    };
  };
  const result = await data.enrichMissingMetadata([missing(1), missing(2), missing(3), missing(4), missing(5)], {
    batchSize: 2,
    maxTracks: 4,
  });
  assert.deepEqual(calls, [[uri(1), uri(2)], [uri(3), uri(4)]]);
  assert.equal(result.stopReason, "");
  assert.equal(result.checked, 2);
  assert.equal(result.unavailable, 2);
  assert.equal(result.remaining, 3);
});

const entityWithStatus = (id, statusCode, payload = null) => field(3, [
  ...field(1, [8, ...vi(statusCode)]),
  ...string(2, uri(id)),
  ...(payload ? field(3, [...string(1, "type.googleapis.com/spotify.metadata.Track"), ...field(2, payload)]) : []),
]);

for (const code of [401, 403, 429]) {
  test(`raw protobuf duplicate URI fatal status ${code} followed by 200 persists valid hit and stops batch`, async () => {
    const validPayload = [...string(2, "Valid Dup"), 56, ...vi(360000)];
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, code),
      ...entityWithStatus(1, 200, validPayload),
    ]));
    const calls = [], saved = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async (_url, options) => {
        calls.push(options.body.length);
        return bytes;
      },
    );
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3)],
      { batchSize: 2, accountKey: "self" },
    );
    assert.equal(calls.length, 1);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 2);
    assert.deepEqual(saved, [["self", [uri(1)]]]);
    assert.equal(result.tracks[0].title, "Valid Dup");

    // Omitted peer uri(2) remains retryable on next run.
    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(2, 200, [...string(2, "Recovered 2"), 56, ...vi(300000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(2)], { maxTracks: 1 });
    assert.equal(retry.updated, 1);
  });

  test(`raw protobuf provider-fatal ${code} with valid item applies/persists valid item, stops, and leaves peers retryable`, async () => {
    const bytes = Uint8Array.from(field(2, [
      ...field(1, [8, ...vi(code)]),
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Provider Peer"), 56, ...vi(360000)]),
    ]));
    const saved = [];
    let requests = 0;
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => {
        requests++;
        return bytes;
      },
    );
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3)],
      { batchSize: 2, accountKey: "self" },
    );
    assert.equal(requests, 1);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 2);
    assert.deepEqual(saved, [["self", [uri(1)]]]);
    assert.equal(result.tracks[0].title, "Provider Peer");

    // Omitted peer uri(2) was not marked unavailable and remains retryable.
    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(2, 200, [...string(2, "Recovered 2"), 56, ...vi(300000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(2)], { maxTracks: 1 });
    assert.equal(retry.updated, 1);
  });

  test(`raw protobuf per-entry fatal ${code} does not mark 404 or omitted peers as unavailable and preserves valid hit`, async () => {
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Valid 1"), 56, ...vi(360000)]),
      ...entityWithStatus(2, 404),
      ...entityWithStatus(3, code),
    ]));
    const saved = [], batches = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => bytes,
    );
    const originalProbe = data.probeExtendedMetadata.bind(data);
    data.probeExtendedMetadata = async (uris, job) => {
      batches.push(uris);
      return originalProbe(uris, job);
    };
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3), missing(4), missing(5)],
      { batchSize: 4, accountKey: "self" },
    );
    assert.deepEqual(batches, [[uri(1), uri(2), uri(3), uri(4)]]);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 4);
    assert.deepEqual(saved, [["self", [uri(1)]]]);
    assert.equal(result.tracks[0].title, "Valid 1");

    // Peers uri(2) (404 alongside fatal), uri(3) (fatal), and uri(4) (omitted) all stay retry-eligible.
    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(2, 200, [...string(2, "Recovered 2"), 56, ...vi(300000)]),
      ...entityWithStatus(3, 200, [...string(2, "Recovered 3"), 56, ...vi(300000)]),
      ...entityWithStatus(4, 200, [...string(2, "Recovered 4"), 56, ...vi(300000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(2), missing(3), missing(4)], { batchSize: 4 });
    assert.deepEqual(batches, [[uri(1), uri(2), uri(3), uri(4)], [uri(2), uri(3), uri(4)]]);
    assert.equal(retry.updated, 3);
  });

  test(`raw protobuf duplicate URI with 200 followed by fatal ${code} persists valid item, stops, and keeps peer retryable`, async () => {
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Valid 200 First"), 56, ...vi(360000)]),
      ...field(3, [...field(1, [8, ...vi(code)]), ...string(2, uri(1))]),
    ]));
    const saved = [], batches = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => bytes,
    );
    const originalProbe = data.probeExtendedMetadata.bind(data);
    data.probeExtendedMetadata = async (uris, job) => {
      batches.push(uris);
      return originalProbe(uris, job);
    };
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3)],
      { batchSize: 2, accountKey: "self" },
    );
    assert.deepEqual(batches, [[uri(1), uri(2)]]);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 2);
    assert.equal(result.snapshotStatus, "saved");
    assert.deepEqual(saved, [["self", [uri(1)]]]);
    assert.equal(result.tracks[0].title, "Valid 200 First");

    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(2, 200, [...string(2, "Recovered 2"), 56, ...vi(300000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(2)], { maxTracks: 1 });
    assert.equal(retry.updated, 1);
  });

  test(`raw protobuf malformed fatal ${code} Any payload stops after persisting valid peer and leaves malformed item retryable`, async () => {
    const malformedFatalThenValid = Uint8Array.from(field(2, [
      16, 10,
      ...field(3, [...field(1, [8, ...vi(code)]), ...string(2, uri(1)), ...field(3, [0x0a, 0x80])]),
      ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(360000)]),
    ]));
    const saved = [], batches = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => malformedFatalThenValid,
    );
    const originalProbe = data.probeExtendedMetadata.bind(data);
    data.probeExtendedMetadata = async (uris, job) => {
      batches.push(uris);
      return originalProbe(uris, job);
    };
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => patch.uri)]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3)],
      { batchSize: 2, accountKey: "self" },
    );
    assert.deepEqual(batches, [[uri(1), uri(2)]]);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 2);
    assert.equal(result.snapshotStatus, "saved");
    assert.deepEqual(saved, [["self", [uri(2)]]]);
    assert.equal(result.tracks[1].title, "Valid Peer");

    // Malformed fatal uri(1) and unrequested uri(3) stay retry-eligible on next run.
    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Recovered 1"), 56, ...vi(300000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(1)], { maxTracks: 1 });
    assert.equal(retry.updated, 1);
  });
}

test("malformed non-fatal Any entry does not discard valid batch peer or blacklist itself", async () => {
  const bytes = Uint8Array.from(field(2, [
    16, 10,
    ...field(3, [...field(1, [8, ...vi(200)]), ...string(2, uri(1)), ...field(3, [0x0a, 0x80])]),
    ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
  ]));
  const data = new DataClient(
    { Platform: { Session: { accessToken: "test" }, Storage: {} } },
    async () => bytes,
  );
  const result = await data.enrichMissingMetadata([missing(1), missing(2)], { batchSize: 2 });
  assert.equal(result.stopReason, "");
  assert.equal(result.checked, 2);
  assert.equal(result.updated, 1);
  assert.equal(result.unavailable, 1);
  assert.equal(result.tracks[1].title, "Valid Peer");
  assert.equal(data.unavailableMetadata.size, 0);
});

for (const code of [401, 403, 429]) {
  test(`raw protobuf duplicate complete 200 -> partial 200 -> fatal ${code} preserves complete metadata and stops within maxTracks`, async () => {
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Complete Track"), 56, ...vi(360000)]),
      ...entityWithStatus(1, 200, [...string(2, "Partial Track")]),
      ...field(3, [...field(1, [8, ...vi(code)]), ...string(2, uri(1))]),
    ]));
    const saved = [], batches = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => bytes,
    );
    const originalProbe = data.probeExtendedMetadata.bind(data);
    data.probeExtendedMetadata = async (uris, job) => {
      batches.push(uris);
      return originalProbe(uris, job);
    };
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => ({ uri: patch.uri, durationMs: patch.metadata.durationMs }))]);
      return { saved: true, status: "saved" };
    };

    const result = await data.enrichMissingMetadata(
      [missing(1), missing(2), missing(3), missing(4)],
      { batchSize: 2, maxTracks: 3, accountKey: "self" },
    );
    assert.deepEqual(batches, [[uri(1), uri(2)]]);
    assert.equal(result.stopReason, `Stopped after HTTP ${code}.`);
    assert.equal(result.requested, 4);
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 3);
    assert.deepEqual(saved, [["self", [{ uri: uri(1), durationMs: 180000 }]]]);
    assert.equal(result.tracks[0].title, "Complete Track");
    assert.equal(result.tracks[0].durationMs, 180000);
  });
}

test("raw protobuf duplicate partial 200 -> complete 200 resolves complete metadata and respects maxTracks", async () => {
  const bytes = Uint8Array.from(field(2, [
    16, 10,
    ...entityWithStatus(1, 200, [...string(2, "Partial Track")]),
    ...entityWithStatus(1, 200, [...string(2, "Complete Track"), 56, ...vi(420000)]),
  ]));
  const saved = [], batches = [];
  const data = new DataClient(
    { Platform: { Session: { accessToken: "test" }, Storage: {} } },
    async () => bytes,
  );
  const originalProbe = data.probeExtendedMetadata.bind(data);
  data.probeExtendedMetadata = async (uris, job) => {
    batches.push(uris);
    return originalProbe(uris, job);
  };
  data.likedSnapshots.mergeMetadata = async (account, patches) => {
    saved.push([account, patches.map(patch => ({ uri: patch.uri, durationMs: patch.metadata.durationMs }))]);
    return { saved: true, status: "saved" };
  };

  const result = await data.enrichMissingMetadata(
    [missing(1), missing(2)],
    { batchSize: 1, maxTracks: 1, accountKey: "self" },
  );
  assert.deepEqual(batches, [[uri(1)]]);
  assert.equal(result.stopReason, "");
  assert.equal(result.checked, 1);
  assert.equal(result.updated, 1);
  assert.equal(result.unavailable, 0);
  assert.equal(result.remaining, 1);
  assert.deepEqual(saved, [["self", [{ uri: uri(1), durationMs: 210000 }]]]);
  assert.equal(result.tracks[0].title, "Complete Track");
  assert.equal(result.tracks[0].durationMs, 210000);
});

for (const missCode of [404, 410]) {
  test(`raw protobuf malformed ${missCode} Any/partial fields do not poison unavailableMetadata or count as unavailable`, async () => {
    const scenarios = [
      // Malformed Any wrapper on missCode + valid peer
      Uint8Array.from(field(2, [
        16, 10,
        ...field(3, [...field(1, [8, ...vi(missCode)]), ...string(2, uri(1)), ...field(3, [0x0a, 0x80])]),
        ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
      ])),
      // Truncated EntityExtensionData after URI on missCode + valid peer
      Uint8Array.from(field(2, [
        16, 10,
        ...field(3, [...field(1, [8, ...vi(missCode)]), ...string(2, uri(1)), 0x1a, 0x80]),
        ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
      ])),
      // Truncated header field on missCode + valid peer
      Uint8Array.from(field(2, [
        16, 10,
        ...field(3, [...field(1, [8, ...vi(missCode), 0x12, 0x80]), ...string(2, uri(1))]),
        ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
      ])),
      // Malformed inner Track payload inside Any with missCode + valid peer
      Uint8Array.from(field(2, [
        16, 10,
        ...entityWithStatus(1, missCode, [18, 128]),
        ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
      ])),
    ];

    for (const [index, bytes] of scenarios.entries()) {
      const saved = [];
      const data = new DataClient(
        { Platform: { Session: { accessToken: "test" }, Storage: {} } },
        async () => bytes,
      );
      data.likedSnapshots.mergeMetadata = async (account, patches) => {
        saved.push([account, patches.map(patch => patch.uri)]);
        return { saved: true, status: "saved" };
      };

      const result = await data.enrichMissingMetadata([missing(1), missing(2)], {
        batchSize: 2,
        accountKey: "self",
      });
      assert.equal(result.stopReason, "", `scenario ${index}`);
      assert.equal(result.checked, 1, `scenario ${index} should not count malformed ${missCode} as checked`);
      assert.equal(result.updated, 1, `scenario ${index}`);
      assert.equal(result.unavailable, 0, `scenario ${index} should not count malformed ${missCode} as unavailable`);
      assert.equal(result.remaining, 1, `scenario ${index}`);
      assert.deepEqual(saved, [["self", [uri(2)]]], `scenario ${index}`);
      assert.equal(result.tracks[1].title, "Valid Peer", `scenario ${index}`);
      assert.equal(data.unavailableMetadata.size, 0, `scenario ${index} must not cache malformed ${missCode}`);

      data.request = async () => Uint8Array.from(field(2, [
        16, 10,
        ...entityWithStatus(1, 200, [...string(2, "Recovered After Malformed"), 56, ...vi(240000)]),
      ]));
      const retry = await data.enrichMissingMetadata([missing(1)], { maxTracks: 1, accountKey: "self" });
      assert.equal(retry.updated, 1, `scenario ${index} retry`);
    }
  });

  test(`raw protobuf ${missCode} with omitted URI still applies valid peer and leaves item retryable`, async () => {
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...field(3, [...field(1, [8, ...vi(missCode)])]),
      ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
    ]));
    const saved = [];
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => bytes,
    );
    data.likedSnapshots.mergeMetadata = async (account, patches) => {
      saved.push([account, patches.map(patch => ({ uri: patch.uri, title: patch.metadata.title, durationMs: patch.metadata.durationMs }))]);
      return { saved: true, status: "saved" };
    };
    const result = await data.enrichMissingMetadata([missing(1), missing(2)], {
      batchSize: 2,
      accountKey: "self",
    });
    assert.equal(result.stopReason, "");
    assert.equal(result.checked, 1);
    assert.equal(result.updated, 1);
    assert.equal(result.unavailable, 0);
    assert.equal(result.remaining, 1);
    assert.equal(result.snapshotStatus, "saved");
    assert.equal(result.tracks[1].title, "Valid Peer");
    assert.equal(result.tracks[1].durationMs, 150000);
    assert.deepEqual(saved, [["self", [{ uri: uri(2), title: "Valid Peer", durationMs: 150000 }]]]);
    assert.equal(data.unavailableMetadata.size, 0);

    data.request = async () => Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, 200, [...string(2, "Recovered Omitted"), 56, ...vi(240000)]),
    ]));
    const retry = await data.enrichMissingMetadata([missing(1)], { maxTracks: 1, accountKey: "self" });
    assert.equal(retry.checked, 1);
    assert.equal(retry.updated, 1);
    assert.equal(retry.unavailable, 0);
    assert.equal(retry.remaining, 0);
  });

  test(`well-formed raw protobuf ${missCode} records definitive miss and skips retry`, async () => {
    const bytes = Uint8Array.from(field(2, [
      16, 10,
      ...entityWithStatus(1, missCode),
      ...entityWithStatus(2, 200, [...string(2, "Valid Peer"), 56, ...vi(300000)]),
    ]));
    let requests = 0;
    const data = new DataClient(
      { Platform: { Session: { accessToken: "test" }, Storage: {} } },
      async () => {
        requests++;
        return bytes;
      },
    );
    const first = await data.enrichMissingMetadata([missing(1), missing(2)], { batchSize: 2 });
    assert.equal(requests, 1);
    assert.equal(first.checked, 2);
    assert.equal(first.updated, 1);
    assert.equal(first.unavailable, 1);
    assert.equal(first.tracks[1].title, "Valid Peer");
    assert.equal(data.unavailableMetadata.size, 1);

    const second = await data.enrichMissingMetadata([missing(1)], { batchSize: 2 });
    assert.equal(requests, 1);
    assert.equal(second.requested, 0);
  });
}
