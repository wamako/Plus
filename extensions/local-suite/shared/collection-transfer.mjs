import {
  MAX_ITEMS,
  clean,
  finite,
  normalizeTitleArtistKey,
  spotifyUri,
} from "./model.mjs";
import { normalizeIsrc } from "./recording-variants.mjs";

export const TRANSFER_SCHEMA_VERSION = 1;
export const MAX_TRANSFER_BYTES = 2 * 1024 * 1024;
export const MAX_TRANSFER_ITEMS = MAX_ITEMS;
export const MAX_TRANSFER_LINES = 50000;
export const MAX_CSV_CELL_LENGTH = 4096;
export const SUPPORTED_TRANSFER_FORMATS = ["json", "csv", "m3u8"];

const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;
const LOCAL_URI_RE = /^spotify:local:/i;
const WINDOWS_OR_POSIX_PATH_RE = /^(?:[A-Za-z]:[\\/]|\/|\.\.?[\\/]|file:\/\/)/i;
const DURATION_TOLERANCE_MS = 3000;
const utf8Bytes = (text) => new TextEncoder().encode(String(text ?? "")).length;

function normalizeFormat(format) {
  const f = String(format ?? "").trim().toLowerCase();
  if (!SUPPORTED_TRANSFER_FORMATS.includes(f)) {
    throw new Error(
      `Unsupported transfer format "${String(format)}". Use json, csv, or m3u8.`,
    );
  }
  return f;
}

function tryNormalizeTrackUri(raw) {
  const value = String(raw ?? "").trim();
  if (!value) return { uri: "", unsupported: false, reason: "" };
  if (LOCAL_URI_RE.test(value)) {
    return { uri: "", unsupported: true, reason: "Local Spotify track URI is unsupported." };
  }
  if (WINDOWS_OR_POSIX_PATH_RE.test(value)) {
    return { uri: "", unsupported: true, reason: "Local filesystem path is unsupported." };
  }
  try {
    const uri = spotifyUri(value, "track");
    return { uri, unsupported: false, reason: "" };
  } catch {
    if (/^spotify:(episode|show|album|artist|playlist|user):/i.test(value) ||
        /^https?:\/\/open\.spotify\.com\/(episode|show|album|artist|playlist)\//i.test(value)) {
      return { uri: "", unsupported: true, reason: "Non-track Spotify URI is unsupported." };
    }
    if (/^https?:\/\//i.test(value)) {
      return { uri: "", unsupported: true, reason: "Non-Spotify URL is unsupported." };
    }
    return { uri: "", unsupported: true, reason: "Unrecognized track URI or location." };
  }
}

function safeCsvCell(value) {
  const str = String(value ?? "");
  const neutralized = /^[=+@\-\t\r]/.test(str) ? `'${str}` : str;
  return `"${neutralized.replace(/"/g, '""')}"`;
}

