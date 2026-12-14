package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicMangaCredits
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicMangaTitles
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicStaffConnection
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicStaffPageInfo
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserLibraryApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserListEntry
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuManga
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaPoster
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaPosters
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaff
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffData
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffPerson
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaTitles
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.data.tsuzuki.kitsu.KitsuCatalogProvider
import tachiyomi.data.tsuzuki.kitsu.client.KitsuClient
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuGenreResponse
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaAttributes
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaResource
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaResponse
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingAttributes
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingItemRelationship
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingRelationships
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingResource
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuResourceIdentifier
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuSingleMangaResponse
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuTitles
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import kotlin.time.Instant

class KitsuIntegrationProviderTest {

    @Test
    fun `kitsu search exposes chapter count but does not create chapter evidence`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(
                        KitsuMangaResponse(
                            data = listOf(
                                KitsuMangaResource(
                                    id = "kitsu-1",
                                    type = "manga",
                                    attributes = KitsuMangaAttributes(
                                        canonicalTitle = "Dandadan",
                                        chapterCount = 205,
                                    ),
                                ),
                            ),
                            included = listOf(
                                KitsuMappingResource(
                                    id = "mapping-1",
                                    type = "mappings",
                                    attributes = KitsuMappingAttributes(
                                        externalSite = "myanimelist/manga",
                                        externalId = "57325",
                                    ),
                                    relationships = KitsuMappingRelationships(
                                        item = KitsuMappingItemRelationship(
                                            data = KitsuResourceIdentifier(
                                                type = "manga",
                                                id = "kitsu-1",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val page = provider.search(CatalogQuery(query = "Dandadan")).getOrThrow()

        page.items.single().chapterCount shouldBe 205
        page.items.single().externalIds shouldBe mapOf("mal" to "57325")
        (provider as Any is ChapterEvidenceProvider) shouldBe false
    }

    @Test
    fun `kitsu reads MAL mapping from live JSON API relationship linkage`() = runTest {
        val response = Json {
            ignoreUnknownKeys = true
        }.decodeFromString<KitsuMangaResponse>(
            """
            {
              "data": [
                {
                  "id": "kitsu-one-piece",
                  "type": "manga",
                  "attributes": {
                    "canonicalTitle": "One Piece",
                    "averageRating": "85.08"
                  },
                  "relationships": {
                    "mappings": {
                      "data": [
                        {
                          "type": "mappings",
                          "id": "mapping-one-piece"
                        }
                      ]
                    }
                  }
                }
              ],
              "included": [
                {
                  "id": "mapping-one-piece",
                  "type": "mappings",
                  "attributes": {
                    "externalSite": "myanimelist/manga",
                    "externalId": "13"
                  }
                }
              ]
            }
            """.trimIndent(),
        )
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(response),
                ),
            ),
        )

        val page = provider.search(CatalogQuery(query = "One Piece")).getOrThrow()

        page.items.single().externalIds shouldBe mapOf("mal" to "13")
    }

    @Test
    fun `kitsu resolves MAL catalog work only through exact published mapping`() = runTest {
        val fakeClient = FakeKitsuClient(
            searchResult = Result.success(
                KitsuMangaResponse(
                    data = listOf(
                        KitsuMangaResource(
                            id = "kitsu-one-piece",
                            type = "manga",
                            attributes = KitsuMangaAttributes(
                                canonicalTitle = "One Piece",
                                averageRating = "85.08",
                            ),
                        ),
                    ),
                    included = listOf(
                        KitsuMappingResource(
                            id = "mapping-one-piece",
                            type = "mappings",
                            attributes = KitsuMappingAttributes(
                                externalSite = "myanimelist/manga",
                                externalId = "13",
                            ),
                            relationships = KitsuMappingRelationships(
                                item = KitsuMappingItemRelationship(
                                    data = KitsuResourceIdentifier(
                                        type = "manga",
                                        id = "kitsu-one-piece",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val provider = KitsuIntegrationProvider(KitsuCatalogProvider(fakeClient))

        val identities = (provider as RatingsProvider).resolveExternalIds(
            CatalogItem(
                provider = "mal",
                providerId = "13",
                title = "One Piece",
            ),
        ).getOrThrow()

        identities shouldBe mapOf(
            "kitsu" to "kitsu-one-piece",
            "mal" to "13",
        )
        fakeClient.lastSearchSort shouldBe null
    }

    @Test
    fun `kitsu preserves all published catalog mappings and rejects contradictory owner links`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(publishedCrosswalkResponse()),
                ),
            ),
        )

        val items = provider.search(CatalogQuery(query = "bibliography")).getOrThrow()
            .items.associateBy { it.providerId }

        items.getValue("35659").externalIds shouldBe mapOf(
            "mal" to "87844",
            "anilist" to "94490",
        )
        items.getValue("54378").externalIds shouldBe mapOf(
            "anilist" to "107966",
            "mangaupdates" to "623698779",
        )
        items.getValue("39698").externalIds shouldBe mapOf(
            "mal" to "104937",
            "anilist" to "98808",
        )
        items.getValue("40691").externalIds shouldBe mapOf(
            "anilist" to "101176",
            "mangaupdates" to "2054133081",
        )
    }

    @Test
    fun `kitsu resolves AniList and MangaUpdates identities only through published mappings`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(publishedCrosswalkResponse()),
                ),
            ),
        )

        provider.resolveExternalIds(
            CatalogItem(
                provider = "mangaupdates",
                providerId = "623698779",
                title = "My Wife is a Demon Queen",
            ),
        ).getOrThrow() shouldBe mapOf(
            "kitsu" to "54378",
            "anilist" to "107966",
            "mangaupdates" to "623698779",
        )

        provider.resolveExternalIds(
            CatalogItem(
                provider = "anilist",
                providerId = "101176",
                title = "A Man and His Cat",
            ),
        ).getOrThrow() shouldBe mapOf(
            "kitsu" to "40691",
            "anilist" to "101176",
            "mangaupdates" to "2054133081",
        )

        provider.resolveExternalIds(
            CatalogItem(
                provider = "mangaupdates",
                providerId = "999999",
                title = "My Wife is a Demon Queen",
            ),
        ).getOrThrow() shouldBe emptyMap()

        val rating = provider.ratingFor(
            CatalogItem(
                provider = "anilist",
                providerId = "101176",
                title = "A Man and His Cat",
            ),
        ).getOrThrow()
        rating?.externalId shouldBe "40691"
        rating?.verifiedIdentity shouldBe true
    }

    @Test
    fun `kitsu cannot resolve a legacy decimal MangaUpdates mapping as a native ID`() = runTest {
        val response = publishedCrosswalkResponse()
        val legacy = response.copy(
            included = response.included.map { mapping ->
                if (mapping.id == "wife-mu") {
                    mapping.copy(attributes = mapping.attributes.copy(externalId = "152873"))
                } else {
                    mapping
                }
            },
        )
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(FakeKitsuClient(searchResult = Result.success(legacy))),
        )
        val item = provider.search(CatalogQuery(query = "bibliography")).getOrThrow()
            .items.single { it.providerId == "54378" }
        item.externalIds shouldBe mapOf("anilist" to "107966")
        provider.resolveExternalIds(
            CatalogItem(provider = "mangaupdates", providerId = "152873", title = item.title),
        ).getOrThrow() shouldBe emptyMap()
    }

    @Test
    fun `kitsu rejects a shared published bridge when another published identity contradicts it`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(FakeKitsuClient(searchResult = Result.success(publishedCrosswalkResponse()))),
        )
        val contradictory = CatalogItem(
            provider = "anilist",
            providerId = "101176",
            title = "A Man and His Cat",
            externalIds = mapOf("mangaupdates" to "999999"),
        )

        provider.resolveExternalIds(contradictory).getOrThrow() shouldBe emptyMap()
        provider.ratingFor(contradictory).getOrThrow() shouldBe null
        provider.resolveExternalIds(
            contradictory.copy(externalIds = mapOf("anilist" to "94490")),
        ).getOrThrow() shouldBe emptyMap()
    }

