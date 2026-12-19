from datetime import UTC, datetime, timedelta

import pytest

from aztarna import main, weather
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
    monkeypatch.setattr(satellites, "refresh_tle", lambda path: None)
    main._cached_forecast.cache_clear()
