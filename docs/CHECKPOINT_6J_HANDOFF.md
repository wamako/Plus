# Checkpoint 6J Handoff — Combined Offline Verification & Reproducibility

## Independent review and current decision

**6J passed offline. Stop before 6K.** The original inventory and results below are historical. The current evidence supersedes their readiness assessment and counts. Work was on main at `762604027f295b2707d22093d98bbbac21c12cd0`, even with the local origin/main reference. Existing generated assets and user work stayed in place.

### Findings and repairs

- A successful subprocess or stale JUnit directory could previously be counted as success. [The runner](../tools/verify_lyrics_offline.py) requires test evidence, rejects empty or skipped results, forces a fresh Gradle test execution in a unique report directory, checks nine named suites and requires both Java-to-Python tests. A first attempt to route reports produced a green Gradle exit but no fresh XML. The new gate rejected it. Moving the override after Android plugin task configuration resolved this. Both bridge paths now check child exit, including comparison.
- The old combined command omitted tooling tests and fresh regeneration. It now checks those plus contract parity. Use cached Gradle directly to avoid wrapper bootstrap, npm offline and guarded Python backend processes. The Python audit hook rejects non-loopback connections and DNS lookups and records caught violations. This is process-level protection. Gradle and Node rely on offline flags, inspected test paths and mocks. There is no machine-wide egress sandbox.
- The external provider ignored the extension's requested translation language. Explicit and fallback calls in `WordTimedLyrics` now respect that selection, including explicit off. Only absent targets read the native preference. A JVM regression covers disagreeing preferences. Source selection, correction storage, backup and offsets remain unchanged.
- One of 20 repeated backend tests failed with Windows error 10054. With instrumentation, 120 POST handlers sent responses but seven clients lost the status. Buffering alone still lost six of 120. The backend now flushes the denial and gives the peer a bounded 100 ms drain window before the server closes the connection. Removing the premature half-close passed 80 exploratory runs and **120/120** final loopback repeats. A separate deterministic test checks the HTTP bytes, close header, lack of body read and ordering. No retries or suppression. The four-case repeat batch then passed 20/20 plus the new regression.

### Reproduction and results

From the repository root run `python tools/verify_lyrics_offline.py --all`. Use individual group flags for diagnosis. Optional `--json-out` requires a new path. The final run passed all seven groups with **259 tests, zero failures, errors or skips**. Counts exclude exploratory repeats and earlier runs.

| Group | Evidence |
| --- | --- |
| `--environment` | Python 3.12.10, Node 26.13.1, npm 11.20.0, Temurin 21.0.13, cached Gradle 8.14.2 and SDK 35. Docker unavailable. |
| `--backend` | 49 unittest cases via `tests/offline_guard.py`. Includes managed auth, denial, rotation, local indexing, recording ambiguity, content invalidation, provider fallback, comparison, single-flight, language isolation, breaker and rate limits. |
| `--android` | 164 fresh debug JVM cases. 25 external provider, 3 contract, 8 credentials, 4 backup, 65 Phase 5, 6 settings, 15 imported, 13 timed parser and 25 RichSync. Two run the actual Python HTTP service on loopback with synthetic keys and data. |
| `--extension` | Staged Beautiful Lyrics syntax and 7 Node tests for clocks, repeated lines, offsets, language changes, timing owner, cancellation and late callbacks. Tests exercise extracted shipped functions. No handset rendering. |
| `--tooling` | 13 cases from `python -m unittest test_verify_lyrics_offline test_api_advertisement test_wave3_assets -v` under tools. Includes stale XML, missing bridge, skips, failed commands, inventory drift and synthetic audit events. |
| `--contracts` | Response schema matches the documented JSON, package data and entry point declared, static Docker/Compose/Caddy markers present. No full schema engine, wheel installation or container execution. |
| `--reproducibility` | `python tools/rebuild_lyrics_offline.py`, including staged SDK checks, local-suite typecheck and 26 host preflight tests. Also ran `npm run typecheck` and `npm run preflight` offline under extensions/local-suite. |

