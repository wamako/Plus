# Checkpoint 6G Handoff — Self-Hosted External Lyrics Backend

## Independent review — current status

**Offline review complete. Stop before 6H.** The original report below is historical. No change to Android production code. Only the local adapter exists. The standard-library server is for controlled local use. Deployment, access controls, TLS, Docker runtime and phone acceptance remain open.

### Findings and fixes

- The original 16-test run produced two Windows connection resets. Repeated runs showed responses being prepared before the client received a reset. Respecting HTTP/1.1 connection lifetime, including for GET on the lookup route, resolved the failures in two consecutive final runs. Connections have a 3.5-second default deadline. Admission now precedes thread creation. Saturated connections may be closed. Socket expiry does not forcibly terminate running Python code. The local provider uses bounded database lock waits. No slow upstream adapter was exercised.
- Removed request-line logging, bounded limiter state, tightened JSON/UTF-8 and request field validation, limited serialized responses and exposed the request and response schemas through OpenAPI. The response schema is compared with the 6F documentation in tests. No independent full JSON Schema validator was run.
- The client always sends a Spotify track ID. Missing identity fields and empty explicit versions are invalid. Matching preserves editions and checks identifiers including supplied TTML hints. Multiple matches stay ambiguous. A pinned version must still match. Python and Java Unicode case handling can differ. The Android parser remains the final check.
- Corrected RichSync seconds, absolute rounding, fragment equality and line fallback. Tightened inline LRC, mixed precision, TTML nesting and bounds, YRC intervals and optional LRC alignment across formats. Unsupported auxiliary data is omitted. Uncommon TTML profiles and Android's expanded model size limit can still cause client rejection.
- Rebuild and startup now reject invalid indexes. Revision keys cover the manifest, base and auxiliary content. Rebuilds invalidate hits and misses. Explicit zero client TTL survives nonzero defaults. Cache payload bytes and entry count are bounded. SQLite also holds a persistent copy of indexed lyrics. Cache clearing does not remove the library index. Protect the database and use a trusted, stable read-only library while indexing. Windows denied symlink creation, so the escape test used an NTFS junction. Unix symlinks were not exercised here.
- The original Android test did not assert translation or romanization. The amended test verifies both and adds plain Unicode and YRC. A Python test compares live loopback responses to the shared fixtures across all six formats and ambiguity. JVM tests use MockWebServer. Error fixtures cover client mappings, including synthetic quota and territory responses that the local library does not produce.
- Compose now uses a named data volume, a read-only root and a process limit. The example proxy denies access until configured. No Docker executable was available. Existing bind-mount data stays untouched. Review volume migration before changing an existing installation.

### Verification

