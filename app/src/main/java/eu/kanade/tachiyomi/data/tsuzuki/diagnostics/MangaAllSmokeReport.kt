package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.isPotentialCatalogAliasPeer
import tachiyomi.domain.tsuzuki.catalog.model.knownCatalogOriginCode
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.selectExplicitPrincipalEdition
import tachiyomi.domain.tsuzuki.catalog.model.verifiesNativeCatalogDetail
import java.text.Normalizer
import java.util.Locale

/** Bounded corpus; a quoted field can contain commas, and newlines are also separators. */
internal fun parseSmokeCorpus(input: String): List<String> {
    require(input.length <= 8_192) { "Corpus exceeds input limit" }
    val rows = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var index = 0
    fun finish() {
        val title = field.toString().trim()
        field.clear()
        if (title.isNotEmpty()) {
            require(title.length <= 256) { "Title exceeds input limit" }
            rows += title
        }
    }
    while (index < input.length) {
        when (val char = input[index++]) {
            '"' -> if (quoted && input.getOrNull(index) == '"') {
                field.append('"')
                index++
            } else {
                quoted = !quoted
            }
            ',', '\n', '\r' -> if (quoted) field.append(char) else finish()
            else -> field.append(char)
        }
    }
    require(!quoted) { "Unclosed quoted title" }
    finish()
    val result = rows.distinctBy(::normalizeSmokeTitle)
    require(result.size in 1..50) { "Enter between 1 and 50 titles" }
    return result
}

