package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditRecord
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.verifiedCatalogCreatorAliasGroups
import java.text.Normalizer
import java.util.Locale

@Serializable
enum class CatalogCaptureState {
    COMPLETE,
    PARTIAL,
    UNAVAILABLE,
    NOT_REGISTERED,
}

@Serializable
data class CatalogCaptureReport(
    val provider: String,
    val query: String,
    val state: CatalogCaptureState,
    val pages: Int,
    val observed: Set<EvidenceRef>,
    val detailCandidates: Set<EvidenceRef>,
    val verifiedDetails: Set<EvidenceRef>,
) {
    init {
        require(provider.matches(Regex("[a-z][a-z0-9.-]{0,127}")))
        require(query.isNotBlank() && query.length <= 256 && query.none(Char::isISOControl))
        require(pages in 0..6 && observed.size <= 120)
        require(observed.all { it.provider == provider && it.entity == EvidenceEntity.WORK })
        require(observed.containsAll(detailCandidates) && detailCandidates.containsAll(verifiedDetails))
        if (state == CatalogCaptureState.COMPLETE) require(detailCandidates == verifiedDetails)
    }
}

/**
 * Reports preserve search completeness separately from work detail completeness.
 * A complete detail from a partial search does not exclude a rival.
 */
@Serializable
data class CatalogEvidenceCapture(
    val replay: EvidenceReplay,
    val reports: List<CatalogCaptureReport>,
) {
    init {
        require(reports.size <= 30)
        require(reports.distinctBy { it.provider to it.query }.size == reports.size)
        require(
            reports.flatMap { it.verifiedDetails }.all { ref ->
                replay.works.any { it.ref == ref && it.state == ObservationState.COMPLETE }
            },
        )
    }

    /**
     * Diagnostic projection of the existing normalized detail capture.
     * Legacy CatalogItem author/artist fields do not attest original-work scope
     * or completeness, so retain the observed roles without inventing either.
     * Search-only, partial and unverified detail records cannot contribute.
     * This derived view deliberately leaves the historical replay JSON unchanged.
     */
    fun editorialCreditPresentations(): List<EditorialCreditPresentation> {
        val verified = reports.flatMap { it.verifiedDetails }.toSet()
        return replay.works.filter { it.state == ObservationState.COMPLETE && it.ref in verified }
            .sortedWith(compareBy({ it.ref.provider }, { it.ref.id }))
            .map { work ->
                EditorialCreditPresentation(
                    record = work.ref,
                    observedAt = work.observedAt,
                    scope = EditorialCreditScope.UNKNOWN,
                    coverage = EditorialCreditCoverage.UNKNOWN,
                    claims = work.credits.map { credit ->
                        EditorialCreditClaim(
                            role = when (credit.role) {
                                CreditRole.AUTHOR -> EditorialCreditRole.AUTHOR
                                CreditRole.ARTIST -> EditorialCreditRole.ARTIST
                            },
                            name = credit.name,
                            person = credit.person,
                        )
                    }.distinct(),
                )
            }
    }

    /** No production identity write, source binding, chapter or Reader permission. */
    fun resolve(anchor: EvidenceRef): WorkResolution {
        val result = ResolveWorkEvidence().execute(replay, anchor)
        val complete = reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val incomplete = replay.works.map { it.ref.provider }.toSet() - complete
        if (anchor.provider in incomplete) {
            return result.copy(
                corroborated = emptySet(),
                decisions = result.decisions.map { decision ->
                    if (decision.candidate in result.corroborated) {
                        decision.copy(relation = WorkRelation.INCOMPLETE, reason = WorkReason.INCOMPLETE_OBSERVATION)
                    } else {
                        decision
                    }
                },
            )
        }
        return result.copy(
            corroborated = result.corroborated.filterNot { it.provider in incomplete }.toSet(),
            decisions = result.decisions.map { decision ->
                if (decision.candidate in result.corroborated && decision.candidate.provider in incomplete) {
                    decision.copy(relation = WorkRelation.INCOMPLETE, reason = WorkReason.INCOMPLETE_OBSERVATION)
                } else {
                    decision
                }
            },
        )
    }
}

/**
 * Research capture from the actual integration interfaces. Discovery is
 * read-only and bounded independently per provider. Exact title/native hints
 * prioritize details; other search IDs remain observed, never inferred absent.
 */
