package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

/**
 * Size-only projection for the reviewed code17/18 inventory endpoints. Retains every row
 * (including invalid rows), the source pagination fields and adapter-consumed evidence.
 * No filtering, new network permission, or inferred terminal page.
 */
internal object MangaAllChapterResponseProjection {
    const val MAX_UPSTREAM_CHARS = 2 * 1024 * 1024
    private const val MAX_ROWS = 16_000
    private const val MAX_DEPTH = 64

    enum class Shape { MANGADEX, ATSUMARU }

    fun shape(method: ProviderHttpMethod, url: HttpUrl): Shape? {
        if (method != ProviderHttpMethod.GET || url.scheme != "https" || url.port != 443) return null
        return when {
            url.host == "api.mangadex.org" && url.encodedPath == "/chapter" &&
                url.queryParameterNames == setOf(
                    "manga",
                    "translatedLanguage[]",
                    "includes[]",
                    "contentRating[]",
                    "order[chapter]",
                    "limit",
                    "offset",
                ) &&
                url.queryParameterValues("includes[]") == listOf("scanlation_group") &&
                url.queryParameterValues("contentRating[]") == listOf("safe", "suggestive") &&
                url.queryParameterValues("order[chapter]") == listOf("asc") &&
                url.queryParameterValues("manga").size == 1 &&
                url.queryParameterValues("translatedLanguage[]").size == 1 &&
                url.queryParameterValues("limit") == listOf("50") &&
                url.queryParameterValues("offset").size == 1 -> Shape.MANGADEX
            // The exact lookup coverage preview uses a smaller page, without
            // the scanlation-group expansion or chapter sort parameters.
            url.host == "api.mangadex.org" && url.encodedPath == "/chapter" &&
                url.queryParameterNames == setOf(
                    "manga",
                    "translatedLanguage[]",
                    "contentRating[]",
                    "limit",
                    "offset",
                ) &&
                url.queryParameterValues("contentRating[]") == listOf("safe", "suggestive") &&
                url.queryParameterValues("manga").size == 1 &&
                url.queryParameterValues("translatedLanguage[]").size == 1 &&
                url.queryParameter("translatedLanguage[]") in setOf("en", "pt-br", "pt", "es") &&
                url.queryParameterValues("limit") == listOf("12") &&
                url.queryParameterValues("offset").size == 1 -> Shape.MANGADEX
            url.host == "atsu.moe" && url.encodedPath == "/api/manga/allChapters" &&
                url.queryParameterNames == setOf("mangaId") &&
                url.queryParameterValues("mangaId").size == 1 -> Shape.ATSUMARU
            else -> null
        }
    }

    fun project(
        body: String,
        maxChars: Int,
        shape: Shape,
        inventoryTransport: Boolean = false,
    ): String {
        if (body.length > MAX_UPSTREAM_CHARS) responseLimit()
        if (body.length <= maxChars && fitsEnvelope(body, inventoryTransport) &&
            (!inventoryTransport || body.length <= ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS)
        ) {
            return body
        }
        requireBoundedNesting(body)
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: responseLimit()
        val key = if (shape == Shape.MANGADEX) "data" else "chapters"
        val rows = root[key] as? JsonArray ?: responseLimit()
        if (rows.size > MAX_ROWS || (shape == Shape.MANGADEX && rows.size > 50)) responseLimit()
        val result = JsonObject(
            root.filterKeys { it in if (shape == Shape.MANGADEX) mangaDexRoot else emptySet() } +
                (
                    key to JsonArray(
                        rows.map { row ->
                            when (shape) {
                                Shape.MANGADEX -> mangaDexRow(row)
                                Shape.ATSUMARU -> atsumaruRow(row)
                            }
                        },
                    )
                    ),
        ).toString()
        if (result.length > maxChars || !fitsEnvelope(result, inventoryTransport)) responseLimit()
        return result
    }

    private fun mangaDexRow(value: JsonElement): JsonElement {
        val row = value as? JsonObject ?: return value
        val fields = row.filterKeys { it in mangaDexFields }.toMutableMap()
        val attributes = fields["attributes"]
        if (attributes is JsonObject) {
            fields["attributes"] = JsonObject(attributes.filterKeys { it in mangaDexAttributes })
        }
        val relationships = fields["relationships"]
        if (relationships is JsonArray) {
            if (relationships.size > 256) responseLimit()
            fields["relationships"] = JsonArray(
                relationships.map { relation ->
                    val item = relation as? JsonObject ?: return@map relation
                    val kept = item.filterKeys { it in relationshipFields }.toMutableMap()
                    val attrs = kept["attributes"]
                    if (attrs is JsonObject) kept["attributes"] = JsonObject(attrs.filterKeys { it == "name" })
                    JsonObject(kept)
                },
            )
        }
        return JsonObject(fields)
    }

    private fun atsumaruRow(value: JsonElement): JsonElement {
        val row = value as? JsonObject ?: return value
        val fields = row.filterKeys { it in atsumaruFields }.toMutableMap()
        val group = fields["group"]
        if (group is JsonObject) fields["group"] = JsonObject(group.filterKeys { it == "name" })
        return JsonObject(fields)
    }

    private val mangaDexRoot = setOf("result", "offset", "limit", "total")
    private val mangaDexFields = setOf("id", "type", "attributes", "relationships")
    private val mangaDexAttributes = setOf(
        "translatedLanguage",
        "externalUrl",
        "chapter",
        "title",
        "publishAt",
        "readableAt",
        "createdAt",
    )
    private val relationshipFields = setOf("id", "type", "attributes")
    private val atsumaruFields = setOf("id", "mangaId", "language", "number", "title", "group", "createdAt")

    private fun requireBoundedNesting(body: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in body) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else {
                when (char) {
                    '"' -> quoted = true
                    '{', '[' -> if (++depth > MAX_DEPTH) responseLimit()
                    '}', ']' -> if (--depth < 0) responseLimit()
                }
            }
        }
        if (quoted || depth != 0) responseLimit()
    }

    private fun fitsEnvelope(body: String, inventoryTransport: Boolean): Boolean =
        runCatching {
            if (inventoryTransport) {
                ProviderHttpProtocol.encodeInventoryResponse(200, body)
            } else {
                ProviderHttpProtocol.encodeResponse(ProviderHttpResponse(200, body))
            }
        }.isSuccess

    private fun responseLimit(): Nothing =
        throw ProviderHostServiceException("Provider HTTP text response exceeds the size limit")
}
