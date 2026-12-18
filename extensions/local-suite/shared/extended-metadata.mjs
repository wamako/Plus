const TRACK_V4 = 10;
export const MAX_TRACK_METADATA_BATCH = 50;
export const FATAL_METADATA_STATUSES = new Set([401, 403, 429]);
const MAX_BODY_BYTES = 4 * 1024 * 1024;
const BASE62_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;
const ISRC_RE = /^[A-Z]{2}[A-Z0-9]{3}\d{7}$/;
const ALBUM_TYPE_ENUM = { 1: "album", 2: "single", 3: "compilation", 4: "ep" };
const TRACK_TYPE_URLS = new Set([
  "type.googleapis.com/spotify.metadata.Track",
  "type.googleapis.com/spotify.metadata.TrackV4",
]);

function normalizeIsrcValue(raw) {
  const clean = String(raw || "").replace(/[-\s]/g, "").toUpperCase();
  return ISRC_RE.test(clean) ? clean : "";
}

function bytesGidToUri(kind, bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length !== 16) return "";
  let value = 0n;
  for (const byte of bytes) value = (value << 8n) | BigInt(byte);
  let id = "";
  do {
    id = BASE62_ALPHABET[Number(value % 62n)] + id;
    value /= 62n;
  } while (value > 0n);
  return `spotify:${kind}:${id.padStart(22, "0")}`;
}

function formatDateFields(fields) {
  const yearField = fields.find(v => v.n === 1 && v.w === 0);
  const year = yearField && yearField.v >= 1000n && yearField.v <= 9999n ? Number(yearField.v) : 0;
  if (!year) return "";
  let out = String(year);
  const monthField = fields.find(v => v.n === 2 && v.w === 0);
  const month = monthField && monthField.v >= 1n && monthField.v <= 12n ? Number(monthField.v) : 0;
  if (month) {
    out += `-${String(month).padStart(2, "0")}`;
    const dayField = fields.find(v => v.n === 3 && v.w === 0);
    const day = dayField && dayField.v >= 1n && dayField.v <= 31n ? Number(dayField.v) : 0;
    if (day) out += `-${String(day).padStart(2, "0")}`;
  }
  return out;
}

export function fatalMetadataStatus(value) {
  return Number.isSafeInteger(value) && FATAL_METADATA_STATUSES.has(value) ? value : 0;
}

function safeStatusCode(value) {
  return typeof value === "bigint" && value >= 0n && value <= 599n ? Number(value) : 0;
}

function varint(value) {
  if (!Number.isSafeInteger(value) || value < 0) throw new Error("Invalid protobuf integer.");
  const out = [];
  do { const b = value % 128; value = Math.floor(value / 128); out.push(value ? b | 128 : b); } while (value);
  return out;
}
function bytesField(n, value) { return [...varint(n * 8 + 2), ...varint(value.length), ...value]; }
function stringField(n, value) { return bytesField(n, Buffer.from(value, "utf8")); }
function message(fields) { return Uint8Array.from(fields.flat()); }

export function encodeTrackV4Batch(uris) {
  if (!Array.isArray(uris) || !uris.length || uris.length > MAX_TRACK_METADATA_BATCH) throw new Error("Invalid metadata batch size.");
  const seen = new Set();
  const entities = uris.map(uri => {
    if (!/^spotify:track:[A-Za-z0-9]{22}$/.test(uri) || seen.has(uri)) throw new Error("Invalid or duplicate track URI.");
    seen.add(uri);
    const query = message([varint(1 * 8), varint(TRACK_V4)]);
    return bytesField(2, message([stringField(1, uri), bytesField(2, query)]));
  });
  const body = message(entities);
  if (body.length > MAX_BODY_BYTES) throw new Error("Metadata batch request too large.");
  return body;
}

