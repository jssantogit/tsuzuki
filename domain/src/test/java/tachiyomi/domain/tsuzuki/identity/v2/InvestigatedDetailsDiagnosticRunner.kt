package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Explicit offline replay of the three captured artifacts. */
class InvestigatedDetailsDiagnosticRunner {
    @Test
    fun diagnoseInvestigatedRecords() {
        assumeTrue(System.getenv("CANONICAL_V2_DETAILS_FILE") != null, "Explicit artifact replay only")
        fun read(name: String): ByteArray {
            val input = File(requireNotNull(System.getenv(name)))
            require(input.isFile && input.length() in 1L..4_000_000L)
            return input.readBytes()
        }
        val report = AnalyzeInvestigatedDetails().execute(
            read("CANONICAL_V2_CAPTURE_FILE"),
            read("CANONICAL_V2_SUPPLEMENTAL_FILE"),
            read("CANONICAL_V2_DETAILS_FILE"),
            requireNotNull(System.getenv("CANONICAL_V2_CAPTURE_SHA256")),
            requireNotNull(System.getenv("CANONICAL_V2_SUPPLEMENTAL_SHA256")),
            requireNotNull(System.getenv("CANONICAL_V2_DETAILS_SHA256")),
        )
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_DIAGNOSTIC_FILE")))
        require(!output.exists())
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(InvestigatedDetailsDiagnostic.serializer(), report))
    }
}
