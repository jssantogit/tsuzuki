package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import java.io.File

/** Explicit replay of metadata only, not an edition or chapter oracle. */
class RealSequenceDiagnosticRunner {
    @Serializable
    data class LabelObservation(
        val label: String,
        val type: String,
        val number: Int?,
        val part: Int?,
        val suffix: String?,
        val confidence: Double,
        val volumeConflict: Boolean,
        val exactNumbering: String?,
    )

    @Serializable
    data class Report(
        val captureSha256: String,
        val diagnostic: UnboundSequenceDiagnostic?,
        val labelsByHid: Map<String, List<LabelObservation>>,
    )

    @Test
    fun replayRealInventories() {
        val input = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_FILE")))
        require(input.isFile && input.length() in 1L..4_000_000L)
        val bytes = input.readBytes()
        val digest = EvaluateCatalogReplay.sha256(bytes)
        require(digest == System.getenv("CANONICAL_V2_SEQUENCE_SHA256"))
        val doc = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        val inventories = Json.decodeFromJsonElement<List<UnboundSourceInventory>>(doc.getValue("inventories"))
        val parser = ParseCanonicalChapterLabel()
        val volumes = ParseCanonicalChapterVolume()
        val labels = inventories.associate { inventory ->
            inventory.hid to inventory.releases.map { release ->
                val parsed = parser.execute(release.label)
                val volume = volumes.assessSourceVolume(release.label, release.volume)
                LabelObservation(
                    release.label,
                    parsed.type.name,
                    parsed.baseNumber,
                    parsed.part,
                    parsed.alphaSuffix,
                    parsed.confidence,
                    volume.rejection != null,
                    parser.previewExactNumbering(release.label)?.sortKey,
                )
            }
        }
        val diagnostic = inventories.takeIf { it.isNotEmpty() }?.let(AnalyzeUnboundSequences()::execute)
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_OUTPUT")))
        require(!output.exists())
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(Report.serializer(), Report(digest, diagnostic, labels)))
    }
}
