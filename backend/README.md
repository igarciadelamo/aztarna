# Aztarna — Backend

Lightweight stateless REST API (`GET /v1/sky-forecast`) in **Python (FastAPI + Skyfield)**. See
[`../PRODUCT.md`](../PRODUCT.md) for the API contract, the thin-client principle and privacy rules.

## Quick Start

```
make setup   # deps, ephemeris, git pre-commit hook (needs uv: brew install uv)
make run     # API on http://127.0.0.1:8000
```

**Dev console: http://127.0.0.1:8000/dev.** A concept preview of the app, built from the live API,
plus a dev panel:
- **Phone preview:**
  - hero card with a verdict ("Worth going out tonight" or an honest rest state with the next clear
    chance), a live countdown and a sky dome showing where to look (satellite path or best-view point)
  - agenda grouped by night (cloudy events dimmed)
  - detail sheet with facts, a notification preview and tips in real English text (from `tips.py`)
  - a **Night vision** toggle that turns the whole UI dim red
- **Dev panel:** search a place by name, use your browser location, or type lat/lon. It also shows
  `/health` and the raw JSON.
- **Shareable URLs:** `?lat=&lon=&event=<id or "first">&mode=red`.
- **Availability:** only under `make run` (`AZTARNA_DEV_UI=1`). Docker and production return 404 for
  `/dev`.

## Documentation

- [`docs/data-pipeline-and-sources.md`](docs/data-pipeline-and-sources.md) — external data sources,
  rate limits, fallback behavior and the canonical `NormalizedSkyEvent` format.
