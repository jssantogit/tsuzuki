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
) {
    enum class Phase { STARTED, SUCCEEDED, FAILED }

    enum class Source { PREFETCH, REQUEST, RETIREMENT }

    enum class Stage { CACHE, HOMEPAGE, SCRIPT, KEYS }

    enum class Failure {
        HOMEPAGE_HTTP,
        HOMEPAGE_CHALLENGE,
        HOMEPAGE_FAILED,
        SCRIPT_MISSING,
        KEY_EXTRACT_TIMEOUT,
        KEY_EXTRACT_FAILED,
        KEY_PARSE_FAILED,
        UNKNOWN,
    }
}
