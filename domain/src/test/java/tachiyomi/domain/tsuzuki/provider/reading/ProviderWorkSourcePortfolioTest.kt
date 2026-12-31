package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.provider.ProviderId

class ProviderWorkSourcePortfolioTest {

    private val original = ProviderWorkCandidate(
        externalWorkId = "kx1p6",
        title = "Chainsaw Man",
        authors = listOf("Fujimoto Tatsuki"),
        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        coverageOutcome = ProviderCoverageOutcome.OBSERVED,
        coverageObservedCount = 97,
        coverageMinMilli = 1_000,
        coverageMaxMilli = 97_000,
        coverageHasMore = false,
    )

    @Test
    fun `author conflict retains exact creator names for detailed diagnosis`() {
        val candidate = original.copy(
            externalWorkId = "mangafire:7wy71",
            title = "Shadows House",
            authors = listOf("Somato"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
        )
        val assessment = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            queryTitle = "Shadows House",
            independentlyVerifiedAuthors = setOf("Soumatou"),
            candidates = listOf(candidate),
        ).single()
        assessment.workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        assessment.sourceCreatorNames shouldBe listOf("Somato")
        assessment.verifiedCreatorNames shouldBe listOf("Soumatou")
    }

    @Test
    fun `Dungeon Meshi known Ryoko romanizations allow source evidence but not editorial authority`() {
        // Galaxy A54 code8 captured the *real* MangaFire HID 52020 with
        // VERIFIED_WITH_ALIASES, 200 observed numeric chapters, and
        // AUTHOR_CONFLICT. MangaFire publicly credits "KUI Ryoko"; independently
        // sourced catalog credits include "Ryouko Kui" / "Ryōko Kui".
        // Neither name spelling, source coverage nor exact work title
        // grants a preferred edition or Reader authority.
        val observed = original.copy(
            externalWorkId = "mangafire:52020",
            title = "Dungeon Meshi",
            aliases = listOf("Delicious in Dungeon"),
            authors = listOf("KUI Ryoko"),
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 200,
            coverageMinMilli = 0,
            coverageMaxMilli = 74_000,
            coverageHasMore = true,
        )
        for (verifiedName in listOf("Ryouko Kui", "Ryōko Kui", "Kui Ryoko")) {
            val portfolio = ProviderWorkSourcePortfolio.assess(
                providerId = ProviderId("app.tsuzuki.mangaall"),
                facetId = "en",
                queryTitle = "Dungeon Meshi",
                independentlyVerifiedAuthors = setOf(verifiedName),
                candidates = listOf(observed),
            )
            portfolio.single().workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
            portfolio.single().canCollectProvisionalChapters shouldBe true
            portfolio.single().canPromoteChapters shouldBe false
            portfolio.single().canOpenReader shouldBe false
        }
        // No surname-only, different given name, or title-only relaxation.
        val other = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            queryTitle = "Dungeon Meshi",
            independentlyVerifiedAuthors = setOf("Different Kui"),
            candidates = listOf(observed),
        )
        other.single().workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        other.single().canCollectProvisionalChapters shouldBe false
        other.single().canPromoteChapters shouldBe false
        other.single().canOpenReader shouldBe false
    }

    @Test
    fun `full names tolerate explicit hyphen spelling and decomposed Unicode without merging pseudonyms`() {
        fun check(credit: String, source: String, expected: ProviderWorkVerification) {
            ProviderWorkSourcePortfolio.assess(
                ProviderId("app.tsuzuki.mangaall"),
                "en",
                "Chainsaw Man",
                setOf(credit),
                listOf(original.copy(authors = listOf(source))),
            ).single().workVerification shouldBe expected
        }
        check("Kim, Yong-Hwan", "Yonghwan Kim", ProviderWorkVerification.AUTHOR_CORROBORATED)
        check("Yonghwan Kim", "Kim Yong-Hwan", ProviderWorkVerification.AUTHOR_CORROBORATED)
        check("Ryo\u0304ko Kui", "Ryoko Kui", ProviderWorkVerification.AUTHOR_CORROBORATED)
        check("Kim Yong Hwan", "Kim Yonghwan", ProviderWorkVerification.AUTHOR_CONFLICT)
        check("Kim Yong-Hwan", "Yonghwan Lee", ProviderWorkVerification.AUTHOR_CONFLICT)
        check("Kim", "Kim Yong-Hwan", ProviderWorkVerification.AUTHOR_CONFLICT)
        check("Guowang Bixia (国王陛下)", "国王陛下", ProviderWorkVerification.AUTHOR_CORROBORATED)
        check("国王陛下", "Guowang Bixia (国王陛下)", ProviderWorkVerification.AUTHOR_CORROBORATED)
        check("Guowang Bixia", "国王陛下", ProviderWorkVerification.AUTHOR_CONFLICT)
        check("Guowang Bixia (国王陛下)", "国王", ProviderWorkVerification.AUTHOR_CONFLICT)
        check("A-B", "AB", ProviderWorkVerification.AUTHOR_CONFLICT)
    }

    @Test
    fun `Japanese title and creator marks do not collapse distinct source identities`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(title = "がく", authors = listOf("パク 花"))
        fun assess(title: String, creator: String) = ProviderWorkSourcePortfolio.assess(
            provider,
            "en",
            title,
            setOf(creator),
            listOf(candidate),
        ).single().workVerification
        assess("かく", "パク 花") shouldBe ProviderWorkVerification.TITLE_UNVERIFIED
        assess("がく", "ハク 花") shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        assess("か\u3099く", "ハ\u309Aク 花") shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
    }

    @Test
    fun `explicit bilingual creator credits compare whole spellings without granting editorial authority`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val observed = original.copy(
            externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
            title = "Unrelated Fictional Work",
        )
        fun assess(credit: String, source: String): ProviderWorkSourceAssessment =
            ProviderWorkSourcePortfolio.assess(
                mangaAll,
                "en",
                observed.title,
                setOf(credit),
                listOf(observed.copy(authors = listOf(source))),
            ).single()
        for ((credit, source) in listOf(
            "Seo Min-Jun" to "SEO Min Jun (서민준)",
            "Moonrise" to "Moonrise (문라이즈)",
            "별빛작가" to "Starlight (별빛작가)",
            "Kim Haejin (김해진)" to "Hae-Jin Kim",
            "Mira Han" to "Han Mira (한미라)",
            "문 서연" to "MS_Star (문서연)",
            "정하늘" to "Haneul Jeong (정 하늘)",
            "나 래 작가" to "나래작가",
        )) {
            val result = assess(credit, source)
            result.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
            result.canCollectProvisionalChapters shouldBe true
            result.canPromoteChapters shouldBe false
            result.canOpenReader shouldBe false
        }
        for ((credit, source) in listOf(
            "Han" to "Han Mira (한미라)",
            "Moonrise" to "Moonrise (other creator)",
            "Moonrise" to "Moonrise (문라이즈) Studio",
            "Moonrise" to "Another Moonrise (문라이즈)",
            "Mira Han" to "Han Yuna (한유나)",
            "Moonrise" to "Moonrise (A문라이즈)",
            "Moonrise" to "Moonrise (문)",
            "문 서연" to "MS_Star (문서윤)",
            "하늘 정" to "Haneul Jeong (정 하늘)",
            "문" to "MS_Star (문서연)",
            "Moon Rise" to "Moonrise",
            "서연" to "문 서연",
        )) {
            assess(credit, source).workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        }
    }

    @Test
    fun `romanization is anchored in independently published complete Hangul credits`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val item = original.copy(externalWorkId = "mangadot:42", title = "Independent Fictional Work")
        fun assess(
            names: Set<String>,
            source: String,
            candidate: ProviderWorkCandidate = item,
            query: String = item.title,
        ): ProviderWorkSourceAssessment = ProviderWorkSourcePortfolio.assess(
            provider,
            "en",
            query,
            names,
            listOf(candidate.copy(authors = listOf(source))),
        ).single()

        for ((native, latin) in listOf(
            "강 지훈" to "Ji-Hun Kang",
            "김 서윤" to "Kim Seo-Yun",
            "문 백현" to "Baek-Hyeon Mun",
            "우람" to "Woo-Ram",
            "유 소민" to "Usomin",
            "권 기운" to "Gi-Un Kwon",
        )) {
            val result = assess(setOf(native), latin)
            result.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
            result.canPromoteChapters shouldBe false
            result.canOpenReader shouldBe false
        }

        for ((native, latin) in listOf(
            "강 지훈" to "Kang",
            "강 지훈" to "Ji-Hun Kim",
            "강 지훈" to "Ji-Hyeon Kang",
            "강지훈" to "Ji-Hun Kang",
            "김 서윤" to "Yun Seo Kim",
            "김 서윤" to "Kim Seo-Yun Studio",
            "김 서윤" to "Kim Seo-Yun (다른사람)",
            "강" to "Kang",
            "Ji-Hoon Kang" to "Ji-Hun Kang",
            "Moonrise" to "Moon Rise",
        )) {
            assess(setOf(native), latin).workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        }

        assess(setOf("구나", "쿠나"), "Kuna").workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
        assess(setOf("강 지훈"), "Ji-Hun Kang", query = "Different Work")
            .workVerification shouldBe ProviderWorkVerification.TITLE_UNVERIFIED
        assess(setOf("강 지훈"), "Ji-Hun Kang", item.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED))
            .workVerification shouldBe ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED
        val emptyCoverage = item.copy(
            coverageOutcome = ProviderCoverageOutcome.EMPTY,
            coverageObservedCount = 0,
            coverageMinMilli = null,
            coverageMaxMilli = null,
            coverageHasMore = false,
        )
        val emptyAssessment = assess(setOf("강 지훈"), "Ji-Hun Kang", emptyCoverage)
        emptyAssessment.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
        emptyAssessment.canCollectProvisionalChapters shouldBe false
        emptyAssessment.canPromoteChapters shouldBe false
        emptyAssessment.canOpenReader shouldBe false
    }

    @Test
    fun `MangaFire and MangaBall can corroborate complete Korean credits without granting edition authority`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        for (id in listOf("mangafire:work", "mangaball:work")) {
            val candidate = original.copy(
                externalWorkId = id,
                authors = listOf("Ji-Hun Kang"),
                language = "en",
            )
            fun assess(item: ProviderWorkCandidate, authors: Set<String>) = ProviderWorkSourcePortfolio.assess(
                provider,
                "en",
                original.title,
                authors,
                listOf(item),
            ).single()

            val match = assess(candidate, setOf("강 지훈"))
            match.canCollectProvisionalChapters shouldBe true
            match.canPromoteChapters shouldBe false
            match.canOpenReader shouldBe false
            assess(candidate, setOf("강")).workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
            assess(candidate.copy(authors = listOf("Ji-Hun Kim")), setOf("강 지훈")).workVerification shouldBe
                ProviderWorkVerification.AUTHOR_CONFLICT
            assess(candidate.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED), setOf("강 지훈"))
                .workVerification shouldBe ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED
        }
    }

    @Test
    fun `typographic apostrophes do not reject exact titles but suffix differences remain distinct`() {
        val observed = original.copy(
            title = "An Author’s Work",
        )
        val exact = ProviderWorkSourcePortfolio.assess(
            ProviderId("app.tsuzuki.mangafire"),
            "en",
            "An Author's Work",
            setOf("Fujimoto Tatsuki"),
            listOf(observed),
        )
        exact.single().workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
        val different = ProviderWorkSourcePortfolio.assess(
            ProviderId("app.tsuzuki.mangafire"),
            "en",
            "An Author's Work 2",
            setOf("Fujimoto Tatsuki"),
            listOf(observed),
        )
        different.single().workVerification shouldBe ProviderWorkVerification.TITLE_UNVERIFIED
    }

    @Test
    fun `same work with two readable HIDs preserves both identities without choosing an edition`() {
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangafire"),
            facetId = "en",
            queryTitle = "Chainsaw Man",
            independentlyVerifiedAuthors = setOf("Tatsuki Fujimoto"),
            candidates = listOf(
                original,
                original.copy(
                    externalWorkId = "0w5k",
                    coverageObservedCount = 101,
                    coverageMaxMilli = 232_000,
                    coverageHasMore = true,
                ),
            ),
        )

        portfolio.map { it.workVerification } shouldBe
            listOf(ProviderWorkVerification.AUTHOR_CORROBORATED, ProviderWorkVerification.AUTHOR_CORROBORATED)
        portfolio.map { it.editionQualification } shouldBe
            listOf(ProviderSourceEditionQualification.UNRESOLVED, ProviderSourceEditionQualification.UNRESOLVED)
        portfolio.map { it.ref.externalWorkId } shouldBe listOf("kx1p6", "0w5k")
        portfolio.map { it.canPromoteChapters } shouldBe listOf(false, false)
        portfolio.map { it.canOpenReader } shouldBe listOf(false, false)
    }

    @Test
    fun `matching titles and coverage never compensate missing or conflicting verified authors`() {
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangafire"),
            facetId = "en",
            queryTitle = "Naruto",
            independentlyVerifiedAuthors = setOf("Kishimoto Masashi"),
            candidates = listOf(
                original.copy(externalWorkId = "missing", title = "Naruto", authors = emptyList()),
                original.copy(externalWorkId = "conflict", title = "Naruto", authors = listOf("Different Author")),
                original.copy(
                    externalWorkId = "unknown-detail",
                    title = "Naruto",
                    detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED,
                ),
            ),
        )
        portfolio.map { it.workVerification } shouldBe listOf(
            ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
            ProviderWorkVerification.AUTHOR_CONFLICT,
            ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED,
        )
        portfolio.any { it.canPromoteChapters || it.canOpenReader } shouldBe false
    }

    @Test
    fun `colored variant remains distinct even when its author and title match`() {
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangafire"),
            facetId = "en",
            queryTitle = "Vagabond",
            independentlyVerifiedAuthors = setOf("Takehiko Inoue"),
            candidates = listOf(
                original.copy(
                    externalWorkId = "qnlvj",
                    title = "Vagabond",
                    aliases = listOf("Vagabond (Official Colored)"),
                    authors = listOf("Inoue Takehiko"),
                    detailOutcome = ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
                ),
                original.copy(
                    externalWorkId = "4mx",
                    title = "Vagabond",
                    authors = listOf("Inoue Takehiko"),
                ),
            ),
        )
        portfolio.map { it.editionQualification } shouldBe listOf(
            ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT,
            ProviderSourceEditionQualification.UNRESOLVED,
        )
        portfolio.map { it.canPromoteChapters } shouldBe listOf(false, false)
    }

    @Test
    fun `MangaFire source slug explicitly colored cannot masquerade as unqualified original edition`() {
        val provider = ProviderId("app.tsuzuki.mangafire")
        val candidates = listOf(
            original.copy(
                externalWorkId = "729pj",
                title = "One Punch-Man",
                url = "https://mangafire.to/title/729pj-one-punch-man-fan-coloredd",
                authors = listOf("ONE"),
            ),
            original.copy(
                externalWorkId = "oo4",
                title = "One Punch-Man",
                url = "https://mangafire.to/title/oo4-one-punch-man",
                authors = listOf("ONE"),
            ),
        )
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = provider,
            facetId = "en",
            queryTitle = "One Punch-Man",
            independentlyVerifiedAuthors = setOf("ONE"),
            candidates = candidates,
        )
        portfolio.map { it.workVerification } shouldBe listOf(
            ProviderWorkVerification.AUTHOR_CORROBORATED,
            ProviderWorkVerification.AUTHOR_CORROBORATED,
        )
        portfolio.map { it.editionQualification } shouldBe listOf(
            ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT,
            ProviderSourceEditionQualification.UNRESOLVED,
        )
        portfolio.map { it.canCollectProvisionalChapters } shouldBe listOf(false, true)
    }

    @Test
    fun `source slug qualifier requires exact MangaFire HTTPS work HID and does not guess variants`() {
        val invalidUrls = listOf(
            "https://evil.example/title/729pj-one-punch-man-fan-colored",
            "http://mangafire.to/title/729pj-one-punch-man-fan-colored",
            "https://mangafire.to/title/foreign-one-punch-man-fan-colored",
            "https://mangafire.to/read/one-punch-man-fan-colored.729pj",
            "https://mangafire.to/title/729pj-one-punch-man?variant=colored",
        )
        invalidUrls.forEach { url ->
            val item = original.copy(
                externalWorkId = "729pj",
                title = "One Punch-Man",
                url = url,
                authors = listOf("ONE"),
            )
            val portfolio = ProviderWorkSourcePortfolio.assess(
                providerId = ProviderId("app.tsuzuki.mangafire"),
                facetId = "en",
                queryTitle = "One Punch-Man",
                independentlyVerifiedAuthors = setOf("ONE"),
                candidates = listOf(item),
            )
            portfolio.single().editionQualification shouldBe ProviderSourceEditionQualification.UNRESOLVED
        }
    }

    @Test
    fun `without independently verified canonical authors no source can be work corroborated`() {
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangafire"),
            facetId = "en",
            queryTitle = "Bleach",
            independentlyVerifiedAuthors = null,
            candidates = listOf(
                original.copy(externalWorkId = "703ny", title = "Bleach", authors = listOf("Tite Kubo")),
                original.copy(externalWorkId = "jjrxn", title = "Bleach", authors = listOf("Kubo Tite")),
            ),
        )
        portfolio.map { it.workVerification } shouldBe listOf(
            ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
            ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
        )
    }

    @Test
    fun `duplicate HID does not become a separate provider work association`() {
        val portfolio = ProviderWorkSourcePortfolio.assess(
            providerId = ProviderId("app.tsuzuki.mangafire"),
            facetId = "en",
            queryTitle = "Chainsaw Man",
            independentlyVerifiedAuthors = setOf("Fujimoto Tatsuki"),
            candidates = listOf(original, original.copy(coverageObservedCount = 101)),
        )
        portfolio.map { it.ref.externalWorkId } shouldBe listOf("kx1p6")
    }

    @Test
    fun `MangaAll excludes unverified MangaDex search hits from trusted source portfolio`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val verified = original.copy(
            externalWorkId = "mangafire:kx1p6",
            title = "Chainsaw Man",
            url = "https://mangafire.to/title/kx1p6-chainsaw-man",
        )
        val unverified = original.copy(
            externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
            url = "https://mangafire.to/title/kx1p6-chainsaw-man",
            // A similarly named MangaDex search hit cannot borrow MangaFire's
            // details, authors or chapter coverage for automatic source trust.
            detailOutcome = ProviderWorkDetailOutcome.NOT_NEEDED,
            authors = emptyList(),
            coverageOutcome = ProviderCoverageOutcome.UNKNOWN,
            coverageObservedCount = null,
            coverageMinMilli = null,
            coverageMaxMilli = null,
            coverageHasMore = null,
        )
        val fake = original.copy(externalWorkId = "mangafire:", title = "Chainsaw Man")
        val candidates = ProviderWorkSourcePortfolio.trustedCandidates(
            providerId = mangaAll,
            facetId = "en",
            candidates = listOf(verified, unverified, fake),
        )
        candidates shouldBe listOf(verified)
        ProviderWorkSourcePortfolio.trustedCandidates(mangaAll, "pt-br", listOf(verified)) shouldBe emptyList()
        ProviderWorkSourcePortfolio.trustedCandidates(
            ProviderId("org.example.unrelated"),
            "en",
            listOf(verified),
        ) shouldBe emptyList()
        val assessments = ProviderWorkSourcePortfolio.assess(
            providerId = mangaAll,
            facetId = "en",
            queryTitle = "Chainsaw Man",
            independentlyVerifiedAuthors = setOf("Fujimoto Tatsuki"),
            candidates = candidates,
        )
        assessments.single().ref.externalWorkId shouldBe "mangafire:kx1p6"
        assessments.single().workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
        assessments.single().canPromoteChapters shouldBe false
        assessments.single().canOpenReader shouldBe false
    }

    @Test
    fun `MangaDex enters provisional portfolio only with exact author and facet-bound chapter evidence`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val verified = original.copy(
            externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
            title = "Chainsaw Man",
            url = null,
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            authors = listOf("Fujimoto Tatsuki"),
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 1,
            coverageMinMilli = 1_000,
            coverageMaxMilli = 1_000,
            coverageHasMore = true,
        )
        for (language in MANGAALL_MANGADEX_LANGUAGES.sorted()) {
            val sources = ProviderWorkSourcePortfolio.trustedCandidates(
                mangaAll,
                language,
                listOf(
                    verified,
                    verified.copy(externalWorkId = "mangadex:not-a-uuid"),
                    verified.copy(authors = emptyList()),
                    verified.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED),
                    verified.copy(
                        coverageOutcome = ProviderCoverageOutcome.FAILED,
                        coverageObservedCount = null,
                        coverageMinMilli = null,
                        coverageMaxMilli = null,
                        coverageHasMore = null,
                    ),
                ),
            )
            sources shouldBe listOf(verified)
            val assessed = ProviderWorkSourcePortfolio.assess(
                mangaAll,
                language,
                "Chainsaw Man",
                setOf("Tatsuki Fujimoto"),
                sources,
            )
            assessed.single().workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
            assessed.single().canCollectProvisionalChapters shouldBe true
            assessed.single().canPromoteChapters shouldBe false
            assessed.single().canOpenReader shouldBe false
        }
        ProviderWorkSourcePortfolio.trustedCandidates(mangaAll, "ja", listOf(verified)) shouldBe emptyList()
        ProviderWorkSourcePortfolio.trustedCandidates(mangaAll, "fr", listOf(verified)) shouldBe emptyList()
        for (language in listOf("pt", "es")) {
            ProviderWorkSourcePortfolio.trustedCandidates(
                mangaAll,
                language,
                listOf(verified.copy(externalWorkId = "mangafire:kx1p6")),
            ) shouldBe emptyList()
            ProviderWorkSourcePortfolio.trustedCandidates(
                mangaAll,
                language,
                listOf(verified.copy(externalWorkId = "mangadot:317")),
            ) shouldBe emptyList()
        }
        ProviderWorkSourcePortfolio.trustedCandidates(
            mangaAll,
            "en",
            listOf(verified.copy(externalWorkId = "mangadot:317")),
        ) shouldBe emptyList()
    }

    @Test
    fun `unnumbered source observations pass through the evidence adapter unchanged`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val observation = ProviderChapterObservation(
            providerChapterId = "mangadex:aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
            rawLabel = "Unnumbered source entry",
            rawNumber = null,
            title = "Prologue",
            language = "pt",
        )

        val evidence = ProviderChapterEvidenceAdapter(clock = { 123L }).toEvidence(
            canonicalTitleId = "title",
            binding = ProviderBindingRef(
                providerId = mangaAll,
                facetId = "pt",
                externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
            ),
            observations = listOf(observation),
        ).single()

        evidence.rawNumber shouldBe null
        evidence.rawLabel shouldBe "Unnumbered source entry"
        evidence.title shouldBe "Prologue"
        evidence.authority shouldBe ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
    }

    @Test
    fun `MangaDex unnumbered source rows are observable but never promote or open Reader`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val unnumbered = original.copy(
            externalWorkId = "mangadex:11111111-2222-4333-8444-555555555555",
            title = "Spirit Fingers",
            url = null,
            detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
            authors = listOf("Han Kyoung Chal"),
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = 2,
            coverageMinMilli = null,
            coverageMaxMilli = null,
            coverageHasMore = false,
        )

        val trusted = ProviderWorkSourcePortfolio.trustedCandidates(mangaAll, "en", listOf(unnumbered))
        trusted shouldBe listOf(unnumbered)
        val assessment = ProviderWorkSourcePortfolio.assess(
            mangaAll,
            "en",
            "Spirit Fingers",
            setOf("Han Kyoung Chal"),
            trusted,
        ).single()

        assessment.sourceChapterPageAttested shouldBe true
        assessment.canCollectProvisionalChapters shouldBe true
        assessment.canPromoteChapters shouldBe false
        assessment.canOpenReader shouldBe false
    }

    @Test
    fun `MangaAll MangaFire internal HID URL still attests special edition and forbids foreign origin`() {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val colored = original.copy(
            externalWorkId = "mangafire:729pj",
            title = "One Punch-Man",
            url = "https://mangafire.to/title/729pj-one-punch-man-fan-coloredd",
            authors = listOf("ONE"),
        )
        ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
            mangaAll,
            colored,
            "One Punch-Man",
        ) shouldBe true
        ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
            mangaAll,
            colored.copy(url = "https://mangadot.net/title/729pj-one-punch-man-fan-coloredd"),
            "One Punch-Man",
        ) shouldBe false
        ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
            mangaAll,
            colored.copy(externalWorkId = "mangadot:729pj"),
            "One Punch-Man",
        ) shouldBe false
    }

    @Test
    fun `code13 Webcomics requires independently corroborated author and observed coverage`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(externalWorkId = "webcomics:" + "a".repeat(24), language = "pt-br")
        fun trusted(item: ProviderWorkCandidate, version: Long = 13L, facet: String = "pt-br") =
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(item), version)
        trusted(candidate) shouldBe listOf(candidate)
        trusted(candidate, 12L) shouldBe emptyList()
        trusted(candidate, facet = "pt") shouldBe emptyList()
        trusted(candidate.copy(authors = emptyList())) shouldBe emptyList()
        trusted(candidate.copy(externalWorkId = "webcomics:bad")) shouldBe emptyList()
        val assessment = ProviderWorkSourcePortfolio.assess(
            provider,
            "pt-br",
            candidate.title,
            setOf("Tatsuki Fujimoto"),
            trusted(candidate),
        ).single()
        assessment.canCollectProvisionalChapters shouldBe true
        assessment.canOpenReader shouldBe false
    }

    @Test
    fun `punctuation-only source credits do not enter the trusted portfolio`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(externalWorkId = "webcomics:" + "a".repeat(24), language = "pt")
        for (credits in listOf(listOf("???"), listOf("--"), listOf("???", "--"))) {
            val sparse = candidate.copy(authors = credits)
            ProviderWorkSourcePortfolio.trustedCandidates(provider, "pt", listOf(sparse), 16L) shouldBe emptyList()
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, "pt", sparse, 16L) shouldBe
                setOf(ProviderWorkSourceTrustRejectionReason.AUTHOR_MISSING)
            ProviderWorkSourcePortfolio.assess(
                provider,
                "pt",
                sparse.title,
                setOf("Tatsuki Fujimoto"),
                listOf(sparse),
            ).single().workVerification shouldBe ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE
        }
    }

    @Test
    fun `code14 Kagane enters provisional portfolio only with exact identity and observed coverage`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        for (facet in listOf("en", "pt-br", "pt", "es")) {
            val candidate = original.copy(externalWorkId = "kagane:series", language = facet)
            fun trusted(item: ProviderWorkCandidate, version: Long = 14L, language: String = facet) =
                ProviderWorkSourcePortfolio.trustedCandidates(provider, language, listOf(item), version)
            trusted(candidate) shouldBe listOf(candidate)
            trusted(candidate, 13L) shouldBe emptyList()
            trusted(candidate, 15L) shouldBe listOf(candidate)
            trusted(candidate, 16L) shouldBe emptyList()
            trusted(candidate, language = "fr") shouldBe emptyList()
            trusted(candidate.copy(externalWorkId = "kagane:series:book")) shouldBe emptyList()
            trusted(candidate.copy(authors = emptyList())) shouldBe emptyList()
            trusted(candidate.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED)) shouldBe emptyList()
            trusted(
                candidate.copy(
                    coverageOutcome = ProviderCoverageOutcome.EMPTY,
                    coverageObservedCount = 0,
                    coverageMinMilli = null,
                    coverageMaxMilli = null,
                    coverageHasMore = false,
                ),
            ) shouldBe emptyList()
            trusted(candidate.copy(language = if (facet == "pt") "pt-br" else "pt")) shouldBe emptyList()
            val assessment = ProviderWorkSourcePortfolio.assess(
                provider,
                facet,
                candidate.title,
                setOf("Tatsuki Fujimoto"),
                trusted(candidate),
            ).single()
            assessment.canCollectProvisionalChapters shouldBe true
            assessment.canOpenReader shouldBe false
            ProviderWorkSourcePortfolio.assess(
                provider,
                facet,
                candidate.title,
                setOf("Unrelated Author"),
                trusted(candidate),
            ).single().canCollectProvisionalChapters shouldBe false
        }
    }

    @Test
    fun `expanded source creators require exact identity coverage and full independent Hangul credit`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val sources = listOf(
            "atsumaru:work" to "en",
            "onisaga:work" to "pt-br",
            "webcomics:" + "a".repeat(24) to "pt-br",
        )
        for ((id, facet) in sources) {
            val candidate = original.copy(externalWorkId = id, language = facet, authors = listOf("Ji-Hun Kang"))
            fun assess(item: ProviderWorkCandidate, names: Set<String>) =
                ProviderWorkSourcePortfolio.assess(provider, facet, item.title, names, listOf(item)).single()
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 13L) shouldBe
                listOf(candidate)
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 12L) shouldBe emptyList()
            assess(candidate, setOf("강 지훈")).canCollectProvisionalChapters shouldBe true
            assess(candidate, setOf("강 지훈")).canOpenReader shouldBe false
            assess(candidate.copy(authors = listOf("Kang")), setOf("강 지훈")).workVerification shouldBe
                ProviderWorkVerification.AUTHOR_CONFLICT
            assess(candidate, setOf("Ji-Hoon Kang")).workVerification shouldBe ProviderWorkVerification.AUTHOR_CONFLICT
            assess(candidate.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED), setOf("강 지훈"))
                .workVerification shouldBe ProviderWorkVerification.SOURCE_DETAIL_UNVERIFIED
        }
    }

    @Test
    fun `code16 portfolio admits only active expanded sources and rejects parked providers`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val active = listOf(
            "mangaball:work" to "pt-br",
            "atsumaru:work" to "en",
            "webcomics:" + "a".repeat(24) to "pt",
        )
        for ((id, facet) in active) {
            val candidate = original.copy(externalWorkId = id, language = facet)
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, facet, candidate, 16L) shouldBe emptySet()
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 16L) shouldBe
                listOf(candidate)
        }
        for ((id, facet) in listOf("kagane:series" to "pt-br", "onisaga:fixture" to "en")) {
            val candidate = original.copy(externalWorkId = id, language = facet)
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, facet, candidate, 16L) shouldBe
                setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 16L) shouldBe emptyList()
        }
        val webcomicsPtBr = original.copy(
            externalWorkId = "webcomics:" + "a".repeat(24),
            language = "pt-br",
        )
        ProviderWorkSourcePortfolio.trustRejectionReasons(provider, "pt-br", webcomicsPtBr, 16L) shouldBe
            setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_LANGUAGE)
        ProviderWorkSourcePortfolio.trustedCandidates(provider, "pt-br", listOf(webcomicsPtBr), 16L) shouldBe
            emptyList()
    }

    @Test
    fun `code18 restores expanded source portfolio admission and exact rejection diagnostics`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val sources = listOf(
            "mangaball:work" to "pt-br",
            "atsumaru:work" to "en",
            "webcomics:" + "a".repeat(24) to "pt",
            "webtoon:es:action:fixture:1571" to "es",
        )
        for ((id, facet) in sources) {
            val candidate = original.copy(externalWorkId = id, language = facet)
            fun trusted(item: ProviderWorkCandidate, version: Long = 18L) =
                ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(item), version)
            fun reasons(item: ProviderWorkCandidate, version: Long = 18L) =
                ProviderWorkSourcePortfolio.trustRejectionReasons(provider, facet, item, version)
            trusted(candidate) shouldBe listOf(candidate)
            trusted(candidate, 17L) shouldBe listOf(candidate)
            reasons(candidate) shouldBe emptySet()
            trusted(candidate, 19L) shouldBe listOf(candidate)
            reasons(candidate, 19L) shouldBe emptySet()
            // Candidate evidence alone cannot grant reader access or promote a chapter.
            trusted(candidate, 20L) shouldBe listOf(candidate)
            trusted(candidate, 21L) shouldBe listOf(candidate)
            reasons(candidate, 20L) shouldBe emptySet()
            reasons(candidate, 21L) shouldBe emptySet()
            trusted(candidate, 22L) shouldBe emptyList()
            reasons(candidate, 22L) shouldBe setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)

            val incomplete = candidate.copy(
                detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED,
                authors = emptyList(),
                coverageOutcome = ProviderCoverageOutcome.UNKNOWN,
                coverageObservedCount = null,
                coverageMinMilli = null,
                coverageMaxMilli = null,
                coverageHasMore = null,
            )
            trusted(incomplete) shouldBe emptyList()
            trusted(incomplete, 20L) shouldBe emptyList()
            trusted(incomplete, 21L) shouldBe emptyList()
            reasons(incomplete) shouldBe setOf(
                ProviderWorkSourceTrustRejectionReason.DETAIL_FAILED,
                ProviderWorkSourceTrustRejectionReason.AUTHOR_MISSING,
                ProviderWorkSourceTrustRejectionReason.COVERAGE_UNKNOWN,
            )
            reasons(incomplete, 20L) shouldBe reasons(incomplete)
            reasons(incomplete, 21L) shouldBe reasons(incomplete)
            val verified = ProviderWorkSourcePortfolio.assess(
                provider,
                facet,
                candidate.title,
                candidate.authors.toSet(),
                trusted(candidate),
            ).single()
            verified.canCollectProvisionalChapters shouldBe true
            verified.canOpenReader shouldBe false
            verified.canPromoteChapters shouldBe false
            val candidate20 = ProviderWorkSourcePortfolio.assess(
                provider,
                facet,
                candidate.title,
                candidate.authors.toSet(),
                trusted(candidate, 20L),
            ).single()
            candidate20.canCollectProvisionalChapters shouldBe true
            candidate20.canOpenReader shouldBe false
            candidate20.canPromoteChapters shouldBe false
        }

        for (id in listOf("kagane:series", "onisaga:fixture", "comick:fixture", "comikey:fixture")) {
            val parked = original.copy(externalWorkId = id, language = "en")
            ProviderWorkSourcePortfolio.trustedCandidates(provider, "en", listOf(parked), 18L) shouldBe emptyList()
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, "en", parked, 18L) shouldBe
                setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_SOURCE)
        }
    }

    @Test
    fun `code17 Webtoon requires same locale independent creator and observed coverage`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(
            externalWorkId = "webtoon:en:action:fixture:1571",
            language = "en",
        )
        fun trusted(item: ProviderWorkCandidate, facet: String = "en", code: Long = 17L) =
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(item), code)
        trusted(candidate) shouldBe listOf(candidate)
        trusted(candidate, code = 16L) shouldBe emptyList()
        trusted(candidate, facet = "es") shouldBe emptyList()
        trusted(candidate.copy(language = "es"), facet = "es") shouldBe emptyList()
        trusted(candidate.copy(externalWorkId = "webtoon:en:action:fixture:0")) shouldBe emptyList()
        trusted(candidate.copy(authors = emptyList())) shouldBe emptyList()
        trusted(candidate.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED)) shouldBe emptyList()
        val verified = ProviderWorkSourcePortfolio.assess(
            provider,
            "en",
            candidate.title,
            candidate.authors.toSet(),
            trusted(candidate),
        ).single()
        verified.canCollectProvisionalChapters shouldBe true
        verified.canOpenReader shouldBe false
    }

    @Test
    fun `code14 Webcomics exposes exact trust rejection reasons without relaxing admission`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(externalWorkId = "webcomics:" + "a".repeat(24), language = null)
        for (facet in listOf("en", "pt", "es")) {
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, facet, candidate, 14L) shouldBe emptySet()
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 14L) shouldBe
                listOf(candidate)
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 15L) shouldBe
                listOf(candidate)
            ProviderWorkSourcePortfolio.trustRejectionReasons(provider, facet, candidate, 16L) shouldBe emptySet()
            ProviderWorkSourcePortfolio.trustedCandidates(provider, facet, listOf(candidate), 16L) shouldBe
                listOf(candidate)
        }
        ProviderWorkSourcePortfolio.trustRejectionReasons(provider, "pt-br", candidate, 14L) shouldBe
            setOf(ProviderWorkSourceTrustRejectionReason.UNSUPPORTED_LANGUAGE)
        ProviderWorkSourcePortfolio.trustedCandidates(provider, "pt-br", listOf(candidate), 14L) shouldBe emptyList()

        val incomplete = candidate.copy(
            authors = emptyList(),
            detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED,
            coverageOutcome = ProviderCoverageOutcome.UNKNOWN,
            coverageObservedCount = null,
            coverageMinMilli = null,
            coverageMaxMilli = null,
            coverageHasMore = null,
        )
        ProviderWorkSourcePortfolio.trustRejectionReasons(provider, "pt", incomplete, 14L) shouldBe setOf(
            ProviderWorkSourceTrustRejectionReason.DETAIL_FAILED,
            ProviderWorkSourceTrustRejectionReason.AUTHOR_MISSING,
            ProviderWorkSourceTrustRejectionReason.COVERAGE_UNKNOWN,
        )
        ProviderWorkSourcePortfolio.trustedCandidates(provider, "pt", listOf(incomplete), 14L) shouldBe emptyList()
    }

    @Test
    fun `code14 Webcomics publication keeps router-equivalent exact title identity`() {
        val provider = ProviderId("app.tsuzuki.mangaall")
        val candidate = original.copy(
            externalWorkId = "webcomics:" + "a".repeat(24),
            title = "Café: Fixture",
        )
        val trusted = ProviderWorkSourcePortfolio.trustedCandidates(provider, "pt", listOf(candidate), 14L)
        trusted shouldBe listOf(candidate)
        val assessment = ProviderWorkSourcePortfolio.assess(
            providerId = provider,
            facetId = "pt",
            queryTitle = "Cafe Fixture",
            independentlyVerifiedAuthors = setOf("Fujimoto Tatsuki"),
            candidates = trusted,
        ).single()
        assessment.workVerification shouldBe ProviderWorkVerification.AUTHOR_CORROBORATED
        assessment.canCollectProvisionalChapters shouldBe true
        assessment.canPromoteChapters shouldBe false
        assessment.canOpenReader shouldBe false

        val qualified = candidate.copy(title = "Café: Fixture Special Edition")
        val rejected = ProviderWorkSourcePortfolio.assess(
            providerId = provider,
            facetId = "pt",
            queryTitle = "Cafe Fixture",
            independentlyVerifiedAuthors = setOf("Fujimoto Tatsuki"),
            candidates = listOf(qualified),
        ).single()
        rejected.workVerification shouldBe ProviderWorkVerification.TITLE_UNVERIFIED
        rejected.canCollectProvisionalChapters shouldBe false
    }
}
