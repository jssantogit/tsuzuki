package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Host-only scope derived from the verified package invocation, not a script header. */
data class MangaBallInventoryScope private constructor(val workId: String, val language: String) {

    fun matchesRequest(body: String?): Boolean {
        val request = parseObject(body) ?: return false
        val id = request["title_id"] as? JsonPrimitive ?: return false
        return request.keys == setOf("title_id") && id.isString && id.content == workId
    }

    companion object {
        private val workIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
        private val languages = setOf("en", "pt-br", "pt", "es")

        fun fromInvocation(
            request: ProviderRuntimeInvocationRequest,
            inputJson: String,
        ): MangaBallInventoryScope? {
            if (
                request.providerId != "app.tsuzuki.mangaall" ||
                request.artifactVersionCode != 17L ||
                request.capabilityId != "reading.chapters" ||
                request.capabilityVersion != 1
            ) {
                return null
            }
            val binding = parseObject(inputJson)?.get("binding") as? JsonObject ?: return null
            fun string(key: String): String? = (binding[key] as? JsonPrimitive)
                ?.takeIf { it.isString }?.content
            if (string("providerId") != request.providerId) return null
            val externalId = string("externalWorkId") ?: return null
            if (!externalId.startsWith("mangaball:")) return null
            val id = externalId.removePrefix("mangaball:")
            val language = string("facetId") ?: return null
            if (!workIdPattern.matches(id) || language !in languages) return null
            return MangaBallInventoryScope(id, language)
        }

        private fun parseObject(value: String?): JsonObject? {
            if (value == null || value.length > 4096) return null
            return runCatching { Json.parseToJsonElement(value) as? JsonObject }.getOrNull()
        }
    }
}
