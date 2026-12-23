import json
from pathlib import Path
import sys
import tempfile
import threading
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.cache import BackendCache
from plus_lyrics.config import BackendConfig
from plus_lyrics.models import LookupRequest
from plus_lyrics.orchestrator import ProviderOrchestrator
from plus_lyrics.providers.amll import AmllTtmlAdapter
from plus_lyrics.providers.local import LocalLibraryProvider
from plus_lyrics.providers.lrclib import LrclibAdapter, UpstreamError, validate_upstream_https_url
from plus_lyrics.providers.registry import ProviderConfigError, ProviderRegistry
from plus_lyrics.service import LyricsLookupService
from plus_lyrics.server import create_server

EXAMPLES_DIR = Path(__file__).resolve().parents[1] / "examples" / "library"


class OrchestrationAndAdapterTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.db = self.root / "orch.sqlite3"
        self.cfg = BackendConfig(library_dir=EXAMPLES_DIR, db_path=self.db)
        self.local = LocalLibraryProvider(EXAMPLES_DIR, self.db, self.cfg.provider_name)
        self.local.reindex(strict=True)
        self.cache = BackendCache(self.db, enabled=True)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def remote(self, transport):
        self.req = LookupRequest(1, "Unit", "Artist", "Album", 180000, "A"*22, "es")
        server = create_server(replace(self.cfg, port=0, lrclib_enabled=True))
        self.addCleanup(server.server_close)
        adapter = server.service.orchestrator.registry.get("lrclib")
        adapter.transport = transport
        return server.service

    def item(self, **fields):
        item = dict(id=91, trackName="Unit", artistName="Artist", albumName="Album",
                    duration=180, instrumental=False, syncedLyrics="[00:01.00]Synthetic")
        item.update(fields)
        return 200, json.dumps(item).encode()

    def test_production_registry_and_private_lookup(self):
        with patch.dict("os.environ", {"PLUS_LYRICS_LRCLIB_ENABLED":"true",
                                      "PLUS_LYRICS_PROVIDER_PRIORITY":"amll_ttml,local_library,lrclib"}, clear=True):
            cfg = BackendConfig.from_env()
            self.assertTrue(cfg.lrclib_enabled)
            self.assertEqual("lrclib", cfg.provider_priority[-1])
        with patch.dict("os.environ", {"PLUS_LYRICS_AMLL_ENABLED":"typo"}, clear=True):
            with self.assertRaises(ValueError):
                BackendConfig.from_env()
        with self.assertRaises(ProviderConfigError):
            create_server(replace(self.cfg, port=0, provider_priority=("local_library",)))
        calls = []
        def transport(url, timeout):
            calls.append(url)
            return self.item()
        service = self.remote(transport)
        with patch("socket.getaddrinfo", side_effect=AssertionError):
            for _ in range(2):
                result = service.lookup(self.req)[0]
                self.assertEqual("lrclib:91", result["versionId"])
                self.assertEqual("line", result["timingPrecision"])
                self.assertNotIn("cacheTtlSeconds", result)
        self.assertEqual(2, len(calls))
        self.assertEqual({"track_name", "artist_name", "album_name", "duration"}, set(parse_qs(urlsplit(calls[0]).query)))
        self.assertNotIn(self.req.spotify_track_id, calls[0])
        self.assertEqual(0, service.cache.stats().entries)
        self.assertEqual("MISMATCH", service.lookup(replace(self.req, version_id="lrclib:92"))[0]["outcome"])
        self.assertEqual("MISS", service.lookup(replace(self.req, version_id="amll:missing"))[0]["outcome"])
        self.assertEqual(3, len(calls))

    def test_invalid_and_mismatched_results_are_never_negative_cached(self):
        cases = [
            ((200, b'{"id":1,"id":2}'), "INVALID"), ((200, b"[]"), "INVALID"),
            ((200, b" " * 262145), "INVALID"), (self.item(duration=True), "INVALID"),
            (self.item(trackName="Unit (Live)"), "MISMATCH"), (self.item(duration=182.001), "MISMATCH"),
            (self.item(albumName=None), "INVALID"), (self.item(syncedLyrics="[99:00.00]Bad"), "INVALID"),
            (self.item(instrumental=True), "UNSUPPORTED"), ((302,b""), "UNSUPPORTED"),
            ((401,b""), "DENIED"), ((451,b""), "RESTRICTED"), ((402,b""), "QUOTA"),
            ((503,b""), "TRANSIENT"), ((404,b""), "MISS"), ((429,b""), "RATE_LIMITED")]
        service = self.remote(lambda *_: reply)
        for reply, expected in cases:
            self.assertEqual(expected, service.lookup(self.req)[0]["outcome"])
        self.assertEqual(0, service.cache.stats().entries)
        self.assertEqual("RATE_LIMITED", service.lookup(self.req)[0]["outcome"])

    def test_real_singleflight_and_language_isolation(self):
        entered, release, joined = threading.Event(), threading.Event(), threading.Event()
        calls = []
        def transport(url, timeout):
            calls.append(url)
            entered.set()
            release.wait(2)
            return self.item()
        service = self.remote(transport)
        orch = service.orchestrator
        with ThreadPoolExecutor(3) as pool:
            first = pool.submit(service.lookup, self.req)
            self.assertTrue(entered.wait(2))
            event = next(iter(orch._inflight.values())).event
            wait = event.wait
            def observe(timeout):
                joined.set()
                return wait(timeout)
            with patch.object(event, "wait", observe):
                second = pool.submit(service.lookup, self.req)
                self.assertTrue(joined.wait(2))
                release.set()
                self.assertEqual(first.result(), second.result())
        self.assertEqual(1, len(calls))
        self.assertFalse(orch._inflight)
        self.assertEqual("HIT", service.lookup(replace(self.req, translation_language="fr"))[0]["outcome"])
        self.assertEqual(2, len(calls))

    def test_wire_request_is_credential_free_and_bounded(self):
        # Exercise production HTTP framing with an in-memory socket and synthetic peer.
        import io
        from unittest.mock import MagicMock
        from plus_lyrics.providers.lrclib import _fetch
        raw = MagicMock()
        tls = MagicMock()
        tls.makefile.return_value = io.BytesIO(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}")
        answers = [(2, 1, 6, "", ("8.8.8.8", 443))]
        with patch("socket.getaddrinfo", return_value=answers), patch("socket.socket") as sock, patch("ssl.SSLContext") as context:
            sock.return_value.__enter__.return_value = raw
            context.return_value.wrap_socket.return_value.__enter__.return_value = tls
            self.assertEqual((200, b"{}"), _fetch("https://lrclib.net/api/get/91", 2))
            raw.connect.assert_called_once_with(("8.8.8.8", 443))
            context.return_value.wrap_socket.assert_called_once_with(raw, server_hostname="lrclib.net")
            wire = tls.sendall.call_args.args[0]
            self.assertIn(b"GET /api/get/91 HTTP/1.1", wire)
            self.assertIn(b"User-Agent: PlusLyricsBackend", wire)
            self.assertNotIn(b"Authorization", wire)
            self.assertNotIn(b"Cookie", wire)

    def test_fixed_origin_and_mixed_dns_answers(self):
        from plus_lyrics.providers.lrclib import _fetch
        for url in ("https://example.com/", "https://user@lrclib.net/", "https://lrclib.net:80/"):
            with self.assertRaises(UpstreamError):
                validate_upstream_https_url(url)
        answers = [(2, 1, 6, "", (ip, 443)) for ip in ("8.8.8.8", "127.0.0.1")]
        with patch("socket.getaddrinfo", return_value=answers), patch("socket.socket") as sock:
            with self.assertRaises(UpstreamError):
                _fetch("https://lrclib.net/api/get", 1)
            sock.assert_not_called()

    def test_timeout_and_provider_rpm_are_bounded(self):
        from plus_lyrics.security import RateLimiter
        release = threading.Event()
        service = self.remote(lambda *_: (release.wait(2), self.item())[1])
        adapter = service.orchestrator.registry.get("lrclib")
        adapter.timeout_seconds = 0.05
        adapter.limiter = RateLimiter(1)
        try:
            self.assertEqual("TRANSIENT", service.lookup(self.req)[0]["outcome"])
            self.assertEqual("RATE_LIMITED", service.lookup(self.req)[0]["outcome"])
        finally:
            release.set()

    def test_registry_rejects_unknown_and_duplicate_providers(self) -> None:
        with self.assertRaises(ProviderConfigError):
            ProviderRegistry([self.local], priority=["local_library", "unknown_id"])
        with self.assertRaises(ProviderConfigError):
            ProviderRegistry([self.local, self.local])

    def test_lrclib_url_validation_and_disabled_makes_zero_calls(self) -> None:
        with self.assertRaises(UpstreamError):
            validate_upstream_https_url("http://lrclib.net/api/get", allow_test_loopback=False)
        with self.assertRaises(UpstreamError):
            validate_upstream_https_url("https://127.0.0.1/api/get", allow_test_loopback=False)

        calls = [0]

        def transport(url: str, timeout: float) -> tuple[int, bytes]:
            calls[0] += 1
            return 200, b"{}"

        disabled = LrclibAdapter(enabled=False, transport=transport)
        req = LookupRequest(1, "Missing Song", "Artist", "Album", 180000)
        self.assertEqual([], disabled.find_candidates(req))
        self.assertEqual(0, calls[0])

    def test_orchestrator_local_hit_skips_upstream_and_miss_falls_back(self) -> None:
        upstream_calls = [0]

        def transport(url: str, timeout: float) -> tuple[int, bytes]:
            upstream_calls[0] += 1
            payload = {
                "id": 98765,
                "trackName": "Upstream Only Track",
                "artistName": "Upstream Artist",
                "albumName": "Upstream Album",
                "duration": 180.0,
                "instrumental": False,
                "syncedLyrics": "[00:01.00]Synthetic upstream line",
            }
            return 200, json.dumps(payload).encode("utf-8")

        lrclib = LrclibAdapter(enabled=True, transport=transport)
        reg = ProviderRegistry([self.local, lrclib])
        orch = ProviderOrchestrator(reg)
        svc = LyricsLookupService(self.cfg, self.local, self.cache, orchestrator=orch)

        # Local hit -> 0 upstream calls
        local_req = LookupRequest(1, "Synthetic Horizon", "Unit Test Ensemble", "Synthetic Collection", 180000, "0123456789abcdefABCDEF")
        resp1, code1 = svc.lookup(local_req)
        self.assertEqual(200, code1)
        self.assertEqual("HIT", resp1["outcome"])
        self.assertEqual(0, upstream_calls[0])

        # Local miss -> falls back to LRCLIB
        up_req = LookupRequest(1, "Upstream Only Track", "Upstream Artist", "Upstream Album", 180000)
        resp2, code2 = svc.lookup(up_req)
        self.assertEqual(200, code2)
        self.assertEqual("HIT", resp2["outcome"])
        self.assertEqual("lrclib:98765", resp2["versionId"])
        self.assertEqual(1, upstream_calls[0])

    def test_circuit_breaker_and_single_flight_deduplication(self) -> None:
        now = [1000.0]
        calls = [0]

        def failing_transport(url: str, timeout: float) -> tuple[int, bytes]:
            calls[0] += 1
            return 503, b""

        lrclib = LrclibAdapter(enabled=True, transport=failing_transport)
        reg = ProviderRegistry([lrclib])
        orch = ProviderOrchestrator(reg, breaker_threshold=2, breaker_cooldown_seconds=300.0, clock=lambda: now[0])
        req = LookupRequest(1, "Any", "Artist", "Album", 180000)

        # 2 failures trip the breaker
        self.assertEqual("TRANSIENT", orch.lookup(req)[0])
        self.assertEqual("TRANSIENT", orch.lookup(req)[0])
        self.assertEqual(2, calls[0])

        # 3rd call is short-circuited
        self.assertEqual("TRANSIENT", orch.lookup(req)[0])
        self.assertEqual(2, calls[0])
        self.assertTrue(orch.health_summary()["lrclib"]["circuitOpen"])

        # Advance past cooldown -> breaker closes
        now[0] += 301.0
        self.assertFalse(orch.health_summary()["lrclib"]["circuitOpen"])

    def test_amll_ttml_dataset_adapter(self) -> None:
        amll_dir = self.root / "amll"
        amll_dir.mkdir()
        (amll_dir / "song.ttml").write_text(
            """<?xml version="1.0" encoding="UTF-8"?>
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:amll="http://www.example.com/amll">
  <head>
    <metadata>
      <amll:meta key="musicName" value="AMLL Synthetic"/>
      <amll:meta key="artists" value="AMLL Artist"/>
      <amll:meta key="album" value="AMLL Album"/>
      <amll:meta key="spotifyId" value="4444444444444444444444"/>
      <amll:meta key="duration" value="150000"/>
    </metadata>
  </head>
  <body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Word</span></p></div></body>
</tt>""",
            encoding="utf-8",
        )
        amll = AmllTtmlAdapter(dataset_dir=amll_dir, enabled=True)
        req = LookupRequest(1, "AMLL Synthetic", "AMLL Artist", "AMLL Album", 150000, "4444444444444444444444")
        cands = amll.find_candidates(req)
        self.assertEqual(1, len(cands))
        self.assertTrue(cands[0].version_id.startswith("amll:"))
        self.assertEqual("word", cands[0].timing_precision)
        with create_server(replace(self.cfg, port=0, amll_enabled=True, amll_dir=amll_dir)) as server:
            payload = server.service.lookup(req)[0]
            self.assertEqual(cands[0].version_id, payload["versionId"])
            self.assertEqual(payload, server.service.lookup(replace(req, version_id=payload["versionId"]))[0])
            self.assertEqual("MISS", server.service.lookup(replace(req, spotify_track_id="B"*22))[0]["outcome"])
        path = amll_dir / "song.ttml"
        original = path.read_text()
        for bad in (original.replace("150000", ""), original.replace("<head>", "<head><amll:meta key='spotify_id' value='" + "C"*22 + "'/>"),
                    "<!DOCTYPE tt>" + original, original.replace("150000", "9"*5000)):
            path.write_text(bad)
            with self.assertRaises(ValueError):
                amll.reload()
            self.assertEqual(cands, amll.find_candidates(req))


if __name__ == "__main__":
    unittest.main()
