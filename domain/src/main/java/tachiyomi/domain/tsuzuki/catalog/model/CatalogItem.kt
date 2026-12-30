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
    val tagEvidence: List<CatalogTagEvidence> = emptyList(),
    val identityConflict: Boolean = false,
    val titleEvidence: List<CatalogTitleEvidence> = emptyList(),
    val identityEvidence: List<CatalogIdentityEvidence> = emptyList(),
    val metadataEvidence: List<CatalogMetadataEvidence> = emptyList(),
)

/** Normalize recognized publication origins; missing or unfamiliar labels are not contradictions. */
fun String?.knownCatalogOriginCode(): String? = when (this?.trim()?.lowercase()) {
    "jp", "jpn", "japan" -> "JP"
    "kr", "kor", "korea", "south korea" -> "KR"
    "cn", "chn", "china" -> "CN"
    "tw", "twn", "taiwan" -> "TW"
    else -> null
}

private fun CatalogItem.knownCatalogOrigins(): Set<String> = buildSet {
    country.knownCatalogOriginCode()?.let(::add)
    metadataEvidence.forEach { evidence ->
        evidence.country.knownCatalogOriginCode()?.let(::add)
    }
}

/** Returns a single attested origin, including retained metadata if the displayed field is absent. */
fun CatalogItem.knownCatalogOriginCode(): String? = knownCatalogOrigins().singleOrNull()

internal fun conflictsCatalogOrigin(left: CatalogItem, right: CatalogItem): Boolean =
    (left.knownCatalogOrigins() + right.knownCatalogOrigins()).size > 1

/**
 * Provider-native bibliography retained when metadata is harmonized.
 * Chapter and volume totals are catalog observations, never inventory receipts.
 */
data class CatalogMetadataEvidence(
    val provider: String,
    val providerWorkId: String,
    val format: CatalogItemFormat,
    val country: String?,
    val chapterCount: Int? = null,
    val volumeCount: Int? = null,
) {
    init {
        require(provider.isNotBlank() && providerWorkId.isNotBlank())
    }
}

/** Provider-published crosswalk provenance; never inferred from title similarity. */
data class CatalogIdentityEvidence(
    val sourceProvider: String,
    val sourceWorkId: String,
    val targetProvider: String,
    val targetWorkId: String,
) {
    init {
        require(
            listOf(sourceProvider, sourceWorkId, targetProvider, targetWorkId)
                .all(String::isNotBlank),
        )
    }
}

/** Provider-native title observations preserve provenance when safe aliases are merged or quarantined. */
data class CatalogTitleEvidence(
    val provider: String,
    val providerWorkId: String,
    val sourceKey: String,
    val value: String,
) {
    init {
        require(listOf(provider, providerWorkId, sourceKey, value).all(String::isNotBlank))
    }
}

/** Provider-native tag relevance. Null means unknown; scales are not cross-provider comparable. */
data class CatalogTagEvidence(
    val provider: String,
    val providerWorkId: String,
    val providerTagId: String,
    val label: String,
    val relevance: Int? = null,
    val isSpoiler: Boolean? = null,
    val category: String? = null,
    val isGeneralSpoiler: Boolean? = null,
    val isAdult: Boolean? = null,
) {
    init {
        require(listOf(provider, providerWorkId, providerTagId, label).all(String::isNotBlank))
        require(relevance == null || relevance in 0..100)
        require(category == null || category.isNotBlank())
    }
}

/**
 * Scores from a quarantined row are retained as evidence but only its native provider score is usable.
 */
fun CatalogItem.safeScores(): List<CatalogScore> {
    val available = scores.ifEmpty { listOfNotNull(score) }
    if (safeExternalIdsOrNull() != null) {
        val connectedProviders = evidenceIdentityKeys().map { it.first }.toSet()
        return available.filter { it.provider in connectedProviders }.distinctBy(CatalogScore::provider)
    }
    val nativeIds = buildList {
        add(providerId)
        externalIds[provider]?.let { add(it) }
        identityEvidence.forEach { evidence ->
            if (evidence.sourceProvider == provider) add(evidence.sourceWorkId)
            if (evidence.targetProvider == provider) add(evidence.targetWorkId)
        }
    }.distinct()
    if (nativeIds.size > 1) return emptyList()
    return available.filter { it.provider == provider }.take(1)
}

/**
 * Tags from a quarantined row are retained as evidence but only native tags are usable.
 */
fun CatalogItem.safeScore(): CatalogScore? = safeScores().firstOrNull()

fun CatalogItem.safeTagEvidence(): List<CatalogTagEvidence> =
    if (safeExternalIdsOrNull() == null) {
        tagEvidence.filter { it.provider == provider && it.providerWorkId == providerId }
    } else {
        tagEvidence
    }

