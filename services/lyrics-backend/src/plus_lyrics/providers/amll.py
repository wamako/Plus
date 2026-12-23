"""AMLL TTML local authorized dataset adapter (disabled by default)."""

from __future__ import annotations

import hashlib
import os
import re
from plus_lyrics.models import MAX_DURATION_MS, validate_recording_field, SPOTIFY_ID_RE
from pathlib import Path
import xml.etree.ElementTree as ET

from plus_lyrics.formats import FormatValidationError, validate_lyrics_content
from plus_lyrics.matching import matches_recording
from plus_lyrics.models import LookupRequest, RecordingMetadata
from plus_lyrics.providers.base import ProviderEntry


class AmllTtmlAdapter:
    provider_id: str = "amll_ttml"
    display_name: str = "AMLL TTML Dataset"

    def __init__(self, dataset_dir: Path | None = None, enabled: bool = False, max_file_bytes: int = 256 * 1024) -> None:
        self.dataset_dir = dataset_dir
        self.enabled = enabled
        self.max_file_bytes = max_file_bytes
        self._entries: dict[str, ProviderEntry] = {}
        if self.enabled:
            self.reload()

    def revision(self) -> str:
        return hashlib.sha256("".join(sorted(self._entries)).encode()).hexdigest()

    def reload(self) -> int:
        if not self.enabled:
            return 0
        if self.dataset_dir is None or not self.dataset_dir.is_dir():
            raise ValueError("AMLL directory missing")
        root = self.dataset_dir.absolute()
        entries = {}
        total = count = 0

        def fail(error):
            raise ValueError("Unreadable AMLL dataset") from error

        for directory, dirs, files in os.walk(root, onerror=fail, followlinks=False):
            parent = Path(directory)
            count += len(dirs) + len(files)
            if count > 10000 or parent.resolve() != parent or any((parent / d).resolve() != parent / d for d in dirs):
                raise ValueError("Unsafe or oversized AMLL tree")
            for name in sorted(files):
                if not name.lower().endswith(".ttml"):
                    continue
                path = parent / name
                if path.resolve() != path or not path.is_file():
                    raise ValueError("Invalid AMLL path")
                with path.open("rb") as stream:
                    raw = stream.read(self.max_file_bytes + 1)
                total += len(raw)
                if len(raw) > self.max_file_bytes or total > 16 * 1024 * 1024:
                    raise ValueError("AMLL dataset exceeds budget")
                entry = self._parse_ttml_file(raw.decode("utf-8"), raw)
                if entry is None:
                    raise ValueError("Incomplete AMLL identity")
                entries[entry.version_id] = entry
        self._entries = dict(sorted(entries.items()))
        return len(entries)

    def _parse_ttml_file(self, text: str, raw: bytes) -> ProviderEntry | None:
        if "<!" in text:
            raise FormatValidationError("Forbidden TTML declaration")
        try:
            root = ET.fromstring(text)
        except (ET.ParseError, LookupError):
            raise FormatValidationError("Malformed AMLL XML") from None
        meta: dict[str, list[str]] = {}
        head = root.find("{http://www.w3.org/ns/ttml}head")
        if head is None:
            return None
        for elem in head.iter():
            if elem.tag.split("}")[-1] == "meta":
                k = elem.attrib.get("key", "").strip()
                v = elem.attrib.get("value", "").strip()
                if k.lower() == "isrc":
                    k = "isrc"
                    if not re.fullmatch("[a-zA-Z]{2}-?[a-zA-Z0-9]{3}-?[0-9]{2}-?[0-9]{5}", v):
                        return None
                if k.lower() == "ncmmusicid" and not re.fullmatch("[1-9][0-9]{0,18}", v):
                    return None
                if k.lower() in ("spotifyid", "spotify_id"):
                    k = "spotifyId"
                if k and v:
                    meta.setdefault(k, []).append(v)

        for field in ("musicName", "album", "duration", "spotifyId"):
            if len(set(meta.get(field, []))) != 1:
                return None
        title = validate_recording_field(meta["musicName"][0])
        artist = validate_recording_field(", ".join(meta.get("artists", [])))
        album = validate_recording_field(meta["album"][0])
        track_id = meta["spotifyId"][0]
        duration = meta["duration"][0]
        if not all((title, artist, album)) or not SPOTIFY_ID_RE.fullmatch(track_id):
            return None
        if not re.fullmatch("[1-9][0-9]{0,7}", duration) or int(duration) > MAX_DURATION_MS:
            return None
        if any(e.get("value") != track_id for e in root.iter()
               if e.get("key", "").lower() in {"spotifyid", "spotify_id"}):
            return None
        if len(set(meta.get("isrc", []))) > 1:
            return None
        dur_ms = int(duration)
        precision = validate_lyrics_content("ttml", text, dur_ms, expected_id=track_id)
        digest = hashlib.sha256(raw).hexdigest()
        vid = f"amll:{digest}"
        rec = RecordingMetadata(
            title=title,
            artist=artist,
            album=album,
            duration_ms=dur_ms,
            spotify_track_id=track_id,
            isrc=(meta.get("isrc") or [None])[0],
        )
        return ProviderEntry(
            provider_id=self.provider_id,
            provider_name=self.display_name,
            version_id=vid,
            recording=rec,
            format="ttml",
            timing_precision=precision,
            content=text,
            attribution_url="https://github.com/amll-dev/amll-ttml-db",
            cache_ttl_seconds=0,
            content_revision=digest,
        )

    def find_candidates(self, req: LookupRequest) -> list[ProviderEntry]:
        if not self.enabled:
            return []
        return [e for e in self._entries.values() if req.spotify_track_id and matches_recording(req, e.recording)][:20]

    def get_version(self, version_id: str) -> ProviderEntry | None:
        if not self.enabled:
            return None
        return self._entries.get(version_id)
