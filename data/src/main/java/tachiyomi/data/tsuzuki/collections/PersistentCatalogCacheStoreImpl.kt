package tachiyomi.data.tsuzuki.collections

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.allowsPersistentCatalogContent
import tachiyomi.domain.tsuzuki.collections.cache.CatalogCacheKey
import tachiyomi.domain.tsuzuki.collections.cache.CatalogCacheLookup
import tachiyomi.domain.tsuzuki.collections.cache.PersistentCatalogCacheStore
import tachiyomi.domain.tsuzuki.collections.cache.allowsPersistentPage
import tachiyomi.domain.tsuzuki.collections.cache.classifyCacheWindow
import tachiyomi.domain.tsuzuki.collections.cache.safeCacheDeadline

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class PersistentCatalogCacheStoreImpl(
    private val database: Database,
) : PersistentCatalogCacheStore {

    private val retentionSweepMutex = Mutex()
    private var retentionSweepComplete = false

    override suspend fun get(
        key: CatalogCacheKey,
        now: Long,
    ): CatalogCacheLookup {
        ensureRetentionSweep()
        if (!key.allowsPersistentPage()) {
            remove(key)
            return CatalogCacheLookup.Miss
        }
        val row = database.tsuzuki_catalog_cacheQueries
            .getTsuzukiCatalogCache(
                providerId = key.providerId,
                queryKey = key.normalizedQueryKey,
                sort = key.sort.cacheKey,
                rawOffset = key.rawOffset.toLong(),
                pageSize = key.pageSize.toLong(),
                mapper = ::mapCacheRow,
            )
            .awaitAsOneOrNull()
            ?: return CatalogCacheLookup.Miss

        val freshness = classifyCacheWindow(
            now = now,
            expiresAt = row.expiresAt,
            staleUntil = row.staleUntil,
        )
        if (freshness == null) {
            remove(key)
            return CatalogCacheLookup.Miss
        }

        val page = try {
            CatalogPageCacheJsonCodec.decode(row.payloadJson)
        } catch (_: Exception) {
            remove(key)
            return CatalogCacheLookup.Miss
        }

        if (!key.allowsPersistentPage(page)) {
            remove(key)
            return CatalogCacheLookup.Miss
        }

        return CatalogCacheLookup.Hit(
            page = page,
            freshness = freshness,
            fetchedAt = row.fetchedAt,
        )
    }

    override suspend fun put(
        key: CatalogCacheKey,
        page: CatalogPage,
        fetchedAt: Long,
        ttlMillis: Long,
        staleWhileRevalidateMillis: Long,
    ) {
        ensureRetentionSweep()
        if (!key.allowsPersistentPage(page)) {
            remove(key)
            return
        }
        val expiresAt = safeCacheDeadline(fetchedAt, ttlMillis)
        val staleUntil = safeCacheDeadline(expiresAt, staleWhileRevalidateMillis)

        database.tsuzuki_catalog_cacheQueries.upsertTsuzukiCatalogCache(
            providerId = key.providerId,
            queryKey = key.normalizedQueryKey,
            sort = key.sort.cacheKey,
            rawOffset = key.rawOffset.toLong(),
            pageSize = key.pageSize.toLong(),
            payloadJson = CatalogPageCacheJsonCodec.encode(page),
            fetchedAt = fetchedAt,
            expiresAt = expiresAt,
            staleUntil = staleUntil,
        )
    }

    override suspend fun remove(key: CatalogCacheKey) {
        database.tsuzuki_catalog_cacheQueries.deleteTsuzukiCatalogCache(
            providerId = key.providerId,
            queryKey = key.normalizedQueryKey,
            sort = key.sort.cacheKey,
            rawOffset = key.rawOffset.toLong(),
            pageSize = key.pageSize.toLong(),
        )
    }

    override suspend fun prune(now: Long) {
        ensureRetentionSweep()
        database.tsuzuki_catalog_cacheQueries.pruneTsuzukiCatalogCache(now)
    }

    private suspend fun ensureRetentionSweep() {
        if (retentionSweepComplete) return
        retentionSweepMutex.withLock {
            if (retentionSweepComplete) return@withLock
            val rows = database.tsuzuki_catalog_cacheQueries
                .getAllTsuzukiCatalogCache { providerId, queryKey, sort, rawOffset, pageSize, payloadJson ->
                    CacheRow(
                        providerId = providerId,
                        queryKey = queryKey,
                        sort = sort,
                        rawOffset = rawOffset,
                        pageSize = pageSize,
                        payloadJson = payloadJson,
                    )
                }
                .awaitAsList()
            rows.forEach { row ->
                val retainable = !row.providerId.equals("anilist", ignoreCase = true) &&
                    try {
                        CatalogPageCacheJsonCodec.decode(row.payloadJson).items.all {
                            it.allowsPersistentCatalogContent()
                        }
                    } catch (_: Exception) {
                        false
                    }
                if (!retainable) {
                    database.tsuzuki_catalog_cacheQueries.deleteTsuzukiCatalogCacheRow(
                        providerId = row.providerId,
                        queryKey = row.queryKey,
                        sort = row.sort,
                        rawOffset = row.rawOffset,
                        pageSize = row.pageSize,
                    )
                }
            }
            retentionSweepComplete = true
        }
    }

    private fun mapCacheRow(
        providerId: String,
        queryKey: String,
        sort: String,
        rawOffset: Long,
        pageSize: Long,
        payloadJson: String,
        fetchedAt: Long,
        expiresAt: Long,
        staleUntil: Long,
    ) = CacheRow(
        providerId = providerId,
        queryKey = queryKey,
        sort = sort,
        rawOffset = rawOffset,
        pageSize = pageSize,
        payloadJson = payloadJson,
        fetchedAt = fetchedAt,
        expiresAt = expiresAt,
        staleUntil = staleUntil,
    )

    private data class CacheRow(
        val providerId: String,
        val queryKey: String,
        val sort: String,
        val rawOffset: Long,
        val pageSize: Long,
        val payloadJson: String,
        val fetchedAt: Long = 0L,
        val expiresAt: Long = 0L,
        val staleUntil: Long = 0L,
    )
}
