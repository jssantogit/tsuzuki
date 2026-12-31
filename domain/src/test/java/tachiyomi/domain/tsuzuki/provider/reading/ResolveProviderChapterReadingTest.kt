package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.PersistedChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadata
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterDecimalFraction
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterIdentity
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterNumberingKind
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilityRef
import tachiyomi.domain.tsuzuki.provider.ProviderDescriptor
import tachiyomi.domain.tsuzuki.provider.ProviderFacetRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderPermissionSet
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.ProviderVersion
import tachiyomi.domain.tsuzuki.reader.model.PreparedChapterContent
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage

class ResolveProviderChapterReadingTest {

    private val providerId = ProviderId("org.example.reader")
    private val binding = ProviderReadingBinding(
        id = "binding-1",
        canonicalTitleId = "title-1",
        ref = ProviderBindingRef(providerId, "en", "work-1"),
        verification = ProviderBindingVerification.EXACT,
        availability = ProviderBindingAvailability.AVAILABLE,
        createdAt = 1,
        updatedAt = 1,
    )
    private val chapter = CanonicalChapter(
        id = "chapter-canonical-1",
        canonicalTitleId = "title-1",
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

    @Test
    fun `reader invalidation observes late evidence and provider changes`() = runTest {
        val evidenceChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val providerChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val rows = mutableListOf<PersistedChapterEvidence>()
        var enabled = true
        val repository = object : ChapterEvidenceRepository by evidenceRepository(rows) {
            override fun observeReadingChanges(canonicalTitleId: String, canonicalChapterId: String): Flow<Unit> =
                evidenceChanges
        }
        val reader = ResolveProviderChapterReading(
            canonicalChapterRepository = canonicalChapterRepository(chapter),
            evidenceRepository = repository,
            bindingRepository = bindingRepository(listOf(binding)),
            providerRegistry = DefaultProviderRegistry(
                registrations = { if (enabled) listOf(readingRegistration()) else emptyList() },
                changes = providerChanges,
            ),
            gateway = gateway { error("pages not expected") },
        )
        val observed = mutableListOf<List<ProviderChapterReadingOption>>()
        backgroundScope.launch {
            reader.observeOptionInvalidations(chapter.canonicalTitleId, chapter.id).collect {
                observed += reader.options(chapter.id)
            }
        }
        runCurrent()
        observed.last() shouldBe emptyList()
        rows += evidence(binding, "late-chapter", chapter.id)
        evidenceChanges.emit(Unit)
        runCurrent()
        observed.last().single().providerChapterId shouldBe "late-chapter"
        enabled = false
        providerChanges.emit(Unit)
        runCurrent()
        observed.last() shouldBe emptyList()
    }

    @Test
    fun `resolves only Provider evidence belonging to an available exact binding`(): Unit = runBlocking {
        val otherBinding = binding.copy(
            id = "binding-2",
            ref = ProviderBindingRef(providerId, "pt-br", "work-2"),
        )
        val resolver = resolver(
            bindings = listOf(binding, otherBinding),
            evidence = listOf(
                evidence(binding, "provider-chapter-1", mappedChapterId = chapter.id),
                evidence(otherBinding, "provider-chapter-2", mappedChapterId = "other-chapter"),
                persistedAddonEvidence(),
            ),
        )

        resolver.options(chapter.id) shouldBe listOf(
            ProviderChapterReadingOption(
                canonicalChapterId = chapter.id,
                bindingId = binding.id,
                providerId = providerId,
                facetId = "en",
                externalWorkId = "work-1",
                providerChapterId = "provider-chapter-1",
            ),
        )
    }

    @Test
    fun `same release with changed credits is one option but distinct chapter IDs survive`(): Unit = runBlocking {
        val original = evidence(binding, "release-1", chapter.id)
        fun credited(group: String) = original.copy(
            evidence = original.evidence.copy(
                providerMetadata = ProviderEvidenceMetadata(language = "en", scanlationGroup = group),
            ),
        )
        val second = evidence(binding, "release-2", chapter.id)
        val reader = resolver(
            bindings = listOf(binding),
            evidence = listOf(original, credited("Group A"), credited("Group B"), second),
        )

        val options = reader.options(chapter.id)
        options.map { it.providerChapterId } shouldBe listOf("release-1", "release-2")
        options.map { it.scanlationGroup } shouldBe listOf(null, null)
        options.map { it.readerSourceKey }.distinct().size shouldBe 2
    }

    @Test
    fun `explicitly confirmed edition uniquely outranks unresolved alternative Reader sources`(): Unit = runBlocking {
        val confirmed = binding.copy(verification = ProviderBindingVerification.USER_CONFIRMED)
        val alternateRef = ProviderBindingRef(providerId, "en", "work-other")
        val alternate = binding.copy(id = "binding-other", ref = alternateRef)
        val sourceAssociation = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = alternateRef,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 2,
        )
        val reader = resolver(
            bindings = listOf(confirmed),
            evidence = listOf(
                evidence(confirmed, "confirmed-chapter-1", mappedChapterId = chapter.id),
                evidence(alternate, "provisional-chapter-1", mappedChapterId = chapter.id),
            ),
            sourceAssociations = listOf(sourceAssociation),
        )
        val allOptions = reader.options(chapter.id)
        allOptions.size shouldBe 2
        reader.uniqueUserConfirmedOption(chapter.id, allOptions) shouldBe
            allOptions.single { it.bindingId == confirmed.id }

        val automatic = resolver(
            bindings = listOf(binding),
            evidence = listOf(
                evidence(binding, "confirmed-chapter-1", mappedChapterId = chapter.id),
                evidence(alternate, "provisional-chapter-1", mappedChapterId = chapter.id),
            ),
            sourceAssociations = listOf(sourceAssociation),
        )
        val unresolved = automatic.options(chapter.id)
        unresolved.size shouldBe 2
        automatic.uniqueUserConfirmedOption(chapter.id, unresolved) shouldBe null
    }

    @Test
    fun `two chapter variants under a single confirmed edition remain ambiguous`(): Unit = runBlocking {
        val confirmed = binding.copy(verification = ProviderBindingVerification.USER_CONFIRMED)
        val reader = resolver(
            bindings = listOf(confirmed),
            evidence = listOf(
                evidence(confirmed, "chapter-variant-one", mappedChapterId = chapter.id),
                evidence(confirmed, "chapter-variant-two", mappedChapterId = chapter.id),
            ),
        )
        val options = reader.options(chapter.id)
        options.size shouldBe 2
        reader.uniqueUserConfirmedOption(chapter.id, options) shouldBe null
        reader.uniqueUserConfirmedOption(
            chapter.id,
            options.map { it.copy(canonicalChapterId = "different-chapter") },
        ) shouldBe null
    }

