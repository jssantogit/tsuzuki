package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import tachiyomi.domain.tsuzuki.chapter.interactor.hasConflictingIntegerChapterHint
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import java.text.Normalizer
import java.util.Locale

/** Source-local evidence only; offsets are observations, never extrapolated. */
@Serializable
data class SeasonalSequenceDiagnostic(
    val season: Int,
    val volume: Int?,
    val releases: List<SeasonalChapterObservation>,
    val repeatedLocalNumbers: List<Int>,
    val conflictingLocalNumbers: List<Int>,
    val conflictingCollectionNumbers: List<Int>,
    val observedOffsets: Set<Int>,
)

@Serializable
data class SequenceInventoryDiagnostic(
    val hid: String,
    val stop: SourceInventoryStop,
    val observations: Int,
    val wholeNumbers: Int,
    val chapterOne: Int,
    val unknownLabels: Int,
    val conflictingVolumes: Int,
    val foreignLanguage: Int,
    val unknownLanguage: Int,
    val repeatedNumbers: List<Int>,
    val seasonalSequences: List<SeasonalSequenceDiagnostic> = emptyList(),
    val unresolvedSeasonalLabels: Int = 0,
    val conflictingNumberHints: Int = 0,
)

/** Candidate title correspondence is not a reviewed chapter anchor. */
@Serializable
data class SequenceTitleHint(
    val leftRelease: String,
    val rightRelease: String,
    val leftNumber: Int,
    val rightNumber: Int,
)

@Serializable
data class SequencePairDiagnostic(
    val leftHid: String,
    val rightHid: String,
    val sharedWholeNumbers: Int,
    val titleHints: List<SequenceTitleHint>,
    val conflictingTitleVolumes: Int,
    val offsets: Set<Int>,
)

@Serializable
data class UnboundSequenceDiagnostic(
    val provider: String,
    val facet: String,
    val inventories: List<SequenceInventoryDiagnostic>,
    val pairs: List<SequencePairDiagnostic>,
)

/**
 * Read-only comparison of observed releases, including partially collected
 * inventories. Exact unique titles can identify candidates for independent
 * review, never authorize a ChapterAnchor or establish edition equivalence.
 */
class AnalyzeUnboundSequences {
    private val parser = ParseCanonicalChapterLabel()
    private val volumes = ParseCanonicalChapterVolume()
    private val seasonal = ObserveSeasonalChapterNumbering()

    private data class Row(
        val release: UnboundSourceRelease,
        val number: Int?,
        val volume: Int?,
        val unknown: Boolean,
        val conflictingVolume: Boolean,
        val conflictingNumberHint: Boolean,
    )

    fun execute(inventories: List<UnboundSourceInventory>): UnboundSequenceDiagnostic {
        require(inventories.size in 1..8)
        require(inventories.map { it.hid }.distinct().size == inventories.size)
        val provider = inventories.first().provider
        val facet = requireNotNull(inventories.first().facet)
        require(inventories.all { it.provider == provider && it.facet == facet })
        require(inventories.all { it.releases.size <= 10_000 })
        require(inventories.all { inv -> inv.releases.map { it.id }.distinct().size == inv.releases.size })
        val sorted = inventories.sortedBy { it.hid }
        val rows = sorted.associate { it.hid to it.releases.map(::parse) }
        val eligible = rows.mapValues { (_, values) ->
            values.filter { row -> row.number != null && row.release.reportedLanguage == facet }
        }
        val summaries = sorted.map { inv ->
            val all = rows.getValue(inv.hid)
            val numbered = eligible.getValue(inv.hid)
            val seasonalRows = inv.releases.filter {
                it.reportedLanguage == facet && seasonal.hasExplicitSeasonMarker(it)
            }
            val seasonalObservations = seasonalRows.mapNotNull(seasonal::execute)
            SequenceInventoryDiagnostic(
                inv.hid,
                inv.stop,
                all.size,
                numbered.size,
                numbered.count { it.number == 1 },
                all.count { it.unknown },
                all.count { it.conflictingVolume },
                all.count { it.release.reportedLanguage != null && it.release.reportedLanguage != facet },
                all.count { it.release.reportedLanguage == null },
                numbered.groupBy { requireNotNull(it.number) }.filterValues { it.size > 1 }.keys.sorted(),
                summarizeSeasons(seasonalObservations),
                seasonalRows.size - seasonalObservations.size,
                all.count { it.conflictingNumberHint },
            )
        }
        val pairs = sorted.flatMapIndexed { index, left ->
            sorted.drop(index + 1).map { right ->
                val l = eligible.getValue(left.hid)
                val r = eligible.getValue(right.hid)
                val leftTitles = uniqueTitles(rows.getValue(left.hid), l)
                val rightTitles = uniqueTitles(rows.getValue(right.hid), r)
                val hints = mutableListOf<SequenceTitleHint>()
                var conflicts = 0
                for (title in leftTitles.keys.intersect(rightTitles.keys).sorted()) {
                    val a = leftTitles.getValue(title)
                    val b = rightTitles.getValue(title)
                    if (a.volume != null && b.volume != null && a.volume != b.volume) {
                        conflicts++
                        continue
                    }
                    hints += SequenceTitleHint(
                        a.release.id,
                        b.release.id,
                        requireNotNull(a.number),
                        requireNotNull(b.number),
                    )
                }
                SequencePairDiagnostic(
                    left.hid,
                    right.hid,
                    l.map { it.number }.toSet().intersect(r.map { it.number }.toSet()).size,
                    hints,
                    conflicts,
                    hints.map { it.rightNumber - it.leftNumber }.toSet(),
                )
            }
        }
        return UnboundSequenceDiagnostic(provider, facet, summaries, pairs)
    }

