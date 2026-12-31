package es.igarciadelamo.aztarna.core.data

import es.igarciadelamo.aztarna.core.datastore.AppVersionCache
import es.igarciadelamo.aztarna.core.datastore.CachedAppVersion
import es.igarciadelamo.aztarna.core.network.ApiResult
import es.igarciadelamo.aztarna.core.network.SkyForecastApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** What the gate tells the UI and About: the server's decision plus the two version codes it saw. */
data class VersionGateState(
    val action: UpdateAction = UpdateAction.NONE,
    val minVersionCode: Int? = null,
    val latestVersionCode: Int? = null,
    /** The user closed the suggestion for this exact `latest_version_code`. */
    val suggestionDismissed: Boolean = false,
) {
    /** FORCE_UPDATE blocks every screen and has no dismissal. */
    val isBlocked: Boolean get() = action == UpdateAction.FORCE_UPDATE

    /** A dismissible call to action; a newer `latest_version_code` brings it back. */
    val showSuggestion: Boolean
        get() = action == UpdateAction.SUGGEST_UPDATE && !suggestionDismissed
}

/**
 * The app-version gate (PRODUCT.md §5): asks the server on every foreground start and before each
 * background sync, and caches the answer in DataStore.
 *
 * A failed check never locks a user out: it falls back to the cached answer, and with no cache the
 * action is `NONE`. The one rule the client adds is about *whose* answer it is — [CachedAppVersion]
 * records the installed code it was computed for. If the app has been updated since, repeating a
 * cached `FORCE_UPDATE` would block the user who already did what we asked, so the cached thresholds
 * are applied to the installed code instead.
 */
@Singleton
class VersionGate @Inject constructor(
    private val api: SkyForecastApi,
    private val cache: AppVersionCache,
    @InstalledVersionCode private val installedVersionCode: Int,
) {
    private val dismissedLatestVersionCode = MutableStateFlow<Int?>(null)

    /** One check at a time: a foreground start and a worker must not fight over the cache. */
    private val checkLock = Mutex()

    val state: Flow<VersionGateState> = combine(cache.cached, dismissedLatestVersionCode) { cached, dismissed ->
        val action = actionFor(cached)
        VersionGateState(
            action = action,
            minVersionCode = cached?.minVersionCode,
            latestVersionCode = cached?.latestVersionCode,
            suggestionDismissed = dismissed != null && dismissed == cached?.latestVersionCode,
        )
    }

    /**
     * Checks with the server and stores the answer. Returns the action to obey right now, which is
     * the fresh answer or, when the call failed, the cached one. Never throws.
     */
    suspend fun check(): UpdateAction = checkLock.withLock {
        when (val result = api.appVersion(installedVersionCode)) {
            is ApiResult.Success -> {
                val answer = result.value
                val cached = CachedAppVersion(
                    minVersionCode = answer.minVersionCode,
                    latestVersionCode = answer.latestVersionCode,
                    action = answer.action,
                    versionCode = installedVersionCode,
                )
                cache.save(cached)
                actionFor(cached)
            }
            is ApiResult.Failure -> actionFor(cache.read())
        }
    }

    /** Hides the suggestion for the current `latest_version_code` until the server names a newer one. */
    suspend fun dismissSuggestion() {
        dismissedLatestVersionCode.value = cache.read()?.latestVersionCode
    }

    private fun actionFor(cached: CachedAppVersion?): UpdateAction {
        if (cached == null) return UpdateAction.NONE
        if (cached.versionCode == installedVersionCode) return UpdateAction.of(cached.action)
        return when {
            installedVersionCode < cached.minVersionCode -> UpdateAction.FORCE_UPDATE
            installedVersionCode < cached.latestVersionCode -> UpdateAction.SUGGEST_UPDATE
            else -> UpdateAction.NONE
        }
    }
}
