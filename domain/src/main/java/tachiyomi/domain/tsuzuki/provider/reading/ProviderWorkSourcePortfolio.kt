package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.catalog.interactor.mangaAllCatalogCreatorKey
import tachiyomi.domain.tsuzuki.identity.foldLatinIdentityDiacritics
import tachiyomi.domain.tsuzuki.provider.ProviderId
import java.text.Normalizer

/**
 * Read-only work-level assessment for competing source HIDs.
 *
 * The same canonical work can have multiple legitimate Provider source records.
 * Independent author corroboration may establish a probable *work* association,
 * but never proves that two source editions, translations or chapters coincide.
 *
 * This intentionally does not write chapter evidence or override the existing
 * single preferred Provider binding. It is a prerequisite to a separately
 * reviewed, versioned source association store and Reader eligibility policy.
 */
object ProviderWorkSourcePortfolio {

    /**
     * MangaFire retains its established source-specific policy. MangaDex can
     * enter the provisional portfolio only with verified source details,
     * expanded creators and observed numeric coverage for the requested facet.
     *
     * MangaDot is not trusted by this predicate. Its experimental native
     * coverage path must independently fetch and validate the exact chapter page.
     * No internal source can borrow another source's author authority.
     */
    fun trustedCandidates(
        providerId: ProviderId,
        facetId: String?,
        candidates: List<ProviderWorkCandidate>,
    ): List<ProviderWorkCandidate> = when (providerId.value) {
        MANGAFIRE_PROVIDER_ID -> candidates
        MANGAALL_PROVIDER_ID -> candidates.filter { candidate ->
            when {
                facetId == "en" && candidate.externalWorkId.startsWith(MANGAALL_MANGAFIRE_PREFIX) ->
                    MANGAFIRE_HID.matches(candidate.externalWorkId.removePrefix(MANGAALL_MANGAFIRE_PREFIX))
                MangaAllReadingIdentity.supportsSourceLanguage("mangadex", facetId) &&
                    candidate.externalWorkId.startsWith(MANGAALL_MANGADEX_PREFIX) -> {
                    // Exact detail + expanded authors + observed numeric chapters
                    // from the requested facet; title-only matches never qualify.
                    MANGADEX_HID.matches(candidate.externalWorkId.removePrefix(MANGAALL_MANGADEX_PREFIX)) &&
                        candidate.detailOutcome in VERIFIED_SOURCE_DETAILS &&
                        candidate.authors.isNotEmpty() &&
                        candidate.coverageOutcome == ProviderCoverageOutcome.OBSERVED &&
                        candidate.coverageObservedCount?.let { it > 0 } == true
                }
                else -> false
            }
        }
        else -> emptyList()
    }

    fun assess(
        providerId: ProviderId,
        facetId: String?,
        queryTitle: String,
        independentlyVerifiedAuthors: Set<String>?,
        candidates: List<ProviderWorkCandidate>,
        independentlyVerifiedMangaUpdatesId: String? = null,
        requiredCreatorGroups: List<Set<String>> = emptyList(),
        onRequiredCredits: (required: Int, matched: Int, observed: Int) -> Unit = { _, _, _ -> },
    ): List<ProviderWorkSourceAssessment> {
        val normalizedQuery = normalizeProviderWorkTitle(queryTitle)
        require(normalizedQuery.isNotEmpty()) { "Portfolio query title cannot be empty" }
        val expectedAuthors = independentlyVerifiedAuthors
            ?.flatMap(::creatorKeys)
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }

        require(requiredCreatorGroups.size <= 8)
        require(requiredCreatorGroups.all { it.isNotEmpty() && it.size <= 9 && it.none(String::isBlank) })
        require(requiredCreatorGroups.flatten().distinct().size == requiredCreatorGroups.sumOf { it.size })
        val canonicalKeys = independentlyVerifiedAuthors.orEmpty().map(::mangaAllCatalogCreatorKey).toSet()
        val normalizedRequiredGroups = requiredCreatorGroups.map { group -> group.flatMap(::creatorKeys).toSet() }
        // A flat credit list cannot distinguish two people whose full-name
        // keys overlap. Require independent disjoint groups before using
        // either exact or normalized spellings as adaptation evidence.
        val constraintsVerified = requiredCreatorGroups.all { group -> group.any(canonicalKeys::contains) } &&
            normalizedRequiredGroups.indices.all { index ->
                (0 until index).none { previous ->
                    normalizedRequiredGroups[index].any(normalizedRequiredGroups[previous]::contains)
                }
            }

