> R25 compatibility candidate: [upstream comparison and API 2 repair](docs/API2_R25_UPSTREAM.md).
> [Phone acceptance](R25_ACCEPTANCE.md).
>
> Spotify `9.2.0.2053` has partial validation only: playback command resolution was adapted,
> while legacy UI and resource hooks are not fully validated. See the [Phase 0 compatibility
> and recovery notes](docs/PHASE_0_COMPATIBILITY_RECOVERY.md).

## Current status

Item 29 layout choices and the native unified Spotify Plus settings experience are
implemented. The unified menu and Liquid Glass styling now cover the Plus-owned
settings pages and feature sheets, including Bookmarks, Sleep Timer, Song Credits,
SponsorBlock and extension launch/startup surfaces, without replacing Spotify
navigation. The S24 Ultra follow-up passed the exercised settings, scrolling,
landscape and preference/playback-preservation checks. Song Credits closing on
rotation is a known, non-blocking issue; its post-rotation landscape content,
TalkBack, and several less common feature-state checks remain deferred. See the
[latest acceptance record](docs/ROADMAP_ACCEPTANCE.md#unified-settings-and-feature-sheets--s24-ultra-follow-up)
and the linked scratch evidence before relying on an untested path.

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
