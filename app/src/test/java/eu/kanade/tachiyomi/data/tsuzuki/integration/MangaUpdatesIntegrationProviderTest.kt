package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesIntegrationApi
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesSearchWindow
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserLibraryApi
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserLibrarySnapshot
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserList
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserListEntry
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import kotlin.time.Instant

class MangaUpdatesIntegrationProviderTest {

    @Test
    fun `mangaupdates exposes account lists capability`() = runTest {
        val provider = MangaUpdatesIntegrationProvider.forTest(FakeMangaUpdatesIntegrationApi())

        (provider as Any is UserListProvider) shouldBe true
    }

    @Test
    fun `mangaupdates exposes creator aliases only through the exact native work ID`() = runTest {
        val alias = CatalogCreatorAliasEvidence(
            workExternalId = "42",
            creatorExternalId = "91",
            role = CreatorCreditRole.AUTHOR,
            creditedName = "KUBO Tite",
            primaryName = "KUBO Tite",
            aliases = listOf("Tite Kubo", "KUBO Taito"),
        )
        val api = FakeMangaUpdatesIntegrationApi(creatorAliasesById = mapOf(42L to listOf(alias)))
        val provider = MangaUpdatesIntegrationProvider.forTest(api)

        (provider as Any is CreatorAliasProvider) shouldBe true
        (provider as CreatorAliasProvider).creatorAliases("42").getOrThrow() shouldBe listOf(alias)
        api.creatorAliasRequests shouldContainExactly listOf(42L)

        (provider as CreatorAliasProvider).creatorAliases("not-a-number").isFailure shouldBe true
        api.creatorAliasRequests shouldContainExactly listOf(42L)
    }

    @Test
    fun `mangaupdates exposes native ratings capability`() = runTest {
        val provider = MangaUpdatesIntegrationProvider.forTest(
            FakeMangaUpdatesIntegrationApi(
                detailsById = mapOf(
                    42L to track(42, "Monster", 9.12),
                ),
            ),
        )

        (provider as Any is RatingsProvider) shouldBe true
        val rating = (provider as RatingsProvider).ratings("42").getOrThrow().single()

        rating.providerId shouldBe "mangaupdates"
        rating.label shouldBe "MangaUpdates"
        rating.value shouldBe 9.12
        rating.scaleMax shouldBe 10.0
    }

    @Test
    fun `mangaupdates can add an ephemeral rating without claiming cross-provider identity`() = runTest {
        val provider = MangaUpdatesIntegrationProvider.forTest(
            FakeMangaUpdatesIntegrationApi(
                searchResults = listOf(
                    track(42, "Star Embracing Swordmaster", 8.7).apply {
                        start_date = "2023"
                    },
                ),
            ),
        )

        val match = (provider as RatingsProvider).ratingFor(
            tachiyomi.domain.tsuzuki.catalog.model.CatalogItem(
                provider = "kitsu",
                providerId = "k1",
                title = "Star-Embracing Swordmaster",
                startDate = "2023-09-19",
            ),
        ).getOrThrow()

        match?.rating?.value shouldBe 8.7
        match?.verifiedIdentity shouldBe false
    }

    @Test
    fun `mangaupdates preserves provider lists and projects remote status into unified library`() = runTest {
        val addedAt = "2026-09-30T08:00:00Z"
        val provider = MangaUpdatesIntegrationProvider.forTest(
            api = FakeMangaUpdatesIntegrationApi(),
            userLibraryApi = FakeMangaUpdatesUserLibraryApi(
                MangaUpdatesUserLibrarySnapshot(
                    lists = listOf(
                        MangaUpdatesUserList(
                            id = 1,
                            title = "Wish List",
                            type = "wish",
                            custom = false,
                        ),
                        MangaUpdatesUserList(
                            id = 3,
                            title = "Unfinished List",
                            type = "unfinished",
                            custom = false,
                        ),
                        MangaUpdatesUserList(
                            id = 12,
                            title = "Favorites",
                            type = "read",
                            custom = true,
                        ),
                    ),
                    entries = listOf(
                        MangaUpdatesUserListEntry(
                            manga = track(42, "Solo Leveling", 9.1).apply {
                                publishing_type = "Manhwa"
                            },
                            listId = 12,
                            progress = 77.0,
                            score = 9.0,
                            addedAt = addedAt,
                        ),
                    ),
                ),
            ),
        )

        val snapshot = (provider as UserListProvider).fetchLibrary().getOrThrow()

        snapshot.lists.map { it.key } shouldBe listOf(
            "mangaupdates:list:1",
            "mangaupdates:list:3",
            "mangaupdates:list:12",
        )
        snapshot.lists.map { it.title } shouldBe listOf(
            "Wish List",
            "Unfinished List",
            "Favorites",
        )
        snapshot.lists.map { it.status } shouldBe listOf(
            LibraryStatus.PLANNING,
            LibraryStatus.DROPPED,
            LibraryStatus.READING,
        )
        snapshot.lists.map { it.selectionGroup } shouldBe listOf(
            "mangaupdates:status",
            "mangaupdates:status",
            "mangaupdates:list",
        )

        val entry = snapshot.entries.single()
        entry.item.provider shouldBe "mangaupdates"
        entry.item.providerId shouldBe "42"
        entry.item.format shouldBe CatalogItemFormat.MANHWA
        entry.listKeys shouldBe setOf("mangaupdates:list:12")
        entry.status shouldBe LibraryStatus.READING
        entry.remoteStatus shouldBe "read"
        entry.progress shouldBe 77.0
        entry.score shouldBe 9.0
        entry.listedAt shouldBe Instant.parse(addedAt).toEpochMilliseconds()
    }