function parseFieldsPartial(input) {
  const b = input instanceof Uint8Array ? input : new Uint8Array(input);
  if (b.length > MAX_BODY_BYTES) throw new Error("Metadata response too large.");
  let p = 0;
  const read = () => {
    let x = 0n;
    for (let i = 0; i < 10; i++) {
      if (p >= b.length) throw new Error("Truncated protobuf.");
      const c = b[p++];
      if (i === 9 && c > 1) throw new Error("Invalid protobuf varint.");
      x |= BigInt(c & 127) << BigInt(i * 7);
      if (!(c & 128)) return x;
    }
    throw new Error("Invalid protobuf varint.");
  };
  const out = [];
  try {
    while (p < b.length) {
      const tag = Number(read()), n = Math.floor(tag / 8), w = tag % 8;
      if (!n || ![0, 1, 2, 5].includes(w)) throw new Error("Invalid protobuf field.");
      if (w === 0) out.push({ n, w, v: read() });
      else if (w === 2) {
        const len = Number(read());
        if (!Number.isSafeInteger(len) || len > b.length - p) throw new Error("Truncated protobuf field.");
        out.push({ n, w, v: b.subarray(p, p + len) }); p += len;
      } else {
        const size = w === 1 ? 8 : 4;
        if (p + size > b.length) throw new Error("Truncated protobuf field.");
        out.push({ n, w, v: b.subarray(p, p + size) }); p += size;
      }
    }
    return { fields: out, error: null };
  } catch (error) {
    return { fields: out, error };
  }
}

function parseFields(input) {
  const { fields, error } = parseFieldsPartial(input);
  if (error) throw error;
  return fields;
}

function hasTrackBytes(entry) {
  return Boolean(
    entry &&
    !entry.malformed &&
    TRACK_TYPE_URLS.has(entry.typeUrl) &&
    entry.payload instanceof Uint8Array &&
    entry.payload.length > 0,
  );
}

export function isUsableTrackMetadata(metadata) {
  return Boolean(
    metadata &&
    typeof metadata === "object" &&
    Number.isSafeInteger(metadata.durationMs) &&
    metadata.durationMs > 0,
  );
}

function decodedEntryRank(entry) {
  if (!hasTrackBytes(entry) || entry.statusCode !== 200) return 0;
  try {
    const metadata = decodeTrackMetadata(entry);
    if (!metadata) return 1;
    return isUsableTrackMetadata(metadata) ? 3 : 2;
  } catch {
    return 0;
  }
}

function mergeDecodedEntry(prev, next) {
  if (!prev) return next;
  const prevRank = decodedEntryRank(prev);
  const nextRank = decodedEntryRank(next);
  const preferred = nextRank > prevRank
    ? next
    : prevRank > nextRank || prevRank >= 1
      ? prev
      : next;
  const keepSuccessStatus = prevRank >= 1 || nextRank >= 1;
  const combinedFatal =
    fatalMetadataStatus(prev.fatalStatus) ||
    fatalMetadataStatus(next.fatalStatus) ||
    fatalMetadataStatus(prev.statusCode) ||
    fatalMetadataStatus(next.statusCode);
  const combinedStatus = keepSuccessStatus
    ? 200
    : (fatalMetadataStatus(next.statusCode) || fatalMetadataStatus(prev.statusCode) || next.statusCode || prev.statusCode);
  const combinedProviderStatus =
    fatalMetadataStatus(prev.providerStatus) ||
    fatalMetadataStatus(next.providerStatus) ||
    next.providerStatus ||
    prev.providerStatus;
  return {
    typeUrl: preferred.typeUrl,
    payload: preferred.payload,
    statusCode: combinedStatus,
    fatalStatus: combinedFatal,
    providerStatus: combinedProviderStatus,
    malformed: keepSuccessStatus ? false : Boolean(prev.malformed || next.malformed),
  };
}
const str = b => {
  const v = Buffer.from(b).toString("utf8");
  if (!Buffer.from(v, "utf8").equals(Buffer.from(b))) throw new Error("Invalid protobuf UTF-8.");
  return v;
};

