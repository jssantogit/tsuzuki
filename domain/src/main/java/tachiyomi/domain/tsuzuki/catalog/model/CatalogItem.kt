package tachiyomi.domain.tsuzuki.catalog.model

import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating

data class CatalogItem(
    val provider: String,
    val providerId: String,
    val title: String,
    val titles: Map<String, String> = emptyMap(),
    val synopsis: String? = null,
    val coverUrl: String? = null,
    val bannerUrl: String? = null,
    val status: CatalogItemStatus = CatalogItemStatus.UNKNOWN,
    val format: CatalogItemFormat = CatalogItemFormat.UNKNOWN,
    val score: CatalogScore? = null,
    /**
     * Provider-published identity mappings only. Callers must never populate this from title
     * similarity or fuzzy matching.
     */
    val externalIds: Map<String, String> = emptyMap(),
    val scores: List<CatalogScore> = score?.let { listOf(it) }.orEmpty(),
    val tsuzukiRating: TsuzukiRating? = null,
    val authors: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
    val magazines: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val country: String? = null,
    val popularity: Long? = null,
    val favorites: Long? = null,
    val rank: Double? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val chapterCount: Int? = null,
    val volumeCount: Int? = null,
    /** In-memory quarantine after contradictory verified mappings; never a canonical crosswalk. */
    val hasIdentityConflict: Boolean = false,
)

/**
 * Display-name preference only. Provider identities, source titles and aliases remain unchanged.
 * Never guess a transliteration from Japanese/Chinese/Korean script or a translated title.
 */
fun CatalogItem.preferredDisplayTitle(): String {
    val normalized = titles.entries
        .filter { it.value.isNotBlank() }
        .associate { it.key.trim().lowercase().replace('-', '_') to it.value.trim() }
    fun firstTitle(vararg keys: String): String? = keys.firstNotNullOfOrNull { normalized[it] }

    val place = country?.trim()?.lowercase()
    val prefersEnglish = format == CatalogItemFormat.MANHWA || format == CatalogItemFormat.MANHUA ||
        (place != null && place in setOf("kr", "kor", "korea", "south korea", "cn", "chn", "china", "tw", "taiwan"))
    val prefersRomanized = !prefersEnglish && (
        format == CatalogItemFormat.MANGA || format == CatalogItemFormat.ONE_SHOT ||
            format == CatalogItemFormat.DOUJIN ||
            (place != null && place in setOf("jp", "jpn", "japan"))
        )

    val preferred = when {
        prefersEnglish -> firstTitle("en", "en_us", "en_gb", "english")
        prefersRomanized -> listOf("en_jp", "ja_latn", "ja_romaji", "romaji")
            .firstNotNullOfOrNull { key ->
                normalized[key]?.takeUnless { value ->
                    value.any { char -> char in '\u3040'..'\u30ff' || char in '\u3400'..'\u9fff' }
                }
            }
        else -> null
    }
    // Prefer an attested Latin-script alias when the primary is Cyrillic.
    return preferred?.takeUnless { it.hasCyrillicTitleScript() }
        ?: title.takeUnless { it.hasCyrillicTitleScript() }
        ?: firstTitle("en", "en_us", "en_gb", "english", "en_jp", "ja_latn", "ja_romaji", "romaji")
            ?.takeUnless { it.hasCyrillicTitleScript() }
        ?: normalized.entries.firstOrNull { (key, value) ->
            key.startsWith("source:") && value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                !value.hasCyrillicTitleScript()
        }?.value
        ?: preferred
        ?: title
}

internal fun String.hasCyrillicTitleScript(): Boolean =
    any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.CYRILLIC }

/**
 * Collapses catalog rows only when they share an exact provider/external-id identity.
 *
 * A cross-provider collapse therefore requires a provider-published mapping in [CatalogItem.externalIds].
 * Equal titles alone are intentionally never enough.
 */
fun mergeCatalogItemsByVerifiedIdentity(items: List<CatalogItem>): List<CatalogItem> =
    mergeCatalogItemsByVerifiedIdentity(items, rejectPublicationConflicts = false)

