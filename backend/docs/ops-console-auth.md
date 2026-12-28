# ADR: authentication for the private operations console

- **Status:** proposed (decision taken by the project owner: option B). This ADR records it and
  fixes the contract [#32](https://github.com/igarciadelamo/aztarna/issues/32) implements.
- **Date:** 2026-12-28
- **Validated with:** Authlib 1.10.0, Starlette 1.11.2 (its `SessionMiddleware`), FastAPI 0.168.5,
  itsdangerous 2.2.0, httpx 0.29.0, joserfc 1.8.0. A temporary spike ran the flow end to end
  against a fake OIDC provider (`15 passed` at the time). Its cases now live in
  `backend/tests/test_ops.py`; what the fake provider does and does not prove is in "Validation
  results" below.

## Context

`/ops` will be a read-only console for diagnosing data freshness, the TLE refresh task, provider
failures, the weather budget and partial forecast failures. It is for a handful of explicitly
approved email addresses, on a single backend that already serves the Android client from one
container.

Two ways to authenticate it were considered:

| | A. nginx `auth_request` + oauth2-proxy | B. Authlib inside FastAPI |
|---|---|---|
| Components to run | Backend + a second container + nginx auth plumbing | Backend, as today |
| Protocol, tokens, sessions | In the proxy | In the app process |
| Where the code lives | nginx config + proxy config + app guard | A handful of FastAPI routes and one dependency |
| Session store | Proxy cookie | Signed cookie (`SessionMiddleware`) |
| Failure surface added | Proxy down, routing, cookie relay through `auth_request` | A bug in the callback is a bug in the product process |
| Token exposure | Tokens never enter the FastAPI process | Access/id tokens exist inside FastAPI during the callback; the design is to discard them immediately |
| Operational cost | New service to pin, deploy, monitor, upgrade; more moving parts for a read-only page | No new service; the app's existing deploy and monitoring cover it |

A is defensible when token isolation outweighs the extra service. Here it does not: the console is
read-only, the audience is a few people, and the project's stated priority is minimal operational
complexity. **B is chosen.** The price is explicit: FastAPI handles the OIDC flow and sees the
provider's tokens for the duration of the callback, and the safety of that path depends on our code
being right rather than on a separate component.

## Flow

```text
Browser ──https──► nginx ──► FastAPI ──► Google (authorize)
                                │            │
                                │◄───────────┘  redirect_uri: /ops/auth/callback?code&state
                                │
                                ├─ Authlib verifies state, nonce (OIDC) and PKCE S256
                                ├─ token exchange; identity read from the id_token/userinfo
                                ├─ allowlist check on the verified email
                                └─ session cookie with sub, email, exp — tokens discarded
```

nginx keeps doing what it does today: TLS, one proxy to `127.0.0.1:8000`, no access log. No
`auth_request`, no extra headers and no additional container.

## Routes and protection

Private routes live under a dedicated router so protection is structural, not a path-prefix check:

| Route | Anonymous | Notes |
|---|---|---|
| `GET /ops`, `GET /ops/` | `302 /ops/auth/login?rd=<path>` | HTML, `Cache-Control: no-store` |
| `GET /ops/api/status` | `401 {"error":"UNAUTHENTICATED"}` | never HTML, `Cache-Control: no-store` |
| `GET /ops/auth/login`, `/ops/auth/callback` | reachable by definition | login flow only |
| `POST /ops/auth/logout` | 302 to `/ops` | clears the session |
| `GET /v1/*`, `GET /health`, `/docs`, `/openapi.json` | unchanged | public |

The guard is a dependency mounted on the `/ops` and `/ops/api` routers, so sibling paths are covered
by construction rather than by a rule someone must remember. **The spike does not implement that
shape**: it calls an explicit check at the top of each endpoint, and its 404s for `/opsX` and
`/ops/api` only prove that no such route exists. The router/dependency structure is #32's job, with
its own tests.
`POST /ops/auth/logout` is the only state-changing route; a forged request can only end the
operator's own session, which is accepted here and noted instead of adding a CSRF token to a
single-button page.

## Session policy

- **Contents:** `sub`, `email`, `exp`, `login_at`. Nothing else. No access, refresh or id token, and
  no Authlib object: `SessionMiddleware` signs the cookie but does **not** encrypt it, so the payload
  is readable by anyone who has the cookie. The spike asserts this and asserts that no token string
  reaches it.
- **Lifetime:** fixed from login (12 h), not sliding. Every request checks `exp`; activity does not
  extend it. `SessionMiddleware`'s `max_age` matches, so the browser also drops it.
- **Renewal:** none. A is able to refresh hourly against Google; B deliberately does not, because a
  read-only page does not need fresh tokens and keeping a refresh token would put a long-lived
  credential in the process for no benefit.
- **What that costs, stated plainly:** revoking the console's access in the Google account, or
  signing out of Google, does **not** end an existing console session; it lives until `exp` (≤ 12 h).
  Ending it sooner is the operator's own logout, an allowlist change (which needs a container
  recreate, below), or rotating the session secret (which logs everyone out at once).
