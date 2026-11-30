package tachiyomi.domain.tsuzuki.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.tsuzuki.addon.AddonId
import tachiyomi.domain.tsuzuki.addon.AddonRegistry
import tachiyomi.domain.tsuzuki.addon.ChapterProbeProvider
import tachiyomi.domain.tsuzuki.addon.ContentProvider
import tachiyomi.domain.tsuzuki.addon.model.InstalledAddon
import tachiyomi.domain.tsuzuki.addon.repository.AddonRepository
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.content.ContentDelivery
import tachiyomi.domain.tsuzuki.content.ContentOption
import tachiyomi.domain.tsuzuki.content.ContentPreference
import tachiyomi.domain.tsuzuki.content.cache.ContentOptionCache
import tachiyomi.domain.tsuzuki.content.cache.InFlightContentResolution
import tachiyomi.domain.tsuzuki.content.interactor.RankContentOptions
import tachiyomi.domain.tsuzuki.content.interactor.ResolveChapterContent
import tachiyomi.domain.tsuzuki.content.repository.ContentPreferenceRepository
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.download.model.CanonicalDownloadArtifact
import tachiyomi.domain.tsuzuki.download.repository.CanonicalDownloadRepository
import tachiyomi.domain.tsuzuki.download.service.CanonicalDownloadGateway
import tachiyomi.domain.tsuzuki.identity.v2.CanonicalSupplementalIdentity
import tachiyomi.domain.tsuzuki.identity.v2.EditorialSection
import tachiyomi.domain.tsuzuki.identity.v2.EvidenceEntity
import tachiyomi.domain.tsuzuki.identity.v2.EvidenceRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ResolveMangaAllSelectedChapter
import tachiyomi.domain.tsuzuki.provider.reading.ResolveProviderChapterReading
import tachiyomi.domain.tsuzuki.reader.interactor.PrepareCanonicalChapterForReader
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterHistory
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterHistoryUpdate
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterProgress
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReaderPreferences
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReaderPreparation
import tachiyomi.domain.tsuzuki.reader.model.PreparedChapterContent
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage
import tachiyomi.domain.tsuzuki.reader.repository.CanonicalReadingRepository
import tachiyomi.domain.tsuzuki.reader.service.ChapterContentPreparer

class PrepareCanonicalChapterForReaderTest {

    @Test
    fun `direct content option prepares reader with canonical progress`() = runTest {
        val option = option("mangadex")
        val fixture = fixture(
            preference = ContentPreference("title-1", AddonId("mangadex"), 1L),
            providers = listOf(provider(option)),
        )
        fixture.reading.progress = CanonicalChapterProgress(
            canonicalChapterId = "chapter-1",
            read = false,
            lastPageRead = 5L,
            lastVariantId = null,
            updatedAt = 100L,
        )

        val result = fixture.prepare.execute("chapter-1")

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.canonicalChapterId shouldBe "chapter-1"
        result.usedFallback shouldBe false
        result.selectedOption shouldBe option
        result.target shouldBe PreparedChapterContent.MihonOperational(
            mangaId = 20L,
            chapterId = 30L,
            sourceId = 7L,
        )
        fixture.preparer.lastOption shouldBe option
        fixture.preparer.lastProgress shouldBe fixture.reading.progress
    }

    @Test
    fun `canonical download opens before addon resolution`() = runTest {
        val artifact = CanonicalDownloadArtifact(
            canonicalChapterId = "chapter-1",
            localUri = "content://downloads/chapter-1.cbz",
            format = "CBZ",
            originatingAddonId = AddonId("removed-addon"),
            originatingOptionKey = "old-option",
            completedAt = 100L,
            checksum = null,
        )
        val fixture = fixture(
            preference = ContentPreference("title-1", AddonId("mangadex"), 1L),
            providers = listOf(provider(option("mangadex"))),
            downloadArtifact = artifact,
        )

        val result = fixture.prepare.execute("chapter-1")

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.target shouldBe PreparedChapterContent.CanonicalDownload(
            uri = artifact.localUri,
            format = artifact.format,
        )
        result.selectedOption shouldBe null
        fixture.preparer.calls shouldBe 0
    }

