import asyncio
import threading

import pytest

from aztarna import main
from aztarna.sources import satellites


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


def test_check_exception_keeps_task_alive_and_recovers(monkeypatch, heartbeat):
    scheduler, _ = heartbeat

    async def run():
        calls = []

        def refresh(path):
            calls.append(scheduler.consecutive_failures)
            if len(calls) < 3:
                raise RuntimeError("propagation broke")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("updated TLE")

        monkeypatch.setattr(main, "refresh_tle", refresh)
        monkeypatch.setattr(main, "RETRY_S", 0)
        before = asyncio.all_tasks()
        async with main.lifespan(main.app):
            background = asyncio.all_tasks() - before
            for _ in range(200):  # checks run in a worker thread: wait for the successful one
                if scheduler.last_completed_at is not None:
                    break
                await asyncio.sleep(0.01)
            # Two failed checks, but the task kept going and the third one succeeded.
            assert calls[:3] == [0, 1, 2]
            assert scheduler.last_completed_at is not None
            assert scheduler.consecutive_failures == 0
            assert scheduler.last_error is None
            assert main.health()["status"] == "ok"
        assert all(task.cancelled() for task in background)

    asyncio.run(run())
