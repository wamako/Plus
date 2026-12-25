import test from "node:test";
import assert from "node:assert/strict";
import { Cache, makeHttp, RequestError } from "../shared/net.mjs";
import {
  MusicBrainz,
  extractSpotifyArtistId,
  releaseArtUrls,
} from "../shared/musicbrainz.mjs";
import {
  OPEN_KNOWLEDGE_CACHE_KEY,
  OPEN_KNOWLEDGE_USER_AGENT,
  OpenKnowledgeClient,
  WIKIPEDIA_ATTRIBUTION,
  lookupAlbumLore,
  lookupArtistLore,
  resetOpenKnowledgeCooldownForTest,
} from "../shared/open-knowledge.mjs";
import {
  FRESH_RELEASES_TTL_MS,
  MAX_WATCHLIST_ARTISTS,
  WatchlistStore,
  fetchFreshReleases,
  matchWatchlistReleases,
  resetFreshReleasesCooldownForTest,
} from "../shared/release-watchlist.mjs";

function makeMemoryStorage(initial = {}) {
  const map = new Map(Object.entries(initial));
  return {
    get(key) {
      return map.has(key) ? structuredClone(map.get(key)) : undefined;
    },
    set(key, value) {
      map.set(key, structuredClone(value));
    },
    remove(key) {
      map.delete(key);
    },
    raw() {
      return map;
    },
  };
}

function makeHeaders(obj = {}) {
  const lower = Object.fromEntries(
    Object.entries(obj).map(([k, v]) => [k.toLowerCase(), String(v)]),
  );
  return {
    get(name) {
      return Object.prototype.hasOwnProperty.call(lower, String(name).toLowerCase())
        ? lower[String(name).toLowerCase()]
        : null;
    },
  };
}

function makeJsonResponse(status, body, headers = {}) {
  return {
    status,
    headers: makeHeaders(headers),
    async json() {
      return body;
    },
    async arrayBuffer() {
      return new ArrayBuffer(0);
    },
  };
}

const MBID_REC = "11111111-2222-3333-4444-555555555555";
const MBID_A = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
const MBID_B = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff";
const MBID_C = "cccccccc-dddd-eeee-ffff-000000000000";
const MBID_D = "dddddddd-eeee-ffff-0000-111111111111";
const MBID_E = "eeeeeeee-ffff-0000-1111-222222222222";
const MBID_F = "ffffffff-0000-1111-2222-333333333333";
const MBID_REL = "12345678-1234-1234-1234-1234567890ab";
const MBID_RG = "87654321-4321-4321-4321-ba0987654321";
const SP_ARTIST = "4Z8W4fKeB5YxbusRsdQVPb";
const SP_ALBUM = "6dVIqQ8qmQ5GBnJ9shOYGE";

test("net.mjs allowlist accepts new HTTPS hosts, rejects unsafe URLs, and invokes onHeaders", async () => {
  const seen = [];
  const fetcher = async (url, init) => {
    seen.push({ url, init });
    return makeJsonResponse(200, { ok: true }, { "X-RateLimit-Remaining": "7" });
  };
  const http = makeHttp(fetcher);

  for (const url of [
    "https://www.wikidata.org/w/api.php?action=query&format=json",
    "https://en.wikipedia.org/api/rest_v1/page/summary/Radiohead",
    "https://api.listenbrainz.org/1/explore/fresh-releases/",
  ]) {
    let capturedHeaders = null;
    const body = await http(url, {
      onHeaders(headers, status) {
        capturedHeaders = { remaining: headers.get("X-RateLimit-Remaining"), status };
      },
    });
    assert.deepEqual(body, { ok: true });
    assert.deepEqual(capturedHeaders, { remaining: "7", status: 200 });
  }

  for (const call of seen) {
    assert.equal(call.init.redirect, "error");
    assert.equal("onHeaders" in call.init, false);
  }

  for (const bad of [
    "http://www.wikidata.org/w/api.php",
    "https://coverartarchive.org/release/123",
    "https://query.wikidata.org/sparql",
    "https://evil.example/api",
    "https://user:pass@en.wikipedia.org/api/rest_v1/page/summary/Test",
  ]) {
    await assert.rejects(() => http(bad), /not allowed/i);
  }
});

