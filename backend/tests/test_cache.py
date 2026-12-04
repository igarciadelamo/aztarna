from datetime import UTC, datetime, timedelta

from aztarna import response_cache
from aztarna.models import ForecastResponse, NormalizedSkyEvent, Timing, Tonight

NOW = datetime(2026, 12, 4, 20, tzinfo=UTC)


def response(now: datetime = NOW) -> ForecastResponse:
    return ForecastResponse(
        generated_at=now,
        valid_until=now + timedelta(hours=12),
        tonight=Tonight(),
        events=[],
    )


def test_keys_are_rounded_to_one_decimal():
    cached = response()
    response_cache.put(40.44, -3.71, cached)
    assert response_cache.get(40.41, -3.69) is cached
    assert list(response_cache._cache) == [(40.4, -3.7)]


def test_expired_entry_is_dropped(monkeypatch):
    response_cache.put(1.0, 2.0, response())
    monkeypatch.setattr(response_cache, "TTL_S", 0)
    assert response_cache.get(1.0, 2.0) is None
    assert response_cache._cache == {}


def test_lru_cap_evicts_oldest(monkeypatch):
    monkeypatch.setattr(response_cache, "MAX_ENTRIES", 2)
    cached = response()
    for lon in (0.0, 1.0, 2.0):
        response_cache.put(1.0, lon, cached)
    assert list(response_cache._cache) == [(1.0, 1.0), (1.0, 2.0)]


def test_is_fresh_rejects_expired_or_ended_events():
    assert response_cache.is_fresh(response(), NOW)
    assert not response_cache.is_fresh(response(NOW - timedelta(hours=13)), NOW)
    ended = NormalizedSkyEvent.model_construct(
        timing=Timing(
            window_start=NOW - timedelta(hours=1),
            peak_time=NOW - timedelta(minutes=50),
            window_end=NOW - timedelta(minutes=1),
            duration_seconds=3540,
        )
    )
    with_ended = response().model_copy(update={"events": [ended]})
    assert not response_cache.is_fresh(with_ended, NOW)
