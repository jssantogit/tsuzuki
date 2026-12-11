package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import logcat.LogPriority
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.SanitizedStructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import java.util.concurrent.CancellationException

class StructuredDiagnosticRecordingPipelineTest {
    @Test
    fun `catalog coalescing preserves changed values and rendered rows`() {
        val rows = mutableListOf<String>()
        val health = DiagnosticRecorderHealth()
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { true },
            logcatSink = { _, _ -> },
            historySink = { rows += tachiyomi.data.tsuzuki.diagnostics.StructuredDiagnosticHistoryJson.serialize(it) },
            health = health,
        )
        fun event(score: Long, name: DiagnosticEventName = DiagnosticEventName.CATALOG_ITEM_SNAPSHOT) =
            eventWithUnsafeFields().copy(
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.CATALOG,
                name = name,
                workflowId = "00000000-0000-0000-0000-000000000003",
                stage = DiagnosticStage.RENDER,
                outcome = DiagnosticOutcome.READY,
                attributes = mapOf(
                    "catalog_item_ref" to DiagnosticAttributeValue.Text("0123456789abcdef"),
                    "tsuzuki_rating_permyriad" to DiagnosticAttributeValue.Number(score),
                ),
            )
        pipeline.record(event(8000))
        pipeline.record(event(8000).copy(timestampMillis = 1235))
        pipeline.record(event(8100))
        pipeline.record(event(8000))
        pipeline.record(event(8000, DiagnosticEventName.CATALOG_RENDER_READY))
        pipeline.record(event(8000, DiagnosticEventName.CATALOG_RENDER_READY))

