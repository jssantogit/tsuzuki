package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class DefaultStructuredDiagnosticRecorderTest {
    @Test
    fun `uses valid stable per-process session and private type-specific references`() {
        val captureState = mockk<DiagnosticCaptureState>(relaxed = true)
        val crashContextStore = mockk<DiagnosticCrashContextStore>(relaxed = true)
        val recorder = DefaultStructuredDiagnosticRecorder(
            mockk<LocalStructuredDiagnosticHistory>(relaxed = true),
            DiagnosticRecorderHealth(),
            captureState,
            crashContextStore,
        )
        val otherProcess = DefaultStructuredDiagnosticRecorder(
            mockk<LocalStructuredDiagnosticHistory>(relaxed = true),
            DiagnosticRecorderHealth(),
            captureState,
            crashContextStore,
        )

        assertEquals(UUID.fromString(recorder.sessionId).toString(), recorder.sessionId)
        assertNotEquals(recorder.sessionId, otherProcess.sessionId)

        val canonicalRef = recorder.canonicalTitleReference("canonical-title-id")!!
        val mihonRef = recorder.mihonMangaReference(123L)!!
        val catalogItemRef = recorder.catalogItemReference("kitsu", "k1")!!
        val catalogIdentityRef = recorder.catalogIdentityReference("mal", "21")!!
        assertTrue(canonicalRef.matches(Regex("^[0-9a-f]{32}$")))
        assertTrue(mihonRef.matches(Regex("^[0-9a-f]{32}$")))
        assertTrue(catalogItemRef.matches(Regex("^[0-9a-f]{32}$")))
        assertTrue(catalogIdentityRef.matches(Regex("^[0-9a-f]{32}$")))
        assertEquals(canonicalRef, recorder.canonicalTitleReference("canonical-title-id"))
        assertEquals(catalogItemRef, recorder.catalogItemReference("kitsu", "k1"))
        assertEquals(catalogIdentityRef, recorder.catalogIdentityReference("mal", "21"))
        assertNotEquals(canonicalRef, mihonRef)
        assertNotEquals(canonicalRef, catalogItemRef)
        assertNotEquals(catalogItemRef, catalogIdentityRef)
        assertNotEquals(canonicalRef, otherProcess.canonicalTitleReference("canonical-title-id"))
        assertNotEquals(catalogItemRef, otherProcess.catalogItemReference("kitsu", "k1"))
        assertNull(recorder.canonicalTitleReference(""))
        assertNull(recorder.mihonMangaReference(0))
        assertNull(recorder.catalogItemReference("", "k1"))
        assertNull(recorder.catalogIdentityReference("mal", ""))
    }

    @Test
    fun `capture references survive recorder recreation but change with a new capture`() {
        val history = mockk<LocalStructuredDiagnosticHistory>()
        every { history.persistenceAllowed() } returns true
        val state = mockk<DiagnosticCaptureState>()
        every { state.referenceSalt() } returns ByteArray(32) { 1 }
        fun recorder() = DefaultStructuredDiagnosticRecorder(
            history,
            DiagnosticRecorderHealth(),
            state,
            mockk(relaxed = true),
        )
        val first = recorder()
        val second = recorder()
        val previous = first.canonicalTitleReference("title")
        assertNotEquals(first.sessionId, second.sessionId)
        assertEquals(previous, second.canonicalTitleReference("title"))
        every { state.referenceSalt() } returns ByteArray(32) { 2 }
        assertNotEquals(previous, second.canonicalTitleReference("title"))
        every { history.persistenceAllowed() } returns false
        assertNotEquals(first.canonicalTitleReference("title"), second.canonicalTitleReference("title"))
    }
}