        val observations = candidates.map { candidate ->
            val exactTitle = sequenceOf(candidate.title)
                .plus(candidate.aliases.asSequence())
                .any { normalizeProviderWorkTitle(it) == normalizedQuery }
            val detailVerified = candidate.detailOutcome in VERIFIED_SOURCE_DETAILS
            val sourceAuthors = candidate.authors.flatMap(::creatorKeys).toSet()
            val catalogId = independentlyVerifiedMangaUpdatesId?.takeIf {
                val url = "https://mangadot.net/manga/${candidate.externalWorkId.substringAfter(':')}"
                providerId.value == MANGAALL_PROVIDER_ID &&
                    facetId in setOf("en", "pt-br") &&
                    candidate.externalWorkId.matches(Regex("mangadot:[1-9][0-9]{0,15}")) &&
                    candidate.url in setOf(url, "$url/") &&
                    it.matches(Regex("[1-9][0-9]{0,17}"))
            }
            val references = candidate.mangaUpdatesReferenceIds
            val catalogConflict = catalogId != null && references.isNotEmpty() &&
                references != listOf(catalogId)
            val catalogMatch = catalogId != null && references == listOf(catalogId)
            // Use the same bounded full-name normalization as ordinary
            // corroboration, but do not let a normalized spelling satisfy
            // more than one independently required creator.
            val matchedGroups = candidate.authors.mapNotNull { credit ->
                val exact = mangaAllCatalogCreatorKey(credit)
                val exactGroup = requiredCreatorGroups.indices.singleOrNull { exact in requiredCreatorGroups[it] }
                val keys = creatorKeys(credit)
                exactGroup ?: normalizedRequiredGroups.indices.singleOrNull { index ->
                    normalizedRequiredGroups[index].any(keys::contains)
                }
            }.toSet().size
            if (requiredCreatorGroups.isNotEmpty() && exactTitle && detailVerified) {
                onRequiredCredits(requiredCreatorGroups.size, matchedGroups, candidate.authors.size)
            }
            val verification = when {
                !exactTitle -> ProviderWorkVerification.TITLE_UNVERIFIED
                expectedAuthors == null || !constraintsVerified ->
                    ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED
                !detailVerified -> ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED
                catalogConflict -> ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
                // For a reviewed adaptation, a shared original writer alone is
                // not proof of the manga edition. Keep every required credit
                // distinct, even when a provider returns a positive chapter count.
                matchedGroups < requiredCreatorGroups.size &&
                    matchedGroups == 0 && sourceAuthors.isNotEmpty() -> ProviderWorkVerification.AUTHOR_CONFLICT
                matchedGroups < requiredCreatorGroups.size -> ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE
                sourceAuthors.isEmpty() && catalogMatch -> ProviderWorkVerification.CATALOG_CORROBORATED
                sourceAuthors.isEmpty() -> ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE
                sourceAuthors.none { it in expectedAuthors } &&
                    !hasCatalogAttestedRomanization(providerId, candidate, independentlyVerifiedAuthors.orEmpty()) ->
                    ProviderWorkVerification.AUTHOR_CONFLICT
                else -> ProviderWorkVerification.AUTHOR_CORROBORATED
            }
            val qualified = hasSourceAttestedAlternateEdition(
                providerId = providerId,
                candidate = candidate,
                baseTitle = queryTitle,
            )
            ProviderWorkSourceAssessment(
                ref = ProviderBindingRef(
                    providerId = providerId,
                    facetId = facetId,
                    externalWorkId = candidate.externalWorkId,
                ),
                workVerification = verification,
                sourceChapterPageAttested = candidate.coverageOutcome == ProviderCoverageOutcome.OBSERVED &&
                    candidate.coverageObservedCount?.let { it > 0 } == true,
                editionQualification = if (qualified) {
                    ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT
                } else {
                    ProviderSourceEditionQualification.UNRESOLVED
                },
            )
        }
        // Explicit negative work evidence must survive duplicate source rows,
        // independently of arrival order. Keep catalog conflict strongest.
        // An incomplete duplicate cannot mask an independently corroborated
        // row. Prefer coverage only within the same verification class; do not
        // combine credits and chapter attestation from different observations.
        // Edition qualification is independent of work verification.
        return observations.groupBy { it.ref }.values.map { group ->
            val selected = group.firstOrNull {
                it.workVerification == ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.AUTHOR_CONFLICT
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.TITLE_UNVERIFIED
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED && it.sourceChapterPageAttested
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED && it.sourceChapterPageAttested
            } ?: group.firstOrNull {
                it.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED
            } ?: group.first()
            if (group.any { it.editionQualification == ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT }) {
                selected.copy(editionQualification = ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT)
            } else {
                selected
            }
        }
    }

    /**
     * One closed, shared edition-variant predicate for discovery, shadow source
     * portfolios and Reader eligibility. Source URL evidence may only exclude
     * a variant; it must never promote a competing HID by popularity or count.
     */
    fun hasSourceAttestedAlternateEdition(
        providerId: ProviderId,
        candidate: ProviderWorkCandidate,
        baseTitle: String,
    ): Boolean {
        val normalizedBase = normalizeProviderWorkTitle(baseTitle)
        if (normalizedBase.isEmpty()) return false
        return sequenceOf(candidate.title)
            .plus(candidate.aliases.asSequence())
            .any { explicitlyQualifiedEdition(it, normalizedBase) } ||
            mangaFireUrlAttestsEditionVariant(providerId, candidate, normalizedBase)
    }

    // Only a catalog's independently attested native credit may establish
    // a transliteration comparison. Never compare two similar Latin names.
    private fun hasCatalogAttestedRomanization(
        providerId: ProviderId,
        candidate: ProviderWorkCandidate,
        verifiedNames: Set<String>,
        requireUnique: Boolean = true,
    ): Boolean {
        if (providerId.value != MANGAALL_PROVIDER_ID ||
            (
                !candidate.externalWorkId.startsWith(MANGAALL_MANGADEX_PREFIX) &&
                    !candidate.externalWorkId.startsWith("mangadot:")
                )
        ) {
            return false
        }
        return candidate.authors.any { source ->
            if (requireUnique) {
                HangulCreatorRomanization.matchesUnique(verifiedNames, source)
            } else {
                HangulCreatorRomanization.matchesAny(verifiedNames, source)
            }
        }
    }

    /**
     * Conservative veto for a competing HID. A complete normalized credit may
     * prevent automatic elimination of that rival, but never grants binding
     * authority. Even incomplete source details may contain such a credit.
     */
    internal fun hasPossibleCreatorMatch(
        providerId: ProviderId,
        candidate: ProviderWorkCandidate,
        verifiedNames: Set<String>,
    ): Boolean {
        val expectedKeys = verifiedNames.flatMap(::creatorKeys).toSet()
        if (expectedKeys.isEmpty()) return false
        return candidate.authors.any { name -> creatorKeys(name).any(expectedKeys::contains) } ||
            hasCatalogAttestedRomanization(providerId, candidate, verifiedNames, requireUnique = false)
    }

    private fun creatorKeys(name: String): Set<String> = buildSet {
        val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
        // A public creator credit may explicitly publish the Latin spelling
        // followed by its Hangul or Han spelling in parentheses. Treat each complete
        // spelling as independently usable, not a concatenation of both.
        // Never split arbitrary Latin parentheticals, labels or partial names.
        val spellings = buildSet {
            add(normalized)
            BILINGUAL_NATIVE_CREDIT.matchEntire(normalized.trim())?.let {
                val native = it.groupValues[2]
                val compact = native.replace(WHITESPACE, "")
                if (compact.length in 2..32 &&
                    (HANGUL_CREDIT.matches(native) || HAN_CREDIT.matches(native))
                ) {
                    add(it.groupValues[1])
                    add(native)
                }
            }
        }
        for (spelling in spellings) {
            normalizeCreator(spelling)?.let(::add)
            // Romanized full names may spell one explicitly hyphenated token
            // with or without a hyphen. Do not concatenate independent words,
            // infer a missing surname or alter single-token pseudonyms.
            if (spelling.trim().split(WHITESPACE).size >= 2) {
                val joined = EXPLICIT_NAME_HYPHEN.replace(spelling) {
                    it.groupValues[1] + it.groupValues[2]
                }
                if (joined != spelling) normalizeCreator(joined)?.let(::add)
            }
        }
    }

    private fun normalizeCreator(name: String): String? {
        // Korean catalogs may insert a space between a surname and given
        // name. Preserve the full Hangul sequence, including its order;
        // ignore only whitespace in an entirely Hangul credit. This is not
        // phonetic transliteration or a Latin pseudonym matching rule.
        val trimmed = name.trim()
        if (HANGUL_CREDIT.matches(trimmed)) {
            return "hangul:" + trimmed.replace(WHITESPACE, "")
        }
        // Preserve the complete native Han sequence as well; sorting spaced
        // characters would conflate distinct names.
        if (HAN_CREDIT.matches(trimmed)) {
            return "han:" + trimmed.replace(WHITESPACE, "")
        }
        val tokens = trimmed.lowercase()
            .split(CREATOR_SEPARATORS)
            .filter(String::isNotBlank)
            .takeIf { it.isNotEmpty() }
            ?: return null
        // This portfolio is only a source of *provisional* chapter evidence;
        // it cannot auto-bind editions or grant Reader access. Full Japanese
        // creator names commonly differ only by a transcribed long vowel:
        // "KUI Ryoko" vs "Ryouko Kui" / "Ryōko Kui". Compare ALL name tokens,
        // without surname-only/fuzzy matching. Do not normalize single-token
        // pseudonyms (e.g. "ONE") into a broader identity.
        val normalized = if (tokens.size >= 2) {
            tokens.map { token ->
                val withoutMacrons = foldLatinIdentityDiacritics(token)
                JAPANESE_LONG_YO.replace(withoutMacrons) { match -> match.value.dropLast(1) }
            }
        } else {
            tokens
        }
        return normalized.sorted().joinToString(" ")
    }

    private fun explicitlyQualifiedEdition(sourceTitle: String, normalizedBase: String): Boolean {
        val name = normalizeProviderWorkTitle(sourceTitle)
        if (!name.startsWith(normalizedBase) || name == normalizedBase) return false
        val suffix = name.removePrefix(normalizedBase).trim()
        if (suffix.none(Char::isLetterOrDigit)) return false
        if (suffix.firstOrNull() !in listOf('(', '[', '-', ':')) return false
        return EDITION_MARKERS.any(suffix::contains)
    }

    /**
     * A verified MangaFire title URL may expose an explicit editorial variant
     * even when the source's primary title and aliases omit the qualifier.
     * This is only negative edition evidence: never infer that another HID is
     * the preferred/canonical edition or use a source URL to prove authors.
     *
     * Reject foreign hosts, schemes, routes, HIDs, query strings, and slug
     * translations that do not match the normalized canonical lookup title.
     */
    private fun mangaFireUrlAttestsEditionVariant(
        providerId: ProviderId,
        candidate: ProviderWorkCandidate,
        normalizedQuery: String,
    ): Boolean {
        val hid = when (providerId.value) {
            MANGAFIRE_PROVIDER_ID -> candidate.externalWorkId
            MANGAALL_PROVIDER_ID ->
                candidate.externalWorkId
                    .takeIf { it.startsWith(MANGAALL_MANGAFIRE_PREFIX) }
                    ?.removePrefix(MANGAALL_MANGAFIRE_PREFIX)
                    ?: return false
            else -> return false
        }
        if (!MANGAFIRE_HID.matches(hid)) return false
        val canonicalSlug = normalizedQuery
            .replace(NON_SLUG_CHARACTERS, "-")
            .trim('-')
        if (canonicalSlug.isEmpty()) return false
        val url = candidate.url ?: return false
        val exactTitleUrl = Regex(
            "^https://mangafire\\.to/title/${Regex.escape(hid)}-([a-z0-9-]+)/?$",
            RegexOption.IGNORE_CASE,
        )
        val pathSlug = exactTitleUrl.matchEntire(url)?.groupValues?.getOrNull(1)?.lowercase()
            ?: return false
        val qualifier = pathSlug.removePrefix("$canonicalSlug-")
        if (qualifier == pathSlug || qualifier.isEmpty()) return false
        return EDITION_SLUG_MARKERS.any { token ->
            qualifier == token || qualifier.startsWith("$token-") ||
                qualifier.endsWith("-$token") || qualifier.contains("-$token-")
        }
    }

    private const val MANGAFIRE_PROVIDER_ID = "app.tsuzuki.mangafire"
    private const val MANGAALL_PROVIDER_ID = "app.tsuzuki.mangaall"
    private const val MANGAALL_MANGAFIRE_PREFIX = "mangafire:"
    private const val MANGAALL_MANGADEX_PREFIX = "mangadex:"
    private val MANGADEX_HID = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val MANGAFIRE_HID = Regex("[a-zA-Z0-9_-]{1,128}")
    private val NON_SLUG_CHARACTERS = Regex("[^a-z0-9]+")
    private val EDITION_SLUG_MARKERS = listOf(
        "fan-colored", "fan-coloredd", "fan-coloured",
        "colored", "coloredd", "coloured",
        "full-color", "full-colour", "omnibus", "one-shot", "oneshot",
        "special-edition",
    )

    private val VERIFIED_SOURCE_DETAILS = setOf(
        ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
        ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
    )
    private val WHITESPACE = Regex("\\s+")
    private val CREATOR_SEPARATORS = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val HANGUL_CREDIT = Regex("""[가-힣]+(?:\s+[가-힣]+)*""")
    private val HAN_CREDIT = Regex("""[\p{IsHan}]+(?:\s+[\p{IsHan}]+)*""")
    private val BILINGUAL_NATIVE_CREDIT = Regex(
        """([\p{IsLatin}][\p{IsLatin}\p{M} ,.'’_\-‐‑]{0,127}?)\s*\(([\p{IsHan}가-힣]+(?:\s+[\p{IsHan}가-힣]+)*)\)""",
    )
    private val EXPLICIT_NAME_HYPHEN = Regex("([A-Za-z])[-‐‑]([A-Za-z])")
    private val JAPANESE_LONG_YO = Regex("(?:ry|ky|gy|sh|ch|j|ny|hy|by|py|my)ou")
    private val EDITION_MARKERS = listOf(
        "colored",
        "coloured",
        "full color",
        "full colour",
        "omnibus",
        "one shot",
        "oneshot",
        "special edition",
    )
}

