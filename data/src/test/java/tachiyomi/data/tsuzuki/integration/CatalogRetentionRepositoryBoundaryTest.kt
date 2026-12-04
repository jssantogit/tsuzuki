package tachiyomi.data.tsuzuki.integration

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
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
import tachiyomi.data.tsuzuki.TitleFormatObservationRepositoryImpl
import tachiyomi.data.tsuzuki.TitleNameObservationRepositoryImpl
import tachiyomi.data.tsuzuki.artwork.TitleArtworkRepositoryImpl
import tachiyomi.data.tsuzuki.metadata.ReportedChapterCountRepositoryImpl
import tachiyomi.domain.tsuzuki.artwork.model.TitleArtworkObservation
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.library.model.TitleFormatObservation
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import java.nio.file.Files

class CatalogRetentionRepositoryBoundaryTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private var originalNativeLibraryPath: String? = null
    private var nativeLibraryDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking<Unit> {
        originalNativeLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeLibraryDirectory = Files.createTempDirectory("tsuzuki-anilist-retention")
        val nativeLibrary = nativeLibraryDirectory!!.resolve("libsqlitejdbc.so")
        CatalogRetentionRepositoryBoundaryTest::class.java
            .getResourceAsStream("/org/sqlite/native/Linux/" + nativeLibraryArchitecture() + "/libsqlitejdbc.so")!!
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
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "title",
            displayTitle = "Title",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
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
    fun legacyAniListObservationsArePhysicallyPurgedBeforeRepositoryReadsReturn() = runBlocking<Unit> {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "other",
            displayTitle = "Other",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = "title",
            provider = "AniList",
            sourceKey = "en",
            value = "Legacy title",
            updatedAt = 100L,
        )
        database.tsuzuki_title_format_observationsQueries.upsertTsuzukiTitleFormatObservation(
            canonicalTitleId = "title",
            provider = "AniList",
            format = CatalogItemFormat.MANGA.name,
            updatedAt = 100L,
        )
        database.tsuzuki_reported_chapter_countsQueries.upsertTsuzukiReportedChapterCount(
            canonicalTitleId = "title",
            provider = "AniList",
            chapterCount = 42L,
            updatedAt = 100L,
        )
        database.tsuzuki_title_artwork_observationsQueries.upsertTsuzukiTitleArtworkObservation(
            canonicalTitleId = "title",
            provider = "AniList",
            coverUrl = "https://example.invalid/cover.jpg",
            bannerUrl = null,
            updatedAt = 100L,
        )

        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = "other",
            provider = "AniList",
            sourceKey = "en",
            value = "Other legacy",
            updatedAt = 100L,
        )
        database.tsuzuki_title_format_observationsQueries.upsertTsuzukiTitleFormatObservation(
            canonicalTitleId = "other",
            provider = "AniList",
            format = CatalogItemFormat.MANGA.name,
            updatedAt = 100L,
        )
        database.tsuzuki_reported_chapter_countsQueries.upsertTsuzukiReportedChapterCount(
            canonicalTitleId = "other",
            provider = "AniList",
            chapterCount = 12L,
            updatedAt = 100L,
        )
        database.tsuzuki_title_artwork_observationsQueries.upsertTsuzukiTitleArtworkObservation(
            canonicalTitleId = "other",
            provider = "AniList",
            coverUrl = "https://example.invalid/other.jpg",
            bannerUrl = null,
            updatedAt = 100L,
        )

        TitleNameObservationRepositoryImpl(database).getByTitle("title") shouldBe emptyList()
        TitleFormatObservationRepositoryImpl(database).observeAll().first() shouldBe emptyList()
        ReportedChapterCountRepositoryImpl(database).getByTitle("title") shouldBe emptyList()
        val artwork = TitleArtworkRepositoryImpl(database)
        artwork.getByTitle("title") shouldBe emptyList()
        artwork.observeAll().first() shouldBe emptyList()

        database.tsuzuki_title_name_observationsQueries
            .getAllTsuzukiTitleNameObservations { _, _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_title_format_observationsQueries
            .getAllTsuzukiTitleFormatObservations { _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_reported_chapter_countsQueries
            .getAllTsuzukiReportedChapterCounts { _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_title_artwork_observationsQueries
            .getAllTsuzukiTitleArtworkObservations { _, _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun aniListObservationsCannotBeReinsertedThroughRepositoryBoundaries() = runBlocking<Unit> {
        val names = TitleNameObservationRepositoryImpl(database)
        val formats = TitleFormatObservationRepositoryImpl(database)
        val counts = ReportedChapterCountRepositoryImpl(database)
        val artwork = TitleArtworkRepositoryImpl(database)

        (
            runCatching {
                names.upsert(TitleNameObservation("title", "AnIList", "en", "Legacy title", 100L))
            }.exceptionOrNull() is IllegalArgumentException
            ) shouldBe true
        (
            runCatching {
                formats.upsert(TitleFormatObservation("title", "AnIList", CatalogItemFormat.MANGA, 100L))
            }.exceptionOrNull() is IllegalArgumentException
            ) shouldBe true
        (
            runCatching {
                counts.upsert(ReportedChapterCount("title", "AnIList", 42, 100L))
            }.exceptionOrNull() is IllegalArgumentException
            ) shouldBe true
        (
            runCatching {
                artwork.upsert(
                    TitleArtworkObservation("title", "AnIList", "https://example.invalid/cover.jpg", updatedAt = 100L),
                )
            }.exceptionOrNull() is IllegalArgumentException
            ) shouldBe true

        database.tsuzuki_title_name_observationsQueries
            .getTsuzukiTitleNameObservationsByTitle("title") { _, _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_title_format_observationsQueries
            .getAllTsuzukiTitleFormatObservations { _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_reported_chapter_countsQueries
            .getTsuzukiReportedChapterCountsByTitle("title") { _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
        database.tsuzuki_title_artwork_observationsQueries
            .getTsuzukiTitleArtworkObservationsByTitle("title") { _, _, _, _, _ -> Unit }
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun independentObservationsSurviveGlobalRetentionCleanup() = runBlocking<Unit> {
        val names = TitleNameObservationRepositoryImpl(database)
        val formats = TitleFormatObservationRepositoryImpl(database)
        val counts = ReportedChapterCountRepositoryImpl(database)
        val artwork = TitleArtworkRepositoryImpl(database)
        val name = TitleNameObservation("title", "mal", "en", "Independent title", 100L)
        val format = TitleFormatObservation("title", "mal", CatalogItemFormat.MANGA, 100L)
        val count = ReportedChapterCount("title", "mal", 42, 100L)
        val cover = TitleArtworkObservation("title", "mal", "https://example.invalid/mal.jpg", updatedAt = 100L)
        names.upsert(name)
        formats.upsert(format)
        counts.upsert(count)
        artwork.upsert(cover)

        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = "title",
            provider = "ANILIST",
            sourceKey = "en",
            value = "Legacy title",
            updatedAt = 200L,
        )
        database.tsuzuki_title_format_observationsQueries.upsertTsuzukiTitleFormatObservation(
            canonicalTitleId = "title",
            provider = "ANILIST",
            format = CatalogItemFormat.MANGA.name,
            updatedAt = 200L,
        )
        database.tsuzuki_reported_chapter_countsQueries.upsertTsuzukiReportedChapterCount(
            canonicalTitleId = "title",
            provider = "ANILIST",
            chapterCount = 12L,
            updatedAt = 200L,
        )
        database.tsuzuki_title_artwork_observationsQueries.upsertTsuzukiTitleArtworkObservation(
            canonicalTitleId = "title",
            provider = "ANILIST",
            coverUrl = "https://example.invalid/legacy.jpg",
            bannerUrl = null,
            updatedAt = 200L,
        )

        names.getByTitle("title") shouldBe listOf(name)
        formats.observeAll().first() shouldBe listOf(format)
        counts.getByTitle("title") shouldBe listOf(count)
        artwork.getByTitle("title") shouldBe listOf(cover)
        artwork.observeAll().first() shouldBe listOf(cover)
        database.tsuzuki_title_name_observationsQueries
            .getAllTsuzukiTitleNameObservations { _, provider, _, _, _ -> provider }
            .awaitAsList() shouldBe listOf("mal")
        database.tsuzuki_title_format_observationsQueries
            .getAllTsuzukiTitleFormatObservations { _, provider, _, _ -> provider }
            .awaitAsList() shouldBe listOf("mal")
        database.tsuzuki_reported_chapter_countsQueries
            .getAllTsuzukiReportedChapterCounts { _, provider, _, _ -> provider }
            .awaitAsList() shouldBe listOf("mal")
        database.tsuzuki_title_artwork_observationsQueries
            .getAllTsuzukiTitleArtworkObservations { _, provider, _, _, _ -> provider }
            .awaitAsList() shouldBe listOf("mal")
    }

    private fun nativeLibraryArchitecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported host architecture: " + System.getProperty("os.arch").orEmpty())
    }
}
