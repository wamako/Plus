import { MusicBrainz } from "./musicbrainz.mjs";
import { LikedSongsSnapshotStore, likedAccountKey, reconcileTrackMetadata } from "./library-snapshot.mjs";
import { beginJournal, checkpointJournal, recordFailure } from "./write-journal.mjs";
import {
  LIKED_URI,
  MAX_LIKED_ITEMS,
  MAX_LIKED_PAGES,
  likedInput,
  validUsername,
  encodeCollectionPage,
  decodeCollectionPage,
  contextPageUrl,
} from "./liked-songs.mjs";
import { Cache, makeHttp, mapLimit, RequestError, failureReason, nativePlaylistFailure } from "./net.mjs";
import {
  MAX_TRACK_METADATA_BATCH,
  encodeTrackV4Batch,
  decodeTrackV4BatchResponse,
  decodeTrackMetadata,
  fatalMetadataStatus,
  isUsableTrackMetadata,
} from "./extended-metadata.mjs";
import {
  MAX_ITEMS,
  clean,
  idFromUri,
  spotifyUri,
  normalizeTrack,
  genreTags,
  requireConfirmation,
} from "./model.mjs";
import {
  rawTrack,
  uriToHex,
  withAlbum,
  nativeGenres,
  contextTrackMetadata,
} from "./native-metadata.mjs";
const check = (job) => {
  if (job?.cancelled) throw new Error("Operation cancelled.");
};
const isTrack = (uri) => /^spotify:track:[A-Za-z0-9]{22}$/.test(uri || "");
const trackRows = (rows) =>
  rows.map(normalizeTrack).filter((t) => isTrack(t.uri));
class ReadError extends Error {}
const status = (error) =>
  Number(error?.status) ||
  Number(/\b(401|403|404|405|429|5\d\d)\b/.exec(error?.message || "")?.[1]) ||
  0;
const reason = (error) =>
  status(error)
    ? `HTTP ${status(error)}`
    : error instanceof ReadError || error instanceof RequestError
      ? error.message
      : failureReason(error);
