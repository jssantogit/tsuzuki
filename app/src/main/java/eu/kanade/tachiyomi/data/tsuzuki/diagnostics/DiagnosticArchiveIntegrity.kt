package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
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
) {
    fun status(): SmokeArchiveStatus {
        if (lanes.keys != setOf("runtime.jsonl", "catalog.jsonl")) return SmokeArchiveStatus.INVALID
        val complete = lanes.values.all { summary ->
            val fields = summary.split(' ').toSet()
            "export_complete=true" in fields && "window_start_before_retained=false" in fields
        }
        return if (complete && logcatFailures.isEmpty()) {
            SmokeArchiveStatus.RETAINED_EXPORT_OK
        } else {
            SmokeArchiveStatus.PARTIAL
        }
    }
}

private val archiveJson = Json { ignoreUnknownKeys = true }

/** Verify the archive directory and bounded manifest, not the CRC of every large log entry. */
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
        if (names.size != required.size || names.toSet() != required) return@archive SmokeArchiveStatus.INVALID
        val entry = zip.getEntry("archive-integrity.json")
        if (entry.size !in 1..65_536) return@archive SmokeArchiveStatus.INVALID
        val bytes = ByteArray(entry.size.toInt())
        java.io.DataInputStream(zip.getInputStream(entry)).use {
            it.readFully(bytes)
            if (it.read() != -1) return@archive SmokeArchiveStatus.INVALID
        }
        val integrity = archiveJson.decodeFromString(DiagnosticArchiveIntegrity.serializer(), bytes.decodeToString())
        if (integrity.schemaVersion != 1 || integrity.runId != report.runId) return@archive SmokeArchiveStatus.INVALID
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
