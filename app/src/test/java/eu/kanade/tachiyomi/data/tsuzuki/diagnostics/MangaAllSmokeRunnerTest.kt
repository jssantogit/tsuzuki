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
        coEvery { fixture.probe.execute(any(), any(), any()) } coAnswers {
            val query = firstArg<String>()
            queried += query
            SmokeWorkReport(query, listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)))
        }

        fixture.runner.execute("First, Second")

        queried shouldBe listOf("First", "Second")
        val state = fixture.runner.state.value
        state.archiveReady shouldBe true
        val report = requireNotNull(state.report)
        report.schemaVersion shouldBe 3
        report.outcome shouldBe SmokeOutcome.PARTIAL
        report.works.map { it.finished } shouldBe listOf(true, true)
        report.works.map { it.ordinal } shouldBe listOf(1, 2)
        report.works.map { it.operationId }.distinct().size shouldBe 2
        report.works.all { it.startedAtMillis != null && it.endedAtMillis != null } shouldBe true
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
        coEvery { fixture.probe.execute("First", false, any()) } coAnswers {
            val checkpoint = thirdArg<suspend (SmokeWorkReport) -> Unit>()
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
        report.works.single().interruption shouldBe "Cancelled"
        report.works.single().stagesWithoutTerminalResult.contains("reader") shouldBe true
        report.works.single().stagesWithoutTerminalResult.contains("search") shouldBe false
        report.works.single().operationId.isNullOrBlank() shouldBe false
        val work = report.works.single()
        (requireNotNull(work.endedAtMillis) >= requireNotNull(work.startedAtMillis)) shouldBe true
        report.remainingTitles shouldBe listOf("Second")
        fixture.runner.state.value.archiveReady shouldBe true
        coVerify(exactly = 0) { fixture.probe.execute("Second", false, any()) }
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
        report.schemaVersion shouldBe 2
        report.captureComplete shouldBe false
        report.outcome shouldBe SmokeOutcome.PARTIAL
        report.remainingTitles shouldBe listOf("First")
        fixture.runner.state.value.archiveReady shouldBe true
        coVerify(exactly = 0) { fixture.probe.execute(any(), any(), any()) }
        coVerify(exactly = 1) { fixture.exporter.createArchive(any(), fixture.window, null, any()) }
        verify(exactly = 0) { fixture.exporter.shareArchive(any()) }
    }

    @Test
    fun `process recovery preserves missing terminal stages and does not invent work exit time`() = runTest {
        val fixture = fixture()
        val saved = MangaAllSmokeReport(
            runId = "00000000-0000-0000-0000-000000000003",
            startedAtMillis = fixture.lease.startedAtMillis,
            captureId = fixture.lease.capture.id,
            captureStartMillis = fixture.lease.startedAtMillis,
            captureExpiresAtMillis = fixture.lease.capture.expiresAtMillis,
            checkPageLists = true,
            works = listOf(
                SmokeWorkReport(
                    query = "First",
                    stages = listOf(SmokeStageResult("search", SmokeOutcome.PASSED, 1)),
                    startedAtMillis = fixture.lease.startedAtMillis,
                ),
            ),
        )
        every { fixture.store.read() } returns saved
        every { fixture.session.finishTest(any()) } returns DiagnosticCaptureLeaseResult(fixture.window, true)
        fixture.runner.recoverLatest()
        val work = requireNotNull(fixture.runner.state.value.report).works.single()
        work.finished shouldBe false
        work.endedAtMillis shouldBe null
        work.interruption shouldBe "Previous process interrupted"
        work.stagesWithoutTerminalResult.contains("search") shouldBe false
        work.stagesWithoutTerminalResult.contains("page_lists") shouldBe true
        work.stages.single().outcome shouldBe SmokeOutcome.PASSED
    }

    @Test
    fun `partial archive remains shareable but invalid archive is not offered`() = runTest {
        val fixture = fixture()
        coEvery { fixture.probe.execute(any(), any(), any()) } returns SmokeWorkReport(
            "First",
            listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)),
        )
        every { fixture.store.inspectArchive(any()) } returns SmokeArchiveStatus.PARTIAL
        fixture.runner.execute("First")
        fixture.runner.state.value.archiveReady shouldBe true
        fixture.runner.state.value.archiveStatus shouldBe SmokeArchiveStatus.PARTIAL

        every { fixture.store.inspectArchive(any()) } returns SmokeArchiveStatus.INVALID
        fixture.runner.execute("First")
        fixture.runner.state.value.archiveReady shouldBe false
        fixture.runner.state.value.archiveStatus shouldBe SmokeArchiveStatus.INVALID
        verify(exactly = 1) { fixture.store.retainLatestArchive(any()) }
    }

    @Test
    fun `opt-in page lists remain explicitly untested when an earlier stage fails`() = runTest {
        val fixture = fixture()
        coEvery { fixture.probe.execute("First", true, any()) } returns SmokeWorkReport(
            "First",
            listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)),
        )
        fixture.runner.execute("First", checkPageLists = true)
        val report = requireNotNull(fixture.runner.state.value.report)
        report.checkPageLists shouldBe true
        report.works.single().stages.single { it.stage == "page_lists" }.outcome shouldBe SmokeOutcome.NOT_RUN
        report.works.single().passed shouldBe false
        coVerify(exactly = 1) { fixture.probe.execute("First", true, any()) }
    }

    @Test
    fun `sharing rechecks archive integrity and refuses invalid files`() = runTest {
        val fixture = fixture()
        coEvery { fixture.probe.execute(any(), any(), any()) } returns SmokeWorkReport(
            "First",
            listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)),
        )
        fixture.runner.execute("First")
        fixture.runner.state.value.archiveReady shouldBe true
        every { fixture.store.inspectArchive(any()) } returns SmokeArchiveStatus.INVALID
        fixture.runner.shareLatest()
        fixture.runner.state.value.archiveReady shouldBe false
        fixture.runner.state.value.archiveStatus shouldBe SmokeArchiveStatus.INVALID
        verify(exactly = 0) { fixture.exporter.shareArchive(any()) }
    }

    @Test
    fun `revocation during failed export discards current smoke report`() = runTest {
        val fixture = fixture()
        coEvery { fixture.probe.execute(any(), any(), any()) } returns SmokeWorkReport(
            "First",
            listOf(SmokeStageResult("search", SmokeOutcome.EMPTY, 1)),
        )
        coEvery { fixture.exporter.createArchive(any(), any(), any(), any()) } coAnswers {
            every { fixture.store.allowed() } returns false
            error("Persistence revoked")
        }
        fixture.runner.execute("First")
        val state = fixture.runner.state.value
        state.report shouldBe null
        state.exporting shouldBe false
        state.archiveReady shouldBe false
        verify(exactly = 1) { fixture.store.discard(any()) }
        verify(exactly = 0) { fixture.store.retainLatestArchive(any()) }
    }

    @Test
    fun `foreground launch reservation prevents duplicate starts and recovery while a test is active`() = runTest {
        val fixture = fixture()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { fixture.probe.execute(any(), any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            SmokeWorkReport(firstArg<String>(), emptyList())
        }

        fixture.runner.reserveLaunch() shouldBe true
        fixture.runner.reserveLaunch() shouldBe false
        fixture.runner.recoverLatest()
        verify(exactly = 0) { fixture.store.read() }
        val job = launch { fixture.runner.execute("First") }
        entered.await()
        fixture.runner.state.value.running shouldBe true
        fixture.runner.recoverLatest()
        fixture.runner.reserveLaunch() shouldBe false
        verify(exactly = 0) { fixture.store.read() }

        release.complete(Unit)
        job.join()
        fixture.runner.state.value.archiveReady shouldBe true
        fixture.runner.launchPending.value shouldBe true
        fixture.runner.releaseLaunch()
        fixture.runner.launchPending.value shouldBe false
        fixture.runner.reserveLaunch() shouldBe true
        fixture.runner.releaseLaunch("ServiceStartFailed")
        fixture.runner.state.value.error shouldBe "ServiceStartFailed"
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
        every { store.inspectArchive(any()) } returns SmokeArchiveStatus.RETAINED_EXPORT_OK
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
