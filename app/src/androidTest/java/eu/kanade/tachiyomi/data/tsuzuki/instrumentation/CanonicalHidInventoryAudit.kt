package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPage

/**
 * Research-only audit of the real chapter calls. It never authorizes a source,
 * changes a cursor, publishes evidence or treats a missing checkpoint as terminal.
 */
internal class CanonicalHidInventoryAudit {
    private data class Lane(
        val pages: MutableMap<String?, ProviderPage<ProviderChapterObservation>> = mutableMapOf(),
        var invalid: Boolean = false,
        var count: Int = 0,
    )

    data class Inventory(val outcome: String, val pages: Int, val observations: List<ProviderChapterObservation>)

    private val lanes = mutableMapOf<ProviderBindingRef, Lane>()

    @Synchronized
    fun clear() = lanes.clear()

    @Synchronized
    fun observe(ref: ProviderBindingRef, cursor: ProviderCursor?, page: ProviderPage<ProviderChapterObservation>) {
        val lane = lanes.getOrPut(ref) { Lane() }
        val key = cursor?.value
        val previous = lane.pages[key]
        if (previous != null) {
            if (previous != page) lane.invalid = true
            return
        }
        if (lane.pages.size >= 256 || page.items.size > 16_000 - lane.count) {
            lane.invalid = true
            return
        }
        lane.pages[key] = page
        lane.count += page.items.size
    }

    @Synchronized
    fun inventory(ref: ProviderBindingRef): Inventory {
        val lane = lanes[ref] ?: return Inventory("NO_PAGES", 0, emptyList())
        if (lane.invalid) return Inventory("CONFLICT_OR_LIMIT", 0, emptyList())
        val seenCursors = mutableSetOf<String?>()
        val seenChapters = mutableSetOf<String>()
        val observations = mutableListOf<ProviderChapterObservation>()
        var cursor: String? = null
        while (true) {
            if (!seenCursors.add(cursor)) return Inventory("CURSOR_CYCLE", seenCursors.size, emptyList())
            val page = lane.pages[cursor] ?: return Inventory("CURSOR_INCOMPLETE", seenCursors.size - 1, emptyList())
            for (item in page.items) {
                if (!seenChapters.add(item.providerChapterId)) {
                    return Inventory("DUPLICATE_CHAPTER_ID", seenCursors.size, emptyList())
                }
                observations += item
            }
            cursor = page.nextCursor?.value
            if (cursor == null) {
                if (seenCursors.size != lane.pages.size) {
                    return Inventory("DISCONNECTED_PAGES", seenCursors.size, emptyList())
                }
                return Inventory(
                    if (observations.isEmpty()) "TERMINAL_EMPTY" else "TERMINAL_OBSERVED",
                    seenCursors.size,
                    observations,
                )
            }
        }
    }
}
