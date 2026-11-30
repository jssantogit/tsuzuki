package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry

@Serializable
data class SupplementalDiscoveryPlan(
    val originalSha256: String,
    val originalTitle: String,
    val queries: List<String>,
    val providers: Set<String>,
) {
    init {
        require(originalSha256.matches(Regex("[0-9a-f]{64}")))
        require(originalTitle.isNotBlank() && originalTitle.length <= 256)
        require(queries.size <= 2 && queries.distinct().size == queries.size)
        require(queries.all { it.isNotBlank() && it.length <= 256 && it != originalTitle })
        require(providers.size <= 10)
        require(providers.all { it.matches(Regex("[a-z][a-z0-9.-]{0,127}")) })
        require(providers.none { it.startsWith("app.tsuzuki.mangaall") })
    }
}

/** No new identity or approval: the original acquisition is immutable. */
@Serializable
data class SupplementalDiscoveryCapture(
    val plan: SupplementalDiscoveryPlan,
    val capture: CatalogEvidenceCapture,
) {
    init {
        require(capture.reports.map { it.query }.toSet() == plan.queries.toSet())
        require(capture.reports.map { it.provider }.toSet() == plan.providers)
        require(capture.reports.size == plan.queries.size * plan.providers.size)
    }
}

class PlanSupplementalDiscovery {
    fun execute(bytes: ByteArray, expectedSha256: String): SupplementalDiscoveryPlan {
        require(bytes.size in 1..4_000_000)
        require(EvaluateCatalogReplay.sha256(bytes) == expectedSha256)
        val original = Json.decodeFromString<PairedCatalogCapture>(
            bytes.decodeToString(throwOnInvalidSequence = true),
        )
        val capture = original.v2
        val queries = PlanCatalogDiscovery().execute(original.title, capture).drop(1)
        val providers = capture.reports.groupBy { it.provider }.filterValues { reports ->
            reports.any { it.state != CatalogCaptureState.COMPLETE } ||
                reports.all { it.verifiedDetails.isEmpty() }
        }.keys
        return SupplementalDiscoveryPlan(expectedSha256, original.title, queries, providers)
    }
}

/**
 * Acquire only additional titles, and only for catalogs that were incomplete
 * or yielded no verified detail. Keep the first capture and its V1 tape
 * untouched. A new complete search does not repair an earlier partial one.
 */
class CaptureSupplementalDiscovery(
    private val registry: IntegrationRegistry,
    private val clock: () -> Long,
) {
    suspend fun execute(bytes: ByteArray, expectedSha256: String): SupplementalDiscoveryCapture? {
        val plan = PlanSupplementalDiscovery().execute(bytes, expectedSha256)
        if (plan.queries.isEmpty() || plan.providers.isEmpty()) return null
        val original = Json.decodeFromString<PairedCatalogCapture>(
            bytes.decodeToString(throwOnInvalidSequence = true),
        )
        val capture = CaptureCanonicalCatalogEvidence(registry, clock).execute(
            plan.queries,
            plan.providers,
            CatalogItemFormat.valueOf(original.format),
        )
        return SupplementalDiscoveryCapture(plan, capture)
    }
}
