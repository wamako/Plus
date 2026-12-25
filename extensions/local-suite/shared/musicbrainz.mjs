import { clean, genreTags } from "./model.mjs";
import { RequestError } from "./net.mjs";
import { sanitizeExternalUrl } from "./links-media.mjs";
const mbid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SPOTIFY_ARTIST_ID_RE = /^[A-Za-z0-9]{22}$/;
const SPOTIFY_ARTIST_URI_RE = /^spotify:artist:([A-Za-z0-9]{22})$/;
const USER_AGENT = "SpotifyPlusLocalExtensions/0.3.4 (https://github.com/wamako/Plus)";
const HIT_TTL_MS = 7 * 86400000;
const MISS_TTL_MS = 86400000;
const check = job => { if (job?.cancelled) throw new Error("Operation cancelled."); };

export function extractSpotifyArtistId(artistUriOrId) {
  const raw = String(artistUriOrId || "").trim();
  if (!raw) return "";
  if (SPOTIFY_ARTIST_ID_RE.test(raw)) return raw;
  const uriMatch = SPOTIFY_ARTIST_URI_RE.exec(raw);
  if (uriMatch) return uriMatch[1];
  try {
    const parsed = new URL(raw);
    if (
      parsed.protocol === "https:" &&
      !parsed.username &&
      !parsed.password &&
      /^(?:open|play)\.spotify\.com$/i.test(parsed.hostname)
    ) {
      const parts = parsed.pathname.split("/").filter(Boolean);
      if (parts[0]?.startsWith("intl-")) parts.shift();
      if (parts[0] === "artist" && SPOTIFY_ARTIST_ID_RE.test(parts[1] || "")) {
        return parts[1];
      }
    }
  } catch {}
  return "";
}

export function hasSpotifyArtistUrlRel(relations, spotifyArtistId) {
  const id = extractSpotifyArtistId(spotifyArtistId);
  if (!id || !Array.isArray(relations)) return false;
  const expected = `https://open.spotify.com/artist/${id}`;
  return relations.some((r) => {
    try {
      const u = new URL(r?.url?.resource);
      return u.protocol === "https:" && !u.username && !u.password &&
        u.origin + u.pathname.replace(/\/$/, "") === expected;
    } catch {
      return false;
    }
  });
}

export function releaseArtUrls(releaseMbid) {
  const id = String(releaseMbid || "").trim().toLowerCase();
  if (!mbid.test(id)) return null;
  const front1200 = sanitizeExternalUrl(`https://coverartarchive.org/release/${id}/front-1200`);
  const back1200 = sanitizeExternalUrl(`https://coverartarchive.org/release/${id}/back-1200`);
  const release = sanitizeExternalUrl(`https://coverartarchive.org/release/${id}`);
  if (!front1200 || !back1200 || !release) return null;
  return { releaseMbid: id, front1200, back1200, release };
}

function artistCreditText(credits) {
  if (!Array.isArray(credits)) return "";
  return credits
    .map((ac) => String(ac?.artist?.name || ac?.name || "").trim())
    .filter(Boolean)
    .join(", ");
}

function emptyRelationships(id, reason) {
  return {
    mbid: id,
    found: false,
    title: "",
    samples: [],
    sampledBy: [],
    covers: [],
    coveredBy: [],
    remixes: [],
    remixedBy: [],
    releases: [],
    releaseArt: null,
    url: id ? sanitizeExternalUrl(`https://musicbrainz.org/recording/${id}`) : "",
    reason,
  };
}

