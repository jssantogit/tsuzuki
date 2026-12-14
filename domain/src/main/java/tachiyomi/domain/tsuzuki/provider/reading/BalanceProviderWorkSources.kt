package tachiyomi.domain.tsuzuki.provider.reading

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Round-robin only among already corroborated source families. This affects
 * collection order, never identity, binding selection or Reader authority.
 */
internal fun balanceWorkSources(
    sources: List<ProviderWorkSourceAssessment>,
    sourceFamily: (ProviderBindingRef) -> String? = MangaAllReadingIdentity::sourceId,
    startFamilyIndex: Int = 0,
): List<ProviderWorkSourceAssessment> {
    val familyBuckets = sources.distinctBy { it.ref }.groupBy { source ->
        sourceFamily(source.ref) ?: source.ref.providerId.value
    }.values.toList()
    val offset = if (familyBuckets.isEmpty()) 0 else Math.floorMod(startFamilyIndex, familyBuckets.size)
    val families = familyBuckets.drop(offset) + familyBuckets.take(offset)
    return buildList {
        val count = families.maxOfOrNull { it.size } ?: 0
        for (index in 0 until count) {
            families.forEach { family -> family.getOrNull(index)?.let(::add) }
        }
    }
}

/**
 * Rotate the first family across refresh epochs so a slow first lane does not
 * repeatedly receive the earliest share of the bounded collection deadline.
 * The seed changes only ordering; it never changes source trust or eligibility.
 */
internal fun sourceFamilyRotationIndex(
    canonicalTitleId: String,
    sources: List<ProviderWorkSourceAssessment>,
    rotationEpoch: Long,
    sourceFamily: (ProviderBindingRef) -> String? = MangaAllReadingIdentity::sourceId,
): Int {
    val familyCount = sources.distinctBy { it.ref }
        .map { source -> sourceFamily(source.ref) ?: source.ref.providerId.value }
        .distinct()
        .size
    if (familyCount <= 1) return 0
    return Math.floorMod(canonicalTitleId.hashCode().toLong() + rotationEpoch, familyCount.toLong()).toInt()
}

/**
 * Spend a bounded alternative budget without allowing duplicate HIDs from one
 * family to consume slots still needed by another eligible source family.
 */
internal fun reserveSourceFamilySlots(
    sources: List<ProviderWorkSourceAssessment>,
    attempted: Set<ProviderBindingRef>,
    preferredFamily: String?,
    supportedFamilies: Set<String>,
    limit: Int,
    sourceFamily: (ProviderBindingRef) -> String? = MangaAllReadingIdentity::sourceId,
    startFamilyIndex: Int = 0,
): List<ProviderWorkSourceAssessment> {
    require(limit >= 0)
    val visited = attempted.mapNotNull(sourceFamily).toMutableSet()
    preferredFamily?.let(visited::add)
    val selected = mutableListOf<ProviderWorkSourceAssessment>()
    val ordered = balanceWorkSources(sources, sourceFamily, startFamilyIndex).filterNot { it.ref in attempted }
    for (source in ordered) {
        val family = sourceFamily(source.ref) ?: continue
        if (family !in supportedFamilies || family in visited) continue
        if (attempted.size + selected.size >= limit) break
        selected += source
        visited += family
    }
    for (source in ordered) {
        val family = sourceFamily(source.ref) ?: continue
        if (family !in supportedFamilies || source in selected) continue
        val reserved = (supportedFamilies - visited).size
        if (attempted.size + selected.size + reserved >= limit) break
        selected += source
    }
    return selected
}

/** Structural classification for research scheduling only. Never a Reader grant. */
internal fun plannedMangaAllSourceFamily(ref: ProviderBindingRef): String? {
    if (ref.providerId.value != "app.tsuzuki.mangaall") return null
    val prefix = ref.externalWorkId.substringBefore(':', missingDelimiterValue = "")
    val local = ref.externalWorkId.substringAfter(':', missingDelimiterValue = "")
    return prefix.takeIf { it in PLANNED_MANGAALL_FAMILIES && local.isNotBlank() }
}

internal val PLANNED_MANGAALL_FAMILIES = setOf(
    "mangadex",
    "mangadot",
    "mangafire",
    "comick",
    "mangaball",
    "atsumaru",
    "kagane",
    "onisaga",
    "webcomics",
    "comikey",
    "webtoon",
)

/**
 * Bound in-flight alternative-source collections independently from lookup.
 * Legacy callers use one lane; expanded sources may use two. Cancellation
 * propagates to every queued/in-flight child, so no late evidence can escape
 * the caller's refresh deadline.
 */
internal suspend fun <T> collectSourceLanes(
    sources: List<T>,
    parallelism: Int,
    collect: suspend (T) -> Unit,
) {
    require(parallelism > 0)
    val gate = Semaphore(parallelism)
    coroutineScope {
        sources.map { source ->
            async(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit { collect(source) }
            }
        }.awaitAll()
    }
}
