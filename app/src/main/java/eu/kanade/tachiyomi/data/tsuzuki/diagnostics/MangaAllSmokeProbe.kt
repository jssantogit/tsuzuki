package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.ui.reader.readerProviderSourceName
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenModel
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.detail.ChapterDiagnosticsStartOutcome
import eu.kanade.tachiyomi.ui.tsuzuki.search.executeCatalogSearchPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.app.di.MihonViewModelFactory
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderSet
import tachiyomi.domain.tsuzuki.catalog.diagnostics.toCatalogDiagnosticOutcome
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.recoverVerifiedCatalogIdentity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDelivery
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDiagnosticScope
import tachiyomi.domain.tsuzuki.provider.reading.ReaderCandidateFacet
import tachiyomi.domain.tsuzuki.provider.reading.ResolveProviderChapterReading
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Uses production search, detail ViewModel and Reader resolver without opening a reading session. */
@Inject
class MangaAllSmokeProbe(
    private val searchIntegrations: SearchIntegrations,
    private val registry: IntegrationRegistry,
    private val materializeTitle: MaterializeCanonicalTitleFromCatalog,
    private val viewModelFactory: MihonViewModelFactory,
    private val resolveReading: ResolveProviderChapterReading,
    private val recorder: StructuredDiagnosticRecorder,
) {
    suspend fun execute(
        query: String,
        checkPageLists: Boolean = false,
        onProgress: suspend (SmokeWorkReport) -> Unit,
    ): SmokeWorkReport =
        withContext(Dispatchers.Default) {
            var report = SmokeWorkReport(query, emptyList())
            suspend fun checkpoint() = onProgress(report)
            suspend fun finish(
                stage: String,
                outcome: SmokeOutcome,
                started: TimeMark,
                counts: Map<String, Int> = emptyMap(),
                reason: String? = null,
            ) {
                report = report.copy(
                    activeStage = null,
                    stages = report.stages + SmokeStageResult(
                        stage,
                        outcome,
                        started.elapsedNow().inWholeMilliseconds,
                        counts,
                        reason,
                        completedAtMillis = Clock.System.now().toEpochMilliseconds(),
                    ),
                )
                checkpoint()
            }

            suspend fun <T : Any> attempt(stage: String, limit: Long, block: suspend () -> T): T? {
                val started = TimeSource.Monotonic.markNow()
                return try {
                    report = report.copy(activeStage = stage)
                    checkpoint()
                    val result = withTimeoutOrNull(limit) { block() }
                    if (result == null) finish(stage, SmokeOutcome.TIMEOUT, started)
                    result
                } catch (error: CancellationException) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        finish(stage, SmokeOutcome.CANCELLED, started)
                    }
                    throw error
                } catch (error: Exception) {
                    finish(stage, SmokeOutcome.FAILED, started, reason = smokeFailureReason(error))
                    null
                }
            }

            checkpoint()
            val searchStart = TimeSource.Monotonic.markNow()
            val searchResult = attempt("search", SEARCH_LIMIT_MS) {
                suspend fun retrieve(retrievalQuery: String): SmokeSearchResult {
                    report = report.copy(searchRetrievalQueries = report.searchRetrievalQueries + retrievalQuery)
                    checkpoint()
                    return search(
                        query = retrievalQuery,
                        expectedTitle = query,
                        onTrace = { workflowId ->
                            report = report.copy(
                                searchWorkflowId = workflowId,
                                searchWorkflowIds = report.searchWorkflowIds + workflowId,
                            )
                            checkpoint()
                        },
                        onBaseReady = {
                            report = report.copy(activeStage = "search_enrichment")
                            checkpoint()
                        },
                    )
                }
                val primary = retrieve(query)
                val fallback = smokeFallbackRetrievalQuery(query)
                if (primary.enrichmentComplete && primary.rows.isEmpty() &&
                    primary.identityRows.isEmpty() && fallback != null
                ) {
                    retrieve(fallback)
                } else {
                    primary
                }
            } ?: return@withContext report
            val rows = searchResult.rows
            report = report.copy(searchEnrichmentComplete = searchResult.enrichmentComplete)
            finish(
                "search",
                when {
                    !searchResult.enrichmentComplete -> SmokeOutcome.PARTIAL
                    rows.isEmpty() -> SmokeOutcome.EMPTY
                    else -> SmokeOutcome.PASSED
                },
                searchStart,
                mapOf(
                    "projected_rows" to rows.size,
                    "verified_identity_rows" to searchResult.identityRows.size,
                ),
                when {
                    !searchResult.enrichmentComplete ->
                        "Target enrichment budget exhausted; retained partial projection"
                    rows.isEmpty() -> "No exact projected results; inspect provider outcomes"
                    else -> null
                },
            )
            val identityStart = TimeSource.Monotonic.markNow()
            val selection = selectMangaAllSmokeCandidates(query, searchResult.identityRows)
            val exact = selection.exact
            val eligible = selection.eligible
            report = report.copy(
                bibliographyCandidates = exact.take(100).map { candidate ->
                    smokeBibliographyCandidate(
                        query = query,
                        item = candidate,
                        selection = selection,
                        catalogItemRef = recorder.catalogItemReference(candidate.provider, candidate.providerId),
                    )
                },
            )
            checkpoint()
            var selected = eligible.singleOrNull()?.takeUnless(CatalogItem::hasIdentityConflict)
            var corroborated = false
            var verifiedDetailMerge = false
            var explicitPrincipalEdition = false
            var independentNativeAlias = false
            if (selected == null) {
                if (eligible.size > 1 || eligible.any(CatalogItem::hasIdentityConflict)) {
                    val detailStart = TimeSource.Monotonic.markNow()
                    val validDetailCandidates = eligible
                        .filter { it.providerId.isNotBlank() && it.providerId.length <= 128 }
                        .sortedWith(
                            compareByDescending<CatalogItem> { candidate ->
                                rows.any { it.provider == candidate.provider && it.providerId == candidate.providerId }
                            }.thenBy { it.provider }.thenBy { it.providerId },
                        )
                    val detailCandidates = validDetailCandidates.take(MAX_BIBLIOGRAPHY_DETAIL_CANDIDATES)
                    val detailSkipped = eligible.size - detailCandidates.size
                    val nativeDetails = linkedMapOf<Pair<String, String>, CatalogItem>().apply {
                        putAll(searchResult.duplicateEvidence.details)
                    }
                    val detailEvidence = attempt("bibliography_details", BIBLIOGRAPHY_DETAIL_STAGE_LIMIT_MS) {
                        loadAmbiguousBibliographyDetails(detailCandidates, nativeDetails) { source, evidence ->
                            report = report.copy(
                                bibliographyCandidates = report.bibliographyCandidates.map { candidate ->
                                    if (candidate.provider == source.provider &&
                                        candidate.providerItemId == source.providerId
                                    ) {
                                        candidate.copy(detailEvidence = evidence)
                                    } else {
                                        candidate
                                    }
                                },
                            )
                            checkpoint()
                        }
                    }
                    if (detailEvidence != null) {
                        val values = detailEvidence.values
                        val verified = values.count { it.outcome == "VERIFIED" }
                        val mismatched = values.count { it.outcome == "IDENTITY_MISMATCH" }
                        val timedOut = values.count { it.outcome == "TIMEOUT" }
                        val failed = values.count { it.outcome == "FAILED" }
                        val noProvider = values.count { it.outcome == "NO_METADATA_PROVIDER" }
                        val conflicting = values.count { it.identityConflict == true }
                        val stageOutcome = smokeBibliographyDetailStageOutcome(values, detailSkipped)
                        finish(
                            "bibliography_details",
                            stageOutcome,
                            detailStart,
                            mapOf(
                                "eligible_candidates" to eligible.size,
                                "requested" to values.size,
                                "preloaded_from_search" to detailCandidates.count {
                                    (it.provider to it.providerId) in searchResult.duplicateEvidence.details
                                },
                                "network_requested" to values.size - detailCandidates.count {
                                    (it.provider to it.providerId) in searchResult.duplicateEvidence.details
                                },
                                "verified" to verified,
                                "identity_mismatches" to mismatched,
                                "conflicting_detail_rows" to conflicting,
                                "timed_out" to timedOut,
                                "failed" to failed,
                                "missing_metadata_provider" to noProvider,
                                "skipped" to detailSkipped,
                            ),
                            if (stageOutcome == SmokeOutcome.PASSED) {
                                null
                            } else {
                                "Candidate details were incomplete, contradictory or failed exact identity verification"
                            },
                        )
                        if (stageOutcome == SmokeOutcome.PASSED && eligible.size > 1) {
                            val recovered = recoverVerifiedCatalogIdentity(eligible, nativeDetails)
                            if (recovered != null) {
                                selected = searchIntegrations.refreshProjectedRatings(listOf(recovered)).single()
                                verifiedDetailMerge = true
                                corroborated = true
                            }
                        }
                        if (stageOutcome == SmokeOutcome.PASSED && eligible.size > 1 && selected == null) {
                            val consolidated = searchIntegrations.consolidateEnrichedResults(
                                detailCandidates,
                                nativeDetails,
                            )
                            val merged = selectFullyVerifiedSmokeDetailIdentity(eligible, consolidated)
                            if (merged != null) {
                                selected = merged
                                verifiedDetailMerge = true
                                corroborated = true
                            } else {
                                selected = selectSmokePrincipalEdition(query, eligible, consolidated)
                                explicitPrincipalEdition = selected != null
                            }
                            if (selected == null) {
                                val creatorAliases = searchIntegrations.fetchVerifiedCreatorAliases(
                                    detailCandidates,
                                    nativeDetails,
                                    existing = searchResult.duplicateEvidence.creatorAliases,
                                ) + searchResult.duplicateEvidence.creatorAliases
                                val recovered = recoverVerifiedCatalogIdentity(eligible, nativeDetails, creatorAliases)
                                val consolidatedWithAliases = searchIntegrations.consolidateEnrichedResults(
                                    detailCandidates,
                                    nativeDetails,
                                    creatorAliases,
                                )
                                val mergedWithAliases = recovered
                                    ?: selectFullyVerifiedSmokeDetailIdentity(eligible, consolidatedWithAliases)
                                if (mergedWithAliases != null) {
                                    selected = searchIntegrations.refreshProjectedRatings(
                                        listOf(mergedWithAliases),
                                    ).single()
                                    verifiedDetailMerge = true
                                    corroborated = true
                                } else {
                                    selected = selectSmokePrincipalEdition(query, eligible, consolidatedWithAliases)
                                    explicitPrincipalEdition = selected != null
                                }
                                if (selected == null) {
                                    val projection = searchIntegrations.projectSearchResultsWithGroups(
                                        detailCandidates,
                                        SearchDuplicateEvidence(
                                            details = nativeDetails,
                                            creatorAliases = creatorAliases,
                                        ),
                                    )
                                    val native = selectCorroboratedSmokeCandidate(eligible, projection)
                                    if (native != null) {
                                        // No visual-peer IDs or metadata may enter materialization.
                                        selected = searchIntegrations.enrichSearchNativeBibliography(
                                            native,
                                            nativeDetails,
                                        )
                                        corroborated = true
                                    }
                                }
                            }
                        }
                        if (stageOutcome == SmokeOutcome.PASSED && selected == null) {
                            selected = selectVerifiedManhuaAliasForSmoke(query, eligible, nativeDetails)
                            independentNativeAlias = selected != null
                        }
                    }
                }
            }
            val item = selected?.let {
                searchIntegrations.enrichSearchNativeBibliography(it, searchResult.duplicateEvidence.details)
            }
            if (item == null) {
                val outcome = when {
                    exact.isEmpty() || eligible.isEmpty() -> SmokeOutcome.EMPTY
                    else -> SmokeOutcome.AMBIGUOUS
                }
                val reason = when {
                    exact.isEmpty() -> "No exact catalog title or title-map entry"
                    eligible.isEmpty() -> "Exact candidates exist, but none use a supported MangaALL reader format"
                    eligible.size > 1 -> "Multiple MangaALL-readable exact identities; no automatic selection"
                    else -> "Only reader-eligible candidate has conflicting published identity evidence"
                }
                finish(
                    "bibliography",
                    outcome,
                    identityStart,
                    mapOf(
                        "exact_rows" to exact.size,
                        "reader_eligible_rows" to eligible.size,
                        "primary_format_rows" to selection.primary.size,
                        "fallback_format_rows" to selection.fallback.size,
                        "direct_title_rows" to selection.directTitleMatches.size,
                        "title_map_alias_rows" to selection.aliasMatches.size,
                        "suppressed_alias_rows" to selection.aliasMatches.count { it !in eligible },
                        "format_excluded_rows" to exact.size - selection.primary.size - selection.fallback.size,
                        "identity_conflict_rows" to eligible.count(CatalogItem::hasIdentityConflict),
                        "reported_candidates" to report.bibliographyCandidates.size,
                    ),
                    reason,
                )
                return@withContext report
            }
            val presentation = rows.singleOrNull { it.provider == item.provider && it.providerId == item.providerId }
            val title = attempt("bibliography", LOCAL_LIMIT_MS) {
                materializeTitle.execute(item, searchResult.duplicateEvidence)
            }
                ?: return@withContext report
            report = report.copy(
                canonicalTitleRef = recorder.canonicalTitleReference(title.id),
                canonicalIdentityState = title.identityState.name,
                catalogItemRef = recorder.catalogItemReference(item.provider, item.providerId),
                searchPresentationRowPresent = presentation != null,
                searchDisplayTitle = presentation?.preferredDisplayTitle(),
                searchAggregate = presentation?.tsuzukiRating?.let {
                    SmokeRating("tsuzuki", it.value, it.maxValue, null)
                },
                searchRatings = presentation?.let {
                    it.scores.ifEmpty { listOfNotNull(it.score) }
                }.orEmpty().mapNotNull { score ->
                    if (score.value.isFinite() && score.maxValue.isFinite() && score.maxValue > 0) {
                        SmokeRating(score.provider, score.value, score.maxValue, score.voteCount)
                    } else {
                        null
                    }
                },
            )
            finish(
                "bibliography",
                SmokeOutcome.PASSED,
                identityStart,
                mapOf(
                    "exact_rows" to exact.size,
                    "reader_eligible_rows" to eligible.size,
                    "corroborated_candidate_rows" to if (corroborated) eligible.size else 0,
                    "verified_detail_merge_rows" to if (verifiedDetailMerge) eligible.size else 0,
                    "explicit_principal_edition" to if (explicitPrincipalEdition) 1 else 0,
                    "independent_native_alias" to if (independentNativeAlias) 1 else 0,
                    "primary_format_rows" to selection.primary.size,
                    "fallback_format_rows" to selection.fallback.size,
                    "direct_title_rows" to selection.directTitleMatches.size,
                    "title_map_alias_rows" to selection.aliasMatches.size,
                    "suppressed_alias_rows" to selection.aliasMatches.count { it !in eligible },
                    "format_excluded_rows" to exact.size - selection.primary.size - selection.fallback.size,
                ),
                when {
                    independentNativeAlias ->
                        "Selected independently verified native-title record; sparse catalog ID not materialized"
                    explicitPrincipalEdition ->
                        "Selected the principal work after complete native reconciliation; explicit supplements remain separate"
                    verifiedDetailMerge ->
                        "Consolidated the corroborated group through explicit native detail mappings"
                    corroborated ->
                        "Selected a native record from one corroborated bibliography group; " +
                            "no inferred external identities were materialized"
                    exact.size > 1 ->
                        "Selected the unique reader-eligible identity by format/title evidence; " +
                            "suppressed alternatives remain in diagnostics"
                    else -> null
                },
            )

            val detailStart = TimeSource.Monotonic.markNow()
            val details = attempt("details", DETAILS_LIMIT_MS) {
                loadDetails(title.id) { chapterDiagnostics ->
                    withContext(Dispatchers.Default) {
                        report = report.copy(chapterDiagnostics = chapterDiagnostics)
                        checkpoint()
                    }
                }
            } ?: return@withContext report
            val loaded = details as? CanonicalTitleScreenState.Loaded
            if (loaded == null) {
                finish("details", SmokeOutcome.FAILED, detailStart, reason = "No loaded detail state")
                return@withContext report
            }
            report = report.copy(
                detailsDisplayTitle = loaded.title.displayTitle,
                detailsAggregate = loaded.tsuzukiRating?.let { SmokeRating("tsuzuki", it.value, it.maxValue, null) },
                detailsRatings = loaded.ratings.mapNotNull { score ->
                    if (score.value.isFinite() && score.maxValue.isFinite() && score.maxValue > 0) {
                        SmokeRating(score.providerId, score.value, score.maxValue, score.voteCount)
                    } else {
                        null
                    }
                },
            )
            finish(
                "details",
                when {
                    loaded.refreshError != null || loaded.isRefreshing -> SmokeOutcome.PARTIAL
                    loaded.metadataSources.isEmpty() -> SmokeOutcome.EMPTY
                    else -> SmokeOutcome.PASSED
                },
                detailStart,
                mapOf("metadata_sources" to loaded.metadataSources.size, "genres" to loaded.genres.size),
                loaded.refreshError?.javaClass?.simpleName,
            )
            val titleStart = TimeSource.Monotonic.markNow()
            fun hasCyrillic(value: String) = value.any {
                Character.UnicodeScript.of(it.code) == Character.UnicodeScript.CYRILLIC
            }
            val unexpectedScript = !hasCyrillic(query) &&
                (hasCyrillic(report.searchDisplayTitle.orEmpty()) || hasCyrillic(report.detailsDisplayTitle.orEmpty()))
            val sameTitle = !unexpectedScript && normalizeSmokeTitle(report.searchDisplayTitle.orEmpty()) ==
                normalizeSmokeTitle(report.detailsDisplayTitle.orEmpty())
            finish(
                "display_title",
                if (sameTitle) SmokeOutcome.PASSED else SmokeOutcome.PARTIAL,
                titleStart,
                reason = when {
                    presentation == null -> "Verified identity was not independently visible in Search"
                    unexpectedScript -> "Unexpected Cyrillic display title"
                    !sameTitle -> "Display title changed; inspect identity and aliases"
                    else -> null
                },
            )
            val ratingsStart = TimeSource.Monotonic.markNow()
            val sameRatings = report.searchRatings.sortedBy { it.source } ==
                report.detailsRatings.sortedBy { it.source } && report.searchAggregate == report.detailsAggregate
            finish(
                "ratings",
                when {
                    presentation == null || !searchResult.enrichmentComplete || !sameRatings ||
                        loaded.refreshError != null -> SmokeOutcome.PARTIAL
                    report.searchRatings.isEmpty() && report.detailsRatings.isEmpty() -> SmokeOutcome.EMPTY
                    else -> SmokeOutcome.PASSED
                },
                ratingsStart,
                mapOf("search" to report.searchRatings.size, "details" to report.detailsRatings.size),
                when {
                    presentation == null -> "Verified identity was not independently visible in Search"
                    !searchResult.enrichmentComplete -> "Search rating enrichment incomplete"
                    else -> null
                },
            )

            val chapterStart = TimeSource.Monotonic.markNow()
            val observed = loaded.chapters.filterNot { it.inferredFromCount }
            finish(
                "chapters",
                when {
                    observed.isEmpty() -> SmokeOutcome.EMPTY
                    loaded.refreshError != null -> SmokeOutcome.PARTIAL
                    else -> SmokeOutcome.PASSED
                },
                chapterStart,
                mapOf(
                    "observed" to observed.size,
                    "inferred" to loaded.chapters.count { it.inferredFromCount },
                ) + observed.groupingBy { it.confirmation.name.lowercase() }.eachCount(),
                "Observed canonical chapters are not proof of complete source inventories",
            )
            val inventory = report.chapterDiagnostics
            val inventoryOutcome = inventory?.inventoryOutcome ?: "UNKNOWN"
            val inventoryStageOutcome = when (inventoryOutcome) {
                "TECHNICALLY_COMPLETE" -> SmokeOutcome.PASSED
                "PARTIAL" -> SmokeOutcome.PARTIAL
                "CACHE_REUSED" -> SmokeOutcome.NOT_RUN
                "EMPTY" -> SmokeOutcome.EMPTY
                "FAILED" -> SmokeOutcome.FAILED
                "TIMEOUT" -> SmokeOutcome.TIMEOUT
                else -> SmokeOutcome.NOT_RUN
            }
            finish(
                "technical_inventory",
                inventoryStageOutcome,
                TimeSource.Monotonic.markNow(),
                mapOf(
                    "observed_chapters" to observed.size,
                    "technical_inventory_complete" to if (inventory?.technicalInventoryComplete == true) 1 else 0,
                    "editorial_completeness_confirmed" to if (inventory?.editorialCompletenessConfirmed == true) {
                        1
                    } else {
                        0
                    },
                    "diagnostic_events" to (inventory?.eventCount ?: 0),
                ),
                when (inventoryStageOutcome) {
                    SmokeOutcome.PASSED ->
                        "Tracked refresh completed under its collection policy; " +
                            "editorial completeness is not certified."
                    SmokeOutcome.PARTIAL -> "At least one tracked collection remained partial."
                    SmokeOutcome.EMPTY -> "The completed refresh supplied no new evidence; cached chapters may remain."
                    SmokeOutcome.FAILED -> "The chapter refresh reported a terminal failure."
                    SmokeOutcome.TIMEOUT -> "The chapter refresh exceeded its time budget."
                    else -> if (inventoryOutcome == "CACHE_REUSED") {
                        "Previously completed refresh reused; no new inventory acquisition was certified."
                    } else {
                        "No final chapter inventory outcome was captured; completeness remains unknown."
                    }
                },
            )
            // Do not require an existing canonical chapter to diagnose persistence and projection.
            // A failure in the diagnostic read must not change the production smoke stages.
            val workInventory = try {
                withTimeoutOrNull(READER_LIMIT_MS) {
                    resolveReading.auditMangaAllWorkInventory(
                        title.id,
                        observed.mapTo(hashSetOf()) { it.chapter.id },
                    )
                }?.let { audit ->
                    SmokeWorkInventory(
                        outcome = "CAPTURED",
                        facets = audit.facets.map { (facet, counts) ->
                            SmokeWorkInventoryFacet(
                                source = facet.source.name,
                                language = facet.language,
                                knownWorks = counts.knownWorks,
                                persistedRows = counts.persistedRows,
                                unmappedRows = counts.unmappedRows,
                                mappedMissingChapter = counts.mappedMissingChapter,
                                mappedNotPresented = counts.mappedNotPresented,
                                mappedPresented = counts.mappedPresented,
                                unmappedReasonCounts = counts.unmappedReasonCounts.entries
                                    .associate { (reason, count) -> reason.name to count },
                            )
                        },
                        unattributedProviderRows = audit.unattributedProviderRows,
                        persistedCanonicalChapters = audit.persistedCanonicalChapters,
                    )
                } ?: SmokeWorkInventory("TIMEOUT")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                SmokeWorkInventory("FAILED")
            }
            report = report.copy(workInventory = workInventory)
            checkpoint()
            if (observed.isEmpty()) {
                finish("reader", SmokeOutcome.NOT_RUN, TimeSource.Monotonic.markNow())
                return@withContext report
            }

            // Fixed representative samples: earliest, middle and latest presented real chapter.
            val samples = listOf(observed.first(), observed[observed.size / 2], observed.last())
                .distinctBy { it.chapter.id }
            val readerStart = TimeSource.Monotonic.markNow()
            var failedSamples = 0
            val pageCandidates = linkedMapOf<ReaderCandidateFacet, PageCandidate>()
            for (sample in samples) {
                val evaluation = attempt("reader_sample", READER_LIMIT_MS) {
                    resolveReading.optionsWithFunnel(sample.chapter.id)
                }
                if (evaluation == null) {
                    failedSamples++
                    continue
                }
                val eligibleOptions = evaluation.options.filter {
                    it.providerId.value == "app.tsuzuki.mangaall" &&
                        readerProviderSourceName(it.contentSourceId) != null
                }
                if (checkPageLists) {
                    eligibleOptions.forEach { option ->
                        val facet = ReaderCandidateFacet.from(option.bindingRef())
                        pageCandidates.putIfAbsent(
                            facet,
                            PageCandidate(option, sample.chapter.displayNumber, sample.chapter.volume),
                        )
                    }
                }
                val eligible = eligibleOptions.groupingBy { ReaderCandidateFacet.from(it.bindingRef()) }.eachCount()
                val facets = evaluation.funnel.reportingFacets().map { (facet, counts) ->
                    SmokeReaderFacet(
                        source = facet.source.name,
                        language = facet.language,
                        observed = facet in evaluation.funnel.facets,
                        knownWorks = counts.knownWorks,
                        eligibleWorks = counts.eligibleWorks,
                        mappedRows = counts.mappedRows,
                        observedRows = counts.observedRows,
                        matchingUnmapped = counts.matchingUnmapped,
                        matchingOtherChapter = counts.matchingOtherChapter,
                        preDedup = counts.preDedup,
                        options = counts.finalOptions,
                        labelEligible = eligible[facet] ?: 0,
                        rejections = counts.rejections.entries.groupBy { it.key.reason.name }
                            .mapValues { (_, reasons) -> reasons.sumOf { it.value } },
                        identityRejections = counts.rejections.entries
                            .filter { it.key.identityReason != null }
                            .groupBy { it.key.identityReason!!.name }
                            .mapValues { (_, reasons) -> reasons.sumOf { it.value } },
                        authorizationRejections = counts.rejections.entries
                            .filter { it.key.authorizationReason != null }
                            .groupBy { it.key.authorizationReason!!.name }
                            .mapValues { (_, reasons) -> reasons.sumOf { it.value } },
                    )
                }
                report = report.copy(
                    readerSamples = report.readerSamples + SmokeReaderSample(
                        sample.chapter.displayNumber,
                        sample.chapter.volume,
                        facets,
                        evaluation.funnel.unattributedMapped,
                    ),
                )
                checkpoint()
            }
            val readableSamples = report.readerSamples.count { sample -> sample.facets.any { it.labelEligible > 0 } }
            finish(
                "reader",
                when {
                    failedSamples > 0 -> SmokeOutcome.PARTIAL
                    readableSamples == 0 -> SmokeOutcome.EMPTY
                    readableSamples < samples.size -> SmokeOutcome.PARTIAL
                    else -> SmokeOutcome.PASSED
                },
                readerStart,
                mapOf("sampled" to report.readerSamples.size, "with_options" to readableSamples),
                "Resolver eligibility only; page lists assessed separately",
            )
            if (checkPageLists) {
                val pageStart = TimeSource.Monotonic.markNow()
                val selected = selectSmokePageFacets(pageCandidates.keys.toList(), MAX_PAGE_PROBES)
                report = report.copy(
                    availablePageProbeFacets = pageCandidates.size,
                    plannedPageProbes = selected.size,
                    pageLanguageCoverage = smokePageLanguageCoverage(
                        pageCandidates.keys.toList(),
                        selected,
                        emptyList(),
                    ),
                )
                checkpoint()
                for (facet in selected) {
                    val candidate = pageCandidates.getValue(facet)
                    val pending = SmokePageProbe(
                        chapterNumber = candidate.chapterNumber,
                        chapterVolume = candidate.chapterVolume,
                        source = facet.source.name,
                        language = facet.language,
                        operationId = UUID.randomUUID().toString(),
                        outcome = SmokeOutcome.PARTIAL,
                        elapsedMillis = 0,
                        reason = "Started; no terminal result recorded",
                        terminal = false,
                    )
                    val startedProbes = report.pageProbes + pending
                    report = report.copy(
                        pageProbes = startedProbes,
                        pageLanguageCoverage = smokePageLanguageCoverage(
                            pageCandidates.keys.toList(),
                            selected,
                            startedProbes,
                        ),
                    )
                    checkpoint()
                    val result = probePageList(candidate, pending, report.canonicalTitleRef)
                    val completedProbes = report.pageProbes.dropLast(1) + result
                    report = report.copy(
                        pageProbes = completedProbes,
                        pageLanguageCoverage = smokePageLanguageCoverage(
                            pageCandidates.keys.toList(),
                            selected,
                            completedProbes,
                        ),
                    )
                    checkpoint()
                }
                val successful = report.pageProbes.count { it.outcome == SmokeOutcome.PASSED }
                val pageCoverage = smokePageLanguageCoverage(
                    availableFacets = pageCandidates.keys.toList(),
                    probedFacets = selected,
                    pageProbes = report.pageProbes,
                )
                report = report.copy(pageLanguageCoverage = pageCoverage)
                checkpoint()
                finish(
                    "page_lists",
                    when {
                        selected.isEmpty() -> SmokeOutcome.EMPTY
                        successful == selected.size -> SmokeOutcome.PASSED
                        successful > 0 -> SmokeOutcome.PARTIAL
                        else -> SmokeOutcome.FAILED
                    },
                    pageStart,
                    mapOf(
                        "available_facets" to pageCandidates.size,
                        "sampled_facets" to selected.size,
                        "nonempty_page_lists" to successful,
                        "requested_languages" to pageCoverage.requested.size,
                        "available_languages" to pageCoverage.available.size,
                        "probed_languages" to pageCoverage.probed.size,
                        "missing_languages" to pageCoverage.missing.size,
                        "planned_languages" to pageCoverage.planned.orEmpty().size,
                        "attempted_languages" to pageCoverage.attempted.orEmpty().size,
                        "successful_languages" to pageCoverage.successful.orEmpty().size,
                        "terminal_without_success_languages" to pageCoverage.terminalWithoutSuccess.orEmpty().size,
                        "available_unattempted_languages" to pageCoverage.availableUnattempted.orEmpty().size,
                    ),
                    "Bounded authorized page-list sample only; no image download or render",
                )
            }
            report
        }

    private data class PageCandidate(
        val option: ProviderChapterReadingOption,
        val chapterNumber: String,
        val chapterVolume: Int?,
    )

    private suspend fun probePageList(
        candidate: PageCandidate,
        pending: SmokePageProbe,
        titleRef: String?,
    ): SmokePageProbe {
        val started = TimeSource.Monotonic.markNow()
        fun result(outcome: SmokeOutcome, count: Int? = null, reason: String? = null) = pending.copy(
            outcome = outcome,
            elapsedMillis = started.elapsedNow().inWholeMilliseconds,
            pageCount = count,
            reason = reason,
            terminal = true,
        )
        return try {
            val scope = ProviderReadingDiagnosticScope(pending.operationId, titleRef, pending.language)
            when (
                val delivery = withTimeoutOrNull(PAGE_LIST_LIMIT_MS) {
                    withContext(scope) { resolveReading.delivery(candidate.option) }
                }
            ) {
                null -> result(SmokeOutcome.TIMEOUT)
                is ProviderCallResult.Failure -> result(
                    SmokeOutcome.FAILED,
                    reason = delivery.error.code.name,
                )
                is ProviderCallResult.Success -> when (val value = delivery.value) {
                    is ProviderReadingDelivery.PageList -> result(
                        if (value.pages.isEmpty()) SmokeOutcome.EMPTY else SmokeOutcome.PASSED,
                        count = value.pages.size,
                    )
                    is ProviderReadingDelivery.ManagedFile -> result(
                        SmokeOutcome.PARTIAL,
                        reason = "Managed file not opened",
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            result(SmokeOutcome.FAILED, reason = error.javaClass.simpleName)
        }
    }

    private data class SmokeSearchResult(
        val rows: List<CatalogItem>,
        val enrichmentComplete: Boolean,
        val identityRows: List<CatalogItem> = emptyList(),
        val duplicateEvidence: SearchDuplicateEvidence = SearchDuplicateEvidence(),
    )

    private suspend fun loadAmbiguousBibliographyDetails(
        candidates: List<CatalogItem>,
        nativeDetails: MutableMap<Pair<String, String>, CatalogItem>,
        onEvidence: suspend (CatalogItem, SmokeBibliographyDetailEvidence) -> Unit,
    ): Map<Pair<String, String>, SmokeBibliographyDetailEvidence> {
        val providers = registry.metadataProviders()
        val evidenceByIdentity = linkedMapOf<Pair<String, String>, SmokeBibliographyDetailEvidence>()
        // Give slow independent metadata owners a bounded opportunity without
        // consuming the whole stage serially. Publish checkpoints in input order.
        for (batch in candidates.chunked(MAX_CONCURRENT_BIBLIOGRAPHY_DETAILS)) {
            val loaded = coroutineScope {
                batch.map { candidate ->
                    async {
                        val key = candidate.provider to candidate.providerId
                        nativeDetails[key]?.let { cached ->
                            return@async cached to smokeBibliographyDetailEvidence(candidate, cached)
                        }
                        val provider = providers.singleOrNull { it.integrationId.value == candidate.provider }
                        if (provider == null) {
                            return@async null to SmokeBibliographyDetailEvidence(outcome = "NO_METADATA_PROVIDER")
                        }
                        val result = try {
                            withTimeoutOrNull(BIBLIOGRAPHY_DETAIL_ITEM_LIMIT_MS) {
                                provider.getDetails(candidate.providerId)
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            return@async null to SmokeBibliographyDetailEvidence(outcome = "FAILED")
                        }
                        if (result == null) {
                            return@async null to SmokeBibliographyDetailEvidence(outcome = "TIMEOUT")
                        }
                        val failure = result.exceptionOrNull()
                        if (failure is CancellationException) throw failure
                        val detail = result.getOrNull()
                            ?: return@async null to SmokeBibliographyDetailEvidence(outcome = "FAILED")
                        detail to smokeBibliographyDetailEvidence(candidate, detail)
                    }
                }.awaitAll()
            }
            batch.zip(loaded).forEach { (candidate, result) ->
                val (detail, evidence) = result
                val key = candidate.provider to candidate.providerId
                detail?.let { nativeDetails[key] = it }
                evidenceByIdentity[key] = evidence
                onEvidence(candidate, evidence)
            }
        }
        return evidenceByIdentity
    }

    private suspend fun search(
        query: String,
        expectedTitle: String,
        onTrace: suspend (String) -> Unit,
        onBaseReady: suspend () -> Unit,
    ): SmokeSearchResult {
        registry.awaitReady()
        val trace = DiagnosticTrace.start(
            recorder,
            DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        onTrace(trace.workflowId)
        trace.recordCatalogProviderSet(
            registry.searchProviders().map { it.integrationId.value },
            DiagnosticStage.SEARCH,
        )
        trace.recordCatalogProviderSet(
            registry.ratingsProviders().map { it.integrationId.value },
            DiagnosticStage.LOOKUP,
        )
        if (registry.searchProviders().isEmpty()) {
            trace.event(
                DiagnosticSubsystem.CATALOG,
                DiagnosticEventName.WORKFLOW_COMPLETED,
                DiagnosticStage.COMPLETE,
                DiagnosticOutcome.EMPTY,
            )
            return SmokeSearchResult(emptyList(), true)
        }
        var latest = emptyList<CatalogItem>()
        var identities = emptyList<CatalogItem>()
        var duplicateEvidence = SearchDuplicateEvidence()
        try {
            val complete = executeCatalogSearchPresentation(
                searchIntegrations,
                recorder,
                trace,
                query,
                targetFilter = smokeTargetFilter(expectedTitle),
                enrichmentBudgetMillis = SEARCH_ENRICHMENT_LIMIT_MS,
                onBaseReady = onBaseReady,
                onIdentityRows = { identities = it },
                onDuplicateEvidence = { duplicateEvidence = it },
            ) { latest = it }
            return SmokeSearchResult(
                rows = searchIntegrations.projectDetailRatings(latest),
                enrichmentComplete = complete,
                identityRows = identities,
                duplicateEvidence = duplicateEvidence,
            )
        } catch (error: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
            throw error
        }
    }

    private suspend fun loadDetails(
        titleId: String,
        onChapterDiagnostics: suspend (SmokeChapterDiagnostics) -> Unit,
    ): CanonicalTitleScreenState =
        withContext(Dispatchers.Main.immediate) {
            val store = ViewModelStore()
            var model: CanonicalTitleScreenModel? = null
            var diagnosticsStartOutcome = ChapterDiagnosticsStartOutcome.UNAVAILABLE
            try {
                val createdModel = ViewModelProvider.create(store, viewModelFactory)[CanonicalTitleScreenModel::class]
                model = createdModel
                diagnosticsStartOutcome = createdModel.tryStartChapterDiagnostics(titleId)
                val job = createdModel.start(titleId)
                job.join()
                check(!job.isCancelled) { "Detail refresh cancelled" }
                createdModel.state.value
            } finally {
                val activeModel = model
                val capture = when (diagnosticsStartOutcome) {
                    ChapterDiagnosticsStartOutcome.STARTED -> {
                        activeModel?.stopChapterDiagnostics()
                        val rawReport = activeModel?.chapterDiagnosticReport()?.takeIf(String::isNotBlank)
                        val inventoryOutcome = smokeChapterInventoryOutcome(rawReport)
                        SmokeChapterDiagnostics(
                            outcome = if (rawReport == null) "EMPTY" else "CAPTURED",
                            report = rawReport,
                            byteCount = rawReport?.toByteArray(Charsets.UTF_8)?.size ?: 0,
                            eventCount = rawReport?.lineSequence()?.count {
                                "|correlationId=" in it && "|event=" in it
                            } ?: 0,
                            inventoryOutcome = inventoryOutcome,
                            technicalInventoryComplete = inventoryOutcome == "TECHNICALLY_COMPLETE",
                            editorialCompletenessConfirmed = false,
                        )
                    }
                    ChapterDiagnosticsStartOutcome.ALREADY_RECORDING ->
                        SmokeChapterDiagnostics(outcome = "SKIPPED_ACTIVE_SESSION")
                    ChapterDiagnosticsStartOutcome.UNAVAILABLE ->
                        SmokeChapterDiagnostics(outcome = "UNAVAILABLE")
                }
                try {
                    withContext(NonCancellable) {
                        try {
                            onChapterDiagnostics(capture)
                        } finally {
                            if (diagnosticsStartOutcome == ChapterDiagnosticsStartOutcome.STARTED) {
                                activeModel?.clearChapterDiagnostics()
                            }
                        }
                    }
                } finally {
                    store.clear()
                }
            }
        }

    private companion object {
        const val MAX_BIBLIOGRAPHY_DETAIL_CANDIDATES = 8
        const val MAX_CONCURRENT_BIBLIOGRAPHY_DETAILS = 3
        const val BIBLIOGRAPHY_DETAIL_ITEM_LIMIT_MS = 4_000L
        const val BIBLIOGRAPHY_DETAIL_STAGE_LIMIT_MS = 18_000L
        const val SEARCH_LIMIT_MS = 120_000L
        const val SEARCH_ENRICHMENT_LIMIT_MS = 25_000L
        const val DETAILS_LIMIT_MS = 150_000L
        const val LOCAL_LIMIT_MS = 15_000L
        const val READER_LIMIT_MS = 15_000L
        const val PAGE_LIST_LIMIT_MS = 10_000L
        const val MAX_PAGE_PROBES = 4
    }
}

private val SMOKE_PAGE_LANGUAGE_PRIORITY = listOf("pt-br", "en", "es", "pt")

internal fun normalizeSmokePageLanguage(language: String?): String? = language
    ?.trim()
    ?.lowercase()
    ?.let { if (it == "pt-pt") "pt" else it }

/** Cover the four requested languages first, preferring a different source when one is available. */
internal fun selectSmokePageFacets(facets: List<ReaderCandidateFacet>, limit: Int): List<ReaderCandidateFacet> {
    require(limit >= 0)
    if (limit == 0) return emptyList()
    val distinct = facets.distinct()
    val selected = mutableListOf<ReaderCandidateFacet>()
    val usedSources = mutableSetOf<DiagnosticMangaAllNetworkSource>()

    for ((index, language) in SMOKE_PAGE_LANGUAGE_PRIORITY.withIndex()) {
        if (selected.size >= limit) break
        val candidates = distinct.filter { normalizeSmokePageLanguage(it.language) == language }
        val remainingLanguages = SMOKE_PAGE_LANGUAGE_PRIORITY.drop(index + 1).toSet()
        val candidate = candidates
            .filter { it.source !in usedSources }
            .minByOrNull { facet ->
                distinct.count {
                    it.source == facet.source &&
                        normalizeSmokePageLanguage(it.language) in remainingLanguages
                }
            } ?: candidates.firstOrNull()
        if (candidate != null && candidate !in selected) {
            selected += candidate
            usedSources += candidate.source
        }
    }

    // After language coverage, preserve source-family diversity before adding more facets.
    for (facet in distinct) {
        if (selected.size >= limit) break
        if (facet.source !in usedSources && facet !in selected) {
            selected += facet
            usedSources += facet.source
        }
    }
    for (facet in distinct) {
        if (selected.size >= limit) break
        if (facet !in selected) selected += facet
    }
    return selected
}

internal fun smokePageLanguageCoverage(
    availableFacets: List<ReaderCandidateFacet>,
    probedFacets: List<ReaderCandidateFacet>,
    pageProbes: List<SmokePageProbe>? = null,
): SmokePageLanguageCoverage {
    val availableSet = availableFacets.mapNotNull { normalizeSmokePageLanguage(it.language) }.toSet()
    val probedSet = probedFacets.mapNotNull { normalizeSmokePageLanguage(it.language) }.toSet()
    val requested = SMOKE_PAGE_LANGUAGE_PRIORITY
    val available = requested.filter { it in availableSet }
    val planned = requested.filter { it in probedSet }
    val attemptedSet = pageProbes?.mapNotNull { normalizeSmokePageLanguage(it.language) }?.toSet()
    val terminalSet = pageProbes?.filter { it.terminal == true }
        ?.mapNotNull { normalizeSmokePageLanguage(it.language) }?.toSet()
    val successfulSet = pageProbes?.filter {
        it.terminal == true && it.outcome == SmokeOutcome.PASSED && (it.pageCount ?: 0) > 0
    }?.mapNotNull { normalizeSmokePageLanguage(it.language) }?.toSet()
    return SmokePageLanguageCoverage(
        requested = requested,
        available = available,
        probed = terminalSet?.let { completed -> requested.filter { it in completed } } ?: planned,
        missing = requested.filterNot { it in availableSet },
        planned = pageProbes?.let { planned },
        attempted = attemptedSet?.let { attempted -> requested.filter { it in attempted } },
        successful = successfulSet?.let { successful -> requested.filter { it in successful } },
        terminalWithoutSuccess = terminalSet?.let { completed ->
            requested.filter { it in completed && it !in successfulSet.orEmpty() }
        },
        availableUnattempted = attemptedSet?.let { attempted -> available.filterNot { it in attempted } },
    )
}
