package eu.kanade.tachiyomi.data.track.kitsu

import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaff
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffPerson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
internal data class KitsuRestCreatorDocument(
    val data: KitsuRestCreatorResource,
    val included: List<KitsuRestCreatorResource> = emptyList(),
    val errors: List<JsonObject> = emptyList(),
) {
    fun toPublicCredits(expectedId: String): KitsuPublicMangaCredits? {
        if (errors.isNotEmpty() || data.type != "manga" || data.id != expectedId) return null
        val subtype = data.attributes?.string("subtype")?.takeIf(String::isNotBlank) ?: return null
        val title = data.attributes.string("canonicalTitle")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val relationships = data.relationships ?: return null
        val refs = mutableListOf<JsonObject>()
        for (key in listOf("staff", "mangaStaff")) {
            val relationship = relationships[key] ?: continue
            val staff = relationship as? JsonObject ?: return null
            val links = staff["links"] as? JsonObject
            if (links?.get("next")?.let { it != JsonNull } == true) return null
            // JSON:API supplies links for relationships that were not included.
            // A links-only alternate staff relationship attests no creator;
            // don't let it invalidate the requested, fully linked collection.
            if ("data" !in staff && links != null) continue
            val page = staff["data"] as? JsonArray ?: return null
            if (page.size > 32) return null
            val pageRefs = page.map { it as? JsonObject ?: return null }
            if (pageRefs.distinct().size != pageRefs.size) return null
            refs += pageRefs
        }
        if (refs.isEmpty() || refs.size > 32) return null
        val resources = included.groupBy { it.type to it.id }
        val seen = mutableSetOf<Pair<String, String>>()
        val nodes = mutableListOf<KitsuMangaStaff>()
        for (link in refs.distinct()) {
            val type = link.string("type") ?: return null
            val id = link.string("id")?.takeIf(String::isNotBlank) ?: return null
            if (type !in setOf("mediaStaff", "mangaStaff", "manga-staff") || !seen.add(type to id)) return null
            val credit = resources[type to id]?.singleOrNull() ?: return null
            val role = credit.attributes?.string("role")?.takeIf(String::isNotBlank) ?: return null
            for (relationship in listOf("manga", "media")) {
                val relation = credit.relationships?.get(relationship) ?: continue
                val owner = (relation as? JsonObject ?: return null)["data"]
                if (owner != null && owner != JsonNull) {
                    val ownerRef = owner as? JsonObject ?: return null
                    if (ownerRef.string("type") != "manga" || ownerRef.string("id") != expectedId) return null
                }
            }
            val personRef = (credit.relationships?.get("person") as? JsonObject)?.get("data") as? JsonObject
                ?: return null
            val personId = personRef.string("id")?.takeIf(String::isNotBlank) ?: return null
            if (personRef.string("type") != "people") return null
            val person = resources["people" to personId]?.singleOrNull() ?: return null
            val name = person.attributes?.string("name") ?: return null
            if (name.isBlank() || name.length > 128) return null
            nodes += KitsuMangaStaff(role, KitsuMangaStaffPerson(name))
        }
        return KitsuPublicMangaCredits(
            expectedId,
            subtype,
            KitsuPublicStaffConnection(nodes, KitsuPublicStaffPageInfo(false)),
            KitsuPublicMangaTitles(title),
        )
    }
}

@Serializable
internal data class KitsuRestCreatorResource(
    val id: String,
    val type: String,
    val attributes: JsonObject? = null,
    val relationships: JsonObject? = null,
)

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
