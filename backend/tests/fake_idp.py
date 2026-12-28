"""Fake OIDC provider for the backend suite. Not product code.

It speaks just enough of the protocol for Authlib: discovery, JWKS, an authorization endpoint
that hands out a code, and a token endpoint that checks PKCE and mints a signed id_token.

Behaviour is knob-driven instead of clever, so tests can make it lie: the nonce can be echoed,
wrong or absent, the id_token can be omitted, the email can be unverified or outside the
allowlist, and PKCE can be refused.
"""

import base64
import hashlib
import itertools
import time

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse, RedirectResponse
from joserfc import jwt
from joserfc.jwk import RSAKey

KEY = RSAKey.generate_key(2048)
KID = "test-key"

# Set by tests before driving a login.
BEHAVIOUR = {
    "email": "ops@example.invalid",
    "email_verified": True,
    "nonce": "echo",  # echo | wrong | missing
    "id_token": "normal",  # normal | omit
    "require_pkce": True,
}

_codes = {}
IDS = itertools.count(1)


def make_idp(base_url: str) -> FastAPI:
    app = FastAPI()

    @app.get("/.well-known/openid-configuration")
    def discovery():
        return {
            "issuer": base_url,
            "authorization_endpoint": f"{base_url}/authorize",
            "token_endpoint": f"{base_url}/token",
            "userinfo_endpoint": f"{base_url}/userinfo",
            "jwks_uri": f"{base_url}/jwks",
            "response_types_supported": ["code"],
            "subject_types_supported": ["public"],
            "id_token_signing_alg_values_supported": ["RS256"],
            "scopes_supported": ["openid", "email", "profile"],
            "code_challenge_methods_supported": ["S256"],
        }

    @app.get("/jwks")
    def jwks():
        public = KEY.as_dict(private=False)
        public.update({"kid": KID, "use": "sig", "alg": "RS256"})
        return {"keys": [public]}

    @app.get("/authorize")
    def authorize(
        client_id: str,
        redirect_uri: str,
        response_type: str,
        state: str,
        scope: str,
        nonce: str | None = None,
        code_challenge: str | None = None,
        code_challenge_method: str | None = None,
    ):
        if response_type != "code":
            raise HTTPException(400, "only code")
        if BEHAVIOUR["require_pkce"] and (not code_challenge or code_challenge_method != "S256"):
            raise HTTPException(400, "pkce required")
        code = f"code-{next(IDS)}"
        _codes[code] = {
            "nonce": nonce,
            "challenge": code_challenge,
            "redirect_uri": redirect_uri,
            "client_id": client_id,
        }
        return RedirectResponse(f"{redirect_uri}?code={code}&state={state}", status_code=302)

    @app.post("/token")
    async def token(request: Request):
        form = await request.form()
        # Authlib sends the credentials with HTTP Basic by default; accept the form variant too.
        auth = request.headers.get("authorization", "")
        client_id = form.get("client_id")
        if auth.startswith("Basic "):
            client_id = base64.b64decode(auth.split(" ", 1)[1]).decode().split(":", 1)[0]
        code = form.get("code")
        pending = _codes.pop(code, None)
        if pending is None:
            raise HTTPException(400, {"error": "invalid_grant"})
        if pending["client_id"] != client_id:
            raise HTTPException(400, {"error": "invalid_client"})
        verifier = form.get("code_verifier")
        if BEHAVIOUR["require_pkce"]:
            if not verifier:
                raise HTTPException(400, {"error": "invalid_request", "error_description": "pkce"})
            digest = hashlib.sha256(verifier.encode()).digest()
            if base64.urlsafe_b64encode(digest).rstrip(b"=").decode() != pending["challenge"]:
                raise HTTPException(400, {"error": "invalid_grant", "error_description": "pkce"})

        now = int(time.time())
        claims = {
            "iss": base_url,
            "aud": client_id,
            "sub": "operator-1",
            "email": BEHAVIOUR["email"],
            "email_verified": BEHAVIOUR["email_verified"],
            "iat": now,
            "exp": now + 3600,
        }
        if BEHAVIOUR["nonce"] == "echo" and pending["nonce"]:
            claims["nonce"] = pending["nonce"]
        elif BEHAVIOUR["nonce"] == "wrong":
            claims["nonce"] = "not-the-nonce"
        body = {
            "access_token": "fake-access-token",
            "refresh_token": "fake-refresh-token",
            "token_type": "Bearer",
            "expires_in": 3600,
            "scope": "openid email profile",
        }
        if BEHAVIOUR["id_token"] == "normal":
            body["id_token"] = jwt.encode({"alg": "RS256", "kid": KID}, claims, KEY)
        return JSONResponse(body)

    @app.get("/userinfo")
    def userinfo():
        return {
            "sub": "operator-1",
            "email": BEHAVIOUR["email"],
            "email_verified": BEHAVIOUR["email_verified"],
        }

    return app


if __name__ == "__main__":  # manual local run, never in production
    import os

    import uvicorn

    port = int(os.environ.get("FAKE_IDP_PORT", "8099"))
    base = os.environ.get("FAKE_IDP_URL", f"http://127.0.0.1:{port}")
    uvicorn.run(make_idp(base), host="127.0.0.1", port=port, log_level="info")