internal fun normalizeSmokeTitle(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .trim()
    .replace(Regex("\\s+"), " ")
    .lowercase(Locale.ROOT)

/** Never choose the first ranked result on behalf of a test when editions remain ambiguous. */
internal fun exactSmokeMatches(query: String, items: List<CatalogItem>): List<CatalogItem> {
    return items.filter(smokeTargetFilter(query)).distinctBy { it.provider to it.providerId }
}

/**
 * A shorter retrieval hint for long titles when exact-query acquisition is empty.
 * The original title remains the only match target, including in fallback search.
 */
internal fun smokeFallbackRetrievalQuery(query: String): String? {
    val words = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    if (words.size < 5) return null
    return words.takeLast(3).joinToString(" ").takeIf { it.length in 8..128 }
}

internal fun smokeTargetFilter(query: String): (CatalogItem) -> Boolean {
    val target = normalizeSmokeTitle(query)
    return { item ->
        (listOf(item.title, item.preferredDisplayTitle()) + item.titles.values).any {
            normalizeSmokeTitle(it) == target
        }
    }
}

internal data class SmokeCandidateSelection(
    val exact: List<CatalogItem>,
    val primary: List<CatalogItem>,
    val fallback: List<CatalogItem>,
    val directTitleMatches: List<CatalogItem>,
    val aliasMatches: List<CatalogItem>,
    val eligible: List<CatalogItem>,
)

private val MANGAALL_PRIMARY_READER_FORMATS = setOf(
    CatalogItemFormat.MANGA,
    CatalogItemFormat.MANHWA,
    CatalogItemFormat.MANHUA,
    CatalogItemFormat.WEBTOON,
)
private val MANGAALL_FALLBACK_READER_FORMATS = setOf(
    CatalogItemFormat.ONE_SHOT,
    CatalogItemFormat.DOUJIN,
)

/**
 * Series formats take precedence. One-shots/doujin are eligible only when no primary
 * manga/manhwa/manhua/webtoon identity matches the query. Novels and unknown formats
 * are never silently opened by the MangaALL reading smoke.
 */
internal fun selectMangaAllSmokeCandidates(
    query: String,
    items: List<CatalogItem>,
): SmokeCandidateSelection {
    val exact = exactSmokeMatches(query, items)
    val primary = exact.filter { it.format in MANGAALL_PRIMARY_READER_FORMATS }
    val fallback = if (primary.isEmpty()) {
        exact.filter { it.format in MANGAALL_FALLBACK_READER_FORMATS }
    } else {
        emptyList()
    }
    val formatCandidates = if (primary.isNotEmpty()) primary else fallback
    val directTitleMatches = formatCandidates.filter { smokeMatchBasis(query, it) != "TITLE_MAP_ENTRY" }
    val aliasMatches = formatCandidates.filter { smokeMatchBasis(query, it) == "TITLE_MAP_ENTRY" }
    val eligible = if (directTitleMatches.isEmpty()) {
        formatCandidates
    } else {
        // A translated native title must not lose its opportunity to supply a
        // published crosswalk just because another catalog uses the query as primary.
        val directProviders = directTitleMatches.map(CatalogItem::provider).toSet()
        formatCandidates.filter { item ->
            item in directTitleMatches ||
                (
                    item.provider !in directProviders &&
                        directTitleMatches.any { anchor -> isPotentialCatalogAliasPeer(anchor, item) }
                    )
        }
    }
    return SmokeCandidateSelection(exact, primary, fallback, directTitleMatches, aliasMatches, eligible)
}

/**
 * A sparse Kitsu record is not a materialization authority. For a manhua
 * explicitly published under both the requested and native titles by an
 * independent catalog, test that independently verified record without
 * attaching Kitsu's ID. Neither UI grouping nor a crosswalk is inferred.
 */
internal fun selectVerifiedManhuaAliasForSmoke(
    query: String,
    eligible: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
): CatalogItem? {
    if (eligible.size != 2 || eligible.any { it.hasIdentityConflict || it.identityConflict }) return null
    val sparse = eligible.singleOrNull { it.provider == "kitsu" } ?: return null
    val independent = eligible.singleOrNull { it.provider == "mangaupdates" } ?: return null
    val sparseDetail = details[sparse.provider to sparse.providerId] ?: return null
    val verified = details[independent.provider to independent.providerId] ?: return null
    if (!verifiesNativeCatalogDetail(sparse, sparseDetail) || !verifiesNativeCatalogDetail(independent, verified)) {
        return null
    }
    if (listOf(sparse, sparseDetail, independent, verified).any {
            it.format != CatalogItemFormat.MANHUA || it.hasIdentityConflict || it.identityConflict
        }
    ) {
        return null
    }
    if (listOf(sparse, sparseDetail).any { row ->
            row.authors.isNotEmpty() || row.artists.isNotEmpty() ||
                row.externalIds.any { (provider, id) -> provider != row.provider || id != row.providerId }
        }
    ) {
        return null
    }
    if (verified.authors.isEmpty() ||
        verified.externalIds.any { (provider, id) -> provider != verified.provider || id != verified.providerId }
    ) {
        return null
    }
    if (!smokeTargetFilter(query)(sparseDetail) || !smokeTargetFilter(query)(verified)) return null
    val native = sparseDetail.titles.entries
        .filter { (key, _) ->
            val normalized = key.lowercase(Locale.ROOT).replace('-', '_')
            normalized == "zh" || normalized.startsWith("zh_")
        }
        .map { it.value }
        .firstOrNull { name ->
            name.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } &&
                normalizeSmokeTitle(name) != normalizeSmokeTitle(query) &&
                smokeTargetFilter(name)(sparse) && smokeTargetFilter(name)(verified)
        } ?: return null
    if (!smokeTargetFilter(native)(independent)) return null
    val year = sparseDetail.startDate?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 } ?: return null
    if (verified.startDate?.take(4)?.toIntOrNull() != year) return null
    val origins = listOfNotNull(sparseDetail.knownCatalogOriginCode(), verified.knownCatalogOriginCode())
    if (origins.distinct().size > 1) return null
    if (listOf(
            sparseDetail.chapterCount to verified.chapterCount,
            sparseDetail.volumeCount to verified.volumeCount,
        ).any { (a, b) -> a != null && b != null && a > 0 && b > 0 && a != b }
    ) {
        return null
    }
    return verified
}

/**
 * Accept only one fully corroborated presentation group, not a single title-first visual card.
 * Retain the representative's own published IDs; visual corroboration cannot mint a crosswalk.
 */
internal fun selectCorroboratedSmokeCandidate(
    eligible: List<CatalogItem>,
    projection: CatalogPresentationProjection,
): CatalogItem? {
    if (eligible.size < 2 || eligible.any(CatalogItem::hasIdentityConflict)) return null
    val representative = projection.items.singleOrNull()?.takeUnless(CatalogItem::hasIdentityConflict) ?: return null
    val group = projection.groups.singleOrNull() ?: return null
    if (group.representative != representative || group.suppressed.any(CatalogItem::hasIdentityConflict)) return null
    val original = eligible.associateBy { it.provider to it.providerId }
    val members = listOf(group.representative) + group.suppressed
    if (members.size != eligible.size || members.map { it.provider to it.providerId }.toSet() != original.keys) {
        return null
    }
    val native = original[representative.provider to representative.providerId] ?: return null
    if (representative.externalIds != native.externalIds || representative.format != native.format) return null
    return native
}

