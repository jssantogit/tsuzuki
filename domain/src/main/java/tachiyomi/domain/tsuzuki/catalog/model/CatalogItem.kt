package tachiyomi.domain.tsuzuki.catalog.model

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
    val tagEvidence: List<CatalogTagEvidence> = emptyList(),
    /** Conflicting identity component: do not use this row for cross-provider binding. */
    val identityConflict: Boolean = false,
    val titleEvidence: List<CatalogTitleEvidence> = emptyList(),
    val identityEvidence: List<CatalogIdentityEvidence> = emptyList(),
    val metadataEvidence: List<CatalogMetadataEvidence> = emptyList(),
)

/** Provider-native format and origin evidence retained when metadata is harmonized. */
data class CatalogMetadataEvidence(
    val provider: String,
    val providerWorkId: String,
    val format: CatalogItemFormat,
    val country: String?,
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
        val connectedProviders = identityKeys().map { it.first }.toSet()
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
    val safeExternalIds = safeExternalIdsOrNull()
    val hasUnattributedMergedAliases = titleEvidence.isEmpty() && titles.keys.any { it.startsWith("source:") }
    val displayTitles = when {
        safeExternalIds == null && titleEvidence.isNotEmpty() -> titleEvidence.filter {
            it.provider == provider && it.providerWorkId == providerId && it.sourceKey != "primary"
        }.associate { it.sourceKey to it.value }
        safeExternalIds == null || hasUnattributedMergedAliases -> emptyMap()
        else -> titles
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
    return preferred ?: title
}

/**
 * Collapses catalog rows only when they share an exact provider/external-id identity.
 *
 * A cross-provider collapse therefore requires a provider-published mapping in [CatalogItem.externalIds] or retained [CatalogItem.identityEvidence].
 * Equal titles alone are intentionally never enough.
 */
fun mergeCatalogItemsByVerifiedIdentity(items: List<CatalogItem>): List<CatalogItem> {
    return catalogIdentityComponents(items).flatMap { group ->
        if (group.hasIdentityConflict()) {
            val componentEvidence = group.flatMap(CatalogItem::sourceIdentityEvidence).distinct()
            group.map { it.quarantineIdentity(componentEvidence) }
        } else {
            listOf(mergeVerifiedComponent(group))
        }
    }
}

private fun catalogIdentityComponents(items: List<CatalogItem>): List<List<CatalogItem>> {
    val groups = mutableListOf<MutableList<CatalogItem>>()

    items.forEach { item ->
        val itemKeys = item.identityKeys()
        val matching = groups.withIndex()
            .filter { (_, group) ->
                group.any { existing -> existing.identityKeys().any(itemKeys::contains) }
            }
            .map { it.index }

        if (matching.isEmpty()) {
            groups += mutableListOf(item)
        } else {
            val targetIndex = matching.first()
            val target = groups[targetIndex]
            target += item
            matching.drop(1).sortedDescending().forEach { index ->
                target += groups[index]
                groups.removeAt(index)
            }
        }
    }

    return groups
}

private fun List<CatalogItem>.hasIdentityConflict(): Boolean =
    any { it.identityConflict || it.hasDisconnectedIdentityEvidence() } ||
        flatMap { it.identityKeys() }.groupBy({ it.first }, { it.second })
            .values.any { ids -> ids.distinct().size > 1 }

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
    val identities = identityKeys()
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

private fun CatalogItem.quarantineIdentity(
    componentIdentityEvidence: List<CatalogIdentityEvidence> = sourceIdentityEvidence(),
): CatalogItem {
    val nativeTitleEvidence = sourceTitleEvidence().filter {
        it.provider == provider && it.providerWorkId == providerId
    }
    val nativePrimary = nativeTitleEvidence.firstOrNull { it.sourceKey == "primary" }?.value ?: title
    val nativeTitles = nativeTitleEvidence
        .filterNot { it.sourceKey == "primary" }
        .associate { it.sourceKey to it.value }
    val nativeMetadata = sourceMetadataEvidence().firstOrNull {
        it.provider == provider && it.providerWorkId == providerId
    }
    val quarantined = copy(
        title = nativePrimary,
        titles = nativeTitles,
        format = nativeMetadata?.format ?: CatalogItemFormat.UNKNOWN,
        country = nativeMetadata?.country,
        externalIds = emptyMap(),
        identityConflict = true,
        titleEvidence = nativeTitleEvidence,
        identityEvidence = componentIdentityEvidence,
        metadataEvidence = sourceMetadataEvidence(),
    )
    return quarantined.copy(score = quarantined.safeScores().firstOrNull())
}

private fun CatalogItem.sourceMetadataEvidence(): List<CatalogMetadataEvidence> = metadataEvidence.ifEmpty {
    if (identityConflict || titles.keys.any { it.startsWith("source:") }) {
        emptyList()
    } else {
        listOf(CatalogMetadataEvidence(provider, providerId, format, country))
    }
}

private fun CatalogItem.sourceIdentityEvidence(): List<CatalogIdentityEvidence> {
    if (titles.keys.any { it.startsWith("source:") }) {
        return identityEvidence.distinct()
    }
    val knownIdentities = identityEvidence.flatMap { evidence ->
        listOf(
            evidence.sourceProvider to evidence.sourceWorkId,
            evidence.targetProvider to evidence.targetWorkId,
        )
    }.toSet()
    val additionalClaims = externalIds.mapNotNull { (targetProvider, targetWorkId) ->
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
        add(CatalogTitleEvidence(provider, providerId, "primary", title))
        if (!identityConflict && titles.keys.none { it.startsWith("source:") }) {
            titles.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) {
                    add(CatalogTitleEvidence(provider, providerId, key, value))
                }
            }
        }
    }
}

