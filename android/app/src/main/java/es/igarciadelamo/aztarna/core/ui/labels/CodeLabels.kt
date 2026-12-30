package es.igarciadelamo.aztarna.core.ui.labels

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * The composables the screens use. Every one returns `null` for a code this version does not know,
 * so an older app shows fewer labels instead of printing `TOO_CLOUDY` on screen.
 */

@Composable
fun targetLabel(code: String): String? {
    ApiCodeResources.targets[code]?.let { return stringResource(it) }
    val (first, second) = ApiCodeResources.conjunctionBodies(code) ?: return null
    return stringResource(
        ApiCodeResources.CONJUNCTION_FORMAT,
        stringResource(first),
        stringResource(second),
    )
}

@Composable
fun reasonLabel(code: String): String? = label(ApiCodeResources.reasons, code)

@Composable
fun conditionLabel(code: String?): String? = label(ApiCodeResources.conditions, code)

@Composable
fun brightnessLabel(code: String?): String? = label(ApiCodeResources.brightness, code)

@Composable
fun heightLabel(code: String?): String? = label(ApiCodeResources.heights, code)

@Composable
fun directionLabel(code: String?): String? = label(ApiCodeResources.directions, code)

/** The first [max] tips this version knows, in the order the server sent them (most specific first). */
@Composable
fun tipLabels(codes: List<String>, max: Int = 3): List<String> =
    codes.mapNotNull { ApiCodeResources.tips[it] }
        .take(max)
        .map { stringResource(it) }

@Composable
private fun label(table: Map<String, Int>, code: String?): String? =
    code?.let { table[it] }?.let { stringResource(it) }
