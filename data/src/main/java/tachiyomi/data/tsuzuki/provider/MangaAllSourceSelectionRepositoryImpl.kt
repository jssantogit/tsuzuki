package tachiyomi.data.tsuzuki.provider

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllSourceSelection
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllSourceSelectionRepository
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class MangaAllSourceSelectionRepositoryImpl(
    private val database: Database,
) : MangaAllSourceSelectionRepository {

    override suspend fun get(canonicalTitleId: String, language: String): MangaAllSourceSelection? =
        database.tsuzuki_mangaall_source_selectionsQueries.getMangaAllSourceSelection(
            canonicalTitleId = canonicalTitleId,
            language = language,
        ) { titleId, facet, workId, selectedAt ->
            MangaAllSourceSelection(
                canonicalTitleId = titleId,
                ref = ProviderBindingRef(
                    providerId = ProviderId("app.tsuzuki.mangaall"),
                    facetId = facet,
                    externalWorkId = workId,
                ),
                selectedAt = selectedAt,
            )
        }.awaitAsOneOrNull()

    override suspend fun getLatest(canonicalTitleId: String): MangaAllSourceSelection? =
        database.tsuzuki_mangaall_source_selectionsQueries.getLatestMangaAllSourceSelection(
            canonicalTitleId = canonicalTitleId,
        ) { titleId, facet, workId, selectedAt ->
            MangaAllSourceSelection(
                canonicalTitleId = titleId,
                ref = ProviderBindingRef(
                    providerId = ProviderId("app.tsuzuki.mangaall"),
                    facetId = facet,
                    externalWorkId = workId,
                ),
                selectedAt = selectedAt,
            )
        }.awaitAsOneOrNull()

    override suspend fun getRelease(
        canonicalTitleId: String,
        canonicalChapterId: String,
        ref: ProviderBindingRef,
    ): String? {
        val language = ref.facetId ?: return null
        if (ref.providerId.value != "app.tsuzuki.mangaall") return null
        return database.tsuzuki_mangaall_chapter_releasesQueries.getMangaAllChapterRelease(
            canonicalTitleId = canonicalTitleId,
            canonicalChapterId = canonicalChapterId,
            language = language,
            externalWorkId = ref.externalWorkId,
        ).awaitAsOneOrNull()
    }

    override suspend fun selectRelease(
        canonicalTitleId: String,
        option: ProviderChapterReadingOption,
        at: Long,
    ): Boolean {
        val ref = option.bindingRef()
        val language = ref.facetId ?: return false
        if (ref.providerId.value != "app.tsuzuki.mangaall" || at < 0) return false
        if (get(canonicalTitleId, language)?.ref != ref) return false
        // SQL checks saved work and exact mapped provisional chapter evidence.
        // Never grant research fingerprints.
        database.tsuzuki_mangaall_chapter_releasesQueries.selectMangaAllChapterRelease(
            canonicalChapterId = option.canonicalChapterId,
            language = language,
            externalWorkId = ref.externalWorkId,
            providerChapterId = option.providerChapterId,
            selectedAt = at,
            canonicalTitleId = canonicalTitleId,
            producerId = ref.evidenceProducerId(),
            catalogIdentityFingerprint = null,
        )
        return get(canonicalTitleId, language)?.ref == ref &&
            getRelease(canonicalTitleId, option.canonicalChapterId, ref) == option.providerChapterId
    }

    override suspend fun select(choice: MangaAllSourceSelection): Boolean = database.transactionWithResult {
        val language = choice.ref.facetId ?: return@transactionWithResult false
        val anchors = database.providerBibliographicAnchors(choice.canonicalTitleId)
        database.tsuzuki_mangaall_source_selectionsQueries.selectMangaAllSource(
            canonicalTitleId = choice.canonicalTitleId,
            language = language,
            externalWorkId = choice.ref.externalWorkId,
            selectedAt = choice.selectedAt,
            currentCatalogFingerprint = catalogIdentityFingerprint(anchors),
        )
        // The fingerprint and the guarded INSERT share one SQLite transaction.
        // An old research fingerprint or a stale catalog association cannot
        // authorize a new selection. Existing explicit preferences remain stored.
        // Re-selecting the same source with an older timestamp is idempotent;
        // never overwrite the newer saved choice.
        get(choice.canonicalTitleId, language)?.ref == choice.ref
    }
}
