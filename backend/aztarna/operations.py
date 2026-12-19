"""Operational observations for /health and the future /ops console (issue #34).

Process-local by design: they reset on restart, and a restart is not evidence that an earlier
incident was resolved. They never hold coordinates, IPs or request data.
"""

import time
from collections.abc import Callable
from datetime import UTC, datetime
from threading import Lock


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
            self.consecutive_failures = 0
            self.last_error = None
            self._last_completed_monotonic = None

    def started(self) -> None:
        with self._lock:
            self.last_started_at = self._clock()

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
