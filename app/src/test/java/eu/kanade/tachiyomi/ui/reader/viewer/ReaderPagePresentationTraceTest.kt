package eu.kanade.tachiyomi.ui.reader.viewer

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticReaderPresentationPhase

class ReaderPagePresentationTraceTest {
    @Test
    fun `prefetched or unready view cannot claim visible draw`() {
        val events = mutableListOf<DiagnosticReaderPresentationPhase>()
        val trace = ReaderPagePresentationTrace { phase, _ -> events += phase }
        trace.drawn(true)
        trace.ready()
        trace.ready()
        trace.drawn(false)
        events shouldBe
            listOf(DiagnosticReaderPresentationPhase.PREPARE_STARTED, DiagnosticReaderPresentationPhase.IMAGE_READY)
        trace.drawn(true)
        trace.drawn(true)
        trace.cancel()
        events.last() shouldBe DiagnosticReaderPresentationPhase.VISIBLE_DRAW
        events.size shouldBe 3
    }

    @Test
    fun `failure and recycle are terminal and isolated`() {
        val outcomes = mutableListOf<DiagnosticOutcome>()
        val failed = ReaderPagePresentationTrace { _, outcome -> outcomes += outcome }
        failed.failed()
        failed.ready()
        failed.drawn(true)
        outcomes shouldBe listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.FAILED)
        val recycled = ReaderPagePresentationTrace { _, outcome -> outcomes += outcome }
        recycled.cancel()
        recycled.ready()
        recycled.drawn(true)
        outcomes.takeLast(2) shouldBe listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.CANCELLED)
    }
}