/**
 * Only a separately verified identity consolidation may carry additional native IDs.
 * A presentation-only match remains on the original representative.
 */
internal fun selectVerifiedSmokeDetailMerge(
    eligible: List<CatalogItem>,
    native: CatalogItem,
    consolidated: List<CatalogItem>,
): CatalogItem? {
    val merged = selectFullyVerifiedSmokeDetailIdentity(eligible, consolidated) ?: return null
    return merged.takeIf {
        it.provider == native.provider && it.providerId == native.providerId && it.format == native.format
    }
}

/**
 * Canonical exact consolidation is independent of presentation grouping.
 * A fully verified set need not first satisfy the visual duplicate projection.
 */
internal fun selectFullyVerifiedSmokeDetailIdentity(
    eligible: List<CatalogItem>,
    consolidated: List<CatalogItem>,
): CatalogItem? {
    if (eligible.size < 2 || eligible.any(CatalogItem::hasIdentityConflict)) return null
    val merged = consolidated.singleOrNull()?.takeUnless(CatalogItem::hasIdentityConflict) ?: return null
    if (eligible.none { it.provider == merged.provider && it.providerId == merged.providerId }) return null
    if (eligible.any { it.format != merged.format }) return null
    val identities = merged.externalIds + (merged.provider to merged.providerId)
    if (eligible.any { item -> identities[item.provider] != item.providerId }) return null
    if (eligible.any { item -> item.externalIds.any { (provider, id) -> identities[provider] != id } }) return null
    return merged
}

/**
 * Require complete identity coverage before considering a principal edition.
 * A quarantine may be recovered by the native reconciliation, but a clean
 * original claim must not disappear in order to make a rival selectable.
 */
internal fun selectSmokePrincipalEdition(
    query: String,
    eligible: List<CatalogItem>,
    consolidated: List<CatalogItem>,
): CatalogItem? {
    if (eligible.size < 2 || consolidated.size < 2 || consolidated.any(CatalogItem::hasIdentityConflict)) return null
    if (eligible.any { original ->
            val owners = consolidated.filter { row ->
                (row.externalIds + (row.provider to row.providerId))[original.provider] == original.providerId
            }
            val owner = owners.singleOrNull() ?: return@any true
            val claims = owner.externalIds + (owner.provider to owner.providerId)
            owner.format != original.format ||
                (!original.hasIdentityConflict && original.externalIds.any { (provider, id) -> claims[provider] != id })
        }
    ) {
        return null
    }
    // Every reconciled row must originate from the supplied candidate set.
    if (consolidated.any { row ->
            eligible.none { it.provider == row.provider && it.providerId == row.providerId }
        }
    ) {
        return null
    }
    return selectExplicitPrincipalEdition(query, consolidated)
}

internal fun smokeMatchBasis(query: String, item: CatalogItem): String {
    val target = normalizeSmokeTitle(query)
    return when {
        normalizeSmokeTitle(item.title) == target -> "PRIMARY_TITLE"
        item.titles.values.any { normalizeSmokeTitle(it) == target } -> "TITLE_MAP_ENTRY"
        normalizeSmokeTitle(item.preferredDisplayTitle()) == target -> "DISPLAY_TITLE"
        else -> "NONE"
    }
}

internal fun smokeReaderEligibility(item: CatalogItem, selection: SmokeCandidateSelection): String =
    when {
        item in selection.eligible && item in selection.primary -> "PRIMARY_READER_FORMAT"
        item in selection.eligible -> "FALLBACK_READER_FORMAT"
        item in selection.aliasMatches && selection.directTitleMatches.isNotEmpty() ->
            "SUPPRESSED_BY_DIRECT_TITLE_MATCH"
        item.format in MANGAALL_FALLBACK_READER_FORMATS && selection.primary.isNotEmpty() ->
            "SUPPRESSED_BY_PRIMARY_FORMAT"
        item.format == CatalogItemFormat.NOVEL -> "EXCLUDED_NOVEL"
        item.format == CatalogItemFormat.UNKNOWN -> "EXCLUDED_UNKNOWN_FORMAT"
        else -> "EXCLUDED_NON_READER_FORMAT"
    }

