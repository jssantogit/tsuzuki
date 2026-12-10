package tachiyomi.domain.tsuzuki.provider.reading

/**
 * Round-robin only among already corroborated source families. This affects
 * collection order, never identity, binding selection or Reader authority.
 */
internal fun balanceWorkSources(sources: List<ProviderWorkSourceAssessment>): List<ProviderWorkSourceAssessment> {
    val families = sources.distinctBy { it.ref }.groupBy { source ->
        MangaAllReadingIdentity.sourceId(source.ref) ?: source.ref.providerId.value
    }.values
    return buildList {
        val count = families.maxOfOrNull { it.size } ?: 0
        for (index in 0 until count) {
            families.forEach { family -> family.getOrNull(index)?.let(::add) }
        }
    }
}
