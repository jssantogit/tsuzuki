package tachiyomi.core.provider.runtime

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Host-side cancellable backpressure before allocating Binder descriptors or
 * invoking the isolated runtime. Per-provider waiters cannot occupy global slots.
 */
class ProviderInvocationAdmission(
    maxGlobalInvocations: Int = ProviderInvocationLimiter.DEFAULT_GLOBAL_INVOCATIONS,
    private val maxInvocationsPerProvider: Int = ProviderInvocationLimiter.DEFAULT_PROVIDER_INVOCATIONS,
) {
    private val global = Semaphore(maxGlobalInvocations)
    private val providers = mutableMapOf<String, ProviderQueue>()

    init {
        require(maxInvocationsPerProvider in 1..maxGlobalInvocations)
    }

    suspend fun <T> withSlot(providerId: String, block: suspend () -> T): T {
        val queue = synchronized(providers) {
            providers.getOrPut(providerId) { ProviderQueue(Semaphore(maxInvocationsPerProvider)) }
                .also { it.users++ }
        }
        try {
            return queue.semaphore.withPermit {
                global.withPermit { block() }
            }
        } finally {
            synchronized(providers) {
                queue.users--
                if (queue.users == 0) providers.remove(providerId)
            }
        }
    }

    private class ProviderQueue(val semaphore: Semaphore, var users: Int = 0)
}
