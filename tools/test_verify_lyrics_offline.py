from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_lyrics_offline as vlo
from rebuild_lyrics_offline import differences


class VerifyLyricsOfflineTests(unittest.TestCase):
    def environment(self, root):
        platform = root / "scratch/android-sdk/platforms/android-35"
        platform.mkdir(parents=True)
        (platform / "android.jar").touch()
        props = root / "gradle/wrapper/gradle-wrapper.properties"
        props.parent.mkdir(parents=True)
        props.write_text("distributionUrl=/gradle-1.0-bin.zip")
        bundle = root / ".api2-cache/runtime-inputs/runtime-inputs.zip"
        bundle.parent.mkdir(parents=True)
        bundle.touch()
        fake = patch.object(vlo, "gradle_path", return_value="cached-gradle")
        fake.start()
        self.addCleanup(fake.stop)

    def test_missing_required_and_optional_tool(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.environment(root)
            res_missing = vlo.check_environment(root, which_fn=lambda name: None if name == "node" else "/usr/bin/python")
            self.assertEqual("failed", res_missing.status)

            res_no_docker = vlo.check_environment(root, which_fn=lambda name: None if name == "docker" else f"/usr/bin/{name}")
            self.assertEqual("passed", res_no_docker.status)
            self.assertFalse(res_no_docker.details["docker"])

    def test_subprocess_failure_and_timeout(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fail_res = vlo.run_backend_checks(root, runner=lambda *a: (1, "", "boom"))
            self.assertEqual("failed", fail_res.status)

            def _timeout(*a):
                raise subprocess.TimeoutExpired("cmd", 1)

            to_res = vlo.run_backend_checks(root, runner=_timeout)
            self.assertEqual("failed", to_res.status)
            self.assertEqual(124, to_res.exit_code)

    def test_missing_results_and_zero_tests(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.environment(root)
            stale = root / "app/build/test-results/testDebugUnitTest"
            stale.mkdir(parents=True)
            (stale / "TEST-stale.xml").write_text('<testsuite tests="163"/>')
            res = vlo.run_android_checks(root, runner=lambda *a: (0, "", ""))
            self.assertEqual("failed", res.status)
            self.assertIn("Missing JUnit XML", res.summary)

    def test_bridge_cases_mandatory(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            for name in vlo.SUITES:
                cases = vlo.BRIDGE if name.endswith("CredentialStoreTest") else {"sample"}
                suite = ET.Element("testsuite", name=name, tests=str(len(cases)), failures="0", errors="0", skipped="0")
                for method in cases:
                    ET.SubElement(suite, "testcase", classname=name, name=method)
                path = folder / ("TEST-" + name + ".xml")
                ET.ElementTree(suite).write(path)
                if len(cases) == 2:
                    bridge = path
            self.assertEqual("passed", vlo.verify_junit(folder).status)
            xml = ET.parse(bridge)
            case = xml.find("testcase")
            ET.SubElement(case, "skipped")
            xml.write(bridge)
            self.assertEqual("failed", vlo.verify_junit(folder).status)
            case.remove(case.find("skipped"))
            case.set("name", "unrelated")
            xml.write(bridge)
            self.assertEqual("failed", vlo.verify_junit(folder).status)

    def test_zero_and_skipped_reports(self):
        for report in ("", "Ran 0 tests in 0.01s\nOK", "Ran 1 test in 1s\nOK (skipped=1)"):
            result = vlo.run_backend_checks(Path.cwd(), runner=lambda *args: (0, "", report))
            self.assertEqual("failed", result.status)
        result = vlo.run_extension_checks(Path.cwd(), runner=lambda *args: (0, "# tests 2\n# pass 1\n# skipped 1", ""),
                                          which_fn=lambda _: "node")
        self.assertEqual("failed", result.status)

    def test_nonzero_exit_and_sanitized_report(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(vlo, "run_backend_checks",
                return_value=vlo.failure("backend", "failure")):
            report = Path(tmp) / "result.json"
            with patch("builtins.print"):
                self.assertEqual(1, vlo.main(["--backend", "--json-out", str(report)]))
            self.assertFalse(vlo.json.loads(report.read_text())["ok"])

    def test_reproducibility_hash_comparison(self):
        with self.assertRaises(ValueError):
            differences({}, {})
        expected = {"bundle": "abc", "manifest": "xyz"}
        self.assertEqual([], differences(expected, expected))
        self.assertEqual(["bundle", "extra", "manifest"], differences(expected, {"bundle": "def", "extra": "xyz"}))

    def test_guard_records_swallowed_network_attempts(self):
        tests = Path(__file__).resolve().parents[1] / "services/lyrics-backend/tests"
        # Emit Python audit events directly, with no actual socket or DNS request.
        script = """
import sys, offline_guard
blocked = offline_guard.install()
for event, args in [("socket.getaddrinfo", ("example.invalid", 443)),
                    ("socket.connect", (None, ("192.0.2.1", 443)))]:
    try:
        sys.audit(event, *args)
    except PermissionError:
        pass
sys.exit(0 if len(blocked) == 2 else 1)
"""
        subprocess.run([sys.executable, "-c", script], cwd=tests, timeout=10, check=True)


if __name__ == "__main__":
    unittest.main()
