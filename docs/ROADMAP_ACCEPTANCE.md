# Phase 0–1 Acceptance Record

Updated 2026-11-18 for `scratch/spotify-920-work`.

## Device and build

- Device: Samsung SM-S928U, Android 17 (API 37), arm64-v8a.
- Spotify: 9.2.0.2053. Spotify Plus diagnostics show version 0.10.0-api2.9.1.94.25.
- The debug APK built and installed in place; Spotify cold-launched without crashing. Existing Spotify data was preserved.
- Latest user-provided diagnostics: extensions running; 28 optional hooks ready, 0 failed; 0 startup operation failures; API-2 19 tracked, 0 setup failures, 0 runtime errors.

## Phase 0 — recovery and compatibility

- Backup export, preview, cancellation, and restore were exercised on device earlier in this validation. The validated backup represented 12 stores and 76 keys; recovery completed and Spotify returned to normal after restart.
- Guarded Spotify 9.2 startup paths avoid the known missing-resource and empty-DexKit crashes. Current Spotify Home, album, artist, Settings/About, and Beautiful Lyrics surfaces have rendered.
- Beautiful Lyrics rendered live timed lines, its timing-offset control, and word-by-word sync control on the phone.
- Spotify still reports **partial validation**. The legacy seek path is skipped when its expected signature is absent. UIAutomator cannot obtain a stable idle tree from Spotify's animated screens, so seek interaction was not validated. Connect discovery stopped at Spotify's nearby-device explanation without changing phone permissions.

## Phase 1 — installed extension suite

The six installed local-suite apps are Listening Stats, Playlist Plus, Queue & Bookmarks+, Shuffle+, Sort Play, and What's That Genre?. Each page was opened and rendered on device; Extension settings also opened. Shuffle+ ordering was previously verified by the user. Marketplace interactions were explicitly deferred and are not required to validate these installed local apps.

Automated checks passed:

- Local-suite regression: 170 tests passed, 0 failed, 0 skipped (Phase 1 validation).
- `python tools/test_phase1_extensions.py`: 1 integration test passed.
- `python -m unittest discover -s tools -p "test_*.py"`: 129 tests passed, 1 skipped.
- Android debug assembly and unit-test tasks passed; the APK verifier and API-2 asset checks passed.

These gates establish that the extension host and tested extension logic pass, and the extension pages render on the phone. They do not claim that every individual control was exercised manually on the device.

## Gate status

- Installed non-Marketplace extension suite: **validated for this release candidate** by automated regression/integration checks and on-device page smoke checks.
- Overall Phase 0–1 compatibility gate: **partial**, because Spotify 9.2 seek-hook behavior and Connect discovery remain unverified. The app's compatibility label accurately reflects that status.

## Phase 2 increment — Liked Songs snapshots and bounded batch metadata recovery

- Added a bounded, account-scoped complete snapshot in the extension Cache area. Two rotating files preserve the last valid snapshot if a replacement write fails; malformed, duplicate, incomplete, cross-account, and over-limit snapshots are ignored. The serialized cache is capped at 8 MiB and 100,000 track entries.
- Snapshot writes serialize in order, reuse active slot reads during metadata merges, preserve multi-artist names and artist URIs, validate account keys across reloads, flush every 100 recovered tracks plus on completion/stop/error, and keep `Load Liked Songs` fast by separating membership reads from explicit metadata recovery.
- Added bounded `extended-metadata/v0/extended-metadata` `TRACK_V4` protobuf batch probing and cancellable recovery (`probeExtendedMetadata` / `enrichMissingMetadata`), defaulting to 50 tracks per request in Playlist Plus and Shuffle+, with current-page / selected-range / bounded 500-track actions, Stop persistence across re-renders, isolated per-track decode error handling, and throttled preview updates.
- Automated P0 + P1 checks in the integrated workspace recorded 207 local-suite tests and 22 extension host preflight tests passing (0 failed, 0 skipped), TypeScript `tsc --noEmit`, suite/Shuffle+ bundle builds, and Android debug assembly + unit tests passing.
- Bounded on-device verification on Samsung SM-S928U (Android 17 / API 37, Spotify 9.2.0.2053):
  - Fast Liked Songs load: Playlist Plus loaded 17,581 entries in 2.498 s (reload 1.782 s); Shuffle+ loaded 17,581 entries in 2.078 s.
  - Bounded metadata recovery and reload persistence: Playlist Plus current-page recovery updated 40/40 tracks (`17,581 -> 17,541` unavailable across reopen), bounded 500-track recovery updated 500 additional tracks (`17,041` unavailable), and Shuffle+ recovered a 20-track selected range (20/20 updated).
  - Owner-verified manual checks (post-QA): the Stop button halts bounded recovery and preserves progress across reopen, and the `Known duration subtotal` displays accurately.
- Still unmeasured / deferred: full-library sweep wall-clock duration, independent HTTP status/request-count capture during bounded recovery runs, and Spotify 9.2 seek-hook and Connect discovery behavior (which remain explicitly deferred/unverified).
