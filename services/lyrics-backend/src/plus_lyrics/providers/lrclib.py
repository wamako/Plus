"""LRCLIB backend adapter (disabled by default, strict HTTPS + metadata matching)."""

from __future__ import annotations

from dataclasses import dataclass, field
import ipaddress
import http.client
import ssl
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor
import socket
from typing import Any, Callable
from urllib.parse import urlencode, urlparse
from plus_lyrics.models import parse_strict_json, validate_recording_field, MAX_DURATION_MS
from plus_lyrics.security import RateLimiter

from plus_lyrics.formats import FormatValidationError, validate_lyrics_content
from plus_lyrics.matching import matches_recording
from plus_lyrics.models import LookupRequest, RecordingMetadata
from plus_lyrics.providers.base import ProviderEntry, UpstreamError

MAX_LRCLIB_BYTES = 256 * 1024
USER_AGENT = "PlusLyricsBackend/0.1 (self-hosted lyrics lookup)"


def validate_upstream_https_url(raw_url: str, allow_test_loopback: bool = False) -> str:
    parsed = urlparse(raw_url)
    if parsed.scheme == "https" and parsed.netloc == "lrclib.net" and not parsed.fragment:
        return raw_url
    raise UpstreamError("INVALID")


_POOL = ThreadPoolExecutor(max_workers=4)
_SLOTS = threading.BoundedSemaphore(4)


def _fetch(url: str, timeout: float) -> tuple[int, bytes]:
    # Fixed origin, direct sockets, no environment proxies, redirects, cookies or retries.
    parsed = urlparse(validate_upstream_https_url(url))
    deadline = time.monotonic() + timeout
    answers = socket.getaddrinfo("lrclib.net", 443, type=socket.SOCK_STREAM)
    for *_, addr in answers:
        ip = ipaddress.ip_address(addr[0])
        if not ip.is_global or ip.is_multicast or ip.is_reserved or ip.is_link_local:
            raise UpstreamError("INVALID")
    if not answers or time.monotonic() >= deadline:
        raise TimeoutError()
    family, kind, proto, _, address = answers[0]
    conn = http.client.HTTPSConnection("lrclib.net", timeout=timeout)
    with socket.socket(family, kind, proto) as raw:
        raw.settimeout(max(0.001, deadline - time.monotonic()))
        raw.connect(address)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.load_default_certs()
        with context.wrap_socket(raw, server_hostname="lrclib.net") as tls:
            conn.sock = tls
            try:
                if time.monotonic() >= deadline:
                    raise TimeoutError()
                conn.request("GET", parsed.path + ("?" + parsed.query if parsed.query else ""),
                             headers={"User-Agent": USER_AGENT, "Accept": "application/json", "Connection": "close"})
                with conn.getresponse() as response:
                    if response.getheader("Content-Encoding", "identity") != "identity":
                        raise UpstreamError("UNSUPPORTED")
                    body = bytearray()
                    while not response.isclosed() and len(body) <= MAX_LRCLIB_BYTES:
                        remaining = deadline - time.monotonic()
                        if remaining <= 0:
                            raise TimeoutError()
                        tls.settimeout(remaining)
                        chunk = response.read1(min(16384, MAX_LRCLIB_BYTES + 1 - len(body)))
                        if not chunk:
                            if response.length:
                                raise UpstreamError("TRANSIENT")
                            break
                        body.extend(chunk)
                    if response.length and len(body) <= MAX_LRCLIB_BYTES:
                        raise UpstreamError("TRANSIENT")
                    return response.status, bytes(body)
            finally:
                conn.close()


