export const MAX_ITEMS = 10000;
export const idFromUri = (uri, kind) => {
  const value = String(uri ?? "");
  const match =
    /^spotify:(track|album|artist|playlist):([A-Za-z0-9]{22})$/.exec(value);
  if (!match || (kind && match[1] !== kind))
    throw new Error(`Enter a valid Spotify ${kind || "item"} link or URI.`);
  return { kind: match[1], id: match[2], uri: value };
};
export function spotifyUri(input, kind) {
  let value = String(input ?? "").trim();
  if (value.startsWith("https://open.spotify.com/")) {
    const url = new URL(value);
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts[0]?.startsWith("intl-")) parts.shift();
    if (parts.length !== 2) throw new Error("Invalid Spotify link.");
    value = `spotify:${parts[0]}:${parts[1]}`;
  }
  return idFromUri(value, kind).uri;
}
export function clean(value) {
  return String(value ?? "")
    .normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
}
export const finite = (value) =>
  typeof value === "number" && Number.isFinite(value) ? value : null;
export function genreName(value) {
  const name = clean(value).replace(/[_-]/g, " ").replace(/\s+/g, " ");
  const aliases = {
    hiphop: "hip hop",
    rnb: "r&b",
    "r and b": "r&b",
    "drum & bass": "drum and bass",
    dnb: "drum and bass",
    lofi: "lo fi",
  };
  return aliases[name] || name;
}
export function genreTags(values) {
  return [
    ...new Set(
      values
        .map((value) =>
          genreName(typeof value === "string" ? value : value?.name),
        )
        .filter(
          (name) =>
            name &&
            name.length < 80 &&
            !/^\d+$/.test(name) &&
            ![
              "seen live",
              "favorites",
              "favourite",
              "favorite",
              "my favorites",
              "under 2000 listeners",
              "spotify",
              "all",
            ].includes(name),
        ),
    ),
  ];
}
export function normalizeTrack(raw, index = 0) {
  const item = raw?.item ?? raw?.track ?? raw ?? {};
  const artists = (
    Array.isArray(item.artists) ? item.artists : [item.artist || ""]
  ).map((artist) =>
    typeof artist === "string"
      ? { name: artist, uri: "" }
      : {
          name: artist?.name || "",
          uri: artist?.uri || (artist?.id ? `spotify:artist:${artist.id}` : ""),
        },
  );
  const album = item.album || {};
  return {
    uri: item.uri || "",
    title: item.title || item.name || raw?.name || "Unknown track",
    artist: (typeof item.artist === "string" && item.artist.trim()) || artists
      .map((artist) => artist.name)
      .filter(Boolean)
      .join(", "),
    artists,
    album: typeof album === "string" ? album : album.title || album.name || "",
    albumUri: album.uri || "",
    image: album.image || album.images?.[0]?.url || "",
    durationMs: finite(item.durationMs ?? item.duration_ms),
    explicit: typeof item.explicit === "boolean" ? item.explicit : null,
    available: typeof item.is_playable === "boolean" ? item.is_playable : null,
    releaseDate: album.release_date || item.releaseDate || "",
    releaseType: album.album_type || item.releaseType || "",
    addedAt: raw?.added_at ? Date.parse(raw.added_at) : finite(raw?.addedAt),
    popularity: finite(item.popularity),
    isrc: item.external_ids?.isrc || item.isrc || "",
    liked: typeof item.liked === "boolean" ? item.liked : null,
    genres: genreTags(item.genres || []),
    features: item.features || {},
    sourceIndex: index,
    rowId: raw?.rowId || "",
    playCount: finite(item.playCount),
    scrobbles: finite(item.scrobbles),
    lastPlayed: finite(item.lastPlayed),
    rating: finite(item.rating),
  };
}

export function unknownGenreCount(tracks) {
  return (Array.isArray(tracks) ? tracks : []).filter(
    (track) => !Array.isArray(track?.genres) || track.genres.length === 0,
  ).length;
}
const TITLE_ARTIST_PUNCT =
  /[\u0021-\u002f\u003a-\u0040\u005b-\u0060\u007b-\u007e\u00a1-\u00bf\u2000-\u206f\u3000-\u303f\uff00-\uffef]/g;
