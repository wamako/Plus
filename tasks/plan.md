# Fix Plan: Phase 2 Liked Songs Metadata

Status: proposed; no source code has been changed for this plan.

## Overview

Keep the current fast Liked Songs membership read and recover missing metadata as a separate, cancellable operation. First prove whether Spotify's internal extended-metadata service accepts a small batch of `TRACK_V4` requests and returns data the extension can safely parse. Do not restore automatic one-request-per-track enrichment. Phase 1 seek and Connect checks remain deferred per the user's decision; they are outside this fix and do not block Phase 2.

## Evidence and Decisions

- The current `DataClient.hydrateLikes()` deliberately uses metadata already present in the context or account-scoped snapshot and leaves unresolved rows URI-backed. On-device quick reads previously completed in about 1.8–2.6 seconds for 17,581 saved tracks. The screenshot's missing names/durations are therefore expected, not evidence that membership was lost.
- Spotify Plus GitLab's `Internal.getTrack(uri)` maps to `track.get`, and its native handler calls `/metadata/4/track/{gid}` for one URI. It does not supply a bulk helper: [SpotifyApi.java](https://gitlab.com/LeNerd46/spotify-plus/-/blob/main/app/src/main/java/com/lenerd/spotifyplus/module/SpotifyApi.java), [SpotifyServices.java](https://gitlab.com/LeNerd46/spotify-plus/-/blob/main/app/src/main/java/com/lenerd/spotifyplus/module/scripting/SpotifyServices.java).
- Spotify's public Web API migration guide lists `GET /tracks` as removed and `GET /tracks/{id}` as the per-item replacement: [February 2026 migration guide](https://developer.spotify.com/documentation/web-api/tutorials/february-2026-migration-guide).
- librespot implements `POST /extended-metadata/v0/extended-metadata` using `BatchedEntityRequest`; its wire schema has repeated `entity_request` entries and `TRACK_V4` (enum value 10): [client implementation](https://github.com/librespot-org/librespot/blob/dev/core/src/spclient.rs), [extended metadata protobuf](https://docs.rs/crate/librespot-protocol/latest/source/proto/extended_metadata.proto). Its helper currently demonstrates one entity per request, so this is a promising batch-capable format, not proof of accepted batch sizes or a stable Spotify contract.
- `PLAN.md` already specifies Quick Load plus lazy enrichment and bounded account-scoped snapshots. `docs/ROADMAP_ACCEPTANCE.md` records Phase 1 seek and Connect as deferred/unverified. Reuse these contracts; do not introduce an alternate library model or reopen those checks as part of this fix.
- API-2's source is partly generated from retained inputs. If a native API contract must change, update the retained patch/preparation inputs and verify the generated asset; do not edit generated output alone.

## Architecture Decisions

1. Keep membership and metadata separate. `Load Liked Songs` remains network-bounded and fast; metadata lookup never delays, reorders, removes, or changes the saved URIs.
2. Make metadata recovery explicit and cancellable. Use one batch implementation only after a real 2–5-track authenticated probe succeeds. Do not silently fall back to thousands of native or HTTP per-track requests.
3. Start with small batches and sequential requests. Discover the endpoint's actual accepted batch size, partial-result behavior, and throttling on the target Spotify version before selecting a cap or concurrency. Respect `429`/`Retry-After`; fail closed on malformed or mismatched results.
4. Merge successful metadata by Spotify URI into the existing complete snapshot. Preserve membership order, account key, `addedAt`, and source fields. Rotate and verify the snapshot slot after each bounded checkpoint; metadata failure must leave the last complete snapshot readable.
5. Keep Phase 1 seek and Connect checks deferred as previously requested. Do not change their code or run device checks in this fix.

## Exact Planned File Changes

### Phase 2 metadata recovery

- Create: `extensions/local-suite/shared/extended-metadata.mjs` for bounded protobuf request encoding and response decoding.
- Modify: `extensions/local-suite/shared/data.mjs` to expose cancellable batch enrichment and retain the current fast collection path.
- Modify: `extensions/local-suite/shared/library-snapshot.mjs` to merge metadata patches into an account-matched complete snapshot, preserve membership fields, enforce the existing byte cap, and verify the rotated write.
- Modify: `extensions/local-suite/shared/ui.tsx`, `extensions/local-suite/apps/playlist-plus/index.tsx`, and `extensions/local-suite/apps/shuffle-plus/index.tsx` for an explicit metadata-recovery action, progress, cancellation, and accurate partial/complete status. Keep genre lookup separate.
- Create: `extensions/local-suite/tests/extended-metadata.test.mjs` and `extensions/local-suite/tests/metadata-enrichment.test.mjs`.
- Modify: `extensions/local-suite/tests/liked-songs.test.mjs`, `extensions/local-suite/tests/roadmap-library.test.mjs`, and `extensions/local-suite/tests/host-preflight.test.mjs` for no-regression and actual extension-host coverage.
- Modify: `extensions/local-suite/package.json` to include new focused tests in the established suite.
- Modify: `app/src/main/java/com/lenerd46/spotifyplus/api2/Api2Runtime.java` only to bump the suite seed revision so installed clients receive a changed bundle.
- Update after validation: `docs/ROADMAP_ACCEPTANCE.md`.

## Interfaces and Data Flow

```ts
type MetadataBatchItem = {
  uri: string;
  status: "found" | "missing" | "unavailable";
  track?: NormalizedTrack;
  reason?: string;
};

encodeTrackV4Batch(uris: string[]): Uint8Array;
decodeTrackV4Batch(bytes: Uint8Array, requestedUris: string[]): MetadataBatchItem[];

enrichLikedMetadata(options: {
  accountKey: string;
  tracks: NormalizedTrack[];
  signal: AbortSignal;
  onProgress(progress: { completed: number; total: number; known: number }): void;
}): Promise<{ completed: number; known: number; unavailable: number; cancelled: boolean }>;

LikedSongsSnapshotStore.mergeMetadata(
  accountKey: string,
  patches: MetadataBatchItem[],
): Promise<boolean>;
```

The batch decoder must associate every result by canonical URI, not response position. It must validate protobuf lengths, entity count, extension kind, payload type, and field bounds. A batch may return partial data; omitted or failed rows stay `metadataUnavailable`. Successful patches clear that flag. The snapshot merge must not accept a different account or alter track count/order/URIs.

## Step-by-Step Checklist

1. Capture baseline: run focused liked-song and snapshot tests, then `npm run check`; record the existing 17,581-track quick-load timing without triggering genre classification.
2. Add pure protobuf fixture tests for encoding repeated `EntityRequest` values with `TRACK_V4`, malformed/truncated input, unknown wire fields, missing results, reordered results, and duplicate input URIs.
3. Make a read-only on-device probe for 2–5 known track URIs using the current Spotify session. Confirm HTTP status, response size, response entity URI mapping, and actual title/artist/duration fields. Do not log or export tokens or raw account data.
4. If the probe fails or returns unusable payloads, stop the batch implementation and report the exact limitation. Keep fast load, context metadata, and snapshot-cache reuse. Do not reinstate automatic single-track fan-out.
5. If the probe succeeds, increase batch size sequentially (for example 5, 10, 25, then 50) until a stable cap is demonstrated. Record latency, missing-item behavior, 429s, and retry guidance. Do not assume the public API's former 50-item limit applies to this private endpoint.
6. Implement and test the bounded batch adapter using only the validated cap and response schema. Add timeout, cancellation, backoff, and one retry only for transient failures; never retry malformed responses or 4xx responses other than a deliberate auth refresh.
7. Add the explicit “Fetch missing metadata” action in Playlist Plus and Shuffle+. Load still completes first; enrichment updates visible rows in place, reports known/unknown counts, and can be stopped. Do not initiate genre lookup or playback/playlist writes from this action.
8. Add verified metadata patching to the existing rotating snapshot. Exercise account mismatch, storage failure, size cap, app interruption, partial batch, and repeated enrichment. Preserve the last valid complete membership snapshot on every failure.
9. Validate with a 17,581-row fixture: exact URI/order/add-date preservation, no requests during quick load, bounded batch count, responsive cancellation, accurate duration subtotal, and resumable cached progress.
10. Re-run extension tests/build and Android assembly. Install only the verified candidate for the already-authorized on-device checks: quick load, first metadata batch, continued progress, cancellation/reopen, then final known-duration display.
11. Update `docs/ROADMAP_ACCEPTANCE.md` with actual source version, device, timings, test output, and unresolved metadata limits. Keep the Phase 1 seek/Connect status labeled deferred/unverified. Mark the Phase 2 metadata item complete only if the batch route returns validated details and survives the full test matrix.

## Edge Cases and Verification

- Track removal/addition or account switch during enrichment; stale job must stop and must not patch the new account snapshot.
- Different result ordering, duplicate URIs, relinked/canonical URI, unavailable/taken-down item, missing or multiple extensions, malformed `Any` payload, oversized protobuf fields, truncated network body.
- `401/403`, `429` with `Retry-After`, `5xx`, offline transition, slow response, cancellation during response decode, and app process death between batches.
- Snapshot write failure, corrupt target slot, storage over 8 MiB, metadata patch for a URI absent from the current complete snapshot.
Phase 1 seek and Connect edge cases remain outside this fix while those checks are deferred.

Commands before device verification:

```powershell
cd extensions/local-suite
node --test tests/liked-songs.test.mjs tests/roadmap-library.test.mjs
npm run check
cd ../..
python tools/test_phase1_extensions.py
python -m unittest discover -s tools -p "test_*.py"
.\gradlew.bat :app:assembleDebug --no-daemon
```

On-device checks are separate from these local gates. The current fast-load target remains a five-run cold/warm median and p95 measurement; preserve the prior ~2-second result and do not include metadata enrichment time in the initial Load Liked Songs completion time.

## Risks / Stop Conditions

- The batch endpoint and `TRACK_V4` format are reverse-engineered and may change. Batch acceptance, limits, and mapping are unknown; the small authenticated probe is a hard go/no-go gate.
- Spotify account/session secrets must remain in-process and must never appear in logs, fixtures, or diagnostics.
- If the endpoint cannot produce valid track details, full metadata cannot be promised quickly using current supported interfaces. Ship the fast URI-preserving preview and clear unknown-duration wording instead of hiding slow individual requests in the background.
- Existing Phase 1 records say seek and Connect are deferred/unverified. Do not run those checks or change their status unless the user reopens them.
