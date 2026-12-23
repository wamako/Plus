"""Local Library Provider backed by validated sidecar *.meta.json files and SQLite index."""

from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import sqlite3
from typing import Any

from plus_lyrics.formats import FormatValidationError, validate_auxiliary_lrc, validate_lyrics_content
from plus_lyrics.matching import matches_recording
from plus_lyrics.models import (
    LANG_TAG_RE,
    MAX_DURATION_MS,
    SPOTIFY_ID_RE,
    VERSION_ID_RE,
    AuxiliaryTrack,
    LookupRequest,
    RecordingMetadata,
    parse_strict_json,
    validate_https_url,
    validate_recording_field,
)
from plus_lyrics.providers.base import ProviderEntry


class LibraryValidationError(ValueError):
    """Raised when a library file or sidecar manifest fails validation."""


@dataclass(frozen=True)
class IndexStats:
    indexed: int
    errors: list[str]


def _safe_resolve_under(root: Path, rel_path: str, max_bytes: int) -> Path:
    if not rel_path or ":" in rel_path or "\\" in rel_path or "\x00" in rel_path:
        raise LibraryValidationError("Invalid relative path")
    if Path(rel_path).is_absolute() or ".." in Path(rel_path).parts:
        raise LibraryValidationError(f"Path traversal rejected: {rel_path}")
    resolved_root = root.resolve()
    target = (resolved_root / rel_path).resolve()
    try:
        target.relative_to(resolved_root)
    except ValueError as exc:
        raise LibraryValidationError(f"Symlink or path escapes library root: {rel_path}") from exc
    if not target.is_file():
        raise LibraryValidationError(f"Missing file: {rel_path}")
    if target.stat().st_size > max_bytes:
        raise LibraryValidationError(f"File exceeds size limit ({max_bytes} bytes): {rel_path}")
    return target


def _read_utf8(path: Path, max_bytes: int) -> str:
    with path.open("rb") as stream:
        raw = stream.read(max_bytes + 1)
    if len(raw) > max_bytes:
        raise LibraryValidationError(f"File exceeds size limit: {path.name}")
    try:
        return raw.decode("utf-8-sig").replace("\r\n", "\n")
    except UnicodeDecodeError as exc:
        raise LibraryValidationError(f"Invalid UTF-8 in {path.name}") from exc


