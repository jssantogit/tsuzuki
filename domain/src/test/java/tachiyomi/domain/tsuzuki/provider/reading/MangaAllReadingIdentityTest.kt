package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class MangaAllReadingIdentityTest {

    private val mangaAllId = ProviderId("app.tsuzuki.mangaall")
    private val legacyId = ProviderId("app.tsuzuki.mangafire")

    @Test
    fun `source and chapter IDs must remain paired inside one MangaAll provider`() {
        val fire = ProviderBindingRef(mangaAllId, "en", "mangafire:729pj")
        MangaAllReadingIdentity.accepts(fire, "mangafire:1234", "en") shouldBe true
        MangaAllReadingIdentity.sourceId(fire) shouldBe "mangafire"
        MangaAllReadingIdentity.sourceId(
            ProviderBindingRef(mangaAllId, "en", "mangadex:uuid-1"),
        ) shouldBe "mangadex"
        MangaAllReadingIdentity.accepts(fire, "mangadex:1234", "en") shouldBe false
        MangaAllReadingIdentity.accepts(fire, "1234", "en") shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "en", "mangadex:uuid-1"),
            "mangadot:1234",
            "en",
        ) shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "en", "comick:416"),
            "comick:12",
            "en",
        ) shouldBe false
    }

    @Test
    fun `Reader must respect source-supported and actually reported chapter language`() {
        val dexPt = ProviderBindingRef(mangaAllId, "pt-br", "mangadex:uuid-1")
        val dotPt = ProviderBindingRef(mangaAllId, "pt-br", "mangadot:317")
        // All three internal sources can return pages in development, but only
        // structurally valid IDs and attested chapter languages are readable.
        MangaAllReadingIdentity.accepts(dexPt, "mangadex:chapter-1", "pt-br") shouldBe false
        val dexWorkId = "11111111-2222-4333-8444-555555555555"
        val dexChapterId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val verifiedDex = ProviderBindingRef(mangaAllId, "pt-br", "mangadex:$dexWorkId")
        MangaAllReadingIdentity.accepts(verifiedDex, "mangadex:$dexChapterId", "pt-br") shouldBe true
        MangaAllReadingIdentity.accepts(verifiedDex, "mangadex:$dexChapterId", "en") shouldBe false
        MangaAllReadingIdentity.accepts(verifiedDex, "mangadex:$dexChapterId", null) shouldBe false
        MangaAllReadingIdentity.accepts(verifiedDex, "mangadot:$dexChapterId", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(verifiedDex, "mangadex:invalid", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "en", "mangadex:$dexWorkId"),
            "mangadex:$dexChapterId",
            "en",
        ) shouldBe true

        MangaAllReadingIdentity.accepts(dotPt, "mangadot:uploads:123", "pt-br") shouldBe true
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:chapters:123", "pt-br") shouldBe true
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "en", "mangadot:317"),
            "mangadot:uploads:123",
            "en",
        ) shouldBe true
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:uploads:123", "en") shouldBe false
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:uploads:123", null) shouldBe false
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:uploads:0", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:wrong:123", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(dotPt, "mangadot:123", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(dotPt, "mangafire:123", "pt-br") shouldBe false
        MangaAllReadingIdentity.sourceId(dexPt) shouldBe "mangadex"
        MangaAllReadingIdentity.sourceId(dotPt) shouldBe "mangadot"
        MangaAllReadingIdentity.accepts(dexPt, "mangadex:chapter-1", "en") shouldBe false
        MangaAllReadingIdentity.accepts(dexPt, "mangadex:chapter-1", null) shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "pt-br", "mangafire:729pj"),
            "mangafire:1234",
            "pt-br",
        ) shouldBe true
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, null, "mangadex:uuid-1"),
            "mangadex:chapter-1",
            "en",
        ) shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "fr", "mangadex:uuid-1"),
            "mangadex:chapter-1",
            "fr",
        ) shouldBe false
    }

    @Test
    fun `source language capability is shared and remains source scoped`() {
        for (language in listOf("en", "pt-br", "pt", "es")) {
            MangaAllReadingIdentity.supportsSourceLanguage("mangadex", language) shouldBe true
        }
        for (language in listOf("en", "pt-br")) {
            MangaAllReadingIdentity.supportsSourceLanguage("mangadot", language) shouldBe true
        }
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "en") shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("mangadot", "pt", 11L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "es", 11L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("unknown", "en") shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("mangadex", null) shouldBe false
    }

    @Test
    fun `MangaDex supports four explicit facets without widening other sources`() {
        val workId = "11111111-2222-4333-8444-555555555555"
        val chapterId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val languages = listOf("en", "pt-br", "pt", "es")

        for (language in languages) {
            val ref = ProviderBindingRef(mangaAllId, language, "mangadex:$workId")
            MangaAllReadingIdentity.supportsRequestedLanguage(ref) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "mangadex:$chapterId", language) shouldBe true
            for (other in languages.filterNot { it == language }) {
                MangaAllReadingIdentity.accepts(ref, "mangadex:$chapterId", other) shouldBe false
            }
        }

        for (language in listOf("pt", "es")) {
            MangaAllReadingIdentity.supportsRequestedLanguage(
                ProviderBindingRef(mangaAllId, language, "mangadot:317"),
                11L,
            ) shouldBe false
            MangaAllReadingIdentity.supportsRequestedLanguage(
                ProviderBindingRef(mangaAllId, language, "mangafire:729pj"),
                11L,
            ) shouldBe false
        }
        MangaAllReadingIdentity.supportsRequestedLanguage(
            ProviderBindingRef(mangaAllId, "es-la", "mangadex:$workId"),
        ) shouldBe false
    }

    @Test
    fun `code12 permits twelve exact source facets without language substitution`() {
        val workChapter = listOf(
            "mangadex:11111111-2222-4333-8444-555555555555" to
                "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
            "mangadot:317" to "mangadot:uploads:7",
            "mangafire:729pj" to "mangafire:1234",
        )
        val languages = listOf("en", "pt-br", "pt", "es")
        for ((work, chapter) in workChapter) {
            for (language in languages) {
                val ref = ProviderBindingRef(mangaAllId, language, work)
                MangaAllReadingIdentity.supportsRequestedLanguage(ref, 12L) shouldBe true
                MangaAllReadingIdentity.accepts(ref, chapter, language) shouldBe true
                MangaAllReadingIdentity.accepts(ref, chapter, null) shouldBe false
                for (other in languages.filterNot { it == language }) {
                    MangaAllReadingIdentity.accepts(ref, chapter, other) shouldBe false
                }
            }
        }
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "pt-br", 11L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "pt-br", 12L) shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "es-la", 12L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("mangafire", "fr", 12L) shouldBe false
    }

    @Test
    fun `code13 adds exact MangaBall facets without authorizing it in older versions`() {
        val languages = setOf("en", "pt-br", "pt", "es")
        for (language in languages) {
            val ref = ProviderBindingRef(mangaAllId, language, "mangaball:416")
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 12L) shouldBe false
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 13L) shouldBe true
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 14L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "mangaball:12", language) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "mangaball:12", null) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "mangafire:12", language) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "mangaball:../12", language) shouldBe false
            for (other in languages - language) {
                MangaAllReadingIdentity.accepts(ref, "mangaball:12", other) shouldBe false
            }
            MangaAllReadingIdentity.sourceFamilies(12L, language) shouldBe setOf("mangadex", "mangadot", "mangafire")
            MangaAllReadingIdentity.sourceFamilies(13L, language) shouldBe
                setOf("mangadex", "mangadot", "mangafire", "mangaball")
        }
    }

    @Test
    fun `legacy providers are not retroactively restricted by MangaAll source rules`() {
        val standalone = ProviderBindingRef(legacyId, "en", "729pj")
        MangaAllReadingIdentity.sourceId(standalone) shouldBe null
        MangaAllReadingIdentity.accepts(standalone, "1234", null) shouldBe true
        MangaAllReadingIdentity.accepts(standalone, "1234", "en") shouldBe true
    }
}
