"""Reproducible checks for the spike. Everything runs offline against the fake IdP."""

import base64
import contextlib
import json
import logging
import socket
import threading
import time
from urllib.parse import parse_qsl, urlparse

import httpx
import pytest
from fastapi.testclient import TestClient
from itsdangerous import TimestampSigner

import fake_idp
from app import create_app

SECRET = "spike-session-secret-0123456789abcdef"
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

    server = uvicorn.Server(uvicorn.Config(site, host="127.0.0.1", port=port, log_level="error"))
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    for _ in range(100):
        try:
            httpx.get(f"{base}/.well-known/openid-configuration", timeout=0.5)
            break
        except httpx.HTTPError:
            time.sleep(0.05)
    else:
        raise RuntimeError("fake IdP did not start")
    yield base
    server.should_exit = True
    thread.join(timeout=5)


@pytest.fixture(autouse=True)
def _reset_idp():
    fake_idp.BEHAVIOUR.update(
        {"email": ALLOWED, "email_verified": True, "nonce": "echo", "require_pkce": True}
    )


def make_app(idp_url, *, allowed=None, max_age=12 * 3600, secret=SECRET, now=None):
    return create_app(
        idp_metadata_url=f"{idp_url}/.well-known/openid-configuration",
        session_secret=secret,
        session_max_age=max_age,
        allowed_emails=allowed if allowed is not None else {ALLOWED},
        now=now or (lambda: time.time()),
    )


def do_login(client: TestClient, *, tamper_state=False):
    start = client.get("/ops/auth/login", follow_redirects=False)
    assert start.status_code == 302, start.text
    auth_url = start.headers["location"]
    params = dict(parse_qsl(urlparse(auth_url).query))

    idp = httpx.get(auth_url, follow_redirects=False)
    assert idp.status_code == 302, idp.text
    back = urlparse(idp.headers["location"])
    query = dict(parse_qsl(back.query))
    if tamper_state:
        query["state"] = "forged"
    cb = back.path + "?" + "&".join(f"{k}={v}" for k, v in query.items())
    result = client.get(cb, follow_redirects=False)
    return result, params


def session_cookie(client: TestClient) -> dict:
    raw = TimestampSigner(SECRET).unsign(client.cookies["ops_session"], max_age=12 * 3600)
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
    identity = cookie["identity"]
    assert set(identity) == {"sub", "email", "exp", "login_at"}
    assert identity["email"] == ALLOWED

    raw = client.cookies["ops_session"]
    for secret_material in ("spike-access-token", "spike-refresh-token", "eyJhbGciOi"):
        assert secret_material not in raw

    page = client.get("/ops")
    assert page.status_code == 200 and ALLOWED in page.text
    assert client.get("/ops/").status_code == 200
    assert page.headers["cache-control"] == "no-store"
    api = client.get("/ops/api/status")
    assert api.status_code == 200 and api.json()["operator"] == ALLOWED
    assert api.headers["cache-control"] == "no-store"


