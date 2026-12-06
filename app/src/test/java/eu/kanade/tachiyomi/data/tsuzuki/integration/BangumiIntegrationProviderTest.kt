package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.data.track.bangumi.BangumiIntegrationApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiUserLibraryApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiUserListEntry
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.Instant

class BangumiIntegrationProviderTest {

    @Test
    fun `bangumi exposes account collection capability`() = runTest {
        val provider = BangumiIntegrationProvider.forTest(FakeBangumiIntegrationApi())

        (provider as Any is UserListProvider) shouldBe true
    }

    @Test
    fun `bangumi exposes creator aliases only through the exact native work ID`() = runTest {
        val alias = CatalogCreatorAliasEvidence(
            workExternalId = "3510",
            creatorExternalId = "290",
            role = tachiyomi.domain.tsuzuki.integration.CreatorCreditRole.AUTHOR,
            creditedName = "尾田栄一郎",
            primaryName = "尾田栄一郎",
            aliases = listOf("Oda Eiichirou"),
        )
        val api = FakeBangumiIntegrationApi(creatorAliasesById = mapOf(3510 to listOf(alias)))
        val provider = BangumiIntegrationProvider.forTest(api)

        (provider as Any is CreatorAliasProvider) shouldBe true
        (provider as CreatorAliasProvider).creatorAliases("3510").getOrThrow() shouldBe listOf(alias)
        api.creatorAliasRequests shouldContainExactly listOf(3510)

        (provider as CreatorAliasProvider).creatorAliases("not-a-number").isFailure shouldBe true
        api.creatorAliasRequests shouldContainExactly listOf(3510)
    }

    @Test
    fun `bangumi exposes native ratings capability`() = runTest {
        val provider = BangumiIntegrationProvider.forTest(
            FakeBangumiIntegrationApi(
                detailsById = mapOf(
                    99 to track(99, "Berserk", 8.9),
                ),
            ),
        )

        (provider as Any is RatingsProvider) shouldBe true
        val rating = (provider as RatingsProvider).ratings("99").getOrThrow().single()

        rating.providerId shouldBe "bangumi"
        rating.label shouldBe "Bangumi"
        rating.value shouldBe 8.9
        rating.scaleMax shouldBe 10.0
    }

    @Test
    fun `bangumi can add an ephemeral rating without claiming cross-provider identity`() = runTest {
        val provider = BangumiIntegrationProvider.forTest(
            FakeBangumiIntegrationApi(
                searchResults = listOf(
                    track(99, "Star Embracing Swordmaster", 8.1).apply {
                        start_date = "2023"
                    },
                ),
            ),
        )

        val match = (provider as RatingsProvider).ratingFor(
            tachiyomi.domain.tsuzuki.catalog.model.CatalogItem(
                provider = "mal",
                providerId = "123",
                title = "Star-Embracing Swordmaster",
                startDate = "2023-09-19",
            ),
        ).getOrThrow()

        match?.rating?.value shouldBe 8.1
        match?.verifiedIdentity shouldBe false
    }

    @Test
    fun `bangumi projects account collection statuses into unified library`() = runTest {
        val updatedAt = "2026-09-30T08:00:00+08:00"
        val manga = track(101, "Vagabond", 9.1).apply {
            publishing_type = "Manga"
        }
        val provider = BangumiIntegrationProvider.forTest(
            api = FakeBangumiIntegrationApi(),
            userLibraryApi = FakeBangumiUserLibraryApi(
                listOf(
                    BangumiUserListEntry(
                        manga = manga,
                        collectionType = 3,
                        progress = 77.0,
                        score = 9.0,
                        updatedAt = updatedAt,
                    ),
                ),
            ),
        )

        val snapshot = (provider as UserListProvider).fetchLibrary().getOrThrow()

        snapshot.lists.map { it.key } shouldBe listOf(
            "bangumi:status:wish",
            "bangumi:status:done",
            "bangumi:status:doing",
            "bangumi:status:on_hold",
            "bangumi:status:dropped",
        )

        val entry = snapshot.entries.single()
        entry.item.provider shouldBe "bangumi"
        entry.item.providerId shouldBe "101"
        entry.item.format shouldBe CatalogItemFormat.MANGA
        entry.listKeys shouldBe setOf("bangumi:status:doing")
        entry.status shouldBe LibraryStatus.READING
        entry.remoteStatus shouldBe "doing"
        entry.progress shouldBe 77.0
        entry.score shouldBe 9.0
        entry.listedAt shouldBe Instant.parse(updatedAt).toEpochMilliseconds()
    }

