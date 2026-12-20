import asyncio
import threading
import time

import pytest
from fastapi.testclient import TestClient

from aztarna import main
from aztarna.sources import satellites


def wait_until(predicate, timeout: float = 5.0) -> None:
    """Checks run in worker threads, so tests wait on observable state instead of sleeping blindly."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.01)
    raise AssertionError("condition not reached before the timeout")


def test_lifespan_refreshes_tle_without_forecast_requests(monkeypatch):
    async def run():
        loop = asyncio.get_running_loop()
        refreshed = asyncio.Event()
        calls = []
        serving_thread = threading.get_ident()

        def refresh(path):
            calls.append((path, threading.get_ident()))
            if len(calls) == 2:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("updated TLE")
                loop.call_soon_threadsafe(refreshed.set)

        monkeypatch.setattr(main, "refresh_tle", refresh)
        monkeypatch.setattr(main, "RETRY_S", 0)
        before = asyncio.all_tasks()
        async with main.lifespan(main.app):
            # A failed startup download must recover even if nobody asks for a forecast.
            assert main.health()["status"] == "degraded"
            background = asyncio.all_tasks() - before
            await asyncio.wait_for(refreshed.wait(), timeout=2)
            assert main.health()["status"] == "ok"
            assert len(calls) >= 2
            assert all(path == satellites.tle_path() for path, _ in calls)
            assert all(thread != serving_thread for _, thread in calls)
        assert background
        assert all(task.cancelled() for task in background)

    asyncio.run(run())


def test_lifespan_stops_refresh_task_on_exception(monkeypatch):
    async def run():
        monkeypatch.setattr(main, "refresh_tle", lambda path: None)
        before = asyncio.all_tasks()
        with pytest.raises(RuntimeError, match="serving failed"):
            async with main.lifespan(main.app):
                background = asyncio.all_tasks() - before
                raise RuntimeError("serving failed")
        assert background
        assert all(task.cancelled() for task in background)

    asyncio.run(run())


def test_new_task_is_not_overdue_before_its_first_check(heartbeat):
    scheduler, clock = heartbeat
    clock.advance(main.TLE_CHECK_GRACE_S - 1)
    assert not scheduler.is_overdue(main.TLE_CHECK_GRACE_S)
    clock.advance(2)  # startup grace is over and no check ever completed
    assert scheduler.is_overdue(main.TLE_CHECK_GRACE_S)
    scheduler.completed()
    assert not scheduler.is_overdue(main.TLE_CHECK_GRACE_S)


def test_dead_task_degrades_health_with_a_fresh_tle(heartbeat):
    """The failure #34 exists for: the task is gone, the file is still fresh, so nothing else trips."""
    scheduler, clock = heartbeat
    scheduler.completed()  # last check that finished before the task died
    satellites.tle_path().parent.mkdir(parents=True)
    satellites.tle_path().write_text("fresh TLE")

    body = main.health()
    assert body["status"] == "ok"
    assert body["tle_age_hours"] < 1 and body["weather_budget_left"] > 0

    clock.advance(main.TLE_CHECK_GRACE_S - 1)
    assert main.health()["status"] == "ok"
    clock.advance(2)
    assert main.health()["status"] == "degraded"
    assert main.health().keys() == body.keys()  # contract for the uptime monitor and the deploy

    scheduler.completed()  # a check came back: recovery clears it
    assert main.health()["status"] == "ok"


def test_blocked_refresh_degrades_health_over_http(monkeypatch, heartbeat):
    """A hung check must surface through /health, and clearing the hang must clear the alert."""
    scheduler, clock = heartbeat
    unblock = threading.Event()
    calls = []

    def refresh(path):
        calls.append(1)
        if len(calls) == 1:  # startup warm-up succeeds, so only the heartbeat can degrade
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fresh TLE")
            return
        unblock.wait(timeout=10)

    monkeypatch.setattr(main, "refresh_tle", refresh)
    monkeypatch.setattr(main, "RETRY_S", 0.01)
    with TestClient(main.app) as client:
        wait_until(lambda: len(calls) >= 2)  # the scheduled check is hung by now
        body = client.get("/health").json()
        assert body["status"] == "ok"
        assert body["tle_age_hours"] < 1 and body["weather_budget_left"] > 0

        clock.advance(main.TLE_CHECK_GRACE_S + 1)
        assert client.get("/health").json()["status"] == "degraded"

        unblock.set()
        wait_until(lambda: not scheduler.is_overdue(main.TLE_CHECK_GRACE_S))
        assert client.get("/health").json()["status"] == "ok"


def test_persistent_exceptions_degrades_health_without_killing_the_task(monkeypatch, heartbeat):
    """Checks that keep raising cross the grace window, and the task still recovers."""
    scheduler, clock = heartbeat
    satellites.tle_path().parent.mkdir(parents=True)
    satellites.tle_path().write_text("fresh TLE")  # so degradation can only come from the heartbeat
    failing = threading.Event()
    failing.set()
    calls = []

    def refresh(path):
        calls.append(1)
        if failing.is_set():
            raise RuntimeError("propagation broke")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("fresh TLE")

    monkeypatch.setattr(main, "refresh_tle", refresh)
    monkeypatch.setattr(main, "RETRY_S", 0.01)
    with TestClient(main.app) as client:
        wait_until(lambda: scheduler.consecutive_failures >= 2)  # the task keeps retrying
        clock.advance(main.TLE_CHECK_GRACE_S + 1)
        assert client.get("/health").json()["status"] == "degraded"

        failing.clear()
        wait_until(lambda: scheduler.last_completed_at is not None)
        assert scheduler.consecutive_failures == 0
        assert scheduler.last_error is None
        assert client.get("/health").json()["status"] == "ok"
