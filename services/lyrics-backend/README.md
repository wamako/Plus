# Plus External Lyrics Backend (`services/lyrics-backend`)

Self-hostable HTTP backend implementing the **Spotify Plus Checkpoint 6F v1 API** (`GET /v1/health`, `POST /v1/lyrics/lookup`, `GET /v1/openapi.json`) using **zero external runtime dependencies** (Python 3.12+ standard library + SQLite).

> **Offline Stack Note:** `fastapi`, `pydantic`, `uvicorn`, `httpx`, and `pytest` were unavailable in the offline environment, so this backend uses Python's stdlib `ThreadingHTTPServer`, `sqlite3`, `dataclasses`, and `unittest` with identical `test_*.py` structure.

## Features
- **Local Library Provider:** Serves user-owned/authorized `.ttml`, `.lrc`, `.eslrc`, `.yrc`, RichSync JSON, and `.txt` files described by `*.meta.json` sidecar manifests.
- **Conservative Matching:** Exact Spotify ID agreement (when present), edition-sensitive title/artist/album checks, inclusive `±2,000 ms` duration tolerance, `AMBIGUOUS` candidate lists, and explicit `versionId` selection.
- **Translations & Romanization:** Explicit language tags only (`translationLanguage`), paired LRC timestamp validation, and no machine translation.
- **Security & Privacy:** Binds `127.0.0.1` by default, rejects path traversal / symlink escapes / XML entities / duplicate JSON keys, enforces the `256 KiB` serialized response cap, limits authentication attempts per peer and managed calls per credential, and never logs lyrics or request bodies.

## Optional sources (6I)

Only the local library is enabled by default. Set environment variables explicitly before starting the CLI. Compose needs explicit environment entries and a separate read-only dataset mount for AMLL. Restart after configuration or dataset changes. Keep the existing local library available. The [offline review](../../docs/CHECKPOINT_6I_HANDOFF.md) documents coverage and remaining limits.

- `PLUS_LYRICS_PROVIDER_PRIORITY=local_library,amll_ttml,lrclib` sets the default order. List all three once, including disabled sources. Only a confirmed miss proceeds automatically. Denial, throttling, mismatch, malformed data and ambiguity stop automatic fallback. A manual comparison can visit additional enabled providers after a hit. A failed optional preview does not erase the primary.
- `PLUS_LYRICS_AMLL_ENABLED=true` requires `PLUS_LYRICS_AMLL_DIR` pointing to a trusted, stable directory of authorized TTML. This is a strict local profile. Supply head metadata elements with key/value attributes for musicName, artists, album, one spotifyId and duration in integer milliseconds. Multiple artists are joined with comma and space. Missing duration is rejected. No remote catalog access. Unsupported files block startup. Limits include 10,000 directory entries, 16 MiB total and the configured file cap. Links and junctions are rejected. Keep SQLite outside the dataset. A changed file gets a different amll: content ID and requires renewed selection.
- `PLUS_LYRICS_LRCLIB_ENABLED=true` allows outbound HTTPS to lrclib.net only. Enable only if authorized to use and return the material and users consent to sharing metadata. Exact lookup sends title, artist, album and rounded duration in seconds to /api/get. A preview or correction sends the numeric LRCLIB ID to /api/get/{id}. Neither path sends client credentials, Spotify ID, cookies or translation language. No catalog search. Instrumental responses are unsupported. The Android direct LRCLIB switch is independent. Avoid enabling both routes to prevent duplicate requests.
- `PLUS_LYRICS_UPSTREAM_RPM` defaults to 30 (1–120), and `PLUS_LYRICS_UPSTREAM_TIMEOUT_MS` defaults to 2000 (100–2500). These are local budgets. A maximum of four outbound workers is shared across callers. Two transient failures or a rate limit open the provider circuit for five minutes. Authenticated health includes aggregate counts and circuit status without probing remote services.
- While either optional provider is enabled, response cache reads and writes are bypassed and client cache TTL is omitted for every result. Existing local cache entries are left intact. The local index and the active in-memory dataset remain available. Clear existing client cache after changing server policy. Reserved local IDs beginning with amll: or lrclib: must be resolved before enabling the corresponding source. No IDs are rewritten.