internal fun mergeCatalogItemsByVerifiedIdentity(
    items: List<CatalogItem>,
    rejectPublicationConflicts: Boolean,
): List<CatalogItem> {
    val groups = linkedMapOf<Int, MutableList<CatalogItem>>()
    val owners = mutableMapOf<Pair<String, String>, Int>()
    val parents = IntArray(items.size) { it }
    fun root(index: Int): Int {
        var current = index
        while (parents[current] != current) {
            parents[current] = parents[parents[current]]
            current = parents[current]
        }
        return current
    }

    // Index exact identities instead of scanning every preceding group for
    // every row. Keep the previous first-provider and bridge ordering.
    items.forEachIndexed { index, item ->
        val keys = item.identityKeys()
        val matching = keys.mapNotNull { owners[it]?.let(::root) }.distinct().sorted()
        val target = matching.firstOrNull() ?: index
        val rows = groups.getOrPut(target) { mutableListOf() }
        rows += item
        matching.drop(1).asReversed().forEach { other ->
            rows += requireNotNull(groups.remove(other))
            parents[other] = target
        }
        keys.forEach { key -> owners[key] = target }
    }

    // A shared key can bridge contradictory provider identities. Never resolve that
    // conflict by whichever external ID happens to be written last.
    return groups.values.flatMap { group ->
        val conflicting = group.flatMap { it.identityKeys() }
            .groupBy({ it.first }, { it.second })
            .any { (_, ids) -> ids.distinct().size > 1 }
        val publicationConflict = rejectPublicationConflicts && groupHasPublicationConflict(group)
        if (conflicting || publicationConflict || group.any { it.hasIdentityConflict }) {
            group.groupBy { it.provider to it.providerId }.values.map { nativeRows ->
                mergeVerifiedCatalogGroup(nativeRows.map { it.withQuarantinedIdentity() })
            }
        } else {
            listOf(mergeVerifiedCatalogGroup(group))
        }
    }
}

private fun groupHasPublicationConflict(group: List<CatalogItem>): Boolean {
    val formats = group.map(CatalogItem::format).filter { it != CatalogItemFormat.UNKNOWN }.distinct()
    val conflictingPairs = group.indices.any { left ->
        (left + 1 until group.size).any { right ->
            conflictsVerifiedPublicationDate(group[left], group[right]) ||
                hasDistinctPrimaryEdition(group[left], group[right]) ||
                contradictsCreatorRoles(group[left], group[right])
        }
    }
    return formats.size > 1 || conflictingPairs
}

internal fun CatalogItem.withQuarantinedIdentity(): CatalogItem {
    val nativeScores = scores.ifEmpty { listOfNotNull(score) }.filter { it.provider == provider }
    return copy(
        externalIds = mapOf(provider to providerId),
        score = nativeScores.firstOrNull(),
        scores = nativeScores,
        tsuzukiRating = null,
        hasIdentityConflict = true,
    )
}

