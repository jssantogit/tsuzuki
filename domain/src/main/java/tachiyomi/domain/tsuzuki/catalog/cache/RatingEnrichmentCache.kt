package tachiyomi.domain.tsuzuki.catalog.cache

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.knownCatalogOriginCode
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import java.util.LinkedHashMap

@SingleIn(AppScope::class)
class RatingEnrichmentCache private constructor(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val positiveTtlMillis: Long,
    private val negativeTtlMillis: Long,
    private val maxEntries: Int,
    @Suppress("UNUSED_PARAMETER") constructorMarker: Unit,
) {

    internal constructor(
        scope: CoroutineScope,
        clock: () -> Long,
        positiveTtlMillis: Long,
        negativeTtlMillis: Long,
        maxEntries: Int,
    ) : this(
        scope = scope,
        clock = clock,
        positiveTtlMillis = positiveTtlMillis,
        negativeTtlMillis = negativeTtlMillis,
        maxEntries = maxEntries,
        constructorMarker = Unit,
    )

    constructor(scope: CoroutineScope) : this(
        scope = scope,
        clock = { System.currentTimeMillis() },
        positiveTtlMillis = DEFAULT_POSITIVE_TTL_MILLIS,
        negativeTtlMillis = DEFAULT_NEGATIVE_TTL_MILLIS,
        maxEntries = DEFAULT_MAX_ENTRIES,
        constructorMarker = Unit,
    )

    @Inject
    constructor() : this(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        clock = { System.currentTimeMillis() },
        positiveTtlMillis = DEFAULT_POSITIVE_TTL_MILLIS,
        negativeTtlMillis = DEFAULT_NEGATIVE_TTL_MILLIS,
        maxEntries = DEFAULT_MAX_ENTRIES,
        constructorMarker = Unit,
    )

    private data class ItemIdentity(
        val provider: String,
        val providerId: String,
        val externalIds: List<Pair<String, String>>,
        val title: String,
        val titles: List<Pair<String, String>>,
        val authors: List<String>,
        val artists: List<String>,
        val startDate: String?,
        val endDate: String?,
        val format: String,
        val country: String?,
        val attestedOrigin: String?,
        val hasIdentityConflict: Boolean,
    )

    private data class ProviderItemKey(
        val providerId: String,
        val configurationFingerprint: String,
        val item: ItemIdentity,
    )

    private data class Entry<T>(
        val value: T,
        val expiresAt: Long,
    )

    private data class InFlight<T>(
        val deferred: CompletableDeferred<Result<T>>,
        var waiters: Int = 1,
        var job: Job? = null,
    )

    private data class CorroboratedKey(
        val identities: Map<String, String>,
        val configurationFingerprint: String,
        val providerId: String,
        val publicationOrigin: String?,
    )

    private data class DetailKey(
        val identities: Map<String, String>,
        val configurationFingerprint: String,
        val publicationOrigin: String?,
    )

    private data class TransferAnchor(val identities: Map<String, String>, val configurationFingerprint: String)

    private val blockedTransfers = MutableStateFlow<Map<TransferAnchor, Long>>(emptyMap())
    private val detailEntries = MutableStateFlow<Map<DetailKey, Entry<List<CatalogScore>>>>(emptyMap())
    private val corroboratedRevision = MutableStateFlow(0L)
    val corroboratedRatingChanges = corroboratedRevision.asStateFlow()
    private val detailRevision = MutableStateFlow(0L)
    val detailRatingChanges = detailRevision.asStateFlow()

    private val mutex = Mutex()
    private val corroboratedEntries = LinkedHashMap<CorroboratedKey, Entry<CatalogRatingMatch>>(16, 0.75f, true)
    private val identityEntries = LinkedHashMap<ProviderItemKey, Entry<Map<String, String>>>(16, 0.75f, true)
    private val ratingEntries = LinkedHashMap<ProviderItemKey, Entry<CatalogRatingMatch?>>(16, 0.75f, true)
    private val identityInFlight =
        mutableMapOf<ProviderItemKey, InFlight<Map<String, String>>>()
    private val ratingInFlight =
        mutableMapOf<ProviderItemKey, InFlight<CatalogRatingMatch?>>()

    suspend fun resolveExternalIds(
        item: CatalogItem,
        provider: RatingsProvider,
        configurationFingerprint: String,
    ): Result<Map<String, String>> {
        if (item.safeExternalIdsOrNull() == null) return Result.success(emptyMap())
        knownExternalId(item, provider)?.let { externalId ->
            return Result.success(mapOf(provider.integrationId.value to externalId))
        }

        val key = key(item, provider, configurationFingerprint)
        val flight = mutex.withLock {
            identityEntries[key]
                ?.takeIf { it.expiresAt > clock() }
                ?.let { return Result.success(it.value) }
            identityEntries.remove(key)

            identityInFlight[key]?.also { it.waiters++ }
                ?: InFlight<Map<String, String>>(
                    deferred = CompletableDeferred(),
                ).also { created ->
                    identityInFlight[key] = created
                    // Associate the worker before releasing the flight registration lock.
                    created.job = scope.launch(start = CoroutineStart.LAZY) {
                        val result = try {
                            provider.resolveExternalIds(item)
                        } catch (error: Throwable) {
                            Result.failure(error)
                        }
                        mutex.withLock {
                            if (identityInFlight[key] === created) {
                                identityInFlight.remove(key)
                                result.getOrNull()?.let { value ->
                                    identityEntries[key] = Entry(
                                        value = value,
                                        expiresAt = clock() + ttlFor(value.isNotEmpty()),
                                    )
                                    trimToLimit(identityEntries)
                                }
                                created.deferred.complete(result)
                            }
                        }
                    }.also { job ->
                        job.invokeOnCompletion { cause ->
                            if (cause != null) created.deferred.complete(Result.failure(cause))
                        }
                    }
                }
        }
        // Any waiter may start the same lazy job; start is idempotent.
        flight.job?.start()

        return awaitFlight(key, flight, identityInFlight)
    }

    suspend fun ratingFor(
        item: CatalogItem,
        provider: RatingsProvider,
        configurationFingerprint: String,
    ): Result<CatalogRatingMatch?> {
        if (item.safeExternalIdsOrNull() == null) return Result.success(null)
        // Exact native IDs are independent of display titles, aliases and other providers.
        // Corroborated matches still require the full bibliographic context.
        val exactId = knownExternalId(item, provider)
        val keyItem = if (exactId != null && !item.hasIdentityConflict) {
            CatalogItem(provider = provider.integrationId.value, providerId = exactId, title = "")
        } else {
            item
        }
        val key = key(keyItem, provider, configurationFingerprint)
        val flight = mutex.withLock {
            ratingEntries[key]
                ?.takeIf { it.expiresAt > clock() }
                ?.let { return Result.success(it.value) }
            ratingEntries.remove(key)

            ratingInFlight[key]?.also { it.waiters++ }
                ?: InFlight<CatalogRatingMatch?>(
                    deferred = CompletableDeferred(),
                ).also { created ->
                    ratingInFlight[key] = created
                    // Associate the worker before releasing the flight registration lock.
                    created.job = scope.launch(start = CoroutineStart.LAZY) {
                        val result = try {
                            provider.ratingFor(item)
                        } catch (error: Throwable) {
                            Result.failure(error)
                        }
                        mutex.withLock {
                            if (ratingInFlight[key] === created) {
                                ratingInFlight.remove(key)
                                val value = result.getOrNull()
                                val cacheable = value == null || (
                                    value.rating.providerId == provider.integrationId.value &&
                                        value.externalId.isNotBlank() &&
                                        (exactId == null || (value.verifiedIdentity && value.externalId == exactId))
                                    )
                                if (result.isSuccess && cacheable) {
                                    ratingEntries[key] = Entry(
                                        value = value,
                                        expiresAt = clock() + ttlFor(value != null),
                                    )
                                    trimToLimit(ratingEntries)
                                }
                                created.deferred.complete(result)
                            }
                        }
                    }.also { job ->
                        job.invokeOnCompletion { cause ->
                            if (cause != null) created.deferred.complete(Result.failure(cause))
                        }
                    }
                }
        }
        // Any waiter may start the same lazy job; start is idempotent.
        flight.job?.start()

        return awaitFlight(key, flight, ratingInFlight)
    }

    /**
     * Transfer only completed rating-only observations, never inferred identity links.
     * A different or ambiguous verified anchor set must independently corroborate the work.
     */
    suspend fun rememberCorroborated(
        item: CatalogItem,
        matches: List<CatalogRatingMatch>,
        configurationFingerprint: String,
    ) {
        if (item.safeExternalIdsOrNull() == null) return
        val identities = item.externalIds + (item.provider to item.providerId)
        if (identities.any { (provider, id) -> provider.isBlank() || id.isBlank() }) return
        if (item.externalIds[item.provider]?.let { it != item.providerId } == true) return
        mutex.withLock {
            if (transferBlocked(identities, configurationFingerprint)) return@withLock
            var changed = false
            matches.filter { match ->
                !match.verifiedIdentity && match.externalId.isNotBlank() &&
                    match.rating.providerId.isNotBlank() && match.rating.providerId !in identities
            }.forEach { match ->
                val key = CorroboratedKey(
                    identities,
                    configurationFingerprint,
                    match.rating.providerId,
                    item.knownCatalogOriginCode(),
                )
                val previous = corroboratedEntries[key]
                changed = changed || previous == null || previous.value != match || previous.expiresAt <= clock()
                corroboratedEntries[key] = Entry(match, clock() + positiveTtlMillis)
            }
            trimToLimit(corroboratedEntries)
            if (changed) corroboratedRevision.value++
        }
    }

    suspend fun corroboratedFor(
        identities: Map<String, String>,
        providerId: String,
        configurationFingerprint: String,
        publicationOrigin: String? = null,
    ): CatalogRatingMatch? {
        if (identities.isEmpty() || providerId in identities) return null
        val key = CorroboratedKey(
            identities,
            configurationFingerprint,
            providerId,
            publicationOrigin.knownCatalogOriginCode(),
        )
        return mutex.withLock {
            if (transferBlocked(identities, configurationFingerprint)) return@withLock null
            val entry = corroboratedEntries[key]
            if (entry != null && entry.expiresAt > clock()) {
                entry.value
            } else {
                corroboratedEntries.remove(key)
                null
            }
        }
    }

    /** A completed detail resolution can replace, including clear, a visible rating projection. */
    suspend fun rememberDetailRatings(
        identities: Map<String, String>,
        scores: List<CatalogScore>,
        configurationFingerprint: String,
        publicationOrigin: String? = null,
    ) {
        if (identities.isEmpty() || identities.any { (provider, id) -> provider.isBlank() || id.isBlank() }) return
        val key = DetailKey(identities.toMap(), configurationFingerprint, publicationOrigin.knownCatalogOriginCode())
        mutex.withLock {
            if (transferBlocked(identities, configurationFingerprint)) return@withLock
            val entries = LinkedHashMap(detailEntries.value)
            entries.remove(key)
            entries[key] = Entry(scores.toList(), clock() + positiveTtlMillis)
            while (entries.size > maxEntries.coerceAtLeast(0)) {
                entries.remove(entries.keys.first())
            }
            detailEntries.value = entries
            detailRevision.value++
        }
    }

    fun detailRatingsFor(item: CatalogItem, configurationFingerprint: String): List<CatalogScore>? {
        if (item.safeExternalIdsOrNull() == null) return null
        val key = DetailKey(
            item.externalIds + (item.provider to item.providerId),
            configurationFingerprint,
            item.knownCatalogOriginCode(),
        )
        if (transferBlocked(key.identities, configurationFingerprint)) return null
        return detailEntries.value[key]?.takeIf { it.expiresAt > clock() }?.value
    }

    /** Revoke both directions of handoff after contradictory native observations. */
    suspend fun blockConflictingTransfers(
        identities: Map<String, String>,
        configurationFingerprint: String,
    ) {
        if (identities.isEmpty()) return
        val anchor = TransferAnchor(identities.toMap(), configurationFingerprint)
        mutex.withLock {
            if (transferBlocked(identities, configurationFingerprint)) return@withLock
            val blocked = LinkedHashMap(blockedTransfers.value.filterValues { it > clock() })
            blocked.remove(anchor)
            blocked[anchor] = clock() + positiveTtlMillis
            while (blocked.size > maxEntries.coerceAtLeast(0)) blocked.remove(blocked.keys.first())
            blockedTransfers.value = blocked
            corroboratedEntries.keys.removeAll {
                it.identities == identities && it.configurationFingerprint == configurationFingerprint
            }
            detailEntries.value = detailEntries.value.filterKeys {
                it.identities != identities || it.configurationFingerprint != configurationFingerprint
            }
            corroboratedRevision.value++
            detailRevision.value++
        }
    }

    fun hasBlockedTransfers(item: CatalogItem, fingerprint: String): Boolean =
        transferBlocked(item.externalIds + (item.provider to item.providerId), fingerprint)

    private fun transferBlocked(identities: Map<String, String>, fingerprint: String): Boolean =
        (blockedTransfers.value[TransferAnchor(identities, fingerprint)] ?: Long.MIN_VALUE) > clock()

    suspend fun clear() {
        mutex.withLock {
            blockedTransfers.value = emptyMap()
            detailEntries.value = emptyMap()
            detailRevision.value++
            corroboratedEntries.clear()
            corroboratedRevision.value++
            identityEntries.clear()
            ratingEntries.clear()
            val error = IllegalStateException("Rating enrichment cache cleared")
            identityInFlight.values.forEach { flight ->
                flight.deferred.complete(Result.failure(error))
                flight.job?.cancel()
            }
            ratingInFlight.values.forEach { flight ->
                flight.deferred.complete(Result.failure(error))
                flight.job?.cancel()
            }
            identityInFlight.clear()
            ratingInFlight.clear()
        }
    }

    private suspend fun <T> awaitFlight(
        key: ProviderItemKey,
        flight: InFlight<T>,
        flights: MutableMap<ProviderItemKey, InFlight<T>>,
    ): Result<T> {
        try {
            return flight.deferred.await()
        } finally {
            withContext(NonCancellable) {
                var orphanedJob: Job? = null
                mutex.withLock {
                    if (flights[key] === flight) {
                        flight.waiters--
                        if (flight.deferred.isCompleted || flight.waiters <= 0) {
                            flights.remove(key)
                            if (!flight.deferred.isCompleted) orphanedJob = flight.job
                        }
                    }
                }
                orphanedJob?.cancel()
            }
        }
    }

    private fun knownExternalId(
        item: CatalogItem,
        provider: RatingsProvider,
    ): String? = when {
        item.provider == provider.integrationId.value -> item.providerId
        else -> item.externalIds[provider.integrationId.value]
    }?.takeIf(String::isNotBlank)

    private fun key(
        item: CatalogItem,
        provider: RatingsProvider,
        configurationFingerprint: String,
    ) = ProviderItemKey(
        providerId = provider.integrationId.value,
        configurationFingerprint = configurationFingerprint,
        item = ItemIdentity(
            provider = item.provider,
            providerId = item.providerId,
            externalIds = item.externalIds.toSortedMap().toList(),
            title = item.title,
            titles = item.titles.toSortedMap().toList(),
            authors = item.authors.filter(String::isNotBlank).sorted(),
            artists = item.artists.filter(String::isNotBlank).sorted(),
            startDate = item.startDate,
            endDate = item.endDate,
            format = item.format.name,
            country = item.country,
            attestedOrigin = item.knownCatalogOriginCode(),
            hasIdentityConflict = item.hasIdentityConflict,
        ),
    )

    private fun ttlFor(positive: Boolean): Long =
        if (positive) positiveTtlMillis else negativeTtlMillis

    private fun <K, T> trimToLimit(entries: LinkedHashMap<K, Entry<T>>) {
        while (entries.size > maxEntries.coerceAtLeast(0)) {
            val iterator = entries.entries.iterator()
            if (!iterator.hasNext()) return
            iterator.next()
            iterator.remove()
        }
    }

    private companion object {
        const val DEFAULT_POSITIVE_TTL_MILLIS = 15 * 60 * 1000L
        const val DEFAULT_NEGATIVE_TTL_MILLIS = 2 * 60 * 1000L
        const val DEFAULT_MAX_ENTRIES = 512
    }
}