`git diff --check` passed. Git warned about LF to CRLF in NativeApiDispatch, LocalLyricsAlignment and Phase5LyricsTest. Gradle/Java deprecation warnings remain. The first independent combined run before the final language and denial regressions passed 163 JVM and 48 backend tests.

### Production paths checked

- The authenticated loopback client exercises health, lookup, cached hit, explicit version, throttling, rotation, old-key rejection, a fresh lookup under the new key and revocation. The comparison path keeps the primary recording and fetches a selected alternative. The JVM injects a test key provider and uses loopback transport. Production endpoint restrictions are checked separately.
- The external parser tests reject conflicting identifiers, editions, duration mismatch, ambiguous choices, unsupported schemas and invalid timing. They cover tagged translations, conflicting auxiliary text and line-only timing. Provider tests check correction scope, version-specific offsets, TTL and duration isolation, cancellation before and during a request and preservation of available original lyrics.
- For the repeat experiment use the guarded backend discovery environment and load the following unittest methods five times each. For the denial-only stress test load the first method 120 times. Each iteration opens a fresh test database and server for the denial case.

```text
test_auth_and_access.AuthAndAccessTests.test_auth_admission_and_denied_connection
test_auth_and_access.AuthAndAccessTests.test_rotation_rollback_persistence_and_concurrent_rotation
test_orchestration_and_adapters.OrchestrationAndAdapterTests.test_real_singleflight_and_language_isolation
test_orchestration_and_adapters.OrchestrationAndAdapterTests.test_timeout_and_provider_rpm_are_bounded
```

### Retained input boundary

The rebuild script stages two disposable roots. It copies retained API-2 sources, tools, build versions, installed JS dependencies, local-suite sources and cached upstream inputs. It omits generated Java, staged assets, runtime output, SDK links, local-suite build and ARM64 Node binary. Each root runs `python tools/prepare_api2.py --offline-rebuild --binary-inputs <local-runtime-inputs.zip>` with the pinned archive. Runtime, settings, marketplace and local extensions rebuild. Wave 1 Beautiful Lyrics and Play Next require retained upstream distributions. This demonstrates repeatability given those inputs. It does not compile upstream binaries or recreate missing dependencies. Unrelated runtime, marketplace and native suites and APK-only verification were outside this focused check.

Both fresh inventories and checkout before and after matched by relative path and SHA-256. 267 assets, 118 Java files and one libnode.so total 386. Inventory digest `aeb436e76519433f4c38068d582ee8e8998380264f1d342f7add1cfbc8ae00e1`. Beautiful Lyrics index.js `72ac56780a4a9e90d7ac079efd1f33d09337e8640c9ffd39e08e6eb245195ac3`.

### 6K gate

- Default backend content is local. AMLL accepts authorized local files only. LRCLIB remains disabled by default and used synthetic transport. RichSync and YRC parsing conveys no upstream access. No live provider acceptance. See [6I](CHECKPOINT_6I_HANDOFF.md) for recording, enrichment and source limits.
- Android and the extension share selection and offset logic. External results are excluded from the shared two-minute memory handoff. Independent requests can see changing remote data. Cancellation rejects stale UI results. Server work already in progress can continue to its deadline. JVM test keys cannot establish injected Android Keystore behavior.
- **Next decision** is approval of an isolated host, authorized content and validation plan. Before device work verify the chosen package or container, trusted HTTPS route, private backend listener, proxy redaction, managed credential provisioning, rotation, revocation, backup exclusion and rollback. Keep the proxy closed until explicitly authorized. No public exposure is required by this review.
- Later phone checks should compare both views on the same recording after source, version, translation and offset changes, pause, seek, teardown, track switch and reopen. Include ambiguous versions, denied access, throttling, disconnect, cancellation, Keystore persistence and disable/delete. No deployment, ADB, packaging for installation or phone testing occurred.

---

## Original Antigravity handoff (historical)

