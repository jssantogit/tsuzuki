package tachiyomi.domain.tsuzuki.catalog.model

import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import java.text.Normalizer
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

private val SEARCH_TITLE_SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

private fun searchTitleKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .replace(SEARCH_TITLE_SEPARATORS, " ")
        .trim()

private val LATIN_TITLE_MARKS = Regex("(?<=\\p{IsLatin})\\p{M}+")

private fun compactSearchTitleKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(LATIN_TITLE_MARKS, "")
        .filterNot(Char::isWhitespace)

private fun CatalogItem.searchNames(): List<String> = listOf(title) + titles.values

private fun CatalogItem.searchNameKeys(): Set<String> =
    searchNames().map(::searchTitleKey).filter(String::isNotBlank).toSet()

/** An exact normalized title/alias match, not independent work identity. */
internal fun exactCatalogSearchName(query: String, item: CatalogItem): Boolean =
    searchTitleKey(query).let { it.isNotBlank() && it in item.searchNameKeys() }

/**
 * One native retrieval opportunity for an exact, sparse manhua record.
 * Do not expand ambiguous searches or records with independent crosswalks/credits.
 */
internal fun sparseManhuaNativeSearchHint(query: String, items: List<CatalogItem>): String? {
    val candidate = items.filter { exactCatalogSearchName(query, it) }.singleOrNull() ?: return null
    if (candidate.format != CatalogItemFormat.MANHUA || candidate.hasIdentityConflict ||
        candidate.identityConflict || candidate.authors.isNotEmpty() || candidate.artists.isNotEmpty()
    ) {
        return null
    }
    val ids = candidate.safeExternalIdsOrNull() ?: return null
    if (ids.any { (provider, id) -> provider != candidate.provider || id != candidate.providerId }) return null
    return candidate.titles.entries.asSequence()
        .filter { (key, _) ->
            val normalized = key.lowercase(Locale.ROOT).replace('-', '_')
            normalized == "zh" || normalized.startsWith("zh_")
        }
        .sortedBy { it.key }
        .map { it.value.trim() }
        .firstOrNull { hint ->
            hint.length in 2..128 && searchTitleKey(hint) != searchTitleKey(query) &&
                hint.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        }
}

private const val UNRELATED_SEARCH_RANK = 6

private fun searchRelevance(key: String, item: CatalogItem): Int {
    val primary = setOf(searchTitleKey(item.title), searchTitleKey(item.preferredDisplayTitle()))
    val aliases = item.searchNameKeys() - primary
    if (key in primary) return 0
    if (primary.any { it.startsWith("$key ") }) return 1
    if (key in aliases) return 2
    if (aliases.any { it.startsWith("$key ") }) return 3
    val words = key.split(' ').filter(String::isNotBlank)
    fun matchesWords(name: String): Boolean {
        val tokens = name.split(' ')
        return words.isNotEmpty() && words.all { word ->
            tokens.any { it == word || (word.length >= 3 && it.startsWith(word)) }
        }
    }
    if (primary.any(::matchesWords)) return 4
    if (aliases.any(::matchesWords)) return 5
    return UNRELATED_SEARCH_RANK
}

/** Results without title/alias support stay accessible separately, not mixed with the main list. */
fun secondaryUnrelatedSearchResults(query: String, items: List<CatalogItem>): List<CatalogItem> {
    val key = searchTitleKey(query)
    if (key.isBlank()) return emptyList()
    return items.filter { searchRelevance(key, it) == UNRELATED_SEARCH_RANK }
}

/** Stable relevance order. Normalize each row once, not once per sort comparison. */
fun prioritizeCatalogSearchResults(query: String?, items: List<CatalogItem>): List<CatalogItem> {
    val key = searchTitleKey(query.orEmpty())
    if (key.isEmpty()) return items.interleaveCatalogProviders()
    return items.groupBy { searchRelevance(key, it) }
        .toSortedMap()
        .values
        .flatMap { it.interleaveCatalogProviders() }
}

private val NUMBERED_SUFFIX = Regex("\\s*\\(\\s*([0-9]{1,3})\\s*\\)\\s*$")

/**
 * Bangumi exposes individual books beside works. Group repeated numbered candidates only
 * when a non-numbered exact work result is also visible; no inferred identity is persisted.
 * Explicit numbered queries, other providers and isolated ambiguous candidates remain visible.
 */
fun secondaryNumberedSearchResults(query: String, items: List<CatalogItem>): List<CatalogItem> {
    val key = searchTitleKey(query)
    if (key.isBlank() || key.any(Char::isDigit)) return emptyList()
    val hasExactWork = items.any { item ->
        item.format == CatalogItemFormat.MANGA &&
            item.searchNames().any { name -> searchTitleKey(name) == key } &&
            item.searchNames().none { NUMBERED_SUFFIX.containsMatchIn(it) }
    }
    if (!hasExactWork) return emptyList()

    val families = items.asSequence()
        .filter { it.provider == "bangumi" && it.format == CatalogItemFormat.MANGA }
        .mapNotNull { item ->
            val matches = item.searchNames().mapNotNull { name ->
                val normalized = Normalizer.normalize(name, Normalizer.Form.NFKC)
                val suffix = NUMBERED_SUFFIX.find(normalized) ?: return@mapNotNull null
                val stem = searchTitleKey(normalized.substring(0, suffix.range.first))
                if (stem != key && !stem.startsWith("$key ")) return@mapNotNull null
                stem to suffix.groupValues[1].toInt()
            }
            matches.firstOrNull()?.let { Triple(item, it.first, it.second) }
        }
        .groupBy { it.second }

    return families.values.flatMap { family ->
        if (family.map { it.third }.distinct().size < 2) {
            emptyList()
        } else {
            family.map { it.first }
        }
    }
}

/**
 * Search presentation only. A corroborated duplicate never contributes inferred external IDs
 * to the representative. Unknown or conflicting evidence leaves the candidates separate.
 */
fun collapseCorroboratedSearchDuplicates(items: List<CatalogItem>): List<CatalogItem> =
    collapseCorroboratedSearchDuplicatesWithGroups(items).items

fun collapseCorroboratedSearchDuplicatesWithGroups(items: List<CatalogItem>): CatalogPresentationProjection {
    val suppressed = mutableSetOf<Int>()
    val groups = mutableListOf<CatalogPresentationGroup>()
    searchDuplicateCandidateGroups(items).forEach { indices ->
        val candidates = indices.map(items::get)
        corroboratedSearchDuplicateClusters(candidates).forEach { cluster ->
            val representativeIndex = indices[cluster.first()]
            val suppressedIndices = cluster.drop(1).map(indices::get)
            suppressed.addAll(suppressedIndices)
            groups += CatalogPresentationGroup(
                representative = items[representativeIndex],
                suppressed = suppressedIndices.map(items::get),
            )
        }
    }
    return CatalogPresentationProjection(
        items = items.filterIndexed { index, _ -> index !in suppressed },
        groups = groups,
    )
}

/**
 * Keep the original all-compatible, directly anchored rule. A bibliographically distinct outsider
 * may not veto an independently corroborated subgroup, but an unresolved (merely sparse) outsider
 * or a competing corroborated association still makes that subgroup ambiguous.
 */
private fun corroboratedSearchDuplicateClusters(
    candidates: List<CatalogItem>,
    allowPublishedIdentity: Boolean = false,
    detailed: Set<Int> = emptySet(),
): List<List<Int>> {
    fun serialPeers(left: Int, right: Int): Boolean = left in detailed && right in detailed &&
        corroboratesSerialPresentation(candidates[left], candidates[right])

    fun corroborates(left: Int, right: Int): Boolean =
        corroboratesSearchDuplicate(candidates[left], candidates[right], allowPublishedIdentity) ||
            serialPeers(left, right)

    fun compatible(indices: List<Int>): Boolean = indices.all { left ->
        indices.all { right ->
            left == right || !contradictsSearchDuplicate(candidates[left], candidates[right]) ||
                serialPeers(left, right)
        }
    }
    fun anchored(indices: List<Int>): Boolean = indices.any { anchor ->
        indices.all { peer -> anchor == peer || corroborates(anchor, peer) }
    }
    val all = candidates.indices.toList()
    if (all.size < 2) return emptyList()
    if (compatible(all)) return if (anchored(all)) listOf(all) else emptyList()

    val possible = all.map { anchor ->
        all.filter { peer -> anchor == peer || corroborates(anchor, peer) }
    }.distinct().filter { cluster ->
        cluster.size > 1 && compatible(cluster) && all.filterNot(cluster::contains).all { outsider ->
            cluster.any { member -> distinctSearchEditionEvidence(candidates[member], candidates[outsider]) } &&
                cluster.none { member -> corroborates(member, outsider) }
        }
    }
    // Multiple overlapping clusters are not a deterministic identity decision.
    return possible.filter { cluster ->
        possible.none { other -> other != cluster && other.any(cluster::contains) }
    }
}

private fun distinctSearchEditionEvidence(left: CatalogItem, right: CatalogItem): Boolean =
    conflictsCatalogOrigin(left, right) || conflictsVerifiedPublicationDate(left, right) ||
        hasDistinctPrimaryEdition(left, right) ||
        (!sharesPublishedSearchIdentity(left, right) && hasConflictingSearchExtent(left, right))

private fun CatalogItem.searchYear(): Int? =
    startDate?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 }

private fun sharesSearchName(left: CatalogItem, right: CatalogItem): Boolean =
    left.searchNameKeys().intersect(right.searchNameKeys()).isNotEmpty()

// Compact equality recognizes punctuation/spacing differences, not fuzzy
// titles. Keep edition markers authoritative even when an alias is shared.
internal fun hasDistinctPrimaryEdition(
    left: CatalogItem,
    right: CatalogItem,
    leftNames: Set<String> = left.searchNameKeys(),
    rightNames: Set<String> = right.searchNameKeys(),
): Boolean {
    val leftPrimary = searchTitleKey(left.title).split(' ')
    val rightPrimary = searchTitleKey(right.title).split(' ')
    if (hasDistinctiveSearchSuffix(leftPrimary, rightPrimary) ||
        hasDistinctiveSearchSuffix(rightPrimary, leftPrimary)
    ) {
        return true
    }
    // Some catalogs publish the main title even on an extras record. Require an
    // explicit edition alias and independent extent disagreement before separating
    // these otherwise identical primary titles.
    if (leftPrimary == rightPrimary) {
        fun hasDistinctEditionAlias(names: Set<String>): Boolean = names.any { name ->
            val tokens = name.split(' ')
            tokens.size > leftPrimary.size && tokens.take(leftPrimary.size) == leftPrimary &&
                tokens.drop(leftPrimary.size).any { it in DISTINCTIVE_SEARCH_SUFFIX_MARKERS }
        }
        val differentExtent = listOf(
            left.chapterCount to right.chapterCount,
            left.volumeCount to right.volumeCount,
        ).any { (a, b) -> a != null && b != null && a > 0 && b > 0 && a != b }
        if (differentExtent && hasDistinctEditionAlias(leftNames) != hasDistinctEditionAlias(rightNames)) return true
    }
    return leftPrimary != rightPrimary && leftNames.intersect(rightNames).any { shared ->
        val base = shared.split(' ')
        hasDistinctiveSearchSuffix(base, leftPrimary) || hasDistinctiveSearchSuffix(base, rightPrimary)
    }
}