function sanitizeM3uText(value) {
  return String(value ?? "")
    .replace(/[\r\n\u0000-\u001f]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function normalizeExportRow(raw) {
  const artists = Array.isArray(raw?.artists)
    ? raw.artists
        .map((a) => (typeof a === "string" ? a : a?.name || ""))
        .filter(Boolean)
        .join(", ")
    : "";
  const artist =
    typeof raw?.artist === "string" && raw.artist.trim()
      ? raw.artist.trim()
      : artists;
  const album =
    typeof raw?.album === "string"
      ? raw.album.trim()
      : String(raw?.album?.title || raw?.album?.name || "").trim();
  const durationMs = finite(raw?.durationMs ?? raw?.duration_ms);
  const addedAt =
    finite(raw?.addedAt) ??
    (typeof raw?.added_at === "string" && Number.isFinite(Date.parse(raw.added_at))
      ? Date.parse(raw.added_at)
      : null);
  return {
    uri: String(raw?.uri || "").trim(),
    title: String(raw?.title || raw?.name || "").trim(),
    artist,
    album,
    durationMs: durationMs != null && durationMs >= 0 ? Math.floor(durationMs) : null,
    isrc: normalizeIsrc(raw?.isrc || raw?.external_ids?.isrc),
    addedAt,
  };
}

export function exportCollection(rows, format = "json", options = {}) {
  const fmt = normalizeFormat(format);
  if (!Array.isArray(rows)) {
    throw new Error("Collection rows must be an array.");
  }
  if (rows.length > MAX_TRANSFER_ITEMS) {
    throw new Error(`Export exceeds maximum of ${MAX_TRANSFER_ITEMS} items.`);
  }
  const normalized = rows.map(normalizeExportRow);

  let output = "";
  if (fmt === "json") {
    const payload = {
      schemaVersion: TRANSFER_SCHEMA_VERSION,
      format: "spotifyplus-collection",
      name: sanitizeM3uText(options.name || ""),
      exportedAt: Number.isFinite(Number(options.exportedAt))
        ? Math.floor(Number(options.exportedAt))
        : Date.now(),
      count: normalized.length,
      tracks: normalized,
    };
    output = JSON.stringify(payload, null, 2);
  } else if (fmt === "csv") {
    const columns = [
      "uri",
      "title",
      "artist",
      "album",
      "duration_ms",
      "isrc",
      "added_at",
    ];
    const header = columns.map(safeCsvCell).join(",");
    const body = normalized.map((row) =>
      [
        row.uri,
        row.title,
        row.artist,
        row.album,
        row.durationMs == null ? "" : String(row.durationMs),
        row.isrc,
        row.addedAt == null ? "" : new Date(row.addedAt).toISOString(),
      ]
        .map(safeCsvCell)
        .join(","),
    );
    output = [header, ...body].join("\r\n");
  } else {
    const lines = ["#EXTM3U", "#EXTENC:UTF-8"];
    const name = sanitizeM3uText(options.name || "");
    if (name) lines.push(`#PLAYLIST:${name}`);
    for (const row of normalized) {
      const sec =
        row.durationMs != null ? Math.round(row.durationMs / 1000) : -1;
      const artist = sanitizeM3uText(row.artist);
      const title = sanitizeM3uText(row.title || row.uri || "Unknown track");
      const label = artist ? `${artist} - ${title}` : title;
      lines.push(`#EXTINF:${sec},${label}`);
      lines.push(sanitizeM3uText(row.uri || label));
    }
    output = lines.join("\n");
  }

  const bytes = utf8Bytes(output);
  if (bytes > MAX_TRANSFER_BYTES) {
    throw new Error(
      `Exported ${fmt.toUpperCase()} exceeds the ${MAX_TRANSFER_BYTES}-byte text limit.`,
    );
  }
  return output;
}

function parseRfc4180Csv(input) {
  const text = input.charCodeAt(0) === 0xfeff ? input.slice(1) : input;
  const rows = [];
  let row = [];
  let cell = "";
  let inQuotes = false;
  let fieldStart = true;
  let line = 1;

  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          cell += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        if (ch === "\n") {
          line++;
          if (line > MAX_TRANSFER_LINES) {
            throw new Error(`CSV exceeds maximum of ${MAX_TRANSFER_LINES} lines.`);
          }
        }
        cell += ch;
      }
      if (cell.length > MAX_CSV_CELL_LENGTH) {
        throw new Error(`CSV cell on line ${line} exceeds ${MAX_CSV_CELL_LENGTH} characters.`);
      }
      continue;
    }

    if (fieldStart && ch === '"') {
      inQuotes = true;
      fieldStart = false;
      continue;
    }
    if (ch === ",") {
      row.push(cell);
      cell = "";
      fieldStart = true;
      continue;
    }
    if (ch === "\r" || ch === "\n") {
      if (ch === "\r" && text[i + 1] === "\n") i++;
      row.push(cell);
      if (row.some((c) => c.length > 0)) rows.push(row);
      if (rows.length > MAX_TRANSFER_ITEMS + 1) {
        throw new Error(`CSV exceeds maximum of ${MAX_TRANSFER_ITEMS} rows.`);
      }
      row = [];
      cell = "";
      fieldStart = true;
      line++;
      if (line > MAX_TRANSFER_LINES) {
        throw new Error(`CSV exceeds maximum of ${MAX_TRANSFER_LINES} lines.`);
      }
      continue;
    }
    cell += ch;
    fieldStart = false;
    if (cell.length > MAX_CSV_CELL_LENGTH) {
      throw new Error(`CSV cell on line ${line} exceeds ${MAX_CSV_CELL_LENGTH} characters.`);
    }
  }

  if (inQuotes) {
    throw new Error(`Malformed CSV: unclosed quote near line ${line}.`);
  }
  if (row.length > 0 || cell.length > 0) {
    row.push(cell);
    if (row.some((c) => c.length > 0)) rows.push(row);
  }
  return rows;
}

