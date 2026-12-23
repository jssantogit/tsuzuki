package tachiyomi.core.provider.runtime

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One invocation's supplied request/response material for the v2 API.
 * The caller must provide material through a supported access path.
 * No discovery, webpage instrumentation, key retention or access-denial retries.
 */
internal class MangaFireV2RequestSession(
    private val prefix: String,
    signingKey: ByteArray,
    responseKey: ByteArray,
    private val epochSeconds: () -> Long,
) {
    private val signingKey = signingKey.copyOf()
    private val responseKey = responseKey.copyOf()

    init {
        require(PREFIX.matches(prefix))
        require(signingKey.size in 16..64)
        require(responseKey.size in setOf(16, 24, 32))
    }

    fun authenticate(request: ProviderHttpRequest): ProviderHttpRequest {
        val url = request.url.toHttpUrlOrNull()
            ?: throw ProviderHostServiceException("MangaFire v2 request URL is invalid")
        if (request.method != ProviderHttpMethod.GET || url.scheme != "https" ||
            url.host != "mangafire.to" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            !isAllowedTarget(url)
        ) {
            throw ProviderHostServiceException("MangaFire v2 request is outside the supported scope")
        }

        val now = epochSeconds()
        if (now < 0) throw ProviderHostServiceException("MangaFire v2 clock is invalid")
        val period = (now / 600).toString(36)
        val target = url.encodedPath + url.encodedQuery?.let { "?$it" }.orEmpty()
        val mac = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(signingKey, "HmacSHA256"))
            doFinal("$period\n$target".encodeToByteArray())
        }
        val signature = Base64.getUrlEncoder().withoutPadding().encodeToString(mac).take(16)
        val signed = url.newBuilder()
            .addQueryParameter("vrf", "$prefix.$period.$signature")
            .build()
        return request.copy(url = signed.toString())
    }

    fun decode(
        decoder: ProviderAuthenticatedPayloadDecoder,
        body: ProviderResourceHandle,
    ): String = decoder.decodeDeflatedUtf8(body, responseKey)

    private fun isAllowedTarget(url: HttpUrl): Boolean {
        val queryNames = url.queryParameterNames
        if (queryNames.any { url.queryParameterValues(it).size != 1 }) return false
        return when {
            url.encodedPath == "/api/v2/titles" ->
                queryNames.all { it in SEARCH_PARAMETERS }
            INVENTORY.matches(url.encodedPath) ->
                queryNames.all { it in INVENTORY_PARAMETERS }
            DETAIL.matches(url.encodedPath) || READER.matches(url.encodedPath) ->
                queryNames.isEmpty()
            else -> false
        }
    }

    private companion object {
        val PREFIX = Regex("[A-Za-z0-9_-]{1,64}")
        val DETAIL = Regex("/api/v2/titles/[A-Za-z0-9_-]{1,128}")
        val INVENTORY = Regex("/api/v2/titles/[A-Za-z0-9_-]{1,128}/chapters")
        val READER = Regex("/api/v2/chapters/[A-Za-z0-9_-]{1,128}")
        val SEARCH_PARAMETERS = setOf("keyword", "languages[]", "page", "limit")
        val INVENTORY_PARAMETERS = setOf("language", "order", "page", "limit", "with_total")
    }
}
