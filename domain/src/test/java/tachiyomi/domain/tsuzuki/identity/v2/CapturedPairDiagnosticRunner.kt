package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Explicit offline entry point. No provider registry, credential or Android runtime. */
class CapturedPairDiagnosticRunner {
    @Test
    fun diagnoseRecordedArtifact() = runBlocking {
        assumeTrue(System.getenv("CANONICAL_V2_CAPTURE_FILE") != null, "Explicit artifact replay only")
        val input = File(requireNotNull(System.getenv("CANONICAL_V2_CAPTURE_FILE")))
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_DIAGNOSTIC_FILE")))
        val digest = requireNotNull(System.getenv("CANONICAL_V2_CAPTURE_SHA256"))
        require(input.isFile && input.length() in 1L..4_000_000L)
        require(!output.exists())
        val report = AnalyzePairedCapture().execute(input.readBytes(), digest)
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(PairedCaptureDiagnostic.serializer(), report))
        println("CANONICAL_V2_DIAGNOSTIC|oracle=UNREVIEWED|chapterCanonical=NOT_EXECUTED")
    }
}