enum class ProviderWorkVerification {
    AUTHOR_CORROBORATED,
    CATALOG_CORROBORATED,
    CATALOG_REFERENCE_CONFLICT,
    CANONICAL_METADATA_UNVERIFIED,
    SOURCE_DETAIL_UNVERIFIED,
    MISSING_AUTHOR_EVIDENCE,
    AUTHOR_CONFLICT,
    TITLE_UNVERIFIED,
}

/**
 * Shared negative-work policy for new explicit source choices and previously
 * saved Reader bindings. Missing or unavailable metadata alone is not a
 * contradiction of an established binding.
 */
internal fun ProviderWorkVerification.blocksReadingSource(): Boolean =
    this == ProviderWorkVerification.AUTHOR_CONFLICT ||
        this == ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT ||
        this == ProviderWorkVerification.CATALOG_CORROBORATED ||
        this == ProviderWorkVerification.TITLE_UNVERIFIED

enum class ProviderSourceEditionQualification {
    /** No source-attested variant label; this is NOT confirmation of original edition. */
    UNRESOLVED,
    SOURCE_ATTESTED_VARIANT,
}

data class ProviderWorkSourceAssessment(
    val ref: ProviderBindingRef,
    val workVerification: ProviderWorkVerification,
    val editionQualification: ProviderSourceEditionQualification,
    val sourceChapterPageAttested: Boolean = false,
    /** In-memory proof, set only after an exact, independently verified native research preview. */
    val researchCatalogIdentity: String? = null,
) {
    /**
     * A first page with source IDs and numerically valid chapter labels permits
     * *provisional, per-HID* observation only. No editorial equivalence is asserted.
     */
    val canCollectProvisionalChapters: Boolean
        get() = (
            workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED ||
                (workVerification == ProviderWorkVerification.CATALOG_CORROBORATED && researchCatalogIdentity != null)
            ) && editionQualification == ProviderSourceEditionQualification.UNRESOLVED &&
            sourceChapterPageAttested

    /**
     * Explicitly fail closed: work identity is not the authority to create
     * canonical chapters or open Reader pages. Those require independently
     * validated source chapter and editorial identities.
     */
    val canPromoteChapters: Boolean get() = false
    val canOpenReader: Boolean get() = false
}