    @Test
    fun `stale offline cache is not selected and reader can use online source`() = runTest {
        val artifact = CanonicalDownloadArtifact(
            canonicalChapterId = "chapter-1",
            localUri = "content://downloads/missing.cbz",
            format = "CBZ",
            originatingAddonId = AddonId("removed-addon"),
            originatingOptionKey = "old-option",
            completedAt = 100L,
            checksum = null,
        )
        val fixture = fixture(
            preference = ContentPreference("title-1", AddonId("mangadex"), 1L),
            providers = listOf(provider(option("mangadex"))),
            downloadArtifact = artifact,
            downloadArtifactAvailable = false,
        )

        val result = fixture.prepare.execute("chapter-1")

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.target.shouldBeInstanceOf<PreparedChapterContent.MihonOperational>()
        result.canonicalChapterId shouldBe "chapter-1"
        fixture.preparer.calls shouldBe 1
        fixture.downloads.artifact shouldBe artifact
    }

    @Test
    fun `stale offline cache without another source is unavailable but preserved`() = runTest {
        val artifact = CanonicalDownloadArtifact(
            canonicalChapterId = "chapter-1",
            localUri = "content://downloads/disconnected.cbz",
            format = "CBZ",
            originatingAddonId = null,
            originatingOptionKey = null,
            completedAt = 100L,
            checksum = null,
        )
        val fixture = fixture(
            preference = null,
            providers = emptyList(),
            downloadArtifact = artifact,
            downloadArtifactAvailable = false,
        )

        fixture.prepare.execute("chapter-1")
            .shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.downloads.artifact shouldBe artifact
    }