test("MusicBrainz.recordingRelationships groups buckets, drops invalid MBIDs, spaces >= 1100ms, caches 7d/24h, cancels", async () => {
  let now = 10000;
  const waits = [];
  const calls = [];
  const storage = makeMemoryStorage();
  const cache = new Cache(storage, "mb-test");
  let saveCalls = 0;
  const origSave = cache.save.bind(cache);
  cache.save = () => {
    saveCalls++;
    origSave();
  };
  const request = async (url, opts) => {
    calls.push({ url, opts, at: now });
    if (url.includes(MBID_F)) {
      throw new RequestError("musicbrainz.org returned HTTP 404.", 404);
    }
    return {
      id: MBID_REC,
      title: "Main Track",
      relations: [
        { type: "samples material", direction: "forward", recording: { id: MBID_A, title: "Source A" } },
        { type: "samples material", direction: "forward", recording: { id: MBID_A, title: "Duplicate A" } },
        { type: "samples from", direction: "backward", recording: { id: MBID_B, title: "Derived B" } },
        { type: "cover", direction: "forward", work: { id: MBID_C, title: "Original Work C" } },
        { type: "performance", direction: "backward", attributes: ["Cover"], recording: { id: MBID_D, title: "Cover D" } },
        { type: "remix", direction: "forward", recording: { id: MBID_E, title: "Remix Target E" } },
        { type: "remixes", direction: "backward", recording: { id: MBID_A, title: "Remixed By A" } },
        { type: "samples material", direction: "forward", recording: { id: "not-a-valid-mbid", title: "Bad" } },
      ],
      releases: [
        { id: MBID_REL, title: "Album One", date: "2020-05-01", country: "US" },
        { id: MBID_REL, title: "Album One Dup", date: "2020-05-01", country: "US" },
        { id: "bad-rel", title: "Bad Rel" },
      ],
    };
  };
  const clock = {
    now: () => now,
    wait: async (ms) => {
      waits.push(ms);
      now += ms;
    },
  };
  const mb = new MusicBrainz(request, cache, clock);

  const res = await mb.recordingRelationships(MBID_REC);
  assert.equal(res.found, true);
  assert.equal(res.fromCache, false);
  assert.equal(calls[0].opts.headers["User-Agent"], "SpotifyPlusLocalExtensions/0.3.4 (https://github.com/wamako/Plus)");
  assert.deepEqual(res.samples.map((x) => x.mbid), [MBID_A]);
  assert.deepEqual(res.sampledBy.map((x) => x.mbid), [MBID_B]);
  assert.deepEqual(res.covers.map((x) => x.mbid), [MBID_C]);
  assert.deepEqual(res.coveredBy.map((x) => x.mbid), [MBID_D]);
  assert.deepEqual(res.remixes.map((x) => x.mbid), [MBID_E]);
  assert.deepEqual(res.remixedBy.map((x) => x.mbid), [MBID_A]);
  assert.equal(res.releases.length, 1);
  assert.equal(res.releaseArt.front1200, `https://coverartarchive.org/release/${MBID_REL}/front-1200`);
  assert.equal(res.releaseArt.back1200, `https://coverartarchive.org/release/${MBID_REL}/back-1200`);

  // Cache hit returns fromCache: true with zero extra calls
  const hit = await mb.recordingRelationships(MBID_REC);
  assert.equal(hit.fromCache, true);
  assert.equal(calls.length, 1);
  assert.equal(saveCalls, 1);

  // 404 miss enforces >= 1100 ms spacing and caches for 24h
  const miss = await mb.recordingRelationships(MBID_F);
  assert.equal(miss.found, false);
  assert.equal(miss.reason, "not_found");
  assert.equal(calls.length, 2);
  assert.equal(saveCalls, 2);
  assert.ok(waits.some((w) => w >= 1100));
  assert.ok(calls[1].at - calls[0].at >= 1100);

  const missCached = await mb.recordingRelationships(MBID_F);
  assert.equal(missCached.found, false);
  assert.equal(missCached.fromCache, true);
  assert.equal(calls.length, 2);

  // Invalid MBID returns without network call
  const invalid = await mb.recordingRelationships("bad-id");
  assert.equal(invalid.reason, "invalid_mbid");
  assert.equal(calls.length, 2);

  // Cancellation aborts cleanly
  await assert.rejects(() => mb.recordingRelationships(MBID_A, { cancelled: true }), /cancelled/i);

  // Pure Cover Art Archive helper
  assert.equal(releaseArtUrls("invalid"), null);
  assert.deepEqual(releaseArtUrls(MBID_REL.toUpperCase()), {
    releaseMbid: MBID_REL,
    front1200: `https://coverartarchive.org/release/${MBID_REL}/front-1200`,
    back1200: `https://coverartarchive.org/release/${MBID_REL}/back-1200`,
    release: `https://coverartarchive.org/release/${MBID_REL}`,
  });
});

