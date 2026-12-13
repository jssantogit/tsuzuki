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
    val archiveStatus: SmokeArchiveStatus = SmokeArchiveStatus.NOT_CHECKED,
    val currentTitle: String? = null,
    val error: String? = null,
)

/** Sequential user-initiated test; its foreground service owns execution, never a screen. */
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
    private val mutableLaunchPending = MutableStateFlow(false)
    val launchPending = mutableLaunchPending.asStateFlow()

    /** Reserve the single user-initiated run before the Android service receives its intent. */
    fun reserveLaunch(): Boolean = !gate.isLocked && mutableLaunchPending.compareAndSet(false, true)

    fun releaseLaunch(error: String? = null) {
        if (error != null) mutableState.value = mutableState.value.copy(error = error)
        mutableLaunchPending.value = false
    }

    fun validate(input: String): List<String> = parseSmokeCorpus(input)

    suspend fun execute(input: String, checkPageLists: Boolean = false) {
        if (!gate.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val titles = parseSmokeCorpus(input)
                check(store.allowed()) { "Smoke test disabled in incognito mode" }
                val lease = captureSession.acquireForTest()
                var report = MangaAllSmokeReport(
                    schemaVersion = 4,
                    runId = UUID.randomUUID().toString(),
                    startedAtMillis = now(),
                    captureId = lease.capture.id,
                    captureStartMillis = lease.startedAtMillis,
                    captureExpiresAtMillis = lease.capture.expiresAtMillis,
                    ownsCapture = lease.ownsCapture,
                    remainingTitles = titles,
                    checkPageLists = checkPageLists,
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
                        val workId = UUID.randomUUID().toString()
                        val workStarted = now()
                        var recordedStages = 0
                        fun correlated(partial: SmokeWorkReport) = partial.copy(
                            ordinal = index + 1,
                            operationId = workId,
                            startedAtMillis = workStarted,
                        )
                        suspend fun checkpoint(partial: SmokeWorkReport, current: String? = title) {
                            val linked = correlated(
                                partial,
                            ).copy(assessment = smokeWorkAssessment(partial, checkPageLists))
                            publish(
                                report.copy(works = completed + linked, remainingTitles = titles.drop(index + 1)),
                                current,
                            )
                            linked.stages.drop(recordedStages).forEach { stage ->
                                stageMarker(report, linked, stage)
                            }
                            recordedStages = linked.stages.size
                        }
                        checkpoint(SmokeWorkReport(title, emptyList()))
                        marker(
                            report,
                            DiagnosticEventName.SMOKE_TEST_WORK_STARTED,
                            DiagnosticOutcome.STARTED,
                            index + 1,
                            operationId = workId,
                        )
                        val work = withTimeoutOrNull(remaining) {
                            probe.execute(title, checkPageLists) { partial -> checkpoint(partial) }
                        }
                        if (work == null) {
                            outcome = SmokeOutcome.TIMEOUT
                            interruption = "Capture expired during work"
                            break
                        }
                        val finished = correlated(work.finish(checkPageLists)).copy(endedAtMillis = now())
                        checkpoint(finished, current = null)
                        val passed = finished.passed
                        if (!passed) outcome = SmokeOutcome.PARTIAL
                        marker(
                            report,
                            DiagnosticEventName.SMOKE_TEST_WORK_COMPLETED,
                            if (passed) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                            index + 1,
                            operationId = workId,
                            canonicalTitleRef = finished.canonicalTitleRef,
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
                        val interruptedWork = report.works.lastOrNull()?.takeUnless { it.finished }
                        if (interruptedWork != null) {
                            marker(
                                report,
                                DiagnosticEventName.SMOKE_TEST_WORK_COMPLETED,
                                outcome.toDiagnosticOutcome(),
                                interruptedWork.ordinal,
                                operationId = interruptedWork.operationId ?: UUID.randomUUID().toString(),
                                canonicalTitleRef = interruptedWork.canonicalTitleRef,
                            )
                            report = report.copy(
                                works = report.works.dropLast(1) + interruptedWork.interrupted(
                                    reason = interruption ?: outcome.name,
                                    checkPageLists = report.checkPageLists,
                                    endedAtMillis = now(),
                                ),
                            )
                        }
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
        if (launchPending.value || !gate.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val saved = store.read()
                if (saved == null) {
                    mutableState.value = SmokeRunnerState()
                    return@withContext
                }
                if (saved.endedAtMillis != null && store.archive(saved).isFile) {
                    val status = store.inspectArchive(saved)
                    if (status == SmokeArchiveStatus.RETAINED_EXPORT_OK || status == SmokeArchiveStatus.PARTIAL) {
                        mutableState.value = SmokeRunnerState(
                            report = saved,
                            archiveReady = true,
                            archiveStatus = status,
                        )
                        return@withContext
                    }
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
                        works = saved.works.map { work ->
                            work.interrupted("Previous process interrupted", saved.checkPageLists)
                        },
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
        if (!launchPending.value && !state.value.running && !state.value.exporting) {
            mutableState.value = SmokeRunnerState()
        }
    }

    /** Only the user's explicit share action may open Android's share sheet. */
    suspend fun shareLatest() {
        if (!gate.tryLock()) return
        try {
            val current = state.value
            if (!current.archiveReady || current.running || current.exporting || !store.allowed()) return
            val report = current.report ?: return
            val archive = store.archive(report)
            val status = withContext(Dispatchers.IO) { store.inspectArchive(report) }
            if (!store.allowed()) {
                discardRevoked(report)
                return
            }
            if (status != SmokeArchiveStatus.RETAINED_EXPORT_OK && status != SmokeArchiveStatus.PARTIAL) {
                mutableState.value = SmokeRunnerState(
                    report = report,
                    archiveStatus = status,
                    error = "Archive verification failed",
                )
                return
            }
            mutableState.value = current.copy(archiveStatus = status)
            exporter.shareArchive(archive)
        } finally {
            gate.unlock()
        }
    }

    private suspend fun finish(report: MangaAllSmokeReport, window: DiagnosticCaptureWindow?) {
        mutableState.value = SmokeRunnerState(report = report, exporting = true)
        try {
            if (!store.allowed()) {
                discardRevoked(report)
                return
            }
            store.save(report)
            exporter.createArchive(store.archive(report), window, testReport = store.encode(report))
            if (!store.allowed()) {
                discardRevoked(report)
                return
            }
            val status = store.inspectArchive(report)
            if (status != SmokeArchiveStatus.RETAINED_EXPORT_OK && status != SmokeArchiveStatus.PARTIAL) {
                mutableState.value = SmokeRunnerState(
                    report = report,
                    archiveStatus = status,
                    error = "Archive verification failed",
                )
                return
            }
            store.retainLatestArchive(report)
            mutableState.value = SmokeRunnerState(report = report, archiveReady = true, archiveStatus = status)
        } catch (error: CancellationException) {
            if (!store.allowed()) {
                discardRevoked(report)
            } else {
                mutableState.value = SmokeRunnerState(report = report, error = "Export cancelled")
            }
            throw error
        } catch (error: Exception) {
            if (!store.allowed()) {
                discardRevoked(report)
            } else {
                mutableState.value = SmokeRunnerState(report = report, error = error.javaClass.simpleName)
            }
        }
    }

    private fun discardRevoked(report: MangaAllSmokeReport) {
        runCatching { store.discard(report) }
        mutableState.value = SmokeRunnerState(error = "Persistence disabled")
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
        operationId: String = UUID.randomUUID().toString(),
        parentOperationId: String? = null,
        canonicalTitleRef: String? = null,
        stage: DiagnosticStage = DiagnosticStage.CAPTURE,
        durationMillis: Long? = null,
    ) {
        runCatching {
            recorder.record(
                StructuredDiagnosticEvent(
                    timestampMillis = now(),
                    severity = DiagnosticSeverity.INFO,
                    subsystem = DiagnosticSubsystem.DIAGNOSTICS,
                    name = name,
                    sessionId = recorder.sessionId,
                    operationId = operationId,
                    parentOperationId = parentOperationId,
                    workflowId = report.runId,
                    workflow = DiagnosticWorkflow.MANGAALL_SMOKE,
                    stage = stage,
                    outcome = outcome,
                    durationMillis = durationMillis,
                    attempt = attempt,
                    attributes = buildMap {
                        put("item_count", DiagnosticAttributeValue.Number(report.works.size.toLong()))
                        canonicalTitleRef?.let { put("canonical_title_ref", DiagnosticAttributeValue.Text(it)) }
                    },
                ),
            )
        }
    }

    private fun stageMarker(report: MangaAllSmokeReport, work: SmokeWorkReport, result: SmokeStageResult) {
        if (result.outcome == SmokeOutcome.NOT_RUN) return
        val stage = when (result.stage) {
            "search" -> DiagnosticStage.SEARCH
            "bibliography" -> DiagnosticStage.MATCH
            "details" -> DiagnosticStage.RESOLVE
            "display_title" -> DiagnosticStage.RENDER
            "ratings" -> DiagnosticStage.LOOKUP
            "chapters" -> DiagnosticStage.RECONCILE
            "technical_inventory" -> DiagnosticStage.COMPLETE
            "reader" -> DiagnosticStage.READER
            "reader_sample", "page_lists" -> DiagnosticStage.READ
            else -> return
        }
        marker(
            report,
            DiagnosticEventName.SMOKE_TEST_STAGE_COMPLETED,
            result.outcome.toDiagnosticOutcome(),
            work.ordinal,
            parentOperationId = work.operationId,
            canonicalTitleRef = work.canonicalTitleRef,
            stage = stage,
            durationMillis = result.elapsedMillis.coerceIn(0L, 86_400_000L),
        )
    }

    private fun SmokeOutcome.toDiagnosticOutcome(): DiagnosticOutcome = when (this) {
        SmokeOutcome.PASSED -> DiagnosticOutcome.SUCCEEDED
        SmokeOutcome.TIMEOUT -> DiagnosticOutcome.TIMEOUT
        SmokeOutcome.CANCELLED -> DiagnosticOutcome.CANCELLED
        SmokeOutcome.FAILED -> DiagnosticOutcome.FAILED
        SmokeOutcome.EMPTY -> DiagnosticOutcome.EMPTY
        SmokeOutcome.AMBIGUOUS -> DiagnosticOutcome.NEEDS_CONFIRMATION
        SmokeOutcome.NOT_RUN -> DiagnosticOutcome.SKIPPED
        else -> DiagnosticOutcome.PARTIAL
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
