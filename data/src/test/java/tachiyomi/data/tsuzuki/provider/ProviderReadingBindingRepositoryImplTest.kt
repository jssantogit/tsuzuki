package tachiyomi.data.tsuzuki.provider

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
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
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllSourceSelection
import tachiyomi.domain.tsuzuki.provider.reading.NativeMangaDotInventoryPrefix
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingAvailability
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingVerification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorProgress
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingBinding
import tachiyomi.domain.tsuzuki.provider.reading.ProviderSourceEditionQualification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkVerification
import java.nio.file.Files

class ProviderReadingBindingRepositoryImplTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var repository: ProviderReadingBindingRepositoryImpl
    private var originalNativeLibraryPath: String? = null
    private var nativeLibraryDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking {
        originalNativeLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeLibraryDirectory = Files.createTempDirectory("tsuzuki-provider-binding-sqlite-jdbc")
        val nativeLibrary = nativeLibraryDirectory!!.resolve("libsqlitejdbc.so")
        ProviderReadingBindingRepositoryImplTest::class.java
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
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "title",
            displayTitle = "Dandadan",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        repository = ProviderReadingBindingRepositoryImpl(database)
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
    fun `upsert get and unavailable state preserve provider neutral identity`() = runBlocking<Unit> {
        val original = binding()

        repository.upsert(original)

        repository.get("title", ProviderId("org.example.reader"), "en") shouldBe original
        repository.getByTitle("title") shouldBe listOf(original)

        repository.markUnavailable("binding", 200L)

        repository.get("title", ProviderId("org.example.reader"), "en") shouldBe
            original.copy(
                availability = ProviderBindingAvailability.UNAVAILABLE,
                updatedAt = 200L,
            )
    }

    @Test
    fun `null facet remains distinct from named facets without fake addon identity`() = runBlocking<Unit> {
        val root = binding().copy(
            id = "root",
            ref = ProviderBindingRef(
                providerId = ProviderId("org.example.reader"),
                facetId = null,
                externalWorkId = "work-root",
            ),
        )
        val en = binding().copy(id = "en")

        repository.upsert(root)
        repository.upsert(en)

        repository.get("title", ProviderId("org.example.reader"), null) shouldBe root
        repository.get("title", ProviderId("org.example.reader"), "en") shouldBe en
        repository.getByTitle("title").associateBy { it.id } shouldBe
            mapOf(
                "en" to en,
                "root" to root,
            )
    }

    @Test
    fun `edition selection cannot insert a second work into the same title provider facet`() = runBlocking<Unit> {
        val original = binding()
        val competing = original.copy(
            id = "competing-edition",
            ref = original.ref.copy(externalWorkId = "work-colored"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            updatedAt = 101L,
        )

        repository.insertIfAbsent(original) shouldBe true
        repository.insertIfAbsent(competing) shouldBe false
        repository.get("title", ProviderId("org.example.reader"), "en") shouldBe original
        repository.getByTitle("title") shouldBe listOf(original)
    }

    @Test
    fun `multi HID observations do not replace the preferred edition`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val preferred = binding()
        repository.insertIfAbsent(preferred) shouldBe true
        val first = workSource("work-42")
        val second = workSource("work-232")

        portfolio.observe(first) shouldBe true
        portfolio.observe(second) shouldBe true

        portfolio.getByTitle("title").associateBy { it.ref.externalWorkId } shouldBe
            mapOf("work-42" to first, "work-232" to second)
        repository.getByTitle("title") shouldBe listOf(preferred)
        repository.insertIfAbsent(
            preferred.copy(
                id = "different",
                ref = preferred.ref.copy(externalWorkId = "work-232"),
            ),
        ) shouldBe false
    }

    @Test
    fun `same provider HID cannot be stolen by another canonical work or stale refresh`() = runBlocking<Unit> {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "different-title",
            displayTitle = "Unrelated",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("same-hid")
        portfolio.observe(source) shouldBe true

        portfolio.observe(source.copy(canonicalTitleId = "different-title", observedAt = 300L)) shouldBe false
        portfolio.observe(
            source.copy(
                workVerification = ProviderWorkVerification.AUTHOR_CONFLICT,
                observedAt = 99L,
            ),
        ) shouldBe true
        portfolio.get(source.ref) shouldBe source

        val changed = source.copy(
            workVerification = ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED,
            observedAt = 301L,
        )
        portfolio.observe(changed) shouldBe true
        portfolio.get(source.ref) shouldBe changed
        portfolio.getByTitle("different-title") shouldBe emptyList()
    }

    @Test
    fun `source attestation needs fresh corroboration after catalog anchor changes`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("same-hid")
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "original",
            true,
            1L,
        )
        portfolio.observe(source) shouldBe true
        portfolio.get(source.ref) shouldBe source

        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "app.tsuzuki.mangaall",
            "self",
            true,
            110L,
        )
        portfolio.get(source.ref) shouldBe source
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "kitsu",
            "new",
            true,
            120L,
        )
        val stale = source.copy(
            workVerification = ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
            requiresBibliographicRevalidation = true,
        )
        portfolio.get(source.ref) shouldBe stale
        portfolio.getByTitle("title") shouldBe listOf(stale)

        portfolio.observe(
            source.copy(
                workVerification = ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
                observedAt = 130L,
            ),
        ) shouldBe true
        portfolio.get(source.ref) shouldBe stale

        val renewed = source.copy(observedAt = 140L)
        portfolio.observe(renewed) shouldBe true
        portfolio.get(source.ref) shouldBe renewed
    }

    @Test
    fun `unversioned research fingerprint cannot be interpreted as production corroboration`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("research")
        database.tsuzuki_provider_work_sourcesQueries.observeTsuzukiProviderWorkSourceWithFingerprint(
            canonicalTitleId = source.canonicalTitleId,
            providerId = source.ref.providerId.value,
            facetId = source.ref.facetId.orEmpty(),
            externalWorkId = source.ref.externalWorkId,
            workVerification = source.workVerification.name,
            editionQualification = source.editionQualification.name,
            observedAt = source.observedAt,
            catalogIdentityFingerprint = "legacy-research-only",
        )
        portfolio.get(source.ref)?.workVerification shouldBe ProviderWorkVerification.TITLE_UNVERIFIED

        portfolio.observe(
            source.copy(
                workVerification = ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
                observedAt = 110L,
            ),
        ) shouldBe true
        portfolio.get(source.ref)?.workVerification shouldBe ProviderWorkVerification.TITLE_UNVERIFIED

        val renewed = source.copy(observedAt = 120L)
        portfolio.observe(renewed) shouldBe true
        portfolio.get(source.ref) shouldBe renewed
    }

    @Test
    fun `shadow association cannot take a HID already preferred by another canonical work`() = runBlocking<Unit> {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "other-title",
            displayTitle = "Different Work",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val foreign = binding().copy(
            id = "foreign-preferred",
            canonicalTitleId = "other-title",
            ref = binding().ref.copy(externalWorkId = "foreign-hid"),
        )
        repository.insertIfAbsent(foreign) shouldBe true
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)

        portfolio.observe(workSource("foreign-hid")) shouldBe false
        portfolio.get(foreign.ref) shouldBe null
        portfolio.getByTitle("title") shouldBe emptyList()
        repository.getByTitle("other-title") shouldBe listOf(foreign)
    }

    @Test
    fun `preferred binding cannot take a HID already associated to another canonical work`() = runBlocking<Unit> {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "different-title",
            displayTitle = "Unrelated",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("work-42")
        portfolio.observe(source) shouldBe true

        val rival = binding().copy(canonicalTitleId = "different-title")
        repository.insertIfAbsent(rival) shouldBe false
        runCatching { repository.upsert(rival) }.exceptionOrNull()
            ?.let { it is IllegalArgumentException } shouldBe true
        repository.getByTitle("different-title") shouldBe emptyList()
        portfolio.get(source.ref) shouldBe source

        val legitimate = binding()
        repository.insertIfAbsent(legitimate) shouldBe true
        repository.upsert(legitimate.copy(verification = ProviderBindingVerification.USER_CONFIRMED))
        repository.getByTitle("title") shouldBe
            listOf(legitimate.copy(verification = ProviderBindingVerification.USER_CONFIRMED))
    }

    @Test
    fun `MangaAll selections require source association and never rewrite preferred binding`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val selections = MangaAllSourceSelectionRepositoryImpl(database)
        val preferred = binding()
        repository.insertIfAbsent(preferred) shouldBe true

        val en = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:one")
        val pt = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "pt-br", "mangadex:uuid")
        val english = MangaAllSourceSelection("title", en, 100)
        val portuguese = MangaAllSourceSelection("title", pt, 110)
        selections.select(english) shouldBe false
        selections.get("title", "en") shouldBe null

        portfolio.observe(
            ProviderWorkSourceAssociation(
                canonicalTitleId = "title",
                ref = en,
                workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                observedAt = 90,
            ),
        ) shouldBe true
        portfolio.observe(
            ProviderWorkSourceAssociation(
                canonicalTitleId = "title",
                ref = pt,
                workVerification = ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                observedAt = 91,
            ),
        ) shouldBe true

        selections.select(english) shouldBe true
        selections.select(portuguese) shouldBe true
        selections.get("title", "en") shouldBe english
        selections.get("title", "pt-br") shouldBe portuguese
        selections.getLatest("title") shouldBe portuguese
        repository.getByTitle("title") shouldBe listOf(preferred)

        val stale = english.copy(ref = en.copy(externalWorkId = "mangafire:unobserved"), selectedAt = 120)
        selections.select(stale) shouldBe false
        selections.get("title", "en") shouldBe english
        selections.select(english.copy(selectedAt = 50)) shouldBe true
        selections.get("title", "en") shouldBe english
    }

    @Test
    fun `source selection requires current attestation and preserves saved preference`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val selections = MangaAllSourceSelectionRepositoryImpl(database)
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:one")
        val first = workSource("unused").copy(ref = ref)
        val alternate = first.copy(ref = ref.copy(externalWorkId = "mangafire:two"))
        val choice = MangaAllSourceSelection("title", ref, 110L)
        val next = MangaAllSourceSelection("title", alternate.ref, 150L)
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "m1",
            true,
            1L,
        )
        portfolio.observe(first) shouldBe true
        portfolio.observe(alternate) shouldBe true
        selections.select(choice) shouldBe true

        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "kitsu",
            "k1",
            true,
            120L,
        )
        selections.select(next) shouldBe false
        selections.get("title", "en") shouldBe choice
        portfolio.observe(
            alternate.copy(
                workVerification = ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
                observedAt = 130L,
            ),
        ) shouldBe true
        selections.select(next) shouldBe false

        portfolio.observe(alternate.copy(observedAt = 140L)) shouldBe true
        selections.select(next) shouldBe true
        selections.get("title", "en") shouldBe next
        repository.getByTitle("title") shouldBe emptyList()
    }

    @Test
    fun `MangaAll legacy automatic binding detects a newer independent anchor`() = runBlocking<Unit> {
        val saved = binding().copy(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:zk12"),
        )
        repository.insertIfAbsent(saved) shouldBe true
        repository.getByTitle("title") shouldBe listOf(saved)
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "app.tsuzuki.mangaall",
            "source",
            true,
            110L,
        )
        repository.getByTitle("title") shouldBe listOf(saved)
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "m1",
            true,
            120L,
        )
        repository.getByTitle("title") shouldBe listOf(saved.copy(newerBibliographicAnchorAt = 120L))
        repository.get("title", saved.ref.providerId, "en")?.newerBibliographicAnchorAt shouldBe 120L
        repository.markUnavailable(saved.id, 130L)
        repository.get("title", saved.ref.providerId, "en")?.newerBibliographicAnchorAt shouldBe 120L
        val restored = saved.copy(updatedAt = 140L)
        repository.upsert(restored)
        repository.getByTitle("title") shouldBe listOf(restored.copy(newerBibliographicAnchorAt = 120L))
        repository.upsert(saved.copy(verification = ProviderBindingVerification.USER_CONFIRMED))
        repository.getByTitle("title") shouldBe
            listOf(saved.copy(verification = ProviderBindingVerification.USER_CONFIRMED))
    }

    @Test
    fun `catalog identity changes isolate durable cursors without clearing prior observations`() = runBlocking<Unit> {
        val cursors = ProviderProvisionalCursorRepositoryImpl(database)
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:zk12")
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "m1",
            true,
            1L,
        )
        val first = ProviderProvisionalCursorProgress(
            canonicalTitleId = "title",
            ref = ref,
            providerVersionCode = 14,
            configurationFingerprint = "config-a",
            expectedCursor = null,
            nextCursor = ProviderCursor("old-page"),
            completedPages = 1,
            recordedAt = 100,
        )
        cursors.commit(first)
        cursors.get("title", ref, 14, "config-a")?.nextCursor shouldBe first.nextCursor
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "kitsu",
            "k1",
            true,
            120L,
        )
        cursors.get("title", ref, 14, "config-a") shouldBe null
        cursors.commit(
            first.copy(
                expectedCursor = first.nextCursor,
                nextCursor = ProviderCursor("stale-advance"),
                completedPages = 2,
                recordedAt = 130,
            ),
        )
        cursors.get("title", ref, 14, "config-a") shouldBe null
        val renewed = first.copy(nextCursor = ProviderCursor("new-page"), recordedAt = 140)
        cursors.commit(renewed)
        cursors.get("title", ref, 14, "config-a")?.nextCursor shouldBe renewed.nextCursor
    }

    @Test
    fun `provisional cursor CAS rejects stale writers and other HID or configuration`() = runBlocking {
        val cursors = ProviderProvisionalCursorRepositoryImpl(database)
        val ref = ProviderBindingRef(
            ProviderId("app.tsuzuki.mangaall"),
            "en",
            "mangafire:zk12",
        )
        val first = ProviderProvisionalCursorProgress(
            canonicalTitleId = "title",
            ref = ref,
            providerVersionCode = 7,
            configurationFingerprint = "config-a",
            expectedCursor = null,
            nextCursor = ProviderCursor("second-page"),
            completedPages = 1,
            recordedAt = 100,
        )

        cursors.get("title", ref, 7, "config-a") shouldBe null
        cursors.commit(first)
        cursors.get("title", ref, 7, "config-a")?.nextCursor shouldBe ProviderCursor("second-page")
        cursors.get("title", ref.copy(externalWorkId = "mangafire:7p56"), 7, "config-a") shouldBe null
        cursors.get("title", ref.copy(facetId = "pt-br"), 7, "config-a") shouldBe null
        cursors.get("title", ref, 8, "config-a") shouldBe null
        cursors.get("title", ref, 7, "config-b") shouldBe null

        val second = first.copy(
            expectedCursor = ProviderCursor("second-page"),
            nextCursor = ProviderCursor("third-page"),
            completedPages = 2,
            recordedAt = 200,
        )
        cursors.commit(second)
        cursors.commit(second.copy(nextCursor = ProviderCursor("outdated-page"), completedPages = 3))
        cursors.get("title", ref, 7, "config-a")?.nextCursor shouldBe ProviderCursor("third-page")
        cursors.get("title", ref, 7, "config-a")?.completedPages shouldBe 2
        cursors.commit(
            second.copy(
                expectedCursor = ProviderCursor("third-page"),
                nextCursor = null,
                completedPages = 3,
            ),
        )
        cursors.get("title", ref, 7, "config-a") shouldBe null
    }

    @Test
    fun `provisional cursor survives repository reconstruction with same database`() = runBlocking {
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:7p56")
        val checkpoint = ProviderProvisionalCursorProgress(
            canonicalTitleId = "title",
            ref = ref,
            providerVersionCode = 7,
            configurationFingerprint = "active",
            expectedCursor = null,
            nextCursor = ProviderCursor("page-nine"),
            completedPages = 8,
            recordedAt = 100,
        )
        ProviderProvisionalCursorRepositoryImpl(database).commit(checkpoint)
        val reopened = ProviderProvisionalCursorRepositoryImpl(database)
        reopened.get("title", ref, 7, "active")?.nextCursor shouldBe ProviderCursor("page-nine")
        reopened.get("title", ref, 7, "active")?.completedPages shouldBe 8
    }

    @Test
    fun `native cursor witness survives repository reconstruction and rejects stale CAS`() = runBlocking {
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val generation = "0123456789abcdef"
        val prefix = NativeMangaDotInventoryPrefix(generation, 42L, listOf("mangadot:uploads:1"))
        val first = ProviderProvisionalCursorProgress(
            canonicalTitleId = "title",
            ref = ref,
            providerVersionCode = 11L,
            configurationFingerprint = "active",
            expectedCursor = null,
            nextCursor = ProviderCursor("m1:317:en:$generation:1"),
            completedPages = 1,
            recordedAt = 100L,
            nativePrefix = prefix,
        )
        ProviderProvisionalCursorRepositoryImpl(database).commit(first)
        val reopened = ProviderProvisionalCursorRepositoryImpl(database)
        reopened.get("title", ref, 11L, "active")?.nativePrefix shouldBe prefix

        val second = first.copy(
            expectedCursor = first.nextCursor,
            nextCursor = ProviderCursor("m1:317:en:$generation:2"),
            completedPages = 2,
            nativePrefix = prefix.copy(chapterKeys = prefix.chapterKeys + "mangadot:chapters:2"),
        )
        reopened.commit(second)
        reopened.commit(first)
        reopened.get("title", ref, 11L, "active")?.nativePrefix shouldBe second.nativePrefix
        reopened.get("title", ref.copy(facetId = "pt-br"), 11L, "active") shouldBe null
        reopened.commit(second.copy(expectedCursor = second.nextCursor, nextCursor = null, nativePrefix = null))
        reopened.get("title", ref, 11L, "active") shouldBe null
    }

    private fun workSource(hid: String) = ProviderWorkSourceAssociation(
        canonicalTitleId = "title",
        ref = ProviderBindingRef(
            providerId = ProviderId("org.example.reader"),
            facetId = "en",
            externalWorkId = hid,
        ),
        workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
        editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        observedAt = 100L,
    )

    private fun binding() = ProviderReadingBinding(
        id = "binding",
        canonicalTitleId = "title",
        ref = ProviderBindingRef(
            providerId = ProviderId("org.example.reader"),
            facetId = "en",
            externalWorkId = "work-42",
        ),
        verification = ProviderBindingVerification.EXACT,
        availability = ProviderBindingAvailability.AVAILABLE,
        createdAt = 100L,
        updatedAt = 100L,
    )

    private fun nativeLibraryArchitecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported test host architecture: ${System.getProperty("os.arch").orEmpty()}")
    }
}
