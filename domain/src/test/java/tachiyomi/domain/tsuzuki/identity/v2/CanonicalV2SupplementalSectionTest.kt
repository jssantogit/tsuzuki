package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CanonicalV2SupplementalSectionTest {
    private val work = EvidenceRef("publisher", EvidenceEntity.WORK, "work")
    private val edition = EditionEvidence(
        EvidenceRef("publisher", EvidenceEntity.EDITION, "edition"),
        work,
        ObservationState.COMPLETE,
        EditionVariant.BASE,
    )
    private val section = EditorialSection(work, edition.ref, "final", 17, 4)
    private val release = UnboundSourceRelease(
        "release",
        "Ch. 66 - Supplement Chapter 4 (Final Chapter)",
        17,
        "Supplement Chapter 4 (Final Chapter)",
        "en",
    )
    private val inventory = UnboundSourceInventory(
        "source",
        "en",
        "hid",
        1,
        1,
        SourceInventoryStop.TERMINAL,
        listOf(release),
    )
    private val review = ReviewedSectionRelease("hid", "release", 66, "supplement", 4, section)

    @Test
    fun `editorial final section is distinct from source numbering`() {
        val result = ProposeReviewedSupplementalSections().execute(inventory, edition, listOf(review))
        result.single().section shouldBe section
        result.single().observedSequence shouldBe "supplement"
        result.single().observedCollectionNumber shouldBe 66
    }

    @Test
    fun `title hints alone and wrong release or edition never assign section`() {
        val proposer = ProposeReviewedSupplementalSections()
        proposer.execute(inventory, edition, emptyList()) shouldBe emptyList()
        proposer.execute(inventory, edition, listOf(review.copy(releaseId = "other"))) shouldBe emptyList()
        val other = section.copy(edition = EvidenceRef("publisher", EvidenceEntity.EDITION, "color"))
        proposer.execute(inventory, edition, listOf(review.copy(section = other))) shouldBe emptyList()
    }

    @Test
    fun `incomplete inventory and altered numbering remain unqualified`() {
        val proposer = ProposeReviewedSupplementalSections()
        val partial = inventory.copy(stop = SourceInventoryStop.PAGE_LIMIT)
        proposer.execute(partial, edition, listOf(review)) shouldBe emptyList()
        proposer.execute(inventory, edition, listOf(review.copy(observedSequenceNumber = 3))) shouldBe emptyList()
    }

    @Test
    fun `two different section identities cannot occupy same edition slot`() {
        val otherRelease = release.copy(id = "another")
        val expanded = inventory.copy(releases = listOf(release, otherRelease))
        val other = review.copy(releaseId = otherRelease.id, section = section.copy(sectionId = "different"))
        ProposeReviewedSupplementalSections().execute(expanded, edition, listOf(review, other)) shouldBe emptyList()
    }
    @Test
    fun `review scope rejects modified inventory even with unchanged numbering`() {
        val proposer = ProposeReviewedSupplementalSections()
        val scope = SupplementalSectionReviewScope(inventory, edition, listOf(review))
        proposer.execute(inventory, edition, scope).single().section shouldBe section
        val changed = inventory.copy(releases = listOf(release.copy(volume = null)))
        proposer.execute(changed, edition, scope) shouldBe emptyList()
    }

    @Test
    fun `review scope rejects changed edition snapshot and additional releases`() {
        val proposer = ProposeReviewedSupplementalSections()
        val scope = SupplementalSectionReviewScope(inventory, edition, listOf(review))
        proposer.execute(inventory, edition.copy(variant = EditionVariant.UNKNOWN), scope) shouldBe emptyList()
        val expanded = inventory.copy(releases = listOf(release, release.copy(id = "another")))
        proposer.execute(expanded, edition, scope) shouldBe emptyList()
    }
}
