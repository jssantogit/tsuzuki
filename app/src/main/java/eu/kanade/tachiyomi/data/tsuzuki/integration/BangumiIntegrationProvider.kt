package eu.kanade.tachiyomi.data.tsuzuki.integration

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.bangumi.BangumiIntegrationApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiUserLibraryApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiUserListEntry
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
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
import java.net.SocketTimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<SearchProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<DiscoveryProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<MetadataProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RatingsProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<UserListProvider>())
class BangumiIntegrationProvider private constructor(
    private val api: BangumiIntegrationApi,
    private val userLibraryApi: BangumiUserLibraryApi,
    override val connection: Flow<Boolean>,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : SearchProvider, DiscoveryProvider, CreatorAliasProvider, RatingsProvider, UserListProvider {

    @Inject
    constructor(trackerManager: TrackerManager) : this(
        api = trackerManager.bangumi.integrationApi,
        userLibraryApi = trackerManager.bangumi.userLibraryApi,
        connection = trackerManager.bangumi.isLoggedInFlow,
    )

    override val integrationId = IntegrationId("bangumi")

    private val catalogGate = Semaphore(2)

    @Volatile
    private var catalogRetryAfterMillis: Long? = null

    override suspend fun search(query: CatalogQuery): Result<CatalogPage> = catalogCapture {
        val text = query.query?.trim().orEmpty()
        if (text.isEmpty()) return@catalogCapture CatalogPage(emptyList(), false)

        val all = api.search(text)
        val page = all
            .drop(query.offset.coerceAtLeast(0))
            .take(query.limit.coerceAtLeast(0))

        CatalogPage(
            items = page.map { it.toIntegrationCatalogItem(integrationId.value) },
            hasNextPage = query.offset + page.size < all.size,
            totalCount = all.size,
        )
    }

    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
        Result.success(CatalogPage(emptyList(), hasNextPage = false))

    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> = catalogCapture {
        val items = api.browse(
            sort = BANGUMI_RANK_SORT,
            offset = offset,
            limit = limit,
        ).map { it.toIntegrationCatalogItem(integrationId.value) }

        CatalogPage(
            items = items,
            hasNextPage = limit > 0 && items.size == limit,
        )
    }

    override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
        Result.success(CatalogPage(emptyList(), hasNextPage = false))

    override suspend fun getDetails(externalId: String) = catalogCapture {
        api.getMangaDetails(externalId.requireBangumiId())
            .toIntegrationCatalogItem(integrationId.value)
    }

    override suspend fun creatorAliases(externalId: String) = catalogCapture {
        api.getCreatorAliases(externalId.requireBangumiId())
    }

    override suspend fun ratings(externalId: String): Result<List<ExternalRating>> = catalogCapture {
        listOfNotNull(
            api.getMangaDetails(externalId.requireBangumiId())
                .toIntegrationCatalogItem(integrationId.value)
                .toExternalRating(),
        )
    }

    override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> = catalogCapture {
        val exactId = when {
            item.provider == integrationId.value -> item.providerId
            else -> item.externalIds[integrationId.value]
        }?.takeIf(String::isNotBlank)

        if (exactId != null) {
            val details = api.getMangaDetails(exactId.requireBangumiId())
                .toIntegrationCatalogItem(integrationId.value)
            return@catalogCapture details.toRatingMatch(verifiedIdentity = true)
        }

        val candidates = api.search(item.title)
            .take(RATING_IDENTITY_SEARCH_LIMIT)
            .map { candidate -> candidate.toIntegrationCatalogItem(integrationId.value) }
        matchRatingOnlyCandidate(item, candidates)
            ?.toRatingMatch(verifiedIdentity = false)
    }

    private fun CatalogItem.toExternalRating(): ExternalRating? {
        val score = score ?: return null
        return ExternalRating(
            providerId = integrationId.value,
            label = "Bangumi",
            value = score.value,
            scaleMax = score.maxValue,
            voteCount = score.voteCount,
        )
    }

    private fun CatalogItem.toRatingMatch(verifiedIdentity: Boolean): CatalogRatingMatch? =
        toExternalRating()?.let { rating ->
            CatalogRatingMatch(
                externalId = providerId,
                rating = rating,
                verifiedIdentity = verifiedIdentity,
            )
        }

    override suspend fun authenticatedOwnerSubject(): Result<String> =
        capture { userLibraryApi.getAuthenticatedOwner() }

    override suspend fun fetchLibrary(): Result<UserLibrarySnapshot> = capture {
        UserLibrarySnapshot(
            lists = BANGUMI_USER_LISTS,
            entries = userLibraryApi.getUserLibrary().mapNotNull { it.toUserLibraryEntry() },
        )
    }

    private fun BangumiUserListEntry.toUserLibraryEntry(): UserLibraryEntry? {
        val remoteStatus = collectionType.toRemoteStatus() ?: return null
        return UserLibraryEntry(
            item = manga.toIntegrationCatalogItem(integrationId.value),
            listKeys = setOf("bangumi:status:$remoteStatus"),
            status = collectionType.toLibraryStatus(),
            remoteStatus = remoteStatus,
            progress = progress,
            score = score.takeIf { it > 0.0 },
            listedAt = updatedAt?.toEpochMillisOrNull(),
        )
    }

    private fun Int.toRemoteStatus(): String? = when (this) {
        BANGUMI_WISH -> "wish"
        BANGUMI_DONE -> "done"
        BANGUMI_DOING -> "doing"
        BANGUMI_ON_HOLD -> "on_hold"
        BANGUMI_DROPPED -> "dropped"
        else -> null
    }

    private fun Int.toLibraryStatus(): LibraryStatus? = when (this) {
        BANGUMI_WISH -> LibraryStatus.PLANNING
        BANGUMI_DONE -> LibraryStatus.COMPLETED
        BANGUMI_DOING -> LibraryStatus.READING
        BANGUMI_ON_HOLD -> LibraryStatus.ON_HOLD
        BANGUMI_DROPPED -> LibraryStatus.DROPPED
        else -> null
    }

    private fun String.toEpochMillisOrNull(): Long? = runCatching {
        Instant.parse(this).toEpochMilliseconds()
    }.getOrNull()

    private fun String.requireBangumiId(): Int =
        toIntOrNull() ?: throw IllegalArgumentException("Invalid Bangumi external id: $this")

    /**
     * Bound public catalog calls independently from private library/tracking operations.
     * A failed transport or transient HTTP response opens a short cooldown; never cache
     * an outage as a successful empty rating. Parent cancellation is still propagated.
     */
    private suspend fun <T> catalogCapture(block: suspend () -> T): Result<T> = capture {
        catalogGate.withPermit {
            val retryAfter = catalogRetryAfterMillis
            if (retryAfter != null && monotonicMillis() < retryAfter) {
                throw IOException("Bangumi catalog temporarily unavailable")
            }
            try {
                val result = withTimeoutOrNull(CATALOG_TIMEOUT_MILLIS) {
                    Result.success(block())
                } ?: throw SocketTimeoutException("Bangumi catalog request timed out")
                result.getOrThrow()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val transientHttpFailure = error is HttpException && (error.code == 429 || error.code in 500..599)
                if (error is IOException || transientHttpFailure) {
                    catalogRetryAfterMillis = monotonicMillis() + CATALOG_COOLDOWN_MILLIS
                }
                throw error
            }
        }
    }

    private suspend fun <T> capture(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }

    companion object {
        private const val CATALOG_TIMEOUT_MILLIS = 10_000L
        private const val CATALOG_COOLDOWN_MILLIS = 45_000L
        private const val BANGUMI_RANK_SORT = "rank"
        private const val RATING_IDENTITY_SEARCH_LIMIT = 10
        private const val BANGUMI_WISH = 1
        private const val BANGUMI_DONE = 2
        private const val BANGUMI_DOING = 3
        private const val BANGUMI_ON_HOLD = 4
        private const val BANGUMI_DROPPED = 5
        private const val BANGUMI_STATUS_SELECTION_GROUP = "bangumi:status"

        private val BANGUMI_USER_LISTS = listOf(
            UserListDefinition(
                key = "bangumi:status:wish",
                title = "Plan to Read",
                status = LibraryStatus.PLANNING,
                selectionGroup = BANGUMI_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "bangumi:status:done",
                title = "Completed",
                status = LibraryStatus.COMPLETED,
                selectionGroup = BANGUMI_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "bangumi:status:doing",
                title = "Reading",
                status = LibraryStatus.READING,
                selectionGroup = BANGUMI_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "bangumi:status:on_hold",
                title = "On Hold",
                status = LibraryStatus.ON_HOLD,
                selectionGroup = BANGUMI_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "bangumi:status:dropped",
                title = "Dropped",
                status = LibraryStatus.DROPPED,
                selectionGroup = BANGUMI_STATUS_SELECTION_GROUP,
            ),
        )

        private object EmptyBangumiUserLibraryApi : BangumiUserLibraryApi {
            override suspend fun getUserLibrary(): List<BangumiUserListEntry> = emptyList()
        }

        internal fun forTest(
            api: BangumiIntegrationApi,
            userLibraryApi: BangumiUserLibraryApi = EmptyBangumiUserLibraryApi,
            connection: Flow<Boolean> = flowOf(true),
            monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
        ): BangumiIntegrationProvider = BangumiIntegrationProvider(
            api = api,
            userLibraryApi = userLibraryApi,
            connection = connection,
            monotonicMillis = monotonicMillis,
        )
    }
}
