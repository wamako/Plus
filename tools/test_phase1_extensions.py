"""Run the retained Phase 1 extension-host, Marketplace, and Settings test gates."""
from pathlib import Path
import os
import shutil
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/api2-source"
PACKAGES = (
    SOURCE / "app/src/main/assets/nodejs-src",
    SOURCE / "scripts/marketplace",
    SOURCE / "scripts/settings",
)


def npm_test_command() -> list[str]:
    npm = shutil.which("npm")
    candidates = (
        Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "nodejs/npm.cmd",
        Path(os.environ.get("LOCALAPPDATA", "")) / "Programs/nodejs/npm.cmd",
    )
    if not npm:
        npm = next((str(path) for path in candidates if path.is_file()), None)
    if not npm:
        raise FileNotFoundError("npm was not found; install Node.js LTS and rerun this check.")
    if npm.lower().endswith((".cmd", ".bat")):
        npm_cli = Path(npm).parent / "node_modules/npm/bin/npm-cli.js"
        node_candidates = (
            Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "nodejs/node.exe",
            Path(os.environ.get("LOCALAPPDATA", "")) / "Programs/nodejs/node.exe",
        )
        node = shutil.which("node") or next((str(path) for path in node_candidates if path.is_file()), None)
        if node and npm_cli.is_file():
            return [node, str(npm_cli), "test"]
        return [os.environ.get("ComSpec", "cmd.exe"), "/d", "/c", f'call "{npm}" test']
    return [npm, "test"]


class Phase1ExtensionTests(unittest.TestCase):
    def test_extension_host_marketplace_and_backup_settings(self):
        manifest = SOURCE / "app/src/main/assets/nodejs-src/loader/script-manifest.ts"
        if not manifest.is_file():
            self.skipTest("API-2 source is not prepared; run tools/prepare_api2.py first.")
        self.assertIn("PHASE_1_EXTENSION_MANAGEMENT_PATCH", manifest.read_text(encoding="utf-8"))
        for package in PACKAGES:
            self.assertTrue((package / "package.json").is_file(), f"Missing test package: {package}")
            with self.subTest(package=package.relative_to(SOURCE)):
                result = subprocess.run(
                    npm_test_command(),
                    cwd=package,
                    check=False,
                    text=True,
                    capture_output=True,
                )
                self.assertEqual(
                    result.returncode,
                    0,
                    f"npm test failed for {package.relative_to(SOURCE)}\n"
                    f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )


if __name__ == "__main__":
    unittest.main()
