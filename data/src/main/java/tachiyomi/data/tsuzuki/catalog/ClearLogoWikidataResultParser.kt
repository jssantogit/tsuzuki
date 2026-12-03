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