private fun mergeVerifiedCatalogGroup(group: List<CatalogItem>): CatalogItem {
    val representative = group.first()
    val scores = group
        .flatMap { candidate ->
            candidate.scores.ifEmpty { listOfNotNull(candidate.score) }
        }
        .groupBy(CatalogScore::provider)
        .values.map { ratings ->
            ratings.firstOrNull { it.identityEvidence == RatingIdentityEvidence.VERIFIED } ?: ratings.first()
        }
    val externalIds = buildMap {
        group.forEach { candidate ->
            put(candidate.provider, candidate.providerId)
            putAll(candidate.externalIds)
        }
    }

    val names = buildMap {
        group.forEach { candidate ->
            candidate.titles.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) putIfAbsent(key, value)
            }
            if (candidate.title.isNotBlank()) {
                putIfAbsent("source:${candidate.provider}", candidate.title)
            }
        }
    }
    // Exact identity mappings also retain non-contradictory bibliographic evidence.
    // The first provider still owns its displayed fields and any conflicting values.
    val dates = group.mapNotNull { it.startDate?.takeIf(String::isNotBlank) }.distinct()
    val mostPreciseDate = dates.maxByOrNull(String::length)?.takeIf { precise ->
        dates.all { precise.startsWith(it) }
    }
    val authors = group.map { it.authors.filter(String::isNotBlank) }.filter { it.isNotEmpty() }
    val artists = group.map { it.artists.filter(String::isNotBlank) }.filter { it.isNotEmpty() }
    return representative.copy(
        authors = representative.authors.filter(String::isNotBlank).ifEmpty { authors.firstOrNull().orEmpty() },
        artists = representative.artists.filter(String::isNotBlank).ifEmpty { artists.firstOrNull().orEmpty() },
        startDate = mostPreciseDate ?: representative.startDate,
        chapterCount = representative.chapterCount?.takeIf { it > 0 }
            ?: group.mapNotNull { it.chapterCount?.takeIf { count -> count > 0 } }.distinct().singleOrNull()
            ?: representative.chapterCount,
        volumeCount = representative.volumeCount?.takeIf { it > 0 }
            ?: group.mapNotNull { it.volumeCount?.takeIf { count -> count > 0 } }.distinct().singleOrNull()
            ?: representative.volumeCount,
        score = scores.firstOrNull(),
        format = if (representative.format != CatalogItemFormat.UNKNOWN) {
            representative.format
        } else {
            group.firstOrNull { it.format != CatalogItemFormat.UNKNOWN }?.format
                ?: CatalogItemFormat.UNKNOWN
        },
        titles = names,
        externalIds = externalIds,
        scores = scores,
    )
}

/**
 * Reuses only source-published identity mappings to harmonize a work's display aliases across
 * independently fetched Discover shelves. The shelf rows, ordering, editions and source IDs stay intact.
 */
fun harmonizeCatalogTitlesAcrossSections(sections: List<List<CatalogItem>>): List<List<CatalogItem>> {
    val merged = mergeCatalogItemsByVerifiedIdentity(sections.flatten())
    val sharedById = buildMap {
        merged.forEach { item ->
            item.identityKeys().forEach { key -> put(key, item) }
        }
    }
    return sections.map { rows ->
        rows.map { item ->
            val shared = item.identityKeys().firstNotNullOfOrNull { sharedById[it] }
            if (shared == null) {
                item
            } else {
                item.copy(
                    titles = shared.titles + item.titles,
                    format = if (item.format == CatalogItemFormat.UNKNOWN) shared.format else item.format,
                    country = item.country ?: shared.country,
                )
            }
        }
    }
}

/**
 * Removes repeated appearances of a corroborated work from later Discover shelves.
 *
 * Sections are processed in display order, so the first occurrence wins. This is a
 * presentation-only projection: provider IDs are never inferred, and known format/date
 * conflicts or contradictory external IDs keep their candidates separate.
 */
data class CatalogSectionsProjection(
    val sections: List<List<CatalogItem>>,
    val groups: List<CatalogPresentationGroup>,
)

fun deduplicateCatalogItemsAcrossSections(
    sections: List<List<CatalogItem>>,
): List<List<CatalogItem>> = deduplicateCatalogItemsAcrossSectionsWithGroups(sections).sections

