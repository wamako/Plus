import { clean, genreTags } from "./model.mjs";
import { RequestError } from "./net.mjs";
const mbid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const check = job => { if (job?.cancelled) throw new Error("Operation cancelled."); };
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
    this.pendingIsrcWaiters = new Map();
  }
  get(path, job) {
    const read = this.tail.then(async () => {
      check(job);
      const delay = this.next - this.clock.now();
      if (delay > 0) await this.clock.wait(delay);
      check(job);
      this.next = this.clock.now() + 1100;
      const data = await this.request(`https://musicbrainz.org/ws/2/${path}`, {
        headers: { Accept: "application/json", "User-Agent": "SpotifyPlusLocalExtensions/0.1.6 (https://github.com/wamako/Plus)" },
      });
      check(job);
      return data;
    });
    this.tail = read.catch(() => {});
    return read;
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
        if (/^spotify:artist:[A-Za-z0-9]{22}$/.test(artist.uri || "")) {
          const expected = `https://open.spotify.com/artist/${artist.uri.split(":")[2]}`;
          const linked = (data.relations || []).some(r => {
            try { const u = new URL(r.url?.resource); return u.origin + u.pathname.replace(/\/$/, "") === expected; }
            catch { return false; }
          });
          if (!linked) throw new RequestError("MusicBrainz did not confirm this Spotify artist identifier; no genre was guessed.");
        }
        const genres = genreTags((data.genres || []).filter(g => Number(g.count) > 0));
        const value = { genres, genreSource: artist.uri ? "MusicBrainz artist genres" : "MusicBrainz artist genres (name match)" };
        if (genres.length) this.cache.set(key, value, 7 * 86400000);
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

    let waiters = this.pendingIsrcWaiters.get(key);
    let pending = this.pending.get(key);
    if (!pending) {
      waiters = new Set([job]);
      this.pendingIsrcWaiters.set(key, waiters);
      const sharedJob = {
        get cancelled() {
          for (const waiter of waiters) {
            if (!waiter?.cancelled) return false;
          }
          return true;
        },
      };
      pending = (async () => {
        let data;
        try {
          data = await this.get(`isrc/${encodeURIComponent(isrc)}?inc=artist-credits%2Breleases&fmt=json`, sharedJob);
        } catch (error) {
          if (Number(error?.status) === 404) {
            const miss = { isrc, found: false, recordings: [], reason: "not_found" };
            try { this.cache?.set?.(key, miss, 86400000); } catch {}
            return miss;
          }
          throw error;
        }
        if (!data || !Array.isArray(data.recordings)) {
          throw new RequestError("MusicBrainz returned an invalid ISRC response.");
        }
        const rawList = data.recordings;
        const recordings = [];
        for (const rec of rawList) {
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
            url: `https://musicbrainz.org/recording/${id}`,
          });
        }
        const value = { isrc, found: recordings.length > 0, recordings, reason: recordings.length ? "ok" : "not_found" };
        if (recordings.length) {
          try { this.cache?.set?.(key, value, 7 * 86400000); } catch {}
        }
        return value;
      })();
      this.pending.set(key, pending);
      pending.finally(() => {
        this.pending.delete(key);
        this.pendingIsrcWaiters.delete(key);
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
    return { ...value, fromCache: false };
  }
}
