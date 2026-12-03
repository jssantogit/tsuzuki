package eu.kanade.tachiyomi.data.tsuzuki.integration

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.data.track.myanimelist.MalIntegrationApi
import eu.kanade.tachiyomi.data.track.myanimelist.MalUserListEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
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
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<SearchProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<DiscoveryProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<MetadataProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RatingsProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<UserListProvider>())
class MalIntegrationProvider private constructor(
    private val api: MalIntegrationApi,
    override val connection: Flow<Boolean>,
) : SearchProvider, DiscoveryProvider, MetadataProvider, RatingsProvider, UserListProvider {

    @Inject
    constructor(trackerManager: TrackerManager) : this(
        api = trackerManager.myAnimeList.integrationApi,
        connection = trackerManager.myAnimeList.isLoggedInFlow,
    )

    override val integrationId = IntegrationId("mal")

    override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
        val searchText = query.query?.trim().orEmpty()
        if (searchText.isEmpty()) {
            return Result.success(CatalogPage(items = emptyList(), hasNextPage = false))
        }

        return captureResult {
            val offset = query.offset.coerceAtLeast(0)
            val limit = query.limit.coerceIn(0, 100)
            if (limit == 0) return@captureResult CatalogPage(emptyList(), hasNextPage = false)
            val page = api.searchWindow(searchText, offset, limit)
            CatalogPage(
                items = page.items.map { it.toCatalogItem() },
                hasNextPage = page.hasNext,
                totalCount = page.totalCount,
            )
        }
    }

    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
        Result.success(CatalogPage(items = emptyList(), hasNextPage = false))

    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
        rankingPage(MAL_RANKING_BY_POPULARITY, offset, limit)

    override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
        Result.success(CatalogPage(items = emptyList(), hasNextPage = false))

    override suspend fun topRated(offset: Int, limit: Int): Result<CatalogPage> =
        rankingPage(MAL_RANKING_TOP, offset, limit)

    override suspend fun favorites(offset: Int, limit: Int): Result<CatalogPage> =
        rankingPage(MAL_RANKING_FAVORITE, offset, limit)

    private suspend fun rankingPage(
        rankingType: String,
        offset: Int,
        limit: Int,
    ): Result<CatalogPage> {
        return captureResult {
            val items = api.getRanking(
                rankingType = rankingType,
                offset = offset,
                limit = limit,
            ).map { it.toCatalogItem() }

            CatalogPage(
                items = items,
                hasNextPage = limit > 0 && items.size == limit,
            )
        }
    }

    override suspend fun getDetails(externalId: String): Result<CatalogItem> {
        return captureResult {
            val detail = api.getMangaDetails(externalId.requireMalId())
            detail.toCatalogItem().copy(
                publishedCreditRecord = detail.publishedCreditRecord?.takeIf {
                    it.provider == integrationId.value && it.workExternalId == externalId &&
                        detail.remote_id.toString() == externalId
                },
            )
        }
    }

    override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
        return captureResult {
            val details = api.getMangaDetails(externalId.requireMalId())
            listOfNotNull(details.toExternalRating())
        }
    }

    override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> = captureResult {
        val exactId = when {
            item.provider == integrationId.value -> item.providerId
            else -> item.externalIds[integrationId.value]
        }?.takeIf(String::isNotBlank)

        if (exactId != null) {
            return@captureResult api.getMangaDetails(exactId.requireMalId())
                .toCatalogItem()
                .toRatingMatch(verifiedIdentity = true)
        }

        val candidates = api.search(item.title)
            .take(RATING_IDENTITY_SEARCH_LIMIT)
            .map { candidate -> candidate.toCatalogItem() }
        matchRatingOnlyCandidate(item, candidates)
            ?.toRatingMatch(verifiedIdentity = false)
    }

    private fun CatalogItem.toRatingMatch(verifiedIdentity: Boolean): CatalogRatingMatch? {
        val score = score ?: return null
        return CatalogRatingMatch(
            externalId = providerId,
            rating = ExternalRating(
                providerId = integrationId.value,
                label = "MAL",
                value = score.value,
                scaleMax = score.maxValue,
                voteCount = score.voteCount,
            ),
            verifiedIdentity = verifiedIdentity,
        )
    }

    override suspend fun authenticatedOwnerSubject(): Result<String> =
        captureResult { api.getAuthenticatedOwner() }

    override suspend fun fetchLibrary(): Result<UserLibrarySnapshot> = captureResult {
        UserLibrarySnapshot(
            lists = MAL_USER_LISTS,
            entries = api.getUserMangaList()
                .filter { entry -> entry.status.normalizedMalStatus() in MAL_IMPORTED_STATUSES }
                .map { it.toUserLibraryEntry() },
        )
    }

    private fun MalUserListEntry.toUserLibraryEntry(): UserLibraryEntry {
        val normalizedStatus = status.normalizedMalStatus()
        return UserLibraryEntry(
            item = manga.toCatalogItem(),
            listKeys = setOf("mal:status:$normalizedStatus"),
            status = normalizedStatus.toLibraryStatus(),
            remoteStatus = normalizedStatus,
            progress = progress,
            score = score.takeIf { it > 0.0 },
            listedAt = updatedAt?.toEpochMillisOrNull(),
        )
    }

    private fun TrackSearch.toCatalogItem(): CatalogItem {
        return CatalogItem(
            provider = integrationId.value,
            providerId = remote_id.toString(),
            title = title,
            titles = alternate_titles.mapIndexed { index, name -> "alias:$index" to name }.toMap(),
            synopsis = summary.ifBlank { null },
            coverUrl = cover_url.ifBlank { null },
            status = publishing_status.toCatalogStatus(),
            format = publishing_type.toCatalogFormat(),
            score = score
                .takeIf { it >= 0.0 }
                ?.let { value ->
                    CatalogScore(
                        provider = integrationId.value,
                        value = value,
                        maxValue = MAL_SCORE_MAX,
                        voteCount = score_votes,
                    )
                },
            authors = authors.filter(String::isNotBlank).distinct(),
            artists = artists.filter(String::isNotBlank).distinct(),
            genres = genres.filter(String::isNotBlank).distinct(),
            startDate = start_date.ifBlank { null },
            endDate = end_date.ifBlank { null },
            chapterCount = total_chapters
                .takeIf { it > 0 && it <= Int.MAX_VALUE }
                ?.toInt(),
            volumeCount = total_volumes
                .takeIf { it > 0 && it <= Int.MAX_VALUE }
                ?.toInt(),
        )
    }

    private fun TrackSearch.toExternalRating(): ExternalRating? {
        val value = score.takeIf { it >= 0.0 } ?: return null
        return ExternalRating(
            providerId = integrationId.value,
            label = "MAL",
            value = value,
            scaleMax = MAL_SCORE_MAX,
            voteCount = score_votes,
        )
    }

    private fun String.normalizedMalStatus(): String = lowercase().trim()

    private fun String.toCatalogStatus(): CatalogItemStatus = when (normalizedMalValue()) {
        "currently publishing", "publishing" -> CatalogItemStatus.ONGOING
        "finished" -> CatalogItemStatus.COMPLETED
        "on hiatus" -> CatalogItemStatus.ON_HIATUS
        "discontinued", "cancelled", "canceled" -> CatalogItemStatus.CANCELLED
        else -> CatalogItemStatus.UNKNOWN
    }

    private fun String.toCatalogFormat(): CatalogItemFormat = when (normalizedMalValue()) {
        "manga" -> CatalogItemFormat.MANGA
        "one shot" -> CatalogItemFormat.ONE_SHOT
        "manhwa" -> CatalogItemFormat.MANHWA
        "manhua" -> CatalogItemFormat.MANHUA
        "doujin", "doujinshi" -> CatalogItemFormat.DOUJIN
        "novel", "light novel" -> CatalogItemFormat.NOVEL
        else -> CatalogItemFormat.UNKNOWN
    }

    private fun String.normalizedMalValue(): String =
        lowercase().replace('_', ' ').trim().replace(WHITESPACE_REGEX, " ")

    private fun String.toLibraryStatus(): LibraryStatus? = when (this) {
        "reading" -> LibraryStatus.READING
        "plan_to_read" -> LibraryStatus.PLANNING
        "completed" -> LibraryStatus.COMPLETED
        "on_hold" -> LibraryStatus.ON_HOLD
        "dropped" -> LibraryStatus.DROPPED
        else -> null
    }

    private fun String.toEpochMillisOrNull(): Long? = runCatching {
        Instant.parse(this).toEpochMilliseconds()
    }.getOrNull()

    private fun String.requireMalId(): Int =
        toIntOrNull() ?: throw IllegalArgumentException("Invalid MAL external id: $this")

    private suspend fun <T> captureResult(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e.asCatalogError())
        }
    }

    companion object {
        private const val MAL_SCORE_MAX = 10.0
        private const val RATING_IDENTITY_SEARCH_LIMIT = 10

        // MAL's manga ranking API has no trending/recently-updated mode. Keep those empty rather
        // than relabeling a different ranking, and expose only the documented ranking semantics.
        private const val MAL_RANKING_BY_POPULARITY = "bypopularity"
        private const val MAL_RANKING_TOP = "all"
        private const val MAL_RANKING_FAVORITE = "favorite"
        private const val MAL_STATUS_SELECTION_GROUP = "mal:status"
        private val MAL_IMPORTED_STATUSES = setOf(
            "reading",
            "plan_to_read",
            "on_hold",
            "dropped",
        )
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val MAL_USER_LISTS = listOf(
            UserListDefinition(
                key = "mal:status:reading",
                title = "Reading",
                status = LibraryStatus.READING,
                selectionGroup = MAL_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "mal:status:plan_to_read",
                title = "Plan to Read",
                status = LibraryStatus.PLANNING,
                selectionGroup = MAL_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "mal:status:on_hold",
                title = "On Hold",
                status = LibraryStatus.ON_HOLD,
                selectionGroup = MAL_STATUS_SELECTION_GROUP,
            ),
            UserListDefinition(
                key = "mal:status:dropped",
                title = "Dropped",
                status = LibraryStatus.DROPPED,
                selectionGroup = MAL_STATUS_SELECTION_GROUP,
            ),
        )

        internal fun forTest(
            api: MalIntegrationApi,
            connection: Flow<Boolean> = flowOf(true),
        ): MalIntegrationProvider = MalIntegrationProvider(api, connection)
    }
}
