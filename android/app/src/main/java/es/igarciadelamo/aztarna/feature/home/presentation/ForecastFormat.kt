package es.igarciadelamo.aztarna.feature.home.presentation

import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Formatting only, no astronomy: the server already decided what happens and when. Everything takes
 * the zone and locale as parameters so it can be tested without a device.
 */
internal object ForecastFormat {

    /**
     * The night an instant belongs to (PRODUCT.md §5): before local noon it is still the previous
     * date's night, because a 06:00 pass is the tail of the night that started yesterday.
     */
    fun nightOf(epochMs: Long, zone: ZoneId): LocalDate {
        val local = Instant.ofEpochMilli(epochMs).atZone(zone)
        return if (local.hour < 12) local.toLocalDate().minusDays(1) else local.toLocalDate()
    }

    /** Device-local time; the short style keeps 24 h or 12 h as the device prefers. */
    fun time(epochMs: Long, zone: ZoneId, locale: Locale): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun date(date: LocalDate, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .format(date)

    /** Events grouped by night, each group in the order the server sorted them. */
    fun groupByNight(
        events: List<CelestialEventEntity>,
        zone: ZoneId,
    ): List<NightGroup> = events
        .groupBy { nightOf(it.windowStart, zone) }
        .map { (date, nightEvents) -> NightGroup(date, nightEvents.sortedBy { it.windowStart }) }
        .sortedBy { it.date }
}

/** One night of the agenda. */
internal data class NightGroup(
    val date: LocalDate,
    val events: List<CelestialEventEntity>,
)
