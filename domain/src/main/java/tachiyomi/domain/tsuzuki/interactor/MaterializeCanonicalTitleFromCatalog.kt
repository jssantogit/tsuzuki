package tachiyomi.domain.tsuzuki.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.artwork.model.TitleArtworkObservation
import tachiyomi.domain.tsuzuki.artwork.repository.TitleArtworkRepository
import tachiyomi.domain.tsuzuki.catalog.interactor.ResolveIndependentCatalogItemForPersistence
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.allowsPersistentCatalogContent
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.library.model.TitleFormatObservation
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import tachiyomi.domain.tsuzuki.repository.TitleFormatObservationRepository
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository
import kotlin.time.Clock

class MaterializeCanonicalTitleFromCatalog internal constructor(
    private val materializeCanonicalTitle: MaterializeCanonicalTitle,
    private val reportedChapterCountRepository: ReportedChapterCountRepository?,
    private val clock: () -> Long,
    private val titleFormatObservationRepository: TitleFormatObservationRepository? = null,
    private val titleArtworkRepository: TitleArtworkRepository? = null,
    private val titleNameObservationRepository: TitleNameObservationRepository? = null,
    private val resolveIndependentCatalogItemForPersistence: ResolveIndependentCatalogItemForPersistence? = null,
) {

    @Inject
    constructor(
        materializeCanonicalTitle: MaterializeCanonicalTitle,
        reportedChapterCountRepository: ReportedChapterCountRepository,
        titleFormatObservationRepository: TitleFormatObservationRepository,
        titleArtworkRepository: TitleArtworkRepository,
        titleNameObservationRepository: TitleNameObservationRepository,
        resolveIndependentCatalogItemForPersistence: ResolveIndependentCatalogItemForPersistence,
    ) : this(
        materializeCanonicalTitle = materializeCanonicalTitle,
        reportedChapterCountRepository = reportedChapterCountRepository,
        clock = { Clock.System.now().toEpochMilliseconds() },
        titleFormatObservationRepository = titleFormatObservationRepository,
        titleArtworkRepository = titleArtworkRepository,
        titleNameObservationRepository = titleNameObservationRepository,
        resolveIndependentCatalogItemForPersistence = resolveIndependentCatalogItemForPersistence,
    )

    constructor(
        materializeCanonicalTitle: MaterializeCanonicalTitle,
        reportedChapterCountRepository: ReportedChapterCountRepository,
    ) : this(
        materializeCanonicalTitle = materializeCanonicalTitle,
        reportedChapterCountRepository = reportedChapterCountRepository,
        clock = { Clock.System.now().toEpochMilliseconds() },
        titleFormatObservationRepository = null,
        titleNameObservationRepository = null,
    )

    internal constructor(
        materializeCanonicalTitle: MaterializeCanonicalTitle,
    ) : this(
        materializeCanonicalTitle = materializeCanonicalTitle,
        reportedChapterCountRepository = null,
        clock = { Clock.System.now().toEpochMilliseconds() },
        titleFormatObservationRepository = null,
        titleNameObservationRepository = null,
    )

    suspend fun execute(
        catalogItem: CatalogItem,
        searchEvidence: SearchDuplicateEvidence? = null,
    ): CanonicalTitle {
        val persistentItem = if (catalogItem.provider.equals("anilist", ignoreCase = true)) {
            resolveIndependentCatalogItemForPersistence?.execute(catalogItem, searchEvidence)
                ?: catalogItem
        } else {
            catalogItem
        }
        return materializeVerifiedCatalogItem(persistentItem)
    }

    private suspend fun materializeVerifiedCatalogItem(catalogItem: CatalogItem): CanonicalTitle {
        require(catalogItem.allowsPersistentCatalogContent()) {
            "Catalog item requires valid provider provenance"
        }
        val safeIds = catalogItem.safeExternalIdsOrNull()
        val materialized = materializeCanonicalTitle.fromCatalog(
            displayTitle = catalogItem.preferredDisplayTitle(),
            provider = catalogItem.provider,
            externalId = catalogItem.providerId,
            externalIds = safeIds.orEmpty(),
        )
        val title = if (safeIds != null && titleNameObservationRepository != null) {
            materializeCanonicalTitle.replaceLegacyAniListDisplayTitleIfUnchanged(
                materialized,
                catalogItem.preferredDisplayTitle(),
            )
        } else {
            materialized
        }
        val now = clock()
        // Search rows can omit an extent already acquired from native details.
        // Absence is not a correction of a previously reported positive count.
        catalogItem.chapterCount?.takeIf { it > 0 }?.let { count ->
            reportedChapterCountRepository?.upsert(
                ReportedChapterCount(
                    canonicalTitleId = title.id,
                    provider = catalogItem.provider,
                    chapterCount = count,
                    updatedAt = now,
                ),
            )
        }
        val nativeFormat = catalogItem.metadataEvidence.firstOrNull {
            it.provider == catalogItem.provider && it.providerWorkId == catalogItem.providerId
        }?.format ?: catalogItem.format.takeIf {
            catalogItem.metadataEvidence.isEmpty() && safeIds != null &&
                catalogItem.titles.keys.none { key -> key.startsWith("source:") }
        }
        if (nativeFormat != null && nativeFormat != CatalogItemFormat.UNKNOWN) {
            titleFormatObservationRepository?.upsert(
                TitleFormatObservation(
                    canonicalTitleId = title.id,
                    provider = catalogItem.provider,
                    format = nativeFormat,
                    updatedAt = now,
                ),
            )
        }
        persistTitleNames(
            title = title,
            catalogItem = catalogItem,
            updatedAt = now,
        )
        val coverUrl = catalogItem.coverUrl?.takeIf(String::isNotBlank)
        val bannerUrl = catalogItem.bannerUrl?.takeIf(String::isNotBlank)
        if (coverUrl != null || bannerUrl != null) {
            titleArtworkRepository?.upsert(
                TitleArtworkObservation(
                    canonicalTitleId = title.id,
                    provider = catalogItem.provider,
                    coverUrl = coverUrl,
                    bannerUrl = bannerUrl,
                    updatedAt = now,
                ),
            )
        }
        return title
    }

    private suspend fun persistTitleNames(
        title: CanonicalTitle,
        catalogItem: CatalogItem,
        updatedAt: Long,
    ) {
        val repository = titleNameObservationRepository ?: return
        val seen = linkedSetOf(normalizeForDiscovery(title.displayTitle))
        val nativeEvidence = catalogItem.titleEvidence.filter {
            it.provider == catalogItem.provider && it.providerWorkId == catalogItem.providerId
        }
        val primary = nativeEvidence.firstOrNull { it.sourceKey == "primary" }?.value ?: catalogItem.title
        val observedNames = when {
            nativeEvidence.isNotEmpty() -> sequenceOf("primary" to primary) +
                nativeEvidence.asSequence()
                    .filterNot { it.sourceKey == "primary" }
                    .map { it.sourceKey to it.value }
            catalogItem.safeExternalIdsOrNull() == null ||
                catalogItem.titles.keys.any { it.startsWith("source:") } -> sequenceOf("primary" to catalogItem.title)
            else -> sequenceOf("primary" to catalogItem.title) +
                catalogItem.titles.asSequence().map { it.key to it.value }
        }
        observedNames.forEach { (rawSourceKey, rawValue) ->
            val sourceKey = rawSourceKey.trim()
            val value = rawValue.trim()
            if (sourceKey.isEmpty() || value.isEmpty()) return@forEach
            if (!seen.add(normalizeForDiscovery(value))) return@forEach
            repository.upsert(
                TitleNameObservation(
                    canonicalTitleId = title.id,
                    provider = catalogItem.provider,
                    sourceKey = sourceKey,
                    value = value,
                    updatedAt = updatedAt,
                ),
            )
        }
    }

    private fun normalizeForDiscovery(value: String): String = value.trim().lowercase()
}