internal fun sharesCorroboratableSearchName(left: CatalogItem, right: CatalogItem): Boolean {
    val leftNames = left.searchNameKeys()
    val rightNames = right.searchNameKeys()
    if (hasDistinctPrimaryEdition(left, right, leftNames, rightNames)) return false
    return leftNames.any { name ->
        val compact = compactSearchTitleKey(name)
        compact.isNotEmpty() && rightNames.any { compactSearchTitleKey(it) == compact }
    }
}

private val SEARCH_TITLE_STOP_WORDS = setOf(
    "a", "an", "and", "as", "at", "by", "da", "das", "de", "del", "der", "des", "di", "do", "dos",
    "du", "el", "en", "for", "from", "in", "la", "las", "le", "les", "los", "my", "no", "of", "on",
    "or", "our", "the", "to", "un", "una", "une", "wa", "with", "your",
)

private val EXTRA_EDITION_MARKERS = setOf("bonus", "extra", "extras", "omake", "omakes")

/**
 * Select a principal work only when every alternative is an explicitly named
 * supplement of the requested work, not merely shorter or less popular.
 * Inputs must already be independently reconciled, clean identities.
 * Corroborated display grouping can identify duplicate native presentations,
 * but must never transfer their IDs to the selected work.
 */
fun selectExplicitPrincipalEdition(query: String, candidates: List<CatalogItem>): CatalogItem? {
    val base = searchTitleKey(query)
    if (base.isBlank() || base.split(' ').last() in EXTRA_EDITION_MARKERS) return null
    if (candidates.size < 2 || candidates.any(CatalogItem::hasIdentityConflict)) return null
    if (candidates.any { it.format == CatalogItemFormat.UNKNOWN }) return null
    if (candidates.indices.any { index ->
            candidates.drop(index + 1).any {
                it.identityKeys().intersect(candidates[index].identityKeys()).isNotEmpty()
            }
        }
    ) {
        return null
    }

    fun isSupplement(item: CatalogItem): Boolean =
        item.searchNameKeys().any { name -> EXTRA_EDITION_MARKERS.any { name == "$base $it" } }

    val projection = collapseCorroboratedSearchDuplicatesWithGroups(candidates)
    // No projection is allowed to hide a supplement inside a principal group.
    if (projection.groups.any { group ->
            group.suppressed.any { isSupplement(it) != isSupplement(group.representative) }
        }
    ) {
        return null
    }
    val representative = projection.items.filterNot(::isSupplement).singleOrNull() ?: return null
    val mainGroup = listOf(representative) + projection.groups.singleOrNull {
        it.representative == representative
    }?.suppressed.orEmpty()
    val supplements = candidates.filter(::isSupplement)
    if (supplements.isEmpty()) return null
    // Select a native representative with its own sufficient evidence, not a
    // provider-specific preference or facts borrowed from a visual peer.
    return mainGroup.sortedWith(compareBy(CatalogItem::provider, CatalogItem::providerId)).firstOrNull { main ->
        base in main.searchNameKeys() && sharesSameRoleCreator(main, supplements.first()) &&
            supplements.all { extra ->
                val extents = listOf(main.chapterCount to extra.chapterCount, main.volumeCount to extra.volumeCount)
                    .mapNotNull { (original, supplement) ->
                        if (original != null && supplement != null && original > 0 && supplement > 0) {
                            original.compareTo(supplement)
                        } else {
                            null
                        }
                    }
                extra.format == main.format && !conflictsCatalogOrigin(main, extra) &&
                    !contradictsCreatorRoles(main, extra) &&
                    sharesSameRoleCreator(main, extra) && hasDistinctPrimaryEdition(main, extra) &&
                    extents.any { it > 0 } && extents.none { it < 0 }
            }
    }
}

private val DISTINCTIVE_SEARCH_SUFFIX_MARKERS = setOf(
    "0", "1", "2", "3", "4", "5", "another", "arc", "before", "black", "blue", "chapter", "code",
    "bonus", "diary", "episode", "extra", "extras", "film", "gaiden", "gold", "ii", "iii", "iv", "movie",
    "novel", "omake", "omakes", "part",
    "re", "red", "season", "side", "smash", "special", "spin", "spinoff", "story", "super",
    "v", "vigilantes", "volume", "white", "after", "z", "gt", "kai", "shippuden", "brotherhood",
    "next", "generation", "zero", "final", "reboot", "remake",
)

private fun searchSimilarityTokens(name: String): Set<String> =
    name.split(' ').filter { it.length >= 3 && it !in SEARCH_TITLE_STOP_WORDS }.toSet()

private fun hasDistinctiveSearchSuffix(shorter: List<String>, longer: List<String>): Boolean {
    if (longer.size <= shorter.size || longer.take(shorter.size) != shorter) return false
    return longer.drop(shorter.size).any { token ->
        token in DISTINCTIVE_SEARCH_SUFFIX_MARKERS ||
            (token.isNotEmpty() && token.all(Char::isDigit))
    }
}

private fun searchTitleEditDistance(left: String, right: String): Int {
    if (left == right) return 0
    if (left.isEmpty()) return right.length
    if (right.isEmpty()) return left.length
    var previous = IntArray(right.length + 1) { it }
    for (leftIndex in 1..left.length) {
        val current = IntArray(right.length + 1)
        current[0] = leftIndex
        for (rightIndex in 1..right.length) {
            val substitutionCost = if (left[leftIndex - 1] == right[rightIndex - 1]) 0 else 1
            current[rightIndex] = minOf(
                current[rightIndex - 1] + 1,
                previous[rightIndex] + 1,
                previous[rightIndex - 1] + substitutionCost,
            )
        }
        previous = current
    }
    return previous[right.length]
}

/**
 * Accept spelling/wording variations only when they are genuinely close. A title extended by a
 * sequel, side-story, episode, volume or adaptation marker is deliberately not treated as an alias.
 */
private fun areSimilarSearchNames(left: String, right: String): Boolean {
    if (left == right) return true
    val leftTokens = left.split(' ').filter(String::isNotBlank)
    val rightTokens = right.split(' ').filter(String::isNotBlank)
    if (hasDistinctiveSearchSuffix(leftTokens, rightTokens) || hasDistinctiveSearchSuffix(rightTokens, leftTokens)) {
        return false
    }
    val leftCompact = compactSearchTitleKey(left)
    val rightCompact = compactSearchTitleKey(right)
    val longestLength = maxOf(leftCompact.length, rightCompact.length)
    if (longestLength == 0) return false
    val similarity = 1.0 - searchTitleEditDistance(leftCompact, rightCompact).toDouble() / longestLength
    if (similarity >= 0.85) return true
    val leftSignificant = searchSimilarityTokens(left)
    val rightSignificant = searchSimilarityTokens(right)
    val shared = leftSignificant.intersect(rightSignificant)
    val shorterTokenCount = minOf(leftSignificant.size, rightSignificant.size)
    val tokenCoverage = if (shorterTokenCount == 0) 0.0 else shared.size.toDouble() / shorterTokenCount
    return shared.size >= 2 && tokenCoverage >= 0.65 && similarity >= 0.60
}

/**
 * Exact aliases and close title variants form a candidate graph, not an identity decision.
 * Token buckets avoid comparing every catalog row with every other row; final suppression still
 * requires compatible work evidence and a pairwise-compatible cluster.
 */
internal fun searchDuplicateCandidateGroups(items: List<CatalogItem>): List<List<Int>> {
    val parents = IntArray(items.size) { it }
    fun root(index: Int): Int {
        var current = index
        while (parents[current] != current) {
            parents[current] = parents[parents[current]]
            current = parents[current]
        }
        return current
    }
    fun join(left: Int, right: Int) {
        val a = root(left)
        val b = root(right)
        if (a != b) parents[maxOf(a, b)] = minOf(a, b)
    }

    val years = items.map { it.searchYear() }
    val names = items.map { it.searchNameKeys() }
    val exactBuckets = mutableMapOf<Pair<CatalogItemFormat, String>, MutableList<Int>>()
    val compactBuckets = mutableMapOf<Pair<CatalogItemFormat, String>, MutableList<Int>>()
    val tokenBuckets = mutableMapOf<Pair<CatalogItemFormat, String>, MutableList<Int>>()
    items.forEachIndexed { index, item ->
        if (item.format == CatalogItemFormat.UNKNOWN) return@forEachIndexed
        val candidatePeers = mutableSetOf<Int>()
        names[index].forEach { name ->
            exactBuckets[item.format to name]?.let(candidatePeers::addAll)
            compactBuckets[item.format to compactSearchTitleKey(name)]?.let(candidatePeers::addAll)
            searchSimilarityTokens(name).forEach { token ->
                tokenBuckets[item.format to token]?.let(candidatePeers::addAll)
            }
        }
        candidatePeers.forEach { peer ->
            val year = years[index]
            val peerYear = years[peer]
            val yearCompatible = year == null || peerYear == null || year == peerYear
            val similarName = names[index].any { leftName ->
                names[peer].any { rightName -> areSimilarSearchNames(leftName, rightName) }
            }
            if (yearCompatible && similarName) join(index, peer)
        }
        names[index].forEach { name ->
            exactBuckets.getOrPut(item.format to name) { mutableListOf() } += index
            compactBuckets.getOrPut(item.format to compactSearchTitleKey(name)) { mutableListOf() } += index
            searchSimilarityTokens(name).forEach { token ->
                tokenBuckets.getOrPut(item.format to token) { mutableListOf() } += index
            }
        }
    }
    return items.indices.groupBy(::root).values.filter { indices ->
        indices.map { items[it].provider }.distinct().size > 1
    }
}

private fun searchCreatorKey(value: String): String =
    searchTitleKey(value).split(' ').filter(String::isNotBlank).sorted().joinToString(" ")

/**
 * Compare complete romanized credits across spacing and surname order variants.
 * No phonetic matching, partial name, initials, or invented transliteration.
 * Compact keys are comparison-only and never alter the displayed credits.
 */
