"""Private operations console: OIDC login, signed session and read-only status.

The contract is `backend/docs/ops-console-auth.md` (decision B). Authlib owns state, nonce and
PKCE; the session keeps only identity and no token of any kind. When the configuration is missing
or invalid the routers are not registered at all, so `/ops` stays a 404: there is no partial mode
and no "skip auth" switch.
"""

import logging
import os
import time
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlencode, urlparse

from authlib.integrations.starlette_client import OAuth
from fastapi import APIRouter, Depends, FastAPI, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse
from starlette.middleware.sessions import SessionMiddleware

from aztarna import operations, ops_status

log = logging.getLogger("aztarna.ops")

GOOGLE_DISCOVERY = "https://accounts.google.com/.well-known/openid-configuration"
SESSION_MAX_AGE_S = 12 * 3600
SESSION_COOKIE = "ops_session"
NO_STORE = {"Cache-Control": "no-store"}
OPS_PAGE_HEADERS = {
    "Cache-Control": "no-store",
    "Content-Security-Policy": (
        "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
        "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
    ),
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
}
REQUIRED = (
    "AZTARNA_OPS_SESSION_SECRET",
    "AZTARNA_OPS_CLIENT_ID",
    "AZTARNA_OPS_CLIENT_SECRET",
    "AZTARNA_OPS_ALLOWED_EMAILS",
    "AZTARNA_OPS_PUBLIC_URL",
)


class OpsConfigError(Exception):
    """A reason code, never a configuration value."""


class OpsAuthRequired(Exception):
    def __init__(self, *, api: bool) -> None:
        self.api = api


@dataclass(frozen=True)
class OpsSettings:
    session_secret: str
    client_id: str
    client_secret: str
    allowed_emails: set[str]
    public_url: str
    metadata_url: str

    def is_allowed(self, email: str) -> bool:
        candidate = email.strip().lower()
        return bool(candidate) and candidate in {
            allowed.strip().lower() for allowed in self.allowed_emails
        }


class OpsRuntime:
    def __init__(
        self,
        settings: OpsSettings,
        oauth: OAuth,
        *,
        now=time.time,
        session_max_age: int = SESSION_MAX_AGE_S,
    ) -> None:
        self.settings = settings
        self.oauth = oauth
        self.now = now
        self.session_max_age = session_max_age

    def current_identity(self, request: Request) -> tuple[dict | None, str | None]:
        """The session identity when unexpired and allowed; clears the cookie otherwise."""
        session = request.session
        email = session.get("email")
        if not email:
            return None, None
        if int(session.get("exp", 0)) <= self.now():
            session.clear()
            return None, "EXPIRED"
        if not self.settings.is_allowed(email):
            session.clear()
            return None, "NOT_ALLOWED"
        return {key: session.get(key) for key in ("sub", "email", "exp", "login_at")}, None


def load_settings(environ: Mapping[str, str]) -> OpsSettings:
    missing = [name for name in REQUIRED if not environ.get(name, "").strip()]
    if missing:
        raise OpsConfigError("MISSING_CONFIG")

    session_secret = environ["AZTARNA_OPS_SESSION_SECRET"].strip()
    if len(session_secret.encode()) < 32:
        raise OpsConfigError("INVALID_SESSION_SECRET")

    allowed = {
        email.strip().lower()
        for email in environ["AZTARNA_OPS_ALLOWED_EMAILS"].split(",")
        if email.strip()
    }
    if not allowed or any("@" not in email for email in allowed):
        raise OpsConfigError("INVALID_ALLOWLIST")

    public_url = environ["AZTARNA_OPS_PUBLIC_URL"].strip().rstrip("/")
    parsed = urlparse(public_url)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise OpsConfigError("INVALID_PUBLIC_URL")

    metadata_url = environ.get("AZTARNA_OPS_METADATA_URL", "").strip() or GOOGLE_DISCOVERY
    metadata = urlparse(metadata_url)
    if metadata.scheme not in {"http", "https"} or not metadata.netloc:
        raise OpsConfigError("INVALID_METADATA_URL")

    return OpsSettings(
        session_secret=session_secret,
        client_id=environ["AZTARNA_OPS_CLIENT_ID"].strip(),
        client_secret=environ["AZTARNA_OPS_CLIENT_SECRET"].strip(),
        allowed_emails=allowed,
        public_url=public_url,
        metadata_url=metadata_url,
    )


def _safe_redirect(value: str | None) -> str:
    if value and value.startswith("/") and not value.startswith("//") and "\\" not in value:
        return value
    return "/ops"


async def _auth_required(request: Request, exc: OpsAuthRequired):
    if exc.api:
        return JSONResponse({"error": "UNAUTHENTICATED"}, status_code=401, headers=NO_STORE)
    query = urlencode({"rd": request.url.path})
    return RedirectResponse(f"/ops/auth/login?{query}", status_code=302, headers=NO_STORE)


