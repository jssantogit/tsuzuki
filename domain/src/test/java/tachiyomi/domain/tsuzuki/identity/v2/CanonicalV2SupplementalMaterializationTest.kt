package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2SupplementalMaterializationTest {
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
        "Ch. 66 - Supplement Chapter 4",
        null,
        "Supplement Chapter 4",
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

    @Serializable
    private data class Capture(val inventories: List<UnboundSourceInventory>)

    private val bytes = Json.encodeToString(Capture.serializer(), Capture(listOf(inventory))).encodeToByteArray()
    private val review = CaptureBoundSupplementalReview(
        EvaluateCatalogReplay.sha256(bytes),
        SupplementalSectionReviewScope(
            inventory,
            edition,
            listOf(ReviewedSectionRelease("hid", "release", 66, "supplement", 4, section)),
        ),
    )

    @Test
    fun `default host grants no materialization`() {
        PreviewSupplementalMaterialization().execute("title", bytes, review) shouldBe emptyList()
    }

    @Test
    fun `synthetic approved scope yields editorial identity not source number`() {
        val preview = PreviewSupplementalMaterialization { id -> review.takeIf { id == "title" } }
        val unit = preview.execute("title", bytes, review).single()
        unit.identity.section shouldBe section
        unit.releaseId shouldBe "release"
        unit.identity.localKey shouldBe CanonicalSupplementalIdentity("title", section).localKey
        preview.execute("rival", bytes, review) shouldBe emptyList()
    }

    @Test
    fun `different edition and title retain distinct keys`() {
        val first = CanonicalSupplementalIdentity("title", section)
        val color = first.copy(section = section.copy(edition = edition.ref.copy(id = "color")))
        (first.localKey == color.localKey) shouldBe false
        (first.localKey == first.copy(canonicalTitleId = "other").localKey) shouldBe false
    }

    @Test
    fun `changed digest and withdrawn authority refuse preview`() {
        val approved = PreviewSupplementalMaterialization { review }
        approved.execute("title", bytes + byteArrayOf(10), review) shouldBe emptyList()
        var calls = 0
        val revoked = PreviewSupplementalMaterialization { review.takeIf { calls++ == 0 } }
        revoked.execute("title", bytes, review) shouldBe emptyList()
    }

    @Test
    fun `partial proposal cannot materialize the rest of a reviewed batch`() {
        val invalid = review.scope.reviews.single().copy(releaseId = "missing")
        val expanded = review.copy(scope = review.scope.copy(reviews = review.scope.reviews + invalid))
        PreviewSupplementalMaterialization { expanded }.execute("title", bytes, expanded) shouldBe emptyList()
    }
}
