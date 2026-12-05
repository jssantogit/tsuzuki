package tachiyomi.data.tsuzuki.catalog

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun JsonObject.sparqlBindings(): JsonArray = this["results"]?.jsonObject
    ?.get("bindings")?.jsonArray ?: JsonArray(emptyList())

internal fun JsonObject.sparqlValue(key: String): String? = this[key]?.jsonObject
    ?.get("value")?.jsonPrimitive?.contentOrNull

internal fun JsonObject.commonsCategoryFileTitles(): List<String> = this["query"]?.jsonObject
    ?.get("categorymembers")?.jsonArray.orEmpty()
    .mapNotNull { member ->
        val entry = member.jsonObject
        val namespace = entry["ns"]?.jsonPrimitive?.intOrNull
        val title = entry["title"]?.jsonPrimitive?.contentOrNull
            ?: return@mapNotNull null
        if (namespace != null && namespace != 6) return@mapNotNull null
        val fileTitle = when {
            title.startsWith("File:") -> title.removePrefix("File:")
            namespace == 6 && ':' !in title -> title
            else -> null
        }
        fileTitle?.trim()?.takeIf(String::isNotBlank)
    }
    .distinct()
