package eu.kanade.tachiyomi.data.tsuzuki.integration

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailure
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailureKind
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserLibraryApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserListEntry
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuManga
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tachiyomi.data.tsuzuki.kitsu.KitsuCatalogProvider
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCredit
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditRecord
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.UserLibraryEntry
import tachiyomi.domain.tsuzuki.integration.model.UserLibrarySnapshot
import tachiyomi.domain.tsuzuki.integration.model.UserListDefinition
import tachiyomi.domain.tsuzuki.integration.model.matchRatingOnlyCandidate
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/**
 * Exposes Kitsu's catalog capabilities without making it a chapter authority.
 *
 * The legacy [KitsuCatalogProvider] remains available for compatibility while remaining catalog
 * callers migrate to Integration capabilities.
 */
@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<SearchProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<DiscoveryProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<MetadataProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RatingsProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<UserListProvider>())
class KitsuIntegrationProvider private constructor(
    private val delegate: KitsuCatalogProvider,
    private val userLibraryApi: KitsuUserLibraryApi,
    override val connection: Flow<Boolean>,
    private val publicCreatorApi: KitsuPublicCreatorApi? = null,
) : SearchProvider, DiscoveryProvider, MetadataProvider, RatingsProvider, UserListProvider {

    @Inject
    constructor(
        delegate: KitsuCatalogProvider,
        trackerManager: TrackerManager,
    ) : this(
        delegate = delegate,
        userLibraryApi = trackerManager.kitsu.integrationApi,
        connection = trackerManager.kitsu.isLoggedInFlow,
        publicCreatorApi = trackerManager.kitsu.publicCreatorApi,
    )

    internal constructor(
        delegate: KitsuCatalogProvider,
    ) : this(
        delegate = delegate,
        userLibraryApi = EmptyKitsuUserLibraryApi,
        connection = flowOf(false),
    )

    override val integrationId: IntegrationId = IntegrationId("kitsu")

    override suspend fun search(query: CatalogQuery) = delegate.search(query)

    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
        delegate.getTrending(offset, limit)

    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
        delegate.getPopular(offset, limit)

    override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
        delegate.search(
            CatalogQuery(
                sort = CatalogSort.UPDATED_DESC,
                offset = offset,
                limit = limit,
            ),
        )

    override suspend fun getDetails(externalId: String): Result<CatalogItem> = captureResult {
        val item = delegate.getDetails(externalId).getOrThrow()
        val api = publicCreatorApi ?: return@captureResult item
        if (item.provider != integrationId.value || item.providerId != externalId) {
            return@captureResult item
        }
        val credits = try {
            api.getPublicCreatorCredits(externalId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return@captureResult item.copy(publishedCreditStatus = error.toPublishedCreditStatus())
        } ?: return@captureResult item.copy(
            publishedCreditStatus = CatalogPublishedCreditStatus.UNAVAILABLE,
        )
        if (credits.id != externalId ||
            credits.titles?.preferred?.trim()?.equals(item.title.trim(), ignoreCase = true) != true ||
            credits.subtype.toCatalogFormat() != item.format ||
            item.format == CatalogItemFormat.UNKNOWN || credits.staff.pageInfo.hasNextPage ||
            credits.staff.nodes.size > 32
        ) {
            return@captureResult item.copy(publishedCreditStatus = CatalogPublishedCreditStatus.INCOMPLETE)
        }
        val nodes = credits.staff.nodes
        fun names(vararg roles: String): List<String> = nodes
            .filter { it.role.trim().lowercase() in roles }
            .map { it.person.name.trim() }
            .filter { it.isNotBlank() && it.length <= 128 }
            .distinct()
        val authors = names("story", "story & art")
        val artists = names("art", "story & art")
        val published = runCatching {
            CatalogPublishedCreditRecord(
                provider = item.provider,
                workExternalId = externalId,
                credits = nodes.map { CatalogPublishedCredit(it.role, it.person.name) }.distinct(),
            )
        }.getOrNull()
        if (published == null || (authors.isEmpty() && artists.isEmpty())) {
            return@captureResult item.copy(publishedCreditStatus = CatalogPublishedCreditStatus.INCOMPLETE)
        }
        item.copy(
            authors = authors,
            artists = artists,
            publishedCreditRecord = published,
            publishedCreditStatus = CatalogPublishedCreditStatus.VERIFIED,
        )
    }

    override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
        delegate.getDetails(externalId).map { item ->
            listOfNotNull(
                item.score?.let { score ->
                    ExternalRating(
                        providerId = integrationId.value,
                        label = "Kitsu",
                        value = score.value,
                        scaleMax = score.maxValue,
                        voteCount = score.voteCount,
                    )
                },
            )
        }

    override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
        val knownKitsuId = when {
            item.provider == integrationId.value -> item.providerId
            else -> item.externalIds[integrationId.value]
        }?.takeIf(String::isNotBlank)

        if (knownKitsuId != null) {
            return ratings(knownKitsuId).map { values ->
                values.firstOrNull()?.let { rating ->
                    CatalogRatingMatch(
                        externalId = knownKitsuId,
                        rating = rating,
                        verifiedIdentity = true,
                    )
                }
            }
        }

        return delegate.search(
            CatalogQuery(
                query = item.title,
                limit = RATING_IDENTITY_SEARCH_LIMIT,
            ),
        ).map { page ->
            val knownMalId = when {
                item.provider == "mal" -> item.providerId
                else -> item.externalIds["mal"]
            }?.takeIf(String::isNotBlank)

            val verified = knownMalId?.let { malId ->
                page.items.firstOrNull { candidate ->
                    candidate.externalIds["mal"] == malId
                }
            }
            val candidate = verified ?: matchRatingOnlyCandidate(item, page.items)
                ?: return@map null
            val score = candidate.score ?: return@map null
            CatalogRatingMatch(
                externalId = candidate.providerId,
                rating = ExternalRating(
                    providerId = integrationId.value,
                    label = "Kitsu",
                    value = score.value,
                    scaleMax = score.maxValue,
                    voteCount = score.voteCount,
                ),
                verifiedIdentity = verified != null,
            )
        }
    }

    override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
        val knownKitsuId = when {
            item.provider == integrationId.value -> item.providerId
            else -> item.externalIds[integrationId.value]
        }?.takeIf(String::isNotBlank)

        if (knownKitsuId != null) {
            val known = buildMap {
                put(integrationId.value, knownKitsuId)
                putAll(item.externalIds)
            }
            if ("mal" in known) return Result.success(known)

            return delegate.getDetails(knownKitsuId).map { details ->
                buildMap {
                    putAll(known)
                    putAll(details.externalIds)
                }
            }
        }

        val malId = when {
            item.provider == "mal" -> item.providerId
            else -> item.externalIds["mal"]
        }?.takeIf(String::isNotBlank) ?: return Result.success(emptyMap())

        return delegate.search(
            CatalogQuery(
                query = item.title,
                limit = RATING_IDENTITY_SEARCH_LIMIT,
            ),
        ).map { page ->
            val exact = page.items.firstOrNull { candidate ->
                candidate.externalIds["mal"] == malId
            } ?: return@map emptyMap()

            buildMap {
                put(integrationId.value, exact.providerId)
                putAll(exact.externalIds)
            }
        }
    }

    override suspend fun authenticatedOwnerSubject(): Result<String> =
        captureResult { userLibraryApi.getAuthenticatedOwner() }

    override suspend fun fetchLibrary(): Result<UserLibrarySnapshot> = captureResult {
        UserLibrarySnapshot(
            lists = KITSU_USER_LISTS,
            entries = userLibraryApi.getUserMangaList().map { it.toUserLibraryEntry() },
        )
    }

    private fun KitsuUserListEntry.toUserLibraryEntry(): UserLibraryEntry {
        val normalizedStatus = status.lowercase().trim()
        return UserLibraryEntry(
            item = manga.toCatalogItem(),
            listKeys = setOf("kitsu:status:$normalizedStatus"),
            status = normalizedStatus.toLibraryStatus(),
            remoteStatus = normalizedStatus,
            progress = progress,
            score = score.takeIf { it > 0.0 },
            listedAt = updatedAt?.toEpochMillisOrNull(),
        )
    }

    private fun KitsuManga.toCatalogItem(): CatalogItem {
        return CatalogItem(
            provider = integrationId.value,
            providerId = id,
            title = titles.preferred,
            synopsis = description["en"]?.takeIf(String::isNotBlank),
            coverUrl = posterImage.getPosterUrl().takeIf(String::isNotBlank),
            status = status.toCatalogStatus(),
            format = subtype.toCatalogFormat(),
            score = averageRating?.let { value ->
                CatalogScore(
                    provider = integrationId.value,
                    value = value,
                    maxValue = KITSU_SCORE_MAX,
                )
            },
            authors = staff.nodes
                .filter { it.role.contains("Story", ignoreCase = true) }
                .map { it.person.name }
                .filter(String::isNotBlank)
                .distinct(),
            artists = staff.nodes
                .filter { it.role.contains("Art", ignoreCase = true) }
                .map { it.person.name }
                .filter(String::isNotBlank)
                .distinct(),
            startDate = startDate,
            endDate = endDate,
            chapterCount = chapterCount?.takeIf { it > 0 && it <= Int.MAX_VALUE }?.toInt(),
        )
    }

    private fun String.toLibraryStatus(): LibraryStatus? = when (this) {
        "current" -> LibraryStatus.READING
        "planned" -> LibraryStatus.PLANNING
        "completed" -> LibraryStatus.COMPLETED
        "on_hold" -> LibraryStatus.ON_HOLD
        "dropped" -> LibraryStatus.DROPPED
        else -> null
    }

    private fun String.toCatalogStatus(): CatalogItemStatus = when (lowercase().trim()) {
        "current" -> CatalogItemStatus.ONGOING
        "finished" -> CatalogItemStatus.COMPLETED
        else -> CatalogItemStatus.UNKNOWN
    }

    private fun String.toCatalogFormat(): CatalogItemFormat = when (lowercase().trim()) {
        "manga" -> CatalogItemFormat.MANGA
        "novel" -> CatalogItemFormat.NOVEL
        "oneshot", "one_shot", "one shot" -> CatalogItemFormat.ONE_SHOT
        "manhwa" -> CatalogItemFormat.MANHWA
        "manhua" -> CatalogItemFormat.MANHUA
        "doujin", "doujinshi" -> CatalogItemFormat.DOUJIN
        else -> CatalogItemFormat.UNKNOWN
    }

    private fun String.toEpochMillisOrNull(): Long? = runCatching {
        Instant.parse(this).toEpochMilliseconds()
    }.getOrNull()

    private suspend fun <T> captureResult(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    companion object {
        private const val KITSU_SCORE_MAX = 100.0
        private const val RATING_IDENTITY_SEARCH_LIMIT = 10
        private const val KITSU_STATUS_SELECTION_GROUP = "kitsu:status"

        private val KITSU_USER_LISTS = listOf(
            UserListDefinition(
                key = "kitsu:status:current",
                title = "Reading",
                status = LibraryStatus.READING,
                selectionGroup = KITSU_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "kitsu:status:planned",
                title = "Plan to Read",
                status = LibraryStatus.PLANNING,
                selectionGroup = KITSU_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "kitsu:status:completed",
                title = "Completed",
                status = LibraryStatus.COMPLETED,
                selectionGroup = KITSU_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "kitsu:status:on_hold",
                title = "On Hold",
                status = LibraryStatus.ON_HOLD,
                selectionGroup = KITSU_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "kitsu:status:dropped",
                title = "Dropped",
                status = LibraryStatus.DROPPED,
                selectionGroup = KITSU_STATUS_SELECTION_GROUP,
            ),
        )

        private object EmptyKitsuUserLibraryApi : KitsuUserLibraryApi {
            override suspend fun getUserMangaList(): List<KitsuUserListEntry> = emptyList()
        }

        internal fun forTest(
            delegate: KitsuCatalogProvider,
            userLibraryApi: KitsuUserLibraryApi,
            connection: Flow<Boolean> = flowOf(true),
            publicCreatorApi: KitsuPublicCreatorApi? = null,
        ): KitsuIntegrationProvider = KitsuIntegrationProvider(
            delegate = delegate,
            userLibraryApi = userLibraryApi,
            connection = connection,
            publicCreatorApi = publicCreatorApi,
        )
    }
}

