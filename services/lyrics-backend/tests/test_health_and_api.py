from http.client import HTTPConnection
import json
from pathlib import Path
import sys
import tempfile
import threading
import time
from typing import Any
import unittest
from urllib.parse import urlparse

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.config import BackendConfig
from plus_lyrics.server import create_server

EXAMPLES_DIR = Path(__file__).resolve().parents[1] / "examples" / "library"


def _http(url: str, method: str = "GET", body: bytes | None = None, headers: dict[str, str] | None = None) -> tuple[int, dict[str, Any]]:
    parsed = urlparse(url)
    conn = HTTPConnection(parsed.hostname, parsed.port, timeout=3)
    try:
        conn.request(method, parsed.path, body=body, headers=headers or {})
        resp = conn.getresponse()
        return resp.status, json.loads(resp.read().decode("utf-8"))
    finally:
        conn.close()


class HealthAndApiTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.cfg = BackendConfig(
            host="127.0.0.1",
            port=0,
            base_path="/lyrics-proxy",
            library_dir=EXAMPLES_DIR,
            db_path=Path(self.tmp.name) / "test.sqlite3",
            max_request_bytes=4096,
            max_response_bytes=4096,
        )
        self.server = create_server(self.cfg)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        time.sleep(0.05)

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)
        self.tmp.cleanup()

    def _url(self, path: str) -> str:
        return f"http://127.0.0.1:{self.port}/lyrics-proxy{path}"

    def test_health_is_metadata_free_and_supports_base_path(self) -> None:
        code, body = _http(self._url("/v1/health"))
        self.assertEqual(200, code)
        self.assertEqual({"schemaVersion": 1, "status": "ok", "providerName": "Plus Local Lyrics"}, body)

    def test_openapi_endpoint(self) -> None:
        code, body = _http(self._url("/v1/openapi.json"))
        self.assertEqual(200, code)
        self.assertIn("/v1/health", body["paths"])
        self.assertIn("/v1/lyrics/lookup", body["paths"])

    def test_unknown_route_and_outside_base_path(self) -> None:
        code, body = _http(self._url("/v1/unknown"))
        self.assertEqual(404, code)
        self.assertEqual("MISS", body["outcome"])

        code2, _ = _http(f"http://127.0.0.1:{self.port}/v1/health")
        self.assertEqual(404, code2)

    def test_rejects_duplicate_keys_malformed_utf8_and_oversized_request(self) -> None:
        code, body = _http(self._url("/v1/lyrics/lookup"), "POST", b'{"schemaVersion":1,"schemaVersion":2}')
        self.assertEqual(400, code)
        self.assertEqual("INVALID", body["outcome"])

        code, body = _http(self._url("/v1/lyrics/lookup"), "POST", b"\xff\xfe\xfd")
        self.assertEqual(400, code)
        self.assertEqual("INVALID", body["outcome"])

        oversized = b'{"schemaVersion":1,"title":"' + b"a" * 5000 + b'"}'
        code, body = _http(self._url("/v1/lyrics/lookup"), "POST", oversized)
        self.assertEqual(400, code)
        self.assertEqual("INVALID", body["outcome"])

    def test_rejects_unsupported_schema_and_missing_fields(self) -> None:
        code, body = _http(
            self._url("/v1/lyrics/lookup"),
            "POST",
            json.dumps({"schemaVersion": 99, "title": "A", "artist": "B", "album": "C", "durationMs": 1000}).encode(),
        )
        self.assertEqual(200, code)
        self.assertEqual("UNSUPPORTED", body["outcome"])

        code, body = _http(
            self._url("/v1/lyrics/lookup"),
            "POST",
            json.dumps({"schemaVersion": 1, "title": "", "artist": "B", "album": "C", "durationMs": 1000}).encode(),
        )
        self.assertEqual(400, code)
        self.assertEqual("INVALID", body["outcome"])

    def test_oversized_serialized_response_fails_closed(self) -> None:
        # Track 1 with translation + romanization fits in ~1 KB; create a custom big entry > 4096 bytes
        lib_dir = Path(self.tmp.name) / "biglib"
        lib_dir.mkdir()
        (lib_dir / "big.txt").write_text("\n".join(f"Line {i} " + "x" * 100 for i in range(60)), encoding="utf-8")
        (lib_dir / "big.meta.json").write_text(
            json.dumps(
                {
                    "versionId": "big-v1",
                    "title": "Big Track",
                    "artist": "Big Artist",
                    "album": "Big Album",
                    "durationMs": 180000,
                    "format": "plain",
                    "lyricsFile": "big.txt",
                }
            ),
            encoding="utf-8",
        )
        self.server.service.provider.library_dir = lib_dir
        self.server.service.provider.reindex(strict=True)

        code, body = _http(
            self._url("/v1/lyrics/lookup"),
            "POST",
            json.dumps({"schemaVersion": 1, "spotifyTrackId": "A" * 22, "title": "Big Track", "artist": "Big Artist", "album": "Big Album", "durationMs": 180000}).encode(),
        )
        self.assertEqual(200, code)
        self.assertEqual("INVALID", body["outcome"])
        self.assertNotIn("content", body)


if __name__ == "__main__":
    unittest.main()
