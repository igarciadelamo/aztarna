import asyncio
import json
import logging
import os
import time
from collections.abc import Mapping
from contextlib import asynccontextmanager, suppress
from datetime import UTC, datetime
from functools import lru_cache
from pathlib import Path
from typing import Annotated

from fastapi import FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import HTMLResponse, JSONResponse

from aztarna import operations, public_pages, tips, weather
from aztarna.forecast import build_forecast
from aztarna.models import AppVersionResponse, ForecastResponse, UpdateAction
from aztarna.operations import TleScheduler
from aztarna.ops import SESSION_MAX_AGE_S, install_ops
from aztarna.sources import SOURCES
from aztarna.sources.satellites import ABANDON_S, RETRY_S, start_refresh, tle_age_hours, tle_path

log = logging.getLogger(__name__)

tle_scheduler = TleScheduler()


async def _tle_check(origin: str, scheduler: TleScheduler) -> None:
    """Run one scheduled refresh and report it to the heartbeat.

    The scheduler is passed in, not read from the module: a task reports to the heartbeat it was
    created with, so a heartbeat installed later cannot inherit records from a task winding down.

    The download happens in a daemon thread (`satellites.start_refresh`), so this await is
    cancellable and shutdown never joins a hung fetch. Waiting is bounded by `ABANDON_S`; the retry
    throttle still decides whether an attempt may start, so a stalled download is reported as a
    failed check instead of as a clean skip.
    """
    scheduler.started(origin)
    try:
        attempt = start_refresh(tle_path(), origin=origin)  # also inside: Thread.start() can raise
    except Exception as exc:  # a broken start must not kill the background task
        scheduler.failed(exc)
        log.exception("TLE check could not start (origin=%s)", origin)
        return
    if attempt.future is None:
        if attempt.stalled:
            # A download is outstanding and the throttle forbids another: the check did not do its
            # job, so it must not renew the heartbeat.
            scheduler.failed(RuntimeError("TLE download stalled"))
            log.warning("TLE download stalled, throttle active (origin=%s)", origin)
        else:  # fresh file, or throttled with nothing outstanding: the check did run
            scheduler.completed()
        return
    try:
        # asyncio.wait, not wait_for: the attempt's future is shared with whoever started it, so it
        # must not be cancelled just because this check stopped waiting.
        wrapped = asyncio.wrap_future(attempt.future)
        done, _ = await asyncio.wait({wrapped}, timeout=ABANDON_S)
        if not done:
            scheduler.failed(TimeoutError("TLE download unfinished"))
            log.warning(
                "TLE download unfinished after %ss (origin=%s); abandoned", ABANDON_S, origin
            )
            return
        wrapped.result()  # a bug inside the download thread surfaces here
    except Exception as exc:  # a broken check must not kill the background task
        scheduler.failed(exc)
        log.exception("TLE check raised (origin=%s)", origin)
    else:
        scheduler.completed()


async def _refresh_tle_periodically(scheduler: TleScheduler) -> None:
    while True:
        await asyncio.sleep(RETRY_S)
        # start_refresh skips fresh files and throttles failed attempts, and never blocks here:
        # the download runs in its own daemon thread so /health stays responsive.
        await _tle_check("scheduled", scheduler)


@asynccontextmanager
async def lifespan(_: FastAPI):
    operations.runtime.mark_started()
    scheduler = tle_scheduler  # one heartbeat per process, captured by the task below
    scheduler.arm()  # Startup grace window: a fresh task is not overdue before its first run.
    await _tle_check("startup", scheduler)  # Warm the TLE file before serving.
    refresh_task = asyncio.create_task(_refresh_tle_periodically(scheduler))
    try:
        yield
    finally:
        refresh_task.cancel()
        with suppress(asyncio.CancelledError):
            await refresh_task


ERROR_CODES = {
    "/v1/sky-forecast": "INVALID_COORDINATES",
    "/v1/app-version": "INVALID_VERSION_CODE",
}


async def bad_request(request: Request, _: RequestValidationError) -> JSONResponse:
    return JSONResponse(
        {"error": ERROR_CODES.get(request.url.path, "INVALID_REQUEST")}, status_code=400
    )


