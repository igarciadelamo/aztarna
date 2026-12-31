# Aztarna — Android client

Kotlin + Jetpack Compose (Material 3) app, offline-first. See [`../PRODUCT.md`](../PRODUCT.md) for the
product definition and architecture.

One Gradle module (`:app`); the package layout is in [`../PRODUCT.md` §4](../PRODUCT.md). Hilt, Room,
DataStore, WorkManager, Ktor and kotlinx.serialization are wired up; Home is a placeholder until the
forecast repository lands.

## Icons

The launcher icon is an adaptive icon: three trails plus an amber star on `#0B1020`.

- `res/mipmap-anydpi-v26/ic_launcher.xml` — the adaptive icon, with a **monochrome** layer for
  themed icons (Android 13+). It stays in a `-v26` folder because aapt2 rejects `<adaptive-icon>` in
  an unqualified one, even though `minSdk` is 26; `app/lint.xml` explains why `ObsoleteSdkInt` is
  ignored there.
- `res/drawable/ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml` — vector layers, no
  bitmaps, so there is nothing to export per density.
- `res/drawable/ic_notification.xml` — the notification small icon, kept by `res/raw/keep.xml` until
  alerts land (#20).
- `store/play-store-512.png` and `store/icon-source.svg` — the Play listing asset and the artwork it
  comes from. Not packaged in the APK.

## Location

`core/location/` is the front door of the product: without a location, `ForecastRepository` emits
`NO_LOCATION` and nothing can be fetched.

- **Device fix:** `AndroidDeviceLocationSource` uses the platform `LocationManager` with
  `NETWORK_PROVIDER` (Wi-Fi and cell towers): no Play Services, no GPS, because the value is rounded
  to ~11 km anyway. A fix younger than 30 minutes is used immediately; otherwise one fix is
  requested with a 10 s timeout and a `CancellationSignal` that fires when the user cancels.
- **City fallback:** `KtorGeocodingApi` queries Open-Meteo **from the device** (`PRODUCT.md` §7). Our
  backend never sees the typed name, and only the chosen rounded coordinates are stored.
- **UI:** `feature/settings/presentation` holds the "Where are you?" card and the city picker. The
  permission is requested from the button, never on launch, and every failure state — denied,
  location off, no signal, timeout — keeps the city picker one tap away.

## API client

`core/network/` calls the two product endpoints (`PRODUCT.md` §5) and returns `ApiResult<T>`, never
throwing:

```kotlin
sealed interface ApiResult<out T> {
    data class Success<T>(val value: T) : ApiResult<T>
    data class Failure(val error: ApiError) : ApiResult<Nothing>
}
```

`ApiError` is named after what the caller does about it — `Offline` means "keep showing the cached
forecast", `InvalidCoordinates` means "a bug on our side", `UnexpectedStatus` carries the code.
Anything the client cannot read becomes `Unreadable` instead of crashing the app.

Two rules live in that layer, not in the callers:

- **Coordinates are rounded to one decimal place inside the client** (`roundedToTenths`), so the
  privacy rule in `PRODUCT.md` §7 holds for every caller and cannot be forgotten.
- **Codes stay `String`, timestamps stay `String`.** A new category, tip or `reason_code` must not
  break an older app, and formatting UTC in the device time zone is the presentation layer's job.

The base URL comes from `BuildConfig.API_BASE_URL`. Point a debug build at a local backend with:

```
./gradlew assembleDebug -PaztarnaApiBaseUrl=http://10.0.2.2:8000
```

Tests parse `app/src/test/resources/fixtures/`, which holds real responses captured from production;
one case injects unknown fields and an unknown category to keep the tolerant-parsing promise honest.

## Version gate

`core/data/VersionGate` is `PRODUCT.md` §5: `/v1/app-version` is called on every foreground start
(`LifecycleEventEffect(ON_START)` in `HomeScreen`) and, from #19 on, before each background sync.

| `action` | Screen |
|---|---|
| `FORCE_UPDATE` | `UpdateRequiredScreen` replaces the whole app. Play's `IMMEDIATE` flow starts by itself, and a button restarts it. |
| `SUGGEST_UPDATE` | A dismissible notice above Home; "Update" starts the `FLEXIBLE` flow. |
| `NONE` | Nothing. |

- The answer is cached in its own DataStore (`core/datastore`). A failed check repeats the cached
  answer, and with no cache the action is `NONE`, so being offline never locks anyone out.
- The cache records the `versionCode` it was computed for. An app that updated while offline is not
  blocked again: the cached `min`/`latest` thresholds are applied to the installed code.
- In-App Updates only work for an install from Play. Debug builds and emulators without Play fall
  back to opening the listing, so the forced screen always has a way forward.
- About shows the `latest` and `min` version codes the server knows, under the installed version.
  `VersionGateTest` covers the three actions, the cache fallback and the update-while-offline case.

## Offline-first

`core/data/ForecastRepository` owns the rules, Room is the source of truth, and the screen only
collects `state`:

| Situation | State |
|---|---|
| No location saved | `Error(NO_LOCATION, null)` |
| No stored forecast for this location | `Loading` |
| Stored forecast, `now < valid_until` | `Success(stale = false)` |
| Stored forecast, `now >= valid_until` | `Success(stale = true)` |
| Refresh failed, cache still fresh | `Success(stale = false)` — a background failure is not the user's problem |
| Refresh failed, cache stale or absent | `Error(reason, cached)` — the screen shows `cached` with a "could not refresh" note |

`refreshIfNeeded()` is what the screen calls when it opens. It only touches the network when there is
no cache, the cache belongs to another rounded location, or `valid_until` has passed. Refreshes are
serialized with a `Mutex`, so a screen and a worker asking at the same time do not double-fetch.

The location lives in DataStore (`core/datastore`) and is rounded on write; each cache row stores the
coordinates it was computed for, which is what makes "the cache is for another city" detectable.

## Home screen

`feature/home/presentation` renders what the server decided; it computes nothing.

The screen has a **brand bar** (`core/ui/AztarnaTopBar`): the launcher mark, the wordmark and one
action, About. About is a real screen, not a dialog — name, version, the privacy line and the
Open-Meteo/Skyfield credits that Play asks for. There is no navigation library: one `enum` + a
`BackHandler` is enough until a second destination exists.

- **Hero card:** the event `tonight.highlight_event_id` points at — target, brightness/height labels,
  the window, peak elevation, where to look and a live countdown. When the highlight is `null` it
  shows the honest rest state with `condition_code` and the next clear chance from
  `next_worthwhile_event_id`.
- **Agenda grouped by night** (`ForecastFormat.groupByNight`): an event before local noon belongs to
  the previous date's night, because a 06:28 pass is the tail of last night. Sections read "Tonight",
  "Tomorrow" or the local date.
- **Cloudy events are dimmed** and show their `reason_code` instead of brightness/height.
- **Sky dome:** drawn on a `Canvas` with the same projection as the dev console (horizon at the rim,
  zenith at the centre, north up). Satellites get their whole path, interpolated along great circles
  (`SkyProjection.path`), so a pass near the zenith arcs over the top instead of cutting across;
  other events get a point at their best view, and a shower marks the radiant.
- **Detail sheet:** a labelled line per fact, the dome, the alert time and the first five tips.
- **Notices:** a stale forecast (`now >= valid_until`) and a failed refresh keep the cached list on
  screen with a retry, instead of replacing it with an error page.
- **Rhythm:** the hero carries a slow gradient and the countdown is an amber pill (the "go outside"
  cue); agenda sections are uppercase with tracking, and each row starts with a per-category dot —
  satellites blue, showers amber, the Moon white, planets teal, eclipses copper.

Still pending from #17: night-vision mode.

## Local database

`core/database/` is the Room side of `PRODUCT.md` §6: `CelestialEventEntity` (flattened event),
`ForecastCacheEntity` (one row: metadata, the `tonight` block and the rounded coordinates the
forecast belongs to) and `ForecastDao.replaceForecast`, which writes a whole response in a single
transaction so the agenda and the cache can never come from different syncs.

- **Timestamps are epoch milliseconds in entities**, ISO-8601 in the API. `BootReceiver` compares
  them to "now" to reschedule alerts, and an integer comparison does not depend on the server
  keeping one string format.
- **The schema JSON is committed** under `app/schemas/`, so the first migration is written against
  a reviewed version 1 instead of guessed from the entity diff.
- **DAO tests run in CI**: they use Robolectric with an in-memory database, not an emulator, so
  "opening the app offline" is covered by the same job as everything else.

## Building

```
cd android
./gradlew assembleDebug     # APK in app/build/outputs/apk/debug/
./gradlew lint testDebugUnitTest
```

CI (`.github/workflows/android.yml`) runs the same three on every PR that touches `android/`.

`local.properties` with `sdk.dir` is generated by Android Studio and is not committed.

## Toolchain notes

The versions here are the ones the Android Studio 2026.2 wizard produces plus what the client needs;
each of these is a choice, not an accident:

- **AGP 9.5.3 with built-in Kotlin** (KGP 2.2.10). `org.jetbrains.kotlin.android` is deliberately not
  applied: AGP compiles Kotlin itself, and the plugin is incompatible with the new DSL.
- **KSP 2.3.16, not a Kotlin-prefixed version.** AGP 9.0–9.5 drag in KSP `2.2.10-2.0.2`, which still
  registers generated sources through `kotlin.sourceSets`; built-in Kotlin rejects that. KSP 2.3.4+
  registers them as Android source sets, so no `android.disallowKotlinSourceSets` override is needed.
- **compileSdk 37.0.** Compose BOM 2026.09 (Compose 1.12.1) is the newest that compiles against
  platform 37.0; Compose 1.13 requires 37.1. Bump both together once that platform is installed.
- **JDK 21.** The wizard's `gradle/gradle-daemon-jvm.properties` (which pins a second JVM for the
  daemon) was removed: AGP 9 works on JDK 21 and this keeps local and CI setups to one JVM.
