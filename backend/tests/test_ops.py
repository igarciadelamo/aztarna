"""Offline checks for the private /ops console: auth, session, fail-closed, status and logs."""

import base64
import contextlib
import json
import logging
import socket
import threading
import time
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urlparse

import fake_idp
import httpx2
import pytest
from fastapi.testclient import TestClient
from itsdangerous import TimestampSigner

from aztarna import main, operations, ops, weather
from aztarna.forecast import build_forecast
from aztarna.sources import satellites

SECRET = "test-session-secret-0123456789abcdef"
ALLOWED = "ops@example.invalid"


def _free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@pytest.fixture(scope="session")
def idp_url():
    port = _free_port()
    base = f"http://127.0.0.1:{port}"
    site = fake_idp.make_idp(base)
    import uvicorn

    server = uvicorn.Server(
        uvicorn.Config(site, host="127.0.0.1", port=port, log_level="error", access_log=False)
    )
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    for _ in range(100):
        try:
            httpx2.get(f"{base}/.well-known/openid-configuration", timeout=0.5)
            break
        except httpx2.HTTPError:
            time.sleep(0.05)
    else:
        raise RuntimeError("fake IdP did not start")
    yield base
    server.should_exit = True
    thread.join(timeout=5)


@pytest.fixture(autouse=True)
def _reset_idp():
    fake_idp.BEHAVIOUR.update(
        {
            "email": ALLOWED,
            "email_verified": True,
            "nonce": "echo",
            "id_token": "normal",
            "require_pkce": True,
        }
    )


def settings_env(idp_url: str, **overrides: str) -> dict[str, str]:
    values = {
        "AZTARNA_OPS_SESSION_SECRET": SECRET,
        "AZTARNA_OPS_CLIENT_ID": "test-client",
        "AZTARNA_OPS_CLIENT_SECRET": "test-secret",
        "AZTARNA_OPS_ALLOWED_EMAILS": ALLOWED,
        "AZTARNA_OPS_PUBLIC_URL": "https://testserver",
        "AZTARNA_OPS_METADATA_URL": f"{idp_url}/.well-known/openid-configuration",
    }
    values.update(overrides)
    return values


def make_app(
    idp_url: str,
    *,
    allowed: set[str] | None = None,
    max_age: int = 12 * 3600,
    secret: str = SECRET,
    now=None,
    public_url: str = "https://testserver",
):
    env = settings_env(
        idp_url,
        AZTARNA_OPS_SESSION_SECRET=secret,
        AZTARNA_OPS_PUBLIC_URL=public_url,
    )
    if allowed is not None:
        env["AZTARNA_OPS_ALLOWED_EMAILS"] = ",".join(sorted(allowed))
    return main.build_app(env, ops_now=now or time.time, ops_session_max_age=max_age)


def do_login(client: TestClient, *, tamper_state: bool = False, login_url="/ops/auth/login"):
    start = client.get(login_url, follow_redirects=False)
    assert start.status_code == 302, start.text
    auth_url = start.headers["location"]
    params = dict(parse_qsl(urlparse(auth_url).query))

    idp = httpx2.get(auth_url, follow_redirects=False)
    assert idp.status_code == 302, idp.text
    back = urlparse(idp.headers["location"])
    query = dict(parse_qsl(back.query))
    if tamper_state:
        query["state"] = "forged"
    callback = back.path + "?" + urlencode(query)
    result = client.get(callback, follow_redirects=False)
    return result, params


def session_cookie(client: TestClient, secret: str = SECRET) -> dict:
    raw = TimestampSigner(secret).unsign(client.cookies["ops_session"], max_age=12 * 3600)
    return json.loads(base64.b64decode(raw))


