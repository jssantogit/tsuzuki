package tachiyomi.data.tsuzuki.catalog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId
import tachiyomi.domain.tsuzuki.catalog.repository.ClearLogoRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ClearLogoRepositoryImpl(
    private val database: Database,
    network: NetworkHelper,
    private val json: Json,
    context: Context,
) : ClearLogoRepository {

    private val client = network.client
    private val lookupMutex = Mutex()
    private var lastMetadataRequestAt = 0L
    private val assetDirectory = File(context.noBackupFilesDir, "tsuzuki/clear-logos").apply {
        if (!exists() && !mkdirs()) throw IOException("Unable to create ClearLogo asset directory")
    }

    override suspend fun resolve(identity: CatalogTitleIdentity): ClearLogo? {
        val identityKey = identity.clearLogoLookupKey() ?: return null
        return lookupMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = database.tsuzuki_clear_logo_cacheQueries
                .getTsuzukiClearLogoCache(identityKey, ::mapCache)
                .awaitAsOneOrNull()
            val cachedLogo = cached?.logo?.takeIf { isStoredAsset(it.imagePath) }
            if (cached != null && cached.expiresAt > now) {
                if (cached.status == STATUS_NOT_FOUND || cached.status == STATUS_ERROR) return@withLock null
                if (cachedLogo != null) {
                    File(cachedLogo.imagePath).setLastModified(now)
                    return@withLock cachedLogo
                }
            }

            try {
                val resolved = resolveLive(identity)
                persistCache(
                    identityKey = identityKey,
                    status = if (resolved == null) STATUS_NOT_FOUND else STATUS_FOUND,
                    logo = resolved,
                    checkedAt = now,
                    expiresAt = now + if (resolved == null) NEGATIVE_TTL_MILLIS else POSITIVE_TTL_MILLIS,
                )
                resolved
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                persistCache(
                    identityKey = identityKey,
                    status = if (cachedLogo == null) STATUS_ERROR else STATUS_STALE,
                    logo = cachedLogo,
                    checkedAt = now,
                    expiresAt = now + TRANSIENT_ERROR_TTL_MILLIS,
                )
                cachedLogo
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
            fetchCommonsLogo(wikidataId, fileTitle)?.let { return it }
        }
        return null
    }

    private suspend fun findWikidataItem(identifiers: List<ClearLogoExternalId>): String? {
        val values = identifiers.joinToString("\n") { "(wdt:${it.propertyId} \"${it.value}\")" }
        val query = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX wdt: <http://www.wikidata.org/prop/direct/>
            SELECT DISTINCT ?item ?property ?externalId WHERE {
              VALUES (?property ?externalId) {
                $values
              }
              ?item ?property ?externalId .
            }
            LIMIT 50
        """.trimIndent()
        val root = executeJson(sparqlUrl(query), accept = "application/sparql-results+json")
        val matches = root.bindings().mapNotNull { element ->
            val binding = element.jsonObject
            val wikidataId = binding["item"]?.value()?.let(::wikidataIdFromUri) ?: return@mapNotNull null
            val propertyId = binding["property"]?.value()?.substringAfterLast('/') ?: return@mapNotNull null
            val externalId = binding["externalId"]?.value() ?: return@mapNotNull null
            WikidataIdentifierMatch(wikidataId, propertyId, externalId)
        }
        return ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers)
    }

    private suspend fun findWikidataLogos(
        wikidataId: String,
        identity: CatalogTitleIdentity,
    ): List<String>? {
        if (!WIKIDATA_ID.matches(wikidataId)) return null
        val allowedTypes = allowedWikidataTypes(identity.format)
        if (allowedTypes.isEmpty()) return null
        val values = allowedTypes.joinToString(" ") { "wd:$it" }
        val query = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX wdt: <http://www.wikidata.org/prop/direct/>
            SELECT DISTINCT ?logo WHERE {
              wd:$wikidataId wdt:P31 ?type ;
                wdt:P154 ?logo .
              VALUES ?type { $values }
            }
            LIMIT 12
        """.trimIndent()
        val root = executeJson(sparqlUrl(query), accept = "application/sparql-results+json")
        return root.bindings()
            .mapNotNull { it.jsonObject["logo"]?.value() }
            .distinct()
            .take(MAX_LOGO_CANDIDATES)
            .takeIf { it.isNotEmpty() }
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
        val page = root["query"]?.jsonObject?.get("pages")?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        if (page["missing"] != null) return null
        val imageInfo = page["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val metadata = imageInfo["extmetadata"]?.jsonObject ?: return null

        val originalMime = imageInfo["mime"].value()
        val thumbnailMime = imageInfo["thumbmime"].value() ?: return null
        if (originalMime !in ALLOWED_SOURCE_MIME_TYPES || thumbnailMime !in ALLOWED_THUMBNAIL_MIME_TYPES) {
            return null
        }
        val width = imageInfo["width"]?.jsonPrimitive?.intOrNull ?: return null
        val height = imageInfo["height"]?.jsonPrimitive?.intOrNull ?: return null
        val size = imageInfo["size"]?.jsonPrimitive?.longOrNull ?: return null
        if (width !in MIN_LOGO_WIDTH..MAX_IMAGE_SIDE || height !in MIN_LOGO_HEIGHT..MAX_IMAGE_SIDE) {
            return null
        }
        if (size <= 0L || size > MAX_SOURCE_BYTES) {
            return null
        }

        val thumbnailUrl = imageInfo["thumburl"].value()
            ?.takeIf(ClearLogoMetadataPolicy::isTrustedThumbnailUrl) ?: return null
        val licenseName = metadata.extValue("LicenseShortName")?.let(ClearLogoMetadataPolicy::normalizeLicense)
            ?: return null
        val licenseUrl = metadata.extValue("LicenseUrl")?.takeIf(ClearLogoMetadataPolicy::isHttpsUrl)
        val attribution = metadata.extValue("Artist")
            ?.let(ClearLogoMetadataPolicy::plainText)
            ?.takeIf(String::isNotBlank)
            ?: metadata.extValue("Credit")
                ?.let(ClearLogoMetadataPolicy::plainText)
                ?.takeIf(String::isNotBlank)
        val attributionRequired = metadata.extValue("AttributionRequired")?.equals("true", ignoreCase = true) == true
        if (
            (ClearLogoMetadataPolicy.requiresAttribution(licenseName) || attributionRequired) &&
            attribution.isNullOrBlank()
        ) {
            return null
        }
        if (ClearLogoMetadataPolicy.requiresAttribution(licenseName) && licenseUrl == null) return null

        val description = metadata.extValue("ImageDescription")?.let(ClearLogoMetadataPolicy::plainText).orEmpty()
        val categories = page["categories"]?.jsonArray.orEmpty().mapNotNull { category ->
            category.jsonObject["title"]?.jsonPrimitive?.contentOrNull
        }
        if (!ClearLogoMetadataPolicy.isNotAnimeOnly(description, categories)) return null

        val asset = downloadAndPersistThumbnail(thumbnailUrl, thumbnailMime) ?: return null
        val restrictions = metadata.extValue("Restrictions").orEmpty()
        val trademarkNotice = restrictions.contains("trademark", ignoreCase = true) ||
            categories.any { it.contains("with trademark", ignoreCase = true) }

        return ClearLogo(
            wikidataId = wikidataId,
            fileTitle = fileTitle,
            imagePath = asset.absolutePath,
            sourceImageUrl = thumbnailUrl,
            sourcePage = commonsFilePage(fileTitle),
            licenseName = licenseName,
            licenseUrl = licenseUrl,
            attribution = attribution,
            trademarkNotice = trademarkNotice,
        )
    }

    private suspend fun executeJson(url: HttpUrl, accept: String): JsonObject = withTimeout(REQUEST_TIMEOUT_MILLIS) {
        throttleMetadataRequests()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", accept)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw IOException("ClearLogo source returned HTTP ${response.code}")
            json.parseToJsonElement(response.body.string()).jsonObject
        }
    }

    private suspend fun downloadAndPersistThumbnail(url: String, expectedMime: String): File? =
        withTimeout(REQUEST_TIMEOUT_MILLIS) {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "image/png,image/webp")
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) throw IOException("ClearLogo image returned HTTP ${response.code}")
                val body = response.body
                if (body.contentLength() > MAX_ASSET_BYTES) throw IOException("ClearLogo image exceeds size limit")
                val actualMime = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase()
                    ?: expectedMime
                if (actualMime !in ALLOWED_THUMBNAIL_MIME_TYPES) throw IOException("Unsupported ClearLogo image type")

                val output = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count.toLong()
                        if (total > MAX_ASSET_BYTES) throw IOException("ClearLogo image exceeds size limit")
                        output.write(buffer, 0, count)
                    }
                }
                persistThumbnail(output.toByteArray(), actualMime)
            }
        }

    private fun persistThumbnail(bytes: ByteArray, mime: String): File? {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_ASSET_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (
            bounds.outWidth !in MIN_LOGO_WIDTH..MAX_IMAGE_SIDE ||
            bounds.outHeight !in MIN_LOGO_HEIGHT..MAX_IMAGE_SIDE
        ) {
            return null
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_DECODE_SIDE) sampleSize *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val hasAlpha = bitmap.hasAlpha()
        bitmap.recycle()
        if (!hasAlpha) return null

        val extension = when (mime) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> return null
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val destination = File(assetDirectory, "$digest.$extension")
        if (!destination.isFile) {
            val temporary = File(assetDirectory, "$digest.$extension.tmp")
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(bytes)
                    output.fd.sync()
                }
                if (!temporary.renameTo(destination) && !destination.isFile) {
                    throw IOException("Unable to persist ClearLogo image")
                }
            } finally {
                temporary.delete()
            }
        }
        destination.setLastModified(System.currentTimeMillis())
        pruneAssetCache(destination)
        return destination
    }

    private fun isStoredAsset(path: String): Boolean = runCatching {
        val file = File(path)
        val root = assetDirectory.canonicalPath + File.separator
        file.isFile && file.canonicalPath.startsWith(root)
    }.getOrDefault(false)

    private fun pruneAssetCache(keep: File) {
        val files = assetDirectory.listFiles()
            ?.filter { it.isFile && it.extension in ASSET_EXTENSIONS }
            .orEmpty()
        var total = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_ASSET_CACHE_BYTES) break
            if (file == keep) continue
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    private suspend fun throttleMetadataRequests() {
        val elapsed = System.currentTimeMillis() - lastMetadataRequestAt
        val wait = MIN_METADATA_REQUEST_INTERVAL_MILLIS - elapsed
        if (wait > 0) delay(wait)
        lastMetadataRequestAt = System.currentTimeMillis()
    }

    private suspend fun persistCache(
        identityKey: String,
        status: String,
        logo: ClearLogo?,
        checkedAt: Long,
        expiresAt: Long,
    ) {
        database.tsuzuki_clear_logo_cacheQueries.upsertTsuzukiClearLogoCache(
            identityKey = identityKey,
            status = status,
            wikidataId = logo?.wikidataId,
            fileTitle = logo?.fileTitle,
            imagePath = logo?.imagePath,
            sourceImageUrl = logo?.sourceImageUrl,
            sourcePage = logo?.sourcePage,
            licenseName = logo?.licenseName,
            licenseUrl = logo?.licenseUrl,
            attribution = logo?.attribution,
            trademarkNotice = logo?.trademarkNotice ?: false,
            checkedAt = checkedAt,
            expiresAt = expiresAt,
        )
    }

    private fun sparqlUrl(query: String): HttpUrl = wikidataEndpoint.newBuilder()
        .addQueryParameter("query", query)
        .addQueryParameter("format", "json")
        .build()

    private fun allowedWikidataTypes(format: CatalogItemFormat): Set<String> = when (format) {
        CatalogItemFormat.MANGA -> setOf(
            "Q8274",
            "Q21198342",
            "Q21202185",
            "Q114830535",
            "Q470137",
            "Q74262765",
            "Q562214",
            "Q754669",
            "Q137637896",
            "Q133863495",
            "Q137644978",
            "Q7978994",
        )
        CatalogItemFormat.ONE_SHOT -> setOf("Q21202185", "Q8274")
        CatalogItemFormat.MANHWA -> setOf("Q74262765", "Q562214")
        CatalogItemFormat.MANHUA -> setOf("Q754669", "Q137637896", "Q133863495", "Q137644978")
        CatalogItemFormat.DOUJIN -> setOf("Q8274", "Q21202185")
        CatalogItemFormat.WEBTOON -> setOf("Q7978994")
        else -> emptySet()
    }

    private fun parseCommonsFileTitle(uri: String): String? {
        val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
        if (parsed.host !in setOf("commons.wikimedia.org", "www.wikimedia.org")) return null
        val rawPath = parsed.rawPath ?: return null
        val prefix = "/wiki/Special:FilePath/"
        if (!rawPath.startsWith(prefix)) return null
        val encoded = rawPath.removePrefix(prefix)
        if (encoded.isBlank()) return null
        return runCatching {
            URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8)
                .replace('_', ' ')
                .takeIf(String::isNotBlank)
        }.getOrNull()
    }

    private fun mapCache(
        identityKey: String,
        status: String,
        wikidataId: String?,
        fileTitle: String?,
        imagePath: String?,
        sourceImageUrl: String?,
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
            imagePath != null && sourceImageUrl != null && sourcePage != null && licenseName != null
        ) {
            ClearLogo(
                wikidataId = wikidataId,
                fileTitle = fileTitle,
                imagePath = imagePath,
                sourceImageUrl = sourceImageUrl,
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
    )

    private fun JsonObject.bindings(): JsonArray = this["results"]?.jsonObject
        ?.get("bindings")?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.extValue(key: String): String? = this[key]?.jsonObject
        ?.get("value")?.jsonPrimitive?.contentOrNull

    private fun kotlinx.serialization.json.JsonElement?.value(): String? =
        this?.jsonPrimitive?.contentOrNull

    private fun wikidataIdFromUri(uri: String): String? =
        uri.substringAfterLast("/entity/", "").takeIf(WIKIDATA_ID::matches)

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
        const val STATUS_ERROR = "ERROR"
        const val STATUS_STALE = "STALE"
        const val POSITIVE_TTL_MILLIS = 30L * 24 * 60 * 60 * 1000
        const val NEGATIVE_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000
        const val TRANSIENT_ERROR_TTL_MILLIS = 5L * 60 * 1000
        const val MIN_METADATA_REQUEST_INTERVAL_MILLIS = 1_000L
        const val REQUEST_TIMEOUT_MILLIS = 12_000L
        const val THUMBNAIL_WIDTH = 1280
        const val MAX_LOGO_CANDIDATES = 4
        const val MIN_LOGO_WIDTH = 120
        const val MIN_LOGO_HEIGHT = 30
        const val MAX_IMAGE_SIDE = 4096
        const val MAX_SOURCE_BYTES = 20_000_000L
        const val MAX_ASSET_BYTES = 8 * 1024 * 1024L
        const val MAX_ASSET_CACHE_BYTES = 128 * 1024 * 1024L
        const val MAX_DECODE_SIDE = 1024
        const val USER_AGENT = "Tsuzuki/1.0 (https://github.com/jssantogit/tsuzuki)"
        val WIKIDATA_ID = Regex("Q[1-9][0-9]*")
        val ALLOWED_SOURCE_MIME_TYPES = setOf("image/svg+xml", "image/png", "image/webp")
        val ALLOWED_THUMBNAIL_MIME_TYPES = setOf("image/png", "image/webp")
        val ASSET_EXTENSIONS = setOf("png", "webp")
        val wikidataEndpoint = "https://query-next.wikidata.org/sparql".toHttpUrl()
        val commonsApi = "https://commons.wikimedia.org/w/api.php".toHttpUrl()
    }
}
