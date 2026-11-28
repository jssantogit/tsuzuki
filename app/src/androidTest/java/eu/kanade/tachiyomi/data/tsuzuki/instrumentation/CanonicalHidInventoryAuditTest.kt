package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import org.junit.Assert.assertEquals
import org.junit.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPage

class CanonicalHidInventoryAuditTest {
    private val dex = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadex:fixture")
    private val dot = dex.copy(externalWorkId = "mangadot:1")
    private val next = ProviderCursor("next")

    private fun page(id: String, number: Int, cursor: ProviderCursor? = null) = ProviderPage(
        items = listOf(ProviderChapterObservation(id, "Chapter $number", rawNumber = number.toDouble())),
        nextCursor = cursor,
    )

    @Test
    fun terminalChainRemainsBoundToItsHid() {
        val audit = CanonicalHidInventoryAudit()
        audit.observe(dex, null, page("c1", 1, next))
        audit.observe(dot, null, page("c1", 1))
        assertEquals("CURSOR_INCOMPLETE", audit.inventory(dex).outcome)
        assertEquals("TERMINAL_OBSERVED", audit.inventory(dot).outcome)
        audit.observe(dex, next, page("c2", 2))
        audit.observe(dex, null, page("c1", 1, next))
        val result = audit.inventory(dex)
        assertEquals("TERMINAL_OBSERVED", result.outcome)
        assertEquals(2, result.pages)
        assertEquals(listOf("c1", "c2"), result.observations.map { it.providerChapterId })
        audit.clear()
        assertEquals("NO_PAGES", audit.inventory(dex).outcome)
    }

    @Test
    fun duplicateAcrossPagesAndConflictingReplaysFailClosed() {
        val audit = CanonicalHidInventoryAudit()
        audit.observe(dex, null, page("c1", 1, next))
        audit.observe(dex, next, page("c1", 2))
        assertEquals("DUPLICATE_CHAPTER_ID", audit.inventory(dex).outcome)
        audit.clear()
        audit.observe(dex, null, page("c1", 1, next))
        audit.observe(dex, null, page("other", 1, next))
        assertEquals("CONFLICT_OR_LIMIT", audit.inventory(dex).outcome)
    }

    @Test
    fun cycleDisconnectedPagesAndEmptyInventoryAreDistinct() {
        val audit = CanonicalHidInventoryAudit()
        audit.observe(dex, null, page("c1", 1, next))
        audit.observe(dex, next, page("c2", 2, next))
        assertEquals("CURSOR_CYCLE", audit.inventory(dex).outcome)
        audit.clear()
        audit.observe(dex, null, page("c1", 1))
        audit.observe(dex, next, page("c2", 2))
        assertEquals("DISCONNECTED_PAGES", audit.inventory(dex).outcome)
        audit.clear()
        audit.observe(dex, null, ProviderPage(items = emptyList(), nextCursor = null))
        assertEquals("TERMINAL_EMPTY", audit.inventory(dex).outcome)
    }
}
