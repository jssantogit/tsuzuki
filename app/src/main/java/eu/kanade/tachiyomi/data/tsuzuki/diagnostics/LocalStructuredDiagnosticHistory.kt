package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.base.BasePreferences
import kotlinx.coroutines.CancellationException
import tachiyomi.data.tsuzuki.diagnostics.DiagnosticHistorySubmission
import tachiyomi.data.tsuzuki.diagnostics.StructuredDiagnosticHistory
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.SanitizedStructuredDiagnosticEvent
import java.io.File

/** Lazy, private local history access. Storage failures never escape into app operations. */
@Inject
@SingleIn(AppScope::class)
class LocalStructuredDiagnosticHistory(
    context: Context,
    private val basePreferences: BasePreferences,
) {
    private val history by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        StructuredDiagnosticHistory(
            directory = File(context.noBackupFilesDir, DIAGNOSTICS_DIRECTORY),
            persistenceEnabled = ::isPersistenceEnabled,
            maxBytes = READING_AND_RUNTIME_HISTORY_BYTES,
        )
    }

    // High-cardinality catalog projections must never rotate away the reading
    // investigation. Separate sibling roots also isolate file-count quotas.
    private val catalogHistory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        StructuredDiagnosticHistory(
            directory = File(context.noBackupFilesDir, CATALOG_DIAGNOSTICS_DIRECTORY),
            persistenceEnabled = ::isPersistenceEnabled,
            maxBytes = CATALOG_HISTORY_BYTES,
            catalogLane = true,
        )
    }

    fun submit(event: SanitizedStructuredDiagnosticEvent) {
        bestEffort { submitForRecorder(event) }
    }

    /** The recording pipeline owns error isolation and health accounting for this submission. */
    internal fun submitForRecorder(event: SanitizedStructuredDiagnosticEvent) {
        check(isPersistenceEnabled()) { DiagnosticHistorySubmission.DISABLED.name }
        val destination = if (event.subsystem == DiagnosticSubsystem.CATALOG) catalogHistory else history
        val receipt = destination.submitWithReceipt(event)
        // The history owns loss markers; the recorder must also know this submission
        // was not admitted, so a repeated catalog state can be attempted again.
        check(receipt == DiagnosticHistorySubmission.QUEUED) { receipt.name }
    }

    fun snapshot(flushTimeoutMillis: Long = 2_000): String {
        if (!isPersistenceEnabled()) return ""
        val runtime = bestEffort { history.snapshot(flushTimeoutMillis = flushTimeoutMillis) }.getOrDefault("")
        val catalog = bestEffort { catalogHistory.snapshot(flushTimeoutMillis = flushTimeoutMillis) }.getOrDefault("")
        if (!isPersistenceEnabled()) return ""
        return mergeDiagnosticHistory(runtime, catalog)
    }

    fun exportLane(catalog: Boolean, output: Appendable, window: DiagnosticCaptureWindow?): String {
        if (!isPersistenceEnabled()) return "export_complete=false reason=incognito"
        val store = if (catalog) catalogHistory else history
        return store.exportTo(output, window?.startedAtMillis, window?.endedAtMillis)
    }

    fun flush(timeoutMillis: Long = 2_000): Boolean {
        if (!isPersistenceEnabled()) return true
        val runtime = bestEffort { history.flush(timeoutMillis) }.getOrDefault(false)
        val catalog = bestEffort { catalogHistory.flush(timeoutMillis) }.getOrDefault(false)
        return runtime && catalog
    }

    fun clear(): Boolean {
        val runtime = bestEffort { history.clear() }.getOrDefault(false)
        val catalog = bestEffort { catalogHistory.clear() }.getOrDefault(false)
        return runtime && catalog
    }

    internal fun persistenceAllowed(): Boolean = isPersistenceEnabled()

    private fun isPersistenceEnabled(): Boolean = bestEffort {
        !basePreferences.incognitoMode.get()
    }.getOrDefault(false)

    private inline fun <T> bestEffort(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private companion object {
        const val DIAGNOSTICS_DIRECTORY = "tsuzuki/diagnostics"
        const val CATALOG_DIAGNOSTICS_DIRECTORY = "tsuzuki/diagnostics-catalog"
        const val READING_AND_RUNTIME_HISTORY_BYTES = 128L * 1024 * 1024
        const val CATALOG_HISTORY_BYTES = 384L * 1024 * 1024
    }
}

private val timestampField = Regex(""""timestampMillis":(\d+)""")

internal fun mergeDiagnosticHistory(runtime: String, catalog: String): String =
    sequenceOf(runtime, catalog)
        .flatMap { it.lineSequence() }
        .filter(String::isNotBlank)
        .map { line -> (timestampField.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE) to line }
        .sortedBy { it.first }
        .joinToString("\n") { it.second }