export function normalizeTitleArtistKey(track) {
  const title = clean(track?.title || "")
    .replace(/\s*[\(\[](?:(?:\d{4}\s+)?(?:feat\.?|ft\.?|with|remaster(?:ed)?|deluxe|expanded|anniversary|bonus|radio\s*edit|single\s*version|album\s*version|explicit|clean|live|acoustic|mono|stereo)|feat\.?|ft\.?|with)[^\)\]]*[\)\]]/gi, " ")
    .replace(/\s+-\s+(?:\d{4}\s+)?(?:remaster(?:ed)?|deluxe|live|acoustic|radio\s*edit|single\s*version).*$/i, "")
    .replace(TITLE_ARTIST_PUNCT, " ")
    .replace(/\s+/g, " ")
    .trim();
  const primary = clean(
    track?.artists?.[0]?.name || String(track?.artist || "").split(",")[0] || "",
  )
    .replace(TITLE_ARTIST_PUNCT, " ")
    .replace(/\s+/g, " ")
    .trim();
  return title && primary ? `${title}::${primary}` : "";
}
export function formatDuration(ms) {
  const safe = Math.max(0, Math.floor(Number(ms) || 0));
  const totalSec = Math.floor(safe / 1000);
  const hours = Math.floor(totalSec / 3600);
  const minutes = Math.floor((totalSec % 3600) / 60);
  const seconds = totalSec % 60;
  if (hours > 0) return `${hours}h ${String(minutes).padStart(2, "0")}m`;
  if (minutes > 0) return `${minutes}m ${String(seconds).padStart(2, "0")}s`;
  return `${seconds}s`;
}
export function formatClockMs(epochMs) {
  const d = new Date(epochMs);
  if (Number.isNaN(d.getTime())) return "";
  const h24 = d.getHours();
  const h12 = h24 % 12 || 12;
  const m = String(d.getMinutes()).padStart(2, "0");
  return `${h12}:${m} ${h24 >= 12 ? "PM" : "AM"}`;
}
export function totalDurationMs(tracks) {
  let sum = 0;
  let known = 0;
  for (const t of tracks || []) {
    const d = finite(t?.durationMs);
    if (d != null && d > 0) {
      sum += d;
      known++;
    }
  }
  return { totalMs: sum, known, total: (tracks || []).length };
}
export function trackMetric(track, metric) {
  if (track.metadataUnavailable && !["added", "liked", "rating", "playCount", "lastPlayed"].includes(metric))
    return null;
  switch (metric) {
    case "title":
      return clean(track.title);
    case "artist":
      return clean(track.artist);
    case "album":
      return clean(track.album);
    case "release":
      return /^\d{4}(-\d{2})?(-\d{2})?$/.test(track.releaseDate)
        ? `${track.releaseDate.slice(0, 4)}-${track.releaseDate.slice(5, 7) || "01"}-${track.releaseDate.slice(8, 10) || "01"}`
        : null;
    case "added":
      return finite(track.addedAt);
    case "duration":
      return finite(track.durationMs);
    case "liked":
      return typeof track.liked === "boolean" ? Number(track.liked) : null;
    case "popularity":
    case "playCount":
    case "scrobbles":
    case "lastPlayed":
    case "rating":
      return finite(track[metric]);
    default:
      return finite(track.features?.[metric]);
  }
}
export function sortTracks(tracks, metric = "title", descending = false) {
  return tracks
    .map((track, index) => ({ track, index }))
    .sort((a, b) => {
      const x = trackMetric(a.track, metric),
        y = trackMetric(b.track, metric);
      if (x == null) return y == null ? a.index - b.index : 1;
      if (y == null) return -1;
      const difference =
        typeof x === "string"
          ? x.localeCompare(String(y))
          : Number(x) - Number(y);
      return (descending ? -difference : difference) || a.index - b.index;
    })
    .map((row) => row.track);
}
export function isForgottenFavorite(track, cutoffMs) {
  const plays = finite(track?.playCount) || 0;
  const rating = finite(track?.rating) || 0;
  const last = finite(track?.lastPlayed);
  if (rating >= 7) return last == null || last < cutoffMs;
  if (plays >= 2) return last != null && last < cutoffMs;
  return false;
}
function dedupeKeyForTrack(track, mode) {
  if (mode === "recording" && track.isrc) return `isrc:${track.isrc.toUpperCase()}`;
  if (mode === "title-artist") return normalizeTitleArtistKey(track) || track.uri;
  return track.uri;
}
export function findDuplicates(tracks, mode = "title-artist") {
  const first = new Map();
  const dupes = [];
  for (let i = 0; i < (tracks || []).length; i++) {
    const track = tracks[i];
    const key = dedupeKeyForTrack(track, mode);
    if (!key) continue;
    const kept = first.get(key);
    if (kept) dupes.push({ duplicate: track, kept, index: i, key });
    else first.set(key, track);
  }
  return dupes;
}
export function filterTracks(tracks, options = {}) {
  const seen = new Set(),
    artists = new Set();
  const selected = genreTags(options.genres || []);
  const exclude = new Set(options.exclude || []);
  const minRating = finite(options.minRating);
  const cutoffMs = finite(options.forgottenDays) != null
    ? (finite(options.nowMs) ?? Date.now()) - options.forgottenDays * 86400000
    : null;
  return tracks.filter((track) => {
    if (exclude.has(track.uri)) return false;
    if (
      options.query &&
      !clean(`${track.title} ${track.artist} ${track.album}`).includes(
        clean(options.query),
      )
    )
      return false;
    if (options.liked === "liked" && track.liked !== true) return false;
    if (options.liked === "unliked" && track.liked !== false) return false;
    if (options.explicit === "clean" && track.explicit !== false) return false;
    if (options.explicit === "explicit" && track.explicit !== true)
      return false;
    if (minRating != null) {
      const r = finite(track.rating);
      if (minRating === -1) { if (r != null) return false; }
      else if (r == null || r < minRating) return false;
    }
    if (cutoffMs != null && !isForgottenFavorite(track, cutoffMs)) return false;
    if (options.availableOnly && track.available !== true) return false;
    if (
      options.releaseTypes?.length &&
      !options.releaseTypes.includes(track.releaseType)
    )
      return false;
    const tags = new Set(genreTags(track.genres || []));
    if (
      selected.length &&
      !(options.match === "all"
        ? selected.every((tag) => tags.has(tag))
        : selected.some((tag) => tags.has(tag)))
    )
      return false;
    if (options.dedupe) {
      const key = dedupeKeyForTrack(track, options.dedupe);
      if (!key || seen.has(key)) return false;
      seen.add(key);
    }
    const primary = clean(
      track.artists?.[0]?.uri || track.artists?.[0]?.name || track.artist,
    );
    if (options.onePerArtist && primary) {
      if (artists.has(primary)) return false;
      artists.add(primary);
    }
    return true;
  });
}
// Each artist contributes only its earliest remaining position in the random
// order. The heap finds the same first non-repeating artist as the old scan,
// without rescanning a dominant artist or shifting the remaining track array.
class ArtistOrderHeap {
  constructor() { this.entries = []; }
  get size() { return this.entries.length; }
  rank(bucket) { return bucket.rows[bucket.offset].rank; }
  push(bucket) {
    const entries = this.entries;
    let index = entries.length;
    entries.push(bucket);
    while (index > 0) {
      const parent = (index - 1) >> 1;
      if (this.rank(entries[parent]) <= this.rank(bucket)) break;
      entries[index] = entries[parent];
      index = parent;
    }
    entries[index] = bucket;
  }
  pop() {
    const entries = this.entries, first = entries[0], last = entries.pop();
    if (entries.length) {
      let index = 0;
      while (index * 2 + 1 < entries.length) {
        const left = index * 2 + 1, right = left + 1;
        const child = right < entries.length && this.rank(entries[right]) < this.rank(entries[left]) ? right : left;
        if (this.rank(last) <= this.rank(entries[child])) break;
        entries[index] = entries[child];
        index = child;
      }
      entries[index] = last;
    }
    return first;
  }
}

