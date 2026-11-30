package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import java.io.File

/** Retain all release IDs, volumes and nested numbering without assigning chapters. */
class NestedSequenceReplayRunner {
    @Serializable
    data class Observation(
        val hid: String,
        val release: UnboundSourceRelease,
        val numbering: NestedChapterNumbering,
    )

    @Serializable
    data class Report(
        val captureSha256: String,
        val observations: List<Observation>,
        val inventory: List<UnboundSourceInventory>,
        val oracleStatus: String = "UNREVIEWED",
    )

    @Test
    fun replayNestedNumbering() {
        val input = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_FILE")))
        require(input.isFile && input.length() in 1L..4_000_000L)
        val raw = input.readBytes()
        val digest = EvaluateCatalogReplay.sha256(raw)
        require(digest == System.getenv("CANONICAL_V2_SEQUENCE_SHA256"))
        val doc = Json.parseToJsonElement(raw.decodeToString()).jsonObject
        val inventory = Json.decodeFromJsonElement<List<UnboundSourceInventory>>(doc.getValue("inventories"))
        require(inventory.size in 1..8)
        val observer = ObserveNestedChapterNumbering()
        val observations = inventory.flatMap { source ->
            source.releases.mapNotNull { release ->
                observer.execute(release)?.let { Observation(source.hid, release, it) }
            }
        }
        val output = File(requireNotNull(System.getenv("CANONICAL_V2_SEQUENCE_OUTPUT")))
        require(!output.exists())
        output.parentFile?.mkdirs()
        output.writeText(Json.encodeToString(Report.serializer(), Report(digest, observations, inventory)))
    }
}
