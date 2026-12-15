package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Content-free shape classification for the public WebComics JSON API. */
internal object WebcomicsResponseShape {

    fun inspect(
        text: String,
        operation: ProviderMangaAllHttpOperation,
        requestBody: String?,
    ): ProviderWebcomicsResponseShape {
        if (text.isEmpty()) return ProviderWebcomicsResponseShape.EMPTY
        if (text.encodeToByteArray().size > ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS) {
            return ProviderWebcomicsResponseShape.UTF8_BYTES_OVER_192K
        }
        if (!MangaAllFutureStrictJson.accepts(text)) return ProviderWebcomicsResponseShape.INVALID_JSON
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            ?: return ProviderWebcomicsResponseShape.INVALID_JSON
        val envelope = root as? JsonObject ?: return ProviderWebcomicsResponseShape.NON_OBJECT
        val code = (envelope["code"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: return ProviderWebcomicsResponseShape.MISSING_INTEGER_CODE
        if (code == 1208) return ProviderWebcomicsResponseShape.LOCKED_1208
        if (code != 1000) return ProviderWebcomicsResponseShape.OTHER_CODE
        val data = envelope["data"]
        if (data == null || data == JsonNull) return ProviderWebcomicsResponseShape.SUCCESS_DATA_MISSING
        val payload = data as? JsonObject ?: return ProviderWebcomicsResponseShape.SUCCESS_DATA_NOT_OBJECT
        val requestedBookId = requestBody.bookIdOrNull()
        return when (operation) {
            ProviderMangaAllHttpOperation.SEARCH -> {
                val list = payload["list"] as? JsonArray
                    ?: return ProviderWebcomicsResponseShape.SEARCH_LIST_MISSING
                if (list.size > 20) return ProviderWebcomicsResponseShape.SEARCH_LIST_TOO_LARGE
                val next = payload.paginationNext()
                    ?: return ProviderWebcomicsResponseShape.SEARCH_PAGINATION_INVALID
                if (list.isEmpty() && next) {
                    ProviderWebcomicsResponseShape.SEARCH_PAGINATION_INVALID
                } else if (list.isEmpty()) {
                    ProviderWebcomicsResponseShape.SEARCH_EMPTY_TERMINAL
                } else {
                    ProviderWebcomicsResponseShape.SEARCH_VALID
                }
            }
            ProviderMangaAllHttpOperation.DETAIL -> {
                val name = (payload["name"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.trim().orEmpty()
                if (name.isEmpty()) return ProviderWebcomicsResponseShape.DETAIL_NAME_MISSING
                if (name.length > 160) return ProviderWebcomicsResponseShape.DETAIL_NAME_TOO_LONG
                if (requestedBookId != null && payload.hasMismatchedBookId(requestedBookId)) {
                    return ProviderWebcomicsResponseShape.DETAIL_BOOK_ID_MISMATCH
                }
                if (requestedBookId == null || payload["book_id"] == null || payload["book_id"] == JsonNull) {
                    // The adapter may still accept an exact search-title match;
                    // HTTP shape alone cannot corroborate the work in this case.
                    ProviderWebcomicsResponseShape.DETAIL_IDENTITY_UNATTESTED
                } else {
                    ProviderWebcomicsResponseShape.DETAIL_VALID
                }
            }
            ProviderMangaAllHttpOperation.INVENTORY -> {
                val list = payload["list"] as? JsonArray
                    ?: return ProviderWebcomicsResponseShape.INVENTORY_LIST_MISSING
                if (list.size > 200) return ProviderWebcomicsResponseShape.INVENTORY_LIST_TOO_LARGE
                if (requestedBookId != null && payload.hasMismatchedBookId(requestedBookId)) {
                    return ProviderWebcomicsResponseShape.INVENTORY_BOOK_ID_MISMATCH
                }
                // Code18 accepts absent/null next on inventory (unlike search).
                // A short page is terminal; a full page requires another request.
                val nextValue = (payload["pagination"] as? JsonObject)?.get("next")
                if (nextValue == null || nextValue == JsonNull) {
                    return if (list.size < 200) {
                        ProviderWebcomicsResponseShape.INVENTORY_IMPLICIT_TERMINAL
                    } else {
                        ProviderWebcomicsResponseShape.INVENTORY_IMPLICIT_CONTINUATION
                    }
                }
                val next = payload.paginationNext()
                    ?: return ProviderWebcomicsResponseShape.INVENTORY_PAGINATION_INVALID
                if (list.isEmpty() && next) {
                    ProviderWebcomicsResponseShape.INVENTORY_PAGINATION_INVALID
                } else if (list.isEmpty()) {
                    ProviderWebcomicsResponseShape.INVENTORY_EMPTY_TERMINAL
                } else {
                    ProviderWebcomicsResponseShape.INVENTORY_VALID
                }
            }
            ProviderMangaAllHttpOperation.READER_ACCESS -> {
                val images = payload["images"] as? JsonArray
                    ?: return ProviderWebcomicsResponseShape.READER_IMAGES_MISSING
                when {
                    images.isEmpty() -> ProviderWebcomicsResponseShape.READER_IMAGES_EMPTY
                    images.size > 5_000 -> ProviderWebcomicsResponseShape.READER_IMAGES_TOO_LARGE
                    else -> ProviderWebcomicsResponseShape.READER_VALID
                }
            }
        }
    }

    private fun JsonObject.paginationNext(): Boolean? =
        (this["pagination"] as? JsonObject)?.get("next")?.let {
            (it as? JsonPrimitive)?.takeUnless { primitive -> primitive.isString }?.booleanOrNull
        }

    private fun JsonObject.hasMismatchedBookId(requestedBookId: String): Boolean {
        val returned = this["book_id"] ?: return false
        if (returned == JsonNull) return false
        val primitive = returned as? JsonPrimitive ?: return true
        return !primitive.isString || primitive.content != requestedBookId
    }

    private fun String?.bookIdOrNull(): String? {
        val body = this ?: return null
        if (!MangaAllFutureStrictJson.accepts(body)) return null
        val objectValue = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return null
        return (objectValue["book_id"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf(String::isNotBlank)
    }
}