internal fun creatorComparisonKeys(value: String): Set<String> = buildSet {
    val normalized = searchTitleKey(value)
    val exact = searchCreatorKey(value)
    if (exact.isNotBlank()) add(exact)
    // A catalog may explicitly publish a Latin credit followed by its
    // CJK-script spelling in parentheses (e.g. Sam (삼)). Compare the full
    // published Latin credit, not an inferred transliteration or role suffix.
    val bilingual = Regex("^([^()]+)\\s*\\(([^()]+)\\)$")
        .matchEntire(Normalizer.normalize(value.trim(), Normalizer.Form.NFKC))
    if (bilingual != null) {
        val latinCredit = bilingual.groupValues[1].trim()
        val nativeCredit = bilingual.groupValues[2].trim()
        val latinLetters = latinCredit.filter(Char::isLetter)
        val nativeLetters = nativeCredit.filter(Char::isLetter)
        val nativeScripts = setOf(
            Character.UnicodeScript.HANGUL,
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
        )
        if (latinLetters.length >= 2 && latinCredit.all { it.isLetter() || it.isWhitespace() } &&
            latinLetters.all { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } &&
            nativeLetters.isNotEmpty() && nativeCredit.all { it.isLetter() || it.isWhitespace() } &&
            nativeLetters.all { Character.UnicodeScript.of(it.code) in nativeScripts }
        ) {
            add(searchCreatorKey(latinCredit))
        }
    }
    val latin = Normalizer.normalize(normalized, Normalizer.Form.NFD).replace(LATIN_TITLE_MARKS, "")
    val words = latin.split(' ').filter(String::isNotBlank)
    if (words.size !in 1..4 || words.any { word -> word.length < 2 || word.any { it !in 'a'..'z' } }) {
        return@buildSet
    }
    if (words.sumOf(String::length) < 6) return@buildSet
    words.indices.forEach { offset ->
        val rotated = words.drop(offset) + words.take(offset)
        add("compact:" + rotated.joinToString(""))
    }
}

/**
 * Exact, role-local creator equivalence shared by catalog reconciliation and
 * same-record detail enrichment. Requires a one-to-one match of complete
 * credited names; no fuzzy, phonetic, partial-name or initials matching.
 */
fun areEquivalentCatalogCreatorSets(left: List<String>, right: List<String>): Boolean {
    if (left.isEmpty() || right.isEmpty() || left.size != right.size) return false
    val leftKeys = left.map(::creatorComparisonKeys)
    val rightKeys = right.map(::creatorComparisonKeys)
    if (leftKeys.any { it.isEmpty() } || rightKeys.any { it.isEmpty() }) return false
    val matches = leftKeys.map { keys ->
        rightKeys.indices.filter { index -> keys.intersect(rightKeys[index]).isNotEmpty() }
    }
    return matches.all { it.size == 1 } && matches.map { it.single() }.distinct().size == rightKeys.size
}

data class SearchCreatorAliasGroup(
    val role: CreatorCreditRole,
    val names: Set<String>,
)

private fun CatalogItem.searchCreatorKeys(role: CreatorCreditRole): Set<String> =
    (if (role == CreatorCreditRole.AUTHOR) authors else artists).flatMap(::creatorComparisonKeys).toSet()

private fun sharesSameRoleCreator(left: CatalogItem, right: CatalogItem): Boolean =
    left.searchCreatorKeys(CreatorCreditRole.AUTHOR)
        .intersect(right.searchCreatorKeys(CreatorCreditRole.AUTHOR)).isNotEmpty() ||
        left.searchCreatorKeys(CreatorCreditRole.ARTIST)
            .intersect(right.searchCreatorKeys(CreatorCreditRole.ARTIST)).isNotEmpty()

/**
 * Contradictory credits are role-specific. An author's name cannot corroborate
 * an artist field, and a mismatch in a role populated by both catalogs remains
 * a conflict even if the same person appears under the opposite role.
 */
internal fun contradictsCreatorRoles(left: CatalogItem, right: CatalogItem): Boolean {
    val leftAuthors = left.searchCreatorKeys(CreatorCreditRole.AUTHOR)
    val rightAuthors = right.searchCreatorKeys(CreatorCreditRole.AUTHOR)
    val leftArtists = left.searchCreatorKeys(CreatorCreditRole.ARTIST)
    val rightArtists = right.searchCreatorKeys(CreatorCreditRole.ARTIST)
    return (leftAuthors.isNotEmpty() && rightAuthors.isNotEmpty() && leftAuthors.intersect(rightAuthors).isEmpty()) ||
        (leftArtists.isNotEmpty() && rightArtists.isNotEmpty() && leftArtists.intersect(rightArtists).isEmpty())
}

private fun hasSharedRoleCreatorEvidence(left: CatalogItem, right: CatalogItem): Boolean =
    (
        left.searchCreatorKeys(CreatorCreditRole.AUTHOR).isNotEmpty() &&
            right.searchCreatorKeys(CreatorCreditRole.AUTHOR).isNotEmpty()
        ) ||
        (
            left.searchCreatorKeys(CreatorCreditRole.ARTIST).isNotEmpty() &&
                right.searchCreatorKeys(CreatorCreditRole.ARTIST).isNotEmpty()
            )

/**
 * Work-local, role-local aliases corroborate an already published crosswalk.
 * Never donate aliases from another work or persist them as displayed credits.
 */
private fun creatorConflictWithVerifiedAliases(
    left: CatalogItem,
    right: CatalogItem,
    aliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>>,
): Boolean {
    if (aliases.isEmpty()) return contradictsCreatorRoles(left, right)
    fun names(item: CatalogItem, role: CreatorCreditRole): Set<String> {
        val original = item.searchCreatorKeys(role)
        if (original.isEmpty()) return original
        val own = aliases[item.provider to item.providerId].orEmpty()
            .filter { it.role == role && it.names.size in 1..33 }
            .map { group -> group.names.flatMap(::creatorComparisonKeys).toSet() }
            .filter { it.intersect(original).isNotEmpty() }
        return original + own.flatten()
    }
    return CreatorCreditRole.entries.any { role ->
        val a = names(left, role)
        val b = names(right, role)
        a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isEmpty()
    }
}

/** Use only aliases fetched for the exact native records in the current search operation. */
internal fun contradictsCreatorRolesWithVerifiedAliases(
    left: CatalogItem,
    right: CatalogItem,
    aliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>>,
): Boolean = creatorConflictWithVerifiedAliases(left, right, aliases)

private fun sharesPublishedSearchIdentity(left: CatalogItem, right: CatalogItem): Boolean {
    if (left.externalIds[left.provider]?.let { it != left.providerId } == true ||
        right.externalIds[right.provider]?.let { it != right.providerId } == true
    ) {
        return false
    }
    return left.identityKeys().intersect(right.identityKeys()).isNotEmpty()
}

private fun hasConflictingSearchExtent(left: CatalogItem, right: CatalogItem): Boolean {
    val leftChapters = left.chapterCount?.takeIf { it > 0 }
    val rightChapters = right.chapterCount?.takeIf { it > 0 }
    val leftVolumes = left.volumeCount?.takeIf { it > 0 }
    val rightVolumes = right.volumeCount?.takeIf { it > 0 }
    return (leftChapters != null && rightChapters != null && leftChapters != rightChapters) ||
        (leftVolumes != null && rightVolumes != null && leftVolumes != rightVolumes)
}

/** Verify that a mapping originates from this record, not a merged component. */
private fun hasNativePublishedMapping(source: CatalogItem, target: CatalogItem): Boolean {
    if (source.externalIds[target.provider] != target.providerId) return false
    val merged = source.titles.keys.any { it.startsWith("source:") }
    if (!merged) return true
    // A merged projection contains the entire component's external IDs.
    // Only the native, recorded edge may corroborate a new disagreement.
    return source.identityEvidence.any { evidence ->
        evidence.sourceProvider == source.provider && evidence.sourceWorkId == source.providerId &&
            evidence.targetProvider == target.provider && evidence.targetWorkId == target.providerId
    }
}

/**
 * Chapter totals are coverage observations, not work identifiers. A published
 * mapping with independent bibliographic corroboration can survive any
 * chapter-count discrepancy without granting chapter equivalence or overriding
 * contradictory volume/edition evidence.
 */
private fun hasCorroboratedChapterCountDisagreement(
    left: CatalogItem,
    right: CatalogItem,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean,
    allowAdjacentStartDate: Boolean = false,
    allowSharedMalProxy: Boolean = false,
): Boolean {
    if (left.provider == right.provider) return false
    val leftIds = left.safeExternalIdsOrNull() ?: return false
    val rightIds = right.safeExternalIdsOrNull() ?: return false
    val directMapping = hasNativePublishedMapping(left, right) || hasNativePublishedMapping(right, left)
    val sharedMalProxy = allowSharedMalProxy &&
        setOf(left.provider, right.provider) == setOf("anilist", "shikimori") &&
        left.titles.keys.none { it.startsWith("source:") } &&
        right.titles.keys.none { it.startsWith("source:") } &&
        left.externalIds["mal"]?.takeIf(String::isNotBlank)?.let { it == right.externalIds["mal"] } == true
    if (!directMapping && !sharedMalProxy) return false
    val leftClaims = leftIds + (left.provider to left.providerId)
    val rightClaims = rightIds + (right.provider to right.providerId)
    if (leftClaims.any { (provider, id) -> rightClaims[provider]?.let { it != id } == true }) return false
    if (left.format == CatalogItemFormat.UNKNOWN || left.format != right.format ||
        conflictsCatalogOrigin(left, right) || !sharesCorroboratableSearchName(left, right)
    ) {
        return false
    }
    val start = runCatching { LocalDate.parse(left.startDate.orEmpty()) }.getOrNull() ?: return false
    val otherStart = runCatching { LocalDate.parse(right.startDate.orEmpty()) }.getOrNull() ?: return false
    if (start != otherStart && (
            !allowAdjacentStartDate || start.year != otherStart.year ||
                kotlin.math.abs(ChronoUnit.DAYS.between(start, otherStart)) != 1L
            )
    ) {
        return false
    }
    val endDates = listOfNotNull(left.endDate, right.endDate).filter(String::isNotBlank)
    if (endDates.distinct().size > 1 || endDates.any { raw ->
            val date = runCatching { LocalDate.parse(raw) }.getOrNull()
            date == null || date.isBefore(maxOf(start, otherStart))
        }
    ) {
        return false
    }
    val leftVolumes = left.volumeCount?.takeIf { it > 0 }
    val rightVolumes = right.volumeCount?.takeIf { it > 0 }
    if (leftVolumes != null && rightVolumes != null && leftVolumes != rightVolumes) return false
    if (!hasSharedRoleCreatorEvidence(left, right) || creatorConflict(left, right)) return false
    val leftCount = left.chapterCount?.takeIf { it > 0 } ?: return false
    val rightCount = right.chapterCount?.takeIf { it > 0 } ?: return false
    return leftCount != rightCount
}

private fun contradictsSearchDuplicate(
    left: CatalogItem,
    right: CatalogItem,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean = ::contradictsCreatorRoles,
): Boolean {
    if (left.hasIdentityConflict || right.hasIdentityConflict) return true
    if (left.provider == right.provider || left.format != right.format) return true
    if (conflictsCatalogOrigin(left, right)) return true
    if (hasDistinctPrimaryEdition(left, right)) return true
    if (conflictsVerifiedPublicationDate(left, right, creatorConflict)) return true
    val leftIds = left.externalIds + (left.provider to left.providerId)
    val rightIds = right.externalIds + (right.provider to right.providerId)
    if (leftIds.any { (provider, id) -> rightIds[provider]?.let { it != id } == true }) return true

    // Without a shared published identity, incompatible extents are evidence
    // against a title/creator-only duplicate claim (e.g. parallel adaptations).
    if (!sharesPublishedSearchIdentity(left, right) && hasConflictingSearchExtent(left, right)) return true
    if (creatorConflict(left, right)) return true
    return false
}

