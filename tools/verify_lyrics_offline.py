"""Offline verification for the Plus lyrics client, self-hosted service and API-2."""
import argparse
from dataclasses import asdict, dataclass
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import tomllib
import xml.etree.ElementTree as ET


@dataclass
class CheckResult:
    name: str
    status: str
    exit_code: int
    summary: str
    details: dict


def failure(name, message, code=1):
    return CheckResult(name, "failed", code, message, {})


def passed(name, message, **details):
    return CheckResult(name, "passed", 0, message, details)


def _run_cmd(cmd, cwd, env, timeout):
    # Keep secrets and machine paths out of reports. Never reuse live provider settings.
    env = {k: v for k, v in env.items() if not k.upper().startswith(("PLUS_LYRICS_", "SIGNING_"))}
    env.update(PYTHONUTF8="1", npm_config_offline="true", NO_PROXY="*", no_proxy="*")
    with subprocess.Popen(cmd, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          encoding="utf8", errors="replace", start_new_session=os.name != "nt") as proc:
        try:
            out, err = proc.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            if os.name == "nt":
                subprocess.run(["taskkill.exe", "/PID", str(proc.pid), "/T", "/F"], capture_output=True, timeout=15)
            else:
                os.killpg(proc.pid, signal.SIGKILL)
            proc.kill()
            raise
        return proc.returncode, out, err


def sdk_path(root):
    for path in (os.getenv("ANDROID_HOME"), os.getenv("ANDROID_SDK_ROOT"), root / "scratch/android-sdk"):
        if path and (Path(path) / "platforms/android-35/android.jar").is_file():
            return str(Path(path).resolve())


def gradle_path(root):
    # --offline does not prevent the wrapper itself from fetching a distribution.
    props = (root / "gradle/wrapper/gradle-wrapper.properties").read_text()
    version = re.search(r"/gradle-([\d.]+)-bin\.zip", props)[1]
    home = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle"))
    directory = home / "wrapper/dists" / f"gradle-{version}-bin"
    script = "gradle.bat" if os.name == "nt" else "gradle"
    return next(directory.glob(f"*/gradle-{version}/bin/{script}"), None)


def check_environment(repo_root, which_fn=shutil.which):
    available = dict(python=sys.version_info >= (3, 12), node=bool(which_fn("node")),
                     npm=bool(which_fn("npm")), sdk=bool(sdk_path(repo_root)),
                     gradle=bool(gradle_path(repo_root)),
                     bundle=(repo_root / ".api2-cache/runtime-inputs/runtime-inputs.zip").is_file())
    missing = [key for key, found in available.items() if not found]
    if missing:
        return failure("environment", "Missing required tools or inputs: " + ", ".join(missing))
    docker = bool(which_fn("docker"))
    return passed("environment", f"Cached prerequisites present, Docker available={docker}", docker=docker)


def python_tests(name, root, cmd, runner):
    env = dict(os.environ, PYTHONPATH=str(root / "src" if name == "backend" else root))
    try:
        code, out, err = runner([sys.executable, *cmd], root, env, 180)
    except subprocess.TimeoutExpired:
        return failure(name, "Timed out", 124)
    report = err.strip()
    match = re.search(r"(?m)^Ran (\d+) tests? in .*?s\s+OK\Z", report)
    if code or not match or int(match[1]) == 0:
        return failure(name, "Missing, skipped or failing unittest results", code or 1)
    count = int(match[1])
    return passed(name, f"{count} tests passed", tests=count)


def run_backend_checks(repo_root, runner=_run_cmd):
    return python_tests("backend", repo_root / "services/lyrics-backend", ["tests/offline_guard.py"], runner)


def run_tooling_checks(root):
    return python_tests("tooling", root / "tools", ["-m", "unittest", "test_verify_lyrics_offline",
                        "test_api_advertisement", "test_wave3_assets", "-v"], _run_cmd)


