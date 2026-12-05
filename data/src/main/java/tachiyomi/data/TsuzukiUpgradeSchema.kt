package tachiyomi.data

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema

/**
 * Schema 64 was shipped on two development branches with different changes:
 * collection orientation on one and the ClearLogo cache on the other.
 * Reconcile the actual schema rather than assuming the version identifies both.
 */
object TsuzukiUpgradeSchema : SqlSchema<QueryResult.AsyncValue<Unit>> by Database.Schema {

    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.AsyncValue<Unit> = QueryResult.AsyncValue {
        var current = oldVersion
        if (current < 64L && newVersion >= 64L) {
            if (current < 63L) {
                Database.Schema.migrate(driver, current, 63L, *callbacks).await()
                current = 63L
            }
            if (hasLandscapeColumn(driver)) {
                // The physical column is already present; do not execute ALTER twice.
                callbacks.filter { it.afterVersion == 64L }.forEach { it.block(driver) }
            } else {
                Database.Schema.migrate(driver, current, 64L, *callbacks).await()
            }
            current = 64L
        }
        if (current < newVersion) {
            Database.Schema.migrate(driver, current, newVersion, *callbacks).await()
        }
        if (newVersion >= 66L && !hasLandscapeColumn(driver)) {
            driver.execute(
                null,
                "ALTER TABLE tsuzuki_collections ADD COLUMN landscape_mode INTEGER NOT NULL DEFAULT 0",
                0,
            ).await()
        }
    }

    private suspend fun hasLandscapeColumn(driver: SqlDriver): Boolean =
        driver.executeQuery(
            null,
            "SELECT 1 FROM pragma_table_info('tsuzuki_collections') WHERE name = 'landscape_mode'",
            { cursor -> cursor.next() },
            0,
        ).await()
}
