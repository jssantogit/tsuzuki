package tachiyomi.domain.tsuzuki.chapter.evidence

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticEvent
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticOutcome
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticReason
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticStage
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.diagnostics.NoOpChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterDecimalFraction
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterNumberingKind
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant
import tachiyomi.domain.tsuzuki.chapter.model.SourceChapterInventory
import tachiyomi.domain.tsuzuki.chapter.model.SourceChapterSnapshot
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterEvidenceAdapter
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCollectionIdentityChanged
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCollectionIdentityGuard
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId

class ReconcileChapterEvidenceTest {

    @Test
    fun `persisted labels replay into verified chapters without new inventory or raw changes`() = runTest {
        val fixture = fixture()
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val producer = ref.evidenceProducerId()
        fixture.reconciler.execute(
            "title",
            (1..5).map { number ->
                fixture.editorialEvidence(
                    id = "editorial-$number",
                    rawLabel = "Chapter $number",
                    externalKey = "editorial-$number",
                )
            },
        )
        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        fun row(number: Int, title: String, observedAt: Long = 10L) = ChapterEvidence(
            id = "cached-$number",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = producer,
            externalChapterKey = "mangadot:uploads:$number",
            rawLabel = "Ch. $number $title",
            rawNumber = number.toDouble(),
            volume = null,
            title = title,
            observedAt = observedAt,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            providerMetadata = ProviderEvidenceMetadata(language = "en"),
        )
        val legacy = listOf(
            row(1, "(1r0n)"),
            row(2, "2. Let's. Get. Married."),
            row(3, "4. Conflicting ordinal"),
            row(4, "4. Part 2"),
            row(5, "(1r0n)", observedAt = 9L),
        )
        legacy.forEach { fixture.evidenceRepository.upsert(it, mappedCanonicalChapterId = null) }
        fixture.evidenceRepository.markProviderInventoryComplete("title", producer, 10L)

        fixture.reconciler.reconcilePersistedProviderMappings("title") { emptyList() } shouldBe 0
        var checks = 0
        fixture.reconciler.reconcilePersistedProviderMappings("title") {
            if (++checks == 1) listOf(ref) else emptyList()
        } shouldBe 0
        fixture.reconciler.reconcilePersistedProviderMappings("title") { listOf(ref) } shouldBe 2
        fixture.reconciler.reconcilePersistedProviderMappings("title") { listOf(ref) } shouldBe 0
        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe chapters
        fixture.evidenceRepository.providerInventoryWatermarks("title")[producer] shouldBe 10L
        val stored = fixture.evidenceRepository.getByCanonicalTitleId("title").filter {
            it.evidence.producerId == producer
        }
        stored.map { it.evidence } shouldBe legacy
        stored.filter { it.mappedCanonicalChapterId != null }.map { it.evidence.id } shouldBe
            listOf("cached-1", "cached-2")
        stored.filter { it.mappedCanonicalChapterId != null }.map { it.mappedCanonicalChapterId } shouldBe
            chapters.filter { it.baseNumber == 1 || it.baseNumber == 2 }.map { it.id }
    }

