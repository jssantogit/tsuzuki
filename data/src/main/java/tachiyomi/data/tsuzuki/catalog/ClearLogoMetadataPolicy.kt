package tachiyomi.data.tsuzuki.catalog

import okhttp3.HttpUrl.Companion.toHttpUrl

internal object ClearLogoMetadataPolicy {

    private val licensePattern = Regex("CC BY(?:-SA)? (?:2\\.0|2\\.5|3\\.0|4\\.0)")
    private val mangaEvidence = Regex("\\b(manga|manhwa|manhua|webtoon)\\b", RegexOption.IGNORE_CASE)

    fun normalizeLicense(value: String): String? {
        val normalized = plainText(value).uppercase().replace("CREATIVE COMMONS", "CC")
            .replace(Regex("\\s+"), " ").trim()
        if (normalized in setOf("PUBLIC DOMAIN", "PUBLIC DOMAIN MARK", "PD-TEXTLOGO")) {
            return "Public domain"
        }
        if (normalized.startsWith("CC0")) return "CC0"
        return normalized.takeIf(licensePattern::matches)
    }

    fun requiresAttribution(licenseName: String): Boolean = licenseName.startsWith("CC BY", ignoreCase = true)

    fun hasMangaEvidence(description: String, categories: List<String>): Boolean {
        val descriptionEvidence = mangaEvidence.containsMatchIn(description)
        val categoryEvidence = categories.any(mangaEvidence::containsMatchIn)
        if (!descriptionEvidence && !categoryEvidence) return false
        return !description.contains("anime", ignoreCase = true) || descriptionEvidence
    }

    fun isTrustedThumbnailUrl(value: String): Boolean = runCatching {
        val url = value.toHttpUrl()
        url.isHttps && url.host in setOf("upload.wikimedia.org", "thumb.wikimedia.org")
    }.getOrDefault(false)

    fun isHttpsUrl(value: String): Boolean = runCatching {
        val url = value.toHttpUrl()
        url.isHttps && url.host in setOf("creativecommons.org", "www.creativecommons.org")
    }.getOrDefault(false)

    fun plainText(value: String): String = value
        .replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ", ignoreCase = true)
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&quot;", "\"", ignoreCase = true)
        .replace("&#39;", "'", ignoreCase = true)
        .replace(Regex("\\s+"), " ")
        .trim()
}
