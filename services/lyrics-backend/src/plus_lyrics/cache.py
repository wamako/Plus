"""Bounded SQLite response cache with controllable clock and negative-miss policy."""

from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import sqlite3
import time
from typing import Any, Callable

NEVER_CACHE_OUTCOMES = frozenset({
    "INVALID",
    "UNSUPPORTED",
    "AMBIGUOUS",
    "DENIED",
    "RESTRICTED",
    "RATE_LIMITED",
    "QUOTA",
    "TRANSIENT",
    "MISMATCH",
})


@dataclass(frozen=True)
class CacheStats:
    entries: int
    hits: int
    misses: int


class BackendCache:
    def __init__(
        self,
        db_path: Path,
        enabled: bool = True,
        max_entries: int = 500,
        default_ttl_seconds: int = 300,
        max_ttl_seconds: int = 86400,
        negative_ttl_seconds: int = 30,
        clock: Callable[[], float] | None = None,
        max_bytes: int = 32 * 1024 * 1024,
    ) -> None:
        self.db_path = db_path
        self.enabled = enabled
        self.max_bytes = max_bytes
        self.max_entries = max(1, max_entries)
        self.default_ttl_seconds = max(0, default_ttl_seconds)
        self.max_ttl_seconds = max(0, max_ttl_seconds)
        self.negative_ttl_seconds = max(0, negative_ttl_seconds)
        self.clock = clock or time.time
        self._hits = 0
        self._misses = 0
        self._init_db()

    def _connect(self) -> closing[sqlite3.Connection]:
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        return closing(sqlite3.connect(self.db_path, timeout=0.5))

    def _init_db(self) -> None:
        with self._connect() as conn:
            with conn:
                conn.execute(
                """
                CREATE TABLE IF NOT EXISTS response_cache (
                    cache_key TEXT PRIMARY KEY,
                    payload_json TEXT NOT NULL,
                    http_status INTEGER NOT NULL,
                    expires_at REAL NOT NULL,
                    last_accessed REAL NOT NULL
                )
                """
            )

    @staticmethod
    def build_key(
        provider_id: str,
        spotify_track_id: str | None,
        title: str,
        artist: str,
        album: str,
        duration_ms: int,
        version_id: str | None,
        translation_language: str | None,
        content_revision: str,
        config_revision: str,
    ) -> str:
        raw = json.dumps(
            [
                provider_id,
                spotify_track_id or "",
                title.strip().lower(),
                artist.strip().lower(),
                album.strip().lower(),
                duration_ms,
                version_id or "",
                translation_language or "",
                content_revision,
                config_revision,
            ],
            separators=(",", ":"),
        )
        return hashlib.sha256(raw.encode("utf-8")).hexdigest()

    def get(self, key: str) -> tuple[dict[str, Any], int] | None:
        if not self.enabled:
            return None
        now = self.clock()
        with self._connect() as conn:
            with conn:
                row = conn.execute(
                    "SELECT payload_json, http_status, expires_at FROM response_cache WHERE cache_key = ?",
                    (key,),
                ).fetchone()
                if row is None:
                    self._misses += 1
                    return None
                payload_json, http_status, expires_at = row
                if expires_at <= now:
                    conn.execute("DELETE FROM response_cache WHERE cache_key = ?", (key,))
                    self._misses += 1
                    return None
                conn.execute("UPDATE response_cache SET last_accessed = ? WHERE cache_key = ?", (now, key))
        self._hits += 1
        return json.loads(payload_json), int(http_status)

    def put(self, key: str, outcome: str, payload: dict[str, Any], http_status: int, ttl_seconds: int | None = None) -> None:
        if not self.enabled or outcome in NEVER_CACHE_OUTCOMES:
            return
        if outcome == "MISS":
            ttl = min(self.negative_ttl_seconds, self.max_ttl_seconds)
        elif outcome == "HIT":
            ttl = self.default_ttl_seconds if ttl_seconds is None else ttl_seconds
            ttl = min(ttl, self.max_ttl_seconds)
        else:
            return
        if ttl <= 0:
            return

        now = self.clock()
        expires_at = now + ttl
        serialized = json.dumps(payload, separators=(",", ":"), ensure_ascii=False)
        if len(serialized.encode()) > self.max_bytes:
            return
        with self._connect() as conn:
            with conn:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO response_cache (cache_key, payload_json, http_status, expires_at, last_accessed)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    (key, serialized, http_status, expires_at, now),
                )
                conn.execute("DELETE FROM response_cache WHERE expires_at <= ?", (now,))
                conn.execute("""
                    DELETE FROM response_cache WHERE rowid IN (
                        SELECT id FROM (
                            SELECT rowid AS id,
                                   ROW_NUMBER() OVER recent AS position,
                                   SUM(length(CAST(payload_json AS BLOB))) OVER recent AS total
                            FROM response_cache
                            WINDOW recent AS (ORDER BY last_accessed DESC, rowid DESC)
                        ) WHERE position > ? OR total > ?
                    )
                """, (self.max_entries, self.max_bytes))

    def clear(self) -> int:
        with self._connect() as conn:
            with conn:
                cur = conn.execute("DELETE FROM response_cache")
                return cur.rowcount

    def stats(self) -> CacheStats:
        now = self.clock()
        with self._connect() as conn:
            with conn:
                conn.execute("DELETE FROM response_cache WHERE expires_at <= ?", (now,))
                count = conn.execute("SELECT COUNT(*) FROM response_cache").fetchone()[0]
        return CacheStats(entries=int(count), hits=self._hits, misses=self._misses)
