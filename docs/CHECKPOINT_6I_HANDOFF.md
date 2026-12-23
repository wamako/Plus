# Checkpoint 6I Handoff — Upstream Lyrics Adapters & Provider Orchestration

## Independent review — current status

**Offline verification passed. Stop before 6J.** This section supersedes the original report below. No live service requests, deployment, device work or Git publication. [Operator configuration](../services/lyrics-backend/README.md) and [v1 contract](EXTERNAL_LYRICS_PROVIDER_API.md) document the new behavior.

### What the original tests missed

The service constructed a registry containing only the local provider. Environment parsing ignored the new options. Tests manually injected adapters, and the original mock path resolved DNS before invoking a fake transport. The test named for single-flight exercised only a breaker. Explicit lookups bypassed that breaker, invalid results could become cached misses, and the response cache only knew about the local library. No cross-provider comparison or enrichment implementation was found.

### Reviewed coverage

| Source | Evidence and limits |
| --- | --- |
| Local library | Existing authorized sidecars, SQLite index, version selection, timing, translation and romanization. Default and fully offline. |
| AMLL | Opt-in local directory only. Strict metadata profile with one matching Spotify ID, album, title, artist and declared millisecond duration. Removed fabricated five-minute fallback. Content digest pins change with file bytes. No remote index, automatic downloads or arbitrary catalog compatibility. |
| LRCLIB | Disabled by default. Production code for exact metadata and numeric ID lookup. Synthetic transport, simulated HTTP framing and DNS rejection tests only. Current endpoint behavior, upstream limits and permission to redistribute content remain unverified. Enable only under appropriate authorization. |
| Musixmatch and NetEase | RichSync, decoded YRC and LRC are local format support. No remote provider or commercial credentials. |
| QQ Music, Kugou, LyricFind, PaxSenix, Megalobiz, BiniLyrics | Deferred under the [existing research](PHASE5_SOURCE_RESEARCH.md). No new authorized adapters. |
| BetterLyrics, Spotify_lyric, Revera and Spotishit | Design or format references only. |

### Changes and limitations

- Backend configuration, provider registry, local namespace checks, AMLL and LRCLIB adapters, provider protocol, orchestrator, service and server now use the real configured order. Both optional adapters default off. Both local sources precede outbound traffic by default. A miss permits automatic fallback. Errors preserve distinct outcomes. Multiple candidates within one provider still require manual choice under the v1 compatibility rules. A primary hit can coexist with alternatives from other providers. There is no fuzzy matching or independent ISRC supplied by Android.
- The optional comparison header and alternatives response are documented in OpenAPI and the packaged response schema. ExternalLyricsProvider, WordTimedLyrics and LyricsSourceDialog use them only on explicit comparison. Preview and correction recheck the recording and exact version. Existing endpoint-scoped corrections and offsets are unchanged. The settings disclosure now mentions onward metadata sharing.
- Fixed-origin TLS uses validated DNS addresses directly, no ambient HTTP client credentials, cookies, redirects or compression. Response reads are capped at 256 KiB. Timed waits and bounded workers limit blocked callers. A resolver or socket operation can outlive a cancelled request. The server cannot interrupt arbitrary running Python code on Android disconnect. The existing shared display handoff can retain a result for two minutes. Optional sources bypass persistent response caching and return no client TTL. The local-only configuration retains its prior cache.
- Existing tagged translations, romanization, duet and background roles remain attached to their own source. No cross-provider merging was enabled because independent rights and multi-source credit requirements are unresolved. Existing timing parsers remain authoritative. No new timing synthesis.
- The Android-to-Python loopback bridge tests production authentication, primary selection, comparison, explicit TTML and LRCLIB previews, line versus word timing and zero client reuse. The upstream response is injected. The JVM uses a test key. No remote TLS or handset verification. No new retained API-2 inputs. The existing bundle hash matched 6H. No regeneration, packaging or device checks.
- Regression files include test_orchestration_and_adapters.py, managed_loopback.py and ExternalLyricsCredentialStoreTest.java. The first combined backend run had one WinError 10054 on duplicate authorization rejection. The server now half-closes after writing and waits briefly for the peer before releasing the connection. The unchanged denial test passed ten repetitions and the full rerun passed.

### Commands and outcomes

PowerShell from the repository root. Final totals are 48 Python, 148 JVM and 7 Node tests. No final failures, errors or skips. JVM XML counts were 4 backup, 3 contract, 8 credential, 25 provider, 64 Phase 5, 25 RichSync, 13 parser and 6 settings. Warnings covered deprecated Java and Gradle APIs and existing Git line endings.