function parseJsonRows(text) {
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw new Error("Malformed JSON input.");
  }
  let items;
  if (Array.isArray(parsed)) {
    items = parsed;
  } else if (parsed && typeof parsed === "object" && Array.isArray(parsed.tracks)) {
    if (
      parsed.schemaVersion != null &&
      (!Number.isInteger(parsed.schemaVersion) ||
        parsed.schemaVersion < 1 ||
        parsed.schemaVersion > TRANSFER_SCHEMA_VERSION)
    ) {
      throw new Error(
        `Unsupported collection JSON schemaVersion: ${String(parsed.schemaVersion)}.`,
      );
    }
    items = parsed.tracks;
  } else {
    throw new Error("JSON input must be a track array or a versioned collection object with tracks[].");
  }
  if (items.length > MAX_TRANSFER_ITEMS) {
    throw new Error(`JSON collection exceeds maximum of ${MAX_TRANSFER_ITEMS} items.`);
  }
  return items.map((item) => {
    if (!item || typeof item !== "object" || Array.isArray(item)) {
      return {
        rawLocation: "",
        uri: "",
        title: "",
        artist: "",
        album: "",
        durationMs: null,
        isrc: "",
        addedAt: null,
        malformedRow: true,
      };
    }
    const rawLoc = String(item.uri ?? item.url ?? item.spotify_uri ?? "").trim();
    const durationNum = Number(item.durationMs ?? item.duration_ms);
    const addedAt =
      finite(item.addedAt) ??
      (typeof item.added_at === "string" && Number.isFinite(Date.parse(item.added_at))
        ? Date.parse(item.added_at)
        : null);
    return {
      rawLocation: rawLoc,
      uri: rawLoc,
      title: String(item.title ?? item.name ?? "").trim(),
      artist:
        typeof item.artist === "string"
          ? item.artist.trim()
          : Array.isArray(item.artists)
            ? item.artists
                .map((a) => (typeof a === "string" ? a : a?.name || ""))
                .filter(Boolean)
                .join(", ")
            : "",
      album:
        typeof item.album === "string"
          ? item.album.trim()
          : String(item.album?.title ?? item.album?.name ?? "").trim(),
      durationMs:
        Number.isFinite(durationNum) && durationNum >= 0
          ? Math.floor(durationNum)
          : null,
      isrc: normalizeIsrc(item.isrc ?? item.external_ids?.isrc),
      addedAt,
      malformedRow: false,
    };
  });
}

