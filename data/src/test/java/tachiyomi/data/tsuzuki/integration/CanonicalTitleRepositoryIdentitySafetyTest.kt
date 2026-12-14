package tachiyomi.data.tsuzuki.integration

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import tachiyomi.data.tsuzuki.CanonicalTitleRepositoryImpl
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitle
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import java.nio.file.Files

class CanonicalTitleRepositoryIdentitySafetyTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var repository: CanonicalTitleRepositoryImpl
    private var originalNativeLibraryPath: String? = null
    private var nativeLibraryDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking {
        originalNativeLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeLibraryDirectory = Files.createTempDirectory("tsuzuki-catalog-identity-sqlite")
        val nativeLibrary = nativeLibraryDirectory!!.resolve("libsqlitejdbc.so")
        CanonicalTitleRepositoryIdentitySafetyTest::class.java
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
        repository = CanonicalTitleRepositoryImpl(database)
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
    fun `two persisted owners cannot be joined through a third provider identity`() = runBlocking<Unit> {
        val mal = seed("mal-title", "One Piece", "mal", "1")
        val kitsu = seed("kitsu-title", "Different work", "kitsu", "2")
        val materializer = materializer()

        val result = materializer.fromCatalog(
            displayTitle = "Qobuz result",
            provider = "qobuz",
            externalId = "3",
            externalIds = mapOf("mal" to "1", "kitsu" to "2", "bangumi" to "4"),
        )

        result.id shouldNotBe mal.id
        result.id shouldNotBe kitsu.id
        repository.getByExternalIdentity("mal", "1") shouldBe mal
        repository.getByExternalIdentity("kitsu", "2") shouldBe kitsu
        repository.getByExternalIdentity("qobuz", "3")?.id shouldBe result.id
        repository.getByExternalIdentity("bangumi", "4") shouldBe null
        repository.getExternalIdentities(result.id).map { it.provider to it.externalId } shouldBe
            listOf("qobuz" to "3")
    }

    @Test
    fun `existing primary identity wins without absorbing a foreign owner`() = runBlocking<Unit> {
        val primary = seed("mal-title", "One Piece", "mal", "1")
        val foreign = seed("kitsu-title", "Different work", "kitsu", "2")
        val result = materializer().fromCatalog(
            displayTitle = "Updated title",
            provider = "mal",
            externalId = "1",
            externalIds = mapOf("kitsu" to "2", "anilist" to "3"),
        )

        result shouldBe primary
        repository.getByExternalIdentity("kitsu", "2") shouldBe foreign
        repository.getByExternalIdentity("anilist", "3") shouldBe null
        repository.getExternalIdentities("mal-title").map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1")
    }

    @Test
    fun `self namespace contradiction does not attach the claimed second identity`() = runBlocking<Unit> {
        val primary = seed("mal-title", "One Piece", "mal", "1")
        val result = materializer().fromCatalog(
            displayTitle = "Conflicting page",
            provider = "mal",
            externalId = "1",
            externalIds = mapOf("mal" to "9", "anilist" to "3"),
        )

        result shouldBe primary
        repository.getByExternalIdentity("mal", "9") shouldBe null
        repository.getByExternalIdentity("anilist", "3") shouldBe null
        repository.getExternalIdentities("mal-title").map { it.provider to it.externalId } shouldBe
            listOf("mal" to "1")
    }

    @Test
    fun `consistent crosswalk chain is committed as one canonical identity`() = runBlocking<Unit> {
        val mal = seed("mal-title", "One Piece", "mal", "1")
        val result = materializer().fromCatalog(
            displayTitle = "One Piece",
            provider = "kitsu",
            externalId = "2",
            externalIds = mapOf("mal" to "1"),
        )

        result shouldBe mal
        repository.getByExternalIdentity("kitsu", "2") shouldBe mal
        repository.getExternalIdentities("mal-title").map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1", "kitsu" to "2")
    }

    @Test
    fun `concurrent provider claims for the same external work converge atomically`() = runBlocking<Unit> {
        val qobuz = materializer()
        val kitsu = materializer()

        val results = coroutineScope {
            listOf(
                async {
                    qobuz.fromCatalog(
                        displayTitle = "Work from Qobuz",
                        provider = "qobuz",
                        externalId = "3",
                        externalIds = mapOf("mal" to "1"),
                    )
                },
                async {
                    kitsu.fromCatalog(
                        displayTitle = "Work from Kitsu",
                        provider = "kitsu",
                        externalId = "2",
                        externalIds = mapOf("mal" to "1"),
                    )
                },
            ).awaitAll()
        }

        results.map { it.id }.distinct().size shouldBe 1
        val canonicalId = results.first().id
        repository.getByExternalIdentity("mal", "1")?.id shouldBe canonicalId
        repository.getByExternalIdentity("qobuz", "3")?.id shouldBe canonicalId
        repository.getByExternalIdentity("kitsu", "2")?.id shouldBe canonicalId
        repository.getExternalIdentities(canonicalId).map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1", "qobuz" to "3", "kitsu" to "2")
    }

    @Test
    fun `failed crosswalk insertion rolls back the native title and earlier identities`() = runBlocking<Unit> {
        // Fail the actual SQLite write inside materializeCatalogIdentities, not a
        // delegated repository method that the production transaction bypasses.
        driver.execute(
            null,
            """
            CREATE TRIGGER fail_catalog_crosswalk BEFORE INSERT ON tsuzuki_external_identities
            WHEN NEW.provider = 'bangumi' AND NEW.external_id = '4'
            BEGIN
                SELECT RAISE(ABORT, 'synthetic crosswalk write failure');
            END
            """.trimIndent(),
            0,
        ).await()
        val materializer = materializer()
        val failure = runCatching {
            materializer.fromCatalog(
                displayTitle = "Synthetic work",
                provider = "qobuz",
                externalId = "3",
                externalIds = linkedMapOf("mal" to "1", "bangumi" to "4"),
            )
        }.exceptionOrNull()
        (failure?.message?.contains("synthetic crosswalk write failure") == true) shouldBe true

        repository.getAllAsFlow().first().none { it.displayTitle == "Synthetic work" } shouldBe true
        repository.getByExternalIdentity("qobuz", "3") shouldBe null
        repository.getByExternalIdentity("mal", "1") shouldBe null
        repository.getByExternalIdentity("bangumi", "4") shouldBe null

        driver.execute(null, "DROP TRIGGER fail_catalog_crosswalk", 0).await()
        val retried = materializer.fromCatalog(
            displayTitle = "Synthetic work",
            provider = "qobuz",
            externalId = "3",
            externalIds = linkedMapOf("mal" to "1", "bangumi" to "4"),
        )
        repository.getExternalIdentities(retried.id).map { it.provider to it.externalId }.toSet() shouldBe
            setOf("qobuz" to "3", "mal" to "1", "bangumi" to "4")
    }

    @Test
    fun `two native works cannot claim the same persisted foreign id`() = runBlocking<Unit> {
        val first = materializer().fromCatalog(
            displayTitle = "First Qobuz work",
            provider = "qobuz",
            externalId = "1",
            externalIds = mapOf("mal" to "5"),
        )
        val second = materializer().fromCatalog(
            displayTitle = "Second Qobuz work",
            provider = "qobuz",
            externalId = "2",
            externalIds = mapOf("mal" to "5"),
        )

        (first.id == second.id) shouldBe false
        repository.getByExternalIdentity("mal", "5") shouldBe first
        repository.getByExternalIdentity("qobuz", "1") shouldBe first
        repository.getByExternalIdentity("qobuz", "2") shouldBe second
        repository.getExternalIdentities(second.id).map { it.provider to it.externalId } shouldBe
            listOf("qobuz" to "2")
    }

    @Test
    fun displayTitleUpdateIsCompareAndSetAndPreservesCanonicalIdentity() = runBlocking<Unit> {
        val title = seed("title", "Legacy title", "mal", "1")
        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = title.id,
            provider = "AniList",
            sourceKey = "primary",
            value = "Legacy title",
            updatedAt = 100L,
        )

        repository.replaceLegacyAniListDisplayTitleIfUnchanged(
            canonicalTitleId = title.id,
            expectedDisplayTitle = "Legacy title",
            newDisplayTitle = "Independent title",
            updatedAt = 200L,
        ) shouldBe true
        repository.getById(title.id)?.displayTitle shouldBe "Independent title"
        repository.getById(title.id)?.updatedAt shouldBe 200L

        repository.replaceLegacyAniListDisplayTitleIfUnchanged(
            canonicalTitleId = title.id,
            expectedDisplayTitle = "Legacy title",
            newDisplayTitle = "Stale title",
            updatedAt = 300L,
        ) shouldBe false
        repository.getById(title.id)?.displayTitle shouldBe "Independent title"
        repository.getByExternalIdentity("mal", "1")?.id shouldBe title.id
    }

    @Test
    fun legacyNameReplacementRequiresExclusivePositiveProvenance() = runBlocking<Unit> {
        val title = seed("title", "Existing name", "mal", "1")
        suspend fun attempt() = repository.replaceLegacyAniListDisplayTitleIfUnchanged(
            canonicalTitleId = title.id,
            expectedDisplayTitle = title.displayTitle,
            newDisplayTitle = "New independent name",
            updatedAt = 200L,
        )

        attempt() shouldBe false
        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = title.id,
            provider = "AniList",
            sourceKey = "primary",
            value = "Existing name",
            updatedAt = 100L,
        )
        database.tsuzuki_title_name_observationsQueries.upsertTsuzukiTitleNameObservation(
            canonicalTitleId = title.id,
            provider = "mal",
            sourceKey = "primary",
            value = "Existing name",
            updatedAt = 100L,
        )
        attempt() shouldBe false
        repository.getById(title.id) shouldBe title
    }

    private suspend fun seed(
        titleId: String,
        title: String,
        provider: String,
        externalId: String,
    ): CanonicalTitle {
        val now = 1L
        val canonical = CanonicalTitle(
            id = titleId,
            displayTitle = title,
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = now,
            updatedAt = now,
        )
        return repository.getOrCreateByExternalIdentity(
            canonical,
            ExternalIdentity(titleId, provider, externalId, true, now),
        )
    }

    private fun materializer(): MaterializeCanonicalTitle = MaterializeCanonicalTitle(repository)

    private fun nativeLibraryArchitecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported test host architecture: ${System.getProperty("os.arch").orEmpty()}")
    }
}
