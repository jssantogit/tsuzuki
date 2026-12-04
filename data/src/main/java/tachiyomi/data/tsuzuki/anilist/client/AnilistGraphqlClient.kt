package tachiyomi.data.tsuzuki.anilist.client

import kotlinx.serialization.json.JsonObject

interface AnilistGraphqlClient {
    suspend fun execute(
        query: String,
        variables: JsonObject,
    ): Result<JsonObject>
}