internal fun smokePublishedIdentities(item: CatalogItem): List<String> =
    item.externalIds.entries
        .asSequence()
        .filter { (provider, externalId) ->
            provider.matches(Regex("[a-zA-Z0-9_.-]{1,64}")) &&
                externalId.isNotBlank() && externalId.length <= 128
        }
        .sortedBy { it.key }
        .take(12)
        .map { (provider, externalId) -> "$provider:$externalId" }
        .toList()

/** Read the aggregate terminal event in the actual v2 recorder format, never a per-source success. */
internal fun smokeChapterInventoryOutcome(report: String?): String {
    val finalInventoryEvent = report
        ?.lineSequence()
        ?.lastOrNull { it.startsWith("REFRESH_RESULT|outcome=") && "|event=" in it }
        ?: return "UNKNOWN"
    val outcome = finalInventoryEvent.substringAfter("|outcome=").substringBefore('|')
    val reasons = finalInventoryEvent.substringAfter("|reasons=", "").substringBefore('|').split(',')
    return when (outcome) {
        "SUCCESS" -> if ("CACHE_SNAPSHOT:1" in reasons) "CACHE_REUSED" else "TECHNICALLY_COMPLETE"
        "PARTIAL" -> "PARTIAL"
        "EMPTY" -> "EMPTY"
        "TIMEOUT" -> "TIMEOUT"
        "FAILED", "NETWORK_ERROR", "HTTP_ERROR", "EXTENSION_ERROR",
        "MALFORMED_RESPONSE", "SOURCE_UNAVAILABLE", "INDETERMINATE", "CAPTCHA_REQUIRED",
        -> "FAILED"
        else -> "UNKNOWN"
    }
}

/** Stable, content-free failure codes for the user-triggered smoke report. */
internal fun smokeFailureReason(error: Throwable): String = when ((error as? IllegalStateException)?.message) {
    "No independently published provider identity is available for this catalog item" ->
        "INDEPENDENT_IDENTITY_UNAVAILABLE"
    "No enabled independent metadata provider verified this catalog identity" ->
        "INDEPENDENT_IDENTITY_UNVERIFIED"
    "Independent providers returned identities that could not be reconciled safely" ->
        "INDEPENDENT_IDENTITY_CONFLICT"
    "Current search details conflict with an independent catalog identity" ->
        "CURRENT_SEARCH_IDENTITY_CONFLICT"
    "Independent catalog details conflict with the requested identity" ->
        "INDEPENDENT_IDENTITY_CONFLICT"
    else -> error.javaClass.simpleName
}

/** Transport identity verification does not make contradictory metadata clean. */
internal fun smokeBibliographyDetailStageOutcome(
    values: Collection<SmokeBibliographyDetailEvidence>,
    skipped: Int,
): SmokeOutcome = when {
    values.isEmpty() && skipped == 0 -> SmokeOutcome.EMPTY
    skipped == 0 && values.all { it.outcome == "VERIFIED" && it.identityConflict == false } -> SmokeOutcome.PASSED
    else -> SmokeOutcome.PARTIAL
}

