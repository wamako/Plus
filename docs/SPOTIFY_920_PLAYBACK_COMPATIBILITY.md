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
