> R25 compatibility candidate: [upstream comparison and API 2 repair](docs/API2_R25_UPSTREAM.md).
> [Phone acceptance](R25_ACCEPTANCE.md).
>
> Spotify `9.2.0.2053` has partial validation only: playback command resolution was adapted,
> while legacy UI and resource hooks are not fully validated. See the [Phase 0 compatibility
> and recovery notes](docs/PHASE_0_COMPATIBILITY_RECOVERY.md).

## Current status

As of 2026-12-23 (`main` @ `9a06a4b`), Phases 0–2A (`1–10`), Phase 3 (`16–19`),
Phase 4 (`25–27`), Phase 5 lyrics hosting (`20–23`, `149a122`, Checkpoint 6L
**partial**), and Phase 6 appearance/layout + unified Liquid Glass settings
(`28–29`, `24e0777`, `11de5c5`) are implemented on `main`. Follow-up commits
(`781ade9`–`9a06a4b`) stabilized `ExternalLyricsProviderTest` and
`ExternalLyricsCredentialStoreTest` for `.github/workflows/lyrics-backend.yml`.

Open/deferred work:
- **Phase 5 Checkpoint 6L:** Anonymous Worker health/lookup, Compare & correct,
  local import, per-source offsets, sheet switching, lifecycle, and rapid track
  switching passed on S24 Ultra; managed bearer-token auth, rotation/revocation,
  anonymous-route denial, Worker access policy, and log redaction remain open.
- **Phase 6 & Phase 0 device QA:** Song Credits closing on rotation
  (post-rotation landscape content deferred), TalkBack, remaining
  unified-settings matrix checks, Marketplace repro, Connect discovery, and live
  Spotify `9.2.0.2053` seek verification (which gates SponsorBlock auto-skip).
- **Phase 4 edge cases:** Live confirmed-empty credits encoding and live
  429/offline retry.
- **Unbuilt lanes:** Phase 2B (`11–15`, deferred by owner), Item `24` (Genius
  meaning/annotations), Phase 7 (`30–33`), and Item `35` research gates.

See [PLAN.md](PLAN.md) and
[docs/ROADMAP_ACCEPTANCE.md](docs/ROADMAP_ACCEPTANCE.md#phase-5-checkpoint-6l--phone-testing--end-to-end-acceptance-partial)
for full acceptance evidence.

# Spotify Plus · Android compatibility build

This fork adapts Spotify Plus and local Android extensions for non-root LSPatch.
The current R25-based candidate includes the local extension suite and Phase 3
Shuffle+, discovery, and experimental podcast features. [build-versions.json](build-versions.json)
defines the module build identity. Spotify 9.2 support is partially validated;
see [acceptance and outstanding checks](docs/ROADMAP_ACCEPTANCE.md).

| Component | Supported profile |
| --- | --- |
| Spotify | 9.1.94.1929 baseline; 9.2.0.2053 partially validated |
| Phone module | ARM64; see [build-versions.json](build-versions.json) |
| Target phone | Samsung SM-S928U, Android 17 / API 37 |
| Loading | Non-root LSPatch 1.2 (487), Vector canary 3106 |
| Emulator checks | Linux API 37 x86_64, separate emulator-only module |

## Install or update

1. Keep your Spotify app data. Repatch the original matching Spotify APK with
   the ARM64 module in LSPatch. The module APK alone is not a Spotify installer.
2. For an integrated LSPatch installation, repatch the original Spotify APK with
   the rebuilt module; installing the module APK alone does not replace the embedded module.
3. Install the matching signed patched APK in place and restart Spotify. Verify the version
   under Spotify Plus settings → About and Shuffle+'s active adapter.
4. Follow [phone acceptance](docs/ROADMAP_ACCEPTANCE.md) before relying on playback or
   library writes. Inspect any unknown write outcome before a new attempt.

Extensions execute inside Spotify and must be fully trusted. Read
[the extension trust model](SECURITY.md) before loading downloaded code.
Marketplace metadata, package controls, and the current host API are described in
the [API-2 extension contract](docs/API2_EXTENSION_CONTRACT.md).

## Changes and verification

Phase 3 adds Shuffle+ order readback and guarded queue Undo, local discovery and
listening collections, and an opt-in experimental Podcast SponsorBlock sheet.
Manual podcast Skip and Undo have been exercised on the target phone; automatic
podcast skipping remains gated off. Highlight jumps and several queue and
discovery edge cases still need phone validation. Phase 2B, Connect discovery,
Marketplace, and the separate Beautiful Lyrics seek path remain deferred. See
the [roadmap](PLAN.md) and [acceptance notes](docs/ROADMAP_ACCEPTANCE.md) for
the evidence and outstanding work.

Phase 5 Beautiful Lyrics acceptance on the Galaxy S24 Ultra (Spotify
9.2.0.2053) covered provider word timing, source switching, offline retry,
timing correction and Split Lyrics draft preservation, the extension song
menu and Like/Unlike, and Genius lookup and dialog teardown. Cross-provider
backing vocals and romanization were visible on the phone. Embedded and API-2
Lyrics opened and closed with Android animations disabled, and API-2
swipe-to-dismiss passed at the normal animation setting.

Live cross-provider translation, repeated-line romanization and conflicting
provider romanization checks, further Logue alignment testing, and additional
provider research are deferred to the [Phase 5 follow-up](PLAN.md).
Visualizer generation stays disabled. See the
[Phase 5 acceptance record](docs/ROADMAP_ACCEPTANCE.md#phase-5-closeout-disposition)
for the tested scenarios and limits.

CI restores checksum-pinned runtime inputs, builds clean Release and mixed
Debug/Release, runs native/JavaScript/UI tests, and checks patched Spotify startup
in the configured emulator. See [build inputs](docs/RETAINED_RUNTIME_INPUTS.md)
and [the workflow](.github/workflows/android.yml). No Mac is required.

## Credits and history

Based on [LeNerd46/spotify-plus](https://gitlab.com/LeNerd46/spotify-plus) under its
MIT license. Beautiful Lyrics and the original extension authors retain their
credits/licenses in the packages. The [original README](docs/UPSTREAM_README.md)
describes upstream features; [the checkpoint](docs/PROJECT_CHECKPOINT.md)
records this fork's history.
