import test from "node:test";
import assert from "node:assert/strict";
import { DataClient } from "../shared/data.mjs";
import { MusicBrainz } from "../shared/musicbrainz.mjs";
import {
  decodeTrackMetadata,
  decodeTrackV4BatchResponse,
} from "../shared/extended-metadata.mjs";
import { rawTrack, uriToHex } from "../shared/native-metadata.mjs";
import {
  extractPlatformLinks,
  fetchUniversalLinks,
  resetUniversalLinksCooldownForTest,
  sanitizeExternalUrl,
  songlinkPageUrl,
} from "../shared/links-media.mjs";
import {
  COMMUNITY_ANNOTATIONS_LABEL,
  GENIUS_ATTRIBUTION,
  buildGeniusSearchUrl,
  clearGeniusCacheForTest,
  findSong,
  getGeniusCacheSize,
  getMeaning,
  parseCommunityAnnotations,
  parseManualGeniusInput,
  readGeniusBridgeStatus,
  redactGeniusErrorText,
  resetGeniusSessionStateForTest,
  scoreGeniusHit,
} from "../shared/genius-meaning.mjs";
import {
  RecordingOverrideStore,
  buildIsrcReferenceLinks,
  classifyRecordingVariant,
  discoverRecordingVariants,
  evaluateRecordingMatch,
  evaluateRecordingMatchSet,
  formatIsrc,
  lookupMusicBrainzByIsrc,
  normalizeIsrc,
  resolveEffectiveExternalLinks,
} from "../shared/recording-variants.mjs";

const id = (n) => String(n).padStart(22, "0");
const trackUri = (n) => `spotify:track:${id(n)}`;
const artistUri = (n) => `spotify:artist:${id(n)}`;
const albumUri = (n) => `spotify:album:${id(n)}`;

