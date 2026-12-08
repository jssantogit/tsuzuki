package eu.kanade.tachiyomi.data.tsuzuki.collections

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.FileProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.data.TsuzukiUpgradeSchema
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CollectionSchemaUpgradeInstrumentedTest {

    @Test
    fun upgradeFromCollectionsOnlyVersion63() = runBlocking {
        verifyUpgrade(63L, hasLandscape = false, hasCache = false)
    }

    @Test
    fun upgradeFromClearLogoOnlyVersion64() = runBlocking {
        verifyUpgrade(64L, hasLandscape = false, hasCache = true)
    }

    @Test
    fun upgradeFromOrientationOnlyVersion64() = runBlocking {
        verifyUpgrade(64L, hasLandscape = true, hasCache = false)
    }

    @Test
    fun upgradeFromVersion63WithExistingCache() = runBlocking {
        verifyUpgrade(63L, hasLandscape = false, hasCache = true)
    }

    @Test
    fun upgradeFromIntegratedVersion65() = runBlocking {
        verifyUpgrade(65L, hasLandscape = true, hasCache = true)
    }

    @Test
    fun upgradeFromVersion65MissingOrientation() = runBlocking {
        verifyUpgrade(65L, hasLandscape = false, hasCache = true)
    }

    @Test
    fun upgradeFromVersion63WithExistingOrientation() = runBlocking {
        verifyUpgrade(63L, hasLandscape = true, hasCache = true)
    }

    @Test
    fun upgradeFromVersion66MissingOrientation() = runBlocking {
        verifyUpgrade(66L, hasLandscape = false, hasCache = true)
    }

    @Test
    fun upgradeFromVersion66MissingCache() = runBlocking {
        verifyUpgrade(66L, hasLandscape = true, hasCache = false)
    }

    @Test
    fun upgradeFromVersion66MissingBoth() = runBlocking {
        verifyUpgrade(66L, hasLandscape = false, hasCache = false)
    }

    private suspend fun verifyUpgrade(oldVersion: Long, hasLandscape: Boolean, hasCache: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "schema-upgrade-${UUID.randomUUID()}.db"
        val legacySchema = object : SqlSchema<QueryResult.AsyncValue<Unit>> by Database.Schema {
            override val version = oldVersion

            override fun create(driver: SqlDriver): QueryResult.AsyncValue<Unit> = QueryResult.AsyncValue {
                Database.Schema.create(driver).await()
                driver.execute(
                    null,
                    "INSERT INTO tsuzuki_collections " +
                        "(id, title, origin, sort_order, schema_version, revision, " +
                        "created_at, updated_at, landscape_mode) " +
                        "VALUES ('saved', 'Saved collection', 'LOCAL', 0, 1, 1, 10, 20, 1)",
                    0,
                ).await()
                if (!hasLandscape) {
                    driver.execute(null, "ALTER TABLE tsuzuki_collections DROP COLUMN landscape_mode", 0).await()
                }
                if (hasCache) {
                    driver.execute(
                        null,
                        "INSERT INTO tsuzuki_clear_logo_cache " +
                            "(identity_key, status, attribution, checked_at, expires_at) " +
                            "VALUES ('cached', 'FOUND', 'Saved author', 10, 20)",
                        0,
                    ).await()
                } else {
                    driver.execute(null, "DROP TABLE tsuzuki_clear_logo_cache", 0).await()
                }
                driver.execute(null, "PRAGMA user_version = $oldVersion", 0).await()
                Unit
            }
        }
        fun open(schema: SqlSchema<QueryResult.AsyncValue<Unit>>): SqlDriver = AndroidxSqliteDriver(
            driver = BundledSQLiteDriver(),
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, name),
            schema = schema,
            configuration = AndroidxSqliteConfiguration(isForeignKeyConstraintsEnabled = true),
        )

        try {
            open(legacySchema).let { driver ->
                try {
                    assertEquals(1L, scalar(driver, "SELECT COUNT(*) FROM tsuzuki_collections WHERE id = 'saved'"))
                    assertEquals(oldVersion, scalar(driver, "PRAGMA user_version"))
                } finally {
                    driver.close()
                }
            }
            repeat(2) {
                open(TsuzukiUpgradeSchema).let { driver ->
                    try {
                        assertEquals(Database.Schema.version, scalar(driver, "PRAGMA user_version"))
                        assertEquals(
                            if (hasLandscape) 1L else 0L,
                            scalar(driver, "SELECT landscape_mode FROM tsuzuki_collections WHERE id = 'saved'"),
                        )
                        assertEquals(
                            1L,
                            scalar(driver, "SELECT COUNT(*) FROM tsuzuki_collections WHERE title = 'Saved collection'"),
                        )
                        assertEquals(
                            if (hasCache) 1L else 0L,
                            scalar(
                                driver,
                                "SELECT COUNT(*) FROM tsuzuki_clear_logo_cache WHERE attribution = 'Saved author'",
                            ),
                        )
                        assertEquals(
                            1L,
                            scalar(
                                driver,
                                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' " +
                                    "AND name = 'tsuzuki_clear_logo_cache_expiry_index'",
                            ),
                        )
                    } finally {
                        driver.close()
                    }
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun scalar(driver: SqlDriver, sql: String): Long? =
        driver.executeQuery(
            null,
            sql,
            { cursor ->
                QueryResult.AsyncValue {
                    if (cursor.next().await()) cursor.getLong(0) else null
                }
            },
            0,
        ).await()
}
