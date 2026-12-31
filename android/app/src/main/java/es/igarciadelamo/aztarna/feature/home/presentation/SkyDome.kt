package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import es.igarciadelamo.aztarna.core.ui.labels.directionLabel
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Where to look, drawn the same way as the dev console: horizon at the rim, zenith at the centre,
 * north up. Satellites get their whole path (the server sends start, peak and end); everything else
 * gets a point at its best view, and meteor showers mark the radiant.
 */
@Composable
internal fun SkyDome(
    event: CelestialEventEntity,
    modifier: Modifier = Modifier,
    size: Dp = 160.dp,
) {
    val measurer = rememberTextMeasurer()
    val labels = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
    val lineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    val fillColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    val markerColor = MaterialTheme.colorScheme.secondary
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    val compass = listOf(
        0.0 to stringResource(R.string.dome_north),
        90.0 to stringResource(R.string.dome_east),
        180.0 to stringResource(R.string.dome_south),
        270.0 to stringResource(R.string.dome_west),
    )
    val startText = stringResource(R.string.dome_start)
    val isShower = event.category == "METEOR_SHOWER"
    val pointText = stringResource(if (isShower) R.string.dome_radiant else R.string.dome_best_view)
    val description = domeDescription(event, isShower, pointText)

    Canvas(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = description },
    ) {
        val margin = 20.dp.toPx()
        val side = this.size.minDimension
        val centre = Offset(side / 2f, side / 2f)
        val radius = side / 2f - margin
        val style = labels.copy(color = textColor)

        // Horizon filled, then the rings at 30° and 60° of elevation.
        drawCircle(fillColor, radius, centre, style = Fill)
        drawCircle(lineColor, radius, centre, style = Stroke(1.dp.toPx()))
        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
        listOf(30.0, 60.0).forEach { elevation ->
            drawCircle(
                color = lineColor,
                radius = SkyProjection.radiusFor(elevation, side, margin),
                center = centre,
                style = Stroke(1.dp.toPx(), pathEffect = dash),
            )
        }

        compass.forEach { (azimuth, text) ->
            val a = Math.toRadians(azimuth)
            val labelRadius = radius + 12.dp.toPx()
            drawCentredText(
                measurer = measurer,
                text = text,
                style = style,
                at = Offset(
                    centre.x + (labelRadius * sin(a)).toFloat(),
                    centre.y - (labelRadius * cos(a)).toFloat(),
                ),
            )
        }

        if (event.startAzimuthDeg != null && event.startElevationDeg != null &&
            event.peakAzimuthDeg != null && event.maxElevationDeg != null
        ) {
            drawSatellitePath(
                event = event,
                centre = centre,
                side = side,
                margin = margin,
                markerColor = markerColor,
                measurer = measurer,
                style = style,
                startText = startText,
            )
        } else {
            drawViewPoint(
                event = event,
                centre = centre,
                radius = radius,
                side = side,
                margin = margin,
                markerColor = markerColor,
                measurer = measurer,
                style = style,
                pointText = pointText,
                isShower = isShower,
            )
        }
    }
}

private fun DrawScope.drawSatellitePath(
    event: CelestialEventEntity,
    centre: Offset,
    side: Float,
    margin: Float,
    markerColor: androidx.compose.ui.graphics.Color,
    measurer: TextMeasurer,
    style: TextStyle,
    startText: String,
) {
    val points = SkyProjection.path(
        startAzimuthDeg = event.startAzimuthDeg!!,
        startElevationDeg = event.startElevationDeg!!,
        peakAzimuthDeg = event.peakAzimuthDeg!!,
        peakElevationDeg = event.maxElevationDeg!!,
        endAzimuthDeg = event.endAzimuthDeg ?: event.peakAzimuthDeg,
        endElevationDeg = event.endElevationDeg ?: event.maxElevationDeg,
        size = side,
        margin = margin,
    ).map { Offset(it.x, it.y) }

    val path = Path().apply {
        moveTo(points.first().x, points.first().y)
        points.drop(1).forEach { lineTo(it.x, it.y) }
    }
    drawPath(path, markerColor, style = Stroke(3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))

    // Start dot and the arrow of travel at the end.
    val start = points.first()
    drawCircle(markerColor, 5.dp.toPx(), start)

    val end = points.last()
    val previous = points[points.size - 2]
    val degrees = Math.toDegrees(atan2((end.y - previous.y).toDouble(), (end.x - previous.x).toDouble())).toFloat()
    rotate(degrees = degrees, pivot = end) {
        val arrow = Path().apply {
            moveTo(end.x, end.y)
            lineTo(end.x - 9.dp.toPx(), end.y - 5.dp.toPx())
            lineTo(end.x - 9.dp.toPx(), end.y + 5.dp.toPx())
            close()
        }
        drawPath(arrow, markerColor)
    }

    drawCentredText(measurer, startText, style, inwardOf(start, centre, 30.dp.toPx()))
}

private fun DrawScope.drawViewPoint(
    event: CelestialEventEntity,
    centre: Offset,
    radius: Float,
    side: Float,
    margin: Float,
    markerColor: androidx.compose.ui.graphics.Color,
    measurer: TextMeasurer,
    style: TextStyle,
    pointText: String,
    isShower: Boolean,
) {
    val azimuth = event.peakAzimuthDeg ?: return
    val elevation = event.maxElevationDeg ?: return
    val projected = SkyProjection.project(azimuth, elevation, side, margin)
    val point = Offset(projected.x, projected.y)

    if (isShower) {
        // The radiant is where the meteors appear to come from, not a spot to stare at.
        drawCircle(markerColor.copy(alpha = 0.07f), radius * 0.9f, centre, style = Fill)
    }
    drawCircle(markerColor, if (isShower) 9.dp.toPx() else 7.dp.toPx(), point)
    // Above the dot in the lower half, below it in the upper half: either way the label stays inside
    // the ring and away from the compass letters.
    val label = Offset(
        point.x,
        point.y + (if (point.y > centre.y) -18.dp.toPx() else 18.dp.toPx()),
    )
    drawCentredText(measurer, pointText, style, label)
}

/**
 * Label offset towards the middle of the dome: a marker near the rim would otherwise put its label on
 * top of the compass letters, which live just outside it.
 */
private fun inwardOf(point: Offset, centre: Offset, distance: Float): Offset {
    val dx = centre.x - point.x
    val dy = centre.y - point.y
    val length = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
    return Offset(point.x + dx / length * distance, point.y + dy / length * distance)
}

private fun DrawScope.drawCentredText(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    at: Offset,
) {
    val layout = measurer.measure(AnnotatedString(text), style)
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f),
    )
}

/** What a screen reader hears instead of the drawing. */
@Composable
private fun domeDescription(
    event: CelestialEventEntity,
    isShower: Boolean,
    pointText: String,
): String {
    val peakDirection = directionLabel(event.peakDirection) ?: ""
    val elevation = (event.maxElevationDeg ?: 0.0).roundToInt()

    if (event.startAzimuthDeg != null) {
        val from = directionLabel(event.startDirection) ?: peakDirection
        val to = directionLabel(event.endDirection) ?: peakDirection
        return stringResource(R.string.dome_path_description, from, to, elevation)
    }
    return stringResource(
        if (isShower) R.string.dome_radiant_description else R.string.dome_point_description,
        peakDirection,
        elevation,
    ).ifEmpty { pointText }
}
