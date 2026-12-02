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
    fun `conflicting structured numbers cannot suggest chapter one or shared title anchors`() {
        val left = inventory(
            "mangadex:a",
            listOf(
                row("l1", "Ch. 1", "A new beginning").copy(rawNumber = 2.0),
                row("l2", "Ch. 1", "Another beginning").copy(rawNumber = 0.0),
                row("l3", "Ch. 1", "A fractional beginning").copy(rawNumber = 1.5),
                row("l4", "Ch. 3", "A verified beginning").copy(rawNumber = 3.0),
            ),
        )
        val right = inventory(
            "mangadot:b",
            listOf(
                row("r1", "Ch. 1", "A new beginning"),
                row("r2", "Ch. 3", "A verified beginning"),
            ),
        )
        val result = AnalyzeUnboundSequences().execute(listOf(left, right))
        result.inventories.first().conflictingNumberHints shouldBe 3
        result.inventories.first().chapterOne shouldBe 0
        result.inventories.first().wholeNumbers shouldBe 1
        result.pairs.single().sharedWholeNumbers shouldBe 1
        result.pairs.single().titleHints shouldBe listOf(SequenceTitleHint("l4", "r2", 3, 3))
    }

    @Test
    fun `raw numbers never fabricate an unknown label or replace a fractional label`() {
        val source = inventory(
            "mangadex:a",
            listOf(
                row("a", "Unknown", null).copy(rawNumber = 1.0),
                row("b", "Ch. 1.5", null).copy(rawNumber = 1.0),
                row("c", "Ch. 2", null),
                row("d", "Ch. 4", null).copy(rawNumber = -1.0),
            ),
        )
        val result = AnalyzeUnboundSequences().execute(listOf(source)).inventories.single()
        result.chapterOne shouldBe 0
        result.wholeNumbers shouldBe 2
        result.conflictingNumberHints shouldBe 1
        result.unknownLabels shouldBe 1
    }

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

    @Test
    fun `seasonal variants retain IDs and contradictory numbers stay visible`() {
        val source = inventory(
            "mangafire:a",
            listOf(
                row("a", "Ch. 89 - S2-1", "S2-1"),
                row("b", "Ch. 89 - S2-1", "S2-1"),
                row("c", "Ch. 90 - S2-1", "S2-1"),
                row("d", "Ch. 90 - S2-2", "S2-2"),
                row("e", "S2-3", "S2-3"),
            ),
        )
        val result = AnalyzeUnboundSequences().execute(listOf(source)).inventories.single()
        val season = result.seasonalSequences.single()
        season.releases.map { it.releaseId } shouldBe listOf("a", "b", "c", "d", "e")
        season.repeatedLocalNumbers shouldBe listOf(1)
        season.conflictingLocalNumbers shouldBe listOf(1)
        season.conflictingCollectionNumbers shouldBe listOf(90)
        season.observedOffsets shouldBe setOf(88, 89)
        season.releases.last().collectionNumber shouldBe null
        result.chapterOne shouldBe 0
    }

    @Test
    fun `seasons and volumes never share a diagnostic namespace`() {
        val source = inventory(
            "mangafire:a",
            listOf(
                row("a", "Vol. 1 Ch. 1 - S1-1", "S1-1", 1),
                row("b", "Vol. 2 Ch. 1 - S1-1", "S1-1", 2),
                row("c", "Ch. 1 - S2-1", "S2-1"),
                row("d", "Ch. 1 - S2-1", "S2-1", language = "es"),
            ),
            SourceInventoryStop.PAGE_LIMIT,
        )
        val result = AnalyzeUnboundSequences().execute(listOf(source)).inventories.single()
        result.seasonalSequences.map { it.season to it.volume } shouldBe listOf(1 to 1, 1 to 2, 2 to null)
        result.seasonalSequences.all { it.repeatedLocalNumbers.isEmpty() } shouldBe true
        result.chapterOne shouldBe 0
        result.foreignLanguage shouldBe 1
        result.stop shouldBe SourceInventoryStop.PAGE_LIMIT
    }

    @Test
    fun `contradictory season markers never count as plain chapter one or title hints`() {
        val left = inventory(
            "mangafire:a",
            listOf(row("a", "Ch. 1 - S2-1", "S2-2"), row("b", "Ch. 1", "S2-1")),
        )
        val right = inventory("mangafire:b", listOf(row("c", "Ch. 1", "S2-1")))
        val result = AnalyzeUnboundSequences().execute(listOf(left, right))
        result.inventories.map { it.chapterOne } shouldBe listOf(0, 0)
        result.inventories.map { it.unresolvedSeasonalLabels } shouldBe listOf(2, 1)
        result.pairs.single().titleHints shouldBe emptyList()
        result.pairs.single().sharedWholeNumbers shouldBe 0
    }
}