    @Test
    fun `kitsu exact details cannot overwrite previously published identities or verify foreign ratings`() = runTest {
        val response = publishedCrosswalkResponse()
        val cat = response.data.single { it.id == "40691" }
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(response),
                    detailResult = Result.success(KitsuSingleMangaResponse(data = cat, included = response.included)),
                ),
            ),
        )
        val contradictory = CatalogItem(
            provider = "anilist",
            providerId = "94490",
            title = "The Fable",
            externalIds = mapOf("kitsu" to "40691"),
        )
        provider.resolveExternalIds(contradictory).getOrThrow() shouldBe emptyMap()
        provider.ratingFor(contradictory).getOrThrow() shouldBe null
        (provider.ratings("35659").exceptionOrNull() is CatalogError.SerializationError) shouldBe true
    }

    @Test
    fun `kitsu refuses crosswalk and rating resolution for identity conflicted items`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(publishedCrosswalkResponse()),
                ),
            ),
        )
        val conflicted = CatalogItem(
            provider = "mal",
            providerId = "87844",
            title = "My Wife is a Demon Queen",
            hasIdentityConflict = true,
        )

        provider.resolveExternalIds(conflicted).getOrThrow() shouldBe emptyMap()
        provider.ratingFor(conflicted).getOrThrow() shouldBe null
    }

    @Test
    fun `kitsu omits ambiguous published mappings for the same provider`() = runTest {
        val response = Json { ignoreUnknownKeys = true }.decodeFromString<KitsuMangaResponse>(
            """
            {
              "data": [
                {
                  "id": "ambiguous",
                  "type": "manga",
                  "attributes": { "canonicalTitle": "Ambiguous" },
                  "relationships": {
                    "mappings": {
                      "data": [
                        { "type": "mappings", "id": "anilist-one" },
                        { "type": "mappings", "id": "anilist-two" }
                      ]
                    }
                  }
                }
              ],
              "included": [
                {
                  "id": "anilist-one",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "101" }
                },
                {
                  "id": "anilist-two",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "102" }
                }
              ]
            }
            """.trimIndent(),
        )
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(searchResult = Result.success(response)),
            ),
        )

        provider.search(CatalogQuery(query = "Ambiguous")).getOrThrow()
            .items.single().externalIds shouldBe emptyMap()
    }

    @Test
    fun `kitsu resolves missing MAL mapping from exact Kitsu details`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                    detailResult = Result.success(
                        KitsuSingleMangaResponse(
                            data = KitsuMangaResource(
                                id = "kitsu-one-piece",
                                type = "manga",
                                attributes = KitsuMangaAttributes(
                                    canonicalTitle = "One Piece",
                                    averageRating = "85.08",
                                ),
                            ),
                            included = listOf(
                                KitsuMappingResource(
                                    id = "mapping-one-piece",
                                    type = "mappings",
                                    attributes = KitsuMappingAttributes(
                                        externalSite = "myanimelist/manga",
                                        externalId = "13",
                                    ),
                                    relationships = KitsuMappingRelationships(
                                        item = KitsuMappingItemRelationship(
                                            data = KitsuResourceIdentifier(
                                                type = "manga",
                                                id = "kitsu-one-piece",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val identities = (provider as RatingsProvider).resolveExternalIds(
            CatalogItem(
                provider = "kitsu",
                providerId = "kitsu-one-piece",
                title = "One Piece",
            ),
        ).getOrThrow()

        identities shouldBe mapOf(
            "kitsu" to "kitsu-one-piece",
            "mal" to "13",
        )
    }

    @Test
    fun `kitsu recovers missing MAL bridge only as an ephemeral rating match`() = runTest {
        val fakeClient = FakeKitsuClient(
            searchResult = Result.success(
                KitsuMangaResponse(
                    data = listOf(
                        KitsuMangaResource(
                            id = "kitsu-star",
                            type = "manga",
                            attributes = KitsuMangaAttributes(
                                canonicalTitle = "Star Embracing Swordmaster",
                                averageRating = "79.88",
                                startDate = "2023-09-19",
                            ),
                        ),
                    ),
                ),
            ),
        )
        val provider = KitsuIntegrationProvider(KitsuCatalogProvider(fakeClient))

        val match = (provider as RatingsProvider).ratingFor(
            CatalogItem(
                provider = "mal",
                providerId = "123",
                title = "Star-Embracing Swordmaster",
                startDate = "2023-09-19",
            ),
        ).getOrThrow()

        match?.rating?.value shouldBe 79.88
        match?.verifiedIdentity shouldBe false
        fakeClient.lastSearchSort shouldBe null
    }

    @Test
    fun `kitsu public credits require exact native id format and terminal staff page, not title equality`() = runTest {
        val detail = KitsuSingleMangaResponse(
            data = KitsuMangaResource(
                id = "42",
                type = "manga",
                attributes = KitsuMangaAttributes(
                    canonicalTitle = "Work",
                    subtype = "manga",
                    titles = KitsuTitles(en = "Published alternative"),
                ),
            ),
        )
        val staff = KitsuPublicStaffConnection(
            nodes = listOf(
                KitsuMangaStaff("Story", KitsuMangaStaffPerson("Author")),
                KitsuMangaStaff("Art", KitsuMangaStaffPerson("Artist")),
                KitsuMangaStaff("Cover Art", KitsuMangaStaffPerson("Cover contributor")),
            ),
            pageInfo = KitsuPublicStaffPageInfo(false),
        )
        val verified = KitsuPublicMangaCredits("42", "MANGA", staff, KitsuPublicMangaTitles("Work"))
        suspend fun detailWith(
            credits: KitsuPublicMangaCredits?,
            delayMillis: Long = 0,
            failure: Throwable? = null,
        ): CatalogItem {
            val provider = KitsuIntegrationProvider.forTest(
                delegate = KitsuCatalogProvider(
                    FakeKitsuClient(
                        searchResult = Result.success(KitsuMangaResponse()),
                        detailResult = Result.success(detail),
                    ),
                ),
                userLibraryApi = object : KitsuUserLibraryApi {
                    override suspend fun getUserMangaList(): List<KitsuUserListEntry> = emptyList()
                },
                publicCreatorApi = KitsuPublicCreatorApi { id ->
                    id shouldBe "42"
                    delay(delayMillis)
                    failure?.let { throw it }
                    credits
                },
            )
            return provider.getDetails("42").getOrThrow()
        }
        val accepted = detailWith(verified)
        accepted.authors shouldBe listOf("Author")
        accepted.artists shouldBe listOf("Artist")
        val nativeAuthor = CatalogItem(
            provider = "kitsu",
            providerId = "42",
            title = "Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Author"),
        )
        shouldFetchKitsuPublicCreatorCredits(nativeAuthor) shouldBe true
        val authorPreserved = mergeKitsuPublicCreatorCredits(nativeAuthor, "42", verified)
        authorPreserved.authors shouldBe listOf("Author")
        authorPreserved.artists shouldBe listOf("Artist")
        val romanizedNative = nativeAuthor.copy(authors = listOf("Xian Zhe Xu"))
        val romanizedPublic = verified.copy(
            staff = verified.staff.copy(
                nodes = listOf(
                    KitsuMangaStaff("Story", KitsuMangaStaffPerson("Xu Xian Zhe")),
                    KitsuMangaStaff("Art", KitsuMangaStaffPerson("Artist")),
                ),
            ),
        )
        val romanizedMerged = mergeKitsuPublicCreatorCredits(romanizedNative, "42", romanizedPublic)
        romanizedMerged.authors shouldBe listOf("Xian Zhe Xu")
        romanizedMerged.artists shouldBe listOf("Artist")
        val nativeArtist = nativeAuthor.copy(authors = emptyList(), artists = listOf("Artist"))
        shouldFetchKitsuPublicCreatorCredits(nativeArtist) shouldBe true
        val artistPreserved = mergeKitsuPublicCreatorCredits(nativeArtist, "42", verified)
        artistPreserved.authors shouldBe listOf("Author")
        artistPreserved.artists shouldBe listOf("Artist")
        val conflicting = nativeAuthor.copy(authors = listOf("Different Author"))
        mergeKitsuPublicCreatorCredits(conflicting, "42", verified) shouldBe conflicting
        shouldFetchKitsuPublicCreatorCredits(authorPreserved.copy(artists = listOf("Artist"))) shouldBe false
        val authorRole = staff.copy(nodes = listOf(KitsuMangaStaff("Author", KitsuMangaStaffPerson("Writer"))))
        detailWith(verified.copy(staff = authorRole)).authors shouldBe listOf("Writer")
        val artistRole = staff.copy(nodes = listOf(KitsuMangaStaff("Artist", KitsuMangaStaffPerson("Illustrator"))))
        detailWith(verified.copy(staff = artistRole)).artists shouldBe listOf("Illustrator")
        detailWith(verified.copy(id = "43")).authors shouldBe emptyList()
        detailWith(verified.copy(subtype = "NOVEL")).artists shouldBe emptyList()
        detailWith(verified.copy(staff = staff.copy(pageInfo = KitsuPublicStaffPageInfo(true))))
            .authors shouldBe emptyList()
        detailWith(verified.copy(titles = KitsuPublicMangaTitles("Published alternative")))
            .authors shouldBe listOf("Author")
        detailWith(verified.copy(titles = null)).authors shouldBe emptyList()
        detailWith(verified.copy(titles = KitsuPublicMangaTitles("Another work"))).artists shouldBe listOf("Artist")
        detailWith(null).authors shouldBe emptyList()
        val failedFallback = detailWith(
            credits = null,
            failure = IllegalStateException("optional creator endpoint unavailable"),
        )
        failedFallback.providerId shouldBe "42"
        failedFallback.title shouldBe "Work"
        failedFallback.format shouldBe CatalogItemFormat.MANGA
        failedFallback.authors shouldBe emptyList()
        failedFallback.artists shouldBe emptyList()

        val timedOut = detailWith(verified, delayMillis = 60_000)
        timedOut.providerId shouldBe "42"
        timedOut.title shouldBe "Work"
        timedOut.format shouldBe CatalogItemFormat.MANGA
        timedOut.authors shouldBe emptyList()
        timedOut.artists shouldBe emptyList()
    }

    @Test
    fun `kitsu exposes account library capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
        )

        (provider as Any is UserListProvider) shouldBe true
    }

    @Test
    fun `kitsu projects remote statuses formats and timestamps into unified library`() = runTest {
        val updatedAt = "2026-09-30T08:00:00Z"
        val provider = KitsuIntegrationProvider.forTest(
            delegate = KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
            userLibraryApi = FakeKitsuUserLibraryApi(
                listOf(
                    KitsuUserListEntry(
                        manga = KitsuManga(
                            id = "42",
                            titles = KitsuMangaTitles(preferred = "Solo Leveling"),
                            chapterCount = 200,
                            staff = KitsuMangaStaffData(nodes = emptyList()),
                            posterImage = KitsuMangaPosters(
                                views = listOf(
                                    KitsuMangaPoster(
                                        name = "small",
                                        url = "",
                                    ),
                                ),
                                original = KitsuMangaPoster(
                                    name = "original",
                                    url = "https://example.com/solo.jpg",
                                ),
                            ),
                            description = mapOf("en" to "Hunters and gates."),
                            status = "FINISHED",
                            subtype = "MANHWA",
                            startDate = "2018-03-04",
                            endDate = "2021-12-29",
                            slug = "solo-leveling",
                            averageRating = 84.5,
                        ),
                        status = "PLANNED",
                        progress = 12.0,
                        score = 18.0,
                        updatedAt = updatedAt,
                    ),
                ),
            ),
        )

        val snapshot = (provider as UserListProvider).fetchLibrary().getOrThrow()
        snapshot.lists.map { it.key } shouldBe listOf(
            "kitsu:status:current",
            "kitsu:status:planned",
            "kitsu:status:completed",
            "kitsu:status:on_hold",
            "kitsu:status:dropped",
        )

        val entry = snapshot.entries.single()
        entry.item.provider shouldBe "kitsu"
        entry.item.providerId shouldBe "42"
        entry.item.format shouldBe CatalogItemFormat.MANHWA
        entry.item.score?.value shouldBe 84.5
        entry.item.score?.maxValue shouldBe 100.0
        entry.item.coverUrl shouldBe "https://example.com/solo.jpg"
        entry.listKeys shouldBe setOf("kitsu:status:planned")
        entry.status shouldBe LibraryStatus.PLANNING
        entry.remoteStatus shouldBe "planned"
        entry.progress shouldBe 12.0
        entry.score shouldBe 18.0
        entry.listedAt shouldBe Instant.parse(updatedAt).toEpochMilliseconds()
    }

    @Test
    fun `kitsu exposes provider specific rating capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                    detailResult = Result.success(
                        KitsuSingleMangaResponse(
                            data = KitsuMangaResource(
                                id = "1234",
                                type = "manga",
                                attributes = KitsuMangaAttributes(
                                    canonicalTitle = "Berserk",
                                    averageRating = "84.51",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        (provider as Any is RatingsProvider) shouldBe true
        val rating = (provider as RatingsProvider).ratings("1234").getOrThrow().single()
        rating.providerId shouldBe "kitsu"
        rating.label shouldBe "Kitsu"
        rating.value shouldBe 84.51
        rating.scaleMax shouldBe 100.0
    }

    // Synthetic modern MangaUpdates slugs; these are not claims about the real works.
    private fun publishedCrosswalkResponse(): KitsuMangaResponse =
        Json { ignoreUnknownKeys = true }.decodeFromString(
            """
            {
              "data": [
                {
                  "id": "35659",
                  "type": "manga",
                  "attributes": { "canonicalTitle": "The Fable", "averageRating": "83.05" },
                  "relationships": {
                    "mappings": {
                      "data": [
                        { "type": "mappings", "id": "fable-mal" },
                        { "type": "mappings", "id": "fable-anilist" }
                      ]
                    }
                  }
                },
                {
                  "id": "54378",
                  "type": "manga",
                  "attributes": { "canonicalTitle": "My Wife is a Demon Queen" },
                  "relationships": {
                    "mappings": {
                      "data": [
                        { "type": "mappings", "id": "wife-anilist" },
                        { "type": "mappings", "id": "wife-mu" },
                        { "type": "mappings", "id": "wrong-mal" }
                      ]
                    }
                  }
                },
                {
                  "id": "39698",
                  "type": "manga",
                  "attributes": { "canonicalTitle": "Kuai Ba Wo Ge Dai Zou" },
                  "relationships": {
                    "mappings": {
                      "data": [
                        { "type": "mappings", "id": "brother-mal" },
                        { "type": "mappings", "id": "brother-anilist" }
                      ]
                    }
                  }
                },
                {
                  "id": "40691",
                  "type": "manga",
                  "attributes": { "canonicalTitle": "Ojisama to Neko", "averageRating": "82.08" },
                  "relationships": {
                    "mappings": {
                      "data": [
                        { "type": "mappings", "id": "cat-anilist" },
                        { "type": "mappings", "id": "cat-mu" }
                      ]
                    }
                  }
                }
              ],
              "included": [
                {
                  "id": "fable-mal",
                  "type": "mappings",
                  "attributes": { "externalSite": "myanimelist/manga", "externalId": "87844" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "35659" } } }
                },
                {
                  "id": "fable-anilist",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "94490" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "35659" } } }
                },
                {
                  "id": "wife-anilist",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "107966" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "54378" } } }
                },
                {
                  "id": "wife-mu",
                  "type": "mappings",
                  "attributes": { "externalSite": "mangaupdates", "externalId": "abc123" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "54378" } } }
                },
                {
                  "id": "wrong-mal",
                  "type": "mappings",
                  "attributes": { "externalSite": "myanimelist/manga", "externalId": "87844" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "35659" } } }
                },
                {
                  "id": "brother-mal",
                  "type": "mappings",
                  "attributes": { "externalSite": "myanimelist/manga", "externalId": "104937" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "39698" } } }
                },
                {
                  "id": "brother-anilist",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "98808" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "39698" } } }
                },
                {
                  "id": "cat-anilist",
                  "type": "mappings",
                  "attributes": { "externalSite": "anilist/manga", "externalId": "101176" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "40691" } } }
                },
                {
                  "id": "cat-mu",
                  "type": "mappings",
                  "attributes": { "externalSite": "mangaupdates", "externalId": "xyz789" },
                  "relationships": { "item": { "data": { "type": "manga", "id": "40691" } } }
                }
              ]
            }
            """.trimIndent(),
        )

    private class FakeKitsuUserLibraryApi(
        private val entries: List<KitsuUserListEntry>,
    ) : KitsuUserLibraryApi {
        override suspend fun getUserMangaList(): List<KitsuUserListEntry> = entries
    }

    private class FakeKitsuClient(
        private val searchResult: Result<KitsuMangaResponse>,
        private val detailResult: Result<KitsuSingleMangaResponse> =
            Result.failure(CatalogError.ItemNotFound("missing")),
    ) : KitsuClient {

        var lastSearchSort: String? = null

        override suspend fun searchManga(
            query: String?,
            offset: Int,
            limit: Int,
            sort: String?,
            status: String?,
            genres: List<String>,
            subtype: String?,
        ): Result<KitsuMangaResponse> {
            lastSearchSort = sort
            return searchResult
        }

        override suspend fun getGenres(query: String?): Result<KitsuGenreResponse> =
            Result.success(KitsuGenreResponse())

        override suspend fun getTrendingManga(limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getPopularManga(offset: Int, limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getMangaDetails(kitsuId: String): Result<KitsuSingleMangaResponse> =
            detailResult
    }
}