export class DataClient {
  constructor(api, request = makeHttp()) {
    this.unavailableMetadata = new Set();
    this.api = api;
    this.request = request;
    // v2 invalidates negative genre results and track rows that lost artist IDs in 0.1.0.
    this.cache = new Cache(api.Platform.Storage, "metadata-cache-v2", 1200);
    this.musicbrainz = new MusicBrainz(this.request, this.cache);
    this.webUnavailable = new Map();
    this.inflight = new Map();
    this.accountReads = new WeakMap();
    this.likedSnapshots = new LikedSongsSnapshotStore(api.Platform.Storage?.Cache);
    this.lastfmGenreFailure = null;
    this.nativeLikedSupport = null;
    this.clock = () => {
      const value = globalThis.performance?.now?.();
      return Number.isFinite(value) ? value : Date.now();
    };
  }
  async nativeLiked(args, job) {
    check(job);
    const reader = this.api.LikedSongs;
    if (typeof reader?.capabilities !== "function" || typeof reader?.read !== "function") return null;
    const bounded = async (call, milliseconds) => {
      let timer;
      try {
        return await Promise.race([
          Promise.resolve().then(call),
          new Promise((_, reject) => { timer = setTimeout(() => reject(new Error("timeout")), milliseconds); }),
        ]);
      } finally { clearTimeout(timer); }
    };
    if (!this.nativeLikedSupport) {
      this.nativeLikedSupport = bounded(() => reader.capabilities(), 3000)
        .then(value => value?.version === 1 && value?.transport === "native-client-auth-v1")
        .catch(() => false);
    }
    const supported = await this.nativeLikedSupport;
    check(job);
    if (!supported) return null;
    let response;
    try { response = await bounded(() => reader.read(args), 17000); }
    catch (error) {
      check(job);
      const code = /\bSP_LIKED_(CLIENT_TOKEN|SESSION|ACCOUNT)\b/.exec(error?.message || "")?.[1];
      throw new ReadError(code === "CLIENT_TOKEN" || code === "SESSION"
        ? "Native Spotify authentication is not ready. Open Spotify and retry the read."
        : code === "ACCOUNT" ? "Native account information is unavailable or differs from the saved username. Check the account and username option."
        : "Native Liked Songs read failed. No partial preview was used.");
    }
    check(job);
    if (!Number.isInteger(response?.status) || response.status < 100 || response.status > 599)
      throw new ReadError("Invalid native Liked Songs response.");
    if (response.status !== 200) throw new RequestError(`HTTP ${response.status}`, response.status);
    if (response.encoding !== "base64" || typeof response.body !== "string" || response.body.length > 5592408)
      throw new ReadError("Invalid native Liked Songs payload.");
    const bytes = Buffer.from(response.body, "base64");
    // Canonical round-trip rejects malformed/ignored characters without a
    // repeated-group regex, which overflows V8's stack at the allowed size.
    if (bytes.length > 4 * 1024 * 1024 || bytes.toString("base64") !== response.body)
      throw new ReadError("Invalid native Liked Songs payload.");
    return bytes;
  }
  async spotify(path, method = "GET", body) {
    if (!/^\/[A-Za-z0-9/?=&%._-]+$/.test(path))
      throw new Error("Invalid Spotify API path.");
    const token = this.api.Platform.Session.accessToken;
    if (!token)
      throw new Error(
        "Spotify session is unavailable. Reopen Spotify and try again.",
      );
    return this.request(`https://api.spotify.com/v1${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${token}`,
        ...(body ? { "Content-Type": "application/json" } : {}),
      },
      ...(body ? { body: JSON.stringify(body) } : {}),
    });
  }
  async native(method, uri, job) {
    check(job);
    if (typeof this.api.Internal?.[method] !== "function")
      throw new ReadError("not exposed by this host");
    let timer;
    try {
      const result = await Promise.race([
        Promise.resolve().then(() => this.api.Internal[method](uri)),
        new Promise((_, reject) => {
          timer = setTimeout(() => reject(new ReadError("timed out")), 17000);
        }),
      ]);
      check(job);
      return result;
    } finally {
      clearTimeout(timer);
    }
  }
  async routes(label, routes, job) {
    const failures = [];
    for (const [name, read] of routes) {
      check(job);
      try {
        const result = await read();
        check(job);
        return result;
      } catch (error) {
        check(job);
        if (status(error) === 429)
          throw new ReadError(
            `${label}: provider rate limit (HTTP 429). Wait before retrying.`,
          );
        failures.push(`${name}: ${reason(error)}`);
      }
    }
    const error = new ReadError(
      `${label} could not be read. ${failures.join("; ")}. Check that this item opens in Spotify. No partial preview was used.`,
    );
    // Keep already-redacted route failures separate from collection completeness.
    error.readFailures = failures;
    throw error;
  }
  async paged(path, job, progress = (_message) => {}, maximum = MAX_ITEMS) {
    const rows = [];
    let offset = 0;
    while (true) {
      check(job);
      const page = await this.spotify(
        `${path}${path.includes("?") ? "&" : "?"}offset=${offset}&limit=50`,
      );
      if (!Array.isArray(page?.items))
        throw new ReadError("Invalid collection response");
      rows.push(...page.items);
      offset += page.items.length;
      progress(
        `Loaded ${offset}${Number.isFinite(page.total) ? ` of ${page.total}` : ""} items`,
      );
      if (
        rows.length > maximum ||
        ((page.next || offset < page.total) && rows.length >= maximum)
      )
        throw new ReadError(`Collection exceeds ${maximum} items`);
      if (!page.next && !(Number.isFinite(page.total) && offset < page.total))
        break;
      if (!page.items.length)
        throw new ReadError("Incomplete collection response");
    }
    check(job);
    return rows;
  }
  async nativeTrack(uri, job) {
    const key = `track-native:${uri}`,
      cached = this.cache.get(key);
    if (cached) {
      const canonicalUri = isTrack(cached.uri) && cached.uri !== uri
        ? cached.uri : isTrack(cached.canonicalUri) ? cached.canonicalUri : "";
      return { ...cached, uri, ...(canonicalUri ? { canonicalUri } : {}) };
    }
    const value = await this.native("getTrack", uri, job);
    if (!value?.title && !value?.name)
      throw new ReadError("track metadata unavailable");
    const canonicalUri = isTrack(value.uri) ? value.uri : "";
    const track = normalizeTrack({
      ...value,
      uri,
      explicit: undefined,
    });
    const out = canonicalUri ? { ...track, canonicalUri } : track;
    this.cache.set(key, out);
    return out;
  }
  async rawMetadata(kind, uri, job) {
    check(job);
    const token = this.api.Platform.Session.accessToken;
    if (!token) throw new ReadError("Spotify session unavailable");
    const raw = await this.request(
      `https://spclient.wg.spotify.com/metadata/4/${kind}/${uriToHex(uri)}?market=from_token`,
      { headers: { Authorization: `Bearer ${token}`, Accept: "application/json" } },
    );
    check(job);
    return raw;
  }
  async rawMetadataTrack(uri, job) {
    const key = `track-raw:${uri}`, cached = this.cache.get(key);
    if (cached) return cached;
    const raw = await this.rawMetadata("track", uri, job);
    if (!raw?.name) throw new ReadError("track metadata unavailable");
    const track = { ...rawTrack(raw, uri), uri };
    this.cache.set(key, track);
    return track;
  }
  async probeExtendedMetadata(uris, job) {
    check(job);
    if (!Array.isArray(uris) || !uris.length || uris.length > MAX_TRACK_METADATA_BATCH)
      throw new ReadError(`Metadata batch accepts 1–${MAX_TRACK_METADATA_BATCH} tracks.`);
    const token = this.api.Platform.Session.accessToken;
    if (!token) throw new ReadError("Spotify session unavailable");
    const response = await this.request(
      "https://spclient.wg.spotify.com/extended-metadata/v0/extended-metadata",
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: "application/x-protobuf",
          "Content-Type": "application/x-protobuf",
        },
        body: encodeTrackV4Batch(uris),
        responseType: "bytes",
        readOnly: true,
      },
    );
    const decoded = decodeTrackV4BatchResponse(response, uris);
    const entries = decoded.entries;
    return {
      requested: uris.length,
      responseBytes: response.length,
      matched: entries.size,
      fatalStatus: decoded.fatalStatus,
      providerStatus: decoded.providerStatus,
      providerStatuses: decoded.providerStatuses,
      entries: [...entries.entries()].map(([uri, value]) => {
        let metadata = null;
        let malformed = Boolean(value.malformed);
        try { metadata = decodeTrackMetadata(value); } catch { malformed = true; }
        return {
          uri,
          typeUrl: value.typeUrl,
          payloadBytes: value.payload?.length || 0,
          statusCode: value.statusCode,
          fatalStatus: value.fatalStatus || 0,
          providerStatus: value.providerStatus,
          malformed,
          metadata,
        };
      }),
    };
  }
  async enrichMissingMetadata(tracks, options = {}) {
    const { accountKey = "", job = {}, progress, onUpdate } = options;
    const batchSize = Number.isSafeInteger(options.batchSize) && options.batchSize > 0 && options.batchSize <= MAX_TRACK_METADATA_BATCH
      ? options.batchSize
      : MAX_TRACK_METADATA_BATCH;
    const { maxTracks = Infinity, paceMs = 0, scopeUris } = options;
    if (maxTracks !== Infinity && (!Number.isSafeInteger(maxTracks) || maxTracks < 0)) throw new RangeError("Invalid metadata budget");
    if (!Number.isSafeInteger(paceMs) || paceMs < 0) throw new RangeError("Invalid metadata delay");
    const sessionKey = uri => JSON.stringify([accountKey, uri]);
    if (!Array.isArray(tracks)) throw new ReadError("Metadata recovery needs a track list.");
    const output = tracks.slice();
    const missingByUri = new Map();
    output.forEach((track, index) => {
      if (!isTrack(track?.uri) || (!track.metadataUnavailable && Number.isSafeInteger(track.durationMs) && track.durationMs > 0)) return;
      if ((scopeUris && !scopeUris.has(track.uri)) || this.unavailableMetadata.has(sessionKey(track.uri))) return;
      const current = missingByUri.get(track.uri) || { track, indices: [] };
      current.indices.push(index);
      missingByUri.set(track.uri, current);
    });
    const missing = [...missingByUri.values()];
    const patches = [];
    let updated = 0, checked = 0, persisted = 0, snapshotStatus = accountKey ? "not-saved" : "not-applicable", stopReason = "";
    let lastPublishedAt = -Infinity, publishedCount = 0;
    const publish = (final = false) => {
      const now = this.clock();
      if (!onUpdate || updated === publishedCount || (!final && now - lastPublishedAt < 1000)) return;
      lastPublishedAt = now;
      publishedCount = updated;
      try { onUpdate(output.slice(), { updated, requested: missing.length }); } catch {}
    };
    const persist = async () => {
      if (!accountKey || patches.length <= persisted) return;
      const result = await this.likedSnapshots.mergeMetadata(accountKey, patches.slice(persisted));
      snapshotStatus = result.status;
      if (result.saved) persisted = patches.length;
    };
    try {
      for (let offset = 0; offset < Math.min(maxTracks, missing.length); offset += batchSize) {
        check(job);
        for (let wait = offset ? paceMs : 0; wait > 0; wait -= 50) {
          await new Promise(resolve => setTimeout(resolve, Math.min(50, wait)));
          check(job);
        }
        const group = missing.slice(offset, Math.min(offset + batchSize, maxTracks));
        let response;
        try {
          response = await this.probeExtendedMetadata(group.map(({ track }) => track.uri), job);
        } catch (error) {
          if (job?.cancelled) break;
          stopReason = status(error) ? `Stopped after HTTP ${status(error)}.` : "Stopped after a Spotify metadata request failed.";
          break;
        }
        const entries = Array.isArray(response?.entries)
          ? response.entries.filter(entry => entry && typeof entry === "object")
          : [];
        const providerStatuses = Array.isArray(response?.providerStatuses) ? response.providerStatuses : [];
        const byUri = new Map();
        for (const entry of entries) {
          if (typeof entry.uri !== "string") continue;
          const prev = byUri.get(entry.uri);
          if (!prev) {
            byUri.set(entry.uri, entry);
            continue;
          }
          const prevUsable = !prev.malformed && prev.statusCode === 200 && isUsableTrackMetadata(prev.metadata);
          const nextUsable = !entry.malformed && entry.statusCode === 200 && isUsableTrackMetadata(entry.metadata);
          const preferred = nextUsable && !prevUsable
            ? entry
            : prevUsable
              ? prev
              : (!entry.malformed && entry.statusCode === 200 && entry.metadata)
                ? entry
                : (!prev.malformed && prev.statusCode === 200 && prev.metadata)
                  ? prev
                  : entry;
          byUri.set(entry.uri, {
            ...preferred,
            fatalStatus:
              fatalMetadataStatus(prev.fatalStatus) ||
              fatalMetadataStatus(entry.fatalStatus) ||
              fatalMetadataStatus(prev.statusCode) ||
              fatalMetadataStatus(entry.statusCode),
            malformed: (prevUsable || nextUsable) ? false : Boolean(prev.malformed || entry.malformed),
          });
        }
        const batchFatalStatus =
          fatalMetadataStatus(response?.fatalStatus) ||
          fatalMetadataStatus(response?.providerStatus) ||
          providerStatuses.reduce((found, code) => found || fatalMetadataStatus(code), 0) ||
          entries.reduce(
            (found, entry) =>
              found ||
              fatalMetadataStatus(entry?.fatalStatus) ||
              fatalMetadataStatus(entry?.providerStatus) ||
              fatalMetadataStatus(entry?.statusCode),
            0,
          );
        for (const { track, indices } of group) {
          const entry = byUri.get(track.uri), metadata = entry?.metadata;
          const itemFatal = fatalMetadataStatus(entry?.statusCode);
          const resolved = !itemFatal && !entry?.malformed && entry?.statusCode === 200 && isUsableTrackMetadata(metadata);
          if (resolved) {
            checked += 1;
            for (const index of indices) output[index] = {
                ...output[index],
                ...(metadata.title ? { title: metadata.title } : {}),
                ...(metadata.artist ? { artist: metadata.artist } : {}),
                ...(metadata.artists ? { artists: metadata.artists } : {}),
                ...(metadata.album ? { album: metadata.album } : {}),
                durationMs: metadata.durationMs,
                metadataUnavailable: false,
                metadataSource: "Spotify batch metadata",
              };
            patches.push({ uri: track.uri, metadata });
            updated += indices.length;
          } else if (!batchFatalStatus && entry) {
            const definitiveMiss = [404, 410].includes(entry.statusCode);
            if (!(entry.malformed && definitiveMiss)) {
              checked += 1;
              if (definitiveMiss) {
                this.unavailableMetadata.add(sessionKey(track.uri));
                if (this.unavailableMetadata.size > 20000)
                  this.unavailableMetadata.delete(this.unavailableMetadata.values().next().value);
              }
            }
          }
        }
        publish();
        progress?.(`Fetched metadata for ${updated} of ${missing.length} tracks; ${checked} checked.`);
        if (batchFatalStatus) {
          stopReason = `Stopped after HTTP ${batchFatalStatus}.`;
          break;
        }
        if (patches.length - persisted >= 100) await persist();
      }
    } catch (error) {
      if (!job?.cancelled) throw error;
    } finally {
      publish(true);
      await persist();
    }
    return {
      tracks: output,
      requested: missing.length,
      checked,
      updated,
      unavailable: checked - patches.length,
      remaining: missing.length - checked,
      cancelled: Boolean(job?.cancelled),
      stopReason,
      snapshotStatus,
    };
  }
  async webTrack(uri, job) {
    check(job);
    const key = `track-web:${uri}`,
      cached = this.cache.get(key);
    if (cached) return cached;
    const { id } = idFromUri(uri, "track");
    const raw = await this.spotify(`/tracks/${id}`);
    check(job);
    if (!raw?.uri || !raw?.name)
      throw new ReadError("track metadata unavailable");
    const track = normalizeTrack(raw);
    this.cache.set(key, track);
    return track;
  }
  currentTrack(uri) {
    let current;
    try {
      current = this.api.Player?.getCurrentTrack?.();
    } catch {}
    if (current?.uri !== uri || !current?.title)
      throw new ReadError("not the current track");
    return normalizeTrack({ ...current, explicit: undefined });
  }
  async track(uri, job) {
    idFromUri(uri, "track");
    try { return this.currentTrack(uri); } catch {}
    const value = await this.routes(
      "Track",
      [
        ["Native metadata", () => this.nativeTrack(uri, job)],
        ["Raw Spotify metadata", () => this.rawMetadataTrack(uri, job)],
        ["Spotify Web API", () => this.webTrack(uri, job)],
        ["Current player", () => this.currentTrack(uri)],
      ],
      job,
    );
    this.cache.save();
    return value;
  }
  async recordingIdentity(uri, job = {}, options = {}) {
    idFromUri(uri, "track");
    check(job);
    const { remoteFallback = true } = options || {};
    const cacheKey = remoteFallback ? `recording-identity-v2-full:${uri}` : `recording-identity-v2-native:${uri}`;
    const cached = this.cache.get(`recording-identity-v2-full:${uri}`) || (!remoteFallback ? this.cache.get(cacheKey) : null);
    if (cached) return { ...cached, uri };

    let merged = null;
    const sources = [];
    const mergeRich = (candidate, sourceLabel) => {
      if (!candidate || typeof candidate !== "object") return;
      const returnedUri = isTrack(candidate.uri) ? candidate.uri : "";
      const canonicalUri = isTrack(candidate.canonicalUri) ? candidate.canonicalUri : "";
      const relinkedUri = returnedUri && returnedUri !== uri
        ? returnedUri : canonicalUri && canonicalUri !== uri ? canonicalUri : "";
      const base = merged || normalizeTrack({ uri, title: uri, artists: [] });
      if (relinkedUri) {
        // The returned recording is a useful candidate, but its descriptive
        // fields and ISRC cannot establish the identity of the selected URI.
        const alternatives = new Set([...(base.alternatives || []), relinkedUri,
          ...(Array.isArray(candidate.alternatives) ? candidate.alternatives.filter(isTrack) : [])]);
        alternatives.delete(uri);
        merged = {
          ...base,
          canonicalUri: base.canonicalUri && base.canonicalUri !== uri ? base.canonicalUri : relinkedUri,
          alternatives: [...alternatives].slice(0, 16),
        };
        if (sourceLabel && !sources.includes(sourceLabel + " (relinked)")) sources.push(sourceLabel + " (relinked)");
        return;
      }
      const artists = (Array.isArray(candidate.artists) && candidate.artists.some((a) => a?.uri || a?.name))
        ? candidate.artists.map((a, idx) => ({
            name: a?.name || base.artists?.[idx]?.name || "",
            uri: a?.uri || base.artists?.[idx]?.uri || "",
          }))
        : base.artists;
      const alts = new Set([...(base.alternatives || []), ...(candidate.alternatives || [])]);
      alts.delete(uri);
      merged = {
        ...base,
        uri,
        title: (base.title && base.title !== uri && base.title !== "Unknown track") ? base.title : (candidate.title || base.title),
        artist: base.artist || candidate.artist || artists.map((a) => a.name).filter(Boolean).join(", "),
        artists,
        album: base.album || candidate.album || "",
        albumUri: base.albumUri || candidate.albumUri || "",
        image: base.image || candidate.image || "",
        durationMs: base.durationMs ?? candidate.durationMs ?? null,
        explicit: typeof base.explicit === "boolean" ? base.explicit : (typeof candidate.explicit === "boolean" ? candidate.explicit : null),
        releaseDate: base.releaseDate || candidate.releaseDate || "",
        releaseType: base.releaseType || candidate.releaseType || "",
        isrc: base.isrc || candidate.isrc || "",
        canonicalUri: base.canonicalUri || (isTrack(candidate.canonicalUri) ? candidate.canonicalUri : ""),
        alternatives: [...alts].slice(0, 16),
        originalTitle: base.originalTitle || candidate.originalTitle || "",
        versionTitle: base.versionTitle || candidate.versionTitle || "",
      };
      if (sourceLabel && !sources.includes(sourceLabel)) sources.push(sourceLabel);
    };

    const runStep = async (fn) => {
      check(job);
      try {
        return await fn();
      } catch (error) {
        check(job);
        if (status(error) === 429) throw error;
        return null;
      }
    };

    const nat = await runStep(() => this.nativeTrack(uri, job));
    if (nat) mergeRich(nat, "Native metadata");

    if (remoteFallback) {
      if (!merged || !merged.isrc || typeof merged.explicit !== "boolean" || (!merged.alternatives?.length && !merged.versionTitle)) {
        const raw = await runStep(() => this.rawMetadataTrack(uri, job));
        if (raw) mergeRich(raw, "Spotify raw metadata");
      }

      if (!merged || !merged.isrc || typeof merged.explicit !== "boolean") {
        const probe = await runStep(() => this.probeExtendedMetadata([uri], job));
        if (Number(probe?.fatalStatus) === 429) {
          throw new RequestError("HTTP 429", 429);
        }
        const entry = probe?.entries?.find((e) => e.uri === uri && !e.malformed && e.statusCode === 200);
        if (entry?.metadata) mergeRich(entry.metadata, "Spotify batch metadata");
      }

      if (!merged || !merged.isrc) {
        const web = await runStep(() => this.webTrack(uri, job));
        if (web) mergeRich(web, "Spotify Web API");
      }
    }

    check(job);
    if (!merged) {
      const current = this.currentTrack(uri);
      return {
        ...current,
        uri,
        canonicalUri: "",
        alternatives: [],
        originalTitle: "",
        versionTitle: "",
        identitySource: "Current player (ISRC unavailable)",
      };
    }
    if (merged.title === uri || merged.title === "Unknown track") {
      try {
        const current = this.currentTrack(uri);
        mergeRich(current, "Current player");
      } catch {}
    }
    const result = {
      ...merged,
      uri,
      identitySource: sources.join(" + ") || "Spotify metadata",
    };
    this.cache.set(cacheKey, result, 15 * 60 * 1000);
    try { this.cache.save(); } catch {}
    return result;
  }
  async hydrate(rows, job, progress = (_message) => {}, album) {
    let count = 0;
    return mapLimit(
      rows,
      2,
      async (row, index) => {
        check(job);
        if (!isTrack(row.uri)) return row;
        const metadata = await this.routes(
          `Track ${index + 1}`,
          [
            ["Current player", () => this.currentTrack(row.uri)],
            ["Native metadata", () => this.nativeTrack(row.uri, job)],
            ["Raw Spotify metadata", () => this.rawMetadataTrack(row.uri, job)],
            ["Spotify Web API", () => this.webTrack(row.uri, job)],
          ],
          job,
        );
        progress(`Read metadata ${++count} of ${rows.length}`);
        const track = album ? withAlbum(metadata, album) : metadata;
        // Keep collection timestamps and duplicate occurrences while enriching metadata.
        return {
          ...track,
          sourceIndex: index,
          rowId: row.rowId || row.itemId || "",
          addedAt: Number.isFinite(row.addedAt)
            ? row.addedAt
            : /^\d+$/.test(row.timestamp || "")
              ? Number(row.timestamp)
              : null,
        };
      },
      job,
    );
  }
  async nativeAlbum(uri, job, progress) {
    const album = await this.native("getAlbum", uri, job);
    if (!album || !Array.isArray(album.discs))
      throw new ReadError("album metadata unavailable");
    const rows = album.discs.flatMap((disc) =>
      Array.isArray(disc.tracks) ? disc.tracks.map((uri) => ({ uri })) : [],
    );
    const rawCount = Array.isArray(album.raw?.disc)
      ? album.raw.disc.reduce(
          (n, disc) => n + (Array.isArray(disc.track) ? disc.track.length : 0),
          0,
        )
      : rows.length;
    if (
      !rows.length ||
      rows.length !== rawCount ||
      rows.some((row) => !isTrack(row.uri))
    )
      throw new ReadError("Incomplete album track list");
    if (rows.length > MAX_ITEMS)
      throw new ReadError(`Album exceeds ${MAX_ITEMS} items`);
    const tracks = await this.hydrate(rows, job, progress, { ...album, uri });
    return {
      uri,
      name: album.name || "Album",
      tracks,
      source: "Native album metadata",
      skipped: 0,
    };
  }
  async webAlbum(uri, job, progress) {
    const { id } = idFromUri(uri, "album"),
      album = await this.spotify(`/albums/${id}`);
    if (!album?.name) throw new ReadError("album metadata unavailable");
    const rows = await this.paged(`/albums/${id}/tracks`, job, progress);
    const tracks = trackRows(rows.map((item) => ({ ...item, album })));
    return {
      uri,
      name: album.name,
      tracks,
      source: "Spotify Web API",
      skipped: rows.length - tracks.length,
    };
  }
  async nativePlaylist(uri, job, progress) {
    const page = await this.native("getPlaylist", uri, job);
    if (!Array.isArray(page?.items))
      throw new ReadError("playlist metadata unavailable");
    if (
      page.truncated ||
      page.position !== 0 ||
      !Number.isInteger(page.length) ||
      page.length !== page.items.length
    )
      throw new ReadError("Incomplete native playlist response");
    if (page.length > MAX_ITEMS)
      throw new ReadError(`Playlist exceeds ${MAX_ITEMS} items`);
    const hydrated = await this.hydrate(page.items, job, progress);
    const tracks = hydrated.filter((t) => isTrack(t.uri));
    return {
      uri,
      name: page.name || "Playlist",
      tracks,
      source: "Native playlist metadata",
      skipped: page.items.length - tracks.length,
    };
  }
  async webPlaylist(uri, job, progress) {
    const { id } = idFromUri(uri, "playlist");
    let rows, meta;
    // A metadata 404 must not prevent trying the independently addressable item endpoint.
    try {
      meta = await this.spotify(`/playlists/${id}`);
    } catch (error) {
      if (![401, 403, 404].includes(status(error))) throw error;
    }
    try {
      rows = await this.paged(`/playlists/${id}/items`, job, progress);
    } catch (error) {
      if (![404, 405].includes(status(error))) throw error;
      rows = await this.paged(`/playlists/${id}/tracks`, job, progress);
    }
    const tracks = trackRows(rows);
    return {
      uri,
      name: meta?.name || "Playlist",
      tracks,
      source: "Spotify Web API",
      skipped: rows.length - tracks.length,
    };
  }
  async rpcPlaylist(uri, job, progress) {
    let rows = [],
      offset = 0,
      name = "Playlist";
    while (true) {
      check(job);
      const page = await this.api.Playlists.get(uri, { offset, limit: 100 });
      check(job);
      if (!Array.isArray(page?.items))
        throw new ReadError("Native playlist reader unavailable");
      if (page.offset !== undefined && page.offset !== offset)
        throw new ReadError("Incomplete native playlist response");
      name = page.name || name;
      rows.push(...page.items);
      offset += page.items.length;
      progress?.(`Loaded ${offset} native playlist rows`);
      if (
        rows.length > MAX_ITEMS ||
        (offset < page.total && rows.length >= MAX_ITEMS)
      )
        throw new ReadError(`Playlist exceeds ${MAX_ITEMS} items`);
      if (Number.isFinite(page.total) && offset === page.total) break;
      if (Number.isFinite(page.total) && offset > page.total)
        throw new ReadError("Incomplete native playlist response");
      if (!Number.isFinite(page.total))
        throw new ReadError(
          "Native reader omitted the total; completeness cannot be verified",
        );
      if (!page.items.length)
        throw new ReadError("Incomplete native playlist response");
    }
    const hydrated = await this.hydrate(rows, job, progress),
      tracks = hydrated.filter((t) => isTrack(t.uri));
    return {
      uri,
      name,
      tracks,
      source: "Native read-only playlist fallback",
      skipped: rows.length - tracks.length,
    };
  }
  async spotifyUsername(hint, job = {}) {
    if (hint) {
      if (!validUsername(hint))
        throw new ReadError(
          "Enter your Spotify username, not a display name or URL",
        );
      return hint;
    }
    if (!this.accountReads.has(job))
      this.accountReads.set(job, this.resolveSpotifyUsername(job));
    return this.accountReads.get(job);
  }
  async resolveSpotifyUsername(job) {
    check(job);
    let context;
    try {
      context = this.api.Player?.getState?.().contextUri;
    } catch {}
    const current = likedInput(context);
    if (current?.username) return current.username;
    const user = await this.routes(
      "Account",
      [
        ["Captured native account", async () => {
          if (typeof this.api.LikedSongs?.getAccount !== "function") throw new ReadError("not exposed by this host");
          let timer;
          try {
            return await Promise.race([
              this.api.LikedSongs.getAccount(),
              new Promise((_, reject) => { timer = setTimeout(() => reject(new ReadError("account read timed out")), 3000); }),
            ]);
          } finally { clearTimeout(timer); }
        }],
        [
          "Native account",
          async () => {
            if (typeof this.api.User?.getCurrent !== "function")
              throw new ReadError("not exposed by this host");
            let timer;
            try {
              return await Promise.race([
                this.api.User.getCurrent(),
                new Promise((_, reject) => {
                  timer = setTimeout(
                    () => reject(new ReadError("account read timed out")),
                    17000,
                  );
                }),
              ]);
            } finally {
              clearTimeout(timer);
            }
          },
        ],
        ["Spotify profile", () => this.spotify("/me")],
      ],
      job,
    );
    let username;
    if (typeof user?.uri === "string")
      try {
        username = decodeURIComponent(
          /^spotify:user:([^:]+)$/.exec(user.uri)?.[1] || "",
        );
      } catch {}
    if (!validUsername(username)) username = user?.username || user?.id;
    if (!validUsername(username))
      throw new ReadError(
        "Account username unavailable. Enter your Spotify username in the Liked Songs username field",
      );
    return username;
  }
  async hydrateLikes(rows, job, progress, savedMetadata = new Map()) {
    // Liked Songs context/paging often contains membership and timestamps but
    // intentionally omits per-track metadata. Looking up every missing item
    // one by one took many minutes for large libraries. Keep this path local:
    // preserve any metadata already supplied by Spotify or the saved snapshot,
    // and represent the rest as URI-backed rows. Callers can still sort/play by
    // membership/URI; metadata recovery must be an explicit, bounded operation.
    const tracks = [];
    for (let index = 0; index < rows.length; index++) {
      check(job);
      const row = rows[index];
      const saved = savedMetadata.get(row.uri);
      const source = row.metadataTrack || (saved && !saved.metadataUnavailable ? saved : null);
      const track = source
        ? normalizeTrack({ ...source, uri: row.uri })
        : {
            ...normalizeTrack({ uri: row.uri, name: "Track metadata unavailable", artists: [] }),
            metadataUnavailable: true,
            metadataStatus: "Spotify's Liked Songs feed did not include track details. The saved URI is retained; per-track lookups were skipped to keep this library load fast.",
          };
      tracks.push({
        ...track,
        uri: row.uri,
        addedAt: Number.isFinite(row.addedAt) ? row.addedAt : track.addedAt,
        sourceIndex: index,
        liked: true,
      });
    }
    progress?.(`Prepared ${tracks.length} liked songs without per-track metadata requests`);
    return tracks;
  }
  async likedCollection(hint, job, progress, savedMetadata) {
    const accountStarted = this.clock();
    const username = await this.spotifyUsername(hint, job);
    const accountMs = this.elapsedMs(accountStarted);
    const pageReadStarted = this.clock();
    const rows = [],
      seen = new Set(),
      cursors = new Set();
    let token = "",
      sync = "",
      scanned = 0;
    while (true) {
      check(job);
      if (cursors.has(token))
        throw new ReadError("Collection pagination repeated a cursor");
      cursors.add(token);
      if (cursors.size > MAX_LIKED_PAGES)
        throw new ReadError(`Saved library scan exceeds ${MAX_LIKED_PAGES} pages`);
      let bytes = await this.nativeLiked({ kind: "collection", username, cursor: token, limit: 100 }, job);
      if (bytes === null) {
        const access = this.api.Platform.Session.accessToken;
        if (!access) throw new ReadError("Spotify session unavailable");
        bytes = await this.request(
          "https://spclient.wg.spotify.com/collection/v2/paging",
          {
            method: "POST",
            readOnly: true,
            responseType: "bytes",
            headers: {
              Authorization: `Bearer ${access}`,
              Accept: "application/vnd.collection-v2.spotify.proto",
              "Content-Type": "application/vnd.collection-v2.spotify.proto",
            },
            body: encodeCollectionPage(username, token),
          },
        );
      }
      check(job);
      let page;
      try {
        page = decodeCollectionPage(bytes);
      } catch (error) {
        const detail = /^(Invalid|Truncated|Unsupported|Collection)/.test(error.message || "")
          ? ` (${error.message.slice(0, 120)})` : "";
        throw new ReadError(`Incomplete or invalid saved collection response${detail}`);
      }
      if (sync && page.sync && sync !== page.sync)
        throw new ReadError(
          "Saved collection changed during loading; retry the read",
        );
      if (page.sync) sync = page.sync;
      scanned += page.items.length;
      for (const item of page.items) {
        if (item.removed || !isTrack(item.uri)) continue;
        if (seen.has(item.uri))
          throw new ReadError(
            "Saved collection repeated a track; retry the read",
          );
        seen.add(item.uri);
        rows.push(item);
      }
      if (rows.length > MAX_LIKED_ITEMS || scanned > 1000000)
        throw new ReadError(`Liked Songs exceeds ${MAX_LIKED_ITEMS} tracks or the saved-item scan guard`);
      progress?.(
        `Read ${rows.length} liked songs (${scanned} saved items checked)`,
      );
      if (!page.next) break;
      if (!page.items.length)
        throw new ReadError(
          "Saved collection returned an empty nonterminal page",
        );
      token = page.next;
    }
    const pageReadMs = this.elapsedMs(pageReadStarted);
    const metadataStarted = this.clock();
    const tracks = await this.hydrateLikes(rows, job, progress, savedMetadata);
    return {
      uri: LIKED_URI,
      name: "Liked Songs",
      tracks,
      source: "Spotify saved collection",
      skipped: 0,
      loadTiming: { accountMs, pageReadMs, metadataEnrichmentMs: this.elapsedMs(metadataStarted) },
    };
  }
  async likedWeb(job, progress) {
    const pageReadStarted = this.clock();
    const rows = await this.paged("/me/tracks", job, progress, MAX_LIKED_ITEMS),
      tracks = trackRows(rows).map((t) => ({ ...t, liked: true }));
    return {
      uri: LIKED_URI,
      name: "Liked Songs",
      tracks,
      source: "Spotify saved-tracks API",
      skipped: rows.length - tracks.length,
      loadTiming: { pageReadMs: this.elapsedMs(pageReadStarted), metadataEnrichmentMs: 0 },
    };
  }
  async likedContext(hint, job, progress, onMembership, savedMetadata = new Map()) {
    const accountStarted = this.clock();
    const username = await this.spotifyUsername(hint, job);
    const accountMs = this.elapsedMs(accountStarted);
    const contextUri = `spotify:user:${encodeURIComponent(username)}:collection`;
    const request = async (url) => {
      check(job);
      url = contextPageUrl(url);
      const bytes = await this.nativeLiked({ kind: "context", url }, job);
      if (bytes !== null) {
        try {
          const text = bytes.toString("utf8");
          if (!Buffer.from(text, "utf8").equals(bytes)) throw new Error();
          const value = JSON.parse(text);
          if (!value || typeof value !== "object" || Array.isArray(value)) throw new Error();
          return value;
        } catch { throw new ReadError("Invalid native Liked Songs JSON response."); }
      }
      const token = this.api.Platform.Session.accessToken;
      if (!token) throw new ReadError("Spotify session unavailable");
      return this.request(url, {
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: "application/json",
        },
      });
    };
    const contextStarted = this.clock();
    const context = await request(`/context-resolve/v1/${contextUri}`);
    const contextResolveMs = this.elapsedMs(contextStarted);
    check(job);
    if (
      context.loading ||
      !Array.isArray(context.pages) ||
      !context.pages.length
    )
      throw new ReadError("Liked Songs context is not fully loaded");
    if (context.uri && context.uri !== contextUri && context.uri !== LIKED_URI)
      throw new ReadError("Resolver returned a different collection");
    const pages = [...context.pages],
      scheduled = new Set(),
      processed = new Set(),
      seenTracks = new Set(),
      rows = [];
    context.pages = []; // Release the response's page references as each page is consumed.
    for (const p of pages) {
      const u = p.page_url || p.pageUrl;
      if (u) scheduled.add(contextPageUrl(u));
    }
    const pageReadStarted = this.clock();
    for (let i = 0; i < pages.length; i++) {
      check(job);
      if (i >= MAX_LIKED_PAGES)
        throw new ReadError(`Liked Songs context exceeds ${MAX_LIKED_PAGES} pages`);
      let page = pages[i];
      if (page.loading)
        throw new ReadError("Liked Songs page is still loading");
      const pageUrl = page.page_url || page.pageUrl;
      if (pageUrl) {
        const url = contextPageUrl(pageUrl);
        if (processed.has(url)) throw new ReadError("Liked Songs page loop");
        processed.add(url);
        if (!Array.isArray(page.tracks)) page = await request(url);
      }
      if (page.loading || !Array.isArray(page.tracks))
        throw new ReadError("Incomplete Liked Songs page");
      for (const item of page.tracks) {
        if (!isTrack(item.uri)) continue;
        if (seenTracks.has(item.uri))
          throw new ReadError("Liked Songs repeated a track during loading");
        seenTracks.add(item.uri);
        rows.push({ uri: item.uri, addedAt: null, metadataTrack: contextTrackMetadata(item) });
      }
      if (rows.length > MAX_LIKED_ITEMS)
        throw new ReadError(`Liked Songs exceeds ${MAX_LIKED_ITEMS} tracks`);
      progress?.(`Read ${rows.length} liked songs`);
      const next = page.next_page_url || page.nextPageUrl;
      if (next) {
        const url = contextPageUrl(next);
        if (processed.has(url)) throw new ReadError("Liked Songs page loop");
        if (!scheduled.has(url)) {
          scheduled.add(url);
          pages.push({ page_url: url });
        }
      }
      pages[i] = null;
    }
    const count = context.metadata?.track_count;
    if (/^\d+$/.test(String(count)) && Number(count) !== rows.length)
      throw new ReadError("Incomplete Liked Songs context track count");
    onMembership?.(rows.map(row => row.uri), rows);
    const pageReadMs = this.elapsedMs(pageReadStarted);
    const metadataStarted = this.clock();
    const tracks = await this.hydrateLikes(rows, job, progress, savedMetadata);
    return {
      uri: LIKED_URI,
      name: "Liked Songs",
      tracks,
      source: "Spotify Liked Songs context",
      skipped: 0,
      loadTiming: {
        accountMs,
        contextResolveMs,
        pageReadMs,
        metadataEnrichmentMs: this.elapsedMs(metadataStarted),
      },
    };
  }

  elapsedMs(started) {
    return Math.max(0, Math.round((this.clock() - started) * 10) / 10);
  }

  async likedSnapshotAccount(job, hint) {
    const hintedAccount = likedAccountKey(hint);
    if (!hint) {
      try { return likedAccountKey(await this.spotifyUsername("", job)); }
      catch { check(job); return ""; }
    }
    const readers = [
      [this.api.LikedSongs?.getAccount, this.api.LikedSongs],
      [this.api.User?.getCurrent, this.api.User],
    ];
    for (const [read, owner] of readers) {
      if (typeof read !== "function") continue;
      let timer;
      try {
        const user = await Promise.race([
          Promise.resolve().then(() => read.call(owner)),
          new Promise((_, reject) => {
            timer = setTimeout(() => reject(new Error("account read timed out")), 3000);
          }),
        ]);
        check(job);
        let username = "";
        if (typeof user?.uri === "string") {
          try { username = decodeURIComponent(/^spotify:user:([^:]+)$/.exec(user.uri)?.[1] || ""); } catch {}
        }
        if (!validUsername(username)) username = user?.username || user?.id || "";
        if (validUsername(username)) return likedAccountKey(username);
      } catch {
        check(job);
      } finally {
        clearTimeout(timer);
      }
    }
    // A saved username is the selected owner for this read. Keep it as the
    // cache key when this host cannot expose a current-account identity; if a
    // reader did identify a different account, the caller still rejects the
    // mismatch below.
    return hintedAccount;
  }

  async likedSongs(job = {}, progress, hint = "", options = {}) {
    const started = this.clock();
    const attempts = [];
    let cacheReadMs = 0, cacheWriteMs = 0, cached = null;
    let snapshotSave = "unavailable";
    let snapshotSaveReport = null;
    const cacheAvailable =
      typeof this.likedSnapshots.storage?.read === "function" &&
      typeof this.likedSnapshots.storage?.write === "function";
    let accountKey = cacheAvailable
      ? await this.likedSnapshotAccount(job, hint)
      : "";
    if (accountKey && hint && likedAccountKey(hint) !== accountKey) accountKey = "";
    if (accountKey) {
      const cacheStarted = this.clock();
      try { cached = await this.likedSnapshots.read(accountKey); } catch {}
      check(job);
      cacheReadMs = this.elapsedMs(cacheStarted);
      if (cached) {
        const cacheTiming = {
          version: 1,
          totalMs: this.elapsedMs(started),
          cacheHit: true,
          cacheReadMs,
          cacheWriteMs: 0,
          snapshotSave: "saved",
          selectedRoute: "local snapshot",
          attempts: [],
          details: {},
        };
        try {
          options.onSnapshot?.({
            ...cached,
            source: `Cached snapshot${cached.source ? ` · ${cached.source}` : ""}`,
            cacheSnapshot: true,
            cacheFetchedAt: cached.fetchedAt,
            loadTiming: cacheTiming,
          });
        } catch {}
        progress?.(`Showing ${cached.tracks.length} cached liked songs while refreshing`);
      }
    }
    const timed = (stage, read) => async () => {
      const stageStarted = this.clock();
      let outcome = "complete";
      try {
        return await read();
      } catch (error) {
        outcome = "failed";
        throw error;
      } finally {
        attempts.push({ stage, outcome, durationMs: this.elapsedMs(stageStarted) });
      }
    };
    const timing = () => ({
      version: 1,
      totalMs: this.elapsedMs(started),
      cacheHit: Boolean(cached),
      cacheReadMs,
      cacheWriteMs,
      snapshotSave,
      snapshotSaveReport,
      attempts: [...attempts],
    });
    const savedMetadata = new Map((cached?.tracks || []).map(track => [track.uri, track]));
    let contextUris = null, contextFallbackRows = null, contextMetadataIncomplete = false;
    const alignToContext = async read => {
      const result = await read();
      // A membership mismatch must not discard metadata already read from the
      // same account. Only context membership authorizes the final preview.
      for (const track of result.tracks) {
        if (!track.metadataUnavailable) savedMetadata.set(track.uri, track);
      }
      if (!contextUris) return result;
      const byUri = new Map(result.tracks.map(track => [track.uri, track]));
      if (byUri.size !== contextUris.length || contextUris.some(uri => !byUri.has(uri)))
        throw new ReadError("Alternate Liked Songs route did not match the selected account's complete context");
      return {
        ...result,
        tracks: contextUris.map((uri, sourceIndex) => ({ ...byUri.get(uri), sourceIndex })),
      };
    };
    try {
      let result;
      const contextRead = timed("context", () => this.likedContext(
        hint,
        job,
        progress,
        (uris, rows) => {
          contextUris = uris;
          contextFallbackRows = rows;
          contextMetadataIncomplete = rows.some(row => !row.metadataTrack);
        },
        savedMetadata,
      ));
      const webRead = timed("web", () => alignToContext(() => this.likedWeb(job, progress)));
      const collectionRead = timed("collection", () => alignToContext(() => this.likedCollection(hint, job, progress, savedMetadata)));
      const failures = [];
      const reportProgress = progress;
      // Keep controlled route failures visible during a long metadata fallback.
      // reason() removes provider response bodies, credentials and account data.
      progress = message => reportProgress?.(
        failures.length ? `${message}. Earlier read routes: ${failures.join("; ")}` : message,
      );
      const attempt = async (name, read) => {
        try {
          const value = await read();
          check(job);
          return value;
        } catch (error) {
          check(job);
          if (status(error) === 429)
            throw new ReadError(`Liked Songs: provider rate limit (HTTP 429). Wait before retrying.`);
          failures.push(`${name}: ${reason(error)}`);
          progress?.(`Trying the next Liked Songs read route`);
          return null;
        }
      };

      result = await attempt("Liked Songs context", contextRead);
      const fastRoutes = contextMetadataIncomplete
        ? [["Saved tracks API", webRead], ["Saved collection", collectionRead]]
        : [["Saved collection", collectionRead], ["Saved tracks API", webRead]];
      for (const [name, read] of fastRoutes) {
        if (result) break;
        result = await attempt(name, read);
      }
      if (!result && contextFallbackRows) {
        // Keep the context reader as a last resort for hosts that cannot access
        // either paged source. The fast routes get a chance first, so an
        // incomplete context no longer starts one request per song when a
        // complete paged source is available.
        const metadataStarted = this.clock();
        const tracks = await timed("context-metadata", () => this.hydrateLikes(contextFallbackRows, job, progress, savedMetadata))();
        result = {
          uri: LIKED_URI,
          name: "Liked Songs",
          tracks,
          source: "Spotify Liked Songs context metadata fallback",
          skipped: 0,
          loadTiming: { metadataEnrichmentMs: this.elapsedMs(metadataStarted) },
        };
      }
      if (!result) {
        const error = new ReadError(
          `Liked Songs could not be read. ${failures.join("; ")}. Check that this item opens in Spotify. No partial preview was used.`,
        );
        error.readFailures = failures;
        throw error;
      }
      if (accountKey) {
        check(job);
        const cacheStarted = this.clock();
        let reconciledTracks = null;
        try {
          snapshotSave = await this.likedSnapshots.save({
            accountKey,
            tracks: result.tracks,
            skipped: result.skipped,
            source: result.source,
            onReconciled: (tracks) => { reconciledTracks = tracks; },
          }) ? "saved" : "failed";
          snapshotSaveReport = this.likedSnapshots.lastSaveReport;
        } catch { snapshotSave = "failed"; }
        cacheWriteMs = this.elapsedMs(cacheStarted);
        if (Array.isArray(reconciledTracks) && reconciledTracks.length === result.tracks.length) {
          result.tracks = result.tracks.map((track, index) => {
            const synced = reconciledTracks[index];
            return synced?.uri === track.uri ? reconcileTrackMetadata(track, synced) : track;
          });
        }
      }
      result.loadTiming = { ...timing(), selectedRoute: result.source, details: result.loadTiming ?? {} };
      if (accountKey) result.metadataAccountKey = accountKey;
      try { options.onLoaded?.(result); } catch {}
      return result;
    } catch (error) {
      if (error && typeof error === "object") error.loadTiming = timing();
      throw error;
    } finally {
      this.cache.save();
    }
  }
  async collection(input, job, progress, options = {}) {
    const liked = likedInput(input);
    if (liked)
      return this.likedSongs(job, progress, options.username || liked.username, options);
    const uri = spotifyUri(input),
      { kind } = idFromUri(uri);
    try {
      if (kind === "track")
        return {
          uri,
          name: "Track",
          tracks: [await this.track(uri, job)],
          source: "Spotify metadata",
          skipped: 0,
        };
      if (kind === "album")
        return await this.routes(
          "Album",
          [
            [
              "Native album metadata",
              () => this.nativeAlbum(uri, job, progress),
            ],
            ["Spotify Web API", () => this.webAlbum(uri, job, progress)],
          ],
          job,
        );
      if (kind === "playlist")
        return await this.routes(
          "Playlist",
          [
            [
              "Native playlist metadata",
              () => this.nativePlaylist(uri, job, progress),
            ],
            ["Spotify Web API", () => this.webPlaylist(uri, job, progress)],
            [
              "Native playlist reader",
              () => this.rpcPlaylist(uri, job, progress),
            ],
          ],
          job,
        );
      throw new ReadError(
        "Load a playlist, album, or track. Artist discographies are not supported.",
      );
    } finally {
      this.cache.save();
    }
  }
  async identifyTrack(track, job) {
    // Albums preserve artist GIDs; the SDK's normalized track model does not.
    // Resolve those identifiers through Spotify's own read-only metadata service.
    const key = `identified:${track.uri}`,
      cached = this.cache.get(key);
    if (cached) return { ...track, ...cached };
    check(job);
    // For the current album, reuse the host's authenticated metadata reader so
    // artist identification does not depend on a separate HTTP client header.
    let state;
    try {
      state = this.api.Player?.getState?.();
    } catch {}
    if (
      state?.trackUri === track.uri &&
      /^spotify:album:[A-Za-z0-9]{22}$/.test(state.contextUri || "")
    ) {
      try {
        const album = await this.native("getAlbum", state.contextUri, job);
        if (album?.discs?.some((disc) => disc.tracks?.includes(track.uri))) {
          const enriched = withAlbum(track, album);
          if (enriched.artists.some((artist) => artist.uri)) {
            this.cache.set(key, enriched);
            return enriched;
          }
        }
      } catch (error) {
        check(job);
        if (status(error) === 429) throw error;
      }
    }
    const token = this.api.Platform.Session.accessToken;
    if (!token) throw new ReadError("Spotify session unavailable");
    const raw = await this.request(
      `https://spclient.wg.spotify.com/metadata/4/track/${uriToHex(track.uri)}?market=from_token`,
      {
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: "application/json",
        },
      },
    );
    check(job);
    const metadata = rawTrack(raw, track.uri);
    if (metadata.uri !== track.uri) metadata.uri = track.uri;
    const result = {
      ...track,
      artists: metadata.artists.length ? metadata.artists : track.artists,
      albumUri: metadata.albumUri || track.albumUri,
      releaseDate: metadata.releaseDate || track.releaseDate,
    };
    this.cache.set(key, result);
    return result;
  }
  async artistGenres(track, job) {
    let identified = track;
    if (
      !track.artists.some((a) => /^spotify:artist:[A-Za-z0-9]{22}$/.test(a.uri))
    )
      identified = await this.identifyTrack(track, job);
    const ids = [
      ...new Set(
        identified.artists
          .map((a) => a.uri)
          .filter((uri) => /^spotify:artist:[A-Za-z0-9]{22}$/.test(uri)),
      ),
    ];
    if (!ids.length) throw new ReadError("Artist identifiers unavailable");
    const tags = [];
    for (const uri of ids) {
      check(job);
      const key = `artist-genres:${uri}`;
      let genres = this.cache.get(key);
      if (!genres) {
        let shared = this.inflight.get(key);
        if (!shared) {
          shared = (async () => {
            try {
              const artist = await this.native("getArtist", uri);
              const values = nativeGenres(artist);
              if (values.length) return values;
            } catch (error) {
              if (status(error) === 429) throw error;
            }
            try {
              const raw = await this.rawMetadata("artist", uri, job);
              const values = nativeGenres(raw);
              if (values.length) return values;
            } catch (error) {
              check(job);
              if (status(error) === 429) throw error;
            }
            // Avoid repeating an unavailable Web-API artist request for every track by this artist.
            if ((this.webUnavailable.get(uri) || 0) > Date.now())
              throw new ReadError("Web artist genres unavailable");
            try {
              const { id } = idFromUri(uri, "artist");
              const artist = await this.spotify(`/artists/${id}`);
              return genreTags(artist?.genres || []);
            } catch (error) {
              if ([401, 403, 404].includes(status(error)))
                this.webUnavailable.set(uri, Date.now() + 300000);
              throw error;
            }
          })();
          this.inflight.set(key, shared);
          shared.finally(() => this.inflight.delete(key)).catch(() => {});
        }
        genres = await shared;
        if (genres.length) this.cache.set(key, genres, 7 * 86400000);
      }
      tags.push(...genres);
    }
    check(job);
    return genreTags(tags);
  }
  async lastfm(params, key) {
    if (!key?.trim())
      throw new Error("Enter your own Last.fm API key to use this provider.");
    const query = new URLSearchParams({
      ...params,
      api_key: key.trim(),
      format: "json",
    });
    let value;
    try {
      value = await this.request(`https://ws.audioscrobbler.com/2.0/?${query}`);
    } catch (error) {
      const code = status(error);
      if (code >= 500)
        throw new RequestError(`Last.fm is temporarily unavailable (HTTP ${code}). Your saved API key was kept; try again later.`, code);
      throw error;
    }
    if (value?.error) {
      const error = new Error(
        `Last.fm rejected this request (code ${Number(value.error) || 0}). Check your API key and username.`,
      );
      error.providerCode = Number(value.error);
      throw error;
    }
    return value;
  }
  async genres(track, options = {}, job) {
    if (track.metadataUnavailable)
      return {
        ...track,
        genres: [],
        genreSource: "Unknown",
        genreStatus: "Track metadata is unavailable.",
      };
    check(job);
    const strategy = options.lastfmFirst ? "lastfm-first" : "spotify-first";
    const key = `genres:${strategy}:${options.key ? "lastfm" : "no-key"}:${options.musicbrainz ? "mb" : "no-mb"}:${track.uri}`,
      cached = this.cache.get(key);
    if (cached) return { ...track, ...cached };
    let tags = [],
      source = "Unknown",
      failure = null,
      lastfmWarning = "";
    const spotify = async () => {
      try {
        tags = await this.artistGenres(track, job);
        if (tags.length) source = "Spotify artist genres";
      } catch (error) {
        check(job);
        if (status(error) === 429) throw error;
        failure = error;
      }
    };
    const lastfm = async () => {
      if (!options.key) return;
      const recent = this.lastfmGenreFailure;
      if (recent?.key === options.key && recent.until > Date.now()) {
        lastfmWarning = recent.warning;
        return;
      }
      const artist = track.artists[0]?.name || track.artist;
      for (const params of [
        {
          method: "track.gettoptags",
          artist,
          track: track.title,
          autocorrect: "1",
        },
        ...(track.album
          ? [
              {
                method: "album.gettoptags",
                artist,
                album: track.album,
                autocorrect: "1",
              },
            ]
          : []),
        { method: "artist.gettoptags", artist, autocorrect: "1" },
      ]) {
        check(job);
        let result;
        try {
          result = await this.lastfm(params, options.key);
        } catch (error) {
          check(job);
          if (error.providerCode === 6 || error.providerCode === 7) continue;
          if (status(error) === 429 || error.providerCode === 29)
            throw new RequestError("Last.fm rate limit (HTTP 429). Wait before retrying.", 429);
          const code = status(error), providerCode = Number(error.providerCode) || 0;
          const temporary = code >= 500 || (!code && !providerCode) || [11, 16].includes(providerCode);
          lastfmWarning = temporary
            ? `Last.fm temporarily unavailable${code ? ` (HTTP ${code})` : ""}. Your saved API key was kept.`
            : `Last.fm rejected the request${providerCode ? ` (code ${providerCode})` : code ? ` (HTTP ${code})` : ""}. Check the saved key and provider settings.`;
          // Do not send a failing request once per song in a large library.
          // A changed key bypasses this in-memory cooldown; nothing is removed.
          this.lastfmGenreFailure = { key: options.key, warning: lastfmWarning, until: Date.now() + 60000 };
          return;
        }
        tags = genreTags(result?.toptags?.tag || []);
        if (tags.length) {
          source = `Last.fm ${params.method.split(".")[0]} tags`;
          break;
        }
      }
    };
    if (options.lastfmFirst) {
      await lastfm();
      if (!tags.length) await spotify();
    } else {
      await spotify();
      if (!tags.length) await lastfm();
    }
    if (!tags.length && options.musicbrainz) {
      try {
        let identified = track;
        if (!track.artists.some(a => /^spotify:artist:[A-Za-z0-9]{22}$/.test(a.uri || ""))) {
          try { identified = await this.identifyTrack(track, job); }
          catch (error) { check(job); if (status(error) === 429) throw error; }
        }
        const value = await this.musicbrainz.artist(identified, job);
        tags = value.genres;
        if (tags.length) source = value.genreSource;
      } catch (error) {
        check(job);
        if (status(error) === 429) throw error;
        failure = error;
      }
    }
    check(job);
    const value = {
      genres: tags,
      genreSource: source,
      genreStatus: tags.length
        ? lastfmWarning ? `${lastfmWarning} Results use ${source}.` : ""
        : [lastfmWarning, failure
          ? `Genre lookup unavailable (${reason(failure)}). Try MusicBrainz fallback or your own Last.fm key for title/artist tag lookup.`
          : "No genre labels were supplied by the other enabled providers."].filter(Boolean).join(" "),
    };
    // Negative/failed results are deliberately not cached across retries.
    if (tags.length) this.cache.set(key, { ...value, genreStatus: "" }, 7 * 86400000);
    if (!options.deferSave) this.cache.save();
    return { ...track, ...value };
  }
  async classify(tracks, options, job, progress = (_message) => {}) {
    let completed = 0;
    try {
      return await mapLimit(
        tracks,
        2,
        async (track) => {
          const value = await this.genres(
            track,
            { ...options, deferSave: true },
            job,
          );
          completed++;
          if (tracks.length <= 1000 || completed % 100 === 0 || completed === tracks.length)
            progress(`Classified ${completed} of ${tracks.length}`);
          return value;
        },
        job,
      );
    } finally {
      this.cache.save();
    }
  }
  async genreInfo(name) {
    const slug = name.toLowerCase().replace(/:/g, "").replace(/ /g, "-");
    if (!/^[a-z0-9&'._+-]{1,120}$/.test(slug))
      throw new ReadError(
        "No genre directory page is available for this name.",
      );
    let data;
    try {
      data = await this.request(
        `https://lucasoe.github.io/spicetify-genres/api/${encodeURIComponent(slug)}.json`,
      );
    } catch (error) {
      if (status(error) === 404)
        throw new ReadError(
          `The genre directory has no page for “${name}”. Your track lookup is still available.`,
        );
      throw error;
    }
    if (!data?.pageProps)
      throw new ReadError("Genre directory returned an invalid page.");
    return data.pageProps;
  }
  async top(provider, username, key, range = "month", kind = "tracks") {
    if (!username.trim())
      throw new Error("Enter the public username for this provider.");
    if (!["tracks", "artists", "albums"].includes(kind))
      throw new Error("Unsupported ranking.");
    if (provider === "statsfm") {
      const period =
        { week: "weeks", month: "months", all: "lifetime" }[range] || "months";
      const data = await this.request(
        `https://api.stats.fm/api/v1/users/${encodeURIComponent(username.trim())}/top/${kind}?range=${period}`,
      );
      if (!Array.isArray(data?.items))
        throw new Error("Stats.fm returned no ranking data.");
      return data.items.slice(0, 50).map((row) => {
        const item = row[kind.slice(0, -1)] || row;
        return {
          title: item.name || "Unknown",
          artist: item.artists?.map((a) => a.name).join(", ") || "",
          count: typeof row.streams === "number" ? row.streams : null,
          listenedMs: typeof row.playedMs === "number" ? row.playedMs : null,
          uri: item.externalIds?.spotify?.[0]
            ? `spotify:${kind.slice(0, -1)}:${item.externalIds.spotify[0]}`
            : "",
        };
      });
    }
    const result = await this.lastfm(
      {
        method: `user.gettop${kind}`,
        user: username.trim(),
        period:
          { week: "7day", month: "1month", all: "overall" }[range] || "1month",
        limit: "50",
      },
      key,
    );
    const items = result[`top${kind}`]?.[kind.slice(0, -1)] || [];
    if (!Array.isArray(items))
      throw new Error("Last.fm returned an invalid ranking.");
    return items.map((row) => ({
      title: row.name || "Unknown",
      artist: row.artist?.name || "",
      count: Number.isFinite(Number(row.playcount))
        ? Number(row.playcount)
        : null,
      listenedMs: null,
      uri: "",
    }));
  }
  async nativeCopy(tracks, name, token, expected, job, progress = (_message) => {}) {
    requireConfirmation(token, expected);
    check(job);
    if (typeof this.api.Playlists?.create !== "function" || typeof this.api.Playlists?.addTracks !== "function")
      throw new Error("Native playlist service is not exposed by this host.");
    if (!name?.trim()) throw new Error("Give the new playlist a name.");
    const uris = tracks.map(t => idFromUri(t.uri, "track").uri);
    if (!uris.length || uris.length > MAX_ITEMS) throw new Error("Preview between 1 and 10,000 tracks first.");
    const storage = this.api.Platform.Storage;
    const journal = beginJournal(storage, { action: "native-copy", startedAt: Date.now(), requested: uris.length, completed: 0, uri: "", phase: "creating" });
    const invoke = async (operation, args) => {
      // A timed-out bridge call may still finish. Never resend it automatically.
      let timer;
      try {
        return await Promise.race([
          Promise.resolve().then(() => operation === "playlists.create"
            ? this.api.Playlists.create(args.name)
            : this.api.Playlists.addTracks(args.uri, args.uris)),
          new Promise((_, reject) => { timer = setTimeout(() => reject(new RequestError("Native playlist request timed out; its outcome is unknown.", 0, true)), 30000); }),
        ]);
      } catch (error) {
        if (error instanceof RequestError) throw error;
        throw nativePlaylistFailure(error) || new RequestError(`Native playlist service: ${reason(error)}.`, status(error), true);
      } finally { clearTimeout(timer); }
    };
    try {
      const created = await invoke("playlists.create", { name: name.trim().slice(0, 100) });
      try { journal.uri = idFromUri(created?.uri, "playlist").uri; }
      catch { throw new RequestError("Native playlist response did not identify the created copy.", 0, true); }
      journal.phase = "adding";
      checkpointJournal(storage, journal);
      for (let i = 0; i < uris.length; i += 100) {
        check(job);
        await invoke("playlists.addTracks", { uri: journal.uri, uris: uris.slice(i, i + 100) });
        journal.completed += Math.min(100, uris.length - i);
        checkpointJournal(storage, journal);
        progress(`Saved ${journal.completed} of ${uris.length} to the native copy`);
        // Let the host render progress/cancellation between acknowledged batches.
        await new Promise(resolve => setTimeout(resolve, 0));
      }
      journal.phase = "complete";
      checkpointJournal(storage, journal);
      return journal;
    } catch (error) {
      const step = journal.uri ? "Adding tracks to the new copy" : "Creating the new copy";
      const warning = recordFailure(storage, journal, error);
      throw new Error(`${step}: ${error.message} Confirmed ${journal.completed}/${uris.length}.${journal.uri ? ` New copy: ${journal.uri}.` : ""}${warning} Inspect Spotify before repeating this action.`);
    }
  }
  async createCopy(
    tracks,
    name,
    token,
    expected,
    job,
    progress = (_message) => {},
  ) {
    requireConfirmation(token, expected);
    check(job);
    if (!name?.trim()) throw new Error("Give the new playlist a name.");
    const uris = tracks.map((t) => idFromUri(t.uri, "track").uri);
    if (!uris.length || uris.length > MAX_ITEMS)
      throw new Error("Preview between 1 and 10,000 tracks first.");
    const storage = this.api.Platform.Storage;
    const journal = beginJournal(storage, {
      action: "copy",
      startedAt: Date.now(),
      requested: uris.length,
      completed: 0,
      uri: "",
      phase: "creating",
    });
    // A verified record is required before sending a write. Unknown outcomes
    // are never retried automatically.
    try {
      const created = await this.spotify("/me/playlists", "POST", {
        name: name.trim().slice(0, 100),
        public: false,
        description: "Created from a preview in Spotify Plus local extensions.",
      });
      journal.uri =
        created?.uri || (created?.id ? `spotify:playlist:${created.id}` : "");
      let id;
      try { ({ id } = idFromUri(journal.uri, "playlist")); }
      catch { throw new RequestError("Spotify did not identify the created copy; its outcome is unknown.", 0, true); }
      journal.phase = "adding";
      checkpointJournal(storage, journal);
      for (let i = 0; i < uris.length; i += 100) {
        check(job);
        await this.spotify(`/playlists/${id}/items`, "POST", {
          uris: uris.slice(i, i + 100),
        });
        journal.completed += Math.min(100, uris.length - i);
        checkpointJournal(storage, journal);
        progress(
          `Saved ${journal.completed} of ${uris.length} to the new copy`,
        );
      }
      journal.phase = "complete";
      checkpointJournal(storage, journal);
      return journal;
    } catch (error) {
      const warning = recordFailure(storage, journal, error);
      throw new Error(
        `${error.message} Confirmed ${journal.completed}/${uris.length} tracks.${journal.uri ? ` New copy: ${journal.uri}.` : ""}${warning} Inspect Spotify before retrying; the source playlist was not changed.`,
      );
    }
  }
  async appendQueue(tracks, token, expected, job, progress = (_message) => {}) {
    requireConfirmation(token, expected);
    check(job);
    const uris = tracks.map((t) => idFromUri(t.uri, "track").uri);
    if (!uris.length || uris.length > 100)
      throw new Error(
        "Queue append is limited to 100 tracks per confirmation. Use a new playlist copy for larger results.",
      );
    const storage = this.api.Platform.Storage;
    const journal = beginJournal(storage, {
      action: "queue-append",
      startedAt: Date.now(),
      requested: uris.length,
      completed: 0,
      phase: "adding",
    });
    try {
      for (const uri of uris) {
        check(job);
        await this.spotify(
          `/me/player/queue?uri=${encodeURIComponent(uri)}`,
          "POST",
        );
        journal.completed++;
        checkpointJournal(storage, journal);
        progress(`Appended ${journal.completed} of ${uris.length}`);
      }
      journal.phase = "complete";
      checkpointJournal(storage, journal);
      return journal;
    } catch (error) {
      const warning = recordFailure(storage, journal, error);
      throw new Error(
        `${error.message} Confirmed ${journal.completed}/${uris.length} appended.${warning} Inspect the queue before retrying. An active player, Premium, or additional Spotify permissions may be required.`,
      );
    }
  }
}

/** Formats internal Liked Songs timings for the loaded collection's status row. */
export function formatLikedLoadTiming(timing) {
  if (!timing || typeof timing !== "object") return "";
  const details = timing.details && typeof timing.details === "object" ? timing.details : {};
  const parts = [];
  const add = (label, value) => {
    if (Number.isFinite(Number(value))) parts.push(label + " " + Math.round(Number(value)) + " ms");
  };
  add("read", timing.totalMs);
  if (timing.cacheHit === true) parts.push("cache hit");
  if (timing.snapshotSave === "saved") parts.push("snapshot saved");
  else if (timing.snapshotSave === "failed") {
    const report = timing.snapshotSaveReport;
    const size = Number.isFinite(report?.serializedBytes) && report.serializedBytes > 0
      ? `, ${Math.ceil(report.serializedBytes / 1024)} KB`
      : "";
    parts.push(`snapshot save failed${report?.status ? ` (${report.status}${size})` : ""}`);
  }
  else if (timing.snapshotSave === "unavailable") parts.push("snapshot unavailable");
  add("cache", timing.cacheReadMs);
  add("cache save", timing.cacheWriteMs);
  add("end-to-end", timing.endToEndMs);
  if (timing.selectedRoute) parts.push("source " + timing.selectedRoute);
  add("account", details.accountMs);
  add("resolve", details.contextResolveMs);
  add("pages", details.pageReadMs);
  add("metadata", details.metadataEnrichmentMs);
  add("genre", details.genreClassificationMs);
  if (Array.isArray(timing.attempts) && timing.attempts.length) {
    parts.push("routes " + timing.attempts.map((attempt) =>
      attempt.stage + " " + Math.round(Number(attempt.durationMs) || 0) + " ms " + attempt.outcome).join(", "));
  }
  return parts.length ? "Liked Songs load timing: " + parts.join(" · ") : "";
}
