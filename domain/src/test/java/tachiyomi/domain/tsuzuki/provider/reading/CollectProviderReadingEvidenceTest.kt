package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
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
        val recorder = CapturingProviderDiagnostics()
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
    }

    @Test
    fun `revoked or reconfigured provider cannot publish completed inventory`() = runTest {
        for (removeProvider in listOf(true, false)) {
            val original = registry().providers().single()
            var active = listOf(original)
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = DefaultProviderRegistry(registrations = { active }),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = {
                        active = if (removeProvider) {
                            emptyList()
                        } else {
                            listOf(original.copy(configurationFingerprint = "changed"))
                        }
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
            )

            val result = collector.execute(canonicalTitle.id)
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            result.snapshots shouldBe emptyList()
            result.partialEvidence shouldBe emptyList()
            result.cursorProgress shouldBe emptyList()
        }
    }

    @Test
    fun `invalidated preferred binding cannot publish terminal or timed out inventory`() = runTest {
        for (timeout in listOf(false, true)) {
            val bindings = MemoryBindingRepository()
            val original = registry().providers().single()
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
                        if (request.cursor != null) {
                            delay(30_000)
                            error("Collector deadline must cancel this request")
                        }
                        val binding = checkNotNull(bindings.get(canonicalTitle.id, original.descriptor.id, "en"))
                        bindings.markUnavailable(binding.id, 43L)
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderChapterObservation("chapter-one", "Chapter 1")),
                                nextCursor = if (timeout) ProviderCursor("next") else null,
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
            result.bindingCount shouldBe 0
            result.snapshots shouldBe emptyList()
            result.partialEvidence shouldBe emptyList()
            result.cursorProgress shouldBe emptyList()
            bindings.getByTitle(canonicalTitle.id).single().availability shouldBe
                ProviderBindingAvailability.UNAVAILABLE
        }
    }

    @Test
    fun `late revocation discards only the earlier completed provider lane`() = runTest {
        val first = registry().providers().single()
        val secondId = ProviderId("app.tsuzuki.other")
        val second = registry(provider = secondId).providers().single()
        var active = listOf(first, second)
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = DefaultProviderRegistry(registrations = { active }),
            gateway = object : ProviderReadingGateway {
                override suspend fun lookup(
                    providerId: ProviderId,
                    request: ProviderReadingLookupRequest,
                ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> = ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderWorkCandidate("work-1", "Dandadan", language = "en")),
                        nextCursor = null,
                    ),
                )

                override suspend fun chapters(
                    providerId: ProviderId,
                    request: ProviderReadingChaptersRequest,
                ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                    if (providerId == secondId) {
                        // The first lane has already returned its complete snapshot.
                        delay(100)
                        active = listOf(second)
                    }
                    return ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    if (providerId == secondId) "healthy-chapter" else "revoked-chapter",
                                    "Chapter 1",
                                ),
                            ),
                            nextCursor = null,
                        ),
                    )
                }

                override suspend fun pages(
                    providerId: ProviderId,
                    request: ProviderReadingPagesRequest,
                ): ProviderCallResult<ProviderReadingDelivery> = error("not used")
            },
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 1
        result.snapshots.shouldHaveSize(1)
        result.evidence.map { it.externalChapterKey } shouldBe listOf("healthy-chapter")
        result.partialEvidence shouldBe emptyList()
        result.cursorProgress shouldBe emptyList()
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
        coVerify(exactly = 0) { resolver.execute(canonicalTitle.id, false) }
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
    fun `cold metadata cache obtains verified authors before selecting source identity`(): Unit = runBlocking {
        assertMetadataRecovery(null)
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

    private suspend fun assertMetadataRecovery(cached: ResolvedMetadata?) {
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns null
        val resolver = mockk<ResolveCanonicalMetadata>()
        coEvery { resolver.cached(canonicalTitle.id) } returns cached
        coEvery { resolver.execute(canonicalTitle.id, false) } returns Result.success(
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
            canonicalTitleRepository = titleRepository(canonicalTitle),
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
        coVerify(exactly = 1) { resolver.execute(canonicalTitle.id, false) }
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
        coEvery { resolver.execute(canonicalTitle.id, false) } returns Result.success(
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
        coVerify(exactly = 1) { resolver.execute(canonicalTitle.id, false) }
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
        for (rivalAuthors in listOf(
            listOf("Arakawa Hiromu"),
            listOf("Arakawa Hiromu (荒川弘)"),
            listOf("Hiromu Arakawa (荒川 弘)"),
            emptyList(),
        )) {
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
    fun `research subtitle hints retain all edition words and leave strict identity unchanged`() {
        researchTitleSeparatorHints("Example: Precious Diary") shouldBe
            listOf("Example Precious Diary", "Example - Precious Diary")
        researchTitleSeparatorHints("Example： Precious Diary (Colored)") shouldBe
            listOf("Example Precious Diary (Colored)", "Example - Precious Diary (Colored)")
        researchTitleSeparatorHints("Example: Part II @comic") shouldBe
            listOf("Example Part II @comic", "Example - Part II @comic")
        researchTitleSeparatorHints("Example 12:30") shouldBe emptyList()
        researchTitleSeparatorHints("Example: A: B") shouldBe emptyList()
        researchTitleSeparatorHints("Example @comic") shouldBe emptyList()
        val strict = normalizeProviderWorkTitle("Example: Precious Diary")
        check(strict != normalizeProviderWorkTitle("Example Precious Diary"))
    }

    @Test
    fun `HID selection preserves exact Unicode title identity`(): Unit = runBlocking {
        val title = canonicalTitle.copy(displayTitle = "Café がく")
        for ((sourceTitle, expected) in listOf(
            "Cafe\u0301 か\u3099く" to true,
            "Cafe がく" to false,
            "Café かく" to false,
            "Café がく 2" to false,
        )) {
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(title),
                providerRegistry = registry(),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderWorkCandidate("work", sourceTitle, language = "en")),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = {
                        check(expected)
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
            )
            val result = collector.execute(title.id)
            result.bindingCount shouldBe if (expected) 1 else 0
            result.evidence.size shouldBe if (expected) 1 else 0
        }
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
        val safe = StructuredDiagnosticSanitizer.sanitize(lookupFailure)
        (safe != null) shouldBe true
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
    fun `provisional source preserves progress only for recoverable failures`() = runTest {
        val errors = listOf(
            ProviderError(ProviderErrorCode.TIMEOUT, retryable = true),
            ProviderError(ProviderErrorCode.PERMISSION_DENIED, retryable = false),
            ProviderError(ProviderErrorCode.NETWORK_POLICY, retryable = false),
            ProviderError(ProviderErrorCode.CHAPTER_IDENTITY_UNVERIFIED, retryable = false),
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
            ProviderError(
                ProviderErrorCode.SOURCE_READ_ERROR,
                retryable = false,
                sourceFailureCode = ProviderLookupFailureCode.INVALID_RESPONSE,
            ),
        )
        for (failure in errors) {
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
                                items = listOf("healthy-hid", "failed-hid").map { workId ->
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
                        val work = request.binding.externalWorkId
                        if (request.cursor != null) {
                            ProviderCallResult.Failure(failure)
                        } else {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    items = listOf(
                                        ProviderChapterObservation("chapter-$work", "Chapter 1", rawNumber = 1.0),
                                    ),
                                    nextCursor = if (work == "failed-hid") ProviderCursor("more") else null,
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
            val recoverable = failure.code == ProviderErrorCode.TIMEOUT
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            result.snapshots shouldBe emptyList()
            result.partialEvidence.mapNotNull { it.externalChapterKey }.toSet() shouldBe
                if (recoverable) setOf("chapter-healthy-hid", "chapter-failed-hid") else setOf("chapter-healthy-hid")
            result.cursorProgress.any { it.ref.externalWorkId == "failed-hid" } shouldBe recoverable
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
            result.complete shouldBe true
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
    fun `research collects only native provisional evidence for creditless catalog work`() = runTest {
        verifyCatalogResearchCollection(revoke = false)
    }

    @Test
    fun `research discards native preview after catalog permission is revoked`() = runTest {
        verifyCatalogResearchCollection(revoke = true)
    }

    @Test
    fun `research rejects duplicate HID with contradictory catalog references`() = runTest {
        verifyCatalogResearchCollection(revoke = false, conflicting = true)
    }

    @Test
    fun `research discards provisional metadata when durable catalog conflict arrives during continuation`() = runTest {
        verifyCatalogResearchCollection(revoke = false, conflictDuringContinuation = true)
    }

    @Test
    fun `research discards provisional author evidence when creator conflict arrives during continuation`() = runTest {
        verifyCatalogResearchCollection(revoke = false, conflictDuringContinuation = true, withAuthor = true)
    }

    @Test
    fun `research rejects changed catalog proof even when work verification enum is unchanged`() = runTest {
        verifyCatalogResearchCollection(revoke = false, changedProofDuringContinuation = true)
    }

    private suspend fun verifyCatalogResearchCollection(
        revoke: Boolean,
        conflicting: Boolean = false,
        conflictDuringContinuation: Boolean = false,
        withAuthor: Boolean = false,
        changedProofDuringContinuation: Boolean = false,
    ) {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val owner = IntegrationId("mangaupdates")
        val independentId = "123456789012345678"
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Independent Creator"), owner, externalId = independentId),
                externalIds = mapOf(owner to independentId),
            ),
            refreshedAt = 42L,
        )
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        var consent = true
        every {
            integrations.isGlobalCapabilityActive(owner, IntegrationCapability.METADATA_BASIC)
        } answers { consent }
        val observations = MemoryWorkSourceAssociationRepository()
        val bindings = MemoryBindingRepository()
        val ref = ProviderBindingRef(mangaAll, "en", "mangadot:317")
        val catalogVersions = mutableListOf<Int?>()
        var chapterRequests = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(
                canonicalTitle,
                listOf(
                    ExternalIdentity(canonicalTitle.id, owner.value, independentId, verified = true, createdAt = 1L),
                ),
            ),
            providerRegistry = registry(
                provider = mangaAll,
                versionCode = 11,
                configurationFingerprint = "catalog-test",
            ),
            gateway = gateway(
                lookupHandler = { request ->
                    if (requireNotNull(request.cursor).value.contains("mangadex")) {
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    } else {
                        catalogVersions += request.catalogEvidenceVersion
                        val candidate = ProviderWorkCandidate(
                            externalWorkId = ref.externalWorkId,
                            title = canonicalTitle.displayTitle,
                            url = "https://mangadot.net/manga/317",
                            authors = if (withAuthor) listOf("Independent Creator") else emptyList(),
                            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                            mangaUpdatesReferenceIds = listOf(independentId),
                        )
                        val items = if (conflicting) {
                            listOf(candidate, candidate.copy(mangaUpdatesReferenceIds = listOf("456")))
                        } else {
                            listOf(candidate)
                        }
                        ProviderCallResult.Success(ProviderPage(items, nextCursor = null))
                    }
                },
                chaptersHandler = { request ->
                    check(!conflicting) { "Conflicting catalog references must never request chapters" }
                    request.binding shouldBe ref
                    if (revoke) consent = false
                    chapterRequests++
                    if (conflictDuringContinuation && request.cursor != null) {
                        observations.observe(
                            requireNotNull(observations.get(ref)).copy(
                                workVerification = if (withAuthor) {
                                    ProviderWorkVerification.AUTHOR_CONFLICT
                                } else {
                                    ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
                                },
                                observedAt = 43L,
                                catalogIdentityFingerprint = null,
                            ),
                        )
                    }
                    if (changedProofDuringContinuation && request.cursor != null) {
                        observations.observe(
                            requireNotNull(observations.get(ref)).copy(
                                catalogIdentityFingerprint = "catalog-work-v1:" + "0".repeat(64),
                                observedAt = 43L,
                            ),
                        )
                    }
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadot:chapters:${110 + chapterRequests}",
                                    rawLabel = "Chapter $chapterRequests",
                                    rawNumber = chapterRequests.toDouble(),
                                    language = "en",
                                ),
                            ),
                            nextCursor = if (
                                (conflictDuringContinuation || changedProofDuringContinuation) && request.cursor == null
                            ) {
                                ProviderCursor("fixture-continuation")
                            } else {
                                null
                            },
                        ),
                    )
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            integrationRegistry = integrations,
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = observations,
            nativeMangaDotPortfolioResearch = true,
        )
        val result = collector.execute(canonicalTitle.id)
        catalogVersions shouldBe listOf(1)
        if (conflictDuringContinuation || changedProofDuringContinuation) chapterRequests shouldBe 2
        observations.get(ref)?.workVerification shouldBe when {
            conflictDuringContinuation && withAuthor -> ProviderWorkVerification.AUTHOR_CONFLICT
            conflicting || conflictDuringContinuation -> ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
            withAuthor -> ProviderWorkVerification.AUTHOR_CORROBORATED
            else -> ProviderWorkVerification.CATALOG_CORROBORATED
        }
        val savedProof = observations.get(ref)?.catalogIdentityFingerprint
        (savedProof != null) shouldBe (!conflicting && !conflictDuringContinuation && !withAuthor)
        val rejected = revoke || conflicting || conflictDuringContinuation || changedProofDuringContinuation
        result.partialEvidence.map { it.externalChapterKey } shouldBe
            if (rejected) emptyList() else listOf("mangadot:chapters:111")
        result.snapshots shouldBe emptyList()
        if (rejected) {
            result.cursorProgress shouldBe emptyList()
        } else {
            val progress = result.cursorProgress.single()
            progress.configurationFingerprint.startsWith("catalog-v2:") shouldBe true
            result.partialEvidence.single().providerMetadata?.catalogWorkFingerprint shouldBe savedProof
            progress.configurationFingerprint.contains(independentId) shouldBe false
        }
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `MangaDex-only research never schedules a MangaDot lookup in either facet`() = runTest {
        assertMangaDexResearchRouting(listOf("en", "pt-br"), setOf("mangadex"))
    }

    @Test
    fun `new MangaDex facets never schedule unsupported MangaDot research`() = runTest {
        assertMangaDexResearchRouting(listOf("pt", "es"), setOf("mangadex", "mangadot"))
    }

    private suspend fun assertMangaDexResearchRouting(facets: List<String>, sources: Set<String>) {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("kitsu")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Verified Author"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        for (facet in facets) {
            val cursors = mutableListOf<String>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11, facetId = facet),
                gateway = gateway(
                    lookupHandler = { request ->
                        request.requestedLanguage shouldBe facet
                        cursors += requireNotNull(request.cursor).value
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    },
                    chaptersHandler = { error("No match must not open a chapter inventory") },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                nativeMangaDotPortfolioResearch = true,
                researchSourceIds = sources,
            )
            collector.execute(canonicalTitle.id)
            cursors.isNotEmpty() shouldBe true
            cursors.all { it.contains("\"mangadex\"") && !it.contains("\"mangadot\"") } shouldBe true
        }
    }

    @Test
    fun `unsigned research lanes retain native MangaDot evidence despite a slow MangaDex lookup`() = runTest {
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
        val dotId = "mangadot:317"
        var dotLookups = 0
        var dexLookups = 0
        var dotReads = 0
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11),
            gateway = gateway(
                lookupHandler = { request ->
                    val cursor = requireNotNull(request.cursor).value
                    if (cursor.contains("\"mangadex\"")) {
                        dexLookups++
                        delay(30_000)
                        error("lookup must time out")
                    } else {
                        check(cursor.contains("\"mangadot\""))
                        dotLookups++
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = dotId,
                                        title = "Dandadan",
                                        url = "https://mangadot.net/manga/317",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    ),
                                ),
                                nextCursor = ProviderCursor("next-dot-page"),
                            ),
                        )
                    }
                },
                chaptersHandler = { request ->
                    request.binding.externalWorkId shouldBe dotId
                    dotReads++
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadot:chapters:111",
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
            nativeMangaDotPortfolioResearch = true,
        )
        val result = collector.execute(canonicalTitle.id)
        dexLookups shouldBe 1
        dotLookups shouldBe 1
        dotReads shouldBe 1
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:111"
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        observed.getByTitle(canonicalTitle.id).single().workVerification shouldBe
            ProviderWorkVerification.AUTHOR_CORROBORATED
    }

    @Test
    fun `empty preferred binding reuses native alternative in each supported facet`() = runTest {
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
        for (language in listOf("en", "pt-br")) {
            val saved = ProviderReadingBinding(
                id = "saved-dex",
                canonicalTitleId = canonicalTitle.id,
                ref = ProviderBindingRef(mangaAll, language, "mangadex:11111111-2222-4333-8444-555555555555"),
                verification = ProviderBindingVerification.EXACT,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 3L,
                updatedAt = 4L,
            )
            val bindings = MemoryBindingRepository().apply { upsert(saved) }
            val observed = MemoryWorkSourceAssociationRepository()
            val readWorks = mutableListOf<String>()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11, facetId = language),
                gateway = gateway(
                    lookupHandler = { request ->
                        request.requestedLanguage shouldBe language
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = "mangadot:317",
                                        title = canonicalTitle.displayTitle,
                                        url = "https://mangadot.net/manga/317",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { request ->
                        readWorks += request.binding.externalWorkId
                        request.binding.facetId shouldBe language
                        ProviderCallResult.Success(
                            ProviderPage(
                                if (request.binding == saved.ref) {
                                    emptyList()
                                } else {
                                    listOf(
                                        ProviderChapterObservation(
                                            providerChapterId = "mangadot:chapters:111",
                                            rawLabel = "Chapter 1",
                                            rawNumber = 1.0,
                                            language = language,
                                        ),
                                    )
                                },
                                nextCursor = null,
                            ),
                        )
                    },
                    expectedProviderId = mangaAll,
                    nativeCoverageGranted = true,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = observed,
            )
            val result = collector.execute(canonicalTitle.id)
            result.bindingCount shouldBe 1
            result.snapshots.single().evidence shouldBe emptyList()
            result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:111"
            readWorks shouldBe listOf(saved.ref.externalWorkId, "mangadot:317")
            bindings.getByTitle(canonicalTitle.id) shouldBe listOf(saved)
        }
    }

    @Test
    fun `healthy preferred inventory survives independent supplemental source success or timeout`() = runTest {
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
        for (scenario in listOf("success", "timeout", "revoked")) {
            val slow = scenario == "timeout"
            var granted = true
            val saved = ProviderReadingBinding(
                id = "saved-dex",
                canonicalTitleId = canonicalTitle.id,
                ref = ProviderBindingRef(mangaAll, "en", "mangadex:11111111-2222-4333-8444-555555555555"),
                verification = ProviderBindingVerification.EXACT,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = 3L,
                updatedAt = 4L,
            )
            val bindings = MemoryBindingRepository().apply { upsert(saved) }
            val observed = MemoryWorkSourceAssociationRepository()
            val reads = mutableListOf<String>()
            var scopedLookups = 0
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11),
                gateway = gateway(
                    lookupHandler = { request ->
                        check(requireNotNull(request.cursor).value.contains("\"mangadot\""))
                        scopedLookups++
                        if (slow) delay(30_000)
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = "mangadot:317",
                                        title = canonicalTitle.displayTitle,
                                        url = "https://mangadot.net/manga/317",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { request ->
                        reads += request.binding.externalWorkId
                        val key = if (request.binding == saved.ref) {
                            "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                        } else {
                            if (scenario == "revoked") granted = false
                            "mangadot:chapters:111"
                        }
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(ProviderChapterObservation(key, "Ch. 1", rawNumber = 1.0, language = "en")),
                                nextCursor = null,
                            ),
                        )
                    },
                    expectedProviderId = mangaAll,
                    nativeCoverageGranted = true,
                    supplementalSources = setOf("mangadot", "unknown"),
                    supplementalGrant = { granted },
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = observed,
            )
            val result = collector.execute(canonicalTitle.id)
            result.bindingCount shouldBe 1
            result.snapshots.single().evidence.single().externalChapterKey shouldBe
                "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            result.partialEvidence.map { it.externalChapterKey } shouldBe
                if (scenario == "success") listOf("mangadot:chapters:111") else emptyList()
            reads.count { it == saved.ref.externalWorkId } shouldBe 1
            reads.count { it == "mangadot:317" } shouldBe if (slow) 0 else 1
            scopedLookups shouldBe 1
            bindings.getByTitle(canonicalTitle.id) shouldBe listOf(saved)
        }
    }

    @Test
    fun `ordinary collector admits native coverage only with Host grant and independent creator evidence`() = runTest {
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
        for ((version, grant, creator) in listOf(
            Triple(11L, true, "Arakawa Hiromu"),
            Triple(11L, false, "Arakawa Hiromu"),
            Triple(10L, true, "Arakawa Hiromu"),
            Triple(11L, true, "Unrelated Person"),
        )) {
            val bindings = MemoryBindingRepository()
            val observed = MemoryWorkSourceAssociationRepository()
            var reads = 0
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = version),
                gateway = gateway(
                    lookupHandler = {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = "mangadot:317",
                                        title = canonicalTitle.displayTitle,
                                        url = "https://mangadot.net/manga/317",
                                        authors = listOf(creator),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    ),
                                    ProviderWorkCandidate(
                                        externalWorkId = "mangadex:unverified",
                                        title = canonicalTitle.displayTitle,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    },
                    chaptersHandler = { request ->
                        request.binding.externalWorkId shouldBe "mangadot:317"
                        reads++
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        providerChapterId = "mangadot:chapters:111",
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
                    nativeCoverageGranted = grant,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                canonicalMetadataSnapshotRepository = metadata,
                workSourceAssociationRepository = observed,
            )
            val result = collector.execute(canonicalTitle.id)
            val expected = version == 11L && grant && creator == "Arakawa Hiromu"
            reads shouldBe if (expected) 1 else 0
            result.partialEvidence.map { it.externalChapterKey } shouldBe
                if (expected) listOf("mangadot:chapters:111") else emptyList()
            result.snapshots shouldBe emptyList()
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        }
    }

    @Test
    fun `research checks observed aliases before another broad primary search page`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
        )
    }

    @Test
    fun `research next batch reaches verified alias beyond first six without binding`() = runTest {
        verifyResearchAliasBatch(
            1,
            (1..12).map { "Variant $it" },
            "Variant 8",
            listOf("Variant 6", "Variant 7", "Variant 8"),
        )
    }

    @Test
    fun `research short alias inventory retries primary batch without inventing names`() = runTest {
        verifyResearchAliasBatch(
            3,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
        )
    }

    @Test
    fun `late author qualified alias retains time for native coverage outside lookup deadline`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
            slowLookup = true,
        )
    }

    @Test
    fun `slow rival preview does not discard already verified native coverage`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
            slowRival = true,
        )
    }

    @Test
    fun `research retains creator conflict across aliases without native preview`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
            conflictingFirst = true,
        )
    }

    @Test
    fun `mangadex retains creator conflict across aliases even without first page coverage`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
            conflictingFirst = true,
            source = "mangadex",
        )
    }

    @Test
    fun `native preview uses corroborated duplicate once despite missing credit in earlier row`() = runTest {
        verifyResearchAliasBatch(
            0,
            listOf("Verified Alias"),
            "Verified Alias",
            listOf(canonicalTitle.displayTitle, "Verified Alias"),
            incompleteDuplicate = true,
        )
    }

    private suspend fun verifyResearchAliasBatch(
        batch: Int,
        aliases: List<String>,
        desiredAlias: String,
        expectedQueries: List<String>,
        slowLookup: Boolean = false,
        slowRival: Boolean = false,
        conflictingFirst: Boolean = false,
        incompleteDuplicate: Boolean = false,
        source: String = "mangadot",
    ) {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val metadataId = IntegrationId("mal")
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Kim Yong-Hwan"), metadataId, externalId = "verified"),
                externalIds = mapOf(metadataId to "verified"),
            ),
            refreshedAt = 42L,
        )
        val names = mockk<TitleNameObservationRepository>()
        coEvery { names.getByTitle(canonicalTitle.id) } returns aliases.map {
            TitleNameObservation(canonicalTitle.id, "mal", "english", it, 42L)
        }
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every {
            integrations.isGlobalCapabilityActive(metadataId, IntegrationCapability.METADATA_BASIC)
        } returns true
        val workId = if (source == "mangadex") {
            "mangadex:12345678-1234-1234-1234-123456789abc"
        } else {
            "mangadot:317"
        }
        val otherSource = if (source == "mangadex") "mangadot" else "mangadex"
        val dotQueries = mutableListOf<String>()
        var dotReads = 0
        val incomplete = if (incompleteDuplicate) {
            ProviderWorkCandidate(
                externalWorkId = workId,
                title = desiredAlias,
                url = "https://mangadot.net/manga/317",
                authors = emptyList(),
                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            )
        } else {
            null
        }
        val bindings = MemoryBindingRepository()
        val associations = MemoryWorkSourceAssociationRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11),
            gateway = gateway(
                lookupHandler = { request ->
                    val cursor = requireNotNull(request.cursor).value
                    if (cursor.contains(otherSource)) {
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    } else {
                        val query = request.titles.single()
                        dotQueries += query
                        if (slowLookup) delay(5_000)
                        if (query == canonicalTitle.displayTitle) {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    items = if (conflictingFirst) {
                                        listOf(
                                            ProviderWorkCandidate(
                                                externalWorkId = workId,
                                                title = query,
                                                url = "https://mangadot.net/manga/317",
                                                authors = listOf("Different Creator"),
                                                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                            ),
                                        )
                                    } else {
                                        emptyList()
                                    },
                                    nextCursor = if (conflictingFirst) null else ProviderCursor("broad-page-two"),
                                ),
                            )
                        } else if (query == desiredAlias) {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    listOfNotNull(
                                        incomplete,
                                        ProviderWorkCandidate(
                                            externalWorkId = workId,
                                            title = desiredAlias,
                                            url = "https://mangadot.net/manga/317",
                                            authors = listOf("Yonghwan Kim"),
                                            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                            coverageOutcome = if (source == "mangadex") {
                                                ProviderCoverageOutcome.OBSERVED
                                            } else {
                                                null
                                            },
                                            coverageObservedCount = if (source == "mangadex") 1 else null,
                                            coverageMinMilli = if (source == "mangadex") 1000 else null,
                                            coverageMaxMilli = if (source == "mangadex") 1000 else null,
                                        ),
                                    ) + if (slowRival) {
                                        listOf(
                                            ProviderWorkCandidate(
                                                externalWorkId = "mangadot:318",
                                                title = desiredAlias,
                                                url = "https://mangadot.net/manga/318",
                                                authors = listOf("Yonghwan Kim"),
                                                detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                            ),
                                        )
                                    } else {
                                        emptyList()
                                    },
                                    nextCursor = null,
                                ),
                            )
                        } else {
                            ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                        }
                    }
                },
                chaptersHandler = { request ->
                    dotReads++
                    check(!conflictingFirst) { "Conflicting source must not reach preview" }
                    if (slowRival && request.binding.externalWorkId == "mangadot:318") {
                        delay(30_000)
                        error("rival preview must time out")
                    }
                    if (slowLookup) delay(5_000)
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    providerChapterId = "mangadot:chapters:111",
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
            titleNameObservationRepository = names,
            integrationRegistry = integrations,
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = associations,
            nativeMangaDotPortfolioResearch = true,
            researchTitleQueryBatch = batch,
        )
        val result = collector.execute(canonicalTitle.id)
        dotQueries shouldBe expectedQueries
        if (incompleteDuplicate) dotReads shouldBe 1
        if (conflictingFirst) {
            dotReads shouldBe 0
            result.partialEvidence shouldBe emptyList()
            result.cursorProgress shouldBe emptyList()
            associations.getByTitle(canonicalTitle.id).single().workVerification shouldBe
                ProviderWorkVerification.AUTHOR_CONFLICT
        } else {
            result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:111"
        }
        result.snapshots shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
    }

    @Test
    fun `native preview resumes saved cursor without recreating the snapshot`() = runTest {
        verifyNativePreview("resume")
    }

    @Test
    fun `native preview restarts expired generation only after verifying fresh same work coverage`() = runTest {
        verifyNativePreview("expired")
    }

    @Test
    fun `native preview does not restart after malformed cursor response or challenge`() = runTest {
        verifyNativePreview("malformed")
        verifyNativePreview("challenge")
    }

    @Test
    fun `native preview is reused once and following pages use the actual continuation`() = runTest {
        verifyNativePreview("multipage")
    }

    @Test
    fun `native preview cannot replace a concurrently changed checkpoint`() = runTest {
        verifyNativePreview("changed")
    }

    @Test
    fun `native preview cannot reuse a cursor from a changed page count`() = runTest {
        verifyNativePreview("same-cursor-changed")
    }

    private suspend fun verifyNativePreview(mode: String) {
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
        val ref = ProviderBindingRef(mangaAll, "en", "mangadot:317")
        val cursor = ProviderCursor("m1:317:en:aaaaaaaaaaaaaaaa:200")
        val next = ProviderCursor("m1:317:en:aaaaaaaaaaaaaaaa:400")
        val cursors = mockk<ProviderProvisionalCursorRepository>(relaxed = true)
        var discarded = false
        var checkpointReads = 0
        coEvery { cursors.get(canonicalTitle.id, ref, 11, any()) } answers {
            checkpointReads++
            if (discarded) {
                null
            } else {
                ProviderProvisionalCursorCheckpoint(
                    canonicalTitle.id,
                    ref,
                    11L,
                    arg<String>(3),
                    if (mode == "changed" && checkpointReads > 1) next else cursor,
                    if (mode in setOf("changed", "same-cursor-changed") && checkpointReads > 1) 2 else 1,
                )
            }
        }
        coEvery { cursors.discard(any(), any()) } answers {
            arg<ProviderProvisionalCursorCheckpoint>(0).nextCursor shouldBe cursor
            discarded = true
        }
        val reads = mutableListOf<ProviderCursor?>()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll, versionCode = 11),
            gateway = gateway(
                lookupHandler = { request ->
                    if (requireNotNull(request.cursor).value.contains("mangadex")) {
                        ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderWorkCandidate(
                                        externalWorkId = ref.externalWorkId,
                                        title = canonicalTitle.displayTitle,
                                        url = "https://mangadot.net/manga/317",
                                        authors = listOf("Arakawa Hiromu"),
                                        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
                                    ),
                                ),
                                nextCursor = null,
                            ),
                        )
                    }
                },
                chaptersHandler = { request ->
                    reads += request.cursor
                    if (request.cursor == cursor && mode in setOf("expired", "malformed", "challenge")) {
                        ProviderCallResult.Failure(
                            ProviderError(
                                code = if (mode == "malformed") {
                                    ProviderErrorCode.MALFORMED_RESULT
                                } else {
                                    ProviderErrorCode.SOURCE_READ_ERROR
                                },
                                retryable = false,
                                sourceFailureCode = if (mode == "challenge") {
                                    ProviderLookupFailureCode.CHALLENGE_BLOCKED
                                } else {
                                    null
                                },
                                httpStatus = if (mode == "challenge") 403 else null,
                            ),
                        )
                    } else {
                        ProviderCallResult.Success(
                            ProviderPage(
                                listOf(
                                    ProviderChapterObservation(
                                        providerChapterId = if (request.cursor == next) {
                                            "mangadot:chapters:202"
                                        } else {
                                            "mangadot:chapters:201"
                                        },
                                        rawLabel = if (request.cursor == next) "Chapter 2" else "Chapter 1",
                                        rawNumber = if (request.cursor == next) 2.0 else 1.0,
                                        language = "en",
                                    ),
                                ),
                                nextCursor = if (mode == "multipage" && request.cursor == cursor) next else null,
                            ),
                        )
                    }
                },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = MemoryBindingRepository(),
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            canonicalMetadataSnapshotRepository = metadata,
            workSourceAssociationRepository = MemoryWorkSourceAssociationRepository(),
            provisionalCursorRepository = cursors,
            nativeMangaDotPortfolioResearch = true,
        )
        val result = collector.execute(canonicalTitle.id)
        if (mode == "resume") {
            reads shouldBe listOf(cursor)
            result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:201"
            result.cursorProgress.single().expectedCursor shouldBe cursor
            result.cursorProgress.single().nextCursor shouldBe null
        } else if (mode == "expired") {
            reads shouldBe listOf(cursor, null)
            result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:201"
            result.cursorProgress.single().expectedCursor shouldBe null
        } else if (mode == "same-cursor-changed") {
            reads shouldBe listOf(cursor, cursor)
            result.partialEvidence.single().externalChapterKey shouldBe "mangadot:chapters:201"
            result.cursorProgress.single().expectedCursor shouldBe cursor
            result.cursorProgress.single().completedPages shouldBe 3
            result.cursorProgress.single().nextCursor shouldBe null
        } else if (mode == "multipage" || mode == "changed") {
            reads shouldBe listOf(cursor, next)
            result.partialEvidence.map { it.externalChapterKey }.toSet() shouldBe if (mode == "multipage") {
                setOf("mangadot:chapters:201", "mangadot:chapters:202")
            } else {
                setOf("mangadot:chapters:202")
            }
            result.cursorProgress.single().expectedCursor shouldBe if (mode == "multipage") cursor else next
            result.cursorProgress.single().nextCursor shouldBe null
        } else {
            reads shouldBe listOf(cursor)
            result.partialEvidence shouldBe emptyList()
            result.cursorProgress shouldBe emptyList()
        }
        coVerify(exactly = if (mode == "expired") 1 else 0) { cursors.discard(any(), any()) }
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
    fun `partial lookup preserves typed source failure without authorizing a binding`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val recorder = CapturingProviderDiagnostics(captureActive = true)
        val bindings = MemoryBindingRepository()
        val collector = CollectProviderReadingEvidence(
            canonicalTitleRepository = titleRepository(canonicalTitle),
            providerRegistry = registry(provider = mangaAll),
            gateway = gateway(
                lookupHandler = { request ->
                    if (request.cursor == null) {
                        ProviderCallResult.Success(
                            ProviderPage(
                                items = listOf(ProviderWorkCandidate("mangadot:317", "Dandadan")),
                                nextCursor = ProviderCursor("next"),
                            ),
                        )
                    } else {
                        ProviderCallResult.Failure(
                            ProviderError(
                                code = ProviderErrorCode.SOURCE_READ_ERROR,
                                retryable = true,
                                sourceFailureCode = ProviderLookupFailureCode.HTTP_ERROR,
                                httpStatus = 429,
                            ),
                        )
                    }
                },
                chaptersHandler = { error("Incomplete lookup must not authorize chapters") },
                expectedProviderId = mangaAll,
            ),
            bindingRepository = bindings,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            clock = { 42L },
            diagnostics = recorder,
        )

        val result = collector.execute(canonicalTitle.id)
        result.complete shouldBe false
        result.bindingCount shouldBe 0
        result.snapshots shouldBe emptyList()
        result.partialEvidence shouldBe emptyList()
        bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        val lookup = recorder.events.single {
            it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                it.outcome != DiagnosticOutcome.STARTED
        }
        lookup.outcome shouldBe DiagnosticOutcome.PARTIAL
        lookup.attributes["provider_error_code"] shouldBe DiagnosticAttributeValue.Text("SOURCE_READ_ERROR")
        lookup.attributes["error_category"] shouldBe DiagnosticAttributeValue.Code(DiagnosticErrorCategory.HTTP)
        lookup.attributes["http_status"] shouldBe DiagnosticAttributeValue.Number(429)
        (StructuredDiagnosticSanitizer.sanitize(lookup) != null) shouldBe true
    }

    @Test
    fun `MangaAll never salvages malformed later pages or first-page transport failures`() = runBlocking<Unit> {
        for (failureCode in listOf(ProviderErrorCode.MALFORMED_RESULT, ProviderErrorCode.TIMEOUT)) {
            var requests = 0
            val recorder = CapturingProviderDiagnostics(captureActive = true)
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = ProviderId("app.tsuzuki.mangaall")),
                gateway = gateway(
                    lookupHandler = { request ->
                        requests++
                        if (request.cursor == null && failureCode == ProviderErrorCode.MALFORMED_RESULT) {
                            ProviderCallResult.Success(
                                ProviderPage(
                                    items = listOf(ProviderWorkCandidate("mangadot:317", "Dandadan")),
                                    nextCursor = ProviderCursor("next"),
                                ),
                            )
                        } else {
                            ProviderCallResult.Failure(ProviderError(failureCode, retryable = true))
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
            requests shouldBe if (failureCode == ProviderErrorCode.MALFORMED_RESULT) 2 else 1
            val outcome = recorder.events.single {
                it.name == DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT &&
                    it.outcome != DiagnosticOutcome.STARTED
            }
            outcome.outcome shouldBe DiagnosticOutcome.FAILED
        }
    }

    @Test
    fun `MangaAll transient primary failure or page limit allows alias without exact binding`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        for (primaryFailure in listOf(true, false)) {
            val names = mockk<TitleNameObservationRepository>()
            coEvery { names.getByTitle(canonicalTitle.id) } returns listOf(
                TitleNameObservation(
                    canonicalTitleId = canonicalTitle.id,
                    provider = "mal",
                    sourceKey = "english",
                    value = "Alternative",
                    updatedAt = 42L,
                ),
            )
            val integrations = mockk<IntegrationRegistry>(relaxed = true)
            every {
                integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
            } returns true
            val queries = mutableListOf<String>()
            val bindings = MemoryBindingRepository()
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll),
                gateway = gateway(
                    lookupHandler = { request ->
                        val query = request.titles.single()
                        queries += query
                        if (query == canonicalTitle.displayTitle) {
                            if (primaryFailure) {
                                ProviderCallResult.Failure(ProviderError(ProviderErrorCode.NETWORK_ERROR, true))
                            } else {
                                val offset = request.cursor?.value?.toIntOrNull() ?: 0
                                ProviderCallResult.Success(
                                    ProviderPage(emptyList(), ProviderCursor((offset + 1).toString())),
                                )
                            }
                        } else {
                            ProviderCallResult.Success(
                                ProviderPage(listOf(ProviderWorkCandidate("mangadex:alias", query)), null),
                            )
                        }
                    },
                    chaptersHandler = { error("Incomplete lookup cannot authorize an exact binding") },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = bindings,
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
            )
            val result = collector.execute(canonicalTitle.id)
            queries.last() shouldBe "Alternative"
            queries.size shouldBe if (primaryFailure) 2 else 9
            result.complete shouldBe false
            result.bindingCount shouldBe 0
            bindings.getByTitle(canonicalTitle.id) shouldBe emptyList()
        }
    }

    @Test
    fun `MangaAll never retries alias after explicit challenge or rate limit`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        for (status in listOf(403, 429)) {
            val names = mockk<TitleNameObservationRepository>()
            coEvery { names.getByTitle(canonicalTitle.id) } returns listOf(
                TitleNameObservation(
                    canonicalTitleId = canonicalTitle.id,
                    provider = "mal",
                    sourceKey = "english",
                    value = "Alternative",
                    updatedAt = 42L,
                ),
            )
            val integrations = mockk<IntegrationRegistry>(relaxed = true)
            every {
                integrations.isGlobalCapabilityActive(IntegrationId("mal"), IntegrationCapability.METADATA_BASIC)
            } returns true
            var requests = 0
            val collector = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll),
                gateway = gateway(
                    lookupHandler = {
                        requests++
                        ProviderCallResult.Failure(
                            ProviderError(
                                ProviderErrorCode.SOURCE_READ_ERROR,
                                retryable = true,
                                sourceFailureCode = if (status == 403) {
                                    ProviderLookupFailureCode.CHALLENGE_BLOCKED
                                } else {
                                    ProviderLookupFailureCode.HTTP_ERROR
                                },
                                httpStatus = status,
                            ),
                        )
                    },
                    chaptersHandler = { error("Refused source cannot authorize chapters") },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
            )
            collector.execute(canonicalTitle.id).complete shouldBe false
            requests shouldBe 1
        }
    }

    @Test
    fun `source scoped lookup stops refused aliases without suppressing an independent lane`() = runTest {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val catalog = IntegrationId("mal")
        val integrations = mockk<IntegrationRegistry>(relaxed = true)
        every { integrations.isGlobalCapabilityActive(catalog, IntegrationCapability.METADATA_BASIC) } returns true
        val names = mockk<TitleNameObservationRepository>()
        coEvery { names.getByTitle(canonicalTitle.id) } returns listOf(
            TitleNameObservation(canonicalTitle.id, "mal", "english", "Alternative", 42L),
        )
        val metadata = mockk<CanonicalMetadataSnapshotRepository>()
        coEvery { metadata.get(canonicalTitle.id) } returns CanonicalMetadataSnapshot(
            canonicalTitleId = canonicalTitle.id,
            configurationFingerprint = "current",
            metadata = ResolvedMetadata(
                authors = ProvenancedMetadata(listOf("Verified Author"), catalog, externalId = "verified"),
                externalIds = mapOf(catalog to "verified"),
            ),
            refreshedAt = 42L,
        )

        for (status in listOf(401, 403, 429)) {
            val dexQueries = mutableListOf<String>()
            val dotQueries = mutableListOf<String>()
            val result = CollectProviderReadingEvidence(
                canonicalTitleRepository = titleRepository(canonicalTitle),
                providerRegistry = registry(provider = mangaAll, versionCode = 11),
                gateway = gateway(
                    lookupHandler = { request ->
                        val cursor = requireNotNull(request.cursor).value
                        if (cursor.contains("\"mangadex\"")) {
                            dexQueries += request.titles.single()
                            ProviderCallResult.Failure(
                                ProviderError(
                                    ProviderErrorCode.SOURCE_READ_ERROR,
                                    retryable = true,
                                    sourceFailureCode = ProviderLookupFailureCode.HTTP_ERROR,
                                    httpStatus = status,
                                ),
                            )
                        } else {
                            check(cursor.contains("\"mangadot\""))
                            dotQueries += request.titles.single()
                            ProviderCallResult.Success(ProviderPage(emptyList(), nextCursor = null))
                        }
                    },
                    chaptersHandler = { error("No accepted work may open a chapter inventory") },
                    expectedProviderId = mangaAll,
                ),
                bindingRepository = MemoryBindingRepository(),
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                clock = { 42L },
                titleNameObservationRepository = names,
                integrationRegistry = integrations,
                canonicalMetadataSnapshotRepository = metadata,
                nativeMangaDotPortfolioResearch = true,
                researchSourceIds = setOf("mangadex", "mangadot"),
            ).execute(canonicalTitle.id)
            dexQueries shouldBe listOf(canonicalTitle.displayTitle)
            dotQueries shouldBe listOf(canonicalTitle.displayTitle, "Alternative")
            result.complete shouldBe false
            result.evidence shouldBe emptyList()
            result.partialEvidence shouldBe emptyList()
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
        versionCode: Long = 2,
        configurationFingerprint: String = "",
        facetId: String = "en",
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
                        contentLanguages = setOf(facetId),
                    ),
                    lifecycleStatus = ProviderLifecycleStatus.ENABLED,
                    facets = listOf(ProviderFacetRef(provider, facetId)),
                    configurationFingerprint = configurationFingerprint,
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
        nativeCoverageGranted: Boolean = false,
        supplementalSources: Set<String> = emptySet(),
        supplementalGrant: () -> Boolean = { true },
    ) = object : ProviderReadingGateway {
        override suspend fun nativeCoverageSourceIds(
            providerId: ProviderId,
            facetId: String?,
            artifactVersionCode: Long,
        ): Set<String> = if (supplementalGrant()) supplementalSources else emptySet()

        override suspend fun supportsNativeChapterCoverage(
            binding: ProviderBindingRef,
            artifactVersionCode: Long,
        ): Boolean = nativeCoverageGranted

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
            val conflict = ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
            val freshCatalog = association.workVerification == conflict ||
                association.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED
            if (current?.workVerification == conflict && !freshCatalog) return true
            val authorConflict = ProviderWorkVerification.AUTHOR_CONFLICT
            val freshAuthor = association.workVerification in setOf(
                authorConflict,
                ProviderWorkVerification.AUTHOR_CORROBORATED,
                conflict,
            )
            if (current?.workVerification == authorConflict && !freshAuthor) return true
            if (current == null || association.observedAt > current.observedAt ||
                (
                    association.observedAt == current.observedAt &&
                        association.workVerification in setOf(conflict, authorConflict)
                    )
            ) {
                values[association.ref] = association
            }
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