Python 3.12.10 passed 30 tests twice, with no failures, errors or skips. The 28 JVM tests passed with no failures, errors or skips (25 provider and 3 interoperability). Java tests used local HTTP only. Gradle reported deprecations and Git reported existing LF/CRLF warnings. The CLI commands below used the example library and a temporary database. Validation and both builds indexed seven versions. No public deployment, live provider lookup, phone testing, APK preparation, commits or pushes.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsBackendContractTest" --console=plain
git diff --check
Set-Location services/lyrics-backend
$env:PYTHONPATH=(Resolve-Path src).Path
python -m unittest discover -s tests
# CLI subprocesses used a fresh temporary PLUS_LYRICS_DB_PATH and PLUS_LYRICS_LIBRARY_DIR=examples/library
python -m plus_lyrics.cli validate
python -m plus_lyrics.cli index
python -m plus_lyrics.cli list
python -m plus_lyrics.cli inspect synth-track1-lrc-v1
python -m plus_lyrics.cli reindex
python -m plus_lyrics.cli cache-stats
python -m plus_lyrics.cli cache-clear
```

**Next review.** Review the local service and its data retention before authorizing 6H. Synthetic IDs below are fixture identifiers only. Future phone tests require separately authorized service access and matching playable recordings with authorized data.

## Historical implementation report

## 1. Initial Repository State
- **Branch:** `main`
- **HEAD:** `762604027f295b2707d22093d98bbbac21c12cd0`
- **Upstream:** `0` ahead / `0` behind `origin/main`
- **Baseline:** `19` modified files (`+2190 / -625`) and `37` status entries (`18` untracked) from Checkpoints `4.1`–`6F`.

## 2. Preserved Pre-Existing Changes
All uncommitted and untracked work from Checkpoints `4.1`–`6F` (including `ExternalLyricsProvider.java`, `ExternalLyricsProviderTest.java`, `WordTimedLyrics.java`, `RichSyncLyrics.java`, `TimedLyricsParser.java`, `docs/CHECKPOINT_6F_HANDOFF.md`, etc.) was preserved intact. No existing Android production code required modification.

## 3. Files Created and Modified for 6G
### Created
- `services/lyrics-backend/pyproject.toml`, `.env.example`, `.gitignore`, `.dockerignore`, `README.md`
- `services/lyrics-backend/Dockerfile`, `compose.yaml`, `Caddyfile.example`
- `services/lyrics-backend/src/plus_lyrics/__init__.py`, `config.py`, `models.py`, `formats.py`, `matching.py`, `cache.py`, `security.py`, `service.py`, `server.py`, `cli.py`
- `services/lyrics-backend/src/plus_lyrics/providers/__init__.py`, `base.py`, `local.py`
- `services/lyrics-backend/examples/library/` — synthetic library (`track1` LRC + `es` translation + romanization, `track2` dual LRC/ESLRC versions, `track3` TTML, `track4` RichSync)
- `services/lyrics-backend/tests/` — `test_health_and_api.py`, `test_matching_and_versions.py`, `test_formats_and_translations.py`, `test_library_cache_security.py`, `fixtures/contract-fixtures.json`
- `app/src/test/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsBackendContractTest.java`
- `docs/CHECKPOINT_6G_HANDOFF.md`

### Modified
- `PLAN.md`, `docs/PHASE5_SOURCE_RESEARCH.md`, `docs/ROADMAP_ACCEPTANCE.md`

## 4. Backend Architecture & Directory Map
- `config.py`: Env-driven `BackendConfig` (defaults to `127.0.0.1:8787`, `256 KiB` response cap, `client_cache_default_ttl_seconds=0`).
- `models.py`: `parse_strict_json` (rejects duplicate keys, malformed UTF-8, depth `> 32`), `LookupRequest`, `LookupResponse`, `CandidateSummary`.
- `formats.py`: Server-side validation for `ttml`, `lrc`, `eslrc`, `yrc`, `richsync`, `plain` + `validate_auxiliary_lrc`.
- `matching.py`: Conservative `matches_recording()` (`±2,000 ms`, exact Spotify ID, edition-sensitive title/artist/album).
- `providers/local.py`: `LocalLibraryProvider` indexing `*.meta.json` into SQLite with path-traversal and symlink-escape rejection.
- `cache.py`: `BackendCache` in SQLite with controllable clock, LRU eviction, and no caching of transient/error/ambiguous responses.
- `security.py`: `RateLimiter` and `verify_bearer_token` (disabled by default for 6F compatibility).
- `service.py` & `server.py`: `LyricsLookupService` and `ThreadingHTTPServer` handling `/v1/health`, `/v1/lyrics/lookup`, `/v1/openapi.json`, and `BASE_PATH`.
- `cli.py`: `validate`, `index`, `reindex`, `list`, `inspect`, `cache-stats`, `cache-clear`, `serve`.

## 5. API Contract Compatibility
Matches [EXTERNAL_LYRICS_PROVIDER_API.md](EXTERNAL_LYRICS_PROVIDER_API.md) and `ExternalLyricsProvider.java`:
- `GET /v1/health` returns `{schemaVersion: 1, status: "ok", providerName}`.
- `POST /v1/lyrics/lookup` accepts `schemaVersion`, `spotifyTrackId`, `title`, `artist`, `album`, `durationMs`, optional `translationLanguage`, optional `versionId`.
- Returns all 11 documented outcomes, enforces the `262,144`-byte serialized response limit, and omits `candidates` on single `HIT` or caps `candidates` at 20 on `AMBIGUOUS`.

## 6. Implemented Provider Capabilities
- **Local Library Provider:** Indexes `*.meta.json` manifests and `.ttml`, `.lrc`, `.eslrc`, `.yrc`, RichSync JSON, and plain `.txt` files.
- No unofficial remote adapters (no scraping, no unofficial Musixmatch/NetEase/Kugou/QQ clients).

## 7. Local Library Setup Instructions
Place `<name>.meta.json` and lyric files in `PLUS_LYRICS_LIBRARY_DIR`, then run:
```powershell
$env:PYTHONPATH = (Resolve-Path services/lyrics-backend/src).Path
python -m plus_lyrics.cli validate
python -m plus_lyrics.cli index
python -m plus_lyrics.cli serve
```

## 8. Recording Matching & Version Selection Rules
- Contradictory `spotifyTrackId` always fails.
- Edition markers (`(Live)`, `(Remastered)`, `(Remix)`, etc.) are preserved; title/artist/album must match (trimmed, case-insensitive).
- Duration must be within inclusive `±2,000 ms`.
- Multiple matches return `AMBIGUOUS` with candidate summaries (no `content`); explicit `versionId` retrieves only that version and revalidates recording identity (`MISMATCH` on mismatch, `MISS` if unknown).

## 9. Translation & Timing Behavior
- Preserves supplied `word` / `line` / `plain` precision; never synthesizes word timestamps.
- Rejects TTML `<!DOCTYPE` / `<!ENTITY` and nesting `> 32`.
- Returns translations only when `translationLanguage` is explicitly requested and matches an explicit `language` tag; validates auxiliary LRC timestamps against base lines.

## 10. Security & Privacy Decisions
- **Offline stack constraint:** `fastapi`, `pydantic`, `uvicorn`, `httpx`, and `pytest` were unavailable offline; implemented with Python 3.12 stdlib (`ThreadingHTTPServer`, `sqlite3`, `unittest`).
- Default bind is `127.0.0.1`; no request-body or lyrics logging; no filesystem paths in responses; `Connection: close` + bounded `Content-Length`.
- Credential-free by default (matching 6F independent review); optional `PLUS_LYRICS_AUTH_ENABLED` / `PLUS_LYRICS_AUTH_TOKEN` is disabled by default.

## 11. Cache & Retention Behavior
- SQLite `response_cache` keyed by `(provider_id, spotifyTrackId, title, artist, album, durationMs, versionId, translationLanguage, content_revision, config_revision)`.
- Never caches `INVALID`, `UNSUPPORTED`, `AMBIGUOUS`, `DENIED`, `RESTRICTED`, `RATE_LIMITED`, `QUOTA`, `TRANSIENT`, or `MISMATCH`.
- `cacheTtlSeconds` returned to Plus defaults to `0` unless explicitly authorized in the sidecar manifest.

## 12. Docker & Reverse-Proxy Preparation
- `Dockerfile` (non-root `appuser`, `HEALTHCHECK` on `/v1/health`), `compose.yaml` (`127.0.0.1:8787`, `:ro` library mount, `mem_limit: 256m`), and `Caddyfile.example` provided. **Not executed offline.**

## 13. Exact Test Commands & Results
1. **Python unit tests (16 passed, 0 failed, 0 skipped):**
   ```powershell
   python -m unittest discover -s services/lyrics-backend/tests -v
   ```
2. **CLI validation (5 valid, 0 errors):**
   ```powershell
   $env:PYTHONPATH=(Resolve-Path services/lyrics-backend/src).Path
   $env:PLUS_LYRICS_LIBRARY_DIR=(Resolve-Path services/lyrics-backend/examples/library).Path
   python -m plus_lyrics.cli validate
   ```
3. **Loopback HTTP smoke test:** Verified `200 ok`, `(200, 'HIT')`, `(200, 'AMBIGUOUS')`, and `(400, 'INVALID')` with clean server shutdown.
4. **Android interoperability tests (27 passed, 0 failed, 0 skipped):**
   ```powershell
   $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
   .\gradlew.bat --offline :app:testDebugUnitTest `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsBackendContractTest" `
     --console=plain
   ```
   (`ExternalLyricsProviderTest`: 25 passed; `ExternalLyricsBackendContractTest`: 2 passed.)
5. **`git diff --check`:** Passed (exit code `0`).

## 14. Failures Discovered & Fixes Applied
1. `test_health_and_api.py` missing `Any` import — added `from typing import Any`.
2. Windows `sqlite3.connect` context manager left file handles open across `TemporaryDirectory.cleanup()` — wrapped connections with `contextlib.closing(...)` in `local.py` and `cache.py`.
3. Windows `ThreadingHTTPServer` `WinError 10054` on rapid test teardown/oversized POST — drained bounded oversized bodies, flushed `wfile`, sent `Connection: close`, disabled `allow_reuse_address` on `LyricsHTTPServer`, and joined server thread in `tearDown()`.
4. `ExternalLyricsBackendContractTest.java` used Java 11 `Files.readString(Path)` unsupported by Android compileSdk — replaced with `Files.readAllBytes(p)`.

## 15. Android Interoperability Evidence
`ExternalLyricsBackendContractTest` feeds Python-generated `services/lyrics-backend/tests/fixtures/contract-fixtures.json` through `MockWebServer` and `ExternalLyricsProvider`: verified `health`, `lrcHit` (with `es` translation & romanization), `eslrcHit` (explicit `versionId`), `ttmlHit`, `richsyncHit`, `ambiguous` (2 candidates), `miss`, `mismatch`, `invalid`, `unsupported`, `denied`, `restricted`, `quota`, `rateLimited`, and `transient`.

## 16. Unsupported or Deferred Functionality
- Remote authorized HTTP provider adapters (architecture supports them via `LyricsProvider` protocol; none added in 6G).
- FastAPI/Uvicorn/Pydantic runtime (deferred unless online dependency installation is desired; stdlib server is production-functional).
- Docker build/run verification and live TLS deployment.

## 17. Remaining Security & Deployment Risks
- **Do not expose a credential-free instance containing private lyrics to the public internet.** Place behind a reverse proxy with HTTPS and access controls before phone use.
- Plus's `ExternalLyricsProvider` rejects `http://` and private/loopback IPs in production, so on-device testing requires a publicly routable HTTPS reverse proxy (e.g. Caddy, Nginx, or Cloudflare Tunnel).

