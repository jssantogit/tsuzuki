package tachiyomi.domain.tsuzuki.catalog.interactor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.cache.BaseCatalogSearchCache
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicates
import tachiyomi.domain.tsuzuki.catalog.model.sparseManhuaNativeSearchHint
import tachiyomi.domain.tsuzuki.catalog.model.verifiesNativeCatalogDetail
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticCreatorAliasQueryOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence

class SearchIntegrationsTest {

    @Test
    fun `unrelated title groups do not acquire unpublished mapping namespaces`() = runTest {
        val kitsu = CatalogItem(
            "kitsu",
            "k1",
            "First Work",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("anilist" to "a1"),
            authors = listOf("Creator A"),
            startDate = "2020",
            chapterCount = 10,
        )
        val hikka = kitsu.copy(
            provider = "hikka",
            providerId = "h1",
            title = "Second Story",
            externalIds = emptyMap(),
            authors = listOf("Creator B"),
        )
        val calls = mutableListOf<Pair<String, String>>()
        val providers = listOf(kitsu, hikka).map { item ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(item.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    calls += item.provider to externalId
                    return Result.success(item)
                }
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = providers))
        search.fetchSearchDuplicateEvidence(listOf(kitsu, hikka)).details.isEmpty() shouldBe true
        calls.isEmpty() shouldBe true
    }

    @Test
    fun `contradictory known origins do not spend the mapping-only native detail budget`() = runTest {
        val mal = CatalogItem(
            "mal",
            "m1",
            "Work",
            format = CatalogItemFormat.MANGA,
            country = "JP",
            authors = listOf("Creator"),
            startDate = "2020",
            chapterCount = 10,
        )
        val anilist = mal.copy(provider = "anilist", providerId = "a1", country = "KR")
        var calls = 0
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls++
                return Result.success(anilist.copy(country = "Japan", externalIds = mapOf("mal" to "m1")))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(provider)))

        search.fetchSearchDuplicateEvidence(listOf(mal, anilist)).details shouldBe emptyMap()
        calls shouldBe 0
        search.fetchSearchDuplicateEvidence(listOf(mal, anilist.copy(country = "Japan"))).details.keys shouldBe
            setOf("anilist" to "a1")
        calls shouldBe 1
    }

    @Test
    fun `zero extents and blank credits trigger native acquisition in unresolved title groups`() = runTest {
        val sparse = CatalogItem(
            "bangumi", "b1", "Example Work", format = CatalogItemFormat.MANGA,
            authors = listOf(" "), artists = listOf(""), startDate = "2020",
            chapterCount = 0, volumeCount = 0,
        )
        val peer = sparse.copy(
            provider = "mangaupdates",
            providerId = "u1",
            authors = listOf("Creator"),
            artists = emptyList(),
            chapterCount = 10,
            volumeCount = 2,
        )
        val calls = mutableListOf<String>()
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId(sparse.provider)
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(sparse.copy(authors = peer.authors, chapterCount = 10, volumeCount = 2))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(provider)))
        val evidence = search.fetchSearchDuplicateEvidence(listOf(sparse, peer))
        calls shouldBe listOf("b1")
        evidence.details.keys shouldBe setOf("bangumi" to "b1")
    }

    @Test
    fun `revoked native details never reach duplicate evidence callbacks`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2020",
            chapterCount = 10,
        )
        val anilist = mal.copy(provider = "anilist", providerId = "99")
        var enabled = true
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("anilist")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                started.complete(Unit)
                release.await()
                return Result.success(anilist.copy(externalIds = mapOf("mal" to "42")))
            }
        }
        val mutableRegistry = object : IntegrationRegistry by registry(metadataProviders = listOf(provider)) {
            override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
            override fun metadataProviders(): List<MetadataProvider> = if (enabled) listOf(provider) else emptyList()
        }
        val search = SearchIntegrations(mutableRegistry)
        val partials = mutableListOf<SearchDuplicateEvidence>()
        val operation = async {
            search.fetchSearchDuplicateEvidence(listOf(mal, anilist), onDetailsReady = { partials += it })
        }
        started.await()
        enabled = false
        release.complete(Unit)

        shouldThrow<CancellationException> { operation.await() }
        partials shouldBe emptyList()
        search.fetchSearchDuplicateEvidence(listOf(mal, anilist)) shouldBe SearchDuplicateEvidence(
            configurationFingerprint = "revoked",
        )
    }

    @Test
    fun `ambiguous metadata provider registration cannot supply native details or creator aliases`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2020",
            chapterCount = 10,
        )
        val anilist = mal.copy(provider = "anilist", providerId = "99", authors = listOf("Other Creator"))
        val detail = anilist.copy(externalIds = mapOf("mal" to "42"))
        var detailCalls = 0
        var aliasCalls = 0
        fun provider() = object : CreatorAliasProvider {
            override val integrationId = IntegrationId("anilist")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                detailCalls++
                return Result.success(detail)
            }

            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                aliasCalls++
                return Result.success(emptyList())
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(provider(), provider())))
        val rows = listOf(mal, anilist)

        search.fetchSearchDuplicateEvidence(rows).details shouldBe emptyMap()
        search.fetchVerifiedCreatorAliases(rows, mapOf(("anilist" to "99") to detail)) shouldBe emptyMap()
        detailCalls shouldBe 0
        aliasCalls shouldBe 0
    }

    @Test
    fun `native bibliography enrichment retains materializable aliases and extent without crosswalks`() {
        val search = SearchIntegrations(registry())
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Example Work",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("kitsu" to "k1"),
        )
        val detail = item.copy(
            titles = mapOf("en" to "Example Work", "ja" to "Native title"),
            authors = listOf("Creator"),
            chapterCount = 120,
            volumeCount = 10,
            startDate = "2020-01-02",
            externalIds = mapOf("mal" to "m1"),
        )
        val key = item.provider to item.providerId
        val enriched = search.enrichSearchNativeBibliography(item, mapOf(key to detail))
        enriched.titles shouldBe detail.titles
        enriched.chapterCount shouldBe 120
        enriched.volumeCount shouldBe 10
        enriched.authors shouldBe detail.authors
        enriched.startDate shouldBe detail.startDate
        enriched.externalIds shouldBe item.externalIds

        listOf(
            detail.copy(providerId = "k2"),
            detail.copy(title = "Other Work", titles = emptyMap()),
            detail.copy(format = CatalogItemFormat.NOVEL),
            detail.copy(hasIdentityConflict = true),
        ).forEach { rejected ->
            search.enrichSearchNativeBibliography(item, mapOf(key to rejected)) shouldBe item
        }
        search.enrichSearchNativeBibliography(item, emptyMap()) shouldBe item
    }

    @Test
    fun `complete quarantined groups acquire even rich native rows before individual sparse candidates`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2024",
            chapterCount = 10,
        )
        val peer = mal.copy(provider = "shikimori", providerId = "99", externalIds = mapOf("mal" to "42"))
        val native = listOf(mal, peer)
        val calls = mutableListOf<Pair<String, String>>()
        val providers = native.map { item ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(item.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    calls += item.provider to externalId
                    return Result.success(item)
                }
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = providers))
        val rows = native.map {
            it.copy(hasIdentityConflict = true, externalIds = mapOf(it.provider to it.providerId))
        }
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls.toSet() shouldBe setOf("mal" to "42", "shikimori" to "99")
        search.consolidateEnrichedResults(rows, evidence.details).single().let {
            it.hasIdentityConflict shouldBe false
            it.externalIds shouldBe mapOf("mal" to "42", "shikimori" to "99")
        }
    }

    @Test
    fun `independent native component recovers while a distinct unavailable record stays separate`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator A"),
            startDate = "2024",
            chapterCount = 10,
        )
        val peer = mal.copy(provider = "shikimori", providerId = "99", externalIds = mapOf("mal" to "42"))
        val outside = mal.copy(provider = "kitsu", providerId = "77", authors = listOf("Creator B"))
        val calls = mutableListOf<Pair<String, String>>()
        val providers = listOf(mal, peer).map { item ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(item.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    calls += item.provider to externalId
                    return Result.success(item)
                }
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = providers))
        val quarantined = listOf(mal, peer).map {
            it.copy(hasIdentityConflict = true, externalIds = mapOf(it.provider to it.providerId))
        }
        val rows = quarantined + outside
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls.toSet() shouldBe setOf("mal" to "42", "shikimori" to "99")
        val recovered = search.consolidateEnrichedResults(rows, evidence.details)
        recovered.size shouldBe 2
        recovered.first().hasIdentityConflict shouldBe false
        recovered.first().externalIds shouldBe mapOf("mal" to "42", "shikimori" to "99")
        recovered.last().providerId shouldBe "77"
        recovered.last().authors shouldBe listOf("Creator B")
        recovered.last().externalIds.keys shouldBe setOf("kitsu")

        // Native details for the component do not resolve an indistinguishable
        // third row, nor can they discard a competing published claim.
        for (unresolved in listOf(
            outside.copy(authors = emptyList()),
            outside.copy(authors = mal.authors),
            outside.copy(externalIds = mapOf("mal" to "42")),
        )) {
            val result = search.consolidateEnrichedResults(quarantined + unresolved, evidence.details)
            result.size shouldBe 3
            result.filter { it.provider in setOf("mal", "shikimori") }
                .all(CatalogItem::hasIdentityConflict) shouldBe true
        }

        val contradictory = outside.copy(providerId = "wrong-native-record")
        search.consolidateEnrichedResults(rows, evidence.details + (("kitsu" to "77") to contradictory))
            .size shouldBe 3
    }

    @Test
    fun `verified quarantine detail is not reported as rejected solely because of the old conflict flag`() {
        val native = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator A"),
            startDate = "2024",
        )
        val quarantined = native.copy(hasIdentityConflict = true, identityConflict = true)
        verifiesNativeCatalogDetail(quarantined, native) shouldBe true
        verifiesNativeCatalogDetail(quarantined, native.copy(providerId = "43")) shouldBe false
        verifiesNativeCatalogDetail(quarantined, native.copy(authors = listOf("Creator B"))) shouldBe false
        verifiesNativeCatalogDetail(quarantined, native.copy(hasIdentityConflict = true)) shouldBe false
        quarantined.hasIdentityConflict shouldBe true
    }

    @Test
    fun `quarantine recovery follows retained claims across translated titles and unknown formats`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "A Japanese Title",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator A"),
            startDate = "2024",
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "77",
            title = "Different English Name",
            externalIds = mapOf("mal" to "42"),
        )
        val calls = mutableListOf<Pair<String, String>>()
        val providers = listOf(mal, kitsu).map { item ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(item.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    calls += item.provider to externalId
                    return Result.success(item)
                }
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = providers))
        val retained = listOf(CatalogIdentityEvidence("kitsu", "77", "mal", "42"))
        val rows = listOf(mal, kitsu.copy(format = CatalogItemFormat.UNKNOWN)).map {
            it.copy(
                hasIdentityConflict = true,
                identityConflict = true,
                externalIds = mapOf(it.provider to it.providerId),
                identityEvidence = retained,
            )
        }
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls.toSet() shouldBe setOf("mal" to "42", "kitsu" to "77")
        val recovered = search.consolidateEnrichedResults(rows, evidence.details).single()
        recovered.hasIdentityConflict shouldBe false
        recovered.externalIds shouldBe mapOf("mal" to "42", "kitsu" to "77")
        recovered.format shouldBe CatalogItemFormat.MANGA

        // Historical claims are not enough when the fresh detail disagrees.
        val conflicting = kitsu.copy(externalIds = mapOf("mal" to "43"))
        val rejected = search.consolidateEnrichedResults(rows, evidence.details + (("kitsu" to "77") to conflicting))
        rejected.size shouldBe 2
        rejected.all(CatalogItem::hasIdentityConflict) shouldBe true
        search.consolidateEnrichedResults(rows, evidence.details - ("kitsu" to "77"))
            .size shouldBe 2
    }

    @Test
    fun `rich AniList row acquires a missing published MAL mapping from exact native detail`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2024",
            chapterCount = 10,
        )
        val anilist = mal.copy(provider = "anilist", providerId = "99")
        val calls = mutableListOf<String>()
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("anilist")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(anilist.copy(externalIds = mapOf("mal" to "42")))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(provider)))
        val rows = listOf(mal, anilist)
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls shouldBe listOf("99")
        search.consolidateEnrichedResults(rows, evidence.details).single().let {
            it.hasIdentityConflict shouldBe false
            it.externalIds shouldBe mapOf("mal" to "42", "anilist" to "99")
        }
    }

    @Test
    fun `metadata rich Shikimori peers still acquire explicit MAL mappings within the detail budget`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2024",
            chapterCount = 10,
        )
        val shikimori = mal.copy(provider = "shikimori", providerId = "99")
        val calls = mutableListOf<String>()
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("shikimori")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(shikimori.copy(externalIds = mapOf("mal" to "42")))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        val rows = listOf(mal, shikimori)
        collapseCorroboratedSearchDuplicates(rows).size shouldBe 1
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls shouldBe listOf("99")
        val merged = search.consolidateEnrichedResults(rows, evidence.details).single()
        merged.externalIds shouldBe mapOf("mal" to "42", "shikimori" to "99")

        calls.clear()
        search.fetchSearchDuplicateEvidence(listOf(shikimori))
        calls shouldBe emptyList()
        search.fetchSearchDuplicateEvidence(listOf(mal, shikimori.copy(externalIds = mapOf("mal" to "42"))))
        calls shouldBe emptyList()
    }

    @Test
    fun `rich Hikka and Kitsu rows can publish a shared MAL mapping without a MAL search row`() = runTest {
        val mal = CatalogItem(
            "mal",
            "75243",
            "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val nativeRows = listOf(
            mal.copy(provider = "hikka", providerId = "royal-tutor"),
            mal.copy(provider = "kitsu", providerId = "27639"),
        )
        val calls = mutableListOf<String>()
        val metadata = nativeRows.map { native ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(native.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    calls += externalId
                    return Result.success(native.copy(externalIds = mapOf("mal" to mal.providerId)))
                }
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = metadata))
        val rows = listOf(mal) + nativeRows
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls.toSet() shouldBe setOf("royal-tutor", "27639")
        val merged = search.consolidateEnrichedResults(rows, evidence.details).single()
        merged.externalIds shouldBe mapOf("mal" to "75243", "hikka" to "royal-tutor", "kitsu" to "27639")

        calls.clear()
        val unanchoredEvidence = search.fetchSearchDuplicateEvidence(nativeRows)
        calls.toSet() shouldBe setOf("royal-tutor", "27639")
        val unanchoredMerged = search.consolidateEnrichedResults(nativeRows, unanchoredEvidence.details).single()
        unanchoredMerged.externalIds shouldBe
            mapOf("mal" to "75243", "hikka" to "royal-tutor", "kitsu" to "27639")

        calls.clear()
        search.fetchSearchDuplicateEvidence(
            rows.map { row ->
                if (row.provider == "mal") row else row.copy(externalIds = mapOf("mal" to mal.providerId))
            },
        )
        calls shouldBe emptyList()
    }

    @Test
    fun `shared crosswalk without a native anchor is quarantined when creator roles conflict`() = runTest {
        val hikka = CatalogItem(
            provider = "hikka",
            providerId = "royal-tutor",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "27639",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Different Creator"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val metadata = listOf(hikka, kitsu).map { native ->
            object : MetadataProvider {
                override val integrationId = IntegrationId(native.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                    Result.success(native.copy(externalIds = mapOf("mal" to "75243")))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = metadata))
        val rows = listOf(hikka, kitsu)
        val evidence = search.fetchSearchDuplicateEvidence(rows)

        val result = search.consolidateEnrichedResults(rows, evidence.details)
        result.map { it.provider to it.providerId }.toSet() shouldBe
            setOf("hikka" to "royal-tutor", "kitsu" to "27639")
        result.all { it.hasIdentityConflict } shouldBe true
        result.none { "mal" in it.externalIds } shouldBe true
    }

    @Test
    fun `Kitsu details can bridge MangaUpdates without a MAL anchor`() = runTest {
        val mangaUpdates = CatalogItem(
            provider = "mangaupdates",
            providerId = "12345",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "27639",
            title = "Koshaku no Kyoju",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val calls = mutableListOf<String>()
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(kitsu.copy(externalIds = mapOf("mangaupdates" to mangaUpdates.providerId)))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        val rows = listOf(mangaUpdates, kitsu)

        collapseCorroboratedSearchDuplicates(rows).size shouldBe 2
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls shouldBe listOf("27639")

        val merged = search.consolidateEnrichedResults(rows, evidence.details).single()
        merged.externalIds shouldBe mapOf("mangaupdates" to "12345", "kitsu" to "27639")
    }

    @Test
    fun `translated provider titles still acquire published MAL mappings from native details`() = runTest {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "75243",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val hikka = CatalogItem(
            provider = "hikka",
            providerId = "royal-tutor",
            title = "Koshaku no Kyoju",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val calls = mutableListOf<String>()
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("hikka")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(hikka.copy(externalIds = mapOf("mal" to mal.providerId)))
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        val rows = listOf(mal, hikka)

        collapseCorroboratedSearchDuplicates(rows).size shouldBe 2
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        calls shouldBe listOf("royal-tutor")

        val merged = search.consolidateEnrichedResults(rows, evidence.details).single()
        merged.externalIds shouldBe mapOf("mal" to "75243", "hikka" to "royal-tutor")
    }

    @Test
    fun `unknown search format can acquire a crosswalk after native details verify its format`() = runTest {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "75243",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val hikka = CatalogItem(
            provider = "hikka",
            providerId = "royal-tutor",
            title = "Koshaku no Kyoju",
            format = CatalogItemFormat.UNKNOWN,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("hikka")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                Result.success(
                    hikka.copy(
                        format = CatalogItemFormat.MANGA,
                        externalIds = mapOf("mal" to mal.providerId),
                    ),
                )
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        val rows = listOf(mal, hikka)

        collapseCorroboratedSearchDuplicates(rows).size shouldBe 2
        val evidence = search.fetchSearchDuplicateEvidence(rows)
        val merged = search.consolidateEnrichedResults(rows, evidence.details).single()

        merged.format shouldBe CatalogItemFormat.MANGA
        merged.externalIds shouldBe mapOf("mal" to "75243", "hikka" to "royal-tutor")
    }

    @Test
    fun `published MAL mappings do not override conflicting creator roles across translated titles`() = runTest {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "75243",
            title = "The Royal Tutor",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Higasa Akai"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val hikka = CatalogItem(
            provider = "hikka",
            providerId = "royal-tutor",
            title = "Koshaku no Kyoju",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Different Creator"),
            startDate = "2013-11-18",
            chapterCount = 103,
        )
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("hikka")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                Result.success(hikka.copy(externalIds = mapOf("mal" to mal.providerId)))
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        val rows = listOf(mal, hikka)
        val evidence = search.fetchSearchDuplicateEvidence(rows)

        val result = search.consolidateEnrichedResults(rows, evidence.details)
        result.map { it.provider to it.providerId }.toSet() shouldBe
            setOf("mal" to "75243", "hikka" to "royal-tutor")
        result.single { it.provider == "hikka" }.let {
            it.hasIdentityConflict shouldBe true
            it.externalIds shouldBe mapOf("hikka" to "royal-tutor")
        }
        result.single { it.provider == "mal" }.hasIdentityConflict shouldBe false
    }

    @Test
    fun `single sparse search row acquires native details when ratings need corroboration`() = runTest {
        val sparse = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Cheolsu",
            format = CatalogItemFormat.MANGA,
        )
        var detailCalls = 0
        var foreignDetail = false
        val nativeTitles = mutableMapOf(sparse.providerId to sparse.title)
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                detailCalls++
                return Result.success(
                    sparse.copy(
                        providerId = if (foreignDetail) "foreign-id" else externalId,
                        title = nativeTitles[externalId] ?: sparse.title,
                        authors = listOf("Fixture Author"),
                        startDate = "2024",
                    ),
                )
            }
        }
        val ratings = FakeRatingsProvider("mal", emptyMap())
        val recorder = RecordingStructuredDiagnosticRecorder()
        val search = SearchIntegrations(
            registry(metadataProviders = listOf(metadata), ratingProviders = listOf(ratings)),
            diagnosticRecorder = recorder,
        )
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )

        val evidence = search.fetchSearchDuplicateEvidence(listOf(sparse), trace = trace)

        detailCalls shouldBe 1
        evidence.details.keys shouldBe setOf(sparse.provider to sparse.providerId)
        val detailEvent = recorder.events.single { it.name == DiagnosticEventName.CATALOG_DETAIL_RESULT }
        detailEvent.outcome shouldBe DiagnosticOutcome.SUCCEEDED
        detailEvent.stage shouldBe DiagnosticStage.MATCH
        detailEvent.attributes["identity_verified"] shouldBe DiagnosticAttributeValue.Flag(true)
        detailEvent.attributes["creator_count"] shouldBe DiagnosticAttributeValue.Number(1)
        detailEvent.attributes["artist_count"] shouldBe DiagnosticAttributeValue.Number(0)
        detailEvent.attributes["catalog_item_ref"] shouldBe DiagnosticAttributeValue.Text("a".repeat(32))
        checkNotNull(StructuredDiagnosticSanitizer.sanitize(detailEvent)).name shouldBe
            DiagnosticEventName.CATALOG_DETAIL_RESULT

        foreignDetail = true
        search.fetchSearchDuplicateEvidence(listOf(sparse), trace = trace)
        recorder.events.filter { it.name == DiagnosticEventName.CATALOG_DETAIL_RESULT }
            .map { it.outcome } shouldBe listOf(DiagnosticOutcome.SUCCEEDED, DiagnosticOutcome.REJECTED)

        foreignDetail = false
        nativeTitles[sparse.providerId] = "Unrelated work"
        search.fetchSearchDuplicateEvidence(listOf(sparse), trace = trace)
        val rejectedDetail = recorder.events.last { it.name == DiagnosticEventName.CATALOG_DETAIL_RESULT }
        rejectedDetail.outcome shouldBe DiagnosticOutcome.REJECTED
        rejectedDetail.attributes["identity_verified"] shouldBe DiagnosticAttributeValue.Flag(false)
        nativeTitles[sparse.providerId] = sparse.title

        detailCalls = 0
        val sparseRows = listOf("Steel Garden", "Blue Summer", "Moonlit Road", "Winter Orchard", "Amber Rain")
            .mapIndexed { index, title ->
                sparse.copy(providerId = "fixture-k-$index", title = title, startDate = "2024")
            }
        sparseRows.forEach { nativeTitles[it.providerId] = it.title }
        search.fetchSearchDuplicateEvidence(sparseRows)
        detailCalls shouldBe 2

        detailCalls = 0
        val withoutRatings = SearchIntegrations(registry(metadataProviders = listOf(metadata)))
        withoutRatings.fetchSearchDuplicateEvidence(listOf(sparse))
        detailCalls shouldBe 0
    }

    @Test
    fun `rating metadata merges only verified native creator facts without crosswalks`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Cheolsu",
            format = CatalogItemFormat.MANGA,
        )
        val detail = item.copy(
            authors = listOf("Fixture Author"),
            artists = listOf("Fixture Artist"),
            startDate = "2024-04-01",
            externalIds = mapOf("mal" to "fixture-mal"),
        )
        val search = SearchIntegrations(registry())
        val enriched = search.enrichSearchRatingMetadata(
            listOf(item),
            mapOf((item.provider to item.providerId) to detail),
        ).single()
        enriched.authors shouldBe listOf("Fixture Author")
        enriched.artists shouldBe listOf("Fixture Artist")
        enriched.startDate shouldBe "2024-04-01"
        enriched.externalIds shouldBe emptyMap()

        val unknownFormatItem = item.copy(format = CatalogItemFormat.UNKNOWN)
        val enrichedUnknownFormat = search.enrichSearchRatingMetadata(
            listOf(unknownFormatItem),
            mapOf((item.provider to item.providerId) to detail),
        ).single()
        enrichedUnknownFormat.authors shouldBe listOf("Fixture Author")
        enrichedUnknownFormat.format shouldBe CatalogItemFormat.UNKNOWN

        val foreign = detail.copy(providerId = "other")
        search.enrichSearchRatingMetadata(
            listOf(item),
            mapOf((item.provider to item.providerId) to foreign),
        ).single() shouldBe item

        val unrelated = detail.copy(title = "Different work")
        search.enrichSearchRatingMetadata(
            listOf(item),
            mapOf((item.provider to item.providerId) to unrelated),
        ).single() shouldBe item
    }

    @Test
    fun `equal titles from unrelated providers remain distinct candidates`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(page(CatalogItem("kitsu", "1", "Same"))),
                ),
                FakeSearchProvider(
                    id = "mal",
                    result = Result.success(page(CatalogItem("mal", "2", "Same"))),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "Same"))

        results.map { it.provider to it.providerId } shouldContainExactly listOf(
            "kitsu" to "1",
            "mal" to "2",
        )
    }

    @Test
    fun `verified cross-provider mapping collapses one work and preserves both ratings`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(
                        page(
                            CatalogItem(
                                provider = "kitsu",
                                providerId = "one-piece",
                                title = "One Piece",
                                score = CatalogScore(
                                    provider = "kitsu",
                                    value = 85.08,
                                    maxValue = 100.0,
                                ),
                                externalIds = mapOf("mal" to "13"),
                            ),
                        ),
                    ),
                ),
                FakeSearchProvider(
                    id = "mal",
                    result = Result.success(
                        page(
                            CatalogItem(
                                provider = "mal",
                                providerId = "13",
                                title = "One Piece",
                                score = CatalogScore(
                                    provider = "mal",
                                    value = 9.21,
                                    maxValue = 10.0,
                                ),
                            ),
                        ),
                    ),
                ),
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    FakeRatingsProvider("mal", emptyMap()),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "One Piece"))

        results.size shouldBe 1
        results.single().scores.map(CatalogScore::provider) shouldContainExactly listOf("mal", "kitsu")
        results.single().scores.map(CatalogScore::value) shouldContainExactly listOf(9.21, 85.08)
    }

    @Test
    fun `local rating lookup keeps provider candidates and their native identity separate`() = runTest {
        val target = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            authors = listOf("Fixture Author"),
            startDate = "2024",
            externalIds = mapOf("mal" to "13"),
        )
        val matching = target.copy(
            provider = "mal",
            providerId = "13",
            externalIds = emptyMap(),
            score = CatalogScore("mal", 8.5, 10.0),
        )
        val unrelated = matching.copy(provider = "shikimori", score = CatalogScore("shikimori", 9.9, 10.0))
        val search = SearchIntegrations(registry(ratingProviders = listOf(FakeRatingsProvider("mal", emptyMap()))))

        val results = search.enrichRatings(listOf(unrelated, target, matching))

        results[1].scores.single().provider shouldBe "mal"
        results[1].scores.single().value shouldBe 8.5
        results[1].scores.single().identityEvidence shouldBe RatingIdentityEvidence.VERIFIED
        results[1].externalIds["mal"] shouldBe "13"
    }

    @Test
    fun `selective rating refresh retains local peers and ambiguity without enriching them`() = runTest {
        val target = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            authors = listOf("Fixture Author"),
        )
        val peer = target.copy(
            provider = "mal",
            providerId = "13",
            score = CatalogScore("mal", 8.5, 10.0),
        )
        val search = SearchIntegrations(registry(ratingProviders = listOf(FakeRatingsProvider("mal", emptyMap()))))
        val emittedIndices = mutableListOf<Int>()
        val matched = search.enrichRatingsProgressively(listOf(target), listOf(peer)) { index, _ ->
            emittedIndices += index
        }.single()

        matched.scores.single().value shouldBe 8.5
        matched.scores.single().identityEvidence shouldBe RatingIdentityEvidence.CORROBORATED_RATING_ONLY
        matched.externalIds["mal"] shouldBe null
        emittedIndices.distinct() shouldBe listOf(0)

        val ambiguous = search.enrichRatingsProgressively(
            items = listOf(target),
            additionalCandidates = listOf(peer, peer.copy(providerId = "14", score = null)),
        ) { _, _ -> }.single()
        ambiguous.scores shouldBe emptyList()
        ambiguous.externalIds["mal"] shouldBe null
    }

    @Test
    fun `catalog work is enriched with enabled provider ratings even without another catalog row`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(
                        page(
                            CatalogItem(
                                provider = "kitsu",
                                providerId = "one-piece",
                                title = "One Piece",
                                score = CatalogScore(
                                    provider = "kitsu",
                                    value = 85.08,
                                    maxValue = 100.0,
                                ),
                                externalIds = mapOf("mal" to "13"),
                            ),
                        ),
                    ),
                ),
                ratingProviders = listOf(
                    FakeRatingsProvider(
                        id = "kitsu",
                        ratingsByExternalId = emptyMap(),
                    ),
                    FakeRatingsProvider(
                        id = "mal",
                        ratingsByExternalId = mapOf(
                            "13" to ExternalRating(
                                providerId = "mal",
                                label = "MAL",
                                value = 9.21,
                                scaleMax = 10.0,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "One Piece"))

        results.size shouldBe 1
        results.single().scores.map(CatalogScore::provider) shouldContainExactly listOf("mal", "kitsu")
        results.single().scores.map(CatalogScore::value) shouldContainExactly listOf(9.21, 85.08)
    }

    @Test
    fun `four enabled rating providers are preserved in stable order`() = runTest {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Four Scores",
            score = CatalogScore("kitsu", 80.0, 100.0),
            externalIds = mapOf(
                "mal" to "m1",
                "mangaupdates" to "mu1",
                "bangumi" to "b1",
            ),
        )
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("kitsu", Result.success(page(item))),
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    FakeRatingsProvider(
                        "mal",
                        mapOf("m1" to ExternalRating("mal", "MAL", 8.0, 10.0)),
                    ),
                    FakeRatingsProvider(
                        "mangaupdates",
                        mapOf("mu1" to ExternalRating("mangaupdates", "MangaUpdates", 8.4, 10.0)),
                    ),
                    FakeRatingsProvider(
                        "bangumi",
                        mapOf("b1" to ExternalRating("bangumi", "Bangumi", 7.9, 10.0)),
                    ),
                ),
            ),
        )

        val result = search.execute(CatalogQuery(query = "Four Scores")).single()

        result.scores.map(CatalogScore::provider) shouldContainExactly listOf(
            "mal",
            "kitsu",
            "mangaupdates",
            "bangumi",
        )
        result.tsuzukiRating?.sourceCount shouldBe 4
        result.tsuzukiRating?.value shouldBe 8.075
    }

    @Test
    fun `ephemeral rating match enriches score without becoming canonical identity`() = runTest {
        val ratingProvider = object : RatingsProvider {
            override val integrationId = IntegrationId("mangaupdates")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                Result.success(
                    CatalogRatingMatch(
                        externalId = "42",
                        rating = ExternalRating(
                            providerId = "mangaupdates",
                            label = "MangaUpdates",
                            value = 9.1,
                            scaleMax = 10.0,
                        ),
                        verifiedIdentity = false,
                    ),
                )
        }
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(
                        page(
                            CatalogItem(
                                provider = "kitsu",
                                providerId = "k1",
                                title = "Work",
                                score = CatalogScore("kitsu", 81.0, 100.0),
                            ),
                        ),
                    ),
                ),
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    ratingProvider,
                ),
            ),
        )

        val result = search.execute(CatalogQuery(query = "Work")).single()

        result.scores.map(CatalogScore::provider) shouldContainExactly listOf("kitsu", "mangaupdates")
        result.scores.last().identityEvidence shouldBe RatingIdentityEvidence.CORROBORATED_RATING_ONLY
        result.scores.last().ratingExternalId shouldBe "42"
        result.tsuzukiRating?.sourceCount shouldBe 2
        result.tsuzukiRating?.verifiedSourceCount shouldBe 1
        result.tsuzukiRating?.corroboratedSourceCount shouldBe 1
        result.externalIds["mangaupdates"] shouldBe null
    }

    @Test
    fun `disabling Tsuzuki ratings hides only the aggregate`() = runTest {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Work",
            score = CatalogScore("kitsu", 80.0, 100.0),
            externalIds = mapOf("mal" to "m1"),
        )
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("kitsu", Result.success(page(item))),
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    FakeRatingsProvider(
                        "mal",
                        mapOf("m1" to ExternalRating("mal", "MAL", 8.4, 10.0)),
                    ),
                ),
                tsuzukiRatingsEnabled = false,
            ),
        )

        val result = search.execute(CatalogQuery(query = "Work")).single()

        result.scores.map(CatalogScore::provider) shouldContainExactly listOf("mal", "kitsu")
        result.tsuzukiRating shouldBe null
    }

    @Test
    fun `rating enrichment reuses cached provider result across repeated pages`() = runTest {
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            var ratingCalls = 0

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                ratingCalls++
                return Result.success(
                    CatalogRatingMatch(
                        externalId = "m1",
                        rating = ExternalRating(
                            providerId = "mal",
                            label = "MAL",
                            value = 8.4,
                            scaleMax = 10.0,
                        ),
                    ),
                )
            }
        }
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Work",
            externalIds = mapOf("mal" to "m1"),
        )
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("kitsu", Result.success(page(item))),
                ratingProviders = listOf(provider),
            ),
        )

        search.enrichRatings(listOf(item)).single().scores.single().value shouldBe 8.4
        search.enrichRatings(listOf(item)).single().scores.single().value shouldBe 8.4

        provider.ratingCalls shouldBe 1
    }

    @Test
    fun `repeated base search reuses the completed provider result`() = runTest {
        var calls = 0
        val provider = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                calls++
                return Result.success(page(CatalogItem("kitsu", "1", "Work")))
            }
        }
        val search = SearchIntegrations(registry(provider))
        val query = CatalogQuery(query = "Work")

        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("1")
        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("1")

        calls shouldBe 1
    }

    @Test
    fun `concurrent identical base searches share one provider request`() = runTest {
        var calls = 0
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val provider = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                calls++
                entered.complete(Unit)
                release.await()
                return Result.success(page(CatalogItem("kitsu", "1", "Work")))
            }
        }
        val search = SearchIntegrations(registry(provider))
        val query = CatalogQuery(query = "Work")

        val first = async { search.executeBase(query) }
        entered.await()
        val second = async { search.executeBase(query) }
        runCurrent()

        calls shouldBe 1

        release.complete(Unit)
        first.await().map(CatalogItem::providerId) shouldContainExactly listOf("1")
        second.await().map(CatalogItem::providerId) shouldContainExactly listOf("1")
        calls shouldBe 1
    }

    @Test
    fun `partial base search failure is not cached as a complete query result`() = runTest {
        var healthyCalls = 0
        var flakyCalls = 0
        val healthy = object : SearchProvider {
            override val integrationId = IntegrationId("healthy")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                healthyCalls++
                return Result.success(page(CatalogItem("healthy", "1", "Healthy")))
            }
        }
        val flaky = object : SearchProvider {
            override val integrationId = IntegrationId("flaky")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                flakyCalls++
                return if (flakyCalls == 1) {
                    Result.failure(IllegalStateException("temporary"))
                } else {
                    Result.success(page(CatalogItem("flaky", "2", "Recovered")))
                }
            }
        }
        val search = SearchIntegrations(registry(healthy, flaky))
        val query = CatalogQuery(query = "Work")

        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("1")
        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("1", "2")

        healthyCalls shouldBe 2
        flakyCalls shouldBe 2
    }

    @Test
    fun `thrown provider failure preserves progressive native results and permits a fresh retry`() = runTest {
        val healthy = CatalogItem("mal", "10", "Work")
        val recovered = CatalogItem("anilist", "20", "Work")
        var calls = 0
        val flaky = object : SearchProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                calls++
                if (calls == 1) throw IllegalStateException("temporary provider failure")
                return Result.success(page(recovered))
            }
        }
        val search = SearchIntegrations(
            registry(FakeSearchProvider("mal", Result.success(page(healthy))), flaky),
            baseSearchCache = BaseCatalogSearchCache(scope = this),
        )
        val query = CatalogQuery(query = "Work")
        val published = mutableListOf<List<CatalogItem>>()

        search.executeBaseProgressivelyWithNativeRows(query) { published += it } shouldBe listOf(healthy)
        published.last().map(CatalogItem::providerId) shouldContainExactly listOf("10")
        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("10", "20")
        search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("10", "20")
        calls shouldBe 2
    }

    @Test
    fun `configuration change cancels stale base search and rejects late rows`() = runTest {
        for (progressive in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val healthy = CatalogItem("mal", "10", "Work")
            val late = CatalogItem("anilist", "20", "Work")
            var enabled = true
            var calls = 0
            val native = FakeSearchProvider("mal", Result.success(page(healthy)))
            val pending = object : SearchProvider {
                override val integrationId = IntegrationId("anilist")

                override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                    calls++
                    started.complete(Unit)
                    release.await()
                    return Result.success(page(late))
                }
            }
            val mutableRegistry = object : IntegrationRegistry by registry(native, pending) {
                override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
                override fun searchProviders(): List<SearchProvider> =
                    if (enabled) listOf(native, pending) else listOf(native)
            }
            val search = SearchIntegrations(
                mutableRegistry,
                baseSearchCache = BaseCatalogSearchCache(scope = this),
            )
            val query = CatalogQuery(query = "Work")
            val published = mutableListOf<List<CatalogItem>>()
            val operation = async {
                if (progressive) {
                    search.executeBaseProgressivelyWithNativeRows(query) { published += it }
                } else {
                    search.executeBase(query)
                }
            }
            started.await()
            runCurrent()
            enabled = false
            release.complete(Unit)

            shouldThrow<CancellationException> { operation.await() }
            published.flatten().none { it.provider == "anilist" } shouldBe true
            search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("10")
            enabled = true
            search.executeBase(query).map(CatalogItem::providerId) shouldContainExactly listOf("10", "20")
            calls shouldBe 2
        }
    }

    @Test
    fun `same provider and title with distinct external identities remain distinct`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(
                        page(
                            CatalogItem("kitsu", "42", "Tokyo Ghoul"),
                            CatalogItem("kitsu", "43", "Tokyo Ghoul"),
                        ),
                    ),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "Tokyo Ghoul"))

        results.map { it.provider to it.providerId } shouldContainExactly listOf(
            "kitsu" to "42",
            "kitsu" to "43",
        )
    }

    @Test
    fun `duplicate rows with the same external identity collapse safely`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.success(
                        page(
                            CatalogItem("kitsu", "42", "Tokyo Ghoul"),
                            CatalogItem("kitsu", "42", "Tokyo Ghoul"),
                        ),
                    ),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "Tokyo Ghoul"))

        results.map { it.provider to it.providerId } shouldContainExactly listOf("kitsu" to "42")
    }

    @Test
    fun `one provider failure does not erase successful provider results`() = runTest {
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider(
                    id = "kitsu",
                    result = Result.failure(IllegalStateException("Kitsu unavailable")),
                ),
                FakeSearchProvider(
                    id = "mal",
                    result = Result.success(page(CatalogItem("mal", "10", "Monster"))),
                ),
            ),
        )

        val results = search.execute(CatalogQuery(query = "Monster"))

        results.map { it.providerId } shouldContainExactly listOf("10")
    }

    @Test
    fun `enabled providers are queried concurrently`() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val first = object : SearchProvider {
            override val integrationId = IntegrationId("first")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                firstStarted.complete(Unit)
                secondStarted.await()
                return Result.success(page(CatalogItem("first", "1", "One")))
            }
        }
        val second = object : SearchProvider {
            override val integrationId = IntegrationId("second")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                secondStarted.complete(Unit)
                firstStarted.await()
                return Result.success(page(CatalogItem("second", "2", "Two")))
            }
        }
        val search = SearchIntegrations(
            registry = registry(first, second),
            baseSearchCache = BaseCatalogSearchCache(scope = this),
        )

        val results = withTimeout(1_000) {
            search.execute(CatalogQuery(query = "query"))
        }

        results.size shouldBe 2
    }

    @Test
    fun `sparse manhua native alias retrieves independent candidates without inventing a crosswalk`() = runTest {
        val primary = CatalogItem(
            "kitsu",
            "54237",
            "The Last Human",
            titles = mapOf("zh_cn" to "末世凡人"),
            format = CatalogItemFormat.MANHUA,
            externalIds = mapOf("kitsu" to "54237"),
        )
        sparseManhuaNativeSearchHint(primary.title, listOf(primary)) shouldBe "末世凡人"
        sparseManhuaNativeSearchHint(primary.title, listOf(primary.copy(authors = listOf("Creator")))) shouldBe null
        sparseManhuaNativeSearchHint(
            primary.title,
            listOf(primary.copy(externalIds = mapOf("mal" to "123"))),
        ) shouldBe null
        sparseManhuaNativeSearchHint(
            primary.title,
            listOf(primary, primary.copy(providerId = "other")),
        ) shouldBe null
        val discovered = CatalogItem(
            "mal",
            "fixture-native",
            "末世凡人",
            titles = mapOf("en" to "The Last Human"),
            format = CatalogItemFormat.MANHUA,
        )
        val unrelated = discovered.copy(providerId = "other", titles = emptyMap())
        val requests = mutableListOf<String?>()
        val kitsu = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> = Result.success(page(primary))
        }
        val mal = object : SearchProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                requests += query.query
                return Result.success(
                    if (query.query == "末世凡人") {
                        CatalogPage(items = listOf(discovered, unrelated), hasNextPage = false)
                    } else {
                        CatalogPage(items = emptyList(), hasNextPage = false)
                    },
                )
            }
        }
        val search = SearchIntegrations(registry(kitsu, mal))
        val published = mutableListOf<List<CatalogItem>>()
        val query = CatalogQuery(query = primary.title, sort = CatalogSort.RELEVANCE)
        val results = search.executeBaseProgressivelyWithNativeRows(query) { published += it }

        requests shouldBe listOf(primary.title, "末世凡人")
        results shouldBe listOf(primary, discovered)
        published.last().size shouldBe 2
        published.last().first { it.provider == "kitsu" }.externalIds.keys shouldBe setOf("kitsu")
        published.last().first { it.provider == "mal" }.externalIds.keys.all { it == "mal" } shouldBe true
    }

    @Test
    fun `native details recover lower ranked summaries without resolving ambiguity`() = runTest {
        val primary = CatalogItem(
            "kitsu",
            "54237",
            "The Last Human",
            titles = mapOf("zh_cn" to "末世凡人"),
            format = CatalogItemFormat.MANHUA,
        )
        val summary = CatalogItem(
            "mangaupdates",
            "39390045680",
            "Mortals of the Doom",
            format = CatalogItemFormat.MANHUA,
        )
        val unrelated = summary.copy(providerId = "unrelated", title = "Unrelated popular result")
        val third = unrelated.copy(providerId = "third")
        val outOfBudget = unrelated.copy(providerId = "out-of-budget")
        var verified = true
        var secondVerified = false
        val requested = mutableListOf<String>()
        val details = object : MetadataProvider {
            override val integrationId = IntegrationId("mangaupdates")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                requested += externalId
                if (externalId == unrelated.providerId) {
                    return Result.success(
                        unrelated.copy(
                            titles = if (secondVerified) {
                                mapOf("native" to "末世凡人", "en" to "The Last Human")
                            } else {
                                emptyMap()
                            },
                            authors = listOf("Another Creator"),
                        ),
                    )
                }
                if (externalId == third.providerId) return Result.success(third)
                externalId shouldBe summary.providerId
                return Result.success(
                    summary.copy(
                        titles = if (verified) mapOf("native" to "末世凡人", "en" to "The Last Human") else emptyMap(),
                        authors = listOf("Fixture Creator"),
                    ),
                )
            }
        }
        val kitsu = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> = Result.success(page(primary))
        }
        val mu = object : SearchProvider {
            override val integrationId = IntegrationId("mangaupdates")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> = Result.success(
                if (query.query == "末世凡人") {
                    CatalogPage(listOf(unrelated, summary, third, outOfBudget), false)
                } else {
                    CatalogPage(emptyList(), false)
                },
            )
        }
        val search = SearchIntegrations(registry(kitsu, mu, metadataProviders = listOf(details)))
        val query = CatalogQuery(query = primary.title, sort = CatalogSort.RELEVANCE)
        val recovered = search.executeBaseProgressivelyWithNativeRows(query) {}
        requested.toSet() shouldBe setOf(unrelated.providerId, summary.providerId, third.providerId)
        recovered.map { it.provider } shouldBe listOf("kitsu", "mangaupdates")
        recovered.last().authors shouldBe listOf("Fixture Creator")
        recovered.last().externalIds.keys.any { it == "kitsu" } shouldBe false
        verified = false
        search.executeBaseProgressivelyWithNativeRows(query) {} shouldBe listOf(primary)
        verified = true
        secondVerified = true
        val ambiguous = search.executeBaseProgressivelyWithNativeRows(query) {}
        ambiguous.map { it.providerId }.toSet() shouldBe setOf(
            primary.providerId,
            summary.providerId,
            unrelated.providerId,
        )
        ambiguous.filter { it.provider == "mangaupdates" }.all { "kitsu" !in it.externalIds } shouldBe true
    }

    @Test
    fun `progressive base search keeps native rows while publishing merged cache projections`() = runTest {
        var kitsuCalls = 0
        var malCalls = 0
        val first = CatalogItem(
            "kitsu",
            "fixture-k",
            "Fixture",
            externalIds = mapOf("mal" to "101"),
        )
        val peer = CatalogItem("mal", "101", "Fixture")
        val kitsu = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                kitsuCalls++
                return Result.success(page(first))
            }
        }
        val mal = object : SearchProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                malCalls++
                return Result.success(page(peer))
            }
        }
        val search = SearchIntegrations(registry(kitsu, mal))
        val query = CatalogQuery(query = "Fixture")
        val published = mutableListOf<List<CatalogItem>>()

        val native = search.executeBaseProgressivelyWithNativeRows(query) { items ->
            published += items
        }

        native.map { it.provider to it.providerId } shouldContainExactly listOf(
            "kitsu" to "fixture-k",
            "mal" to "101",
        )
        published.last().size shouldBe 1
        published.last().single().externalIds shouldBe mapOf(
            "kitsu" to "fixture-k",
            "mal" to "101",
        )

        val cachedPublication = mutableListOf<List<CatalogItem>>()
        val cachedNative = search.executeBaseProgressivelyWithNativeRows(query) { items ->
            cachedPublication += items
        }
        cachedNative shouldBe native
        cachedPublication.single().map { it.provider to it.providerId } shouldBe
            published.last().map { it.provider to it.providerId }
        kitsuCalls shouldBe 1
        malCalls shouldBe 1
    }

    @Test
    fun `base search publishes a fast provider before a slow sibling finishes`() = runTest {
        val slowRelease = CompletableDeferred<Unit>()
        val fast = object : SearchProvider {
            override val integrationId = IntegrationId("fast")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
                Result.success(page(CatalogItem("fast", "1", "Fast")))
        }
        val slow = object : SearchProvider {
            override val integrationId = IntegrationId("slow")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                slowRelease.await()
                return Result.success(page(CatalogItem("slow", "2", "Slow")))
            }
        }
        val search = SearchIntegrations(registry(fast, slow))
        val published = mutableListOf<List<String>>()

        val operation = async {
            search.executeBaseProgressively(CatalogQuery(query = "work")) { items ->
                published += items.map(CatalogItem::providerId)
            }
        }
        runCurrent()

        published.last() shouldContainExactly listOf("1")
        operation.isCompleted shouldBe false

        slowRelease.complete(Unit)

        operation.await().map(CatalogItem::providerId) shouldContainExactly listOf("1", "2")
        published.last() shouldContainExactly listOf("1", "2")
    }

    @Test
    fun `native provider score skips redundant identity resolution`() = runTest {
        var resolveCalls = 0
        var ratingCalls = 0
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                resolveCalls++
                return Result.success(mapOf("mal" to "unexpected"))
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                ratingCalls++
                return Result.success(emptyList())
            }
        }
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("mal", Result.success(page())),
                ratingProviders = listOf(provider),
            ),
        )
        val item = CatalogItem(
            provider = "mal",
            providerId = "42",
            title = "Work",
            score = CatalogScore(
                provider = "mal",
                value = 8.7,
                maxValue = 10.0,
            ),
        )

        val enriched = search.enrichRatings(listOf(item)).single()

        enriched.scores.single().value shouldBe 8.7
        resolveCalls shouldBe 0
        ratingCalls shouldBe 0
    }

    @Test
    fun `existing provider ratings publish Tsuzuki aggregate before slow supplemental rating`() = runTest {
        val supplementalStarted = CompletableDeferred<Unit>()
        val supplementalRelease = CompletableDeferred<Unit>()
        val mal = FakeRatingsProvider("mal", emptyMap())
        val kitsu = FakeRatingsProvider("kitsu", emptyMap())
        val hikka = object : RatingsProvider {
            override val integrationId = IntegrationId("hikka")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                supplementalStarted.complete(Unit)
                supplementalRelease.await()
                return Result.success(null)
            }
        }
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("fake", Result.success(page())),
                ratingProviders = listOf(mal, kitsu, hikka),
            ),
            ratingEnrichmentCache = RatingEnrichmentCache(
                scope = this,
                clock = { 0L },
                positiveTtlMillis = 60_000L,
                negativeTtlMillis = 60_000L,
                maxEntries = 32,
            ),
        )
        val item = CatalogItem(
            provider = "fake",
            providerId = "1",
            title = "Work",
            scores = listOf(
                CatalogScore(provider = "mal", value = 8.0, maxValue = 10.0),
                CatalogScore(provider = "kitsu", value = 80.0, maxValue = 100.0),
            ),
        )
        val published = mutableListOf<CatalogItem>()

        val operation = async {
            search.enrichRatingsProgressively(listOf(item)) { _, updated ->
                published += updated
            }
        }
        supplementalStarted.await()
        runCurrent()

        published.last().tsuzukiRating?.sourceCount shouldBe 2
        operation.isCompleted shouldBe false

        supplementalRelease.complete(Unit)
        operation.await()
    }

    @Test
    fun `fast anchored rating publishes before a slow supplemental provider fails`() = runTest {
        val slowStarted = CompletableDeferred<Unit>()
        val slowRelease = CompletableDeferred<Unit>()
        val slow = object : RatingsProvider {
            override val integrationId = IntegrationId("hikka")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                slowStarted.complete(Unit)
                slowRelease.await()
                return Result.failure(IllegalStateException("fixture failure"))
            }
        }
        val search = SearchIntegrations(
            registry(
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    FakeRatingsProvider("mal", mapOf("m1" to ExternalRating("mal", "MAL", 8.4, 10.0))),
                    slow,
                ),
            ),
            ratingEnrichmentCache = RatingEnrichmentCache(scope = this),
        )
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Work",
            score = CatalogScore("kitsu", 80.0, 100.0),
            externalIds = mapOf("mal" to "m1"),
        )
        val published = mutableListOf<CatalogItem>()
        val operation = async {
            search.enrichRatingsProgressively(listOf(item)) { _, updated -> published += updated }
        }
        slowStarted.await()
        runCurrent()
        operation.isCompleted shouldBe false
        published.last().tsuzukiRating?.sourceCount shouldBe 2
        published.last().externalIds shouldBe item.externalIds

        slowRelease.complete(Unit)
        val final = operation.await().single()
        final.tsuzukiRating?.sourceCount shouldBe 2
        final.scores.map(CatalogScore::provider) shouldContainExactly listOf("mal", "kitsu")
    }

    @Test
    fun `rating projection quarantines conflicting raw identity evidence before local enrichment`() = runTest {
        val mal = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                error("Conflicting identity must not resolve crosswalks")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Conflicting identity must not request supplemental ratings")
        }
        val search = SearchIntegrations(
            registry(ratingProviders = listOf(FakeRatingsProvider("kitsu", emptyMap()), mal)),
        )
        val native = CatalogScore("kitsu", 80.0, 100.0)
        val unsafe = CatalogItem(
            "kitsu",
            "k1",
            "Work",
            externalIds = mapOf("mal" to "m1"),
            identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "k1", "mal", "m2")),
            scores = listOf(native, CatalogScore("mal", 9.0, 10.0)),
        )
        val projected = search.refreshProjectedRatings(listOf(unsafe)).single()
        projected.hasIdentityConflict shouldBe true
        projected.externalIds shouldBe mapOf("kitsu" to "k1")
        projected.scores shouldBe listOf(native)
        projected.tsuzukiRating shouldBe null
        search.enrichRatings(listOf(unsafe)).single() shouldBe projected
    }

    @Test
    fun `rating selection changed during provider snapshot never invokes obsolete provider`() = runTest {
        var enabled = true
        var calls = 0
        val revoked = object : RatingsProvider {
            override val integrationId = IntegrationId("anilist")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                calls++
                return Result.success(mapOf("anilist" to "99"))
            }
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                calls++
                return Result.success(listOf(ExternalRating("anilist", "AniList", 84.0, 100.0)))
            }
        }
        val mutableRegistry = object : IntegrationRegistry by registry() {
            override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
            override fun ratingsProviders(): List<RatingsProvider> {
                if (!enabled) return emptyList()
                enabled = false
                return listOf(revoked)
            }
        }
        val search = SearchIntegrations(mutableRegistry)
        val item = CatalogItem("mal", "42", "Work", externalIds = mapOf("anilist" to "99"))
        val published = mutableListOf<CatalogItem>()
        val result = search.enrichRatingsProgressively(listOf(item)) { _, row -> published += row }
        enabled shouldBe false
        calls shouldBe 0
        result.single().scores shouldBe emptyList()
        result.single().externalIds shouldBe item.externalIds
        published shouldBe result
    }

    @Test
    fun `rating configuration enabled during empty-provider publication restores original ratings`() = runTest {
        var enabled = false
        val native = FakeRatingsProvider("mal", emptyMap())
        val mutableRegistry = object : IntegrationRegistry by registry() {
            override fun configurationFingerprint(): String = if (enabled) "enabled" else "disabled"
            override fun ratingsProviders(): List<RatingsProvider> = if (enabled) listOf(native) else emptyList()
        }
        val search = SearchIntegrations(mutableRegistry)
        val items = listOf(
            CatalogItem("mal", "42", "First", score = CatalogScore("mal", 8.0, 10.0)),
            CatalogItem("mal", "43", "Second", score = CatalogScore("mal", 9.0, 10.0)),
        )
        val published = items.toMutableList()
        val result = search.enrichRatingsProgressively(items) { index, row ->
            published[index] = row
            enabled = true
        }
        result.map { it.scores } shouldBe items.map { it.scores }
        published shouldBe result
    }

    @Test
    fun `configuration change retracts partial ratings and discards late crosswalks`() = runTest {
        val lateStarted = CompletableDeferred<Unit>()
        val lateRelease = CompletableDeferred<Unit>()
        val late = object : RatingsProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                lateStarted.complete(Unit)
                lateRelease.await()
                return Result.success(
                    CatalogRatingMatch("a1", ExternalRating("anilist", "AniList", 85.0, 100.0)),
                )
            }
        }
        val native = FakeRatingsProvider("kitsu", emptyMap())
        val mal = FakeRatingsProvider("mal", mapOf("m1" to ExternalRating("mal", "MAL", 8.4, 10.0)))
        val initialProviders = listOf(native, mal, late)
        var enabled = true
        val mutableRegistry = object : IntegrationRegistry by registry(ratingProviders = initialProviders) {
            override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
            override fun ratingsProviders(): List<RatingsProvider> = if (enabled) initialProviders else listOf(native)
        }
        val search = SearchIntegrations(
            mutableRegistry,
            ratingEnrichmentCache = RatingEnrichmentCache(scope = this),
        )
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Work",
            score = CatalogScore("kitsu", 80.0, 100.0),
            externalIds = mapOf("mal" to "m1"),
        )
        val published = mutableListOf<CatalogItem>()
        val operation = async {
            search.enrichRatingsProgressively(listOf(item)) { _, updated -> published += updated }
        }
        lateStarted.await()
        runCurrent()
        published.last().scores.map(CatalogScore::provider) shouldContainExactly listOf("mal", "kitsu")
        enabled = false
        lateRelease.complete(Unit)

        val final = operation.await().single()
        final.scores.map(CatalogScore::provider) shouldContainExactly listOf("kitsu")
        final.externalIds shouldBe item.externalIds
        final.tsuzukiRating shouldBe null
        published.last() shouldBe final
        published.none { "anilist" in it.externalIds } shouldBe true
        published.none { row -> row.scores.any { it.provider == "anilist" } } shouldBe true
    }

    @Test
    fun `rating enrichment fills a freed item slot without waiting for a slow sibling`() = runTest {
        val slowRelease = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                started += item.providerId
                if (item.providerId == "1") {
                    slowRelease.await()
                }
                return Result.success(emptyMap())
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("fake", Result.success(page())),
                ratingProviders = listOf(provider),
            ),
            ratingEnrichmentCache = RatingEnrichmentCache(
                scope = this,
                clock = { 0L },
                positiveTtlMillis = 60_000L,
                negativeTtlMillis = 60_000L,
                maxEntries = 32,
            ),
        )
        val items = (1..6).map { index ->
            CatalogItem(
                provider = "fake",
                providerId = index.toString(),
                title = "Work $index",
            )
        }

        val operation = async {
            search.enrichRatingsProgressively(items) { _, _ -> }
        }
        runCurrent()

        started shouldContainExactly listOf("1", "2", "3", "4", "5", "6")
        operation.isCompleted shouldBe false

        slowRelease.complete(Unit)
        operation.await()
    }

    @Test
    fun `progressive rating enrichment prioritizes a bounded first item window`() = runTest {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                started += item.providerId
                release.await()
                return Result.success(emptyMap())
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val cache = RatingEnrichmentCache(
            scope = this,
            clock = { 0L },
            positiveTtlMillis = 60_000L,
            negativeTtlMillis = 60_000L,
            maxEntries = 32,
        )
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("fake", Result.success(page())),
                ratingProviders = listOf(provider),
            ),
            ratingEnrichmentCache = cache,
        )
        val items = (1..6).map { index ->
            CatalogItem(
                provider = "fake",
                providerId = index.toString(),
                title = "Work $index",
            )
        }

        val operation = async {
            search.enrichRatingsProgressively(items) { _, _ -> }
        }
        runCurrent()

        started shouldContainExactly listOf("1", "2", "3")

        release.complete(Unit)
        operation.await().map(CatalogItem::providerId) shouldContainExactly
            listOf("1", "2", "3", "4", "5", "6")
    }

    @Test
    fun `concurrent enrichment calls share one item backpressure window`() = runTest {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                started += item.providerId
                release.await()
                return Result.success(emptyMap())
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val search = SearchIntegrations(
            registry(
                FakeSearchProvider("fake", Result.success(page())),
                ratingProviders = listOf(provider),
            ),
            ratingEnrichmentCache = RatingEnrichmentCache(
                scope = this,
                clock = { 0L },
                positiveTtlMillis = 60_000L,
                negativeTtlMillis = 60_000L,
                maxEntries = 32,
            ),
        )
        val firstItems = (1..3).map { index ->
            CatalogItem(
                provider = "fake",
                providerId = "first-$index",
                title = "First $index",
            )
        }
        val secondItems = (1..3).map { index ->
            CatalogItem(
                provider = "fake",
                providerId = "second-$index",
                title = "Second $index",
            )
        }

        val first = async { search.enrichRatingsProgressively(firstItems) { _, _ -> } }
        val second = async { search.enrichRatingsProgressively(secondItems) { _, _ -> } }
        runCurrent()

        started.size shouldBe 3

        release.complete(Unit)
        first.await()
        second.await()
    }

    @Test
    fun `fatal search failures returned in Result are never treated as partial success`() = runTest {
        val healthy = FakeSearchProvider("mal", Result.success(page(CatalogItem("mal", "10", "Work"))))
        val failed = FakeSearchProvider("anilist", Result.failure(AssertionError("fatal provider failure")))
        val search = SearchIntegrations(registry(healthy, failed))

        shouldThrow<AssertionError> {
            search.executeBaseProgressivelyWithNativeRows(CatalogQuery(query = "Work")) {}
        }
    }

    @Test
    fun `fatal native detail failures propagate rather than becoming missing evidence`() = runTest {
        val original = CatalogItem("mal", "10", "Work", format = CatalogItemFormat.MANGA)
        val candidate = original.copy(provider = "anilist", providerId = "20")
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                Result.failure(AssertionError("fatal detail failure"))
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(provider)))

        shouldThrow<AssertionError> {
            search.fetchSearchDuplicateEvidence(listOf(original, candidate))
        }
    }

    @Test
    fun `fatal rating failures propagate rather than becoming empty ratings`() = runTest {
        val item = CatalogItem("mal", "10", "Work")
        val provider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.failure(AssertionError("fatal rating failure"))
        }
        val search = SearchIntegrations(registry(ratingProviders = listOf(provider)))

        shouldThrow<AssertionError> {
            search.enrichRatings(listOf(item))
        }
    }

    @Test
    fun `caller cancellation is never swallowed as a provider failure`() = runTest {
        val cancelling = object : SearchProvider {
            override val integrationId = IntegrationId("cancel")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                throw CancellationException("cancelled")
            }
        }
        val search = SearchIntegrations(registry(cancelling))

        shouldThrow<CancellationException> {
            search.execute(CatalogQuery(query = "query"))
        }
    }

    @Test
    fun `native duplicate evidence looks up only missing credits and preserves canonical IDs`() = runTest {
        val original = CatalogItem(
            "kitsu",
            "35",
            "Naruto",
            format = CatalogItemFormat.MANGA,
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
            externalIds = mapOf("mal" to "11"),
        )
        val sparse = original.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
            authors = emptyList(),
            externalIds = emptyMap(),
        )
        val distinct = sparse.copy(providerId = "related", title = "Naruto Gaiden")
        val calls = mutableListOf<String>()
        val native = object : MetadataProvider {
            override val integrationId = IntegrationId("mangaupdates")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                calls += externalId
                return Result.success(
                    sparse.copy(authors = listOf("Kishimoto Masashi"), externalIds = mapOf("other" to "unrelated")),
                )
            }
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(native)))
        val evidence = search.enrichSearchDuplicateEvidence(listOf(original, sparse, distinct))

        calls shouldBe listOf(sparse.providerId)
        evidence[1].authors shouldBe listOf("Kishimoto Masashi")
        evidence[1].externalIds shouldBe emptyMap()
        collapseCorroboratedSearchDuplicates(evidence) shouldBe listOf(original, distinct)
    }

    @Test
    fun `verified creator aliases are anchored to each native work and never displayed as extra authors`() = runTest {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
        )
        val updates = kitsu.copy(
            provider = "mangaupdates",
            providerId = "55099564912",
            startDate = "1997",
            authors = listOf("ODA Eiichiro"),
        )
        val bangumi = kitsu.copy(
            provider = "bangumi",
            providerId = "3510",
            authors = listOf("尾田栄一郎"),
        )
        val rows = listOf(kitsu, updates, bangumi)
        fun provider(
            item: CatalogItem,
            aliases: List<String>,
            workId: String = item.providerId,
            role: CreatorCreditRole = CreatorCreditRole.AUTHOR,
            onAliasCall: () -> Unit = {},
        ): CreatorAliasProvider {
            val creditedName = when (role) {
                CreatorCreditRole.AUTHOR -> item.authors.single()
                CreatorCreditRole.ARTIST -> item.artists.single()
            }
            return object : CreatorAliasProvider {
                override val integrationId = IntegrationId(item.provider)
                override suspend fun getDetails(externalId: String): Result<CatalogItem> = Result.success(item)
                override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                    onAliasCall()
                    return Result.success(
                        listOf(
                            CatalogCreatorAliasEvidence(
                                workExternalId = workId,
                                creatorExternalId = "person",
                                role = role,
                                creditedName = creditedName,
                                primaryName = creditedName,
                                aliases = aliases,
                            ),
                        ),
                    )
                }
            }
        }
        val mu = provider(updates, listOf("ODA Eiichirou"))
        val bgm = provider(bangumi, listOf("Oda Eiichirou"))
        val search = SearchIntegrations(registry(metadataProviders = listOf(mu, bgm)))
        val intermediate = mutableListOf<SearchDuplicateEvidence>()
        val evidence = search.fetchSearchDuplicateEvidence(
            rows,
            onDetailsReady = { partial ->
                intermediate += partial
                partial.creatorAliases shouldBe emptyMap()
                partial.details.keys shouldBe
                    setOf(updates.provider to updates.providerId, bangumi.provider to bangumi.providerId)
            },
        )
        intermediate.size shouldBe 1
        search.projectSearchResults(rows, evidence) shouldBe listOf(kitsu)

        var ambiguousAliasCalls = 0
        val duplicate = provider(updates, listOf("ODA Eiichirou"), onAliasCall = { ambiguousAliasCalls++ })
        val ambiguous = SearchIntegrations(registry(metadataProviders = listOf(mu, duplicate, bgm)))
        val aliases = ambiguous.fetchVerifiedCreatorAliases(rows, evidence.details)
        aliases.keys shouldBe setOf(bangumi.provider to bangumi.providerId)
        ambiguousAliasCalls shouldBe 0

        val wrong = provider(bangumi, listOf("Oda Eiichirou"), workId = "other")
        val rejectedRecorder = RecordingStructuredDiagnosticRecorder()
        val rejected = SearchIntegrations(registry(metadataProviders = listOf(mu, wrong)), rejectedRecorder)
        val rejectedTrace = DiagnosticTrace.start(
            recorder = rejectedRecorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        val rejectedEvidence = rejected.fetchSearchDuplicateEvidence(rows, trace = rejectedTrace)
        // A rejected creator alias does not invalidate independently verified native bibliography.
        val expectedUpdates = updates.copy(
            metadataEvidence = listOf(
                CatalogMetadataEvidence("mangaupdates", "55099564912", CatalogItemFormat.MANGA, null),
            ),
        )
        val expectedBangumi = bangumi.copy(
            metadataEvidence = listOf(CatalogMetadataEvidence("bangumi", "3510", CatalogItemFormat.MANGA, null)),
        )
        rejected.projectSearchResults(rows, rejectedEvidence) shouldBe listOf(kitsu, expectedUpdates, expectedBangumi)
        val rejectedAliasEvents = rejectedRecorder.events.filter {
            it.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT &&
                it.attributes["creator_alias_query_outcome"] ==
                DiagnosticAttributeValue.Code(DiagnosticCreatorAliasQueryOutcome.REJECTED)
        }
        rejectedAliasEvents.size shouldBe 1

        var aliasCalls = 0
        val roleMu = provider(updates, listOf("ODA Eiichirou"), onAliasCall = { aliasCalls++ })
        val artistItem = bangumi.copy(authors = emptyList(), artists = listOf("尾田栄一郎"))
        val artistProvider = provider(
            artistItem,
            listOf("Oda Eiichirou"),
            role = CreatorCreditRole.ARTIST,
            onAliasCall = { aliasCalls++ },
        )
        val roleAware = SearchIntegrations(registry(metadataProviders = listOf(roleMu, artistProvider)))
        val roleRows = listOf(kitsu, updates, artistItem)
        val roleEvidence = roleAware.fetchSearchDuplicateEvidence(roleRows)
        roleEvidence.creatorAliases[artistItem.provider to artistItem.providerId]?.map { it.role } shouldBe
            listOf(CreatorCreditRole.ARTIST)
        // An artist-only row does not disprove the identity of an author-only pair.
        // Preserve all candidates while the third native record is unresolved.
        val expectedArtist = artistItem.copy(metadataEvidence = expectedBangumi.metadataEvidence)
        roleAware.projectSearchResults(roleRows, roleEvidence) shouldBe listOf(kitsu, expectedUpdates, expectedArtist)
        aliasCalls shouldBe 2
        roleAware.fetchVerifiedCreatorAliases(
            roleRows,
            roleEvidence.details,
            existing = roleEvidence.creatorAliases,
        )
        aliasCalls shouldBe 2
    }

    @Test
    fun `retained exact crosswalks request creator aliases even outside visual title groups`() = runTest {
        val mal = CatalogItem(
            "mal",
            "42",
            "A Japanese Title",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Mokumokuren"),
            startDate = "2024",
        )
        val anilist = mal.copy(
            provider = "anilist",
            providerId = "77",
            title = "Different English Name",
            authors = listOf("Mokmok Len"),
            externalIds = mapOf("mal" to "42"),
        )
        val claims = listOf(CatalogIdentityEvidence("anilist", "77", "mal", "42"))
        val rows = listOf(mal, anilist.copy(format = CatalogItemFormat.UNKNOWN)).map { item ->
            item.copy(
                hasIdentityConflict = true,
                identityConflict = true,
                externalIds = mapOf(item.provider to item.providerId),
                identityEvidence = claims,
            )
        }
        val aliasCalls = mutableListOf<String>()
        val providers = listOf(
            object : MetadataProvider {
                override val integrationId = IntegrationId("mal")
                override suspend fun getDetails(externalId: String): Result<CatalogItem> = Result.success(mal)
            },
            object : CreatorAliasProvider {
                override val integrationId = IntegrationId("anilist")
                override suspend fun getDetails(externalId: String): Result<CatalogItem> = Result.success(anilist)
                override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                    aliasCalls += externalId
                    return Result.success(
                        listOf(
                            CatalogCreatorAliasEvidence(
                                workExternalId = externalId,
                                creatorExternalId = "person",
                                role = CreatorCreditRole.AUTHOR,
                                creditedName = "Mokmok Len",
                                primaryName = "Mokmok Len",
                                aliases = listOf("Mokumokuren"),
                            ),
                        ),
                    )
                }
            },
        )
        val recorder = RecordingStructuredDiagnosticRecorder()
        val search = SearchIntegrations(registry(metadataProviders = providers), recorder)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        val evidence = search.fetchSearchDuplicateEvidence(rows, trace = trace)
        aliasCalls shouldBe listOf("77")
        val batch = recorder.events.single { it.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_BATCH }
        batch.attributes["creator_alias_candidate_count"] shouldBe DiagnosticAttributeValue.Number(1L)
        val aliasResult = recorder.events.single { it.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT }
        aliasResult.attributes["creator_alias_query_outcome"] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticCreatorAliasQueryOutcome.SUCCEEDED)
        aliasResult.attributes["creator_alias_group_count"] shouldBe DiagnosticAttributeValue.Number(1L)
        aliasResult.attributes["creator_alias_name_count"] shouldBe DiagnosticAttributeValue.Number(2L)
        val safeAliasResult = requireNotNull(StructuredDiagnosticSanitizer.sanitize(aliasResult))
        safeAliasResult.attributes[DiagnosticAttribute.CREATOR_ALIAS_QUERY_OUTCOME] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticCreatorAliasQueryOutcome.SUCCEEDED)
        search.consolidateEnrichedResults(rows, evidence.details).size shouldBe 2
        val recovered = search.consolidateEnrichedResults(rows, evidence.details, evidence.creatorAliases).single()
        recovered.externalIds shouldBe mapOf("mal" to "42", "anilist" to "77")
        recovered.hasIdentityConflict shouldBe false
        recovered.authors shouldBe mal.authors
        val conflicting = anilist.copy(externalIds = mapOf("mal" to "43"))
        search.consolidateEnrichedResults(
            rows,
            evidence.details + (("anilist" to "77") to conflicting),
            evidence.creatorAliases,
        ).size shouldBe 2
    }

    @Test
    fun `detail response for a different native ID cannot corroborate search identity`() = runTest {
        val original = CatalogItem(
            "kitsu",
            "35",
            "Naruto",
            format = CatalogItemFormat.MANGA,
            startDate = "1999",
            authors = listOf("Masashi Kishimoto"),
        )
        val sparse = original.copy(provider = "mangaupdates", providerId = "17360452316", authors = emptyList())
        val native = object : MetadataProvider {
            override val integrationId = IntegrationId("mangaupdates")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                Result.success(sparse.copy(providerId = "unrelated", authors = original.authors))
        }
        val search = SearchIntegrations(registry(metadataProviders = listOf(native)))
        search.enrichSearchDuplicateEvidence(listOf(original, sparse)) shouldBe listOf(original, sparse)
    }

    @Test
    fun `late contradictory mapping restores native search candidates`() = runTest {
        val original = CatalogItem(
            "kitsu",
            "35",
            "Naruto",
            format = CatalogItemFormat.MANGA,
            startDate = "1999",
            authors = listOf("Masashi Kishimoto"),
        )
        val sparse = original.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            authors = emptyList(),
        )
        val detail = sparse.copy(
            authors = listOf("Kishimoto Masashi"),
            externalIds = mapOf("mal" to "11"),
        )
        val evidence = mapOf((sparse.provider to sparse.providerId) to detail)
        val search = SearchIntegrations(registry())

        search.projectSearchResults(listOf(original, sparse), evidence) shouldBe listOf(original)

        val contradicted = original.copy(externalIds = mapOf("mal" to "99"))
        search.projectSearchResults(listOf(contradicted, sparse), evidence) shouldBe
            listOf(contradicted, sparse)
    }

    @Test
    fun `rating resolver cannot replace an existing crosswalk`() = runTest {
        val item = CatalogItem(
            "kitsu",
            "fixture-k",
            "Fixture",
            externalIds = mapOf("mal" to "101"),
        )
        var ratingCalls = 0
        val resolver = object : RatingsProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                Result.success(mapOf("mal" to "202", "bangumi" to "fixture-b"))
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                ratingCalls++
                return Result.success(emptyList())
            }
        }
        val search = SearchIntegrations(registry(ratingProviders = listOf(resolver)))
        val result = search.enrichRatings(listOf(item)).single()
        result.hasIdentityConflict shouldBe true
        result.externalIds shouldBe mapOf("kitsu" to "fixture-k")
        ratingCalls shouldBe 0
    }

    @Test
    fun `disagreeing rating resolvers quarantine identity regardless of provider order`() = runTest {
        fun resolver(id: String, malId: String) = object : RatingsProvider {
            override val integrationId = IntegrationId(id)
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                Result.success(mapOf("mal" to malId, id to "fixture-$id"))
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val item = CatalogItem("kitsu", "fixture-k", "Fixture")
        val providers = listOf(resolver("bangumi", "101"), resolver("shikimori", "202"))
        listOf(providers, providers.reversed()).forEach { order ->
            val search = SearchIntegrations(registry(ratingProviders = order))
            val result = search.enrichRatings(listOf(item)).single()
            result.hasIdentityConflict shouldBe true
            result.externalIds shouldBe mapOf("kitsu" to "fixture-k")
        }
    }

    @Test
    fun `rating response from a foreign provider cannot contribute another source score`() = runTest {
        val item = CatalogItem("kitsu", "fixture-k", "Fixture")
        val resolver = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                Result.success(CatalogRatingMatch("foreign-id", ExternalRating("hikka", "Hikka", 9.0, 10.0)))
        }
        val search = SearchIntegrations(registry(ratingProviders = listOf(resolver)))
        val result = search.enrichRatings(listOf(item)).single()
        result.scores shouldBe emptyList()
        result.externalIds shouldBe emptyMap()
    }

    @Test
    fun `verified rating match cannot replace the identity used to request it`() = runTest {
        val item = CatalogItem("kitsu", "fixture-k", "Fixture", externalIds = mapOf("mal" to "101"))
        val resolver = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                Result.success(
                    CatalogRatingMatch(
                        externalId = "202",
                        rating = ExternalRating("mal", "MAL", 8.0, 10.0),
                    ),
                )
        }
        val search = SearchIntegrations(registry(ratingProviders = listOf(resolver)))
        val result = search.enrichRatings(listOf(item)).single()
        result.hasIdentityConflict shouldBe true
        result.externalIds shouldBe mapOf("kitsu" to "fixture-k")
        result.scores shouldBe emptyList()
    }

    @Test
    fun `agreeing rating resolver extends existing crosswalk without quarantine`() = runTest {
        val item = CatalogItem("kitsu", "fixture-k", "Fixture", externalIds = mapOf("mal" to "101"))
        val resolver = object : RatingsProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                Result.success(mapOf("mal" to "101", "bangumi" to "fixture-b"))
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val search = SearchIntegrations(registry(ratingProviders = listOf(resolver)))
        val result = search.enrichRatings(listOf(item)).single()
        result.hasIdentityConflict shouldBe false
        result.externalIds shouldBe mapOf("mal" to "101", "bangumi" to "fixture-b")
    }

    @Test
    fun `late rating conflict retains native rows previously merged by a verified crosswalk`() = runTest {
        val first = CatalogItem(
            "kitsu",
            "fixture-k",
            "Fixture",
            externalIds = mapOf("mal" to "101"),
            score = CatalogScore("kitsu", 80.0, 100.0),
        )
        val peer = CatalogItem(
            "mal",
            "101",
            "Fixture",
            score = CatalogScore("mal", 8.0, 10.0),
        )
        val kitsu = FakeSearchProvider("kitsu", Result.success(page(first)))
        val mal = FakeSearchProvider("mal", Result.success(page(peer)))
        val contradictory = object : RatingsProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                Result.success(mapOf("mal" to "202", "bangumi" to "fixture-b"))
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Contradictory identity must not reach ratings lookup")
        }
        val ratingProviders = listOf(
            FakeRatingsProvider("kitsu", emptyMap()),
            FakeRatingsProvider("mal", emptyMap()),
            contradictory,
        )
        listOf(listOf(kitsu, mal), listOf(mal, kitsu)).forEach { order ->
            val search = SearchIntegrations(registry(*order.toTypedArray(), ratingProviders = ratingProviders))
            val query = CatalogQuery(query = "Fixture")
            val base = search.executeBase(query)
            base.size shouldBe 1
            base.single().externalIds shouldBe mapOf("kitsu" to "fixture-k", "mal" to "101")

            val final = search.execute(query)
            final.map { it.provider to it.providerId }.toSet() shouldBe
                setOf("kitsu" to "fixture-k", "mal" to "101")
            final.all { it.hasIdentityConflict } shouldBe true
            final.all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true
            final.all { item -> item.scores.map(CatalogScore::provider) == listOf(item.provider) } shouldBe true

            val repeated = search.execute(query)
            repeated shouldBe final
        }
    }

    @Test
    fun `projected rating refresh recomputes aggregate without changing card identity or order`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            externalIds = mapOf("bangumi" to "fixture-b"),
            scores = listOf(CatalogScore("kitsu", 80.0, 100.0), CatalogScore("bangumi", 6.0, 10.0)),
        )
        val peer = CatalogItem("bangumi", "fixture-b", "Different edition")
        val providers = listOf(FakeRatingsProvider("kitsu", emptyMap()), FakeRatingsProvider("bangumi", emptyMap()))
        val search = SearchIntegrations(registry(ratingProviders = providers))
        val result = search.refreshProjectedRatings(listOf(item, peer))
        result.map { it.provider to it.providerId } shouldBe listOf("kitsu" to "fixture-k", "bangumi" to "fixture-b")
        result.first().externalIds shouldBe item.externalIds
        result.first().tsuzukiRating?.sourceCount shouldBe 2
        result.first().tsuzukiRating?.value shouldBe 7.0
        result.last().tsuzukiRating shouldBe null

        val disabled = SearchIntegrations(registry(ratingProviders = providers, tsuzukiRatingsEnabled = false))
        val disabledItem = disabled.refreshProjectedRatings(listOf(result.first())).single()
        disabledItem.tsuzukiRating shouldBe null
        disabledItem.scores.size shouldBe 2

        val revoked = SearchIntegrations(registry(ratingProviders = providers.take(1)))
        val revokedItem = revoked.refreshProjectedRatings(listOf(result.first())).single()
        revokedItem.tsuzukiRating shouldBe null
        revokedItem.scores.map(CatalogScore::provider) shouldBe listOf("kitsu")

        val quarantined = search.refreshProjectedRatings(
            listOf(result.first().copy(hasIdentityConflict = true)),
        ).single()
        quarantined.tsuzukiRating shouldBe null
        quarantined.scores.map(CatalogScore::provider) shouldBe listOf("kitsu")
        quarantined.externalIds shouldBe mapOf("kitsu" to "fixture-k")
    }

    @Test
    fun `rating enrichment records provider outcomes and aggregate source counts during detailed capture`() = runTest {
        val recorder = RecordingStructuredDiagnosticRecorder()
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            externalIds = mapOf("mal" to "fixture-mal"),
            score = CatalogScore("kitsu", 80.0, 100.0),
        )
        val ratings = FakeRatingsProvider(
            "mal",
            mapOf("fixture-mal" to ExternalRating("mal", "MAL", 8.0, 10.0)),
        )
        val search = SearchIntegrations(
            registry(
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    ratings,
                ),
            ),
            diagnosticRecorder = recorder,
        )

        val enriched = search.enrichRatings(listOf(item)).single()

        enriched.tsuzukiRating?.sourceCount shouldBe 2
        recorder.events.any {
            it.name == DiagnosticEventName.RATING_PROVIDER_RESULT &&
                it.stage == DiagnosticStage.LOOKUP &&
                it.attributes["provider_id"] == DiagnosticAttributeValue.Text("mal") &&
                it.attributes["external_id_count"] == DiagnosticAttributeValue.Number(1L)
        } shouldBe true
        recorder.events.any {
            it.name == DiagnosticEventName.RATING_PROVIDER_RESULT &&
                it.stage == DiagnosticStage.MATCH &&
                it.attributes["rating_present"] == DiagnosticAttributeValue.Flag(true)
        } shouldBe true
        recorder.events.any {
            it.name == DiagnosticEventName.TSUZUKI_RATING_COMPUTED &&
                it.attributes["rating_source_count"] == DiagnosticAttributeValue.Number(2L) &&
                it.attributes["tsuzuki_rating_present"] == DiagnosticAttributeValue.Flag(true)
        } shouldBe true
    }

    private fun page(vararg items: CatalogItem) = CatalogPage(
        items = items.toList(),
        hasNextPage = false,
    )

    private fun registry(
        vararg providers: SearchProvider,
        ratingProviders: List<RatingsProvider> = emptyList(),
        metadataProviders: List<MetadataProvider> = emptyList(),
        tsuzukiRatingsEnabled: Boolean = true,
    ) = object : IntegrationRegistry {
        override fun configurationFingerprint(): String = "cfg"
        override fun searchProviders(): List<SearchProvider> = providers.toList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun metadataProviders(): List<MetadataProvider> = metadataProviders
        override fun isGlobalCapabilityActive(
            integrationId: IntegrationId,
            capability: IntegrationCapability,
        ): Boolean = integrationId.value == "tsuzuki" &&
            capability == IntegrationCapability.RATINGS &&
            tsuzukiRatingsEnabled
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = ratingProviders
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeRatingsProvider(
        id: String,
        private val ratingsByExternalId: Map<String, ExternalRating>,
    ) : RatingsProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(listOfNotNull(ratingsByExternalId[externalId]))
    }

    private class RecordingStructuredDiagnosticRecorder : StructuredDiagnosticRecorder {
        override val sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c"
        override val detailedCaptureActive = true
        val events = mutableListOf<StructuredDiagnosticEvent>()

        override fun canonicalTitleReference(canonicalTitleId: String): String? = null

        override fun mihonMangaReference(mihonMangaId: Long): String? = null

        override fun catalogItemReference(providerId: String, providerItemId: String): String? =
            "a".repeat(32)

        override fun catalogIdentityReference(providerId: String, externalId: String): String? =
            "b".repeat(32)

        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }

    private class FakeSearchProvider(
        id: String,
        private val result: Result<CatalogPage>,
    ) : SearchProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun search(query: CatalogQuery): Result<CatalogPage> = result
    }
}
