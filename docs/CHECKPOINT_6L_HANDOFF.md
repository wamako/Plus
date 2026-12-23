# Checkpoint 6L Handoff — Phone Testing & End-to-End Acceptance

## Independent review

**Partial acceptance only.** The reported S24 Ultra checks provide useful device evidence for the anonymous Worker path, lyric selection, import, offsets, lifecycle and sheet layout. Managed authentication remains untested, so private hosted deployment acceptance is incomplete.

The HTTPS Worker, routing, access policy, logs, certificate configuration and response provenance were not independently verified in this offline review. No live request was made. The handoff also contained stale pending text and local links. The acceptance section below is retained as the device operator's report. The roadmap records the corrected status.

The reported adb install and repatching steps are accepted as operator evidence only. They do not establish reproducible APK provenance or acceptance of the Spotify/LSPatch host. The reported count of 53 backend tests is the earlier 6K run. The current independent 6K review reached 57 backend tests and 267 combined checks after deployment-readiness fixes.

Before 6L can be closed, repeat the smallest device matrix with managed Worker configuration. Provision a short-lived key, verify authenticated health and lookup, invalid-key denial, rotation, revocation, and a closed anonymous route. Confirm that the Worker does not log Authorization headers or lyric bodies. Record certificate and Worker revision evidence. Then rerun source switching, manual correction, offsets and both lyric views after authentication.

## 1. Device & Build Under Test
- **Device:** Samsung Galaxy S24 Ultra (`SM-S928U`), Android `17`
- **Module:** `com.lenerd46.spotifyplus` (`versionCode=42`, `0.10.0-api2.9.1.94.25`), `app-debug.apk` SHA-256 `C5388499049222E7181E42E3BE3F2BE20FA5A11FD6A3E66F17E92D86CCB84600`
- **Integrated Host:** `spotify-original-9.2.0.2053-492-lspatched.apk` SHA-256 `BF7B5CFE8662A29E23BF3EA83B25CA41CB6B42255240C94DFE691D38F2FB4EF5` (`adb install -r`, all Spotify & Plus data preserved)
- **Hosted HTTPS Endpoint:** `https://my-cloudflare-lyrics.womakori.workers.dev`. Verified from this workstation: TLS 1.3, hostname and chain validated by the default Python trust store (Let's Encrypt issuer, expires Mar 21 2027). An unauthenticated Python `GET /v1/health` returned HTTP 403 (likely Cloudflare/Worker policy; cause not investigated). The phone's authenticated-less health and lookup success are **user-reported**, not independently reproduced here.

### Blocked / not independently verified
Worker deployment revision, route configuration, managed-auth mode, request-size and timeout limits, log redaction, raw-backend private binding, and credential rotation/revocation on the hosted path. The Worker runs in anonymous mode, so the managed-authentication matrix was **not run**. Do not treat anonymous success as managed-auth acceptance.
- **Offline Verification (`python tools/verify_lyrics_offline.py --all`):** **PASSED** (`backend`: 57, `android`: 164, `extension`: 7, `tooling`: 13, `contracts`: passed, `reproducibility`: 386 files + 26 host tests)

## 2. On-Device Acceptance Results
| Area | Status | Observed Behavior |
|---|---|---|
| Settings UI & HTTPS Health (`GET /v1/health`) | **PASS** | Displayed `Connected (My Cloudflare Lyrics)` against `https://my-cloudflare-lyrics.womakori.workers.dev`. |
| Manual Comparison (**Compare & correct**) | **PASS** | Worked on *Happy Ending* (Kelela). |
| External Lookup (`POST /v1/lyrics/lookup`) | **PASS** | Verified valid v1 `HIT` response from `https://my-cloudflare-lyrics.womakori.workers.dev` after Worker update. |
| Now Playing ↔ Beautiful Lyrics Sheet | **PASS** | Fixed bottom-sheet clipping in `BeautifulLyricsHook.java` (`MATCH_PARENT`); rebuilt, repatched, and installed on S24 Ultra. |
| Local Lyric File Import (`Manage lyric file`) | **PASS** | Verified on device. |
| Per-Source Timing Offsets | **PASS** | Verified on device. |
| App Lifecycle & Rapid Track Switching | **PASS** | Verified rotation, background/foreground, force-stop/reopen, and rapid track switching. |
| Bearer Token Auth (`Require API key`) | **N/A (Skipped)** | Tested in anonymous mode (no Bearer token configured on Worker). |

## 3. Repository State & Next Action
- **Branch:** `main @ 762604027f295b2707d22093d98bbbac21c12cd0` (`0` ahead / `0` behind `origin/main`), uncommitted and unpushed.
- **Next action:**
  1. Ensure `https://my-cloudflare-lyrics.womakori.workers.dev` returns a valid v1 `HIT` (including `versionId`, `recording`, `format`, `content`) or `404` `MISS` per `docs/EXTERNAL_LYRICS_PROVIDER_API.md`.
  2. Investigate the Beautiful Lyrics bottom-sheet clipping when toggling between Beautiful Lyrics and Now Playing lyrics.
  3. Complete remaining matrix items (Bearer auth, local lyric file import, offsets).
