import io
import itertools
import os
import threading
import time
from types import SimpleNamespace

import pytest

from aztarna import main
from aztarna.sources import satellites
from aztarna.sources.satellites import start_refresh as real_start_refresh

TLE = "ISS (ZARYA)\n25544 updated orbital data\n"


@pytest.fixture
def clock(monkeypatch):
    now = [2_000_000_000.0]
    monkeypatch.setattr(satellites, "time", SimpleNamespace(time=lambda: now[0]))
    monkeypatch.setattr(satellites, "_monotonic", lambda: now[0])
    monkeypatch.setattr(satellites, "_last_attempt", 0.0)
    monkeypatch.setattr(satellites, "_in_flight_since", None)
    monkeypatch.setattr(satellites, "_in_flight_future", None)
    # Do not reset the attempt generation: a thread left over from a previous test must never match
    # a new attempt number and clear its in-flight state.
    monkeypatch.setattr(satellites, "start_refresh", real_start_refresh)  # conftest stubs it out
    return now


def download(path):
    """Start a refresh and wait for the attempt, as the scheduled check does."""
    attempt = satellites.start_refresh(path)
    if attempt.future is not None:
        return attempt.future.result(timeout=5)
    return None


def wait_until(predicate, timeout=5.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.005)
    raise AssertionError("condition not reached before the timeout")


def test_hourly_checks_only_download_once_per_day(monkeypatch, clock):
    downloads = []

    def fetch(url, timeout):
        downloads.append((url, timeout))
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    path = satellites.tle_path()
    download(path)
    os.utime(path, (clock[0], clock[0]))
    for _ in range(23):
        clock[0] += satellites.RETRY_S
        download(path)
    assert len(downloads) == 1
    clock[0] += satellites.RETRY_S
    download(path)
    assert downloads == [(satellites.TLE_URL, 10)] * 2
    assert path.read_text() == TLE


@pytest.mark.parametrize("invalid_response", [False, True])
def test_failed_refresh_keeps_file_and_retries_after_one_hour(monkeypatch, clock, invalid_response):
    path = satellites.tle_path()
    path.parent.mkdir(parents=True)
    path.write_text("previous TLE")
    old_mtime = clock[0] - 3 * satellites.REFRESH_S
    os.utime(path, (old_mtime, old_mtime))
    downloads = []

    def fetch(url, timeout):
        downloads.append(url)
        if len(downloads) == 1:
            if invalid_response:
                return io.BytesIO(b"upstream error page")
            raise OSError("upstream unavailable")
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    download(path)
    assert path.read_text() == "previous TLE"
    assert path.stat().st_mtime == old_mtime
    clock[0] += satellites.RETRY_S - 1
    download(path)
    assert len(downloads) == 1
    clock[0] += 1
    download(path)
    assert len(downloads) == 2
    assert path.read_text() == TLE


def test_refresh_runs_off_the_calling_thread(monkeypatch, clock):
    caller = threading.get_ident()
    threads = []

    def fetch(url, timeout):
        threads.append(threading.get_ident())
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    download(satellites.tle_path())
    assert threads and all(thread != caller for thread in threads)


def test_request_does_not_wait_for_the_download_it_starts(monkeypatch, clock):
    """A stale file must not make the first request wait for the network."""
    path = satellites.tle_path()
    path.parent.mkdir(parents=True)
    path.write_text("previous TLE")
    os.utime(path, (clock[0] - 2 * satellites.REFRESH_S,) * 2)  # stale: the request starts it
    entered = threading.Event()
    blocked = threading.Event()

    def fetch(url, timeout):
        entered.set()
        blocked.wait(10)
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    started = time.monotonic()
    text = satellites.read_tle()  # what GET /v1/sky-forecast does
    assert time.monotonic() - started < 1
    assert text == "previous TLE"

    assert entered.wait(5)  # the download is running in the background all the same
    blocked.set()
    wait_until(lambda: path.read_text() == TLE)


def test_hung_download_does_not_block_readers(monkeypatch, clock):
    path = satellites.tle_path()
    path.parent.mkdir(parents=True)
    path.write_text("previous TLE")
    os.utime(path, (clock[0] - 2 * satellites.REFRESH_S,) * 2)  # stale: a refresh is due
    blocked = threading.Event()
    entered = threading.Event()

    def fetch(url, timeout):
        entered.set()
        blocked.wait(10)  # hangs until the test releases it
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    future = satellites.start_refresh(path).future
    assert future is not None
    assert entered.wait(5)  # the attempt is now inside the fetch

    started = time.monotonic()
    text = satellites.read_tle()  # what GET /v1/sky-forecast does while the download hangs
    assert time.monotonic() - started < 1
    assert text == "previous TLE"

    blocked.set()
    future.result(timeout=5)
    assert path.read_text() == TLE


