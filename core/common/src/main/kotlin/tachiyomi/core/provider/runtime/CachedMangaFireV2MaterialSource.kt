package tachiyomi.core.provider.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide cache of MangaFire v2 session material.
 * Material expires after [validityWindowMs] or when the site retires the key.
 * Concurrent callers share one in-flight fetch; cancellation does not store a
 * partial snapshot.
 */
class CachedMangaFireV2MaterialSource(
    private val loader: suspend () -> MangaFireV2SessionMaterial?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val validityWindowMs: Long = DEFAULT_VALIDITY_WINDOW_MS,
) : MangaFireV2MaterialSource {

    private val mutex = Mutex()
    private var cached: Snapshot? = null
    private var generation = 0L

    init {
        require(validityWindowMs > 0L) { "MangaFire v2 material validity window must be positive" }
    }

    override suspend fun current(): MangaFireV2SessionMaterial? = mutex.withLock {
        cached?.takeIf { it.isValid(clockMs()) }?.material ?: loadAndStore()
    }

    override suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial? {
        val seen = mutex.withLock { cached?.generation }
        return mutex.withLock {
            val existing = cached
            if (existing != null && existing.generation != seen && existing.isValid(clockMs())) {
                existing.material
            } else {
                cached = null
                loadAndStore()
            }
        }
    }

    private suspend fun loadAndStore(): MangaFireV2SessionMaterial? {
        val loaded = try {
            loader()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (loaded != null) {
            generation += 1
            cached = Snapshot(loaded, generation, clockMs() + validityWindowMs)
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
