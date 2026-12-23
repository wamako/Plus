import { clean, finite, normalizeTitleArtistKey } from "./model.mjs";
import { classifyRecordingVariant, normalizeIsrc } from "./recording-variants.mjs";

export const PLAYLIST_AUDIT_SCHEMA_VERSION = 1;
export const DEFAULT_MIN_ARTIST_RUN = 3;
export const DEFAULT_MIN_ALBUM_RUN = 3;
export const DEFAULT_STALE_DAYS = 180;

const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;
const LOCAL_URI_RE = /^spotify:local:/i;
const PLACEHOLDER_TITLES = new Set(["", "unknown track", "track metadata unavailable"]);

function trackAvailability(track) {
  if (track?.unavailable === true || track?.available === false || track?.is_playable === false) {
    return "unavailable";
  }
  if (track?.available === true || track?.is_playable === true) {
    return "available";
  }
  return "unknown";
}

function primaryArtistInfo(track) {
  const first = Array.isArray(track?.artists) ? track.artists[0] : null;
  const name =
    (typeof first === "string" ? first : first?.name) ||
    String(track?.artist || "").split(",")[0] ||
    "";
  const uri = typeof first === "object" && first?.uri ? String(first.uri).trim() : "";
  const key = uri || clean(name);
  return { name: String(name).trim(), key };
}

function albumInfo(track) {
  const name =
    typeof track?.album === "string"
      ? track.album.trim()
      : String(track?.album?.title || track?.album?.name || "").trim();
  const uri = String(track?.albumUri || track?.album?.uri || "").trim();
  const key = uri || clean(name);
  return { name, key };
}

function hasUsableTitleArtist(track) {
  const title = clean(track?.title || track?.name || "");
  if (!title || PLACEHOLDER_TITLES.has(title)) return false;
  const artist = primaryArtistInfo(track);
  return Boolean(clean(artist.name));
}

function detectRuns(rows, extractor, minRun) {
  const runs = [];
  let start = 0;
  let currentKey = "";
  let currentLabel = "";

  const flush = (endExclusive) => {
    const length = endExclusive - start;
    if (currentKey && length >= minRun) {
      const indices = [];
      const tracks = [];
      for (let i = start; i < endExclusive; i++) {
        indices.push(i);
        tracks.push(rows[i]);
      }
      runs.push({
        key: currentKey,
        label: currentLabel || currentKey,
        startIndex: start,
        endIndex: endExclusive - 1,
        length,
        indices,
        tracks,
      });
    }
  };

  for (let i = 0; i < rows.length; i++) {
    const info = extractor(rows[i]);
    if (!info.key) {
      flush(i);
      currentKey = "";
      currentLabel = "";
      start = i + 1;
      continue;
    }
    if (info.key === currentKey) {
      if (!currentLabel && info.name) currentLabel = info.name;
      continue;
    }
    flush(i);
    currentKey = info.key;
    currentLabel = info.name;
    start = i;
  }
  flush(rows.length);
  return runs;
}

