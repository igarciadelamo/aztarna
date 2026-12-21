# ADR: access control for the private operations console

- **Status:** accepted. Decides
  [#31](https://github.com/igarciadelamo/aztarna/issues/31); implemented by
  [#32](https://github.com/igarciadelamo/aztarna/issues/32)
- **Date:** 2026-12-21
- **Verified against:** oauth2-proxy `master` at `b5f2ba9` (2026-12-01) — `validator.go`,
  `oauthproxy.go` (`getAuthenticatedSession`), `pkg/watcher/watcher.go`,
  `pkg/app/redirect/validator.go` — and `docs/docs/configuration/overview.md` (flag defaults).
  Pin the tag and re-read these files before implementing #32; every claim below that depends on
  behaviour carries the file it comes from.

## Context

`/ops` will be a read-only console for diagnosing data freshness, the TLE refresh task, provider
failures, the weather budget and partial forecast failures. Only a handful of explicitly approved
email addresses may read it. Product users, UptimeRobot and the Android client must be unaffected.

Production is one FastAPI container (one worker, one TLE volume) bound to `127.0.0.1:8000`, behind
the nginx that terminates TLS and disables access logs. The backend has no login, user database,
session system or OAuth client, and three runtime dependencies.

## Decision

**Gate `/ops` at nginx with `auth_request` against a pinned oauth2-proxy (Google OIDC, exact email
allowlist), and give the backend a proof that a request came through that gate.**

Two independent barriers remain, but they are not "the proxy checks emails and the backend repeats
it":

1. **Who may enter:** oauth2-proxy, with `--authenticated-emails-file` as the **only** authorization
   source. `--email-domain` must stay unset: `*` sets `allowAll` and makes the validator accept any
   email (`validator.go:80-100`), file included.
2. **Did it come through nginx:** the backend accepts `/ops*` only when the request carries
   `X-Ops-Gate`, a shared secret known to nginx and to the app's environment, compared in constant
   time. The identity header is informational for display and audit inside the page; it is not the
   authorization decision.

The host is the trust boundary and this design does not pretend otherwise: anyone who can open
`127.0.0.1:8000` can read `/srv/aztarna/*` and use Docker. What the gate secret buys is protection
against the realistic accident — the port published by mistake, or a rogue reverse proxy in front of
the app — because a remote caller cannot know the secret. It does not buy anything against a host
attacker, and no compensating control does.

## Why not in-app OIDC

The comparison below counts both sides fully. Option A is not "free": it moves complexity out of
Python into nginx, a second container, cookie plumbing through `auth_request`, and a two-file
allowlist.

| | A. nginx `auth_request` + oauth2-proxy | B. FastAPI + Authlib |
|---|---|---|
| Protocol, tokens, sessions | Inside a maintained proxy with its own release cycle | Inside the app: `Authlib` + Starlette `SessionMiddleware`, callback route, session store |
| App complexity | One guard checking the gate secret; no auth code | Callback, state/nonce/PKCE wiring, session signing/rotation, redirect handling, token refresh |
| nginx complexity | `auth_request`, identity and gate headers, redirect vs JSON on 401, 5xx mapping, `Set-Cookie` relay | Unchanged |
| New services | One container (~20 MB RSS) to provision, upgrade, pin and diagnose | None |
| New runtime dependencies | None in the app | `authlib` (+ session middleware), and their upgrades |
| Failure surface | Proxy down, nginx misrouting, cookie refresh not relayed | App restart drops sessions unless a store is added; a bug in the callback is a bug in the product process |
| Privacy | Operator credentials and tokens never enter the product process | Same provider traffic, but tokens live inside FastAPI |
| Maintenance | One proxy release stream + nginx config | One Python library + security wiring that we own |

Authlib is a credible choice and was not dismissed for "being more code": it delegates most of the
protocol. The deciding factor is **where tokens live**. The astronomical service handles rounded
coordinates and nothing personal; keeping OAuth tokens out of that process is worth a second
container for a page three people read. If the priority were minimising the number of operational
pieces, B with Authlib would be the better answer, and this decision should be revisited if the
proxy becomes a maintenance burden.

## Topology and request flow

```text
Browser (operator)
  │  GET https://aztarna.igarciadelamo.es/ops
  ▼
nginx ── auth_request /oauth2/auth ──► oauth2-proxy 127.0.0.1:4180 (Google OIDC)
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
`--set-xauthrequest=true` (default false). The refreshed session cookie must be relayed to the
browser explicitly: `auth_request_set $session_cookie $upstream_http_set_cookie;` plus a
conditional `add_header Set-Cookie $session_cookie;`. Without it the cookie is never renewed and the
operator is logged out when `--cookie-expire` elapses mid-use. `#32` must add a test for that.

## Identity provider and authorization

- Google OIDC, `--provider=google`, `--oidc-issuer-url=https://accounts.google.com`.
- **Authorization source: `--authenticated-emails-file` only.** No `--email-domain` value at all,
  because any domain or `*` is OR-ed with the file (`validator.go:88-100`). If the variable is
  present but empty, it must be removed rather than set: `OAUTH2_PROXY_EMAIL_DOMAINS` unset.
- Google accounts may use a non-Gmail address; authorization is an exact, case-insensitive address
  match, normalised only by lowercasing (`validator.go:40`). No alias or dot rules.
- `--insecure-oidc-allow-unverified-email=false` (default): an unverified claim cannot pass.
- `--code-challenge-method=S256`. Default is empty, so PKCE would simply be off.
- `--insecure-oidc-skip-nonce=false`. Default is **true**, i.e. nonce verification is skipped
  unless we ask for it.
- Scopes: `openid email profile` (the identity scopes). Nothing else.
- Google client: type "Web application", redirect URI
  `https://aztarna.igarciadelamo.es/oauth2/callback`. With only these identity scopes, a project in
  "Testing" does not get the 7-day refresh-token expiry that applies to sensitive scopes, but
  publishing to "In production" is still the intended end state; do it before rollout rather than
  relying on that exception.

## Protected paths

| Path | Anonymous | Notes |
|---|---|---|
| `/ops`, `/ops/` | `302 /oauth2/start?rd=<local path>` | HTML only |
| `/ops/api/*` | `401 {"error":"UNAUTHENTICATED"}` | never HTML, `Cache-Control: no-store` |
| `/oauth2/*` | proxy login, callback, sign-out | nothing else routed there |
| `/v1/*`, `/health`, `/docs`, `/openapi.json` | public, unchanged | no auth |

nginx matches `location = /ops` and `location /ops/` explicitly: a sibling like `/opsomething` must
not silently inherit the gate, and a missing trailing slash must not skip it. Redirects: oauth2-proxy
validates `rd` as a local path (no `//`, no `/..`) and rejects other hosts because
`--whitelist-domain` is unset (`pkg/app/redirect/validator.go`). It does **not** restrict `rd` to
`/ops`; any local path is accepted. That is accepted and documented, not promised away.

## Session, renewal and revocation

These are four different things and the ADR keeps them apart:

| Concern | Mechanism | Bound |
|---|---|---|
| Cookie lifetime | `--cookie-expire=12h`, `--cookie-secure=true`, `--cookie-httponly=true`, `--cookie-samesite=lax`, host-only (no `--cookie-domain`), name `_aztarna_ops` | Sliding: each renewal extends it, so it is an idle timeout, not an absolute maximum |
| Renewal | `--cookie-refresh=1h`: the proxy revalidates with Google and emits a new cookie, relayed by nginx | Hourly |
| Reauthentication | If Google's session or refresh token is gone, renewal fails and the session is dropped | Next renewal |
| Revocation | Edit `authenticated-emails.txt`. fsnotify reloads the map (`validator.go:30-40`) and `getAuthenticatedSession` re-runs the validator on **every** request, clearing the cookie when the email is no longer allowed (`oauthproxy.go:1179-1216`) | Next request; no restart, no 12 h window |

- There is no absolute session maximum in oauth2-proxy. To cut every operator off immediately, rotate
  `OAUTH2_PROXY_COOKIE_SECRET` and recreate the proxy container; this is the emergency path, not the
  routine one.
- The backend's own allowlist (`AZTARNA_OPS_EMAILS`) is only used to decide what the page may show
  about the identity. Changing it means recreating the app container, because an environment change
  does not reach a running container. The gate secret is what authorizes access, so a stale backend
  list cannot let someone in.

## Fail-closed behaviour

| Situation | Result |
|---|---|
| Proxy unreachable | The auth subrequest fails with 5xx, which nginx reports as **500** on the main request; the private locations map 500/502/503/504 to `@ops_unavailable`, answering **503** with JSON for `/ops/api/*` and HTML otherwise. #32 must test it, including the JSON/HTML split |
| No/invalid `X-Ops-Gate` (direct `127.0.0.1:8000/ops`, published port, rogue proxy) | `403 FORBIDDEN` |
| Operator removed from the file | 403 from the proxy on the next request; the backend never sees it |
| Bad cookie, expired session, failed state/nonce | 401 as anonymous; the page shows "session expired, sign in again" |
| Missing or invalid proxy config | the proxy refuses to start; `/ops*` answers 503; nothing falls back to open |
| Local development | `/ops` exists only with `AZTARNA_OPS_DEV_EMAIL` and `AZTARNA_OPS_GATE`; otherwise 404. `/dev` keeps its `AZTARNA_DEV_UI=1` behaviour and stays 404 in production |

Header hygiene: nginx sets both `X-Ops-Gate` and `X-Ops-Email` with explicit `proxy_set_header`
directives, which replace any value the client sent for those names. Headers without an explicit
`proxy_set_header` are forwarded as-is, which is why both must be listed.

## Logging and privacy

oauth2-proxy logs in three categories and **all three are enabled by default**
(`overview.md`): `--request-logging=true`, `--auth-logging=true`, `--standard-logging=true`.
Authentication logs include the operator's email and the client address. The policy here is:

- Set all three to `false` (plus `--errors-to-info-log=false` left alone) and keep nginx
  `access_log off` with `error_log ... crit` on every `server` block for this domain.
- Consequence, stated rather than hidden: a failed login leaves no trace on the host. Diagnosis
  happens in the console (401/403 with a stable reason code) and, for Workspace accounts, in the
  Google admin audit log, which the provider already keeps. If we ever need local diagnostics, the
  alternative is a restricted log format without user or client fields — not "sanitise before
  pasting".
- The proxy's stdout goes to `docker logs`, which is a host-local store; the intent is that it
  contains no emails, addresses or tokens at all.
- Nothing in the console adds third-party scripts, fonts or analytics.

## Configuration

| File | Contents |
|---|---|
| `/srv/aztarna/aztarna.env` | `MIN_VERSION_CODE`, `LATEST_VERSION_CODE`, `AZTARNA_OPS_GATE`, `AZTARNA_OPS_EMAILS` |
| `/srv/aztarna/oauth2-proxy.env` | `OAUTH2_PROXY_CLIENT_ID`, `_CLIENT_SECRET`, `_COOKIE_SECRET`, `_PROVIDER=google`, `_OIDC_ISSUER_URL`, `_REDIRECT_URL`, `_AUTHENTICATED_EMAILS_FILE`, `_SET_XAUTHREQUEST=true`, `_CODE_CHALLENGE_METHOD=S256`, `_INSECURE_OIDC_SKIP_NONCE=false`, `_COOKIE_EXPIRE=12h`, `_COOKIE_REFRESH=1h`, `_COOKIE_SECURE=true`, `_COOKIE_SAMESITE=lax`, `_REVERSE_PROXY=true`, `_REQUEST_LOGGING=false`, `_AUTH_LOGGING=false`, `_STANDARD_LOGGING=false`; **no** `EMAIL_DOMAINS` |
| `/srv/aztarna/authenticated-emails.txt` | one approved address per line, mode `600`, mounted read-only |

The gate secret lives in exactly two places: the nginx vhost and the app environment. Generate it
with `openssl rand -hex 32`. Rotation: update both, `nginx -s reload`, recreate the app container.
Recovery if login breaks: `/health` and `/v1/*` are unaffected; the proxy container logs are on the
host and the previous env file restores the previous state.

## Deployment

- oauth2-proxy as a second container, pinned by tag **and** digest
  (`quay.io/oauth2-proxy/oauth2-proxy:<version>@sha256:<digest>`), bound to `127.0.0.1:4180`,
  `--restart unless-stopped`, created once at host setup with `docker run`.
- The deploy workflow keeps recreating only the app container, so a backend deploy never touches the
  auth path. No Compose migration for two containers; revisit when a third service appears.

## Consequences

- Public API, `/health`, deploy smoke check, Docker liveness and production `/dev` are unchanged; the
  boundary covers `/ops*` only.
- Cost: a second container, two config files to keep in sync, nginx plumbing for the identity header,
  the gate secret and the session cookie, and one more upgrade stream.
- The backend gains one small guard and no authentication logic.

## Test matrix (delivered with #32)

| Case | Expected |
|---|---|
| Approved email | `/ops` 200, `/ops/api/status` 200 JSON |
| Valid Google account, not in the file | 403 from the proxy, with `--email-domain` unset (the regression that started this revision) |
| Unverified identity | refused |
| Anonymous `/ops` | 302 to `/oauth2/start?rd=/ops` |
| Anonymous `/ops/api/status` | 401 JSON, never HTML |
| Expired or invalid session | 401; page offers sign-in again |
| Operator removed from the file | 403 on the **next request of the same session** (no restart, no 12 h wait) |
| Cookie renewal | the `Set-Cookie` from the subrequest reaches the browser and extends the session |
| Spoofed `X-Ops-Email` to nginx | ignored; only `auth_request` output is used |
| `X-Ops-Email` with a permitted address but no `X-Ops-Gate` | 403 |
| `rd` to another host | rejected; `rd` to another local path is accepted (documented) |
| `/opsX`, `/ops/../v1/…`, trailing-slash variants | no unprotected route to operational data |
| Proxy down | `/ops*` 503 (JSON for `/ops/api/*`), `/v1/*` and `/health` still serve |
