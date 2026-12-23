"""HTTP server implementing Checkpoint 6F v1 endpoints using Python stdlib ThreadingHTTPServer."""

from __future__ import annotations

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import socket
import sqlite3
import threading
from typing import Any
from pathlib import Path

from plus_lyrics.auth import CredentialStore
from plus_lyrics.cache import BackendCache
from plus_lyrics.config import BackendConfig
from plus_lyrics.models import LookupRequest, SCHEMA_VERSION, StrictJsonError, outcome_response, parse_strict_json
from plus_lyrics.providers.local import LocalLibraryProvider
from plus_lyrics.security import RateLimiter, extract_bearer_token, verify_bearer_token
from plus_lyrics.service import LyricsLookupService




def build_openapi_spec(provider_name: str, protected: bool = True) -> dict[str, Any]:
    return {
        "openapi": "3.1.0",
        "info": {"title": provider_name, "version": "1.0.0"},
        "security": [{"BearerAuth": []}] if protected else [],
        "components": {"securitySchemes": {"BearerAuth": {"type": "http", "scheme": "bearer"}}, "schemas": {
            "LookupResponse": json.loads(Path(__file__).with_name("response.schema.json").read_text(encoding="utf8").replace("#/properties/", "#/components/schemas/LookupResponse/properties/")),
            "LookupRequest": {
                "type": "object", "additionalProperties": False,
                "required": ["schemaVersion", "spotifyTrackId", "title", "artist", "album", "durationMs"],
                "properties": {
                    "schemaVersion": {"type": "integer", "const": 1},
                    "spotifyTrackId": {"type": "string", "pattern": "^[a-zA-Z0-9]{22}$"},
                    **{k: {"type": "string", "minLength": 1, "maxLength": 300} for k in ("title","artist","album")},
                    "durationMs": {"type": "integer", "minimum": 1, "maximum": 86400000},
                    "translationLanguage": {"type": "string", "pattern": "^[a-z]{2}$"},
                    "versionId": {"type": "string", "pattern": "^[a-zA-Z0-9_:.~-]{1,128}$"},
                },
            }
        }},
        "paths": {
            "/v1/health": {
                "get": {
                    "summary": "Metadata-free health check",
                    "responses": {"200": {"description": "Healthy"}, "401": {"description": "Denied"},
                                  "429": {"description": "Rate limited"}, "503": {"description": "Unavailable"}},
                }
            },
            "/v1/lyrics/lookup": {
                "post": {
                    "summary": "Lookup lyrics by recording metadata or versionId",
                    "parameters": [{"name": "X-Plus-Lyrics-Compare", "in": "header",
                                    "schema": {"type": "string", "const": "1"}}],
                    "requestBody": {"required": True, "content": {"application/json": {
                        "schema": {"$ref": "#/components/schemas/LookupRequest"}}}},
                    "responses": {
                        "200": {"description": "Structured Checkpoint 6F outcome", "content": {
                            "application/json": {"schema": {"$ref": "#/components/schemas/LookupResponse"}}}},
                        "400": {"description": "Invalid request"},
                        "401": {"description": "Denied"},
                        "404": {"description": "Miss"},
                        "429": {"description": "Rate limited"},
                    },
                }
            },
        },
    }


class LyricsHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = False
    daemon_threads = False

    def process_request(self, request, client_address):
        if not self.concurrency_sem.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self.concurrency_sem.release()
            raise

    def process_request_thread(self, request, client_address):
        def expire():
            try:
                request.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

        timer = threading.Timer(self.config.request_timeout_seconds, expire)
        try:
            request.settimeout(self.config.request_timeout_seconds)
            timer.start()
            super().process_request_thread(request, client_address)
        finally:
            timer.cancel()
            self.concurrency_sem.release()

    def handle_error(self, request, client_address):
        # Never emit request or peer information on a disconnect.
        pass

    def __init__(
        self,
        server_address: tuple[str, int],
        config: BackendConfig,
        service: LyricsLookupService,
        cred_store: CredentialStore | None = None,
    ) -> None:
        self.config = config
        self.service = service
        self.cred_store = cred_store or CredentialStore(config.db_path)
        self.rate_limiter = RateLimiter(config.rate_limit_rpm)
        # Bound work before SQLite/PBKDF2, even for requests with plausible IDs.
        self.attempt_limiter = RateLimiter(max(60, 4 * config.rate_limit_rpm))
        self.bad_auth_limiter = RateLimiter(max(10, config.rate_limit_rpm // 4))
        self.concurrency_sem = threading.BoundedSemaphore(config.max_concurrent)
        super().__init__(server_address, _Handler)


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        # Never log request bodies, lyrics, or credentials.
        pass

    def send_error(self, code, message=None, explain=None):
        self.close_connection = True
        self._send_json({"schemaVersion": 1, "outcome": "INVALID"}, 405 if code == 501 else code)

    def _send_json(self, payload: dict[str, Any], status: int) -> None:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        if len(body) > min(262144, self.server.config.max_response_bytes):
            body = b'{"schemaVersion":1,"outcome":"INVALID"}'
            status = 400
        if status >= 400 and self.command == 'POST' and not getattr(self, '_body_read', False):
            self.close_connection = True
        self.send_response(status)
        if status == 401:
            self.send_header("WWW-Authenticate", 'Bearer realm="lyrics"')
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)
        self.wfile.flush()
        if self.close_connection:
            # Give the peer a bounded chance to read the flushed denial before
            # TCPServer.shutdown_request sends FIN. Early half-close can reset
            # incomplete POSTs on Windows. Never parse another request here.
            try:
                self.connection.settimeout(0.1)
                self.connection.recv(16384)
            except OSError:
                pass

    def _resolve_path(self) -> str | None:
        raw_path = self.path
        bp = self.server.config.normalized_base_path  # type: ignore[attr-defined]
        if bp:
            if not raw_path.startswith(bp):
                return None
            raw_path = raw_path[len(bp):] or "/"
        return raw_path

    def _reject(self, status: int) -> bool:
        outcome = {401: "DENIED", 429: "RATE_LIMITED", 503: "TRANSIENT"}[status]
        self._send_json({"schemaVersion": 1, "outcome": outcome}, status)
        return False

    def _check_auth_and_limits(self) -> bool:
        cfg = self.server.config
        ip = self.client_address[0]
        mode = cfg.access_mode
        bucket = f"anon:{ip}"
        if mode != "anonymous":
            if not self.server.attempt_limiter.allow(ip):
                return self._reject(429)
            headers = self.headers.get_all("Authorization") or []
            token = extract_bearer_token(headers)
            authenticated = False
            if token and mode == "managed":
                try:
                    result = self.server.cred_store.verify(token)
                except (sqlite3.Error, OSError, ValueError):
                    return self._reject(503)
                if result.ok and result.cred_id:
                    authenticated = True
                    bucket = f"cred:{result.cred_id}"
            elif token and mode == "legacy":
                authenticated = verify_bearer_token(headers[0], cfg.auth_token)
                bucket = "legacy"
            if not authenticated:
                return self._reject(401 if self.server.bad_auth_limiter.allow(ip) else 429)
        return self.server.rate_limiter.allow(bucket) or self._reject(429)

    def do_GET(self) -> None:
        self._body_read = False
        if "Transfer-Encoding" in self.headers or self.headers.get_all("Content-Length", []) not in ([], ["0"]):
            self.send_error(400)
            return
        cfg: BackendConfig = self.server.config  # type: ignore[attr-defined]
        service: LyricsLookupService = self.server.service  # type: ignore[attr-defined]
        if not self._check_auth_and_limits():
            return
        path = self._resolve_path()
        if path is None:
            payload, code = outcome_response("MISS", cfg.provider_name, 404)
            self._send_json(payload, code)
            return
        if path == "/v1/lyrics/lookup":
            self._send_json({"schemaVersion": 1, "outcome": "INVALID"}, 405)
            return
        if path == "/v1/health":
            payload, code = service.health()
            self._send_json(payload, code)
            return
        if path == "/v1/openapi.json":
            self._send_json(build_openapi_spec(cfg.provider_name, cfg.access_mode != "anonymous"), 200)
            return
        payload, code = outcome_response("MISS", cfg.provider_name, 404)
        self._send_json(payload, code)

    def do_POST(self) -> None:
        self._body_read = False
        cfg: BackendConfig = self.server.config  # type: ignore[attr-defined]
        service: LyricsLookupService = self.server.service  # type: ignore[attr-defined]
        if not self._check_auth_and_limits():
            return
        path = self._resolve_path()
        if path in {"/v1/health", "/v1/openapi.json"}:
            self.send_error(405)
            return
        if path != "/v1/lyrics/lookup":
            payload, code = outcome_response("MISS", cfg.provider_name, 404)
            self._send_json(payload, code)
            return

        try:
            if self.headers.get("Content-Type") and self.headers.get_content_type() != "application/json":
                self._send_json({"schemaVersion": 1, "outcome": "UNSUPPORTED"}, 415)
                return
            raw_len = self.headers.get("Content-Length")
            if (len(self.headers.get_all("Content-Length", [])) != 1 or not raw_len.isascii()
                    or not raw_len.isdigit() or "Transfer-Encoding" in self.headers or "Content-Encoding" in self.headers):
                payload, code = outcome_response("INVALID", cfg.provider_name, 400)
                self._send_json(payload, code)
                return
            try:
                content_len = int(raw_len)
            except ValueError:
                payload, code = outcome_response("INVALID", cfg.provider_name, 400)
                self._send_json(payload, code)
                return
            if content_len <= 0 or content_len > cfg.max_request_bytes:
                if 0 < content_len <= 65536:
                    self.rfile.read(content_len)
                self._body_read = content_len == 0 or 0 < content_len <= 65536
                payload, code = outcome_response("INVALID", cfg.provider_name, 400)
                self._send_json(payload, code)
                return

            raw_body = self.rfile.read(content_len)
            self._body_read = True
            if len(raw_body) != content_len:
                self._send_json({"schemaVersion": 1, "outcome": "INVALID"}, 400)
                return
            try:
                obj = parse_strict_json(raw_body)
            except StrictJsonError:
                payload, code = outcome_response("INVALID", cfg.provider_name, 400)
                self._send_json(payload, code)
                return

            req, err_outcome, err_status = LookupRequest.from_json(obj)
            if req is None:
                payload, code = outcome_response(err_outcome or "INVALID", cfg.provider_name, err_status)
                self._send_json(payload, code)
                return

            compare = self.headers.get_all("X-Plus-Lyrics-Compare", [])
            if compare not in ([], ["1"]) or (compare and req.version_id):
                self._send_json({"schemaVersion": 1, "outcome": "INVALID"}, 400)
                return
            payload, code = service.lookup(req, compare=bool(compare))
            self._send_json(payload, code)
        except Exception:
            payload, code = outcome_response("TRANSIENT", cfg.provider_name, 500)
            self._send_json(payload, code)



def create_server(config: BackendConfig, clock: Any = None) -> LyricsHTTPServer:
    _ = config.access_mode  # Validate before indexing or binding.
    provider = LocalLibraryProvider(
        library_dir=config.library_dir,
        db_path=config.db_path,
        display_name=config.provider_name,
        max_file_bytes=config.max_file_bytes,
    )
    if provider.reindex(strict=True).errors:
        raise ValueError("Library validation failed. Run validate before startup.")
    cache = BackendCache(
        db_path=config.db_path,
        enabled=config.cache_enabled,
        max_entries=config.cache_max_entries,
        max_bytes=config.cache_max_bytes,
        default_ttl_seconds=config.cache_default_ttl_seconds,
        max_ttl_seconds=config.cache_max_ttl_seconds,
        negative_ttl_seconds=config.negative_cache_ttl_seconds,
        clock=clock,
    )
    service = LyricsLookupService(config=config, provider=provider, cache=cache)
    cred_store = CredentialStore(config.db_path, clock=clock)
    return LyricsHTTPServer((config.host, config.port), config, service, cred_store=cred_store)
