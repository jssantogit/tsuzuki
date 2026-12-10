package eu.kanade.tachiyomi.ui.reader.viewer

import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticReaderPresentationPhase

/** Main-thread, one presentation attempt. View-ready and visible draw are distinct. */
internal class ReaderPagePresentationTrace(
    private val emit: (DiagnosticReaderPresentationPhase, DiagnosticOutcome) -> Unit,
) {
    private var ready = false
    private var terminal = false

    init {
        record(DiagnosticReaderPresentationPhase.PREPARE_STARTED, DiagnosticOutcome.STARTED)
    }

    fun ready() {
        if (terminal || ready) return
        ready = true
        record(DiagnosticReaderPresentationPhase.IMAGE_READY, DiagnosticOutcome.READY)
    }

    fun drawn(visible: Boolean) {
        if (terminal || !ready || !visible) return
        terminal = true
        record(DiagnosticReaderPresentationPhase.VISIBLE_DRAW, DiagnosticOutcome.SUCCEEDED)
    }

    fun failed() {
        if (terminal) return
        terminal = true
        record(DiagnosticReaderPresentationPhase.IMAGE_FAILED, DiagnosticOutcome.FAILED)
    }

    fun cancel() {
        if (terminal) return
        terminal = true
        record(DiagnosticReaderPresentationPhase.VIEW_CANCELLED, DiagnosticOutcome.CANCELLED)
    }

    private fun record(phase: DiagnosticReaderPresentationPhase, outcome: DiagnosticOutcome) {
        runCatching { emit(phase, outcome) }
    }
}
