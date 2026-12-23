# External Lyrics Provider API (v1)

Status: **Checkpoint 6F — Offline Contract (Version 1)**

This document defines the versioned JSON HTTP API contract for Plus's **Configurable External Lyrics Provider**. The contract is provider-independent: Plus acts as an HTTPS client to any user-configured service that implements these endpoints.

---

## 1. Transport, Security, and Privacy Rules

- The opt-in client defaults to anonymous. In bearer mode send one `Authorization: Bearer <key>` header on health and lookup. Bind the key to the validated scheme, host, port and base path with default ports and terminal slashes normalized. A missing or unreadable key blocks both operations locally. Never retry anonymously. Do not embed credentials in hostnames or paths. Endpoint edits disable lookup until the user explicitly enables the new configuration. Health checks require enablement. No backend is bundled.
- Use a public hostname or public IP and simple path segments containing letters, digits, dots, underscores, tildes or hyphens. Literal and resolved private/loopback addresses are blocked. The client uses direct connections with platform TLS validation and no redirects.
- **HTTPS required in production:** Base URLs must use `https://` with a valid host, no embedded `user:pass@` credentials, no query string, and no fragment.
- **No Spotify leakage:** Plus never sends Spotify auth tokens, cookies, device identifiers, account information, listening history, playlists, or local file paths.
- **No persistent cookies or cross-origin redirects:** Requests use an isolated HTTP client with no cookie jar and no automatic cross-origin redirects.
- **Bounded payloads:** Request bodies are bounded; responses are bounded to **256 KiB** (including decompressed payloads), with strict JSON parsing (duplicate keys rejected, bounded nesting depth).
- **Safe attribution:** `attributionUrl`, if supplied, must be a valid `https://` URL without embedded credentials. Plus never automatically fetches or executes provider-supplied URLs.

---

## 2. Endpoints

### 2.1 `GET <base>/v1/health`

The self-hosted server protects this route, lookup and `GET <base>/v1/openapi.json` in managed or legacy mode. Use the same bearer header for all three. The v1 JSON schemas are unchanged. Missing, invalid, revoked and expired credentials yield 401 DENIED. Clients also recognize 403 DENIED, 429 RATE_LIMITED and transient 5xx responses. Authentication precedes cached lookup. The [backend guide](../services/lyrics-backend/README.md) covers rotation and migration.

Metadata-free health check used by **Test connection** in Beautiful Lyrics settings.

**Response (`200 OK`, `application/json`):**
```json
{
  "schemaVersion": 1,
  "status": "ok",
  "providerName": "My Lyrics Service"
}
```
- `schemaVersion` *(integer, required)*: Must be `1`.
- `status` *(string, required)*: Must be `"ok"` for a healthy service.
- `providerName` *(string, optional)*: Display name (sanitized, max 64 chars).

---

### 2.2 `POST <base>/v1/lyrics/lookup`

Looks up lyrics for a single track using minimal metadata.

**Request Body (`application/json`):**
```json
{
  "schemaVersion": 1,
  "spotifyTrackId": "0123456789abcdefABCDEF",
  "title": "Synthetic Track",
  "artist": "Synthetic Artist",
  "album": "Synthetic Album",
  "durationMs": 210000,
  "translationLanguage": "es"
}
```
- `schemaVersion` *(integer, required)*: `1`.
- `spotifyTrackId` *(string, required)*: 22-character Spotify base62 ID. Plus sends this on every lookup.
- `title` *(string, required)*: Track title.
- `artist` *(string, required)*: Primary artist name(s).
- `album` *(string, required)*: Album title.
- `durationMs` *(integer, required)*: Track duration in milliseconds (`> 0`).
- `translationLanguage` *(string, optional)*: ISO 639-1 language code, included **only** when explicitly configured by the user.

---

## 3. Response Envelope (`POST /v1/lyrics/lookup`)

