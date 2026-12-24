package tachiyomi.core.provider.runtime

/**
 * Closed, content-free progress for MangaFire v2 material acquisition.
 * Keys, cookies, script URLs and response bodies never appear here.
 */
data class MangaFireV2MaterialDiagnostic(
    val phase: Phase,
    val source: Source,
    val stage: Stage,
    val failure: Failure? = null,
    val durationMs: Long,
    val scriptFound: Boolean? = null,
    val scriptStatus: Int? = null,
    val scriptBytes: Long? = null,
    val pageFinished: Boolean? = null,
    val importKeyCalls: Int? = null,
    val bridgeReceived: Boolean? = null,
    val bridgeFn: Boolean? = null,
    val jsError: JsError? = null,
    val strategy: Strategy? = null,
    val subtle: Boolean? = null,
    val hmac: Boolean? = null,
    val aes: Boolean? = null,
    val prefix: Boolean? = null,
    val trigger: Trigger? = null,
    val scriptFrom: ScriptFrom? = null,
) {
    enum class Phase { STARTED, SUCCEEDED, FAILED }

    enum class Source { PREFETCH, REQUEST, RETIREMENT }

    enum class Stage { CACHE, HOMEPAGE, SCRIPT, WEBVIEW, IMPORT_KEY, BRIDGE, KEYS }

    enum class Failure {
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

    enum class JsError {
        NONE,
        SUBTLE_MISSING,
        MODULE_IMPORT,
        BRIDGE_MISSING,
        OTHER,
    }

    enum class Strategy {
        LIVE_PAGE,
        MODULE_TRIGGER,
    }

    enum class Trigger {
        OK,
        NO_SCRIPT,
        NO_SIGN_EXPORT,
        SIGN_FAILED,
        NO_HOOK,
        SUBTLE_MISSING,
    }

    enum class ScriptFrom {
        PASSED,
        SCRIPT,
        MODULEPRELOAD,
        RESOURCE,
        NONE,
    }
}
