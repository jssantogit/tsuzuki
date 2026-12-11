package tachiyomi.domain.tsuzuki.chapter.model

/**
 * Orders chapters by their observed numbering scheme without changing canonical identity.
 *
 * Chapters usually have globally increasing numbers, so their structured chapter identity
 * remains the primary sort. A repeated regular identity in different explicit volumes is
 * evidence of volume-local numbering; only then does volume lead the regular chapter order.
 * Unqualified volumes sort after known volumes in this mode rather than being guessed.
 */
fun hasVolumeLocalChapterNumbering(chapters: List<CanonicalChapter>): Boolean {
    val volumeByIdentity = mutableMapOf<CanonicalChapterIdentity, Int>()
    return chapters.any { chapter ->
        if (
            chapter.type != CanonicalChapterType.REGULAR ||
            chapter.baseNumber == null ||
            chapter.volume == null
        ) {
            false
        } else {
            val previousVolume = volumeByIdentity.putIfAbsent(chapter.identity, chapter.volume)
            previousVolume != null && previousVolume != chapter.volume
        }
    }
}

/** See [hasVolumeLocalChapterNumbering] for the conservative reset detection rule. */
fun orderCanonicalChapters(chapters: List<CanonicalChapter>): List<CanonicalChapter> {
    if (chapters.size < 2) return chapters.toList()
    val volumeLocal = hasVolumeLocalChapterNumbering(chapters)
    val hasExactNumbering = chapters.any { it.numberingKind != null }
    // Identity construction normalizes suffixes and validates exact numbering.
    // Materialize it once per row, rather than twice per comparator invocation.
    val entries = chapters.map { chapter ->
        val identity = chapter.identity
        ChapterOrderEntry(
            chapter = chapter,
            identity = identity,
            exactSortKey = if (hasExactNumbering) identity.sortKey else null,
        )
    }
    val comparator = Comparator<ChapterOrderEntry> { left, right ->
        if (volumeLocal) {
            val typeOrder = left.chapter.type.sortRank.compareTo(right.chapter.type.sortRank)
            if (typeOrder != 0) return@Comparator typeOrder
            val volumeOrder = left.volume.compareTo(right.volume)
            if (volumeOrder != 0) return@Comparator volumeOrder
        }

        // Preserve the mixed legacy/exact comparison contract, including the
        // historical signed-number behavior when both rows are legacy.
        val identityOrder = if (left.identity.numberingKind != null || right.identity.numberingKind != null) {
            requireNotNull(left.exactSortKey).compareTo(requireNotNull(right.exactSortKey))
        } else {
            left.identity.compareTo(right.identity)
        }
        if (identityOrder != 0) return@Comparator identityOrder
        if (!volumeLocal) {
            val volumeOrder = left.volume.compareTo(right.volume)
            if (volumeOrder != 0) return@Comparator volumeOrder
        }
        left.chapter.id.compareTo(right.chapter.id)
    }
    return entries.sortedWith(comparator).map { it.chapter }
}

private data class ChapterOrderEntry(
    val chapter: CanonicalChapter,
    val identity: CanonicalChapterIdentity,
    val exactSortKey: String?,
) {
    val volume = chapter.volume ?: Int.MAX_VALUE
}
