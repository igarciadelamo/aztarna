package es.igarciadelamo.aztarna.core.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import es.igarciadelamo.aztarna.core.datastore.SavedLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class AndroidDeviceLocationSourceTest {

    private lateinit var context: Context
    private lateinit var manager: LocationManager
    private val clock = Clock.fixed(Instant.parse("2026-12-31T22:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = context.getSystemService(LocationManager::class.java)
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        grantPermission()
    }

    @Test
    fun `without the permission nothing is read`() = runBlocking {
        shadowOf(context as Application).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        assertEquals(LocationFix.PermissionDenied, source().current(QUICK))
    }

    @Test
    fun `location turned off in settings is reported as such`() = runBlocking {
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)

        assertEquals(LocationFix.ProviderDisabled, source().current(QUICK))
    }

    @Test
    fun `a recent network fix is used without waiting`() = runBlocking {
        shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, location(40.4168, -3.7038, ageMs = 60_000))

        val fix = source().current(QUICK)

        // 40.4168 -> 40.4 and -3.7038 -> -3.7: one decimal, ~11 km, before anything is stored.
        assertEquals(LocationFix.Found(SavedLocation(40.4, -3.7)), fix)
    }

    @Test
    fun `a stale fix is not reused`() = runBlocking {
        // Two hours old: not worth showing, so the source asks for a new one instead.
        shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, location(40.4168, -3.7038, ageMs = 7_200_000))

        val fix = source().current(Duration.ofMillis(100))

        assertTrue("expected a timeout or no fix, got $fix", fix is LocationFix.Timeout || fix is LocationFix.Unavailable)
    }

    private fun source() = AndroidDeviceLocationSource(context, clock)

    private fun location(latitude: Double, longitude: Double, ageMs: Long) =
        Location(LocationManager.NETWORK_PROVIDER).apply {
            this.latitude = latitude
            this.longitude = longitude
            time = clock.millis() - ageMs
        }

    private fun grantPermission() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private companion object {
        val QUICK: Duration = Duration.ofMillis(100)
    }
}
