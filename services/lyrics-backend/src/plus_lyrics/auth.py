"""Managed API-key credential store using PBKDF2-HMAC-SHA256 verifiers in SQLite."""

from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
import hashlib
import hmac
from pathlib import Path
import secrets
import re
import sqlite3
import time
from typing import Callable

PBKDF2_ITERATIONS = 200_000
TOKEN_PREFIX = "plk_"


@dataclass(frozen=True)
class CredentialRecord:
    cred_id: str
    label: str
    created_at: float
    expires_at: float | None
    revoked_at: float | None

    def is_active(self, now: float) -> bool:
        if self.revoked_at is not None:
            return False
        if self.expires_at is not None and self.expires_at <= now:
            return False
        return True

    def to_public_dict(self, now: float) -> dict[str, object]:
        return {
            "credId": self.cred_id,
            "label": self.label,
            "createdAt": self.created_at,
            "expiresAt": self.expires_at,
            "revokedAt": self.revoked_at,
            "active": self.is_active(now),
        }


@dataclass(frozen=True)
class AuthResult:
    ok: bool
    reason: str
    cred_id: str | None = None


def _hash_secret(secret: str, salt_hex: str) -> str:
    dk = hashlib.pbkdf2_hmac(
        "sha256",
        secret.encode("utf-8"),
        bytes.fromhex(salt_hex),
        PBKDF2_ITERATIONS,
    )
    return dk.hex()


def parse_managed_token(raw_token: str) -> tuple[str, str] | None:
    match = re.fullmatch(r"plk_([a-f0-9]{12})_([a-zA-Z0-9_-]{43})", raw_token)
    return (match[1], match[2]) if match else None


class CredentialStore:
    def __init__(self, db_path: Path, clock: Callable[[], float] | None = None) -> None:
        self.db_path = db_path
        self.clock = clock or time.time
        self._init_db()

    def _connect(self) -> closing[sqlite3.Connection]:
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        conn = sqlite3.connect(self.db_path, timeout=1)
        conn.row_factory = sqlite3.Row
        return closing(conn)

    def _init_db(self) -> None:
        with self._connect() as conn:
            with conn:
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS api_credentials (
                        cred_id TEXT PRIMARY KEY,
                        label TEXT NOT NULL,
                        salt TEXT NOT NULL,
                        verifier_hash TEXT NOT NULL,
                        created_at REAL NOT NULL,
                        expires_at REAL,
                        revoked_at REAL
                    )
                    """
                )

    def create(self, label: str = "", ttl_seconds: int | None = None) -> tuple[CredentialRecord, str]:
        with self._connect() as conn, conn:
            return self._issue(conn, label, ttl_seconds)

    def _issue(self, conn: sqlite3.Connection, label: str, ttl_seconds: int | None,
               *, previous_expiry: float | None = None) -> tuple[CredentialRecord, str]:
        clean_label = label.strip()
        if len(clean_label) > 64 or not clean_label.isprintable() or TOKEN_PREFIX in clean_label:
            raise ValueError("Invalid credential label")
        if ttl_seconds is not None and not 0 < ttl_seconds <= 36500 * 86400:
            raise ValueError("Invalid credential lifetime")
        now = self.clock()
        expires_at = now + ttl_seconds if ttl_seconds is not None else previous_expiry
        cred_id = secrets.token_hex(6)
        secret = secrets.token_urlsafe(32)
        salt = secrets.token_hex(16)
        verifier = _hash_secret(secret, salt)
        conn.execute(
            """INSERT INTO api_credentials (cred_id, label, salt, verifier_hash, created_at, expires_at, revoked_at)
               VALUES (?, ?, ?, ?, ?, ?, NULL)""",
            (cred_id, clean_label, salt, verifier, now, expires_at),
        )
        rec = CredentialRecord(cred_id, clean_label, now, expires_at, None)
        return rec, f"{TOKEN_PREFIX}{cred_id}_{secret}"

    def has_active(self) -> bool:
        with self._connect() as conn:
            return conn.execute(
                "SELECT 1 FROM api_credentials WHERE revoked_at IS NULL "
                "AND (expires_at IS NULL OR expires_at > ?) LIMIT 1", (self.clock(),)
            ).fetchone() is not None

    def list_all(self) -> list[CredentialRecord]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT cred_id, label, created_at, expires_at, revoked_at FROM api_credentials ORDER BY created_at DESC"
            ).fetchall()
        return [
            CredentialRecord(r["cred_id"], r["label"], r["created_at"], r["expires_at"], r["revoked_at"])
            for r in rows
        ]

    def revoke(self, cred_id: str) -> bool:
        now = self.clock()
        with self._connect() as conn:
            with conn:
                cur = conn.execute(
                    "UPDATE api_credentials SET revoked_at = ? WHERE cred_id = ? AND revoked_at IS NULL",
                    (now, cred_id.strip()),
                )
                return cur.rowcount > 0

    def rotate(self, cred_id: str, ttl_seconds: int | None = None) -> tuple[CredentialRecord, str] | None:
        with self._connect() as conn, conn:
            conn.execute("BEGIN IMMEDIATE")
            now = self.clock()
            row = conn.execute(
                """SELECT label, expires_at FROM api_credentials WHERE cred_id = ? AND revoked_at IS NULL
                   AND (expires_at IS NULL OR expires_at > ?)""", (cred_id.strip(), now),
            ).fetchone()
            if row is None:
                return None
            conn.execute("UPDATE api_credentials SET revoked_at = ? WHERE cred_id = ?", (now, cred_id.strip()))
            return self._issue(conn, row["label"], ttl_seconds, previous_expiry=row["expires_at"])

    def has_active_credentials(self) -> bool:
        now = self.clock()
        return any(r.is_active(now) for r in self.list_all())

    def verify(self, raw_token: str) -> AuthResult:
        parsed = parse_managed_token(raw_token)
        if parsed is None:
            return AuthResult(False, "invalid_format")
        cred_id, secret = parsed
        with self._connect() as conn:
            row = conn.execute(
                "SELECT salt, verifier_hash, expires_at, revoked_at FROM api_credentials WHERE cred_id = ?",
                (cred_id,),
            ).fetchone()
        if row is None:
            return AuthResult(False, "unknown")
        now = self.clock()
        if row["revoked_at"] is not None:
            return AuthResult(False, "revoked", cred_id)
        if row["expires_at"] is not None and row["expires_at"] <= now:
            return AuthResult(False, "expired", cred_id)
        candidate_hash = _hash_secret(secret, row["salt"])
        if not hmac.compare_digest(candidate_hash.encode("ascii"), row["verifier_hash"].encode("ascii")):
            return AuthResult(False, "invalid_secret", cred_id)
        # A rotation or revoke may have committed during the expensive verification.
        with self._connect() as conn:
            active = conn.execute(
                """SELECT 1 FROM api_credentials WHERE cred_id = ? AND verifier_hash = ? AND revoked_at IS NULL
                   AND (expires_at IS NULL OR expires_at > ?)""", (cred_id, candidate_hash, self.clock()),
            ).fetchone()
        return AuthResult(bool(active), "ok" if active else "inactive", cred_id)
