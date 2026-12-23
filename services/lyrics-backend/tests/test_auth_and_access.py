from http.client import HTTPConnection
import json
from pathlib import Path
import sys
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import Mock, patch
import io
from contextlib import redirect_stdout, redirect_stderr

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.auth import CredentialStore
from plus_lyrics.cli import main
from plus_lyrics.security import RateLimiter, extract_bearer_token
from plus_lyrics.config import BackendConfig
from plus_lyrics.server import create_server

EXAMPLES_DIR = Path(__file__).resolve().parents[1] / "examples" / "library"


class AuthAndAccessTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmp.name) / "auth_test.sqlite3"
        self.now = [1_000_000.0]
        self.store = CredentialStore(self.db_path, clock=lambda: self.now[0])

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_credential_lifecycle_create_list_verify_rotate_revoke_expire(self) -> None:
        rec1, tok1 = self.store.create(label="pixel-phone", ttl_seconds=3600)
        self.assertTrue(tok1.startswith(f"plk_{rec1.cred_id}_"))
        self.assertTrue(self.store.verify(tok1).ok)

        # Listing never exposes secret or verifier
        listed = [r.to_public_dict(self.now[0]) for r in self.store.list_all()]
        self.assertEqual(1, len(listed))
        self.assertEqual(rec1.cred_id, listed[0]["credId"])
        self.assertTrue(listed[0]["active"])
        self.assertNotIn(tok1, json.dumps(listed))

        # Rotate revokes old token and issues new active token
        rotated = self.store.rotate(rec1.cred_id, ttl_seconds=3600)
        self.assertIsNotNone(rotated)
        rec2, tok2 = rotated
        self.assertNotEqual(rec1.cred_id, rec2.cred_id)
        self.assertFalse(self.store.verify(tok1).ok)
        self.assertEqual("revoked", self.store.verify(tok1).reason)
        self.assertTrue(self.store.verify(tok2).ok)

        # Expiration
        self.now[0] += 3601.0
        exp = self.store.verify(tok2)
        self.assertFalse(exp.ok)
        self.assertEqual("expired", exp.reason)

        # Revoke
        rec3, tok3 = self.store.create(label="tablet")
        self.assertTrue(self.store.revoke(rec3.cred_id))
        self.assertFalse(self.store.verify(tok3).ok)

    def test_cli_issuance_listing_rotation_revocation(self):
        def execute(*args):
            out = io.StringIO()
            with redirect_stdout(out):
                self.assertEqual(0, main(["auth", *args]))
            return json.loads(out.getvalue())

        with patch.dict("os.environ", {"PLUS_LYRICS_DB_PATH": str(self.db_path)}, clear=True):
            first = execute("create", "--label", "synthetic", "--ttl-days", "1")
            public = execute("list")
            self.assertEqual({"credId", "label", "createdAt", "expiresAt", "revokedAt", "active"}, set(public[0]))
            self.assertNotIn(first["token"], str(public))
            rotated = execute("rotate", first["credId"])
            self.assertFalse(self.store.verify(first["token"]).ok)
            self.assertTrue(self.store.verify(rotated["token"]).ok)
            self.assertTrue(execute("revoke", rotated["credId"])["revoked"])
            with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                main(["auth", "create", "--ttl-days", "0"])

    def test_modes_are_exclusive_and_fail_closed(self):
        for options in (dict(auth_mode="manage"), dict(auth_mode=""), dict(auth_enabled=True),
                        dict(auth_mode="managed", auth_token="legacy"), dict(host="0.0.0.0"),
                        dict(auth_enabled=True, auth_token="legacy", auth_mode="anonymous")):
            with self.assertRaises(ValueError):
                create_server(BackendConfig(db_path=self.db_path, **options))
        with patch.dict("os.environ", {"PLUS_LYRICS_AUTH_ENABLED": "typo"}, clear=True):
            with self.assertRaises(ValueError):
                BackendConfig.from_env()
        self.assertEqual("legacy", BackendConfig(auth_enabled=True, auth_token="test").access_mode)

    def test_rotation_rollback_persistence_and_concurrent_rotation(self):
        rec, token = self.store.create(ttl_seconds=30)
        self.assertNotIn(token.split("_", 2)[2].encode(), self.db_path.read_bytes())
        other = CredentialStore(self.db_path, clock=lambda: self.now[0])
        with patch.object(self.store, "_issue", side_effect=RuntimeError):
            with self.assertRaises(RuntimeError):
                self.store.rotate(rec.cred_id)
        self.assertTrue(other.verify(token).ok)
        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(other.rotate, [rec.cred_id, rec.cred_id]))
        issued = [result for result in results if result]
        self.assertEqual(1, len(issued))
        self.assertFalse(self.store.verify(token).ok)
        self.now[0] += 31
        self.assertFalse(self.store.verify(issued[0][1]).ok)
        self.assertIsNone(other.rotate(issued[0][0].cred_id))

    def test_duplicate_oversize_and_invalid_headers(self):
        for values in ([], ["Bearer a", "Bearer b"], ["Bearer " + "x"*513],
                       ["Bearer token, Bearer another"], ["Bearer a b"], ["Bearer a\tb"]):
            self.assertIsNone(extract_bearer_token(values))

    def test_duplicate_auth_flushes_denial_before_transport_shutdown(self):
        server = create_server(BackendConfig(port=0, library_dir=EXAMPLES_DIR,
                               db_path=self.db_path, auth_mode="managed"))
        self.addCleanup(server.server_close)
        request = Mock()
        headers = (b"POST /v1/lyrics/lookup HTTP/1.1\r\nHost: localhost\r\n"
                   b"Authorization: Bearer a\r\nAuthorization: Bearer b\r\nContent-Length: 100\r\n\r\n")
        stream = io.BytesIO(headers)
        stream.read = Mock(side_effect=AssertionError("Unexpected body read"))
        request.makefile.return_value = stream
        response = bytearray()
        request.sendall.side_effect = response.extend

        def drain(size):
            self.assertTrue(response.startswith(b"HTTP/1.1 401 "))
            self.assertIn(b"Connection: close", response)
            self.assertEqual("DENIED", json.loads(response.split(b"\r\n\r\n", 1)[1])["outcome"])
            request.shutdown.assert_not_called()
            request.settimeout.assert_called_with(0.1)
            return b""

        request.recv.side_effect = drain
        server.finish_request(request, ("127.0.0.1", 1))
        request.recv.assert_called_once_with(16384)
        stream.read.assert_not_called()

    def test_auth_admission_and_denied_connection(self):
        _, token = self.store.create()
        server = create_server(BackendConfig(port=0, library_dir=EXAMPLES_DIR,
                               db_path=self.db_path, auth_mode="managed"))
        self.addCleanup(server.server_close)
        thread = threading.Thread(target=server.serve_forever, args=(0.02,))
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(server.shutdown)
        server.attempt_limiter = RateLimiter(2)
        c = HTTPConnection(*server.server_address, timeout=3)
        self.addCleanup(c.close)
        with patch.object(server.cred_store, "verify", side_effect=AssertionError), patch.object(server.service, "lookup") as lookup:
            c.putrequest("POST", "/v1/lyrics/lookup")
            c.putheader("Authorization", "Bearer " + token)
            c.putheader("Authorization", "Bearer " + token)
            c.putheader("Content-Length", "100")
            c.endheaders()  # Do not send body. Denial must not block waiting for it.
            r = c.getresponse()
            self.assertEqual(401, r.status)
            self.assertTrue(r.will_close)
            self.assertNotIn(token.encode(), r.read())
            for headers, status in (({}, 401), ({"Authorization": "Bearer " + token}, 429)):
                c.request("GET", "/v1/health", headers=headers)
                response = c.getresponse()
                self.assertEqual(status, response.status)
                response.read()
            lookup.assert_not_called()
            server.cred_store.verify.assert_not_called()

    def test_http_auth_protects_all_routes_and_isolates_quotas(self) -> None:
        rec_a, tok_a = self.store.create(label="client-a")
        rec_b, tok_b = self.store.create(label="client-b")

        cfg = BackendConfig(
            host="127.0.0.1",
            port=0,
            library_dir=EXAMPLES_DIR,
            db_path=self.db_path,
            auth_mode="managed",
            rate_limit_rpm=4,
        )
        srv = create_server(cfg, clock=lambda: self.now[0])
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        time.sleep(0.05)
        try:
            def req(method: str, path: str, headers: dict[str, str] | None = None, body: bytes | None = None) -> tuple[int, dict]:
                c = HTTPConnection("127.0.0.1", port, timeout=3)
                try:
                    c.request(method, path, body=body, headers=headers or {})
                    r = c.getresponse()
                    return r.status, json.loads(r.read().decode("utf-8"))
                finally:
                    c.close()

            # Missing auth rejected on health, openapi, and lookup
            for method, path in [("GET", "/v1/health"), ("GET", "/v1/openapi.json"), ("POST", "/v1/lyrics/lookup")]:
                code, body = req(method, path, body=b"{}" if method == "POST" else None)
                self.assertEqual(401, code)
                self.assertEqual("DENIED", body["outcome"])

            # Invalid auth rejected
            code, body = req("GET", "/v1/health", headers={"Authorization": "Bearer plk_invalid_token_value"})
            self.assertEqual(401, code)
            self.assertEqual("DENIED", body["outcome"])

            # Valid auth succeeds on health & lookup
            code, body = req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_a}"})
            self.assertEqual(200, code)
            self.assertEqual("ok", body["status"])

            lookup_body = json.dumps({
                "schemaVersion": 1,
                "spotifyTrackId": "0123456789abcdefABCDEF",
                "title": "Synthetic Horizon",
                "artist": "Unit Test Ensemble",
                "album": "Synthetic Collection",
                "durationMs": 180000,
            }).encode("utf-8")
            code, body = req("POST", "/v1/lyrics/lookup", headers={"Authorization": f"Bearer {tok_a}"}, body=lookup_body)
            self.assertEqual(200, code)
            self.assertEqual("HIT", body["outcome"])

            # Exhaust client A's quota (4 rpm) -> client B still has its own quota!
            req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_a}"})
            req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_a}"})
            code_a, body_a = req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_a}"})
            self.assertEqual(429, code_a)
            self.assertEqual("RATE_LIMITED", body_a["outcome"])

            code_b, body_b = req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_b}"})
            self.assertEqual(200, code_b)
            self.assertEqual("ok", body_b["status"])

            # Revoke client B -> immediately denied
            self.store.revoke(rec_b.cred_id)
            code_rev, body_rev = req("GET", "/v1/health", headers={"Authorization": f"Bearer {tok_b}"})
            self.assertEqual(401, code_rev)
            self.assertEqual("DENIED", body_rev["outcome"])
        finally:
            srv.shutdown()
            srv.server_close()
            t.join(timeout=2)


if __name__ == "__main__":
    unittest.main()
