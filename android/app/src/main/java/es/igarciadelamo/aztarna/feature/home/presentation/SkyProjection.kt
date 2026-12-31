package es.igarciadelamo.aztarna.feature.home.presentation

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sky dome geometry, the same projection as the dev console (`backend/aztarna/dev.html`): a top-down
 * view where the horizon is the rim, the zenith is the centre, north is up and east is to the right.
 *
 * Positions are the server's: azimuth in degrees from north, elevation in degrees above the horizon.
 */
internal object SkyProjection {

    data class P(val x: Float, val y: Float)

    /** Radius in pixels of the ring at [elevationDeg]; 90° is the centre, 0° the rim. */
    fun radiusFor(elevationDeg: Double, size: Float, margin: Float): Float =
        (size / 2f - margin) * ((90.0 - elevationDeg.coerceIn(0.0, 90.0)) / 90.0).toFloat()

    fun project(azimuthDeg: Double, elevationDeg: Double, size: Float, margin: Float): P {
        val r = radiusFor(elevationDeg, size, margin)
        val a = Math.toRadians(azimuthDeg)
        val centre = size / 2f
        return P(
            x = centre + (r * sin(a)).toFloat(),
            y = centre - (r * cos(a)).toFloat(),
        )
    }

    /**
     * A satellite path, start -> peak -> end, interpolated along great circles (slerp) instead of
     * straight lines on the drawing: a pass that goes near the zenith would otherwise cut across
     * the circle instead of arcing over the top.
     */
    fun path(
        startAzimuthDeg: Double,
        startElevationDeg: Double,
        peakAzimuthDeg: Double,
        peakElevationDeg: Double,
        endAzimuthDeg: Double,
        endElevationDeg: Double,
        size: Float,
        margin: Float,
        segments: Int = 32,
    ): List<P> {
        val legs = listOf(
            arc(startAzimuthDeg, startElevationDeg, peakAzimuthDeg, peakElevationDeg, segments),
            arc(peakAzimuthDeg, peakElevationDeg, endAzimuthDeg, endElevationDeg, segments).drop(1),
        )
        return legs.flatten().map { (azimuth, elevation) -> project(azimuth, elevation, size, margin) }
    }

    /** Points along the great circle between two sky positions, as (azimuth, elevation) degrees. */
    fun arc(
        azimuth0Deg: Double,
        elevation0Deg: Double,
        azimuth1Deg: Double,
        elevation1Deg: Double,
        segments: Int = 32,
    ): List<Pair<Double, Double>> {
        val from = vector(azimuth0Deg, elevation0Deg)
        val to = vector(azimuth1Deg, elevation1Deg)
        val omega = acos((dot(from, to)).coerceIn(-1.0, 1.0))
        if (omega < 1e-6) return List(segments + 1) { azimuth0Deg to elevation0Deg }

        val sinOmega = sin(omega)
        return (0..segments).map { i ->
            val f = i.toDouble() / segments
            val ka = sin((1 - f) * omega) / sinOmega
            val kb = sin(f * omega) / sinOmega
            val v = DoubleArray(3) { k -> ka * from[k] + kb * to[k] }
            angles(v)
        }
    }

    private fun vector(azimuthDeg: Double, elevationDeg: Double): DoubleArray {
        val az = Math.toRadians(azimuthDeg)
        val alt = Math.toRadians(elevationDeg)
        return doubleArrayOf(cos(alt) * sin(az), cos(alt) * cos(az), sin(alt))
    }

    private fun angles(v: DoubleArray): Pair<Double, Double> {
        val length = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        val azimuth = Math.toDegrees(atan2(v[0], v[1])).let { if (it < 0) it + 360 else it }
        val elevation = Math.toDegrees(asin((v[2] / length).coerceIn(-1.0, 1.0)))
        return azimuth to elevation
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
