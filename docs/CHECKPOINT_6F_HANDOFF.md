# Checkpoint 6F Handoff — Configurable External Lyrics Provider

## Independent review — current status

**Offline review completed. Stop before 6G.** The original implementation handoff below is historical. This section supersedes its authentication, comparison, verification and acceptance claims. Review started with 19 modified and 18 untracked files on main at 762604027f295b2707d22093d98bbbac21c12cd0, even with local origin/main.

### Findings and changes

- **Consent and credential handling.** The initial form stored a bearer token in plaintext and could reuse it after changing endpoints. Removed credential entry, storage and transmission. Existing legacy values remain untouched by the review and are ignored. Explicit Reset removes the legacy token. Editing fields turns off lookup until the user enables the new settings. Test requires enablement, sends no metadata and cancels on detach or reset. Plus backup export and restore skip lyrics_external_ keys and the legacy token store. Android system backup was not evaluated.
- **Transport.** The isolated client validates DNS answers at connection time as well as literal hosts, uses direct HTTPS with no cookies, redirects or automatic connection retries, and rejects invalid UTF-8. Focused tests use loopback HTTP through a test client. Platform DNS, TLS and actual server behavior still need acceptance.
- **Matching and timing.** Album is required. Conflicting IDs, malformed candidates, unsafe credit URLs, inconsistent timing labels and mismatched version echoes fail closed. Corrected the 300-character RichSync limit. Paired LRC translations and romanization require complete unambiguous timestamps. No generated word timing. The Preferred path consults the external service only when original and enabled secondary results are absent. Explicit external selection and comparison remain available.
- **Comparison and offsets.** The original sheet discarded external hits. Check now lists matching previews, including when only the external service is enabled. Matching candidates may be fetched individually by version ID. Only Apply saves a correction. Endpoint and version scope separate pins and timing adjustments. Switching back can recover previous adjustments. Reset clears connection settings and cache while retaining track edits. The active offset binding is process-local and set by successful resolution. A service changing its unpinned default between requests can return different versions. Pin a version for stable selection.
- **Cache and lifecycle.** External results bypass the two-minute handoff. The bounded memory cache uses approved positive TTLs, separate copies and keys covering service, requested version, recording details and language. A generation check and LyricsSession guard reject late results. No lyrics are written to disk. Without reuse permission the two views can issue independent lookups.
- **Both views.** Updated retained API-2 patch inputs to handle external offsets, local-only translation and generation exclusions. Native external content is also excluded from automatic remote translation and alignment. No generated assets were edited by hand.

### Verification

The original 13 provider tests passed after initial fixes. Expanded runs passed 21 and then 25 provider tests. A compile error during review exposed a stale diagnostics call after status conversion was removed. Diagnostics now use the distinct external status directly. Final combined JVM run passed **151** (25 external, 25 RichSync, 64 Phase 5, 13 timed parser, 15 imports, 6 settings, 3 backup). Node passed **7**, Python passed **5**. Zero failures, errors or skips in the final runs. Existing Java deprecation, unchecked operation, Gradle deprecation and Git line-ending warnings appeared.

Two consecutive final pinned preparations produced Beautiful Lyrics index.js SHA-256 `72AC56780A4A9E90D7AC079EFD1F33D09337E8640C9FFD39E08E6EB245195AC3`. Only this bundle was hash-compared. No full module build, APK verification, live provider requests, phone commands, commits or pushes.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" --console=plain
$bundle='app/api2-assets/api2-extensions/beautiful-lyrics/index.js'
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
(Get-FileHash $bundle).Hash
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
(Get-FileHash $bundle).Hash
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --test tools/test_lyrics_sync.mjs
$env:PYTHONPATH=(Resolve-Path tools).Path; python -m unittest test_api_advertisement test_wave3_assets
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --console=plain
git diff --check
git ls-files --others --exclude-standard | ForEach-Object { Select-String -LiteralPath $_ -Pattern '\s+$' }
```

### Future acceptance — all pending

| Scenario | Expected result |
|---|---|
| Fresh install and upgrade with legacy settings | No new opt-in or credential transmission. Editing disables the provider. Disabled Test makes no request. |
| Authorized public HTTPS service and certificate errors | Health sends no track data. Invalid TLS and private DNS fail. Check the disclosure and fields in portrait and landscape. |
| Both lyrics buttons, repeated passages and line-only content | Same pinned version, active line, attribution and effective seek offset. No remote translation or generation of missing timing. |
| External-only comparison, live variant, duplicate candidates | Only matching editions can be requested. Preview leaves preferences unchanged until Apply. |
| Change service, version, language and track during delayed responses | No stale publication or inherited corrections across services. Reopen and verify saved offsets. |
| Quota, timeout, expired TTL, disable, clear, reset and backup restore | Distinct diagnostics, no persistent misses or restored opt-in. Original, imports and unrelated settings remain intact. |

**Next action.** Review the credential-free contract and changes before authorizing any further checkpoint.

---

## Historical implementation handoff

## 1. Original Repository State
- **Branch:** `main`
- **HEAD:** `762604027f295b2707d22093d98bbbac21c12cd0`
- **Upstream:** `0` ahead / `0` behind `origin/main`
- **Baseline working tree:** `18` modified files (`+1886 / -615`) and `14` untracked files from Checkpoints 4.1–6E.

## 2. Pre-existing Changes Preserved
All uncommitted and untracked work from Checkpoints 4.1–6E (`WordTimedLyrics.java`, `RichSyncLyrics.java`, `TimedLyricsParser.java`, `TtmlLyrics.java`, `ImportedLyrics.java`, `LyricsSession.java`, `LyricsVersions.java`, `LyricsSourceDialog.java`, `LyricsPlaybackClock.java`, `BeautifulLyricsHook.java`, `LyricsOffsetStore.java`, `NativeApiDispatch.java`, `Phase5LyricsTest.java`, `docs/PHASE5_SOURCE_RESEARCH.md`, etc.) was preserved intact.

## 3. Files Created and Modified for 6F
### Created
- `docs/EXTERNAL_LYRICS_PROVIDER_API.md` — v1 contract (`GET /v1/health`, `POST /v1/lyrics/lookup`), JSON schema, outcomes, formats, and security/privacy rules.
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsProvider.java` — isolated HTTPS client, endpoint validator, strict JSON parser, circuit breaker, bounded in-memory cache, and format adapters.
- `app/src/test/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsProviderTest.java` — 13 `MockWebServer` and unit tests.
- `docs/CHECKPOINT_6F_HANDOFF.md` — this handoff document.

