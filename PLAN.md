# Spotify Plus Roadmap and Implementation Blueprint

Target checkout: scratch/spotify-920-work.

> **Repository status (2026-12-27, main @ 5990485 + PR #17):**
> - **Shipped on `main` (`5990485`):** Phases 0–2A (`1–10`), Phase 2B (`11–15`, PR `#6`), Phase 3 (`16–19`), Phase 4 (`25–27`), Phase 5 (`20–23`, Checkpoint 6L **partial** — anonymous Worker flows passed on S24 Ultra, managed bearer-token auth matrix still open; Item `24` Genius meaning shipped in PR `#8`), Phase 6 (`28–29` + unified Theme/Liquid Glass/perf fixes in PRs `#9–#10`), Phase 7 Item `32` + Open Music Knowledge (PR `#15`), Tier 1 Queue Remaining Time & Track-Count Sleep Timer (PRs `#12–#13`), Tier 1 Lyrics Screen-Awake Guards / Pocket Touch-Lock / 120 Hz / Desk HUD (PR `#14`), and Tier 2 ReccoBeats Batch Audio Features / Camelot Sort / Harmonic Matcher (PR `#16`).
> - **Implemented & S24 Ultra-verified in PR `#17` (`feat/phase7-recaps-listenbrainz`):** Phase 7 Items `30` (Local Stats Recaps & Taste Summary) and `31` (Opt-in ListenBrainz scrobbling with Android Keystore `ServiceCredentialStore`, async `ListenBrainzBridge`, existing-history backfill, and opt-in auto-flush), plus parallel ReccoBeats batching, permanent `5,000`-entry cache, and DJ-style harmonic chaining.
> - **Still open / research gates:** Item `4` (Marketplace device repro), Checkpoint 6L managed bearer-token auth matrix, remaining Tier 1 shortlist items (Context Memory Suite, Playlist Reverse Membership/Intersection & Skip Already-Liked), Tier 3 `9.2.0.2053` spikes, Item `33` (Friend Activity research gate), Item `34` (remaining device acceptance matrix), and Item `35` (audio effects / timer fade research gates).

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
- Shipped Phase 5 paths (`149a122`): `app/src/main/java/com/lenerd46/spotifyplus/hooks/` (`ExternalLyricsProvider.java`, `ExternalLyricsCredentialStore.java`, `ImportedLyrics.java`, `LyricsFilePicker.java`, `LyricsPlaybackClock.java`, `LyricsSession.java`, `LyricsSourceDialog.java`, `LyricsVersions.java`, `RichSyncLyrics.java`, `TimedLyricsParser.java`, `TtmlLyrics.java`, `WordTimedLyrics.java`), `.github/workflows/lyrics-backend.yml`, and tests under `app/src/test/java/com/lenerd46/spotifyplus/hooks/` (the proposed `beautifullyrics/providers/` directory was not created).
- Shipped Item `24` (`fcefb67`, PR `#8`): `app/src/main/java/com/lenerd46/spotifyplus/hooks/GeniusMeaningClient.java`, `extensions/local-suite/shared/genius-meaning.mjs`, and tests (`GeniusMeaningClientTest.java`, `roadmap-metadata.test.mjs`).
- Shipped Phase 7 & Tier 2 (`e04c3b6` PR `#15`, `5990485` PR `#16`, PR `#17`): `extensions/local-suite/shared/open-knowledge.mjs`, `release-watchlist.mjs`, `audio-features.mjs`, `stats-recap.mjs`, `service-sync.mjs`, `app/src/main/java/com/lenerd46/spotifyplus/api2/ServiceCredentialStore.java`, `ListenBrainzBridge.java`, and tests (`roadmap-open-knowledge.test.mjs`, `roadmap-audio-features.test.mjs`, `roadmap-services.test.mjs`, `ServiceCredentialStoreTest.java`).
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

1. **[Built]** Record current diff, build/version identity, backups, device acceptance, and rollback steps in docs/ROADMAP_ACCEPTANCE.md; preserve in-progress edits.
2. **[Built]** Reconcile readme.md and compatibility notes with actual Spotify 9.2 build/diagnostics; mark partial and unvalidated hooks accurately.
3. **[Built]** Run existing extension, Python, native unit, and packaging checks to establish baseline; record results.
4. **[Deferred — device repro open]** Use scrcpy/device to reproduce Marketplace search/detail/update/back/settings/enable/disable/quarantine/rollback. Fix only reproduced issues in retained API-2 sources/patches; add fixture tests.
5. **[Built]** Implement pure DiagnosticDigest redaction/compaction and strict UTF-8 byte bound; test secrets, repeated lines, noise/failure retention, malformed and multibyte input.
6. **[Built]** Add preview/share export beside backup controls; distinguish diagnostic report from restorable backup; verify cancel and share failure.
7. **[Built]** Harden extension capability/integrity disclosure, update acknowledgement on expanded capabilities, legacy warnings, listener disposal, quarantine, and rollback.
8. **[Built]** Add Liked Songs stage timings and cold/warm phone baseline without changing fetch behavior.
9. **[Built]** Add complete account-scoped snapshots, validation, cancellation, account invalidation, and atomic replacement.
10. **[Built]** Add Quick Load/Full Analysis, lazy metadata, bounded adaptive concurrency/cache, virtualized results, progress and timing.
11. **[Built — Phase 2B; PR #6]** Add bookmark folders/tags/notes/search/dedup/resume and versioned import/export; migrate old bookmarks without data loss.
12. **[Built — Phase 2B; PR #6]** Add named queue snapshots, occurrence identity, diff/preview, guarded restore, readback and partial/unknown status.
13. **[Built — Phase 2B; PR #6]** Add JSON/CSV/M3U8 transfer with parser/size limits, manual match correction, confidence display and preview.
14. **[Built — Phase 2B; PR #6]** Add playlist audit for unavailable/duplicate items, repeated artist/album runs, stale entries and recording variants; unknown stays unknown.
15. **[Built — Phase 2B; PR #6]** Add duplicate-aware merge preview with separate source/target duplicate counts and fresh-only/all choices. Add batch-like planner only after like mutation/readback capability is established.
16. **[Built — Phase 3]** Preserve user-verified Shuffle+ ordering; show planned/skipped/observed order, readback and guarded undo.
17. **[Built — Phase 3]** Add deterministic local taste/radio using history, likes, playlists, genres, recency and popularity; show “why this track” and artist caps.
18. **[Built — Phase 3]** Add six local collections (unplayed saves, rediscoveries, highly rated, frequently skipped, bookmarks, long-unheard favorites); add opt-in explicit/version filters and user-managed artist exclusions.
19. **[Built — auto-skip gated on 9.2 seek]** Implement SponsorBlock pure parser, prefix and ID validation, categories, duration checks, segment display/manual skip/undo. Automatic skip stays gated by explicit opt-in and phone evidence; no music video mapping until separately verified.
20. **[Built — Phase 5; 6L auth matrix open]** Add lyric source list, per-track manual switch, provider status/retry; preserve Spotify default and existing offsets.
21. **[Built — Phase 5; 6L auth matrix open]** Add LRCLIB fallback with attribution, caching, rate-limit policy, transient/missing distinction and provider diagnostics.
22. **[Built — Phase 5]** Add translation/romanization/backing-vocal/duet enrichment only with same-song and text alignment; preserve repeated chorus pairing and provenance; never synthesize word timings.
23. **[Built — Phase 5]** Add lyric accessibility (contrast, font/spacing, reduced animation, line-only), timing correction import/export, optional haptics and meaning links.
24. **[Built — Phase 5; PR #8]** Add Genius story/community annotations as opt-in; conservative matching/manual correction/attribution. Add line long-press only if view lifecycle and lyric-line mapping pass device validation.
25. **[Built — live empty/429 edge cases open]** Add on-demand cached native credits and artist navigation; distinguish unavailable from empty.
26. **[Built — Phase 4]** Add cancellable producer/writer scan over selected cached playlists with progress and incomplete-coverage notice.
27. **[Built — conservative matching]** Add ISRC-assisted external links/manual per-track overrides and recording variants; never silently change a selected recording.
28. **[Built — Phase 6; unified Theme/perf in PR #9, #10]** Add glass Performance/Balanced/Quality presets, independent overrides, AMOLED/contrast/reduced transparency/motion, preview/reset.
29. **[Built — partial S24 Ultra QA; unified Theme/perf in PR #9, #10]** Add Plus-owned density/layout choices for phone/landscape/tablet without replacing Spotify navigation.
30. **[Built — Phase 7; PR #17, S24 Ultra verified]** Add local stats recaps/taste summary with export/delete controls; private local profile by default.
31. **[Built — Phase 7; PR #17, S24 Ultra verified (incl. backfill & opt-in auto-flush)]** Add optional ListenBrainz beside Last.fm with secure token, qualified scrobbles, bounded offline retry, import preview/dedup, opt-out and deletion.
32. **[Built — Phase 7; PR #15]** Add artist/album watchlists with manual refresh; schedule only if metadata source contract/rate limits are verified.
33. **[Research gate — not started]** Research Friend Activity/“Added By”/similar-track operations. Prototype only after current-version auth/header/shape tests and device validation; disabled by default, with local features unaffected.
34. **[In progress — partial device matrix]** Run full package/emulator/device acceptance and record evidence per feature, not as a single app-wide compatibility claim.
35. **[Research gate — out of production]** Keep two research spikes out of production controls until proven: Spotify-only timer fade with volume restore/output-route behavior; stable audio-session access for EQ/DSP/per-device profiles.

### Post-Phase 6 / Audited Research Gates Shortlist (2026-12-24)

1. **Tier 1 — Ready to Spec (High Confidence, Pure Local / Native View APIs; respects `9.2.0.2053` disabled Compose targets):**
   - [x] **Queue Remaining Time, Finish Timestamp & Track-Count Sleep Timer ("Stop After N Songs"):** Queue duration/end-time pill via `QueuePlaybackHistoryHook.java` (`layout_queue_sheet_content`) + track-boundary countdowns in `CustomSleepTimer` (`SleepTimerHook.java`). *(Built — PR #12, #13)*
   - [ ] **Context Memory Suite (Auto-Resume + Per-Context Playback Profiles + Unified Track Notes):** Passive `contextUri -> trackUri/posMs` store & per-context filter/auto-skip profiles in `@suite/*` (`StorageBackupHelper`), surfacing Resume in `Playlist Plus` / `NowPlayingUITarget`, and unifying Track Notes into Phase 2B Item `11` (`BookmarksStore`).
   - [ ] **Playlist Reverse Membership ("Which Playlists Have This?") & Intersection Builder + Discovery Auto-Skip:** Extend `playlist-index.mjs` / `playlist-merge.mjs` with URI+ISRC membership lookup & 2-playlist shared-tracks intersection, plus opt-in ~1.5 s Safe-Mode "Skip Already-Liked" in `smart-skip.mjs` (with Connect guard and consecutive-skip cap).
   - [x] **Lyrics Screen-Awake Pause/Proximity Guard, Pocket Touch-Lock & S24 Ultra Display/Desk HUD Pack:** Clear `FLAG_KEEP_SCREEN_ON` (`BeautifulLyricsHook.java`) on pause or `Sensor.TYPE_PROXIMITY` near-state, add opt-in Pocket Touch-Lock overlay, and add S24 Ultra 120 Hz window preference + landscape Desk HUD. *(Built — PR #14)*
2. **Tier 2 — Ready to Spec (Opt-In Open Metadata & Audio Intelligence, Rate-Limited & Cached):**
   - [x] **ReccoBeats Batch Audio Features (`<= 40` IDs/ISRCs) + Camelot/BPM Sort & Library Harmonic Matcher:** Consolidate `BeautifulLyricsHook.java`'s single-track ReccoBeats call into a shared opt-in `@suite/audio-features-v1` LRU cache powering BPM/Key badges, Harmonic sorting, and Camelot library crate matching in `Playlist Plus` / `Shuffle+`. *(Built — PR #16; parallel batching, permanent 5,000-entry cache & harmonic chaining in PR #17)*
   - [x] **Open Music Knowledge & Release Radar Pack (MusicBrainz `ws/2` + Cover Art Archive + Wikidata/Wikimedia REST + ListenBrainz Explore):** Global `1 req/s` queue with custom `User-Agent` enriching `Phase3Panel` (`links-media.mjs` Item `27`) with sample/cover/remix lineage, 1200px archival art, Wikidata-resolved Wikipedia lore (CC BY-SA), and unblocking Phase 7 Release Watchlists (Item `32`) via ListenBrainz `/1/explore/fresh-releases/`. *(Built — PR #15. Optional Phase 7 BYO-key candidate: `setlist.fm` Tour Setlist → Playlist.)*
3. **Tier 3 — `9.2.0.2053` Device & DexKit Research Gates (Disabled Behind Flags Until Verified on S24 Ultra):**
   - [ ] **A–B Section Looper & `9.2.0.2053` Live Seek Gate:** Pair with Phase 3 SponsorBlock live-seek verification (`PlayerHook` `seekTo(aMs)`, `200 ms` armed tick, `>= 1500 ms` minimum span, Connect active-device disablement).
   - [ ] **`9.2.0.2053` Queue/Shuffle & DAC UI Declutter Spike ("Play After Context", Disable Smart Shuffle, Canvas/Feed Toggles):** Bounded DexKit/on-device spike checking `SetQueue` context-end insertion with Smart Shuffle, Esperanto shuffle-lens suppression, and clean `HomePageHook`/DAC card hiding without Compose slot breakage. *(Clean-room only; no GPL-3.0 code reuse.)*
   - [ ] **Android Auto Custom Browse Tree & Playback Actions (Opt-In; Requires AA Developer Settings → Unknown Sources):** Hook Spotify's `MediaBrowserServiceCompat` (`onGetRoot`, `onLoadChildren`, `onCustomAction`) and `MediaSessionCompat` custom actions to surface pinned local collections, Shuffle+ triggers, and Quick Bookmark on car head units. Gate on headless cold-start hook attachment, 5-second FGS compliance, and clean fallback when AA Unknown Sources is off.
4. **Explicitly Excluded / Deferred (Do Not Re-Research):**
   - Retired/locked APIs: Odesli/Songlink public API (retired Jul 2026), WhoSampled (acquired by Spotify Nov 2025, no public API), AcousticBrainz (discontinued), Bandsintown (partner-only), and deprecated Spotify Web API Dev Mode endpoints.
   - Out-of-scope / blocked on non-root LSPatch Android 17: WebDAV/Jellyfin local-file streaming proxy, Discord user-token RPC (ToS risk), Client Waveform / `Visualizer`, and Android 16–17 Live Updates (`POST_PROMOTED_NOTIFICATIONS` manifest gate).

### Phase 5 priority — Beautiful Lyrics word timing

**Reported issue:** On Spotify 9.2.0.2053, Beautiful Lyrics 1.0.0 shows line-level highlighting for “Red Water” even with automatic generation enabled. The prior chat reports the message “Spotify cached audio request is unavailable” and that only Split Lyrics was available in the observed menu. The cloud session did not inspect the phone or establish the cause; matching version labels do not prove identical installed and repository builds. Treat the audio failure as a reproduction target, not a confirmed root cause. Word/syllable timing improvements are medium confidence; a fix for Spotify cached-audio access is a research gate until a supported path is demonstrated.

Complete this investigation at the start of Phase 5, before adding providers (items 20–23):

1. Identify the actual installed patched APK/module and active Beautiful Lyrics extension build; compare their packaged assets and versions with the working-tree build without assuming version labels establish identical code. Preserve existing phone data.
2. Reproduce on the reported song and other tracks on the S24 Ultra. Record the active lyrics component, source timing type, auto-generation setting, menu availability, generation state and exact error, without recording credentials or private library contents. Distinguish the extension generator from the separate native lyrics UI and manual Split Lyrics editor.
3. Trace the generator’s Spotify audio request, host capability and error handling. Determine whether failure is track-specific, due to unavailable cached audio, Spotify 9.2 compatibility, or another cause. Review the existing pinned Android extension and retained packaging patches; compare [upstream Beautiful Lyrics](https://github.com/surfbryce/beautiful-lyrics) as design evidence, not as a drop-in Android implementation. Record any access, licensing, privacy, and performance constraints before selecting a solution. Do not bypass playback protections or introduce a download pipeline.
4. Prefer trustworthy provider-supplied word/syllable timings where available and correctly matched. Investigate supported on-device alignment only when audio access is available; keep line-synced lyrics and manual timing as fallbacks. Do not invent precise word timestamps from line timestamps alone or claim all tracks can be generated.
5. Expose clear line-synced, word/syllable-synced, generating, and generation-unavailable/error states, with an actionable reason where known. Preserve existing offsets, manual edits, source attribution, cache integrity and cancellation across track changes and app restarts.
6. Add focused tests for supported and unavailable audio, provider timing, alignment success/failure/cancellation, stale callbacks, manual edit preservation and fallback. On the phone verify several tracks, including the reported song, provider-timed and line-only cases, generation when available, the unavailable-audio message, and generated/manual timing persistence after reopening. Record observed outcomes and limitations in docs/ROADMAP_ACCEPTANCE.md; do not mark generation fixed solely from a successful build or unit tests.

### Phase 5 follow-up pass — additional lyric sources

**[Checkpoint 6 handoff](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6-handoff) complete offline. [Phone acceptance](docs/ROADMAP_ACCEPTANCE.md#phase-5-phone-acceptance-matrix) remains pending.** [Checkpoint 5](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-5--combined-offline-verification) verified the debug module and retained API-2 outputs. The [adopted sequence](docs/PHASE5_SOURCE_RESEARCH.md#adopted-checkpoint-4-sequence) through 4.8A covers shared Now Playing and extension timing, manual comparison and corrections, source offsets, local LRC/ESLRC/YRC/TTML import, vocal enrichment and provider health.

Original remains the default lookup with opt-in LRCLIB and LyricsPlus. Spotify_lyric and BetterLyrics informed the design. AMLL metadata and NetEase-style YRC are supported in local files only. Online AMLL, NetEase, QQ Music and Kugou lack sufficient rights or recording evidence. Musixmatch and LyricFind remain deferred. PaxSenix, Megalobiz and BiniLyrics add access, authorization or duplication concerns. No new online route or floating overlay was added. Start the next separately authorized device pass with the reported two-view timing discrepancy.

**[Checkpoint 6A feasibility review](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6a--musixmatch-and-lyricfind-feasibility) is ready for review.** Musixmatch documents a Spotify-ID lookup, RichSync and translated subtitles. Verify plan access, credentials, display rights, territory checks, reporting and retention before any implementation. LyricFind still requires an authorized partner schema. Both unofficial access paths are excluded. The existing phone matrix is unchanged.

**[Checkpoint 6B access and pricing](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6b--authorized-musixmatch-access-and-costs) is ready for review.** Grow is the first reported timed tier, with no confirmed RichSync or translation entitlement. Verify pricing, both daily quotas, permission for synchronized playback, territory handling, credentials and view reporting in writing before implementation. No purchase, provider activation or unofficial fallback.

**[Checkpoint 6C offline RichSync](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6c--offline-richsync) is ready for review.** Synthetic responses exercise recording identity, fragment timing and synchronized translations. All 105 focused JVM tests passed. The converter is unregistered. Live access and phone acceptance remain pending.

**[Checkpoint 6D response review](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6d--richsync-response-review) is ready for review.** Corrected fractional timing and nested subtitles. Strvm returns raw JSON and uses a different translation method. All 111 focused offline tests passed. No live provider or phone acceptance.

**[Checkpoint 6E offline lookup](docs/PHASE5_SOURCE_RESEARCH.md#checkpoint-6e--offline-lookup) is partial.** Synthetic lookup and cancellation checks passed. Musixmatch remains unavailable in the app pending an authorized access and display path.

**[Checkpoint 6F independent review](docs/CHECKPOINT_6F_HANDOFF.md) passed focused offline checks.** The initial 6F HTTPS provider was credential-free. Both views share source selection and endpoint-specific version corrections. 151 JVM, 7 Node and 5 Python tests passed. Live service and handset acceptance remain pending. Stop before 6G.

**[Checkpoint 6G independent review](docs/CHECKPOINT_6G_HANDOFF.md) passed offline.** 30 Python and 28 JVM tests passed. The local service supports six formats. Container execution, HTTPS deployment and phone acceptance remain pending. The 6H review follows.

**[Checkpoint 6H independent review](docs/CHECKPOINT_6H_HANDOFF.md) passed offline.** Managed authentication covers health, lookup and version selection. The Java client and Python server passed loopback checks for rotation, revocation and throttling. Real Android Keystore, Docker, HTTPS and phone acceptance remain pending. The 6I review follows.

**[Checkpoint 6I independent review](docs/CHECKPOINT_6I_HANDOFF.md) passed offline.** The production registry supports the local library, optional authorized AMLL files and an optional LRCLIB adapter tested with synthetic responses. Manual comparisons preserve the primary hit. Provider authorization, real HTTPS, deployment and phone acceptance remain open. Stop before 6J.

**[Checkpoint 6J independent review](docs/CHECKPOINT_6J_HANDOFF.md) passed offline.** The combined runner passed 259 tests without skips. Two isolated API-2 builds matched all 386 checkout files using retained inputs. Fixed external translation selection and early denial delivery. Stop before 6K pending review of the host, authorized data and validation plan. Deployment, TLS and phone acceptance remain open.

**[Checkpoint 6K independent review](docs/CHECKPOINT_6K_HANDOFF.md) passed offline.** 267 tests passed and both rebuilds matched 386 files. Managed startup requires an active key. The proxy defaults to denial. Stop before 6L pending container and trusted HTTPS checks. Live providers and phone testing remain unverified.

**[Checkpoint 6L phone testing & acceptance](docs/CHECKPOINT_6L_HANDOFF.md) is partial.** Anonymous Worker lookup/health, Compare & correct, local import, per-source offsets, sheet switching, lifecycle, and rapid track switching passed on S24 Ultra; managed bearer-token auth, rotation/revocation, anonymous-route denial, Worker access policy, and log redaction remain open.

The original investigation scope remains:

1. Evaluate AMLL TTML lookup by Spotify track ID, including coverage, recording identity, word timing, duet and background-vocal handling, attribution, and caching.
2. Review Spotify_lyric's confidence matching, manual correction, and per-source offsets. Add appropriate controls while preserving existing per-track offsets and edits.
3. Research NetEase, QQ Music, Kugou, and Musixmatch access, licensing, reliability, recording matches, and available timing. Implement a source only after its contract and matching are verified.
4. Consider floating lyrics as an optional presentation improvement after the main lyrics view and timing pass device acceptance.
5. Validate local-file alignment on the phone and continue the supported Spotify audio-input investigation. Keep Visualizer generation disabled until the owner changes that decision.

References: [Spotify_lyric](https://github.com/absswds/Spotify_lyric), [MusixMatch-Lyrics](https://github.com/Paxsenix0/MusixMatch-Lyrics), and [FloatingLyrics](https://github.com/thfProjects/FloatingLyrics).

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

---

# Phase 3 Reference Plan (Completed) & APK Signing Diagnosis

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Per owner instructions for this session, do **not** create commits, alter branches, or install APKs on a device.

**Active Checkout:** `C:/Users/wmako/Documents/GitHub/Plus` (`main` @ `5990485` + PR `#17` on `feat/phase7-recaps-listenbrainz`, 2026-12-27; verify `git status` and `git log` before new work).

**Current project status (2026-12-27):** Phases 0–2A (`1–10`), Phase 2B (`11–15`, PR `#6`), Phase 3 (`16–19`), Phase 4 (`25–27`), Phase 5 (`20–23`, Checkpoint 6L partial; Item `24` Genius meaning, PR `#8`), Phase 6 (`28–29` + unified Theme/Liquid Glass/perf fixes, PRs `#9–#10`), Tier 1 queue/timer/display packs (PRs `#12–#14`), Tier 2 Open Music Knowledge + Phase 7 Item `32` (PR `#15`), and Tier 2 ReccoBeats audio features/harmonic matcher (PR `#16`) are shipped on `main`. Phase 7 Items `30–31` (local stats recaps & opt-in ListenBrainz scrobbling with backfill and auto-flush) plus parallel ReccoBeats batching / permanent `5,000`-entry cache / harmonic chaining are implemented and S24 Ultra-verified in PR `#17`. S24 Ultra acceptance is partial but recorded: native settings, Bookmarks, Sleep Timer, Song Credits, SponsorBlock, representative extension sheets, anonymous Worker lyrics flows, Recaps/Taste Summary, ListenBrainz Keystore save/clear + live 146-listen submission, and ReccoBeats batch persistence passed the exercised checks. Song Credits is known to close on rotation; landscape content after reopening, TalkBack, managed bearer-token auth matrix, and remaining device matrix checks remain open/deferred. See [docs/ROADMAP_ACCEPTANCE.md](docs/ROADMAP_ACCEPTANCE.md) and [docs/CHECKPOINT_6L_HANDOFF.md](docs/CHECKPOINT_6L_HANDOFF.md).

**Phase Scope & Deferral Record:**
- **Phase 0, Phase 1, and Phase 2A** (checklist items `1–10`): Implemented on `main` (see [docs/ROADMAP_ACCEPTANCE.md](docs/ROADMAP_ACCEPTANCE.md)); Marketplace device repro (`4`), Connect discovery, and live Spotify `9.2.0.2053` seek interaction remain explicitly deferred/unverified.
- **Phase 2B** (checklist items `11–15`: bookmark folders/tags/notes/migration, named queue snapshots `queue-snapshots.mjs`, JSON/CSV/M3U8 collection transfer `collection-transfer.mjs`, playlist audit `playlist-audit.mjs`, duplicate-aware playlist merge `playlist-merge.mjs`, and tabbed UX): **Implemented on `main` (PR `#6`).**
- **Phase 3** (checklist items `16–19`): **Implemented on `main`.** Covers Shuffle+ order preservation, planned/skipped/observed readback and guarded queue undo (`16`); deterministic local taste/radio with "why this track" and artist caps (`17`); six local collections with opt-in explicit/version filters and user-managed artist exclusions (`18`); and the Experimental podcast SponsorBlock parser, validation, bounded cache, visible segment display, manual skip, undo suppression, and gated automatic skip (`19`).
- **Phase 4** (checklist items `25–27`): **Implemented on `main`**, with live empty/429 edge cases (`25`) and conservative matching (`27`) noted in [docs/ROADMAP_ACCEPTANCE.md](docs/ROADMAP_ACCEPTANCE.md).
- **Phase 5** (checklist items `20–24`): Items `20–23` **implemented on `main`** with Checkpoint 6L **partial** (anonymous Worker flows passed on S24 Ultra; managed bearer-token auth matrix still open). Item `24` (Genius meaning) **implemented on `main` (PR `#8`)**.
- **Phase 6** (checklist items `28–29`): **Implemented on `main`** with unified Theme/Liquid Glass/perf fixes (PRs `#9–#10`); partial S24 Ultra QA recorded.
- **Phase 7 & Tier 1/2 Shortlist** (checklist items `30–32`): Item `32` + Open Music Knowledge **implemented on `main` (PR `#15`)**; Tier 1 queue/timer/display packs (PRs `#12–#14`) and Tier 2 ReccoBeats audio features (PR `#16`) **implemented on `main`**; Items `30–31` + parallel ReccoBeats batching / permanent cache / harmonic chaining **implemented & S24 Ultra-verified in PR `#17`**.
- **Research Gates** (checklist items `33`, `35` & remaining Tier 1/3 shortlist items): **Not started / gated.**

**Historical Phase 3 Goal (retained for reference):** Deliver Phase 3 (Shuffle+ order readback & guarded queue undo, deterministic local taste/radio & six local collections with opt-in filters/exclusions, and Experimental podcast SponsorBlock segment inspection & manual skip/undo) with full offline test coverage while diagnosing the `app-debug.apk` signing certificate mismatch prior to device testing.

**Architecture:** Keep Shuffle+'s verified R25 native playback/queue protocol (`ShuffleEngine` / `ShufflePlusBridge`) untouched on the wire while adding occurrence-aware planned/skipped/observed readback and CAS-guarded queue undo in `extensions/local-suite/shared/shuffle.mjs`. Build a pure, deterministic local discovery engine (`extensions/local-suite/shared/local-discovery.mjs`) backed by shared `@suite/*` storage (`StatsBridge`, `RatingsStore`, `BookmarksStore`, `SmartSkipStore`, `playlist-index.mjs`, and `DiscoveryPrefsStore`) with zero social/private endpoint dependencies. Implement podcast SponsorBlock as a pure Java parser/validator/tracker (`PodcastSponsorSegments.java`) paired with an opt-in native `FeatureSheets` controller (`PodcastSponsorSkip.java`) whose preferences live in `spotifyplus_sponsorblock` (compatible with `StorageBackupHelper`) and whose automatic seeking stays strictly gated off until Spotify `9.2.0.2053` live seek is verified on device.

**Tech Stack:** JavaScript ES2020 / TypeScript 5.9 / React 19 (`spotifyplus` API-2 SDK, `node:test`), Java 21 / Android SDK 35 / JUnit 4 / Gson 2.13 / OkHttp 4.12 / Xposed (`de.robv.android.xposed`), Python 3.12 packaging verifiers.

**Spec:** Sections 1–5 of `PLAN.md` (items `16–19`) and `docs/ROADMAP_ACCEPTANCE.md`.

## Global Constraints

- Do not modify files outside `C:/Users/wmako/Documents/GitHub/Plus`.
- Do not discard or overwrite pre-existing work; keep all Section 1–5 roadmap items and confidence labels (`High`, `Medium`, `Experimental`, `Low confidence/research gate`) intact.
- Do not implement any Phase 2B (`items 11–15`) or Phase 4–7 (`items 20–35`) features.
- Do not commit, push, merge, or alter branches unless explicitly requested.
- Do not uninstall Spotify, clear app data, generate/substitute signing keys, or install APKs / run device tests.
- Do not expose credentials, tokens, account identifiers, private track lists, or secrets.
- Defaults (`PLAN.md` line 152): external providers off until enabled; SponsorBlock discloses external 4-hex prefix requests and begins with manual segment skipping (automatic skip gated on opt-in + phone seek verification); explicit/version filters are opt-in (off by default).

## APK Signing Certificate Mismatch Diagnosis (Pre-Device Gate)

### 1. Observed Certificates Across Project Artifacts and Local Setup

Inspection with `apksigner verify --print-certs` and `keytool -list -v` established four distinct signing states across the two Android packages involved in non-root LSPatch deployments:

| Artifact / Package | Package Name | Variant / Origin | Signer DN | Certificate SHA-256 Digest |
| --- | --- | --- | --- | --- |
| Local `~/.android/debug.keystore` & local `app-debug.apk` (`scratch/integrate-920-main/app/build/outputs/apk/debug/app-debug.apk`, `scratch/spotify-920-work/.../app-debug.apk`) | `com.lenerd46.spotifyplus` (`versionCode=42`) | Local `assembleDebug` (default AGP debug signing) | `C=US, O=Android, CN=Android Debug` | `0d442eaf59e6e398313191ff15e71e7735e783ee8f1b41bccc9ee2eac41e76c9` |
| Recovered phone standalone module (`scratch/spotifyplus-module-current.apk`, `scratch/spotify-920-work/scratch/phase1-installed-module.apk`) | `com.lenerd46.spotifyplus` (`versionCode=42`) | Pulled from phone (`2026-11-16`) | `C=US, O=Android, CN=Android Debug` | `0d442eaf59e6e398313191ff15e71e7735e783ee8f1b41bccc9ee2eac41e76c9` |
| CI `SpotifyPlus-Debug-APK` (`imported-chat/recovered/deliverables/app-debug.apk` and every GitHub Actions `assembleDebug` run) | `com.lenerd46.spotifyplus` (`versionCode=42`) | Ephemeral `ubuntu-latest` runner `~/.android/debug.keystore` | `C=US, O=Android, CN=Android Debug` | `97f5c1528aa855d3ba33a4e572d7d433d54124de8217d04586a408c700bca012` (changes on every CI run) |
| Local `app-release-unsigned.apk` (`scratch/integrate-920-main/app/build/outputs/apk/release/app-release-unsigned.apk`) | `com.lenerd46.spotifyplus` (`versionCode=42`) | Local `assembleRelease` without `SIGNING_KEYSTORE_FILE` | *(Unsigned — no v1/v2 signature)* | *(Unsigned; not directly installable)* |
| CI `SpotifyPlus-Release-APK` (`app-release.apk` on `push` to `main`) | `com.lenerd46.spotifyplus` (`versionCode=42`) | `assembleRelease` with `secrets.SIGNING_KEYSTORE_BASE64` | *(Project release certificate in GitHub Actions secret)* | *(Key not present locally; `SIGNING_KEYSTORE_FILE` is unset)* |
| Installed & patched Spotify host (`scratch/spotify-current-9.2.0.2053.apk`, `scratch/phase2-p1-device/spotify-original-9.2.0.2053-492-lspatched.apk`) | `com.spotify.music` (`9.2.0.2053`, `versionCode=148387875`) | Integrated LSPatch (`useManager: false`, `sigBypassLevel: 2`, `scratch/lspatch-field-id-fixed.jar`) | `CN=xiawanli, OU=aa, O=aa, L=aa, ST=aa, C=CN` | `c081890cf2a1adf13e56d7b50a4f3d8edb35b7c46d6ccc732dd997b7e433be1d` |

### 2. Root Cause & Variant Selection Analysis

1. **How signing is selected in `app/build.gradle` (`14`, `30–49`) and `.github/workflows/android.yml` (`95–100`, `138–163`):**
   - `app/build.gradle` defines **no explicit `signingConfigs.debug`**, so `assembleDebug` always signs `app-debug.apk` with whichever machine-local `~/.android/debug.keystore` exists on the build host. Every GitHub Actions `ubuntu-latest` runner generates a brand-new random debug certificate (`SpotifyPlus-Debug-APK`), which mismatches both the phone's `0d442eaf...` workstation debug certificate and the CI Release certificate.
   - `signingConfigs.release` is activated **only** when `SIGNING_KEYSTORE_FILE` (paired with `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, and `SIGNING_KEY_PASSWORD`) is set in the environment. On `push` to `main`, CI decodes `secrets.SIGNING_KEYSTORE_BASE64` into `spotifyplus-release.jks` and produces `SpotifyPlus-Release-APK` (`app-release.apk`). Locally, `SIGNING_KEYSTORE_FILE` is unset, so `assembleRelease` produces `app-release-unsigned.apk`.
2. **Which APK actually updates the running phone installation:**
   - **Active non-root integrated LSPatch host (`com.spotify.music`):** As confirmed by `assets/lspatch/config.json` in `scratch/phase2-p1-device/spotify-original-9.2.0.2053-492-lspatched.apk` (`"useManager": false`, `"sigBypassLevel": 2`), Spotify runs in **integrated/portable LSPatch mode** with the module embedded at `assets/lspatch/modules/com.lenerd46.spotifyplus.apk`. Installing `com.lenerd46.spotifyplus` (`app-debug.apk` or `app-release.apk`) standalone does **not** update the embedded module inside `com.spotify.music`, and `app-debug.apk` cannot update `com.spotify.music` (different package and signer). Updating the running integrated host in place (`adb install -r`, preserving all Spotify app data and logins) requires repatching `scratch/spotify-original-9.2.0.2053.apk` with `scratch/lspatch-field-id-fixed.jar --sigbypasslv 2 -m <arm64-module.apk>`, which signs the output `com.spotify.music` APK with LSPatch's `c081890cf2a1adf13e56d7b50a4f3d8edb35b7c46d6ccc732dd997b7e433be1d` certificate matching the installed `com.spotify.music` package.
   - **Standalone `com.lenerd46.spotifyplus` package (if installed separately on the phone):**
     - If the installed `com.lenerd46.spotifyplus` package was installed from CI's **`SpotifyPlus-Release-APK` (`app-release.apk`)**, **no** `app-debug.apk` (neither CI's ephemeral debug key nor this workstation's `0d442eaf...` debug key) can update it. Updating it in place requires `app-release.apk` signed with the project's release keystore (`SIGNING_KEYSTORE_BASE64` / `SIGNING_KEYSTORE_FILE`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`), which is **not present in this local workspace** (do not generate or substitute a replacement key).
     - If the installed `com.lenerd46.spotifyplus` package is still the `2026-11-16` workstation build (`scratch/spotifyplus-module-current.apk`, SHA-256 `0d442eaf...`), a CI-downloaded `SpotifyPlus-Debug-APK` fails with a certificate mismatch (`97f5c152...`/ephemeral vs `0d442eaf...`), whereas a locally built `app-debug.apk` on this workstation matches `0d442eaf...`.
3. **Safe Next Steps Before Device Testing (No Uninstall / No Data Clear):**
   - Keep `app/build.gradle` signing configuration unchanged (do not generate or substitute a fake release keystore).
   - Before any future phone install, verify the target APK's package name and SHA-256 signer digest offline with the command below:
     - To update **integrated Spotify (`com.spotify.music`)** in place without clearing Spotify data: embed the verified ARM64 module APK into `scratch/spotify-original-9.2.0.2053.apk` with `scratch/lspatch-field-id-fixed.jar` (`--sigbypasslv 2`) and confirm the patched APK's outer signer SHA-256 equals `c081890cf2a1adf13e56d7b50a4f3d8edb35b7c46d6ccc732dd997b7e433be1d`.
     - To update standalone **`com.lenerd46.spotifyplus`** if it is release-signed on the phone: use the CI `SpotifyPlus-Release-APK` built on `main` (or supply `SIGNING_KEYSTORE_FILE` and its credentials securely outside Git). If it is workstation-debug-signed (`0d442eaf...`), only a local build using `~/.android/debug.keystore` (`0d442eaf...`) matches; never use CI's `SpotifyPlus-Debug-APK` for in-place updates.

### 3. Repeatable Non-Device Signing Verification Command

Run in Windows PowerShell from the repository root (touches zero devices and exposes zero secrets):

```powershell
$apksigner = "scratch\android-sdk\build-tools\35.0.0\apksigner.bat"
foreach ($candidate in @(
  "app\build\outputs\apk\debug\app-debug.apk",
  "scratch\spotifyplus-module-current.apk",
  "scratch\spotify-current-9.2.0.2053.apk",
  "scratch\phase2-p1-device\spotify-original-9.2.0.2053-492-lspatched.apk"
)) {
  if (Test-Path $candidate) {
    Write-Host "=== $candidate ==="
    & $apksigner verify --print-certs $candidate | Select-String "Signer #1 certificate (DN|SHA-256 digest)"
  }
}
```

## Review Focus

1. **Duplicate track occurrences in Shuffle+ queue undo & order readback:** A queue with `[Song A (occ 0), Song A (occ 1), Song B (occ 2)]` must preserve both occurrences of `Song A` in `inversePermutation`, `previewUndo`, and `comparePlannedObservedOrder` without collapsing by URI. *(Pinned in Task 1: `tests/roadmap-discovery.test.mjs` & `tests/shuffle.test.mjs`)*
2. **External playback / Connect queue modification before Shuffle+ Undo:** If the user or another Spotify Connect device advances the current song, inserts a queued song, or skips/removes an upcoming song after a queue shuffle, `previewUndo` must reject the undo before staging confirmation rather than overwriting external changes. *(Pinned in Task 1: `tests/roadmap-discovery.test.mjs`)*
3. **Auto-skip cascade / manual seek bursts polluting `frequently_skipped` and radio scoring:** Rapid `< 2000 ms` skip-loop bursts (e.g., 3+ tracks auto-skipped within 6 seconds) and within-track seeks (`ListeningTracker.markSeek()`) must not mark tracks as intentionally skipped in `StatsBridge` or `buildLocalCollections`. *(Pinned in Task 2: `tests/roadmap-discovery.test.mjs`)*
4. **URI-only / missing-metadata liked rows and recording variants in `recommendLocal`:** Candidate pools from fast Liked Songs snapshots (`metadataUnavailable: true`, `explicit: null`, `popularity: null`) must score cleanly without `NaN` or crashes, while Album/Deluxe/ISRC variants of seed or higher-ranked tracks are deduplicated and artist caps (`maxPerArtist`) are strictly enforced even on small/insufficient pools. *(Pinned in Task 2: `tests/roadmap-discovery.test.mjs`)*
5. **SponsorBlock 4-hex SHA-256 prefix collisions, dynamic-ad duration drift, and undo re-skip loops:** `PodcastSponsorSegments` must drop colliding `videoID`s and non-`Spotify` service rows, drop segments whose `videoDuration` drifts beyond `±3000 ms` from live episode duration, merge gaps `<= 1000 ms`, enforce `>= 1000 ms` segment duration, and suppress a segment after `undoSkip` until the playhead exits `[startMs - 1500, endMs)` or the episode changes. *(Pinned in Task 4: `PodcastSponsorSegmentsTest.java`)*

---

## Phase 3 File Structure & Responsibilities

- **Modify:** `PLAN.md` — Record Phase 2B deferral, APK signing diagnosis + non-device verification command, and Phase 3 task-by-task TDD blueprint.
- **Modify:** `extensions/local-suite/shared/shuffle.mjs` — Add `inversePermutation`, `comparePlannedObservedOrder`, `ShuffleClient.prototype.lastOrderRecord`, `ShuffleClient.prototype.readbackOrder` (preferring atomic `ShufflePlus.readback()`), and `ShuffleClient.prototype.previewUndo` while keeping verified `ShuffleEngine` wire calls and `"shuffle-write-v1"` journal behavior intact.
- **Modify:** `extensions/local-suite/tools/patch-shuffle-sdk.mjs` — Expose read-only `ShufflePlus.readback()` (`shuffleplus.readback`) on the API-2 SDK.
- **Modify:** `app/src/main/java/com/lenerd46/spotifyplus/api2/ShufflePlusBridge.java` — Add read-only atomic `shuffleplus.readback` snapshot returning `currentUri`, `currentUid`, and `upcoming` with real `ContextTrack.provider()` (`"autoplay"`, `"queue"`, `"context"`) and `isQueued` without consuming tickets or mutating playback.
- **Modify:** `tools/test_shuffle_engine.py` — Verify `shuffleplus.readback` returns atomic upcoming entries and `"autoplay"` tail providers with zero writes.
- **Modify:** `extensions/local-suite/shared/stats.mjs` — Tag active `ListeningTracker` sessions with `seeked: true` when `markSeek()` fires during playback.
- **Modify:** `extensions/local-suite/shared/suite-store.mjs` — Extend `StatsBridge.syncFromEvents` and `hydrateTracks` with burst-filtered, seek-safe `skipCount` without altering existing `count`/`lastPlayed`/`listenedMs` fields.
- **Create:** `extensions/local-suite/shared/local-discovery.mjs` — Pure deterministic PRNG (`seededRng`), `@suite/discovery-prefs-v1` store (`DiscoveryPrefsStore`), opt-in explicit/version/artist-exclusion matcher (`matchesDiscoveryFilters`), six local collections (`buildLocalCollections`), and deterministic local taste/radio recommender (`recommendLocal`, `recommendLocalWithDiagnostics`) with `"why this track"` reasons and artist caps.
- **Modify:** `extensions/local-suite/shared/ui.tsx` — Render optional `t.discoveryWhy` (`"Why: ..."`) and `t.collectionDetail` metadata lines inside `Results` cards.
- **Modify:** `extensions/local-suite/apps/shuffle-plus/index.tsx` — Surface `"Inspect observed playback order"` (planned/skipped/observed summary), `"Preview undo last queue shuffle"` / `"Confirm undo queue shuffle"`, and `"radio"` (`Local Taste Radio`) mode with deterministic seed & artist-cap controls while keeping all existing controls and preflight layout invariants intact.
- **Modify:** `extensions/local-suite/apps/playlist-plus/index.tsx` — Add Local Discovery & Smart Collections view selector (`Loaded collection`, `Local Taste Radio`, and all six local collections), opt-in explicit/version filter toggles (off by default), and user-managed artist exclusions.
- **Modify:** `extensions/local-suite/apps/listening-stats/index.tsx` — Expose local smart collection views (`Highly rated`, `Frequently skipped`, `Long-unheard favorites`) alongside `Forgotten favorites` under `This device`.
- **Modify:** `extensions/local-suite/shared/phase3-panel.tsx` — Add per-artist Discovery Exclusion toggle (`Exclude from Discovery` / `Include in Discovery`) synced through `@suite/discovery-prefs-v1`.
- **Modify:** `extensions/local-suite/package.json` — Register `tests/roadmap-discovery.test.mjs` in `npm test`.
- **Create:** `extensions/local-suite/tests/roadmap-discovery.test.mjs` — Regression tests for Shuffle+ readback/guarded undo, deterministic local radio, six local collections, opt-in filters, artist exclusions, burst-skip protection, and recording-variant deduplication.
- **Modify:** `extensions/local-suite/tests/shuffle.test.mjs` — Focused unit coverage for `inversePermutation`, `comparePlannedObservedOrder`, and `ShuffleClient` guarded undo/readback interaction with `"shuffle-write-v1"`.
- **Create:** `app/src/main/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegments.java` — Pure Java SponsorBlock protocol & state engine (`extractEpisodeId`, `hashPrefix`, `buildLookupUrl`, `parseSegments`, `usableSegments`, `nextSkip`, `undoSkip`, `EpisodeTracker`, `SegmentCache`).
- **Create:** `app/src/main/java/com/lenerd46/spotifyplus/features/PodcastSponsorSkip.java` — Opt-in native `FeatureSheets` drawer page & playback observer (`spotifyplus_sponsorblock` preferences, external-request disclosure, cancellable OkHttp lookup, visible segments, manual skip via `MediaController`, undo skip, and device-gated automatic skip).
- **Create:** `app/src/test/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegmentsTest.java` — JUnit 4 tests for all SponsorBlock parsing, validation, duration-drift, merge-gap, cache/cooldown, undo-suppression, and gated auto-skip invariants.
- **Modify:** `app/src/main/java/com/lenerd46/spotifyplus/hooks/SleepTimerHook.java` — Initialize `PodcastSponsorSkip.initialize(context)` in an isolated `try/catch` beside `CustomSleepTimer.initialize(context)`.
- **Modify:** `app/src/main/java/com/lenerd46/spotifyplus/api2/Api2Runtime.java` — Forward `PodcastSponsorSkip.onPlayerState(state)` safely in `onPlayerState` and bump `SUITE_SEED_REV` to `"phase3-discovery-shuffle-0.4.0"`.
- **Modify:** `app/src/main/res/values/strings.xml` — Add SponsorBlock experimental UI strings.
- **Modify:** `docs/ROADMAP_ACCEPTANCE.md` — Record Phase 2B deferral, APK signing diagnosis, Phase 3 verification results, and remaining on-device validation steps.

---

### Task 1: Shuffle+ Planned/Skipped/Observed Readback & Guarded Queue Undo (Item 16)

**Files:**
- Modify: `extensions/local-suite/shared/shuffle.mjs`
- Modify: `extensions/local-suite/tests/shuffle.test.mjs`
- Test: `extensions/local-suite/tests/roadmap-discovery.test.mjs`

**Interfaces:**
- Consumes: `ShufflePlus.capabilities()`, `ShufflePlus.previewQueue()`, `ShufflePlus.apply(ticket, order)`, `Player.getState()`, `Queue.get()`, `UpNext.get()`, `beginJournal` / `checkpointJournal` (`write-journal.mjs`).
- Produces:
  - `inversePermutation(order: number[]): number[]`
  - `comparePlannedObservedOrder(planned: { mode: "queue" | "collection"; currentUri?: string | null; tracks: Array<{ uri: string; title?: string; artist?: string; occurrence?: number }> }, observed: { currentUri?: string | null; upcoming: Array<{ uri: string; uid?: string; title?: string; artist?: string; provider?: string; isQueued?: boolean }> }): OrderComparison`
  - `ShuffleClient.prototype.lastOrderRecord(): ShuffleOrderRecord | null`
  - `ShuffleClient.prototype.readbackOrder(job?: { cancelled?: boolean }): Promise<OrderComparison>`
  - `ShuffleClient.prototype.previewUndo(job?: { cancelled?: boolean }): Promise<ShuffleUndoPlan>`

- [x] **Step 1: Write failing unit tests in `extensions/local-suite/tests/shuffle.test.mjs` and `extensions/local-suite/tests/roadmap-discovery.test.mjs`**

Test assertions covering:
1. `inversePermutation([2, 0, 1])` returns `[1, 2, 0]`, restores duplicate-URI `[Song1#0, Song1#1, Song2#2]` occurrences in exact original order, and throws on out-of-range/duplicate indices.
2. `comparePlannedObservedOrder` distinguishes `"confirmed"` (full prefix/window match with optional trailing `provider: "autoplay"` items), `"partial"` (identifies exact `skipped` planned positions when item #2 is missing before item #3, or `currentMatches === false`, or `unexpected` insertions), and `"unknown"` (when observed state is null/unavailable).
3. `ShuffleClient.previewUndo`:
   - After a confirmed `queue` shuffle, calls `ShufflePlus.previewQueue()` without mutating playback, verifies `capturedCurrentUri` and 1-for-1 upcoming URI match against `plannedTracks`, and produces a fresh single-use plan whose `apply()` restores exact pre-shuffle occurrence order and marks the undo record `undone: true`.
   - Rejects undo when `needsReview()` is true (`phase: "unknown"`), when `mode === "collection"`, when `undone === true`, when `Player.getState().trackUri` changed externally, or when an external device/user added, removed, or reordered any upcoming song.
   - Best-effort `"shuffle-history-v1"` persistence never breaks `"shuffle-write-v1"` checkpoint failure handling.

- [x] **Step 2: Run focused Shuffle+ tests to verify RED failure**

Run: `node --test extensions/local-suite/tests/shuffle.test.mjs extensions/local-suite/tests/roadmap-discovery.test.mjs`
Expected: FAIL with missing exports `inversePermutation` / `comparePlannedObservedOrder` / `previewUndo`.

- [x] **Step 3: Implement readback comparison and guarded undo in `extensions/local-suite/shared/shuffle.mjs`**

Preserve existing Fisher-Yates `permutation`, `shuffleTracks`, `playbackRange`, `safeDiagnostics`, and `"shuffle-write-v1"` journal semantics. Retain `originalTracks` (with 0-based `occurrence`) on `ShuffleClient.queue()` plans; after `checkpointJournal` marks `"shuffle-write-v1"` `"complete"`, best-effort save bounded `"shuffle-history-v1"` (capping stored track rows to `SHUFFLE_LIMIT` compact `{ uri, title, artist, occurrence }` entries). Implement `readbackOrder(job)` (reading live current track + upcoming entries via `Queue.get()` / `UpNext.get()`, or `ShufflePlus.previewQueue()` when `Queue`/`UpNext` are absent, without sending any write) and `previewUndo(job)`.

- [x] **Step 4: Run focused Shuffle+ tests to verify GREEN**

Run: `node --test extensions/local-suite/tests/shuffle.test.mjs extensions/local-suite/tests/roadmap-discovery.test.mjs`
Expected: PASS (0 failures).

---

### Task 2: Deterministic Local Discovery, Six Collections, Filters & Exclusions Engine (Items 17 & 18)

**Files:**
- Modify: `extensions/local-suite/shared/suite-store.mjs`
- Create: `extensions/local-suite/shared/local-discovery.mjs`
- Modify: `extensions/local-suite/package.json`
- Test: `extensions/local-suite/tests/roadmap-discovery.test.mjs`

**Interfaces:**
- Consumes: `clean`, `finite`, `genreTags`, `normalizeTrack`, `normalizeTitleArtistKey` (`model.mjs`); `KEYWORD_PRESETS`, `extractTrackArtists` (`smart-skip.mjs`); `RatingsStore`, `StatsBridge`, `BookmarksStore` (`suite-store.mjs`).
- Produces (`extensions/local-suite/shared/local-discovery.mjs`):
  - `DISCOVERY_PREFS_KEY = "@suite/discovery-prefs-v1"`
  - `LOCAL_COLLECTION_IDS` (`["unplayed_saves", "rediscoveries", "highly_rated", "frequently_skipped", "bookmarks", "long_unheard_favorites"]`)
  - `seededRng(seed?: string | number): () => number`
  - `DiscoveryPrefsStore` (`readState()`, `writeState(patch)`, `setExplicitFilter(mode)`, `toggleVersionFilter(presetId, enabled)`, `excludeArtist(artist)`, `includeArtist(keyOrName)`, `setMaxPerArtist(limit)`)
  - `matchesDiscoveryFilters(track, prefs, smartSkipState?): { allowed: boolean; reason: string }`
  - `buildLocalCollections(input: CollectionInput): Record<string, any[]>`
  - `recommendLocal(input: DiscoveryInput): Recommendation[]`
  - `recommendLocalWithDiagnostics(input: DiscoveryInput): { recommendations: Recommendation[]; poolSize: number; eligibleCount: number; variantDedupedCount: number; artistCappedCount: number; insufficientPool: boolean }`

- [x] **Step 1: Write failing tests in `extensions/local-suite/tests/roadmap-discovery.test.mjs`**

Test assertions covering:
1. `seededRng("seed-alpha")` produces identical sequences across calls and distinct sequences for `"seed-beta"`.
2. `StatsBridge.syncFromEvents` counts intentional short non-qualifying sessions (`!play && listenedMs < 30000`) in `skipCount`, ignores manual-seek single-track sessions from `ListeningTracker`, and ignores rapid auto-skip cascades (3+ consecutive `< 2000 ms` sessions within 6 seconds).
3. `recommendLocal(input)`:
   - Uses all six local signal families (`history`, `likes`, `playlists`, `genres`, `recency`, `popularity`), emits non-empty `"why this track"` `reasons` and `why` text plus numeric `scoreBreakdown`, and produces identical ordering for identical `(input, seed, nowMs)`.
   - Enforces `maxPerArtist` (e.g. `2`), avoids back-to-back same-artist placement when alternatives exist, deduplicates recording variants (`isrc` and `normalizeTitleArtistKey`), excludes seed tracks and their recording variants, handles URI-only `metadataUnavailable` rows without `NaN`, and returns partial non-throwing results when the eligible pool is smaller than `limit`.
4. `buildLocalCollections(input)` populates all six collections (`unplayed_saves`, `rediscoveries`, `highly_rated`, `frequently_skipped`, `bookmarks`, `long_unheard_favorites`) with accurate membership boundaries and respects opt-in `explicitFilter` (`"off"` default vs `"hide-explicit"` vs `"clean-only"`), opt-in `excludedVersionPresets` (never false-matching `"Alive"` or `"Live Forever"`), and user-managed `excludedArtists`.

- [x] **Step 2: Run discovery tests to verify RED failure**

Run: `node --test extensions/local-suite/tests/roadmap-discovery.test.mjs`
Expected: FAIL with `ERR_MODULE_NOT_FOUND` for `../shared/local-discovery.mjs`.

- [x] **Step 3: Implement burst-safe `skipCount` in `suite-store.mjs` and create `local-discovery.mjs` + register test in `package.json`**

Keep all default filters opt-in (`explicitFilter: "off"`, `excludedVersionPresets: {}`, `excludedArtists: {}`, `maxPerArtist: 2`). Ensure `StatsBridge.syncFromEvents` preserves backward-compatible summary shape while adding `skipCount`, and `hydrateTracks` populates `skipCount`. Add `tests/roadmap-discovery.test.mjs` to `extensions/local-suite/package.json` `"test"`.

- [x] **Step 4: Run discovery and suite unit tests to verify GREEN**

Run: `npm.cmd --prefix extensions/local-suite test`
Expected: PASS across all unit test files including `roadmap-discovery.test.mjs`.

---

### Task 3: Extension UI Integration for Shuffle+, Playlist Plus, Listening Stats & Queue/Bookmarks+ (Items 16–18)

**Files:**
- Modify: `extensions/local-suite/shared/ui.tsx`
- Modify: `extensions/local-suite/apps/shuffle-plus/index.tsx`
- Modify: `extensions/local-suite/apps/playlist-plus/index.tsx`
- Modify: `extensions/local-suite/apps/listening-stats/index.tsx`
- Modify: `extensions/local-suite/shared/phase3-panel.tsx`
- Test: `extensions/local-suite/tests/roadmap-discovery.test.mjs` (plus `shuffle-host.test.mjs`, `host-preflight.test.mjs`, `phase3-overlay-preflight.test.mjs`)

**Interfaces:**
- Consumes: Task 1 `ShuffleClient` (`readbackOrder`, `previewUndo`, `lastOrderRecord`) and Task 2 `local-discovery.mjs` (`DiscoveryPrefsStore`, `buildLocalCollections`, `recommendLocalWithDiagnostics`, `VERSION_FILTER_IDS`).
- Produces:
  - `Results` (`ui.tsx`) displays `Why: {t.discoveryWhy}` and optional `t.collectionDetail` when present on a track row.
  - `Shuffle+` (`apps/shuffle-plus/index.tsx`) adds `"radio"` (`Local Taste Radio`) mode with seed & artist-cap controls, `"Inspect observed playback order"` readback panel (showing planned/skipped/observed counts and rows), and `"Preview undo last queue shuffle"` -> `"Confirm undo queue shuffle"`, without performing extra API calls on mount or shifting controls below the 40-track preview list.
  - `Playlist Plus` (`apps/playlist-plus/index.tsx`) adds Discovery view selector (`Loaded collection`, `Local Taste Radio`, and the six local collections), opt-in explicit/version filter toggles, and user-managed excluded-artist add/remove controls.
  - `Listening Stats` (`apps/listening-stats/index.tsx`) adds local collection views (`Highly rated`, `Frequently skipped`, `Long-unheard favorites`) beside `Forgotten favorites (30d+)`.
  - `Phase3Panel` (`shared/phase3-panel.tsx`) adds per-artist `Exclude from Discovery` / `Include in Discovery` buttons synced with `@suite/discovery-prefs-v1`.

- [x] **Step 1: Add UI/integration assertions and verify TypeScript & host preflight requirements**

Add integration test cases in `extensions/local-suite/tests/roadmap-discovery.test.mjs` verifying end-to-end state flow across shared `@suite/*` storage (excluding an artist in `DiscoveryPrefsStore` immediately filters both `Playlist Plus` collection/radio projections and `Shuffle+` radio ordering; `Results`-compatible track projection carries `discoveryWhy`).

- [x] **Step 2: Run test to verify RED failure before UI projection helper / wiring**

Run: `node --test extensions/local-suite/tests/roadmap-discovery.test.mjs`
Expected: FAIL on missing UI projection / cross-app helper assertion.

- [x] **Step 3: Implement UI updates in `ui.tsx`, `shuffle-plus/index.tsx`, `playlist-plus/index.tsx`, `listening-stats/index.tsx`, and `phase3-panel.tsx`**

Ensure zero network or sync bridge calls run unprompted on component mount so all existing preflight harnesses (`host-preflight.test.mjs`, `shuffle-host.test.mjs`, `phase3-overlay-preflight.test.mjs`) pass unmodified.

- [x] **Step 4: Run `typecheck`, `test`, `build`, and `preflight` (once SDK is linked)**

Run: `npm.cmd --prefix extensions/local-suite test`
Expected: PASS.

---

### Task 4: Experimental Podcast SponsorBlock Parser, Cache, Manual Skip/Undo & Gated Auto-Skip (Item 19)

**Files:**
- Create: `app/src/main/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegments.java`
- Create: `app/src/main/java/com/lenerd46/spotifyplus/features/PodcastSponsorSkip.java`
- Create: `app/src/test/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegmentsTest.java`
- Modify: `app/src/main/java/com/lenerd46/spotifyplus/hooks/SleepTimerHook.java`
- Modify: `app/src/main/java/com/lenerd46/spotifyplus/api2/Api2Runtime.java`
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Consumes: `com.google.gson.JsonParser`, `okhttp3.OkHttpClient`, `android.media.session.MediaController`, `FeatureSheets`, `RemoveCreateButtonHook.registerSideButton`, `Api2Runtime.onPlayerState`.
- Produces (`PodcastSponsorSegments.java`):
  - `extractEpisodeId(String uriOrUrl): String` (22-char base62 ID for `spotify:episode:` / `open.spotify.com/episode/` only; `null` for tracks, music videos, ads, malformed IDs)
  - `hashPrefix(String episodeId): String` (4 lowercase SHA-256 hex chars)
  - `buildLookupUrl(String baseUrl, String episodeId, Set<String> categories): String`
  - `parseSegments(String jsonBody, String expectedEpisodeId): List<Segment>`
  - `usableSegments(List<Segment> segments, long episodeDurationMs, Set<String> categories): List<Segment>` (`±3000 ms` duration tolerance, `1000 ms` minimum segment, `1000 ms` merge gap)
  - `nextSkip(long positionMs, List<Segment> usableSegments, Set<String> suppressedKeys): Optional<SkipDecision>`
  - `EpisodeTracker` (`onPosition(String episodeId, long positionMs)`, `recordAppliedSkip(SkipDecision decision, long nowMs)`, `undoSkip(long nowMs)`, `evaluateAutoSkip(...)`)
  - `SegmentCache` (bounded 64-entry LRU; HTTP 404 cached as empty success; transient failures retry after `60_000 ms`)

- [x] **Step 1: Write failing JUnit 4 test suite in `app/src/test/java/com/lenerd46/spotifyplus/features/PodcastSponsorSegmentsTest.java`**

Test assertions covering:
1. `extractEpisodeId` accepts valid episode URIs/URLs (including `intl-*` paths) and rejects `spotify:track:*`, music videos, `spotify:ad:*`, and wrong-length IDs.
2. `hashPrefix` returns exact 4-char lowercase SHA-256 hex prefix; `buildLookupUrl` sends only `<base>/<4-hex>?service=Spotify&categories=[...]` with zero auth/account parameters.
3. `parseSegments` rejects colliding `videoID` entries sharing the 4-hex prefix, rejects `service: "YouTube"`, ignores non-`"skip"` action types and `votes <= -2`, and handles malformed/empty JSON without throwing unchecked crashes (returns empty or typed `ParseException`).
4. `usableSegments` drops segments with `|videoDurationMs - episodeDurationMs| > 3000`, drops `< 1000 ms` segments, clamps `endMs` within `episodeDurationMs` when within tolerance, and merges overlapping or `<= 1000 ms`-gap segments.
5. `EpisodeTracker` + `nextSkip` + `undoSkip`: applying a skip records `fromPositionMs`; calling `undoSkip` returns `fromPositionMs` and suppresses that segment while the playhead stays inside `[startMs - 1500, endMs)`, re-enabling it only after the playhead exits the segment or `episodeId` changes; rapid seek cooldown prevents seek loops; `evaluateAutoSkip` stays false whenever `hostSeekVerified == false`, `autoSkipOptIn == false`, paused, buffering, or in an ad.
6. `SegmentCache` caches HTTP 404 as definitive empty segments and enforces a `60_000 ms` cooldown on transient failures before permitting a retry.

- [x] **Step 2: Prepare API-2 generated sources (if not yet generated in root) and run JUnit test to verify RED failure**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.features.PodcastSponsorSegmentsTest" --no-daemon`
Expected: FAIL (compilation error: `PodcastSponsorSegments` does not exist).

- [x] **Step 3: Implement `PodcastSponsorSegments.java`, `PodcastSponsorSkip.java`, strings, and guarded hooks in `SleepTimerHook.java` & `Api2Runtime.java`**

Store preferences in `"spotifyplus_sponsorblock"` (automatically covered by `StorageBackupHelper`). Default `enabled = false` and `autoSkipOptIn = false`; keep `HOST_SEEK_DEVICE_VERIFIED = false` so zero automatic seeks run until Spotify `9.2.0.2053` seek is validated on device. Cancel in-flight OkHttp calls on episode switch or disable. Bump `Api2Runtime.SUITE_SEED_REV` to `"phase3-discovery-shuffle-0.4.0"`.

- [x] **Step 4: Run `PodcastSponsorSegmentsTest` and full `:app:testDebugUnitTest` to verify GREEN**

Run: `.\gradlew.bat :app:testDebugUnitTest --no-daemon`
Expected: BUILD SUCCESSFUL (all unit tests pass).

---

### Task 5: End-to-End Offline Validation, Packaging & Signing Verification, Acceptance Record & Code Review

**Files:**
- Modify: `docs/ROADMAP_ACCEPTANCE.md`

**Interfaces:**
- Consumes: All Phase 3 modules, tests, Python verifiers, Gradle debug/release builds, and `apksigner`.
- Produces: Verified ARM64 `app-debug.apk`, `app-release-unsigned.apk`, local-suite bundles, updated `docs/ROADMAP_ACCEPTANCE.md`, and independent subagent code-review signoff.

- [x] **Step 1: Run complete extension, Python, Gradle, APK verifier, and non-device certificate checks**

```powershell
$env:ANDROID_SDK_ROOT = (Resolve-Path "scratch\android-sdk").Path
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
python tools/prepare_api2.py --binary-inputs scratch\integrate-920-main\.api2-cache\runtime-inputs\runtime-inputs.zip
npm.cmd --prefix extensions/local-suite run check
npm.cmd --prefix extensions/local-suite run check:storage-probe
python -m unittest discover -s tools -p "test_*.py"
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease --no-daemon
python tools/verify_module_apk.py app/build/outputs/apk/debug/app-debug.apk
python tools/verify_api2_assets.py app/build/outputs/apk/debug/app-debug.apk
python tools/verify_variant_addon.py app/build/outputs/apk/debug/app-debug.apk --variant debug
python tools/verify_module_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
python tools/verify_api2_assets.py app/build/outputs/apk/release/app-release-unsigned.apk
python tools/verify_variant_addon.py app/build/outputs/apk/release/app-release-unsigned.apk --variant release
& "scratch\android-sdk\build-tools\35.0.0\apksigner.bat" verify --print-certs app\build\outputs\apk\debug\app-debug.apk
```

Expected: Every test suite, TypeScript check, production-loader preflight, Python verifier, and Gradle assembly exits `0`.

- [x] **Step 2: Update `docs/ROADMAP_ACCEPTANCE.md` with Phase 2B deferral, APK signing diagnosis, Phase 3 offline evidence, and exact remaining device validation steps**

Record exact passing counts and list the manual phone checks required after repatching Spotify `9.2.0.2053` with `scratch/lspatch-field-id-fixed.jar` (Shuffle+ readback & queue undo, local radio & six collections, Spotify 9.2 seek check, and SponsorBlock manual skip/undo before enabling automatic skip).

- [x] **Step 3: Request independent code review subagent (`requesting-code-review`)**

Dispatch read-only review subagent against the working-tree diff (`git status` + `git diff`) and `PLAN.md` (including `Review Focus`). Fix any Critical or Important findings via RED→GREEN TDD and re-run the full verification suite.


