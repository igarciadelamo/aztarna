package es.igarciadelamo.aztarna.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import es.igarciadelamo.aztarna.core.datastore.SavedLocation
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * The platform `LocationManager`, no Play Services: we round to ~11 km anyway, so a fused, battery
 * optimised fix would buy nothing and would tie the app to Google Play Services.
 *
 * `NETWORK_PROVIDER` is what makes this "location from the network": Wi-Fi and cell towers, no GPS.
 */
@Singleton
class AndroidDeviceLocationSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock,
) : DeviceLocationSource {

    override suspend fun current(): LocationFix = current(TIMEOUT)

    /** Visible for tests: a real timeout is ten seconds, and waiting that long proves nothing. */
    suspend fun current(timeout: java.time.Duration): LocationFix {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return LocationFix.PermissionDenied
        }

        val manager = context.getSystemService(LocationManager::class.java)
            ?: return LocationFix.ProviderDisabled
        if (!manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            return LocationFix.ProviderDisabled
        }

        // A recent fix is the normal case and costs nothing: no wait at all.
        lastKnown(manager)?.let { return LocationFix.Found(it) }

        val fix = try {
            withTimeout(timeout.toMillis()) { awaitSingleFix(manager) }
        } catch (expired: TimeoutCancellationException) {
            return LocationFix.Timeout
        }
        return fix?.let { LocationFix.Found(it) } ?: LocationFix.Unavailable
    }

    // Both calls are behind the permission check above; lint cannot follow it across functions.
    @SuppressLint("MissingPermission")
    private fun lastKnown(manager: LocationManager): SavedLocation? {
        val location = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: return null
        val age = clock.millis() - location.time
        return if (age in 0..MAX_LAST_KNOWN_AGE_MS) location.rounded() else null
    }

    @SuppressLint("MissingPermission")
    private suspend fun awaitSingleFix(manager: LocationManager): SavedLocation? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(
                manager,
                LocationManager.NETWORK_PROVIDER,
                signal,
                ContextCompat.getMainExecutor(context),
            ) { location ->
                if (continuation.isActive) {
                    continuation.resume(location?.rounded())
                }
            }
        }

    private companion object {
        val TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(10)

        /** Older than this and the position is not worth showing; ask for a new one. */
        const val MAX_LAST_KNOWN_AGE_MS: Long = 30 * 60 * 1000L
    }
}

/** PRODUCT.md §7: one decimal place (~11 km) before the position is stored or sent. */
private fun Location.rounded(): SavedLocation = SavedLocation.of(latitude, longitude)
