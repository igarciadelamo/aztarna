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
   access. Both copies of the secret are protected: the nginx include is `0600 root:root` (only the
   master reads configuration) and the app env file is `0600`, readable by the deploy user and by
   the container's uid through its env file, not by other accounts on the host. It does not protect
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
  │                                        │ 202 + X-Auth-Request-Email (injectResponseHeaders)
  │  ┌─ 401 + Accept: text/html ──► 302 /oauth2/start?rd=<local path>
  │  ├─ 401 + /ops/api/* ────────► 401 {"error":"UNAUTHENTICATED"}
  │  └─ 5xx from the subrequest ─► 503 (error_page mapping, see Fail-closed)
  │
  │  approved: proxy_set_header X-Ops-Gate <secret>;
  │            proxy_set_header X-Ops-Email $auth_user;
  ▼
FastAPI 127.0.0.1:8000 ── /ops* requires X-Ops-Gate; /v1/* and /health need nothing
```

`auth_request_set $auth_user $upstream_http_x_auth_request_email;` only has a value because the
alpha config injects that header (`injectResponseHeaders`, see Configuration); the legacy
`--set-xauthrequest` is not used. The renewed session cookie must be relayed explicitly:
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
- **Offline access must be requested explicitly.** Google only issues a refresh token when the
  authorization request carries `access_type=offline`; the Google provider hardcodes it
  (`providers/google.go:63-69`), and the generic OIDC provider does not. The legacy flags only cover
  `acr_values`, `prompt` and `approval_prompt` (`pkg/apis/options/legacy_options.go:815-835`), so
  `access_type` cannot be added from the environment: the proxy runs with `--alpha-config` and a
  `loginURLParameters` block declaring `access_type=offline` and `prompt=consent`. Without it,
  `OIDCProvider.RefreshSession` has nothing to renew with and the session ends when the initial
  access token expires. `prompt=consent` is also what re-issues a refresh token for an operator who
  had already authorized the client before this change.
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
| Renewal | `--cookie-refresh=1h`: the proxy revalidates with the provider and emits a new cookie, relayed by nginx. Requires a refresh token, which requires `access_type=offline` (above) | Hourly |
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
  `authenticated-emails.txt` inside it and `OAUTH2_PROXY_AUTHENTICATED_EMAILS_FILE=/etc/aztarna/authenticated-emails.txt`.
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

oauth2-proxy logs in three categories, **all on by default** (`overview.md`): request, auth and
standard. Auth lines carry the operator's email and client address, and standard lines carry the
session: `stored_session.go` wraps refresh failures as
`error refreshing access token for session (%s)` with `SessionState.String()`, which prints
`Session{email:… user:… PreferredUsername:…}` (`pkg/apis/sessions/session_state.go:114`).

Policy, and the mechanism that makes it hold:

- `_REQUEST_LOGGING=false`, `_AUTH_LOGGING=false`, `_STANDARD_LOGGING=false`, and nginx
  `access_log off` with `error_log … crit` on every `server` block for this domain.
- Error-level output is gated by the same switch: `logger.Output` returns early when standard
  logging is disabled, whatever the level (`pkg/logger/logger.go:160-177`). So with all three off,
  neither the session summary nor the email is written, `docker logs` holds only what Docker itself
  records, and nothing is forwarded anywhere.
- **Diagnosing a login with logging off.** Auth messages also embed the session: a successful login
  calls `PrintAuthf(session.Email, req, AuthSuccess, "Authenticated via OAuth2: %s", session)`
  (`oauthproxy.go:993`) and `SessionState.String()` prints `Session{email:…}`; the failed-validation
  and removal paths do the same. Omitting `{{.User}}` is therefore not enough: the message itself
  carries the address.
  The safe diagnostic is `--auth-logging=true` with `--auth-logging-format` reduced to
  **timestamp and status only** — no `{{.User}}` and no `{{.Message}}` — and `--standard-logging`
  still off, which also drops the refresh-error channel (`logger.Output`). The cost is explicit:
  without the message you learn *that* a login was rejected, not *why*, so it is a last resort
  after the console's own reason codes and the provider audit log. Reproduce, read `docker logs`,
  then recreate the container with the normal env file. **Never** enable standard logging for this,
  and never add `{{.Message}}` back.
- #32 must test the diagnostic on **login success and operator removal**, not only on refresh
  failures: no configured email may appear in `docker logs` in any of the three cases.
- #32 must test it: force a refresh failure during the diagnostic run and assert the operator's
  email does not appear in `docker logs`.
- For Workspace accounts the provider's admin audit log covers who signed in and when.
- The console adds no third-party scripts, fonts or analytics and sends `Cache-Control: no-store` on
  HTML and JSON.

## Configuration (validated against the image)

Split by what the proxy actually reads. **Alpha config is loaded only with the `--alpha-config`
flag**: `OAUTH2_PROXY_ALPHA_CONFIG` is ignored, which was confirmed by `--config-test` failing with
`provider missing setting: client-id` while the providers were defined in YAML.

**Core, via environment:**

| Variable | Value |
|---|---|
| `OAUTH2_PROXY_COOKIE_SECRET` | 32 bytes (`openssl rand -hex 16`); must be 16/24/32 bytes, not base64 |
| `OAUTH2_PROXY_COOKIE_SECURE` / `_COOKIE_HTTPONLY` / `_COOKIE_SAMESITE` | `true` / `true` / `lax` |
| `OAUTH2_PROXY_COOKIE_EXPIRE` / `_COOKIE_REFRESH` | `12h` / `1h` |
| `OAUTH2_PROXY_AUTHENTICATED_EMAILS_FILE` | `/etc/aztarna/authenticated-emails.txt` (the directory mount puts the files at the root of `/etc/aztarna`) |
| `OAUTH2_PROXY_REDIRECT_URL` | `https://aztarna.igarciadelamo.es/oauth2/callback` |
| `OAUTH2_PROXY_REVERSE_PROXY` | `true` |
| `OAUTH2_PROXY_REQUEST_LOGGING` / `_AUTH_LOGGING` / `_STANDARD_LOGGING` | `false` |
| `OAUTH2_PROXY_EMAIL_DOMAINS` | **absent**, never `*` (`validator.go:80-100`) |

**Alpha, from the host file `/srv/aztarna/ops-auth/oauth2-proxy.yaml`, which is
`/etc/aztarna/oauth2-proxy.yaml` inside the container** (the directory is the mount point), passed as
the `--alpha-config` flag. Provider, PKCE, nonce, offline access, response headers and the listener
live here; the equivalent legacy variables are silently ignored
once alpha config is in use (`OAUTH2_PROXY_CODE_CHALLENGE_METHOD` was ignored, and
`OAUTH2_PROXY_HTTP_ADDRESS` left the process with no listener: it exited 0 without serving).

```yaml
server:
  bindAddress: 0.0.0.0:4180
providers:
  - id: google
    provider: oidc
    clientID: …            # secret material: the file is 0640, deploy + container group
    clientSecret: …
    code_challenge_method: S256        # snake_case here; the legacy env is ignored
    oidcConfig:
      issuerURL: https://accounts.google.com
      emailClaim: email
      insecureSkipNonce: false         # default is true
    loginURLParameters:
      - name: access_type
        default: [offline]            # Google only issues a refresh token with this
      - name: prompt
        default: [consent]            # re-issues a refresh token for an existing grant
injectResponseHeaders:
  - name: X-Auth-Request-Email       # replaces the legacy --set-xauthrequest
    values:
      - claimSource:
          claim: email
```

Verified on `quay.io/oauth2-proxy/oauth2-proxy:v7.15.0`: `--config-test` passes, **a real start
serves** (validation alone does not open the allowlist, so a wrong path passes it and fails later),
and the login redirect contains `access_type=offline`, `prompt=consent`, a `nonce`, and
`code_challenge` with `code_challenge_method=S256`. The cookie environment variables still take
effect alongside alpha config (the startup line reports `expiry:12h0m0s … refresh:after 1h0m0s`).
`#32` repeats both checks before touching application code.

**Files and permissions.** The image declares `User=65532` (`docker image inspect` on v7.15.0, the
distroless `static:nonroot` base), so that uid, not root, must be able to read: a root-only
assumption breaks startup with `permission denied`.

| Path | Owner / mode | Contents |
|---|---|---|
| `/srv/aztarna/aztarna.env` | deploy, `0600` | `MIN_VERSION_CODE`, `LATEST_VERSION_CODE`, `AZTARNA_OPS_GATE`, `AZTARNA_OPS_EMAILS` |
| `/srv/aztarna/ops-auth/` | deploy:65532, `0750` | mounted read-only at `/etc/aztarna` |
| `/srv/aztarna/ops-auth/oauth2-proxy.yaml` | deploy:65532, `0640` | alpha config above |
| `/srv/aztarna/ops-auth/authenticated-emails.txt` | deploy:65532, `0640` | one address per line |
| `/etc/nginx/snippets/aztarna-ops-gate.conf` | root, `0600` | gate secret for the vhost include |

Checked in this revision, both ways: with the directory `0750 1000:65532` and files `0640`, the
container uid reads them and `--config-test` passes; changing the group to `1000` produces
`permission denied`, which is the failure mode a `0600` directory or a root-only file would cause.
The directory needs traversal, the secret's two copies stay unreadable to other host accounts, and
root or the `docker` group can still read everything — that is the boundary stated above.

The gate secret is generated with `openssl rand -hex 32`. Rotation: update both copies,
`nginx -s reload`, recreate the app container. Recovery if login breaks: `/health` and `/v1/*` are
unaffected; use the sanitised diagnostic above and the previous files.

## Deployment

- oauth2-proxy as a second container, pinned by tag **and** digest
  (`quay.io/oauth2-proxy/oauth2-proxy:<version>@sha256:<digest>`), bound to `127.0.0.1:4180`,
  `--restart unless-stopped`, created once at host setup:

  ```sh
  docker run -d --name aztarna-ops-auth --restart unless-stopped \
    -p 127.0.0.1:4180:4180 --env-file /srv/aztarna/oauth2-proxy.env \
    -v /srv/aztarna/ops-auth:/etc/aztarna:ro \
    quay.io/oauth2-proxy/oauth2-proxy:<version>@sha256:<digest> \
    --alpha-config=/etc/aztarna/oauth2-proxy.yaml
  ```

  The alpha flag is on the command line because the environment form is ignored, and the mount is the
  directory, so the files are `/etc/aztarna/*`, not `/etc/aztarna/ops-auth/*`. The image runs as uid
  `65532`, so the files are `deploy:65532 0640` inside a `0750` directory (see Configuration).
- **`--config-test` is not a startup check**: it validates the schema but does not open the allowlist,
  so a wrong path passes it and fails at real startup. #32 checks both before touching application
  code.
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
| Operator removed from the file | after `docker restart`, the **next request of the existing session** is 401 (before the restart, either outcome is acceptable) |
| Atomic file replacement (`mv`) | not asserted either way. The watcher usually reloads, but the guarantee under test is the one after the restart |
| Cookie renewal | with `access_type=offline` in place, the session survives past the initial access token: login → token expiry → refresh → still authenticated, and the `Set-Cookie` from the subrequest reaches the browser |
| Console logout | cookie cleared; a second browser unaffected |
| Spoofed `X-Ops-Email` to nginx | ignored; only `auth_request` output is used |
| `X-Ops-Email` with a permitted address but no `X-Ops-Gate` | 403 |
| `rd` to another host | rejected; another local path accepted (documented) |
| `/opsX`, `/ops/../v1/…`, trailing-slash variants | no unprotected route to operational data |
| Proxy down | `/ops*` 503 (JSON for `/ops/api/*`), `/v1/*` and `/health` still serve |
| Private responses | `Cache-Control: no-store` on HTML and JSON |
| Diagnostic run | with auth logging on (timestamp and status only) and standard logging off, neither a successful login, nor a refused one, nor an operator removal leaves an email in `docker logs` |
| Config validity | the alpha config passes `--config-test` **and** a real start serves and reads the allowlist; the login redirect carries `access_type=offline`, `prompt=consent`, `nonce` and `code_challenge` with `S256` |
| Container permissions | uid 65532 reads the alpha config and the allowlist; changing the group makes it fail with `permission denied` |
