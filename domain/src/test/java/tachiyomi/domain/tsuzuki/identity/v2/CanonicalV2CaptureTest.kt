package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCredit
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditRecord
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

class CanonicalV2CaptureTest {
    @Test
    fun `four independent providers and missing coverage remain distinct in replay`() = runTest {
        val mal = row("mal", "1")
        val kitsu = row("kitsu", "2").copy(externalIds = mapOf("mal" to "1"))
        val shikimori = row("shikimori", "1")
        val calls = mutableSetOf<String>()
        val providers = listOf(
            provider("mal", {
                calls += "mal"
                Result.success(CatalogPage(listOf(mal), false))
            }, mal),
            provider("kitsu", {
                calls += "kitsu"
                Result.success(CatalogPage(listOf(kitsu), false))
            }, kitsu),
            provider("shikimori", {
                calls += "shikimori"
                Result.success(CatalogPage(emptyList(), false))
            }, shikimori),
            provider("mangaupdates", {
                calls += "mangaupdates"
                Result.failure(IllegalStateException())
            }, null),
        )
        val capture = CaptureCanonicalCatalogEvidence(registry(providers)) { 7 }.execute(listOf("Work"), callsExpected)
        calls shouldBe callsExpected
        val states = capture.reports.associate { it.provider to it.state }
        states["mal"] shouldBe CatalogCaptureState.COMPLETE
        states["kitsu"] shouldBe CatalogCaptureState.COMPLETE
        states["shikimori"] shouldBe CatalogCaptureState.COMPLETE
        states["mangaupdates"] shouldBe CatalogCaptureState.UNAVAILABLE
        capture.replay.works.size shouldBe 2
        capture.replay.works.all { !it.creditsComplete } shouldBe true
        val result = capture.resolve(EvidenceRef("mal", EvidenceEntity.WORK, "1"))
        result.corroborated shouldBe setOf(EvidenceRef("kitsu", EvidenceEntity.WORK, "2"))
        val encoded = Json.encodeToString(CatalogEvidenceCapture.serializer(), capture)
        Json.decodeFromString<CatalogEvidenceCapture>(encoded) shouldBe capture
    }