/** A bounded, source-faithful record for investigating exact-title bibliography collisions. */
internal fun smokeBibliographyDetailEvidence(
    searchItem: CatalogItem,
    detailItem: CatalogItem,
): SmokeBibliographyDetailEvidence {
    fun boundedNames(values: List<String>): List<String> = values.asSequence()
        .filter { it.isNotBlank() && it.length <= 128 }
        .distinct()
        .take(8)
        .toList()

    val sourceTitles = detailItem.titles.entries
        .asSequence()
        .filter { (key, value) ->
            key.isNotBlank() && key.length <= 32 && value.isNotBlank() && value.length <= 256
        }
        .sortedBy { it.key }
        .take(16)
        .associate { it.key to it.value }

    if (detailItem.provider != searchItem.provider || detailItem.providerId != searchItem.providerId) {
        return SmokeBibliographyDetailEvidence(
            outcome = "IDENTITY_MISMATCH",
            verificationScope = "NONE",
            provider = detailItem.provider.take(64),
            providerItemId = detailItem.providerId.takeIf { it.isNotBlank() && it.length <= 128 },
            sourceTitle = detailItem.title.take(256),
            sourceTitles = sourceTitles,
            format = detailItem.format.name,
            identityConflict = detailItem.hasIdentityConflict,
        )
    }

    return SmokeBibliographyDetailEvidence(
        outcome = "VERIFIED",
        verificationScope = "PROVIDER_AND_ITEM_ID",
        provider = detailItem.provider.take(64),
        providerItemId = detailItem.providerId.takeIf { it.isNotBlank() && it.length <= 128 },
        sourceTitle = detailItem.title.take(256),
        sourceTitles = sourceTitles,
        format = detailItem.format.name,
        identityConflict = detailItem.hasIdentityConflict,
        authors = boundedNames(detailItem.authors),
        artists = boundedNames(detailItem.artists),
        publishedIdentities = smokePublishedIdentities(detailItem),
        startDate = detailItem.startDate?.take(16),
        endDate = detailItem.endDate?.take(16),
        chapterCount = detailItem.chapterCount,
        volumeCount = detailItem.volumeCount,
        country = detailItem.country?.take(32),
        status = detailItem.status.name,
        publishers = boundedNames(detailItem.publishers),
        magazines = boundedNames(detailItem.magazines),
        demographics = boundedNames(detailItem.demographics),
        genres = boundedNames(detailItem.genres),
        tags = boundedNames(detailItem.tags),
    )
}

internal fun smokeBibliographyCandidate(
    query: String,
    item: CatalogItem,
    selection: SmokeCandidateSelection,
    catalogItemRef: String?,
    detailEvidence: SmokeBibliographyDetailEvidence? = null,
): SmokeBibliographyCandidate {
    val sourceTitles = item.titles.entries
        .asSequence()
        .filter { (key, value) ->
            key.isNotBlank() && key.length <= 32 && value.isNotBlank() && value.length <= 256
        }
        .sortedBy { it.key }
        .take(16)
        .associate { it.key to it.value }

    fun boundedNames(values: List<String>): List<String> = values.asSequence()
        .filter { it.isNotBlank() && it.length <= 128 }
        .distinct()
        .take(8)
        .toList()

    return SmokeBibliographyCandidate(
        provider = item.provider,
        displayTitle = item.preferredDisplayTitle().take(256),
        format = item.format.name,
        identityConflict = item.hasIdentityConflict,
        catalogItemRef = catalogItemRef,
        publishedIdentityCount = item.externalIds.size,
        providerItemId = item.providerId.takeIf { it.isNotBlank() && it.length <= 128 },
        sourceTitle = item.title.take(256),
        sourceTitles = sourceTitles,
        matchBasis = smokeMatchBasis(query, item),
        readerEligibility = smokeReaderEligibility(item, selection),
        authors = boundedNames(item.authors),
        artists = boundedNames(item.artists),
        startDate = item.startDate?.take(16),
        endDate = item.endDate?.take(16),
        chapterCount = item.chapterCount,
        volumeCount = item.volumeCount,
        publishedIdentities = smokePublishedIdentities(item),
        country = item.country?.take(32),
        status = item.status.name,
        publishers = boundedNames(item.publishers),
        magazines = boundedNames(item.magazines),
        demographics = boundedNames(item.demographics),
        genres = boundedNames(item.genres).take(8),
        tags = boundedNames(item.tags).take(8),
        detailEvidence = detailEvidence,
    )
}

@Serializable
enum class SmokeOutcome {
    PASSED,
    PARTIAL,
    EMPTY,
    AMBIGUOUS,
    FAILED,
    TIMEOUT,
    CANCELLED,
    NOT_RUN,
}

@Serializable
data class SmokeStageResult(
    val stage: String,
    val outcome: SmokeOutcome,
    val elapsedMillis: Long,
    val counts: Map<String, Int> = emptyMap(),
    val reason: String? = null,
    val completedAtMillis: Long? = null,
)

@Serializable
data class SmokeRating(
    val source: String,
    val value: Double,
    val scale: Double,
    val votes: Int?,
)

@Serializable
data class SmokeChapterDiagnostics(
    val outcome: String,
    val report: String? = null,
    val byteCount: Int = 0,
    val eventCount: Int = 0,
    val inventoryOutcome: String = "UNKNOWN",
    val technicalInventoryComplete: Boolean = false,
    val editorialCompletenessConfirmed: Boolean = false,
)

