package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import java.util.UUID
import kotlin.time.Clock

/** A test may borrow a manual capture without owning its lifecycle. */
data class DiagnosticCaptureLease internal constructor(
    val capture: ActiveDiagnosticCapture,
    val startedAtMillis: Long,
    val ownsCapture: Boolean,
)

data class DiagnosticCaptureLeaseResult(
    val window: DiagnosticCaptureWindow?,
    val complete: Boolean,
)

@Inject
@SingleIn(AppScope::class)
class DiagnosticCaptureSession(
    private val state: DiagnosticCaptureState,
    private val recorder: StructuredDiagnosticRecorder,
) {
    fun current(): ActiveDiagnosticCapture? = state.current()

    @Synchronized
    fun start(): ActiveDiagnosticCapture {
        val capture = state.start()
        record(
            captureId = capture.id,
            name = DiagnosticEventName.CAPTURE_SESSION_STARTED,
            outcome = DiagnosticOutcome.STARTED,
        )
        return capture
    }

    @Synchronized
    fun stop(): DiagnosticCaptureWindow? {
        val active = state.current() ?: return state.stop()
        record(
            captureId = active.id,
            name = DiagnosticEventName.CAPTURE_SESSION_STOPPED,
            outcome = DiagnosticOutcome.SUCCEEDED,
        )
        return state.stop()
    }

    /** Start an opt-in test capture or reuse a manual capture without replacing its salt. */
    @Synchronized
    fun acquireForTest(): DiagnosticCaptureLease {
        val active = state.current()
        val capture = active ?: start()
        return DiagnosticCaptureLease(
            capture = capture,
            startedAtMillis = if (active == null) {
                capture.startedAtMillis
            } else {
                Clock.System.now().toEpochMilliseconds()
                    .coerceIn(capture.startedAtMillis, capture.expiresAtMillis)
            },
            ownsCapture = active == null,
        )
    }

    /**
     * Only close the capture owned by this lease. Export the test's subwindow,
     * not the entire manual capture. A replaced/cleared session is incomplete.
     */
    @Synchronized
    fun finishTest(lease: DiagnosticCaptureLease): DiagnosticCaptureLeaseResult {
        val active = state.current()
        val sameCapture = active?.id == lease.capture.id
        val window = if (sameCapture && lease.ownsCapture) {
            stop()
        } else {
            state.latestWindow()
        }?.takeIf { it.id == lease.capture.id && it.endedAtMillis >= lease.startedAtMillis }
            ?.copy(startedAtMillis = lease.startedAtMillis)
        return DiagnosticCaptureLeaseResult(
            window = window,
            complete = sameCapture && window != null && window.endedAtMillis < lease.capture.expiresAtMillis,
        )
    }

    private fun record(
        captureId: String,
        name: DiagnosticEventName,
        outcome: DiagnosticOutcome,
    ) {
        recorder.record(
            StructuredDiagnosticEvent(
                timestampMillis = Clock.System.now().toEpochMilliseconds(),
                severity = tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.DIAGNOSTICS,
                name = name,
                sessionId = recorder.sessionId,
                operationId = UUID.randomUUID().toString(),
                workflowId = captureId,
                workflow = DiagnosticWorkflow.DIAGNOSTIC_CAPTURE,
                stage = DiagnosticStage.CAPTURE,
                outcome = outcome,
            ),
        )
    }
}
