package tachiyomi.domain.tsuzuki.provider.reading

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
