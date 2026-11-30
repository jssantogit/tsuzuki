package tachiyomi.data.tsuzuki

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
import tachiyomi.domain.tsuzuki.chapter.interactor.ChapterMutationGate
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.identity.v2.CaptureBoundSupplementalReview
import tachiyomi.domain.tsuzuki.identity.v2.EditionEvidence
import tachiyomi.domain.tsuzuki.identity.v2.EditionVariant
import tachiyomi.domain.tsuzuki.identity.v2.EditorialSection
import tachiyomi.domain.tsuzuki.identity.v2.EvaluateCatalogReplay
import tachiyomi.domain.tsuzuki.identity.v2.EvidenceEntity
import tachiyomi.domain.tsuzuki.identity.v2.EvidenceRef
import tachiyomi.domain.tsuzuki.identity.v2.ObservationState
import tachiyomi.domain.tsuzuki.identity.v2.ReviewedSectionRelease
import tachiyomi.domain.tsuzuki.identity.v2.SourceInventoryStop
import tachiyomi.domain.tsuzuki.identity.v2.SupplementalMaterializationAuthority
import tachiyomi.domain.tsuzuki.identity.v2.SupplementalSectionReviewScope
import tachiyomi.domain.tsuzuki.identity.v2.UnboundSourceInventory
import tachiyomi.domain.tsuzuki.identity.v2.UnboundSourceRelease
import java.nio.file.Files

/** Candidate ledger only, with no actual publisher identity or Reader permission. */
class SupplementalCandidateSqlDelightTest {
    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var temp: java.nio.file.Path
    private var oldNativePath: String? = null