@Serializable
data class SmokeReaderFacet(
    val source: String,
    val language: String?,
    val observed: Boolean,
    val knownWorks: Int,
    val eligibleWorks: Int,
    val mappedRows: Int,
    val matchingUnmapped: Int,
    val matchingOtherChapter: Int,
    val preDedup: Int,
    val options: Int,
    val labelEligible: Int,
    val rejections: Map<String, Int>,
    val observedRows: Int? = null,
    val identityRejections: Map<String, Int> = emptyMap(),
    val authorizationRejections: Map<String, Int> = emptyMap(),
)

@Serializable
data class SmokeWorkInventoryFacet(
    val source: String,
    val language: String?,
    val knownWorks: Int,
    val persistedRows: Int,
    val unmappedRows: Int,
    val mappedMissingChapter: Int,
    val mappedNotPresented: Int,
    val mappedPresented: Int,
    val unmappedReasonCounts: Map<String, Int> = emptyMap(),
)

@Serializable
data class SmokeWorkInventory(
    val outcome: String,
    val facets: List<SmokeWorkInventoryFacet> = emptyList(),
    val unattributedProviderRows: Int? = null,
    val persistedCanonicalChapters: Int? = null,
)

@Serializable
data class SmokeReaderSample(
    val chapterNumber: String,
    val chapterVolume: Int?,
    val facets: List<SmokeReaderFacet>,
    val unattributedMapped: Int,
)

@Serializable
data class SmokePageLanguageCoverage(
    val requested: List<String>,
    val available: List<String>,
    val probed: List<String>,
    val missing: List<String>,
    // Null denotes historical reports without outcome-aware coverage.
    val planned: List<String>? = null,
    val attempted: List<String>? = null,
    val successful: List<String>? = null,
    val terminalWithoutSuccess: List<String>? = null,
    val availableUnattempted: List<String>? = null,
)

@Serializable
data class SmokePageProbe(
    val chapterNumber: String,
    val chapterVolume: Int?,
    val source: String,
    val language: String?,
    val operationId: String,
    val outcome: SmokeOutcome,
    val elapsedMillis: Long,
    val pageCount: Int? = null,
    val reason: String? = null,
    val terminal: Boolean? = null,
)

@Serializable
data class SmokeBibliographyCandidate(
    val provider: String,
    val displayTitle: String,
    val format: String,
    val identityConflict: Boolean,
    val catalogItemRef: String?,
    val publishedIdentityCount: Int,
    val providerItemId: String? = null,
    val sourceTitle: String? = null,
    val sourceTitles: Map<String, String> = emptyMap(),
    val matchBasis: String = "UNKNOWN",
    val readerEligibility: String = "UNKNOWN",
    val authors: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val startDate: String? = null,
    val endDate: String? = null,
    val chapterCount: Int? = null,
    val volumeCount: Int? = null,
    val publishedIdentities: List<String> = emptyList(),
    val country: String? = null,
    val status: String = "UNKNOWN",
    val publishers: List<String> = emptyList(),
    val magazines: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val detailEvidence: SmokeBibliographyDetailEvidence? = null,
)

@Serializable
data class SmokeBibliographyDetailEvidence(
    val outcome: String,
    /** VERIFIED certifies the exact source provider and item ID only, not a cross-provider work identity. */
    val verificationScope: String? = null,
    val provider: String? = null,
    val providerItemId: String? = null,
    val sourceTitle: String? = null,
    val sourceTitles: Map<String, String> = emptyMap(),
    val format: String? = null,
    val identityConflict: Boolean? = null,
    val authors: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val publishedIdentities: List<String> = emptyList(),
    val startDate: String? = null,
    val endDate: String? = null,
    val chapterCount: Int? = null,
    val volumeCount: Int? = null,
    val country: String? = null,
    val status: String? = null,
    val publishers: List<String> = emptyList(),
    val magazines: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
)

/** Independent evidence axes; a usable page list does not certify inventory exhaustion. */
@Serializable
data class SmokeWorkAssessment(
    val chapterAcquisition: SmokeOutcome? = null,
    val observedChapters: Int? = null,
    val technicalInventory: SmokeOutcome? = null,
    val editorialCompletenessConfirmed: Boolean? = null,
    val readerEligibility: SmokeOutcome? = null,
    val eligibleReaderSamples: Int? = null,
    val pageListsRequested: Boolean,
    val pageListOutcome: SmokeOutcome? = null,
    val successfulPageLists: Int? = null,
    val inventoryAudit: SmokeInventoryAuditSummary? = null,
)

