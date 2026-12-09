# Spotify Plus API-2 extension contract

This document describes the Android API-2 extension host currently built by
`tools/prepare_api2.py`. It is the implementation contract for Marketplace
authors and maintainers. Check the declarations in the pinned runtime when a
behavior here and the SDK disagree.

## Manifest

Every extension has a `manifest.json` object (or an array of objects for a
multi-extension repository). The host reads these fields:

| Field | Meaning |
| --- | --- |
| `id`, `name`, `version`, `main` | Stable extension ID, display name, extension version, and entry file. `main` is relative to the repository root. |
| `api` | Integer Spotify Plus extension API level. API 1 compatibility and transformed API 2 are supported by this build. A higher level can be installed but stays inactive until supported. |
| `author`, `description`, `assets`, `native` | Developer and package metadata. Asset patterns and `native.apk` are relative to the entry file's directory. |
| `targetSpotifyVersion` | Exact Spotify version or supported version range. Marketplace warns when the running client is outside the range. |
| `targetSpotifyPlusVersion` | Exact Spotify Plus version or range, such as `">=0.10.0 <0.11.0"`. Marketplace warns when the host version is outside it. |
| `capabilities` | Declared API areas: `storage`, `playback`, `queue`, `navigation`, `menus`, `lyrics`, and `ui`. This is descriptive metadata; it is not an API permission boundary. |
| `changelog` | Optional Markdown notes for this extension version. If omitted, Marketplace uses the latest GitHub release notes when available. |
| `integrity` | Optional SHA-256 hashes for every selected package file, described below. |

Example:

```json
{
  "id": "com.example.extension",
  "name": "Example Extension",
  "description": "An API-2 extension.",
  "version": "1.2.0",
  "api": 2,
  "main": "extension/index.js",
  "targetSpotifyVersion": ">=9.2.0.2053 <9.3",
  "targetSpotifyPlusVersion": ">=0.10.0 <0.11.0",
  "capabilities": ["storage", "playback", "ui"],
  "changelog": "## 1.2.0\n\n- Added a playback panel.",
  "assets": ["assets/**/*"],
  "integrity": {
    "algorithm": "sha256",
    "files": {
      "index.js": "<64-character SHA-256 hex digest>",
      "assets/icon.png": "<64-character SHA-256 hex digest>"
    }
  }
}
```

Integrity paths are relative to the directory containing `main`. Hash the
entry, declared assets, and native APK selected for installation, and include
exactly those files in `integrity.files`. The manifest itself is excluded to
avoid a self-referential digest. The host checks each digest while staging the
package and again before loading it. Missing hashes remain accepted for older
extensions and are labeled unverified. A matching digest proves the downloaded
bytes match the manifest; it does not prove who authored either one.

The Marketplace index is built from the fixed publisher list in
`fetch-metadata.ts`. Search filters that index locally, and the installer rejects
repositories outside the list. A curated publisher can still change its own
manifest and code, so users should install only from developers they trust.
Extensions execute inside Spotify and are not isolated from its process.

## Package controls and recovery

Marketplace-managed extensions can be enabled or disabled without deleting
their package. State is stored alongside installed packages in
`.spotifyplus-extension-state.json`. The runtime quarantines a package after a
startup load failure or after three runtime callback errors within one minute.
Quarantine disables the extension until the user chooses **Enable** in the
Marketplace installed list; enabling clears quarantine and tries to load the
package again.

When an update replaces an installed package, the host keeps one previous
version in `.rollback-<extension-id>`. The Marketplace **Roll back** action
swaps that version back into place and keeps the replaced version as the next
rollback. A failed install restores the package that was active before the
attempt.

The existing full backup JSON now also carries extension enable and quarantine
state in its optional `extensionManagement` object. Preference stores remain
included as before. Installed JavaScript and rollback packages are not included;
restore the matching Marketplace packages separately, then restore the JSON and
restart Spotify.

## API-2 surfaces

Extensions import the public API from `spotifyplus` and UI components from
`spotifyplus/react`. `SpotifyPlus.version` is the highest extension API level
supported by the host; `SpotifyPlus.hostVersion` is the module version string.

### Storage

`SpotifyPlus.Platform.Storage` provides persistent extension-scoped key/value
preferences with `get`, `set`, and `remove`, plus file `read`, `write`, and
`delete`. JSON, text, and binary values are supported. `Storage.Cache` is a
separate cache area and may be cleared independently. The full backup includes
extension preference stores; file storage and cache files are not part of that
backup.

### Playback

`SpotifyPlus.Player` reads playback state and controls context playback, play,
pause, skip, seek, shuffle, and repeat. Position and seek values are
milliseconds. Subscribe through `SpotifyPlus.Events` for `songChanged`,
`contextChanged`, `playPause`, `trackSeeked`, `shuffleChanged`, and
`repeatChanged`; `getState()` remains the current snapshot.

### Queue

`SpotifyPlus.Queue` operates on manually queued items. `SpotifyPlus.UpNext`
operates on context-generated upcoming tracks and preserves manual queue items.
For reorder operations, read a snapshot and submit its revision plus the
ordered occurrence IDs to `UpNext.replace()`. Use `getExpanded()` and its
`snapshotId` when working with a larger upcoming list. Track URI alone does not
identify an occurrence because the same track can appear more than once.

### Navigation and menus

`SpotifyPlus.Navigation.open()` chooses an automatic, Spotify, or external
handler; `openSpotify`, `openExternal`, and `back` select behavior directly.
The `android.backPressed` event can be consumed with `preventDefault()`.

`SpotifyPlus.ContextMenu` registers actions for supported track, album, artist,
and playlist contexts. A `shouldAdd` predicate must return synchronously;
asynchronous predicates are unsupported. `SpotifyPlus.SideDrawer` registers
drawer items. Unloading an extension removes its registered actions and timers.

### Lyrics and UI

The UI target catalog includes `lyrics.page`, `lyrics.header`,
`lyrics.content`, and `lyrics.line`, alongside now-playing, queue, library,
playlist, album, artist, search, settings, and navigation targets. API-2 exposes
UI composition and lifecycle hooks; it does not define a generic lyrics-source
or lyrics-fetch API. Lyrics extensions provide their own data/native integration
and can contribute to the supported lyrics UI targets.

`SpotifyPlus.UI` supports `replace`, `insertBefore`, `insertAfter`, and `overlay`
registrations for supported named regions and resource/Compose selectors.
Replacements should preserve `Original` or supported UI parts when appropriate.
Registrations, mounted surfaces, menus, event handlers, timers, and native
registrations are cleaned up when the extension unloads.

## Android implementation note

The SDK's public types describe the API surface, but actual UI regions and native
hooks depend on the running Spotify version. `targetSpotifyVersion` is a warning
signal, not proof that a Spotify build exposes every resource or hook. Verify
extensions on each supported Android/Spotify combination.
