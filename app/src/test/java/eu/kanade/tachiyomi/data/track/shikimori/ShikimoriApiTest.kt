package eu.kanade.tachiyomi.data.track.shikimori

import eu.kanade.tachiyomi.data.track.shikimori.dto.SMCreatorResponse
import eu.kanade.tachiyomi.data.track.shikimori.dto.SMManga
import eu.kanade.tachiyomi.data.track.shikimori.dto.SMMangaResults
import eu.kanade.tachiyomi.data.track.shikimori.dto.SMSearchResult
import eu.kanade.tachiyomi.data.tsuzuki.integration.toIntegrationCatalogItem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus

class ShikimoriApiTest {

    @Test
    fun `auth url uses user owned client id and Tsuzuki callback`() {
        val url = ShikimoriApi.authUrl("user-client").toHttpUrl()

        url.queryParameter("client_id") shouldBe "user-client"
        url.queryParameter("redirect_uri") shouldBe ShikimoriApi.CALLBACK_URL
    }

    @Test
    fun `refresh request uses user owned oauth credentials`() {
        val request = ShikimoriApi.refreshTokenRequest(
            token = "refresh",
            clientId = "user-client",
            clientSecret = "user-secret",
        )
        val body = request.body as FormBody

        body.formValue("client_id") shouldBe "user-client"
        body.formValue("client_secret") shouldBe "user-secret"
    }

    @Test
    fun `declared alternate titles survive the tracker projection without replacing primary identity`() {
        val manga = Json.decodeFromString<SMManga>(
            """
            {
                "id": 42, "name": "Primary", "chapters": 0, "score": null,
                "url": "https://shikimori.io/mangas/42", "status": null, "poster": null,
                "airedOn": null, "description": null, "kind": "manhwa", "personRoles": null,
                "english": "English title", "japanese": null,
                "synonyms": ["Alternate", " Primary ", "English title", " ", "Alternate"]
            }
            """.trimIndent(),
        )
        val track = manga.toTrack(1)
        track.remote_id shouldBe 42L
        track.title shouldBe "Primary"
        track.alternate_titles shouldBe listOf("English title", "Alternate")
    }

    @Test
    fun `published volumes and native lifecycle reach catalog without treating unknown as zero`() {
        val manga = Json.decodeFromString<SMManga>(
            """
            {
                "id": 42, "name": "Work", "chapters": 120, "volumes": 12, "score": null,
                "url": "", "status": "released", "poster": null, "airedOn": null,
                "description": null, "kind": "manga", "personRoles": null
            }
            """.trimIndent(),
        )
        val track = manga.toTrack(1)
        track.total_volumes shouldBe 12L
        val item = track.toIntegrationCatalogItem("shikimori")
        item.volumeCount shouldBe 12
        item.chapterCount shouldBe 120
        item.status shouldBe CatalogItemStatus.COMPLETED
        manga.copy(volumes = null).toTrack(1).toIntegrationCatalogItem("shikimori").volumeCount shouldBe null
        manga.copy(volumes = 0).toTrack(1).toIntegrationCatalogItem("shikimori").volumeCount shouldBe null
        manga.copy(status = "ongoing").toTrack(1).toIntegrationCatalogItem("shikimori").status shouldBe
            CatalogItemStatus.ONGOING
        manga.copy(status = "paused").toTrack(1).toIntegrationCatalogItem("shikimori").status shouldBe
            CatalogItemStatus.ON_HIATUS
        manga.copy(status = "anons").toTrack(1).toIntegrationCatalogItem("shikimori").status shouldBe
            CatalogItemStatus.UNKNOWN
        track.toIntegrationCatalogItem("mangaupdates").status shouldBe CatalogItemStatus.UNKNOWN
    }

    @Test
    fun `omitted alternate fields never fabricate aliases`() {
        val manga = SMManga(42, "Primary", 0, null, "", null, null, null, null, "manhwa", null)
        manga.toTrack(1).alternate_titles shouldBe emptyList()
    }

