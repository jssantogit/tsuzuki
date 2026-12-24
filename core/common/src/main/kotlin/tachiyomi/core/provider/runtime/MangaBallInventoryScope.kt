package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Host-only scope derived from the verified package invocation, not a script header. */
data class MangaBallInventoryScope private constructor(val workId: String?, val language: String) {

    /** Lookup obtains the native work ID from the reviewed endpoint request, not from the title. */
    fun forRequest(body: String?): MangaBallInventoryScope? {
        val request = parseObject(body) ?: return null
        val id = request["title_id"] as? JsonPrimitive ?: return null
        if (
            request.keys != setOf("title_id") || !id.isString ||
            !workIdPattern.matches(id.content) || (workId != null && workId != id.content)
        ) {
            return null
        }
        return MangaBallInventoryScope(id.content, language)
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
                request.artifactVersionCode !in 17L..19L ||
                request.capabilityVersion != 1
            ) {
                return null
            }
            val input = parseObject(inputJson) ?: return null
            if (request.capabilityId == "reading.lookup") {
                val language = (input["requestedLanguage"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content ?: return null
                return MangaBallInventoryScope(null, language).takeIf { language in languages }
            }
            if (request.capabilityId !in setOf("reading.chapters", "reading.pages")) return null
            val binding = input["binding"] as? JsonObject ?: return null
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