internal fun conflictsSearchPublicationDate(left: CatalogItem, right: CatalogItem): Boolean {
    val leftYear = left.searchYear()
    val rightYear = right.searchYear()
    if (leftYear != null && rightYear != null && leftYear != rightYear) return true
    val leftDate = left.startDate?.takeIf { SEARCH_MONTH_OR_DATE.matches(it) }
    val rightDate = right.startDate?.takeIf { SEARCH_MONTH_OR_DATE.matches(it) }
    return leftDate != null && rightDate != null &&
        !leftDate.startsWith(rightDate) && !rightDate.startsWith(leftDate)
}

private fun compatiblePublicationIdentity(left: CatalogItem, right: CatalogItem): Boolean {
    val leftIds = (left.safeExternalIdsOrNull() ?: return false) + (left.provider to left.providerId)
    val rightIds = (right.safeExternalIdsOrNull() ?: return false) + (right.provider to right.providerId)
    return !conflictsCatalogOrigin(left, right) &&
        leftIds.none { (provider, id) -> rightIds[provider]?.let { it != id } == true }
}

/**
 * Kitsu, Hikka and AniList can publish calendar dates one day apart from MAL.
 * This is not a date rewrite or a generic proximity match. The exception is
 * source-specific and requires an explicit shared published identity, exact title
 * evidence, matching format, same publication year and no conflicting
 * creator/edition data. Kitsu requires positive matching chapter counts unless
 * the direct native mapping has independently corroborated creator evidence.
 * AniList versus MAL/Shikimori requires its explicit MAL mapping and a shared
 * same-role creator. The Smoke6 Witch and Beast / Business Proposal rows expose
 * this exact discrepancy; missing extent is not a contradiction.
 */
internal fun conflictsVerifiedPublicationDate(
    left: CatalogItem,
    right: CatalogItem,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean = ::contradictsCreatorRoles,
): Boolean {
    if (!conflictsSearchPublicationDate(left, right)) return false
    if (left.provider == right.provider || !compatiblePublicationIdentity(left, right)) return true
    val source = when {
        left.provider == "hikka" -> left
        right.provider == "hikka" -> right
        left.provider == "kitsu" -> left
        right.provider == "kitsu" -> right
        left.provider == "anilist" -> left
        right.provider == "anilist" -> right
        else -> return true
    }
    val peer = if (source === left) right else left
    if (!sharesPublishedSearchIdentity(source, peer) ||
        source.format == CatalogItemFormat.UNKNOWN || source.format != peer.format
    ) {
        return true
    }
    val sourceIds = source.externalIds + (source.provider to source.providerId)
    val peerIds = peer.externalIds + (peer.provider to peer.providerId)
    if (source.externalIds[source.provider]?.let { it != source.providerId } == true ||
        peer.externalIds[peer.provider]?.let { it != peer.providerId } == true ||
        sourceIds.any { (provider, id) -> peerIds[provider]?.let { it != id } == true }
    ) {
        return true
    }
    val includesHikka = source.provider == "hikka" || peer.provider == "hikka"
    val anilistMalPair = source.provider == "anilist"
    if (anilistMalPair) {
        val publishedMalId = source.externalIds["mal"]?.takeIf(String::isNotBlank) ?: return true
        if (peer.provider !in setOf("mal", "shikimori") ||
            peerIds["mal"] != publishedMalId ||
            creatorConflict(source, peer) ||
            !hasSharedRoleCreatorEvidence(source, peer)
        ) {
            return true
        }
    }
    val namespaces = if (includesHikka || anilistMalPair) setOf("mal") else setOf("mal", "anilist", "mangaupdates")
    if (namespaces.none { namespace ->
            sourceIds[namespace]?.takeIf(String::isNotBlank)?.let { it == peerIds[namespace] } == true
        }
    ) {
        return true
    }
    if (!sharesCorroboratableSearchName(source, peer)) return true
    if (creatorConflict(source, peer)) return true
    val conflictingChapters = source.chapterCount?.let { count ->
        count > 0 && peer.chapterCount?.let { it > 0 && it != count } == true
    } == true
    val conflictingVolumes = source.volumeCount?.let { count ->
        count > 0 && peer.volumeCount?.let { it > 0 && it != count } == true
    } == true
    val sameChapters = source.chapterCount?.let { it > 0 && it == peer.chapterCount } == true
    val includesKitsu = source.provider == "kitsu" || peer.provider == "kitsu"
    if (conflictingVolumes) return true
    val corroboratedCoverageDifference = conflictingChapters && hasCorroboratedChapterCountDisagreement(
        source,
        peer,
        creatorConflict,
        allowAdjacentStartDate = true,
        allowSharedMalProxy = anilistMalPair,
    )
    // A direct Kitsu -> native peer crosswalk with a shared creator remains
    // valid when one catalog simply omits its extent. This is not a license
    // to ignore contradictory positive counts or indirect third-party claims.
    val corroboratedDirectKitsu = source.provider == "kitsu" &&
        peer.provider in setOf("mal", "anilist") &&
        hasNativePublishedMapping(source, peer) &&
        !conflictingChapters && !hasDistinctPrimaryEdition(source, peer) &&
        hasSharedRoleCreatorEvidence(source, peer)
    if ((conflictingChapters || (includesKitsu && !sameChapters)) &&
        !corroboratedCoverageDifference && !corroboratedDirectKitsu
    ) {
        return true
    }
    val sourceDate = runCatching { LocalDate.parse(source.startDate.orEmpty()) }.getOrNull() ?: return true
    val peerDate = runCatching { LocalDate.parse(peer.startDate.orEmpty()) }.getOrNull() ?: return true
    // Do not treat a different publication year as a confirmed adjacent-date variant.
    return sourceDate.year != peerDate.year || kotlin.math.abs(ChronoUnit.DAYS.between(sourceDate, peerDate)) != 1L
}

/**
 * A native AniList work can resolve a creator-name conflict between two other
 * providers only when both publish that exact AniList ID and both independently
 * corroborate the same role-specific creator through the work-local alias set.
 * This never transfers IDs or aliases between works.
 */
internal fun creatorConflictInVerifiedIdentityGroup(
    left: CatalogItem,
    right: CatalogItem,
    group: List<CatalogItem>,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean,
): Boolean {
    if (!creatorConflict(left, right)) return false
    if (left.provider == right.provider || !compatiblePublicationIdentity(left, right)) return true
    val sharedPublishedKeys = left.identityKeys().intersect(right.identityKeys())
    if (sharedPublishedKeys.isEmpty()) return true
    val bridge =
        group.filter { it.provider == "anilist" && it.identityKeys().intersect(sharedPublishedKeys).isNotEmpty() }
            .distinct()
            .singleOrNull() ?: return true
    if (bridge.hasIdentityConflict || bridge.identityConflict ||
        bridge.format == CatalogItemFormat.UNKNOWN ||
        bridge.format != left.format || bridge.format != right.format ||
        !compatiblePublicationIdentity(left, bridge) ||
        !compatiblePublicationIdentity(right, bridge) ||
        !sharesCorroboratableSearchName(left, bridge) ||
        !sharesCorroboratableSearchName(right, bridge) ||
        conflictsCatalogOrigin(left, bridge) ||
        conflictsCatalogOrigin(right, bridge) ||
        hasDistinctPrimaryEdition(left, bridge) ||
        hasDistinctPrimaryEdition(right, bridge) ||
        creatorConflict(left, bridge) ||
        creatorConflict(right, bridge) ||
        !hasSharedRoleCreatorEvidence(left, bridge) ||
        !hasSharedRoleCreatorEvidence(right, bridge)
    ) {
        return true
    }
    // Pairwise overlap with a multi-creator bridge is insufficient. The
    // two catalogs must corroborate the SAME native credit in each
    // conflicting role, not two different people on the same work.
    return CreatorCreditRole.entries.any { role ->
        fun CatalogItem.onlyRole(names: List<String>) = copy(
            authors = if (role == CreatorCreditRole.AUTHOR) names else emptyList(),
            artists = if (role == CreatorCreditRole.ARTIST) names else emptyList(),
        )
        fun CatalogItem.roleNames() = if (role == CreatorCreditRole.AUTHOR) authors else artists
        val leftRole = left.onlyRole(left.roleNames())
        val rightRole = right.onlyRole(right.roleNames())
        if (!creatorConflict(leftRole, rightRole)) {
            false
        } else {
            bridge.roleNames().filter(String::isNotBlank).none { name ->
                val singleCredit = bridge.onlyRole(listOf(name))
                !creatorConflict(leftRole, singleCredit) && !creatorConflict(rightRole, singleCredit)
            }
        }
    }
}

/**
 * Pairwise comparison is deliberately strict before identity grouping. Inside
 * a conflict-free exact-ID component only, a native AniList record can attest
 * the Kitsu -> AniList -> MAL chain observed for The Crown Princess Scandal.
 * No synthetic IDs are added. Every edge, exact title, date, role and positive
 * chapter extent must be compatible; no unrelated claimant can serve as a bridge.
 */
