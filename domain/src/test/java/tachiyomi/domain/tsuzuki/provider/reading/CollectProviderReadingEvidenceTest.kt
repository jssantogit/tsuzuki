package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.PersistedChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticErrorCategory
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCanonicalAuthorState
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCanonicalCreditBasis
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderDetailOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderEditionQualification
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderLookupDecision
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderWorkVerification
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSourceScheduleReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.interactor.ResolveCanonicalMetadata
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderDescriptor
import tachiyomi.domain.tsuzuki.provider.ProviderFacetRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderPermissionSet
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.ProviderVersion
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository

class CollectProviderReadingEvidenceTest {

    private val providerId = ProviderId("app.tsuzuki.mangafire")
    private val canonicalTitle = CanonicalTitle(
        id = "title-1",
        displayTitle = "Dandadan",
        identityState = CanonicalIdentityState.RESOLVED,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun `opt-in lookup failures preserve HTTP challenge instead of generic error`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Failure(
                        ProviderError(
                            code = ProviderErrorCode.SOURCE_READ_ERROR,
                            retryable = true,
                            sourceFailureCode = ProviderLookupFailureCode.CHALLENGE_BLOCKED,
                            httpStatus = 403,
                        ),
                    )
                },
                chaptersHandler = { error("Failed lookup must never request chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        val failure = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome == DiagnosticOutcome.FAILED
        }
        failure.attributes["error_category"] shouldBe DiagnosticAttributeValue.Code(DiagnosticErrorCategory.CAPTCHA)
        failure.attributes["http_status"] shouldBe DiagnosticAttributeValue.Number(403)
        (StructuredDiagnosticSanitizer.sanitize(failure) != null) shouldBe true
    }

