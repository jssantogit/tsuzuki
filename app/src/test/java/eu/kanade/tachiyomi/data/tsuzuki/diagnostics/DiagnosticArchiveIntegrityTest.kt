package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class DiagnosticArchiveIntegrityTest {
    @TempDir
    lateinit var directory: File

    private val report = MangaAllSmokeReport(
        runId = "00000000-0000-0000-0000-000000000003",
        startedAtMillis = 10,
        captureComplete = true,
        captureId = "00000000-0000-0000-0000-000000000004",
        captureStartMillis = 10,
        captureEndMillis = 50,
    )

    private val clean = "records=10 export_complete=true window_start_before_retained=false"
    private val manifest = DiagnosticArchiveIntegrity(
        runId = report.runId,
        captureId = report.captureId,
        startMillis = report.captureStartMillis,
        endMillis = report.captureEndMillis,
        lanes = mapOf("runtime.jsonl" to clean, "catalog.jsonl" to clean),
        logcatFailures = emptyList(),
    )

    @Test
    fun `valid retained export remains distinct from capture completeness`() {
        val archive = write(manifest)
        inspectSmokeArchive(archive, report) shouldBe SmokeArchiveStatus.RETAINED_EXPORT_OK
        inspectSmokeArchive(archive, report.copy(captureComplete = false)) shouldBe SmokeArchiveStatus.PARTIAL
    }

    @Test
    fun `writer losses coverage warnings and logcat failures mark export partial`() {
        for (summary in listOf(
            "export_complete=false window_start_before_retained=false",
            "export_complete=true window_start_before_retained=true",
            "export_complete=true",
            "unrelated_export_complete=true window_start_before_retained=false",
        )) {
            val archive = write(manifest.copy(lanes = manifest.lanes + ("catalog.jsonl" to summary)))
            inspectSmokeArchive(archive, report) shouldBe SmokeArchiveStatus.PARTIAL
        }
        val archive = write(manifest.copy(logcatFailures = listOf("output_truncated")))
        inspectSmokeArchive(archive, report) shouldBe SmokeArchiveStatus.PARTIAL
    }

    @Test
    fun `wrong run wrong window and missing required entries cannot be shared`() {
        inspectSmokeArchive(write(manifest.copy(runId = "wrong")), report) shouldBe SmokeArchiveStatus.INVALID
        inspectSmokeArchive(write(manifest.copy(endMillis = 51)), report) shouldBe SmokeArchiveStatus.INVALID
        inspectSmokeArchive(write(manifest, omit = "catalog.jsonl"), report) shouldBe SmokeArchiveStatus.INVALID
        val broken = File(directory, "broken.zip").apply { writeText("not a zip") }
        inspectSmokeArchive(broken, report) shouldBe SmokeArchiveStatus.INVALID
    }

    @Test
    fun `current six-entry smoke archive is shareable and projection loss is partial`() {
        val current = manifest.copy(schemaVersion = 2, traceSummaryComplete = true)
        inspectSmokeArchive(write(current), report) shouldBe SmokeArchiveStatus.RETAINED_EXPORT_OK
        inspectSmokeArchive(write(current.copy(traceSummaryComplete = false)), report) shouldBe
            SmokeArchiveStatus.PARTIAL
        inspectSmokeArchive(write(current.copy(traceSummaryComplete = null)), report) shouldBe
            SmokeArchiveStatus.INVALID
        inspectSmokeArchive(write(current, omit = "mangaall-trace-summary.json"), report) shouldBe
            SmokeArchiveStatus.INVALID
        inspectSmokeArchive(write(current, trace = ""), report) shouldBe SmokeArchiveStatus.INVALID
    }

    @Test
    fun `production report encoders produce a recoverable six-entry archive`() {
        val current = manifest.copy(schemaVersion = 2, traceSummaryComplete = true)
        val archive = write(current)
        inspectSmokeArchive(archive, report) shouldBe SmokeArchiveStatus.RETAINED_EXPORT_OK
        ZipFile(archive).use { zip ->
            val smoke = zip.getInputStream(zip.getEntry("smoke-report.json")).bufferedReader().use { it.readText() }
            Json.decodeFromString(MangaAllSmokeReport.serializer(), smoke) shouldBe report
            val trace = zip.getInputStream(zip.getEntry("mangaall-trace-summary.json"))
                .bufferedReader().use { it.readText() }
            val root = Json.parseToJsonElement(trace).jsonObject
            root.getValue("runId").jsonPrimitive.content shouldBe report.runId
            root.getValue("projectionComplete").jsonPrimitive.content shouldBe "true"
            zip.size() shouldBe 6
        }
    }

    private fun write(
        value: DiagnosticArchiveIntegrity,
        omit: String? = null,
        trace: String = MangaAllTraceSummary().encode(clean, report),
    ): File =
        writeDiagnosticArchive(File(directory, "test.zip")) { zip ->
            val entries = mapOf(
                "runtime.jsonl" to "",
                "catalog.jsonl" to "",
                "report.txt" to "",
                "smoke-report.json" to Json.encodeToString(MangaAllSmokeReport.serializer(), report),
                "archive-integrity.json" to Json.encodeToString(DiagnosticArchiveIntegrity.serializer(), value),
            )
            val versioned = if (value.schemaVersion == 2) {
                entries + ("mangaall-trace-summary.json" to trace)
            } else {
                entries
            }
            versioned.filterKeys { it != omit }.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data.toByteArray())
                zip.closeEntry()
            }
        }
}
