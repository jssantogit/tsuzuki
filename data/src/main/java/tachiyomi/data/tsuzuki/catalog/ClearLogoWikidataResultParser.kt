package tachiyomi.data.tsuzuki.catalog

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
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
        val title = member.jsonObject["title"]?.jsonPrimitive?.contentOrNull
            ?: return@mapNotNull null
        title.takeIf { it.startsWith("File:") }
            ?.removePrefix("File:")
            ?.trim()
            ?.takeIf(String::isNotBlank)
    }
    .distinct()
