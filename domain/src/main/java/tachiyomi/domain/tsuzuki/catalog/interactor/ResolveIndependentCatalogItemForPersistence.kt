package tachiyomi.domain.tsuzuki.catalog.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.SearchCreatorAliasGroup
import tachiyomi.domain.tsuzuki.catalog.model.allowsPersistentCatalogContent
import tachiyomi.domain.tsuzuki.catalog.model.conflictsCatalogOrigin
import tachiyomi.domain.tsuzuki.catalog.model.conflictsVerifiedPublicationDate
import tachiyomi.domain.tsuzuki.catalog.model.contradictsCreatorRolesWithVerifiedAliases
import tachiyomi.domain.tsuzuki.catalog.model.hasDistinctPrimaryEdition
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability

/**
 * Resolves an AniList catalog identity through an exact independent provider before library
 * materialization, because AniList is bibliographic metadata rather than a Reader source.
 *
 * Only exact provider-published IDs are used. This interactor never searches by title. Private
 * catalog caches may retain AniList metadata with provenance; canonical reading authority remains
 * independently verified by the MangaALL reading contract.
 */
@Inject
class ResolveIndependentCatalogItemForPersistence(
    private val registry: IntegrationRegistry,
) {

    /**
     * Reuses exact provider details already fetched and verified by the current search flow.
     * The details are still checked against the requested provider ID and source metadata here;
     * callers cannot make an AniList crosswalk authoritative by passing an arbitrary row.
     */
    suspend fun execute(
        item: CatalogItem,
        searchEvidence: SearchDuplicateEvidence? = null,
    ): CatalogItem {
        if (
            !item.provider.equals(ANILIST_PROVIDER_ID, ignoreCase = true) &&
            item.allowsPersistentCatalogContent()
        ) {
            return item
        }

        registry.awaitReady()
        val fingerprint = registry.configurationFingerprint()
        val candidates = candidateIdentities(item)
        if (candidates.isEmpty()) {
            throw IllegalStateException(
                "No independently published provider identity is available for this catalog item",
            )
        }

        val providers = registry.metadataProviders(IntegrationCapability.METADATA_BASIC)
            .filterNot { it.integrationId.value.equals(ANILIST_PROVIDER_ID, ignoreCase = true) }
            .groupBy { it.integrationId.value }
        requireCurrentConfiguration(fingerprint)
        val reusableDetails = searchEvidence
            ?.takeIf { it.configurationFingerprint == fingerprint }
            ?.details
            .orEmpty()
        val verifiedCreatorAliases = searchEvidence
            ?.takeIf { it.configurationFingerprint == fingerprint }
            ?.creatorAliases
            .orEmpty()
        var conflictingIndependentDetails = false
        val resolved = candidates.mapNotNull { candidate ->
            requireCurrentConfiguration(fingerprint)
            val provider = providers[candidate.provider]?.singleOrNull() ?: return@mapNotNull null
            val cachedMatches = reusableDetails.values.filter {
                it.provider == candidate.provider && it.providerId == candidate.externalId
            }
            if (cachedMatches.size > 1) {
                conflictingIndependentDetails = true
                return@mapNotNull null
            }
            val cached = cachedMatches.singleOrNull()
            if (cached != null) {
                requireCurrentConfiguration(fingerprint)
                if (!isVerifiedIndependentDetail(item, candidate, cached, verifiedCreatorAliases)) {
                    conflictingIndependentDetails = true
                    return@mapNotNull null
                }
                return@mapNotNull cached
            }
            val result = try {
                provider.getDetails(candidate.externalId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return@mapNotNull null
            }
            val error = result.exceptionOrNull()
            if (error is CancellationException || error is Error) throw error
            requireCurrentConfiguration(fingerprint)
            val details = result.getOrNull() ?: return@mapNotNull null
            if (!isVerifiedIndependentDetail(item, candidate, details, verifiedCreatorAliases)) {
                conflictingIndependentDetails = true
                return@mapNotNull null
            }
            details
        }

        requireCurrentConfiguration(fingerprint)
        if (conflictingIndependentDetails) {
            throw IllegalStateException("Independent catalog details conflict with the requested identity")
        }
        if (resolved.isEmpty()) {
            throw IllegalStateException("No enabled independent metadata provider verified this catalog identity")
        }

        if (resolved.size == 1) return resolved.single()

        // Multiple independent details may be combined only when their own provider-published
        // identity evidence connects them. The AniList source claim is deliberately not a bridge.
        val merged = mergeCatalogItemsByVerifiedIdentity(resolved, rejectPublicationConflicts = true)
        val single = merged.singleOrNull()
        if (
            single != null &&
            single.allowsPersistentCatalogContent() &&
            single.safeExternalIdsOrNull() != null
        ) {
            return single
        }
        throw IllegalStateException("Independent providers returned identities that could not be reconciled safely")
    }

    private fun requireCurrentConfiguration(fingerprint: String) {
        if (registry.configurationFingerprint() != fingerprint) {
            throw CancellationException("Catalog integration configuration changed")
        }
    }

    private fun candidateIdentities(item: CatalogItem): List<ProviderWorkIdentity> {
        if (item.provider.equals(ANILIST_PROVIDER_ID, ignoreCase = true)) {
            val safeIds = item.safeExternalIdsOrNull() ?: return emptyList()
            val claims = item.identityEvidence.filter { evidence ->
                evidence.sourceProvider.equals(ANILIST_PROVIDER_ID, ignoreCase = true) &&
                    evidence.sourceWorkId == item.providerId &&
                    !evidence.targetProvider.equals(ANILIST_PROVIDER_ID, ignoreCase = true)
            }
            if (claims.isEmpty() || claims.any { safeIds[it.targetProvider] != it.targetWorkId }) {
                return emptyList()
            }
            return claims
                .map { ProviderWorkIdentity(it.targetProvider, it.targetWorkId) }
                .distinct()
                .sortedWith(providerIdentityOrder())
        }

        val candidates = buildList {
            if (item.provider.isNotBlank() && item.providerId.isNotBlank()) {
                add(ProviderWorkIdentity(item.provider, item.providerId))
            }
            // A contaminated merged row may still carry independent-to-independent edges.
            // Never use an AniList-origin edge as a fallback identity bridge.
            item.identityEvidence
                .filter { evidence ->
                    !evidence.sourceProvider.equals(ANILIST_PROVIDER_ID, ignoreCase = true) &&
                        !evidence.targetProvider.equals(ANILIST_PROVIDER_ID, ignoreCase = true)
                }
                .forEach { evidence ->
                    add(ProviderWorkIdentity(evidence.targetProvider, evidence.targetWorkId))
                }
        }
        return candidates.distinct().sortedWith(
            compareBy<ProviderWorkIdentity>(
                { if (it.provider == item.provider && it.externalId == item.providerId) 0 else 1 },
                { providerPriority(it.provider) },
                ProviderWorkIdentity::provider,
                ProviderWorkIdentity::externalId,
            ),
        )
    }

    private fun isVerifiedIndependentDetail(
        source: CatalogItem,
        requested: ProviderWorkIdentity,
        details: CatalogItem,
        verifiedCreatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>>,
    ): Boolean {
        if (
            details.provider != requested.provider ||
            details.providerId != requested.externalId ||
            details.title.isBlank() ||
            !details.allowsPersistentCatalogContent()
        ) {
            return false
        }
        val detailIds = details.safeExternalIdsOrNull() ?: return false
        if (
            source.format != CatalogItemFormat.UNKNOWN &&
            details.format != CatalogItemFormat.UNKNOWN &&
            source.format != details.format
        ) {
            return false
        }

        if (conflictsCatalogOrigin(source, details) || conflictsVerifiedPublicationDate(source, details) ||
            contradictsCreatorRolesWithVerifiedAliases(source, details, verifiedCreatorAliases) ||
            hasDistinctPrimaryEdition(source, details)
        ) {
            return false
        }

        val sourceIds = source.safeExternalIdsOrNull().orEmpty()
        if (sourceIds.any { (provider, externalId) ->
                detailIds[provider]?.let { it != externalId } == true
            }
        ) {
            return false
        }

        val expectedAniListId = when {
            source.provider.equals(ANILIST_PROVIDER_ID, ignoreCase = true) -> source.providerId
            else -> source.identityEvidence.firstOrNull { evidence ->
                evidence.sourceProvider == source.provider &&
                    evidence.sourceWorkId == source.providerId &&
                    evidence.targetProvider.equals(ANILIST_PROVIDER_ID, ignoreCase = true)
            }?.targetWorkId
        }
        if (
            expectedAniListId != null &&
            detailIds[ANILIST_PROVIDER_ID]?.let { it != expectedAniListId } == true
        ) {
            return false
        }
        return true
    }

    private fun providerIdentityOrder() = compareBy<ProviderWorkIdentity>(
        { providerPriority(it.provider) },
        ProviderWorkIdentity::provider,
        ProviderWorkIdentity::externalId,
    )

    private fun providerPriority(provider: String): Int =
        PREFERRED_PROVIDER_ORDER.indexOf(provider).takeIf { it >= 0 } ?: Int.MAX_VALUE

    private data class ProviderWorkIdentity(
        val provider: String,
        val externalId: String,
    )

    private companion object {
        const val ANILIST_PROVIDER_ID = "anilist"
        val PREFERRED_PROVIDER_ORDER = listOf("mal", "kitsu", "mangaupdates", "bangumi", "shikimori", "hikka")
    }
}