test("MusicBrainz.resolveArtistMbidBySpotifyId verifies url-rels and rejects homonyms", async () => {
  let now = 0;
  const cache = new Cache(makeMemoryStorage(), "mb-artist-test");
  const clock = { now: () => now, wait: async (ms) => { now += ms; } };
  const calls = [];
  const mb = new MusicBrainz(async (url) => {
    calls.push(url);
    if (url.includes("artist/?")) {
      return {
        count: 2,
        artists: [
          { id: MBID_A, name: "Echo", score: 100 },
          { id: MBID_B, name: "Echo", score: 100 },
        ],
      };
    }
    if (url.includes(MBID_A)) {
      return { id: MBID_A, name: "Echo", relations: [{ url: { resource: "https://open.spotify.com/artist/0000000000000000000000" } }] };
    }
    if (url.includes(MBID_B)) {
      return { id: MBID_B, name: "Echo", relations: [{ url: { resource: `https://open.spotify.com/artist/${SP_ARTIST}` } }] };
    }
    throw new Error("unexpected url");
  }, cache, clock);

  assert.equal(extractSpotifyArtistId(`spotify:artist:${SP_ARTIST}`), SP_ARTIST);
  assert.equal(extractSpotifyArtistId(`https://open.spotify.com/intl-en/artist/${SP_ARTIST}`), SP_ARTIST);

  const res = await mb.resolveArtistMbidBySpotifyId(`spotify:artist:${SP_ARTIST}`, "Echo");
  assert.equal(res.found, true);
  assert.equal(res.mbid, MBID_B);
  assert.equal(res.fromCache, false);

  const cached = await mb.resolveArtistMbidBySpotifyId(SP_ARTIST, "Echo");
  assert.equal(cached.fromCache, true);
  assert.equal(cached.mbid, MBID_B);
  assert.equal(calls.length, 3);

  // Common artist name (>100 search hits) falls back to direct url?resource= lookup
  const commonCalls = [];
  const mbCommon = new MusicBrainz(async (url) => {
    commonCalls.push(url);
    if (url.includes("artist/?")) {
      return { count: 250, artists: [] };
    }
    if (url.includes("url?resource=")) {
      return {
        relations: [{ artist: { id: MBID_C, name: "Love" } }],
      };
    }
    throw new Error("unexpected url");
  }, new Cache(makeMemoryStorage(), "mb-common-test"), clock);
  const commonRes = await mbCommon.resolveArtistMbidBySpotifyId(SP_ARTIST, "Love");
  assert.equal(commonRes.found, true);
  assert.equal(commonRes.mbid, MBID_C);
  assert.equal(commonCalls.length, 2);
});