/** Independent persistence/projection counters; absence of stored rows is not proof of upstream absence. */
@Serializable
data class SmokeInventoryAuditSummary(
    val persistedRows: Long,
    val knownWorkAssociations: Long,
    val unmappedRows: Long,
    val mappedMissingChapter: Long,
    val mappedNotPresented: Long,
    val mappedPresented: Long,
    val unattributedRows: Int?,
    val persistedCanonicalChapters: Int?,
)

internal fun summarizeSmokeInventoryAudit(inventory: SmokeWorkInventory?): SmokeInventoryAuditSummary? {
    if (inventory == null || inventory.outcome != "CAPTURED") return null
    val facets = inventory.facets
    return SmokeInventoryAuditSummary(
        persistedRows = facets.sumOf { it.persistedRows.toLong() },
        knownWorkAssociations = facets.sumOf { it.knownWorks.toLong() },
        unmappedRows = facets.sumOf { it.unmappedRows.toLong() },
        mappedMissingChapter = facets.sumOf { it.mappedMissingChapter.toLong() },
        mappedNotPresented = facets.sumOf { it.mappedNotPresented.toLong() },
        mappedPresented = facets.sumOf { it.mappedPresented.toLong() },
        unattributedRows = inventory.unattributedProviderRows,
        persistedCanonicalChapters = inventory.persistedCanonicalChapters,
    )
}

internal fun smokeWorkAssessment(work: SmokeWorkReport, checkPageLists: Boolean): SmokeWorkAssessment {
    fun stage(name: String) = work.stages.lastOrNull { it.stage == name }
    val chapters = stage("chapters")
    val reader = stage("reader")
    val pageLists = stage("page_lists")
    val hasReaderEvidence = work.readerSamples.isNotEmpty() || reader?.counts?.containsKey("with_options") == true
    val hasPageEvidence = work.pageProbes.isNotEmpty() || pageLists?.counts?.containsKey("nonempty_page_lists") == true
    return SmokeWorkAssessment(
        chapterAcquisition = chapters?.outcome,
        inventoryAudit = summarizeSmokeInventoryAudit(work.workInventory),
        observedChapters = chapters?.counts?.get("observed"),
        technicalInventory = stage("technical_inventory")?.outcome,
        editorialCompletenessConfirmed = work.chapterDiagnostics?.editorialCompletenessConfirmed,
        readerEligibility = reader?.outcome,
        eligibleReaderSamples = if (hasReaderEvidence) {
            work.readerSamples.count { sample -> sample.facets.any { it.labelEligible > 0 } }
                .takeIf { work.readerSamples.isNotEmpty() } ?: reader?.counts?.get("with_options")
        } else {
            null
        },
        pageListsRequested = checkPageLists,
        pageListOutcome = pageLists?.outcome.takeIf { checkPageLists },
        successfulPageLists = if (checkPageLists && hasPageEvidence) {
            work.pageProbes.count {
                it.terminal == true && it.outcome == SmokeOutcome.PASSED && (it.pageCount ?: 0) > 0
            }
                .takeIf { work.pageProbes.isNotEmpty() } ?: pageLists?.counts?.get("nonempty_page_lists")
        } else {
            null
        },
    )
}