function parseCsvRows(text) {
  const matrix = parseRfc4180Csv(text);
  if (matrix.length === 0) return [];
  const headerRaw = matrix[0].map((h) => clean(h).replace(/[\s-]+/g, "_"));
  const colIndex = (aliases) =>
    headerRaw.findIndex((h) => aliases.includes(h));

  const uriIdx = colIndex(["uri", "spotify_uri", "track_uri", "url", "spotify_url", "link"]);
  const titleIdx = colIndex(["title", "track", "track_name", "name", "song"]);
  const artistIdx = colIndex(["artist", "artists", "artist_name", "artist_names"]);
  const albumIdx = colIndex(["album", "album_name"]);
  const durIdx = colIndex(["duration_ms", "duration", "durationms", "ms"]);
  const isrcIdx = colIndex(["isrc"]);
  const addedIdx = colIndex(["added_at", "addedat", "added"]);

  if (uriIdx < 0 && titleIdx < 0 && isrcIdx < 0) {
    throw new Error(
      "CSV header must include at least one of: uri, title, or isrc.",
    );
  }

  const out = [];
  for (let r = 1; r < matrix.length; r++) {
    const cols = matrix[r];
    const get = (idx) => (idx >= 0 && idx < cols.length ? String(cols[idx] ?? "").trim() : "");
    const rawLoc = get(uriIdx);
    const durRaw = get(durIdx);
    const durNum = durRaw !== "" ? Number(durRaw) : NaN;
    const addedRaw = get(addedIdx);
    const addedParsed = addedRaw ? Date.parse(addedRaw) : NaN;
    out.push({
      rawLocation: rawLoc,
      uri: rawLoc,
      title: get(titleIdx),
      artist: get(artistIdx),
      album: get(albumIdx),
      durationMs: Number.isFinite(durNum) && durNum >= 0 ? Math.floor(durNum) : null,
      isrc: normalizeIsrc(get(isrcIdx)),
      addedAt: Number.isFinite(addedParsed) ? addedParsed : null,
      malformedRow: false,
    });
  }
  return out;
}

function parseM3u8Rows(text) {
  const cleanText = text.charCodeAt(0) === 0xfeff ? text.slice(1) : text;
  const lines = cleanText.split(/\r?\n/);
  if (lines.length > MAX_TRANSFER_LINES) {
    throw new Error(`M3U8 exceeds maximum of ${MAX_TRANSFER_LINES} lines.`);
  }
  const rows = [];
  let pendingInfo = null;
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;
    if (line.startsWith("#EXTINF:")) {
      const body = line.slice("#EXTINF:".length);
      const comma = body.indexOf(",");
      const secPart = comma >= 0 ? body.slice(0, comma).trim().split(/\s+/)[0] : body.trim();
      const label = comma >= 0 ? body.slice(comma + 1).trim() : "";
      const sec = Number(secPart);
      let artist = "";
      let title = label;
      const dash = label.indexOf(" - ");
      if (dash > 0) {
        artist = label.slice(0, dash).trim();
        title = label.slice(dash + 3).trim();
      }
      pendingInfo = {
        durationMs: Number.isFinite(sec) && sec > 0 ? Math.round(sec * 1000) : null,
        artist,
        title,
      };
      continue;
    }
    if (line.startsWith("#")) continue;

    rows.push({
      rawLocation: line,
      uri: line,
      title: pendingInfo?.title || "",
      artist: pendingInfo?.artist || "",
      album: "",
      durationMs: pendingInfo?.durationMs ?? null,
      isrc: "",
      addedAt: null,
      malformedRow: false,
    });
    pendingInfo = null;
    if (rows.length > MAX_TRANSFER_ITEMS) {
      throw new Error(`M3U8 exceeds maximum of ${MAX_TRANSFER_ITEMS} items.`);
    }
  }
  return rows;
}

function confidenceLabelFor(score) {
  if (score >= 0.9) return "high";
  if (score >= 0.65) return "medium";
  if (score > 0) return "low";
  return "none";
}