/**
 * Display-name preference only. Provider identities, source titles and aliases remain unchanged.
 * Never guess a transliteration from Japanese/Chinese/Korean script or a translated title.
 */
fun CatalogItem.preferredDisplayTitle(): String {
    val displayTitles = if (safeExternalIdsOrNull() != null) {
        titles
    } else {
        titleEvidence.filter {
            it.provider == provider && it.providerWorkId == providerId && it.sourceKey != "primary"
        }.associate { it.sourceKey to it.value }
    }
    val normalized = displayTitles.entries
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
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean = ::contradictsCreatorRoles,
): List<CatalogItem> = mergeCatalogItemsByVerifiedIdentity(
    items,
    rejectPublicationConflicts,
    creatorConflict,
    preferRichestCoverageRepresentative = false,
)

internal fun mergeCatalogItemsByVerifiedIdentity(
    items: List<CatalogItem>,
    rejectPublicationConflicts: Boolean,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean,
    preferRichestCoverageRepresentative: Boolean,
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
        val publicationConflict = rejectPublicationConflicts && groupHasPublicationConflict(group, creatorConflict)
        val quarantined = group.any {
            it.hasIdentityConflict || it.identityConflict || it.hasDisconnectedIdentityEvidence()
        }
        // A shared ID cannot bridge explicitly contradictory origins, even
        // in the generic merge used by Discover.
        val originConflict = group.flatMap { it.knownCatalogOrigins() }.distinct().size > 1
        if (conflicting || publicationConflict || quarantined || originConflict) {
            val evidence = group.flatMap(CatalogItem::sourceIdentityEvidence).distinct()
            group.groupBy { it.provider to it.providerId }.values.map { nativeRows ->
                mergeVerifiedCatalogGroup(nativeRows.map { it.withQuarantinedIdentity() })
                    .withQuarantinedIdentity()
                    .copy(identityEvidence = evidence)
            }
        } else {
            val ordered = if (preferRichestCoverageRepresentative) preferRichestCatalogCoverageRow(group) else group
            listOf(mergeVerifiedCatalogGroup(ordered))
        }
    }
}

private fun groupHasPublicationConflict(
    group: List<CatalogItem>,
    creatorConflict: (CatalogItem, CatalogItem) -> Boolean,
): Boolean {
    val formats = group.map(CatalogItem::format).filter { it != CatalogItemFormat.UNKNOWN }.distinct()
    val conflictingPairs = group.indices.any { left ->
        (left + 1 until group.size).any { right ->
            conflictsVerifiedPublicationDateInIdentityGroup(
                group[left],
                group[right],
                group,
                creatorConflict,
            ) ||
                hasDistinctPrimaryEdition(group[left], group[right]) ||
                creatorConflictInVerifiedIdentityGroup(group[left], group[right], group, creatorConflict)
        }
    }
    return formats.size > 1 || conflictingPairs
}

internal fun CatalogItem.withQuarantinedIdentity(): CatalogItem {
    val nativeScores = scores.ifEmpty { listOfNotNull(score) }.filter { it.provider == provider }
    val nativeTitles = sourceTitleEvidence().filter { it.provider == provider && it.providerWorkId == providerId }
    val nativeMetadataRows = sourceMetadataEvidence().filter {
        it.provider == provider && it.providerWorkId == providerId
    }
    val nativeMetadata = nativeMetadataRows.firstOrNull()
    val nativeChapterCount = nativeMetadataRows.firstNotNullOfOrNull { it.chapterCount }
    val nativeVolumeCount = nativeMetadataRows.firstNotNullOfOrNull { it.volumeCount }
    val nativeProjection = titles.keys.none { it.startsWith("source:") }
    return copy(
        format = nativeMetadata?.format ?: CatalogItemFormat.UNKNOWN,
        country = nativeMetadata?.country,
        chapterCount = nativeChapterCount ?: chapterCount.takeIf { nativeProjection },
        volumeCount = nativeVolumeCount ?: volumeCount.takeIf { nativeProjection },
        title = nativeTitles.firstOrNull { it.sourceKey == "primary" }?.value ?: title,
        titles = nativeTitles.filterNot { it.sourceKey == "primary" }.associate { it.sourceKey to it.value },
        titleEvidence = nativeTitles,
        identityEvidence = sourceIdentityEvidence(),
        metadataEvidence = sourceMetadataEvidence(),
        tagEvidence = tagEvidence.filter { it.provider == provider && it.providerWorkId == providerId },
        externalIds = mapOf(provider to providerId),
        score = nativeScores.firstOrNull(),
        scores = nativeScores,
        tsuzukiRating = null,
        hasIdentityConflict = true,
        identityConflict = true,
    )
}

