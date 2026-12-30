package es.igarciadelamo.aztarna.core.datastore

import kotlinx.coroutines.flow.Flow

/** User preferences and the saved location (PRODUCT.md §4). Nothing here is personal beyond that. */
interface SettingsDataSource {
    /** Null until the user grants approximate location or picks a city. */
    val location: Flow<SavedLocation?>

    suspend fun setLocation(location: SavedLocation)
}
