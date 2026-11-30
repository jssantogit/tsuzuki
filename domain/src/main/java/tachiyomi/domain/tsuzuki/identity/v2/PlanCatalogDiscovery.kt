package tachiyomi.domain.tsuzuki.identity.v2

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import java.text.Normalizer
import java.util.Locale

/**
 * Retrieval-only expansion. Titles come from verified detail records, not
 * guessed romanizations or names authored by the resolver. No identity
 * relation, credit completeness, edition or chapter proof is created here.
 */
class PlanCatalogDiscovery {
    fun execute(original: String, capture: CatalogEvidenceCapture): List<String> {
        require(original.isNotBlank() && original.length <= 256)
        val complete = capture.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val verified = capture.reports.flatMap { it.verifiedDetails }.toSet()
        val seeds = capture.replay.works.filter {
            it.ref in verified && it.ref.provider in complete && it.state == ObservationState.COMPLETE
        }
        if (seeds.isEmpty()) return listOf(original)
        // Multiple competing records from any provider cannot supply an
        // adaptive hint. A lone record is a discovery seed, not an oracle.
        if (seeds.groupBy { it.ref.provider }.values.any { it.size > 1 }) return listOf(original)
        val formats = seeds.map { it.format }.filter { it != WorkFormat.UNKNOWN }.distinct()
        if (formats.size > 1) return listOf(original)
        val known = linkedSetOf(key(original))
        val candidates = seeds.flatMap { work ->
            work.nativeTitles.sorted().map { 0 to it } + work.titles.sorted().map { 1 to it }
        }.distinct().sortedWith(compareBy({ it.first }, { key(it.second) }, { it.second }))
        return listOf(original) + candidates.mapNotNull { (_, title) ->
            title.takeIf { it.isNotBlank() && it.length <= 256 && known.add(key(it)) }
        }.take(2)
    }

    private fun key(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
            .replace(Regex("""\s+"""), " ")
}

/**
 * One additional bounded discovery round, sharing successful exact requests.
 * Incomplete acquisition remains incomplete; the V1 tape is not rewritten.
 */
class CaptureAdaptiveCatalogEvidence(
    private val registry: tachiyomi.domain.tsuzuki.integration.IntegrationRegistry,
    private val clock: () -> Long,
) {
    suspend fun execute(title: String, format: CatalogItemFormat): PairedCatalogCapture {
        val session = SharedCatalogAcquisition.open(registry)
        val providers = session.searchProviders().map { it.integrationId.value }.toSet()
        val v1 = RecordV1CatalogTape(session).execute(title, format)
        val collector = CaptureCanonicalCatalogEvidence(session, clock)
        val first = collector.execute(listOf(title), providers, format)
        val hints = PlanCatalogDiscovery().execute(title, first)
        val v2 = if (hints.size == 1) first else collector.execute(hints, providers, format)
        return PairedCatalogCapture(
            title = title,
            format = format.name,
            v1 = v1,
            v2 = v2,
            acquisition = session.report(),
        )
    }
}
