package tachiyomi.domain.tsuzuki.integration.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.artwork.model.TitleArtworkObservation
import tachiyomi.domain.tsuzuki.artwork.repository.TitleArtworkRepository
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.diagnostics.diagnosticRatingValues
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.conflictsCatalogOrigin
import tachiyomi.domain.tsuzuki.catalog.model.conflictsVerifiedPublicationDate
import tachiyomi.domain.tsuzuki.catalog.model.contradictsCreatorRoles
import tachiyomi.domain.tsuzuki.catalog.model.hasCyrillicTitleScript
import tachiyomi.domain.tsuzuki.catalog.model.knownCatalogOriginCode
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.catalog.model.sharesCorroboratableSearchName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.TSUZUKI_INTEGRATION_ID
import tachiyomi.domain.tsuzuki.integration.cache.InFlightCanonicalMetadataResolution
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.integration.model.allowsPersistentSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.TimeSource

class ResolveCanonicalMetadata private constructor(
    private val canonicalTitleRepository: CanonicalTitleRepository,
    private val registry: IntegrationRegistry,
    private val titleArtworkRepository: TitleArtworkRepository,
    private val diagnosticRecorder: StructuredDiagnosticRecorder,
    private val snapshotRepository: CanonicalMetadataSnapshotRepository?,
    private val inFlightResolution: InFlightCanonicalMetadataResolution?,
    private val reportedChapterCountRepository: ReportedChapterCountRepository?,
    private val ratingEnrichmentCache: RatingEnrichmentCache?,
    private val titleNameObservationRepository: TitleNameObservationRepository?,
    private val clock: () -> Long,
    private val metadataTtlMillis: Long,
    @Suppress("UNUSED_PARAMETER") constructorMarker: Unit,
) {

    @Inject
    constructor(
        canonicalTitleRepository: CanonicalTitleRepository,
        registry: IntegrationRegistry,
        titleArtworkRepository: TitleArtworkRepository,
        diagnosticRecorder: StructuredDiagnosticRecorder,
        snapshotRepository: CanonicalMetadataSnapshotRepository,
        inFlightResolution: InFlightCanonicalMetadataResolution,
        reportedChapterCountRepository: ReportedChapterCountRepository,
        ratingEnrichmentCache: RatingEnrichmentCache,
        titleNameObservationRepository: TitleNameObservationRepository,
    ) : this(
        canonicalTitleRepository = canonicalTitleRepository,
        registry = registry,
        titleArtworkRepository = titleArtworkRepository,
        diagnosticRecorder = diagnosticRecorder,
        snapshotRepository = snapshotRepository,
        inFlightResolution = inFlightResolution,
        reportedChapterCountRepository = reportedChapterCountRepository,
        ratingEnrichmentCache = ratingEnrichmentCache,
        titleNameObservationRepository = titleNameObservationRepository,
        clock = { Clock.System.now().toEpochMilliseconds() },
        metadataTtlMillis = DEFAULT_METADATA_TTL_MILLIS,
        constructorMarker = Unit,
    )

    constructor(
        canonicalTitleRepository: CanonicalTitleRepository,
        registry: IntegrationRegistry,
        titleArtworkRepository: TitleArtworkRepository,
        diagnosticRecorder: StructuredDiagnosticRecorder,
        titleNameObservationRepository: TitleNameObservationRepository? = null,
    ) : this(
        canonicalTitleRepository = canonicalTitleRepository,
        registry = registry,
        titleArtworkRepository = titleArtworkRepository,
        diagnosticRecorder = diagnosticRecorder,
        snapshotRepository = null,
        inFlightResolution = null,
        reportedChapterCountRepository = null,
        ratingEnrichmentCache = null,
        titleNameObservationRepository = titleNameObservationRepository,
        clock = { Clock.System.now().toEpochMilliseconds() },
        metadataTtlMillis = DEFAULT_METADATA_TTL_MILLIS,
        constructorMarker = Unit,
    )

    internal constructor(
        canonicalTitleRepository: CanonicalTitleRepository,
        registry: IntegrationRegistry,
        titleArtworkRepository: TitleArtworkRepository,
        diagnosticRecorder: StructuredDiagnosticRecorder,
        snapshotRepository: CanonicalMetadataSnapshotRepository,
        inFlightResolution: InFlightCanonicalMetadataResolution,
        reportedChapterCountRepository: ReportedChapterCountRepository,
        clock: () -> Long,
        metadataTtlMillis: Long,
        ratingEnrichmentCache: RatingEnrichmentCache? = null,
        titleNameObservationRepository: TitleNameObservationRepository? = null,
    ) : this(
        canonicalTitleRepository = canonicalTitleRepository,
        registry = registry,
        titleArtworkRepository = titleArtworkRepository,
        diagnosticRecorder = diagnosticRecorder,
        snapshotRepository = snapshotRepository,
        inFlightResolution = inFlightResolution,
        reportedChapterCountRepository = reportedChapterCountRepository,
        ratingEnrichmentCache = ratingEnrichmentCache,
        titleNameObservationRepository = titleNameObservationRepository,
        clock = clock,
        metadataTtlMillis = metadataTtlMillis,
        constructorMarker = Unit,
    )

    suspend fun cached(canonicalTitleId: String): ResolvedMetadata? {
        registry.awaitReady()
        val configurationFingerprint = registry.configurationFingerprint()
        val identities = currentVerifiedIdentities(canonicalTitleId)
        val metadata = snapshotRepository
            ?.get(canonicalTitleId)
            ?.takeIf { snapshot ->
                snapshot.configurationFingerprint == configurationFingerprint &&
                    snapshotMatchesIdentities(snapshot.metadata, identities)
            }
            ?.metadata ?: return null
        val transferred = overlayTransferredRatings(canonicalTitleId, metadata, configurationFingerprint)
        if (registry.configurationFingerprint() != configurationFingerprint ||
            currentVerifiedIdentities(canonicalTitleId) != identities
        ) {
            return null
        }
        return transferred ?: metadata
    }

    suspend fun cached(canonicalTitleIds: Collection<String>): Map<String, ResolvedMetadata> {
        if (canonicalTitleIds.isEmpty()) return emptyMap()
        val repository = snapshotRepository ?: return emptyMap()
        registry.awaitReady()
        val configurationFingerprint = registry.configurationFingerprint()
        val ids = canonicalTitleIds.distinct()
        val snapshots = repository.getMany(ids)
        val identities = canonicalTitleRepository.getExternalIdentitiesByTitles(ids)
        return matchingSnapshots(snapshots, identities, configurationFingerprint)
    }

    /** Null explicitly invalidates ratings after snapshot removal or configuration revocation. */
    fun observeTransferredRatings(canonicalTitleId: String): Flow<ResolvedMetadata?> = flow {
        val cache = ratingEnrichmentCache ?: return@flow
        val repository = snapshotRepository ?: return@flow
        registry.awaitReady()
        emitAll(
            combine(
                repository.observeMany(listOf(canonicalTitleId)),
                registry.observeChanges().onStart { emit(Unit) },
                cache.corroboratedRatingChanges,
                canonicalTitleRepository.observeExternalIdentitiesByTitles(listOf(canonicalTitleId)),
            ) { snapshots, _, _, identities ->
                val fingerprint = registry.configurationFingerprint()
                val metadata = matchingSnapshots(snapshots, identities, fingerprint)[canonicalTitleId]
                    ?: return@combine null
                val transferred = overlayTransferredRatings(canonicalTitleId, metadata, fingerprint)
                if (registry.configurationFingerprint() != fingerprint ||
                    !snapshotMatchesIdentities(metadata, currentVerifiedIdentities(canonicalTitleId))
                ) {
                    null
                } else {
                    transferred ?: metadata
                }
            }.distinctUntilChanged(),
        )
    }

    private suspend fun overlayTransferredRatings(
        canonicalTitleId: String,
        metadata: ResolvedMetadata,
        fingerprint: String,
    ): ResolvedMetadata? {
        val cache = ratingEnrichmentCache ?: return null
        val identities = canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
            .filter(ExternalIdentity::verified)
            .groupBy(ExternalIdentity::provider)
            .mapValues { (_, rows) -> rows.map(ExternalIdentity::externalId).distinct().singleOrNull() }
        if (identities.isEmpty() || identities.values.any { it == null }) return null
        val anchors = identities.mapValues { requireNotNull(it.value) }
        if (metadata.externalIds.mapKeys { it.key.value } != anchors) return null
        if (metadata.hasConflictingPublicationOrigins) {
            cache.blockConflictingTransfers(anchors, fingerprint)
            return null
        }
        val original = metadata.ratings.ifEmpty { listOfNotNull(metadata.ratingDetails) }
        val existing = original.map { it.providerId }.toSet()
        val supplemental = registry.ratingsProviders().mapNotNull { provider ->
            if (provider.integrationId in existing ||
                !registry.isGlobalCapabilityActive(provider.integrationId, IntegrationCapability.RATINGS)
            ) {
                return@mapNotNull null
            }
            val match = cache.corroboratedFor(
                anchors,
                provider.integrationId.value,
                fingerprint,
                metadata.publicationOrigin,
            )
                ?: return@mapNotNull null
            ProvenancedMetadata(
                value = ResolvedRating(
                    value = match.rating.value,
                    maxValue = match.rating.scaleMax,
                    voteCount = match.rating.voteCount,
                    identityEvidence = match.identityEvidence,
                ),
                providerId = provider.integrationId,
                externalId = match.externalId,
                attribution = registry.manifests().firstOrNull { it.integrationId == provider.integrationId }
                    ?.policyFor(IntegrationCapability.RATINGS)?.attribution,
            )
        }
        if (supplemental.isEmpty() || registry.configurationFingerprint() != fingerprint) return null
        val ratings = (original + supplemental).sortedWith(
            compareBy<ProvenancedMetadata<ResolvedRating>>(
                { rating ->
                    RATINGS_PRECEDENCE.indexOf(rating.providerId.value)
                        .takeIf { index -> index >= 0 }
                        ?: Int.MAX_VALUE
                },
                { it.providerId.value },
            ),
        )
        val primary = ratings.first()
        return metadata.copy(
            rating = ProvenancedMetadata(
                value = primary.value.value,
                providerId = primary.providerId,
                externalId = primary.externalId,
                attribution = primary.attribution,
            ),
            ratingDetails = primary,
            ratings = ratings,
            tsuzukiRating = if (
                registry.isGlobalCapabilityActive(TSUZUKI_INTEGRATION_ID, IntegrationCapability.RATINGS)
            ) {
                ComputeTsuzukiRating(
                    ratings.map { rating ->
                        TsuzukiRatingSource(
                            providerId = rating.providerId.value,
                            value = rating.value.value,
                            maxValue = rating.value.maxValue,
                            voteCount = rating.value.voteCount,
                            identityEvidence = rating.value.identityEvidence,
                        )
                    },
                )
            } else {
                null
            },
        )
    }

    /** Cache-only batch stream: table changes and configuration changes both refresh the projection. */
    fun observeCached(canonicalTitleIds: Collection<String>): Flow<Map<String, ResolvedMetadata>> = flow {
        val repository = snapshotRepository
        if (canonicalTitleIds.isEmpty() || repository == null) {
            emit(emptyMap())
            return@flow
        }
        registry.awaitReady()
        emitAll(
            combine(
                repository.observeMany(canonicalTitleIds.distinct()),
                registry.observeChanges().onStart { emit(Unit) },
                canonicalTitleRepository.observeExternalIdentitiesByTitles(canonicalTitleIds.distinct()),
            ) { snapshots, _, identities ->
                val fingerprint = registry.configurationFingerprint()
                matchingSnapshots(snapshots, identities, fingerprint)
            }.distinctUntilChanged(),
        )
    }

    /**
     * Reading identity is not the Details snapshot. Obtain independently owned
     * staff/title observations without waiting for ratings, artwork or a slow
     * unrelated integration. Never write this deliberately narrow result to
     * the full metadata cache or use a reading provider to attest itself.
     */
    suspend fun resolveReadingIdentity(canonicalTitleId: String): Result<ResolvedMetadata> {
        registry.awaitReady()
        val fingerprint = registry.configurationFingerprint()
        val observedIdentities = currentVerifiedIdentities(canonicalTitleId)
            .filterNot { it.provider.startsWith("app.tsuzuki.mangaall") }
        val groups = observedIdentities.groupBy(ExternalIdentity::provider)
        val identities = groups.values.mapNotNull { rows ->
            rows.distinctBy(ExternalIdentity::externalId).singleOrNull()
        }
        val providers = registry.metadataProviders(IntegrationCapability.METADATA_STAFF)
            .associateBy { it.integrationId.value }
        val verifiedIds = groups.mapValues { (_, rows) -> rows.map(ExternalIdentity::externalId).toSet() }
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.METADATA_RESOLUTION,
            canonicalTitleId = canonicalTitleId,
            subsystem = DiagnosticSubsystem.METADATA,
        )
        val candidates = coroutineScope {
            identities.mapNotNull { identity ->
                val provider = providers[identity.provider]
                if (provider == null) {
                    recordMetadataRejection(trace, identity.provider, "reading_staff_disabled")
                    return@mapNotNull null
                }
                async {
                    try {
                        val completed = withTimeoutOrNull(READING_IDENTITY_PROVIDER_TIMEOUT_MILLIS) {
                            val candidate = provider.fetch(identity, verifiedIds) { reason ->
                                recordMetadataRejection(trace, identity.provider, reason)
                            }
                            if (candidate != null &&
                                candidate.item.authors.none(String::isNotBlank) &&
                                candidate.item.artists.none(String::isNotBlank)
                            ) {
                                recordMetadataRejection(trace, identity.provider, "reading_staff_missing")
                            }
                            listOfNotNull(candidate)
                        }
                        if (completed == null) {
                            recordMetadataRejection(trace, identity.provider, "reading_staff_timeout")
                        }
                        completed?.singleOrNull()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        recordMetadataRejection(trace, identity.provider, "failed")
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        suspend fun stillCurrent(): Boolean = registry.configurationFingerprint() == fingerprint &&
            currentVerifiedIdentities(canonicalTitleId)
                .filterNot { it.provider.startsWith("app.tsuzuki.mangaall") } == observedIdentities
        if (!stillCurrent()) {
            return Result.failure(IllegalStateException("Reading identity changed"))
        }
        // Historical identities do not retain the origin of the crosswalk.
        // When Kitsu and MangaUpdates coexist, a successful decimal MU lookup
        // alone cannot distinguish a migrated native ID from a legacy collision.
        // Require a current independent published bridge before using MU staff.
        val mu = identities.singleOrNull { it.provider == "mangaupdates" }
        val accepted = if ("kitsu" in groups && mu != null) {
            val muCandidate = candidates.singleOrNull { it.providerId.value == "mangaupdates" }
            // A current mapping must connect two independently fetched records,
            // not just point at another historical identity in the database.
            val linkedPeers = if (muCandidate == null) {
                emptyList()
            } else {
                candidates.filter { peer ->
                    peer.providerId.value != "mangaupdates" &&
                        (
                            peer.item.externalIds["mangaupdates"] == mu.externalId ||
                                muCandidate.item.externalIds[peer.providerId.value] == peer.externalId
                            )
                }
            }
            val corroborated = muCandidate != null && linkedPeers.isNotEmpty() && linkedPeers.all { peer ->
                val compatibleFormat = peer.item.format == CatalogItemFormat.UNKNOWN ||
                    muCandidate.item.format == CatalogItemFormat.UNKNOWN ||
                    peer.item.format == muCandidate.item.format
                compatibleFormat &&
                    sharesCorroboratableSearchName(peer.item, muCandidate.item) &&
                    !conflictsCatalogOrigin(peer.item, muCandidate.item) &&
                    !conflictsVerifiedPublicationDate(peer.item, muCandidate.item) &&
                    !contradictsCreatorRoles(peer.item, muCandidate.item)
            }
            if (corroborated) {
                candidates
            } else {
                recordMetadataRejection(
                    trace,
                    "mangaupdates",
                    if (linkedPeers.isEmpty()) {
                        "reading_legacy_crosswalk_unconfirmed"
                    } else {
                        "reading_legacy_crosswalk_conflict"
                    },
                )
                candidates.filterNot { it.providerId.value == "mangaupdates" }
            }
        } else {
            candidates
        }
        val readingIds = identities.associate { IntegrationId(it.provider) to it.externalId }
        // Historical origin evidence is a rejection signal, not an authorization
        // to use metadata from a disabled provider. Keep it for unchanged native IDs.
        val previous = snapshotRepository?.get(canonicalTitleId)?.metadata
        val readingOrigins = previous?.publicationOrigins.orEmpty().filterKeys { provider ->
            provider in readingIds && previous?.externalIds?.get(provider) == readingIds[provider]
        } + accepted.mapNotNull { candidate ->
            candidate.item.knownCatalogOriginCode()?.let { candidate.providerId to it }
        }.toMap()
        if (readingOrigins.values.toSet().size > 1) {
            return Result.failure(IllegalStateException("Reading identity has conflicting publication origins"))
        }
        if (!stillCurrent()) {
            return Result.failure(IllegalStateException("Reading identity changed"))
        }
        persistTitleNames(canonicalTitleId, accepted)
        if (!stillCurrent()) {
            return Result.failure(IllegalStateException("Reading identity changed"))
        }
        val authors = select(accepted, IntegrationCapability.METADATA_STAFF, STAFF_PRECEDENCE) {
            it.authors.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty)
        }
        val artists = select(accepted, IntegrationCapability.METADATA_STAFF, STAFF_PRECEDENCE) {
            it.artists.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty)
        }
        if (diagnosticRecorder.detailedCaptureActive) {
            listOfNotNull(authors?.providerId, artists?.providerId).distinct().forEach { provider ->
                trace.child().event(
                    subsystem = DiagnosticSubsystem.METADATA,
                    name = DiagnosticEventName.METADATA_PROVIDER_RESULT,
                    stage = DiagnosticStage.MATCH,
                    outcome = DiagnosticOutcome.SUCCEEDED,
                    attributes = mapOf(
                        DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(provider.value),
                        DiagnosticAttribute.CREATOR_COUNT to DiagnosticAttributeValue.Number(
                            authors?.takeIf { it.providerId == provider }?.value.orEmpty().size.toLong(),
                        ),
                        DiagnosticAttribute.ARTIST_COUNT to DiagnosticAttributeValue.Number(
                            artists?.takeIf { it.providerId == provider }?.value.orEmpty().size.toLong(),
                        ),
                    ),
                )
            }
        }
        return Result.success(
            ResolvedMetadata(
                authors = authors,
                artists = artists,
                externalIds = readingIds,
                publicationOrigins = readingOrigins,
            ),
        )
    }

    suspend fun execute(
        canonicalTitleId: String,
        forceRefresh: Boolean = false,
    ): Result<ResolvedMetadata> {
        registry.awaitReady()
        val configurationFingerprint = registry.configurationFingerprint()
        val identities = currentVerifiedIdentities(canonicalTitleId)
        val activeIds = uniqueIdentityMap(identities)
        val stored = snapshotRepository?.get(canonicalTitleId)
            ?.takeIf { snapshotMatchesIdentities(it.metadata, identities) }
        val cached = stored?.takeIf { it.configurationFingerprint == configurationFingerprint }
        suspend fun stillCurrent(): Boolean = registry.configurationFingerprint() == configurationFingerprint &&
            currentVerifiedIdentities(canonicalTitleId) == identities
        val now = clock()
        if (
            !forceRefresh &&
            cached != null &&
            now - cached.refreshedAt in 0 until metadataTtlMillis &&
            !hasPendingTransferredRatings(cached.metadata, configurationFingerprint)
        ) {
            if (!stillCurrent()) {
                return Result.failure(
                    IllegalStateException("Metadata identity or configuration changed during refresh"),
                )
            }
            return Result.success(cached.metadata)
        }

        val resolve: suspend () -> Result<ResolvedMetadata> = {
            resolveLive(canonicalTitleId, configurationFingerprint, cached?.metadata, stored?.metadata, identities)
        }
        val result = inFlightResolution?.execute(
            canonicalTitleId = canonicalTitleId,
            configurationFingerprint = configurationFingerprint,
            identityKey = identities,
            block = resolve,
        ) ?: resolve()

        // An integration may be revoked while a provider request is in flight.
        // Never publish a result authorized under a superseded configuration,
        // even if its source returned successfully.
        if (!stillCurrent()) {
            return Result.failure(IllegalStateException("Metadata identity or configuration changed during refresh"))
        }

        val metadata = result.getOrNull()
        if (metadata != null) {
            if (!metadata.allowsPersistentSnapshot()) {
                return Result.failure(IllegalStateException("Metadata contains invalid provider provenance"))
            }
            val snapshot = CanonicalMetadataSnapshot(
                canonicalTitleId = canonicalTitleId,
                configurationFingerprint = configurationFingerprint,
                metadata = metadata,
                refreshedAt = now,
            )
            val committed = if (snapshotRepository != null) {
                snapshotRepository.upsertIfIdentitiesCurrent(snapshot, identities)
                    ?: return Result.failure(IllegalStateException("Metadata identity changed before persistence"))
            } else {
                null
            }
            // Recheck after the suspending write before the result reaches Details.
            if (!stillCurrent()) {
                return Result.failure(
                    IllegalStateException("Metadata identity or configuration changed during refresh"),
                )
            }
            val published = committed?.metadata ?: metadata
            if (published.externalIds != activeIds) {
                return Result.failure(IllegalStateException("Metadata snapshot belongs to a different identity set"))
            }
            return Result.success(published)
        }

        // Do not resurrect an obsolete snapshot after identity reassignment.
        if (!stillCurrent()) {
            return Result.failure(IllegalStateException("Metadata identity or configuration changed during refresh"))
        }
        return cached?.takeIf { it.metadata.externalIds == activeIds }
            ?.let { Result.success(it.metadata) } ?: result
    }

    private suspend fun currentVerifiedIdentities(canonicalTitleId: String): List<ExternalIdentity> =
        canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
            .filter(ExternalIdentity::verified)
            .sortedWith(compareBy<ExternalIdentity> { it.provider }.thenBy { it.externalId }.thenBy { it.createdAt })

    private fun matchingSnapshots(
        snapshots: Map<String, CanonicalMetadataSnapshot>,
        identities: Map<String, List<ExternalIdentity>>,
        fingerprint: String,
    ): Map<String, ResolvedMetadata> = snapshots.values
        .filter { snapshot ->
            snapshot.configurationFingerprint == fingerprint &&
                snapshotMatchesIdentities(snapshot.metadata, identities[snapshot.canonicalTitleId].orEmpty())
        }
        .associate { it.canonicalTitleId to it.metadata }

    // The persisted ID map cannot represent two competing IDs for one provider.
    // Do not reuse a snapshot whose apparent identity equality hides that ambiguity.
    private fun snapshotMatchesIdentities(metadata: ResolvedMetadata, identities: List<ExternalIdentity>): Boolean =
        metadata.allowsPersistentSnapshot() &&
            identities.filter(ExternalIdentity::verified).groupBy(ExternalIdentity::provider).values.none { rows ->
                rows.map(ExternalIdentity::externalId).distinct().size > 1
            } && metadata.externalIds == uniqueIdentityMap(identities)

    private fun uniqueIdentityMap(identities: List<ExternalIdentity>): Map<IntegrationId, String> =
        identities.filter(
            ExternalIdentity::verified,
        ).groupBy(ExternalIdentity::provider).mapNotNull { (provider, rows) ->
            rows.map(ExternalIdentity::externalId).distinct().singleOrNull()?.let { IntegrationId(provider) to it }
        }.toMap()

    private suspend fun hasPendingTransferredRatings(
        metadata: ResolvedMetadata,
        configurationFingerprint: String,
    ): Boolean {
        val cache = ratingEnrichmentCache ?: return false
        val anchors = metadata.externalIds.mapKeys { (provider, _) -> provider.value }
        if (metadata.hasConflictingPublicationOrigins) {
            cache.blockConflictingTransfers(anchors, configurationFingerprint)
            return false
        }
        val existing = metadata.ratings.ifEmpty { listOfNotNull(metadata.ratingDetails) }
            .map { it.providerId }.toSet()
        return registry.ratingsProviders().any { provider ->
            provider.integrationId !in existing &&
                registry.isGlobalCapabilityActive(provider.integrationId, IntegrationCapability.RATINGS) &&
                cache.corroboratedFor(
                    anchors,
                    provider.integrationId.value,
                    configurationFingerprint,
                    metadata.publicationOrigin,
                ) != null
        }
    }

    private suspend fun resolveLive(
        canonicalTitleId: String,
        configurationFingerprint: String,
        previous: ResolvedMetadata?,
        originHistory: ResolvedMetadata?,
        observedIdentities: List<ExternalIdentity>,
    ): Result<ResolvedMetadata> {
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.METADATA_RESOLUTION,
            canonicalTitleId = canonicalTitleId,
            subsystem = DiagnosticSubsystem.METADATA,
        )
        val started = TimeSource.Monotonic.markNow()
        trace.event(
            subsystem = DiagnosticSubsystem.METADATA,
            name = DiagnosticEventName.METADATA_RESOLVE_STARTED,
            stage = DiagnosticStage.RESOLVE,
            outcome = DiagnosticOutcome.STARTED,
        )
        return try {
            registry.awaitReady()
            val identityGroups = observedIdentities.groupBy(ExternalIdentity::provider)
            val identities = identityGroups.values.mapNotNull { rows ->
                rows.distinctBy(ExternalIdentity::externalId).singleOrNull()
            }
            if (identities.isEmpty()) {
                trace.event(
                    subsystem = DiagnosticSubsystem.METADATA,
                    name = DiagnosticEventName.METADATA_RESOLVE_COMPLETED,
                    stage = DiagnosticStage.COMPLETE,
                    outcome = DiagnosticOutcome.EMPTY,
                    durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
                )
                return Result.success(ResolvedMetadata())
            }

            val providers = METADATA_CAPABILITIES
                .flatMap { capability -> registry.metadataProviders(capability) }
                .distinctBy { it.integrationId }
                .associateBy { it.integrationId.value }

            val verifiedIds = identityGroups
                .mapValues { (_, entries) -> entries.map(ExternalIdentity::externalId).toSet() }
            val transportFailures = ConcurrentHashMap.newKeySet<IntegrationId>()
            val rejectedIdentities = ConcurrentHashMap.newKeySet<IntegrationId>()
            val candidates = coroutineScope {
                identities.mapNotNull { identity ->
                    val provider = providers[identity.provider]
                    if (provider == null) {
                        recordMetadataRejection(trace, identity.provider, "disabled")
                        return@mapNotNull null
                    }
                    async {
                        provider.fetch(
                            identity,
                            verifiedIds,
                            onTransportFailure = { transportFailures.add(provider.integrationId) },
                            onIdentityRejection = { rejectedIdentities.add(provider.integrationId) },
                            onRejected = { reason -> recordMetadataRejection(trace, identity.provider, reason) },
                        )
                    }
                }.awaitAll().filterNotNull()
            }

            if (registry.configurationFingerprint() != configurationFingerprint ||
                currentVerifiedIdentities(canonicalTitleId) != observedIdentities
            ) {
                return Result.failure(
                    IllegalStateException("Metadata identity or configuration changed during acquisition"),
                )
            }
            val currentIds = identities.associate { IntegrationId(it.provider) to it.externalId }
            // An outage or a detail that omits country is not evidence that a
            // previously observed contradiction has disappeared.
            val publicationOrigins = originHistory?.publicationOrigins.orEmpty().filterKeys { provider ->
                originHistory?.externalIds?.get(provider) == currentIds[provider] && provider in currentIds
            } + candidates.mapNotNull { candidate ->
                candidate.item.knownCatalogOriginCode()?.let { candidate.providerId to it }
            }.toMap()
            val conflictingOrigins = publicationOrigins.values.toSet().size > 1
            if (conflictingOrigins) {
                ratingEnrichmentCache?.blockConflictingTransfers(
                    currentIds.mapKeys { it.key.value },
                    configurationFingerprint,
                )
            }
            if (!conflictingOrigins) {
                persistTitleNames(canonicalTitleId, candidates)
                persistReportedChapterCounts(canonicalTitleId, candidates)
            }

            candidates.forEach { candidate ->
                trace.child().event(
                    subsystem = DiagnosticSubsystem.METADATA,
                    name = DiagnosticEventName.METADATA_PROVIDER_RESULT,
                    stage = DiagnosticStage.READ,
                    outcome = DiagnosticOutcome.SUCCEEDED,
                    attributes = mapOf(
                        DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(candidate.providerId.value),
                        DiagnosticAttribute.COVER_PRESENT to
                            DiagnosticAttributeValue.Flag(!candidate.item.coverUrl.isNullOrBlank()),
                    ),
                )
            }

            if (!conflictingOrigins) persistArtwork(canonicalTitleId, candidates)

            val ratings = resolveRatings(
                candidates = candidates,
                identities = observedIdentities,
                trace = trace,
                configurationFingerprint = configurationFingerprint,
                publicationOrigins = publicationOrigins.values.toSet(),
                onTransportFailure = { transportFailures.add(it) },
            )
            // Do not replace a known-good snapshot with an outage-degraded
            // composition. A completed empty/mismatched response is not an outage.
            // Leave its old freshness timestamp intact so the next refresh retries.
            if (!conflictingOrigins && previous != null && previous.externalIds == currentIds &&
                rejectedIdentities.isEmpty() &&
                previous.contributingProviders().any { it in transportFailures }
            ) {
                trace.event(
                    subsystem = DiagnosticSubsystem.METADATA,
                    name = DiagnosticEventName.METADATA_RESOLVE_COMPLETED,
                    stage = DiagnosticStage.COMPLETE,
                    outcome = DiagnosticOutcome.PARTIAL,
                )
                return Result.failure(IllegalStateException("Previously resolved metadata temporarily unavailable"))
            }

            val tsuzukiRatingSources = ratings.map { rating ->
                TsuzukiRatingSource(
                    providerId = rating.providerId.value,
                    value = rating.value.value,
                    maxValue = rating.value.maxValue,
                    voteCount = rating.value.voteCount,
                    identityEvidence = rating.value.identityEvidence,
                )
            }
            val tsuzukiRating = if (
                !conflictingOrigins && registry.isGlobalCapabilityActive(
                    TSUZUKI_INTEGRATION_ID,
                    IntegrationCapability.RATINGS,
                )
            ) {
                ComputeTsuzukiRating(tsuzukiRatingSources)
            } else {
                null
            }
            val verifiedRatingSources = tsuzukiRatingSources.count { source ->
                source.identityEvidence == RatingIdentityEvidence.VERIFIED
            }
            trace.child().event(
                subsystem = DiagnosticSubsystem.METADATA,
                name = DiagnosticEventName.TSUZUKI_RATING_COMPUTED,
                stage = DiagnosticStage.SUMMARY,
                outcome = if (tsuzukiRating == null) DiagnosticOutcome.EMPTY else DiagnosticOutcome.SUCCEEDED,
                attributes = mapOf(
                    DiagnosticAttribute.RATING_SOURCE_COUNT to
                        DiagnosticAttributeValue.Number(tsuzukiRatingSources.size.toLong()),
                    DiagnosticAttribute.RATING_VERIFIED_SOURCE_COUNT to
                        DiagnosticAttributeValue.Number(verifiedRatingSources.toLong()),
                    DiagnosticAttribute.RATING_CORROBORATED_SOURCE_COUNT to
                        DiagnosticAttributeValue.Number((tsuzukiRatingSources.size - verifiedRatingSources).toLong()),
                    DiagnosticAttribute.TSUZUKI_RATING_PRESENT to
                        DiagnosticAttributeValue.Flag(tsuzukiRating != null),
                ) + if (diagnosticRecorder.detailedCaptureActive) {
                    diagnosticRatingValues(
                        ratings.map { rating ->
                            CatalogScore(
                                provider = rating.providerId.value,
                                value = rating.value.value,
                                maxValue = rating.value.maxValue,
                                voteCount = rating.value.voteCount,
                                identityEvidence = rating.value.identityEvidence,
                            )
                        },
                        tsuzukiRating,
                    )
                } else {
                    emptyMap()
                },
            )

            val displayTitle = select(
                candidates = candidates,
                capability = IntegrationCapability.METADATA_BASIC,
                precedence = BASIC_PRECEDENCE,
            ) { it.preferredDisplayTitle().takeIf { name -> name.isNotBlank() && !name.hasCyrillicTitleScript() } }
            val fallbackTitle = if (displayTitle == null) {
                select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_BASIC,
                    precedence = BASIC_PRECEDENCE,
                ) { it.preferredDisplayTitle().takeIf(String::isNotBlank) }
            } else {
                null
            }
            val resolved = ResolvedMetadata(
                title = displayTitle ?: fallbackTitle?.takeUnless {
                    it.value.hasCyrillicTitleScript() &&
                        canonicalTitleRepository.getById(canonicalTitleId)?.displayTitle?.let { name ->
                            name.isNotBlank() && !name.hasCyrillicTitleScript()
                        } == true
                },
                synopsis = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_BASIC,
                    precedence = SYNOPSIS_PRECEDENCE,
                ) { it.synopsis?.takeIf(String::isNotBlank) },
                artworkUrl = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_ARTWORK,
                    precedence = ARTWORK_PRECEDENCE,
                ) { it.coverUrl?.takeIf(String::isNotBlank) },
                status = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) {
                    it.status
                        .takeUnless { status -> status == CatalogItemStatus.UNKNOWN }
                        ?.name
                },
                format = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) {
                    it.format
                        .takeUnless { format -> format == CatalogItemFormat.UNKNOWN }
                        ?.name
                },
                editorialChapterCount = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) { it.chapterCount?.takeIf { count -> count > 0 } },
                rating = ratings.firstOrNull()?.let { rating ->
                    ProvenancedMetadata(
                        value = rating.value.value,
                        providerId = rating.providerId,
                        externalId = rating.externalId,
                        attribution = rating.attribution,
                    )
                },
                ratingDetails = ratings.firstOrNull(),
                ratings = ratings,
                tsuzukiRating = tsuzukiRating,
                authors = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_STAFF,
                    precedence = STAFF_PRECEDENCE,
                ) { it.authors.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty) },
                artists = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_STAFF,
                    precedence = STAFF_PRECEDENCE,
                ) { it.artists.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty) },
                genres = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_BASIC,
                    precedence = BASIC_PRECEDENCE,
                ) { it.genres.takeIf { genres -> genres.isNotEmpty() } },
                tags = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_BASIC,
                    precedence = BASIC_PRECEDENCE,
                ) { it.tags.takeIf { tags -> tags.isNotEmpty() } },
                startDate = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) { it.startDate?.takeIf(String::isNotBlank) },
                endDate = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) { it.endDate?.takeIf(String::isNotBlank) },
                editorialVolumeCount = select(
                    candidates = candidates,
                    capability = IntegrationCapability.METADATA_EDITORIAL,
                    precedence = EDITORIAL_PRECEDENCE,
                ) { it.volumeCount?.takeIf { count -> count > 0 } },
                externalIds = identities.associate { identity ->
                    IntegrationId(identity.provider) to identity.externalId
                },
                publicationOrigins = publicationOrigins,
            )
            trace.event(
                subsystem = DiagnosticSubsystem.METADATA,
                name = DiagnosticEventName.METADATA_RESOLVE_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.SUCCEEDED,
                durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
                attributes = mapOf(
                    DiagnosticAttribute.CANDIDATE_COUNT to DiagnosticAttributeValue.Number(candidates.size.toLong()),
                    DiagnosticAttribute.COVER_PRESENT to
                        DiagnosticAttributeValue.Flag(!resolved.artworkUrl?.value.isNullOrBlank()),
                ),
            )
            if (!conflictingOrigins && transportFailures.isEmpty() && rejectedIdentities.isEmpty() &&
                verifiedIds.values.all { it.size == 1 } &&
                registry.configurationFingerprint() == configurationFingerprint
            ) {
                ratingEnrichmentCache?.rememberDetailRatings(
                    identities = currentIds.mapKeys { (provider, _) -> provider.value },
                    scores = ratings.map { rating ->
                        CatalogScore(
                            provider = rating.providerId.value,
                            value = rating.value.value,
                            maxValue = rating.value.maxValue,
                            voteCount = rating.value.voteCount,
                            identityEvidence = rating.value.identityEvidence,
                            ratingExternalId = rating.externalId,
                        )
                    },
                    configurationFingerprint = configurationFingerprint,
                    publicationOrigin = resolved.publicationOrigin,
                )
            }
            Result.success(resolved)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            trace.event(
                subsystem = DiagnosticSubsystem.METADATA,
                name = DiagnosticEventName.METADATA_RESOLVE_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.FAILED,
                severity = DiagnosticSeverity.WARN,
                durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
            )
            Result.failure(error)
        }
    }

    private suspend fun persistTitleNames(
        canonicalTitleId: String,
        candidates: List<Candidate>,
    ) {
        val repository = titleNameObservationRepository ?: return
        val canonicalTitle = try {
            canonicalTitleRepository.getById(canonicalTitleId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        } ?: return
        val canonicalDisplayName = canonicalTitle.displayTitle.trim().lowercase()
        val updatedAt = clock()

        candidates.forEach { candidate ->
            if (
                !registry.isGlobalCapabilityActive(
                    candidate.providerId,
                    IntegrationCapability.METADATA_BASIC,
                )
            ) {
                return@forEach
            }

            val seen = linkedSetOf<String>()
            if (canonicalDisplayName.isNotBlank()) {
                seen += canonicalDisplayName
            }
            val observedNames = buildList {
                add("primary" to candidate.item.title)
                candidate.item.titles.forEach { (sourceKey, value) ->
                    add(sourceKey to value)
                }
            }

            for ((rawSourceKey, rawValue) in observedNames) {
                val sourceKey = rawSourceKey.trim()
                val value = rawValue.trim()
                if (sourceKey.isBlank() || value.isBlank()) continue
                if (!seen.add(value.lowercase())) continue

                try {
                    repository.upsert(
                        TitleNameObservation(
                            canonicalTitleId = canonicalTitleId,
                            provider = candidate.providerId.value,
                            sourceKey = sourceKey,
                            value = value,
                            updatedAt = updatedAt,
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    // Name observations enrich future discovery and never block metadata resolution.
                }
            }
        }
    }

    private suspend fun persistReportedChapterCounts(
        canonicalTitleId: String,
        candidates: List<Candidate>,
    ) {
        val repository = reportedChapterCountRepository ?: return
        val updatedAt = clock()
        candidates.forEach { candidate ->
            if (
                !registry.isGlobalCapabilityActive(
                    candidate.providerId,
                    IntegrationCapability.METADATA_EDITORIAL,
                )
            ) {
                return@forEach
            }
            val chapterCount = candidate.item.chapterCount?.takeIf { it > 0 } ?: return@forEach
            try {
                repository.upsert(
                    ReportedChapterCount(
                        canonicalTitleId = canonicalTitleId,
                        provider = candidate.providerId.value,
                        chapterCount = chapterCount,
                        updatedAt = updatedAt,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Reported counts are editorial cache data and never block metadata resolution.
            }
        }
    }

    private suspend fun persistArtwork(
        canonicalTitleId: String,
        candidates: List<Candidate>,
    ) {
        val repository = titleArtworkRepository
        val now = Clock.System.now().toEpochMilliseconds()
        candidates.forEach { candidate ->
            if (
                !registry.isGlobalCapabilityActive(
                    candidate.providerId,
                    IntegrationCapability.METADATA_ARTWORK,
                )
            ) {
                return@forEach
            }
            val coverUrl = candidate.item.coverUrl?.takeIf(String::isNotBlank)
            val bannerUrl = candidate.item.bannerUrl?.takeIf(String::isNotBlank)
            if (coverUrl == null && bannerUrl == null) return@forEach

            try {
                repository.upsert(
                    TitleArtworkObservation(
                        canonicalTitleId = canonicalTitleId,
                        provider = candidate.providerId.value,
                        coverUrl = coverUrl,
                        bannerUrl = bannerUrl,
                        updatedAt = now,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Artwork persistence is a cache and must never block metadata resolution.
            }
        }
    }

    private fun recordMetadataRejection(trace: DiagnosticTrace, provider: String, reason: String) {
        if (!diagnosticRecorder.detailedCaptureActive) return
        trace.child().event(
            subsystem = DiagnosticSubsystem.METADATA,
            name = DiagnosticEventName.METADATA_PROVIDER_RESULT,
            stage = DiagnosticStage.READ,
            outcome = when (reason) {
                "failed" -> DiagnosticOutcome.FAILED
                "disabled", "empty", "reading_staff_disabled", "reading_staff_missing" -> DiagnosticOutcome.EMPTY
                "reading_staff_timeout" -> DiagnosticOutcome.TIMEOUT
                else -> DiagnosticOutcome.REJECTED
            },
            attributes = mapOf(
                DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(provider),
                DiagnosticAttribute.METADATA_REJECTION_REASON to DiagnosticAttributeValue.Text(reason),
            ),
        )
    }

    private suspend fun MetadataProvider.fetch(
        identity: ExternalIdentity,
        verifiedIds: Map<String, Set<String>>,
        onTransportFailure: () -> Unit = {},
        onIdentityRejection: () -> Unit = {},
        onRejected: (String) -> Unit = {},
    ): Candidate? {
        val result = try {
            getDetails(identity.externalId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
        val error = result.exceptionOrNull()
        if (error is CancellationException || error is Error) throw error
        if (error != null) {
            onTransportFailure()
            onRejected("failed")
            return null
        }
        val item = result.getOrNull() ?: run {
            onRejected("empty")
            return null
        }
        // Never stamp the requested identity onto a detail response for a
        // different work. Unknown crosswalks are not new canonical identities.
        if (item.provider != integrationId.value || item.providerId != identity.externalId) {
            onIdentityRejection()
            onRejected("owner_mismatch")
            return null
        }
        val safeIds = item.safeExternalIdsOrNull()
        val conflictingMapping = safeIds?.any { (provider, id) ->
            verifiedIds[provider]?.let { it.size != 1 || id !in it } == true
        } == true
        if (safeIds == null || conflictingMapping) {
            onIdentityRejection()
            onRejected("crosswalk_conflict")
            return null
        }
        return Candidate(
            providerId = integrationId,
            externalId = identity.externalId,
            item = item,
        )
    }

    private fun <T> select(
        candidates: List<Candidate>,
        capability: IntegrationCapability,
        precedence: List<String>,
        value: (CatalogItem) -> T?,
    ): ProvenancedMetadata<T>? {
        val ordered = candidates.sortedWith(
            compareBy<Candidate>(
                { candidate ->
                    precedence.indexOf(candidate.providerId.value)
                        .takeIf { index -> index >= 0 }
                        ?: Int.MAX_VALUE
                },
                { candidate -> candidate.providerId.value },
                Candidate::externalId,
            ),
        )
        for (candidate in ordered) {
            if (!registry.isGlobalCapabilityActive(candidate.providerId, capability)) continue
            val resolved = value(candidate.item) ?: continue
            val attribution = registry.manifests()
                .firstOrNull { it.integrationId == candidate.providerId }
                ?.policyFor(capability)
                ?.attribution
            return ProvenancedMetadata(
                value = resolved,
                providerId = candidate.providerId,
                externalId = candidate.externalId,
                attribution = attribution,
            )
        }
        return null
    }

    private suspend fun resolveRatings(
        candidates: List<Candidate>,
        identities: List<ExternalIdentity>,
        trace: DiagnosticTrace,
        configurationFingerprint: String,
        publicationOrigins: Set<String>,
        onTransportFailure: (IntegrationId) -> Unit = {},
    ): List<ProvenancedMetadata<ResolvedRating>> = coroutineScope {
        val exactRatings = selectRatings(candidates)
        exactRatings.forEach { rating ->
            trace.child().event(
                subsystem = DiagnosticSubsystem.METADATA,
                name = DiagnosticEventName.RATING_PROVIDER_RESULT,
                stage = DiagnosticStage.READ,
                outcome = DiagnosticOutcome.SUCCEEDED,
                attributes = mapOf(
                    DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(rating.providerId.value),
                    DiagnosticAttribute.IDENTITY_VERIFIED to DiagnosticAttributeValue.Flag(true),
                    DiagnosticAttribute.RATING_PRESENT to DiagnosticAttributeValue.Flag(true),
                ),
            )
        }
        val existingProviderIds = exactRatings.map { it.providerId.value }.toSet()
        val knownIds = identities.groupBy(ExternalIdentity::provider)
            .mapValues { (_, entries) -> entries.map(ExternalIdentity::externalId).distinct().singleOrNull() }
        val conflictingPublishedIds = publishedRatingMappings(candidates).filterValues { it.size > 1 }.keys
        val originConflict = publicationOrigins.size > 1
        val seed = if (originConflict) {
            null
        } else {
            buildRatingSeed(candidates, identities.filter { knownIds[it.provider] != null })?.let { seed ->
                seed.copy(country = publicationOrigins.singleOrNull() ?: seed.country)
            }
        }

        val supplemental = registry.ratingsProviders()
            .filter { provider ->
                provider.integrationId.value !in existingProviderIds &&
                    registry.isGlobalCapabilityActive(provider.integrationId, IntegrationCapability.RATINGS)
            }
            .map { provider ->
                async {
                    val owner = provider.integrationId.value
                    val knownId = knownIds[owner]
                    if (owner in knownIds && knownId == null) return@async null
                    if (knownId == null && owner in conflictingPublishedIds) return@async null
                    // A verified native ID is enough for a direct rating lookup even
                    // if no metadata provider is enabled or its detail request failed.
                    val transferred = if (!originConflict && knownIds.values.none { it == null }) {
                        ratingEnrichmentCache?.corroboratedFor(
                            identities = knownIds.mapValues { requireNotNull(it.value) },
                            providerId = owner,
                            configurationFingerprint = configurationFingerprint,
                            publicationOrigin = seed?.knownCatalogOriginCode(),
                        )
                    } else {
                        null
                    }
                    val result = if (transferred != null) {
                        Result.success(transferred)
                    } else {
                        val ratingSeed = seed ?: knownId?.let {
                            CatalogItem(provider = owner, providerId = it, title = "")
                        } ?: return@async null
                        try {
                            ratingEnrichmentCache?.ratingFor(
                                item = ratingSeed,
                                provider = provider,
                                configurationFingerprint = configurationFingerprint,
                            ) ?: provider.ratingFor(ratingSeed)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                    }
                    val error = result.exceptionOrNull()
                    if (error is CancellationException || error is Error) throw error
                    if (error != null) onTransportFailure(provider.integrationId)
                    val match = result.getOrNull()?.takeIf { match ->
                        match.rating.providerId == owner && match.externalId.isNotBlank() &&
                            (knownId == null || (match.verifiedIdentity && match.externalId == knownId))
                    }
                    trace.child().event(
                        subsystem = DiagnosticSubsystem.METADATA,
                        name = DiagnosticEventName.RATING_PROVIDER_RESULT,
                        stage = DiagnosticStage.MATCH,
                        outcome = when {
                            result.isFailure -> DiagnosticOutcome.FAILED
                            match == null -> DiagnosticOutcome.EMPTY
                            else -> DiagnosticOutcome.SUCCEEDED
                        },
                        severity = if (result.isFailure) {
                            DiagnosticSeverity.WARN
                        } else {
                            DiagnosticSeverity.INFO
                        },
                        attributes = mapOf(
                            DiagnosticAttribute.PROVIDER_ID to
                                DiagnosticAttributeValue.Text(provider.integrationId.value),
                            DiagnosticAttribute.IDENTITY_VERIFIED to
                                DiagnosticAttributeValue.Flag(match?.verifiedIdentity == true),
                            DiagnosticAttribute.RATING_PRESENT to
                                DiagnosticAttributeValue.Flag(match != null),
                        ),
                    )
                    match?.let { match ->
                        val attribution = registry.manifests()
                            .firstOrNull { it.integrationId == provider.integrationId }
                            ?.policyFor(IntegrationCapability.RATINGS)
                            ?.attribution
                        ProvenancedMetadata(
                            value = ResolvedRating(
                                value = match.rating.value,
                                maxValue = match.rating.scaleMax,
                                voteCount = match.rating.voteCount,
                                identityEvidence = match.identityEvidence,
                            ),
                            providerId = provider.integrationId,
                            externalId = match.externalId,
                            attribution = attribution,
                        )
                    }
                }
            }
            .awaitAll()
            .filterNotNull()

        (exactRatings + supplemental)
            .distinctBy { it.providerId }
            .sortedWith(
                compareBy<ProvenancedMetadata<ResolvedRating>>(
                    { rating ->
                        RATINGS_PRECEDENCE.indexOf(rating.providerId.value)
                            .takeIf { index -> index >= 0 }
                            ?: Int.MAX_VALUE
                    },
                    { rating -> rating.providerId.value },
                ),
            )
    }

    private fun ResolvedMetadata.contributingProviders(): Set<IntegrationId> = buildSet {
        listOf(
            title, synopsis, artworkUrl, status, format, editorialChapterCount,
            authors, artists, genres, tags, startDate, endDate, editorialVolumeCount,
        ).forEach { field -> field?.let { add(it.providerId) } }
        ratings.forEach { add(it.providerId) }
        ratingDetails?.let { add(it.providerId) }
    }

    // Unknown crosswalks remain claims, not verified identities. Never let
    // provider iteration order choose between contradictory published IDs.
    private fun publishedRatingMappings(candidates: List<Candidate>): Map<String, Set<String>> =
        candidates.flatMap { it.item.externalIds.entries }
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .groupBy({ it.key }, { it.value })
            .mapValues { (_, ids) -> ids.toSet() }

    private fun buildRatingSeed(
        candidates: List<Candidate>,
        identities: List<ExternalIdentity>,
    ): CatalogItem? {
        val ordered = candidates.sortedWith(
            compareBy<Candidate>(
                { candidate ->
                    RATINGS_PRECEDENCE.indexOf(candidate.providerId.value)
                        .takeIf { index -> index >= 0 }
                        ?: Int.MAX_VALUE
                },
                { candidate -> candidate.providerId.value },
            ),
        )
        val base = ordered.firstOrNull()?.item ?: return null
        val titles = buildMap {
            ordered.forEach { candidate ->
                put("${candidate.providerId.value}:primary", candidate.item.title)
                candidate.item.titles.forEach { (key, value) ->
                    put("${candidate.providerId.value}:$key", value)
                }
            }
        }
        val externalIds = buildMap {
            publishedRatingMappings(ordered).forEach { (provider, ids) ->
                ids.singleOrNull()?.let { put(provider, it) }
            }
            identities.forEach { identity ->
                put(identity.provider, identity.externalId)
            }
        }
        val authors = ordered.flatMap { it.item.authors }.filter(String::isNotBlank).distinct()
        val artists = ordered.flatMap { it.item.artists }.filter(String::isNotBlank).distinct()
        val startDate = ordered.firstNotNullOfOrNull { it.item.startDate?.takeIf(String::isNotBlank) }
        val endDate = ordered.firstNotNullOfOrNull { it.item.endDate?.takeIf(String::isNotBlank) }
        val format = ordered
            .map { it.item.format }
            .firstOrNull { it != CatalogItemFormat.UNKNOWN }
            ?: CatalogItemFormat.UNKNOWN

        return base.copy(
            titles = titles,
            externalIds = externalIds,
            authors = authors,
            artists = artists,
            startDate = startDate,
            endDate = endDate,
            format = format,
            country = ordered.firstNotNullOfOrNull { it.item.knownCatalogOriginCode() } ?: base.country,
        )
    }

    private fun selectRatings(
        candidates: List<Candidate>,
    ): List<ProvenancedMetadata<ResolvedRating>> {
        val ordered = candidates.sortedWith(
            compareBy<Candidate>(
                { candidate ->
                    RATINGS_PRECEDENCE.indexOf(candidate.providerId.value)
                        .takeIf { index -> index >= 0 }
                        ?: Int.MAX_VALUE
                },
                { candidate -> candidate.providerId.value },
                Candidate::externalId,
            ),
        )

        return ordered
            .asSequence()
            .filter { candidate ->
                registry.isGlobalCapabilityActive(
                    candidate.providerId,
                    IntegrationCapability.RATINGS,
                )
            }
            .mapNotNull { candidate ->
                // The primary score is a presentation convenience, not the owner's rating.
                // Select only the native owner's verified observation from the full score list.
                val score = (candidate.item.scores + listOfNotNull(candidate.item.score))
                    .firstOrNull {
                        it.provider == candidate.providerId.value &&
                            it.identityEvidence == RatingIdentityEvidence.VERIFIED
                    } ?: return@mapNotNull null
                val attribution = registry.manifests()
                    .firstOrNull { it.integrationId == candidate.providerId }
                    ?.policyFor(IntegrationCapability.RATINGS)
                    ?.attribution
                ProvenancedMetadata(
                    value = ResolvedRating(
                        value = score.value,
                        maxValue = score.maxValue,
                        voteCount = score.voteCount,
                        identityEvidence = score.identityEvidence,
                    ),
                    providerId = candidate.providerId,
                    externalId = candidate.externalId,
                    attribution = attribution,
                )
            }
            .distinctBy { it.providerId }
            .toList()
    }

    private data class Candidate(
        val providerId: IntegrationId,
        val externalId: String,
        val item: CatalogItem,
    )

    private companion object {
        const val READING_IDENTITY_PROVIDER_TIMEOUT_MILLIS = 6_000L
        const val DEFAULT_METADATA_TTL_MILLIS = 15 * 60 * 1000L
        val METADATA_CAPABILITIES = listOf(
            IntegrationCapability.METADATA_BASIC,
            IntegrationCapability.METADATA_ARTWORK,
            IntegrationCapability.METADATA_EDITORIAL,
            IntegrationCapability.METADATA_STAFF,
            IntegrationCapability.RATINGS,
        )

        val BASIC_PRECEDENCE = listOf("mangaupdates", "kitsu", "mal", "bangumi")
        val SYNOPSIS_PRECEDENCE = listOf("mangaupdates", "kitsu", "mal", "bangumi")
        val ARTWORK_PRECEDENCE = listOf("kitsu", "mal", "mangaupdates", "bangumi")
        val EDITORIAL_PRECEDENCE = listOf("mangaupdates", "mal", "kitsu", "bangumi")
        val STAFF_PRECEDENCE = listOf("mangaupdates", "mal", "kitsu", "bangumi")
        val RATINGS_PRECEDENCE = listOf("mal", "kitsu", "mangaupdates", "bangumi", "shikimori", "hikka")
    }
}