def test_hung_attempt_no_longer_owns_the_slot(monkeypatch, clock):
    """After ABANDON_S a later check may download again; the abandoned thread cannot free the new
    attempt's slot or replace its file."""
    path = satellites.tle_path()
    blocked = threading.Event()
    calls = []

    def fetch(url, timeout):
        calls.append(1)
        if len(calls) == 1:
            blocked.wait(10)  # the first attempt hangs
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(satellites, "RETRY_S", 0)  # isolate the in-flight slot from the throttle
    first = satellites.start_refresh(path).future
    assert first is not None
    wait_until(lambda: len(calls) == 1)

    assert (
        satellites.start_refresh(path).future is first
    )  # within the window: the same attempt, not a skip
    clock[0] += satellites.ABANDON_S + 1
    second = satellites.start_refresh(path).future
    assert second is not None and second is not first
    second.result(timeout=5)
    assert path.read_text() == TLE
    assert satellites._in_flight_since is None  # the slot is freed by the attempt that owns it

    blocked.set()  # the abandoned attempt finally answers, slowly
    first.result(timeout=5)
    assert path.read_text() == TLE


def test_abandoned_attempt_cannot_overwrite_a_newer_download(monkeypatch, clock):
    """A slow attempt must not republish stale data over the attempt that superseded it."""
    path = satellites.tle_path()
    blocked = threading.Event()
    calls = []

    def fetch(url, timeout):
        calls.append(1)
        if len(calls) == 1:
            blocked.wait(10)  # A reads slowly and would publish old data
            return io.BytesIO(b"ISS (ZARYA)\n25544 OLD RESPONSE\n")
        return io.BytesIO(b"ISS (ZARYA)\n25544 NEW RESPONSE\n")

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    monkeypatch.setattr(satellites, "RETRY_S", 0)  # isolate the generation guard from the throttle
    first = satellites.start_refresh(path).future
    wait_until(lambda: len(calls) == 1)

    clock[0] += satellites.ABANDON_S + 1
    second = satellites.start_refresh(path).future
    second.result(timeout=5)
    assert "NEW RESPONSE" in path.read_text()

    blocked.set()  # A finally answers
    first.result(timeout=5)
    assert "NEW RESPONSE" in path.read_text()


def test_abandoned_attempt_inside_the_throttle_window(monkeypatch, clock):
    """Past ABANDON_S but inside RETRY_S nothing may download, whoever asks; the stalled signal is
    how the check avoids counting a hung download as a success."""
    path = satellites.tle_path()
    blocked = threading.Event()
    calls = []

    def fetch(url, timeout):
        calls.append(1)
        if len(calls) == 1:
            blocked.wait(10)  # the first attempt is stuck
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    first = satellites.start_refresh(path).future
    wait_until(lambda: len(calls) == 1)

    clock[0] += satellites.ABANDON_S + 1  # abandoned, but well inside RETRY_S
    stalled = satellites.start_refresh(path)  # a request and the check see the same thing
    assert stalled.future is None and stalled.stalled
    assert len(calls) == 1  # no second download: the throttle is a hard limit

    clock[0] += satellites.RETRY_S  # the throttle expires
    second = satellites.start_refresh(path).future
    assert second is not None and second is not first
    second.result(timeout=5)
    assert path.read_text() == TLE

    blocked.set()
    first.result(timeout=5)


def test_minimum_interval_holds_across_requests_and_checks(monkeypatch, clock):
    """The reported regression: a request just before each check must not let the check start a
    second download 60 s later. Requests and checks share one throttle."""
    path = satellites.tle_path()
    blocked = threading.Event()
    starts = []

    def fetch(url, timeout):
        starts.append(clock[0])
        blocked.wait(10)  # every download hangs, so the file is never published
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    t0 = clock[0]
    t0_attempt = satellites.start_refresh(path)  # a request at 00:59
    wait_until(lambda: starts == [t0])
    for offset in (60, 3660, 3720, 7320):
        clock[0] = t0 + offset
        satellites.start_refresh(path)  # checks at 01:00, 02:01, 03:02; a request at 02:00

    assert len(starts) == 3  # one attempt per hour, never two within a minute
    assert all(b - a >= satellites.RETRY_S for a, b in itertools.pairwise(starts))

    blocked.set()
    t0_attempt.future.result(timeout=5)


def test_request_refresh_does_not_reset_the_scheduler_heartbeat(monkeypatch, heartbeat):
    """Traffic must not mask a dead refresh task: only the task itself reports to the heartbeat."""
    scheduler, clock = heartbeat
    scheduler.completed()
    clock.advance(main.TLE_CHECK_GRACE_S + 1)
    assert scheduler.is_overdue(main.TLE_CHECK_GRACE_S)
    completed_at = scheduler.last_completed_at

    downloads = []

    def fetch(url, timeout):
        downloads.append(url)
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites, "start_refresh", real_start_refresh)  # conftest stubs it out
    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    satellites.read_tle()  # what GET /v1/sky-forecast does: starts a download, keeps serving

    wait_until(lambda: satellites.tle_path().exists())  # the daemon thread finished
    assert downloads == [satellites.TLE_URL]
    assert scheduler.last_completed_at == completed_at
    assert scheduler.is_overdue(main.TLE_CHECK_GRACE_S)
