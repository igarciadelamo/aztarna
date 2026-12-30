package es.igarciadelamo.aztarna.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [CelestialEventEntity::class, ForecastCacheEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AztarnaDatabase : RoomDatabase() {
    abstract fun forecastDao(): ForecastDao
}
