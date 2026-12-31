package es.igarciadelamo.aztarna.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The version-gate answer (PRODUCT.md §5). A DataStore of its own, so the gate's cache and the
 * user's settings never block each other.
 */
private val Context.appVersionDataStore: DataStore<Preferences> by preferencesDataStore(name = "app_version")

@Singleton
class DataStoreAppVersionCache @Inject constructor(
    @ApplicationContext private val context: Context,
) : AppVersionCache {

    override val cached: Flow<CachedAppVersion?> = context.appVersionDataStore.data.map { preferences ->
        val minVersionCode = preferences[Keys.MIN_VERSION_CODE]
        val latestVersionCode = preferences[Keys.LATEST_VERSION_CODE]
        val action = preferences[Keys.ACTION]
        val versionCode = preferences[Keys.VERSION_CODE]
        if (minVersionCode == null || latestVersionCode == null || action == null || versionCode == null) {
            // A half-written answer is no answer: a missing field cannot produce a decision.
            null
        } else {
            CachedAppVersion(minVersionCode, latestVersionCode, action, versionCode)
        }
    }

    override suspend fun read(): CachedAppVersion? = cached.first()

    override suspend fun save(cached: CachedAppVersion) {
        context.appVersionDataStore.edit { preferences ->
            preferences[Keys.MIN_VERSION_CODE] = cached.minVersionCode
            preferences[Keys.LATEST_VERSION_CODE] = cached.latestVersionCode
            preferences[Keys.ACTION] = cached.action
            preferences[Keys.VERSION_CODE] = cached.versionCode
        }
    }

    private object Keys {
        val MIN_VERSION_CODE = intPreferencesKey("min_version_code")
        val LATEST_VERSION_CODE = intPreferencesKey("latest_version_code")
        val ACTION = stringPreferencesKey("action")
        val VERSION_CODE = intPreferencesKey("version_code")
    }
}
