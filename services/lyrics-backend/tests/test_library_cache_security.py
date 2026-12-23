import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.cache import BackendCache
from plus_lyrics.providers.local import LocalLibraryProvider
from plus_lyrics.security import RateLimiter, verify_bearer_token


class LibraryCacheSecurityTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_path_traversal_and_duplicate_version_rejected_and_strict_reindex_preserves_prior(self) -> None:
        lib = self.root / "lib"
        lib.mkdir()
        db = self.root / "db.sqlite3"
        (lib / "ok.lrc").write_text("[00:01.00]Valid", encoding="utf-8")
        (lib / "ok.meta.json").write_text(
            json.dumps(
                {
                    "versionId": "v-ok",
                    "title": "Ok",
                    "artist": "Artist",
                    "album": "Album",
                    "durationMs": 10_000,
                    "format": "lrc",
                    "lyricsFile": "ok.lrc",
                }
            ),
            encoding="utf-8",
        )
        provider = LocalLibraryProvider(lib, db)
        stats1 = provider.reindex(strict=True)
        self.assertEqual(1, stats1.indexed)
        self.assertEqual([], stats1.errors)

        # Add a bad manifest with path traversal -> strict reindex fails but preserves v-ok
        (lib / "bad.meta.json").write_text(
            json.dumps(
                {
                    "versionId": "v-bad",
                    "title": "Bad",
                    "artist": "Artist",
                    "album": "Album",
                    "durationMs": 10_000,
                    "format": "lrc",
                    "lyricsFile": "../../etc/passwd",
                }
            ),
            encoding="utf-8",
        )
        stats2 = provider.reindex(strict=True)
        self.assertEqual(0, stats2.indexed)
        self.assertEqual(1, len(stats2.errors))
        self.assertIsNotNone(provider.get_version("v-ok"))

    def test_cache_ttl_eviction_and_never_caches_transient_failures(self) -> None:
        now = [1000.0]
        cache = BackendCache(
            self.root / "cache.sqlite3",
            enabled=True,
            max_entries=2,
            default_ttl_seconds=60,
            negative_ttl_seconds=10,
            clock=lambda: now[0],
        )
        cache.put("k1", "HIT", {"outcome": "HIT"}, 200)
        cache.put("k2", "TRANSIENT", {"outcome": "TRANSIENT"}, 503)
        self.assertIsNotNone(cache.get("k1"))
        self.assertIsNone(cache.get("k2"))

        now[0] += 61.0
        self.assertIsNone(cache.get("k1"))

        # Eviction when max_entries=2
        cache.put("a", "HIT", {"v": 1}, 200)
        now[0] += 1.0
        cache.put("b", "HIT", {"v": 2}, 200)
        now[0] += 1.0
        cache.put("c", "HIT", {"v": 3}, 200)
        self.assertEqual(2, cache.stats().entries)
        self.assertIsNone(cache.get("a"))
        self.assertEqual(2, cache.clear())

    def test_rate_limiter_and_bearer_auth(self) -> None:
        now = [100.0]
        limiter = RateLimiter(max_per_minute=2, clock=lambda: now[0])
        self.assertTrue(limiter.allow("127.0.0.1"))
        self.assertTrue(limiter.allow("127.0.0.1"))
        self.assertFalse(limiter.allow("127.0.0.1"))
        now[0] += 61.0
        self.assertTrue(limiter.allow("127.0.0.1"))

        self.assertTrue(verify_bearer_token("Bearer secret123", "secret123"))
        self.assertFalse(verify_bearer_token("Bearer wrong", "secret123"))
        self.assertFalse(verify_bearer_token(None, "secret123"))


if __name__ == "__main__":
    unittest.main()
