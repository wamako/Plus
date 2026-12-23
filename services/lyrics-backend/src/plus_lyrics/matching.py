"""Conservative recording matching compatible with ExternalLyricsProvider.java."""

from __future__ import annotations

from plus_lyrics.models import LookupRequest, RecordingMetadata

DURATION_TOLERANCE_MS = 2000


def _norm(value: str | None) -> str:
    return (value or "").strip().lower()


def matches_recording(req: LookupRequest, rec: RecordingMetadata) -> bool:
    """Strict, edition-preserving recording match.

    - Contradictory Spotify IDs always fail.
    - Title and artist must match (trimmed, case-insensitive, preserving edition markers).
    - Album is required and must match.
    - Duration must be within inclusive ±2,000 ms.
    """
    if req.spotify_track_id and rec.spotify_track_id and req.spotify_track_id != rec.spotify_track_id:
        return False

    if _norm(req.title) != _norm(rec.title):
        return False
    if _norm(req.artist) != _norm(rec.artist):
        return False
    if not rec.album or _norm(req.album) != _norm(rec.album):
        return False

    if abs(rec.duration_ms - req.duration_ms) > DURATION_TOLERANCE_MS:
        return False

    return True