/**
 * For a newly verified search group with different declared chapter totals,
 * choose the most informative native record, not the largest numerical total.
 * An already consolidated identity remains the anchor; generic Discover merges
 * and unresolved or missing extents keep their existing ordering.
 */
private fun preferRichestCatalogCoverageRow(group: List<CatalogItem>): List<CatalogItem> {
    if (group.any { it.chapterCount?.let { count -> count > 0 } != true } ||
        group.map(CatalogItem::chapterCount).distinct().size < 2
    ) {
        return group
    }
    val representative = group.firstOrNull { row ->
        row.titles.keys.any { it.startsWith("source:") } &&
            row.identityEvidence.isNotEmpty()
    } ?: group.maxByOrNull(::catalogBibliographyCompleteness) ?: return group
    return listOf(representative) + group.filterNot { it === representative }
}

private fun catalogBibliographyCompleteness(item: CatalogItem): Int = listOf(
    !item.synopsis.isNullOrBlank(),
    !item.coverUrl.isNullOrBlank(),
    !item.bannerUrl.isNullOrBlank(),
    item.status != CatalogItemStatus.UNKNOWN,
    item.format != CatalogItemFormat.UNKNOWN,
    item.authors.any(String::isNotBlank),
    item.artists.any(String::isNotBlank),
    item.genres.any(String::isNotBlank),
    item.tags.any(String::isNotBlank),
    item.publishers.any(String::isNotBlank),
    item.magazines.any(String::isNotBlank),
    item.categories.any(String::isNotBlank),
    item.demographics.any(String::isNotBlank),
    item.country.knownCatalogOriginCode() != null,
    !item.startDate.isNullOrBlank(),
    !item.endDate.isNullOrBlank(),
    item.volumeCount?.let { it > 0 } == true,
).count { it }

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
            if (!candidate.hasIdentityConflict && !candidate.identityConflict) {
                candidate.identityEvidence.forEach { evidence ->
                    put(evidence.sourceProvider, evidence.sourceWorkId)
                    put(evidence.targetProvider, evidence.targetWorkId)
                }
            }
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
        tagEvidence = group.flatMap { it.tagEvidence }.distinct(),
        titleEvidence = group.flatMap(CatalogItem::sourceTitleEvidence).distinct(),
        identityEvidence = group.flatMap(CatalogItem::sourceIdentityEvidence).distinct(),
        metadataEvidence = group.flatMap(CatalogItem::sourceMetadataEvidence).distinct(),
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
            val shared = sharedById[item.provider to item.providerId]
                ?: item.identityKeys().firstNotNullOfOrNull { sharedById[it] }
            when {
                shared == null -> item
                shared.hasIdentityConflict || shared.identityConflict ->
                    item.withQuarantinedIdentity().copy(identityEvidence = shared.identityEvidence)
                else -> item.copy(
                    titles = shared.titles + item.titles,
                    format = if (item.format == CatalogItemFormat.UNKNOWN) shared.format else item.format,
                    country = item.country ?: shared.country,
                    titleEvidence = shared.titleEvidence,
                    identityEvidence = shared.identityEvidence,
                    metadataEvidence = shared.metadataEvidence,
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
    if (!hasIdentityConflict && !identityConflict) {
        addAll(evidenceIdentityKeys())
    }
}

private fun CatalogItem.hasDisconnectedIdentityEvidence(): Boolean {
    val nativeIdentity = provider to providerId
    if (
        nativeIdentity.first.isBlank() || nativeIdentity.second.isBlank() ||
        externalIds.any { (targetProvider, targetWorkId) ->
            targetProvider.isBlank() || targetWorkId.isBlank()
        }
    ) {
        return true
    }
    val isMergedProjection = titles.keys.any { it.startsWith("source:") }
    val edges = buildList {
        if (!isMergedProjection) {
            externalIds.forEach { (targetProvider, targetWorkId) ->
                add(nativeIdentity to (targetProvider to targetWorkId))
            }
        }
        identityEvidence.forEach { evidence ->
            add(
                (evidence.sourceProvider to evidence.sourceWorkId) to
                    (evidence.targetProvider to evidence.targetWorkId),
            )
        }
    }
    val identities = evidenceIdentityKeys()
    val reachable = mutableSetOf(nativeIdentity)
    var changed: Boolean
    do {
        changed = false
        edges.forEach { (source, target) ->
            if (source in reachable && reachable.add(target)) changed = true
            if (target in reachable && reachable.add(source)) changed = true
        }
    } while (changed)
    return identities.any { it !in reachable }
}

internal fun CatalogItem.sourceMetadataEvidence(): List<CatalogMetadataEvidence> = metadataEvidence.ifEmpty {
    if (identityConflict || hasIdentityConflict || titles.keys.any { it.startsWith("source:") }) {
        emptyList()
    } else if (provider.isNotBlank() && providerId.isNotBlank()) {
        listOf(
            CatalogMetadataEvidence(
                provider,
                providerId,
                format,
                country,
                chapterCount?.takeIf { it > 0 },
                volumeCount?.takeIf { it > 0 },
            ),
        )
    } else {
        emptyList()
    }
}

private fun CatalogItem.sourceIdentityEvidence(): List<CatalogIdentityEvidence> {
    if (hasIdentityConflict || identityConflict || titles.keys.any { it.startsWith("source:") }) {
        return identityEvidence.distinct()
    }
    if (provider.isBlank() || providerId.isBlank()) return identityEvidence.distinct()
    val knownIdentities = identityEvidence.flatMap { evidence ->
        listOf(
            evidence.sourceProvider to evidence.sourceWorkId,
            evidence.targetProvider to evidence.targetWorkId,
        )
    }.toSet()
    val additionalClaims = externalIds.mapNotNull { (targetProvider, targetWorkId) ->
        if (targetProvider.isBlank() || targetWorkId.isBlank()) return@mapNotNull null
        val identity = targetProvider to targetWorkId
        if (identity == (provider to providerId) || identity in knownIdentities) {
            null
        } else {
            CatalogIdentityEvidence(provider, providerId, targetProvider, targetWorkId)
        }
    }
    return (identityEvidence + additionalClaims).distinct()
}

private fun CatalogItem.sourceTitleEvidence(): List<CatalogTitleEvidence> = titleEvidence.ifEmpty {
    buildList {
        if (provider.isBlank() || providerId.isBlank() || title.isBlank()) return@buildList
        add(CatalogTitleEvidence(provider, providerId, "primary", title))
        if (!identityConflict && !hasIdentityConflict && titles.keys.none { it.startsWith("source:") }) {
            titles.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) {
                    add(CatalogTitleEvidence(provider, providerId, key, value))
                }
            }
        }
    }
}

