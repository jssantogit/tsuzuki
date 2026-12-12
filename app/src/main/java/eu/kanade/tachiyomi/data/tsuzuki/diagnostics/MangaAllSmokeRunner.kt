package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.CrashLogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import java.util.UUID
import kotlin.time.Clock

data class SmokeRunnerState(
    val report: MangaAllSmokeReport? = null,
    val running: Boolean = false,
    val exporting: Boolean = false,
    val archiveReady: Boolean = false,
    val currentTitle: String? = null,
    val error: String? = null,
)

/** A sequential, screen-owned test. No background scheduling, implicit sharing or reading session. */
@Inject
@SingleIn(AppScope::class)
class MangaAllSmokeRunner(
    private val probe: MangaAllSmokeProbe,
    private val captureSession: DiagnosticCaptureSession,
    private val store: MangaAllSmokeStore,
    private val exporter: CrashLogUtil,
    private val recorder: StructuredDiagnosticRecorder,
) {
    private val gate = Mutex()
    private val mutableState = MutableStateFlow(SmokeRunnerState())
    val state = mutableState.asStateFlow()

    fun validate(input: String): List<String> = parseSmokeCorpus(input)

    suspend fun execute(input: String) {
        if (!gate.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val titles = parseSmokeCorpus(input)
                check(store.allowed()) { "Smoke test disabled in incognito mode" }
                val lease = captureSession.acquireForTest()
                var report = MangaAllSmokeReport(
                    runId = UUID.randomUUID().toString(),
                    startedAtMillis = now(),
                    captureId = lease.capture.id,
                    captureStartMillis = lease.startedAtMillis,
                    captureExpiresAtMillis = lease.capture.expiresAtMillis,
                    ownsCapture = lease.ownsCapture,
                    remainingTitles = titles,
                )
                suspend fun publish(value: MangaAllSmokeReport, current: String? = null) {
                    report = value
                    mutableState.value = SmokeRunnerState(report = report, running = true, currentTitle = current)
                    withContext(Dispatchers.IO) { store.save(report) }
                }

                var outcome = SmokeOutcome.PASSED
                var interruption: String? = null
                try {
                    publish(report)
                    marker(report, DiagnosticEventName.WORKFLOW_STARTED, DiagnosticOutcome.STARTED)
                    for ((index, title) in titles.withIndex()) {
                        if (!store.allowed() || captureSession.current()?.id != lease.capture.id) {
                            outcome = SmokeOutcome.PARTIAL
                            interruption = "Capture unavailable or persistence revoked"
                            break
                        }
                        val remaining = lease.capture.expiresAtMillis - now()
                        if (remaining <= 0L) {
                            outcome = SmokeOutcome.TIMEOUT
                            interruption = "Capture expired"
                            break
                        }
                        val completed = report.works
                        publish(report, title)
                        marker(
                            report,
                            DiagnosticEventName.SMOKE_TEST_WORK_STARTED,
                            DiagnosticOutcome.STARTED,
                            index + 1,
                        )
                        val work = withTimeoutOrNull(remaining) {
                            probe.execute(title) { partial ->
                                publish(
                                    report.copy(works = completed + partial, remainingTitles = titles.drop(index + 1)),
                                    title,
                                )
                            }
                        }
                        if (work == null) {
                            outcome = SmokeOutcome.TIMEOUT
                            interruption = "Capture expired during work"
                            break
                        }
                        val finished = work.finish()
                        publish(report.copy(works = completed + finished, remainingTitles = titles.drop(index + 1)))
                        val passed = finished.passed
                        if (!passed) outcome = SmokeOutcome.PARTIAL
                        marker(
                            report,
                            DiagnosticEventName.SMOKE_TEST_WORK_COMPLETED,
                            if (passed) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                            index + 1,
                        )
                    }
                } catch (error: CancellationException) {
                    outcome = SmokeOutcome.CANCELLED
                    interruption = "Cancelled"
                    throw error
                } catch (error: Exception) {
                    outcome = SmokeOutcome.FAILED
                    interruption = error.javaClass.simpleName
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        marker(report, DiagnosticEventName.WORKFLOW_COMPLETED, outcome.toDiagnosticOutcome())
                        val capture = runCatching { captureSession.finishTest(lease) }
                            .getOrElse { DiagnosticCaptureLeaseResult(null, false) }
                        report = report.copy(
                            endedAtMillis = now(),
                            outcome = if (outcome == SmokeOutcome.PASSED && !capture.complete) {
                                SmokeOutcome.PARTIAL
                            } else {
                                outcome
                            },
                            interruption = interruption,
                            captureComplete = capture.complete,
                            captureEndMillis = capture.window?.endedAtMillis,
                        )
                        finish(report, capture.window)
                    }
                }
            }
        } finally {
            gate.unlock()
        }
    }

    /** Recover a journal left by a process exit, or rebuild a missing archive on explicit screen entry. */
    suspend fun recoverLatest() {
        if (!gate.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val saved = store.read()
                if (saved == null) {
                    mutableState.value = SmokeRunnerState()
                    return@withContext
                }
                if (saved.endedAtMillis != null && store.archive(saved).isFile) {
                    mutableState.value = SmokeRunnerState(report = saved, archiveReady = true)
                    return@withContext
                }
                val report = if (saved.endedAtMillis == null) {
                    val lease = saved.captureId?.let { id ->
                        val start = saved.captureStartMillis ?: return@let null
                        val expiry = saved.captureExpiresAtMillis ?: return@let null
                        DiagnosticCaptureLease(ActiveDiagnosticCapture(id, start, expiry), start, saved.ownsCapture)
                    }
                    val capture = lease?.let(captureSession::finishTest)
                    saved.copy(
                        endedAtMillis = now(),
                        outcome = SmokeOutcome.PARTIAL,
                        interruption = "Previous process interrupted; recovery window may contain restart events",
                        captureComplete = false,
                        captureEndMillis = capture?.window?.endedAtMillis,
                    )
                } else {
                    saved
                }
                finish(report, report.window())
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.value = mutableState.value.copy(error = error.javaClass.simpleName)
        } finally {
            gate.unlock()
        }
    }

    fun resetAfterClear() {
        if (!state.value.running && !state.value.exporting) mutableState.value = SmokeRunnerState()
    }

    /** Only the user's explicit share action may open Android's share sheet. */
    fun shareLatest() {
        val current = state.value
        if (!current.archiveReady || current.running || current.exporting || !store.allowed()) return
        val report = current.report ?: return
        val archive = store.archive(report)
        if (archive.isFile) exporter.shareArchive(archive)
    }

    private suspend fun finish(report: MangaAllSmokeReport, window: DiagnosticCaptureWindow?) {
        mutableState.value = SmokeRunnerState(report = report, exporting = true)
        try {
            if (!store.allowed()) {
                store.discard(report)
                mutableState.value = SmokeRunnerState(error = "Persistence disabled")
                return
            }
            store.save(report)
            exporter.createArchive(store.archive(report), window, testReport = store.encode(report))
            if (!store.allowed()) {
                store.discard(report)
                mutableState.value = SmokeRunnerState(error = "Persistence disabled")
                return
            }
            store.retainLatestArchive(report)
            mutableState.value = SmokeRunnerState(report = report, archiveReady = true)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.value = SmokeRunnerState(report = report, error = error.javaClass.simpleName)
        }
    }

    private fun MangaAllSmokeReport.window(): DiagnosticCaptureWindow? {
        val id = captureId ?: return null
        val start = captureStartMillis ?: return null
        val end = captureEndMillis ?: return null
        if (end < start) return null
        return DiagnosticCaptureWindow(id, start, end)
    }

    private fun marker(
        report: MangaAllSmokeReport,
        name: DiagnosticEventName,
        outcome: DiagnosticOutcome,
        attempt: Int? = null,
    ) {
        runCatching {
            recorder.record(
                StructuredDiagnosticEvent(
                    timestampMillis = now(),
                    severity = DiagnosticSeverity.INFO,
                    subsystem = DiagnosticSubsystem.DIAGNOSTICS,
                    name = name,
                    sessionId = recorder.sessionId,
                    operationId = UUID.randomUUID().toString(),
                    workflowId = report.runId,
                    workflow = DiagnosticWorkflow.MANGAALL_SMOKE,
                    stage = DiagnosticStage.CAPTURE,
                    outcome = outcome,
                    attempt = attempt,
                    attributes = mapOf("item_count" to DiagnosticAttributeValue.Number(report.works.size.toLong())),
                ),
            )
        }
    }

    private fun SmokeOutcome.toDiagnosticOutcome(): DiagnosticOutcome = when (this) {
        SmokeOutcome.PASSED -> DiagnosticOutcome.SUCCEEDED
        SmokeOutcome.TIMEOUT -> DiagnosticOutcome.TIMEOUT
        SmokeOutcome.CANCELLED -> DiagnosticOutcome.CANCELLED
        SmokeOutcome.FAILED -> DiagnosticOutcome.FAILED
        else -> DiagnosticOutcome.PARTIAL
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
