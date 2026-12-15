package tachiyomi.core.provider.runtime

/** Closed structural hints, never a proof of work identity, public access or readable images. */
internal object WebtoonDocumentResponseShape {
    private val identityMarker = Regex(
        """<(?:link|meta)\b[^>]*(?:rel\s*=\s*["']?canonical\b|property\s*=\s*["']?og:url\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val episodeMarker = Regex(
        """<li\b[^>]*(?:data-episode-no\s*=|_episodeItem)""",
        RegexOption.IGNORE_CASE,
    )
    private val imageContainer = Regex("""<div\b[^>]*\bid\s*=\s*["']?_imageList\b""", RegexOption.IGNORE_CASE)
    private val imageUrlMarker = Regex("""<img\b[^>]*\bdata-url\s*=""", RegexOption.IGNORE_CASE)

    fun inspect(
        text: String,
        operation: ProviderMangaAllHttpOperation?,
        requestedPath: String? = null,
        requestedTitleNo: String? = null,
        requestedEpisodeNo: String? = null,
    ): ProviderWebtoonDocumentShape? {
        if (operation != ProviderMangaAllHttpOperation.INVENTORY &&
            operation != ProviderMangaAllHttpOperation.READER_ACCESS
        ) {
            return null
        }
        if (text.isEmpty()) return ProviderWebtoonDocumentShape.EMPTY
        if (text.encodeToByteArray().size > ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS) {
            return ProviderWebtoonDocumentShape.UTF8_BYTES_OVER_192K
        }
        val hasIdentity = identityMarker.containsMatchIn(text)
        val identity = if (hasIdentity) {
            referenceShape(text, operation, requestedPath, requestedTitleNo, requestedEpisodeNo)
        } else {
            null
        }
        return if (operation == ProviderMangaAllHttpOperation.INVENTORY) {
            when {
                !hasIdentity -> ProviderWebtoonDocumentShape.INVENTORY_NO_IDENTITY_MARKER
                identity == ReferenceShape.MISMATCH -> ProviderWebtoonDocumentShape.INVENTORY_IDENTITY_MISMATCH
                !episodeMarker.containsMatchIn(text) -> ProviderWebtoonDocumentShape.INVENTORY_NO_EPISODE_MARKER
                // Regional-only evidence is useful for the draft only when
                // the remaining structural parser prerequisites are present.
                identity == ReferenceShape.REGIONAL_ONLY ->
                    ProviderWebtoonDocumentShape.INVENTORY_REGIONAL_REFERENCE_ONLY
                else -> ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
            }
        } else {
            when {
                !hasIdentity -> ProviderWebtoonDocumentShape.VIEWER_NO_IDENTITY_MARKER
                identity == ReferenceShape.MISMATCH -> ProviderWebtoonDocumentShape.VIEWER_IDENTITY_MISMATCH
                !imageContainer.containsMatchIn(text) -> ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_CONTAINER
                !imageUrlMarker.containsMatchIn(text) -> ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_URL_MARKER
                identity == ReferenceShape.REGIONAL_ONLY ->
                    ProviderWebtoonDocumentShape.VIEWER_REGIONAL_REFERENCE_ONLY
                else -> ProviderWebtoonDocumentShape.VIEWER_MARKERS_PRESENT
            }
        }
    }

    private enum class ReferenceShape { DIRECT, REGIONAL_ONLY, MISMATCH }

    private val tag = Regex("""<(?:link|meta)\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""([a-zA-Z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>]+))""")
    private val entity = Regex("""&(?:amp|lt|gt|quot|apos|nbsp|#\d{1,7}|#x[0-9a-f]{1,6});""", RegexOption.IGNORE_CASE)
    private val workPath = Regex("""/(?:en|es)/[a-z0-9][a-z0-9_-]{0,95}/[a-z0-9][a-z0-9_-]{0,95}""")
    private val slug = Regex("[a-z0-9][a-z0-9_-]{0,95}")
    private val nativeNumber = Regex("[1-9][0-9]{0,9}")
    private const val DESKTOP_ORIGIN = "https://www.webtoons.com"
    private const val REGIONAL_ORIGIN = "https://usw.webtoons.com"

    /**
     * Compare the same native work/episode fields as the signed adapter.
     * The regional classification is evidence for the draft only, not permission
     * to follow redirects or make requests to a new origin.
     */
    private fun referenceShape(
        text: String,
        operation: ProviderMangaAllHttpOperation,
        requestedPath: String?,
        titleNo: String?,
        episodeNo: String?,
    ): ReferenceShape? {
        if (requestedPath == null || titleNo == null || !nativeNumber.matches(titleNo)) return null
        val inventory = operation == ProviderMangaAllHttpOperation.INVENTORY
        val work = if (inventory) {
            if (!requestedPath.endsWith("/list")) return null
            requestedPath.removeSuffix("/list")
        } else {
            if (!requestedPath.endsWith("/viewer") || episodeNo == null || !nativeNumber.matches(episodeNo)) {
                return null
            }
            requestedPath.removeSuffix("/viewer").substringBeforeLast('/')
        }
        if (!workPath.matches(work)) return null

        fun matchesReference(relative: String): Boolean {
            if ('#' in relative || '?' !in relative) return false
            val path = relative.substringBefore('?')
            val query = relative.substringAfter('?')
            fun exactParameter(key: String, expected: String?): Boolean =
                query.split('&').filter { it.startsWith("$key=") }
                    .map { it.substringAfter('=') }.singleOrNull() == expected
            if (!exactParameter("title_no", titleNo)) return false
            if (inventory) return path == "$work/list"
            if (!path.startsWith("$work/") || !path.endsWith("/viewer")) return false
            return slug.matches(path.removePrefix("$work/").removeSuffix("/viewer")) &&
                exactParameter("episode_no", episodeNo)
        }

        var regional = false
        for (match in tag.findAll(text)) {
            val attrs = mutableMapOf<String, String>()
            for (field in attribute.findAll(match.groupValues[1])) {
                val value = field.groups[2]?.value ?: field.groups[3]?.value ?: field.groups[4]?.value ?: continue
                attrs.putIfAbsent(field.groupValues[1].lowercase(java.util.Locale.ROOT), decode(value))
            }
            val raw = when {
                attrs["rel"] == "canonical" -> attrs["href"]
                attrs["property"] == "og:url" -> attrs["content"]
                else -> null
            } ?: continue
            val direct = if (raw.startsWith("$DESKTOP_ORIGIN/")) raw.removePrefix(DESKTOP_ORIGIN) else raw
            if (matchesReference(direct)) return ReferenceShape.DIRECT
            if (raw.startsWith("$REGIONAL_ORIGIN/") && matchesReference(raw.removePrefix(REGIONAL_ORIGIN))) {
                regional = true
            }
        }
        return if (regional) ReferenceShape.REGIONAL_ONLY else ReferenceShape.MISMATCH
    }

    private fun decode(value: String): String = entity.replace(value) { match ->
        val key = match.value.substring(1, match.value.lastIndex).lowercase(java.util.Locale.ROOT)
        when (key) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = if (key.startsWith("#x")) {
                    key.drop(2).toIntOrNull(16)
                } else {
                    key.drop(1).toIntOrNull()
                }
                if (code == null || code !in 1..0x10ffff || code in 0xd800..0xdfff) {
                    match.value
                } else {
                    String(Character.toChars(code))
                }
            }
        }
    }
}
