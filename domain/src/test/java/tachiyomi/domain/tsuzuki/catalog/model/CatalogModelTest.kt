package tachiyomi.domain.tsuzuki.catalog.model

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence

class CatalogModelTest {

    @Test
    fun `localized primary never displaces an attested English display alias`() {
        val boxer = CatalogItem(
            provider = "hikka",
            providerId = "boxer",
            title = "Боксер",
            titles = mapOf("en" to "The Boxer"),
            format = CatalogItemFormat.MANHWA,
        )
        boxer.preferredDisplayTitle() shouldBe "The Boxer"
        boxer.copy(titles = emptyMap()).preferredDisplayTitle() shouldBe "Боксер"
        boxer.copy(format = CatalogItemFormat.UNKNOWN).preferredDisplayTitle() shouldBe "The Boxer"
        boxer.title shouldBe "Боксер"
    }

    @Test
    fun `catalog item preserves provider-specific identity and score`() {
        val score = CatalogScore(
            provider = "kitsu",
            value = 84.5,
            maxValue = 100.0,
            voteCount = 12500,
        )
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "1234",
            title = "Berserk",
            titles = mapOf("en" to "Berserk", "ja_jp" to "ベルセルク"),
            synopsis = "Guts, a former mercenary...",
            coverUrl = "https://kitsu.io/covers/berserk.jpg",
            bannerUrl = "https://kitsu.io/banners/berserk.jpg",
            status = CatalogItemStatus.ONGOING,
            format = CatalogItemFormat.MANGA,
            score = score,
            genres = listOf("Action", "Dark Fantasy"),
            tags = listOf("Demons", "Mercenaries"),
            startDate = "1989-08-25",
            endDate = null,
            chapterCount = null,
            volumeCount = 41,
        )