- [`docs/ops-console-auth.md`](docs/ops-console-auth.md) — authentication for the private `/ops`
  console: Authlib OIDC inside FastAPI, a signed session cookie, an exact email allowlist and
  fail-closed rules (#31, #32).

## Setup

### Tooling: uv
- The project is managed with [uv](https://github.com/astral-sh/uv) (Astral, actively maintained).
- `pyproject.toml` and `uv.lock` are committed. `.python-version` pins Python 3.13.
- Runtime dependencies: `fastapi`, `uvicorn`, `skyfield`. HTTP calls (CelesTrak, Open-Meteo) use the stdlib `urllib`.
- Dev dependencies (`uv add --dev`): `pytest`, `ruff`, `httpx2`, `pre-commit`.

| Task | Command |
|---|---|
| Install deps, ephemeris + git pre-commit hook | `make setup` (needs uv: `brew install uv`) |
| Run locally (dev console http://127.0.0.1:8000/dev, API docs `/docs`) | `make run` |
| Test | `make test` |
| Lint / format check | `make lint` |
| Auto-fix lint + format | `make format` |
| Build and run the Docker image | `make docker` |
| English Android strings for tip codes | `make tips-strings` (see `android/README.md`) |

**Pre-commit hook** (`.pre-commit-config.yaml` at the repo root, installed by `make setup`): on each
commit that touches `backend/`, it runs `ruff check --fix`, `ruff format` and `pytest`. If a hook
changes files, the commit stops; review the changes, `git add` them and commit again. The tools run
from `backend/uv.lock`, so their versions match `make lint`.

### Local console (fake IdP)

The console can be exercised offline with the same fake provider the tests use:

```
# Terminal 1: fake OIDC provider on 127.0.0.1:8099
uv run python tests/fake_idp.py

# Terminal 2: the app with the console enabled
AZTARNA_OPS_SESSION_SECRET="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')" \
AZTARNA_OPS_CLIENT_ID=local-client \
AZTARNA_OPS_CLIENT_SECRET=local-secret \
AZTARNA_OPS_ALLOWED_EMAILS=ops@example.invalid \
AZTARNA_OPS_PUBLIC_URL=http://127.0.0.1:8000 \
AZTARNA_OPS_METADATA_URL=http://127.0.0.1:8099/.well-known/openid-configuration \
uv run uvicorn aztarna.main:app --no-access-log
```

Open <http://127.0.0.1:8000/ops>. The page polls `/ops/api/status` every 5 s, pauses when the tab is
hidden, and shows the health summary, source checks, weather budget/cache, forecast cache, TLE
heartbeat/epochs and recent events. The fake provider is a test double, not a conformance suite;
the real Google client, consent and nginx are manual checks listed under
[Deployment](#deployment-production).

### Routes

| Route | Purpose |
|---|---|
| `GET /v1/sky-forecast?lat=&lon=` | The only product endpoint (`PRODUCT.md` §5). `400` on invalid coordinates. Responses are cached in memory for 5 min per rounded coordinate. |
| `GET /v1/app-version?version_code=` | Update gate: returns `min_version_code`, `latest_version_code` and `action` (`FORCE_UPDATE` / `SUGGEST_UPDATE` / `NONE`). See `PRODUCT.md` §5. |
| `GET /health` | Always `200` while serving. Returns `{"status": "ok" \| "degraded", "tle_age_hours", "weather_budget_left"}`. `degraded` means no CelesTrak download for 48 h, the hourly refresh task has not completed a check for 90 min (`TLE_CHECK_GRACE_S`), or this hour's weather budget is spent; point an uptime monitor's keyword alert at it. |
| `GET /ops`, `GET /ops/` | Private read-only operations console (HTML; polls `/ops/api/status`; `Cache-Control: no-store`). Anonymous requests get `302 /ops/auth/login`. |
| `GET /ops/api/status` | Private read-only operational JSON (`no-store`), including the `/health` summary. Anonymous requests get `401 {"error":"UNAUTHENTICATED"}`, never HTML. |
| `GET /ops/auth/login`, `GET /ops/auth/callback` | OIDC login flow handled by Authlib (state, nonce, PKCE S256). |
| `POST /ops/auth/logout` | Clears the console session and returns `302 /ops`. |
| `GET /about`, `GET /about/` | Public Aztarna homepage used for Google OAuth brand verification; describes the service and links to privacy and terms. |
| `GET /about/privacy`, `GET /about/terms` | Public privacy policy and terms of service. |
| `GET /dev` | **Local only** (`AZTARNA_DEV_UI=1`, set by `make run`; 404 in Docker): app concept preview plus dev panel (`aztarna/dev.html`). See Quick Start. |
| `GET /docs`, `GET /openapi.json` | Generated by FastAPI: the API contract, always in sync with the code. |

No other routes are planned. `/about*` are public static pages for OAuth publishing; `/` stays a
404. `/ops*` exists only when the console configuration is complete and valid; otherwise those
paths are a 404 and nothing else changes.

### Code Layout

    backend/
    ├── pyproject.toml, uv.lock, .python-version
    ├── Dockerfile, .dockerignore
    ├── deploy/              # production nginx vhost + rate limit (README § Deployment)
    ├── aztarna/
    │   ├── dev.html         # Local dev console served at /dev (make run only)
    │   ├── main.py          # FastAPI app, all routes, startup (TLE warm-up)
    │   ├── models.py        # Pydantic: ForecastResponse, NormalizedSkyEvent
    │   ├── operations.py    # Process-local state: TLE heartbeat, source/weather observations, events
    │   ├── ops.py           # Private /ops router: OIDC login, session guard, logout
    │   ├── ops_status.py    # Read-only /ops/api/status snapshot (no downloads or forecasts)
    │   ├── public_pages.py  # Public /about branding pages (OAuth publishing)
    │   ├── public/          # index.html, privacy.html, terms.html
    │   ├── forecast.py      # Orchestration: sources → weather → evaluation → timing → tonight
    │   ├── evaluation.py    # Worth-looking thresholds (PRODUCT.md §2)
    │   ├── weather.py       # Open-Meteo + in-memory TTL cache (enrichment, not an event source)
    │   ├── astro.py         # Shared Skyfield helpers: ephemeris, nights, best view, compass codes
    │   ├── sources/
    │   │   ├── __init__.py    # EventSource interface + SOURCES registry
    │   │   ├── satellites.py  # CelesTrak fetch + Skyfield SGP4 passes (ISS, Tiangong)
    │   │   ├── sky.py         # Full/super moons, oppositions, conjunctions, lunar eclipses
    │   │   └── meteors.py     # Static shower table, evaluated for the peak night
    │   └── data/
    │       ├── meteor_showers.json
    │       └── de421.bsp      # git-ignored; downloaded by `make setup` / Docker build
    └── tests/

There is one file per data source, and nothing more until a file actually grows too large.

### Event Sources (calculation abstraction)
Every calculation backend implements one interface (`aztarna/sources/__init__.py`):

```python
class EventSource(Protocol):
    def events(self, lat, lon, start, end) -> list[NormalizedSkyEvent]: ...
```

To add a backend (Skyfield, the static shower table, a future library or API), implement `events()`
and append an instance to `SOURCES`. The pipeline (`forecast.py`) merges all sources and sorts them
by time. If a source raises, only that source's events are dropped, never the whole response.

**Registered sources:** `SkySource`, `SatelliteSource`, `MeteorSource`. Tests in
`tests/test_sources.py` check them against published facts (eclipse times, opposition dates, moon
phase at meteor peaks) and run offline: `tests/conftest.py` blocks network access, and satellites
use a fixture TLE.

**Known simplifications** (marked `ponytail:` in the code):
- Meteor peaks use a fixed calendar date (±1 day).
- Satellite brightness uses a diffuse-sphere model (±1 mag).
- Eclipse partial-phase length assumes a constant Moon speed (a few minutes off).
- Best viewing time is sampled every 10 minutes.
- Polar night (Sun never above −6°) yields no night-based events.

### State (the service is stateless per request, but not per process)
- **TLE file:** `$DATA_DIR/stations.tle` (Docker volume), so a container restart does not refetch it
  and risk a CelesTrak IP block. It is refreshed at startup, on request and by the hourly task when
  older than 24 h. A failed fetch keeps the old file and is retried at most hourly. Orbit data older
  than 7 days yields no satellite events.
- **TLE downloads** run in a daemon thread (`satellites.start_refresh`), never under the state lock:
  readers keep serving the previous file while a download is in flight, and a request never waits
  for the network. An attempt that has not answered after 60 s (`ABANDON_S`) stops owning the slot, so
  a later check can retry, and shutdown does not wait for it: a thread cannot be cancelled, so the
  honest answer is to stop waiting. Each attempt writes its own temp file before the atomic replace,
  and only publishes if it still owns the generation, so an abandoned or superseded thread cannot
  restore stale data; a killed process can leave a `stations.*.tmp` behind, which nothing reads.
  The retry throttle is a hard limit for every caller: at most one attempt per `RETRY_S`, whichever
  path triggered it. When an attempt is outstanding past `ABANDON_S` and the throttle forbids
  another, the scheduled check records a failure instead of a skip, so `/health` still degrades.
- **TLE refresh heartbeat:** `operations.py` records when the hourly background task starts and
  completes a check. `/health` degrades when no check has completed for 90 min, even with a fresh
  file: otherwise a task that dies or hangs stays invisible until the file is 48 h old. Only the task
  reports there, so traffic cannot mask a dead scheduler. When a download is already in flight the
  check awaits that attempt instead of counting it as done, and when the throttle forbids retrying a
  stalled one it records a failure; either way a hung download ends up as an unfinished check. It is
  process-local: a restart clears it and is not evidence that an earlier incident was resolved.
- **Weather cache:** an in-memory dict keyed by rounded coordinates, with a TTL. It holds no other
  user data.
  This is a per-process cache, so it only works with a single worker and a single instance. Move it
  to Redis if we ever scale out.
- **Weather budget:** at most 300 Open-Meteo calls per hour (`MAX_FETCHES_PER_HOUR` in
  `weather.py`), about 7,200 a day against the free tier's 10,000. Over budget, the server serves
  cached weather or `WEATHER_UNKNOWN`, never "clear". This stops one client cycling through
  coordinates from exhausting the quota for everyone, without tracking IPs.
- **Ephemeris:** `de421.bsp` is downloaded at image build time and baked into the image, so nothing
  is fetched at runtime.
- **Ops observations:** process-local and read-only: per-source last result (including "never run"
  vs "ran with zero events"), weather budget and cache aggregates, TLE heartbeat, file age, epochs
  and the 7-day cutoff, plus a bounded event ring. `/ops/api/status` only reads this state; it never
  triggers a download, a forecast or an upstream call. The `/ops` page renders that snapshot and
  polls it every 5 s. A restart clears it.

### Configuration (environment variables)

| Variable | Default | Purpose |
|---|---|---|
| `MIN_VERSION_CODE` | `1` | Lowest app `versionCode` allowed; anything older gets `FORCE_UPDATE`. |
| `LATEST_VERSION_CODE` | `1` | Newest published `versionCode`; anything older gets `SUGGEST_UPDATE`. Bump it after each Play release. |
| `DATA_DIR` | `data` locally, `/data` in Docker | Location of the TLE file (`backend/data/` locally, git-ignored). |
| `AZTARNA_OPS_SESSION_SECRET` | — | Signs the `/ops` session cookie; at least 32 bytes. Rotating it logs every operator out. |
| `AZTARNA_OPS_CLIENT_ID`, `AZTARNA_OPS_CLIENT_SECRET` | — | Google OAuth "Web application" client for the console. |
| `AZTARNA_OPS_ALLOWED_EMAILS` | — | Exact operator addresses, comma-separated. Compared lowercased. |
| `AZTARNA_OPS_PUBLIC_URL` | — | Public base URL used for `redirect_uri`, e.g. `https://aztarna.igarciadelamo.es`. The callback is `${AZTARNA_OPS_PUBLIC_URL}/ops/auth/callback`. |
| `AZTARNA_OPS_METADATA_URL` | Google discovery | Optional OIDC discovery URL. Point it at the local fake provider for development and tests. |
| `AZTARNA_IMAGE_SHA` | `unknown` locally; commit sha in CI | Baked into the image from the `GIT_SHA` build arg and shown by `/ops/api/status`. Do not set it in `aztarna.env`: that would override the image value with a stale commit. |

All five required `AZTARNA_OPS_*` values must be present and valid. If one is missing or invalid,
the `/ops` router is not registered at all: `/ops` is a 404 and there is no partial mode or
"skip auth" switch. Local development uses the same variables with `AZTARNA_OPS_PUBLIC_URL` set to
the local base and `AZTARNA_OPS_METADATA_URL` pointing at a fake provider.

### Docker
A single image built from a multi-stage `Dockerfile`:
1. **Build stage:** `python:3.13-slim`, with the uv binary copied from `ghcr.io/astral-sh/uv:0.13.9`.
   It runs `uv sync --locked --no-dev` and downloads the `de421.bsp` ephemeris into the image.
2. **Runtime stage:** `python:3.13-slim` with only `.venv` and the code. Runs as a
   non-root user, exposes port `8000`, and has a `HEALTHCHECK` on `/health`. The commit sha is
   passed as the `GIT_SHA` build arg and exposed as `AZTARNA_IMAGE_SHA` for `/ops/api/status`.
3. **Command:** `uvicorn aztarna.main:app --host 0.0.0.0 --port 8000 --no-access-log --workers 1`.
   `--no-access-log` enforces the privacy rule that no IP logs are kept (`PRODUCT.md` §3), and
   `--workers 1` is explicit so nobody scales it out by accident (see [Scaling](#scaling)).

```
make docker   # = docker build -t aztarna-backend . && docker run --rm -p 8000:8000 -v aztarna-data:/data aztarna-backend
```

There is no `compose.yaml`: it is a single service with one volume, so `docker run` covers it. Add
Compose when a second service (e.g. Redis) appears.

### CI (`.github/workflows/backend.yml`)
Runs on PRs and pushes to `main` that touch `backend/`:
1. **test:** `uv sync --locked`, ephemeris (cached), `make lint`, `make test`.
2. **image:** builds the Docker image with `GIT_SHA=${{ github.sha }}`. On `main` it also pushes
   `ghcr.io/igarciadelamo/aztarna-backend:latest` and `:<sha>`.

Deploying is a separate workflow (`.github/workflows/deploy-backend.yml`) so it stays a manual
decision, not a side effect of every merge. See [Deployment](#deployment-production).

### Deployment (production)

**Target:** the production VM (Spanish provider), behind the nginx that already serves
`igarciadelamo.es`. Public URL: **`https://aztarna.igarciadelamo.es`** — this is baked into the
Android client, so treat it as final.

One container, one volume, one port. nginx terminates TLS and publishes only the proxy; the
container binds to `127.0.0.1:8000`, so Docker never opens the port past the firewall.

**Private operations console:** `/ops` is served only when the five required `AZTARNA_OPS_*`
variables are present and valid in `/srv/aztarna/aztarna.env`; otherwise the router is not
registered and `/ops` is a 404. Authentication happens **inside** FastAPI with Authlib (OIDC) and a
signed session cookie, with an exact email allowlist. No second container and no nginx auth
plumbing are added; `/health` and `/v1/*` stay public exactly as today.

**Google OAuth publishing:** for an External app in production, the Branding "App Domain" links
are:

- Homepage: `https://aztarna.igarciadelamo.es/about/`
- Privacy policy: `https://aztarna.igarciadelamo.es/about/privacy`
- Terms of service: `https://aztarna.igarciadelamo.es/about/terms`

The privacy link is also linked from the homepage and from the console footer, and all links live
under the authorized domain `igarciadelamo.es`. The pages are public static HTML with no auth.

Two rules that follow from it:

- **Revoking an operator:** remove the address from `AZTARNA_OPS_ALLOWED_EMAILS` in
  `/srv/aztarna/aztarna.env` and **recreate the container** (the deploy already does); the next
  request with an existing session is refused. Rotating `AZTARNA_OPS_SESSION_SECRET` logs everyone
  out at once.
- **Session lifetime is fixed at 12 h and not renewed.** Revoking the app's access in Google, or
  signing out of Google, does not end an existing console session before it expires. That is the
  accepted cost of not keeping refresh tokens in the process.

**Manual checks not covered by the offline suite:** the tests use a fake OIDC provider on loopback.
Before relying on the console, verify with a real Google client (consent, a real id_token, a
revoked grant), with nginx in front (`redirect_uri` and no bypass), and with a deployed container
whose `AZTARNA_OPS_*` variables are missing (it must return 404). Those are not validated by
`make test`.

**One-time host setup.** Docker must be installed before the deploy user is created, because the
`docker` group does not exist until then. The user's name is arbitrary: it only lives in the
`SSH_USER` secret, so any account works. That user needs:

- membership in the `docker` group;
- `/srv/aztarna/data` owned by uid `1000` (the uid the container runs as), regardless of the host
  user's name. Verify that uid 1000 can write there, not just root;
- `/srv/aztarna/aztarna.env`, owned by the deploy user with mode `600`, containing
  `MIN_VERSION_CODE=1` and `LATEST_VERSION_CODE=1`. The Docker client that reads `--env-file` runs
  as the deploy user, so a root-owned file makes the deploy fail.

**Security note:** membership in the `docker` group is equivalent to root on the host (anyone in it
can mount the filesystem or run a privileged container). The key can be generated locally, but it
must be exclusive to this deploy user: delete the local copy once the secret is uploaded and never
reuse it anywhere else.

Firewall: 22, 80, 443. Nothing else.

**DNS:** an `A` record for `aztarna.igarciadelamo.es` pointing at the same IP as the static site.

**nginx + TLS:** install the two files from [`deploy/`](deploy/) and bootstrap the certificate with
Certbot. Certbot needs the vhost answering on `:80` before it can validate, and nginx will not load
a vhost whose certificate is missing, so the order matters: first a minimal `:80` vhost that only
serves the ACME challenge, then the real vhost once the certificate exists.

Renewal is automatic (Certbot's systemd timer). `nginx.conf` sets a global `access_log`, which every
vhost inherits, so each `server` block for this domain (port 80 and 443) turns it off explicitly;
both keep `error_log ... crit`. `deploy/nginx-limit.conf` adds a per-IP `limit_req` in front of the
API (issue #6). All of it must survive any regeneration of the config.

**GitHub setup:** an environment called `production` (add required reviewers there if the deploy
should wait for approval) and these repository secrets:

| Secret | Value |
|---|---|
| `SSH_HOST` | VM address |
| `SSH_USER` | the deploy user's name; it can be any account |
| `SSH_PRIVATE_KEY` | private key whose public half is in the deploy user's `authorized_keys` |
| `SSH_KNOWN_HOSTS` | the host's pinned public keys, generated by scanning the host |
| `SSH_PORT` | optional; the workflow uses `22` when unset |

Pin the host key by scanning the host and comparing the fingerprints with the server's own host
keys before saving the result, so a man-in-the-middle cannot be pinned by mistake.

**SSH key:** use a new key pair exclusive to this deploy user, with no passphrase (the workflow
cannot type one). If the server only accepts public-key authentication, `ssh-copy-id` as the new
user cannot work because there is no way in yet: log in as root and install the public half in that
user's `authorized_keys` (`.ssh` directory mode `700`, file mode `600`, both owned by the user), then
compare the fingerprints on both sides to confirm the right key landed. Upload the private half from
the file as the `SSH_PRIVATE_KEY` secret rather than pasting it.

No registry secret: the workflow logs in to GHCR over SSH with the job's own `GITHUB_TOKEN`
(`packages: read`), pulls, and logs out again. The package stays private and the host stores no
long-lived credential.

**Deploying:**

1. Merge to `main` and wait for `backend.yml` to push the image.
2. Run **Actions → deploy-backend → Run workflow** and leave `image_tag` as `latest` (or pass the full
   sha to pin a build).
3. Alternatively push a `deploy/*` tag to deploy that commit.

Either path pulls the image, recreates the container (a few seconds of downtime), and fails unless
`https://aztarna.igarciadelamo.es/health` reports `"status": "ok"`.

**TLE refresh:** startup warms the orbital data, then a background task checks it hourly, even
without forecast traffic. Fresh files are reused for 24 h; failed downloads keep the previous file
and are retried no more than once per hour. Downloads run off the event loop so health checks remain
responsive. The task stops with the application; no host cron or extra container is needed.

**First boot:** the initial CelesTrak TLE download can exceed its 10 s timeout. The container is
healthy but `/health` reports `degraded` with `tle_age_hours: null`, so the last workflow step
fails. Check the container logs; the background task retries within an hour, or restarting the
container forces another download at startup. The TLE file persists in `/data`, so later deploys
should not hit this.

**Rollback:** run the `deploy-backend` workflow with `image_tag` set to the full sha of a previous
commit. The sha must belong to a commit that actually published an image; a commit that only touched
`android/` has none. Find one in a `backend.yml` run on `main` whose conclusion is `success`; only
those runs pushed an image.

### Scaling

**Stay at one instance and one worker.** The service is stateless per request but not per process:
the TLE file lives on disk and the weather cache plus the hourly Open-Meteo budget live in memory
(`weather.py`). A second replica would double the budget against the free tier and split the cache;
a second worker would do the same within one container, which is why the image pins `--workers 1`.

Upgrade path, when it is worth it: move the weather cache and the budget counter to Redis, put the
TLE file in shared storage, then scale horizontally. Until then, deploy configs and any future
orchestration must pin **1 replica × 1 worker**. Deploys recreate the single container; that is
expected, not a bug.


### Release Checklist
**Backend release:**
- [ ] CI is green on `main` and `backend.yml` has pushed the image to GHCR.
- [ ] Run **Actions → deploy-backend** with `image_tag: latest` (or the sha you want to pin).
- [ ] The workflow exits green: it only passes when `/health` reports `"status": "ok"`.
- [ ] `/health` with `"status": "ok"` is the smoke test. `/v1/sky-forecast` can return `events: []`
      for days without being broken (visible satellite passes come in batches), so an empty list is
      not a failure.
- [ ] Uptime monitor: alert when `"status":"ok"` is missing from
      `https://aztarna.igarciadelamo.es/health` (UptimeRobot keyword type, "Keyword does not exist").
      This also catches 5xx, timeouts and expired certificates, which a `degraded` alert would not.

**Android release:**
- [ ] After the new version is live on Play, bump `LATEST_VERSION_CODE` on the server (users get `SUGGEST_UPDATE`).
- [ ] Only if older versions break against the API: bump `MIN_VERSION_CODE` (users get `FORCE_UPDATE`).

A small script on the VM could do these bumps over SSH (edit the env file, restart the container);
add it when we release often enough to need it.

**Yearly:**
- [ ] Update `aztarna/data/meteor_showers.json` from the new IMO calendar PDF (dates, ZHR).
- [ ] Before the next release that touches satellites, re-check magnitudes against Heavens-Above.
  If they've drifted, refit `TRACKED` in `sources/satellites.py` and update the test reference.

**App (one-off):**
- [x] About screen shows "Weather data by Open-Meteo.com" (CC BY 4.0 requirement).
