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
  - Adds `inversePermutation`, `comparePlannedObservedOrder`, atomic read-only `ShufflePlus.readback()` (`shuffleplus.readback` preserving `currentPresent`, `currentUri`, `currentUid`, real `ContextTrack.provider()` `"autoplay"`/`"queue"`/`"context"`, and full `<= 10,000`-song collection readback), `ShuffleClient.readbackOrder()` (`"Inspect observed playback order"` showing planned, observed, skipped, unexpected, Autoplay-tail counts, and `"occurrence order"` vs `"URI order only"` basis without mutating playback), and `ShuffleClient.previewUndo()` (`"Preview undo last queue shuffle"` -> `"Confirm undo queue shuffle"`).
  - Atomic readback treats an empty `currentUri` (`currentPresent: false`) as stopped playback and never backfills from a separate stale `Player` read; exact occurrence order is claimed only when native occurrence UIDs are verified across the active track and upcoming window (`"URI order only"` otherwise, including collection shuffles).
  - Guarded undo fails closed when playback state is missing, unreadable, stopped, or changed, refuses `collection` shuffles, already-undone records, unreviewed `"unknown"`/`"pending"` journals, and older history records lacking occurrence identities, and validates live `currentUri`/`currentUid` plus 1-for-1 upcoming `(uri, uid, isQueued)` occurrence identities against the exact `ShuffleEngine.Snapshot` (`shuffleplus.queue`) used to issue the single-use inverse `ShufflePlus.apply` ticket (detecting duplicate-URI swaps/replacements and post-preview edits via `SP_SHUFFLE_STALE_ORDER`).
- **Item 17 — Deterministic local taste/radio (`shared/local-discovery.mjs`, `apps/shuffle-plus/index.tsx`, `apps/playlist-plus/index.tsx`):**
  - Pure local scorer (`seededRng`, `recommendLocal`, `recommendLocalWithDiagnostics`, `projectDiscoveryView`) combining local listening history, likes/ratings, cached playlists, genres, recency, and popularity with per-track `"why this track"` explanations (`Why: ...`), recording-variant deduplication (`isrc` + `normalizeTitleArtistKey`), placeholder-title hydration from local stats/ratings, unambiguous mixed-URI/name artist bucketing, artist separation, and shared configurable artist caps (`maxPerArtist`, default `2`, honored and persisted across `Shuffle+` and `Playlist Plus` via `@suite/discovery-prefs-v1`).
- **Item 18 — Six local collections, opt-in explicit/version filters, and artist exclusions (`shared/local-discovery.mjs`, `shared/stats.mjs`, `shared/suite-store.mjs`, `apps/playlist-plus/index.tsx`, `apps/listening-stats/index.tsx`, `shared/phase3-panel.tsx`):**
  - Builds `unplayed_saves`, `rediscoveries`, `highly_rated`, `frequently_skipped` (using occurrence-aware `ListeningTracker` + `StatsBridge` `skipCount` that evaluates continuous track occurrences split by a pause together—bounded across snapshot reloads via explicit persisted `pausedSession` timing/position state so stale or ambiguous UID-less cold-start replays open new occurrences—keeps repeat plays or distinct-UID occurrences of the same URI distinct, and preserves within-track manual-seek and rapid auto-skip cascade guards), `bookmarks`, and `long_unheard_favorites`.
  - Shares `@suite/discovery-prefs-v1` across `com.wamako.*` suite apps (`StorageHook.resolvePrefsName`), keeping explicit/version filters **off by default** (`explicitFilter: "off"`, word-boundary `KEYWORD_PRESETS` matching that never false-matches `"Alive"` or `"Live Forever"`), and uses `subscribeDiscoveryPrefs` (with full unmount/unload cleanup) so artist exclusions and preferences saved in `Queue & Bookmarks+` immediately refresh already-open `Playlist Plus` and `Shuffle+` views.