internal fun conflictsVerifiedPublicationDateInIdentityGroup(
    left: CatalogItem,
    right: CatalogItem,
    group: List<CatalogItem>,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean = ::contradictsCreatorRoles,
): Boolean {
    if (!conflictsVerifiedPublicationDate(left, right, creatorConflict)) return false
    val kitsu = when {
        left.provider == "kitsu" -> left
        right.provider == "kitsu" -> right
        else -> return true
    }
    val peer = if (kitsu === left) right else left
    if (peer.provider !in setOf("mal", "shikimori", "hikka") ||
        !compatiblePublicationIdentity(kitsu, peer) ||
        kitsu.format == CatalogItemFormat.UNKNOWN || kitsu.format != peer.format ||
        !sharesCorroboratableSearchName(kitsu, peer) ||
        creatorConflictInVerifiedIdentityGroup(kitsu, peer, group, creatorConflict) ||
        conflictsCatalogOrigin(kitsu, peer) ||
        hasDistinctPrimaryEdition(kitsu, peer)
    ) {
        return true
    }
    val malId = if (peer.provider == "mal") peer.providerId else peer.externalIds["mal"] ?: return true
    if (kitsu.externalIds["mal"]?.let { it != malId } == true) return true
    val malAnchor = group.singleOrNull { it.provider == "mal" && it.providerId == malId } ?: return true
    // Kitsu can publish only the AniList edge while the native AniList row
    // carries the MAL edge. Validate that exact two-hop chain; requiring a
    // direct Kitsu -> MAL crosswalk here would reject the verified bridge.
    val aniListId = kitsu.externalIds["anilist"]?.takeIf(String::isNotBlank) ?: return true
    val bridge = group.singleOrNull { it.provider == "anilist" && it.providerId == aniListId } ?: return true
    if (bridge.externalIds["mal"] != malId ||
        kitsu.identityKeys().intersect(bridge.identityKeys()).isEmpty() ||
        bridge.identityKeys().intersect(malAnchor.identityKeys()).isEmpty()
    ) {
        return true
    }
    if (!compatiblePublicationIdentity(malAnchor, kitsu) ||
        !compatiblePublicationIdentity(malAnchor, peer) || malAnchor.format != kitsu.format ||
        !sharesCorroboratableSearchName(malAnchor, kitsu) ||
        conflictsCatalogOrigin(malAnchor, kitsu) || hasDistinctPrimaryEdition(malAnchor, kitsu)
    ) {
        return true
    }
    val count = kitsu.chapterCount?.takeIf { it > 0 } ?: return true
    val malCount = malAnchor.chapterCount?.takeIf { it > 0 } ?: return true
    if (malCount != count || peer.chapterCount?.let { it > 0 && it != count } == true) {
        return true
    }
    val kitsuDate = runCatching { LocalDate.parse(kitsu.startDate.orEmpty()) }.getOrNull() ?: return true
    val malDate = runCatching { LocalDate.parse(malAnchor.startDate.orEmpty()) }.getOrNull() ?: return true
    val peerDate = runCatching { LocalDate.parse(peer.startDate.orEmpty()) }.getOrNull() ?: return true
    if (kitsuDate.year != malDate.year || kotlin.math.abs(ChronoUnit.DAYS.between(kitsuDate, malDate)) != 1L ||
        kitsuDate.year != peerDate.year || kotlin.math.abs(ChronoUnit.DAYS.between(kitsuDate, peerDate)) != 1L
    ) {
        return true
    }
    fun hasCreatorClaims(item: CatalogItem) =
        item.authors.any(String::isNotBlank) || item.artists.any(String::isNotBlank)
    if (!compatiblePublicationIdentity(bridge, kitsu) ||
        !compatiblePublicationIdentity(bridge, malAnchor) ||
        !compatiblePublicationIdentity(bridge, peer) ||
        bridge.format != kitsu.format || bridge.chapterCount != count ||
        !sharesCorroboratableSearchName(kitsu, bridge) ||
        !sharesCorroboratableSearchName(malAnchor, bridge) ||
        !sharesCorroboratableSearchName(peer, bridge) ||
        !hasSharedRoleCreatorEvidence(malAnchor, bridge) ||
        (hasCreatorClaims(kitsu) && !hasSharedRoleCreatorEvidence(kitsu, bridge)) ||
        (hasCreatorClaims(peer) && !hasSharedRoleCreatorEvidence(peer, bridge)) ||
        conflictsCatalogOrigin(kitsu, bridge) || conflictsCatalogOrigin(malAnchor, bridge) ||
        conflictsCatalogOrigin(peer, bridge) || hasDistinctPrimaryEdition(kitsu, bridge) ||
        hasDistinctPrimaryEdition(malAnchor, bridge) || hasDistinctPrimaryEdition(peer, bridge) ||
        creatorConflict(kitsu, bridge) || creatorConflict(malAnchor, bridge) ||
        creatorConflict(peer, bridge)
    ) {
        return true
    }
    val volumes = listOf(kitsu, malAnchor, peer, bridge)
        .mapNotNull { it.volumeCount?.takeIf { n -> n > 0 } }.distinct()
    if (volumes.size > 1) return true
    return conflictsVerifiedPublicationDate(kitsu, bridge, creatorConflict) ||
        conflictsVerifiedPublicationDate(malAnchor, bridge, creatorConflict) ||
        conflictsVerifiedPublicationDate(peer, bridge, creatorConflict)
}

/**
 * Retrieval only: a published alias may describe a work whose primary title is
 * in another language. Keep plausible peers for detail validation even if a
 * prior consolidation quarantined them. This does not establish identity.
 */
fun isPotentialCatalogAliasPeer(anchor: CatalogItem, alias: CatalogItem): Boolean {
    if (anchor.provider == alias.provider || anchor.format != alias.format ||
        anchor.format == CatalogItemFormat.UNKNOWN || !sharesCorroboratableSearchName(anchor, alias)
    ) {
        return false
    }
    val anchorIds = anchor.externalIds + (anchor.provider to anchor.providerId)
    val aliasIds = alias.externalIds + (alias.provider to alias.providerId)
    if (anchorIds.any { (provider, id) -> aliasIds[provider]?.let { it != id } == true }) return false
    if (anchorIds.any { (provider, id) -> aliasIds[provider] == id }) return true
    val anchorYear = anchor.searchYear()
    val aliasYear = alias.searchYear()
    return anchorYear == null || aliasYear == null || anchorYear == aliasYear
}

// Detail projection only. Different chapter numbering never establishes a shared work ID.
private fun corroboratesSerialPresentation(left: CatalogItem, right: CatalogItem): Boolean {
    if (left.hasIdentityConflict || right.hasIdentityConflict || left.identityConflict || right.identityConflict ||
        left.provider == right.provider || left.format == CatalogItemFormat.UNKNOWN || left.format != right.format ||
        left.volumeCount?.takeIf { it > 0 } == null || left.volumeCount != right.volumeCount ||
        !compatiblePublicationIdentity(left, right) || hasDistinctPrimaryEdition(left, right) ||
        searchTitleKey(left.title).isBlank() || searchTitleKey(left.title) != searchTitleKey(right.title) ||
        !areEquivalentCatalogCreatorSets(left.authors, right.authors) ||
        !areEquivalentCatalogCreatorSets(left.artists, right.artists)
    ) {
        return false
    }
    if (!left.endDate.isNullOrBlank() && !right.endDate.isNullOrBlank() && left.endDate != right.endDate) return false
    val a = runCatching { LocalDate.parse(left.startDate.orEmpty()) }.getOrNull() ?: return false
    val b = runCatching { LocalDate.parse(right.startDate.orEmpty()) }.getOrNull() ?: return false
    return a.year == b.year && kotlin.math.abs(ChronoUnit.DAYS.between(a, b)) <= 1L
}

private fun corroboratesSearchDuplicate(
    left: CatalogItem,
    right: CatalogItem,
    allowPublishedIdentity: Boolean = false,
): Boolean {
    if (contradictsSearchDuplicate(left, right) || !sharesCorroboratableSearchName(left, right)) return false
    if (allowPublishedIdentity &&
        left.externalIds[left.provider]?.let { it != left.providerId } != true &&
        right.externalIds[right.provider]?.let { it != right.providerId } != true &&
        left.identityKeys().intersect(right.identityKeys()).isNotEmpty()
    ) {
        return true
    }
    val sharedCreator = sharesSameRoleCreator(left, right)
    val sameCover = !left.coverUrl.isNullOrBlank() && left.coverUrl == right.coverUrl
    val fullDate = left.startDate?.takeIf { FULL_SEARCH_DATE.matches(it) }
    val sameDate = fullDate != null && fullDate == right.startDate
    val sameChapters = left.chapterCount?.let { it > 0 && it == right.chapterCount } == true
    val sameVolumes = left.volumeCount?.let { it > 0 && it == right.volumeCount } == true
    val sameYear = left.searchYear()?.let { it == right.searchYear() } == true
    return (sharedCreator && (sameYear || sameCover || sameChapters || sameVolumes)) ||
        (sameCover && sameYear) || (sameDate && (sameChapters || sameVolumes)) ||
        (sameChapters && sameVolumes && sameYear)
}

private val FULL_SEARCH_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val SEARCH_MONTH_OR_DATE = Regex("[0-9]{4}-(0[1-9]|1[0-2])(-[0-9]{2})?")

/**
 * Revalidate native details against the latest group, including late verified mappings.
 * A contradictory detail blocks presentation-only suppression for the entire group.
 * Detail crosswalks never become canonical identity through this path.
 */
internal fun applySearchDuplicateEvidence(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    collapse: Boolean,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): List<CatalogItem> = applySearchDuplicateEvidenceWithGroups(
    items = items,
    details = details,
    collapse = collapse,
    creatorAliases = creatorAliases,
).items

internal fun applySearchDuplicateEvidenceWithGroups(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    collapse: Boolean,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): CatalogPresentationProjection {
    val projected = items.toMutableList()
    val suppressed = mutableSetOf<Int>()
    val groups = mutableListOf<CatalogPresentationGroup>()
    searchDuplicateCandidateGroups(items).forEach { indices ->
        val candidates = indices.map { items[it] }
        val responses = candidates.map { details[it.provider to it.providerId] }
        val invalid = candidates.indices.any { index ->
            val item = candidates[index]
            val response = responses[index] ?: return@any false
            // Native claims must agree inside the possible work, not with a
            // separately identified edition that happens to share a title.
            // A sparse or ambiguous outsider remains a competing candidate.
            val peers = candidates.filterIndexed { other, _ -> other != index } +
                responses.filterIndexed { other, _ -> other != index }.filterNotNull()
            val comparablePeers = peers.filterNot { peer ->
                distinctSearchEditionEvidence(item, peer) && distinctSearchEditionEvidence(response, peer)
            }
            !acceptsNativeSearchEvidence(item, response, comparablePeers)
        }
        if (invalid) return@forEach
        val attested = candidates.mapIndexed { index, item ->
            val response = responses[index] ?: return@mapIndexed item
            item.withVerifiedNativeBibliography(response)
        }
        indices.forEachIndexed { offset, index -> projected[index] = attested[offset] }
        if (collapse) {
            // Exact native detail mappings are comparison evidence only. Do not copy
            // newly observed IDs onto the representative of a presentation group.
            val comparisonItems = attested.mapIndexed { index, item ->
                val response = responses[index] ?: return@mapIndexed item
                item.copy(externalIds = item.externalIds + response.externalIds)
            }
            val matching = searchCandidatesWithVerifiedCreatorAliases(comparisonItems, creatorAliases)
            corroboratedSearchDuplicateClusters(
                matching,
                allowPublishedIdentity = true,
                detailed = responses.indices.filter { responses[it] != null }.toSet(),
            ).forEach { cluster ->
                val suppressedIndices = cluster.drop(1).map(indices::get)
                suppressed.addAll(suppressedIndices)
                groups += CatalogPresentationGroup(
                    representative = attested[cluster.first()],
                    suppressed = cluster.drop(1).map(attested::get),
                )
            }
        }
    }
    return CatalogPresentationProjection(
        items = projected.filterIndexed { index, _ -> index !in suppressed },
        groups = groups,
    )
}

/**
 * Exact, work-linked aliases are used only for comparison. A shared published alias may
 * bridge different scripts or romanization of a credited person; never add these aliases
 * to displayed author lists or external work identities.
 */
