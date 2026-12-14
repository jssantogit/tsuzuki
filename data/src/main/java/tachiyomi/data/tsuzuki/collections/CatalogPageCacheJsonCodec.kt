package tachiyomi.data.tsuzuki.collections

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence

object CatalogPageCacheJsonCodec {

    private const val SCHEMA_VERSION = 6

    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    fun encode(page: CatalogPage): String {
        return json.encodeToString(
            CachePayload(
                schemaVersion = SCHEMA_VERSION,
                items = page.items.map(CacheItem::fromDomain),
                hasNextPage = page.hasNextPage,
                totalCount = page.totalCount,
            ),
        )
    }

    fun decode(encoded: String): CatalogPage {
        val payload = json.decodeFromString<CachePayload>(encoded)
        require(payload.schemaVersion in 2..SCHEMA_VERSION) {
            "Unsupported catalog cache payload schemaVersion: ${payload.schemaVersion}"
        }
        return CatalogPage(
            items = payload.items.map(CacheItem::toDomain),
            hasNextPage = payload.hasNextPage,
            totalCount = payload.totalCount,
        )
    }

    @Serializable
    private data class CachePayload(
        val schemaVersion: Int,
        val items: List<CacheItem>,
        val hasNextPage: Boolean,
        val totalCount: Int? = null,
    )

    @Serializable
    private data class CacheItem(
        val provider: String,
        val providerId: String,
        val title: String,
        val titles: Map<String, String> = emptyMap(),
        val synopsis: String? = null,
        val coverUrl: String? = null,
        val bannerUrl: String? = null,
        val status: String,
        val format: String,
        val score: CacheScore? = null,
        val externalIds: Map<String, String> = emptyMap(),
        val authors: List<String> = emptyList(),
        val artists: List<String> = emptyList(),
        val genres: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val publishers: List<String> = emptyList(),
        val magazines: List<String> = emptyList(),
        val categories: List<String> = emptyList(),
        val demographics: List<String> = emptyList(),
        val country: String? = null,
        val popularity: Long? = null,
        val favorites: Long? = null,
        val rank: Double? = null,
        val startDate: String? = null,
        val endDate: String? = null,
        val chapterCount: Int? = null,
        val volumeCount: Int? = null,
        val tagEvidence: List<CacheTagEvidence> = emptyList(),
        val identityConflict: Boolean = false,
        val titleEvidence: List<CacheTitleEvidence> = emptyList(),
        val identityEvidence: List<CacheIdentityEvidence> = emptyList(),
        val metadataEvidence: List<CacheMetadataEvidence> = emptyList(),
    ) {
        fun toDomain(): CatalogItem = CatalogItem(
            provider = provider,
            providerId = providerId,
            title = title,
            titles = titles,
            synopsis = synopsis,
            coverUrl = coverUrl,
            bannerUrl = bannerUrl,
            status = CatalogItemStatus.valueOf(status),
            format = CatalogItemFormat.valueOf(format),
            score = score?.toDomain(),
            externalIds = externalIds,
            authors = authors,
            artists = artists,
            genres = genres,
            tags = tags,
            publishers = publishers,
            magazines = magazines,
            categories = categories,
            demographics = demographics,
            country = country,
            popularity = popularity,
            favorites = favorites,
            rank = rank,
            startDate = startDate,
            endDate = endDate,
            chapterCount = chapterCount,
            volumeCount = volumeCount,
            tagEvidence = tagEvidence.map(CacheTagEvidence::toDomain),
            identityConflict = identityConflict,
            hasIdentityConflict = identityConflict,
            titleEvidence = titleEvidence.map(CacheTitleEvidence::toDomain),
            identityEvidence = identityEvidence.map(CacheIdentityEvidence::toDomain),
            metadataEvidence = metadataEvidence.map(CacheMetadataEvidence::toDomain),
        )

        companion object {
            fun fromDomain(item: CatalogItem): CacheItem = CacheItem(
                provider = item.provider,
                providerId = item.providerId,
                title = item.title,
                titles = item.titles,
                synopsis = item.synopsis,
                coverUrl = item.coverUrl,
                bannerUrl = item.bannerUrl,
                status = item.status.name,
                format = item.format.name,
                score = item.score?.let(CacheScore::fromDomain),
                externalIds = item.externalIds,
                authors = item.authors,
                artists = item.artists,
                genres = item.genres,
                tags = item.tags,
                publishers = item.publishers,
                magazines = item.magazines,
                categories = item.categories,
                demographics = item.demographics,
                country = item.country,
                popularity = item.popularity,
                favorites = item.favorites,
                rank = item.rank,
                startDate = item.startDate,
                endDate = item.endDate,
                chapterCount = item.chapterCount,
                volumeCount = item.volumeCount,
                tagEvidence = item.tagEvidence.map(CacheTagEvidence::fromDomain),
                identityConflict = item.identityConflict || item.hasIdentityConflict,
                titleEvidence = item.titleEvidence.map(CacheTitleEvidence::fromDomain),
                identityEvidence = item.identityEvidence.map(CacheIdentityEvidence::fromDomain),
                metadataEvidence = item.metadataEvidence.map(CacheMetadataEvidence::fromDomain),
            )
        }
    }

