package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

/**
 * Size-only projection for the exact published MangaALL lookup shapes. The
 * adapters never consume the discarded descriptions, covers, tags or unrelated
 * document fields. Keep invalid rows, native identifiers, creators, format and
 * page totals; the JavaScript adapter remains the authority for validation.
 * This does not extend the ordinary response or Binder limits.
 */
internal object MangaAllLookupResponseProjection {
    const val MAX_UPSTREAM_CHARS = 2 * 1024 * 1024
    private val mangaDexDetailPath = Regex("/manga/[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val atsuId = Regex("[A-Za-z0-9_-]{1,64}")

    enum class Shape { MANGADEX_SEARCH, MANGADEX_DETAIL, ATSUMARU_SEARCH, ATSUMARU_DETAIL }

    fun shape(method: ProviderHttpMethod, url: HttpUrl): Shape? {
        if (method != ProviderHttpMethod.GET || url.scheme != "https" || url.port != 443) return null
        fun one(name: String): String? = url.queryParameterValues(name).singleOrNull()
        fun length(name: String, max: Int): Boolean = one(name)?.length?.let { it in 1..max } == true
        fun number(name: String, range: IntRange): Boolean = one(name)?.toIntOrNull()?.let { it in range } == true
        return when {
            url.host == "api.mangadex.org" && url.encodedPath == "/manga" &&
                url.queryParameterNames == setOf("title", "limit", "offset") &&
                length("title", 1024) && one("limit") == "25" &&
                number("offset", 0..9_900) -> Shape.MANGADEX_SEARCH
            url.host == "api.mangadex.org" && mangaDexDetailPath.matches(url.encodedPath) &&
                url.queryParameterNames == setOf("includes[]") &&
                url.queryParameterValues("includes[]") == listOf("author", "artist") -> Shape.MANGADEX_DETAIL
            url.host == "atsu.moe" && url.encodedPath == "/collections/manga/documents/search" &&
                url.queryParameterNames == setOf("q", "query_by", "page", "per_page") &&
                length("q", 160) && one("query_by") == "title,englishTitle,otherNames" &&
                number("page", 1..999) && one("per_page") == "24" -> Shape.ATSUMARU_SEARCH
            url.host == "atsu.moe" && url.encodedPath == "/api/manga/page" &&
                url.queryParameterNames == setOf("id") &&
                one("id")?.let(atsuId::matches) == true -> Shape.ATSUMARU_DETAIL
            else -> null
        }
    }

    fun project(body: String, maxChars: Int, shape: Shape): String {
        if (body.length > MAX_UPSTREAM_CHARS) responseLimit()
        if (body.length <= maxChars && fitsEnvelope(body)) return body
        if (!MangaAllFutureStrictJson.accepts(body)) responseLimit()
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: responseLimit()
        val projected = when (shape) {
            Shape.MANGADEX_SEARCH -> JsonObject(
                root.filterKeys { it in mangaDexPageFields } +
                    ("data" to mapRows(root["data"], 25, ::mangaDexSearchRow)),
            )
            Shape.MANGADEX_DETAIL -> JsonObject(
                root.filterKeys { it == "result" } +
                    ("data" to mangaDexDetailRow(root["data"] ?: responseLimit())),
            )
            Shape.ATSUMARU_SEARCH -> JsonObject(
                root.filterKeys { it == "found" } +
                    ("hits" to mapRows(root["hits"], 24, ::atsumaruHit)),
            )
            Shape.ATSUMARU_DETAIL -> JsonObject(
                mapOf("mangaPage" to atsumaruDetailRow(root["mangaPage"] ?: responseLimit())),
            )
        }.toString()
        if (projected.length > maxChars || !fitsEnvelope(projected)) responseLimit()
        return projected
    }

    private fun mapRows(value: JsonElement?, max: Int, transform: (JsonElement) -> JsonElement): JsonArray {
        val rows = value as? JsonArray ?: responseLimit()
        if (rows.size > max) responseLimit()
        return JsonArray(rows.map(transform))
    }

    private fun mangaDexSearchRow(value: JsonElement): JsonElement = mangaDexRow(value, detail = false)

    private fun mangaDexDetailRow(value: JsonElement): JsonElement = mangaDexRow(value, detail = true)

    private fun mangaDexRow(value: JsonElement, detail: Boolean): JsonElement {
        val row = value as? JsonObject ?: return value
        val fields = row.filterKeys { it in mangaDexRowFields || (detail && it == "relationships") }.toMutableMap()
        val attrs = fields["attributes"]
        if (attrs is JsonObject) fields["attributes"] = JsonObject(attrs.filterKeys { it in mangaDexTitleFields })
        val relations = fields["relationships"]
        if (relations is JsonArray) {
            if (relations.size > 256) responseLimit()
            fields["relationships"] = JsonArray(
                relations.map { relation ->
                    val item = relation as? JsonObject ?: return@map relation
                    val kept = item.filterKeys { it in mangaDexRelationshipFields }.toMutableMap()
                    val attributes = kept["attributes"]
                    if (attributes is JsonObject) {
                        kept["attributes"] = JsonObject(attributes.filterKeys { it == "name" })
                    }
                    JsonObject(kept)
                },
            )
        }
        return JsonObject(fields)
    }

    private fun atsumaruHit(value: JsonElement): JsonElement {
        val hit = value as? JsonObject ?: return value
        val document = hit["document"] ?: return JsonObject(emptyMap())
        return JsonObject(
            mapOf(
                "document" to if (document is JsonObject) {
                    JsonObject(document.filterKeys { it in atsumaruSearchFields })
                } else {
                    document
                },
            ),
        )
    }

    private fun atsumaruDetailRow(value: JsonElement): JsonElement {
        val row = value as? JsonObject ?: return value
        val fields = row.filterKeys { it in atsumaruDetailFields }.toMutableMap()
        val authors = fields["authors"]
        if (authors is JsonArray) {
            if (authors.size > 256) responseLimit()
            fields["authors"] = JsonArray(
                authors.map { author ->
                    if (author is JsonObject) JsonObject(author.filterKeys { it in authorFields }) else author
                },
            )
        }
        return JsonObject(fields)
    }

    private val mangaDexPageFields = setOf("result", "offset", "limit", "total")
    private val mangaDexRowFields = setOf("id", "type", "attributes")
    private val mangaDexTitleFields = setOf("title", "altTitles")
    private val mangaDexRelationshipFields = setOf("id", "type", "attributes")
    private val atsumaruSearchFields = setOf("id", "title", "englishTitle", "otherNames", "type", "medium")
    private val atsumaruDetailFields = atsumaruSearchFields + "authors"
    private val authorFields = setOf("name", "type")

    private fun fitsEnvelope(body: String): Boolean =
        runCatching { ProviderHttpProtocol.encodeResponse(ProviderHttpResponse(200, body)) }.isSuccess

    private fun responseLimit(): Nothing =
        throw ProviderHostServiceException("Provider HTTP text response exceeds the size limit")
}
