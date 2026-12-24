package tachiyomi.core.provider.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/**
 * Short-lived, in-memory transport snapshot for code17/18/19 adapters that download the
 * entire public inventory for each page. Only a successful runtime response can
 * associate that snapshot with its exact next cursor. A fresh scan always fetches
 * from the network. This cache is not a source association or Reader grant.
 */
class MangaAllInventoryContinuationCache(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    internal data class Scope(
        val packageDigest: List<Byte>,
        val versionCode: Long,
        val configuration: String,
        val source: String,
        val work: String,
        val language: String,
    ) {
        fun validCursor(cursor: String): Boolean {
            val prefix = if (source == "mangaball") "b1:$work:$language:" else "a1:$work:"
            if (!cursor.startsWith(prefix)) return false
            val suffix = cursor.removePrefix(prefix)
            if (!Regex("[a-f0-9]{8}:[1-9][0-9]{0,4}").matches(suffix)) return false
            return suffix.substringAfter(':').toInt() < 16_000
        }

        fun matches(request: ProviderHttpRequest): Boolean {
            if (request.headers.keys.any { it.equals("Authorization", true) || it.equals("Cookie", true) }) {
                return false
            }
            val url = request.url.toHttpUrlOrNull() ?: return false
            if (source == "mangaball") {
                if (!MangaBallResponseProjection.applies("app.tsuzuki.mangaall", request.method, url)) return false
                val body = parseObject(request.body ?: return false) ?: return false
                return body.keys == setOf("title_id") && body.string("title_id") == work
            }
            return MangaAllChapterResponseProjection.shape(request.method, url) ==
                MangaAllChapterResponseProjection.Shape.ATSUMARU && url.queryParameter("mangaId") == work
        }
    }

    internal data class Key(val scope: Scope, val cursor: String)
    internal data class Snapshot(val request: ProviderHttpRequest, val envelope: String, val acquiredAt: Long)

    private val entries = LinkedHashMap<Key, Snapshot>(8, 0.75f, true)
    private var retainedChars = 0

    @Synchronized
    private fun remove(key: Key) {
        entries.remove(key)?.let { retainedChars -= it.envelope.length }
    }

    @Synchronized
    private fun prune() {
        val now = nowMillis()
        entries.keys.toList().forEach { key ->
            val snapshot = entries[key] ?: return@forEach
            if (now - snapshot.acquiredAt !in 0 until TTL_MILLIS) remove(key)
        }
    }

    @Synchronized
    private fun find(key: Key): Snapshot? {
        prune()
        return entries[key]
    }

    @Synchronized
    private fun publish(previous: Key?, next: Key?, snapshot: Snapshot?) {
        prune()
        if (previous != null) remove(previous)
        if (next == null || snapshot == null || nowMillis() - snapshot.acquiredAt !in 0 until TTL_MILLIS) return
        remove(next)
        while (entries.isNotEmpty() &&
            (entries.size >= MAX_ENTRIES || retainedChars + snapshot.envelope.length > MAX_RETAINED_CHARS)
        ) {
            remove(entries.keys.first())
        }
        if (snapshot.envelope.length > MAX_RETAINED_CHARS) return
        entries[next] = snapshot
        retainedChars += snapshot.envelope.length
    }

    fun open(
        request: ProviderRuntimeInvocationRequest,
        inputJson: String,
        packageBytes: ByteArray,
    ): Session? {
        if (request.providerId != "app.tsuzuki.mangaall" || request.artifactVersionCode !in 17L..20L ||
            request.capabilityId != "reading.chapters" || request.capabilityVersion != 1
        ) {
            return null
        }
        val input = parseObject(inputJson) ?: return null
        val binding = input["binding"] as? JsonObject ?: return null
        if (binding.string("providerId") != request.providerId) return null
        val id = binding.string("externalWorkId") ?: return null
        val source = id.substringBefore(':')
        val work = id.substringAfter(':', "")
        val language = binding.string("facetId") ?: return null
        val valid = when (source) {
            "mangaball" -> Regex("[A-Za-z0-9_-]{1,128}").matches(work) && language in setOf("en", "pt-br", "pt", "es")
            "atsumaru" -> Regex("[A-Za-z0-9_-]{1,64}").matches(work) && language == "en"
            else -> false
        }
        if (!valid) return null
        val scope = Scope(
            MessageDigest.getInstance("SHA-256").digest(packageBytes).toList(),
            request.artifactVersionCode,
            request.configurationFingerprint,
            source,
            work,
            language,
        )
        val cursor = input["cursor"]?.takeUnless { it == JsonNull }?.let {
            val value = input.string("cursor") ?: return null
            if (!scope.validCursor(value)) return null
            value
        }
        val previous = cursor?.let { Key(scope, it) }
        return Session(scope, previous, previous?.let(::find))
    }

    inner class Session internal constructor(
        private val scope: Scope,
        private val previous: Key?,
        private val cached: Snapshot?,
    ) {
        private var acquired: Snapshot? = null
        private var ambiguous = false
        private var completed = false

        @Synchronized
        fun cachedEnvelope(request: ProviderHttpRequest): String? {
            if (completed || ambiguous || !scope.matches(request) || cached?.request != request ||
                nowMillis() - cached.acquiredAt !in 0 until TTL_MILLIS
            ) {
                return null
            }
            if (acquired != null) {
                ambiguous = true
                return null
            }
            acquired = cached
            return cached.envelope
        }

        @Synchronized
        fun capture(request: ProviderHttpRequest, envelope: String) {
            if (completed || ambiguous || !scope.matches(request)) return
            if (acquired != null || envelope.length > ProviderHttpProtocol.MAX_INVENTORY_JSON_CHARS) {
                ambiguous = true
                return
            }
            acquired = Snapshot(request, envelope, nowMillis())
        }

        @Synchronized
        fun complete(response: ProviderRuntimeInvocationResponse) {
            if (completed) return
            completed = true
            // On failure keep the previous cursor available for bounded retries.
            if (response.failure != null || ambiguous || acquired == null) return
            val value = response.value ?: return
            val result = parseObject(value, ProviderRuntimeProtocol.MAX_RESULT_JSON_CHARS) ?: return
            if (!result.containsKey("nextCursor")) return
            val cursor = result["nextCursor"]
            if (cursor == JsonNull) {
                publish(previous, null, null)
                return
            }
            val next = result.string("nextCursor") ?: return
            if (!scope.validCursor(next) || next == previous?.cursor) return
            publish(previous, Key(scope, next), acquired)
        }
    }

    private companion object {
        const val TTL_MILLIS = 45_000L
        const val MAX_ENTRIES = 8
        const val MAX_RETAINED_CHARS = 8 * 1024 * 1024

        fun parseObject(value: String, max: Int = 4096): JsonObject? {
            if (value.length > max) return null
            return runCatching { Json.parseToJsonElement(value) as? JsonObject }.getOrNull()
        }

        fun JsonObject.string(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
