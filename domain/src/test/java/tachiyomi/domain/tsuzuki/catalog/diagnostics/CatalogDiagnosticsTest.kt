package tachiyomi.domain.tsuzuki.catalog.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationGroup
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.collapseFastCatalogPresentationWithGroups
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException

class CatalogDiagnosticsTest {

    @Test
    fun `detailed capture identifies the representative and rating evidence suppressed by title grouping`() {
        val representative = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "m1", "bangumi" to "b1"),
        )
        val suppressed = CatalogItem(
            provider = "mal",
            providerId = "m1",
            title = "OnePiece",
            format = CatalogItemFormat.MANGA,
            score = CatalogScore(provider = "mal", value = 8.9, maxValue = 10.0),
        )
        val rows = listOf(suppressed, representative)
        val projection = collapseFastCatalogPresentationWithGroups(rows)
        projection.items shouldBe listOf(representative)
        projection.groups shouldBe listOf(
            CatalogPresentationGroup(representative, listOf(suppressed)),
        )

        val recorder = RecordingRecorder(detailedCaptureActive = true)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )

        trace.recordCatalogProjection(
            recorder = recorder,
            inputItems = rows,
            projection = projection,
            stage = DiagnosticStage.RECONCILE,
        )
        trace.recordCatalogRenderReady(recorder, projection.items)

        val suppressedEvent = recorder.events.single {
            it.name == DiagnosticEventName.CATALOG_PROJECTION_MEMBER &&
                it.outcome == DiagnosticOutcome.REJECTED
        }
        suppressedEvent.attributes["catalog_item_ref"] shouldBe DiagnosticAttributeValue.Text("b".repeat(32))
        suppressedEvent.attributes["representative_item_ref"] shouldBe
            DiagnosticAttributeValue.Text("a".repeat(32))
        suppressedEvent.attributes["rating_evidence_dropped"] shouldBe
            DiagnosticAttributeValue.Flag(true)
        suppressedEvent.attributes["dropped_rating_source_count"] shouldBe
            DiagnosticAttributeValue.Number(1L)

        val suppressedSnapshot = recorder.events.single {
            it.name == DiagnosticEventName.CATALOG_ITEM_SNAPSHOT &&
                it.attributes["catalog_item_ref"] == DiagnosticAttributeValue.Text("b".repeat(32))
        }
        suppressedSnapshot.attributes["rating_source_count"] shouldBe DiagnosticAttributeValue.Number(1L)
        val representativeSnapshot = recorder.events.first {
            it.name == DiagnosticEventName.CATALOG_ITEM_SNAPSHOT &&
                it.attributes["catalog_item_ref"] == DiagnosticAttributeValue.Text("a".repeat(32))
        }
        representativeSnapshot.attributes["external_id_count"] shouldBe DiagnosticAttributeValue.Number(2L)
        recorder.events.count { it.name == DiagnosticEventName.CATALOG_IDENTITY_LINK } shouldBe 2
        recorder.events.any { it.name == DiagnosticEventName.CATALOG_RENDER_READY } shouldBe true
    }

    @Test
    fun `suppressed rating evidence is counted when the representative has the same provider`() {
        val representative = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "m1", "bangumi" to "b1"),
            score = CatalogScore(provider = "mal", value = 8.2, maxValue = 10.0),
        )
        val suppressed = CatalogItem(
            provider = "mal",
            providerId = "m1",
            title = "OnePiece",
            format = CatalogItemFormat.MANGA,
            score = CatalogScore(provider = "mal", value = 9.1, maxValue = 10.0),
        )
        val rows = listOf(suppressed, representative)
        val projection = collapseFastCatalogPresentationWithGroups(rows)
        projection.items shouldBe listOf(representative)

        val recorder = RecordingRecorder(detailedCaptureActive = true)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        trace.recordCatalogProjection(
            recorder = recorder,
            inputItems = rows,
            projection = projection,
            stage = DiagnosticStage.RECONCILE,
        )

        val suppressedEvent = recorder.events.single {
            it.name == DiagnosticEventName.CATALOG_PROJECTION_MEMBER &&
                it.outcome == DiagnosticOutcome.REJECTED
        }
        suppressedEvent.attributes["rating_evidence_dropped"] shouldBe
            DiagnosticAttributeValue.Flag(true)
        suppressedEvent.attributes["dropped_rating_source_count"] shouldBe
            DiagnosticAttributeValue.Number(1L)
    }

    @Test
    fun `verified crosswalk evidence retained in the representative is not marked dropped`() {
        val representative = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Naruto",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "m1"),
            scores = listOf(
                CatalogScore(provider = "kitsu", value = 80.0, maxValue = 100.0),
                CatalogScore(provider = "mal", value = 8.5, maxValue = 10.0),
            ),
            tsuzukiRating = TsuzukiRating(
                value = 8.7,
                sources = listOf(
                    TsuzukiRatingSource(providerId = "kitsu", value = 8.7, maxValue = 10.0),
                    TsuzukiRatingSource(providerId = "mal", value = 8.5, maxValue = 10.0),
                ),
            ),
        )
        val suppressed = CatalogItem(
            provider = "mal",
            providerId = "m1",
            title = "Naruto",
            format = CatalogItemFormat.MANGA,
            score = CatalogScore(provider = "mal", value = 9.1, maxValue = 10.0),
            tsuzukiRating = TsuzukiRating(
                value = 9.1,
                sources = listOf(TsuzukiRatingSource(providerId = "mal", value = 9.1, maxValue = 10.0)),
            ),
        )
        val group = CatalogPresentationGroup(
            representative = representative,
            suppressed = listOf(suppressed),
            suppressedEvidenceRetained = setOf("mal" to "m1"),
        )
        val projection = CatalogPresentationProjection(listOf(representative), listOf(group))
        val recorder = RecordingRecorder(detailedCaptureActive = true)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )

        trace.recordCatalogProjection(
            recorder = recorder,
            inputItems = listOf(representative, suppressed),
            projection = projection,
            stage = DiagnosticStage.MATCH,
        )

        val suppressedEvent = recorder.events.single {
            it.name == DiagnosticEventName.CATALOG_PROJECTION_MEMBER &&
                it.outcome == DiagnosticOutcome.REJECTED
        }
        suppressedEvent.attributes["rating_evidence_dropped"] shouldBe
            DiagnosticAttributeValue.Flag(true)
        suppressedEvent.attributes["dropped_rating_source_count"] shouldBe
            DiagnosticAttributeValue.Number(0L)
        suppressedEvent.attributes["dropped_tsuzuki_rating_present"] shouldBe
            DiagnosticAttributeValue.Flag(true)
    }

    @Test
    fun `per item catalog diagnostics stay silent outside detailed capture`() {
        val item = CatalogItem("mal", "m1", "Naruto", format = CatalogItemFormat.MANGA)
        val projection = collapseFastCatalogPresentationWithGroups(listOf(item))
        val recorder = RecordingRecorder(detailedCaptureActive = false)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )

        trace.recordCatalogProjection(
            recorder = recorder,
            inputItems = listOf(item),
            projection = projection,
            stage = DiagnosticStage.SEARCH,
        )

        recorder.events.map { it.name } shouldBe listOf(
            DiagnosticEventName.WORKFLOW_STARTED,
            DiagnosticEventName.CATALOG_PRESENTATION_PROJECTED,
        )
    }

    @Test
    fun `provider selection records active and actually selected providers`() {
        val recorder = RecordingRecorder(detailedCaptureActive = false)
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )

        trace.recordCatalogProviderSet(
            providerIds = listOf("mal", "kitsu"),
            stage = DiagnosticStage.SEARCH,
            selectedProviderIds = setOf("mal"),
        )

        val selected = recorder.events.filter { it.name == DiagnosticEventName.CATALOG_PROVIDER_SELECTED }
        selected.map { it.outcome } shouldBe listOf(DiagnosticOutcome.ACCEPTED, DiagnosticOutcome.SKIPPED)
        selected.map { it.attributes["provider_id"] } shouldBe listOf(
            DiagnosticAttributeValue.Text("mal"),
            DiagnosticAttributeValue.Text("kitsu"),
        )
    }

    @Test
    fun `provider timeout and cancellation outcomes stay distinct from empty results`() {
        TimeoutException().toCatalogDiagnosticOutcome() shouldBe DiagnosticOutcome.TIMEOUT
        SocketTimeoutException().toCatalogDiagnosticOutcome() shouldBe DiagnosticOutcome.TIMEOUT
        CancellationException().toCatalogDiagnosticOutcome() shouldBe DiagnosticOutcome.CANCELLED
        IllegalStateException().toCatalogDiagnosticOutcome() shouldBe DiagnosticOutcome.FAILED
    }

    private class RecordingRecorder(
        override val detailedCaptureActive: Boolean,
    ) : StructuredDiagnosticRecorder {
        override val sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c"
        val events = mutableListOf<StructuredDiagnosticEvent>()

        override fun canonicalTitleReference(canonicalTitleId: String): String? = null

        override fun mihonMangaReference(mihonMangaId: Long): String? = null

        override fun catalogItemReference(providerId: String, providerItemId: String): String? = when (providerId) {
            "kitsu" -> "a".repeat(32)
            "mal" -> "b".repeat(32)
            else -> null
        }

        override fun catalogIdentityReference(providerId: String, externalId: String): String? =
            "c".repeat(32)

        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }
}
