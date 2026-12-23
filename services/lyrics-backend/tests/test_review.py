"""Cross-check the Android fixtures with the actual HTTP service and temporary indexes."""
import json
from pathlib import Path
import shutil
import os
import tempfile
import threading
import unittest
from unittest.mock import patch

from test_health_and_api import _http, EXAMPLES_DIR
from plus_lyrics.config import BackendConfig
from plus_lyrics.formats import FormatValidationError, validate_lyrics_content, validate_auxiliary_lrc
from plus_lyrics.models import LookupRequest, StrictJsonError, parse_strict_json
from plus_lyrics.server import create_server

FIXTURES = Path(__file__).parent / "fixtures" / "contract-fixtures.json"


class Review(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.lib = self.root / "library"
        shutil.copytree(EXAMPLES_DIR, self.lib)
        self.server = create_server(BackendConfig(port=0, db_path=self.root / "test.sqlite3", library_dir=self.lib))
        self.addCleanup(self.server.server_close)
        self.service = self.server.service
        self.provider = self.service.provider
        self.meta = self.lib / "track1.meta.json"
        self.data = json.loads(self.meta.read_text())
        self.request = {k: self.data[k] for k in ("title", "artist", "album", "durationMs", "spotifyTrackId")}
        self.request.update(schemaVersion=1, translationLanguage="es")
        self.req = LookupRequest.from_json(self.request)[0]

    def test_wire_responses_match_android_fixtures(self):
        fixtures = json.loads(FIXTURES.read_text(encoding="utf8"))
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,))
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        url = "http://127.0.0.1:%d/v1/" % self.server.server_port
        self.assertEqual((200, fixtures["health"]["body"]), _http(url+"health"))
        for key in ("lrcHit", "eslrcHit", "ttmlHit", "richsyncHit", "ambiguous", "plainHit", "yrcHit"):
            expected = fixtures[key]["body"]
            recording = expected["candidates"][0]["recording"] if key == "ambiguous" else expected["recording"]
            request = dict(recording, schemaVersion=1)
            if key == "eslrcHit":
                request["versionId"] = expected["versionId"]
            if key == "lrcHit":
                request["translationLanguage"] = "es"
            response = _http(url+"lyrics/lookup", "POST", json.dumps(request).encode(),
                             {"Content-Type": "application/json"})
            self.assertEqual((200, expected), response, key)
        self.assertEqual(405, _http(url+"lyrics/lookup")[0])

    def test_request_validation(self):
        for key in self.request.keys() - {"translationLanguage"}:
            self.assertIsNone(LookupRequest.from_json({k:v for k,v in self.request.items() if k != key})[0])
        for key, value in (("durationMs", True), ("versionId", ""), ("translationLanguage", "fr-CA"),
                           ("album", None), ("title", "A\n"), ("unknown", "x")):
            self.assertIsNone(LookupRequest.from_json({**self.request, key:value})[0])
        for raw in (b'{"x":NaN}', b'{"x":"\\ud800"}', b'{"x":'+b'['*1500+b']'*1500+b'}'):
            with self.assertRaises(StrictJsonError):
                parse_strict_json(raw)

    def test_revision_covers_auxiliary_deletion_and_negative_cache(self):
        first = self.service.lookup(self.req)[0]
        self.assertIn("translations", first)
        self.assertEqual(first, self.service.lookup(self.req)[0])
        self.assertEqual(1, self.service.cache.stats().hits)
        aux = self.lib / "track1.es.lrc"
        aux.write_text("[00:01]A\n[00:04.5]B")
        self.assertFalse(self.provider.reindex().errors)
        self.assertIn("]B", self.service.lookup(self.req)[0]["translations"][0]["content"])
        aux.unlink()
        self.assertFalse(self.provider.reindex().errors)
        self.assertNotIn("translations", self.service.lookup(self.req)[0])
        self.meta.unlink()
        self.provider.reindex()
        self.assertEqual(404, self.service.lookup(self.req)[1])
        self.meta.write_text(json.dumps(self.data))
        self.provider.reindex()
        self.assertEqual("HIT", self.service.lookup(self.req)[0]["outcome"])

    def test_duplicate_invalid_and_missing_manifests_preserve_index(self):
        copy = self.lib / "dup.meta.json"
        for raw in (self.meta.read_text(), '{"album":null}', "x"*262145):
            copy.write_text(raw)
            self.assertTrue(self.provider.reindex().errors)
            self.assertIsNotNone(self.provider.get_version(self.data["versionId"]))
        copy.unlink()
        self.meta.write_text(json.dumps(dict(self.data, lyricsFile="../outside")))
        self.assertTrue(self.provider.reindex().errors)
        self.provider.library_dir = self.root / "missing"
        self.assertTrue(self.provider.reindex().errors)
        self.assertEqual("HIT", self.service.lookup(self.req)[0]["outcome"])

    def test_symlink_escape(self):
        target = self.root / "outside.lrc"
        target.write_text("[00:00]A")
        filename = "link.lrc"
        try:
            (self.lib / "link.lrc").symlink_to(target)
        except OSError as exc:
            if os.name != "nt" or exc.winerror != 1314:
                raise
            # Junctions exercise the same resolved-root check without symlink privileges.
            import _winapi
            _winapi.CreateJunction(str(self.root), str(self.lib / "junction"))
            filename = "junction/outside.lrc"
        self.meta.write_text(json.dumps(dict(self.data, lyricsFile=filename)))
        self.assertTrue(self.provider.reindex().errors)

    def test_failures_are_sanitized(self):
        with patch.object(self.provider, "find_candidates", side_effect=RuntimeError("sensitive")):
            payload, code = self.service.lookup(self.req)
            self.assertEqual((503, "TRANSIENT"), (code, payload["outcome"]))
            self.assertNotIn("sensitive", str(payload))
        self.assertEqual("HIT", self.service.lookup(self.req)[0]["outcome"])

    def test_cache_byte_limit_and_explicit_zero(self):
        cache = self.service.cache
        cache.max_bytes = 10
        for key in ("a", "b"):
            cache.put(key, "HIT", {"x": 1}, 200)
        self.assertIsNone(cache.get("a"))
        self.assertIsNotNone(cache.get("b"))
        cache.put("c", "HIT", {"x": 1}, 200, ttl_seconds=0)
        self.assertIsNone(cache.get("c"))

    def test_response_schema_matches_contract(self):
        root = EXAMPLES_DIR.parents[1]
        doc = (root.parents[1] / "docs/EXTERNAL_LYRICS_PROVIDER_API.md").read_text(encoding="utf8")
        embedded = json.loads(doc.split("```json")[-1].split("```")[0])
        self.assertEqual(embedded, json.loads((root / "src/plus_lyrics/response.schema.json").read_text()))

    def test_negative_duration_edges(self):
        from dataclasses import replace
        for delta, expected in ((-2000, "HIT"), (-2001, "MISS")):
            req = replace(self.req, duration_ms=self.req.duration_ms + delta)
            self.assertEqual(expected, self.service.lookup(req)[0]["outcome"])

    def test_http_limits_and_private_diagnostics(self):
        from dataclasses import replace
        from plus_lyrics.security import RateLimiter
        self.server.rate_limiter = RateLimiter(1)
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,))
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        url = "http://127.0.0.1:%d/v1/health" % self.server.server_port
        self.server.config = replace(self.server.config, auth_enabled=True, auth_token="test-only")
        with self.assertNoLogs("plus_lyrics.server"):
            self.assertEqual(401, _http(url)[0])
            headers = {"Authorization": "Bearer test-only"}
            self.assertEqual(200, _http(url, headers=headers)[0])
            self.assertEqual(429, _http(url, headers=headers)[0])
        self.assertNotIn("test-only", repr(self.server.config))

    def test_idle_connection_expires_and_releases_capacity(self):
        import socket
        from dataclasses import replace
        self.server.config = replace(self.server.config, request_timeout_seconds=0.25)
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,))
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        with socket.create_connection(self.server.server_address, timeout=3) as conn:
            try:
                self.assertEqual(b"", conn.recv(1))
            except ConnectionResetError:
                pass
        url = "http://127.0.0.1:%d/v1/health" % self.server.server_port
        self.assertEqual(200, _http(url)[0])

    def test_concurrent_lookups_isolate_languages(self):
        from concurrent.futures import ThreadPoolExecutor
        from dataclasses import replace
        with ThreadPoolExecutor(max_workers=4) as pool:
            requests = [replace(self.req, translation_language=lang) for lang in ["en","es"] * 4]
            for req, (response, status) in zip(requests, pool.map(self.service.lookup, requests)):
                self.assertEqual((200, "HIT"), (status, response["outcome"]))
                self.assertEqual(req.translation_language == "es", "translations" in response)

    def test_ttml_id_conflict(self):
        doc = (self.lib / "track3.ttml").read_text()
        doc = doc.replace("<body>", '<head><metadata><meta key="spotifyId" value="' + "A"*22 + '"/></metadata></head><body>')
        with self.assertRaises(FormatValidationError):
            validate_lyrics_content("ttml", doc, 10000, expected_id="B"*22)

    def test_precisions_and_alignment(self):
        self.assertEqual("line", validate_lyrics_content("eslrc", "[00:01]A[00:02]B[00:03]\n[00:04]A", 5000))
        rich = '[{"ts":1.0004,"te":2,"x":"AB","l":[{"c":"A","o":0},{"c":"B","o":0.0004}]}]'
        self.assertEqual("word", validate_lyrics_content("richsync", rich, 2000))
        for invalid in (rich.replace("AB","C"), rich.replace("0.0004","0.00001"),
                        rich.replace("0.0004","0"), rich.replace('"te":2','"te":3')):
            with self.assertRaises(FormatValidationError):
                validate_lyrics_content("richsync", invalid, 2000)
        for fmt, value in (("yrc","[0,1000](0,100,0)"), ("lrc","[00:01]A\n[00:01]B"),
                           ("eslrc","[00:01]A[00:00]B"), ("ttml", (self.lib/"track3.ttml").read_text().replace("02.200","05.000"))):
            with self.assertRaises(FormatValidationError):
                validate_lyrics_content(fmt, value, 10000)
        self.assertFalse(validate_auxiliary_lrc("richsync", rich, "[00:02]B", 3000))
        self.assertFalse(validate_auxiliary_lrc("lrc", "[00:01]A", "[00:01]A\n[00:01]A", 3000))
        self.assertFalse(validate_auxiliary_lrc("plain", "A", "[00:01]B", 3000))
