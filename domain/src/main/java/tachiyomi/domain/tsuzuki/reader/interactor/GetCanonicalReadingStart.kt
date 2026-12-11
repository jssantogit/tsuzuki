package tachiyomi.domain.tsuzuki.reader.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.orderCanonicalChapters
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterProgress
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReadingStart
import tachiyomi.domain.tsuzuki.reader.repository.CanonicalReadingRepository

@Inject
class GetCanonicalReadingStart(
    private val canonicalChapterRepository: CanonicalChapterRepository,
    private val canonicalReadingRepository: CanonicalReadingRepository,
) {

    suspend fun execute(canonicalTitleId: String): CanonicalReadingStart {
        // Consumers and test repositories must use the same order as chapter
        // navigation, including volumes whose numbering restarts from one.
        val chapters = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
        if (chapters.isEmpty()) return CanonicalReadingStart.Unavailable(canonicalTitleId)
        val progress = canonicalReadingRepository.getProgressByCanonicalTitleId(canonicalTitleId)
        return canonicalReadingStartFromSnapshot(
            canonicalTitleId,
            chapters,
            progress.associateBy {
                it.canonicalChapterId
            },
        )
    }
}

/** Reuse the caller's immutable chapter/progress snapshot, avoiding a second database read. */
fun canonicalReadingStartFromSnapshot(
    canonicalTitleId: String,
    chapters: List<CanonicalChapter>,
    progressByChapter: Map<String, CanonicalChapterProgress>,
): CanonicalReadingStart {
    val ordered = orderCanonicalChapters(chapters)
    if (ordered.isEmpty()) return CanonicalReadingStart.Unavailable(canonicalTitleId)

    // Timestamp remains authoritative. On an exact tie, prefer the later
    // chapter in canonical reading order, not the legacy numeric sortKey:
    // Vol. 2 Ch. 1 follows Vol. 1 Ch. 2 when volume numbering resets.
    val active = ordered.asReversed()
        .asSequence()
        .mapNotNull { chapter ->
            progressByChapter[chapter.id]
                ?.takeIf { !it.read }
                ?.let { progress -> chapter to progress }
        }
        .maxByOrNull { it.second.updatedAt }
        ?.first

    val target = active
        ?: ordered.firstOrNull { progressByChapter[it.id]?.read != true }
        ?: ordered.last()

    return CanonicalReadingStart.Ready(target.id)
}
