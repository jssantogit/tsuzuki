package tachiyomi.domain.tsuzuki.provider.reading

/**
 * Durable witness of the exact prefix of an immutable native MangaDot inventory.
 * A plain offset, timestamp or generic provider cursor cannot supply this proof.
 * The checkpoint CAS stores the witness only after the associated evidence is durable.
 */
data class NativeMangaDotInventoryPrefix(
    val generation: String,
    val observedAt: Long,
    val chapterKeys: List<String>,
) {
    init {
        require(GENERATION.matches(generation))
        require(observedAt >= 0)
        require(chapterKeys.size in 1..MAX_ROWS)
        require(chapterKeys.all(CHAPTER_KEY::matches))
        require(chapterKeys.toSet().size == chapterKeys.size)
    }

    fun matches(ref: ProviderBindingRef, cursor: ProviderCursor): Boolean {
        val parsed = parseCursor(ref, cursor) ?: return false
        return parsed.generation == generation && parsed.offset == chapterKeys.size
    }

    fun encode(): String = buildString {
        appendLine(generation)
        appendLine(observedAt)
        append(chapterKeys.joinToString("\n"))
    }

    companion object {
        private const val MAX_ROWS = 16_000
        private const val MAX_ENCODED_LENGTH = MAX_ROWS * 40 + 128
        private val GENERATION = Regex("[a-f0-9]{16}")
        private val CHAPTER_KEY = Regex("mangadot:(uploads|chapters):[1-9][0-9]{0,15}")
        private val CURSOR = Regex("m1:([1-9][0-9]{0,15}):(en|pt-br|pt|es):([a-f0-9]{16}):([1-9][0-9]{0,4})")

        fun decode(encoded: String?): NativeMangaDotInventoryPrefix? {
            if (encoded == null || encoded.length > MAX_ENCODED_LENGTH) return null
            val fields = encoded.split('\n')
            if (fields.size !in 3..MAX_ROWS + 2) return null
            val observedAt = fields[1].toLongOrNull() ?: return null
            return try {
                NativeMangaDotInventoryPrefix(fields[0], observedAt, fields.drop(2))
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /**
         * All accepted rows of the current round, in wire order. A resume without
         * a matching prior witness can never manufacture the missing prefix.
         */
        internal fun extend(
            ref: ProviderBindingRef,
            startingCursor: ProviderCursor?,
            previous: NativeMangaDotInventoryPrefix?,
            nextCursor: ProviderCursor?,
            newKeys: List<String>,
            observedAt: Long,
        ): NativeMangaDotInventoryPrefix? {
            if (!MangaAllNativeChapterCoverage.supports(12L, ref) || newKeys.isEmpty()) return null
            if (startingCursor != null) {
                if (previous == null || !previous.matches(ref, startingCursor) ||
                    previous.observedAt != observedAt
                ) {
                    return null
                }
            } else if (previous != null) {
                return null
            }
            val next = nextCursor?.let { parseCursor(ref, it) ?: return null }
            val generation = previous?.generation ?: next?.generation ?: return null
            val keys = previous?.chapterKeys.orEmpty() + newKeys
            if (next != null && (next.generation != generation || next.offset != keys.size)) return null
            return try {
                NativeMangaDotInventoryPrefix(generation, observedAt, keys)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /**
         * The reviewed native cursor is scoped to one immutable generation and
         * exact work/language. Ordinary opaque script cursors remain supported,
         * but a scan cannot switch between native and opaque pagination.
         */
        internal fun acceptsContinuation(
            ref: ProviderBindingRef,
            current: ProviderCursor?,
            next: ProviderCursor?,
            rowCount: Int,
        ): Boolean {
            val currentNative = current?.value?.startsWith("m1:") == true
            val nextNative = next?.value?.startsWith("m1:") == true
            if (!currentNative && !nextNative) return true
            val previous = if (currentNative) parseCursor(ref, checkNotNull(current)) ?: return false else null
            val following = if (nextNative) parseCursor(ref, checkNotNull(next)) ?: return false else null
            if (current != null && previous == null) return false
            if (next != null && following == null) return false
            val offset = previous?.offset ?: 0
            if (rowCount < 0 || rowCount > MAX_ROWS - offset) return false
            if (following == null) return previous != null
            if (rowCount == 0) return false
            return following.offset == offset + rowCount &&
                (previous == null || previous.generation == following.generation)
        }

        internal fun acceptsStartingCursor(
            ref: ProviderBindingRef,
            cursor: ProviderCursor?,
            priorKeyCount: Int,
        ): Boolean {
            if (cursor?.value?.startsWith("m1:") != true) return priorKeyCount == 0
            val parsed = parseCursor(ref, checkNotNull(cursor)) ?: return false
            return priorKeyCount == 0 || parsed.offset == priorKeyCount
        }

        private fun parseCursor(ref: ProviderBindingRef, cursor: ProviderCursor): NativeCursor? {
            if (!MangaAllNativeChapterCoverage.supports(12L, ref)) return null
            val match = CURSOR.matchEntire(cursor.value) ?: return null
            if (match.groupValues[1] != ref.externalWorkId.removePrefix("mangadot:") ||
                match.groupValues[2] != ref.facetId
            ) {
                return null
            }
            val offset = match.groupValues[4].toIntOrNull()?.takeIf { it in 1..MAX_ROWS } ?: return null
            return NativeCursor(match.groupValues[3], offset)
        }

        private data class NativeCursor(val generation: String, val offset: Int)
    }
}
