"""Provider registry with strict configuration validation."""

from __future__ import annotations

from typing import Any

KNOWN_PROVIDER_IDS = frozenset({"local_library", "lrclib", "amll_ttml"})


class ProviderConfigError(ValueError):
    """Raised when provider registry configuration is invalid."""


class ProviderRegistry:
    def __init__(self, providers: list[Any], priority: list[str] | None = None) -> None:
        by_id: dict[str, Any] = {}
        for p in providers:
            if p.provider_id in by_id:
                raise ProviderConfigError(f"Duplicate provider ID: {p.provider_id}")
            if p.provider_id not in KNOWN_PROVIDER_IDS:
                raise ProviderConfigError(f"Unknown provider ID: {p.provider_id}")
            by_id[p.provider_id] = p

        order = priority if priority is not None else [p.provider_id for p in providers]
        seen: set[str] = set()
        ordered: list[Any] = []
        for pid in order:
            if pid in seen:
                raise ProviderConfigError(f"Duplicate provider in priority: {pid}")
            if pid not in by_id:
                raise ProviderConfigError(f"Unknown provider in priority: {pid}")
            seen.add(pid)
            ordered.append(by_id[pid])

        if seen != set(by_id):
            raise ProviderConfigError("Priority must list every registered provider")
        self._by_id = by_id
        self._ordered = ordered

    def ordered_enabled(self) -> list[Any]:
        return [p for p in self._ordered if getattr(p, "enabled", True)]

    def get(self, provider_id: str) -> Any | None:
        return self._by_id.get(provider_id)

    def all_providers(self) -> list[Any]:
        return list(self._ordered)

def configured_registry(config, local):
    from plus_lyrics.providers.amll import AmllTtmlAdapter
    from plus_lyrics.providers.lrclib import LrclibAdapter
    from plus_lyrics.security import RateLimiter

    if config.amll_enabled and config.amll_dir and config.db_path.resolve().is_relative_to(config.amll_dir.resolve()):
        raise ProviderConfigError("Keep the database outside the AMLL dataset")
    if ((config.lrclib_enabled and local.has_reserved_versions("lrclib"))
            or (config.amll_enabled and local.has_reserved_versions("amll"))):
        raise ProviderConfigError("Existing local version IDs conflict with an enabled namespace")
    return ProviderRegistry([
        local,
        LrclibAdapter(enabled=config.lrclib_enabled, timeout_seconds=config.upstream_timeout_ms / 1000,
                      limiter=RateLimiter(config.upstream_rpm)),
        AmllTtmlAdapter(config.amll_dir, config.amll_enabled, config.max_file_bytes),
    ], list(config.provider_priority))
