# ADR: access control for the private operations console

- **Status:** accepted. Decides
  [#31](https://github.com/igarciadelamo/aztarna/issues/31); implemented by
  [#32](https://github.com/igarciadelamo/aztarna/issues/32)
- **Date:** 2026-12-21
- **Verified against:** oauth2-proxy `master` at `b5f2ba9` (2026-12-01): `validator.go`,
  `providers/providers.go`, `providers/provider_default.go`, `providers/oidc.go`,
  `oauthproxy.go` (`getAuthenticatedSession`, `AuthOnly`), `pkg/watcher/watcher.go`,
  `pkg/app/redirect/validator.go`, and `docs/docs/configuration/overview.md` for flag defaults.
  Pin the tag and re-read these files before implementing #32. Behaviour that the ADR depends on
  carries the file it comes from; anything not traceable to one of them is marked as needing a
  functional test, not assumed.

## Context

`/ops` will be a read-only console for diagnosing data freshness, the TLE refresh task, provider
failures, the weather budget and partial forecast failures. Only a handful of explicitly approved
email addresses may read it. Product users, UptimeRobot and the Android client must be unaffected.

Production is one FastAPI container (one worker, one TLE volume) bound to `127.0.0.1:8000`, behind
the nginx that terminates TLS and disables access logs. The backend has no login, user database,
session system or OAuth client, and three runtime dependencies.

## Decision

**Gate `/ops` at nginx with `auth_request` against a pinned oauth2-proxy (generic OIDC provider
pointed at Google, exact email allowlist), and give the backend a proof that a request came through
that gate.**

1. **Who may enter:** oauth2-proxy, with `--authenticated-emails-file` as the **only** authorization
   source. `--email-domain` must stay unset: `*` sets `allowAll` and makes the validator accept any
   email (`validator.go:80-100`).
2. **Did it come through nginx:** the backend accepts `/ops*` only when the request carries
   `X-Ops-Gate`, a shared secret held by the nginx vhost and the app environment, compared in
   constant time. `X-Ops-Email` is informational: used for display and audit inside the page, never
   as the authorization decision.
3. **Trust boundary:** the gate secret. Whoever cannot read it cannot reach the console, which
   covers remote callers, an accidentally published port and local users without root or `docker`
   access — `/srv/aztarna/*` is mode `600` and `docker inspect` needs the group. It does not protect
   against root or anyone in the `docker` group; on this host that is the same set of people who can
   already `docker exec` into the app.

## Why not in-app OIDC

The comparison counts both sides fully. Option A is not "free": it moves complexity out of Python
into nginx, a second container, cookie plumbing through `auth_request`, and a two-file allowlist.

| | A. nginx `auth_request` + oauth2-proxy | B. FastAPI + Authlib |
|---|---|---|
| Protocol, tokens, sessions | Inside a maintained proxy with its own release cycle | Inside the app: `Authlib` + Starlette `SessionMiddleware`, callback route |
| App complexity | One guard checking the gate secret; no auth code | Callback, state/nonce/PKCE wiring, session signing/rotation, redirect handling, token refresh |
| nginx complexity | `auth_request`, identity and gate headers, redirect vs JSON on 401, 5xx mapping, `Set-Cookie` relay | Unchanged |
| New services | One container (~20 MB RSS) to provision, upgrade, pin and diagnose | None |
| New runtime dependencies | None in the app | `authlib` (+ session middleware), and their upgrades |
| Session state | Proxy-owned cookie; survives a proxy restart if the cookie secret persists | Signed session cookie; survives an app restart if the signing key persists |
| Failure surface | Proxy down, nginx misrouting, cookie refresh not relayed | A bug in the callback is a bug in the product process; the background sync and API share the restart |
| Privacy | Operator credentials and tokens never enter the product process | Same provider traffic, but tokens live inside FastAPI |
| Maintenance | One proxy release stream + nginx config | One Python library + security wiring that we own |

Authlib is a credible choice and was not dismissed for "being more code": it delegates most of the
protocol, and Starlette's signed-cookie sessions survive a restart the same way oauth2-proxy's do.
The deciding factor is **where tokens live**. The astronomical service handles rounded coordinates
and nothing personal; keeping OAuth tokens out of that process is worth a second container for a
page three people read. If minimising operational pieces mattered more, B would win, and this
decision should be revisited if the proxy becomes a maintenance burden.

## Topology and request flow

```text
Browser (operator)
  │  GET https://aztarna.igarciadelamo.es/ops
  ▼
nginx ── auth_request /oauth2/auth ──► oauth2-proxy 127.0.0.1:4180
  │                                        │ generic OIDC provider → https://accounts.google.com
  │                                        │ 202 + X-Auth-Request-Email   (--set-xauthrequest)
  │  ┌─ 401 + Accept: text/html ──► 302 /oauth2/start?rd=<local path>
  │  ├─ 401 + /ops/api/* ────────► 401 {"error":"UNAUTHENTICATED"}
  │  └─ 5xx from the subrequest ─► 503 (error_page mapping, see Fail-closed)
  │
  │  approved: proxy_set_header X-Ops-Gate <secret>;
  │            proxy_set_header X-Ops-Email $auth_user;
  ▼
FastAPI 127.0.0.1:8000 ── /ops* requires X-Ops-Gate; /v1/* and /health need nothing
```

`auth_request_set $auth_user $upstream_http_x_auth_request_email;` only works with
`--set-xauthrequest=true` (default false). The renewed session cookie must be relayed explicitly:
`auth_request_set $session_cookie $upstream_http_set_cookie;` plus a conditional
`add_header Set-Cookie $session_cookie;`, otherwise the cookie is never refreshed and the operator
is logged out at `--cookie-expire` mid-use. `#32` must test that.

## Identity provider and authorization

**`--provider=oidc` with `--oidc-issuer-url=https://accounts.google.com`**, not `--provider=google`.

The nonce flag only exists in the OIDC provider. oauth2-proxy selects implementations in
`providers/providers.go`; the Google provider inherits `ProviderData.GetLoginURL`, whose signature
is `GetLoginURL(redirectURI, state, _ string, …)` — the nonce argument is discarded
(`providers/provider_default.go:43`). Only `OIDCProvider.GetLoginURL` adds `nonce` to the
authorization request and only `OIDCProvider` verifies the claim
(`providers/oidc.go:61-70, 130-140`). With `--provider=google`, `--insecure-oidc-skip-nonce=false`
would do nothing. The ADR therefore fixes the provider, and #32 must prove it functionally: a
callback carrying a wrong or missing nonce is rejected.

- Authorization source: `--authenticated-emails-file` only. No domain, and `OAUTH2_PROXY_EMAIL_DOMAINS`
  absent rather than empty (`validator.go:88-100`).
- Exact, case-insensitive address match, normalised by lowercasing only (`validator.go:40`). Google
  accounts may use a non-Gmail address.
- `--insecure-oidc-allow-unverified-email=false` (default), `--insecure-oidc-skip-nonce=false`
  (default true), `--code-challenge-method=S256` (default empty: PKCE off), `--oidc-email-claim=email`.
- Scopes: `openid email profile`.
- Google client: type "Web application", redirect URI
  `https://aztarna.igarciadelamo.es/oauth2/callback`. With only identity scopes a project in
  "Testing" does not get the 7-day refresh-token expiry; publishing to "In production" is still
  done before rollout.

## Protected paths

| Path | Anonymous | Notes |
|---|---|---|
| `/ops`, `/ops/` | `302 /oauth2/start?rd=<local path>` | HTML, `Cache-Control: no-store` |
| `/ops/api/*` | `401 {"error":"UNAUTHENTICATED"}` | never HTML, `Cache-Control: no-store` |
| `/oauth2/*` | proxy login, callback, sign-out | nothing else routed there |
| `/v1/*`, `/health`, `/docs`, `/openapi.json` | public, unchanged | no auth |

nginx matches `location = /ops` and `location /ops/` explicitly, so a sibling like `/opsomething`
neither inherits the gate silently nor skips it with a missing slash. `rd` is validated as a local
path (no `//`, no `/..`) and other hosts are rejected because `--whitelist-domain` is unset
(`pkg/app/redirect/validator.go`); it is **not** restricted to `/ops`, and the ADR does not claim it
is.

## Session, renewal, logout and revocation

| Concern | Mechanism | Bound |
|---|---|---|
| Cookie lifetime | `--cookie-expire=12h`, `--cookie-secure=true`, `--cookie-httponly=true`, `--cookie-samesite=lax`, host-only, name `_aztarna_ops` | Sliding: renewal extends it, so it is an idle timeout, not an absolute maximum |
| Renewal | `--cookie-refresh=1h`: the proxy revalidates with the provider and emits a new cookie, relayed by nginx | Hourly |
| Reauthentication | Renewal needs a usable refresh token; the **browser's Google session is irrelevant** to it | Next renewal, if the refresh token is gone or the grant revoked |
| Console logout | `/oauth2/sign_out` clears the proxy cookie | Immediate, for this browser |
| Google logout | Ends the browser session at Google; the console session and its refresh token keep working | Not a console logout |
| Grant revocation | Removing the app's access in the Google account (or password change / admin action) breaks the next renewal | Next renewal |
| Operator removal | Edit the allowlist and **restart the proxy** (see below); the validator runs on every request and clears the cookie (`oauthproxy.go:1179-1216`) | Next request after the restart |

**Revocation needs a restart, and the mount must allow it.** The users file is watched with
fsnotify (`validator.go:30-40`) and oauth2-proxy has no SIGHUP handler (only SIGINT/SIGTERM), so an
*in-place* edit triggers a reload but an *atomic replacement* (`mv`, `sed -i`) swaps the inode and the
watch follows the old one. A single-file bind mount is worse: the container keeps the old inode
regardless. Therefore:

- Mount the **directory** read-only: `-v /srv/aztarna/ops-auth:/etc/aztarna:ro`, with
  `authenticated-emails.txt` inside it and `--authenticated-emails-file=/etc/aztarna/authenticated-emails.txt`.
- Update procedure: edit the file in that directory, then `docker restart aztarna-ops-auth`, which
  re-reads it at startup. Do not rely on fsnotify.
- The guarantee is **"next request after the restart"**, not "after editing". #32 must test it end
  to end from the host: an existing session for an address, remove it, restart, next request is 401.
- There is no absolute session maximum in oauth2-proxy. Rotating
  `OAUTH2_PROXY_COOKIE_SECRET` and recreating the proxy invalidates every session at once; that is
  the emergency path.
- The backend's `AZTARNA_OPS_EMAILS` only decides what the page shows about the identity. Changing it
  needs an app container recreate, because an environment change does not reach a running container,
  and a stale list cannot grant access: the gate secret is what authorizes.

**Status codes.** `AuthOnly` maps a failed `getAuthenticatedSession` to **401** (session missing,
expired or invalidated by the email check) and a failed request-level constraint to **403**
(`oauthproxy.go`, `AuthOnly`). The console treats 401 as "sign in again", 403 as "this account is not
allowed".

## Fail-closed behaviour

| Situation | Result |
|---|---|
| Proxy unreachable | The auth subrequest fails with 5xx, which nginx reports as **500** on the main request; the private locations map 500/502/503/504 to `@ops_unavailable`, answering **503**, JSON for `/ops/api/*` and HTML otherwise. #32 must test it |
| No/invalid `X-Ops-Gate` (published port, rogue proxy, local user without the secret) | `403 FORBIDDEN` |
| Operator removed from the file (after the restart) | `401` on the next request; the cookie is cleared |
| Bad cookie, expired session, wrong nonce, failed state | `401`, handled as anonymous |
| Missing or invalid proxy config | the proxy refuses to start; `/ops*` answers 503; nothing falls back to open |
| Local development | `/ops` exists only with `AZTARNA_OPS_DEV_EMAIL` and `AZTARNA_OPS_GATE`; otherwise 404. `/dev` keeps its `AZTARNA_DEV_UI=1` behaviour and stays 404 in production |

Header hygiene: `X-Ops-Gate` and `X-Ops-Email` are both set with explicit `proxy_set_header`
directives, which replace any client value for those names; headers without a directive are
forwarded unchanged, which is why both must be listed.

## Logging and privacy

oauth2-proxy logs in three categories and **all three are on by default** (`overview.md`), and the
auth log line carries the operator's email and client address. The policy:

- All three off in `oauth2-proxy.env` (`_REQUEST_LOGGING=false`, `_AUTH_LOGGING=false`,
  `_STANDARD_LOGGING=false`), and nginx `access_log off` with `error_log ... crit` on every `server`
  block for this domain. The proxy's stdout must therefore contain no emails, addresses or tokens.
- **Diagnosis with logging off**, decided instead of hand-waving: while the console is reachable,
  diagnosis happens inside it (stable reason codes per section). A *login* that keeps you out cannot
  be diagnosed from the console, so the documented procedure is to start a temporary diagnostic run
  of the proxy with `--standard-logging=true --auth-logging=true` and
  `--auth-logging-format="..."` reduced to status and timestamp only (no email, no remote address),
  reproduce once, read `docker logs`, then recreate the container with the normal env file. The
  procedure is in the README with its cleanup step, and it is deliberately manual and short-lived.
- For Workspace accounts the provider's own admin audit log covers who signed in and when.
- The console adds no third-party scripts, fonts or analytics, and sends `Cache-Control: no-store`
  on HTML and JSON.

## Configuration

| File | Contents |
|---|---|
| `/srv/aztarna/aztarna.env` | `MIN_VERSION_CODE`, `LATEST_VERSION_CODE`, `AZTARNA_OPS_GATE`, `AZTARNA_OPS_EMAILS` |
| `/srv/aztarna/oauth2-proxy.env` | `OAUTH2_PROXY_CLIENT_ID`, `_CLIENT_SECRET`, `_COOKIE_SECRET`, `_PROVIDER=oidc`, `_OIDC_ISSUER_URL=https://accounts.google.com`, `_OIDC_EMAIL_CLAIM=email`, `_REDIRECT_URL`, `_AUTHENTICATED_EMAILS_FILE=/etc/aztarna/authenticated-emails.txt`, `_SET_XAUTHREQUEST=true`, `_CODE_CHALLENGE_METHOD=S256`, `_INSECURE_OIDC_SKIP_NONCE=false`, `_COOKIE_EXPIRE=12h`, `_COOKIE_REFRESH=1h`, `_COOKIE_SECURE=true`, `_COOKIE_SAMESITE=lax`, `_REVERSE_PROXY=true`, `_REQUEST_LOGGING=false`, `_AUTH_LOGGING=false`, `_STANDARD_LOGGING=false`; **no** `EMAIL_DOMAINS` |
| `/srv/aztarna/ops-auth/authenticated-emails.txt` | one approved address per line, mode `600`; the directory is mounted read-only as a whole |

The gate secret lives in exactly two places: the nginx vhost and the app environment. Generate it
with `openssl rand -hex 32`. Rotation: update both, `nginx -s reload`, recreate the app container.
Recovery if login breaks: `/health` and `/v1/*` are unaffected; use the temporary diagnostic run
above and the previous env file.

## Deployment

- oauth2-proxy as a second container, pinned by tag **and** digest
  (`quay.io/oauth2-proxy/oauth2-proxy:<version>@sha256:<digest>`), bound to `127.0.0.1:4180`,
  `--restart unless-stopped`, created once at host setup with `docker run`, with
  `/srv/aztarna/ops-auth` mounted read-only at `/etc/aztarna`.
- The deploy workflow keeps recreating only the app container, so a backend deploy never touches the
  auth path. No Compose migration for two containers; revisit when a third service appears.

## Consequences

- Public API, `/health`, deploy smoke check, Docker liveness and production `/dev` are unchanged; the
  boundary covers `/ops*` only.
- Cost: a second container, two config files plus a mounted directory to keep in sync, nginx plumbing
  for headers and cookies, a restart step in every revocation, and one more upgrade stream.
- The backend gains one small guard and no authentication logic, and OAuth tokens stay out of the
  process that computes the forecast.

## Test matrix (delivered with #32)

| Case | Expected |
|---|---|
| Approved email | `/ops` 200, `/ops/api/status` 200 JSON |
| Valid Google account not in the file | 401/403 from the proxy (**not** 200), with `--email-domain` unset |
| Unverified identity | refused |
| Wrong or missing nonce in the callback | rejected — the functional proof that `--provider=oidc` applies the nonce flag |
| Anonymous `/ops` | 302 to `/oauth2/start?rd=/ops` |
| Anonymous `/ops/api/status` | 401 JSON, never HTML |
| Expired or invalid session | 401; page offers sign-in again |
| Operator removed from the file | after `docker restart`, the **next request of the existing session** is 401 |
| Atomic file replacement (`mv`) without restart | documented as not effective — the test asserts the restart is what revokes |
| Cookie renewal | the `Set-Cookie` from the subrequest reaches the browser and extends the session |
| Console logout | cookie cleared; a second browser unaffected |
| Spoofed `X-Ops-Email` to nginx | ignored; only `auth_request` output is used |
| `X-Ops-Email` with a permitted address but no `X-Ops-Gate` | 403 |
| `rd` to another host | rejected; another local path accepted (documented) |
| `/opsX`, `/ops/../v1/…`, trailing-slash variants | no unprotected route to operational data |
| Proxy down | `/ops*` 503 (JSON for `/ops/api/*`), `/v1/*` and `/health` still serve |
| Private responses | `Cache-Control: no-store` on HTML and JSON |
