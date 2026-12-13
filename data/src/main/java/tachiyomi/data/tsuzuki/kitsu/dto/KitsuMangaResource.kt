package tachiyomi.data.tsuzuki.kitsu.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class KitsuMangaResource(
    val id: String,
    val type: String,
    val attributes: KitsuMangaAttributes = KitsuMangaAttributes(),
    val relationships: KitsuMangaRelationships = KitsuMangaRelationships(),
)

@Serializable
data class KitsuMangaRelationships(
    val mappings: KitsuResourceIdentifierCollection = KitsuResourceIdentifierCollection(),
    val mangaStaff: KitsuResourceIdentifierCollection = KitsuResourceIdentifierCollection(),
    val staff: KitsuResourceIdentifierCollection = KitsuResourceIdentifierCollection(),
)

@Serializable
data class KitsuResourceIdentifierCollection(
    val data: List<KitsuResourceIdentifier> = emptyList(),
    val links: JsonObject? = null,
)
