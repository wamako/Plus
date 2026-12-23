"""Command-line management interface for the Plus external lyrics backend."""

from __future__ import annotations

import argparse
import json
import sys
import re

from plus_lyrics.auth import CredentialStore
from plus_lyrics.cache import BackendCache
from plus_lyrics.config import BackendConfig
from plus_lyrics.providers.local import LocalLibraryProvider
from plus_lyrics.server import create_server


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="plus-lyrics", description="Manage the Plus local lyrics backend")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("validate", help="Validate library manifests and lyric files without modifying index")
    sub.add_parser("index", help="Index valid library entries into SQLite")
    sub.add_parser("reindex", help="Rebuild index strictly (preserves previous index on error)")
    sub.add_parser("list", help="List indexed lyric versions")
    insp = sub.add_parser("inspect", help="Inspect metadata for a versionId")
    insp.add_argument("version_id")
    sub.add_parser("cache-stats", help="Show cache statistics")
    sub.add_parser("cache-clear", help="Clear response cache without touching source files")
    sub.add_parser("serve", help="Run the HTTP server (defaults to 127.0.0.1)")

    auth_parser = sub.add_parser("auth", help="Manage client API credentials")
    auth_sub = auth_parser.add_subparsers(dest="auth_command", required=True)
    auth_create = auth_sub.add_parser("create", help="Issue a new client credential")
    auth_create.add_argument("--label", default="", help="Optional human-readable label")
    auth_create.add_argument("--ttl-days", type=int, default=None, help="Optional expiration in days")
    auth_sub.add_parser("list", help="List credentials without exposing secrets")
    auth_revoke = auth_sub.add_parser("revoke", help="Revoke a credential by ID")
    auth_revoke.add_argument("cred_id")
    auth_rotate = auth_sub.add_parser("rotate", help="Rotate a credential by ID")
    auth_rotate.add_argument("cred_id")
    auth_rotate.add_argument("--ttl-days", type=int, default=None, help="Optional expiration in days")

    args = parser.parse_args(argv)
    cfg = BackendConfig.from_env()
    for root in (cfg.library_dir, cfg.amll_dir if cfg.amll_enabled else None):
        if root is not None and cfg.db_path.resolve().is_relative_to(root.resolve()):
            raise ValueError("Database must be outside library directories")
    if args.command == "serve":
        _ = cfg.normalized_base_path
        if cfg.access_mode == "managed" and not CredentialStore(cfg.db_path).has_active():
            raise ValueError("Managed startup requires an active credential. Run auth create first.")
    if args.command == "auth":
        if hasattr(args, "label") and (not args.label.isprintable() or len(args.label) > 64 or "plk_" in args.label):
            parser.error("Use a non-secret printable label of at most 64 characters")
        if getattr(args, "ttl_days", None) is not None and not 1 <= args.ttl_days <= 36500:
            parser.error("Lifetime must be 1 to 36500 days")
        if hasattr(args, "cred_id") and not re.fullmatch("[0-9a-f]{12}", args.cred_id):
            parser.error("Expected a credential ID")
        store = CredentialStore(cfg.db_path)
        if args.auth_command == "create":
            ttl_sec = args.ttl_days * 86400 if args.ttl_days and args.ttl_days > 0 else None
            rec, token = store.create(label=args.label, ttl_seconds=ttl_sec)
            print(json.dumps({"credId": rec.cred_id, "label": rec.label, "token": token}, indent=2))
            return 0
        if args.auth_command == "list":
            import time
            now = time.time()
            print(json.dumps([r.to_public_dict(now) for r in store.list_all()], indent=2))
            return 0
        if args.auth_command == "revoke":
            ok = store.revoke(args.cred_id)
            print(json.dumps({"revoked": ok, "credId": args.cred_id}, indent=2))
            return 0 if ok else 1
        if args.auth_command == "rotate":
            ttl_sec = args.ttl_days * 86400 if args.ttl_days and args.ttl_days > 0 else None
            res = store.rotate(args.cred_id, ttl_seconds=ttl_sec)
            if res is None:
                print(json.dumps({"error": "Credential unavailable, expired or revoked"}))
                return 1
            rec, token = res
            print(json.dumps({"credId": rec.cred_id, "label": rec.label, "token": token}, indent=2))
            return 0

    provider = LocalLibraryProvider(cfg.library_dir, cfg.db_path, cfg.provider_name, cfg.max_file_bytes)
    cache = BackendCache(
        cfg.db_path,
        enabled=cfg.cache_enabled,
        max_entries=cfg.cache_max_entries,
        default_ttl_seconds=cfg.cache_default_ttl_seconds,
        max_ttl_seconds=cfg.cache_max_ttl_seconds,
        negative_ttl_seconds=cfg.negative_cache_ttl_seconds,
    )

    if args.command == "validate":
        entries, errors = provider.validate_and_load_entries()
        print(json.dumps({"valid": len(entries), "errors": errors}, indent=2))
        return 1 if errors else 0

    if args.command in {"index", "reindex"}:
        stats = provider.reindex(strict=True)
        print(json.dumps({"indexed": stats.indexed, "errors": stats.errors}, indent=2))
        return 1 if stats.errors else 0

    if args.command == "list":
        items = [
            {
                "versionId": e.version_id,
                "title": e.recording.title,
                "artist": e.recording.artist,
                "format": e.format,
                "timingPrecision": e.timing_precision,
            }
            for e in provider.list_all()
        ]
        print(json.dumps(items, indent=2))
        return 0

    if args.command == "inspect":
        entry = provider.get_version(args.version_id)
        if entry is None:
            print(json.dumps({"error": "Not found"}))
            return 1
        print(
            json.dumps(
                {
                    "versionId": entry.version_id,
                    "recording": entry.recording.to_dict(),
                    "format": entry.format,
                    "timingPrecision": entry.timing_precision,
                    "originalLanguage": entry.original_language,
                    "translations": [t.language for t in entry.translations],
                    "hasRomanization": entry.romanization is not None,
                    "cacheTtlSeconds": entry.cache_ttl_seconds,
                },
                indent=2,
            )
        )
        return 0

    if args.command == "cache-stats":
        st = cache.stats()
        print(json.dumps({"entries": st.entries, "hits": st.hits, "misses": st.misses}, indent=2))
        return 0

    if args.command == "cache-clear":
        removed = cache.clear()
        print(json.dumps({"cleared": removed}, indent=2))
        return 0

    if args.command == "serve":
        srv = create_server(cfg)
        print(f"Serving on http://{cfg.host}:{cfg.port}{cfg.normalized_base_path}", flush=True)
        try:
            srv.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            srv.server_close()
        return 0

    return 2


if __name__ == "__main__":
    sys.exit(main())
