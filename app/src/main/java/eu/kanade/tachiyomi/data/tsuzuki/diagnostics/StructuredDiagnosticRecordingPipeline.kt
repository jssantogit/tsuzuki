package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.data.tsuzuki.diagnostics.StructuredDiagnosticHistoryJson
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.SanitizedStructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer

/** Sanitizes once, then sends the same codec output independently to each enabled sink. */
internal class StructuredDiagnosticRecordingPipeline(
    private val persistenceEnabled: () -> Boolean,
    private val logcatSink: (LogPriority, String) -> Unit,
    private val historySink: (SanitizedStructuredDiagnosticEvent) -> Unit,
    private val health: DiagnosticRecorderHealth? = null,
    private val crashContextSink: ((SanitizedStructuredDiagnosticEvent) -> Unit)? = null,
) {
    private val catalogChanges = CatalogDiagnosticChanges()

    fun record(event: StructuredDiagnosticEvent) {
        health?.received()
        val sanitized = bestEffort { StructuredDiagnosticSanitizer.sanitize(event) }.getOrNull()
        if (sanitized == null) {
            health?.rejected()
            return
        }
        health?.sanitized()
        // Use the same sanitized instance for context, logcat and history.
        // Duplicate catalog events still update the crash context when allowed.
        if (crashContextSink != null && bestEffort(persistenceEnabled).getOrDefault(false)) {
            bestEffort { crashContextSink.invoke(sanitized) }
        }
        if (sanitized.name == DiagnosticEventName.CAPTURE_SESSION_STARTED) catalogChanges.clear()
        val persistenceRequested = bestEffort(persistenceEnabled).getOrDefault(false)
        val admission = if (sanitized.subsystem == DiagnosticSubsystem.CATALOG) {
            catalogChanges.begin(sanitized, persistenceRequested)
        } else {
            null
        }
        if (admission?.suppressed == true) {
            health?.catalogDuplicateSuppressed()
            return
        }
        var delivered = false
        try {
            val encoded = bestEffort { StructuredDiagnosticHistoryJson.serialize(sanitized) }.getOrNull()
            if (encoded == null) {
                health?.rejected()
                return
            }

            // Both sinks are synchronous submissions. Even if one throws cancellation,
            // try the other, then preserve cancellation for the caller.
            val logged = runCatching { logcatSink(sanitized.severity.toLogPriority(), encoded) }
            if (logged.isFailure) health?.logcatSinkFailed()
            val persistNow = bestEffort(persistenceEnabled).getOrDefault(false)
            val persisted = if (persistNow) {
                runCatching { historySink(sanitized) }.also {
                    if (it.isFailure) health?.historySinkFailed()
                }
            } else {
                Result.success(Unit)
            }
            delivered = logged.isSuccess && persisted.isSuccess && persistenceRequested == persistNow
            (logged.exceptionOrNull() as? CancellationException)?.let { throw it }
            (persisted.exceptionOrNull() as? CancellationException)?.let { throw it }
        } finally {
            admission?.let { catalogChanges.finish(it, delivered) }
        }
    }

    private inline fun <T> bestEffort(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private fun DiagnosticSeverity.toLogPriority(): LogPriority = when (this) {
        DiagnosticSeverity.DEBUG -> LogPriority.DEBUG
        DiagnosticSeverity.INFO -> LogPriority.INFO
        DiagnosticSeverity.WARN -> LogPriority.WARN
        DiagnosticSeverity.ERROR -> LogPriority.ERROR
    }
}

/**
 * Keep per-workflow catalog state transitions, not repeated copies of an
 * unchanged state. Render-ready events remain lossless to reconstruct what
 * was visible. Bounded access-order state cannot grow with an endless smoke.
 */
internal class CatalogDiagnosticChanges(private val maxEntries: Int = 8_192) {
    internal data class Key(
        val workflowId: String,
        val name: DiagnosticEventName,
        val stage: DiagnosticStage,
        val item: DiagnosticAttributeValue,
        val identity: DiagnosticAttributeValue?,
    )

    private data class State(
        val outcome: DiagnosticOutcome,
        val attributes: Map<DiagnosticAttribute, DiagnosticAttributeValue>,
        val persistenceRequested: Boolean,
    )

    internal data class Admission(
        val suppressed: Boolean,
        val token: Any? = null,
        val key: Key? = null,
    )

    private data class Entry(
        val state: State,
        val token: Any,
        val delivered: Boolean = false,
    )

    private val states = LinkedHashMap<Key, Entry>(16, 0.75f, true)

    @Synchronized
    fun begin(event: SanitizedStructuredDiagnosticEvent, persistenceRequested: Boolean): Admission {
        if (event.subsystem != DiagnosticSubsystem.CATALOG ||
            event.severity == DiagnosticSeverity.ERROR ||
            event.severity == DiagnosticSeverity.WARN ||
            event.name !in setOf(
                DiagnosticEventName.CATALOG_ITEM_SNAPSHOT,
                DiagnosticEventName.CATALOG_IDENTITY_LINK,
                DiagnosticEventName.CATALOG_PROJECTION_MEMBER,
            )
        ) {
            return Admission(false)
        }
        val workflowId = event.workflowId ?: return Admission(false)
        val item = event.attributes[DiagnosticAttribute.CATALOG_ITEM_REF] ?: return Admission(false)
        val key = Key(
            workflowId,
            event.name,
            event.stage,
            item,
            event.attributes[DiagnosticAttribute.CATALOG_IDENTITY_REF],
        )
        val state = State(event.outcome, event.attributes, persistenceRequested)
        val previous = states[key]
        if (previous?.delivered == true && previous.state == state) return Admission(true)
        val token = Any()
        states[key] = Entry(state, token)
        while (states.size > maxEntries.coerceAtLeast(1)) {
            val iterator = states.entries.iterator()
            iterator.next()
            iterator.remove()
        }
        return Admission(false, token, key)
    }

    @Synchronized
    fun finish(admission: Admission, delivered: Boolean) {
        val token = admission.token ?: return
        val key = admission.key ?: return
        val entry = states[key]?.takeIf { it.token === token } ?: return
        if (delivered) {
            states[key] = entry.copy(delivered = true)
        } else {
            states.remove(key)
        }
    }

    @Synchronized
    fun clear() = states.clear()
}
