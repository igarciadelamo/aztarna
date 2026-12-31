package es.igarciadelamo.aztarna.core.datastore

import kotlinx.coroutines.flow.Flow

/**
 * The last answer from `GET /v1/app-version` (PRODUCT.md §5), kept on disk so a failed check never
 * changes the gate's decision: without network the app repeats the last server answer, and with no
 * answer at all it does nothing.
 *
 * [versionCode] is the installed code the answer was computed for. After an in-app update the app
 * runs a newer code, and the answer is no longer about this install (see `VersionGate`).
 */
data class CachedAppVersion(
    val minVersionCode: Int,
    val latestVersionCode: Int,
    val action: String,
    val versionCode: Int,
)

interface AppVersionCache {
    /** Emits null until the first successful check. */
    val cached: Flow<CachedAppVersion?>

    suspend fun read(): CachedAppVersion?

    suspend fun save(cached: CachedAppVersion)
}
