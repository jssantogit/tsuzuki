package tachiyomi.data.tsuzuki.catalog

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo
import tachiyomi.domain.tsuzuki.catalog.repository.ClearLogoRepository
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ClearLogoRepositoryImpl(
    private val database: Database,
    network: NetworkHelper,
    private val json: Json,
) : ClearLogoRepository {

    private val client = network.client
    private val lookupMutex = Mutex()

    override suspend fun resolve(identity: CatalogTitleIdentity): ClearLogo? {
        val identityKey = identity.clearLogoLookupKey() ?: return null
        return lookupMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = database.tsuzuki_clear_logo_cacheQueries
                .getTsuzukiClearLogoCache(identityKey, ::mapCache)
                .awaitAsOneOrNull()
            if (cached != null && cached.expiresAt > now) return@withLock cached.logo()

            val stale = cached?.logo()
            try {
                val resolved = resolveLive(identity)
                database.tsuzuki_clear_logo_cacheQueries.upsertTsuzukiClearLogoCache(
                    identityKey = identityKey,
                    status = if (resolved == null) STATUS_NOT_FOUND else STATUS_FOUND,
                    wikidataId = resolved?.wikidataId,
                    fileTitle = resolved?.fileTitle,
                    imageUrl = resolved?.imageUrl,
                    sourcePage = resolved?.sourcePage,
                    licenseName = resolved?.licenseName,
                    licenseUrl = resolved?.licenseUrl,
                    attribution = resolved?.attribution,
                    trademarkNotice = resolved?.trademarkNotice ?: false,
                    checkedAt = now,
                    expiresAt = now + if (resolved == null) NEGATIVE_TTL_MILLIS else POSITIVE_TTL_MILLIS,
                )
                resolved
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                stale
            }
        }
    }

    private suspend fun resolveLive(identity: CatalogTitleIdentity): ClearLogo? {
        val identifiers = identity.clearLogoIdentifiers().orEmpty()
        if (identifiers.isEmpty()) return null
        val wikidataId = findWikidataItem(identifiers) ?: return null
        val logos = findWikidataLogos(wikidataId, identity) ?: return null
        for (logoUri in logos) {
            val fileTitle = parseCommonsFileTitle(logoUri) ?: continue
            val candidate = fetchCommonsLogo(wikidataId, fileTitle)
            if (candidate != null) return candidate
        }
        return null
    }

    private suspend fun findWikidataItem(
        identifiers: List<tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId>,
    ): String? {
        val values = identifiers.joinToString("\n") { "(wdt:${it.propertyId} \"${it.value}\")" }
        val query = """
            SELECT DISTINCT ?item WHERE {
              VALUES (?property ?externalId) {
                $values
              }
              ?item ?property ?externalId .
            }
            LIMIT 50
        """.trimIndent()
        val root = executeJson(
            sparqlUrl(query),
            accept = "application/sparql-results+json",
        )
        val qids = root.bindings()
            .mapNotNull { it["item"]?.value() }
            .mapNotNull(::wikidataIdFromUri)
            .distinct()
        return qids.singleOrNull()
    }

    private suspend fun findWikidataLogos(
        wikidataId: String,
        identity: CatalogTitleIdentity,
    ): List<String>? {
        if (!WIKIDATA_ID.matches(wikidataId)) return null
        val allowedTypes = allowedWikidataTypes(identity)
        if (allowedTypes.isEmpty()) return null
        val values = allowedTypes.joinToString(" ") { "wd:$it" }
        val query = """
            SELECT DISTINCT ?logo WHERE {
              wd:$wikidataId wdt:P31 ?type ;
                wdt:P154 ?logo .
              VALUES ?type { $values }
            }
            LIMIT 12
        """.trimIndent()
        val root = executeJson(
            sparqlUrl(query),
            accept = "application/sparql-results+json",
        )
        return root.bindings()
            .mapNotNull { it["logo"]?.value() }
            .distinct()
            .take(MAX_LOGO_CANDIDATES)
            .takeIf(List<String>::isNotEmpty)
    }

    private suspend fun fetchCommonsLogo(
        wikidataId: String,
        fileTitle: String,
    ): ClearLogo? {
        val url = commonsApi.newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("prop", "imageinfo|categories")
            .addQueryParameter("titles", "File:$fileTitle")
            .addQueryParameter("iiprop", "url|size|mime|extmetadata")
            .addQueryParameter("iiurlwidth", THUMBNAIL_WIDTH.toString())
            .addQueryParameter(
                "iiextmetadatafilter",
                "LicenseShortName|LicenseUrl|Artist|Credit|ImageDescription|Restrictions|UsageTerms|AttributionRequired",
            )
            .addQueryParameter("cllimit", "max")
            .build()
        val root = executeJson(url, accept = "application/json")
        val page = root["query"]?.jsonObject
            ?.get("pages")?.jsonArray?.firstOrNull()?.jsonObject
            ?: return null
        if (page["missing"] != null) return null
        val imageInfo = page["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val metadata = imageInfo["extmetadata"]?.jsonObject ?: return null

        val originalMime = imageInfo["mime"].value()
        val thumbnailMime = imageInfo["thumbmime"].value()
        if (originalMime !in ALLOWED_SOURCE_MIME_TYPES || thumbnailMime !in ALLOWED_THUMBNAIL_MIME_TYPES) {
            return null
        }
        val width = imageInfo["width"]?.jsonPrimitive?.intOrNull ?: return null
        val height = imageInfo["height"]?.jsonPrimitive?.intOrNull ?: return null
        val size = imageInfo["size"]?.jsonPrimitive?.longOrNull ?: return null
        if (width !in MIN_LOGO_WIDTH..MAX_IMAGE_SIDE || height !in MIN_LOGO_HEIGHT..MAX_IMAGE_SIDE) return null
        if (size !in 1..MAX_SOURCE_BYTES) return null

        val imageUrl = imageInfo["thumburl"].value()?.takeIf(::isTrustedThumbnailUrl) ?: return null
        val licenseName = metadata.extValue("LicenseShortName")?.let(::normalizeLicense) ?: return null
        val licenseUrl = metadata.extValue("LicenseUrl")?.takeIf(::isHttpsUrl)
        val attribution = metadata.extValue("Artist")
            ?.let(::plainText)
            ?.takeIf(String::isNotBlank)
            ?: metadata.extValue("Credit")?.let(::plainText)?.takeIf(String::isNotBlank)
        if (requiresAttribution(licenseName) && attribution.isNullOrBlank()) return null

        val description = metadata.extValue("ImageDescription")?.let(::plainText).orEmpty()
        val categories = page["categories"]?.jsonArray.orEmpty().mapNotNull { category ->
            category.jsonObject["title"]?.jsonPrimitive?.contentOrNull
        }
        if (!hasMangaEvidence(description, categories)) return null

        val restrictions = metadata.extValue("Restrictions").orEmpty()
        val trademarkNotice = restrictions.contains("trademark", ignoreCase = true) ||
            categories.any { it.contains("with trademark", ignoreCase = true) }
        val sourcePage = commonsFilePage(fileTitle)

        return ClearLogo(
            wikidataId = wikidataId,
            fileTitle = fileTitle,
            imageUrl = imageUrl,
            sourcePage = sourcePage,
            licenseName = licenseName,
            licenseUrl = licenseUrl,
            attribution = attribution,
            trademarkNotice = trademarkNotice,
        )
    }

    private suspend fun executeJson(url: HttpUrl, accept: String): JsonObject = withTimeout(REQUEST_TIMEOUT_MILLIS) {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", accept)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Encoding", "gzip")
            .build()
        client.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw IOException("ClearLogo source returned HTTP ${response.code}")
            json.parseToJsonElement(response.body.string()).jsonObject
        }
    }

    private fun sparqlUrl(query: String): HttpUrl = wikidataEndpoint.newBuilder()
        .addQueryParameter("query", query)
        .addQueryParameter("format", "json")
        .build()

    private fun allowedWikidataTypes(identity: CatalogTitleIdentity): Set<String> = when (identity.format) {
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANGA -> setOf(
            "Q8274",
            "Q21198342",
            "Q21202185",
            "Q114830535",
            "Q470137",
        )
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.ONE_SHOT -> setOf("Q21202185", "Q8274")
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANHWA -> setOf("Q74262765", "Q562214")
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANHUA -> setOf(
            "Q754669",
            "Q137637896",
            "Q133863495",
            "Q137644978",
        )
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.DOUJIN -> setOf("Q8274", "Q21202185")
        tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.WEBTOON -> setOf("Q7978994")
        else -> emptySet()
    }

    private fun parseCommonsFileTitle(uri: String): String? {
        val parsed = runCatching { java.net.URI(uri) }.getOrNull() ?: return null
        if (parsed.host !in setOf("commons.wikimedia.org", "www.wikimedia.org")) return null
        val rawPath = parsed.rawPath ?: return null
        val prefix = "/wiki/Special:FilePath/"
        if (!rawPath.startsWith(prefix)) return null
        val encoded = rawPath.removePrefix(prefix)
        if (encoded.isBlank()) return null
        return URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8)
            .replace('_', ' ')
            .takeIf(String::isNotBlank)
    }

    private fun mapCache(
        identityKey: String,
        status: String,
        wikidataId: String?,
        fileTitle: String?,
        imageUrl: String?,
        sourcePage: String?,
        licenseName: String?,
        licenseUrl: String?,
        attribution: String?,
        trademarkNotice: Boolean,
        checkedAt: Long,
        expiresAt: Long,
    ) = CachedClearLogo(
        identityKey = identityKey,
        status = status,
        logo = if (
            status == STATUS_FOUND && wikidataId != null && fileTitle != null &&
            imageUrl != null && sourcePage != null && licenseName != null
        ) {
            ClearLogo(
                wikidataId = wikidataId,
                fileTitle = fileTitle,
                imageUrl = imageUrl,
                sourcePage = sourcePage,
                licenseName = licenseName,
                licenseUrl = licenseUrl,
                attribution = attribution,
                trademarkNotice = trademarkNotice,
            )
        } else {
            null
        },
        checkedAt = checkedAt,
        expiresAt = expiresAt,
    )

    private data class CachedClearLogo(
        val identityKey: String,
        val status: String,
        val logo: ClearLogo?,
        val checkedAt: Long,
        val expiresAt: Long,
    ) {
        fun logo(): ClearLogo? = logo
    }

    private fun JsonObject.bindings(): JsonArray = this["results"]?.jsonObject
        ?.get("bindings")?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.extValue(key: String): String? = this[key]?.jsonObject
        ?.get("value")?.jsonPrimitive?.contentOrNull

    private fun kotlinx.serialization.json.JsonElement?.value(): String? =
        this?.jsonPrimitive?.contentOrNull

    private fun wikidataIdFromUri(uri: String): String? =
        uri.substringAfterLast("/entity/", "").takeIf(WIKIDATA_ID::matches)

    private fun normalizeLicense(value: String): String? {
        val normalized = plainText(value).uppercase().replace("CREATIVE COMMONS", "CC")
            .replace(Regex("\\s+"), " ").trim()
        if (normalized == "PUBLIC DOMAIN" || normalized == "PUBLIC DOMAIN MARK") return "Public domain"
        if (normalized.startsWith("CC0")) return "CC0"
        return normalized.takeIf { LICENSE_PATTERN.matches(it) }
    }

    private fun requiresAttribution(licenseName: String): Boolean =
        licenseName.startsWith("CC BY", ignoreCase = true)

    private fun hasMangaEvidence(description: String, categories: List<String>): Boolean {
        val mangaEvidence = MANGA_EVIDENCE.containsMatchIn(description) ||
            categories.any(MANGA_EVIDENCE::containsMatchIn)
        if (!mangaEvidence) return false
        val descriptionIsAnimeOnly = description.contains("anime", ignoreCase = true) &&
            !MANGA_EVIDENCE.containsMatchIn(description)
        return !descriptionIsAnimeOnly
    }

    private fun plainText(value: String): String = value
        .replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ", ignoreCase = true)
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&quot;", "\"", ignoreCase = true)
        .replace("&#39;", "'", ignoreCase = true)
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun isTrustedThumbnailUrl(value: String): Boolean = runCatching {
        val url = value.toHttpUrl()
        url.isHttps && url.host in setOf("upload.wikimedia.org", "thumb.wikimedia.org")
    }.getOrDefault(false)

    private fun isHttpsUrl(value: String): Boolean = runCatching {
        value.toHttpUrl().isHttps
    }.getOrDefault(false)

    private fun commonsFilePage(fileTitle: String): String = "https://commons.wikimedia.org/"
        .toHttpUrl()
        .newBuilder()
        .addPathSegment("wiki")
        .addPathSegment("File:$fileTitle")
        .build()
        .toString()

    private companion object {
        const val STATUS_FOUND = "FOUND"
        const val STATUS_NOT_FOUND = "NOT_FOUND"
        const val POSITIVE_TTL_MILLIS = 30L * 24 * 60 * 60 * 1000
        const val NEGATIVE_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000
        const val REQUEST_TIMEOUT_MILLIS = 12_000L
        const val THUMBNAIL_WIDTH = 1280
        const val MAX_LOGO_CANDIDATES = 4
        const val MIN_LOGO_WIDTH = 120
        const val MIN_LOGO_HEIGHT = 30
        const val MAX_IMAGE_SIDE = 10_000
        const val MAX_SOURCE_BYTES = 20_000_000L
        const val USER_AGENT = "Tsuzuki/1.0 (https://github.com/jssantogit/tsuzuki)"
        val WIKIDATA_ID = Regex("Q[1-9][0-9]*")
        val LICENSE_PATTERN = Regex("CC BY(?:-SA)? (?:2\\.0|2\\.5|3\\.0|4\\.0)")
        val MANGA_EVIDENCE = Regex("\\b(manga|manhwa|manhua|webtoon)\\b", RegexOption.IGNORE_CASE)
        val ALLOWED_SOURCE_MIME_TYPES = setOf("image/svg+xml", "image/png", "image/webp")
        val ALLOWED_THUMBNAIL_MIME_TYPES = setOf("image/png", "image/webp")
        val wikidataEndpoint = "https://query-next.wikidata.org/sparql".toHttpUrl()
        val commonsApi = "https://commons.wikimedia.org/w/api.php".toHttpUrl()
    }
}
