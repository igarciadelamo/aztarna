"""Operational observations for /health and the private /ops console (issues #32, #34).

Process-local by design: they reset on restart, and a restart is not evidence that an earlier
incident was resolved. They never hold coordinates, IPs, emails or request data.
"""

import time
from collections import deque
from collections.abc import Callable
from datetime import UTC, datetime
from threading import Lock


def _iso(value: datetime | None) -> str | None:
    return value.isoformat() if value is not None else None


class TleScheduler:
    """Heartbeat of the background TLE refresh task (`main._refresh_tle_periodically`).

    Only the task records here. A request-triggered refresh (`satellites.read_tle`) must never
    touch it, or forecast traffic would mask a dead task: the same failure #30 fixed one level down.
    """

    def __init__(
        self,
        monotonic: Callable[[], float] = time.monotonic,
        clock: Callable[[], datetime] = lambda: datetime.now(UTC),
    ) -> None:
        self._monotonic = monotonic
        self._clock = clock
        self._lock = Lock()
        self.arm()

    def arm(self) -> None:
        """Begin a startup grace window and drop process-local history (a restart is not recovery)."""
        with self._lock:
            self.armed_at = self._clock()
            self._armed_monotonic = self._monotonic()
            self.last_started_at = None
            self.last_completed_at = None
            self.last_origin = None
            self.consecutive_failures = 0
            self.last_error = None
            self._last_completed_monotonic = None

    def started(self, origin: str | None = None) -> None:
        with self._lock:
            self.last_started_at = self._clock()
            self.last_origin = origin

    def completed(self) -> None:
        with self._lock:
            self.last_completed_at = self._clock()
            self._last_completed_monotonic = self._monotonic()
            self.consecutive_failures = 0
            self.last_error = None

    def failed(self, error: BaseException) -> None:
        """A check raised: it did not complete, so the overdue clock keeps running."""
        with self._lock:
            self.consecutive_failures += 1
            self.last_error = type(error).__name__

    def is_overdue(self, grace_s: float) -> bool:
        """True when no check has completed within `grace_s`, counting startup as the first window."""
        with self._lock:
            reference = (
                self._last_completed_monotonic
                if self._last_completed_monotonic is not None
                else self._armed_monotonic
            )
            return self._monotonic() - reference > grace_s

    def snapshot(self, grace_s: float | None = None) -> dict:
        with self._lock:
            reference = (
                self._last_completed_monotonic
                if self._last_completed_monotonic is not None
                else self._armed_monotonic
            )
            return {
                "armed_at": _iso(self.armed_at),
                "last_started_at": _iso(self.last_started_at),
                "last_completed_at": _iso(self.last_completed_at),
                "last_origin": self.last_origin,
                "consecutive_failures": self.consecutive_failures,
                "last_error": self.last_error,
                "overdue": grace_s is not None and self._monotonic() - reference > grace_s,
            }


class RuntimeState:
    """When this process started and which image it is running."""

    def __init__(self, clock: Callable[[], datetime] = lambda: datetime.now(UTC)) -> None:
        self._clock = clock
        self._lock = Lock()
        self._started_at = self._clock()

    def reset(self) -> None:
        with self._lock:
            self._started_at = self._clock()

    def mark_started(self) -> None:
        """Called from the application lifespan, once per real process."""
        self.reset()

    def snapshot(self, image_sha: str) -> dict:
        now = self._clock()
        with self._lock:
            started_at = self._started_at
        return {
            "started_at": _iso(started_at),
            "uptime_seconds": max(0, int((now - started_at).total_seconds())),
            "image_sha": image_sha,
        }


class SourceMonitor:
    """Last result per event source, so "never run" is distinct from "ran and found nothing"."""

    def __init__(self, clock: Callable[[], datetime] = lambda: datetime.now(UTC)) -> None:
        self._clock = clock
        self._lock = Lock()
        self._sources: dict[str, dict] = {}

    def reset(self) -> None:
        with self._lock:
            self._sources.clear()

    def succeeded(self, name: str, event_count: int, duration_s: float) -> None:
        with self._lock:
            entry = self._sources.setdefault(name, {})
            entry.update(
                last_run_at=self._clock(),
                last_outcome="OK",
                last_duration_ms=round(duration_s * 1000),
                last_event_count=event_count,
                consecutive_failures=0,
                last_error=None,
            )

    def failed(self, name: str, duration_s: float, error: str) -> None:
        with self._lock:
            entry = self._sources.setdefault(name, {})
            entry.update(
                last_run_at=self._clock(),
                last_outcome="FAILED",
                last_duration_ms=round(duration_s * 1000),
                last_event_count=None,
                consecutive_failures=entry.get("consecutive_failures", 0) + 1,
                last_error=error,
            )

    def snapshot(self, names: tuple[str, ...] = ()) -> list[dict]:
        with self._lock:
            ordered = list(dict.fromkeys([*names, *self._sources]))
            result = []
            for name in ordered:
                entry = self._sources.get(name)
                result.append(
                    {
                        "name": name,
                        "last_run_at": _iso(entry.get("last_run_at")) if entry else None,
                        "last_outcome": entry.get("last_outcome", "NEVER") if entry else "NEVER",
                        "last_duration_ms": entry.get("last_duration_ms") if entry else None,
                        "last_event_count": entry.get("last_event_count") if entry else None,
                        "consecutive_failures": entry.get("consecutive_failures", 0)
                        if entry
                        else 0,
                        "last_error": entry.get("last_error") if entry else None,
                    }
                )
            return result


class WeatherMonitor:
    """Aggregate weather outcomes since process start; never coordinates or cache keys."""

    def __init__(self) -> None:
        self._lock = Lock()
        self._last_outcome: str | None = None
        self._counts: dict[str, int] = {}

    def reset(self) -> None:
        with self._lock:
            self._last_outcome = None
            self._counts.clear()

    def observed(self, outcome: str) -> None:
        with self._lock:
            self._last_outcome = outcome
            self._counts[outcome] = self._counts.get(outcome, 0) + 1

    def snapshot(self) -> dict:
        with self._lock:
            return {"last_outcome": self._last_outcome, "outcomes": dict(self._counts)}


class EventRing:
    """Bounded, deduplicated (consecutive) ring of operational events since process start."""

    def __init__(
        self,
        maxlen: int = 50,
        clock: Callable[[], datetime] = lambda: datetime.now(UTC),
    ) -> None:
        self._clock = clock
        self._lock = Lock()
        self._events: deque[dict] = deque(maxlen=maxlen)

    def reset(self) -> None:
        with self._lock:
            self._events.clear()

    def record(self, kind: str, code: str) -> None:
        now = self._clock()
        with self._lock:
            if (
                self._events
                and self._events[-1]["kind"] == kind
                and self._events[-1]["code"] == code
            ):
                last = self._events[-1]
                last["count"] += 1
                last["last_at"] = now
            else:
                self._events.append(
                    {"at": now, "last_at": now, "kind": kind, "code": code, "count": 1}
                )

    def snapshot(self) -> list[dict]:
        with self._lock:
            return [
                {
                    "at": _iso(event["at"]),
                    "last_at": _iso(event["last_at"]),
                    "kind": event["kind"],
                    "code": event["code"],
                    "count": event["count"],
                }
                for event in reversed(self._events)
            ]


runtime = RuntimeState()
source_monitor = SourceMonitor()
weather_monitor = WeatherMonitor()
events = EventRing()


def reset_process_state() -> None:
    """Reset all process-local observations. Tests call this between cases."""
    runtime.reset()
    source_monitor.reset()
    weather_monitor.reset()
    events.reset()
