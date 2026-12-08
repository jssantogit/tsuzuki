package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

class ClearLogoWikidataResultParserTest {

    @Test
    fun `typed SPARQL result bindings expose identifier and logo values`() {
        val identityResult = Json.parseToJsonElement(
            """
                {
                  "results": {
                    "bindings": [
                      {
                        "item": {"type": "uri", "value": "http://www.wikidata.org/entity/Q26971382"},
                        "property": {"type": "uri", "value": "http://www.wikidata.org/prop/direct/P8731"},
                        "externalId": {"type": "literal", "value": "30011"}
                      }
                    ]
                  }
                }
            """.trimIndent(),
        ).jsonObject
        val identityBinding = identityResult.sparqlBindings().single().jsonObject

        identityBinding.sparqlValue("item") shouldBe "http://www.wikidata.org/entity/Q26971382"
        identityBinding.sparqlValue("property") shouldBe "http://www.wikidata.org/prop/direct/P8731"
        identityBinding.sparqlValue("externalId") shouldBe "30011"

        val logoResult = Json.parseToJsonElement(
            """
                {
                  "results": {
                    "bindings": [
                      {
                        "logo": {
                          "type": "uri",
                          "value": "http://commons.wikimedia.org/wiki/Special:FilePath/Naruto_logo.svg"
                        }
                      }
                    ]
                  }
                }
            """.trimIndent(),
        ).jsonObject

        logoResult.sparqlBindings().single().jsonObject.sparqlValue("logo") shouldBe
            "http://commons.wikimedia.org/wiki/Special:FilePath/Naruto_logo.svg"
    }

    @Test
    fun commonsCategoryMembersReturnFileTitlesOnly() {
        val result = Json.parseToJsonElement(
            """
                {
                  "query": {
                    "categorymembers": [
                      {"ns": 6, "title": "File:Death Note logo v2.svg"},
                      {"ns": 6, "title": "Jujutsu Kaisen logo.svg"},
                      {"ns": 14, "title": "Category:Death Note logos"},
                      {"ns": 0, "title": "Death Note"}
                    ]
                  }
                }
            """.trimIndent(),
        ).jsonObject

        result.commonsCategoryFileTitles() shouldBe listOf(
            "Death Note logo v2.svg",
            "Jujutsu Kaisen logo.svg",
        )
    }
}
