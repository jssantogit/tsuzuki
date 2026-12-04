package tachiyomi.data.tsuzuki.collections

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence
import tachiyomi.domain.tsuzuki.collections.cache.CatalogCacheKey
import tachiyomi.domain.tsuzuki.collections.cache.CatalogCacheLookup
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortSelection
import java.nio.file.Files

class PersistentCatalogCacheStoreRetentionTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var store: PersistentCatalogCacheStoreImpl
    private var originalNativeLibraryPath: String? = null
    private var nativeLibraryDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking {
        originalNativeLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeLibraryDirectory = Files.createTempDirectory("tsuzuki-catalog-retention-sqlite")
        val nativeLibrary = nativeLibraryDirectory!!.resolve("libsqlitejdbc.so")
        PersistentCatalogCacheStoreRetentionTest::class.java
            .getResourceAsStream("/org/sqlite/native/Linux/${nativeLibraryArchitecture()}/libsqlitejdbc.so")!!
            .use { input -> Files.copy(input, nativeLibrary) }
        nativeLibrary.toFile().setExecutable(true)
        System.setProperty("org.sqlite.lib.path", nativeLibraryDirectory.toString())

        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
        Database.Schema.create(driver).await()
        database = Database(
            driver = driver,
            historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
        )
        store = PersistentCatalogCacheStoreImpl(database)
    }

    @AfterEach
    fun tearDown() {
        if (::driver.isInitialized) driver.close()
        if (originalNativeLibraryPath == null) {
            System.clearProperty("org.sqlite.lib.path")
        } else {
            System.setProperty("org.sqlite.lib.path", originalNativeLibraryPath)
        }
        nativeLibraryDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun `native and mixed AniList pages never enter SQLite`() = runBlocking<Unit> {
        val nativeKey = key("anilist")
        val mixedKey = key("mal")
        store.put(nativeKey, page(CatalogItem("anilist", "2", "Synthetic")), 10, 100, 100)
        store.put(mixedKey, mixedPage(), 10, 100, 100)

        rawPayload(nativeKey) shouldBe null
        rawPayload(mixedKey) shouldBe null
        store.get(nativeKey, 11) shouldBe CatalogCacheLookup.Miss
        store.get(mixedKey, 11) shouldBe CatalogCacheLookup.Miss
    }

    @Test
    fun `legacy native and mixed rows are deleted on access`() = runBlocking<Unit> {
        val nativeKey = key("anilist")
        val mixedKey = key("mal")
        seedRaw(nativeKey, page(CatalogItem("anilist", "2", "Synthetic")))
        seedRaw(mixedKey, mixedPage())

        (rawPayload(nativeKey) != null) shouldBe true
        (rawPayload(mixedKey) != null) shouldBe true
        store.get(nativeKey, 11) shouldBe CatalogCacheLookup.Miss
        store.get(mixedKey, 11) shouldBe CatalogCacheLookup.Miss
        rawPayload(nativeKey) shouldBe null
        rawPayload(mixedKey) shouldBe null
    }

    @Test
    fun legacyAniListAndMixedRowsArePurgedGloballyOnFirstCacheAccess() = runBlocking<Unit> {
        val nativeKey = key("anilist")
        val mixedKey = key("mal")
        val cleanKey = key("kitsu")
        seedRaw(nativeKey, page(CatalogItem("anilist", "2", "Synthetic")))
        seedRaw(mixedKey, mixedPage())
        seedRaw(cleanKey, page(CatalogItem("kitsu", "3", "Independent title")))

        (store.get(cleanKey, 11) is CatalogCacheLookup.Hit) shouldBe true

        rawPayload(nativeKey) shouldBe null
        rawPayload(mixedKey) shouldBe null
        (rawPayload(cleanKey) != null) shouldBe true
    }

    @Test
    fun `independent mapping and memory result remain usable without retaining mixed content`() = runBlocking<Unit> {
        val key = key("mal")
        val independent = page(
            CatalogItem(
                provider = "mal",
                providerId = "1",
                title = "Synthetic native title",
                externalIds = mapOf("anilist" to "2"),
                identityEvidence = listOf(CatalogIdentityEvidence("mal", "1", "anilist", "2")),
            ),
        )

        store.put(key, independent, 10, 100, 100)
        (rawPayload(key) != null) shouldBe true
        (store.get(key, 11) as CatalogCacheLookup.Hit).page shouldBe independent

        val mixed = mixedPage()
        store.put(key, mixed, 12, 100, 100)
        rawPayload(key) shouldBe null
        mixed.items.single().titleEvidence.single().provider shouldBe "anilist"
    }

    private fun key(provider: String) = CatalogCacheKey(
        providerId = provider,
        normalizedQueryKey = CatalogCacheKey.NO_QUERY_KEY,
        sort = CollectionSortSelection.DEFAULT,
        rawOffset = 0,
        pageSize = 20,
    )

    private fun page(item: CatalogItem) = CatalogPage(items = listOf(item), hasNextPage = false)

    private fun mixedPage() = page(
        CatalogItem(
            provider = "mal",
            providerId = "1",
            title = "Synthetic native title",
            titleEvidence = listOf(CatalogTitleEvidence("anilist", "2", "primary", "Synthetic foreign title")),
        ),
    )

    private suspend fun rawPayload(key: CatalogCacheKey): String? =
        database.tsuzuki_catalog_cacheQueries.getTsuzukiCatalogCache(
            providerId = key.providerId,
            queryKey = key.normalizedQueryKey,
            sort = key.sort.cacheKey,
            rawOffset = key.rawOffset.toLong(),
            pageSize = key.pageSize.toLong(),
            mapper = { _, _, _, _, _, payloadJson, _, _, _ -> payloadJson },
        ).awaitAsOneOrNull()

    private suspend fun seedRaw(key: CatalogCacheKey, page: CatalogPage) {
        database.tsuzuki_catalog_cacheQueries.upsertTsuzukiCatalogCache(
            providerId = key.providerId,
            queryKey = key.normalizedQueryKey,
            sort = key.sort.cacheKey,
            rawOffset = key.rawOffset.toLong(),
            pageSize = key.pageSize.toLong(),
            payloadJson = CatalogPageCacheJsonCodec.encode(page),
            fetchedAt = 10,
            expiresAt = 110,
            staleUntil = 210,
        )
    }

    private fun nativeLibraryArchitecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported test host architecture: ${System.getProperty("os.arch").orEmpty()}")
    }
}
