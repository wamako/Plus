# Checkpoint 6H Handoff — Secure Client Authentication & Backend Access Controls

## Independent review — current status

**Passed focused offline checks. Stop before 6I.** This section supersedes the original report below, including its test counts, credential storage and setup steps. No deployment or device acceptance.

### Findings and fixes

- Normal, pinned and comparison lookups previously passed null credential preferences. Settings also included an explicit default port in the endpoint binding while lookup omitted it. XposedLoader now initializes the shared provider at application attach. Both views, Test and comparison use the same normalized binding. A missing key previously allowed an anonymous health check. Unknown modes and unreadable keys now fail closed. A distinct 401 message separates missing and rejected keys from 403.
- ExternalLyricsCredentialStore writes AES-GCM ciphertext via atomic replacement in the host no-backup directory. An IV, endpoint and random cache revision remain in the dedicated private preferences. The Android Keystore alias is scoped to the host UID. Treat code running under that UID as trusted. No protection from a compromised host, keyboard or TLS terminator is claimed. Previous experimental preference ciphertext and legacy plaintext are ignored. Re-enter a key after upgrading the experimental build. Remove or Reset clears the entry. A transient read failure no longer deletes it. A crash between file and preference writes can require re-entry. Host backup and concurrent Android processes remain unverified.
- RemoveCreateButtonHook and the layout now suppress saved field state, cancel tests on credential edits, require renewed enablement after saving and reject missing keys. ExternalLyricsProvider scopes cached responses by credential revision and checks generation before publishing. Provider changes invalidate shared lyrics sessions. Revocation blocks subsequent server requests, including cache hits. In-flight authorized work and already downloaded copies can survive revocation. Clear the client cache for immediate retesting.
- Backend config, security, server, auth and CLI now reject conflicting modes, bound credential syntax and attempt rates before expensive work, protect routes before body parsing, close denied POST connections and isolate legacy access. Rotation uses one write transaction and retains expiry by default. Verification checks active status again after hashing. The cache is shared by equally authorized clients. No remote administration. See the [operator guide](../services/lyrics-backend/README.md) for exact bootstrap, migration, commands, recovery and rate limits.
- Dockerfile, Compose and environment examples now select managed mode. The container probe expects a denied health request. Docker was unavailable. Only static review was possible. The standard-library HTTP server still requires a protected network and a separately secured HTTPS proxy.

### Offline evidence

The original JVM selection passed despite the broken lookup path. Added tests to ExternalLyricsCredentialStoreTest, StorageBackupHelperTest and test_auth_and_access.py plus tests/managed_loopback.py. The new cross-process test uses a temporary database, synthetic library, loopback HTTP, production Java request and parsing code, an injected AES key and the production Python server. It exercises health, hit, client cache, explicit version, throttling, rotation, cache isolation and revocation. Set PLUS_TEST_PYTHON to enable it. An initial compile failure from Process.inputReader was fixed with a buffered stream reader. The focused 39 JVM tests and final expanded set passed.

From the repository root in PowerShell:

```powershell
Push-Location services/lyrics-backend
$env:PYTHONPATH=(Resolve-Path src).Path
python -m unittest discover -s tests -p test_auth_and_access.py
python -m unittest discover -s tests -v
Pop-Location
$env:PLUS_TEST_PYTHON=(Get-Command python).Source; $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyrics*Test" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --console=plain
$env:PLUS_TEST_PYTHON=(Get-Command python).Source; $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ExternalLyrics*Test" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --console=plain
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --test tools/test_lyrics_sync.mjs
(Get-FileHash app/api2-assets/api2-extensions/beautiful-lyrics/index.js).Hash
git diff --check
```

Python passed 37 (7 auth tests). JVM XML confirmed 109 (25 provider, 7 credential including loopback, 3 contract, 4 backup, 64 Phase 5, 6 settings). Node passed 7. Zero final failures, errors or skips. The retained bundle hash matches 6F (`72AC56780A4A9E90D7AC079EFD1F33D09337E8640C9FFD39E08E6EB245195AC3`). No retained patch or JS input changed in this review. No regeneration, APK packaging or full module verification. Existing deprecation, unchecked Java and Git line-ending warnings remain.

### Pending acceptance matrix

| Future check | Expected result |
| --- | --- |
| Protected container restart, volume persistence and real HTTPS proxy | Unauthenticated health denied, valid key works, proxy logs omit secrets, wrong certificate and redirects fail |
| Injected process save, rotation of screen, restart and reopen | Masked input clears, key survives process restart, both views and manual version selection agree |
| Switch endpoint or remove key during a delayed request | No credential reuse across origins or paths, stale result discarded, unrelated corrections and offsets preserved |
| Rotate, expire, revoke and throttle | Old key denied on Test and uncached lookup, replacement succeeds, 429 stays distinct from a miss |
| Restore Plus and system backups, simulate key loss and reset | No usable restored secret, no plaintext fallback, explicit re-entry recovers |
| Disable, switch back to Spotify or LRCLIB and reopen | No external requests while disabled, previous preferences intact |

## Original Antigravity report (historical)

