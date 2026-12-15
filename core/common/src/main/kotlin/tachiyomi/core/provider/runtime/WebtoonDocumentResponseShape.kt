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

    fun inspect(text: String, operation: ProviderMangaAllHttpOperation?): ProviderWebtoonDocumentShape? {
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
        return if (operation == ProviderMangaAllHttpOperation.INVENTORY) {
            when {
                !hasIdentity -> ProviderWebtoonDocumentShape.INVENTORY_NO_IDENTITY_MARKER
                !episodeMarker.containsMatchIn(text) -> ProviderWebtoonDocumentShape.INVENTORY_NO_EPISODE_MARKER
                else -> ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
            }
        } else {
            when {
                !hasIdentity -> ProviderWebtoonDocumentShape.VIEWER_NO_IDENTITY_MARKER
                !imageContainer.containsMatchIn(text) -> ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_CONTAINER
                !imageUrlMarker.containsMatchIn(text) -> ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_URL_MARKER
                else -> ProviderWebtoonDocumentShape.VIEWER_MARKERS_PRESENT
            }
        }
    }
}