        item.provider shouldBe "kitsu"
        item.providerId shouldBe "1234"
        item.title shouldBe "Berserk"
        item.score?.value shouldBe 84.5
        item.score?.maxValue shouldBe 100.0
        item.status shouldBe CatalogItemStatus.ONGOING
        item.format shouldBe CatalogItemFormat.MANGA
    }

    @Test
    fun `catalog error taxonomy classifies network, http, and rate limit errors`() {
        val netErr: CatalogError = CatalogError.NetworkError(IllegalStateException("No route to host"))
        val httpErr: CatalogError = CatalogError.HttpError(404, "Not Found")
        val rateErr: CatalogError = CatalogError.RateLimitExceeded(retryAfterSeconds = 60)
        val serErr: CatalogError = CatalogError.SerializationError(IllegalStateException("Malformed JSON"))
        val unavailErr: CatalogError = CatalogError.ProviderUnavailable("Maintenance")
        val notFoundErr: CatalogError = CatalogError.ItemNotFound("1234")

        netErr.shouldBeInstanceOf<CatalogError.NetworkError>()
        httpErr.shouldBeInstanceOf<CatalogError.HttpError>()
        httpErr.statusCode shouldBe 404
        rateErr.shouldBeInstanceOf<CatalogError.RateLimitExceeded>()
        rateErr.retryAfterSeconds shouldBe 60
        serErr.shouldBeInstanceOf<CatalogError.SerializationError>()
        unavailErr.shouldBeInstanceOf<CatalogError.ProviderUnavailable>()
        notFoundErr.shouldBeInstanceOf<CatalogError.ItemNotFound>()
        notFoundErr.providerId shouldBe "1234"
    }

    @Test
    fun `catalog query defaults provide standard pagination and sort`() {
        val query = CatalogQuery(query = "Monster")

        query.query shouldBe "Monster"
        query.sort shouldBe CatalogSort.POPULARITY_DESC
        query.offset shouldBe 0
        query.limit shouldBe 20
    }

    @Test
    fun `discover feed status properties evaluate correctly`() {
        val successPage = Result.success(CatalogPage(emptyList(), false))
        val failurePage = Result.failure<CatalogPage>(CatalogError.ProviderUnavailable("Down"))

        val bothSuccess = DiscoverFeed(successPage, successPage)
        bothSuccess.isDegraded shouldBe false
        bothSuccess.isCompleteFailure shouldBe false

        val trendingFailed = DiscoverFeed(failurePage, successPage)
        trendingFailed.isDegraded shouldBe true
        trendingFailed.isCompleteFailure shouldBe false

        val popularFailed = DiscoverFeed(successPage, failurePage)
        popularFailed.isDegraded shouldBe true
        popularFailed.isCompleteFailure shouldBe false

        val bothFailed = DiscoverFeed(failurePage, failurePage)
        bothFailed.isDegraded shouldBe true
        bothFailed.isCompleteFailure shouldBe true
    }

    @Test
    fun `japanese manga use attested romanized title instead of english translation`() {
        val manga = CatalogItem(
            provider = "kitsu",
            providerId = "attack-on-titan",
            title = "Attack on Titan",
            format = CatalogItemFormat.MANGA,
            titles = mapOf(
                "en" to "Attack on Titan",
                "en_jp" to "Shingeki no Kyojin",
                "ja_jp" to "進撃の巨人",
            ),
        )

        manga.preferredDisplayTitle() shouldBe "Shingeki no Kyojin"
        // Presentation must never rewrite the original provider title/identity.
        manga.title shouldBe "Attack on Titan"
        manga.providerId shouldBe "attack-on-titan"
    }

    @Test
    fun `korean manhwa and chinese manhua use supplied english titles`() {
        listOf(CatalogItemFormat.MANHWA, CatalogItemFormat.MANHUA).forEach { format ->
            val work = CatalogItem(
                provider = "kitsu",
                providerId = "work",
                title = "Localized source title",
                format = format,
                titles = mapOf(
                    "en" to "English Title",
                    "en_jp" to "Another Romanized Title",
                ),
            )
            work.preferredDisplayTitle() shouldBe "English Title"
        }
    }

    @Test
    fun `title preference does not fabricate transliterations or combine unverified works`() {
        val japanese = CatalogItem(
            provider = "kitsu",
            providerId = "j1",
            title = "English Only",
            format = CatalogItemFormat.MANGA,
            titles = mapOf("ja_jp" to "進撃の巨人", "en" to "English Only"),
        )
        val unrelated = CatalogItem(
            provider = "mal",
            providerId = "m9",
            title = "English Only",
            format = CatalogItemFormat.MANGA,
        )
        japanese.preferredDisplayTitle() shouldBe "English Only"
        mergeCatalogItemsByVerifiedIdentity(listOf(japanese, unrelated)).size shouldBe 2
    }

    @Test
    fun `verified cross provider aliases can supply a romanized display title`() {
        val first = CatalogItem(
            provider = "mal",
            providerId = "10",
            title = "Attack on Titan",
            format = CatalogItemFormat.MANGA,
        )
        val second = CatalogItem(
            provider = "kitsu",
            providerId = "20",
            title = "Shingeki no Kyojin",
            format = CatalogItemFormat.MANGA,
            titles = mapOf("en_jp" to "Shingeki no Kyojin"),
            externalIds = mapOf("mal" to "10"),
        )
        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(first, second))
        merged.size shouldBe 1
        merged.single().preferredDisplayTitle() shouldBe "Shingeki no Kyojin"
    }

    @Test
    fun `discovery sections share verified romanized aliases without collapsing distinct rows`() {
        val english = CatalogItem(
            provider = "mal",
            providerId = "77",
            title = "Attack on Titan",
            format = CatalogItemFormat.MANGA,
        )
        val romanized = CatalogItem(
            provider = "kitsu",
            providerId = "99",
            title = "Shingeki no Kyojin",
            format = CatalogItemFormat.MANGA,
            titles = mapOf("en_jp" to "Shingeki no Kyojin"),
            externalIds = mapOf("mal" to "77"),
        )
        val differentEdition = CatalogItem(
            provider = "mal",
            providerId = "78",
            title = "Attack on Titan: Edition",
            format = CatalogItemFormat.MANGA,
        )
        val result = harmonizeCatalogTitlesAcrossSections(
            listOf(listOf(english, differentEdition), listOf(romanized)),
        )
        result.map { it.size } shouldBe listOf(2, 1)
        result[0][0].preferredDisplayTitle() shouldBe "Shingeki no Kyojin"
        result[1][0].preferredDisplayTitle() shouldBe "Shingeki no Kyojin"
        result[0][1].preferredDisplayTitle() shouldBe "Attack on Titan: Edition"
        result[0][0].providerId shouldBe "77"
    }

    @Test
    fun `indexed exact identity bridge keeps the earliest provider as representative`() {
        val first = CatalogItem("mal", "1", "First", externalIds = mapOf("kitsu" to "10"))
        val unrelated = CatalogItem("mal", "2", "Unrelated")
        val other = CatalogItem("mangaupdates", "3", "Other spelling")
        val bridge = CatalogItem(
            "bangumi",
            "4",
            "Bridge",
            externalIds = mapOf("kitsu" to "10", "mangaupdates" to "3"),
        )
        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(first, unrelated, other, bridge))
        merged.map { it.provider to it.providerId } shouldBe listOf("mal" to "1", "mal" to "2")
        merged.first().externalIds shouldBe mapOf(
            "mal" to "1",
            "kitsu" to "10",
            "bangumi" to "4",
            "mangaupdates" to "3",
        )
    }

    @Test
    fun `conflicting verified mapping never collapses distinct native works through a bridge`() {
        val first = CatalogItem("mal", "1", "Naruto", externalIds = mapOf("kitsu" to "shared"))
        val bridge = CatalogItem("kitsu", "shared", "Naruto", externalIds = mapOf("mal" to "2"))
        val sequel = CatalogItem("mal", "2", "Naruto Gaiden")
        val duplicate = first.copy(title = "NARUTO")
        val results = mergeCatalogItemsByVerifiedIdentity(listOf(first, bridge, sequel, duplicate))

        results.map { it.provider to it.providerId } shouldBe
            listOf("mal" to "1", "kitsu" to "shared", "mal" to "2")
        results.all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true
        mergeCatalogItemsByVerifiedIdentity(results) shouldBe results
    }

    @Test
    fun `native verified rating wins over corroborated rating for merged provider`() {
        val first = CatalogItem(
            "kitsu",
            "k1",
            "Naruto",
            externalIds = mapOf("mal" to "m1"),
            score = CatalogScore(
                provider = "mal",
                value = 5.0,
                identityEvidence = RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
            ),
        )
        val native = CatalogItem("mal", "m1", "Naruto", score = CatalogScore("mal", 8.0))

        mergeCatalogItemsByVerifiedIdentity(listOf(first, native)).single().scores.single() shouldBe native.score
    }

    @Test
    fun `verified crosswalk preserves complementary creators and precise publication evidence`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "35",
            title = "Naruto",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "11"),
            startDate = "1999",
            chapterCount = 700,
        )
        val mal = CatalogItem(
            provider = "mal",
            providerId = "11",
            title = "Naruto",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Kishimoto, Masashi"),
            startDate = "1999-09-21",
            volumeCount = 72,
        )
        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(kitsu, mal)).single()
        merged.authors shouldBe mal.authors
        merged.startDate shouldBe "1999-09-21"
        merged.chapterCount shouldBe 700
        merged.volumeCount shouldBe 72
        merged.providerId shouldBe "35"
        merged.externalIds["mal"] shouldBe "11"
    }
}
