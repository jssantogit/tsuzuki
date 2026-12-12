package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipFile

enum class SmokeArchiveStatus {
    NOT_CHECKED,
    RETAINED_EXPORT_OK,
    PARTIAL,
    INVALID,
}

/** Export evidence, not a claim that every event generated during the capture survived. */
@Serializable
data class DiagnosticArchiveIntegrity(
    val schemaVersion: Int = 1,
    val runId: String? = null,
    val captureId: String? = null,
    val startMillis: Long? = null,
    val endMillis: Long? = null,
    val lanes: Map<String, String>,
    val logcatFailures: List<String>,
    val traceSummaryComplete: Boolean? = null,
    val exportPhaseMillis: Map<String, Long> = emptyMap(),
) {
    fun status(): SmokeArchiveStatus {
        if (lanes.keys != setOf("runtime.jsonl", "catalog.jsonl")) return SmokeArchiveStatus.INVALID
        val complete = lanes.values.all { summary ->
            val fields = summary.split(' ').toSet()
            "export_complete=true" in fields && "window_start_before_retained=false" in fields
        }
        return if (complete && logcatFailures.isEmpty() && traceSummaryComplete != false) {
            SmokeArchiveStatus.RETAINED_EXPORT_OK
        } else {
            SmokeArchiveStatus.PARTIAL
        }
    }
}

private val archiveJson = Json { ignoreUnknownKeys = true }

/** Verify the directory, manifest and v2 report CRCs; raw log lanes are not reread here. */
internal fun inspectSmokeArchive(file: File, report: MangaAllSmokeReport): SmokeArchiveStatus = runCatching {
    ZipFile(file).use archive@{ zip ->
        val names = zip.entries().asSequence().map { it.name }.toList()
        val required = setOf(
            "runtime.jsonl",
            "catalog.jsonl",
            "report.txt",
            "smoke-report.json",
            "archive-integrity.json",
        )
        if (!names.containsAll(required) || names.size != names.toSet().size) return@archive SmokeArchiveStatus.INVALID
        val entry = zip.getEntry("archive-integrity.json")
        if (entry.size !in 1..65_536) return@archive SmokeArchiveStatus.INVALID
        val bytes = ByteArray(entry.size.toInt())
        java.io.DataInputStream(zip.getInputStream(entry)).use {
            it.readFully(bytes)
            if (it.read() != -1) return@archive SmokeArchiveStatus.INVALID
        }
        val integrity = archiveJson.decodeFromString(DiagnosticArchiveIntegrity.serializer(), bytes.decodeToString())
        if (integrity.runId != report.runId) return@archive SmokeArchiveStatus.INVALID
        val expectedEntries = when (integrity.schemaVersion) {
            1 -> required
            2 -> required + "mangaall-trace-summary.json"
            else -> return@archive SmokeArchiveStatus.INVALID
        }
        if (names.toSet() != expectedEntries) return@archive SmokeArchiveStatus.INVALID
        if (CRC32().apply { update(bytes) }.value != entry.crc) return@archive SmokeArchiveStatus.INVALID
        if (integrity.schemaVersion == 2) {
            if (integrity.traceSummaryComplete == null) return@archive SmokeArchiveStatus.INVALID
            if (!verifySmokeEntry(zip, "mangaall-trace-summary.json", 32L * 1024 * 1024)) {
                return@archive SmokeArchiveStatus.INVALID
            }
            if (!verifySmokeEntry(zip, "smoke-report.json", 16L * 1024 * 1024)) {
                return@archive SmokeArchiveStatus.INVALID
            }
        }
        val expectedWindow = report.captureEndMillis != null
        if (expectedWindow) {
            if (integrity.captureId != report.captureId ||
                integrity.startMillis != report.captureStartMillis ||
                integrity.endMillis != report.captureEndMillis
            ) {
                return@archive SmokeArchiveStatus.INVALID
            }
        } else if (integrity.captureId != null || integrity.startMillis != null || integrity.endMillis != null) {
            return@archive SmokeArchiveStatus.INVALID
        }
        val status = integrity.status()
        if (status == SmokeArchiveStatus.RETAINED_EXPORT_OK && (!report.captureComplete || !expectedWindow)) {
            SmokeArchiveStatus.PARTIAL
        } else {
            status
        }
    }
}.getOrDefault(SmokeArchiveStatus.INVALID)

/** Bound decompression and memory use when checking derived reports; never inflate whole log lanes. */
private fun verifySmokeEntry(zip: ZipFile, name: String, maxBytes: Long): Boolean {
    val entry = zip.getEntry(name) ?: return false
    if (entry.size !in 1..maxBytes || entry.crc < 0) return false
    val crc = CRC32()
    var total = 0L
    zip.getInputStream(entry).use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > entry.size || total > maxBytes) return false
            crc.update(buffer, 0, count)
        }
    }
    return total == entry.size && crc.value == entry.crc
}
