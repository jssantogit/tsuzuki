package tachiyomi.domain.tsuzuki.catalog.diagnostics

import kotlinx.coroutines.TimeoutCancellationException
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException

/** Records only allowlisted counts and process-session pseudonyms for catalog diagnostics. */
fun Throwable.toCatalogDiagnosticOutcome(): DiagnosticOutcome = when (this) {
    is TimeoutCancellationException, is TimeoutException, is SocketTimeoutException -> DiagnosticOutcome.TIMEOUT
    is CancellationException -> DiagnosticOutcome.CANCELLED
    else -> DiagnosticOutcome.FAILED
}

fun DiagnosticTrace.recordCatalogProviderSet(
    providerIds: List<String>,
    stage: DiagnosticStage,
    selectedProviderIds: Set<String> = providerIds.toSet(),
) {
    val distinct = providerIds.filter(String::isNotBlank).distinct()
    val selected = selectedProviderIds.intersect(distinct.toSet())
    if (distinct.isEmpty()) {
        child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_PROVIDER_SELECTED,
            stage = stage,
            outcome = DiagnosticOutcome.NO_PREFERRED_SOURCES,
            attributes = mapOf(
                DiagnosticAttribute.SOURCE_COUNT to DiagnosticAttributeValue.Number(0),
                DiagnosticAttribute.TARGET_SOURCE_COUNT to DiagnosticAttributeValue.Number(0),
            ),
        )
        return
    }
    distinct.forEachIndexed { index, providerId ->
        child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_PROVIDER_SELECTED,
            stage = stage,
            outcome = if (providerId in selected) {
                DiagnosticOutcome.ACCEPTED
            } else {
                DiagnosticOutcome.SKIPPED
            },
            attributes = mapOf(
                DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(providerId),
                DiagnosticAttribute.CANDIDATE_INDEX to DiagnosticAttributeValue.Number(index + 1L),
                DiagnosticAttribute.SOURCE_COUNT to DiagnosticAttributeValue.Number(distinct.size.toLong()),
                DiagnosticAttribute.TARGET_SOURCE_COUNT to DiagnosticAttributeValue.Number(selected.size.toLong()),
            ),
        )
    }
}

fun DiagnosticTrace.recordCatalogProviderResult(
    providerId: String,
    stage: DiagnosticStage,
    outcome: DiagnosticOutcome,
    candidateCount: Int,
    durationMillis: Long? = null,
    queryIndex: Int? = null,
) {
    child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.CATALOG_PROVIDER_RESULT,
        stage = stage,
        outcome = outcome,
        durationMillis = durationMillis,
        attributes = buildMap {
            put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(providerId))
            put(
                DiagnosticAttribute.CANDIDATE_COUNT,
                DiagnosticAttributeValue.Number(candidateCount.coerceAtLeast(0).toLong()),
            )
            queryIndex?.let { put(DiagnosticAttribute.QUERY_INDEX, DiagnosticAttributeValue.Number(it.toLong())) }
        },
    )
}

