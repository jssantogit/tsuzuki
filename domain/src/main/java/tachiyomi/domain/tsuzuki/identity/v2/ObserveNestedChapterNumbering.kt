package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

/** Two observed numbering namespaces, neither of which is a canonical assignment. */
@Serializable
data class NestedChapterNumbering(
    val releaseId: String,
    val collectionNumber: Int,
    val namedSequence: String,
    val sequenceNumber: Int,
)

/**
 * Recognize a numbered collection label containing a separately named
 * numbered sequence. Keep the original release untouched. A named sequence
 * is a review hint, not permission to bypass conflicting-marker rejection.
 */
class ObserveNestedChapterNumbering {
    fun execute(release: UnboundSourceRelease): NestedChapterNumbering? {
        val label = normalize(release.label)
        val title = normalize(release.title.orEmpty())
        val outer = OUTER.matchEntire(label) ?: return null
        val inner = INNER.matchEntire(title) ?: return null
        if (outer.groupValues[2] != title) return null
        val collectionNumber = outer.groupValues[1].toIntOrNull() ?: return null
        val sequenceNumber = inner.groupValues[2].toIntOrNull() ?: return null
        val name = inner.groupValues[1].trim()
        if (collectionNumber !in 1..1_000_000 || sequenceNumber !in 1..1_000_000) return null
        // A separate collection number cannot contradict the structured source field.
        if (release.rawNumber != null && release.rawNumber != collectionNumber.toDouble()) return null
        if (collectionNumber == sequenceNumber || name.count(Char::isLetter) < 4) return null
        if (MARKER.containsMatchIn(name) || name.none(Char::isLetter)) return null
        return NestedChapterNumbering(release.id, collectionNumber, name, sequenceNumber)
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('–', '-').replace('—', '-').trim().replace(Regex("\\s+"), " ")

    private companion object {
        val OUTER = Regex("^ch(?:apter)?\\.?\\s+([1-9]\\d{0,6})\\s*-\\s*(.+)$")
        val INNER = Regex("^(.+?)\\s+ch(?:apter)?\\.?\\s+([1-9]\\d{0,6})(?:\\s*\\([^()]+\\))?$")
        val MARKER = Regex("\\b(?:ch(?:apter)?|vol(?:ume)?|part|capitulo)\\.?\\s*\\d+")
    }
}
