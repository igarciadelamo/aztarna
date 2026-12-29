"""ISS and Tiangong passes: CelesTrak TLEs propagated with Skyfield (SGP4)."""

import concurrent.futures
import io
import logging
import os
import tempfile
import threading
import time
import urllib.request
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path

import numpy as np
from skyfield.api import wgs84
from skyfield.iokit import parse_tle_file

from aztarna.astro import body, eph, observer, t, ts
from aztarna.models import Category, Geometry, SkyEvent, Timing

log = logging.getLogger(__name__)

TLE_URL = "https://celestrak.org/NORAD/elements/gp.php?GROUP=stations&FORMAT=TLE"
# NORAD id -> (target, standard magnitude at 1000 km and 90° phase angle). Fitted to Heavens-Above
# (27 passes over Madrid, 2026-11-22); refit if a station's configuration changes a lot.
TRACKED = {25544: ("ISS", -1.9), 48274: ("TIANGONG", -0.2)}
REFRESH_S = 24 * 3600  # CelesTrak asks for at most a few downloads a day
RETRY_S = 3600  # after a failed fetch, don't retry on every request
# An attempt that has not finished after this long is abandoned: its thread keeps running (threads
# cannot be killed) but stops owning the slot, so later checks are not wedged behind it.
ABANDON_S = 60  # 6x urlopen's timeout; the unbounded part is name resolution
MAX_TLE_AGE = timedelta(days=7)  # older than this, pass times are unreliable: emit nothing
MIN_ALT_DEG = 10
SUN_DEG = -6
STEP_S = 2  # shadow exit of a high pass moves ~1°/s: 10 s steps put the start up to 5° off
SOURCE = "CELESTRAK_SGP4"


def tle_path() -> Path:
    return Path(os.environ.get("DATA_DIR", "data")) / "stations.tle"


_lock = threading.Lock()
_last_attempt = 0.0
_attempt = 0  # generation: an abandoned thread must never publish over a newer attempt
_in_flight_since: float | None = None  # monotonic start of the attempt that owns the slot
_in_flight_future: concurrent.futures.Future | None = None  # that attempt's result
_last_attempt_origin: str | None = None  # startup | scheduled | request
_monotonic = time.monotonic  # apart from `time` so tests can fake the throttle clock


@dataclass(frozen=True)
class RefreshAttempt:
    """What `start_refresh` found or started.

    `future` is the attempt to await: one just started, or the one already in flight. `stalled` means
    an attempt has been outstanding past ABANDON_S and the retry throttle forbids starting another:
    the caller must not read that as a clean skip, or a stuck download looks like a completed check.
    """

    future: concurrent.futures.Future | None = None
    stalled: bool = False


def start_refresh(path: Path, origin: str = "request") -> RefreshAttempt:
    """Start a CelesTrak download in a daemon thread when one is due. Never blocks, never joins.

    Never launches a second download while the retry throttle is active, whatever the caller: the
    minimum interval between attempts is RETRY_S, counted from the last attempt start, whether a
    request or the scheduled check triggered it. Downloading in a daemon thread is deliberate:
    asyncio cannot cancel a thread, so the only honest answer to a stuck fetch is to stop waiting
    (issue #36).
    """
    global _last_attempt, _last_attempt_origin, _attempt, _in_flight_since, _in_flight_future
    with _lock:  # state only: no network I/O under this lock, so readers are never queued behind it
        outstanding = _in_flight_future is not None and not _in_flight_future.done()
        if outstanding and _monotonic() - _in_flight_since < ABANDON_S:
            return RefreshAttempt(future=_in_flight_future)  # it has not finished either way
        fresh = path.exists() and time.time() - path.stat().st_mtime < REFRESH_S
        if fresh:
            return RefreshAttempt()
        if time.time() - _last_attempt < RETRY_S:
            # Nothing may download yet. If an attempt is still outstanding past ABANDON_S, say so:
            # the check must record a failure instead of renewing the heartbeat as if it had run.
            return RefreshAttempt(stalled=outstanding)
        _last_attempt = time.time()
        _last_attempt_origin = origin
        _attempt += 1
        attempt = _attempt
        _in_flight_since = _monotonic()
        future: concurrent.futures.Future = concurrent.futures.Future()
        _in_flight_future = future

    def run() -> None:
        global _in_flight_since, _in_flight_future
        try:
            _download(path, attempt)
        except BaseException as exc:  # a bug must not vanish inside a thread
            log.exception("TLE download raised")
            if not future.done():  # the waiter gave up: a cancelled future stays cancelled
                future.set_exception(exc)
        else:
            if not future.done():
                future.set_result(None)
        finally:
            with _lock:
                if _attempt == attempt:  # never touch a newer attempt's state
                    _in_flight_since = None
                    _in_flight_future = None

    threading.Thread(target=run, name="tle-download", daemon=True).start()
    return RefreshAttempt(future=future)


def refresh_tle(path: Path) -> None:
    """Request path: start a background refresh when due; the previous file keeps serving."""
    start_refresh(path, origin="request")


def _download(path: Path, attempt: int) -> None:
    """Fetch and atomically replace the TLE file. Any failure keeps the previous file."""
    try:
        with urllib.request.urlopen(TLE_URL, timeout=10) as response:
            text = response.read().decode()
        if "25544" not in text:
            raise ValueError("ISS missing from CelesTrak response")
        path.parent.mkdir(parents=True, exist_ok=True)
        # One temp file per attempt: an abandoned thread that finally answers must not write into
        # the same file as the attempt that replaced it.
        fd, tmp = tempfile.mkstemp(dir=path.parent, prefix="stations.", suffix=".tmp")
        published = False
        try:
            with os.fdopen(fd, "w") as handle:
                handle.write(text)
            with _lock:
                # A slow attempt must not publish over the newer one that superseded it: that would
                # restore stale orbit data and give it a fresh mtime for another REFRESH_S.
                if _attempt == attempt:
                    Path(tmp).replace(path)  # atomic: readers never see a half-written file
                    published = True
                else:
                    log.warning("TLE attempt %s superseded; keeping the newer file", attempt)
        finally:
            if not published:
                Path(tmp).unlink(missing_ok=True)
    except Exception:
        log.exception("CelesTrak fetch failed; keeping previous TLE file")