fun DiagnosticTrace.recordCatalogProjection(
    recorder: StructuredDiagnosticRecorder,
    inputItems: List<CatalogItem>,
    projection: CatalogPresentationProjection,
    stage: DiagnosticStage,
) {
    val suppressedCount = (inputItems.size - projection.items.size).coerceAtLeast(0)
    child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.CATALOG_PRESENTATION_PROJECTED,
        stage = stage,
        outcome = DiagnosticOutcome.SUCCEEDED,
        attributes = mapOf(
            DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(inputItems.size.toLong()),
            DiagnosticAttribute.ACCEPTED_COUNT to DiagnosticAttributeValue.Number(projection.items.size.toLong()),
            DiagnosticAttribute.REJECTED_COUNT to DiagnosticAttributeValue.Number(suppressedCount.toLong()),
        ),
    )
    if (!recorder.detailedCaptureActive) return

    inputItems.forEach { item ->
        recordCatalogItemSnapshot(
            this,
            recorder,
            item,
            stage,
            DiagnosticEventName.CATALOG_ITEM_SNAPSHOT,
            DiagnosticOutcome.CANDIDATES,
        )
    }

    val groupedRepresentatives = projection.groups.map {
        it.representative.provider to it.representative.providerId
    }.toSet()
    val groupedMembers = projection.groups.flatMap { group ->
        listOf(group.representative) + group.suppressed
    }.map { it.provider to it.providerId }.toSet()

    projection.groups.forEach { group ->
        val representative = group.representative
        val representativeRef = recorder.catalogItemReference(representative.provider, representative.providerId)
        val groupSize = group.suppressed.size + 1
        recordProjectionMember(
            trace = this,
            recorder = recorder,
            member = representative,
            representativeRef = representativeRef,
            groupSize = groupSize,
            stage = stage,
            outcome = DiagnosticOutcome.ACCEPTED,
            droppedSourceCount = 0,
            droppedVerifiedCount = 0,
            droppedCorroboratedCount = 0,
            droppedTsuzukiRating = false,
        )
        group.suppressed.forEach { suppressed ->
            // The suppressed row's evidence is not merged into the representative. Count it even
            // when the same provider also appears on the representative: two native rows can
            // carry different scores from that provider, and provider presence alone cannot prove
            // that the suppressed row's evidence survived projection. This is a row-level loss metric,
            // not a provider-set difference.
            val evidenceRetained = (suppressed.provider to suppressed.providerId) in
                group.suppressedEvidenceRetained
            val suppressedSources = ratingProviderIds(suppressed)
            val suppressedScores = effectiveScores(suppressed)
            val droppedSourceCount = if (evidenceRetained) 0 else suppressedSources.size
            val droppedVerified = if (evidenceRetained) {
                0
            } else {
                suppressedScores.count {
                    it.identityEvidence == RatingIdentityEvidence.VERIFIED
                }
            }
            val droppedCorroborated = if (evidenceRetained) {
                0
            } else {
                suppressedScores.count {
                    it.identityEvidence == RatingIdentityEvidence.CORROBORATED_RATING_ONLY
                }
            }
            val droppedTsuzukiRating = suppressed.tsuzukiRating != null
            recordProjectionMember(
                trace = this,
                recorder = recorder,
                member = suppressed,
                representativeRef = representativeRef,
                groupSize = groupSize,
                stage = stage,
                outcome = DiagnosticOutcome.REJECTED,
                droppedSourceCount = droppedSourceCount,
                droppedVerifiedCount = droppedVerified,
                droppedCorroboratedCount = droppedCorroborated,
                droppedTsuzukiRating = droppedTsuzukiRating,
            )
        }
    }

    projection.items
        .filterNot { item -> (item.provider to item.providerId) in groupedRepresentatives }
        .forEach { item ->
            if ((item.provider to item.providerId) !in groupedMembers) {
                recordProjectionMember(
                    trace = this,
                    recorder = recorder,
                    member = item,
                    representativeRef = recorder.catalogItemReference(item.provider, item.providerId),
                    groupSize = 1,
                    stage = stage,
                    outcome = DiagnosticOutcome.ACCEPTED,
                    droppedSourceCount = 0,
                    droppedVerifiedCount = 0,
                    droppedCorroboratedCount = 0,
                    droppedTsuzukiRating = false,
                )
            }
        }
}

fun DiagnosticTrace.recordCatalogRenderReady(
    recorder: StructuredDiagnosticRecorder,
    items: List<CatalogItem>,
) {
    val scoredItems = items.count { effectiveScores(it).isNotEmpty() }
    val aggregateItems = items.count { it.tsuzukiRating != null }
    child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.CATALOG_RENDER_READY,
        stage = DiagnosticStage.RENDER,
        outcome = DiagnosticOutcome.READY,
        attributes = mapOf(
            DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(items.size.toLong()),
            DiagnosticAttribute.RATING_PRESENT to DiagnosticAttributeValue.Flag(scoredItems > 0),
            DiagnosticAttribute.RATING_SOURCE_COUNT to
                DiagnosticAttributeValue.Number(items.sumOf { effectiveScores(it).size }.toLong()),
            DiagnosticAttribute.TSUZUKI_RATING_PRESENT to DiagnosticAttributeValue.Flag(aggregateItems > 0),
            DiagnosticAttribute.TSUZUKI_RATING_SOURCE_COUNT to
                DiagnosticAttributeValue.Number(items.sumOf { it.tsuzukiRating?.sourceCount ?: 0 }.toLong()),
        ),
    )
    if (recorder.detailedCaptureActive) {
        items.forEach { item ->
            recordCatalogItemSnapshot(
                this,
                recorder,
                item,
                DiagnosticStage.RENDER,
                DiagnosticEventName.CATALOG_RENDER_READY,
                DiagnosticOutcome.READY,
                includeIdentityLinks = false,
            )
        }
    }
}

