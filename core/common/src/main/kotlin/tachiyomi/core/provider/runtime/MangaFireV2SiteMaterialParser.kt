package tachiyomi.core.provider.runtime

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Parses MangaFire homepage and WebView key snapshots into Host session material.
 * Keys are never hardcoded; callers must supply values read from the live site.
 */
object MangaFireV2SiteMaterialParser {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun scriptUrl(homeHtml: String): String? {
        val match = SCRIPT_REGEX.find(homeHtml)?.value ?: return null
        if (!match.startsWith("https://") || match.any { it.isWhitespace() || it == '"' || it == '\'' }) {
            return null
        }
        return match
    }

    fun material(payload: String): MangaFireV2SessionMaterial? {
        val keys = runCatching { json.decodeFromString(Keys.serializer(), payload) }.getOrNull() ?: return null
        if (!PREFIX.matches(keys.prefix)) return null
        val signingKey = keys.sign.decodeHexOrNull() ?: return null
        val responseKey = keys.data.decodeHexOrNull() ?: return null
        return runCatching { MangaFireV2SessionMaterial(keys.prefix, signingKey, responseKey) }.getOrNull()
    }

    fun keysPage(scriptUrl: String): String {
        require(scriptUrl.startsWith("https://") && SCRIPT_REGEX.matches(scriptUrl)) {
            "MangaFire signing script URL is invalid"
        }
        return """
            <script type="module">
                const keys = {};
                const importKey = SubtleCrypto.prototype.importKey;
                SubtleCrypto.prototype.importKey = function (format, key, algorithm) {
                    keys[algorithm.name ?? algorithm] = Array.from(new Uint8Array(key), (byte) => byte.toString(16).padStart(2, '0')).join('');
                    return importKey.apply(this, arguments);
                };
                const site = await import('$scriptUrl');
                const sign = Object.values(site).find((value) => typeof value === 'function' && value.length === 2);
                const { url } = await sign({ url: location.origin + '/api/v2/me' }, (config) => config.url);
                const prefix = new URL(url).searchParams.get('vrf').split('.')[0];
                bridge.postMessage(JSON.stringify({ prefix, sign: keys['HMAC'], data: keys['AES-GCM'] }));
            </script>
        """.trimIndent()
    }

    fun isRetiredKeyBody(body: String): Boolean = body.contains(KEY_RETIRED)

    @Serializable
    private class Keys(
        val prefix: String,
        val sign: String,
        val data: String,
    )

    private fun String.decodeHexOrNull(): ByteArray? {
        if (length !in 32..128 || length % 2 != 0) return null
        if (!HEX.matches(this)) return null
        return ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private val SCRIPT_REGEX = Regex("""https:[^"]+/polyfill-[^"]+\.js""")
    private val PREFIX = Regex("[A-Za-z0-9_-]{1,64}")
    private val HEX = Regex("[0-9a-fA-F]+")
    private const val KEY_RETIRED = "\"key_retired\""
}
