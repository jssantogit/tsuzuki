package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.base.BasePreferences
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** One recoverable private journal, with a separate shareable completed ZIP. */
@Inject
@SingleIn(AppScope::class)
class MangaAllSmokeStore(context: Context, private val preferences: BasePreferences) {
    private val journalDir = File(context.noBackupFilesDir, "tsuzuki/smoke-test")
    private val archiveDir = File(context.cacheDir, "tsuzuki-smoke")
    private val journal = File(journalDir, "latest.json")
    private val json = Json { ignoreUnknownKeys = true }

    fun allowed(): Boolean = !preferences.incognitoMode.get()

    fun encode(report: MangaAllSmokeReport): String =
        json.encodeToString(MangaAllSmokeReport.serializer(), report)

    fun read(): MangaAllSmokeReport? {
        if (!allowed() || !journal.isFile) return null
        return json.decodeFromString(MangaAllSmokeReport.serializer(), journal.readText())
    }

    fun save(report: MangaAllSmokeReport) {
        check(allowed()) { "Smoke journal persistence disabled" }
        check(journalDir.isDirectory || journalDir.mkdirs()) { "Smoke journal directory unavailable" }
        val staging = File.createTempFile("journal-", ".partial", journalDir)
        try {
            staging.outputStream().use { stream ->
                stream.write(encode(report).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            check(allowed()) { "Smoke journal persistence revoked" }
            Files.move(
                staging.toPath(),
                journal.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            staging.delete()
        }
    }

    fun archive(report: MangaAllSmokeReport): File {
        val id = UUID.fromString(report.runId).toString()
        check(id == report.runId) { "Invalid smoke run identifier" }
        return File(archiveDir, "tsuzuki-smoke-$id.zip")
    }

    fun inspectArchive(report: MangaAllSmokeReport): SmokeArchiveStatus =
        if (allowed()) inspectSmokeArchive(archive(report), report) else SmokeArchiveStatus.INVALID

    fun retainLatestArchive(report: MangaAllSmokeReport) {
        val current = archive(report)
        if (!current.isFile) return
        archiveDir.listFiles().orEmpty().filter { it != current }.forEach { it.delete() }
    }

    /** Revoke only this run; do not delete an unrelated archive or manual history. */
    fun discard(report: MangaAllSmokeReport) {
        val savedId = runCatching {
            json.decodeFromString(MangaAllSmokeReport.serializer(), journal.readText()).runId
        }.getOrNull()
        if (savedId == report.runId) journal.delete()
        archive(report).delete()
    }

    fun clear(): Boolean {
        val journalCleared = !journalDir.exists() || journalDir.deleteRecursively()
        val archiveCleared = !archiveDir.exists() || archiveDir.deleteRecursively()
        return journalCleared && archiveCleared
    }
}
