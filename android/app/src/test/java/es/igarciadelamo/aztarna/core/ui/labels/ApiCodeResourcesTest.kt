package es.igarciadelamo.aztarna.core.ui.labels

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Guards the tables against the two ways they rot: a resource id that does not exist, and a Spanish
 * file that is missing an entry. Composable wrappers are not exercised here, only the tables.
 */
@RunWith(RobolectricTestRunner::class)
class ApiCodeResourcesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `every table resolves to a non-blank string`() {
        allTables().forEach { (name, table) ->
            table.forEach { (code, res) ->
                val text = context.getString(res)
                assertTrue("$name/$code is blank", text.isNotBlank())
            }
        }
        assertTrue(context.getString(ApiCodeResources.CONJUNCTION_FORMAT).isNotBlank())
    }

    @Test
    fun `the tables cover every code the backend can send`() {
        // Targets: two satellites, moon phases, three oppositions, two eclipses, ten showers.
        assertEquals(19, ApiCodeResources.targets.size)
        // Every reason the evaluation can produce, including the ones the API drops before sending.
        assertEquals(
            setOf("GOOD_CONDITIONS", "TOO_CLOUDY", "WEATHER_UNKNOWN", "TOO_LOW", "TOO_FAINT", "MOON_GLARE"),
            ApiCodeResources.reasons.keys,
        )
        assertEquals(setOf("CLEAR", "PARTLY_CLOUDY", "OVERCAST"), ApiCodeResources.conditions.keys)
        assertEquals(setOf("VERY_BRIGHT", "BRIGHT", "VISIBLE"), ApiCodeResources.brightness.keys)
        assertEquals(setOf("HIGH", "MID", "LOW"), ApiCodeResources.heights.keys)
        assertEquals(16, ApiCodeResources.directions.size)
        assertEquals(28, ApiCodeResources.tips.size)
        assertEquals(
            setOf("MOON", "MERCURY", "VENUS", "MARS", "JUPITER", "SATURN"),
            ApiCodeResources.bodies.keys,
        )
    }

    @Test
    fun `every conjunction pair the backend can build has both bodies`() {
        val planets = listOf("MERCURY", "VENUS", "MARS", "JUPITER", "SATURN")
        val pairs = (listOf("MOON") + planets).flatMap { a ->
            (listOf("MOON") + planets).filter { it != a }.map { b -> "${a}_${b}_CONJUNCTION" }
        }

        pairs.forEach { target ->
            assertNotNull("no bodies for $target", ApiCodeResources.conjunctionBodies(target))
        }
        // Anything that only looks like a conjunction is rejected instead of half-rendered.
        assertNull(ApiCodeResources.conjunctionBodies("COMET_NEOWISE_CONJUNCTION"))
        assertNull(ApiCodeResources.conjunctionBodies("ISS"))
    }

    @Test
    @Config(qualifiers = "es")
    fun `the Spanish file translates the labels`() {
        assertEquals("Luna llena", context.getString(ApiCodeResources.targets.getValue("FULL_MOON")))
        assertEquals("Demasiado nublado", context.getString(ApiCodeResources.reasons.getValue("TOO_CLOUDY")))
        assertEquals("suroeste", context.getString(ApiCodeResources.directions.getValue("SW")))
        assertEquals("%1\$s y %2\$s", context.getString(ApiCodeResources.CONJUNCTION_FORMAT))
        assertTrue(context.getString(ApiCodeResources.tips.getValue("BE_PATIENT")).startsWith("Observa"))
    }

    private fun allTables(): Map<String, Map<String, Int>> = mapOf(
        "targets" to ApiCodeResources.targets,
        "bodies" to ApiCodeResources.bodies,
        "reasons" to ApiCodeResources.reasons,
        "conditions" to ApiCodeResources.conditions,
        "brightness" to ApiCodeResources.brightness,
        "heights" to ApiCodeResources.heights,
        "directions" to ApiCodeResources.directions,
        "tips" to ApiCodeResources.tips,
    )
}
