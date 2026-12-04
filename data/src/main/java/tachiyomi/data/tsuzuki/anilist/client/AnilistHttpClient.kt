package tachiyomi.data.tsuzuki.anilist.client

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import java.io.IOException

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class AnilistHttpClient(
    private val client: OkHttpClient,
    json: Json,
    private val requestGate: AnilistRequestGate,
    private val endpoint: HttpUrl = API_ENDPOINT,
) : AnilistGraphqlClient {

    @Inject
    constructor(
        network: NetworkHelper,
        json: Json,
        requestGate: AnilistRequestGate,
    ) : this(network.client.forAniListPublicApi(), json, requestGate, API_ENDPOINT)

    private val apiJson = Json(json) {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    override suspend fun execute(
        query: String,
        variables: JsonObject,
    ): Result<JsonObject> {
        return try {
            requestGate.acquire()
            val payload = buildJsonObject {
                put("query", query)
                put("variables", variables)
            }
            val request = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .build()

            client.newCall(request).await().use { response ->
                requestGate.observe(response.headers)
                val body = response.body.string()
                if (response.code == 429) {
                    val retryAfter = response.header("Retry-After")?.toLongOrNull()
                    val resetAt = response.header("X-RateLimit-Reset")?.toLongOrNull()
                    requestGate.blockForRateLimit(retryAfter, resetAt)
                    return Result.failure(CatalogError.RateLimitExceeded(retryAfter))
                }
                if (!response.isSuccessful) {
                    val error = when (response.code) {
                        404 -> CatalogError.ItemNotFound(endpoint.encodedPath)
                        403 -> CatalogError.ProviderUnavailable(
                            "AniList API is temporarily unavailable or access was denied",
                        )
                        else -> CatalogError.HttpError(response.code, response.message)
                    }
                    return Result.failure(error)
                }

                val root = apiJson.parseToJsonElement(body).jsonObject
                val errors = root["errors"]?.jsonArray.orEmpty()
                if (errors.isNotEmpty()) {
                    val firstError = errors.firstOrNull()?.jsonObject
                    val status = firstError?.get("status")?.jsonPrimitive?.intOrNull
                    if (status == 429) {
                        val retryAfter = response.header("Retry-After")?.toLongOrNull()
                        val resetAt = response.header("X-RateLimit-Reset")?.toLongOrNull()
                        requestGate.blockForRateLimit(retryAfter, resetAt)
                        return Result.failure(CatalogError.RateLimitExceeded(retryAfter))
                    }
                    val message = firstError?.get("message")?.jsonPrimitive?.content
                        ?.take(160)
                        ?: "AniList GraphQL request failed"
                    return Result.failure(CatalogError.ProviderUnavailable(message))
                }

                val data = root["data"]?.jsonObject
                    ?: return Result.failure(
                        CatalogError.SerializationError(
                            IllegalStateException("AniList GraphQL response did not contain data"),
                        ),
                    )
                Result.success(data)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SerializationException) {
            Result.failure(CatalogError.SerializationError(error))
        } catch (error: IOException) {
            Result.failure(CatalogError.NetworkError(error))
        } catch (error: Exception) {
            Result.failure(CatalogError.ProviderUnavailable("AniList request failed: ${error.message}", error))
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val API_ENDPOINT = "https://graphql.anilist.co".toHttpUrl()
    }
}

internal fun OkHttpClient.forAniListPublicApi(): OkHttpClient =
    newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .apply { interceptors().removeAll { it is CloudflareInterceptor } }
        .build()
