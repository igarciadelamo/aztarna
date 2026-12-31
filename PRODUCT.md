# Aztarna — Product Definition & Technical Architecture

## 1. Identity & Purpose
- **Name:** **Aztarna** (*"footprint"* or *"trail"* in Basque). Minimalist, exotic, easy to pronounce in English, free of direct naming collisions in the astronomy space, and evocative of satellite trails and shooting stars.
- **Purpose:** Personal Android portfolio project built for continuous learning and clean publication on Google Play. No commercial monetization or ads.
- **Core Philosophy:** Zero/minimal operational cost, strict user privacy by design, and zero friction.

---

## 2. Functional Scope (MVP vs. Future)

### Version 1 (MVP)
- **Supported Events (fixed MVP list):**
  - Satellites: ISS and Tiangong passes.
  - Meteor showers: the ~10 major showers in the static table (see pipeline doc §2.4).
  - Moon: full moon, supermoon (full moon with geocentric distance < 360,000 km) and total or
    partial lunar eclipses. Penumbral eclipses are excluded because they are barely visible.
  - Planets: oppositions of Mars, Jupiter and Saturn; conjunctions closer than 2° between bright
    planets (Mercury, Venus, Mars, Jupiter and Saturn) or with the Moon.
- **"Is It Worth Looking?" Filter:** Runs on the server only. Evaluates local visibility (apparent brightness/magnitude, maximum elevation above the horizon) and forecasted cloud cover to discard events that are faint or obscured by bad weather. Initial thresholds (defaults, to be tuned after field testing):

  | Category | Worth looking when |
  |---|---|
  | All | Cloud cover ≤ 30% in the event window. Unknown weather → not recommended (`WEATHER_UNKNOWN`). |
  | Satellite | Magnitude ≤ 0, max elevation ≥ 30°, Sun ≤ −6° (observer in darkness), satellite sunlit. |
  | Planet | Elevation ≥ 15° during darkness (Sun ≤ −12°). |
  | Meteor shower | Effective rate ≥ 20/h **and** (moon illumination ≤ 50% **or** Moon below horizon at peak). |
  | Moon / eclipse | Moon elevation ≥ 10° during the event. |

  Assumes a suburban sky (~Bortle 5); light pollution is not modeled.
- **"Tonight" definition:** From local civil dusk (Sun at −6°) to the next civil dawn, computed by the server for the rounded location and returned as `tonight.dusk` / `tonight.dawn` (UTC). The client only formats them in the device time zone. During the day, "tonight" is the coming night. During a night, it stays that night until dawn, because many satellite passes happen just before dawn. In that case `valid_until` is set to that dawn, so the app re-syncs instead of showing an ended night all day.
- **Proactive Alerts:** Silent background evaluation that triggers local notifications in advance *only* when visual and weather conditions align.
- **App Home Experience:** Clean, single-screen Material 3 interface displaying:
  - **Tonight's Hero Card:** Highlights the top worthwhile event or displays an honest rest state (*"Overcast sky or no notable events tonight"*).
  - **Upcoming Agenda:** Minimalist chronological list for the next 3–5 days with visibility indicators.
  - **Brand bar:** the launcher mark and the wordmark, with one action: About.
  - **About:** says what the app does with your data and credits Open-Meteo, Skyfield and CelesTrak
    (the CC BY 4.0 requirement).
- **Location & Privacy:** Relies on approximate location (`ACCESS_COARSE_LOCATION`) with a manual city selector fallback. Coordinates are rounded to 1 decimal (~11 km) before leaving the device. The backend forwards them only to the weather provider, keeps them only in an in-memory cache with a TTL, and never writes them to disk or logs.
- **Monetization:** 100% ad-free (no AdMob or third-party tracking SDKs).

### Version 2 (Future Iterations)
- Home screen widget displaying the next clear-sky window.
- Lightweight sky compass orientation powered by device sensors (accelerometer/magnetometer).
- Granular user filters for event categories and minimum brightness thresholds.

