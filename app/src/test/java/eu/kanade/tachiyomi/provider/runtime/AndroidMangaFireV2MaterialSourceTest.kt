package eu.kanade.tachiyomi.provider.runtime

import android.content.Context
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Test
import tachiyomi.core.provider.runtime.MangaFireV2MaterialSource
import java.nio.file.Files

class AndroidMangaFireV2MaterialSourceTest {
    private val signingHex = "11".repeat(32)
    private val responseHex = "22".repeat(32)
    private val payload = """{"prefix":"site","sign":"$signingHex","data":"$responseHex"}"""
    private val homepage = """<script src="https://cdn.mangafire.to/assets/polyfill-ab12.js"></script>"""

    @Test
    fun `runtime homepage and key snapshot become cached session material`(): Unit = runBlocking {
        var homes = 0
        var extracts = 0
        val source = source(
            homepageLoader = {
                homes++
                homepage
            },
            keyExtractor = { scriptUrl, _ ->
                extracts++
                scriptUrl shouldBe "https://cdn.mangafire.to/assets/polyfill-ab12.js"
                payload
            },
        )
        source.current().shouldNotBeNull()
        source.current().shouldNotBeNull()
        homes shouldBe 1
        extracts shouldBe 1
    }

    @Test
    fun `failed homepage acquisition reports a closed failure code`(): Unit = runBlocking {
        val events = mutableListOf<tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic>()
        val source = AndroidMangaFireV2MaterialSource(
            context = mockk(relaxed = true),
            client = OkHttpClient(),
            userAgent = { "fixture-agent" },
            homepageLoader = { null },
            diagnosticSink = { events += it },
        )
        source.current().shouldBeNull()
        events.map { it.phase } shouldBe listOf(
            tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic.Phase.STARTED,
            tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic.Phase.FAILED,
        )
        events.last().failure shouldBe
            tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_FAILED
        events.none { it.toString().contains(signingHex) } shouldBe true
    }

    @Test
    fun `missing homepage script or invalid keys stay unavailable`(): Unit = runBlocking {
        source(homepageLoader = { "<html></html>" }).current().shouldBeNull()
        source(
            homepageLoader = { homepage },
            keyExtractor = { _, _ -> """{"prefix":"site"}""" },
        ).current().shouldBeNull()
        source(homepageLoader = { null }).current().shouldBeNull()
    }

    @Test
    fun `retired key recovery reloads the live snapshot`(): Unit = runBlocking {
        var extracts = 0
        val rotated = """{"prefix":"next","sign":"$signingHex","data":"$responseHex"}"""
        val source = source(
            homepageLoader = { homepage },
            keyExtractor = { _, _ ->
                extracts++
                if (extracts == 1) payload else rotated
            },
        )
        source.current().shouldNotBeNull()
        source.refreshAfterRetirement().shouldNotBeNull()
        extracts shouldBe 2
    }

    @Test
    fun `factory wiring reports a configured MangaFire v2 material source`() {
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns Files.createTempDirectory("mangafire-factory").toFile()
        val managedFiles = mockk<ProviderManagedFileStore>(relaxed = true)
        val absent = ProviderHostInvocationFactory(context = context, managedFiles = managedFiles)
        absent.hasMangaFireV2MaterialSource shouldBe false
        val present = ProviderHostInvocationFactory(
            context = context,
            managedFiles = managedFiles,
            mangaFireV2MaterialSource = MangaFireV2MaterialSource { null },
        )
        present.hasMangaFireV2MaterialSource shouldBe true
    }

    private fun source(
        homepageLoader: suspend () -> String? = { homepage },
        keyExtractor: suspend (String, String) -> String? = { _, _ -> payload },
        clockMs: () -> Long = { 1_000L },
    ) = AndroidMangaFireV2MaterialSource(
        context = mockk(relaxed = true),
        client = OkHttpClient(),
        userAgent = { "fixture-agent" },
        homepageLoader = homepageLoader,
        keyExtractor = keyExtractor,
        clockMs = clockMs,
        validityWindowMs = 60_000L,
    )
}
