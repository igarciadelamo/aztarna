package es.igarciadelamo.aztarna.core.datastore

import kotlinx.coroutines.flow.Flow

/** User preferences and the saved location (PRODUCT.md §4). Nothing here is personal beyond that. */
interface SettingsDataSource {
    /** Null until the user grants approximate location or picks a city. */
    val location: Flow<SavedLocation?>

    /** Night vision repaints the whole screen in dim red to spare the eyes' dark adaptation. */
    val nightVision: Flow<Boolean>

    suspend fun setLocation(location: SavedLocation)

    suspend fun setNightVision(enabled: Boolean)
}
