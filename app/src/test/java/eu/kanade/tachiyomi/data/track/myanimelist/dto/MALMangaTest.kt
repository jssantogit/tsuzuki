package eu.kanade.tachiyomi.data.track.myanimelist.dto

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MALMangaTest {

    @Test
    fun `manga metadata preserves genres and rating vote count`() {
        val track = MALManga(
            id = 42L,
            title = "Monster",
            synopsis = "A psychological thriller",
            numChapters = 162,
            numVolumes = 18,
            mean = 8.72,
            numScoringUsers = 143_215,
            covers = MALMangaCovers(large = "https://example.invalid/monster.jpg"),
            status = "finished",
            mediaType = "manga",
            startDate = "1994-12-05",
            endDate = "2001-12-20",
            authors = listOf(
                MALAuthorNode(
                    node = MALAuthor(id = 1, firstName = "Naoki", lastName = "Urasawa"),
                    role = "Story & Art",
                ),
                MALAuthorNode(
                    node = MALAuthor(id = 2, firstName = "Cover", lastName = "Contributor"),
                    role = "Cover",
                ),
            ),
            alternativeTitles = MALAlternativeTitles(synonyms = listOf("Alternate"), en = "Monster"),
            genres = listOf(
                MALGenre(id = 8, name = "Drama"),
                MALGenre(id = 7, name = "Mystery"),
            ),
        ).toTrackSearch(trackerId = 1L)

        track.score shouldBe 8.72
        track.score_votes shouldBe 143_215
        track.genres shouldContainExactly listOf("Drama", "Mystery")
        track.alternate_titles shouldContainExactly listOf("Alternate", "Monster")
        track.authors shouldContainExactly listOf("Naoki Urasawa")
        track.artists shouldContainExactly listOf("Naoki Urasawa")
        track.publishedCreditRecord?.workExternalId shouldBe "42"
        track.publishedCreditRecord?.provider shouldBe "mal"
        track.publishedCreditRecord?.credits?.map { it.role to it.personExternalId } shouldBe listOf(
            "Story & Art" to "1",
            "Cover" to "2",
        )
    }
}
