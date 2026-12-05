package eu.kanade.tachiyomi.data.backup.restore

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.data.backup.create.CanonicalCoreBackupExporter
import eu.kanade.tachiyomi.data.backup.models.BackupCanonicalCore
import eu.kanade.tachiyomi.data.backup.models.BackupCanonicalSection
import eu.kanade.tachiyomi.data.backup.models.BackupCoreChapter
import eu.kanade.tachiyomi.data.backup.models.BackupCoreChapterEvidence
import eu.kanade.tachiyomi.data.backup.models.BackupCoreChapterOverride
import eu.kanade.tachiyomi.data.backup.models.BackupCoreChapterUpdateState
import eu.kanade.tachiyomi.data.backup.models.BackupCoreCollection
import eu.kanade.tachiyomi.data.backup.models.BackupCoreContentBinding
import eu.kanade.tachiyomi.data.backup.models.BackupCoreContentPreference
import eu.kanade.tachiyomi.data.backup.models.BackupCoreContinueReadingState
import eu.kanade.tachiyomi.data.backup.models.BackupCoreEditorialChapterBinding
import eu.kanade.tachiyomi.data.backup.models.BackupCoreFolder
import eu.kanade.tachiyomi.data.backup.models.BackupCoreHistory
import eu.kanade.tachiyomi.data.backup.models.BackupCoreIntegrationSetting
import eu.kanade.tachiyomi.data.backup.models.BackupCoreLibraryCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCoreLibraryEntry
import eu.kanade.tachiyomi.data.backup.models.BackupCoreList
import eu.kanade.tachiyomi.data.backup.models.BackupCoreProgress
import eu.kanade.tachiyomi.data.backup.models.BackupCoreProviderBinding
import eu.kanade.tachiyomi.data.backup.models.BackupCoreReaderPreference
import eu.kanade.tachiyomi.data.backup.models.BackupCoreSourceMapping
import eu.kanade.tachiyomi.data.backup.models.BackupCoreSourcePreference
import eu.kanade.tachiyomi.data.backup.models.BackupCoreTitle
import eu.kanade.tachiyomi.data.backup.models.BackupCoreTitleArtwork
import eu.kanade.tachiyomi.data.backup.models.BackupCoreTitleFormat
import eu.kanade.tachiyomi.data.backup.models.BackupCoreTitleName
import eu.kanade.tachiyomi.data.backup.models.BackupCoreVariant
import eu.kanade.tachiyomi.data.backup.models.PortableMihonBindingCodec
import eu.kanade.tachiyomi.data.tsuzuki.addon.MihonContentBindingPayload
import eu.kanade.tachiyomi.data.tsuzuki.addon.MihonContentBindingPayloadCodec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import tachiyomi.data.tsuzuki.CanonicalChapterRepositoryImpl
import tachiyomi.data.tsuzuki.CanonicalLibraryRepositoryImpl
import tachiyomi.data.tsuzuki.CanonicalReadingRepositoryImpl
import tachiyomi.data.tsuzuki.CanonicalTitleRepositoryImpl
import tachiyomi.data.tsuzuki.SourceTitleMappingRepositoryImpl
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadata
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadataCodec
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterIdentity
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.sync.service.CanonicalTitleSyncSource
import java.nio.file.Files

class CanonicalCoreBackupImporterTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: Database
    private lateinit var importer: CanonicalCoreBackupImporter
    private var previousLibraryPath: String? = null
    private var nativeDirectory: java.nio.file.Path? = null

    @BeforeEach
    fun setUp() = runBlocking {
        previousLibraryPath = System.getProperty("org.sqlite.lib.path")
        nativeDirectory = Files.createTempDirectory("tsuzuki-backup-sqlite")
        val library = nativeDirectory!!.resolve("libsqlitejdbc.so")
        CanonicalCoreBackupImporterTest::class.java
            .getResourceAsStream("/org/sqlite/native/Linux/${architecture()}/libsqlitejdbc.so")!!
            .use { Files.copy(it, library) }
        library.toFile().setExecutable(true)
        System.setProperty("org.sqlite.lib.path", nativeDirectory.toString())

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
        importer = CanonicalCoreBackupImporter(database, Json)
    }

    @AfterEach
    fun tearDown() {
        if (::driver.isInitialized) driver.close()
        if (previousLibraryPath == null) {
            System.clearProperty("org.sqlite.lib.path")
        } else {
            System.setProperty("org.sqlite.lib.path", previousLibraryPath)
        }
        nativeDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun `exact decimal chapter restores scale and numerator without a legacy downgrade`() = runBlocking {
        val source = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
        val exact = source.copy(
            chapters = source.chapters.map {
                it.copy(
                    displayNumber = "12.05",
                    baseNumber = 12,
                    part = 5,
                    numberingKind = "DECIMAL",
                    decimalNumerator = 5,
                    decimalScale = 2,
                )
            },
        )
        importer.restoreCore(coreSection(exact))
        val chapter = database.tsuzuki_canonical_chaptersQueries
            .getTsuzukiCanonicalChaptersByTitle("title-1").awaitAsList().single()
        chapter.numbering_kind shouldBe "DECIMAL"
        chapter.decimal_numerator shouldBe 5L
        chapter.decimal_scale shouldBe 2L
    }

    @Test
    fun `clean restore keeps exact chapter history and remains idempotent after a local edit`(): Unit = runBlocking {
        val section = section()
        importer.restoreCore(section)

        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().size shouldBe 1
        database.tsuzuki_chapter_historyQueries
            .getTsuzukiChapterHistory("chapter-1").awaitAsOne().time_read shouldBe 55L
        database.tsuzuki_chapter_progressQueries
            .getTsuzukiChapterProgress("chapter-1").awaitAsOne().last_page_read shouldBe 7L

        // A second restore must NOT reset reading done since the first restore.
        database.tsuzuki_chapter_progressQueries.upsertTsuzukiChapterProgress(
            canonicalChapterId = "chapter-1",
            read = true,
            lastPageRead = 19L,
            lastVariantId = "variant-1",
            updatedAt = 300L,
        )
        importer.restoreCore(section)

        database.tsuzuki_chapter_progressQueries
            .getTsuzukiChapterProgress("chapter-1").awaitAsOne().last_page_read shouldBe 19L
        database.tsuzuki_chapter_historyQueries
            .getTsuzukiChapterHistory("chapter-1").awaitAsOne().time_read shouldBe 55L
        database.tsuzuki_backup_restore_receiptsQueries
            .getTsuzukiBackupRestoreReceipt(section.sha256).awaitAsOne().snapshot_hash shouldBe section.sha256
    }

    @Test
    fun `edition ownership is restored transactionally and is included in the next core export`(): Unit =
        runBlocking {
            val original = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
            val chapter = original.chapters.single().copy(confirmation = "CONFIRMED")
            val link = BackupCoreEditorialChapterBinding(
                canonicalChapterId = chapter.id,
                canonicalTitleId = "title-1",
                producerId = "editorial-test",
                externalWorkId = "work-1",
                editionKey = "edition-ja",
                scopeLanguage = "ja",
                sourceRecordId = "chapter-1",
                upstreamSourceId = "publisher-feed",
                identityKey = CanonicalChapterIdentity(CanonicalChapterType.REGULAR, 1).sortKey,
                volumeKey = 0L,
                observedAt = 42L,
            )
            importer.restoreCore(
                coreSection(original.copy(chapters = listOf(chapter), editorialChapterBindings = listOf(link))),
            )
            database.tsuzuki_editorial_chapter_bindingsQueries.getTsuzukiEditorialBindingsByTitle("title-1")
                .awaitAsList().single().edition_key shouldBe "edition-ja"
            // Restoring lineage must NOT silently restore permission to claim
            // more chapters from that publisher on a different installation.
            database.tsuzuki_editorial_edition_consentsQueries
                .countTsuzukiEditorialEditionConsentsForTitle("title-1")
                .awaitAsOne() shouldBe 0L
            database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
                integrationId = "editorial-test",
                enabled = true,
                configJson = """{"chapter_inventory":true}""",
                updatedAt = 99L,
            )
            database.tsuzuki_editorial_edition_consentsQueries.upsertTsuzukiEditorialEditionConsent(
                canonicalTitleId = "title-1",
                producerId = "editorial-test",
                externalWorkId = "work-1",
                editionKey = "edition-ja",
                scopeLanguage = "ja",
                grantedAt = 123456789L,
                integrationSettingsRevision = 99L,
            )
            database.tsuzuki_editorial_edition_consentsQueries
                .countTsuzukiEditorialEditionConsentsForTitle("title-1")
                .awaitAsOne() shouldBe 1L
            val titles = CanonicalTitleRepositoryImpl(database)
            val exporter = CanonicalCoreBackupExporter(
                titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
                titleRepository = titles,
                libraryRepository = CanonicalLibraryRepositoryImpl(database),
                chapterRepository = CanonicalChapterRepositoryImpl(database),
                sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
                readingRepository = CanonicalReadingRepositoryImpl(database),
                database = database,
                json = Json,
            )
            val portableSection = exporter.export()
            portableSection.payloadJson.contains("123456789") shouldBe false
            val exported = Json.decodeFromString(BackupCanonicalCore.serializer(), portableSection.payloadJson)
            exported.editorialChapterBindings shouldBe listOf(link)
        }

    @Test
    fun `canonical export of restored SQLite graph preserves its local-only state`(): Unit = runBlocking {
        importer.restoreCore(section())
        val titleRepo = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titleRepo.getAllAsFlow().first() },
            titleRepository = titleRepo,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val section = exporter.export()
        section.validate()
        val restored = Json.decodeFromString(BackupCanonicalCore.serializer(), section.payloadJson)
        restored.validate()

        restored.titles.single().identityState shouldBe "SOURCE_ONLY"
        restored.chapters.single().confirmation shouldBe "PROVISIONAL"
        restored.sourceMappings.single().id shouldBe "mapping-1"
        restored.variants.single().sourceChapterId shouldBe "remote-chapter-1"
        restored.progress.single().lastPageRead shouldBe 7L
        restored.history.single().totalReadDuration shouldBe 55L
    }

    @Test
    fun `exported source and chapter variants omit local Mihon row identifiers`(): Unit = runBlocking {
        importer.restoreCore(section())
        driver.execute(
            null,
            "UPDATE tsuzuki_source_mappings SET mihon_manga_id = 987654321 WHERE id = 'mapping-1'",
            0,
        ).await()
        driver.execute(
            null,
            "UPDATE tsuzuki_chapter_variants SET mihon_manga_id = 987654321, " +
                "mihon_chapter_id = 87654321 WHERE id = 'variant-1'",
            0,
        ).await()

        val titleRepo = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titleRepo.getAllAsFlow().first() },
            titleRepository = titleRepo,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val exported = exporter.export()
        exported.payloadJson.contains("987654321") shouldBe false
        exported.payloadJson.contains("87654321") shouldBe false
        val core = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
        core.sourceMappings.single().mihonMangaId shouldBe null
        core.variants.single().mihonMangaId shouldBe null
        core.variants.single().mihonChapterId shouldBe null
    }

    @Test
    fun `foreign device operational Mihon IDs are not rebound to unrelated local rows`(): Unit = runBlocking {
        importer.restoreCore(section())

        database.tsuzuki_source_mappingsQueries
            .getTsuzukiSourceMappingsByTitle("title-1").awaitAsList()
            .single().mihon_manga_id shouldBe null
        val restored = database.tsuzuki_chapter_variantsQueries
            .getTsuzukiChapterVariantsByCanonicalChapter("chapter-1").awaitAsList()
            .single()
        restored.mihon_manga_id shouldBe null
        restored.mihon_chapter_id shouldBe null
    }

    @Test
    fun `collection folders lists and provider bindings survive SQLite export restore`(): Unit = runBlocking {
        importer.restoreCore(sectionWithCollectionsAndBindings())
        val restoredCollection = database.tsuzuki_collectionsQueries
            .getAllTsuzukiCollections().awaitAsList().single()
        restoredCollection.id shouldBe "collection-1"
        restoredCollection.title shouldBe "Favorite manga"
        restoredCollection.landscape_mode shouldBe false
        val folder = database.tsuzuki_collectionsQueries
            .getAllTsuzukiFoldersByCollection("collection-1").awaitAsList().single()
        folder.id shouldBe "folder-1"
        folder.parent_folder_id shouldBe null
        val list = database.tsuzuki_collectionsQueries
            .getAllTsuzukiListsByCollection("collection-1").awaitAsList().single()
        list.folder_id shouldBe "folder-1"
        list.provider_id shouldBe "kitsu"
        val binding = database.tsuzuki_provider_bindingsQueries
            .getTsuzukiProviderBindingsByTitle("title-1").awaitAsList().single()
        binding.external_work_id shouldBe "remote-title-1"

        val titles = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val decoded = Json.decodeFromString(
            BackupCanonicalCore.serializer(),
            exporter.export().payloadJson,
        )
        decoded.validate()
        decoded.collections.single().id shouldBe "collection-1"
        decoded.folders.single().id shouldBe "folder-1"
        decoded.lists.single().id shouldBe "list-1"
        decoded.providerBindings.single().externalWorkId shouldBe "remote-title-1"
    }

    @Test
    fun `collection cycle or list in another folder fails before database writes`(): Unit = runBlocking {
        val good = coreWithCollectionsAndBindings()
        val cycle = good.copy(
            folders = good.folders.map { it.copy(parentFolderId = "folder-1") },
        )
        shouldThrow<IllegalArgumentException> {
            importer.restoreCore(coreSection(cycle))
        }
        val badList = good.copy(
            lists = good.lists.map { it.copy(collectionId = "other") },
        )
        shouldThrow<IllegalArgumentException> {
            importer.restoreCore(coreSection(badList))
        }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `child folder is restored after parent even when backup is out of order`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings()
        val child = core.folders.single().copy(
            id = "folder-child",
            parentFolderId = "folder-1",
            title = "Nested folder",
        )
        importer.restoreCore(coreSection(core.copy(folders = listOf(child) + core.folders)))

        val folders = database.tsuzuki_collectionsQueries
            .getAllTsuzukiFoldersByCollection("collection-1").awaitAsList()
        folders.size shouldBe 2
        folders.single { it.id == "folder-child" }.parent_folder_id shouldBe "folder-1"
    }

    @Test
    fun `existing collections cannot be silently overwritten by a canonical restore`(): Unit = runBlocking {
        database.tsuzuki_collectionsQueries.upsertTsuzukiCollection(
            id = "existing",
            title = "Personal",
            origin = "USER",
            sortOrder = 0,
            schemaVersion = 2,
            revision = 1,
            createdAt = 1,
            updatedAt = 1,
            deletedAt = null,
            coverAssetId = null,
            pinnedOnHome = false,
            displayMode = "ROWS",
            showAllTab = true,
            landscapeMode = false,
        )

        shouldThrow<IllegalStateException> {
            importer.restoreCore(sectionWithCollectionsAndBindings())
        }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_collectionsQueries.getAllTsuzukiCollections()
            .awaitAsList().single().id shouldBe "existing"
    }

    @Test
    fun `identical empty system collection is reused without rewriting its metadata`(): Unit = runBlocking {
        val system = BackupCoreCollection(
            id = "system-collection",
            title = "Default",
            origin = "SYSTEM",
            sortOrder = 0,
            schemaVersion = 2,
            revision = 1,
            createdAt = 10,
            updatedAt = 20,
            deletedAt = null,
        )
        insertExistingCollection(system)
        val core = coreWithCollectionsAndBindings().copy(
            collections = listOf(system) + coreWithCollectionsAndBindings().collections,
        )

        importer.restoreCore(coreSection(core))

        val stored = database.tsuzuki_collectionsQueries.getAllTsuzukiCollections().awaitAsList()
        stored.map { it.id }.toSet() shouldBe setOf("system-collection", "collection-1")
        stored.single { it.id == "system-collection" }.created_at shouldBe 10L
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList().size shouldBe 1
    }

    @Test
    fun `changed or unmatched system collection blocks import without mutations`(): Unit = runBlocking {
        val system = BackupCoreCollection("system-collection", "Local", "SYSTEM", 0, 2, 1, 10, 20, null)
        insertExistingCollection(system)
        val archived = system.copy(title = "Remote")
        val core = coreWithCollectionsAndBindings().copy(
            collections = listOf(archived) + coreWithCollectionsAndBindings().collections,
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
        database.tsuzuki_collectionsQueries.getAllTsuzukiCollections()
            .awaitAsList().single().title shouldBe "Local"
    }

    @Test
    fun `unmatched local system collection cannot be silently attached to another backup`(): Unit = runBlocking {
        insertExistingCollection(
            BackupCoreCollection("unrelated-default", "System", "SYSTEM", 0, 2, 1, 10, 20, null),
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(sectionWithCollectionsAndBindings()) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `existing system collection with a local folder cannot be reused even if header matches`(): Unit = runBlocking {
        val system = BackupCoreCollection("system-collection", "Default", "SYSTEM", 0, 2, 1, 10, 20, null)
        insertExistingCollection(system)
        database.tsuzuki_collectionsQueries.upsertTsuzukiFolder(
            id = "local-folder",
            collectionId = system.id,
            parentFolderId = null,
            title = "Local contents",
            origin = "SYSTEM",
            sortOrder = 0,
            schemaVersion = 2,
            revision = 1,
            createdAt = 10,
            updatedAt = 20,
            deletedAt = null,
            coverAssetId = null,
            tileFormat = "WIDE",
            hideTitle = false,
        )
        val core = coreWithCollectionsAndBindings().copy(
            collections = listOf(system) + coreWithCollectionsAndBindings().collections,
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_collectionsQueries
            .getAllTsuzukiFoldersByCollection(system.id).awaitAsList().single().id shouldBe "local-folder"
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `matching user-owned collection cannot bypass the clean-graph gate`(): Unit = runBlocking {
        val user = BackupCoreCollection("user-collection", "My reading", "USER", 0, 2, 1, 10, 20, null)
        insertExistingCollection(user)
        val core = coreWithCollectionsAndBindings().copy(
            collections = listOf(user) + coreWithCollectionsAndBindings().collections,
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    private suspend fun insertExistingCollection(collection: BackupCoreCollection) {
        database.tsuzuki_collectionsQueries.upsertTsuzukiCollection(
            id = collection.id,
            title = collection.title,
            origin = collection.origin,
            sortOrder = collection.sortOrder,
            schemaVersion = collection.schemaVersion,
            revision = collection.revision,
            createdAt = collection.createdAt,
            updatedAt = collection.updatedAt,
            deletedAt = collection.deletedAt,
            coverAssetId = null,
            pinnedOnHome = false,
            displayMode = "ROWS",
            showAllTab = true,
            landscapeMode = false,
        )
    }

    @Test
    fun `reader preference and durable chapter override survive export restore`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            readerPreferences = listOf(
                BackupCoreReaderPreference("title-1", true, 50),
            ),
            chapterOverrides = listOf(
                BackupCoreChapterOverride(
                    id = "override-1",
                    canonicalTitleId = "title-1",
                    canonicalChapterKey = "chapter:1",
                    sourceId = null,
                    sourceTitleUrl = null,
                    sourceChapterId = null,
                    kind = "MARK_MISSING",
                    payloadJson = """{"reason":"user"}""",
                    schemaVersion = 1,
                    revision = 2,
                    createdAt = 30,
                    updatedAt = 40,
                    deletedAt = null,
                ),
            ),
        )
        importer.restoreCore(coreSection(core))
        database.tsuzuki_reader_preferencesQueries
            .getAllTsuzukiReaderPreferences().awaitAsList()
            .single().automatic_fallback shouldBe true
        database.tsuzuki_chapter_overridesQueries
            .getAllTsuzukiChapterOverrides().awaitAsList()
            .single().payload_json shouldBe """{"reason":"user"}"""

        val titles = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val exported = Json.decodeFromString(BackupCanonicalCore.serializer(), exporter.export().payloadJson)
        exported.readerPreferences.single().automaticFallback shouldBe true
        exported.chapterOverrides.single().payloadJson shouldBe """{"reason":"user"}"""
    }

    @Test
    fun `unknown chapter override target is rejected before database mutation`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            chapterOverrides = listOf(
                BackupCoreChapterOverride(
                    id = "override-bad",
                    canonicalTitleId = "unknown-title",
                    canonicalChapterKey = null,
                    sourceId = null,
                    sourceTitleUrl = null,
                    sourceChapterId = null,
                    kind = "CUSTOM",
                    payloadJson = "{}",
                    schemaVersion = 1,
                    revision = 0,
                    createdAt = 1,
                    updatedAt = 1,
                    deletedAt = null,
                ),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `source and content preferences and title observations preserve the original values`(): Unit = runBlocking {
        val input = coreWithCollectionsAndBindings().copy(
            contentPreferences = listOf(
                BackupCoreContentPreference("title-1", "provider-a", "pt-BR", 10),
            ),
            sourcePreferences = listOf(
                BackupCoreSourcePreference("pt-BR", 42, 0),
            ),
            continueReadingStates = listOf(
                BackupCoreContinueReadingState("title-1", 1234),
            ),
            chapterUpdateStates = listOf(
                BackupCoreChapterUpdateState("chapter-1", "title-1", 10, 20),
            ),
            titleArtwork = listOf(
                BackupCoreTitleArtwork("title-1", "kitsu", "cover-url", null, 11),
            ),
            titleFormats = listOf(
                BackupCoreTitleFormat("title-1", "kitsu", "MANGA", 12),
            ),
            titleNames = listOf(
                BackupCoreTitleName("title-1", "kitsu", "synonym", "Alias", 13),
            ),
        )
        importer.restoreCore(coreSection(input))

        val titles = CanonicalTitleRepositoryImpl(database)
        val exported = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        ).export()
        val decoded = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
        decoded.contentPreferences shouldBe input.contentPreferences
        decoded.sourcePreferences shouldBe input.sourcePreferences
        decoded.continueReadingStates shouldBe input.continueReadingStates
        decoded.chapterUpdateStates shouldBe input.chapterUpdateStates
        decoded.titleArtwork shouldBe input.titleArtwork
        decoded.titleFormats shouldBe input.titleFormats
        decoded.titleNames shouldBe input.titleNames
    }

    @Test
    fun `conflicting source preference order or orphan chapter update prevents all writes`(): Unit = runBlocking {
        val input = coreWithCollectionsAndBindings()
        val duplicateOrder = input.copy(
            sourcePreferences = listOf(
                BackupCoreSourcePreference("pt-BR", 42, 0),
                BackupCoreSourcePreference("pt-BR", 43, 0),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(duplicateOrder)) }
        val orphan = input.copy(
            chapterUpdateStates = listOf(
                BackupCoreChapterUpdateState("chapter-1", "different-title", 10, null),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(orphan)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `library categories restore by stable attributes rather than source device row ID`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            libraryCategories = listOf(
                BackupCoreLibraryCategory("title-1", "Favorites", 5, 7),
            ),
        )
        importer.restoreCore(coreSection(core))
        val membership = database.tsuzuki_library_categoriesQueries
            .getAllTsuzukiLibraryCategories().awaitAsList().single()
        membership.canonical_title_id shouldBe "title-1"
        membership.name shouldBe "Favorites"
        membership.category_order shouldBe 5L
        membership.flags shouldBe 7L
        val titles = CanonicalTitleRepositoryImpl(database)
        val exported = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        ).export()
        val decoded = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
        decoded.libraryCategories.map { it.copy(sourceCategoryId = null) } shouldBe core.libraryCategories
        importer.restoreCore(coreSection(core))
        database.tsuzuki_library_categoriesQueries
            .getAllTsuzukiLibraryCategories().awaitAsList().size shouldBe 1
    }

    @Test
    fun `same category name with conflicting original identity cannot merge during restore`(): Unit = runBlocking {
        val base = coreWithCollectionsAndBindings()
        val broken = base.copy(
            titles = base.titles + BackupCoreTitle("title-2", "Other", "SOURCE_ONLY", 1, 2),
            libraryCategories = listOf(
                BackupCoreLibraryCategory("title-1", "Read", 1, 0, sourceCategoryId = 12),
                BackupCoreLibraryCategory("title-2", "Read", 1, 0, sourceCategoryId = 13),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(broken)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `default Mihon category maps only to the reserved system row zero`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            libraryCategories = listOf(
                BackupCoreLibraryCategory("title-1", "", -1, 0, sourceCategoryId = 0),
            ),
        )
        importer.restoreCore(coreSection(core))
        database.tsuzuki_library_categoriesQueries
            .getAllTsuzukiLibraryCategories().awaitAsList().single().category_id shouldBe 0L
    }

    @Test
    fun `integration settings preserve toggles but never export tokens or nested secrets`(): Unit = runBlocking {
        importer.restoreCore(section())
        database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
            integrationId = "kitsu",
            enabled = true,
            configJson = """{"language":"pt-BR","access_token":"private","nested":{"api_key":"secret"}}""",
            updatedAt = 99,
        )
        val titles = CanonicalTitleRepositoryImpl(database)
        val archived = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        ).export()
        val decoded = Json.decodeFromString(BackupCanonicalCore.serializer(), archived.payloadJson)
        decoded.integrationSettings shouldBe listOf(
            BackupCoreIntegrationSetting("kitsu", true, """{"language":"pt-BR","nested":{}}""", 99),
        )
        archived.payloadJson.contains("private") shouldBe false
        archived.payloadJson.contains("secret") shouldBe false
    }

    @Test
    fun `existing integration settings cannot be overwritten by a foreign archive`(): Unit = runBlocking {
        database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
            integrationId = "kitsu",
            enabled = false,
            configJson = """{"language":"ja"}""",
            updatedAt = 300,
        )
        val backup = coreWithCollectionsAndBindings().copy(
            integrationSettings = listOf(
                BackupCoreIntegrationSetting("kitsu", true, """{"language":"pt-BR"}""", 10),
            ),
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(backup)) }
        val original = database.tsuzuki_integration_settingsQueries
            .getAllTsuzukiIntegrationSettings().awaitAsList().single()
        original.enabled shouldBe false
        original.config_json shouldBe """{"language":"ja"}"""
        original.updated_at shouldBe 300L
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `unrelated local integration state blocks importing another library`(): Unit = runBlocking {
        database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
            integrationId = "external-provider",
            enabled = true,
            configJson = """{"language":"en"}""",
            updatedAt = 300,
        )
        shouldThrow<IllegalStateException> { importer.restoreCore(section()) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_integration_settingsQueries
            .getAllTsuzukiIntegrationSettings().awaitAsList().single().integration_id shouldBe "external-provider"
    }

    @Test
    fun `identical preexisting integration config is reused without rewriting its timestamp`(): Unit = runBlocking {
        database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
            integrationId = "kitsu",
            enabled = true,
            configJson = """{"language":"pt-BR"}""",
            updatedAt = 300,
        )
        val backup = coreWithCollectionsAndBindings().copy(
            integrationSettings = listOf(
                BackupCoreIntegrationSetting("kitsu", true, """{"language":"pt-BR"}""", 10),
            ),
        )
        importer.restoreCore(coreSection(backup))
        database.tsuzuki_integration_settingsQueries
            .getAllTsuzukiIntegrationSettings().awaitAsList().single().updated_at shouldBe 300L
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().size shouldBe 1
    }

    @Test
    fun `matching first-run source priorities can be reused without a duplicate insert`(): Unit = runBlocking {
        database.tsuzuki_source_preferencesQueries.insertPreference(
            language = "pt-BR",
            sourceId = 42,
            position = 0,
        )
        val backup = coreWithCollectionsAndBindings().copy(
            sourcePreferences = listOf(BackupCoreSourcePreference("pt-BR", 42, 0)),
        )
        importer.restoreCore(coreSection(backup))
        val source = database.tsuzuki_source_preferencesQueries
            .getPreferencesForLanguage("pt-BR").awaitAsList().single()
        source.source_id shouldBe 42L
        source.position shouldBe 0L
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().size shouldBe 1
    }

    @Test
    fun `unrecognized source priority cannot silently join a restored source order`(): Unit = runBlocking {
        database.tsuzuki_source_preferencesQueries.insertPreference(
            language = "pt-BR",
            sourceId = 99,
            position = 0,
        )
        val backup = coreWithCollectionsAndBindings().copy(
            sourcePreferences = listOf(BackupCoreSourcePreference("pt-BR", 42, 0)),
        )
        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(backup)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_source_preferencesQueries
            .getPreferencesForLanguage("pt-BR").awaitAsList().single().source_id shouldBe 99L
    }

    @Test
    fun `existing secret-bearing integration settings are never silently erased by restore`(): Unit = runBlocking {
        database.tsuzuki_integration_settingsQueries.upsertTsuzukiIntegrationSetting(
            integrationId = "kitsu",
            enabled = true,
            configJson = """{"language":"pt-BR","access_token":"original-secret"}""",
            updatedAt = 300,
        )
        val backup = coreWithCollectionsAndBindings().copy(
            integrationSettings = listOf(
                BackupCoreIntegrationSetting("kitsu", true, """{"language":"pt-BR"}""", 10),
            ),
        )
        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(backup)) }
        database.tsuzuki_integration_settingsQueries
            .getAllTsuzukiIntegrationSettings().awaitAsList().single().config_json
            .contains("original-secret") shouldBe true
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `crafted backup cannot restore authentication credentials in integration config`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            integrationSettings = listOf(
                BackupCoreIntegrationSetting("kitsu", true, """{"access_token":"stolen"}""", 30),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `canonical standalone export keeps titles and receipts while omitting account scoped memberships`(): Unit =
        runBlocking {
            importer.restoreCore(section())
            val membershipQueries = database.tsuzuki_external_library_membershipsQueries
            repeat(11) { index ->
                membershipQueries.upsertTsuzukiScopedExternalLibraryMembership(
                    canonicalTitleId = "title-1",
                    provider = "kitsu",
                    ownerKey = "private-owner-key",
                    externalId = "remote-$index",
                    listKey = "reading",
                    listTitle = "Private list",
                    selectionGroup = null,
                    status = "READING",
                    remoteStatus = "Current",
                    progress = index.toDouble(),
                    score = null,
                    listedAt = null,
                    syncedAt = 50L,
                    coverUrl = null,
                )
            }
            membershipQueries.upsertTsuzukiExternalLibraryMembership(
                canonicalTitleId = "title-1",
                provider = "mal",
                externalId = "legacy-remote",
                listKey = "planning",
                listTitle = null,
                selectionGroup = null,
                status = null,
                remoteStatus = null,
                progress = null,
                score = null,
                listedAt = null,
                syncedAt = 50L,
                coverUrl = null,
            )
            val titles = CanonicalTitleRepositoryImpl(database)
            val exported = CanonicalCoreBackupExporter(
                titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
                titleRepository = titles,
                libraryRepository = CanonicalLibraryRepositoryImpl(database),
                chapterRepository = CanonicalChapterRepositoryImpl(database),
                sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
                readingRepository = CanonicalReadingRepositoryImpl(database),
                database = database,
                json = Json,
            ).export()
            val core = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
            core.omittedExternalAccountMemberships shouldBe 12
            core.titles.single().id shouldBe "title-1"
            core.chapters.single().id shouldBe "chapter-1"
            core.progress.single().lastPageRead shouldBe 7
            exported.payloadJson.contains("private-owner-key") shouldBe false
            exported.payloadJson.contains("legacy-remote") shouldBe false
            exported.payloadJson.contains("remote-0") shouldBe false
            membershipQueries.getAllTsuzukiScopedExternalLibraryMemberships().awaitAsList().size shouldBe 11
            membershipQueries.getAllTsuzukiExternalLibraryMemberships().awaitAsList().size shouldBe 1
            core.validate()
        }

    @Test
    fun `excluded account list state never materializes on restore`(): Unit =
        runBlocking {
            val core = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
                .copy(omittedExternalAccountMemberships = 11)
            importer.restoreCore(coreSection(core))
            database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().single().id shouldBe "title-1"
            database.tsuzuki_external_library_membershipsQueries
                .getAllTsuzukiScopedExternalLibraryMemberships().awaitAsList() shouldBe emptyList()
            database.tsuzuki_external_library_membershipsQueries
                .getAllTsuzukiExternalLibraryMemberships().awaitAsList() shouldBe emptyList()
            database.tsuzuki_backup_restore_receiptsQueries
                .listTsuzukiBackupRestoreReceipts().awaitAsList().size shouldBe 1
        }

    @Test
    fun `existing canonical v1 archive without exclusion metadata restores with default zero`(): Unit =
        runBlocking {
            val archive = section()
            archive.payloadJson.contains("\"omittedExternalAccountMemberships\"") shouldBe false
            val decoded = Json.decodeFromString(BackupCanonicalCore.serializer(), archive.payloadJson)
            decoded.omittedExternalAccountMemberships shouldBe 0
            importer.restoreCore(archive)
            database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().single().id shouldBe "title-1"
        }

    @Test
    fun `negative account omission count cannot trigger a partial restore`(): Unit = runBlocking {
        val unsafe = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
            .copy(omittedExternalAccountMemberships = -1)
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(unsafe)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `portable archive rejects invalid omitted external membership audit count`() {
        shouldThrow<IllegalArgumentException> {
            BackupCanonicalCore(omittedExternalAccountMemberships = -1).validate()
        }
    }

    @Test
    fun `provenance and mapped chapter evidence survive transactional restore and export`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            chapterEvidence = listOf(
                BackupCoreChapterEvidence(
                    id = "evidence-1",
                    canonicalTitleId = "title-1",
                    producerKind = "ADDON",
                    producerId = "mangaball",
                    externalChapterKey = "remote-1",
                    rawLabel = "Chapter 1",
                    rawNumber = 1.0,
                    volume = 1,
                    title = "Beginning",
                    observedAt = 88,
                    confidence = 0.91,
                    authorityClass = "ADDON_PROVISIONAL",
                    mappedCanonicalChapterId = "chapter-1",
                ),
                BackupCoreChapterEvidence(
                    id = "evidence-2",
                    canonicalTitleId = "title-1",
                    producerKind = "INTEGRATION",
                    producerId = "kitsu",
                    externalChapterKey = null,
                    rawLabel = "Unmatched special",
                    rawNumber = null,
                    volume = null,
                    title = null,
                    observedAt = 89,
                    confidence = 0.2,
                    authorityClass = "EDITORIAL",
                    mappedCanonicalChapterId = null,
                ),
            ),
        )
        importer.restoreCore(coreSection(core))
        val stored = database.tsuzuki_chapter_evidenceQueries
            .getTsuzukiChapterEvidenceByTitle("title-1").awaitAsList()
        stored.map { it.id } shouldBe listOf("evidence-1", "evidence-2")
        stored.first().mapped_canonical_chapter_id shouldBe "chapter-1"
        stored.first().raw_metadata.isEmpty() shouldBe true

        val titles = CanonicalTitleRepositoryImpl(database)
        val exported = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        ).export()
        val decoded = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
        decoded.chapterEvidence shouldBe core.chapterEvidence
    }

    @Test
    fun `chapter evidence for unrelated canonical chapter is rejected before writes`(): Unit = runBlocking {
        val core = coreWithCollectionsAndBindings().copy(
            titles = coreWithCollectionsAndBindings().titles +
                BackupCoreTitle("title-2", "Different book", "SOURCE_ONLY", 1, 2),
            chapterEvidence = listOf(
                BackupCoreChapterEvidence(
                    "wrong-evidence", "title-2", "ADDON", "mangaball", "other",
                    "Chapter 1", 1.0, null, null, 30, 0.9, "ADDON_PROVISIONAL", "chapter-1",
                ),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `portable Provider metadata survives import and export without persisting arbitrary bytes`(): Unit =
        runBlocking {
            val core = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
            val provider = BackupCoreChapterEvidence(
                id = "provider-metadata-1",
                canonicalTitleId = "title-1",
                producerKind = "PROVIDER",
                producerId = "provider-binding:portable",
                externalChapterKey = "chapter-01",
                rawLabel = "Chapter 1",
                rawNumber = 1.0,
                volume = null,
                title = null,
                observedAt = 18L,
                confidence = 0.95,
                authorityClass = "PROVIDER_PROVISIONAL",
                mappedCanonicalChapterId = "chapter-1",
                providerLanguage = "pt-BR",
                providerScanlationGroup = "Grupo Ñ",
                providerReleaseDateMillis = 1_700_000_000_000L,
            )
            importer.restoreCore(coreSection(core.copy(chapterEvidence = listOf(provider))))
            val row = database.tsuzuki_chapter_evidenceQueries
                .getTsuzukiChapterEvidenceByTitle("title-1").awaitAsList().single()
            ProviderEvidenceMetadataCodec.decode(row.raw_metadata) shouldBe ProviderEvidenceMetadata(
                "pt-BR",
                "Grupo Ñ",
                1_700_000_000_000L,
            )

            val titles = CanonicalTitleRepositoryImpl(database)
            val exporter = CanonicalCoreBackupExporter(
                titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
                titleRepository = titles,
                libraryRepository = CanonicalLibraryRepositoryImpl(database),
                chapterRepository = CanonicalChapterRepositoryImpl(database),
                sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
                readingRepository = CanonicalReadingRepositoryImpl(database),
                database = database,
                json = Json,
            )
            val exported = Json.decodeFromString(
                BackupCanonicalCore.serializer(),
                exporter.export().payloadJson,
            )
            exported.chapterEvidence.single() shouldBe provider
        }

    @Test
    fun `opaque evidence metadata cannot silently disappear from portable backup`(): Unit = runBlocking {
        importer.restoreCore(section())
        database.tsuzuki_chapter_evidenceQueries.upsertTsuzukiChapterEvidence(
            id = "opaque-evidence",
            canonicalTitleId = "title-1",
            producerKind = "ADDON",
            producerId = "custom-addon",
            externalChapterKey = "local-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 40,
            confidence = 0.8,
            authorityClass = "ADDON_PROVISIONAL",
            mappedCanonicalChapterId = "chapter-1",
            rawMetadata = byteArrayOf(1, 2, 3),
        )
        val titles = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titles.getAllAsFlow().first() },
            titleRepository = titles,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        shouldThrow<IllegalStateException> { exporter.export() }
    }

    @Test
    fun `recognized live Mihon payload exports without local manga ID`(): Unit = runBlocking {
        importer.restoreCore(section())
        database.tsuzuki_content_bindingsQueries.upsertTsuzukiContentBinding(
            id = "local-content-1",
            canonicalTitleId = "title-1",
            addonId = "eu.kanade.tachiyomi.extension.pt.example",
            providerTitleKey = "42:/title/blue-lock",
            matchConfidence = 0.9,
            verifiedByUser = false,
            availability = "AVAILABLE",
            runtimePayload = MihonContentBindingPayloadCodec.encode(
                MihonContentBindingPayload(42L, 987654321L, "/title/blue-lock", "pt-BR"),
            ),
            createdAt = 1L,
            updatedAt = 2L,
        )
        val titleRepo = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titleRepo.getAllAsFlow().first() },
            titleRepository = titleRepo,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val section = exporter.export()
        section.payloadJson.contains("987654321") shouldBe false
        val exported = Json.decodeFromString(BackupCanonicalCore.serializer(), section.payloadJson)
        exported.contentBindings.single().id shouldBe "local-content-1"
        exported.contentBindings.single().sourceAvailability shouldBe "AVAILABLE"
        exported.validate()
    }

    @Test
    fun `Mihon binding portable archive strips row ID and reimports dormant`(): Unit = runBlocking {
        val archive = PortableMihonBindingCodec.export(
            id = "content-1",
            canonicalTitleId = "title-1",
            addonId = "eu.kanade.tachiyomi.extension.pt.example",
            providerTitleKey = "42:/title/blue-lock",
            matchConfidence = 0.91,
            verifiedByUser = true,
            availability = "AVAILABLE",
            runtimePayload = MihonContentBindingPayloadCodec.encode(
                MihonContentBindingPayload(42L, 987654321L, "/title/blue-lock", "pt-BR"),
            ),
            createdAt = 11L,
            updatedAt = 12L,
        )
        val core = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
            .copy(contentBindings = listOf(archive))
        importer.restoreCore(coreSection(core))

        val row = database.tsuzuki_content_bindingsQueries
            .getTsuzukiContentBindingsByTitle("title-1").awaitAsList().single()
        row.id shouldBe "content-1"
        row.availability shouldBe "UNAVAILABLE"
        row.verified_by_user shouldBe true
        val dormant = MihonContentBindingPayloadCodec.decode(row.runtime_payload)
        dormant.mihonMangaId shouldBe -1L
        dormant.sourceUrl shouldBe "/title/blue-lock"

        val titleRepo = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titleRepo.getAllAsFlow().first() },
            titleRepository = titleRepo,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        val exported = exporter.export()
        exported.payloadJson.contains("987654321") shouldBe false
        val roundtrip = Json.decodeFromString(BackupCanonicalCore.serializer(), exported.payloadJson)
        roundtrip.contentBindings.single().sourceUrl shouldBe "/title/blue-lock"
        roundtrip.contentBindings.single().sourceAvailability shouldBe "UNAVAILABLE"
        roundtrip.validate()
    }

    @Test
    fun `credential bearing portable content binding aborts before SQLite writes`(): Unit = runBlocking {
        val core = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
        val unsafe = BackupCoreContentBinding(
            id = "content-1",
            canonicalTitleId = "title-1",
            addonId = "eu.kanade.tachiyomi.extension.pt.example",
            providerTitleKey = "42:https://example.com/book?token=secret",
            sourceId = 42L,
            sourceUrl = "https://example.com/book?token=secret",
            language = "pt-BR",
            matchConfidence = 0.9,
            verifiedByUser = true,
            sourceAvailability = "AVAILABLE",
            createdAt = 1L,
            updatedAt = 2L,
        )
        shouldThrow<IllegalArgumentException> {
            importer.restoreCore(coreSection(core.copy(contentBindings = listOf(unsafe))))
        }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `unknown provider runtime payload blocks an incomplete portable export`(): Unit = runBlocking {
        importer.restoreCore(section())
        database.tsuzuki_content_bindingsQueries.upsertTsuzukiContentBinding(
            id = "provider-runtime-1",
            canonicalTitleId = "title-1",
            addonId = "custom-provider",
            providerTitleKey = "remote-id",
            matchConfidence = 0.8,
            verifiedByUser = true,
            availability = "AVAILABLE",
            runtimePayload = byteArrayOf(1, 2, 3),
            createdAt = 1,
            updatedAt = 2,
        )
        val titleRepo = CanonicalTitleRepositoryImpl(database)
        val exporter = CanonicalCoreBackupExporter(
            titleSource = CanonicalTitleSyncSource { titleRepo.getAllAsFlow().first() },
            titleRepository = titleRepo,
            libraryRepository = CanonicalLibraryRepositoryImpl(database),
            chapterRepository = CanonicalChapterRepositoryImpl(database),
            sourceMappingRepository = SourceTitleMappingRepositoryImpl(database),
            readingRepository = CanonicalReadingRepositoryImpl(database),
            database = database,
            json = Json,
        )
        shouldThrow<IllegalStateException> { exporter.export() }
    }

    @Test
    fun `ambiguous existing categories abort without importing canonical records`(): Unit = runBlocking {
        database.categoriesQueries.insert(name = "Favorites", order = 1, flags = 0)
        database.categoriesQueries.insert(name = "Favorites", order = 2, flags = 0)
        val core = coreWithCollectionsAndBindings().copy(
            libraryCategories = listOf(
                BackupCoreLibraryCategory("title-1", "Favorites", 1, 0),
            ),
        )
        shouldThrow<IllegalStateException> { importer.restoreCore(coreSection(core)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `colliding provider binding external identities are rejected`(): Unit = runBlocking {
        val good = coreWithCollectionsAndBindings()
        val conflicting = good.copy(
            providerBindings = good.providerBindings + good.providerBindings.single().copy(id = "binding-2"),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(coreSection(conflicting)) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `injected failure before receipt rolls back all canonical writes`(): Unit = runBlocking {
        shouldThrow<IllegalStateException> {
            importer.restoreCore(section()) { error("forced crash before commit") }
        }

        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `existing unrelated canonical library refuses silent import and leaves data unchanged`(): Unit = runBlocking {
        database.tsuzuki_titlesQueries.insertTsuzukiTitle(
            id = "original",
            displayTitle = "Owned locally",
            identityState = "SOURCE_ONLY",
            createdAt = 1L,
            updatedAt = 1L,
        )

        shouldThrow<IllegalStateException> { importer.restoreCore(section()) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList().single().id shouldBe "original"
        database.tsuzuki_backup_restore_receiptsQueries
            .listTsuzukiBackupRestoreReceipts().awaitAsList() shouldBe emptyList()
    }

    @Test
    fun `malformed core never begins a partial import`(): Unit = runBlocking {
        val invalid = BackupCanonicalSection.fromJson(
            BackupCanonicalCore.SECTION_KEY,
            Json.encodeToString(
                BackupCanonicalCore.serializer(),
                BackupCanonicalCore(
                    library = listOf(BackupCoreLibraryEntry("missing", "READING", true, 1, 2)),
                ),
            ),
        )
        shouldThrow<IllegalArgumentException> { importer.restoreCore(invalid) }
        database.tsuzuki_titlesQueries.getAllTsuzukiTitles().awaitAsList() shouldBe emptyList()
    }

    private fun sectionWithCollectionsAndBindings() =
        coreSection(coreWithCollectionsAndBindings())

    private fun coreWithCollectionsAndBindings(): BackupCanonicalCore {
        val core = Json.decodeFromString(BackupCanonicalCore.serializer(), section().payloadJson)
        return core.copy(
            collections = listOf(
                BackupCoreCollection("collection-1", "Favorite manga", "USER", 0, 2, 1, 10, 20, null),
            ),
            folders = listOf(
                BackupCoreFolder("folder-1", "collection-1", null, "All", "USER", 0, 2, 1, 10, 20, null),
            ),
            lists = listOf(
                BackupCoreList(
                    id = "list-1",
                    collectionId = "collection-1",
                    folderId = "folder-1",
                    title = "Reading",
                    providerId = "kitsu",
                    queryJson = null,
                    sort = "DEFAULT",
                    sortDirection = null,
                    layoutType = null,
                    sortOrder = 0,
                    enabled = true,
                    origin = "USER",
                    schemaVersion = 2,
                    revision = 1,
                    createdAt = 10,
                    updatedAt = 20,
                    deletedAt = null,
                ),
            ),
            providerBindings = listOf(
                BackupCoreProviderBinding(
                    id = "binding-1",
                    canonicalTitleId = "title-1",
                    providerId = "provider.example",
                    facetId = "reading",
                    externalWorkId = "remote-title-1",
                    verification = "VERIFIED",
                    availability = "AVAILABLE",
                    createdAt = 10,
                    updatedAt = 20,
                ),
            ),
        )
    }

    private fun coreSection(core: BackupCanonicalCore) = BackupCanonicalSection.fromJson(
        BackupCanonicalCore.SECTION_KEY,
        Json.encodeToString(BackupCanonicalCore.serializer(), core),
    )

    private fun section(): BackupCanonicalSection {
        val core = BackupCanonicalCore(
            titles = listOf(BackupCoreTitle("title-1", "Example", "SOURCE_ONLY", 1, 2)),
            sourceMappings = listOf(
                BackupCoreSourceMapping(
                    id = "mapping-1",
                    canonicalTitleId = "title-1",
                    mihonMangaId = 501L,
                    sourceId = 42,
                    sourceUrl = "https://example.invalid/manga",
                    language = "pt-BR",
                    matchConfidence = 0.8,
                    verifiedByUser = false,
                    availability = "AVAILABLE",
                    preferredOverride = false,
                    createdAt = 1,
                    updatedAt = 2,
                ),
            ),
            library = listOf(BackupCoreLibraryEntry("title-1", "READING", true, 2, 3)),
            chapters = listOf(
                BackupCoreChapter(
                    id = "chapter-1",
                    canonicalTitleId = "title-1",
                    displayNumber = "1",
                    volume = null,
                    title = "Opening",
                    type = "REGULAR",
                    baseNumber = 1,
                    part = null,
                    alphaSuffix = null,
                    confidence = 0.7,
                    createdAt = 2,
                    updatedAt = 3,
                    confirmation = "PROVISIONAL",
                ),
            ),
            variants = listOf(
                BackupCoreVariant(
                    id = "variant-1",
                    canonicalChapterId = "chapter-1",
                    sourceMappingId = "mapping-1",
                    sourceId = 42,
                    mihonMangaId = 501L,
                    mihonChapterId = 502L,
                    sourceChapterId = "remote-chapter-1",
                    sourceChapterUrl = null,
                    language = "pt-BR",
                    scanlationGroup = null,
                    version = null,
                    releaseDate = null,
                    rawName = "Chapter 1",
                    rawNumberHint = 1.0,
                    rawSourceOrder = null,
                    rawSourceMetadataJson = "{}",
                    createdAt = 2,
                    updatedAt = 3,
                ),
            ),
            progress = listOf(BackupCoreProgress("chapter-1", false, 7, "variant-1", 10)),
            history = listOf(BackupCoreHistory("chapter-1", "variant-1", 11, 55)),
        )
        return BackupCanonicalSection.fromJson(
            BackupCanonicalCore.SECTION_KEY,
            Json.encodeToString(BackupCanonicalCore.serializer(), core),
        )
    }

    private fun architecture(): String = when (System.getProperty("os.arch").orEmpty().lowercase()) {
        "aarch64", "arm64" -> "aarch64"
        "x86_64", "amd64" -> "x86_64"
        "x86", "i386", "i486", "i586", "i686" -> "x86"
        else -> error("Unsupported SQLite test host architecture")
    }
}
