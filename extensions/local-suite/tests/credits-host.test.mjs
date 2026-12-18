import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import fsSync from "node:fs";
import os from "node:os";
import path from "node:path";
import Module from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";
import { scanPlaylistCredits } from "../shared/credits.mjs";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const sdk = await fs.realpath(path.join(root, "node_modules/spotifyplus"));
process.env.NODE_PATH = path.join(sdk, "node_modules");
Module._initPaths();
const host = path.resolve(process.env.SPOTIFYPLUS_HOST_RUNTIME || path.join(sdk, "../nodejs"));
const { ScriptApiFactory } = await import(pathToFileURL(path.join(host, "loader/script-api.js")));
const { ScriptRegistry } = await import(pathToFileURL(path.join(host, "loader/script-registry.js")));
const identity = "com.wamako.ci.credits";
const trackUri = (n) => `spotify:track:${String(n).padStart(22, "0")}`;
const artistUri = (n) => `spotify:artist:${String(n).padStart(22, "0")}`;

function fixture(t, handler) {
  const calls = [];
  const values = new Map();
  const logger = { child() { return this; }, info() {}, warn() {}, error() {} };
  const registry = new ScriptRegistry(logger, () => {});
  const forbidden = () => assert.fail("Native credits bridge must never touch JS token or synchronous HTTP paths");
  const session = {};
  Object.defineProperty(session, "accessToken", { get: forbidden });

  const runtime = {
    registry,
    platformData: {},
    session,
    getHostVersion: () => "9.2.0-test",
    ui: { forExtension() { return {}; } },
    callApiSync: forbidden,
    request: forbidden,
    requestApi: async (operation, args) => {
      calls.push({ operation, args: args === undefined ? undefined : structuredClone(args) });
      return handler(operation, args);
    },
    storageGet(script, key) { assert.equal(script, identity); return values.get(key); },
    storageSet(script, key, value) { assert.equal(script, identity); values.set(key, structuredClone(value)); },
  };

  const directory = fsSync.mkdtempSync(path.join(os.tmpdir(), "spotifyplus-credits-host-"));
  t.after(() => fsSync.rmSync(directory, { recursive: true, force: true }));
  fsSync.writeFileSync(path.join(directory, "manifest.json"), JSON.stringify({ id: identity, api: 2, main: "index.js", version: "1.0.0" }));
  const api = new ScriptApiFactory(runtime, logger).create(identity, 1, directory, directory, [], "user").SpotifyPlus;
  t.after(() => registry.unregisterScript(identity));
  assert.equal(typeof api.Credits?.capabilities, "function", "Compiled host script-api.js must expose SpotifyPlus.Credits.capabilities");
  assert.equal(typeof api.Credits?.fetchBatch, "function");
  assert.equal(typeof api.Credits?.cancel, "function");
  return { api, calls };
}