```json
{
  "schemaVersion": 1,
  "outcome": "HIT",
  "providerName": "My Lyrics Service",
  "versionId": "ver-001",
  "recording": {
    "spotifyTrackId": "0123456789abcdefABCDEF",
    "title": "Synthetic Track",
    "artist": "Synthetic Artist",
    "album": "Synthetic Album",
    "durationMs": 210000
  },
  "format": "lrc",
  "content": "[00:01.00]First synthetic line\n[00:04.50]Second synthetic line",
  "originalLanguage": "en",
  "timingPrecision": "line",
  "translations": [
    {
      "language": "es",
      "format": "lrc",
      "content": "[00:01.00]Primera linea sintetica\n[00:04.50]Segunda linea sintetica"
    }
  ],
  "romanization": {
    "format": "lrc",
    "content": "[00:01.00]First synthetic reading\n[00:04.50]Second synthetic reading"
  },
  "attributionUrl": "https://lyrics.example.invalid/track/ver-001",
  "cacheTtlSeconds": 3600,
  "candidates": []
}
```

A HIT requires a stable `versionId`, complete recording metadata (including album), a supported format and nonempty content. The returned Spotify ID is optional but must match exactly if present. Duration tolerance is inclusive ±2,000 ms. A supplied timingPrecision must agree with the parsed content. The label can be customized and the upstream name is retained. Attribution links use the same conservative URL syntax as endpoints. They are never opened automatically.

For manual comparison only, Android may include the optional header `X-Plus-Lyrics-Compare: 1` on a lookup without versionId. Older servers can ignore it. A HIT can additionally return `alternatives` using the same summary shape as candidates, with distinct IDs excluding the primary. The client bypasses its lookup cache for this action. Normal playback never sends the header. Android filters summaries against the current track, then fetches a selected preview with its exact versionId and validates the full response before applying a correction. Existing candidates ambiguity rules still apply. The server caps summaries at 20 and can omit alternatives to respect the response byte limit.

Managed health may include a providers object keyed by provider ID with enabled, circuitOpen and outcomes counts. No upstream probes occur. Upstream denial uses HTTP 200 with DENIED. HTTP 401 is reserved for client authentication.

A service can return HTTP 200 with outcome AMBIGUOUS and up to 20 distinct candidate versions. Only matching editions can be explicitly requested for preview. The optional request field `versionId` selects a preview or replays a pin. A HIT must echo that version and pass all recording checks. HTTP 300 indicates ambiguity without interactive candidate data. The client never selects the first candidate automatically.