- **Logout:** clears the session and returns to `/ops`, which shows the login page.
- **Revocation:** each request re-checks the allowlist against the session email. The list is read
  from the environment at startup, so removing an address means editing
  `/srv/aztarna/aztarna.env` **and recreating the container** (the deploy already recreates it); from
  then on the next request with the old session is refused. No hot reload is promised: if #32 adds
  one, it must be tested like any other behaviour, and the spike does not prove it.
- **Restart:** sessions survive a restart as long as the session secret does; changing the secret
  invalidates all of them.

## Configuration and failure behaviour

All values live in the existing `/srv/aztarna/aztarna.env` (mode `600`, deploy user), not in the
image and not in the repo:

| Variable | Purpose |
|---|---|
| `AZTARNA_OPS_SESSION_SECRET` | signs the cookie; ≥ 32 random bytes. Rotating it logs everyone out |
| `AZTARNA_OPS_CLIENT_ID`, `AZTARNA_OPS_CLIENT_SECRET` | Google OAuth client ("Web application") |
| `AZTARNA_OPS_ALLOWED_EMAILS` | exact addresses, comma-separated |
| `AZTARNA_OPS_PUBLIC_URL` | base for `redirect_uri` behind nginx, e.g. `https://aztarna.igarciadelamo.es` |

- **Missing or invalid configuration:** the `/ops` router is not registered at all; `/ops` answers
  404 and nothing else changes. There is no half-enabled mode and no implicit bypass.
- **Local development:** the same variables point at `http://127.0.0.1:8000` and a throwaway Google
  client (or the fake provider from the spike). Production is not reachable from a dev machine, and
  the app has no "skip auth" switch.
- **Secrets in the process:** the client secret and the session key are read by FastAPI, as any
  service reads its own secrets. The container is the same one as today, runs as the same uid, and
  the file is already `0600`.
- **Rotation:** session secret (all sessions die), client secret (new value, restart, delete the old
  one in the Google console). `/health` and `/v1/*` never depend on any of this.

## Privacy

- The provider sees operator logins; product requests never touch it. No analytics, fonts or scripts
  are added to the console.
- No logs with emails, tokens, codes or IPs: the app logs reason codes and route/status only. The
  spike drives a real uvicorn with access logs off, performs a refused login and a revocation with an
  existing session, and asserts that no address, `code`, `state` or token reached the **server** logs
  (the test client's transport logs are excluded from the evidence).
- uvicorn's access log **does** print the query string, which is why production keeps
  `--no-access-log` (already set in `backend/Dockerfile`) and nginx keeps `access_log off`.
- `Cache-Control: no-store` on the HTML and on the JSON. The session cookie is `HttpOnly`,
  `SameSite=Lax`, `Secure`, host-only.
- Authorisation emails are compared lowercased; no aliasing or dot rules.

## Validation results (spike) and its limits

Run at the time: `cd spike/authlib-oidc && uv run pytest -v` → **15 passed** in 0.8 s, offline.
The same cases now run in `backend/tests/test_ops.py`.

Covered: login redirect carries `state`, `nonce`, `code_challenge` with `S256` and the identity
scopes; the callback stores only `sub`/`email`/`exp`/`login_at` and the cookie payload contains no
token; forged state, wrong nonce, missing nonce, unverified email and non-allowlisted email are
refused; anonymous HTML redirects while the API returns 401 JSON; fixed expiry; logout; removal from
the allowlist refusing the **existing** session; restart with the same and with a different key;
`/v1/*` untouched; and a real uvicorn, with access logs off, running a refused login and a revocation
with no email, `code`, `state` or token in the server logs.

Two findings worth carrying into #32:

1. The cookie is readable with base64 alone. That is expected (`SessionMiddleware` signs only) and is
   the reason the token rule above is absolute.
2. Authlib 1.10 marks its httpx integration deprecated in favour of `httpx2`. Pin both and track it
   before the console ships.

**Disposal.** The spike was evidence, not product code: it never ran in CI and was not copied into
the app. When #32 landed, its fake provider and cases moved into the backend test suite (where they
run in CI against the real app) and `spike/` was deleted. The history keeps it as the record behind
this ADR.

Not proved by the spike: Google's real id_tokens, consent and refresh-token behaviour, Workspace
policies, revocation timing at the provider, and nginx in front of the app. Those are #32's tests
against the real client. The fake provider is a test double, not a conformance suite.

## Consequences

- No new service, no new deployment shape; `/health`, `/v1/*`, UptimeRobot, the deploy smoke check and
  production `/dev` are untouched.
- The login path now lives in the same process as the forecast API; a bug there can affect both. This
  is accepted in exchange for one fewer operational piece, and mitigated by keeping `/ops` in its own
  router with its own tests.
- Losing hourly revalidation with the provider is accepted and bounded by the 12 h session: the
  allowlist, the operator's logout and the session secret remain the revocation levers we control.
