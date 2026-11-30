package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Explicit replay entry point; not a live test. */
class CombinedSnapshotDiagnosticRunner {
    @Test
    fun diagnoseRecordedSnapshots() {
        assumeTrue(System.getenv("CANONICAL_V2_SUPPLEMENTAL_FILE") != null, "Explicit artifact replay only")
        fun read(name: String): ByteArray {
            val input = File(requireNotNull(System.getenv(name)))
            require(input.isFile && input.length() in 1L..4_000_000L)
            return input.readBytes()
        }
        val report = AnalyzeCombinedCapture().execute(
            read("CANONICAL_V2_CAPTURE_FILE"),
            requireNotNull(System.getenv("CANONICAL_V2_CAPTURE_SHA256")),
            read("CANONICAL_V2_SUPPLEMENTAL_FILE"),
            requireNotNull(System.getenv("CANONICAL_V2_SUPPLEMENTAL_SHA256")),
        )
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_DIAGNOSTIC_FILE")))
        require(!output.exists())
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(CombinedCaptureDiagnostic.serializer(), report))
        val plan = PlanDetailInvestigation().execute(
            read("CANONICAL_V2_CAPTURE_FILE"),
            requireNotNull(System.getenv("CANONICAL_V2_CAPTURE_SHA256")),
            read("CANONICAL_V2_SUPPLEMENTAL_FILE"),
            requireNotNull(System.getenv("CANONICAL_V2_SUPPLEMENTAL_SHA256")),
        )
        val planFile = File(output.parentFile, "detail-investigation.json")
        require(!planFile.exists())
        planFile.writeText(Json.encodeToString(DetailInvestigationPlan.serializer(), plan))
        println("CANONICAL_V2_DETAIL_INVESTIGATION|" + planFile.readText())
    }
}
