package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WebcomicsResponseShapeTest {

    @Test
    fun `classifies success envelopes by the exact adapter payload contract`() {
        val search = """{"code":1000,"data":{"list":[{"book_id":"1"}],"pagination":{"next":false}}}"""
        WebcomicsResponseShape.inspect(search, ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.SEARCH_VALID

        val detail = """{"code":1000,"data":{"book_id":"1","name":"Example"}}"""
        WebcomicsResponseShape.inspect(detail, ProviderMangaAllHttpOperation.DETAIL, """{"book_id":"1"}""") shouldBe
            ProviderWebcomicsResponseShape.DETAIL_VALID
        WebcomicsResponseShape.inspect(
            detail,
            ProviderMangaAllHttpOperation.DETAIL,
            """{"book_id":"2"}""",
        ) shouldBe ProviderWebcomicsResponseShape.DETAIL_BOOK_ID_MISMATCH
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":{"book_id":null,"name":"Example"}}""",
            ProviderMangaAllHttpOperation.DETAIL,
            """{"book_id":"1"}""",
        ) shouldBe ProviderWebcomicsResponseShape.DETAIL_IDENTITY_UNATTESTED

        val inventory = """{"code":1000,"data":{"book_id":"1","list":[{"id":"1"}],"pagination":{"next":false}}}"""
        WebcomicsResponseShape.inspect(
            inventory,
            ProviderMangaAllHttpOperation.INVENTORY,
            """{"book_id":"1"}""",
        ) shouldBe ProviderWebcomicsResponseShape.INVENTORY_VALID

        val reader = """{"code":1000,"data":{"images":["https://img.example/1.jpg"]}}"""
        WebcomicsResponseShape.inspect(reader, ProviderMangaAllHttpOperation.READER_ACCESS, null) shouldBe
            ProviderWebcomicsResponseShape.READER_VALID
    }

    @Test
    fun `distinguishes upstream status shapes from malformed payloads without retaining content`() {
        WebcomicsResponseShape.inspect("", ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.EMPTY
        WebcomicsResponseShape.inspect("<html>challenge</html>", ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.INVALID_JSON
        WebcomicsResponseShape.inspect("[]", ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.NON_OBJECT
        WebcomicsResponseShape.inspect(
            """{"code":"1000","data":{}}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.MISSING_INTEGER_CODE
        WebcomicsResponseShape.inspect("""{"code":1208}""", ProviderMangaAllHttpOperation.READER_ACCESS, null) shouldBe
            ProviderWebcomicsResponseShape.LOCKED_1208
        WebcomicsResponseShape.inspect(
            """{"code":5000,"data":{}}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.OTHER_CODE
        WebcomicsResponseShape.inspect(
            """{"code":1000}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.SUCCESS_DATA_MISSING
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":null}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.SUCCESS_DATA_MISSING
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":[]}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.SUCCESS_DATA_NOT_OBJECT
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":{"list":[],"pagination":{"next":true}}}""",
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.SEARCH_PAGINATION_INVALID
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":{"list":[]}}""",
            ProviderMangaAllHttpOperation.INVENTORY,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.INVENTORY_IMPLICIT_TERMINAL
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":{"images":[]}}""",
            ProviderMangaAllHttpOperation.READER_ACCESS,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.READER_IMAGES_EMPTY
    }

    @Test
    fun `distinguishes terminal empty lists from nonempty valid responses`() {
        val body = """{"code":1000,"data":{"list":[],"pagination":{"next":false}}}"""
        WebcomicsResponseShape.inspect(body, ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.SEARCH_EMPTY_TERMINAL
        WebcomicsResponseShape.inspect(body, ProviderMangaAllHttpOperation.INVENTORY, null) shouldBe
            ProviderWebcomicsResponseShape.INVENTORY_EMPTY_TERMINAL
        val inconsistent = body.replace("false", "true")
        WebcomicsResponseShape.inspect(inconsistent, ProviderMangaAllHttpOperation.SEARCH, null) shouldBe
            ProviderWebcomicsResponseShape.SEARCH_PAGINATION_INVALID
        WebcomicsResponseShape.inspect(inconsistent, ProviderMangaAllHttpOperation.INVENTORY, null) shouldBe
            ProviderWebcomicsResponseShape.INVENTORY_PAGINATION_INVALID
    }

    @Test
    fun `rejects permissive JSON tokens and quoted pagination booleans`() {
        val search = ProviderMangaAllHttpOperation.SEARCH
        val inventory = ProviderMangaAllHttpOperation.INVENTORY
        WebcomicsResponseShape.inspect(
            """{"code":1000,"data":{"list":[not-json],"pagination":{"next":false}}}""",
            search,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.INVALID_JSON
        for (operation in listOf(search, inventory)) {
            val expected = if (operation == search) {
                ProviderWebcomicsResponseShape.SEARCH_PAGINATION_INVALID
            } else {
                ProviderWebcomicsResponseShape.INVENTORY_PAGINATION_INVALID
            }
            val invalidNextValues = listOf("\"false\"", "\"true\"", "0", "1") +
                listOf("null").takeIf { operation == search }.orEmpty()
            for (next in invalidNextValues) {
                val body = """{"code":1000,"data":{"list":[],"pagination":{"next":$next}}}"""
                WebcomicsResponseShape.inspect(body, operation, null) shouldBe expected
            }
        }
        WebcomicsResponseShape.inspect(
            """{"code":"1208"}""",
            ProviderMangaAllHttpOperation.READER_ACCESS,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.MISSING_INTEGER_CODE
    }

    @Test
    fun `matches Code18 implicit inventory page termination and unattested detail identity`() {
        val inventory = ProviderMangaAllHttpOperation.INVENTORY
        val short = """{"code":1000,"data":{"list":[{}],"pagination":{"next":null}}}"""
        WebcomicsResponseShape.inspect(short, inventory, null) shouldBe
            ProviderWebcomicsResponseShape.INVENTORY_IMPLICIT_TERMINAL
        val full = """{"code":1000,"data":{"list":""" +
            List(200) { "{}" }.joinToString(",", "[", "]") + "}}"
        WebcomicsResponseShape.inspect(full, inventory, null) shouldBe
            ProviderWebcomicsResponseShape.INVENTORY_IMPLICIT_CONTINUATION
        val oversizedName = "{\"code\":1000,\"data\":{\"name\":\"" + "a".repeat(161) + "\"}}"
        WebcomicsResponseShape.inspect(oversizedName, ProviderMangaAllHttpOperation.DETAIL, null) shouldBe
            ProviderWebcomicsResponseShape.DETAIL_NAME_TOO_LONG
    }

    @Test
    fun `bounds source list and image counts and the encoded byte observation`() {
        val tooManySearch = """{"code":1000,"data":{"list":""" +
            List(21) { "{}" }.joinToString(",", "[", "]") +
            ""","pagination":{"next":false}}}"""
        WebcomicsResponseShape.inspect(
            tooManySearch,
            ProviderMangaAllHttpOperation.SEARCH,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.SEARCH_LIST_TOO_LARGE

        val tooManyChapters = """{"code":1000,"data":{"list":""" +
            List(201) { "{}" }.joinToString(",", "[", "]") +
            ""","pagination":{"next":false}}}"""
        WebcomicsResponseShape.inspect(
            tooManyChapters,
            ProviderMangaAllHttpOperation.INVENTORY,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.INVENTORY_LIST_TOO_LARGE

        val tooManyImages = """{"code":1000,"data":{"images":""" +
            List(5_001) { "\"x\"" }.joinToString(",", "[", "]") + "}}"
        WebcomicsResponseShape.inspect(
            tooManyImages,
            ProviderMangaAllHttpOperation.READER_ACCESS,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.READER_IMAGES_TOO_LARGE

        val wide = "{\"code\":1000,\"data\":{\"name\":\"" +
            "汉".repeat(70_000) + "\"}}"
        (wide.length < ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS) shouldBe true
        WebcomicsResponseShape.inspect(
            wide,
            ProviderMangaAllHttpOperation.DETAIL,
            null,
        ) shouldBe ProviderWebcomicsResponseShape.UTF8_BYTES_OVER_192K
    }
}