/**
 * Returns internally consistent foreign-provider IDs, excluding the row's native identity.
 * Null means the row is quarantined or its provenance contains conflicting IDs.
 */
fun CatalogItem.safeExternalIdsOrNull(): Map<String, String>? {
    if (
        identityConflict || hasIdentityConflict ||
        knownCatalogOrigins().size > 1 ||
        hasDisconnectedIdentityEvidence() ||
        (identityEvidence.isEmpty() && titles.keys.any { it.startsWith("source:") && it != "source:$provider" })
    ) {
        return null
    }
    val grouped = evidenceIdentityKeys().groupBy({ it.first }, { it.second })
    if (grouped.values.any { values -> values.distinct().size != 1 }) return null
    return grouped.filterKeys { it != provider }.mapValues { (_, values) -> values.first() }
}

private fun CatalogItem.evidenceIdentityKeys(): Set<Pair<String, String>> = buildSet {
    add(provider to providerId)
    externalIds.forEach { (providerId, externalId) ->
        if (providerId.isNotBlank() && externalId.isNotBlank()) {
            add(providerId to externalId)
        }
    }
    identityEvidence.forEach { evidence ->
        add(evidence.sourceProvider to evidence.sourceWorkId)
        add(evidence.targetProvider to evidence.targetWorkId)
    }
    titleEvidence.forEach { evidence ->
        add(evidence.provider to evidence.providerWorkId)
    }
    metadataEvidence.forEach { evidence ->
        add(evidence.provider to evidence.providerWorkId)
    }
    tagEvidence.forEach { evidence ->
        add(evidence.provider to evidence.providerWorkId)
    }
}

// Private catalog metadata may be persisted with its provider provenance intact.
// Identity, edition and Reader authority are validated by their own independent contracts.
fun CatalogItem.allowsPersistentCatalogContent(): Boolean =
    provider.isNotBlank() && providerId.isNotBlank() && title.isNotBlank()

/** Rotate native catalogs within one relevance tier, preserving each provider's ranking. */
fun List<CatalogItem>.interleaveCatalogProviders(): List<CatalogItem> {
    if (size < 2 || all { it.provider == first().provider }) return this
    val queues = groupBy { it.provider }.values.map { it.iterator() }.toMutableList()
    return buildList(this.size) {
        while (queues.isNotEmpty()) {
            val remaining = queues.iterator()
            while (remaining.hasNext()) {
                val queue = remaining.next()
                add(queue.next())
                if (!queue.hasNext()) remaining.remove()
            }
        }
    }
}
