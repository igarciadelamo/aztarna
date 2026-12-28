import time
from datetime import UTC, datetime, timedelta

import pytest

from aztarna import main, operations, weather
from aztarna.sources import satellites


class FakeClock:
    """Controllable monotonic and wall clock for the TLE heartbeat tests (#34)."""

    def __init__(self) -> None:
        self.elapsed = 0.0

    def monotonic(self) -> float:
        return self.elapsed

    def utc(self) -> datetime:
        return datetime(2026, 12, 1, tzinfo=UTC) + timedelta(seconds=self.elapsed)

    def advance(self, seconds: float) -> None:
        self.elapsed += seconds


@pytest.fixture
def heartbeat(monkeypatch):
    """Install a TleScheduler on a fake clock as `main.tle_scheduler`. Returns (scheduler, clock)."""
    clock = FakeClock()
    scheduler = main.TleScheduler(clock.monotonic, clock.utc)
    monkeypatch.setattr(main, "tle_scheduler", scheduler)
    return scheduler, clock


@pytest.fixture(autouse=True)
def no_network(monkeypatch, tmp_path):
    """Tests never call CelesTrak or Open-Meteo, and never touch backend/data."""

    def offline(*_):
        raise OSError("network disabled in tests")

    monkeypatch.setenv("DATA_DIR", str(tmp_path / "data"))
    monkeypatch.setattr(weather, "fetch", offline)
    monkeypatch.setattr(weather, "_cache", {})
    monkeypatch.setattr(weather, "_budget", {"hour_start": 0.0, "used": 0})
    monkeypatch.setattr(
        satellites, "start_refresh", lambda path, origin="request": satellites.RefreshAttempt()
    )  # never download in tests
    monkeypatch.setattr(
        main, "start_refresh", lambda path, origin="request": satellites.RefreshAttempt()
    )  # no lifespan download in tests
    # The download throttle is process-local: never let one test's clock leak into the next.
    monkeypatch.setattr(satellites, "_last_attempt", 0.0)
    monkeypatch.setattr(satellites, "_last_attempt_origin", None)
    monkeypatch.setattr(satellites, "_in_flight_since", None)
    monkeypatch.setattr(satellites, "_in_flight_future", None)
    # Keep the attempt generation monotonic across tests: resetting it lets a thread left over from
    # a previous test match the new attempt number and clear its in-flight state.
    monkeypatch.setattr(satellites, "_monotonic", time.monotonic)
    operations.reset_process_state()
    main._cached_forecast.cache_clear()
