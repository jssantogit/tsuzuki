package tachiyomi.domain.tsuzuki.provider.reading

import kotlinx.coroutines.CancellationException
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository

/**
 * Select consented source-observed title spellings for Provider lookup.
 * Names are search hints, never an attestation of work/edition identity.
 */
internal suspend fun providerTitleLookupQueries(
    canonicalTitleId: String,
    primaryTitle: String,
    observations: TitleNameObservationRepository?,
    integrations: IntegrationRegistry?,
    maxVariants: Int = DEFAULT_PROVIDER_QUERY_VARIANTS,
): List<String> {
    require(maxVariants in 1..MANGAALL_QUERY_VARIANTS)
    val variants = buildList {
        add(primaryTitle.trim())
        if (observations != null && integrations != null) {
            val observed = try {
                integrations.awaitReady()
                observations.getByTitle(canonicalTitleId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            observed.asSequence()
                .filter { observation ->
                    integrations.isGlobalCapabilityActive(
                        IntegrationId(observation.provider),
                        IntegrationCapability.METADATA_BASIC,
                    )
                }
                .sortedBy { queryNamePriority(it.sourceKey) }
                .map { it.value.trim() }
                .filter { it.isNotBlank() && it.length <= MAX_QUERY_CHARS }
                .forEach { add(it) }
        }
    }
    return variants
        .filter { it.isNotBlank() && it.length <= MAX_QUERY_CHARS }
        .distinctBy { it.lowercase().replace(Regex("\\s+"), " ") }
        .take(maxVariants)
}

// Different catalogs publish the same language using different field keys.
// Keep all consented names eligible; prioritize the most useful documented aliases
// before the bounded lookup budget is exhausted.
private fun queryNamePriority(rawKey: String): Int = when (rawKey.trim().lowercase().replace('-', '_')) {
    "en", "english", "en_us", "en_gb" -> 0
    "romaji", "romanized", "en_jp", "ja_latn", "ja_romaji" -> 1
    else -> 2
}

internal const val DEFAULT_PROVIDER_QUERY_VARIANTS = 3
internal const val MANGAALL_QUERY_VARIANTS = 6
private const val MAX_QUERY_CHARS = 1024