class CaptureCanonicalCatalogEvidence(
    private val registry: IntegrationRegistry,
    private val clock: () -> Long,
) {
    suspend fun execute(
        queries: List<String>,
        requiredProviders: Set<String>,
        format: CatalogItemFormat? = null,
    ): CatalogEvidenceCapture = executeInternal(queries, requiredProviders, format, false).capture

    /** Explicit diagnostic opt-in; the legacy capture serialization remains untouched. */
    suspend fun executeWithEditorialCredits(
        queries: List<String>,
        requiredProviders: Set<String>,
        format: CatalogItemFormat? = null,
    ): CatalogEditorialCapture = executeInternal(queries, requiredProviders, format, true)

    private suspend fun executeInternal(
        queries: List<String>,
        requiredProviders: Set<String>,
        format: CatalogItemFormat?,
        includeEditorialCredits: Boolean,
    ): CatalogEditorialCapture = coroutineScope {
        require(queries.size in 1..3 && queries.distinct().size == queries.size)
        require(queries.all { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) })
        require(requiredProviders.size in 1..10)
        require(requiredProviders.all { it.matches(Regex("[a-z][a-z0-9.-]{0,127}")) })
        require(requiredProviders.none { it.startsWith("app.tsuzuki.mangaall") })
        registry.awaitReady()
        val observedAt = clock()
        require(observedAt >= 0)
        val providers = registry.searchProviders().groupBy { it.integrationId.value }
        val metadata = registry.metadataProviders().groupBy { it.integrationId.value }
        val gate = Semaphore(3)
        val captures = requiredProviders.sorted().map { provider ->
            async {
                gate.withPermit {
                    captureProvider(
                        provider,
                        providers[provider]?.singleOrNull(),
                        metadata[provider]?.singleOrNull(),
                        queries,
                        format,
                        observedAt,
                        includeEditorialCredits,
                    )
                }
            }
        }.awaitAll()
        val works = captures.flatMap { it.works }
        val people = captures.flatMap { it.people }.groupBy { it.ref }.map { (ref, rows) ->
            val sets = rows.map { it.names }
            if (sets.reduce { a, b -> a intersect b }.isNotEmpty()) {
                PersonEvidence(ref, ObservationState.COMPLETE, observedAt, sets.flatten().toSet().take(32).toSet())
            } else {
                PersonEvidence(ref, ObservationState.PARTIAL, observedAt)
            }
        }
        // Overflow cannot silently omit people needed for composite proof.
        require(people.size <= 256)
        val capture = CatalogEvidenceCapture(
            EvidenceReplay(works = works, people = people),
            captures.flatMap { it.reports },
        )
        val rich = captures.flatMap { it.editorialCredits }.associateBy { it.record }
        val presentations = if (includeEditorialCredits) {
            capture.editorialCreditPresentations().map { rich[it.record] ?: it }
        } else {
            emptyList()
        }
        CatalogEditorialCapture(capture, presentations)
    }

    private data class ProviderCapture(
        val works: List<WorkEvidence>,
        val people: List<PersonEvidence>,
        val reports: List<CatalogCaptureReport>,
        val editorialCredits: List<EditorialCreditPresentation> = emptyList(),
    )

    private data class SearchCapture(
        val query: String,
        val state: CatalogCaptureState,
        val pages: Int = 0,
        val rows: List<CatalogItem> = emptyList(),
    )

    private suspend fun captureProvider(
        provider: String,
        search: SearchProvider?,
        metadata: MetadataProvider?,
        queries: List<String>,
        format: CatalogItemFormat?,
        observedAt: Long,
        includeEditorialCredits: Boolean,
    ): ProviderCapture {
        fun ref(id: String) = EvidenceRef(provider, EvidenceEntity.WORK, id)
        if (search == null || metadata == null) {
            return ProviderCapture(
                emptyList(),
                emptyList(),
                queries.map {
                    CatalogCaptureReport(
                        provider,
                        it,
                        CatalogCaptureState.NOT_REGISTERED,
                        0,
                        emptySet(),
                        emptySet(),
                        emptySet(),
                    )
                },
            )
        }
        val searches = queries.map { query -> search(search, query, format) }
        val hints = queries.map(::titleKey).filter { it.isNotBlank() }.toSet()
        fun relevant(item: CatalogItem): Boolean =
            (listOf(item.title) + item.titles.values).any { titleKey(it) in hints }
        val allCandidates = searches.flatMap { it.rows }.filter(::relevant)
            .map { it.providerId }.distinct().sorted()
        val works = mutableListOf<WorkEvidence>()
        val people = mutableListOf<PersonEvidence>()
        val editorial = mutableListOf<EditorialCreditPresentation>()
        for (id in allCandidates.take(12)) {
            val detail = request { metadata.getDetails(id) }
                ?.takeIf { it.provider == provider && it.providerId == id }
            if (detail == null || !relevant(detail)) {
                works += WorkEvidence(ref(id), ObservationState.PARTIAL, observedAt)
                continue
            }
            val evidence = normalizeDetail(detail, metadata, observedAt)
            works += evidence.first
            people += evidence.second
            if (includeEditorialCredits && evidence.first.state == ObservationState.COMPLETE) {
                detail.publishedCreditRecord?.let { published ->
                    presentPublishedCredits(evidence.first, published)?.let { editorial += it }
                }
            }
        }
        val verified = works.filter { it.state == ObservationState.COMPLETE }.map { it.ref }.toSet()
        val reports = searches.map { result ->
            val observed = result.rows.map { ref(it.providerId) }.toSet()
            val candidates = result.rows.filter(::relevant).map { ref(it.providerId) }.toSet()
            val confirmed = candidates intersect verified
            val state = if (result.state == CatalogCaptureState.COMPLETE && candidates != confirmed) {
                CatalogCaptureState.PARTIAL
            } else {
                result.state
            }
            CatalogCaptureReport(provider, result.query, state, result.pages, observed, candidates, confirmed)
        }
        return ProviderCapture(works, people, reports, editorial)
    }

    private fun presentPublishedCredits(
        work: WorkEvidence,
        published: CatalogPublishedCreditRecord,
    ): EditorialCreditPresentation? {
        if (published.provider != work.ref.provider || published.workExternalId != work.ref.id) return null
        // Exact known labels only; never match substrings such as Cover Art.
        val claims = published.credits.flatMap { row ->
            val label = row.role.trim().lowercase(Locale.ROOT)
            val roles = when (published.provider) {
                "kitsu", "mal", "shikimori" -> when (label) {
                    "story" -> listOf(EditorialCreditRole.SCRIPT)
                    "art" -> listOf(EditorialCreditRole.ARTIST)
                    "story & art" -> listOf(EditorialCreditRole.SCRIPT, EditorialCreditRole.ARTIST)
                    else -> listOf(EditorialCreditRole.UNSPECIFIED)
                }
                "mangaupdates" -> when (label) {
                    "author" -> listOf(EditorialCreditRole.AUTHOR)
                    "artist" -> listOf(EditorialCreditRole.ARTIST)
                    else -> listOf(EditorialCreditRole.UNSPECIFIED)
                }
                else -> listOf(EditorialCreditRole.UNSPECIFIED)
            }
            roles.map {
                EditorialCreditClaim(
                    it,
                    row.name,
                    publishedRole = row.role,
                    person = row.personExternalId?.let { id ->
                        EvidenceRef(published.provider, EvidenceEntity.PERSON, id)
                    },
                )
            }
        }.distinct()
        if (claims.size > 32) return null
        return EditorialCreditPresentation(
            record = work.ref,
            observedAt = work.observedAt,
            scope = EditorialCreditScope.UNKNOWN,
            coverage = EditorialCreditCoverage.UNKNOWN,
            claims = claims,
        )
    }

    private suspend fun search(
        provider: SearchProvider,
        query: String,
        format: CatalogItemFormat?,
    ): SearchCapture {
        val rows = mutableListOf<CatalogItem>()
        val ids = mutableSetOf<String>()
        var total: Int? = null
        var pages = 0
        for (index in 0 until 6) {
            val page = request {
                provider.search(
                    CatalogQuery(query, sort = CatalogSort.RELEVANCE, format = format, offset = rows.size, limit = 20),
                )
            } ?: return SearchCapture(
                query,
                if (pages == 0) CatalogCaptureState.UNAVAILABLE else CatalogCaptureState.PARTIAL,
                pages,
                rows,
            )
            pages++
            if (page.items.size > 20 || page.items.any {
                    it.provider != provider.integrationId.value || !validId(it.providerId)
                } || page.items.map { it.providerId }.distinct().size != page.items.size ||
                page.items.any { it.providerId in ids }
            ) {
                return SearchCapture(query, CatalogCaptureState.PARTIAL, pages, rows)
            }
            ids += page.items.map { it.providerId }
            rows += page.items
            val count = page.totalCount
            if (total != null && count != total) {
                return SearchCapture(query, CatalogCaptureState.PARTIAL, pages, rows)
            }
            if (count != null) total = count
            if (count != null && (count < rows.size || (!page.hasNextPage && count != rows.size))) {
                return SearchCapture(query, CatalogCaptureState.PARTIAL, pages, rows)
            }
            if (!page.hasNextPage) return SearchCapture(query, CatalogCaptureState.COMPLETE, pages, rows)
            if (page.items.isEmpty() || count == rows.size) break
        }
        return SearchCapture(query, CatalogCaptureState.PARTIAL, pages, rows)
    }

    internal suspend fun normalizeDetail(
        item: CatalogItem,
        provider: MetadataProvider,
        observedAt: Long,
    ): Pair<WorkEvidence, List<PersonEvidence>> {
        val workRef = EvidenceRef(item.provider, EvidenceEntity.WORK, item.providerId)
        val rawCredits = item.authors.map { CreatorCreditRole.AUTHOR to it } +
            item.artists.map { CreatorCreditRole.ARTIST to it }
        val titles = (listOf(item.title) + item.titles.values).toSet()
        val nativeTitles = item.titles.filterKeys {
            it.lowercase(Locale.ROOT).replace('-', '_') in nativeKeys
        }.values.toSet()
        val links = item.externalIds.entries.filter { (key, id) ->
            key != item.provider && key.matches(Regex("[a-z][a-z0-9.-]{0,127}")) &&
                !key.startsWith("app.tsuzuki.mangaall") && validId(id)
        }.map { (key, id) -> EvidenceRef(key, EvidenceEntity.WORK, id) }.toSet()
        if (titles.size > 32 || nativeTitles.size > 16 || rawCredits.size > 32 || links.size > 16 ||
            titles.any { !validName(it, 256) } || rawCredits.any { !validName(it.second, 128) } ||
            item.externalIds[item.provider]?.let { it != item.providerId } == true ||
            item.externalIds.keys.any { it.startsWith("app.tsuzuki.mangaall") } ||
            item.externalIds.size - (if (item.provider in item.externalIds) 1 else 0) != links.size
        ) {
            return WorkEvidence(workRef, ObservationState.PARTIAL, observedAt) to emptyList()
        }
        val aliasRows = (provider as? CreatorAliasProvider)?.let { source ->
            request { source.creatorAliases(item.providerId) }
        }.orEmpty()
        val people = verifiedCatalogCreatorAliasGroups(item.providerId, rawCredits, aliasRows)
            .filter { validId(it.creatorExternalId) && it.names.all { name -> validName(name, 128) } }
        val credits = rawCredits.distinct().map { (role, name) ->
            val match = people.singleOrNull { person -> role to creditKey(name) in person.credits }
            CreditEvidence(
                CreditRole.valueOf(role.name),
                name,
                match?.let { EvidenceRef(item.provider, EvidenceEntity.PERSON, it.creatorExternalId) },
            )
        }
        val personRows = people.map { person ->
            PersonEvidence(
                EvidenceRef(item.provider, EvidenceEntity.PERSON, person.creatorExternalId),
                ObservationState.COMPLETE,
                observedAt,
                person.names,
            )
        }
        // CatalogItem does not expose complete-role-inventory attestation.
        // Preserve real credits, but never claim completeness from nonempty lists.
        val work = WorkEvidence(
            ref = workRef,
            state = ObservationState.COMPLETE,
            observedAt = observedAt,
            titles = titles,
            nativeTitles = nativeTitles,
            format = WorkFormat.entries.firstOrNull { it.name == item.format.name } ?: WorkFormat.UNKNOWN,
            startYear = item.startDate?.take(4)?.toIntOrNull()?.takeIf { it in 1000..3000 },
            credits = credits,
            creditsComplete = false,
            publishedLinks = links,
        )
        return work to personRows
    }

    internal suspend fun <T> request(block: suspend () -> Result<T>): T? = try {
        withTimeoutOrNull(10_000L) {
            val result = block()
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            result.getOrNull()
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private fun titleKey(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }

    private fun creditKey(value: String): String = value.trim().lowercase().replace(Regex("""\s+"""), " ")

    private fun validId(value: String): Boolean = validName(value, 512)

    private fun validName(value: String, max: Int): Boolean =
        value.isNotBlank() && value.length <= max && value.none(Char::isISOControl)

    private companion object {
        val nativeKeys = setOf("native", "ja", "ja_jp", "ko", "ko_kr", "zh", "zh_cn", "zh_tw")
    }
}
