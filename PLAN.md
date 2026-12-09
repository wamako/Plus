# Spotify Plus Roadmap and Implementation Blueprint

Target checkout: scratch/spotify-920-work.

## 1. **Architecture Overview**

This plan extends the existing Spotify Plus architecture without replacing Spotify playback: Android hooks and API-2 expose host capabilities; the local extension suite implements library, queue, discovery, and playlist workflows; Beautiful Lyrics owns lyric display and existing sync/translation features. tools/prepare_api2.py reconstructs the packaged runtime, so persistent API-2 changes belong in its source or retained patch inputs, not only in generated assets.

The worktree has in-progress, uncommitted Phase 0/1 changes. Preserve and review them before changing those areas. Spotify 9.2 has partial validation; a successful playback path does not validate every UI/resource hook. Keep compatibility reporting and per-feature failure isolation.

Roadmap order: Phase 0 recovery/acceptance → Phase 1 extension platform → Phase 2 library/queue/playlists → Phase 3 Shuffle+/local discovery → Phase 5 lyrics/accessibility → Phase 4 credits/navigation → Phase 6 appearance/layout → Phase 7 stats/services. Audio effects and timer fading remain research gates. Playback replacement, ad bypass, premium bypass, and a new download pipeline are out of scope.

Use existing extension tests, storage, native queue journal, API-2 contracts, settings, and package preparation. Store account-bound snapshots by account identity; make queue and playlist writes previewable, observable, and non-retrying when outcomes are unknown. External providers must be optional, attributed, cancellable, bounded, and unable to break playback.

Orpheon additions and confidence:
- High: redacted, byte-bounded diagnostic export; duplicate-aware playlist merge and batch-like planning. These fit existing diagnostics/backup and playlist writer patterns.
- Medium: lyric provider selection, provider health, and carefully matched translation/romanization/backing-vocal enrichment. Preserve existing sync corrections.
- Experimental: Genius stories and community annotations. Website endpoints are undocumented; label notes as community annotations, match conservatively, and provide a Genius link fallback.
- Experimental: SponsorBlock for Spotify podcast episodes. Four hash characters reduce disclosure but do not guarantee anonymity; coverage, episode identity, dynamic ads, and seek behavior require phone validation. Start with visible segments/manual skip; gate automatic skip.
- Low confidence/research gate: Friend Activity, “Added By,” and similar-track internal operations. Session access does not guarantee endpoint availability; query hashes and protobuf shapes can change. Local discovery must work without them.

