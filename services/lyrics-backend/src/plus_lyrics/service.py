"""Core lookup service coordinating providers, matching, translations, cache, and size limits."""

from __future__ import annotations

import hashlib
import json
from typing import Any

from plus_lyrics.cache import BackendCache
from plus_lyrics.config import BackendConfig
from plus_lyrics.models import (
    CandidateSummary,
    LookupRequest,
    LookupResponse,
    outcome_response,
)
from plus_lyrics.orchestrator import ProviderOrchestrator
from plus_lyrics.providers.base import LyricsProvider, ProviderEntry
from plus_lyrics.providers.registry import configured_registry


class LyricsLookupService:
    def __init__(
        self,
        config: BackendConfig,
        provider: LyricsProvider,
        cache: BackendCache,
        orchestrator: ProviderOrchestrator | None = None,
    ) -> None:
        self.config = config
        self.provider = provider
        self.cache = cache
        self.orchestrator = orchestrator or ProviderOrchestrator(configured_registry(config, provider))
        self._config_rev = hashlib.sha256(
            f"{config.provider_name}|{config.max_response_bytes}|{config.client_cache_default_ttl_seconds}|{config.cache_max_ttl_seconds}|{config.cache_default_ttl_seconds}|{config.negative_cache_ttl_seconds}".encode("utf-8")
        ).hexdigest()[:12]

    def health(self) -> tuple[dict[str, Any], int]:
        return {
            "schemaVersion": 1,
            "status": "ok",
            "providerName": self.config.provider_name,
            **({"providers": self.orchestrator.health_summary()} if self.config.access_mode != "anonymous" else {}),
        }, 200

    def lookup(self, req: LookupRequest, compare: bool = False) -> tuple[dict[str, Any], int]:
        try:
            payload, code = self._lookup(req, compare)
            if len(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode()) > self.config.max_response_bytes:
                return outcome_response("INVALID", self.config.provider_name)
            return payload, code
        except Exception:
            return outcome_response("TRANSIENT", self.config.provider_name, 503)

    def _lookup(self, req: LookupRequest, compare: bool) -> tuple[dict[str, Any], int]:
        # Never persist results, misses or ordering decisions from optional sources.
        local_only = self.orchestrator.registry.ordered_enabled() == [self.provider]
        cache_key = BackendCache.build_key(
            provider_id=self.provider.provider_id,
            spotify_track_id=req.spotify_track_id,
            title=req.title,
            artist=req.artist,
            album=req.album,
            duration_ms=req.duration_ms,
            version_id=req.version_id,
            translation_language=req.translation_language,
            content_revision=self.provider.revision(),
            config_revision=self._config_rev,
        ) if local_only else None

        cached = self.cache.get(cache_key) if local_only else None
        if cached is not None:
            return cached

        outcome, candidates = self.orchestrator.lookup(req, compare)
        if outcome not in {"HIT", "AMBIGUOUS"}:
            # Upstream denial is distinct from a client authentication challenge.
            code = {"MISS": 404, "RATE_LIMITED": 429, "TRANSIENT": 503}.get(outcome, 200)
            resp, code = outcome_response(outcome, self.config.provider_name, code)
            if outcome == "MISS" and local_only:
                self.cache.put(cache_key, "MISS", resp, code)
            return resp, code

        def summaries(entries):
            return [CandidateSummary(c.version_id, c.recording, c.format, c.timing_precision)
                    for c in entries[:self.config.max_candidates]]

        if outcome == "AMBIGUOUS":
            return LookupResponse(outcome=outcome, provider_name=self.config.provider_name,
                                  candidates=summaries(candidates)).to_dict(), 200

        entry = candidates[0]
        resp, code = self._build_hit_response(entry, req)
        if resp.get("outcome") == "HIT":
            if local_only:
                self.cache.put(cache_key, "HIT", resp, code)
            else:
                resp.pop("cacheTtlSeconds", None)
            if compare and len(candidates) > 1:
                alternatives = [c.to_dict() for c in summaries(candidates[1:])]
                while alternatives:
                    resp["alternatives"] = alternatives
                    if len(json.dumps(resp, ensure_ascii=False, separators=(",", ":")).encode()) <= self.config.max_response_bytes:
                        break
                    alternatives.pop()
                if not alternatives:
                    resp.pop("alternatives", None)
        return resp, code

    def _build_hit_response(self, entry: ProviderEntry, req: LookupRequest) -> tuple[dict[str, Any], int]:
        from plus_lyrics.formats import validate_lyrics_content, FormatValidationError
        try:
            precision = validate_lyrics_content(entry.format, entry.content, req.duration_ms, expected_id=req.spotify_track_id)
        except FormatValidationError:
            return outcome_response("INVALID", self.config.provider_name)
        if precision != entry.timing_precision:
            return outcome_response("INVALID", self.config.provider_name)
        translations = []
        if req.translation_language:
            translations = [t for t in entry.translations if t.language == req.translation_language]

        client_ttl = entry.cache_ttl_seconds if entry.cache_ttl_seconds >= 0 else self.config.client_cache_default_ttl_seconds
        client_ttl = max(0, min(client_ttl, self.config.cache_max_ttl_seconds))

        payload = LookupResponse(
            outcome="HIT",
            provider_name=entry.provider_name,
            version_id=entry.version_id,
            recording=entry.recording,
            format=entry.format,
            content=entry.content,
            original_language=entry.original_language,
            timing_precision=entry.timing_precision,
            translations=translations,
            romanization=entry.romanization,
            attribution_url=entry.attribution_url,
            cache_ttl_seconds=client_ttl,
            candidates=[],
        ).to_dict()

        serialized_len = len(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
        if serialized_len > min(262144, self.config.max_response_bytes):
            return outcome_response("INVALID", self.config.provider_name, 200)

        return payload, 200
