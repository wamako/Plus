"""Private stdin/stdout test bridge. No credentials on the command line or disk."""
from pathlib import Path
import sys
import json
from urllib.parse import urlsplit
import tempfile
import threading

from plus_lyrics.config import BackendConfig
from plus_lyrics.server import create_server


def synthetic_transport(url, timeout):
    path = urlsplit(url).path
    if path not in {"/api/get", "/api/get/71"}:
        return 404, b""
    return 200, json.dumps(dict(id=71, trackName="Synthetic Horizon", artistName="Unit Test Ensemble",
                                albumName="Synthetic Collection", duration=180, instrumental=False,
                                syncedLyrics="[00:01.00]Synthetic version")).encode()


def main():
    with tempfile.TemporaryDirectory() as directory:
        compare = "--compare" in sys.argv
        dataset = Path(directory) / "amll"
        if compare:
            dataset.mkdir()
            (dataset / "sample.ttml").write_text("""<tt xmlns="http://www.w3.org/ns/ttml" xmlns:a="urn:synthetic">
<head><metadata>
<a:meta key="musicName" value="Synthetic Horizon"/>
<a:meta key="artists" value="Unit Test Ensemble"/>
<a:meta key="album" value="Synthetic Collection"/>
<a:meta key="spotifyId" value="0123456789abcdefABCDEF"/>
<a:meta key="duration" value="180000"/>
</metadata></head>
<body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Test</span></p></div></body>
</tt>""", encoding="utf8")
        config = BackendConfig(port=0, db_path=Path(directory) / "test.sqlite3",
                               auth_mode="managed", rate_limit_rpm=5 if compare else 3,
                               lrclib_enabled=compare, amll_enabled=compare, amll_dir=dataset)
        with create_server(config) as server:
            server.service.orchestrator.registry.get("lrclib").transport = synthetic_transport
            record, token = server.cred_store.create()
            thread = threading.Thread(target=server.serve_forever, args=(0.05,))
            thread.start()
            try:
                print(f"http://127.0.0.1:{server.server_port}/", flush=True)
                print(token, flush=True)
                for command in sys.stdin:
                    if command.strip() == "rotate":
                        record, token = server.cred_store.rotate(record.cred_id)
                        print(token, flush=True)
                    elif command.strip() == "revoke":
                        print(server.cred_store.revoke(record.cred_id), flush=True)
                    else:
                        break
            finally:
                server.shutdown()
                thread.join()


if __name__ == "__main__":
    from offline_guard import install
    violations = install()
    main()
    if violations:
        sys.exit("Network policy violated")
