package es.igarciadelamo.aztarna.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Runs on the JVM through Robolectric, so the DAO behaviour is covered by CI instead of only by an
 * emulator nobody starts.
 */
@RunWith(RobolectricTestRunner::class)
class ForecastDaoTest {

    private lateinit var database: AztarnaDatabase
    private lateinit var dao: ForecastDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AztarnaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.forecastDao()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `a sync stores the cache and the agenda together`() = runBlocking {
        dao.replaceForecast(cache(), events())

        assertEquals("CLEAR", dao.observeCache().first()!!.conditionCode)
        assertEquals(listOf("a", "b"), dao.observeEvents().first().map { it.id })
    }

    @Test
    fun `a second sync replaces the events instead of duplicating them`() = runBlocking {
        dao.replaceForecast(cache(), events())
        // Ids shift between responses (PRODUCT.md §5), so the old rows must be gone.
        dao.replaceForecast(cache(validUntil = 2_000L), listOf(event("c", windowStart = 30, notifyAt = 40)))

        assertEquals(listOf("c"), dao.events().map { it.id })
        assertEquals(2_000L, dao.observeCache().first()!!.validUntil)
    }

    @Test
    fun `only future alerts are rescheduled`() = runBlocking {
        dao.replaceForecast(
            cache(),
            listOf(
                event("past", windowStart = 100, notifyAt = 150),
                event("soon", windowStart = 300, notifyAt = 400),
                event("later", windowStart = 500, notifyAt = 600),
                event("no-alert", windowStart = 700, notifyAt = null),
            ),
        )

        // 200 is "now": the first alert has already fired, the last one never had one.
        assertEquals(listOf("soon", "later"), dao.alertsAfter(200).map { it.id })
    }

    @Test
    fun `an empty cache reads as null, not as an empty forecast`() = runBlocking {
        assertNull(dao.observeCache().first())
        assertTrue(dao.observeEvents().first().isEmpty())
    }

    private fun cache(validUntil: Long = 1_000L) = ForecastCacheEntity(
        generatedAt = 10L,
        validUntil = validUntil,
        dusk = 20L,
        dawn = 30L,
        highlightEventId = "SATELLITE:ISS:1",
        nextWorthwhileEventId = null,
        cloudCoverPercent = 10,
        conditionCode = "CLEAR",
        latitude = 40.4,
        longitude = -3.7,
    )

    private fun events() = listOf(
        event("a", windowStart = 100, notifyAt = 150),
        event("b", windowStart = 200, notifyAt = null),
    )

    private fun event(id: String, windowStart: Long, notifyAt: Long?) = CelestialEventEntity(
        id = id,
        category = "SATELLITE",
        target = "ISS",
        source = "CELESTRAK_SGP4",
        windowStart = windowStart,
        peakTime = windowStart + 1,
        windowEnd = windowStart + 2,
        durationSeconds = 2,
        notifyAt = notifyAt,
        recheckAt = notifyAt?.minus(10),
        magnitude = -3.0,
        maxElevationDeg = 40.0,
        startAzimuthDeg = 270.0,
        startElevationDeg = 10.0,
        peakAzimuthDeg = 300.0,
        endAzimuthDeg = 45.0,
        endElevationDeg = 12.0,
        startDirection = "W",
        peakDirection = "NW",
        endDirection = "NE",
        brightnessCode = "VERY_BRIGHT",
        heightCode = "MID",
        ratePerHour = null,
        moonIlluminationPercent = null,
        moonElevationDeg = null,
        cloudCoverPercent = 10,
        conditionCode = "CLEAR",
        isWorthLooking = true,
        reasonCode = "GOOD_CONDITIONS",
        tips = "NAKED_EYE",
    )
}
