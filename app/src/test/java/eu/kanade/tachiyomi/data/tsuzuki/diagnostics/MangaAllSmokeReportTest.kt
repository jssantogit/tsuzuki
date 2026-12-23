package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicatesWithGroups
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticEvent
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticOutcome
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticReason
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticStage

class MangaAllSmokeReportTest {
    @Test
    fun `reader funnel exports identity and authorization rejection subreasons`() {
        val report = MangaAllSmokeReport(
            runId = "reader-diagnostics",
            startedAtMillis = 1L,
            works = listOf(
                SmokeWorkReport(
                    query = "Fixture",
                    stages = emptyList(),
                    readerSamples = listOf(
                        SmokeReaderSample(
                            chapterNumber = "1",
                            chapterVolume = null,
                            facets = listOf(
                                SmokeReaderFacet(
                                    source = "MANGAFIRE",
                                    language = "en",
                                    observed = true,
                                    knownWorks = 1,
                                    eligibleWorks = 0,
                                    mappedRows = 1,
                                    matchingUnmapped = 0,
                                    matchingOtherChapter = 0,
                                    preDedup = 0,
                                    options = 0,
                                    labelEligible = 0,
                                    rejections = mapOf("SOURCE_NOT_AUTHORIZED" to 1),
                                    identityRejections = mapOf("CHAPTER_IDENTITY_MISMATCH" to 1),
                                    authorizationRejections = mapOf("BIBLIOGRAPHIC_REVALIDATION_REQUIRED" to 1),
                                ),
                            ),
                            unattributedMapped = 0,
                        ),
                    ),
                ),
            ),
        )

        val encoded = Json.encodeToString(MangaAllSmokeReport.serializer(), report)
        encoded.contains("\"identityRejections\":{\"CHAPTER_IDENTITY_MISMATCH\":1}") shouldBe true
        encoded.contains("\"authorizationRejections\":{\"BIBLIOGRAPHIC_REVALIDATION_REQUIRED\":1}") shouldBe true
    }

    @Test
    fun `corpus accepts quoted commas and newlines without repeating titles`() {
        parseSmokeCorpus(" The Boxer, \"Hello, World\"\nTHE BOXER, Oshi no Ko ") shouldBe
            listOf("The Boxer", "Hello, World", "Oshi no Ko")
        assertThrows(IllegalArgumentException::class.java) { parseSmokeCorpus("\"unfinished") }
        assertThrows(IllegalArgumentException::class.java) { parseSmokeCorpus("  , ") }
        assertThrows(IllegalArgumentException::class.java) {
            parseSmokeCorpus((1..51).joinToString(",") { "Title $it" })
        }
    }

    @Test
    fun `independent catalog materialization failures use safe diagnostic codes`() {
        smokeFailureReason(
            IllegalStateException("No independently published provider identity is available for this catalog item"),
        ) shouldBe "INDEPENDENT_IDENTITY_UNAVAILABLE"
        smokeFailureReason(
            IllegalStateException("No enabled independent metadata provider verified this catalog identity"),
        ) shouldBe "INDEPENDENT_IDENTITY_UNVERIFIED"
        smokeFailureReason(
            IllegalStateException("Independent providers returned identities that could not be reconciled safely"),
        ) shouldBe "INDEPENDENT_IDENTITY_CONFLICT"
        smokeFailureReason(
            IllegalStateException("Current search details conflict with an independent catalog identity"),
        ) shouldBe "CURRENT_SEARCH_IDENTITY_CONFLICT"
        smokeFailureReason(
            IllegalStateException("Independent catalog details conflict with the requested identity"),
        ) shouldBe "INDEPENDENT_IDENTITY_CONFLICT"
        smokeFailureReason(
            IllegalStateException("Do not export arbitrary exception text"),
        ) shouldBe "IllegalStateException"
    }

    @Test
    fun `long title retrieval hint never replaces exact expected title`() {
        val expected = "Once Upon a Time in Spirit Sword Mountain"
        val hint = smokeFallbackRetrievalQuery(expected)
        hint shouldBe "Spirit Sword Mountain"
        smokeFallbackRetrievalQuery("Blue Period") shouldBe null
        val unrelated = CatalogItem("kitsu", "1", "Spirit Sword Mountain", format = CatalogItemFormat.MANHUA)
        val exactAlias = unrelated.copy(providerId = "2", titles = mapOf("en" to expected))
        val novel = exactAlias.copy(providerId = "3", format = CatalogItemFormat.NOVEL)

        selectMangaAllSmokeCandidates(expected, listOf(unrelated, exactAlias, novel)).eligible shouldBe
            listOf(exactAlias)
        selectMangaAllSmokeCandidates(expected, listOf(unrelated, novel)).eligible shouldBe emptyList()
    }

