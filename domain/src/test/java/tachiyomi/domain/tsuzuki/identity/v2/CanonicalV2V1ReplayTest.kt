package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery

class CanonicalV2V1ReplayTest {
    private val format = CatalogItemFormat.MANGA
    private val row = RecordedCatalogRow.from(
        CatalogItem("mal", "1", "Work", format = format, authors = listOf("Writer")),
    )
    private val query = RecordedCatalogQuery.from(CatalogQuery(query = "Work", format = format, limit = 25))
    private val search = RecordedCatalogCall(
        "mal",
        query = query,
        state = RecordedCallState.SUCCESS,
        rows = listOf(row),
        hasNext = false,
        total = 1,
    )
    private val detail = RecordedCatalogCall(
        "mal",
        detailId = "1",
        state = RecordedCallState.SUCCESS,
        rows = listOf(row),
    )

    @Test
    fun `unchanged legacy resolver runs against serialized exact observations`() = runTest {
        val tape = V1CatalogTape(providers = listOf("mal"), calls = listOf(search, detail))
        val bytes = Json.encodeToString(V1CatalogTape.serializer(), tape)
        val result = ReplayV1CatalogTape().execute(Json.decodeFromString<V1CatalogTape>(bytes), "Work", format)
        result.state shouldBe V1ReplayState.REPLAYED
        result.status shouldBe "RESOLVED"
        result.selected shouldBe EvidenceRef("mal", EvidenceEntity.WORK, "1")
    }

    @Test
    fun `wrong query geometry missing details and unused calls cannot masquerade as replay`() = runTest {
        val wrong = search.copy(query = query.copy(limit = 20))
        for (calls in listOf(listOf(wrong, detail), listOf(search), listOf(search, detail, detail))) {
            val result = ReplayV1CatalogTape().execute(
                V1CatalogTape(providers = listOf("mal"), calls = calls),
                "Work",
                format,
            )
            result.state shouldBe V1ReplayState.NOT_REPLAYABLE
        }
    }

    @Test
    fun `explicit adapter failure differs from unobserved or cancelled request`() = runTest {
        val failed = search.copy(state = RecordedCallState.FAILURE, rows = emptyList(), hasNext = null, total = null)
        val tape = V1CatalogTape(providers = listOf("mal"), calls = listOf(failed))
        val result = ReplayV1CatalogTape().execute(tape, "Work", format)
        result.state shouldBe V1ReplayState.REPLAYED
        result.status shouldBe "CATALOG_UNAVAILABLE"
        val cancelled = tape.copy(calls = listOf(failed.copy(state = RecordedCallState.CANCELLED)))
        ReplayV1CatalogTape().execute(cancelled, "Work", format).state shouldBe V1ReplayState.NOT_REPLAYABLE
    }

    @Test
    fun `duplicate exact titles are not converted into one work by tape`() = runTest {
        val rival = row.copy(id = "2")
        val ambiguous = search.copy(rows = listOf(row, rival), total = 2)
        val tape = V1CatalogTape(providers = listOf("mal"), calls = listOf(ambiguous))
        val result = ReplayV1CatalogTape().execute(tape, "Work", format)
        result.state shouldBe V1ReplayState.REPLAYED
        result.status shouldBe "CATALOG_AMBIGUOUS"
        result.selected shouldBe null
    }
}
