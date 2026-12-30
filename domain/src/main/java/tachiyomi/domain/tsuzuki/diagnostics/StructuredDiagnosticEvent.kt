package tachiyomi.domain.tsuzuki.diagnostics

/** Versioned, provider-neutral diagnostics contract. Free-form messages and throwables are absent. */
data class StructuredDiagnosticEvent(
    val timestampMillis: Long,
    val severity: DiagnosticSeverity,
    val subsystem: DiagnosticSubsystem,
    val name: DiagnosticEventName,
    val sessionId: String,
    val operationId: String?,
    val workflowId: String? = null,
    val parentOperationId: String? = null,
    val workflow: DiagnosticWorkflow? = null,
    val stage: DiagnosticStage,
    val outcome: DiagnosticOutcome,
    val durationMillis: Long? = null,
    val attempt: Int? = null,
    val attributes: Map<String, DiagnosticAttributeValue> = emptyMap(),
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

enum class DiagnosticSeverity {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

enum class DiagnosticSubsystem {
    APP,
    NETWORK,
    INTEGRATION,
    METADATA,
    ARTWORK,
    IMAGE,
    LIBRARY,
    SOURCE,
    CONTENT,
    CHAPTER,
    READER,
    DOWNLOAD,
    DATABASE,
    DIAGNOSTICS,
    COLLECTIONS,
    CATALOG,
}

enum class DiagnosticWorkflow {
    OPEN_TITLE,
    CONTINUE_READING,
    LIBRARY_SYNC,
    SOURCE_RESOLUTION,
    CONTENT_RESOLUTION,
    CHAPTER_REFRESH,
    READER_OPEN,
    READER_SOURCE_SWITCH,
    DOWNLOAD_CHAPTER,
    ARTWORK_RESOLUTION,
    HOME_HERO_DISCOVERY,
    METADATA_RESOLUTION,
    DIAGNOSTIC_CAPTURE,
    MANGAALL_SMOKE,
    COLLECTION_EXECUTION,
    CATALOG_SEARCH,
    CATALOG_DISCOVER,
    CATALOG_RATING_ENRICHMENT,
}

enum class DiagnosticEventName {
    WORKFLOW_STARTED,
    WORKFLOW_COMPLETED,

    SOURCE_RESOLVE_STARTED,
    SOURCE_RESOLVE_MAPPING_REUSED,
    SOURCE_RESOLVE_PREFERRED_SOURCES,
    SOURCE_SEARCH_STARTED,
    SOURCE_SEARCH_COMPLETED,
    SOURCE_SEARCH_FAILED,
    SOURCE_MATCH_EVALUATED,
    SOURCE_MAPPING_CONFIRMATION_FAILED,
    SOURCE_RESOLVE_COMPLETED,

    ARTWORK_RESOLVE_STARTED,
    ARTWORK_OBSERVATIONS_READ,
    ARTWORK_PROVIDER_SELECTED,
    ARTWORK_CANDIDATES_BUILT,
    ARTWORK_LOAD_ATTEMPT,
    ARTWORK_LOAD_COMPLETED,
    HOME_HERO_REGISTRY_READY,
    HOME_HERO_PROVIDER_COUNT,
    HOME_HERO_PROVIDER_RESULT,

    METADATA_RESOLVE_STARTED,
    METADATA_PROVIDER_RESULT,
    RATING_PROVIDER_RESULT,
    TSUZUKI_RATING_COMPUTED,
    METADATA_RESOLVE_COMPLETED,

    LIBRARY_SYNC_STARTED,
    LIBRARY_PROVIDER_FETCHED,
    LIBRARY_SYNC_COMPLETED,

    CONTENT_BINDING_LOOKUP,
    CONTENT_BINDING_RESOLVE_STARTED,
    CONTENT_BINDING_RESOLVE_COMPLETED,

    CHAPTER_REFRESH_STARTED,
    CHAPTER_EVIDENCE_RECONCILED,
    CHAPTER_RECONCILE_PHASE,
    CHAPTER_UI_PHASE,
    CHAPTER_UI_SNAPSHOT,
    APP_FRAME_STALL,
    APP_MAIN_HEARTBEAT_STALL,
    CHAPTER_REFRESH_COMPLETED,
    PROVIDER_READING_EVIDENCE,
    PROVIDER_READING_LOOKUP_ATTEMPT,
    PROVIDER_READING_CHAPTER_ATTEMPT,
    PROVIDER_READING_PAGE,
    PROVIDER_READING_PAGE_DETAIL,
    PROVIDER_READING_PAGE_EVIDENCE,
    PROVIDER_READING_CURSOR_STATE,
    PROVIDER_READING_CURSOR_PERSISTENCE,
    PROVIDER_READING_RECONCILED_WRITES,
    PROVIDER_READING_SNAPSHOT_RESULT,
    PROVIDER_READING_SOURCE_SCHEDULE,
    PROVIDER_READING_TARGET_ADMISSION,
    PROVIDER_READING_TARGET_PUBLICATION,
    PROVIDER_READING_BINDING,
    PROVIDER_READING_CANDIDATE,
    PROVIDER_READING_LOOKUP_COUNTS,
    MANGAALL_ROUTER_PROGRESS,
    MANGAALL_WEBCOMICS_TITLE_SAMPLE,
    MANGAALL_ROUTER_INVOCATION,
    PROVIDER_READING_SOURCE_ASSOCIATION,
    PROVIDER_HTTP_REQUEST,
    MANGAFIRE_V2_MATERIAL,
    PROVIDER_RUNTIME_STAGE,
    PROVIDER_BROWSER_REQUEST,

    READER_OPEN_STARTED,
    READER_SOURCE_SELECTED,
    READER_PAGES_READY,
    READER_PAGE_LOAD,
    READER_PAGE_PRESENTATION,
    READER_CANDIDATE_FUNNEL,
    READER_CANDIDATE_PUBLICATION,
    READER_OPEN_COMPLETED,
    READER_PROGRESS_RECORDED,

    DOWNLOAD_STARTED,
    DOWNLOAD_PREPARED,
    DOWNLOAD_COMPLETED,

    TORRENT_METADATA_SUMMARY,
    TORRENT_MATCH_SUMMARY,
    TORRENT_RELEASE_EVIDENCE_SUMMARY,
    TORRENT_CANDIDATE_EVALUATED,
    PROVIDER_P2P_EVENT,

    CACHE_LOOKUP,
    DATABASE_OPERATION,
    INVARIANT_VIOLATION,
    DIAGNOSTIC_RECORDER_HEALTH,
    CAPTURE_SESSION_STARTED,
    CAPTURE_SESSION_STOPPED,
    SMOKE_TEST_WORK_STARTED,
    SMOKE_TEST_WORK_COMPLETED,
    SMOKE_TEST_STAGE_COMPLETED,
    CRASH_CONTEXT_UPDATED,

    COLLECTION_QUERY_PLANNED,
    COLLECTION_EXECUTION_COMPLETED,

    CATALOG_PROVIDER_SELECTED,
    CATALOG_PROVIDER_RESULT,
    CATALOG_DETAIL_RESULT,
    CATALOG_CREATOR_ALIAS_BATCH,
    CATALOG_CREATOR_ALIAS_RESULT,
    CATALOG_ITEM_SNAPSHOT,
    CATALOG_IDENTITY_LINK,
    CATALOG_PRESENTATION_PROJECTED,
    CATALOG_PROJECTION_MEMBER,
    CATALOG_RENDER_READY,
}

enum class DiagnosticStage {
    WORKFLOW,
    RESOLVE,
    PREFERRED_SOURCES,
    SEARCH,
    MATCH,
    CONFIRMATION,
    READ,
    WRITE,
    LOOKUP,
    PERSIST,
    IMAGE_LOAD,
    RENDER,
    SYNC,
    BINDING,
    RECONCILE,
    READER,
    DOWNLOAD,
    SUMMARY,
    CAPTURE,
    CRASH_CONTEXT,
    COMPLETE,
}

enum class DiagnosticOutcome {
    STARTED,
    SUCCEEDED,
    REUSED,
    CANDIDATES,
    NEEDS_CONFIRMATION,
    TYPED_FAILURE,
    THREW,
    NOT_FOUND_NO_CANDIDATES,
    NOT_FOUND_WITH_SOURCE_FAILURES,
    NO_PREFERRED_SOURCES,
    HIT,
    MISS,
    ACCEPTED,
    REJECTED,
    PARTIAL,
    SKIPPED,
    READY,
    EMPTY,
    TIMEOUT,
    FAILED,
    CANCELLED,
}

enum class DiagnosticAttribute {
    SOURCE_ID,
    SOURCE_COUNT,
    PREFERRED_SOURCE_COUNT,
    TARGET_SOURCE_COUNT,
    CANDIDATE_COUNT,
    CANDIDATE_INDEX,
    QUERY_INDEX,
    PROVIDER_WORK_ID,
    PROVIDER_WORK_TITLE,
    PROVIDER_WORK_URL,
    PROVIDER_WORK_ALIASES,
    PROVIDER_LOOKUP_TITLE,
    LOOKUP_DECISION,
    PROVIDER_CHAPTER_ID,
    PROVIDER_CHAPTER_FIRST_ID,
    PROVIDER_CHAPTER_LAST_ID,

    // Count-only explanation of why a discovered chapter has no Reader option.
    PROVIDER_READER_ELIGIBLE_SOURCE_COUNT,
    PROVIDER_READER_OBSERVED_EVIDENCE_COUNT,
    PROVIDER_READER_MATCHING_NUMBER_COUNT,
    PROVIDER_READER_MAPPED_EVIDENCE_COUNT,
    PROVIDER_READER_ELIGIBLE_MAPPED_COUNT,
    PROVIDER_READER_MAPPED_KNOWN_SOURCE_COUNT,
    PROVIDER_READER_MAPPED_ACTIVE_SOURCE_COUNT,
    PROVIDER_READER_MAPPED_SOURCE_INELIGIBILITY_REASON,
    PROVIDER_READER_MAPPED_MISSING_PROVIDER_FAMILY,
    PROVIDER_READER_NO_MATCH_REASON,
    READER_AUTHORIZATION_REASON,
    PROVIDER_READER_IDENTITY_REJECTION_REASON,
    PROVIDER_READER_OPTION_REJECTION_REASON,
    READER_KNOWN_WORK_COUNT,
    READER_FACET_OBSERVED,
    READER_PRESENTATION_PHASE,
    READER_ELIGIBLE_WORK_COUNT,
    READER_MATCHING_UNMAPPED_COUNT,
    READER_MATCHING_OTHER_CHAPTER_COUNT,
    READER_LABEL_REJECTED_COUNT,
    READER_RETAINED_COUNT,
    READER_PRE_DEDUP_COUNT,
    READER_VISIBLE_COUNT,
    ROUTER_PUBLISHED_COUNT,
    ROUTER_DEFERRED_COUNT,
    ROUTER_DUPLICATE_COUNT,
    ROUTER_MATCHED_COUNT,
    ROUTER_PRIMARY_EXACT_COUNT,
    ROUTER_ALIAS_EXACT_COUNT,
    ROUTER_QUALIFIED_MATCH_COUNT,
    ROUTER_DETAIL_VERIFIED_COUNT,
    ROUTER_DETAIL_FAILED_COUNT,
    ROUTER_DETAIL_UNVERIFIED_COUNT,
    ROUTER_AUTHOR_PRESENT_COUNT,
    ROUTER_REJECTED_DETAIL_VERIFIED_COUNT,
    ROUTER_REJECTED_DETAIL_FAILED_COUNT,
    ROUTER_REJECTED_DETAIL_UNVERIFIED_COUNT,
    ROUTER_REJECTED_ALIAS_PRESENT_COUNT,
    ROUTER_REJECTED_PREFIX_UNQUALIFIED_COUNT,
    ROUTER_REJECTED_CONTAINS_NOT_PREFIX_COUNT,
    ROUTER_REJECTED_TOKEN_OVERLAP_COUNT,
    ROUTER_REJECTED_NO_USABLE_TITLE_COUNT,
    ROUTER_REJECTED_NO_TOKEN_OVERLAP_COUNT,
    PERSISTED_MAPPED_COUNT,
    PERSISTED_UNMAPPED_COUNT,
    PERSISTED_DETACHED_COUNT,
    ROUTER_RESUMED,
    CHAPTER_ID_KIND,
    CHAPTER_ID_LENGTH,
    CHAPTER_ID_STORED,
    ROUTER_HTTP_OPERATION,
    WEBCOMICS_SAMPLE_KIND,
    WEBCOMICS_SAMPLE_PAGE,
    WEBCOMICS_VARIANT_COUNT,
    WEBCOMICS_QUERY_TITLE,
    WEBCOMICS_TITLE_VARIANTS,
    WEBCOMICS_SEARCH_TITLE,
    WEBCOMICS_DETAIL_TITLE,
    WEBCOMICS_SEARCH_TITLE_FIELDS,
    WEBCOMICS_DETAIL_TITLE_FIELDS,
    WEBCOMICS_SAMPLE_DETAIL_OUTCOME,
    WEBCOMICS_TITLE_MATCH_REASON,
    SOURCE_SCHEDULE_REASON,

    // Source-attested chapter structure for an opt-in selected Reader option.
    PROVIDER_READER_SOURCE_NUMBER_MILLI,
    PROVIDER_READER_SOURCE_VOLUME,
    PROVIDER_READER_LABEL_HAS_VOLUME_MARKER,
    PROVIDER_READER_TITLE_IS_VOLUME_CONTAINER,
    PROVIDER_READER_TITLE_PRESENT,
    CANONICAL_CHAPTER_BASE_NUMBER,
    CHAPTER_NUMBER_MIN_MILLI,
    CHAPTER_NUMBER_MAX_MILLI,
    PROVIDER_PAGE_MISSING_NUMBER_COUNT,
    PROVIDER_PAGE_UNKNOWN_IDENTITY_COUNT,
    PROVIDER_PAGE_LOW_CONFIDENCE_COUNT,
    PROVIDER_PAGE_HINT_CONFLICT_COUNT,
    PROVIDER_PAGE_UNSAFE_SHAPE_COUNT,
    PROVIDER_PAGE_RELIABLE_IDENTITY_COUNT,
    PROVIDER_PAGE_VOLUME_COUNT,
    PROVIDER_PAGE_NATIVE_TITLE_BLOCKS_NUMBER_COUNT,
    PARTIAL_EVIDENCE_COUNT,
    PROVIDER_WORK_CHAPTER_COUNT,
    PROVIDER_CANDIDATE_REASON,
    PROVIDER_SOURCE_REJECTION_SUMMARY,
    PROVIDER_DETAIL_OUTCOME,
    PROVIDER_COVERAGE_OUTCOME,
    PROVIDER_COVERAGE_OBSERVED_COUNT,
    PROVIDER_COVERAGE_HAS_MORE,
    PROVIDER_WORK_VERIFICATION,
    PROVIDER_SOURCE_CREATOR_COUNT,
    PROVIDER_VERIFIED_CREATOR_COUNT,
    PROVIDER_CANONICAL_AUTHOR_STATE,
    PROVIDER_CANONICAL_CREDIT_BASIS,
    PROVIDER_EDITION_QUALIFICATION,
    PROVIDER_HTTP_FAILURE,
    MANGAFIRE_MATERIAL_SOURCE,
    MANGAFIRE_MATERIAL_STAGE,
    MANGAFIRE_MATERIAL_FAILURE,
    MANGAFIRE_MATERIAL_SCRIPT_FOUND,
    MANGAFIRE_MATERIAL_SCRIPT_STATUS,
    MANGAFIRE_MATERIAL_SCRIPT_BYTES,
    MANGAFIRE_MATERIAL_PAGE_FINISHED,
    MANGAFIRE_MATERIAL_IMPORT_KEY_CALLS,
    MANGAFIRE_MATERIAL_BRIDGE_RECEIVED,
    MANGAFIRE_MATERIAL_BRIDGE_FN,
    MANGAFIRE_MATERIAL_JS_ERROR,
    MANGAFIRE_MATERIAL_STRATEGY,
    MANGAFIRE_MATERIAL_SUBTLE,
    MANGAFIRE_MATERIAL_HMAC,
    MANGAFIRE_MATERIAL_AES,
    MANGAFIRE_MATERIAL_PREFIX,
    MANGAFIRE_MATERIAL_TRIGGER,
    MANGAFIRE_MATERIAL_SCRIPT_FROM,
    PROVIDER_HTTP_OPERATION,
    PROVIDER_HTTP_REDIRECT_REASON,
    MANGAALL_NETWORK_SOURCE,
    PROVIDER_RUNTIME_PHASE,
    PROVIDER_BROWSER_FAILURE,
    CHAPTER_RECONCILE_PHASE,
    CHAPTER_UI_PHASE,
    BROADENED,
    MAPPING_REUSED,
    LANGUAGE,
    PROVIDER_ID,
    PROVIDER_VERSION_NAME,
    PROVIDER_VERSION_CODE,
    PROVIDER_ERROR_CODE,
    PROVIDER_MALFORMED_STAGE,
    PROVIDER_PAGE_FAILURE_STAGE,
    PROVIDER_RETRYABLE,
    ADDON_ID,
    CANONICAL_TITLE_REF,
    CANONICAL_CHAPTER_REF,
    MIHON_MANGA_REF,
    CATALOG_ITEM_REF,
    CATALOG_IDENTITY_REF,
    REPRESENTATIVE_ITEM_REF,
    EXTERNAL_ID_COUNT,
    IDENTITY_CONFLICT,
    RATING_EVIDENCE_DROPPED,
    DROPPED_RATING_SOURCE_COUNT,
    DROPPED_VERIFIED_SOURCE_COUNT,
    DROPPED_CORROBORATED_SOURCE_COUNT,
    DROPPED_TSUZUKI_RATING_PRESENT,
    TSUZUKI_RATING_SOURCE_COUNT,
    CONFIDENCE_SCORE,
    CONFIDENCE_BUCKET,
    AUTO_CONFIRM_ATTEMPTED,
    AMBIGUOUS,
    ERROR_CATEGORY,
    HTTP_STATUS,
    HTTP_RESPONSE_CONTENT_LENGTH_BYTES,
    HTTP_RESPONSE_CHARS_OBSERVED,
    WEBTOON_SEARCH_SHAPE,
    WEBTOON_DOCUMENT_SHAPE,
    WEBCOMICS_RESPONSE_SHAPE,
    CREATOR_ALIAS_CANDIDATE_COUNT,
    CREATOR_ALIAS_GROUP_COUNT,
    CREATOR_ALIAS_NAME_COUNT,
    CREATOR_ALIAS_RESOLVED_IDENTITY_GROUP_COUNT,
    CREATOR_ALIAS_UNRESOLVED_IDENTITY_GROUP_COUNT,
    CREATOR_ALIAS_QUERY_OUTCOME,

    OBSERVATION_COUNT,
    ITEM_COUNT,
    ACCEPTED_COUNT,
    REJECTED_COUNT,
    PAGE_COUNT,
    PAGE_INDEX,
    BINDING_COUNT,
    CHAPTER_COUNT,
    CHAPTER_INFERRED_COUNT,
    CHAPTER_PROVISIONAL_COUNT,
    CHAPTER_CONFLICTED_COUNT,
    METADATA_SOURCE_COUNT,
    GENRE_COUNT,
    PAGE_BYTES,
    VARIANT_COUNT,
    QUEUE_DEPTH,

    TORRENT_HYDRATION_ATTEMPTED_COUNT,
    TORRENT_HYDRATED_COUNT,
    TORRENT_HYDRATION_FAILED_COUNT,
    TORRENT_READABLE_COUNT,
    TORRENT_PARSED_COUNT,
    TORRENT_EMBEDDED_COUNT,
    TORRENT_IDENTITY_MATCH_COUNT,
    TORRENT_VOLUME_MATCH_COUNT,
    TORRENT_EXACT_MATCH_COUNT,
    TORRENT_AMBIGUOUS_MATCH_COUNT,
    TORRENT_RELEASE_EXPLICIT_COUNT,
    TORRENT_RELEASE_EXACT_COUNT,
    TORRENT_SINGLE_READABLE_COUNT,
    TORRENT_RELEASE_EXACT_SINGLE_COUNT,
    TORRENT_RELEASE_EXACT_READABLE_COUNT,
    TORRENT_RELEASE_EXACT_MULTI_READABLE_COUNT,
    TORRENT_FILE_TOKEN_COUNT,
    TORRENT_FILE_TOKEN_SINGLE_COUNT,
    TORRENT_FILE_TITLE_TOKEN_COUNT,
    TORRENT_FILE_TITLE_TOKEN_SINGLE_COUNT,
    TORRENT_VOLUME_REQUESTED,
    TORRENT_NO_MATCH_REASON,
    TORRENT_CANDIDATE_MATCH_REASON,
    TORRENT_CANDIDATE_EXACT_COUNT,
    TORRENT_CANDIDATE_WORK_UNPROVEN_COUNT,
    TORRENT_CANDIDATE_CHAPTER_UNPROVEN_COUNT,
    TORRENT_CANDIDATE_NO_ARCHIVE_COUNT,
    TORRENT_CANDIDATE_IMAGE_DIRECTORY_UNSUPPORTED_COUNT,
    TORRENT_CANDIDATE_VOLUME_UNPROVEN_COUNT,
    TORRENT_CANDIDATE_AMBIGUOUS_COUNT,
    TORRENT_CANDIDATE_METADATA_UNAVAILABLE_COUNT,
    PROVIDER_P2P_LINE,

    COVER_PRESENT,
    AUTHOR_PRESENT,
    DESCRIPTION_PRESENT,
    SOURCE_ARTWORK_PRESENT,
    CANONICAL_ARTWORK_PRESENT,
    REQUEST_DATA_PRESENT,
    INITIALIZED,
    COMPLETED,
    IDENTITY_VERIFIED,
    RATING_PRESENT,
    CATALOG_TITLE,
    RATING_VALUE_PERMYRIAD,
    TSUZUKI_RATING_PERMYRIAD,
    CATALOG_RATING_VALUES,
    CREATOR_COUNT,
    ARTIST_COUNT,
    REQUESTED_LANGUAGE,
    METADATA_REJECTION_REASON,
    RATING_SOURCE_COUNT,
    RATING_VERIFIED_SOURCE_COUNT,
    RATING_CORROBORATED_SOURCE_COUNT,
    TSUZUKI_RATING_PRESENT,

    CANDIDATE_TYPE,
    CACHE_STATUS,
    INVARIANT_CODE,

    EVENTS_RECEIVED,
    EVENTS_SANITIZED,
    EVENTS_REJECTED,
    LOGCAT_SINK_FAILURES,
    HISTORY_SINK_FAILURES,
    HISTORY_DROPPED_EVENTS,
    EXPORT_FLUSH_TIMEOUTS,
}

sealed interface DiagnosticAttributeValue {
    data class Number(val value: Long) : DiagnosticAttributeValue

    data class Flag(val value: Boolean) : DiagnosticAttributeValue

    data class Text(val value: String) : DiagnosticAttributeValue

    data class Code(val value: DiagnosticSafeCode) : DiagnosticAttributeValue
}

/** Closed technical values only; callers cannot attach provider or exception text. */
sealed interface DiagnosticSafeCode

enum class DiagnosticErrorCategory : DiagnosticSafeCode {
    CHAPTER_IDENTITY,
    NETWORK,
    TIMEOUT,
    HTTP,
    CAPTCHA,
    SOURCE_UNAVAILABLE,
    MALFORMED_RESPONSE,
    EXTENSION,
    DATABASE,
    IMAGE,
    DIAGNOSTICS,
    UNKNOWN,
}

enum class DiagnosticConfidenceBucket : DiagnosticSafeCode {
    LOW,
    MEDIUM,
    HIGH,
}

enum class DiagnosticCandidateType : DiagnosticSafeCode {
    PROVIDER,
    SOURCE_AWARE,
    SOURCE_RAW,
    LOCAL,
}

/** Closed, content-free reason codes for a torrent search with no safe exact match. */
enum class DiagnosticTorrentNoMatchReason : DiagnosticSafeCode {
    NO_CANDIDATES,
    NO_READABLE_ARCHIVES,
    IMAGE_DIRECTORY_UNSUPPORTED,
    CHAPTER_IDENTITY_NOT_PROVEN,
    VOLUME_NOT_PROVEN,
    AMBIGUOUS_ARCHIVES,
    NO_EXACT_MATCH,
}

/** Private, closed classifications for a single torrent candidate. Never include file paths or titles. */
enum class DiagnosticTorrentCandidateMatchReason : DiagnosticSafeCode {
    EXACT,
    AMBIGUOUS_ARCHIVES,
    METADATA_UNAVAILABLE,
    NO_READABLE_ARCHIVES,
    IMAGE_DIRECTORY_UNSUPPORTED,
    CHAPTER_IDENTITY_NOT_PROVEN,
    WORK_IDENTITY_NOT_PROVEN,
    VOLUME_NOT_PROVEN,
}

/** Source identity is unresolved even when lookup HTTP/API completed successfully. */
enum class DiagnosticProviderLookupDecision : DiagnosticSafeCode {
    SELECTED,
    AUTHOR_CORROBORATED,
    UNIQUE_READABLE_SOURCE,
    NO_MATCH,
    MULTIPLE_PRIMARY_IDENTITIES,
    AMBIGUOUS_EDITION,
}

/** Detailed-capture-only classification; never use title similarity as binding authorization. */
enum class DiagnosticProviderCandidateReason : DiagnosticSafeCode {
    SELECTED,
    PRIMARY_MATCH_BLOCKED,
    ALIAS_MATCH_BLOCKED,
    ALTERNATE_EDITION,
    FACET_MISMATCH,
    TITLE_MISMATCH,
}

/** Closed source-enrichment outcomes: no upstream response text or secrets. */
enum class DiagnosticProviderBrowserFailure : DiagnosticSafeCode {
    UPSTREAM_CHALLENGE,
    HTTP_REJECTED,
    NETWORK_POLICY,
    DNS,
    TIMEOUT,
    NAVIGATION,
    TLS,
    RENDERER_GONE,
    WEBVIEW_UNSUPPORTED,
    SELECTOR_MISSING,
    SELECTOR_INVALID,
    RESPONSE_LIMIT,
    RESULT_INVALID,
    CANCELLED,
    UNKNOWN,
}

enum class DiagnosticProviderHttpRedirectReason : DiagnosticSafeCode {
    ORIGIN_HOST_CHANGED,
    ORIGIN_SCHEME_CHANGED,
    ORIGIN_PORT_CHANGED,
    ORIGIN_NOT_ALLOWED,
    CREDENTIALS,
    LOCAL_NETWORK,
    INVALID_URL,
    SCHEME,
    UNKNOWN,
}

enum class DiagnosticMangaFireMaterialSource : DiagnosticSafeCode {
    PREFETCH,
    REQUEST,
    RETIREMENT,
}

enum class DiagnosticMangaFireMaterialStage : DiagnosticSafeCode {
    CACHE,
    HOMEPAGE,
    SCRIPT,
    WEBVIEW,
    IMPORT_KEY,
    BRIDGE,
    KEYS,
}

enum class DiagnosticMangaFireMaterialFailure : DiagnosticSafeCode {
    HOMEPAGE_HTTP,
    HOMEPAGE_CHALLENGE,
    HOMEPAGE_FAILED,
    SCRIPT_MISSING,
    SCRIPT_DOWNLOAD_FAILED,
    WEBVIEW_FAILED,
    SUBTLE_UNAVAILABLE,
    IMPORT_KEY_NOT_CALLED,
    BRIDGE_MISSING,
    BRIDGE_CALL_FAILED,
    TRIGGER_NO_SCRIPT,
    TRIGGER_NO_SIGN_EXPORT,
    TRIGGER_SIGN_FAILED,
    KEY_EXTRACT_TIMEOUT,
    KEY_EXTRACT_FAILED,
    KEY_PARSE_FAILED,
    UNKNOWN,
}

enum class DiagnosticMangaFireMaterialJsError : DiagnosticSafeCode {
    NONE,
    SUBTLE_MISSING,
    MODULE_IMPORT,
    BRIDGE_MISSING,
    OTHER,
}

enum class DiagnosticMangaFireMaterialStrategy : DiagnosticSafeCode {
    LIVE_PAGE,
    MODULE_TRIGGER,
}

enum class DiagnosticMangaFireMaterialTrigger : DiagnosticSafeCode {
    OK,
    NO_SCRIPT,
    NO_SIGN_EXPORT,
    SIGN_FAILED,
    NO_HOOK,
    SUBTLE_MISSING,
}

enum class DiagnosticMangaFireMaterialScriptFrom : DiagnosticSafeCode {
    PASSED,
    SCRIPT,
    MODULEPRELOAD,
    RESOURCE,
    NONE,
}

enum class DiagnosticProviderHttpFailure : DiagnosticSafeCode {
    DNS,
    CONNECT,
    TLS,
    READ_TIMEOUT,
    HOST_DEADLINE,
    CANCELLED,
    NETWORK_POLICY,
    REDIRECT_POLICY,
    REDIRECT_INVALID,
    REDIRECT_LIMIT,
    HTTP_STATUS,
    RESPONSE_LIMIT,
    ACCESS_PREREQUISITE_MISSING,
    ACCESS_PREREQUISITE_FAILED,
    REQUEST_PREPARATION_FAILED,
    RESPONSE_PROCESSING_FAILED,
    INVALID_IMAGE,
    UNKNOWN,
}

// An allowlisted, content-free source family only for the single MangaAll
// provider. Never store raw request hosts, paths, tokens, query or response.
enum class DiagnosticProviderReaderOptionRejectionReason : DiagnosticSafeCode {
    STALE_CHAPTER_MAPPING,
    CHAPTER_IDENTITY_REJECTED,
    MISSING_CHAPTER_KEY,
    SOURCE_NOT_AUTHORIZED,
    SOURCE_LANGUAGE_MISSING,
    SOURCE_LANGUAGE_MISMATCH,
    SOURCE_KEY_OR_FACET_REJECTED,
    ACCESS_PREREQUISITE_MISSING,
}

enum class DiagnosticReaderPresentationPhase : DiagnosticSafeCode {
    PREPARE_STARTED,
    IMAGE_READY,
    VISIBLE_DRAW,
    IMAGE_FAILED,
    VIEW_CANCELLED,
}

enum class DiagnosticSourceScheduleReason : DiagnosticSafeCode {
    FACET_PERMIT_WAIT,
    GLOBAL_PERMIT_WAIT,
    QUEUED,
    CONTENDER_LIMIT,
    IDENTITY_OR_EDITION_REJECTED,
    CURSOR_PAGE_LIMIT,
    CURSOR_READ_FAILED,
    STALE_PREVIEW,
    AUTHORIZATION_CHANGED,
    AUTHORIZATION_CHECK_FAILED,
    COLLECTION_STARTED,
    COLLECTION_DEFERRED,
    CURSOR_COMMIT_REQUESTED,
    CURSOR_READBACK_MATCHED,
    CURSOR_READBACK_DIFFERENT,
    CURSOR_COMMIT_SKIPPED,
    CURSOR_COMMIT_FAILED,
    CURSOR_READBACK_FAILED,
    TECHNICAL_INVENTORY_RECORDED,
    TECHNICAL_INVENTORY_NOT_VERIFIED,
    TECHNICAL_INVENTORY_READBACK_FAILED,
    COLLECTION_FINISHED,
    COLLECTION_PARTIAL,
    COLLECTION_FAILED,
    COLLECTION_TIMEOUT,
    COLLECTION_CANCELLED,
}

enum class DiagnosticMangaAllNetworkSource : DiagnosticSafeCode {
    MANGADEX,
    MANGADOT,
    MANGAFIRE,
    COMICK,
    MANGABALL,
    COMIKEY,
    MANHWAWEB,
    MANGALIVRE,
    WEBTOON,
    MANGATOON,
    COMIX,
    ATSUMARU,
    KAGANE,
    ONISAGA,
    WEBCOMICS,
    UNKNOWN,
}

/** Bounded content-free checkpoints for identifying the expensive part of a canonical refresh. */
enum class DiagnosticChapterReconcilePhase : DiagnosticSafeCode {
    RECONCILIATION_LOCK_WAIT,
    PUBLICATION_LOCK_WAIT,
    DELTA_WRITE,
    PROVIDER_SNAPSHOT_WRITE,
    CACHE_INVALIDATION,
    UI_RELOAD_CALLBACK,
}

/** Main-thread chapter UI work; independent from HTTP / Binder timing. */
enum class DiagnosticChapterUiPhase : DiagnosticSafeCode {
    CHAPTERS_QUERY,
    ROWS_BUILD,
    METADATA_ROW_MERGE,
    CHAPTER_SORT,
    CACHED_PUBLICATION,
    REFRESH_STARTED,
    PROGRESSIVE_PUBLICATION,
    METADATA_PUBLICATION,
    FINAL_PUBLICATION,
    REFRESH_FAILED,
    REFRESH_CANCELLED,
}

/** Closed Binder lifecycle stages; no provider payload, URI, error message or token. */
enum class DiagnosticProviderRuntimePhase : DiagnosticSafeCode {
    BIND_STARTED,
    BIND_CONNECTED,
    BIND_REUSED,
    BIND_INVALIDATED,
    INVOKE_STARTED,
    INVOKE_COMPLETED,
}

enum class DiagnosticProviderCoverageOutcome : DiagnosticSafeCode {
    OBSERVED,
    EMPTY,
    UNKNOWN,
    INVALID_RESPONSE,
    CHALLENGE_BLOCKED,
    FAILED,
}

enum class DiagnosticProviderDetailOutcome : DiagnosticSafeCode {
    NOT_NEEDED,
    SKIPPED_IRRELEVANT,
    BUDGET_EXHAUSTED,
    VERIFIED_WITH_ALIASES,
    VERIFIED_NO_ALIASES,
    IDENTITY_MISMATCH,
    INVALID_RESPONSE,
    CHALLENGE_BLOCKED,
    DETAIL_FAILED,
}

enum class DiagnosticCreatorAliasQueryOutcome : DiagnosticSafeCode {
    SUCCEEDED,
    EMPTY,
    REJECTED,
    TIMEOUT,
    FAILED,
}

/** Sanitized per-HID work/edition assessment codes, not source-authored text. */
enum class DiagnosticProviderWorkVerification : DiagnosticSafeCode {
    AUTHOR_CORROBORATED,
    CATALOG_CORROBORATED,
    CATALOG_REFERENCE_CONFLICT,
    CANONICAL_METADATA_UNVERIFIED,
    SOURCE_DETAIL_UNVERIFIED,
    MISSING_AUTHOR_EVIDENCE,
    AUTHOR_CONFLICT,
    TITLE_UNVERIFIED,
}

/** Canonical metadata author evidence origin; never a source-authored title or creator name. */
enum class DiagnosticProviderCanonicalAuthorState : DiagnosticSafeCode {
    VERIFIED_CACHED,
    VERIFIED_FETCHED,
    UNVERIFIED_CACHED,
    UNVERIFIED_FETCHED,
    METADATA_MISSING,
    FETCH_FAILED,
    FETCH_TIMEOUT,
}

/** Verified canonical staff-role provenance, no author names or integration IDs. */
enum class DiagnosticProviderCanonicalCreditBasis : DiagnosticSafeCode {
    NONE,
    AUTHOR_ONLY,
    ARTIST_ONLY,
    AUTHOR_AND_ARTIST,
}

enum class DiagnosticProviderEditionQualification : DiagnosticSafeCode {
    UNRESOLVED,
    SOURCE_ATTESTED_VARIANT,
}

/** A closed cause for an empty Reader Provider source lookup; no source text. */
// Closed Provider reply failure stage; never expose source bodies, URLs or exception messages.
enum class DiagnosticProviderMalformedResultStage : DiagnosticSafeCode {
    RUNTIME_PAYLOAD,
    EMPTY_VALUE,
    SCHEMA_DECODE,
    CONTRACT_VALIDATION,
}

/** MangaAll 0.5.1 Reader stage, not an upstream message or exception class. */
enum class DiagnosticRouterHttpOperation : DiagnosticSafeCode {
    SEARCH,
    DETAIL,
    INVENTORY,
    INTEGRITY,
    CHAPTER_SELECTION,
    READER_ACCESS,
}

enum class DiagnosticWebtoonSearchShape : DiagnosticSafeCode {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    EXPECTED_MARKERS,
    NO_RESULT_MARKERS,
    MIXED_RESULT_MARKERS,
    HTML_WITHOUT_MARKERS,
    OTHER_WITHOUT_MARKERS,
}

enum class DiagnosticWebtoonDocumentShape : DiagnosticSafeCode {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    INVENTORY_NO_IDENTITY_MARKER,
    INVENTORY_IDENTITY_MISMATCH,
    INVENTORY_REGIONAL_REFERENCE_ONLY,
    INVENTORY_NO_EPISODE_MARKER,
    INVENTORY_MARKERS_PRESENT,
    VIEWER_NO_IDENTITY_MARKER,
    VIEWER_IDENTITY_MISMATCH,
    VIEWER_REGIONAL_REFERENCE_ONLY,
    VIEWER_NO_IMAGE_CONTAINER,
    VIEWER_NO_IMAGE_URL_MARKER,
    VIEWER_MARKERS_PRESENT,
}

enum class DiagnosticWebcomicsResponseShape : DiagnosticSafeCode {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    INVALID_JSON,
    NON_OBJECT,
    MISSING_INTEGER_CODE,
    LOCKED_1208,
    OTHER_CODE,
    SUCCESS_DATA_MISSING,
    SUCCESS_DATA_NOT_OBJECT,
    SEARCH_LIST_MISSING,
    SEARCH_LIST_TOO_LARGE,
    SEARCH_PAGINATION_INVALID,
    SEARCH_VALID,
    SEARCH_EMPTY_TERMINAL,
    DETAIL_NAME_MISSING,
    DETAIL_NAME_TOO_LONG,
    DETAIL_IDENTITY_UNATTESTED,
    DETAIL_BOOK_ID_MISMATCH,
    DETAIL_VALID,
    INVENTORY_LIST_MISSING,
    INVENTORY_LIST_TOO_LARGE,
    INVENTORY_PAGINATION_INVALID,
    INVENTORY_IMPLICIT_TERMINAL,
    INVENTORY_IMPLICIT_CONTINUATION,
    INVENTORY_BOOK_ID_MISMATCH,
    INVENTORY_VALID,
    INVENTORY_EMPTY_TERMINAL,
    READER_IMAGES_MISSING,
    READER_IMAGES_EMPTY,
    READER_IMAGES_TOO_LARGE,
    READER_VALID,
    SUCCESS_OTHER_SHAPE,
}

enum class DiagnosticProviderPageFailureStage : DiagnosticSafeCode {
    INVALID_CHAPTER_ID,
    CHAPTER_DETAIL_REQUEST_FAILED,
    CHAPTER_WORK_MISMATCH,
    CHAPTER_LANGUAGE_MISMATCH,
    EXTERNAL_CHAPTER,
    AT_HOME_REQUEST_FAILED,
    UNTRUSTED_IMAGE_ORIGIN,
    INVALID_PAGE_METADATA,
    STALE_CHAPTER_MAPPING,
    READER_404_ID_LISTED,
    READER_404_ID_NOT_LISTED,
    READER_404_INVENTORY_INCOMPLETE,
}

/** A bounded, content-free reason a persisted source cannot be a Reader option. */
enum class DiagnosticProviderReaderMappedSourceIneligibilityReason : DiagnosticSafeCode {
    SOURCE_REFERENCE_MISSING,
    PROVIDER_NOT_REGISTERED,
    PROVIDER_NOT_ENABLED,
    PROVIDER_RUNTIME_UNSUPPORTED,
    READING_CAPABILITY_MISSING,
    FACET_UNAVAILABLE,
    SOURCE_NOT_AUTHORIZED,
    ACCESS_PREREQUISITE_MISSING,
    MIXED_REASONS,
}

/** Closed family of a saved, mapped, currently unregistered Provider. */
enum class DiagnosticProviderReaderMappedMissingProviderFamily : DiagnosticSafeCode {
    MANGAALL,
    MANGAFIRE_STANDALONE,
    LEGACY_MANGADEX_ADAPTER,
    LEGACY_MANGADOT_ADAPTER,
    OTHER,
    MIXED,
}

enum class DiagnosticProviderReaderNoMatchReason : DiagnosticSafeCode {
    NO_ELIGIBLE_SOURCE,
    SOURCE_EDITION_EXCLUDED,
    NO_PROVIDER_EVIDENCE,
    NO_MATCHING_SOURCE_CHAPTER,
    NO_CANONICAL_MAPPING,
    NO_ELIGIBLE_MAPPED_SOURCE,
    UNVERIFIED_EARLY_TITLE,
    IDENTITY_REJECTED,
}

enum class DiagnosticReaderAuthorizationReason : DiagnosticSafeCode {
    BINDING_UNAVAILABLE,
    BIBLIOGRAPHIC_REVALIDATION_REQUIRED,
    FOREIGN_CANONICAL_OWNERSHIP,
    WORK_IDENTITY_NOT_CORROBORATED,
    EDITION_NOT_ELIGIBLE,
    PROVIDER_NOT_REGISTERED,
    PROVIDER_NOT_ENABLED,
    PROVIDER_RUNTIME_UNSUPPORTED,
    READING_CAPABILITY_MISSING,
    FACET_UNAVAILABLE,
    LANGUAGE_UNSUPPORTED,
    SOURCE_REFERENCE_NOT_CURRENT,
}

/** First failing Reader identity invariant for a mapped source (no source-authored text). */
enum class DiagnosticProviderReaderIdentityRejectionReason : DiagnosticSafeCode {
    UNPARSEABLE_SOURCE_IDENTITY,
    UNVERIFIED_EARLY_TITLE,
    LOW_CONFIDENCE,
    CHAPTER_IDENTITY_MISMATCH,
    SOURCE_VOLUME_BUNDLE,
    CONFLICTING_NUMBER_HINT,
    CONFLICTING_CHAPTER_MARKERS,
    MALFORMED_VOLUME_LABEL,
    SOURCE_VOLUME_CONFLICT,
    CANONICAL_VOLUME_CONFLICT,
    MIXED_REJECTIONS,
}

enum class DiagnosticCacheStatus : DiagnosticSafeCode {
    HIT,
    MISS,
    STALE,
    BYPASSED,
}

enum class DiagnosticInvariantCode : DiagnosticSafeCode {
    ARTWORK_LOST_AFTER_RESOLUTION,
    CONTENT_BINDING_EXISTS_BUT_NOT_CONSUMED,
    CHAPTER_VARIANT_WITHOUT_EVIDENCE,
    READER_OPEN_WITHOUT_SELECTED_SOURCE,
    SOURCE_MAPPING_WITHOUT_RESTORABLE_CANDIDATE,
    LIBRARY_MEMBERSHIP_WITHOUT_CANONICAL_TITLE,
    PROVIDER_IDENTITY_WITHOUT_PROVIDER,
    DOWNLOAD_WITHOUT_CONTENT_OPTION,
}

/** Event accepted by domain sinks after all untrusted values have passed the allowlist. */
class SanitizedStructuredDiagnosticEvent internal constructor(
    val timestampMillis: Long,
    val severity: DiagnosticSeverity,
    val subsystem: DiagnosticSubsystem,
    val name: DiagnosticEventName,
    val sessionId: String,
    val workflowId: String?,
    val operationId: String?,
    val parentOperationId: String?,
    val workflow: DiagnosticWorkflow?,
    val stage: DiagnosticStage,
    val outcome: DiagnosticOutcome,
    val durationMillis: Long?,
    val attempt: Int?,
    attributes: Map<DiagnosticAttribute, DiagnosticAttributeValue>,
    val schemaVersion: Int,
) {
    val attributes: Map<DiagnosticAttribute, DiagnosticAttributeValue> =
        java.util.Collections.unmodifiableMap(attributes.toMap())
}

/** Converts an event draft to the only shape suitable for persistence or logging. */
object StructuredDiagnosticSanitizer {
    private val attributesByKey = DiagnosticAttribute.entries.associateBy { it.name.toAttributeKey() }
    private val uuidPattern = Regex("^[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$")
    private val languageTagPattern = Regex("^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,3}$")
    private val pseudonymousReferencePattern = Regex("^[0-9a-f]{16,64}$")
    private val providerIdPattern = Regex("^[a-zA-Z0-9._-]{1,64}$")
    private val providerVersionPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$")
    private val providerErrorCodePattern = Regex("^[A-Z][A-Z0-9_]{0,63}$")
    private val providerSourceRejectionSummaryPattern =
        Regex("^[A-Z][A-Z0-9_]{0,63}=[0-9]{1,6}(?:,[A-Z][A-Z0-9_]{0,63}=[0-9]{1,6}){0,15}$")

    // Detailed capture accepts only bounded MangaFire public title paths, never query strings or credentials.
    // MangaAll identities include a closed internal source prefix. Keep public work IDs
    // for candidate comparison without allowing arbitrary namespaces, URL syntax or tokens.
    private val providerWorkIdPattern = Regex(
        "^(?:[A-Za-z0-9_-]{1,80}|mangafire:[A-Za-z0-9_-]{1,80}|" +
            "mangadot:[A-Za-z0-9_-]{1,80}|mangadex:[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12})$",
    )
    private val providerChapterIdPattern = Regex("^[0-9]{1,32}$")
    private val providerWorkUrlPattern = Regex("^https://mangafire\\.to/title/[A-Za-z0-9-]{2,160}/?$")
    private val p2pEventPattern = Regex("^[A-Z][A-Z0-9_]{0,63}$")
    private val p2pOperationPattern = Regex("^opRef=[0-9a-f]{16}$")
    private val p2pProviderIdPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    private val p2pClassPattern = Regex("^[A-Za-z_][A-Za-z0-9_.$]{0,127}$")
    private val p2pCodePattern = Regex("^[A-Z][A-Z0-9_]{0,63}$")
    private val p2pCodeFields = setOf(
        "abi", "failure", "format", "phase", "preference", "providerError", "reason",
        "route", "source", "stage", "state", "status",
    )
    private val p2pNumberFields = setOf(
        "actualBytes", "doneBytes", "downloadRate", "elapsedMs", "expectedBytes",
        "fileCount", "fileIndex", "firstByteMs", "firstPeerMs", "ignoredFileCount",
        "initialPeerCount", "magnetTrackerCount", "metadataBytes", "nativeErrorCode",
        "peakPeerCount", "peakSeedCount", "peerCount", "pendingPollCount", "pollCount",
        "pollIntervalMs", "progressPercent", "seedCount", "selectedIndex", "stalledMs",
        "timeoutMs", "wantedBytes", "workingUsableBytes",
    )
    private val p2pFlagFields = setOf(
        "alertListenerAttached", "cleanupSucceeded", "dhtRunning", "directP2pAllowed",
        "exists", "finished", "firstByteObserved", "firstPeerObserved", "hasInfoHash",
        "hasInitialPeers", "hasMagnet", "hasMagnetTrackers", "hasTorrentUrl", "hasV1",
        "hasV2", "indexMatched", "isFile", "lsdExplicitlyDisabled", "matched",
        "nativeSupported", "pathMatched", "retryable", "sizeComplete", "sizeMatched",
        "stopped", "withinJobRoot",
    )
    private val p2pAlertFields = setOf(
        "alertMetadataReceived", "alertMetadataFailed", "alertTrackerReply",
        "alertTrackerWarning", "alertTrackerError", "alertDhtBootstrap",
        "alertDhtGetPeers", "alertDhtGetPeersReply", "alertDhtError",
        "alertListenSucceeded", "alertListenFailed", "alertUdpError", "alertPortmap",
        "alertPortmapError", "alertSessionError", "alertTorrentError", "alertPeerConnect",
        "alertPeerDisconnected", "alertPeerError", "alertFileError", "alertHashFailed",
        "alertFileCompleted", "alertTorrentFinished", "alertAlertsDropped",
    )

    private val unsafeWebcomicsTitleSample = Regex(
        """[\p{Cc}\p{Cf}\p{Zl}\p{Zp}<>]|https?://|(?:cookie|authorization|bearer|token|password|secret|api[_ -]?key)\s*[:=]|[A-Za-z0-9_-]{48,}""",
        RegexOption.IGNORE_CASE,
    )

    private val httpOperationSources = setOf(
        DiagnosticMangaAllNetworkSource.MANGABALL,
        DiagnosticMangaAllNetworkSource.MANGADEX,
        DiagnosticMangaAllNetworkSource.MANGADOT,
        DiagnosticMangaAllNetworkSource.MANGAFIRE,
        DiagnosticMangaAllNetworkSource.ATSUMARU,
        DiagnosticMangaAllNetworkSource.WEBTOON,
        DiagnosticMangaAllNetworkSource.WEBCOMICS,
    )
    private val httpOperations = setOf(
        DiagnosticRouterHttpOperation.SEARCH,
        DiagnosticRouterHttpOperation.DETAIL,
        DiagnosticRouterHttpOperation.INVENTORY,
        DiagnosticRouterHttpOperation.READER_ACCESS,
    )

    fun sanitize(event: StructuredDiagnosticEvent): SanitizedStructuredDiagnosticEvent? {
        if (event.schemaVersion != StructuredDiagnosticEvent.CURRENT_SCHEMA_VERSION) return null
        if (!event.sessionId.isSafeUuid()) return null
        if (event.workflowId?.isSafeUuid() == false) return null
        if (event.operationId?.isSafeUuid() == false) return null
        if (event.parentOperationId?.isSafeUuid() == false) return null
        if (event.timestampMillis < 0) return null
        if (event.durationMillis?.let { it !in 0..MAX_DURATION_MILLIS } == true) return null
        if (event.attempt?.let { it !in 1..MAX_COUNT.toInt() } == true) return null

        val httpSource = (event.attributes["mangaall_network_source"] as? DiagnosticAttributeValue.Code)
            ?.value as? DiagnosticMangaAllNetworkSource
        val httpOperation = (event.attributes["provider_http_operation"] as? DiagnosticAttributeValue.Code)
            ?.value as? DiagnosticRouterHttpOperation
        val validHttpOperation = event.name == DiagnosticEventName.PROVIDER_HTTP_REQUEST &&
            event.attributes["provider_id"] == DiagnosticAttributeValue.Text("app.tsuzuki.mangaall") &&
            httpSource in httpOperationSources && httpOperation in httpOperations
        val validHttpSize = validHttpOperation &&
            (
                httpSource != DiagnosticMangaAllNetworkSource.MANGABALL ||
                    httpOperation == DiagnosticRouterHttpOperation.INVENTORY
                )
        val validCreatorAliasBatch = event.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_BATCH &&
            event.subsystem == DiagnosticSubsystem.CATALOG && event.stage == DiagnosticStage.MATCH
        val validCreatorAliasResult = event.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT &&
            event.subsystem == DiagnosticSubsystem.CATALOG && event.stage == DiagnosticStage.MATCH &&
            event.attributes["provider_id"] == DiagnosticAttributeValue.Text("anilist") &&
            (event.attributes["catalog_item_ref"] as? DiagnosticAttributeValue.Text)
                ?.value?.let(pseudonymousReferencePattern::matches) == true
        val validSourceCreditCounts = event.name == DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION &&
            event.subsystem == DiagnosticSubsystem.CHAPTER && event.stage == DiagnosticStage.BINDING &&
            event.attributes["provider_id"] == DiagnosticAttributeValue.Text("app.tsuzuki.mangaall") &&
            event.attributes["provider_work_verification"] in setOf(
                DiagnosticAttributeValue.Code(DiagnosticProviderWorkVerification.AUTHOR_CONFLICT),
                DiagnosticAttributeValue.Code(DiagnosticProviderWorkVerification.MISSING_AUTHOR_EVIDENCE),
                DiagnosticAttributeValue.Code(DiagnosticProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED),
            )
        val validNativePageStructure = event.name == DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL &&
            event.subsystem == DiagnosticSubsystem.CHAPTER && event.stage == DiagnosticStage.READ &&
            event.attributes["provider_id"] == DiagnosticAttributeValue.Text("app.tsuzuki.mangaall") &&
            httpSource == DiagnosticMangaAllNetworkSource.MANGADOT
        val attributes = event.attributes.mapNotNull { (key, value) ->
            val attribute = attributesByKey[key]
                ?: return@mapNotNull null
            if (attribute == DiagnosticAttribute.PROVIDER_WORK_ID &&
                value is DiagnosticAttributeValue.Text &&
                ':' in value.value
            ) {
                // A namespaced ID is public MangaAll work identity only in
                // internally authored detailed chapter-capture events. Never
                // copy a provider-supplied token-like ID into Reader telemetry.
                val sourceEvent = event.name in setOf(
                    DiagnosticEventName.PROVIDER_READING_CANDIDATE,
                    DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL,
                    DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION,
                )
                val mangaAllContext = event.attributes["provider_id"] ==
                    DiagnosticAttributeValue.Text("app.tsuzuki.mangaall")
                if (!sourceEvent || !mangaAllContext) return@mapNotNull null
            }
            if (attribute in setOf(
                    DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES,
                    DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED,
                ) && !validHttpSize
            ) {
                return@mapNotNull null
            }
            if (attribute in setOf(
                    DiagnosticAttribute.PROVIDER_SOURCE_CREATOR_COUNT,
                    DiagnosticAttribute.PROVIDER_VERIFIED_CREATOR_COUNT,
                ) && !validSourceCreditCounts
            ) {
                return@mapNotNull null
            }
            if (attribute in setOf(
                    DiagnosticAttribute.PROVIDER_PAGE_MISSING_NUMBER_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_UNKNOWN_IDENTITY_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_LOW_CONFIDENCE_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_HINT_CONFLICT_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_UNSAFE_SHAPE_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_RELIABLE_IDENTITY_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_VOLUME_COUNT,
                    DiagnosticAttribute.PROVIDER_PAGE_NATIVE_TITLE_BLOCKS_NUMBER_COUNT,
                ) && !validNativePageStructure
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.PROVIDER_HTTP_OPERATION && !validHttpOperation) {
                return@mapNotNull null
            }
            if (attribute in setOf(
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SOURCE,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_STAGE,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_FAILURE,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_FOUND,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_STATUS,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_BYTES,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_PAGE_FINISHED,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_IMPORT_KEY_CALLS,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_BRIDGE_RECEIVED,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_BRIDGE_FN,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_JS_ERROR,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_STRATEGY,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SUBTLE,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_HMAC,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_AES,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_PREFIX,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_TRIGGER,
                    DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_FROM,
                ) && event.name != DiagnosticEventName.MANGAFIRE_V2_MATERIAL
            ) {
                return@mapNotNull null
            }
            if (event.name == DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT &&
                attribute in setOf(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttribute.CATALOG_ITEM_REF) &&
                !validCreatorAliasResult
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.CREATOR_ALIAS_CANDIDATE_COUNT &&
                (
                    !validCreatorAliasBatch ||
                        (value as? DiagnosticAttributeValue.Number)?.value?.let { it !in 0L..4L } != false
                    )
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.CREATOR_ALIAS_GROUP_COUNT &&
                (
                    !(validCreatorAliasResult || validCreatorAliasBatch) ||
                        (value as? DiagnosticAttributeValue.Number)?.value?.let { it !in 0L..256L } != false
                    )
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.CREATOR_ALIAS_NAME_COUNT &&
                (
                    !(validCreatorAliasResult || validCreatorAliasBatch) ||
                        (value as? DiagnosticAttributeValue.Number)?.value?.let { it !in 0L..16_384L } != false
                    )
            ) {
                return@mapNotNull null
            }
            if (attribute in setOf(
                    DiagnosticAttribute.CREATOR_ALIAS_RESOLVED_IDENTITY_GROUP_COUNT,
                    DiagnosticAttribute.CREATOR_ALIAS_UNRESOLVED_IDENTITY_GROUP_COUNT,
                ) &&
                (
                    !validCreatorAliasBatch ||
                        (value as? DiagnosticAttributeValue.Number)?.value?.let { it !in 0L..1_000L } != false
                    )
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.CREATOR_ALIAS_QUERY_OUTCOME && !validCreatorAliasResult) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.WEBTOON_SEARCH_SHAPE &&
                !(
                    validHttpOperation && httpSource == DiagnosticMangaAllNetworkSource.WEBTOON &&
                        httpOperation == DiagnosticRouterHttpOperation.SEARCH &&
                        event.outcome == DiagnosticOutcome.SUCCEEDED &&
                        event.attributes["http_status"] == DiagnosticAttributeValue.Number(200)
                    )
            ) {
                return@mapNotNull null
            }
            if (attribute == DiagnosticAttribute.WEBTOON_DOCUMENT_SHAPE) {
                val shape = (value as? DiagnosticAttributeValue.Code)?.value as? DiagnosticWebtoonDocumentShape
                val matchingOperation = when (httpOperation) {
                    DiagnosticRouterHttpOperation.INVENTORY ->
                        shape?.name?.startsWith("INVENTORY_") == true
                    DiagnosticRouterHttpOperation.READER_ACCESS ->
                        shape?.name?.startsWith("VIEWER_") == true
                    else -> false
                }
                val commonShape = shape in setOf(
                    DiagnosticWebtoonDocumentShape.EMPTY,
                    DiagnosticWebtoonDocumentShape.UTF8_BYTES_OVER_192K,
                ) && httpOperation in setOf(
                    DiagnosticRouterHttpOperation.INVENTORY,
                    DiagnosticRouterHttpOperation.READER_ACCESS,
                )
                if (!validHttpOperation || httpSource != DiagnosticMangaAllNetworkSource.WEBTOON ||
                    event.outcome != DiagnosticOutcome.SUCCEEDED ||
                    event.attributes["http_status"] != DiagnosticAttributeValue.Number(200) ||
                    (!matchingOperation && !commonShape)
                ) {
                    return@mapNotNull null
                }
            }
            if (attribute == DiagnosticAttribute.WEBCOMICS_RESPONSE_SHAPE) {
                val shape = (value as? DiagnosticAttributeValue.Code)?.value as? DiagnosticWebcomicsResponseShape
                val prefix = when (httpOperation) {
                    DiagnosticRouterHttpOperation.SEARCH -> "SEARCH_"
                    DiagnosticRouterHttpOperation.DETAIL -> "DETAIL_"
                    DiagnosticRouterHttpOperation.INVENTORY -> "INVENTORY_"
                    DiagnosticRouterHttpOperation.READER_ACCESS -> "READER_"
                    else -> null
                }
                val matchingOperation = prefix != null && shape?.name?.startsWith(prefix) == true
                val commonShape = shape != null && listOf("SEARCH_", "DETAIL_", "INVENTORY_", "READER_")
                    .none { shape.name.startsWith(it) }
                if (!validHttpOperation || httpSource != DiagnosticMangaAllNetworkSource.WEBCOMICS ||
                    event.outcome != DiagnosticOutcome.SUCCEEDED ||
                    event.attributes["http_status"] != DiagnosticAttributeValue.Number(200) ||
                    (!matchingOperation && !commonShape)
                ) {
                    return@mapNotNull null
                }
            }
            if (attribute.name.startsWith("WEBCOMICS_") &&
                attribute != DiagnosticAttribute.WEBCOMICS_RESPONSE_SHAPE &&
                (
                    event.name != DiagnosticEventName.MANGAALL_WEBCOMICS_TITLE_SAMPLE ||
                        event.attributes["provider_id"] != DiagnosticAttributeValue.Text("app.tsuzuki.mangaall") ||
                        event.attributes["mangaall_network_source"] !=
                        DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.WEBCOMICS)
                    )
            ) {
                return@mapNotNull null
            }
            sanitizeAttribute(attribute, value)?.let { attribute to it }
        }.toMap()

        return SanitizedStructuredDiagnosticEvent(
            timestampMillis = event.timestampMillis,
            severity = event.severity,
            subsystem = event.subsystem,
            name = event.name,
            sessionId = event.sessionId.lowercase(),
            workflowId = event.workflowId?.lowercase(),
            operationId = event.operationId?.lowercase(),
            parentOperationId = event.parentOperationId?.lowercase(),
            workflow = event.workflow,
            stage = event.stage,
            outcome = event.outcome,
            durationMillis = event.durationMillis,
            attempt = event.attempt,
            attributes = attributes,
            schemaVersion = event.schemaVersion,
        )
    }

    /** A strictly delimited rendition of Host-only, content-free P2P fields. */
    private fun isSafeP2pLine(line: String): Boolean {
        if (line.length !in 40..2048 || line.any { it.code !in 32..126 }) return false
        val fields = line.split(' ')
        if (fields.size < 3 || fields[0] != "provider_p2p") return false
        if (!fields[1].startsWith("event=") || !p2pEventPattern.matches(fields[1].removePrefix("event="))) {
            return false
        }
        if (!p2pOperationPattern.matches(fields[2])) return false
        return fields.drop(3).all { field ->
            val equal = field.indexOf('=')
            if (equal <= 0 || equal == field.lastIndex) return@all false
            val key = field.substring(0, equal)
            val value = field.substring(equal + 1)
            when {
                key == "jobId" -> uuidPattern.matches(value)
                key == "providerId" -> p2pProviderIdPattern.matches(value)
                key == "exceptionClass" -> p2pClassPattern.matches(value)
                key in p2pCodeFields -> p2pCodePattern.matches(value)
                key in p2pNumberFields || key in p2pAlertFields ->
                    value.toLongOrNull()?.let { it >= 0 } == true
                key in p2pFlagFields -> value == "true" || value == "false"
                else -> false
            }
        }
    }

    private fun sanitizeAttribute(
        attribute: DiagnosticAttribute,
        value: DiagnosticAttributeValue,
    ): DiagnosticAttributeValue? = when (attribute) {
        DiagnosticAttribute.SOURCE_ID -> (value as? DiagnosticAttributeValue.Number)
        DiagnosticAttribute.CREATOR_COUNT,
        DiagnosticAttribute.ARTIST_COUNT,
        DiagnosticAttribute.SOURCE_COUNT,
        DiagnosticAttribute.PREFERRED_SOURCE_COUNT,
        DiagnosticAttribute.TARGET_SOURCE_COUNT,
        DiagnosticAttribute.CANDIDATE_COUNT,
        DiagnosticAttribute.CHAPTER_ID_LENGTH,
        DiagnosticAttribute.CANDIDATE_INDEX,
        DiagnosticAttribute.QUERY_INDEX,
        DiagnosticAttribute.PROVIDER_WORK_CHAPTER_COUNT,
        DiagnosticAttribute.PROVIDER_COVERAGE_OBSERVED_COUNT,
        DiagnosticAttribute.EXTERNAL_ID_COUNT,
        DiagnosticAttribute.DROPPED_RATING_SOURCE_COUNT,
        DiagnosticAttribute.DROPPED_VERIFIED_SOURCE_COUNT,
        DiagnosticAttribute.DROPPED_CORROBORATED_SOURCE_COUNT,
        DiagnosticAttribute.TSUZUKI_RATING_SOURCE_COUNT,
        DiagnosticAttribute.PARTIAL_EVIDENCE_COUNT,
        DiagnosticAttribute.PROVIDER_READER_ELIGIBLE_SOURCE_COUNT,
        DiagnosticAttribute.PROVIDER_READER_OBSERVED_EVIDENCE_COUNT,
        DiagnosticAttribute.PROVIDER_READER_MATCHING_NUMBER_COUNT,
        DiagnosticAttribute.PROVIDER_READER_MAPPED_EVIDENCE_COUNT,
        DiagnosticAttribute.PROVIDER_READER_ELIGIBLE_MAPPED_COUNT,
        DiagnosticAttribute.PROVIDER_READER_MAPPED_KNOWN_SOURCE_COUNT,
        DiagnosticAttribute.PROVIDER_READER_MAPPED_ACTIVE_SOURCE_COUNT,
        DiagnosticAttribute.READER_KNOWN_WORK_COUNT,
        DiagnosticAttribute.READER_ELIGIBLE_WORK_COUNT,
        DiagnosticAttribute.READER_MATCHING_UNMAPPED_COUNT,
        DiagnosticAttribute.READER_MATCHING_OTHER_CHAPTER_COUNT,
        DiagnosticAttribute.READER_LABEL_REJECTED_COUNT,
        DiagnosticAttribute.READER_RETAINED_COUNT,
        DiagnosticAttribute.READER_PRE_DEDUP_COUNT,
        DiagnosticAttribute.READER_VISIBLE_COUNT,
        DiagnosticAttribute.ROUTER_PUBLISHED_COUNT,
        DiagnosticAttribute.ROUTER_DEFERRED_COUNT,
        DiagnosticAttribute.ROUTER_DUPLICATE_COUNT,
        DiagnosticAttribute.ROUTER_MATCHED_COUNT,
        DiagnosticAttribute.ROUTER_PRIMARY_EXACT_COUNT,
        DiagnosticAttribute.ROUTER_ALIAS_EXACT_COUNT,
        DiagnosticAttribute.ROUTER_QUALIFIED_MATCH_COUNT,
        DiagnosticAttribute.ROUTER_DETAIL_VERIFIED_COUNT,
        DiagnosticAttribute.ROUTER_DETAIL_FAILED_COUNT,
        DiagnosticAttribute.ROUTER_DETAIL_UNVERIFIED_COUNT,
        DiagnosticAttribute.CREATOR_ALIAS_CANDIDATE_COUNT,
        DiagnosticAttribute.CREATOR_ALIAS_GROUP_COUNT,
        DiagnosticAttribute.CREATOR_ALIAS_NAME_COUNT,
        DiagnosticAttribute.CREATOR_ALIAS_RESOLVED_IDENTITY_GROUP_COUNT,
        DiagnosticAttribute.CREATOR_ALIAS_UNRESOLVED_IDENTITY_GROUP_COUNT,
        DiagnosticAttribute.ROUTER_AUTHOR_PRESENT_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_DETAIL_VERIFIED_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_DETAIL_FAILED_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_DETAIL_UNVERIFIED_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_ALIAS_PRESENT_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_PREFIX_UNQUALIFIED_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_CONTAINS_NOT_PREFIX_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_TOKEN_OVERLAP_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_NO_USABLE_TITLE_COUNT,
        DiagnosticAttribute.ROUTER_REJECTED_NO_TOKEN_OVERLAP_COUNT,
        DiagnosticAttribute.PERSISTED_MAPPED_COUNT,
        DiagnosticAttribute.PERSISTED_UNMAPPED_COUNT,
        DiagnosticAttribute.PERSISTED_DETACHED_COUNT,
        DiagnosticAttribute.OBSERVATION_COUNT,
        DiagnosticAttribute.ITEM_COUNT,
        DiagnosticAttribute.ACCEPTED_COUNT,
        DiagnosticAttribute.REJECTED_COUNT,
        DiagnosticAttribute.PAGE_COUNT,
        DiagnosticAttribute.PAGE_INDEX,
        DiagnosticAttribute.BINDING_COUNT,
        DiagnosticAttribute.CHAPTER_COUNT,
        DiagnosticAttribute.CHAPTER_INFERRED_COUNT,
        DiagnosticAttribute.CHAPTER_PROVISIONAL_COUNT,
        DiagnosticAttribute.CHAPTER_CONFLICTED_COUNT,
        DiagnosticAttribute.METADATA_SOURCE_COUNT,
        DiagnosticAttribute.GENRE_COUNT,
        DiagnosticAttribute.VARIANT_COUNT,
        DiagnosticAttribute.QUEUE_DEPTH,
        DiagnosticAttribute.RATING_SOURCE_COUNT,
        DiagnosticAttribute.RATING_VERIFIED_SOURCE_COUNT,
        DiagnosticAttribute.RATING_CORROBORATED_SOURCE_COUNT,
        DiagnosticAttribute.EVENTS_RECEIVED,
        DiagnosticAttribute.EVENTS_SANITIZED,
        DiagnosticAttribute.EVENTS_REJECTED,
        DiagnosticAttribute.LOGCAT_SINK_FAILURES,
        DiagnosticAttribute.HISTORY_SINK_FAILURES,
        DiagnosticAttribute.HISTORY_DROPPED_EVENTS,
        DiagnosticAttribute.EXPORT_FLUSH_TIMEOUTS,
        DiagnosticAttribute.TORRENT_HYDRATION_ATTEMPTED_COUNT,
        DiagnosticAttribute.TORRENT_HYDRATED_COUNT,
        DiagnosticAttribute.TORRENT_HYDRATION_FAILED_COUNT,
        DiagnosticAttribute.TORRENT_READABLE_COUNT,
        DiagnosticAttribute.TORRENT_PARSED_COUNT,
        DiagnosticAttribute.TORRENT_EMBEDDED_COUNT,
        DiagnosticAttribute.TORRENT_IDENTITY_MATCH_COUNT,
        DiagnosticAttribute.TORRENT_VOLUME_MATCH_COUNT,
        DiagnosticAttribute.TORRENT_EXACT_MATCH_COUNT,
        DiagnosticAttribute.TORRENT_AMBIGUOUS_MATCH_COUNT,
        DiagnosticAttribute.TORRENT_RELEASE_EXPLICIT_COUNT,
        DiagnosticAttribute.TORRENT_RELEASE_EXACT_COUNT,
        DiagnosticAttribute.TORRENT_SINGLE_READABLE_COUNT,
        DiagnosticAttribute.TORRENT_RELEASE_EXACT_SINGLE_COUNT,
        DiagnosticAttribute.TORRENT_RELEASE_EXACT_READABLE_COUNT,
        DiagnosticAttribute.TORRENT_RELEASE_EXACT_MULTI_READABLE_COUNT,
        DiagnosticAttribute.TORRENT_FILE_TOKEN_COUNT,
        DiagnosticAttribute.TORRENT_FILE_TOKEN_SINGLE_COUNT,
        DiagnosticAttribute.TORRENT_FILE_TITLE_TOKEN_COUNT,
        DiagnosticAttribute.TORRENT_FILE_TITLE_TOKEN_SINGLE_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_EXACT_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_WORK_UNPROVEN_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_CHAPTER_UNPROVEN_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_NO_ARCHIVE_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_IMAGE_DIRECTORY_UNSUPPORTED_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_VOLUME_UNPROVEN_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_AMBIGUOUS_COUNT,
        DiagnosticAttribute.TORRENT_CANDIDATE_METADATA_UNAVAILABLE_COUNT,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..MAX_COUNT }

        DiagnosticAttribute.PROVIDER_PAGE_MISSING_NUMBER_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_UNKNOWN_IDENTITY_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_LOW_CONFIDENCE_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_HINT_CONFLICT_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_UNSAFE_SHAPE_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_RELIABLE_IDENTITY_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_VOLUME_COUNT,
        DiagnosticAttribute.PROVIDER_PAGE_NATIVE_TITLE_BLOCKS_NUMBER_COUNT,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..256L }

        DiagnosticAttribute.PAGE_BYTES,
        DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES,
        DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..64L * 1024 * 1024 }

        DiagnosticAttribute.CANONICAL_CHAPTER_BASE_NUMBER ->
            (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..MAX_COUNT }

        // 1000x scales decimal source chapter numbers without collapsing 1180.5 to 1180.
        DiagnosticAttribute.CHAPTER_NUMBER_MIN_MILLI,
        DiagnosticAttribute.CHAPTER_NUMBER_MAX_MILLI,
        DiagnosticAttribute.PROVIDER_READER_SOURCE_NUMBER_MILLI,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..1_000_000_000L }

        DiagnosticAttribute.PROVIDER_READER_SOURCE_VOLUME ->
            (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0..10_000L }

        DiagnosticAttribute.PROVIDER_VERSION_CODE -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 1..MAX_COUNT }

        DiagnosticAttribute.BROADENED,
        DiagnosticAttribute.MAPPING_REUSED,
        DiagnosticAttribute.IDENTITY_CONFLICT,
        DiagnosticAttribute.RATING_EVIDENCE_DROPPED,
        DiagnosticAttribute.DROPPED_TSUZUKI_RATING_PRESENT,
        DiagnosticAttribute.AUTO_CONFIRM_ATTEMPTED,
        DiagnosticAttribute.AMBIGUOUS,
        DiagnosticAttribute.COVER_PRESENT,
        DiagnosticAttribute.AUTHOR_PRESENT,
        DiagnosticAttribute.ROUTER_RESUMED,
        DiagnosticAttribute.CHAPTER_ID_STORED,
        DiagnosticAttribute.READER_FACET_OBSERVED,
        DiagnosticAttribute.DESCRIPTION_PRESENT,
        DiagnosticAttribute.PROVIDER_COVERAGE_HAS_MORE,
        DiagnosticAttribute.SOURCE_ARTWORK_PRESENT,
        DiagnosticAttribute.CANONICAL_ARTWORK_PRESENT,
        DiagnosticAttribute.REQUEST_DATA_PRESENT,
        DiagnosticAttribute.INITIALIZED,
        DiagnosticAttribute.PROVIDER_READER_LABEL_HAS_VOLUME_MARKER,
        DiagnosticAttribute.PROVIDER_READER_TITLE_IS_VOLUME_CONTAINER,
        DiagnosticAttribute.PROVIDER_READER_TITLE_PRESENT,
        DiagnosticAttribute.COMPLETED,
        DiagnosticAttribute.IDENTITY_VERIFIED,
        DiagnosticAttribute.RATING_PRESENT,
        DiagnosticAttribute.TSUZUKI_RATING_PRESENT,
        DiagnosticAttribute.PROVIDER_RETRYABLE,
        DiagnosticAttribute.TORRENT_VOLUME_REQUESTED,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_FOUND,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_PAGE_FINISHED,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_BRIDGE_RECEIVED,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_BRIDGE_FN,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SUBTLE,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_HMAC,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_AES,
        DiagnosticAttribute.MANGAFIRE_MATERIAL_PREFIX,
        -> value as? DiagnosticAttributeValue.Flag

        DiagnosticAttribute.TORRENT_NO_MATCH_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticTorrentNoMatchReason }
        DiagnosticAttribute.TORRENT_CANDIDATE_MATCH_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticTorrentCandidateMatchReason }
        DiagnosticAttribute.PROVIDER_CANDIDATE_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderCandidateReason }
        DiagnosticAttribute.PROVIDER_DETAIL_OUTCOME -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderDetailOutcome }
        DiagnosticAttribute.CREATOR_ALIAS_QUERY_OUTCOME -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticCreatorAliasQueryOutcome }
        DiagnosticAttribute.PROVIDER_COVERAGE_OUTCOME -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderCoverageOutcome }
        DiagnosticAttribute.PROVIDER_SOURCE_CREATOR_COUNT,
        DiagnosticAttribute.PROVIDER_VERIFIED_CREATOR_COUNT,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0L..8L }
        DiagnosticAttribute.PROVIDER_WORK_VERIFICATION -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderWorkVerification }
        DiagnosticAttribute.PROVIDER_CANONICAL_AUTHOR_STATE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderCanonicalAuthorState }
        DiagnosticAttribute.PROVIDER_CANONICAL_CREDIT_BASIS -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderCanonicalCreditBasis }
        DiagnosticAttribute.PROVIDER_EDITION_QUALIFICATION -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderEditionQualification }
        DiagnosticAttribute.PROVIDER_READER_MAPPED_SOURCE_INELIGIBILITY_REASON ->
            (value as? DiagnosticAttributeValue.Code)
                ?.takeIf { it.value is DiagnosticProviderReaderMappedSourceIneligibilityReason }
        DiagnosticAttribute.PROVIDER_READER_MAPPED_MISSING_PROVIDER_FAMILY ->
            (value as? DiagnosticAttributeValue.Code)
                ?.takeIf { it.value is DiagnosticProviderReaderMappedMissingProviderFamily }
        DiagnosticAttribute.PROVIDER_READER_NO_MATCH_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderReaderNoMatchReason }
        DiagnosticAttribute.READER_AUTHORIZATION_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticReaderAuthorizationReason }
        DiagnosticAttribute.PROVIDER_READER_IDENTITY_REJECTION_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderReaderIdentityRejectionReason }
        DiagnosticAttribute.PROVIDER_READER_OPTION_REJECTION_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderReaderOptionRejectionReason }
        DiagnosticAttribute.PROVIDER_HTTP_FAILURE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderHttpFailure }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SOURCE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialSource }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_STAGE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialStage }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_FAILURE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialFailure }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_JS_ERROR -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialJsError }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_STRATEGY -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialStrategy }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_TRIGGER -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialTrigger }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_FROM -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaFireMaterialScriptFrom }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_STATUS -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 100L..599L }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_SCRIPT_BYTES -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 0L..2_000_000L }
        DiagnosticAttribute.MANGAFIRE_MATERIAL_IMPORT_KEY_CALLS -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 0L..1_000L }
        DiagnosticAttribute.PROVIDER_HTTP_OPERATION -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf {
                it.value in setOf(
                    DiagnosticRouterHttpOperation.SEARCH,
                    DiagnosticRouterHttpOperation.DETAIL,
                    DiagnosticRouterHttpOperation.INVENTORY,
                    DiagnosticRouterHttpOperation.READER_ACCESS,
                )
            }
        DiagnosticAttribute.WEBTOON_SEARCH_SHAPE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticWebtoonSearchShape }
        DiagnosticAttribute.WEBTOON_DOCUMENT_SHAPE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticWebtoonDocumentShape }
        DiagnosticAttribute.WEBCOMICS_RESPONSE_SHAPE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticWebcomicsResponseShape }
        DiagnosticAttribute.PROVIDER_HTTP_REDIRECT_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderHttpRedirectReason }
        DiagnosticAttribute.READER_PRESENTATION_PHASE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticReaderPresentationPhase }
        DiagnosticAttribute.SOURCE_SCHEDULE_REASON -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticSourceScheduleReason }
        DiagnosticAttribute.MANGAALL_NETWORK_SOURCE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticMangaAllNetworkSource }
        DiagnosticAttribute.PROVIDER_RUNTIME_PHASE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderRuntimePhase }
        DiagnosticAttribute.PROVIDER_MALFORMED_STAGE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderMalformedResultStage }
        DiagnosticAttribute.ROUTER_HTTP_OPERATION -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticRouterHttpOperation }
        DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderPageFailureStage }
        DiagnosticAttribute.PROVIDER_BROWSER_FAILURE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderBrowserFailure }
        DiagnosticAttribute.CHAPTER_RECONCILE_PHASE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticChapterReconcilePhase }
        DiagnosticAttribute.CHAPTER_UI_PHASE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticChapterUiPhase }
        DiagnosticAttribute.LOOKUP_DECISION -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticProviderLookupDecision }

        DiagnosticAttribute.WEBCOMICS_SAMPLE_KIND -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { it.value in setOf("query", "candidate") }
        DiagnosticAttribute.WEBCOMICS_SAMPLE_PAGE -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 1..64 }
        DiagnosticAttribute.WEBCOMICS_VARIANT_COUNT -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 0..6 }
        DiagnosticAttribute.WEBCOMICS_QUERY_TITLE,
        DiagnosticAttribute.WEBCOMICS_SEARCH_TITLE,
        DiagnosticAttribute.WEBCOMICS_DETAIL_TITLE,
        DiagnosticAttribute.WEBCOMICS_SEARCH_TITLE_FIELDS,
        DiagnosticAttribute.WEBCOMICS_DETAIL_TITLE_FIELDS,
        DiagnosticAttribute.WEBCOMICS_TITLE_VARIANTS,
        -> (value as? DiagnosticAttributeValue.Text)?.takeIf {
            val maxLength = if (attribute == DiagnosticAttribute.WEBCOMICS_TITLE_VARIANTS) 384 else 160
            it.value.isNotBlank() && it.value.length <= maxLength &&
                !unsafeWebcomicsTitleSample.containsMatchIn(it.value)
        }
        DiagnosticAttribute.WEBCOMICS_SAMPLE_DETAIL_OUTCOME -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf {
                it.value in setOf("NOT_QUERIED", "VERIFIED_WITH_ALIASES", "VERIFIED_NO_ALIASES", "DETAIL_FAILED")
            }
        DiagnosticAttribute.WEBCOMICS_TITLE_MATCH_REASON -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf {
                it.value in setOf(
                    "matched",
                    "rejectedPrefixUnqualified",
                    "rejectedContainsNotPrefix",
                    "rejectedTokenOverlapOnly",
                    "rejectedNoUsableTitle",
                    "rejectedNoTokenOverlap",
                )
            }
        DiagnosticAttribute.PROVIDER_SOURCE_REJECTION_SUMMARY -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { it.value.length in 1..512 && providerSourceRejectionSummaryPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_P2P_LINE -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { isSafeP2pLine(it.value) }
        DiagnosticAttribute.PROVIDER_WORK_ID -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerWorkIdPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_CHAPTER_ID,
        DiagnosticAttribute.PROVIDER_CHAPTER_FIRST_ID,
        DiagnosticAttribute.PROVIDER_CHAPTER_LAST_ID,
        -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerChapterIdPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_WORK_URL -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerWorkUrlPattern.matches(it.value) }
        DiagnosticAttribute.CATALOG_TITLE,
        DiagnosticAttribute.PROVIDER_WORK_TITLE,
        DiagnosticAttribute.PROVIDER_WORK_ALIASES,
        DiagnosticAttribute.PROVIDER_LOOKUP_TITLE,
        -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { text ->
                text.value.length in 1..512 &&
                    text.value.all { char -> char.code >= 32 && char.code != 127 && char.code != 0x2028 }
            }

        DiagnosticAttribute.REQUESTED_LANGUAGE,
        DiagnosticAttribute.LANGUAGE,
        -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { languageTagPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_ID,
        DiagnosticAttribute.ADDON_ID,
        -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerIdPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_VERSION_NAME -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerVersionPattern.matches(it.value) }
        DiagnosticAttribute.PROVIDER_ERROR_CODE -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { providerErrorCodePattern.matches(it.value) }
        DiagnosticAttribute.CHAPTER_ID_KIND -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { it.value in setOf("numeric", "token") }
        DiagnosticAttribute.CANONICAL_TITLE_REF,
        DiagnosticAttribute.CANONICAL_CHAPTER_REF,
        DiagnosticAttribute.MIHON_MANGA_REF,
        DiagnosticAttribute.CATALOG_ITEM_REF,
        DiagnosticAttribute.CATALOG_IDENTITY_REF,
        DiagnosticAttribute.REPRESENTATIVE_ITEM_REF,
        -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf { pseudonymousReferencePattern.matches(it.value) }

        DiagnosticAttribute.RATING_VALUE_PERMYRIAD,
        DiagnosticAttribute.TSUZUKI_RATING_PERMYRIAD,
        -> (value as? DiagnosticAttributeValue.Number)?.takeIf { it.value in 0L..10_000L }
        DiagnosticAttribute.CATALOG_RATING_VALUES -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf {
                it.value.length in 1..512 &&
                    it.value.matches(
                        Regex("[a-zA-Z0-9_.-]{1,64}:[0-9]{1,5}:[vc](;[a-zA-Z0-9_.-]{1,64}:[0-9]{1,5}:[vc])*"),
                    )
            }
        DiagnosticAttribute.METADATA_REJECTION_REASON -> (value as? DiagnosticAttributeValue.Text)
            ?.takeIf {
                it.value in setOf(
                    "disabled", "failed", "empty", "owner_mismatch", "crosswalk_conflict",
                    "reading_staff_disabled", "reading_staff_missing", "reading_staff_timeout",
                    "reading_legacy_crosswalk_unconfirmed", "reading_legacy_crosswalk_conflict",
                )
            }
        DiagnosticAttribute.CONFIDENCE_SCORE -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 0..100 }
        DiagnosticAttribute.CONFIDENCE_BUCKET -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticConfidenceBucket }
        DiagnosticAttribute.ERROR_CATEGORY -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticErrorCategory }
        DiagnosticAttribute.HTTP_STATUS -> (value as? DiagnosticAttributeValue.Number)
            ?.takeIf { it.value in 100L..599L }
        DiagnosticAttribute.CANDIDATE_TYPE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticCandidateType }
        DiagnosticAttribute.CACHE_STATUS -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticCacheStatus }
        DiagnosticAttribute.INVARIANT_CODE -> (value as? DiagnosticAttributeValue.Code)
            ?.takeIf { it.value is DiagnosticInvariantCode }
    }

    private fun String.toAttributeKey(): String = lowercase()

    private fun String.isSafeUuid(): Boolean = uuidPattern.matches(this)

    private const val MAX_DURATION_MILLIS = 24 * 60 * 60 * 1_000L
    private const val MAX_COUNT = 1_000_000L
}
