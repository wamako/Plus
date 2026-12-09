# Spotify 9.2.0.2053 playback resolver

The original 9.2.0.2053 ARM64 APK was recovered from the installed patched package. Offline DEX inspection found ContextPlayer client `p.bpm`, dispatcher `p.b400`, logging dependency `p.c8f0`, and request superclass `p.xqu0`.

The client retains the Esperanto service string and typed Single(SetOptionsRequest) method but no longer matches the old additional SetOptions string anchor. The dispatcher constructor now takes client and logging dependencies without the previous boolean parameter.

The preparation backport now identifies the client by service identity, ClientBase superclass, and typed request/return contract. It accepts the two-argument dispatcher constructor in addition to the existing three-argument shape. No obfuscated class names are added to the resolver.

Validation on 2026-11-16: ARM64 debug module assembled successfully; embedded into Spotify 9.2.0.2053 with the separately fixed LSPatch field-ID loader; installed in place. Device: Samsung SM-S928U, Android 17. Startup logs from PID 11397 show:

- LSPatch bootstrap completed.
- Native PlayCommand binding installed.
- player.client resolved to p.bpm.
- player.dispatcher resolved to p.b400.
- player.dispatcher.<init> resolved to (p.bpm,p.c8f0).
- player.dispatcher.dispatch resolved to p.b400.a(p.xqu0).

This verifies startup resolution, not authenticated playback, queue mutations, or Shuffle+ ordering. Other theme and legacy resource hooks remain incompatible with 9.2.0. Version metadata has not been advanced to claim full 9.2.0 support.

Candidate APK is local at scratch/fixed-spotify-plus-920-dispatcher/spotify-original-9.2.0.2053-492-lspatched.apk in the parent workspace. Working no-module and original-module fixed-loader builds are retained there for rollback.

## Initial legacy UI/resource audit (before guards) — 2026-11-17

Target device: Samsung SM-S928U, Android 17/API 37, arm64-v8a. The installed Spotify package reports version `9.2.0.2053`; the package is a single `base.apk`. The recovered source APK used for the resource-table audit is `scratch/spotify-current-9.2.0.2053.apk` (SHA-256 `3a7bedf248afa1f2affba6398ac0c11f1734fe41ccecaa46b081417087eda1eb`).

### Confirmed on device

After a clean Spotify relaunch, the process remained in `com.spotify.music/.MainActivity` without a fatal crash. Startup logs confirm these 9.2 hook targets resolved:

- Home header palette hook installed and registered on the live `AppBarLayout`; the live palette refreshed 235 native views.
- Modern album header hook installed with one artwork-color callback.
- Artist header chrome/body, entity-title color, and shared track-row hooks installed.

### Pre-guard failures observed

A static inventory of 51 distinct Spotify resource names referenced by `ThemeHook` and `NowPlayingViewHook` found 46 in the recovered 9.2 APK. The five absent names were:

- `layout/creative_work_header_layout`
- `layout/shortcut_card`
- `layout/connect_device_label`
- `id/connect_device_name`
- `id/connect_device_icon`

The two Now Playing layouts (`layout/now_playing_bar` and `layout/now_playing_container_bottom_sheet`) and `id/touch_blocking_container` were present. The modern album-header resources `layout/expanded_header`, `layout/condensed_header`, and `id/cwp_header_artwork_background` were also present. Before the guards documented below, logs showed the absent legacy album layout reaching `ThemeResourcesHook.hookCreativeWorkHeaderLayout` and throwing `Resources$NotFoundException`; `ThemeHook` also reported the absent shortcut and creative-work layouts. The modern album-header hook succeeded independently.

Other startup-time optional-hook failures observed in that initial process:

- `patchHomeFilterChipColor`: DexKit found no match.
- `hookTrackArtworkColor`: no matching two-field Rx consumer for `image_url`.
- `BeautifulLyricsHook`: `IndexOutOfBoundsException` while reading an empty DexKit result at `BeautifulLyricsHook.java:358`.

These failures did not crash Spotify, but the aggregate `28 ready, 0 failed` optional-hook counter does not report these nested subhook failures. That count alone is not evidence that every feature hook is active.

### Initial interaction coverage before scrcpy inspection

UIAutomator could not obtain an idle tree from Spotify’s animated screen. A temporary zero-animation attempt returned the Samsung launcher tree rather than Spotify’s, so no album-page, Spotify Plus settings, Connect, or lyrics controls were tapped. The original animation values (`window=1.0`, `transition=1.0`, animator unset) were restored, and Spotify was reopened and verified in the foreground afterward.

