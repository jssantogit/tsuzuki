package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipOutputStream

/**
 * Publish only a closed ZIP. A failed or interrupted replacement leaves the previous report intact.
 * The staging file lives in the same directory and is never offered for sharing.
 */
internal fun writeDiagnosticArchive(
    destination: File,
    beforePublish: () -> Unit = {},
    write: (ZipOutputStream) -> Unit,
): File {
    val parent = requireNotNull(destination.absoluteFile.parentFile)
    check(parent.isDirectory || parent.mkdirs()) { "Diagnostic export directory unavailable" }
    val staging = File.createTempFile("diagnostic-", ".partial", parent)
    try {
        ZipOutputStream(staging.outputStream().buffered()).use(write)
        beforePublish()
        Files.move(
            staging.toPath(),
            destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        return destination
    } finally {
        staging.delete()
    }
}
