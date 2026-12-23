"""Rate limiting, concurrency bounding, and optional auth checks."""

from __future__ import annotations

from collections import OrderedDict, deque
import hmac
import re
import threading
import time
from typing import Callable

MAX_AUTH_HEADER_BYTES = 512


class RateLimiter:
    """Bounded sliding-window rate limiter."""

    def __init__(
        self,
        max_per_minute: int = 120,
        max_buckets: int = 4096,
        clock: Callable[[], float] | None = None,
    ) -> None:
        self.max_per_minute = max(1, max_per_minute)
        self.max_buckets = max(16, max_buckets)
        self.clock = clock or time.monotonic
        self._lock = threading.Lock()
        self._buckets: OrderedDict[str, deque[float]] = OrderedDict()

    def allow(self, client_key: str) -> bool:
        now = self.clock()
        cutoff = now - 60.0
        with self._lock:
            bucket = self._buckets.get(client_key)
            if bucket is None:
                if len(self._buckets) >= self.max_buckets:
                    self._buckets.popitem(last=False)
                bucket = deque()
                self._buckets[client_key] = bucket
            else:
                self._buckets.move_to_end(client_key)
            while bucket and bucket[0] <= cutoff:
                bucket.popleft()
            if len(bucket) >= self.max_per_minute:
                return False
            bucket.append(now)
            return True


def extract_bearer_token(headers: list[str]) -> str | None:
    """Reject missing, duplicate, or oversized Authorization headers."""
    if len(headers) != 1:
        return None
    raw = headers[0]
    if not raw or len(raw.encode("utf-8", errors="ignore")) > MAX_AUTH_HEADER_BYTES:
        return None
    if not raw.startswith("Bearer "):
        return None
    token = raw[7:]
    if len(token) > 448 or not re.fullmatch(r"[A-Za-z0-9._~+/-]+=*", token):
        return None
    return token


def verify_bearer_token(header_value: str | None, expected_token: str) -> bool:
    if not expected_token or not header_value:
        return False
    token = extract_bearer_token([header_value])
    if token is None:
        return False
    return hmac.compare_digest(token.encode("utf-8"), expected_token.encode("utf-8"))
