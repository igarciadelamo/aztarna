package es.igarciadelamo.aztarna.core.datastore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DataStoreSettingsDataSourceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = DataStoreSettingsDataSource(context)

    @Test
    fun `nothing is stored until the user chooses`() = runBlocking {
        assertNull(settings.location.first())
        assertFalse(settings.nightVision.first())
    }

    @Test
    fun `the location is rounded before it reaches the disk`() = runBlocking {
        settings.setLocation(SavedLocation.of(40.416775, -3.703790, "Madrid"))

        val stored = settings.location.first()!!
        assertEquals(40.4, stored.latitude, 0.0)
        assertEquals(-3.7, stored.longitude, 0.0)
        assertEquals("Madrid", stored.label)
    }

    @Test
    fun `a location with no label drops the previous one`() = runBlocking {
        settings.setLocation(SavedLocation.of(40.4, -3.7, "Madrid"))
        settings.setLocation(SavedLocation.of(43.3, -2.9))

        assertNull(settings.location.first()!!.label)
    }

    @Test
    fun `night vision is remembered`() = runBlocking {
        settings.setNightVision(true)
        assertTrue(settings.nightVision.first())

        settings.setNightVision(false)
        assertFalse(settings.nightVision.first())
    }
}
