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
            ProviderBindingRef(mangaAllId, "en", "mangaball:416"),
            "mangaball:12",
            "en",
            12L,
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
    fun `legacy providers are not retroactively restricted by MangaAll source rules`() {
        val standalone = ProviderBindingRef(legacyId, "en", "729pj")
        MangaAllReadingIdentity.sourceId(standalone) shouldBe null
        MangaAllReadingIdentity.accepts(standalone, "1234", null) shouldBe true
        MangaAllReadingIdentity.accepts(standalone, "1234", "en") shouldBe true
    }

    @Test
    fun `code13 direct candidates are scoped to exact language and work keys`() {
        for (language in listOf("en", "pt-br", "pt", "es")) {
            val ref = ProviderBindingRef(mangaAllId, language, "mangaball:work")
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 12L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", language, 13L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", null, 13L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "atsumaru:work:chapter", language, 13L) shouldBe false
        }
        val atsu = ProviderBindingRef(mangaAllId, "en", "atsumaru:work")
        MangaAllReadingIdentity.accepts(atsu, "atsumaru:work:chapter", "en", 13L) shouldBe true
        MangaAllReadingIdentity.accepts(atsu, "atsumaru:other:chapter", "en", 13L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("atsumaru", "pt-br", 13L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("atsumaru", "en", 12L) shouldBe false
    }

    @Test
    fun `code14 through code16 preserve only each reviewed active source and language matrix`() {
        for (source in listOf("mangadex", "mangadot", "mangafire", "mangaball", "atsumaru", "onisaga")) {
            for (language in listOf("en", "pt-br", "pt", "es", "fr")) {
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 14L) shouldBe
                    MangaAllReadingIdentity.supportsSourceLanguage(source, language, 13L)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 15L) shouldBe
                    MangaAllReadingIdentity.supportsSourceLanguage(source, language, 14L)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 16L) shouldBe when (source) {
                    "mangadex", "mangadot", "mangafire" -> language in setOf("en", "pt-br", "pt", "es")
                    "mangaball" -> language in setOf("en", "pt-br", "pt", "es")
                    "atsumaru" -> language == "en"
                    "onisaga" -> false
                    else -> false
                }
            }
        }
        for (language in listOf("en", "pt-br", "pt", "es", "fr")) {
            MangaAllReadingIdentity.supportsSourceLanguage("webcomics", language, 13L) shouldBe
                (language in setOf("en", "pt-br", "es"))
            MangaAllReadingIdentity.supportsSourceLanguage("webcomics", language, 14L) shouldBe
                (language in setOf("en", "pt", "es"))
            MangaAllReadingIdentity.supportsSourceLanguage("webcomics", language, 15L) shouldBe
                MangaAllReadingIdentity.supportsSourceLanguage("webcomics", language, 14L)
            MangaAllReadingIdentity.supportsSourceLanguage("webcomics", language, 16L) shouldBe
                (language in setOf("en", "pt", "es"))
        }
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt", null) shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt-br", null) shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "fr", null) shouldBe false
        for (language in listOf("en", "pt-br", "pt", "es", "fr")) {
            MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, null) shouldBe
                (language in setOf("en", "pt-br", "pt", "es"))
            MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, 13L) shouldBe false
            MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, 14L) shouldBe
                (language in setOf("en", "pt-br", "pt", "es"))
            MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, 15L) shouldBe
                MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, 14L)
            MangaAllReadingIdentity.supportsSourceLanguage("kagane", language, 16L) shouldBe false
        }
        val ref = ProviderBindingRef(mangaAllId, "pt-br", "mangaball:work")
        MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", "pt-br", 14L) shouldBe true
        MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", "pt", 14L) shouldBe false
        MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", "pt-br", 16L) shouldBe true
        MangaAllReadingIdentity.accepts(ref, "mangaball:chapter", "pt", 16L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("onisaga", "en", 16L) shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "en", "onisaga:fixture"),
            "onisaga:fixture:unit:release",
            "en",
            16L,
        ) shouldBe false
        MangaAllReadingIdentity.accepts(
            ProviderBindingRef(mangaAllId, "pt-br", "kagane:series"),
            "kagane:series:book",
            "pt-br",
            16L,
        ) shouldBe false
    }

    @Test
    fun `OniSaga uses exact work unit release and language in code13`() {
        for (language in listOf("en", "pt-br", "pt", "es")) {
            val ref = ProviderBindingRef(mangaAllId, language, "onisaga:fixture")
            MangaAllReadingIdentity.accepts(ref, "onisaga:fixture:unit:release", language, 13L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "onisaga:fixture:unit:release", language, 12L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "onisaga:other:unit:release", language, 13L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "onisaga:fixture:release", language, 13L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "onisaga:fixture:unit:release", null, 13L) shouldBe false
        }
    }

    @Test
    fun `Kagane native Reader requires exact series book and code14 language`() {
        val ref = ProviderBindingRef(mangaAllId, "pt-br", "kagane:series")
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book", "pt-br", 14L) shouldBe true
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book", "pt-br") shouldBe true
        MangaAllReadingIdentity.accepts(ref, "kagane:other:book", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book", "pt") shouldBe false
        MangaAllReadingIdentity.accepts(ref, "kagane:other:book", "pt-br", 14L) shouldBe false
        MangaAllReadingIdentity.accepts(ref, "kagane:series:other", "pt-br", 14L) shouldBe true
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book", "pt", 14L) shouldBe false
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book", "pt-br", 13L) shouldBe false
        MangaAllReadingIdentity.accepts(ref, "kagane:series:book:extra", "pt-br", 14L) shouldBe false
    }

    @Test
    fun `Webcomics accepts the source-specific language matrix for each package generation`() {
        val work = "a".repeat(24)
        val chapter = "b".repeat(24)
        for (language in listOf("en", "pt-br", "es")) {
            val ref = ProviderBindingRef(mangaAllId, language, "webcomics:$work")
            MangaAllReadingIdentity.accepts(ref, "webcomics:$work:$chapter", language, 13L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "webcomics:$work:$chapter", language, 14L) shouldBe
                (language != "pt-br")
            MangaAllReadingIdentity.accepts(ref, "webcomics:$work:$chapter", language, 16L) shouldBe
                (language != "pt-br")
            MangaAllReadingIdentity.accepts(ref, "webcomics:$chapter:$chapter", language, 13L) shouldBe false
        }
        val portuguese = ProviderBindingRef(mangaAllId, "pt", "webcomics:$work")
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt", 13L) shouldBe false
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt", 14L) shouldBe true
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt", 16L) shouldBe true
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt") shouldBe true
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt-br") shouldBe false
        MangaAllReadingIdentity.accepts(portuguese, "webcomics:$work:$chapter", "pt-br", 14L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt", 13L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt", 14L) shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt", 16L) shouldBe true
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt-br", 16L) shouldBe false
    }

    @Test
    fun `MangaAll exact title matching mirrors router normalization without fuzzy matches`() {
        MangaAllReadingIdentity.matchesExactTitle("Cafe Fixture", "Café: Fixture") shouldBe true
        MangaAllReadingIdentity.matchesExactTitle("One Punch Man", "one-punch-man") shouldBe true
        MangaAllReadingIdentity.matchesExactTitle("The Broken Ring", "THE BROKEN RING") shouldBe true
        MangaAllReadingIdentity.matchesExactTitle("Cafe Fixture", "Cafe Fixture Special Edition") shouldBe false
        MangaAllReadingIdentity.matchesExactTitle("Cafe Fixture", "Special Cafe Fixture") shouldBe false
        MangaAllReadingIdentity.matchesExactTitle("Cafe Fixture", "Fixture Cafe") shouldBe false
    }

    @Test
    fun `known data formats preserve exact source facets without admitting unknown generations`() {
        val matrix = mapOf(
            "mangadex" to setOf("en", "pt-br", "pt", "es"),
            "mangadot" to setOf("en", "pt-br", "pt", "es"),
            "mangafire" to setOf("en", "pt-br", "pt", "es"),
            "mangaball" to setOf("en", "pt-br", "pt", "es"),
            "atsumaru" to setOf("en"),
            "webcomics" to setOf("en", "pt", "es"),
            "webtoon" to setOf("en", "es"),
            "kagane" to emptySet(),
            "onisaga" to emptySet(),
            "comick" to emptySet(),
            "comikey" to emptySet(),
            "unknown" to emptySet(),
        )
        for ((source, allowed) in matrix) {
            for (language in listOf("en", "pt-br", "pt", "es", "es-la", "fr", null)) {
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 17L) shouldBe (language in allowed)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 18L) shouldBe (language in allowed)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 19L) shouldBe (language in allowed)
                // Format compatibility is not authority to activate a provider package.
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 20L) shouldBe (language in allowed)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 21L) shouldBe (language in allowed)
                MangaAllReadingIdentity.supportsSourceLanguage(source, language, 22L) shouldBe false
            }
        }

        val workChapter = listOf(
            "mangadex:11111111-2222-4333-8444-555555555555" to
                "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
            "mangadot:317" to "mangadot:uploads:7",
            "mangafire:729pj" to "mangafire:1234",
            "mangaball:work" to "mangaball:chapter",
            "atsumaru:work" to "atsumaru:work:chapter",
            "webcomics:${"a".repeat(24)}" to "webcomics:${"a".repeat(24)}:${"b".repeat(24)}",
            "webtoon:en:action:fixture:1571" to "webtoon:en:action:fixture:1571:3",
        )
        for ((work, chapter) in workChapter) {
            val ref = ProviderBindingRef(mangaAllId, "en", work)
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 18L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "en", 18L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "es", 18L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, chapter, null, 18L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "unknown:chapter", "en", 18L) shouldBe false
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 19L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "en", 19L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "es", 19L) shouldBe false
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 20L) shouldBe true
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 21L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "en", 20L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "en", 21L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, chapter, "es", 20L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, chapter, "es", 21L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, chapter, null, 20L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, chapter, null, 21L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "unknown:chapter", "en", 20L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "unknown:chapter", "en", 21L) shouldBe false
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, 22L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, chapter, "en", 22L) shouldBe false
        }
    }

    @Test
    fun `WEBTOON code17 requires exact source work episode and locale`() {
        for (language in listOf("en", "es")) {
            val work = "webtoon:$language:action:fixture:1571"
            val ref = ProviderBindingRef(mangaAllId, language, work)
            MangaAllReadingIdentity.accepts(ref, "$work:3", language, 17L) shouldBe true
            MangaAllReadingIdentity.accepts(ref, "$work:3", language, 16L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "$work:0", language, 17L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "$work:3", "pt", 17L) shouldBe false
            MangaAllReadingIdentity.accepts(ref, "webtoon:$language:action:other:1571:3", language, 17L) shouldBe false
        }
        val wrongLocale = ProviderBindingRef(mangaAllId, "es", "webtoon:en:action:fixture:1571")
        MangaAllReadingIdentity.accepts(wrongLocale, "webtoon:en:action:fixture:1571:3", "es", 17L) shouldBe false
        MangaAllReadingIdentity.supportsRequestedLanguage(wrongLocale, 17L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("webtoon", "pt-br", 17L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("kagane", "en", 17L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("onisaga", "en", 17L) shouldBe false
        MangaAllReadingIdentity.supportsSourceLanguage("webcomics", "pt", 17L) shouldBe true
    }
}
