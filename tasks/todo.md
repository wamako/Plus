# Fix Plan Task List

> **Historical task list (superseded as of 2026-12-23):** This checklist tracks an earlier Phase 2 metadata pass. See [../PLAN.md](../PLAN.md) and [../docs/ROADMAP_ACCEPTANCE.md](../docs/ROADMAP_ACCEPTANCE.md) for current `main` (`9a06a4b`) status.

## Phase 1 — explicitly deferred

Seek-hook and Connect checks remain deferred per the user's earlier decision. Do not run device checks or modify those paths as part of this metadata fix.

## Phase 2 — metadata retrieval

- [ ] Establish focused test and quick-load timing baseline.
- [ ] Add protobuf request/response fixture tests for batched `TRACK_V4`.
- [ ] Probe 2–5 tracks on the target Spotify version; stop if response schema or data is unusable.
- [ ] Measure bounded batch sizes and endpoint throttling sequentially.
- [ ] Implement cancellable batch enrichment and URI-keyed metadata mapping.
- [ ] Add account-safe, verified snapshot metadata patching with the existing storage cap.
- [ ] Add explicit enrichment UI to Playlist Plus and Shuffle+; preserve independent genre loading.
- [ ] Verify 17,581-item fixture, failures, cancellation, account changes, and duration display.
- [ ] Run extension checks, Python suite, Android assembly, then the approved device matrix.
- [ ] Record verified results and limits; do not mark full metadata recovery complete if any batch/protocol requirement remains unproven.

## Checkpoint — batch endpoint go/no-go

- [ ] Probe returns track details for each requested URI and survives reordering/partial results.
- [ ] A validated batch cap and failure behavior are recorded.
- [ ] If either condition fails, stop before UI implementation and retain the quick-load fallback.
