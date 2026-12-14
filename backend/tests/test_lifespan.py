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
