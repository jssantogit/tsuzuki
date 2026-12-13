package tachiyomi.domain.tsuzuki.provider.reading

import kotlinx.coroutines.currentCoroutineContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Host-only correlation across dispatcher changes. Never serialized into a script request.
 * It carries an opaque title reference and a collection target, not authorization.
 */
class ProviderReadingDiagnosticScope(
    val targetOperationId: String,
    val canonicalTitleRef: String?,
    val requestedLanguage: String?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ProviderReadingDiagnosticScope>
}

/** Host-only guard for one acquisition; once invalidated it cannot become current again. */
internal class ProviderCollectionIdentityGuard(
    val canonicalTitleId: String,
    private val check: suspend () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    private val invalidated = AtomicBoolean(false)

    suspend fun isCurrent(): Boolean {
        if (invalidated.get()) return false
        if (!check()) invalidated.set(true)
        return !invalidated.get()
    }

    companion object Key : CoroutineContext.Key<ProviderCollectionIdentityGuard>
}

internal suspend fun providerCollectionIdentityCurrent(canonicalTitleId: String): Boolean {
    val guard = currentCoroutineContext()[ProviderCollectionIdentityGuard] ?: return true
    return guard.canonicalTitleId == canonicalTitleId && guard.isCurrent()
}

internal class ProviderCollectionIdentityChanged : IllegalStateException("Provider collection identity changed")

internal suspend fun requireProviderCollectionIdentityCurrent(canonicalTitleId: String) {
    if (!providerCollectionIdentityCurrent(canonicalTitleId)) throw ProviderCollectionIdentityChanged()
}