function hexToBytes(hex) {
  const bytes = new Uint8Array(hex.length / 2);
  for (let i = 0; i < bytes.length; i++) {
    bytes[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return bytes;
}

const vi = (n) => {
  const out = [];
  let v = n;
  do {
    const b = v % 128;
    v = Math.floor(v / 128);
    out.push(v ? b | 128 : b);
  } while (v);
  return out;
};
const f = (n, bytes) => [...vi(n * 8 + 2), ...vi(bytes.length), ...bytes];
const s = (n, str) => f(n, Buffer.from(str, "utf8"));
const v = (n, val) => [...vi(n * 8), ...vi(val)];
const uriGidBytes = (uri) => hexToBytes(uriToHex(uri));

function memStorage() {
  const map = new Map();
  return {
    get: (k) => (map.has(k) ? structuredClone(map.get(k)) : null),
    set: (k, val) => map.set(k, structuredClone(val)),
    remove: (k) => map.delete(k),
    _map: map,
  };
}

test("TRACK_V4 protobuf decodes verified explicit, ISRC, alternatives, relinked canonicalUri, and omits absent optional fields", () => {
  const reqUri = trackUri(101);
  const relinkUri = trackUri(102);
  const altUri = trackUri(103);
  const artUri = artistUri(201);
  const albUri = albumUri(301);

  const trackBytes = Uint8Array.from([
    ...f(1, uriGidBytes(relinkUri)),
    ...s(2, "Time (2023 Remaster)"),
    ...f(3, [
      ...f(1, uriGidBytes(albUri)),
      ...s(2, "The Dark Side of the Moon"),
      ...v(4, 1), // ALBUM
      ...f(6, [...v(1, 1973), ...v(2, 3), ...v(3, 1)]),
    ]),
    ...f(4, [...f(1, uriGidBytes(artUri)), ...s(2, "Pink Floyd")]),
    ...v(7, 413000 * 2),
    ...v(9, 1), // explicit = true
    ...f(10, [...s(1, "isrc"), ...s(2, "GB-AYE-73-00005")]),
    ...f(13, [...s(36, altUri)]),
    ...s(27, "Time"),
    ...s(28, "2023 Remaster"),
    ...s(36, relinkUri),
  ]);

  const any = [...s(1, "type.googleapis.com/spotify.metadata.TrackV4"), ...f(2, trackBytes)];
  const entry = f(3, [...f(1, v(1, 200)), ...s(2, reqUri), ...f(3, any)]);
  const response = Uint8Array.from(f(2, [...f(1, v(1, 0)), ...v(2, 10), ...entry]));

  const decoded = decodeTrackV4BatchResponse(response, [reqUri]);
  const meta = decodeTrackMetadata(decoded.entries.get(reqUri));
  assert.equal(meta.title, "Time (2023 Remaster)");
  assert.equal(meta.album, "The Dark Side of the Moon");
  assert.equal(meta.albumUri, albUri);
  assert.equal(meta.releaseDate, "1973-03-01");
  assert.equal(meta.releaseType, "album");
  assert.equal(meta.durationMs, 413000);
  assert.equal(meta.explicit, true);
  assert.equal(meta.isrc, "GBAYE7300005");
  assert.equal(meta.canonicalUri, relinkUri);
  assert.deepEqual(meta.alternatives, [altUri]);
  assert.equal(meta.originalTitle, "Time");
  assert.equal(meta.versionTitle, "2023 Remaster");
  assert.equal(meta.artists[0].uri, artUri);

  // Invalid ISRC is dropped and omitted explicit does not appear
  const sparseBytes = Uint8Array.from([
    ...s(2, "Minimal"),
    ...f(10, [...s(1, "isrc"), ...s(2, "NOT_AN_ISRC")]),
  ]);
  const sparse = decodeTrackMetadata({
    typeUrl: "type.googleapis.com/spotify.metadata.Track",
    payload: sparseBytes,
  });
  assert.equal(sparse.isrc, undefined);
  assert.equal("explicit" in sparse, false);
});

test("rawTrack and DataClient.recordingIdentity preserve selected recording URI across relinking and cancellation", async () => {
  const selectedUri = trackUri(1);
  const relinkedUri = trackUri(2);
  const altUri = trackUri(3);

  const raw = rawTrack(
    {
      name: "Song (Explicit)",
      canonical_uri: relinkedUri,
      artist: [{ name: "Artist A", gid: uriToHex(artistUri(10)) }],
      album: { name: "Album A", gid: uriToHex(albumUri(20)), date: { year: 2024 } },
      duration: 200000,
      explicit: true,
      external_id: [{ type: "isrc", id: "USRC12400001" }],
      alternative: [{ gid: uriToHex(altUri) }],
      original_title: "Song",
      version_title: "Explicit",
    },
    selectedUri,
  );
  assert.equal(raw.uri, selectedUri);
  assert.equal(raw.canonicalUri, relinkedUri);
  assert.equal(raw.isrc, "USRC12400001");
  assert.deepEqual(raw.alternatives, [altUri]);
  const gidOnly = rawTrack({ name: "Alternate", gid: uriToHex(relinkedUri) }, selectedUri);
  assert.equal(gidOnly.uri, selectedUri);
  assert.equal(gidOnly.canonicalUri, relinkedUri);
  const contradictory = rawTrack({
    name: "Alternate", gid: uriToHex(relinkedUri), canonical_uri: selectedUri,
  }, selectedUri);
  assert.equal(contradictory.canonicalUri, relinkedUri);

  const storage = memStorage();
  const api = {
    Platform: { Storage: storage, Session: { accessToken: "tok" } },
    Internal: {
      getTrack: async () => ({
        uri: relinkedUri,
        title: "Song",
        artist: "Artist A",
        durationMs: 200000,
        isrc: "USRC12400001",
      }),
    },
  };
  const client = new DataClient(api, async (url) => {
    if (url.includes("/metadata/4/track/")) {
      return {
        name: "Song",
        canonical_uri: relinkedUri,
        artist: [{ name: "Artist A", gid: uriToHex(artistUri(10)) }],
        album: { name: "Album A" },
        duration: 200000,
        explicit: false,
        external_id: [{ type: "isrc", id: "USRC12400001" }],
        alternative: [{ gid: uriToHex(altUri) }],
      };
    }
    throw new Error("unexpected url");
  });

  const identity = await client.recordingIdentity(selectedUri, { cancelled: false });
  assert.equal(identity.uri, selectedUri); // Selected URI NEVER replaced by canonical_uri
  assert.equal(identity.canonicalUri, relinkedUri);
  assert.equal(identity.isrc, ""); // Metadata belongs to relinked recording
  assert.equal(identity.explicit, null);
  assert.deepEqual(identity.alternatives, [relinkedUri, altUri]);

  // Cancellation throws cleanly before making network requests
  await assert.rejects(
    client.recordingIdentity(trackUri(9), { cancelled: true }),
    /cancelled/i,
  );
});

test("classifyRecordingVariant distinguishes original, remastered, live, explicit, clean, unknown, and avoids false positives", () => {
  const studio = classifyRecordingVariant({
    uri: trackUri(1),
    title: "Everlong",
    explicit: false,
    releaseDate: "1997-05-20",
  });
  assert.equal(studio.primaryKind, "original");
  assert.equal(studio.explicitStatus, "clean");
  assert.equal(studio.explicitVerified, true);

  const remaster = classifyRecordingVariant({
    uri: trackUri(2),
    title: "Money - 2011 Remaster",
    versionTitle: "2011 Remaster",
    explicit: true,
    isrc: "gbaye1100001",
  });
  assert.equal(remaster.primaryKind, "remastered");
  assert.equal(remaster.remasterYear, 2011);
  assert.equal(remaster.explicitStatus, "explicit");
  assert.equal(remaster.formattedIsrc, "GB-AYE-11-00001");

  const live = classifyRecordingVariant({
    uri: trackUri(3),
    title: "Everlong (Live at Wembley)",
    explicit: null,
  });
  assert.equal(live.primaryKind, "live");
  assert.equal(live.explicitStatus, "unknown");
  assert.equal(live.explicitVerified, false);

  // False-positive protection on song/artist titles containing "live", "clean", "original"
  assert.equal(classifyRecordingVariant({ title: "Alive", artist: "Pearl Jam" }).primaryKind, "original");
  assert.equal(classifyRecordingVariant({ title: "Live Forever", artist: "Oasis" }).primaryKind, "original");
  assert.equal(classifyRecordingVariant({ title: "Deliverance", artist: "Opeth" }).primaryKind, "original");
  const cleanBandit = classifyRecordingVariant({ title: "Original Sin", artist: "Clean Bandit" });
  assert.equal(cleanBandit.primaryKind, "original");
  assert.equal(cleanBandit.explicitStatus, "unknown");
});

test("matching fixture matrix enforces conservative outcomes across ISRC, missing metadata, collisions, and variants", () => {
  const source = {
    uri: trackUri(1),
    alternatives: [trackUri(11)],
    title: "Red Water",
    artist: "Earl Sweatshirt",
    artists: [{ name: "Earl Sweatshirt" }],
    album: "Some Rap Songs",
    durationMs: 104000,
    explicit: true,
    isrc: "USQX91802001",
  };

  // 1. Exact URI -> safe_match
  assert.equal(evaluateRecordingMatch(source, { ...source }).outcome, "safe_match");

  // 2. Compatible alternate release with matching ISRC, duration, explicitness -> safe_match
  const altAlbum = {
    ...source,
    uri: trackUri(2),
    album: "Some Rap Songs (Deluxe)",
    durationMs: 104500,
  };
  const altMatch = evaluateRecordingMatch(source, altAlbum);
  assert.equal(altMatch.outcome, "safe_match");
  assert.equal(altMatch.matchReason, "isrc_alternate_release");

  // 3. Multiple compatible alternate releases -> setOutcome choices_shown (never silently pick one!)
  const multiSet = evaluateRecordingMatchSet(source, [altAlbum, { ...altAlbum, uri: trackUri(3), album: "Compilation 2025" }]);
  assert.equal(multiSet.setOutcome, "choices_shown");
  assert.equal(multiSet.reason, "multiple_compatible_releases");

  // 4. Conflicting ISRC on remaster vs original -> choices_shown with warning
  const remasterDiffIsrc = {
    uri: trackUri(4),
    title: "Red Water (2025 Remaster)",
    artist: "Earl Sweatshirt",
    durationMs: 104000,
    explicit: true,
    isrc: "USQX92500009",
  };
  const conflictRes = evaluateRecordingMatch(source, remasterDiffIsrc);
  assert.equal(conflictRes.outcome, "choices_shown");
  assert.equal(conflictRes.isrcRelation, "conflicting");

  // 5. Missing ISRC on candidate -> NEVER safe_match from title+artist alone
  const missingIsrc = {
    uri: trackUri(5),
    title: "Red Water",
    artist: "Earl Sweatshirt",
    durationMs: 104000,
    isrc: "",
  };
  const missingRes = evaluateRecordingMatch(source, missingIsrc);
  assert.equal(missingRes.outcome, "choices_shown");
  assert.equal(missingRes.matchReason, "missing_isrc_ambiguous");

  // 6. Same-title collision with different artist -> no_match
  const sameTitleCollision = {
    uri: trackUri(6),
    title: "Red Water",
    artist: "Different Band",
    durationMs: 210000,
    isrc: "",
  };
  assert.equal(evaluateRecordingMatch(source, sameTitleCollision).outcome, "no_match");

  // 7. Live vs studio even if metadata shares ISRC + duration drift -> choices_shown
  const liveMismatch = {
    uri: trackUri(7),
    title: "Red Water (Live in London)",
    artist: "Earl Sweatshirt",
    durationMs: 145000,
    explicit: true,
    isrc: "USQX91802001",
  };
  const liveRes = evaluateRecordingMatch(source, liveMismatch);
  assert.equal(liveRes.outcome, "choices_shown");
  assert.ok(liveRes.warnings.length >= 2);

  // 8. Clean vs explicit conflict -> choices_shown
  const cleanVariant = {
    uri: trackUri(8),
    title: "Red Water",
    artist: "Earl Sweatshirt",
    durationMs: 104000,
    explicit: false,
    isrc: "USQX91802001",
  };
  const cleanRes = evaluateRecordingMatch(source, cleanVariant);
  assert.equal(cleanRes.outcome, "choices_shown");
  assert.ok(cleanRes.warnings.some((w) => /Explicitness differs/i.test(w)));
});

test("discoverRecordingVariants combines relinked/alternatives/search, filters collisions, preserves source URI, and supports cancellation & 429", async () => {
  const srcUri = trackUri(1);
  const relinkUri = trackUri(2);
  const liveAltUri = trackUri(3);
  const collisionUri = trackUri(4);

  const client = {
    api: {
      Search: {
        search: async () => ({
          items: [{ uri: liveAltUri }, { uri: collisionUri }],
        }),
      },
    },
    recordingIdentity: async (u) => {
      if (u === srcUri) {
        return {
          uri: srcUri,
          canonicalUri: relinkUri,
          alternatives: [liveAltUri],
          title: "Halo",
          artist: "Beyonce",
          artists: [{ name: "Beyonce" }],
          durationMs: 261000,
          explicit: false,
          isrc: "USSM10803799",
        };
      }
      return null;
    },
    probeExtendedMetadata: async (uris) => ({
      fatalStatus: 0,
      entries: uris.map((u) => {
        if (u === relinkUri) {
          return {
            uri: u,
            statusCode: 200,
            malformed: false,
            metadata: {
              title: "Halo",
              artist: "Beyonce",
              artists: [{ name: "Beyonce" }],
              album: "I AM... SASHA FIERCE",
              durationMs: 261000,
              explicit: false,
              isrc: "USSM10803799",
            },
          };
        }
        if (u === liveAltUri) {
          return {
            uri: u,
            statusCode: 200,
            malformed: false,
            metadata: {
              title: "Halo (Live at Roseland)",
              artist: "Beyonce",
              artists: [{ name: "Beyonce" }],
              durationMs: 310000,
              explicit: false,
              isrc: "USSM11101111",
            },
          };
        }
        return {
          uri: u,
          statusCode: 200,
          malformed: false,
          metadata: {
            title: "Halo",
            artist: "Depeche Mode",
            artists: [{ name: "Depeche Mode" }],
            durationMs: 270000,
            isrc: "GBUM70000001",
          },
        };
      }),
    }),
  };

  const res = await discoverRecordingVariants(client, { uri: srcUri, title: "Halo", artist: "Beyonce" });
  assert.equal(res.source.uri, srcUri);
  assert.equal(res.relinkedUri, relinkUri);
  assert.equal(res.filteredUnrelatedCount, 1); // Depeche Mode filtered out
  assert.equal(res.variants.length, 2);
  assert.equal(res.variants[0].uri, relinkUri);
  assert.equal(res.variants[0].outcome, "choices_shown");
  assert.equal(res.variants[1].uri, liveAltUri);
  assert.equal(res.variants[1].outcome, "choices_shown");

  // Cancellation mid-discovery stops before hydration
  const cancelJob = { cancelled: false };
  const cancelClient = {
    api: {
      Search: {
        search: async () => {
          cancelJob.cancelled = true;
          return { items: [{ uri: liveAltUri }] };
        },
      },
    },
    recordingIdentity: async () => ({ uri: srcUri, title: "Halo", artist: "Beyonce", alternatives: [] }),
    probeExtendedMetadata: async () => {
      assert.fail("Cancelled discovery must not probe candidates");
    },
  };
  const cancelledRes = await discoverRecordingVariants(cancelClient, { uri: srcUri }, { job: cancelJob });
  assert.equal(cancelledRes.cancelled, true);
  assert.equal(cancelledRes.variants.length, 0);
});

test("fetchUniversalLinks flags Song.link variant ambiguity, enforces bounded LRU, cooldown on 429, and never sends Spotify tokens", async () => {
  resetUniversalLinksCooldownForTest();
  const storage = memStorage();
  const sourceTrack = {
    uri: trackUri(10),
    title: "Closer",
    artist: "The Chainsmokers",
  };

  const payload = {
    pageUrl: "https://song.link/s/test",
    linksByPlatform: {
      appleMusic: { url: "https://music.apple.com/us/album/closer/1", entityUniqueId: "APPLE::1" },
      youtubeMusic: { url: "https://music.youtube.com/watch?v=123", entityUniqueId: "YT::1" },
    },
    entitiesByUniqueId: {
      "APPLE::1": { title: "Closer", artistName: "The Chainsmokers" },
      "YT::1": { title: "Closer (Remix)", artistName: "The Chainsmokers" },
    },
  };
  const extracted = extractPlatformLinks(payload, sourceTrack);
  const appleLink = extracted.platforms.find((p) => p.id === "appleMusic");
  const ytLink = extracted.platforms.find((p) => p.id === "youtubeMusic");
  assert.equal(appleLink.matchStatus, "metadata_match");
  assert.equal(ytLink.matchStatus, "ambiguous");
  assert.ok(ytLink.warnings.some((w) => /Variant differs/i.test(w)));

  // Bounded LRU maxCacheEntries=2 + no Spotify headers + 429 cooldown
  let now = 1_000_000;
  let calls = 0;
  const fakeFetch = async (url, init) => {
    calls++;
    assert.equal(init.redirect, "error");
    assert.equal(init.headers.Authorization, undefined);
    assert.equal(init.headers["Client-Token"], undefined);
    if (url.includes(id(30))) {
      return {
        ok: false,
        status: 429,
        headers: { get: (h) => (h.toLowerCase() === "retry-after" ? "20" : null) },
      };
    }
    return {
      ok: true,
      status: 200,
      headers: { get: () => null },
      json: async () => payload,
    };
  };

  await fetchUniversalLinks(trackUri(10), storage, fakeFetch, { sourceTrack, nowMs: now, maxCacheEntries: 2 });
  await fetchUniversalLinks(trackUri(20), storage, fakeFetch, { sourceTrack, nowMs: now + 1, maxCacheEntries: 2 });
  assert.equal(Object.keys(storage.get("@suite/songlink-lru-v1").entries).length, 2);

  // Trigger 429 -> cooldown blocks subsequent request until 20s pass
  await assert.rejects(
    fetchUniversalLinks(trackUri(30), storage, fakeFetch, { nowMs: now + 2, maxCacheEntries: 2 }),
    /429|rate limited/i,
  );
  const callsAfter429 = calls;
  await assert.rejects(
    fetchUniversalLinks(trackUri(40), storage, fakeFetch, { nowMs: now + 5002, maxCacheEntries: 2 }),
    /wait 15s/i,
  );
  assert.equal(calls, callsAfter429);

  // After cooldown expires + maxCacheEntries=2 evicts oldest (trackUri 10)
  await fetchUniversalLinks(trackUri(40), storage, fakeFetch, { nowMs: now + 25000, maxCacheEntries: 2 });
  const lruKeys = Object.keys(storage.get("@suite/songlink-lru-v1").entries);
  assert.deepEqual(lruKeys, [trackUri(20), trackUri(40)]);
  resetUniversalLinksCooldownForTest();
});

test("MusicBrainz ISRC lookup skips missing ISRC, detects ambiguous recordings, caches 404, and isolates credentials", async () => {
  const storage = memStorage();
  let calls = 0;
  const mb = new MusicBrainz(
    async (url, init) => {
      calls++;
      assert.ok(url.startsWith("https://musicbrainz.org/ws/2/isrc/"));
      assert.equal(init?.headers?.Authorization, undefined);
      if (url.includes("USRC10000001")) {
        return {
          recordings: [
            {
              id: "11111111-1111-1111-1111-111111111111",
              title: "Single Match Song",
              length: 180000,
              "artist-credit": [{ name: "Artist One" }],
              releases: [{}],
              "first-release-date": "2020-01-01",
            },
          ],
        };
      }
      if (url.includes("USRC10000002")) {
        return {
          recordings: [
            {
              id: "22222222-2222-2222-2222-222222222222",
              title: "Dual Song",
              disambiguation: "album version",
              length: 180000,
              "artist-credit": [{ name: "Artist One" }],
              releases: [{}],
            },
            {
              id: "33333333-3333-3333-3333-333333333333",
              title: "Dual Song",
              disambiguation: "radio edit",
              length: 155000,
              "artist-credit": [{ name: "Artist One" }],
              releases: [{}],
            },
          ],
        };
      }
      const err = new Error("Not found");
      err.status = 404;
      throw err;
    },
    {
      get: (k) => storage.get(k)?.value ?? null,
      set: (k, v) => storage.set(k, { value: v }),
    },
    { now: () => 5000, wait: async () => {} },
  );

  // Missing ISRC -> 0 network calls
  const missing = await lookupMusicBrainzByIsrc({ uri: trackUri(1), title: "No ISRC", isrc: "" }, mb);
  assert.equal(missing.outcome, "no_match");
  assert.equal(missing.reason, "isrc_missing");
  assert.equal(calls, 0);

  // Valid unique match -> safe_match
  assert.equal(normalizeIsrc("us-rc1-00-00001"), "USRC10000001");
  assert.equal(formatIsrc("USRC10000001"), "US-RC1-00-00001");
  const safe = await lookupMusicBrainzByIsrc(
    { uri: trackUri(1), title: "Single Match Song", artist: "Artist One", durationMs: 180000, isrc: "USRC10000001" },
    mb,
  );
  assert.equal(safe.outcome, "safe_match");
  assert.equal(safe.choices.length, 1);

  // Multiple recordings for one ISRC -> choices_shown
  const multi = await lookupMusicBrainzByIsrc(
    { uri: trackUri(2), title: "Dual Song", artist: "Artist One", durationMs: 180000, isrc: "USRC10000002" },
    mb,
  );
  assert.equal(multi.outcome, "choices_shown");
  assert.equal(multi.choices.length, 2);

  // 404 cached as not_found
  const notFound1 = await lookupMusicBrainzByIsrc(
    { uri: trackUri(3), title: "Ghost", isrc: "USRC19999999" },
    mb,
  );
  assert.equal(notFound1.outcome, "no_match");
  assert.equal(notFound1.reason, "not_found");
  const callsBeforeCache = calls;
  const notFound2 = await lookupMusicBrainzByIsrc(
    { uri: trackUri(3), title: "Ghost", isrc: "USRC19999999" },
    mb,
  );
  assert.equal(notFound2.fromCache, true);
  assert.equal(calls, callsBeforeCache);

  const refs = buildIsrcReferenceLinks({ title: "Song", artist: "Artist", isrc: "USRC10000001" });
  assert.equal(refs[0].url, "https://musicbrainz.org/isrc/USRC10000001");
  assert.equal(refs[0].verified, true);
});

test("RecordingOverrideStore persists by exact recording URI, rejects unsafe URLs, isolates recordings, and overlays automatic links", () => {
  const storage = memStorage();
  const store = new RecordingOverrideStore(storage);
  const uriA = trackUri(50);
  const uriB = trackUri(51);

  assert.throws(() => store.setPlatformOverride(uriA, "appleMusic", "javascript:alert(1)"), /https:\/\//);
  assert.throws(() => store.setPlatformOverride(uriA, "appleMusic", "http://insecure.example/1"), /https:\/\//);
  assert.throws(() => store.setMusicBrainzOverride(uriA, "not-a-uuid"), /UUID/);
  assert.throws(() => store.setPreferredVariant(uriA, uriA, "Self"), /differ/);

  store.setPlatformOverride(uriA, "youtubeMusic", "https://music.youtube.com/watch?v=manualA", "Studio master", 100);
  store.setPlatformOverride(uriA, "tidal", "https://tidal.com/browse/track/999", "", 101);
  store.setMusicBrainzOverride(uriA, "44444444-4444-4444-4444-444444444444", "Manual MB Title", 102);
  store.setPreferredVariant(uriA, uriB, "2024 Deluxe Edition", 103);

  // Reopen store against same persistent storage
  const reopened = new RecordingOverrideStore(storage);
  assert.equal(reopened.getForTrack(uriA).platforms.youtubeMusic.url, "https://music.youtube.com/watch?v=manualA");
  // Recording-level isolation: uriB must NOT inherit uriA's overrides
  assert.equal(reopened.getForTrack(uriB), null);

  const effectiveA = resolveEffectiveExternalLinks(
    uriA,
    {
      trackUri: uriA,
      pageUrl: "https://song.link/s/auto",
      platforms: [
        { id: "youtubeMusic", label: "YouTube Music", url: "https://music.youtube.com/watch?v=autoA" },
        { id: "appleMusic", label: "Apple Music", url: "https://music.apple.com/auto" },
      ],
    },
    reopened,
  );
  const yt = effectiveA.platforms.find((p) => p.id === "youtubeMusic");
  const apple = effectiveA.platforms.find((p) => p.id === "appleMusic");
  const tidal = effectiveA.platforms.find((p) => p.id === "tidal");
  assert.equal(yt.url, "https://music.youtube.com/watch?v=manualA");
  assert.equal(yt.source, "manual_override");
  assert.equal(apple.source, "automatic");
  assert.equal(tidal.source, "manual_override");
  assert.equal(effectiveA.musicbrainzOverride.mbid, "44444444-4444-4444-4444-444444444444");

  const effectiveB = resolveEffectiveExternalLinks(uriB, { trackUri: uriB, pageUrl: "https://song.link/s/autoB", platforms: [] }, reopened);
  assert.equal(effectiveB.hasOverrides, false);
  assert.equal(effectiveB.platforms.length, 0);

  // Reset returns uriA to clean automatic state
  reopened.clearTrack(uriA);
  assert.equal(reopened.getForTrack(uriA), null);

  // Corrupt storage does not throw
  storage.set("@suite/recording-overrides-v1", "corrupt");
  assert.deepEqual(reopened.readState(), { version: 1, tracks: {} });
});

test("Regression: mix qualifiers, cross-source explicitness conflicts, and Search/batch 429 short-circuits", async () => {
  // Bare mix qualifiers keep Original/Studio; Rough Mix maps to Demo
  assert.equal(classifyRecordingVariant({ title: "Track (Original Mix)" }).primaryKind, "original");
  assert.equal(classifyRecordingVariant({ title: "Track (2019 Mix)" }).primaryKind, "original");
  assert.equal(classifyRecordingVariant({ title: "Track - Stereo Mix" }).primaryKind, "original");
  assert.equal(classifyRecordingVariant({ title: "Track (Rough Mix)" }).primaryKind, "demo");
  assert.equal(classifyRecordingVariant({ title: "Track (Club Mix)" }).primaryKind, "remix");

  // Verified explicit vs title-tagged clean surfaces explicitness conflict warning
  const cleanTagged = {
    uri: trackUri(61),
    title: "Song (Clean Version)",
    artist: "Artist A",
    isrc: "USRC12400099",
    durationMs: 180000,
  };
  const explicitVerified = {
    uri: trackUri(60),
    title: "Song",
    artist: "Artist A",
    isrc: "USRC12400099",
    durationMs: 180000,
    explicit: true,
  };
  const expMatch = evaluateRecordingMatch(explicitVerified, cleanTagged);
  assert.equal(expMatch.outcome, "choices_shown");
  assert.ok(expMatch.warnings.some((w) => /Explicitness differs/i.test(w)));

  // Search 429 stops before probeExtendedMetadata or per-track identity calls
  let probedOnSearch429 = 0;
  let perTrackCallsOnSearch429 = 0;
  const search429Client = {
    api: {
      Search: {
        search: async () => {
          const err = new Error("HTTP 429");
          err.status = 429;
          throw err;
        },
      },
    },
    recordingIdentity: async (uri) => {
      if (uri === trackUri(60)) {
        return {
          uri,
          canonicalUri: trackUri(62),
          alternatives: [trackUri(63)],
          title: "Song",
          artist: "Artist A",
        };
      }
      perTrackCallsOnSearch429++;
      return null;
    },
    probeExtendedMetadata: async () => {
      probedOnSearch429++;
      return { fatalStatus: 0, entries: [] };
    },
  };
  const searchRes = await discoverRecordingVariants(search429Client, { uri: trackUri(60) });
  assert.equal(probedOnSearch429, 0);
  assert.equal(perTrackCallsOnSearch429, 0);
  assert.ok(searchRes.partialFailures.some((m) => /429/i.test(m)));

  // Batch fatalStatus 429 stops before per-track fallback calls
  let perTrackCallsOnBatch429 = 0;
  const batch429Client = {
    api: {
      Search: { search: async () => ({ items: [{ uri: trackUri(64) }] }) },
    },
    recordingIdentity: async (uri) => {
      if (uri === trackUri(60)) {
        return { uri, alternatives: [trackUri(65)], title: "Song", artist: "Artist A" };
      }
      perTrackCallsOnBatch429++;
      return null;
    },
    probeExtendedMetadata: async () => ({ fatalStatus: 429, entries: [] }),
  };
  const batchRes = await discoverRecordingVariants(batch429Client, { uri: trackUri(60) });
  assert.equal(perTrackCallsOnBatch429, 0);
  assert.ok(batchRes.partialFailures.some((m) => /429/i.test(m)));
});

test("Regression: DataClient.recordingIdentity stops on in-band batch 429 without calling webTrack or caching", async () => {
  const targetUri = trackUri(70);
  const storage = memStorage();
  let webCalls = 0;
  const response429 = Uint8Array.from(f(2, [...f(1, v(1, 429)), ...v(2, 10)]));
  const api = {
    Platform: { Storage: storage, Session: { accessToken: "tok" } },
    Internal: {
      getTrack: async () => ({ uri: targetUri, title: "Track", artist: "Artist" }), // lacks ISRC & explicit
    },
  };
  const client = new DataClient(api, async (url) => {
    if (url.includes("/metadata/4/track/")) {
      const err = new Error("HTTP 404");
      err.status = 404;
      throw err;
    }
    if (url.includes("/extended-metadata/")) {
      return response429;
    }
    if (url.includes("api.spotify.com/v1/tracks/")) {
      webCalls++;
      return { id: id(70), name: "Track", artists: [{ name: "Artist" }] };
    }
    throw new Error("unexpected url");
  });

  await assert.rejects(
    client.recordingIdentity(targetUri, { cancelled: false }, { remoteFallback: true }),
    (err) => Number(err?.status) === 429 || /429/.test(err?.message || ""),
  );
  assert.equal(webCalls, 0);
  assert.equal(client.cache.get(`recording-identity-v2-full:${targetUri}`), null);
});

test("Regression: Song.link Retry-After bounds, unverified entities, Live Forever stability, cache re-evaluation & LRU refresh", async () => {
  resetUniversalLinksCooldownForTest();
  assert.equal(sanitizeExternalUrl("https://user:pass@music.apple.com/track/1"), "");

  // Missing entitiesByUniqueId entry yields unverified instead of verified_spotify_id
  const unverifiedPayload = {
    pageUrl: "https://song.link/s/noent",
    linksByPlatform: {
      appleMusic: { url: "https://music.apple.com/us/album/1", entityUniqueId: "MISSING" },
      spotify: { url: "https://open.spotify.com/track/x" },
    },
  };
  const extractedUnverified = extractPlatformLinks(unverifiedPayload, { title: "Live Forever", artist: "Oasis" });
  assert.equal(extractedUnverified.platforms[0].matchStatus, "unverified");

  // "Live Forever" must NOT false-trigger live variant warnings; "2011 Remaster" vs studio MUST flag
  const oasisExtracted = extractPlatformLinks(
    {
      pageUrl: "https://song.link/s/oasis",
      linksByPlatform: {
        appleMusic: { url: "https://music.apple.com/us/album/lf", entityUniqueId: "A::1" },
        tidal: { url: "https://tidal.com/browse/track/lf-remaster", entityUniqueId: "T::1" },
      },
      entitiesByUniqueId: {
        "A::1": { title: "Live Forever", artistName: "Oasis" },
        "T::1": { title: "Live Forever (2011 Remaster)", artistName: "Oasis" },
      },
    },
    { title: "Live Forever", artist: "Oasis" },
  );
  assert.equal(oasisExtracted.platforms.find((p) => p.id === "appleMusic").matchStatus, "metadata_match");
  assert.equal(oasisExtracted.platforms.find((p) => p.id === "tidal").matchStatus, "ambiguous");

  // Cache hit without sourceTrack re-evaluates when read with sourceTrack + refreshes LRU recency
  const storage = memStorage();
  const payloadMixed = {
    pageUrl: "https://song.link/s/mix",
    linksByPlatform: {
      youtubeMusic: { url: "https://music.youtube.com/watch?v=x", entityUniqueId: "YT::1" },
    },
    entitiesByUniqueId: {
      "YT::1": { title: "Song (2011 Remaster)", artistName: "Artist A" },
    },
  };
  const fetchOk = async () => ({
    ok: true,
    status: 200,
    headers: { get: () => null },
    json: async () => payloadMixed,
  });

  const coldNoSource = await fetchUniversalLinks(trackUri(81), storage, fetchOk, {
    nowMs: 1_000,
    maxCacheEntries: 2,
  });
  assert.equal(coldNoSource.platforms[0].matchStatus, "unverified");

  await fetchUniversalLinks(trackUri(82), storage, fetchOk, {
    nowMs: 1_001,
    maxCacheEntries: 2,
  });

  // Reading track 81 hits cache, refreshes its LRU recency, and re-evaluates against sourceTrack
  const warmWithSource = await fetchUniversalLinks(trackUri(81), storage, fetchOk, {
    sourceTrack: { title: "Song", artist: "Artist A" },
    nowMs: 1_002,
    maxCacheEntries: 2,
  });
  assert.equal(warmWithSource.fromCache, true);
  assert.equal(warmWithSource.platforms[0].matchStatus, "ambiguous");

  // Adding track 83 now evicts track 82 (least recently used), keeping 81 and 83
  await fetchUniversalLinks(trackUri(83), storage, fetchOk, {
    nowMs: 1_003,
    maxCacheEntries: 2,
  });
  assert.deepEqual(
    Object.keys(storage.get("@suite/songlink-lru-v1").entries),
    [trackUri(81), trackUri(83)],
  );

  // Huge Retry-After clamps to 300s; negative Retry-After falls back to 30s default
  let headerValue = "9".repeat(320);
  const fetch429 = async () => ({
    ok: false,
    status: 429,
    headers: { get: (h) => (h.toLowerCase() === "retry-after" ? headerValue : null) },
  });
  await assert.rejects(
    fetchUniversalLinks(trackUri(84), storage, fetch429, { nowMs: 10_000, forceRefresh: true }),
    /300s/,
  );
  await assert.rejects(
    fetchUniversalLinks(trackUri(85), storage, fetchOk, { nowMs: 10_000 + 299_000 }),
    /429|wait 1s/i,
  );
  await fetchUniversalLinks(trackUri(85), storage, fetchOk, { nowMs: 10_000 + 301_000 });

  headerValue = "-5";
  await assert.rejects(
    fetchUniversalLinks(trackUri(86), storage, fetch429, { nowMs: 400_000, forceRefresh: true }),
    /30s/,
  );
  await assert.rejects(
    fetchUniversalLinks(trackUri(87), storage, fetchOk, { nowMs: 400_000 + 29_000 }),
    /429|wait 1s/i,
  );
  await fetchUniversalLinks(trackUri(87), storage, fetchOk, { nowMs: 400_000 + 31_000 });
  resetUniversalLinksCooldownForTest();
});

test("Regression: MusicBrainz rejects malformed HTTP 200 and isolates in-flight cancellation, and overrides reject prototype keys", async () => {
  let resolveSlow;
  let markStarted;
  const requestStarted = new Promise((resolve) => {
    markStarted = resolve;
  });
  const slowResponse = new Promise((resolve) => {
    resolveSlow = resolve;
  });
  const mb = new MusicBrainz(
    async (url) => {
      if (url.includes("USRC18888888")) {
        return {}; // Malformed HTTP 200 missing recordings array
      }
      if (url.includes("USRC17777777")) {
        markStarted();
        return await slowResponse;
      }
      throw new Error("unexpected url");
    },
    memStorage(),
    { now: Date.now, wait: async () => {} },
  );

  await assert.rejects(mb.recordingByIsrc("USRC18888888"), /invalid ISRC response/i);

  const jobA = { cancelled: false };
  const jobB = { cancelled: false };
  const pA = mb.recordingByIsrc("USRC17777777", jobA);
  const pB = mb.recordingByIsrc("USRC17777777", jobB);
  await requestStarted;
  jobA.cancelled = true;
  resolveSlow({
    recordings: [{ id: "55555555-5555-5555-5555-555555555555", title: "Shared Song", "artist-credit": [{ name: "Artist" }], releases: [{}] }],
  });

  await assert.rejects(pA, /cancelled/i);
  const resB = await pB;
  assert.equal(resB.found, true);
  assert.equal(resB.recordings[0].title, "Shared Song");

  const store = new RecordingOverrideStore(memStorage());
  for (const protoKey of ["toString", "constructor", "__proto__"]) {
    assert.throws(
      () => store.setPlatformOverride(trackUri(90), protoKey, "https://example.com/x"),
      /Unsupported external service platform/i,
    );
  }
});


test("Review: Web API relinking never attributes another recording's ISRC or explicitness to selection", async () => {
  const selected = trackUri(100);
  const returned = trackUri(101);
  const client = Object.create(DataClient.prototype);
  client.cache = { get: () => null, set: () => {}, save: () => {} };
  client.nativeTrack = client.rawMetadataTrack = async () => { throw new Error("unavailable"); };
  client.probeExtendedMetadata = async () => ({ entries: [] });
  client.webTrack = async () => ({
    uri: returned, title: "Different recording", artist: "Artist",
    isrc: "USABC1234567", explicit: true,
  });
  const identity = await client.recordingIdentity(selected);
  assert.equal(identity.uri, selected);
  assert.equal(identity.canonicalUri, returned);
  assert.equal(identity.isrc, "");
  assert.equal(identity.explicit, null);
  assert.notEqual(identity.title, "Different recording");
  assert.ok(identity.alternatives.includes(returned));
  assert.equal(classifyRecordingVariant(identity).isrc, "");
  assert.equal(buildIsrcReferenceLinks(identity).some((r) => r.id === "musicbrainz-isrc"), false);
});

test("Review: stale automatic links never cross recordings and cached credential URLs are discarded", async () => {
  resetUniversalLinksCooldownForTest();
  const a = trackUri(110), b = trackUri(111);
  const unrelated = { trackUri: a, pageUrl: "https://song.link/a", platforms: [
    { id: "youtube", url: "https://youtube.com/watch?v=A" },
  ] };
  const overrides = new RecordingOverrideStore(memStorage());
  overrides.setPlatformOverride(b, "tidal", "https://tidal.com/browse/track/2");
  const effective = resolveEffectiveExternalLinks(b, unrelated, overrides);
  assert.equal(effective.pageUrl, "");
  assert.deepEqual(effective.platforms.map((p) => p.id), ["tidal"]);
  const storage = memStorage();
  const legacyKey = `@suite/songlink-cache-v1:https://open.spotify.com/track/${id(110)}`;
  storage.set(legacyKey, { savedAt: 1000, data: {
    pageUrl: "https://user:pass@song.link/a",
    platforms: [
      { id: "youtube", label: "YouTube", url: "https://user:pass@youtube.com/x" },
      { id: "tidal", label: "TIDAL", url: "https://tidal.com/browse/track/1" },
    ],
  } });
  const result = await fetchUniversalLinks(a, storage, async () => { throw Error("unexpected fetch"); }, { nowMs: 1500 });
  assert.equal(result.pageUrl, "");
  assert.deepEqual(result.platforms.map((p) => p.id), ["tidal"]);
  assert.equal(result.platforms[0].matchStatus, "unverified");
  assert.equal(storage.get("@suite/songlink-lru-v1").entries[a].data.pageUrl, "");
  assert.equal(storage.get(legacyKey), null);
});

test("Retired Song.link API defaults to the public Odesli page without fetching or caching fabricated matches", async () => {
  const a = trackUri(141), b = trackUri(142);
  const storage = memStorage();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = () => assert.fail("The public page route must never call the retired API");
  try {
    const first = await fetchUniversalLinks(a, storage);
    assert.deepEqual(first, { pageUrl: `https://odesli.co/embed?url=${encodeURIComponent(a)}`, platforms: [], fromCache: false, publicPageOnly: true });
    assert.equal(storage.get("@suite/songlink-lru-v1"), null);
    assert.equal(songlinkPageUrl("https://open.spotify.com/track/" + id(141) + "?si=private"), first.pageUrl);
    assert.equal(songlinkPageUrl("https://example.org/track/" + id(141)), "");
    const legacyKey = `@suite/songlink-cache-v1:https://open.spotify.com/track/${id(141)}`;
    storage.set(legacyKey, { savedAt: 1000, data: { pageUrl: "https://song.link/old", platforms: [
      { id: "tidal", url: "https://tidal.com/browse/track/123", matchedTitle: "Song", matchedArtist: "Artist" },
      { id: "youtube", url: "https://user:password@youtube.com/track" },
    ] } });
    const cached = await fetchUniversalLinks(a, storage, null, { nowMs: 1500, sourceTrack: { title: "Song", artist: "Artist" } });
    assert.equal(cached.pageUrl, first.pageUrl);
    assert.equal(cached.fromCache, true);
    assert.equal(cached.platforms.length, 1);
    assert.equal(cached.platforms[0].matchStatus, "metadata_match");
    const other = await fetchUniversalLinks(b, storage, null, { nowMs: 1500 });
    assert.equal(other.pageUrl, `https://odesli.co/embed?url=${encodeURIComponent(b)}`);
    assert.deepEqual(other.platforms, []);
    assert.equal((await fetchUniversalLinks(a, storage, null, { nowMs: 8 * 86400000 })).fromCache, false);
    await assert.rejects(fetchUniversalLinks(a, storage, null, { job: { cancelled: true } }), /cancelled/i);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("Review: Song.link title-only, artist-only and no source attribution remain unverified", () => {
  const source = { uri: trackUri(120), title: "Track", artist: "Artist" };
  const payload = {
    linksByPlatform: { youtube: { url: "https://youtube.com/watch?v=x", entityUniqueId: "X" } },
    entitiesByUniqueId: { X: { title: "Track" } },
  };
  assert.equal(extractPlatformLinks(payload, source).platforms[0].matchStatus, "unverified");
  payload.entitiesByUniqueId.X = { artistName: "Artist" };
  assert.equal(extractPlatformLinks(payload, source).platforms[0].matchStatus, "unverified");
  payload.entitiesByUniqueId.X = { title: "Track", artistName: "Artist" };
  assert.equal(extractPlatformLinks(payload, { title: "Track" }).platforms[0].matchStatus, "unverified");
  assert.equal(extractPlatformLinks(payload, source).platforms[0].matchStatus, "metadata_match");
});

test("Review: cancelled late Song.link 429 starts cooldown at response time", async () => {
  resetUniversalLinksCooldownForTest();
  const job = { cancelled: false };
  let now = 1000;
  let requests = 0;
  const fetcher = async () => {
    requests++;
    job.cancelled = true;
    now += 25000;
    return { status: 429, headers: { get: () => "60" } };
  };
  await assert.rejects(fetchUniversalLinks(trackUri(130), null, fetcher, { job, clock: () => now }), /cancelled/i);
  now += 1000;
  await assert.rejects(fetchUniversalLinks(trackUri(131), null, fetcher, { clock: () => now }), /wait 59s/i);
  assert.equal(requests, 1);
  resetUniversalLinksCooldownForTest();
});

test("Review: malformed MusicBrainz recording rows reject rather than establish not_found", async () => {
  const cache = { get: () => null, set: () => assert.fail("Malformed result cached") };
  for (const recordings of [[{ id: "not-a-uuid", title: "Track" }],
    [{ id: "44444444-4444-4444-4444-444444444444", title: "" }]]) {
    const mb = new MusicBrainz(async () => ({ recordings }), cache);
    await assert.rejects(mb.recordingByIsrc("USABC1234567"), /invalid recording|incomplete recording/i);
  }
});

test("Genius meaning: conservative title/artist matching, cover/remaster/ambiguous rejection, and confidence score", async () => {
  resetGeniusSessionStateForTest();
  const track = {
    uri: trackUri(201),
    title: "Never Gonna Give You Up",
    artist: "Rick Astley",
    artists: [{ name: "Rick Astley" }],
  };

  // Exact match succeeds with high confidence
  const goodScore = scoreGeniusHit(track, {
    type: "song",
    result: {
      id: 84851,
      title: "Never Gonna Give You Up",
      primary_artist: { name: "Rick Astley" },
      url: "https://genius.com/Rick-astley-never-gonna-give-you-up-lyrics",
    },
  });
  assert.equal(goodScore.accepted, true);
  assert.equal(goodScore.confidence, 1);

  // Featured artist stripping still matches conservatively
  const featScore = scoreGeniusHit(
    { title: "Starboy (feat. Daft Punk)", artist: "The Weeknd", artists: [{ name: "The Weeknd" }, { name: "Daft Punk" }] },
    {
      type: "song",
      result: {
        id: 2854695,
        title: "Starboy",
        primary_artist: { name: "The Weeknd" },
        artist_names: "The Weeknd (Ft. Daft Punk)",
        url: "https://genius.com/The-weeknd-starboy-lyrics",
      },
    },
  );
  assert.equal(featScore.accepted, true);
  assert.ok(featScore.confidence >= 0.9);

  // Wrong artist, Genius meta account, cover, and remaster mismatches are rejected
  assert.equal(
    scoreGeniusHit(track, {
      type: "song",
      result: { id: 101, title: "Never Gonna Give You Up", primary_artist: { name: "Barry White" } },
    }).accepted,
    false,
  );
  assert.equal(
    scoreGeniusHit(track, {
      type: "song",
      result: { id: 102, title: "Never Gonna Give You Up", primary_artist: { name: "Genius English Translations" } },
    }).reason,
    "meta_artist_rejected",
  );
  assert.equal(
    scoreGeniusHit(track, {
      type: "song",
      result: { id: 103, title: "Never Gonna Give You Up (Acoustic Cover)", primary_artist: { name: "Rick Astley" } },
    }).reason,
    "cover_mismatch",
  );
  assert.equal(
    scoreGeniusHit(
      { title: "Time", artist: "Pink Floyd" },
      {
        type: "song",
        result: { id: 104, title: "Time (2023 Remaster)", primary_artist: { name: "Pink Floyd" } },
      },
    ).reason,
    "remaster_mismatch",
  );
  assert.equal(
    scoreGeniusHit(
      { title: "Time (2011 Remaster)", artist: "Pink Floyd" },
      {
        type: "song",
        result: { id: 105, title: "Time (2023 Remaster)", primary_artist: { name: "Pink Floyd" } },
      },
    ).reason,
    "remaster_year_mismatch",
  );

  // Ambiguous tie between two close Genius hits is rejected rather than guessing
  const ambiguousRes = await findSong(
    { title: "Time", artist: "Pink Floyd" },
    {
      token: "test-genius-token",
      fetchImpl: async () => ({
        ok: true,
        status: 200,
        headers: { get: () => null },
        json: async () => ({
          meta: { status: 200 },
          response: {
            hits: [
              { type: "song", result: { id: 501, title: "Time", primary_artist: { name: "Pink Floyd" }, url: "https://genius.com/Pink-floyd-time-lyrics" } },
              { type: "song", result: { id: 502, title: "Time", primary_artist: { name: "Pink Floyd" }, url: "https://genius.com/Pink-floyd-time-alt-lyrics" } },
            ],
          },
        }),
      }),
    },
  );
  assert.equal(ambiguousRes.ok, false);
  assert.equal(ambiguousRes.status, "ambiguous");
  assert.equal(ambiguousRes.reason, "ambiguous_match");
  assert.equal(ambiguousRes.candidates.length, 2);
  assert.ok(ambiguousRes.fallbackUrl.startsWith("https://genius.com/search?q="));
  resetGeniusSessionStateForTest();
});

test("Genius meaning: manual song ID/URL correction, unsafe URL rejection, story + community annotation filtering & labeling", async () => {
  resetGeniusSessionStateForTest();

  // Manual parser accepts numeric ID, song URL, and Genius page URL; rejects non-HTTPS/non-Genius
  assert.equal(parseManualGeniusInput("378195").songId, 378195);
  assert.equal(parseManualGeniusInput("https://genius.com/songs/378195").songId, 378195);
  assert.equal(parseManualGeniusInput("https://genius.com/Rick-astley-never-gonna-give-you-up-lyrics").kind, "page_url");
  assert.equal(parseManualGeniusInput("javascript:alert(1)").valid, false);
  assert.equal(parseManualGeniusInput("http://genius.com/songs/378195").valid, false);
  assert.equal(parseManualGeniusInput("https://evil.example/songs/378195").valid, false);
  assert.equal(parseManualGeniusInput("https://user:pass@genius.com/songs/378195").valid, false);

  // Annotation filtering: drops empty bodies & votes <= -2, keeps votes >= -1, NEVER labels "verified"
  const parsedAnns = parseCommunityAnnotations([
    {
      id: 1,
      fragment: "We're no strangers to love",
      url: "https://genius.com/1",
      annotations: [
        { id: 10, body: { plain: "Opening hook referencing classic pop vows." }, votes_total: 14, verified: true },
        { id: 11, body: { plain: "   " }, votes_total: 99, verified: true },
        { id: 12, body: { plain: "Downvoted bad take" }, votes_total: -2, verified: false },
        { id: 13, body: { plain: "Strongly downvoted take" }, votes_total: -7, verified: true },
        { id: 14, body: { plain: "Borderline note kept at -1" }, votes_total: -1, verified: false },
      ],
    },
  ]);
  assert.equal(parsedAnns.annotationsLabel, COMMUNITY_ANNOTATIONS_LABEL);
  assert.equal(parsedAnns.annotations.length, 2);
  assert.equal(parsedAnns.filteredCount, 3);
  assert.deepEqual(parsedAnns.annotations.map((a) => a.id), ["10", "14"]);
  for (const ann of parsedAnns.annotations) {
    assert.equal(ann.label, "Community annotations");
    assert.equal("verified" in ann, false);
    assert.equal(/verified/i.test(JSON.stringify(ann)), false);
  }
  assert.equal(/verified/i.test(GENIUS_ATTRIBUTION), false);

  // Manual song ID bypasses /search and calls /songs/{id}?text_format=plain and /referents?song_id={id}&text_format=plain
  const requestedUrls = [];
  const fakeFetch = async (url, init) => {
    requestedUrls.push(url);
    assert.equal(init.redirect, "error");
    assert.equal(init.headers.Authorization, "Bearer test-tok");
    if (url.includes("/songs/378195?text_format=plain")) {
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        json: async () => ({
          meta: { status: 200 },
          response: {
            song: {
              id: 378195,
              title: "Time",
              primary_artist: { name: "Pink Floyd" },
              url: "https://genius.com/Pink-floyd-time-lyrics",
              description: { plain: "Written about the passage of time and mortality." },
            },
          },
        }),
      };
    }
    if (url.includes("/referents?song_id=378195&text_format=plain")) {
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        json: async () => ({
          meta: { status: 200 },
          response: {
            referents: [
              {
                id: 901,
                fragment: "Ticking away the moments",
                annotations: [
                  { id: 9001, body: { plain: "Intro clocks were recorded in an antique shop." }, votes_total: 42, verified: true },
                  { id: 9002, body: { plain: "Spam note" }, votes_total: -3, verified: false },
                ],
              },
            ],
          },
        }),
      };
    }
    throw new Error(`Unexpected Genius URL: ${url}`);
  };

  const meaning = await getMeaning(
    { title: "Time (2011 Remaster)", artist: "Pink Floyd" },
    { token: "test-tok", manualUrl: "https://genius.com/songs/378195", fetchImpl: fakeFetch },
  );
  assert.equal(meaning.ok, true);
  assert.equal(meaning.matchSource, "manual");
  assert.equal(meaning.confidence, 1);
  assert.equal(meaning.story, "Written about the passage of time and mortality.");
  assert.equal(meaning.annotationsLabel, "Community annotations");
  assert.equal(meaning.annotations.length, 1);
  assert.equal(meaning.filteredAnnotationCount, 1);
  assert.equal(requestedUrls.some((u) => u.includes("/search")), false);
  assert.equal(requestedUrls.length, 2);
  assert.equal(/verified/i.test(JSON.stringify(meaning)), false);

  // Manual page URL resolves via /search matching exact path
  let searchHitCalled = false;
  const pageRes = await findSong(
    { title: "Different Title", artist: "Someone" },
    {
      token: "test-tok",
      manualUrl: "https://genius.com/Pink-floyd-time-lyrics",
      fetchImpl: async (url) => {
        if (url.includes("/search?q=")) {
          searchHitCalled = true;
          return {
            ok: true,
            status: 200,
            headers: { get: () => null },
            json: async () => ({
              meta: { status: 200 },
              response: {
                hits: [
                  {
                    type: "song",
                    result: {
                      id: 378195,
                      title: "Time",
                      primary_artist: { name: "Pink Floyd" },
                      path: "/Pink-floyd-time-lyrics",
                      url: "https://genius.com/Pink-floyd-time-lyrics",
                    },
                  },
                ],
              },
            }),
          };
        }
        throw new Error(`Unexpected URL: ${url}`);
      },
    },
  );
  assert.equal(searchHitCalled, true);
  assert.equal(pageRes.ok, true);
  assert.equal(pageRes.song.id, 378195);
  assert.equal(pageRes.matchSource, "manual");
  resetGeniusSessionStateForTest();
});

test("Genius meaning: missing-token, bridge status helper, 429 cooldown, offline, and malformed JSON fall back cleanly to Genius URL", async () => {
  resetGeniusSessionStateForTest();
  const track = { title: "Everlong", artist: "Foo Fighters" };
  const expectedSearchUrl = buildGeniusSearchUrl(track);
  assert.equal(expectedSearchUrl, "https://genius.com/search?q=Everlong%20Foo%20Fighters");

  // Bridge helper gracefully degrades when absent or throwing
  assert.deepEqual(await readGeniusBridgeStatus(null), { available: false, enabled: false, hasToken: false });
  assert.deepEqual(
    await readGeniusBridgeStatus({ Genius: { getConfig: async () => { throw new Error("NoSuchMethod"); } } }),
    { available: false, enabled: false, hasToken: false },
  );
  const bridgeStatus = await readGeniusBridgeStatus({
    Genius: { getConfig: async () => ({ enabled: true, hasToken: true, token: "secret-should-not-leak" }) },
  });
  assert.deepEqual(bridgeStatus, { available: true, enabled: true, hasToken: true });
  assert.equal("token" in bridgeStatus, false);

  // Missing token / unconfigured -> zero network calls, fallback URL returned
  let calls = 0;
  const unconfigured = await getMeaning(track, {
    token: "",
    fetchImpl: async () => {
      calls += 1;
      throw new Error("Should not fetch without token");
    },
  });
  assert.equal(unconfigured.ok, false);
  assert.equal(unconfigured.status, "unconfigured");
  assert.equal(unconfigured.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 0);

  // Disabled via bridge -> zero network calls
  const disabled = await getMeaning(track, {
    api: { Genius: { getConfig: async () => ({ enabled: false, hasToken: true, token: "tok" }) } },
    fetchImpl: async () => {
      calls += 1;
      throw new Error("Should not fetch when disabled");
    },
  });
  assert.equal(disabled.ok, false);
  assert.equal(disabled.status, "disabled");
  assert.equal(disabled.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 0);

  // 429 triggers session cooldown and blocks follow-up network calls until retry-after elapses
  let now = 100_000;
  const rateLimited = await getMeaning(track, {
    token: "tok",
    clock: () => now,
    fetchImpl: async () => {
      calls += 1;
      return {
        ok: false,
        status: 429,
        headers: { get: (h) => (h.toLowerCase() === "retry-after" ? "25" : null) },
      };
    },
  });
  assert.equal(rateLimited.ok, false);
  assert.equal(rateLimited.status, "rate_limited");
  assert.equal(rateLimited.retryAfterSeconds, 25);
  assert.equal(rateLimited.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 1);

  now += 5000;
  const duringCooldown = await getMeaning(track, {
    token: "tok",
    clock: () => now,
    fetchImpl: async () => {
      calls += 1;
      throw new Error("Should not call network during cooldown");
    },
  });
  assert.equal(duringCooldown.ok, false);
  assert.equal(duringCooldown.status, "rate_limited");
  assert.equal(duringCooldown.retryAfterSeconds, 20);
  assert.equal(duringCooldown.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 1);

  // After cooldown expires, malformed JSON falls back cleanly to Genius URL and sets transient cooldown
  now += 30_000;
  const malformed = await getMeaning(track, {
    token: "tok",
    clock: () => now,
    transientCooldownMs: 10_000,
    fetchImpl: async () => {
      calls += 1;
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        json: async () => {
          throw new SyntaxError("Unexpected token <");
        },
      };
    },
  });
  assert.equal(malformed.ok, false);
  assert.equal(malformed.status, "malformed_response");
  assert.equal(malformed.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 2);

  // Offline / network throw after transient cooldown expires falls back cleanly
  now += 15_000;
  const offline = await getMeaning(track, {
    token: "tok",
    clock: () => now,
    fetchImpl: async () => {
      calls += 1;
      throw new Error("ENOTFOUND");
    },
  });
  assert.equal(offline.ok, false);
  assert.equal(offline.status, "offline");
  assert.equal(offline.fallbackUrl, expectedSearchUrl);
  assert.equal(calls, 3);
  resetGeniusSessionStateForTest();
});

test("Genius meaning: bounded in-memory LRU cache stays <= 64 entries and evicts least-recently-used", async () => {
  resetGeniusSessionStateForTest();
  let fetchCalls = 0;
  let now = 500_000;
  const mockFetch = async (url) => {
    fetchCalls += 1;
    const songMatch = /\/songs\/(\d+)/.exec(url);
    if (songMatch) {
      const idNum = Number(songMatch[1]);
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        json: async () => ({
          meta: { status: 200 },
          response: {
            song: {
              id: idNum,
              title: `Song ${idNum}`,
              primary_artist: { name: "Artist" },
              url: `https://genius.com/songs/${idNum}`,
              description: { plain: idNum === 1 ? "?" : `Story for ${idNum}` },
            },
          },
        }),
      };
    }
    return {
      ok: true,
      status: 200,
      headers: { get: () => null },
      json: async () => ({ meta: { status: 200 }, response: { referents: [] } }),
    };
  };

  // Fill 70 distinct songs even with maxCacheEntries > 64 requested -> hard-capped at 64
  for (let i = 1; i <= 70; i++) {
    now += 10;
    const res = await getMeaning(
      { songId: i, title: `Song ${i}`, artist: "Artist" },
      { token: "tok", clock: () => now, maxCacheEntries: 200, fetchImpl: mockFetch },
    );
    assert.equal(res.ok, true);
    assert.equal(res.fromCache, false);
    if (i === 1) assert.equal(res.story, ""); // Genius "?" placeholder stripped
  }
  assert.equal(getGeniusCacheSize(), 64);

  // Song 70 should be cached (0 network calls); Song 1 was evicted
  const callsBeforeCachedRead = fetchCalls;
  const cached70 = await getMeaning(
    { songId: 70, title: "Song 70", artist: "Artist" },
    { token: "tok", clock: () => now + 10, fetchImpl: mockFetch },
  );
  assert.equal(cached70.fromCache, true);
  assert.equal(fetchCalls, callsBeforeCachedRead);

  // LRU refresh test with maxCacheEntries = 2
  clearGeniusCacheForTest();
  await getMeaning({ songId: 1001 }, { token: "tok", clock: () => now, maxCacheEntries: 2, fetchImpl: mockFetch });
  await getMeaning({ songId: 1002 }, { token: "tok", clock: () => now + 1, maxCacheEntries: 2, fetchImpl: mockFetch });
  // Touch 1001 to make it most recently used
  const hit1001 = await getMeaning({ songId: 1001 }, { token: "tok", clock: () => now + 2, maxCacheEntries: 2, fetchImpl: mockFetch });
  assert.equal(hit1001.fromCache, true);
  // Insert 1003 -> should evict 1002, keeping 1001 and 1003
  await getMeaning({ songId: 1003 }, { token: "tok", clock: () => now + 3, maxCacheEntries: 2, fetchImpl: mockFetch });
  assert.equal(getGeniusCacheSize(), 2);
  const stillCached1001 = await getMeaning({ songId: 1001 }, { token: "tok", clock: () => now + 4, maxCacheEntries: 2, fetchImpl: mockFetch });
  assert.equal(stillCached1001.fromCache, true);
  const evicted1002 = await getMeaning({ songId: 1002 }, { token: "tok", clock: () => now + 5, maxCacheEntries: 2, fetchImpl: mockFetch });
  assert.equal(evicted1002.fromCache, false);

  resetGeniusSessionStateForTest();
});

test("Genius Item 24 regression: works in VM sandbox without structuredClone, handles Storage @genius/config bridge & redirect fallback, and redacts errors", async () => {
  resetGeniusSessionStateForTest();
  const originalStructuredClone = globalThis.structuredClone;
  try {
    // Simulate API-2 Node VM sandbox where structuredClone is not exposed on globalThis
    Object.defineProperty(globalThis, "structuredClone", {
      value: undefined,
      configurable: true,
      writable: true,
    });

    const storageMap = new Map([
      [
        "@genius/config",
        JSON.stringify({
          available: true,
          enabled: true,
          hasToken: true,
          token: "sandbox_genius_token_secret_999",
        }),
      ],
      [
        "@genius/status",
        JSON.stringify({
          available: true,
          enabled: true,
          hasToken: true,
        }),
      ],
    ]);
    const bridgeApi = {
      Platform: {
        Storage: {
          get: (key) => (storageMap.has(key) ? JSON.parse(storageMap.get(key)) : null),
        },
      },
    };

    const statusOnly = await readGeniusBridgeStatus(bridgeApi);
    assert.deepEqual(statusOnly, { available: true, enabled: true, hasToken: true });
    const withTok = await readGeniusBridgeStatus(bridgeApi, { includeToken: true });
    assert.equal(withTok.token, "sandbox_genius_token_secret_999");

    // Simulate a QuickJS/host fetch that throws TypeError when redirect:"error" is passed
    let calls = 0;
    const compatFetch = async (url, init = {}) => {
      if (init.redirect === "error") {
        throw new TypeError("Unsupported fetch option: redirect");
      }
      calls += 1;
      assert.equal(init.headers?.Authorization, "Bearer sandbox_genius_token_secret_999");
      if (url.includes("/search?")) {
        return {
          ok: true,
          status: 200,
          url,
          redirected: false,
          headers: { get: () => null },
          json: async () => ({
            response: {
              hits: [
                {
                  type: "song",
                  result: {
                    id: 4242,
                    title: "Sandbox Song",
                    primary_artist: { name: "Sandbox Artist" },
                    url: "https://genius.com/Sandbox-artist-sandbox-song-lyrics",
                    path: "/Sandbox-artist-sandbox-song-lyrics",
                  },
                },
              ],
            },
          }),
        };
      }
      if (url.includes("/songs/4242")) {
        return {
          ok: true,
          status: 200,
          url,
          redirected: false,
          headers: { get: () => null },
          json: async () => ({
            response: {
              song: {
                id: 4242,
                title: "Sandbox Song",
                primary_artist: { name: "Sandbox Artist" },
                url: "https://genius.com/Sandbox-artist-sandbox-song-lyrics",
                description: { plain: "Loaded cleanly without structuredClone." },
              },
            },
          }),
        };
      }
      return {
        ok: true,
        status: 200,
        url,
        redirected: false,
        headers: { get: () => null },
        json: async () => ({
          response: {
            referents: [
              {
                id: 1,
                song_id: 4242,
                fragment: "Line one",
                annotations: [{ id: 10, votes_total: 3, body: { plain: "Community note" } }],
              },
            ],
          },
        }),
      };
    };

    const res = await getMeaning(
      { title: "Sandbox Song", artist: "Sandbox Artist" },
      { api: bridgeApi, fetchImpl: compatFetch },
    );
    assert.equal(res.ok, true);
    assert.equal(res.story, "Loaded cleanly without structuredClone.");
    assert.equal(res.annotations.length, 1);
    assert.equal(res.annotationsLabel, "Community annotations");
    assert.equal(calls, 3);

    // Second call hits cache without structuredClone and without hitting network
    const cached = await getMeaning(
      { title: "Sandbox Song", artist: "Sandbox Artist" },
      { api: bridgeApi, fetchImpl: compatFetch },
    );
    assert.equal(cached.ok, true);
    assert.equal(cached.fromCache, true);
    assert.equal(calls, 3);

    // Error redaction strips Bearer and token values
    const redacted = redactGeniusErrorText(
      "Failed with Authorization: Bearer secret_abc123 and genius_token=secret_xyz987",
    );
    assert.equal(redacted.includes("secret_abc123"), false);
    assert.equal(redacted.includes("secret_xyz987"), false);
    assert.equal(redacted.includes("[REDACTED]"), true);
  } finally {
    Object.defineProperty(globalThis, "structuredClone", {
      value: originalStructuredClone,
      configurable: true,
      writable: true,
    });
    resetGeniusSessionStateForTest();
  }
});