## Sidecar Manifest Schema (`*.meta.json`)
```json
{
  "versionId": "synth-track1-lrc-v1",
  "spotifyTrackId": "0123456789abcdefABCDEF",
  "title": "Synthetic Horizon",
  "artist": "Unit Test Ensemble",
  "album": "Synthetic Collection",
  "durationMs": 180000,
  "format": "lrc",
  "lyricsFile": "track1.lrc",
  "originalLanguage": "en",
  "timingPrecision": "line",
  "translations": [
    { "language": "es", "format": "lrc", "file": "track1.es.lrc" }
  ],
  "romanization": { "format": "lrc", "file": "track1.rom.lrc" },
  "attributionUrl": "https://lyrics.example.invalid/synth-track1",
  "cacheTtlSeconds": 3600
}
```

## Local Development & CLI
```powershell
cd services/lyrics-backend
$env:PYTHONPATH = (Resolve-Path src).Path

# Validate example library
python -m plus_lyrics.cli validate

# Index and list versions
python -m plus_lyrics.cli index
python -m plus_lyrics.cli list

# Run local server on http://127.0.0.1:8787
python -m plus_lyrics.cli serve
```

## Offline Testing
From the repository root run the following command.
```powershell
python tools/verify_lyrics_offline.py --backend
```

The backend runner rejects skipped tests and guards Python socket operations against non-loopback access. For the combined Android, backend and API-2 checks, see the [6J offline review](../../docs/CHECKPOINT_6J_HANDOFF.md).

## Authentication and HTTPS

The Android client supports optional bearer keys. For a private library choose managed mode. The sample proxy denies access by default. Keep the raw HTTP listener private. Only use the production client with a trusted HTTPS origin and base path. Redact Authorization headers and request bodies from proxy logs. Exclude secrets from command histories and terminal recordings.

### Operator workflow

From this folder set `PYTHONPATH=src` and the same absolute `PLUS_LYRICS_DB_PATH` for the CLI and server. Use a private writable directory restricted to the service account. Protect SQLite sidecars and backups too. The server stores salted verifiers. Keys authorize the entire shared library and are replayable until expiration, rotation or revocation.

```powershell
$env:PLUS_LYRICS_AUTH_MODE = "managed"
python -m plus_lyrics.cli auth create --label phone --ttl-days 90
python -m plus_lyrics.cli auth list
python -m plus_lyrics.cli auth rotate <credential-id>
python -m plus_lyrics.cli auth revoke <credential-id>
```

Run commands individually as needed and replace placeholders with the nonsecret IDs from list. Create and rotate print a secret once. Omit the lifetime on create for no expiration. Rotate issues a new ID and immediately revokes the old one, retaining any original expiration unless explicitly changed. For overlap, create a separate credential, confirm it works and then revoke the old ID. No server restart is needed for credential changes. Never supply the key itself as an argument.

In Beautiful Lyrics settings enter the base URL, select Require API key, enter the server key, save it, enable the provider and use Test. Saving a replacement requires enabling again. Remove key or Reset before re-provisioning after key loss. Revoke lost keys server-side. A denied request never triggers anonymous fallback.

With no mode specified, the development default is anonymous on loopback. Legacy deployments using `PLUS_LYRICS_AUTH_ENABLED=true` and a nonempty `PLUS_LYRICS_AUTH_TOKEN` still work with the mode unset or set to legacy. Both sides require standard bearer characters and a maximum of 448 characters. Before switching to managed mode, issue client keys, remove both legacy variables and restart with managed mode. Conflicting settings block startup. No legacy secret is imported. A managed server with no keys denies all clients.