def tle_age_hours() -> float | None:
    """Hours since the last successful CelesTrak download; None if we never got one."""
    path = tle_path()
    return round((time.time() - path.stat().st_mtime) / 3600, 1) if path.exists() else None


def last_attempt_origin() -> str | None:
    return _last_attempt_origin


def tle_epochs(now: datetime | None = None) -> list[dict]:
    """Tracked satellites and their TLE epoch, read from the file. Never triggers a download."""
    path = tle_path()
    if not path.exists():
        return []
    now = now or datetime.now(UTC)
    try:
        sats = parse_tle_file(io.BytesIO(path.read_bytes()), ts)
    except Exception:  # noqa: BLE001 - a corrupt file is reported as "no satellites", not a 500
        log.warning("TLE file could not be parsed for the ops snapshot")
        return []
    result = []
    for sat in sats:
        if sat.model.satnum not in TRACKED:
            continue
        epoch = sat.epoch.utc_datetime()
        age = now - epoch
        result.append(
            {
                "norad_id": int(sat.model.satnum),
                "name": sat.name.strip(),
                "epoch": epoch.isoformat(),
                "age_days": round(age.total_seconds() / 86400, 1),
                "stale": age > MAX_TLE_AGE,
            }
        )
    result.sort(key=lambda item: item["norad_id"])
    return result


def read_tle() -> str:
    path = tle_path()
    refresh_tle(path)  # never blocks: the previous file serves while a download runs
    return path.read_text() if path.exists() else ""


def magnitude(std_mag: float, range_km: float, phase_rad: float) -> float:
    """QuickSat/McCants model: scale by range and illuminated fraction (1 + cos φ) / 2, normalized
    to 0.5 at 90°. Matches Heavens-Above within ~0.3 mag (max 0.6); no flare modeling."""
    fraction = max((1 + np.cos(phase_rad)) / 2, 1e-6)
    return round(float(std_mag + 5 * np.log10(range_km / 1000) - 2.5 * np.log10(2 * fraction)), 1)


class SatelliteSource:
    def __init__(self, read=read_tle):
        self._read = read

    def events(self, lat, lon, start, end):
        sats = list(parse_tle_file(io.BytesIO(self._read().encode()), ts))
        out = []
        for sat in sats:
            if sat.model.satnum not in TRACKED:
                continue
            if start - sat.epoch.utc_datetime() > MAX_TLE_AGE:
                log.warning("stale TLE for %s, skipping its passes", sat.model.satnum)
                continue
            out += self._passes(sat, lat, lon, start, end)
        return out

    def _passes(self, sat, lat, lon, start, end):
        target, std_mag = TRACKED[sat.model.satnum]
        topos = wgs84.latlon(lat, lon)
        times, kinds = sat.find_events(topos, t(start), t(end), altitude_degrees=MIN_ALT_DEG)
        out, rise = [], None
        for tt, kind in zip(times, kinds):
            if kind == 0:
                rise = tt
            elif kind == 2 and rise is not None:  # a pass already in progress at `start` is skipped
                event = self._visible_part(sat, topos, lat, lon, rise, tt, target, std_mag)
                if event:
                    out.append(event)
                rise = None
        return out

    def _visible_part(self, sat, topos, lat, lon, rise, set_, target, std_mag):
        n = max(2, int((set_ - rise) * 86400 / STEP_S) + 1)
        times = ts.linspace(rise, set_, n)
        alt, az, dist = (sat - topos).at(times).altaz()
        sun_alt = observer(lat, lon).at(times).observe(body("sun")).apparent().altaz()[0].degrees
        visible = np.flatnonzero(sat.at(times).is_sunlit(eph()) & (sun_alt <= SUN_DEG))
        if visible.size == 0:
            return None
        first, last = visible[0], visible[-1]
        peak = visible[np.argmax(alt.degrees[visible])]

        tp = times[peak]
        sat_pos = sat.at(tp).position.km
        to_sun = (body("sun") - body("earth")).at(tp).position.km - sat_pos
        to_obs = topos.at(tp).position.km - sat_pos
        cos_phase = np.dot(to_sun, to_obs) / (np.linalg.norm(to_sun) * np.linalg.norm(to_obs))
        phase = float(np.arccos(np.clip(cos_phase, -1, 1)))

        window_start, window_end = times[first].utc_datetime(), times[last].utc_datetime()
        return SkyEvent(
            id=f"{Category.SATELLITE}:{target}:{window_start.isoformat()}",
            category=Category.SATELLITE,
            target=target,
            source=SOURCE,
            timing=Timing(
                window_start=window_start,
                peak_time=tp.utc_datetime(),
                window_end=window_end,
                duration_seconds=int((window_end - window_start).total_seconds()),
            ),
            geometry=Geometry(
                magnitude=magnitude(std_mag, float(dist.km[peak]), phase),
                max_elevation_deg=round(float(alt.degrees[peak]), 1),
                start_azimuth_deg=round(float(az.degrees[first])),
                start_elevation_deg=round(float(alt.degrees[first]), 1),
                peak_azimuth_deg=round(float(az.degrees[peak])),
                end_azimuth_deg=round(float(az.degrees[last])),
                end_elevation_deg=round(float(alt.degrees[last]), 1),
            ),
        )
