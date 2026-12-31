package es.igarciadelamo.aztarna.feature.home.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class SkyProjectionTest {

    private val size = 200f
    private val margin = 20f
    private val centre = size / 2f
    private val radius = size / 2f - margin

    @Test
    fun `the zenith is the centre`() {
        val zenith = SkyProjection.project(azimuthDeg = 123.0, elevationDeg = 90.0, size = size, margin = margin)

        assertEquals(centre, zenith.x, 0.01f)
        assertEquals(centre, zenith.y, 0.01f)
    }

    @Test
    fun `the horizon is the rim, with north up and east right`() {
        val north = SkyProjection.project(0.0, 0.0, size, margin)
        val east = SkyProjection.project(90.0, 0.0, size, margin)
        val south = SkyProjection.project(180.0, 0.0, size, margin)
        val west = SkyProjection.project(270.0, 0.0, size, margin)

        assertEquals(centre, north.x, 0.01f)
        assertEquals(centre - radius, north.y, 0.01f)
        assertEquals(centre + radius, east.x, 0.01f)
        assertEquals(centre, east.y, 0.01f)
        assertEquals(centre, south.x, 0.01f)
        assertEquals(centre + radius, south.y, 0.01f)
        assertEquals(centre - radius, west.x, 0.01f)
        assertEquals(centre, west.y, 0.01f)
    }

    @Test
    fun `elevation shrinks the radius linearly`() {
        assertEquals(radius, SkyProjection.radiusFor(0.0, size, margin), 0.01f)
        assertEquals(radius * 2 / 3, SkyProjection.radiusFor(30.0, size, margin), 0.01f)
        assertEquals(radius / 3, SkyProjection.radiusFor(60.0, size, margin), 0.01f)
        assertEquals(0f, SkyProjection.radiusFor(90.0, size, margin), 0.01f)
    }

    @Test
    fun `a satellite path starts and ends where the server says`() {
        val path = SkyProjection.path(
            startAzimuthDeg = 271.0,
            startElevationDeg = 21.8,
            peakAzimuthDeg = 224.0,
            peakElevationDeg = 32.1,
            endAzimuthDeg = 159.0,
            endElevationDeg = 10.0,
            size = size,
            margin = margin,
        )

        assertEquals(65, path.size) // two legs of 32 segments, sharing the peak
        assertPointNear(SkyProjection.project(271.0, 21.8, size, margin), path.first())
        assertPointNear(SkyProjection.project(159.0, 10.0, size, margin), path.last())
    }

    @Test
    fun `a pass near the zenith stays inside the dome and rises towards the middle`() {
        val path = SkyProjection.path(
            startAzimuthDeg = 170.0,
            startElevationDeg = 40.0,
            peakAzimuthDeg = 180.0,
            peakElevationDeg = 88.0,
            endAzimuthDeg = 190.0,
            endElevationDeg = 40.0,
            size = size,
            margin = margin,
        )

        path.forEach { point ->
            val distance = hypot(point.x - centre, point.y - centre)
            assertTrue("point $point escaped the dome", distance <= radius + 0.5f)
        }
        // The middle of the path is the highest point, so it is the closest to the centre.
        val middle = path[path.size / 2]
        val middleDistance = hypot(middle.x - centre, middle.y - centre)
        val startDistance = hypot(path.first().x - centre, path.first().y - centre)
        assertTrue(middleDistance < startDistance / 4)
    }

    @Test
    fun `the arc interpolates between two positions`() {
        val arc = SkyProjection.arc(0.0, 0.0, 90.0, 0.0, segments = 2)

        assertEquals(3, arc.size)
        assertEquals(0.0, arc.first().first, 0.01)
        // Halfway along the equator between north and east is 45 degrees of azimuth.
        assertEquals(45.0, arc[1].first, 0.01)
        assertEquals(0.0, arc[1].second, 0.01)
        assertEquals(90.0, arc.last().first, 0.01)
    }

    private fun assertPointNear(expected: SkyProjection.P, actual: SkyProjection.P) {
        assertTrue("expected $expected, got $actual", abs(expected.x - actual.x) < 0.01f && abs(expected.y - actual.y) < 0.01f)
    }
}