export function smartShuffle(tracks, rng = Math.random) {
  const pool = tracks
      .map((track) => ({ track, random: rng() }))
      .sort((a, b) => a.random - b.random)
      .map((row) => row.track),
    result = [];
  const buckets = new Map(), heap = new ArtistOrderHeap();
  for (let rank = 0; rank < pool.length; rank++) {
    const track = pool[rank], artist = clean(track.artists?.[0]?.name || track.artist);
    let bucket = buckets.get(artist);
    if (!bucket) {
      bucket = { artist, rows: [], offset: 0 };
      buckets.set(artist, bucket);
    }
    bucket.rows.push({ track, rank });
  }
  for (const bucket of buckets.values()) heap.push(bucket);
  let previous = "";
  while (heap.size) {
    let bucket = heap.pop();
    if (bucket.artist === previous && heap.size) {
      const deferred = bucket;
      bucket = heap.pop();
      heap.push(deferred);
    }
    result.push(bucket.rows[bucket.offset++].track);
    previous = bucket.artist;
    if (bucket.offset < bucket.rows.length) heap.push(bucket);
  }
  return result;
}
export function weightedForgottenShuffle(tracks, rng = Math.random, nowMs = Date.now()) {
  const cutoff = nowMs - 30 * 86400000;
  return (tracks || [])
    .map((track) => {
      const rating = finite(track?.rating) || 0;
      const plays = finite(track?.playCount) || 0;
      const last = finite(track?.lastPlayed);
      let weight = 1;
      if (isForgottenFavorite(track, cutoff)) weight = 4;
      else if (rating >= 7) weight = 2.5;
      else if (last != null && last > nowMs - 3 * 86400000) weight = 0.5;
      else if (plays === 0 && rating === 0) weight = 1.25;
      const u = Math.max(1e-9, Math.min(1 - 1e-9, rng()));
      return { track, score: -Math.log(u) / weight };
    })
    .sort((a, b) => a.score - b.score)
    .map((row) => row.track);
}
export function energyWave(tracks) {
  const known = tracks.filter(
      (track) => finite(track.features?.energy) != null,
    ),
    unknown = tracks.filter((track) => finite(track.features?.energy) == null);
  const sorted = sortTracks(known, "energy");
  return [
    ...sorted.filter((_, i) => i % 2 === 0),
    ...sorted.filter((_, i) => i % 2 === 1).reverse(),
    ...unknown,
  ];
}
export function genreCounts(tracks) {
  const counts = new Map();
  for (const track of tracks)
    for (const name of genreTags(track.genres || []))
      counts.set(name, (counts.get(name) || 0) + 1);
  return [...counts]
    .map(([name, count]) => ({
      name,
      count,
      percentage: tracks.length ? Math.round((100 * count) / tracks.length) : 0,
    }))
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name));
}
export function csv(rows, columns) {
  const cell = (value) =>
    `"${String(value ?? "")
      .replace(/^[=+@\-\t\r]/, "'$&")
      .replace(/"/g, '""')}"`;
  return [
    columns.map(cell).join(","),
    ...rows.map((row) => columns.map((key) => cell(row[key])).join(",")),
  ].join("\r\n");
}
export function requireConfirmation(token, expected) {
  if (token !== expected || !token)
    throw new Error("Preview and confirm this action first.");
}

// Apply recovered fields without replacing the identity of a preview occurrence.
export function applyRecoveredMetadata(track, patch) {
  if (!patch) return track;
  const next = { ...track };
  for (const field of ["title", "artist", "artists", "album", "durationMs", "metadataUnavailable", "metadataSource"])
    if (patch[field] !== undefined) next[field] = patch[field];
  return next;
}