## 1. Implementation Inventory (Through Checkpoint 6I)
- **Android / Native:** `WordTimedLyrics.java`, `BeautifulLyricsHook.java`, `ExternalLyricsProvider.java`, `ExternalLyricsCredentialStore.java`, `RichSyncLyrics.java`, `TimedLyricsParser.java`, `TtmlLyrics.java`, `ImportedLyrics.java`, `LyricsSession.java`, `LyricsVersions.java`, `LyricsSourceDialog.java`, `LyricsPlaybackClock.java`, `LyricsOffsetStore.java`, `StorageBackupHelper.java`, `RemoveCreateButtonHook.java`, `beautiful_lyrics_settings_page.xml`.
- **API-2 & Extension:** `tools/prepare_api2.py`, `tools/apply_wave3_updates.py`, `tools/verify_api2_assets.py`, `tools/test_api_advertisement.py`, `tools/test_wave3_assets.py`, `tools/test_lyrics_sync.mjs`.
- **Backend (`services/lyrics-backend/`):** `local_library` (active default), `lrclib` (opt-in, off by default), `amll_ttml` (opt-in local dataset, off by default), `ProviderRegistry`, `ProviderOrchestrator` (single-flight + circuit breakers), `CredentialStore` (PBKDF2-HMAC-SHA256), `BackendCache` (SQLite), `RateLimiter`, `cli.py`, `Dockerfile`, `compose.yaml`, `Caddyfile.example`.
- **Deferred / Research-only:** Musixmatch remote API, NetEase, QQ Music, Kugou, LyricFind, PaxSenix, Megalobiz, BiniLyrics, BetterLyrics.

## 2. Reusable Offline Verification Tooling
Added [verify_lyrics_offline.py](../tools/verify_lyrics_offline.py) and [test_verify_lyrics_offline.py](../tools/test_verify_lyrics_offline.py) supporting `--environment`, `--backend`, `--android`, `--extension`, `--all`, and `--json-out`.

## 3. Exact Offline Verification Results
- **Tooling tests (`python -m unittest test_verify_lyrics_offline test_api_advertisement test_wave3_assets -v`):** **9 passed, 0 failed, 0 skipped**.
- **Combined offline verifier (`python tools/verify_lyrics_offline.py --all`):**
  - `environment`: **PASSED** (`python=True, node=True, sdk=True, docker=False`)
  - `backend`: **PASSED** (all Python backend unit tests)
  - `android`: **PASSED** (**163 tests, 0 failures, 0 errors, 0 skipped** with `PLUS_TEST_PYTHON` set)
  - `extension`: **PASSED** (`node --check` + `tools/test_lyrics_sync.mjs`)
- **`git diff --check`:** Passed (exit code `0`).

## 4. Release Readiness Matrix
| Area | Passed offline | Pending | Blocking issue |
|---|---|---|---|
| Offline implementation (Android + Backend) | Yes (163 JVM + backend + 9 tooling) | Independent Codex review | None offline |
| API-2 & Extension checks | Yes (`node --check` + `test_lyrics_sync.mjs` + `test_wave3_assets`) | — | None offline |
| Docker / Reverse-proxy / TLS | Static files reviewed | `docker compose` build/run, real TLS cert | `docker` not installed |
| Live upstream providers (LRCLIB / AMLL) | Synthetic/mock only | Live endpoint validation | Offline-only gate |
| Android device acceptance (S24 Ultra) | JVM + `MockWebServer` + loopback | Real `AndroidKeyStore`, UI, playback sync | Phone testing deferred |

## 5. Future Checkpoint 6K Preparation (Not Executed)
- **Prerequisites:** Publicly routable HTTPS reverse proxy (Caddy/Nginx/Cloudflare Tunnel) with valid TLS certificate, `PLUS_LYRICS_AUTH_MODE=managed`, operator-issued `plk_...` credential via `plus_lyrics.cli auth create`, and Docker/Python host.
- **Phone acceptance:** Verify `AndroidKeyStore` encryption/decryption inside injected Spotify process, `Test` connection, `Owner.EXTERNAL` offsets, and Now Playing / Beautiful Lyrics sync.

## 6. Repository State & Next Action
- **Branch:** `main @ 762604027f295b2707d22093d98bbbac21c12cd0` (`0` ahead / `0` behind `origin/main`), uncommitted and unpushed.
- **Next action:** **STOP FOR INDEPENDENT CODEX REVIEW BEFORE CHECKPOINT 6K.**
