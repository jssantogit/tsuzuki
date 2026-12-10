package tachiyomi.domain.tsuzuki.provider.reading

/** The four requested facets are distinct; never alias pt to pt-br or es to es-la. */
internal val MANGAALL_MANGADEX_LANGUAGES = setOf("en", "pt-br", "pt", "es")

/**
 * Closed provenance gate for Reader evidence inside the one MangaAll Provider.
 *
 * MangaDex, MangaDot and MangaFire are internal content sources, not Provider IDs.
 * A work, chapter and attested language must all point to the same source/facet
 * before a chapter is offered for reading. An unknown language is not an
 * invitation to silently serve the wrong translation.
 *
 * Other Providers keep their existing identity and Reader behavior.
 */
object MangaAllReadingIdentity {
    private const val PROVIDER_ID = "app.tsuzuki.mangaall"
    private val legacyLanguages = mapOf(
        "mangadex" to setOf("en", "pt-br"),
        "mangadot" to setOf("en", "pt-br"),
        "mangafire" to setOf("en"),
    )

    // Development-only MangaAll routes pages from all three internal sources.
    // Production publication still requires group-removal enforcement, credits
    // and physical verification of MangaDex@Home image delivery.
    // A package-wide pages capability alone never establishes readability.
    private val readerReadySources = legacyLanguages.keys + "mangaball"

    /** Versioned registry; unknown versions do not implicitly gain a source. */
    fun sourceFamilies(version: Long, language: String?): Set<String> =
        readerReadySources.filter { supportsSourceLanguage(it, language, version) }.toSet()

    /** Content source for UI/diagnostics, distinct from the one Provider ID. */
    fun sourceId(ref: ProviderBindingRef): String? {
        if (ref.providerId.value != PROVIDER_ID) return null
        val source = ref.externalWorkId.substringBefore(':', missingDelimiterValue = "")
        val localId = ref.externalWorkId.substringAfter(':', missingDelimiterValue = "")
        return source.takeIf { it in readerReadySources && localId.isNotBlank() }
    }

    /**
     * Structural scope for persisted evidence when version is unknown; active
     * collection must provide its installed package version. A supported facet
     * is a query capability, never proof of upstream translation availability.
     */
    fun supportsSourceLanguage(source: String, language: String?, version: Long? = null): Boolean {
        if (source !in readerReadySources) return false
        if (source == "mangaball") {
            return (version == null || version == 13L) &&
                language?.lowercase() in MANGAALL_MANGADEX_LANGUAGES
        }
        val languages = when {
            version == null || version in setOf(12L, 13L) -> MANGAALL_MANGADEX_LANGUAGES
            version == 11L && source == "mangadex" -> MANGAALL_MANGADEX_LANGUAGES
            version in 1L..11L -> legacyLanguages.getValue(source)
            else -> emptySet()
        }
        return language?.lowercase() in languages
    }

    /** A language facet is requested, not evidence that translated pages exist. */
    fun supportsRequestedLanguage(ref: ProviderBindingRef, version: Long? = null): Boolean {
        val source = sourceId(ref) ?: return false
        return supportsSourceLanguage(source, ref.facetId, version)
    }

    fun accepts(
        ref: ProviderBindingRef,
        providerChapterId: String,
        reportedLanguage: String?,
    ): Boolean {
        if (ref.providerId.value != PROVIDER_ID) return true
        val workSource = sourceId(ref) ?: return false
        if (workSource !in readerReadySources) return false
        val workLocalId = ref.externalWorkId.substringAfter(':', missingDelimiterValue = "")
        val chapterSource = providerChapterId.substringBefore(':', missingDelimiterValue = "")
        val chapterLocalId = providerChapterId.substringAfter(':', missingDelimiterValue = "")
        if (
            workLocalId.isBlank() ||
            chapterLocalId.isBlank() ||
            chapterSource != workSource
        ) {
            return false
        }
        val language = ref.facetId?.lowercase() ?: return false
        if (!supportsRequestedLanguage(ref)) return false
        // MangaDot IDs encode the upstream image endpoint to prevent accidental
        // uploads/chapters ambiguity and malformed IDs reaching the Reader.
        if (
            workSource == "mangadot" &&
            !Regex("^(uploads|chapters):[1-9][0-9]{0,15}$").matches(chapterLocalId)
        ) {
            return false
        }
        // MangaDex chapter and work identities are canonical UUIDs. Keep
        // malformed or cross-source IDs away from page delivery.
        if (workSource == "mangadex") {
            val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
            if (!uuid.matches(workLocalId) || !uuid.matches(chapterLocalId)) return false
        }
        if (workSource == "mangaball") {
            val publicId = Regex("[A-Za-z0-9_-]{1,128}")
            if (!publicId.matches(workLocalId) || !publicId.matches(chapterLocalId)) return false
        }
        return reportedLanguage?.lowercase() == language
    }
}