SUITES = {"com.lenerd46.spotifyplus." + name for name in (
    "hooks.ExternalLyricsProviderTest", "hooks.ExternalLyricsBackendContractTest",
    "hooks.ExternalLyricsCredentialStoreTest", "api2.StorageBackupHelperTest", "hooks.Phase5LyricsTest",
    "LyricsPhase3SettingsTest", "hooks.TimedLyricsParserTest", "hooks.RichSyncLyricsTest", "hooks.ImportedLyricsTest")}
BRIDGE = {"managedPythonBackendInteroperability", "comparisonKeepsPrimaryAndFetchesExplicitUpstream"}


def verify_junit(folder):
    suites = {}
    for path in folder.glob("TEST-*.xml"):
        suite = ET.parse(path).getroot()
        name = suite.attrib["name"]
        cases = suite.findall("testcase")
        names = {c.attrib["name"] for c in cases}
        if (name in suites or name not in SUITES or not cases or len(names) != len(cases)
                or int(suite.attrib["tests"]) != len(cases)
                or any(int(suite.attrib[k]) for k in ("failures", "errors", "skipped"))
                or any(c.get("classname") != name or c.find("skipped") is not None
                       or c.find("failure") is not None or c.find("error") is not None for c in cases)):
            return failure("android", "Invalid, skipped or failing JVM cases")
        suites[name] = names
    if suites.keys() != SUITES:
        return failure("android", "Missing JUnit XML suites")
    if not BRIDGE <= suites["com.lenerd46.spotifyplus.hooks.ExternalLyricsCredentialStoreTest"]:
        return failure("android", "Missing cross-process cases")
    count = sum(map(len, suites.values()))
    return passed("android", f"{count} JVM tests including both Python bridge cases", tests=count,
                  suites={k: len(v) for k, v in suites.items()})


def run_android_checks(repo_root, runner=_run_cmd):
    sdk = sdk_path(repo_root)
    gradle = gradle_path(repo_root)
    if not sdk or not gradle:
        return failure("android", "Missing SDK or cached Gradle")
    with tempfile.TemporaryDirectory(prefix="plus-junit-") as temp:
        reports = Path(temp) / "results"
        init = Path(temp) / "fresh.gradle"
        init.write_text("""gradle.taskGraph.whenReady { graph ->
    graph.allTasks.findAll { it instanceof Test }.each { task ->
        task.reports.junitXml.outputLocation.set(new File(System.getenv("PLUS_JUNIT_DIR")))
        task.outputs.upToDateWhen { false }
    }
}
""")
        env = dict(os.environ, ANDROID_HOME=sdk, ANDROID_SDK_ROOT=sdk, PLUS_TEST_PYTHON=sys.executable,
                   PLUS_JUNIT_DIR=str(reports))
        cmd = [str(gradle), "--offline", "--no-build-cache", "--no-configuration-cache", "--console=plain",
               "-I", str(init), ":app:testDebugUnitTest"]
        for suite in sorted(SUITES):
            cmd.extend(["--tests", suite])
        code, out, err = runner(cmd, repo_root, env, 300)
        if code:
            return failure("android", "Gradle tests failed", code)
        return verify_junit(reports)


def run_extension_checks(repo_root, runner=_run_cmd, which_fn=shutil.which):
    node = which_fn("node")
    if not node:
        return failure("extension", "Missing Node")
    bundle = "app/api2-assets/api2-extensions/beautiful-lyrics/index.js"
    if runner([node, "--check", bundle], repo_root, os.environ, 60)[0]:
        return failure("extension", "Bundle syntax check failed")
    code, out, err = runner([node, "--test", "--test-reporter=tap", "tools/test_lyrics_sync.mjs"],
                            repo_root, os.environ, 60)
    counts = {k: int(v) for k, v in re.findall(r"(?m)^# (\w+) (\d+)\s*$", out)}
    tests = counts.get("tests", 0)
    if code or not tests or counts.get("pass") != tests or any(counts.get(k, -1) for k in ("fail", "cancelled", "skipped", "todo")):
        return failure("extension", "Missing, skipped or failing Node tests")
    return passed("extension", f"Syntax and {tests} synchronization tests passed", tests=tests)


