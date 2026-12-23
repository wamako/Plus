"""Provider-independent interface and normalized internal records."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Protocol

from plus_lyrics.models import AuxiliaryTrack, LookupRequest, RecordingMetadata


@dataclass(frozen=True)
class ProviderEntry:
    provider_id: str
    provider_name: str
    version_id: str
    recording: RecordingMetadata
    format: str
    timing_precision: str
    content: str
    original_language: str | None = None
    translations: list[AuxiliaryTrack] = field(default_factory=list)
    romanization: AuxiliaryTrack | None = None
    attribution_url: str | None = None
    cache_ttl_seconds: int = 0
    content_revision: str = ""


class LyricsProvider(Protocol):
    provider_id: str
    display_name: str

    def revision(self) -> str: ...
    def find_candidates(self, req: LookupRequest) -> list[ProviderEntry]: ...
    def get_version(self, version_id: str) -> ProviderEntry | None: ...


class UpstreamError(RuntimeError):
    def __init__(self, outcome: str, message: str = "") -> None:
        super().__init__(message or outcome)
        self.outcome = outcome
