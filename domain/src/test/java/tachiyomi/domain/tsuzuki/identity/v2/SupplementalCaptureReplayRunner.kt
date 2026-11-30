package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import java.io.File

/** Replay structural controls against recorded bytes; never supply a real editorial oracle. */
class SupplementalCaptureReplayRunner {
    @Serializable
    data class Report(
        val captureSha256: String,
        val inventorySize: Int,
        val nestedObservations: Int,
        val unreviewedProposals: Int,
        val syntheticControlProposals: Int,
        val tamperedProposals: Int,
        val changedScopeProposals: Int,
        val oracleStatus: String,
        val chapterCanonical: String,
    )

    @Test
    fun replayCaptureBinding() {
        val input = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_FILE")))
        require(input.isFile && input.length() in 1L..4_000_000L)
        val bytes = input.readBytes()
        val digest = EvaluateCatalogReplay.sha256(bytes)
        require(digest == System.getenv("CANONICAL_V2_SEQUENCE_SHA256"))
        val doc = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        val inventory = Json.decodeFromJsonElement<List<UnboundSourceInventory>>(doc.getValue("inventories")).single()
        val observer = ObserveNestedChapterNumbering()
        val nested = inventory.releases.mapNotNull(observer::execute)
        check(inventory.terminalObserved && inventory.releases.size == 71 && nested.size == 4)

        // These identifiers are deliberately synthetic, not publisher identities.
        // Their proposals are positive controls only and must never be persisted.
        val work = EvidenceRef("synthetic-control", EvidenceEntity.WORK, "work")
        val edition = EditionEvidence(
            EvidenceRef("synthetic-control", EvidenceEntity.EDITION, "edition"),
            work,
            ObservationState.COMPLETE,
            EditionVariant.BASE,
        )
        val reviews = nested.mapIndexed { index, numbering ->
            ReviewedSectionRelease(
                inventory.hid,
                numbering.releaseId,
                numbering.collectionNumber,
                numbering.namedSequence,
                numbering.sequenceNumber,
                EditorialSection(work, edition.ref, "control-${index + 1}", 17, index + 1),
            )
        }
        val scope = SupplementalSectionReviewScope(inventory, edition, reviews)
        val bound = CaptureBoundSupplementalReview(digest, scope)
        val proposer = ProposeCaptureBoundSupplementalSections()
        val unreviewed = proposer.execute(bytes, bound.copy(scope = scope.copy(reviews = emptyList())))
        val control = proposer.execute(bytes, bound)
        val tampered = proposer.execute(bytes + "\n".encodeToByteArray(), bound)
        val changed = inventory.copy(releases = inventory.releases.dropLast(1))
        val changedScope = proposer.execute(bytes, bound.copy(scope = scope.copy(inventory = changed)))
        check(unreviewed.isEmpty() && control.size == 4 && tampered.isEmpty() && changedScope.isEmpty())
        check(control.map { it.releaseId }.toSet() == nested.map { it.releaseId }.toSet())
        val report = Report(
            digest,
            inventory.releases.size,
            nested.size,
            unreviewed.size,
            control.size,
            tampered.size,
            changedScope.size,
            "UNREVIEWED",
            "NOT_EXECUTED",
        )
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_OUTPUT")))
        require(!output.exists())
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(Report.serializer(), report))
    }
}