- **Item 19 — Experimental Podcast SponsorBlock (`PodcastSponsorSegments.java`, `PodcastSponsorSkip.java`, `SleepTimerHook.java`, `Api2Runtime.java`):**
  - Strictly opt-in (`spotifyplus_sponsorblock`, covered by `StorageBackupHelper`, disabled by default) with explicit external-request privacy disclosure: sends only a 4-hex SHA-256 prefix of 22-char `spotify:episode:` IDs with `service=Spotify` to `sponsor.ajay.app` (never music tracks, music videos, ads, or Spotify tokens/identifiers).
  - Enforces full 22-char `videoID` matching, accepts omitted `service` on hash-prefix responses while rejecting present `null`, empty, non-string, or explicit non-Spotify `service` values, enforces category filtering, `±3000 ms` dynamic-ad duration-drift rejection, `1000 ms` minimum segment, `1000 ms` merge gap, monotonic `PlayerState` `TimestampGuard`, `playbackSpeed`-scaled live position interpolation, bounded 64-entry LRU cache (HTTP `404` cached as empty; transient errors enter a `60 s` cooldown), cancellable `OkHttpClient` calls on episode switch/disable, and Data Saver respect.
  - **When manual Skip is safe vs automatic skip duration requirement:** Manual Skip may be offered in the `"Podcast SponsorBlock"` drawer sheet for category-matched episode segments that do not violate `±3000 ms` duration tolerance; rows lacking positive `videoDuration` metadata are labeled `(duration unverified)` so the listener can check timestamps against dynamic-ad drift before tapping manual Skip. Automatic skip strictly requires positive duration evidence on both the active episode and candidate segment (`episodeDurationMs > 0` and `videoDurationMs > 0` within `±3000 ms`).
  - **Confirmed seek & retryable Undo lifecycle (`SkipCoordinator`):** Neither manual Skip nor automatic skip records an `AppliedSkip` or reports success until a fresh `PlayerState` observation on the same episode confirms actual playhead movement outside the unseeked natural-playback trajectory and within the expected post-seek landing window (preventing ignored seeks reached via normal linear playback from false-confirming, and enforcing strictly one auto-skip attempt per segment pass). Timeouts, transport rejections, and episode changes clear pending attempts without reporting success. Undo consumes `lastAppliedSkip` only after fresh playback confirmation near `fromPositionMs` (keeping failed/timed-out Undo attempts retryable while on the same episode) and suppresses the undone segment until the playhead exits `[startMs - 1500, endMs)` or the episode changes.
  - **Automatic skip remains strictly gated off** (`PodcastSponsorSkip.HOST_SEEK_DEVICE_VERIFIED = false`) until live Spotify `9.2.0.2053` seek is verified on device.

## Automated verification (`2026-12-10` — Phase 3 post-audit offline suite)

- `npm.cmd --prefix extensions/local-suite run check`:
  - `test`: **268 passed, 0 failed, 0 skipped** (includes hardened `shuffle.test.mjs` and `roadmap-discovery.test.mjs`).
  - `typecheck`: `tsc --noEmit` **passed**.
  - `build`: all 6 extension bundles (`listening-stats`, `sort-play`, `genres`, `playlist-plus`, `bookmarks-plus`, `shuffle-plus`) **built**.
  - `preflight`: **23 passed, 0 failed, 0 skipped** through the real API-2 `ScriptLoader` (including simultaneous mounted `Queue & Bookmarks+`, `Playlist Plus`, and `Shuffle+` cross-sandbox refresh and unload cleanup).
- `npm.cmd --prefix extensions/local-suite run check:storage-probe`: **4 passed, 0 failed**.
- `python -m unittest discover -s tools -p "test_*.py"`: **130 tests run — OK (129 passed, 0 failed, 1 skipped)** (includes `test_shuffle_engine.py` `shuffleplus.queue` and `shuffleplus.readback` snapshot identity verification).
- `.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease --no-daemon`: **BUILD SUCCESSFUL** (**88 JVM unit tests passed, 0 failed, 0 skipped** across 23 test classes including `PodcastSponsorSegmentsTest` fake-player/clock `SkipCoordinator` harness).
- `tools/verify_module_apk.py`, `tools/verify_api2_assets.py`, and `tools/verify_variant_addon.py` across `app-debug.apk` and `app-release-unsigned.apk`: **passed**.

