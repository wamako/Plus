"""Provider orchestration, fallback, circuit breakers, single-flight deduplication, and diagnostics."""

from __future__ import annotations

from dataclasses import dataclass, replace
import threading
import time
from typing import Any, Callable

from plus_lyrics.matching import matches_recording
from plus_lyrics.models import LookupRequest
from plus_lyrics.providers.base import ProviderEntry
from plus_lyrics.providers.base import UpstreamError

from plus_lyrics.providers.registry import ProviderRegistry

@dataclass
class _Breaker:
    failures: int = 0
    open_until: float = 0.0
    reason: str = "TRANSIENT"


@dataclass
class _InflightCall:
    event: threading.Event
    result: tuple[str, list[ProviderEntry]] | None = None


class ProviderOrchestrator:
    def __init__(
        self,
        registry: ProviderRegistry,
        breaker_threshold: int = 2,
        breaker_cooldown_seconds: float = 300.0,
        clock: Callable[[], float] | None = None,
    ) -> None:
        self.registry = registry
        self.breaker_threshold = max(1, breaker_threshold)
        self.breaker_cooldown_seconds = breaker_cooldown_seconds
        self.clock = clock or time.monotonic
        self._breakers: dict[str, _Breaker] = {}
        self._stats: dict[str, dict[str, int]] = {}
        self._inflight_lock = threading.Lock()
        self._state = threading.RLock()
        self._inflight: dict[tuple, _InflightCall] = {}

    def _record_stat(self, pid: str, outcome: str) -> None:
        bucket = self._stats.setdefault(pid, {})
        bucket[outcome] = bucket.get(outcome, 0) + 1

    def _is_breaker_open(self, pid: str) -> bool:
        b = self._breakers.get(pid)
        return b is not None and b.open_until > self.clock()

    def _trip_or_reset(self, pid: str, outcome: str) -> None:
        if outcome in {"HIT", "MISS", "AMBIGUOUS"}:
            self._breakers.pop(pid, None)
            return
        if outcome in {"TRANSIENT", "RATE_LIMITED", "PROTOCOL"}:
            b = self._breakers.setdefault(pid, _Breaker())
            b.failures += 1
            if outcome == "RATE_LIMITED" or b.failures >= self.breaker_threshold:
                b.reason = outcome
                b.open_until = self.clock() + self.breaker_cooldown_seconds

    def get_version(self, version_id: str, req: LookupRequest) -> tuple[str, ProviderEntry | None]:
        status, entries = self.lookup(replace(req, version_id=version_id))
        return status, entries[0] if entries else None

    def lookup(self, req: LookupRequest, compare: bool = False) -> tuple[str, list[ProviderEntry]]:
        key = (req, compare)
        leader = False
        with self._inflight_lock:
            call = self._inflight.get(key)
            if call is None:
                call = _InflightCall(event=threading.Event())
                self._inflight[key] = call
                leader = True

        if not leader:
            call.event.wait(timeout=3.0)
            return call.result if call.result is not None else ("TRANSIENT", [])

        try:
            call.result = self._execute_ordered(req, compare)
            return call.result
        finally:
            call.event.set()
            with self._inflight_lock:
                self._inflight.pop(key, None)

    def _execute_ordered(self, req: LookupRequest, compare: bool) -> tuple[str, list[ProviderEntry]]:
        deadline = self.clock() + 3.0
        providers = self.registry.ordered_enabled()
        found = []
        primary = None
        if req.version_id:
            # Existing local IDs remain valid. Never substitute a remote version for a local collision.
            local = self.registry.get("local_library")
            owner = "lrclib" if req.version_id.startswith("lrclib:") else (
                "amll_ttml" if req.version_id.startswith("amll:") else "local_library")
            if owner != "local_library" and local and local.get_version(req.version_id):
                if any(p.provider_id == owner for p in providers):
                    return "MISMATCH", []
                owner = "local_library"
            providers = [p for p in providers if p.provider_id == owner]

        for provider in providers:
            pid = provider.provider_id
            with self._state:
                if self._is_breaker_open(pid):
                    self._record_stat(pid, "CIRCUIT_OPEN")
                    return (primary, found) if primary else (self._breakers[pid].reason, [])
            if self.clock() + getattr(provider, "timeout_seconds", 0) >= deadline:
                return (primary, found) if primary else ("TRANSIENT", [])
            try:
                if req.version_id:
                    entry = provider.get_version(req.version_id)
                    candidates = [entry] if entry else []
                else:
                    candidates = provider.find_candidates(req)
                if any(c.provider_id != pid or not matches_recording(req, c.recording)
                       or (req.version_id and c.version_id != req.version_id) for c in candidates):
                    raise UpstreamError("MISMATCH")
                if self.clock() >= deadline:
                    raise UpstreamError("TRANSIENT")
                status = "AMBIGUOUS" if len(candidates) > 1 else "HIT" if candidates else "MISS"
            except UpstreamError as err:
                status = err.outcome
            except Exception:
                status = "TRANSIENT"
            with self._state:
                self._trip_or_reset(pid, status)
                self._record_stat(pid, status)
            if status == "MISS":
                continue
            if status not in {"HIT", "AMBIGUOUS"}:
                return (primary, found) if primary else (status, [])
            if not compare or req.version_id:
                return status, candidates
            primary = primary or status
            for entry in candidates:
                if any(c.version_id == entry.version_id for c in found):
                    return "MISMATCH", []
                found.append(entry)
                if len(found) == 20:
                    return primary, found
        return primary or "MISS", found

    def health_summary(self) -> dict[str, Any]:
        """Sanitized provider health snapshot (no secrets, URLs, or track metadata)."""
        with self._state:
            return self._snapshot()

    def _snapshot(self):
        out: dict[str, Any] = {}
        for p in self.registry.all_providers():
            pid = p.provider_id
            out[pid] = {
                "enabled": bool(getattr(p, "enabled", True)),
                "circuitOpen": self._is_breaker_open(pid),
                "outcomes": dict(self._stats.get(pid, {})),
            }
        return out