test("actual pinned ScriptApiFactory delegates SpotifyPlus.Credits capabilities, fetchBatch, and cancel without touching tokens", async (t) => {
  const t1 = trackUri(1);
  const t2 = trackUri(2);
  const t3 = trackUri(3);
  const job = { cancelled: false };

  const f = fixture(t, async (op, args) => {
    if (op === "credits.capabilities") {
      return { version: 1, transport: "native-credits-v1", maxBatchSize: 20, defaultBatchSize: 2 };
    }
    if (op === "credits.batch") {
      assert.ok(args.scanId);
      assert.deepEqual(args.uris, [t1, t2]);
      await f.api.Credits.cancel(args.scanId);
      job.cancelled = true;
      return {
        resultsByUri: {
          [t1]: {
            status: "LOADED",
            recordingUri: t1,
            reasonCode: "ok",
            userMessage: "",
            fromCache: true,
            retryAfterMs: 0,
            rateLimited: false,
            data: {
              providerKind: "songdna_credits",
              sources: ["Label"],
              roleGroups: [
                {
                  title: "Produced by",
                  contributors: [{ name: "Producer 1", artistUri: artistUri(1), linkable: true, songwriter: false, subroles: [] }],
                },
              ],
            },
          },
          [t2]: {
            status: "TRANSIENT_FAILURE",
            recordingUri: t2,
            reasonCode: "cancelled",
            userMessage: "Cancelled",
            fromCache: false,
            retryAfterMs: 0,
            rateLimited: false,
          },
        },
        rateLimited: false,
        retryAfterMs: 0,
        batchRejected: false,
        cacheHits: 1,
        networkFetched: 0,
        cancelled: true,
      };
    }
    if (op === "credits.cancel") {
      return { cancelled: true };
    }
    throw new Error(`Unexpected op ${op}`);
  });

  const tracks = [
    { uri: t1, title: "One" },
    { uri: t2, title: "Two" },
    { uri: t3, title: "Three" },
  ];
  const res = await scanPlaylistCredits(f.api, tracks, { job, batchSize: 2, paceMs: 0 });
  assert.equal(res.cancelled, true);
  assert.equal(res.coverage.resolvedWithRoles, 1); // Cached t1 preserved cleanly
  assert.equal(res.coverage.unscanned, 2); // Cancelled t2 & skipped t3 stayed unscanned
  assert.deepEqual(
    f.calls.map((c) => c.operation),
    ["credits.capabilities", "credits.batch", "credits.cancel"],
  );
});

test("host ScriptApiFactory enforces strict credits response schema and cancels timed-out 30s bridge requests", async (t) => {
  const t1 = trackUri(11);
  const t2 = trackUri(12);
  const t3 = trackUri(13);
  const t4 = trackUri(14);

  let batchCall = 0;
  let timedOutScanId = "";
  const f = fixture(t, async (op, args) => {
    if (op === "credits.capabilities") {
      return { version: 1, transport: "native-credits-v1", maxBatchSize: 20, defaultBatchSize: 3 };
    }
    if (op === "credits.batch") {
      batchCall += 1;
      if (batchCall === 1) {
        return {
          resultsByUri: {
            [t1]: {
              status: "LOADED",
              recordingUri: t1,
              data: { providerKind: "songdna_credits", sources: [], roleGroups: [null] },
            },
            [t2]: {
              status: "LOADED",
              recordingUri: t2,
              data: { providerKind: "songdna_credits", sources: [], roleGroups: [] },
            },
            [t3]: {
              status: "CONFIRMED_EMPTY",
              recordingUri: t3,
              data: {
                providerKind: "songdna_credits",
                sources: [],
                roleGroups: [
                  {
                    title: "Produced by",
                    contributors: [{ name: "Contradictory", artistUri: artistUri(11), linkable: true, songwriter: false, subroles: [] }],
                  },
                ],
              },
            },
          },
          rateLimited: false,
          retryAfterMs: 0,
          batchRejected: false,
          cacheHits: 0,
          networkFetched: 3,
          cancelled: false,
        };
      }
      timedOutScanId = args.scanId;
      throw new Error("Spotify API timed out: credits.batch; a pending mutation may still complete");
    }
    if (op === "credits.cancel") {
      return { cancelled: true };
    }
    throw new Error(`Unexpected op ${op}`);
  });

  const tracks = [t1, t2, t3, t4].map((uri, i) => ({ uri, title: `Host ${i}` }));
  const res = await scanPlaylistCredits(f.api, tracks, { batchSize: 3, paceMs: 0 });
  assert.equal(res.coverage.resolvedWithRoles, 0);
  assert.equal(res.coverage.resolvedWithoutProducerWriter, 0);
  assert.equal(res.coverage.confirmedEmpty, 0);
  assert.equal(res.coverage.failedOrUnsupported, 4);
  assert.equal(res.coverage.reasonCounts.malformed_response, 3);
  assert.equal(res.coverage.reasonCounts.bridge_error, 1);
  assert.ok(timedOutScanId.length > 0);
  assert.deepEqual(
    f.calls.filter((c) => c.operation === "credits.cancel").map((c) => c.args),
    [{ scanId: timedOutScanId }],
  );
});