function scoreCatalogMatch(parsed, candidate) {
  const parsedIsrc = normalizeIsrc(parsed.isrc);
  const candIsrc = normalizeIsrc(candidate?.isrc || candidate?.external_ids?.isrc);
  const parsedKey = normalizeTitleArtistKey(parsed);
  const candKey = normalizeTitleArtistKey(candidate);
  const durDiff =
    parsed.durationMs != null && finite(candidate?.durationMs ?? candidate?.duration_ms) != null
      ? Math.abs(parsed.durationMs - finite(candidate?.durationMs ?? candidate?.duration_ms))
      : null;

  if (parsedIsrc && candIsrc && parsedIsrc === candIsrc) {
    return {
      score: durDiff != null && durDiff > DURATION_TOLERANCE_MS ? 0.88 : 0.96,
      reason: "isrc_match",
    };
  }
  if (parsedKey && candKey && parsedKey === candKey) {
    if (durDiff != null && durDiff <= DURATION_TOLERANCE_MS) {
      return { score: 0.92, reason: "title_artist_duration_match" };
    }
    if (durDiff != null && durDiff > DURATION_TOLERANCE_MS) {
      return { score: 0.68, reason: "title_artist_duration_mismatch" };
    }
    return { score: 0.78, reason: "title_artist_match" };
  }
  const pTitle = clean(parsed.title);
  const cTitle = clean(candidate?.title || candidate?.name);
  const pArtist = clean(parsed.artist);
  const cArtist = clean(candidate?.artist || candidate?.artists?.[0]?.name || "");
  if (pTitle && cTitle && pTitle === cTitle) {
    if (pArtist && cArtist && (cArtist.includes(pArtist) || pArtist.includes(cArtist))) {
      return { score: 0.72, reason: "partial_artist_match" };
    }
    return { score: 0.5, reason: "title_only_match" };
  }
  return { score: 0, reason: "" };
}

function buildCatalogIndex(catalog) {
  const list = Array.isArray(catalog) ? catalog : [];
  return list
    .map((item) => {
      const check = tryNormalizeTrackUri(item?.uri);
      if (!check.uri) return null;
      return {
        uri: check.uri,
        title: String(item.title || item.name || ""),
        artist:
          typeof item.artist === "string"
            ? item.artist
            : Array.isArray(item.artists)
              ? item.artists.map((a) => a?.name || a).filter(Boolean).join(", ")
              : "",
        album:
          typeof item.album === "string"
            ? item.album
            : String(item.album?.title || item.album?.name || ""),
        durationMs: finite(item.durationMs ?? item.duration_ms),
        isrc: normalizeIsrc(item.isrc || item.external_ids?.isrc),
      };
    })
    .filter(Boolean);
}

