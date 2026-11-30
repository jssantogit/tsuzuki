package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

/** Source-published numbers in distinct namespaces; neither is canonical. */
@Serializable
data class SeasonalChapterObservation(
    val releaseId: String,
    val collectionNumber: Int?,
    val season: Int,
    val seasonChapter: Int,
    val volume: Int? = null,
)

/**
 * Source labels can carry local season numbering while a separate DTO
 * field carries collection numbering. Preserve both; do not infer offsets,
 * concatenate seasons, discard variants or authorize a chapter.
 */
class ObserveSeasonalChapterNumbering {
    /** A recognizable marker is not necessarily a consistent observation. */
    fun hasExplicitSeasonMarker(release: UnboundSourceRelease): Boolean {
        val label = normalize(release.label)
        val chapterLabel = VOLUME.matchEntire(label)?.groupValues?.get(2) ?: label
        val localLabel = COLLECTION.matchEntire(chapterLabel)?.groupValues?.get(2) ?: chapterLabel
        return season(localLabel) != null || season(normalize(release.title.orEmpty())) != null
    }

    fun execute(release: UnboundSourceRelease): SeasonalChapterObservation? {
        val label = normalize(release.label)
        val title = normalize(release.title.orEmpty())
        val volumeLabel = VOLUME.matchEntire(label)
        val explicitVolume = volumeLabel?.groupValues?.get(1)?.toIntOrNull()
        if (explicitVolume != null && explicitVolume !in 1..MAX_NUMBER) return null
        if (release.volume != null && release.volume !in 1..MAX_NUMBER) return null
        if (explicitVolume != null && release.volume != null && explicitVolume != release.volume) return null
        val chapterLabel = volumeLabel?.groupValues?.get(2) ?: label
        val outer = COLLECTION.matchEntire(chapterLabel)
        val labelSeason = season(outer?.groupValues?.get(2) ?: chapterLabel)
        val titleSeason = season(title)
        val observed = labelSeason ?: return null
        if (title.isNotEmpty() && titleSeason != observed) return null

        val explicitCollection = outer?.groupValues?.get(1)?.toIntOrNull()
        if (explicitCollection != null && explicitCollection !in 1..MAX_NUMBER) return null
        val field = release.rawNumber
        val rawCollection = field?.takeIf { it in 1.0..MAX_NUMBER.toDouble() && it % 1.0 == 0.0 }?.toInt()
        if (field != null && rawCollection == null) return null
        if (explicitCollection != null && rawCollection != null && explicitCollection != rawCollection) return null
        return SeasonalChapterObservation(
            release.id,
            explicitCollection ?: rawCollection,
            observed.first,
            observed.second,
            explicitVolume ?: release.volume,
        )
    }

    private fun season(value: String): Pair<Int, Int>? {
        val match = SHORT.matchEntire(value) ?: LONG.matchEntire(value) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val chapter = match.groupValues[2].toIntOrNull() ?: return null
        if (season !in 1..MAX_NUMBER || chapter !in 1..MAX_NUMBER) return null
        return season to chapter
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('–', '-').replace('—', '-').trim().replace(Regex("\\s+"), " ")

    private companion object {
        const val MAX_NUMBER = 1_000_000
        val VOLUME = Regex("""^vol(?:ume)?\.?\s+([1-9]\d{0,6})\s+(.+)$""")
        val COLLECTION = Regex("""^ch(?:apter)?\.?\s+([1-9]\d{0,6})\s*-\s*(.+)$""")
        val SHORT = Regex("""^s([1-9]\d{0,6})\s*-\s*([1-9]\d{0,6})$""")
        val LONG = Regex("""^season\s+([1-9]\d{0,6})\s*[-:]?\s*(?:chapter|episode|ch\.?|ep\.?)\s+([1-9]\d{0,6})$""")
    }
}