async def require_operator(request: Request) -> None:
    """Single authorization dependency mounted on the private routers."""
    runtime: OpsRuntime = request.app.state.ops
    identity, reason = runtime.current_identity(request)
    if identity is None:
        if reason:
            log.info("ops session rejected: %s", reason)
            operations.events.record("auth", f"SESSION_{reason}")
        raise OpsAuthRequired(api=request.url.path.startswith("/ops/api"))
    request.state.operator = identity


ops_router = APIRouter(
    prefix="/ops",
    dependencies=[Depends(require_operator)],
    include_in_schema=False,
)
ops_auth_router = APIRouter(prefix="/ops/auth", include_in_schema=False)


@ops_router.get("", response_class=HTMLResponse)
@ops_router.get("/", response_class=HTMLResponse)
def console(_: Request) -> HTMLResponse:
    html = (Path(__file__).parent / "ops.html").read_text(encoding="utf-8")
    return HTMLResponse(html, headers=OPS_PAGE_HEADERS)


@ops_router.get("/api/status")
def status() -> JSONResponse:
    return JSONResponse(ops_status.snapshot(), headers=NO_STORE)


def _deny(request: Request, code: str) -> JSONResponse:
    request.session.clear()
    log.info("ops login denied: %s", code)
    operations.events.record("auth", f"LOGIN_{code}")
    return JSONResponse({"error": code}, status_code=403, headers=NO_STORE)


@ops_auth_router.get("/login")
async def login(request: Request):
    runtime: OpsRuntime = request.app.state.ops
    identity, _ = runtime.current_identity(request)
    if identity is not None:
        return RedirectResponse(
            _safe_redirect(request.query_params.get("rd")), status_code=302, headers=NO_STORE
        )

    request.session["rd"] = _safe_redirect(request.query_params.get("rd"))
    redirect_uri = f"{runtime.settings.public_url}/ops/auth/callback"
    try:
        response = await runtime.oauth.idp.authorize_redirect(request, redirect_uri)
        response.headers.update(NO_STORE)
        return response
    except Exception as exc:  # noqa: BLE001 - Authlib/network failures all mean "try later"
        request.session.clear()
        operations.events.record("auth", "LOGIN_UNAVAILABLE")
        log.warning("ops login unavailable: %s", type(exc).__name__)
        return JSONResponse({"error": "LOGIN_UNAVAILABLE"}, status_code=503, headers=NO_STORE)


@ops_auth_router.get("/callback")
async def callback(request: Request):
    runtime: OpsRuntime = request.app.state.ops
    try:
        token = await runtime.oauth.idp.authorize_access_token(request)
    except Exception:  # noqa: BLE001 - state, nonce, PKCE or token exchange all deny the same way
        return _deny(request, "AUTH_FAILED")

    claims = token.get("userinfo")  # only present when Authlib verified the id_token and nonce
    if not claims:
        return _deny(request, "AUTH_FAILED")

    email = str(claims.get("email", "")).strip().lower()
    if not email:
        return _deny(request, "NO_EMAIL")
    if claims.get("email_verified") is not True:
        return _deny(request, "UNVERIFIED_EMAIL")
    if not runtime.settings.is_allowed(email):
        return _deny(request, "NOT_ALLOWED")

    rd = _safe_redirect(request.session.get("rd"))
    now = int(runtime.now())
    request.session.clear()
    request.session.update(
        {
            "sub": str(claims.get("sub", "")),
            "email": email,
            "exp": now + runtime.session_max_age,
            "login_at": now,
        }
    )
    operations.events.record("auth", "LOGIN_OK")
    return RedirectResponse(rd, status_code=302, headers=NO_STORE)


@ops_auth_router.post("/logout")
def logout(request: Request):
    request.session.clear()
    operations.events.record("auth", "LOGOUT")
    return RedirectResponse("/ops", status_code=302, headers=NO_STORE)


def install_ops(
    app: FastAPI,
    environ: Mapping[str, str] | None = None,
    *,
    now=time.time,
    session_max_age: int = SESSION_MAX_AGE_S,
) -> bool:
    """Register the console when its configuration is complete and valid; otherwise leave 404."""
    try:
        settings = load_settings(os.environ if environ is None else environ)
    except OpsConfigError as exc:
        log.warning("ops console disabled: %s", exc)
        return False

    oauth = OAuth()
    oauth.register(
        name="idp",
        server_metadata_url=settings.metadata_url,
        client_id=settings.client_id,
        client_secret=settings.client_secret,
        client_kwargs={"scope": "openid email profile", "code_challenge_method": "S256"},
    )

    app.state.ops = OpsRuntime(settings, oauth, now=now, session_max_age=session_max_age)
    app.add_middleware(
        SessionMiddleware,
        secret_key=settings.session_secret,
        session_cookie=SESSION_COOKIE,
        max_age=session_max_age,
        same_site="lax",
        https_only=urlparse(settings.public_url).scheme == "https",
    )
    app.add_exception_handler(OpsAuthRequired, _auth_required)
    app.include_router(ops_router)
    app.include_router(ops_auth_router)
    log.info("ops console enabled")
    return True