    @Test
    fun `mangaupdates discovery uses weekly and reading-list rankings`() = runTest {
        val api = FakeMangaUpdatesIntegrationApi(
            discoveryResults = listOf(track(42, "Monster", 9.12)),
        )
        val provider = MangaUpdatesIntegrationProvider.forTest(api)

        (provider as Any is DiscoveryProvider) shouldBe true

        val trending = (provider as DiscoveryProvider).trending(0, 20).getOrThrow()
        val popular = provider.popular(20, 20).getOrThrow()
        val recent = provider.recentlyUpdated(0, 20).getOrThrow()

        trending.items.single().provider shouldBe "mangaupdates"
        trending.items.single().title shouldBe "Monster"
        popular.items.single().providerId shouldBe "42"
        recent.items shouldBe emptyList()

        api.discoveryRequests shouldContainExactly listOf(
            Triple("week_pos", 0, 20),
            Triple("list_reading", 20, 20),
        )
    }

    @Test
    fun `catalog search uses upstream pagination and total instead of truncated tracker search`() = runTest {
        val calls = mutableListOf<List<Any?>>()
        val api = object : MangaUpdatesIntegrationApi {
            override suspend fun search(query: String): List<TrackSearch> = error("Legacy search must not run")

            override suspend fun searchWindow(
                query: String,
                offset: Int,
                limit: Int,
                type: String?,
            ): MangaUpdatesSearchWindow {
                calls += listOf(query, offset, limit, type)
                val rows = (1L..51L).map { track(it, "Title $it", 8.0).apply { publishing_type = "Manhwa" } }
                return MangaUpdatesSearchWindow(rows.drop(offset).take(limit), rows.size)
            }

            override suspend fun discover(orderBy: String, offset: Int, limit: Int): List<TrackSearch> = emptyList()
            override suspend fun getMangaDetails(id: Long): TrackSearch = error("Not needed")
        }
        val provider = MangaUpdatesIntegrationProvider.forTest(api)
        val second = provider.search(
            CatalogQuery(query = "Title", format = CatalogItemFormat.MANHWA, offset = 25, limit = 25),
        ).getOrThrow()
        second.items.map { it.providerId } shouldBe (26..50).map(Int::toString)
        second.hasNextPage shouldBe true
        second.totalCount shouldBe 51
        val last = provider.search(
            CatalogQuery(query = "Title", format = CatalogItemFormat.MANHWA, offset = 50, limit = 25),
        ).getOrThrow()
        last.items.single().providerId shouldBe "51"
        last.hasNextPage shouldBe false
        provider.search(CatalogQuery(query = "Title", format = CatalogItemFormat.MANGA, offset = 0, limit = 25))
            .getOrThrow()
        calls shouldBe listOf(
            listOf("Title", 25, 25, "Manhwa"),
            listOf("Title", 50, 25, "Manhwa"),
            listOf("Title", 0, 25, "Manga"),
        )
    }

    private class FakeMangaUpdatesUserLibraryApi(
        private val snapshot: MangaUpdatesUserLibrarySnapshot,
    ) : MangaUpdatesUserLibraryApi {
        override suspend fun getUserLibrary(): MangaUpdatesUserLibrarySnapshot = snapshot
    }

    private class FakeMangaUpdatesIntegrationApi(
        private val discoveryResults: List<TrackSearch> = emptyList(),
        private val searchResults: List<TrackSearch> = emptyList(),
        private val detailsById: Map<Long, TrackSearch> = emptyMap(),
        private val creatorAliasesById: Map<Long, List<CatalogCreatorAliasEvidence>> = emptyMap(),
    ) : MangaUpdatesIntegrationApi {
        val discoveryRequests = mutableListOf<Triple<String, Int, Int>>()
        val creatorAliasRequests = mutableListOf<Long>()

        override suspend fun search(query: String): List<TrackSearch> = searchResults

        override suspend fun discover(
            orderBy: String,
            offset: Int,
            limit: Int,
        ): List<TrackSearch> {
            discoveryRequests += Triple(orderBy, offset, limit)
            return discoveryResults
        }

        override suspend fun getMangaDetails(id: Long): TrackSearch =
            detailsById[id] ?: error("Missing MangaUpdates fixture for id=$id")

        override suspend fun getVerifiedCreatorAliases(id: Long): List<CatalogCreatorAliasEvidence> {
            creatorAliasRequests += id
            return creatorAliasesById[id].orEmpty()
        }
    }

    private fun track(id: Long, title: String, score: Double): TrackSearch =
        TrackSearch.create(7L).apply {
            remote_id = id
            this.title = title
            this.score = score
            score_votes = 500
        }
}
