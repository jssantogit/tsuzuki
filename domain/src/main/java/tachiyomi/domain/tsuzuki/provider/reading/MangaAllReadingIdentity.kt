package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.identity.foldLatinIdentityDiacritics
import java.text.Normalizer
import java.util.Locale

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
    private val readerReadySources =
        setOf("mangafire", "mangadot", "mangadex", "mangaball", "atsumaru", "onisaga", "webcomics", "kagane", "webtoon")
    private val code13Languages = mapOf(
        "mangaball" to MANGAALL_MANGADEX_LANGUAGES,
        "atsumaru" to setOf("en"),
        "onisaga" to MANGAALL_MANGADEX_LANGUAGES,
        "webcomics" to setOf("en", "pt-br", "es"),
    )

    // Code14 follows the upstream Webcomics locale declaration ("pt"), while
    // preserving code13's historical "pt-br" facet and immutable package.
    private val code14LanguageOverrides = mapOf(
        "webcomics" to setOf("en", "pt", "es"),
        "kagane" to setOf("en", "pt-br", "pt", "es"),
    )

    // Code16 parks Kagane and OniSaga after repeated upstream access failures.
    // Keep their historical identity rules, but do not authorize either source
    // in the new package. Only sources actually dispatched by code16 are listed.
    private val code16LanguageOverrides = mapOf(
        "mangaball" to MANGAALL_MANGADEX_LANGUAGES,
        "atsumaru" to setOf("en"),
        "webcomics" to setOf("en", "pt", "es"),
    )
    private val code17LanguageOverrides = code16LanguageOverrides + ("webtoon" to setOf("en", "es"))
    internal val webtoonWorkId = Regex("(en|es):[a-z0-9][a-z0-9_-]{0,95}:[a-z0-9][a-z0-9_-]{0,95}:[1-9][0-9]{0,9}")
    private val simpleId = Regex("[A-Za-z0-9_-]{1,128}")
    private val titleTokenSeparators = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /** Exact token identity matching the MangaAll JS router (diacritics and punctuation folded). */
    fun matchesExactTitle(left: String, right: String): Boolean {
        val expected = titleTokens(left)
        return expected.isNotEmpty() && expected == titleTokens(right)
    }

    private fun titleTokens(value: String): List<String> =
        Normalizer.normalize(foldLatinIdentityDiacritics(value), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .split(titleTokenSeparators)
            .filter(String::isNotBlank)

    /** Content source for UI/diagnostics, distinct from the one Provider ID. */
    fun sourceId(ref: ProviderBindingRef): String? {
        if (ref.providerId.value != PROVIDER_ID) return null
        val source = ref.externalWorkId.substringBefore(':', missingDelimiterValue = "")
        val localId = ref.externalWorkId.substringAfter(':', missingDelimiterValue = "")
        return source.takeIf {
            (
                it in legacyLanguages || it in code13Languages || it in code14LanguageOverrides ||
                    it in code17LanguageOverrides
                ) &&
                localId.isNotBlank()
        }
    }

    /**
     * Structural scope for persisted evidence when version is unknown; active
     * collection must provide its installed package version. A supported facet
     * is a query capability, never proof of upstream translation availability.
     */
    fun supportsSourceLanguage(source: String, language: String?, version: Long? = null): Boolean {
        if (source in code13Languages || source in code14LanguageOverrides || source in code17LanguageOverrides) {
            val languages = when (version) {
                // Persisted structural evidence can originate in either reviewed
                // generation. Active collection and delivery still require the
                // exact installed version; this union does not authorize a request.
                null -> code13Languages[source].orEmpty() + code14LanguageOverrides[source].orEmpty() +
                    code17LanguageOverrides[source].orEmpty()
                13L -> code13Languages[source] ?: return false
                14L, 15L -> code14LanguageOverrides[source] ?: code13Languages[source] ?: return false
                16L -> code16LanguageOverrides[source] ?: return false
                17L -> code17LanguageOverrides[source] ?: return false
                else -> return false
            }
            return language?.lowercase() in languages
        }
        if (source !in legacyLanguages) return false
        val languages = when {
            version == null || version in setOf(12L, 13L, 14L, 15L, 16L, 17L) -> MANGAALL_MANGADEX_LANGUAGES
            version == 11L && source == "mangadex" -> MANGAALL_MANGADEX_LANGUAGES
            version in 1L..11L -> legacyLanguages.getValue(source)
            else -> emptySet()
        }
        return language?.lowercase() in languages
    }

    /** A language facet is requested, not evidence that translated pages exist. */
    fun supportsRequestedLanguage(ref: ProviderBindingRef, version: Long? = null): Boolean {
        val source = sourceId(ref) ?: return false
        if (source == "webtoon") {
            val localId = ref.externalWorkId.substringAfter(':')
            if (!webtoonWorkId.matches(localId) || !localId.startsWith("${ref.facetId}:")) return false
        }
        return supportsSourceLanguage(source, ref.facetId, version)
    }

    fun accepts(
        ref: ProviderBindingRef,
        providerChapterId: String,
        reportedLanguage: String?,
        version: Long? = null,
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
        if (!supportsRequestedLanguage(ref, version)) return false
        if (workSource == "mangaball" &&
            (!simpleId.matches(workLocalId) || !simpleId.matches(chapterLocalId))
        ) {
            return false
        }
        if (workSource == "atsumaru") {
            val workPattern = Regex("[A-Za-z0-9_-]{1,64}")
            if (!workPattern.matches(workLocalId) || !chapterLocalId.startsWith("$workLocalId:") ||
                !workPattern.matches(chapterLocalId.removePrefix("$workLocalId:"))
            ) {
                return false
            }
        }
        if (workSource == "onisaga") {
            if (!Regex("[a-z0-9-]{1,100}").matches(workLocalId) ||
                !chapterLocalId.startsWith("$workLocalId:") ||
                !Regex("[A-Za-z0-9_-]{1,64}:[A-Za-z0-9_-]{1,64}").matches(chapterLocalId.removePrefix("$workLocalId:"))
            ) {
                return false
            }
        }
        if (workSource == "webtoon") {
            if (!webtoonWorkId.matches(workLocalId) ||
                !workLocalId.startsWith("$language:") ||
                !chapterLocalId.startsWith("$workLocalId:") ||
                !Regex("[1-9][0-9]{0,9}").matches(chapterLocalId.removePrefix("$workLocalId:"))
            ) {
                return false
            }
        }
        if (workSource == "webcomics") {
            val id = Regex("[0-9a-f]{24}")
            if (!id.matches(workLocalId) ||
                !chapterLocalId.startsWith("$workLocalId:") ||
                !id.matches(chapterLocalId.removePrefix("$workLocalId:"))
            ) {
                return false
            }
        }
        if (workSource == "kagane") {
            val id = Regex("[A-Za-z0-9_-]{1,64}")
            if (!id.matches(workLocalId) ||
                !chapterLocalId.startsWith("$workLocalId:") ||
                !id.matches(chapterLocalId.removePrefix("$workLocalId:"))
            ) {
                return false
            }
        }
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
        return reportedLanguage?.lowercase() == language
    }
}
