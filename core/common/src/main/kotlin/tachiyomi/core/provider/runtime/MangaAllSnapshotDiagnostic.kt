package tachiyomi.core.provider.runtime

import kotlinx.coroutines.CancellationException

enum class MangaAllSnapshotOperation {
    START,
    NEXT,
}

enum class MangaAllSnapshotStage {
    SCOPE,
    TRANSPORT,
    RESOURCE,
    PARSE,
    COMPACT,
    STORAGE_PREPARE,
    STORAGE_WRITE,
    INDEX,
    CURSOR,
    PAGE,
}

enum class MangaAllSnapshotFailure {
    RESOURCE_LIMIT,
    ACCESS_POLICY,
    HOST_SERVICE,
    UNEXPECTED,
}

/** Host-private, opt-in diagnostic. No messages, IDs, URLs, or response content. */
data class MangaAllSnapshotDiagnostic(
    val operation: MangaAllSnapshotOperation,
    val stage: MangaAllSnapshotStage,
    val failure: MangaAllSnapshotFailure,
)

internal suspend fun <T> observeMangaAllSnapshot(
    operation: MangaAllSnapshotOperation,
    sink: (MangaAllSnapshotDiagnostic) -> Unit,
    block: suspend ((MangaAllSnapshotStage) -> Unit) -> T,
): T {
    var stage = MangaAllSnapshotStage.SCOPE
    return try {
        block { stage = it }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val failure = when (error) {
            is ProviderResourceLimitException -> MangaAllSnapshotFailure.RESOURCE_LIMIT
            is SecurityException -> MangaAllSnapshotFailure.ACCESS_POLICY
            is ProviderHostServiceException -> MangaAllSnapshotFailure.HOST_SERVICE
            else -> MangaAllSnapshotFailure.UNEXPECTED
        }
        try {
            sink(MangaAllSnapshotDiagnostic(operation, stage, failure))
        } catch (_: Exception) {
            // A diagnostic observer must not replace the original failure.
        }
        throw error
    }
}