```powershell
Push-Location services/lyrics-backend
$env:PYTHONPATH=(Resolve-Path src).Path
python -m unittest discover -s tests -p test_orchestration_and_adapters.py
python -m unittest discover -s tests -v
$env:PYTHONPATH="src;tests"
python -m unittest (1..10 | ForEach-Object { "test_auth_and_access.AuthAndAccessTests.test_auth_admission_and_denied_connection" })
$env:PYTHONPATH=(Resolve-Path src).Path
python -m unittest discover -s tests
Pop-Location
$env:PLUS_TEST_PYTHON=(Get-Command python).Source; $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyrics*Test" --console=plain
$env:PLUS_TEST_PYTHON=(Get-Command python).Source; $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyrics*Test" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --console=plain
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --test tools/test_lyrics_sync.mjs
(Get-FileHash app/api2-assets/api2-extensions/beautiful-lyrics/index.js).Hash
git diff --check
```

### Future acceptance

After separate authorization, verify real provider terms, metadata requests, HTTPS and proxy behavior, then container persistence. On a phone compare both lyrics views at the same playback position, select and reopen each version, verify independent offsets and credits, change tracks during preview, revoke and replace a key, disable providers, check offline recovery and confirm existing imports and corrections survive. None of those checks is accepted here.

## Original Antigravity report (historical)

## 1. Provider Eligibility Matrix
| Candidate | Class | Status | Notes |
|---|---|---|---|
| `local_library` | **A — Supported** | Active (default first) | Existing SQLite + `*.meta.json` local library |
| `lrclib` | **A — Supported** | Implemented (opt-in, off by default) | `https://lrclib.net/api/get`, descriptive `User-Agent`, strict HTTPS + ±2,000 ms match |
| `amll_ttml` | **C — Local Dataset** | Implemented (opt-in, off by default) | Local TTML directory with `<amll:meta>` validation; no bulk cloning |
| `richsync_local` / `yrc` / `eslrc` | **D — Parser / Local** | Supported via `local_library` | Strict 6D RichSync & `TimedLyricsParser` formats |
| Musixmatch, NetEase, QQ, Kugou, LyricFind, PaxSenix, Megalobiz, BiniLyrics, BetterLyrics | **E — Deferred / Research** | Deferred | Require commercial agreements or lack authorized contracts |

## 2. Architecture & Data Flow
Matches the 6I target architecture:
`Spotify Plus (Now Playing / Beautiful Lyrics) → Shared lyrics engine (WordTimedLyrics) → ExternalLyricsProvider (Authenticated HTTPS) → Self-hosted backend → ProviderOrchestrator (local_library → lrclib → amll_ttml) → Recording validation → Timing normalization → Optional enrichment → Version comparison / correction → Authenticated response`.

- **Registry (`providers/registry.py`):** Validates provider IDs and priority order; rejects unknown/duplicate IDs; disabled adapters perform zero network requests.
- **Orchestrator (`orchestrator.py`):** Ordered lookup, `local_library` hit short-circuits upstream calls, `MISS` falls back to next enabled provider, single-flight deduplication (`_InflightCall`), per-provider circuit breakers, explicit `versionId` routing, and sanitized `health_summary()`.

## 3. Files Created & Modified
### Created
- `services/lyrics-backend/src/plus_lyrics/providers/lrclib.py`
- `services/lyrics-backend/src/plus_lyrics/providers/amll.py`
- `services/lyrics-backend/src/plus_lyrics/providers/registry.py`
- `services/lyrics-backend/src/plus_lyrics/orchestrator.py`
- `services/lyrics-backend/tests/test_orchestration_and_adapters.py`
- `docs/CHECKPOINT_6I_HANDOFF.md`

### Modified
- `services/lyrics-backend/src/plus_lyrics/config.py`, `service.py`
- `PLAN.md`, `docs/ROADMAP_ACCEPTANCE.md`

## 4. Exact Offline Verification Results
1. **Python backend tests (42 passed, 0 failed, 0 skipped):**
   ```powershell
   python -m unittest discover -s services/lyrics-backend/tests -v
   ```
2. **Android JVM tests (with `PLUS_TEST_PYTHON` set):**
   ```powershell
   $env:PLUS_TEST_PYTHON=(Get-Command python).Source
   $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
   .\gradlew.bat --offline :app:testDebugUnitTest `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyrics*Test" `
     --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" `
     --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" `
     --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" `
     --console=plain
   ```
   (`BUILD SUCCESSFUL`, 0 failures, 0 skips.)
3. **`git diff --check`:** Passed (exit code `0`).

## 5. Repository State & Next Action
- **Branch:** `main @ 762604027f295b2707d22093d98bbbac21c12cd0` (`0` ahead / `0` behind `origin/main`), uncommitted and unpushed.
- **Pending:** Live LRCLIB/AMLL validation, Docker/TLS deployment, and S24 Ultra phone acceptance.
- **Next action:** **STOP FOR INDEPENDENT CODEX REVIEW BEFORE CHECKPOINT 6J.**
