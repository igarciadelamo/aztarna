"""In-process cache for forecast responses, keyed by rounded coordinates.

A burst of identical requests would otherwise rerun the whole skyfield pipeline. Entries live in
memory only (never on disk or in logs) and are bounded by a TTL and an LRU cap, so cycling
coordinates cannot grow the cache without limit (PRODUCT.md §3).
"""

import threading
import time
from collections import OrderedDict
from datetime import datetime

from aztarna.models import ForecastResponse

TTL_S = 300
MAX_ENTRIES = 128

_lock = threading.Lock()
_cache: OrderedDict[tuple[float, float], tuple[float, ForecastResponse]] = OrderedDict()


def _key(lat: float, lon: float) -> tuple[float, float]:
    # Round again here so an exact coordinate can never become a key, whatever the caller passes.
    return round(lat, 1), round(lon, 1)


def get(lat: float, lon: float) -> ForecastResponse | None:
    key = _key(lat, lon)
    with _lock:
        entry = _cache.get(key)
        if entry is None:
            return None
        stored_at, response = entry
        if time.time() - stored_at >= TTL_S:
            _cache.pop(key, None)
            return None
        _cache.move_to_end(key)  # LRU: a hit makes the entry the most recently used.
        return response


def put(lat: float, lon: float, response: ForecastResponse) -> None:
    key = _key(lat, lon)
    with _lock:
        _cache[key] = (time.time(), response)
        _cache.move_to_end(key)
        while len(_cache) > MAX_ENTRIES:
            _cache.popitem(last=False)


def is_fresh(response: ForecastResponse, now: datetime) -> bool:
    """False when the response expired or an event ended after it was built."""
    return response.valid_until > now and all(
        event.timing.window_end > now for event in response.events
    )


def clear() -> None:
    with _lock:
        _cache.clear()
