package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2SeasonalReviewTest {
    private val work = EvidenceRef("publisher", EvidenceEntity.WORK, "work")
    private val edition = EditionEvidence(
        EvidenceRef("publisher", EvidenceEntity.EDITION, "edition"),
        work,
        ObservationState.COMPLETE,
        EditionVariant.BASE,
    )
    private val hid = HidEvidence(
        EvidenceRef("source", EvidenceEntity.HID, "hid"),
        work,
        edition.ref,
        "en",
        ObservationState.COMPLETE,
    )
    private val chapter = EvidenceRef("publisher", EvidenceEntity.CHAPTER, "episode-89")
    private val release = UnboundSourceRelease("a", "Ch. 89 - S2-1", null, "S2-1", "en", 89.0)
    private val observation = SeasonalChapterObservation("a", 89, 2, 1)
    private val reviewed = ReviewedSeasonalRelease(observation, chapter)
    private val inventory = UnboundSourceInventory(
        "source",
        "en",
        "hid",
        1,
        1,
        SourceInventoryStop.TERMINAL,
        listOf(release),
    )
    private val proposer = ProposeCaptureBoundSeasonalChapters()

    @Serializable
    private data class Capture(val inventories: List<UnboundSourceInventory>)

    private fun capture(vararg rows: UnboundSourceInventory): ByteArray =
        Json.encodeToString(Capture.serializer(), Capture(rows.toList())).encodeToByteArray()

    private fun review(bytes: ByteArray, inv: UnboundSourceInventory = inventory) =
        CaptureBoundSeasonalReview(EvaluateCatalogReplay.sha256(bytes), inv, hid, edition, listOf(reviewed))

    @Test
    fun `exact review proposes only the explicitly reviewed release`() {
        val expanded = inventory.copy(releases = listOf(release, release.copy(id = "b")))
        val bytes = capture(expanded)
        val result = proposer.execute(bytes, review(bytes, expanded))
        result shouldBe listOf(SeasonalChapterProposal(hid.ref, edition.ref, "en", observation, chapter))
    }

    @Test
    fun `independently reviewed variants can share one chapter`() {
        val expanded = inventory.copy(releases = listOf(release, release.copy(id = "b")))
        val bytes = capture(expanded)
        val scope = review(bytes, expanded).copy(
            reviews = listOf(reviewed, reviewed.copy(observed = observation.copy(releaseId = "b"))),
        )
        proposer.execute(bytes, scope).map { it.chapter } shouldBe listOf(chapter, chapter)
        val other = scope.reviews.last().copy(chapter = chapter.copy(id = "other"))
        proposer.execute(bytes, scope.copy(reviews = listOf(reviewed, other))) shouldBe emptyList()
    }

    @Test
    fun `local chapter one from different seasons cannot share a reviewed chapter`() {
        val other = release.copy(id = "b", label = "Ch. 1 - S1-1", title = "S1-1", rawNumber = 1.0)
        val expanded = inventory.copy(releases = listOf(release, other))
        val bytes = capture(expanded)
        val second = ReviewedSeasonalRelease(SeasonalChapterObservation("b", 1, 1, 1), chapter)
        val scope = review(bytes, expanded).copy(reviews = listOf(reviewed, second))
        proposer.execute(bytes, scope) shouldBe emptyList()
    }

    @Test
    fun `capture bytes scope and edition must agree`() {
        val bytes = capture(inventory)
        val scope = review(bytes)
        proposer.execute(bytes + byteArrayOf(10), scope) shouldBe emptyList()
        proposer.execute(bytes, scope.copy(inventory = inventory.copy(observedAt = 2))) shouldBe emptyList()
        proposer.execute(bytes, scope.copy(hid = hid.copy(ref = hid.ref.copy(id = "other")))) shouldBe emptyList()
        proposer.execute(bytes, scope.copy(edition = edition.copy(variant = EditionVariant.UNKNOWN))) shouldBe
            emptyList()
        proposer.execute(bytes, scope.copy(hid = hid.copy(edition = edition.ref.copy(id = "other")))) shouldBe
            emptyList()
    }

    @Test
    fun `partial captures duplicate inventories and invalid review batches reject`() {
        val partial = inventory.copy(stop = SourceInventoryStop.PAGE_LIMIT)
        val bytes = capture(partial)
        proposer.execute(bytes, review(bytes, partial)) shouldBe emptyList()
        val duplicate = capture(inventory, inventory)
        proposer.execute(duplicate, review(duplicate)) shouldBe emptyList()
        val exact = capture(inventory)
        val scope = review(exact)
        proposer.execute(exact, scope.copy(reviews = listOf(reviewed, reviewed))) shouldBe emptyList()
        proposer.execute(exact, scope.copy(reviews = emptyList())) shouldBe emptyList()
    }

    @Test
    fun `conflicting source evidence and changed observed numbers reject`() {
        val conflict = release.copy(id = "b", label = "Ch. 90 - S2-1", rawNumber = 90.0)
        val expanded = inventory.copy(releases = listOf(release, conflict))
        val bytes = capture(expanded)
        proposer.execute(bytes, review(bytes, expanded)) shouldBe emptyList()
        val otherSeason = release.copy(id = "b", label = "Ch. 89 - S3-1", title = "S3-1")
        val crossSeason = inventory.copy(releases = listOf(release, otherSeason))
        val crossBytes = capture(crossSeason)
        proposer.execute(crossBytes, review(crossBytes, crossSeason)) shouldBe emptyList()

        val distinctVolume = crossSeason.copy(releases = listOf(release.copy(volume = 1), otherSeason.copy(volume = 2)))
        val volumeBytes = capture(distinctVolume)
        val volumeReview = review(volumeBytes, distinctVolume).copy(
            reviews = listOf(reviewed.copy(observed = observation.copy(volume = 1))),
        )
        proposer.execute(volumeBytes, volumeReview).single().chapter shouldBe chapter

        val exact = capture(inventory)
        val altered = reviewed.copy(observed = observation.copy(collectionNumber = 90))
        proposer.execute(exact, review(exact).copy(reviews = listOf(altered))) shouldBe emptyList()
    }

    @Test
    fun `unknown global number is not inferred and malformed capture fails closed`() {
        val local = release.copy(label = "S2-1", rawNumber = null)
        val inv = inventory.copy(releases = listOf(local))
        val bytes = capture(inv)
        val scope = review(bytes, inv).copy(
            reviews = listOf(reviewed.copy(observed = observation.copy(collectionNumber = null))),
        )
        proposer.execute(bytes, scope).single().observed.collectionNumber shouldBe null
        val malformed = "{}".encodeToByteArray()
        proposer.execute(malformed, review(malformed)) shouldBe emptyList()
    }
}