---

## 3. System Architecture (Hybrid Stateless + Offline-First)

### Principle: Thin Client
**The app computes nothing.** All astronomy, weather evaluation, filtering, ranking and timing
decisions (which event is tonight's highlight, when to notify, when to re-check the weather) happen on
the server and arrive as ready-to-use fields. The client only:
- displays server data, localizing codes (`target`, `reason_code`, `condition_code`, directions) with Android string resources;
- formats UTC timestamps in the device time zone;
- schedules alarms and jobs at the exact times the server provides;
- stores the last response in Room so it works offline.

This lets us fix or tune evaluation logic without an app release. Any new client-side rule needs a
reason why the server cannot provide it.

### Tech Stack
- **Android Client:** Kotlin, Jetpack Compose (Material 3), Hilt, Room, DataStore, WorkManager, and AlarmManager (following the clean architecture baseline of *Txoka*, TODO: link repo). Min SDK 26 (proposed), target the latest SDK.
- **Self-Hosted Backend:** Lightweight stateless REST API in **Python (FastAPI + Skyfield)**. Managed with uv and shipped as a single Docker image; setup plan, routes and code layout are in [`backend/README.md`](backend/README.md).

### Backend Language Decision
We keep a backend: it lets evaluation logic change without app releases and gives a place for version
control (§5). Language comparison:

| | Python | Go | Kotlin (Ktor) |
|---|---|---|---|
| Astronomy libraries | **Skyfield**: best in class (SGP4, satellite sunlit check, rise/set, twilight, moon phases, oppositions/conjunctions, lunar eclipses) | Weak: `go-satellite` is a thinly maintained SGP4 port; no Astronomy Engine port | Astronomy Engine Kotlin; SGP4 only via Orekit (heavy) |
| Deployment | Runtime needed, ~100 MB RAM | Single binary, ~15 MB RAM, cheapest | JVM, ~200 MB RAM |
| Code sharing with Android | None | None | Possible, but irrelevant because the client computes nothing |

**Choice: Python.** The hard part of this project is astronomy, and Skyfield makes it the least code
to write. Go would only win on hosting cost, at the price of writing astronomy code ourselves. Kotlin's
advantage (sharing code with the app) disappears with the thin-client principle.

### Division of Responsibilities
1. **Stateless Backend:**
   - Acts as an on-demand computation and weather aggregation layer.
   - Receives rounded coordinates (`lat`, `lon` rounded to 1 decimal place, ~11 km precision). Returns codes only; the client localizes (`en`, `es`).
   - Computes orbital passes, cross-references public weather forecasts (e.g., Open-Meteo), returns a compact JSON payload, and does not persist coordinates. **Hosting requirement:** access logs disabled at every layer (reverse proxy, platform), because "no IP logs" depends on the host, not only on our code.
2. **Android Client (Offline-First):**
   - **DataStore:** Stores user settings and the last known approximate or manual location.
   - **Room:** Caches the full forecast and its expiration metadata so the app opens instantaneously
     offline (schema in §6).
   - **WorkManager:** Runs a periodic sync every 12 hours (when network is available) to fetch
     updated forecasts, refresh Room, and schedule alerts. It uses the last saved location and
     never requests location in the background.
   - **Expiry sync:** A one-off `WorkManager` job runs at the server-provided `valid_until`, which
     can be earlier than 12 h (for example at dawn), so "tonight" refreshes instead of going stale.
     It uses the same saved location and does not request location.
   - **Weather re-check:** For each candidate event, a one-off `WorkManager` job runs at the server-provided `recheck_at` (~2 h before `window_start`) to re-sync. If the fresh forecast flips `is_worth_looking` to false, the alert is cancelled. This keeps alerts from relying on a forecast up to 12 h old.
   - **AlarmManager:** Alerts fire at the server-provided `notify_at` (30 min before `window_start`). Uses `setExactAndAllowWhileIdle` when the user has granted exact alarms (`SCHEDULE_EXACT_ALARM`, denied by default on Android 14+), otherwise `setAndAllowWhileIdle`. The 30-min lead absorbs Doze delays, so the app works without the exact-alarm grant. Alarms go to `SkyAlertReceiver`.
   - **Rescheduling rule:** Each sync cancels **all** pending alerts and reschedules only events whose alert time is still in the future. Event ids shift as orbit data updates, so this rule, not id matching, prevents duplicate notifications; an event that already alerted is in the past and is never rescheduled. `BootReceiver` (`BOOT_COMPLETED`) applies the same rule from Room.

---

## 4. Project Structure

**One Gradle module (`:app`).** The client is one screen plus settings and computes nothing (§3), so
separate modules would buy no isolation we need and cost a convention-plugin setup on every commit.
The packages below are named after the modules they would become, so splitting later is moving a
package that keeps its name, not rewriting imports. Version catalog
(`gradle/libs.versions.toml`) from the start; `build-logic` convention plugins only once a second
module exists.

There is no `domain/` layer: the server is the domain, and a pass-through package would be a layer in
name only. The Room entity is the app model, `core/data` is the only thing features and workers call,
and formatting (time zone, grouping by night, localized strings) lives in the presentation layer.

    es.igarciadelamo.aztarna/
    │
    ├── core/
    │   ├── data/           # ForecastRepository: network -> Room, offline-first coordination; HomeUiState
    │   ├── network/        # HTTP client (Ktor) & API DTOs
    │   ├── database/       # Room database, Entities, DAOs, Mappers
    │   ├── datastore/      # User preferences & approximate location storage
    │   ├── workers/        # WorkManager sync & AlarmManager/BroadcastReceivers
    │   ├── update/         # Play In-App Updates: the flows the version gate starts
    │   └── ui/             # Shared Material 3 theme, dark sky palette & components
    │
    ├── feature/home/
    │   └── presentation/   # HomeScreen (Compose) & ViewModel; the state comes from core/data
    │
    └── feature/settings/
        └── presentation/   # Notification toggles & manual location picker

Dependencies point one way: `feature/*` → `core/*`, and nothing in `core/*` imports a feature.

---

## 5. Stateless API Contract

### Sky Forecast (`GET /v1/sky-forecast`)

**Request:**

    GET /v1/sky-forecast?lat=40.4&lon=-3.7

No `lang` parameter: the API returns codes only and the client localizes them with Android string
resources (`en`, `es`). Each item in `events` is exactly a `NormalizedSkyEvent` (see
[`backend/docs/data-pipeline-and-sources.md`](backend/docs/data-pipeline-and-sources.md) §3), so the
backend has one model end to end.

**Response (`200 OK`):**

    {
      "generated_at": "2026-11-15T18:00:00Z",
      "valid_until": "2026-11-16T08:00:00Z",
      "tonight": {
        "dusk": "2026-11-15T17:21:00Z",
        "dawn": "2026-11-16T06:52:00Z",
        "highlight_event_id": "SATELLITE:ISS:2026-11-15T21:39:15+00:00",
        "next_worthwhile_event_id": "SATELLITE:ISS:2026-11-15T21:39:15+00:00",
        "cloud_cover_percent": 10,
        "condition_code": "CLEAR"
      },
      "events": [
        {
          "id": "SATELLITE:ISS:2026-11-15T21:39:15+00:00",
          "category": "SATELLITE",
          "target": "ISS",
          "source": "CELESTRAK_SGP4",
          "timing": {
            "window_start": "2026-11-15T21:39:15Z",
            "peak_time": "2026-11-15T21:42:15Z",
            "window_end": "2026-11-15T21:45:15Z",
            "duration_seconds": 360,
            "notify_at": "2026-11-15T21:09:15Z",
            "recheck_at": "2026-11-15T19:39:15Z"
          },
          "geometry": {
            "magnitude": -3.8,
            "max_elevation_deg": 74,
            "start_azimuth_deg": 270,
            "start_elevation_deg": 10,
            "peak_azimuth_deg": 340,
            "end_azimuth_deg": 45,
            "end_elevation_deg": 12,
            "start_direction": "W",
            "peak_direction": "NNW",
            "end_direction": "NE",
            "brightness_code": "VERY_BRIGHT",
            "height_code": "HIGH",
            "rate_per_hour": null,
            "moon_illumination_percent": null,
            "moon_elevation_deg": null
          },
          "weather": { "cloud_cover_percent": 10, "condition_code": "CLEAR" },
          "evaluation": { "is_worth_looking": true, "reason_code": "GOOD_CONDITIONS" },
          "tips": ["ARRIVE_EARLY", "FACE_START_DIRECTION", "STEADY_MOVING_STAR", "SHADOW_FADE", "NAKED_EYE", "PHOTO_TRAIL"]
        }
      ]
    }

Everything is precomputed (thin-client principle, §3):
- **Only events that weather could make worth looking are returned.** Events that fail on geometry (`TOO_LOW`, `TOO_FAINT`, `MOON_GLARE`) are dropped, so every `reason_code` the app sees is `GOOD_CONDITIONS`, `TOO_CLOUDY` or `WEATHER_UNKNOWN`.
- **Hero card:** `tonight.highlight_event_id`. If it is `null`, the app shows the rest state using the `tonight` weather, plus "next clear chance" from `tonight.next_worthwhile_event_id` (the first worthwhile event in the whole horizon, or `null`).
- **Sky diagram:** satellites carry a path (`start_*` → `peak_azimuth_deg`/`max_elevation_deg` → `end_*`, elevations included because a pass can appear high up when leaving Earth's shadow). Other events carry only the peak position (`peak_azimuth_deg`, `max_elevation_deg`).
- **Human labels:** `brightness_code` (`VERY_BRIGHT` ≤ −2 mag, `BRIGHT` ≤ 0, `VISIBLE`; the Moon is always `VERY_BRIGHT`; `null` without a magnitude) and `height_code` (`HIGH` ≥ 60°, `MID` ≥ 30°, `LOW`). The app shows these words and keeps the raw numbers for the detail view.
- **Grouping by night:** the app groups the agenda by the local date of each event's night (an event before local noon belongs to the previous date's night). This is formatting, not calculation.
- **Tips:** static viewing-tip codes per event type, most specific first (e.g. `JUPITER_MOONS` before the generic planet tips). The English source copy for each code is in `backend/aztarna/tips.py` (`TEXT`); the app translates them like other codes.
- **Directions:** 16-point compass codes (`N`, `NNE`, … `NW`, `NNW`). Degrees are kept for the v2 sky compass.
- **Alert timing:** `notify_at` and `recheck_at`. Both are `null` for events that are not `is_worth_looking`.

Event `id`s are `CATEGORY:TARGET:<timestamp>`, where the timestamp is the event's own reference
moment (the pass start for satellites, dusk for the night-based events). Treat the whole string as
opaque: it is unique within one response but **not stable across syncs** (orbit updates shift pass
times by seconds). Clients must not rely on it, or parse it, across syncs (see the rescheduling rule
in §3).

**Errors:** `400` with `{"error": "INVALID_COORDINATES"}` when `lat`/`lon` are missing, not numeric, or out of range. Upstream failures (weather, CelesTrak) never cause an error: the response is still `200`, with `weather: null` or the affected events omitted, as described in the pipeline doc.

### App Version Check (`GET /v1/app-version`)

Both version values live on the backend (environment variables, see `backend/README.md`), so we can
force or suggest updates without shipping code.

**Request:** the app sends its own Android `versionCode`.

    GET /v1/app-version?version_code=5

**Response (`200 OK`):**

    {
      "min_version_code": 4,
      "latest_version_code": 7,
      "action": "SUGGEST_UPDATE"
    }

- `action` is decided by the server (thin-client principle):
  - `FORCE_UPDATE` when `version_code < min_version_code`. The app blocks all use and starts a Google Play In-App Updates `IMMEDIATE` flow.
  - `SUGGEST_UPDATE` when `version_code < latest_version_code`. The app shows a dismissible call to action that starts a `FLEXIBLE` update flow.
  - `NONE` otherwise.
- Both values are also returned, so the app can show them on the About screen.
- **When it is called:** on every app start (foreground) and before each background sync. If `FORCE_UPDATE` comes back during a sync, the sync stops and no alerts are scheduled.
- **Offline:** the last response is cached in DataStore. If the check fails, the app uses the cached `action`, and with no cache it uses `NONE`, so a network failure never locks a user out. The cache also records the `versionCode` it was computed for: after an in-app update the installed code has changed, so the cached `min`/`latest` thresholds are applied to the installed code instead of repeating a `FORCE_UPDATE` that the user already obeyed.
- **Errors:** `400` with `{"error": "INVALID_VERSION_CODE"}` when `version_code` is missing or not a positive integer.

---

## 6. Local Database (Room) & UI State (Compose)

Room is the app's single source of truth: a sync writes the response into it in one transaction and
the UI reads from it, so the last forecast opens instantly and offline (§3).

- **Room Entities:**
  - `CelestialEventEntity`: Flattened `NormalizedSkyEvent`. It stores everything Home and
    `BootReceiver` need offline:
    - identity: `id`, `category`, `target`, `source`;
    - timing: `windowStart`, `peakTime`, `windowEnd`, `durationSeconds`, `notifyAt`, `recheckAt`;
    - geometry: `magnitude`, `maxElevationDeg`, `startAzimuthDeg`, `startElevationDeg`,
      `peakAzimuthDeg`, `endAzimuthDeg`, `endElevationDeg`, `startDirection`, `peakDirection`,
      `endDirection`, `brightnessCode`, `heightCode`, `ratePerHour`, `moonIlluminationPercent`,
      `moonElevationDeg`;
    - weather: `cloudCoverPercent`, `conditionCode` (null when the weather provider failed, which is
      not the same as a clear sky);
    - evaluation: `isWorthLooking` (`false` when an event arrives without an evaluation) and
      `reasonCode`;
    - `tips` as a comma-separated string.
  - `ForecastCacheEntity`: Single-row table storing forecast metadata and the whole `tonight` block:
    `generatedAt`, `validUntil`, `dusk`, `dawn`, `highlightEventId`, `nextWorthwhileEventId`,
    `cloudCoverPercent`, `conditionCode`. It also stores the rounded `latitude`/`longitude` the
    forecast was computed for, so a cached forecast is never shown after the user changes location.
- **Timestamps are epoch milliseconds in the entities and ISO-8601 UTC in the API.** `BootReceiver`
  asks "which alerts are still in the future?", and an integer comparison does not depend on the
  server keeping one timestamp format.
- **One sync = one transaction:** `ForecastDao.replaceForecast` deletes the events, inserts the new
  batch and upserts the cache together, so the app never reads events from one response next to the
  `tonight` block of another. Ids are not stable across syncs (§5), so there is no upsert by id.
- **Schema:** `exportSchema` writes the JSON to `android/app/schemas/`, committed, so the first
  migration can be tested against it.
- **UI State (`HomeUiState`):** Sealed interface emitted by `core/data/ForecastRepository`
  (`Loading`, `Success(forecast, stale)`, `Error(error, cached)`). It lives beside the repository
  because the thin client adds no presentation state: the hero, the ordering and the labels are
  decided server-side (§3). The rules it encodes:
  - a stored forecast is only shown for the rounded location it was computed for, so changing city
    never shows the previous city's sky;
  - `stale` means `now >= valid_until`, so the app re-syncs instead of showing an ended night all
    day (§2);
  - a failed refresh is only surfaced when the cache is missing or stale, so a background failure
    does not wipe a fresh forecast off the screen. `Error.cached` carries the last forecast, so the
    screen can show it under a "could not refresh" note;
  - `NO_LOCATION` is an error, not an endless `Loading`: without a location nothing can be fetched.

---

## 7. Google Play Permission Strategy
1. **Approximate location, foreground only:** Requests `ACCESS_COARSE_LOCATION` (~3 km radius) only
   when the user taps "Use my location"; never `ACCESS_FINE_LOCATION`. It uses the platform
   `LocationManager` with the network provider (Wi-Fi and cell towers, no GPS, no Play Services)
   instead of a fused provider, because the position is rounded to ~11 km anyway. A fix younger than
   30 minutes is reused immediately; otherwise one fix is requested with a 10 s timeout, cancellable
   from the screen. Every outcome has a way forward — permission denied, location switched off, no
   signal, timeout — and each one leaves the city picker reachable, so there is no endless spinner.
   The result is rounded and saved to DataStore; background sync reuses it.
2. **No background location:** `ACCESS_BACKGROUND_LOCATION` is not requested. It would bring a Play policy declaration, a review video and a disclosure screen, for little gain: at ~11 km rounding, the saved location is rarely stale.
3. **Manual city fallback:** If location is denied, the user searches for a city through the Open-Meteo Geocoding API (`https://geocoding-api.open-meteo.com/v1/search`, free, no key). The typed query goes **from the device directly to Open-Meteo**, not through our backend; only the chosen city's rounded coordinates are then stored and sent to the forecast API.
4. **Notifications:** `POST_NOTIFICATIONS` (runtime permission on Android 13+) is requested in context, when the user turns alerts on. Without it the app still works as a read-only agenda.
5. **Exact alarms:** `SCHEDULE_EXACT_ALARM` is optional; the app degrades to inexact alarms (see §3). `USE_EXACT_ALARM` is not used, because Play only allows it for alarm-clock and calendar apps.

---

## 8. Competitive Positioning
- **Competitors (*Heavens-Above*, *ISS Detector*, *Sky Tonight*, *Stellarium*):** Either suffer from dated interfaces, intrusive ads, and paywalls, or act as heavy planetarium apps that overwhelm users with raw orbital data.
- **Aztarna's Differentiator:** Modern Material 3 design, zero ads, strict privacy, and smart curation—acting as a quiet filter that only alerts you when the sky is clear and an event is genuinely worth stepping outside to see.

---

## 9. Release & Play Compliance

The goal is a clean Google Play publication, so the repository needs the artefacts Play requires, not
only privacy-by-design behaviour:

- **Privacy policy** with a public URL: what is collected (approximate location), what is not (no
  account, no ads, no analytics), where it goes (rounded coordinates to our backend and then to
  Open-Meteo; city-search queries directly to Open-Meteo), and the in-memory/TTL retention.
- **Data safety form** consistent with that policy: no data sold, no tracking SDKs, location only
  approximate and only while the app is in use.
- **Attribution:** "Weather data by Open-Meteo.com" (CC BY 4.0) on the About screen and in the store
  listing.
- **Notifications:** declare `POST_NOTIFICATIONS` and explain that alerts are optional; define the
  channel name and behaviour before shipping alerts.
- **Store listing:** content rating, screenshots, short/full description and the privacy policy link.
  The 512×512 store icon and the SVG source it comes from are committed under
  [`android/store/`](android/store/).
- **Signing and versions:** package name, upload key, monotonically increasing `versionCode`, and the
  backend `MIN_VERSION_CODE` / `LATEST_VERSION_CODE` values kept in sync with each release.
