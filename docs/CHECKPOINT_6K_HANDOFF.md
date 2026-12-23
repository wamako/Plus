# Checkpoint 6K Handoff — Hosting, HTTPS & Authorized Live-Provider Validation

## Independent review

**Stop before 6L.** The original report below is historical. Its proxy assertions matched comments in a site that only returned 403. Its CI smoke test expected anonymous success on managed health. The container probe accepted 401 even when no client could authenticate. Docker and Caddy are absent here, so runtime hosting and HTTPS remain pending.

### Changes and evidence

- The site still denies access by default. Optional Caddy snippets restrict methods and paths, remove cookies and the Forwarded header, and bound lookup size and upstream timeouts. The static tests ignore comments. They cannot prove syntax, automatic HTTPS, effective routing or log redaction. See the [hosting checklist](../services/lyrics-backend/README.md).
- Managed CLI startup now requires an active key. Bootstrap before restart. An empty, expired or revoked set fails startup. The CLI rejects database paths in either configured library before creating credentials. Unsafe URL prefixes fail validation. The container probe checks the database and local Bearer challenge. Only an authenticated request proves access to the intended route.
- CI uses guarded Python discovery and a disposable Compose project. Its revised smoke test provisions a temporary key and requires both 401 and authenticated 200. This workflow was inspected locally and has not run in Docker. Removing the fixed container name avoids name conflicts. Multiple installations still require distinct ports and volumes.
- The JVM bridge runs actual managed HTTP calls on loopback with a test key provider. Optional LRCLIB transport is synthetic, AMLL uses local files and the local library is the default. Remote authorization and coverage remain unknown. No live request or deployment occurred.
- Recording checks preserve edition metadata, reject conflicting Spotify IDs and use a 2,000 ms duration tolerance. Corrections are scoped to the external service. The backend caches local-only results with recording, language, version and revision context. Optional providers bypass that cache. Tests cover ambiguity, line and supplied word timing, cancellation, late results, offsets and both views' shared selection logic. They cannot prove visible playback synchronization or Android Keystore behavior.

### Independent offline results

`python tools/verify_lyrics_offline.py --all` exited 0 with **267 tests, zero failures and zero skips**. Counts were 57 backend, 164 JVM including both Python bridges, 7 extension, 13 tooling and 26 host. Environment, schema parity and static configuration passed. After CI, Compose and test refinements, `python tools/verify_lyrics_offline.py --backend --contracts` passed again with 57 backend tests. The repeat is excluded from the total. Python network guards cover backend and bridge processes. Gradle and npm use offline settings, without a system-wide network sandbox.

Both isolated builds reproduced the checkout before and after by path and SHA-256 across 386 files. Digest `aeb436e76519433f4c38068d582ee8e8998380264f1d342f7add1cfbc8ae00e1`. The [6J retained input boundary](CHECKPOINT_6J_HANDOFF.md) applies, including installed JS dependencies, pinned binaries and upstream Wave 1 and Play Next distributions. No prior staged outputs were used as build inputs.

Review state was main at the HEAD below, 20 modified and 85 untracked files, no staged changes, commit or push. Git reported three LF to CRLF warnings. No ADB or phone testing.

### Decision before 6L

Validate the image and volume permissions on an approved Docker host. Validate the Caddy configuration, private listener, trusted HTTPS origin, denial and authenticated lookup, credential rotation and rollback. Obtain separate approval for any live provider and permitted metadata. Keep that provider disabled while approval is pending. Phone work requires a separate go-ahead. Later compare both views after seek, correction, source change, offset change, language change, cancellation and reopen.

## Original Antigravity report

## 1. Status Summary
- **Hosting & reverse-proxy static validation:** **PASSED** (`test_deployment_readiness.py` + `contracts` check).
- **Docker container build/runtime:** **PENDING** (`docker` CLI is not installed in this environment).
- **Trusted HTTPS / public reverse-proxy validation:** **PENDING** (no authorized public domain/TLS certificate available in this offline environment; `Caddyfile.example` statically verified without `tls internal`).
- **Authorized live-provider validation:** **PENDING** (no authorized live provider credentials supplied; no undocumented endpoints used).
- **Offline verification & API-2 reproducibility:** **PASSED** (`python tools/verify_lyrics_offline.py --all`, exit code `0`).

## 2. Exact Verification Results
Command:
```powershell
python tools/verify_lyrics_offline.py --all
```
Results:
- `environment`: **PASSED** (`Cached prerequisites present, Docker available=False`)
- `backend`: **PASSED** (**53 tests passed**, 0 failed, 0 skipped, including `test_deployment_readiness.py`)
- `android`: **PASSED** (**164 JVM tests** including both Python bridge cases, 0 failed, 0 skipped)
- `extension`: **PASSED** (JS syntax check + **7 synchronization tests**)
- `tooling`: **PASSED** (**13 tests passed**)
- `contracts`: **PASSED** (Schema parity, package metadata, and static container markers)
- `reproducibility`: **PASSED** (Two clean builds match checkout across **386 files**, **26 host tests**, tree SHA-256 `aeb436e76519433f4c38068d582ee8e8998380264f1d342f7add1cfbc8ae00e1`)
- `git diff --check`: **PASSED** (exit code `0`)

## 3. Remaining Requirements Before Phone Testing (Checkpoint 6L)
1. Build and run `services/lyrics-backend` in Docker on a host with Docker installed (`compose.yaml`: non-root `appuser`, `:ro` library mount, `127.0.0.1:8787`).
2. Place behind a publicly routable HTTPS reverse proxy (e.g., Caddy with a real domain/TLS certificate) with `PLUS_LYRICS_AUTH_MODE=managed`.
3. Provision a client credential (`python -m plus_lyrics.cli auth create --label <device>`).
4. Execute the S24 Ultra phone acceptance matrix (`AndroidKeyStore` encryption/decryption, `Test` connection, `Owner.EXTERNAL` offsets, Now Playing & Beautiful Lyrics sync).

## 4. Repository State
- **Branch:** `main @ 762604027f295b2707d22093d98bbbac21c12cd0` (`0` ahead / `0` behind `origin/main`).
- **Uncommitted / unpushed:** All changes remain uncommitted and unpushed. No ADB, APK packaging, live provider calls, or phone testing occurred.
- **Next action:** **STOP FOR REVIEW BEFORE PHONE TESTING OR CHECKPOINT 6L.**