test("open-knowledge.mjs resolves P1902/P2207 via wbgetentities claim verification, sanitizes URLs, caches LRU, honors 429", async () => {
  resetOpenKnowledgeCooldownForTest();
  let now = 1_000_000;
  const storage = makeMemoryStorage();
  const calls = [];
  const client = new OpenKnowledgeClient({
    storage,
    clock: { now: () => now },
    maxCacheEntries: 2,
    request: async (url, opts) => {
      calls.push({ url, opts });
      assert.equal(opts.headers["User-Agent"], OPEN_KNOWLEDGE_USER_AGENT);
      assert.equal(url.includes("wbsearchentities"), false);
      assert.equal(url.includes("query.wikidata.org/sparql"), false);

      if (url.includes(`haswbstatement%3AP1902%3D${SP_ARTIST}`)) {
        return { query: { search: [{ title: "Q44190" }] } };
      }
      if (url.includes("ids=Q44190")) {
        return {
          entities: {
            Q44190: {
              claims: {
                P1902: [{ mainsnak: { datavalue: { value: SP_ARTIST } } }],
                P434: [{ mainsnak: { datavalue: { value: MBID_A.toUpperCase() } } }],
              },
              sitelinks: { enwiki: { title: "Radiohead" } },
            },
          },
        };
      }
      if (url.includes(`haswbstatement%3AP434%3D${MBID_B}`)) {
        return { query: { search: [{ title: "Q99900" }] } };
      }
      if (url.includes("ids=Q99900")) {
        return {
          entities: {
            Q99900: {
              claims: { P434: [{ mainsnak: { datavalue: { value: MBID_B } } }] },
              sitelinks: { enwiki: { title: "Fallback Artist" } },
            },
          },
        };
      }
      if (url.includes("/page/summary/Fallback_Artist")) {
        return {
          title: "Fallback Artist",
          extract: "Verified via MusicBrainz P434 fallback.",
          content_urls: { desktop: { page: "https://en.wikipedia.org/wiki/Fallback_Artist" } },
        };
      }
      if (url.includes("/page/summary/Radiohead")) {
        return {
          title: "Radiohead",
          extract: "English rock band formed in Abingdon.",
          thumbnail: { source: "http://insecure.example/thumb.jpg" },
          content_urls: { desktop: { page: "https://en.wikipedia.org/wiki/Radiohead" } },
        };
      }
      if (url.includes(`haswbstatement%3AP2207%3D${SP_ALBUM}`)) {
        return { query: { search: [{ title: "Q191843" }] } };
      }
      if (url.includes("ids=Q191843")) {
        // Mismatched claim value must be rejected!
        return {
          entities: {
            Q191843: {
              claims: { P2207: [{ mainsnak: { datavalue: { value: "DIFFERENT_ID_123456789" } } }] },
              sitelinks: { enwiki: { title: "Wrong Album" } },
            },
          },
        };
      }
      if (url.includes("haswbstatement%3AP1902%3DrateLimitId00000000000")) {
        throw new RequestError("Provider rate limit. Retry after 45 seconds.", 429);
      }
      return { query: { search: [] } };
    },
  });

  const artist = await client.lookupArtistLore({ artistName: "Radiohead", spotifyArtistId: `spotify:artist:${SP_ARTIST}` });
  assert.equal(artist.found, true);
  assert.equal(artist.qid, "Q44190");
  assert.equal(artist.title, "Radiohead");
  assert.equal(artist.artistMbid, MBID_A);
  assert.equal(artist.thumbnailUrl, ""); // insecure http stripped
  assert.equal(artist.wikipediaUrl, "https://en.wikipedia.org/wiki/Radiohead");
  assert.equal(artist.attribution, WIKIPEDIA_ATTRIBUTION);
  assert.equal(artist.fromCache, false);

  const artistCached = await client.lookupArtistLore({ spotifyArtistId: SP_ARTIST });
  assert.equal(artistCached.fromCache, true);
  assert.equal(artistCached.artistMbid, MBID_A);
  assert.equal(calls.length, 3);

  // P1902 miss falls back to verified P434 MusicBrainz artist MBID
  const fallbackClient = new OpenKnowledgeClient({
    storage: makeMemoryStorage(),
    clock: { now: () => now },
    request: async (url) => {
      if (url.includes("haswbstatement%3AP1902%3D")) {
        return { query: { search: [] } };
      }
      if (url.includes(`haswbstatement%3AP434%3D${MBID_B}`)) {
        return { query: { search: [{ title: "Q99900" }] } };
      }
      if (url.includes("ids=Q99900")) {
        return {
          entities: {
            Q99900: {
              claims: { P434: [{ mainsnak: { datavalue: { value: MBID_B } } }] },
              sitelinks: { enwiki: { title: "Fallback Artist" } },
            },
          },
        };
      }
      if (url.includes("/page/summary/Fallback_Artist")) {
        return {
          title: "Fallback Artist",
          extract: "Verified via MusicBrainz P434 fallback.",
          content_urls: { desktop: { page: "https://en.wikipedia.org/wiki/Fallback_Artist" } },
        };
      }
      return { query: { search: [] } };
    },
  });
  const fallbackArtist = await fallbackClient.lookupArtistLore({
    artistName: "Fallback Artist",
    spotifyArtistId: "3333333333333333333333",
    mbid: MBID_B,
  });
  assert.equal(fallbackArtist.found, true);
  assert.equal(fallbackArtist.qid, "Q99900");
  assert.equal(fallbackArtist.artistMbid, MBID_B);

  // Claim mismatch fails closed
  const badAlbum = await client.lookupAlbumLore({ albumTitle: "OK Computer", spotifyAlbumId: `spotify:album:${SP_ALBUM}` });
  assert.equal(badAlbum.found, false);
  assert.equal(badAlbum.reason, "no_verified_match");

  // Trigger LRU eviction with a 3rd entry (maxCacheEntries: 2)
  await client.lookupArtistLore({ spotifyArtistId: "1111111111111111111111" });
  const stored = storage.get(OPEN_KNOWLEDGE_CACHE_KEY);
  assert.equal(Object.keys(stored.entries).length, 2);

  // Verify 429 cooldown blocks subsequent requests
  const rateLimited1 = await client.lookupArtistLore({ spotifyArtistId: "rateLimitId00000000000" });
  assert.equal(rateLimited1.reason, "rate_limited");
  const callCountAfter429 = calls.length;
  now += 5000;
  const rateLimited2 = await client.lookupArtistLore({ spotifyArtistId: "2222222222222222222222" });
  assert.equal(rateLimited2.reason, "rate_limited");
  assert.equal(calls.length, callCountAfter429);

  // Top-level helpers accept options object cleanly
  const helperNoId = await lookupAlbumLore({ albumTitle: "Missing ID" }, { request: async () => { throw new Error("should not run"); } });
  assert.equal(helperNoId.reason, "no_verified_match");
  const helperArtistNoId = await lookupArtistLore({ artistName: "Unknown" }, { request: async () => { throw new Error("should not run"); } });
  assert.equal(helperArtistNoId.reason, "no_verified_match");
});

