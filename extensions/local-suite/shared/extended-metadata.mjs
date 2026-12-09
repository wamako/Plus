const TRACK_V4 = 10;
export const MAX_TRACK_METADATA_BATCH = 50;
const MAX_BODY_BYTES = 4 * 1024 * 1024;
const TRACK_TYPE_URLS = new Set([
  "type.googleapis.com/spotify.metadata.Track",
  "type.googleapis.com/spotify.metadata.TrackV4",
]);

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

function parseFields(input) {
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
  return out;
}
const str = b => {
  const v = Buffer.from(b).toString("utf8");
  if (!Buffer.from(v, "utf8").equals(Buffer.from(b))) throw new Error("Invalid protobuf UTF-8.");
  return v;
};

// Return only a validated Any type URL and its inner value. Parsing Spotify's
// evolving TrackV4 message is deliberately gated on observing a real response.
export function decodeTrackV4Batch(bytes, requestedUris) {
  if (!Array.isArray(requestedUris) || requestedUris.some(uri => !/^spotify:track:[A-Za-z0-9]{22}$/.test(uri)))
    throw new Error("Invalid requested URI list.");
  const wanted = new Set(requestedUris), found = new Map();
  for (const array of parseFields(bytes).filter(f => f.n === 2 && f.w === 2)) {
    let kind = 0, providerStatus = 0, entries = [];
    for (const f of parseFields(array.v)) {
      if (f.n === 1 && f.w === 2) {
        for (const h of parseFields(f.v)) if (h.n === 1 && h.w === 0) providerStatus = Number(h.v);
      }
      if (f.n === 2 && f.w === 0) kind = Number(f.v);
      if (f.n === 3 && f.w === 2) entries.push(f.v);
    }
    if (kind !== TRACK_V4) continue;
    for (const entry of entries) {
      let uri = "", any = null, statusCode = 0;
      for (const f of parseFields(entry)) {
        if (f.n === 1 && f.w === 2) {
          for (const h of parseFields(f.v)) if (h.n === 1 && h.w === 0) statusCode = Number(h.v);
        }
        if (f.n === 2 && f.w === 2) uri = str(f.v);
        if (f.n === 3 && f.w === 2) any = f.v;
      }
      if (!wanted.has(uri)) continue;
      let typeUrl = "", payload = null;
      if (any) for (const f of parseFields(any)) {
        if (f.n === 1 && f.w === 2) typeUrl = str(f.v);
        if (f.n === 2 && f.w === 2) payload = f.v;
      }
      found.set(uri, { typeUrl, payload, statusCode, providerStatus });
    }
  }
  return found;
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
 * Decodes the stable metadata.proto Track subset used by the observed Any
 * response. Field numbers follow spotify.metadata.Track (name=2, album=3,
 * artist=4, duration_ms=7); unknown fields are intentionally ignored.
 */
export function decodeTrackMetadata(entry) {
  if (!entry || !TRACK_TYPE_URLS.has(entry.typeUrl) || !(entry.payload instanceof Uint8Array))
    return null;
  const fields = parseFields(entry.payload);
  const albumField = fields.find(value => value.n === 3 && value.w === 2);
  const albumFields = albumField ? parseFields(albumField.v) : [];
  const artists = fields
    .filter(value => value.n === 4 && value.w === 2)
    .map(value => fieldString(parseFields(value.v), 2))
    .filter(Boolean)
    .slice(0, 16);
  const durationField = fields.find(value => value.n === 7 && value.w === 0);
  const duration = durationField ? sint32(durationField.v) : null;
  const title = fieldString(fields, 2).slice(0, 256);
  const album = fieldString(albumFields, 2).slice(0, 256);
  if (!title && duration == null && !artists.length && !album) return null;
  return {
    ...(title ? { title } : {}),
    ...(artists.length ? { artist: artists.join(", "), artists: artists.map(name => ({ name })) } : {}),
    ...(album ? { album } : {}),
    ...(Number.isSafeInteger(duration) && duration > 0 ? { durationMs: duration } : {}),
  };
}
