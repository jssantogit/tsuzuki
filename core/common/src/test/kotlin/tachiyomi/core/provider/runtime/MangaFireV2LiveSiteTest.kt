package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class MangaFireV2LiveSiteTest {
    @Test
    fun `live mangafire search and chapter page list succeed when the site is reachable`() {
        assumeTrue(reachable(), "mangafire.to is offline")
        val script = locateProbe()
        assumeTrue(script != null, "live probe script is missing")
        val python = listOf("python3", "python").firstOrNull { commandExists(it) }
        assumeTrue(python != null, "python is unavailable")

        val process = ProcessBuilder(python, script.toString())
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(120, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
        }
        assumeTrue(finished, "live probe timed out")
        val output = process.inputStream.bufferedReader().readText().trim().lineSequence().last()
        if (process.exitValue() == 2) {
            assumeTrue(false, output)
        }
        process.exitValue() shouldBe 0
        output.contains("\"status\": \"PASSED\"") shouldBe true
        output.contains("\"searchTitles\":") shouldBe true
        output.contains("\"pageCount\":") shouldBe true
    }

    private fun reachable(): Boolean = runCatching {
        InetAddress.getByName("mangafire.to")
        true
    }.getOrDefault(false)

    private fun commandExists(command: String): Boolean =
        runCatching {
            ProcessBuilder("sh", "-c", "command -v $command").start().waitFor() == 0
        }.getOrDefault(false)

    private fun locateProbe(): Path? {
        val candidates = listOf(
            Path.of("src/test/python/mangafire_live_probe.py"),
            Path.of("core/common/src/test/python/mangafire_live_probe.py"),
        )
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }
}
