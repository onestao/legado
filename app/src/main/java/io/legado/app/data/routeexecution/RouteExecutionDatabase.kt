package io.legado.app.data.routeexecution

import androidx.room.Database
import androidx.room.RoomDatabase

/** Separate device-local schema. No default singleton, no production open path,
 * no destructive migration and no main-thread query opt-in. */
@Database(
    version = 1,
    exportSchema = true,
    entities = [RouteExecutionAuthority::class, RouteExecutionBucket::class,
        RouteExecutionRoute::class, RouteExecutionFamily::class, RouteExecutionAttempt::class,
        RouteExecutionReceipt::class]
)
abstract class RouteExecutionDatabase : RoomDatabase() {
    abstract fun executionDao(): RouteExecutionDao
    companion object {
        const val DATABASE_NAME = "legado_route_execution.db"
    }
}