    @Test
    fun `independent bilingual manhua record can be tested without linking its sparse peer`() {
        val sparse = CatalogItem(
            "kitsu",
            "54237",
            "The Last Human",
            titles = mapOf("zh_cn" to "末世凡人"),
            startDate = "2018-01-01",
            format = CatalogItemFormat.MANHUA,
            externalIds = mapOf("kitsu" to "54237"),
        )
        val verified = CatalogItem(
            "mangaupdates",
            "39390045680",
            "Mortals of the Doom",
            titles = mapOf("en" to "The Last Human", "zh" to "末世凡人"),
            startDate = "2018",
            format = CatalogItemFormat.MANHUA,
            authors = listOf("Fixture Creator"),
            externalIds = mapOf("mangaupdates" to "39390045680"),
        )
        fun select(left: CatalogItem, right: CatalogItem): CatalogItem? = selectVerifiedManhuaAliasForSmoke(
            sparse.title,
            listOf(left, right),
            listOf(left, right).associateBy { it.provider to it.providerId },
        )
        select(sparse, verified) shouldBe verified
        select(sparse, verified)?.externalIds shouldBe verified.externalIds
        select(sparse, verified.copy(startDate = "2020")) shouldBe null
        select(sparse, verified.copy(titles = mapOf("en" to sparse.title))) shouldBe null
        select(sparse.copy(authors = listOf("Other Creator")), verified) shouldBe null
        select(sparse, verified.copy(authors = emptyList())) shouldBe null
        select(sparse, verified.copy(identityConflict = true)) shouldBe null
    }

