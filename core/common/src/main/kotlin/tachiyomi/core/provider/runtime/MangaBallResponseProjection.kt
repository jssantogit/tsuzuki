package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl

/**
 * Lossless projection of fields consumed by the MangaBall inventory adapter.
 * Only the exact MangaALL HTTPS endpoint is eligible. Never truncate rows,
 * infer a language, fabricate a terminal cursor, or expand the IPC budget.
 */
internal object MangaBallResponseProjection {
    const val MAX_UPSTREAM_CHARS = 2 * 1024 * 1024

    // Smoke6: three public inventories crossed the old 2 MiB raw bound in
    // 21 lookup requests. Only exact, invocation-scoped work requests may
    // acquire a larger raw body; the projected body and wire limits stay fixed.
    const val MAX_SCOPED_UPSTREAM_CHARS = 8 * 1024 * 1024
    private const val MAX_ROWS = 16_000
    private const val MAX_STRUCTURAL_TOKENS = 1_000_000

    fun upstreamLimit(scope: MangaBallInventoryScope?, inventoryTransport: Boolean): Int =
        if (inventoryTransport && scope?.workId != null) MAX_SCOPED_UPSTREAM_CHARS else MAX_UPSTREAM_CHARS

    fun applies(providerId: String, method: ProviderHttpMethod, url: HttpUrl): Boolean =
        providerId == "app.tsuzuki.mangaall" &&
            method == ProviderHttpMethod.POST &&
            url.scheme == "https" &&
            url.host == "mangaball.net" &&
            url.port == 443 &&
            url.encodedPath == "/api/v1/chapter/chapter-listing-by-title-id" &&
            url.encodedQuery == null

    fun operation(
        providerId: String,
        method: ProviderHttpMethod,
        url: HttpUrl,
    ): ProviderMangaBallHttpOperation? {
        if (providerId != "app.tsuzuki.mangaall" ||
            url.scheme != "https" || url.host != "mangaball.net" || url.port != 443
        ) {
            return null
        }
        if (applies(providerId, method, url)) return ProviderMangaBallHttpOperation.INVENTORY
        if (method != ProviderHttpMethod.GET) return null
        return when {
            url.encodedPath == "/api/v1/title/search-advanced" -> ProviderMangaBallHttpOperation.SEARCH
            detailPath.matches(url.encodedPath) -> ProviderMangaBallHttpOperation.DETAIL
            url.encodedPath == "/api/v1/chapter-detail" -> ProviderMangaBallHttpOperation.READER_ACCESS
            else -> null
        }
    }

    private val detailPath = Regex("/api/v1/title/detail/[A-Za-z0-9_-]{1,128}")

    fun project(
        body: String,
        maxChars: Int,
        scope: MangaBallInventoryScope? = null,
        inventoryTransport: Boolean = false,
    ): String {
        if (body.length > upstreamLimit(scope, inventoryTransport)) responseLimit()
        if (body.length <= maxChars && fitsEnvelope(body, inventoryTransport) &&
            (!inventoryTransport || body.length <= ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS)
        ) {
            return body
        }
        if (scope != null && scope.workId == null) responseLimit()
        requireBoundedNesting(body)
        // For expanded raw inputs, require a complete strict JSON document
        // before stripping irrelevant fields or translations.
        if (body.length > MAX_UPSTREAM_CHARS && !MangaAllFutureStrictJson.accepts(body)) responseLimit()
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: responseLimit()
        val grouped = root["ALL_CHAPTERS"] is JsonArray
        val key = if (grouped) "ALL_CHAPTERS" else "data"
        val rows = root[key] as? JsonArray ?: responseLimit()
        if (rows.size > MAX_ROWS) responseLimit()
        var scanned = 0
        fun translation(value: JsonElement): JsonElement? {
            if (++scanned > MAX_ROWS) responseLimit()
            val row = value as? JsonObject ?: if (scope == null) return value else responseLimit()
            if (scope != null) {
                // The JS adapter validates work and language BEFORE filtering.
                // Preserve that fail-closed contract even for other languages.
                val work = row["title_id"]
                if (work != null && work != JsonNull) {
                    val primitive = work as? JsonPrimitive ?: responseLimit()
                    if (primitive.content != scope.workId) responseLimit()
                }
                val languageValue = row["language"].takeUnless { it == JsonNull }
                    ?: row["lang"]
                val language = (languageValue as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.trim()?.lowercase()
                    ?.takeIf { it.isNotBlank() } ?: responseLimit()
                val normalized = if (language == "pt-pt") "pt" else language
                if (normalized != scope.language) return null
            }
            val fields = row.filterKeys { it in translationFields }.toMutableMap()
            val group = fields["group"]
            if (group is JsonObject) fields["group"] = JsonObject(group.filterKeys { it == "name" })
            return JsonObject(fields)
        }
        val projected = JsonArray(
            rows.mapNotNull { value ->
                if (!grouped) {
                    translation(value)
                } else {
                    val row = value as? JsonObject ?: responseLimit()
                    val children = row["translations"] as? JsonArray ?: responseLimit()
                    if (children.size > 64) responseLimit()
                    val translations = children.mapNotNull(::translation)
                    if (scope != null && translations.isEmpty()) {
                        null
                    } else {
                        JsonObject(
                            row.filterKeys { it in parentFields } +
                                ("translations" to JsonArray(translations)),
                        )
                    }
                }
            },
        )
        val result = JsonObject(root.filterKeys { it == "code" } + (key to projected)).toString()
        if (result.length > maxChars || !fitsEnvelope(result, inventoryTransport)) responseLimit()
        return result
    }

    private val translationFields = setOf(
        "id", "title_id", "language", "lang", "number", "name", "volume", "group", "created_at",
    )
    private val parentFields = setOf("number_float", "number", "title", "volume", "created_at")

    // Bound the host-side JSON parser as well as the wire size. Quoted braces
    // and escaped quotes do not count as structural nesting.
    private fun requireBoundedNesting(body: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        var tokens = 0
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
                    '{', '[' -> {
                        if (++depth > 64 || ++tokens > MAX_STRUCTURAL_TOKENS) responseLimit()
                    }
                    '}', ']' -> if (--depth < 0) responseLimit()
                    ',', ':' -> if (++tokens > MAX_STRUCTURAL_TOKENS) responseLimit()
                }
            }
        }
        if (depth != 0 || quoted) responseLimit()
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
