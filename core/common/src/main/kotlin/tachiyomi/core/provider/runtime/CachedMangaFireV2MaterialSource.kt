package tachiyomi.core.provider.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide cache of MangaFire v2 session material.
 * Material expires after [validityWindowMs] or when the site retires the key.
 * Concurrent callers share one in-flight fetch. Cancelling a waiter does not
 * cancel that fetch, so a short request deadline cannot discard a load that
 * is still allowed to finish and fill the cache.
 */
class CachedMangaFireV2MaterialSource(
    private val loader: suspend () -> MangaFireV2SessionMaterial?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val validityWindowMs: Long = DEFAULT_VALIDITY_WINDOW_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : MangaFireV2MaterialSource {

    private val mutex = Mutex()
    private var cached: Snapshot? = null
    private var generation = 0L
    private var inFlight: Deferred<MangaFireV2SessionMaterial?>? = null

    init {
        require(validityWindowMs > 0L) { "MangaFire v2 material validity window must be positive" }
    }

    override fun prefetch() {
        scope.launch {
            runCatching { current() }
        }
    }

    override fun preparing(): Boolean = inFlight?.isActive == true && cached == null

    override suspend fun current(): MangaFireV2SessionMaterial? = awaitLoad(force = false, seenGeneration = null)

    override suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial? {
        val seen = mutex.withLock { cached?.generation }
        return awaitLoad(force = true, seenGeneration = seen)
    }

    private suspend fun awaitLoad(
        force: Boolean,
        seenGeneration: Long?,
    ): MangaFireV2SessionMaterial? {
        val deferred = mutex.withLock {
            val existing = cached
            if (!force && existing != null && existing.isValid(clockMs())) {
                return existing.material
            }
            if (force && existing != null && existing.generation != seenGeneration && existing.isValid(clockMs())) {
                return existing.material
            }
            if (force) cached = null
            inFlight?.takeIf { it.isActive } ?: startLoad()
        }
        return deferred.await()
    }

    private fun startLoad(): Deferred<MangaFireV2SessionMaterial?> {
        lateinit var deferred: Deferred<MangaFireV2SessionMaterial?>
        deferred = scope.async(start = CoroutineStart.LAZY) {
            loadAndStore(deferred)
        }
        inFlight = deferred
        deferred.start()
        return deferred
    }

    private suspend fun loadAndStore(
        owner: Deferred<MangaFireV2SessionMaterial?>,
    ): MangaFireV2SessionMaterial? {
        val loaded = try {
            loader()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        mutex.withLock {
            if (loaded != null) {
                generation += 1
                cached = Snapshot(loaded, generation, clockMs() + validityWindowMs)
            }
            if (inFlight === owner) {
                inFlight = null
            }
        }
        return loaded
    }

    private class Snapshot(
        val material: MangaFireV2SessionMaterial,
        val generation: Long,
        private val expiresAtMs: Long,
    ) {
        fun isValid(nowMs: Long): Boolean = nowMs < expiresAtMs
    }

    companion object {
        const val DEFAULT_VALIDITY_WINDOW_MS = 10 * 60 * 1000L
    }
}
