package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId

class ClearLogoIdentityMatcherTest {

    @Test
    fun `concordant provider identifiers outrank a duplicate single-source Wikidata item`() {
        val identifiers = listOf(
            ClearLogoExternalId("P4087", "11"),
            ClearLogoExternalId("P8731", "30011"),
        )
        val matches = listOf(
            WikidataIdentifierMatch("Q26971382", "P4087", "11"),
            WikidataIdentifierMatch("Q26971382", "P8731", "30011"),
            WikidataIdentifierMatch("Q26971382", "P8731", "30011"),
        )
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe "Q26971382"
    }

    @Test
    fun `a single identifier duplicated across entities is rejected`() {
        val identifiers = listOf(ClearLogoExternalId("P8731", "30011"))
        val matches = listOf(
            WikidataIdentifierMatch("Q26971382", "P8731", "30011"),
            WikidataIdentifierMatch("Q2", "P8731", "30011"),
        )
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe null
    }

    @Test
    fun `an ambiguous identifier is rejected even when another identifier corroborates one entity`() {
        val identifiers = listOf(
            ClearLogoExternalId("P4087", "11"),
            ClearLogoExternalId("P8731", "30011"),
        )
        val matches = listOf(
            WikidataIdentifierMatch("Q26971382", "P4087", "11"),
            WikidataIdentifierMatch("Q26971382", "P8731", "30011"),
            WikidataIdentifierMatch("Q2", "P8731", "30011"),
        )
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe null
    }

    @Test
    fun `contradictory independent identifiers are rejected`() {
        val identifiers = listOf(
            ClearLogoExternalId("P4087", "11"),
            ClearLogoExternalId("P8731", "30011"),
        )
        val matches = listOf(
            WikidataIdentifierMatch("Q1", "P4087", "11"),
            WikidataIdentifierMatch("Q2", "P8731", "30011"),
        )
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe null
    }

    @Test
    fun `a lower scoring identifier mapped only to another work rejects the candidate`() {
        val identifiers = listOf(
            ClearLogoExternalId("P4087", "11"),
            ClearLogoExternalId("P8731", "30011"),
            ClearLogoExternalId("P11494", "12"),
        )
        val matches = listOf(
            WikidataIdentifierMatch("Q1", "P4087", "11"),
            WikidataIdentifierMatch("Q1", "P8731", "30011"),
            WikidataIdentifierMatch("Q2", "P11494", "12"),
        )
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe null
    }

    @Test
    fun `one uniquely mapped provider identifier can be used when others are absent`() {
        val identifiers = listOf(
            ClearLogoExternalId("P4087", "11"),
            ClearLogoExternalId("P8731", "30011"),
        )
        val matches = listOf(WikidataIdentifierMatch("Q26971382", "P4087", "11"))
        ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers) shouldBe "Q26971382"
    }
}
