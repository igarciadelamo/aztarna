# ADR: access control for the private operations console

- **Status:** accepted. Decides
  [#31](https://github.com/igarciadelamo/aztarna/issues/31); implemented by
  [#32](https://github.com/igarciadelamo/aztarna/issues/32)
- **Date:** 2026-12-21

## Context

`/ops` will be a read-only console for diagnosing data freshness, the TLE refresh task, provider
failures, the weather budget and partial forecast failures. Only a handful of explicitly approved
email addresses may read it. Product users, UptimeRobot and the Android client must be unaffected.

Today production is one FastAPI container (one worker, one TLE volume) bound to
`127.0.0.1:8000`, behind the nginx that already terminates TLS and disables access logs. The backend
has no login, user database, session system or OAuth client, and three runtime dependencies.

## Decision

**Authenticate at the ingress with nginx `auth_request` against a pinned oauth2-proxy, using Google
as the OpenID provider and an exact email allowlist.** The backend stays free of authentication code.
Because the container port is reachable from the host, the backend also refuses `/ops` unless nginx
stamps the approved identity on the request, so a loopback request cannot bypass the boundary.

Rejected: in-app OIDC (FastAPI + an OIDC library). It keeps the deployment to one container, but it
makes the application own callback, session, CSRF and token validation for a page that only three
people will read, adds security dependencies to a service that currently has none, and duplicates a
solved problem. oauth2-proxy is maintained, pinned, and confines all of that to a component whose
only job is authentication.

| | A. nginx `auth_request` + oauth2-proxy | B. FastAPI + OIDC library |
|---|---|---|
| Existing nginx | Keeps TLS/proxying and gains the gate | Unchanged |
| Identity verification | Delegated to oauth2-proxy | Implemented by the library in-process |
| Email allowlist | Proxy file, plus the backend's header guard | Application code |
| Sessions | Proxy-owned HttpOnly cookie | Backend-owned session store or signed cookie |
| Deployment | One extra pinned container + nginx locations | No new container, new runtime dependencies |
| App complexity | One small guard on `/ops` | Callback, state/nonce/PKCE wiring, session, CSRF |
| Maintenance | Pin and watch one proxy release stream | Watch the library, keep the wiring correct |
| Privacy | Operator traffic reaches the provider, never the product path | Same, but tokens live in the app process |
| Cost | ~20 MB RSS, one more secret set | None |

## Topology

```text
Browser (operator)
  │  https://aztarna.igarciadelamo.es/ops
  ▼
nginx  ── auth_request ──► oauth2-proxy  127.0.0.1:4180  (provider: Google)
  │  on 401 (HTML) redirect to /oauth2/start?rd=…
  │  on 401 (/ops/api/*) return 401 JSON
  │  on 502 (proxy down) return 503, never proxy upstream
  │
  │  approved: proxy_set_header X-Ops-Email <verified email>   (any client copy is stripped)
  ▼
FastAPI container 127.0.0.1:8000  ── refuses /ops when X-Ops-Email is absent or not allowlisted
                                   ── /v1/* and /health unchanged, no auth
```

Who does what:

| Step | Owner |
|---|---|
| TLS, routing, log suppression | nginx (unchanged policy) |
| Provider login, callback at `/oauth2/callback`, session cookie | oauth2-proxy |
| Identity verification (issuer, audience, verified email) | oauth2-proxy |
| Exact email authorization | oauth2-proxy (`--authenticated-emails-file`) **and** the backend's allowlist header check |
| Authorizing `/ops` HTML and `/ops/api/*` | nginx `auth_request` + backend header guard |

## Identity provider

Google OIDC (`--provider=google`, `--oidc-issuer-url=https://accounts.google.com`).

- Google accounts can be registered with a non-Gmail address, so an operator is not forced to own a
  Gmail mailbox. The allowlist is still an exact address, never a domain: `--email-domain=*` combined
  with `--authenticated-emails-file` means "any verified Google identity, but only these addresses".
- Scopes: `openid email` only. No Drive, Gmail, contacts or calendar.
- The email must be verified by the provider. oauth2-proxy is run with
  `--insecure-oidc-allow-unverified-email=false` (default) so an unverified claim cannot pass.
- Matching is exact and case-insensitive on the address as Google returns it; no alias, plus-address
  or dot normalization is implemented by us.
- Setup: an OAuth client of type "Web application" in a Google Cloud project, one authorized redirect
  URI (`https://aztarna.igarciadelamo.es/oauth2/callback`), publishing status "In production" once
  every operator has logged in at least once while it was in "Testing" with them as test users.
  Leaving it in "Testing" would expire refresh tokens every 7 days and break sessions weekly.

## Protected paths

| Path | Behaviour |
|---|---|
| `/ops`, `/ops/` | HTML console. Unauthenticated → `302 /oauth2/start?rd=<path>` |
| `/ops/api/*` | JSON snapshot. Unauthenticated → `401 {"error":"UNAUTHENTICATED"}` (never HTML) |
| `/oauth2/*` | The proxy's own login, callback, sign-out and static assets; nothing else is routed there |
| `/v1/*`, `/health`, `/docs`, `/openapi.json` | Public, exactly as today |

nginx matches the three private prefixes explicitly (`location = /ops`, `location /ops/`) and the
comment in `deploy/nginx-site.conf` records why: a future `/opsomething` route must not inherit auth
silently, and a missing trailing slash must not bypass it.

## Session and browser security

- Cookie: `--cookie-name=_aztarna_ops`, `--cookie-secure=true`, `--cookie-httponly=true`,
  `--cookie-samesite=lax`, no `--cookie-domain` (host-only), `--cookie-expire=12h`,
  `--cookie-refresh=1h` so the provider is reconsulted hourly.
- oauth2-proxy owns OIDC state, nonce, PKCE and login CSRF; the backend never sees a token.
- Terminal sign-out is the proxy's `/oauth2/sign_out` followed by the Google session; the console
  tells the operator that a full sign-out also ends the Google session.
- **Revocation window:** editing `authenticated-emails.txt` and restarting the proxy blocks new
  logins immediately; an existing session survives until its cookie expires (≤ 12 h) because
  oauth2-proxy keeps its own session. To cut access off at once, rotate `OAUTH2_PROXY_COOKIE_SECRET`
  and restart, which invalidates every session.
- Post-login redirects: only `rd` values that start with `/ops` are accepted
  (`--whitelist-domain` unset, `--skip-provider-button` off).
- Sensitive responses carry `Cache-Control: no-store` (nginx for `/ops*`, FastAPI for `/ops/api/*`).
- No token in `localStorage`, no token in query strings, no shareable links: the session is a
  HttpOnly cookie on this host only.

## Fail-closed behaviour

| Situation | Result |
|---|---|
| Proxy unreachable | `auth_request` gets 502 → nginx answers `503` for `/ops*`; `/v1/*` and `/health` unaffected |
| No identity header (direct `127.0.0.1:8000/ops`) | Backend answers `403 FORBIDDEN`; the header is only ever set by nginx |
| Operator not in the allowlist | oauth2-proxy answers 403; the backend would also refuse the email |
| Missing or invalid auth config | the proxy does not start; `/ops` returns 503; nothing falls back to open |
| Local development | `/ops` requires `AZTARNA_OPS_DEV_EMAIL`; without it the route does not exist. `/dev` keeps its current `AZTARNA_DEV_UI=1` behaviour and stays 404 in production |

The trusted header is `X-Ops-Email`. nginx clears any inbound copy before setting it
(`proxy_set_header X-Ops-Email "";` then `proxy_set_header X-Ops-Email $ops_identity;` where
`$ops_identity` comes from `auth_request_set ... $auth_email`). A header typed by a client is
therefore discarded, and the app never trusts a header from an untrusted hop.

## Configuration

Three files on the host, owned by the deploy user, mode `600`, outside the image:

| File | Contents |
|---|---|
| `/srv/aztarna/aztarna.env` | unchanged plus `AZTARNA_OPS_EMAILS` (same exact addresses, comma-separated): the backend's own guard, so a loopback request cannot reach `/ops` |
| `/srv/aztarna/oauth2-proxy.env` | `OAUTH2_PROXY_CLIENT_ID`, `OAUTH2_PROXY_CLIENT_SECRET`, `OAUTH2_PROXY_COOKIE_SECRET` (32 random bytes, base64), `OAUTH2_PROXY_EMAIL_DOMAINS=*`, `OAUTH2_PROXY_AUTHENTICATED_EMAILS_FILE=/etc/aztarna/authenticated-emails.txt`, callback URL and provider flags |
| `/srv/aztarna/authenticated-emails.txt` | one approved address per line, mode `600`, mounted read-only |

The allowlist lives twice on purpose: the proxy decides who may enter, the backend refuses a
request whose stamped identity it does not recognise. Both are edited together; a mismatch fails
closed (403) rather than open.

Secrets are generated on the host (`openssl rand -base64 32`), never committed, never in the image,
never in CI output and never in an issue or PR. Rotation: create a new client secret in Google Cloud,
replace the value, restart the proxy container, then delete the old secret. Recovery if login breaks:
the app and `/health` are unaffected; an operator with SSH can read the proxy container logs on the
host and restore the previous env file.

## Deployment

- oauth2-proxy runs as a second container, image pinned by tag **and** digest
  (`quay.io/oauth2-proxy/oauth2-proxy:<version>@sha256:<digest>` — pin the digest, a moving tag is not
  a version), bound to `127.0.0.1:4180`, `--restart unless-stopped`.
- It is created once at host setup with `docker run`; the deploy workflow still recreates only the
  application container, so a backend deploy never touches the auth path.
- No Compose migration for two containers with one rarely-changed service; revisit when a third
  service appears, which is when `docker run` stops being readable.
- Logging: `--request-logging=false` (default) and no access log; error logs are scrubbed of
  authorization codes, cookies and tokens before they reach support tickets. nginx keeps
  `access_log off` on every `server` block for this domain.
- Privacy: the provider receives operator login traffic only. No product request touches it, and no
  third-party analytics or fonts are added to the console.

## Consequences

- Public API, `/health`, the deploy smoke check, Docker liveness and the production `/dev` behaviour
  are unchanged: the auth boundary covers `/ops*` only.
- The console has a real identity to show (the approved email) without the product knowing anything
  about users.
- Cost: one more container (~20 MB RSS), one more set of secrets, and a weekly-proof Google client
  configuration.
- The backend owns a small guard (`X-Ops-Email` present and allowlisted) and nothing else about auth.

## Test matrix (delivered with #32)

| Case | Expected |
|---|---|
| Approved email | `/ops` 200, `/ops/api/status` 200 JSON |
| Denied email (valid Google account) | 403 from the proxy; no page, no JSON |
| Unverified identity | refused by the proxy |
| Anonymous `/ops` | 302 to `/oauth2/start?rd=/ops` |
| Anonymous `/ops/api/status` | 401 JSON, never HTML |
| Invalid or expired session | same as anonymous; the page shows "session expired, sign in again" |
| Removed operator | blocked on the next login; existing session cut by cookie-secret rotation |
| Spoofed `X-Ops-Email` to nginx | stripped; identity only from the proxy |
| Spoofed `X-Ops-Email` to `127.0.0.1:8000` | 403 |
| `/opsX`, `/ops/../v1/…`, trailing-slash variants | no unprotected route to operational data |
| Bad callback state or `rd` to another host | rejected |
| Proxy down | `/ops*` 503; `/v1/*` and `/health` still serve |
| `/health`, `/v1/sky-forecast`, deploy smoke, Docker liveness | unchanged |