def test_login_redirect_delegates_state_nonce_and_pkce(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    _, params = do_login(client)
    assert params["response_type"] == "code"
    assert params["state"]
    assert params["nonce"]
    assert params["code_challenge_method"] == "S256"
    assert params["code_challenge"] and len(params["code_challenge"]) >= 43
    assert params["scope"].split() == ["openid", "email", "profile"]


def test_callback_creates_a_session_with_identity_only(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 302 and result.headers["location"] == "/ops"

    cookie = session_cookie(client)
    assert set(cookie) == {"sub", "email", "exp", "login_at"}
    assert cookie["email"] == ALLOWED

    raw = client.cookies["ops_session"]
    for secret_material in ("fake-access-token", "fake-refresh-token", "eyJhbGciOi"):
        assert secret_material not in raw

    cookie_header = result.headers["set-cookie"].lower()
    assert "httponly" in cookie_header
    assert "samesite=lax" in cookie_header
    assert "secure" in cookie_header
    assert "max-age=43200" in cookie_header

    page = client.get("/ops")
    assert page.status_code == 200
    assert page.headers["cache-control"] == "no-store"
    assert client.get("/ops/").status_code == 200
    api = client.get("/ops/api/status")
    assert api.status_code == 200
    assert api.headers["cache-control"] == "no-store"
    assert ALLOWED not in api.text


def test_console_page_is_the_operational_dashboard(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(client)
    page = client.get("/ops")
    assert page.status_code == 200
    assert page.headers["cache-control"] == "no-store"
    assert "default-src 'none'" in page.headers["content-security-policy"]
    assert page.headers["x-content-type-options"] == "nosniff"
    assert page.headers["x-frame-options"] == "DENY"
    assert page.headers["referrer-policy"] == "no-referrer"
    html = page.text
    assert page.text == client.get("/ops/").text
    assert "Aztarna operations" in html
    for element_id in (
        "hero-status",
        "metric-started",
        "sources",
        "weather",
        "forecast",
        "tle",
        "events",
    ):
        assert f'id="{element_id}"' in html
    assert "/ops/api/status" in html
    assert "/ops/auth/logout" in html
    assert "/about/privacy" in html
    assert "/about/terms" in html
    assert "response.status === 401" in html
    assert "/ops/auth/login?rd=/ops" in html
    assert ALLOWED not in html
    assert "http://" not in html and "https://" not in html


def test_login_returns_to_the_requested_ops_path(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    page = client.get("/ops/", follow_redirects=False)
    assert page.status_code == 302
    assert "rd=%2Fops%2F" in page.headers["location"]

    result, _ = do_login(client, login_url=page.headers["location"])
    assert result.status_code == 302 and result.headers["location"] == "/ops/"


def test_allowlist_comparison_is_case_insensitive(idp_url):
    fake_idp.BEHAVIOUR["email"] = ALLOWED.upper()
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 302
    assert session_cookie(client)["email"] == ALLOWED


def test_open_redirects_in_rd_are_refused():
    assert ops._safe_redirect("//evil.example") == "/ops"
    assert ops._safe_redirect("https://evil.example") == "/ops"
    assert ops._safe_redirect("/ops/") == "/ops/"


def test_the_cookie_is_signed_but_readable_which_is_why_tokens_stay_out(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(client)
    cookie = client.cookies["ops_session"].split(".")[0]
    padded = cookie + "=" * (-len(cookie) % 4)
    payload = base64.urlsafe_b64decode(padded).decode("utf-8", "replace")
    # Anyone holding the cookie can read it: signing proves integrity, not confidentiality.
    assert ALLOWED in payload
    assert "fake-access-token" not in payload


def test_anonymous_html_redirects_and_api_is_json_401(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    for path in ("/ops", "/ops/"):
        page = client.get(path, follow_redirects=False)
        assert page.status_code == 302
        assert page.headers["location"].startswith("/ops/auth/login")

    api = client.get("/ops/api/status", follow_redirects=False)
    assert api.status_code == 401
    assert api.headers["content-type"].startswith("application/json")
    assert api.headers["cache-control"] == "no-store"
    assert api.json() == {"error": "UNAUTHENTICATED"}


def test_private_routes_are_guarded_by_structure_not_by_a_path_prefix():
    private = {route.path: route for route in ops.ops_router.routes}
    assert set(private) == {"/ops", "/ops/", "/ops/api/status"}
    for route in private.values():
        calls = [dependency.call for dependency in route.dependant.dependencies]
        assert ops.require_operator in calls

    for route in ops.ops_auth_router.routes:
        calls = [dependency.call for dependency in route.dependant.dependencies]
        assert ops.require_operator not in calls


def test_sibling_and_trailing_slash_paths_do_not_skip_the_guard(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    for path in ("/opsX", "/opsX/", "/ops/api", "/ops/api/", "/ops/unknown", "/ops/auth/unknown"):
        assert client.get(path, follow_redirects=False).status_code == 404

    # A slash redirect is not a bypass: it only points at the guarded route, which then refuses.
    slash = client.get("/ops/api/status/", follow_redirects=False)
    assert slash.status_code in (307, 401)
    if slash.status_code == 307:
        assert client.get("/ops/api/status/", follow_redirects=True).status_code == 401


def test_public_routes_are_unchanged_when_the_console_is_enabled(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    assert client.get("/health").json() == {
        "status": "degraded",
        "tle_age_hours": None,
        "weather_budget_left": 300,
    }
    assert client.get("/v1/app-version", params={"version_code": 1}).status_code == 200
    assert client.get("/v1/sky-forecast", params={"lat": 40.4, "lon": -3.7}).status_code == 200
    paths = client.get("/openapi.json").json()["paths"]
    assert all(not path.startswith("/ops") for path in paths)


@pytest.mark.parametrize("missing", ops.REQUIRED)
def test_missing_configuration_leaves_ops_at_404(missing):
    env = settings_env("http://127.0.0.1:9")
    env.pop(missing)
    app = main.build_app(env)
    client = TestClient(app)

    assert client.get("/ops").status_code == 404
    assert client.get("/ops/auth/login").status_code == 404
    assert client.get("/ops/api/status").status_code == 404
    assert not hasattr(app.state, "ops")
    assert client.get("/health").status_code == 200
    assert client.get("/v1/app-version", params={"version_code": 1}).status_code == 200


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("AZTARNA_OPS_SESSION_SECRET", "short"),
        ("AZTARNA_OPS_ALLOWED_EMAILS", ""),
        ("AZTARNA_OPS_ALLOWED_EMAILS", "not-an-email"),
        ("AZTARNA_OPS_PUBLIC_URL", "not a url"),
        ("AZTARNA_OPS_METADATA_URL", "not a url"),
    ],
)
def test_invalid_configuration_leaves_ops_at_404(key, value):
    env = settings_env("http://127.0.0.1:9", **{key: value})
    app = main.build_app(env)
    client = TestClient(app)
    assert client.get("/ops").status_code == 404
    assert client.get("/ops/auth/login").status_code == 404


def test_unverified_email_is_refused(idp_url):
    fake_idp.BEHAVIOUR["email_verified"] = False
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 403
    assert result.json() == {"error": "UNVERIFIED_EMAIL"}
    assert "ops_session" not in client.cookies


def test_email_outside_the_allowlist_is_refused(idp_url):
    fake_idp.BEHAVIOUR["email"] = "stranger@example.invalid"
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 403
    assert result.json() == {"error": "NOT_ALLOWED"}


@pytest.mark.parametrize("mode", ["wrong", "missing"])
def test_bad_nonce_is_refused(idp_url, mode):
    fake_idp.BEHAVIOUR["nonce"] = mode
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 403
    assert result.json() == {"error": "AUTH_FAILED"}


def test_forged_state_is_refused(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client, tamper_state=True)
    assert result.status_code == 403
    assert result.json() == {"error": "AUTH_FAILED"}


def test_identity_is_not_taken_without_a_verified_id_token(idp_url):
    fake_idp.BEHAVIOUR["id_token"] = "omit"
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    result, _ = do_login(client)
    assert result.status_code == 403
    assert result.json() == {"error": "AUTH_FAILED"}
    assert "ops_session" not in client.cookies


def test_session_expires_at_a_fixed_time_without_sliding(idp_url):
    clock = {"t": 1_000_000.0}
    client = TestClient(
        make_app(idp_url, max_age=60, now=lambda: clock["t"]), base_url="https://testserver"
    )
    do_login(client)
    assert client.get("/ops").status_code == 200
    clock["t"] += 30
    assert client.get("/ops").status_code == 200  # activity does not extend it
    clock["t"] += 31
    assert client.get("/ops/api/status").status_code == 401


def test_logout_clears_the_session(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(client)
    assert client.get("/ops").status_code == 200
    out = client.post("/ops/auth/logout", follow_redirects=False)
    assert out.status_code == 302
    assert client.get("/ops", follow_redirects=False).status_code == 302


def test_removing_an_operator_invalidates_an_existing_session(idp_url):
    app = make_app(idp_url)
    client = TestClient(app, base_url="https://testserver")
    do_login(client)
    assert client.get("/ops").status_code == 200

    app.state.ops.settings.allowed_emails.clear()
    assert client.get("/ops", follow_redirects=False).status_code == 302


def test_session_survives_a_restart_with_the_same_key(idp_url):
    first = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(first)
    cookie = first.cookies["ops_session"]

    second = TestClient(make_app(idp_url), base_url="https://testserver")
    second.cookies.set("ops_session", cookie)
    assert second.get("/ops").status_code == 200

    other_key = TestClient(
        make_app(idp_url, secret="another-secret-0123456789abcdef0"),
        base_url="https://testserver",
    )
    other_key.cookies.set("ops_session", cookie)
    assert other_key.get("/ops", follow_redirects=False).status_code == 302


def test_status_reports_sources_weather_tle_runtime_and_events(idp_url, monkeypatch, heartbeat):
    monkeypatch.delenv("AZTARNA_IMAGE_SHA", raising=False)
    scheduler, _ = heartbeat
    scheduler.started("startup")
    scheduler.completed()

    path = satellites.tle_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text((Path(__file__).parent / "stations.tle").read_text())

    class ZeroSource:
        def events(self, *_):
            return []

    class BrokenSource:
        def events(self, *_):
            raise RuntimeError("upstream down")

    build_forecast(40.4, -3.7, [ZeroSource(), BrokenSource()], now=datetime.now(UTC))

    weather._cache[(1.0, 2.0)] = (time.time(), {})
    weather._budget.update(hour_start=time.time(), used=7)

    app = make_app(idp_url)
    client = TestClient(app, base_url="https://testserver")
    do_login(client)
    body = client.get("/ops/api/status").json()

    assert set(body) == {
        "generated_at",
        "health",
        "runtime",
        "sources",
        "weather",
        "forecast_cache",
        "tle",
        "events",
    }
    assert body["health"] == client.get("/health").json()
    assert body["runtime"]["image_sha"] == "unknown"
    assert body["runtime"]["uptime_seconds"] >= 0
    assert body["runtime"]["started_at"]

    sources = {source["name"]: source for source in body["sources"]}
    assert sources["ZeroSource"]["last_outcome"] == "OK"
    assert sources["ZeroSource"]["last_event_count"] == 0
    assert sources["BrokenSource"]["last_outcome"] == "FAILED"
    assert sources["BrokenSource"]["consecutive_failures"] == 1
    assert sources["BrokenSource"]["last_error"] == "RuntimeError"
    assert sources["SkySource"]["last_outcome"] == "NEVER"

    budget = body["weather"]["budget"]
    assert (budget["limit"], budget["used"], budget["remaining"]) == (300, 7, 293)
    assert budget["reset_at"]
    assert body["weather"]["cache"]["fresh"] == 1
    assert body["weather"]["last_outcome"] in {"UNKNOWN", "STALE_CACHE", "FRESH_CACHE"}

    assert set(body["forecast_cache"]) == {"hits", "misses", "maxsize", "currsize"}
    assert body["tle"]["heartbeat"]["last_origin"] == "startup"
    assert body["tle"]["heartbeat"]["last_completed_at"]
    assert body["tle"]["max_age_days"] == 7
    assert body["tle"]["stale_after_hours"] == main.TLE_STALE_HOURS
    assert {satellite["norad_id"] for satellite in body["tle"]["satellites"]} == {25544, 48274}
    assert body["events"]


def test_status_reports_the_configured_image_sha(idp_url, monkeypatch):
    monkeypatch.setenv("AZTARNA_IMAGE_SHA", "0123456789abcdef")
    app = make_app(idp_url)
    client = TestClient(app, base_url="https://testserver")
    do_login(client)
    assert client.get("/ops/api/status").json()["runtime"]["image_sha"] == "0123456789abcdef"


def test_status_reads_never_trigger_downloads_forecasts_or_fetches(idp_url, monkeypatch):
    app = make_app(idp_url)
    client = TestClient(app, base_url="https://testserver")
    do_login(client)

    def forbidden(*_args, **_kwargs):
        raise AssertionError("status must be read-only")

    monkeypatch.setattr(satellites, "start_refresh", forbidden)
    monkeypatch.setattr(weather, "fetch", forbidden)
    monkeypatch.setattr(main, "build_forecast", forbidden)
    assert client.get("/ops/api/status").status_code == 200


def test_tle_epochs_report_age_and_the_seven_day_cutoff():
    path = satellites.tle_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text((Path(__file__).parent / "stations.tle").read_text())

    epochs = satellites.tle_epochs(datetime(2026, 12, 28, tzinfo=UTC))
    assert [item["norad_id"] for item in epochs] == [25544, 48274]
    assert all(item["stale"] for item in epochs)
    assert all(item["age_days"] > 7 for item in epochs)


def test_tle_epochs_without_a_file_are_empty():
    assert satellites.tle_epochs() == []


def test_weather_status_reports_aggregates_without_cache_keys():
    weather._cache[(123.4, 56.7)] = (time.time(), {})
    weather._budget.update(hour_start=time.time(), used=5)

    body = weather.status_snapshot()
    assert body["budget"]["used"] == 5
    assert body["budget"]["remaining"] == 295
    assert body["budget"]["reset_at"]
    assert body["cache"] == {"entries": 1, "fresh": 1, "stale": 0}
    assert "123.4" not in json.dumps(body)
    assert "56.7" not in json.dumps(body)


def test_event_ring_deduplicates_and_stays_bounded():
    for _ in range(3):
        operations.events.record("auth", "LOGIN_OK")
    operations.events.record("weather", "BUDGET_DENIED")

    snapshot = operations.events.snapshot()
    assert snapshot[0]["code"] == "BUDGET_DENIED"
    assert snapshot[1]["code"] == "LOGIN_OK"
    assert snapshot[1]["count"] == 3

    for index in range(100):
        operations.events.record("test", f"EVENT_{index}")
    assert len(operations.events.snapshot()) == 50


class _Capture(logging.Handler):
    def __init__(self):
        super().__init__()
        self.lines: list[str] = []

    def emit(self, record):
        self.lines.append(record.getMessage())


def _run_real_server(app, port: int, *, access_log: bool):
    """A real uvicorn, not TestClient, so the server's own logging is what gets captured."""
    import uvicorn

    config = uvicorn.Config(
        app, host="127.0.0.1", port=port, log_level="info", access_log=access_log, log_config=None
    )
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    for _ in range(100):
        try:
            httpx2.get(f"http://127.0.0.1:{port}/health", timeout=0.5)
            break
        except httpx2.HTTPError:
            time.sleep(0.05)
    else:
        raise RuntimeError("app did not start")
    return server, thread


def _cookie(response) -> dict:
    raw = response.headers.get("set-cookie", "")
    name, _, value = raw.split(";", 1)[0].partition("=")
    return {name: value}


def _login_over_http(base: str, client: httpx2.Client) -> httpx2.Response:
    start = client.get(f"{base}/ops/auth/login", follow_redirects=False)
    assert start.status_code == 302, start.text
    idp = httpx2.get(start.headers["location"], follow_redirects=False)
    assert idp.status_code == 302, idp.text
    back = urlparse(idp.headers["location"])
    for name, value in _cookie(start).items():
        client.cookies.set(name, value)
    return client.get(f"{base}{back.path}?{back.query}", follow_redirects=False)


@contextlib.contextmanager
def _server_logs():
    capture = _Capture()
    root = logging.getLogger()
    previous = root.level
    root.setLevel(logging.INFO)
    root.addHandler(capture)
    # The test client and Authlib are not the server: keep their transport logs out of the evidence.
    excluded = ("httpx2", "httpcore2", "authlib")
    previous_levels = {name: logging.getLogger(name).level for name in excluded}
    for name in previous_levels:
        logging.getLogger(name).setLevel(logging.WARNING)
    try:
        yield capture
    finally:
        root.removeHandler(capture)
        root.setLevel(previous)
        for name, level in previous_levels.items():
            logging.getLogger(name).setLevel(level)


def test_production_logging_leaves_no_email_code_state_or_token(idp_url):
    """Access logs off, as in Docker: the server may log reason codes, never identity or codes."""
    port = _free_port()
    base = f"http://127.0.0.1:{port}"
    app = main.build_app(settings_env(idp_url, AZTARNA_OPS_PUBLIC_URL=base))

    with _server_logs() as capture:
        server, thread = _run_real_server(app, port, access_log=False)
        try:
            with httpx2.Client() as client:
                logged_in = _login_over_http(base, client)
                assert logged_in.status_code == 302
                for name, value in _cookie(logged_in).items():
                    client.cookies.set(name, value)
                assert client.get(f"{base}/ops").status_code == 200

                # A refused login, different identity, its own session.
                fake_idp.BEHAVIOUR["email"] = "stranger@example.invalid"
                with httpx2.Client() as other:
                    denied = _login_over_http(base, other)
                    assert denied.status_code == 403
                    assert denied.json() == {"error": "NOT_ALLOWED"}

                # Revocation: remove the allowed address and reuse the existing session.
                fake_idp.BEHAVIOUR["email"] = ALLOWED
                app.state.ops.settings.allowed_emails.clear()
                revoked = client.get(f"{base}/ops", follow_redirects=False)
                assert revoked.status_code == 302
        finally:
            server.should_exit = True
            thread.join(timeout=5)

    log = "\n".join(capture.lines)
    assert "ops login denied: NOT_ALLOWED" in log
    assert "ops session rejected: NOT_ALLOWED" in log
    assert "GET /ops" not in log  # access logs are off
    for forbidden in (
        ALLOWED,
        "stranger@example.invalid",
        "code-",
        "state=",
        "fake-access-token",
        "eyJhbGciOi",
    ):
        assert forbidden not in log, f"{forbidden!r} leaked into server logs"
