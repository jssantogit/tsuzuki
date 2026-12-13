package tachiyomi.domain.tsuzuki.catalog.cache

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery

class BaseCatalogSearchCacheTest {

    @Test
    fun `cancelled worker scope fails search waiters without hanging`() = runTest {
        val worker = Job().apply { cancel() }
        val cache = BaseCatalogSearchCache(
            scope = CoroutineScope(backgroundScope.coroutineContext + worker),
            clock = { 0L },
            ttlMillis = 1_000L,
            maxEntries = 16,
        )
        val key = BaseCatalogSearchCache.Key(CatalogQuery(query = "Fixture"), listOf("mal"), "cfg")
        var fetchCalls = 0

        repeat(2) {
            val failure = runCatching {
                withTimeout(1_000L) {
                    cache.getOrFetch(key) {
                        fetchCalls++
                        BaseCatalogSearchCache.LoadResult(emptyList(), cacheable = true)
                    }
                }
            }.exceptionOrNull()
            (failure is CancellationException) shouldBe true
            (failure is TimeoutCancellationException) shouldBe false
        }
        fetchCalls shouldBe 0
        cache.get(key) shouldBe null
    }
}
