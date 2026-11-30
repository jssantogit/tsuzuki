package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CanonicalV2SequenceDiagnosticTest {
    private fun row(id: String, label: String, title: String?, volume: Int? = null, language: String? = "en") =
        UnboundSourceRelease(id, label, volume, title, language)

    private fun inventory(
        hid: String,
        rows: List<UnboundSourceRelease>,
        stop: SourceInventoryStop = SourceInventoryStop.TERMINAL,
    ) = UnboundSourceInventory("app.tsuzuki.mangaall", "en", hid, 9, 1, stop, rows)

    @Test
    fun `unique titles report offsets without establishing edition or chapter identity`() {
        val left = inventory("mangadex:a", listOf(row("l", "Ch. 1", "A new beginning")))
        val right = inventory("mangadot:b", listOf(row("r", "Ch. 3", "A New Beginning")))
        val result = AnalyzeUnboundSequences().execute(listOf(left, right))
        val pair = result.pairs.single()
        pair.titleHints shouldBe listOf(SequenceTitleHint("l", "r", 1, 3))
        pair.offsets shouldBe setOf(2)
        pair.sharedWholeNumbers shouldBe 0
    }

    @Test
    fun `duplicate titles and generic numeric titles cannot suggest anchors`() {
        val left = inventory(
            "mangadex:a",
            listOf(
                row("l1", "Ch. 1", "A new beginning"),
                row("l2", "Ch. 1", "A new beginning"),
                row("l3", "Ch. 2", "Chapter 2"),
            ),
        )
        val right = inventory(
            "mangadot:b",
            listOf(row("r1", "Ch. 1", "A new beginning"), row("r2", "Ch. 2", "Chapter 2")),
        )
        val result = AnalyzeUnboundSequences().execute(listOf(left, right))
        result.pairs.single().titleHints shouldBe emptyList()
        result.inventories.first().repeatedNumbers shouldBe listOf(1)
    }

    @Test
    fun `unknown languages and differing explicit volumes never become title hints`() {
        val left = inventory(
            "mangadex:a",
            listOf(row("l1", "Ch. 1", "A new beginning", 1), row("l2", "Ch. 2", "An uncertain end", language = null)),
        )
        val right = inventory(
            "mangadot:b",
            listOf(row("r1", "Ch. 1", "A new beginning", 2), row("r2", "Ch. 2", "An uncertain end")),
            SourceInventoryStop.PAGE_LIMIT,
        )
        val result = AnalyzeUnboundSequences().execute(listOf(left, right))
        result.pairs.single().titleHints shouldBe emptyList()
        result.pairs.single().conflictingTitleVolumes shouldBe 1
        result.inventories.first().unknownLanguage shouldBe 1
        result.inventories.last().stop shouldBe SourceInventoryStop.PAGE_LIMIT
    }
}
