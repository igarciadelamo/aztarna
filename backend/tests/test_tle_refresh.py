import io
import os
from types import SimpleNamespace

import pytest

from aztarna.sources import satellites
from aztarna.sources.satellites import refresh_tle

TLE = "ISS (ZARYA)\n25544 updated orbital data\n"


@pytest.fixture
def clock(monkeypatch):
    now = [2_000_000_000.0]
    monkeypatch.setattr(satellites, "time", SimpleNamespace(time=lambda: now[0]))
    monkeypatch.setattr(satellites, "_last_attempt", 0.0)
    return now


def test_hourly_checks_only_download_once_per_day(monkeypatch, clock):
    downloads = []

    def fetch(url, timeout):
        downloads.append((url, timeout))
        return io.BytesIO(TLE.encode())

    monkeypatch.setattr(satellites.urllib.request, "urlopen", fetch)
    path = satellites.tle_path()
    refresh_tle(path)
    os.utime(path, (clock[0], clock[0]))
    for _ in range(23):
        clock[0] += satellites.RETRY_S
        refresh_tle(path)
    assert len(downloads) == 1
    clock[0] += satellites.RETRY_S
    refresh_tle(path)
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
    refresh_tle(path)
    assert path.read_text() == "previous TLE"
    assert path.stat().st_mtime == old_mtime
    clock[0] += satellites.RETRY_S - 1
    refresh_tle(path)
    assert len(downloads) == 1
    clock[0] += 1
    refresh_tle(path)
    assert len(downloads) == 2
    assert path.read_text() == TLE