private fun recordProjectionMember(
    trace: DiagnosticTrace,
    recorder: StructuredDiagnosticRecorder,
    member: CatalogItem,
    representativeRef: String?,
    groupSize: Int,
    stage: DiagnosticStage,
    outcome: DiagnosticOutcome,
    droppedSourceCount: Int,
    droppedVerifiedCount: Int,
    droppedCorroboratedCount: Int,
    droppedTsuzukiRating: Boolean,
) {
    val memberRef = recorder.catalogItemReference(member.provider, member.providerId) ?: return
    val evidenceDropped = droppedSourceCount > 0 || droppedTsuzukiRating
    val attributes = buildMap {
        put(DiagnosticAttribute.CATALOG_ITEM_REF, DiagnosticAttributeValue.Text(memberRef))
        representativeRef?.let {
            put(DiagnosticAttribute.REPRESENTATIVE_ITEM_REF, DiagnosticAttributeValue.Text(it))
        }
        put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(member.provider))
        put(DiagnosticAttribute.CANDIDATE_COUNT, DiagnosticAttributeValue.Number(groupSize.toLong()))
        put(DiagnosticAttribute.RATING_EVIDENCE_DROPPED, DiagnosticAttributeValue.Flag(evidenceDropped))
        put(
            DiagnosticAttribute.DROPPED_RATING_SOURCE_COUNT,
            DiagnosticAttributeValue.Number(droppedSourceCount.toLong()),
        )
        put(
            DiagnosticAttribute.DROPPED_VERIFIED_SOURCE_COUNT,
            DiagnosticAttributeValue.Number(droppedVerifiedCount.toLong()),
        )
        put(
            DiagnosticAttribute.DROPPED_CORROBORATED_SOURCE_COUNT,
            DiagnosticAttributeValue.Number(droppedCorroboratedCount.toLong()),
        )
        put(DiagnosticAttribute.DROPPED_TSUZUKI_RATING_PRESENT, DiagnosticAttributeValue.Flag(droppedTsuzukiRating))
        putAll(ratingAttributes(member))
    }
    trace.child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.CATALOG_PROJECTION_MEMBER,
        stage = stage,
        outcome = outcome,
        attributes = attributes,
    )
}

private fun recordCatalogItemSnapshot(
    trace: DiagnosticTrace,
    recorder: StructuredDiagnosticRecorder,
    item: CatalogItem,
    stage: DiagnosticStage,
    name: DiagnosticEventName,
    outcome: DiagnosticOutcome,
    includeIdentityLinks: Boolean = true,
) {
    val itemRef = recorder.catalogItemReference(item.provider, item.providerId) ?: return
    val attributes = buildMap {
        put(DiagnosticAttribute.CATALOG_ITEM_REF, DiagnosticAttributeValue.Text(itemRef))
        put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(item.provider))
        put(DiagnosticAttribute.EXTERNAL_ID_COUNT, DiagnosticAttributeValue.Number(item.externalIds.size.toLong()))
        put(DiagnosticAttribute.IDENTITY_CONFLICT, DiagnosticAttributeValue.Flag(item.hasIdentityConflict))
        putAll(ratingAttributes(item))
        if (recorder.detailedCaptureActive) {
            put(DiagnosticAttribute.CATALOG_TITLE, DiagnosticAttributeValue.Text(item.title.take(256)))
            put(DiagnosticAttribute.CREATOR_COUNT, DiagnosticAttributeValue.Number(item.authors.size.toLong()))
            put(DiagnosticAttribute.ARTIST_COUNT, DiagnosticAttributeValue.Number(item.artists.size.toLong()))
            putAll(diagnosticRatingValues(item))
        }
    }
    trace.child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = name,
        stage = stage,
        outcome = outcome,
        attributes = attributes,
    )
    if (includeIdentityLinks) {
        item.externalIds.forEach { (providerId, externalId) ->
            val identityRef = recorder.catalogIdentityReference(providerId, externalId) ?: return@forEach
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.CATALOG_IDENTITY_LINK,
                stage = stage,
                outcome = DiagnosticOutcome.ACCEPTED,
                attributes = mapOf(
                    DiagnosticAttribute.CATALOG_ITEM_REF to DiagnosticAttributeValue.Text(itemRef),
                    DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(providerId),
                    DiagnosticAttribute.CATALOG_IDENTITY_REF to DiagnosticAttributeValue.Text(identityRef),
                ),
            )
        }
    }
}