    @Test
    fun `first read with sole verified option prepares reader directly`() = runTest {
        val option = option("mangadex")
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option)),
        )

        val result = fixture.prepare.execute("chapter-1")

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.canonicalChapterId shouldBe "chapter-1"
        result.selectedOption shouldBe option
        result.usedFallback shouldBe false
        fixture.preparer.calls shouldBe 1
        fixture.preparer.lastOption shouldBe option
    }

    @Test
    fun `first read with multiple verified options still requires selection`() = runTest {
        val mangadex = option("mangadex")
        val mangafire = option("mangafire")
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(mangadex), provider(mangafire)),
        )

        val result = fixture.prepare.execute("chapter-1")

        result.shouldBeInstanceOf<CanonicalReaderPreparation.SelectionRequired>()
        result.canonicalTitleId shouldBe "title-1"
        result.canonicalChapterId shouldBe "chapter-1"
        result.options.map { it.addonId }.toSet() shouldBe setOf(AddonId("mangadex"), AddonId("mangafire"))
        result.preferredAddonId shouldBe null
        result.preferredUnavailable shouldBe false
        fixture.preparer.calls shouldBe 0
    }

    @Test
    fun `explicitly selected option prepares same canonical chapter without rekeying progress`() = runTest {
        val selected = option("mangafire")
        val fixture = fixture(
            preference = null,
            providers = emptyList(),
        )
        fixture.reading.progress = CanonicalChapterProgress(
            canonicalChapterId = "chapter-1",
            lastPageRead = 8L,
            lastVariantId = null,
            updatedAt = 100L,
        )

        val result = fixture.prepare.execute(
            canonicalChapterId = "chapter-1",
            selectedOption = selected,
        )

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.canonicalChapterId shouldBe "chapter-1"
        fixture.preparer.lastOption shouldBe selected
        result.selectedOption shouldBe selected
        fixture.preparer.lastProgress?.canonicalChapterId shouldBe "chapter-1"
    }

    @Test
    fun `previously displayed disabled source cannot prepare reader content`() = runTest {
        var enabledSources = listOf(7L)
        val repository = object : AddonRepository {
            override fun observeInstalled(): Flow<List<InstalledAddon>> = MutableStateFlow(emptyList())
            override suspend fun snapshot() = listOf(
                InstalledAddon(
                    id = AddonId("mangadex"),
                    displayName = "Multi-source",
                    enabled = enabledSources.isNotEmpty(),
                    versionName = "1.0",
                    mihonSourceIds = enabledSources,
                    hasSettings = false,
                ),
            )
            override suspend fun setEnabled(id: AddonId, enabled: Boolean) = Unit
        }
        val fixture = fixture(
            preference = null,
            providers = emptyList(),
            addonRepository = repository,
        )
        enabledSources = listOf(8L)

        val result = fixture.prepare.execute(
            canonicalChapterId = "chapter-1",
            selectedOption = option("mangadex"),
        )

        result.shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.preparer.calls shouldBe 0
    }

    @Test
    fun `no content option returns unavailable without preparer call`() = runTest {
        val fixture = fixture(
            preference = null,
            providers = emptyList(),
        )

        fixture.prepare.execute("chapter-1")
            .shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.preparer.calls shouldBe 0
    }

    @Test
    fun `explicit MangaAll preference opens only the selected verified chapter pages`() = runTest {
        val selected = mockk<ResolveMangaAllSelectedChapter>()
        val reader = mockk<ResolveProviderChapterReading>()
        val ref = ProviderBindingRef(
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "mangafire:verified",
        )
        val option = ProviderChapterReadingOption(
            canonicalChapterId = "chapter-1",
            bindingId = "work-source:verified",
            providerId = ref.providerId,
            facetId = ref.facetId,
            externalWorkId = ref.externalWorkId,
            providerChapterId = "mangafire:chapter-one",
        )
        val pages = PreparedChapterContent.HttpPages(
            listOf(
                PreparedHttpPage(
                    url = "https://cdn.example.com/page-1.jpg",
                    allowedOrigins = setOf("https://cdn.example.com"),
                ),
            ),
        )
        coEvery { selected.execute("chapter-1", "en") } returns option
        coEvery { reader.preparedContent(option) } returns ProviderCallResult.Success(pages)
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option("other-addon"))),
            mangaAllSource = selected,
            providerReader = reader,
        )

        val result = fixture.prepare.execute(
            canonicalChapterId = "chapter-1",
            requestedMangaAllLanguage = "en",
        )
        result.shouldBeInstanceOf<CanonicalReaderPreparation.Ready>()
        result.target shouldBe pages
        result.usedFallback shouldBe false
        fixture.preparer.calls shouldBe 0
        coVerify(exactly = 1) { selected.execute("chapter-1", "en") }
        coVerify(exactly = 1) { reader.preparedContent(option) }
    }

    @Test
    fun `explicit MangaAll preference cannot fall back to an unrelated available source`() = runTest {
        val selected = mockk<ResolveMangaAllSelectedChapter>()
        val reader = mockk<ResolveProviderChapterReading>()
        coEvery { selected.execute("chapter-1", "pt-br") } returns null
        coEvery { selected.options("chapter-1", "pt-br") } returns emptyList()
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option("other-addon"))),
            mangaAllSource = selected,
            providerReader = reader,
        )

        fixture.prepare.execute(
            canonicalChapterId = "chapter-1",
            requestedMangaAllLanguage = "pt-br",
        ).shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.preparer.calls shouldBe 0
        coVerify(exactly = 0) { reader.preparedContent(any()) }
    }

    @Test
    fun `explicit MangaAll preference opens existing confirmation picker for competing releases`() = runTest {
        val selected = mockk<ResolveMangaAllSelectedChapter>()
        val reader = mockk<ResolveProviderChapterReading>()
        val release = ProviderChapterReadingOption(
            canonicalChapterId = "chapter-1",
            bindingId = "work-source:verified",
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "mangadot:123",
            providerChapterId = "mangadot:chapters:1",
        )
        coEvery { selected.execute("chapter-1", "en") } returns null
        coEvery { selected.options("chapter-1", "en") } returns
            listOf(release, release.copy(providerChapterId = "mangadot:uploads:2"))
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option("other-addon"))),
            mangaAllSource = selected,
            providerReader = reader,
        )
        val result = fixture.prepare.execute("chapter-1", requestedMangaAllLanguage = "en")
        result.shouldBeInstanceOf<CanonicalReaderPreparation.ProviderEditionConfirmationRequired>()
        result.candidateCount shouldBe 2
        coVerify(exactly = 0) { reader.preparedContent(any()) }
    }

    @Test
    fun `stale MangaAll release requires confirmation even with just one verified replacement`() = runTest {
        val selected = mockk<ResolveMangaAllSelectedChapter>()
        val reader = mockk<ResolveProviderChapterReading>()
        val release = ProviderChapterReadingOption(
            canonicalChapterId = "chapter-1",
            bindingId = "work-source:verified",
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "mangadot:123",
            providerChapterId = "mangadot:uploads:2",
        )
        coEvery { selected.execute("chapter-1", "en") } returns null
        coEvery { selected.options("chapter-1", "en") } returns listOf(release)
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option("other-addon"))),
            mangaAllSource = selected,
            providerReader = reader,
        )
        val result = fixture.prepare.execute("chapter-1", requestedMangaAllLanguage = "en")
        result.shouldBeInstanceOf<CanonicalReaderPreparation.ProviderEditionConfirmationRequired>()
        result.candidateCount shouldBe 1
        coVerify(exactly = 0) { reader.preparedContent(any()) }
    }

    @Test
    fun `supplemental projection cannot open through cached or explicitly selected content`() = runTest {
        val identity = CanonicalSupplementalIdentity(
            "title-1",
            EditorialSection(
                EvidenceRef("publisher", EvidenceEntity.WORK, "work"),
                EvidenceRef("publisher", EvidenceEntity.EDITION, "edition"),
                "final",
                17,
                4,
            ),
        )
        val chapter = CanonicalChapter(
            id = "chapter-1",
            canonicalTitleId = "title-1",
            displayNumber = "4",
            volume = 17,
            type = CanonicalChapterType.SUPPLEMENTAL,
            supplementalIdentity = identity,
        )
        val artifact = CanonicalDownloadArtifact(
            canonicalChapterId = "chapter-1",
            localUri = "content://downloads/chapter-1.cbz",
            format = "CBZ",
            originatingAddonId = null,
            originatingOptionKey = null,
            completedAt = 100L,
            checksum = null,
        )
        val selected = mockk<ResolveMangaAllSelectedChapter>()
        val reader = mockk<ResolveProviderChapterReading>()
        val fixture = fixture(
            preference = null,
            providers = listOf(provider(option("mangadex"))),
            downloadArtifact = artifact,
            mangaAllSource = selected,
            providerReader = reader,
            chapterOverride = chapter,
        )
        fixture.prepare.execute("chapter-1").shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.prepare.execute("chapter-1", selectedOption = option("mangadex"))
            .shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.prepare.execute("chapter-1", requestedMangaAllLanguage = "en")
            .shouldBeInstanceOf<CanonicalReaderPreparation.Unavailable>()
        fixture.preparer.calls shouldBe 0
        coVerify(exactly = 0) { selected.execute(any(), any()) }
        coVerify(exactly = 0) { reader.preparedContent(any()) }
    }

    private fun fixture(
        preference: ContentPreference?,
        providers: List<ContentProvider>,
        downloadArtifact: CanonicalDownloadArtifact? = null,
        addonRepository: AddonRepository? = null,
        downloadArtifactAvailable: Boolean = true,
        mangaAllSource: ResolveMangaAllSelectedChapter? = null,
        providerReader: ResolveProviderChapterReading? = null,
        chapterOverride: CanonicalChapter? = null,
    ): Fixture {
        val readerPreferences = CanonicalReaderPreferences(InMemoryPreferenceStore())
        val resolver = ResolveChapterContent(
            addonRegistry = FakeAddonRegistry(providers),
            contentPreferenceRepository = FakeContentPreferenceRepository(preference),
            readerPreferences = readerPreferences,
            rankContentOptions = RankContentOptions(),
            contentOptionCache = ContentOptionCache(),
            inFlightContentResolution = InFlightContentResolution(),
            addonRepository = addonRepository,
        )
        val chapters = FakeCanonicalChapterRepository(chapterOverride)
        val reading = FakeCanonicalReadingRepository()
        val preparer = FakeChapterContentPreparer()
        val downloads = FakeCanonicalDownloadRepository(downloadArtifact)
        val prepare = PrepareCanonicalChapterForReader(
            resolveChapterContent = resolver,
            canonicalChapterRepository = chapters,
            canonicalReadingRepository = reading,
            canonicalDownloadRepository = downloads,
            canonicalDownloadGateway = object : CanonicalDownloadGateway {
                override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false

                override suspend fun isArtifactAvailable(artifact: CanonicalDownloadArtifact): Boolean =
                    downloadArtifactAvailable
            },
            chapterContentPreparer = preparer,
            structuredDiagnostics = NoOpStructuredDiagnosticRecorder,
            resolveMangaAllSelectedChapter = mangaAllSource,
            resolveProviderChapterReading = providerReader,
        )
        return Fixture(prepare, reading, preparer, downloads, downloadArtifactAvailable)
    }

    private data class Fixture(
        val prepare: PrepareCanonicalChapterForReader,
        val reading: FakeCanonicalReadingRepository,
        val preparer: FakeChapterContentPreparer,
        val downloads: FakeCanonicalDownloadRepository,
        val downloadArtifactAvailable: Boolean,
    )

    private fun provider(vararg options: ContentOption): ContentProvider = object : ContentProvider {
        override val addonId = options.first().addonId

        override suspend fun resolve(
            canonicalTitleId: String,
            canonicalChapterId: String,
        ): Result<List<ContentOption>> = Result.success(options.toList())
    }

    private fun option(addon: String) = ContentOption(
        key = addon + ":chapter-1",
        canonicalChapterId = "chapter-1",
        addonId = AddonId(addon),
        language = "en",
        scanlationGroup = "Group",
        releaseDate = 100L,
        delivery = ContentDelivery.Mihon(
            sourceId = 7L,
            mangaId = 20L,
            chapterId = 30L,
        ),
    )

    private class FakeAddonRegistry(
        private val providers: List<ContentProvider>,
    ) : AddonRegistry {
        override fun contentProviders(): List<ContentProvider> = providers
        override fun chapterProbeProviders(): List<ChapterProbeProvider> = emptyList()
    }

    private class FakeContentPreferenceRepository(
        private var preference: ContentPreference?,
    ) : ContentPreferenceRepository {
        override suspend fun get(canonicalTitleId: String): ContentPreference? =
            preference?.takeIf { it.canonicalTitleId == canonicalTitleId }

        override fun observe(canonicalTitleId: String): Flow<ContentPreference?> =
            MutableStateFlow(preference?.takeIf { it.canonicalTitleId == canonicalTitleId })

        override suspend fun upsert(preference: ContentPreference) {
            this.preference = preference
        }

        override suspend fun delete(canonicalTitleId: String) {
            if (preference?.canonicalTitleId == canonicalTitleId) preference = null
        }
    }

    private class FakeCanonicalChapterRepository(chapterOverride: CanonicalChapter?) : CanonicalChapterRepository {
        private val chapter = chapterOverride ?: CanonicalChapter(
            id = "chapter-1",
            canonicalTitleId = "title-1",
            displayNumber = "1",
            type = CanonicalChapterType.REGULAR,
            baseNumber = 1,
            confidence = 1.0,
            createdAt = 1L,
            updatedAt = 1L,
        )

        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<CanonicalChapter> =
            listOf(chapter).filter { it.canonicalTitleId == canonicalTitleId }

        override fun observeByCanonicalTitleId(canonicalTitleId: String): Flow<List<CanonicalChapter>> =
            MutableStateFlow(listOf(chapter).filter { it.canonicalTitleId == canonicalTitleId })

        override suspend fun getById(id: String): CanonicalChapter? = chapter.takeIf { it.id == id }

        override suspend fun getVariantBySourceIdentity(
            sourceId: Long,
            sourceChapterId: String,
        ): ChapterVariant? = null

        override suspend fun getVariantsByCanonicalChapterId(canonicalChapterId: String): List<ChapterVariant> =
            emptyList()

        override suspend fun getVariantsBySourceMappingId(sourceMappingId: String): List<ChapterVariant> =
            emptyList()

        override suspend fun upsert(chapter: CanonicalChapter) = Unit
        override suspend fun upsertVariant(variant: ChapterVariant) = Unit
        override suspend fun upsertBatch(
            chapters: List<CanonicalChapter>,
            variants: List<ChapterVariant>,
        ) = Unit
    }

    private class FakeCanonicalDownloadRepository(
        var artifact: CanonicalDownloadArtifact?,
    ) : CanonicalDownloadRepository {
        override suspend fun get(canonicalChapterId: String): CanonicalDownloadArtifact? =
            artifact?.takeIf { it.canonicalChapterId == canonicalChapterId }

        override suspend fun upsert(artifact: CanonicalDownloadArtifact) {
            this.artifact = artifact
        }

        override suspend fun delete(canonicalChapterId: String) {
            if (artifact?.canonicalChapterId == canonicalChapterId) artifact = null
        }

        override suspend fun deleteOriginMetadata(addonId: AddonId) = Unit
    }

    private class FakeCanonicalReadingRepository : CanonicalReadingRepository {
        var progress: CanonicalChapterProgress? = null

        override suspend fun getProgress(canonicalChapterId: String): CanonicalChapterProgress? =
            progress?.takeIf { it.canonicalChapterId == canonicalChapterId }

        override fun observeProgress(canonicalChapterId: String): Flow<CanonicalChapterProgress?> =
            MutableStateFlow(progress?.takeIf { it.canonicalChapterId == canonicalChapterId })

        override suspend fun getProgressByCanonicalTitleId(
            canonicalTitleId: String,
        ): List<CanonicalChapterProgress> = listOfNotNull(progress)

        override suspend fun upsertProgress(progress: CanonicalChapterProgress) {
            this.progress = progress
        }

        override suspend fun getHistory(canonicalChapterId: String): CanonicalChapterHistory? = null
        override suspend fun recordHistory(update: CanonicalChapterHistoryUpdate) = Unit

        override suspend fun recordCheckpoint(
            progress: CanonicalChapterProgress,
            history: CanonicalChapterHistoryUpdate?,
        ) {
            this.progress = progress
        }
    }

    private class FakeChapterContentPreparer : ChapterContentPreparer {
        var calls = 0
        var lastOption: ContentOption? = null
        var lastProgress: CanonicalChapterProgress? = null

        override suspend fun prepare(
            option: ContentOption,
            progress: CanonicalChapterProgress?,
        ): Result<PreparedChapterContent> {
            calls++
            lastOption = option
            lastProgress = progress
            return Result.success(
                PreparedChapterContent.MihonOperational(
                    mangaId = 20L,
                    chapterId = 30L,
                    sourceId = 7L,
                ),
            )
        }
    }
}