    @Test
    fun `Hikka translated editions remain detail candidates beside direct MAL titles`() {
        val main = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            chapterCount = 240,
        )
        val extras = main.copy(
            providerId = "161696",
            startDate = "2018-03-06",
            chapterCount = 16,
            volumeCount = 1,
            titles = mapOf("en" to "The Fable Extras"),
        )
        val hikkaMain = main.copy(
            provider = "hikka",
            providerId = "the-fable-main",
            title = "Байка",
            titles = mapOf("en" to "The Fable"),
            startDate = "2014-10-31",
            hasIdentityConflict = true,
        )
        val hikkaExtras = hikkaMain.copy(
            providerId = "the-fable-extras",
            title = "Байка Екстра",
            startDate = "2018-03-05",
            chapterCount = 16,
        )
        val selection = selectMangaAllSmokeCandidates(
            "The Fable",
            listOf(main, extras, hikkaMain, hikkaExtras),
        )
        selection.eligible shouldBe listOf(main, extras, hikkaMain, hikkaExtras)
        smokeReaderEligibility(hikkaMain, selection) shouldBe "PRIMARY_READER_FORMAT"
        smokeReaderEligibility(hikkaExtras, selection) shouldBe "PRIMARY_READER_FORMAT"
    }

    @Test
    fun `reader selection excludes novels and prefers primary formats over one shots`() {
        val manga = CatalogItem("mal", "1", "The Witch and the Beast", format = CatalogItemFormat.MANGA)
        val oneShot = CatalogItem("mal", "2", "The Witch and the Beast", format = CatalogItemFormat.ONE_SHOT)
        val novel = CatalogItem("kitsu", "3", "The Witch and the Beast", format = CatalogItemFormat.NOVEL)
        val unknown = CatalogItem("kitsu", "4", "The Witch and the Beast", format = CatalogItemFormat.UNKNOWN)
        val selection = selectMangaAllSmokeCandidates(
            "The Witch and the Beast",
            listOf(oneShot, novel, unknown, manga),
        )

        selection.exact shouldBe listOf(oneShot, novel, unknown, manga)
        selection.eligible shouldBe listOf(manga)
        smokeReaderEligibility(manga, selection) shouldBe "PRIMARY_READER_FORMAT"
        smokeReaderEligibility(oneShot, selection) shouldBe "SUPPRESSED_BY_PRIMARY_FORMAT"
        smokeReaderEligibility(novel, selection) shouldBe "EXCLUDED_NOVEL"
        smokeReaderEligibility(unknown, selection) shouldBe "EXCLUDED_UNKNOWN_FORMAT"
    }

    @Test
    fun `direct reader title suppresses unrelated title map aliases of the same format`() {
        val direct = CatalogItem("mal", "1", "Blue Period", format = CatalogItemFormat.MANGA)
        val unrelatedAlias = CatalogItem(
            "mal",
            "2",
            "Nigai Kajitsu",
            titles = mapOf("en" to "Blue Period"),
            format = CatalogItemFormat.MANGA,
        )
        val selection = selectMangaAllSmokeCandidates("Blue Period", listOf(unrelatedAlias, direct))

        selection.eligible shouldBe listOf(direct)
        smokeReaderEligibility(unrelatedAlias, selection) shouldBe "SUPPRESSED_BY_DIRECT_TITLE_MATCH"
    }

    @Test
    fun `localized catalog aliases remain candidates alongside a primary title`() {
        val main = CatalogItem(
            "mal",
            "136866",
            "Wan Zha Chao Huang",
            titles = mapOf("en" to "Cheating Men Must Die"),
            format = CatalogItemFormat.MANHUA,
            startDate = "2019-01-26",
        )
        val direct = main.copy(
            provider = "kitsu",
            providerId = "55106",
            title = "Cheating Men Must Die",
            titles = emptyMap(),
        )
        val localized = main.copy(
            provider = "hikka",
            providerId = "wan-zha-chao-huang",
            title = "Обманщики повинні померти",
            hasIdentityConflict = true,
        )
        val unrelated = main.copy(providerId = "other", startDate = "2000-01-01")
        val rows = listOf(main, direct, localized, unrelated)
        val selection = selectMangaAllSmokeCandidates("Cheating Men Must Die", rows)

        selection.eligible shouldBe listOf(main, direct, localized)
        smokeReaderEligibility(main, selection) shouldBe "PRIMARY_READER_FORMAT"
        smokeReaderEligibility(localized, selection) shouldBe "PRIMARY_READER_FORMAT"
        smokeReaderEligibility(unrelated, selection) shouldBe "SUPPRESSED_BY_DIRECT_TITLE_MATCH"
    }

    @Test
    fun `excluded novel title does not suppress readable manhua aliases`() {
        val novel = CatalogItem("kitsu", "1", "Please Take My Brother Away", format = CatalogItemFormat.NOVEL)
        val manhuaA = CatalogItem(
            "mal",
            "2",
            "Please Take My Brother Away Manhua",
            titles = mapOf("en" to "Please Take My Brother Away"),
            format = CatalogItemFormat.MANHUA,
        )
        val manhuaB = CatalogItem(
            "mangaupdates",
            "3",
            "Qing Yu Nian",
            titles = mapOf("en" to "Please Take My Brother Away"),
            format = CatalogItemFormat.MANHUA,
        )
        val selection = selectMangaAllSmokeCandidates(
            "Please Take My Brother Away",
            listOf(novel, manhuaA, manhuaB),
        )

        selection.eligible shouldBe listOf(manhuaA, manhuaB)
        smokeReaderEligibility(novel, selection) shouldBe "EXCLUDED_NOVEL"
    }

    @Test
    fun `exact detail response does not certify contradictory bibliography`() {
        val clean = SmokeBibliographyDetailEvidence(outcome = "VERIFIED", identityConflict = false)
        val conflict = clean.copy(identityConflict = true)
        smokeBibliographyDetailStageOutcome(listOf(clean), 0) shouldBe SmokeOutcome.PASSED
        smokeBibliographyDetailStageOutcome(listOf(clean, conflict), 0) shouldBe SmokeOutcome.PARTIAL
        smokeBibliographyDetailStageOutcome(listOf(clean.copy(identityConflict = null)), 0) shouldBe
            SmokeOutcome.PARTIAL
        smokeBibliographyDetailStageOutcome(listOf(clean), 1) shouldBe SmokeOutcome.PARTIAL
    }

    @Test
    fun `same format duplicate identities remain ambiguous after reader filtering`() {
        val first = CatalogItem("mal", "1", "The Fable", format = CatalogItemFormat.MANGA)
        val second = CatalogItem("mal", "2", "The Fable", format = CatalogItemFormat.MANGA)
        val selection = selectMangaAllSmokeCandidates("The Fable", listOf(first, second))

        selection.eligible shouldBe listOf(first, second)
    }

    @Test
    fun `corroborated native rows allow one smoke selection without inferred IDs`() {
        val mal = CatalogItem(
            "mal",
            "107931",
            "Blue Period",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Tsubasa Yamaguchi"),
            startDate = "2017-06-24",
            externalIds = mapOf("mal" to "107931"),
        )
        val shikimori = mal.copy(
            provider = "shikimori",
            externalIds = mapOf("shikimori" to "107931"),
        )
        val eligible = listOf(mal, shikimori)
        val projection = collapseCorroboratedSearchDuplicatesWithGroups(eligible)

        selectCorroboratedSmokeCandidate(eligible, projection) shouldBe mal
        selectCorroboratedSmokeCandidate(
            eligible,
            CatalogPresentationProjection(listOf(mal), emptyList()),
        ) shouldBe null
        val rival = mal.copy(providerId = "2", externalIds = mapOf("mal" to "2"), startDate = "2020-01-01")
        val rivals = eligible + rival
        selectCorroboratedSmokeCandidate(
            rivals,
            collapseCorroboratedSearchDuplicatesWithGroups(rivals),
        ) shouldBe null
        selectCorroboratedSmokeCandidate(
            eligible + shikimori.copy(hasIdentityConflict = true),
            projection,
        ) shouldBe null
    }

    @Test
    fun `late exact merge preserves published IDs but never promotes a visual match`() {
        val mal = CatalogItem("mal", "42", "Work", format = CatalogItemFormat.MANGA)
        val shikimori = mal.copy(provider = "shikimori", providerId = "99")
        val eligible = listOf(mal, shikimori)
        val merged = mal.copy(externalIds = mapOf("mal" to "42", "shikimori" to "99"))

        selectVerifiedSmokeDetailMerge(eligible, mal, listOf(merged)) shouldBe merged
        selectVerifiedSmokeDetailMerge(eligible, mal, eligible) shouldBe null
        selectVerifiedSmokeDetailMerge(eligible, mal, listOf(mal)) shouldBe null
        selectVerifiedSmokeDetailMerge(eligible, mal, listOf(merged.copy(hasIdentityConflict = true))) shouldBe null
        val conflicting = merged.copy(externalIds = mapOf("mal" to "42", "shikimori" to "100"))
        selectVerifiedSmokeDetailMerge(eligible, mal, listOf(conflicting)) shouldBe null
    }

    @Test
    fun `principal edition selection requires complete identities and explicit supplements rather than extent alone`() {
        val main = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            chapterCount = 240,
            volumeCount = 22,
            authors = listOf("Katsuhisa Minami"),
        )
        val extras = main.copy(
            providerId = "161696",
            startDate = "2018-03-06",
            chapterCount = 16,
            volumeCount = 1,
            titles = mapOf("alias" to "The Fable Omakes"),
        )
        val peer = main.copy(
            provider = "mangaupdates",
            providerId = "67109595079",
            startDate = "2014",
            chapterCount = null,
            volumeCount = null,
            authors = listOf("MINAMI Katsuhisa"),
        )
        val rows = listOf(main, extras, peer)
        selectSmokePrincipalEdition("The Fable", rows, rows) shouldBe main
        selectSmokePrincipalEdition("The Fable", rows.reversed(), rows.reversed()) shouldBe main
        selectSmokePrincipalEdition("The Fable Extras", rows, rows) shouldBe null
        selectSmokePrincipalEdition("The Fable", rows, listOf(main, extras)) shouldBe null
        listOf(
            extras.copy(titles = emptyMap()),
            extras.copy(chapterCount = 240, volumeCount = 22),
            extras.copy(authors = listOf("Another author")),
            extras.copy(hasIdentityConflict = true),
            extras.copy(externalIds = mapOf("mal" to main.providerId)),
        ).forEach { rival ->
            val candidates = listOf(main, rival)
            selectSmokePrincipalEdition("The Fable", candidates, candidates) shouldBe null
        }
        val unresolved = main.copy(
            provider = "kitsu",
            providerId = "unknown",
            authors = emptyList(),
            startDate = null,
            chapterCount = null,
            volumeCount = null,
        )
        val ambiguous = rows + unresolved
        selectSmokePrincipalEdition("The Fable", ambiguous, ambiguous) shouldBe null
    }

    @Test
    fun `smoke selects the Fable principal only after every native candidate is covered`() {
        val mal = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            chapterCount = 240,
            volumeCount = 22,
            authors = listOf("Katsuhisa Minami"),
            artists = listOf("Katsuhisa Minami"),
            externalIds = mapOf("mal" to "87844"),
        )
        val shikimori = mal.copy(
            provider = "shikimori",
            externalIds = mapOf("shikimori" to "87844", "mal" to "87844"),
            volumeCount = null,
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "35659",
            externalIds = mapOf("kitsu" to "35659", "mal" to "87844", "anilist" to "94490"),
        )
        val extras = mal.copy(
            providerId = "161696",
            startDate = "2018-03-06",
            chapterCount = 16,
            volumeCount = 1,
            titles = mapOf("en" to "The Fable Extras", "alias" to "The Fable Omakes"),
            externalIds = mapOf("mal" to "161696", "shikimori" to "161696"),
        )
        val updates = mal.copy(
            provider = "mangaupdates",
            providerId = "67109595079",
            startDate = "2014",
            chapterCount = null,
            volumeCount = null,
            authors = listOf("MINAMI Katsuhisa"),
            artists = listOf("MINAMI Katsuhisa"),
            externalIds = mapOf("mangaupdates" to "67109595079"),
        )
        val eligible = listOf(mal, shikimori, extras, kitsu, updates)
        val consolidatedMain = mal.copy(
            externalIds = mapOf(
                "mal" to "87844",
                "shikimori" to "87844",
                "kitsu" to "35659",
                "anilist" to "94490",
            ),
        )
        val consolidated = listOf(consolidatedMain, extras, updates)

        selectSmokePrincipalEdition("The Fable", eligible, consolidated) shouldBe consolidatedMain
        selectSmokePrincipalEdition("The Fable", eligible, listOf(consolidatedMain, extras)) shouldBe null
        val conflictingExtras = extras.copy(externalIds = mapOf("mal" to "87844"))
        selectSmokePrincipalEdition(
            "The Fable",
            eligible,
            listOf(consolidatedMain, conflictingExtras, updates),
        ) shouldBe null
    }

    @Test
    fun `fully verified identity selection is independent of the presentation representative`() {
        val mal = CatalogItem("mal", "42", "English title", format = CatalogItemFormat.MANGA)
        val peer = mal.copy(provider = "kitsu", providerId = "99", title = "Native spelling")
        val rows = listOf(mal, peer)
        val exact = peer.copy(externalIds = mapOf("mal" to "42", "kitsu" to "99"))
        selectFullyVerifiedSmokeDetailIdentity(rows, listOf(exact)) shouldBe exact
        selectFullyVerifiedSmokeDetailIdentity(rows, listOf(mal)) shouldBe null
        selectFullyVerifiedSmokeDetailIdentity(rows, listOf(exact, mal)) shouldBe null
        selectFullyVerifiedSmokeDetailIdentity(rows, listOf(exact.copy(provider = "foreign"))) shouldBe null
        selectFullyVerifiedSmokeDetailIdentity(rows, listOf(exact.copy(format = CatalogItemFormat.NOVEL))) shouldBe null
        selectFullyVerifiedSmokeDetailIdentity(
            listOf(mal, peer.copy(externalIds = mapOf("mal" to "different"))),
            listOf(exact),
        ) shouldBe null
        selectFullyVerifiedSmokeDetailIdentity(
            listOf(mal, peer.copy(hasIdentityConflict = true)),
            listOf(exact),
        ) shouldBe null
    }

    @Test
    fun `numeric ID alone does not establish cross catalog identity`() {
        val mal = CatalogItem("mal", "107931", "Blue Period", format = CatalogItemFormat.MANGA)
        val shikimori = mal.copy(provider = "shikimori")
        val eligible = listOf(mal, shikimori)
        selectCorroboratedSmokeCandidate(
            eligible,
            collapseCorroboratedSearchDuplicatesWithGroups(eligible),
        ) shouldBe null
    }

    @Test
    fun `one shot and doujin are fallback formats only when no series format matches`() {
        val oneShot = CatalogItem("mal", "1", "Standalone", format = CatalogItemFormat.ONE_SHOT)
        val doujin = CatalogItem("nhentai", "2", "Standalone", format = CatalogItemFormat.DOUJIN)
        val selection = selectMangaAllSmokeCandidates("Standalone", listOf(oneShot, doujin))

        selection.eligible shouldBe listOf(oneShot, doujin)
        smokeReaderEligibility(oneShot, selection) shouldBe "FALLBACK_READER_FORMAT"
        smokeReaderEligibility(doujin, selection) shouldBe "FALLBACK_READER_FORMAT"
    }

    @Test
    fun `published identity evidence is sorted and bounded`() {
        val item = CatalogItem(
            "mal",
            "8610",
            "Blue Period",
            externalIds = mapOf("mal" to "8610", "kitsu" to "8261"),
        )

        smokePublishedIdentities(item) shouldBe listOf("kitsu:8261", "mal:8610")
    }

    @Test
    fun `bibliography evidence preserves provider id creators and published mappings`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "54378",
            title = "My Wife is a Demon Queen",
            titles = mapOf(
                "en_us" to "My Wife is a Demon Queen",
                "zh_cn" to "我老婆是魔王大人",
            ),
            format = CatalogItemFormat.MANHUA,
            externalIds = mapOf("anilist" to "107966", "mangaupdates" to "152873"),
            authors = listOf("Rong Rong"),
            artists = listOf("DW"),
            publishers = listOf("Tencent Animation & Comics"),
            magazines = listOf("Tencent Animation & Comics"),
            demographics = listOf("Shounen"),
            startDate = "2019-01-01",
            endDate = "2023-09-02",
            chapterCount = 460,
            country = "China",
        )
        val selection = selectMangaAllSmokeCandidates(item.title, listOf(item))
        val candidate = smokeBibliographyCandidate(
            query = item.title,
            item = item,
            selection = selection,
            catalogItemRef = "catalog-ref",
        )

        candidate.provider shouldBe "kitsu"
        candidate.providerItemId shouldBe "54378"
        candidate.sourceTitle shouldBe "My Wife is a Demon Queen"
        candidate.sourceTitles shouldBe mapOf(
            "en_us" to "My Wife is a Demon Queen",
            "zh_cn" to "我老婆是魔王大人",
        )
        candidate.authors shouldBe listOf("Rong Rong")
        candidate.artists shouldBe listOf("DW")
        candidate.publishedIdentities shouldBe listOf("anilist:107966", "mangaupdates:152873")
        candidate.startDate shouldBe "2019-01-01"
        candidate.endDate shouldBe "2023-09-02"
        candidate.chapterCount shouldBe 460
        candidate.publishers shouldBe listOf("Tencent Animation & Comics")
        candidate.demographics shouldBe listOf("Shounen")
        candidate.readerEligibility shouldBe "PRIMARY_READER_FORMAT"
    }

    @Test
    fun `chapter inventory outcome distinguishes technical exhaustion from partial and unknown`() {
        val diagnostics = InMemoryChapterInventoryDiagnostics(sessionIdFactory = { "session" })
        diagnostics.start("title")
        fun record(stage: ChapterInventoryDiagnosticStage, outcome: ChapterInventoryDiagnosticOutcome) {
            diagnostics.record(ChapterInventoryDiagnosticEvent(stage = stage, outcome = outcome))
        }
        record(ChapterInventoryDiagnosticStage.CHAPTER_INVENTORY, ChapterInventoryDiagnosticOutcome.SUCCESS)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "UNKNOWN"
        record(ChapterInventoryDiagnosticStage.REFRESH_RESULT, ChapterInventoryDiagnosticOutcome.PARTIAL)
        record(ChapterInventoryDiagnosticStage.CHAPTER_INVENTORY, ChapterInventoryDiagnosticOutcome.SUCCESS)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "PARTIAL"
        record(ChapterInventoryDiagnosticStage.REFRESH_RESULT, ChapterInventoryDiagnosticOutcome.SUCCESS)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "TECHNICALLY_COMPLETE"
        diagnostics.record(
            ChapterInventoryDiagnosticEvent(
                stage = ChapterInventoryDiagnosticStage.REFRESH_RESULT,
                outcome = ChapterInventoryDiagnosticOutcome.SUCCESS,
                reasons = mapOf(ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT to 1),
            ),
        )
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "CACHE_REUSED"
        record(ChapterInventoryDiagnosticStage.REFRESH_RESULT, ChapterInventoryDiagnosticOutcome.EMPTY)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "EMPTY"
        record(ChapterInventoryDiagnosticStage.REFRESH_RESULT, ChapterInventoryDiagnosticOutcome.TIMEOUT)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "TIMEOUT"
        record(ChapterInventoryDiagnosticStage.REFRESH_RESULT, ChapterInventoryDiagnosticOutcome.HTTP_ERROR)
        smokeChapterInventoryOutcome(diagnostics.report()) shouldBe "FAILED"
        smokeChapterInventoryOutcome(null) shouldBe "UNKNOWN"
    }

    @Test
    fun `detail evidence requires exact provider and item identity`() {
        val searchItem = CatalogItem(
            provider = "kitsu",
            providerId = "54378",
            title = "My Wife is a Demon Queen",
            titles = mapOf(
                "en_us" to "My Wife is a Demon Queen",
                "zh_cn" to "我老婆是魔王大人",
            ),
            format = CatalogItemFormat.MANHUA,
        )
        val exactDetails = searchItem.copy(
            authors = listOf("Rong Rong"),
            artists = listOf("DW"),
            externalIds = mapOf("anilist" to "107966", "mangaupdates" to "152873"),
            publishers = listOf("Tencent Animation & Comics"),
        )

        val verified = smokeBibliographyDetailEvidence(searchItem, exactDetails)
        verified.outcome shouldBe "VERIFIED"
        verified.verificationScope shouldBe "PROVIDER_AND_ITEM_ID"
        verified.providerItemId shouldBe "54378"
        verified.sourceTitles shouldBe searchItem.titles
        verified.identityConflict shouldBe false
        verified.authors shouldBe listOf("Rong Rong")
        verified.artists shouldBe listOf("DW")
        verified.publishedIdentities shouldBe listOf("anilist:107966", "mangaupdates:152873")
        verified.publishers shouldBe listOf("Tencent Animation & Comics")

        val mismatch = smokeBibliographyDetailEvidence(
            searchItem,
            exactDetails.copy(providerId = "54379", hasIdentityConflict = true),
        )
        mismatch.outcome shouldBe "IDENTITY_MISMATCH"
        mismatch.provider shouldBe "kitsu"
        mismatch.providerItemId shouldBe "54379"
        mismatch.sourceTitle shouldBe "My Wife is a Demon Queen"
        mismatch.sourceTitles shouldBe searchItem.titles
        mismatch.verificationScope shouldBe "NONE"
        mismatch.identityConflict shouldBe true
        mismatch.authors shouldBe emptyList()
        mismatch.publishedIdentities shouldBe emptyList()
        mismatch.publishers shouldBe emptyList()
    }

    @Test
    fun `schema four report serializes primary source identity and bibliography evidence`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "54378",
            title = "My Wife is a Demon Queen",
            titles = mapOf(
                "en_us" to "My Wife is a Demon Queen",
                "zh_cn" to "我老婆是魔王大人",
            ),
            format = CatalogItemFormat.MANHUA,
            authors = listOf("Rong Rong"),
            artists = listOf("DW"),
            externalIds = mapOf("anilist" to "107966", "mangaupdates" to "152873"),
        )
        val selection = selectMangaAllSmokeCandidates(item.title, listOf(item))
        val detailEvidence = smokeBibliographyDetailEvidence(
            item,
            item.copy(authors = listOf("Rong Rong"), artists = listOf("DW")),
        )
        val candidate = smokeBibliographyCandidate(
            item.title,
            item,
            selection,
            "catalog-ref",
            detailEvidence,
        )
        val report = MangaAllSmokeReport(
            schemaVersion = 4,
            runId = "00000000-0000-0000-0000-000000000003",
            startedAtMillis = 1L,
            works = listOf(
                SmokeWorkReport(
                    query = item.title,
                    stages = emptyList(),
                    chapterDiagnostics = SmokeChapterDiagnostics(
                        outcome = "CAPTURED",
                        report = "diagnostic v2\ncorrelationId=session|event=1",
                        byteCount = "diagnostic v2\ncorrelationId=session|event=1".toByteArray(Charsets.UTF_8).size,
                        eventCount = 1,
                        inventoryOutcome = "TECHNICALLY_COMPLETE",
                        technicalInventoryComplete = true,
                        editorialCompletenessConfirmed = false,
                    ),
                    pageLanguageCoverage = SmokePageLanguageCoverage(
                        requested = listOf("pt-br", "en", "es", "pt"),
                        available = listOf("pt-br", "en", "pt"),
                        probed = listOf("pt-br", "en", "pt"),
                        missing = listOf("es"),
                    ),
                    bibliographyCandidates = listOf(candidate),
                ),
            ),
        )

        val encoded = Json.encodeToString(MangaAllSmokeReport.serializer(), report)
        encoded.contains("\"schemaVersion\":4") shouldBe true
        encoded.contains("\"providerItemId\":\"54378\"") shouldBe true
        encoded.contains("\"sourceTitle\":\"My Wife is a Demon Queen\"") shouldBe true
        encoded.contains("\"authors\":[\"Rong Rong\"]") shouldBe true
        encoded.contains("\"artists\":[\"DW\"]") shouldBe true
        encoded.contains("\"publishedIdentities\":[\"anilist:107966\",\"mangaupdates:152873\"]") shouldBe true
        encoded.contains("\"detailEvidence\"") shouldBe true
        encoded.contains("\"verificationScope\":\"PROVIDER_AND_ITEM_ID\"") shouldBe true
        encoded.contains("\"sourceTitles\"") shouldBe true
        encoded.contains("\"identityConflict\":false") shouldBe true
        encoded.contains("\"outcome\":\"VERIFIED\"") shouldBe true
        encoded.contains("\"chapterDiagnostics\"") shouldBe true
        encoded.contains("\"eventCount\":1") shouldBe true
        encoded.contains("correlationId=session") shouldBe true
        encoded.contains("\"pageLanguageCoverage\"") shouldBe true
        encoded.contains("\"missing\":[\"es\"]") shouldBe true

        Json.decodeFromString(MangaAllSmokeReport.serializer(), encoded).schemaVersion shouldBe 4
    }

    @Test
    fun `schema three detail evidence remains readable with new evidence defaults`() {
        val legacy = """
            {
              "outcome": "VERIFIED",
              "provider": "kitsu",
              "providerItemId": "54378",
              "sourceTitle": "My Wife is a Demon Queen",
              "format": "MANHUA",
              "authors": ["Rong Rong"],
              "artists": ["DW"],
              "publishedIdentities": ["anilist:107966"]
            }
        """.trimIndent()

        val decoded = Json.decodeFromString(SmokeBibliographyDetailEvidence.serializer(), legacy)
        decoded.verificationScope shouldBe null
        decoded.sourceTitles shouldBe emptyMap()
        decoded.identityConflict shouldBe null
        decoded.publishers shouldBe emptyList()
    }

    @Test
    fun `reports without a schema version remain readable as legacy schema two`() {
        val legacy = """{"runId":"00000000-0000-0000-0000-000000000003","startedAtMillis":1}"""

        Json.decodeFromString(MangaAllSmokeReport.serializer(), legacy).schemaVersion shouldBe 2
    }

    @Test
    fun `invalid or oversized published identifiers are omitted rather than truncated`() {
        val item = CatalogItem(
            provider = "mal",
            providerId = "1",
            title = "Work",
            externalIds = mapOf(
                "kitsu" to "8208",
                "unsafe provider" to "value",
                "oversized" to "x".repeat(129),
            ),
        )

        smokePublishedIdentities(item) shouldBe listOf("kitsu:8208")
    }

    @Test
    fun `match basis distinguishes primary titles from title map entries`() {
        val primary = CatalogItem("mal", "1", "The Boxer")
        val alias = CatalogItem("hikka", "2", "Боксер", titles = mapOf("en" to "The Boxer"))

        smokeMatchBasis("The Boxer", primary) shouldBe "PRIMARY_TITLE"
        smokeMatchBasis("The Boxer", alias) shouldBe "TITLE_MAP_ENTRY"
    }

    @Test
    fun `exact matching preserves ambiguous editions and recognizes attested aliases`() {
        val original = CatalogItem("mal", "1", "The Boxer")
        val translation = CatalogItem("hikka", "2", "Боксер", titles = mapOf("en" to "The Boxer"))
        val unrelated = CatalogItem("mal", "3", "The Boxer 2")
        exactSmokeMatches("the boxer", listOf(unrelated, original, translation)) shouldBe
            listOf(original, translation)
        exactSmokeMatches("the boxer 2", listOf(unrelated, original, translation)) shouldBe listOf(unrelated)
        exactSmokeMatches("boxer", listOf(original)) shouldBe emptyList()
    }

    @Test
    fun `page list evidence survives partial inventory and is not full smoke success`() {
        val work = SmokeWorkReport(
            query = "Work",
            stages = listOf(
                SmokeStageResult("chapters", SmokeOutcome.PARTIAL, 0, counts = mapOf("observed" to 12)),
                SmokeStageResult("technical_inventory", SmokeOutcome.PARTIAL, 0),
                SmokeStageResult("reader", SmokeOutcome.PARTIAL, 0, counts = mapOf("with_options" to 1)),
            ),
            chapterDiagnostics = SmokeChapterDiagnostics("PARTIAL"),
            pageProbes = listOf(
                SmokePageProbe("1", null, "MANGABALL", "en", "p1", SmokeOutcome.PASSED, 10, 12, terminal = true),
                SmokePageProbe("1", null, "MANGADOT", "pt-br", "p2", SmokeOutcome.PARTIAL, 0, terminal = false),
            ),
        )
        val assessment = smokeWorkAssessment(work, checkPageLists = true)
        assessment.chapterAcquisition shouldBe SmokeOutcome.PARTIAL
        assessment.observedChapters shouldBe 12
        assessment.technicalInventory shouldBe SmokeOutcome.PARTIAL
        assessment.editorialCompletenessConfirmed shouldBe false
        assessment.readerEligibility shouldBe SmokeOutcome.PARTIAL
        assessment.eligibleReaderSamples shouldBe 1
        assessment.pageListOutcome shouldBe null
        assessment.successfulPageLists shouldBe 1
        work.passed shouldBe false
    }

    @Test
    fun `inventory audit keeps storage and presentation failures independent`() {
        val inventory = SmokeWorkInventory(
            outcome = "CAPTURED",
            facets = listOf(
                SmokeWorkInventoryFacet(
                    "SOURCE_A",
                    "en",
                    1,
                    10,
                    2,
                    1,
                    3,
                    4,
                    unmappedReasonCounts = mapOf("UNIQUE_CURRENT_SNAPSHOT_CANDIDATE" to 2),
                ),
                SmokeWorkInventoryFacet("SOURCE_B", "pt-br", 1, 5, 5, 0, 0, 0),
            ),
            unattributedProviderRows = 2,
            persistedCanonicalChapters = 7,
        )
        val work = SmokeWorkReport("Work", emptyList(), workInventory = inventory)
        val audit = checkNotNull(smokeWorkAssessment(work, checkPageLists = false).inventoryAudit)
        audit.persistedRows shouldBe 15L
        audit.knownWorkAssociations shouldBe 2L
        audit.unmappedRows shouldBe 7L
        audit.mappedMissingChapter shouldBe 1L
        audit.mappedNotPresented shouldBe 3L
        audit.mappedPresented shouldBe 4L
        audit.unattributedRows shouldBe 2
        audit.persistedCanonicalChapters shouldBe 7
        Json.encodeToString(
            MangaAllSmokeReport.serializer(),
            MangaAllSmokeReport(runId = "test", startedAtMillis = 1, works = listOf(work)),
        )
            .contains("\"unmappedReasonCounts\":{\"UNIQUE_CURRENT_SNAPSHOT_CANDIDATE\":2}") shouldBe true
        summarizeSmokeInventoryAudit(inventory.copy(outcome = "TIMEOUT")) shouldBe null
        summarizeSmokeInventoryAudit(inventory.copy(outcome = "FAILED")) shouldBe null
        summarizeSmokeInventoryAudit(null) shouldBe null
        summarizeSmokeInventoryAudit(SmokeWorkInventory("CAPTURED"))?.persistedRows shouldBe 0L
    }

    @Test
    fun `missing checkpoints and unrequested page checks remain unknown`() {
        val work = SmokeWorkReport("Work", emptyList())
        val assessment = smokeWorkAssessment(work, checkPageLists = false)
        assessment.chapterAcquisition shouldBe null
        assessment.observedChapters shouldBe null
        assessment.technicalInventory shouldBe null
        assessment.readerEligibility shouldBe null
        assessment.eligibleReaderSamples shouldBe null
        assessment.pageListsRequested shouldBe false
        assessment.pageListOutcome shouldBe null
        assessment.successfulPageLists shouldBe null
    }
}
