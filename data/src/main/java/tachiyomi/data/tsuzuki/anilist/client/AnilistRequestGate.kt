package tachiyomi.data.tsuzuki.anilist.client

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Headers
import java.util.concurrent.atomic.AtomicLong

/**
 * Conservative per-process pacing for AniList's currently degraded public API limit.
 * Server-provided reset/retry headers always take precedence over the local interval.
 */
@SingleIn(AppScope::class)
class AnilistRequestGate internal constructor(
    private val nowMillis: () -> Long,
) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    private val mutex = Mutex()
    private var nextAllowedAtMillis = 0L
    private val serverBlockedUntilMillis = AtomicLong(0L)

    suspend fun acquire() {
        mutex.withLock {
            while (true) {
                val now = nowMillis()
                val waitUntil = maxOf(nextAllowedAtMillis, serverBlockedUntilMillis.get())
                val waitMillis = (waitUntil - now).coerceAtLeast(0L)
                if (waitMillis == 0L) {
                    nextAllowedAtMillis = now + MINIMUM_INTERVAL_MILLIS
                    break
                }
                // A previous response may extend the server block while this caller is suspended.
                delay(waitMillis)
            }
        }
    }

    fun observe(headers: Headers) {
        val remaining = headers["X-RateLimit-Remaining"]?.toLongOrNull()
        val resetAt = headers["X-RateLimit-Reset"]?.toLongOrNull()?.times(1000L)
        if (remaining == 0L && resetAt != null) {
            serverBlockedUntilMillis.updateAndGet { maxOf(it, resetAt) }
        }
    }

    fun blockForRateLimit(
        retryAfterSeconds: Long?,
        resetAtEpochSeconds: Long?,
    ) {
        val now = nowMillis()
        val retryUntil = retryAfterSeconds
            ?.coerceAtLeast(0L)
            ?.let { now + it * 1000L }
        val resetUntil = resetAtEpochSeconds
            ?.coerceAtLeast(0L)
            ?.times(1000L)
        val blockedUntil = listOfNotNull(retryUntil, resetUntil).maxOrNull() ?: (now + DEFAULT_RATE_LIMIT_BLOCK_MILLIS)
        serverBlockedUntilMillis.updateAndGet { maxOf(it, blockedUntil) }
    }

    companion object {
        private const val MINIMUM_INTERVAL_MILLIS = 2_100L
        private const val DEFAULT_RATE_LIMIT_BLOCK_MILLIS = 60_000L
    }
}
