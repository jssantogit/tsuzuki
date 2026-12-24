package eu.kanade.tachiyomi.provider.runtime

import tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialFailure
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialJsError
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialScriptFrom
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialStrategy
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaFireMaterialTrigger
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
        scriptFound?.let { put("mangafire_material_script_found", DiagnosticAttributeValue.Flag(it)) }
        scriptStatus?.takeIf { it in 100..599 }?.let {
            put("mangafire_material_script_status", DiagnosticAttributeValue.Number(it.toLong()))
        }
        scriptBytes?.takeIf { it in 0..2_000_000L }?.let {
            put("mangafire_material_script_bytes", DiagnosticAttributeValue.Number(it))
        }
        pageFinished?.let { put("mangafire_material_page_finished", DiagnosticAttributeValue.Flag(it)) }
        importKeyCalls?.takeIf { it in 0..1_000 }?.let {
            put("mangafire_material_import_key_calls", DiagnosticAttributeValue.Number(it.toLong()))
        }
        bridgeReceived?.let { put("mangafire_material_bridge_received", DiagnosticAttributeValue.Flag(it)) }
        bridgeFn?.let { put("mangafire_material_bridge_fn", DiagnosticAttributeValue.Flag(it)) }
        jsError?.let {
            put(
                "mangafire_material_js_error",
                DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialJsError.valueOf(it.name)),
            )
        }
        strategy?.let {
            put(
                "mangafire_material_strategy",
                DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialStrategy.valueOf(it.name)),
            )
        }
        subtle?.let { put("mangafire_material_subtle", DiagnosticAttributeValue.Flag(it)) }
        hmac?.let { put("mangafire_material_hmac", DiagnosticAttributeValue.Flag(it)) }
        aes?.let { put("mangafire_material_aes", DiagnosticAttributeValue.Flag(it)) }
        prefix?.let { put("mangafire_material_prefix", DiagnosticAttributeValue.Flag(it)) }
        trigger?.let {
            put(
                "mangafire_material_trigger",
                DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialTrigger.valueOf(it.name)),
            )
        }
        scriptFrom?.let {
            put(
                "mangafire_material_script_from",
                DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialScriptFrom.valueOf(it.name)),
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