@Serializable
data class SmokeWorkReport(
    val query: String,
    val stages: List<SmokeStageResult>,
    val finished: Boolean = false,
    val searchDisplayTitle: String? = null,
    val detailsDisplayTitle: String? = null,
    val searchRatings: List<SmokeRating> = emptyList(),
    val detailsRatings: List<SmokeRating> = emptyList(),
    val searchAggregate: SmokeRating? = null,
    val detailsAggregate: SmokeRating? = null,
    val chapterDiagnostics: SmokeChapterDiagnostics? = null,
    val readerSamples: List<SmokeReaderSample> = emptyList(),
    val ordinal: Int? = null,
    val operationId: String? = null,
    val startedAtMillis: Long? = null,
    val endedAtMillis: Long? = null,
    val searchWorkflowId: String? = null,
    val searchRetrievalQueries: List<String> = emptyList(),
    val searchWorkflowIds: List<String> = emptyList(),
    val canonicalTitleRef: String? = null,
    val catalogItemRef: String? = null,
    val canonicalIdentityState: String? = null,
    val bibliographyCandidates: List<SmokeBibliographyCandidate> = emptyList(),
    val pageProbes: List<SmokePageProbe> = emptyList(),
    val pageLanguageCoverage: SmokePageLanguageCoverage? = null,
    val availablePageProbeFacets: Int? = null,
    val plannedPageProbes: Int? = null,
    val interruption: String? = null,
    val stagesWithoutTerminalResult: List<String> = emptyList(),
    val searchEnrichmentComplete: Boolean? = null,
    val activeStage: String? = null,
    val assessment: SmokeWorkAssessment? = null,
    val workInventory: SmokeWorkInventory? = null,
    val searchPresentationRowPresent: Boolean? = null,
) {
    val passed: Boolean
        get() = finished && stages.isNotEmpty() && stages.all { it.outcome == SmokeOutcome.PASSED }

    fun finish(checkPageLists: Boolean = false): SmokeWorkReport {
        val missing = missingStages(checkPageLists)
            .map { SmokeStageResult(it, SmokeOutcome.NOT_RUN, 0, reason = "Previous stage unavailable") }
        return copy(stages = stages + missing, finished = true, activeStage = null)
    }

    /** Missing terminal checkpoints after process loss are unknown, not evidence of a stage never starting. */
    fun interrupted(reason: String, checkPageLists: Boolean, endedAtMillis: Long? = null): SmokeWorkReport {
        if (finished) return this
        return copy(
            interruption = reason,
            stagesWithoutTerminalResult = missingStages(checkPageLists),
            endedAtMillis = endedAtMillis ?: this.endedAtMillis,
        )
    }

    private fun missingStages(checkPageLists: Boolean): List<String> {
        val observed = stages.map { it.stage }.toSet()
        val required = listOf(
            "search",
            "bibliography",
            "details",
            "display_title",
            "ratings",
            "chapters",
            "technical_inventory",
            "reader",
        ) +
            if (checkPageLists) listOf("page_lists") else emptyList()
        return required.filterNot { it in observed }
    }
}

@Serializable
data class MangaAllSmokeReport(
    val schemaVersion: Int = 2,
    val runId: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long? = null,
    val outcome: SmokeOutcome = SmokeOutcome.PARTIAL,
    val captureComplete: Boolean = false,
    val captureId: String? = null,
    val captureStartMillis: Long? = null,
    val captureEndMillis: Long? = null,
    val captureExpiresAtMillis: Long? = null,
    val ownsCapture: Boolean = false,
    val interruption: String? = null,
    val works: List<SmokeWorkReport> = emptyList(),
    val remainingTitles: List<String> = emptyList(),
    val checkPageLists: Boolean = false,
    val note: String = "Data projection and Reader eligibility; optional page-list sampling only. " +
        "Bibliography selection prefers MANGA/MANHWA/MANHUA/WEBTOON; ONE_SHOT/DOUJIN are fallback-only. " +
        "Within reader formats, direct provider titles outrank title-map aliases; " +
        "NOVEL and UNKNOWN are not selected. " +
        "This is smoke selection only: it never merges catalog identities or publishes crosswalks. " +
        "Candidate records include provider IDs, source titles, creator/date evidence, published IDs, country, " +
        "publishers, magazines, demographics, status, genres and tags. Ambiguous exact identities also receive " +
        "bounded metadata detail checks by exact provider ID. VERIFIED certifies only provider and item ID, " +
        "not a cross-provider bibliographic identity; detail evidence preserves source title maps, " +
        "identity conflicts, " +
        "creators, published IDs and publisher metadata. This never auto-selects or merges them. " +
        "Per-title chapter-pipeline diagnostics are embedded when the capture slot is free; " +
        "manual captures are preserved. " +
        "Technical inventory exhaustion is reported separately from observed chapters " +
        "and never implies editorial completeness. " +
        "Independent assessment axes distinguish acquisition, inventory, Reader eligibility and page-list results; " +
        "language coverage separates available, planned, attempted, terminal and successful probes. " +
        "No images downloaded, pages rendered or progress changed by page-list probes. " +
        "Facet observed means persisted evidence, not proof of a fresh query. Logcat includes ordinary app logs. " +
        "Work intervals alone do not establish event ownership; use explicit references where available.",
)
