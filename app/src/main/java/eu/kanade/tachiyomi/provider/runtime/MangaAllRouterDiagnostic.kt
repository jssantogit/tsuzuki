package eu.kanade.tachiyomi.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import java.util.UUID

private const val PREFIX = "mangaall_router_v1:"
private val sources = setOf(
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
)
private val keys = setOf(
    "stage",
    "source",
    "language",
    "outcome",
    "received",
    "matched",
    "primaryExact",
    "aliasExact",
    "qualifiedMatch",
    "detailVerified",
    "detailFailed",
    "detailUnverified",
    "authorPresent",
    "rejectedDetailVerified",
    "rejectedDetailFailed",
    "rejectedDetailUnverified",
    "rejectedAliasPresent",
    "rejectedPrefixUnqualified",
    "rejectedContainsNotPrefix",
    "rejectedTokenOverlapOnly",
    "rejectedNoUsableTitle",
    "rejectedNoTokenOverlap",
    "filtered",
    "published",
    "duplicates",
    "deferred",
    "terminal",
    "elapsedMs",
    "resumed",
    "code",
    "httpStatus",
    "pageFailureStage",
)

/** Untrusted script telemetry: reject unknown keys/values and export only bounded, closed counters. */
internal fun decodeMangaAllRouterDiagnostic(
    providerId: String,
    invocationId: String,
    message: String,
    sessionId: String,
    timestampMillis: Long,
): StructuredDiagnosticEvent? {
    if (providerId != "app.tsuzuki.mangaall" || !message.startsWith(PREFIX) || message.length > 1024) return null
    return runCatching {
        val row = Json.parseToJsonElement(message.removePrefix(PREFIX)) as? JsonObject ?: return null
        require(row.keys.all { it in keys })
        fun text(key: String): String? {
            val value = row[key] ?: return null
            if (value == JsonNull) return null
            require(value is JsonPrimitive && value.isString)
            return value.content
        }

        fun number(key: String, max: Long): Long? {
            val value = row[key] ?: return null
            if (value == JsonNull) return null
            require(value is JsonPrimitive && !value.isString)
            return requireNotNull(value.longOrNull).also { require(it in 0..max) }
        }

        fun flag(key: String): Boolean? {
            val value = row[key] ?: return null
            require(value is JsonPrimitive && !value.isString)
            return requireNotNull(value.booleanOrNull)
        }
        val source = requireNotNull(text("source")).also { require(it in sources) }
        val stage = when (text("stage")) {
            "lookup" -> DiagnosticStage.LOOKUP
            "chapters" -> DiagnosticStage.READ
            "pages" -> DiagnosticStage.READER
            else -> error("unknown stage")
        }
        val kind = text("outcome")
        val outcome = when (kind) {
            "started" -> DiagnosticOutcome.STARTED
            "received" -> DiagnosticOutcome.SUCCEEDED
            "published" -> DiagnosticOutcome.ACCEPTED
            "failed" -> DiagnosticOutcome.FAILED
            "unsupported_language", "not_reading_ready" -> DiagnosticOutcome.SKIPPED
            else -> error("unknown outcome")
        }
        val language = text("language")?.also { require(it in setOf("en", "pt-br", "pt", "es")) }
        val received = number("received", 16_000)
        val matched = number("matched", 16_000)
        val matchBreakdown = listOf(
            number("primaryExact", 16_000),
            number("aliasExact", 16_000),
            number("qualifiedMatch", 16_000),
        )
        val detailBreakdown = listOf(
            number("detailVerified", 16_000),
            number("detailFailed", 16_000),
            number("detailUnverified", 16_000),
        )
        val authorPresent = number("authorPresent", 16_000)
        if (matchBreakdown.any { it != null } || detailBreakdown.any { it != null } || authorPresent != null) {
            require(stage == DiagnosticStage.LOOKUP && kind == "received")
            require(matched != null && received != null && matched <= received)
            require(matchBreakdown.all { it != null } && matchBreakdown.filterNotNull().sum() == matched)
            require(detailBreakdown.all { it != null } && detailBreakdown.filterNotNull().sum() == matched)
            require(authorPresent != null && authorPresent <= matched)
        }
        val filtered = number("filtered", 16_000)
        val rejectedDetails = listOf(
            number("rejectedDetailVerified", 16_000),
            number("rejectedDetailFailed", 16_000),
            number("rejectedDetailUnverified", 16_000),
        )
        val rejectedAliases = number("rejectedAliasPresent", 16_000)
        val rejectedTitleBreakdown = listOf(
            number("rejectedPrefixUnqualified", 16_000),
            number("rejectedContainsNotPrefix", 16_000),
            number("rejectedTokenOverlapOnly", 16_000),
            number("rejectedNoUsableTitle", 16_000),
            number("rejectedNoTokenOverlap", 16_000),
        )
        if (rejectedDetails.any { it != null } || rejectedAliases != null) {
            require(stage == DiagnosticStage.LOOKUP && kind == "received")
            require(received != null && matched != null && filtered != null && received == matched + filtered)
            require(rejectedDetails.all { it != null } && rejectedDetails.filterNotNull().sum() == filtered)
            require(rejectedAliases != null && rejectedAliases <= filtered)
        }
        if (rejectedTitleBreakdown.any { it != null }) {
            require(stage == DiagnosticStage.LOOKUP && kind == "received")
            require(received != null && matched != null && filtered != null && received == matched + filtered)
            require(
                rejectedTitleBreakdown.all { it != null } &&
                    rejectedTitleBreakdown.filterNotNull().sum() == filtered,
            )
        }
        val published = number("published", 16_000)
        val duplicates = number("duplicates", 16_000)
        val deferred = number("deferred", 16_000)
        val terminal = flag("terminal")
        val resumed = flag("resumed")
        val elapsed = number("elapsedMs", 86_400_000)
        val code = text("code")?.also {
            require(it in setOf("CHALLENGE_BLOCKED", "HTTP_ERROR", "INVALID_RESPONSE", "UNCLASSIFIED_ERROR"))
        }
        val status = number("httpStatus", 599)?.also { require(it >= 100) }
        val skippedReason = when (kind) {
            "not_reading_ready" -> {
                require(stage == DiagnosticStage.LOOKUP && source in setOf("kagane", "comick", "comikey"))
                require(row.keys.all { it in setOf("stage", "source", "language", "outcome") })
                "NOT_READING_READY"
            }
            "unsupported_language" -> "UNSUPPORTED_LANGUAGE"
            else -> null
        }
        val pageFailure = text("pageFailureStage")?.let {
            require(source == "mangadex" && stage == DiagnosticStage.READER && outcome == DiagnosticOutcome.FAILED)
            DiagnosticProviderPageFailureStage.valueOf(it)
        }
        StructuredDiagnosticEvent(
            timestampMillis = timestampMillis,
            severity = if (outcome == DiagnosticOutcome.FAILED) DiagnosticSeverity.WARN else DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.MANGAALL_ROUTER_PROGRESS,
            sessionId = sessionId,
            operationId = mangaAllInvocationDiagnosticId(invocationId),
            stage = stage,
            outcome = outcome,
            durationMillis = elapsed,
            attributes = buildMap {
                put("provider_id", DiagnosticAttributeValue.Text(providerId))
                put(
                    "mangaall_network_source",
                    DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.valueOf(source.uppercase())),
                )
                language?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                received?.let { put("candidate_count", DiagnosticAttributeValue.Number(it)) }
                matched?.let { put("router_matched_count", DiagnosticAttributeValue.Number(it)) }
                matchBreakdown[0]?.let { put("router_primary_exact_count", DiagnosticAttributeValue.Number(it)) }
                matchBreakdown[1]?.let { put("router_alias_exact_count", DiagnosticAttributeValue.Number(it)) }
                matchBreakdown[2]?.let { put("router_qualified_match_count", DiagnosticAttributeValue.Number(it)) }
                detailBreakdown[0]?.let { put("router_detail_verified_count", DiagnosticAttributeValue.Number(it)) }
                detailBreakdown[1]?.let { put("router_detail_failed_count", DiagnosticAttributeValue.Number(it)) }
                detailBreakdown[2]?.let { put("router_detail_unverified_count", DiagnosticAttributeValue.Number(it)) }
                authorPresent?.let { put("router_author_present_count", DiagnosticAttributeValue.Number(it)) }
                filtered?.let { put("rejected_count", DiagnosticAttributeValue.Number(it)) }
                rejectedDetails[0]?.let {
                    put("router_rejected_detail_verified_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedDetails[1]?.let {
                    put("router_rejected_detail_failed_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedDetails[2]?.let {
                    put("router_rejected_detail_unverified_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedAliases?.let { put("router_rejected_alias_present_count", DiagnosticAttributeValue.Number(it)) }
                rejectedTitleBreakdown[0]?.let {
                    put("router_rejected_prefix_unqualified_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedTitleBreakdown[1]?.let {
                    put("router_rejected_contains_not_prefix_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedTitleBreakdown[2]?.let {
                    put("router_rejected_token_overlap_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedTitleBreakdown[3]?.let {
                    put("router_rejected_no_usable_title_count", DiagnosticAttributeValue.Number(it))
                }
                rejectedTitleBreakdown[4]?.let {
                    put("router_rejected_no_token_overlap_count", DiagnosticAttributeValue.Number(it))
                }
                published?.let { put("router_published_count", DiagnosticAttributeValue.Number(it)) }
                duplicates?.let { put("router_duplicate_count", DiagnosticAttributeValue.Number(it)) }
                deferred?.let { put("router_deferred_count", DiagnosticAttributeValue.Number(it)) }
                terminal?.let { put("completed", DiagnosticAttributeValue.Flag(it)) }
                resumed?.let { put("router_resumed", DiagnosticAttributeValue.Flag(it)) }
                (skippedReason ?: code)?.let { put("provider_error_code", DiagnosticAttributeValue.Text(it)) }
                status?.let { put("http_status", DiagnosticAttributeValue.Number(it)) }
                pageFailure?.let { put("provider_page_failure_stage", DiagnosticAttributeValue.Code(it)) }
            },
        )
    }.getOrNull()
}

/** Same opaque operation ID for Host invocation markers and validated script telemetry. */
internal fun mangaAllInvocationDiagnosticId(invocationId: String): String =
    UUID.nameUUIDFromBytes(("mangaall:" + invocationId).encodeToByteArray()).toString()