    @Test
    fun `partial search cannot certify otherwise linked detail`() = runTest {
        val mal = row("mal", "1")
        val kitsu = row("kitsu", "2").copy(externalIds = mapOf("mal" to "1"))
        val sources = listOf(
            provider("mal", { Result.success(CatalogPage(listOf(mal), false)) }, mal),
            provider("kitsu", { Result.success(CatalogPage(listOf(kitsu), true)) }, kitsu),
        )
        val capture = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }.execute(
            listOf("Work"),
            setOf("mal", "kitsu"),
        )
        capture.reports.single { it.provider == "kitsu" }.state shouldBe CatalogCaptureState.PARTIAL
        capture.resolve(EvidenceRef("mal", EvidenceEntity.WORK, "1")).corroborated shouldBe emptySet()
    }

    @Test
    fun `different detail id is retained as incomplete not a replacement candidate`() = runTest {
        val item = row("mal", "1")
        val sources =
            listOf(provider("mal", { Result.success(CatalogPage(listOf(item), false)) }, item.copy(providerId = "2")))
        val capture = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }.execute(listOf("Work"), setOf("mal"))
        capture.replay.works.single().state shouldBe ObservationState.PARTIAL
        capture.replay.works.single().ref.id shouldBe "1"
        capture.reports.single().state shouldBe CatalogCaptureState.PARTIAL
    }

    @Test
    fun `punctuation differences discover details but do not include a longer spin off title`() = runTest {
        val item = row("mal", "1").copy(title = "Work!")
        val spinOff = row("mal", "2").copy(title = "Work! - Sequel")
        val sources = listOf(provider("mal", { Result.success(CatalogPage(listOf(item, spinOff), false)) }, item))
        val capture = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }.execute(listOf("Work"), setOf("mal"))
        val report = capture.reports.single()
        report.observed.size shouldBe 2
        report.verifiedDetails shouldBe setOf(EvidenceRef("mal", EvidenceEntity.WORK, "1"))
        capture.replay.works.single().creditsComplete shouldBe false
    }

    @Test
    fun `missing registry is not an empty catalog`() = runTest {
        val capture = CaptureCanonicalCatalogEvidence(registry(emptyList())) { 7 }.execute(
            listOf("Work"),
            callsExpected,
        )
        capture.replay.works shouldBe emptyList()
        capture.reports.map { it.state }.toSet() shouldBe setOf(CatalogCaptureState.NOT_REGISTERED)
    }

    @Test
    fun `verified catalog detail exposes both credit roles without asserting scope or completeness`() = runTest {
        val item = row("mal", "1").copy(artists = listOf("Illustrator"))
        val sources = listOf(provider("mal", { Result.success(CatalogPage(listOf(item), false)) }, item))
        val capture = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }.execute(listOf("Work"), setOf("mal"))
        val presentation = capture.editorialCreditPresentations().single()
        presentation.record shouldBe EvidenceRef("mal", EvidenceEntity.WORK, "1")
        presentation.observedAt shouldBe 7L
        presentation.scope shouldBe EditorialCreditScope.UNKNOWN
        presentation.coverage shouldBe EditorialCreditCoverage.UNKNOWN
        presentation.claims.map { it.role to it.name } shouldBe listOf(
            EditorialCreditRole.AUTHOR to "Writer",
            EditorialCreditRole.ARTIST to "Illustrator",
        )
        presentation.claims.all { it.person == null && it.publishedRole == null } shouldBe true
        ProjectEditorialCredits().execute(presentation).compositeEligible shouldBe false
        val restored = Json.decodeFromString<CatalogEvidenceCapture>(Json.encodeToString(capture))
        restored.editorialCreditPresentations() shouldBe listOf(presentation)
    }

    @Test
    fun `search rows and mismatched details never supply editorial presentations`() = runTest {
        val item = row("mal", "1")
        val sources = listOf(
            provider("mal", { Result.success(CatalogPage(listOf(item), false)) }, item.copy(providerId = "2")),
        )
        val capture = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }.execute(listOf("Work"), setOf("mal"))
        capture.editorialCreditPresentations() shouldBe emptyList()
        val verified = EvidenceRef("mal", EvidenceEntity.WORK, "1")
        val detached = CatalogEvidenceCapture(
            EvidenceReplay(works = listOf(WorkEvidence(verified, ObservationState.COMPLETE, 7))),
            emptyList(),
        )
        detached.editorialCreditPresentations() shouldBe emptyList()
    }

    @Test
    fun `opt in captures published roles without replacing legacy identity evidence`() = runTest {
        val item = row("kitsu", "1").copy(
            publishedCreditRecord = CatalogPublishedCreditRecord(
                "kitsu",
                "1",
                listOf(
                    CatalogPublishedCredit("Story & Art", "Creator"),
                    CatalogPublishedCredit("Cover Art", "Cover contributor"),
                ),
            ),
        )
        var searches = 0
        val sources = listOf(
            provider("kitsu", {
                searches++
                Result.success(CatalogPage(listOf(item), false))
            }, item),
        )
        val collector = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }
        val result = collector.executeWithEditorialCredits(listOf("Work"), setOf("kitsu"))
        searches shouldBe 1
        val presentation = result.presentations.single()
        presentation.claims.map { it.role to it.publishedRole } shouldBe listOf(
            EditorialCreditRole.SCRIPT to "Story & Art",
            EditorialCreditRole.ARTIST to "Story & Art",
            EditorialCreditRole.UNSPECIFIED to "Cover Art",
        )
        presentation.scope shouldBe EditorialCreditScope.UNKNOWN
        presentation.coverage shouldBe EditorialCreditCoverage.UNKNOWN
        presentation.claims.all { it.person == null } shouldBe true
        ProjectEditorialCredits().execute(presentation).compositeEligible shouldBe false
        val legacy = collector.execute(listOf("Work"), setOf("kitsu"))
        result.capture shouldBe legacy
        Json.decodeFromString<CatalogEditorialCapture>(Json.encodeToString(result)) shouldBe result
    }

    @Test
    fun `mismatched rich credit record cannot replace verified legacy detail`() = runTest {
        val item = row("kitsu", "1").copy(
            publishedCreditRecord = CatalogPublishedCreditRecord(
                "kitsu",
                "2",
                listOf(CatalogPublishedCredit("Story", "Wrong person")),
            ),
        )
        val sources = listOf(provider("kitsu", { Result.success(CatalogPage(listOf(item), false)) }, item))
        val result = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }
            .executeWithEditorialCredits(listOf("Work"), setOf("kitsu"))
        val presentation = result.presentations.single()
        presentation.claims.map { it.name } shouldBe listOf("Writer")
        presentation.claims.single().publishedRole shouldBe null
    }

    @Test
    fun `raw staff ids stay in their catalog namespace and unknown roles never grant identity`() = runTest {
        val sources = listOf("mal", "shikimori", "mangaupdates").map { owner ->
            val item = row(owner, "1").copy(
                publishedCreditRecord = CatalogPublishedCreditRecord(
                    owner,
                    "1",
                    listOf(
                        CatalogPublishedCredit(if (owner == "mangaupdates") "Author" else "Story", "Writer", "7"),
                        CatalogPublishedCredit("Cover Art", "Contributor", "8"),
                    ),
                ),
            )
            provider(owner, { Result.success(CatalogPage(listOf(item), false)) }, item)
        }
        val result = CaptureCanonicalCatalogEvidence(registry(sources)) { 7 }
            .executeWithEditorialCredits(listOf("Work"), setOf("mal", "shikimori", "mangaupdates"))
        result.presentations.size shouldBe 3
        result.presentations.forEach { presentation ->
            val owner = presentation.record.provider
            val roles = if (owner == "mangaupdates") EditorialCreditRole.AUTHOR else EditorialCreditRole.SCRIPT
            presentation.claims.map { it.role } shouldBe listOf(roles, EditorialCreditRole.UNSPECIFIED)
            presentation.claims.map { it.person } shouldBe listOf(
                EvidenceRef(owner, EvidenceEntity.PERSON, "7"),
                EvidenceRef(owner, EvidenceEntity.PERSON, "8"),
            )
            ProjectEditorialCredits().execute(presentation).compositeEligible shouldBe false
        }
        result.capture.replay.people shouldBe emptyList()
        result.capture.resolve(EvidenceRef("mal", EvidenceEntity.WORK, "1")).corroborated shouldBe emptySet()
    }

    private fun row(provider: String, id: String) = CatalogItem(
        provider,
        id,
        "Work",
        format = CatalogItemFormat.MANGA,
        authors = listOf("Writer"),
    )

    private fun provider(
        id: String,
        lookup: (CatalogQuery) -> Result<CatalogPage>,
        detail: CatalogItem?,
    ) = object : SearchProvider, MetadataProvider {
        override val integrationId = IntegrationId(id)
        override suspend fun search(query: CatalogQuery) = lookup(query)
        override suspend fun getDetails(externalId: String) = detail?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException())
    }

    private fun registry(providers: List<SearchProvider>) = object : IntegrationRegistry {
        override fun searchProviders() = providers
        override fun metadataProviders() = providers.filterIsInstance<MetadataProvider>()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private companion object {
        val callsExpected = setOf("mal", "kitsu", "shikimori", "mangaupdates")
    }
}
