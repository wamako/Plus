from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.cache import BackendCache
from plus_lyrics.config import BackendConfig
from plus_lyrics.models import LookupRequest
from plus_lyrics.providers.local import LocalLibraryProvider
from plus_lyrics.service import LyricsLookupService

EXAMPLES_DIR = Path(__file__).resolve().parents[1] / "examples" / "library"


class MatchingAndVersionTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        db = Path(self.tmp.name) / "test.sqlite3"
        self.cfg = BackendConfig(library_dir=EXAMPLES_DIR, db_path=db)
        self.provider = LocalLibraryProvider(EXAMPLES_DIR, db, self.cfg.provider_name)
        stats = self.provider.reindex(strict=True)
        self.assertEqual([], stats.errors)
        self.cache = BackendCache(db, enabled=True)
        self.service = LyricsLookupService(self.cfg, self.provider, self.cache)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_exact_match_and_duration_tolerance_boundaries(self) -> None:
        # Exact 180,000 ms -> HIT
        req_exact = LookupRequest(1, "Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection", 180000, "0123456789abcdefABCDEF")
        resp, code = self.service.lookup(req_exact)
        self.assertEqual(200, code)
        self.assertEqual("HIT", resp["outcome"])
        self.assertEqual("synth-track1-lrc-v1", resp["versionId"])

        # +2000 ms inclusive -> HIT
        req_edge = LookupRequest(1, "Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection", 182000, "0123456789abcdefABCDEF")
        resp2, _ = self.service.lookup(req_edge)
        self.assertEqual("HIT", resp2["outcome"])

        # +2001 ms -> MISS
        req_over = LookupRequest(1, "Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection", 182001, "0123456789abcdefABCDEF")
        resp3, code3 = self.service.lookup(req_over)
        self.assertEqual(404, code3)
        self.assertEqual("MISS", resp3["outcome"])

    def test_conflicting_spotify_id_and_edition_preservation(self) -> None:
        # Wrong Spotify ID -> MISS even though title/artist/album/duration match
        req_bad_id = LookupRequest(1, "Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection", 180000, "ZZZZZZZZZZZZZZZZZZZZZZ")
        resp, code = self.service.lookup(req_bad_id)
        self.assertEqual(404, code)
        self.assertEqual("MISS", resp["outcome"])

        # Edition marker preserved (Live vs Studio)
        req_live = LookupRequest(1, "Synthetic Horizon (Live)", "Unit Test Ensemble", "Synthetic Collection", 180000, None)
        resp_live, code_live = self.service.lookup(req_live)
        self.assertEqual(404, code_live)
        self.assertEqual("MISS", resp_live["outcome"])

    def test_ambiguous_candidates_and_explicit_version_selection(self) -> None:
        req = LookupRequest(1, "Dual Version Fixture", "Synthetic Duo", "Fixture Album", 200000, "1111111111111111111111")
        resp, code = self.service.lookup(req)
        self.assertEqual(200, code)
        self.assertEqual("AMBIGUOUS", resp["outcome"])
        self.assertEqual(2, len(resp["candidates"]))
        self.assertNotIn("content", resp)

        # Select word-timed version explicitly
        req_v2 = LookupRequest(1, "Dual Version Fixture", "Synthetic Duo", "Fixture Album", 200000, "1111111111111111111111", version_id="synth-track2-word-v2")
        resp_v2, code_v2 = self.service.lookup(req_v2)
        self.assertEqual(200, code_v2)
        self.assertEqual("HIT", resp_v2["outcome"])
        self.assertEqual("synth-track2-word-v2", resp_v2["versionId"])
        self.assertEqual("eslrc", resp_v2["format"])
        self.assertEqual("word", resp_v2["timingPrecision"])

        # Unknown versionId -> MISS
        req_unknown = LookupRequest(1, "Dual Version Fixture", "Synthetic Duo", "Fixture Album", 200000, "1111111111111111111111", version_id="nonexistent")
        resp_unk, code_unk = self.service.lookup(req_unknown)
        self.assertEqual(404, code_unk)
        self.assertEqual("MISS", resp_unk["outcome"])

        # Explicit versionId with mismatched recording -> MISMATCH
        req_mismatch = LookupRequest(1, "Wrong Title", "Synthetic Duo", "Fixture Album", 200000, "1111111111111111111111", version_id="synth-track2-word-v2")
        resp_mm, code_mm = self.service.lookup(req_mismatch)
        self.assertEqual(200, code_mm)
        self.assertEqual("MISMATCH", resp_mm["outcome"])

    def test_version_ids_remain_stable_across_reindex(self) -> None:
        self.provider.reindex(strict=True)
        entry = self.provider.get_version("synth-track1-lrc-v1")
        self.assertIsNotNone(entry)
        self.assertEqual("synth-track1-lrc-v1", entry.version_id)


if __name__ == "__main__":
    unittest.main()
