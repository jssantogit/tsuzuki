package eu.kanade.tachiyomi.data.tsuzuki.integration

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesIntegrationApi
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserLibraryApi
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserLibrarySnapshot
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserList
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesUserListEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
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
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<SearchProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<DiscoveryProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<MetadataProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RatingsProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<UserListProvider>())
class MangaUpdatesIntegrationProvider private constructor(
    private val api: MangaUpdatesIntegrationApi,
    private val userLibraryApi: MangaUpdatesUserLibraryApi,
    override val connection: Flow<Boolean>,
) : SearchProvider, DiscoveryProvider, CreatorAliasProvider, RatingsProvider, UserListProvider {

    @Inject
    constructor(trackerManager: TrackerManager) : this(
        api = trackerManager.mangaUpdates.integrationApi,
        userLibraryApi = trackerManager.mangaUpdates.userLibraryApi,
        connection = trackerManager.mangaUpdates.isLoggedInFlow,
    )

    override val integrationId = IntegrationId("mangaupdates")

    override suspend fun search(query: CatalogQuery): Result<CatalogPage> = capture {
        val text = query.query?.trim().orEmpty()
        if (text.isEmpty()) return@capture CatalogPage(emptyList(), false)

        val offset = query.offset.coerceAtLeast(0)
        val limit = query.limit.coerceAtLeast(0)
        if (limit == 0) return@capture CatalogPage(emptyList(), false)
        val nativeType = when (query.format) {
            CatalogItemFormat.MANGA -> "Manga"
            CatalogItemFormat.MANHWA -> "Manhwa"
            CatalogItemFormat.MANHUA -> "Manhua"
            else -> null
        }
        val page = api.searchWindow(text, offset, limit, nativeType)
        check(page.items.size <= limit && page.totalHits >= 0)
        check(page.items.size.toLong() == (page.totalHits.toLong() - offset).coerceIn(0L, limit.toLong()))

        CatalogPage(
            items = page.items.map { it.toIntegrationCatalogItem(integrationId.value) },
            hasNextPage = offset.toLong() + page.items.size < page.totalHits,
            totalCount = page.totalHits,
        )
    }

    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> = capture {
        val items = api.discover(
            orderBy = MANGA_UPDATES_WEEKLY_RANK,
            offset = offset,
            limit = limit,
        ).map { it.toIntegrationCatalogItem(integrationId.value) }

        CatalogPage(
            items = items,
            hasNextPage = limit > 0 && items.size == limit,
        )
    }

    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> = capture {
        val items = api.discover(
            orderBy = MANGA_UPDATES_READING_RANK,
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

    override suspend fun getDetails(externalId: String) = capture {
        val detail = api.getMangaDetails(externalId.requireMangaUpdatesId())
        detail.toIntegrationCatalogItem(integrationId.value).copy(
            publishedCreditRecord = detail.publishedCreditRecord?.takeIf {
                it.provider == integrationId.value && it.workExternalId == externalId &&
                    detail.remote_id.toString() == externalId
            },
        )
    }

    override suspend fun creatorAliases(externalId: String) = capture {
        api.getVerifiedCreatorAliases(externalId.requireMangaUpdatesId())
    }

    override suspend fun ratings(externalId: String): Result<List<ExternalRating>> = capture {
        listOfNotNull(
            api.getMangaDetails(externalId.requireMangaUpdatesId())
                .toIntegrationCatalogItem(integrationId.value)
                .toExternalRating(),
        )
    }

    override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> = capture {
        val exactId = when {
            item.provider == integrationId.value -> item.providerId
            else -> item.externalIds[integrationId.value]
        }?.takeIf(String::isNotBlank)

        if (exactId != null) {
            val details = api.getMangaDetails(exactId.requireMangaUpdatesId())
                .toIntegrationCatalogItem(integrationId.value)
            return@capture details.toRatingMatch(verifiedIdentity = true)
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
            label = "MangaUpdates",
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
        val remote = userLibraryApi.getUserLibrary()
        val listsById = remote.lists.associateBy(MangaUpdatesUserList::id)

        UserLibrarySnapshot(
            lists = remote.lists.map { list -> list.toUserListDefinition() },
            entries = remote.entries.mapNotNull { entry ->
                entry.toUserLibraryEntry(listsById[entry.listId] ?: return@mapNotNull null)
            },
        )
    }

    private fun MangaUpdatesUserList.toUserListDefinition(): UserListDefinition {
        val normalizedType = type.normalizedListType()
        val status = normalizedType.toLibraryStatus()
        return UserListDefinition(
            key = listKey(id),
            title = title,
            status = status,
            selectionGroup = if (!custom && status != null) {
                MANGA_UPDATES_STATUS_SELECTION_GROUP
            } else {
                MANGA_UPDATES_LIST_SELECTION_GROUP
            },
        )
    }

    private fun MangaUpdatesUserListEntry.toUserLibraryEntry(
        list: MangaUpdatesUserList,
    ): UserLibraryEntry {
        val normalizedType = list.type.normalizedListType()
        return UserLibraryEntry(
            item = manga.toIntegrationCatalogItem(integrationId.value),
            listKeys = setOf(listKey(list.id)),
            status = normalizedType.toLibraryStatus(),
            remoteStatus = normalizedType,
            progress = progress,
            score = score.takeIf { it > 0.0 },
            listedAt = addedAt?.toEpochMillisOrNull(),
        )
    }

    private fun String.normalizedListType(): String =
        lowercase().trim()

    private fun String.toLibraryStatus(): LibraryStatus? = when (this) {
        "read" -> LibraryStatus.READING
        "wish" -> LibraryStatus.PLANNING
        "complete" -> LibraryStatus.COMPLETED
        "hold" -> LibraryStatus.ON_HOLD
        "unfinished" -> LibraryStatus.DROPPED
        else -> null
    }

    private fun String.toEpochMillisOrNull(): Long? = runCatching {
        Instant.parse(this).toEpochMilliseconds()
    }.getOrNull()

    private fun listKey(listId: Long): String = "mangaupdates:list:$listId"

    private fun String.requireMangaUpdatesId(): Long =
        toLongOrNull() ?: throw IllegalArgumentException("Invalid MangaUpdates external id: $this")

    private suspend fun <T> capture(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error.asCatalogError())
    }

    companion object {
        private const val MANGA_UPDATES_WEEKLY_RANK = "week_pos"
        private const val RATING_IDENTITY_SEARCH_LIMIT = 10
        private const val MANGA_UPDATES_READING_RANK = "list_reading"
        private const val MANGA_UPDATES_STATUS_SELECTION_GROUP = "mangaupdates:status"
        private const val MANGA_UPDATES_LIST_SELECTION_GROUP = "mangaupdates:list"

        private object EmptyMangaUpdatesUserLibraryApi : MangaUpdatesUserLibraryApi {
            override suspend fun getUserLibrary(): MangaUpdatesUserLibrarySnapshot =
                MangaUpdatesUserLibrarySnapshot(
                    lists = emptyList(),
                    entries = emptyList(),
                )
        }

        internal fun forTest(
            api: MangaUpdatesIntegrationApi,
            userLibraryApi: MangaUpdatesUserLibraryApi = EmptyMangaUpdatesUserLibraryApi,
            connection: Flow<Boolean> = flowOf(true),
        ): MangaUpdatesIntegrationProvider = MangaUpdatesIntegrationProvider(
            api = api,
            userLibraryApi = userLibraryApi,
            connection = connection,
        )
    }
}