private fun ratingAttributes(item: CatalogItem): Map<DiagnosticAttribute, DiagnosticAttributeValue> {
    val scores = effectiveScores(item)
    val aggregateSources = item.tsuzukiRating?.sources.orEmpty()
    return mapOf(
        DiagnosticAttribute.RATING_PRESENT to DiagnosticAttributeValue.Flag(scores.isNotEmpty()),
        DiagnosticAttribute.RATING_SOURCE_COUNT to DiagnosticAttributeValue.Number(scores.size.toLong()),
        DiagnosticAttribute.RATING_VERIFIED_SOURCE_COUNT to DiagnosticAttributeValue.Number(
            scores.count { it.identityEvidence == RatingIdentityEvidence.VERIFIED }.toLong(),
        ),
        DiagnosticAttribute.RATING_CORROBORATED_SOURCE_COUNT to DiagnosticAttributeValue.Number(
            scores.count { it.identityEvidence == RatingIdentityEvidence.CORROBORATED_RATING_ONLY }.toLong(),
        ),
        DiagnosticAttribute.TSUZUKI_RATING_PRESENT to DiagnosticAttributeValue.Flag(item.tsuzukiRating != null),
        DiagnosticAttribute.TSUZUKI_RATING_SOURCE_COUNT to
            DiagnosticAttributeValue.Number(aggregateSources.size.toLong()),
    )
}

private fun ratingProviderIds(item: CatalogItem): Set<String> = buildSet {
    effectiveScores(item).forEach { add(it.provider) }
    item.tsuzukiRating?.sources.orEmpty().forEach { add(it.providerId) }
}

private fun effectiveScores(item: CatalogItem): List<CatalogScore> =
    item.scores.ifEmpty { listOfNotNull(item.score) }

/** Detailed capture only; normalized score in 0..10000, with evidence class per integration. */
internal fun diagnosticRatingValues(item: CatalogItem): Map<DiagnosticAttribute, DiagnosticAttributeValue> =
    diagnosticRatingValues(effectiveScores(item), item.tsuzukiRating)

internal fun diagnosticRatingValues(
    ratings: List<CatalogScore>,
    aggregate: TsuzukiRating?,
): Map<DiagnosticAttribute, DiagnosticAttributeValue> = buildMap {
    val scores = ratings.take(12).mapNotNull { score ->
        val value = diagnosticRatingPermyriad(score.value, score.maxValue) ?: return@mapNotNull null
        if (!score.provider.matches(Regex("[a-zA-Z0-9_.-]{1,64}"))) return@mapNotNull null
        val evidence = if (score.identityEvidence == RatingIdentityEvidence.VERIFIED) "v" else "c"
        "${score.provider}:$value:$evidence"
    }
    val bounded = buildString {
        for (score in scores) {
            if (length + score.length + 1 > 512) break
            if (isNotEmpty()) append(';')
            append(score)
        }
    }
    if (bounded.isNotBlank()) {
        put(DiagnosticAttribute.CATALOG_RATING_VALUES, DiagnosticAttributeValue.Text(bounded))
    }
    aggregate?.let { rating ->
        diagnosticRatingPermyriad(rating.value, rating.maxValue)?.let {
            put(DiagnosticAttribute.TSUZUKI_RATING_PERMYRIAD, DiagnosticAttributeValue.Number(it))
        }
    }
}

internal fun diagnosticRatingPermyriad(value: Double, max: Double): Long? =
    if (value.isFinite() && max.isFinite() && max > 0 && value in 0.0..max) {
        kotlin.math.round(value / max * 10_000).toLong()
    } else {
        null
    }