private fun searchCandidatesWithVerifiedCreatorAliases(
    candidates: List<CatalogItem>,
    aliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>>,
): List<CatalogItem> {
    val ownGroups = candidates.map { item ->
        aliases[item.provider to item.providerId].orEmpty().filter { group ->
            val credited = item.searchCreatorKeys(group.role)
            group.names.size in 1..33 && group.names.any { name ->
                creatorComparisonKeys(name).intersect(credited).isNotEmpty()
            }
        }
    }
    val allGroups = ownGroups.flatten()
    return candidates.mapIndexed { index, item ->
        fun expanded(role: CreatorCreditRole, existing: List<String>): List<String> {
            val own = ownGroups[index].filter { it.role == role }.flatMap { it.names }
            val known = (existing + own).flatMap(::creatorComparisonKeys).toSet()
            val bridge = allGroups.filter { group ->
                group.role == role && group.names.any { name ->
                    creatorComparisonKeys(name).any { it in known }
                }
            }.flatMap { it.names }
            return (existing + own + bridge).distinct()
        }
        item.copy(
            authors = expanded(CreatorCreditRole.AUTHOR, item.authors),
            artists = expanded(CreatorCreditRole.ARTIST, item.artists),
        )
    }
}

/**
 * Merge only native creator/date/origin facts for rating matching. Exact source identity,
 * title, format and contradictions are checked by the same gate used for duplicate
 * evidence; provider-published crosswalks remain comparison-only and are not copied.
 */
internal fun mergeVerifiedNativeRatingMetadata(
    item: CatalogItem,
    response: CatalogItem,
): CatalogItem? {
    if (!acceptsNativeSearchEvidence(item, response, emptyList())) return null
    return item.copy(
        authors = item.authors.filter(String::isNotBlank).ifEmpty { response.authors.filter(String::isNotBlank) },
        artists = item.artists.filter(String::isNotBlank).ifEmpty { response.artists.filter(String::isNotBlank) },
        startDate = mostPreciseNativeDate(item.startDate, response.startDate),
        country = item.country?.takeIf(String::isNotBlank) ?: response.country?.takeIf(String::isNotBlank),
    )
}

/** Native facts only; never copy a crosswalk from a detail response on this path. */
internal fun mergeVerifiedNativeBibliographyMetadata(item: CatalogItem, detail: CatalogItem): CatalogItem? =
    if (acceptsNativeSearchEvidence(item, detail, emptyList())) {
        item.withVerifiedNativeBibliography(detail)
    } else {
        null
    }

private fun acceptsNativeSearchEvidence(
    item: CatalogItem,
    response: CatalogItem,
    peers: List<CatalogItem>,
): Boolean {
    if (item.provider != response.provider || item.providerId != response.providerId) return false
    if (item.hasIdentityConflict || item.identityConflict || response.safeExternalIdsOrNull() == null) return false
    if (conflictsCatalogOrigin(item, response)) return false
    if (
        item.format != CatalogItemFormat.UNKNOWN &&
        response.format != CatalogItemFormat.UNKNOWN &&
        response.format != item.format
    ) {
        return false
    }
    if (!sharesCorroboratableSearchName(item, response)) return false
    val originalDate = item.startDate?.takeIf(String::isNotBlank)
    val responseDate = response.startDate?.takeIf(String::isNotBlank)
    if (originalDate != null && responseDate != null &&
        !originalDate.startsWith(responseDate) && !responseDate.startsWith(originalDate)
    ) {
        return false
    }

    val responseIds = response.externalIds + (response.provider to response.providerId)
    if (response.externalIds[response.provider]?.let { it != response.providerId } == true) return false
    if ((listOf(item) + peers).any { peer ->
            val ids = peer.externalIds + (peer.provider to peer.providerId)
            responseIds.any { (provider, id) -> ids[provider]?.let { it != id } == true }
        }
    ) {
        return false
    }

    return !contradictsCreatorRoles(item, response)
}

/**
 * A year-only discrepancy can describe serialization versus publication.
 * Require independent native records, an exact shared name, a shared credited
 * creator and matching cover plus chapter/volume extent. This is display-only;
 * contradictory IDs and full publication dates never receive this exception.
 */
private fun hasCorroboratedPresentationYearDifference(left: CatalogItem, right: CatalogItem): Boolean {
    val leftYear = left.searchYear() ?: return false
    val rightYear = right.searchYear() ?: return false
    if (kotlin.math.abs(leftYear - rightYear) != 1) return false
    if (FULL_SEARCH_DATE.matches(left.startDate.orEmpty()) && FULL_SEARCH_DATE.matches(right.startDate.orEmpty())) {
        return false
    }
    if (left.provider == right.provider || left.hasIdentityConflict || right.hasIdentityConflict ||
        left.format == CatalogItemFormat.UNKNOWN || left.format != right.format
    ) {
        return false
    }
    val leftIds = left.externalIds + (left.provider to left.providerId)
    val rightIds = right.externalIds + (right.provider to right.providerId)
    if (leftIds.any { (provider, id) -> rightIds[provider]?.let { it != id } == true }) return false
    val sameCover = !left.coverUrl.isNullOrBlank() && left.coverUrl == right.coverUrl
    val sameExtent = left.chapterCount?.let { it > 0 && it == right.chapterCount } == true ||
        left.volumeCount?.let { it > 0 && it == right.volumeCount } == true
    if (contradictsCreatorRoles(left, right)) return false
    val conflictingExtent = listOf(
        left.chapterCount to right.chapterCount,
        left.volumeCount to right.volumeCount,
    ).any { (a, b) -> a != null && b != null && a > 0 && b > 0 && a != b }
    return sameCover && sameExtent && !conflictingExtent &&
        sharesSearchName(left, right) && sharesSameRoleCreator(left, right)
}

/**
 * Token-indexed candidate discovery for title-first presentation grouping.
 * It deliberately does not require a provider crosswalk or native-detail corroboration.
 */
private fun titleSimilarityCandidateGroups(
    items: List<CatalogItem>,
    names: List<Set<String>>,
    years: List<Int?>,
): List<List<Int>> {
    if (items.size < 2) return emptyList()

    val parents = IntArray(items.size) { it }
    fun root(index: Int): Int {
        if (parents[index] != index) parents[index] = root(parents[index])
        return parents[index]
    }
    fun join(left: Int, right: Int) {
        val leftRoot = root(left)
        val rightRoot = root(right)
        if (leftRoot != rightRoot) parents[rightRoot] = leftRoot
    }

    val exactBuckets = mutableMapOf<String, MutableList<Int>>()
    val tokenBuckets = mutableMapOf<String, MutableList<Int>>()
    val compactBuckets = mutableMapOf<String, MutableList<Int>>()
    items.forEachIndexed { index, item ->
        val candidatePeers = mutableSetOf<Int>()
        names[index].forEach { name ->
            exactBuckets[name]?.let(candidatePeers::addAll)
            compactBuckets[compactSearchTitleKey(name)]?.let(candidatePeers::addAll)
            searchSimilarityTokens(name).forEach { token ->
                tokenBuckets[token]?.let(candidatePeers::addAll)
            }
        }
        candidatePeers.forEach { peer ->
            val other = items[peer]
            val leftYear = years[index]
            val rightYear = years[peer]
            val yearCompatible = leftYear == null || rightYear == null || leftYear == rightYear ||
                hasCorroboratedPresentationYearDifference(item, other)
            val formatCompatible = item.format == CatalogItemFormat.UNKNOWN ||
                other.format == CatalogItemFormat.UNKNOWN ||
                item.format == other.format
            val similarName = names[index].any { leftName ->
                names[peer].any { rightName -> areSimilarSearchNames(leftName, rightName) }
            }
            if (yearCompatible && formatCompatible && similarName) join(index, peer)
        }

        names[index].forEach { name ->
            exactBuckets.getOrPut(name) { mutableListOf() } += index
            compactBuckets.getOrPut(compactSearchTitleKey(name)) { mutableListOf() } += index
            searchSimilarityTokens(name).forEach { token ->
                tokenBuckets.getOrPut(token) { mutableListOf() } += index
            }
        }
    }

    return items.indices.groupBy(::root).values.filter { it.size > 1 }
}

data class CatalogPresentationGroup(
    val representative: CatalogItem,
    val suppressed: List<CatalogItem>,
    /** Suppressed native rows whose rating evidence was merged through an exact verified crosswalk. */
    val suppressedEvidenceRetained: Set<Pair<String, String>> = emptySet(),
)

data class CatalogPresentationProjection(
    val items: List<CatalogItem>,
    val groups: List<CatalogPresentationGroup>,
)

/**
 * Adopt only source-published mappings returned for the exact native record.
 * This runs before verified identity consolidation, independently of visual duplicate evidence.
 * Never adopt a crosswalk from title/creator similarity or from a different detail record.
 */
internal fun reconcileNativeCatalogDetailIdentities(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
): List<CatalogItem> = items.map { item ->
    val detail = details[item.provider to item.providerId] ?: return@map item
    if (detail.provider != item.provider || detail.providerId != item.providerId) return@map item
    if (item.hasIdentityConflict || detail.hasIdentityConflict) return@map item.withQuarantinedIdentity()
    val formatConflict = item.format != CatalogItemFormat.UNKNOWN &&
        detail.format != CatalogItemFormat.UNKNOWN && item.format != detail.format
    val nativeConflict = detail.externalIds[item.provider]?.let { it != item.providerId } == true ||
        item.externalIds[item.provider]?.let { it != item.providerId } == true
    val mappingConflict = detail.externalIds.any { (provider, id) ->
        item.externalIds[provider]?.let { it != id } == true
    }
    if (formatConflict || nativeConflict || mappingConflict ||
        conflictsCatalogOrigin(item, detail) || conflictsSearchPublicationDate(item, detail)
    ) {
        return@map item.withQuarantinedIdentity()
    }
    if (hasDistinctPrimaryEdition(item, detail)) return@map item.withQuarantinedIdentity()
    if (!sharesCorroboratableSearchName(item, detail)) return@map item
    val published = detail.externalIds.filter { (provider, id) ->
        provider.isNotBlank() && id.isNotBlank()
    }
    if (!acceptsNativeSearchEvidence(item, detail, emptyList())) return@map item.withQuarantinedIdentity()
    item.withVerifiedNativeBibliography(detail).copy(externalIds = item.externalIds + published)
}

/**
 * Revalidate a complete ambiguous candidate set using independent native details.
 * A prior quarantine is not proof that the native record is wrong. Discard its
 * old cross-provider claims, validate its native record, and replay the entire
 * set. Only a single clean verified identity covering all candidates can recover.
 * Never recover from a visual group, partial details or a still-conflicting set.
 */
fun recoverVerifiedCatalogIdentity(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): CatalogItem? {
    if (items.size < 2 || items.none(CatalogItem::hasIdentityConflict)) return null
    if (items.distinctBy { it.provider to it.providerId }.size != items.size) return null
    val refreshed = items.map { item ->
        refreshQuarantinedNativeRecord(item, details) ?: return null
    }
    val merged = mergeSearchCatalogItemsByVerifiedIdentity(refreshed, creatorAliases)
        .singleOrNull()?.takeUnless(CatalogItem::hasIdentityConflict) ?: return null
    val identities = merged.externalIds + (merged.provider to merged.providerId)
    if (refreshed.any { item ->
            identities[item.provider] != item.providerId ||
                item.externalIds.any { (provider, id) -> identities[provider] != id }
        }
    ) {
        return null
    }
    return merged
}

