package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2EditorialCreditTest {
    private val work = EvidenceRef("publisher", EvidenceEntity.WORK, "work-1")
    private val person = EvidenceRef("publisher", EvidenceEntity.PERSON, "person-1")
    private val author = EditorialCreditClaim(EditorialCreditRole.AUTHOR, "Writer", "Written by", person)

    private fun presentation(
        claims: List<EditorialCreditClaim>,
        scope: EditorialCreditScope = EditorialCreditScope.ORIGINAL_WORK,
        coverage: EditorialCreditCoverage = EditorialCreditCoverage.COMPLETE_DECLARED,
    ) = EditorialCreditPresentation(work, 1, scope, coverage, claims)

    @Test
    fun `creator and assistant survive round trip without being flattened into authors`() {
        val claims = listOf(
            EditorialCreditClaim(EditorialCreditRole.CREATOR, "Creator", "Created by"),
            EditorialCreditClaim(EditorialCreditRole.ASSISTANT, "Helper", "Assisted by"),
        )
        val value = presentation(claims)
        val decoded = Json.decodeFromString<EditorialCreditPresentation>(Json.encodeToString(value))
        decoded shouldBe value
        val result = ProjectEditorialCredits().execute(decoded)
        result.explicitWorkClaims shouldBe emptyList()
        result.unprojectedClaims shouldBe claims
        result.compositeEligible shouldBe false
    }

    @Test
    fun `only explicitly scoped legacy roles with person references qualify for review`() {
        val artist =
            EditorialCreditClaim(EditorialCreditRole.ARTIST, "Illustrator", "Art by", person.copy(id = "person-2"))
        val result = ProjectEditorialCredits().execute(presentation(listOf(author, artist)))
        result.explicitWorkClaims shouldBe listOf(
            CreditEvidence(CreditRole.AUTHOR, author.name, author.person),
            CreditEvidence(CreditRole.ARTIST, artist.name, artist.person),
        )
        result.unprojectedClaims shouldBe emptyList()
        result.compositeEligible shouldBe true
    }

    @Test
    fun `name alone and unknown scope never supply composite eligibility`() {
        val named = author.copy(person = null)
        ProjectEditorialCredits().execute(presentation(listOf(named))).compositeEligible shouldBe false
        val unknown = ProjectEditorialCredits().execute(presentation(listOf(author), EditorialCreditScope.UNKNOWN))
        unknown.explicitWorkClaims shouldBe emptyList()
        unknown.unprojectedClaims shouldBe listOf(author)
        unknown.compositeEligible shouldBe false
    }

    @Test
    fun `edition specific credits cannot become original work claims`() {
        val edition = EvidenceRef("publisher", EvidenceEntity.EDITION, "edition-1")
        val value = EditorialCreditPresentation(
            work,
            1,
            EditorialCreditScope.EDITION,
            EditorialCreditCoverage.COMPLETE_DECLARED,
            listOf(author, EditorialCreditClaim(EditorialCreditRole.TRANSLATOR, "Translator")),
            edition,
        )
        val result = ProjectEditorialCredits().execute(value)
        result.explicitWorkClaims shouldBe emptyList()
        result.unprojectedClaims shouldBe value.claims
        result.compositeEligible shouldBe false
    }

    @Test
    fun `partial coverage or unprojected contributor keeps composite eligibility closed`() {
        val incomplete = ProjectEditorialCredits().execute(
            presentation(listOf(author), coverage = EditorialCreditCoverage.PARTIAL),
        )
        incomplete.explicitWorkClaims.size shouldBe 1
        incomplete.compositeEligible shouldBe false
        val script = EditorialCreditClaim(EditorialCreditRole.SCRIPT, "Writer", person = person)
        val mixed = ProjectEditorialCredits().execute(presentation(listOf(author, script)))
        mixed.explicitWorkClaims.size shouldBe 1
        mixed.unprojectedClaims shouldBe listOf(script)
        mixed.compositeEligible shouldBe false
    }

    @Test
    fun `reject mismatched namespaces duplicate claims and invalid references`() {
        shouldThrow<IllegalArgumentException> { presentation(listOf(author, author)) }
        shouldThrow<IllegalArgumentException> { author.copy(person = work) }
        shouldThrow<IllegalArgumentException> {
            presentation(listOf(author), EditorialCreditScope.EDITION)
        }
        shouldThrow<IllegalArgumentException> {
            EditorialCreditPresentation(
                work,
                1,
                EditorialCreditScope.EDITION,
                EditorialCreditCoverage.UNKNOWN,
                listOf(author),
                EvidenceRef("other", EvidenceEntity.EDITION, "edition-1"),
            )
        }
    }
}
