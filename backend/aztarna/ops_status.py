"""Read-only operational snapshot for `/ops/api/status`.

Everything here observes process-local state and the TLE file. Building the snapshot must never
trigger a download, a forecast or an upstream call, and it must never expose coordinates, IPs,
emails or raw queries.
"""

import os
from datetime import UTC, datetime

from aztarna import operations, weather
from aztarna.sources import SOURCES, satellites


def _forecast_cache() -> dict:
    # Imported lazily: main imports the ops router, so a module-level import would be a cycle.
    from aztarna import main

    info = main._cached_forecast.cache_info()
    return {
        "hits": info.hits,
        "misses": info.misses,
        "maxsize": info.maxsize,
        "currsize": info.currsize,
    }


def _health() -> dict:
    from aztarna import main

    return main.health()


def _tle(now: datetime) -> dict:
    from aztarna import main

    path = satellites.tle_path()
    return {
        "heartbeat": main.tle_scheduler.snapshot(main.TLE_CHECK_GRACE_S),
        "file": {
            "exists": path.exists(),
            "age_hours": satellites.tle_age_hours(),
        },
        "satellites": satellites.tle_epochs(now),
        "max_age_days": satellites.MAX_TLE_AGE.days,
        "stale_after_hours": main.TLE_STALE_HOURS,
        "last_attempt_origin": satellites.last_attempt_origin(),
    }


def snapshot(now: datetime | None = None) -> dict:
    now = now or datetime.now(UTC)
    image_sha = os.environ.get("AZTARNA_IMAGE_SHA", "").strip() or "unknown"
    return {
        "generated_at": now.isoformat(),
        "health": _health(),
        "runtime": operations.runtime.snapshot(image_sha),
        "sources": operations.source_monitor.snapshot(
            tuple(type(source).__name__ for source in SOURCES)
        ),
        "weather": weather.status_snapshot(),
        "forecast_cache": _forecast_cache(),
        "tle": _tle(now),
        "events": operations.events.snapshot(),
    }
