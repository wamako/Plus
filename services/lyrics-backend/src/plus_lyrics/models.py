"""Strict JSON parsing, Checkpoint 6F contract models, and structured error helpers."""

from __future__ import annotations

from dataclasses import dataclass, field
import json
import ipaddress
import math
import re
from typing import Any
from urllib.parse import urlparse

SCHEMA_VERSION = 1
MAX_JSON_DEPTH = 32
MAX_FIELD_LEN = 300
MAX_VERSION_LEN = 128
MAX_DURATION_MS = 86_400_000

SPOTIFY_ID_RE = re.compile(r"^[A-Za-z0-9]{22}$")
VERSION_ID_RE = re.compile(r"^[a-zA-Z0-9_:.~-]{1,128}$")
LANG_TAG_RE = re.compile(r"^[a-z]{2}$")

VALID_FORMATS = ("ttml", "lrc", "eslrc", "yrc", "richsync", "plain")
VALID_TIMING_PRECISION = ("word", "line", "plain")
VALID_OUTCOMES = (
    "HIT",
    "MISS",
    "AMBIGUOUS",
    "MISMATCH",
    "INVALID",
    "UNSUPPORTED",
    "DENIED",
    "RESTRICTED",
    "QUOTA",
    "RATE_LIMITED",
    "TRANSIENT",
)


class StrictJsonError(ValueError):
    """Raised when JSON is malformed, too deep, or contains duplicate keys."""


def _check_depth(obj: Any, depth: int = 0) -> None:
    if isinstance(obj, str):
        obj.encode("utf-8")
    if isinstance(obj, float) and not math.isfinite(obj):
        raise StrictJsonError("Non-finite number")
    if depth > MAX_JSON_DEPTH or (depth == MAX_JSON_DEPTH and isinstance(obj, (list, dict))):
        raise StrictJsonError("JSON nesting depth exceeded")
    if isinstance(obj, dict):
        for key, v in obj.items():
            key.encode('utf-8')
            _check_depth(v, depth + 1)
    elif isinstance(obj, list):
        for v in obj:
            _check_depth(v, depth + 1)