    @Test
    fun `creator alias GraphQL variables remain literal in the query for every work ID`() {
        val first = ShikimoriApi.creatorAliasPayload(42)
        val second = ShikimoriApi.creatorAliasPayload(9876)
        val query = first.getValue("query").jsonPrimitive.content
        query shouldBe second.getValue("query").jsonPrimitive.content
        query.contains("query(\$id: String)") shouldBe true
        query.contains("mangas(ids: \$id,") shouldBe true
        first.getValue("variables").jsonObject.getValue("id").jsonPrimitive.content shouldBe "42"
        second.getValue("variables").jsonObject.getValue("id").jsonPrimitive.content shouldBe "9876"
    }

    @Test
    fun `aliases are tied to exact work person and role`() {
        val response = Json.decodeFromString<SMCreatorResponse>(
            """
            {"data":{"mangas":[{"id":"42","personRoles":[
                {"person":{"id":"7","name":"Mun, Baek-Gyeong","japanese":"문백경","russian":null},
                 "rolesEn":["Story"]},
                {"person":{"name":"Unverified","japanese":"Fake"},"rolesEn":["Art"]}
            ]}]}}
            """.trimIndent(),
        )
        val aliases = response.verifiedAliases(42)
        aliases.size shouldBe 1
        aliases.single().creatorExternalId shouldBe "7"
        aliases.single().aliases shouldBe listOf("문백경")
        response.verifiedAliases(43) shouldBe emptyList()
    }

    @Test
    fun `GraphQL partial data never certifies search completeness or a detail identity`() {
        val row = SMManga(42, "Work", 0, null, "", null, null, null, null, "manga", null)
        val response = SMSearchResult(SMMangaResults(listOf(row)))
        response.completeMangas() shouldBe listOf(row)
        response.exactManga(42) shouldBe row
        SMSearchResult(SMMangaResults(emptyList())).exactManga(42) shouldBe null
        shouldThrow<IllegalStateException> { response.exactManga(43) }
        shouldThrow<IllegalStateException> {
            response.copy(data = SMMangaResults(listOf(row, row.copy(id = 43)))).exactManga(42)
        }
        val partial = response.copy(errors = listOf(kotlinx.serialization.json.buildJsonObject {}))
        shouldThrow<IllegalStateException> { partial.completeMangas() }
        shouldThrow<IllegalStateException> { partial.exactManga(42) }
    }

    @Test
    fun `partial staff response supplies no verified creator aliases`() {
        val response = Json.decodeFromString<SMCreatorResponse>(
            """
            {"data":{"mangas":[{"id":"42","personRoles":[
                {"person":{"id":"7","name":"Creator","japanese":"作家"},"rolesEn":["Story"]}
            ]}]},"errors":[{"message":"partial staff"}]}
            """.trimIndent(),
        )
        response.verifiedAliases(42) shouldBe emptyList()
    }

    private fun FormBody.formValue(name: String): String =
        (0 until size).first { this.name(it) == name }.let { value(it) }

    @Test
    fun `published staff roles retain person ids and literal unknown labels`() {
        val manga = Json.decodeFromString<SMManga>(
            """
            {"id":42,"name":"Work","chapters":0,"score":null,"url":"","status":null,
             "poster":null,"airedOn":null,"description":null,"kind":"manga",
             "personRoles":[
                {"person":{"id":"7","name":"Writer"},"rolesEn":["Story"]},
                {"person":{"name":"Contributor"},"rolesEn":["Other"]}
             ]}
            """.trimIndent(),
        )
        val track = manga.toTrack(1)
        track.publishedCreditRecord?.provider shouldBe "shikimori"
        track.publishedCreditRecord?.workExternalId shouldBe "42"
        track.publishedCreditRecord?.credits?.map { it.role to it.personExternalId } shouldBe listOf(
            "Story" to "7",
            "Other" to null,
        )
        manga.copy(personRoles = null).toTrack(1).publishedCreditRecord shouldBe null
    }
}