private fun refreshQuarantinedNativeRecord(
    item: CatalogItem,
    details: Map<Pair<String, String>, CatalogItem>,
): CatalogItem? {
    val detail = details[item.provider to item.providerId] ?: return null
    val baseline = if (item.hasIdentityConflict) {
        item.withQuarantinedIdentity().copy(
            hasIdentityConflict = false,
            identityConflict = false,
            identityEvidence = emptyList(),
            metadataEvidence = item.metadataEvidence.filter {
                it.provider == item.provider && it.providerWorkId == item.providerId
            },
        )
    } else {
        item
    }
    if (detail.safeExternalIdsOrNull() == null) return null
    if (!acceptsNativeSearchEvidence(baseline, detail, emptyList())) return null
    val published = detail.externalIds.filter { (provider, id) ->
        provider.isNotBlank() && id.isNotBlank()
    }
    return baseline.withVerifiedNativeBibliography(detail).copy(
        externalIds = baseline.externalIds + published,
        identityEvidence = detail.identityEvidence,
        titleEvidence = (baseline.titleEvidence + detail.titleEvidence).distinct(),
        tagEvidence = detail.tagEvidence,
    )
}

/** Keep the most precise compatible native date without overwriting a known date. */
private fun mostPreciseNativeDate(original: String?, detail: String?): String? {
    val known = original?.takeIf(String::isNotBlank)
    val observed = detail?.takeIf(String::isNotBlank)
    return when {
        known == null -> observed ?: original
        observed != null && observed.startsWith(known) -> observed
        else -> known
    }
}

/** Fill only missing facts from an already validated native response. */
private fun CatalogItem.withVerifiedNativeBibliography(detail: CatalogItem): CatalogItem = copy(
    authors = authors.filter(String::isNotBlank).ifEmpty { detail.authors.filter(String::isNotBlank) },
    artists = artists.filter(String::isNotBlank).ifEmpty { detail.artists.filter(String::isNotBlank) },
    startDate = mostPreciseNativeDate(startDate, detail.startDate),
    chapterCount = chapterCount?.takeIf { it > 0 } ?: detail.chapterCount?.takeIf { it > 0 },
    volumeCount = volumeCount?.takeIf { it > 0 } ?: detail.volumeCount?.takeIf { it > 0 },
    format = if (format == CatalogItemFormat.UNKNOWN) detail.format else format,
    country = country?.takeIf(String::isNotBlank) ?: detail.country?.takeIf(String::isNotBlank),
    titles = detail.titles.filter { (key, value) -> key.isNotBlank() && value.isNotBlank() } +
        titles.filter { (key, value) -> key.isNotBlank() && value.isNotBlank() },
    metadataEvidence = (
        sourceMetadataEvidence() + detail.sourceMetadataEvidence().filter {
            it.provider == provider && it.providerWorkId == providerId
        }
        ).distinct(),
)

/** Claims retained for recovery planning only; never use these as verified IDs. */
private fun rawCatalogIdentityClaims(item: CatalogItem): Set<Pair<String, String>> = buildSet {
    add(item.provider to item.providerId)
    addAll(item.externalIds.toList())
    item.identityEvidence.forEach {
        add(it.sourceProvider to it.sourceWorkId)
        add(it.targetProvider to it.targetWorkId)
    }
}.filterTo(mutableSetOf()) { (provider, id) -> provider.isNotBlank() && id.isNotBlank() }

/**
 * Title groups alone exclude translated titles, unknown formats and conflicting
 * dates. For quarantine recovery only, also connect rows by their retained
 * explicit identity claims. These are retrieval hints, not proof of equivalence.
 */
internal fun catalogIdentityRecoveryGroups(items: List<CatalogItem>): List<List<Int>> {
    if (items.none(CatalogItem::hasIdentityConflict)) return emptyList()
    val parents = IntArray(items.size) { it }
    fun root(index: Int): Int {
        var current = index
        while (parents[current] != current) {
            parents[current] = parents[parents[current]]
            current = parents[current]
        }
        return current
    }
    fun join(left: Int, right: Int) {
        val a = root(left)
        val b = root(right)
        if (a != b) parents[maxOf(a, b)] = minOf(a, b)
    }
    searchDuplicateCandidateGroups(items).forEach { indices ->
        indices.drop(1).forEach { join(indices.first(), it) }
    }
    val owners = mutableMapOf<Pair<String, String>, Int>()
    items.forEachIndexed { index, item ->
        rawCatalogIdentityClaims(item).forEach { claim ->
            owners.putIfAbsent(claim, index)?.let { join(index, it) }
        }
    }
    return items.indices.groupBy(::root).values.filter { indices ->
        indices.any { items[it].hasIdentityConflict } &&
            indices.map { items[it].provider }.distinct().size > 1
    }
}

/**
 * An unavailable record is not negative identity evidence. Only a positive
 * bibliographic distinction and disjoint published claims permit its exclusion
 * from a freshly verified component. Retained quarantine evidence also counts
 * as a claim here, even though it cannot establish an identity.
 */
internal fun canSeparateUnrefreshedCatalogRecord(
    left: CatalogItem,
    right: CatalogItem,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): Boolean {
    if (rawCatalogIdentityClaims(left).intersect(rawCatalogIdentityClaims(right)).isNotEmpty()) return false
    val distinctFormat = left.format != CatalogItemFormat.UNKNOWN &&
        right.format != CatalogItemFormat.UNKNOWN && left.format != right.format
    return distinctFormat || conflictsCatalogOrigin(left, right) ||
        hasDistinctPrimaryEdition(left, right) || creatorConflictWithVerifiedAliases(left, right, creatorAliases)
}

/** Checks native detail provenance and compatibility without adding any identity mapping. */
fun verifiesNativeCatalogDetail(item: CatalogItem, detail: CatalogItem): Boolean =
    if (item.hasIdentityConflict) {
        refreshQuarantinedNativeRecord(item, mapOf((item.provider to item.providerId) to detail)) != null
    } else {
        mergeVerifiedNativeRatingMetadata(item, detail) != null
    }

/**
 * Recover disjoint, explicitly mapped native components inside a heterogeneous
 * title group. Every member must be freshly validated. Missing outside details
 * are allowed only when the record is independently distinguishable from every
 * recovered member; returned but contradictory details still prevent recovery.
 * Unresolved rows remain separate; this is not a choice of the intended work.
 */
private fun recoverVerifiedCatalogSubgroups(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): List<Pair<List<Int>, CatalogItem>> {
    if (items.distinctBy { it.provider to it.providerId }.size != items.size) return emptyList()
    val refreshed = items.mapIndexedNotNull { index, item ->
        if ((item.provider to item.providerId) !in details) return@mapIndexedNotNull null
        index to (refreshQuarantinedNativeRecord(item, details) ?: return emptyList())
    }.toMap()
    if (refreshed.size < 2) return emptyList()
    return mergeSearchCatalogItemsByVerifiedIdentity(refreshed.values.toList(), creatorAliases).mapNotNull { merged ->
        if (merged.hasIdentityConflict) return@mapNotNull null
        val ids = merged.identityKeys()
        val members = refreshed.keys.filter { index ->
            val item = refreshed.getValue(index)
            (item.provider to item.providerId) in ids
        }
        if (members.size < 2 || members.none { items[it].hasIdentityConflict }) return@mapNotNull null
        if (members.any { !ids.containsAll(refreshed.getValue(it).identityKeys()) }) return@mapNotNull null
        if (items.indices.any { index ->
                if (index in members) {
                    false
                } else {
                    val outside = refreshed[index]
                    if (outside != null) {
                        outside.identityKeys().any { it in ids }
                    } else {
                        !canSeparateUnrefreshedCatalogRecord(merged, items[index], creatorAliases) ||
                            members.any {
                                !canSeparateUnrefreshedCatalogRecord(
                                    refreshed.getValue(it),
                                    items[index],
                                    creatorAliases,
                                )
                            }
                    }
                }
            }
        ) {
            return@mapNotNull null
        }
        members to merged
    }
}

/**
 * Keep the regular per-record reconciliation for all other candidates. A fully
 * refreshed quarantined group can replace its original rows, but the result must
 * still pass the global verified-identity merge alongside unrelated candidates.
 */
internal fun reconcileSearchIdentityGroupsAfterDetails(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): List<CatalogItem> {
    val reconciled = reconcileNativeCatalogDetailIdentities(items, details)
    if (details.isEmpty() || items.none(CatalogItem::hasIdentityConflict)) return reconciled
    val replacements = mutableMapOf<Int, CatalogItem>()
    val consumed = mutableSetOf<Int>()
    catalogIdentityRecoveryGroups(items).forEach { indices ->
        val candidates = indices.map(items::get)
        val recovered = recoverVerifiedCatalogIdentity(candidates, details, creatorAliases)
        if (recovered != null) {
            replacements[indices.first()] = recovered
            consumed.addAll(indices.drop(1))
        } else {
            recoverVerifiedCatalogSubgroups(candidates, details, creatorAliases).forEach { (members, identity) ->
                val originalIndices = members.map(indices::get)
                replacements[originalIndices.first()] = identity
                consumed.addAll(originalIndices.drop(1))
            }
        }
    }
    return reconciled.mapIndexedNotNull { index, item ->
        if (index in consumed) null else replacements[index] ?: item
    }
}

/**
 * Search must not turn a contradicted crosswalk into a shared alias, score or work.
 * Reject the specific source claim when another native or mapped row claims its
 * target and format, creator roles, edition or publication date contradict it.
 * Other independently compatible rows can still consolidate. Keep rejected rows selectable.
 */