test("release-watchlist.mjs WatchlistStore CRUD, cap, export, clear & matchWatchlistReleases", () => {
  const storage = makeMemoryStorage();
  const store = new WatchlistStore(storage);

  const a = store.add({ artistName: "Radiohead", spotifyArtistId: SP_ARTIST, artistMbid: MBID_A }, 100);
  assert.equal(a.key, `sp:${SP_ARTIST}`);
  store.add({ artistName: "Broadcast" }, 200);
  assert.equal(store.list().length, 2);
  assert.equal(store.has({ artistName: "radiohead" }), true);

  const exported = JSON.parse(store.exportJson());
  assert.equal(exported.artists.length, 2);

  assert.equal(store.remove("Broadcast"), true);
  assert.equal(store.list().length, 1);

  for (let i = 0; i < MAX_WATCHLIST_ARTISTS - 1; i++) {
    store.add({ artistName: `Artist ${i}` });
  }
  assert.equal(store.list().length, MAX_WATCHLIST_ARTISTS);
  assert.throws(() => store.add({ artistName: "Overflow Artist" }), /full/i);

  const matches = matchWatchlistReleases(
    [
      { key: "k1", artistName: "Radiohead", artistMbid: MBID_A },
      { key: "k2", artistName: "Portishead", artistMbid: "" },
    ],
    [
      {
        releaseName: "Older Exact",
        artistCreditName: "Portishead",
        artistMbids: [],
        releaseMbid: MBID_REL,
        releaseGroupMbid: MBID_RG,
        releaseDate: "2026-12-10",
      },
      {
        releaseName: "Newer Verified",
        artistCreditName: "The Smile / Radiohead",
        artistMbids: [MBID_A],
        releaseMbid: MBID_REL,
        releaseGroupMbid: MBID_B,
        releaseDate: "2026-12-20",
      },
      {
        releaseName: "Substring Noise",
        artistCreditName: "Portishead Tribute Band",
        artistMbids: [],
        releaseMbid: MBID_C,
        releaseGroupMbid: MBID_C,
        releaseDate: "2026-12-22",
      },
      {
        // Duplicate release group matching by exact name vs MBID: MBID must win
        releaseName: "Newer Verified",
        artistCreditName: "Radiohead",
        artistMbids: [MBID_A],
        releaseMbid: MBID_REL,
        releaseGroupMbid: MBID_B,
        releaseDate: "2026-12-20",
      },
    ],
  );
  assert.equal(matches.length, 2);
  assert.equal(matches[0].releaseName, "Newer Verified");
  assert.equal(matches[0].matchConfidence, "mbid");
  assert.equal(matches[0].listenbrainzUrl, `https://listenbrainz.org/album/${MBID_B}`);
  assert.equal(matches[1].releaseName, "Older Exact");
  assert.equal(matches[1].matchConfidence, "exact_name");

  store.clear();
  assert.equal(store.list().length, 0);
});

