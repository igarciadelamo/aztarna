package es.igarciadelamo.aztarna.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ForecastDao {

    /** The stored forecast metadata, or null before the first successful sync. */
    @Query("SELECT * FROM forecast_cache WHERE id = ${ForecastCacheEntity.SINGLE_ROW}")
    fun observeCache(): Flow<ForecastCacheEntity?>

    /** The agenda, in the order the API already sorted it. */
    @Query("SELECT * FROM celestial_events ORDER BY windowStart ASC")
    fun observeEvents(): Flow<List<CelestialEventEntity>>

    /**
     * Alerts that are still in the future, which is what `BootReceiver` and the rescheduling rule
     * need after a reboot (PRODUCT.md §3): every alert is cancelled and only these are rescheduled.
     */
    @Query("SELECT * FROM celestial_events WHERE notifyAt IS NOT NULL AND notifyAt > :now ORDER BY notifyAt ASC")
    suspend fun alertsAfter(now: Long): List<CelestialEventEntity>

    @Query("SELECT * FROM celestial_events ORDER BY windowStart ASC")
    suspend fun events(): List<CelestialEventEntity>

    @Upsert
    suspend fun upsertCache(cache: ForecastCacheEntity)

    @Upsert
    suspend fun upsertEvents(events: List<CelestialEventEntity>)

    @Query("DELETE FROM celestial_events")
    suspend fun deleteEvents()

    /**
     * One sync = one transaction. The app must never read events from one response next to the
     * `tonight` block of another, which is what a delete+insert without a transaction would allow.
     */
    @Transaction
    suspend fun replaceForecast(cache: ForecastCacheEntity, events: List<CelestialEventEntity>) {
        deleteEvents()
        upsertEvents(events)
        upsertCache(cache)
    }
}
