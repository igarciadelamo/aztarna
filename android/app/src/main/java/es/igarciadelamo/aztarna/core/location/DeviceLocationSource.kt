package es.igarciadelamo.aztarna.core.location

import es.igarciadelamo.aztarna.core.datastore.SavedLocation

/**
 * Outcome of one attempt to find out where the device is. Named cases, because the screen has to say
 * something useful in each one instead of showing an endless spinner.
 */
sealed interface LocationFix {
    /** Rounded to one decimal place already (PRODUCT.md §7). */
    data class Found(val location: SavedLocation) : LocationFix

    /** The user has not granted `ACCESS_COARSE_LOCATION`. */
    data object PermissionDenied : LocationFix

    /** Location is switched off in system settings, or the device exposes no network provider. */
    data object ProviderDisabled : LocationFix

    /** Nothing answered within the timeout; there is a retry path in the UI. */
    data object Timeout : LocationFix

    /** The provider answered with no position at all. */
    data object Unavailable : LocationFix
}

/**
 * One coarse position, on demand. Foreground only: nothing here runs in the background
 * (PRODUCT.md §7), and the background sync reuses the value already stored.
 */
interface DeviceLocationSource {
    suspend fun current(): LocationFix
}
