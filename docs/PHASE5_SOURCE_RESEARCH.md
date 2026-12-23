# Phase 5 additional lyric sources

[Checkpoint 6B access and pricing](#checkpoint-6b--authorized-musixmatch-access-and-costs) updates Musixmatch after the [Checkpoint 6A feasibility review](#checkpoint-6a--musixmatch-and-lyricfind-feasibility). [Checkpoint 6C](#checkpoint-6c--offline-richsync) adds an offline synthetic converter. [Checkpoint 6D](#checkpoint-6d--richsync-response-review) corrects the timing and subtitle assumptions. Neither online provider is enabled.

## Checkpoint 6I independent review

The [review](CHECKPOINT_6I_HANDOFF.md) checks implementation against the evidence below. No live requests or fresh verification of provider contracts or rights. The previous handoff classified LRCLIB as production supported without documenting self-hosted redistribution rights. Treat the disabled exact-lookup adapter as offline verified only. The existing Android direct client is separate. AMLL is a local constrained metadata profile, with no evidence that arbitrary catalog files conform. RichSync, plain YRC, TTML, LRC and ESLRC remain format support. No new remote access was established for any other candidate. The prior matrix and commercial access limitations remain applicable.

## Checkpoint 6 handoff

**Offline work complete through Slice 4.8A on main, based on 7626040. Phone acceptance pending.** The Now Playing lyrics button and Beautiful Lyrics extension now share recording selection, timing ownership and adjustments. The reported difference between the two views still needs a device comparison. The expanded source choices are user-confirmed local files. No additional online provider was enabled.

Start with the [phone acceptance matrix](ROADMAP_ACCEPTANCE.md#phase-5-phone-acceptance-matrix) after separate authorization. The [Checkpoint 5 record](#checkpoint-5--combined-offline-verification) contains commands, retries, warnings, hashes and results. The research and design entries below follow the order of the work. Earlier proposals, limits, pending implementation notes and intermediate hashes describe those checkpoints only.

### Source decisions

| Source or feature | Decision | Evidence and limits |
| --- | --- | --- |
| Original lyrics, LRCLIB, LyricsPlus | Existing routes retained | Original uses the Plus worker with Spotify track ID and AI option. Both secondary sources default off. Each enabled lookup sends title, artist, album and duration over HTTPS. No Spotify token, account or library payload. |
| Spotify_lyric | Design ideas implemented independently | Compare available versions, pin or undo a source, mark instrumental and adjust timing per source. No licensed search contract or stable alternate-record ID. A pin follows a provider and can change on refresh. |
| AMLL TTML | Local parsing implemented. Online lookup deferred | Explicit Spotify ID membership helps manual import. The [catalog snapshot](#amll-catalog-measurement) found 462 of 2,727 distinct ID strings in multiple records. Those may be revisions. A newest-only result, missing independent ISRC and incomplete rights for underlying lyrics prevent safe automatic selection. These counts do not measure listener coverage. |
| NetEase | Local plain YRC and LRC implemented. Online research only | No verified third-party lyrics grant or reliable catalog mapping. No unofficial client requests. |
| QQ Music | Research only | No suitable standalone QRC/LRC read contract or verified recording mapping. |
| Kugou | Research only | Unverified hash and edition matching, SDK device and playback disclosures. No KRC decoding, device substitutes or tracking calls. |
| Musixmatch | [6B access review](#checkpoint-6b--authorized-musixmatch-access-and-costs) | Spotify-ID metadata lookup, RichSync and translated subtitles are documented. Plus-specific credentials, permission, reporting, limits and retention remain unresolved. |
| LyricFind | Partner inquiry deferred | Timed display and translations are advertised. The scraper does not provide an authorized client contract. |
| PaxSenix | Hosted service deferred. Cookie route rejected | Restricted client access and upstream permissions unresolved. No session credentials forwarded. |
| Megalobiz | Scraping rejected | No verified stable API, authorization or sufficient recording proof. |
| BiniLyrics and lrc.red | Duplicate integration deferred | Existing LyricsPlus overlap. No confirmed catalog equivalence, migration contract or upstream rights. |
| Better Lyrics service and BetterLyrics desktop plugins | Reference only | Fresh service access and shared storage rules remain unresolved. Desktop search and import informed the design. No token-based plugin, automatic AI text transfer, LAN bridge or third-party code imported. |
| Revera and Spotishit | Format references only | Useful YRC and TTML examples. No first-result matching, ordinal reuse or new endpoint authorization. |
| SimpMusic, Apple MusicKit | Deferred | Video mapping and content rights remain uncertain for SimpMusic. MusicKit availability does not establish a standalone timed text feed. |
| lyrics.ovh, Open Lyrics Database | Rejected for this pass | Insufficient recording and timing evidence or incompatible use restrictions. |
| Floating lyrics, audio generation | Deferred | Separate overlay permission and lifecycle review follows main-view acceptance. Visualizer generation stays disabled. Existing user-selected WAV alignment is separate and remains unverified on this candidate. |

The [research decisions](#decisions), [additional candidates](#additional-candidates) and [plugin findings](#plugin-findings) contain the source links and confidence limits. No new rights are inferred from software licenses. Reopen a remote candidate only with an authorized display and translation contract, documented fields and access limits, acceptable privacy and retention rules, and a way to reject competing editions. Existing routes retain their prior behavior without a new licensing determination.

### Implementation and maintenance map

1. **Selection and lifetime.** Native `BeautifulLyricsHook` and the API-2 bridge enter `WordTimedLyrics.resolve`. Instrumental, selected import, correction pin and saved or legacy provider choice take precedence in that order. With no override, Preferred timing starts with Original and preserves original syllables. Enabled LRCLIB precedes LyricsPlus. `LyricsSession` owns cancellable work. A successful, status-free nonlocal result can cross views for up to two minutes for the same track and selection. Track changes, source changes and teardown must discard obsolete callbacks.
2. **Matching and recovery.** `LyricsSourceDialog` and `LyricsVersions` expose **Compare & correct**. Preview does not save a choice. **Check enabled sources** can contact opted-in services. Applying rechecks availability. Secondary title, artist and album must agree after trimming and case folding, with duration within 2,000 ms. Preserve edition text. A single response cannot exclude another identically described recording. The 40-entry secondary cache retains hits for ten minutes and confirmed 404 misses for two. Other failures stay distinct and uncached. Provider cooldowns are separate. The Original cache holds up to 24 successful requests in memory for fallback. Health is a snapshot of the last completed network outcome across tracks with separate current-track cache labels.
3. **Clocks and credits.** `LyricsPlaybackClock` and the retained extension use playback position plus the track adjustment and actual timing source delta, clamped together to ±10 seconds. Tap seeking subtracts that total. Embedded file offsets apply once. Existing track adjustments remain intact and missing deltas are zero. Original fallback uses the Original delta. A translation or backing donor does not own timing. Keep source, upstream and enrichment credits separate.
4. **Files and language.** `XposedLoader` routes the temporary picker result to `LyricsFilePicker`. `ImportedLyrics`, `TimedLyricsParser` and `TtmlLyrics` validate UTF-8 LRC, ESLRC, plain YRC and TTML. One private normalized copy per track, 256 KiB each for input and normalized output, 1–32 MiB total with a 32 MiB default. Lowering the limit preserves copies and blocks growth above it. Use only authorized files. YRC credit records are discarded. No directory scan, remote translation or alignment for selected imports. Plus backups exclude imported payloads, while settings can restore a selection without its file. Reimport or change source. No bulk migration or automatic eviction.
5. **Enrichment.** Match equal normalized text within 500 ms after embedded offsets. Require uniqueness in both directions and coverage of at least one third of the larger vocal set. Preserve existing readings and explicit duet roles. Reject conflicting metadata, untagged translations and duplicate or unrelated backing. Line timing stays line timing. Imported inline translations require the requested language including region. Set the same target on both views. Separate TTML header translations, some overlapping vocals and delayed responses may be omitted.
6. **Build inputs.** Edit native sources under `app/src/main/java/com/lenerd46/spotifyplus`, retained bridge preparation in `tools/prepare_api2.py` and SDK/extension changes in `tools/apply_wave3_updates.py`. Check `tools/verify_api2_assets.py`, `tools/test_api_advertisement.py`, `tools/test_lyrics_sync.mjs` and the JVM suites. Do not hand-edit staged `app/api2-source`, `app/api2-generated`, `app/api2-assets` or APKs. Include untracked classes, tests and this record in any later review of the change set.

Checkpoint 6 rechecked all three saved manifests against the current generated files and confirmed the debug module hash against Checkpoint 5. No new build, provider query or phone operation. Historical device checks apply only to their recorded builds.

---

## Research baseline

Research checkpoint against main at 7626040. No new provider selected. Evidence includes public documentation, source inspection, anonymous AMLL catalog metadata and synthetic negative queries. No account, library queries, song lyrics, user hit-rate measurements or device checks. Confidence below concerns the evidence for integration. Unknown terms do not imply permission or a prohibition.

### Path at the start of research

BeautifulLyricsHook loads the original and resolves track duration. API-2 calls WordTimedLyrics.extensionLookup via the native bridge with ID and metadata. The original route uses the Plus worker with a Spotify ID and AI preference. Both paths read SpotifyPlus per-track selection with legacy original preference fallback. Saved local alignment is separate. Preferred timing preserves original syllables and can use enabled LRCLIB and LyricsPlus donors. Both external flags default off. The existing metadata queries send title, artist, album and duration in seconds. Neither needs a Spotify credential.

WordTimedLyrics checks title, artist and album including version text and allows a two-second duration difference. It parses LRCLIB line or word data and LyricsPlus Word data, enriches matching occurrences and retains source, upstream and donor labels. Keep line-only timing, explicit translation language, Split Lyrics drafts, Genius overrides and LyricsOffsetStore track offsets separate. Native session guards and extension cancellation flags discard obsolete results. They do not guarantee interruption of blocking HTTP calls.

External requests have a 3.5-second timeout and redirects disabled. The 40-entry URL cache retains successful conversions for ten minutes and 404s for two. Rate limiting uses separate provider backoff for 429 and 503 with Retry-After. Other failures do not become negative entries. Invalid JSON can look transient and unsupported data can look like mismatched metadata. The original retry cache is separate (24 entries). Do not reuse these coarse status strings as a new provider contract.

Retain tools/prepare_api2.py and tools/apply_wave3_updates.py as build inputs. Preparation copies pinned dist assets and patches the extension and SDK. Generated Java, bundles and APKs are outputs. Phase5LyricsTest covers conversions, repeated vocals, tagged enrichment, original retry and edit preservation. tools/test_api_advertisement.py checks SDK exposure. See ROADMAP_ACCEPTANCE.md closeout and resumed checks after 83fc1ea for the accepted baseline and deferred live cases.

## Decisions

Unless specified, authentication, quotas, credits, storage/deletion rules, redistribution rights, error schema and uptime for this use are unverified. No request is proposed for those services. All remote calls would also expose network address and client headers. Format reports from [Spotify_lyric](https://github.com/absswds/Spotify_lyric) are secondary evidence only. They establish no reliable ISRC mapping, language tags, duet or backing-vocal semantics.

* **AMLL — deferred, high technical confidence.** [Native API](https://amll.dev/reference/http-api/native) supports anonymous GET at api.amll.dev/v1/lyrics/get with spotifyId alone. Platform matching can return the newest entry, hiding alternatives. Check returned spotifyIds, variant-sensitive title and artists, duration and conflicting mappings locally. No guaranteed ISRC or measured coverage. [TTML](https://github.com/amll-dev/amll-ttml-db/blob/main/instructions/ttml-specification-en.md) supports timed spans, line timing, agents, backing and translated text. Preserve actual spans only. [Policy](https://amll.dev/reference/http-api/overview) documents 50 requests/sec/IP average, 429, short platform-ID caching and longer immutable ID caching. [Database CC0](https://github.com/amll-dev/amll-ttml-db) covers [rights the dedicator holds](https://creativecommons.org/publicdomain/zero/1.0/). Underlying lyric and translation display rights remain unresolved. Retain contributor credit if cleared.
* **Spotify_lyric — design reference, high confidence.** Apache-2.0 Android client with low-confidence suppression, manual search/import and song/source adjustments plus global offset. No standalone provider contract. No code copied. A future correction needs a stable source record ID, reversible selection and separate timing adjustment. Do not reinterpret existing track offsets or Genius annotation choices.
* **NetEase — research only, low confidence.** [Publishing terms](https://musicupload.netease.com/topic/rule) concern contributor content. No verified third-party lyrics read grant. Unofficial YRC word timing and translations would require catalog matching by metadata then NetEase ID.
* **QQ Music — research only, low confidence.** [TME](https://www.tencentmusic.com/) describes licensing services. No confirmed public QRC/LRC read contract for Plus. Searches would disclose metadata and lookup a QQ identifier. Translation availability varies.
* **Kugou — research only, low confidence.** [Open platform](https://open.kugou.com/) and [authenticated live APIs](https://fanxing.kugou.com/open/doc/pages/develop/openapi/indexpage.html) do not establish a licensed KRC word lyrics route. Catalog ID or hash mapping from metadata remains unverified. No audio fingerprinting.
* **Musixmatch — deferred, medium confidence.** [Publisher SDK schema](https://github.com/musixmatch/musixmatch-sdk/blob/master/swagger/swagger.json) documents a developer key, track search, ISRC, subtitles, copyright and tracking fields. Expect track ID or metadata/ISRC and potentially additional impression data. Require current approved plan, territories, credit/link and tracking obligations, quota, cache rights and safe key handling. Verify edition and duration even with ISRC. No assumption of word access.
* **PaxSenix — deferred hosted service, rejected cookie route.** [Lyrically](https://lyrics.paxsenix.org/) advertises JSON line, word and syllable data by upstream ID. Restricted routes require approved client identification. Activity includes anonymized IP and User-Agent. Medium confidence in advertised capability, no verified upstream rights or match guarantees. [Unofficial Spotify implementation](https://github.com/Paxsenix0/Spotify-Lyrics-API) requires a session cookie. [PHP wrapper](https://github.com/Paxsenix0/MusixMatch-Lyrics) licensing does not grant catalog access.
* **Megalobiz — reject scraping, low API confidence.** [Site](https://www.megalobiz.com/) could not be verified directly. [Third-party client](https://github.com/rukamori/lyrics) describes scraping. A title/artist search and result page would disclose the query and selected item. No stable recording identity or verified timing beyond reported LRC use.
* **BiniLyrics — defer duplicate integration, medium confidence.** [Operator](https://www.binimum.org/) identifies lrc.red as its successor. [Existing host](https://lyricsplus.binimum.org/) describes a modified LyricsPlus service. Plus already queries its /v2/lyrics/get with the four metadata fields above, without account state, and parses timed words, singer and backing fields. No verified equivalence of catalogs, replacement schema, upstream rights or provider-approved TTL. Leave existing opt-in unchanged.
* **[Floating lyrics](https://github.com/thfProjects/FloatingLyrics) — deferred.** Separate overlay lifecycle and permission review would exceed this pass.

## Extended checkpoint 2 findings

These findings refine the initial decisions above. No provider access was requested from a partner and no production lookup was added.

### AMLL catalog measurement

The [native API](https://amll.dev/reference/http-api/native) distinguishes filtering for the presence of an identifier from looking up its value. Anonymous GET requests to [the metadata list](https://api.amll.dev/v1/lyrics/list?pageSize=1) returned HTTP 200 for pageSize=1 with no filter, hasId=spotifyId and hasId=spotifyId,isrc. The respective pagination totals were 3,538, 2,224 and 2,008 records. About 63% of this database carries Spotify IDs. This does not estimate coverage of Spotify or any listener's library.

For reproducibility, start at /v1/lyrics/list?hasId=spotifyId&pageSize=100 and follow data.pagination.nextCursor as cursor while hasMore is true. In this snapshot 23 pages yielded 2,224 unique record IDs. For each distinct spotifyIds value within each row, count that row once and union its isrcs across rows. Only aggregate counts were retained.

| Observation | Count |
| --- | ---: |
| Distinct Spotify ID strings | 2,727 |
| Outside the Plus 22-character ASCII alphanumeric shape | 8 |
| Present in multiple records | 462 |
| Associated with rows containing more than one distinct ISRC in aggregate | 494 |
| Without any associated ISRC | 211 |

Categories overlap. Multiple records can be edits of the same timing. Arrays of identifiers do not establish pairwise mappings. The list lacks track duration and the current SpotifyTrack and lyrics bridge inputs lack an independent ISRC. A newest-only response cannot demonstrate uniqueness or distinguish revisions from conflicting editions. The list filter checks ID presence, so repeating a catalog scan on a phone would be disproportionate. Seek a bounded all-candidates lookup or authoritative version mapping. No catalog snapshot was added to Plus.

Negative probes to /v1/lyrics/get returned JSON 404 for both a synthetic 22-zero Spotify ID and the malformed value invalid. Omitting all parameters returned JSON 400. Validate input before interpreting 404. No positive lyrics request, rate-limit stress test or availability study was performed. Published [cache and quota guidance](https://amll.dev/reference/http-api/overview) and the [server code license](https://github.com/amll-dev/amll-ttml-api) do not resolve rights in lyrics supplied by third parties.

### Catalog access and privacy

* **NetEase** remains research-only. The [widely referenced unofficial server](https://github.com/Binaryify/NeteaseCloudMusicApi) was archived in 2024 and cites copyright protection. Its forks do not establish a provider commitment. The first-party service terms page was inaccessible during review. No verified general-purpose YRC license, auth model, quota or cache policy was found.
* **QQ Music** has a documented [Tencent IoT H5 panel method](https://cloud.tencent.com.cn/document/product/1081/67456). describeLyric uses SongMid or SongId under QQ login authorization. The response defines lyric, translation, romanization and QRC fields. This is evidence of a specific integration channel. It does not establish permission for a standalone Android client displaying lyrics alongside Spotify, language tags, a cross-catalog ID mapping or a cache grant. The [QPlay partner demo](https://github.com/tencentmusic/QQMusic_Innovation_QPlay_OpenAPI_Demo) also requires registered hardware credentials.
* **Kugou** offers a [licensed player SDK](https://open.kugou.com/docs/open-player/). Its [compliance disclosure](https://open.kugou.com/docs/mini-player/player_sdk_compliance.html) requires Android ID for authentication and billing, played-song information and app, device, locale and network diagnostics. The [privacy policy](https://open.kugou.com/docs/mini-player/player_sdk_privacy.html) requires disclosure and consent before integration. Reject this SDK for a lyrics-only lookup. No independent KRC contract was verified.
* **Spotify metadata** needs a separate review before any new outbound integration. Where applicable, [Spotify Developer Terms](https://developer.spotify.com/terms) restrict third-party transfers and provide a limited processor exception. Do not assume that user opt-in alone settles applicability or that an independent lyrics catalog qualifies as a processor.

### Additional candidates

The unknowns stated under Decisions also apply here. No new source was verified for translation tags, repeated-vocal pairing, duet or backing preservation across catalogs.

| Candidate | Evidence and disposition |
| --- | --- |
| [LyricFind](https://www.lyricfind.com/products/lyric-display) | **Partner lead, high confidence in product availability.** Explicit static, line and word display products. Obtain terms for a Spotify companion, territories, credits, reporting, retention, deletion and price plus a sample schema for ISRC, edition and duration validation. Public product details do not specify credentials, outbound fields, quotas or errors. |
| [Better Lyrics](https://docs.betterlyrics.org/reference/get-lyrics) | **Defer.** Artist, song, album and whole-second duration feed a syllable TTML route. [Authentication](https://docs.betterlyrics.org/docs/authentication) allows cached reads, can require a key on fresh fetches and says new keys are unavailable. QQ and Kugou routes are keyless. [Rate limits](https://docs.betterlyrics.org/docs/rate-limiting) distinguish cache access from fresh work. Separate authorization failures, 422, 404 and 429. [Server documentation](https://github.com/better-lyrics/api) describes persistent caching, lrc.red overlap and contribution of upstream results. No verified upstream display rights or unambiguous recording guarantee. |
| [SimpMusic](https://github.com/maxrave-dev/lyrics-frontend) | **Research only.** Public [schema](https://github.com/maxrave-dev/lyrics-frontend/blob/HEAD/src/data/openapi.json) exposes search text, YouTube video ID lookup and optional translation language, with 200/404/500 responses. Community plain and timed lyrics require an independent video-to-recording match. [Maintainer notice](https://github.com/maxrave-dev/lyrics-frontend/blob/HEAD/src/views/about.ts) explicitly disclaims verification of accuracy and licensing. |
| [lyrics.ovh](https://github.com/NTag/lyrics.ovh) | **Reject.** Artist and title in the URL, text or 404. No recording proof, duration or timed structure in that contract. MIT software licensing does not clear lyric reuse. |
| [Open Lyrics Database](https://github.com/Lyrics/lyrics-database) | **Reject.** Private educational use notice and no verified timed recording contract for Plus. |
| [Apple MusicKit](https://developer.apple.com/documentation/musickit/song/haslyrics) | **Defer.** The documented availability flag does not deliver lyric text or timing. No supported standalone TTML display contract for this use was established. |

## Checkpoint 3 — design for review

Decision at 7626040. No implementation or device acceptance. Admission to design means there is enough evidence to specify behavior and tests. Production admission additionally requires verified use rights, appropriate data handling and a recording contract that can reject ambiguity.

| Candidate | Design decision | Production boundary |
| --- | --- | --- |
| Spotify_lyric concepts | Adopt conservative evidence checks, reversible source selection and an optional source adjustment design. | Independent implementation only. No new automatic search or arbitrary record override. |
| Original, LRCLIB, LyricsPlus and saved local timing | Existing paths are the compatibility baseline. Design structured secondary outcomes and lifecycle guards here first. | Preserve routing, request fields, attribution and saved data. No endpoint migration. |
| AMLL | Conditional adapter specification below. The only new remote candidate with sufficient evidence for a detailed design. | Blocked by display and translation rights, metadata transfer review, and incomplete evidence about competing records. No code, requests, preference or dormant adapter in the proposed first slice. |
| BiniLyrics/lrc.red, Better Lyrics, SimpMusic | Defer. Existing host overlap, uncertain upstream access or licensing, and weak cross-catalog identity prevent a new selection. | Revisit with a distinct permitted contract and independently testable recording identity. |
| LyricFind, Musixmatch | Partner investigation only. | Obtain actual terms, schema, attribution, reporting, quota and key-handling requirements before designing a client. |
| NetEase, QQ Music, Kugou, PaxSenix | Defer remote integrations. The documented channels do not establish a suitable lyrics-only grant for this client. | Exclude session-cookie routes, credential forwarding, unrelated device identifiers and private endpoints. |
| Megalobiz, lyrics.ovh, Open Lyrics Database, Apple MusicKit | Exclude from this design for scraping, insufficient identity/timing, use restrictions or lack of text delivery. | No fallback queries. Floating lyrics, audio generation and alignment changes stay out of scope. |

### 1. Shared lookup and compatibility

Keep WordTimedLyrics.select as the routing boundary. Snapshot track ID, title, artist, album, duration in milliseconds, requested source, enabled flags, AI option and a per-view request generation. Supply the ID explicitly from both callers. The extension constructs a SpotifyTrack without a usable URI. Never derive identity from its display text.

Keep the existing Lookup(lyrics, status) facade. Internally, one secondary lookup accepts the snapshot, source and cancellation handle and returns a typed outcome with source, optional normalized payload and optional retry deadline. Use the existing converters and one HTTP/cache path. No provider registry, new renderer or public SDK method is needed for classification. Keep individual attempts ordered so a successful fallback can retain its real source and the failure of another source cannot become a miss.

* Native BeautifulLyricsHook and API-2 extensionLookup still obtain the original first. Explicit Original bypasses secondary lookup. Local reads only saved alignment as its alternative. Explicit external selection attempts only that enabled source and retains the original on failure. Never silently select another external source.
* Preferred preserves original syllables. Keep existing LRCLIB then LyricsPlus ordering, early returns and enrichment direction. A donor never becomes the timing owner by contributing text. Keep Source, UpstreamSource, EnrichmentSource and existing provider credits. Preserve line display separately from source timing.
* Map outcomes to shared user-facing status text at the boundary. Preserve the provider prefix used by native error handling. Keep API-2 lyrics, status and original retryable semantics. When no payload exists, retain a specific secondary status through the extension error path. Only add an optional secondary outcome field if the retained consumer needs it. Older consumers must work without it. Never expose raw response bodies or query URLs.

### 2. Outcomes, validation and caching

| Outcome | Trigger and behavior |
| --- | --- |
| Hit | Validated recording and supported timing. Cache the unadjusted conversion for ten minutes. Re-enrich a fresh copy on read. |
| Miss | Existing secondary endpoint returns 404 for a valid request. Cache for two minutes. Never infer this from an empty or rejected 200 response. |
| Disabled / insufficient identity | No enabled source or missing required metadata. Skip network and cache reads. Keep distinct explanations. |
| Recording mismatch / ambiguous | Valid conflicting metadata versus multiple unresolved plausible recordings. Reject both. A single-result service cannot prove there were alternatives. Never label a schema failure ambiguous. |
| Invalid / unsupported | Malformed JSON, oversize, wrong required field types, empty required text or impossible clocks versus a recognizable unsupported format or timing type. No negative caching. |
| Rate limited | 429 or 503 with Retry-After. Keep existing per-source monotonic cooldown, numeric seconds clamped to 1–3,600 and 60-second fallback. A valid cached result can still be read. |
| Transient / access denied | Timeout, I/O or other 5xx versus 401/403. Allow manual retry for transient failures. No retry loop, credential prompt or permanent entry. Other unexpected HTTP responses remain protocol errors. |
| Cancelled / obsolete | Discard without UI error, cache write or retry. |

Keep the 40-entry secondary URL cache and separate 24-entry original retry cache. Preserve original cache identity including disableAi. Keep fixed HTTPS hosts, redirects off for secondaries, 3.5-second secondary timeout and 256 KiB decoded body cap including chunked responses. Distinguish size rejection from interrupted reads. Validate before conversion and cache insertion. Never follow returned links. Render existing attribution as text. Any future required link must be constructed from an approved HTTPS host and validated identifier, without userinfo, redirects or arbitrary query data.

### 3. Recording and timing rules

* Preserve LRCLIB and LyricsPlus trimmed case-insensitive title, artist and album equality, positive request duration up to 86,400,000 ms and inclusive 2,000 ms difference. Keep version, live, remix and remaster qualifiers. No weighted score may compensate for conflicting evidence. Preserve valid LRCLIB line fallback when its optional word data is unusable.
* Retain existing provider units at input and seconds in the display model. Validate finite ordered intervals, positive lengths, safe arithmetic and provider-specific duration bounds. Keep simultaneous voices separate. Never split line timing into synthetic words. Apply embedded LyricOffset once on a display copy.
* For enrichment, preserve normalized equal text, start difference at most 500 ms, exactly one candidate and no donor reuse. Require matches for at least one third of the larger vocal set. Preserve existing values, reject untagged translations and keep romanization independent. Do not resolve repeated text by ordinal alone.

### 4. Conditional AMLL contract

Only reconsider after the blockers in the decision table are resolved. Require an explicit default-off opt-in explaining that the Spotify track ID and routine network headers reach api.amll.dev. No library traversal, prefetch, cookie, account, credential, audio, search by title or additional identifier transmission. Disable must invalidate work and purge that source's memory entries. Provide separate removal of saved choices if persistence is later approved.

1. Validate 22 ASCII alphanumeric characters. Require bounded evidence of all candidates or authoritative recording and revision association. Reject incomplete pages, conflicting mappings and unresolved multiple editions. Never download the catalog to determine uniqueness. A newest-only response fails this gate.
2. Require exact returned Spotify ID membership, matching version-sensitive title and artist credits, and verified recording duration within 2,000 ms. Compare album when present and reject conflicts. Reject contradictory independent ISRC evidence. Do not pair array positions or use final vocal time as recording duration. Current bridge has no independent ISRC. Pick a revision only if explicitly linked to the same verified recording.
3. Require bounded metadata and XML, strict UTF-8, namespace-aware parsing, no DTD, entities from external sources, network resolution or XInclude. Proposed limits are 256 KiB decoded, depth 32 and 20,000 elements. Reject oversize or unsupported clock syntax. Normalize documented timestamps, preserve agent and backing roles, require valid nested spans and keep line-only material at line precision. For mixed precision use validated line display if the model cannot represent it faithfully. Never infer translation language from the song.
4. Show AMLL and contributor credit separately from enrichment. Final rights terms determine mandatory credits and links. Start without disk persistence. Do not inherit another provider's cache policy. Require a permitted short mapping TTL, bounded memory, explicit invalidation and verified miss semantics before enabling caching.

### 5. Lifecycle, preferences and correction

Use independent native overlay and extension view generations. Advance on track or source change, disable, reload and teardown, including A–B–A. Cancel owned OkHttp calls and queued work, never the shared client. Recheck ownership before fallback, cache writes and main-thread publication. Keep native isOverlaySessionActive and extension effect cleanup. API-2 currently suppresses late results in JavaScript. Physical cancellation across that boundary needs a scoped request ID and cleanup signal through the retained bridge, with cancellation scoped to the originating extension instance. Do not claim transport cancellation from a discarded promise. Review this bridge change separately before shipping a new provider.

* Keep SpotifyPlus lyrics_provider_<id>, legacy lyrics_original_<id>, API-2 storage fallback and existing disabled-by-default flags. Preserve the source chooser consent dialog and lyrics.providerChanged refresh. No migration or new setting in the classification slice.
* Existing manual correction is choosing another source or returning to Preferred/Original. Do not treat Genius annotation overrides as timing corrections. No candidate picker until a provider supplies validated stable record IDs, independent metadata and reversible selection. Preserve Split Lyrics drafts and local alignment.
* Optional later control in the existing timing sheet: store a signed integer delta in SpotifyPlus under lyrics_source_delta_v1_<stableSource>_<trackId>. Use a fixed internal timing-owner identifier, never Preferred, a donor or a display label. Missing delta means zero. Effective adjustment is the existing track value plus delta, clamped to ±10,000 ms using wide arithmetic. Preserve 50/250 ms steps and sign. Reset this source removes only its delta. Never rewrite lyrics_offset_<normalized URI>. StorageBackupHelper already includes SpotifyPlus. Verify typed round-trip and older backups without the key.
* Apply the adjustment once at the playback clock, never to cached data, exports or draft text. Keep it separate from embedded timing offsets. Defer this control until both native and retained extension clock paths demonstrate equivalent sign and no double application. Do not expose a native-only adjustment.

### 6. Proposed slices and acceptance

1. **First reviewable change:** WordTimedLyrics and Phase5LyricsTest only. Classify existing secondary outcomes with synthetic production-parser and controlled HTTP tests. Preserve successful conversions, fallback order and original retry behavior. Inspect both callers before expanding scope.
2. **Separate review:** lifecycle ownership and status propagation in BeautifulLyricsHook, extensionLookup and retained tools/apply_wave3_updates.py and tools/prepare_api2.py where necessary. Test the real bridge and regenerated assets. No hand edits to generated Java, bundles or APKs.
3. **Optional separate review:** source adjustments after clock parity is demonstrated. No remote provider implementation is included in these slices.

Focused tests should cover exact matches and variants, 2,000/2,001 ms, malformed and oversized bodies, unsupported schema, untagged translations, repeated lines, attribution, fallback on disabled sources, hit/miss expiry, 429/503 cooldown, cancellation and stale callbacks across views. Use a controllable clock and synthetic responses. Future AMLL tests must also cover duplicate IDs, incomplete candidate sets, revision ambiguity, unsafe XML, mixed timing and credit links. Run targeted Android tests first, then relevant offline suites once. For retained changes recreate API-2 assets from pinned inputs and verify SDK routes, refresh events and asset contents.

Phone acceptance remains pending. On both surfaces verify default and opt-in states, source switch and reopen, original fallback, disable during lookup, rapid A–B–A changes, teardown, offline retry, attribution, line versus word timing, signed adjustments, draft preservation and backup restore. Use controlled fixtures for throttling. Recheck tagged translation, repeated romanization, conflicting donors and duet/backing presentation when qualifying recordings are available. Visualizer remains disabled.

**Review stop:** decide whether to proceed with slice 1 only. No production, test, packaging, PLAN.md or ROADMAP_ACCEPTANCE.md edits at this checkpoint.

## Checkpoint 3A — BetterLyrics source and plugin review

**Decision:** Keep AMLL conditional. No new remote source clears the production gates. Keep slice 1 limited to existing secondary outcomes and tests. The Windows app provides useful examples of where a result can lose recording evidence or timing precision.

Reviewed the [desktop project's dev snapshot](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Enums/LyricsProvider.cs) at 8968b42 and the five [store entries](https://betterlyrics.github.io/docs/add-ons/plugins-store.html) at the revisions linked below. This is separate from the Better Lyrics web API. The [Spotify integration](https://betterlyrics.github.io/docs/player-cfg/spotify.html) uses Windows media controls for playback. That alone supplies no lyrics service. Findings are static source observations, with no plugin execution, live provider tests or claims about release binaries.

### Built-in paths

| Source | Evidence from the desktop app | Consequence for Plus |
| --- | --- | --- |
| AMLL | [Index search](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L533-L619) refreshes a [GitHub index](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Constants/AmllTTmlDB.cs) after a day, scans metadata and gives a NetEase player ID an early exit. Otherwise it keeps a higher-scoring item. [TTML header parsing](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/Ttml/TtmlParser.Head.cs#L29-L42) separately retains Spotify IDs, ISRCs and author IDs. | Parsing Spotify IDs after selection does not establish a Spotify-ID search or show all competing revisions. Retain the bounded lookup requirement. No full catalog replication. |
| QQ Music | [QQ path](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L677-L721) accepts player-family IDs or uses metadata search, then retrieves lyrics and translation. [Format mapping](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Extensions/LyricsProviderExtensions.cs) selects QRC. | A Spotify ID cannot stand in for a QQ ID. No new evidence of permission, language tags or reliable edition mapping. |
| NetEase | [NetEase path](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L723-L768) uses its own player ID or metadata search. Reads LRC, translated LRC and romanized LRC. | No YRC retrieval or parser was demonstrated in this path. Do not promise NetEase word timing. |
| Kugou | [Kugou path](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L770-L832) searches by metadata, resolves a hash, takes the first lyric candidate and parses KRC with a Chinese translation path. | A first result cannot establish uniqueness. Do not adopt this selection rule. |
| LRCLIB | [Lookup](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L621-L675) can take the first search result. | Keep Plus exact metadata and duration checks. No broad fallback search. |
| Apple Music | [Apple provider](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/Providers/AppleMusic.cs) depends on account credentials and reads TTML including syllable data. | Separate from the public availability flag. No authorization established for Plus. |
| Local | [Dispatch and file search](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L376-L532) cover embedded music metadata and local LRC, ESLRC and TTML. | Potential future user-selected file import, separate from local WAV alignment. No folder scan, import or audio work here. |

The [format switch](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/ContentParser/LyricsContentParser.cs#L46-L65) uses QRC and KRC parsers via [external dependencies](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/BetterLyrics.Core.csproj) and a [shared adapter](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/ContentParser/LyricsContentParser.QrcKrc.cs). This review covered the calls and normalized fields, not the internals of the packaged Lyricify library. The [TTML reader](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/Ttml/TtmlParser.cs#L43-L100) and [adapter](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/ContentParser/LyricsContentParser.Ttml.cs) distinguish agents, background vocals, translation and romanization. Preserve the distinction between document language and explicit auxiliary language. BetterLyrics and LibreTranslate enum values have no independent remote lyrics branch in the search switch.

### Matching, correction and cache

* [Smart search](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L68-L232) supports ordered fallback and concurrent best-score selection with thresholds. [Manual search](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L235-L281) streams completed results. [MetadataComparer](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/MetadataComparer.cs) weights title, artist and duration at 30% each and album at 10%. Duration receives full credit through one second and zero at ten seconds. A conflicting edition can still score highly. Keep hard identity gates and existing sequential opt-in behavior. Avoid parallel disclosure to multiple services.
* [Saved mappings](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/SongSearchMapService.cs) associate original title, artist and album with edited search fields. A user can pin a source or mark instrumental. For Plus, keep query hints separate from recording evidence. Any later correction must be keyed by Spotify track, source and stable provider record, with explicit confirmation and undo. A user exclusion must never become a cached provider miss. No changes to Genius, drafts or offset keys.
* [Provider dispatch](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L349-L422) can save cacheable results before checking for nonempty lyrics. [Cache storage](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsCacheService.cs) keys by song and provider with no TTL evident in that service. [Tests](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core.Tests/Implementations/LyricsCacheServiceTests.cs) cover isolation, update, clear and caller immutability. Keep Plus TTLs and cache only validated hits and confirmed misses. Recheck request ownership after parsing and before cache or UI writes. Cancellation checks after a helper returns do not demonstrate transport cancellation.

### Plugin findings

The [source interface](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Sdk/Interfaces/Plugins/ILyricsSource.cs) receives title, artist, album, duration and cancellation. [Host conversion](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Implementations/Services/LyricsSearchService/LyricsSearchService.cs#L836-L878) scores returned metadata and accepts a reference. This is a .NET interface with no independent Spotify ID or ISRC input.

* **[Musixmatch plugin](https://github.com/NimiGames68/Musixmatch-BetterLyrics/blob/500d42c5b7e453be2530a26c66058120718c7067/Plugin.cs) at 500d42c** is the store's additional lyrics source. Its token-dependent path prefers rich timing, then line timing and optionally plain text. [Missing fields](https://github.com/NimiGames68/Musixmatch-BetterLyrics/blob/500d42c5b7e453be2530a26c66058120718c7067/Plugin.cs#L75-L78) can be filled from the request, so a successful comparison may only echo the query. [Translation lookup](https://github.com/NimiGames68/Musixmatch-BetterLyrics/blob/500d42c5b7e453be2530a26c66058120718c7067/Plugin.cs#L276-L292) uses a [first-occurrence text map](https://github.com/NimiGames68/Musixmatch-BetterLyrics/blob/500d42c5b7e453be2530a26c66058120718c7067/Plugin.cs#L406-L446), losing repeated-line identity. A request URL can become the result reference. Treat request URLs as sensitive and never reuse them as links or persist them. No inference of vendor approval from the plugin license.
* **[Romaji](https://github.com/BetterLyrics/BetterLyrics.Plugins.Transliteration.Romaji/blob/4857135867aedf499d3c051c719da22db20c26bc/BetterLyrics.Plugins.Transliteration.Romaji/Plugin.cs) and [Kanji restoration](https://github.com/BetterLyrics/BetterLyrics.Plugins.PostProcessor.JapaneseKanji/blob/9e238caa4803bd1b023fd278bcf9665c13e293e2/BetterLyrics.Plugins.PostProcessor.JapaneseKanji/Plugin.cs)** transform existing text. Preserve original text for matching and user edits. Keep transliteration distinct from translation.
* **[AI translation assistant](https://github.com/pliok7485/BetterLyrics-AI-Lyrics-Translation-Assistant/blob/88779c22ca4ed17ad0856063824e031d832e574c/BetterLyrics.py)** can send lyric text to configured translation services. Existing metadata lookup consent does not cover that disclosure. Exclude it.
* **[CarpeCast](https://github.com/jayfunc/CarpeCast/blob/f94cc0860d718f4e677fd05de34328ee7fef99e4/Android/app/src/main/java/com/jayfunc/carpecast/MediaSyncService.kt)** synchronizes media sessions over the LAN. No lyrics catalog or need for a companion service.

Plus carries an MIT license. The [desktop app](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/LICENSE) is GPL-3.0 and its [TTML subtree](https://github.com/jayfunc/BetterLyrics/blob/8968b42d3ce21bdbed48bdd05063f6b859d081bb/src/BetterLyrics.DotNet/BetterLyrics.Core/Helpers/Lyrics/Ttml/LICENSE) carries a separate permissive notice. The [Musixmatch plugin](https://github.com/NimiGames68/Musixmatch-BetterLyrics/tree/500d42c5b7e453be2530a26c66058120718c7067) lists MIT. Use independent Java implementations. No source, binaries, credentials, song text or fixtures were imported. Code licenses do not settle catalog display rights.

### Design amendments and proposed regressions

1. **Slice 1:** validate response fields before any display fallback. Missing provider metadata cannot be reconstructed from the query. Test missing duration, a conflicting album with otherwise perfect metadata, and 2,001 ms drift. Preserve valid existing LRCLIB and LyricsPlus conversions. Verify empty or malformed success responses do not poison a later valid lookup.
2. **Cache and lifecycle:** test provider isolation, fresh copies on enrichment, disable between response and publication, and cancellation during parsing. No raw references in status, logs, backup or attribution. Use synthetic URLs only. Keep cross-bridge cancellation in slice 2.
3. **Conditional future adapters:** test a tied candidate list in both orders, repeated chorus lines with different translations, tagged and untagged auxiliary text under a tagged document, simultaneous backing voices and line-only input. Reject a forced match based on a query hint. Keep all controls and migrations deferred as in checkpoint 3.

**Review stop:** no new remote adapter or plugin is recommended for implementation. The next proposed change is slice 1 in WordTimedLyrics and Phase5LyricsTest only, pending review. No phone acceptance or offline build is claimed.

## Adopted Checkpoint 4 sequence

This sequence supersedes the earlier slice numbering. Review each slice separately. The revised sequence adds 4.7A, 4.7B and 4.8A.

| Slice | Scope and acceptance boundary |
| --- | --- |
| 4.1 | Classify existing secondary lookups, validate recording evidence and isolate cached successes and misses from failures. Preserve the public lookup response. |
| 4.2 | Keep the Now Playing lyrics button and Beautiful Lyrics extension on the same recording, timing and active lyric. Guard track, source and teardown lifetimes, cancel transport where supported and verify attribution on both views. |
| 4.3 | Manual comparison of available lyric versions, confidence ranking, search corrections, source pinning and reversible instrumental marking. Start with already available versions. Show source, edition, duration difference, timing precision and credits side by side or in a switchable preview. Never fetch a disabled provider. Preview must not change playback, saved choice, draft or offsets. Cancel restores the active version. Apply requires an explicit selection and revalidation of the current track. Only offer search or record pinning with verified stable identity and permitted access. Do not persist comparison text or automatically select a weak or tied candidate. |
| 4.4 | Add per-source timing deltas on top of 4.2's shared track adjustment. Verify independent reset, legacy offset preservation, backup round-trip and continuing agreement across both views. |
| 4.5 | Shared TTML, LRC and ESLRC parsing, real timing precision, vocal roles and tagged auxiliary fields. |
| 4.6 | User-selected local lyric import, recording association and removal. No automatic directory scan. |
| 4.7 | Consider AMLL first and other online providers only if rights, privacy, reliable contracts and ambiguity handling are verified. Otherwise defer. |
| 4.7A | Local plain-text YRC parsing and user-confirmed import through the existing picker. |
| 4.7B | AMLL metadata, multiple recording IDs and language-specific TTML translations per voice. |
| 4.8 | Repeated-occurrence enrichment, translation and romanization conflicts, duet and backing regression checks. |
| 4.8A | Provider health diagnostics and matching reliability review. |

Checkpoint 5 remains full relevant offline verification, including reproducible retained API-2 preparation. Checkpoint 6 remains handoff and pending phone acceptance. No device work in these slices.

### Slice 4.2 acceptance requirement — Now Playing and extension sync

The circled Now Playing button calls NowPlayingViewHook.toggleLyrics and BeautifulLyricsHook.showEmbedded. Compare that view with the API-2 Beautiful Lyrics extension. Use the extension's active version as the reference when opening the embedded view. Keep both entry points and their layouts. The target is the same lyric text, timing owner and highlighted occurrence at the same playback position. When both show available word timing, require the same active word. Respect an explicit line-only display choice.

The supplied example shows a saved −650 ms adjustment in the embedded view and LRCLIB word timing in the extension. The images do not establish equal playback positions or a measured drift. Native frame updates add LyricsOffsetStore to playback position. The inspected API-2 lookup returns lyrics and status without that saved value, and embedded LyricOffset is separate. The extension also passes a legacy lyrics.source preference that can affect fallback selection. Verify both mechanisms before attributing the discrepancy to either.

* Resolve one effective per-track source, actual fallback, timing version and recording identity for both views. Honor explicit choices from either view and existing opt-ins. Reconcile legacy defaults without overwriting settings. Do not reuse stale or disabled results. Refresh both views on selection, retry or track change.
* Use a common playback-position reference and apply the existing track adjustment once with the same sign on both views. Respect embedded timing separately. Never reset, copy into the lyric file or hard-code the example value. Propagate changes while open and on reopen. Re-anchor on pause, resume and seeks. Keep unsaved comparison previews isolated in 4.3.
* Offline tests should drive both paths at identical synthetic positions before, at and after line and word boundaries, including repeated text, positive, zero and negative adjustments, combined embedded offsets, late callbacks and rapid track changes. Verify retained API-2 source regeneration if touched.
* Future phone check, pending authorization: use the reported Happy Ending by Kelela example if available. Compare both entry points paused at identical positions and during playback, then seek, reopen and switch sources. Verify LRCLIB word timing, Original, Preferred fallback and saved adjustment persistence. Preserve the user's starting settings and drafts. Record only metadata and timing evidence.

### Slice 4.1 review evidence

WordTimedLyrics classifies single-record LRCLIB and LyricsPlus attempts internally and maps them to the existing Lookup response. Only validated conversions and HTTP 404 misses enter the bounded cache. Disabled selection still short-circuits before lookup. The endpoints expose no candidate list, so recording conflicts are mismatches and there is no new ambiguity detection. A malformed optional word file can fall back to separately valid synced LRC. No additional metadata leaves the device.

Focused offline PowerShell run from the repository root

```powershell
$env:ANDROID_HOME = (Resolve-Path scratch/android-sdk).Path
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --console=plain
```

Final JUnit XML reports 37 passed, including nine new synthetic secondary tests, zero failures, errors or skips. The first run lacked the SDK path. The next exposed a Java 21 MatchException compilation issue fixed with an explicit switch default. SDK XML version and deprecated Android API and Gradle feature warnings were observed. No live catalog queries, API-2 preparation, full suite, packaging or device checks. Stop for review before 4.2.

### Slice 4.2 review evidence — offline only

Both entry points now call WordTimedLyrics.resolve with the same original and secondary routing, cache policy, per-track choice and local alignment path. A single in-memory result can be reused across views for up to two minutes for the same track ID and matching options, with a duration conflict check. It excludes local results, failures, retryable responses and status-bearing fallbacks. Existing source keys win over legacy defaults. The extension's legacy Original hint and AI preference are learned in process when the extension looks up a track. No settings migration, new provider or draft rewrite.

The native overlay reads the API-2 playback position for the current URI, with a native fallback when unavailable. Both apply the saved track adjustment in milliseconds to the lyrics clock only. Embedded LyricOffset stays on the display copy. Taps invert the track adjustment and clamp at zero. Native vocal end boundaries are exclusive and the old extra 300 ms active interval was removed. Offset events update the extension without reloading. Both honor independent line-only display settings.

LyricsSession scopes current HTTP calls and cache publication. The SDK assigns a request ID per effect, cancels on cleanup and rejects late results. Cancellation runs independently of the normal API worker and retains up to 64 early cancellation IDs. Provider changes, opt-out and retries refresh the views. Refresh does not replace an active Split Lyrics editor. No call to cancel all client requests.

Final focused commands from the repository root

```powershell
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --test tools/test_lyrics_sync.mjs
python -m unittest discover -s tools -p test_api_advertisement.py -v
python -c "import sys,pathlib; sys.path.insert(0,'tools'); from verify_api2_assets import validate_lyrics_sdk; p=pathlib.Path('app/api2-assets/nodejs/loader'); validate_lyrics_sdk((p/'script-api.js').read_bytes(), (p/'host-runtime.js').read_bytes())"
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.NativeCreditsBridgeTest.productionDispatchCancelsActiveHttpBatchWhileSingleThreadApiExecutorIsBlocked" --console=plain
git diff --check
```

* 49 JVM tests passed (42 Phase5LyricsTest, six LyricsPhase3SettingsTest, one shared dispatch regression). Four prepared-extension Node tests and two Python tests passed. Zero failures, errors or skips. Syntax and actual generated SDK routing checks passed.
* The first preparation revealed an out-of-order retry anchor. Initial Node testing also caught embedded source maps being selected instead of executable JS, including the seek callback dependency. Both were corrected and retested. Final consecutive preparations with cached upstream JS and retained binary inputs produced identical SHA-256 hashes for the four files below.
* Gradle reported deprecated features and API usage. Compilation also reported unchecked operations in ScriptableSettingSection. Git warned of LF to CRLF normalization in NativeApiDispatch and Phase5LyricsTest. No whitespace errors.

| Generated file | SHA-256 |
| --- | --- |
| Beautiful Lyrics index.js | 3647ACBA03C9EBE051DC92DCD84E563AC5476102699CFE8C01C7FAA4C8D093BB |
| loader/script-api.js | 306C541D112D7FC928D14DC109E39DCE0D28DBE1C0DEC8DB50FB596DA301D410 |
| loader/host-runtime.js | D9B753FCB59DE60B2DB1A98C6305ADB3F8A099BC5AF0C69A5220B458F8198975 |
| SpotifyServices.java | 208F116D59872A065A2322F7D225F8228C1604B5CB9CFB6FD71C288299A83EC0 |

The Node checks use the prepared effects, timeline, view and tap callback with a simulated host. They do not run the Android renderer or native animation engine. Initial loads before the extension reports legacy options, concurrent responses, missing position or duration, and independently refreshed fallbacks remain important device checks. Follow the two-view acceptance matrix above, including the saved −650 ms example. Full clean JS compilation, module packaging and device acceptance remain pending. Stop before 4.3.

### Slice 4.3 review checkpoint — manual comparison and corrections

Both entry points use the same Android LyricsSourceDialog. Open the source chooser and tap **Compare & correct**. Switch between up to five lines per version with timing precision, timestamps where supplied, edition metadata and available source credits. Opening a preview reads existing original and enabled secondary caches and local alignment. The separate **Check enabled sources** action uses the existing exact lookups, sending title, artist, album and duration only to opted-in services as needed. Normal cache expiry, backoff and cancellation still apply. Cancel leaves the active choice intact. An explicit check can warm the normal memory cache.

LyricsVersions lists track-ID originals and saved local timing first, then validated single-record hits by absolute duration difference. Title, artist and album must match after trimming and case folding and duration must be within 2,000 ms. Ties stay separate with no automatic choice. Apply rechecks the track, dialog lifetime, enabled sources and current version. A manual LRCLIB pin can explicitly use line timing over original line timing. Ordinary preferred selection remains unchanged. No word timing is generated.

A source correction and instrumental marker use separate optional SpotifyPlus preference keys per track. Undo exposes the prior choice. A normal source choice or successful local alignment save replaces the correction and clears the marker. No existing keys need migrating. Preview text is never saved by comparison. The current contracts do not establish permitted catalog search and stable alternate recording IDs. A pin selects a source whose contents can change on refresh. No new provider was added.

Focused offline checks in PowerShell

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --console=plain
node --test tools/test_lyrics_sync.mjs
git diff --check
```

56 JVM tests passed (47 Phase5LyricsTest, 6 LyricsPhase3SettingsTest, 3 StorageBackupHelperTest) and 4 prepared API-2 host tests passed. Zero failures, errors or skips. Synthetic HTTP interceptors exercise consent, cache expiry, mismatches, rate limits and cancellation. Java reported deprecated API use in BeautifulLyricsHook, Gradle warned about Gradle 9 compatibility and Git warned about LF to CRLF conversion. No retained API-2 inputs changed in this slice. Full preparation and broader suites were not repeated.

Pending device checks include both entry points, keyboard and touch selection, cancellation during checks, track switches, rotation and dismissal, disabling a pinned source, offline fallbacks, undo after reopen, instrumental recovery and alignment draft and offset preservation. Verify timing after applying from each view. The API-2 generic retry control may still appear when marked instrumental. No phone or live service checks. Stop before Slice 4.4.

### Slice 4.4 review checkpoint — per-source timing offsets

Open the timing chip in Now Playing. Track adjustment remains the default. Check **Adjust only [source] for this song** to use the same ±50 and ±250 ms controls for the displayed timing source. Reset follows the checkbox. Track correction copy and paste still transfer only the existing track adjustment. The chip shows the combined value. The extension consumes updates live and on reopen. There is one editing surface.

WordTimedLyrics carries a timing owner through provider selection, original fallback, enrichment, shared handoff and the API-2 response. Original, LRCLIB, LyricsPlus and local alignment have independent optional integer deltas in SpotifyPlus under lyrics_source_delta_v1_<owner>_<trackId>. Missing means zero. The track key, source pin, instrumental marker, draft and cached lyrics stay untouched by source edits. No migration or new network access. Example with a −650 ms track adjustment and a +250 ms LRCLIB delta gives −400 ms for LRCLIB and −650 ms for the original with no delta.

LyricsOffsetStore clamps the combined adjustment to ±10 seconds. Both clocks add it once and subtract it for tap seeks. Embedded timing remains separate. A live event includes totals by timing owner so an in-flight lookup can use the latest value even if the two views receive different fallbacks. A provider credit or translation donor cannot select a delta.

Focused offline commands from the repository root

```powershell
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --console=plain
node --test tools/test_lyrics_sync.mjs
python -m unittest discover -s tools -p test_api_advertisement.py -v
python -c "import sys,pathlib; sys.path.insert(0,'tools'); from verify_api2_assets import validate_lyrics_sdk; p=pathlib.Path('app/api2-assets/nodejs/loader'); validate_lyrics_sdk((p/'script-api.js').read_bytes(), (p/'host-runtime.js').read_bytes())"
git diff --check
```

Two preparations from pinned inputs produced identical Beautiful Lyrics index.js SHA-256 3F5774DA17F2B9A9E14A157D022F3B7B539B1865D3F1FDA179D9F73A6A640C45. Node syntax and prepared SDK validation passed. 60 JVM tests (51 Phase5LyricsTest, 6 LyricsPhase3SettingsTest, 3 StorageBackupHelperTest), 5 Node host tests and 2 Python tests passed with no failures or skips. Resolved javac's missing MatchException for an exhaustive enum switch with a default branch. Moved the enrichment assertion to the production timing selection helper after the JVM Android clock stub threw. Java and Gradle reported deprecations. Git reported LF to CRLF warnings.

Supplemental local check in scratch/lyrics44-8b0ac34c94294d4b9972b0ce0f4772eb used javac and java with the compiled production StorageBackupHelper serializer and restore logic, test preferences and a Gson-backed JSONObject stand-in because the Android SDK supplies stubs. All three integer round trips passed (legacy without a delta, +250 and −250). Android file export/import remains pending.

Future device checks include both views before and after reopen, live nudging while paused and playing, inverse tap seeks, fallback and source switching, rapid track changes with the sheet open, independent resets, pin and draft retention and real backup restore. No phone checks, full JS rebuild, module packaging or live provider tests. Stop before Slice 4.5.

### Slice 4.5 review checkpoint — shared timed lyric parsing

TimedLyricsParser normalizes bounded TTML, LRC and ESLRC strings to the existing Line or Syllable model. Source and duration come from the caller. The active LRCLIB path now uses this parser for syncedLyrics after recording validation and the existing optional word-file attempt. LyricsPlus uses shared integer clock conversion after its existing syntax check. Both views still receive the native result. The older LyricsParser TTML entry point now delegates to the same parser and returns typed vocal objects. Its durationless signature uses a 24-hour safety ceiling and reports vocal extent only. Future recording-bound callers must pass the verified duration directly. No file selection, provider activation, new transport, preference changes or migration in this slice.

* LRC supports repeated timestamp prefixes, metadata, empty boundaries, signed embedded millisecond offsets and fractional clocks up to milliseconds. Positive LRC offset advances display by shifting lyric times earlier. Track and source adjustments stay separate. Duplicate or impossible clocks invalidate the response. Malformed timed rows now fail the whole parse instead of yielding a partial version.
* Enhanced LRC supports angle-bracket clocks and explicit ESLRC mode also accepts inline square-bracket boundaries. A missing final word boundary or mixed precision falls back to line timing for the document. The parser never subdivides a phrase into guessed words. Plain LRC leaves singer alignment unspecified so existing validated enrichment can supply it.
* TtmlLyrics accepts namespace-qualified TTML with absolute media clocks, explicitly timed paragraphs and ordered spans. It preserves overlapping paragraphs, agent identity, opposite alignment, separate x-bg voices and explicit auxiliary timing. x-translation requires a usable xml:lang on that auxiliary span. Document language is never substituted. Romanization remains independent. Repeated lines retain their own auxiliary fields.
* Input and serialized output are each capped at 256 KiB. SAX parsing caps depth at 32 and element count at 20,000. Declarations beginning with <! including DTDs, comments and CDATA, external resolution, processing instructions and XInclude are rejected. Relative timing, frames, ticks, arbitrary nested styling, competing auxiliary translations and other dialects remain unsupported. The normalized line model can retain backing metadata even where existing line renderers only show the lead.

Focused offline commands

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --console=plain
node --test tools/test_lyrics_sync.mjs
git diff --check
```

71 JVM tests passed (52 Phase5LyricsTest, 10 TimedLyricsParserTest, 6 LyricsPhase3SettingsTest, 3 StorageBackupHelperTest). All 5 prepared API-2 host regression tests passed. Zero failures, errors or skips. The host tests cover timing and lifecycle, not Android XML parsing. Synthetic tests cover the production HTTP conversion, fractional precision, offsets, duet and backing roles, repeated occurrences, timed auxiliaries, invalid clocks, cancellation, size and XML limits. Git whitespace checks passed. The initial build warned about SDK XML version 4 with version 3 tooling, deprecated Java APIs and Gradle 9 compatibility. Git warned about LF to CRLF conversion.

No retained patch input changed, so API-2 preparation and full packaging were not repeated. No live provider or phone tests. Pending device checks include Android SAX behavior, both views with line-only and fully timed content, backing and duet presentation, tagged auxiliary display, repeated occurrences, tap seeks and combined offsets after reopen. Stop before 4.6, which covers explicit local file selection, recording association and removal.

### Slice 4.6 review checkpoint — explicit local file association

Both source choosers offer **Manage lyric file…**. Choose a single local UTF-8 .lrc, .eslrc or .ttml document, compare the preview with the displayed recording, then confirm **Save and use** or **Replace and use**. Cancel keeps the existing copy. **Compare & correct** includes a saved copy and can return to the previous source. **Remove copy** leaves the original document, prior source correction, draft, WAV alignment and offsets alone.

* LyricsFilePicker uses Android's single-document picker with a local-only request and temporary content URI access. XposedLoader routes the result and activity teardown. No directory scan, persistent grant or source path storage. One worker, 15-second read timeout, cancellation and stale-result checks bound the operation. A documents provider that ignores cancellation can keep the worker busy until it returns.
* ImportedLyrics calls the Slice 4.5 parsers. Require a matching Spotify track URI, ID and known duration. Reject conflicting supported LRC title, artist, album, length and Spotify ID tags and TTML metadata with a conflicting spotifyId. Metadata can be absent or incomplete. The user must confirm the edition. Recheck track identity, metadata, duration, active view, draft and previous copy before replacement. Reopen requires the same ID and duration within 2 seconds. Unavailable imports give a distinct status.
* One normalized copy per track, with a configurable total storage limit and 256 KiB per file. No automatic eviction. The private SpotifyPlusImportedLyrics preference store is excluded from Plus backups. The active-selection flag and imported timing delta follow the existing settings backup contract. Restore without a copy requires reimport or a source change. No migration. This exclusion covers Plus exports, with no claim about OS-level backup.
* WordTimedLyrics resolves the selected file before any lyric provider calls and skips the cross-view response cache. The two views apply the shared track adjustment plus the independent imported delta. Native and retained API-2 paths suppress remote translation and audio alignment for these files. Explicitly tagged translations remain available. Imported lines are excluded from native Split Lyrics authoring. No new provider, account data or audio operation.

Focused PowerShell commands from the repository root

```powershell
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
Get-FileHash app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
node --test tools/test_lyrics_sync.mjs
python -m unittest discover -s tools -p test_api_advertisement.py -v
python -c "import sys,pathlib; sys.path.insert(0,'tools'); from verify_api2_assets import validate_lyrics_sdk; p=pathlib.Path('app/api2-assets/nodejs/loader'); validate_lyrics_sdk((p/'script-api.js').read_bytes(), (p/'host-runtime.js').read_bytes())"
git diff --check
```

Both pinned preparation runs produced Beautiful Lyrics SHA-256 1696351C0CB439BE2953DFB165488FE6285614D0FBA6755DD16CEDB93F3BC01A. Syntax, prepared SDK validation and whitespace checks passed. JVM results were 8 ImportedLyricsTest, 52 Phase5LyricsTest, 10 TimedLyricsParserTest, 6 LyricsPhase3SettingsTest and 3 StorageBackupHelperTest. All 79 JVM, 6 prepared host and 2 Python tests passed, zero failures or skips. Java and Gradle reported deprecated APIs/features. Git reported LF to CRLF conversion warnings. No full JS rebuild, broad suites, handset packaging, live provider calls or phone tests.

Device acceptance remains pending. Check both entry points with each format, picker cancel and rotation, missing permission and slow provider, incorrect edition, track switch during selection and review, offline reopen, replacement, undo and removal, prior pin and offsets, draft protection, tagged translations and backup restore without a copy. Stop before Slice 4.7.

### Slice 4.6 follow-up — configurable import storage

Choose **Lyrics source → Manage lyric file → Storage limit** from either view. The old 24-track cap is removed. Set a whole number from 1 to 32 MiB in the shared SpotifyPlus preference lyrics_import_limit_mib_v1. The default is now 32 MiB. Existing explicit limits, including 8 MiB, are preserved. The range keeps the single preference store bounded. Usage counts normalized UTF-8 lyric bytes across all tracks, excluding Android storage overhead. The private store counts old copies on first use and updates its byte total alongside saves and removals. A lower limit never deletes files. At or above the limit, replacements may keep or reduce usage. The per-file size and single-copy rules are unchanged.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
git diff --check
```

The focused import run passed 11 tests. The final JVM run passed 82 tests including those 11, with zero failures or skips. Covered multibyte text, crossing 24 tracks, exact fit, one-byte overage, increasing and lowering limits, replacements and removal. Existing Java, Gradle and Git line-ending warnings remain. No API-2 changes or phone testing in this follow-up. Check the storage dialog and persistence on device later. Slice 4.7 remains pending.

### Slice 4.7 review checkpoint — online provider decision

**Defer all new online providers.** The review required verified lyric and translation display rights, acceptable data handling, a supported contract and conservative recording identity together. No additional route satisfied all four. This is a documentation review, with no requests for live lyrics, user data or keys. The earlier candidate matrix still applies with the following clarifications.

* **AMLL.** The [native API](https://amll.dev/reference/http-api/native) accepts Spotify IDs and returns one SongItem. Platform-based selection can choose the newest match. The list filter checks for the presence of an ID type and does not document a complete exact-ID candidate list. The [repository](https://github.com/amll-dev/amll-ttml-db) describes historical indexes and limits its general timing quality assurance to NetEase IDs. It explicitly places contributor-authored portions under CC0 and leaves external material subject to its providers' terms. A [CC0 dedication](https://creativecommons.org/publicdomain/zero/1.0/) does not settle third-party rights. The [anonymous endpoint, rate limits and cache recommendations](https://amll.dev/reference/http-api/overview) are usable technical evidence. Reconsider with documented display, attribution and retention permissions plus a bounded way to verify recording and revision conflicts. Keep the local TTML parser independent.
* **QQ Music and Kugou.** The [Tencent IoT integration](https://cloud.tencent.com.cn/document/product/1081/67456) describes an authorized account context. [Kugou's SDK disclosure](https://open.kugou.com/docs/mini-player/player_sdk_compliance.html) requires device identification and playback information. Neither established a suitable standalone lyrics-only route for Plus. **NetEase** remains research-only. First-party terms could not be retrieved here, and the [archived unofficial service](https://github.com/Binaryify/NeteaseCloudMusicApi) supplies no grant.
* **Musixmatch and LyricFind.** The [SDK](https://github.com/musixmatch/musixmatch-sdk) and [display product](https://www.lyricfind.com/products/lyric-display) are leads for authorized partnerships. No project-specific agreement, quota, tracking, credential or cache terms were verified. The Musixmatch developer site was inaccessible during this check.
* **PaxSenix, BiniLyrics and Better Lyrics.** [Lyrically](https://lyrics.paxsenix.org/) describes restricted client access and request activity. [Binimum](https://www.binimum.org/) identifies lrc.red as BiniLyrics' successor. [Better Lyrics](https://github.com/better-lyrics/api) uses lrc.red and contributes fetched material back by ISRC. [Fresh access](https://docs.betterlyrics.org/docs/authentication) can require an unavailable key. Upstream rights and competing editions remain unresolved. Keep the existing opt-in LyricsPlus host unchanged.
* **Megalobiz** was inaccessible and no supported API was verified. No scraping. **Spotify_lyric** remains a design reference for earlier slices. **SimpMusic**, lyrics.ovh, Open Lyrics Database and MusicKit retain the identity, terms or timing limitations in the earlier matrix. No new endpoints, dormant adapters or preference switches.

ImportedLyrics now defaults missing or invalid settings to 32 MiB. The 1–32 MiB range, 256 KiB per-file limit, private copies and explicit user choices remain unchanged. The regression test checks the same import with 8 MiB already occupied under both the new default and an explicit 8 MiB limit.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
node --test tools/test_lyrics_sync.mjs
git diff --check
```

12 focused import tests passed. The expanded run passed 83 JVM tests including those 12 (52 Phase5LyricsTest, 10 TimedLyricsParserTest, 6 LyricsPhase3SettingsTest and 3 StorageBackupHelperTest in addition). All 6 prepared host tests passed. Zero failures or skips. Gradle deprecation and Git line-ending warnings remain. Retained inputs were unchanged, so preparation and packaging were not repeated. No phone testing. Device checks still include fresh default versus a saved limit, reopen, both views and memory behavior with larger collections. Stop before Slice 4.8.

### Slice 4.7 follow-up — Revera, Spotishit and suggested sources

Source review only. No provider calls, catalog sync, imported code, new settings or change to the Slice 4.7 decision. The linked applications provide implementation examples. Their software licenses and working requests do not establish authorization to display third-party lyrics in Plus.

* [Revera YRC reader](https://github.com/caruno-git/Revera/blob/71cd8085c71ed5bd40aed14153db52e54e930862/base/app/src/main/java/com/music/spotui/data/api/LyricsApi.kt#L748-L760) and [Spotishit YRC reader](https://github.com/obeliskbots/spotishit/blob/11b2988328553c35a8a3d6ef3a059242b57f883d/android/app/src/main/java/com/music/spotui/stream/LyricsMoreSources.java#L340-L396) both treat word starts as absolute milliseconds. [The MFC documentation behind the supplied site](https://github.com/MFC-Creations/NeteaseCloudMusicApi/blob/main/public/docs/home.md#L1472-L1532) separates line and word responses. The [older gist](https://gist.github.com/sergiochen/a087e16684dcd74a7e46da44c504bd12) handles bilingual LRC. The [yesw6a module](https://github.com/yesw6a/netease-cloud-music-api/blob/3e6afda6980fa7a6fdb156300806f450cc4ab174/module/lyric.js) and [MFC word module](https://github.com/MFC-Creations/NeteaseCloudMusicApi/blob/main/module/lyric_new.js) use different versions and request shapes. These do not verify the proposed public NetEase call, authorization, quota or caching rules. Consider a separate local-only plain YRC import review with nonzero line starts, strict bounds, Unicode spacing and no invented timing. No YRC support added here.
* [Revera extras](https://github.com/caruno-git/Revera/blob/71cd8085c71ed5bd40aed14153db52e54e930862/base/app/src/main/java/com/music/spotui/data/api/LyricsExtras.kt#L36-L99) checks bracketed text against backing vocals and applies coverage checks. Its occurrence pairing can reuse the final donor when repeats are unequal. Retain Plus's one-to-one and ambiguity checks. [Spotishit matching](https://github.com/obeliskbots/spotishit/blob/11b2988328553c35a8a3d6ef3a059242b57f883d/android/app/src/main/java/com/music/spotui/stream/LyricsMoreSources.java#L316-L359) selects a nearest duration and attaches translations by time. Neither a minimum duration gap nor a close timestamp establishes a unique match or translation language. Suggested synthetic checks for 4.8 include a skipped chorus, tied matches, conflicting parenthesized vocals and untagged translations.
* [AMLL's repository](https://github.com/amll-dev/amll-ttml-db) documents platform folders and raw GitHub paths. [Spotishit's adapter](https://github.com/obeliskbots/spotishit/blob/11b2988328553c35a8a3d6ef3a059242b57f883d/android/app/src/main/java/com/music/spotui/stream/LyricsProviders.java#L391-L397) accepts missing Spotify tags. For automatic lookup require positive ID membership plus recording evidence. The [AMLL format](https://github.com/amll-dev/amll-ttml-db/blob/main/instructions/ttml-specification-en.md#L73-L104) allows repeated ID tags. Plus currently rejects any differing Spotify ID during manual import, even if another matches. Review set membership separately before relaxing it. ISRC and NetEase IDs have no independently verified counterparts here. Do not infer a mapping. The [auxiliary examples](https://github.com/amll-dev/amll-ttml-db/blob/main/instructions/ttml-specification-en.md#L331-L361) allow multiple languages per voice. Plus currently rejects duplicate translation fields. Consider retaining language alternatives by voice and occurrence with explicit target selection. Existing bounded namespace-aware SAX parsing can support this work.
* [Spotishit's Kugou path](https://github.com/obeliskbots/spotishit/blob/11b2988328553c35a8a3d6ef3a059242b57f883d/android/app/src/main/java/com/music/spotui/stream/LyricsMoreSources.java#L249-L301) checks for line timing. It gives no assurance of KRC access. The suggested URLs lack unambiguous hosts and paths. The [official SDK disclosure](https://open.kugou.com/docs/mini-player/player_sdk_compliance.html) still describes device and playback data. No device substitutes, protected payload decoding, reporting calls or HTTP fallback. Cookie isolation and minimizing metadata remain sound constraints for any separately authorized integration.

Only this research note changed in the follow-up. Reviewed the local parser, import checks and enrichment call paths. No runtime tests or phone checks. Slice 4.8 awaits review.

## Slices 4.7A and 4.7B — offline review

**4.7A.** The existing picker accepts plain UTF-8 `.yrc` files under the same 256 KiB input and normalized-output limits. Absolute millisecond word starts and durations must fit the supplied row interval. Whitespace tokens separate words. JSON credit records do not become vocals and are discarded, so use files whose attribution requirements permit this. An embedded offset follows the LRC sign and bounds, independently of track and source adjustments. No NetEase connection, compressed formats or synthetic timing.

**4.7B.** The TTML reader checks up to 128 recognized ID tags. If Spotify IDs are supplied, the exact current ID must occur in the set. Missing IDs still require manual confirmation, as do matches. ISRC and NetEase IDs are syntax checks only and are discarded. Files with invalid recognized IDs fail closed. The reader accepts up to 16 distinct explicitly tagged inline translations per voice and occurrence. Duplicate tags fail. The original single-language storage shape still works. Multiple alternatives stay in the private copy. Both views select on a fresh read before offsets or line conversion. Matching ignores case and treats underscores as hyphens. A different region or a missing target yields no substitute, including for single translations. Current target controls only support language and optional region. This does not add support for separate header translation tracks.

The extension passes its target to the local bridge and refreshes an active imported recording on target change. The native view uses its configured target at resolution. Keep the same language in both views when comparing. No preference migration, library scan, new online provider, alignment or translation upload. The 32 MiB default, manual replacement, deletion, corrections and offset ownership remain in place.

Focused PowerShell checks from the repository root used synthetic data. The two parser and import suites passed 25 tests after 4.7A and 28 after 4.7B. The final run below includes those suites. It passed 89 JVM, 7 Node and 2 Python tests with zero failures or skips. SDK validation and syntax checks passed. Cached preparation ran twice and reproduced Beautiful Lyrics SHA-256 `7A054399A5E550A4E990CCBDD945BFB4E6563E82B355D172F5D643CEA599C5B4`. Existing Java and Gradle deprecation warnings remain.

```powershell
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
$file='app/api2-assets/api2-extensions/beautiful-lyrics/index.js'; $before=(Get-FileHash $file).Hash; python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build; if ($LASTEXITCODE) {exit $LASTEXITCODE};$after=(Get-FileHash $file).Hash; "$before $after"; if ($before -ne $after) {throw "asset mismatch"};node --check $file
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.LyricsPhase3SettingsTest" --tests "com.lenerd46.spotifyplus.api2.StorageBackupHelperTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
node --test tools/test_lyrics_sync.mjs
python -m unittest discover -s tools -p test_api_advertisement.py -v
python -c "import sys,pathlib; sys.path.insert(0,'tools'); from verify_api2_assets import validate_lyrics_sdk; p=pathlib.Path('app/api2-assets/nodejs/loader'); validate_lyrics_sdk((p/'script-api.js').read_bytes(), (p/'host-runtime.js').read_bytes())"
git diff --check
```

Phone checks remain pending. Verify picker visibility, preview and replacement cancellation, YRC whitespace and seek boundaries with both offsets, TTML ID mismatch rejection, lead and backing translations across language switches, missing languages, line-only mode, both entry points, rapid track changes, teardown, reopen and deletion. Check that no imported text reaches external services. Stop before 4.8. Next review repeated occurrences and vocal enrichment with synthetic fixtures.

## Slice 4.8 — occurrence and vocal enrichment review

Offline implementation complete for review. Both enrichment directions in WordTimedLyrics use the same normalized text and start-time index after embedded offset reconciliation. A pair must be unique in both directions within 500 ms inclusive. Simultaneous duplicates and competing neighbors are ambiguous. The one-third coverage rule still uses the larger set. Neither order nor proximity alone breaks ties.

Existing translation and reading fields take priority separately, including timed and word-level values. Never combine a provider's text with another provider's timed annotation or language. Reject conflicting group and lead fields and translations without a valid explicit tag. Preserve the timing owner and original credit. Skip another donor when its credit would displace an existing one.

Keep explicit duet sides and existing backing. Only add a missing, validated timed backing set to a lead group. Check ordered tokens, track bounds, overlap with both occurrences and duplication of the lead or a parenthesized phrase. Do not infer backing from punctuation. With no lead end, accept starts at most 500 ms after its start. These conservative checks can omit legitimate delayed responses, overlapping tokens or unison parts. No new timing, provider requests, cache or settings changes.

Three synthetic regressions initially failed out of 69 tests. Fixes covered conflicting annotations, translation relabeling and backing duplication. The final focused run passed 60 Phase5LyricsTest, 13 TimedLyricsParserTest, 15 ImportedLyricsTest and 7 Node tests with no failures or skips. Existing Java API and Gradle deprecation warnings remain. No retained API-2 or extension changes, so no new preparation or packaging run.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --console=plain
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
node --test tools/test_lyrics_sync.mjs
git diff --check
```

Phone acceptance pending. Compare both views on skipped and repeated choruses, conflicting language and reading fields, alternating singers and overlapping backing. Verify credits, line-only display, seeking, offsets and correction persistence after switching sources and reopening. Stopped before 4.8A provider health diagnostics and matching reliability review.

## Slice 4.8A — provider health and matching reliability

Offline implementation ready for review. Both entry points use the native Lyrics source → Compare & correct sheet. Opening it or completing the existing explicit check refreshes a snapshot. Each provider shows its last completed network outcome for **any track** in the current process. The current track's cached version or cached secondary miss is labelled separately. Disabled secondary sources show Off. The secondary backoff estimate is rounded up in seconds at refresh time. It does not count down while the sheet stays open.

The diagnostic state holds one outcome per provider. No history, track identifiers, lyric text, URLs, exception strings, analytics, background probes or preference changes. The existing recording details and lyric previews remain separate. Cache hits, active cooldowns, missing input and cancelled requests do not replace the last network result. Original fallback and retry behavior, provider order, opt-ins, corrections, offsets and secondary cache lifetimes are unchanged.

Recording review retained title, artist and album comparisons including version text, and a maximum two-second duration difference. Reject control characters in secondary identity fields before transport or on receipt. Strict JSON reads reject duplicate top-level and LyricsPlus metadata keys, trailing data and excessive nesting. Neither secondary endpoint is treated as a search service. Arrays never yield a selectable version. For diagnostic purposes only, inspect at most 16 entries and distinguish multiple otherwise valid matches with different durations from malformed or unproven alternatives. Differences in lyric text alone do not establish separate recordings. A single answer cannot rule out a different edition with identical metadata. No additional searches or automatic corrections.

The first focused build hit a Java 21 compiler reference to MatchException unavailable on the Android classpath. An explicit switch default fixed it. The provider suite passed 63 tests, then 64 after an additional Original classification test. Final focused results were 64 Phase5LyricsTest, 13 TimedLyricsParserTest, 15 ImportedLyricsTest and 7 Node tests, 99 total with zero failures or skips. Synthetic HTTP tests use interceptors or loopback. Existing Java API and Gradle deprecation warnings and Git line-ending notices remain.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --console=plain
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
node --test tools/test_lyrics_sync.mjs
git diff --check
```

No API-2 preparation or broader suites in this slice. No retained patch inputs changed. No live provider calls or phone checks. Later device checks should compare both entry points with disabled sources, cache hit and miss, a fallback after failure, retry after a naturally observed cooldown, manual correction, rapid track switches and closing the sheet mid-check. Verify snapshot wording, no extra requests on open and preservation of timing adjustments. Stop before Checkpoint 5, the combined offline verification pass.

## Checkpoint 5 — combined offline verification

**Passed for the uncommitted worktree based on 7626040.** This checkpoint covers the Plus debug module only. No live provider calls, ADB, installation, Spotify or LSPatch packaging, device acceptance or release build. Checkpoint 6 remains pending.

| Final check | Passed |
| --- | ---: |
| Android debug JVM, 34 suites including the 64 Phase5LyricsTest cases | 277 |
| Local extensions, typecheck and build also passed | 294 |
| Local host preflight and storage probe | 26 + 4 |
| Marketplace, runtime, UI, native extension and Settings | 44 + 107 + 32 + 7 + 6 |
| Beautiful Lyrics synchronization in the prepared bundle | 7 |
| Python API-2, retained inputs, patches and module verifier tests | 46 |

850 passing test executions across these gates, zero final failures or skips. Counts exclude retries. The existing C++ NAPI_VERSION redefinition and Gradle 9 deprecation warnings remain. Git reported LF/CRLF conversion notices.

**Issue and fix.** On Windows the copied SDK fallback left host tests looking for a sibling runtime in node_modules. Six host files failed to load. Supplying only the SDK source path left four unresolved. Preparation now uses a Windows directory junction for the local suite and a directory symlink elsewhere. A temporary-directory test checks repeated linking and target preservation. All 26 host cases passed without path overrides after preparation. The initial scratch build needed build-versions.json and Git directory isolation. Without the latter, git apply in the nested copy skipped the Phase 1 SDK patch and Marketplace reported a missing hostVersion. Running with the scratch parent as GIT_CEILING_DIRECTORIES restored the retained patch. No Marketplace source change was necessary.

**Reproduction.** The isolated build started without app/api2-assets or app/api2-generated. It used copies of the cached upstream source, .api2-cache, tools, build-versions.json and extensions/local-suite, with local suite dependencies and outputs rebuilt. The offline full build ran the retained JS build and tests. Two checkout passes regenerated assets and Java from retained inputs with JS compilation skipped. All three manifests matched. Windows link handling was corrected in the checkout passes. No claim of a fresh upstream download or byte-identical signed APK.

```powershell
$env:npm_config_offline='true'
$env:npm_config_audit='false'
$env:npm_config_fund='false'
# From the isolated root, outside Git discovery
$env:GIT_CEILING_DIRECTORIES=(Get-Item .).Parent.FullName
npm.cmd ci --prefix extensions/local-suite --offline --ignore-scripts
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip
npm.cmd --prefix app/api2-source/scripts/settings test

# From the checkout in a separate PowerShell session with npm offline
npm.cmd --prefix extensions/local-suite run check
python -m unittest discover -s tools -p test_api_advertisement.py -v
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
# Record the first checkout manifest, repeat preparation and compare manifests
python tools/prepare_api2.py --binary-inputs .api2-cache/runtime-inputs/runtime-inputs.zip --no-js-build
npm.cmd --prefix extensions/local-suite run preflight
npm.cmd --prefix extensions/local-suite run check:storage-probe
node --check app/api2-assets/api2-extensions/beautiful-lyrics/index.js
node --test tools/test_lyrics_sync.mjs
$env:PYTHONPATH=(Resolve-Path tools).Path
python -m unittest -v test_api_advertisement test_api2_dependencies test_api2_storage test_runtime_inputs test_upstream_reapply test_wave2_assets test_wave3_assets test_verify_module_apk test_variant_addon
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleDebug --console=plain
$apk='app/build/outputs/apk/debug/app-debug.apk'
python tools/verify_module_apk.py $apk
python tools/verify_api2_assets.py $apk
python tools/verify_variant_addon.py $apk --variant debug
git diff --check
```

Each manifest maps repository-relative POSIX filenames under app/api2-assets (267 files) and app/api2-generated/java (118 files) to lowercase SHA-256. Serialize with Python `json.dumps(files, sort_keys=True, indent=2).encode()` without trailing newline. The combined SHA-256 was `804dfed6ade5aa6a21ab1f58365721ebafdf064cfd3ebe5834de2ee7a0bf4b76`. Beautiful Lyrics index.js remained `7a054399a5e550a4e990ccbdd945bfb4e6563e82b355d172f5d643cea599c5b4`.

The arm64 debug module passed verification with 21 DEX files, 35,134 classes, two Xposed entry points, seven nested Beautiful Lyrics DEX files and a matching debug native add-on. Direct ZIP comparison initially flagged three path differences. The SDK template .gitattributes and .gitignore are absent and the compressed gadget is packaged as its decompressed .so. Comparing the remaining 265 payloads with that transformation found no byte differences. Checked the packaged lyric SDK routes and translationTarget in the SDK and extension. APK SHA-256 was `1721c95f0923cc7a68baca138de0af80d86478f798df1c9af849db7e7405381a`.

## Checkpoint 6A — Musixmatch and LyricFind feasibility

**Decision for review.** Pursue Musixmatch first if the project can obtain suitable access. Its current catalog documentation supports a Spotify-ID-first design. Keep LyricFind as a partner inquiry. Reject both unofficial access mechanisms. Neither provider is approved for implementation. No new route, key, setting, dependency or test fixture was added.

This review supersedes the earlier uncertainty about whether Musixmatch documents RichSync and Spotify ID lookup. It does not establish Plus account entitlements, live accuracy or coverage. Evidence is limited to public documentation, source inspection at the revisions linked below and the local Plus code. No third-party package was run, no lyric or translation request was made and no user identifiers were submitted.

### Musixmatch evidence

* **Access.** The [Strvm client](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/src/musicxmatch_api/main.py#L110-L206) exposes metadata, lyrics, translation and RichSync calls. Its [README](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/README.md) describes shared access and the implementation depends on web-client internals. It returns JSON without validating recording identity, rights or timing. The [package classifier](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/setup.py) concerns software. Reject this access path even for an opt-in feature. The [API terms](https://www.musixmatch.com/apiterms/) §§1–2 require the project's own current confidential credential and prohibit the proposed reverse-engineered acquisition. The default grant is conditional and noncommercial unless otherwise agreed. Verify third-party permissions and use inside a distributed Spotify companion.
* **Contract.** The [older SDK schema](https://github.com/musixmatch/musixmatch-sdk/blob/92ec683f400362f1260e1fce72251b8ca9a61a5d/swagger/swagger.json) is incomplete for this decision. The [developer collection](https://www.postman.com/musixmatch-dev/musixmatch-apis/collection/pqm8o6w/lyrics-api) documents a query API key. The [current track reference](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-get) accepts a Spotify ID or ISRC and describes recording metadata, provider IDs, restrictions and availability flags. [Subtitle](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-subtitle-get) and [RichSync](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-richsync-get) parameter lists include Spotify IDs, but their introductory identifier lists are narrower. Resolve metadata first, then use the validated provider track ID. Avoid relying on direct Spotify-ID support on every route. A common track grouping is insufficient to identify an edition.
* **Precision.** The subtitle endpoint documents duration and tolerance in seconds. RichSync documents fine-grained positioning and concurrent voices. Its example embeds JSON in a string with line bounds `ts` and `te`, text `x` and `l` entries containing `c` and `o`. This is schema evidence only. Confirm offset units, origin, end semantics, whitespace, concurrent voice identifiers and language fields with a sanctioned sample before writing a parser. The example schema even spells one language key `richssync_language`. Character fragments do not establish syllable boundaries or backing roles.
* **Translation.** [Translated subtitles](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-subtitle-translation-get) return paired original and translated lines of equal count. The request requires an ISO 639-1 target and offers a completeness filter. [Translated lyrics](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-lyrics-translation-get) are a separate product surface. An explicitly returned target and a complete aligned pair can support repeated lines. A requested language, original-language field or translation percentage alone cannot.
* **Display and tracking.** The [checklist](https://docs.musixmatch.com/checklist), [integration guidance](https://docs.musixmatch.com/implementation-guidelines) and [view reporting rules](https://docs.musixmatch.com/lyrics-views-tracking) require visible rights information, approved linked branding and usage tracking. The checklist points to [track.lyrics.get](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-lyrics-get) for the backlink. Verify how timed and translation responses provide all required fields without fetching unnecessary content. The documented pixel alternative can disclose IP, client headers and a view identifier. Do not execute scripts or load unapproved tracking URLs. Verify an authorized HTTPS-only native reporting method and whether previews, redisplays, cached views and switching views count separately.
* **Restrictions and retention.** [Self-service restrictions](https://docs.musixmatch.com/content-restrictions) can apply despite a successful transport response. Do not show restricted text or treat it as a miss. Actual plan, territories, commercial status, request allowance, endpoint access and offline retention remain unconfirmed. The pricing link from [Getting started](https://docs.musixmatch.com/getting-started) returned 404 during review. Terms §7.2 require deletion and written confirmation on termination. No project-specific cache lifetime was verified. Confidence is high in documented route availability and low in current deployment readiness.

### LyricFind evidence

* **Products.** LyricFind advertises [static, line and word display](https://www.lyricfind.com/products/lyric-display), [search](https://www.lyricfind.com/products/lyric-search) and [translations](https://www.lyricfind.com/products/translations). The [website terms](https://www.lyricfind.com/terms-and-conditions) concern the public site and restrict reproduction. The [privacy notice](https://www.lyricfind.com/privacy-policy) describes IP and tracking data. Neither establishes a partner API grant for Plus. Obtain the actual licensed schema, authentication model, authorized territories, reporting, credits, quota, cache, purge and support terms.
* **Observed client.** The [lleans scraper](https://github.com/lleans/lyricfind-scrapper/blob/2fd59c3cf8a6ff55764ec82a95cefe76b06bb3ac/LyricsFindScrapper/main.py#L60-L192) uses a site session and cookie-derived state. Search sends query text and territory. Metadata and translation use a catalog identifier, with a target language for translation. Main text is extracted from embedded page data identified by a song slug. The [parameter definitions](https://github.com/lleans/lyricfind-scrapper/blob/2fd59c3cf8a6ff55764ec82a95cefe76b06bb3ac/LyricsFindScrapper/const.py) and [location helper](https://github.com/lleans/lyricfind-scrapper/blob/2fd59c3cf8a6ff55764ec82a95cefe76b06bb3ac/LyricsFindScrapper/utils.py) show a separate IP geolocation service when territory is missing. This would add a third-party disclosure. Reject scraping, cookie reuse, geolocation calls and guessed territories. A client result limit is not a provider quota.
* **Recording and timing.** The [model](https://github.com/lleans/lyricfind-scrapper/blob/2fd59c3cf8a6ff55764ec82a95cefe76b06bb3ac/LyricsFindScrapper/model.py) has catalog IDs, title, artists, album, an ISRC list, viewability, instrumental and timing flags. There is no independent recording duration or Spotify ID in the modeled track fields. A translation row's duration is not the recording duration. Main song data exposes text, writer and copyright. The translation model includes line timestamps and duration strings. No demonstrated main-track word payload, reliable translated-language echo, duet or backing mapping. Search score and LRC flags cannot fill these gaps. The [repository license](https://github.com/lleans/lyricfind-scrapper/blob/2fd59c3cf8a6ff55764ec82a95cefe76b06bb3ac/LICENSE) applies to its code. Confidence is high in the marketed features, low in a directly usable contract.

### Conditional design for review

| Boundary | Proposed behavior if access is approved |
| --- | --- |
| Consent and transport | Separate default-off opt-in per provider, with destination, fields, reporting and deletion explained. No background search. Musixmatch would receive a Spotify track ID for metadata, then a provider track ID, optional duration and tolerance, and a language only for requested translation. No Spotify token, cookie, library, lyrics upload, device ID or audio. LyricFind payload remains undecided pending its partner contract. |
| Credential boundary | No shared credential in the module, extension, backup, logs or URLs exposed to the UI. A provider-approved credential service would be a separate architecture and privacy decision. Require a retention policy, quota enforcement and redacted request handling there. A relay alone grants no display rights. |
| Identity | `SpotifyTrack` and the API-2 request carry no independently verified ISRC. Never promote an imported TTML hint or a provider's own returned ISRC to independent proof. Require the current Spotify ID to agree with the resolved Musixmatch record, title, artist and edition-sensitive album to agree, and verified duration within 2,000 ms. Missing proof fails closed. Reject multiple plausible editions. No automatic text search or first-result fallback. |
| Provider integration | Keep `WordTimedLyrics.resolve` and `LyricsSession` as the shared selection and cancellation boundary. Give licensed routes their own policy and transport adapter. The existing two-provider `SecondaryLookup` cache and URL builder cannot be reused unchanged. Preserve Original first, current opt-ins, stored corrections and timing ownership. Add an independent timing owner only if a new source is approved. |
| Rights before rendering | Extend the result contract beyond `Attempt` and `Resolved` to carry verified identity, timing precision, territory eligibility, credits, approved backlink, expiry and an opaque reporting handle. Keep raw reporting URLs out of the extension and health snapshot. Check rights before preview, both displays, enrichment and redisplay. Suppress any surface that cannot meet the terms. No sharing, export, remote translation, edits or mixing with another provider unless explicitly permitted. |
| Timing and languages | Bound and validate both outer JSON and nested timed content. Convert documented time units once. Reject invalid ranges, out-of-order spans within a voice and text mismatches. Use independent explicit voices only. Retain line timing when finer data is absent. For translated subtitles validate original and translated counts, returned target, matching timestamps where supplied and occurrence order within the same response. Never reuse the last chorus or infer a region. For separately licensed enrichment retain mutual uniqueness within 500 ms and one-third coverage. |
| Failures and lifecycle | Validate HTTP and provider body status separately. Distinguish genuine absence, access denial, territorial restriction, quota or cooldown, temporary failure, unsupported schema, invalid content, mismatch and ambiguity. Never cache a denial as absence. Cancel all stages on track/source change or teardown. Recheck identity and permission before publication. Never count a speculative fetch as a view. |
| Storage | Default to no persistent content, no generic ten-minute hit cache, no cross-view handoff and no backup until rights cover each. Clear protected data and pending work on disablement, expiry or revocation. Do not remove unrelated offsets, pins, drafts, imports or existing caches. If offline display or reporting cannot comply, withhold that provider's content. |

**Future synthetic checks, not run in 6A.** Test exact and conflicting IDs, absent proof, live and remastered variants, ±2,000 and ±2,001 ms, competing editions, restricted HTTP 200, body errors, quota recovery, oversized nested data, fractional clocks, Unicode fragments, simultaneous voices, incomplete or untagged translations and unequal repeated choruses. Exercise preview cancellation, stale callbacks between metadata and content, both entry points, approved credit links, blocked links, reporting on actual display, revoked access, deletion, backup exclusion and credential redaction. Retain existing provider and offset regression tests.

**Review boundary.** Request the plan's allowed methods, approved use on both Plus surfaces, authenticated redacted schemas, rights and tracking rules, and data retention requirements before considering a prototype. No outreach, implementation, phone testing or change to Checkpoint 5 acceptance evidence.

## Checkpoint 6B — authorized Musixmatch access and costs

**22 December 2026 · research and design only.** Ask which plan permits Plus before selecting a tier. Grow is the first reported option for line synchronization. No verified price buys all required features. The [6A design](#conditional-design-for-review) remains conditional. Keep both views on existing providers and local files until permission, service limits and privacy requirements are resolved.

### Access options and evidence

* **Individual developer or partner.** Musixmatch's [onboarding guide](https://docs.musixmatch.com/getting-started) offers plan registration or a custom enquiry and describes possible implementation review. The [legacy login](https://developer.musixmatch.com/login) points new users toward the Pro Console. The [business enquiry](https://about.musixmatch.com/business/lets-talk) was reachable. The guide also lists sales@musixmatch.com. Ask for Lyrics Catalog display access, not an artist distribution subscription. No contact, registration, purchase or authenticated call occurred.
* **Catalog API.** [API methods](https://docs.musixmatch.com/api-methods) and the [developer collection](https://www.postman.com/musixmatch-dev/musixmatch-apis/collection/pqm8o6w/lyrics-api) describe an API key in the query. [Enterprise authentication](https://docs.musixmatch.com/enterprises/authentication) describes OAuth grants for other workflows. Do not assume they cover read-only lyric display or confer caching rights. Bulk feed delivery is outside scope.
* **Strvm fallback reviewed.** The [wrapper at 83144cd](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/src/musicxmatch_api/main.py) remains useful for comparing field names. Its [shared-access claim](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/README.md) does not confer a subscription or project credential. The [API terms](https://about.musixmatch.com/apiterms) §§2.1.3, 2.1.8 and 2.2.4 require an issued confidential key and exclude this acquisition method. Do not use the wrapper as a runtime dependency or a fallback after denial or quota exhaustion.

### Indicative costs and quotas

The [official price link](https://www.musixmatch.com/pro/api/pricing) returned HTTP 404 in this environment, including via the business pricing redirect. The numbers below are **budget estimates only**. [cors.dev's October 2026 comparison](https://cors.dev/guides/free-lyrics-api) reports the daily caps. [Softwr's review](https://www.softwr.com/software/musixmatch) also reports the monthly prices, synchronization threshold and caching distinction. Neither is a vendor quote. No active free catalog tier, trial allowance, published burst rate or overage schedule was verified.

| Reported tier | USD per month | Total requests/day | Lyrics requests/day | Reported coverage |
| --- | ---: | ---: | ---: | --- |
| Basic | $49 | 5,000 | 500 | Static lyrics only, no lyric caching |
| Grow | $199 | 20,000 | 2,000 | Timed lyrics, no lyric caching |
| Scale | $499 | 100,000 | 10,000 | Timed lyrics, no lyric caching |
| Enterprise | From $2,000 | Custom | Custom | Timed lyrics and negotiated caching |

“Timed” alone cannot establish access to [RichSync](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-richsync-get) or [translated subtitles](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-subtitle-translation-get). Ask for method-level entitlements, pricing currency, tax, minimum term, testing allowance, permitted territories and cache duration. Moving to Scale on the strength of call volume alone would not resolve these questions.

**Illustrative capacity, no listener data.** Count a load each time a surface needs a fresh lookup, including reopening or switching views without approved reuse. Assume one metadata request plus one timed-content request per load. A translated response or separate rights lookup could add another content request. With a proposed 20% reserve, the daily load ceiling is the smaller of 80% of total calls divided by calls per load and 80% of lyric calls divided by lyric calls per load, rounded down.

| Scenario | Total / lyrics calls per load | Grow loads/day | Scale loads/day |
| --- | ---: | ---: | ---: |
| Metadata and one timed response | 2 / 1 | 1,600 | 8,000 |
| Metadata and two content responses | 3 / 2 | 800 | 4,000 |
| Metadata, timing, translation and separate rights response | 4 / 3 | 533 | 2,666 |

For example, 40 users opening 25 times per day would need 1,000 loads. At two lyric calls per load this uses the entire reported Grow lyric allowance before retries. These are scenarios, not guaranteed capacity. Confirm whether metadata, empty or restricted results, retries, tracking, alternate formats and previews count against either pool, whether quotas apply per project or key, concurrent limits and reset time zone. Hosting and reporting costs are excluded.

### Design changes pending approval

1. **Obtain the permitted use in writing.** Describe a distributed Android module inside Spotify, both lyrics views, previews, highlighting against playback, tap seeking, offsets and translations. [Business features](https://about.musixmatch.com/business/overview) advertise synchronized lyrics. [Terms](https://about.musixmatch.com/apiterms) §§1–2 default to conditional noncommercial use, require third-party permissions and restrict karaoke, new audiovisual works and AI use. Ask specifically how ordinary playback highlighting differs from karaoke for this product. Do not enable audio generation, model-based translation or alignment, export, sharing or cross-provider mixing with this data. Verify branding and third-party approvals separately.
2. **Keep secrets and quota controls outside distributed code.** Only consider a provider-approved server integration. No key in the APK, JavaScript, preferences, backups or client-visible URLs. Redact upstream queries and reporting handles. Evaluate hosting, retention and abuse controls separately. Disclose the processor, Spotify ID, provider ID, timing parameters, optional language, territory basis and view reporting before explicit opt-in. No Spotify tokens, account or library records. Never infer listener territory from a relay's location.
3. **Gate requests.** Preserve the 6A metadata-first identity checks. Fetch only the selected licensed format on demand. A new adapter must parse the provider status inside the response as well as HTTP. [Status documentation](https://docs.musixmatch.com/api-methods) assigns 402 to exhausted allowance or insufficient balance. Pause affected requests until confirmed reset or account recovery, with no blind retries. Treat 401/403 as access failures, 400/405 as request or contract failures, 500/503 as transient, and 429 as throttling with bounded backoff. Only a confirmed absent resource is a miss. A missing format says nothing about other versions. A denied response must never enter the miss cache.
4. **Authorize each display.** Apply [self-service restrictions](https://docs.musixmatch.com/content-restrictions) or the contracted [enterprise rules](https://docs.musixmatch.com/enterprises/content-restrictions) before exposing content. Require [credits and an approved link](https://docs.musixmatch.com/checklist) plus compliant [view reporting](https://docs.musixmatch.com/lyrics-views-tracking) on both surfaces. Confirm preview and redisplay counting, including rotation. If a surface cannot comply, withhold that content there. Never load third-party script into the host. Do not treat a fetch as a displayed view.
5. **Isolate licensed content.** Exclude it from the existing ten-minute secondary cache, two-minute cross-view handoff, comparison previews and backup paths unless specifically permitted. No offline replay by default. Cancel obsolete work through LyricsSession. Purge on revocation and meet the termination deletion and confirmation requirements in §7.2. Keep existing corrections and offsets independent. Health may show quota, restriction or access status without track identifiers or raw errors.

**Before implementation**, review written entitlement, an approved credential and reporting design, redacted schemas and a budget based on confirmed caps. Add synthetic cases to the 6A test plan for HTTP 200 with body 402, independent total and content exhaustion, simultaneous requests at the last available unit, denied previews, regional changes, cancellation before display, retry after reset and absence of retained payloads. No change to the verified build or pending phone matrix.

## Checkpoint 6C — offline RichSync

**Review boundary.** `RichSyncLyrics.convert` in the Android hooks package consumes in-memory synthetic replies only. No provider registration, transport, credentials, persistence, UI, API-2 changes or migrations. Current playback, provider order, corrections, offsets and caches remain on their existing paths.

- **Recording.** Require a matching current Spotify URI and case-sensitive ID, title, artist and edition-sensitive album (trimmed, case insensitive), positive provider track ID and duration within 2,000 ms inclusive. Reject candidate lists with multiple entries as ambiguous. Bind each reply to the request's provider ID and check any echoed ID and supplied content lengths. No ISRC inference or search fallback.
- **Synthetic assumptions.** Strict JSON envelopes and nested RichSync strings are each bounded at 256 KiB with duplicate-key rejection. Treat ts and te as absolute seconds and o as relative seconds with up to three fractional digits. Bound fragments by the next supplied offset or line end. Spaces separate fragments without creating visible tokens. Reconstruct x exactly before normalization. The shared TimedLyricsParser finalizer retains line timing across mixed content. Overlap is unsupported pending verified voice metadata.
- **Translation.** Require parallel single-stamp LRC subtitles with a returned ISO 639-1 selected_language equal to the target, complete coverage, matching original text and exact millisecond anchors in order. Attach line-level TranslatedText and TranslationLanguage to a copy only after recording checks. A bad pair discards the entire translation and leaves the base unchanged. No partial chorus reuse, language guessing or translated word timing.
- **Results.** Preserve source and optional RichSync copyright text. Ignore URL fields. Separate body status 402 quota, 429 throttling, denial, restriction, transient failure, protocol errors and resource absence from schema and match failures. Propagate thread interruption. These are data checks only. Confirm timing semantics, subtitle shape, rights, territory, reporting, HTTP handling and lifecycle cancellation before any live integration. The 6B access questions and phone matrix remain open.

**Offline verification.** Debug Java compilation passed. The first RichSync run passed 11 tests. Review added independent line and fragment starts plus conflicting subtitle metadata and restriction cases. The final run passed 105 tests with zero failures, errors or skips (13 RichSync, 64 Phase 5, 13 shared parser, 15 imports). Existing deprecated API and Gradle warnings remain. No packaging, device or live provider checks. See 6D below for revised assumptions.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:compileDebugJavaWithJavac --console=plain
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --console=plain
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
```

## Checkpoint 6D — RichSync response review

**Evidence and limits.** Reviewed [Strvm at 83144cda](https://github.com/Strvm/musicxmatch-api/tree/83144cda7a81d3f072014058b18d019f343b8de6), including the [metadata method](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/src/musicxmatch_api/main.py#L114-L122) and [translation, RichSync and response handling](https://github.com/Strvm/musicxmatch-api/blob/83144cda7a81d3f072014058b18d019f343b8de6/src/musicxmatch_api/main.py#L160-L206). Metadata takes a provider ID or ISRC. RichSync also accepts a common track ID and length filters in seconds. Strvm passes through JSON and supplies no response fixtures or decoder. Its crowd translation method does not establish synchronized subtitle support. [Issue 13](https://github.com/Strvm/musicxmatch-api/issues/13) reports a historical 403. This is insufficient evidence of current availability. No client execution, authentication or service calls.

**Corrections to 6C.** Inspected public documentation examples for structure and numeric precision only. Tests use independent synthetic content.

- [RichSync](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-richsync-get) shows a nested JSON string and four decimal places in some line ends and fragment offsets. Keep tenths of milliseconds through addition and round absolute times once, half up. Reject collapsed spans, overlaps and times beyond duration. Relative seconds remain an interpretation of the example.
- [Translated subtitles](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-subtitle-translation-get) nest subtitle_translated inside message.body.subtitle. Reject sibling and unpaired shapes as unsupported. Allow one matching empty terminal timestamp on both sides at or after the final vocal end within duration. Require exact millisecond anchors, complete text matches and an explicit matching target. Different synchronization or precision can still prevent enrichment. Preserve separate copyright fields on success and omit tracking URLs.
- [Track metadata](https://docs.musixmatch.com/api-reference/lyrics-catalog/track-get) remains mandatory. Check echoed provider and Spotify IDs at body and item levels. Never rely on grouping IDs. With no territory context, withhold content with nonempty allow or block lists. A restricted or invalid subtitle leaves the base unchanged.

**Offline verification.** Updated fixtures exposed 8 failures in 18 tests against 6C. All 18 passed after fixes. Added separate credit coverage and ran 111 tests (19 RichSync, 64 Phase 5, 13 shared parser, 15 imports), zero failures, errors or skips. Gradle reported deprecations. No API-2, packaging, phone or live integration checks. The converter remains unregistered. Review the assumptions and obtain authorized, redacted same-recording examples before live work.

## Checkpoint 6E — offline lookup

**Partial, stopped for review.** The [6D client review](#checkpoint-6d--richsync-response-review) and [6A access findings](#checkpoint-6a--musixmatch-and-lyricfind-feasibility) still apply. Strvm's web-client credential path is excluded. There is no live provider, app toggle, saved consent, registration, transport, result cache or display change. Both views retain their existing sources and settings.

`RichSyncLyrics.lookupOffline` accepts in-memory replies and a caller-supplied request snapshot. Only an opted-in, selected request reads metadata. Matching precedes RichSync and only a valid explicit target permits paired subtitles. The existing LyricsSession guards each stage and final callback. Synthetic tests cover opt-out, source, recording and language changes, view teardown, quota and translation throttling. The callback is for offline evaluation only. No live rights, network cancellation, reporting or UI acceptance are established.

**Verification.** RichSync alone passed 25 tests. The combined run passed 117 tests (25 RichSync, 64 Phase 5, 13 shared parser, 15 imports), zero failures, errors or skips. Gradle reported deprecated features. No API-2 preparation, packaging or handset checks. Live integration requires approved credentials and confirmation of playback display, territory, reporting and retention rules.

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --console=plain
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
```

```powershell
$env:ANDROID_HOME=(Resolve-Path scratch/android-sdk).Path; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME; .\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --console=plain
.\gradlew.bat --offline :app:testDebugUnitTest --tests "com.lenerd46.spotifyplus.hooks.RichSyncLyricsTest" --tests "com.lenerd46.spotifyplus.hooks.Phase5LyricsTest" --tests "com.lenerd46.spotifyplus.hooks.TimedLyricsParserTest" --tests "com.lenerd46.spotifyplus.hooks.ImportedLyricsTest" --console=plain
```


## Checkpoint 6F — configurable external lyrics provider

**Independently reviewed offline. Phone acceptance pending.** Added [ExternalLyricsProvider.java](../app/src/main/java/com/lenerd46/spotifyplus/hooks/ExternalLyricsProvider.java) and documented the v1 JSON contract in [EXTERNAL_LYRICS_PROVIDER_API.md](EXTERNAL_LYRICS_PROVIDER_API.md) and [CHECKPOINT_6F_HANDOFF.md](CHECKPOINT_6F_HANDOFF.md).

- **Architecture:** Provider-independent HTTPS client (`GET /v1/health`, `POST /v1/lyrics/lookup`) integrated into `WordTimedLyrics`, `LyricsVersions`, `LyricsSourceDialog`, and `LyricsOffsetStore.Owner.EXTERNAL` so both Now Playing and Beautiful Lyrics share the same resolution, matching, cancellation, and offsets.
- **Security & privacy:** Disabled by default. Production requires `https://` without embedded credentials, queries, fragments, or local/private hosts. Uses an isolated `OkHttpClient` (no cookies, no redirects, bounded timeouts, 256 KiB response limit, strict JSON with duplicate-key rejection). Authentication is deferred. Legacy token storage is ignored and remains excluded from Plus backups. New endpoint, consent and external version data are local to this installation.
- **Formats & matching:** Reuses `TimedLyricsParser` (`ttml`, `lrc`, `eslrc`, `yrc`), `RichSyncLyrics` (`richsync`), and `Static` (`plain`) without inventing timestamps. Enforces exact Spotify ID agreement (when present), title/artist/album checks, ±2,000 ms duration tolerance, and rejects ambiguous candidate lists.
- **Independent review.** The corrected build passed 151 JVM, 7 Node and 5 Python tests. See the [review record](CHECKPOINT_6F_HANDOFF.md) for changes and remaining limits.
- **Initial implementation run.** All 136 focused offline JVM tests passed (13 `ExternalLyricsProviderTest`, 25 `RichSyncLyricsTest`, 64 `Phase5LyricsTest`, 13 `TimedLyricsParserTest`, 15 `ImportedLyricsTest`, 6 `LyricsPhase3SettingsTest`), 0 failures, 0 errors, 0 skips. `git diff --check` passed.


## Checkpoint 6G — self-hosted external lyrics backend

**Independent offline review complete.** [Review record](CHECKPOINT_6G_HANDOFF.md) covers 30 Python and 28 JVM tests, seven synthetic library entries and the remaining deployment limits. Docker, TLS and device verification remain pending.

- **Stack:** Python 3.12 standard library (`ThreadingHTTPServer`, `sqlite3`, `dataclasses`, `xml.etree.ElementTree`, `unittest`) — chosen because `fastapi`/`uvicorn`/`pydantic`/`pytest` were unavailable offline.
- **Capabilities:** Local Library Provider (`*.meta.json` + `.ttml`, `.lrc`, `.eslrc`, `.yrc`, RichSync JSON, plain text), conservative matching (±2,000 ms, edition-sensitive, exact Spotify ID), `AMBIGUOUS` candidate lists, explicit `versionId` selection, tagged translations/romanization, bounded SQLite cache, rate limiting, and CLI (`validate`, `index`, `reindex`, `list`, `inspect`, `cache-stats`, `cache-clear`, `serve`).
The initial handoff reported 16 Python and 27 JVM tests. The independent review reproduced Windows connection resets, corrected the server and expanded coverage.
