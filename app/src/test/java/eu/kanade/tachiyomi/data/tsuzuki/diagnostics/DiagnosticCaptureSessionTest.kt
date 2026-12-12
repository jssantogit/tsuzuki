package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder

class DiagnosticCaptureSessionTest {
    @Test
    fun `start and stop emit correlated capture workflow events`() {
        val captureId = "00000000-0000-0000-0000-000000000002"
        val active = ActiveDiagnosticCapture(
            id = captureId,
            startedAtMillis = 10,
            expiresAtMillis = 100,
        )
        val window = DiagnosticCaptureWindow(
            id = captureId,
            startedAtMillis = 10,
            endedAtMillis = 80,
        )
        val state = mockk<DiagnosticCaptureState>()
        every { state.start() } returns active
        every { state.current() } returns active
        every { state.stop() } returns window

        val events = mutableListOf<StructuredDiagnosticEvent>()
        val recorder = mockk<StructuredDiagnosticRecorder>()
        every { recorder.sessionId } returns "00000000-0000-0000-0000-000000000001"
        every { recorder.record(any()) } answers {
            events += firstArg<StructuredDiagnosticEvent>()
        }

        val session = DiagnosticCaptureSession(state, recorder)
        session.start()
        session.stop()

        verifyOrder {
            state.current()
            recorder.record(match { it.name == DiagnosticEventName.CAPTURE_SESSION_STOPPED })
            state.stop()
        }
        assertEquals(
            listOf(
                DiagnosticEventName.CAPTURE_SESSION_STARTED,
                DiagnosticEventName.CAPTURE_SESSION_STOPPED,
            ),
            events.map { it.name },
        )
        assertEquals(listOf(captureId, captureId), events.map { it.workflowId })
        assertEquals(
            listOf(DiagnosticWorkflow.DIAGNOSTIC_CAPTURE, DiagnosticWorkflow.DIAGNOSTIC_CAPTURE),
            events.map { it.workflow },
        )
    }

    @Test
    fun `test lease borrows an active manual capture without replacing or stopping it`() {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val active = ActiveDiagnosticCapture(
            id = "00000000-0000-0000-0000-000000000002",
            startedAtMillis = now - 60_000,
            expiresAtMillis = now + 60_000,
        )
        val state = mockk<DiagnosticCaptureState>()
        every { state.current() } returns active
        every { state.latestWindow() } answers {
            DiagnosticCaptureWindow(
                active.id,
                active.startedAtMillis,
                kotlin.time.Clock.System.now().toEpochMilliseconds(),
            )
        }
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)
        val session = DiagnosticCaptureSession(state, recorder)

        val lease = session.acquireForTest()
        assertEquals(false, lease.ownsCapture)
        assertEquals(active.id, lease.capture.id)
        val result = session.finishTest(lease)
        assertEquals(true, result.complete)
        assertEquals(lease.startedAtMillis, result.window?.startedAtMillis)
        assertEquals(active.id, result.window?.id)
        io.mockk.verify(exactly = 0) { state.start() }
        io.mockk.verify(exactly = 0) { state.stop() }
        io.mockk.verify(exactly = 0) { recorder.record(any()) }
    }

    @Test
    fun `test lease owns a new capture and includes its start boundary`() {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val active = ActiveDiagnosticCapture(
            id = "00000000-0000-0000-0000-000000000002",
            startedAtMillis = now - 10,
            expiresAtMillis = now + 60_000,
        )
        val window = DiagnosticCaptureWindow(active.id, active.startedAtMillis, now + 10)
        val state = mockk<DiagnosticCaptureState>()
        every { state.current() } returnsMany listOf(null, active, active)
        every { state.start() } returns active
        every { state.stop() } returns window
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)
        every { recorder.sessionId } returns "00000000-0000-0000-0000-000000000001"
        val session = DiagnosticCaptureSession(state, recorder)

        val lease = session.acquireForTest()
        assertEquals(true, lease.ownsCapture)
        assertEquals(active.startedAtMillis, lease.startedAtMillis)
        val result = session.finishTest(lease)
        assertEquals(true, result.complete)
        assertEquals(window, result.window)
        io.mockk.verify(exactly = 1) { state.start() }
        io.mockk.verify(exactly = 1) { state.stop() }
    }

    @Test
    fun `replaced capture cannot be stopped or exported through an old lease`() {
        val old = ActiveDiagnosticCapture("old", 10, 100)
        val replacement = ActiveDiagnosticCapture("new", 50, 150)
        val state = mockk<DiagnosticCaptureState>()
        every { state.current() } returns replacement
        every { state.latestWindow() } returns DiagnosticCaptureWindow("new", 50, 80)
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)
        val session = DiagnosticCaptureSession(state, recorder)

        val result = session.finishTest(DiagnosticCaptureLease(old, 20, true))

        assertEquals(false, result.complete)
        assertEquals(null, result.window)
        io.mockk.verify(exactly = 0) { state.stop() }
        io.mockk.verify(exactly = 0) { recorder.record(any()) }
    }

    @Test
    fun `expired capture returns a bounded partial test window`() {
        val old = ActiveDiagnosticCapture("old", 10, 100)
        val state = mockk<DiagnosticCaptureState>()
        every { state.current() } returns null
        every { state.latestWindow() } returns DiagnosticCaptureWindow("old", 10, 100)
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)
        val session = DiagnosticCaptureSession(state, recorder)

        val result = session.finishTest(DiagnosticCaptureLease(old, 20, true))

        assertEquals(false, result.complete)
        assertEquals(DiagnosticCaptureWindow("old", 20, 100), result.window)
        io.mockk.verify(exactly = 0) { state.stop() }
    }

    @Test
    fun `stopping without an active capture does not emit a duplicate stop event`() {
        val state = mockk<DiagnosticCaptureState>()
        every { state.current() } returns null
        every { state.stop() } returns DiagnosticCaptureWindow(
            id = "00000000-0000-0000-0000-000000000002",
            startedAtMillis = 10,
            endedAtMillis = 80,
        )
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)

        DiagnosticCaptureSession(state, recorder).stop()

        io.mockk.verify(exactly = 0) { recorder.record(any()) }
    }
}
