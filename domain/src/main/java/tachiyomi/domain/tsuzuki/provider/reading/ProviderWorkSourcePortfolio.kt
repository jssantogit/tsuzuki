package tachiyomi.domain.tsuzuki.provider.reading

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
     * Candidates enter only with source-scoped detail, creator and bounded
     * coverage evidence. Standalone MangaFire remains English. MangaAll's
     * embedded MangaDex lane may enter provisionally when its exact HID, verified
     * authors and requested facet are corroborated; it never inherits MangaFire
     * authority, and it does not prove edition equivalence.
     */
    fun trustedCandidates(
        providerId: ProviderId,
        facetId: String?,
        candidates: List<ProviderWorkCandidate>,
        providerVersionCode: Long = 11L,
    ): List<ProviderWorkCandidate> = when (providerId.value) {
        MANGAFIRE_PROVIDER_ID -> candidates
        MANGAALL_PROVIDER_ID -> candidates.filter { candidate ->
            when {
                MangaAllReadingIdentity.supportsSourceLanguage("mangafire", facetId, providerVersionCode) &&
                    candidate.externalWorkId.startsWith(MANGAALL_MANGAFIRE_PREFIX) ->
                    MANGAFIRE_HID.matches(candidate.externalWorkId.removePrefix(MANGAALL_MANGAFIRE_PREFIX))
                MangaAllReadingIdentity.supportsSourceLanguage("mangadex", facetId, providerVersionCode) &&
                    candidate.externalWorkId.startsWith(MANGAALL_MANGADEX_PREFIX) -> {
                    // Exact detail + expanded authors + observed source rows from the requested
                    // facet; unnumbered rows remain provisional, never fabricated as C1.
                    MANGADEX_HID.matches(candidate.externalWorkId.removePrefix(MANGAALL_MANGADEX_PREFIX)) &&
                        candidate.detailOutcome in VERIFIED_SOURCE_DETAILS &&
                        candidate.authors.any { creatorKeys(it).isNotEmpty() } &&
                        candidate.coverageOutcome == ProviderCoverageOutcome.OBSERVED &&
                        candidate.coverageObservedCount?.let { it > 0 } == true
                }
                providerVersionCode in 13L..21L ->
                    trustRejectionReasons(providerId, facetId, candidate, providerVersionCode).isEmpty()
                else -> false
            }
        }
        else -> emptyList()
    }

    /**
     * Returns every failed admission requirement for an expanded MangaAll source.
     * This is diagnostic-only: trustedCandidates uses the same function, so the
     * recorded reasons cannot drift from the actual publication gate.
     */
    internal fun trustRejectionReasons(
        providerId: ProviderId,
        facetId: String?,
        candidate: ProviderWorkCandidate,
        providerVersionCode: Long,
    ): Set<ProviderWorkSourceTrustRejectionReason> {
        if (providerId.value != MANGAALL_PROVIDER_ID) return emptySet()
        if (providerVersionCode !in 13L..21L) {
            return setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
        }
        val source = candidate.externalWorkId.substringBefore(':')
        val localId = candidate.externalWorkId.substringAfter(':', "")
        val pattern = when (source) {
            "mangaball" -> Regex("[A-Za-z0-9_-]{1,128}")
            "atsumaru" -> Regex("[A-Za-z0-9_-]{1,64}")
            "onisaga" -> if (providerVersionCode in setOf(13L, 14L, 15L)) {
                Regex("[a-z0-9-]{1,100}")
            } else {
                return setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
            }
            "webtoon" -> MangaAllReadingIdentity.webtoonWorkId
            "webcomics" -> Regex("[0-9a-f]{24}")
            "kagane" -> if (providerVersionCode in setOf(13L, 14L, 15L)) {
                Regex("[A-Za-z0-9_-]{1,64}")
            } else {
                return setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
            }
            else -> return setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
        }
        val reasons = linkedSetOf<ProviderWorkSourceTrustRejectionReason>()
        if (source == "webtoon" && !localId.startsWith("$facetId:")) {
            reasons += ProviderWorkSourceTrustRejectionReason.LANGUAGE_MISMATCH
        }
        if (!pattern.matches(localId)) reasons += ProviderWorkSourceTrustRejectionReason.INVALID_SOURCE_ID
        if (!MangaAllReadingIdentity.supportsSourceLanguage(source, facetId, providerVersionCode)) {
            reasons += ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_LANGUAGE
        }
        if (candidate.language != null && !candidate.language.equals(facetId, ignoreCase = true)) {
            reasons += ProviderWorkSourceTrustRejectionReason.LANGUAGE_MISMATCH
        }
        when (candidate.detailOutcome) {
            ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
            ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            -> Unit
            ProviderWorkDetailOutcome.DETAIL_FAILED ->
                reasons += ProviderWorkSourceTrustRejectionReason.DETAIL_FAILED
            ProviderWorkDetailOutcome.IDENTITY_MISMATCH ->
                reasons += ProviderWorkSourceTrustRejectionReason.DETAIL_IDENTITY_MISMATCH
            ProviderWorkDetailOutcome.INVALID_RESPONSE ->
                reasons += ProviderWorkSourceTrustRejectionReason.DETAIL_INVALID_RESPONSE
            ProviderWorkDetailOutcome.CHALLENGE_BLOCKED ->
                reasons += ProviderWorkSourceTrustRejectionReason.DETAIL_CHALLENGE_BLOCKED
            else -> reasons += ProviderWorkSourceTrustRejectionReason.DETAIL_NOT_VERIFIED
        }
        if (candidate.authors.none { creatorKeys(it).isNotEmpty() }) {
            reasons += ProviderWorkSourceTrustRejectionReason.AUTHOR_MISSING
        }
        when (candidate.coverageOutcome) {
            ProviderCoverageOutcome.OBSERVED -> {
                if (candidate.coverageObservedCount?.let { it > 0 } != true) {
                    reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_EMPTY
                }
            }
            ProviderCoverageOutcome.EMPTY -> reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_EMPTY
            ProviderCoverageOutcome.UNKNOWN -> reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_UNKNOWN
            ProviderCoverageOutcome.INVALID_RESPONSE ->
                reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_INVALID_RESPONSE
            ProviderCoverageOutcome.CHALLENGE_BLOCKED ->
                reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_CHALLENGE_BLOCKED
            ProviderCoverageOutcome.FAILED -> reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_FAILED
            null -> reasons += ProviderWorkSourceTrustRejectionReason.COVERAGE_NOT_OBSERVED
        }
        return reasons
    }

    fun assess(
        providerId: ProviderId,
        facetId: String?,
        queryTitle: String,
        independentlyVerifiedAuthors: Set<String>?,
        candidates: List<ProviderWorkCandidate>,
    ): List<ProviderWorkSourceAssessment> {
        val normalizedQuery = normalizeTitle(queryTitle)
        require(normalizedQuery.isNotEmpty()) { "Portfolio query title cannot be empty" }
        val expectedAuthors = independentlyVerifiedAuthors
            ?.flatMap(::creatorKeys)
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }

        return candidates.distinctBy(ProviderWorkCandidate::externalWorkId).map { candidate ->
            val exactTitle = sequenceOf(candidate.title)
                .plus(candidate.aliases.asSequence())
                .any { name ->
                    if (providerId.value == "app.tsuzuki.mangaall") {
                        MangaAllReadingIdentity.matchesExactTitle(queryTitle, name)
                    } else {
                        normalizeTitle(name) == normalizedQuery
                    }
                }
            val detailVerified = candidate.detailOutcome in VERIFIED_SOURCE_DETAILS
            val sourceAuthors = candidate.authors.flatMap(::creatorKeys).toSet()
            val verification = when {
                !exactTitle -> ProviderWorkVerification.TITLE_UNVERIFIED
                expectedAuthors == null -> ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED
                !detailVerified -> ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED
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
                sourceCreatorNames = candidate.authors.filter(String::isNotBlank).distinct().take(8),
                verifiedCreatorNames = independentlyVerifiedAuthors.orEmpty()
                    .filter { it.isNotBlank() && it.length <= 128 }
                    .distinct()
                    .take(8),
            )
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
        val normalizedBase = normalizeTitle(baseTitle)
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
    ): Boolean {
        if (providerId.value != MANGAALL_PROVIDER_ID ||
            candidate.detailOutcome !in VERIFIED_SOURCE_DETAILS
        ) {
            return false
        }
        // Use the same complete-Hangul-credit comparison for new catalog
        // adapters with explicit creator records, not title-only candidates.
        val source = candidate.externalWorkId.substringBefore(':', "")
        val localId = candidate.externalWorkId.substringAfter(':', "")
        val supported = when (source) {
            "mangadex" -> MANGADEX_HID.matches(localId)
            "mangadot" -> localId.isNotBlank()
            "mangafire" -> MANGAFIRE_HID.matches(localId)
            "mangaball" -> Regex("[A-Za-z0-9_-]{1,128}").matches(localId)
            "atsumaru" -> Regex("[A-Za-z0-9_-]{1,64}").matches(localId)
            "onisaga" -> Regex("[a-z0-9-]{1,100}").matches(localId)
            "webtoon" -> MangaAllReadingIdentity.webtoonWorkId.matches(localId)
            "webcomics" -> Regex("[0-9a-f]{24}").matches(localId)
            else -> false
        }
        if (!supported) return false
        return candidate.authors.any { source ->
            HangulCreatorRomanization.matchesUnique(verifiedNames, source)
        }
    }

    private fun creatorKeys(name: String): Set<String> = buildSet {
        val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
        // A public creator credit may explicitly publish the Latin spelling
        // followed by its Hangul or Han spelling in parentheses. Treat each complete
        // spelling as independently usable, not a concatenation of both.
        // Never split arbitrary Latin parentheticals, labels or partial names.
        val spellings = buildSet {
            add(normalized)
            BILINGUAL_HAN_CREDIT.matchEntire(normalized.trim())?.let {
                add(it.groupValues[2])
            }
            BILINGUAL_KOREAN_CREDIT.matchEntire(normalized.trim())?.let {
                val native = it.groupValues[2]
                if (native.count { char -> char in '가'..'힣' } in 2..32) {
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

    internal fun normalizeTitle(title: String): String =
        Normalizer.normalize(title, Normalizer.Form.NFC)
            .replace('’', '\'').replace('‘', '\'').replace('ʼ', '\'')
            .trim().lowercase().replace(WHITESPACE, " ")

    private fun explicitlyQualifiedEdition(sourceTitle: String, normalizedBase: String): Boolean {
        val name = normalizeTitle(sourceTitle)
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
    private val BILINGUAL_HAN_CREDIT = Regex(
        """([\p{IsLatin}][\p{IsLatin}\p{M} ,.'’_\-‐‑]{1,127}?)\s*\(([\p{IsHan}]{2,32})\)""",
    )
    private val BILINGUAL_KOREAN_CREDIT = Regex(
        """([\p{IsLatin}][\p{IsLatin}\p{M} ,.'’_\-‐‑]{0,127}?)\s*\(([가-힣]+(?:\s+[가-힣]+)*)\)""",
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

enum class ProviderWorkSourceTrustRejectionReason {
    UNSUPPORTED_SOURCE,
    INVALID_SOURCE_ID,
    UNSUPPORTED_LANGUAGE,
    LANGUAGE_MISMATCH,
    DETAIL_NOT_VERIFIED,
    DETAIL_IDENTITY_MISMATCH,
    DETAIL_INVALID_RESPONSE,
    DETAIL_CHALLENGE_BLOCKED,
    DETAIL_FAILED,
    AUTHOR_MISSING,
    COVERAGE_NOT_OBSERVED,
    COVERAGE_EMPTY,
    COVERAGE_UNKNOWN,
    COVERAGE_INVALID_RESPONSE,
    COVERAGE_CHALLENGE_BLOCKED,
    COVERAGE_FAILED,
}

enum class ProviderWorkVerification {
    AUTHOR_CORROBORATED,
    CANONICAL_METADATA_UNVERIFIED,
    SOURCE_DETAIL_UNVERIFIED,
    MISSING_AUTHOR_EVIDENCE,
    AUTHOR_CONFLICT,
    TITLE_UNVERIFIED,
}

/** Negative work evidence shared by source selection and existing Reader bindings. */
internal fun ProviderWorkVerification.blocksReadingSource(): Boolean =
    this == ProviderWorkVerification.AUTHOR_CONFLICT || this == ProviderWorkVerification.TITLE_UNVERIFIED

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
    /** Source and canonical creator names are retained only for detailed diagnostics. */
    val sourceCreatorNames: List<String> = emptyList(),
    val verifiedCreatorNames: List<String> = emptyList(),
) {
    /**
     * A first page with valid source chapter IDs permits *provisional, per-HID*
     * observation, including entries whose source does not provide a number. Such
     * rows remain unnumbered evidence and never create canonical chapters by themselves.
     */
    val canCollectProvisionalChapters: Boolean
        get() = workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED &&
            editionQualification == ProviderSourceEditionQualification.UNRESOLVED &&
            sourceChapterPageAttested

    /**
     * Explicitly fail closed: work identity is not the authority to create
     * canonical chapters or open Reader pages. Those require independently
     * validated source chapter and editorial identities.
     */
    val canPromoteChapters: Boolean get() = false
    val canOpenReader: Boolean get() = false
}