internal fun mergeSearchCatalogItemsByVerifiedIdentity(
    items: List<CatalogItem>,
    creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
): List<CatalogItem> {
    val creatorConflict: (CatalogItem, CatalogItem) -> Boolean = { left, right ->
        creatorConflictWithVerifiedAliases(left, right, creatorAliases)
    }
    val identityClaimRows = mutableMapOf<Pair<String, String>, MutableList<CatalogItem>>()
    items.forEach { item ->
        identityClaimRows.getOrPut(item.provider to item.providerId) { mutableListOf() } += item
        item.externalIds.forEach { (provider, id) ->
            if (provider.isNotBlank() && id.isNotBlank()) {
                identityClaimRows.getOrPut(provider to id) { mutableListOf() } += item
            }
        }
    }
    fun conflictsClaim(item: CatalogItem, target: CatalogItem): Boolean {
        val formatConflict = item.format != CatalogItemFormat.UNKNOWN &&
            target.format != CatalogItemFormat.UNKNOWN && item.format != target.format
        val publicationConflict = conflictsVerifiedPublicationDateInIdentityGroup(
            item,
            target,
            items,
            creatorConflict,
        )
        val groupCreatorConflict: (CatalogItem, CatalogItem) -> Boolean = { left, right ->
            creatorConflictInVerifiedIdentityGroup(left, right, items, creatorConflict)
        }
        return formatConflict || conflictsCatalogOrigin(item, target) ||
            (
                hasConflictingSearchExtent(item, target) &&
                    !hasCorroboratedChapterCountDisagreement(
                        item,
                        target,
                        groupCreatorConflict,
                        allowAdjacentStartDate = !publicationConflict,
                        allowSharedMalProxy = true,
                    )
                ) ||
            publicationConflict ||
            hasDistinctPrimaryEdition(item, target) ||
            creatorConflictInVerifiedIdentityGroup(item, target, items, creatorConflict)
    }
    val rejectedClaims = items.map { item ->
        item.externalIds.filter { (provider, id) ->
            if (provider == item.provider) return@filter id != item.providerId
            val peers = identityClaimRows[provider to id].orEmpty().filter { target ->
                (target.provider to target.providerId) != (item.provider to item.providerId) &&
                    !target.hasIdentityConflict
            }
            val native = peers.filter { it.provider == provider && it.providerId == id }
            // A compatible native target adjudicates competing third-party claims.
            // Without that target, incompatible claimants remain quarantined.
            (native.ifEmpty { peers }).any { conflictsClaim(item, it) }
        }.keys
    }
    // Remove the disputed association and its score before evaluating independent
    // anchors. A row without a remaining directly linked, compatible native peer
    // keeps the existing fail-closed quarantine behavior.
    val stripped = items.mapIndexed { index, item ->
        val rejected = rejectedClaims[index]
        if (rejected.isEmpty()) {
            item
        } else {
            val safeScores = item.scores.ifEmpty { listOfNotNull(item.score) }
                .filterNot { it.provider in rejected }
            item.copy(
                externalIds = item.externalIds - rejected,
                identityEvidence = item.identityEvidence.filterNot {
                    it.sourceProvider in rejected || it.targetProvider in rejected
                },
                titleEvidence = item.titleEvidence.filterNot { it.provider in rejected },
                metadataEvidence = item.metadataEvidence.filterNot { it.provider in rejected },
                tagEvidence = item.tagEvidence.filterNot { it.provider in rejected },
                scores = safeScores,
                score = safeScores.firstOrNull(),
                tsuzukiRating = null,
            )
        }
    }
    val checked = stripped.mapIndexed { index, item ->
        val rejected = rejectedClaims[index]
        if (rejected.isEmpty()) return@mapIndexed item
        if (item.hasIdentityConflict || item.provider in rejected) return@mapIndexed item.withQuarantinedIdentity()
        val anchored = stripped.indices.any { peerIndex ->
            if (peerIndex == index || items[peerIndex].provider in rejectedClaims[peerIndex]) {
                return@any false
            }
            val peer = stripped[peerIndex]
            val directlyLinked = item.externalIds[peer.provider] == peer.providerId ||
                peer.externalIds[item.provider] == item.providerId
            directlyLinked && !contradictsSearchDuplicate(item, peer, creatorConflict) &&
                sharesCorroboratableSearchName(item, peer)
        }
        if (anchored) item else item.withQuarantinedIdentity()
    }
    // Rows that share a published crosswalk are checked against each other above,
    // even when no native record for that namespace appears in the search results.
    return mergeCatalogItemsByVerifiedIdentity(
        checked,
        rejectPublicationConflicts = true,
        creatorConflict = creatorConflict,
        preferRichestCoverageRepresentative = true,
    )
}

/**
 * Verified IDs may arrive only during rating enrichment. Consolidate them
 * before visual grouping and retain exact-group score provenance. Never
 * upgrade a visual-only match into a canonical crosswalk.
 */
fun projectEnrichedCatalogWithVerifiedIdentity(
    items: List<CatalogItem>,
    refreshRatings: (List<CatalogItem>) -> List<CatalogItem>,
): CatalogPresentationProjection {
    val merged = refreshRatings(mergeSearchCatalogItemsByVerifiedIdentity(items))
    val visual = collapseFastCatalogPresentationWithGroups(merged)
    val sourceRows = items.groupBy { it.provider to it.providerId }
    val visualGroups = visual.groups.associateBy { it.representative.provider to it.representative.providerId }
    val groups = visual.items.mapNotNull { representative ->
        val key = representative.provider to representative.providerId
        val visuallySuppressed = visualGroups[key]?.suppressed.orEmpty()
        val exactKeys = representative.identityKeys() - key
        val exactRows = exactKeys.flatMap { sourceRows[it].orEmpty() }
        val visualRows = visuallySuppressed.flatMap { hidden ->
            hidden.identityKeys().flatMap { sourceRows[it].orEmpty() }
        }
        val suppressed = (exactRows + visualRows).distinctBy { it.provider to it.providerId }
        if (suppressed.isEmpty()) {
            null
        } else {
            CatalogPresentationGroup(
                representative = representative,
                suppressed = suppressed,
                suppressedEvidenceRetained = exactRows.map { it.provider to it.providerId }.toSet(),
            )
        }
    }
    return CatalogPresentationProjection(visual.items, groups)
}

/**
 * Title-first visual grouping for Search and catalog surfaces.
 *
 * Provider IDs, crosswalks, identity-conflict flags, ratings and metadata are never merged or
 * rewritten. A close title can still be displayed once when provider identity evidence differs;
 * canonical identity remains governed by the verified reconciliation path. Known format/year
 * conflicts, incompatible creator credits and distinctive sequel/side-story suffixes stay separate.
 */
fun collapseFastCatalogPresentation(items: List<CatalogItem>): List<CatalogItem> =
    collapseFastCatalogPresentationWithGroups(items).items

/**
 * Same presentation projection as [collapseFastCatalogPresentation], with the exact representative
 * and suppressed native rows exposed for diagnostics. The visible item list and selection policy
 * are intentionally identical to the legacy function.
 */
fun collapseFastCatalogPresentationWithGroups(items: List<CatalogItem>): CatalogPresentationProjection {
    if (items.size < 2) return CatalogPresentationProjection(items, emptyList())
    val suppressed = mutableSetOf<Int>()
    val groups = mutableListOf<CatalogPresentationGroup>()
    val names = items.map { it.searchNameKeys() }
    val years = items.map { it.searchYear() }
    fun compatible(leftIndex: Int, rightIndex: Int): Boolean {
        val left = items[leftIndex]
        val right = items[rightIndex]
        // A common alias cannot hide an explicitly distinct volume, sequel or side story.
        if (hasDistinctPrimaryEdition(left, right, names[leftIndex], names[rightIndex])) return false
        if (conflictsCatalogOrigin(left, right)) return false
        // Visual grouping never promotes crosswalks or imports quarantined ratings.
        if (
            left.format != CatalogItemFormat.UNKNOWN &&
            right.format != CatalogItemFormat.UNKNOWN &&
            left.format != right.format
        ) {
            return false
        }
        val leftYear = years[leftIndex]
        val rightYear = years[rightIndex]
        if (leftYear != null && rightYear != null && leftYear != rightYear &&
            !hasCorroboratedPresentationYearDifference(left, right)
        ) {
            return false
        }

        // Even display-only grouping must not conceal independently described editions.
        if (!sharesPublishedSearchIdentity(left, right) && hasConflictingSearchExtent(left, right)) return false
        if (leftYear == rightYear && conflictsVerifiedPublicationDate(left, right)) return false
        if (contradictsCreatorRoles(left, right)) return false

        return names[leftIndex].any { leftName ->
            names[rightIndex].any { rightName -> areSimilarSearchNames(leftName, rightName) }
        }
    }

    titleSimilarityCandidateGroups(items, names, years).forEach { candidates ->
        val remaining = candidates.toMutableList()
        while (remaining.isNotEmpty()) {
            val anchor = remaining.removeAt(0)
            val group = mutableListOf(anchor)
            val peers = remaining.filter { compatible(anchor, it) }
            peers.forEach { peer ->
                if (group.all { compatible(it, peer) }) group += peer
            }
            if (group.size > 1) {
                // Keep the richest native row as the visible representative; this is display-only
                // and never unions IDs, scores, or canonical identity across suppressed peers.
                val representative = group.maxWithOrNull(
                    compareBy<Int>(
                        { !items[it].hasIdentityConflict },
                        { index ->
                            val target = items[index]
                            group.any { peerIndex ->
                                val peer = items[peerIndex]
                                peerIndex != index && !peer.hasIdentityConflict &&
                                    peer.externalIds[target.provider] == target.providerId &&
                                    sharesPublishedSearchIdentity(target, peer) &&
                                    hasConflictingSearchExtent(target, peer)
                            }
                        },
                        { !items[it].preferredDisplayTitle().hasCyrillicTitleScript() },
                        { items[it].externalIds.size },
                    ),
                ) ?: anchor
                val suppressedIndices = group.filter { it != representative }
                suppressed += suppressedIndices
                groups += CatalogPresentationGroup(
                    representative = items[representative],
                    suppressed = suppressedIndices.map(items::get),
                )
                remaining.removeAll(group.toSet())
            }
        }
    }

    return CatalogPresentationProjection(
        items = items.filterIndexed { index, _ -> index !in suppressed },
        groups = groups,
    )
}

/**
 * Recover only native scores from directly corroborated hidden rows for presentation.
 * Never infer identity mappings, copy another provider's borrowed score, or trust a title-only group.
 * A second compatible candidate from the same provider makes the association ambiguous.
 * The caller must recompute the aggregate using the active rating providers.
 */
fun retainCorroboratedPresentationScores(
    projection: CatalogPresentationProjection,
    inputItems: List<CatalogItem>,
): List<CatalogItem> {
    if (projection.groups.isEmpty()) return projection.items
    val groupsByRepresentative = projection.groups.groupBy {
        it.representative.provider to it.representative.providerId
    }
    val candidatesByProvider = inputItems.groupBy(CatalogItem::provider)
    return projection.items.map { representative ->
        val groups = groupsByRepresentative[representative.provider to representative.providerId]
            ?: return@map representative
        if (representative.hasIdentityConflict) return@map representative
        val existing = representative.scores.ifEmpty { listOfNotNull(representative.score) }
        val recovered = groups.flatMap(CatalogPresentationGroup::suppressed)
            .groupBy(CatalogItem::provider)
            .mapNotNull { (provider, hidden) ->
                if (existing.any { it.provider == provider }) return@mapNotNull null
                val candidate = hidden.distinctBy(CatalogItem::providerId).singleOrNull()
                    ?: return@mapNotNull null
                if (!corroboratesSearchDuplicate(representative, candidate)) return@mapNotNull null
                val ambiguous = candidatesByProvider[provider].orEmpty().any { other ->
                    other.providerId != candidate.providerId &&
                        sharesCorroboratableSearchName(representative, other) &&
                        !contradictsSearchDuplicate(representative, other)
                }
                if (ambiguous) return@mapNotNull null
                val nativeScore = candidate.scores.ifEmpty { listOfNotNull(candidate.score) }
                    .singleOrNull {
                        it.provider == provider && it.identityEvidence == RatingIdentityEvidence.VERIFIED
                    }
                    ?: return@mapNotNull null
                nativeScore.copy(identityEvidence = RatingIdentityEvidence.CORROBORATED_RATING_ONLY)
            }
        if (recovered.isEmpty()) {
            representative
        } else {
            val scores = existing + recovered
            representative.copy(score = scores.firstOrNull(), scores = scores, tsuzukiRating = null)
        }
    }
}
