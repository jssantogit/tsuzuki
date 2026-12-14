package tachiyomi.data.tsuzuki.integration

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import java.nio.file.Files

class CanonicalMetadataSnapshotRepositoryImplTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var repository: CanonicalMetadataSnapshotRepositoryImpl
    private var originalNativeLibraryPath: String? = null
    private var nativeLibraryDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking<Unit> {
        originalNativeLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeLibraryDirectory = Files.createTempDirectory("tsuzuki-metadata-snapshot")
        val nativeLibrary = nativeLibraryDirectory!!.resolve("libsqlitejdbc.so")
        CanonicalMetadataSnapshotRepositoryImplTest::class.java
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
            displayTitle = "Title",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        repository = CanonicalMetadataSnapshotRepositoryImpl(database)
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
    fun `local snapshot emits factual year after details writes with unchanged title ids`() = runBlocking<Unit> {
        val initial = CompletableDeferred<Unit>()
        val updated = CompletableDeferred<CanonicalMetadataSnapshot>()
        val job = launch {
            repository.observeMany(listOf("title")).collect { snapshots ->
                if (snapshots.isEmpty()) initial.complete(Unit)
                snapshots["title"]?.let { updated.complete(it) }
            }
        }
        try {
            withTimeout(5_000L) { initial.await() }
            val snapshot = CanonicalMetadataSnapshot(
                canonicalTitleId = "title",
                configurationFingerprint = "cfg",
                metadata = ResolvedMetadata(
                    startDate = ProvenancedMetadata("2021-04-01", IntegrationId("mal"), "m1"),
                ),
                refreshedAt = 100L,
            )
            repository.upsertIfNewer(snapshot)
            withTimeout(5_000L) { updated.await() } shouldBe snapshot
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `resolved metadata snapshot round trips every detail-facing field`() = runBlocking<Unit> {
        val rating = ProvenancedMetadata(
            value = ResolvedRating(
                value = 8.7,
                maxValue = 10.0,
                voteCount = 321,
                identityEvidence = RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
            ),
            providerId = IntegrationId("mal"),
            externalId = "m1",
            attribution = "MAL",
        )
        val snapshot = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg-a",
            metadata = ResolvedMetadata(
                title = ProvenancedMetadata("Title", IntegrationId("kitsu"), "k1", "Kitsu"),
                synopsis = ProvenancedMetadata("Synopsis", IntegrationId("kitsu"), "k1", "Kitsu"),
                artworkUrl = ProvenancedMetadata("cover", IntegrationId("kitsu"), "k1", "Kitsu"),
                status = ProvenancedMetadata("COMPLETED", IntegrationId("mal"), "m1", "MAL"),
                format = ProvenancedMetadata("MANGA", IntegrationId("mal"), "m1", "MAL"),
                editorialChapterCount = ProvenancedMetadata(42, IntegrationId("kitsu"), "k1", "Kitsu"),
                rating = ProvenancedMetadata(8.7, IntegrationId("mal"), "m1", "MAL"),
                ratingDetails = rating,
                ratings = listOf(rating),
                tsuzukiRating = TsuzukiRating(
                    value = 8.7,
                    sources = listOf(
                        TsuzukiRatingSource(
                            providerId = "mal",
                            value = 8.7,
                            maxValue = 10.0,
                            voteCount = 321,
                            identityEvidence = RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
                        ),
                    ),
                ),
                authors = ProvenancedMetadata(listOf("Author"), IntegrationId("mal"), "m1", "MAL"),
                artists = ProvenancedMetadata(listOf("Artist"), IntegrationId("mal"), "m1", "MAL"),
                genres = ProvenancedMetadata(listOf("Action"), IntegrationId("kitsu"), "k1", "Kitsu"),
                tags = ProvenancedMetadata(listOf("Tag"), IntegrationId("kitsu"), "k1", "Kitsu"),
                startDate = ProvenancedMetadata("2020", IntegrationId("mal"), "m1", "MAL"),
                endDate = ProvenancedMetadata("2024", IntegrationId("mal"), "m1", "MAL"),
                editorialVolumeCount = ProvenancedMetadata(10, IntegrationId("mal"), "m1", "MAL"),
                externalIds = mapOf(IntegrationId("kitsu") to "k1", IntegrationId("mal") to "m1"),
                publicationOrigins = mapOf(IntegrationId("kitsu") to "JP", IntegrationId("mal") to "JP"),
            ),
            refreshedAt = 1234L,
        )

        repository.upsertIfNewer(snapshot)

        repository.get("title") shouldBe snapshot
    }

    @Test
    fun `version one snapshot is invalidated without deleting its canonical title`() = runBlocking<Unit> {
        database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            payloadJson = """{"schemaVersion":1,"externalIds":{"kitsu":"k1"}}""",
            refreshedAt = 100L,
        )
        repository.get("title") shouldBe null
        database.tsuzuki_metadata_snapshotQueries
            .getTsuzukiMetadataSnapshot("title") { id, _, _, _ -> id }
            .awaitAsOneOrNull() shouldBe null

        val replacement = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            metadata = ResolvedMetadata(
                externalIds = mapOf(IntegrationId("kitsu") to "k1"),
                publicationOrigins = mapOf(IntegrationId("kitsu") to "KR"),
            ),
            refreshedAt = 200L,
        )
        // The foreign key proves the canonical title survived cache invalidation.
        repository.upsertIfNewer(replacement)
        repository.get("title") shouldBe replacement
    }

    @Test
    fun `batch reads invalidate corrupt rows and retain valid snapshots`() = runBlocking<Unit> {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "corrupt-title",
            displayTitle = "Corrupt",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val valid = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg-a",
            metadata = ResolvedMetadata(
                startDate = ProvenancedMetadata("2020-06-12", IntegrationId("mal"), "m1", "MAL"),
            ),
            refreshedAt = 1234L,
        )
        repository.upsertIfNewer(valid)
        database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
            canonicalTitleId = "corrupt-title",
            configurationFingerprint = "cfg-a",
            payloadJson = "{not-valid-json",
            refreshedAt = 1234L,
        )

        val snapshots = repository.getMany(listOf("title", "corrupt-title"))
        val corruptRow = database.tsuzuki_metadata_snapshotQueries
            .getTsuzukiMetadataSnapshot("corrupt-title") { id, fingerprint, payload, refreshedAt ->
                listOf(id, fingerprint, payload, refreshedAt.toString())
            }
            .awaitAsOneOrNull()

        snapshots.keys shouldBe setOf("title")
        snapshots["title"]?.metadata?.startDate?.value shouldBe "2020-06-12"
        corruptRow shouldBe null
    }

    @Test
    fun `mixed provider snapshot persists with field level attribution`() = runBlocking<Unit> {
        val metadata = ResolvedMetadata(
            title = ProvenancedMetadata("Independent title", IntegrationId("mal")),
            tags = ProvenancedMetadata(listOf("Synthetic tag"), IntegrationId("anilist"), "2", "AniList"),
        )
        val snapshot = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            metadata = metadata,
            refreshedAt = 100L,
        )

        repository.upsertIfNewer(snapshot)

        repository.get("title") shouldBe snapshot
        repository.getMany(listOf("title")) shouldBe mapOf("title" to snapshot)
        withTimeout(5_000L) { repository.observeMany(listOf("title")).first() } shouldBe
            mapOf("title" to snapshot)
    }

    @Test
    fun `AniList rating metadata persists with its original source attribution`() = runBlocking<Unit> {
        val snapshot = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            metadata = ResolvedMetadata(
                title = ProvenancedMetadata("AniList title", IntegrationId("anilist"), "2", "AniList"),
                tsuzukiRating = TsuzukiRating(
                    value = 7.0,
                    sources = listOf(TsuzukiRatingSource("anilist", 70.0, 100.0)),
                ),
            ),
            refreshedAt = 200L,
        )

        repository.upsertIfNewer(snapshot)

        repository.get("title") shouldBe snapshot
        repository.getMany(listOf("title"))["title"] shouldBe snapshot
        withTimeout(5_000L) { repository.observeMany(listOf("title")).first() }["title"] shouldBe snapshot
    }

    @Test
    fun legacyAniListSnapshotsRemainReadableAcrossAllRepositoryPaths() = runBlocking<Unit> {
        val metadata = ResolvedMetadata(
            title = ProvenancedMetadata("Legacy AniList title", IntegrationId("anilist"), "2", "AniList"),
        )
        val expected = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            metadata = metadata,
            refreshedAt = 100L,
        )
        suspend fun insertLegacySnapshot(titleId: String) {
            database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
                canonicalTitleId = titleId,
                configurationFingerprint = "cfg",
                payloadJson = CanonicalMetadataSnapshotJsonCodec.encode(metadata),
                refreshedAt = 100L,
            )
        }
        suspend fun hasRows(): Boolean = database.tsuzuki_metadata_snapshotQueries
            .getAllTsuzukiMetadataSnapshots { id, _, _, _ -> id }
            .awaitAsList()
            .isNotEmpty()

        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "other",
            displayTitle = "Other",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )

        insertLegacySnapshot("title")
        insertLegacySnapshot("other")
        val legacyRepository = CanonicalMetadataSnapshotRepositoryImpl(database)
        legacyRepository.get("title") shouldBe expected
        hasRows() shouldBe true

        insertLegacySnapshot("title")
        insertLegacySnapshot("other")
        legacyRepository.getMany(listOf("title")) shouldBe mapOf("title" to expected)
        hasRows() shouldBe true

        insertLegacySnapshot("title")
        insertLegacySnapshot("other")
        legacyRepository.observeMany(listOf("title")).first() shouldBe mapOf("title" to expected)
        hasRows() shouldBe true
    }

    @Test
    fun staleRetentionDeletionCannotRemoveIndependentReplacement() = runBlocking<Unit> {
        val oldPayload = CanonicalMetadataSnapshotJsonCodec.encode(
            ResolvedMetadata(title = ProvenancedMetadata("Legacy", IntegrationId("anilist"))),
        )
        val independent = CanonicalMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            metadata = ResolvedMetadata(title = ProvenancedMetadata("Independent", IntegrationId("mal"))),
            refreshedAt = 100L,
        )
        database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            payloadJson = oldPayload,
            refreshedAt = 100L,
        )
        val newPayload = CanonicalMetadataSnapshotJsonCodec.encode(independent.metadata)
        database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            payloadJson = newPayload,
            refreshedAt = 100L,
        )

        database.tsuzuki_metadata_snapshotQueries.deleteTsuzukiMetadataSnapshotIfUnchanged(
            canonicalTitleId = "title",
            configurationFingerprint = "cfg",
            payloadJson = oldPayload,
            refreshedAt = 100L,
        )

        repository.get("title") shouldBe independent
    }

    @Test
    fun `identity guarded snapshot refuses obsolete writes and replaces newer stale cache`() = runBlocking {
        val kitsu = ExternalIdentity("title", "kitsu", "k1", true, 1L)
        val mal = ExternalIdentity("title", "mal", "m1", true, 2L)
        suspend fun insert(identity: ExternalIdentity) {
            database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
                canonicalTitleId = identity.canonicalTitleId,
                provider = identity.provider,
                externalId = identity.externalId,
                verified = identity.verified,
                createdAt = identity.createdAt,
            )
        }
        insert(kitsu)
        val old = CanonicalMetadataSnapshot(
            "title",
            "cfg",
            ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
            200L,
        )
        repository.upsertIfIdentitiesCurrent(old, listOf(kitsu)) shouldBe old
        insert(mal)
        val obsolete = old.copy(refreshedAt = 300L)
        repository.upsertIfIdentitiesCurrent(obsolete, listOf(kitsu)) shouldBe null
        repository.get("title") shouldBe old

        val current = old.copy(
            metadata = ResolvedMetadata(
                externalIds = mapOf(IntegrationId("kitsu") to "k1", IntegrationId("mal") to "m1"),
            ),
            refreshedAt = 100L,
        )
        repository.upsertIfIdentitiesCurrent(current, listOf(kitsu, mal)) shouldBe current
        repository.upsertIfIdentitiesCurrent(obsolete, listOf(kitsu, mal)) shouldBe null
        repository.get("title") shouldBe current
    }

    @Test
    fun `ambiguous identity set cannot reuse a newer snapshot with the same lossy map`() = runBlocking<Unit> {
        val kitsu = ExternalIdentity("title", "kitsu", "k1", true, 1L)
        val mal1 = ExternalIdentity("title", "mal", "m1", true, 2L)
        val mal2 = ExternalIdentity("title", "mal", "m2", true, 3L)
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "kitsu",
            "k1",
            true,
            1L,
        )
        val old = CanonicalMetadataSnapshot(
            "title",
            "cfg",
            ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
            200L,
        )
        repository.upsertIfIdentitiesCurrent(old, listOf(kitsu)) shouldBe old
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "m1",
            true,
            2L,
        )
        database.tsuzuki_external_identitiesQueries.insertTsuzukiExternalIdentity(
            "title",
            "mal",
            "m2",
            true,
            3L,
        )
        val current = old.copy(refreshedAt = 100L)
        repository.upsertIfIdentitiesCurrent(current, listOf(kitsu, mal1, mal2)) shouldBe current
        repository.get("title") shouldBe current
    }

    private fun nativeLibraryArchitecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported test host architecture: ${System.getProperty("os.arch").orEmpty()}")
    }
}