- **Lint is strict** (`warningsAsErrors`) except for the "a newer version exists" checks, which are
  a separate, deliberate change.

## Localizing API codes

The server never sends text: every human label arrives as a code, and the app turns it into a string
resource. `core/ui/labels/ApiCodeResources` holds one explicit table per family — `target` (plus
conjunction bodies), `reason_code`, `condition_code`, `brightness_code`, `height_code`, the 16 compass
directions and `tips` — and `CodeLabels` exposes them as composables.

Rules that keep this working as the backend grows:

- **Unknown codes are skipped, never shown raw.** `targetLabel("COMET")` returns `null` and the screen
  shows the rest of the event. That is what lets the server add a target or a tip without shipping an
  app update.
- **No `Resources.getIdentifier()`.** R8 can strip strings it cannot see referenced, and a typo would
  only fail at runtime. Every resource is named in the table.
- **Two locales:** `values/` (English, the base) and `values-es/`. `ApiCodeResourcesTest` resolves
  every table in both and fails if a resource id is missing or blank.
- **Conjunctions are built, not enumerated:** the backend emits `<A>_<B>_CONJUNCTION` from
  `combinations(MOON + BRIGHT_PLANETS)`, so the app maps the six bodies and joins them with
  `conjunction_format` (`"%1$s and %2$s"` / `"%1$s y %2$s"`). A pair with an unknown body is skipped
  like any other unknown code.
- **Never rename or reuse a code.** Older app versions still map the old one: add a new code and stop
  sending the old one instead.

### Adding a tip

1. Add the code and its English text in `backend/aztarna/tips.py`, and attach it in `BY_CATEGORY`,
   `BY_TARGET` or `CONJUNCTION`. Backend tests fail if a used code has no text.
2. `cd backend && make tips-strings` prints ready-to-paste English entries (apostrophes escaped).
3. Add them to `values/strings.xml`, translate into `values-es/strings.xml`, and add the entry to
   `ApiCodeResources.tips`.
4. Deploying the backend first is safe: apps without the string just skip that code.

### Adding a target, reason or condition

Same shape: add the string in both locales, add the entry to the matching table, and extend
`ApiCodeResourcesTest`'s expected set. If the backend grows a new family of codes, give it its own
table rather than a fallback that prints the raw value.