test("fetchFreshReleases validates shape, caches 6h, and honors X-RateLimit-Remaining via makeHttp onHeaders", async () => {
  resetFreshReleasesCooldownForTest();
  let now = Date.now();
  const storage = makeMemoryStorage();
  const cache = new Cache(storage, "lb-cache");
  let fetchCount = 0;

  const http = makeHttp(async () => {
    fetchCount++;
    if (fetchCount === 1) {
      return makeJsonResponse(
        200,
        {
          payload: {
            total_count: 1,
            releases: [
              {
                release_name: "Fresh LP",
                artist_credit_name: "Radiohead",
                artist_mbids: [MBID_A],
                release_mbid: MBID_REL,
                release_group_mbid: MBID_RG,
                release_date: "2026-12-24",
              },
            ],
          },
        },
        { "X-RateLimit-Remaining": "0", "X-RateLimit-Reset-In": "25" },
      );
    }
    return makeJsonResponse(200, { notPayload: true });
  });

  const first = await fetchFreshReleases(
    { days: 14, releaseDate: "2026-12-25" },
    http,
    cache,
    {},
    { clock: { now: () => now } },
  );
  assert.equal(first.fromCache, false);
  assert.equal(first.releases.length, 1);
  assert.equal(first.expiresAt, now + FRESH_RELEASES_TTL_MS);
  assert.equal(fetchCount, 1);

  // Cached hit inside 6h TTL
  const cached = await fetchFreshReleases(
    { days: 14, releaseDate: "2026-12-25" },
    http,
    cache,
    {},
    { clock: { now: () => now + FRESH_RELEASES_TTL_MS - 1000 } },
  );
  assert.equal(cached.fromCache, true);
  assert.equal(fetchCount, 1);

  // Force refresh hits X-RateLimit-Remaining cooldown
  await assert.rejects(
    () =>
      fetchFreshReleases(
        { days: 14, releaseDate: "2026-12-25" },
        http,
        cache,
        {},
        { forceRefresh: true, clock: { now: () => now + 1000 } },
      ),
    (err) => err instanceof RequestError && err.status === 429,
  );
  assert.equal(fetchCount, 1);

  // After TTL expires, cache is bypassed and invalid shape is rejected cleanly
  now += FRESH_RELEASES_TTL_MS + 1000;
  await assert.rejects(
    () =>
      fetchFreshReleases(
        { days: 14, releaseDate: "2026-12-25" },
        http,
        cache,
        {},
        { clock: { now: () => now } },
      ),
    /invalid fresh-releases response/i,
  );
  assert.equal(fetchCount, 2);
});