*(Automated checks verify offline logic, TypeScript types, host preflight, packaging, and signing certificates; physical-device validation remains required for live Spotify 9.2 seek and repatched LSPatch installation.)*

## Phase 0–3 gate status & remaining device validation

The table and checklist below describe the December 10 baseline. See the December 15 follow-up at the end of this document for subsequent phone results and current deferrals.

| Scope | Status | Notes |
| --- | --- | --- |
| **Phase 0** (recovery, diagnostics, Spotify 9.2 startup guards) | **Partial (accepted with deferrals)** | Backup/restore, guarded startup, and Home/album/artist/About/Beautiful Lyrics rendering verified on device. Seek (**unverified/deferred**) and Connect (**deferred/unverified**) remain open. |
| **Phase 1** (installed non-Marketplace extension suite & API-2 host) | **Validated (Marketplace deferred)** | 6 local apps rendered on device; `NativeEventDispatcher` FIFO drain and host preflight/CI green. Marketplace remains **deferred/unverified**. |
| **Phase 2A** (Liked Songs snapshots & bounded batch metadata recovery) | **Code & offline-verified; device re-check pending** | Included in current build (`SUITE_SEED_REV = "phase3-discovery-shuffle-0.4.0"`). |
| **Phase 2B** (`PLAN.md` items 11–15: queue snapshots, transfer, audit, merge, bookmark folders/tags) | **Intentionally deferred** | Deferred by owner on 2026-12-10 before starting Phase 3. |
| **Phase 3** (`PLAN.md` items 16–19: Shuffle+ readback/undo, local taste radio, 6 local collections & filters, experimental Podcast SponsorBlock) | **Implemented & post-audit offline-verified; S24 Ultra phone verification pending** | `268` suite + `23` preflight + `4` storage-probe + `129/130` Python (1 OS-gated skip) + `88` Gradle JVM tests green; automatic SponsorBlock seek stays gated (`HOST_SEEK_DEVICE_VERIFIED = false`) until Spotify `9.2.0.2053` seek is confirmed on phone. |

**Remaining physical-device validation steps (Samsung Galaxy S24 Ultra `SM-S928U`, Spotify `9.2.0.2053`):**
1. Repatch `scratch/spotify-original-9.2.0.2053.apk` with `java -jar scratch/lspatch-field-id-fixed.jar scratch/spotify-original-9.2.0.2053.apk -m app/build/outputs/apk/debug/app-debug.apk -o scratch/phase3-device --force --sigbypasslv 2`, verify the outer LSPatch certificate (`c081890c...`) and `tools/verify_lspatched_package.py`, and update `com.spotify.music` in place via `adb install -r` without uninstalling or clearing Spotify data.
2. In **Shuffle+**, apply a queue shuffle with duplicate-URI entries, tap **Inspect observed playback order** to confirm `"confirmed (occurrence order)"`, verify **Preview undo last queue shuffle** fails closed if duplicate-URI entries are reordered or playback stops, and confirm valid Undo restores the exact pre-shuffle queue.
3. With **Playlist Plus** open, exclude an artist from **Queue & Bookmarks+** (or verify a saved `maxPerArtist` cap in **Shuffle+ -> Local Taste Radio**) and confirm live view refresh and pause-split listening accuracy.
4. **Podcast SponsorBlock seek & auto-skip verification checklist (a toast alone is insufficient evidence — verify actual Spotify scrubber/playhead movement and audio jump at each step):**
   - **Manual Skip & confirmed playhead movement:** On an opted-in podcast episode with known SponsorBlock segments, tap **Skip** and verify Spotify's player scrubber and `Position:` readout advance to `targetPositionMs` before `"Skipped … (confirmed)"` and the Undo button appear.
   - **Undo without immediate reskipping:** Tap **Undo last skip** and verify the playhead jumps back to `fromPositionMs`, `"Undo"` is consumed only after playhead arrival, and the segment stays labeled `(suppressed until exit)` while playback advances across the segment without re-skipping.
   - **One automatic skip per segment (gated validation build only after manual seek passes):** In a local validation build testing the gated auto-skip path on segments with positive `±3s` duration evidence, confirm entering `[startMs, endMs)` triggers **at most one** automatic seek to `endMs` (no seek loop or double-jump), Undo returns cleanly to `fromPositionMs` without immediate reskipping until the playhead exits `>= endMs`, and switching to another episode resets suppression and Undo state before flipping `HOST_SEEK_DEVICE_VERIFIED` in source.