At this initial audit point, interactive behavior had not been validated and the absent legacy-resource and DexKit/lyrics failures remained unresolved. Java was not visible to that earlier shell, so no APK was rebuilt in that first pass. The guarded rebuild and later visual checks are documented below; the 9.2 compatibility label remains partial.

## Guarded 9.2 startup revalidation — 2026-11-17

The optional 9.2-missing resource paths now return with explicit skip logs instead of calling `XResources.hookLayout` for a missing layout or logging resource-lookup exceptions. The legacy Home shortcut-card and Spotify Connect label hooks are skipped when their resources are absent. Album gradient handling keeps the `expanded_header`/`condensed_header` path, and the old creative-work-header hook yields to the modern header hook. Empty optional DexKit results for Home filter-chip styling, player artwork color, and legacy lyrics seeking now produce skip logs instead of `NoResultException`/`IndexOutOfBoundsException`.

Build and test evidence:

- `gradlew.bat :app:assembleDebug --offline --no-daemon` — passed with Java 21.0.13, Android SDK 35, NDK 26.3.11579264, and CMake 3.22.1.
- `gradlew.bat :app:testDebugUnitTest --offline --no-daemon` — passed.
- The rebuilt ARM64 module was embedded in Spotify 9.2.0.2053 using the fixed LSPatch package. Manifest version/code remained `9.2.0.2053`/`148387875`; signer matched the installed package; APK v2 verification passed; the embedded module SHA-256 matched the rebuilt module (`fc473b1d34214bb3b7ff086fcbbec8d7f774a272f8d134ac3caa1e71b1087c3c`). The patched APK SHA-256 is `9c9dee3f95bbffc11a2f4c77f78658e314d1727cbd7c1c1b3c647bafaa7c271e`.
- Before installation, the currently installed patched Spotify APK was copied to the ignored scratch rollback directory. The update installed in place without clearing app data.

After the update, Spotify stayed in `com.spotify.music/.MainActivity` on 9.2.0.2053. No fatal crash or prior missing-resource, empty-result, or lyrics-index exception appeared in the new process. Startup logs now explicitly skip the unavailable legacy shortcut, Connect-label, creative-work-header, Home filter-chip, artwork-color, and lyrics-seek paths. They also confirm the modern album-header hook installed with one color callback; Home header palette and live registration; artist header chrome/body; entity-title; and shared track-row hooks. The live Home palette refreshed 191 native views. The API-2 extension host also reported Beautiful Lyrics loaded.

UIAutomator still reports `could not get idle state` on Spotify, including after animation scales were set to zero before launch. The original scale values were restored. A separate scrcpy pass visually exercised Home, the Music filter (which loaded music recommendations and returned to All), Search, an `Abbey Road (Remastered 2009)` album page, The Beatles artist page, the Spotify Plus Settings drawer, About, and Beautiful Lyrics settings. Search returned album results; the album's modern artwork header, artist header, settings cards, and lyrics preferences rendered. Spotify remained alive in `com.spotify.music/.MainActivity`; final version/activity checks and a targeted log scan found no fatal crash or the targeted missing-resource, empty-DexKit, or lyrics-index exceptions.

Opening the Spotify Connect device picker displayed Spotify's nearby-device explanation. I stopped there without pressing Continue or changing a permission, so the device picker and Connect-label behavior remain unverified. The live song-lyrics and seek controls were not exercised. **Phase 0–1 legacy UI/resource validation is still partial**: the modern Home/album/artist/settings surfaces and guarded startup paths were checked, while Connect and active lyrics interactions remain outstanding; the 9.2 compatibility status remains partial.

## Live lyrics and extension follow-up — 2026-11-17

The installed extension suite was smoke-opened on the phone: Listening Stats, Playlist Plus, Queue & Bookmarks+, Shuffle+, Sort Play, What's That Genre?, and Extension settings all rendered. Marketplace was intentionally excluded from this acceptance pass. The local-suite regression run passed 170 tests; the Phase 1 extension host integration test passed; the repository Python suite passed 129 tests with one skip. Device page rendering plus host tests validate the installed suite paths, but do not prove every button action on the phone.

Beautiful Lyrics was opened on the live song screen and displayed timed lyric lines, the `±0ms` timing control, and the word-by-word sync control. This closes the earlier “lyrics screen not exercised” gap for rendering. The animated Spotify UI still prevents reliable UIAutomator idle-tree reads, so a seek action was not tested. The Spotify 9.2 compatibility label remains partial; the guarded legacy seek hook is skipped when its expected resource/signature is absent. Connect discovery also remains unvalidated past Spotify's nearby-device explanation, which was left without granting a permission.
