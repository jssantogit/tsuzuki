package tachiyomi.data.tsuzuki.catalog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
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

internal const val CLEAR_LOGO_CACHE_VERSION = 8

internal fun clearLogoCacheKey(identityKey: String): String =
    "clear-logo-v$CLEAR_LOGO_CACHE_VERSION:$identityKey"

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
    private val assetDirectory = File(context.noBackupFilesDir, "tsuzuki/clear-logos")

    override suspend fun resolve(identity: CatalogTitleIdentity): ClearLogo? {
        val lookupKey = identity.clearLogoLookupKey() ?: return null
        val identityKey = clearLogoCacheKey(lookupKey)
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
                    Log.d(TAG, "ClearLogo positive cache hit for $identityKey")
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
            } catch (error: Exception) {
                Log.w(TAG, "ClearLogo resolution failed: ${error.message}", error)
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
        val wikidataId = findWikidataItem(identifiers) ?: run {
            Log.w(TAG, "ClearLogo stopped: no unique Wikidata identity matched the supplied provider IDs")
            return null
        }
        val discovery = findWikidataLogos(wikidataId, identity)
        if (!discovery.isEligibleFormat) {
            Log.w(TAG, "ClearLogo stopped: Wikidata item " + wikidataId + " is not an eligible manga-format entity")
            return null
        }
        val directLogos = discovery.logos.mapNotNull(::parseCommonsFileTitle)
        val labels = try {
            findWikidataLabels(wikidataId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "ClearLogo could not load Wikidata title labels; retaining direct P154 candidates", error)
            emptyList()
        }
        val searchedLogos = if (labels.isEmpty()) {
            emptyList()
        } else {
            try {
                findCommonsLogoCandidates(labels)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "ClearLogo Commons title search failed; retaining direct P154 candidates", error)
                emptyList()
            }
        }
        val fileTitles = (directLogos + searchedLogos).distinct().take(MAX_LOGO_CANDIDATES)
        Log.d(
            TAG,
            "ClearLogo discovery for " + wikidataId + ": labels=" + labels.size +
                ", Commons search candidates=" + searchedLogos.size +
                ", direct P154 candidates=" + directLogos.size,
        )
        if (fileTitles.isEmpty()) {
            Log.w(
                TAG,
                "ClearLogo has no primary Commons candidates for " + wikidataId + "; trying exact-category discovery",
            )
        }

        val candidates = mutableListOf<RankedClearLogo>()
        for (fileTitle in fileTitles) {
            fetchCommonsLogo(wikidataId, fileTitle, labels)?.let(candidates::add)
        }
        val initialBest = candidates.maxByOrNull(RankedClearLogo::score)
        if (initialBest == null || !ClearLogoCandidatePolicy.isReadableVariant(initialBest.logo.fileTitle)) {
            val readableFallbacks = try {
                findCommonsReadableLogoCandidates(labels)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "ClearLogo Commons category-member discovery failed; retaining primary candidates", error)
                emptyList()
            }
            val additionalFileTitles = readableFallbacks
                .filterNot(fileTitles::contains)
                .take(MAX_READABLE_FALLBACK_CANDIDATES)
            Log.d(
                TAG,
                "ClearLogo readable-variant fallback for " + wikidataId +
                    ": discovered=" + readableFallbacks.size + ", additional=" + additionalFileTitles.size +
                    ", candidates=" + readableFallbacks.joinToString(" | "),
            )
            for (fileTitle in additionalFileTitles) {
                fetchCommonsLogo(wikidataId, fileTitle, labels)?.let(candidates::add)
            }
        }
        val best = ClearLogoCandidatePolicy
            .preferReadableVariants(candidates) { it.logo.fileTitle }
            .maxByOrNull { it.score }
        if (best == null) {
            Log.w(TAG, "ClearLogo stopped: all candidates were rejected for " + wikidataId)
            return null
        }
        Log.d(
            TAG,
            "ClearLogo selected " + best.logo.fileTitle + " for " + wikidataId +
                " with preference score " + best.score,
        )
        return best.logo
    }

    private suspend fun findWikidataItem(identifiers: List<ClearLogoExternalId>): String? {
        val branches = identifiers.joinToString("\nUNION\n") { identifier ->
            """
                {
                  ?item wdt:${identifier.propertyId} "${identifier.value}" .
                  BIND(wdt:${identifier.propertyId} AS ?property)
                  BIND("${identifier.value}" AS ?externalId)
                }
            """.trimIndent()
        }
        val query = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX wdt: <http://www.wikidata.org/prop/direct/>
            SELECT DISTINCT ?item ?property ?externalId WHERE {
              $branches
            }
            LIMIT 50
        """.trimIndent()
        val root = executeWikidataJson(query)
        val matches = root.sparqlBindings().mapNotNull { element ->
            val binding = element.jsonObject
            val wikidataId = binding.sparqlValue("item")?.let(::wikidataIdFromUri) ?: return@mapNotNull null
            val propertyId = binding.sparqlValue("property")?.substringAfterLast('/') ?: return@mapNotNull null
            val externalId = binding.sparqlValue("externalId") ?: return@mapNotNull null
            WikidataIdentifierMatch(wikidataId, propertyId, externalId)
        }
        Log.d(TAG, "Wikidata identity query returned ${matches.size} typed matches for ${identifiers.size} identifiers")
        return ClearLogoIdentityMatcher.selectBestEntity(matches, identifiers)
    }

    private suspend fun findWikidataLogos(
        wikidataId: String,
        identity: CatalogTitleIdentity,
    ): WikidataLogoDiscovery {
        if (!WIKIDATA_ID.matches(wikidataId)) return WikidataLogoDiscovery(false, emptyList())
        val allowedTypes = ClearLogoFormatPolicy.allowedWikidataTypes(identity.format)
        if (allowedTypes.isEmpty()) return WikidataLogoDiscovery(false, emptyList())
        val values = allowedTypes.joinToString(" ") { "wd:$it" }
        val query = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX wdt: <http://www.wikidata.org/prop/direct/>
            SELECT DISTINCT ?type ?logo WHERE {
              wd:$wikidataId wdt:P31 ?type .
              VALUES ?type { $values }
              OPTIONAL { wd:$wikidataId wdt:P154 ?logo . }
            }
            LIMIT 20
        """.trimIndent()
        val root = executeWikidataJson(query)
        val bindings = root.sparqlBindings()
        val eligible = bindings.any { it.jsonObject.sparqlValue("type") != null }
        val logos = bindings.mapNotNull { it.jsonObject.sparqlValue("logo") }
            .distinct()
            .take(MAX_DIRECT_LOGO_CANDIDATES)
        Log.d(
            TAG,
            "Wikidata format gate for " + wikidataId + ": eligible=" + eligible +
                ", direct P154 candidates=" + logos.size,
        )
        return WikidataLogoDiscovery(eligible, logos)
    }

    private suspend fun findWikidataLabels(wikidataId: String): List<String> {
        if (!WIKIDATA_ID.matches(wikidataId)) return emptyList()
        val query = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
            PREFIX skos: <http://www.w3.org/2004/02/skos/core#>
            SELECT DISTINCT ?label ?language WHERE {
              wd:$wikidataId (rdfs:label|skos:altLabel) ?label .
              BIND(LANG(?label) AS ?language)
              FILTER(?language IN ("en", "pt", "pt-br", "ja-latn", "ja"))
            }
            LIMIT 40
        """.trimIndent()
        val root = executeWikidataJson(query)
        return root.sparqlBindings()
            .mapNotNull { binding ->
                val row = binding.jsonObject
                val label = row.sparqlValue("label")?.trim()?.takeIf { it.length in 2..80 }
                    ?: return@mapNotNull null
                val language = row.sparqlValue("language").orEmpty()
                label to language
            }
            .sortedBy { (_, language) -> wikidataLanguageRank(language) }
            .map { (label, _) -> label }
            .distinct()
    }

    private fun wikidataLanguageRank(language: String): Int = when (language.lowercase()) {
        "en" -> 0
        "pt-br" -> 1
        "pt" -> 2
        "ja-latn" -> 3
        "ja" -> 4
        else -> 5
    }

    private suspend fun findCommonsLogoCandidates(labels: List<String>): List<String> {
        val candidates = mutableListOf<String>()
        val searchLabels = labels.filter { label ->
            label.length in 2..80 && label.any(Char::isLetter)
        }.take(4)
        for (label in searchLabels) {
            val safeLabel = label.replace("\\", " ").replace("\"", " ").trim()
            if (safeLabel.isBlank()) continue
            candidates += searchCommonsFiles("intitle:\"$safeLabel\" logo", limit = 8)
            if (candidates.size >= MAX_SEARCH_LOGO_CANDIDATES) break
        }
        return candidates.distinct().take(MAX_SEARCH_LOGO_CANDIDATES)
    }

    private suspend fun findCommonsReadableLogoCandidates(labels: List<String>): List<String> {
        val candidates = mutableListOf<String>()
        val searchLabels = labels.filter { label ->
            label.length in 2..80 && label.any(Char::isLetter)
        }.take(2)
        for (label in searchLabels) {
            val safeLabel = label.replace('\\', ' ').replace('"', ' ').trim()
            if (safeLabel.isBlank()) continue
            for (category in listOf("$safeLabel logos", "Logos of $safeLabel", safeLabel)) {
                candidates += searchCommonsCategoryFiles(
                    category = category,
                    limit = MAX_CATEGORY_MEMBERS_PER_QUERY,
                )
                if (candidates.distinct().size >= MAX_READABLE_FALLBACK_CANDIDATES) break
            }
            if (candidates.distinct().size >= MAX_READABLE_FALLBACK_CANDIDATES) break
        }
        return candidates.distinct().take(MAX_READABLE_FALLBACK_CANDIDATES)
    }

    private suspend fun searchCommonsCategoryFiles(category: String, limit: Int): List<String> {
        val url = commonsApi.newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("list", "categorymembers")
            .addQueryParameter("cmtitle", "Category:$category")
            .addQueryParameter("cmnamespace", "6")
            .addQueryParameter("cmlimit", limit.toString())
            .build()
        val root = executeJson(url, accept = "application/json")
        val fileTitles = root.commonsCategoryFileTitles()
        if (fileTitles.isEmpty()) {
            val apiError = root["error"]?.jsonObject?.get("info")?.jsonPrimitive?.contentOrNull
            Log.w(TAG, "Commons category '$category' returned no file members (error=$apiError)")
        }
        return fileTitles
            .filter { title ->
                title.contains("logo", ignoreCase = true) ||
                    title.contains("wordmark", ignoreCase = true)
            }
            .take(limit)
    }

    private suspend fun searchCommonsFiles(search: String, limit: Int): List<String> {
        val url = commonsApi.newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("list", "search")
            .addQueryParameter("srsearch", search)
            .addQueryParameter("srnamespace", "6")
            .addQueryParameter("srlimit", limit.toString())
            .addQueryParameter("srprop", "size|timestamp")
            .build()
        val root = executeJson(url, accept = "application/json")
        return root["query"]?.jsonObject?.get("search")?.jsonArray.orEmpty()
            .mapNotNull { result ->
                val title = result.jsonObject["title"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                title.removePrefix("File:").trim().takeIf(String::isNotBlank)
            }
    }
    private suspend fun fetchCommonsLogo(
        wikidataId: String,
        fileTitle: String,
        workLabels: List<String>,
    ): RankedClearLogo? {
        val url = commonsApi.newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("prop", "imageinfo|categories")
            .addQueryParameter("titles", "File:$fileTitle")
            .addQueryParameter("iiprop", "url|size|sha1|mime|thumbmime|extmetadata")
            .addQueryParameter("iiurlwidth", THUMBNAIL_WIDTH.toString())
            .addQueryParameter(
                "iiextmetadatafilter",
                "LicenseShortName|LicenseUrl|Artist|Credit|ImageDescription|Restrictions|UsageTerms|AttributionRequired",
            )
            .addQueryParameter("cllimit", "max")
            .build()
        val root = executeJson(url, accept = "application/json")
        val page = root["query"]?.jsonObject?.get("pages")?.jsonArray?.firstOrNull()?.jsonObject
            ?: return rejectCommons(fileTitle, "Commons returned no page record")
        if (page["missing"] != null) return rejectCommons(fileTitle, "file page is missing")
        val imageInfo = page["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return rejectCommons(fileTitle, "Commons returned no imageinfo")
        val metadata = imageInfo["extmetadata"]?.jsonObject
            ?: return rejectCommons(fileTitle, "Commons returned no licensing metadata")

        val originalMime = imageInfo["mime"].value()
        val thumbnailMime = imageInfo["thumbmime"].value()
            ?: return rejectCommons(fileTitle, "Commons did not provide thumbnail MIME")
        if (originalMime !in ALLOWED_SOURCE_MIME_TYPES || thumbnailMime !in ALLOWED_THUMBNAIL_MIME_TYPES) {
            return rejectCommons(fileTitle, "unsupported source/thumbnail MIME: $originalMime / $thumbnailMime")
        }
        val width = imageInfo["width"]?.jsonPrimitive?.intOrNull
            ?: return rejectCommons(fileTitle, "missing original width")
        val height = imageInfo["height"]?.jsonPrimitive?.intOrNull
            ?: return rejectCommons(fileTitle, "missing original height")
        val size = imageInfo["size"]?.jsonPrimitive?.longOrNull
            ?: return rejectCommons(fileTitle, "missing original file size")
        if (width !in MIN_LOGO_WIDTH..MAX_IMAGE_SIDE || height !in MIN_LOGO_HEIGHT..MAX_IMAGE_SIDE) {
            return rejectCommons(fileTitle, "original dimensions outside accepted bounds: ${width}x$height")
        }
        if (size <= 0L || size > MAX_SOURCE_BYTES) {
            return rejectCommons(fileTitle, "original file size outside accepted bounds: $size")
        }

        val thumbnailUrl = imageInfo["thumburl"].value()
            ?.takeIf(ClearLogoMetadataPolicy::isTrustedThumbnailUrl)
            ?: return rejectCommons(fileTitle, "missing or untrusted thumbnail URL")
        val licenseName = metadata.extValue("LicenseShortName")?.let(ClearLogoMetadataPolicy::normalizeLicense)
            ?: return rejectCommons(fileTitle, "license metadata is missing or unsupported")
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
            return rejectCommons(fileTitle, "license requires attribution but Commons supplied none")
        }
        if (ClearLogoMetadataPolicy.requiresAttribution(licenseName) && licenseUrl == null) {
            return rejectCommons(fileTitle, "Creative Commons license URL is missing")
        }

        val description = metadata.extValue("ImageDescription")?.let(ClearLogoMetadataPolicy::plainText).orEmpty()
        val categories = page["categories"]?.jsonArray.orEmpty().mapNotNull { category ->
            category.jsonObject["title"]?.jsonPrimitive?.contentOrNull
        }
        val imageSha1 = imageInfo["sha1"]?.jsonPrimitive?.contentOrNull
        if (!ClearLogoCandidatePolicy.isReadableVariant(fileTitle, description, categories, imageSha1)) {
            return rejectCommons(fileTitle, "logo metadata or artwork hash indicates Japanese script")
        }
        val candidateScore = ClearLogoCandidatePolicy.score(
            fileTitle = fileTitle,
            description = description,
            categories = categories,
            workLabels = workLabels,
        ) ?: return rejectCommons(fileTitle, "file is not tied to this manga work or is adaptation-specific")

        val asset = downloadAndPersistThumbnail(thumbnailUrl, thumbnailMime)
            ?: return rejectCommons(fileTitle, "thumbnail could not be downloaded or persisted")
        val restrictions = metadata.extValue("Restrictions").orEmpty()
        val trademarkNotice = restrictions.contains("trademark", ignoreCase = true) ||
            categories.any { it.contains("with trademark", ignoreCase = true) }

        return RankedClearLogo(
            logo = ClearLogo(
                wikidataId = wikidataId,
                fileTitle = fileTitle,
                imagePath = asset.absolutePath,
                sourceImageUrl = thumbnailUrl,
                sourcePage = commonsFilePage(fileTitle),
                licenseName = licenseName,
                licenseUrl = licenseUrl,
                attribution = attribution,
                trademarkNotice = trademarkNotice,
            ),
            score = candidateScore,
        )
    }

    private fun rejectCommons(fileTitle: String, reason: String): Nothing? {
        Log.w(TAG, "Rejected Commons file '$fileTitle': $reason")
        return null
    }

    private suspend fun executeWikidataJson(query: String): JsonObject {
        var lastFailure: IOException? = null
        for ((index, endpoint) in WIKIDATA_ENDPOINTS.withIndex()) {
            try {
                return executeJson(
                    url = sparqlUrl(endpoint, query),
                    accept = "application/sparql-results+json",
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                if (error is ClearLogoHttpException && error.responseCode !in 500..599) throw error
                if (index == WIKIDATA_ENDPOINTS.lastIndex) {
                    lastFailure?.let { error.addSuppressed(it) }
                    throw error
                }
                Log.w(
                    TAG,
                    "Wikidata endpoint ${endpoint.host} failed; trying the compatibility endpoint",
                    error,
                )
                lastFailure = error
            }
        }
        throw lastFailure ?: IOException("No Wikidata Query Service endpoint is configured")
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
            val responseBody = response.body.string()
            if (!response.isSuccessful) {
                val preview = responseBody.replace(Regex("\\s+"), " ").take(MAX_ERROR_BODY_CHARS)
                throw ClearLogoHttpException(
                    host = url.host,
                    responseCode = response.code,
                    bodyPreview = preview,
                )
            }
            json.parseToJsonElement(responseBody).jsonObject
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
        if (mime !in ALLOWED_THUMBNAIL_MIME_TYPES) return null
        if (!assetDirectory.exists() && !assetDirectory.mkdirs()) {
            throw IOException("Unable to create ClearLogo asset directory")
        }
        if (!assetDirectory.isDirectory) throw IOException("ClearLogo asset path is not a directory")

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
        if (!bitmap.hasAlpha()) {
            bitmap.recycle()
            return null
        }

        var left = bitmap.width
        var top = bitmap.height
        var right = -1
        var bottom = -1
        var transparentPixels = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val alpha = bitmap.getPixel(x, y) ushr 24
                if (alpha < 250) transparentPixels++
                if (alpha > ALPHA_CROP_THRESHOLD) {
                    if (x < left) left = x
                    if (y < top) top = y
                    if (x > right) right = x
                    if (y > bottom) bottom = y
                }
            }
        }
        val minimumTransparentPixels = maxOf(8, bitmap.width * bitmap.height / 1000)
        if (
            transparentPixels < minimumTransparentPixels ||
            right < left ||
            bottom < top
        ) {
            bitmap.recycle()
            return null
        }

        val cropWidth = right - left + 1
        val cropHeight = bottom - top + 1
        if (cropWidth !in MIN_LOGO_WIDTH..MAX_IMAGE_SIDE || cropHeight !in MIN_LOGO_HEIGHT..MAX_IMAGE_SIDE) {
            bitmap.recycle()
            return null
        }
        val cropped = Bitmap.createBitmap(bitmap, left, top, cropWidth, cropHeight)
        if (cropped !== bitmap) bitmap.recycle()

        Log.d(TAG, "ClearLogo transparent canvas trimmed to " + cropped.width + "x" + cropped.height)
        val normalized = ByteArrayOutputStream()
        val compressed = cropped.compress(Bitmap.CompressFormat.PNG, 100, normalized)
        cropped.recycle()
        if (!compressed) return null
        val normalizedBytes = normalized.toByteArray()
        if (normalizedBytes.isEmpty() || normalizedBytes.size.toLong() > MAX_ASSET_BYTES) return null

        val digest = MessageDigest.getInstance("SHA-256").digest(normalizedBytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val destination = File(assetDirectory, "$digest.png")
        if (!destination.isFile) {
            val temporary = File(assetDirectory, "$digest.png.tmp")
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(normalizedBytes)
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

    private fun sparqlUrl(endpoint: HttpUrl, query: String): HttpUrl = endpoint.newBuilder()
        .addQueryParameter("query", query)
        .build()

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
        logo = mapCachedClearLogo(
            status = status,
            wikidataId = wikidataId,
            fileTitle = fileTitle,
            imagePath = imagePath,
            sourceImageUrl = sourceImageUrl,
            sourcePage = sourcePage,
            licenseName = licenseName,
            licenseUrl = licenseUrl,
            attribution = attribution,
            trademarkNotice = trademarkNotice,
        ),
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

    private data class RankedClearLogo(
        val logo: ClearLogo,
        val score: Int,
    )

    private data class WikidataLogoDiscovery(
        val isEligibleFormat: Boolean,
        val logos: List<String>,
    )

    private class ClearLogoHttpException(
        val host: String,
        val responseCode: Int,
        bodyPreview: String,
    ) : IOException("ClearLogo source $host returned HTTP $responseCode: $bodyPreview")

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
        const val MAX_LOGO_CANDIDATES = 10
        const val MAX_DIRECT_LOGO_CANDIDATES = 4
        const val MAX_SEARCH_LOGO_CANDIDATES = 8
        const val MAX_READABLE_FALLBACK_CANDIDATES = 24
        const val MAX_CATEGORY_MEMBERS_PER_QUERY = 50
        const val ALPHA_CROP_THRESHOLD = 8
        const val MIN_LOGO_WIDTH = 120
        const val MIN_LOGO_HEIGHT = 30
        const val MAX_IMAGE_SIDE = 4096
        const val MAX_SOURCE_BYTES = 20_000_000L
        const val MAX_ASSET_BYTES = 8 * 1024 * 1024L
        const val MAX_ASSET_CACHE_BYTES = 128 * 1024 * 1024L
        const val MAX_DECODE_SIDE = 1024
        const val MAX_ERROR_BODY_CHARS = 512
        const val TAG = "ClearLogo"
        const val USER_AGENT = "Tsuzuki/1.0 (https://github.com/jssantogit/tsuzuki)"
        val WIKIDATA_ID = Regex("Q[1-9][0-9]*")
        val WIKIDATA_ENDPOINTS = listOf(
            "https://query-next.wikidata.org/sparql".toHttpUrl(),
            "https://query.wikidata.org/sparql".toHttpUrl(),
        )
        val ALLOWED_SOURCE_MIME_TYPES = setOf("image/svg+xml", "image/png", "image/webp")
        val ALLOWED_THUMBNAIL_MIME_TYPES = setOf("image/png", "image/webp")
        val ASSET_EXTENSIONS = setOf("png", "webp")
        val commonsApi = "https://commons.wikimedia.org/w/api.php".toHttpUrl()
    }
}

internal fun mapCachedClearLogo(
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
): ClearLogo? {
    if (
        status !in setOf("FOUND", "STALE") ||
        wikidataId == null ||
        fileTitle == null ||
        imagePath == null ||
        sourceImageUrl == null ||
        sourcePage == null ||
        licenseName == null
    ) {
        return null
    }
    return ClearLogo(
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
}