export function auditPlaylist(rows, options = {}) {
  const list = Array.isArray(rows) ? rows : [];
  const minArtistRun =
    Number.isSafeInteger(options.minArtistRun) && options.minArtistRun >= 2
      ? options.minArtistRun
      : DEFAULT_MIN_ARTIST_RUN;
  const minAlbumRun =
    Number.isSafeInteger(options.minAlbumRun) && options.minAlbumRun >= 2
      ? options.minAlbumRun
      : DEFAULT_MIN_ALBUM_RUN;
  const staleDays =
    Number.isFinite(Number(options.staleDays)) && Number(options.staleDays) >= 1
      ? Number(options.staleDays)
      : DEFAULT_STALE_DAYS;
  const nowMs = Number.isFinite(Number(options.nowMs)) ? Number(options.nowMs) : Date.now();
  const staleCutoffMs = nowMs - staleDays * 86400000;

  const unavailable = [];
  const unsupportedItems = [];
  const exactDuplicates = [];
  const variantDuplicates = [];
  const staleEntries = [];

  const unknownAvailability = [];
  const unknownMetadata = [];
  const unknownStaleness = [];
  const unknownExplicit = [];

  const firstByUri = new Map();
  const firstByIsrc = new Map();
  const firstByTitleArtist = new Map();

  for (let i = 0; i < list.length; i++) {
    const track = list[i] || {};
    const uri = String(track.uri || "").trim();

    if (LOCAL_URI_RE.test(uri) || (uri && !TRACK_URI_RE.test(uri))) {
      unsupportedItems.push({
        index: i,
        uri,
        track,
        reason: LOCAL_URI_RE.test(uri)
          ? "Local file track URI"
          : "Non-track or invalid Spotify URI",
      });
    }

    // 1. Availability: unknown stays unknown.
    const avail = trackAvailability(track);
    if (avail === "unavailable") {
      unavailable.push({
        index: i,
        uri,
        track,
        reason: "Track marked unavailable or unplayable by Spotify.",
      });
    } else if (avail === "unknown") {
      unknownAvailability.push({ index: i, uri });
    }

    // Track explicitness unknown status separately without guessing.
    if (typeof track.explicit !== "boolean") {
      unknownExplicit.push({ index: i, uri });
    }

    // 2. Exact & variant duplicates.
    let isExactDup = false;
    if (uri) {
      const kept = firstByUri.get(uri);
      if (kept) {
        isExactDup = true;
        exactDuplicates.push({
          index: i,
          firstIndex: kept.index,
          uri,
          track,
          kept: kept.track,
        });
      } else {
        firstByUri.set(uri, { index: i, track });
      }
    }

    const isrc = normalizeIsrc(track.isrc || track.external_ids?.isrc);
    const hasMeta = hasUsableTitleArtist(track);
    const taKey = hasMeta ? normalizeTitleArtistKey(track) : "";
    if (!hasMeta && !isrc) {
      unknownMetadata.push({ index: i, uri });
    } else if (!isExactDup) {
      let variantMatch = null;
      let matchReason = "";
      if (isrc) {
        const prevIsrc = firstByIsrc.get(isrc);
        if (prevIsrc && prevIsrc.track.uri !== uri) {
          variantMatch = prevIsrc;
          matchReason = "same_isrc";
        } else if (!prevIsrc) {
          firstByIsrc.set(isrc, { index: i, track });
        }
      }
      if (!variantMatch && taKey) {
        const prevTa = firstByTitleArtist.get(taKey);
        if (prevTa && prevTa.track.uri !== uri) {
          variantMatch = prevTa;
          matchReason = "title_artist_variant";
        } else if (!prevTa) {
          firstByTitleArtist.set(taKey, { index: i, track });
        }
      } else if (taKey && !firstByTitleArtist.has(taKey)) {
        firstByTitleArtist.set(taKey, { index: i, track });
      }

      if (variantMatch) {
        const keptVariant = classifyRecordingVariant(variantMatch.track);
        const dupVariant = classifyRecordingVariant(track);
        const differences = [];
        if (keptVariant.primaryKind !== dupVariant.primaryKind) {
          differences.push(
            `variant (${keptVariant.badges[0]} vs ${dupVariant.badges[0]})`,
          );
        }
        if (
          keptVariant.explicitVerified &&
          dupVariant.explicitVerified &&
          keptVariant.explicitStatus !== dupVariant.explicitStatus
        ) {
          differences.push(
            `explicit (${keptVariant.explicitStatus} vs ${dupVariant.explicitStatus})`,
          );
        }
        if (
          keptVariant.durationMs != null &&
          dupVariant.durationMs != null &&
          Math.abs(keptVariant.durationMs - dupVariant.durationMs) > 3000
        ) {
          differences.push("duration");
        }
        variantDuplicates.push({
          index: i,
          firstIndex: variantMatch.index,
          uri,
          keptUri: variantMatch.track.uri || "",
          reason: matchReason,
          differences,
          keptVariant,
          duplicateVariant: dupVariant,
          track,
          kept: variantMatch.track,
        });
      }
    }

    // 3. Stale entries: unknown addedAt or unknown play stats stay unknown.
    const addedAt =
      finite(track.addedAt) ??
      (typeof track.added_at === "string" && Number.isFinite(Date.parse(track.added_at))
        ? Date.parse(track.added_at)
        : null);
    const playCount = finite(track.playCount);
    const lastPlayed = finite(track.lastPlayed);

    const hasPlayStats = playCount != null || lastPlayed != null;
    if (!hasPlayStats) {
      unknownStaleness.push({ index: i, uri, reason: "missing_play_stats" });
    } else if (lastPlayed != null && lastPlayed < staleCutoffMs) {
      staleEntries.push({
        index: i,
        uri,
        track,
        reason: "long_unheard",
        addedAt,
        playCount,
        lastPlayed,
        daysSinceLastPlayed: Math.floor((nowMs - lastPlayed) / 86400000),
      });
    } else if (playCount === 0 && addedAt != null && addedAt < staleCutoffMs) {
      staleEntries.push({
        index: i,
        uri,
        track,
        reason: "added_unplayed",
        addedAt,
        playCount,
        lastPlayed,
        daysSinceAdded: Math.floor((nowMs - addedAt) / 86400000),
      });
    } else if (playCount === 0 && addedAt == null) {
      unknownStaleness.push({ index: i, uri, reason: "missing_added_at" });
    }
  }

  // 4. Repeated artist & album runs.
  const artistRuns = detectRuns(list, primaryArtistInfo, minArtistRun).map((run) => ({
    artist: run.label,
    artistKey: run.key,
    startIndex: run.startIndex,
    endIndex: run.endIndex,
    length: run.length,
    indices: run.indices,
    tracks: run.tracks,
  }));
  const albumRuns = detectRuns(list, albumInfo, minAlbumRun).map((run) => ({
    album: run.label,
    albumKey: run.key,
    startIndex: run.startIndex,
    endIndex: run.endIndex,
    length: run.length,
    indices: run.indices,
    tracks: run.tracks,
  }));

  const totalIssues =
    unavailable.length +
    exactDuplicates.length +
    variantDuplicates.length +
    artistRuns.length +
    albumRuns.length +
    staleEntries.length;

  return {
    schemaVersion: PLAYLIST_AUDIT_SCHEMA_VERSION,
    totalTracks: list.length,
    config: {
      minArtistRun,
      minAlbumRun,
      staleDays,
      nowMs,
    },
    unavailable,
    unsupportedItems,
    exactDuplicates,
    variantDuplicates,
    artistRuns,
    albumRuns,
    staleEntries,
    unknown: {
      availability: unknownAvailability,
      metadata: unknownMetadata,
      staleness: unknownStaleness,
      explicit: unknownExplicit,
    },
    summary: {
      totalTracks: list.length,
      unavailableCount: unavailable.length,
      unsupportedCount: unsupportedItems.length,
      exactDuplicateCount: exactDuplicates.length,
      variantDuplicateCount: variantDuplicates.length,
      artistRunCount: artistRuns.length,
      albumRunCount: albumRuns.length,
      staleCount: staleEntries.length,
      totalIssues,
      unknownAvailabilityCount: unknownAvailability.length,
      unknownMetadataCount: unknownMetadata.length,
      unknownStalenessCount: unknownStaleness.length,
      unknownExplicitCount: unknownExplicit.length,
    },
  };
}
