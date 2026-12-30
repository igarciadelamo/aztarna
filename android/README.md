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

## Translating Tip Codes

Each event in `GET /v1/sky-forecast` carries `tips`, a list of codes ordered most specific first:

```json
"tips": ["OPPOSITION_BRIGHTEST", "JUPITER_MOONS", "STEADY_LIGHT", "BEST_AT_PEAK_TIME", "NAKED_EYE"]
```

The server never sends text. The app turns each code into a localized string resource.

### 1. String resources
- **Naming:** each code `FOO_BAR` becomes `tip_foo_bar`, in `res/values/strings.xml` (English) plus
  `values-es/`.
- **Source of truth:** the English copy is `TEXT` in
  [`backend/aztarna/tips.py`](../backend/aztarna/tips.py). Generate ready-to-paste English entries
  (apostrophes and `&` already escaped for Android):

  ```
  cd backend && make tips-strings
  ```

  ```xml
  <string name="tip_jupiter_moons">Steady binoculars reveal Jupiter\'s four largest moons as tiny dots in a line.</string>
  ```

  Translate the same keys into `values-es/strings.xml`.

### 2. Code → resource mapping
Use an explicit map, **not** `Resources.getIdentifier()`. That call is slow, R8 resource shrinking
can strip strings it can't see referenced, and typos only fail at runtime.

```kotlin
private val TIP_STRINGS = mapOf(
    "DARK_ADAPT" to R.string.tip_dark_adapt,
    "JUPITER_MOONS" to R.string.tip_jupiter_moons,
    // … one entry per code in tips.py
)

@Composable
fun tipTexts(codes: List<String>, max: Int = 3): List<String> =
    codes.mapNotNull { TIP_STRINGS[it] }   // unknown codes are skipped
        .take(max)
        .map { stringResource(it) }
```

- **Unknown codes are skipped, never shown raw.** The server can add new tips before an app version
  knows them, so older apps keep working and just show fewer tips.
- **Show the first 2–3** if space is tight; the list is already ordered most specific first.

### 3. Adding or changing a tip
1. Add or edit the code and its English text in `backend/aztarna/tips.py`, then attach it in
   `BY_CATEGORY`, `BY_TARGET` or `CONJUNCTION`. The backend tests fail if a used code has no text.
2. Run `make tips-strings`, paste the new entry into `values/strings.xml`, add the `es`
   translation, and add the entry to `TIP_STRINGS`.
3. Deploying the backend first is safe: apps without the string just skip that code.
4. **Never rename or reuse a code.** Older app versions still map the old one. Add a new code and
   stop sending the old one instead.

The same pattern (explicit map, skip unknown) applies to the other codes in the API: `target`,
`reason_code`, `condition_code` and the compass `start_direction` / `end_direction`.
