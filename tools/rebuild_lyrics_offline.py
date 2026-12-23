"""Recreate staged API-2 files from retained inputs, outside the checkout."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

from prepare_api2 import LYRICS_WAVE1, PLAY_NEXT
from verify_api2_assets import validate_api_advertisement, validate_lyrics_sdk

ROOT = Path(__file__).resolve().parents[1]
BUNDLE = "app/api2-assets/api2-extensions/beautiful-lyrics/index.js"


def inventory(root):
    result = {}
    for name in ("app/api2-generated/java", "app/api2-assets", "app/api2-source/app/libnode/bin/arm64-v8a"):
        folder = root / name
        if not folder.is_dir():
            raise ValueError("Missing " + name)
        for file in sorted(folder.rglob("*")):
            if file.is_file():
                with file.open("rb") as stream:
                    result[file.relative_to(root).as_posix()] = hashlib.file_digest(stream, "sha256").hexdigest()
    return result


def stage(root):
    root.mkdir()
    shutil.copy2(ROOT / "build-versions.json", root)
    source = "app/api2-source"
    runtime = source + "/app/src/main/assets/nodejs-src"
    suite = "extensions/local-suite"
    for relative in ("tools", source, suite, ".api2-cache/upstream-updates-c407383",
                     ".api2-cache/lyrics-" + LYRICS_WAVE1, ".api2-cache/spotifyplus-extensions-" + PLAY_NEXT[:10]):
        def ignore(directory, names):
            path = Path(directory)
            skip = {".git", "__pycache__", "node_modules", ".gradle", ".env"}
            if path == ROOT / source / "app/src/main/assets":
                skip.add("nodejs")
            if path == ROOT / runtime:
                skip.add("dist")
            if path == ROOT / suite:
                skip.update(("build", "artifacts"))
            if path == ROOT / source / "app/libnode":
                skip.add("bin")
            return skip
        shutil.copytree(ROOT / relative, root / relative, ignore=ignore)
    for project in (runtime, source + "/scripts/marketplace", source + "/scripts/settings", suite):
        modules = Path(project) / "node_modules"
        shutil.copytree(ROOT / modules, root / modules, ignore=shutil.ignore_patterns("spotifyplus", ".cache"))


def rebuild(root):
    stage(root)
    env = dict(os.environ, npm_config_offline="true", npm_config_audit="false", npm_config_update_notifier="false",
               PYTHONPATH=str(root / "tools"))
    cmd = [sys.executable, "tools/prepare_api2.py", "--offline-rebuild", "--binary-inputs",
           str(ROOT / ".api2-cache/runtime-inputs/runtime-inputs.zip")]
    subprocess.run(cmd, cwd=root, env=env, check=True)
    loader = root / "app/api2-assets/nodejs/loader"
    sdk = (loader / "script-api.js").read_bytes()
    validate_api_advertisement(sdk, (loader / "script-manifest.js").read_bytes())
    validate_lyrics_sdk(sdk, (loader / "host-runtime.js").read_bytes())
    return inventory(root)


def differences(expected, actual):
    if not expected or not actual:
        raise ValueError("Missing inventory")
    return sorted(k for k in set(expected) | set(actual) if expected.get(k) != actual.get(k))


def host_checks(root):
    suite = root / "extensions/local-suite"
    env = dict(os.environ, npm_config_offline="true", npm_config_update_notifier="false")
    env.pop("SPOTIFYPLUS_SDK_SOURCE", None)
    subprocess.run([shutil.which("npm"), "run", "typecheck"], cwd=suite, env=env, check=True)
    scripts = json.loads((suite / "package.json").read_text())["scripts"]
    command = scripts["preflight"].split()
    if command[:2] != ["node", "--test"]:
        raise ValueError("Review changed preflight command")
    run = subprocess.run(["node", "--test", "--test-reporter=tap", *command[2:]],
                         cwd=suite, env=env, stdout=subprocess.PIPE, encoding="utf8", check=True)
    counts = {k: int(v) for k, v in re.findall(r"(?m)^# (\w+) (\d+)\s*$", run.stdout)}
    if not counts.get("tests") or counts.get("pass") != counts["tests"]:
        raise ValueError("Missing or skipped host tests")
    return counts["tests"]


def main():
    if not __debug__:
        raise RuntimeError("Assertions required")
    before = inventory(ROOT)
    with tempfile.TemporaryDirectory(prefix="plus-api2-") as tmp:
        first = rebuild(Path(tmp) / "a")
        second = rebuild(Path(tmp) / "b")
        host = host_checks(Path(tmp) / "b")
    for label, manifest in (("second build", second), ("checkout", before), ("checkout after", inventory(ROOT))):
        changed = differences(first, manifest)
        if changed:
            print(label, "differences", len(changed), changed[:15])
            return 1
    digest = hashlib.sha256(json.dumps(first, sort_keys=True).encode()).hexdigest()
    print(json.dumps(dict(tests=host, files=len(first), tree=digest, lyrics=first[BUNDLE])))
    return 0


if __name__ == "__main__":
    sys.exit(main())
