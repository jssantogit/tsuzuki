package tachiyomi.domain.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class StructuredDiagnosticEventTest {

    @Test
    fun `Webcomics HTTP shapes are retained only for the matching operation and observed success`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_HTTP_REQUEST,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "13d6049a-67ab-4ef2-8d5d-253015ca9372",
            stage = DiagnosticStage.READ,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "mangaall_network_source" to DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.WEBCOMICS),
                "provider_http_operation" to DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.INVENTORY),
                "http_status" to DiagnosticAttributeValue.Number(200),
                "webcomics_response_shape" to DiagnosticAttributeValue.Code(
                    DiagnosticWebcomicsResponseShape.INVENTORY_IMPLICIT_TERMINAL,
                ),
            ),
        )
        fun shape(event: StructuredDiagnosticEvent) = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
            .attributes[DiagnosticAttribute.WEBCOMICS_RESPONSE_SHAPE]

        shape(event) shouldBe DiagnosticAttributeValue.Code(
            DiagnosticWebcomicsResponseShape.INVENTORY_IMPLICIT_TERMINAL,
        )
        val wrong = event.copy(
            attributes = event.attributes + (
                "provider_http_operation" to DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.DETAIL)
                ),
        )
        shape(wrong) shouldBe null
        shape(event.copy(outcome = DiagnosticOutcome.FAILED)) shouldBe null
        val common = DiagnosticAttributeValue.Code(DiagnosticWebcomicsResponseShape.INVALID_JSON)
        shape(wrong.copy(attributes = wrong.attributes + ("webcomics_response_shape" to common))) shouldBe common
    }

    @Test
    fun `native page structure diagnostics are bounded and scoped to MangaDot chapter reads`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "13d6049a-67ab-4ef2-8d5d-253015ca9372",
            stage = DiagnosticStage.READ,
            outcome = DiagnosticOutcome.PARTIAL,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "mangaall_network_source" to DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGADOT),
                "provider_page_unknown_identity_count" to DiagnosticAttributeValue.Number(125),
                "provider_page_native_title_blocks_number_count" to DiagnosticAttributeValue.Number(10),
                "provider_page_low_confidence_count" to DiagnosticAttributeValue.Number(0),
                "provider_page_hint_conflict_count" to DiagnosticAttributeValue.Number(256),
                "provider_page_unsafe_shape_count" to DiagnosticAttributeValue.Number(257),
                "provider_page_missing_number_count" to DiagnosticAttributeValue.Number(-1),
                "provider_page_volume_count" to DiagnosticAttributeValue.Text("private label"),
                "raw_label" to DiagnosticAttributeValue.Text("private label"),
            ),
        )
        val expected = setOf(
            DiagnosticAttribute.PROVIDER_PAGE_UNKNOWN_IDENTITY_COUNT,
            DiagnosticAttribute.PROVIDER_PAGE_NATIVE_TITLE_BLOCKS_NUMBER_COUNT,
            DiagnosticAttribute.PROVIDER_PAGE_LOW_CONFIDENCE_COUNT,
            DiagnosticAttribute.PROVIDER_PAGE_HINT_CONFLICT_COUNT,
        )
        fun counts(event: StructuredDiagnosticEvent) =
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes.keys
                .filter { it.name.startsWith("PROVIDER_PAGE_") }.toSet()

        counts(event) shouldBe expected
        counts(event.copy(name = DiagnosticEventName.PROVIDER_READING_CANDIDATE)) shouldBe emptySet()
        counts(event.copy(stage = DiagnosticStage.LOOKUP)) shouldBe emptySet()
        counts(
            event.copy(
                attributes = event.attributes + (
                    "mangaall_network_source" to
                        DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGAFIRE)
                    ),
            ),
        ) shouldBe emptySet()
    }

    @Test
    fun `canonical author bootstrap diagnostics preserve closed state but not author names or forged codes`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_READING_EVIDENCE,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.SUMMARY,
            outcome = DiagnosticOutcome.STARTED,
            attributes = mapOf(
                "provider_canonical_author_state" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderCanonicalAuthorState.VERIFIED_FETCHED,
                ),
                "canonical_author" to DiagnosticAttributeValue.Text("private author name"),
                "provider_canonical_author_state_injected" to
                    DiagnosticAttributeValue.Text("Bearer private secret"),
            ),
        )

        requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_CANONICAL_AUTHOR_STATE to DiagnosticAttributeValue.Code(
                DiagnosticProviderCanonicalAuthorState.VERIFIED_FETCHED,
            ),
        )
        val wrongType = event.copy(
            attributes = mapOf(
                "provider_canonical_author_state" to DiagnosticAttributeValue.Text("VERIFIED_FETCHED"),
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongType)).attributes shouldBe emptyMap()
    }

    @Test
    fun `MangaAll Reader source click keeps typed failure stage and drops unsafe payload`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.WARN,
            subsystem = DiagnosticSubsystem.READER,
            name = DiagnosticEventName.READER_SOURCE_SELECTED,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "13d6049a-67ab-4ef2-8d5d-253015ca9372",
            workflow = DiagnosticWorkflow.READER_SOURCE_SWITCH,
            stage = DiagnosticStage.READER,
            outcome = DiagnosticOutcome.TYPED_FAILURE,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "language" to DiagnosticAttributeValue.Text("en"),
                "mangaall_network_source" to DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGAFIRE),
                "provider_error_code" to DiagnosticAttributeValue.Text("SOURCE_READ_ERROR"),
                "provider_page_failure_stage" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderPageFailureStage.CHAPTER_DETAIL_REQUEST_FAILED,
                ),
                "provider_retryable" to DiagnosticAttributeValue.Flag(false),
                "raw_response" to DiagnosticAttributeValue.Text("Authorization: bearer secret"),
                "provider_page_failure_stage_injected" to DiagnosticAttributeValue.Text("HTTP 403 - secret"),
            ),
        )
        val actual = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes
        actual shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
            DiagnosticAttribute.LANGUAGE to DiagnosticAttributeValue.Text("en"),
            DiagnosticAttribute.MANGAALL_NETWORK_SOURCE to DiagnosticAttributeValue.Code(
                DiagnosticMangaAllNetworkSource.MANGAFIRE,
            ),
            DiagnosticAttribute.PROVIDER_ERROR_CODE to DiagnosticAttributeValue.Text("SOURCE_READ_ERROR"),
            DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE to DiagnosticAttributeValue.Code(
                DiagnosticProviderPageFailureStage.CHAPTER_DETAIL_REQUEST_FAILED,
            ),
            DiagnosticAttribute.PROVIDER_RETRYABLE to DiagnosticAttributeValue.Flag(false),
        )
    }

    @Test
    fun `UI stall events preserve duration but never accept free form stack or URL`() {
        val attributes = mapOf(
            "untrusted_stack_trace" to DiagnosticAttributeValue.Text("Authorization: secret"),
            "request_url" to DiagnosticAttributeValue.Text("https://example.invalid/?token=secret"),
        )
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.WARN,
            subsystem = DiagnosticSubsystem.APP,
            name = DiagnosticEventName.APP_FRAME_STALL,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.RENDER,
            outcome = DiagnosticOutcome.PARTIAL,
            durationMillis = 420L,
            attributes = attributes,
        )
        val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.durationMillis shouldBe 420L
        sanitized.attributes shouldBe emptyMap()
    }

    @Test
    fun `Provider malformed reply diagnostic keeps closed stage and drops untrusted exception data`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.LOOKUP,
            outcome = DiagnosticOutcome.FAILED,
            attributes = mapOf(
                "provider_malformed_stage" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderMalformedResultStage.SCHEMA_DECODE,
                ),
                "untrusted_json" to DiagnosticAttributeValue.Text("token=secret"),
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes shouldBe
            mapOf(
                DiagnosticAttribute.PROVIDER_MALFORMED_STAGE to DiagnosticAttributeValue.Code(
                    DiagnosticProviderMalformedResultStage.SCHEMA_DECODE,
                ),
            )
    }

    @Test
    fun `canonical refresh phases accept typed causes and reject arbitrary strings`() {
        fun attributes(values: Map<String, DiagnosticAttributeValue>) =
            requireNotNull(
                StructuredDiagnosticSanitizer.sanitize(
                    StructuredDiagnosticEvent(
                        timestampMillis = 1_790_755_200_000L,
                        severity = DiagnosticSeverity.DEBUG,
                        subsystem = DiagnosticSubsystem.CHAPTER,
                        name = DiagnosticEventName.CHAPTER_RECONCILE_PHASE,
                        sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                        operationId = null,
                        stage = DiagnosticStage.RECONCILE,
                        outcome = DiagnosticOutcome.SUCCEEDED,
                        durationMillis = 82L,
                        attributes = values,
                    ),
                ),
            ).attributes

        attributes(
            mapOf(
                "chapter_reconcile_phase" to DiagnosticAttributeValue.Code(
                    DiagnosticChapterReconcilePhase.DELTA_WRITE,
                ),
                "chapter_ui_phase" to DiagnosticAttributeValue.Code(DiagnosticChapterUiPhase.ROWS_BUILD),
                "item_count" to DiagnosticAttributeValue.Number(2231),
            ),
        ) shouldBe mapOf(
            DiagnosticAttribute.CHAPTER_RECONCILE_PHASE to DiagnosticAttributeValue.Code(
                DiagnosticChapterReconcilePhase.DELTA_WRITE,
            ),
            DiagnosticAttribute.CHAPTER_UI_PHASE to DiagnosticAttributeValue.Code(
                DiagnosticChapterUiPhase.ROWS_BUILD,
            ),
            DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(2231),
        )
        attributes(
            mapOf("chapter_reconcile_phase" to DiagnosticAttributeValue.Text("DELTA_WRITE; cookie=secret")),
        ) shouldBe emptyMap()
    }

    @Test
    fun `isolated runtime phases remain closed and cannot accept arbitrary source diagnostics`() {
        fun sanitize(attributes: Map<String, DiagnosticAttributeValue>) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000,
                severity = DiagnosticSeverity.DEBUG,
                subsystem = DiagnosticSubsystem.NETWORK,
                name = DiagnosticEventName.PROVIDER_RUNTIME_STAGE,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.BINDING,
                outcome = DiagnosticOutcome.REUSED,
                attributes = attributes,
            ),
        )?.attributes.orEmpty()

        sanitize(
            mapOf(
                "provider_runtime_phase" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderRuntimePhase.BIND_REUSED,
                ),
            ),
        ) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_RUNTIME_PHASE to DiagnosticAttributeValue.Code(
                DiagnosticProviderRuntimePhase.BIND_REUSED,
            ),
        )

        sanitize(
            mapOf(
                "provider_runtime_phase" to DiagnosticAttributeValue.Text("BIND_REUSED; cookie=secret"),
                "request_url" to DiagnosticAttributeValue.Text("https://example.org/?token=secret"),
            ),
        ) shouldBe emptyMap()
    }

    @Test
    fun `Reader empty source audit keeps only closed causes and bounded counts`() {
        fun sanitize(values: Map<String, DiagnosticAttributeValue>) =
            StructuredDiagnosticSanitizer.sanitize(
                StructuredDiagnosticEvent(
                    timestampMillis = 1_790_755_200_000L,
                    severity = DiagnosticSeverity.INFO,
                    subsystem = DiagnosticSubsystem.CONTENT,
                    name = DiagnosticEventName.CONTENT_BINDING_LOOKUP,
                    sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                    operationId = null,
                    stage = DiagnosticStage.BINDING,
                    outcome = DiagnosticOutcome.EMPTY,
                    attributes = values,
                ),
            )?.attributes.orEmpty()

        val expectedReason = DiagnosticAttributeValue.Code(
            DiagnosticProviderReaderNoMatchReason.NO_MATCHING_SOURCE_CHAPTER,
        )
        sanitize(
            mapOf(
                "provider_reader_no_match_reason" to expectedReason,
                "provider_reader_eligible_source_count" to DiagnosticAttributeValue.Number(1),
                "provider_reader_observed_evidence_count" to DiagnosticAttributeValue.Number(1250),
                "provider_reader_matching_number_count" to DiagnosticAttributeValue.Number(0),
                "provider_reader_mapped_evidence_count" to DiagnosticAttributeValue.Number(0),
                "provider_reader_eligible_mapped_count" to DiagnosticAttributeValue.Number(0),
            ),
        ) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_READER_NO_MATCH_REASON to expectedReason,
            DiagnosticAttribute.PROVIDER_READER_ELIGIBLE_SOURCE_COUNT to DiagnosticAttributeValue.Number(1),
            DiagnosticAttribute.PROVIDER_READER_OBSERVED_EVIDENCE_COUNT to DiagnosticAttributeValue.Number(1250),
            DiagnosticAttribute.PROVIDER_READER_MATCHING_NUMBER_COUNT to DiagnosticAttributeValue.Number(0),
            DiagnosticAttribute.PROVIDER_READER_MAPPED_EVIDENCE_COUNT to DiagnosticAttributeValue.Number(0),
            DiagnosticAttribute.PROVIDER_READER_ELIGIBLE_MAPPED_COUNT to DiagnosticAttributeValue.Number(0),
        )
        sanitize(
            mapOf(
                "provider_reader_no_match_reason" to
                    DiagnosticAttributeValue.Text("NO_MATCHING_SOURCE_CHAPTER; bearer secret"),
                "provider_reader_observed_evidence_count" to DiagnosticAttributeValue.Number(-1),
                "provider_reader_matching_number_count" to DiagnosticAttributeValue.Number(2_000_000),
            ),
        ) shouldBe emptyMap()
    }

    @Test
    fun `mapped Reader source exclusion retains only typed source cause`() {
        fun sanitized(value: DiagnosticAttributeValue) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000L,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.CONTENT,
                name = DiagnosticEventName.CONTENT_BINDING_LOOKUP,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.BINDING,
                outcome = DiagnosticOutcome.EMPTY,
                attributes = mapOf(
                    "provider_reader_mapped_source_ineligibility_reason" to value,
                    "provider_work_id" to DiagnosticAttributeValue.Text("mangafire:secret-id"),
                    "reader_url" to DiagnosticAttributeValue.Text("https://example.test/?token=private"),
                ),
            ),
        )?.attributes.orEmpty()

        val reason = DiagnosticAttributeValue.Code(
            DiagnosticProviderReaderMappedSourceIneligibilityReason.FACET_UNAVAILABLE,
        )
        sanitized(reason) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_READER_MAPPED_SOURCE_INELIGIBILITY_REASON to reason,
        )
        sanitized(DiagnosticAttributeValue.Text("FACET_UNAVAILABLE; Authorization: secret")) shouldBe emptyMap()
        sanitized(DiagnosticAttributeValue.Code(DiagnosticProviderReaderNoMatchReason.NO_ELIGIBLE_SOURCE)) shouldBe
            emptyMap()
    }

    @Test
    fun `page-stage diagnostics keep closed values and reject source-authored content`() {
        fun attributes(value: DiagnosticAttributeValue) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000L,
                severity = DiagnosticSeverity.WARN,
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_PAGES_READY,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.READER,
                outcome = DiagnosticOutcome.TYPED_FAILURE,
                attributes = mapOf("provider_page_failure_stage" to value),
            ),
        )?.attributes.orEmpty()

        val stage = DiagnosticAttributeValue.Code(
            DiagnosticProviderPageFailureStage.AT_HOME_REQUEST_FAILED,
        )
        attributes(stage) shouldBe mapOf(DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE to stage)
        attributes(DiagnosticAttributeValue.Text("AT_HOME_REQUEST_FAILED; token=private")) shouldBe emptyMap()
        attributes(DiagnosticAttributeValue.Code(DiagnosticProviderReaderNoMatchReason.NO_PROVIDER_EVIDENCE)) shouldBe
            emptyMap()
    }

    @Test
    fun `missing mapped Provider family accepts only a known closed code`() {
        fun sanitize(value: DiagnosticAttributeValue) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000L,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.CONTENT,
                name = DiagnosticEventName.CONTENT_BINDING_LOOKUP,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.BINDING,
                outcome = DiagnosticOutcome.EMPTY,
                attributes = mapOf("provider_reader_mapped_missing_provider_family" to value),
            ),
        )?.attributes.orEmpty()

        val family = DiagnosticAttributeValue.Code(
            DiagnosticProviderReaderMappedMissingProviderFamily.LEGACY_MANGADEX_ADAPTER,
        )
        sanitize(family) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_READER_MAPPED_MISSING_PROVIDER_FAMILY to family,
        )
        sanitize(DiagnosticAttributeValue.Text("app.tsuzuki.mangaall.mangadex; secret")) shouldBe emptyMap()
        sanitize(DiagnosticAttributeValue.Code(DiagnosticProviderReaderNoMatchReason.NO_PROVIDER_EVIDENCE)) shouldBe
            emptyMap()
    }

    @Test
    fun `Reader identity rejection reason is a closed diagnostic code`() {
        fun audited(value: DiagnosticAttributeValue) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000L,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.CONTENT,
                name = DiagnosticEventName.CONTENT_BINDING_LOOKUP,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.BINDING,
                outcome = DiagnosticOutcome.EMPTY,
                attributes = mapOf("provider_reader_identity_rejection_reason" to value),
            ),
        )?.attributes.orEmpty()

        val reason = DiagnosticAttributeValue.Code(
            DiagnosticProviderReaderIdentityRejectionReason.CANONICAL_VOLUME_CONFLICT,
        )
        audited(reason) shouldBe mapOf(DiagnosticAttribute.PROVIDER_READER_IDENTITY_REJECTION_REASON to reason)
        val conflictingChapter = DiagnosticAttributeValue.Code(
            DiagnosticProviderReaderIdentityRejectionReason.CONFLICTING_CHAPTER_MARKERS,
        )
        audited(conflictingChapter) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_READER_IDENTITY_REJECTION_REASON to conflictingChapter,
        )
        audited(DiagnosticAttributeValue.Text("unverified text")) shouldBe emptyMap()
        audited(DiagnosticAttributeValue.Code(DiagnosticProviderReaderNoMatchReason.IDENTITY_REJECTED)) shouldBe
            emptyMap()
    }

    @Test
    fun `selected Reader source metadata accepts only numbers and closed flags`() {
        fun attributes(raw: Map<String, DiagnosticAttributeValue>) =
            StructuredDiagnosticSanitizer.sanitize(
                StructuredDiagnosticEvent(
                    timestampMillis = 1_790_755_200_000L,
                    severity = DiagnosticSeverity.INFO,
                    subsystem = DiagnosticSubsystem.READER,
                    name = DiagnosticEventName.READER_SOURCE_SELECTED,
                    sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                    operationId = null,
                    stage = DiagnosticStage.READER,
                    outcome = DiagnosticOutcome.SUCCEEDED,
                    attributes = raw,
                ),
            )?.attributes.orEmpty()

        attributes(
            mapOf(
                "provider_reader_source_number_milli" to DiagnosticAttributeValue.Number(0),
                "provider_reader_source_volume" to DiagnosticAttributeValue.Number(1),
                "provider_reader_label_has_volume_marker" to DiagnosticAttributeValue.Flag(true),
                "provider_reader_title_is_volume_container" to DiagnosticAttributeValue.Flag(false),
                "provider_reader_title_present" to DiagnosticAttributeValue.Flag(true),
            ),
        ) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_READER_SOURCE_NUMBER_MILLI to DiagnosticAttributeValue.Number(0),
            DiagnosticAttribute.PROVIDER_READER_SOURCE_VOLUME to DiagnosticAttributeValue.Number(1),
            DiagnosticAttribute.PROVIDER_READER_LABEL_HAS_VOLUME_MARKER to DiagnosticAttributeValue.Flag(true),
            DiagnosticAttribute.PROVIDER_READER_TITLE_IS_VOLUME_CONTAINER to DiagnosticAttributeValue.Flag(false),
            DiagnosticAttribute.PROVIDER_READER_TITLE_PRESENT to DiagnosticAttributeValue.Flag(true),
        )
        attributes(
            mapOf(
                "provider_reader_source_number_milli" to DiagnosticAttributeValue.Number(-1),
                "provider_reader_source_volume" to DiagnosticAttributeValue.Number(11111),
                "provider_reader_title_present" to DiagnosticAttributeValue.Text("Authorization: secret"),
            ),
        ) shouldBe emptyMap()
    }

    @Test
    fun `Reader detailed capture preserves zero as a number but rejects invalid chapter hints`() {
        fun sanitize(value: DiagnosticAttributeValue) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_SOURCE_SELECTED,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.READER,
                outcome = DiagnosticOutcome.SUCCEEDED,
                attributes = mapOf("canonical_chapter_base_number" to value),
            ),
        )?.attributes.orEmpty()
        sanitize(DiagnosticAttributeValue.Number(0))[DiagnosticAttribute.CANONICAL_CHAPTER_BASE_NUMBER] shouldBe
            DiagnosticAttributeValue.Number(0)
        sanitize(DiagnosticAttributeValue.Number(-1)) shouldBe emptyMap()
        sanitize(DiagnosticAttributeValue.Text("0; Authorization: secret")) shouldBe emptyMap()
    }

    @Test
    fun `Reader chapter diagnostics accept only bounded numeric public source chapter IDs`() {
        fun sanitizeChapter(value: String) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_SOURCE_SELECTED,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.READER,
                outcome = DiagnosticOutcome.SUCCEEDED,
                attributes = mapOf("provider_chapter_id" to DiagnosticAttributeValue.Text(value)),
            ),
        )?.attributes.orEmpty()

        sanitizeChapter("7540238")[DiagnosticAttribute.PROVIDER_CHAPTER_ID] shouldBe
            DiagnosticAttributeValue.Text("7540238")
        listOf("secret:chapter", "https://example.com?token=secret", "12\\nAuthorization: token", "abc", "0".repeat(33))
            .forEach { unsafe -> sanitizeChapter(unsafe) shouldBe emptyMap() }
    }

    @Test
    fun `provider candidate diagnostics accept only public bounded source identifiers`() {
        fun sanitizeCandidate(attributes: Map<String, DiagnosticAttributeValue>) =
            StructuredDiagnosticSanitizer.sanitize(
                StructuredDiagnosticEvent(
                    timestampMillis = 1_790_755_200_000,
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_CANDIDATE,
                    sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                    operationId = null,
                    stage = DiagnosticStage.LOOKUP,
                    outcome = DiagnosticOutcome.REJECTED,
                    attributes = attributes,
                ),
            )?.attributes.orEmpty()

        val safe = sanitizeCandidate(
            mapOf(
                "provider_work_id" to DiagnosticAttributeValue.Text("qnlvj"),
                "provider_work_title" to DiagnosticAttributeValue.Text("Vagabond"),
                "provider_work_url" to DiagnosticAttributeValue.Text("https://mangafire.to/title/qnlvj-vagabond22"),
                "provider_work_chapter_count" to DiagnosticAttributeValue.Number(327),
                "provider_coverage_outcome" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderCoverageOutcome.OBSERVED,
                ),
                "provider_coverage_observed_count" to DiagnosticAttributeValue.Number(101),
                "provider_coverage_has_more" to DiagnosticAttributeValue.Flag(true),
                "chapter_number_min_milli" to DiagnosticAttributeValue.Number(1000),
                "chapter_number_max_milli" to DiagnosticAttributeValue.Number(101000),
                "provider_detail_outcome" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderDetailOutcome.DETAIL_FAILED,
                ),
                "http_status" to DiagnosticAttributeValue.Number(503),
                "provider_candidate_reason" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderCandidateReason.ALIAS_MATCH_BLOCKED,
                ),
            ),
        )
        safe[DiagnosticAttribute.PROVIDER_WORK_ID] shouldBe DiagnosticAttributeValue.Text("qnlvj")
        // MangaAll prefixes real source HIDs. Dropping this field made the A54
        // candidate log unusable for differentiating competing source editions.
        val mangaAllId = sanitizeCandidate(
            mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "provider_work_id" to DiagnosticAttributeValue.Text("mangafire:053"),
            ),
        )
        mangaAllId[DiagnosticAttribute.PROVIDER_WORK_ID] shouldBe
            DiagnosticAttributeValue.Text("mangafire:053")
        listOf(
            "mangafire:053?token=secret",
            "mangafire:https://evil.example",
            "mangafire:053\\nAuthorization: secret",
            "mangafire:" + "x".repeat(81),
            "untrusted:053",
        ).forEach { unsafe ->
            val checked = sanitizeCandidate(
                mapOf(
                    "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                    "provider_work_id" to DiagnosticAttributeValue.Text(unsafe),
                ),
            )
            checked.containsKey(DiagnosticAttribute.PROVIDER_WORK_ID) shouldBe false
        }
        // The same name may not escape through an unrelated Reader event or
        // a different provider, even if its characters otherwise look safe.
        sanitizeCandidate(
            mapOf("provider_work_id" to DiagnosticAttributeValue.Text("mangafire:053")),
        ) shouldBe emptyMap()
        sanitizeCandidate(
            mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.other"),
                "provider_work_id" to DiagnosticAttributeValue.Text("mangafire:053"),
            ),
        )[DiagnosticAttribute.PROVIDER_WORK_ID] shouldBe null

        safe[DiagnosticAttribute.PROVIDER_WORK_TITLE] shouldBe DiagnosticAttributeValue.Text("Vagabond")
        safe[DiagnosticAttribute.PROVIDER_WORK_URL] shouldBe
            DiagnosticAttributeValue.Text("https://mangafire.to/title/qnlvj-vagabond22")
        safe[DiagnosticAttribute.PROVIDER_WORK_CHAPTER_COUNT] shouldBe DiagnosticAttributeValue.Number(327)
        safe[DiagnosticAttribute.PROVIDER_COVERAGE_OUTCOME] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderCoverageOutcome.OBSERVED)
        safe[DiagnosticAttribute.PROVIDER_COVERAGE_OBSERVED_COUNT] shouldBe DiagnosticAttributeValue.Number(101)
        safe[DiagnosticAttribute.PROVIDER_COVERAGE_HAS_MORE] shouldBe DiagnosticAttributeValue.Flag(true)
        safe[DiagnosticAttribute.CHAPTER_NUMBER_MIN_MILLI] shouldBe DiagnosticAttributeValue.Number(1000)
        safe[DiagnosticAttribute.CHAPTER_NUMBER_MAX_MILLI] shouldBe DiagnosticAttributeValue.Number(101000)
        safe[DiagnosticAttribute.PROVIDER_DETAIL_OUTCOME] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderDetailOutcome.DETAIL_FAILED)
        safe[DiagnosticAttribute.HTTP_STATUS] shouldBe DiagnosticAttributeValue.Number(503)

        listOf(
            "https://mangafire.to/title/qnlvj-vagabond22?token=secret",
            "https://user:pass@mangafire.to/title/qnlvj-vagabond22",
            "https://evil.example/title/qnlvj-vagabond22",
            "http://mangafire.to/title/qnlvj-vagabond22",
        ).forEach { unsafe ->
            sanitizeCandidate(
                mapOf("provider_work_url" to DiagnosticAttributeValue.Text(unsafe)),
            ) shouldBe emptyMap()
        }
        sanitizeCandidate(
            mapOf("provider_work_title" to DiagnosticAttributeValue.Text("Bad\nAuthorization: Bearer secret")),
        ) shouldBe emptyMap()
        sanitizeCandidate(
            mapOf(
                "provider_detail_outcome" to DiagnosticAttributeValue.Text("Authorization: Bearer secret"),
                "http_status" to DiagnosticAttributeValue.Number(999),
            ),
        ) shouldBe emptyMap()
    }

    @Test
    fun `sanitizer keeps typed safe fields and drops unknown keys and unsafe values`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000,
            severity = DiagnosticSeverity.WARN,
            subsystem = DiagnosticSubsystem.SOURCE,
            name = DiagnosticEventName.SOURCE_SEARCH_COMPLETED,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "865624e0-50f1-41c9-81eb-9a68fc9e50a4",
            stage = DiagnosticStage.SEARCH,
            outcome = DiagnosticOutcome.FAILED,
            attributes = mapOf(
                "source_id" to DiagnosticAttributeValue.Number(-42),
                "preferred_source_count" to DiagnosticAttributeValue.Number(2),
                "target_source_count" to DiagnosticAttributeValue.Number(1),
                "http_status" to DiagnosticAttributeValue.Number(503),
                "language" to DiagnosticAttributeValue.Text("en-US"),
                "canonical_title_ref" to DiagnosticAttributeValue.Text("0123456789abcdef"),
                "mihon_manga_ref" to DiagnosticAttributeValue.Text("fedcba9876543210"),
                "search_text" to DiagnosticAttributeValue.Text("secret manga title"),
                "api_key" to DiagnosticAttributeValue.Text("sk_test_secret"),
                "extra" to DiagnosticAttributeValue.Text("https://user:pass@example.test/path?token=secret"),
            ),
        )

        val sanitized = StructuredDiagnosticSanitizer.sanitize(event)

        sanitized?.attributes shouldBe mapOf(
            DiagnosticAttribute.SOURCE_ID to DiagnosticAttributeValue.Number(-42),
            DiagnosticAttribute.PREFERRED_SOURCE_COUNT to DiagnosticAttributeValue.Number(2),
            DiagnosticAttribute.TARGET_SOURCE_COUNT to DiagnosticAttributeValue.Number(1),
            DiagnosticAttribute.HTTP_STATUS to DiagnosticAttributeValue.Number(503),
            DiagnosticAttribute.LANGUAGE to DiagnosticAttributeValue.Text("en-US"),
            DiagnosticAttribute.CANONICAL_TITLE_REF to DiagnosticAttributeValue.Text("0123456789abcdef"),
            DiagnosticAttribute.MIHON_MANGA_REF to DiagnosticAttributeValue.Text("fedcba9876543210"),
        )
        sanitized?.attributes.toString().contains("secret") shouldBe false
        sanitized?.attributes.toString().contains("example.test") shouldBe false
        sanitized?.attributes.toString().contains("search_text") shouldBe false
    }

    @Test
    fun `P2P Host traces are bounded and reject unrecognized content identity fields`() {
        val safeLine = "provider_p2p event=METADATA_FAILED opRef=0123456789abcdef " +
            "source=MAGNET failure=METADATA_UNAVAILABLE elapsedMs=30001"

        fun sanitizeLine(line: String) = StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000,
                severity = DiagnosticSeverity.WARN,
                subsystem = DiagnosticSubsystem.CONTENT,
                name = DiagnosticEventName.PROVIDER_P2P_EVENT,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.SUMMARY,
                outcome = DiagnosticOutcome.FAILED,
                attributes = mapOf(
                    "provider_p2p_line" to DiagnosticAttributeValue.Text(line),
                ),
            ),
        )?.attributes

        sanitizeLine(safeLine) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_P2P_LINE to DiagnosticAttributeValue.Text(safeLine),
        )
        listOf(
            safeLine + " filePath=secret.cbz",
            safeLine + " source=https://example.org/?token=secret",
            safeLine + " magnet=magnet:?xt=secret",
            safeLine + "\nAuthorization: Bearer secret",
        ).forEach { unsafe ->
            sanitizeLine(unsafe) shouldBe emptyMap()
        }
    }

    @Test
    fun `sanitizer keeps bounded Tsuzuki Rating composition fields`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.METADATA,
            name = DiagnosticEventName.TSUZUKI_RATING_COMPUTED,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "865624e0-50f1-41c9-81eb-9a68fc9e50a4",
            stage = DiagnosticStage.SUMMARY,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                "rating_source_count" to DiagnosticAttributeValue.Number(6),
                "rating_verified_source_count" to DiagnosticAttributeValue.Number(4),
                "rating_corroborated_source_count" to DiagnosticAttributeValue.Number(2),
                "tsuzuki_rating_present" to DiagnosticAttributeValue.Flag(true),
            ),
        )

        val sanitized = StructuredDiagnosticSanitizer.sanitize(event)

        sanitized?.attributes shouldBe mapOf(
            DiagnosticAttribute.RATING_SOURCE_COUNT to DiagnosticAttributeValue.Number(6),
            DiagnosticAttribute.RATING_VERIFIED_SOURCE_COUNT to DiagnosticAttributeValue.Number(4),
            DiagnosticAttribute.RATING_CORROBORATED_SOURCE_COUNT to DiagnosticAttributeValue.Number(2),
            DiagnosticAttribute.TSUZUKI_RATING_PRESENT to DiagnosticAttributeValue.Flag(true),
        )
    }

    @Test
    fun `sanitizer preserves Provider Reader handoff diagnostics`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.READER,
            name = DiagnosticEventName.READER_PAGES_READY,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "865624e0-50f1-41c9-81eb-9a68fc9e50a4",
            workflowId = "e1bf2346-14d8-4ef6-9f16-c03551f16013",
            workflow = DiagnosticWorkflow.READER_OPEN,
            stage = DiagnosticStage.READER,
            outcome = DiagnosticOutcome.READY,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangafire"),
                "candidate_type" to DiagnosticAttributeValue.Code(DiagnosticCandidateType.PROVIDER),
                "candidate_count" to DiagnosticAttributeValue.Number(1),
                "binding_count" to DiagnosticAttributeValue.Number(1),
                "page_count" to DiagnosticAttributeValue.Number(24),
                "initialized" to DiagnosticAttributeValue.Flag(true),
                "error_category" to DiagnosticAttributeValue.Code(DiagnosticErrorCategory.NETWORK),
            ),
        )

        StructuredDiagnosticSanitizer.sanitize(event)?.attributes shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text("app.tsuzuki.mangafire"),
            DiagnosticAttribute.CANDIDATE_TYPE to DiagnosticAttributeValue.Code(DiagnosticCandidateType.PROVIDER),
            DiagnosticAttribute.CANDIDATE_COUNT to DiagnosticAttributeValue.Number(1),
            DiagnosticAttribute.BINDING_COUNT to DiagnosticAttributeValue.Number(1),
            DiagnosticAttribute.PAGE_COUNT to DiagnosticAttributeValue.Number(24),
            DiagnosticAttribute.INITIALIZED to DiagnosticAttributeValue.Flag(true),
            DiagnosticAttribute.ERROR_CATEGORY to DiagnosticAttributeValue.Code(DiagnosticErrorCategory.NETWORK),
        )
    }

    @Test
    fun `sanitizer rejects secret shaped correlation ids`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.SOURCE,
            name = DiagnosticEventName.SOURCE_RESOLVE_STARTED,
            sessionId = "https://private.example/?token=secret",
            operationId = null,
            stage = DiagnosticStage.RESOLVE,
            outcome = DiagnosticOutcome.STARTED,
            attributes = mapOf(
                "language" to DiagnosticAttributeValue.Text("Bearer top-secret-token"),
            ),
        )

        StructuredDiagnosticSanitizer.sanitize(event) shouldBe null
    }

    @Test
    fun `sanitizer drops secret url token and cookie values under a recognized attribute key`() {
        listOf(
            "https://user:pass@private.example/path?token=secret",
            "Bearer top-secret-token",
            "session=private-cookie",
        ).forEach { unsafeLanguage ->
            val event = StructuredDiagnosticEvent(
                timestampMillis = 1_790_755_200_000,
                severity = DiagnosticSeverity.INFO,
                subsystem = DiagnosticSubsystem.SOURCE,
                name = DiagnosticEventName.SOURCE_RESOLVE_STARTED,
                sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
                operationId = null,
                stage = DiagnosticStage.RESOLVE,
                outcome = DiagnosticOutcome.STARTED,
                attributes = mapOf(
                    "language" to DiagnosticAttributeValue.Text(unsafeLanguage),
                ),
            )

            StructuredDiagnosticSanitizer.sanitize(event)?.attributes shouldBe emptyMap()
        }
    }

    @Test
    fun `sanitizer preserves safe workflow correlation and rejects unsafe provider ids`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.ARTWORK,
            name = DiagnosticEventName.ARTWORK_RESOLVE_STARTED,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "865624e0-50f1-41c9-81eb-9a68fc9e50a4",
            workflowId = "e1bf2346-14d8-4ef6-9f16-c03551f16013",
            parentOperationId = "6a024bea-3d20-4035-9a4f-969237ee67da",
            workflow = DiagnosticWorkflow.ARTWORK_RESOLUTION,
            stage = DiagnosticStage.RESOLVE,
            outcome = DiagnosticOutcome.STARTED,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("kitsu"),
                "request_data_present" to DiagnosticAttributeValue.Flag(true),
                "invariant_code" to DiagnosticAttributeValue.Code(
                    DiagnosticInvariantCode.ARTWORK_LOST_AFTER_RESOLUTION,
                ),
            ),
        )

        val sanitized = StructuredDiagnosticSanitizer.sanitize(event)

        sanitized?.workflowId shouldBe "e1bf2346-14d8-4ef6-9f16-c03551f16013"
        sanitized?.parentOperationId shouldBe "6a024bea-3d20-4035-9a4f-969237ee67da"
        sanitized?.workflow shouldBe DiagnosticWorkflow.ARTWORK_RESOLUTION
        sanitized?.attributes?.get(DiagnosticAttribute.PROVIDER_ID) shouldBe DiagnosticAttributeValue.Text("kitsu")
    }

    @Test
    fun `catalog diagnostics preserve pseudonymous references and bounded rating counts`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_PROJECTION_MEMBER,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = "865624e0-50f1-41c9-81eb-9a68fc9e50a4",
            workflowId = "e1bf2346-14d8-4ef6-9f16-c03551f16013",
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            stage = DiagnosticStage.RECONCILE,
            outcome = DiagnosticOutcome.REJECTED,
            attributes = mapOf(
                "catalog_item_ref" to DiagnosticAttributeValue.Text("a".repeat(32)),
                "catalog_identity_ref" to DiagnosticAttributeValue.Text("b".repeat(32)),
                "representative_item_ref" to DiagnosticAttributeValue.Text("c".repeat(32)),
                "provider_id" to DiagnosticAttributeValue.Text("mal"),
                "external_id_count" to DiagnosticAttributeValue.Number(2L),
                "identity_conflict" to DiagnosticAttributeValue.Flag(true),
                "rating_evidence_dropped" to DiagnosticAttributeValue.Flag(true),
                "dropped_rating_source_count" to DiagnosticAttributeValue.Number(1L),
                "dropped_verified_source_count" to DiagnosticAttributeValue.Number(1L),
                "dropped_corroborated_source_count" to DiagnosticAttributeValue.Number(0L),
                "dropped_tsuzuki_rating_present" to DiagnosticAttributeValue.Flag(false),
                "tsuzuki_rating_source_count" to DiagnosticAttributeValue.Number(2L),
            ),
        )

        val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))

        sanitized.subsystem shouldBe DiagnosticSubsystem.CATALOG
        sanitized.workflow shouldBe DiagnosticWorkflow.CATALOG_SEARCH
        sanitized.attributes[DiagnosticAttribute.CATALOG_ITEM_REF] shouldBe
            DiagnosticAttributeValue.Text("a".repeat(32))
        sanitized.attributes[DiagnosticAttribute.REPRESENTATIVE_ITEM_REF] shouldBe
            DiagnosticAttributeValue.Text("c".repeat(32))
        sanitized.attributes[DiagnosticAttribute.DROPPED_RATING_SOURCE_COUNT] shouldBe
            DiagnosticAttributeValue.Number(1L)
        sanitized.attributes[DiagnosticAttribute.RATING_EVIDENCE_DROPPED] shouldBe
            DiagnosticAttributeValue.Flag(true)
    }

    @Test
    fun `creator alias diagnostics retain only bounded work scoped outcome counts`() {
        val batch = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_CREATOR_ALIAS_BATCH,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            stage = DiagnosticStage.MATCH,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                "creator_alias_candidate_count" to DiagnosticAttributeValue.Number(2L),
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(batch)).attributes shouldBe mapOf(
            DiagnosticAttribute.CREATOR_ALIAS_CANDIDATE_COUNT to DiagnosticAttributeValue.Number(2L),
        )

        val result = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            stage = DiagnosticStage.MATCH,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("anilist"),
                "catalog_item_ref" to DiagnosticAttributeValue.Text("a".repeat(32)),
                "creator_alias_group_count" to DiagnosticAttributeValue.Number(2L),
                "creator_alias_name_count" to DiagnosticAttributeValue.Number(5L),
                "creator_alias_query_outcome" to DiagnosticAttributeValue.Code(
                    DiagnosticCreatorAliasQueryOutcome.SUCCEEDED,
                ),
                "creator_alias_name" to DiagnosticAttributeValue.Text("private creator"),
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(result)).attributes shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text("anilist"),
            DiagnosticAttribute.CATALOG_ITEM_REF to DiagnosticAttributeValue.Text("a".repeat(32)),
            DiagnosticAttribute.CREATOR_ALIAS_GROUP_COUNT to DiagnosticAttributeValue.Number(2L),
            DiagnosticAttribute.CREATOR_ALIAS_NAME_COUNT to DiagnosticAttributeValue.Number(5L),
            DiagnosticAttribute.CREATOR_ALIAS_QUERY_OUTCOME to DiagnosticAttributeValue.Code(
                DiagnosticCreatorAliasQueryOutcome.SUCCEEDED,
            ),
        )

        val rejected = result.copy(
            attributes = result.attributes + mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("untrusted-provider"),
                "creator_alias_group_count" to DiagnosticAttributeValue.Number(65L),
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(rejected)).attributes shouldBe emptyMap()
        val wrongEvent = result.copy(name = DiagnosticEventName.CATALOG_DETAIL_RESULT)
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongEvent)).attributes shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text("anilist"),
            DiagnosticAttribute.CATALOG_ITEM_REF to DiagnosticAttributeValue.Text("a".repeat(32)),
        )
    }

    @Test
    fun `catalog diagnostics reject raw item identifiers from pseudonymous fields`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.INFO,
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.CATALOG_ITEM_SNAPSHOT,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            stage = DiagnosticStage.SEARCH,
            outcome = DiagnosticOutcome.CANDIDATES,
            attributes = mapOf(
                "catalog_item_ref" to DiagnosticAttributeValue.Text("One Piece"),
                "catalog_identity_ref" to DiagnosticAttributeValue.Text("mal-12345"),
            ),
        )

        StructuredDiagnosticSanitizer.sanitize(event)?.attributes shouldBe emptyMap()
    }

    @Test
    fun `source creator diagnostics retain bounded counts but never names`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.BINDING,
            outcome = DiagnosticOutcome.ACCEPTED,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "provider_work_verification" to DiagnosticAttributeValue.Code(
                    DiagnosticProviderWorkVerification.AUTHOR_CONFLICT,
                ),
                "provider_source_creator_count" to DiagnosticAttributeValue.Number(2L),
                "provider_verified_creator_count" to DiagnosticAttributeValue.Number(1L),
                "provider_source_creator_names" to DiagnosticAttributeValue.Text("untrusted raw text"),
                "provider_verified_creator_names" to DiagnosticAttributeValue.Text("private raw text"),
            ),
        )
        val counts = setOf(
            DiagnosticAttribute.PROVIDER_SOURCE_CREATOR_COUNT,
            DiagnosticAttribute.PROVIDER_VERIFIED_CREATOR_COUNT,
        )
        fun sanitizedCounts(value: StructuredDiagnosticEvent) =
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(value)).attributes.filterKeys { it in counts }
        sanitizedCounts(event) shouldBe mapOf(
            DiagnosticAttribute.PROVIDER_SOURCE_CREATOR_COUNT to DiagnosticAttributeValue.Number(2L),
            DiagnosticAttribute.PROVIDER_VERIFIED_CREATOR_COUNT to DiagnosticAttributeValue.Number(1L),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes.size shouldBe 4
        sanitizedCounts(event.copy(stage = DiagnosticStage.SUMMARY)) shouldBe emptyMap()
        sanitizedCounts(event.copy(name = DiagnosticEventName.PROVIDER_READING_EVIDENCE)) shouldBe emptyMap()
        sanitizedCounts(
            event.copy(
                attributes = event.attributes + ("provider_id" to DiagnosticAttributeValue.Text("other.provider")),
            ),
        ) shouldBe emptyMap()
        sanitizedCounts(
            event.copy(
                attributes = event.attributes + mapOf(
                    "provider_source_creator_count" to DiagnosticAttributeValue.Number(9L),
                    "provider_verified_creator_count" to DiagnosticAttributeValue.Text("1"),
                ),
            ),
        ) shouldBe emptyMap()
    }

    @Test
    fun `MangaAll source rejection summaries preserve only bounded reason counts`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.DEBUG,
            subsystem = DiagnosticSubsystem.CHAPTER,
            name = DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.BINDING,
            outcome = DiagnosticOutcome.REJECTED,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "provider_version_code" to DiagnosticAttributeValue.Number(14L),
                "mangaall_network_source" to DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.WEBCOMICS),
                "requested_language" to DiagnosticAttributeValue.Text("pt"),
                "candidate_count" to DiagnosticAttributeValue.Number(8L),
                "rejected_count" to DiagnosticAttributeValue.Number(3L),
                "provider_source_rejection_summary" to DiagnosticAttributeValue.Text(
                    "AUTHOR_MISSING=2,COVERAGE_UNKNOWN=1",
                ),
            ),
        )
        val expected = mapOf(
            DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
            DiagnosticAttribute.PROVIDER_VERSION_CODE to DiagnosticAttributeValue.Number(14L),
            DiagnosticAttribute.MANGAALL_NETWORK_SOURCE to DiagnosticAttributeValue.Code(
                DiagnosticMangaAllNetworkSource.WEBCOMICS,
            ),
            DiagnosticAttribute.REQUESTED_LANGUAGE to DiagnosticAttributeValue.Text("pt"),
            DiagnosticAttribute.CANDIDATE_COUNT to DiagnosticAttributeValue.Number(8L),
            DiagnosticAttribute.REJECTED_COUNT to DiagnosticAttributeValue.Number(3L),
            DiagnosticAttribute.PROVIDER_SOURCE_REJECTION_SUMMARY to DiagnosticAttributeValue.Text(
                "AUTHOR_MISSING=2,COVERAGE_UNKNOWN=1",
            ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes shouldBe expected
        val unsafe = event.copy(
            attributes = event.attributes + (
                "provider_source_rejection_summary" to
                    DiagnosticAttributeValue.Text("AUTHOR_MISSING=2,Authorization=secret")
                ),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(unsafe)).attributes shouldBe
            expected - DiagnosticAttribute.PROVIDER_SOURCE_REJECTION_SUMMARY
    }

    @Test
    fun `MangaFire material diagnostics keep only closed source stage and failure codes`() {
        val event = StructuredDiagnosticEvent(
            timestampMillis = 1_790_755_200_000L,
            severity = DiagnosticSeverity.WARN,
            subsystem = DiagnosticSubsystem.NETWORK,
            name = DiagnosticEventName.MANGAFIRE_V2_MATERIAL,
            sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c",
            operationId = null,
            stage = DiagnosticStage.READ,
            outcome = DiagnosticOutcome.FAILED,
            durationMillis = 1_200L,
            attributes = mapOf(
                "provider_id" to DiagnosticAttributeValue.Text("app.tsuzuki.mangaall"),
                "mangafire_material_source" to DiagnosticAttributeValue.Code(
                    DiagnosticMangaFireMaterialSource.PREFETCH,
                ),
                "mangafire_material_stage" to DiagnosticAttributeValue.Code(
                    DiagnosticMangaFireMaterialStage.HOMEPAGE,
                ),
                "mangafire_material_failure" to DiagnosticAttributeValue.Code(
                    DiagnosticMangaFireMaterialFailure.IMPORT_KEY_NOT_CALLED,
                ),
                "mangafire_material_script_found" to DiagnosticAttributeValue.Flag(true),
                "mangafire_material_import_key_calls" to DiagnosticAttributeValue.Number(0),
                "mangafire_material_bridge_received" to DiagnosticAttributeValue.Flag(false),
                "mangafire_material_bridge_fn" to DiagnosticAttributeValue.Flag(false),
            ),
        )
        val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.attributes[DiagnosticAttribute.MANGAFIRE_MATERIAL_FAILURE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticMangaFireMaterialFailure.IMPORT_KEY_NOT_CALLED)
        sanitized.attributes[DiagnosticAttribute.MANGAFIRE_MATERIAL_IMPORT_KEY_CALLS] shouldBe
            DiagnosticAttributeValue.Number(0)
        sanitized.attributes[DiagnosticAttribute.MANGAFIRE_MATERIAL_BRIDGE_FN] shouldBe
            DiagnosticAttributeValue.Flag(false)
        val leaked = event.copy(
            name = DiagnosticEventName.PROVIDER_HTTP_REQUEST,
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(leaked))
            .attributes[DiagnosticAttribute.MANGAFIRE_MATERIAL_FAILURE] shouldBe null
    }
}