// Return only a validated Any type URL and its inner value along with any
// provider/item statuses. Parsing TrackV4 uses only validated Track payloads.
export function decodeTrackV4BatchResponse(bytes, requestedUris) {
  if (!Array.isArray(requestedUris) || requestedUris.some(uri => !/^spotify:track:[A-Za-z0-9]{22}$/.test(uri)))
    throw new Error("Invalid requested URI list.");
  const wanted = new Set(requestedUris), found = new Map(), providerStatuses = [];
  let fatalStatus = 0;
  for (const array of parseFields(bytes).filter(f => f.n === 2 && f.w === 2)) {
    let kind = 0, providerStatus = 0, entries = [];
    for (const f of parseFields(array.v)) {
      if (f.n === 1 && f.w === 2) {
        for (const h of parseFields(f.v)) if (h.n === 1 && h.w === 0) providerStatus = safeStatusCode(h.v);
      }
      if (f.n === 2 && f.w === 0) kind = Number(f.v);
      if (f.n === 3 && f.w === 2) entries.push(f.v);
    }
    if (kind !== TRACK_V4 && !(kind === 0 && fatalMetadataStatus(providerStatus))) continue;
    if (providerStatus) {
      providerStatuses.push(providerStatus);
      if (!fatalStatus) fatalStatus = fatalMetadataStatus(providerStatus);
    }
    if (kind !== TRACK_V4) continue;
    for (const entry of entries) {
      let uri = "", any = null, statusCode = 0, malformed = false;
      const { fields: entryFields, error: entryError } = parseFieldsPartial(entry);
      if (entryError) malformed = true;
      for (const f of entryFields) {
        if (f.n === 1 && f.w === 2) {
          const { fields: headerFields, error: headerError } = parseFieldsPartial(f.v);
          if (headerError) malformed = true;
          for (const h of headerFields) if (h.n === 1 && h.w === 0) statusCode = safeStatusCode(h.v);
        }
        if (f.n === 2 && f.w === 2) {
          try { uri = str(f.v); } catch { malformed = true; }
        }
        if (f.n === 3 && f.w === 2) any = f.v;
      }
      const entryFatal = fatalMetadataStatus(statusCode);
      if (!fatalStatus && entryFatal) fatalStatus = entryFatal;
      if (!wanted.has(uri)) continue;
      let typeUrl = "", payload = null;
      if (any) {
        try {
          for (const f of parseFields(any)) {
            if (f.n === 1 && f.w === 2) typeUrl = str(f.v);
            if (f.n === 2 && f.w === 2) payload = f.v;
          }
        } catch {
          malformed = true;
          typeUrl = "";
          payload = null;
        }
      }
      const candidate = {
        typeUrl,
        payload,
        statusCode,
        fatalStatus: entryFatal,
        providerStatus,
        malformed,
      };
      found.set(uri, mergeDecodedEntry(found.get(uri), candidate));
    }
  }
  const providerStatus = providerStatuses.find(code => fatalMetadataStatus(code)) || providerStatuses[0] || 0;
  return { entries: found, providerStatus, providerStatuses, fatalStatus };
}

export function decodeTrackV4Batch(bytes, requestedUris) {
  return decodeTrackV4BatchResponse(bytes, requestedUris).entries;
}

function fieldString(fields, number) {
  const field = fields.find(value => value.n === number && value.w === 2);
  return field ? str(field.v) : "";
}

function sint32(value) {
  if (typeof value !== "bigint" || value > 0xffffffffn) return null;
  const unsigned = Number(value);
  return (unsigned >>> 1) ^ -(unsigned & 1);
}

/**
 * Decodes verified fields from {@code com.spotify.metadata.proto.Metadata$Track}
 * (DEX-verified in Spotify 9.2.0.2053 classes9.dex: gid=1, name=2, album=3,
 * artist=4, duration=7, explicit=9, external_id=10, alternative=13,
 * original_title=27, version_title=28, canonical_uri=36).
 */