@dataclass
class LrclibAdapter:
    provider_id: str = "lrclib"
    display_name: str = "LRCLIB"
    enabled: bool = False
    base_url: str = "https://lrclib.net"
    timeout_seconds: float = 2.5
    transport: Callable[[str, float], tuple[int, bytes]] | None = None

    limiter: RateLimiter = field(default_factory=lambda: RateLimiter(30))

    def revision(self) -> str:
        return "lrclib-v1"

    def _http_get(self, path_and_query: str) -> tuple[int, dict[str, Any]]:
        if self.base_url != "https://lrclib.net":
            raise UpstreamError("INVALID")
        full_url = validate_upstream_https_url(self.base_url.rstrip("/") + path_and_query)
        if not self.limiter.allow(self.provider_id) or not _SLOTS.acquire(blocking=False):
            raise UpstreamError("RATE_LIMITED")
        try:
            future = _POOL.submit(self.transport or _fetch, full_url, self.timeout_seconds)
        except Exception:
            _SLOTS.release()
            raise
        future.add_done_callback(lambda _: _SLOTS.release())
        try:
            status, raw = future.result(timeout=self.timeout_seconds)
        except (TimeoutError, OSError, http.client.HTTPException):
            raise UpstreamError("TRANSIENT") from None

        if len(raw) > MAX_LRCLIB_BYTES:
            raise UpstreamError("INVALID", "LRCLIB response exceeded 256 KiB")
        if status == 404:
            return 404, {}
        if status == 429:
            raise UpstreamError("RATE_LIMITED", "LRCLIB rate limited")
        if status in (401, 403):
            raise UpstreamError("DENIED", "LRCLIB access denied")
        if status == 451:
            raise UpstreamError("RESTRICTED")
        if status == 402:
            raise UpstreamError("QUOTA")
        if status >= 500 or status == 408:
            raise UpstreamError("TRANSIENT")
        if status != 200:
            raise UpstreamError("UNSUPPORTED")
        try:
            return 200, parse_strict_json(raw)
        except ValueError:
            raise UpstreamError("INVALID") from None

    def find_candidates(self, req: LookupRequest) -> list[ProviderEntry]:
        if not self.enabled:
            return []
        qs = urlencode({
            "track_name": req.title,
            "artist_name": req.artist,
            "album_name": req.album,
            "duration": max(1, (req.duration_ms + 500) // 1000),
        })
        status, data = self._http_get(f"/api/get?{qs}")
        if status == 404:
            return []
        entry = self._parse_item(data, req)
        return [entry] if entry is not None else []

    def get_version(self, version_id: str) -> ProviderEntry | None:
        if not self.enabled or not version_id.startswith("lrclib:"):
            return None
        raw_id = version_id[len("lrclib:"):]
        if not re.fullmatch("[1-9][0-9]{0,18}", raw_id):
            return None
        status, data = self._http_get(f"/api/get/{raw_id}")
        if status == 404:
            return None
        if str(data.get("id")) != raw_id:
            raise UpstreamError("MISMATCH")
        return self._parse_item(data, None)

    def _parse_item(self, item: dict[str, Any], req: LookupRequest | None) -> ProviderEntry | None:
        lrclib_id = item.get("id")
        if type(lrclib_id) is not int or not 0 < lrclib_id < 10**19 or type(item.get("instrumental")) is not bool:
            raise UpstreamError("INVALID")
        title, artist, album = (validate_recording_field(item.get(k)) for k in ("trackName", "artistName", "albumName"))
        dur_sec = item.get("duration")
        if not all((title, artist, album)) or type(dur_sec) not in (int, float) or not 0.001 <= dur_sec <= MAX_DURATION_MS / 1000:
            raise UpstreamError("INVALID")
        dur_ms = int(round(float(dur_sec) * 1000))
        rec = RecordingMetadata(title=title, artist=artist, album=album, duration_ms=dur_ms)
        if req is not None and not matches_recording(req, rec):
            raise UpstreamError("MISMATCH")
        if item["instrumental"]:
            raise UpstreamError("UNSUPPORTED")

        synced = item.get("syncedLyrics")
        plain = item.get("plainLyrics")
        if any(v is not None and not isinstance(v, str) for v in (synced, plain)):
            raise UpstreamError("INVALID")
        if isinstance(synced, str) and synced.strip():
            fmt, content = "lrc", synced
        elif isinstance(plain, str) and plain.strip():
            fmt, content = "plain", plain
        else:
            raise UpstreamError("INVALID")

        try:
            precision = validate_lyrics_content(fmt, content, dur_ms)
        except FormatValidationError:
            raise UpstreamError("INVALID") from None

        return ProviderEntry(
            provider_id=self.provider_id,
            provider_name=self.display_name,
            version_id=f"lrclib:{lrclib_id}",
            recording=rec,
            format=fmt,
            timing_precision=precision,
            content=content,
            attribution_url="https://lrclib.net",
            cache_ttl_seconds=0,
            content_revision=f"lrclib:{lrclib_id}",
        )
