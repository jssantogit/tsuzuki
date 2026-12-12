package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class DiagnosticArchiveWriterTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun `archive becomes shareable only after all entries are closed`() {
        val destination = File(directory, "smoke.zip")
        val archive = writeDiagnosticArchive(destination) { zip ->
            zip.putNextEntry(ZipEntry("runtime.jsonl"))
            zip.write("event".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("smoke-report.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        assertEquals(destination, archive)
        ZipFile(archive).use { zip ->
            assertEquals(2, zip.size())
            assertEquals("event", zip.getInputStream(zip.getEntry("runtime.jsonl")).reader().readText())
            assertEquals("{}", zip.getInputStream(zip.getEntry("smoke-report.json")).reader().readText())
        }
        assertEquals(listOf("smoke.zip"), directory.list()?.toList())
    }

    @Test
    fun `revocation immediately before publication removes staging but preserves prior export`() {
        val destination = File(directory, "smoke.zip").apply { writeText("previous") }
        assertThrows(IllegalStateException::class.java) {
            writeDiagnosticArchive(destination, beforePublish = { error("revoked") }) { zip ->
                zip.putNextEntry(ZipEntry("smoke-report.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }
        assertEquals("previous", destination.readText())
        assertEquals(listOf("smoke.zip"), directory.list()?.toList())
    }

    @Test
    fun `failed replacement preserves last successful report`() {
        val destination = File(directory, "smoke.zip").apply { writeText("previous") }
        assertThrows(IllegalStateException::class.java) {
            writeDiagnosticArchive(destination) { zip ->
                zip.putNextEntry(ZipEntry("runtime.jsonl"))
                zip.write("partial".toByteArray())
                error("simulated export interruption")
            }
        }
        assertEquals("previous", destination.readText())
        assertEquals(listOf("smoke.zip"), directory.list()?.toList())
    }
}