def run_reproducibility_checks(root):
    code, out, err = _run_cmd([sys.executable, "tools/rebuild_lyrics_offline.py"], root, os.environ, 900)
    if code:
        return failure("reproducibility", "Rebuild or inventory mismatch. Run tools/rebuild_lyrics_offline.py for details", code)
    details = json.loads(out.strip().splitlines()[-1])
    if not details.get("tests") or type(details["files"]) is not int or details["files"] <= 0 or not all(re.fullmatch("[0-9a-f]{64}", details[k]) for k in ("tree", "lyrics")):
        return failure("reproducibility", "Missing build evidence")
    return passed("reproducibility", f"Two clean builds match checkout ({details['files']} files), {details['tests']} host tests, tree {details['tree']}", **details)


def run_contract_checks(root):
    backend = root / "services/lyrics-backend"
    project = tomllib.loads((backend / "pyproject.toml").read_text())
    if ("*.schema.json" not in project["tool"]["setuptools"]["package-data"]["plus_lyrics"]
            or project["project"]["scripts"]["plus-lyrics"] != "plus_lyrics.cli:main"):
        return failure("contracts", "Missing package data or entry point")
    schema = json.loads((backend / "src/plus_lyrics/response.schema.json").read_text())
    doc = (root / "docs/EXTERNAL_LYRICS_PROVIDER_API.md").read_text(encoding="utf8")
    if schema != json.loads(doc.split("```json")[-1].split("```")[0]):
        return failure("contracts", "Response schema drift")
    for file, required in {
            "Dockerfile": ("USER appuser", "PLUS_LYRICS_AUTH_MODE=managed", "HEALTHCHECK", "plus_lyrics.probe"),
            "compose.yaml": ('PLUS_LYRICS_AUTH_MODE: "managed"', "127.0.0.1:8787:8787", "read_only: true", "/library:ro"),
            ".dockerignore": (".env", "*.sqlite3"),
            "Caddyfile.example": ("respond 403", "reverse_proxy 127.0.0.1:8787", "header_up -Cookie"),
    }.items():
        content = "\n".join(line.partition("#")[0] for line in (backend / file).read_text(encoding="utf8").splitlines())
        if not all(item in content for item in required):
            return failure("contracts", "Static configuration changed in " + file)
    return passed("contracts", "Schema parity, package metadata and static container markers")


def main(argv=None):
    groups = dict(environment=check_environment, backend=run_backend_checks, android=run_android_checks,
                  extension=run_extension_checks, tooling=run_tooling_checks, contracts=run_contract_checks,
                  reproducibility=run_reproducibility_checks)
    parser = argparse.ArgumentParser(description=__doc__)
    for group in groups:
        parser.add_argument("--" + group, action="store_true")
    parser.add_argument("--all", action="store_true")
    parser.add_argument("--json-out", type=Path)
    args = parser.parse_args(argv)
    root = Path(__file__).resolve().parents[1]
    selected = [key for key in groups if getattr(args, key)]
    results = []
    for name in (groups if args.all or not selected else selected):
        try:
            result = groups[name](root)
        except subprocess.TimeoutExpired:
            result = failure(name, "Timed out", 124)
        except (OSError, ValueError, KeyError, ET.ParseError, IndexError, TypeError) as exc:
            result = failure(name, "Missing or invalid evidence: " + type(exc).__name__)
        results.append(result)
        print(f"[{result.status.upper()}] {name}: {result.summary}", flush=True)
    ok = all(r.status == "passed" for r in results)
    report = {"ok": ok, "results": [asdict(r) for r in results]}
    if args.json_out:
        with args.json_out.open("x", encoding="utf8") as dest:
            json.dump(report, dest, indent=2)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