    @Test
    fun `stalled provider chapters stop before deadline without reporting a complete empty inventory`() = runTest {
        val recorder = CapturingProviderDiagnostics()
        val bindings = MemoryBindingRepository()
        val neverCompletes = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("work-1", canonicalTitle.displayTitle, language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    neverCompletes.await()
                    error("unreachable")
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        // An outer test deadline proves the collector itself has a smaller budget.
        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }

        (result != null) shouldBe true
        result!!.complete shouldBe false
        // A selected, persisted binding still exists when chapter page 1 times out.
        result.bindingCount shouldBe 1
        result.evidence shouldBe emptyList()
        result.snapshots shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id).shouldHaveSize(1)
        val timedOut = recorder.events.single {
            it.stage == DiagnosticStage.READ && it.outcome == DiagnosticOutcome.TIMEOUT
        }
        (StructuredDiagnosticSanitizer.sanitize(timedOut) != null) shouldBe true
        val summary = recorder.events.single {
            it.stage == DiagnosticStage.SUMMARY && it.outcome != DiagnosticOutcome.STARTED
        }
        summary.outcome shouldBe DiagnosticOutcome.PARTIAL
        summary.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(false)
        summary.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(1)
        recorder.events.none { it.outcome == DiagnosticOutcome.CANCELLED } shouldBe true
    }

    @Test
    fun `page progress survives next page timeout as sanitized counts not canonical evidence`() = runTest {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val neverCompletes = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    if (request.cursor == null) {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                                nextCursor = ProviderCursor("more"),
                            ),
                        )
                    } else {
                        neverCompletes.await()
                        error("unreachable")
                    }
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }
        (result != null) shouldBe true
        result!!.complete shouldBe false
        result.evidence shouldBe emptyList()
        result.snapshots shouldBe emptyList()
        result.partialEvidence.map { it.externalChapterKey } shouldBe listOf("chapter-one")
        result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
        val page = recorder.events.single { it.name == DiagnosticEventName.PROVIDER_READING_PAGE }
        page.stage shouldBe DiagnosticStage.READ
        page.outcome shouldBe DiagnosticOutcome.PARTIAL
        page.attributes["page_count"] shouldBe DiagnosticAttributeValue.Number(1)
        page.attributes["observation_count"] shouldBe DiagnosticAttributeValue.Number(1)
        val sanitized = StructuredDiagnosticSanitizer.sanitize(page)
        (sanitized != null) shouldBe true
        recorder.events.any {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.READ && it.outcome == DiagnosticOutcome.TIMEOUT
        } shouldBe true
        val attempts = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT }
        attempts.map { it.outcome } shouldBe listOf(
            DiagnosticOutcome.STARTED,
            DiagnosticOutcome.SUCCEEDED,
            DiagnosticOutcome.STARTED,
            DiagnosticOutcome.TIMEOUT,
        )
        attempts.last().attributes["page_index"] shouldBe DiagnosticAttributeValue.Number(2)
        (StructuredDiagnosticSanitizer.sanitize(attempts.last()) != null) shouldBe true
    }

    @Test
    fun `cancelled lookup closes its attempt without claiming a chapter read`() = runTest {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val lookupStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    lookupStarted.complete(Unit)
                    neverCompletes.await()
                    error("unreachable")
                },
                chaptersHandler = { error("Cancelled lookup must not request chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val job = launch { collector.execute(canonicalTitle.id) }
        lookupStarted.await()
        job.cancelAndJoin()

        val attempts = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT }
        attempts.map { it.outcome } shouldBe listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.CANCELLED)
        attempts.last().stage shouldBe DiagnosticStage.LOOKUP
        (StructuredDiagnosticSanitizer.sanitize(attempts.last()) != null) shouldBe true
        recorder.events.none {
            it.stage == DiagnosticStage.READ && it.outcome == DiagnosticOutcome.CANCELLED
        } shouldBe true
    }

    @Test
    fun `cancelled publication reports collected evidence without claiming persistence`() = runTest {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val publicationStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("main", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val job = launch {
            collector.executeProgressively(canonicalTitle.id) { collected ->
                collected.snapshots.sumOf { it.evidence.size } shouldBe 1
                publicationStarted.complete(Unit)
                neverCompletes.await()
                collected
            }
        }
        publicationStarted.await()
        job.cancelAndJoin()

        val event = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_TARGET_PUBLICATION &&
                it.stage == DiagnosticStage.PERSIST && it.outcome == DiagnosticOutcome.CANCELLED
        }
        event.attributes["observation_count"] shouldBe DiagnosticAttributeValue.Number(1)
        event.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(false)
        (StructuredDiagnosticSanitizer.sanitize(event) != null) shouldBe true
    }

    @Test
    fun `provider registration revocation prevents queued facets from starting and publishing`() = runTest {
        val initial = registry(facets = setOf("en", "es", "pt", "pt-br")).providers()
        var enabled = true
        val mutableRegistry = DefaultProviderRegistry(registrations = {
            if (enabled) initial else emptyList()
        })
        val bothStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var starts = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = mutableRegistry,
            gateway = gateway(
                lookupHandler = {
                    starts++
                    if (starts == 2) bothStarted.complete(Unit)
                    release.await()
                    ProviderCallResult.Failure(ProviderError(ProviderErrorCode.UNAVAILABLE, false))
                },
                chaptersHandler = { error("Revoked provider must not read chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val publications = mutableListOf<ProviderReadingEvidenceCollection>()
        var result: ProviderReadingEvidenceCollection? = null
        val job = launch {
            result = collector.executeProgressively(canonicalTitle.id) {
                publications += it
                it
            }
        }

        bothStarted.await()
        enabled = false
        release.complete(Unit)
        job.join()

        starts shouldBe 2
        publications.size shouldBe 4
        publications.all {
            !it.complete && it.snapshots.isEmpty() && it.partialEvidence.isEmpty() && it.cursorProgress.isEmpty()
        } shouldBe true
        result?.complete shouldBe false
    }

    @Test
    fun `cancelled queued facets are distinguished from started provider requests`() = runTest {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val bothStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Unit>()
        var starts = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(facets = setOf("en", "pt-br", "pt", "es")),
            gateway = gateway(
                lookupHandler = {
                    starts++
                    if (starts == 2) bothStarted.complete(Unit)
                    neverCompletes.await()
                    error("unreachable")
                },
                chaptersHandler = { error("No lookup completed") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val job = launch { collector.execute(canonicalTitle.id) }
        bothStarted.await()
        job.cancelAndJoin()

        val facetWaits = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_TARGET_ADMISSION &&
                it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.FACET_PERMIT_WAIT)
        }
        facetWaits.count { it.outcome == DiagnosticOutcome.STARTED } shouldBe 4
        facetWaits.count { it.outcome == DiagnosticOutcome.SUCCEEDED } shouldBe 2
        facetWaits.count { it.outcome == DiagnosticOutcome.CANCELLED } shouldBe 2
        val admitted = facetWaits.filter { it.outcome == DiagnosticOutcome.SUCCEEDED }
            .map { it.attributes["requested_language"] }.toSet()
        val cancelled = facetWaits.filter { it.outcome == DiagnosticOutcome.CANCELLED }
            .map { it.attributes["requested_language"] }.toSet()
        admitted.intersect(cancelled) shouldBe emptySet()
        facetWaits.forEach { (StructuredDiagnosticSanitizer.sanitize(it) != null) shouldBe true }
        starts shouldBe 2
    }

    @Test
    fun `detailed capture records bounded MangaFire page sample and chapter number range`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("main", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation("1595", "Chapter 1.5", rawNumber = 1.5),
                                ProviderChapterObservation("1598", "Chapter 2", rawNumber = 2.0),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)

        result.evidence.shouldHaveSize(2)
        val attempts = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT }
        attempts.shouldHaveSize(2)
        attempts[0].outcome shouldBe DiagnosticOutcome.STARTED
        attempts[1].outcome shouldBe DiagnosticOutcome.SUCCEEDED
        attempts[0].attributes["page_index"] shouldBe DiagnosticAttributeValue.Number(1)
        attempts[1].attributes["item_count"] shouldBe DiagnosticAttributeValue.Number(2)
        attempts.forEach { attempt ->
            val safe = StructuredDiagnosticSanitizer.sanitize(attempt)
            safe?.attributes?.get(DiagnosticAttribute.REQUESTED_LANGUAGE) shouldBe DiagnosticAttributeValue.Text("en")
        }
        val page = recorder.events.single { it.name == DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL }
        page.attributes["page_index"] shouldBe DiagnosticAttributeValue.Number(1)
        page.attributes["item_count"] shouldBe DiagnosticAttributeValue.Number(2)
        page.attributes["chapter_number_min_milli"] shouldBe DiagnosticAttributeValue.Number(1500)
        page.attributes["chapter_number_max_milli"] shouldBe DiagnosticAttributeValue.Number(2000)
        page.attributes["provider_chapter_first_id"] shouldBe DiagnosticAttributeValue.Text("1595")
        page.attributes["provider_chapter_last_id"] shouldBe DiagnosticAttributeValue.Text("1598")
        (StructuredDiagnosticSanitizer.sanitize(page) != null) shouldBe true
    }

    @Test
    fun `unique exact lookup creates binding and returns provider chapter evidence`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        var lookupCalls = 0
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    lookupCalls++
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "dandadan-1",
                                    title = "Dandadan",
                                    aliases = listOf("Dan Da Dan"),
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "chapter-1",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.shouldHaveSize(1)
        result.evidence.single().canonicalTitleId shouldBe canonicalTitle.id
        result.evidence.single().externalChapterKey shouldBe "chapter-1"
        result.evidence.single().observedAt shouldBe 42L
        bindings.get(canonicalTitle.id, providerId, "en")?.ref?.externalWorkId shouldBe "dandadan-1"
        lookupCalls shouldBe 1
    }

    @Test
    fun `automatic lookup tries active integration English title when canonical romaji has no exact match`(): Unit =
        runBlocking {
            val nanatsu = canonicalTitle.copy(displayTitle = "Nanatsu no Taizai")
            val names = object : TitleNameObservationRepository {
                override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> = listOf(
                    TitleNameObservation(
                        canonicalTitleId = nanatsu.id,
                        provider = "mal",
                        sourceKey = "english",
                        value = "The Seven Deadly Sins",
                        updatedAt = 42L,
                    ),
                )
                override suspend fun upsert(observation: TitleNameObservation) = error("not used")
            }
            val integrations = mockk<IntegrationRegistry>(relaxed = true)
            every {
                integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
            } returns true
            val queries = mutableListOf<String>()
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(nanatsu),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = { request ->
                        val query = request.titles.single()
                        queries += query
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = if (query == "The Seven Deadly Sins") {
                                    listOf(ProviderWorkCandidate("seven-deadly-sins", query, language = "en"))
                                } else {
                                    emptyList()
                                },
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderChapterObservation("source-chapter-one", "Ch. 1")),
                                nextCursor = null,
                            ),
                        )
                    },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
            )
            val result = collector.execute(nanatsu.id)

            queries shouldBe listOf("Nanatsu no Taizai", "The Seven Deadly Sins")
            result.evidence.map { it.externalChapterKey } shouldBe listOf("source-chapter-one")
            bindings.getByTitle(nanatsu.id).single().ref.externalWorkId shouldBe "seven-deadly-sins"
            bindings.getByTitle(nanatsu.id).single().verification shouldBe ProviderBindingVerification.EXACT

            every {
                integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
            } returns false
            val revokedQueries = mutableListOf<String>()
            val revokedCollector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(nanatsu),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = { request ->
                        revokedQueries += request.titles.single()
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    },
                    chaptersHandler = { error("No binding must be created without consented aliases") },
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 43L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
            )
            revokedCollector.execute(nanatsu.id).evidence shouldBe emptyList()
            revokedQueries shouldBe listOf("Nanatsu no Taizai")
        }

    @Test
    fun `MangaAll lookup can use a fourth consented title without expanding other providers`(): Unit = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> =
                (1..5).map { index ->
                    TitleNameObservation(canonicalTitleId, "mal", "alias", "Alternate $index", 42L)
                }

            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true
        suspend fun attempted(provider: ProviderId): List<String> {
            val queries = mutableListOf<String>()
            CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = provider),
                gateway = gateway(
                    lookupHandler = { request ->
                        queries += request.titles.single()
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    },
                    chaptersHandler = { error("No candidate was returned") },
                    expectedProviderId = provider,
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
            ).execute(canonicalTitle.id)
            return queries
        }

        attempted(mangaAll) shouldBe listOf(
            canonicalTitle.displayTitle,
            "Alternate 1",
            "Alternate 2",
            "Alternate 3",
            "Alternate 4",
            "Alternate 5",
        )
        attempted(providerId) shouldBe listOf(canonicalTitle.displayTitle, "Alternate 1", "Alternate 2")
    }

    @Test
    fun `MangaAll incomplete lookup can try another title but never auto bind from it`(): Unit = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val alternate = "Another title"
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> =
                listOf(TitleNameObservation(canonicalTitleId, "mal", "english", alternate, 42L))

            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true
        val queries = mutableListOf<String>()
        val bindings = MemoryBindingRepository()
        val result = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    val query = request.titles.single()
                    queries += query
                    val page = if (query == alternate) {
                        ProviderPage(listOf(ProviderWorkCandidate("mangadot:317", alternate)), nextCursor = null)
                    } else {
                        ProviderPage(
                            emptyList<ProviderWorkCandidate>(),
                            nextCursor = ProviderCursor("page-${queries.size}"),
                        )
                    }
                    ProviderCallResult.Success(page)
                },
                chaptersHandler = { error("An incomplete edition search cannot publish inventory") },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            titleNameObservationRepository = names,
            integrationRegistry = integrations,
        ).execute(canonicalTitle.id)

        queries.last() shouldBe alternate
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        result.snapshots shouldBe emptyList()
    }

    @Test
    fun `single exact MangaAll title with verified conflicting creator never binds`(): Unit = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Verified Writer"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val result = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderWorkCandidate(
                                    "mangadex:11111111-2222-4333-8444-555555555555",
                                    canonicalTitle.displayTitle,
                                    authors = listOf("Different Writer"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("An exact title cannot override independent creator conflict") },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        ).execute(canonicalTitle.id)

        result.complete shouldBe false
        result.bindingCount shouldBe 0
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        result.snapshots shouldBe emptyList()
    }

    @Test
    fun `stored contradictory association blocks collection even for a confirmed binding`(): Unit = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(mangaAll, "en", "mangadot:317")
        val associations = MemoryWorkSourceAssociationRepository()
        associations.observe(
            ProviderWorkSourceAssociation(
                canonicalTitle.id,
                ref,
                ProviderWorkVerification.AUTHOR_CONFLICT,
                ProviderSourceEditionQualification.UNRESOLVED,
                42L,
            ),
        )
        val bindings = MemoryBindingRepository()
        bindings.upsert(
            ProviderReadingBinding(
                id = "binding-existing",
                canonicalTitleId = canonicalTitle.id,
                ref = ref,
                verification = ProviderBindingVerification.USER_CONFIRMED,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        var calls = 0
        val result = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = {
                    calls++
                    error("Existing contradictory binding must not trigger discovery")
                },
                chaptersHandler = {
                    calls++
                    error("Contradictory source must not publish chapter evidence")
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            workSourceAssociationRepository = associations,
        ).execute(canonicalTitle.id)

        calls shouldBe 0
        result.complete shouldBe false
        result.snapshots shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id).single().ref shouldBe ref
    }

    @Test
    fun `fresh verified credits recover the same previously contradicted binding`() = runBlocking<Unit> {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(provider, "en", "mangadex:11111111-2222-4333-8444-555555555555")
        val associations = MemoryWorkSourceAssociationRepository()
        associations.observe(
            ProviderWorkSourceAssociation(
                canonicalTitle.id,
                ref,
                ProviderWorkVerification.AUTHOR_CONFLICT,
                ProviderSourceEditionQualification.UNRESOLVED,
                1L,
            ),
        )
        val bindings = MemoryBindingRepository()
        val binding = ProviderReadingBinding(
            id = "existing",
            canonicalTitleId = canonicalTitle.id,
            ref = ref,
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        bindings.upsert(binding)
        val id = IntegrationId("mal")
        val resolver = mockk<ResolveCanonicalMetadata>()
        coEvery { resolver.cached(canonicalTitle.id) } returns ResolvedMetadata(
            authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
            externalIds = mapOf(id to "mal-verified"),
        )
        var reads = 0
        var corrected = false
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = provider, versionCode = 11L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    ref.externalWorkId,
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf(if (corrected) "Arakawa Hiromu" else "Different Creator"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    it.binding shouldBe ref
                    reads++
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    "Chapter 1",
                                    1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = provider,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataResolver = resolver,
            workSourceAssociationRepository = associations,
        )
        collector.execute(canonicalTitle.id).snapshots shouldBe emptyList()
        reads shouldBe 0
        corrected = true
        collector.execute(canonicalTitle.id).snapshots.shouldHaveSize(1)
        reads shouldBe 1
        bindings.getByTitle(canonicalTitle.id).single() shouldBe binding
        associations.get(ref)?.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
    }

    @Test
    fun `blocked preferred binding never prevents independently corroborated alternatives`() = runTest {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val blockedRef = ProviderBindingRef(provider, "en", "mangadex:11111111-2222-4333-8444-555555555555")
        val alternativeRef = ProviderBindingRef(provider, "en", "atsumaru:fixture")
        val blocked = ProviderReadingBinding(
            id = "blocked-preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = blockedRef,
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val owner = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), owner, externalId = "verified"),
                externalIds = mapOf(owner to "verified"),
            ),
            refreshedAt = 42L,
        )
        for (stalled in listOf(false, true)) {
            val bindings = MemoryBindingRepository().apply { upsert(blocked) }
            val associations = MemoryWorkSourceAssociationRepository()
            associations.observe(
                ProviderWorkSourceAssociation(
                    canonicalTitle.id,
                    blockedRef,
                    ProviderWorkVerification.AUTHOR_CONFLICT,
                    ProviderSourceEditionQualification.UNRESOLVED,
                    1L,
                ),
            )
            var lookups = 0
            val requests = mutableListOf<ProviderBindingRef>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = provider, versionCode = 16L),
                gateway = gateway(
                    lookupHandler = {
                        if (++lookups == 1 && stalled) kotlinx.coroutines.delay(60_000)
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        blockedRef.externalWorkId,
                                        "Dandadan",
                                        authors = listOf("Different Creator"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                    ),
                                    ProviderWorkCandidate(
                                        alternativeRef.externalWorkId,
                                        "Dandadan",
                                        language = "en",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { request ->
                        requests += request.binding
                        request.binding shouldBe alternativeRef
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "atsumaru:fixture:chapter1",
                                        "Chapter 1",
                                        1.0,
                                        language = "en",
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    expectedProviderId = provider,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = associations,
            )

            val result = collector.execute(canonicalTitle.id)
            requests shouldBe listOf(alternativeRef)
            result.complete shouldBe false
            result.snapshots shouldBe emptyList()
            result.partialEvidence.single().externalChapterKey shouldBe "atsumaru:fixture:chapter1"
            bindings.getByTitle(canonicalTitle.id) shouldBe listOf(blocked)
            associations.get(blockedRef)?.workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
            associations.get(alternativeRef)?.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
        }
    }

    @Test
    fun `existing available binding is reused without lookup`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val bindings = MemoryBindingRepository()
        bindings.upsert(
            ProviderReadingBinding(
                id = "binding-existing",
                canonicalTitleId = canonicalTitle.id,
                ref = ProviderBindingRef(providerId, "en", "dandadan-1"),
                verification = ProviderBindingVerification.EXACT,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        var lookupCalls = 0
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    lookupCalls++
                    error("existing binding must be reused")
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("chapter-2", "Chapter 2")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 2L },
            diagnostics = recorder,
        )

        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.single().externalChapterKey shouldBe "chapter-2"
        lookupCalls shouldBe 0
        val reused = recorder.events.single { it.name == DiagnosticEventName.PROVIDER_READING_BINDING }
        reused.outcome shouldBe DiagnosticOutcome.REUSED
        reused.attributes["provider_work_id"] shouldBe DiagnosticAttributeValue.Text("dandadan-1")
        (StructuredDiagnosticSanitizer.sanitize(reused) != null) shouldBe true
    }

    @Test
    fun `creator attestation auto binds only the uniquely corroborated source identity`(): Unit = runBlocking {
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                externalIds = mapOf(id to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        val resolver = mockk<ResolveCanonicalMetadata>()
        coEvery { resolver.cached(canonicalTitle.id) } returns ResolvedMetadata(
            authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
            externalIds = mapOf(id to "mal-verified"),
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "verified-work",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                ),
                                ProviderWorkCandidate(
                                    "different-work",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Different Creator"),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    it.binding.externalWorkId shouldBe "verified-work"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("one", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            canonicalMetadataResolver = resolver,
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.shouldHaveSize(1)
        bindings.getByTitle(canonicalTitle.id).single().ref.externalWorkId shouldBe "verified-work"
        recorder.events.last {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.LOOKUP
        }.attributes["lookup_decision"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderLookupDecision.AUTHOR_CORROBORATED,
        )
        coVerify(exactly = 1) { resolver.cached(canonicalTitle.id) }
        coVerify(exactly = 0) { resolver.resolveReadingIdentity(canonicalTitle.id) }
        recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }.attributes["provider_canonical_author_state"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalAuthorState.VERIFIED_CACHED,
        )
    }

    @Test
    fun `verified artist credit corroborates manga source creator without replacing its edition`(): Unit = runBlocking {
        // Published Akame ga Kill! credits the story to Takahiro and art to
        // Tetsuya Tashiro. The source may expose either role as "authors".
        // Both fields must be independently tied to this canonical work.
        val title = canonicalTitle.copy(displayTitle = "Akame ga Kill!")
        val mal = IntegrationId("mal")
        val mu = IntegrationId("mangaupdates")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Takahiro"), mal, externalId = "mal-work"),
                artists = ProvenancedMetadata(listOf("Tetsuya Tashiro"), mu, externalId = "mu-work"),
                externalIds = mapOf(mal to "mal-work", mu to "mu-work"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "creator-verified",
                                    title.displayTitle,
                                    language = "en",
                                    authors = listOf("Tashiro Tetsuya"),
                                ),
                                ProviderWorkCandidate(
                                    "unrelated",
                                    title.displayTitle,
                                    language = "en",
                                    authors = listOf("Other Creator"),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    it.binding.externalWorkId shouldBe "creator-verified"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            diagnostics = recorder,
        )

        val result = collector.execute(title.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.single().externalChapterKey shouldBe "chapter-one"
        bindings.getByTitle(title.id).single().ref.externalWorkId shouldBe "creator-verified"
        val start = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }
        start.attributes["provider_canonical_credit_basis"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalCreditBasis.AUTHOR_AND_ARTIST,
        )
        (StructuredDiagnosticSanitizer.sanitize(start) != null) shouldBe true
    }

    @Test
    fun `artist credit with foreign external identity cannot disambiguate source works`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Akame ga Kill!")
        val mal = IntegrationId("mal")
        val mu = IntegrationId("mangaupdates")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Takahiro"), mal, externalId = "mal-work"),
                artists = ProvenancedMetadata(listOf("Tetsuya Tashiro"), mu, externalId = "different-work"),
                externalIds = mapOf(mal to "mal-work", mu to "mu-work"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "unverified-artist",
                                    title.displayTitle,
                                    language = "en",
                                    authors = listOf("Tashiro Tetsuya"),
                                ),
                                ProviderWorkCandidate(
                                    "unrelated",
                                    title.displayTitle,
                                    language = "en",
                                    authors = listOf("Another Author"),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Unverified artist must not request chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            diagnostics = recorder,
        )
        val result = collector.execute(title.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(title.id) shouldBe emptyList()
        val start = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }
        start.attributes["provider_canonical_credit_basis"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalCreditBasis.AUTHOR_ONLY,
        )
        (StructuredDiagnosticSanitizer.sanitize(start) != null) shouldBe true
    }

    @Test
    fun `Ao no Hako serialized and oneshot remain ambiguous with same verified illustrator`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Ao no Hako")
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                artists = ProvenancedMetadata(listOf("Kouji Miura"), id, externalId = "ao-series"),
                externalIds = mapOf(id to "ao-series"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "serial-identity",
                                    title.displayTitle,
                                    language = "en",
                                    authors = listOf("Miura Kouji"),
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 200,
                                ),
                                ProviderWorkCandidate(
                                    "oneshot-identity",
                                    "Blue Box (Oneshot)",
                                    aliases = listOf(title.displayTitle),
                                    language = "en",
                                    authors = listOf("Kouji Miura"),
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Shared creator cannot resolve series vs oneshot chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            diagnostics = recorder,
        )
        val result = collector.execute(title.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(title.id) shouldBe emptyList()
        val start = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }
        start.attributes["provider_canonical_credit_basis"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalCreditBasis.ARTIST_ONLY,
        )
        (StructuredDiagnosticSanitizer.sanitize(start) != null) shouldBe true
    }

    @Test
    fun `changed bibliographic anchor during lookup cannot create a new reading binding`() = runTest {
        var anchor = ExternalIdentity(canonicalTitle.id, "mal", "original", true, 1L)
        val repository = object : CanonicalTitleRepository by titleRepository(canonicalTitle) {
            override suspend fun getExternalIdentities(canonicalTitleId: String) = listOf(anchor)
        }
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = repository,
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    anchor = anchor.copy(externalId = "other")
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("work", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Obsolete lookup must not authorize chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = collector.execute(canonicalTitle.id)

        result.complete shouldBe false
        result.evidence shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `changed bibliographic anchor during chapter request cannot publish inventory or cursor`() = runTest {
        var anchor = ExternalIdentity(canonicalTitle.id, "mal", "original", true, 1L)
        val repository = object : CanonicalTitleRepository by titleRepository(canonicalTitle) {
            override suspend fun getExternalIdentities(canonicalTitleId: String) = listOf(anchor)
        }
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = repository,
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("work", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    anchor = anchor.copy(externalId = "other")
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("one", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val publications = mutableListOf<ProviderReadingEvidenceCollection>()
        val result = collector.executeProgressively(canonicalTitle.id) {
            publications += it
            it
        }

        result.complete shouldBe false
        result.evidence shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        result.cursorProgress shouldBe emptyList()
        publications.all { it.snapshots.isEmpty() && it.partialEvidence.isEmpty() } shouldBe true
    }

    @Test
    fun `preferred binding made unavailable during chapter request cannot publish old inventory`() = runTest {
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderWorkCandidate("work", "Dandadan", language = "en")),
                            null,
                        ),
                    )
                },
                chaptersHandler = {
                    val selected = bindings.getByTitle(canonicalTitle.id).single()
                    bindings.markUnavailable(selected.id, 43L)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation("chapter-1", "Chapter 1")),
                            null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe false
        result.snapshots shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        result.cursorProgress shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id).single().availability shouldBe ProviderBindingAvailability.UNAVAILABLE
    }

    @Test
    fun `cold metadata cache obtains verified authors before selecting source identity`(): Unit = runBlocking {
        assertMetadataRecovery(null)
    }

    @Test
    fun `code18 partial cache recovers missing same record credit without accepting foreign provenance`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val mal = IntegrationId("mal")
        val nativeId = "mal-verified"
        val cached = ResolvedMetadata(
            authors = ProvenancedMetadata(listOf("Verified Writer"), mal, externalId = nativeId),
            externalIds = mapOf(mal to nativeId),
        )
        val freshArtist = ProvenancedMetadata(listOf("Verified Artist"), mal, externalId = nativeId)
        val candidate = ProviderWorkCandidate(
            externalWorkId = "mangafire:verified-work",
            title = canonicalTitle.displayTitle,
            language = "en",
            authors = listOf("Verified Artist"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
        )
        for ((fresh, sourceCreator, expectArtist) in listOf(
            Triple(cached.copy(authors = null, artists = freshArtist), "Verified Artist", true),
            Triple(cached.copy(artists = freshArtist), "Verified Artist", true),
            Triple(cached.copy(artists = freshArtist.copy(externalId = "foreign")), "Verified Artist", false),
            Triple(cached.copy(artists = freshArtist, externalIds = mapOf(mal to "foreign")), "Verified Artist", false),
            Triple(null, "Verified Artist", false),
            Triple(null, "Verified Writer", false),
        )) {
            val expected = expectArtist || sourceCreator == "Verified Writer"
            val resolver = mockk<ResolveCanonicalMetadata>()
            coEvery { resolver.cached(canonicalTitle.id) } returns cached
            coEvery { resolver.resolveReadingIdentity(canonicalTitle.id) } returns if (fresh != null) {
                Result.success(fresh)
            } else {
                Result.failure(IllegalStateException("Supplemental staff unavailable"))
            }
            val reads = mutableListOf<ProviderBindingRef>()
            val recorder = CapturingProviderDiagnostics(captureActive = true)
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 18L),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(listOf(candidate.copy(authors = listOf(sourceCreator))), null),
                        )
                    },
                    chaptersHandler = { request ->
                        reads += request.binding
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangafire:chapter-one",
                                        "Chapter 1",
                                        1.0,
                                        language = "en",
                                    ),
                                ),
                                null,
                            ),
                        )
                    },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataResolver = resolver,
                workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
                diagnostics = recorder,
            )
            val result = collector.execute(canonicalTitle.id)
            reads.isNotEmpty() shouldBe expected
            (result.evidence + result.partialEvidence).isNotEmpty() shouldBe expected
            coVerify(exactly = 1) { resolver.resolveReadingIdentity(canonicalTitle.id) }
            val summary = recorder.events.single {
                it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                    it.stage == DiagnosticStage.SUMMARY &&
                    it.outcome == DiagnosticOutcome.STARTED
            }
            summary.attributes["provider_canonical_credit_basis"] shouldBe DiagnosticAttributeValue.Code(
                if (expectArtist) {
                    DiagnosticProviderCanonicalCreditBasis.AUTHOR_AND_ARTIST
                } else {
                    DiagnosticProviderCanonicalCreditBasis.AUTHOR_ONLY
                },
            )
        }
    }

    @Test
    fun `cached missing credits recover through the normal metadata resolver`(): Unit = runBlocking {
        assertMetadataRecovery(ResolvedMetadata())
    }

    @Test
    fun `cached foreign creator provenance cannot prevent metadata recovery`(): Unit = runBlocking {
        val provider = IntegrationId("mal")
        assertMetadataRecovery(
            ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Other Writer"), provider, externalId = "foreign"),
                externalIds = mapOf(provider to "mal-verified"),
            ),
        )
    }

    @Test
    fun `cached MangaUpdates staff is revalidated when a historical Kitsu crosswalk coexists`(): Unit = runBlocking {
        val mu = IntegrationId("mangaupdates")
        val kitsu = IntegrationId("kitsu")
        assertMetadataRecovery(
            cached = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Other Writer"), mu, externalId = "145982"),
                externalIds = mapOf(mu to "145982", kitsu to "40740"),
            ),
            identities = listOf(
                ExternalIdentity(canonicalTitle.id, mu.value, "145982", true, 1L),
                ExternalIdentity(canonicalTitle.id, kitsu.value, "40740", true, 1L),
            ),
        )
    }

    private suspend fun assertMetadataRecovery(
        cached: ResolvedMetadata?,
        identities: List<ExternalIdentity> = emptyList(),
    ) {
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns null
        val resolver = mockk<ResolveCanonicalMetadata>()
        coEvery { resolver.cached(canonicalTitle.id) } returns cached
        coEvery { resolver.resolveReadingIdentity(canonicalTitle.id) } returns Result.success(
            ResolvedMetadata(
                authors = ProvenancedMetadata(
                    listOf("Hiromu Arakawa"),
                    metadataId,
                    externalId = "mal-verified",
                ),
                externalIds = mapOf(metadataId to "mal-verified"),
            ),
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle, identities),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "same-title-corroborated",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                ),
                                ProviderWorkCandidate(
                                    "same-title-other-author",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Other Writer"),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe "same-title-corroborated"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            canonicalMetadataResolver = resolver,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)

        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.single().externalChapterKey shouldBe "chapter-one"
        bindings.getByTitle(canonicalTitle.id).single().ref.externalWorkId shouldBe "same-title-corroborated"
        coVerify(exactly = 1) { resolver.cached(canonicalTitle.id) }
        coVerify(exactly = 1) { resolver.resolveReadingIdentity(canonicalTitle.id) }
        val authorEvent = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }
        authorEvent.attributes["provider_canonical_author_state"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalAuthorState.VERIFIED_FETCHED,
        )
        (StructuredDiagnosticSanitizer.sanitize(authorEvent) != null) shouldBe true
    }

    @Test
    fun `cold metadata with unverified author provenance never authorizes a source`(): Unit = runBlocking {
        assertMetadataRecoveryRejectsForeignCredits(null)
    }

    @Test
    fun `unverified cached credits remain untrusted if normal resolver cannot repair them`(): Unit = runBlocking {
        val provider = IntegrationId("mal")
        assertMetadataRecoveryRejectsForeignCredits(
            ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), provider, externalId = "unverified-work"),
                externalIds = mapOf(provider to "different-verified-work"),
            ),
        )
    }

    private suspend fun assertMetadataRecoveryRejectsForeignCredits(cached: ResolvedMetadata?) {
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns null
        val resolver = mockk<ResolveCanonicalMetadata>()
        coEvery { resolver.cached(canonicalTitle.id) } returns cached
        // The same provider supplied the author's name, but this snapshot
        // does NOT prove the referenced external identity belongs to the work.
        coEvery { resolver.resolveReadingIdentity(canonicalTitle.id) } returns Result.success(
            ResolvedMetadata(
                authors = ProvenancedMetadata(
                    listOf("Hiromu Arakawa"),
                    metadataId,
                    externalId = "unverified-work",
                ),
                externalIds = mapOf(metadataId to "different-verified-work"),
            ),
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "same-title-one",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                ),
                                ProviderWorkCandidate(
                                    "same-title-two",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Other Writer"),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Unverified author must not authorize any source chapter request") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            canonicalMetadataResolver = resolver,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)

        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        coVerify(exactly = 1) { resolver.cached(canonicalTitle.id) }
        coVerify(exactly = 1) { resolver.resolveReadingIdentity(canonicalTitle.id) }
        val authorEvent = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.SUMMARY &&
                it.outcome == DiagnosticOutcome.STARTED
        }
        authorEvent.attributes["provider_canonical_author_state"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderCanonicalAuthorState.UNVERIFIED_FETCHED,
        )
    }

    @Test
    fun `one corroborated readable source can recover an empty competing edition`(): Unit = runBlocking {
        val mal = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), mal, externalId = "mal-verified"),
                externalIds = mapOf(mal to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "fullmetal-readable",
                                    title = "Dandadan",
                                    authors = listOf("Arakawa Hiromu"),
                                    language = "en",
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 101,
                                    coverageMinMilli = 1000,
                                    coverageMaxMilli = 101000,
                                    coverageHasMore = true,
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "fullmetal-empty",
                                    title = "Dandadan",
                                    authors = listOf("Arakawa Hiromu"),
                                    language = "en",
                                    coverageOutcome = ProviderCoverageOutcome.EMPTY,
                                    coverageObservedCount = 0,
                                    coverageHasMore = false,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    it.binding.externalWorkId shouldBe "fullmetal-readable"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("chapter-1", "Chapter 1")),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.shouldHaveSize(1)
        bindings.getByTitle(canonicalTitle.id).single().ref.externalWorkId shouldBe "fullmetal-readable"
        recorder.events.last {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.LOOKUP
        }.attributes["lookup_decision"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderLookupDecision.UNIQUE_READABLE_SOURCE,
        )
    }

    @Test
    fun `multiple readable or unknown rivals cannot authorize source binding`(): Unit = runBlocking {
        val mal = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), mal, externalId = "mal-verified"),
                externalIds = mapOf(mal to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        for (rival in listOf(
            ProviderCoverageOutcome.OBSERVED,
            ProviderCoverageOutcome.UNKNOWN,
            ProviderCoverageOutcome.FAILED,
        )) {
            val rivalIsObserved = rival == ProviderCoverageOutcome.OBSERVED
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        "source-one",
                                        "Dandadan",
                                        language = "en",
                                        authors = listOf("Hiromu Arakawa"),
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 50,
                                        coverageMinMilli = 1000,
                                        coverageMaxMilli = 50000,
                                    ),
                                    ProviderWorkCandidate(
                                        "source-two",
                                        "Dandadan",
                                        language = "en",
                                        authors = listOf("Hiromu Arakawa"),
                                        coverageOutcome = rival,
                                        coverageObservedCount = if (rivalIsObserved) 50 else null,
                                        coverageMinMilli = if (rivalIsObserved) 1000 else null,
                                        coverageMaxMilli = if (rivalIsObserved) 50000 else null,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { error("Ambiguous or failed source must not be read") },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
            )
            val result = collector.execute(canonicalTitle.id)
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        }
    }

    @Test
    fun `identical or missing creator attestation never resolves an ambiguous HID`(): Unit = runBlocking {
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                externalIds = mapOf(id to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        for (rivalAuthors in listOf(listOf("Arakawa Hiromu"), emptyList())) {
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        "main",
                                        "Dandadan",
                                        language = "en",
                                        authors = listOf("Hiromu Arakawa"),
                                    ),
                                    ProviderWorkCandidate(
                                        "rival",
                                        "Dandadan",
                                        language = "en",
                                        authors = rivalAuthors,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { error("No author-ambiguous work may request chapters") },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
            )
            val result = collector.execute(canonicalTitle.id)
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        }
    }

    @Test
    fun `three same title HIDs remain unbound even under detailed capture`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Chainsaw Man")
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("kx1p6", "Chainsaw Man", language = "en"),
                                ProviderWorkCandidate("kkyzv", "Chainsaw Man", language = "en"),
                                ProviderWorkCandidate("0w5k", "Chainsaw Man", language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Unverified HIDs must not reach reading.chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = collector.execute(title.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        bindings.getByTitle(title.id) shouldBe emptyList()
        val candidates = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_CANDIDATE
        }
        candidates.shouldHaveSize(3)
        candidates.map { it.attributes["provider_work_id"] } shouldBe listOf(
            DiagnosticAttributeValue.Text("kx1p6"),
            DiagnosticAttributeValue.Text("kkyzv"),
            DiagnosticAttributeValue.Text("0w5k"),
        )
    }

    @Test
    fun `ambiguous exact lookup does not auto bind`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("work-1", "Dandadan", language = "en"),
                                ProviderWorkCandidate("work-2", "DANDADAN", language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("ambiguous lookup must not request chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 3L },
        )

        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `no source title match remains a fully checked empty lookup`(): Unit = runBlocking {
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("unrelated", "Naruto", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("No binding must fetch no chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
    }

    @Test
    fun `ambiguous lookup logs query and decision`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("work-1", "Dandadan", language = "en"),
                                ProviderWorkCandidate("work-2", "Dandadan", language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Ambiguous lookup must not fetch chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)

        result.complete shouldBe false
        val candidates = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_CANDIDATE }
        candidates.shouldHaveSize(2)
        candidates[0].attributes["provider_lookup_title"] shouldBe DiagnosticAttributeValue.Text("Dandadan")
        val rejected = recorder.events.last {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.LOOKUP && it.outcome == DiagnosticOutcome.REJECTED
        }
        rejected.attributes["lookup_decision"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderLookupDecision.MULTIPLE_PRIMARY_IDENTITIES,
        )
    }

    @Test
    fun `unique primary title beats secondary colored alias without choosing a random work`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Vagabond")
        val bindings = MemoryBindingRepository()
        val requests = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = { request ->
                    requests += request.titles.single()
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("main", "Vagabond", language = "en"),
                                ProviderWorkCandidate(
                                    "colored",
                                    "Vagabond (Colored)",
                                    aliases = listOf("Vagabond"),
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe "main"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("main-chapter-1", "Ch. 1", rawNumber = 1.0)),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val collected = collector.execute(title.id)

        requests shouldBe listOf("Vagabond")
        collected.evidence.map { it.externalChapterKey } shouldBe listOf("main-chapter-1")
        bindings.getByTitle(title.id).single().ref.externalWorkId shouldBe "main"
        bindings.getByTitle(title.id).single().verification shouldBe ProviderBindingVerification.EXACT
    }

    @Test
    fun `source attested colored alias distinguishes an otherwise identical work title`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Vagabond")
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "colored",
                                    title = "Vagabond",
                                    aliases = listOf("Vagabond (Official Colored)"),
                                    language = "en",
                                ),
                                ProviderWorkCandidate("regular", "Vagabond", language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe "regular"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("ch-1", "Ch. 1", rawNumber = 1.0)),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val result = collector.execute(title.id)
        result.complete shouldBe true
        result.evidence.shouldHaveSize(1)
        bindings.getByTitle(title.id).single().ref.externalWorkId shouldBe "regular"
    }

    @Test
    fun `sole source candidate explicitly colored cannot stand in for unqualified canonical edition`(): Unit =
        runBlocking {
            val title = canonicalTitle.copy(displayTitle = "Vagabond")
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(title),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderWorkCandidate(
                                        "only-colored",
                                        "Vagabond",
                                        aliases = listOf("Vagabond (Official Colored)"),
                                        language = "en",
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { error("A colored-only source must not create an unqualified binding") },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
            )
            val result = collector.execute(title.id)
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            bindings.getByTitle(title.id) shouldBe emptyList()
        }

    @Test
    fun `source fan colored URL blocks automatic base edition binding`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "One Punch-Man")
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "729pj",
                                    title = "One Punch-Man",
                                    url = "https://mangafire.to/title/729pj-one-punch-man-fan-coloredd",
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("An explicitly colored edition cannot auto feed the base") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val result = collector.execute(title.id)
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(title.id) shouldBe emptyList()
    }

    @Test
    fun `only plain source URL can auto bind beside a colored URL with the same primary title`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "One Punch-Man")
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "729pj",
                                    title = "One Punch-Man",
                                    url = "https://mangafire.to/title/729pj-one-punch-man-fan-coloredd",
                                    language = "en",
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "oo4",
                                    title = "One Punch-Man",
                                    url = "https://mangafire.to/title/oo4-one-punch-man",
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe "oo4"
                    ProviderCallResult.Success(ProviderPage(items = emptyList(), nextCursor = null))
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val result = collector.execute(title.id)
        result.bindingCount shouldBe 1
        bindings.getByTitle(title.id).single().ref.externalWorkId shouldBe "oo4"
    }

    @Test
    fun `colored alias cannot disambiguate more than one unqualified primary`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Bleach")
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("colored", "Bleach", aliases = listOf("Bleach (Colored)")),
                                ProviderWorkCandidate("unmarked-a", "Bleach"),
                                ProviderWorkCandidate("unmarked-b", "Bleach"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Ambiguous source must not fetch chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val result = collector.execute(title.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        bindings.getByTitle(title.id) shouldBe emptyList()
    }

    @Test
    fun `alternative consented title narrows ambiguous aliases only to a previously seen work`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Nanatsu no Taizai")
        val observations = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> = listOf(
                TitleNameObservation(
                    canonicalTitleId = title.id,
                    provider = "mal",
                    sourceKey = "english",
                    value = "The Seven Deadly Sins",
                    updatedAt = 42L,
                ),
            )
            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true
        val lookups = mutableListOf<String>()
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = { request ->
                    val search = request.titles.single()
                    lookups += search
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "main",
                                    "The Seven Deadly Sins",
                                    aliases = listOf("Nanatsu no Taizai"),
                                    language = "en",
                                ),
                                ProviderWorkCandidate(
                                    "colored",
                                    "The Seven Deadly Sins (Colored)",
                                    aliases = listOf("Nanatsu no Taizai"),
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe "main"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("main-1", "Ch. 1", rawNumber = 1.0)),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            titleNameObservationRepository = observations,
            integrationRegistry = integrations,
        )

        val collected = collector.execute(title.id)

        lookups shouldBe listOf("Nanatsu no Taizai", "The Seven Deadly Sins")
        collected.evidence.map { it.externalChapterKey } shouldBe listOf("main-1")
        bindings.getByTitle(title.id).single().ref.externalWorkId shouldBe "main"
    }

    @Test
    fun `alias search must not select an unrelated work outside the original ambiguous set`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Nanatsu no Taizai")
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> = listOf(
                TitleNameObservation(title.id, "mal", "english", "The Seven Deadly Sins", 42L),
            )
            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true
        val bindings = MemoryBindingRepository()
        val queries = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = { request ->
                    val query = request.titles.single()
                    queries += query
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = if (query == "Nanatsu no Taizai") {
                                listOf(
                                    ProviderWorkCandidate(
                                        "existing-a",
                                        "An Edition",
                                        aliases = listOf(query),
                                        language = "en",
                                    ),
                                    ProviderWorkCandidate(
                                        "existing-b",
                                        "Another Edition",
                                        aliases = listOf(query),
                                        language = "en",
                                    ),
                                )
                            } else {
                                listOf(ProviderWorkCandidate("foreign-id", query, language = "en"))
                            },
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Unrelated alternate work may not load chapters") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            titleNameObservationRepository = names,
            integrationRegistry = integrations,
        )

        val result = collector.execute(title.id)

        queries shouldBe listOf("Nanatsu no Taizai", "The Seven Deadly Sins")
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(title.id) shouldBe emptyList()
    }

    @Test
    fun `unique primary title must not override another unmarked exact alias edition`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("main", "Dandadan", language = "en"),
                                ProviderWorkCandidate(
                                    "unclear-edition",
                                    "Dandadan II",
                                    aliases = listOf("Dandadan"),
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("An unmarked competing edition must not be auto-bound") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = bridge.execute(canonicalTitle.id)

        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `lookup failure marks collection incomplete`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Failure(
                        ProviderError(
                            code = ProviderErrorCode.NETWORK_ERROR,
                            retryable = true,
                        ),
                    )
                },
                chaptersHandler = { error("failed lookup must not request chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 4L },
            diagnostics = recorder,
        )

        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        val lookupFailure = recorder.events.single { it.stage == DiagnosticStage.LOOKUP }
        lookupFailure.attributes["provider_error_code"] shouldBe DiagnosticAttributeValue.Text("NETWORK_ERROR")
        lookupFailure.attributes["requested_language"] shouldBe DiagnosticAttributeValue.Text("en")
        val safe = StructuredDiagnosticSanitizer.sanitize(lookupFailure)
        safe?.attributes?.get(DiagnosticAttribute.REQUESTED_LANGUAGE) shouldBe DiagnosticAttributeValue.Text("en")
    }

    @Test
    fun `source-attested alias uses proven matching and safe counters`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Haikyuu!!")
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderWorkCandidate(
                                    "haikyu-source-work",
                                    "Haikyu!!",
                                    aliases = listOf("Haikyuu!!"),
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation("chapter-one", "Chapter 1", rawNumber = 1.0)),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = bridge.execute(title.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence.shouldHaveSize(1)
        val lookup = recorder.events.single { it.stage == DiagnosticStage.LOOKUP }
        lookup.attributes["provider_id"] shouldBe DiagnosticAttributeValue.Text("app.tsuzuki.mangafire")
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(1)
        lookup.attributes["accepted_count"] shouldBe DiagnosticAttributeValue.Number(1)
        val chapters = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.READ
        }
        chapters.attributes["observation_count"] shouldBe DiagnosticAttributeValue.Number(1)
        chapters.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(1)
        val dump = recorder.events.joinToString()
        (dump.contains("Haikyuu") || dump.contains("haikyu-source-work")) shouldBe false
        recorder.events.all {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE ||
                it.name == DiagnosticEventName.PROVIDER_READING_PAGE
        } shouldBe true
    }

    @Test
    fun `empty successful chapter inventory remains complete and visibly zero for that provider`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderWorkCandidate("dandadan-1", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = bridge.execute(canonicalTitle.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.evidence shouldBe emptyList()
        result.snapshots.size shouldBe 1

        val lookup = recorder.events.single { it.stage == DiagnosticStage.LOOKUP }
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(1)
        lookup.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(1)
        val chapters = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.READ
        }
        chapters.outcome shouldBe DiagnosticOutcome.EMPTY
        chapters.attributes["observation_count"] shouldBe DiagnosticAttributeValue.Number(0)
        chapters.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(0)
        (StructuredDiagnosticSanitizer.sanitize(chapters) != null) shouldBe true
    }

    @Test
    fun `terminal preferred inventory reuses validated pages in order with one observation timestamp`() = runTest {
        val first = ProviderChapterObservation("chapter-1", "Chapter 1", rawNumber = 1.0)
        val second = ProviderChapterObservation("chapter-2", "Chapter 2", rawNumber = 2.0)
        var now = 42L
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                            null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    now += 100L
                    if (request.cursor == null) {
                        ProviderCallResult.Success(ProviderPage(listOf(first), ProviderCursor("next")))
                    } else {
                        ProviderCallResult.Success(ProviderPage(listOf(second), null))
                    }
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { now },
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe true
        result.bindingCount shouldBe 1
        result.partialEvidence shouldBe emptyList()
        val snapshot = result.snapshots.single()
        val ref = bindings.getByTitle(canonicalTitle.id).single().ref
        snapshot.bindingRef shouldBe ref
        snapshot.observedAt shouldBe 42L
        snapshot.evidence shouldBe ProviderChapterEvidenceAdapter().toEvidence(
            canonicalTitle.id,
            ref,
            listOf(first, second),
            42L,
        )
    }

    @Test
    fun `complete provider collection publishes an aggregate summary with accepted count`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation("chapter-1", "Chapter 1", rawNumber = 1.0)),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe true
        val summary = recorder.events.single {
            it.stage == DiagnosticStage.SUMMARY && it.outcome != DiagnosticOutcome.STARTED
        }
        summary.outcome shouldBe DiagnosticOutcome.SUCCEEDED
        summary.attributes["target_source_count"] shouldBe DiagnosticAttributeValue.Number(1)
        summary.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(1)
        summary.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(1)
        summary.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(true)
        val safe = StructuredDiagnosticSanitizer.sanitize(summary)
        safe?.attributes?.size shouldBe 4
    }

    @Test
    fun `failed lookup publishes an incomplete aggregate summary with zero chapters`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Failure(ProviderError(ProviderErrorCode.NETWORK_ERROR, retryable = true))
                },
                chaptersHandler = { error("Failed lookup must not request chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe false
        val summary = recorder.events.single {
            it.stage == DiagnosticStage.SUMMARY && it.outcome != DiagnosticOutcome.STARTED
        }
        summary.outcome shouldBe DiagnosticOutcome.PARTIAL
        summary.attributes["target_source_count"] shouldBe DiagnosticAttributeValue.Number(1)
        summary.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(false)
        (StructuredDiagnosticSanitizer.sanitize(summary) != null) shouldBe true
    }

    @Test
    fun `no enabled provider reports complete empty aggregate without network`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = DefaultProviderRegistry(registrations = { emptyList() }),
            gateway = gateway(
                lookupHandler = { error("Disabled inventory must not search") },
                chaptersHandler = { error("Disabled inventory must not request chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe true
        result.evidence shouldBe emptyList()
        val summary = recorder.events.single {
            it.stage == DiagnosticStage.SUMMARY && it.outcome != DiagnosticOutcome.STARTED
        }
        summary.outcome shouldBe DiagnosticOutcome.EMPTY
        summary.attributes["target_source_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["chapter_count"] shouldBe DiagnosticAttributeValue.Number(0)
        summary.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(true)
        (StructuredDiagnosticSanitizer.sanitize(summary) != null) shouldBe true
    }

    @Test
    fun `two source alias hits remain ambiguous and no chapters are fetched`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Haikyuu!!")
        val recorder = CapturingProviderDiagnostics()
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderWorkCandidate("work-a", "Haikyu!!", aliases = listOf("Haikyuu!!")),
                                ProviderWorkCandidate("work-b", "Haikyu!!", aliases = listOf("Haikyuu!!")),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("ambiguous aliases cannot authorize chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = bridge.execute(title.id)
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        val lookup = recorder.events.single { it.stage == DiagnosticStage.LOOKUP }
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(2)
        lookup.attributes["accepted_count"] shouldBe DiagnosticAttributeValue.Number(2)
        lookup.attributes["binding_count"] shouldBe DiagnosticAttributeValue.Number(0)
    }

    @Test
    fun `malformed follow-up page cannot salvage partial Provider inventory`(): Unit = runBlocking {
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    if (request.cursor == null) {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                                nextCursor = ProviderCursor("2"),
                            ),
                        )
                    } else {
                        ProviderCallResult.Failure(
                            ProviderError(code = ProviderErrorCode.MALFORMED_RESULT, retryable = false),
                        )
                    }
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )
        val result = bridge.execute(canonicalTitle.id)

        result.complete shouldBe false
        result.partialEvidence shouldBe emptyList()
        result.snapshots shouldBe emptyList()
    }

    @Test
    fun `edition picker shows both exact matches but persists only the user confirmed work`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "manga-standard",
                                    "Dandadan",
                                    url = "https://mangafire.to/title/standard-dandadan",
                                    language = "en",
                                ),
                                ProviderWorkCandidate(
                                    "manga-colored",
                                    "Dandadan",
                                    url = "https://mangafire.to/title/colored-dandadan",
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Choosing an edition must not fetch chapters") },
            ),
            bindingRepository = bindings,
        )

        val results = picker.search(canonicalTitle.id, "Dandadan")

        results.candidates.map { it.ref.externalWorkId } shouldBe listOf("manga-standard", "manga-colored")
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        picker.confirm(canonicalTitle.id, results.candidates[1]) shouldBe ProviderEditionConfirmation.BOUND
        bindings.get(canonicalTitle.id, providerId, "en")?.let { binding ->
            binding.ref.externalWorkId shouldBe "manga-colored"
            binding.verification shouldBe ProviderBindingVerification.USER_CONFIRMED
        }
        bindings.getByTitle(canonicalTitle.id).shouldHaveSize(1)
    }

    @Test
    fun `edition confirmation refuses stale candidate not returned by a fresh lookup`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("real", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("not used") },
            ),
            bindingRepository = bindings,
        )
        val candidate = picker.search(canonicalTitle.id, "Dandadan").candidates.single()
        picker.confirm(canonicalTitle.id, candidate.copy(ref = candidate.ref.copy(externalWorkId = "forged"))) shouldBe
            ProviderEditionConfirmation.STALE
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `edition confirmation never silently replaces an existing readable work binding`(): Unit = runBlocking {
        val bindings = MemoryBindingRepository()
        val old = ProviderReadingBinding(
            id = "existing-reading",
            canonicalTitleId = canonicalTitle.id,
            ref = ProviderBindingRef(providerId, "en", "manga-standard"),
            verification = ProviderBindingVerification.EXACT,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        bindings.upsert(old)
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("manga-colored", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("not used") },
            ),
            bindingRepository = bindings,
        )

        val chosen = picker.search(canonicalTitle.id, "Dandadan").candidates.single()
        picker.confirm(canonicalTitle.id, chosen) shouldBe ProviderEditionConfirmation.BLOCKED
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(old)
    }

    @Test
    fun `edition confirmation revalidates only the chosen Provider instead of unrelated sources`(): Unit = runBlocking {
        val mangaFire = registry().providers().single()
        val unrelatedId = ProviderId("app.tsuzuki.unrelated")
        val unrelated = mangaFire.copy(
            descriptor = mangaFire.descriptor.copy(id = unrelatedId, name = "Unrelated source"),
            facets = listOf(ProviderFacetRef(unrelatedId, "en")),
        )
        val activeProviders = DefaultProviderRegistry(registrations = { listOf(mangaFire, unrelated) })
        val lookups = mutableListOf<ProviderId>()
        val editionGateway = object : ProviderReadingGateway {
            override suspend fun lookup(
                providerId: ProviderId,
                request: ProviderReadingLookupRequest,
            ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> {
                lookups += providerId
                return ProviderCallResult.Success(
                    ProviderPage(
                        items = if (providerId == this@CollectProviderReadingEvidenceTest.providerId) {
                            listOf(ProviderWorkCandidate("manga-standard", "Dandadan", language = "en"))
                        } else {
                            emptyList()
                        },
                        nextCursor = null,
                    ),
                )
            }

            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> = error("not used")

            override suspend fun pages(
                providerId: ProviderId,
                request: ProviderReadingPagesRequest,
            ): ProviderCallResult<ProviderReadingDelivery> = error("not used")
        }
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = activeProviders,
            gateway = editionGateway,
            bindingRepository = MemoryBindingRepository(),
        )
        val selected = picker.search(canonicalTitle.id, "Dandadan").candidates.single()
        lookups.clear()

        picker.confirm(canonicalTitle.id, selected) shouldBe ProviderEditionConfirmation.BOUND
        lookups shouldBe listOf(providerId)
    }

    @Test
    fun `edition picker uses English alias without implicit binding confirmation`(): Unit = runBlocking {
        val nanatsu = canonicalTitle.copy(displayTitle = "Nanatsu no Taizai")
        val requestedNames = mutableListOf<String>()
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> = listOf(
                TitleNameObservation(
                    canonicalTitleId = nanatsu.id,
                    provider = "mal",
                    sourceKey = "english",
                    value = "The Seven Deadly Sins",
                    updatedAt = 42L,
                ),
            )
            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val bindings = MemoryBindingRepository()
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(nanatsu),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = { request ->
                    val query = request.titles.single()
                    requestedNames += query
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = if (query ==
                                        "The Seven Deadly Sins"
                                    ) {
                                        "seven-deadly-sins"
                                    } else {
                                        "other"
                                    },
                                    title = query,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Search must not fetch chapters") },
            ),
            bindingRepository = bindings,
            titleNameObservationRepository = names,
            integrationRegistry = integrations,
        )

        val candidates = picker.search(nanatsu.id, "Nanatsu no Taizai").candidates
        requestedNames shouldBe listOf("Nanatsu no Taizai", "The Seven Deadly Sins")
        candidates.map { it.ref.externalWorkId } shouldBe listOf("other", "seven-deadly-sins")
        bindings.getByTitle(nanatsu.id) shouldBe emptyList()

        requestedNames.clear()
        picker.confirm(nanatsu.id, candidates.last()) shouldBe ProviderEditionConfirmation.BOUND
        requestedNames shouldBe listOf("The Seven Deadly Sins")
        bindings.getByTitle(nanatsu.id).single().ref.externalWorkId shouldBe "seven-deadly-sins"
        bindings.getByTitle(nanatsu.id).single().verification shouldBe ProviderBindingVerification.USER_CONFIRMED

        // Revoking the metadata integration prevents automatic reuse of its old
        // aliases, without blocking an explicitly typed user search.
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns false
        requestedNames.clear()
        picker.search(nanatsu.id, "Nanatsu no Taizai")
        requestedNames shouldBe listOf("Nanatsu no Taizai")
        requestedNames.clear()
        picker.search(nanatsu.id, "The Seven Deadly Sins")
        requestedNames shouldBe listOf("The Seven Deadly Sins")
    }

    // Cross-module regression: the persisted slot is reserved by only one edition.
    @Test
    fun `manual edition selection loses a concurrent binding reservation without overwriting it`() = runBlocking<Unit> {
        val bindings = MemoryBindingRepository()
        bindings.onBeforeConditionalInsert = { attempted ->
            attempted.copy(
                id = "auto-work",
                ref = attempted.ref.copy(externalWorkId = "manga-standard"),
                verification = ProviderBindingVerification.EXACT,
            )
        }
        val picker = SelectProviderReadingEdition(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("manga-colored", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Edition selection must not fetch chapters") },
            ),
            bindingRepository = bindings,
        )

        val chosen = picker.search(canonicalTitle.id, "Dandadan").candidates.single()
        picker.confirm(canonicalTitle.id, chosen) shouldBe ProviderEditionConfirmation.BLOCKED
        bindings.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf("manga-standard")
    }

    @Test
    fun `background discovery cannot replace a concurrent user confirmed edition`() = runBlocking<Unit> {
        val bindings = MemoryBindingRepository()
        bindings.onBeforeConditionalInsert = { attempted ->
            attempted.copy(
                id = "confirmed-work",
                ref = attempted.ref.copy(externalWorkId = "manga-colored"),
                verification = ProviderBindingVerification.USER_CONFIRMED,
            )
        }
        val bridge = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderWorkCandidate("manga-standard", "Dandadan", language = "en")),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("A losing discovery must not read an unconfirmed edition") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = bridge.execute(canonicalTitle.id)
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf("manga-colored")
    }

    @Test
    fun `lookup timeout is distinguished from a chapter read timeout`() = runTest {
        val recorder = CapturingProviderDiagnostics()
        val neverCompletes = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    neverCompletes.await()
                    error("unreachable")
                },
                chaptersHandler = { error("Lookup never selected a binding") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }
        result!!.complete shouldBe false
        recorder.events.any {
            it.stage == DiagnosticStage.LOOKUP && it.outcome == DiagnosticOutcome.TIMEOUT
        } shouldBe true
        recorder.events.none {
            it.stage == DiagnosticStage.READ && it.outcome == DiagnosticOutcome.TIMEOUT
        } shouldBe true
    }

    @Test
    fun `detailed capture records real candidate identities and rejection reasons`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "original-123",
                                    title = "Dandadan",
                                    aliases = listOf("Dan Da Dan"),
                                    url = "https://mangafire.to/title/original-123-dandadan",
                                    language = "en",
                                    chapterCount = 151,
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "other-456",
                                    title = "Dandadan",
                                    url = "https://mangafire.to/title/other-456-dandadan",
                                    language = "en",
                                    detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED,
                                    detailHttpStatus = 503,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Ambiguous work must not load chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        result.bindingCount shouldBe 0
        val candidates = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_CANDIDATE }
        candidates.shouldHaveSize(2)
        val lookupSteps = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT
        }
        lookupSteps.shouldHaveSize(2)
        lookupSteps[0].outcome shouldBe DiagnosticOutcome.STARTED
        lookupSteps[1].outcome shouldBe DiagnosticOutcome.SUCCEEDED
        lookupSteps[0].attributes["query_index"] shouldBe DiagnosticAttributeValue.Number(1)
        lookupSteps[0].attributes["provider_lookup_title"] shouldBe DiagnosticAttributeValue.Text("Dandadan")
        lookupSteps[1].attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(2)
        candidates[0].attributes["provider_work_id"] shouldBe DiagnosticAttributeValue.Text("original-123")
        candidates[0].attributes["provider_work_title"] shouldBe DiagnosticAttributeValue.Text("Dandadan")
        candidates[0].attributes["language"] shouldBe DiagnosticAttributeValue.Text("en")
        candidates[0].attributes["provider_work_url"] shouldBe
            DiagnosticAttributeValue.Text("https://mangafire.to/title/original-123-dandadan")
        candidates[0].attributes["provider_work_aliases"] shouldBe DiagnosticAttributeValue.Text("Dan Da Dan")
        candidates[0].attributes["provider_work_chapter_count"] shouldBe DiagnosticAttributeValue.Number(151)
        candidates[0].attributes["query_index"] shouldBe DiagnosticAttributeValue.Number(1)
        candidates[0].attributes["provider_detail_outcome"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderDetailOutcome.VERIFIED_WITH_ALIASES,
        )
        candidates[1].attributes["provider_detail_outcome"] shouldBe DiagnosticAttributeValue.Code(
            DiagnosticProviderDetailOutcome.DETAIL_FAILED,
        )
        candidates[1].attributes["http_status"] shouldBe DiagnosticAttributeValue.Number(503)
        candidates.all { StructuredDiagnosticSanitizer.sanitize(it) != null } shouldBe true
        candidates[1].attributes.containsKey("provider_work_chapter_count") shouldBe false
    }

    @Test
    fun `normal diagnostics never emit raw provider candidates`(): Unit = runBlocking {
        val recorder = CapturingProviderDiagnostics()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate("a", "Dandadan", language = "en"),
                                ProviderWorkCandidate("b", "Dandadan", language = "en"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Ambiguous work must not load chapters") },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )
        collector.execute(canonicalTitle.id)
        recorder.events.none { it.name == DiagnosticEventName.PROVIDER_READING_CANDIDATE } shouldBe true
        recorder.events.any { it.stage == DiagnosticStage.LOOKUP && it.outcome == DiagnosticOutcome.REJECTED } shouldBe
            true
    }

    @Test
    fun `ambiguous same-work HIDs are observed independently but cannot become Reader bindings`() = runBlocking<Unit> {
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                externalIds = mapOf(id to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        val observations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "first-hid",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.UNKNOWN,
                                    coverageObservedCount = 97,
                                    coverageMinMilli = 1000,
                                    coverageMaxMilli = 97000,
                                    coverageHasMore = false,
                                ),
                                ProviderWorkCandidate(
                                    "second-hid",
                                    "Dandadan",
                                    language = "en",
                                    authors = listOf("Hiromu Arakawa"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.UNKNOWN,
                                    coverageObservedCount = 101,
                                    coverageMinMilli = 1000,
                                    coverageMaxMilli = 232000,
                                    coverageHasMore = true,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { error("Unknown chapter coverage must not trigger source reads") },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observations,
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.evidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        observations.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe
            listOf("first-hid", "second-hid")
        observations.getByTitle(canonicalTitle.id).map { it.workVerification } shouldBe
            listOf(ProviderWorkVerification.AUTHOR_CORROBORATED, ProviderWorkVerification.AUTHOR_CORROBORATED)
        observations.getByTitle(canonicalTitle.id).all {
            it.editionQualification == ProviderSourceEditionQualification.UNRESOLVED
        } shouldBe true
    }

    @Test
    fun `bounded late page is retained and stalled HID timeout names exact page`() = runTest {
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                externalIds = mapOf(id to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val stalled = CompletableDeferred<Unit>()
        val sources = listOf("first-hid", "late-hid", "stalled-hid")
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = sources.map { workId ->
                                ProviderWorkCandidate(
                                    externalWorkId = workId,
                                    title = "Dandadan",
                                    language = "en",
                                    authors = listOf("Hiromu Arakawa"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                )
                            },
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    val workId = request.binding.externalWorkId
                    when (workId) {
                        "late-hid" -> kotlinx.coroutines.delay(5_500)
                        "stalled-hid" -> if (request.cursor != null) stalled.await()
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "chapter-$workId",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                ),
                            ),
                            nextCursor = if (workId == "stalled-hid") ProviderCursor("more") else null,
                        ),
                    )
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }
        (result != null) shouldBe true
        result!!.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence.mapNotNull { it.externalChapterKey }.toSet() shouldBe
            setOf("chapter-first-hid", "chapter-late-hid", "chapter-stalled-hid")
        recorder.events.any {
            it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT &&
                it.outcome == DiagnosticOutcome.TIMEOUT &&
                it.attributes["provider_work_id"] == DiagnosticAttributeValue.Text("stalled-hid") &&
                it.attributes["page_index"] == DiagnosticAttributeValue.Number(2)
        } shouldBe true
    }

    @Test
    fun `provisional source failures preserve pages only for recoverable transport errors`() = runTest {
        for ((failure, recoverable) in listOf(
            ProviderError(ProviderErrorCode.NETWORK_ERROR, true) to true,
            ProviderError(ProviderErrorCode.TIMEOUT, true) to true,
            ProviderError(ProviderErrorCode.PERMISSION_DENIED, true) to false,
            ProviderError(ProviderErrorCode.CHAPTER_IDENTITY_UNVERIFIED, true) to false,
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, true) to false,
            ProviderError(
                ProviderErrorCode.SOURCE_READ_ERROR,
                true,
                sourceFailureCode = ProviderLookupFailureCode.CHALLENGE_BLOCKED,
                httpStatus = 403,
            ) to false,
            ProviderError(
                ProviderErrorCode.NETWORK_ERROR,
                true,
                sourceFailureCode = ProviderLookupFailureCode.HTTP_ERROR,
                httpStatus = 503,
            ) to true,
            ProviderError(
                ProviderErrorCode.SOURCE_READ_ERROR,
                true,
                sourceFailureCode = ProviderLookupFailureCode.INVALID_RESPONSE,
            ) to false,
        )) {
            val id = IntegrationId("mal")
            val metadata = mockk<CanonicalMetadataSnapshotRepository>()
            coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
                canonicalTitleId = canonicalTitle.id,
                configurationFingerprint = "current",
                metadata = ResolvedMetadata(
                    authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                    externalIds = mapOf(id to "mal-verified"),
                ),
                refreshedAt = 42L,
            )
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf("clean-hid", "interrupted-hid").map { workId ->
                                    ProviderWorkCandidate(
                                        externalWorkId = workId,
                                        title = "Dandadan",
                                        authors = listOf("Hiromu Arakawa"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                    )
                                },
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { request ->
                        val workId = request.binding.externalWorkId
                        if (request.cursor != null) {
                            ProviderCallResult.Failure(failure)
                        } else {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    items = listOf(ProviderChapterObservation("chapter-$workId", "Chapter 1")),
                                    nextCursor = if (workId == "interrupted-hid") ProviderCursor("more") else null,
                                ),
                            )
                        }
                    },
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            )
            val result = collector.execute(canonicalTitle.id)
            val expected = if (recoverable) {
                setOf("chapter-clean-hid", "chapter-interrupted-hid")
            } else {
                setOf("chapter-clean-hid")
            }
            result.partialEvidence.mapNotNull { it.externalChapterKey }.toSet() shouldBe expected
            result.cursorProgress.any { it.ref.externalWorkId == "interrupted-hid" } shouldBe recoverable
            result.complete shouldBe false
            result.snapshots shouldBe emptyList()
        }
    }

    @Test
    fun `multi HIDs yield separate provisional chapter evidence`() = runBlocking<Unit> {
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "mal-verified"),
                externalIds = mapOf(id to "mal-verified"),
            ),
            refreshedAt = 42L,
        )
        val observations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        val readHids = mutableListOf<String>()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    "first-hid",
                                    "Dandadan",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                ),
                                ProviderWorkCandidate(
                                    "second-hid",
                                    "Dandadan",
                                    authors = listOf("Hiromu Arakawa"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 2_000,
                                    coverageMaxMilli = 2_000,
                                    coverageHasMore = false,
                                ),
                                ProviderWorkCandidate(
                                    "colored-hid",
                                    "Dandadan",
                                    aliases = listOf("Dandadan (Official Colored)"),
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    readHids += request.binding.externalWorkId
                    val number = if (request.binding.externalWorkId == "first-hid") 1.0 else 2.0
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "chapter-id-${request.binding.externalWorkId}",
                                    rawLabel = "Chapter ${number.toInt()}",
                                    rawNumber = number,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observations,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)

        result.complete shouldBe false
        result.snapshots shouldBe emptyList()
        result.bindingCount shouldBe 0
        result.partialEvidence.size shouldBe 2
        result.partialEvidence.map { it.producerId }.distinct().size shouldBe 2
        result.partialEvidence.map { it.externalChapterKey }.toSet() shouldBe
            setOf("chapter-id-first-hid", "chapter-id-second-hid")
        readHids.toSet() shouldBe setOf("first-hid", "second-hid")
        recorder.events
            .filter { it.name == DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL }
            .map { it.attributes["provider_work_id"] }
            .toSet() shouldBe setOf(
            DiagnosticAttributeValue.Text("first-hid"),
            DiagnosticAttributeValue.Text("second-hid"),
        )
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        observations.getByTitle(canonicalTitle.id).size shouldBe 3
        val sourceEvents = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION
        }
        sourceEvents.size shouldBe 3
        sourceEvents.map { it.attributes["provider_work_verification"] }.toSet() shouldBe
            setOf(DiagnosticAttributeValue.Code(DiagnosticProviderWorkVerification.AUTHOR_CORROBORATED))
        sourceEvents.count {
            it.attributes["provider_edition_qualification"] ==
                DiagnosticAttributeValue.Code(DiagnosticProviderEditionQualification.SOURCE_ATTESTED_VARIANT)
        } shouldBe 1
    }

    @Test
    fun `MangaAll keeps internal MangaFire sources separate from metadata-only candidates`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val id = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), id, externalId = "verified"),
                externalIds = mapOf(id to "verified"),
            ),
            refreshedAt = 42L,
        )
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val associations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        val readWorkIds = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    request.coverageEvidenceVersion shouldBe 1
                    request.requestedLanguage shouldBe "en"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = "mangafire:fire-one",
                                    title = "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "mangafire:fire-two",
                                    title = "Dandadan",
                                    language = "en",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "mangadex:verified-uuid",
                                    title = "Dandadan",
                                    language = null,
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = false,
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    readWorkIds += request.binding.externalWorkId
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "${request.binding.externalWorkId}:chapter-one",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence.map { it.producerId }.distinct().size shouldBe 2
        readWorkIds.toSet() shouldBe setOf("mangafire:fire-one", "mangafire:fire-two")
        associations.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId }.toSet() shouldBe
            setOf("mangafire:fire-one", "mangafire:fire-two")
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val observedCandidates = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_CANDIDATE }
        observedCandidates.mapNotNull { it.attributes["provider_work_id"] }.toSet() shouldBe setOf(
            DiagnosticAttributeValue.Text("mangafire:fire-one"),
            DiagnosticAttributeValue.Text("mangafire:fire-two"),
            DiagnosticAttributeValue.Text("mangadex:verified-uuid"),
        )
        // The real A54 MangaAll code7 delivered hundreds of per-HID pages, but
        // only the standalone MangaFire package emitted page-level diagnostics.
        val sourcePages = recorder.events.filter { it.name == DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL }
        sourcePages.shouldHaveSize(2)
        sourcePages.map { it.attributes["provider_work_id"] }.toSet() shouldBe setOf(
            DiagnosticAttributeValue.Text("mangafire:fire-one"),
            DiagnosticAttributeValue.Text("mangafire:fire-two"),
        )
        sourcePages.forEach { page ->
            page.attributes["page_index"] shouldBe DiagnosticAttributeValue.Number(1)
            page.attributes["item_count"] shouldBe DiagnosticAttributeValue.Number(1)
            page.attributes["chapter_number_min_milli"] shouldBe DiagnosticAttributeValue.Number(1000)
            page.attributes["mangaall_network_source"] shouldBe
                DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGAFIRE)
            val workId = requireNotNull(page.attributes["provider_work_id"])
            StructuredDiagnosticSanitizer.sanitize(page)?.attributes?.values?.contains(workId) shouldBe true
        }
    }

    @Test
    fun `one verified MangaAll source gives provisional chapters despite an unverified rival`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val observed = MemoryWorkSourceAssociationRepository()
        val readWorkIds = mutableListOf<String>()
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = dexId,
                                    title = "Dandadan",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = true,
                                ),
                                ProviderWorkCandidate(
                                    externalWorkId = "mangadot:317",
                                    title = "Dandadan",
                                    authors = emptyList(),
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    readWorkIds += request.binding.externalWorkId
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observed,
        )

        val result = collector.execute(canonicalTitle.id)

        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        result.partialEvidence.size shouldBe 1
        result.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        readWorkIds shouldBe listOf(dexId)
        observed.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf(dexId)
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `native MangaDot preview is reused and never selects an ambiguous edition`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        for (mode in listOf("denied", "revoked", "authorized")) {
            val bindings = MemoryBindingRepository()
            val associations = MemoryWorkSourceAssociationRepository()
            val reads = mutableListOf<ProviderReadingChaptersRequest>()
            val dot = ProviderWorkCandidate(
                externalWorkId = "mangadot:317",
                title = "Dandadan",
                url = "https://mangadot.net/manga/317",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
            val rival = ProviderWorkCandidate(
                externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
                title = "Dandadan",
                authors = listOf("Arakawa Hiromu"),
            )
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11L),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(ProviderPage(listOf(dot, rival), null))
                    },
                    chaptersHandler = { request ->
                        reads += request
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        providerChapterId = "mangadot:uploads:7",
                                        rawLabel = "Chapter 1",
                                        rawNumber = 1.0,
                                        language = "en",
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    expectedProviderId = mangaAll,
                    nativeCoverage = { binding, version ->
                        val authorized = mode == "authorized" || (mode == "revoked" && reads.isEmpty())
                        authorized && version == 11L && binding.externalWorkId == dot.externalWorkId
                    },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = associations,
            )

            val result = collector.execute(canonicalTitle.id)

            reads.size shouldBe (if (mode == "denied") 0 else 1)
            result.partialEvidence.size shouldBe (if (mode == "authorized") 1 else 0)
            associations.getByTitle(canonicalTitle.id).size shouldBe (if (mode == "authorized") 1 else 0)
            result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
            result.snapshots shouldBe emptyList()
            result.bindingCount shouldBe 0
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
            result.complete shouldBe false
        }
    }

    @Test
    fun `supplementary native source preserves preferred bindings across facets`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        for ((facet, populated, grant) in listOf(
            Triple("en", true, true),
            Triple("en", true, false),
            Triple("pt-br", true, true),
            Triple("pt-br", false, true),
        )) {
            val preferred = ProviderReadingBinding(
                id = "preferred-dex",
                canonicalTitleId = canonicalTitle.id,
                ref = ProviderBindingRef(mangaAll, facet, "mangadex:11111111-2222-4333-8444-555555555555"),
                verification = ProviderBindingVerification.USER_CONFIRMED,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 3L,
                updatedAt = 4L,
            )
            val bindings = MemoryBindingRepository().apply { upsert(preferred) }
            val dot = ProviderWorkCandidate(
                externalWorkId = "mangadot:317",
                title = "Dandadan",
                url = "https://mangadot.net/manga/317",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
            val reads = mutableListOf<String>()
            var lookups = 0
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11L, facet = facet),
                gateway = gateway(
                    lookupHandler = {
                        lookups++
                        it.requestedLanguage shouldBe facet
                        ProviderCallResult.Success(ProviderPage(listOf(dot), null))
                    },
                    chaptersHandler = { request ->
                        val hid = request.binding.externalWorkId
                        reads += hid
                        val rows = when {
                            hid == dot.externalWorkId -> listOf(
                                ProviderChapterObservation("mangadot:uploads:7", "Chapter 1", 1.0, language = facet),
                            )
                            populated -> listOf(
                                ProviderChapterObservation(
                                    "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    "Chapter 1",
                                    1.0,
                                    language = facet,
                                ),
                            )
                            else -> emptyList()
                        }
                        ProviderCallResult.Success(ProviderPage(rows, null))
                    },
                    expectedProviderId = mangaAll,
                    nativeSourceGrant = grant,
                    nativeCoverage = { binding, version ->
                        grant && version == 11L && binding.externalWorkId == dot.externalWorkId
                    },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            )

            val result = collector.execute(canonicalTitle.id)

            result.bindingCount shouldBe 1
            result.snapshots.single().producerId shouldBe preferred.ref.evidenceProducerId()
            result.snapshots.single().evidence.size shouldBe (if (populated) 1 else 0)
            result.partialEvidence.size shouldBe (if (grant) 1 else 0)
            result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
            lookups shouldBe 1
            val expectedReads = listOf(preferred.ref.externalWorkId) +
                if (grant) listOf(dot.externalWorkId) else emptyList()
            reads shouldBe expectedReads
            bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)
        }
    }

    @Test
    fun `preferred corroborated HID resumes persisted inventory after transient failure`() = runBlocking<Unit> {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(provider, "en", "mangadex:11111111-2222-4333-8444-555555555555")
        val binding = ProviderReadingBinding(
            id = "preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = ref,
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val associations = MemoryWorkSourceAssociationRepository()
        associations.observe(
            ProviderWorkSourceAssociation(
                canonicalTitle.id,
                ref,
                ProviderWorkVerification.AUTHOR_CORROBORATED,
                ProviderSourceEditionQualification.UNRESOLVED,
                1L,
            ),
        )
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        var checkpoint: ProviderProvisionalCursorCheckpoint? = null
        coEvery { cursors.get(any(), any(), any(), any()) } answers { checkpoint }
        coEvery { cursors.commit(any()) } coAnswers {
            val progress = firstArg<ProviderProvisionalCursorProgress>()
            checkpoint = progress.nextCursor?.let {
                ProviderProvisionalCursorCheckpoint(
                    progress.canonicalTitleId,
                    progress.ref,
                    progress.providerVersionCode,
                    progress.configurationFingerprint,
                    it,
                    progress.completedPages,
                )
            }
        }
        var outage = true
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = provider, versionCode = 11L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(emptyList(), null)) },
                chaptersHandler = { request ->
                    if (request.cursor == null) {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                        "Chapter 1",
                                        1.0,
                                        language = "en",
                                    ),
                                ),
                                ProviderCursor("next"),
                            ),
                        )
                    } else if (outage) {
                        ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, true))
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangadex:bbbbbbbb-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                        "Chapter 2",
                                        2.0,
                                        language = "en",
                                    ),
                                ),
                                null,
                            ),
                        )
                    }
                },
                expectedProviderId = provider,
            ),
            bindingRepository = MemoryBindingRepository().apply { upsert(binding) },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            workSourceAssociationRepository = associations,
            provisionalCursorRepository = cursors,
        )

        val first = collector.execute(canonicalTitle.id)
        first.snapshots shouldBe emptyList()
        first.partialEvidence.single().rawNumber shouldBe 1.0
        first.complete shouldBe false
        val corroborated = checkNotNull(associations.get(ref))
        associations.observe(corroborated.copy(requiresBibliographicRevalidation = true, observedAt = 2L))
        collector.commitProvisionalCursors(first.cursorProgress)
        checkpoint shouldBe null
        coVerify(exactly = 0) { cursors.commit(any()) }

        associations.observe(corroborated.copy(observedAt = 3L))
        collector.commitProvisionalCursors(first.cursorProgress)
        checkpoint?.nextCursor shouldBe ProviderCursor("next")

        outage = false
        val second = collector.execute(canonicalTitle.id)
        second.snapshots shouldBe emptyList()
        second.partialEvidence.single().rawNumber shouldBe 2.0
        second.complete shouldBe false
        collector.commitProvisionalCursors(second.cursorProgress)
        checkpoint shouldBe null
    }

    @Test
    fun `native resume preserves witness and rejects repeated durable chapter keys`() = runBlocking<Unit> {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(provider, "en", "mangadot:317")
        val owner = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), owner, externalId = "verified"),
                externalIds = mapOf(owner to "verified"),
            ),
            refreshedAt = 42L,
        )
        val dot = ProviderWorkCandidate(
            externalWorkId = ref.externalWorkId,
            title = "Dandadan",
            url = "https://mangadot.net/manga/317",
            authors = listOf("Arakawa Hiromu"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        )
        val rival = ProviderWorkCandidate(
            "mangadex:11111111-2222-4333-8444-555555555555",
            "Dandadan",
            authors = listOf("Arakawa Hiromu"),
        )
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        var saved: ProviderProvisionalCursorCheckpoint? = null
        coEvery { cursors.get(any(), any(), any(), any()) } answers { saved }
        coEvery { cursors.commit(any()) } coAnswers {
            val progress = firstArg<ProviderProvisionalCursorProgress>()
            saved = progress.nextCursor?.let {
                ProviderProvisionalCursorCheckpoint(
                    progress.canonicalTitleId,
                    progress.ref,
                    progress.providerVersionCode,
                    progress.configurationFingerprint,
                    it,
                    progress.completedPages,
                    progress.nativePrefix,
                )
            }
        }
        val next = ProviderCursor("m1:317:en:0123456789abcdef:1")
        val second = ProviderCursor("m1:317:en:0123456789abcdef:2")
        val associations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        var mode = "outage"
        var now = 42L
        fun collector() = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = provider, versionCode = 11L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(listOf(dot, rival), null)) },
                chaptersHandler = { request ->
                    request.binding shouldBe ref
                    when (request.cursor) {
                        null -> ProviderCallResult.Success(
                            ProviderPage(
                                listOf(ProviderChapterObservation("mangadot:uploads:1", "Chapter 1", language = "en")),
                                next,
                            ),
                        )
                        next -> when (mode) {
                            "outage" -> ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, true))
                            "duplicate" -> ProviderCallResult.Success(
                                ProviderPage(
                                    listOf(
                                        ProviderChapterObservation("mangadot:uploads:1", "Chapter 1", language = "en"),
                                    ),
                                    second,
                                ),
                            )
                            else -> ProviderCallResult.Success(
                                ProviderPage(
                                    listOf(
                                        ProviderChapterObservation("mangadot:uploads:2", "Chapter 2", language = "en"),
                                    ),
                                    second.takeUnless { mode == "terminal" },
                                ),
                            )
                        }
                        second -> ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, true))
                        else -> error("Unexpected cursor")
                    }
                },
                expectedProviderId = provider,
                nativeCoverage = { candidate, version -> candidate == ref && version == 11L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { now },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
            provisionalCursorRepository = cursors,
        )
        val firstCollector = collector()
        val first = firstCollector.execute(canonicalTitle.id)
        first.snapshots shouldBe emptyList()
        first.partialEvidence.single().externalChapterKey shouldBe "mangadot:uploads:1"
        firstCollector.commitProvisionalCursors(first.cursorProgress)
        val prefix = checkNotNull(saved).nativePrefix
        prefix?.chapterKeys shouldBe listOf("mangadot:uploads:1")
        prefix?.observedAt shouldBe 42L

        now = 80L
        mode = "duplicate"
        val rejected = collector().execute(canonicalTitle.id)
        rejected.partialEvidence shouldBe emptyList()
        rejected.cursorProgress shouldBe emptyList()
        rejected.snapshots shouldBe emptyList()
        saved?.nativePrefix shouldBe prefix

        mode = "valid"
        val resumed = collector().execute(canonicalTitle.id)
        resumed.snapshots shouldBe emptyList()
        resumed.partialEvidence.single().externalChapterKey shouldBe "mangadot:uploads:2"
        resumed.partialEvidence.single().observedAt shouldBe 42L
        resumed.cursorProgress.single().nativePrefix?.chapterKeys shouldBe
            listOf("mangadot:uploads:1", "mangadot:uploads:2")
        resumed.cursorProgress.single().nextCursor shouldBe second
        resumed.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()

        mode = "terminal"
        val terminal = collector().execute(canonicalTitle.id)
        terminal.snapshots shouldBe emptyList()
        terminal.complete shouldBe false
        terminal.partialEvidence.single().externalChapterKey shouldBe "mangadot:uploads:2"
        val advance = terminal.cursorProgress.single()
        advance.nextCursor shouldBe null
        advance.expectedCursor shouldBe next
        advance.terminalNativePrefix shouldBe prefix
        advance.technicalInventory shouldBe ProviderTechnicalInventoryReceipt(42L, 2, 2)
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `native resume preserves generation witness and original observation time`() = runBlocking<Unit> {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(provider, "en", "mangadot:317")
        val binding = ProviderReadingBinding(
            id = "preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = ref,
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val associations = MemoryWorkSourceAssociationRepository()
        associations.observe(
            ProviderWorkSourceAssociation(
                canonicalTitle.id,
                ref,
                ProviderWorkVerification.AUTHOR_CORROBORATED,
                ProviderSourceEditionQualification.UNRESOLVED,
                1L,
            ),
        )
        val bindings = MemoryBindingRepository().apply { upsert(binding) }
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        var checkpoint: ProviderProvisionalCursorCheckpoint? = null
        coEvery { cursors.get(any(), any(), any(), any()) } answers { checkpoint }
        coEvery { cursors.commit(any()) } coAnswers {
            val progress = firstArg<ProviderProvisionalCursorProgress>()
            checkpoint = progress.nextCursor?.let {
                ProviderProvisionalCursorCheckpoint(
                    progress.canonicalTitleId,
                    progress.ref,
                    progress.providerVersionCode,
                    progress.configurationFingerprint,
                    it,
                    progress.completedPages,
                    progress.nativePrefix,
                )
            }
        }
        val next = ProviderCursor("m1:317:en:0123456789abcdef:1")
        var outage = true
        var now = 42L
        var grant = true
        fun collector() = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = provider, versionCode = 11L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(emptyList(), null)) },
                chaptersHandler = { request ->
                    when (request.cursor) {
                        null -> ProviderCallResult.Success(
                            ProviderPage(
                                listOf(ProviderChapterObservation("mangadot:uploads:1", "Chapter 1", language = "en")),
                                next,
                            ),
                        )
                        next -> if (outage) {
                            ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, true))
                        } else {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    listOf(
                                        ProviderChapterObservation("mangadot:uploads:2", "Chapter 2", language = "en"),
                                    ),
                                    null,
                                ),
                            )
                        }
                        else -> error("Unexpected cursor")
                    }
                },
                expectedProviderId = provider,
                nativeCoverage = { candidate, version -> grant && candidate == ref && version == 11L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { now },
            workSourceAssociationRepository = associations,
            provisionalCursorRepository = cursors,
        )
        val firstCollector = collector()
        val first = firstCollector.execute(canonicalTitle.id)
        first.complete shouldBe false
        first.snapshots shouldBe emptyList()
        first.partialEvidence.single().observedAt shouldBe 42L
        firstCollector.commitProvisionalCursors(first.cursorProgress)
        val saved = checkNotNull(checkpoint)
        saved.nativePrefix?.chapterKeys shouldBe listOf("mangadot:uploads:1")
        saved.nativePrefix?.observedAt shouldBe 42L
        now = 80L
        outage = false
        val reopened = collector()
        val second = reopened.execute(canonicalTitle.id)
        val snapshot = second.snapshots.single()
        snapshot.resumedFrom shouldBe saved
        snapshot.evidence.single().externalChapterKey shouldBe "mangadot:uploads:2"
        snapshot.evidence.single().observedAt shouldBe 42L
        second.partialEvidence shouldBe emptyList()
        second.complete shouldBe true
        reopened.canPublishResumedSnapshot(saved) shouldBe true
        grant = false
        reopened.canPublishResumedSnapshot(saved) shouldBe false
    }

    @Test
    fun `code18 unreadable resumed checkpoint rejects terminal publication without throwing`() = runBlocking<Unit> {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val ref = ProviderBindingRef(provider, "en", "mangadot:317")
        val binding = ProviderReadingBinding(
            id = "preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = ref,
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val associations = MemoryWorkSourceAssociationRepository()
        associations.observe(
            ProviderWorkSourceAssociation(
                canonicalTitle.id,
                ref,
                ProviderWorkVerification.AUTHOR_CORROBORATED,
                ProviderSourceEditionQualification.UNRESOLVED,
                1L,
            ),
        )
        val bindings = MemoryBindingRepository().apply { upsert(binding) }
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        var checkpoint: ProviderProvisionalCursorCheckpoint? = null
        coEvery { cursors.get(any(), any(), any(), any()) } answers { checkpoint }
        coEvery { cursors.commit(any()) } coAnswers {
            val progress = firstArg<ProviderProvisionalCursorProgress>()
            checkpoint = progress.nextCursor?.let {
                ProviderProvisionalCursorCheckpoint(
                    progress.canonicalTitleId,
                    progress.ref,
                    progress.providerVersionCode,
                    progress.configurationFingerprint,
                    it,
                    progress.completedPages,
                    progress.nativePrefix,
                )
            }
        }
        val next = ProviderCursor("m1:317:en:0123456789abcdef:1")
        var outage = true
        var now = 42L
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        fun collector() = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = provider, versionCode = 18L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(emptyList(), null)) },
                chaptersHandler = { request ->
                    when (request.cursor) {
                        null -> ProviderCallResult.Success(
                            ProviderPage(
                                listOf(ProviderChapterObservation("mangadot:uploads:1", "Chapter 1", language = "en")),
                                next,
                            ),
                        )
                        next -> if (outage) {
                            ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, true))
                        } else {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    listOf(
                                        ProviderChapterObservation("mangadot:uploads:2", "Chapter 2", language = "en"),
                                    ),
                                    null,
                                ),
                            )
                        }
                        else -> error("Unexpected cursor")
                    }
                },
                expectedProviderId = provider,
                nativeCoverage = { candidate, version -> candidate == ref && version == 18L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { now },
            workSourceAssociationRepository = associations,
            provisionalCursorRepository = cursors,
            diagnostics = recorder,
        )
        val firstCollector = collector()
        val first = firstCollector.execute(canonicalTitle.id)
        first.complete shouldBe false
        first.snapshots shouldBe emptyList()
        first.partialEvidence.single().observedAt shouldBe 42L
        firstCollector.commitProvisionalCursors(first.cursorProgress)
        val saved = checkNotNull(checkpoint)
        saved.nativePrefix?.chapterKeys shouldBe listOf("mangadot:uploads:1")
        saved.nativePrefix?.observedAt shouldBe 42L
        now = 80L
        outage = false
        val reopened = collector()
        val second = reopened.execute(canonicalTitle.id)
        val snapshot = second.snapshots.single()
        snapshot.resumedFrom shouldBe saved
        snapshot.evidence.single().externalChapterKey shouldBe "mangadot:uploads:2"
        snapshot.evidence.single().observedAt shouldBe 42L
        second.partialEvidence shouldBe emptyList()
        second.complete shouldBe true
        reopened.canPublishResumedSnapshot(saved) shouldBe true
        coEvery { cursors.get(any(), any(), any(), any()) } throws IllegalStateException("Unreadable witness")
        reopened.canPublishResumedSnapshot(saved) shouldBe false
        val rejection = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE &&
                it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.AUTHORIZATION_CHECK_FAILED)
        }
        rejection.outcome shouldBe DiagnosticOutcome.THREW
        coVerify(exactly = 1) { cursors.commit(any()) }
    }

    @Test
    fun `completed facet is published while another facet still waits for chapters`() = runTest {
        val languages = setOf("en", "pt-br")
        val bindings = MemoryBindingRepository()
        for (language in languages) {
            bindings.upsert(
                ProviderReadingBinding(
                    id = "binding-$language",
                    canonicalTitleId = canonicalTitle.id,
                    ref = ProviderBindingRef(providerId, language, "work-$language"),
                    verification = ProviderBindingVerification.USER_CONFIRMED,
                    availability = ProviderBindingAvailability.AVAILABLE,
                    createdAt = 3L,
                    updatedAt = 4L,
                ),
            )
        }
        val firstPublished = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(facets = languages),
            gateway = gateway(
                lookupHandler = { error("Existing bindings do not need lookup") },
                chaptersHandler = { request ->
                    val language = checkNotNull(request.binding.facetId)
                    if (language == "pt-br") firstPublished.await()
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation("chapter-$language", "Chapter 1", 1.0)),
                            null,
                        ),
                    )
                },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = withTimeoutOrNull(1_000) {
            collector.executeProgressively(canonicalTitle.id) { batch ->
                published += batch.snapshots.single().evidence.single().externalChapterKey.orEmpty()
                firstPublished.complete(Unit)
                batch
            }
        }
        checkNotNull(result)
        published shouldBe listOf("chapter-en", "chapter-pt-br")
        result.snapshots.size shouldBe 2
        result.complete shouldBe true
    }

    @Test
    fun `code12 collects all twelve source language combinations`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val languages = setOf("en", "pt-br", "es", "pt")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        val dotId = "mangadot:317"
        val fireId = "mangafire:work-1"
        val bindings = MemoryBindingRepository()
        for (language in languages) {
            bindings.upsert(
                ProviderReadingBinding(
                    id = "preferred-$language",
                    canonicalTitleId = canonicalTitle.id,
                    ref = ProviderBindingRef(mangaAll, language, dotId),
                    verification = ProviderBindingVerification.USER_CONFIRMED,
                    availability = ProviderBindingAvailability.AVAILABLE,
                    createdAt = 3L,
                    updatedAt = 4L,
                ),
            )
        }
        val reads = mutableListOf<ProviderBindingRef>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 12L, facets = languages),
            gateway = gateway(
                lookupHandler = { request ->
                    val dex = ProviderWorkCandidate(
                        externalWorkId = dexId,
                        title = "Dandadan",
                        language = request.requestedLanguage,
                        authors = listOf("Arakawa Hiromu"),
                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                        coverageObservedCount = 1,
                        coverageMinMilli = 1_000,
                        coverageMaxMilli = 1_000,
                    )
                    ProviderCallResult.Success(ProviderPage(listOf(dex, dex.copy(externalWorkId = fireId)), null))
                },
                chaptersHandler = { request ->
                    val ref = request.binding
                    reads += ref
                    val chapterId = when (ref.externalWorkId) {
                        dotId -> "mangadot:uploads:7"
                        dexId -> "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                        fireId -> "mangafire:chapter-1"
                        else -> error("Unexpected source")
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation(chapterId, "Chapter 1", 1.0, language = ref.facetId)),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
                nativeCoverage = { ref, version -> ref.externalWorkId == dotId && version == 12L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = collector.execute(canonicalTitle.id)

        reads.toSet() shouldBe languages.flatMap { language ->
            listOf(dexId, dotId, fireId).map { ProviderBindingRef(mangaAll, language, it) }
        }.toSet()
        reads.size shouldBe 12
        result.snapshots.size shouldBe 4
        result.partialEvidence.size shouldBe 8
    }

    @Test
    fun `completed code11 preferred source also collects corroborated Dex and Fire alternatives`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val preferred = ProviderReadingBinding(
            id = "preferred-dot",
            canonicalTitleId = canonicalTitle.id,
            ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 3L,
            updatedAt = 4L,
        )
        val bindings = MemoryBindingRepository().apply { upsert(preferred) }
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        val fireId = "mangafire:work-1"
        val dex = ProviderWorkCandidate(
            externalWorkId = dexId,
            title = "Dandadan",
            language = "en",
            authors = listOf("Arakawa Hiromu"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
            coverageMinMilli = 1_000,
            coverageMaxMilli = 1_000,
        )
        val fire = dex.copy(externalWorkId = fireId)
        val reads = mutableListOf<String>()
        var grant = true
        var revokeOnLookup = false
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11L),
            gateway = gateway(
                lookupHandler = {
                    if (revokeOnLookup) grant = false
                    ProviderCallResult.Success(ProviderPage(listOf(dex, fire), null))
                },
                chaptersHandler = { request ->
                    val hid = request.binding.externalWorkId
                    reads += hid
                    val chapterId = when (hid) {
                        preferred.ref.externalWorkId -> "mangadot:uploads:7"
                        dexId -> "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                        fireId -> "mangafire:chapter-1"
                        else -> error("Unexpected source")
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(ProviderChapterObservation(chapterId, "Chapter 1", 1.0, language = "en")),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
                nativeSourceGrant = true,
                nativeCoverage = { ref, version -> grant && ref == preferred.ref && version == 11L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = collector.execute(canonicalTitle.id)

        result.snapshots.single().producerId shouldBe preferred.ref.evidenceProducerId()
        result.snapshots.single().evidence.size shouldBe 1
        result.partialEvidence.size shouldBe 2
        result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
        reads shouldBe listOf(preferred.ref.externalWorkId, dexId, fireId)
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)

        // The preferred snapshot is still in memory while supplementary
        // discovery runs. A revoked grant cannot publish that snapshot.
        reads.clear()
        revokeOnLookup = true
        val revoked = collector.execute(canonicalTitle.id)
        revoked.snapshots shouldBe emptyList()
        revoked.partialEvidence.mapNotNull { it.externalChapterKey }.toSet() shouldBe
            setOf("mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "mangafire:chapter-1")
        revoked.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)
    }

    @Test
    fun `authorized supplementary HID survives preferred transport failure`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val preferred = ProviderReadingBinding(
            id = "preferred-dex",
            canonicalTitleId = canonicalTitle.id,
            ref = ProviderBindingRef(mangaAll, "en", "mangadex:11111111-2222-4333-8444-555555555555"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 3L,
            updatedAt = 4L,
        )
        val dot = ProviderWorkCandidate(
            externalWorkId = "mangadot:317",
            title = "Dandadan",
            url = "https://mangadot.net/manga/317",
            authors = listOf("Arakawa Hiromu"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        )
        val bindings = MemoryBindingRepository().apply { upsert(preferred) }
        val reads = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(listOf(dot), null)) },
                chaptersHandler = { request ->
                    reads += request.binding.externalWorkId
                    if (request.binding == preferred.ref) {
                        ProviderCallResult.Failure(ProviderError(ProviderErrorCode.NETWORK_ERROR, true))
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation("mangadot:uploads:7", "Chapter 1", 1.0, language = "en"),
                                ),
                                null,
                            ),
                        )
                    }
                },
                expectedProviderId = mangaAll,
                nativeSourceGrant = true,
                nativeCoverage = { binding, version -> version == 11L && binding.externalWorkId == dot.externalWorkId },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = collector.execute(canonicalTitle.id)

        result.bindingCount shouldBe 1
        result.snapshots shouldBe emptyList()
        result.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        result.complete shouldBe false
        reads shouldBe listOf(preferred.ref.externalWorkId, dot.externalWorkId)
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)
    }

    @Test
    fun `native preview exception does not erase another corroborated HID`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val reads = mutableListOf<String>()
        val candidates = listOf("317", "318").map { id ->
            ProviderWorkCandidate(
                externalWorkId = "mangadot:$id",
                title = "Dandadan",
                url = "https://mangadot.net/manga/$id",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
        }
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(candidates, null)) },
                chaptersHandler = { request ->
                    reads += request.binding.externalWorkId
                    if (request.binding.externalWorkId == "mangadot:317") error("Adapter failure")
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation("mangadot:uploads:7", "Chapter 1", 1.0, language = "en"),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
                nativeCoverage = { _, _ -> true },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = collector.execute(canonicalTitle.id)

        reads shouldBe listOf("mangadot:317", "mangadot:318")
        result.partialEvidence.single().producerId shouldBe
            ProviderBindingRef(mangaAll, "en", "mangadot:318").evidenceProducerId()
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `code18 stalled first native preview cannot starve another corroborated HID`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val reads = mutableListOf<String>()
        val candidates = listOf("317", "318").map { id ->
            ProviderWorkCandidate(
                externalWorkId = "mangadot:$id",
                title = "Dandadan",
                url = "https://mangadot.net/manga/$id",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
        }
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = { ProviderCallResult.Success(ProviderPage(candidates, null)) },
                chaptersHandler = { request ->
                    reads += request.binding.externalWorkId
                    if (request.binding.externalWorkId == "mangadot:317") {
                        kotlinx.coroutines.delay(60_000L)
                        error("First preview must time out")
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation("mangadot:uploads:7", "Chapter 1", 1.0, language = "en"),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
                nativeCoverage = { _, _ -> true },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)

        reads shouldBe listOf("mangadot:317", "mangadot:318")
        result.partialEvidence.single().producerId shouldBe
            ProviderBindingRef(mangaAll, "en", "mangadot:318").evidenceProducerId()
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val attempts = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT
        }
        attempts.count { it.outcome == DiagnosticOutcome.STARTED } shouldBe 2
        attempts.count { it.outcome == DiagnosticOutcome.TIMEOUT } shouldBe 1
        attempts.count { it.outcome == DiagnosticOutcome.SUCCEEDED } shouldBe 1
    }

    @Test
    fun `code18 spends unused family reservations on verified complementary sources`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val preferred = ProviderReadingBinding(
            id = "preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = ProviderBindingRef(mangaAll, "en", "mangadex:11111111-2222-4333-8444-555555555555"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 3L,
            updatedAt = 4L,
        )
        val candidates = (1..4).map { index ->
            ProviderWorkCandidate(
                externalWorkId = "mangafire:work-$index",
                title = canonicalTitle.displayTitle,
                language = "en",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                coverageObservedCount = index,
            )
        }
        val bindings = MemoryBindingRepository().apply { upsert(preferred) }
        val reads = mutableListOf<ProviderBindingRef>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(ProviderPage(candidates, null))
                },
                chaptersHandler = { request ->
                    val ref = request.binding
                    reads += ref
                    val id = if (ref == preferred.ref) {
                        "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                    } else {
                        "mangafire:chapter-${ref.externalWorkId.substringAfterLast('-')}"
                    }
                    ProviderCallResult.Success(
                        ProviderPage(listOf(ProviderChapterObservation(id, "Chapter 1", 1.0, language = "en")), null),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )
        val result = collector.execute(canonicalTitle.id)
        val alternatives = candidates.map { ProviderBindingRef(mangaAll, "en", it.externalWorkId) }
        result.snapshots.single().producerId shouldBe preferred.ref.evidenceProducerId()
        result.partialEvidence.map { it.producerId }.toSet() shouldBe
            alternatives.map { it.evidenceProducerId() }.toSet()
        result.partialEvidence.size shouldBe alternatives.size
        reads.toSet() shouldBe (alternatives + preferred.ref).toSet()
        reads.size shouldBe alternatives.size + 1
        result.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)
    }

    @Test
    fun `empty preferred EN inventory survives a stalled supplementary lookup`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val preferred = ProviderReadingBinding(
            id = "preferred",
            canonicalTitleId = canonicalTitle.id,
            ref = ProviderBindingRef(mangaAll, "en", "mangadex:11111111-2222-4333-8444-555555555555"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 3L,
            updatedAt = 4L,
        )
        val bindings = MemoryBindingRepository().apply { upsert(preferred) }
        val blocker = CompletableDeferred<Unit>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = {
                    blocker.await()
                    error("Unreachable supplementary lookup")
                },
                chaptersHandler = {
                    it.binding shouldBe preferred.ref
                    kotlinx.coroutines.delay(19_000)
                    ProviderCallResult.Success(ProviderPage(emptyList(), null))
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )

        val result = withTimeoutOrNull(36_000) { collector.execute(canonicalTitle.id) }

        checkNotNull(result)
        result.snapshots.single().producerId shouldBe preferred.ref.evidenceProducerId()
        result.snapshots.single().evidence shouldBe emptyList()
        result.bindingCount shouldBe 1
        result.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe listOf(preferred)
    }

    @Test
    fun `expired native checkpoint restarts exact HID once but typed failures never restart`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val dotRef = ProviderBindingRef(mangaAll, "en", "mangadot:317")
        val dot = ProviderWorkCandidate(
            externalWorkId = dotRef.externalWorkId,
            title = "Dandadan",
            url = "https://mangadot.net/manga/317",
            authors = listOf("Arakawa Hiromu"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        )
        val rival = ProviderWorkCandidate("mangadex:11111111-2222-4333-8444-555555555555", "Dandadan")
        for (mode in listOf("expired", "forbidden", "race", "limit")) {
            val bindings = MemoryBindingRepository()
            val registry = registry(provider = mangaAll, versionCode = 11L)
            registry.awaitReady()
            val checkpoint = ProviderProvisionalCursorCheckpoint(
                canonicalTitleId = canonicalTitle.id,
                ref = dotRef,
                providerVersionCode = 11L,
                configurationFingerprint = registry.registration(mangaAll)!!.configurationFingerprint,
                nextCursor = ProviderCursor("old"),
                completedPages = if (mode == "limit") MAX_PROVISIONAL_CURSOR_PAGES else 3,
            )
            var saved: ProviderProvisionalCursorCheckpoint? = checkpoint
            val cursors = object : ProviderProvisionalCursorRepository {
                override suspend fun get(
                    canonicalTitleId: String,
                    ref: ProviderBindingRef,
                    providerVersionCode: Long,
                    configurationFingerprint: String,
                ): ProviderProvisionalCursorCheckpoint? = saved?.takeIf {
                    it.canonicalTitleId == canonicalTitleId &&
                        it.ref == ref &&
                        it.providerVersionCode == providerVersionCode &&
                        it.configurationFingerprint == configurationFingerprint
                }

                override suspend fun commit(progress: ProviderProvisionalCursorProgress) {
                    if (saved?.nextCursor != progress.expectedCursor) return
                    saved = progress.nextCursor?.let {
                        checkpoint.copy(nextCursor = it, completedPages = progress.completedPages)
                    }
                }
            }
            val requests = mutableListOf<String?>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry,
                gateway = gateway(
                    lookupHandler = { ProviderCallResult.Success(ProviderPage(listOf(dot, rival), null)) },
                    chaptersHandler = { request ->
                        requests += request.cursor?.value
                        request.binding shouldBe dotRef
                        if (request.cursor?.value == "old") {
                            ProviderCallResult.Failure(
                                if (mode == "forbidden") {
                                    ProviderError(
                                        ProviderErrorCode.SOURCE_READ_ERROR,
                                        false,
                                        sourceFailureCode = ProviderLookupFailureCode.HTTP_ERROR,
                                        httpStatus = 403,
                                    )
                                } else {
                                    ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false)
                                },
                            )
                        } else {
                            if (mode == "race") {
                                saved = checkpoint.copy(nextCursor = ProviderCursor("concurrent"), completedPages = 4)
                            }
                            ProviderCallResult.Success(
                                ProviderPage(
                                    listOf(
                                        ProviderChapterObservation(
                                            "mangadot:uploads:7",
                                            "Chapter 1",
                                            1.0,
                                            language = "en",
                                        ),
                                    ),
                                    nextCursor = null,
                                ),
                            )
                        }
                    },
                    expectedProviderId = mangaAll,
                    nativeCoverage = { ref, version -> ref == dotRef && version == 11L },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
                provisionalCursorRepository = cursors,
            )

            val result = collector.execute(canonicalTitle.id)

            requests shouldBe when (mode) {
                "limit" -> emptyList<String?>()
                "forbidden" -> listOf("old")
                else -> listOf("old", null)
            }
            result.partialEvidence.size shouldBe (if (mode == "expired") 1 else 0)
            result.snapshots shouldBe emptyList()
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
            saved?.nextCursor?.value shouldBe when (mode) {
                "expired", "limit" -> null
                "forbidden" -> "old"
                else -> "concurrent"
            }
        }
    }

    @Test
    fun `verified provisional HID resumes its next page across refreshes without rebinding`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        val sources = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        val cursors = mutableMapOf<String, ProviderProvisionalCursorCheckpoint>()
        val repository = object : ProviderProvisionalCursorRepository {
            override suspend fun get(
                canonicalTitleId: String,
                ref: ProviderBindingRef,
                providerVersionCode: Long,
                configurationFingerprint: String,
            ): ProviderProvisionalCursorCheckpoint? =
                cursors[ref.externalWorkId]?.takeIf {
                    it.canonicalTitleId == canonicalTitleId &&
                        it.ref == ref &&
                        it.providerVersionCode == providerVersionCode &&
                        it.configurationFingerprint == configurationFingerprint
                }

            override suspend fun commit(progress: ProviderProvisionalCursorProgress) {
                val current = cursors[progress.ref.externalWorkId]
                if (current?.nextCursor != progress.expectedCursor) return
                if (progress.nextCursor == null) {
                    cursors.remove(progress.ref.externalWorkId)
                } else {
                    cursors[progress.ref.externalWorkId] = ProviderProvisionalCursorCheckpoint(
                        canonicalTitleId = progress.canonicalTitleId,
                        ref = progress.ref,
                        providerVersionCode = progress.providerVersionCode,
                        configurationFingerprint = progress.configurationFingerprint,
                        nextCursor = progress.nextCursor,
                        completedPages = progress.completedPages,
                    )
                }
            }
        }
        val requestedCursors = mutableListOf<String?>()
        var secondPageAttempts = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = dexId,
                                    title = "Dandadan",
                                    authors = listOf("Arakawa Hiromu"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = true,
                                ),
                                ProviderWorkCandidate("mangadot:317", "Dandadan"),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    requestedCursors += request.cursor?.value
                    when (request.cursor?.value) {
                        null -> ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderChapterObservation("c1", "Chapter 1", rawNumber = 1.0)),
                                nextCursor = ProviderCursor("second-page"),
                            ),
                        )
                        "second-page" -> {
                            secondPageAttempts++
                            if (secondPageAttempts == 1) {
                                ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, retryable = true))
                            } else {
                                ProviderCallResult.Success(
                                    ProviderPage(
                                        items = listOf(ProviderChapterObservation("c2", "Chapter 2", rawNumber = 2.0)),
                                        nextCursor = null,
                                    ),
                                )
                            }
                        }
                        else -> error("Unrecognized cursor")
                    }
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = sources,
            provisionalCursorRepository = repository,
        )

        val first = collector.execute(canonicalTitle.id)
        first.complete shouldBe false
        first.bindingCount shouldBe 0
        first.snapshots shouldBe emptyList()
        first.partialEvidence.map { it.externalChapterKey } shouldBe listOf("c1")
        first.cursorProgress.single().nextCursor shouldBe ProviderCursor("second-page")
        // No persistence before durable evidence reconciliation by the caller.
        cursors shouldBe emptyMap()
        collector.commitProvisionalCursors(first.cursorProgress)
        cursors[dexId]?.nextCursor shouldBe ProviderCursor("second-page")

        val second = collector.execute(canonicalTitle.id)
        second.complete shouldBe false
        second.bindingCount shouldBe 0
        second.snapshots shouldBe emptyList()
        second.partialEvidence.map { it.externalChapterKey } shouldBe listOf("c2")
        second.cursorProgress.single().nextCursor shouldBe null
        collector.commitProvisionalCursors(second.cursorProgress)
        cursors shouldBe emptyMap()
        requestedCursors shouldBe listOf(null, "second-page", "second-page")
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `MangaAll empty binding recovers verified MangaFire chapters without rebinding`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val title = canonicalTitle.copy(displayTitle = "Oyasumi Punpun")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "verified",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Inio Asano"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val dexWork = "mangadex:11111111-2222-4333-8444-555555555555"
        val fireWork = "mangafire:zk12"
        val saved = ProviderReadingBinding(
            id = "saved-preferred-mangadex",
            canonicalTitleId = title.id,
            ref = ProviderBindingRef(mangaAll, "en", dexWork),
            verification = ProviderBindingVerification.EXACT,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 3L,
            updatedAt = 4L,
        )
        val bindings = MemoryBindingRepository().apply { upsert(saved) }
        val associations = MemoryWorkSourceAssociationRepository()
        val cursors = mutableMapOf<String, ProviderProvisionalCursorCheckpoint>()
        val cursorRepository = object : ProviderProvisionalCursorRepository {
            override suspend fun get(
                canonicalTitleId: String,
                ref: ProviderBindingRef,
                providerVersionCode: Long,
                configurationFingerprint: String,
            ): ProviderProvisionalCursorCheckpoint? = cursors[ref.externalWorkId]?.takeIf {
                it.canonicalTitleId == canonicalTitleId &&
                    it.ref == ref &&
                    it.providerVersionCode == providerVersionCode &&
                    it.configurationFingerprint == configurationFingerprint
            }

            override suspend fun commit(progress: ProviderProvisionalCursorProgress) {
                if (cursors[progress.ref.externalWorkId]?.nextCursor != progress.expectedCursor) return
                if (progress.nextCursor == null) {
                    cursors.remove(progress.ref.externalWorkId)
                } else {
                    cursors[progress.ref.externalWorkId] = ProviderProvisionalCursorCheckpoint(
                        canonicalTitleId = progress.canonicalTitleId,
                        ref = progress.ref,
                        providerVersionCode = progress.providerVersionCode,
                        configurationFingerprint = progress.configurationFingerprint,
                        nextCursor = progress.nextCursor,
                        completedPages = progress.completedPages,
                    )
                }
            }
        }
        var pageTwoFails = true
        val cursorsRequested = mutableListOf<String?>()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val lookups = mutableListOf<String>()
        val chapterWorkIds = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    lookups += request.titles.single()
                    request.requestedLanguage shouldBe "en"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderWorkCandidate(
                                    externalWorkId = fireWork,
                                    title = "Goodnight Punpun",
                                    aliases = listOf("Oyasumi Punpun"),
                                    url = "https://mangafire.to/title/zk12-goodnight-punpun",
                                    language = "en",
                                    authors = listOf("Asano Inio"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 1,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 1_000,
                                    coverageHasMore = true,
                                ),
                                ProviderWorkCandidate("mangadot:317", "Oyasumi Punpun"),
                            ),
                            // Multiple uninspected upstream pages MUST NOT imply
                            // a complete editorial edition or auto-bind a fallback.
                            nextCursor = ProviderCursor("another-source-page"),
                        ),
                    )
                },
                chaptersHandler = { request ->
                    chapterWorkIds += request.binding.externalWorkId
                    if (request.binding.externalWorkId == dexWork) {
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    } else {
                        cursorsRequested += request.cursor?.value
                        when (request.cursor?.value) {
                            null -> ProviderCallResult.Success(
                                ProviderPage(
                                    items = listOf(
                                        ProviderChapterObservation(
                                            providerChapterId = "mangafire:chapter-one",
                                            rawLabel = "Chapter 1",
                                            rawNumber = 1.0,
                                            language = "en",
                                        ),
                                    ),
                                    nextCursor = ProviderCursor("page-two"),
                                ),
                            )
                            "page-two" -> if (pageTwoFails) {
                                ProviderCallResult.Failure(
                                    ProviderError(ProviderErrorCode.TIMEOUT, retryable = true),
                                )
                            } else {
                                ProviderCallResult.Success(
                                    ProviderPage(
                                        items = listOf(
                                            ProviderChapterObservation(
                                                providerChapterId = "mangafire:chapter-two",
                                                rawLabel = "Chapter 2",
                                                rawNumber = 2.0,
                                                language = "en",
                                            ),
                                        ),
                                        nextCursor = null,
                                    ),
                                )
                            }
                            else -> error("Unexpected provisional cursor")
                        }
                    }
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
            provisionalCursorRepository = cursorRepository,
            diagnostics = recorder,
        )

        val result = collector.execute(title.id)

        result.bindingCount shouldBe 1
        result.snapshots.shouldHaveSize(1)
        result.snapshots.single().producerId shouldBe saved.ref.evidenceProducerId()
        result.snapshots.single().evidence shouldBe emptyList()
        result.partialEvidence.shouldHaveSize(1)
        result.partialEvidence.single().producerId shouldBe
            ProviderBindingRef(mangaAll, "en", fireWork).evidenceProducerId()
        result.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        result.complete shouldBe false
        // The preferred MangaDex/en snapshot is still complete-empty. Only the
        // alternative MangaFire HID gets an additive, durable continuation.
        result.cursorProgress.single().nextCursor shouldBe ProviderCursor("page-two")
        cursors shouldBe emptyMap()
        collector.commitProvisionalCursors(result.cursorProgress)
        cursors[fireWork]?.nextCursor shouldBe ProviderCursor("page-two")

        pageTwoFails = false
        val resumed = collector.execute(title.id)
        resumed.bindingCount shouldBe 1
        resumed.snapshots.single().evidence shouldBe emptyList()
        resumed.partialEvidence.map { it.externalChapterKey } shouldBe listOf("mangafire:chapter-two")
        resumed.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        resumed.cursorProgress.single().expectedCursor shouldBe ProviderCursor("page-two")
        collector.commitProvisionalCursors(resumed.cursorProgress)
        cursors shouldBe emptyMap()
        cursorsRequested shouldBe listOf(null, "page-two", "page-two")
        val cursorWrites = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE
        }
        cursorWrites.count { it.outcome == DiagnosticOutcome.STARTED } shouldBe 2
        cursorWrites.count { it.outcome == DiagnosticOutcome.SUCCEEDED } shouldBe 2

        // A stale expected cursor must not be mistaken for a successful write.
        collector.commitProvisionalCursors(
            listOf(result.cursorProgress.single().copy(expectedCursor = ProviderCursor("stale"))),
        )
        cursors shouldBe emptyMap()
        recorder.events.last {
            it.name == DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE
        }.outcome shouldBe DiagnosticOutcome.PARTIAL
        recorder.events.any {
            it.name == DiagnosticEventName.PROVIDER_READING_EVIDENCE &&
                it.stage == DiagnosticStage.PERSIST &&
                it.outcome == DiagnosticOutcome.REUSED &&
                it.attributes["page_count"] == DiagnosticAttributeValue.Number(1)
        } shouldBe true
        chapterWorkIds shouldBe listOf(dexWork, fireWork, fireWork, dexWork, fireWork)
        lookups shouldBe listOf("Oyasumi Punpun", "Oyasumi Punpun")
        bindings.getByTitle(title.id) shouldBe listOf(saved)
        associations.getByTitle(title.id).map { it.ref.externalWorkId } shouldBe listOf(fireWork)
        recorder.events.any {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome == DiagnosticOutcome.PARTIAL
        } shouldBe true
    }

    @Test
    fun `outer Provider deadline salvages reconciled source pages and their provisional cursor`() = runTest {
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val deadlineBlocker = CompletableDeferred<Unit>()
        val cursorRepository = mockk<ProviderProvisionalCursorRepository>()
        coEvery { cursorRepository.get(any(), any(), any(), any()) } returns null
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    kotlinx.coroutines.delay(16_000)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf("source-first", "source-second").map { workId ->
                                ProviderWorkCandidate(
                                    externalWorkId = workId,
                                    title = "Dandadan",
                                    authors = listOf("Hiromu Arakawa"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 2,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 2_000,
                                    coverageHasMore = true,
                                )
                            },
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    when (request.binding.externalWorkId to request.cursor?.value) {
                        "source-first" to null -> ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderChapterObservation("first-page-c1", "Chapter 1", rawNumber = 1.0),
                                ),
                                nextCursor = ProviderCursor("first-next"),
                            ),
                        )
                        "source-first" to "first-next" -> ProviderCallResult.Failure(
                            ProviderError(ProviderErrorCode.TIMEOUT, retryable = true),
                        )
                        "source-second" to null -> {
                            deadlineBlocker.await()
                            error("Unreachable source page")
                        }
                        else -> error("Unexpected chapter request")
                    }
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            provisionalCursorRepository = cursorRepository,
        )

        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }
        (result != null) shouldBe true
        result!!.complete shouldBe false
        result.partialEvidence.map { it.externalChapterKey } shouldBe listOf("first-page-c1")
        result.cursorProgress.single().expectedCursor shouldBe null
        result.cursorProgress.single().ref.externalWorkId shouldBe "source-first"
        result.cursorProgress.single().nextCursor shouldBe ProviderCursor("first-next")
    }

    @Test
    fun `outer Provider deadline retains a validated page from a source still awaiting its next page`() = runTest {
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val deadlineBlocker = CompletableDeferred<Unit>()
        val cursorRepository = mockk<ProviderProvisionalCursorRepository>()
        coEvery { cursorRepository.get(any(), any(), any(), any()) } returns null
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(),
            gateway = gateway(
                lookupHandler = {
                    kotlinx.coroutines.delay(16_000)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf("source-first", "source-second").map { workId ->
                                ProviderWorkCandidate(
                                    externalWorkId = workId,
                                    title = "Dandadan",
                                    authors = listOf("Hiromu Arakawa"),
                                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                    coverageObservedCount = 2,
                                    coverageMinMilli = 1_000,
                                    coverageMaxMilli = 2_000,
                                    coverageHasMore = true,
                                )
                            },
                            nextCursor = null,
                        ),
                    )
                },
                chaptersHandler = { request ->
                    when (request.binding.externalWorkId to request.cursor?.value) {
                        "source-first" to null -> ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderChapterObservation("first-page-c1", "Chapter 1", rawNumber = 1.0),
                                ),
                                nextCursor = ProviderCursor("first-next"),
                            ),
                        )
                        "source-first" to "first-next" -> {
                            deadlineBlocker.await()
                            error("Unreachable second page")
                        }
                        "source-second" to null -> {
                            deadlineBlocker.await()
                            error("Unreachable source page")
                        }
                        else -> error("Unexpected chapter request")
                    }
                },
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            provisionalCursorRepository = cursorRepository,
        )

        val result = withTimeoutOrNull(21_000) { collector.execute(canonicalTitle.id) }
        (result != null) shouldBe true
        result!!.complete shouldBe false
        result.partialEvidence.map { it.externalChapterKey } shouldBe listOf("first-page-c1")
        result.cursorProgress.single().expectedCursor shouldBe null
        result.cursorProgress.single().ref.externalWorkId shouldBe "source-first"
        result.cursorProgress.single().nextCursor shouldBe ProviderCursor("first-next")
    }

    @Test
    fun `empty MangaAll binding does not borrow unverified or explicitly colored sources`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val title = canonicalTitle.copy(displayTitle = "Oyasumi Punpun")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "verified",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Inio Asano"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val preferredRef = ProviderBindingRef(
            mangaAll,
            "en",
            "mangadex:11111111-2222-4333-8444-555555555555",
        )
        for (source in listOf(
            ProviderWorkCandidate(
                externalWorkId = "mangafire:zk12",
                title = "Oyasumi Punpun",
                language = "en",
                // No author is not a corroboration even with positive coverage.
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                coverageObservedCount = 1,
                coverageMinMilli = 1_000,
                coverageMaxMilli = 1_000,
            ),
            ProviderWorkCandidate(
                externalWorkId = "mangafire:zk12",
                title = "Oyasumi Punpun",
                language = "en",
                authors = listOf("Asano Inio"),
                detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED,
                coverageOutcome = ProviderCoverageOutcome.FAILED,
            ),
            ProviderWorkCandidate(
                externalWorkId = "mangafire:zk12",
                title = "Oyasumi Punpun",
                language = "en",
                url = "https://mangafire.to/title/zk12-oyasumi-punpun-fan-colored",
                authors = listOf("Asano Inio"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                coverageObservedCount = 1,
                coverageMinMilli = 1_000,
                coverageMaxMilli = 1_000,
            ),
        )) {
            val saved = ProviderReadingBinding(
                id = "saved",
                canonicalTitleId = title.id,
                ref = preferredRef,
                verification = ProviderBindingVerification.USER_CONFIRMED,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 3L,
                updatedAt = 4L,
            )
            val bindings = MemoryBindingRepository().apply { upsert(saved) }
            val associations = MemoryWorkSourceAssociationRepository()
            val chapterWorkIds = mutableListOf<String>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(title),
                providerRegistry = registry(provider = mangaAll),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(ProviderPage(items = listOf(source), nextCursor = null))
                    },
                    chaptersHandler = { request ->
                        chapterWorkIds += request.binding.externalWorkId
                        ProviderCallResult.Success(
                            ProviderPage<ProviderChapterObservation>(items = emptyList(), nextCursor = null),
                        )
                    },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = associations,
            )
            val result = collector.execute(title.id)
            result.snapshots.shouldHaveSize(1)
            result.snapshots.single().evidence shouldBe emptyList()
            result.partialEvidence shouldBe emptyList()
            // An unverified source is not proven empty; a source-attested
            // alternate edition is positively excluded from this inventory.
            result.complete shouldBe (source.url != null)
            chapterWorkIds shouldBe listOf(preferredRef.externalWorkId)
            bindings.getByTitle(title.id) shouldBe listOf(saved)
            val wronglyCorroborated = associations.getByTitle(title.id).any { assessment ->
                assessment.ref.externalWorkId == source.externalWorkId &&
                    assessment.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED &&
                    assessment.editionQualification == ProviderSourceEditionQualification.UNRESOLVED
            }
            wronglyCorroborated shouldBe false
        }
    }

    @Test
    fun `MangaAll repeated work rows do not multiply candidates or hide contradictory details`(): Unit = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val candidate = ProviderWorkCandidate("mangadot:317", "Dandadan")
        for (contradiction in listOf(false, true)) {
            val recorder = CapturingProviderDiagnostics(captureActive = true)
            val bindings = MemoryBindingRepository()
            var reads = 0
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll),
                gateway = gateway(
                    lookupHandler = { request ->
                        val row = if (request.cursor != null && contradiction) {
                            candidate.copy(authors = listOf("Different author"))
                        } else {
                            candidate
                        }
                        ProviderCallResult.Success(
                            ProviderPage(listOf(row), if (request.cursor == null) ProviderCursor("next") else null),
                        )
                    },
                    chaptersHandler = {
                        reads++
                        ProviderCallResult.Success(ProviderPage(emptyList(), null))
                    },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                diagnostics = recorder,
            )
            val result = collector.execute(canonicalTitle.id)
            val lookup = recorder.events.single {
                it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                    it.outcome != DiagnosticOutcome.STARTED
            }
            if (contradiction) {
                result.complete shouldBe false
                result.bindingCount shouldBe 0
                reads shouldBe 0
                lookup.outcome shouldBe DiagnosticOutcome.FAILED
            } else {
                lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(1)
            }
        }
    }

    @Test
    fun `code17 unbound collection gets an independent bounded lane without repeating lookup`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val associations = MemoryWorkSourceAssociationRepository()
        val candidates = (1..6).map { index ->
            ProviderWorkCandidate(
                externalWorkId = "mangafire:work-$index",
                title = "Dandadan",
                language = "en",
                authors = listOf("Hiromu Arakawa"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                coverageObservedCount = 1,
                coverageMinMilli = 1_000,
                coverageMaxMilli = 1_000,
            )
        }
        var lookupCalls = 0
        val reads = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 17L),
            gateway = gateway(
                lookupHandler = { request ->
                    lookupCalls++
                    if (request.cursor != null) {
                        kotlinx.coroutines.delay(10_000)
                        error("Lookup deadline must expire")
                    }
                    ProviderCallResult.Success(ProviderPage(candidates, ProviderCursor("next")))
                },
                chaptersHandler = { request ->
                    val workId = request.binding.externalWorkId
                    reads += workId
                    kotlinx.coroutines.delay(4_500)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    "mangafire:chapter-${workId.substringAfterLast('-')}",
                                    "Chapter 1",
                                    1.0,
                                    language = "en",
                                ),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
        )
        val started = testScheduler.currentTime
        val result = withTimeoutOrNull(35_000L) { collector.execute(canonicalTitle.id) }
        (result != null) shouldBe true
        result!!.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        lookupCalls shouldBe 2
        reads.toSet() shouldBe candidates.map { it.externalWorkId }.toSet()
        reads.size shouldBe candidates.size
        result.partialEvidence.size shouldBe candidates.size
        result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
        (testScheduler.currentTime - started > 20_000L) shouldBe true
    }

    @Test
    fun `code18 source exception cannot discard a healthy sibling or publish the failed generation`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val failing = ProviderWorkCandidate(
            externalWorkId = "mangafire:failing",
            title = canonicalTitle.displayTitle,
            language = "en",
            authors = listOf("Hiromu Arakawa"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
        )
        val healthy = failing.copy(externalWorkId = "mangafire:healthy")
        val bindings = MemoryBindingRepository()
        val reads = mutableListOf<ProviderBindingRef>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(ProviderPage(listOf(failing, healthy), null))
                },
                chaptersHandler = { request ->
                    reads += request.binding
                    if (request.binding.externalWorkId == failing.externalWorkId) {
                        if (request.cursor != null) throw IllegalStateException("Broken source fixture")
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangafire:failed-1",
                                        "Chapter 1",
                                        1.0,
                                        language = "en",
                                    ),
                                ),
                                ProviderCursor("next"),
                            ),
                        )
                    } else {
                        kotlinx.coroutines.delay(10L)
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangafire:healthy-2",
                                        "Chapter 2",
                                        2.0,
                                        language = "en",
                                    ),
                                ),
                                null,
                            ),
                        )
                    }
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
        )
        val result = collector.execute(canonicalTitle.id)
        val healthyRef = ProviderBindingRef(mangaAll, "en", healthy.externalWorkId)
        result.partialEvidence.single().producerId shouldBe healthyRef.evidenceProducerId()
        result.partialEvidence.single().externalChapterKey shouldBe "mangafire:healthy-2"
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        result.cursorProgress.all { it.ref == healthyRef } shouldBe true
        reads.count { it.externalWorkId == failing.externalWorkId } shouldBe 2
        reads.count { it == healthyRef } shouldBe 1
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `code18 unreadable source checkpoint does not restart the HID or cancel a healthy sibling`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val failing = ProviderWorkCandidate(
            externalWorkId = "mangafire:failing",
            title = canonicalTitle.displayTitle,
            language = "en",
            authors = listOf("Hiromu Arakawa"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
        )
        val healthy = failing.copy(externalWorkId = "mangafire:healthy")
        val bindings = MemoryBindingRepository()
        val reads = mutableListOf<ProviderBindingRef>()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        coEvery { cursors.get(any(), any(), any(), any()) } returns null
        coEvery {
            cursors.get(any(), ProviderBindingRef(mangaAll, "en", failing.externalWorkId), any(), any())
        } throws IllegalStateException("Unreadable checkpoint fixture")
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(ProviderPage(listOf(failing, healthy), null))
                },
                chaptersHandler = { request ->
                    reads += request.binding
                    check(request.binding.externalWorkId == healthy.externalWorkId)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    "mangafire:healthy-2",
                                    "Chapter 2",
                                    2.0,
                                    language = "en",
                                ),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            provisionalCursorRepository = cursors,
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        val healthyRef = ProviderBindingRef(mangaAll, "en", healthy.externalWorkId)
        result.partialEvidence.single().producerId shouldBe healthyRef.evidenceProducerId()
        result.partialEvidence.single().externalChapterKey shouldBe "mangafire:healthy-2"
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        result.cursorProgress.single().ref shouldBe healthyRef
        reads.count { it.externalWorkId == failing.externalWorkId } shouldBe 0
        reads.count { it == healthyRef } shouldBe 1
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val failure = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_SOURCE_SCHEDULE &&
                it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.CURSOR_READ_FAILED)
        }
        failure.outcome shouldBe DiagnosticOutcome.THREW
        checkNotNull(failure.operationId)
    }

    @Test
    fun `code18 cursor commit failure retains independently reconciled sibling progress`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val failing = ProviderWorkCandidate(
            externalWorkId = "mangafire:failing",
            title = canonicalTitle.displayTitle,
            language = "en",
            authors = listOf("Hiromu Arakawa"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
        )
        val healthy = failing.copy(externalWorkId = "mangafire:healthy")
        val bindings = MemoryBindingRepository()
        val reads = mutableListOf<ProviderBindingRef>()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val cursors = mockk<ProviderProvisionalCursorRepository>()
        coEvery { cursors.get(any(), any(), any(), any()) } returns null
        val failingRef = ProviderBindingRef(mangaAll, "en", failing.externalWorkId)
        val healthyRef = ProviderBindingRef(mangaAll, "en", healthy.externalWorkId)
        val commits = mutableListOf<ProviderBindingRef>()
        coEvery { cursors.commit(any()) } coAnswers {
            val advance = firstArg<ProviderProvisionalCursorProgress>()
            commits += advance.ref
            if (advance.ref == failingRef) error("Cursor write fixture")
        }
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(ProviderPage(listOf(failing, healthy), null))
                },
                chaptersHandler = { request ->
                    reads += request.binding
                    val failingSource = request.binding == failingRef
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    if (failingSource) "mangafire:failed-1" else "mangafire:healthy-2",
                                    if (failingSource) "Chapter 1" else "Chapter 2",
                                    if (failingSource) 1.0 else 2.0,
                                    language = "en",
                                ),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            provisionalCursorRepository = cursors,
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        result.partialEvidence.size shouldBe 2
        result.cursorProgress.map { it.ref }.toSet() shouldBe setOf(failingRef, healthyRef)
        val ordered = result.cursorProgress.sortedBy { it.ref.externalWorkId }

        val rejected = collector.commitProvisionalCursors(ordered)

        rejected shouldBe setOf(failingRef)
        commits shouldBe listOf(failingRef, healthyRef)
        val persistence = recorder.events.filter {
            it.name == DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE
        }
        persistence.count {
            it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.CURSOR_COMMIT_FAILED)
        } shouldBe 1
        persistence.count {
            it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.CURSOR_READBACK_MATCHED)
        } shouldBe 1
    }

    @Test
    fun `code18 unreadable final source authorization cannot erase healthy sibling evidence`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val failing = ProviderWorkCandidate(
            externalWorkId = "mangafire:failing",
            title = canonicalTitle.displayTitle,
            language = "en",
            authors = listOf("Hiromu Arakawa"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
        )
        val healthy = failing.copy(externalWorkId = "mangafire:healthy")
        val bindings = MemoryBindingRepository()
        val reads = mutableListOf<ProviderBindingRef>()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val failingRef = ProviderBindingRef(mangaAll, "en", failing.externalWorkId)
        var failingRead = false
        var authorizationChecksAfterRead = 0
        val stored = MemoryWorkSourceAssociationRepository()
        val associations = object : ProviderWorkSourceAssociationRepository by stored {
            override suspend fun get(ref: ProviderBindingRef): ProviderWorkSourceAssociation? {
                if (ref == failingRef && failingRead && ++authorizationChecksAfterRead >= 2) {
                    error("Unreadable association fixture")
                }
                return stored.get(ref)
            }
        }
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 18L),
            gateway = gateway(
                lookupHandler = {
                    ProviderCallResult.Success(ProviderPage(listOf(failing, healthy), null))
                },
                chaptersHandler = { request ->
                    reads += request.binding
                    val failingSource = request.binding == failingRef
                    if (failingSource) failingRead = true
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    if (failingSource) "mangafire:failed-2" else "mangafire:healthy-2",
                                    "Chapter 2",
                                    2.0,
                                    language = "en",
                                ),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
            diagnostics = recorder,
        )
        val result = collector.execute(canonicalTitle.id)
        val healthyRef = ProviderBindingRef(mangaAll, "en", healthy.externalWorkId)
        result.partialEvidence.single().producerId shouldBe healthyRef.evidenceProducerId()
        result.partialEvidence.single().externalChapterKey shouldBe "mangafire:healthy-2"
        result.snapshots shouldBe emptyList()
        result.complete shouldBe false
        result.cursorProgress.single().ref shouldBe healthyRef
        reads.count { it == failingRef } shouldBe 1
        reads.count { it == healthyRef } shouldBe 1
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val failure = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_SOURCE_SCHEDULE &&
                it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.AUTHORIZATION_CHECK_FAILED)
        }
        failure.outcome shouldBe DiagnosticOutcome.THREW
        checkNotNull(failure.operationId)
    }

    @Test
    fun `MangaAll incomplete lookup retains provisional chapters without binding`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val observed = MemoryWorkSourceAssociationRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        var lookupPages = 0
        val readWorkIds = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    val page = request.cursor?.value?.removePrefix("page-")?.toIntOrNull() ?: 0
                    lookupPages++
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = if (page == 0) {
                                listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = dexId,
                                        title = "Dandadan",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                        coverageMinMilli = 1_000,
                                        coverageMaxMilli = 1_000,
                                        coverageHasMore = true,
                                    ),
                                    ProviderWorkCandidate("mangadot:317", "Dandadan"),
                                )
                            } else {
                                emptyList()
                            },
                            nextCursor = ProviderCursor("page-${page + 1}"),
                        ),
                    )
                },
                chaptersHandler = { request ->
                    readWorkIds += request.binding.externalWorkId
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observed,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        lookupPages shouldBe 8
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        result.snapshots shouldBe emptyList()
        result.partialEvidence.size shouldBe 1
        result.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        readWorkIds shouldBe listOf(dexId)
        observed.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf(dexId)
        val lookup = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome != DiagnosticOutcome.STARTED
        }
        lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(2)
        (StructuredDiagnosticSanitizer.sanitize(lookup) != null) shouldBe true
    }

    @Test
    fun `MangaAll salvages verified earlier lookup pages when later source times out`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val observed = MemoryWorkSourceAssociationRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        var lookupPages = 0
        val collectedWorks = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    lookupPages++
                    if (request.cursor != null) {
                        ProviderCallResult.Failure(
                            ProviderError(code = ProviderErrorCode.TIMEOUT, retryable = true),
                        )
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = dexId,
                                        title = "Dandadan",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                        coverageMinMilli = 1_000,
                                        coverageMaxMilli = 1_000,
                                        coverageHasMore = true,
                                    ),
                                    ProviderWorkCandidate("mangadot:317", "Dandadan"),
                                ),
                                nextCursor = ProviderCursor("next"),
                            ),
                        )
                    }
                },
                chaptersHandler = { request ->
                    collectedWorks += request.binding.externalWorkId
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observed,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        lookupPages shouldBe 2
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence.map { it.authority } shouldBe
            listOf(ChapterEvidenceAuthority.PROVIDER_PROVISIONAL)
        collectedWorks shouldBe listOf(dexId)
        observed.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf(dexId)
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val lookup = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome != DiagnosticOutcome.STARTED
        }
        lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(2)
        lookup.attributes["provider_error_code"] shouldBe DiagnosticAttributeValue.Text("TIMEOUT")
        (StructuredDiagnosticSanitizer.sanitize(lookup) != null) shouldBe true
        val chapter = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT &&
                it.outcome == DiagnosticOutcome.SUCCEEDED
        }
        chapter.attributes["mangaall_network_source"] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGADEX)
        (StructuredDiagnosticSanitizer.sanitize(chapter) != null) shouldBe true
    }

    @Test
    fun `MangaAll code14 reserves chapter time when a continuation hangs`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val bindings = MemoryBindingRepository()
        val observed = MemoryWorkSourceAssociationRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val dexId = "mangadex:11111111-2222-4333-8444-555555555555"
        var lookupPages = 0
        val collectedWorks = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 14L),
            gateway = gateway(
                lookupHandler = { request ->
                    lookupPages++
                    if (request.cursor != null) {
                        kotlinx.coroutines.delay(60_000)
                        error("Continuation should time out before the chapter budget")
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = dexId,
                                        title = "Dandadan",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                        coverageMinMilli = 1_000,
                                        coverageMaxMilli = 1_000,
                                        coverageHasMore = true,
                                    ),
                                    ProviderWorkCandidate("mangadot:317", "Dandadan"),
                                ),
                                nextCursor = ProviderCursor("next"),
                            ),
                        )
                    }
                },
                chaptersHandler = { request ->
                    collectedWorks += request.binding.externalWorkId
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observed,
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        lookupPages shouldBe 2
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence.map { it.authority } shouldBe
            listOf(ChapterEvidenceAuthority.PROVIDER_PROVISIONAL)
        collectedWorks shouldBe listOf(dexId)
        observed.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf(dexId)
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val lookup = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome != DiagnosticOutcome.STARTED
        }
        lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
        lookup.attributes["candidate_count"] shouldBe DiagnosticAttributeValue.Number(2)
        lookup.attributes["provider_error_code"] shouldBe DiagnosticAttributeValue.Text("TIMEOUT")
        (StructuredDiagnosticSanitizer.sanitize(lookup) != null) shouldBe true
        val chapter = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT &&
                it.outcome == DiagnosticOutcome.SUCCEEDED
        }
        chapter.attributes["mangaall_network_source"] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGADEX)
        (StructuredDiagnosticSanitizer.sanitize(chapter) != null) shouldBe true
    }

    @Test
    fun `MangaAll code14 retains a native preview when a later HID exhausts discovery`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val candidates = listOf("317", "318").map { id ->
            ProviderWorkCandidate(
                externalWorkId = "mangadot:$id",
                title = "Dandadan",
                url = "https://mangadot.net/manga/$id",
                authors = listOf("Arakawa Hiromu"),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
        }
        val bindings = MemoryBindingRepository()
        val associations = MemoryWorkSourceAssociationRepository()
        val reads = mutableListOf<String>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 14L),
            gateway = gateway(
                lookupHandler = { request ->
                    if (request.cursor != null) {
                        kotlinx.coroutines.delay(60_000)
                        error("Continuation must be bounded")
                    }
                    ProviderCallResult.Success(ProviderPage(candidates, ProviderCursor("next")))
                },
                chaptersHandler = { request ->
                    reads += request.binding.externalWorkId
                    if (request.binding.externalWorkId == "mangadot:318") {
                        kotlinx.coroutines.delay(60_000)
                        error("Later native preview must be bounded")
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation("mangadot:uploads:7", "Chapter 1", 1.0, language = "en"),
                            ),
                            null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
                nativeCoverage = { _, version -> version == 14L },
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
        )

        val result = collector.execute(canonicalTitle.id)

        reads shouldBe listOf("mangadot:317", "mangadot:318")
        val ref = ProviderBindingRef(mangaAll, "en", "mangadot:317")
        result.partialEvidence.single().producerId shouldBe ref.evidenceProducerId()
        result.partialEvidence.single().authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        associations.getByTitle(canonicalTitle.id).map { it.ref } shouldBe listOf(ref)
        result.snapshots shouldBe emptyList()
        result.bindingCount shouldBe 0
        result.complete shouldBe false
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `MangaAll code14 collects corroborated sources before exhausting title aliases`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val title = canonicalTitle.copy(displayTitle = "Fullmetal Alchemist")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(title.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = title.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> =
                (1..3).map { index ->
                    TitleNameObservation(canonicalTitleId, "mal", "alias", "Alternate $index", 42L)
                }

            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
        } returns true

        val dexA = "mangadex:11111111-2222-4333-8444-555555555555"
        val dexB = "mangadex:22222222-3333-4444-8555-666666666666"
        val queries = mutableListOf<String>()
        val collectedWorks = mutableListOf<String>()
        val bindings = MemoryBindingRepository()
        val observed = MemoryWorkSourceAssociationRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)

        fun candidate(id: String) = ProviderWorkCandidate(
            externalWorkId = id,
            title = title.displayTitle,
            authors = listOf("Arakawa Hiromu"),
            language = "en",
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
            coverageMinMilli = 1_000,
            coverageMaxMilli = 1_000,
            coverageHasMore = true,
        )

        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(title),
            providerRegistry = registry(provider = mangaAll, versionCode = 14L),
            gateway = gateway(
                lookupHandler = { request ->
                    val query = request.titles.single()
                    queries += query
                    if (query == title.displayTitle) {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(candidate(dexA), candidate(dexB)),
                                nextCursor = null,
                            ),
                        )
                    } else {
                        // Slow aliases must stay inside the 12 s discovery lane,
                        // reserving the remaining target budget for source collection.
                        kotlinx.coroutines.delay(7_000)
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    }
                },
                chaptersHandler = { request ->
                    val source = request.binding.externalWorkId
                    collectedWorks += source
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = if (source == dexA) {
                                        "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                                    } else {
                                        "mangadex:bbbbbbbb-cccc-4ddd-8eee-ffffffffffff"
                                    },
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observed,
            titleNameObservationRepository = names,
            integrationRegistry = integrations,
            diagnostics = recorder,
        )

        val result = collector.execute(title.id)

        queries shouldBe listOf(title.displayTitle, "Alternate 1", "Alternate 2")
        collectedWorks.toSet() shouldBe setOf(dexA, dexB)
        observed.getByTitle(title.id).map { it.ref.externalWorkId }.toSet() shouldBe setOf(dexA, dexB)
        bindings.getByTitle(title.id) shouldBe emptyList()
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence shouldHaveSize 2
        result.partialEvidence.all { it.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL } shouldBe true
        val lifecycle = recorder.events.filter {
            it.name in setOf(
                DiagnosticEventName.PROVIDER_READING_SOURCE_SCHEDULE,
                DiagnosticEventName.PROVIDER_READING_CURSOR_STATE,
                DiagnosticEventName.PROVIDER_READING_PAGE_EVIDENCE,
            )
        }
        val started = lifecycle.filter {
            it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.COLLECTION_STARTED)
        }
        started.shouldHaveSize(2)
        val operation = checkNotNull(started.first().operationId)
        lifecycle.all { it.operationId == operation } shouldBe true
        lifecycle.count {
            it.attributes["source_schedule_reason"] ==
                DiagnosticAttributeValue.Code(DiagnosticSourceScheduleReason.COLLECTION_FINISHED)
        } shouldBe 2
        lifecycle.count { it.name == DiagnosticEventName.PROVIDER_READING_CURSOR_STATE } shouldBe 2
        lifecycle.count { it.name == DiagnosticEventName.PROVIDER_READING_PAGE_EVIDENCE } shouldBe 2
    }

    @Test
    fun `code18 preserves verified source evidence after matching deferred failure`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Hiromu Arakawa"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val work = "mangadex:11111111-2222-4333-8444-555555555555"
        val candidate = ProviderWorkCandidate(
            externalWorkId = work,
            title = "Dandadan",
            authors = listOf("Arakawa Hiromu"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
            coverageMinMilli = 1_000,
            coverageMaxMilli = 1_000,
            coverageHasMore = false,
        )
        for ((code, status) in listOf(
            ProviderLookupFailureCode.CHALLENGE_BLOCKED to 403,
            ProviderLookupFailureCode.INVALID_RESPONSE to null,
        )) {
            val bindings = MemoryBindingRepository()
            val associations = MemoryWorkSourceAssociationRepository()
            val recorder = CapturingProviderDiagnostics(captureActive = true)
            val cursor = ProviderCursor(
                """{"v":2,"facet":"en","remaining":{},"failure":{"code":"$code","status":$status}}""",
            )
            var lookupCalls = 0
            val reads = mutableListOf<ProviderBindingRef>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 18L),
                gateway = gateway(
                    lookupHandler = { request ->
                        lookupCalls++
                        if (request.cursor == null) {
                            ProviderCallResult.Success(ProviderPage(listOf(candidate), cursor))
                        } else {
                            request.cursor shouldBe cursor
                            ProviderCallResult.Failure(
                                ProviderError(
                                    ProviderErrorCode.SOURCE_READ_ERROR,
                                    retryable = false,
                                    sourceFailureCode = code,
                                    httpStatus = status,
                                ),
                            )
                        }
                    },
                    chaptersHandler = { request ->
                        reads += request.binding
                        request.binding.externalWorkId shouldBe work
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                                        "Chapter 1",
                                        1.0,
                                        language = "en",
                                    ),
                                ),
                                null,
                            ),
                        )
                    },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = associations,
                diagnostics = recorder,
            )
            val result = collector.execute(canonicalTitle.id)
            lookupCalls shouldBe 2
            reads.map { it.externalWorkId } shouldBe listOf(work)
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            result.snapshots shouldBe emptyList()
            result.partialEvidence.map { it.authority } shouldBe listOf(ChapterEvidenceAuthority.PROVIDER_PROVISIONAL)
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
            associations.getByTitle(canonicalTitle.id).map { it.ref.externalWorkId } shouldBe listOf(work)
            val lookup = recorder.events.single {
                it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                    it.outcome != DiagnosticOutcome.STARTED
            }
            lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
            lookup.attributes["error_category"] shouldBe DiagnosticAttributeValue.Code(
                if (code == ProviderLookupFailureCode.CHALLENGE_BLOCKED) {
                    DiagnosticErrorCategory.CAPTCHA
                } else {
                    DiagnosticErrorCategory.MALFORMED_RESPONSE
                },
            )
            lookup.attributes["http_status"] shouldBe status?.let { DiagnosticAttributeValue.Number(it.toLong()) }
        }
    }

    @Test
    fun `MangaAll never salvages malformed later pages or first-page transport failures`() = runBlocking<Unit> {
        for ((failure, laterPage) in listOf(
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, true) to true,
            ProviderError(ProviderErrorCode.TIMEOUT, true) to false,
            ProviderError(
                ProviderErrorCode.SOURCE_READ_ERROR,
                true,
                sourceFailureCode = ProviderLookupFailureCode.CHALLENGE_BLOCKED,
                httpStatus = 403,
            ) to true,
            ProviderError(
                ProviderErrorCode.NETWORK_ERROR,
                true,
                sourceFailureCode = ProviderLookupFailureCode.INVALID_RESPONSE,
            ) to true,
        )) {
            var requests = 0
            val recorder = CapturingProviderDiagnostics(captureActive = true)
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = ProviderId("app.tsuzuki.mangaall")),
                gateway = gateway(
                    lookupHandler = { request ->
                        requests++
                        if (request.cursor == null && laterPage) {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    items = listOf(ProviderWorkCandidate("mangadot:317", "Dandadan")),
                                    nextCursor = ProviderCursor("next"),
                                ),
                            )
                        } else {
                            ProviderCallResult.Failure(failure)
                        }
                    },
                    chaptersHandler = { error("Untrusted/absent lookup must not request chapters") },
                    expectedProviderId = ProviderId("app.tsuzuki.mangaall"),
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                diagnostics = recorder,
            )
            val result = collector.execute(canonicalTitle.id)
            result.complete shouldBe false
            result.snapshots shouldBe emptyList()
            result.partialEvidence shouldBe emptyList()
            requests shouldBe if (laterPage) 2 else 1
            val outcome = recorder.events.single {
                it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                    it.outcome != DiagnosticOutcome.STARTED
            }
            outcome.outcome shouldBe DiagnosticOutcome.FAILED
        }
    }

    @Test
    fun `MangaAll partial lookup never promotes a lone candidate to an exact edition binding`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val bindings = MemoryBindingRepository()
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        var lookupPages = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    val page = request.cursor?.value?.removePrefix("page-")?.toIntOrNull() ?: 0
                    lookupPages++
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = if (page == 0) {
                                listOf(ProviderWorkCandidate("mangadot:317", "Dandadan"))
                            } else {
                                emptyList()
                            },
                            nextCursor = ProviderCursor("page-${page + 1}"),
                        ),
                    )
                },
                chaptersHandler = { error("Incomplete lookup must not select an edition") },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        lookupPages shouldBe 8
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        result.evidence shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        val lookup = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome != DiagnosticOutcome.STARTED
        }
        lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
    }

    @Test
    fun `a title with no prior MangaFire evidence gets MangaFire after a successful search`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Yukinobu Tatsu"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val associations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        var lookupAvailable = false
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 19L),
            gateway = gateway(
                lookupHandler = {
                    if (!lookupAvailable) {
                        ProviderCallResult.Failure(
                            ProviderError(
                                ProviderErrorCode.SOURCE_READ_ERROR,
                                retryable = false,
                                sourceFailureCode = ProviderLookupFailureCode.INVALID_RESPONSE,
                            ),
                        )
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = "mangafire:fresh-work",
                                        title = "Dandadan",
                                        language = "en",
                                        authors = listOf("Yukinobu Tatsu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
                                        coverageObservedCount = 1,
                                        coverageMinMilli = 1_000,
                                        coverageMaxMilli = 1_000,
                                        coverageHasMore = false,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    }
                },
                chaptersHandler = {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangafire:chapter-one",
                                    rawLabel = "Chapter 1",
                                    rawNumber = 1.0,
                                    language = "en",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
        )

        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        associations.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val failed = collector.execute(canonicalTitle.id)
        failed.partialEvidence shouldBe emptyList()
        failed.snapshots.flatMap { it.evidence } shouldBe emptyList()
        associations.getByTitle(canonicalTitle.id) shouldBe emptyList()

        lookupAvailable = true
        val collected = collector.execute(canonicalTitle.id)
        // Complete preferred snapshots and provisional sibling evidence are separate
        // publication channels. A successful unique binding uses the former.
        val recoveredEvidence = collected.snapshots.flatMap { it.evidence } + collected.partialEvidence
        recoveredEvidence.map { it.externalChapterKey } shouldBe listOf("mangafire:chapter-one")
        associations.getByTitle(canonicalTitle.id).single().workVerification shouldBe
            ProviderWorkVerification.AUTHOR_CORROBORATED

        val chapter = CanonicalChapter(
            id = "chapter-canonical-1",
            canonicalTitleId = canonicalTitle.id,
            displayNumber = "1",
            volume = null,
            title = null,
            type = CanonicalChapterType.REGULAR,
            baseNumber = 1,
            part = null,
            alphaSuffix = null,
            confidence = 0.95,
            createdAt = 1,
            updatedAt = 1,
            confirmation = CanonicalChapterConfirmation.PROVISIONAL,
        )
        val persisted = recoveredEvidence.map { PersistedChapterEvidence(it, chapter.id) }
        val resolver = ResolveProviderChapterReading(
            canonicalChapterRepository = object : CanonicalChapterRepository {
                override suspend fun getByCanonicalTitleId(canonicalTitleId: String) =
                    listOf(chapter).filter { it.canonicalTitleId == canonicalTitleId }
                override fun observeByCanonicalTitleId(canonicalTitleId: String) =
                    flowOf(listOf(chapter).filter { it.canonicalTitleId == canonicalTitleId })
                override suspend fun getById(id: String) = chapter.takeIf { it.id == id }
                override suspend fun getVariantBySourceIdentity(sourceId: Long, sourceChapterId: String) = null
                override suspend fun getVariantsByCanonicalChapterId(
                    canonicalChapterId: String,
                ) = emptyList<ChapterVariant>()
                override suspend fun getVariantsBySourceMappingId(sourceMappingId: String) = emptyList<ChapterVariant>()
                override suspend fun upsert(chapter: CanonicalChapter) = Unit
                override suspend fun upsertVariant(variant: ChapterVariant) = Unit
                override suspend fun consolidateExactDuplicateIfSafe(
                    canonicalTitleId: String,
                    duplicateChapterId: String,
                    survivingChapterId: String,
                ) = false
                override suspend fun upsertBatch(
                    chapters: List<CanonicalChapter>,
                    variants: List<ChapterVariant>,
                ) = Unit
            },
            evidenceRepository = object : ChapterEvidenceRepository {
                override suspend fun getByCanonicalTitleId(canonicalTitleId: String) =
                    persisted.filter { it.evidence.canonicalTitleId == canonicalTitleId }
                override suspend fun getByProducerExternalKey(
                    producerKind: ProducerKind,
                    producerId: String,
                    externalChapterKey: String,
                ) = persisted.firstOrNull {
                    it.evidence.producerKind == producerKind &&
                        it.evidence.producerId == producerId &&
                        it.evidence.externalChapterKey == externalChapterKey
                }
                override suspend fun upsert(evidence: ChapterEvidence, mappedCanonicalChapterId: String?) =
                    PersistedChapterEvidence(evidence, mappedCanonicalChapterId)
            },
            bindingRepository = bindings,
            workSourceAssociationRepository = associations,
            providerRegistry = registry(provider = mangaAll, versionCode = 19L),
            gateway = gateway(
                lookupHandler = { error("reader selection must not search again") },
                chaptersHandler = { error("reader selection must not reload chapters") },
                expectedProviderId = mangaAll,
            ),
        )
        val options = resolver.options(chapter.id)
        options.map { it.externalWorkId } shouldBe listOf("mangafire:fresh-work")
        options.single().providerChapterId shouldBe "mangafire:chapter-one"
    }

    private class CapturingProviderDiagnostics(
        private val captureActive: Boolean = false,
    ) : StructuredDiagnosticRecorder {
        override val sessionId: String = "00000000-0000-0000-0000-000000000000"
        override val detailedCaptureActive: Boolean get() = captureActive
        val events = mutableListOf<StructuredDiagnosticEvent>()
        override fun canonicalTitleReference(canonicalTitleId: String): String? = null
        override fun mihonMangaReference(mihonMangaId: Long): String? = null
        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }

    private fun registry(
        provider: ProviderId = providerId,
        versionCode: Long = 2L,
        facet: String = "en",
        facets: Set<String> = setOf(facet),
    ) = DefaultProviderRegistry(
        registrations = {
            listOf(
                ProviderRegistration(
                    descriptor = ProviderDescriptor(
                        id = provider,
                        name = "MangaFire",
                        version = ProviderVersion("0.1.1", versionCode),
                        origin = ProviderOrigin.Repository("app.tsuzuki.providers"),
                        runtime = ProviderRuntimeKind.SCRIPT,
                        capabilities = setOf(
                            ProviderCapabilities.ReadingLookupV1,
                            ProviderCapabilities.ReadingChaptersV1,
                            ProviderCapabilities.ReadingPagesV1,
                        ),
                        permissions = ProviderPermissionSet(),
                        settings = emptyList(),
                        contentLanguages = facets,
                    ),
                    lifecycleStatus = ProviderLifecycleStatus.ENABLED,
                    facets = facets.map { ProviderFacetRef(provider, it) },
                ),
            )
        },
    )

    private fun gateway(
        lookupHandler: suspend (
            ProviderReadingLookupRequest,
        ) -> ProviderCallResult<ProviderPage<ProviderWorkCandidate>>,
        chaptersHandler: suspend (
            ProviderReadingChaptersRequest,
        ) -> ProviderCallResult<ProviderPage<ProviderChapterObservation>>,
        expectedProviderId: ProviderId = providerId,
        nativeCoverage: suspend (ProviderBindingRef, Long) -> Boolean = { _, _ -> false },
        nativeSourceGrant: Boolean = false,
    ) = object : ProviderReadingGateway {
        override suspend fun supportsNativeMangaDotCoverage(
            providerId: ProviderId,
            facetId: String?,
            artifactVersionCode: Long,
        ): Boolean = nativeSourceGrant &&
            providerId == expectedProviderId &&
            artifactVersionCode == 11L &&
            facetId in setOf("en", "pt-br")

        override suspend fun supportsNativeChapterCoverage(
            binding: ProviderBindingRef,
            artifactVersionCode: Long,
        ): Boolean = nativeCoverage(binding, artifactVersionCode)

        override suspend fun lookup(
            providerId: ProviderId,
            request: ProviderReadingLookupRequest,
        ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> {
            providerId shouldBe expectedProviderId
            return lookupHandler(request)
        }

        override suspend fun chapters(
            providerId: ProviderId,
            request: ProviderReadingChaptersRequest,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
            providerId shouldBe expectedProviderId
            return chaptersHandler(request)
        }

        override suspend fun pages(
            providerId: ProviderId,
            request: ProviderReadingPagesRequest,
        ): ProviderCallResult<ProviderReadingDelivery> = error("not used")
    }

    private fun titleRepository(
        title: CanonicalTitle,
        identities: List<ExternalIdentity> = emptyList(),
    ) = object : CanonicalTitleRepository {
        override suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> =
            identities.filter { it.canonicalTitleId == canonicalTitleId }
        override suspend fun getById(id: String): CanonicalTitle? = title.takeIf { it.id == id }
        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = flowOf(title.takeIf { it.id == id })
        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? = null
        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = error("not used")
        override suspend fun insert(title: CanonicalTitle) = error("not used")
        override suspend fun addExternalIdentity(identity: ExternalIdentity) = error("not used")
    }

    private class MemoryWorkSourceAssociationRepository : ProviderWorkSourceAssociationRepository {
        private val values = linkedMapOf<ProviderBindingRef, ProviderWorkSourceAssociation>()

        override suspend fun observe(association: ProviderWorkSourceAssociation): Boolean {
            val current = values[association.ref]
            if (current != null && current.canonicalTitleId != association.canonicalTitleId) return false
            if (current == null || association.observedAt > current.observedAt) values[association.ref] = association
            return true
        }

        override suspend fun get(ref: ProviderBindingRef): ProviderWorkSourceAssociation? = values[ref]

        override suspend fun getByTitle(canonicalTitleId: String): List<ProviderWorkSourceAssociation> =
            values.values.filter { it.canonicalTitleId == canonicalTitleId }
    }

    private class MemoryBindingRepository : ProviderReadingBindingRepository {
        private val values = linkedMapOf<String, ProviderReadingBinding>()
        var onBeforeConditionalInsert: ((ProviderReadingBinding) -> ProviderReadingBinding?)? = null

        override suspend fun get(
            canonicalTitleId: String,
            providerId: ProviderId,
            facetId: String?,
        ): ProviderReadingBinding? = values.values.firstOrNull {
            it.canonicalTitleId == canonicalTitleId &&
                it.ref.providerId == providerId &&
                it.ref.facetId == facetId
        }

        override suspend fun getByTitle(canonicalTitleId: String): List<ProviderReadingBinding> =
            values.values.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun insertIfAbsent(binding: ProviderReadingBinding): Boolean {
            onBeforeConditionalInsert?.invoke(binding)?.let { upsert(it) }
            if (get(binding.canonicalTitleId, binding.ref.providerId, binding.ref.facetId) != null) return false
            upsert(binding)
            return true
        }

        override suspend fun upsert(binding: ProviderReadingBinding) {
            values[binding.id] = binding
        }

        override suspend fun markUnavailable(bindingId: String, updatedAt: Long) {
            values[bindingId]?.let { existing ->
                values[bindingId] = existing.copy(
                    availability = ProviderBindingAvailability.UNAVAILABLE,
                    updatedAt = updatedAt,
                )
            }
        }
    }
}
