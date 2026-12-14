package tachiyomi.domain.tsuzuki.interactor

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository

class MaterializeCanonicalTitleTest {

    @Test
    fun `catalog materialization reuses title with same provider identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val interactor = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "generated-id" },
            clock = { 100L },
        )

        val first = interactor.fromCatalog(
            displayTitle = "Berserk",
            provider = "kitsu",
            externalId = "123",
        )
        val second = interactor.fromCatalog(
            displayTitle = "Berserk",
            provider = "kitsu",
            externalId = "123",
        )

        first.id shouldBe "generated-id"
        second.id shouldBe first.id
        repository.titles.size shouldBe 1
    }

    @Test
    fun `verified mapped identity reuses existing canonical title and links primary provider`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val existing = CanonicalTitle(
            id = "existing-mal",
            displayTitle = "One Piece",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 50L,
            updatedAt = 50L,
        )
        repository.insert(existing)
        repository.addExternalIdentity(
            ExternalIdentity(
                canonicalTitleId = existing.id,
                provider = "mal",
                externalId = "13",
                verified = true,
                createdAt = 50L,
            ),
        )
        val interactor = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "should-not-be-used" },
            clock = { 100L },
        )

        val result = interactor.fromCatalog(
            displayTitle = "One Piece",
            provider = "kitsu",
            externalId = "12",
            externalIds = mapOf("mal" to "13"),
        )

        result.id shouldBe "existing-mal"
        repository.titles.size shouldBe 1
        repository.identities
            .map { it.provider to it.externalId }
            .toSet() shouldBe setOf("mal" to "13", "kitsu" to "12")
    }

    @Test
    fun `crosswalk spanning existing works never attaches the unowned remainder`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var next = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++next}" }, { 100L })
        val first = interactor.fromCatalog("First", "mal", "1")
        val second = interactor.fromCatalog("Second", "kitsu", "2")

        interactor.fromCatalog(
            "First",
            "mal",
            "1",
            mapOf("kitsu" to "2", "anilist" to "3"),
        ) shouldBe first
        repository.getExternalIdentities(first.id).map { it.provider to it.externalId } shouldBe
            listOf("mal" to "1")
        repository.getExternalIdentities(second.id).map { it.provider to it.externalId } shouldBe
            listOf("kitsu" to "2")
        repository.getByExternalIdentity("anilist", "3") shouldBe null

        val third = interactor.fromCatalog(
            "Ambiguous",
            "mangaupdates",
            "4",
            mapOf("mal" to "1", "kitsu" to "2", "anilist" to "3"),
        )
        repository.getExternalIdentities(third.id).map { it.provider to it.externalId } shouldBe
            listOf("mangaupdates" to "4")
        repository.getByExternalIdentity("anilist", "3") shouldBe null
    }

    @Test
    fun `existing provider identity cannot be replaced or duplicated by later crosswalk`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var next = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++next}" }, { 100L })
        val first = interactor.fromCatalog("Original", "mal", "1", mapOf("kitsu" to "2"))
        val different = interactor.fromCatalog("Other", "mal", "99", mapOf("kitsu" to "2"))

        (first.id == different.id) shouldBe false
        repository.getExternalIdentities(first.id).map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1", "kitsu" to "2")
        repository.getExternalIdentities(different.id).map { it.provider to it.externalId } shouldBe
            listOf("mal" to "99")
    }

    @Test
    fun `self contradictory or unverified mappings cannot claim a new catalog identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var next = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++next}" }, { 100L })
        val first = interactor.fromCatalog("Native", "mal", "1", mapOf("mal" to "99", "kitsu" to "2"))
        repository.getExternalIdentities(first.id).map { it.provider to it.externalId } shouldBe
            listOf("mal" to "1")
        repository.addExternalIdentity(ExternalIdentity(first.id, "kitsu", "2", false, 100L))
        val second = interactor.fromCatalog("Other", "bangumi", "3", mapOf("kitsu" to "2"))
        (second.id == first.id) shouldBe false
        repository.getExternalIdentities(second.id).map { it.provider to it.externalId } shouldBe
            listOf("bangumi" to "3")
    }

    @Test
    fun `AniList cannot be the native canonical anchor`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val interactor = MaterializeCanonicalTitle(repository, { "unused" }, { 100L })

        val result = runCatching {
            interactor.fromCatalog("Other", "anilist", "3", mapOf("mal" to "1"))
        }
        (result.exceptionOrNull() is IllegalArgumentException) shouldBe true
        repository.titles.size shouldBe 0
        repository.identities.size shouldBe 0
    }

    @Test
    fun `catalog materialization recovers when external identity is claimed concurrently`() = runTest {
        val winner = CanonicalTitle(
            id = "winner-id",
            displayTitle = "Berserk",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 90L,
            updatedAt = 90L,
        )
        val repository = RacingCanonicalTitleRepository(winner)
        val interactor = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "candidate-id" },
            clock = { 100L },
        )

        val result = interactor.fromCatalog(
            displayTitle = "Berserk",
            provider = "kitsu",
            externalId = "123",
        )

        result shouldBe winner
        repository.titles.keys shouldBe setOf("winner-id")
    }

    @Test
    fun `source materialization creates source-only identity without provider id`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val interactor = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "source-id" },
            clock = { 100L },
        )

        val title = interactor.fromSource("Obscure Manga")

        title.id shouldBe "source-id"
        title.identityState shouldBe CanonicalIdentityState.SOURCE_ONLY
        repository.identities.size shouldBe 0
    }

    @Test
    fun aniListNativeIdentityIsRejectedBeforeAnyCanonicalWrite() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val interactor = MaterializeCanonicalTitle(repository)

        val failure = runCatching {
            interactor.fromCatalog(
                displayTitle = "AniList title",
                provider = "AniList",
                externalId = "3",
            )
        }.exceptionOrNull()

        (failure is IllegalArgumentException) shouldBe true
        repository.titles shouldBe emptyMap()
        repository.identities shouldBe emptyList()
    }

    @Test
    fun `conflicting persisted owners never receive a third crosswalk`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var counter = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++counter}" }, { 100L })
        val first = interactor.fromCatalog("First", "mal", "1")
        val second = interactor.fromCatalog("Second", "kitsu", "2")
        val result = interactor.fromCatalog(
            "Third",
            "qobuz",
            "3",
            mapOf("mal" to "1", "kitsu" to "2", "bangumi" to "4"),
        )
        repository.getByExternalIdentity("mal", "1") shouldBe first
        repository.getByExternalIdentity("kitsu", "2") shouldBe second
        repository.getByExternalIdentity("qobuz", "3") shouldBe result
        repository.getByExternalIdentity("bangumi", "4") shouldBe null
        repository.titles.size shouldBe 3
    }

    @Test
    fun `stored provider namespace blocks a rival native identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var counter = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++counter}" }, { 100L })
        val first = interactor.fromCatalog("First", "mal", "1", mapOf("kitsu" to "2"))
        val rival = interactor.fromCatalog("Rival", "mal", "9", mapOf("kitsu" to "2"))
        (first.id == rival.id) shouldBe false
        repository.getByExternalIdentity("kitsu", "2") shouldBe first
        repository.getByExternalIdentity("mal", "9") shouldBe rival
    }

    @Test
    fun `primary owner remains unchanged when a foreign owner conflicts`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        var counter = 0
        val interactor = MaterializeCanonicalTitle(repository, { "title-${++counter}" }, { 100L })
        val first = interactor.fromCatalog("First", "mal", "1")
        interactor.fromCatalog("Second", "kitsu", "2")
        interactor.fromCatalog(
            "First",
            "mal",
            "1",
            mapOf("kitsu" to "2", "anilist" to "3"),
        ) shouldBe first
        repository.getByExternalIdentity("anilist", "3") shouldBe null
    }

    private class RacingCanonicalTitleRepository(
        private val winner: CanonicalTitle,
    ) : CanonicalTitleRepository {
        val titles = mutableMapOf(winner.id to winner)
        private var firstLookup = true

        override suspend fun getById(id: String): CanonicalTitle? = titles[id]

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = MutableStateFlow(titles[id])

        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? {
            if (firstLookup) {
                firstLookup = false
                return null
            }
            return winner
        }

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = winner

        override suspend fun insert(title: CanonicalTitle) {
            titles[title.id] = title
        }

        override suspend fun addExternalIdentity(identity: ExternalIdentity) {
            error("Catalog materialization must use the atomic repository operation")
        }
    }

    private class FakeCanonicalTitleRepository : CanonicalTitleRepository {
        val titles = mutableMapOf<String, CanonicalTitle>()
        val identities = mutableListOf<ExternalIdentity>()
        private val flow = MutableStateFlow<CanonicalTitle?>(null)

        override suspend fun getById(id: String): CanonicalTitle? = titles[id]

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = flow

        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? {
            val titleId = identities
                .firstOrNull { it.provider == provider && it.externalId == externalId }
                ?.canonicalTitleId
            return titleId?.let(titles::get)
        }

        override suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> =
            identities.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle {
            getByExternalIdentity(identity.provider, identity.externalId)?.let { return it }
            insert(title)
            addExternalIdentity(identity)
            return title
        }

        override suspend fun insert(title: CanonicalTitle) {
            titles[title.id] = title
            flow.value = title
        }

        override suspend fun addExternalIdentity(identity: ExternalIdentity) {
            identities += identity
        }
    }
}
