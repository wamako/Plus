"""Offline unit tests for prepare_api2 archive mirroring, caching, and 429 retry logic."""
import hashlib
import io
import pathlib
import tarfile
import tempfile
import unittest
import urllib.error
from email.message import Message
from unittest.mock import patch

import prepare_api2


def make_tar_gz(root_name="repo-abc", files=None):
    files = files or {"README.md": b"hello\n"}
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tf:
        for rel, content in files.items():
            info = tarfile.TarInfo(f"{root_name}/{rel}")
            info.size = len(content)
            tf.addfile(info, io.BytesIO(content))
    return buf.getvalue()


class FakeResponse:
    def __init__(self, data):
        self._stream = io.BytesIO(data)

    def read(self, n=-1):
        return self._stream.read(n)

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class PrepareApi2ArchiveTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = pathlib.Path(self.tmp.name)

    def test_download_retries_429_respecting_retry_after_and_sets_user_agent(self):
        payload = b"verified-bytes"
        headers = Message()
        headers["Retry-After"] = "3"
        seen_requests = []
        sleeps = []

        def fake_urlopen(req, timeout=90):
            seen_requests.append((req.full_url, req.get_header("User-agent"), timeout))
            if len(seen_requests) == 1:
                raise urllib.error.HTTPError(req.full_url, 429, "Too Many Requests", headers, None)
            return FakeResponse(payload)

        dest = self.root / "out.tar.gz"
        with patch.object(prepare_api2.urllib.request, "urlopen", side_effect=fake_urlopen), \
             patch.object(prepare_api2.time, "sleep", side_effect=sleeps.append):
            prepare_api2.download("https://example.com/archive.tar.gz", dest, retries=2, base_delay=1.0)

        self.assertEqual(dest.read_bytes(), payload)
        self.assertEqual(len(seen_requests), 2)
        self.assertEqual(seen_requests[0][1], "SpotifyPlus-CI/1.0")
        self.assertEqual(sleeps, [3.0])

    def test_download_does_not_retry_non_retryable_404(self):
        attempts = []

        def fake_urlopen(req, timeout=90):
            attempts.append(req.full_url)
            raise urllib.error.HTTPError(req.full_url, 404, "Not Found", Message(), None)

        dest = self.root / "missing.tar.gz"
        with patch.object(prepare_api2.urllib.request, "urlopen", side_effect=fake_urlopen), \
             patch.object(prepare_api2.time, "sleep") as mock_sleep:
            with self.assertRaises(urllib.error.HTTPError):
                prepare_api2.download("https://example.com/missing.tar.gz", dest, retries=3)

        self.assertEqual(len(attempts), 1)
        mock_sleep.assert_not_called()
        self.assertFalse(dest.exists())

    def test_archive_reuses_verified_cache_without_network_calls(self):
        tar_bytes = make_tar_gz("spotify-plus-test", {"src/ok.txt": b"cached!"})
        pinned = {
            ("SpotifyPlus", "deadbeef"): {
                "asset": "spotify-plus-deadbeef.tar.gz",
                "sha256": hashlib.sha256(tar_bytes).hexdigest(),
                "size": len(tar_bytes),
            }
        }
        cache_dir = self.root / "archives"
        cache_dir.mkdir()
        (cache_dir / "spotify-plus-deadbeef.tar.gz").write_bytes(tar_bytes)
        dest = self.root / "extracted"

        with patch.dict(prepare_api2.SOURCE_ARCHIVES, pinned, clear=False), \
             patch.object(prepare_api2, "download", side_effect=AssertionError("Must not download on cache hit")):
            prepare_api2.archive("LeNerd46", "SpotifyPlus", "deadbeef", dest, cache_dir=cache_dir)

        self.assertEqual((dest / "src/ok.txt").read_bytes(), b"cached!")

    def test_archive_prefers_mirror_and_falls_back_to_upstream_on_mirror_failure(self):
        tar_bytes = make_tar_gz("spotify-plus-test", {"src/a.txt": b"ok"})
        pinned = {
            ("SpotifyPlus", "cafebabe"): {
                "asset": "spotify-plus-cafebabe.tar.gz",
                "sha256": hashlib.sha256(tar_bytes).hexdigest(),
                "size": len(tar_bytes),
            }
        }
        cache_dir = self.root / "archives"
        dest = self.root / "out"
        urls_tried = []

        def fake_download(url, path, **kwargs):
            urls_tried.append(url)
            if "github.com/wamako/Plus/releases" in url:
                raise urllib.error.HTTPError(url, 503, "Unavailable", Message(), None)
            pathlib.Path(path).write_bytes(tar_bytes)

        with patch.dict(prepare_api2.SOURCE_ARCHIVES, pinned, clear=False), \
             patch.object(prepare_api2, "download", side_effect=fake_download):
            prepare_api2.archive("LeNerd46", "SpotifyPlus", "cafebabe", dest, cache_dir=cache_dir)

        self.assertEqual(len(urls_tried), 2)
        self.assertIn("github.com/wamako/Plus/releases/download/build-sources-v1/", urls_tried[0])
        self.assertIn("gitlab.com/LeNerd46/spotify-plus/-/archive/cafebabe/", urls_tried[1])
        self.assertEqual((dest / "src/a.txt").read_bytes(), b"ok")
        self.assertTrue((cache_dir / "spotify-plus-cafebabe.tar.gz").is_file())

    def test_archive_rejects_checksum_mismatch_and_does_not_cache_tampered_bytes(self):
        tar_bytes = make_tar_gz("spotify-plus-test", {"src/a.txt": b"tampered"})
        pinned = {
            ("SpotifyPlus", "badcafe"): {
                "asset": "spotify-plus-badcafe.tar.gz",
                "sha256": "0" * 64,
                "size": len(tar_bytes),
            }
        }
        cache_dir = self.root / "archives"
        dest = self.root / "out"

        def fake_download(url, path, **kwargs):
            pathlib.Path(path).write_bytes(tar_bytes)

        with patch.dict(prepare_api2.SOURCE_ARCHIVES, pinned, clear=False), \
             patch.object(prepare_api2, "download", side_effect=fake_download):
            with self.assertRaises(ValueError):
                prepare_api2.archive("LeNerd46", "SpotifyPlus", "badcafe", dest, cache_dir=cache_dir)

        self.assertFalse((cache_dir / "spotify-plus-badcafe.tar.gz").exists())
        self.assertFalse(dest.exists())


if __name__ == "__main__":
    unittest.main()