private fun mergeVerifiedComponent(group: List<CatalogItem>): CatalogItem {
    val representative = group.first()
    val scores = group
        .flatMap { candidate ->
            candidate.scores.ifEmpty { listOfNotNull(candidate.score) }
        }
        .distinctBy(CatalogScore::provider)
    val externalIds = buildMap {
        group.forEach { candidate ->
            put(candidate.provider, candidate.providerId)
            putAll(candidate.externalIds)
            candidate.identityEvidence.forEach { evidence ->
                put(evidence.sourceProvider, evidence.sourceWorkId)
                put(evidence.targetProvider, evidence.targetWorkId)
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
    return representative.copy(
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
    val components = catalogIdentityComponents(sections.flatten())
    val conflictedComponents = components.filter { it.hasIdentityConflict() }
    val conflictedKeys = conflictedComponents.flatMap { group ->
        group.flatMap(CatalogItem::identityKeys)
    }.toSet()
    val conflictEvidenceByKey = buildMap<Pair<String, String>, List<CatalogIdentityEvidence>> {
        conflictedComponents.forEach { group ->
            val evidence = group.flatMap(CatalogItem::sourceIdentityEvidence).distinct()
            group.flatMap(CatalogItem::identityKeys).forEach { key -> put(key, evidence) }
        }
    }
    val sharedById = buildMap {
        components.filterNot { it.hasIdentityConflict() }.forEach { group ->
            val item = mergeVerifiedComponent(group)
            item.identityKeys().forEach { key -> put(key, item) }
        }
    }
    return sections.map { rows ->
        rows.map itemMap@{ item ->
            val conflictEvidence = item.identityKeys()
                .firstNotNullOfOrNull { key -> conflictEvidenceByKey[key] }
            if (conflictEvidence != null || item.identityKeys().any(conflictedKeys::contains)) {
                return@itemMap item.quarantineIdentity(conflictEvidence ?: item.sourceIdentityEvidence())
            }
            val shared = item.identityKeys().firstNotNullOfOrNull { sharedById[it] }
            if (shared == null) {
                item
            } else {
                item.copy(
                    titles = shared.titles + item.titles,
                    format = if (item.format == CatalogItemFormat.UNKNOWN) shared.format else item.format,
                    country = item.country ?: shared.country,
                    titleEvidence = (item.sourceTitleEvidence() + shared.titleEvidence).distinct(),
                    identityEvidence = (item.sourceIdentityEvidence() + shared.identityEvidence).distinct(),
                    metadataEvidence = (item.sourceMetadataEvidence() + shared.metadataEvidence).distinct(),
                )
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
        identityConflict ||
        hasDisconnectedIdentityEvidence() ||
        (identityEvidence.isEmpty() && titles.keys.any { it.startsWith("source:") })
    ) {
        return null
    }
    val grouped = identityKeys().groupBy({ it.first }, { it.second })
    if (grouped.values.any { values -> values.distinct().size != 1 }) return null
    return grouped.filterKeys { it != provider }.mapValues { (_, values) -> values.first() }
}

private fun CatalogItem.identityKeys(): Set<Pair<String, String>> = buildSet {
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

// Retention is separate from permission to fetch or display public metadata.
// A foreign target ID alone is not evidence that its target provider supplied the data.
fun CatalogItem.allowsPersistentCatalogContent(): Boolean =
    !provider.isAniListSource() &&
        titleEvidence.none { it.provider.isAniListSource() } &&
        metadataEvidence.none { it.provider.isAniListSource() } &&
        tagEvidence.none { it.provider.isAniListSource() } &&
        identityEvidence.none { it.sourceProvider.isAniListSource() } &&
        score?.provider?.isAniListSource() != true &&
        scores.none { it.provider.isAniListSource() } &&
        tsuzukiRating?.sources.orEmpty().none { it.providerId.isAniListSource() } &&
        titles.keys.none { it.equals("source:anilist", ignoreCase = true) }

private fun String.isAniListSource(): Boolean = equals("anilist", ignoreCase = true)
