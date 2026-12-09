# Phase 0: compatibility and recovery baseline

Phase 0 makes startup failures easier to isolate and gives users a clear report
before adding more features.

## Delivered in this change

- Optional hook setup now runs independently. A failed resolver is logged and
  recorded, while initialization continues for other hooks.
- **Settings → About** shows the actual module build and a compatibility summary.
  **Copy diagnostics** includes Spotify/module versions, Android version, device
  model, primary ABI, extension-host status, and hook setup health. It does not
  include Spotify credentials or account identifiers.
- Spotify `9.2.0.2053` is reported as partially validated: playback command resolution was
  adapted, but legacy UI and resource hooks are not fully validated. Other
  Spotify versions without a recorded validation are labeled unassessed.
- Existing extension-settings JSON backup and restore remains the recovery path
  for Spotify Plus preferences and extension data.

## Limits

Per-hook setup isolation prevents one synchronous hook-resolution failure from
blocking later hook setup. It cannot prevent a crash caused later by a hook that
was installed successfully, nor does this report itself establish device or
feature compatibility. Confirm a build on the target phone before treating a
new Spotify release as supported.