// One request at a time, at least 1.1 seconds apart per extension. Only invoked
// after the user opts in; a provider rate limit stops the enclosing operation.
export class MusicBrainz {
  constructor(request, cache, clock = { now: Date.now, wait: ms => new Promise(resolve => setTimeout(resolve, ms)) }) {
    this.request = request;
    this.cache = cache;
    this.clock = clock;
    this.tail = Promise.resolve();
    this.next = 0;
    this.pending = new Map();
    this.pendingWaiters = new Map();
    this.pendingIsrcWaiters = this.pendingWaiters;
  }
  releaseArtUrls(releaseMbid) {
    return releaseArtUrls(releaseMbid);
  }
  get(path, job) {
    const read = this.tail.then(async () => {
      check(job);
      const delay = this.next - this.clock.now();
      if (delay > 0) await this.clock.wait(delay);
      check(job);
      this.next = this.clock.now() + 1100;
      const data = await this.request(`https://musicbrainz.org/ws/2/${path}`, {
        headers: { Accept: "application/json", "User-Agent": USER_AGENT },
      });
      check(job);
      return data;
    });
    this.tail = read.catch(() => {});
    return read;
  }
  async _runShared(key, job, fn) {
    let waiters = this.pendingWaiters.get(key);
    let pending = this.pending.get(key);
    if (!pending) {
      waiters = new Set([job]);
      this.pendingWaiters.set(key, waiters);
      const sharedJob = {
        get cancelled() {
          for (const waiter of waiters) {
            if (!waiter?.cancelled) return false;
          }
          return true;
        },
      };
      pending = fn(sharedJob);
      this.pending.set(key, pending);
      pending.finally(() => {
        this.pending.delete(key);
        this.pendingWaiters.delete(key);
      }).catch(() => {});
    } else if (waiters) {
      waiters.add(job);
    }
    let value;
    try {
      value = await pending;
    } catch (error) {
      check(job);
      throw error;
    }
    check(job);
    return value;
  }
  async artist(track, job) {
    const artist = track.artists.find(a => a.name?.trim());
    if (!artist) throw new RequestError("An artist name is required for MusicBrainz lookup.");
    const key = `musicbrainz-artist:${artist.uri || clean(artist.name)}`;
    const cached = this.cache.get(key);
    if (cached) return cached;
    let pending = this.pending.get(key);
    if (!pending) {
      pending = (async () => {
        const escaped = artist.name.replace(/[\\"]/g, "\\$&");
        const query = new URLSearchParams({ query: `artist:"${escaped}"`, limit: "100", fmt: "json" });
        const result = await this.get(`artist/?${query}`, job);
        if (!Array.isArray(result?.artists) || !Number.isInteger(result.count) || result.count > 100)
          throw new RequestError("MusicBrainz artist results are incomplete or ambiguous.");
        const exact = result.artists.filter(a => mbid.test(a.id || "") && Number(a.score) === 100 && clean(a.name) === clean(artist.name));
        if (exact.length !== 1) throw new RequestError("MusicBrainz found no unique exact artist match; no genre was guessed.");
        const data = await this.get(`artist/${exact[0].id}?inc=genres%2Burl-rels&fmt=json`, job);
        if (data?.id !== exact[0].id || clean(data.name) !== clean(artist.name))
          throw new RequestError("MusicBrainz artist identity did not match.");
        if (extractSpotifyArtistId(artist.uri || "")) {
          if (!hasSpotifyArtistUrlRel(data.relations, artist.uri))
            throw new RequestError("MusicBrainz did not confirm this Spotify artist identifier; no genre was guessed.");
        }
        const genres = genreTags((data.genres || []).filter(g => Number(g.count) > 0));
        const value = { genres, genreSource: artist.uri ? "MusicBrainz artist genres" : "MusicBrainz artist genres (name match)" };
        if (genres.length) this.cache.set(key, value, HIT_TTL_MS);
        return value;
      })();
      this.pending.set(key, pending);
      pending.finally(() => this.pending.delete(key)).catch(() => {});
    }
    const value = await pending;
    check(job);
    return value;
  }
  async recordingByIsrc(rawIsrc, job = {}) {
    check(job);
    const isrc = String(rawIsrc || "").replace(/[-\s]/g, "").toUpperCase();
    if (!/^[A-Z]{2}[A-Z0-9]{3}\d{7}$/.test(isrc)) {
      return { isrc: "", found: false, recordings: [], reason: "invalid_isrc", fromCache: false };
    }
    const key = `musicbrainz-isrc:${isrc}`;
    const cached = this.cache?.get?.(key);
    if (cached) return { ...cached, fromCache: true };

    const value = await this._runShared(key, job, async (sharedJob) => {
      let data;
      try {
        data = await this.get(`isrc/${encodeURIComponent(isrc)}?inc=artist-credits%2Breleases&fmt=json`, sharedJob);
      } catch (error) {
        if (Number(error?.status) === 404) {
          const miss = { isrc, found: false, recordings: [], reason: "not_found" };
          try { this.cache?.set?.(key, miss, MISS_TTL_MS); } catch {}
          return miss;
        }
        throw error;
      }
      if (!data || !Array.isArray(data.recordings)) {
        throw new RequestError("MusicBrainz returned an invalid ISRC response.");
      }
      const recordings = [];
      for (const rec of data.recordings) {
        const id = typeof rec?.id === "string" ? rec.id.trim() : "";
        if (!mbid.test(id)) throw new RequestError("MusicBrainz returned an invalid recording identifier.");
        const title = typeof rec.title === "string" ? rec.title.trim() : "";
        if (!title) throw new RequestError("MusicBrainz returned an incomplete recording.");
        const artists = Array.isArray(rec["artist-credit"])
          ? rec["artist-credit"]
              .map((ac) => String(ac?.artist?.name || ac?.name || "").trim())
              .filter(Boolean)
          : [];
        const releases = Array.isArray(rec.releases) ? rec.releases : [];
        recordings.push({
          id,
          title,
          disambiguation: typeof rec.disambiguation === "string" ? rec.disambiguation.trim() : "",
          artist: artists.join(", "),
          artists: artists.map((name) => ({ name, uri: "" })),
          durationMs: Number.isFinite(Number(rec.length)) && Number(rec.length) > 0 ? Number(rec.length) : null,
          releaseCount: releases.length,
          firstReleaseDate: typeof rec["first-release-date"] === "string" ? rec["first-release-date"].trim() : "",
          url: sanitizeExternalUrl(`https://musicbrainz.org/recording/${id}`),
        });
      }
      const result = { isrc, found: recordings.length > 0, recordings, reason: recordings.length ? "ok" : "not_found" };
      if (recordings.length) {
        try { this.cache?.set?.(key, result, HIT_TTL_MS); } catch {}
      }
      return result;
    });
    return { ...value, fromCache: false };
  }
  async recordingRelationships(recordingMbid, job = {}) {
    check(job);
    const cleanId = String(recordingMbid || "").trim().toLowerCase();
    if (!mbid.test(cleanId)) {
      return { ...emptyRelationships("", "invalid_mbid"), fromCache: false };
    }
    const key = `musicbrainz-rec-rels:${cleanId}`;
    const cached = this.cache?.get?.(key);
    if (cached) return { ...cached, fromCache: true };

    const value = await this._runShared(key, job, async (sharedJob) => {
      let data;
      try {
        data = await this.get(
          `recording/${encodeURIComponent(cleanId)}?inc=recording-rels%2Bwork-rels%2Bartist-rels%2Breleases&fmt=json`,
          sharedJob,
        );
      } catch (error) {
        if (Number(error?.status) === 404) {
          const miss = emptyRelationships(cleanId, "not_found");
          try {
            this.cache?.set?.(key, miss, MISS_TTL_MS);
            this.cache?.save?.();
          } catch {}
          return miss;
        }
        throw error;
      }
      const respId = typeof data?.id === "string" ? data.id.trim().toLowerCase() : "";
      if (!data || typeof data !== "object" || !mbid.test(respId)) {
        throw new RequestError("MusicBrainz returned an invalid recording relationships response.");
      }

      const buckets = {
        samples: [],
        sampledBy: [],
        covers: [],
        coveredBy: [],
        remixes: [],
        remixedBy: [],
      };
      const seen = {
        samples: new Set(),
        sampledBy: new Set(),
        covers: new Set(),
        coveredBy: new Set(),
        remixes: new Set(),
        remixedBy: new Set(),
      };
      const pushRel = (bucketName, kind, target, relType, direction) => {
        const targetId = typeof target?.id === "string" ? target.id.trim().toLowerCase() : "";
        if (!mbid.test(targetId) || seen[bucketName].has(targetId)) return;
        const url = sanitizeExternalUrl(`https://musicbrainz.org/${kind}/${targetId}`);
        if (!url) return;
        seen[bucketName].add(targetId);
        buckets[bucketName].push({
          mbid: targetId,
          kind,
          title: typeof target?.title === "string" ? target.title.trim() : "",
          artist: artistCreditText(target?.["artist-credit"]),
          relationType: relType,
          direction,
          url,
        });
      };

      const relations = Array.isArray(data.relations) ? data.relations : [];
      for (const rel of relations) {
        if (!rel || typeof rel !== "object") continue;
        const relType = String(rel.type || "").trim().toLowerCase();
        const direction = String(rel.direction || "forward").trim().toLowerCase();
        const attrs = Array.isArray(rel.attributes)
          ? rel.attributes.map((a) => String(a || "").trim().toLowerCase())
          : [];
        const isBackward = direction === "backward";
        const target = rel.recording ? { kind: "recording", entity: rel.recording }
          : rel.work ? { kind: "work", entity: rel.work }
          : null;
        if (!target) continue;

        if (relType === "samples material" || relType === "samples from") {
          pushRel(isBackward ? "sampledBy" : "samples", target.kind, target.entity, relType, direction);
        } else if (relType === "remix" || relType === "remixes") {
          if (target.kind === "recording") {
            pushRel(isBackward ? "remixedBy" : "remixes", "recording", target.entity, relType, direction);
          }
        } else if (
          relType === "cover" ||
          relType === "covers" ||
          (relType === "performance" && attrs.includes("cover"))
        ) {
          pushRel(isBackward ? "coveredBy" : "covers", target.kind, target.entity, relType, direction);
        }
      }

      const releases = [];
      const seenReleases = new Set();
      for (const rel of Array.isArray(data.releases) ? data.releases : []) {
        const relId = typeof rel?.id === "string" ? rel.id.trim().toLowerCase() : "";
        if (!mbid.test(relId) || seenReleases.has(relId)) continue;
        const art = releaseArtUrls(relId);
        const url = sanitizeExternalUrl(`https://musicbrainz.org/release/${relId}`);
        if (!url || !art) continue;
        seenReleases.add(relId);
        releases.push({
          mbid: relId,
          title: typeof rel.title === "string" ? rel.title.trim() : "",
          date: typeof rel.date === "string" ? rel.date.trim() : "",
          country: typeof rel.country === "string" ? rel.country.trim() : "",
          url,
          art,
        });
      }

      const result = {
        mbid: respId,
        found: true,
        title: typeof data.title === "string" ? data.title.trim() : "",
        ...buckets,
        releases,
        releaseArt: releases[0]?.art || null,
        url: sanitizeExternalUrl(`https://musicbrainz.org/recording/${respId}`),
        reason: "ok",
      };
      try {
        this.cache?.set?.(key, result, HIT_TTL_MS);
        this.cache?.save?.();
      } catch {}
      return result;
    });
    return { ...value, fromCache: false };
  }
  async resolveArtistMbidBySpotifyId(artistUriOrId, artistName = "", job = {}) {
    check(job);
    const trimmedName = String(artistName || "").trim();
    const spotifyId = extractSpotifyArtistId(artistUriOrId);
    if (!spotifyId) {
      return {
        found: false,
        mbid: "",
        name: trimmedName,
        spotifyArtistId: "",
        url: "",
        reason: "invalid_spotify_id",
        fromCache: false,
      };
    }
    const key = `musicbrainz-artist-spotify:${spotifyId}`;
    const cached = this.cache?.get?.(key);
    if (cached) return { ...cached, fromCache: true };

    const value = await this._runShared(key, job, async (sharedJob) => {
      const miss = (reason) => ({
        found: false,
        mbid: "",
        name: trimmedName,
        spotifyArtistId: spotifyId,
        url: "",
        reason,
      });

      const saveCache = (entry, ttl) => {
        try {
          this.cache?.set?.(key, entry, ttl);
          this.cache?.save?.();
        } catch {}
      };

      if (trimmedName) {
        const escaped = trimmedName.replace(/[\\"]/g, "\\$&");
        const query = new URLSearchParams({ query: `artist:"${escaped}"`, limit: "100", fmt: "json" });
        const result = await this.get(`artist/?${query}`, sharedJob);
        const searchUsable = Array.isArray(result?.artists) && Number.isInteger(result.count) && result.count <= 100;
        const exact = searchUsable
          ? result.artists.filter(
              (a) => mbid.test(a?.id || "") && Number(a?.score) === 100 && clean(a?.name) === clean(trimmedName),
            )
          : null;
        if (exact && exact.length === 0) {
          const out = miss("not_found");
          saveCache(out, MISS_TTL_MS);
          return out;
        }
        if (exact && exact.length <= 5) {
          const verified = [];
          for (const cand of exact) {
            const data = await this.get(`artist/${encodeURIComponent(cand.id)}?inc=url-rels&fmt=json`, sharedJob);
            const dataId = typeof data?.id === "string" ? data.id.trim().toLowerCase() : "";
            const candId = cand.id.trim().toLowerCase();
            if (dataId === candId && hasSpotifyArtistUrlRel(data?.relations, spotifyId)) {
              verified.push({ id: candId, name: typeof data.name === "string" ? data.name.trim() : cand.name });
            }
          }
          if (verified.length === 1) {
            const out = {
              found: true,
              mbid: verified[0].id,
              name: verified[0].name || trimmedName,
              spotifyArtistId: spotifyId,
              url: sanitizeExternalUrl(`https://musicbrainz.org/artist/${verified[0].id}`),
              reason: "ok",
            };
            saveCache(out, HIT_TTL_MS);
            return out;
          }
          if (verified.length > 1) {
            return miss("ambiguous");
          }
          const out = miss("unverified");
          saveCache(out, MISS_TTL_MS);
          return out;
        }
        // Common artist names (>100 total hits or >5 exact homonyms): fall through to direct Spotify URL lookup.
      }

      const spotifyUrl = `https://open.spotify.com/artist/${spotifyId}`;
      let data;
      try {
        data = await this.get(`url?resource=${encodeURIComponent(spotifyUrl)}&inc=artist-rels&fmt=json`, sharedJob);
      } catch (error) {
        if (Number(error?.status) === 404) {
          const out = miss("not_found");
          saveCache(out, MISS_TTL_MS);
          return out;
        }
        throw error;
      }
      const uniqueArtists = new Map();
      for (const rel of Array.isArray(data?.relations) ? data.relations : []) {
        const artist = rel?.artist;
        const relId = typeof artist?.id === "string" ? artist.id.trim().toLowerCase() : "";
        if (!mbid.test(relId)) continue;
        if (!uniqueArtists.has(relId)) {
          uniqueArtists.set(relId, typeof artist.name === "string" ? artist.name.trim() : "");
        }
      }
      if (uniqueArtists.size === 1) {
        const [foundId, foundName] = uniqueArtists.entries().next().value;
        const out = {
          found: true,
          mbid: foundId,
          name: foundName,
          spotifyArtistId: spotifyId,
          url: sanitizeExternalUrl(`https://musicbrainz.org/artist/${foundId}`),
          reason: "ok",
        };
        saveCache(out, HIT_TTL_MS);
        return out;
      }
      if (uniqueArtists.size > 1) {
        return miss("ambiguous");
      }
      const out = miss("not_found");
      saveCache(out, MISS_TTL_MS);
      return out;
    });
    return { ...value, fromCache: false };
  }
}
