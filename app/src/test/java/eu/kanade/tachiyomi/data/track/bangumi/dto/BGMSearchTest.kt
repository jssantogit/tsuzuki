package eu.kanade.tachiyomi.data.track.bangumi.dto

import eu.kanade.tachiyomi.data.tsuzuki.integration.toIntegrationCatalogItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

class BGMSearchTest {

    @Test
    fun `Bangumi manga details preserve editorial counts and format`() {
        val track = BGMSubject(
            id = 42L,
            nameCn = "",
            name = "Example",
            summary = null,
            date = "2020-01-01",
            images = null,
            volumes = 18L,
            eps = 162L,
            rating = BGMSubjectRating(score = 8.7, total = 2400),
            tags = listOf(
                BGMSubjectTag("悬疑", 1200),
                BGMSubjectTag("漫画", 900),
            ),
            platform = "漫画",
        ).toTrackSearch(trackerId = 5L)

        track.total_chapters shouldBe 162L
        track.total_volumes shouldBe 18L
        track.publishing_type shouldBe "Manga"
        track.start_date shouldBe "2020-01-01"
        track.toIntegrationCatalogItem("bangumi").startDate shouldBe null
        track.score shouldBe 8.7
        track.score_votes shouldBe 2400
        track.tags shouldContainExactly listOf("悬疑", "漫画")
    }

    @Test
    fun `serialization start is distinct from first volume release`() {
        val subject = BGMSubject(
            id = 10134L,
            nameCn = "死神",
            name = "BLEACH",
            summary = null,
            date = "2002-01-05",
            images = null,
            rating = null,
            platform = "漫画",
            infobox = listOf(
                BGMSubjectInfobox("发售日", JsonPrimitive("2002-01-05")),
                BGMSubjectInfobox("开始", JsonPrimitive("2001-08-07 (2001年36/37号)")),
            ),
        )
        val track = subject.toTrackSearch(5L)
        track.start_date shouldBe "2002-01-05"
        track.toIntegrationCatalogItem("bangumi").startDate shouldBe "2001-08-07"
        val conflicting = subject.copy(
            infobox = subject.infobox + BGMSubjectInfobox("開始", JsonPrimitive("2001-08-08")),
        )
        conflicting.toTrackSearch(5L).toIntegrationCatalogItem("bangumi").startDate shouldBe null
        val malformed = subject.copy(infobox = listOf(BGMSubjectInfobox("开始", JsonPrimitive("2001-02-30"))))
        malformed.toTrackSearch(5L).toIntegrationCatalogItem("bangumi").startDate shouldBe null
    }

    @Test
    fun `linked person aliases retain romanization and exclude nicknames`() {
        val person = Json.decodeFromString<BGMCreatorPerson>(
            """
            {
              "id":290,"name":"尾田栄一郎",
              "infobox":[{"key":"别名","value":[
                {"k":"罗马字","v":"Oda Eiichirou"},
                {"k":"纯假名","v":"おだ えいいちろう"},
                {"k":"昵称","v":"unreliable nickname"}
              ]}]
            }
            """.trimIndent(),
        )
        person.publishedAliases() shouldBe listOf("Oda Eiichirou", "おだ えいいちろう")
    }

    @Test
    fun `Bangumi null platform keeps existing manga eligibility contract`() {
        val track = BGMSubject(
            id = 7L,
            nameCn = "Example",
            name = "Example",
            summary = null,
            date = null,
            images = null,
            volumes = 0,
            eps = 0,
            rating = null,
            platform = null,
        ).toTrackSearch(trackerId = 5L)

        track.publishing_type shouldBe "Manga"
    }
}