function resolveRow(index, parsed, catalogIndex, override) {
  const issues = [];
  if (override !== undefined && override !== null) {
    const rawOverrideUri = typeof override === "string" ? override : override?.uri;
    const norm = tryNormalizeTrackUri(rawOverrideUri);
    if (!norm.uri) {
      throw new Error(`Invalid manual override URI for row ${index}.`);
    }
    const resolvedTrack =
      typeof override === "object"
        ? {
            uri: norm.uri,
            title: String(override.title || parsed.title || ""),
            artist: String(override.artist || parsed.artist || ""),
            album: String(override.album || parsed.album || ""),
            durationMs: finite(override.durationMs) ?? parsed.durationMs,
            isrc: normalizeIsrc(override.isrc) || parsed.isrc,
            addedAt: parsed.addedAt,
          }
        : {
            uri: norm.uri,
            title: parsed.title,
            artist: parsed.artist,
            album: parsed.album,
            durationMs: parsed.durationMs,
            isrc: parsed.isrc,
            addedAt: parsed.addedAt,
          };
    return {
      index,
      parsed,
      resolvedUri: norm.uri,
      resolvedTrack,
      confidence: 1,
      confidenceLabel: "high",
      matchStatus: "manual_override",
      manualOverride: true,
      candidates: [],
      issues: [],
    };
  }

  if (parsed.malformedRow) {
    return {
      index,
      parsed,
      resolvedUri: "",
      resolvedTrack: null,
      confidence: 0,
      confidenceLabel: "none",
      matchStatus: "unmatched",
      manualOverride: false,
      candidates: [],
      issues: ["Row entry was malformed."],
    };
  }

  const uriCheck = tryNormalizeTrackUri(parsed.uri);
  if (uriCheck.uri) {
    return {
      index,
      parsed,
      resolvedUri: uriCheck.uri,
      resolvedTrack: {
        uri: uriCheck.uri,
        title: parsed.title,
        artist: parsed.artist,
        album: parsed.album,
        durationMs: parsed.durationMs,
        isrc: parsed.isrc,
        addedAt: parsed.addedAt,
      },
      confidence: 1,
      confidenceLabel: "high",
      matchStatus: "exact_uri",
      manualOverride: false,
      candidates: [],
      issues: [],
    };
  }

  if (uriCheck.unsupported) {
    issues.push(uriCheck.reason);
  }

  // Try matching against provided catalog if metadata/ISRC exists.
  if (catalogIndex.length > 0 && (parsed.isrc || parsed.title)) {
    const scored = [];
    for (const candidate of catalogIndex) {
      const { score, reason } = scoreCatalogMatch(parsed, candidate);
      if (score >= 0.5) {
        scored.push({
          uri: candidate.uri,
          track: candidate,
          confidence: score,
          reason,
        });
      }
    }
    scored.sort((a, b) => b.confidence - a.confidence || a.uri.localeCompare(b.uri));
    const topCandidates = scored.slice(0, 5);
    if (topCandidates.length > 0) {
      const best = topCandidates[0];
      const second = topCandidates[1];
      const isAmbiguous =
        (second && best.confidence - second.confidence < 0.08) ||
        best.confidence < 0.85;
      if (!isAmbiguous) {
        return {
          index,
          parsed,
          resolvedUri: best.uri,
          resolvedTrack: {
            ...best.track,
            addedAt: parsed.addedAt,
          },
          confidence: best.confidence,
          confidenceLabel: confidenceLabelFor(best.confidence),
          matchStatus: best.reason === "isrc_match" ? "isrc_match" : "metadata_match",
          manualOverride: false,
          candidates: topCandidates,
          issues,
        };
      }
      issues.push(
        second && best.confidence - second.confidence < 0.08
          ? "Multiple candidate matches found; confirm manually."
          : "Low-confidence metadata match; confirm manually.",
      );
      return {
        index,
        parsed,
        resolvedUri: "",
        resolvedTrack: null,
        confidence: best.confidence,
        confidenceLabel: confidenceLabelFor(best.confidence),
        matchStatus: "ambiguous",
        manualOverride: false,
        candidates: topCandidates,
        issues,
      };
    }
  }

  return {
    index,
    parsed,
    resolvedUri: "",
    resolvedTrack: null,
    confidence: 0,
    confidenceLabel: "none",
    matchStatus: uriCheck.unsupported ? "unsupported" : "unmatched",
    manualOverride: false,
    candidates: [],
    issues: issues.length ? issues : ["No valid Spotify track URI or catalog match found."],
  };
}

function summarizePreviewRows(rows) {
  let matched = 0;
  let exactUri = 0;
  let manualOverrides = 0;
  let ambiguous = 0;
  let unmatched = 0;
  let unsupported = 0;
  const resolvedTracks = [];

  for (const row of rows) {
    if (row.resolvedUri && row.resolvedTrack) {
      matched++;
      resolvedTracks.push(row.resolvedTrack);
    }
    if (row.matchStatus === "exact_uri") exactUri++;
    else if (row.matchStatus === "manual_override") manualOverrides++;
    else if (row.matchStatus === "ambiguous") ambiguous++;
    else if (row.matchStatus === "unsupported") unsupported++;
    else if (row.matchStatus === "unmatched") unmatched++;
  }

  return {
    summary: {
      total: rows.length,
      matched,
      exactUri,
      manualOverrides,
      ambiguous,
      unmatched,
      unsupported,
    },
    resolvedTracks,
  };
}