    private fun summarizeSeasons(observations: List<SeasonalChapterObservation>): List<SeasonalSequenceDiagnostic> =
        observations.groupBy { it.season to it.volume }.entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second ?: 0 }))
            .map { (key, rows) ->
                val local = rows.groupBy { it.seasonChapter }
                val collection = rows.filter { it.collectionNumber != null }
                    .groupBy { requireNotNull(it.collectionNumber) }
                val localConflicts = local.filterValues { group ->
                    group.mapNotNull { it.collectionNumber }.distinct().size > 1
                }
                val collectionConflicts = collection.filterValues { group ->
                    group.map { it.seasonChapter }.distinct().size > 1
                }
                SeasonalSequenceDiagnostic(
                    key.first,
                    key.second,
                    rows.sortedBy { it.releaseId },
                    local.filterValues { it.size > 1 }.keys.sorted(),
                    localConflicts.keys.sorted(),
                    collectionConflicts.keys.sorted(),
                    rows.mapNotNull { row -> row.collectionNumber?.minus(row.seasonChapter) }.toSortedSet(),
                )
            }

    private fun parse(release: UnboundSourceRelease): Row {
        // Structured hints may veto a plain number, but never supply one.
        val parsed = parser.execute(release.label)
        val identity = parsed.identity
        val numberConflict = hasConflictingIntegerChapterHint(parsed, release.rawNumber)
        val assessment = volumes.assessSourceVolume(release.label, release.volume)
        val whole = identity.baseNumber?.takeIf {
            it in 1..1_000_000 &&
                identity.type == CanonicalChapterType.REGULAR &&
                identity.part == null &&
                identity.alphaSuffix == null &&
                identity.numberingKind == null &&
                assessment.rejection == null &&
                !numberConflict &&
                !seasonal.hasExplicitSeasonMarker(release)
        }
        return Row(
            release,
            whole,
            assessment.observedVolume,
            identity.type == CanonicalChapterType.UNKNOWN,
            assessment.rejection != null,
            numberConflict,
        )
    }

    private fun uniqueTitles(all: List<Row>, eligible: List<Row>): Map<String, Row> {
        val groups = all.mapNotNull { row -> titleKey(row.release.title)?.let { it to row } }
            .groupBy({ it.first }, { it.second })
        val eligibleIds = eligible.map { it.release.id }.toSet()
        return groups.filterValues { it.size == 1 && it.single().release.id in eligibleIds }
            .mapValues { it.value.single() }
    }

    private fun titleKey(value: String?): String? {
        val key = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .trim().replace(Regex("\\s+"), " ")
        if (key.length < 6 || key.count(Char::isLetter) < 4) return null
        if (key.matches(
                Regex("(chapter|ch\\.?|part|volume|vol\\.?|episode|extra|special|prologue|epilogue)[\\s.:#-]*[0-9.]*"),
            )
        ) {
            return null
        }
        return key
    }
}
