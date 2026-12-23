from pathlib import Path
import sys
import unittest
from dataclasses import replace
from http.client import HTTPConnection
import json
import tempfile
import threading
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.config import BackendConfig
from plus_lyrics.auth import CredentialStore
from plus_lyrics.cli import main
from plus_lyrics.probe import ready
from plus_lyrics.server import create_server

BACKEND_ROOT = Path(__file__).resolve().parents[1]


class DeploymentReadinessTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.cfg = BackendConfig(db_path=Path(tmp.name) / "data.db", port=0,
                                 library_dir=BACKEND_ROOT / "examples/library",
                                 base_path="/plus/", auth_mode="managed")

    def test_managed_cli_blocks_missing_expired_and_revoked_keys(self):
        store = CredentialStore(self.cfg.db_path, clock=lambda: 10)
        with patch.object(BackendConfig, "from_env", return_value=self.cfg), patch("plus_lyrics.cli.create_server") as bind:
            with self.assertRaisesRegex(ValueError, "active credential"):
                main(["serve"])
            store.create(ttl_seconds=1)
            rec, _ = store.create()
            store.revoke(rec.cred_id)
            with self.assertRaisesRegex(ValueError, "active credential"):
                main(["serve"])
            bind.assert_not_called()

    def test_probe_requires_real_managed_challenge_and_active_key(self):
        store = CredentialStore(self.cfg.db_path)
        rec, token = store.create()
        with create_server(self.cfg) as server:
            thread = threading.Thread(target=server.serve_forever, args=(0.02,))
            thread.start()
            try:
                cfg = replace(self.cfg, port=server.server_port)
                self.assertTrue(ready(cfg))
                client = HTTPConnection("127.0.0.1", cfg.port, timeout=2)
                try:
                    client.request("GET", "/plus/v1/health", headers={"Authorization": "Bearer " + token})
                    with client.getresponse() as response:
                        self.assertEqual(200, response.status)
                        self.assertEqual("ok", json.load(response)["status"])
                finally:
                    client.close()
                store.revoke(rec.cred_id)
                self.assertFalse(ready(cfg))
            finally:
                server.shutdown()
                thread.join()

    def test_cli_rejects_database_in_library_before_bootstrap(self):
        cfg = replace(self.cfg, library_dir=self.cfg.db_path.parent)
        with patch.object(BackendConfig, "from_env", return_value=cfg), self.assertRaises(ValueError):
            main(["auth", "create"])
        self.assertFalse(cfg.db_path.exists())

    def test_unsafe_base_paths(self):
        for path in ("/../secret", "/foo//bar", "/x?key", "/a%2fb", "/a#b"):
            with self.assertRaises(ValueError):
                _ = replace(self.cfg, base_path=path).normalized_base_path

    def test_dockerfile_enforces_non_root_and_healthcheck(self) -> None:
        df = (BACKEND_ROOT / "Dockerfile").read_text(encoding="utf-8")
        df = "\n".join(line.partition("#")[0].strip() for line in df.splitlines())
        self.assertEqual(["USER appuser"], [line for line in df.splitlines() if line.startswith("USER ")])
        self.assertIn('CMD ["python", "-m", "plus_lyrics.probe"]', df)
        self.assertIn("HEALTHCHECK", df)
        self.assertIn("PYTHONPATH=/app/src", df)
        self.assertNotIn("PLK_", df.upper())

    def test_compose_binds_loopback_and_mounts_library_readonly(self) -> None:
        comp = (BACKEND_ROOT / "compose.yaml").read_text(encoding="utf-8")
        comp = "\n".join(line.partition("#")[0].strip() for line in comp.splitlines())
        self.assertEqual(['- "127.0.0.1:8787:8787"'], [line for line in comp.splitlines() if ":8787" in line])
        self.assertNotIn("container_name:", comp)
        self.assertIn("read_only: true", comp)
        self.assertIn("pids_limit:", comp)
        self.assertIn("cpus:", comp)
        self.assertIn(":/library:ro", comp)
        self.assertIn(":/data", comp)
        self.assertIn("no-new-privileges:true", comp)
        self.assertIn("mem_limit:", comp)

    def test_caddyfile_example_does_not_use_self_signed_internal_tls(self) -> None:
        caddy = (BACKEND_ROOT / "Caddyfile.example").read_text(encoding="utf-8")
        caddy = "\n".join(line.split("#")[0].strip() for line in caddy.splitlines())
        self.assertEqual(["respond", "403", "}"], caddy.split("https://lyrics.example.invalid {")[1].split())
        self.assertEqual(2, caddy.count("import lyrics_backend"))
        for rule in ("path /v1/health", "path /v1/lyrics/lookup", "max_size 16384", "response_header_timeout 4s"):
            self.assertIn(rule, caddy)
        self.assertIn("reverse_proxy 127.0.0.1:8787", caddy)
        self.assertIn("header_up -Cookie", caddy)
        self.assertNotIn("tls internal", caddy)

    def test_config_rejects_anonymous_non_loopback_and_invalid_legacy_auth(self) -> None:
        cfg_public_anon = BackendConfig(host="0.0.0.0", auth_mode="anonymous")
        with self.assertRaises(ValueError):
            _ = cfg_public_anon.access_mode

        cfg_bad_legacy = BackendConfig(host="127.0.0.1", auth_enabled=True, auth_token="")
        with self.assertRaises(ValueError):
            _ = cfg_bad_legacy.access_mode


if __name__ == "__main__":
    unittest.main()