    @Test
    fun `bangumi discovery uses ranked manga browse`() = runTest {
        val api = FakeBangumiIntegrationApi(
            browseResults = listOf(track(99, "Berserk", 8.9)),
        )
        val provider = BangumiIntegrationProvider.forTest(api)

        (provider as Any is DiscoveryProvider) shouldBe true

        val popular = (provider as DiscoveryProvider).popular(0, 20).getOrThrow()
        val trending = provider.trending(0, 20).getOrThrow()
        val recent = provider.recentlyUpdated(0, 20).getOrThrow()

        popular.items.single().provider shouldBe "bangumi"
        popular.items.single().title shouldBe "Berserk"
        trending.items shouldBe emptyList()
        recent.items shouldBe emptyList()

        api.browseRequests shouldContainExactly listOf(Triple("rank", 0, 20))
    }

    @Test
    fun `catalog timeout opens cooldown and successful calls recover after expiry`() = runTest {
        var now = 0L
        var calls = 0
        val api = FakeBangumiIntegrationApi(
            searchAction = {
                calls++
                if (calls == 1) delay(30_000L)
                listOf(track(99, "Berserk", 8.9))
            },
        )
        val provider = BangumiIntegrationProvider.forTest(api, monotonicMillis = { now })
        val query = CatalogQuery(query = "Berserk")

        (provider.search(query).exceptionOrNull() is SocketTimeoutException) shouldBe true
        (provider.ratingFor(CatalogItem("mal", "1", "Berserk")).exceptionOrNull() is IOException) shouldBe true
        provider.popular(0, 20).isFailure shouldBe true
        api.browseRequests shouldBe emptyList()
        calls shouldBe 1

        now = 45_000L
        provider.search(query).getOrThrow().items.single().title shouldBe "Berserk"
        calls shouldBe 2
    }

    @Test
    fun `empty search does not open cooldown`() = runTest {
        var calls = 0
        val api = FakeBangumiIntegrationApi(
            searchAction = {
                calls++
                emptyList()
            },
        )
        val provider = BangumiIntegrationProvider.forTest(api, monotonicMillis = { 0L })
        val query = CatalogQuery(query = "Berserk")

        provider.search(query).getOrThrow().items shouldBe emptyList()
        provider.search(query).getOrThrow().items shouldBe emptyList()
        calls shouldBe 2
    }

    private class FakeBangumiUserLibraryApi(
        private val entries: List<BangumiUserListEntry>,
    ) : BangumiUserLibraryApi {
        override suspend fun getUserLibrary(): List<BangumiUserListEntry> = entries
    }

    private class FakeBangumiIntegrationApi(
        private val browseResults: List<TrackSearch> = emptyList(),
        private val searchResults: List<TrackSearch> = emptyList(),
        private val detailsById: Map<Int, TrackSearch> = emptyMap(),
        private val creatorAliasesById: Map<Int, List<CatalogCreatorAliasEvidence>> = emptyMap(),
        private val searchAction: (suspend () -> List<TrackSearch>)? = null,
    ) : BangumiIntegrationApi {
        val browseRequests = mutableListOf<Triple<String, Int, Int>>()
        val creatorAliasRequests = mutableListOf<Int>()

        override suspend fun search(query: String): List<TrackSearch> = searchAction?.invoke() ?: searchResults

        override suspend fun browse(
            sort: String,
            offset: Int,
            limit: Int,
        ): List<TrackSearch> {
            browseRequests += Triple(sort, offset, limit)
            return browseResults
        }

        override suspend fun getMangaDetails(id: Int): TrackSearch =
            detailsById[id] ?: error("Missing Bangumi fixture for id=$id")

        override suspend fun getCreatorAliases(id: Int): List<CatalogCreatorAliasEvidence> {
            creatorAliasRequests += id
            return creatorAliasesById[id].orEmpty()
        }
    }

    private fun track(id: Long, title: String, score: Double): TrackSearch =
        TrackSearch.create(5L).apply {
            remote_id = id
            this.title = title
            this.score = score
            score_votes = 300
        }
}