    @BeforeEach
    fun setUp(): Unit = runBlocking<Unit> {
        oldNativePath = System.getProperty("org.sqlite.lib.path")
        temp = Files.createTempDirectory("tsuzuki-supplemental-candidate")
        val arch = when (System.getProperty("os.arch")) {
            "amd64", "x86_64" -> "x86_64"
            "aarch64" -> "aarch64"
            else -> error("Unsupported SQLite test architecture")
        }
        val native = temp.resolve("libsqlitejdbc.so")
        SupplementalCandidateSqlDelightTest::class.java
            .getResourceAsStream("/org/sqlite/native/Linux/$arch/libsqlitejdbc.so")!!
            .use { Files.copy(it, native) }
        native.toFile().setExecutable(true)
        System.setProperty("org.sqlite.lib.path", temp.toString())
        open(create = true)
        database.tsuzuki_titlesQueries.insertTsuzukiTitle("title", "Synthetic", "SOURCE_ONLY", 1L, 1L)
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "synthetic",
            "work",
            true,
            1L,
        )
        observeSource("AUTHOR_CORROBORATED", 2L)
    }

    private suspend fun observeSource(verification: String, observedAt: Long) {
        database.tsuzuki_provider_work_sourcesQueries.observeTsuzukiProviderWorkSource(
            canonicalTitleId = "title",
            providerId = "source",
            facetId = "en",
            externalWorkId = "hid",
            workVerification = verification,
            editionQualification = "UNRESOLVED",
            observedAt = observedAt,
            catalogIdentityFingerprint = null,
        )
    }

    private suspend fun open(create: Boolean) {
        driver = JdbcSqliteDriver("jdbc:sqlite:" + temp.resolve("candidate.sqlite"))
        driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
        if (create) Database.Schema.create(driver).await()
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
    }

    @AfterEach
    fun tearDown() {
        if (::driver.isInitialized) driver.close()
        if (oldNativePath == null) {
            System.clearProperty("org.sqlite.lib.path")
        } else {
            System.setProperty("org.sqlite.lib.path", oldNativePath)
        }
        if (::temp.isInitialized) temp.toFile().deleteRecursively()
    }

    private suspend fun insertSection(key: String, section: String, ordinal: Long) {
        database.tsuzuki_supplemental_candidatesQueries.insertSupplementalSectionCandidate(
            key, "title", "synthetic", "work", "synthetic", "edition", section, 17L, ordinal,
        )
    }

    private suspend fun insertRelease(key: String, language: String = "en") {
        database.tsuzuki_supplemental_candidatesQueries.insertSupplementalReleaseCandidate(
            "source", "hid", language, "release", key, "a".repeat(64), 66L, "plus", 4L,
        )
    }

    @Test
    fun `candidate round trip survives full database reopen without creating a chapter`(): Unit = runBlocking<Unit> {
        database.transaction {
            insertSection("section", "final", 4L)
            insertRelease("section")
            insertRelease("section", "pt-br")
        }
        driver.close()
        open(create = false)
        val queries = database.tsuzuki_supplemental_candidatesQueries
        queries.getSupplementalSectionCandidate("section").awaitAsOne().section_id shouldBe "final"
        val rows = queries.getSupplementalReleaseCandidatesBySection("section").awaitAsList()
        rows.map { it.language } shouldBe listOf("en", "pt-br")
        rows.all { it.capture_sha256 == "a".repeat(64) } shouldBe true
        database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `conflicting release aborts entire candidate transaction`(): Unit = runBlocking<Unit> {
        database.transaction {
            insertSection("section", "final", 4L)
            insertRelease("section")
        }
        val result = runCatching {
            database.transaction {
                insertSection("other", "other", 3L)
                insertRelease("other")
            }
        }
        result.isFailure shouldBe true
        val queries = database.tsuzuki_supplemental_candidatesQueries
        queries.getSupplementalSectionCandidate("other").awaitAsList() shouldBe emptyList()
        queries.getSupplementalReleaseCandidate("source", "hid", "en", "release")
            .awaitAsOne().section_key shouldBe "section"
    }

    @Serializable
    private data class Capture(val inventories: List<UnboundSourceInventory>)

    private fun fixture(): Pair<ByteArray, CaptureBoundSupplementalReview> {
        val work = EvidenceRef("synthetic", EvidenceEntity.WORK, "work")
        val edition = EditionEvidence(
            EvidenceRef("synthetic", EvidenceEntity.EDITION, "edition"),
            work,
            ObservationState.COMPLETE,
            EditionVariant.BASE,
        )
        val release = UnboundSourceRelease(
            "release",
            "Ch. 66 - Supplement Chapter 4",
            17,
            "Supplement Chapter 4",
            "en",
        )
        val inventory = UnboundSourceInventory(
            "source",
            "en",
            "hid",
            1,
            1,
            SourceInventoryStop.TERMINAL,
            listOf(release),
        )
        val row = ReviewedSectionRelease(
            "hid",
            "release",
            66,
            "supplement",
            4,
            EditorialSection(work, edition.ref, "final", 17, 4),
        )
        val bytes = Json.encodeToString(Capture.serializer(), Capture(listOf(inventory))).encodeToByteArray()
        val review = CaptureBoundSupplementalReview(
            EvaluateCatalogReplay.sha256(bytes),
            SupplementalSectionReviewScope(inventory, edition, listOf(row)),
        )
        return bytes to review
    }

    @Test
    fun `repository derives key and replays exact candidate after reopen`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        val key = repository.stage("title", bytes, review).single()
        driver.close()
        open(create = false)
        val restored = SupplementalCandidateRepository(database)
        restored.stage("title", bytes, review) shouldBe listOf(key)
        restored.releaseIds(key) shouldBe listOf("release")
        database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `repository rejects tampering and conflicting section without remapping`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        runCatching { repository.stage("title", bytes + byteArrayOf(10), review) }.isFailure shouldBe true
        val key = repository.stage("title", bytes, review).single()
        val original = review.scope.reviews.single()
        val changed = original.copy(section = original.section.copy(sectionId = "other", ordinal = 3))
        val conflict = review.copy(scope = review.scope.copy(reviews = listOf(changed)))
        runCatching { repository.stage("title", bytes, conflict) }.isFailure shouldBe true
        repository.releaseIds(key) shouldBe listOf("release")
        database.tsuzuki_supplemental_candidatesQueries.getSupplementalReleaseCandidate(
            "source",
            "hid",
            "en",
            "release",
        ).awaitAsOne().section_key shouldBe key
    }

    @Test
    fun `verified work identity cannot be borrowed by another canonical title`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        database.tsuzuki_titlesQueries.insertTsuzukiTitle("other", "Other", "SOURCE_ONLY", 1L, 1L)
        val repository = SupplementalCandidateRepository(database)
        runCatching { repository.stage("other", bytes, review) }.isFailure shouldBe true
        repository.stage("title", bytes, review).size shouldBe 1
    }

    @Test
    fun `new source conflict blocks candidate replay without deleting the ledger`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        val key = repository.stage("title", bytes, review).single()
        observeSource("AUTHOR_CONFLICT", 3L)
        runCatching { repository.stage("title", bytes, review) }.isFailure shouldBe true
        repository.releaseIds(key) shouldBe listOf("release")
        database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `persisted preview requires ledger and fresh authority after reopen`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        repository.previewPersisted("title", bytes, review) { review } shouldBe emptyList()
        val key = repository.stage("title", bytes, review).single()
        driver.close()
        open(create = false)
        val restored = SupplementalCandidateRepository(database)
        restored.previewPersisted("title", bytes, review) { null } shouldBe emptyList()
        val unit = restored.previewPersisted("title", bytes, review) { review }.single()
        unit.identity.localKey shouldBe key
        unit.releaseId shouldBe "release"
        database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
            .awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `persisted preview rejects authority withdrawn during ledger validation`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        repository.stage("title", bytes, review)
        var calls = 0
        repository.previewPersisted("title", bytes, review) {
            review.takeIf { calls++ < 2 }
        } shouldBe emptyList()
    }

    @Test
    fun `persisted preview rejects newer work conflict even with synthetic host approval`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        repository.stage("title", bytes, review)
        observeSource("AUTHOR_CONFLICT", 3L)
        runCatching {
            repository.previewPersisted("title", bytes, review) { review }
        }.isFailure shouldBe true
    }

    @Test
    fun `receipt commit survives reopen and exact replay without creating canonical chapters`(): Unit =
        runBlocking<Unit> {
            val (bytes, review) = fixture()
            val repository = SupplementalCandidateRepository(database)
            repository.stage("title", bytes, review)
            val authority = SupplementalMaterializationAuthority { review }
            val gate = ChapterMutationGate()
            val units = repository.commitEditorialReceipts("title", bytes, review, authority, gate)
            units.size shouldBe 1
            driver.close()
            open(create = false)
            val restored = SupplementalCandidateRepository(database)
            restored.commitEditorialReceipts("title", bytes, review, authority, gate) shouldBe units
            val row = database.tsuzuki_supplemental_materialized_releasesQueries
                .getMaterializedSupplementalRelease("source", "hid", "en", "release").awaitAsOne()
            row.section_key shouldBe units.single().identity.localKey
            database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
                .awaitAsList() shouldBe emptyList()
        }

    @Test
    fun `withdrawn approval after insert rolls back receipt`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        repository.stage("title", bytes, review)
        var calls = 0
        val authority = SupplementalMaterializationAuthority { review.takeIf { calls++ < 3 } }
        repository.commitEditorialReceipts("title", bytes, review, authority, ChapterMutationGate()) shouldBe
            emptyList()
        database.tsuzuki_supplemental_materialized_releasesQueries
            .getMaterializedSupplementalRelease("source", "hid", "en", "release").awaitAsList() shouldBe emptyList()
        calls shouldBe 4
    }

    @Test
    fun `no Host approval means no receipt despite staged candidates`(): Unit = runBlocking<Unit> {
        val (bytes, review) = fixture()
        val repository = SupplementalCandidateRepository(database)
        repository.stage("title", bytes, review)
        val denied = SupplementalMaterializationAuthority { null }
        repository.commitEditorialReceipts("title", bytes, review, denied, ChapterMutationGate()) shouldBe emptyList()
        database.tsuzuki_supplemental_materialized_releasesQueries
            .getMaterializedSupplementalRelease("source", "hid", "en", "release").awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `editorial chapter projection is lossless after reopen and rejects unstored receipts`(): Unit =
        runBlocking<Unit> {
            val (bytes, review) = fixture()
            val repository = SupplementalCandidateRepository(database)
            val authority = SupplementalMaterializationAuthority { review }
            repository.stage("title", bytes, review)
            repository.readEditorialChapterProjection("title", bytes, review, authority) shouldBe emptyList()
            repository.commitEditorialReceipts("title", bytes, review, authority, ChapterMutationGate())
            val before = repository.readEditorialChapterProjection("title", bytes, review, authority).single()
            before.type shouldBe CanonicalChapterType.SUPPLEMENTAL
            before.supplementalIdentity?.section shouldBe review.scope.reviews.single().section
            before.baseNumber shouldBe null
            driver.close()
            open(create = false)
            val restored = SupplementalCandidateRepository(database)
            restored.readEditorialChapterProjection("title", bytes, review, authority) shouldBe listOf(before)
            restored.readEditorialChapterProjection("title", bytes, review) { null } shouldBe emptyList()
            runCatching { CanonicalChapterRepositoryImpl(database).upsert(before) }.isFailure shouldBe true
            database.tsuzuki_canonical_chaptersQueries.getTsuzukiCanonicalChaptersByTitle("title")
                .awaitAsList() shouldBe emptyList()
        }
}
