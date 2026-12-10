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

### Phase 2B — Remaining `PLAN.md` Phase 2 features (intentionally deferred by owner)

Per owner direction on 2026-12-10, `PLAN.md` Phase 2B checklist items (`11–15`) are **intentionally deferred** so Phase 3 (`16–19`) could proceed independently:
- Enhanced bookmark folders/tags/notes/search/dedup/resume and versioned migration (beyond existing `BookmarksStore`).
- Named queue snapshots (`extensions/local-suite/shared/queue-snapshots.mjs`, `extensions/local-suite/tests/roadmap-queue.test.mjs`).
- JSON/CSV/M3U8 collection transfer (`extensions/local-suite/shared/collection-transfer.mjs`, `extensions/local-suite/tests/roadmap-transfer.test.mjs`).
- Playlist audit (`extensions/local-suite/shared/playlist-audit.mjs`).
- Duplicate-aware playlist merge (`extensions/local-suite/shared/playlist-merge.mjs`).
- Batch-like planning after playlist mutation and read-back capability is independently verified (`PLAN.md` item 15).

## APK signing certificate mismatch diagnosis (`2026-12-10`, non-device inspection)

Inspected with `apksigner verify --print-certs` before any Phase 3 device testing (no APK installed, no package uninstalled, no app data cleared, and no replacement keystore generated):