fun deduplicateCatalogItemsAcrossSectionsWithGroups(
    sections: List<List<CatalogItem>>,
): CatalogSectionsProjection {
    val allItems = sections.flatten()
    if (allItems.isEmpty()) return CatalogSectionsProjection(sections, emptyList())

    // Inspect every raw row before presentation-only suppression can remove a conflicting bridge.
    val initialMerged = mergeCatalogItemsByVerifiedIdentity(allItems)
    val quarantinedIds = initialMerged.filter { it.hasIdentityConflict }
        .map { it.provider to it.providerId }.toSet()
    val safeSections = sections.map { section ->
        section.map { item ->
            if ((item.provider to item.providerId) in quarantinedIds) item.withQuarantinedIdentity() else item
        }
    }

    // Repeated snapshots of the same native row are not independent competing works.
    // Ignore rating-only differences, but keep any difference in bibliographic or identity evidence.
    val evidenceRows = safeSections.flatten().distinctBy { item ->
        item.copy(score = null, scores = emptyList(), tsuzukiRating = null)
    }
    val corroboratedProjection = collapseCorroboratedSearchDuplicatesWithGroups(evidenceRows)
    val retainedSourceIds = corroboratedProjection.items.map { it.provider to it.providerId }.toSet()
    // Suppression selects visible groups, not the evidence that belongs to them.
    // A hidden row with an exact published crosswalk must still contribute to its verified group.
    // An unrelated corroborated row must never contribute IDs or scores to that group.
    val merged = initialMerged
    val eligibleItems = safeSections.flatten()
    val groupByIdentity = buildMap<Pair<String, String>, Int> {
        merged.forEachIndexed { groupId, item ->
            item.identityKeys().forEach { key -> put(key, groupId) }
        }
    }
    val groupBySourceId = mutableMapOf<Pair<String, String>, Int>()
    var nextGroupId = merged.size
    eligibleItems
        .groupBy { item -> groupByIdentity[item.provider to item.providerId] }
        .forEach { (verifiedGroupId, items) ->
            val sourceIds = items.map { it.provider to it.providerId }.distinct()
            val knownFormats = items.map { it.format }
                .filter { it != CatalogItemFormat.UNKNOWN }
                .distinct()
            val knownYears = items.mapNotNull { item ->
                item.startDate?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 }
            }.distinct()
            val knownFullDates = items.mapNotNull { item ->
                item.startDate?.takeIf(DISCOVER_FULL_DATE::matches)
            }.distinct()
            val publicationConflict = knownYears.size > 1 || knownFullDates.size > 1
            if (verifiedGroupId == null || knownFormats.size > 1 || publicationConflict) {
                // A verified crosswalk cannot erase known format or publication-date conflicts.
                sourceIds.forEach { sourceId -> groupBySourceId[sourceId] = nextGroupId++ }
            } else {
                sourceIds.forEach { sourceId -> groupBySourceId[sourceId] = verifiedGroupId }
            }
        }

    val retainedGroupIds = retainedSourceIds.mapNotNull(groupBySourceId::get).toSet()
    val seenGroups = mutableSetOf<Int>()
    val resultSections = safeSections.map { section ->
        section.mapNotNull { item ->
            val sourceId = item.provider to item.providerId
            if (sourceId.first.isBlank() || sourceId.second.isBlank()) {
                return@mapNotNull item
            }
            val groupId = groupBySourceId[sourceId] ?: return@mapNotNull item
            if (groupId in retainedGroupIds && seenGroups.add(groupId)) {
                // Exact verified groups retain their combined rating evidence on the first card.
                merged.getOrNull(groupId) ?: item
            } else {
                null
            }
        }
    }
    val diagnosticGroups = corroboratedProjection.groups.map { group ->
        val representativeSourceId = group.representative.provider to group.representative.providerId
        val representativeGroupId = groupBySourceId[representativeSourceId]
        val representative = representativeGroupId?.let { merged.getOrNull(it) } ?: group.representative
        val retainedEvidence = group.suppressed.mapNotNull { suppressed ->
            val sourceId = suppressed.provider to suppressed.providerId
            sourceId.takeIf {
                representativeGroupId != null && groupBySourceId[sourceId] == representativeGroupId
            }
        }.toSet()
        group.copy(
            representative = representative,
            suppressedEvidenceRetained = retainedEvidence,
        )
    }
    return CatalogSectionsProjection(resultSections, diagnosticGroups)
}

private val DISCOVER_FULL_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

internal fun CatalogItem.identityKeys(): Set<Pair<String, String>> = buildSet {
    add(provider to providerId)
    if (!hasIdentityConflict) {
        externalIds.forEach { (providerId, externalId) ->
            if (providerId.isNotBlank() && externalId.isNotBlank()) {
                add(providerId to externalId)
            }
        }
    }
}