### Modified
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/RichSyncLyrics.java` — added package-private `parseRichSync(String, long, String)` reusing `json()` + `parseLines()`.
- `app/src/main/java/com/lenerd46/spotifyplus/beautifullyrics/entities/LyricsOffsetStore.java` — added `Owner.EXTERNAL("external")`.
- `app/src/main/java/com/lenerd46/spotifyplus/api2/StorageBackupHelper.java` — excluded `SpotifyPlusExternalLyricsAuth` from backups.
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/LyricsVersions.java` — added `EXTERNAL` to `SOURCES`.
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/WordTimedLyrics.java` — wired `EXTERNAL` into `Selection`, `select()`, `checkEnabled()`, `providerHealth()`, and `lookupExternal()`.
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/LyricsSourceDialog.java` — exposed `EXTERNAL` in source chooser when enabled.
- `app/src/main/res/layout/beautiful_lyrics_settings_page.xml` — added External Lyrics Provider settings section.
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/RemoveCreateButtonHook.java` — wired settings controls, health check button, cache clear, and reset.
- `app/src/test/java/com/lenerd46/spotifyplus/hooks/Phase5LyricsTest.java` — updated `liveOffsets` map expectation for `Owner.EXTERNAL`.
- `PLAN.md`, `docs/PHASE5_SOURCE_RESEARCH.md`, `docs/ROADMAP_ACCEPTANCE.md` — recorded Checkpoint 6F offline status.

## 4. Important Classes and Call Paths
- **Settings UI:** `beautiful_lyrics_settings_page.xml` → `RemoveCreateButtonHook.injectRows()` → `ExternalLyricsProvider.checkHealth()` / `clearConfiguration()`.
- **Shared lookup (Now Playing & Beautiful Lyrics):** `BeautifulLyricsHook` / `WordTimedLyrics.extensionLookup()` → `WordTimedLyrics.resolve()` → `WordTimedLyrics.select()` → `WordTimedLyrics.lookupExternal()` → `ExternalLyricsProvider.SHARED.lookup()`.
- **Parsers:** `ExternalLyricsProvider.parseLyricsContent()` → `TimedLyricsParser.parse()` (`ttml`, `lrc`, `eslrc`, `yrc`), `RichSyncLyrics.parseRichSync()` (`richsync`), `buildPlainStaticLyrics()` (`plain`).

## 5. Design Decisions and Assumptions
- Provider-independent v1 JSON contract (`GET /v1/health`, `POST /v1/lyrics/lookup`); no backend service or provider-specific unofficial auth included.
- Production endpoint validation requires `https://` and blocks loopback/private/link-local hosts, embedded credentials, queries, and fragments; `allowTestLoopbackHttp` is strictly for `MockWebServer` unit tests.
- Bearer token stored in dedicated `SpotifyPlusExternalLyricsAuth` `SharedPreferences`, excluded from `StorageBackupHelper`.

