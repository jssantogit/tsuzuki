package eu.kanade.tachiyomi.provider.runtime

import tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialFailure
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent

/**
 * Content-free MangaFire material telemetry for an active detailed capture.
 * Keys, cookies, URLs and exception text never enter structured history.
 */
internal fun MangaFireV2MaterialDiagnostic.toStructuredDiagnosticEvent(
    sessionId: String,
    timestampMillis: Long,
): StructuredDiagnosticEvent {
    val attributes = buildMap<String, DiagnosticAttributeValue> {
        put("provider_id", DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"))
        put(
            "mangafire_material_source",
            DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialSource.valueOf(source.name)),
        )
        put(
            "mangafire_material_stage",
            DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialStage.valueOf(stage.name)),
        )
        failure?.let {
            put(
                "mangafire_material_failure",
                DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialFailure.valueOf(it.name)),
            )
        }
    }
    return StructuredDiagnosticEvent(
        timestampMillis = timestampMillis.coerceAtLeast(0),
        severity = if (phase == MangaFireV2MaterialDiagnostic.Phase.FAILED) {
            DiagnosticSeverity.WARN
        } else {
            DiagnosticSeverity.DEBUG
        },
        subsystem = DiagnosticSubsystem.NETWORK,
        name = DiagnosticEventName.MANGAFIRE_V2_MATERIAL,
        sessionId = sessionId,
        operationId = null,
        stage = DiagnosticStage.READ,
        outcome = when (phase) {
            MangaFireV2MaterialDiagnostic.Phase.STARTED -> DiagnosticOutcome.STARTED
            MangaFireV2MaterialDiagnostic.Phase.SUCCEEDED -> DiagnosticOutcome.SUCCEEDED
            MangaFireV2MaterialDiagnostic.Phase.FAILED -> DiagnosticOutcome.FAILED
        },
        durationMillis = durationMs.coerceIn(0, 86_400_000),
        attributes = attributes,
    )
}