export function importCollection(input, format = "json", options = {}) {
  const fmt = normalizeFormat(format);
  if (typeof input !== "string") {
    throw new Error("Import input must be a text string.");
  }
  const byteLength = utf8Bytes(input);
  if (byteLength > MAX_TRANSFER_BYTES) {
    throw new Error(
      `Import text exceeds the ${MAX_TRANSFER_BYTES}-byte limit (${byteLength} bytes).`,
    );
  }
  const trimmed = input.trim();
  if (!trimmed) {
    return {
      schemaVersion: TRANSFER_SCHEMA_VERSION,
      format: fmt,
      byteLength,
      totalRows: 0,
      valid: false,
      errors: ["Import text is empty."],
      warnings: [],
      rows: [],
      summary: {
        total: 0,
        matched: 0,
        exactUri: 0,
        manualOverrides: 0,
        ambiguous: 0,
        unmatched: 0,
        unsupported: 0,
      },
      resolvedTracks: [],
    };
  }

  let parsedRows;
  try {
    if (fmt === "json") parsedRows = parseJsonRows(trimmed);
    else if (fmt === "csv") parsedRows = parseCsvRows(input);
    else parsedRows = parseM3u8Rows(input);
  } catch (error) {
    return {
      schemaVersion: TRANSFER_SCHEMA_VERSION,
      format: fmt,
      byteLength,
      totalRows: 0,
      valid: false,
      errors: [error?.message || `Could not parse ${fmt.toUpperCase()} input.`],
      warnings: [],
      rows: [],
      summary: {
        total: 0,
        matched: 0,
        exactUri: 0,
        manualOverrides: 0,
        ambiguous: 0,
        unmatched: 0,
        unsupported: 0,
      },
      resolvedTracks: [],
    };
  }

  const catalogIndex = buildCatalogIndex(options.catalog);
  const overrides =
    options.overrides && typeof options.overrides === "object"
      ? options.overrides
      : {};
  const rows = parsedRows.map((parsed, idx) =>
    resolveRow(
      idx,
      parsed,
      catalogIndex,
      Object.prototype.hasOwnProperty.call(overrides, idx)
        ? overrides[idx]
        : undefined,
    ),
  );

  const { summary, resolvedTracks } = summarizePreviewRows(rows);
  const warnings = [];
  if (summary.ambiguous > 0) {
    warnings.push(
      `${summary.ambiguous} row${summary.ambiguous === 1 ? "" : "s"} need manual match selection.`,
    );
  }
  if (summary.unsupported > 0) {
    warnings.push(
      `${summary.unsupported} row${summary.unsupported === 1 ? "" : "s"} use unsupported or local URIs.`,
    );
  }
  if (summary.unmatched > 0) {
    warnings.push(
      `${summary.unmatched} row${summary.unmatched === 1 ? "" : "s"} could not be matched automatically.`,
    );
  }

  return {
    schemaVersion: TRANSFER_SCHEMA_VERSION,
    format: fmt,
    byteLength,
    totalRows: rows.length,
    valid: true,
    errors: [],
    warnings,
    rows,
    summary,
    resolvedTracks,
  };
}

export function applyManualMatchOverride(preview, rowIndex, override) {
  if (!preview || !Array.isArray(preview.rows)) {
    throw new Error("A valid ImportPreview is required.");
  }
  if (!Number.isInteger(rowIndex) || rowIndex < 0 || rowIndex >= preview.rows.length) {
    throw new Error(`Row index ${String(rowIndex)} is out of bounds.`);
  }
  const target = preview.rows[rowIndex];
  const updatedRow =
    override === null
      ? resolveRow(rowIndex, target.parsed, [], undefined)
      : resolveRow(rowIndex, target.parsed, [], override);
  const nextRows = preview.rows.map((row, idx) =>
    idx === rowIndex ? updatedRow : row,
  );
  const { summary, resolvedTracks } = summarizePreviewRows(nextRows);
  const warnings = [];
  if (summary.ambiguous > 0) {
    warnings.push(
      `${summary.ambiguous} row${summary.ambiguous === 1 ? "" : "s"} need manual match selection.`,
    );
  }
  if (summary.unsupported > 0) {
    warnings.push(
      `${summary.unsupported} row${summary.unsupported === 1 ? "" : "s"} use unsupported or local URIs.`,
    );
  }
  if (summary.unmatched > 0) {
    warnings.push(
      `${summary.unmatched} row${summary.unmatched === 1 ? "" : "s"} could not be matched automatically.`,
    );
  }
  return {
    ...preview,
    rows: nextRows,
    warnings,
    summary,
    resolvedTracks,
  };
}
