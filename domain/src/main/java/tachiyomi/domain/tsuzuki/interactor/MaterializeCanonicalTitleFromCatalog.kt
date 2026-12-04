package tachiyomi.domain.tsuzuki.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.artwork.model.TitleArtworkObservation
import tachiyomi.domain.tsuzuki.artwork.repository.TitleArtworkRepository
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
) {

    @Inject
    constructor(
        materializeCanonicalTitle: MaterializeCanonicalTitle,
        reportedChapterCountRepository: ReportedChapterCountRepository,
        titleFormatObservationRepository: TitleFormatObservationRepository,
        titleArtworkRepository: TitleArtworkRepository,
        titleNameObservationRepository: TitleNameObservationRepository,
    ) : this(
        materializeCanonicalTitle = materializeCanonicalTitle,
        reportedChapterCountRepository = reportedChapterCountRepository,
        clock = { Clock.System.now().toEpochMilliseconds() },
        titleFormatObservationRepository = titleFormatObservationRepository,
        titleArtworkRepository = titleArtworkRepository,
        titleNameObservationRepository = titleNameObservationRepository,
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

    suspend fun execute(catalogItem: CatalogItem): CanonicalTitle {
        require(catalogItem.allowsPersistentCatalogContent()) {
            "Catalog item requires independently sourced metadata before persistent materialization"
        }
        val materializedTitle = materializeCanonicalTitle.fromCatalog(
            displayTitle = catalogItem.preferredDisplayTitle(),
            provider = catalogItem.provider,
            externalId = catalogItem.providerId,
            externalIds = catalogItem.safeExternalIdsOrNull().orEmpty(),
        )
        val title = refreshDisplayTitleFromIndependentSource(materializedTitle, catalogItem)
        val now = clock()
        reportedChapterCountRepository?.upsert(
            ReportedChapterCount(
                canonicalTitleId = title.id,
                provider = catalogItem.provider,
                chapterCount = catalogItem.chapterCount?.takeIf { it > 0 },
                updatedAt = now,
            ),
        )
        val nativeFormat = catalogItem.metadataEvidence.firstOrNull {
            it.provider == catalogItem.provider && it.providerWorkId == catalogItem.providerId
        }?.format ?: catalogItem.format.takeIf {
            catalogItem.metadataEvidence.isEmpty() &&
                !catalogItem.identityConflict &&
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

    private suspend fun refreshDisplayTitleFromIndependentSource(
        title: CanonicalTitle,
        catalogItem: CatalogItem,
    ): CanonicalTitle {
        val repository = titleNameObservationRepository ?: return title
        if (catalogItem.safeExternalIdsOrNull() == null) return title
        val currentNameHasIndependentEvidence = repository.getByTitle(title.id).any { observation ->
            !observation.provider.equals("anilist", ignoreCase = true) &&
                normalizeForDiscovery(observation.value) == normalizeForDiscovery(title.displayTitle)
        }
        if (currentNameHasIndependentEvidence) return title
        return materializeCanonicalTitle.updateDisplayTitleIfUnchanged(
            title = title,
            displayTitle = catalogItem.preferredDisplayTitle(),
        )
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
        val observedNames = if (nativeEvidence.isNotEmpty()) {
            sequenceOf("primary" to primary) +
                nativeEvidence.asSequence()
                    .filterNot { it.sourceKey == "primary" }
                    .map { it.sourceKey to it.value }
        } else if (
            catalogItem.identityConflict ||
            catalogItem.safeExternalIdsOrNull() == null ||
            catalogItem.titles.keys.any { it.startsWith("source:") }
        ) {
            sequenceOf("primary" to catalogItem.title)
        } else {
            sequenceOf("primary" to catalogItem.title) +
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
