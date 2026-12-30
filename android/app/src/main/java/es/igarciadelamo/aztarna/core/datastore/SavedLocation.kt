package es.igarciadelamo.aztarna.core.datastore

import kotlin.math.round

/**
 * The place the app is showing the sky for: rounded to one decimal place (~11 km) before it is
 * written or sent anywhere (PRODUCT.md §7). `label` is what the user picked in the city search
 * ("Bilbao"), so Settings can show it back; location-based entries have no label.
 */
data class SavedLocation(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null,
) {
    companion object {
        /** Builds a location with both coordinates already rounded, whatever the caller passes. */
        fun of(latitude: Double, longitude: Double, label: String? = null): SavedLocation =
            SavedLocation(roundedToTenth(latitude), roundedToTenth(longitude), label)

        private fun roundedToTenth(value: Double): Double = round(value * 10) / 10
    }
}
