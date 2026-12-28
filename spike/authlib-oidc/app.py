"""Spike: OIDC login for /ops inside FastAPI, with Authlib and Starlette sessions.

Not imported by the product. Its only job is to prove the integration and the session policy
described in ``backend/docs/ops-console-auth.md``, so #32 implements something already exercised.

Policy under test:

* Authlib owns state, nonce and PKCE; the flow never talks to the provider by hand.
* The session keeps the minimum identity (sub, email, exp) and no token of any kind.
* The cookie is signed, not encrypted, so nothing secret may live in it.
* The lifetime is fixed from login (no sliding renewal): past it, sign in again.
* Every request re-checks the allowlist, so removing an operator takes effect on the next request.
"""

import logging
import os
import time
from datetime import UTC, datetime

from authlib.integrations.starlette_client import OAuth
from fastapi import FastAPI, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse
from starlette.middleware.sessions import SessionMiddleware

log = logging.getLogger("aztarna.ops")

def _now() -> float:
    return time.time()


def create_app(
    *,
    idp_metadata_url: str,
    client_id: str = "spike-client",
    client_secret: str = "spike-secret",
    session_secret: str,
    session_max_age: int = 12 * 3600,
    allowed_emails: set[str] | None = None,
    now=_now,
) -> FastAPI:
    # Kept by reference on purpose: a test replaces the reloaded allowlist, like a real reload would.
    allowed = allowed_emails if allowed_emails is not None else set()

    def is_allowed(email: str) -> bool:
        return any(candidate.lower() == email for candidate in allowed)

    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
    app.state.allowed = allowed
    app.add_middleware(
        SessionMiddleware,
        secret_key=session_secret,
        session_cookie="ops_session",
        max_age=session_max_age,
        same_site="lax",
        https_only=True,
    )

    oauth = OAuth()
    oauth.register(
        name="idp",
        server_metadata_url=idp_metadata_url,
        client_id=client_id,
        client_secret=client_secret,
        client_kwargs={"scope": "openid email profile", "code_challenge_method": "S256"},
    )

    def session_identity(request: Request) -> dict | None:
        """Return the identity when the session is valid, allowed and unexpired."""
        identity = request.session.get("identity")
        if not identity:
            return None
        if identity.get("exp", 0) <= now():
            request.session.clear()
            log.info("ops session rejected: EXPIRED")
            return None
        if not is_allowed(identity.get("email", "")):  # revocation applies on the next request
            request.session.clear()
            log.info("ops session rejected: NOT_ALLOWED")
            return None
        return identity

    def deny(request: Request, code: str):
        if request.url.path.startswith("/ops/api/"):
            return JSONResponse({"error": code}, status_code=401, headers={"Cache-Control": "no-store"})
        return RedirectResponse(f"/ops/auth/login?rd={request.url.path}", status_code=302)

    @app.get("/ops/auth/login", name="login")
    async def login(request: Request):
        redirect_uri = str(request.url_for("callback"))
        return await oauth.idp.authorize_redirect(request, redirect_uri)

    @app.get("/ops/auth/callback", name="callback")
    async def callback(request: Request):
        try:
            token = await oauth.idp.authorize_access_token(request)
        except Exception:
            # state, nonce or PKCE verification failed inside Authlib: no session, no detail leak
            return JSONResponse({"error": "AUTH_FAILED"}, status_code=403)
        claims = token.get("userinfo") or {}
        email = str(claims.get("email", "")).lower()
        if not email:
            log.info("ops login denied: NO_EMAIL")
            return JSONResponse({"error": "NO_EMAIL"}, status_code=403)
        if claims.get("email_verified") is not True:
            log.info("ops login denied: UNVERIFIED_EMAIL")
            return JSONResponse({"error": "UNVERIFIED_EMAIL"}, status_code=403)
        if not is_allowed(email):
            log.info("ops login denied: NOT_ALLOWED")
            return JSONResponse({"error": "NOT_ALLOWED"}, status_code=403)
        request.session.clear()  # drop Authlib's transient state/verifier too
        request.session["identity"] = {
            "sub": claims.get("sub", ""),
            "email": email,
            "exp": int(now() + session_max_age),
            "login_at": int(now()),
        }
        return RedirectResponse("/ops", status_code=302)

    @app.post("/ops/auth/logout")
    def logout(request: Request):
        request.session.clear()
        return RedirectResponse("/ops", status_code=302)

    @app.get("/ops", response_class=HTMLResponse)
    @app.get("/ops/", response_class=HTMLResponse)
    def console(request: Request):
        identity = session_identity(request)
        if identity is None:
            return deny(request, "UNAUTHENTICATED")
        return HTMLResponse(
            f"<h1>ops</h1><p>operator: {identity['email']}</p>",
            headers={"Cache-Control": "no-store"},
        )

    @app.get("/ops/api/status")
    def status(request: Request):
        identity = session_identity(request)
        if identity is None:
            return deny(request, "UNAUTHENTICATED")
        return JSONResponse(
            {"operator": identity["email"], "generated_at": datetime.now(UTC).isoformat()},
            headers={"Cache-Control": "no-store"},
        )

    @app.get("/v1/ping")
    def public():
        return {"status": "ok"}

    return app


if __name__ == "__main__":  # manual run, never in production
    import uvicorn

    app = create_app(
        idp_metadata_url=os.environ["SPIKE_IDP_METADATA_URL"],
        session_secret=os.environ["SPIKE_SESSION_SECRET"],
        allowed_emails=set(os.environ.get("SPIKE_ALLOWED_EMAILS", "").split(",")),
    )
    uvicorn.run(app, host="127.0.0.1", port=int(os.environ.get("SPIKE_PORT", "8099")))