TLE_STALE_HOURS = 48  # daily refresh failing for 2 days: satellite events will soon disappear
# One hourly check plus I/O margin: past this, a check never completed, so the task is dead or wedged.
# Without it a dead task stays invisible until the file reaches TLE_STALE_HOURS (#34).
TLE_CHECK_GRACE_S = 90 * 60


def health() -> dict:
    """Always 200 while the process serves requests. `status: degraded` is for the uptime monitor
    (keyword alert): CelesTrak refresh failing, the refresh task dead or overdue, or the weather
    budget spent this hour."""
    age = tle_age_hours()
    budget = weather.budget_left()
    overdue = tle_scheduler.is_overdue(TLE_CHECK_GRACE_S)
    degraded = age is None or age > TLE_STALE_HOURS or budget == 0 or overdue
    return {
        "status": "degraded" if degraded else "ok",
        "tle_age_hours": age,
        "weather_budget_left": budget,
    }


def app_version(version_code: Annotated[int, Query(gt=0)]) -> AppVersionResponse:
    min_code = int(os.environ.get("MIN_VERSION_CODE", "1"))
    latest_code = int(os.environ.get("LATEST_VERSION_CODE", "1"))
    if version_code < min_code:
        action = UpdateAction.FORCE_UPDATE
    elif version_code < latest_code:
        action = UpdateAction.SUGGEST_UPDATE
    else:
        action = UpdateAction.NONE
    return AppVersionResponse(
        min_version_code=min_code, latest_version_code=latest_code, action=action
    )


CACHE_TTL_S = 300


# The TTL bucket in the key ages entries out within CACHE_TTL_S; lru_cache does the LRU cap and
# locking. Memory only, keys are already-rounded coordinates (PRODUCT.md §3).
@lru_cache(maxsize=128)
def _cached_forecast(lat: float, lon: float, ttl_bucket: int) -> ForecastResponse:
    return build_forecast(lat, lon, SOURCES)


def is_fresh(response: ForecastResponse, now: datetime) -> bool:
    """False when the response expired or an event ended after it was built."""
    return response.valid_until > now and all(
        event.timing.window_end > now for event in response.events
    )


def sky_forecast(
    lat: Annotated[float, Query(ge=-90, le=90)],
    lon: Annotated[float, Query(ge=-180, le=180)],
) -> ForecastResponse:
    # Re-round server-side: never trust the client to have done it (privacy, PRODUCT.md §3).
    lat, lon = round(lat, 1), round(lon, 1)
    response = _cached_forecast(lat, lon, int(time.time() // CACHE_TTL_S))
    if is_fresh(response, datetime.now(UTC)):
        return response
    # ponytail: lru_cache can't evict one key, so a stale entry is bypassed (recomputed per
    # request) until its bucket rolls over, at most CACHE_TTL_S.
    return build_forecast(lat, lon, SOURCES)


# Manual testing page, only when AZTARNA_DEV_UI=1 (set by `make run`); never in Docker/production.
def dev_console() -> HTMLResponse:
    # Inject the English tip copy so the concept preview shows real sentences, not codes.
    tips_json = json.dumps(tips.TEXT).replace("</", "<\\/")
    html = (Path(__file__).parent / "dev.html").read_text()
    return HTMLResponse(html.replace('"__TIPS__"', tips_json))


def build_app(
    environ: Mapping[str, str] | None = None,
    *,
    ops_now=time.time,
    ops_session_max_age: int = SESSION_MAX_AGE_S,
) -> FastAPI:
    env = os.environ if environ is None else environ
    app = FastAPI(title="Aztarna", lifespan=lifespan)
    app.add_exception_handler(RequestValidationError, bad_request)
    app.add_api_route("/health", health, methods=["GET"])
    app.add_api_route("/v1/app-version", app_version, methods=["GET"])
    app.add_api_route("/v1/sky-forecast", sky_forecast, methods=["GET"])
    app.include_router(public_pages.router)
    if env.get("AZTARNA_DEV_UI") == "1":
        app.add_api_route("/dev", dev_console, methods=["GET"], include_in_schema=False)
    install_ops(app, env, now=ops_now, session_max_age=ops_session_max_age)
    return app


app = build_app()
