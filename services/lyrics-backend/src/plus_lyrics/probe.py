"""Local managed-container readiness check. No client key required."""
from http.client import HTTPConnection

from plus_lyrics.auth import CredentialStore
from plus_lyrics.config import BackendConfig


def ready(cfg: BackendConfig) -> bool:
    if cfg.access_mode != "managed" or not cfg.db_path.is_file():
        return False
    if not CredentialStore(cfg.db_path).has_active():
        return False
    connection = HTTPConnection("127.0.0.1", cfg.port, timeout=2)
    try:
        connection.request("GET", cfg.normalized_base_path + "/v1/health")
        with connection.getresponse() as response:
            return (response.status == 401
                    and response.getheader("WWW-Authenticate") == 'Bearer realm="lyrics"')
    finally:
        connection.close()


if __name__ == "__main__":
    raise SystemExit(0 if ready(BackendConfig.from_env()) else 1)