private fun Throwable.toPublishedCreditStatus(): CatalogPublishedCreditStatus = when (this) {
    is KitsuPublicCreatorFailure -> when (kind) {
        KitsuPublicCreatorFailureKind.ACCESS_STOP -> CatalogPublishedCreditStatus.ACCESS_STOP
        KitsuPublicCreatorFailureKind.RATE_LIMITED -> CatalogPublishedCreditStatus.RATE_LIMITED
        KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE -> CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        KitsuPublicCreatorFailureKind.INCOMPLETE -> CatalogPublishedCreditStatus.INCOMPLETE
        KitsuPublicCreatorFailureKind.FAILED -> CatalogPublishedCreditStatus.FAILED
    }
    else -> when (val mapped = asCatalogError()) {
        is CatalogError.HttpError -> when (mapped.statusCode) {
            401, 403 -> CatalogPublishedCreditStatus.ACCESS_STOP
            429 -> CatalogPublishedCreditStatus.RATE_LIMITED
            404 -> CatalogPublishedCreditStatus.UNAVAILABLE
            in 500..599 -> CatalogPublishedCreditStatus.TRANSIENT_FAILURE
            else -> CatalogPublishedCreditStatus.FAILED
        }
        is CatalogError.RateLimitExceeded -> CatalogPublishedCreditStatus.RATE_LIMITED
        is CatalogError.NetworkError, is CatalogError.ProviderUnavailable ->
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        is CatalogError.ItemNotFound -> CatalogPublishedCreditStatus.UNAVAILABLE
        is CatalogError.SerializationError -> CatalogPublishedCreditStatus.INCOMPLETE
        is IOException -> CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        else -> CatalogPublishedCreditStatus.FAILED
    }
}
