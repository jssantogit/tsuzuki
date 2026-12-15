package tachiyomi.domain.tsuzuki.integration

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata

class CreatorAliasProviderTest {
    private val owner = IntegrationId("mangaupdates")
    private val metadata = ResolvedMetadata(
        authors = ProvenancedMetadata(listOf("Son Jeho"), owner, "42"),
        externalIds = mapOf(owner to "42"),
    )
    private val author = CatalogCreatorAliasEvidence(
        workExternalId = "42",
        creatorExternalId = "91",
        role = CreatorCreditRole.AUTHOR,
        creditedName = "Son Jeho",
        primaryName = "Son Jae-Ho",
        aliases = listOf("SON Jeho", "SON Je-Ho"),
    )

    @Test
    fun `published author aliases require work owner and role credit provenance`() = runTest {
        val provider = source(author)
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(provider)) shouldBe
            setOf("Son Jae-Ho", "SON Jeho", "SON Je-Ho")
        resolveVerifiedCreatorAliases(metadata, emptyMap(), listOf(provider)) shouldBe emptySet()
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "43"), listOf(provider)) shouldBe emptySet()
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(provider, provider)) shouldBe emptySet()
    }

    @Test
    fun `creator alias evidence cannot bridge a different work role person or credit name`() = runTest {
        val cases = listOf(
            author.copy(workExternalId = "43"),
            author.copy(creatorExternalId = ""),
            author.copy(role = CreatorCreditRole.ARTIST),
            author.copy(creditedName = "Different Creator"),
            author.copy(aliases = listOf("Unrelated Person")),
            author.copy(aliases = List(33) { "Alias $it" }),
        )
        for (entry in cases) {
            resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(source(entry))) shouldBe emptySet()
        }
    }

    @Test
    fun `competing people cannot donate aliases through a shared credit spelling`() = runTest {
        val rival = author.copy(creatorExternalId = "92", primaryName = "Other Person")
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(source(author, rival))) shouldBe
            emptySet()
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(source(rival, author))) shouldBe
            emptySet()
    }

    @Test
    fun `one person retains its roles but cannot bridge disjoint credit identities`() {
        val credits = listOf(
            CreatorCreditRole.AUTHOR to "Son Jeho",
            CreatorCreditRole.ARTIST to "Artist Name",
        )
        val artist = author.copy(
            creatorExternalId = "92",
            role = CreatorCreditRole.ARTIST,
            creditedName = "Artist Name",
            primaryName = "Artist Name",
            aliases = listOf("Artist Alias"),
        )
        val separate = verifiedCatalogCreatorAliasGroups("42", credits, listOf(author, artist))
        separate.map { it.creatorExternalId }.toSet() shouldBe setOf("91", "92")
        verifiedCatalogCreatorAliasGroups(
            "42",
            credits,
            listOf(author, artist.copy(creatorExternalId = "91")),
        ) shouldBe emptyList()
        val samePerson = artist.copy(
            creatorExternalId = "91",
            aliases = listOf("Son Jeho"),
        )
        val grouped = verifiedCatalogCreatorAliasGroups("42", credits, listOf(author, samePerson)).single()
        grouped.creatorExternalId shouldBe "91"
        grouped.credits.size shouldBe 2
    }

    @Test
    fun `a shared alias cannot connect two separately anchored people`() {
        val artist = author.copy(
            creatorExternalId = "92",
            role = CreatorCreditRole.ARTIST,
            creditedName = "Artist Name",
            primaryName = "Artist Name",
            aliases = listOf("SON Je-Ho"),
        )
        val credits = listOf(
            CreatorCreditRole.AUTHOR to "Son Jeho",
            CreatorCreditRole.ARTIST to "Artist Name",
        )
        verifiedCatalogCreatorAliasGroups("42", credits, listOf(author, artist)) shouldBe emptyList()
    }

    @Test
    fun `stalled author provider does not starve an independently verified artist alias`() = runTest {
        val artistOwner = IntegrationId("mal")
        val withArtist = metadata.copy(
            artists = ProvenancedMetadata(listOf("Artist Name"), artistOwner, "m1"),
            externalIds = mapOf(owner to "42", artistOwner to "m1"),
        )
        val stalled = object : CreatorAliasProvider {
            override val integrationId = owner
            override suspend fun getDetails(externalId: String): Result<CatalogItem> = error("Unused")
            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                delay(60_000)
                error("Stalled lookup must not finish")
            }
        }
        val artistProvider = object : CreatorAliasProvider {
            override val integrationId = artistOwner
            override suspend fun getDetails(externalId: String): Result<CatalogItem> = error("Unused")
            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                externalId shouldBe "m1"
                return Result.success(
                    listOf(
                        CatalogCreatorAliasEvidence(
                            workExternalId = "m1",
                            creatorExternalId = "a1",
                            role = CreatorCreditRole.ARTIST,
                            creditedName = "Artist Name",
                            primaryName = "Artist Name",
                            aliases = listOf("Artist Alias"),
                        ),
                    ),
                )
            }
        }
        val start = testScheduler.currentTime
        resolveVerifiedCreatorAliases(
            withArtist,
            withArtist.externalIds,
            listOf(stalled, artistProvider),
        ) shouldBe setOf("Artist Name", "Artist Alias")
        (testScheduler.currentTime - start) shouldBe 8_000L
    }

    @Test
    fun `AniList peer may extend a same role credit owned by another verified catalog`() = runTest {
        val peer = IntegrationId("anilist")
        val verified = mapOf(owner to "42", peer to "123")
        val canonical = metadata.copy(externalIds = verified, publicationOrigins = mapOf(owner to "KR"))
        val detail = CatalogItem(
            provider = "anilist",
            providerId = "123",
            title = "Work",
            authors = listOf("Son Jae-Ho"),
            artists = listOf("Other Artist"),
            country = "KR",
        )
        val native = author.copy(
            workExternalId = "123",
            creditedName = "Son Jae-Ho",
            aliases = listOf("Son Jeho", "손제호"),
        )
        fun peerSource(item: CatalogItem, vararg entries: CatalogCreatorAliasEvidence) = object : CreatorAliasProvider {
            override val integrationId = peer
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                externalId shouldBe "123"
                return Result.success(item)
            }

            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                externalId shouldBe "123"
                return Result.success(entries.toList())
            }
        }
        val source = peerSource(detail, native)
        resolveVerifiedCreatorAliases(canonical, verified, listOf(source)) shouldBe
            setOf("Son Jae-Ho", "Son Jeho", "손제호")
        resolveVerifiedCreatorAliases(canonical, mapOf(owner to "42"), listOf(source)) shouldBe emptySet()
        resolveVerifiedCreatorAliases(metadata, verified, listOf(source)) shouldBe emptySet()
        for (invalid in listOf(
            detail.copy(providerId = "456"),
            detail.copy(provider = "mal"),
            detail.copy(country = "JP"),
            detail.copy(identityConflict = true),
            detail.copy(externalIds = mapOf("mangaupdates" to "99")),
            detail.copy(authors = emptyList()),
        )) {
            resolveVerifiedCreatorAliases(canonical, verified, listOf(peerSource(invalid, native))) shouldBe emptySet()
        }
        val wrongRole = detail.copy(authors = emptyList(), artists = listOf("Son Jae-Ho"))
        resolveVerifiedCreatorAliases(
            canonical,
            verified,
            listOf(peerSource(wrongRole, native.copy(role = CreatorCreditRole.ARTIST))),
        ) shouldBe emptySet()
        resolveVerifiedCreatorAliases(
            canonical,
            verified,
            listOf(peerSource(detail, native.copy(aliases = listOf("Unrelated Name")))),
        ) shouldBe emptySet()
        resolveVerifiedCreatorAliases(
            canonical,
            verified,
            listOf(peerSource(detail, native, native.copy(creatorExternalId = "92"))),
        ) shouldBe emptySet()
    }

    @Test
    fun `AniList shares one staff lookup across its own role and another catalog role`() = runTest {
        val peer = IntegrationId("anilist")
        val verified = mapOf(owner to "42", peer to "123")
        val canonical = metadata.copy(
            artists = ProvenancedMetadata(listOf("Other Artist"), peer, "123"),
            externalIds = verified,
        )
        var staffCalls = 0
        var detailCalls = 0
        val source = object : CreatorAliasProvider {
            override val integrationId = peer
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                detailCalls++
                externalId shouldBe "123"
                return Result.success(
                    CatalogItem(
                        "anilist",
                        "123",
                        "Work",
                        authors = listOf("Son Jae-Ho"),
                        artists = listOf("Other Artist"),
                    ),
                )
            }

            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
                staffCalls++
                externalId shouldBe "123"
                return Result.success(
                    listOf(
                        author.copy(
                            workExternalId = "123",
                            creditedName = "Son Jae-Ho",
                            aliases = listOf("Son Jeho", "손제호"),
                        ),
                        CatalogCreatorAliasEvidence(
                            "123",
                            "92",
                            CreatorCreditRole.ARTIST,
                            "Other Artist",
                            "Other Artist",
                            listOf("Artist Alias"),
                        ),
                    ),
                )
            }
        }
        resolveVerifiedCreatorAliases(canonical, verified, listOf(source)) shouldBe
            setOf("Other Artist", "Artist Alias", "Son Jae-Ho", "Son Jeho", "손제호")
        staffCalls shouldBe 1
        detailCalls shouldBe 1
    }

    @Test
    fun `catalog failure supplies no fabricated aliases`() = runTest {
        val provider = object : CreatorAliasProvider {
            override val integrationId = owner
            override suspend fun getDetails(externalId: String): Result<CatalogItem> = error("Unused")
            override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> =
                Result.failure(IllegalStateException("Unavailable"))
        }
        resolveVerifiedCreatorAliases(metadata, mapOf(owner to "42"), listOf(provider)) shouldBe emptySet()
    }

    @Test
    fun `reviewed bibliographic alias requires exact independent catalog identity and role`() {
        val reference = ReviewedCreatorAliasReference(
            catalogOwner = owner,
            catalogWorkId = "42",
            role = CreatorCreditRole.AUTHOR,
            creditedName = "Son Jeho",
            creditUrl = "https://publisher.example/work/42",
            aliases = mapOf("Published Alias" to "https://library.example/book/123"),
        )
        val verified = mapOf(owner to "42")
        resolveReviewedCreatorAliases(metadata, verified, listOf(reference)) shouldBe setOf("Published Alias")
        resolveReviewedCreatorAliases(metadata, emptyMap(), listOf(reference)) shouldBe emptySet()
        for (invalid in listOf(
            reference.copy(catalogWorkId = "43"),
            reference.copy(role = CreatorCreditRole.ARTIST),
            reference.copy(creditedName = "Another Person"),
            reference.copy(aliases = mapOf("Fake" to "http://library.example/book/123")),
            reference.copy(aliases = mapOf("Fake" to "https://publisher.example/other")),
        )) {
            resolveReviewedCreatorAliases(metadata, verified, listOf(invalid)) shouldBe emptySet()
        }
    }

    private fun source(vararg entries: CatalogCreatorAliasEvidence) = object : CreatorAliasProvider {
        override val integrationId = owner
        override suspend fun getDetails(externalId: String): Result<CatalogItem> = error("Unused")
        override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
            externalId shouldBe "42"
            return Result.success(entries.toList())
        }
    }
}
