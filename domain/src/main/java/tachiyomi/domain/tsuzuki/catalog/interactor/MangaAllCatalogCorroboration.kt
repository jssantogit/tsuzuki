package tachiyomi.domain.tsuzuki.catalog.interactor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.verifiedCatalogCreatorAliasGroups

/** Research evidence bound to one locked owner and its current credits. */
class MangaAllCatalogCorroboration internal constructor(
    private val owner: CatalogItem?,
    val outcomes: Map<String, String>,
    private val aliasesByCredit: Map<String, Set<String>>,
) {
    val aliasCount: Int get() = aliasesByCredit.values.flatten().distinct().size

    fun aliasesFor(
        metadata: ResolvedMetadata,
        verifiedIds: Map<IntegrationId, String>,
    ): Set<String> {
        val locked = owner ?: return emptySet()
        val id = IntegrationId(locked.provider)
        if (verifiedIds[id] != locked.providerId || metadata.externalIds[id] != locked.providerId) {
            return emptySet()
        }
        fun matches(field: ProvenancedMetadata<List<String>>?, names: List<String>): Boolean =
            if (names.isEmpty()) {
                field == null
            } else {
                field != null && field.providerId == id && field.externalId == locked.providerId &&
                    field.value.toSet() == names.toSet()
            }
        if (!matches(metadata.authors, locked.authors) || !matches(metadata.artists, locked.artists)) {
            return emptySet()
        }
        return aliasesByCredit.values.flatten().toSet()
    }

    fun expandGroups(groups: List<Set<String>>): List<Set<String>> {
        val expanded = groups.map { group ->
            group + group.flatMap { key -> aliasesByCredit[key].orEmpty().map(::mangaAllCatalogCreatorKey) }
        }
        return expanded.takeIf { rows -> rows.flatten().distinct().size == rows.sumOf { it.size } } ?: groups
    }
}

/**
 * Search each independent catalog separately. A title match alone cannot
 * donate aliases, create external IDs or authorize a reading edition.
 */
class ResolveMangaAllCatalogCorroboration(
    private val registry: IntegrationRegistry,
) {
    suspend fun execute(
        locked: MangaAllCatalogIdentityResult,
        title: String,
        format: CatalogItemFormat,
        ownerProvider: String,
    ): MangaAllCatalogCorroboration = coroutineScope {
        registry.awaitReady()
        val resolver = ResolveMangaAllIndependentCatalogIdentity(registry)
        val providers = registry.searchProviders().map { it.integrationId.value }
            .filterNot { it.startsWith("app.tsuzuki.mangaall") }.distinct().sorted()
        val owner = locked.identity?.takeIf { it.provider == ownerProvider && it.format == format }
        val results = providers.filterNot { it == ownerProvider }.map { provider ->
            async {
                provider to resolver.execute(title, format, onlyCatalog = provider)
            }
        }.awaitAll().toMap()
        val outcomes = results.mapValues { (_, result) ->
            if (result.status == MangaAllCatalogIdentityStatus.RESOLVED) "UNLINKED" else result.status.name
        }.toMutableMap()
        outcomes[ownerProvider] = if (owner == null) "OWNER_UNVERIFIED" else "LOCKED_OWNER"
        if (owner == null) return@coroutineScope MangaAllCatalogCorroboration(null, outcomes, emptyMap())

        fun keys(item: CatalogItem) = item.externalIds + (item.provider to item.providerId)
        val ownerKeys = keys(owner)
        val linked = mutableListOf<CatalogItem>()
        var conflict = false
        for ((provider, result) in results) {
            val peer = result.identity ?: continue
            val peerKeys = keys(peer)
            val shared = peerKeys.keys intersect ownerKeys.keys
            if (shared.none { peerKeys[it] == ownerKeys[it] }) continue
            if (shared.any { peerKeys[it] != ownerKeys[it] }) {
                outcomes[provider] = "CROSSWALK_CONFLICT"
                conflict = true
            } else {
                linked += peer
                outcomes[provider] = "LINKED"
            }
        }
        val combined = (listOf(owner) + linked).flatMap { keys(it).entries }
        if (combined.groupBy({ it.key }, { it.value }).values.any { it.distinct().size > 1 }) conflict = true
        if (conflict) {
            linked.forEach { outcomes[it.provider] = "CROSSWALK_CONFLICT" }
            return@coroutineScope MangaAllCatalogCorroboration(owner, outcomes, emptyMap())
        }

        val ownerGroups = creditGroups(owner)
        val donated = mutableMapOf<String, MutableSet<String>>()
        val peers = linked.map { peer -> async { creditGroups(peer) } }.awaitAll()
        for (groups in peers) {
            for (credit in ownerGroups) {
                val matches = groups.filter { it.role == credit.role && it.keys.any(credit.keys::contains) }
                val match = matches.singleOrNull() ?: continue
                val reverse = ownerGroups.filter { it.role == match.role && it.keys.any(match.keys::contains) }
                if (reverse.size != 1) continue
                val names = match.names.filter { mangaAllCatalogCreatorKey(it) !in credit.keys }
                donated.getOrPut(mangaAllCatalogCreatorKey(credit.credited)) { mutableSetOf() }.addAll(names)
            }
        }
        val anchors = ownerGroups.groupBy { mangaAllCatalogCreatorKey(it.credited) }
        val safe = donated.mapValues { (anchor, names) ->
            names.filter { name ->
                val key = mangaAllCatalogCreatorKey(name)
                key.isNotBlank() &&
                    anchors.none { (other, rows) -> other != anchor && rows.any { key in it.keys } } &&
                    donated.none { (other, values) ->
                        other != anchor && values.any { mangaAllCatalogCreatorKey(it) == key }
                    }
            }.toSet()
        }.filterValues { it.isNotEmpty() }
        MangaAllCatalogCorroboration(owner, outcomes.toMap(), safe)
    }

    private data class CreditGroup(val role: CreatorCreditRole, val credited: String, val names: Set<String>) {
        val keys = names.map(::mangaAllCatalogCreatorKey).filter(String::isNotBlank).toSet()
    }

    private suspend fun creditGroups(item: CatalogItem): List<CreditGroup> {
        val credits = item.authors.map { CreatorCreditRole.AUTHOR to it } +
            item.artists.map { CreatorCreditRole.ARTIST to it }
        if (credits.size > 32) return emptyList()
        val provider = registry.metadataProviders().singleOrNull { it.integrationId.value == item.provider }
            as? CreatorAliasProvider
        val evidence = if (provider == null) {
            emptyList()
        } else {
            try {
                withTimeoutOrNull(8_000L) {
                    val result = provider.creatorAliases(item.providerId)
                    val error = result.exceptionOrNull()
                    if (error is CancellationException) throw error
                    result.getOrNull().orEmpty()
                }.orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
        }
        val people = verifiedCatalogCreatorAliasGroups(item.providerId, credits, evidence)
        return credits.distinct().map { (role, name) ->
            val key = mangaAllCatalogCreatorKey(name)
            val person = people.singleOrNull { group ->
                group.credits.any { (creditRole, credited) ->
                    creditRole == role && mangaAllCatalogCreatorKey(credited) == key
                }
            }
            CreditGroup(role, name, setOf(name) + person?.names.orEmpty())
        }
    }
}