The Docker image and Compose default to managed mode. Before the first managed start, bootstrap the named volume with `docker compose run --rm lyrics-backend python -m plus_lyrics.cli auth create --label phone` in a private terminal. Capture the one-time key securely. Keep the same Compose project and volume. Managed CLI startup now requires an active credential. The probe checks for an active record and a local Bearer challenge. Revoking the last key leaves a running process protected but unhealthy. Issue a replacement through the CLI before restarting. Separately check authenticated health and a synthetic lookup before use.

### Hosting checklist

- Use distinct Compose project names, host ports and volumes for separate installations. Keep each writable database under /data owned by appuser, outside both read-only libraries. The index, response cache and credential verifiers share that database. Anyone with a valid key can read the same library. Keep the raw listener on host loopback and restrict access to the container network.
- The Caddy example denies all requests. For a separately approved host, configure a trusted hostname, retain the empty backend base path and replace the site-level denial with `import lyrics_routes` only after validating the configuration. The example limits access to health and lookup, drops cookies, bounds request size and sets upstream timeouts. Keep access logs and debug traces off. Verify host rejection, HTTP redirect or denial, certificate trust, header and body redaction, and a successful authenticated lookup before enabling clients. A nonempty prefix requires corresponding proxy routes and the same prefix in the client.
- Keep upstream flags off unless separately authorized. A local AMLL directory needs its own read-only mount. Do not forward client credentials to upstreams. Test with approved metadata only and retain no response bodies.
- For rollback, close the proxy, stop the service and retain the volume. Keep a protected, consistent offline snapshot of the database and matching library before upgrades. Restore the prior image and matching snapshot in isolation. Recheck revocations and rotate keys before reopening because a restored snapshot may re-enable old credentials. Never use the disposable CI volume cleanup procedure on operator data.

The server limits all protected attempts per direct peer before verification (four times configured RPM, minimum 60), separately throttles errors (one quarter RPM, minimum 10), and limits valid requests per managed ID or shared legacy token. Anonymous limits use direct peer IP. Forwarded headers are ignored. Proxy users can share a peer budget. Apply limits at the edge too. Limits are in-memory and reset on restart.

### Operating the local service

Use Python 3.11+ from this folder with `PYTHONPATH=src`. Set environment variables explicitly using `.env.example` as a reference. There is no dotenv loader. Configure a dedicated trusted library and keep the SQLite database outside it. Both index commands rebuild atomically. Run reindex after file changes. Restarting validates and rebuilds the index. Invalid base files block replacement. Missing or incompatible auxiliary content is omitted. Give each distinct recording version its own permanent ID.

The index stores lyric text and metadata in SQLite. Cache entries are separately bounded by count and serialized payload bytes (32 MiB by default). Expiration governs reuse and does not securely erase database pages. `cache-clear` clears responses only. `cache-stats` hit/miss counters are process-local. Client TTL defaults to zero. A positive global client default should be set only with permission covering all entries without explicit TTLs.

For a future local container run, review `compose.yaml` and the read-only example library mount before using `docker compose up --build`. The loopback port maps to the non-root service. The named volume keeps the database separate from the image. Older bind-mounted data is not migrated automatically. Docker was unavailable during independent review.

Use `GET /v1/openapi.json` for the schemas. The [v1 contract](../../docs/EXTERNAL_LYRICS_PROVIDER_API.md) covers request fields and version selection. A base path prefix applies to all routes. Only the directly connected peer is used for rate limiting. Configure edge limits separately if using a proxy.

The Plus Android client (`ExternalLyricsProvider.java`) **rejects `http://` and private/loopback IPs in production**. Before connecting from a phone, place this service behind a publicly routable **HTTPS** reverse proxy (such as Caddy, Nginx, or Cloudflare Tunnel — see `Caddyfile.example`) with a valid TLS certificate. Do not expose private lyric collections publicly without appropriate access controls.

## Platform Portability
- **Windows / Linux / macOS:** Runs directly on Python 3.11+ with zero pip dependencies.
- **Docker / NAS:** `Dockerfile` and `compose.yaml` run as non-root `appuser` with a read-only `/library` mount and writable `/data` volume (Docker image builds were not executed during offline verification).