## 1. Authentication Architecture
- **Operator-issued bearer credentials (`plk_<cred_id>_<secret>`):** 256-bit random secrets (`secrets.token_urlsafe(32)`) paired with a 12-char nonsecret `cred_id`, stored in SQLite (`api_credentials`) as salted **PBKDF2-HMAC-SHA256** (`200,000` iterations) verifiers—never plaintext.
- **Android Keystore AES-GCM storage (`ExternalLyricsCredentialStore.java`):** Encrypts the bearer token with a 256-bit AES-GCM key in `AndroidKeyStore`, bound to the normalized backend endpoint via **GCM Associated Authenticated Data (AAD)**, and stored in `SpotifyPlusExternalLyricsAuth` (excluded from `StorageBackupHelper`).
- **Fail-closed modes:**
  - **Anonymous compatibility mode (`none`):** Default on Android (`lyrics_external_auth_mode = "none"`); sends no `Authorization` header.
  - **Authenticated mode (`bearer` / `managed`):** Requires a valid encrypted credential bound to the active endpoint; missing/invalid/corrupted credentials fail closed with `DENIED` (`401`) and never silently downgrade to anonymous.

## 2. Threat Model & Limitations
- **Protects against:** Unauthenticated public access to self-hosted libraries, replay of an encrypted token against a different endpoint (via GCM AAD), plaintext credential leakage in backups/logs/diagnostics, and brute-force/DoS via per-IP `bad_auth_limiter` and per-`cred_id` `rate_limiter`.
- **Limitations:**
  - Android Keystore security inside the injected LSPatch/Spotify process cannot be verified on the JVM and requires on-device S24 Ultra testing.
  - Server-side revocation stops new lookups/cache hits, but does not remotely delete lyrics already cached in memory on the client.
  - Production deployments **must** sit behind a publicly routable **HTTPS** reverse proxy (Caddy/Nginx/Cloudflare Tunnel) with `PLUS_LYRICS_AUTH_MODE=managed`.

## 3. Operator Walkthrough
1. **Create a credential:**
   ```powershell
   $env:PYTHONPATH = (Resolve-Path services/lyrics-backend/src).Path
   python -m plus_lyrics.cli auth create --label my-phone
   ```
   Copy the one-time `plk_...` token shown in stdout.
2. **Enable managed auth on the backend:** Set `PLUS_LYRICS_AUTH_MODE=managed` and start `python -m plus_lyrics.cli serve`.
3. **Configure Plus:** Open **Beautiful Lyrics Settings → External Lyrics Provider**, enter your `https://` endpoint, enable **Require API key (Bearer)**, paste the token into **Server API Key**, tap **Save key**, and tap **Test**.
4. **Rotate a credential:** `python -m plus_lyrics.cli auth rotate <cred_id>` (revokes old secret and issues a new one), then save the new key in Plus.
5. **Revoke a credential:** `python -m plus_lyrics.cli auth revoke <cred_id>`.
6. **Recover from invalidated Keystore key:** Tap **Remove key** (or **Reset**), then re-enter and save the credential.

## 4. Files Changed
### Created
- `services/lyrics-backend/src/plus_lyrics/auth.py`
- `services/lyrics-backend/tests/test_auth_and_access.py`
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsCredentialStore.java`
- `app/src/test/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsCredentialStoreTest.java`
- `docs/CHECKPOINT_6H_HANDOFF.md`

### Modified
- `services/lyrics-backend/src/plus_lyrics/config.py`, `security.py`, `server.py`, `cli.py`
- `app/src/main/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsProvider.java`, `RemoveCreateButtonHook.java`
- `app/src/main/res/layout/beautiful_lyrics_settings_page.xml`
- `PLAN.md`, `docs/ROADMAP_ACCEPTANCE.md`

## 5. Exact Offline Verification Results
1. **Python backend tests (32 passed, 0 failed, 0 skipped):**
   ```powershell
   python -m unittest discover -s services/lyrics-backend/tests -v
   ```
2. **Android JVM tests (31 passed, 0 failed, 0 skipped):**
   ```powershell
   $env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
   .\gradlew.bat --offline :app:testDebugUnitTest `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStoreTest" `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsProviderTest" `
     --tests "com.lenerd46.spotifyplus.hooks.ExternalLyricsBackendContractTest" `
     --console=plain
   ```
   (`ExternalLyricsCredentialStoreTest`: 4, `ExternalLyricsProviderTest`: 25, `ExternalLyricsBackendContractTest`: 2.)
3. **`git diff --check`:** Passed (exit code `0`).

## 6. Pending Device & Deployment Validation
- Real `AndroidKeyStore` key generation/decryption inside the injected Spotify process on S24 Ultra.
- Live HTTPS reverse-proxy + Docker Compose deployment with `PLUS_LYRICS_AUTH_MODE=managed`.
- End-to-end phone acceptance for credential save, `Test`, rotation, revocation, and `Reset`.

## 7. Repository State & Next Action
- **Branch:** `main @ 762604027f295b2707d22093d98bbbac21c12cd0` (`0` ahead / `0` behind `origin/main`), uncommitted and unpushed.
- **Next action:** **STOP FOR INDEPENDENT CODEX REVIEW BEFORE CHECKPOINT 6I.**