def test_the_cookie_is_signed_but_readable_which_is_why_tokens_stay_out(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(client)
    cookie = client.cookies["ops_session"].split(".")[0]
    padded = cookie + "=" * (-len(cookie) % 4)
    payload = base64.urlsafe_b64decode(padded).decode("utf-8", "replace")
    # Anyone holding the cookie can read it: signing proves integrity, not confidentiality.
    assert ALLOWED in payload
    assert "spike-access-token" not in payload


def test_anonymous_html_redirects_and_api_is_json_401(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    page = client.get("/ops", follow_redirects=False)
    assert page.status_code == 302
    assert page.headers["location"].startswith("/ops/auth/login")

    api = client.get("/ops/api/status", follow_redirects=False)
    assert api.status_code == 401
    assert api.headers["content-type"].startswith("application/json")
    assert api.json() == {"error": "UNAUTHENTICATED"}


def test_public_routes_and_sibling_paths(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    assert client.get("/v1/ping").json() == {"status": "ok"}
    assert client.get("/opsX").status_code == 404  # no sibling route inherits the guard
    assert client.get("/ops/api").status_code == 404  # nor is there an unprotected one there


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


def test_session_expires_at_a_fixed_time(idp_url):
    clock = {"t": 1_000_000.0}
    client = TestClient(
        make_app(idp_url, max_age=60, now=lambda: clock["t"]), base_url="https://testserver"
    )
    do_login(client)
    assert client.get("/ops").status_code == 200
    clock["t"] += 61
    assert client.get("/ops/api/status").status_code == 401


def test_logout_clears_the_session(idp_url):
    client = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(client)
    assert client.get("/ops").status_code == 200
    out = client.post("/ops/auth/logout", follow_redirects=False)
    assert out.status_code == 302
    assert client.get("/ops", follow_redirects=False).status_code == 302


def test_removing_an_operator_invalidates_an_existing_session(idp_url):
    allowed = {ALLOWED}
    client = TestClient(make_app(idp_url, allowed=allowed), base_url="https://testserver")
    do_login(client)
    assert client.get("/ops").status_code == 200

    allowed.discard(ALLOWED)  # the app keeps the reference, like a reloaded allowlist would
    assert client.get("/ops", follow_redirects=False).status_code == 302


def test_session_survives_a_restart_with_the_same_key(idp_url):
    first = TestClient(make_app(idp_url), base_url="https://testserver")
    do_login(first)
    cookie = first.cookies["ops_session"]

    second = TestClient(make_app(idp_url), base_url="https://testserver")
    second.cookies.set("ops_session", cookie)
    assert second.get("/ops").status_code == 200

    other_key = TestClient(make_app(idp_url, secret="another-secret-0123456789abcdef"), base_url="https://testserver")
    other_key.cookies.set("ops_session", cookie)
    assert other_key.get("/ops", follow_redirects=False).status_code == 302  # a different key must not validate it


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
            httpx.get(f"http://127.0.0.1:{port}/v1/ping", timeout=0.5)
            break
        except httpx.HTTPError:
            time.sleep(0.05)
    else:
        raise RuntimeError("app did not start")
    return server, thread


def _cookie(response) -> dict:
    # Over plain HTTP the Secure cookie is not stored by httpx, so carry it by hand.
    raw = response.headers.get("set-cookie", "")
    name, _, value = raw.split(";", 1)[0].partition("=")
    return {name: value}


def _login_over_http(base: str, client: httpx.Client) -> httpx.Response:
    start = client.get(f"{base}/ops/auth/login", follow_redirects=False)
    assert start.status_code == 302, start.text
    idp = httpx.get(start.headers["location"], follow_redirects=False)
    assert idp.status_code == 302, idp.text
    back = urlparse(idp.headers["location"])
    return client.get(
        f"{base}{back.path}?{back.query}",
        cookies=_cookie(start),
        follow_redirects=False,
    )


@contextlib.contextmanager
def _server_logs():
    capture = _Capture()
    root = logging.getLogger()
    previous = root.level
    root.setLevel(logging.DEBUG)
    root.addHandler(capture)
    # The test client is not the server: keep its transport logs out of the evidence. `disbled`
    # does not inherit, but a level does, so raise the level on the parent loggers.
    previous_levels = {name: logging.getLogger(name).level for name in ("httpx", "httpcore")}
    for name in previous_levels:
        logging.getLogger(name).setLevel(logging.WARNING)
    try:
        yield capture
    finally:
        root.removeHandler(capture)
        root.setLevel(previous)
        for name, level in previous_levels.items():
            logging.getLogger(name).setLevel(level)


def test_production_logging_leaves_no_email_code_or_token(idp_url):
    """Access logs off, as in Docker: the server may log reason codes, never identity or codes."""
    app = make_app(idp_url)
    port = _free_port()
    base = f"http://127.0.0.1:{port}"
    with _server_logs() as capture:
        server, thread = _run_real_server(app, port, access_log=False)
        try:
            with httpx.Client() as client:
                logged_in = _login_over_http(base, client)
                assert logged_in.status_code == 302
                session = _cookie(logged_in)
                assert client.get(f"{base}/ops", cookies=session).status_code == 200

                # A refused login, different identity, its own session.
                fake_idp.BEHAVIOUR["email"] = "stranger@example.invalid"
                with httpx.Client() as other:
                    denied = _login_over_http(base, other)
                    assert denied.status_code == 403
                    assert denied.json() == {"error": "NOT_ALLOWED"}

                # Revocation: remove the allowed address and reuse the existing session.
                fake_idp.BEHAVIOUR["email"] = ALLOWED
                app.state.allowed.clear()
                revoked = client.get(f"{base}/ops", cookies=session, follow_redirects=False)
                assert revoked.status_code == 302
        finally:
            server.should_exit = True
            thread.join(timeout=5)

    log = "\n".join(capture.lines)
    assert "ops login denied: NOT_ALLOWED" in log  # the refusal ran and logged a reason code
    assert "ops session rejected: NOT_ALLOWED" in log  # and so did the revocation path
    for forbidden in (ALLOWED, "stranger@example.invalid", "code-", "state=", "spike-access-token"):
        assert forbidden not in log, f"{forbidden!r} leaked into server logs"