    @Test
    fun `mapping replay does not consult source grants for fully mapped inventories`() = runTest {
        val fixture = fixture()
        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 4", externalKey = "editorial")),
        )
        fixture.reconciler.reconcilePersistedProviderMappings("title") {
            error("No unresolved Provider observation warrants grant lookup")
        } shouldBe 0
    }

    @Test
    fun `retained observations disambiguate only a consistently attested volume`() = runTest {
        val fixture = fixture()
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangaball:work")
        val first = existingChapter("volume-one", volume = 1)
        val second = existingChapter("volume-two", volume = 2)
        fixture.chapterRepository.upsert(first)
        fixture.chapterRepository.upsert(second)
        fixture.evidenceRepository.upsert(
            fixture.editorialEvidence(id = "editorial-one", rawLabel = "Chapter 4", externalKey = "first")
                .copy(volume = 1),
            mappedCanonicalChapterId = first.id,
        )
        fixture.evidenceRepository.upsert(
            fixture.editorialEvidence(id = "editorial-two", rawLabel = "Chapter 4", externalKey = "second")
                .copy(volume = 2),
            mappedCanonicalChapterId = second.id,
        )
        val adapter = ProviderChapterEvidenceAdapter()
        val rows = adapter.toEvidence(
            "title",
            ref,
            listOf(
                ProviderChapterObservation("mangaball:1", "Vol. 2 Ch. 4", 4.0, language = "en"),
                ProviderChapterObservation("mangaball:2", "Chapter 4", 4.0, language = "en"),
                ProviderChapterObservation("mangaball:3", "Vol. 1 Ch. 4 - Vol. 2 edition", 4.0, language = "en"),
                ProviderChapterObservation("mangaball:4", "Vol. 2 Ch. 4", 4.0, volume = 1, language = "en"),
            ),
        )
        rows.forEach { fixture.evidenceRepository.upsert(it, mappedCanonicalChapterId = null) }
        fixture.reconciler.reconcilePersistedProviderMappings("title") { listOf(ref) } shouldBe 1
        val stored = fixture.evidenceRepository.getByCanonicalTitleId("title").filter {
            it.evidence.producerId == ref.evidenceProducerId()
        }
        stored.map { it.evidence } shouldBe rows
        stored.map { it.mappedCanonicalChapterId } shouldBe listOf(second.id, null, null, null)
    }

    @Test
    fun `stale legacy label cannot fork a previously mapped exact decimal chapter`() = runTest {
        val fixture = fixture()
        val exact = existingChapter("exact-v2").copy(
            displayNumber = "12.05",
            baseNumber = 12,
            part = 5,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = CanonicalChapterDecimalFraction(5, 2),
            confirmation = CanonicalChapterConfirmation.CONFIRMED,
        )
        fixture.chapterRepository.upsert(exact)
        val prior = fixture.addonEvidence(
            id = "exact-original",
            rawLabel = "Chapter 12.05",
            externalKey = "stable-exact-key",
        )
        fixture.evidenceRepository.upsert(prior, mappedCanonicalChapterId = exact.id)

        fixture.reconciler.execute(
            "title",
            listOf(prior.copy(id = "stale-legacy", rawLabel = "Chapter 12.5", observedAt = 20L)),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe listOf(exact)
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "stable-exact-key",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `stale legacy observation cannot steal exact decimal mapping for a sibling chapter`() = runTest {
        val fixture = fixture()
        val exact = existingChapter("exact-v2").copy(
            displayNumber = "12.05",
            baseNumber = 12,
            part = 5,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = CanonicalChapterDecimalFraction(5, 2),
            confirmation = CanonicalChapterConfirmation.CONFIRMED,
        )
        val legacy = exact.copy(
            id = "legacy-v1",
            displayNumber = "12.5",
            numberingKind = null,
            decimalFraction = null,
        )
        fixture.chapterRepository.upsert(exact)
        fixture.chapterRepository.upsert(legacy)
        val prior = fixture.addonEvidence(
            id = "exact-original",
            rawLabel = "Chapter 12.05",
            externalKey = "stable-exact-key",
        )
        fixture.evidenceRepository.upsert(prior, mappedCanonicalChapterId = exact.id)

        fixture.reconciler.execute(
            "title",
            listOf(prior.copy(id = "legacy-update", rawLabel = "Chapter 12.5", observedAt = 20L)),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe listOf(exact, legacy)
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "stable-exact-key",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `independent legacy chapter may still coexist with a different exact decimal release`() = runTest {
        val fixture = fixture()
        val exact = existingChapter("exact-v2").copy(
            displayNumber = "12.05",
            baseNumber = 12,
            part = 5,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = CanonicalChapterDecimalFraction(5, 2),
            confirmation = CanonicalChapterConfirmation.CONFIRMED,
        )
        fixture.chapterRepository.upsert(exact)
        val independent = fixture.addonEvidence(
            id = "legacy-observation",
            rawLabel = "Chapter 12.5",
            externalKey = "independent-legacy-key",
        )

        fixture.reconciler.execute("title", listOf(independent))

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 2
        chapters.single { it.id == exact.id } shouldBe exact
        val legacy = chapters.single { it.id != exact.id }
        legacy.numberingKind shouldBe null
        legacy.baseNumber shouldBe 12
        legacy.part shouldBe 5
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "independent-legacy-key",
        )?.mappedCanonicalChapterId shouldBe legacy.id
    }

    @Test
    fun `unnumbered extra releases with different source keys remain separate canonical chapters`() = runTest {
        val fixture = fixture()
        val first = fixture.addonEvidence(
            id = "extra-a",
            rawLabel = "Extra - Bonus A",
            externalKey = "extra-a",
        )
        val second = fixture.addonEvidence(
            id = "extra-b",
            rawLabel = "Extra - Bonus B",
            externalKey = "extra-b",
        )

        fixture.reconciler.execute("title", listOf(first, second))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 2
        val firstMapping = fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "extra-a",
        )?.mappedCanonicalChapterId
        val secondMapping = fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "extra-b",
        )?.mappedCanonicalChapterId
        firstMapping shouldNotBe null
        secondMapping shouldNotBe null
        firstMapping shouldNotBe secondMapping

        fixture.reconciler.execute(
            "title",
            listOf(
                first.copy(observedAt = 11L),
                second.copy(observedAt = 11L),
            ),
        )
        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 2
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "extra-a",
        )?.mappedCanonicalChapterId shouldBe firstMapping
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "addon",
            "extra-b",
        )?.mappedCanonicalChapterId shouldBe secondMapping
    }

    @Test
    fun `numbered extra releases from independent sources still reconcile by identity`() = runTest {
        val fixture = fixture()
        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "first-extra-one",
                    rawLabel = "Extra 1",
                    externalKey = "extra-one-a",
                    producerId = "source-a",
                ),
                fixture.addonEvidence(
                    id = "second-extra-one",
                    rawLabel = "Extra 1",
                    externalKey = "extra-one-b",
                    producerId = "source-b",
                ),
            ),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 1
        val mapped = fixture.evidenceRepository.getByCanonicalTitleId("title")
            .mapNotNull(PersistedChapterEvidence::mappedCanonicalChapterId)
        mapped.distinct() shouldHaveSize 1
        mapped shouldHaveSize 2
    }

    @Test
    fun `addon evidence creates provisional chapter`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 211", externalKey = "addon-211")),
        )

        val chapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        chapter.displayNumber shouldBe "211"
        chapter.confirmation shouldBe CanonicalChapterConfirmation.PROVISIONAL
    }

    @Test
    fun `provider evidence creates provisional chapter under the same canonical safety rules`() = runTest {
        val fixture = fixture()
        val observation = ChapterEvidence(
            id = "provider-211",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "org.example.reader",
            externalChapterKey = "chapter-211",
            rawLabel = "Chapter 211",
            rawNumber = 211.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )

        fixture.reconciler.execute("title", listOf(observation))

        val chapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        chapter.displayNumber shouldBe "211"
        chapter.confirmation shouldBe CanonicalChapterConfirmation.PROVISIONAL
    }

    @Test
    fun `explicit episode labels with agreeing numeric hints retain raw evidence and reconcile by chapter`() = runTest {
        val fixture = fixture()
        val en = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "webtoon:en:fantasy:fixture:123")
        val es = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "es", "webtoon:es:fantasy:fixture:456")
        val adapter = ProviderChapterEvidenceAdapter()
        val english = adapter.toEvidence(
            "title",
            en,
            listOf(
                ProviderChapterObservation(en.externalWorkId + ":27", "Episode 1", 1.0, language = "en"),
                ProviderChapterObservation(en.externalWorkId + ":28", "Ep. #2 - A new day", 2.0, language = "en"),
            ),
            10L,
        )
        val spanish = adapter.toEvidence(
            "title",
            es,
            listOf(
                ProviderChapterObservation(es.externalWorkId + ":50", "Episodio 1", 1.0, language = "es"),
            ),
            10L,
        )
        fixture.reconciler.execute("title", english + spanish)
        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters.map { it.baseNumber }.toSet() shouldBe setOf(1, 2)
        chapters.size shouldBe 2
        val first = chapters.single { it.baseNumber == 1 }
        val persisted = fixture.evidenceRepository.getByCanonicalTitleId("title")
        persisted.size shouldBe 3
        persisted.filter { it.mappedCanonicalChapterId == first.id }.map { it.evidence.rawLabel }.toSet() shouldBe
            setOf("Episode 1", "Episodio 1")
        persisted.all { it.mappedCanonicalChapterId != null } shouldBe true
    }

    @Test
    fun `numbered titles reuse an existing identity and preserve each source row`() = runTest {
        val fixture = fixture()
        val adapter = ProviderChapterEvidenceAdapter()
        val first = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:42")
        val second = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:work")
        val dot = adapter.toEvidence(
            "title",
            first,
            listOf(
                ProviderChapterObservation("mangadot:uploads:42", "Ch. 42 42", 42.0, title = "42", language = "en"),
                ProviderChapterObservation(
                    "mangadot:chapters:42",
                    "Ch. 42 (Opening)",
                    42.0,
                    title = "(Opening)",
                    language = "en",
                ),
            ),
            10L,
        )
        val other = adapter.toEvidence(
            "title",
            second,
            listOf(ProviderChapterObservation("mangafire:chapter-42", "Chapter 42", 42.0, language = "en")),
            10L,
        )
        fixture.reconciler.execute("title", dot + other)
        val chapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        chapter.baseNumber shouldBe 42
        chapter.confirmation shouldBe CanonicalChapterConfirmation.PROVISIONAL
        val rows = fixture.evidenceRepository.getByCanonicalTitleId("title")
        rows.size shouldBe 3
        rows.all { it.mappedCanonicalChapterId == chapter.id } shouldBe true
        rows.map { it.evidence.rawLabel }.toSet() shouldBe setOf("Ch. 42 42", "Ch. 42 (Opening)", "Chapter 42")
    }

    @Test
    fun `episode numbers are never inferred from IDs or conflicting and ambiguous labels`() = runTest {
        val fixture = fixture()
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "webtoon:en:fantasy:fixture:123")
        val observations = listOf(
            "Episode 1" to null,
            "Episode 2" to 3.0,
            "Episode 4.05" to 4.05,
            "Episode 5 - Chapter 7" to 5.0,
            "Season 2 Episode 1" to 1.0,
            "Episode 6 - 7" to 6.0,
            "Episode 7 (Season 2)" to 7.0,
            "Episode 8 - Extra" to 8.0,
            "Episode 9 - Prologue" to 9.0,
            "The return" to 10.0,
        )
        val evidence = ProviderChapterEvidenceAdapter().toEvidence(
            "title",
            ref,
            observations.mapIndexed { index, (label, number) ->
                ProviderChapterObservation(ref.externalWorkId + ":" + (index + 1), label, number, language = "en")
            },
            10L,
        )
        fixture.reconciler.execute("title", evidence)
        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        val persisted = fixture.evidenceRepository.getByCanonicalTitleId("title")
        persisted.size shouldBe evidence.size
        persisted.all { it.mappedCanonicalChapterId == null } shouldBe true
    }

    @Test
    fun `unnumbered provider observation persists without inventing a canonical chapter`() = runTest {
        val fixture = fixture()
        val observation = ChapterEvidence(
            id = "provider-unnumbered-1",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "mangaall-mangadex-en",
            externalChapterKey = "mangadex:chapter-unnumbered-1",
            rawLabel = "Unnumbered source entry",
            rawNumber = null,
            volume = null,
            title = "Prologue",
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )

        fixture.reconciler.execute("title", listOf(observation))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        val persisted = fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.PROVIDER,
            "mangaall-mangadex-en",
            "mangadex:chapter-unnumbered-1",
        )
        persisted?.evidence shouldBe observation
        persisted?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `MangaFire code13 partial correction detaches old scene mappings without erasing IDs`() = runTest {
        val fixture = fixture()
        val oldScenes = listOf(
            Triple("5892019", "0", "Darkshine vs Garou"),
            Triple("5892072", "0.2", "Saitama vs Garou (not full)"),
            Triple("5892081", "0.3", "Child Emperor vs Evil Natural Water"),
        )
        val code12 = oldScenes.map { (key, number, title) ->
            ChapterEvidence(
                id = "provider-$key",
                canonicalTitleId = "title",
                producerKind = ProducerKind.PROVIDER,
                producerId = "mangafire-729pj-en",
                externalChapterKey = key,
                rawLabel = "Ch. $number - $title",
                rawNumber = number.toDouble(),
                volume = null,
                title = title,
                observedAt = 10L,
                confidence = 0.95,
                authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            )
        }
        // The two ambiguous One Punch Man HIDs produce partialEvidence;
        // no complete-provider snapshot can safely replace either inventory.
        fixture.reconciler.execute("title", code12)
        val historicalIds = fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id }.toSet()
        historicalIds.size shouldBe 3
        oldScenes.forEach { (key, _, _) ->
            fixture.evidenceRepository.getByProducerExternalKey(
                ProducerKind.PROVIDER,
                "mangafire-729pj-en",
                key,
            )?.mappedCanonicalChapterId shouldNotBe null
        }

        // Code13 preserves each raw numeric hint and exact source ID, but
        // no longer creates a fictitious Chapter 0.x prefix for scene names.
        val corrected = code12.map { old ->
            old.copy(
                rawLabel = requireNotNull(old.title),
                observedAt = 20L,
            )
        }
        fixture.reconciler.execute("title", corrected)

        // Historical chapter rows remain to protect progress and sync IDs;
        // neither a previous Ch.0 nor Ch.0.2 nor Ch.0.3 remains mapped.
        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id }.toSet() shouldBe historicalIds
        oldScenes.forEach { (key, _, title) ->
            val persisted = fixture.evidenceRepository.getByProducerExternalKey(
                ProducerKind.PROVIDER,
                "mangafire-729pj-en",
                key,
            )
            persisted?.mappedCanonicalChapterId shouldBe null
            persisted?.evidence?.id shouldBe "provider-$key"
            persisted?.evidence?.title shouldBe title
            persisted?.evidence?.rawNumber shouldBe code12.single { it.externalChapterKey == key }.rawNumber
        }
    }

    @Test
    fun `provider bare volume zero placeholder cannot create canonical structure`() = runTest {
        val fixture = fixture()
        val observation = ChapterEvidence(
            id = "provider-volume-zero",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "org.example.reader",
            externalChapterKey = "volume-one-zero",
            rawLabel = "Vol. 1 Ch. 0",
            rawNumber = 0.0,
            volume = 1,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )

        fixture.reconciler.execute("title", listOf(observation))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = "org.example.reader",
            externalChapterKey = "volume-one-zero",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `stale same provider native observation is discarded without remapping chapter`() = runTest {
        val fixture = fixture()
        val current = ChapterEvidence(
            id = "provider-current",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "org.example.reader",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 20L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        fixture.reconciler.execute("title", listOf(current))
        val chapterId = fixture.chapterRepository.getByCanonicalTitleId("title").single().id

        fixture.reconciler.execute(
            "title",
            listOf(
                current.copy(
                    id = "provider-stale",
                    rawLabel = "Chapter 826",
                    rawNumber = 826.0,
                    observedAt = 10L,
                ),
            ),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").single().id shouldBe chapterId
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = "org.example.reader",
            externalChapterKey = "chapter-1",
        )?.mappedCanonicalChapterId shouldBe chapterId
    }

    @Test
    fun `complete provider snapshot detaches older mapped evidence missing from the new inventory`() = runTest {
        val fixture = fixture()
        val first = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val second = first.copy(
            id = "provider-second",
            externalChapterKey = "chapter-2",
            rawLabel = "Chapter 2",
            rawNumber = 2.0,
        )

        fixture.reconciler.executeProviderSnapshot(
            canonicalTitleId = "title",
            producerId = "provider-binding:test",
            snapshotObservedAt = 10L,
            evidence = listOf(first, second),
        )
        val result = requireNotNull(
            fixture.reconciler.executeProviderSnapshotAndReport(
                canonicalTitleId = "title",
                producerId = "provider-binding:test",
                snapshotObservedAt = 20L,
                evidence = listOf(second.copy(observedAt = 20L)),
            ),
        )
        result.writes.single().evidence.externalChapterKey shouldBe "chapter-2"
        result.writes.single().mappedCanonicalChapterId shouldNotBe null
        result.detached.single().evidence.externalChapterKey shouldBe "chapter-1"
        result.detached.single().mappedCanonicalChapterId shouldBe null

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
        )?.mappedCanonicalChapterId shouldBe null
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-2",
        )?.mappedCanonicalChapterId shouldNotBe null
    }

    @Test
    fun `complete provider inventory reuses its evidence snapshot during reconciliation`() = runTest {
        val fixture = fixture()
        val evidence = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )

        fixture.reconciler.executeProviderSnapshot(
            canonicalTitleId = "title",
            producerId = evidence.producerId,
            snapshotObservedAt = 10L,
            evidence = listOf(evidence),
        )

        // The generation-validation snapshot is reused through reconciliation
        // and detachment. No second full-title evidence query is necessary.
        fixture.evidenceRepository.titleSnapshotCount shouldBe 1
        fixture.evidenceRepository.providerWatermarkReadCount shouldBe 1
        fixture.evidenceRepository.externalKeyLookupCount shouldBe 0
    }

    @Test
    fun `obsolete empty provider snapshot cannot detach existing chapter support`() = runTest {
        val fixture = fixture()
        val evidence = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        fixture.reconciler.executeProviderSnapshot("title", evidence.producerId, 10L, listOf(evidence))
        val prior = fixture.evidenceRepository.getByCanonicalTitleId("title")
        prior.single().mappedCanonicalChapterId shouldNotBe null
        var current = false
        val guard = ProviderCollectionIdentityGuard("title") { current }
        withContext(guard) {
            runCatching {
                fixture.reconciler.executeProviderSnapshot("title", evidence.producerId, 20L, emptyList())
            }.exceptionOrNull().let { (it is ProviderCollectionIdentityChanged) shouldBe true }
            current = true
            guard.isCurrent() shouldBe false
            runCatching {
                fixture.reconciler.execute("title", listOf(evidence.copy(observedAt = 20L)))
            }.exceptionOrNull().let { (it is ProviderCollectionIdentityChanged) shouldBe true }
        }
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldBe prior
    }

    @Test
    fun `stale complete provider snapshot cannot detach evidence from a newer snapshot`() = runTest {
        val fixture = fixture()
        val first = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 20L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val second = first.copy(
            id = "provider-second",
            externalChapterKey = "chapter-2",
            rawLabel = "Chapter 2",
            rawNumber = 2.0,
        )

        fixture.reconciler.executeProviderSnapshot(
            canonicalTitleId = "title",
            producerId = "provider-binding:test",
            snapshotObservedAt = 20L,
            evidence = listOf(first, second),
        )
        fixture.reconciler.executeProviderSnapshot(
            canonicalTitleId = "title",
            producerId = "provider-binding:test",
            snapshotObservedAt = 10L,
            evidence = listOf(first.copy(observedAt = 10L)),
        )

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-2",
        )?.mappedCanonicalChapterId shouldNotBe null
    }

    @Test
    fun `older complete inventory cannot detach support after a newer partial page`() = runTest {
        val fixture = fixture()
        val first = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val second = first.copy(
            id = "provider-second",
            externalChapterKey = "chapter-2",
            rawLabel = "Chapter 2",
            rawNumber = 2.0,
        )
        fixture.reconciler.executeProviderSnapshot("title", first.producerId, 10L, listOf(first, second))
        fixture.reconciler.execute("title", listOf(second.copy(observedAt = 30L)))
        val before = fixture.evidenceRepository.getByCanonicalTitleId("title")

        fixture.reconciler.executeProviderSnapshotAndReport(
            "title",
            first.producerId,
            20L,
            emptyList(),
        ) shouldBe null
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldBe before
        fixture.evidenceRepository.providerInventoryWatermarks("title")[first.producerId] shouldBe 10L
    }

    @Test
    fun `complete inventory rejects conflicting same generation observations before detachment`() = runTest {
        val fixture = fixture()
        val first = ChapterEvidence(
            id = "provider-first",
            canonicalTitleId = "title",
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:test",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 10L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val second = first.copy(
            id = "provider-second",
            externalChapterKey = "chapter-2",
            rawLabel = "Chapter 2",
            rawNumber = 2.0,
        )
        fixture.reconciler.executeProviderSnapshot("title", first.producerId, 10L, listOf(first, second))
        val partial = first.copy(observedAt = 20L)
        fixture.reconciler.execute("title", listOf(partial))
        val before = fixture.evidenceRepository.getByCanonicalTitleId("title")

        fixture.reconciler.executeProviderSnapshotAndReport(
            "title",
            first.producerId,
            20L,
            listOf(partial.copy(rawLabel = "Chapter 3", rawNumber = 3.0)),
        ) shouldBe null
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldBe before
        fixture.evidenceRepository.providerInventoryWatermarks("title")[first.producerId] shouldBe 10L

        // An empty terminal response cannot erase the known prefix at the
        // same fetch timestamp or advance the complete-inventory watermark.
        fixture.reconciler.executeProviderSnapshotAndReport(
            "title",
            first.producerId,
            20L,
            emptyList(),
        ) shouldBe null
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldBe before
        fixture.evidenceRepository.providerInventoryWatermarks("title")[first.producerId] shouldBe 10L

        fixture.reconciler.executeProviderSnapshotAndReport(
            "title",
            first.producerId,
            20L,
            listOf(partial),
        ) shouldNotBe null
        fixture.evidenceRepository.providerInventoryWatermarks("title")[first.producerId] shouldBe 20L
    }

    @Test
    fun `editorial evidence promotes matching provisional chapter without changing its id`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 211", externalKey = "addon-211")),
        )
        val provisionalId = fixture.chapterRepository.getByCanonicalTitleId("title").single().id

        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 211", externalKey = "mal-211")),
        )

        val chapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        chapter.id shouldBe provisionalId
        chapter.confirmation shouldBe CanonicalChapterConfirmation.CONFIRMED
    }

    @Test
    fun `chapter count without evidence creates no canonical chapter rows`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute("title", emptyList())

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 0
    }

    @Test
    fun `ambiguous provisional decimal evidence does not create canonical structure`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    rawLabel = "Chapter 9.46",
                    externalKey = "suspicious-9-46",
                ),
            ),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 0
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "suspicious-9-46",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `diagnostic records low confidence evidence as provisional without changing reconciliation`() = runTest {
        val diagnostics = RecordingDiagnostics().apply { start("title") }
        val fixture = fixture(diagnostics)
        val observation = fixture.addonEvidence(
            rawLabel = "Chapter 9.46",
            externalKey = "suspicious-9-46",
        )

        fixture.reconciler.execute("title", listOf(observation))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 0
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "suspicious-9-46",
        )?.mappedCanonicalChapterId shouldBe null
        val event = diagnostics.events.single { it.stage == ChapterInventoryDiagnosticStage.RECONCILIATION }
        event.outcome shouldBe ChapterInventoryDiagnosticOutcome.LOW_CONFIDENCE
        event.received shouldBe 1
        event.accepted shouldBe 0
        event.provisional shouldBe 1
        event.discarded shouldBe 0
        event.reasons[ChapterInventoryDiagnosticReason.LOW_CONFIDENCE] shouldBe 1
    }

    @Test
    fun `partial persisted sequence followed by complete inventory reports first boundary and preserves final graph`() =
        runTest {
            val diagnostics = RecordingDiagnostics().apply { start("title") }
            val observed = fixture(diagnostics)
            val control = fixture()
            val partial = (138..234).map { number ->
                observed.addonEvidence(
                    id = "observation-$number",
                    rawLabel = "Chapter $number",
                    externalKey = "chapter-$number",
                )
            }
            val complete = (1..234).map { number ->
                observed.addonEvidence(
                    id = "observation-$number",
                    rawLabel = "Chapter $number",
                    externalKey = "chapter-$number",
                )
            }

            observed.reconciler.execute("title", partial)
            control.reconciler.execute(
                "title",
                (138..234).map { number ->
                    control.addonEvidence(
                        id = "observation-$number",
                        rawLabel = "Chapter $number",
                        externalKey = "chapter-$number",
                    )
                },
            )
            observed.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 97
            observed.reconciler.execute("title", complete)
            control.reconciler.execute(
                "title",
                (1..234).map { number ->
                    control.addonEvidence(
                        id = "observation-$number",
                        rawLabel = "Chapter $number",
                        externalKey = "chapter-$number",
                    )
                },
            )

            val actual = observed.chapterRepository.getByCanonicalTitleId("title")
            val expected = control.chapterRepository.getByCanonicalTitleId("title")
            actual shouldHaveSize 234
            actual.map { it.identity to it.displayNumber }.toSet() shouldBe
                expected.map { it.identity to it.displayNumber }.toSet()
            val reconciliationEvents = diagnostics.events.filter {
                it.stage == ChapterInventoryDiagnosticStage.RECONCILIATION
            }
            reconciliationEvents.map { it.received } shouldBe listOf(97, 234)
            reconciliationEvents.first().labels.first() shouldBe "138"
            reconciliationEvents.last().labels.first() shouldBe "1"
            val persistenceEvents = diagnostics.events.filter {
                it.stage == ChapterInventoryDiagnosticStage.PERSISTENCE
            }
            persistenceEvents.last().accepted shouldBe 234
        }

    @Test
    fun `reconciliation uses the title evidence snapshot instead of querying every external key`() = runTest {
        val fixture = fixture()
        val observations = (1..100).map { number ->
            fixture.addonEvidence(
                id = "observation-$number",
                rawLabel = "Chapter $number",
                externalKey = "chapter-$number",
            )
        }

        fixture.reconciler.execute("title", observations)

        val externalKeyLookupCount = fixture.evidenceRepository.externalKeyLookupCount
        val titleSnapshotCount = fixture.evidenceRepository.titleSnapshotCount
        val batchWriteCount = fixture.evidenceRepository.batchWriteCount
        val singleWriteCount = fixture.evidenceRepository.singleWriteCount
        titleSnapshotCount shouldBe 1
        externalKeyLookupCount shouldBe 0
        batchWriteCount shouldBe 1
        singleWriteCount shouldBe 0
    }

    @Test
    fun `evidence stays unmapped when historical candidates share an identity`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-first"))
        fixture.chapterRepository.upsert(existingChapter("chapter-second"))

        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 4", externalKey = "chapter-4")),
        )

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.INTEGRATION,
            producerId = "mal",
            externalChapterKey = "chapter-4",
        )?.mappedCanonicalChapterId shouldBe null
        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-first", "chapter-second")
    }

    @Test
    fun `duplicate candidates for the observed volume remain unmapped`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-first", volume = 1))
        fixture.chapterRepository.upsert(existingChapter("chapter-second", volume = 1))
        val observation = fixture.addonEvidence(
            rawLabel = "Chapter 4",
            externalKey = "source-chapter-4",
            volume = 1,
        )

        fixture.reconciler.execute("title", listOf(observation))
        fixture.reconciler.execute("title", listOf(observation.copy(id = "refresh")))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-first", "chapter-second")
        val storedEvidence = fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-chapter-4",
        )
        storedEvidence?.evidence?.id shouldBe observation.id
        storedEvidence?.mappedCanonicalChapterId shouldBe null
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldHaveSize 1
    }

    @Test
    fun `ambiguous explicit volume prefix does not reuse an unqualified candidate`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-unqualified"))

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    rawLabel = "Vol.1 Ch.4 - Vol.2 edition",
                    externalKey = "ambiguous-source-key",
                ),
            ),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-unqualified")
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "ambiguous-source-key",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `stable external mapping remains authoritative when duplicate candidates appear`() = runTest {
        val fixture = fixture()
        val originalObservation = fixture.addonEvidence(
            id = "original",
            rawLabel = "Chapter 4",
            externalKey = "stable-source-key",
            volume = 1,
        )
        fixture.reconciler.execute("title", listOf(originalObservation))
        val originalChapterId = fixture.chapterRepository.getByCanonicalTitleId("title").single().id
        fixture.chapterRepository.upsert(existingChapter("historical-duplicate", volume = 1))

        fixture.reconciler.execute(
            "title",
            listOf(originalObservation.copy(id = "refresh")),
        )

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "stable-source-key",
        )?.mappedCanonicalChapterId shouldBe originalChapterId
        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf(originalChapterId)
    }

    @Test
    fun `same number in different volumes creates separate chapters and preserves evidence`() = runTest {
        val fixture = fixture()
        val volumeOne = fixture.addonEvidence(
            id = "volume-one-observation",
            rawLabel = "Chapter 37",
            externalKey = "source-one-37",
            producerId = "source-one",
            volume = 1,
        )
        val volumeTwo = fixture.addonEvidence(
            id = "volume-two-observation",
            rawLabel = "Chapter 37",
            externalKey = "source-two-37",
            producerId = "source-two",
            volume = 2,
        )

        fixture.reconciler.execute("title", listOf(volumeOne, volumeTwo))

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 2
        chapters.map { it.volume }.toSet() shouldBe setOf(1, 2)
        chapters.map { it.id }.distinct() shouldHaveSize 2
        val observations = fixture.evidenceRepository.getByCanonicalTitleId("title")
        observations shouldHaveSize 2
        observations.associate { it.evidence.id to it.mappedCanonicalChapterId } shouldBe mapOf(
            "volume-one-observation" to chapters.single { it.volume == 1 }.id,
            "volume-two-observation" to chapters.single { it.volume == 2 }.id,
        )
    }

    @Test
    fun `explicit volume selects the matching existing canonical chapter`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-volume-1", volume = 1))
        fixture.chapterRepository.upsert(existingChapter("chapter-volume-2", volume = 2))

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    rawLabel = "Chapter 4",
                    externalKey = "source-volume-2-chapter-4",
                    volume = 2,
                ),
            ),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-volume-1", "chapter-volume-2")
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-volume-2-chapter-4",
        )?.mappedCanonicalChapterId shouldBe "chapter-volume-2"
    }

    @Test
    fun `verified source inventories union actual chapters and preserve every independent release`() = runTest {
        val fixture = fixture()
        val adapter = ProviderChapterEvidenceAdapter()
        val provider = ProviderId("app.tsuzuki.mangaall")
        val first = ProviderBindingRef(provider, "en", "mangafire:fixture-a")
        val second = ProviderBindingRef(provider, "en", "mangafire:fixture-b")
        fun observations(numbers: IntRange) = numbers.map { number ->
            ProviderChapterObservation(
                providerChapterId = "mangafire:chapter-$number",
                rawLabel = "Chapter $number",
                rawNumber = number.toDouble(),
                language = "en",
            )
        }
        val smaller = adapter.toEvidence("title", first, observations(1..400), 10L)
        val larger = adapter.toEvidence("title", second, observations(201..1000), 20L)
        fixture.reconciler.execute("title", smaller)
        val originalIds = fixture.chapterRepository.getByCanonicalTitleId("title")
            .associate { it.displayNumber to it.id }
        originalIds.size shouldBe 400

        fixture.reconciler.execute("title", larger)
        val merged = fixture.chapterRepository.getByCanonicalTitleId("title")
        merged.size shouldBe 1000
        merged.map { it.displayNumber }.toSet() shouldBe (1..1000).map(Int::toString).toSet()
        merged.filter { it.displayNumber in originalIds }.all { originalIds[it.displayNumber] == it.id } shouldBe true
        merged.all { it.confirmation == CanonicalChapterConfirmation.PROVISIONAL } shouldBe true

        val evidence = fixture.evidenceRepository.getByCanonicalTitleId("title")
        evidence.size shouldBe 1200
        val sourcesByChapter = evidence.groupBy { it.mappedCanonicalChapterId }
        merged.forEach { chapter ->
            val number = chapter.displayNumber.toInt()
            val expected = when (number) {
                in 1..200 -> setOf(first.evidenceProducerId())
                in 201..400 -> setOf(first.evidenceProducerId(), second.evidenceProducerId())
                else -> setOf(second.evidenceProducerId())
            }
            sourcesByChapter[chapter.id].orEmpty().map { it.evidence.producerId }.toSet() shouldBe expected
        }
        fixture.reconciler.execute("title", smaller + larger)
        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id }.toSet() shouldBe
            merged.map { it.id }.toSet()
        fixture.evidenceRepository.getByCanonicalTitleId("title").size shouldBe 1200
    }

    @Test
    fun `same identity and volume across sources reuse one canonical chapter id`() = runTest {
        val fixture = fixture()
        val firstSource = fixture.addonEvidence(
            id = "first-source-observation",
            rawLabel = "Chapter 37",
            externalKey = "first-source-37",
            producerId = "source-one",
            volume = 1,
        )
        val secondSource = fixture.addonEvidence(
            id = "second-source-observation",
            rawLabel = "Chapter 37",
            externalKey = "second-source-37",
            producerId = "source-two",
            volume = 1,
        )

        fixture.reconciler.execute("title", listOf(firstSource, secondSource))

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 1
        val observations = fixture.evidenceRepository.getByCanonicalTitleId("title")
        observations shouldHaveSize 2
        observations.map { it.mappedCanonicalChapterId }.distinct() shouldBe listOf(chapters.single().id)
    }

    @Test
    fun `stale legacy observation from another producer cannot fork newer mapped chapter evidence`() = runTest {
        val fixture = fixture()
        val detailObservation = fixture.addonEvidence(
            id = "detail-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(detailObservation))
        val chapterTwo = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        val staleLegacyObservation = fixture.addonEvidence(
            id = "legacy-chapter-one",
            rawLabel = "Chapter 1",
            externalKey = "101:/chapter/shared",
            producerId = "mihon-legacy:title:101",
        ).copy(observedAt = 100L)
        fixture.reconciler.execute("title", listOf(staleLegacyObservation))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(chapterTwo.id)
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldHaveSize 1
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "detail-addon",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe chapterTwo.id
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "mihon-legacy:title:101",
            "101:/chapter/shared",
        ) shouldBe null
    }

    @Test
    fun `older legacy observation matching newer detail identity may reuse its canonical mapping`() = runTest {
        val fixture = fixture()
        val detailObservation = fixture.addonEvidence(
            id = "detail-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(detailObservation))
        val chapterTwo = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        val legacyObservation = fixture.addonEvidence(
            id = "legacy-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "mihon-legacy:title:101",
        ).copy(observedAt = 100L)
        fixture.reconciler.execute("title", listOf(legacyObservation))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(chapterTwo.id)
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "mihon-legacy:title:101",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe chapterTwo.id
    }

    @Test
    fun `newer detail conflict cannot fork an existing legacy source chapter identity`() = runTest {
        val fixture = fixture()
        val legacyObservation = fixture.addonEvidence(
            id = "legacy-chapter-one",
            rawLabel = "Chapter 1",
            externalKey = "101:/chapter/shared",
            producerId = "mihon-legacy:title:101",
        ).copy(observedAt = 100L)
        fixture.reconciler.execute("title", listOf(legacyObservation))
        val legacyChapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        val existingVariant = ChapterVariant(
            id = "legacy-variant",
            canonicalChapterId = legacyChapter.id,
            sourceId = 101L,
            sourceChapterId = "/chapter/shared",
            rawName = "Chapter 1",
        )
        fixture.chapterRepository.upsertVariant(existingVariant)

        val newerDetailObservation = fixture.addonEvidence(
            id = "detail-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(newerDetailObservation))
        fixture.reconciler.execute("title", listOf(newerDetailObservation))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(legacyChapter.id)
        fixture.chapterRepository.getById(legacyChapter.id)?.confirmation shouldBe
            CanonicalChapterConfirmation.CONFLICTED
        fixture.chapterRepository.getVariantBySourceIdentity(101L, "/chapter/shared") shouldBe existingVariant
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "mihon-legacy:title:101",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe legacyChapter.id
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "detail-addon",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `newer legacy conflict cannot fork an existing detail source chapter identity`() = runTest {
        val fixture = fixture()
        val detailObservation = fixture.addonEvidence(
            id = "detail-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 100L)
        fixture.reconciler.execute("title", listOf(detailObservation))
        val detailChapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        val existingVariant = ChapterVariant(
            id = "detail-variant",
            canonicalChapterId = detailChapter.id,
            sourceId = 101L,
            sourceChapterId = "/chapter/shared",
            rawName = "Chapter 2",
        )
        fixture.chapterRepository.upsertVariant(existingVariant)

        val newerLegacyObservation = fixture.addonEvidence(
            id = "legacy-chapter-one",
            rawLabel = "Chapter 1",
            externalKey = "101:/chapter/shared",
            producerId = "mihon-legacy:title:101",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(newerLegacyObservation))
        fixture.reconciler.execute("title", listOf(newerLegacyObservation))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(detailChapter.id)
        fixture.chapterRepository.getVariantBySourceIdentity(101L, "/chapter/shared") shouldBe existingVariant
        fixture.chapterRepository.getVariantsByCanonicalChapterId(detailChapter.id) shouldBe listOf(existingVariant)
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "detail-addon",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe detailChapter.id
        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "mihon-legacy:title:101",
            "101:/chapter/shared",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `conflicting addon observations with the same fetch start are discarded without aborting refresh`() = runTest {
        val fixture = fixture()
        val firstObservation = fixture.addonEvidence(
            id = "detail-chapter-two",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(firstObservation))
        val chapterTwo = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        val contradictoryReplay = fixture.addonEvidence(
            id = "detail-chapter-one",
            rawLabel = "Chapter 1",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(contradictoryReplay))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(chapterTwo.id)
        val persisted = fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "detail-addon",
            "101:/chapter/shared",
        )
        persisted?.evidence?.rawLabel shouldBe "Chapter 2"
        persisted?.mappedCanonicalChapterId shouldBe chapterTwo.id
    }

    @Test
    fun `identical addon observation replay at the same fetch start remains idempotent`() = runTest {
        val fixture = fixture()
        val original = fixture.addonEvidence(
            id = "detail-observation-original",
            rawLabel = "Chapter 2",
            externalKey = "101:/chapter/shared",
            producerId = "detail-addon",
        ).copy(observedAt = 200L)
        fixture.reconciler.execute("title", listOf(original))
        val chapterTwo = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute("title", listOf(original.copy(id = "detail-observation-replay")))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(chapterTwo.id)
        val persisted = fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.ADDON,
            "detail-addon",
            "101:/chapter/shared",
        )
        persisted?.evidence shouldBe original
        persisted?.mappedCanonicalChapterId shouldBe chapterTwo.id
    }

    @Test
    fun `editorial evidence may change at the same caller timestamp`() = runTest {
        val fixture = fixture()
        val firstObservation = fixture.editorialEvidence(
            rawLabel = "Chapter 1",
            externalKey = "editorial-chapter-shared",
        )
        fixture.reconciler.execute("title", listOf(firstObservation))

        val sameTimestampUpdate = fixture.editorialEvidence(
            rawLabel = "Chapter 2",
            externalKey = "editorial-chapter-shared",
        ).copy(observedAt = firstObservation.observedAt)
        fixture.reconciler.execute("title", listOf(sameTimestampUpdate))

        fixture.evidenceRepository.getByProducerExternalKey(
            ProducerKind.INTEGRATION,
            "mal",
            "editorial-chapter-shared",
        )?.evidence?.rawLabel shouldBe "Chapter 2"
    }

    @Test
    fun `legacy evidence adapter rehomes a reused URL without losing an independently supported chapter`() =
        runTest {
            val fixture = fixture()
            val volumeOne = existingChapter("chapter-volume-1", volume = 1)
            val volumeTwo = existingChapter("chapter-volume-2", volume = 2)
            fixture.chapterRepository.upsert(volumeOne)
            fixture.chapterRepository.upsert(volumeTwo)
            val adapter = LegacyInventoryEvidenceAdapter(ParseCanonicalChapterVolume())

            fun sourceInventory(sourceId: Long, label: String) = SourceChapterInventory(
                sourceMappingId = "mapping-" + sourceId,
                sourceId = sourceId,
                canonicalTitleId = "title",
                language = if (sourceId == 101L) "en" else "pt-BR",
                chapters = listOf(
                    SourceChapterSnapshot(
                        sourceId = sourceId,
                        sourceMappingId = "mapping-" + sourceId,
                        sourceChapterId = "/reused-key",
                        rawName = label,
                        rawNumberHint = 4.0,
                    ),
                ),
            )
            val en = sourceInventory(101L, "Vol. 1 Ch. 4")
            val pt = sourceInventory(202L, "Vol. 1 Ch. 4")
            fixture.reconciler.execute(
                "title",
                adapter.adapt(en, 10L) + adapter.adapt(pt, 10L),
            )

            suspend fun mappedChapter(sourceId: Long): String? =
                fixture.evidenceRepository.getByProducerExternalKey(
                    ProducerKind.ADDON,
                    "mihon-legacy:title:" + sourceId,
                    "$sourceId:/reused-key",
                )?.mappedCanonicalChapterId
            mappedChapter(101L) shouldBe volumeOne.id
            mappedChapter(202L) shouldBe volumeOne.id

            // A reused URL is not proof that the new edition is still volume 1.
            fixture.reconciler.execute(
                "title",
                adapter.adapt(sourceInventory(101L, "Vol. 2 Ch. 4"), 20L),
            )
            mappedChapter(101L) shouldBe volumeTwo.id
            mappedChapter(202L) shouldBe volumeOne.id
            fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id }.toSet() shouldBe
                setOf(volumeOne.id, volumeTwo.id)

            // A later partial inventory never discards evidence for an omitted source.
            fixture.reconciler.execute("title", adapter.adapt(en.copy(chapters = emptyList()), 30L))
            mappedChapter(101L) shouldBe volumeTwo.id
            mappedChapter(202L) shouldBe volumeOne.id
        }

    @Test
    fun `changed volume on stable key conflicts old chapter and rehomes evidence`() = runTest {
        val fixture = fixture()
        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "initial-observation",
                    rawLabel = "Chapter 37",
                    externalKey = "reused-source-key",
                    volume = 1,
                ),
            ),
        )
        val originalChapter = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "updated-observation",
                    rawLabel = "Chapter 37",
                    externalKey = "reused-source-key",
                    volume = 2,
                ).copy(observedAt = 20L),
            ),
        )

        fixture.chapterRepository.getById(originalChapter.id)?.confirmation shouldBe
            CanonicalChapterConfirmation.CONFLICTED
        val volumeTwoChapter = fixture.chapterRepository.getByCanonicalTitleId("title")
            .single { it.volume == 2 }
        volumeTwoChapter.id shouldBe "chapter-2"
        val storedEvidence = fixture.evidenceRepository.getByCanonicalTitleId("title").single()
        storedEvidence.evidence.id shouldBe "initial-observation"
        storedEvidence.mappedCanonicalChapterId shouldBe volumeTwoChapter.id
    }

    @Test
    fun `reliable unqualified add-on observation reuses sole explicit volume candidate`() = runTest {
        val fixture = fixture()
        val volumeOne = fixture.addonEvidence(
            id = "volume-one-observation",
            rawLabel = "Chapter 37",
            externalKey = "source-one-37",
            producerId = "source-one",
            volume = 1,
        )
        val unknownVolume = fixture.addonEvidence(
            id = "unknown-volume-observation",
            rawLabel = "Chapter 37",
            externalKey = "source-two-37",
            producerId = "source-two",
        )

        fixture.reconciler.execute("title", listOf(volumeOne, unknownVolume))

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 1
        val canonical = chapters.single()
        canonical.volume shouldBe 1
        canonical.baseNumber shouldBe 37
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldHaveSize 2
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "source-one",
            externalChapterKey = "source-one-37",
        )?.mappedCanonicalChapterId shouldBe canonical.id
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "source-two",
            externalChapterKey = "source-two-37",
        )?.mappedCanonicalChapterId shouldBe canonical.id
    }

    @Test
    fun `legacy unqualified mapping rehomes to sole explicit volume candidate on refresh`() = runTest {
        val fixture = fixture()
        val qualified = existingChapter("chapter-qualified", volume = 1)
        val legacy = existingChapter("chapter-legacy", volume = null)
        fixture.chapterRepository.upsert(qualified)
        fixture.chapterRepository.upsert(legacy)

        val observation = fixture.addonEvidence(
            id = "legacy-evidence",
            rawLabel = "Chapter 4",
            externalKey = "source-4",
            producerId = "source-two",
        )
        fixture.evidenceRepository.upsert(
            evidence = observation,
            mappedCanonicalChapterId = legacy.id,
        )

        fixture.reconciler.execute(
            "title",
            listOf(observation.copy(id = "refresh", observedAt = 20L)),
        )

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "source-two",
            externalChapterKey = "source-4",
        )?.mappedCanonicalChapterId shouldBe qualified.id
    }

    @Test
    fun `reliable addon refresh removes unsupported exact duplicate of a stably mapped zero chapter`() = runTest {
        val fixture = fixture()
        val observation = fixture.addonEvidence(
            id = "mangadex-zero",
            rawLabel = "Chapter 0",
            externalKey = "mangadex-zero",
        )
        fixture.reconciler.execute("title", listOf(observation))
        val mappedZero = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.chapterRepository.upsert(
            existingChapter("legacy-zero").copy(
                displayNumber = "0",
                baseNumber = 0,
            ),
        )
        fixture.reconciler.execute("title", listOf(observation.copy(id = "refresh")))

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf(mappedZero.id)
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "mangadex-zero",
        )?.mappedCanonicalChapterId shouldBe mappedZero.id
    }

    @Test
    fun `unqualified add-on evidence stays unmapped when multiple unqualified candidates exist`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-first"))
        fixture.chapterRepository.upsert(existingChapter("chapter-second"))

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 4", externalKey = "ambiguous-chapter-4")),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-first", "chapter-second")
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "ambiguous-chapter-4",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `editorial unqualified evidence stays unmapped beside an explicit volume candidate`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-volume-1", volume = 1))

        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 4", externalKey = "editorial-chapter-4")),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe listOf("chapter-volume-1")
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.INTEGRATION,
            producerId = "mal",
            externalChapterKey = "editorial-chapter-4",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `editorial unqualified evidence remains ambiguous beside qualified and unqualified candidates`() = runTest {
        val fixture = fixture()
        fixture.chapterRepository.upsert(existingChapter("chapter-unqualified"))
        fixture.chapterRepository.upsert(existingChapter("chapter-volume-1", volume = 1))

        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 4", externalKey = "editorial-chapter-4")),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title").map { it.id } shouldBe
            listOf("chapter-unqualified", "chapter-volume-1")
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.INTEGRATION,
            producerId = "mal",
            externalChapterKey = "editorial-chapter-4",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `unknown volume refresh preserves a previously mapped stable external key`() = runTest {
        val fixture = fixture()
        val volumeOne = fixture.addonEvidence(
            id = "first-source-observation",
            rawLabel = "Chapter 37",
            externalKey = "first-source-37",
            producerId = "source-one",
            volume = 1,
        )
        val volumeTwo = fixture.addonEvidence(
            id = "second-source-observation",
            rawLabel = "Chapter 37",
            externalKey = "second-source-37",
            producerId = "source-two",
            volume = 2,
        )
        fixture.reconciler.execute("title", listOf(volumeOne, volumeTwo))
        val volumeOneChapterId = fixture.chapterRepository.getByCanonicalTitleId("title")
            .single { it.volume == 1 }
            .id

        fixture.reconciler.execute(
            "title",
            listOf(volumeOne.copy(id = "first-source-refresh", volume = null, observedAt = 20L)),
        )

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 2
        val storedEvidence = fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "source-one",
            externalChapterKey = "first-source-37",
        )
        storedEvidence?.evidence?.id shouldBe "first-source-observation"
        storedEvidence?.mappedCanonicalChapterId shouldBe volumeOneChapterId
    }

    @Test
    fun `unknown volume stays unmapped when the same chapter identity has multiple volume candidates`() = runTest {
        val fixture = fixture()
        val knownVolumes = listOf(
            fixture.addonEvidence(
                id = "volume-one-observation",
                rawLabel = "Chapter 37",
                externalKey = "source-one-37",
                producerId = "source-one",
                volume = 1,
            ),
            fixture.addonEvidence(
                id = "volume-two-observation",
                rawLabel = "Chapter 37",
                externalKey = "source-two-37",
                producerId = "source-two",
                volume = 2,
            ),
        )
        val unknownVolume = fixture.addonEvidence(
            id = "unknown-volume-observation",
            rawLabel = "Chapter 37",
            externalKey = "source-three-37",
            producerId = "source-three",
        )

        fixture.reconciler.execute("title", knownVolumes + unknownVolume)

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldHaveSize 2
        fixture.evidenceRepository.getByCanonicalTitleId("title") shouldHaveSize 3
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "source-three",
            externalChapterKey = "source-three-37",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `decimal and extra evidence remain distinct logical chapters`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "decimal-observation",
                    rawLabel = "Chapter 12.5",
                    externalKey = "decimal",
                ),
                fixture.addonEvidence(
                    id = "extra-observation",
                    rawLabel = "Extra 12",
                    externalKey = "extra",
                ),
            ),
        )

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 2
        chapters.map { it.id }.distinct() shouldHaveSize 2
        chapters.map { it.displayNumber }.toSet() shouldBe setOf("12.5", "Extra 12")
    }

    @Test
    fun `exact external evidence identity reuses its mapped chapter`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 37", externalKey = "stable-37")),
        )
        val original = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "observation-2",
                    rawLabel = "Chapter 37 - Revised title",
                    externalKey = "stable-37",
                ).copy(observedAt = 20L),
            ),
        )

        val chapters = fixture.chapterRepository.getByCanonicalTitleId("title")
        chapters shouldHaveSize 1
        chapters.single().id shouldBe original.id
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "stable-37",
        )?.mappedCanonicalChapterId shouldBe original.id
    }

    // Regression guard: a provider reusing a stable key must never cross canonical chapter identity.
    @Test
    fun `reused external key conflicts old chapter and rehomes evidence`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 12", externalKey = "same-key")),
        )
        val chapter12 = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "changed-observation",
                    rawLabel = "Chapter 13",
                    externalKey = "same-key",
                ).copy(observedAt = 20L),
            ),
        )

        fixture.chapterRepository.getById(chapter12.id)?.confirmation shouldBe
            CanonicalChapterConfirmation.CONFLICTED
        val chapter13 = fixture.chapterRepository.getByCanonicalTitleId("title")
            .single { it.baseNumber == 13 }
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "same-key",
        )?.mappedCanonicalChapterId shouldBe chapter13.id
    }

    // Post-smoke P1 regression: a provider release must never cross canonical chapter identity.
    @Test
    fun `conflicting stable external key is detached from the old canonical chapter`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.addonEvidence(rawLabel = "Chapter 4", externalKey = "stable-key")),
        )
        val chapter4 = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(
                    id = "changed",
                    rawLabel = "Chapter 126",
                    externalKey = "stable-key",
                ).copy(observedAt = 20L),
            ),
        )

        fixture.chapterRepository.getById(chapter4.id)?.confirmation shouldBe CanonicalChapterConfirmation.CONFLICTED
        val chapter126 = fixture.chapterRepository.getByCanonicalTitleId("title")
            .single { it.baseNumber == 126 }
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "stable-key",
        )?.mappedCanonicalChapterId shouldBe chapter126.id
    }

    @Test
    fun `one conflicting provider release does not poison independently supported canonical chapter`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(id = "pt", rawLabel = "Chapter 4", externalKey = "pt-4"),
                fixture.addonEvidence(id = "en", rawLabel = "Chapter 4", externalKey = "en-stable"),
            ),
        )
        val chapter4 = fixture.chapterRepository.getByCanonicalTitleId("title").single()

        fixture.reconciler.execute(
            "title",
            listOf(
                fixture.addonEvidence(id = "en-new", rawLabel = "Chapter 126", externalKey = "en-stable")
                    .copy(observedAt = 20L),
            ),
        )

        fixture.chapterRepository.getById(chapter4.id)?.confirmation shouldBe
            CanonicalChapterConfirmation.PROVISIONAL
        val chapter126 = fixture.chapterRepository.getByCanonicalTitleId("title")
            .single { it.baseNumber == 126 }
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "en-stable",
        )?.mappedCanonicalChapterId shouldBe chapter126.id
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "pt-4",
        )?.mappedCanonicalChapterId shouldBe chapter4.id
    }

    @Test
    fun `conflicting positive numeric hint cannot create a canonical mapping from the label alone`() = runTest {
        val fixture = fixture()
        val conflicting = fixture.addonEvidence(
            id = "chapter-one-with-wrong-hint",
            rawLabel = "Chapter 1",
            externalKey = "source-key-826",
        ).copy(rawNumber = 826.0)

        fixture.reconciler.execute("title", listOf(conflicting))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-826",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `zero numeric hint conflicting with chapter one cannot create canonical mapping`() = runTest {
        val fixture = fixture()
        val conflicting = fixture.addonEvidence(
            id = "chapter-one-with-zero-hint",
            rawLabel = "Chapter 1",
            externalKey = "source-key-zero",
        ).copy(rawNumber = 0.0)

        fixture.reconciler.execute("title", listOf(conflicting))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-zero",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `fractional numeric hint conflicting with an integer label cannot create canonical mapping`() = runTest {
        val fixture = fixture()
        val conflicting = fixture.addonEvidence(
            id = "chapter-thirty-eight-with-fractional-hint",
            rawLabel = "Chapter 38",
            externalKey = "source-key-fractional",
        ).copy(rawNumber = 0.1)

        fixture.reconciler.execute("title", listOf(conflicting))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-fractional",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `titled zero placeholder cannot create canonical mapping without trustworthy identity`() = runTest {
        val fixture = fixture()
        val ambiguous = fixture.addonEvidence(
            id = "chapter-zero-titled-placeholder",
            rawLabel = "Chapter 0: Tragedy",
            externalKey = "source-key-zero-title",
        ).copy(rawNumber = 0.0)

        fixture.reconciler.execute("title", listOf(ambiguous))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-zero-title",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `bare volume zero placeholders cannot create repeated canonical zero rows`() = runTest {
        val fixture = fixture()
        val placeholders = listOf(
            fixture.addonEvidence(
                id = "volume-one-zero",
                rawLabel = "Vol. 1 Ch. 0",
                externalKey = "source-volume-one-zero",
                producerId = "source-one",
                volume = 1,
            ).copy(rawNumber = 0.0),
            fixture.addonEvidence(
                id = "volume-two-zero",
                rawLabel = "Vol. 2 Ch. 0",
                externalKey = "source-volume-two-zero",
                producerId = "source-two",
                volume = 2,
            ).copy(rawNumber = 0.0),
        )

        fixture.reconciler.execute("title", placeholders)

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByCanonicalTitleId("title")
            .map { it.mappedCanonicalChapterId }
            .toSet() shouldBe setOf(null)
    }

    @Test
    fun `refresh detaches a previously persisted bare volume zero placeholder`() = runTest {
        val fixture = fixture()
        val historicalChapter = existingChapter("historical-volume-zero", volume = 1).copy(
            displayNumber = "0",
            baseNumber = 0,
            confirmation = CanonicalChapterConfirmation.PROVISIONAL,
        )
        val observation = fixture.addonEvidence(
            id = "volume-one-zero",
            rawLabel = "Vol. 1 Ch. 0",
            externalKey = "source-volume-one-zero",
            volume = 1,
        ).copy(rawNumber = 0.0)
        fixture.chapterRepository.upsert(historicalChapter)
        fixture.evidenceRepository.upsert(observation, historicalChapter.id)

        fixture.reconciler.execute(
            "title",
            listOf(observation.copy(id = "refreshed-volume-one-zero", observedAt = 20L)),
        )

        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-volume-one-zero",
        )?.mappedCanonicalChapterId shouldBe null
        fixture.chapterRepository.getById(historicalChapter.id) shouldBe historicalChapter
    }

    @Test
    fun `deleted fractional tombstone cannot create canonical mapping`() = runTest {
        val fixture = fixture()
        val deleted = fixture.addonEvidence(
            id = "deleted-fractional-placeholder",
            rawLabel = "Chapter 0.1: vol.[DELETED] ch.[DELETED]",
            externalKey = "source-key-deleted-fractional",
        ).copy(rawNumber = 0.1)

        fixture.reconciler.execute("title", listOf(deleted))

        fixture.chapterRepository.getByCanonicalTitleId("title") shouldBe emptyList()
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-deleted-fractional",
        )?.mappedCanonicalChapterId shouldBe null
    }

    @Test
    fun `plain zero and fractional chapter evidence remain valid`() = runTest {
        val fixture = fixture()
        val zero = fixture.addonEvidence(
            id = "chapter-zero",
            rawLabel = "Chapter 0",
            externalKey = "source-key-zero",
        ).copy(rawNumber = 0.0)
        val half = fixture.addonEvidence(
            id = "chapter-zero-half",
            rawLabel = "Chapter 0.5",
            externalKey = "source-key-zero-half",
        ).copy(rawNumber = 0.5)

        fixture.reconciler.execute("title", listOf(zero, half))

        fixture.chapterRepository.getByCanonicalTitleId("title")
            .map { it.displayNumber }
            .toSet() shouldBe setOf("0", "0.5")
    }

    @Test
    fun `stale same-provider observation is discarded without aborting a fresh sibling`() = runTest {
        val fixture = fixture()
        val current = fixture.addonEvidence(
            id = "current-one",
            rawLabel = "Chapter 1",
            externalKey = "source-key-1",
        ).copy(observedAt = 20L)
        fixture.reconciler.execute("title", listOf(current))
        val chapterOneId = fixture.chapterRepository.getByCanonicalTitleId("title").single().id

        val stale = current.copy(
            id = "stale-one",
            rawLabel = "Chapter 826",
            rawNumber = 826.0,
            observedAt = 10L,
        )
        val freshSibling = fixture.addonEvidence(
            id = "fresh-two",
            rawLabel = "Chapter 2",
            externalKey = "source-key-2",
        ).copy(observedAt = 30L)

        fixture.reconciler.execute("title", listOf(stale, freshSibling))

        fixture.chapterRepository.getByCanonicalTitleId("title")
            .mapNotNull { it.baseNumber }
            .toSet() shouldBe setOf(1, 2)
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-1",
        )?.mappedCanonicalChapterId shouldBe chapterOneId
        fixture.evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.ADDON,
            producerId = "addon",
            externalChapterKey = "source-key-2",
        )?.mappedCanonicalChapterId shouldBe fixture.chapterRepository
            .getByCanonicalTitleId("title")
            .single { it.baseNumber == 2 }
            .id
    }

    @Test
    fun `provider omission never deletes an already materialized canonical chapter`() = runTest {
        val fixture = fixture()

        fixture.reconciler.execute(
            "title",
            listOf(fixture.editorialEvidence(rawLabel = "Chapter 50", externalKey = "mal-50")),
        )
        val chapterId = fixture.chapterRepository.getByCanonicalTitleId("title").single().id

        fixture.reconciler.execute("title", emptyList())

        val remaining = fixture.chapterRepository.getByCanonicalTitleId("title").single()
        remaining.id shouldBe chapterId
        remaining.confirmation shouldBe CanonicalChapterConfirmation.CONFIRMED
    }

    private fun fixture(diagnostics: ChapterInventoryDiagnostics? = null): Fixture {
        val chapterRepository = FakeCanonicalChapterRepository()
        val evidenceRepository = FakeChapterEvidenceRepository()
        var nextId = 0
        val reconciler = ReconcileChapterEvidence(
            parser = ParseCanonicalChapterLabel(),
            canonicalChapterRepository = chapterRepository,
            evidenceRepository = evidenceRepository,
            idFactory = { "chapter-${++nextId}" },
            clock = { 100L },
            diagnostics = diagnostics ?: NoOpChapterInventoryDiagnostics,
        )
        return Fixture(reconciler, chapterRepository, evidenceRepository)
    }

    private fun existingChapter(id: String, volume: Int? = null) = CanonicalChapter(
        id = id,
        canonicalTitleId = "title",
        displayNumber = "4",
        volume = volume,
        title = null,
        type = tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType.REGULAR,
        baseNumber = 4,
        part = null,
        alphaSuffix = null,
        confidence = 1.0,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private data class Fixture(
        val reconciler: ReconcileChapterEvidence,
        val chapterRepository: FakeCanonicalChapterRepository,
        val evidenceRepository: FakeChapterEvidenceRepository,
    ) {
        fun addonEvidence(
            id: String = "addon-evidence",
            rawLabel: String,
            externalKey: String?,
            producerId: String = "addon",
            volume: Int? = null,
        ) = ChapterEvidence(
            id = id,
            canonicalTitleId = "title",
            producerKind = ProducerKind.ADDON,
            producerId = producerId,
            externalChapterKey = externalKey,
            rawLabel = rawLabel,
            rawNumber = null,
            volume = volume,
            title = null,
            observedAt = 10L,
            confidence = 1.0,
            authority = ChapterEvidenceAuthority.ADDON_PROVISIONAL,
        )

        fun editorialEvidence(
            id: String = "editorial-evidence",
            rawLabel: String,
            externalKey: String?,
        ) = ChapterEvidence(
            id = id,
            canonicalTitleId = "title",
            producerKind = ProducerKind.INTEGRATION,
            producerId = "mal",
            externalChapterKey = externalKey,
            rawLabel = rawLabel,
            rawNumber = null,
            volume = null,
            title = null,
            observedAt = 20L,
            confidence = 1.0,
            authority = ChapterEvidenceAuthority.EDITORIAL,
        )
    }

    private class RecordingDiagnostics : ChapterInventoryDiagnostics {
        val events = mutableListOf<ChapterInventoryDiagnosticEvent>()
        private var recordingTitle: String? = null

        override fun start(canonicalTitleId: String): String {
            recordingTitle = canonicalTitleId
            return "test-session"
        }

        override fun stop() {
            recordingTitle = null
        }

        override fun clear() {
            events.clear()
            recordingTitle = null
        }

        override fun isRecording(canonicalTitleId: String): Boolean = recordingTitle == canonicalTitleId

        override fun record(event: ChapterInventoryDiagnosticEvent) {
            if (recordingTitle != null) events += event
        }

        override fun report(): String = events.joinToString("\n")
    }

    private class FakeChapterEvidenceRepository : ChapterEvidenceRepository {
        private val records = mutableListOf<PersistedChapterEvidence>()
        private val inventoryWatermarks = mutableMapOf<String, MutableMap<String, Long>>()

        var providerWatermarkReadCount = 0
            private set

        override suspend fun providerInventoryWatermarks(canonicalTitleId: String): Map<String, Long> {
            providerWatermarkReadCount++
            return inventoryWatermarks[canonicalTitleId].orEmpty().toMap()
        }

        override suspend fun markProviderInventoryComplete(
            canonicalTitleId: String,
            producerId: String,
            observedAt: Long,
        ) {
            val watermarks = inventoryWatermarks.getOrPut(canonicalTitleId) { mutableMapOf() }
            watermarks[producerId] = maxOf(watermarks[producerId] ?: 0L, observedAt)
        }

        var titleSnapshotCount = 0
            private set
        var externalKeyLookupCount = 0
            private set
        var batchWriteCount = 0
            private set
        var singleWriteCount = 0
            private set

        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<PersistedChapterEvidence> {
            titleSnapshotCount++
            return records.filter { it.evidence.canonicalTitleId == canonicalTitleId }
        }

        override suspend fun getByProducerExternalKey(
            producerKind: ProducerKind,
            producerId: String,
            externalChapterKey: String,
        ): PersistedChapterEvidence? {
            externalKeyLookupCount++
            return records.firstOrNull {
                it.evidence.producerKind == producerKind &&
                    it.evidence.producerId == producerId &&
                    it.evidence.externalChapterKey == externalChapterKey
            }
        }

        override suspend fun upsert(
            evidence: ChapterEvidence,
            mappedCanonicalChapterId: String?,
        ): PersistedChapterEvidence {
            singleWriteCount++
            return persist(evidence, mappedCanonicalChapterId)
        }

        override suspend fun upsertBatch(
            writes: List<tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceWrite>,
        ): List<PersistedChapterEvidence> {
            batchWriteCount++
            return writes.map { write -> persist(write.evidence, write.mappedCanonicalChapterId) }
        }

        private fun persist(
            evidence: ChapterEvidence,
            mappedCanonicalChapterId: String?,
        ): PersistedChapterEvidence {
            val externalIndex = evidence.externalChapterKey?.let { key ->
                records.indexOfFirst {
                    it.evidence.producerKind == evidence.producerKind &&
                        it.evidence.producerId == evidence.producerId &&
                        it.evidence.externalChapterKey == key
                }
            } ?: -1
            val idIndex = records.indexOfFirst { it.evidence.id == evidence.id }
            val existingIndex = if (externalIndex >= 0) externalIndex else idIndex
            val stableEvidence = if (existingIndex >= 0) {
                evidence.copy(id = records[existingIndex].evidence.id)
            } else {
                evidence
            }
            val persisted = PersistedChapterEvidence(stableEvidence, mappedCanonicalChapterId)
            if (existingIndex >= 0) {
                records[existingIndex] = persisted
            } else {
                records += persisted
            }
            return persisted
        }
    }

    private class FakeCanonicalChapterRepository : CanonicalChapterRepository {
        private val chapters = linkedMapOf<String, CanonicalChapter>()
        private val variants = linkedMapOf<Pair<Long, String>, ChapterVariant>()
        private val state = MutableStateFlow<List<CanonicalChapter>>(emptyList())

        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<CanonicalChapter> =
            chapters.values.filter { it.canonicalTitleId == canonicalTitleId }

        override fun observeByCanonicalTitleId(canonicalTitleId: String): Flow<List<CanonicalChapter>> = state

        override suspend fun getById(id: String): CanonicalChapter? = chapters[id]

        override suspend fun getVariantBySourceIdentity(
            sourceId: Long,
            sourceChapterId: String,
        ): ChapterVariant? = variants[sourceId to sourceChapterId]

        override suspend fun getVariantsByCanonicalChapterId(canonicalChapterId: String): List<ChapterVariant> =
            variants.values.filter { it.canonicalChapterId == canonicalChapterId }

        override suspend fun getVariantsBySourceMappingId(sourceMappingId: String): List<ChapterVariant> =
            variants.values.filter { it.sourceMappingId == sourceMappingId }

        override suspend fun upsert(chapter: CanonicalChapter) {
            chapters[chapter.id] = chapter
            state.value = chapters.values.toList()
        }

        override suspend fun upsertVariant(variant: ChapterVariant) {
            variants[variant.sourceId to variant.sourceChapterId] = variant
        }

        override suspend fun consolidateExactDuplicateIfSafe(
            canonicalTitleId: String,
            preferredChapterId: String,
            duplicateChapterId: String,
        ): Boolean {
            val preferred = chapters[preferredChapterId] ?: return false
            val duplicate = chapters[duplicateChapterId] ?: return false
            if (
                preferred.canonicalTitleId != canonicalTitleId ||
                duplicate.canonicalTitleId != canonicalTitleId ||
                preferred.type != tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType.REGULAR ||
                duplicate.type != tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType.REGULAR ||
                preferred.identity != duplicate.identity ||
                preferred.volume != duplicate.volume
            ) {
                return false
            }
            variants.replaceAll { _, variant ->
                if (variant.canonicalChapterId == duplicateChapterId) {
                    variant.copy(canonicalChapterId = preferredChapterId)
                } else {
                    variant
                }
            }
            chapters.remove(duplicateChapterId)
            state.value = chapters.values.toList()
            return true
        }

        override suspend fun upsertBatch(
            chapters: List<CanonicalChapter>,
            variants: List<ChapterVariant>,
        ) {
            chapters.forEach { upsert(it) }
            variants.forEach { upsertVariant(it) }
        }
    }
}