export function decodeTrackMetadata(entry) {
  if (!entry || !TRACK_TYPE_URLS.has(entry.typeUrl) || !(entry.payload instanceof Uint8Array))
    return null;
  const fields = parseFields(entry.payload);
  const albumField = fields.find(value => value.n === 3 && value.w === 2);
  const albumFields = albumField ? parseFields(albumField.v) : [];
  const albumGidField = albumFields.find(value => value.n === 1 && value.w === 2);
  const albumUri = albumGidField ? bytesGidToUri("album", albumGidField.v) : "";
  const albumDateField = albumFields.find(value => value.n === 6 && value.w === 2);
  const releaseDate = albumDateField ? formatDateFields(parseFields(albumDateField.v)) : "";
  const albumTypeStr = fieldString(albumFields, 20).trim().toLowerCase();
  const albumTypeEnumField = albumFields.find(value => value.n === 4 && value.w === 0);
  const releaseType = albumTypeStr || (albumTypeEnumField ? ALBUM_TYPE_ENUM[Number(albumTypeEnumField.v)] || "" : "");

  const artists = fields
    .filter(value => value.n === 4 && value.w === 2)
    .map(value => {
      const aFields = parseFields(value.v);
      const name = fieldString(aFields, 2);
      if (!name) return null;
      const aGidField = aFields.find(item => item.n === 1 && item.w === 2);
      const aUri = aGidField ? bytesGidToUri("artist", aGidField.v) : "";
      return aUri ? { name, uri: aUri } : { name };
    })
    .filter(Boolean)
    .slice(0, 16);

  const durationField = fields.find(value => value.n === 7 && value.w === 0);
  const duration = durationField ? sint32(durationField.v) : null;
  const explicitField = fields.find(value => value.n === 9 && value.w === 0);
  const hasExplicit = Boolean(explicitField);
  const explicit = hasExplicit ? explicitField.v !== 0n : null;

  let isrc = "";
  for (const extField of fields.filter(value => value.n === 10 && value.w === 2)) {
    const extSub = parseFields(extField.v);
    if (fieldString(extSub, 1).trim().toLowerCase() === "isrc") {
      const parsedIsrc = normalizeIsrcValue(fieldString(extSub, 2));
      if (parsedIsrc) {
        isrc = parsedIsrc;
        break;
      }
    }
  }

  const canonicalRaw = fieldString(fields, 36).trim();
  const gidField = fields.find(value => value.n === 1 && value.w === 2);
  const gidUri = gidField ? bytesGidToUri("track", gidField.v) : "";
  const canonicalUri = TRACK_URI_RE.test(canonicalRaw) && canonicalRaw !== entry.uri
    ? canonicalRaw
    : gidUri || (TRACK_URI_RE.test(canonicalRaw) ? canonicalRaw : "");

  const altSeen = new Set();
  const alternatives = [];
  for (const altField of fields.filter(value => value.n === 13 && value.w === 2)) {
    const altSub = parseFields(altField.v);
    const altCanon = fieldString(altSub, 36).trim();
    const altGid = altSub.find(value => value.n === 1 && value.w === 2);
    const altUri = TRACK_URI_RE.test(altCanon)
      ? altCanon
      : (altGid ? bytesGidToUri("track", altGid.v) : "");
    if (altUri && !altSeen.has(altUri)) {
      altSeen.add(altUri);
      alternatives.push(altUri);
      if (alternatives.length >= 16) break;
    }
  }

  const title = fieldString(fields, 2).slice(0, 256);
  const album = fieldString(albumFields, 2).slice(0, 256);
  const originalTitle = fieldString(fields, 27).trim().slice(0, 256);
  const versionTitle = fieldString(fields, 28).trim().slice(0, 256);
  if (!title && duration == null && !artists.length && !album && !isrc && !hasExplicit && !canonicalUri && !alternatives.length) return null;
  return {
    ...(title ? { title } : {}),
    ...(artists.length ? { artist: artists.map(a => a.name).join(", "), artists } : {}),
    ...(album ? { album } : {}),
    ...(albumUri ? { albumUri } : {}),
    ...(releaseDate ? { releaseDate } : {}),
    ...(releaseType ? { releaseType } : {}),
    ...(Number.isSafeInteger(duration) && duration > 0 ? { durationMs: duration } : {}),
    ...(hasExplicit ? { explicit } : {}),
    ...(isrc ? { isrc } : {}),
    ...(canonicalUri ? { canonicalUri } : {}),
    ...(alternatives.length ? { alternatives } : {}),
    ...(originalTitle ? { originalTitle } : {}),
    ...(versionTitle ? { versionTitle } : {}),
  };
}
