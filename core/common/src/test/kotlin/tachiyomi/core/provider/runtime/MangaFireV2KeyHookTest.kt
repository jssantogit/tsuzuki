package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText

class MangaFireV2KeyHookTest {
    @Test
    fun `document start hook captures importKey only when installed before the page event`() {
        val node = listOf("node", "nodejs").firstOrNull { commandExists(it) }
        assumeTrue(node != null, "node is unavailable")
        val fixture = locateFixture()
        assumeTrue(fixture != null, "hook fixture is missing")

        val hookFile = Files.createTempFile("mangafire-hook", ".js")
        val triggerFile = Files.createTempFile("mangafire-trigger", ".js")
        val publishFile = Files.createTempFile("mangafire-publish", ".js")
        val statusFile = Files.createTempFile("mangafire-status", ".js")
        hookFile.writeText(MangaFireV2KeyHook.DOCUMENT_START)
        triggerFile.writeText(
            MangaFireV2KeyHook.trigger("https://mangafire.to/assets/polyfill-fixture.js"),
        )
        publishFile.writeText(MangaFireV2KeyHook.PUBLISH)
        statusFile.writeText(MangaFireV2KeyHook.STATUS)
        try {
            val process = ProcessBuilder(
                node,
                fixture.toString(),
                hookFile.toString(),
                triggerFile.toString(),
                publishFile.toString(),
                statusFile.toString(),
            )
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(20, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            finished shouldBe true
            val output = process.inputStream.bufferedReader().readText()
            process.exitValue() shouldBe 0
            output.contains("\"status\":\"PASSED\"") shouldBe true
            output.contains("11".repeat(32)) shouldBe false
        } finally {
            Files.deleteIfExists(hookFile)
            Files.deleteIfExists(triggerFile)
            Files.deleteIfExists(publishFile)
            Files.deleteIfExists(statusFile)
        }
    }

    private fun commandExists(command: String): Boolean =
        runCatching {
            ProcessBuilder("sh", "-c", "command -v $command").start().waitFor() == 0
        }.getOrDefault(false)

    private fun locateFixture(): Path? {
        val candidates = listOf(
            Path.of("src/test/js/mangafire_key_hook_fixture.mjs"),
            Path.of("core/common/src/test/js/mangafire_key_hook_fixture.mjs"),
        )
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }
}