- **Local `app-debug.apk` (`com.lenerd46.spotifyplus`, `versionCode=42`) & workstation `~/.android/debug.keystore`:** `CN=Android Debug, O=Android, C=US`, SHA-256 `0d442eaf59e6e398313191ff15e71e7735e783ee8f1b41bccc9ee2eac41e76c9` (matches `scratch/spotifyplus-module-current.apk` pulled from the phone on 2026-11-16).
- **GitHub Actions CI `SpotifyPlus-Debug-APK` (`com.lenerd46.spotifyplus`, `versionCode=42`):** `CN=Android Debug, O=Android, C=US`, SHA-256 `97f5c1528aa855d3ba33a4e572d7d433d54124de8217d04586a408c700bca012`. Because `app/build.gradle` defines no fixed `signingConfigs.debug`, every `ubuntu-latest` runner generates a fresh ephemeral debug keystore and cannot update an existing installation in place (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
- **Signed `release` variant (`SpotifyPlus-Release-APK` / `app-release.apk`):** Selected in `app/build.gradle` (`14`, `30–49`) only when `SIGNING_KEYSTORE_FILE` (plus `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`) is set in the environment (populated on CI `push` to `main` from `secrets.SIGNING_KEYSTORE_BASE64`). Locally `SIGNING_KEYSTORE_FILE` is unset, so `assembleRelease` produces `app-release-unsigned.apk`. If the phone's standalone `com.lenerd46.spotifyplus` was installed from `SpotifyPlus-Release-APK`, any `app-debug.apk` mismatches it and the release keystore (`SIGNING_KEYSTORE_FILE`) is required to update that standalone package in place.
- **Installed patched Spotify host (`com.spotify.music`, `9.2.0.2053`, `scratch/spotify-current-9.2.0.2053.apk` & `scratch/phase2-p1-device/spotify-original-9.2.0.2053-492-lspatched.apk`):** Uses **integrated/portable non-root LSPatch mode** (`assets/lspatch/config.json`: `"useManager": false`, `"sigBypassLevel": 2`) embedding `assets/lspatch/modules/com.lenerd46.spotifyplus.apk`. Outer APK signer is LSPatch's built-in certificate `CN=xiawanli, OU=aa, O=aa, L=aa, ST=aa, C=CN`, SHA-256 `c081890cf2a1adf13e56d7b50a4f3d8edb35b7c46d6ccc732dd997b7e433be1d`. Installing standalone `com.lenerd46.spotifyplus` does not update the embedded module inside integrated `com.spotify.music`; updating `com.spotify.music` in place (`adb install -r` without clearing data) requires repatching `scratch/spotify-original-9.2.0.2053.apk` with `scratch/lspatch-field-id-fixed.jar --sigbypasslv 2 -m app/build/outputs/apk/debug/app-debug.apk`.

## Phase 3 — Shuffle+ readback/undo, local discovery & collections, and experimental Podcast SponsorBlock (`2026-12-10`)

- **Item 16 — Shuffle+ planned/skipped/observed readback & guarded queue undo (`shared/shuffle.mjs`, `ShufflePlusBridge.java`, `patch-shuffle-sdk.mjs`, `apps/shuffle-plus/index.tsx`):**
  - Preserves verified Fisher-Yates, Artist-spread, Forgotten-weighted, and `"shuffle-write-v1"` journal behavior.
  - Adds `inversePermutation`, `comparePlannedObservedOrder`, atomic read-only `ShufflePlus.readback()` (`shuffleplus.readback` preserving real `ContextTrack.provider()` `"autoplay"`/`"queue"`/`"context"` and full `<= 10,000`-song collection readback), `ShuffleClient.readbackOrder()` (`"Inspect observed playback order"` showing planned, observed, skipped, unexpected, and Autoplay-tail counts without mutating playback), and `ShuffleClient.previewUndo()` (`"Preview undo last queue shuffle"` -> `"Confirm undo queue shuffle"`).
  - Guarded undo refuses `collection` shuffles, already-undone records, and unreviewed `"unknown"`/`"pending"` journals, and verifies live current track URI/UID (including stopped-playback `null` detection) plus 1-for-1 upcoming queue URIs via `ShufflePlus.previewQueue()` before staging a single-use inverse `ShufflePlus.apply` ticket so external/Connect queue changes are never overwritten.
- **Item 17 — Deterministic local taste/radio (`shared/local-discovery.mjs`, `apps/shuffle-plus/index.tsx`, `apps/playlist-plus/index.tsx`):**
  - Pure local scorer (`seededRng`, `recommendLocal`, `recommendLocalWithDiagnostics`, `projectDiscoveryView`) combining local listening history, likes/ratings, cached playlists, genres, recency, and popularity with per-track `"why this track"` explanations (`Why: ...`), recording-variant deduplication (`isrc` + `normalizeTitleArtistKey`), placeholder-title hydration from local stats/ratings, unambiguous mixed-URI/name artist bucketing, artist separation, and configurable artist caps (`maxPerArtist`, default `2`).
- **Item 18 — Six local collections, opt-in explicit/version filters, and artist exclusions (`shared/local-discovery.mjs`, `shared/stats.mjs`, `shared/suite-store.mjs`, `apps/playlist-plus/index.tsx`, `apps/listening-stats/index.tsx`, `shared/phase3-panel.tsx`):**
  - Builds `unplayed_saves`, `rediscoveries`, `highly_rated`, `frequently_skipped` (using burst-safe `StatsBridge` `skipCount` that ignores within-track manual seeks, split same-track pauses, and rapid auto-skip cascades), `bookmarks`, and `long_unheard_favorites`.
  - Shares `@suite/discovery-prefs-v1` across `com.wamako.*` suite apps (`StorageHook.resolvePrefsName`), keeping explicit/version filters **off by default** (`explicitFilter: "off"`, word-boundary `KEYWORD_PRESETS` matching that never false-matches `"Alive"` or `"Live Forever"`) and syncing user-managed artist exclusions across Playlist Plus, Shuffle+ Local Taste Radio, and Queue & Bookmarks+.
- **Item 19 — Experimental Podcast SponsorBlock (`PodcastSponsorSegments.java`, `PodcastSponsorSkip.java`, `SleepTimerHook.java`, `Api2Runtime.java`):**
  - Strictly opt-in (`spotifyplus_sponsorblock`, covered by `StorageBackupHelper`) with explicit external-request privacy disclosure: sends only a 4-hex SHA-256 prefix of 22-char `spotify:episode:` IDs with `service=Spotify` to `sponsor.ajay.app` (never music tracks, music videos, ads, or Spotify tokens/identifiers).
  - Enforces full `videoID` & `service` matching, category filtering, `±3000 ms` dynamic-ad duration-drift guard, `1000 ms` minimum segment, `1000 ms` merge gap, monotonic `PlayerState` `TimestampGuard`, `playbackSpeed`-scaled live position interpolation, bounded 64-entry LRU cache (HTTP `404` cached as empty; transient errors enter a `60 s` cooldown), cancellable `OkHttpClient` calls on episode switch/disable, Data Saver respect, visible segments in the `"Podcast SponsorBlock"` drawer sheet, manual `"Skip"` via `MediaController.TransportControls.seekTo`, and `"Undo last skip"` with segment suppression until playhead exits or episode changes.
  - **Automatic skip remains strictly gated off** (`PodcastSponsorSkip.HOST_SEEK_DEVICE_VERIFIED = false`) until live Spotify `9.2.0.2053` seek is verified on device.

## Automated verification (`2026-12-10` — Phase 3 offline suite)

- `npm.cmd --prefix extensions/local-suite run check`:
  - `test`: **263 passed, 0 failed, 0 skipped** (includes `shuffle.test.mjs` and `roadmap-discovery.test.mjs`).
  - `typecheck`: `tsc --noEmit` **passed**.
  - `build`: all 6 extension bundles (`listening-stats`, `sort-play`, `genres`, `playlist-plus`, `bookmarks-plus`, `shuffle-plus`) **built**.
  - `preflight`: **22 passed, 0 failed, 0 skipped** through the real API-2 `ScriptLoader`.
- `npm.cmd --prefix extensions/local-suite run check:storage-probe`: **4 passed, 0 failed**.
- `node scripting/node_modules/typescript/bin/tsc -p scripting/tsconfig.json --noEmit`: **passed**.
- `python -m unittest discover -s tools -p "test_*.py"`: **130 tests run — OK (1 skipped)** (includes `test_shuffle_engine.py` `shuffleplus.readback` verification).
- `.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease --no-daemon`: **BUILD SUCCESSFUL** (**84 JVM unit tests passed, 0 failed** across 23 test classes including `PodcastSponsorSegmentsTest`).
- `tools/verify_module_apk.py`, `tools/verify_api2_assets.py`, and `tools/verify_variant_addon.py` across `app-debug.apk` and `app-release-unsigned.apk`: **passed**.

*(Automated checks verify offline logic, TypeScript types, host preflight, packaging, and signing certificates; physical-device validation remains required for live Spotify 9.2 seek and repatched LSPatch installation.)*

## Phase 0–3 gate status & remaining device validation

| Scope | Status | Notes |
| --- | --- | --- |
| **Phase 0** (recovery, diagnostics, Spotify 9.2 startup guards) | **Partial (accepted with deferrals)** | Backup/restore, guarded startup, and Home/album/artist/About/Beautiful Lyrics rendering verified on device. Seek (**unverified/deferred**) and Connect (**deferred/unverified**) remain open. |
| **Phase 1** (installed non-Marketplace extension suite & API-2 host) | **Validated (Marketplace deferred)** | 6 local apps rendered on device; `NativeEventDispatcher` FIFO drain and host preflight/CI green. Marketplace remains **deferred/unverified**. |
| **Phase 2A** (Liked Songs snapshots & bounded batch metadata recovery) | **Code & offline-verified; device re-check pending** | Included in current build (`SUITE_SEED_REV = "phase3-discovery-shuffle-0.4.0"`). |
| **Phase 2B** (`PLAN.md` items 11–15: queue snapshots, transfer, audit, merge, bookmark folders/tags) | **Intentionally deferred** | Deferred by owner on 2026-12-10 before starting Phase 3. |
| **Phase 3** (`PLAN.md` items 16–19: Shuffle+ readback/undo, local taste radio, 6 local collections & filters, experimental Podcast SponsorBlock) | **Implemented & offline-verified; device validation pending** | `263` suite + `22` preflight + `4` storage-probe + `130` Python + `84` Gradle JVM tests green; automatic SponsorBlock seek stays gated (`HOST_SEEK_DEVICE_VERIFIED = false`) until Spotify `9.2.0.2053` seek is confirmed on phone. |

**Remaining physical-device validation steps (when ready to test on Samsung SM-S928U):**
1. Repatch `scratch/spotify-original-9.2.0.2053.apk` with `java -jar scratch/lspatch-field-id-fixed.jar scratch/spotify-original-9.2.0.2053.apk -m app/build/outputs/apk/debug/app-debug.apk -o scratch/phase3-device --force --sigbypasslv 2`, verify the outer LSPatch certificate (`c081890c...`) and `tools/verify_lspatched_package.py`, and update in place via `adb install -r` without uninstalling or clearing Spotify data.
2. In **Shuffle+**, apply a queue shuffle, tap **Inspect observed playback order** to confirm live planned/observed alignment, then tap **Preview undo last queue shuffle** -> **Confirm undo queue shuffle** to verify pre-shuffle queue restoration (and verify undo refuses if a song is manually added to Queue first).
3. In **Playlist Plus**, **Shuffle+** (`Local Taste Radio`), **Listening Stats**, and **Queue & Bookmarks+**, verify `Local Taste Radio` (`Why: ...` reasons & artist cap), all six local collections, opt-in explicit/version filters, and artist exclusions.
4. Exercise manual lyric-line seek and **Podcast SponsorBlock** (`Plus drawer -> Podcast SponsorBlock`): opt in, tap **Check episode segments now** on a podcast episode with community segments, test manual **Skip** (`MediaController.TransportControls.seekTo`) and **Undo last skip**, and confirm seek reliability on Spotify `9.2.0.2053` before flipping `HOST_SEEK_DEVICE_VERIFIED`.
