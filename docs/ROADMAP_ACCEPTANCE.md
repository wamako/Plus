# Phase 0–2 Acceptance Record

Updated 2026-12-09 for `scratch/integrate-920-main` (`codex/integrate-920-phase2` @ `c626652`, merged to `main` via PR #3 at `627aa37`).

## Device and build

- Target device: Samsung SM-S928U, Android 17 (API 37), arm64-v8a; Spotify `9.2.0.2053` (`versionCode=148387875`).
- Live device check (`2026-12-09`): Connected and authorized via wireless ADB; Spotify `9.2.0.2053` (`lastUpdateTime=2026-12-09 16:12:44`, pre-`89e2ac6`/`c626652` APK) cold-launched cleanly (`Status: ok`, PID `19388`) without clearing app data, with zero fatal exceptions and playback state left untouched (`PAUSED(2)`).
- Prior phone diagnostics (2026-11-18 build): Spotify Plus diagnostics reported version `0.10.0-api2.9.1.94.25`; debug APK installed in place without clearing Spotify app data; extensions running; 28 optional hooks ready, 0 failed; 0 startup operation failures; API-2 19 tracked, 0 setup failures, 0 runtime errors.

## Phase 0 — recovery and compatibility

- Backup export, preview, cancellation, and restore were exercised on device earlier in this validation (12 stores and 76 keys); recovery completed and Spotify returned to normal after restart.
- Guarded Spotify 9.2 startup paths avoid the known missing-resource and empty-DexKit crashes. Current Spotify Home, album, artist, Settings/About, and Beautiful Lyrics surfaces rendered on device.
- Beautiful Lyrics rendered live timed lines, its timing-offset control, and word-by-word sync control on the phone.
- **Spotify 9.2 seek validation — unverified/deferred (partial validation preserved):**
  - `StartupDiagnostics.java` (`116–119`) preserves `partial validation` for Spotify `9.2.0.2053`.
  - **Legacy DexKit matcher result:** Live startup logs recorded `[SpotifyPlus] Legacy lyrics seek hook skipped: expected one compatible seek class, found 0`. The matcher in `BeautifulLyricsHook.java` (`344–371`) applies several class, interface, method, field-count, and field-type constraints. The zero-match result confirms no candidate satisfied the full predicate, but does not identify which constraint failed. Separately, live API-2 fingerprint logs recorded the dispatcher constructor (`p.b400`) with two arguments `(p.bpm, p.c8f0)`, while the legacy matcher expects a compatible class with a boolean field. These observations do not establish the exact cause of the failed match. The hook skips without crashing.
  - **Primary MediaController path remains unverified:** `BeautifulLyricsHook.performLyricsSeek()` (`1667–1675`) prefers Android's `MediaController.TransportControls.seekTo(targetMs)`, falling back to legacy DexKit seek. `PlayerHook.dispatchCommand("seek", ...)` (`34`, `53–58`) also uses `MediaController.TransportControls.seekTo`. Prior inspection found Spotify's active `MediaSession` advertises `ACTION_SEEK_TO`, but no reliable automated seek interaction was completed. UIAutomator could not capture a stable idle tree from Spotify's animated UI. Seek remains **unverified/deferred** pending a manual lyric-line tap or scrubber check.
- **Connect discovery — deferred/unverified:** Stopped at Spotify's nearby-device explanation without changing phone permissions. Status unchanged; non-blocking for Phase 3.

## Phase 1 — installed extension suite

- The six installed local-suite apps are Listening Stats, Playlist Plus, Queue & Bookmarks+, Shuffle+, Sort Play, and What's That Genre?. Each page and Extension settings opened and rendered on device in prior validation; Shuffle+ ordering was previously verified by the owner.
- **Marketplace — deferred/unverified:** Explicitly deferred by the owner and not required to validate the installed local suite; non-blocking for Phase 3.
- **Native event readiness hardening (`c626652`):** `tools/prepare_api2.py` and `NativeEventDispatcherTest.java` now enforce a 3-state (`STATE_BUFFERING` / `STATE_DRAINING` / `STATE_READY`) FIFO drain with immediate non-replayed `menu.visibility` dispatch, 128-event queue bounds, and exception recovery.

## Phase 2 — Liked Songs snapshots, bounded batch metadata recovery, and remaining roadmap scope

### Phase 2A — Liked Songs snapshots & bounded batch metadata recovery (implemented; offline-verified on `c626652`)

- **Account-scoped rotating snapshots (`library-snapshot.mjs`, `data.mjs`):** Complete snapshots in the extension Cache area use two rotating slots with read-back verification, 8 MiB and 100,000-entry caps, strict account-key isolation, serialized write queue, live-refresh reconciliation (preserving authoritative live membership/order/`title`/`addedAt`/URIs, preserving URI-only artist entries without cross-artist leakage, and blocking duplicate positional artist backfill).
- **Bounded `TRACK_V4` batch metadata recovery (`extended-metadata.mjs`, `data.mjs`):** Defaults to 50 tracks per request with current-page, selected-range, and bounded 500-track actions, Stop persistence across re-renders, checkpoints every 100 tracks plus flush on completion/stop/error, and throttled UI updates.
- **Pre-merge audit hardening landed in `89e2ac6`:**
  - Duplicate URI protobuf resolution uses shared `isUsableTrackMetadata()` (requiring positive safe-integer `durationMs`) and `decodedEntryRank()` / `mergeDecodedEntry()` so complete `200` metadata is never downgraded by later partial `200` or fatal entries across all permutations (`complete 200 -> fatal`, `fatal -> complete 200`, `complete 200 -> partial 200 -> fatal`, `partial 200 -> complete 200`) for HTTP `401`, `403`, and `429`, while still applying/persisting valid metadata and stopping before another batch.
  - Per-entry malformed `Any` / header / entry / inner Track errors are isolated without discarding valid batch peers or hiding fatal status.
  - Malformed `404`/`410` entries and requested URIs with no attributable response entry (`!entry`) do not increment `checked` or `unavailable`, are not added to `unavailableMetadata`, stay in `remaining = missing.length - checked`, and remain retry-eligible, while well-formed attributable `404`/`410` entries continue to record definitive misses and skip retries.
- **Bounded on-device evidence (Samsung SM-S928U, Android 17 / API 37, Spotify `9.2.0.2053`, captured on pre-hardening P0+P1 APK prior to `89e2ac6`/`c626652`):**
  - Fast Liked Songs load: Playlist Plus loaded 17,581 entries in 2.498 s (reload 1.782 s); Shuffle+ loaded 17,581 entries in 2.078 s.
  - Bounded metadata recovery and reload persistence: Playlist Plus current-page recovery updated 40/40 tracks (`17,581 -> 17,541` unavailable across reopen), bounded 500-track recovery updated 500 additional tracks (`17,041` unavailable), and Shuffle+ recovered a 20-track selected range (20/20 updated).
  - Owner-verified manual checks (post-QA): Stop halts bounded recovery and preserves progress across reopen; `Known duration subtotal` displays accurately.
- **Remaining unmeasured / unverified Phase 2A items:**
  - On-device bounded smoke re-check on an APK built from post-hardening commits `89e2ac6` / `c626652` (the currently installed phone package has `lastUpdateTime=2026-12-09 16:12:44`, predating those commits; no new APK was installed in this pass).
  - `PLAN.md` 5-run cold/warm Liked Songs median/p95 timing benchmark (only single load/reload samples recorded so far).
  - Full-library sweep wall-clock duration and independent HTTP status/request-count capture during bounded phone runs.

### Phase 2B — Remaining `PLAN.md` Phase 2 features (not yet implemented)

The following `PLAN.md` Phase 2 checklist items (`11–15`) do not yet exist in this checkout:
- Enhanced bookmark folders/tags/notes/search/dedup/resume and versioned migration (beyond existing `BookmarksStore`).
- Named queue snapshots (`extensions/local-suite/shared/queue-snapshots.mjs`, `extensions/local-suite/tests/roadmap-queue.test.mjs`).
- JSON/CSV/M3U8 collection transfer (`extensions/local-suite/shared/collection-transfer.mjs`, `extensions/local-suite/tests/roadmap-transfer.test.mjs`).
- Playlist audit (`extensions/local-suite/shared/playlist-audit.mjs`).
- Duplicate-aware playlist merge (`extensions/local-suite/shared/playlist-merge.mjs`).
- Batch-like planning after playlist mutation and read-back capability is independently verified (PLAN.md item 15).

## Automated verification (`c626652` — verified offline on 2026-12-09)

- `npm.cmd --prefix extensions/local-suite run test`: **252 passed, 0 failed, 0 skipped** (includes `roadmap-library.test.mjs`, `extended-metadata.test.mjs`, `metadata-enrichment.test.mjs`).
- `npm.cmd --prefix extensions/local-suite run typecheck`: `tsc --noEmit` **passed**.
- `npm.cmd --prefix extensions/local-suite run preflight`: **22 passed, 0 failed, 0 skipped** (includes updated `host-preflight.test.mjs` Stop/omitted-URI check).
- `python -m unittest discover -s tools -p "test_*.py"`: **130 tests run — OK (1 skipped)** (includes `test_phase1_extensions.py`).
- `.\gradlew.bat :app:testDebugUnitTest --no-daemon`: **BUILD SUCCESSFUL** (includes `DiagnosticDigestTest` and `NativeEventDispatcherTest`; tasks `UP-TO-DATE` from prior build of `c626652`).
- PR #3 GitHub Actions CI on `c626652` (merged to `main` at `627aa37`): `build`, `android17-environment / android17-validation`, `lspatch-packaging`, `build-emulator-x86`, `lspatch-android17 / android17-validation`, and `validation-scope` all **passed**.

*(Automated checks verify offline logic, TypeScript types, host preflight, packaging, and x86_64 emulator validation; they do not substitute for live phone verification of Spotify 9.2 seek or post-hardening physical-device smoke tests.)*

## Phase 0–2 gate status & Phase 3 recommendation

| Scope | Status | Notes |
| --- | --- | --- |
| **Phase 0** (recovery, diagnostics, Spotify 9.2 startup guards) | **Partial (accepted with deferrals)** | Backup/restore, guarded startup, and Home/album/artist/About/Beautiful Lyrics rendering verified on device. Seek (**unverified/deferred** — legacy DexKit matcher returned zero candidates, exact mismatch not established; primary `MediaController` seek lacks completed interaction validation) and Connect (**deferred/unverified**) remain open. |
| **Phase 1** (installed non-Marketplace extension suite & API-2 host) | **Validated (Marketplace deferred)** | 6 local apps rendered on device; `NativeEventDispatcher` FIFO drain and host preflight/CI green. Marketplace remains explicitly **deferred/unverified**. |
| **Phase 2A** (Liked Songs snapshots & bounded batch metadata recovery) | **Code & offline-verified; device re-check pending for `89e2ac6`/`c626652`** | Zero confirmed code defects remain (`252` suite + `22` preflight tests green, PR #3 merged). Prior phone checks passed on pre-hardening APK (`16:12:44`); 5-run cold/warm median/p95 benchmark and post-hardening device smoke re-check remain pending once a post-`c626652` APK is installed. |
| **Phase 2B** (`PLAN.md` items 11–15: queue snapshots, transfer, audit, merge, bookmark folders/tags) | **Not implemented** | Modules/tests listed in `PLAN.md` are not yet built. |

**Recommendation for Phase 3:**
- **No Phase 0–2A code defect or deferred item (seek, Connect, Marketplace) blocks Phase 3.**
- **Decision required from owner before starting Phase 3:**
  1. If you want to follow `PLAN.md` strictly in order, implement **Phase 2B** (items 11–15: queue snapshots, transfer, audit, merge) before starting Phase 3.
  2. If you intentionally want to **defer Phase 2B** and move directly to **Phase 3 (Shuffle+ / local discovery)**, Phase 0–1 + Phase 2A are clean enough to start Phase 3 offline work now—with a manual on-device seek check and bounded post-`c626652` smoke check scheduled on the next APK install.
  *(Note: `PLAN.md` item 19 — automatic SponsorBlock seeking in Phase 3 — requires live Spotify 9.2 seek validation before enabling automatic skip, so keep automatic skip gated until seek is verified on device.)*