class LocalLibraryProvider:
    provider_id = "local_library"

    def __init__(self, library_dir: Path, db_path: Path, display_name: str = "Plus Local Lyrics", max_file_bytes: int = 256 * 1024) -> None:
        self.library_dir = library_dir
        self.db_path = db_path
        if db_path.resolve().is_relative_to(library_dir.resolve()):
            raise LibraryValidationError("Database must be outside the library")
        self.display_name = display_name
        self.max_file_bytes = max_file_bytes
        self._init_db()

    def _connect(self) -> closing[sqlite3.Connection]:
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        conn = sqlite3.connect(self.db_path, timeout=0.5)
        conn.row_factory = sqlite3.Row
        conn.create_function("normalized", 1, lambda s: s.strip().lower(), deterministic=True)
        return closing(conn)

    def _init_db(self) -> None:
        with self._connect() as conn:
            with conn:
                conn.execute(
                """
                CREATE TABLE IF NOT EXISTS library_entries (
                    version_id TEXT PRIMARY KEY,
                    spotify_track_id TEXT,
                    isrc TEXT,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL,
                    duration_ms INTEGER NOT NULL,
                    format TEXT NOT NULL,
                    timing_precision TEXT NOT NULL,
                    content TEXT NOT NULL,
                    original_language TEXT,
                    translations_json TEXT NOT NULL,
                    romanization_json TEXT,
                    attribution_url TEXT,
                    cache_ttl_seconds INTEGER NOT NULL,
                    content_revision TEXT NOT NULL
                )
                """
            )

    def validate_and_load_entries(self) -> tuple[list[ProviderEntry], list[str]]:
        root = self.library_dir.resolve()
        if not root.is_dir():
            return [], [f"Library directory does not exist: {self.library_dir}"]

        entries: list[ProviderEntry] = []
        errors: list[str] = []
        seen_versions: set[str] = set()

        # Reject directory links before descending, including Windows junctions.
        import os
        manifests = []
        def failed(_):
            errors.append("Unreadable library directory")

        for folder, directories, files in os.walk(root, onerror=failed):
            for name in directories.copy():
                directory = Path(folder) / name
                if directory.is_symlink() or directory.resolve() != directory:
                    directories.remove(name)
                    errors.append("Linked library directory rejected")
            manifests.extend(Path(folder) / f for f in files if f.endswith(".meta.json"))

        for meta_path in sorted(manifests):
            try:
                resolved_meta = _safe_resolve_under(root, meta_path.relative_to(root).as_posix(), self.max_file_bytes)
            except (ValueError, OSError, RuntimeError):
                errors.append(f"Invalid or unsafe manifest: {meta_path.name}")
                continue

            try:
                entry = self._load_one_manifest(root, resolved_meta)
                if entry.version_id in seen_versions:
                    raise LibraryValidationError(f"Duplicate versionId: {entry.version_id}")
                seen_versions.add(entry.version_id)
                entries.append(entry)
            except (ValueError, OSError, RuntimeError) as exc:
                errors.append(f"{meta_path.name}: {exc}")

        return entries, errors

    def _load_one_manifest(self, root: Path, meta_path: Path) -> ProviderEntry:
        raw = _read_utf8(meta_path, self.max_file_bytes).encode("utf-8")
        meta = parse_strict_json(raw)

        version_id = meta.get("versionId")
        if not isinstance(version_id, str) or not VERSION_ID_RE.fullmatch(version_id):
            raise LibraryValidationError("Invalid or missing versionId")
        version_id = version_id.strip()

        title = validate_recording_field(meta.get("title"), required=True)
        artist = validate_recording_field(meta.get("artist"), required=True)
        album = validate_recording_field(meta.get("album"), required=True)
        if title is None or artist is None or album is None:
            raise LibraryValidationError("Missing or invalid title/artist/album")

        duration_ms = meta.get("durationMs")
        if type(duration_ms) is not int or duration_ms <= 0 or duration_ms > MAX_DURATION_MS:
            raise LibraryValidationError("Invalid durationMs")

        spotify_id: str | None = None
        if meta.get("spotifyTrackId") is not None:
            sid = meta["spotifyTrackId"]
            if not isinstance(sid, str) or not SPOTIFY_ID_RE.fullmatch(sid):
                raise LibraryValidationError("Invalid spotifyTrackId")
            spotify_id = sid

        isrc = validate_recording_field(meta.get("isrc"), required=False)

        fmt = str(meta.get("format", "")).strip().lower()
        lyrics_file = meta.get("lyricsFile")
        if not isinstance(lyrics_file, str) or not lyrics_file.strip():
            raise LibraryValidationError("Missing lyricsFile")

        rel_base = meta_path.parent.relative_to(root)
        lyrics_path = _safe_resolve_under(root, (rel_base / lyrics_file.strip()).as_posix(), self.max_file_bytes)
        if lyrics_path.name.endswith(".meta.json") or lyrics_path == self.db_path.resolve():
            raise LibraryValidationError("Invalid lyrics source")
        content = _read_utf8(lyrics_path, self.max_file_bytes)
        actual_precision = validate_lyrics_content(fmt, content, duration_ms, expected_id=spotify_id)

        declared_precision = meta.get("timingPrecision")
        if declared_precision is not None and declared_precision != actual_precision:
            raise LibraryValidationError(
                f"Declared timingPrecision '{declared_precision}' conflicts with actual '{actual_precision}'"
            )

        orig_lang: str | None = None
        if meta.get("originalLanguage") is not None:
            ol = str(meta["originalLanguage"]).strip().lower()
            if ol and not LANG_TAG_RE.match(ol):
                raise LibraryValidationError("Invalid originalLanguage")
            orig_lang = ol or None

        attribution_url = validate_https_url(meta.get("attributionUrl"))
        if meta.get("attributionUrl") is not None and attribution_url is None:
            raise LibraryValidationError("attributionUrl must be a valid https:// URL without credentials")

        cache_ttl = meta.get("cacheTtlSeconds", -1)
        if "cacheTtlSeconds" in meta and (type(cache_ttl) is not int or not 0 <= cache_ttl <= 86400):
            raise LibraryValidationError("Invalid cacheTtlSeconds")

        translations: list[AuxiliaryTrack] = []
        def auxiliary(item: Any, language: str) -> AuxiliaryTrack | None:
            if not isinstance(item, dict) or item.get("format", "lrc") != "lrc":
                return None
            file = item.get("file")
            if not isinstance(file, str):
                return None
            try:
                path = _safe_resolve_under(root, (rel_base / file).as_posix(), self.max_file_bytes)
                text = _read_utf8(path, self.max_file_bytes)
                if validate_auxiliary_lrc(fmt, content, text, duration_ms):
                    return AuxiliaryTrack(language, "lrc", text)
            except (ValueError, OSError, RuntimeError):
                pass
            return None

        raw_trans = meta.get("translations", [])
        if not isinstance(raw_trans, list) or len(raw_trans) > 16:
            raise LibraryValidationError("Invalid translations list")
        languages = [t.get("language") if isinstance(t, dict) else None for t in raw_trans]
        for item, language in zip(raw_trans, languages):
            if isinstance(language, str) and LANG_TAG_RE.fullmatch(language) and languages.count(language) == 1:
                track = auxiliary(item, language)
                if track:
                    translations.append(track)
        romanization = auxiliary(meta.get("romanization"), "")
        rev_hash = hashlib.sha256(json.dumps([meta, content, [t.content for t in translations],
            romanization.content if romanization else None], sort_keys=True).encode()).hexdigest()

        return ProviderEntry(
            provider_id=self.provider_id,
            provider_name=self.display_name,
            version_id=version_id,
            recording=RecordingMetadata(
                title=title,
                artist=artist,
                album=album,
                duration_ms=duration_ms,
                spotify_track_id=spotify_id,
                isrc=isrc,
            ),
            format=fmt,
            timing_precision=actual_precision,
            content=content,
            original_language=orig_lang,
            translations=translations,
            romanization=romanization,
            attribution_url=attribution_url,
            cache_ttl_seconds=cache_ttl,
            content_revision=rev_hash,
        )

    def reindex(self, strict: bool = False) -> IndexStats:
        entries, errors = self.validate_and_load_entries()
        if errors:
            # Preserve previous valid index when strict rebuild fails
            return IndexStats(indexed=0, errors=errors)

        with self._connect() as conn:
            with conn:
                conn.execute("CREATE INDEX IF NOT EXISTS recording_key ON library_entries(spotify_track_id, duration_ms)")
                conn.execute("DELETE FROM library_entries")
                conn.execute("CREATE TABLE IF NOT EXISTS library_revision (revision TEXT NOT NULL)")
                conn.execute("DELETE FROM library_revision")
                revision = hashlib.sha256("".join(e.content_revision for e in entries).encode()).hexdigest()
                conn.execute("INSERT INTO library_revision VALUES (?)", (revision,))
                if conn.execute("SELECT 1 FROM sqlite_master WHERE name='response_cache'").fetchone():
                    conn.execute("DELETE FROM response_cache")
                for e in entries:
                    conn.execute(
                        """
                        INSERT INTO library_entries (
                            version_id, spotify_track_id, isrc, title, artist, album, duration_ms,
                            format, timing_precision, content, original_language,
                            translations_json, romanization_json, attribution_url,
                            cache_ttl_seconds, content_revision
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (
                            e.version_id,
                            e.recording.spotify_track_id,
                            e.recording.isrc,
                            e.recording.title,
                            e.recording.artist,
                            e.recording.album,
                            e.recording.duration_ms,
                            e.format,
                            e.timing_precision,
                            e.content,
                            e.original_language,
                            json.dumps([t.to_translation_dict() for t in e.translations]),
                            json.dumps(e.romanization.to_romanization_dict()) if e.romanization else None,
                            e.attribution_url,
                            e.cache_ttl_seconds,
                            e.content_revision,
                        ),
                    )
        return IndexStats(indexed=len(entries), errors=errors)

    def _row_to_entry(self, row: sqlite3.Row) -> ProviderEntry:
        translations = [
            AuxiliaryTrack(language=t["language"], format=t["format"], content=t["content"])
            for t in json.loads(row["translations_json"])
        ]
        rom_raw = json.loads(row["romanization_json"]) if row["romanization_json"] else None
        romanization = (
            AuxiliaryTrack(language="", format=rom_raw["format"], content=rom_raw["content"])
            if rom_raw
            else None
        )
        return ProviderEntry(
            provider_id=self.provider_id,
            provider_name=self.display_name,
            version_id=row["version_id"],
            recording=RecordingMetadata(
                title=row["title"],
                artist=row["artist"],
                album=row["album"],
                duration_ms=row["duration_ms"],
                spotify_track_id=row["spotify_track_id"],
                isrc=row["isrc"],
            ),
            format=row["format"],
            timing_precision=row["timing_precision"],
            content=row["content"],
            original_language=row["original_language"],
            translations=translations,
            romanization=romanization,
            attribution_url=row["attribution_url"],
            cache_ttl_seconds=row["cache_ttl_seconds"],
            content_revision=row["content_revision"],
        )

    def has_reserved_versions(self, prefix: str) -> bool:
        with self._connect() as conn:
            return conn.execute("SELECT 1 FROM library_entries WHERE version_id GLOB ? LIMIT 1",
                                (prefix + ":*",)).fetchone() is not None

    def revision(self) -> str:
        with self._connect() as conn:
            return conn.execute("SELECT revision FROM library_revision").fetchone()[0]

    def list_all(self) -> list[ProviderEntry]:
        with self._connect() as conn:
            rows = conn.execute("SELECT * FROM library_entries ORDER BY version_id").fetchall()
        return [self._row_to_entry(r) for r in rows]

    def get_version(self, version_id: str) -> ProviderEntry | None:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM library_entries WHERE version_id = ?", (version_id,)).fetchone()
        return self._row_to_entry(row) if row else None

    def find_candidates(self, req: LookupRequest) -> list[ProviderEntry]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM library_entries WHERE (spotify_track_id = ? OR spotify_track_id IS NULL) "
                "AND duration_ms BETWEEN ? AND ? AND normalized(title) = normalized(?) "
                "AND normalized(artist) = normalized(?) AND normalized(album) = normalized(?) "
                "ORDER BY version_id LIMIT 20",
                (req.spotify_track_id, req.duration_ms - 2000, req.duration_ms + 2000, req.title, req.artist, req.album),
            )
            entries = []
            for row in rows:
                entry = self._row_to_entry(row)
                if matches_recording(req, entry.recording):
                    entries.append(entry)
                    if len(entries) >= 20:
                        break
        return entries