    @Test
    fun `Reader accepts MangaFire subtitle volume on matching early numbered chapters`(): Unit = runBlocking {
        (1..6).forEach { number ->
            val canonical = chapter.copy(
                id = "canonical-$number",
                baseNumber = number,
                displayNumber = "$number",
                volume = null,
            )
            val observed = evidence(binding, "source-$number", mappedChapterId = canonical.id).copy(
                evidence = providerEvidence(
                    producerId = binding.ref.evidenceProducerId(),
                    externalChapterKey = "source-$number",
                ).copy(
                    rawLabel = "Ch. $number - Chapter $number - Volume 1 (1r0n)",
                    rawNumber = number.toDouble(),
                    volume = null,
                    title = "Chapter $number - Volume 1 (1r0n)",
                ),
            )
            val reader = resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = canonical,
            )
            reader.options(canonical.id).map { it.providerChapterId } shouldBe listOf("source-$number")
        }
    }

    @Test
    fun `Reader rejects inconsistent chapter subtitle even with matching leading volume`(): Unit = runBlocking {
        val observed = evidence(binding, "contradictory-subtitle", mappedChapterId = chapter.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "contradictory-subtitle",
            ).copy(
                rawLabel = "Vol. 1 Ch. 1 - Chapter 2 - Volume 1",
                rawNumber = 1.0,
                volume = 1,
                title = "Chapter 2 - Volume 1",
            ),
        )
        val reader = resolver(bindings = listOf(binding), evidence = listOf(observed))
        reader.options(chapter.id) shouldBe emptyList()
        reader.auditNoMatch(chapter.id).identityRejectionReason shouldBe
            ProviderReadingIdentityRejectionReason.CONFLICTING_CHAPTER_MARKERS

        val withoutVolume = observed.copy(
            evidence = observed.evidence.copy(
                rawLabel = "Ch. 1 - Chapter 2",
                volume = null,
            ),
        )
        resolver(bindings = listOf(binding), evidence = listOf(withoutVolume))
            .options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `Reader rejects a trailing foreign volume without a verified edition`(): Unit = runBlocking {
        val observed = evidence(binding, "foreign-subtitle", mappedChapterId = chapter.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "foreign-subtitle",
            ).copy(
                rawLabel = "Ch. 1 - Chapter 1 - Volume 112",
                rawNumber = 1.0,
                volume = null,
            ),
        )
        val reader = resolver(bindings = listOf(binding), evidence = listOf(observed))
        reader.options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `Reader accepts first chapter of volume one when the canonical volume is not yet known`(): Unit = runBlocking {
        val observed = evidence(binding, "one-volume-one", mappedChapterId = chapter.id).copy(
            evidence = providerEvidence(binding.ref.evidenceProducerId(), "one-volume-one").copy(
                rawLabel = "Vol. 1 Ch. 1 - Chapter 1 - Volume 1 (1r0n)",
                rawNumber = 1.0,
                volume = 1,
                title = "Chapter 1 - Volume 1 (1r0n)",
            ),
        )
        val reader = resolver(bindings = listOf(binding), evidence = listOf(observed))
        reader.options(chapter.id).map { it.providerChapterId } shouldBe listOf("one-volume-one")
        val wrong = observed.copy(
            evidence = observed.evidence.copy(
                rawLabel = "Vol. 112 Ch. 1 - Chapter 1 - Volume 112",
                volume = 112,
            ),
        )
        resolver(bindings = listOf(binding), evidence = listOf(wrong))
            .options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `Reader accepts numerically consistent volume evidence when catalog has no volume`(): Unit = runBlocking {
        listOf(2 to 1, 25 to 4, 100 to 12).forEach { (number, sourceVolume) ->
            val canonical = chapter.copy(
                id = "canonical-$number",
                baseNumber = number,
                displayNumber = "$number",
                volume = null,
            )
            val observed = evidence(binding, "source-$number", mappedChapterId = canonical.id).copy(
                evidence = providerEvidence(
                    producerId = binding.ref.evidenceProducerId(),
                    externalChapterKey = "source-$number",
                ).copy(
                    rawLabel = "Vol. $sourceVolume Ch. $number - Chapter $number",
                    rawNumber = number.toDouble(),
                    volume = sourceVolume,
                ),
            )
            resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = canonical,
            ).options(canonical.id).map { it.providerChapterId } shouldBe listOf("source-$number")
        }
    }

    @Test
    fun `Reader still blocks volume later than canonical global chapter number`(): Unit = runBlocking {
        val second = chapter.copy(id = "canonical-2", baseNumber = 2, displayNumber = "2", volume = null)
        val foreign = evidence(binding, "source-late-volume", mappedChapterId = second.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "source-late-volume",
            ).copy(rawLabel = "Vol. 112 Ch. 2", rawNumber = 2.0, volume = 112),
        )
        val reader = resolver(
            bindings = listOf(binding),
            evidence = listOf(foreign),
            canonicalChapter = second,
        )
        reader.options(second.id) shouldBe emptyList()
        reader.auditNoMatch(second.id).identityRejectionReason shouldBe
            ProviderReadingIdentityRejectionReason.CANONICAL_VOLUME_CONFLICT
    }

    @Test
    fun `Reader quarantines unqualified early-numbered extras but retains genuine prologues`(): Unit = runBlocking {
        val chapterZero = chapter.copy(id = "chapter-zero", displayNumber = "0", baseNumber = 0)
        val sourceZero = evidence(binding, "source-zero", mappedChapterId = chapterZero.id)
        val ambiguous = sourceZero.copy(
            evidence = sourceZero.evidence.copy(
                rawLabel = "Ch. 0 - Darkshine vs Garou",
                rawNumber = 0.0,
                title = "Darkshine vs Garou",
            ),
        )
        val quarantine = resolver(
            bindings = listOf(binding),
            evidence = listOf(ambiguous),
            canonicalChapter = chapterZero,
        )
        quarantine.options(chapterZero.id) shouldBe emptyList()
        quarantine.auditNoMatch(chapterZero.id).reason shouldBe
            ProviderReadingNoMatchReason.UNVERIFIED_EARLY_TITLE
        // Prologue is a distinct canonical type, not an alias for regular Ch. 0.
        val prologueChapter = chapter.copy(
            id = "chapter-prologue",
            type = CanonicalChapterType.PROLOGUE,
            baseNumber = null,
            displayNumber = "Prologue",
        )
        val prologue = ambiguous.copy(
            mappedCanonicalChapterId = prologueChapter.id,
            evidence = ambiguous.evidence.copy(
                rawLabel = "Ch. 0 - Prologue",
                title = "Prologue",
            ),
        )
        resolver(
            bindings = listOf(binding),
            evidence = listOf(prologue),
            canonicalChapter = prologueChapter,
        ).options(prologueChapter.id).size shouldBe 1

        val fraction = chapter.copy(
            id = "chapter-zero-point-two",
            displayNumber = "0.2",
            baseNumber = 0,
            part = 2,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = CanonicalChapterDecimalFraction.parse("2"),
        )
        val scene = ambiguous.copy(
            mappedCanonicalChapterId = fraction.id,
            evidence = ambiguous.evidence.copy(
                rawLabel = "Ch. 0.2 - Saitama vs Garou (not full)",
                rawNumber = 0.2,
                title = "Saitama vs Garou (not full)",
            ),
        )
        resolver(
            bindings = listOf(binding),
            evidence = listOf(scene),
            canonicalChapter = fraction,
        ).options(fraction.id) shouldBe emptyList()
        val explicitlyNumbered = scene.copy(
            evidence = scene.evidence.copy(
                rawLabel = "Ch. 0.2 - Chapter 0.2 Bonus",
                title = "Chapter 0.2 Bonus",
            ),
        )
        resolver(
            bindings = listOf(binding),
            evidence = listOf(explicitlyNumbered),
            canonicalChapter = fraction,
        ).options(fraction.id).size shouldBe 1
    }

    @Test
    fun `Reader rejects stale Provider chapter key mapped to another chapter`(): Unit = runBlocking {
        var pagesCalls = 0
        val stale = evidence(binding, "source-chapter-84", mappedChapterId = chapter.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "source-chapter-84",
            ).copy(
                rawLabel = "Ch. 84",
                rawNumber = 84.0,
            ),
        )
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(stale),
            gateway = gateway {
                pagesCalls++
                error("A mismatched chapter must never reach the Provider runtime")
            },
        )

        resolver.options(chapter.id) shouldBe emptyList()
        resolver.delivery(
            ProviderChapterReadingOption(
                canonicalChapterId = chapter.id,
                bindingId = binding.id,
                providerId = providerId,
                facetId = "en",
                externalWorkId = "work-1",
                providerChapterId = "source-chapter-84",
            ),
        ) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        pagesCalls shouldBe 0
    }

    @Test
    fun `Reader diagnoses a missing source chapter without calling it a provider outage`(): Unit = runBlocking {
        val zero = chapter.copy(id = "chapter-zero", displayNumber = "0", baseNumber = 0)
        val source = (1..3).map { number ->
            evidence(binding, "source-$number", mappedChapterId = null).copy(
                evidence = providerEvidence(binding.ref.evidenceProducerId(), "source-$number").copy(
                    rawLabel = "Ch. $number",
                    rawNumber = number.toDouble(),
                ),
            )
        }
        resolver(
            bindings = listOf(binding),
            evidence = source,
            canonicalChapter = zero,
        ).auditNoMatch(zero.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 1,
            providerEvidenceCount = 3,
            matchingNumberEvidenceCount = 0,
            mappedEvidenceCount = 0,
            mappedEligibleSourceEvidenceCount = 0,
            reason = ProviderReadingNoMatchReason.NO_MATCHING_SOURCE_CHAPTER,
        )
    }

    @Test
    fun `Reader distinguishes matching source chapters missing a canonical mapping`(): Unit = runBlocking {
        val noMap = evidence(binding, "source-1", mappedChapterId = null)
        resolver(
            bindings = listOf(binding),
            evidence = listOf(noMap),
        ).auditNoMatch(chapter.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 1,
            providerEvidenceCount = 1,
            matchingNumberEvidenceCount = 1,
            mappedEvidenceCount = 0,
            mappedEligibleSourceEvidenceCount = 0,
            reason = ProviderReadingNoMatchReason.NO_CANONICAL_MAPPING,
        )
    }

    @Test
    fun `Reader distinguishes no Provider evidence from ineligible source`(): Unit = runBlocking {
        resolver(
            bindings = listOf(binding),
            evidence = emptyList(),
        ).auditNoMatch(chapter.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 1,
            providerEvidenceCount = 0,
            matchingNumberEvidenceCount = 0,
            mappedEvidenceCount = 0,
            mappedEligibleSourceEvidenceCount = 0,
            reason = ProviderReadingNoMatchReason.NO_PROVIDER_EVIDENCE,
        )
    }

    @Test
    fun `Reader diagnoses mapped chapter evidence only belonging to a different HID`(): Unit = runBlocking {
        val other = binding.copy(
            id = "binding-other",
            ref = ProviderBindingRef(providerId, "en", "different-source"),
        )
        val observed = evidence(other, "external-ch-1", mappedChapterId = chapter.id)
        resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
        ).auditNoMatch(chapter.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 1,
            providerEvidenceCount = 1,
            matchingNumberEvidenceCount = 1,
            mappedEvidenceCount = 1,
            mappedEligibleSourceEvidenceCount = 0,
            mappedSourceIneligibilityReason = ProviderReadingMappedSourceIneligibilityReason.SOURCE_REFERENCE_MISSING,
            reason = ProviderReadingNoMatchReason.NO_ELIGIBLE_MAPPED_SOURCE,
        )
    }

    @Test
    fun `Reader reports identity rejection if a mapped source declares a mismatched volume`(): Unit = runBlocking {
        val wronglyMapped = evidence(binding, "wrong-volume", chapter.id).copy(
            evidence = providerEvidence(binding.ref.evidenceProducerId(), "wrong-volume").copy(
                rawLabel = "Vol. 112 Ch. 1",
                rawNumber = 1.0,
                volume = 112,
            ),
        )
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(wronglyMapped),
        )
        resolver.options(chapter.id) shouldBe emptyList()
        resolver.auditNoMatch(chapter.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 1,
            providerEvidenceCount = 1,
            matchingNumberEvidenceCount = 1,
            mappedEvidenceCount = 1,
            mappedEligibleSourceEvidenceCount = 1,
            reason = ProviderReadingNoMatchReason.IDENTITY_REJECTED,
            identityRejectionReason = ProviderReadingIdentityRejectionReason.CANONICAL_VOLUME_CONFLICT,
        )
    }

    @Test
    fun `Reader diagnoses unavailable source association without inventing chapter selection`(): Unit = runBlocking {
        resolver(
            bindings = emptyList(),
            evidence = listOf(evidence(binding, "source-1", mappedChapterId = chapter.id)),
        ).auditNoMatch(chapter.id) shouldBe ProviderReadingNoMatchAudit(
            eligibleSourceCount = 0,
            providerEvidenceCount = 1,
            matchingNumberEvidenceCount = 1,
            mappedEvidenceCount = 1,
            mappedEligibleSourceEvidenceCount = 0,
            mappedSourceIneligibilityReason = ProviderReadingMappedSourceIneligibilityReason.SOURCE_REFERENCE_MISSING,
            reason = ProviderReadingNoMatchReason.NO_ELIGIBLE_SOURCE,
        )
    }

    @Test
    fun `stale corroboration blocks automatic reading but preserves explicit choice`() = runBlocking<Unit> {
        val stale = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = binding.ref,
            workVerification = ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
            requiresBibliographicRevalidation = true,
        )
        val observed = evidence(binding, "source-1", chapter.id)
        val reader = resolver(listOf(binding), listOf(observed), sourceAssociations = listOf(stale))
        reader.options(chapter.id) shouldBe emptyList()
        reader.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0
        resolver(emptyList(), listOf(observed), sourceAssociations = listOf(stale))
            .options(chapter.id) shouldBe emptyList()

        val confirmed = binding.copy(verification = ProviderBindingVerification.USER_CONFIRMED)
        resolver(listOf(confirmed), listOf(observed), sourceAssociations = listOf(stale))
            .options(chapter.id).map { it.providerChapterId } shouldBe listOf("source-1")
        val renewed = stale.copy(
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            requiresBibliographicRevalidation = false,
            observedAt = 200L,
        )
        resolver(listOf(binding), listOf(observed), sourceAssociations = listOf(renewed))
            .options(chapter.id).map { it.providerChapterId } shouldBe listOf("source-1")
    }

    @Test
    fun `portfolio cannot bypass a newer bibliographic anchor on the same automatic binding`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val registry = DefaultProviderRegistry(registrations = { listOf(readingRegistration(provider = mangaAll)) })
        val anchored = binding.copy(
            ref = ProviderBindingRef(mangaAll, "en", "mangafire:729pj"),
            newerBibliographicAnchorAt = 200L,
        )
        val association = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = anchored.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
        )
        val observed = evidence(anchored, "mangafire:101", chapter.id).let {
            it.copy(evidence = it.evidence.copy(providerMetadata = ProviderEvidenceMetadata(language = "en")))
        }
        val stale = resolver(
            listOf(anchored),
            listOf(observed),
            providerRegistry = registry,
            sourceAssociations = listOf(association),
        )
        val staleEvaluation = stale.optionsWithFunnel(chapter.id)
        staleEvaluation.options shouldBe emptyList()
        val revalidationReason = ProviderReadingSourceAuthorizationRejectionReason.BIBLIOGRAPHIC_REVALIDATION_REQUIRED
        staleEvaluation.funnel.facets.getValue(ReaderCandidateFacet.from(anchored.ref)).rejections.keys shouldContain
            ProviderReadingOptionRejection(
                ProviderReadingOptionRejectionReason.SOURCE_NOT_AUTHORIZED,
                authorizationReason = revalidationReason,
            )
        val audit = stale.auditNoMatch(chapter.id)
        audit.eligibleSourceCount shouldBe 0
        audit.mappedKnownSourceCount shouldBe 1
        audit.mappedActiveSourceCount shouldBe 1
        audit.mappedSourceIneligibilityReason shouldBe
            ProviderReadingMappedSourceIneligibilityReason.SOURCE_NOT_AUTHORIZED

        val flagged = resolver(
            emptyList(),
            listOf(observed),
            providerRegistry = registry,
            sourceAssociations = listOf(association.copy(requiresBibliographicRevalidation = true)),
        )
        flagged.options(chapter.id) shouldBe emptyList()
        flagged.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0

        val renewed = resolver(
            listOf(anchored),
            listOf(observed),
            providerRegistry = registry,
            sourceAssociations = listOf(association.copy(observedAt = 201L)),
        )
        renewed.options(chapter.id).single().bindingId shouldBe anchored.id
    }

    @Test
    fun `healthy registered source that became unavailable is not diagnosed as unregistered`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val unavailable = binding.copy(
            ref = ProviderBindingRef(mangaAll, "en", "mangafire:729pj"),
            availability = ProviderBindingAvailability.UNAVAILABLE,
        )
        val observed = evidence(unavailable, "mangafire:101", chapter.id).let {
            it.copy(evidence = it.evidence.copy(providerMetadata = ProviderEvidenceMetadata(language = "en")))
        }
        val evaluation = resolver(
            bindings = listOf(unavailable),
            evidence = listOf(observed),
            providerRegistry = DefaultProviderRegistry(
                registrations = { listOf(readingRegistration(provider = mangaAll)) },
            ),
        ).optionsWithFunnel(chapter.id)

        evaluation.options shouldBe emptyList()
        evaluation.funnel.facets.getValue(ReaderCandidateFacet.from(unavailable.ref)).rejections.keys shouldContain
            ProviderReadingOptionRejection(
                ProviderReadingOptionRejectionReason.SOURCE_NOT_AUTHORIZED,
                authorizationReason = ProviderReadingSourceAuthorizationRejectionReason.BINDING_UNAVAILABLE,
            )
    }

    @Test
    fun `paused source families do not count as Reader eligible in code16`() = runBlocking<Unit> {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val paused = binding.copy(
            ref = ProviderBindingRef(mangaAll, "en", "kagane:fixture"),
        )
        val association = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = paused.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
        )
        val observed = evidence(paused, "kagane:fixture:chapter1", chapter.id).let {
            it.copy(evidence = it.evidence.copy(providerMetadata = ProviderEvidenceMetadata(language = "en")))
        }
        val registration = readingRegistration(provider = mangaAll)
        val current = registration.copy(
            descriptor = registration.descriptor.copy(version = ProviderVersion("0.7.3", 16)),
        )
        val reader = resolver(
            bindings = listOf(paused),
            evidence = listOf(observed),
            sourceAssociations = listOf(association),
            providerRegistry = DefaultProviderRegistry(registrations = { listOf(current) }),
        )
        reader.options(chapter.id) shouldBe emptyList()
        val audit = reader.auditNoMatch(chapter.id)
        audit.eligibleSourceCount shouldBe 0
        audit.mappedKnownSourceCount shouldBe 1
        audit.mappedActiveSourceCount shouldBe 0
        audit.mappedSourceIneligibilityReason shouldBe
            ProviderReadingMappedSourceIneligibilityReason.SOURCE_NOT_AUTHORIZED
        reader.optionsWithFunnel(chapter.id).funnel.facets.getValue(ReaderCandidateFacet.from(paused.ref))
            .eligibleWorks shouldBe 0
    }

    @Test
    fun `legacy binding cannot read a source owned by a different canonical title`() = runBlocking<Unit> {
        val foreign = ProviderWorkSourceAssociation(
            canonicalTitleId = "different-title",
            ref = binding.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
        )
        val observed = evidence(binding, "source-1", chapter.id)
        for (verification in ProviderBindingVerification.entries) {
            val reader = resolver(
                bindings = listOf(binding.copy(verification = verification)),
                evidence = listOf(observed),
                sourceAssociations = listOf(foreign),
            )
            reader.options(chapter.id) shouldBe emptyList()
            reader.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0
        }
    }

    @Test
    fun `page result is rejected when source authority changes while request is in flight`() = runBlocking<Unit> {
        val sources = mutableListOf(
            ProviderWorkSourceAssociation(
                canonicalTitleId = chapter.canonicalTitleId,
                ref = binding.ref,
                workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                observedAt = 100L,
            ),
        )
        val reader = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "source-1", chapter.id)),
            sourceAssociations = sources,
            gateway = gateway {
                sources[0] = sources.single().copy(
                    workVerification = ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
                    requiresBibliographicRevalidation = true,
                )
                ProviderCallResult.Success(
                    ProviderReadingDelivery.PageList(
                        pages = listOf(
                            ProviderPageRequest(
                                url = "https://cdn.example/page.jpg",
                                allowedOrigins = setOf("https://cdn.example"),
                            ),
                        ),
                    ),
                )
            },
        )
        val option = reader.options(chapter.id).single()
        (reader.delivery(option) is ProviderCallResult.Failure) shouldBe true
        reader.options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `source variant blocks automatic Reader but honors confirmed edition`(): Unit = runBlocking {
        val colorAssociation = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = binding.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT,
            observedAt = 2L,
        )
        val observed = evidence(binding, "source-1", mappedChapterId = chapter.id)
        val automatic = resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
            sourceAssociations = listOf(colorAssociation),
        )
        automatic.options(chapter.id) shouldBe emptyList()
        automatic.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0
        automatic.auditNoMatch(chapter.id).reason shouldBe ProviderReadingNoMatchReason.SOURCE_EDITION_EXCLUDED
        // Negative source-edition metadata is meaningful even without
        // independently verified authors of the canonical work.
        resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
            sourceAssociations = listOf(
                colorAssociation.copy(workVerification = ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED),
            ),
        ).options(chapter.id) shouldBe emptyList()

        val explicitlyChosen = resolver(
            bindings = listOf(binding.copy(verification = ProviderBindingVerification.USER_CONFIRMED)),
            evidence = listOf(observed),
            sourceAssociations = listOf(colorAssociation),
        )
        explicitlyChosen.options(chapter.id).map { it.providerChapterId } shouldBe listOf("source-1")
    }

    @Test
    fun `Reader rejects volume-sized page deliveries for unqualified regular chapter zero`(): Unit = runBlocking {
        val zero = chapter.copy(
            id = "chapter-canonical-0",
            displayNumber = "0",
            baseNumber = 0,
        )
        // Physical #176: source IDs served 182, 186 and 191 pages for
        // canonical Chapter 0. A long bundled volume can be advertised as
        // numeric zero while lacking independent volume identity.
        listOf(
            "9324579" to 182,
            "7336925" to 186,
            "7422102" to 191,
            // A54 code11 on 2026-11-02: One Punch-Man chapter 0 was routed
            // to an unrelated Saitama/Garou section, HID 729pj/id 5892072.
            // The 102-page delivery escaped the previous 120-page guard.
            "5892072" to 102,
        ).forEach { (sourceId, pageCount) ->
            val observed = evidence(binding, sourceId, mappedChapterId = zero.id).copy(
                evidence = providerEvidence(
                    producerId = binding.ref.evidenceProducerId(),
                    externalChapterKey = sourceId,
                ).copy(rawLabel = "Ch. 0", rawNumber = 0.0, volume = null),
            )
            val resolver = resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = zero,
                gateway = gateway {
                    ProviderCallResult.Success(
                        ProviderReadingDelivery.PageList(
                            (1..pageCount).map { index ->
                                ProviderPageRequest(
                                    url = "https://reader.example/pages/$index.jpg",
                                    allowedOrigins = setOf("https://reader.example"),
                                )
                            },
                        ),
                    )
                },
            )
            val options = resolver.options(zero.id)
            options.map { it.providerChapterId } shouldBe listOf(sourceId)
            resolver.preparedContent(options.single()) shouldBe ProviderCallResult.Failure(
                ProviderError(
                    ProviderErrorCode.CHAPTER_IDENTITY_UNVERIFIED,
                    retryable = false,
                    observedPageCount = pageCount,
                ),
            )
        }
    }

    @Test
    fun `Reader preserves genuine short chapter zero and does not ban prologues or fractions`(): Unit = runBlocking {
        val zero = chapter.copy(id = "regular-zero", displayNumber = "0", baseNumber = 0)
        val observed = evidence(binding, "real-short-zero", mappedChapterId = zero.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "real-short-zero",
            ).copy(rawLabel = "Ch. 0", rawNumber = 0.0, volume = null),
        )
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
            canonicalChapter = zero,
            gateway = gateway {
                ProviderCallResult.Success(
                    ProviderReadingDelivery.PageList(
                        (1..24).map { index ->
                            ProviderPageRequest(
                                url = "https://reader.example/pages/$index.jpg",
                                allowedOrigins = setOf("https://reader.example"),
                            )
                        },
                    ),
                )
            },
        )
        val option = resolver.options(zero.id).single()
        (resolver.preparedContent(option) is ProviderCallResult.Success) shouldBe true
    }

    @Test
    fun `Reader rejects a whole volume titled source mapped to chapter zero`(): Unit = runBlocking {
        val zero = chapter.copy(
            id = "volume-112-zero",
            displayNumber = "0",
            baseNumber = 0,
            volume = 112,
        )
        listOf("Volume 112", "Volume 112 Extra", "Vol. 112: Bonus").forEach { title ->
            val observed = evidence(binding, "volume-bundle", mappedChapterId = zero.id).copy(
                evidence = providerEvidence(binding.ref.evidenceProducerId(), "volume-bundle").copy(
                    rawLabel = "Vol. 112 Ch. 0 - $title",
                    rawNumber = 0.0,
                    volume = 112,
                    title = title,
                ),
            )
            val resolver = resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = zero,
            )
            resolver.options(zero.id) shouldBe emptyList()
            resolver.auditSourceIdentity(
                ProviderChapterReadingOption(
                    canonicalChapterId = zero.id,
                    bindingId = binding.id,
                    providerId = binding.ref.providerId,
                    facetId = binding.ref.facetId,
                    externalWorkId = binding.ref.externalWorkId,
                    providerChapterId = "volume-bundle",
                ),
            )?.sourceTitleIsVolumeContainer shouldBe true
        }
    }

    @Test
    fun `Reader preserves large correctly qualified chapter zero and large regular chapters`(): Unit = runBlocking {
        val numberedZero = chapter.copy(
            id = "volume-one-zero",
            displayNumber = "0",
            baseNumber = 0,
            volume = 1,
        )
        val ordinaryChapter = chapter.copy(id = "regular-one")
        val cases = listOf(
            Triple(numberedZero, "Vol. 1 Ch. 0", 0.0),
            Triple(ordinaryChapter, "Ch. 1", 1.0),
        )
        cases.forEach { (canonical, sourceLabel, number) ->
            val volume = if (canonical.id == numberedZero.id) 1 else null
            val observed = evidence(binding, "long-chapter", mappedChapterId = canonical.id).copy(
                evidence = providerEvidence(binding.ref.evidenceProducerId(), "long-chapter").copy(
                    rawLabel = sourceLabel,
                    rawNumber = number,
                    volume = volume,
                ),
            )
            val reader = resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = canonical,
                gateway = gateway {
                    ProviderCallResult.Success(
                        ProviderReadingDelivery.PageList(
                            (1..102).map { pageIndex ->
                                ProviderPageRequest(
                                    url = "https://reader.example/pages/$pageIndex.jpg",
                                    allowedOrigins = setOf("https://reader.example"),
                                )
                            },
                        ),
                    )
                },
            )
            val option = reader.options(canonical.id).single()
            (reader.preparedContent(option) is ProviderCallResult.Success) shouldBe true
        }
    }

    @Test
    fun `detailed Reader source identity is scoped to the exact selected chapter and HID`(): Unit = runBlocking {
        val canonical = chapter.copy(id = "volume-one-chapter-zero", baseNumber = 0, volume = 1)
        val source = evidence(binding, "source-with-metadata", mappedChapterId = canonical.id).copy(
            evidence = providerEvidence(binding.ref.evidenceProducerId(), "source-with-metadata").copy(
                rawLabel = "Vol. 1 Ch. 0 - Opening",
                rawNumber = 0.0,
                volume = 1,
                title = "Opening",
            ),
        )
        val reader = resolver(
            bindings = listOf(binding),
            evidence = listOf(source),
            canonicalChapter = canonical,
        )
        val selected = reader.options(canonical.id).single()
        reader.auditSourceIdentity(selected) shouldBe ProviderReadingSourceIdentityAudit(
            sourceNumberMilli = 0,
            sourceVolume = 1,
            labelHasExplicitVolumeMarker = true,
            sourceTitleIsVolumeContainer = false,
            sourceTitlePresent = true,
        )
        reader.auditSourceIdentity(selected.copy(providerChapterId = "different-id")) shouldBe null
        reader.auditSourceIdentity(selected.copy(externalWorkId = "different-hid")) shouldBe null
        reader.auditSourceIdentity(selected.copy(canonicalChapterId = "different-canonical-chapter")) shouldBe null
    }

    @Test
    fun `Reader rejects explicit label volume when source metadata omits it`(): Unit = runBlocking {
        val zero = chapter.copy(id = "chapter-canonical-0", displayNumber = "0", baseNumber = 0)
        val observed = evidence(binding, "volume-112-as-zero", mappedChapterId = zero.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "volume-112-as-zero",
            ).copy(rawLabel = "Vol. 112 Ch. 0", rawNumber = 0.0, volume = null),
        )
        resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
            canonicalChapter = zero,
        ).options(zero.id) shouldBe emptyList()
    }

    @Test
    fun `Reader rejects disguised chapter zero volume with short payload`(): Unit = runBlocking {
        val zero = chapter.copy(id = "canonical-zero", displayNumber = "0", baseNumber = 0)
        listOf(
            "Ch. 0 - Volume 112",
            "Ch. 0 - Vol. 112",
            "Chapter 0 - Volume 112",
        ).forEach { rawLabel ->
            val observed = evidence(binding, "volume-bundle", mappedChapterId = zero.id).copy(
                evidence = providerEvidence(
                    producerId = binding.ref.evidenceProducerId(),
                    externalChapterKey = "volume-bundle",
                ).copy(rawLabel = rawLabel, rawNumber = 0.0, volume = null),
            )
            resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = zero,
            ).options(zero.id) shouldBe emptyList()
        }
    }

    @Test
    fun `Reader allows independently volume-qualified regular chapter zero`(): Unit = runBlocking {
        val zero = chapter.copy(
            id = "chapter-canonical-vol-0",
            displayNumber = "0",
            baseNumber = 0,
            volume = 1,
        )
        val source = evidence(binding, "volume-1-chapter-0", mappedChapterId = zero.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "volume-1-chapter-0",
            ).copy(rawLabel = "Vol. 1 Ch. 0", rawNumber = 0.0, volume = 1),
        )
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(source),
            canonicalChapter = zero,
        )
        resolver.options(zero.id).map { it.providerChapterId } shouldBe
            listOf("volume-1-chapter-0")
    }

    @Test
    fun `Reader rejects an explicitly foreign volume even when the chapter number matches`(): Unit = runBlocking {
        val foreign = evidence(binding, "volume-112-chapter-1", mappedChapterId = chapter.id).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "volume-112-chapter-1",
            ).copy(
                rawLabel = "Vol. 112 Ch. 1",
                rawNumber = 1.0,
                volume = 112,
            ),
        )
        val reader = resolver(bindings = listOf(binding), evidence = listOf(foreign))

        // Canonical volume is unknown; volume 112 is a positive, conflicting
        // assertion, not a wildcard for canonical chapter one.
        reader.options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `Reader retains exact prologue and decimal chapter evidence without merging identities`(): Unit = runBlocking {
        val prologue = chapter.copy(
            id = "prologue-1",
            displayNumber = "Prologue 1",
            type = CanonicalChapterType.PROLOGUE,
        )
        val decimal = chapter.copy(
            id = "decimal-0-1",
            displayNumber = "0.1",
            baseNumber = 0,
            part = 1,
        )
        val cases = listOf(
            Triple(prologue, "Prologue 1", 1.0),
            Triple(decimal, "Ch. 0.1", 0.1),
        )
        cases.forEach { (canonical, rawLabel, rawNumber) ->
            val observed = evidence(
                binding,
                "source-" + canonical.id,
                mappedChapterId = canonical.id,
            ).copy(
                evidence = providerEvidence(
                    producerId = binding.ref.evidenceProducerId(),
                    externalChapterKey = "source-" + canonical.id,
                ).copy(
                    rawLabel = rawLabel,
                    rawNumber = rawNumber,
                ),
            )
            val resolver = resolver(
                bindings = listOf(binding),
                evidence = listOf(observed),
                canonicalChapter = canonical,
            )
            resolver.options(canonical.id).map { it.providerChapterId } shouldBe
                listOf("source-" + canonical.id)
        }
    }

    @Test
    fun `Reader accepts source decimal matching the precise canonical v2 numbering`(): Unit = runBlocking {
        val exact = chapter.copy(
            id = "exact-decimal",
            displayNumber = "0.1",
            baseNumber = 0,
            part = 1,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = CanonicalChapterDecimalFraction.parse("1"),
        )
        val observed = evidence(
            binding = binding,
            providerChapterId = "source-exact-decimal",
            mappedChapterId = exact.id,
        ).copy(
            evidence = providerEvidence(
                producerId = binding.ref.evidenceProducerId(),
                externalChapterKey = "source-exact-decimal",
            ).copy(rawLabel = "Ch. 0.1", rawNumber = 0.1),
        )
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(observed),
            canonicalChapter = exact,
        )

        resolver.options(exact.id).map { it.providerChapterId } shouldBe listOf("source-exact-decimal")
    }

    @Test
    fun `unavailable binding and stale unmatched Provider evidence are excluded`(): Unit = runBlocking {
        val unavailable = binding.copy(
            availability = ProviderBindingAvailability.UNAVAILABLE,
        )
        val resolver = resolver(
            bindings = listOf(unavailable),
            evidence = listOf(
                evidence(binding, "provider-chapter-1", mappedChapterId = chapter.id),
                PersistedChapterEvidence(
                    evidence = providerEvidence(
                        producerId = "provider-binding:stale",
                        externalChapterKey = "stale-chapter",
                    ),
                    mappedCanonicalChapterId = chapter.id,
                ),
            ),
        )

        resolver.options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `metadata-only chapter provider cannot be selected or invoked by Reader`(): Unit = runBlocking {
        var pagesCalls = 0
        val reader = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "metadata-only", chapter.id)),
            providerRegistry = DefaultProviderRegistry(
                registrations = {
                    listOf(
                        readingRegistration(
                            enabledCapabilities = setOf(
                                ProviderCapabilities.ReadingLookupV1,
                                ProviderCapabilities.ReadingChaptersV1,
                            ),
                        ),
                    )
                },
            ),
            gateway = gateway {
                pagesCalls++
                error("metadata-only provider cannot provide reading pages")
            },
        )
        val selected = ProviderChapterReadingOption(
            canonicalChapterId = chapter.id,
            bindingId = binding.id,
            providerId = providerId,
            facetId = "en",
            externalWorkId = "work-1",
            providerChapterId = "metadata-only",
        )
        reader.options(chapter.id) shouldBe emptyList()
        reader.delivery(selected) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        pagesCalls shouldBe 0
    }

    @Test
    fun `selected option is revalidated before requesting Provider pages`(): Unit = runBlocking {
        var pagesCalls = 0
        val gateway = gateway { request ->
            pagesCalls += 1
            request.binding shouldBe binding.ref
            request.providerChapterId shouldBe "provider-chapter-1"
            ProviderCallResult.Success(
                ProviderReadingDelivery.PageList(
                    listOf(
                        ProviderPageRequest(
                            url = "https://cdn.example/page.jpg",
                            allowedOrigins = setOf("https://cdn.example"),
                        ),
                    ),
                ),
            )
        }
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            gateway = gateway,
        )
        val option = resolver.options(chapter.id).single()

        resolver.delivery(option) shouldBe ProviderCallResult.Success(
            ProviderReadingDelivery.PageList(
                listOf(
                    ProviderPageRequest(
                        url = "https://cdn.example/page.jpg",
                        allowedOrigins = setOf("https://cdn.example"),
                    ),
                ),
            ),
        )
        pagesCalls shouldBe 1

        resolver.delivery(
            option.copy(providerChapterId = "forged"),
        ) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        pagesCalls shouldBe 1
    }

    @Test
    fun `maps Provider page delivery into provider-neutral Reader content`(): Unit = runBlocking {
        val gateway = gateway {
            ProviderCallResult.Success(
                ProviderReadingDelivery.PageList(
                    listOf(
                        ProviderPageRequest(
                            url = "https://cdn.example/page-1.jpg",
                            headers = mapOf("Referer" to "https://reader.example/"),
                            allowedOrigins = setOf("https://cdn.example"),
                        ),
                        ProviderPageRequest(
                            url = "https://cdn.example/page-2.jpg",
                            allowedOrigins = setOf("https://cdn.example"),
                        ),
                    ),
                ),
            )
        }
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            gateway = gateway,
        )
        val option = resolver.options(chapter.id).single()

        resolver.preparedContent(option) shouldBe ProviderCallResult.Success(
            PreparedChapterContent.HttpPages(
                pages = listOf(
                    PreparedHttpPage(
                        url = "https://cdn.example/page-1.jpg",
                        headers = mapOf("Referer" to "https://reader.example/"),
                        allowedOrigins = setOf("https://cdn.example"),
                    ),
                    PreparedHttpPage(
                        url = "https://cdn.example/page-2.jpg",
                        allowedOrigins = setOf("https://cdn.example"),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `verified managed Provider archive becomes Reader content`(): Unit = runBlocking {
        val gateway = gateway {
            ProviderCallResult.Success(
                ProviderReadingDelivery.ManagedFile(
                    resource = ProviderManagedResourceRef("managed:archive"),
                    format = ProviderManagedFileFormat.CBZ,
                ),
            )
        }
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            gateway = gateway,
            managedResources = ProviderManagedResourceResolver { providerId, resource, format ->
                if (
                    providerId == binding.ref.providerId &&
                    resource.value == "managed:archive" &&
                    format == ProviderManagedFileFormat.CBZ
                ) {
                    "content://provider/archive.cbz"
                } else {
                    null
                }
            },
        )

        resolver.preparedContent(resolver.options(chapter.id).single()) shouldBe
            ProviderCallResult.Success(
                PreparedChapterContent.CanonicalDownload(
                    uri = "content://provider/archive.cbz",
                    format = "CBZ",
                ),
            )
    }

    @Test
    fun `managed Provider files remain fail closed before host-owned promotion`(): Unit = runBlocking {
        val gateway = gateway {
            ProviderCallResult.Success(
                ProviderReadingDelivery.ManagedFile(
                    resource = ProviderManagedResourceRef("managed:archive"),
                    format = ProviderManagedFileFormat.CBZ,
                ),
            )
        }
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            gateway = gateway,
        )

        resolver.preparedContent(resolver.options(chapter.id).single()) shouldBe
            ProviderCallResult.Failure(
                ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
            )
    }

    @Test
    fun `missing canonical chapter fails closed without touching Provider runtime`(): Unit = runBlocking {
        var pagesCalls = 0
        val resolver = ResolveProviderChapterReading(
            canonicalChapterRepository = canonicalChapterRepository(chapter = null),
            evidenceRepository = evidenceRepository(emptyList()),
            bindingRepository = bindingRepository(listOf(binding)),
            providerRegistry = DefaultProviderRegistry(registrations = { listOf(readingRegistration()) }),
            gateway = gateway {
                pagesCalls += 1
                error("must not invoke")
            },
            managedResources = ProviderManagedResourceResolver.DenyAll,
        )
        val option = ProviderChapterReadingOption(
            canonicalChapterId = "missing",
            bindingId = binding.id,
            providerId = providerId,
            facetId = "en",
            externalWorkId = "work-1",
            providerChapterId = "provider-chapter-1",
        )

        resolver.options("missing") shouldBe emptyList()
        resolver.delivery(option) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        pagesCalls shouldBe 0
    }

    @Test
    fun `persisted Provider binding is rechecked when Provider becomes disabled`(): Unit = runBlocking {
        var lifecycle = ProviderLifecycleStatus.ENABLED
        var pagesCalls = 0
        val registry = DefaultProviderRegistry(registrations = {
            listOf(readingRegistration(lifecycle = lifecycle))
        })
        val resolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            providerRegistry = registry,
            gateway = gateway {
                pagesCalls++
                error("Disabled Provider must never reach the runtime")
            },
        )

        val staleOption = resolver.options(chapter.id).single()
        lifecycle = ProviderLifecycleStatus.DISABLED

        resolver.options(chapter.id) shouldBe emptyList()
        resolver.delivery(staleOption) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        pagesCalls shouldBe 0
    }

    @Test
    fun `persisted binding requires active reading capabilities and facet`(): Unit = runBlocking {
        val registrations = listOf(
            readingRegistration(
                enabledCapabilities = setOf(
                    ProviderCapabilities.ReadingLookupV1,
                    ProviderCapabilities.ReadingChaptersV1,
                ),
            ),
        )
        val capabilityResolver = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            providerRegistry = DefaultProviderRegistry(registrations = { registrations }),
        )
        capabilityResolver.options(chapter.id) shouldBe emptyList()

        val wrongFacet = resolver(
            bindings = listOf(binding),
            evidence = listOf(evidence(binding, "provider-chapter-1", chapter.id)),
            providerRegistry = DefaultProviderRegistry(registrations = {
                listOf(readingRegistration(facet = "pt-br"))
            }),
        )
        wrongFacet.options(chapter.id) shouldBe emptyList()
    }

    @Test
    fun `Reader resolves exact chapter evidence from a verified nonpreferred HID`(): Unit = runBlocking {
        val source = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = ProviderBindingRef(providerId, "en", "other-readable-hid"),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
        )
        var requests = 0
        val resolver = resolver(
            bindings = emptyList(),
            sourceAssociations = listOf(source),
            evidence = listOf(
                PersistedChapterEvidence(
                    evidence = providerEvidence(source.ref.evidenceProducerId(), "real-chapter-1"),
                    mappedCanonicalChapterId = chapter.id,
                ),
            ),
            gateway = gateway { request ->
                requests += 1
                request.binding shouldBe source.ref
                request.providerChapterId shouldBe "real-chapter-1"
                ProviderCallResult.Success(
                    ProviderReadingDelivery.PageList(
                        listOf(
                            ProviderPageRequest(
                                url = "https://cdn.example/real-1.jpg",
                                allowedOrigins = setOf("https://cdn.example"),
                            ),
                        ),
                    ),
                )
            },
        )
        val option = resolver.options(chapter.id).single()
        option.externalWorkId shouldBe "other-readable-hid"
        option.providerChapterId shouldBe "real-chapter-1"
        resolver.delivery(option) shouldBe ProviderCallResult.Success(
            ProviderReadingDelivery.PageList(
                listOf(
                    ProviderPageRequest(
                        url = "https://cdn.example/real-1.jpg",
                        allowedOrigins = setOf("https://cdn.example"),
                    ),
                ),
            ),
        )
        // Display attribution can change without altering the verified chapter.
        val withOldCredit = resolver.delivery(option.copy(scanlationGroup = "Outdated credit"))
        withOldCredit shouldBe resolver.delivery(option)
        requests shouldBe 3
    }

    @Test
    fun `Reader refuses stale mapping for author conflict or variant HID`(): Unit = runBlocking {
        val ref = ProviderBindingRef(providerId, "en", "unverified-edition")
        val persisted = PersistedChapterEvidence(
            providerEvidence(ref.evidenceProducerId(), "chapter-1"),
            mappedCanonicalChapterId = chapter.id,
        )
        for ((verification, qualification) in listOf(
            ProviderWorkVerification.AUTHOR_CONFLICT to ProviderSourceEditionQualification.UNRESOLVED,
            ProviderWorkVerification.AUTHOR_CORROBORATED to ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT,
        )) {
            val resolver = resolver(
                bindings = emptyList(),
                sourceAssociations = listOf(
                    ProviderWorkSourceAssociation(
                        canonicalTitleId = chapter.canonicalTitleId,
                        ref = ref,
                        workVerification = verification,
                        editionQualification = qualification,
                        observedAt = 100L,
                    ),
                ),
                evidence = listOf(persisted),
                gateway = gateway { error("Unsafe source cannot be delivered") },
            )
            resolver.options(chapter.id) shouldBe emptyList()
        }
    }

    @Test
    fun `Reader revokes an existing binding when independent author evidence conflicts`(): Unit = runBlocking {
        val conflict = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = binding.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CONFLICT,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 100L,
        )
        val reader = resolver(
            bindings = listOf(binding),
            sourceAssociations = listOf(conflict),
            evidence = listOf(evidence(binding, "chapter-1", chapter.id)),
            gateway = gateway { error("Conflicting work cannot be delivered") },
        )
        reader.options(chapter.id) shouldBe emptyList()
        reader.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0

        val titleConflict = resolver(
            bindings = listOf(binding),
            sourceAssociations = listOf(conflict.copy(workVerification = ProviderWorkVerification.TITLE_UNVERIFIED)),
            evidence = listOf(evidence(binding, "chapter-1", chapter.id)),
        )
        titleConflict.options(chapter.id) shouldBe emptyList()
        titleConflict.auditNoMatch(chapter.id).eligibleSourceCount shouldBe 0

        val unavailableCredits = resolver(
            bindings = listOf(binding),
            sourceAssociations = listOf(
                conflict.copy(workVerification = ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE),
            ),
            evidence = listOf(evidence(binding, "chapter-1", chapter.id)),
        )
        unavailableCredits.options(chapter.id).size shouldBe 1
    }

    @Test
    fun `MangaAll keeps source identities separate and hides unreadable metadata-only chapters`(): Unit = runBlocking {
        val mangaAllId = ProviderId("app.tsuzuki.mangaall")
        val fire = binding.copy(
            id = "mangaall-fire",
            ref = ProviderBindingRef(mangaAllId, "en", "mangafire:729pj"),
        )
        val dex = binding.copy(
            id = "mangaall-dex",
            ref = ProviderBindingRef(mangaAllId, "en", "mangadex:verified-work"),
        )
        val sourceAssociation = ProviderWorkSourceAssociation(
            canonicalTitleId = chapter.canonicalTitleId,
            ref = dex.ref,
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            observedAt = 2,
        )
        fun observed(
            target: ProviderReadingBinding,
            chapterId: String,
            language: String?,
            group: String? = null,
        ): PersistedChapterEvidence = evidence(target, chapterId, chapter.id).let { persisted ->
            persisted.copy(
                evidence = persisted.evidence.copy(
                    providerMetadata = ProviderEvidenceMetadata(language = language, scanlationGroup = group),
                ),
            )
        }

        var calls = 0
        val reader = resolver(
            bindings = listOf(fire),
            evidence = listOf(
                observed(fire, "mangafire:101", "en", "  Verified Scans  "),
                observed(dex, "mangadex:201", "en"),
                observed(dex, "mangafire:202", "en"),
                observed(fire, "mangafire:103", "pt-br"),
                observed(fire, "mangafire:104", null),
            ),
            sourceAssociations = listOf(sourceAssociation),
            providerRegistry = DefaultProviderRegistry(
                registrations = { listOf(readingRegistration(provider = mangaAllId)) },
            ),
            gateway = gateway {
                calls++
                error("A fabricated cross-source option must never invoke Reader pages")
            },
        )
        val options = reader.options(chapter.id)
        options.map { it.externalWorkId to it.providerChapterId } shouldBe listOf(
            "mangafire:729pj" to "mangafire:101",
        )
        options.map { it.contentSourceId } shouldBe listOf("mangafire")
        val evaluation = reader.optionsWithFunnel(chapter.id)
        evaluation.options shouldBe options
        val fireCounts = evaluation.funnel.facets.getValue(ReaderCandidateFacet.from(fire.ref))
        fireCounts.knownWorks shouldBe 1
        fireCounts.eligibleWorks shouldBe 1
        fireCounts.observedRows shouldBe 3
        fireCounts.mappedRows shouldBe 3
        fireCounts.preDedup shouldBe 1
        fireCounts.finalOptions shouldBe 1
        fireCounts.rejections.values.sum() shouldBe 2
        val dexCounts = evaluation.funnel.facets.getValue(ReaderCandidateFacet.from(dex.ref))
        dexCounts.mappedRows shouldBe 2
        dexCounts.finalOptions shouldBe 0
        dexCounts.rejections.values.sum() shouldBe 2
        reader.auditMangaAllOptionRejections(chapter.id) shouldBe mapOf(
            "mangadex" to mapOf(
                ProviderReadingOptionRejection(ProviderReadingOptionRejectionReason.SOURCE_KEY_OR_FACET_REJECTED) to 2,
            ),
            "mangafire" to mapOf(
                ProviderReadingOptionRejection(ProviderReadingOptionRejectionReason.SOURCE_LANGUAGE_MISMATCH) to 1,
                ProviderReadingOptionRejection(ProviderReadingOptionRejectionReason.SOURCE_LANGUAGE_MISSING) to 1,
            ),
        )
        options.map { it.scanlationGroup } shouldBe listOf("Verified Scans")
        val exact = options.single()
        exact.readerSourceKey shouldBe exact.copy(scanlationGroup = "Corrected Group").readerSourceKey
        (exact.readerSourceKey == exact.copy(providerChapterId = "mangafire:102").readerSourceKey) shouldBe false
        (exact.readerSourceKey == exact.copy(facetId = "pt-br").readerSourceKey) shouldBe false
        (exact.readerSourceKey == exact.copy(externalWorkId = "mangafire:other").readerSourceKey) shouldBe false
        MangaAllReadingIdentity.sourceId(dex.ref) shouldBe "mangadex"
        reader.uniqueUserConfirmedOption(chapter.id, options) shouldBe null
        val unsafe = ProviderChapterReadingOption(
            canonicalChapterId = chapter.id,
            bindingId = fire.id,
            providerId = mangaAllId,
            facetId = "en",
            externalWorkId = fire.ref.externalWorkId,
            providerChapterId = "mangafire:103",
        )
        reader.delivery(unsafe) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        reader.auditSourceIdentity(unsafe) shouldBe null
        calls shouldBe 0
    }

    @Test
    fun `access blocked history stays visible but cannot become a delivery`(): Unit = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val fire = binding.copy(
            id = "fire-history",
            ref = ProviderBindingRef(id, "en", "mangafire:work-fixture"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
        )
        val ball = binding.copy(
            id = "ball-history",
            ref = ProviderBindingRef(id, "en", "mangaball:work-fixture"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
        )
        val initial = readingRegistration(provider = id)
        val registration = initial.copy(
            descriptor = initial.descriptor.copy(version = ProviderVersion("0.7.6", 19)),
        )
        val rows = listOf(
            evidence(fire, "mangafire:101", chapter.id),
            evidence(ball, "mangaball:202", chapter.id),
            evidence(fire, "mangafire:invalid-language", chapter.id),
        ).mapIndexed { index, row ->
            row.copy(
                evidence = row.evidence.copy(
                    providerMetadata = ProviderEvidenceMetadata(language = if (index == 2) "es" else "en"),
                ),
            )
        }
        val accessBlock = ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING
        var materialConfigured = false
        var pageCalls = 0
        val unavailableGateway = gateway { error("delegated pages not expected") }
        val sourceGateway = object : ProviderReadingGateway by unavailableGateway, ProviderReadingAccessPreflight {
            override fun sourceAccessBlockReason(
                binding: ProviderBindingRef,
                artifactVersionCode: Long,
            ): ProviderReadingSourceAccessBlockReason? =
                accessBlock.takeIf {
                    !materialConfigured && artifactVersionCode in 19L..21L &&
                        MangaAllReadingIdentity.sourceId(binding) == "mangafire"
                }

            override suspend fun pages(
                providerId: ProviderId,
                request: ProviderReadingPagesRequest,
            ): ProviderCallResult<ProviderReadingDelivery> {
                pageCalls++
                request.binding shouldBe ball.ref
                return ProviderCallResult.Failure(ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false))
            }
        }
        val registry = DefaultProviderRegistry(registrations = { listOf(registration) })
        val reader = resolver(
            bindings = listOf(fire, ball),
            evidence = rows,
            providerRegistry = registry,
            gateway = sourceGateway,
        )
        val available = reader.options(chapter.id)
        available.single().bindingRef() shouldBe ball.ref
        val selector = reader.selectorOptions(chapter.id)
        selector.size shouldBe 2
        val blocked = selector.single { it.bindingRef() == fire.ref }
        blocked.accessBlockReason shouldBe accessBlock
        blocked.readerSourceKey shouldBe blocked.copy(accessBlockReason = null).readerSourceKey
        reader.uniqueUserConfirmedOption(chapter.id, selector)?.bindingRef() shouldBe ball.ref

        val evaluation = reader.optionsWithFunnel(chapter.id)
        evaluation.options shouldBe available
        evaluation.blockedOptions shouldBe listOf(blocked)
        val fireCounts = evaluation.funnel.facets.getValue(ReaderCandidateFacet.from(fire.ref))
        fireCounts.knownWorks shouldBe 1
        fireCounts.eligibleWorks shouldBe 0
        fireCounts.preDedup shouldBe 0
        fireCounts.finalOptions shouldBe 0
        val rejection = ProviderReadingOptionRejection(ProviderReadingOptionRejectionReason.ACCESS_PREREQUISITE_MISSING)
        fireCounts.rejections[rejection] shouldBe 1
        reader.delivery(blocked) shouldBe ProviderCallResult.Failure(accessBlock.toProviderError())
        reader.delivery(blocked.copy(accessBlockReason = null)) shouldBe
            ProviderCallResult.Failure(accessBlock.toProviderError())
        reader.delivery(available.single()) shouldBe
            ProviderCallResult.Failure(ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false))
        pageCalls shouldBe 1

        val onlyBlocked = resolver(
            bindings = listOf(fire),
            evidence = rows.filter { it.evidence.producerId == fire.ref.evidenceProducerId() },
            providerRegistry = registry,
            gateway = sourceGateway,
        )
        onlyBlocked.options(chapter.id) shouldBe emptyList()
        onlyBlocked.selectorOptions(chapter.id).single().accessBlockReason shouldBe accessBlock
        val noMatch = onlyBlocked.auditNoMatch(chapter.id)
        noMatch.mappedEvidenceCount shouldBe 2
        noMatch.mappedKnownSourceCount shouldBe 1
        noMatch.mappedActiveSourceCount shouldBe 0
        noMatch.mappedSourceIneligibilityReason shouldBe
            ProviderReadingMappedSourceIneligibilityReason.ACCESS_PREREQUISITE_MISSING

        // A later legitimate configuration can expose the same persisted identity; no rows were removed.
        materialConfigured = true
        val restored = reader.options(chapter.id).single { it.bindingRef() == fire.ref }
        restored.readerSourceKey shouldBe blocked.readerSourceKey
        reader.optionsWithFunnel(chapter.id).blockedOptions shouldBe emptyList()
        pageCalls shouldBe 1
    }

    @Test
    fun `inventory audit distinguishes unmapped and unpresented rows without Reader chapter`() = runBlocking {
        val mangaAll = binding.copy(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317"),
        )
        val reader = resolver(
            bindings = listOf(mangaAll, binding),
            evidence = listOf(
                evidence(mangaAll, "first", null),
                evidence(mangaAll, "identity-unavailable", null).let { persisted ->
                    persisted.copy(
                        evidence = persisted.evidence.copy(rawLabel = "Unnumbered source row", rawNumber = null),
                    )
                },
                evidence(mangaAll, "second", chapter.id),
                evidence(mangaAll, "third", "missing-chapter"),
                evidence(binding, "other-provider", chapter.id),
                PersistedChapterEvidence(providerEvidence("unknown-producer", "unknown"), null),
                persistedAddonEvidence(),
            ),
        )
        val audit = reader.auditMangaAllWorkInventory(chapter.canonicalTitleId, emptySet())
        val counts = audit.facets.getValue(ReaderCandidateFacet.from(mangaAll.ref))
        counts.knownWorks shouldBe 1
        counts.persistedRows shouldBe 4
        counts.unmappedRows shouldBe 2
        counts.unmappedReasonCounts shouldBe mapOf(
            ReaderWorkInventoryUnmappedReason.UNIQUE_CURRENT_SNAPSHOT_CANDIDATE to 1,
            ReaderWorkInventoryUnmappedReason.IDENTITY_UNAVAILABLE to 1,
        )
        counts.mappedMissingChapter shouldBe 1
        counts.mappedNotPresented shouldBe 1
        counts.mappedPresented shouldBe 0
        audit.unattributedProviderRows shouldBe 1
        audit.persistedCanonicalChapters shouldBe 1

        val presented = reader.auditMangaAllWorkInventory(chapter.canonicalTitleId, setOf(chapter.id))
        val visible = presented.facets.getValue(ReaderCandidateFacet.from(mangaAll.ref))
        visible.mappedPresented shouldBe 1
        visible.mappedNotPresented shouldBe 0
    }

    @Test
    fun `inventory audit separates conservative identity rejection reasons`() = runBlocking {
        val mangaAll = binding.copy(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317"),
        )
        fun row(key: String, label: String, number: Double?, confidence: Double = 0.95): PersistedChapterEvidence {
            val row = evidence(mangaAll, key, null)
            return row.copy(evidence = row.evidence.copy(rawLabel = label, rawNumber = number, confidence = confidence))
        }
        val reader = resolver(
            bindings = listOf(mangaAll),
            evidence = listOf(
                row("unknown", "Unnumbered source row", null),
                row("low-confidence", "Chapter 1", 1.0, 0.80),
                row("decimal", "Chapter 12.54", 12.54),
                row("conflicting-hint", "Chapter 1", 2.0),
                row("unsafe", "Ch. 0 - Darkshine vs Garou", 0.0),
                row("valid", "Chapter 1", 1.0),
            ),
        )
        val audit = reader.auditMangaAllWorkInventory(chapter.canonicalTitleId, emptySet())
        val counts = audit.facets.getValue(ReaderCandidateFacet.from(mangaAll.ref))
        counts.unmappedRows shouldBe 6
        counts.unmappedReasonCounts shouldBe mapOf(
            ReaderWorkInventoryUnmappedReason.IDENTITY_UNAVAILABLE to 1,
            ReaderWorkInventoryUnmappedReason.EVIDENCE_CONFIDENCE_BELOW_THRESHOLD to 1,
            ReaderWorkInventoryUnmappedReason.PARSED_CONFIDENCE_BELOW_THRESHOLD to 1,
            ReaderWorkInventoryUnmappedReason.NUMERIC_HINT_CONFLICT to 1,
            ReaderWorkInventoryUnmappedReason.UNSAFE_PROVISIONAL_LABEL to 1,
            ReaderWorkInventoryUnmappedReason.UNIQUE_CURRENT_SNAPSHOT_CANDIDATE to 1,
        )
    }

    private fun readingRegistration(
        lifecycle: ProviderLifecycleStatus = ProviderLifecycleStatus.ENABLED,
        facet: String = "en",
        provider: ProviderId = providerId,
        enabledCapabilities: Set<ProviderCapabilityRef> = setOf(
            ProviderCapabilities.ReadingLookupV1,
            ProviderCapabilities.ReadingChaptersV1,
            ProviderCapabilities.ReadingPagesV1,
        ),
    ) = ProviderRegistration(
        descriptor = ProviderDescriptor(
            id = provider,
            name = "Reader",
            version = ProviderVersion("1.0.0", 1),
            origin = ProviderOrigin.Repository("fixture"),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(
                ProviderCapabilities.ReadingLookupV1,
                ProviderCapabilities.ReadingChaptersV1,
                ProviderCapabilities.ReadingPagesV1,
            ),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = setOf("en", "pt-br"),
        ),
        lifecycleStatus = lifecycle,
        facets = listOf(ProviderFacetRef(provider, facet)),
        enabledCapabilities = enabledCapabilities,
    )

    private fun resolver(
        bindings: List<ProviderReadingBinding>,
        evidence: List<PersistedChapterEvidence>,
        gateway: ProviderReadingGateway = gateway {
            error("pages not expected")
        },
        managedResources: ProviderManagedResourceResolver = ProviderManagedResourceResolver.DenyAll,
        providerRegistry: ProviderRegistry = DefaultProviderRegistry(registrations = { listOf(readingRegistration()) }),
        canonicalChapter: CanonicalChapter = chapter,
        sourceAssociations: List<ProviderWorkSourceAssociation> = emptyList(),
    ) = ResolveProviderChapterReading(
        canonicalChapterRepository = canonicalChapterRepository(canonicalChapter),
        evidenceRepository = evidenceRepository(evidence),
        bindingRepository = bindingRepository(bindings),
        workSourceAssociationRepository = sourceAssociationRepository(sourceAssociations),
        providerRegistry = providerRegistry,
        gateway = gateway,
        managedResources = managedResources,
    )

    @Test
    fun `MangaFire revalidates releases across pages beyond number alone`(): Unit = runBlocking {
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:fixture")
        val saved = providerEvidence(ref.evidenceProducerId(), "mangafire:100").copy(
            providerMetadata = ProviderEvidenceMetadata(
                language = "en",
                scanlationGroup = "official",
                releaseDateMillis = 91L,
            ),
        )
        val row = ProviderChapterObservation(
            "mangafire:101",
            "Chapter 1",
            rawNumber = 1.0,
            language = "en",
            scanlationGroup = "official",
            releaseDateMillis = 91L,
        )
        suspend fun resolve(vararg rows: ProviderChapterObservation) = resolveFireChapter(saved, ref) {
            ProviderCallResult.Success(ProviderPage(rows.toList(), null))
        }
        resolve(row) shouldBe "mangafire:101"
        resolve(row, row.copy(providerChapterId = "mangafire:100")) shouldBe "mangafire:100"
        resolve(row, row.copy(providerChapterId = "mangafire:102")) shouldBe null
        resolve(row.copy(releaseDateMillis = null)) shouldBe null
        resolve(row.copy(language = "es")) shouldBe null
        resolve(row.copy(volume = 2)) shouldBe null
        resolve(row.copy(scanlationGroup = "fan")) shouldBe null
        resolveFireChapter(saved, ref) {
            if (it.cursor == null) {
                ProviderCallResult.Success(ProviderPage(listOf(row), ProviderCursor("next")))
            } else {
                ProviderCallResult.Success(ProviderPage(listOf(row.copy(providerChapterId = "mangafire:100")), null))
            }
        } shouldBe "mangafire:100"
    }

    @Test
    fun `Reader commits complete fire inventory before pages and ignores interrupted batches`(): Unit = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val fire = binding.copy(
            id = "fire",
            ref = ProviderBindingRef(id, "en", "mangafire:fixture"),
            verification = ProviderBindingVerification.USER_CONFIRMED,
        )
        val initial = readingRegistration(provider = id)
        val active = initial.copy(descriptor = initial.descriptor.copy(version = ProviderVersion("0.7.8", 21)))
        val old = evidence(fire, "mangafire:100", chapter.id)
        val rows = mutableListOf(
            old.copy(
                evidence = old.evidence.copy(
                    providerMetadata = ProviderEvidenceMetadata(language = "en", scanlationGroup = "official"),
                ),
            ),
        )
        val store = object : ChapterEvidenceRepository by evidenceRepository(rows) {
            override suspend fun upsertResolvedBatch(
                values: List<PersistedChapterEvidence>,
            ): List<PersistedChapterEvidence> {
                for (value in values) {
                    rows.removeAll { it.evidence.id == value.evidence.id }
                    rows += value
                }
                return values
            }
        }
        var complete = false
        val calls = mutableListOf<String>()
        val unused = gateway { error("unexpected") }
        val source = object : ProviderReadingGateway by unused {
            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                request.binding shouldBe fire.ref
                if (request.cursor != null) {
                    return ProviderCallResult.Failure(ProviderError(ProviderErrorCode.UNAVAILABLE, true))
                }
                val row = ProviderChapterObservation(
                    "mangafire:200",
                    "Ch. 1",
                    rawNumber = 1.0,
                    language = "en",
                    scanlationGroup = "official",
                )
                val next = if (complete) null else ProviderCursor("p2")
                return ProviderCallResult.Success(ProviderPage(listOf(row), next))
            }

            override suspend fun pages(
                providerId: ProviderId,
                request: ProviderReadingPagesRequest,
            ): ProviderCallResult<ProviderReadingDelivery> {
                calls += request.providerChapterId
                rows.single { it.evidence.externalChapterKey == "mangafire:100" }.mappedCanonicalChapterId shouldBe null
                rows.single { it.mappedCanonicalChapterId == chapter.id }.evidence.externalChapterKey shouldBe
                    request.providerChapterId
                return ProviderCallResult.Failure(ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false))
            }
        }
        val reader = ResolveProviderChapterReading(
            canonicalChapterRepository = canonicalChapterRepository(chapter),
            evidenceRepository = store,
            bindingRepository = bindingRepository(listOf(fire)),
            providerRegistry = DefaultProviderRegistry(registrations = { listOf(active) }),
            gateway = source,
        )
        val selected = reader.options(chapter.id).single()
        reader.delivery(selected)
        calls.size shouldBe 0
        rows.single().mappedCanonicalChapterId shouldBe chapter.id
        complete = true
        reader.delivery(selected)
        calls shouldBe listOf("mangafire:200")
        reader.options(chapter.id).single().providerChapterId shouldBe "mangafire:200"
        reader.delivery(selected)
        calls.size shouldBe 1
    }

    private fun evidence(
        binding: ProviderReadingBinding,
        providerChapterId: String,
        mappedChapterId: String?,
    ) = PersistedChapterEvidence(
        evidence = providerEvidence(
            producerId = binding.ref.evidenceProducerId(),
            externalChapterKey = providerChapterId,
        ),
        mappedCanonicalChapterId = mappedChapterId,
    )

    private fun providerEvidence(
        producerId: String,
        externalChapterKey: String,
    ) = ChapterEvidence(
        id = "evidence-$externalChapterKey",
        canonicalTitleId = "title-1",
        producerKind = ProducerKind.PROVIDER,
        producerId = producerId,
        externalChapterKey = externalChapterKey,
        rawLabel = "Chapter 1",
        rawNumber = 1.0,
        volume = null,
        title = null,
        observedAt = 1,
        confidence = 0.95,
        authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
    )

    private fun persistedAddonEvidence() = PersistedChapterEvidence(
        evidence = ChapterEvidence(
            id = "addon-evidence",
            canonicalTitleId = "title-1",
            producerKind = ProducerKind.ADDON,
            producerId = "addon.example",
            externalChapterKey = "addon-chapter",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 1,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.ADDON_PROVISIONAL,
        ),
        mappedCanonicalChapterId = chapter.id,
    )

    private fun gateway(
        pages: suspend (ProviderReadingPagesRequest) -> ProviderCallResult<ProviderReadingDelivery>,
    ) = object : ProviderReadingGateway {
        override suspend fun lookup(
            providerId: ProviderId,
            request: ProviderReadingLookupRequest,
        ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> = error("not used")

        override suspend fun chapters(
            providerId: ProviderId,
            request: ProviderReadingChaptersRequest,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> = error("not used")

        override suspend fun pages(
            providerId: ProviderId,
            request: ProviderReadingPagesRequest,
        ): ProviderCallResult<ProviderReadingDelivery> {
            providerId shouldBe this@ResolveProviderChapterReadingTest.providerId
            return pages(request)
        }
    }

    private fun bindingRepository(
        values: List<ProviderReadingBinding>,
    ) = object : ProviderReadingBindingRepository {
        override suspend fun get(
            canonicalTitleId: String,
            providerId: ProviderId,
            facetId: String?,
        ): ProviderReadingBinding? = values.firstOrNull {
            it.canonicalTitleId == canonicalTitleId &&
                it.ref.providerId == providerId &&
                it.ref.facetId == facetId
        }

        override suspend fun getByTitle(canonicalTitleId: String): List<ProviderReadingBinding> =
            values.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun upsert(binding: ProviderReadingBinding) = Unit

        override suspend fun markUnavailable(bindingId: String, updatedAt: Long) = Unit
    }

    private fun sourceAssociationRepository(
        values: List<ProviderWorkSourceAssociation>,
    ) = object : ProviderWorkSourceAssociationRepository {
        override suspend fun observe(association: ProviderWorkSourceAssociation): Boolean = false

        override suspend fun get(ref: ProviderBindingRef): ProviderWorkSourceAssociation? =
            values.firstOrNull { it.ref == ref }

        override suspend fun getByTitle(canonicalTitleId: String): List<ProviderWorkSourceAssociation> =
            values.filter { it.canonicalTitleId == canonicalTitleId }
    }

    private fun evidenceRepository(
        values: List<PersistedChapterEvidence>,
    ) = object : ChapterEvidenceRepository {
        override suspend fun getByCanonicalTitleId(
            canonicalTitleId: String,
        ): List<PersistedChapterEvidence> =
            values.filter { it.evidence.canonicalTitleId == canonicalTitleId }

        override suspend fun getByProducerExternalKey(
            producerKind: ProducerKind,
            producerId: String,
            externalChapterKey: String,
        ): PersistedChapterEvidence? = values.firstOrNull {
            it.evidence.producerKind == producerKind &&
                it.evidence.producerId == producerId &&
                it.evidence.externalChapterKey == externalChapterKey
        }

        override suspend fun upsert(
            evidence: ChapterEvidence,
            mappedCanonicalChapterId: String?,
        ): PersistedChapterEvidence = PersistedChapterEvidence(evidence, mappedCanonicalChapterId)
    }

    private fun canonicalChapterRepository(
        chapter: CanonicalChapter?,
    ) = object : CanonicalChapterRepository {
        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<CanonicalChapter> =
            listOfNotNull(chapter).filter { it.canonicalTitleId == canonicalTitleId }

        override fun observeByCanonicalTitleId(canonicalTitleId: String): Flow<List<CanonicalChapter>> =
            flowOf(listOfNotNull(chapter).filter { it.canonicalTitleId == canonicalTitleId })

        override suspend fun getById(id: String): CanonicalChapter? =
            chapter?.takeIf { it.id == id }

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
}