Research references: Orpheon and its [extension API](https://github.com/kota-zo/Orpheon/blob/main/docs/extensions/API.md), Square, Kotify, ArchiveTune, Metrolist, Mornye, Meld, Spotube, Cider, SpotX, and Spicetify Marketplace. Treat these as design evidence, not drop-in Android interfaces. Orpheon is GPL-3.0; do not copy its implementation without an explicit license-compatibility decision. Review licenses before any other code reuse.

## 2. **Exact File Changes**

All paths are relative to the target checkout. No deletions are planned. New files are created only when their dependent step is reached. This plan is the only file changed by this task.

**Planning, compatibility, diagnostics, extension management**
- New: PLAN.md; docs/ROADMAP_ACCEPTANCE.md; app/src/main/java/com/lenerd46/spotifyplus/api2/DiagnosticDigest.java; app/src/test/java/com/lenerd46/spotifyplus/api2/DiagnosticDigestTest.java; tools/test_phase1_extensions.py.
- Modify: readme.md; SECURITY.md; docs/PHASE_0_COMPATIBILITY_RECOVERY.md; docs/API2_EXTENSION_CONTRACT.md; app/src/main/java/com/lenerd46/spotifyplus/StartupDiagnostics.java; app/src/main/java/com/lenerd46/spotifyplus/api2/StorageBackupHelper.java; app/src/main/res/values/strings.xml; tools/backports/phase1/api2-phase1.patch; tools/apply_phase1_extensions.py; tools/prepare_api2.py.
- Extend retained extension platform inputs only for reproduced Marketplace failures, capability-expansion acknowledgement, listener disposal, and management acceptance. Generated script bundles are not the source of truth.

**Phase 2–4 extension features**
- New: extensions/local-suite/shared/library-snapshot.mjs; queue-snapshots.mjs; collection-transfer.mjs; playlist-audit.mjs; playlist-merge.mjs; local-discovery.mjs; credits.mjs; genius-meaning.mjs; friend-activity.mjs.
- New tests: extensions/local-suite/tests/roadmap-library.test.mjs; roadmap-queue.test.mjs; roadmap-transfer.test.mjs; roadmap-discovery.test.mjs; roadmap-metadata.test.mjs; roadmap-social.test.mjs.
- Modify: extensions/local-suite/shared/data.mjs; net.mjs; liked-songs.mjs; playlist-index.mjs; suite-store.mjs; write-journal.mjs; shuffle.mjs; smart-skip.mjs; links-media.mjs; stats.mjs; ui.tsx; phase3-panel.tsx; extensions/local-suite/apps/shuffle-plus/index.tsx; playlist-plus/index.tsx; bookmarks-plus/index.tsx; listening-stats/index.tsx; extensions/local-suite/package.json.
- Add Genius story/annotation UI to phase3-panel.tsx. Native lyric line dialogs use the files below. Friend Activity remains a separately enabled experiment, absent from normal navigation unless endpoint tests and phone checks pass.

**Phase 3 podcast SponsorBlock prototype**
- New: app/src/main/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegments.java; PodcastSponsorSkip.java; app/src/test/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegmentsTest.java.
- Modify only after host capability is confirmed: app/src/main/java/com/lenerd46/spotifyplus/api2/Api2Runtime.java; app/src/main/java/com/lenerd46/spotifyplus/hooks/SleepTimerHook.java; app/src/main/res/values/strings.xml.
- Parse and validate segments first. Add UI, polling, or automatic seeking only if the current host exposes episode identity, playback state, position, seek, and cancellation safely. Otherwise record the blocker and ship no automatic behavior.

**Phase 5 lyrics, Phase 6 appearance, Phase 7 services**
- New: app/src/main/java/com/lenerd46/spotifyplus/beautifullyrics/providers/LyricsProviderCoordinator.java; LyricsProviderHealth.java; GeniusMeaningClient.java; app/src/test/java/com/lenerd46/spotifyplus/beautifullyrics/providers/LyricsProviderCoordinatorTest.java; GeniusMeaningClientTest.java; extensions/local-suite/shared/service-sync.mjs; release-watchlist.mjs; extensions/local-suite/tests/roadmap-services.test.mjs; app/src/main/java/com/lenerd46/spotifyplus/api2/ServiceCredentialStore.java; app/src/test/java/com/lenerd46/spotifyplus/api2/ServiceCredentialStoreTest.java; app/src/test/java/com/lenerd46/spotifyplus/features/AppearanceProfilesTest.java.
- Modify: app/src/main/java/com/lenerd46/spotifyplus/hooks/BeautifulLyricsHook.java; app/src/main/java/com/lenerd46/spotifyplus/beautifullyrics/entities/LyricsPhase3Settings.java; LyricsOffsetStore.java; app/src/main/java/com/lenerd46/spotifyplus/hooks/LastFmHook.java; app/src/main/java/com/lenerd46/spotifyplus/features/GlassStyle.java; GlassBackdrop.java; app/src/main/res/values/strings.xml; extensions/local-suite/shared/phase3-panel.tsx; extensions/local-suite/apps/listening-stats/index.tsx.
- If implementation proves another lyric model, permission, service hook, or migration file is required, add its exact path here before editing. Do not bypass API-2 packaging or preference backup contracts.

## 3. **Interfaces & Data Flow**

Additive, versioned contracts; use existing Track normalization, API-2 types, native writer, settings, and cancellation patterns.

    type Result<T> = { status: "confirmed"; value: T } | { status: "partial"; value: T; reasons: string[] } | { status: "unknown" | "unsupported"; reasons: string[] };
    type TrackOccurrence = { uri: string; occurrence: number };
    type LibrarySnapshot = { schemaVersion: 1; accountKey: string; revision: string | null; fetchedAt: number; complete: boolean; tracks: Track[] };
    loadLikedSongs(options: { mode: "quick" | "full"; signal: AbortSignal; onSnapshot(snapshot: LibrarySnapshot): void }): Promise<LibrarySnapshot>;
    type QueueSnapshot = { schemaVersion: 1; id: string; name: string; accountKey: string; capturedAt: number; current: TrackOccurrence | null; positionMs: number; upcoming: TrackOccurrence[] };
    previewQueueRestore(snapshot: QueueSnapshot): Promise<QueueDiff>;
    applyQueueRestore(diff: QueueDiff): Promise<Result<QueueSnapshot>>;
    type MergePlan = { source: TrackOccurrence[]; targetDuplicates: TrackOccurrence[]; sourceDuplicates: TrackOccurrence[]; fresh: TrackOccurrence[] };
    planPlaylistMerge(source: Track[], target: Track[], options: { preserveSourceDuplicates: boolean }): MergePlan;
    applyPlaylistMerge(targetUri: string, plan: MergePlan, mode: "fresh-only" | "all"): Promise<Result<{ added: number; failed: number }>>;
    exportCollection(rows: Track[], format: "json" | "csv" | "m3u8"): string;
    importCollection(input: string, format: "json" | "csv" | "m3u8"): ImportPreview;
    auditPlaylist(rows: Track[]): PlaylistAudit;
    recommendLocal(input: DiscoveryInput): Recommendation[];

- Library: account identity → validated cache → immediate complete cached display → background membership refresh → lazy metadata enrichment → atomic complete snapshot replacement. Never persist partial membership as complete. If Spotify has no trustworthy revision, reconcile membership instead of inventing one. Quick Load is default; Full Analysis adds optional enrichment. Start metadata concurrency at four, adapt only from one to eight, and back off on 429. Bound cache by entries and serialized bytes; virtualize rows and record cache, first-render, pagination, and enrichment timings.
- Queue: capture → preview → re-read and validate identity → journal write → readback → confirmed/partial/unknown. Never automatically retry unknown writes. Preserve duplicate occurrences and Autoplay. Undo is a new previewed operation and cannot overwrite external device changes.
- Playlist merge: use existing source/target reads and the verified writer chunk size (currently up to 100 per call). Re-read target before writing. Report target duplicates separately from duplicates within source. Batch likes need independent host mutation/readback tests.
- Lyrics: sources(track), fetchFrom(track, sourceId), providerHealth(sourceId), carryExtras(primary, secondary). Spotify remains first/default; LRCLIB remains opt-in. Further sources require explicit enablement. Match title, primary artist, and duration; reject ambiguous matches. Cache misses separately from transient failures; use per-provider cooldown after three transient failures for ten minutes, and retry transient track misses after 120 seconds. Align timed extras within ±500 ms only after song match; require at least one-third text-aligned lines before carrying extras. Preserve provenance and offsets; never invent word timing from line timing. Follow the [LRCLIB contract](https://lrclib.net/docs).
- Genius: findSong(track), getMeaning(match); conservative title/artist score, manual match correction, bounded cache, attribution and source link. Notes are “community annotations,” never “verified.” If lookup fails, offer Genius page link.
- SponsorBlock: hashPrefix(episodeId), parseSegments(body, episodeId), usableSegments(segments, durationMs, categories), nextSkip(positionMs, segments, alreadySkipped), undoSkip(skip). Send only documented four-hex prefix plus service/category parameters; verify returned full ID. Use ±3000 ms duration tolerance, 1000 ms minimum segment, 1000 ms merge gap. Cache bounded successes and retry failures after 60 seconds. Undo suppresses the same segment until playhead exits or episode changes. Manual skip first; automatic seeking requires device acceptance. See [SponsorBlock API](https://wiki.sponsor.ajay.app/w/API_Docs).
- Diagnostics: DiagnosticDigest.digest(lines, maxUtf8Bytes) and redact(text). Export only Plus-owned, explicitly selected logs; redact bearer/cookie/token/email/account IDs before preview/export; collapse repeats and routine polling while preserving failures; enforce actual UTF-8 byte bound; preview before share/save. It cannot promise access to all Android/native crash logs.
- Friend Activity: fetchFriendActivity(signal) returns Result. User-triggered only, no background polling. Validate version/shape, isolate parse failure, show unavailable/unsupported, keep data local. No undocumented persisted-query hash in a release dependency.
- ListenBrainz: enqueueQualifiedListen(event), flushListens(signal). Require opt-in, encrypted credentials, account scoping, bounded offline queue/backoff and inspect/clear/export controls. No exactly-once promise across ambiguous timeouts; use documented [submission API](https://listenbrainz.readthedocs.io/en/latest/users/api/core.html).

## 4. **Step-by-Step Execution Checklist**

Each item is an independent review slice with its focused tests green before moving on. Keep unfinished controls hidden.

1. Record current diff, build/version identity, backups, device acceptance, and rollback steps in docs/ROADMAP_ACCEPTANCE.md; preserve in-progress edits.
2. Reconcile readme.md and compatibility notes with actual Spotify 9.2 build/diagnostics; mark partial and unvalidated hooks accurately.
3. Run existing extension, Python, native unit, and packaging checks to establish baseline; record results.
4. Use scrcpy/device to reproduce Marketplace search/detail/update/back/settings/enable/disable/quarantine/rollback. Fix only reproduced issues in retained API-2 sources/patches; add fixture tests.
5. Implement pure DiagnosticDigest redaction/compaction and strict UTF-8 byte bound; test secrets, repeated lines, noise/failure retention, malformed and multibyte input.
6. Add preview/share export beside backup controls; distinguish diagnostic report from restorable backup; verify cancel and share failure.
7. Harden extension capability/integrity disclosure, update acknowledgement on expanded capabilities, legacy warnings, listener disposal, quarantine, and rollback.
8. Add Liked Songs stage timings and cold/warm phone baseline without changing fetch behavior.
9. Add complete account-scoped snapshots, validation, cancellation, account invalidation, and atomic replacement.
10. Add Quick Load/Full Analysis, lazy metadata, bounded adaptive concurrency/cache, virtualized results, progress and timing.
11. Add bookmark folders/tags/notes/search/dedup/resume and versioned import/export; migrate old bookmarks without data loss.
12. Add named queue snapshots, occurrence identity, diff/preview, guarded restore, readback and partial/unknown status.
13. Add JSON/CSV/M3U8 transfer with parser/size limits, manual match correction, confidence display and preview.
14. Add playlist audit for unavailable/duplicate items, repeated artist/album runs, stale entries and recording variants; unknown stays unknown.
15. Add duplicate-aware merge preview with separate source/target duplicate counts and fresh-only/all choices. Add batch-like planner only after like mutation/readback capability is established.
16. Preserve user-verified Shuffle+ ordering; show planned/skipped/observed order, readback and guarded undo.
17. Add deterministic local taste/radio using history, likes, playlists, genres, recency and popularity; show “why this track” and artist caps.
18. Add six local collections (unplayed saves, rediscoveries, highly rated, frequently skipped, bookmarks, long-unheard favorites); add opt-in explicit/version filters and user-managed artist exclusions.
19. Implement SponsorBlock pure parser, prefix and ID validation, categories, duration checks, segment display/manual skip/undo. Automatic skip stays gated by explicit opt-in and phone evidence; no music video mapping until separately verified.
20. Add lyric source list, per-track manual switch, provider status/retry; preserve Spotify default and existing offsets.
21. Add LRCLIB fallback with attribution, caching, rate-limit policy, transient/missing distinction and provider diagnostics.
22. Add translation/romanization/backing-vocal/duet enrichment only with same-song and text alignment; preserve repeated chorus pairing and provenance; never synthesize word timings.
23. Add lyric accessibility (contrast, font/spacing, reduced animation, line-only), timing correction import/export, optional haptics and meaning links.
24. Add Genius story/community annotations as opt-in; conservative matching/manual correction/attribution. Add line long-press only if view lifecycle and lyric-line mapping pass device validation.
25. Add on-demand cached native credits and artist navigation; distinguish unavailable from empty.
26. Add cancellable producer/writer scan over selected cached playlists with progress and incomplete-coverage notice.
27. Add ISRC-assisted external links/manual per-track overrides and recording variants; never silently change a selected recording.
28. Add glass Performance/Balanced/Quality presets, independent overrides, AMOLED/contrast/reduced transparency/motion, preview/reset.
29. Add Plus-owned density/layout choices for phone/landscape/tablet without replacing Spotify navigation.
30. Add local stats recaps/taste summary with export/delete controls; private local profile by default.
31. Add optional ListenBrainz beside Last.fm with secure token, qualified scrobbles, bounded offline retry, import preview/dedup, opt-out and deletion.
32. Add artist/album watchlists with manual refresh; schedule only if metadata source contract/rate limits are verified.
33. Research Friend Activity/“Added By”/similar-track operations. Prototype only after current-version auth/header/shape tests and device validation; disabled by default, with local features unaffected.
34. Run full package/emulator/device acceptance and record evidence per feature, not as a single app-wide compatibility claim.
35. Keep two research spikes out of production controls until proven: Spotify-only timer fade with volume restore/output-route behavior; stable audio-session access for EQ/DSP/per-device profiles.

## 5. **Edge Cases & Verification**

Run in the configured Node 22/Python 3.12/JDK/Android SDK environment with pinned API-2 inputs. These are implementation acceptance commands; this planning task does not run tests or change source.

Existing extension regression gate after every extension slice:

    npm --prefix extensions/local-suite run check

Add each new test to the existing npm test script when introduced. Focused proposed commands:

    node --test extensions/local-suite/tests/roadmap-library.test.mjs extensions/local-suite/tests/roadmap-queue.test.mjs extensions/local-suite/tests/roadmap-transfer.test.mjs extensions/local-suite/tests/roadmap-discovery.test.mjs extensions/local-suite/tests/roadmap-metadata.test.mjs extensions/local-suite/tests/roadmap-social.test.mjs extensions/local-suite/tests/roadmap-services.test.mjs
    .\gradlew.bat testDebugUnitTest
    python -m unittest discover -s tools -p "test_*.py"
    .\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
    python tools/verify_module_apk.py app/build/outputs/apk/debug/app-debug.apk
    python tools/verify_api2_assets.py app/build/outputs/apk/debug/app-debug.apk
    python tools/verify_variant_addon.py app/build/outputs/apk/debug/app-debug.apk --variant debug

On Linux CI use bash ./gradlew instead of .\gradlew.bat. Android tests use existing API-37 emulator setup/connectedAndroidTest. Compilation alone does not verify authenticated playback, account writes, Spotify 9.2 hooks, or SponsorBlock reliability.

- Phase 0/1: malformed/undeclared manifests; integrity mismatch; expanded capabilities; legacy extension; interrupted update/rollback; quarantine; listener leaks; Marketplace interactions; startup when optional hook fails.
- Diagnostics: token/cookie/email/account/opaque secret; malformed/multibyte/oversized lines; duplicates; noisy polling next to failure; exact byte limit; cancel/share failure; exported report must not become a restorable backup or include diagnostics by default.
- Liked Songs: empty/100,000 entries, repeated cursor, account switch, missing revision, corrupt cache, cancellation, offline, partial page, 401/403/429/5xx. Never mark partial membership complete.
- Queue/bookmarks: duplicate occurrences, stale preview, Connect queue change, mismatched current track, unavailable track, partial/unknown write, interrupted restore, old bookmark migration; undo cannot erase external edits.
- Transfer/merge/audit: malformed/oversized formats, CSV quoting/newlines, source vs target duplicates, unsupported/local URI, ambiguous match, chunk boundary, partial write, unknown write never retried.
- Discovery: seeded repeatability, missing metadata, insufficient pool, artist cap, explicit filters, skip loop/manual seek, recording variant; explain score inputs.
- SponsorBlock: hash-prefix collision/wrong ID, service mismatch, malformed/out-of-range/overlap, dynamic ad/duration drift, pause/buffer/ad, rapid episode switch, seek loop/undo, category/data-saver settings, 404 vs transient failure. Measure coverage before automatic mode.
- Lyrics/Genius: missing vs timeout, 429/5xx/cooldown, 120-second miss expiry, stale callback, cover/remaster ambiguity, invalid LRC/duration, offset preservation, translation mismatch, repeated chorus, one-third threshold, missing backing vocals, changed Genius JSON, negative-vote/empty note, missing story, attribution/manual correction.
- Credits/links/social: private endpoint unavailable, partial credits, invalid/conflicting ISRC, override persistence, hash/schema change, protobuf parse failure, no friends/access, timeout/cancel. Local discovery must work without social endpoint.
- Appearance/services: migration, rotation, preview cancellation, large font, timer route/Connect, token revocation, account separation, restart, duplicate history import, ambiguous submission, retry bound, export/delete.
- Phone release matrix: cold start/About diagnostics; Marketplace/extensions; playback; Shuffle+ observed order; seek; lyrics/source switch; timer; bookmarks; queue restore; playlist preview/write using disposable playlist; rotation/background/offline/Connect.

Liked Songs performance acceptance requires five comparable cold and warm phone runs with median/p95 for cache display, first render, collection refresh and enrichment separately. Warm Quick Load must display the complete cache before refresh completes; scrolling must remain responsive on a 10,000-item fixture; cancellation stops enrichment; partial refresh never replaces a valid complete snapshot. Do not claim faster loading without measurements.

Defaults: Quick Load on; external providers and Friend Activity off until enabled; Genius and SponsorBlock disclose external requests; SponsorBlock begins with manual segment skipping; haptics, filters, scrobbling and network integrations are opt-in. Migrations preserve existing preferences/bookmarks and have an export/rollback route.

