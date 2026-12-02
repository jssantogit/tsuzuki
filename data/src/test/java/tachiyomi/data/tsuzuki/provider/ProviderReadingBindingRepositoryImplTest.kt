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
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadata
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadataCodec
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllSourceSelection
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingAvailability
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingVerification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorProgress
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingBinding
import tachiyomi.domain.tsuzuki.provider.reading.ProviderSourceEditionQualification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkVerification
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId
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
    fun `catalog conflict wins equal timestamp races without changing title ownership`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("catalog-race")
        val conflict = source.copy(workVerification = ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT)
        portfolio.observe(source) shouldBe true
        portfolio.observe(conflict) shouldBe true
        portfolio.observe(source) shouldBe true
        portfolio.get(source.ref) shouldBe conflict
        val older = source.copy(observedAt = source.observedAt - 1)
        portfolio.observe(older) shouldBe true
        portfolio.get(source.ref) shouldBe conflict
    }

    @Test
    fun `catalog conflict survives newer weaker observations until fresh catalog proof`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val conflict = workSource("catalog-review").copy(
            workVerification = ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT,
        )
        portfolio.observe(conflict) shouldBe true
        for (state in listOf(
            ProviderWorkVerification.AUTHOR_CORROBORATED,
            ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
            ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED,
        )) {
            portfolio.observe(conflict.copy(workVerification = state, observedAt = 200L)) shouldBe true
            portfolio.get(conflict.ref) shouldBe conflict
        }
        val reviewed = conflict.copy(
            workVerification = ProviderWorkVerification.CATALOG_CORROBORATED,
            observedAt = 201L,
        )
        portfolio.observe(reviewed) shouldBe true
        portfolio.get(conflict.ref) shouldBe reviewed
    }

    @Test
    fun `catalog proof persists with exact association and is removed by a conflict`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("catalog-proof").copy(
            workVerification = ProviderWorkVerification.CATALOG_CORROBORATED,
            catalogIdentityFingerprint = "catalog-work-v1:" + "a".repeat(64),
        )
        portfolio.observe(source) shouldBe true
        ProviderWorkSourceAssociationRepositoryImpl(database).get(source.ref) shouldBe source
        val conflict = source.copy(
            workVerification = ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT,
            observedAt = source.observedAt + 1,
            catalogIdentityFingerprint = null,
        )
        portfolio.observe(conflict) shouldBe true
        portfolio.get(source.ref) shouldBe conflict
        portfolio.observe(source) shouldBe true
        portfolio.get(source.ref) shouldBe conflict
    }

    @Test
    fun `creator conflict survives weak refresh until fresh creator evidence`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val source = workSource("creator-review")
        val conflict = source.copy(workVerification = ProviderWorkVerification.AUTHOR_CONFLICT)
        portfolio.observe(source) shouldBe true
        portfolio.observe(conflict) shouldBe true
        portfolio.observe(source) shouldBe true
        portfolio.get(source.ref) shouldBe conflict
        for (state in listOf(
            ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
            ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED,
            ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
            ProviderWorkVerification.CATALOG_CORROBORATED,
        )) {
            portfolio.observe(conflict.copy(workVerification = state, observedAt = 200L)) shouldBe true
            portfolio.get(source.ref) shouldBe conflict
        }
        val reviewed = source.copy(observedAt = 201L)
        portfolio.observe(reviewed) shouldBe true
        portfolio.get(source.ref) shouldBe reviewed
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
    fun `chapter release preference requires exact saved work and mapped chapter evidence`() = runBlocking<Unit> {
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:123")
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val selections = MangaAllSourceSelectionRepositoryImpl(database)
        portfolio.observe(
            ProviderWorkSourceAssociation(
                canonicalTitleId = "title",
                ref = ref,
                workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                observedAt = 10,
            ),
        ) shouldBe true
        driver.execute(
            null,
            """
            INSERT INTO tsuzuki_canonical_chapters
            (id, canonical_title_id, display_number, type, base_number, confidence, created_at, updated_at)
            VALUES ('chapter-1', 'title', '1', 'REGULAR', 1, 1.0, 1, 1)
            """.trimIndent(),
            0,
        ).await()
        val release = ProviderChapterReadingOption(
            canonicalChapterId = "chapter-1",
            bindingId = "work-source",
            providerId = ref.providerId,
            facetId = ref.facetId,
            externalWorkId = ref.externalWorkId,
            providerChapterId = "mangadot:chapters:1",
        )
        selections.selectRelease("title", release, 20) shouldBe false
        selections.select(MangaAllSourceSelection("title", ref, 20)) shouldBe true
        selections.selectRelease("title", release, 21) shouldBe false
        driver.execute(
            null,
            """
            INSERT INTO tsuzuki_chapter_evidence
            (id, canonical_title_id, producer_kind, producer_id, external_chapter_key, raw_label,
            raw_number, observed_at, confidence, authority_class, mapped_canonical_chapter_id, raw_metadata)
            VALUES ('evidence-1', 'title', 'PROVIDER', '${ref.evidenceProducerId()}',
            'mangadot:chapters:1', 'Chapter 1', 1, 1, 1.0, 'PROVIDER_PROVISIONAL', 'chapter-1', X'')
            """.trimIndent(),
            0,
        ).await()
        selections.selectRelease("title", release, 22) shouldBe true
        val restored = MangaAllSourceSelectionRepositoryImpl(database)
        restored.getRelease("title", "chapter-1", ref) shouldBe release.providerChapterId
        restored.getRelease("other-title", "chapter-1", ref) shouldBe null
        restored.selectRelease("other-title", release, 23) shouldBe false
        restored.getRelease("title", "chapter-1", ref.copy(facetId = "pt-br")) shouldBe null
        restored.getRelease("title", "chapter-1", ref.copy(externalWorkId = "mangadot:999")) shouldBe null
        restored.selectRelease("title", release.copy(providerChapterId = "mangadot:uploads:999"), 24) shouldBe false
        restored.getRelease("title", "chapter-1", ref) shouldBe release.providerChapterId
    }

    @Test
    fun `same MangaDex HID and canonical chapter keep separate language release preferences`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val selections = MangaAllSourceSelectionRepositoryImpl(database)
        val en = ProviderBindingRef(
            ProviderId("app.tsuzuki.mangaall"),
            "en",
            "mangadex:12345678-1234-1234-1234-123456789abc",
        )
        val pt = en.copy(facetId = "pt-br")
        driver.execute(
            null,
            """
            INSERT INTO tsuzuki_canonical_chapters
            (id, canonical_title_id, display_number, type, base_number, confidence, created_at, updated_at)
            VALUES ('chapter-1', 'title', '1', 'REGULAR', 1, 1.0, 1, 1)
            """.trimIndent(),
            0,
        ).await()
        for (ref in listOf(en, pt)) {
            portfolio.observe(
                ProviderWorkSourceAssociation(
                    canonicalTitleId = "title",
                    ref = ref,
                    workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                    editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                    observedAt = 10L,
                ),
            ) shouldBe true
        }
        val english = "mangadex:12345678-1234-1234-1234-123456789001"
        val portuguese = "mangadex:12345678-1234-1234-1234-123456789002"
        val alternate = "mangadex:12345678-1234-1234-1234-123456789003"
        val releases = listOf(en to english, pt to portuguese, pt to alternate)
        for ((ref, release) in releases) {
            driver.execute(
                null,
                """
                INSERT INTO tsuzuki_chapter_evidence
                (id, canonical_title_id, producer_kind, producer_id, external_chapter_key, raw_label,
                raw_number, observed_at, confidence, authority_class, mapped_canonical_chapter_id, raw_metadata)
                VALUES ('$release', 'title', 'PROVIDER', '${ref.evidenceProducerId()}',
                '$release', 'Chapter 1', 1, 1, 1.0, 'PROVIDER_PROVISIONAL', 'chapter-1', X'')
                """.trimIndent(),
                0,
            ).await()
        }
        val choices = releases.map { (ref, release) ->
            ProviderChapterReadingOption(
                canonicalChapterId = "chapter-1",
                bindingId = "work-source",
                providerId = ref.providerId,
                facetId = ref.facetId,
                externalWorkId = ref.externalWorkId,
                providerChapterId = release,
            )
        }
        selections.select(MangaAllSourceSelection("title", en, 20L)) shouldBe true
        selections.select(MangaAllSourceSelection("title", pt, 21L)) shouldBe true
        selections.selectRelease("title", choices[0], 22L) shouldBe true
        selections.selectRelease("title", choices[1], 23L) shouldBe true
        selections.selectRelease("title", choices[0].copy(facetId = "pt-br"), 24L) shouldBe false
        val restored = MangaAllSourceSelectionRepositoryImpl(database)
        restored.getRelease("title", "chapter-1", en) shouldBe english
        restored.getRelease("title", "chapter-1", pt) shouldBe portuguese
        restored.getRelease("title", "chapter-1", pt.copy(facetId = "pt")) shouldBe null
        restored.getRelease("title", "chapter-1", pt.copy(facetId = "es")) shouldBe null
        restored.selectRelease("title", choices[2], 25L) shouldBe true
        restored.getRelease("title", "chapter-1", en) shouldBe english
        restored.getRelease("title", "chapter-1", pt) shouldBe alternate
    }

    @Test
    fun `catalog source preference cannot reuse an old work proof`() = runBlocking<Unit> {
        val portfolio = ProviderWorkSourceAssociationRepositoryImpl(database)
        val selections = MangaAllSourceSelectionRepositoryImpl(database)
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:123")
        val proof = "catalog-work-v1:" + "a".repeat(64)
        val source = ProviderWorkSourceAssociation(
            canonicalTitleId = "title",
            ref = ref,
            workVerification = ProviderWorkVerification.CATALOG_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 10,
            catalogIdentityFingerprint = proof,
        )
        portfolio.observe(source) shouldBe true
        selections.select(MangaAllSourceSelection("title", ref, 20)) shouldBe false
        val choice = MangaAllSourceSelection("title", ref, 20, proof)
        selections.select(choice) shouldBe true
        MangaAllSourceSelectionRepositoryImpl(database).get("title", "en") shouldBe choice
        driver.execute(
            null,
            """
            INSERT INTO tsuzuki_canonical_chapters
            (id, canonical_title_id, display_number, type, base_number, confidence, created_at, updated_at)
            VALUES ('chapter-1', 'title', '1', 'REGULAR', 1, 1.0, 1, 1)
            """.trimIndent(),
            0,
        ).await()
        suspend fun observeChapter(fingerprint: String?) {
            database.tsuzuki_chapter_evidenceQueries.upsertTsuzukiChapterEvidence(
                id = "evidence-1",
                canonicalTitleId = "title",
                producerKind = "PROVIDER",
                producerId = ref.evidenceProducerId(),
                externalChapterKey = "mangadot:chapters:1",
                rawLabel = "Chapter 1",
                rawNumber = 1.0,
                volume = null,
                title = null,
                observedAt = 21,
                confidence = 1.0,
                authorityClass = "PROVIDER_PROVISIONAL",
                mappedCanonicalChapterId = "chapter-1",
                rawMetadata = ProviderEvidenceMetadataCodec.encode(
                    ProviderEvidenceMetadata(language = "en", catalogWorkFingerprint = fingerprint),
                ),
            )
        }
        val release = ProviderChapterReadingOption(
            canonicalChapterId = "chapter-1",
            bindingId = "catalog-work",
            providerId = ref.providerId,
            facetId = ref.facetId,
            externalWorkId = ref.externalWorkId,
            providerChapterId = "mangadot:chapters:1",
            catalogWorkFingerprint = proof,
        )
        observeChapter(null)
        selections.selectRelease("title", release, 22) shouldBe false
        observeChapter(proof)
        selections.selectRelease("title", release, 23) shouldBe true
        val restored = MangaAllSourceSelectionRepositoryImpl(database)
        restored.getRelease("title", "chapter-1", ref) shouldBe release.providerChapterId
        val changed = "catalog-work-v1:" + "b".repeat(64)
        portfolio.observe(source.copy(observedAt = 30, catalogIdentityFingerprint = changed)) shouldBe true
        // The old preference remains history, but cannot be used as a fresh selection.
        val fresh = choice.copy(selectedAt = 40, catalogIdentityFingerprint = changed)
        selections.select(fresh) shouldBe true
        selections.select(choice.copy(selectedAt = 50)) shouldBe false
        selections.get("title", "en") shouldBe fresh
        restored.getRelease("title", "chapter-1", ref) shouldBe null
        restored.selectRelease("title", release, 51) shouldBe false
        val freshRelease = release.copy(catalogWorkFingerprint = changed)
        restored.selectRelease("title", freshRelease, 52) shouldBe false
        observeChapter(changed)
        restored.selectRelease("title", freshRelease, 53) shouldBe true
        restored.getRelease("title", "chapter-1", ref) shouldBe freshRelease.providerChapterId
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
