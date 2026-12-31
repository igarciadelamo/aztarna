package es.igarciadelamo.aztarna.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class DataStoreSettingsDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : SettingsDataSource {

    override val location: Flow<SavedLocation?> = context.settingsDataStore.data.map { preferences ->
        val latitude = preferences[Keys.LATITUDE]
        val longitude = preferences[Keys.LONGITUDE]
        if (latitude == null || longitude == null) {
            null
        } else {
            SavedLocation(latitude, longitude, preferences[Keys.LABEL])
        }
    }

    override val nightVision: Flow<Boolean> = context.settingsDataStore.data.map { preferences ->
        preferences[Keys.NIGHT_VISION] ?: false
    }

    override suspend fun setNightVision(enabled: Boolean) {
        context.settingsDataStore.edit { preferences -> preferences[Keys.NIGHT_VISION] = enabled }
    }

    override suspend fun setLocation(location: SavedLocation) {
        // Rounded here as well as in SavedLocation.of(): whatever path produced the value, the disk
        // never holds an exact position.
        val rounded = SavedLocation.of(location.latitude, location.longitude, location.label)
        context.settingsDataStore.edit { preferences ->
            preferences[Keys.LATITUDE] = rounded.latitude
            preferences[Keys.LONGITUDE] = rounded.longitude
            if (rounded.label == null) {
                preferences.remove(Keys.LABEL)
            } else {
                preferences[Keys.LABEL] = rounded.label
            }
        }
    }

    private object Keys {
        val LATITUDE = doublePreferencesKey("location_latitude")
        val LONGITUDE = doublePreferencesKey("location_longitude")
        val LABEL = stringPreferencesKey("location_label")
        val NIGHT_VISION = booleanPreferencesKey("night_vision")
    }
}
