package eu.kanade.tachiyomi.data.track.bangumi.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class BGMCreatorRelation(
    val id: Int,
    val name: String,
    val relation: String,
)

@Serializable
data class BGMCreatorPerson(
    val id: Int,
    val name: String,
    val infobox: List<BGMSubjectInfobox> = emptyList(),
) {
    fun publishedAliases(): List<String> = infobox
        .filter { it.key == "别名" || it.key == "別名" }
        .flatMap { (it.value as? JsonArray).orEmpty() }
        .mapNotNull { raw ->
            val entry = raw as? JsonObject ?: return@mapNotNull null
            val kind = (entry["k"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if (kind !in setOf("罗马字", "羅馬字", "罗马音", "純假名", "纯假名", "英文名")) {
                return@mapNotNull null
            }
            (entry["v"] as? JsonPrimitive)?.contentOrNull?.trim()
        }
        .filter { it.isNotBlank() && it.length <= 128 }
        .distinct()
}
