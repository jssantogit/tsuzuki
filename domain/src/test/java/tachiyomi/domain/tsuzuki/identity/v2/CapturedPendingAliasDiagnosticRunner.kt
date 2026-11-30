package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Offline replay only. No registry, source request or canonical assignment. */
class CapturedPendingAliasDiagnosticRunner {
    @Serializable
    private data class Capture(
        val requestSha256: String,
        val packageSha256: String,
        val caseId: String,
        val discovery: UnboundSourceDiscovery,
        val overflowSources: Set<String>,
        val inventories: List<UnboundSourceInventory>,
    )

    @Serializable
    private data class Report(
        val caseId: String,
        val captureSha256: String,
        val discovery: UnboundSourceDiscovery,
        val overflowSources: Set<String>,
        val inventories: List<UnboundSourceInventory>,
        val sequenceDiagnostic: UnboundSequenceDiagnostic?,
        val oracleStatus: String = "UNREVIEWED",
        val chapterCanonical: String = "NOT_EXECUTED",
        val reader: String = "NOT_EXECUTED",
    )

    @Test
    fun replayThreeCapturedAliases() {
        assumeTrue(System.getenv("CANONICAL_V2_ALIAS_REPLAY_ROOT") != null, "Explicit artifact replay only")
        val root = File(requireNotNull(System.getenv("CANONICAL_V2_ALIAS_REPLAY_ROOT")))
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_ALIAS_REPLAY_OUTPUT")))
        require(!output.exists() && output.mkdirs())
        val expected = mapOf(
            "fv30a-10" to "78700a39f653a15b1b663cd2dbcaaf595a1fd6dd52fcd159ff04ec6ab4db2173",
            "fv30c-14" to "0427eabb88363c4af953d96f8b01d5022b208749d081f71802c2971d9a77f6ea",
            "fv30c-29" to "eb25f5856ade89be508c3c02f1421c9092d0e2566ebeedd68838d815703d2436",
        )
        val json = Json { encodeDefaults = true }
        for ((case, digest) in expected) {
            val file = File(root, "$case/capture.json")
            require(file.isFile && file.length() in 1L..4_000_000L)
            val raw = file.readBytes()
            require(EvaluateCatalogReplay.sha256(raw) == digest)
            val capture = json.decodeFromString<Capture>(raw.decodeToString(throwOnInvalidSequence = true))
            require(capture.caseId == case)
            require(capture.discovery.provider == "app.tsuzuki.mangaall" && capture.discovery.language == "en")
            require(capture.inventories.size <= 6)
            require(capture.discovery.queryReceipts.map { it.query } == capture.discovery.queries)
            val candidates = capture.discovery.candidates.map { it.hid }.toSet()
            require(
                capture.inventories.all {
                    it.provider == capture.discovery.provider && it.facet == "en" && it.hid in candidates
                },
            )
            val diagnostic = capture.inventories.takeIf { it.isNotEmpty() }?.let {
                AnalyzeUnboundSequences().execute(it)
            }
            val report = Report(
                case,
                digest,
                capture.discovery,
                capture.overflowSources,
                capture.inventories,
                diagnostic,
            )
            val encoded = json.encodeToString(Report.serializer(), report)
            File(output, "$case.json").writeText(encoded)
            println("PENDING_ALIAS_REPLAY|$encoded")
        }
    }
}