### S24 Ultra Phase 3 follow-up

The owner confirmed Shuffle+, Local Discovery, and Listening Stats on the Samsung Galaxy S24 Ultra (SM-S928U, Spotify 9.2.0.2053). In the previous build, most tested podcast episodes returned HTTP 404 and offered no Skip or Undo. A 404 or an empty matching response indicates no community segments were found for that episode.

The Podcast SponsorBlock sheet now explains the empty state, offers manual jumps to available community highlights, and supports reviewing and submitting a marked range or highlight. Sharing requires its own opt-in and a confirmation for each submission. It sends the full episode ID and a separate random contributor ID. Lookup continues to send a four-character hash prefix. Production automatic skipping stays gated off.

Pending phone checks for this revision:

1. Check a podcast episode with no community entries. Confirm the empty-state explanation and absence of Skip/Jump and Undo before a seek.
2. On an episode with a community highlight, tap **Jump to Highlight**, verify actual movement, and verify Undo returns to the previous position. Confirm highlights never trigger automatic jumps.
3. On an episode with a community skip range, verify actual Skip and Undo playhead movement, retry behavior when a seek is unconfirmed, and suppression after Undo.
4. Verify sharing starts disabled regardless of lookup state. Check the disclosure, range and highlight previews, cancellation, and that changing episodes invalidates a draft. Submit only a genuine, correctly marked contribution with explicit confirmation. Verify the response and refresh behavior.

### S24 Ultra follow-up — 2026-12-15

The following observations supplement the earlier offline results and owner-reported smoke checks. They do not establish that every Phase 3 edge case or the exact current working-tree build has been validated.

- **Liked Songs:** On the installed Spotify 9.2 build, a live refresh of 17,582 saved tracks completed with a reported read time of 2,341 ms. A bounded current-page request recovered metadata for 40 of 40 requested tracks and reported the snapshot saved. After closing and reopening Playlist Plus and completing the live refresh, the unavailable count remained 40 lower (17,542), consistent with preservation of the recovered metadata. A subsequent bounded 500-track recovery completed; another bounded 30-track run also completed and reported its snapshot saved. Stop interruption and the associated partial-result persistence were not observed: the bounded runs finished before Stop was reached. No uncapped metadata recovery was run.
- **Shuffle+ guard:** Previewing Undo for an older queue shuffle reported that playback had advanced or changed externally and blocked Undo to avoid overwriting those changes. This does not validate a duplicate-occurrence swap, a post-preview stale ticket, or successful queue restoration. The owner previously reported Shuffle+ working generally.
- **Local Taste Radio:** Changing the Shuffle+ per-artist cap from 2 to 3 persisted after closing and reopening Shuffle+; the original cap of 2 was restored. Cross-extension synchronization and live refresh of a mounted Playlist Plus view were not established by this check. The owner previously reported Local Discovery and Listening Stats working generally.
- **Podcast SponsorBlock:** The empty-state explanation and separately disabled sharing opt-in/disclosure were inspected. On an episode with a community sponsor segment marked duration-unverified, manual Skip moved the playhead from approximately 2:28 to 0:51 and was reported confirmed; Undo returned the playhead to approximately 2:28 and was reported confirmed. This is evidence for manual seek and Undo, not automatic skipping or suppression during traversal of an active segment. No community test submission was sent.
- **Deferred or unverified:** Automatic podcast skipping is deferred by the owner and the production gate remains false. Highlight Jump and Undo need an episode with a matching community highlight. Failed-seek retry, Undo suppression while playing through the segment, genuine segment submission and cache refresh, duplicate-queue readback and successful/stale Undo, cross-extension preference refresh, pause-split listening accuracy, and the post-hardening metadata Stop interruption still need targeted phone checks. Phase 2B, Connect, Marketplace, and the separate Beautiful Lyrics seek path remain deferred as previously documented.