        assertEquals(5, rows.size)
        assertEquals(1L, health.snapshot().catalogDuplicateEventsSuppressed)
    }

    @Test
    fun `failed history submission does not suppress the next identical catalog event`() {
        var failHistory = true
        var logged = 0
        var persisted = 0
        val health = DiagnosticRecorderHealth()
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { true },
            logcatSink = { _, _ -> logged++ },
            historySink = {
                check(!failHistory)
                persisted++
            },
            health = health,
        )
        val event = catalogEvent()
        pipeline.record(event)
        failHistory = false
        pipeline.record(event)
        pipeline.record(event)

        assertEquals(2, logged)
        assertEquals(1, persisted)
        assertEquals(1L, health.snapshot().historySinkFailures)
        assertEquals(1L, health.snapshot().catalogDuplicateEventsSuppressed)
    }

    @Test
    fun `logcat only catalog event cannot suppress a later persistent submission`() {
        var enabled = false
        var logged = 0
        var persisted = 0
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { enabled },
            logcatSink = { _, _ -> logged++ },
            historySink = { persisted++ },
        )
        val event = catalogEvent()
        pipeline.record(event)
        enabled = true
        pipeline.record(event)
        pipeline.record(event)

        assertEquals(2, logged)
        assertEquals(1, persisted)
    }

    @Test
    fun `in flight catalog state is not considered delivered`() {
        val changes = CatalogDiagnosticChanges()
        val event = requireNotNull(
            tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer.sanitize(catalogEvent()),
        )
        val first = changes.begin(event, true)
        val second = changes.begin(event, true)
        assertFalse(first.suppressed)
        assertFalse(second.suppressed)
        changes.finish(second, true)
        changes.finish(first, false)
        assertTrue(changes.begin(event, true).suppressed)
    }

    @Test
    fun `sends the same sanitized codec output to logcat and persistence`() {
        val logs = mutableListOf<Pair<LogPriority, String>>()
        val history = mutableListOf<String>()
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { true },
            logcatSink = { priority, line -> logs += priority to line },
            historySink = {
                history += tachiyomi.data.tsuzuki.diagnostics.StructuredDiagnosticHistoryJson.serialize(it)
            },
        )

        pipeline.record(eventWithUnsafeFields())

        assertEquals(1, logs.size)
        assertEquals(LogPriority.WARN, logs.single().first)
        assertEquals(logs.single().second, history.single())
        assertFalse(logs.single().second.contains("manga title"))
        assertFalse(logs.single().second.contains("token-secret"))
        assertFalse(logs.single().second.contains("example.invalid"))
        assertTrue(logs.single().second.contains("source_resolve_completed"))
    }

    @Test
    fun `crash context receives the same sanitized object and respects persistence revocation`() {
        var enabled = true
        val context = mutableListOf<SanitizedStructuredDiagnosticEvent>()
        val history = mutableListOf<SanitizedStructuredDiagnosticEvent>()
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { enabled },
            logcatSink = { _, _ -> },
            historySink = { history += it },
            crashContextSink = { context += it },
        )
        val event = eventWithUnsafeFields()
        pipeline.record(event)
        assertTrue(context.single() === history.single())
        assertTrue(context.single().attributes.isEmpty())

        enabled = false
        pipeline.record(event.copy(timestampMillis = 1235))
        assertEquals(1, context.size)
        assertEquals(1, history.size)
    }

    @Test
    fun `incognito suppresses persistence while retaining sanitized logcat diagnostics`() {
        val logs = mutableListOf<String>()
        var persisted = false
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { false },
            logcatSink = { _, line -> logs += line },
            historySink = { persisted = true },
        )

        pipeline.record(eventWithUnsafeFields())

        assertEquals(1, logs.size)
        assertFalse(persisted)
        assertFalse(logs.single().contains("manga title"))
    }

    @Test
    fun `logcat failure does not prevent persistent history`() {
        var persisted = false
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { true },
            logcatSink = { _, _ -> error("logger unavailable") },
            historySink = { persisted = true },
        )

        pipeline.record(eventWithUnsafeFields())

        assertTrue(persisted)
    }

    @Test
    fun `cancellation from a sink propagates after independent history submission`() {
        var persisted = false
        val health = DiagnosticRecorderHealth()
        val pipeline = StructuredDiagnosticRecordingPipeline(
            persistenceEnabled = { true },
            logcatSink = { _, _ -> throw CancellationException("cancelled") },
            historySink = { persisted = true },
            health = health,
        )

        try {
            pipeline.record(eventWithUnsafeFields())
            throw AssertionError("expected cancellation")
        } catch (_: CancellationException) {
            // Cancellation remains observable to the operation owner.
        }
        assertTrue(persisted)
        assertEquals(1L, health.snapshot().logcatSinkFailures)
    }

    private fun catalogEvent() = eventWithUnsafeFields().copy(
        severity = DiagnosticSeverity.INFO,
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.CATALOG_ITEM_SNAPSHOT,
        workflowId = "00000000-0000-0000-0000-000000000003",
        stage = DiagnosticStage.RENDER,
        outcome = DiagnosticOutcome.READY,
        attributes = mapOf(
            "catalog_item_ref" to DiagnosticAttributeValue.Text("0123456789abcdef"),
            "tsuzuki_rating_permyriad" to DiagnosticAttributeValue.Number(8000),
        ),
    )

    private fun eventWithUnsafeFields() = StructuredDiagnosticEvent(
        timestampMillis = 1234,
        severity = DiagnosticSeverity.WARN,
        subsystem = DiagnosticSubsystem.SOURCE,
        name = DiagnosticEventName.SOURCE_RESOLVE_COMPLETED,
        sessionId = "00000000-0000-0000-0000-000000000001",
        operationId = "00000000-0000-0000-0000-000000000002",
        stage = DiagnosticStage.COMPLETE,
        outcome = DiagnosticOutcome.NOT_FOUND_WITH_SOURCE_FAILURES,
        attributes = mapOf(
            "canonical_title_ref" to DiagnosticAttributeValue.Text("manga title"),
            "search_text" to DiagnosticAttributeValue.Text("manga title"),
            "language" to DiagnosticAttributeValue.Text("https://example.invalid/?token=token-secret"),
        ),
    )
}
