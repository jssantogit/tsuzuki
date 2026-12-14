package tachiyomi.domain.tsuzuki.provider.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Code17/18 router V1 deferred terminal failure. This is not a successful
 * lookup, an edition grant or proof that any source is readable. It permits
 * the collector to keep previously decoded independent candidates for normal
 * provisional work verification when the exact zero-network failure arrives.
 */
internal object MangaAllDeferredLookupFailure {
    fun matches(cursor: ProviderCursor?, facet: String?, error: ProviderError): Boolean {
        if (facet !in setOf("en", "pt-br", "pt", "es") ||
            error.code != ProviderErrorCode.SOURCE_READ_ERROR ||
            error.sourceFailureCode == null
        ) {
            return false
        }
        val value = cursor?.value ?: return false
        if (value.length > 4096) return false
        val root = runCatching { Json.parseToJsonElement(value) as? JsonObject }.getOrNull() ?: return false
        if (root.keys != setOf("v", "facet", "remaining", "failure") ||
            root["v"] != JsonPrimitive(2) ||
            root["facet"] != JsonPrimitive(facet) ||
            root["remaining"] != JsonObject(emptyMap())
        ) {
            return false
        }
        val failure = root["failure"] as? JsonObject ?: return false
        if (failure.keys != setOf("code", "status") ||
            failure["code"] != JsonPrimitive(error.sourceFailureCode.name)
        ) {
            return false
        }
        val status = error.httpStatus
        if (status != null && (status !in 100..599 || status in 200..299)) return false
        if (error.sourceFailureCode in setOf(
                ProviderLookupFailureCode.INVALID_RESPONSE,
                ProviderLookupFailureCode.UNCLASSIFIED_ERROR,
            ) && status != null
        ) {
            return false
        }
        return failure["status"] == (status?.let(::JsonPrimitive) ?: JsonNull)
    }
}