    @Serializable
    private data class CacheMetadataEvidence(
        val provider: String,
        val providerWorkId: String,
        val format: String,
        val country: String? = null,
    ) {
        fun toDomain(): CatalogMetadataEvidence = CatalogMetadataEvidence(
            provider = provider,
            providerWorkId = providerWorkId,
            format = CatalogItemFormat.valueOf(format),
            country = country,
        )

        companion object {
            fun fromDomain(metadata: CatalogMetadataEvidence): CacheMetadataEvidence = CacheMetadataEvidence(
                provider = metadata.provider,
                providerWorkId = metadata.providerWorkId,
                format = metadata.format.name,
                country = metadata.country,
            )
        }
    }

    @Serializable
    private data class CacheIdentityEvidence(
        val sourceProvider: String,
        val sourceWorkId: String,
        val targetProvider: String,
        val targetWorkId: String,
    ) {
        fun toDomain(): CatalogIdentityEvidence = CatalogIdentityEvidence(
            sourceProvider = sourceProvider,
            sourceWorkId = sourceWorkId,
            targetProvider = targetProvider,
            targetWorkId = targetWorkId,
        )

        companion object {
            fun fromDomain(identity: CatalogIdentityEvidence): CacheIdentityEvidence = CacheIdentityEvidence(
                sourceProvider = identity.sourceProvider,
                sourceWorkId = identity.sourceWorkId,
                targetProvider = identity.targetProvider,
                targetWorkId = identity.targetWorkId,
            )
        }
    }

    @Serializable
    private data class CacheTitleEvidence(
        val provider: String,
        val providerWorkId: String,
        val sourceKey: String,
        val value: String,
    ) {
        fun toDomain(): CatalogTitleEvidence = CatalogTitleEvidence(
            provider = provider,
            providerWorkId = providerWorkId,
            sourceKey = sourceKey,
            value = value,
        )

        companion object {
            fun fromDomain(title: CatalogTitleEvidence): CacheTitleEvidence = CacheTitleEvidence(
                provider = title.provider,
                providerWorkId = title.providerWorkId,
                sourceKey = title.sourceKey,
                value = title.value,
            )
        }
    }

    @Serializable
    private data class CacheTagEvidence(
        val provider: String,
        val providerWorkId: String,
        val providerTagId: String,
        val label: String,
        val relevance: Int? = null,
        val isSpoiler: Boolean? = null,
        val category: String? = null,
        val isGeneralSpoiler: Boolean? = null,
        val isAdult: Boolean? = null,
    ) {
        fun toDomain(): CatalogTagEvidence = CatalogTagEvidence(
            provider = provider,
            providerWorkId = providerWorkId,
            providerTagId = providerTagId,
            label = label,
            relevance = relevance,
            isSpoiler = isSpoiler,
            category = category,
            isGeneralSpoiler = isGeneralSpoiler,
            isAdult = isAdult,
        )

        companion object {
            fun fromDomain(tag: CatalogTagEvidence): CacheTagEvidence = CacheTagEvidence(
                provider = tag.provider,
                providerWorkId = tag.providerWorkId,
                providerTagId = tag.providerTagId,
                label = tag.label,
                relevance = tag.relevance,
                isSpoiler = tag.isSpoiler,
                category = tag.category,
                isGeneralSpoiler = tag.isGeneralSpoiler,
                isAdult = tag.isAdult,
            )
        }
    }

    @Serializable
    private data class CacheScore(
        val provider: String,
        val value: Double,
        val maxValue: Double,
        val voteCount: Int? = null,
    ) {
        fun toDomain(): CatalogScore = CatalogScore(
            provider = provider,
            value = value,
            maxValue = maxValue,
            voteCount = voteCount,
        )

        companion object {
            fun fromDomain(score: CatalogScore): CacheScore = CacheScore(
                provider = score.provider,
                value = score.value,
                maxValue = score.maxValue,
                voteCount = score.voteCount,
            )
        }
    }
}
