"""Configuration for the Plus external lyrics backend."""

from __future__ import annotations

from dataclasses import dataclass, field
import os
import re
from pathlib import Path


def _env_bool(name: str, default: bool) -> bool:
    raw = os.environ.get(name)
    if raw is None:
        return default
    value = raw.strip().lower()
    if name in {"PLUS_LYRICS_AUTH_ENABLED", "PLUS_LYRICS_LRCLIB_ENABLED", "PLUS_LYRICS_AMLL_ENABLED"} and value not in {"0","false","off","no","1","true","on","yes"}:
        raise ValueError("Invalid authentication flag")
    return value in {"1", "true", "yes", "on"}


def _env_int(name: str, default: int, minimum: int = 0, maximum: int = 10_000_000) -> int:
    raw = os.environ.get(name)
    if raw is None or not raw.strip():
        return default
    try:
        val = int(raw.strip())
    except ValueError:
        if name.startswith("PLUS_LYRICS_UPSTREAM_"):
            raise ValueError("Invalid upstream budget") from None
        return default
    if name.startswith("PLUS_LYRICS_UPSTREAM_") and not minimum <= val <= maximum:
        raise ValueError("Upstream budget out of bounds")
    return max(minimum, min(maximum, val))


@dataclass(frozen=True)
class BackendConfig:
    host: str = "127.0.0.1"
    port: int = 8787
    base_path: str = ""
    provider_name: str = "Plus Local Lyrics"
    library_dir: Path = Path("./examples/library")
    db_path: Path = Path("./data/lyrics_backend.sqlite3")
    max_request_bytes: int = 16 * 1024
    max_response_bytes: int = 256 * 1024
    max_file_bytes: int = 256 * 1024
    max_candidates: int = 20
    rate_limit_rpm: int = 120
    max_concurrent: int = 16
    request_timeout_seconds: float = 3.5
    cache_enabled: bool = True
    cache_max_bytes: int = 32 * 1024 * 1024
    cache_max_entries: int = 500
    cache_default_ttl_seconds: int = 300
    cache_max_ttl_seconds: int = 86400
    negative_cache_ttl_seconds: int = 30
    client_cache_default_ttl_seconds: int = 0
    auth_enabled: bool = False
    auth_token: str = field(default="", repr=False)
    auth_mode: str | None = None
    lrclib_enabled: bool = False
    upstream_rpm: int = 30
    upstream_timeout_ms: int = 2000
    amll_enabled: bool = False
    amll_dir: Path | None = None
    provider_priority: tuple[str, ...] = ("local_library", "amll_ttml", "lrclib")

    @property
    def access_mode(self) -> str:
        mode = self.auth_mode
        if mode is None:
            mode = "legacy" if self.auth_enabled else "anonymous"
        if mode == "legacy":
            if not self.auth_enabled or not re.fullmatch(r"[A-Za-z0-9._~+/-]+=*", self.auth_token) or len(self.auth_token) > 448:
                raise ValueError("Legacy authentication requires a valid bearer token and enabled flag")
        elif mode not in {"anonymous", "managed"} or self.auth_enabled or self.auth_token:
            raise ValueError("Invalid or conflicting authentication settings")
        if mode == "anonymous" and self.host not in {"127.0.0.1", "::1", "localhost"}:
            raise ValueError("Anonymous access requires a loopback bind")
        return mode

    @property
    def normalized_base_path(self) -> str:
        bp = self.base_path.strip()
        if not bp or bp == "/":
            return ""
        if not bp.startswith("/"):
            bp = "/" + bp
        if not re.fullmatch(r"(?:/[A-Za-z0-9_~-][A-Za-z0-9._~-]*)+/?", bp):
            raise ValueError("Invalid backend base path")
        return bp.rstrip("/")

    @classmethod
    def from_env(cls) -> BackendConfig:
        return cls(
            host=os.environ.get("PLUS_LYRICS_HOST", "127.0.0.1").strip() or "127.0.0.1",
            port=_env_int("PLUS_LYRICS_PORT", 8787, 1, 65535),
            base_path=os.environ.get("PLUS_LYRICS_BASE_PATH", ""),
            provider_name=(os.environ.get("PLUS_LYRICS_PROVIDER_NAME", "Plus Local Lyrics").strip() or "Plus Local Lyrics")[:64],
            library_dir=Path(os.environ.get("PLUS_LYRICS_LIBRARY_DIR", "./examples/library")),
            db_path=Path(os.environ.get("PLUS_LYRICS_DB_PATH", "./data/lyrics_backend.sqlite3")),
            max_request_bytes=_env_int("PLUS_LYRICS_MAX_REQUEST_BYTES", 16 * 1024, 1024, 1024 * 1024),
            max_response_bytes=_env_int("PLUS_LYRICS_MAX_RESPONSE_BYTES", 256 * 1024, 1024, 256 * 1024),
            max_file_bytes=_env_int("PLUS_LYRICS_MAX_FILE_BYTES", 256 * 1024, 1024, 256 * 1024),
            max_candidates=_env_int("PLUS_LYRICS_MAX_CANDIDATES", 20, 1, 20),
            rate_limit_rpm=_env_int("PLUS_LYRICS_RATE_LIMIT_RPM", 120, 1, 100_000),
            max_concurrent=_env_int("PLUS_LYRICS_MAX_CONCURRENT", 16, 1, 256),
            cache_enabled=_env_bool("PLUS_LYRICS_CACHE_ENABLED", True),
            cache_max_bytes=_env_int("PLUS_LYRICS_CACHE_MAX_BYTES", 33554432, 1, 1073741824),
            cache_max_entries=_env_int("PLUS_LYRICS_CACHE_MAX_ENTRIES", 500, 1, 100_000),
            cache_default_ttl_seconds=_env_int("PLUS_LYRICS_CACHE_DEFAULT_TTL_SECONDS", 300, 0, 86400),
            cache_max_ttl_seconds=_env_int("PLUS_LYRICS_CACHE_MAX_TTL_SECONDS", 86400, 0, 86400),
            negative_cache_ttl_seconds=_env_int("PLUS_LYRICS_NEGATIVE_CACHE_TTL_SECONDS", 30, 0, 3600),
            client_cache_default_ttl_seconds=_env_int("PLUS_LYRICS_CLIENT_CACHE_DEFAULT_TTL_SECONDS", 0, 0, 86400),
            lrclib_enabled=_env_bool("PLUS_LYRICS_LRCLIB_ENABLED", False),
            amll_enabled=_env_bool("PLUS_LYRICS_AMLL_ENABLED", False),
            amll_dir=Path(os.environ["PLUS_LYRICS_AMLL_DIR"]) if os.getenv("PLUS_LYRICS_AMLL_DIR", "").strip() else None,
            provider_priority=tuple(v.strip() for v in os.getenv("PLUS_LYRICS_PROVIDER_PRIORITY",
                                                               "local_library,amll_ttml,lrclib").split(",")),
            upstream_rpm=_env_int("PLUS_LYRICS_UPSTREAM_RPM", 30, 1, 120),
            upstream_timeout_ms=_env_int("PLUS_LYRICS_UPSTREAM_TIMEOUT_MS", 2000, 100, 2500),
            auth_enabled=_env_bool("PLUS_LYRICS_AUTH_ENABLED", False),
            auth_token=os.environ.get("PLUS_LYRICS_AUTH_TOKEN", ""),
            auth_mode=(os.environ["PLUS_LYRICS_AUTH_MODE"].strip().lower()
                       if "PLUS_LYRICS_AUTH_MODE" in os.environ else None),
        )