def _no_duplicate_keys_hook(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for k, v in pairs:
        if k in result:
            raise StrictJsonError(f"Duplicate JSON key: {k}")
        result[k] = v
    return result


def parse_strict_json(raw_bytes: bytes) -> dict[str, Any]:
    """Decode UTF-8 bytes and parse a JSON object with duplicate-key and depth checks."""
    try:
        text = raw_bytes.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise StrictJsonError("Invalid UTF-8") from exc
    if not text.strip():
        raise StrictJsonError("Empty JSON body")
    try:
        parsed = json.loads(text, object_pairs_hook=_no_duplicate_keys_hook)
        _check_depth(parsed)
    except (ValueError, RecursionError) as exc:
        raise StrictJsonError("Malformed JSON") from exc
    if not isinstance(parsed, dict):
        raise StrictJsonError("Root JSON value must be an object")
    return parsed


def has_control_chars(value: str) -> bool:
    return any(ord(c) < 32 or 127 <= ord(c) <= 159 for c in value)


def validate_recording_field(value: Any, required: bool = True) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        return None
    stripped = value.strip()
    if len(value.encode('utf-16-le')) > 2 * MAX_FIELD_LEN or has_control_chars(value):
        return None
    if required and not stripped:
        return None
    return stripped


def validate_https_url(raw: str | None) -> str | None:
    if not isinstance(raw, str) or len(raw) > 512 or not re.fullmatch(
        r"https://[A-Za-z0-9.:\[\]-]+(?:/[A-Za-z0-9._~-]+)*/?", raw
    ):
        return None
    try:
        url = urlparse(raw)
        host = url.hostname or ""
        if not host or url.port == 0 or any(p in (".", "..") for p in url.path.split("/")):
            return None
        if ":" in host or re.fullmatch(r"[0-9.]+", host):
            ip = ipaddress.ip_address(host)
            if not ip.is_global or ip.is_multicast or ip.version == 6:
                return None
        elif not re.fullmatch(r"[a-z0-9.-]+", host) or "." not in host or host.endswith((".", ".internal", ".local", ".localhost", ".home.arpa")):
            return None
    except ValueError:
        return None
    return raw


@dataclass(frozen=True)
class LookupRequest:
    schema_version: int
    title: str
    artist: str
    album: str
    duration_ms: int
    spotify_track_id: str | None = None
    translation_language: str | None = None
    version_id: str | None = None

    @classmethod
    def from_json(cls, obj: dict[str, Any]) -> tuple[LookupRequest | None, str | None, int]:
        """Parse and validate a POST /v1/lyrics/lookup request.

        Returns (request, error_outcome, http_status).
        """
        sv = obj.get("schemaVersion")
        if type(sv) is not int:
            return None, "INVALID", 400
        if sv != SCHEMA_VERSION:
            return None, "UNSUPPORTED", 200
        if obj.keys() - {"schemaVersion", "spotifyTrackId", "title", "artist", "album",
                         "durationMs", "translationLanguage", "versionId"}:
            return None, "INVALID", 400
        title, artist, album = (validate_recording_field(obj.get(k)) for k in ("title", "artist", "album"))
        dur = obj.get("durationMs")
        track_id = obj.get("spotifyTrackId")
        if not all((title, artist, album)) or type(dur) is not int or not 0 < dur <= MAX_DURATION_MS:
            return None, "INVALID", 400
        if not isinstance(track_id, str) or not SPOTIFY_ID_RE.fullmatch(track_id):
            return None, "INVALID", 400
        lang = obj.get("translationLanguage")
        if "translationLanguage" in obj and (not isinstance(lang, str) or not LANG_TAG_RE.fullmatch(lang)):
            return None, "INVALID", 400
        ver = obj.get("versionId")
        if "versionId" in obj and (not isinstance(ver, str) or not VERSION_ID_RE.fullmatch(ver)):
            return None, "INVALID", 400

        return cls(
            schema_version=sv,
            title=title,
            artist=artist,
            album=album,
            duration_ms=dur,
            spotify_track_id=track_id,
            translation_language=lang,
            version_id=ver,
        ), None, 200


@dataclass(frozen=True)
class RecordingMetadata:
    title: str
    artist: str
    album: str
    duration_ms: int
    spotify_track_id: str | None = None
    isrc: str | None = None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {
            "title": self.title,
            "artist": self.artist,
            "album": self.album,
            "durationMs": self.duration_ms,
        }
        if self.spotify_track_id:
            out["spotifyTrackId"] = self.spotify_track_id
        return out


@dataclass(frozen=True)
class CandidateSummary:
    version_id: str
    recording: RecordingMetadata
    format: str
    timing_precision: str

    def to_dict(self) -> dict[str, Any]:
        return {
            "versionId": self.version_id,
            "recording": self.recording.to_dict(),
            "format": self.format,
            "timingPrecision": self.timing_precision,
        }


@dataclass(frozen=True)
class AuxiliaryTrack:
    language: str
    format: str
    content: str

    def to_translation_dict(self) -> dict[str, Any]:
        return {
            "language": self.language,
            "format": self.format,
            "content": self.content,
        }

    def to_romanization_dict(self) -> dict[str, Any]:
        return {
            "format": self.format,
            "content": self.content,
        }


@dataclass(frozen=True)
class LookupResponse:
    outcome: str
    provider_name: str
    version_id: str | None = None
    recording: RecordingMetadata | None = None
    format: str | None = None
    content: str | None = None
    original_language: str | None = None
    timing_precision: str | None = None
    translations: list[AuxiliaryTrack] = field(default_factory=list)
    romanization: AuxiliaryTrack | None = None
    attribution_url: str | None = None
    cache_ttl_seconds: int = 0
    candidates: list[CandidateSummary] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {
            "schemaVersion": SCHEMA_VERSION,
            "outcome": self.outcome,
            "providerName": self.provider_name,
        }
        if self.version_id:
            out["versionId"] = self.version_id
        if self.recording is not None:
            out["recording"] = self.recording.to_dict()
        if self.format:
            out["format"] = self.format
        if self.content is not None:
            out["content"] = self.content
        if self.original_language:
            out["originalLanguage"] = self.original_language
        if self.timing_precision:
            out["timingPrecision"] = self.timing_precision
        if self.translations:
            out["translations"] = [t.to_translation_dict() for t in self.translations]
        if self.romanization is not None:
            out["romanization"] = self.romanization.to_romanization_dict()
        if self.attribution_url:
            out["attributionUrl"] = self.attribution_url
        if self.cache_ttl_seconds > 0:
            out["cacheTtlSeconds"] = self.cache_ttl_seconds
        if self.candidates:
            out["candidates"] = [c.to_dict() for c in self.candidates]
        return out


def outcome_response(outcome: str, provider_name: str, http_status: int = 200) -> tuple[dict[str, Any], int]:
    return LookupResponse(outcome=outcome, provider_name=provider_name).to_dict(), http_status
