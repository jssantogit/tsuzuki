package eu.kanade.tachiyomi.data.track.kitsu

import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaff
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffPerson
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class KitsuRestCreatorCreditsTest {
    private val fixture = """
        {
          "data": {
            "type":"manga", "id":"35", "attributes":{"subtype":"manga","canonicalTitle":"Naruto"},
            "relationships":{"staff":{"data":[{"type":"mediaStaff","id":"a"}]}}
          },
          "included":[
            {"type":"mediaStaff","id":"a","attributes":{"role":"Story & Art"},
             "relationships":{"manga":{"data":{"type":"manga","id":"35"}},
             "person":{"data":{"type":"people","id":"b"}}}},
            {"type":"people","id":"b","attributes":{"name":"Masashi Kishimoto"}},
            {"type":"people","id":"c","attributes":{"name":"Unlinked Person"}}
          ]
        }
    """.trimIndent()

    @Test
    fun `only linked native credits are accepted`() {
        val credits = Json.decodeFromString<KitsuRestCreatorDocument>(fixture).toPublicCredits("35")
        credits?.staff?.nodes?.map { it.person.name } shouldBe listOf("Masashi Kishimoto")
        credits?.staff?.nodes?.single()?.role shouldBe "Story & Art"
        credits?.titles?.preferred shouldBe "Naruto"
    }

    @Test
    fun `explicit author credit avoids fallback and usable art survives an empty fallback`() {
        val document = Json.decodeFromString<KitsuRestCreatorDocument>(fixture)
        val both = requireNotNull(document.toPublicCredits("35"))
        val author = requireNotNull(
            Json.decodeFromString<KitsuRestCreatorDocument>(fixture.replace("Story & Art", "Author"))
                .toPublicCredits("35"),
        )
        val artist = requireNotNull(
            Json.decodeFromString<KitsuRestCreatorDocument>(fixture.replace("Story & Art", "Artist"))
                .toPublicCredits("35"),
        )
        val coverOnly = requireNotNull(
            Json.decodeFromString<KitsuRestCreatorDocument>(fixture.replace("Story & Art", "Cover Art"))
                .toPublicCredits("35"),
        )
        author.hasStoryCredit() shouldBe true
        artist.hasStoryCredit() shouldBe false
        artist.hasArtistCredit() shouldBe true
        artist.hasUsableCreatorCredit() shouldBe true
        coverOnly.hasUsableCreatorCredit() shouldBe false
        val authorAndArtist = requireNotNull(selectKitsuPublicCreatorCredits(author, both))
        authorAndArtist.hasStoryCredit() shouldBe true
        authorAndArtist.hasArtistCredit() shouldBe true
        val mergedRoles = requireNotNull(selectKitsuPublicCreatorCredits(artist, author))
        mergedRoles.hasStoryCredit() shouldBe true
        mergedRoles.hasArtistCredit() shouldBe true
        selectKitsuPublicCreatorCredits(artist, coverOnly) shouldBe artist
        selectKitsuPublicCreatorCredits(artist, null) shouldBe artist
        val conflictingAuthor = author.copy(
            staff = author.staff.copy(
                nodes = listOf(KitsuMangaStaff("Story", KitsuMangaStaffPerson("Different Writer"))),
            ),
        )
        selectKitsuPublicCreatorCredits(conflictingAuthor, both) shouldBe null
        val romanizedGraph = author.copy(
            staff = author.staff.copy(
                nodes = listOf(KitsuMangaStaff("Story", KitsuMangaStaffPerson("Xian Zhe Xu"))),
            ),
        )
        val romanizedRest = both.copy(
            staff = both.staff.copy(
                nodes = listOf(
                    KitsuMangaStaff("Story", KitsuMangaStaffPerson("Xu Xian Zhe")),
                    KitsuMangaStaff("Art", KitsuMangaStaffPerson("Artist")),
                ),
            ),
        )
        val romanizedMerge = requireNotNull(selectKitsuPublicCreatorCredits(romanizedGraph, romanizedRest))
        romanizedMerge.hasStoryCredit() shouldBe true
        romanizedMerge.hasArtistCredit() shouldBe true
        val differentPreferredTitle = both.copy(titles = KitsuPublicMangaTitles("Another manga"))
        val localizedMerge = requireNotNull(selectKitsuPublicCreatorCredits(author, differentPreferredTitle))
        localizedMerge.hasStoryCredit() shouldBe true
        localizedMerge.hasArtistCredit() shouldBe true

        val differentWork = both.copy(id = "999")
        selectKitsuPublicCreatorCredits(author, differentWork) shouldBe null
    }

    @Test
    fun `legacy staff is accepted only when complete and independently linked`() {
        val legacy = fixture.replace("\"staff\"", "\"mangaStaff\"").replace("mediaStaff", "mangaStaff")
        val credits = Json.decodeFromString<KitsuRestCreatorDocument>(legacy).toPublicCredits("35")
        credits?.staff?.nodes?.single()?.person?.name shouldBe "Masashi Kishimoto"

        val partial = legacy.replace(
            "\"mangaStaff\":{\"data\"",
            "\"mangaStaff\":{\"links\":{\"next\":\"next-page\"},\"data\"",
        )
        Json.decodeFromString<KitsuRestCreatorDocument>(partial).toPublicCredits("35") shouldBe null
        val mixed = fixture.replace(
            "\"staff\":{\"data\"",
            "\"mangaStaff\":{\"links\":{\"next\":\"next-page\"},\"data\":[]},\"staff\":{\"data\"",
        )
        Json.decodeFromString<KitsuRestCreatorDocument>(mixed).toPublicCredits("35") shouldBe null
    }

    @Test
    fun `unrequested links-only staff alias does not invalidate complete requested linkage`() {
        val modern = fixture.replace(
            "\"staff\":{\"data\"",
            "\"mangaStaff\":{\"links\":{\"related\":\"related\"}},\"staff\":{\"data\"",
        )
        Json.decodeFromString<KitsuRestCreatorDocument>(modern).toPublicCredits("35")
            ?.staff?.nodes?.single()?.person?.name shouldBe "Masashi Kishimoto"
        val legacy = modern.replace("mangaStaff", "alternate").replace("staff", "mangaStaff")
            .replace("alternate", "staff").replace("mediaStaff", "mangaStaff")
        Json.decodeFromString<KitsuRestCreatorDocument>(legacy).toPublicCredits("35")
            ?.staff?.nodes?.single()?.person?.name shouldBe "Masashi Kishimoto"
        val paginated = modern.replace("\"related\":\"related\"", "\"next\":\"next-page\"")
        Json.decodeFromString<KitsuRestCreatorDocument>(paginated).toPublicCredits("35") shouldBe null
    }

    @Test
    fun `wrong work or missing relationship cannot supply credits`() {
        Json.decodeFromString<KitsuRestCreatorDocument>(fixture).toPublicCredits("99") shouldBe null
        val missingTitle = fixture.replace(",\"canonicalTitle\":\"Naruto\"", "")
        Json.decodeFromString<KitsuRestCreatorDocument>(missingTitle).toPublicCredits("35") shouldBe null
        val wrongOwner = fixture.replace("\"manga\",\"id\":\"35\"", "\"manga\",\"id\":\"99\"")
        Json.decodeFromString<KitsuRestCreatorDocument>(wrongOwner).toPublicCredits("35") shouldBe null
        val modern = fixture.replace("\"manga\":{\"data\"", "\"media\":{\"data\"")
        Json.decodeFromString<KitsuRestCreatorDocument>(modern).toPublicCredits("35")
            ?.staff?.nodes?.single()?.person?.name shouldBe "Masashi Kishimoto"
        val foreignMedia = modern.replace("\"manga\",\"id\":\"35\"", "\"manga\",\"id\":\"99\"")
        Json.decodeFromString<KitsuRestCreatorDocument>(foreignMedia).toPublicCredits("35") shouldBe null
        val wrongPerson = fixture.replace("\"people\",\"id\":\"b\"}}", "\"people\",\"id\":\"missing\"}}")
        Json.decodeFromString<KitsuRestCreatorDocument>(wrongPerson).toPublicCredits("35") shouldBe null
    }

    @Test
    fun `malformed native staff fields and owner relationships cannot attest a creator`() {
        val invalid = listOf(
            fixture.replace("\"Masashi Kishimoto\"", "123"),
            fixture.replace("\"Story & Art\"", "true"),
            fixture.replace("\"subtype\":\"manga\"", "\"subtype\":42"),
            fixture.replace("\"canonicalTitle\":\"Naruto\"", "\"canonicalTitle\":true"),
            fixture.replace("\"manga\":{\"data\":{\"type\":\"manga\",\"id\":\"35\"}}", "\"manga\":false"),
            fixture.replace("\"manga\":{\"data\":{\"type\":\"manga\",\"id\":\"35\"}}", "\"manga\":{\"data\":[]}"),
            fixture.replace("\"people\",\"id\":\"b\"}}", "\"people\",\"id\":true}}"),
        )
        invalid.forEach { document ->
            Json.decodeFromString<KitsuRestCreatorDocument>(document).toPublicCredits("35") shouldBe null
        }
    }

    @Test
    fun `slow GraphQL creator lookup still allows bounded REST fallback`() = runTest {
        val credits = requireNotNull(Json.decodeFromString<KitsuRestCreatorDocument>(fixture).toPublicCredits("35"))
        var restCalls = 0

        val selected = fetchKitsuPublicCreatorCredits(
            graphql = {
                delay(100)
                credits
            },
            rest = {
                restCalls++
                credits
            },
            graphqlTimeoutMillis = 10,
            restTimeoutMillis = 100,
        )

        selected shouldBe credits
        restCalls shouldBe 1
    }

    @Test
    fun `complete GraphQL credits skip REST and access or rate limits remain terminal`() = runTest {
        val credits = requireNotNull(Json.decodeFromString<KitsuRestCreatorDocument>(fixture).toPublicCredits("35"))
        var restCalls = 0

        val complete = fetchKitsuPublicCreatorCredits(
            graphql = { credits },
            rest = {
                restCalls++
                null
            },
            graphqlTimeoutMillis = 100,
            restTimeoutMillis = 100,
        )
        complete shouldBe credits
        restCalls shouldBe 0

        listOf(
            KitsuPublicCreatorFailureKind.ACCESS_STOP,
            KitsuPublicCreatorFailureKind.RATE_LIMITED,
        ).forEach { kind ->
            val failure = runCatching {
                fetchKitsuPublicCreatorCredits(
                    graphql = { throw KitsuPublicCreatorFailure(kind) },
                    rest = {
                        restCalls++
                        credits
                    },
                    graphqlTimeoutMillis = 100,
                    restTimeoutMillis = 100,
                )
            }.exceptionOrNull()
            (failure as? KitsuPublicCreatorFailure)?.kind shouldBe kind
        }
        restCalls shouldBe 0
    }

    @Test
    fun `REST timeout preserves already acquired GraphQL creator roles`() = runTest {
        val credits = requireNotNull(Json.decodeFromString<KitsuRestCreatorDocument>(fixture).toPublicCredits("35"))
        val storyOnly = credits.copy(
            staff = credits.staff.copy(
                nodes = listOf(KitsuMangaStaff("Story", KitsuMangaStaffPerson("Masashi Kishimoto"))),
            ),
        )

        val selected = fetchKitsuPublicCreatorCredits(
            graphql = { storyOnly },
            rest = {
                delay(100)
                null
            },
            graphqlTimeoutMillis = 100,
            restTimeoutMillis = 10,
        )

        selected shouldBe storyOnly
    }

    @Test
    fun `public REST legacy include is attempted only after an explicit modern contract rejection`() = runTest {
        val modern = Json.decodeFromString<KitsuRestCreatorDocument>(fixture)
        val legacy = Json.decodeFromString<KitsuRestCreatorDocument>(
            fixture.replace("\"staff\"", "\"mangaStaff\"").replace("mediaStaff", "mangaStaff"),
        )
        val calls = mutableListOf<String>()
        val recovered = fetchKitsuRestCreatorCredits("35") { include ->
            calls += include
            when (include) {
                "staff.person" -> KitsuRestCreatorAttempt.UnsupportedInclude
                "mangaStaff.person" -> KitsuRestCreatorAttempt.Document(legacy)
                else -> error("Unexpected include")
            }
        }
        recovered shouldBe legacy.toPublicCredits("35")
        calls shouldBe listOf("staff.person", "mangaStaff.person")

        for (attempt in listOf(
            KitsuRestCreatorAttempt.Document(modern),
            KitsuRestCreatorAttempt.Document(modern.copy(data = modern.data.copy(id = "99"))),
            KitsuRestCreatorAttempt.Failed,
        )) {
            calls.clear()
            val result = fetchKitsuRestCreatorCredits("35") {
                calls += it
                attempt
            }
            result shouldBe if (attempt == KitsuRestCreatorAttempt.Document(modern)) {
                modern.toPublicCredits("35")
            } else {
                null
            }
            calls shouldBe listOf("staff.person")
        }
    }

    @Test
    fun `caller cancellation never starts the REST fallback`() = runTest {
        var restCalls = 0
        val lookup = async {
            fetchKitsuPublicCreatorCredits(
                graphql = { awaitCancellation() },
                rest = {
                    restCalls++
                    null
                },
                graphqlTimeoutMillis = 1_000,
                restTimeoutMillis = 1_000,
            )
        }

        yield()
        lookup.cancel()
        lookup.join()
        restCalls shouldBe 0
    }
}