## 18. Independent Codex Review Checklist
- [ ] Verify `LocalLibraryProvider` rejects `../` traversal and symlinks escaping `library_dir`.
- [ ] Verify `parse_strict_json` rejects duplicate keys, invalid UTF-8, and nesting `> 32`.
- [ ] Verify `LyricsLookupService` enforces `max_response_bytes` (`262,144`) on serialized JSON.
- [ ] Verify `ExternalLyricsBackendContractTest` exercises `ExternalLyricsProvider` directly without duplicating parser logic.
- [ ] Verify no copyrighted lyrics, secrets, or runtime `.sqlite3` files are tracked or staged.

## 19. Future Phone Acceptance Matrix
| ID | Setup and Action | Pass Condition |
|---|---|---|
| G01 | Deploy `services/lyrics-backend` behind HTTPS reverse proxy with example library; tap **Test** in Plus. | `Connected (Plus Local Lyrics)` with zero track metadata sent. |
| G02 | Play track matching `track1` (`0123456789abcdefABCDEF`) with `es` translation enabled. | Both views show LRC lines, `es` translation, and `Owner.EXTERNAL` offset. |
| G03 | Play `Dual Version Fixture` (`1111111111111111111111`). | Returns `AMBIGUOUS`; selecting `synth-track2-word-v2` loads word-timed ESLRC. |

## 20. Final Git Branch, HEAD & Dirty Status
- **Branch:** `main` (`0` ahead / `0` behind `origin/main`)
- **HEAD:** `762604027f295b2707d22093d98bbbac21c12cd0`
- **Status:** Uncommitted and unpushed; all prior Checkpoints `4.1`–`6F` changes preserved alongside `6G` additions.

## 21. Exact Recommended Next Action
**STOP FOR INDEPENDENT REVIEW BEFORE CHECKPOINT 6H.**