## 6. Supported Features
- Disabled by default (`lyrics_external_enabled = false`).
- `GET /v1/health` metadata-free test connection.
- `POST /v1/lyrics/lookup` with minimal metadata (`spotifyTrackId`, `title`, `artist`, `album`, `durationMs`, optional `translationLanguage`).
- Formats: `ttml`, `lrc`, `eslrc`, `yrc`, `richsync`, `plain` (no invented word timestamps).
- Strict recording matching (Spotify ID, title, artist, album, ±2,000 ms duration) and ambiguity rejection (`AMBIGUOUS` or `candidates.size() > 1`).
- 2-failure 5-minute circuit breaker; bounded in-memory cache (100 entries, only when `cacheTtlSeconds > 0`); `LyricsSession` cancellation.
- Independent `Owner.EXTERNAL` timing offset and `providerHealth` integration.

## 7. Deferred Features
- Android Keystore / `EncryptedSharedPreferences` wrapper for bearer tokens (currently isolated in backup-excluded `SpotifyPlusExternalLyricsAuth`).
- Interactive candidate picker for `AMBIGUOUS` external responses (currently fails closed as `AMBIGUOUS`).
- Multi-endpoint profile list (single configured endpoint supported).

## 8. Security and Privacy Considerations
- Isolated `OkHttpClient` (`CookieJar.NO_COOKIES`, `followRedirects(false)`, `followSslRedirects(false)`, bounded timeouts).
- 256 KiB response body limit and strict JSON parsing rejecting duplicate keys and nesting `> 32`.
- `attributionUrl` validated as `https://` without embedded credentials.
- No Spotify auth tokens, cookies, device IDs, or history transmitted.

## 9. Test Commands and Exact Results
```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest `
  --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" `
  --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" `
  --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" `
  --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" `
  --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" `
  --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" `
  --console=plain
```
- **Results:** **136 passed, 0 failed, 0 errors, 0 skips** (`ExternalLyricsProviderTest`: 13, `RichSyncLyricsTest`: 25, `Phase5LyricsTest`: 64, `TimedLyricsParserTest`: 13, `ImportedLyricsTest`: 15, `LyricsPhase3SettingsTest`: 6).
- `git diff --check`: passed (exit code 0).

## 10. Failures Discovered and Fixes Applied
1. Java 21 `MatchException` on Android bootclasspath for exhaustive `switch` over `ExternalLyricsProvider.Status` — added `default -> throw new AssertionError(this);`.
2. `ExternalLyricsProvider.attachMatchingTranslatedLines` assumed `Lead` object (`Syllable` format) and threw NPE on `Line` format — added `vocalContainer()` supporting both `Lead` and flat `Line` items.
3. Lambda variable `v` shadowed in `RemoveCreateButtonHook.injectRows()` — renamed to `ignored`.
4. `Phase5LyricsTest.sourceDeltasPreserveLegacyTrackOffsetsPinsAndIndependentReset` asserted exact `Owner` map keys — added `"external", -650`.

## 11. Outstanding Risks
- Live HTTPS behavior, UI layout on device (`beautiful_lyrics_settings_page.xml`), and cross-view sync with an authorized external service are unverified on hardware.
- `StorageBackupHelper` exclusion of `SpotifyPlusExternalLyricsAuth` is verified by unit test; full Android backup/restore on device remains pending.

## 12. Independent Review Checklist
- [ ] Verify `ExternalLyricsProvider.validateEndpoint(..., false)` rejects `http://`, private/loopback IPs, and embedded credentials.
- [ ] Verify `StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusExternalLyricsAuth", ...)` returns `false`.
- [ ] Verify no Spotify tokens/cookies/history are sent in `ExternalLyricsProvider.lookup()`.
- [ ] Verify `WordTimedLyrics.Selection` invalidates handoff on endpoint or toggle changes.
- [ ] Verify `RichSyncLyrics.parseRichSync()` and `TimedLyricsParser.parse()` reject malformed/oversized inputs.

## 13. Future Phone Acceptance Matrix
| ID | Setup and Action | Pass Condition |
|---|---|---|
| E01 | Open Beautiful Lyrics settings with External Provider off. | Toggle is off; no network traffic; "Test" rejects empty/non-HTTPS URL. |
| E02 | Enter authorized `https://` endpoint, tap **Test**. | Shows `Connected (<providerName>)`; no track metadata sent. |
| E03 | Play track with External Provider enabled; open Now Playing & Beautiful Lyrics. | Both views show identical lyrics, `Owner.EXTERNAL` offset, and attribution. |
| E04 | Adjust `Owner.EXTERNAL` offset; switch to Original and back; tap **Clear cache** / **Reset**. | Offsets remain independent; Reset clears endpoint, token, and cache. |

## 14. Current Branch, HEAD, and Dirty Status
Let's check `git status -sb` after our final edits.
- **Branch:** `main`
- **HEAD:** `762604027f295b2707d22093d98bbbac21c12cd0`
- **Uncommitted / unpushed:** All changes remain uncommitted and unpushed.

## 15. Exact Next Action
**STOP FOR INDEPENDENT REVIEW.** Do not proceed to Checkpoint 6G or phone testing until Checkpoint 6F is reviewed.