Translation and romanization envelopes support single-language timed LRC. Translation requires an explicit matching ISO 639-1 tag. Conflicting translations, unequal line counts, duplicate starts, offset-bearing auxiliary pairs and different millisecond anchors are skipped. Embedded TTML auxiliary data takes priority. RichSync content is a string containing the array of lines described in the [6D review](PHASE5_SOURCE_RESEARCH.md#checkpoint-6d--richsync-response-review).

Caching requires a positive integer cacheTtlSeconds on a HIT. At most 100 successful results are held in memory for reuse for up to 24 hours. Errors and misses are never cached. No generic handoff applies. Unpinned requests use the service default version for the permitted TTL. Pinned and preview requests have distinct version keys. Clear cache also clears diagnostics and the temporary circuit breaker.

### 3.1 Outcomes
Both HTTP status codes and application-level `outcome` values are validated:

| `outcome` | Meaning | HTTP Status Guidance |
|---|---|---|
| `HIT` | Single matched recording with valid lyrics | `200` |
| `MISS` | No matching lyrics found | `200` or `404` |
| `AMBIGUOUS` | Multiple plausible recordings; user must choose | `200` or `300` |
| `MISMATCH` | Returned recording does not match request | `200` |
| `INVALID` | Malformed request or response payload | `200` or `400`/`422` |
| `UNSUPPORTED` | Unsupported schema version or lyrics format | `200` or `415` |
| `DENIED` | Authentication or authorization failed | `200`, `401`, or `403` |
| `RESTRICTED` | Territory or rights restriction | `200` or `451` |
| `QUOTA` | Service quota exhausted | `200` or `402` |
| `RATE_LIMITED` | Too many requests | `200` or `429` |
| `TRANSIENT` | Temporary upstream/server failure | `200`, `408`, or `5xx` |

### 3.2 Supported Formats (`format`)
- `ttml` — Timed Text Markup Language (parsed by `TtmlLyrics`)
- `lrc` — Line-synced LRC (parsed by `TimedLyricsParser`)
- `eslrc` — Enhanced word/syllable LRC (parsed by `TimedLyricsParser`)
- `yrc` — NetEase-style millisecond word-timed format (parsed by `TimedLyricsParser`)
- `richsync` — RichSync JSON array string (parsed via `RichSyncLyrics`)
- `plain` — Unsynced plain text lines (no invented timestamps)

### 3.3 Machine-Readable Schema (JSON Schema Draft 2020-12)
```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "title": "PlusExternalLyricsLookupResponseV1",
  "type": "object",
  "required": ["schemaVersion", "outcome"],
  "if": {"properties": {"outcome": {"const": "HIT"}}},
  "then": {"required": ["recording", "format", "content", "versionId"]},
  "properties": {
    "schemaVersion": { "type": "integer", "const": 1 },
    "outcome": {
      "type": "string",
      "enum": [
        "HIT", "MISS", "AMBIGUOUS", "MISMATCH", "INVALID",
        "UNSUPPORTED", "DENIED", "RESTRICTED", "QUOTA",
        "RATE_LIMITED", "TRANSIENT"
      ]
    },
    "providerName": { "type": "string", "maxLength": 64 },
    "versionId": { "type": "string", "pattern": "^[A-Za-z0-9_:.~-]{1,128}$" },
    "recording": {
      "type": "object",
      "required": ["title", "artist", "album", "durationMs"],
      "properties": {
        "spotifyTrackId": { "type": "string", "pattern": "^[A-Za-z0-9]{22}$" },
        "title": { "type": "string", "minLength": 1 },
        "artist": { "type": "string", "minLength": 1 },
        "album": { "type": "string", "minLength": 1 },
        "durationMs": { "type": "integer", "minimum": 1 }
      }
    },
    "format": {
      "type": "string",
      "enum": ["ttml", "lrc", "eslrc", "yrc", "richsync", "plain"]
    },
    "content": { "type": "string" },
    "originalLanguage": { "type": "string", "minLength": 2, "maxLength": 16 },
    "timingPrecision": { "type": "string", "enum": ["word", "line", "plain"] },
    "translations": {
      "type": "array",
      "items": {
        "type": "object",
        "required": ["language", "format", "content"],
        "properties": {
          "language": { "type": "string", "minLength": 2, "maxLength": 16 },
          "format": { "type": "string", "enum": ["lrc"] },
          "content": { "type": "string" }
        }
      }
    },
    "romanization": {
      "type": "object",
      "required": ["format", "content"],
      "properties": {
        "format": { "type": "string", "enum": ["lrc"] },
        "content": { "type": "string" }
      }
    },
    "attributionUrl": { "type": "string", "format": "uri" },
    "cacheTtlSeconds": { "type": "integer", "minimum": 0, "maximum": 86400 },
    "alternatives": { "$ref": "#/properties/candidates" },
    "candidates": {
      "type": "array", "maxItems": 20,
      "items": {
        "type": "object",
        "required": ["versionId", "recording"],
        "properties": {
          "versionId": { "type": "string", "pattern": "^[A-Za-z0-9_:.~-]{1,128}$" },
          "recording": { "$ref": "#/properties/recording" },
          "format": { "type": "string" },
          "timingPrecision": { "type": "string" }
        }
      }
    }
  }
}
```
