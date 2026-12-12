package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import eu.kanade.tachiyomi.util.CrashLogUtil
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import java.io.File
import kotlin.time.Clock

class MangaAllSmokeRunnerTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun `sequential test exports once without sharing and preserves incomplete stages`() = runTest {
        val fixture = fixture()
        val queried = mutableListOf<String>()
        coEvery { fixture.probe.execute(any(), any()) } coAnswers {
            val query = firstArg<String>()
            queried += query
            SmokeWorkReport(query, listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)))
        }

        fixture.runner.execute("First, Second")

        queried shouldBe listOf("First", "Second")
        val state = fixture.runner.state.value
        state.archiveReady shouldBe true
        val report = requireNotNull(state.report)
        report.outcome shouldBe SmokeOutcome.PARTIAL
        report.works.map { it.finished } shouldBe listOf(true, true)
        report.works.all {
            it.stages.single { stage -> stage.stage == "reader" }.outcome == SmokeOutcome.NOT_RUN
        } shouldBe
            true
        report.remainingTitles shouldBe emptyList()
        coVerify(exactly = 1) { fixture.exporter.createArchive(any(), fixture.window, null, any()) }
        verify(exactly = 1) { fixture.session.finishTest(fixture.lease) }
        verify(exactly = 0) { fixture.exporter.shareArchive(any()) }
    }

    @Test
    fun `cancellation exports partial checkpoints and leaves remaining works unexecuted`() = runTest {
        val fixture = fixture()
        val entered = CompletableDeferred<Unit>()
        coEvery { fixture.probe.execute("First", any()) } coAnswers {
            val checkpoint = secondArg<suspend (SmokeWorkReport) -> Unit>()
            checkpoint(SmokeWorkReport("First", listOf(SmokeStageResult("search", SmokeOutcome.PASSED, 1))))
            entered.complete(Unit)
            awaitCancellation()
        }
        val job = launch { fixture.runner.execute("First, Second") }
        entered.await()
        job.cancelAndJoin()

        val report = requireNotNull(fixture.runner.state.value.report)
        report.outcome shouldBe SmokeOutcome.CANCELLED
        report.works.single().finished shouldBe false
        report.works.single().passed shouldBe false
        report.remainingTitles shouldBe listOf("Second")
        fixture.runner.state.value.archiveReady shouldBe true
        coVerify(exactly = 0) { fixture.probe.execute("Second", any()) }
        coVerify(exactly = 1) { fixture.exporter.createArchive(any(), fixture.window, null, any()) }
        verify(exactly = 0) { fixture.exporter.shareArchive(any()) }
    }

    @Test
    fun `recovery exports interrupted journal with partial status and does not share automatically`() = runTest {
        val fixture = fixture()
        val saved = MangaAllSmokeReport(
            runId = "00000000-0000-0000-0000-000000000003",
            startedAtMillis = fixture.lease.startedAtMillis,
            captureId = fixture.lease.capture.id,
            captureStartMillis = fixture.lease.startedAtMillis,
            captureExpiresAtMillis = fixture.lease.capture.expiresAtMillis,
            ownsCapture = fixture.lease.ownsCapture,
            remainingTitles = listOf("First"),
        )
        every { fixture.store.read() } returns saved
        every { fixture.session.finishTest(any()) } returns DiagnosticCaptureLeaseResult(fixture.window, true)

        fixture.runner.recoverLatest()

        val report = requireNotNull(fixture.runner.state.value.report)
        report.captureComplete shouldBe false
        report.outcome shouldBe SmokeOutcome.PARTIAL
        report.remainingTitles shouldBe listOf("First")
        fixture.runner.state.value.archiveReady shouldBe true
        coVerify(exactly = 0) { fixture.probe.execute(any(), any()) }
        coVerify(exactly = 1) { fixture.exporter.createArchive(any(), fixture.window, null, any()) }
        verify(exactly = 0) { fixture.exporter.shareArchive(any()) }
    }

    private fun fixture(): Fixture {
        val now = Clock.System.now().toEpochMilliseconds()
        val capture = ActiveDiagnosticCapture(
            "00000000-0000-0000-0000-000000000002",
            now - 100,
            now + 60_000,
        )
        val lease = DiagnosticCaptureLease(capture, capture.startedAtMillis, true)
        val window = DiagnosticCaptureWindow(capture.id, capture.startedAtMillis, now + 1)
        val probe = mockk<MangaAllSmokeProbe>()
        val session = mockk<DiagnosticCaptureSession>()
        every { session.acquireForTest() } returns lease
        every { session.current() } returns capture
        every { session.finishTest(lease) } returns DiagnosticCaptureLeaseResult(window, true)
        val store = mockk<MangaAllSmokeStore>(relaxed = true)
        every { store.allowed() } returns true
        every { store.archive(any()) } returns File(directory, "smoke.zip")
        every { store.encode(any()) } returns "{}"
        val exporter = mockk<CrashLogUtil>(relaxed = true)
        coEvery { exporter.createArchive(any(), any(), any(), any()) } returns File(directory, "smoke.zip")
        val recorder = mockk<StructuredDiagnosticRecorder>(relaxed = true)
        val runner = MangaAllSmokeRunner(probe, session, store, exporter, recorder)
        return Fixture(runner, probe, session, store, exporter, lease, window)
    }

    private data class Fixture(
        val runner: MangaAllSmokeRunner,
        val probe: MangaAllSmokeProbe,
        val session: DiagnosticCaptureSession,
        val store: MangaAllSmokeStore,
        val exporter: CrashLogUtil,
        val lease: DiagnosticCaptureLease,
        val window: DiagnosticCaptureWindow,
    )
}
