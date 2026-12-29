import asyncio
import concurrent.futures
import io
import os
import threading
import time
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from aztarna import main
from aztarna.sources import satellites
from aztarna.sources.satellites import start_refresh as real_start_refresh

TLE = "ISS (ZARYA)\n25544 updated orbital data\n"


@pytest.fixture
def hang():
    """Release the simulated download when the test ends, pass or fail."""
    event = threading.Event()
    yield event
    event.set()


def wait_until(predicate, timeout: float = 5.0) -> None:
    """Checks run in worker threads, so tests wait on observable state instead of sleeping blindly."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.01)
    raise AssertionError("condition not reached before the timeout")


def finished() -> concurrent.futures.Future:
    future: concurrent.futures.Future = concurrent.futures.Future()
    future.set_result(None)
    return future


def test_lifespan_refreshes_tle_without_forecast_requests(monkeypatch):
    calls = []

    def start(path, origin="request"):
        calls.append(path)
        if len(calls) >= 2:  # the startup attempt fails, like a broken upstream
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("updated TLE")
        return satellites.RefreshAttempt(future=finished())

    monkeypatch.setattr(main, "start_refresh", start)
    monkeypatch.setattr(main, "RETRY_S", 0.01)
    with TestClient(main.app) as client:
        # A failed startup download must recover even if nobody asks for a forecast.
        wait_until(lambda: client.get("/health").json()["status"] == "ok")
        assert len(calls) >= 2
        assert all(path == satellites.tle_path() for path in calls)


def test_lifespan_stops_refresh_task_on_exception(monkeypatch):
    async def run():
        monkeypatch.setattr(
            main, "start_refresh", lambda path, origin="request": satellites.RefreshAttempt()
        )
        before = asyncio.all_tasks()
        with pytest.raises(RuntimeError, match="serving failed"):
            async with main.lifespan(main.app):
                background = asyncio.all_tasks() - before
                raise RuntimeError("serving failed")
        assert background
        assert all(task.cancelled() for task in background)

    asyncio.run(run())


def test_a_check_reports_to_the_scheduler_it_was_given(monkeypatch):
    """A task winding down must not record into a heartbeat installed after it started."""
    installed = main.TleScheduler()
    monkeypatch.setattr(main, "tle_scheduler", installed)
    own = main.TleScheduler()

    asyncio.run(main._tle_check("scheduled", own))  # start_refresh is stubbed: nothing due

    assert own.last_completed_at is not None
    assert installed.last_completed_at is None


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


def test_blocked_refresh_degrades_health_over_http(monkeypatch, heartbeat, hang):
    """A hung check must surface through /health, and clearing the hang must clear the alert."""
    scheduler, clock = heartbeat
    calls = []

    def start(path, origin="request"):
        future: concurrent.futures.Future = concurrent.futures.Future()
        calls.append(1)
        if len(calls) == 1:  # startup warm-up succeeds, so only the heartbeat can degrade
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fresh TLE")
            future.set_result(None)
            return satellites.RefreshAttempt(future=future)

        def run():  # a download that hangs in its daemon thread
            hang.wait()
            if not future.done():
                future.set_result(None)

        threading.Thread(target=run, daemon=True).start()
        return satellites.RefreshAttempt(future=future)

    monkeypatch.setattr(main, "start_refresh", start)
    monkeypatch.setattr(main, "RETRY_S", 0.01)
    with TestClient(main.app) as client:
        wait_until(lambda: len(calls) >= 2)  # the scheduled check is hung by now
        body = client.get("/health").json()
        assert body["status"] == "ok"
        assert body["tle_age_hours"] < 1 and body["weather_budget_left"] > 0

        clock.advance(main.TLE_CHECK_GRACE_S + 1)
        assert client.get("/health").json()["status"] == "degraded"

        hang.set()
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

    def start(path, origin="request"):
        calls.append(1)
        future: concurrent.futures.Future = concurrent.futures.Future()
        if failing.is_set():
            future.set_exception(RuntimeError("propagation broke"))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fresh TLE")
            future.set_result(None)
        return satellites.RefreshAttempt(future=future)

    monkeypatch.setattr(main, "start_refresh", start)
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


def test_in_flight_attempt_is_awaited_not_mistaken_for_a_completed_check(
    monkeypatch, heartbeat, hang
):
    """Traffic must not renew the heartbeat by keeping a hung download in flight."""
    scheduler, clock = heartbeat
    path = satellites.tle_path()
    entered = threading.Event()

    def fetch(url, timeout):
        entered.set()
        hang.wait()  # held until the test ends
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(main, "start_refresh", real_start_refresh)  # conftest stubs this out
    monkeypatch.setattr(main, "ABANDON_S", 0.05)

    async def run():
        real_start_refresh(path)  # a request starts the download (no file yet, so it is due)
        assert entered.wait(5)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("fresh TLE")  # age is fine now: only the heartbeat can degrade
        await main._tle_check("scheduled", scheduler)  # must not claim a completion

    asyncio.run(run())
    assert scheduler.last_completed_at is None
    assert scheduler.consecutive_failures == 1  # recorded as an unfinished check, not a skip
    assert main.health()["status"] == "ok"  # still inside the startup grace window
    clock.advance(main.TLE_CHECK_GRACE_S + 1)
    assert main.health()["status"] == "degraded"

    hang.set()  # let the abandoned thread finish before the test ends


def test_abandoned_download_under_throttle_does_not_renew_the_heartbeat(
    monkeypatch, heartbeat, hang
):
    """The window the first fix missed: past ABANDON_S but inside RETRY_S, the check retried nothing
    and still renewed the heartbeat, so three hung downloads kept /health green for hours."""
    scheduler, clock = heartbeat
    path = satellites.tle_path()
    now = [2_000_000_000.0]
    monkeypatch.setattr(satellites, "time", SimpleNamespace(time=lambda: now[0]))
    monkeypatch.setattr(satellites, "_monotonic", lambda: now[0])
    entered = threading.Event()
    calls = []

    def fetch(url, timeout):
        calls.append(1)
        entered.set()
        hang.wait()  # held until the test ends
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(main, "start_refresh", real_start_refresh)  # conftest stubs this out
    monkeypatch.setattr(
        main, "ABANDON_S", 0.01
    )  # fail fast; the real wait is not what is under test

    async def run():
        attempt = real_start_refresh(path)  # a request starts the download (no file yet)
        assert entered.wait(5)
        assert attempt.future is not None and not attempt.future.done()  # still hung, not finished
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("old TLE")
        # Stale for REFRESH_S (a download is still due) but well inside /health's 48 h, so only the
        # heartbeat can degrade the status.
        os.utime(path, (now[0] - 25 * 3600,) * 2)
        now[0] += satellites.ABANDON_S + 1  # abandoned, but the throttle still forbids a request
        await main._tle_check("scheduled", scheduler)

    asyncio.run(run())
    assert len(calls) == 1  # the throttle forbids a second download: the check cannot retry
    assert scheduler.last_completed_at is None
    assert scheduler.consecutive_failures == 1
    assert main.health()["status"] == "ok"  # inside the grace window
    clock.advance(main.TLE_CHECK_GRACE_S + 1)
    assert main.health()["status"] == "degraded"

    hang.set()  # release both abandoned threads before the test ends


def test_three_hung_hours_never_renew_the_heartbeat(monkeypatch, heartbeat, hang):
    """The reported repro: a download hangs before every hourly check, for three hours."""
    scheduler, clock = heartbeat
    path = satellites.tle_path()
    now = [2_000_000_000.0]
    monkeypatch.setattr(satellites, "time", SimpleNamespace(time=lambda: now[0]))
    monkeypatch.setattr(satellites, "_monotonic", lambda: now[0])
    calls = []

    def fetch(url, timeout):
        calls.append(1)
        hang.wait()  # every download stays hung until the test ends
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(main, "start_refresh", real_start_refresh)  # conftest stubs this out
    monkeypatch.setattr(main, "ABANDON_S", 0.01)
    path.parent.mkdir(parents=True)
    path.write_text("old TLE")
    os.utime(path, (now[0] - 25 * 3600,) * 2)  # stale for REFRESH_S, far from /health's 48 h

    async def run():
        for _ in range(3):
            now[0] += 55 * 60  # five minutes before the check, traffic tries a download
            real_start_refresh(path)
            now[0] += 5 * 60
            await main._tle_check("scheduled", scheduler)

    asyncio.run(run())
    assert len(calls) == 3  # one attempt per hour, all from traffic; the checks added none
    assert scheduler.last_completed_at is None  # and none of them finished
    assert scheduler.consecutive_failures == 3
    clock.advance(main.TLE_CHECK_GRACE_S + 1)
    assert main.health()["status"] == "degraded"

    hang.set()  # release the abandoned threads before the test ends


def test_start_refresh_errors_do_not_kill_the_task(monkeypatch, heartbeat):
    """Thread.start() can raise synchronously; that must not end the hourly task."""
    scheduler, _ = heartbeat
    observed = []

    def start(path, origin="request"):
        observed.append(scheduler.consecutive_failures)
        if len(observed) == 1:  # the startup check, e.g. "can't start new thread"
            raise RuntimeError("can't start new thread")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("fresh TLE")
        return satellites.RefreshAttempt(future=finished())

    monkeypatch.setattr(main, "start_refresh", start)
    monkeypatch.setattr(main, "RETRY_S", 0.01)
    with TestClient(main.app) as client:
        wait_until(lambda: len(observed) >= 2)  # the task survived the failed start
        assert observed[:2] == [0, 1]  # the failure was recorded, then the retry ran
        wait_until(lambda: scheduler.consecutive_failures == 0)  # the retry cleared it
        assert client.get("/health").json()["status"] == "ok"


def test_a_timed_out_check_does_not_poison_the_next_one(monkeypatch, heartbeat, hang):
    """A check that stops waiting must not cancel the attempt it shares with the next check."""
    scheduler, _ = heartbeat
    path = satellites.tle_path()
    entered = threading.Event()

    def fetch(url, timeout):
        entered.set()
        hang.wait()  # held until the test ends
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(main, "start_refresh", real_start_refresh)  # conftest stubs this out
    monkeypatch.setattr(main, "ABANDON_S", 0.01)  # shorter than satellites.ABANDON_S on purpose

    async def run():
        real_start_refresh(path)  # a request starts the hung download
        assert entered.wait(5)
        await main._tle_check("scheduled", scheduler)  # gives up waiting
        await main._tle_check(
            "scheduled", scheduler
        )  # same attempt: must still be an unfinished check

    asyncio.run(run())
    assert scheduler.consecutive_failures == 2  # both checks failed, neither crashed

    hang.set()  # let the abandoned thread finish before the test ends


def test_shutdown_does_not_wait_for_a_hung_download(monkeypatch, hang):
    """A thread cannot be cancelled, so shutdown must stop waiting instead of joining it."""
    entered = threading.Event()

    def fetch(url, timeout):
        entered.set()
        hang.wait()  # a fetch that has not answered yet
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(main, "start_refresh", real_start_refresh)  # conftest stubs this out
    monkeypatch.setattr(main, "ABANDON_S", 0.05)  # do not hold the check open for a minute
    started = time.monotonic()
    with TestClient(main.app) as client:
        assert entered.wait(5)  # the startup attempt is stuck inside the fetch
        assert client.get("/health").status_code == 200
    assert time.monotonic() - started < 5  # joining the thread would wait for the 10 s fetch

    hang.set()
    wait_until(lambda: satellites.tle_path().exists())  # let the abandoned thread finish cleanly
